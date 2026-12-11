/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.channel;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.PollableChannel;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.InstanceOfAssertFactories.type;
import static org.mockito.Mockito.mock;

/**
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author WooSeung Kim
 *
 * @since 6.1
 */
@SpringJUnitConfig
@DirtiesContext
public class PartitionedChannelTests {

	@Test
	void messagesAreProperlyPartitioned() throws InterruptedException {
		PartitionedChannel partitionedChannel =
				new PartitionedChannel(2, (message) -> message.getHeaders().get("partitionKey"));
		partitionedChannel.setBeanFactory(mock(BeanFactory.class));
		partitionedChannel.setBeanName("testPartitionedChannel");

		CountDownLatch handleLatch = new CountDownLatch(4);

		partitionedChannel.addInterceptor(new ExecutorChannelInterceptor() {

			@Override
			public void afterMessageHandled(Message<?> message, MessageChannel ch, MessageHandler h, Exception ex) {
				handleLatch.countDown();
			}

		});
		partitionedChannel.afterPropertiesSet();

		MultiValueMap<String, Message<?>> partitionedMessages = new LinkedMultiValueMap<>();

		Lock partitionsLock = new ReentrantLock();
		partitionedChannel.subscribe((message) -> {
			partitionsLock.lock();
			try {
				partitionedMessages.add(Thread.currentThread().getName(), message);
			}
			finally {
				partitionsLock.unlock();
			}
		});

		partitionedChannel.send(MessageBuilder.withPayload("test1").setHeader("partitionKey", "1").build());
		partitionedChannel.send(MessageBuilder.withPayload("test2").setHeader("partitionKey", "2").build());
		partitionedChannel.send(MessageBuilder.withPayload("test3").setHeader("partitionKey", "2").build());
		partitionedChannel.send(MessageBuilder.withPayload("test4").setHeader("partitionKey", "1").build());

		assertThat(handleLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(partitionedMessages).hasSize(2);
		partitionedMessages.values()
				.forEach(messagesInPartition -> {
					assertThat(messagesInPartition).hasSize(2);
					assertThat(messagesInPartition.get(0).getHeaders().get("partitionKey"))
							.isEqualTo(messagesInPartition.get(1).getHeaders().get("partitionKey"));
				});

		HashSet<String> allocatedPartitions = new HashSet<>(partitionedMessages.keySet());
		partitionedMessages.clear();

		CountDownLatch anotherHandleLatch = new CountDownLatch(1);

		partitionedChannel.addInterceptor(new ExecutorChannelInterceptor() {

			@Override
			public void afterMessageHandled(Message<?> message, MessageChannel ch, MessageHandler h, Exception ex) {
				anotherHandleLatch.countDown();
			}

		});

		partitionedChannel.send(MessageBuilder.withPayload("test4").setHeader("partitionKey", "3").build());

		assertThat(anotherHandleLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(partitionedMessages).hasSize(1);
		String partitionForLastMessage = partitionedMessages.keySet().iterator().next();
		assertThat(partitionForLastMessage).isIn(allocatedPartitions);

		List<?> partitionExecutors = TestUtils.getPropertyValue(partitionedChannel, "dispatcher.executors");
		BlockingQueue<?> workQueue = ((ThreadPoolExecutor) partitionExecutors.get(0)).getQueue();

		assertThat(workQueue).isInstanceOf(SynchronousQueue.class);

		partitionedChannel.destroy();
	}

	@Autowired
	@Qualifier("someFlow.input")
	MessageChannel inputChannel;

	@Autowired
	PollableChannel resultChannel;

	@Autowired
	PartitionedChannel testChannel;

	@Test
	@SuppressWarnings({ "unchecked", "rawtypes" })
	void messagesArePartitionedByCorrelationId() {
		this.inputChannel.send(new GenericMessage<>(IntStream.range(0, 5).toArray()));

		Message<?> receive = this.resultChannel.receive(10_000);

		assertThat(receive).isNotNull()
				.extracting(Message::getPayload)
				.asInstanceOf(InstanceOfAssertFactories.LIST)
				.hasSize(5);

		Set<String> strings = new HashSet<>((Collection<? extends String>) receive.getPayload());
		assertThat(strings).hasSize(1)
				.allMatch(value -> value.startsWith("testChannel-partition-thread-"));

		List<?> partitionExecutors = TestUtils.<List>getPropertyValue(this.testChannel, "dispatcher.executors");
		BlockingQueue<?> workQueue = ((ThreadPoolExecutor) partitionExecutors.get(0)).getQueue();

		assertThat(workQueue)
				.asInstanceOf(type(LinkedBlockingQueue.class))
				.extracting(LinkedBlockingQueue::remainingCapacity)
				.isEqualTo(1);


		Message<String> messageWithIntMinValueHash =
				MessageBuilder.withPayload("Integer.MIN_VALUE")
						.setCorrelationId("polygenelubricants") // Yields Integer.MIN_VALUE for hashCode
						.build();

		// Previously it failed with
		// Caused by: java.lang.IndexOutOfBoundsException: Index -2 out of bounds for length 9
		assertThatNoException()
				.isThrownBy(() -> this.testChannel.send(messageWithIntMinValueHash));
	}

	@Test
	void concurrentFirstSendsAreDispatched() throws Exception {
		ExecutorService senders = Executors.newFixedThreadPool(8);
		try {
			for (int round = 0; round < 100; round++) {
				PartitionedChannel partitionedChannel =
						new PartitionedChannel(3, (message) -> message.getHeaders().get("partitionKey"));
				partitionedChannel.setBeanFactory(mock());
				partitionedChannel.setBeanName("testPartitionedChannel");
				partitionedChannel.afterPropertiesSet();
				List<Message<?>> messages = IntStream.range(0, 8)
						.<Message<?>>mapToObj((i) -> MessageBuilder.withPayload("test" + i)
								.setHeader("partitionKey", i)
								.build())
						.toList();
				BlockingQueue<Message<?>> received = new LinkedBlockingQueue<>();
				CountDownLatch handleLatch = new CountDownLatch(messages.size());
				partitionedChannel.subscribe((message) -> {
					received.add(message);
					handleLatch.countDown();
				});
				try {
					CountDownLatch startLatch = new CountDownLatch(1);
					List<Future<Boolean>> sends = messages.stream()
							.map((message) -> senders.submit(() -> {
								startLatch.await();
								return partitionedChannel.send(message);
							}))
							.toList();
					startLatch.countDown();

					for (Future<Boolean> send : sends) {
						assertThat(send.get(10, TimeUnit.SECONDS)).isTrue();
					}
					assertThat(handleLatch.await(10, TimeUnit.SECONDS)).isTrue();
					assertThat(received).containsExactlyInAnyOrderElementsOf(messages);
				}
				finally {
					partitionedChannel.destroy();
				}
			}
		}
		finally {
			senders.shutdownNow();
		}
	}

	@Configuration
	@EnableIntegration
	public static class TestConfiguration {

		@Bean
		IntegrationFlow someFlow() {
			return f -> f
					.split()
					.channel(c -> c.partitioned("testChannel", 9).workerQueueSize(1))
					.transform(p -> Thread.currentThread().getName())
					.aggregate()
					.channel(c -> c.queue("resultChannel"));
		}

	}

}
