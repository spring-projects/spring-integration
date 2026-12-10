/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.channel;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.beans.DirectFieldAccessor;
import org.springframework.context.Lifecycle;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.log.LogAccessor;
import org.springframework.integration.context.IntegrationContextUtils;
import org.springframework.integration.dispatcher.RoundRobinLoadBalancingStrategy;
import org.springframework.integration.dispatcher.UnicastingDispatcher;
import org.springframework.integration.endpoint.EventDrivenConsumer;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.util.ReflectionUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Mark Fisher
 * @author Oleg Zhurakousky
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author Oleksii Fenin
 */
class DirectChannelTests {

	@Test
	void testSend() {
		DirectChannel channel = new DirectChannel();
		LogAccessor logger = spy(TestUtils.<LogAccessor>getPropertyValue(channel, "logger"));
		when(logger.isDebugEnabled()).thenReturn(true);
		new DirectFieldAccessor(channel).setPropertyValue("logger", logger);
		ThreadNameExtractingTestTarget target = new ThreadNameExtractingTestTarget();
		channel.subscribe(target);
		GenericMessage<String> message = new GenericMessage<>("test");
		assertThat(channel.send(message)).isTrue();
		assertThat(target.threadName).isEqualTo(Thread.currentThread().getName());
		DirectFieldAccessor channelAccessor = new DirectFieldAccessor(channel);
		UnicastingDispatcher dispatcher = (UnicastingDispatcher) channelAccessor.getPropertyValue("dispatcher");
		DirectFieldAccessor dispatcherAccessor = new DirectFieldAccessor(dispatcher);
		Object loadBalancingStrategy = dispatcherAccessor.getPropertyValue("loadBalancingStrategy");
		assertThat(loadBalancingStrategy instanceof RoundRobinLoadBalancingStrategy).isTrue();
		ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
		verify(logger, times(2)).debug(captor.capture());
		List<String> logs = captor.getAllValues();
		assertThat(logs.size()).isEqualTo(2);
		assertThat(logs.get(0)).startsWith("preSend");
		assertThat(logs.get(1)).startsWith("postSend");
	}

	@Test
	void testSendPerfOneHandler() {
		/*
		 *  INT-3308 - used to run 12 million/sec
		 *  1. optimize for single handler 20 million/sec
		 *  2. Don't iterate over empty datatypes 23 million/sec
		 *  3. Don't iterate over empty interceptors 31 million/sec
		 *  4. Move single handler optimization to dispatcher 34 million/sec
		 *
		 *  29 million per second with increment counter in the handler
		 */
		DirectChannel channel = new DirectChannel();
		final AtomicInteger count = new AtomicInteger();
		channel.subscribe(message -> count.incrementAndGet());
		GenericMessage<String> message = new GenericMessage<>("test");
		assertThat(channel.send(message)).isTrue();
		for (int i = 0; i < 10000000; i++) {
			channel.send(message);
		}
	}

	@Test
	void testSendPerfTwoHandlers() {
		/*
		 *  INT-3308 - used to run 6.4 million/sec
		 *  1. Skip empty iterators as above 7.2 million/sec
		 *  2. optimize for single handler 6.7 million/sec (small overhead added)
		 *  3. remove LB rwlock from UnicastingDispatcher 7.2 million/sec
		 *  4. Move single handler optimization to dispatcher 7.3 million/sec
		 */
		DirectChannel channel = new DirectChannel();
		final AtomicInteger count1 = new AtomicInteger();
		final AtomicInteger count2 = new AtomicInteger();
		channel.subscribe(message -> count1.incrementAndGet());
		channel.subscribe(message -> count2.getAndIncrement());
		GenericMessage<String> message = new GenericMessage<>("test");
		assertThat(channel.send(message)).isTrue();
		for (int i = 0; i < 10000000; i++) {
			channel.send(message);
		}
		assertThat(count1.get()).isEqualTo(5000001);
		assertThat(count2.get()).isEqualTo(5000000);
	}

