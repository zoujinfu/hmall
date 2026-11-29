package com.hmall.search.config;

import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.elasticsearch.client.RestHighLevelClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.Arrays;

@Configuration
public class EsConfig {

    /** 逗号分隔，单节点：http://127.0.0.1:9200，多节点：http://es1:9200,http://es2:9200 */
    @Value("${spring.elasticsearch.rest.uris:http://127.0.0.1:9200}")
    private String uris;

    @Bean(destroyMethod = "close")
    public RestHighLevelClient restHighLevelClient() {
        // 逗号拆开 → 去空格 → 丢空串 → 字符串转成 HttpHost → 收集成数组 → 建客户端
        HttpHost[] hosts = Arrays.stream(StringUtils.commaDelimitedListToStringArray(uris))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(HttpHost::create)
                .toArray(HttpHost[]::new);
        return new RestHighLevelClient(RestClient.builder(hosts));
    }
}
