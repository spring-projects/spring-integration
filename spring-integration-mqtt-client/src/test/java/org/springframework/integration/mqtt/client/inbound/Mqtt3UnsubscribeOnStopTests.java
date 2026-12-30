/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.inbound;

import java.io.IOException;

import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.mqtt.client.MqttContainerTest;
import org.springframework.integration.mqtt.client.ToxiproxyContainerTest;
import org.springframework.integration.mqtt.client.core.Mqtt3ClientManager;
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
class Mqtt3UnsubscribeOnStopTests implements MqttContainerTest, ToxiproxyContainerTest {

	static final String TOPIC = "topic-for-mqtt-v3-unsubscribe-on-stop";

	static final int PROXY_PORT = PROXY_PORT_FOR_MQTT + 3;

	private Proxy toxiproxy;

	private Mqtt3BlockingClient mqtt3TestClient;

	private AnnotationConfigApplicationContext context;

	@BeforeEach
	void setUp() throws IOException {
		var proxyClient = new ToxiproxyClient(PROXY_CONTAINER.getHost(), PROXY_CONTAINER.getControlPort());
		this.toxiproxy = proxyClient.createProxy(getClass().getSimpleName(), "0.0.0.0:" + PROXY_PORT,
				"mqtt-broker:" + MQTT_PORT);
		this.mqtt3TestClient = Mqtt3Client.builder()
				.identifier("mqtt3-unsubscribe-on-stop-test-client")
				.serverHost(MQTT_CONTAINER.getHost())
				.serverPort(MQTT_CONTAINER.getFirstMappedPort())
				.buildBlocking();
		this.mqtt3TestClient.connect();
	}

	@AfterEach
	void tearDown() throws IOException {
		try {
			if (this.context != null) {
				this.context.close();
			}
			if (this.mqtt3TestClient.getState().isConnected()) {
				this.mqtt3TestClient.disconnect();
			}
		}
		finally {
			this.toxiproxy.delete();
		}
	}

	@Test
	void restartAfterStopBeforeUnsubAckSubscribesAgain() throws IOException {
		var clientManager = new Mqtt3ClientManager(Mqtt3Client.builder()
				.serverHost(PROXY_CONTAINER.getHost())
				.serverPort(PROXY_CONTAINER.getMappedPort(PROXY_PORT))
				.build()
				.getConfig());
		var adapter = new Mqtt3MessageDrivenChannelAdapter(clientManager, TOPIC);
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
		this.mqtt3TestClient.publishWith()
				.topic(TOPIC)
				.payload("published-after-restart".getBytes())
				.qos(MqttQos.AT_LEAST_ONCE)
				.send();

		assertThat(outputChannel.receive(10000))
				.extracting(Message::getPayload)
				.isEqualTo("published-after-restart");
	}

	private void startContext(Mqtt3ClientManager clientManager, Mqtt3MessageDrivenChannelAdapter adapter) {
		this.context = new AnnotationConfigApplicationContext();
		this.context.register(Config.class);
		this.context.registerBean("clientManager", Mqtt3ClientManager.class, () -> clientManager);
		this.context.registerBean("inboundChannelAdapter", Mqtt3MessageDrivenChannelAdapter.class, () -> adapter);
		this.context.refresh();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableIntegration
	static class Config {

	}

}
