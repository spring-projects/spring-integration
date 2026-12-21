/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.inbound;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.exceptions.MqttSessionExpiredException;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;
import com.hivemq.client.mqtt.mqtt3.lifecycle.Mqtt3ClientConnectedContext;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import com.hivemq.client.mqtt.mqtt3.message.subscribe.Mqtt3Subscribe;
import com.hivemq.client.mqtt.mqtt3.message.subscribe.Mqtt3Subscription;
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAck;
import com.hivemq.client.mqtt.mqtt3.message.unsubscribe.Mqtt3Unsubscribe;

import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.integration.mqtt.client.core.ClientManager;
import org.springframework.integration.mqtt.client.core.Mqtt3ClientManager;
import org.springframework.integration.mqtt.client.event.Mqtt3MessageConversionFailedEvent;
import org.springframework.integration.mqtt.client.event.MqttProtocolErrorEvent;
import org.springframework.integration.mqtt.client.event.MqttSubscribedEvent;
import org.springframework.integration.mqtt.client.support.MqttHeaders;
import org.springframework.integration.support.MutableMessageBuilder;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.util.Assert;

/**
 * The {@link AbstractMqttMessageDrivenChannelAdapter} implementation for MQTT v3.
 *
 * @author Jiandong Ma
 * @author WooSeung Kim
 * @author Akshit Khandelwal
 * @author Artem Bilan
 * @author Michael Zöller
 *
 * @since 7.2
 */
public class Mqtt3MessageDrivenChannelAdapter extends AbstractMqttMessageDrivenChannelAdapter<Mqtt3Client> {

	@SuppressWarnings("NullAway.Init")
	private List<Mqtt3Subscription> subscriptions;

	public Mqtt3MessageDrivenChannelAdapter(ClientManager<Mqtt3Client> mqttClientManager, String... topics) {
		super(mqttClientManager, topics);
	}

	public Mqtt3MessageDrivenChannelAdapter(ClientManager<Mqtt3Client> mqttClientManager,
			Mqtt3Subscription... subscriptions) {

		super(mqttClientManager);
		this.subscriptions = Arrays.stream(subscriptions).toList();
	}

	@Override
	protected void onInit() {
		super.onInit();
		if (this.subscriptions == null) {
			String[] topics = getTopics();
			Assert.notEmpty(topics, "topics must not be empty when subscriptions are not provided");
			this.subscriptions = Arrays.stream(topics)
					.map(topic -> Mqtt3Subscription.builder()
							.topicFilter(topic)
							.qos(getQos())
							.build())
					.toList();
		}
		Assert.notEmpty(this.subscriptions, "subscriptions must not be empty");
		if (this.mqttClientManager instanceof Mqtt3ClientManager mqtt3ClientManager) {
			setCleanSession(mqtt3ClientManager.getMqttConnect().isCleanSession());
		}
		// The persistent session on the broker flushes queued messages right after the CONNACK,
		// before the subscription flow of this adapter is registered on the new client.
		subscribeToRemainingPublishes(getClient().toRx().publishes(MqttGlobalPublishFilter.REMAINING, true),
				this::onRemainingPublish);
	}

	private void onRemainingPublish(Mqtt3Publish mqtt3Publish) {
		boolean matches = this.subscriptions.stream()
				.anyMatch((subscription) -> subscription.getTopicFilter().matches(mqtt3Publish.getTopic()));
		processRemainingPublish(mqtt3Publish, matches, () -> processMessage(mqtt3Publish), mqtt3Publish::acknowledge);
	}

	@Override
	protected void doStart() {
		super.doStart();
		if (isConnected() && !this.isSubscribed.get() && this.isSubscribing.compareAndSet(false, true)) {
			subscribe();
		}
	}

	@Override
	protected void doStop() {
		super.doStop();
		// Keep the subscriptions in the persistent session for messages published while the application is offline.
		if (isCleanSession() && isConnected() && this.isSubscribed.get()
				&& this.isUnsubscribing.compareAndSet(false, true)) {

			unsubscribe();
		}
	}

	@Override
	public void onClientConnected(MqttClientConnectedContext mqttClientConnectedContext) {
		if (mqttClientConnectedContext instanceof Mqtt3ClientConnectedContext mqtt3ClientConnectedContext) {
			setCleanSession(mqtt3ClientConnectedContext.getConnect().isCleanSession());
		}
		// this adapter may not active yet when triggered from ClientManager, so subscriptions are needed in doStart.
		// Retain this code to handle scenarios where initial connection fails but later reconnection succeeds.
		if (isActive() && !this.isSubscribed.get() && this.isSubscribing.compareAndSet(false, true)) {
			subscribe();
		}
	}

