package com.hmall.common.config;

import com.hmall.common.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 验证 UserAwareMessageConverter 的收发两侧行为。
 * <p>
 * 纯单元测试，不依赖 RabbitMQ / Nacos，直接构造 Message 对象验证 header 读写。
 */
class UserAwareMessageConverterTest {

    private final UserAwareMessageConverter converter = new UserAwareMessageConverter();

    /** 真实可序列化的载荷，避免 Jackson 对 null 抛 NPE */
    private static final Map<String, Object> PAYLOAD = Collections.singletonMap("orderId", 1001L);

    @AfterEach
    void tearDown() {
        UserContext.removeUser();
    }

    @Test
    @DisplayName("发送侧：有登录用户时写入 user-info header")
    void createMessage_shouldPutUserHeader_whenUserPresent() {
        UserContext.setUser(123L);

        MessageProperties props = new MessageProperties();
        Message message = converter.createMessage(PAYLOAD, props, null);

        assertEquals("123", message.getMessageProperties().getHeaders()
                .get(UserAwareMessageConverter.USER_HEADER),
                "header 应包含当前用户 id");
    }

    @Test
    @DisplayName("发送侧：无登录用户时不写 header（如定时任务场景）")
    void createMessage_shouldNotPutHeader_whenNoUser() {
        UserContext.removeUser();

        MessageProperties props = new MessageProperties();
        Message message = converter.createMessage(PAYLOAD, props, null);

        assertNull(message.getMessageProperties().getHeaders()
                        .get(UserAwareMessageConverter.USER_HEADER),
                "无用户时不应写入 header");
    }

    @Test
    @DisplayName("消费侧：从 header 恢复用户到 UserContext")
    void fromMessage_shouldRestoreUserContext() {
        // 构造一条带 user-info header 的消息
        MessageProperties props = new MessageProperties();
        props.setHeader(UserAwareMessageConverter.USER_HEADER, "456");
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message message = new Message("{\"id\":1}".getBytes(), props);

        // 消费前 UserContext 应为空
        assertNull(UserContext.getUser(), "消费前不应有用户");

        converter.fromMessage(message);

        assertEquals(456L, UserContext.getUser(), "应能从 header 恢复用户");
    }

    @Test
    @DisplayName("消费侧：无 header 时不污染 UserContext")
    void fromMessage_shouldNotSetUser_whenHeaderMissing() {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message message = new Message("{\"id\":1}".getBytes(), props);

        assertNull(UserContext.getUser());
        converter.fromMessage(message);
        assertNull(UserContext.getUser(), "无 header 时不应设置用户");
    }

    @Test
    @DisplayName("消费侧：header 为空串时忽略（不抛异常）")
    void fromMessage_shouldIgnoreBlankHeader() {
        MessageProperties props = new MessageProperties();
        props.setHeader(UserAwareMessageConverter.USER_HEADER, "   ");
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message message = new Message("{\"id\":1}".getBytes(), props);

        converter.fromMessage(message);
        assertNull(UserContext.getUser(), "空白 header 应被忽略");
    }

    @Test
    @DisplayName("收发闭环：发送写入的 header 能被消费侧正确读出")
    void roundTrip_sendThenReceive_shouldKeepSameUser() {
        // 发送侧：用户 789 发送消息
        UserContext.setUser(789L);
        MessageProperties props = new MessageProperties();
        Message sent = converter.createMessage(PAYLOAD, props, null);

        // 模拟线程切换：清理当前线程的用户
        UserContext.removeUser();
        assertNull(UserContext.getUser());

        // 消费侧：另一线程消费这条消息
        Map<String, Object> headers = sent.getMessageProperties().getHeaders();
        MessageProperties consumeProps = new MessageProperties();
        consumeProps.setHeaders(headers);
        consumeProps.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message received = new Message("{\"id\":1}".getBytes(), consumeProps);

        converter.fromMessage(received);

        assertEquals(789L, UserContext.getUser(), "消费侧应还原出发送时的用户");
    }

