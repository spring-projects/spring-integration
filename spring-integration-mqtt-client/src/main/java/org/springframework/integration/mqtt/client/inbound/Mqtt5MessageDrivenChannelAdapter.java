/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.inbound;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.exceptions.MqttSessionExpiredException;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import com.hivemq.client.mqtt.mqtt5.lifecycle.Mqtt5ClientConnectedContext;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish;
import com.hivemq.client.mqtt.mqtt5.message.subscribe.Mqtt5RetainHandling;
import com.hivemq.client.mqtt.mqtt5.message.subscribe.Mqtt5Subscribe;
import com.hivemq.client.mqtt.mqtt5.message.subscribe.Mqtt5Subscription;
import com.hivemq.client.mqtt.mqtt5.message.subscribe.suback.Mqtt5SubAck;
import com.hivemq.client.mqtt.mqtt5.message.unsubscribe.Mqtt5Unsubscribe;

import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.integration.mapping.HeaderMapper;
import org.springframework.integration.mqtt.client.core.ClientManager;
import org.springframework.integration.mqtt.client.core.Mqtt5ClientManager;
import org.springframework.integration.mqtt.client.event.Mqtt5MessageConversionFailedEvent;
import org.springframework.integration.mqtt.client.event.MqttProtocolErrorEvent;
import org.springframework.integration.mqtt.client.event.MqttSubscribedEvent;
import org.springframework.integration.mqtt.client.support.MqttHeaderMapper;
import org.springframework.integration.mqtt.client.support.MqttHeaders;
import org.springframework.integration.support.MutableMessageBuilder;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.util.Assert;

/**
 * The {@link AbstractMqttMessageDrivenChannelAdapter} implementation for MQTT v5.
 *
 * @author Jiandong Ma
 * @author WooSeung Kim
 * @author Akshit Khandelwal
 * @author Artem Bilan
 * @author Michael Zöller
 *
 * @since 7.2
 */
public class Mqtt5MessageDrivenChannelAdapter extends AbstractMqttMessageDrivenChannelAdapter<Mqtt5Client> {

	private HeaderMapper<Mqtt5Publish> headerMapper = new MqttHeaderMapper();

	private boolean noLocal = Mqtt5Subscription.DEFAULT_NO_LOCAL;

	private Mqtt5RetainHandling retainHandling = Mqtt5Subscription.DEFAULT_RETAIN_HANDLING;

	private boolean retainAsPublished = Mqtt5Subscription.DEFAULT_RETAIN_AS_PUBLISHED;

	@SuppressWarnings("NullAway.Init")
	private List<Mqtt5Subscription> subscriptions;

	public Mqtt5MessageDrivenChannelAdapter(ClientManager<Mqtt5Client> mqttClientManager, String... topics) {
		super(mqttClientManager, topics);
	}

