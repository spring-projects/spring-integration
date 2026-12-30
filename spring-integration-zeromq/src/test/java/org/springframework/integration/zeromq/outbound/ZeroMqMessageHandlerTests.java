/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.zeromq.outbound;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junitpioneer.jupiter.RetryingTest;
import org.zeromq.SocketType;
import org.zeromq.ZContext;
import org.zeromq.ZMQ;
import org.zeromq.ZMsg;
import reactor.core.publisher.Mono;

import org.springframework.integration.expression.FunctionExpression;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.support.json.EmbeddedHeadersJsonMessageMapper;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.integration.zeromq.ZeroMqProxy;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.test.util.TestSocketUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * @author Artem Bilan
 * @author Alessio Matricardi
 * @author Glenn Renfro
 *
 * @since 5.4
 */
public class ZeroMqMessageHandlerTests implements TestApplicationContextAware {

	private static final ZContext Z_CONTEXT = new ZContext();

	@AfterAll
	static void tearDown() {
		Z_CONTEXT.close();
	}

	@Test
	void testMessageHandlerForPair() {
		String socketAddress = "inproc://messageHandler.test";
		ZMQ.Socket socket = Z_CONTEXT.createSocket(SocketType.PAIR);
		socket.bind(socketAddress);

		ZeroMqMessageHandler messageHandler = new ZeroMqMessageHandler(Z_CONTEXT, socketAddress);
		messageHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		messageHandler.setSocketConfigurer(s -> s.setZapDomain("global"));
		messageHandler.afterPropertiesSet();
		messageHandler.start();

		@SuppressWarnings("unchecked")
		Mono<ZMQ.Socket> socketMono = TestUtils.getPropertyValue(messageHandler, "socketMono");
		ZMQ.Socket socketInUse = socketMono.block(Duration.ofSeconds(10));
		assertThat(socketInUse.getZapDomain()).isEqualTo("global");

		Message<?> testMessage = new GenericMessage<>("test");
		messageHandler.handleMessage(testMessage).subscribe();

		assertThat(socket.recvStr()).isEqualTo("test");

		messageHandler.handleMessage(new GenericMessage<>(ZMsg.newStringMsg("test2"))).subscribe();

		assertThat(socket.recvStr()).isEqualTo("test2");

		messageHandler.destroy();
		socket.close();
	}

	@Test
	void testMessageHandlerForPubSub() {
		ZMQ.Socket subSocket = Z_CONTEXT.createSocket(SocketType.SUB);
		subSocket.setReceiveTimeOut(0);
		int port = subSocket.bindToRandomPort("tcp://*");
		subSocket.subscribe("test");

		ZeroMqMessageHandler messageHandler =
				new ZeroMqMessageHandler(Z_CONTEXT, "tcp://localhost:" + port, SocketType.PUB);
		messageHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		messageHandler.setTopicExpression(
				new FunctionExpression<Message<?>>((message) -> message.getHeaders().get("topic")));
		messageHandler.setMessageMapper(new EmbeddedHeadersJsonMessageMapper("*"));
		messageHandler.afterPropertiesSet();
		messageHandler.start();

		Message<?> testMessage = MessageBuilder.withPayload("test").setHeader("topic", "testTopic").build();

		await().atMost(Duration.ofSeconds(20)).pollDelay(Duration.ofMillis(100))
				.untilAsserted(() -> {
					subSocket.subscribe("test");
					messageHandler.handleMessage(testMessage).subscribe();
					ZMsg msg = ZMsg.recvMsg(subSocket);
					assertThat(msg).isNotNull();
					assertThat(msg.unwrap().getString(ZMQ.CHARSET)).isEqualTo("testTopic");
					Message<?> capturedMessage =
							new EmbeddedHeadersJsonMessageMapper("*").toMessage(msg.getFirst().getData());
					assertThat(capturedMessage).isEqualTo(testMessage);
					msg.destroy();
				});

		messageHandler.destroy();
		subSocket.close();
	}

