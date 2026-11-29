package com.hmall.search.service;

import com.hmall.common.domain.PageDTO;
import com.hmall.search.domain.dto.SearchItemDTO;
import com.hmall.search.domain.po.ItemDocument;
import com.hmall.search.domain.query.SearchPageQuery;

public interface ISearchService {
    PageDTO<SearchItemDTO> search(SearchPageQuery query);

    void saveItem(ItemDocument doc);

    void deleteItem(Long id);

    void syncItem(Long itemId);
}
