/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.inbound;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.mqtt5.Mqtt5BlockingClient;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import com.hivemq.client.mqtt.mqtt5.message.connect.Mqtt5Connect;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import io.reactivex.schedulers.Schedulers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.mqtt.client.MqttContainerTest;
import org.springframework.integration.mqtt.client.ToxiproxyContainerTest;
import org.springframework.integration.mqtt.client.core.Mqtt5ClientManager;
import org.springframework.messaging.Message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Verifies that an adapter, whose unsubscription on stop is not acknowledged before the client manager disconnects,
 * subscribes again when it is started again.
 *
 * @author Michael Zöller
 *
 * @since 7.2.2
 */
class Mqtt5UnsubscribeOnStopTests implements MqttContainerTest, ToxiproxyContainerTest {

	static final String TOPIC = "topic-for-mqtt-v5-unsubscribe-on-stop";

	static final int PROXY_PORT = PROXY_PORT_FOR_MQTT + 4;

	private Proxy toxiproxy;

	private Mqtt5BlockingClient mqtt5TestClient;

	private AnnotationConfigApplicationContext context;

	@BeforeEach
	void setUp() throws IOException {
		var proxyClient = new ToxiproxyClient(PROXY_CONTAINER.getHost(), PROXY_CONTAINER.getControlPort());
		this.toxiproxy = proxyClient.createProxy(getClass().getSimpleName(), "0.0.0.0:" + PROXY_PORT,
				"mqtt-broker:" + MQTT_PORT);
		this.mqtt5TestClient = Mqtt5Client.builder()
				.identifier("mqtt5-unsubscribe-on-stop-test-client")
				.serverHost(MQTT_CONTAINER.getHost())
				.serverPort(MQTT_CONTAINER.getFirstMappedPort())
				.buildBlocking();
		this.mqtt5TestClient.connect();
	}

	@AfterEach
	void tearDown() throws IOException {
		try {
			if (this.context != null) {
				this.context.close();
			}
			if (this.mqtt5TestClient.getState().isConnected()) {
				this.mqtt5TestClient.disconnect();
			}
		}
		finally {
			this.toxiproxy.delete();
		}
	}

	@Test
	void restartAfterStopBeforeUnsubAckSubscribesAgain() throws IOException {
		var clientManager = new Mqtt5ClientManager(Mqtt5Client.builder()
				.serverHost(PROXY_CONTAINER.getHost())
				.serverPort(PROXY_CONTAINER.getMappedPort(PROXY_PORT))
				.build()
				.getConfig());
		var adapter = new Mqtt5MessageDrivenChannelAdapter(clientManager, TOPIC);
		var outputChannel = new QueueChannel();
		adapter.setOutputChannel(outputChannel);
		adapter.setPayloadType(String.class);
		startContext(clientManager, adapter);
		await().untilTrue(adapter.isSubscribed);
		// The UNSUBACK never arrives, so the session of the client ends before the unsubscription is acknowledged,
		// as when the client manager disconnects right after this adapter has sent the UNSUBSCRIBE.
		this.toxiproxy.toxics().timeout("no-unsuback", ToxicDirection.DOWNSTREAM, 500);

		this.context.stop();

		await().untilFalse(adapter.isUnsubscribing);
		assertThat(adapter.isSubscribed).isFalse();

		this.toxiproxy.toxics().get("no-unsuback").remove();
		this.context.start();
		await().untilTrue(adapter.isSubscribed);
		this.mqtt5TestClient.publishWith()
				.topic(TOPIC)
				.payload("published-after-restart".getBytes())
				.qos(MqttQos.AT_LEAST_ONCE)
				.send();

		assertThat(outputChannel.receive(10000))
				.extracting(Message::getPayload)
				.isEqualTo("published-after-restart");
	}

	@Test
	void restartWhileUnsubscribeIsPendingAcrossReconnectSubscribesAgain() throws Exception {
		// The callbacks of the client futures run on the application scheduler, the connected listeners do not:
		// holding the scheduler makes the failed unsubscription complete after onClientConnected() has returned.
		var holdCallbacks = new AtomicBoolean();
		var clientConnectedHandled = new CountDownLatch(1);
		ExecutorService callbackExecutor = Executors.newSingleThreadExecutor();
		try {
			var clientManager = new Mqtt5ClientManager(Mqtt5Client.builder()
					.serverHost(PROXY_CONTAINER.getHost())
					.serverPort(PROXY_CONTAINER.getMappedPort(PROXY_PORT))
					.executorConfig()
					.applicationScheduler(Schedulers.from(task -> callbackExecutor.execute(() -> {
						if (holdCallbacks.get()) {
							awaitQuietly(clientConnectedHandled);
						}
						task.run();
					})))
					.applyExecutorConfig()
					.build()
					.getConfig());
			// The session survives the disconnect, so the pending unsubscription fails only on the next CONNACK.
			clientManager.setMqttConnect(Mqtt5Connect.builder().cleanStart(true).sessionExpiryInterval(60).build());
			var adapter = new Mqtt5MessageDrivenChannelAdapter(clientManager, TOPIC) {

				@Override
				public void onClientConnected(MqttClientConnectedContext context) {
					super.onClientConnected(context);
					if (holdCallbacks.get()) {
						clientConnectedHandled.countDown();
					}
				}

			};
			var outputChannel = new QueueChannel();
			adapter.setOutputChannel(outputChannel);
			adapter.setPayloadType(String.class);
			startContext(clientManager, adapter);
			await().untilTrue(adapter.isSubscribed);
			this.toxiproxy.toxics().timeout("no-unsuback", ToxicDirection.DOWNSTREAM, 0);

			adapter.stop();
			adapter.start();
			// The unsubscription is still pending, so the restarted adapter does not subscribe.
			assertThat(adapter.isUnsubscribing).isTrue();
			clientManager.stop();
			this.toxiproxy.toxics().get("no-unsuback").remove();
			holdCallbacks.set(true);
			clientManager.start();

			await().untilFalse(adapter.isUnsubscribing);
			await().untilTrue(adapter.isSubscribed);
			this.mqtt5TestClient.publishWith()
					.topic(TOPIC)
					.payload("published-after-reconnect".getBytes())
					.qos(MqttQos.AT_LEAST_ONCE)
					.send();

			assertThat(outputChannel.receive(10000))
					.extracting(Message::getPayload)
					.isEqualTo("published-after-reconnect");
		}
		finally {
			clientConnectedHandled.countDown();
			callbackExecutor.shutdownNow();
		}
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await(10, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private void startContext(Mqtt5ClientManager clientManager, Mqtt5MessageDrivenChannelAdapter adapter) {
		this.context = new AnnotationConfigApplicationContext();
		this.context.register(Config.class);
		this.context.registerBean("clientManager", Mqtt5ClientManager.class, () -> clientManager);
		this.context.registerBean("inboundChannelAdapter", Mqtt5MessageDrivenChannelAdapter.class, () -> adapter);
		this.context.refresh();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableIntegration
	static class Config {

	}

}
