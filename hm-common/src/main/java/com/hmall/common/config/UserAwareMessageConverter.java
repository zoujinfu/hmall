package com.hmall.common.config;

import com.hmall.common.utils.UserContext;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.lang.Nullable;

import java.lang.reflect.Type;

/**
 * 让 MQ 收发自动携带登录用户，业务代码对 MQ 无感知，仍用 {@link UserContext#getUser()} 取用户。
 * <p>
 * 发送侧：{@link #createMessage} 把当前线程的 userId 写入消息头 {@value #USER_HEADER}；
 * 消费侧：{@link #fromMessage} 从消息头恢复 userId 到当前线程。
 * <p>
 * 注意：ThreadLocal 的清理不在这里做。消费线程是复用的，必须由监听容器的
 * advice 在消息处理结束后统一清理，见 {@code MqConfig} 中的 {@code ListenerContainerConfig}。
 */
public class UserAwareMessageConverter extends Jackson2JsonMessageConverter {

    public static final String USER_HEADER = "user-info";

    public UserAwareMessageConverter() {
        // 自动为每条消息生成唯一 messageId（UUID），用于消费侧识别/去重。
        // 默认是 false，必须显式开启。
        // 生成逻辑在父类 AbstractMessageConverter.toMessage() 里（final 方法），
        // 在 createMessage 之后执行，因此与本类的 header 处理互不影响。
        setCreateMessageIds(true);
    }

    @Override
    protected Message createMessage(Object objectToConvert, MessageProperties messageProperties,
                                    @Nullable Type genericType) throws MessageConversionException {
        // 发送侧：有登录用户才写入，定时任务等无用户场景保持为空
        Long userId = UserContext.getUser();
        if (userId != null) {
            messageProperties.setHeader(USER_HEADER, userId.toString());
        }
        return super.createMessage(objectToConvert, messageProperties, genericType);
    }

    @Override
    public Object fromMessage(Message message) throws MessageConversionException {
        // 消费侧：从消息头恢复用户，供业务代码通过 UserContext.getUser() 获取
        Object header = message.getMessageProperties().getHeaders().get(USER_HEADER);
        if (header != null) {
            UserContext.setUserIfPresent(header.toString());
        }
        return super.fromMessage(message);
    }
}
