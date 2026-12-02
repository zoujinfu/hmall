package com.hmall.common.itemsync;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 商品变更同步的装配入口。
 * <p>
 * 本类通过 META-INF/spring.factories 被自动装配，但各服务的启动类扫描根是
 * com.hmall.item / com.hmall.search 等，扫不到 com.hmall.common，
 * 所以 hm-common 里的类必须在 spring.factories 显式注册，否则不会生效。
 * <p>
 * 整类挂在 @ConditionalOnClass(RabbitTemplate.class) 上：
 * cart/user/gateway 没引 spring-rabbit，直接跳过，不会因 NoClassDefFoundError 启动失败。
 * 同时这也保证了「有切面就一定有发布者」，不会出现 publishEvent 静默发空的情况。
 */
@Configuration
@ConditionalOnClass(RabbitTemplate.class)
public class ItemChangeAspectConfig {

    @Bean
    @ConditionalOnMissingBean
    public ItemChangeAspect itemChangeAspect(ApplicationEventPublisher publisher) {
        return new ItemChangeAspect(publisher);
    }

    /**
     * 事件发布者必须显式注册成 Bean。
     * <p>
     * 它原来只标了 @Component 却没进 spring.factories，服务扫不到 com.hmall.common，
     * 于是切面 publishEvent 发出的事件没有任何监听者。
     * Spring 对无监听者的事件是静默丢弃的：接口照样返回 200、日志不报错、MQ 一条消息都没有。
     */
    @Bean
    @ConditionalOnMissingBean
    public ItemChangedMqPublisher itemChangedMqPublisher(RabbitTemplate rabbitTemplate) {
        return new ItemChangedMqPublisher(rabbitTemplate);
    }
}
