package com.hmall.item;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmall.item.domain.po.Item;
import com.hmall.item.domain.po.ItemDoc;
import com.hmall.item.service.IItemService;
import com.hmall.item.service.impl.ItemServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.action.bulk.BulkRequest;
import org.elasticsearch.action.index.IndexRequest;
import org.elasticsearch.client.ElasticsearchClient;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.xcontent.XContentType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestConstructor;

import java.io.IOException;
import java.util.List;

@SpringBootTest
@Slf4j
@RequiredArgsConstructor
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
public class ItemIndexTest {


    private final IItemService itemService;
    private final RestHighLevelClient client;


    @Test
    void testAddDocument() throws IOException {
        int pageNo = 1;
        int pageSize = 500;

        while (true) {

            Page<Item> page = itemService.lambdaQuery()
                    .eq(Item::getStatus, 1)
                    .page(new Page<Item>(pageNo, pageSize));

            List<Item> records = page.getRecords();
            if (records.isEmpty()) {
                return;
            }
            log.info("加载第{}页，共{}条记录", pageNo, records.size());

            BulkRequest bulkRequest = new BulkRequest();

            for (Item item : records) {
                ItemDoc itemDoc = BeanUtil.copyProperties(item, ItemDoc.class);
                bulkRequest.add(new IndexRequest("items")
                        .id(itemDoc.getId())
                        .source(JSONUtil.toJsonStr(itemDoc), XContentType.JSON));
            }
            client.bulk(bulkRequest, RequestOptions.DEFAULT);
            pageNo++;
        }

    }
}
