package com.hmall.search;


import ch.qos.logback.classic.Logger;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.client.indices.CreateIndexRequest;
import org.elasticsearch.client.indices.GetIndexRequest;
import org.elasticsearch.common.xcontent.XContentType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;

@SpringBootTest
@Slf4j
public class ItemIndexTest {

    private static final String INDEX_NAME = "items";

    @Autowired
    private RestHighLevelClient client;

    static final String MAPPING_TEMPLATE = "{\n" +
            "  \"properties\": {\n" +
            "    \"id\": {\n" +
            "      \"type\": \"keyword\"\n" +
            "    },\n" +
            "    \"name\":{\n" +
            "      \"type\": \"text\",\n" +
            "      \"analyzer\": \"ik_max_word\",\n" +
            "      \"search_analyzer\": \"ik_smart\"\n" +
            "    },\n" +
            "    \"price\":{\n" +
            "      \"type\": \"integer\"\n" +
            "    },\n" +
            "    \"stock\":{\n" +
            "      \"type\": \"integer\"\n" +
            "    },\n" +
            "    \"image\":{\n" +
            "      \"type\": \"keyword\",\n" +
            "      \"index\": false\n" +
            "    },\n" +
            "    \"category\":{\n" +
            "      \"type\": \"keyword\"\n" +
            "    },\n" +
            "    \"brand\":{\n" +
            "      \"type\": \"keyword\"\n" +
            "    },\n" +
            "    \"sold\":{\n" +
            "      \"type\": \"integer\"\n" +
            "    },\n" +
            "    \"commentCount\":{\n" +
            "      \"type\": \"integer\"\n" +
            "    },\n" +
            "    \"isAD\":{\n" +
            "      \"type\": \"boolean\"\n" +
            "    },\n" +
            "    \"updateTime\":{\n" +
            "      \"type\": \"date\",\n" +
            "      \"format\": \"yyyy-MM-dd HH:mm:ss||strict_date_optional_time||epoch_millis\"\n" +
            "    }\n" +
            "  }\n" +
            "}";

    @Test
    void CreateIndex() throws IOException {

        boolean exists = client.indices().exists(new GetIndexRequest(INDEX_NAME), RequestOptions.DEFAULT);

        if (exists) {
            log.error("索引已存在" + INDEX_NAME);
            return;
        }

        CreateIndexRequest request = new CreateIndexRequest(INDEX_NAME);

        request.mapping(MAPPING_TEMPLATE, XContentType.JSON);

        client.indices().create(request, RequestOptions.DEFAULT);

        log.info("索引创建成功" + INDEX_NAME);
    }



}
