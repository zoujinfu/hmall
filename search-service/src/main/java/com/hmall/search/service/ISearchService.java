package com.hmall.search.service;

import com.hmall.common.domain.PageDTO;
import com.hmall.search.domain.dto.SearchItemDTO;
import com.hmall.search.domain.po.ItemDocument;
import com.hmall.search.domain.query.SearchPageQuery;

public interface ISearchService {
    PageDTO<SearchItemDTO> search(SearchPageQuery query);

    void saveItem(ItemDocument doc);

    void deleteItem(Long id);

    /**
     * 严格删除：索引里本来就没有（404）算成功，其他异常必须抛出去让消息重试 / 进死信。
     * <p>
     * 和 {@link #deleteItem(Long)} 的区别：那个是给普通流程用的、会吞异常；
     * 这个专门给 MQ 消费用，吞了异常消息就被 ack 掉了，索引和数据库会永久不一致。
     */
    void deleteStrict(Long id);

    void syncItem(Long itemId);
}
