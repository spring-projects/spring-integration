/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.jdbc;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.context.IntegrationContextUtils;
import org.springframework.integration.handler.DelayHandler;
import org.springframework.integration.jdbc.store.JdbcMessageStore;
import org.springframework.integration.store.MessageGroup;
import org.springframework.integration.store.MessageGroupStore;
import org.springframework.integration.store.SimpleMessageGroup;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.integration.util.UUIDConverter;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.PollableChannel;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.awaitility.Awaitility.await;

/**
 * @author Artem Bilan
 * @author Gary Russell
 * @author Glenn Renfro
 * @author Tanishq Choudhary
 */
public class DelayerHandlerRescheduleIntegrationTests implements TestApplicationContextAware {

	public static final String DELAYER_ID = "delayerWithJdbcMS";

	public static EmbeddedDatabase dataSource;

	@BeforeAll
	public static void init() {
		dataSource = new EmbeddedDatabaseBuilder()
				.setType(EmbeddedDatabaseType.H2)
				.addScript("classpath:/org/springframework/integration/jdbc/schema-drop-h2.sql")
				.addScript("classpath:/org/springframework/integration/jdbc/schema-h2.sql")
				.build();
	}

	@AfterAll
	public static void destroy() {
		dataSource.shutdown();
	}

	@Test
	public void testDelayerHandlerRescheduleWithJdbcMessageStore() throws Exception {
		AbstractApplicationContext context =
				new ClassPathXmlApplicationContext("DelayerHandlerRescheduleIntegrationTests-context.xml", getClass());
		MessageChannel input = context.getBean("input", MessageChannel.class);
		MessageGroupStore messageStore = context.getBean("messageStore", MessageGroupStore.class);

		ClassLoader messageStoreDeserializerClassLoader =
				TestUtils.getPropertyValue(messageStore, "deserializer.defaultDeserializerClassLoader");
		assertThat(messageStoreDeserializerClassLoader).isSameAs(context.getClassLoader());
		assertThat(messageStore.getMessageGroupCount()).isEqualTo(0);
		Message<String> message1 = MessageBuilder.withPayload("test1").build();
		input.send(message1);
		input.send(MessageBuilder.withPayload("test2").build());

		// Emulate restart and check DB state before next start
		// Interrupt taskScheduler as quickly as possible
		ThreadPoolTaskScheduler taskScheduler =
				(ThreadPoolTaskScheduler) IntegrationContextUtils.getTaskScheduler(context);
		taskScheduler.shutdown();
		taskScheduler.getScheduledExecutor().awaitTermination(10, TimeUnit.SECONDS);
		context.close();

		assertThatIllegalStateException()
				.isThrownBy(() -> context.getBean("input", MessageChannel.class))
				.withMessageContaining("BeanFactory not initialized or already closed - call 'refresh'");

		String delayerMessageGroupId = UUIDConverter.getUUID(DELAYER_ID + ".messageGroupId").toString();

		assertThat(messageStore.getMessageGroupCount()).isEqualTo(1);
		assertThat(messageStore.iterator().next().getGroupId()).isEqualTo(delayerMessageGroupId);
		assertThat(messageStore.messageGroupSize(delayerMessageGroupId)).isEqualTo(2);
		assertThat(messageStore.getMessageCountForAllMessageGroups()).isEqualTo(2);
		MessageGroup messageGroup = messageStore.getMessageGroup(delayerMessageGroupId);
		// Ensure that with the lazyLoadMessageGroups = false the MessageStore doesn't return PersistentMessageGroup
		assertThat(messageGroup).isInstanceOf(SimpleMessageGroup.class);
		Message<?> messageInStore = messageGroup.getMessages().iterator().next();
		Object payload = messageInStore.getPayload();

		//INT-3049
		assertThat(payload instanceof DelayHandler.DelayedMessageWrapper).isTrue();
		assertThat(((DelayHandler.DelayedMessageWrapper) payload).getOriginal()).isEqualTo(message1);

		context.refresh();

		PollableChannel output = context.getBean("output", PollableChannel.class);

		Message<?> message = output.receive(20000);
		assertThat(message).isNotNull();

		Object payload1 = message.getPayload();

		message = output.receive(20000);
		assertThat(message).isNotNull();
		Object payload2 = message.getPayload();
		assertThat(payload2).isNotSameAs(payload1);

		assertThat(messageStore.getMessageGroupCount()).isEqualTo(1);
		assertThat(messageStore.messageGroupSize(delayerMessageGroupId)).isEqualTo(0);
		context.close();
	}

	@Test
	public void testRollbackOnDelayerHandlerReleaseTask() throws Exception {
		AbstractApplicationContext context =
				new ClassPathXmlApplicationContext("DelayerHandlerRescheduleIntegrationTests-context.xml", getClass());
		MessageChannel input = context.getBean("transactionalDelayerInput", MessageChannel.class);

		MessageGroupStore messageStore = context.getBean("messageStore", MessageGroupStore.class);
		String delayerMessageGroupId = UUIDConverter.getUUID("transactionalDelayer.messageGroupId").toString();
		assertThat(messageStore.messageGroupSize(delayerMessageGroupId)).isEqualTo(0);

		input.send(MessageBuilder.withPayload("test").build());

		Thread.sleep(1000);

		assertThat(messageStore.messageGroupSize(delayerMessageGroupId)).isEqualTo(1);

		//To check that 'rescheduling' works in the transaction boundaries too
		context.close();
		context.refresh();

		assertThat(RollbackTxSync.latch.await(20, TimeUnit.SECONDS)).isTrue();

		//On transaction rollback the delayed Message should remain in the persistent MessageStore
		assertThat(messageStore.messageGroupSize(delayerMessageGroupId)).isEqualTo(1);
		context.close();
	}

