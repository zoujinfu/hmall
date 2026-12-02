package com.hmall.common.constants;

public interface MqConstants {

    // 商品同步ES
    String ITEM_EXCHANGE_NAME = "item.topic";

    /**
     * 新增/更新商品队列。
     * <p>
     * 必须和删除队列分开：两个 @RabbitListener 方法若监听同一个队列，
     * 它们是同一队列上的两个「竞争消费者」，消息按轮询随机分发，
     * routing key 的区分完全失效 —— 一条 item.save 会有一半概率进到删除逻辑里。
     */
    String ITEM_SAVE_QUEUE_NAME = "search.item.save.queue";

    /**
     * 删除商品队列。
     */
    String ITEM_DELETE_QUEUE_NAME = "search.item.delete.queue";

    String ITEM_SAVE_KEY = "item.save";

    String ITEM_DELETE_KEY = "item.delete";

}
