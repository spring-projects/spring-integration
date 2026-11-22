/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.handler.support;

import java.util.List;
import java.util.concurrent.ConcurrentMap;

import org.junit.jupiter.api.Test;

import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.SynthesizingMethodParameter;
import org.springframework.integration.annotation.Payloads;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author WooSeung Kim
 *
 * @since 7.0.9
 */
class PayloadsArgumentResolverTests implements TestApplicationContextAware {

	@Test
	void payloadsExpressionCacheIsConcurrent() throws Exception {
		PayloadsArgumentResolver resolver = new PayloadsArgumentResolver();
		resolver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		resolver.afterPropertiesSet();

		MethodParameter parameter = new SynthesizingMethodParameter(Sample.class.getMethod("group", List.class), 0);
		var group = new GenericMessage<>(List.of(new GenericMessage<>("payload")));
		assertThat(resolver.resolveArgument(parameter, group)).isEqualTo(List.of("PAYLOAD"));
		assertThat(TestUtils.<Object>getPropertyValue(resolver, "expressionCache"))
				.isInstanceOf(ConcurrentMap.class);
	}

	private interface Sample {

		void group(@Payloads("toUpperCase()") List<String> values);

	}

}
