package com.hmall.search.listener;


import com.hmall.common.constants.MqConstants;
import com.hmall.search.service.ISearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.ExchangeTypes;
import org.springframework.amqp.rabbit.annotation.Exchange;
import org.springframework.amqp.rabbit.annotation.Queue;
import org.springframework.amqp.rabbit.annotation.QueueBinding;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Slf4j
@RequiredArgsConstructor
@Component
public class ItemSyncListener {

    private final ISearchService iSearchService;

    @RabbitListener(bindings = @QueueBinding(
            value = @Queue(name = MqConstants.ITEM_SYNC_QUEUE_NAME,durable = "true"),
            exchange = @Exchange(name = MqConstants.ITEM_EXCHANGE_NAME,type = ExchangeTypes.TOPIC),
            key = MqConstants.ITEM_SAVE_KEY
    ))
    public void handleSave(Long itemId) {

        if (itemId == null) {
            log.warn("新增商品消息，商品id为空");
            return;
        }

        try {
            log.info("收到新增商品消息，商品id：{}", itemId);
            iSearchService.syncItem(itemId);
        } catch (Exception e) {
            log.error("新增商品失败，商品id：{}", itemId, e);
            throw e;
        }
    }


    @RabbitListener(bindings = @QueueBinding(
            value = @Queue(name = MqConstants.ITEM_SYNC_QUEUE_NAME,durable = "true"),
            exchange = @Exchange(name = MqConstants.ITEM_EXCHANGE_NAME,type = ExchangeTypes.TOPIC),
            key = MqConstants.ITEM_DELETE_KEY
    ))
    public void handleDelete(Long itemId) {
        if (itemId == null) {
            return;
        }
        try {
            log.info("收到删除商品消息，商品id：{}", itemId);
            iSearchService.deleteItem(itemId);
        } catch (Exception e) {
            log.error("删除商品失败，商品id：{}", itemId, e);
            throw e;
        }
    }
}
