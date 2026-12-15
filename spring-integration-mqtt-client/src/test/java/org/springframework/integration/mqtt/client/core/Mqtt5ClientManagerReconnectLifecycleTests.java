/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import com.hivemq.client.mqtt.MqttClientState;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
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
 * Verifies that stopping the {@link Mqtt5ClientManager} while the client is waiting
 * for an automatic reconnect ends the reconnect cycle.
 *
 * @author Byeonghun Hwang
 *
 * @since 7.2.1
 */
class Mqtt5ClientManagerReconnectLifecycleTests implements MqttContainerTest, ToxiproxyContainerTest {

	static final int PROXY_PORT = PROXY_PORT_FOR_MQTT + 1;

	static Proxy toxiproxy;

	final List<MqttConnectionFailedEvent> connectionFailedEvents = new CopyOnWriteArrayList<>();

	AnnotationConfigApplicationContext context;

	Mqtt5Client client;

	@BeforeAll
	static void createProxy() throws IOException {
		var proxyClient = new ToxiproxyClient(PROXY_CONTAINER.getHost(), PROXY_CONTAINER.getControlPort());
		toxiproxy = proxyClient.createProxy("mqtt5ClientManagerLifecycleProxy", "0.0.0.0:" + PROXY_PORT,
				"mqtt-broker:" + MQTT_PORT);
	}

	@AfterAll
	static void deleteProxy() throws IOException {
		if (toxiproxy != null) {
			toxiproxy.delete();
		}
	}

	@BeforeEach
	void enableProxy() throws IOException {
		toxiproxy.enable();
	}

	@AfterEach
	void cleanUp() throws IOException {
		toxiproxy.enable();
		if (this.context != null) {
			this.context.close();
		}
		if (this.client != null && this.client.getState().isConnected()) {
			this.client.toBlocking().disconnect();
		}
	}

	@Test
	void closeWhileReconnectingEndsReconnectCycle() throws IOException {
		startClientManager(100, 1000);
		toxiproxy.disable();
		awaitReconnecting();

		this.context.close();

		awaitDisconnected();
		toxiproxy.enable();
		awaitStaysDisconnected();
	}

	@Test
	void closeWhileReconnectingDisconnectsClientReconnectedAfterClose() throws IOException {
		startClientManager(100, 1000);
		toxiproxy.disable();
		awaitReconnecting();

		this.context.close();
		toxiproxy.enable();

		awaitDisconnected();
		awaitStaysDisconnected();
	}

	@Test
	void restartWhileReconnectingResumesReconnect() throws IOException {
		// The reconnect delay must outlast stop() and start(), so the scheduled reconnect is still pending.
		Mqtt5ClientManager clientManager = startClientManager(2000, 2000);
		toxiproxy.disable();
		awaitReconnecting();

		this.context.stop();
		this.context.start();
		toxiproxy.enable();

		await().atMost(Duration.ofSeconds(10)).until(() -> this.client.getState() == MqttClientState.CONNECTED);
		assertThat(clientManager.isRunning()).isTrue();
		assertThat(this.connectionFailedEvents).isEmpty();
	}

	private Mqtt5ClientManager startClientManager(long initialDelayMillis, long maxDelayMillis) {
		var clientManager = new Mqtt5ClientManager(Mqtt5Client.builder()
				.serverHost(PROXY_CONTAINER.getHost())
				.serverPort(PROXY_CONTAINER.getMappedPort(PROXY_PORT))
				.automaticReconnect()
				.initialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
				.maxDelay(maxDelayMillis, TimeUnit.MILLISECONDS)
				.applyAutomaticReconnect()
				.build()
				.getConfig());
		this.context = new AnnotationConfigApplicationContext();
		this.context.registerBean(Mqtt5ClientManager.class, () -> clientManager);
		this.context.addApplicationListener(
				(ApplicationListener<MqttConnectionFailedEvent>) this.connectionFailedEvents::add);
		this.context.refresh();
		this.client = clientManager.getClient();
		assertThat(this.client.getState()).isEqualTo(MqttClientState.CONNECTED);
		return clientManager;
	}

	private void awaitReconnecting() {
		await().atMost(Duration.ofSeconds(30)).until(() -> this.client.getState().isConnectedOrReconnect()
				&& !this.client.getState().isConnected());
	}

	private void awaitDisconnected() {
		await().atMost(Duration.ofSeconds(10)).until(() -> this.client.getState() == MqttClientState.DISCONNECTED);
	}

	private void awaitStaysDisconnected() {
		await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
				.until(() -> this.client.getState() == MqttClientState.DISCONNECTED);
	}

}