	@Test
	void testSendPerfFixedSubscriberChannel() {
		/*
		 *  INT-3308 - 96 million/sec
		 *  NOTE: in order to get a measurable time, I had to add some code to the handler -
		 *  presumably the JIT compiler short circuited the call becaues it's a final field
		 *  and he knows the method does nothing.
		 *  Added the same code to the other tests for comparison.
		 */
		final AtomicInteger count = new AtomicInteger();
		FixedSubscriberChannel channel = new FixedSubscriberChannel(message -> count.incrementAndGet());
		GenericMessage<String> message = new GenericMessage<>("test");
		assertThat(channel.send(message)).isTrue();
		for (int i = 0; i < 100000000; i++) {
			channel.send(message, 0);
		}
	}

	@Test
	void testSendInSeparateThread() throws InterruptedException {
		CountDownLatch latch = new CountDownLatch(1);
		final DirectChannel channel = new DirectChannel();
		ThreadNameExtractingTestTarget target = new ThreadNameExtractingTestTarget(latch);
		channel.subscribe(target);
		final GenericMessage<String> message = new GenericMessage<>("test");
		new Thread((Runnable) () -> channel.send(message), "test-thread").start();
		latch.await(1000, TimeUnit.MILLISECONDS);
		assertThat(target.threadName).isEqualTo("test-thread");
	}

	@Test
	void testChannelCreationWithBeanDefinitionOverrideTrue() throws Exception {
		ClassPathXmlApplicationContext parentContext =
				new ClassPathXmlApplicationContext("parent-config.xml", getClass());
		MessageChannel parentChannelA = parentContext.getBean("parentChannelA", MessageChannel.class);
		MessageChannel parentChannelB = parentContext.getBean("parentChannelB", MessageChannel.class);

		ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext();
		context.setAllowBeanDefinitionOverriding(false);
		context.setConfigLocations("classpath:org/springframework/integration/channel/channel-override-config.xml");
		context.setParent(parentContext);
		Method method = ReflectionUtils.findMethod(ClassPathXmlApplicationContext.class, "obtainFreshBeanFactory");
		method.setAccessible(true);
		method.invoke(context);
		assertThat(context.containsBean("channelA")).isFalse();
		assertThat(context.containsBean("channelB")).isFalse();
		assertThat(context.containsBean("channelC")).isTrue();
		assertThat(context.containsBean("channelD")).isTrue();

		context.refresh();

		PublishSubscribeChannel channelEarly = context.getBean("channelEarly", PublishSubscribeChannel.class);

		assertThat(context.containsBean("channelA")).isTrue();
		assertThat(context.containsBean("channelB")).isTrue();
		assertThat(context.containsBean("channelC")).isTrue();
		assertThat(context.containsBean("channelD")).isTrue();
		EventDrivenConsumer consumerA = context.getBean("serviceA", EventDrivenConsumer.class);
		assertThat(TestUtils.<Object>getPropertyValue(consumerA, "inputChannel"))
				.isEqualTo(context.getBean("channelA"));
		assertThat(TestUtils.<String>getPropertyValue(consumerA, "handler.outputChannelName"))
				.isEqualTo("channelB");

		EventDrivenConsumer consumerB = context.getBean("serviceB", EventDrivenConsumer.class);
		assertThat(TestUtils.<Object>getPropertyValue(consumerB, "inputChannel"))
				.isEqualTo(context.getBean("channelB"));
		assertThat(TestUtils.<String>getPropertyValue(consumerB, "handler.outputChannelName"))
				.isEqualTo("channelC");

		EventDrivenConsumer consumerC = context.getBean("serviceC", EventDrivenConsumer.class);
		assertThat(TestUtils.<Object>getPropertyValue(consumerC, "inputChannel"))
				.isEqualTo(context.getBean("channelC"));
		assertThat(TestUtils.<String>getPropertyValue(consumerC, "handler.outputChannelName"))
				.isEqualTo("channelD");

		EventDrivenConsumer consumerD = context.getBean("serviceD", EventDrivenConsumer.class);
		assertThat(TestUtils.<Object>getPropertyValue(consumerD, "inputChannel"))
				.isEqualTo(parentChannelA);
		assertThat(TestUtils.<String>getPropertyValue(consumerD, "handler.outputChannelName"))
				.isEqualTo("parentChannelB");

		EventDrivenConsumer consumerE = context.getBean("serviceE", EventDrivenConsumer.class);
		assertThat(TestUtils.<Object>getPropertyValue(consumerE, "inputChannel"))
				.isEqualTo(parentChannelB);

		EventDrivenConsumer consumerF = context.getBean("serviceF", EventDrivenConsumer.class);
		assertThat(TestUtils.<Object>getPropertyValue(consumerF, "inputChannel")).isEqualTo(channelEarly);

		context.close();
		parentContext.close();
	}