	public Mqtt5MessageDrivenChannelAdapter(ClientManager<Mqtt5Client> mqttClientManager,
			Mqtt5Subscription... subscriptions) {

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
					.map(topic -> Mqtt5Subscription.builder()
							.topicFilter(topic)
							.qos(getQos())
							.noLocal(this.noLocal)
							.retainHandling(this.retainHandling)
							.retainAsPublished(this.retainAsPublished)
							.build())
					.toList();
		}
		Assert.notEmpty(this.subscriptions, "subscriptions must not be empty");
		if (this.mqttClientManager instanceof Mqtt5ClientManager mqtt5ClientManager) {
			setCleanSession(mqtt5ClientManager.getMqttConnect().isCleanStart());
		}
		// The persistent session on the broker flushes queued messages right after the CONNACK,
		// before the subscription flow of this adapter is registered on the new client.
		subscribeToRemainingPublishes(getClient().toRx().publishes(MqttGlobalPublishFilter.REMAINING, true),
				this::onRemainingPublish);
	}

	private void onRemainingPublish(Mqtt5Publish mqtt5Publish) {
		boolean matches = this.subscriptions.stream()
				.anyMatch((subscription) -> subscription.getTopicFilter().matches(mqtt5Publish.getTopic()));
		processRemainingPublish(mqtt5Publish, matches, () -> processMessage(mqtt5Publish), mqtt5Publish::acknowledge);
	}

	/**
	 * Set the HeaderMapper to map the {@code Mqtt5Publish} optional data
	 * @param headerMapper the headMapper
	 */
	public void setHeaderMapper(HeaderMapper<Mqtt5Publish> headerMapper) {
		Assert.notNull(headerMapper, "'headerMapper' must not be null.");
		this.headerMapper = headerMapper;
	}

	/**
	 * Set whether the client must not receive messages published by itself.
	 * @param noLocal whether the subscription is not local.
	 */
	public void setNoLocal(boolean noLocal) {
		this.noLocal = noLocal;
	}

	/**
	 * Set the handling of retained message for this Subscription.
	 * @param retainHandling the retain handling.
	 */
	public void setRetainHandling(Mqtt5RetainHandling retainHandling) {
		Assert.notNull(retainHandling, "'retainHandling' must not be null.");
		this.retainHandling = retainHandling;
	}

	/**
	 * Set whether the retain flag for incoming Publish messages must be set to its original value.
	 * @param retainAsPublished the retainAsPublished.
	 */
	public void setRetainAsPublished(boolean retainAsPublished) {
		this.retainAsPublished = retainAsPublished;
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
	public void onClientConnected(MqttClientConnectedContext context) {
		if (context instanceof Mqtt5ClientConnectedContext mqtt5ClientConnectedContext) {
			setCleanSession(mqtt5ClientConnectedContext.getConnect().isCleanStart());
		}
		// this adapter may not active yet when triggered from ClientManager, so subscriptions are needed in doStart.
		// Retain this code to handle scenarios where initial connection fails but later reconnection succeeds.
		if (isActive() && !this.isSubscribed.get() && this.isSubscribing.compareAndSet(false, true)) {
			subscribe();
		}
	}

	private void subscribe() {
		Mqtt5Subscribe mqtt5Subscribe = Mqtt5Subscribe.builder()
				.addSubscriptions(this.subscriptions)
				.build();
		// since subscribe method is called from the onConnected callback,
		// to avoid Netty thread freeze, do not use blocking subscribe.
		CompletableFuture<Mqtt5SubAck> subscribeFuture;
		Executor executor = getExecutor();
		if (executor != null) {
			subscribeFuture = getClient().toAsync()
					.subscribe(mqtt5Subscribe, this::processMessage, executor, isManualAck());
		}
		else {
			subscribeFuture = getClient().toAsync()
					.subscribe(mqtt5Subscribe, this::processMessage, isManualAck());
		}
		subscribeFuture.whenComplete(((mqtt5SubAck, throwable) -> {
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
		}));
	}

	private void processMessage(Mqtt5Publish mqtt5Publish) {
		sendReceivedMessage(mqtt5Publish, () -> toMessage(mqtt5Publish), mqtt5Publish::acknowledge,
				(ex) -> new Mqtt5MessageConversionFailedEvent(this, mqtt5Publish, ex));
	}

	private Message<?> toMessage(Mqtt5Publish mqtt5Publish) {
		Map<String, Object> headers = this.headerMapper.toHeaders(mqtt5Publish);

		headers.put(MqttHeaders.RECEIVED_QOS, mqtt5Publish.getQos());
		headers.put(MqttHeaders.RECEIVED_RETAINED, mqtt5Publish.isRetain());
		headers.put(MqttHeaders.RECEIVED_TOPIC, mqtt5Publish.getTopic().toString());

		if (isManualAck()) {
			headers.put(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, new AcknowledgmentImpl(mqtt5Publish));
		}

		Object payload = Mqtt5Publish.class.isAssignableFrom(getPayloadType())
				? mqtt5Publish
				: mqtt5Publish.getPayloadAsBytes();

		Message<?> message;
		if (Mqtt5Publish.class.isAssignableFrom(getPayloadType()) || byte[].class.isAssignableFrom(getPayloadType())) {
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
		Mqtt5Unsubscribe mqtt5Unsubscribe = Mqtt5Unsubscribe.builder()
				.addTopicFilters(this.subscriptions.stream().map(Mqtt5Subscription::getTopicFilter))
				.build();
		getClient().toAsync()
				.unsubscribe(mqtt5Unsubscribe)
				.whenComplete((mqtt5UnsubAck, throwable) -> {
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
						// With a session that survives the disconnect, this fails only when the client has connected
						// again, concurrently with onClientConnected(): the adapter may have been started again.
						// While the client is disconnected, onClientConnected() subscribes on the next connect.
						if (isActive() && isConnected() && this.isSubscribing.compareAndSet(false, true)) {
							subscribe();
						}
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
	private record AcknowledgmentImpl(Mqtt5Publish mqtt5Publish) implements SimpleAcknowledgment {

		@Override
		public void acknowledge() {
			this.mqtt5Publish.acknowledge();
		}

	}

}
