/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ip.udp;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.integration.ip.IpHeaders;
import org.springframework.integration.ip.udp.outbound.UnicastSendingMessageHandler;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * @author Mark Fisher
 * @author Gary Russell
 * @author Marcin Pilaczynski
 * @author Artem Bilan
 * @author Adam Xu
 *
 * @since 2.0
 */
public class DatagramPacketSendingHandlerTests implements TestApplicationContextAware {

	@Test
	public void verifySend() throws Exception {
		byte[] buffer = new byte[8];
		final DatagramPacket receivedPacket = new DatagramPacket(buffer, buffer.length);
		final CountDownLatch received = new CountDownLatch(1);
		final AtomicInteger testPort = new AtomicInteger();
		final CountDownLatch listening = new CountDownLatch(1);
		new SimpleAsyncTaskExecutor("verifySend-")
				.execute(() -> {
					try {
						DatagramSocket socket = new DatagramSocket();
						testPort.set(socket.getLocalPort());
						listening.countDown();
						socket.receive(receivedPacket);
						received.countDown();
						socket.close();
					}
					catch (Exception e) {
						e.printStackTrace();
					}
				});
		assertThat(listening.await(10, TimeUnit.SECONDS)).isTrue();
		UnicastSendingMessageHandler handler =
				new UnicastSendingMessageHandler("localhost", testPort.get());
		String payload = "foo";
		handler.handleMessage(MessageBuilder.withPayload(payload).build());
		assertThat(received.await(3000, TimeUnit.MILLISECONDS)).isTrue();
		byte[] src = receivedPacket.getData();
		int length = receivedPacket.getLength();
		int offset = receivedPacket.getOffset();
		byte[] dest = new byte[length];
		System.arraycopy(src, offset, dest, 0, length);
		assertThat(new String(dest)).isEqualTo(payload);
		handler.stop();
	}

	@Test
	public void verifySendWithAck() throws Exception {

		final AtomicInteger testPort = new AtomicInteger();
		final AtomicInteger ackPort = new AtomicInteger();

		byte[] buffer = new byte[1000];
		final DatagramPacket receivedPacket = new DatagramPacket(buffer, buffer.length);
		final CountDownLatch listening = new CountDownLatch(1);
		final CountDownLatch ackListening = new CountDownLatch(1);
		final CountDownLatch ackSent = new CountDownLatch(1);
		new SimpleAsyncTaskExecutor("verifySendWithAck-")
				.execute(() -> {
					try {
						DatagramSocket socket = new DatagramSocket();
						testPort.set(socket.getLocalPort());
						listening.countDown();
						assertThat(ackListening.await(10, TimeUnit.SECONDS)).isTrue();
						socket.receive(receivedPacket);
						socket.close();
						DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
						mapper.setAcknowledge(true);
						mapper.setLengthCheck(true);
						mapper.setBeanFactory(TEST_INTEGRATION_CONTEXT);
						Message<byte[]> message = mapper.toMessage(receivedPacket);
						Object id = message.getHeaders().get(IpHeaders.ACK_ID);
						byte[] ack = id.toString().getBytes();
						DatagramPacket ackPack = new DatagramPacket(ack, ack.length,
								new InetSocketAddress("localHost", ackPort.get()));
						DatagramSocket out = new DatagramSocket();
						out.send(ackPack);
						out.close();
						ackSent.countDown();
					}
					catch (Exception e) {
						e.printStackTrace();
					}
				});
		listening.await(10000, TimeUnit.MILLISECONDS);
		UnicastSendingMessageHandler handler =
				new UnicastSendingMessageHandler("localhost", testPort.get(), true, true, "localhost", 0, 5000);
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.afterPropertiesSet();
		handler.start();
		waitAckListening(handler);
		ackPort.set(handler.getAckPort());
		ackListening.countDown();
		String payload = "foobar";
		handler.handleMessage(MessageBuilder.withPayload(payload).build());
		assertThat(ackSent.await(10000, TimeUnit.MILLISECONDS)).isTrue();
		byte[] src = receivedPacket.getData();
		int length = receivedPacket.getLength();
		int offset = receivedPacket.getOffset();
		byte[] dest = new byte[6];
		System.arraycopy(src, offset + length - 6, dest, 0, 6);
		assertThat(new String(dest)).isEqualTo(payload);
		handler.stop();
	}

	@Test
	public void verifySendWithAckAndLongAckHost() throws Exception {
		String longAckHost = "udp-ack-receiver-0.udp-ack-headless.production.svc.cluster.local";
		String payload = "abc";
		AtomicInteger testPort = new AtomicInteger();
		AtomicInteger ackPort = new AtomicInteger();
		byte[] buffer = new byte[1000];
		DatagramPacket receivedPacket = new DatagramPacket(buffer, buffer.length);
		CountDownLatch listening = new CountDownLatch(1);
		CountDownLatch ackListening = new CountDownLatch(1);
		CompletableFuture<Message<byte[]>> receivedMessage = new CompletableFuture<>();
		new SimpleAsyncTaskExecutor("verifySendWithAckAndLongAckHost-")
				.execute(() -> {
					try (DatagramSocket socket = new DatagramSocket()) {
						testPort.set(socket.getLocalPort());
						listening.countDown();
						if (!ackListening.await(10, TimeUnit.SECONDS)) {
							receivedMessage.completeExceptionally(new IllegalStateException("Ack listener did not start"));
							return;
						}
						socket.receive(receivedPacket);
						DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
						mapper.setAcknowledge(true);
						mapper.setLengthCheck(true);
						mapper.setBeanFactory(TEST_INTEGRATION_CONTEXT);
						Message<byte[]> message = mapper.toMessage(receivedPacket);
						if (message == null) {
							receivedMessage.completeExceptionally(new IllegalStateException("Mapped message was null"));
							return;
						}
						Object id = message.getHeaders().get(IpHeaders.ACK_ID);
						if (id == null) {
							receivedMessage.completeExceptionally(new IllegalStateException("Missing IpHeaders.ACK_ID"));
							return;
						}
						byte[] ack = id.toString().getBytes(StandardCharsets.UTF_8);
						DatagramPacket ackPack = new DatagramPacket(ack, ack.length,
								new InetSocketAddress("localhost", ackPort.get()));
						try (DatagramSocket out = new DatagramSocket()) {
							out.send(ackPack);
						}
						receivedMessage.complete(message);
					}
					catch (Throwable ex) {
						receivedMessage.completeExceptionally(ex);
					}
				});
		assertThat(listening.await(10, TimeUnit.SECONDS)).isTrue();
		UnicastSendingMessageHandler handler =
				new UnicastSendingMessageHandler("localhost", testPort.get(), true, true, longAckHost, 0, 5000);
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.afterPropertiesSet();
		handler.start();
		try {
			waitAckListening(handler);
			ackPort.set(handler.getAckPort());
			ackListening.countDown();
			handler.handleMessage(MessageBuilder.withPayload(payload).build());
			Message<byte[]> message = receivedMessage.get(10, TimeUnit.SECONDS);
			assertThat(message.getHeaders().get(IpHeaders.ACK_ADDRESS)).isEqualTo(longAckHost + ":" + ackPort.get());
			assertThat(new String(message.getPayload(), StandardCharsets.UTF_8)).isEqualTo(payload);
		}
		finally {
			handler.stop();
		}
	}

	public void waitAckListening(UnicastSendingMessageHandler handler) {
		await("Handler not listening").atMost(Duration.ofSeconds(10)).until(() -> handler.getAckPort() > 0);
	}

}
