/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.inbound;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import io.reactivex.disposables.Disposable;
import org.jspecify.annotations.Nullable;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.integration.context.IntegrationContextUtils;
import org.springframework.integration.endpoint.MessageProducerSupport;
import org.springframework.integration.mqtt.client.core.ClientManager;
import org.springframework.integration.mqtt.client.event.MqttIntegrationEvent;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.SmartMessageConverter;
import org.springframework.util.Assert;

/**
 * Abstract class for MQTT Message-Driven Channel Adapters.
 *
 * @param <T> MQTT Client type
 *
 * @author Jiandong Ma
 * @author WooSeung Kim
 * @author Akshit Khandelwal
 * @author Artem Bilan
 *
 * @since 7.2
 */
public abstract class AbstractMqttMessageDrivenChannelAdapter<T extends MqttClient>
		extends MessageProducerSupport implements ApplicationEventPublisherAware, ClientManager.ConnectCallback {

	protected final ClientManager<T> mqttClientManager;

	@SuppressWarnings("NullAway.Init")
	private T mqttClient;

	protected final AtomicBoolean isSubscribing = new AtomicBoolean();

	protected final AtomicBoolean isSubscribed = new AtomicBoolean();

	protected final AtomicBoolean isUnsubscribing = new AtomicBoolean();

	private String @Nullable [] topics;

	private MqttQos qos = MqttQos.AT_LEAST_ONCE;

	private boolean manualAck;

	private @Nullable Executor executor;

	@SuppressWarnings("NullAway.Init")
	private ApplicationEventPublisher applicationEventPublisher;

	@SuppressWarnings("NullAway.Init")
	protected SmartMessageConverter messageConverter;

	private Class<?> payloadType = byte[].class;

	private volatile boolean cleanSession = true;

	private final Lock remainingPublishesLock = new ReentrantLock();

	private @Nullable Disposable remainingPublishesSubscription;

	private boolean destroyed;

	protected AbstractMqttMessageDrivenChannelAdapter(ClientManager<T> mqttClientManager) {
		this.mqttClientManager = mqttClientManager;
	}

	protected AbstractMqttMessageDrivenChannelAdapter(ClientManager<T> mqttClientManager, String... topics) {
		this.mqttClientManager = mqttClientManager;
		this.topics = topics;
	}

	@Override
	public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
		this.applicationEventPublisher = applicationEventPublisher;
	}

	protected ApplicationEventPublisher getApplicationEventPublisher() {
		return this.applicationEventPublisher;
	}

	@Override
	protected void onInit() {
		super.onInit();
		this.mqttClient = this.mqttClientManager.getClient();
		this.mqttClientManager.addCallback(this);
		if (this.messageConverter == null) {
			String messageConverterBeanName = IntegrationContextUtils.ARGUMENT_RESOLVER_MESSAGE_CONVERTER_BEAN_NAME;
			setMessageConverter(getBeanFactory().getBean(messageConverterBeanName, SmartMessageConverter.class));
		}
	}

	@Override
	public void destroy() {
		this.remainingPublishesLock.lock();
		try {
			this.destroyed = true;
			Disposable remainingPublishes = this.remainingPublishesSubscription;
			if (remainingPublishes != null) {
				remainingPublishes.dispose();
				this.remainingPublishesSubscription = null;
			}
		}
		finally {
			this.remainingPublishesLock.unlock();
		}
		super.destroy();
		this.mqttClientManager.removeCallback(this);
	}

	protected T getClient() {
		return this.mqttClient;
	}

	/**
	 * Set the messageConverter to convert the payload to the expected payloadType.
	 * @param messageConverter the messageConverter
	 */
	public void setMessageConverter(SmartMessageConverter messageConverter) {
		Assert.notNull(messageConverter, "'messageConverter' must not be null.");
		this.messageConverter = messageConverter;
	}

	protected SmartMessageConverter getMessageConverter() {
		return this.messageConverter;
	}

	protected String @Nullable [] getTopics() {
		return this.topics;
	}

	/**
	 * Set the QoS for the topic
	 * @param qos The qos value
	 */
	public void setQos(MqttQos qos) {
		Assert.notNull(qos, "'qos' must not be null.");
		this.qos = qos;
	}

	protected MqttQos getQos() {
		return this.qos;
	}

	/**
	 * Set whether the Publish messages are acknowledged manually.
	 * @param manualAck true for manual ack.
	 */
	public void setManualAck(boolean manualAck) {
		this.manualAck = manualAck;
	}

	protected boolean isManualAck() {
		return this.manualAck;
	}

	/**
	 * Set the executor where the message callback is executed on.
	 * @param executor the executor.
	 */
	public void setExecutor(Executor executor) {
		Assert.notNull(executor, "'executor' must not be null.");
		this.executor = executor;
	}

	protected @Nullable Executor getExecutor() {
		return this.executor;
	}

	/**
	 * Set the type of the target message payload to produce after conversion from MQTT message.
	 * Defaults to {@code byte[].class}. Can be set to {@code Mqtt5Publish} for v5 or {@code Mqtt3Publish}
	 * to produce the whole MQTT message as a payload.
	 * @param payloadType the expected payload type to convert MQTT message to.
	 */
	public void setPayloadType(Class<?> payloadType) {
		Assert.notNull(payloadType, "'payloadType' must not be null.");
		this.payloadType = payloadType;
	}

	protected Class<?> getPayloadType() {
		return this.payloadType;
	}

	/**
	 * Set whether the MQTT session is discarded when the client disconnects.
	 * When {@code false}, the subscriptions are not removed when this adapter is stopped,
	 * so the broker keeps queuing QoS 1 and 2 messages while the application is offline.
	 * @param cleanSession the {@code cleanSession} (v3) or {@code cleanStart} (v5) flag of the connection.
	 * @since 7.2.1
	 */
	protected void setCleanSession(boolean cleanSession) {
		this.cleanSession = cleanSession;
	}

	/**
	 * Return whether the MQTT session is discarded when the client disconnects.
	 * @return the {@code cleanSession} (v3) or {@code cleanStart} (v5) flag of the connection.
	 * @since 7.2.1
	 */
	protected boolean isCleanSession() {
		return this.cleanSession;
	}

	/**
	 * Keep the subscription to the client publishes matched by no subscription flow.
	 * Such a subscription is cancelled by the client when its session ends, so it is re-established
	 * by the provided subscriber until this adapter is destroyed.
	 * @param remainingPublishesSubscriber the subscriber to the remaining publishes of the client.
	 * @since 7.2.1
	 */
	protected void subscribeToRemainingPublishes(Supplier<Disposable> remainingPublishesSubscriber) {
		this.remainingPublishesLock.lock();
		try {
			if (!this.destroyed) {
				this.remainingPublishesSubscription = remainingPublishesSubscriber.get();
			}
		}
		finally {
			this.remainingPublishesLock.unlock();
		}
	}

	/**
	 * Process a publish which has arrived before a subscription flow of this adapter has been registered.
	 * The persistent session on the broker flushes queued messages right after the {@code CONNACK},
	 * so they are not matched by any subscription flow of the new client yet.
	 * This publish is always acknowledged if it does not match the subscriptions of this adapter.
	 * Otherwise, it is acknowledged after processing, unless {@link #isManualAck()}.
	 * @param mqttPublish the received MQTT publish.
	 * @param matches whether the topic of this publish matches the subscriptions of this adapter.
	 * @param processor the processor for the publish.
	 * @param acknowledgment the acknowledgment for the received MQTT publish.
	 * @since 7.2.1
	 */
	protected void processRemainingPublish(Object mqttPublish, boolean matches, Runnable processor,
			SimpleAcknowledgment acknowledgment) {

		try {
			if (!matches) {
				acknowledgment.acknowledge();
				return;
			}
			Runnable task = () -> {
				try {
					processor.run();
				}
				finally {
					if (!this.manualAck) {
						acknowledgment.acknowledge();
					}
				}
			};
			Executor executorToUse = this.executor;
			if (executorToUse != null) {
				try {
					executorToUse.execute(task);
				}
				catch (RejectedExecutionException ex) {
					logger.error(ex, () -> "The executor rejected " + mqttPublish);
					// Not acknowledged publish would hold the client receive window forever.
					acknowledgment.acknowledge();
				}
			}
			else {
				task.run();
			}
		}
		catch (RuntimeException ex) {
			// An exception must not be thrown into the MQTT client flow since it cancels the subscription.
			logger.error(ex, () -> "Failed to process " + mqttPublish);
		}
	}

	/**
	 * Return whether the mqttClient isConnected.
	 * @return whether the mqttClient isConnected.
	 */
	public boolean isConnected() {
		return this.mqttClient.getState().isConnected();
	}

	/**
	 * Send a message built from a received MQTT publish.
	 * An exception must not be thrown into the MQTT client callback since it terminates the subscription.
	 * If the message cannot be built, the failure is logged, the publish is acknowledged
	 * in manual acknowledgment mode, and a conversion failure event is emitted.
	 * A downstream failure is sent to the error channel, if any; otherwise, or if the error flow fails, it is logged.
	 * @param mqttPublish the received MQTT publish.
	 * @param messageSupplier the supplier for the message to send.
	 * @param acknowledgment the acknowledgment for the received MQTT publish.
	 * @param conversionFailedEventFactory the factory for the event to emit when the message cannot be built.
	 */
	protected void sendReceivedMessage(Object mqttPublish, Supplier<Message<?>> messageSupplier,
			SimpleAcknowledgment acknowledgment,
			Function<RuntimeException, MqttIntegrationEvent> conversionFailedEventFactory) {

		try {
			Message<?> message;
			try {
				message = messageSupplier.get();
			}
			catch (RuntimeException ex) {
				logger.error(ex, () -> "Failed to convert " + mqttPublish);
				if (this.manualAck) {
					acknowledgment.acknowledge();
				}
				this.applicationEventPublisher.publishEvent(conversionFailedEventFactory.apply(ex));
				return;
			}
			sendMessage(message);
		}
		catch (RuntimeException ex) {
			logger.error(ex, () -> "Failed to process " + mqttPublish);
		}
	}

	@Override
	public String getComponentType() {
		return "mqtt:inbound-channel-adapter";
	}

}
