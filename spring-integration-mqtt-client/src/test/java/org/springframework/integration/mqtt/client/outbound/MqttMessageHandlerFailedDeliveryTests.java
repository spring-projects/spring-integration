/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.outbound;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.hivemq.client.mqtt.exceptions.MqttClientStateException;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.integration.mqtt.client.core.Mqtt3ClientManager;
import org.springframework.integration.mqtt.client.core.Mqtt5ClientManager;
import org.springframework.integration.mqtt.client.event.MqttMessageNotDeliveredEvent;
import org.springframework.integration.mqtt.client.event.MqttMessageSentEvent;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.SimpleMessageConverter;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The client is never connected in these tests, so every publish fails and no broker is required.
 *
 * @author Kanaiya Thacker
 *
 * @since 7.2.2
 */
class MqttMessageHandlerFailedDeliveryTests {

	private final TestUtils.TestApplicationContext context = TestUtils.createTestApplicationContext();

	private final BlockingQueue<MqttMessageSentEvent> sentEvents = new LinkedBlockingQueue<>();

	private final BlockingQueue<MqttMessageNotDeliveredEvent> notDeliveredEvents = new LinkedBlockingQueue<>();

	@BeforeEach
	void setUp() {
		this.context.refresh();
	}

	@AfterEach
	void tearDown() {
		this.context.close();
	}

	@Test
	void mqtt3NotDeliveredEventCarriesFailedPublish() throws InterruptedException {
		Mqtt3ClientManager clientManager = new Mqtt3ClientManager(Mqtt3Client.builder().build().getConfig());
		clientManager.afterPropertiesSet();

		verifyFailedPublishInEvent(new Mqtt3MessageHandler(clientManager), Mqtt3Publish.class);
	}

	@Test
	void mqtt5NotDeliveredEventCarriesFailedPublish() throws InterruptedException {
		Mqtt5ClientManager clientManager = new Mqtt5ClientManager(Mqtt5Client.builder().build().getConfig());
		clientManager.afterPropertiesSet();

		verifyFailedPublishInEvent(new Mqtt5MessageHandler(clientManager), Mqtt5Publish.class);
	}

	private void verifyFailedPublishInEvent(AbstractMqttMessageHandler<?> handler, Class<?> publishType)
			throws InterruptedException {

		handler.setAsync(true);
		handler.setDefaultTopic("not-delivered-topic");
		handler.setBeanFactory(this.context);
		handler.setMessageConverter(new SimpleMessageConverter());
		handler.setApplicationEventPublisher((event) -> {
			if (event instanceof MqttMessageSentEvent sentEvent) {
				this.sentEvents.add(sentEvent);
			}
			else if (event instanceof MqttMessageNotDeliveredEvent notDeliveredEvent) {
				this.notDeliveredEvents.add(notDeliveredEvent);
			}
		});
		handler.afterPropertiesSet();

		Message<?> message = new GenericMessage<>("test payload");
		handler.handleMessage(message);

		MqttMessageSentEvent sentEvent = this.sentEvents.poll(10, TimeUnit.SECONDS);
		assertThat(sentEvent).isNotNull();
		assertThat(sentEvent.getMessage()).isSameAs(message);

		MqttMessageNotDeliveredEvent notDeliveredEvent = this.notDeliveredEvents.poll(10, TimeUnit.SECONDS);
		assertThat(notDeliveredEvent).isNotNull();
		assertThat(notDeliveredEvent.getException()).isInstanceOf(MqttClientStateException.class);
		assertThat(notDeliveredEvent.getMqttPublishResult())
				.isInstanceOf(publishType)
				.isSameAs(sentEvent.getMqttPublishResult());
	}

}
