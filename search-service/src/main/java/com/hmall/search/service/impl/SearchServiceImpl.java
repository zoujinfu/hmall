package com.hmall.search.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.hmall.api.client.ItemClient;
import com.hmall.api.dto.ItemDTO;
import com.hmall.common.domain.PageDTO;
import com.hmall.search.domain.dto.SearchItemDTO;
import com.hmall.search.domain.po.ItemDocument;
import com.hmall.search.domain.query.SearchPageQuery;
import com.hmall.search.service.ISearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.ElasticsearchException;
import org.elasticsearch.action.delete.DeleteRequest;
import org.elasticsearch.action.index.IndexRequest;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.common.xcontent.XContentType;
import org.elasticsearch.index.query.BoolQueryBuilder;
import org.elasticsearch.index.query.QueryBuilders;
import org.elasticsearch.indices.IndexTemplateMissingException;
import org.elasticsearch.search.SearchHit;
import org.elasticsearch.search.sort.SortOrder;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SearchServiceImpl implements ISearchService {

    private static final String INDEX = "items";

    /** ES 深分页保护：from + size 超过 10000 会直接报错 */
    private static final int MAX_RESULT_WINDOW = 10000;

    /** pageSize 上限，防止前端传个 100000 把 ES 打挂 */
    private static final int MAX_PAGE_SIZE = 100;

    private final RestHighLevelClient client;
    private final ItemClient itemClient;

    @Override
    public PageDTO<SearchItemDTO> search(SearchPageQuery query) {
        // ===== 1. 参数兜底 =====
        if (query == null) {
            return new PageDTO<>(0L, 0L, new ArrayList<>());
        }
        if (query.getPageNo() == null || query.getPageNo() < 1) {
            query.setPageNo(1);
        }
        if (query.getPageSize() == null || query.getPageSize() < 1) {
            query.setPageSize(20);
        }
        if (query.getPageSize() > MAX_PAGE_SIZE) {
            query.setPageSize(MAX_PAGE_SIZE);
        }

        // ===== 2. 拼查询条件 =====
        SearchRequest request = new SearchRequest(INDEX);
        BoolQueryBuilder bool = QueryBuilders.boolQuery();

        // 关键词：参与打分，用 match（会被 ik 分词）
        boolean hasKeyword = StrUtil.isNotBlank(query.getKey());
        if (hasKeyword) {
            bool.must(QueryBuilders.matchQuery("name", query.getKey()));
        }

        // 过滤条件：不参与打分，能走 cache，性能更好
        if (StrUtil.isNotBlank(query.getCategory())) {
            bool.filter(QueryBuilders.termQuery("category", query.getCategory()));
        }
        if (StrUtil.isNotBlank(query.getBrand())) {
            bool.filter(QueryBuilders.termQuery("brand", query.getBrand()));
        }
        if (query.getMinPrice() != null || query.getMaxPrice() != null) {
            bool.filter(QueryBuilders.rangeQuery("price")
                    .gte(query.getMinPrice())
                    .lte(query.getMaxPrice()));
        }

        // ===== 3. 分页 =====
        int from = query.from();
        int size = query.getPageSize();
        if (from + size > MAX_RESULT_WINDOW) {
            log.warn("分页过深，from+size={} 超过 {}，返回空结果", from + size, MAX_RESULT_WINDOW);
            return new PageDTO<>(0L, 0L, new ArrayList<>());
        }

        request.source().query(bool).from(from).size(size);

        // ===== 4. 排序 =====
        if (hasKeyword) {
            // 有关键词：按相关性得分排
            request.source().sort("_score", SortOrder.DESC);
        } else {
            // 无关键词：按销量排
            request.source().sort("sold", SortOrder.DESC);
        }

        // ===== 5. 执行并解析 =====
        try {
            SearchResponse response = client.search(request, RequestOptions.DEFAULT);

            // total：7.x 用 getTotalHits()，取 .value
            long total = 0L;
            if (response.getHits().getTotalHits() != null) {
                total = response.getHits().getTotalHits().value;
            }

            List<SearchItemDTO> list = new ArrayList<>();
            for (SearchHit hit : response.getHits().getHits()) {
                SearchItemDTO dto = JSONUtil.toBean(hit.getSourceAsString(), SearchItemDTO.class);
                list.add(dto);
            }

            // 总页数：向上取整，用整数运算避免浮点误差
            long pages = 0L;
            if (total > 0) {
                pages = (total + size - 1) / size;
            }
            return new PageDTO<>(total, pages, list);

        } catch (IOException e) {
            log.error("ES 搜索失败，query={}", query, e);
            // 降级：返回空结果，不让异常穿透到 Controller
            return new PageDTO<>(0L, 0L, new ArrayList<>());
        }
    }

    @Override
    public void saveItem(ItemDocument doc) {
        if (doc == null || StrUtil.isBlank(doc.getId())) {
            log.warn("跳过写入：文档为空或 id 为空");
            return;
        }
        try {
            IndexRequest request = new IndexRequest(INDEX)
                    .id(doc.getId())
                    .source(JSONUtil.toJsonStr(doc), XContentType.JSON);
            client.index(request, RequestOptions.DEFAULT);
            log.debug("ES 文档写入成功: {}", doc.getId());
        } catch (IOException e) {
            log.error("写入 ES 失败: {}", doc.getId(), e);
        }
    }

    @Override
    public void deleteItem(Long id) {
        if (id == null) {
            return;
        }
        try {
            client.delete(new DeleteRequest(INDEX, String.valueOf(id)), RequestOptions.DEFAULT);
            log.debug("ES 文档删除成功: {}", id);
        } catch (ElasticsearchException e) {
            // 文档不存在（404）也视为删除成功，删除本身是幂等的
            log.warn("删除 ES 文档未命中或失败: {}，原因: {}", id, e.getMessage());
        } catch (IOException e) {
            log.error("删除 ES 文档失败: {}", id, e);
        }
    }

    @Override
    public void syncItem(Long itemId) {
        if (itemId == null) {
            return;
        }

        ItemDTO item = itemClient.queryItemById(itemId);

        // 商品不存在 / 已下架 → 从索引移除。
        // 不能只 return：上架时写进索引的旧文档还在，用户会搜到一个点不开的商品。
        // 这里必须走严格删除（失败要抛异常），否则消息被 ack 掉，索引就永远脏了。
        if (item == null || item.getStatus() == null || item.getStatus() != 1) {
            log.info("商品 {} 不存在或已下架，从索引移除", itemId);
            deleteStrict(itemId);
            return;
        }

        ItemDocument doc = BeanUtil.copyProperties(item, ItemDocument.class);
        try {
            IndexRequest request = new IndexRequest(INDEX)
                    .id(String.valueOf(itemId))
                    .source(JSONUtil.toJsonStr(doc), XContentType.JSON);
            client.index(request, RequestOptions.DEFAULT);
            log.debug("ES 文档同步写入成功: {}", itemId);
        } catch (IOException e) {
            throw new IllegalStateException("写入索引失败,商品id = " + itemId, e);
        }
    }

    /**
     * 严格删除：索引里本来就没有（404）算成功，其他异常必须抛出去让消息重试。
     * <p>
     * 和 {@link #deleteItem(Long)} 的区别：那个是给普通流程用的、会吞异常；
     * 这个专门给 MQ 消费用，吞了异常消息就被确认掉了，数据会永久不一致。
     */
    @Override
    public void deleteStrict(Long itemId) {
        try {
            client.delete(new DeleteRequest(INDEX, String.valueOf(itemId)), RequestOptions.DEFAULT);
            log.info("ES 文档已删除: {}", itemId);
        } catch (ElasticsearchException e) {
            // 404 = 索引里本来就没有，属于「已经是目标状态」，当成功处理
            if (e.status() != null && e.status().getStatus() == 404) {
                log.info("索引中不存在该商品，无需删除: {}", itemId);
                return;
            }
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("删除索引文档失败,商品id = " + itemId, e);
        }
    }
}
