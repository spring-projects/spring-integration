/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttClientBuilder;
import com.hivemq.client.mqtt.MqttClientConfig;
import com.hivemq.client.mqtt.MqttClientState;
import com.hivemq.client.mqtt.lifecycle.MqttClientAutoReconnect;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedListener;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedListener;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.log.LogAccessor;

/**
 * Abstract class for MQTT client managers which can be a base for any common v3/v5 client manager implementation.
 * Contains some basic utility and implementation-agnostic fields and methods.
 * <p>
 * If the client is reconnecting when {@code stop()} is called, the reconnect ends only with its next attempt.
 * A {@code start()} called while that attempt is ending may leave the client disconnected.
 * The same applies to a {@code start()} called before that attempt, if a subclass overrides it
 * without calling {@code super.start()}.
 *
 * @param <T> MQTT client type
 * @param <C> MQTT client config
 *
 * @author Jiandong Ma
 * @author Byeonghun Hwang
 *
 * @since 7.2
 */
public abstract class AbstractMqttClientManager<T extends MqttClient, C extends MqttClientConfig>
		implements ClientManager<T>, InitializingBean, SmartLifecycle, ApplicationEventPublisherAware,
		MqttClientConnectedListener {

	/**
	 * The default phase of this client manager auto-start in {@link SmartLifecycle}.
	 */
	private static final int DEFAULT_MANAGER_PHASE = 0;

	protected final LogAccessor logger = new LogAccessor(getClass());

	protected final Lock lock = new ReentrantLock();

	protected final Set<ConnectCallback> connectCallbacks = Collections.synchronizedSet(new HashSet<>());

	/**
	 * Whether {@code stop()} has been called, and the client has not been disconnected yet.
	 */
	// TODO until the fix in the HiveMQ client: https://github.com/spring-projects/spring-integration/issues/12045
	private volatile boolean stopPending;

	protected final C mqttClientConfig;

	private int phase = DEFAULT_MANAGER_PHASE;

	@SuppressWarnings("NullAway.Init")
	private T mqttClient;

	@SuppressWarnings("NullAway.Init")
	private ApplicationEventPublisher applicationEventPublisher;

	protected AbstractMqttClientManager(C mqttClientConfig) {
		if (mqttClientConfig.getAutomaticReconnect().isEmpty()) {
			this.logger.info("If this `ClientManager` is used from message-driven channel adapters, " +
					"it is recommended to enable 'automaticReconnect' when build the 'mqttClientConfig'. " +
					"Otherwise connection check and reconnect should be done manually.");
		}
		this.mqttClientConfig = mqttClientConfig;
	}

	@Override
	public void afterPropertiesSet() {
		this.mqttClient = buildClient();
	}

	/**
	 * Build the mqttClient using the supplied {@link MqttClientConfig}.
	 * @return the mqttClient
	 */
	protected abstract T buildClient();

	/**
	 * Create a base {@link MqttClientBuilder} populated with the supplied {@link MqttClientConfig}.
	 * @param inputConfig the MqttClientConfig
	 * @return the MqttClientBuilder
	 */
	protected MqttClientBuilder createBaseClientBuilder(MqttClientConfig inputConfig) {
		MqttClientBuilder builder = MqttClient.builder();

		if (inputConfig.getClientIdentifier().isPresent()) {
			builder = builder.identifier(inputConfig.getClientIdentifier().get());
		}

		builder = builder
				.serverAddress(inputConfig.getServerAddress())
				.serverHost(inputConfig.getServerHost())
				.serverPort(inputConfig.getServerPort())
				.sslConfig(inputConfig.getSslConfig().orElse(null))
				.webSocketConfig(inputConfig.getWebSocketConfig().orElse(null))
				.transportConfig(inputConfig.getTransportConfig())
				.executorConfig(inputConfig.getExecutorConfig())
				// automaticReconnect(if any) will be auto registered in disconnectedListener.
				// so have to skip appending this in the new built disconnectedListener list
				.automaticReconnect(inputConfig.getAutomaticReconnect().orElse(null));

		for (MqttClientConnectedListener connectedListener : inputConfig.getConnectedListeners()) {
			builder = builder.addConnectedListener(connectedListener);
		}

		for (MqttClientDisconnectedListener disconnectedListener : inputConfig.getDisconnectedListeners()) {
			if (disconnectedListener instanceof MqttClientAutoReconnect) {
				continue;
			}
			builder = builder.addDisconnectedListener(disconnectedListener);
		}

		// Added last, so it overrides any reconnect decision made by the listeners above.
		return builder.addDisconnectedListener(this::cancelReconnectIfStopPending);
	}

	/**
	 * The HiveMQ client cannot be disconnected while it is waiting for a reconnect,
	 * so the reconnect is cancelled when the next attempt fails.
	 * If that attempt succeeds, the client is disconnected in {@code onConnected()}, and this listener is called then.
	 * @param context the disconnected context.
	 */
	private void cancelReconnectIfStopPending(MqttClientDisconnectedContext context) {
		if (this.stopPending) {
			context.getReconnector().reconnect(false);
			this.stopPending = false;
		}
	}

	/**
	 * Stop the client on its next connected or disconnected event.
	 * Must be called without holding the {@link #lock}: a {@code start()} that waits for the broker holds it,
	 * and returns only when its reconnect is cancelled.
	 */
	void requestStop() {
		this.stopPending = true;
	}

	/**
	 * Clear the stop request if there is no event to wait for, because the client is disconnected.
	 */
	void clearStopRequestIfDisconnected() {
		if (this.mqttClient.getState() == MqttClientState.DISCONNECTED) {
			this.stopPending = false;
		}
	}

	/**
	 * Let a reconnect that {@code stop()} has not ended yet continue.
	 * Must be called without holding the {@link #lock}, so it does not clear the request of a later {@code stop()}.
	 */
	void cancelStopRequest() {
		this.stopPending = false;
	}

	boolean isStopPending() {
		return this.stopPending;
	}

	@Override
	public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
		this.applicationEventPublisher = applicationEventPublisher;
	}

	protected ApplicationEventPublisher getApplicationEventPublisher() {
		return this.applicationEventPublisher;
	}

	/**
	 * Set the phase of component autostart in {@link SmartLifecycle}.
	 * If the custom one is required, note that for the correct behavior it should be less than phase of
	 * {@code AbstractMqttMessageDrivenChannelAdapter} implementations.
	 * @see #getPhase
	 */
	public void setPhase(int phase) {
		this.phase = phase;
	}

	@Override
	public void addCallback(ConnectCallback connectCallback) {
		this.connectCallbacks.add(connectCallback);
	}

	@Override
	public boolean removeCallback(ConnectCallback connectCallback) {
		return this.connectCallbacks.remove(connectCallback);
	}

	@Override
	public T getClient() {
		return this.mqttClient;
	}

	/**
	 * The phase of component auto-start in {@link SmartLifecycle}.
	 * If the custom one is required, note that for the correct behavior it should be less than phase of
	 * {@code AbstractMqttMessageDrivenChannelAdapter} implementations.
	 * The default phase is {@link #DEFAULT_MANAGER_PHASE}.
	 * @return {@link SmartLifecycle} autostart phase
	 * @see #setPhase
	 */
	@Override
	public int getPhase() {
		return this.phase;
	}

	/**
	 * Return {@code true} if the client is connected or reconnecting, and {@code stop()} has not been called.
	 * A reconnecting client is reported as running, so the application context stops it on shutdown.
	 * @return whether this manager is running.
	 */
	@Override
	public boolean isRunning() {
		return !this.stopPending && this.mqttClient.getState().isConnectedOrReconnect();
	}

	@Override
	public boolean isConnected() {
		return this.mqttClient.getState().isConnected();
	}

}
