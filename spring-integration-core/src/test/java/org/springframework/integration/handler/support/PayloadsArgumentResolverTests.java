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
import org.springframework.integration.annotation.Payloads;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author WooSeung Kim
 *
 * @since 7.0.9
 */
class PayloadsArgumentResolverTests implements TestApplicationContextAware {

	@Test
	void concurrentFirstResolutionOfDistinctParameters() throws Exception {
		PayloadsArgumentResolver resolver = new PayloadsArgumentResolver();
		resolver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		resolver.afterPropertiesSet();

		Method method = Sample.class.getMethod("concat", List.class, List.class, List.class, List.class,
				List.class, List.class, List.class, List.class);
		int parameterCount = method.getParameterCount();
		Message<List<Message<String>>> group = new GenericMessage<>(List.of(new GenericMessage<>("payload")));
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
					return resolver.resolveArgument(parameter, group);
				}));
			}

			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();

			for (int i = 0; i < parameterCount; i++) {
				assertThat(results.get(i).get(10, TimeUnit.SECONDS)).isEqualTo(List.of("payload" + i));
			}
		}
		finally {
			executor.shutdownNow();
		}
	}

	private interface Sample {

		void concat(@Payloads("concat('0')") List<String> p0, @Payloads("concat('1')") List<String> p1,
				@Payloads("concat('2')") List<String> p2, @Payloads("concat('3')") List<String> p3,
				@Payloads("concat('4')") List<String> p4, @Payloads("concat('5')") List<String> p5,
				@Payloads("concat('6')") List<String> p6, @Payloads("concat('7')") List<String> p7);

	}

}
