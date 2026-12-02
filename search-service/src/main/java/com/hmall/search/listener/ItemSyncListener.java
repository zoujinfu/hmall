package com.hmall.search.listener;


import com.hmall.common.constants.MqConstants;
import com.hmall.search.service.ISearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 商品变更消息的消费端。
 * <p>
 * 两个方法必须监听「不同的」队列：
 * 如果都写 {@code queues = 同一个队列}，RabbitMQ 视它们为同一队列上的两个竞争消费者，
 * 消息按轮询随机分发，routing key 的区分完全失效 —— 一条 item.save 会有一半概率
 * 被 handleDelete 执行（实测 6 条 item.save 有 3 条走了删除逻辑，把索引文档删了）。
 * <p>
 * 队列本身由 hm-common 的 MqDeclarations 声明（带死信参数），这里只负责订阅，
 * 不要在注解上再写 @QueueBinding，否则两套拓扑会互相覆盖。
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class ItemSyncListener {

    private final ISearchService iSearchService;

    /**
     * 新增 / 更新 / 上下架。走 syncItem：它从 item-service 回查数据库最新状态，
     * 已下架的商品会被转成删除，天然幂等。
     */
    @RabbitListener(queues = MqConstants.ITEM_SAVE_QUEUE_NAME)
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


    /**
     * 删除。必须用 deleteStrict 而不是 deleteItem：
     * deleteItem 会把 ElasticsearchException 和 IOException 全部吞掉只打日志，
     * 消息随即被 ack，删除失败的消息既不会重试也不会进死信，索引里永久留下脏数据。
     */
    @RabbitListener(queues = MqConstants.ITEM_DELETE_QUEUE_NAME)
    public void handleDelete(Long itemId) {
        if (itemId == null) {
            return;
        }
        try {
            log.info("收到删除商品消息，商品id：{}", itemId);
            iSearchService.deleteStrict(itemId);
        } catch (Exception e) {
            log.error("删除商品失败，商品id：{}", itemId, e);
            throw e;
        }
    }
}
