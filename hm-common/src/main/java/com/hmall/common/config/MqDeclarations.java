package com.hmall.common.config;

import com.hmall.common.constants.MqConstants;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 商品同步链路的完整拓扑：两个业务队列 + 业务交换机 + 死信交换机 + 死信队列。
 * <p>
 * 为什么拆成两个队列：
 * 一个队列只能对应一套消费逻辑。如果 handleSave 和 handleDelete 都监听
 * {@code search.item.sync.queue}，RabbitMQ 会把它们当成同一队列上的两个
 * 竞争消费者，消息按轮询分发 —— 一条 item.save 有 50% 概率被 handleDelete
 * 消费，routing key 的区分被彻底抹掉（实测 6 条 item.save 有 3 条被当成删除）。
 * <p>
 * 为什么用 @Bean 而不是在 @RabbitListener 上写 @QueueBinding 注解：
 * 注解能声明队列的参数（.arguments 里可以塞 x-dead-letter-exchange），
 * 但写不了「另一套」拓扑 —— 死信交换机、死信队列、以及它们之间的 binding，
 * 结果就是一半靠注解一半靠代码，拓扑分散在两处、改一处忘一处。
 * 放在 @Bean 里 RabbitAdmin 会按类型把 Queue/Exchange/Binding 全部声明一遍，拓扑集中。
 * <p>
 * 本类通过 META-INF/spring.factories 装配。各服务的启动类扫描根是
 * com.hmall.item / com.hmall.search 等，扫不到 com.hmall.common，不注册就不生效。
 * <p>
 * cart/user/gateway 没引 spring-rabbit，靠 @ConditionalOnClass 跳过。
 */
@Configuration
@ConditionalOnClass({Queue.class, TopicExchange.class})
public class MqDeclarations {

    public static final String ITEM_DLX_EXCHANGE = "item.dlx";
    public static final String ITEM_DEAD_QUEUE = "search.item.sync.dead.queue";
    public static final String ITEM_DEAD_KEY = "item.dead";

    // ---------- 正常链路 ----------

    /**
     * 新增/更新商品队列。声明 x-dead-letter-exchange 后，消息被 reject 且不重回队列时
     * RabbitMQ 会自动把它转发到 item.dlx，再由 item.dead 这个 routingKey 进入死信队列。
     * <p>
     * 这里正是「重试 3 次仍失败」的唯一退路：
     * Boot 的 retry 耗尽后由 RejectAndDontRequeueRecoverer 抛 AmqpRejectAndDontRequeueException，
     * 容器对该异常只 basicNack(requeue=false)，没有 DLX 这条消息就永久消失。
     */
    @Bean
    public Queue itemSaveQueue() {
        return QueueBuilder.durable(MqConstants.ITEM_SAVE_QUEUE_NAME)
                .deadLetterExchange(ITEM_DLX_EXCHANGE)
                .deadLetterRoutingKey(ITEM_DEAD_KEY)
                .build();
    }

    /**
     * 删除商品队列，同样带死信参数。
     * 删除失败（ES 不可用等）不能静默吞掉，否则索引里会留下已经下架的商品。
     */
    @Bean
    public Queue itemDeleteQueue() {
        return QueueBuilder.durable(MqConstants.ITEM_DELETE_QUEUE_NAME)
                .deadLetterExchange(ITEM_DLX_EXCHANGE)
                .deadLetterRoutingKey(ITEM_DEAD_KEY)
                .build();
    }

    @Bean
    public TopicExchange itemExchange() {
        return new TopicExchange(MqConstants.ITEM_EXCHANGE_NAME, true, false);
    }

    @Bean
    public Binding itemSaveBinding(@Qualifier("itemSaveQueue") Queue itemSaveQueue,
                                   @Qualifier("itemExchange") TopicExchange itemExchange) {
        return BindingBuilder.bind(itemSaveQueue).to(itemExchange).with(MqConstants.ITEM_SAVE_KEY);
    }

    @Bean
    public Binding itemDeleteBinding(@Qualifier("itemDeleteQueue") Queue itemDeleteQueue,
                                     @Qualifier("itemExchange") TopicExchange itemExchange) {
        return BindingBuilder.bind(itemDeleteQueue).to(itemExchange).with(MqConstants.ITEM_DELETE_KEY);
    }

    // ---------- 死信链路 ----------

    @Bean
    public DirectExchange itemDlxExchange() {
        return new DirectExchange(ITEM_DLX_EXCHANGE, true, false);
    }

    /**
     * 死信队列。刻意不设 TTL，失败消息留在里面等人排查后再手动重放，
     * 设了 TTL 等于换个地方继续丢消息。
     */
    @Bean
    public Queue itemDeadQueue() {
        return QueueBuilder.durable(ITEM_DEAD_QUEUE).build();
    }

    @Bean
    public Binding itemDeadBinding(@Qualifier("itemDeadQueue") Queue itemDeadQueue,
                                   @Qualifier("itemDlxExchange") DirectExchange itemDlxExchange) {
        return BindingBuilder.bind(itemDeadQueue).to(itemDlxExchange).with(ITEM_DEAD_KEY);
    }
}
