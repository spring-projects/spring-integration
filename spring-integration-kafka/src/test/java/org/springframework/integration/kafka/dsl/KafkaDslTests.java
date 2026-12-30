/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.kafka.dsl;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.MessageRejectedException;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.dsl.Pollers;
import org.springframework.integration.kafka.channel.PollableKafkaChannel;
import org.springframework.integration.kafka.channel.PublishSubscribeKafkaChannel;
import org.springframework.integration.kafka.inbound.KafkaErrorSendingMessageRecoverer;
import org.springframework.integration.kafka.inbound.KafkaInboundGateway;
import org.springframework.integration.kafka.inbound.KafkaMessageDrivenChannelAdapter;
import org.springframework.integration.kafka.inbound.KafkaMessageSource;
import org.springframework.integration.kafka.outbound.KafkaProducerMessageHandler;
import org.springframework.integration.kafka.support.KafkaIntegrationHeaders;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ConsumerProperties;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.GenericMessageListenerContainer;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.JsonKafkaHeaderMapper;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.PollableChannel;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.support.ErrorMessage;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.util.backoff.FixedBackOff;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author Artem Bilan
 * @author Nasko Vasilev
 * @author Biju Kunjummen
 * @author Gary Russell
 * @author Anshul Mehra
 * @author Jooyoung Pyoung
 * @author Glenn Renfro
 * @author Oleksii Zernov
 *
 * @since 5.4
 */
@SpringJUnitConfig
@DirtiesContext
@EmbeddedKafka(
		brokerPropertiesLocation = "classpath:/kafka-broker.properties",
		topics = {
				KafkaDslTests.TEST_TOPIC1,
				KafkaDslTests.TEST_TOPIC2,
				KafkaDslTests.TEST_TOPIC3,
				KafkaDslTests.TEST_TOPIC4,
				KafkaDslTests.TEST_TOPIC5,
				KafkaDslTests.TEST_TOPIC6,
				KafkaDslTests.TEST_TOPIC7,
				KafkaDslTests.TEST_TOPIC8,
				KafkaDslTests.TEST_TOPIC10
		})
public class KafkaDslTests {

	private static final Log log = LogFactory.getLog(KafkaDslTests.class);

	static final String TEST_TOPIC1 = "test-topic1";

	static final String TEST_TOPIC2 = "test-topic2";

	static final String TEST_TOPIC3 = "test-topic3";

	static final String TEST_TOPIC4 = "test-topic4";

	static final String TEST_TOPIC5 = "test-topic5";

	static final String TEST_TOPIC6 = "test-topic6";

	static final String TEST_TOPIC7 = "test-topic7";

	static final String TEST_TOPIC8 = "test-topic8";

	static final String TEST_TOPIC10 = "test-topic10";

	@Autowired
	@Qualifier("sendToKafkaFlow.input")
	private MessageChannel sendToKafkaFlowInput;

	@Autowired
	private PollableChannel listeningFromKafkaResults1;

	@Autowired
	private PollableChannel listeningFromKafkaResults2;

	@Autowired
	private PollableChannel listeningFromKafkaResults3;

	@Autowired
	@Qualifier("kafkaProducer1.handler")
	private KafkaProducerMessageHandler<?, ?> kafkaProducer1;

	@Autowired
	private PollableChannel errorChannel;

	@Autowired
	private PollableChannel futuresChannel;

	@Autowired(required = false)
	@Qualifier("topic1ListenerContainer")
	private MessageListenerContainer messageListenerContainer;

	@Autowired(required = false)
	@Qualifier("kafkaTemplate:" + TEST_TOPIC1)
	private KafkaTemplate<Object, Object> kafkaTemplateTopic1;

	@Autowired(required = false)
	@Qualifier("kafkaTemplate:" + TEST_TOPIC2)
	private KafkaTemplate<?, ?> kafkaTemplateTopic2;

	@Autowired
	private KafkaTemplate<Integer, String> kafkaTemplate;

	@Autowired
	private JsonKafkaHeaderMapper mapper;

	@Autowired
	private ContextConfiguration config;

	@Autowired
	private Gate gate;

	@Autowired
	private KafkaInboundGateway<?, ?, ?> server;

	@Autowired
	private CommonErrorHandler eh;

