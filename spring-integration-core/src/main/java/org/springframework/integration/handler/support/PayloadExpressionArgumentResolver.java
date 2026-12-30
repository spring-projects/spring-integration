/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.handler.support;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;

import org.springframework.core.MethodParameter;
import org.springframework.expression.Expression;
import org.springframework.integration.util.AbstractExpressionEvaluator;
import org.springframework.messaging.Message;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.invocation.HandlerMethodArgumentResolver;
import org.springframework.util.StringUtils;

/**
 * The {@link HandlerMethodArgumentResolver} for evaluating {@link Payload#expression()}
 * as a SpEL expression against {@code message} and converting result to expected parameter type.
 *
 * @author Artem Bilan
 * @author Gary Russell
 * @author WooSeung Kim
 *
 * @since 5.0
 *
 * @see org.springframework.messaging.handler.annotation.support.PayloadMethodArgumentResolver
 */
public class PayloadExpressionArgumentResolver extends AbstractExpressionEvaluator
		implements HandlerMethodArgumentResolver {

	private final Map<MethodParameter, Expression> expressionCache = new ConcurrentHashMap<>();

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		Payload ann = parameter.getParameterAnnotation(Payload.class);
		return ann != null && StringUtils.hasText(ann.expression());
	}

	@SuppressWarnings("NullAway") // dataflow analysis limitation, Payload never null
	@Override
	public @Nullable Object resolveArgument(MethodParameter parameter, Message<?> message) {
		Expression expression = this.expressionCache.computeIfAbsent(parameter, key -> {
			Payload ann = parameter.getParameterAnnotation(Payload.class);
			return EXPRESSION_PARSER.parseExpression(ann.expression()); // never null - supportsParameter()
		});
		return evaluateExpression(expression, message.getPayload(), parameter.getParameterType());
	}

}
