/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttClientBuilder;
import com.hivemq.client.mqtt.MqttClientState;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedListener;
import com.hivemq.client.mqtt.lifecycle.MqttDisconnectSource;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
 * keeps its connection and is stopped the same way.
 *
 * @param <C> the MQTT client type
 *
 * @author Byeonghun Hwang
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
	 * @param callClearStopRequest whether {@code start()} connects through {@code clearStopRequest()}.
	 * @param beforeConnect called by {@code start()} right before it connects the client.
	 * @param beforeConnectIfStartedWhileDisconnecting called before {@code connectIfStartedWhileDisconnecting()}.
	 * @return the client manager.
	 */
	protected abstract AbstractMqttClientManager<C, ?> createClientManagerWithAsyncStart(
			MqttClientBuilder clientBuilder, boolean callClearStopRequest, Runnable beforeConnect,
			Runnable beforeConnectIfStartedWhileDisconnecting);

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
		startClientManager(100, 1000);
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.close();
		this.toxiproxy.enable();

		awaitDisconnected();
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
	void restartWhileDisconnectingClientReconnectedAfterStopReconnectsAgain() throws Exception {
		var userDisconnectStarted = new CountDownLatch(1);
		var restarted = new CountDownLatch(1);
		// Runs on the event loop before the listener of the client manager, while the client is still CONNECTED:
		// holding the event loop here lets start() run before the client manager decides on the reconnect.
		MqttClientDisconnectedListener holdUserDisconnect = disconnectedContext -> {
			if (disconnectedContext.getSource() == MqttDisconnectSource.USER) {
				userDisconnectStarted.countDown();
				try {
					restarted.await(10, TimeUnit.SECONDS);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
		};
		// The reconnect delay must outlast stop() and enabling the proxy, so the scheduled reconnect succeeds.
		AbstractMqttClientManager<C, ?> clientManager = startClientManager(2000, 2000, holdUserDisconnect);
		var callbackCalled = new CountDownLatch(1);
		clientManager.addCallback(connectedContext -> callbackCalled.countDown());
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.stop();
		this.toxiproxy.enable();
		try {
			// The reconnect scheduled before stop() succeeds, and onConnected() disconnects the client.
			assertThat(userDisconnectStarted.await(10, TimeUnit.SECONDS)).isTrue();
			// The client is still CONNECTED, so start() does not connect it.
			this.context.start();
		}
		finally {
			restarted.countDown();
		}

		assertThat(callbackCalled.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(this.client.getState()).isEqualTo(MqttClientState.CONNECTED);
		assertThat(clientManager.isRunning()).isTrue();
	}

	@Test
	void disconnectByApplicationWhileRunningKeepsClientDisconnected() throws IOException {
		startClientManager(100, 1000);

		disconnect(this.client);

		awaitStaysDisconnected();
	}

	@Test
	void managerNotCallingSuperStartKeepsConnectionAndReconnects() throws Exception {
		AbstractMqttClientManager<C, ?> clientManager =
				createClientManagerWithAsyncStart(clientBuilder(100, 1000), false);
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
		startContext(createClientManagerWithAsyncStart(clientBuilder(100, 1000), false));
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.close();

		awaitDisconnected();
		this.toxiproxy.enable();
		awaitStaysDisconnected();
	}

	@Test
	void restartWhileReconnectingResumesReconnectOfManagerClearingStopRequest() throws IOException {
		// The reconnect delay must outlast stop() and start(), so the scheduled reconnect is still pending.
		AbstractMqttClientManager<C, ?> clientManager =
				createClientManagerWithAsyncStart(clientBuilder(2000, 2000), true);
		startContext(clientManager);
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.stop();
		this.context.start();
		this.toxiproxy.enable();

		awaitConnected();
		awaitStaysConnected();
		assertThat(clientManager.isRunning()).isTrue();
	}

	@Test
	void restartAfterStopConnectsManagerClearingStopRequestAgain() throws Exception {
		AbstractMqttClientManager<C, ?> clientManager =
				createClientManagerWithAsyncStart(clientBuilder(100, 1000), true);
		startContext(clientManager);

		this.context.stop();
		awaitDisconnected();
		var callbackCalled = new CountDownLatch(1);
		clientManager.addCallback(connectedContext -> callbackCalled.countDown());
		this.context.start();

		assertThat(callbackCalled.await(10, TimeUnit.SECONDS)).isTrue();
		awaitStaysConnected();
		assertThat(clientManager.isRunning()).isTrue();
	}

	@Test
	void restartAfterDisconnectingClientReconnectedAfterStopConnectsManagerClearingStopRequestOnce()
			throws Exception {

		var restarting = new AtomicBoolean();
		var connecting = new CountDownLatch(1);
		var lock = new AtomicReference<ReentrantLock>();
		Runnable awaitCallbackWaitingForLock = () -> {
			if (restarting.get()) {
				connecting.countDown();
				// clearStopRequest() holds the lock while it connects, so the callback of onConnected() waits for it.
				await().atMost(Duration.ofSeconds(10)).until(() -> lock.get().hasQueuedThreads());
			}
		};
		Runnable holdCallbackUntilConnecting = () -> {
			try {
				connecting.await(10, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		};
		// The reconnect delay must outlast stop() and enabling the proxy, so the scheduled reconnect succeeds.
		AbstractMqttClientManager<C, ?> clientManager = createClientManagerWithAsyncStart(clientBuilder(2000, 2000),
				true, awaitCallbackWaitingForLock, holdCallbackUntilConnecting);
		lock.set((ReentrantLock) clientManager.lock);
		startContext(clientManager);
		this.toxiproxy.disable();
		awaitReconnecting();

		this.context.stop();
		this.toxiproxy.enable();
		// The reconnect scheduled before stop() succeeds, onConnected() disconnects the client,
		// and its callback is held before it decides whether to connect.
		awaitDisconnected();
		var callbackCalled = new CountDownLatch(1);
		clientManager.addCallback(connectedContext -> callbackCalled.countDown());
		restarting.set(true);
		// The client is DISCONNECTED, so start() connects it, and the callback must not connect it as well.
		this.context.start();

		assertThat(callbackCalled.await(10, TimeUnit.SECONDS)).isTrue();
		awaitStaysConnected();
		assertThat(clientManager.isRunning()).isTrue();
		assertThat(this.connectionFailedEvents).isEmpty();
	}

	@Test
	void startWhileConnectingDoesNotConnectManagerClearingStopRequestAgain() throws IOException {
		var connects = new AtomicInteger();
		AbstractMqttClientManager<C, ?> clientManager = createClientManagerWithAsyncStart(clientBuilder(100, 1000),
				true, connects::incrementAndGet, () -> { });
		// Delays the CONNACK, so the client stays CONNECTING.
		this.toxiproxy.toxics().latency("delayed-connack", ToxicDirection.DOWNSTREAM, 2000);
		refreshContext(clientManager);
		assertThat(this.client.getState()).isEqualTo(MqttClientState.CONNECTING);

		clientManager.start();

		assertThat(connects).hasValue(1);
		awaitConnected();
	}

	private AbstractMqttClientManager<C, ?> createClientManagerWithAsyncStart(MqttClientBuilder clientBuilder,
			boolean callClearStopRequest) {

		return createClientManagerWithAsyncStart(clientBuilder, callClearStopRequest, () -> { }, () -> { });
	}

	private AbstractMqttClientManager<C, ?> startClientManager(long initialDelayMillis, long maxDelayMillis,
			MqttClientDisconnectedListener... disconnectedListeners) {

		AbstractMqttClientManager<C, ?> clientManager =
				createClientManager(clientBuilder(initialDelayMillis, maxDelayMillis, disconnectedListeners));
		startContext(clientManager);
		return clientManager;
	}

	private MqttClientBuilder clientBuilder(long initialDelayMillis, long maxDelayMillis,
			MqttClientDisconnectedListener... disconnectedListeners) {

		MqttClientBuilder clientBuilder = MqttClient.builder()
				.serverHost(PROXY_CONTAINER.getHost())
				.serverPort(PROXY_CONTAINER.getMappedPort(this.proxyPort))
				.automaticReconnect()
				.initialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
				.maxDelay(maxDelayMillis, TimeUnit.MILLISECONDS)
				.applyAutomaticReconnect();
		for (MqttClientDisconnectedListener disconnectedListener : disconnectedListeners) {
			clientBuilder = clientBuilder.addDisconnectedListener(disconnectedListener);
		}
		return clientBuilder;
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
