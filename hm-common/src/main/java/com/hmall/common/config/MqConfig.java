package com.hmall.common.config;

import com.hmall.common.utils.UserContext;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MQ 通用配置：让登录用户信息在 MQ 收发过程中自动传递。
 * <p>
 * 本类通过 META-INF/spring.factories 被所有服务自动装配，
 * 但 hm-common 里 spring-rabbit 是 provided 作用域，
 * cart/item/user/gateway 等服务运行时并没有这些类，
 * 所以与监听容器相关的配置必须放在带 @ConditionalOnClass 的内嵌类里，
 * 否则那些服务会因 NoClassDefFoundError 启动失败。
 */
@Configuration
@ConditionalOnClass(MessageConverter.class)
public class MqConfig {

    /**
     * 替换默认的 Jackson2JsonMessageConverter，
     * 收发消息时自动读写消息头中的登录用户。
     * <p>
     * Spring Boot 的 RabbitAutoConfiguration 与 RabbitAnnotationDrivenConfiguration
     * 都用 messageConverter.getIfUnique() 取这个 Bean，
     * 因此 RabbitTemplate（发送侧）和监听容器工厂（消费侧）会同时生效。
     */
    @Bean
    public MessageConverter messageConverter() {
        return new UserAwareMessageConverter();
    }

    /**
     * 只有真正引了 spring-rabbit 的服务才装配本段。
     * <p>
     * 作用：给监听容器加 advice，在每条消息处理结束后清理 UserContext。
     * 消费线程是复用的（RabbitMQ 固定线程池），若不清理，
     * 上一条消息的 userId 会残留到下一条，导致用户串号。
     * <p>
     * 注意 Bean 名必须叫 rabbitListenerContainerFactory：
     * Spring Boot 用 @ConditionalOnMissingBean(name = "rabbitListenerContainerFactory")
     * 按名字判断，改名会导致自动配置另建一个工厂，本工厂不会被 @RabbitListener 使用。
     */
    @Configuration
    @ConditionalOnClass(name = "org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory")
    static class ListenerContainerConfig {

        @Bean
        public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
                SimpleRabbitListenerContainerFactoryConfigurer configurer,
                ConnectionFactory connectionFactory) {
            SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
            // 复用 Boot 的默认配置（并发数、确认模式、消息转换器等）
            configurer.configure(factory, connectionFactory);
            factory.setAdviceChain((MethodInterceptor) invocation -> {
                try {
                    // 执行真正的监听逻辑，期间 fromMessage 已把 userId 放入 UserContext
                    return invocation.proceed();
                } finally {
                    // 无论成功或抛异常，都必须清理，避免线程复用导致用户信息串号
                    UserContext.removeUser();
                }
            });
            return factory;
        }
    }
}
