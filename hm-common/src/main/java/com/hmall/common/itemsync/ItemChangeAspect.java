package com.hmall.common.itemsync;

import com.hmall.common.constants.MqConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.info.ProjectInfoAutoConfiguration;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;

@Slf4j
@Aspect
@RequiredArgsConstructor
public class ItemChangeAspect {

    private final RabbitTemplate rabbitTemplate;

    private final ExpressionParser parser = new SpelExpressionParser();

    private final ParameterNameDiscoverer nameDiscoverer = new DefaultParameterNameDiscoverer();

    @Around("@annotation(itemChange)")
    public Object around(ProceedingJoinPoint pjp, ItemChange itemChange) throws Throwable {
        Object result = pjp.proceed();

        Long itemId = evaluateId(pjp, itemChange.id());

        if (itemId == null) {
            log.warn("商品变更注解中商品id为空, 商品变更消息发送失败");
            return result;
        }

        String routeingKey = itemChange.value() == ItemChange.Kind.DELETE
                ? MqConstants.ITEM_DELETE_KEY : MqConstants.ITEM_SAVE_KEY;

        try {
            rabbitTemplate.convertAndSend(MqConstants.ITEM_EXCHANGE_NAME, routeingKey, itemId);
            log.info("商品变更消息已发送, 商品id: {},key: {}", itemId, routeingKey);
        } catch (Exception e) {
            log.error("商品变更消息发送失败,key = {}, 商品id: {}", routeingKey, itemId, e);
        }
        return result;
    }

    private Long evaluateId(ProceedingJoinPoint pjp, String expression) {
        MethodSignature methodSignature = (MethodSignature) pjp.getSignature();
        Method method = methodSignature.getMethod();

        MethodBasedEvaluationContext ctx = new MethodBasedEvaluationContext(pjp.getTarget(),method,pjp.getArgs(),nameDiscoverer);
        return parser.parseExpression(expression).getValue(ctx, Long.class);
    }

}