	/*
	 * On macOS a wildcard bind to a random port may succeed even if another process (e.g. Gradle)
	 * already listens on the same loopback port, and then 'localhost' connections go to that process.
	 * Each attempt uses new random ports and a unique proxy name, since the proxy is stopped asynchronously.
	 */
	@RetryingTest(10)
	void testMessageHandlerForPushPullOverProxy() {
		ZeroMqProxy proxy = new ZeroMqProxy(Z_CONTEXT);
		proxy.setBeanName("pullPushProxy-" + UUID.randomUUID());
		proxy.afterPropertiesSet();
		proxy.start();

		try (ZMQ.Socket pullSocket = Z_CONTEXT.createSocket(SocketType.PULL)) {
			await().until(proxy::isRunning);

			pullSocket.setReceiveTimeOut(5_000);
			pullSocket.connect("tcp://localhost:" + proxy.getBackendPort());

			ZeroMqMessageHandler messageHandler =
					new ZeroMqMessageHandler(Z_CONTEXT, "tcp://localhost:" + proxy.getFrontendPort(), SocketType.PUSH);
			messageHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
			messageHandler.setMessageConverter(new ByteArrayMessageConverter());
			messageHandler.afterPropertiesSet();
			messageHandler.start();

			try {
				Message<?> testMessage = new GenericMessage<>("test".getBytes());
				messageHandler.handleMessage(testMessage).subscribe();

				assertThat(pullSocket.recvStr()).isEqualTo("test");
			}
			finally {
				messageHandler.destroy();
			}
		}
		finally {
			proxy.destroy();
		}
	}

	@Test
	void testMessageHandlerForPubSubDisabledWrapTopic() {
		ZMQ.Socket subSocket = Z_CONTEXT.createSocket(SocketType.SUB);
		subSocket.setReceiveTimeOut(0);
		int port = subSocket.bindToRandomPort("tcp://*");
		subSocket.subscribe("test");

		ZeroMqMessageHandler messageHandler =
				new ZeroMqMessageHandler(Z_CONTEXT, "tcp://localhost:" + port, SocketType.PUB);
		messageHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		messageHandler.setTopicExpression(
				new FunctionExpression<Message<?>>((message) -> message.getHeaders().get("topic")));
		messageHandler.setMessageMapper(new EmbeddedHeadersJsonMessageMapper("*"));
		messageHandler.wrapTopic(false);
		messageHandler.afterPropertiesSet();
		messageHandler.start();

		Message<?> testMessage = MessageBuilder.withPayload("test").setHeader("topic", "testTopic").build();

		await().atMost(Duration.ofSeconds(20)).pollDelay(Duration.ofMillis(100))
				.untilAsserted(() -> {
					subSocket.subscribe("test");
					messageHandler.handleMessage(testMessage).subscribe();
					ZMsg msg = ZMsg.recvMsg(subSocket);
					assertThat(msg).isNotNull();
					assertThat(msg.pop().getString(ZMQ.CHARSET)).isEqualTo("testTopic");
					Message<?> capturedMessage =
							new EmbeddedHeadersJsonMessageMapper("*").toMessage(msg.getFirst().getData());
					assertThat(capturedMessage).isEqualTo(testMessage);
					msg.destroy();
				});

		messageHandler.destroy();
		subSocket.close();
	}

	@RetryingTest(10)
	void testMessageHandlerForPubSubWithBind() {
		int boundPort = TestSocketUtils.findAvailableTcpPort();
		ZeroMqMessageHandler messageHandler =
				new ZeroMqMessageHandler(Z_CONTEXT, boundPort, SocketType.PUB);
		messageHandler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		messageHandler.setTopicExpression(
				new FunctionExpression<Message<?>>((message) -> message.getHeaders().get("topic")));
		messageHandler.setMessageMapper(new EmbeddedHeadersJsonMessageMapper("*"));
		messageHandler.wrapTopic(false);
		messageHandler.afterPropertiesSet();
		messageHandler.start();

		ZMQ.Socket subSocket = Z_CONTEXT.createSocket(SocketType.SUB);
		subSocket.setReceiveTimeOut(0);
		subSocket.connect("tcp://localhost:" + boundPort);
		subSocket.subscribe("test");

		Message<?> testMessage = MessageBuilder.withPayload("test").setHeader("topic", "testTopic").build();

		await().atMost(Duration.ofSeconds(20)).pollDelay(Duration.ofMillis(100))
				.untilAsserted(() -> {
					subSocket.subscribe("test");
					messageHandler.handleMessage(testMessage).subscribe();
					ZMsg msg = ZMsg.recvMsg(subSocket);
					assertThat(msg).isNotNull();
					assertThat(msg.pop().getString(ZMQ.CHARSET)).isEqualTo("testTopic");
					Message<?> capturedMessage =
							new EmbeddedHeadersJsonMessageMapper("*").toMessage(msg.getFirst().getData());
					assertThat(capturedMessage).isEqualTo(testMessage);
					msg.destroy();
				});

		messageHandler.destroy();
		subSocket.close();
	}

}
