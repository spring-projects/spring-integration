/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.handler.support;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.SynthesizingMethodParameter;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;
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
	void concurrentFirstResolutionOfDistinctParameters() throws Exception {
		PayloadExpressionArgumentResolver resolver = new PayloadExpressionArgumentResolver();
		resolver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		resolver.afterPropertiesSet();

		Method method = Sample.class.getMethod("concat", String.class, String.class, String.class, String.class,
				String.class, String.class, String.class, String.class);
		int parameterCount = method.getParameterCount();
		Message<String> message = new GenericMessage<>("payload");
		CountDownLatch ready = new CountDownLatch(parameterCount);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(parameterCount);
		try {
			List<Future<Object>> results = new ArrayList<>();
			for (int i = 0; i < parameterCount; i++) {
				MethodParameter parameter = new SynthesizingMethodParameter(method, i);
				results.add(executor.submit(() -> {
					ready.countDown();
					start.await();
					return resolver.resolveArgument(parameter, message);
				}));
			}

			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();

			for (int i = 0; i < parameterCount; i++) {
				assertThat(results.get(i).get(10, TimeUnit.SECONDS)).isEqualTo("payload" + i);
			}
		}
		finally {
			executor.shutdownNow();
		}
	}

	private interface Sample {

		void concat(@Payload("concat('0')") String p0, @Payload("concat('1')") String p1,
				@Payload("concat('2')") String p2, @Payload("concat('3')") String p3,
				@Payload("concat('4')") String p4, @Payload("concat('5')") String p5,
				@Payload("concat('6')") String p6, @Payload("concat('7')") String p7);

	}

}
