/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.jms.outbound;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Destination;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import jakarta.jms.TemporaryQueue;
import jakarta.jms.TextMessage;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.expression.ValueExpression;
import org.springframework.integration.jms.ActiveMQMultiContextTests;
import org.springframework.integration.jms.StubConnection;
import org.springframework.integration.jms.outbound.JmsOutboundGateway.ReplyContainerProperties;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.integration.util.ErrorHandlingTaskExecutor;
import org.springframework.jms.JmsException;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.core.MessageCreator;
import org.springframework.jms.support.JmsHeaders;
import org.springframework.jms.support.converter.MessageConversionException;
import org.springframework.jms.support.converter.MessageConverter;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 2.2.4
 */
public class JmsOutboundGatewayTests extends ActiveMQMultiContextTests implements TestApplicationContextAware {

	private final Log logger = LogFactory.getLog(this.getClass());

	@Test
	public void testContainerBeanNameWhenNoGatewayBeanName() {
		JmsOutboundGateway gateway = new JmsOutboundGateway();
		gateway.setConnectionFactory(mock(ConnectionFactory.class));
		gateway.setRequestDestinationName("foo");
		gateway.setUseReplyContainer(true);
		gateway.setReplyContainerProperties(new ReplyContainerProperties());
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.afterPropertiesSet();
		assertThat(TestUtils.<String>getPropertyValue(gateway, "replyContainer.beanName"))
				.isEqualTo("JMS_OutboundGateway@" + ObjectUtils.getIdentityHexString(gateway) +
						".replyListener");
	}

	@Test
	public void testReplyContainerRecovery() throws Exception {
		JmsOutboundGateway gateway = new JmsOutboundGateway();
		ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
		gateway.setConnectionFactory(connectionFactory);
		gateway.setRequestDestinationName("testDestination");
		gateway.setUseReplyContainer(true);
		ReplyContainerProperties replyContainerProperties = new ReplyContainerProperties();
		final List<Throwable> errors = new ArrayList<>();
		ExecutorService exec = Executors.newFixedThreadPool(10);
		ErrorHandlingTaskExecutor errorHandlingTaskExecutor =
				new ErrorHandlingTaskExecutor(exec, t -> {
					errors.add(t);
					throw new RuntimeException(t);
				});
		replyContainerProperties.setTaskExecutor(errorHandlingTaskExecutor);
		replyContainerProperties.setRecoveryInterval(100L);
		gateway.setReplyContainerProperties(replyContainerProperties);
		final Connection connection = mock();
		final AtomicInteger connectionAttempts = new AtomicInteger();
		doAnswer(invocation -> {
			int theCount = connectionAttempts.incrementAndGet();
			if (theCount > 1 && theCount < 4) {
				throw new JmsException("intentional") {

				};
			}
			return connection;
		}).when(connectionFactory).createConnection();
		Session session = mock();
		when(connection.createSession(false, 1)).thenReturn(session);
		MessageConsumer consumer = mock();
		when(session.createConsumer(any(Destination.class), isNull())).thenReturn(consumer);
		when(session.createTemporaryQueue()).thenReturn(mock(TemporaryQueue.class));
		final Message message = mock();
		final AtomicInteger count = new AtomicInteger();
		doAnswer(invocation -> {
			int theCount = count.incrementAndGet();
			if (theCount > 1 && theCount < 4) {
				throw new JmsException("intentional") {

				};
			}
			if (theCount > 4) {
				Thread.sleep(100);
				return null;
			}
			return message;
		}).when(consumer).receive(anyLong());
		when(message.getJMSCorrelationID()).thenReturn("testCorrelation");
		DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.initialize();
		beanFactory.registerSingleton("taskScheduler", taskScheduler);
		gateway.setBeanFactory(beanFactory);
		gateway.afterPropertiesSet();
		gateway.start();
		try {
			int n = 0;
			while (n++ < 100 && count.get() < 5) {
				Thread.sleep(100);
			}
			assertThat(count.get() > 4).isTrue();
			assertThat(errors).isEmpty();
		}
		finally {
			gateway.stop();
			exec.shutdownNow();
			taskScheduler.destroy();
		}
	}

