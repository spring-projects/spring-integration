/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.handler.support;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import org.springframework.core.MethodParameter;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.expression.Expression;
import org.springframework.integration.annotation.Payloads;
import org.springframework.integration.util.AbstractExpressionEvaluator;
import org.springframework.messaging.Message;
import org.springframework.messaging.handler.invocation.HandlerMethodArgumentResolver;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * The {@link HandlerMethodArgumentResolver} for resolving a {@link Collection}
 * of {@code payloads} or expression against each {@code payload}.
 * <p>
 * IMPORTANT: The {@link Message} for argument resolution must contain a {@code payload}
 * as {@link Collection} of {@link Message}s.
 *
 * @author Artem Bilan
 * @author WooSeung Kim
 *
 * @since 5.0
 */
public class PayloadsArgumentResolver extends AbstractExpressionEvaluator
		implements HandlerMethodArgumentResolver {

	private final Map<MethodParameter, Expression> expressionCache = new ConcurrentHashMap<>();

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		return parameter.hasParameterAnnotation(Payloads.class);
	}

	@Override
	@SuppressWarnings({"unchecked", "NullAway"})
	public @Nullable Object resolveArgument(MethodParameter parameter, Message<?> message) {
		Object payload = message.getPayload();
		Assert.state(payload instanceof Collection,
				"This Argument Resolver support only messages with payload as Collection<Message<?>>");
		Collection<Message<?>> messages = (Collection<Message<?>>) payload;

		Expression expression = this.expressionCache.computeIfAbsent(parameter, key -> {
			Payloads payloads = parameter.getParameterAnnotation(Payloads.class);
			String expressionString = payloads.value(); // never null - supportsParameter()
			if (StringUtils.hasText(expressionString)) {
				return EXPRESSION_PARSER.parseExpression("![payload." + expressionString + "]");
			}
			else {
				return null;
			}
		});

		if (expression != null) {
			return evaluateExpression(expression, messages, parameter.getParameterType());
		}
		else {
			try (Stream<Message<?>> messageStream = messages.stream()) {
				List<?> payloads = messageStream
						.map(Message::getPayload)
						.collect(Collectors.toList());
				return getEvaluationContext()
						.getTypeConverter()
						.convertValue(payloads,
								TypeDescriptor.forObject(payloads),
								TypeDescriptor.valueOf(parameter.getParameterType()));
			}

		}
	}

}