	@Test
	public void testReleaseIsRetriedWithJdbcMessageStore() throws Exception {
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.initialize();
		AtomicInteger attempts = new AtomicInteger();
		CountDownLatch delivered = new CountDownLatch(1);
		DirectChannel output = new DirectChannel();
		output.subscribe(message -> {
			if (attempts.incrementAndGet() < 3) {
				throw new RuntimeException("intentional");
			}
			delivered.countDown();
		});

		JdbcMessageStore messageStore = new JdbcMessageStore(dataSource);
		DelayHandler delayHandler = new DelayHandler("retryDelayer.messageGroupId");
		delayHandler.setMessageStore(messageStore);
		delayHandler.setDefaultDelay(100);
		delayHandler.setRetryDelay(100);
		delayHandler.setOutputChannel(output);
		delayHandler.setTaskScheduler(taskScheduler);
		delayHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		delayHandler.setApplicationContext(TEST_INTEGRATION_CONTEXT);
		delayHandler.afterPropertiesSet();

		delayHandler.handleMessage(MessageBuilder.withPayload("test").build());

		assertThat(delivered.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(attempts.get()).isEqualTo(3);
		taskScheduler.destroy();
	}

	@Test
	public void testTransactionalReleaseStopsAtMaxAttempts() throws Exception {
		CountDownLatch exhausted = new CountDownLatch(1);
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		// The exception is thrown to the scheduler only when there are no more attempts.
		taskScheduler.setErrorHandler(ex -> exhausted.countDown());
		taskScheduler.initialize();
		AtomicInteger attempts = new AtomicInteger();
		DirectChannel output = new DirectChannel();
		output.subscribe(message -> {
			attempts.incrementAndGet();
			throw new RuntimeException("intentional");
		});

		JdbcMessageStore messageStore = new JdbcMessageStore(dataSource);
		DelayHandler delayHandler = new DelayHandler("maxAttemptsDelayer.messageGroupId");
		delayHandler.setMessageStore(messageStore);
		delayHandler.setDefaultDelay(100);
		delayHandler.setRetryDelay(100);
		delayHandler.setMaxAttempts(3);
		delayHandler.setDelayedAdviceChain(List.of(new TransactionInterceptor(
				(TransactionManager) new DataSourceTransactionManager(dataSource),
				new MatchAlwaysTransactionAttributeSource())));
		delayHandler.setOutputChannel(output);
		delayHandler.setTaskScheduler(taskScheduler);
		delayHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		delayHandler.setApplicationContext(TEST_INTEGRATION_CONTEXT);
		delayHandler.afterPropertiesSet();

		delayHandler.handleMessage(MessageBuilder.withPayload("test").build());

		assertThat(exhausted.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(attempts.get()).isEqualTo(3);
		assertThat(taskScheduler.getScheduledThreadPoolExecutor().getQueue()).isEmpty();
		assertThat(TestUtils.<Map<?, ?>>getPropertyValue(delayHandler, "deliveries")).isEmpty();
		assertThat(messageStore.messageGroupSize("maxAttemptsDelayer.messageGroupId")).isEqualTo(1);
		taskScheduler.destroy();
	}

	@Test
	public void testTransactionalRetrySkipsMessageReleasedByAnotherInstance() {
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.initialize();
		AtomicInteger attempts = new AtomicInteger();
		DirectChannel output = new DirectChannel();
		output.subscribe(message -> {
			attempts.incrementAndGet();
			throw new RuntimeException("intentional");
		});

		JdbcMessageStore messageStore = new JdbcMessageStore(dataSource) {

			@Override
			public Message<?> getMessageFromGroup(Object groupId, UUID messageId) {
				Message<?> message = super.getMessageFromGroup(groupId, messageId);
				if (attempts.get() > 0) {
					// Another instance releases the message right after it is loaded for the retry.
					removeMessageGroup(groupId);
				}
				return message;
			}

		};
		DelayHandler delayHandler = new DelayHandler("anotherInstanceDelayer.messageGroupId");
		delayHandler.setMessageStore(messageStore);
		delayHandler.setDefaultDelay(100);
		delayHandler.setRetryDelay(100);
		delayHandler.setDelayedAdviceChain(List.of(new TransactionInterceptor(
				(TransactionManager) new DataSourceTransactionManager(dataSource),
				new MatchAlwaysTransactionAttributeSource())));
		delayHandler.setOutputChannel(output);
		delayHandler.setTaskScheduler(taskScheduler);
		delayHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		delayHandler.setApplicationContext(TEST_INTEGRATION_CONTEXT);
		delayHandler.afterPropertiesSet();

		delayHandler.handleMessage(MessageBuilder.withPayload("test").build());

		// The first release and its only retry
		await().until(() -> taskScheduler.getScheduledThreadPoolExecutor().getCompletedTaskCount() == 2);
		assertThat(attempts.get()).isEqualTo(1);
		assertThat(taskScheduler.getScheduledThreadPoolExecutor().getQueue()).isEmpty();
		taskScheduler.destroy();
	}

	@SuppressWarnings("unused")
	private static class ExceptionMessageHandler implements MessageHandler {

		ExceptionMessageHandler() {
		}

		@Override
		public void handleMessage(Message<?> message) throws MessagingException {
			TransactionSynchronizationManager.registerSynchronization(new RollbackTxSync());
			throw new RuntimeException("intentional");
		}

	}

	private static class RollbackTxSync implements TransactionSynchronization {

		public static CountDownLatch latch = new CountDownLatch(2);

		RollbackTxSync() {
			super();
		}

		@Override
		public void afterCompletion(int status) {
			if (TransactionSynchronization.STATUS_ROLLED_BACK == status) {
				latch.countDown();
			}
		}

	}

}
