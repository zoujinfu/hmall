package com.hmall.common.itemsync;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 只有「既引了 spring-rabbit、又真的有 RabbitTemplate」的服务才启用切面。
 * cart/user/pay/gateway 这些没引 amqp 的服务直接跳过，不会启动失败。
 */
@Configuration
@ConditionalOnClass(RabbitTemplate.class)
public class ItemChangeAspectConfig {

    @Bean
    @ConditionalOnMissingBean
    public ItemChangeAspect itemChangeAspect(RabbitTemplate rabbitTemplate) {
        return new ItemChangeAspect(rabbitTemplate);
    }
}
