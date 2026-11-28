package com.hmall.trade.listener;

import com.hmall.api.client.PayClient;
import com.hmall.api.dto.PayOrderDTO;
import com.hmall.trade.constants.MQConstants;
import com.hmall.trade.domain.po.Order;
import com.hmall.trade.service.IOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.ExchangeTypes;
import org.springframework.amqp.rabbit.annotation.Exchange;
import org.springframework.amqp.rabbit.annotation.Queue;
import org.springframework.amqp.rabbit.annotation.QueueBinding;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderDelayMessageListener {

    private final IOrderService orderService;
    private final PayClient payClient;

    @RabbitListener(bindings = @QueueBinding(
            value = @Queue(name = MQConstants.DELAY_ORDER_QUEUE_NAME),
             exchange = @Exchange(name = MQConstants.DELAY_EXCHANGE_NAME, delayed = "true", type = ExchangeTypes.DIRECT),
            key = MQConstants.DELAY_ORDER_KEY
    ))
    public void listenOrderDelayMessage(Long orderId) {
        try {
            log.info("收到订单延迟检查消息，orderId={}", orderId);
            // 1. 查询订单
            Order order = orderService.getById(orderId);
            // 2. 订单不存在 或 已不是未支付状态 → 不需要处理
            if (order == null || order.getStatus() != 1) {
                return;
            }
            // 3. 未支付 → 查询支付流水
            PayOrderDTO payOrder = payClient.queryPayOrderByBizOrderNo(orderId);
            // 4. 判断支付状态
            if (payOrder != null && payOrder.getStatus() == 3) {
                // 4.1 已支付（可能是消息丢失导致未更新），补偿更新订单状态
                log.info("延迟任务：检测到订单已支付但状态未更新，orderId={}", orderId);
                orderService.markOrderPaySuccess(orderId);
            } else if (payOrder != null) {
                // 4.2 支付单存在但非成功状态（未支付/已关闭），安全取消订单
                log.info("延迟任务：检测到订单超时未支付，取消订单，orderId={}", orderId);
                orderService.cancelOrder(orderId);
            } else {
                // 4.3 payOrder == null → 未生成支付单 或 服务降级查询失败 → 不乱取消，留下日志
                log.warn("延迟任务：未查询到支付单，暂不取消订单，orderId={}", orderId);
            }
        } catch (Exception e) {
            log.error("延迟任务：处理订单超时检查异常，orderId={}", orderId, e);
        }
    }
}