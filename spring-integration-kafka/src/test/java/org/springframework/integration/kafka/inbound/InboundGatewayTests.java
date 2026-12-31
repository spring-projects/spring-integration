/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.kafka.inbound;

import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.StaticMessageHeaderAccessor;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.handler.advice.ErrorMessageSendingRecoverer;
import org.springframework.integration.kafka.support.RawRecordHeaderErrorMessageStrategy;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.event.ConsumerPausedEvent;
import org.springframework.kafka.event.ConsumerResumedEvent;
import org.springframework.kafka.listener.AcknowledgingConsumerAwareMessageListener;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;
import org.springframework.kafka.requestreply.RequestReplyFuture;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.support.TopicPartitionOffset;
import org.springframework.kafka.support.converter.MessagingMessageConverter;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.support.ErrorMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.springframework.kafka.test.assertj.KafkaConditions.partition;
import static org.springframework.kafka.test.assertj.KafkaConditions.value;

/**
 *
 * @author Gary Russell
 * @author Artem Bilan
 * @author Urs Keller
 * @author Dongmin Kim
 * @author WooSeung Kim
 *
 * @since 5.4
 *
 */
@EmbeddedKafka(controlledShutdown = true,
		brokerPropertiesLocation = "classpath:/kafka-broker.properties",
		topics = {InboundGatewayTests.topic1,
				InboundGatewayTests.topic2,
				InboundGatewayTests.topic3,
				InboundGatewayTests.topic4,
				InboundGatewayTests.topic5,
				InboundGatewayTests.topic6,
				InboundGatewayTests.topic7,
				InboundGatewayTests.topic8,
				InboundGatewayTests.topic9})
class InboundGatewayTests {

	static final String topic1 = "testTopic1";

	static final String topic2 = "testTopic2";

	static final String topic3 = "testTopic3";

	static final String topic4 = "testTopic4";

	static final String topic5 = "testTopic5";

	static final String topic6 = "testTopic6";

	static final String topic7 = "testTopic7";

	static final String topic8 = "testTopic8";

	static final String topic9 = "testTopic9";

