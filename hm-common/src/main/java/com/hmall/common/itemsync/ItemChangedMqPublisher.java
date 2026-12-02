package com.hmall.common.itemsync;

import com.hmall.common.constants.MqConstants;
import com.hmall.common.exception.BizIllegalException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 把商品变更事件翻译成 MQ 消息。
 * <p>
 * 注意：本类不加 @Component。各服务的扫描根是 com.hmall.item / com.hmall.search 等，
 * 本来就扫不到 com.hmall.common，标 @Component 也不会被注册。
 * 它由 ItemChangeAspectConfig 通过 @Bean 装配，那条路径才是实际生效的。
 */
@Slf4j
@RequiredArgsConstructor
public class ItemChangedMqPublisher {

    private final RabbitTemplate rabbitTemplate;

    /**
     * AFTER_COMMIT：DB 提交后才发，避免「消息发了但事务回滚」。
     * fallbackExecution = true：调用方没有事务时（当前 Controller 层就没有 @Transactional）也要发，
     * 否则事件会被静默丢弃 —— 这个默认值是 false，最容易踩。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onItemChanged(ItemChangedEvent event) {
        String routingKey = event.getKind() == ItemChange.Kind.DELETE
                ? MqConstants.ITEM_DELETE_KEY
                : MqConstants.ITEM_SAVE_KEY;
        CorrelationData correlation = new CorrelationData(String.valueOf(event.getItemId()));
        try {
            rabbitTemplate.convertAndSend(
                    MqConstants.ITEM_EXCHANGE_NAME, routingKey, event.getItemId(), correlation);
            log.info("商品变更消息已发送, 商品id: {}, key: {}", event.getItemId(), routingKey);
        } catch (Exception e) {
            // 事务已提交，抛异常回滚不了 DB，但必须让它冒出去（HTTP 500 / 上游感知），
            // 而不是原来的 log.error 之后当作成功返回。
            log.error("商品变更消息发送失败, key = {}, 商品id: {}", routingKey, event.getItemId(), e);
            throw new BizIllegalException("商品变更消息发送失败, 商品id = " + event.getItemId(), e);
        }
    }
}