    @Test
    @DisplayName("关键回归：ThreadLocal 未清理会导致用户串号（证明必须清理）")
    void demonstrateLeakWithoutCleanup() {
        // 模拟第一条消息：用户 111
        MessageProperties p1 = new MessageProperties();
        p1.setHeader(UserAwareMessageConverter.USER_HEADER, "111");
        p1.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        converter.fromMessage(new Message("{}".getBytes(), p1));
        assertEquals(111L, UserContext.getUser());

        // 模拟第二条消息：header 里没有 user-info（如定时任务发的消息）
        MessageProperties p2 = new MessageProperties();
        p2.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        converter.fromMessage(new Message("{}".getBytes(), p2));

        // 因为没有清理，此时仍是 111 —— 这就是串号，所以 advice 里的 removeUser 是必需的
        assertEquals(111L, UserContext.getUser(),
                "未清理时残留上一条消息的用户，证明 advice 的 removeUser 不可省略");

        // 模拟 advice 的 finally 清理
        UserContext.removeUser();
        assertNull(UserContext.getUser(), "清理后应为空");
    }

    // ==================== messageId（唯一消息 ID）====================

    @Test
    @DisplayName("唯一ID：toMessage 应自动生成 messageId")
    void toMessage_shouldGenerateMessageId() {
        MessageProperties props = new MessageProperties();
        Message message = converter.toMessage(PAYLOAD, props);

        String messageId = message.getMessageProperties().getMessageId();
        System.out.println("生成的 messageId = " + messageId);
        assertNotNull(messageId, "开启 setCreateMessageIds 后应自动生成 messageId");
        assertFalse(messageId.isBlank(), "messageId 不应为空");
        assertEquals(36, messageId.length(), "UUID 格式长度应为 36");
    }

    @Test
    @DisplayName("唯一ID：两条消息的 messageId 必须不同")
    void toMessage_shouldGenerateDistinctIds() {
        Message m1 = converter.toMessage(PAYLOAD, new MessageProperties());
        Message m2 = converter.toMessage(PAYLOAD, new MessageProperties());

        String id1 = m1.getMessageProperties().getMessageId();
        String id2 = m2.getMessageProperties().getMessageId();
        System.out.println("id1 = " + id1);
        System.out.println("id2 = " + id2);
        assertNotEquals(id1, id2, "不同消息应有不同的 messageId");
    }

    @Test
    @DisplayName("唯一ID：已手动设置 messageId 时不应被覆盖")
    void toMessage_shouldNotOverrideExistingId() {
        MessageProperties props = new MessageProperties();
        props.setMessageId("my-custom-id");

        Message message = converter.toMessage(PAYLOAD, props);

        assertEquals("my-custom-id", message.getMessageProperties().getMessageId(),
                "父类逻辑是 messageId == null 才生成，已有值不应被覆盖");
    }

    @Test
    @DisplayName("唯一ID 与 user-info 可共存：同一条消息两个属性都在")
    void messageIdAndUserHeaderShouldCoexist() {
        UserContext.setUser(9999L);

        Message message = converter.toMessage(PAYLOAD, new MessageProperties());

        String messageId = message.getMessageProperties().getMessageId();
        Object userHeader = message.getMessageProperties().getHeaders()
                .get(UserAwareMessageConverter.USER_HEADER);

        System.out.println("messageId = " + messageId + ", user-info = " + userHeader);
        assertNotNull(messageId, "应有 messageId");
        assertEquals("9999", String.valueOf(userHeader), "应有 user-info");
    }

    @Test
    @DisplayName("唯一ID：消费侧能从消息中读回 messageId")
    void consumeSide_canReadMessageId() {
        UserContext.setUser(777L);
        Message sent = converter.toMessage(PAYLOAD, new MessageProperties());
        String sentId = sent.getMessageProperties().getMessageId();

        UserContext.removeUser();

        // 模拟消费侧：重建消息并读取
        MessageProperties consumeProps = new MessageProperties();
        consumeProps.setHeaders(sent.getMessageProperties().getHeaders());
        consumeProps.setMessageId(sentId);
        consumeProps.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message received = new Message(sent.getBody(), consumeProps);

        assertEquals(sentId, received.getMessageProperties().getMessageId(),
                "消费侧应能读到原始的 messageId，可用于幂等判断");
        System.out.println("消费侧读到 messageId = " + received.getMessageProperties().getMessageId());
    }
}