	@Test
	void testInbound(EmbeddedKafkaBroker embeddedKafka) throws Exception {
		Map<String, Object> consumerProps =
				KafkaTestUtils.consumerProps(embeddedKafka, "replyHandler1", false);
		consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		ConsumerFactory<Integer, String> cf2 = new DefaultKafkaConsumerFactory<>(consumerProps);
		Consumer<Integer, String> consumer = cf2.createConsumer();
		embeddedKafka.consumeFromAnEmbeddedTopic(consumer, topic2);

		Map<String, Object> props = KafkaTestUtils.consumerProps(embeddedKafka, "test1", false);
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		DefaultKafkaConsumerFactory<Integer, String> cf = new DefaultKafkaConsumerFactory<>(props);
		ContainerProperties containerProps = new ContainerProperties(topic1);
		containerProps.setIdleEventInterval(100L);
		containerProps.setPollTimeout(200L);
		KafkaMessageListenerContainer<Integer, String> container =
				new KafkaMessageListenerContainer<>(cf, containerProps);
		CountDownLatch pausedLatch = new CountDownLatch(1);
		CountDownLatch resumedLatch = new CountDownLatch(1);
		container.setApplicationEventPublisher(event -> {
			if (event instanceof ConsumerPausedEvent) {
				pausedLatch.countDown();
			}
			else if (event instanceof ConsumerResumedEvent) {
				resumedLatch.countDown();
			}
		});
		Map<String, Object> senderProps = KafkaTestUtils.producerProps(embeddedKafka);
		senderProps.put(ProducerConfig.LINGER_MS_CONFIG, 0);
		ProducerFactory<Integer, String> pf = new DefaultKafkaProducerFactory<>(senderProps);
		KafkaTemplate<Integer, String> template = new KafkaTemplate<>(pf);
		template.setDefaultTopic(topic1);
		KafkaInboundGateway<Integer, String, String> gateway = new KafkaInboundGateway<>(container, template);
		QueueChannel out = new QueueChannel();
		DirectChannel reply = new DirectChannel();
		gateway.setRequestChannel(out);
		gateway.setReplyChannel(reply);
		gateway.setBeanFactory(mock(BeanFactory.class));
		gateway.setReplyTimeout(30_000);
		gateway.afterPropertiesSet();
		gateway.setMessageConverter(new MessagingMessageConverter() {

			@Override
			public Message<?> toMessage(ConsumerRecord<?, ?> record, Object acknowledgment, Object con, Type type) {
				Message<?> message = super.toMessage(record, acknowledgment, con, type);
				return MessageBuilder.fromMessage(message)
						.setHeader("testHeader", "testValue")
						.setHeader(KafkaHeaders.REPLY_TOPIC, topic2)
						.setHeader(KafkaHeaders.REPLY_PARTITION, 1)
						.build();
			}

		});

		CountDownLatch onPartitionsAssignedCalledLatch = new CountDownLatch(1);

		gateway.setOnPartitionsAssignedSeekCallback((map, seekConsumer) -> onPartitionsAssignedCalledLatch.countDown());

		gateway.start();
		ContainerTestUtils.waitForAssignment(container, 2);

		template.sendDefault(0, 1487694048607L, 1, "foo");
		Message<?> received = out.receive(30_000);
		assertThat(received).isNotNull();

		MessageHeaders headers = received.getHeaders();
		assertThat(headers)
				.containsEntry(KafkaHeaders.RECEIVED_KEY, 1)
				.containsEntry(KafkaHeaders.RECEIVED_TOPIC, topic1)
				.containsEntry(KafkaHeaders.RECEIVED_PARTITION, 0)
				.containsEntry(KafkaHeaders.OFFSET, 0L)
				.containsEntry(KafkaHeaders.RECEIVED_TIMESTAMP, 1487694048607L)
				.containsEntry(KafkaHeaders.TIMESTAMP_TYPE, "CREATE_TIME")
				.containsEntry(KafkaHeaders.REPLY_TOPIC, topic2)
				.containsEntry("testHeader", "testValue");

		reply.send(MessageBuilder.withPayload("FOO").copyHeaders(headers).build());

		ConsumerRecord<Integer, String> record = KafkaTestUtils.getSingleRecord(consumer, topic2);
		assertThat(record).has(partition(1));
		assertThat(record).has(value("FOO"));
		assertThat(onPartitionsAssignedCalledLatch.await(10, TimeUnit.SECONDS)).isTrue();
		gateway.pause();
		assertThat(pausedLatch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(gateway.isPaused()).isTrue();
		gateway.resume();
		assertThat(resumedLatch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(gateway.isPaused()).isFalse();

		gateway.stop();
		consumer.close();
		pf.reset();
	}

	@Test
	void testInboundErrorRecover(EmbeddedKafkaBroker embeddedKafka) {
		Map<String, Object> consumerProps = KafkaTestUtils.consumerProps(embeddedKafka, "replyHandler2", false);
		consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		ConsumerFactory<Integer, String> cf2 = new DefaultKafkaConsumerFactory<>(consumerProps);
		Consumer<Integer, String> consumer = cf2.createConsumer();
		embeddedKafka.consumeFromAnEmbeddedTopic(consumer, topic4);

		Map<String, Object> props = KafkaTestUtils.consumerProps(embeddedKafka, "test2", false);
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		DefaultKafkaConsumerFactory<Integer, String> cf = new DefaultKafkaConsumerFactory<>(props);
		ContainerProperties containerProps = new ContainerProperties(topic3);
		KafkaMessageListenerContainer<Integer, String> container =
				new KafkaMessageListenerContainer<>(cf, containerProps);
		Map<String, Object> senderProps = KafkaTestUtils.producerProps(embeddedKafka);
		senderProps.put(ProducerConfig.LINGER_MS_CONFIG, 0);
		ProducerFactory<Integer, String> pf = new DefaultKafkaProducerFactory<>(senderProps);
		KafkaTemplate<Integer, String> template = new KafkaTemplate<>(pf);
		template.setDefaultTopic(topic3);
		KafkaInboundGateway<Integer, String, String> gateway = new KafkaInboundGateway<>(container, template);
		MessageChannel out = new DirectChannel() {

			@Override
			protected boolean doSend(Message<?> message, long timeout) {
				throw new RuntimeException("intended");
			}

		};
		QueueChannel errors = new QueueChannel();
		gateway.setRequestChannel(out);
		gateway.setErrorChannel(errors);
		gateway.setBeanFactory(mock(BeanFactory.class));
		gateway.setMessageConverter(new MessagingMessageConverter() {

			@Override
			public Message<?> toMessage(ConsumerRecord<?, ?> record, Object acknowledgment, Object con, Type type) {
				Message<?> message = super.toMessage(record, acknowledgment, con, type);
				return MessageBuilder.fromMessage(message)
						.setHeader("testHeader", "testValue")
						.setHeader(KafkaHeaders.REPLY_TOPIC, topic4)
						.setHeader(KafkaHeaders.REPLY_PARTITION, 1)
						.build();
			}

		});
		gateway.setReplyTimeout(30_000);
		gateway.setBindSourceRecord(true);
		gateway.afterPropertiesSet();
		gateway.start();
		ContainerTestUtils.waitForAssignment(container, 2);

		template.sendDefault(0, 1487694048607L, 1, "foo");
		ErrorMessage em = (ErrorMessage) errors.receive(30_000);
		assertThat(em).isNotNull();
		assertThat(em.getHeaders().get(KafkaHeaders.RAW_DATA)).isNotNull();
		Message<?> failed = ((MessagingException) em.getPayload()).getFailedMessage();
		assertThat(failed).isNotNull();
		assertThat(failed.getHeaders().get(IntegrationMessageHeaderAccessor.SOURCE_DATA))
				.isSameAs(em.getHeaders().get(KafkaHeaders.RAW_DATA));
		MessageChannel reply = (MessageChannel) em.getHeaders().getReplyChannel();
		MessageHeaders headers = failed.getHeaders();
		reply.send(MessageBuilder.withPayload("ERROR").copyHeaders(headers).build());

		assertThat(headers)
				.containsEntry(KafkaHeaders.RECEIVED_KEY, 1)
				.containsEntry(KafkaHeaders.RECEIVED_TOPIC, topic3)
				.containsEntry(KafkaHeaders.RECEIVED_PARTITION, 0)
				.containsEntry(KafkaHeaders.OFFSET, 0L)
				.containsEntry(KafkaHeaders.RECEIVED_TIMESTAMP, 1487694048607L)
				.containsEntry(KafkaHeaders.TIMESTAMP_TYPE, "CREATE_TIME")
				.containsEntry(KafkaHeaders.REPLY_TOPIC, topic4)
				.containsEntry("testHeader", "testValue");

		ConsumerRecord<Integer, String> record = KafkaTestUtils.getSingleRecord(consumer, topic4);
		assertThat(record).has(partition(1));
		assertThat(record).has(value("ERROR"));

		gateway.stop();
		consumer.close();
		pf.reset();
	}

	@Test
	void testInboundRetryErrorRecover(EmbeddedKafkaBroker embeddedKafka) {
		Map<String, Object> consumerProps = KafkaTestUtils.consumerProps(embeddedKafka, "replyHandler3", false);
		consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		ConsumerFactory<Integer, String> cf2 = new DefaultKafkaConsumerFactory<>(consumerProps);
		Consumer<Integer, String> consumer = cf2.createConsumer();
		embeddedKafka.consumeFromAnEmbeddedTopic(consumer, topic6);

		Map<String, Object> props = KafkaTestUtils.consumerProps(embeddedKafka, "test3", false);
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		DefaultKafkaConsumerFactory<Integer, String> cf = new DefaultKafkaConsumerFactory<>(props);
		ContainerProperties containerProps = new ContainerProperties(topic5);
		KafkaMessageListenerContainer<Integer, String> container =
				new KafkaMessageListenerContainer<>(cf, containerProps);
		Map<String, Object> senderProps = KafkaTestUtils.producerProps(embeddedKafka);
		ProducerFactory<Integer, String> pf = new DefaultKafkaProducerFactory<>(senderProps);
		KafkaTemplate<Integer, String> template = new KafkaTemplate<>(pf);
		template.setDefaultTopic(topic5);
		KafkaInboundGateway<Integer, String, String> gateway = new KafkaInboundGateway<>(container, template);
		MessageChannel out = new DirectChannel() {

			@Override
			protected boolean doSend(Message<?> message, long timeout) {
				throw new RuntimeException("intended");
			}

		};
		QueueChannel errors = new QueueChannel();
		gateway.setRequestChannel(out);
		gateway.setErrorChannel(errors);
		gateway.setBeanFactory(mock(BeanFactory.class));
		gateway.setMessageConverter(new MessagingMessageConverter() {

			@Override
			public Message<?> toMessage(ConsumerRecord<?, ?> record, Object acknowledgment, Object con, Type type) {
				Message<?> message = super.toMessage(record, acknowledgment, con, type);
				return MessageBuilder.fromMessage(message)
						.setHeader("testHeader", "testValue")
						.setHeader(KafkaHeaders.REPLY_TOPIC, topic6)
						.setHeader(KafkaHeaders.REPLY_PARTITION, 1)
						.build();
			}

		});
		gateway.setReplyTimeout(30_000);
		gateway.setRetryTemplate(new RetryTemplate(RetryPolicy.builder().maxRetries(2).delay(Duration.ZERO).build()));
		gateway.setRecoveryCallback(
				new ErrorMessageSendingRecoverer(errors, new RawRecordHeaderErrorMessageStrategy()));
		gateway.afterPropertiesSet();
		gateway.start();
		ContainerTestUtils.waitForAssignment(container, 2);

		template.sendDefault(0, 1487694048607L, 1, "foo");
		ErrorMessage em = (ErrorMessage) errors.receive(30_000);
		assertThat(em).isNotNull();
		Message<?> failed = ((MessagingException) em.getPayload()).getFailedMessage();
		assertThat(failed).isNotNull();
		assertThat(failed.getHeaders().get(IntegrationMessageHeaderAccessor.SOURCE_DATA)).isNull();
		MessageChannel reply = (MessageChannel) em.getHeaders().getReplyChannel();
		MessageHeaders headers = failed.getHeaders();
		reply.send(MessageBuilder.withPayload("ERROR").copyHeaders(headers).build());

		assertThat(headers)
				.containsEntry(KafkaHeaders.RECEIVED_KEY, 1)
				.containsEntry(KafkaHeaders.RECEIVED_TOPIC, topic5)
				.containsEntry(KafkaHeaders.RECEIVED_PARTITION, 0)
				.containsEntry(KafkaHeaders.OFFSET, 0L)
				.containsEntry(KafkaHeaders.RECEIVED_TIMESTAMP, 1487694048607L)
				.containsEntry(KafkaHeaders.TIMESTAMP_TYPE, "CREATE_TIME")
				.containsEntry(KafkaHeaders.REPLY_TOPIC, topic6)
				.containsEntry("testHeader", "testValue");

		ConsumerRecord<Integer, String> record = KafkaTestUtils.getSingleRecord(consumer, topic6);
		assertThat(record).has(partition(1));
		assertThat(record).has(value("ERROR"));

		gateway.stop();
		consumer.close();
		pf.reset();
	}

	@Test
	void testInboundRetryErrorRecoverWithoutRecoveryCallback(EmbeddedKafkaBroker embeddedKafka) throws Exception {
		Map<String, Object> consumerProps = KafkaTestUtils.consumerProps(embeddedKafka, "replyHandler4", false);
		consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		ConsumerFactory<Integer, String> cf2 = new DefaultKafkaConsumerFactory<>(consumerProps);
		Consumer<Integer, String> consumer = cf2.createConsumer();
		embeddedKafka.consumeFromAnEmbeddedTopic(consumer, topic7);

		Map<String, Object> props = KafkaTestUtils.consumerProps(embeddedKafka, "test4", false);
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		DefaultKafkaConsumerFactory<Integer, String> cf = new DefaultKafkaConsumerFactory<>(props);
		ContainerProperties containerProps = new ContainerProperties(topic7);
		KafkaMessageListenerContainer<Integer, String> container =
				new KafkaMessageListenerContainer<>(cf, containerProps);
		Map<String, Object> senderProps = KafkaTestUtils.producerProps(embeddedKafka);
		senderProps.put(ProducerConfig.LINGER_MS_CONFIG, 0);
		ProducerFactory<Integer, String> pf = new DefaultKafkaProducerFactory<>(senderProps);
		KafkaTemplate<Integer, String> template = new KafkaTemplate<>(pf);
		template.setDefaultTopic(topic7);
		KafkaInboundGateway<Integer, String, String> gateway = new KafkaInboundGateway<>(container, template);
		List<Integer> deliveryAttempts = new CopyOnWriteArrayList<>();
		MessageChannel out =
				(message, timeout) -> {
					deliveryAttempts.add(StaticMessageHeaderAccessor.getDeliveryAttempt(message).get());
					throw new RuntimeException("intended");
				};
		gateway.setRequestChannel(out);
		gateway.setBeanFactory(mock(BeanFactory.class));
		gateway.setReplyTimeout(30_000);
		RetryTemplate retryTemplate = new RetryTemplate(RetryPolicy.builder().maxRetries(4).delay(Duration.ZERO).build());
		final CountDownLatch retryCountLatch = new CountDownLatch(4);
		retryTemplate.setRetryListener(new RetryListener() {

			@Override
			public void onRetryFailure(RetryPolicy retryPolicy, Retryable<?> retryable, Throwable throwable) {
				retryCountLatch.countDown();
			}
		});
		gateway.setRetryTemplate(retryTemplate);
		gateway.afterPropertiesSet();
		gateway.start();
		ContainerTestUtils.waitForAssignment(container, 2);

		template.sendDefault(0, 1487694048607L, 1, "testPayload");

		assertThat(retryCountLatch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(deliveryAttempts).startsWith(1, 2, 3, 4, 5);

		gateway.stop();
		consumer.close();
		pf.reset();
	}

	@SuppressWarnings("unchecked")
	@Test
	void testInboundRetryWithPlainMessageFromConverter() {
		KafkaMessageListenerContainer<Integer, String> container =
				new KafkaMessageListenerContainer<>(mock(), new ContainerProperties("testTopic"));
		KafkaInboundGateway<Integer, String, String> gateway = new KafkaInboundGateway<>(container, mock());
		gateway.setMessageConverter(new MessagingMessageConverter() {

			@Override
			public Message<?> toMessage(ConsumerRecord<?, ?> record, Object acknowledgment, Object con, Type type) {
				return MessageBuilder.withPayload(record.value()).build();
			}

		});
		List<Integer> deliveryAttempts = new ArrayList<>();
		gateway.setRequestChannel((message, timeout) -> {
			deliveryAttempts.add(StaticMessageHeaderAccessor.getDeliveryAttempt(message).get());
			throw new RuntimeException("intended");
		});
		gateway.setBeanFactory(mock());
		gateway.setRetryTemplate(new RetryTemplate(RetryPolicy.builder().maxRetries(2).delay(Duration.ZERO).build()));
		gateway.afterPropertiesSet();

		var listener = (AcknowledgingConsumerAwareMessageListener<Integer, String>)
				container.getContainerProperties().getMessageListener();
		ConsumerRecord<Integer, String> record = new ConsumerRecord<>("testTopic", 0, 0, 1, "testPayload");

		assertThatExceptionOfType(KafkaException.class)
				.isThrownBy(() -> listener.onMessage(record, null, null));
		assertThat(deliveryAttempts).containsExactly(1, 2, 3);
	}

	@Test
	void testInboundReplyToReplyingKafkaTemplateWithReplyPartition(EmbeddedKafkaBroker embeddedKafka)
			throws Exception {

		Map<String, Object> replyConsumerProps =
				KafkaTestUtils.consumerProps(embeddedKafka, "replyHandler5", false);
		DefaultKafkaConsumerFactory<Integer, String> replyCf =
				new DefaultKafkaConsumerFactory<>(replyConsumerProps);
		ContainerProperties replyContainerProps =
				new ContainerProperties(new TopicPartitionOffset(topic9, 1));
		KafkaMessageListenerContainer<Integer, String> replyContainer =
				new KafkaMessageListenerContainer<>(replyCf, replyContainerProps);
		Map<String, Object> senderProps = KafkaTestUtils.producerProps(embeddedKafka);
		senderProps.put(ProducerConfig.LINGER_MS_CONFIG, 0);
		ProducerFactory<Integer, String> pf = new DefaultKafkaProducerFactory<>(senderProps);
		ReplyingKafkaTemplate<Integer, String, String> replyingTemplate =
				new ReplyingKafkaTemplate<>(pf, replyContainer);
		replyingTemplate.setDefaultReplyTimeout(Duration.ofSeconds(30));

		Map<String, Object> props = KafkaTestUtils.consumerProps(embeddedKafka, "test5", false);
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		DefaultKafkaConsumerFactory<Integer, String> cf = new DefaultKafkaConsumerFactory<>(props);
		ContainerProperties containerProps = new ContainerProperties(topic8);
		KafkaMessageListenerContainer<Integer, String> container =
				new KafkaMessageListenerContainer<>(cf, containerProps);
		KafkaTemplate<Integer, String> template = new KafkaTemplate<>(pf);
		KafkaInboundGateway<Integer, String, String> gateway = new KafkaInboundGateway<>(container, template);
		QueueChannel out = new QueueChannel();
		DirectChannel reply = new DirectChannel();
		gateway.setRequestChannel(out);
		gateway.setReplyChannel(reply);
		gateway.setBeanFactory(mock(BeanFactory.class));
		gateway.setReplyTimeout(30_000);
		gateway.afterPropertiesSet();

		try {
			replyingTemplate.start();
			assertThat(replyingTemplate.waitForAssignment(Duration.ofSeconds(30))).isTrue();
			gateway.start();
			ContainerTestUtils.waitForAssignment(container, 2);

			RequestReplyFuture<Integer, String, String> replyFuture =
					replyingTemplate.sendAndReceive(new ProducerRecord<>(topic8, "request"));

			Message<?> received = out.receive(30_000);
			assertThat(received).isNotNull();
			MessageHeaders headers = received.getHeaders();
			// The ReplyingKafkaTemplate sends the reply partition as a raw 4-byte header
			assertThat(headers.get(KafkaHeaders.REPLY_PARTITION))
					.isEqualTo(ByteBuffer.allocate(4).putInt(1).array());

			reply.send(MessageBuilder.withPayload("REPLY").copyHeaders(headers).build());

			ConsumerRecord<Integer, String> replyRecord = replyFuture.get(30, TimeUnit.SECONDS);
			assertThat(replyRecord).has(partition(1));
			assertThat(replyRecord).has(value("REPLY"));
		}
		finally {
			gateway.stop();
			replyingTemplate.stop();
			pf.reset();
		}
	}

}