	@Autowired
	private QueueChannel recoveringErrorChannel;

	@Test
	void testKafkaAdapters() throws Exception {
		this.sendToKafkaFlowInput.send(new GenericMessage<>("foo", Collections.singletonMap("foo", "bar")));

		assertThat(TestUtils.<JsonKafkaHeaderMapper>getPropertyValue(this.kafkaProducer1, "headerMapper"))
				.isSameAs(this.mapper);

		for (int i = 0; i < 200; i++) {
			Message<?> future = this.futuresChannel.receive(10000);
			assertThat(future).isNotNull();
			((Future<?>) future.getPayload()).get(10, TimeUnit.SECONDS);
		}

		for (int i = 0; i < 100; i++) {
			Message<?> receive = this.listeningFromKafkaResults1.receive(20000);
			assertThat(receive).isNotNull();
			log.warn("Received '%s' for index '%d'".formatted(receive, i));
			assertThat(receive.getPayload()).isEqualTo("FOO");
			MessageHeaders headers = receive.getHeaders();
			assertThat(headers.containsKey(KafkaHeaders.ACKNOWLEDGMENT)).isTrue();
			Acknowledgment acknowledgment = headers.get(KafkaHeaders.ACKNOWLEDGMENT, Acknowledgment.class);
			acknowledgment.acknowledge();
			assertThat(headers.get(MessageHeaders.ID)).isNotNull();
			assertThat(headers.get(KafkaHeaders.RECEIVED_TOPIC)).isEqualTo(TEST_TOPIC1);
			assertThat(headers.get(KafkaHeaders.RECEIVED_KEY)).isEqualTo(i + 1);
			assertThat(headers.get(KafkaHeaders.RECEIVED_PARTITION)).isEqualTo(0);
			assertThat(headers.get(KafkaHeaders.OFFSET)).isEqualTo((long) i);
			assertThat(headers.get("foo")).isEqualTo("bar");
		}

		for (int i = 0; i < 100; i++) {
			Message<?> receive = this.listeningFromKafkaResults2.receive(20000);
			assertThat(receive).isNotNull();
			log.warn("Received '%s' for index '%d'".formatted(receive, i));
			assertThat(receive.getPayload()).isEqualTo("FOO");
			MessageHeaders headers = receive.getHeaders();
			assertThat(headers.containsKey(KafkaHeaders.ACKNOWLEDGMENT)).isTrue();
			Acknowledgment acknowledgment = headers.get(KafkaHeaders.ACKNOWLEDGMENT, Acknowledgment.class);
			acknowledgment.acknowledge();
			assertThat(headers.get(MessageHeaders.ID)).isNotNull();
			assertThat(headers.get(KafkaHeaders.RECEIVED_TOPIC)).isEqualTo(TEST_TOPIC2);
			assertThat(headers.get(KafkaHeaders.RECEIVED_KEY)).isEqualTo(i + 1);
			assertThat(headers.get(KafkaHeaders.RECEIVED_PARTITION)).isEqualTo(0);
			assertThat(headers.get(KafkaHeaders.OFFSET)).isEqualTo((long) i);
		}

		Message<String> message = MessageBuilder.withPayload("BAR").setHeader(KafkaHeaders.TOPIC, TEST_TOPIC2).build();

		this.sendToKafkaFlowInput.send(message);

		assertThat(this.listeningFromKafkaResults1.receive(10)).isNull();

		Message<?> error = this.errorChannel.receive(10000);
		assertThat(error).isNotNull();
		assertThat(error).isInstanceOf(ErrorMessage.class);
		assertThat(error.getPayload()).isInstanceOf(MessageRejectedException.class);

		assertThat(this.messageListenerContainer).isNotNull();
		assertThat(this.kafkaTemplateTopic1).isNotNull();
		assertThat(this.kafkaTemplateTopic2).isNotNull();

		this.kafkaTemplateTopic1.send(TEST_TOPIC3, "foo");
		assertThat(this.config.sourceFlowLatch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(this.config.fromSource).isEqualTo("foo");

		assertThat(this.config.onPartitionsAssignedCalledLatch.await(10, TimeUnit.SECONDS)).isTrue();
	}

	@Test
	void testGateways() throws Exception {
		assertThat(this.config.replyContainerLatch.await(30, TimeUnit.SECONDS)).isTrue();
		assertThat(this.gate.exchange(TEST_TOPIC4, "foo")).isEqualTo("FOO");
		assertThat(this.server).extracting("messageListenerContainer")
				.extracting("commonErrorHandler")
				.isSameAs(this.eh);
		Message<?> received = this.recoveringErrorChannel.receive(10_000);
		assertThat(received).isNotNull();
		assertThat(received.getHeaders().get(KafkaHeaders.RAW_DATA)).isNotNull();
	}

	@Test
	void channels(@Qualifier("topic6Channel") MessageChannel topic6Channel,
			@Qualifier("topic8Channel") PollableKafkaChannel topic8Channel,
			@Qualifier("topic9Channel") PollableKafkaChannel topic9Channel) {

		topic6Channel.send(new GenericMessage<>("foo"));
		Message<?> received = topic8Channel.receive();
		assertThat(received)
				.isNotNull()
				.extracting("payload")
				.isEqualTo("foo");
		received = topic9Channel.receive();
		assertThat(received)
				.isNotNull()
				.extracting("payload")
				.isEqualTo("foo");
	}

	@Test
	void testBatchListener() {
		this.kafkaTemplate.send(TEST_TOPIC10, "testData");

		Message<?> receive = this.listeningFromKafkaResults3.receive(20000);
		assertThat(receive).isNotNull();
		assertThat(receive.getPayload()).isEqualTo("testData");
		MessageHeaders headers = receive.getHeaders();
		assertThat(headers.get(MessageHeaders.ID)).isNotNull();
	}

	@Configuration
	@EnableIntegration
	@EnableKafka
	public static class ContextConfiguration {

		private final CountDownLatch sourceFlowLatch = new CountDownLatch(1);

		private final CountDownLatch replyContainerLatch = new CountDownLatch(1);

		private final CountDownLatch onPartitionsAssignedCalledLatch = new CountDownLatch(1);

		private Object fromSource;

		@Value("${spring.kafka.bootstrap-servers}")
		String embeddedKafkaBrokers;

		@Bean
		public ConsumerFactory<Integer, String> consumerFactory() {
			Map<String, Object> props = KafkaTestUtils.consumerProps(this.embeddedKafkaBrokers, "dsl-group", false);
			return new DefaultKafkaConsumerFactory<>(props);
		}

		@Bean
		public PollableChannel errorChannel() {
			return new QueueChannel();
		}

		@Bean
		public IntegrationFlow topic1ListenerFromKafkaFlow() {
			return IntegrationFlow
					.from(Kafka.messageDrivenChannelAdapter(consumerFactory(),
									KafkaMessageDrivenChannelAdapter.ListenerMode.record, TEST_TOPIC1)
							.configureListenerContainer(c ->
									c.ackMode(ContainerProperties.AckMode.MANUAL)
											.idleEventInterval(100L)
											.id("topic1ListenerContainer")
											.groupId("topic1-group"))
							.errorChannel(errorChannel())
							.retryTemplate(
									new RetryTemplate(RetryPolicy.builder().maxRetries(2).delay(Duration.ZERO).build()))
							.onPartitionsAssignedSeekCallback((map, callback) ->
									ContextConfiguration.this.onPartitionsAssignedCalledLatch.countDown()))
					.filter(Message.class, m ->
									m.getHeaders().get(KafkaHeaders.RECEIVED_KEY, Integer.class) < 101,
							f -> f.throwExceptionOnRejection(true))
					.<String, String>transform(String::toUpperCase)
					.channel(c -> c.queue("listeningFromKafkaResults1"))
					.get();
		}

		@Bean
		public ConcurrentKafkaListenerContainerFactory<Integer, String> kafkaListenerContainerFactory() {
			ConcurrentKafkaListenerContainerFactory<Integer, String> factory =
					new ConcurrentKafkaListenerContainerFactory<>();
			factory.setConsumerFactory(consumerFactory());
			factory.getContainerProperties().setAckMode(AckMode.MANUAL);
			return factory;
		}

		@Bean
		public IntegrationFlow topic2ListenerFromKafkaFlow() {
			ConcurrentMessageListenerContainer<Integer, String> container =
					kafkaListenerContainerFactory().createContainer(TEST_TOPIC2);
			container.getContainerProperties().setGroupId("topic2-group");
			return IntegrationFlow
					.from(Kafka.messageDrivenChannelAdapter(container, KafkaMessageDrivenChannelAdapter.ListenerMode.record))
					.filter(Message.class, m ->
									m.getHeaders().get(KafkaHeaders.RECEIVED_KEY, Integer.class) < 101,
							f -> f.throwExceptionOnRejection(true))
					.<String, String>transform(String::toUpperCase)
					.channel(c -> c.queue("listeningFromKafkaResults2"))
					.get();
		}

		@Bean
		public IntegrationFlow batchListenerFromKafkaFlow() {
			return IntegrationFlow
					.from(Kafka
							.messageDrivenChannelAdapter(consumerFactory(),
									KafkaMessageDrivenChannelAdapter.ListenerMode.batch, TEST_TOPIC10)
							.configureListenerContainer(c -> c.groupId("topic10-group")))
					.split()
					.channel(c -> c.queue("listeningFromKafkaResults3"))
					.get();
		}

		@Bean
		public ProducerFactory<Integer, String> producerFactory() {
			Map<String, Object> props = KafkaTestUtils.producerProps(this.embeddedKafkaBrokers);
			props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 10000);
			props.put(ProducerConfig.LINGER_MS_CONFIG, 0);
			return new DefaultKafkaProducerFactory<>(props);
		}

		@Bean
		public PollableChannel futuresChannel() {
			return new QueueChannel();
		}

		@Bean
		public IntegrationFlow sendToKafkaFlow(
				KafkaProducerMessageHandlerSpec<Integer, String, ?> kafkaMessageHandlerTopic2) {
			return f -> f
					.splitWith(s -> s.function(p -> Stream.generate(() -> p).limit(101).toList()))
					.resequence()
					.enrichHeaders(h -> h.header(KafkaIntegrationHeaders.FUTURE_TOKEN, "foo"))
					.publishSubscribeChannel(c -> c
							.subscribe(sf -> sf.handle(
									kafkaMessageHandler(producerFactory(), TEST_TOPIC1),
									e -> e.id("kafkaProducer1")))
							.subscribe(sf -> sf.handle(kafkaMessageHandlerTopic2, e -> e.id("kafkaProducer2")))
					);
		}

		@Bean
		public KafkaProducerMessageHandlerSpec<Integer, String, ?> kafkaMessageHandlerTopic2() {
			return kafkaMessageHandler(producerFactory(), TEST_TOPIC2)
					.flush(msg -> true);
		}

		private KafkaProducerMessageHandlerSpec<Integer, String, ?> kafkaMessageHandler(
				ProducerFactory<Integer, String> producerFactory, String topic) {

			return Kafka
					.outboundChannelAdapter(producerFactory)
					.futuresChannel("futuresChannel")
					.sync(true)
					.messageKey(m -> m
							.getHeaders()
							.get(IntegrationMessageHeaderAccessor.SEQUENCE_NUMBER))
					.headerMapper(mapper())
					.partitionId(m -> 0)
					.topicExpression("headers[kafka_topic] ?: '" + topic + "'")
					.configureKafkaTemplate(t -> t.id("kafkaTemplate:" + topic));
		}

		@Bean
		public JsonKafkaHeaderMapper mapper() {
			return new JsonKafkaHeaderMapper();
		}

		@Bean
		public IntegrationFlow sourceFlow() {
			ConsumerProperties consumerProperties = new ConsumerProperties(TEST_TOPIC3);
			consumerProperties.setGroupId("inboundChannelAdapterGroup");
			return IntegrationFlow
					.from(Kafka.inboundChannelAdapter(consumerFactory(), consumerProperties),
							e -> e.poller(Pollers.fixedDelay(100)))
					.handle(p -> {
						this.fromSource = p.getPayload();
						this.sourceFlowLatch.countDown();
					})
					.get();
		}

		@Bean
		public IntegrationFlow outboundGateFlow() {
			return IntegrationFlow.from(Gate.class)
					.handle(Kafka.outboundGateway(producerFactory(), replyContainer())
							.assigmentDuration(Duration.ofSeconds(30))
							.flushExpression("true")
							.sync(true)
							.configureKafkaTemplate(t -> t.defaultReplyTimeout(Duration.ofSeconds(30))))
					.get();
		}

		@Bean
		public KafkaPointToPointChannelSpec topic6Channel(KafkaTemplate<Integer, String> template,
				ConcurrentKafkaListenerContainerFactory<Integer, String> containerFactory) {

			return Kafka.channel(template, containerFactory, TEST_TOPIC6);
		}

		@Bean
		public KafkaTemplate<Integer, String> template(ProducerFactory<Integer, String> pf) {
			return new KafkaTemplate<>(pf);
		}

		@Bean
		public KafkaMessageSource<Integer, String> channelSource(ConsumerFactory<Integer, String> cf) {
			return new KafkaMessageSource<>(cf, new ConsumerProperties(TEST_TOPIC8));
		}

		@Bean
		public IntegrationFlow channels(KafkaTemplate<Integer, String> template,
				ConcurrentKafkaListenerContainerFactory<Integer, String> containerFactory,
				@Qualifier("channelSource") KafkaMessageSource<?, ?> channelSource,
				PublishSubscribeKafkaChannel publishSubscribeKafkaChannel) {

			return IntegrationFlow.from(topic6Channel(template, containerFactory))
					.publishSubscribeChannel(publishSubscribeKafkaChannel, channel -> channel
							.subscribe(f -> f.channel(
									Kafka.pollableChannel(template, channelSource).id("topic8Channel")))
							.subscribe(f -> f.channel(
									Kafka.pollableChannel(template, channelSource).id("topic9Channel"))))
					.get();
		}

		@Bean
		public KafkaPublishSubscribeChannelSpec pubSub(KafkaTemplate<Integer, String> template,
				ConcurrentKafkaListenerContainerFactory<Integer, String> containerFactory) {

			return Kafka.publishSubscribeChannel(template, containerFactory, TEST_TOPIC7);
		}

		@Bean
		public GenericMessageListenerContainer<Integer, String> replyContainer() {
			ContainerProperties containerProperties = new ContainerProperties(TEST_TOPIC5);
			containerProperties.setGroupId("outGate");
			containerProperties.setConsumerRebalanceListener(new ConsumerRebalanceListener() {

				@Override
				public void onPartitionsRevoked(Collection<TopicPartition> partitions) {
					// empty
				}

				@Override
				public void onPartitionsAssigned(Collection<TopicPartition> partitions) {
					if (!partitions.isEmpty()) {
						ContextConfiguration.this.replyContainerLatch.countDown();
					}
				}

			});
			return new KafkaMessageListenerContainer<>(consumerFactory(), containerProperties);
		}

		@Bean
		public IntegrationFlow serverGateway() {
			return IntegrationFlow
					.from(Kafka.inboundGateway(consumerFactory(), containerProperties(),
									producerFactory())
							.configureListenerContainer(container -> container.errorHandler(eh())))
					.<String, String>transform(String::toUpperCase)
					.get();
		}

		@Bean
		CommonErrorHandler eh() {
			return new DefaultErrorHandler();
		}

		@Bean
		IntegrationFlow withRecoveringErrorHandler() {
			ContainerProperties props = containerProperties();
			props.setGroupId("wreh");
			return IntegrationFlow.from(Kafka.messageDrivenChannelAdapter(consumerFactory(), props)
							.configureListenerContainer(container -> {
								container.errorHandler(recoveringErrorHandler());
							}))
					.handle(p -> {
						throw new RuntimeException("test");
					})
					.get();
		}

		@Bean
		CommonErrorHandler recoveringErrorHandler() {
			return new DefaultErrorHandler(recoverer(), new FixedBackOff(0L, 0L));
		}

		@Bean
		KafkaErrorSendingMessageRecoverer recoverer() {
			return new KafkaErrorSendingMessageRecoverer(recoveringErrorChannel());
		}

		@Bean
		QueueChannel recoveringErrorChannel() {
			return new QueueChannel();
		}

		private ContainerProperties containerProperties() {
			ContainerProperties containerProperties = new ContainerProperties(TEST_TOPIC4);
			containerProperties.setGroupId("inGateGroup");
			return containerProperties;
		}

	}

	public interface Gate {

		String exchange(@Header(KafkaHeaders.TOPIC) String topic, String out);

	}

}