	@Test
	void concurrentFirstSendDoesNotResetApplicationRunningState() throws Exception {
		AtomicReference<Thread> slowThread = new AtomicReference<>();
		CountDownLatch slowSendInContainsBean = new CountDownLatch(1);
		CountDownLatch releaseContainsBean = new CountDownLatch(1);
		CountDownLatch slowSendInIsRunning = new CountDownLatch(1);
		CountDownLatch releaseIsRunning = new CountDownLatch(1);
		GenericApplicationContext context = new GenericApplicationContext() {

			@Override
			public boolean containsBean(String name) {
				if (Thread.currentThread() == slowThread.get()) {
					slowSendInContainsBean.countDown();
					awaitLatch(releaseContainsBean);
				}
				return super.containsBean(name);
			}

		};
		context.registerBean(IntegrationContextUtils.APPLICATION_RUNNING_CONTROLLER_BEAN_NAME, Lifecycle.class,
				() -> new Lifecycle() {

					@Override
					public void start() {
					}

					@Override
					public void stop() {
					}

					@Override
					public boolean isRunning() {
						if (Thread.currentThread() == slowThread.get()) {
							slowSendInIsRunning.countDown();
							awaitLatch(releaseIsRunning);
						}
						return true;
					}

				});
		context.refresh();
		DirectChannel channel = new DirectChannel();
		channel.setBeanName("testChannel");
		channel.setBeanFactory(context.getBeanFactory());
		channel.setApplicationContext(context);
		channel.afterPropertiesSet();
		channel.subscribe(message -> {
		});

		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<Boolean> slowSend = executor.submit(() -> {
				slowThread.set(Thread.currentThread());
				return channel.send(new GenericMessage<>("slow"));
			});
			assertThat(slowSendInContainsBean.await(10, TimeUnit.SECONDS)).isTrue();

			assertThat(channel.send(new GenericMessage<>("fast"))).isTrue();
			assertThat(channel.isApplicationRunning()).isTrue();

			releaseContainsBean.countDown();
			assertThat(slowSendInIsRunning.await(10, TimeUnit.SECONDS)).isTrue();
			assertThat(channel.isApplicationRunning()).isTrue();

			releaseIsRunning.countDown();
			assertThat(slowSend.get(10, TimeUnit.SECONDS)).isTrue();
			assertThat(channel.isApplicationRunning()).isTrue();
		}
		finally {
			releaseContainsBean.countDown();
			releaseIsRunning.countDown();
			executor.shutdownNow();
			context.close();
		}
	}

	private static void awaitLatch(CountDownLatch latch) {
		try {
			assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	private static class ThreadNameExtractingTestTarget implements MessageHandler {

		private String threadName;

		private final CountDownLatch latch;

		ThreadNameExtractingTestTarget() {
			this(null);
		}

		ThreadNameExtractingTestTarget(@Nullable CountDownLatch latch) {
			this.latch = latch;
		}

		@Override
		public void handleMessage(Message<?> message) {
			this.threadName = Thread.currentThread().getName();
			if (this.latch != null) {
				this.latch.countDown();
			}
		}

	}

}
