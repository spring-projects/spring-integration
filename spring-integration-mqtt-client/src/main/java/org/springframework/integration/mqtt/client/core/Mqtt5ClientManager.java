/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import com.hivemq.client.mqtt.mqtt5.Mqtt5ClientConfig;
import com.hivemq.client.mqtt.mqtt5.message.connect.Mqtt5Connect;
import com.hivemq.client.mqtt.mqtt5.message.disconnect.Mqtt5Disconnect;

import org.springframework.integration.mqtt.client.event.MqttConnectionFailedEvent;

/**
 * A client manager implementation for MQTT v5 protocol.
 *
 * @author Jiandong Ma
 * @author Artem Bilan
 * @author Byeonghun Hwang
 *
 * @since 7.2
 */
public class Mqtt5ClientManager extends AbstractMqttClientManager<Mqtt5Client, Mqtt5ClientConfig> {

	private Mqtt5Connect mqttConnect = Mqtt5Connect.builder().build();

	private Mqtt5Disconnect mqttDisConnect = Mqtt5Disconnect.builder().build();

	public Mqtt5ClientManager(Mqtt5ClientConfig mqtt5ClientConfig) {
		super(mqtt5ClientConfig);
	}

	@Override
	protected Mqtt5Client buildClient() {
		return createBaseClientBuilder(this.mqttClientConfig)
				.useMqttVersion5()
				.advancedConfig(this.mqttClientConfig.getAdvancedConfig())
				.willPublish(this.mqttClientConfig.getWillPublish().orElse(null))
				.simpleAuth(this.mqttClientConfig.getSimpleAuth().orElse(null))
				.enhancedAuth(this.mqttClientConfig.getEnhancedAuthMechanism().orElse(null))
				.addConnectedListener(this)
				.build();
	}

	/**
	 * Set the Connect message.
	 * @param mqttConnect the mqttConnect
	 */
	public void setMqttConnect(Mqtt5Connect mqttConnect) {
		this.mqttConnect = mqttConnect;
	}

	/**
	 * Return the Connect message.
	 * @return the mqttConnect
	 * @since 7.2.1
	 */
	public Mqtt5Connect getMqttConnect() {
		return this.mqttConnect;
	}

	/**
	 * Set the Disconnect message.
	 * @param mqttDisconnect the mqttDisconnect
	 */
	public void setMqttDisconnect(Mqtt5Disconnect mqttDisconnect) {
		this.mqttDisConnect = mqttDisconnect;
	}

	@Override
	public void start() {
		this.lock.lock();
		try {
			this.stopRequested.set(false);
			// A reconnect scheduled before stop() may still be pending: let it continue instead of connecting again.
			if (!getClient().getState().isConnectedOrReconnect()) {
				getClient().toBlocking().connect(this.mqttConnect);
			}
		}
		catch (RuntimeException ex) {
			getApplicationEventPublisher().publishEvent(new MqttConnectionFailedEvent(this, ex));
			logger.error(ex, "Could not start client manager.");
		}
		finally {
			this.lock.unlock();
		}
	}

	@Override
	public void stop() {
		this.lock.lock();
		try {
			this.stopRequested.set(true);
			// While the client is reconnecting, the reconnect is cancelled on the next disconnected event.
			if (isConnected()) {
				getClient().toBlocking().disconnect(this.mqttDisConnect);
			}
		}
		catch (RuntimeException ex) {
			logger.error(ex, "Could not disconnect from the client");
		}
		finally {
			this.lock.unlock();
		}
	}

	@Override
	public void onConnected(MqttClientConnectedContext context) {
		if (this.stopRequested.get()) {
			// A reconnect scheduled before stop() has succeeded: do not keep the connection.
			getClient().toAsync().disconnect(this.mqttDisConnect)
					.whenCompleteAsync((result, ex) -> {
						if (ex != null) {
							logger.debug(ex, "Could not disconnect the client reconnected after stop()");
						}
						// Runs on another thread, because it waits for the lock that start() holds while it connects.
						connectIfStartedWhileDisconnecting(() -> getClient().toBlocking().connect(this.mqttConnect));
					});
			return;
		}
		this.connectCallbacks.forEach(connectCallback -> connectCallback.onClientConnected(context));
	}

}
