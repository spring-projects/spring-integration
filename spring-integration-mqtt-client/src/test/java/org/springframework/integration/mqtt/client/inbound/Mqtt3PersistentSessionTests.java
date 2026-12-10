/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.inbound;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;
import com.hivemq.client.mqtt.mqtt3.message.connect.Mqtt3Connect;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.mqtt.client.MqttContainerTest;
import org.springframework.integration.mqtt.client.core.Mqtt3ClientManager;
import org.springframework.integration.mqtt.client.event.MqttSubscribedEvent;
import org.springframework.messaging.Message;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author Artem Bilan
 *
 * @since 7.2.1
 */
class Mqtt3PersistentSessionTests implements MqttContainerTest {

	static final String CLIENT_ID = "mqtt-v3-persistent-session-client";

	static final String TOPIC = "mqtt-v3-persistent-session-topic";

	static final BlockingQueue<MqttSubscribedEvent> SUBSCRIBED_EVENTS = new LinkedBlockingQueue<>();

	static Mqtt3BlockingClient mqtt3TestClient;

	@BeforeAll
	static void setUp() {
		cleanUpSession();
		mqtt3TestClient = Mqtt3Client.builder()
				.identifier("mqtt-v3-persistent-session-test-client")
				.serverHost(MQTT_CONTAINER.getHost())
				.serverPort(MQTT_CONTAINER.getFirstMappedPort())
				.buildBlocking();
		mqtt3TestClient.connect();
	}

	@AfterAll
	static void tearDown() {
		mqtt3TestClient.disconnect();
		cleanUpSession();
	}

	private static void cleanUpSession() {
		Mqtt3BlockingClient client = Mqtt3Client.builder()
				.identifier(CLIENT_ID)
				.serverHost(MQTT_CONTAINER.getHost())
				.serverPort(MQTT_CONTAINER.getFirstMappedPort())
				.buildBlocking();
		client.connect(Mqtt3Connect.builder().cleanSession(true).build());
		client.disconnect();
	}

	@Test
	void offlineMessagesAreDeliveredAfterRestart() throws InterruptedException {
		var context = new AnnotationConfigApplicationContext(Config.class);
		assertThat(SUBSCRIBED_EVENTS.poll(10, TimeUnit.SECONDS)).isNotNull();
		context.close();

		for (int i = 0; i < 3; i++) {
			mqtt3TestClient.publishWith()
					.topic(TOPIC)
					.payload(("offline-payload-" + i).getBytes())
					.qos(MqttQos.AT_LEAST_ONCE)
					.send();
		}

		try (var restartedContext = new AnnotationConfigApplicationContext(Config.class)) {
			QueueChannel outputChannel = restartedContext.getBean("outputChannel", QueueChannel.class);
			for (int i = 0; i < 3; i++) {
				Message<?> message = outputChannel.receive(10000);
				assertThat(message).isNotNull();
				assertThat(message.getPayload()).isEqualTo(("offline-payload-" + i).getBytes());
			}
			assertThat(SUBSCRIBED_EVENTS.poll(10, TimeUnit.SECONDS)).isNotNull();
		}
	}

	@Configuration(proxyBeanMethods = false)
	@EnableIntegration
	static class Config {

		@Bean
		Mqtt3ClientManager mqtt3ClientManager() {
			var mqtt3ClientManager = new Mqtt3ClientManager(Mqtt3Client.builder()
					.identifier(CLIENT_ID)
					.serverHost(MQTT_CONTAINER.getHost())
					.serverPort(MQTT_CONTAINER.getFirstMappedPort())
					.automaticReconnectWithDefaultConfig()
					.build()
					.getConfig());
			mqtt3ClientManager.setMqttConnect(Mqtt3Connect.builder().cleanSession(false).build());
			return mqtt3ClientManager;
		}

		@Bean
		QueueChannel outputChannel() {
			return new QueueChannel();
		}

		@Bean
		Mqtt3MessageDrivenChannelAdapter mqtt3InboundChannelAdapter(Mqtt3ClientManager mqtt3ClientManager,
				QueueChannel outputChannel) {

			var adapter = new Mqtt3MessageDrivenChannelAdapter(mqtt3ClientManager, TOPIC);
			adapter.setOutputChannel(outputChannel);
			adapter.setQos(MqttQos.AT_LEAST_ONCE);
			return adapter;
		}

		@EventListener
		void mqttEvents(MqttSubscribedEvent event) {
			SUBSCRIBED_EVENTS.add(event);
		}

	}

}
