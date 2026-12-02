package com.hmall.common.itemsync;

import com.hmall.common.exception.BizIllegalException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;

import java.lang.reflect.Method;

@Slf4j
@Aspect
@RequiredArgsConstructor
public class ItemChangeAspect {

    private final ApplicationEventPublisher publisher;

    private final ExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer nameDiscoverer = new DefaultParameterNameDiscoverer();

    @Around("@annotation(itemChange)")
    public Object around(ProceedingJoinPoint pjp, ItemChange itemChange) throws Throwable {
        Object result = pjp.proceed();

        Long itemId = evaluateId(pjp, itemChange.id());
        if (itemId == null) {
            // 原来是 log.warn 后 return —— 这是静默不一致的最大来源，改成大声失败
            throw new BizIllegalException("商品变更事件解析商品id失败, expression = " + itemChange.id());
        }
        // 只发事件，真正发 MQ 在事务提交后由监听器做
        publisher.publishEvent(new ItemChangedEvent(itemId, itemChange.value()));
        return result;
    }

    private Long evaluateId(ProceedingJoinPoint pjp, String expression) {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        Method method = signature.getMethod();
        MethodBasedEvaluationContext ctx =
                new MethodBasedEvaluationContext(pjp.getTarget(), method, pjp.getArgs(), nameDiscoverer);
        return parser.parseExpression(expression).getValue(ctx, Long.class);
    }
}