	private void subscribe() {
		Mqtt3Subscribe mqtt3Subscribe = Mqtt3Subscribe.builder()
				.addSubscriptions(this.subscriptions)
				.build();
		// since subscribe method is called from the onConnected callback,
		// to avoid Netty thread freeze, do not use blocking subscribe.
		CompletableFuture<Mqtt3SubAck> subscribeFuture;
		Executor executor = getExecutor();
		if (executor != null) {
			subscribeFuture = getClient().toAsync()
					.subscribe(mqtt3Subscribe, this::processMessage, executor, isManualAck());
		}
		else {
			subscribeFuture = getClient().toAsync()
					.subscribe(mqtt3Subscribe, this::processMessage, isManualAck());
		}
		subscribeFuture.whenComplete((subAck, throwable) -> {
			this.isSubscribing.set(false);
			if (throwable == null) {
				this.isSubscribed.set(true);
				String msg = "MQTT client subscribe to: " + this.subscriptions;
				getApplicationEventPublisher().publishEvent(new MqttSubscribedEvent(this, msg));
				// The adapter may have been stopped before the subscription was acknowledged.
				if (!isActive() && isCleanSession() && this.isUnsubscribing.compareAndSet(false, true)) {
					unsubscribe();
				}
			}
			else {
				this.isSubscribed.set(false);
				logger.error(throwable, () -> "MQTT client failed to subscribe: " + this.subscriptions);
				getApplicationEventPublisher().publishEvent(new MqttProtocolErrorEvent(this, throwable));
			}
		});
	}

	private void processMessage(Mqtt3Publish mqtt3Publish) {
		sendReceivedMessage(mqtt3Publish, () -> toMessage(mqtt3Publish), mqtt3Publish::acknowledge,
				(ex) -> new Mqtt3MessageConversionFailedEvent(this, mqtt3Publish, ex));
	}

	private Message<?> toMessage(Mqtt3Publish mqtt3Publish) {
		Map<String, Object> headers = new HashMap<>();
		headers.put(MqttHeaders.RECEIVED_QOS, mqtt3Publish.getQos());
		headers.put(MqttHeaders.RECEIVED_RETAINED, mqtt3Publish.isRetain());
		headers.put(MqttHeaders.RECEIVED_TOPIC, mqtt3Publish.getTopic().toString());

		if (isManualAck()) {
			headers.put(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, new AcknowledgmentImpl(mqtt3Publish));
		}

		Object payload = Mqtt3Publish.class.isAssignableFrom(getPayloadType())
				? mqtt3Publish
				: mqtt3Publish.getPayloadAsBytes();

		Message<?> message;
		if (Mqtt3Publish.class.isAssignableFrom(getPayloadType()) || byte[].class.isAssignableFrom(getPayloadType())) {
			message = getMessageBuilderFactory()
					.withPayload(payload)
					.copyHeaders(headers)
					.build();
		}
		else {
			Message<?> messageToConvert = MutableMessageBuilder.withPayload(payload, false)
					.copyHeaders(headers)
					.build();
			Object convertedPayload = getMessageConverter().fromMessage(messageToConvert, getPayloadType());
			if (convertedPayload == null) {
				throw new MessageConversionException(messageToConvert, "Failed to convert from MQTT Message");
			}
			message = getMessageBuilderFactory()
					.withPayload(convertedPayload)
					.copyHeaders(messageToConvert.getHeaders())
					.build();
		}

		return message;
	}

	private void unsubscribe() {
		Mqtt3Unsubscribe mqtt3Unsubscribe = Mqtt3Unsubscribe.builder()
				.addTopicFilters(this.subscriptions.stream().map(Mqtt3Subscription::getTopicFilter))
				.build();
		getClient().toAsync()
				.unsubscribe(mqtt3Unsubscribe)
				.whenComplete((Void, throwable) -> {
					if (throwable == null) {
						this.isSubscribed.set(false);
						this.isUnsubscribing.set(false);
						// The adapter may have been started again before the unsubscription was acknowledged.
						if (isActive() && this.isSubscribing.compareAndSet(false, true)) {
							subscribe();
						}
					}
					else if (throwable instanceof MqttSessionExpiredException) {
						// The session has ended before the unsubscription was acknowledged,
						// e.g. the client manager disconnected right after this adapter was stopped:
						// the subscriptions ended with the session.
						this.isSubscribed.set(false);
						this.isUnsubscribing.set(false);
						logger.debug(throwable,
								() -> "The session ended before unsubscribing from " + this.subscriptions);
					}
					else {
						this.isSubscribed.set(true);
						this.isUnsubscribing.set(false);
						logger.error(throwable, () -> "Error unsubscribing from " + this.subscriptions);
					}
				});
	}

	/**
	 * Used to complete message arrival when {@link #isManualAck()} is true.
	 */
	private record AcknowledgmentImpl(Mqtt3Publish mqtt3Publish) implements SimpleAcknowledgment {

		@Override
		public void acknowledge() {
			this.mqtt3Publish.acknowledge();
		}

	}

}