	@Test
	public void nullPayloadFromConverterThrowsMessageConversionException() throws Exception {
		JmsOutboundGateway gateway = new JmsOutboundGateway();
		ConnectionFactory connectionFactory = mock();
		gateway.setConnectionFactory(connectionFactory);
		gateway.setRequestDestinationName("testDestination");
		gateway.setReplyDestinationName("testReplyDestination");
		gateway.setCorrelationKey("JMSCorrelationID");
		MessageConverter messageConverter = mock();
		when(messageConverter.toMessage(any(), any())).thenReturn(mock());
		gateway.setMessageConverter(messageConverter);
		gateway.setBeanFactory(mock());

		Connection connection = new StubConnection("reply");
		when(connectionFactory.createConnection()).thenReturn(connection);

		// A JMS reply converted to a null payload is a conversion failure, not a discarded reply.
		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> gateway.handleMessage(new GenericMessage<>("test request")))
				.withRootCauseInstanceOf(MessageConversionException.class);
	}

	@Test
	public void testConnectionBreakOnReplyMessageIdCorrelation() {
		CachingConnectionFactory connectionFactory1 = new CachingConnectionFactory(ActiveMQMultiContextTests.amqFactory);
		connectionFactory1.setCacheConsumers(false);
		final JmsOutboundGateway gateway = new JmsOutboundGateway();
		gateway.setConnectionFactory(connectionFactory1);
		String requestQ = "requests1";
		gateway.setRequestDestinationName(requestQ);
		String replyQ = "replies1";
		gateway.setReplyDestinationExpression(new ValueExpression<>(replyQ));
		QueueChannel queueChannel = new QueueChannel();
		gateway.setOutputChannel(queueChannel);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setReceiveTimeout(60000);
		gateway.afterPropertiesSet();
		gateway.start();
		ExecutorService exec = Executors.newSingleThreadExecutor();
		CachingConnectionFactory connectionFactory2 = new CachingConnectionFactory(ActiveMQMultiContextTests.amqFactory);
		connectionFactory2.setCacheConsumers(false);
		JmsTemplate template = new JmsTemplate(connectionFactory2);
		template.setReceiveTimeout(10000);
		template.afterPropertiesSet();
		try {
			exec.execute(() -> gateway.handleMessage(new GenericMessage<>("test request")));
			final Message request = template.receive(requestQ);
			assertThat(request).isNotNull();
			connectionFactory1.resetConnection();
			MessageCreator reply =
					session -> {
						TextMessage reply1 = session.createTextMessage("test reply");
						reply1.setJMSCorrelationID(request.getJMSMessageID());
						return reply1;
					};
			template.send(replyQ, reply);
			org.springframework.messaging.Message<?> received = queueChannel.receive(20000);
			assertThat(received).isNotNull();
			assertThat(received.getPayload()).isEqualTo("test reply");
		}
		finally {
			gateway.stop();
			connectionFactory1.destroy();
			connectionFactory2.destroy();
			exec.shutdownNow();
		}
	}

	@Test
	public void testConnectionBreakOnReplyCustomCorrelation() {
		CachingConnectionFactory connectionFactory1 = new CachingConnectionFactory(ActiveMQMultiContextTests.amqFactory);
		connectionFactory1.setCacheConsumers(false);
		final JmsOutboundGateway gateway = new JmsOutboundGateway();
		gateway.setConnectionFactory(connectionFactory1);
		String requestQ = "requests2";
		gateway.setRequestDestinationName(requestQ);
		String replyQ = "replies2";
		gateway.setReplyDestinationName(replyQ);
		QueueChannel queueChannel = new QueueChannel();
		gateway.setOutputChannel(queueChannel);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setReceiveTimeout(60000);
		gateway.setCorrelationKey("JMSCorrelationID");
		gateway.afterPropertiesSet();
		gateway.start();
		ExecutorService exec = Executors.newSingleThreadExecutor();
		CachingConnectionFactory connectionFactory2 = new CachingConnectionFactory(ActiveMQMultiContextTests.amqFactory);
		connectionFactory2.setCacheConsumers(false);
		JmsTemplate template = new JmsTemplate(connectionFactory2);
		template.setReceiveTimeout(10000);
		template.afterPropertiesSet();
		try {
			exec.execute(() -> gateway.handleMessage(new GenericMessage<>("test request")));
			Message request = template.receive(requestQ);
			assertThat(request).isNotNull();
			connectionFactory1.resetConnection();
			MessageCreator reply = session -> {
				TextMessage reply1 = session.createTextMessage("test reply");
				reply1.setJMSCorrelationID(request.getJMSCorrelationID());
				return reply1;
			};
			logger.debug("Sending reply to: " + replyQ);
			template.send(replyQ, reply);
			logger.debug("Sent reply to: " + replyQ);
			org.springframework.messaging.Message<?> received = queueChannel.receive(20000);
			assertThat(received).isNotNull();
			assertThat(received.getPayload()).isEqualTo("test reply");
		}
		finally {
			gateway.stop();
			connectionFactory1.destroy();
			connectionFactory2.destroy();
			exec.shutdownNow();
		}
	}

	@Test
	void passThroughCorrelationIdWithQuoteDoesNotMatchOtherReplies() {
		String replyQueue = "passThrough.replies.quote.noMatch";
		JmsTemplate jmsTemplate = passThroughJmsTemplate();
		sendReply(jmsTemplate, replyQueue, "otherClientReply", "otherClient");
		QueueChannel output = new QueueChannel();
		JmsOutboundGateway gateway =
				passThroughGateway("passThrough.requests.quote.noMatch", replyQueue, output, 1000);

		gateway.handleMessage(MessageBuilder.withPayload("request")
				.setHeader(JmsHeaders.CORRELATION_ID, "x' OR JMSCorrelationID LIKE '%")
				.build());

		assertThat(jmsTemplate.receiveSelected(replyQueue, "JMSCorrelationID = 'otherClient'")).isNotNull();
	}

	@Test
	void passThroughCorrelationIdWithQuoteReceivesMatchingReply() {
		String replyQueue = "passThrough.replies.quote.match";
		JmsTemplate jmsTemplate = passThroughJmsTemplate();
		sendReply(jmsTemplate, replyQueue, "otherClientReply", "otherClient");
		sendReply(jmsTemplate, replyQueue, "matchingReply", "order-O'Brien-1");
		QueueChannel output = new QueueChannel();
		JmsOutboundGateway gateway =
				passThroughGateway("passThrough.requests.quote.match", replyQueue, output, 10000);

		gateway.handleMessage(MessageBuilder.withPayload("request")
				.setHeader(JmsHeaders.CORRELATION_ID, "order-O'Brien-1")
				.build());

		assertThat(output.receive(0))
				.isNotNull()
				.extracting(org.springframework.messaging.Message::getPayload)
				.isEqualTo("matchingReply");
		assertThat(jmsTemplate.receiveSelected(replyQueue, "JMSCorrelationID = 'otherClient'")).isNotNull();
	}

	@Test
	void passThroughCorrelationIdWithoutQuoteReceivesMatchingReply() {
		String replyQueue = "passThrough.replies.plain.match";
		JmsTemplate jmsTemplate = passThroughJmsTemplate();
		sendReply(jmsTemplate, replyQueue, "plainReply", "order-1");
		QueueChannel output = new QueueChannel();
		JmsOutboundGateway gateway =
				passThroughGateway("passThrough.requests.plain.match", replyQueue, output, 10000);

		gateway.handleMessage(MessageBuilder.withPayload("request")
				.setHeader(JmsHeaders.CORRELATION_ID, "order-1")
				.build());

		assertThat(output.receive(0))
				.isNotNull()
				.extracting(org.springframework.messaging.Message::getPayload)
				.isEqualTo("plainReply");
	}

	private static JmsTemplate passThroughJmsTemplate() {
		JmsTemplate jmsTemplate = new JmsTemplate(connectionFactory);
		jmsTemplate.setReceiveTimeout(1000);
		return jmsTemplate;
	}

	private static void sendReply(JmsTemplate jmsTemplate, String replyQueue, String body, String correlationId) {
		jmsTemplate.send(replyQueue, session -> {
			TextMessage reply = session.createTextMessage(body);
			reply.setJMSCorrelationID(correlationId);
			return reply;
		});
	}

	private static JmsOutboundGateway passThroughGateway(String requestQueue, String replyQueue,
			QueueChannel output, long receiveTimeout) {

		JmsOutboundGateway gateway = new JmsOutboundGateway();
		gateway.setConnectionFactory(connectionFactory);
		gateway.setRequestDestinationName(requestQueue);
		gateway.setReplyDestinationName(replyQueue);
		gateway.setCorrelationKey("JMSCorrelationID*");
		gateway.setReceiveTimeout(receiveTimeout);
		gateway.setRequiresReply(false);
		gateway.setOutputChannel(output);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.afterPropertiesSet();
		return gateway;
	}

}
