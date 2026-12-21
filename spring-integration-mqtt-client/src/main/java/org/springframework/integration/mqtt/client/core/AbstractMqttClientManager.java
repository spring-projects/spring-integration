/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.integration.mqtt.client.event.MqttConnectionFailedEvent;

/**
 * Abstract class for MQTT client managers which can be a base for any common v3/v5 client manager implementation.
 * Contains some basic utility and implementation-agnostic fields and methods.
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
	 * Whether {@code stop()} has been called and {@code start()} has not been called since.
	 * While it is {@code true}, automatic reconnects of the client are cancelled,
	 * and a client that still connects is disconnected right away.
	 */
	private final AtomicBoolean stopRequested = new AtomicBoolean();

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
		return builder.addDisconnectedListener(this::stopReconnectIfStopRequested);
	}

	/**
	 * The HiveMQ client throws "not connected" on disconnect() while it is waiting for a reconnect,
	 * so a stopped manager cancels the reconnect on the next disconnected event instead.
	 * A reconnect already scheduled before stop() still runs once:
	 * if it fails, it ends up here; if it succeeds, the client is disconnected in onConnected().
	 * @param context the disconnected context.
	 */
	private void stopReconnectIfStopRequested(MqttClientDisconnectedContext context) {
		if (this.stopRequested.get()) {
			context.getReconnector().reconnect(false);
		}
	}

	/**
	 * Clear the stop request set by {@code stop()}, and call the given connect if the client is disconnected.
	 * Both happen while holding the {@link #lock}, so either this connect
	 * or the connect of {@link #connectIfStartedWhileDisconnecting(Runnable)} is called, but not both.
	 * A subclass that overrides {@code start()} without calling {@code super.start()} must call this method:
	 * otherwise, the client is disconnected again when such a manager is started after {@code stop()}.
	 * The connect must change the state of the client before it returns, as the connect methods of the client do.
	 * An exception thrown by the connect is propagated to the caller.
	 * @param connect the connect of the client.
	 * @since 7.2.2
	 */
	protected void clearStopRequest(Runnable connect) {
		this.lock.lock();
		try {
			this.stopRequested.set(false);
			// A client that is connecting, or waiting for a reconnect scheduled before stop(), is left as it is.
			if (this.mqttClient.getState() == MqttClientState.DISCONNECTED) {
				connect.run();
			}
		}
		finally {
			this.lock.unlock();
		}
	}

	/**
	 * Request that automatic reconnects of the client are cancelled, and that a client that still connects
	 * is disconnected, until {@link #clearStopRequest(Runnable)} is called.
	 */
	void requestStop() {
		this.stopRequested.set(true);
	}

	boolean isStopRequested() {
		return this.stopRequested.get();
	}

	/**
	 * Connect the client again if {@code start()} was called while {@code onConnected()} was disconnecting it.
	 * The HiveMQ client completes a disconnect only after its disconnected listeners have run and its state is final,
	 * and {@link #clearStopRequest(Runnable)} connects under the same lock,
	 * so either {@code start()} or this method connects the client, but not both.
	 * @param connect the blocking connect of the client.
	 * @since 7.2.2
	 */
	protected void connectIfStartedWhileDisconnecting(Runnable connect) {
		this.lock.lock();
		try {
			if (!this.stopRequested.get() && this.mqttClient.getState() == MqttClientState.DISCONNECTED) {
				connect.run();
			}
		}
		catch (RuntimeException ex) {
			this.applicationEventPublisher.publishEvent(new MqttConnectionFailedEvent(this, ex));
			this.logger.error(ex, "Could not connect the client after start()");
		}
		finally {
			this.lock.unlock();
		}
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
	 * Return {@code true} if this manager is not stopped and its client is connected or reconnecting.
	 * A reconnecting client must be reported as running, so the application context calls
	 * {@code stop()} on it during shutdown.
	 * It does not depend on {@code start()}, so a subclass that connects the client in its own {@code start()}
	 * is reported as running as well.
	 * @return whether this manager is running.
	 */
	@Override
	public boolean isRunning() {
		return !this.stopRequested.get() && this.mqttClient.getState().isConnectedOrReconnect();
	}

	@Override
	public boolean isConnected() {
		return this.mqttClient.getState().isConnected();
	}

}
