/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttClientBuilder;
import com.hivemq.client.mqtt.MqttClientState;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.integration.mqtt.client.MqttContainerTest;
import org.springframework.integration.mqtt.client.ToxiproxyContainerTest;
import org.springframework.integration.mqtt.client.event.MqttConnectionFailedEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Verifies that stopping a client manager while its client is waiting for an automatic reconnect
 * ends the reconnect cycle, and that starting it again leaves the client connected.
 * Also verifies that a client manager whose {@code start()} does not call {@code super.start()}
 * keeps its connection and is stopped the same way,
 * and that an unavailable broker does not block {@code start()}.
 *
 * @param <C> the MQTT client type
 *
 * @author Byeonghun Hwang
 * @author Michael Zöller
 *
 * @since 7.2.2
 */
abstract class AbstractClientManagerReconnectLifecycleTests<C extends MqttClient>
		implements MqttContainerTest, ToxiproxyContainerTest {

	private final int proxyPort;

	private final List<MqttConnectionFailedEvent> connectionFailedEvents = new CopyOnWriteArrayList<>();

	private Proxy toxiproxy;

	private AnnotationConfigApplicationContext context;

	private C client;

	protected AbstractClientManagerReconnectLifecycleTests(int proxyPort) {
		this.proxyPort = proxyPort;
	}

	protected abstract AbstractMqttClientManager<C, ?> createClientManager(MqttClientBuilder clientBuilder);

	/**
	 * Create a client manager whose {@code start()} connects asynchronously and does not call {@code super.start()}.
	 * @param clientBuilder the builder of the client configuration.
	 * @return the client manager.
	 */
	protected abstract AbstractMqttClientManager<C, ?> createClientManagerWithAsyncStart(
			MqttClientBuilder clientBuilder);

	protected abstract void connectAsync(C client);

	protected abstract void disconnect(C client);

	@BeforeEach
	void createProxy() throws IOException {
		var proxyClient = new ToxiproxyClient(PROXY_CONTAINER.getHost(), PROXY_CONTAINER.getControlPort());
		this.toxiproxy = proxyClient.createProxy(getClass().getSimpleName(), "0.0.0.0:" + this.proxyPort,
				"mqtt-broker:" + MQTT_PORT);
	}

	@AfterEach
	void cleanUp() throws IOException {
		try {
			// A failed test may have left the proxy disabled: let a pending reconnect finish so the client can be closed
			this.toxiproxy.enable();
			if (this.context != null) {
				this.context.close();
			}
			if (this.client != null) {
				await().atMost(Duration.ofSeconds(10))
						.until(() -> !this.client.getState().isConnectedOrReconnect()
								|| this.client.getState().isConnected());
				if (this.client.getState().isConnected()) {
					disconnect(this.client);
				}
			}
		}
		finally {
			this.toxiproxy.delete();
		}
	}

	@Test
	void closeWhileReconnectingEndsReconnectCycle() throws IOException {
		startClientManager(100, 1000);
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.close();

		awaitDisconnected();
		this.toxiproxy.enable();
		awaitStaysDisconnected();
	}

	@Test
	void closeWhileReconnectingDisconnectsClientReconnectedAfterClose() throws IOException {
		// The reconnect delay must outlast close() and enabling the proxy, so the scheduled reconnect succeeds.
		var connects = new AtomicInteger();
		AbstractMqttClientManager<C, ?> clientManager = createClientManager(
				clientBuilder(2000, 2000).addConnectedListener(connectedContext -> connects.incrementAndGet()));
		startContext(clientManager);
		var callbackCalled = new AtomicBoolean();
		clientManager.addCallback(connectedContext -> callbackCalled.set(true));
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.close();
		this.toxiproxy.enable();

		awaitDisconnected();
		awaitStaysDisconnected();
		assertThat(connects).hasValue(2);
		assertThat(callbackCalled).isFalse();
	}

	@Test
	void closeWhileStartWaitsForBrokerReturns() throws Exception {
		startClientManager(100, 1000);
		this.context.stop();
		this.toxiproxy.disable();
		CompletableFuture<Void> start = CompletableFuture.runAsync(this.context::start);
		awaitReconnecting();

		CompletableFuture<Void> close = CompletableFuture.runAsync(this.context::close);

		assertThat(close).succeedsWithin(Duration.ofSeconds(10));
		assertThat(start).succeedsWithin(Duration.ofSeconds(10));
		this.toxiproxy.enable();
		awaitStaysDisconnected();
	}

	@Test
	void restartWhileReconnectingResumesReconnect() throws IOException {
		// The reconnect delay must outlast stop() and start(), so the scheduled reconnect is still pending.
		AbstractMqttClientManager<C, ?> clientManager = startClientManager(2000, 2000);
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.stop();
		this.context.start();
		this.toxiproxy.enable();

		await().atMost(Duration.ofSeconds(10)).until(() -> this.client.getState() == MqttClientState.CONNECTED);
		assertThat(clientManager.isRunning()).isTrue();
		assertThat(this.connectionFailedEvents).isEmpty();
	}

	@Test
	void managerNotCallingSuperStartKeepsConnectionAndReconnects() throws Exception {
		AbstractMqttClientManager<C, ?> clientManager =
				createClientManagerWithAsyncStart(clientBuilder(100, 1000));
		var callbackCalled = new CountDownLatch(1);
		clientManager.addCallback(connectedContext -> callbackCalled.countDown());

		startContext(clientManager);

		assertThat(callbackCalled.await(10, TimeUnit.SECONDS)).isTrue();
		awaitStaysConnected();
		assertThat(clientManager.isRunning()).isTrue();

		this.toxiproxy.disable();
		awaitReconnecting();
		assertThat(clientManager.isRunning()).isTrue();
		this.toxiproxy.enable();
		awaitConnected();
	}

	@Test
	void closeWhileReconnectingEndsReconnectCycleOfManagerNotCallingSuperStart() throws IOException {
		startContext(createClientManagerWithAsyncStart(clientBuilder(100, 1000)));
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.close();

		awaitDisconnected();
		this.toxiproxy.enable();
		awaitStaysDisconnected();
	}

	@Test
	void restartConnectsManagerNotCallingSuperStart() {
		AbstractMqttClientManager<C, ?> clientManager = createClientManagerWithAsyncStart(clientBuilder(100, 1000));
		startContext(clientManager);

		this.context.stop();
		assertThat(this.client.getState()).isEqualTo(MqttClientState.DISCONNECTED);
		// A stop() of a disconnected client must not affect the next start().
		clientManager.stop();
		this.context.start();

		awaitConnected();
		awaitStaysConnected();
		assertThat(clientManager.isRunning()).isTrue();
	}

	@Test
	void restartAfterReconnectEndedConnectsManagerNotCallingSuperStart() throws IOException {
		AbstractMqttClientManager<C, ?> clientManager = createClientManagerWithAsyncStart(clientBuilder(100, 1000));
		startContext(clientManager);
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.stop();
		awaitDisconnected();
		this.toxiproxy.enable();
		this.context.start();

		awaitConnected();
		awaitStaysConnected();
		assertThat(clientManager.isRunning()).isTrue();
	}

	@Test
	@Timeout(30)
	void startWithUnavailableBrokerConnectsInBackground() throws Exception {
		this.toxiproxy.disable();

		AbstractMqttClientManager<C, ?> clientManager = createClientManager(clientBuilder(100, 1000));
		refreshContext(clientManager);
		var callbackCalled = new CountDownLatch(1);
		clientManager.addCallback(connectedContext -> callbackCalled.countDown());

		assertThat(clientManager.isRunning()).isTrue();
		assertThat(clientManager.isConnected()).isFalse();
		assertThat(this.connectionFailedEvents).hasSize(1);

		this.toxiproxy.enable();

		assertThat(callbackCalled.await(10, TimeUnit.SECONDS)).isTrue();
		awaitConnected();
	}

	@Test
	@Timeout(30)
	void closeAfterStartWithUnavailableBrokerEndsConnectionAttempts() throws IOException {
		this.toxiproxy.disable();
		refreshContext(createClientManager(clientBuilder(100, 1000)));

		this.context.close();

		awaitDisconnected();
		this.toxiproxy.enable();
		awaitStaysDisconnected();
	}

	@Test
	@Timeout(30)
	void startWithUnavailableBrokerFailsWithoutAutomaticReconnect() throws IOException {
		this.toxiproxy.disable();

		AbstractMqttClientManager<C, ?> clientManager = createClientManager(clientBuilder());
		refreshContext(clientManager);

		assertThat(clientManager.isRunning()).isFalse();
		assertThat(this.connectionFailedEvents).hasSize(1);

		this.toxiproxy.enable();
		clientManager.start();

		assertThat(clientManager.isRunning()).isTrue();
		assertThat(clientManager.isConnected()).isTrue();
	}

	@Test
	@Timeout(30)
	void startWhileClientIsConnectingDoesNotConnectAgain() throws IOException {
		try (var silentBroker = new ServerSocket(0)) {
			// The broker never answers, so the client stays CONNECTING.
			AbstractMqttClientManager<C, ?> clientManager = createClientManager(
					MqttClient.builder().serverHost("localhost").serverPort(silentBroker.getLocalPort()));
			clientManager.setApplicationEventPublisher(
					event -> this.connectionFailedEvents.add((MqttConnectionFailedEvent) event));
			clientManager.afterPropertiesSet();
			connectAsync(clientManager.getClient());
			assertThat(clientManager.getClient().getState()).isEqualTo(MqttClientState.CONNECTING);

			clientManager.start();

			assertThat(this.connectionFailedEvents).isEmpty();
			assertThat(clientManager.isRunning()).isTrue();
		}
	}

	@Test
	@Timeout(30)
	void closeAfterStartInterruptedInConnectCallbackDisconnectsClient() {
		AbstractMqttClientManager<C, ?> clientManager = createClientManager(clientBuilder(100, 1000));
		Thread startingThread = Thread.currentThread();
		clientManager.addCallback(connectedContext -> {
			startingThread.interrupt();
			// Stay in the callback until start() has handled the interrupt.
			await().atMost(Duration.ofSeconds(10)).until(() -> !clientManager.isRunning());
		});

		refreshContext(clientManager);
		// Clear the interrupt flag, so it does not affect the rest of the test.
		assertThat(Thread.interrupted()).isTrue();

		this.context.close();

		awaitDisconnected();
	}

	private AbstractMqttClientManager<C, ?> startClientManager(long initialDelayMillis, long maxDelayMillis) {
		AbstractMqttClientManager<C, ?> clientManager =
				createClientManager(clientBuilder(initialDelayMillis, maxDelayMillis));
		startContext(clientManager);
		return clientManager;
	}

	private MqttClientBuilder clientBuilder() {
		return MqttClient.builder()
				.serverHost(PROXY_CONTAINER.getHost())
				.serverPort(PROXY_CONTAINER.getMappedPort(this.proxyPort));
	}

	private MqttClientBuilder clientBuilder(long initialDelayMillis, long maxDelayMillis) {
		return clientBuilder()
				.automaticReconnect()
				.initialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
				.maxDelay(maxDelayMillis, TimeUnit.MILLISECONDS)
				.applyAutomaticReconnect();
	}

	private void startContext(AbstractMqttClientManager<C, ?> clientManager) {
		refreshContext(clientManager);
		// A client manager that connects asynchronously is not connected yet when the context has been refreshed.
		awaitConnected();
	}

	private void refreshContext(AbstractMqttClientManager<C, ?> clientManager) {
		this.context = new AnnotationConfigApplicationContext();
		this.context.registerBean("clientManager", AbstractMqttClientManager.class, () -> clientManager);
		this.context.addApplicationListener(
				(ApplicationListener<MqttConnectionFailedEvent>) this.connectionFailedEvents::add);
		this.context.refresh();
		this.client = clientManager.getClient();
	}

	private void awaitReconnecting() {
		await().atMost(Duration.ofSeconds(30)).until(() -> this.client.getState().isConnectedOrReconnect()
				&& !this.client.getState().isConnected());
	}

	private void awaitConnected() {
		await().atMost(Duration.ofSeconds(10)).until(() -> this.client.getState() == MqttClientState.CONNECTED);
	}

	private void awaitStaysConnected() {
		await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
				.until(() -> this.client.getState() == MqttClientState.CONNECTED);
	}

	private void awaitDisconnected() {
		await().atMost(Duration.ofSeconds(10)).until(() -> this.client.getState() == MqttClientState.DISCONNECTED);
	}

	private void awaitStaysDisconnected() {
		await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
				.until(() -> this.client.getState() == MqttClientState.DISCONNECTED);
	}

}
