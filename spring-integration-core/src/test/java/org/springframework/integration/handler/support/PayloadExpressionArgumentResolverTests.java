/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.handler.support;

import java.util.concurrent.ConcurrentMap;

import org.junit.jupiter.api.Test;

import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.SynthesizingMethodParameter;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author WooSeung Kim
 *
 * @since 7.0.9
 */
class PayloadExpressionArgumentResolverTests implements TestApplicationContextAware {

	@Test
	void payloadExpressionCacheIsConcurrent() throws Exception {
		PayloadExpressionArgumentResolver resolver = new PayloadExpressionArgumentResolver();
		resolver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		resolver.afterPropertiesSet();

		MethodParameter parameter = new SynthesizingMethodParameter(Sample.class.getMethod("single", String.class), 0);
		assertThat(resolver.resolveArgument(parameter, new GenericMessage<>("payload"))).isEqualTo("PAYLOAD");
		assertThat(TestUtils.<Object>getPropertyValue(resolver, "expressionCache"))
				.isInstanceOf(ConcurrentMap.class);
	}

	private interface Sample {

		void single(@Payload("toUpperCase()") String value);

	}

}
