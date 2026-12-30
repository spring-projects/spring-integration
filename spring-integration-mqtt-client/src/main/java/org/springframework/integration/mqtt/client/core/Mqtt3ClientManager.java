/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import com.hivemq.client.mqtt.MqttClientState;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;
import com.hivemq.client.mqtt.mqtt3.Mqtt3ClientConfig;
import com.hivemq.client.mqtt.mqtt3.message.connect.Mqtt3Connect;

import org.springframework.integration.mqtt.client.event.MqttConnectionFailedEvent;

/**
 * A client manager implementation for MQTT v3 protocol.
 *
 * @author Jiandong Ma
 * @author Artem Bilan
 * @author Byeonghun Hwang
 * @author Michael Zöller
 *
 * @since 7.2
 */
public class Mqtt3ClientManager extends AbstractMqttClientManager<Mqtt3Client, Mqtt3ClientConfig> {

	private Mqtt3Connect mqttConnect = Mqtt3Connect.builder().build();

	public Mqtt3ClientManager(Mqtt3ClientConfig mqtt3ClientConfig) {
		super(mqtt3ClientConfig);
	}

	@Override
	protected Mqtt3Client buildClient() {
		return createBaseClientBuilder(this.mqttClientConfig)
				.useMqttVersion3()
				.willPublish(this.mqttClientConfig.getWillPublish().orElse(null))
				.simpleAuth(this.mqttClientConfig.getSimpleAuth().orElse(null))
				.addConnectedListener(this)
				.build();
	}

	/**
	 * Set the Connect message.
	 * @param mqttConnect the mqttConnect
	 */
	public void setMqttConnect(Mqtt3Connect mqttConnect) {
		this.mqttConnect = mqttConnect;
	}

	/**
	 * Return the Connect message.
	 * @return the mqttConnect
	 * @since 7.2.1
	 */
	public Mqtt3Connect getMqttConnect() {
		return this.mqttConnect;
	}

	@Override
	public void start() {
		cancelStopRequest();
		this.lock.lock();
		try {
			// HiveMQ accepts a connect only from DISCONNECTED: a connecting or reconnecting client goes on by itself.
			if (getClient().getState() == MqttClientState.DISCONNECTED) {
				connectAndAwaitFirstAttempt(() -> getClient().toAsync().connect(this.mqttConnect));
			}
		}
		catch (RuntimeException ex) {
			getApplicationEventPublisher().publishEvent(new MqttConnectionFailedEvent(this, ex));
			logger.error(ex, "Could not start client manager");
		}
		finally {
			this.lock.unlock();
		}
	}

	@Override
	public void stop() {
		requestStop();
		this.lock.lock();
		try {
			if (isConnected()) {
				getClient().toBlocking().disconnect();
			}
		}
		catch (RuntimeException ex) {
			logger.error(ex, "Could not disconnect from the client");
		}
		finally {
			clearStopRequestIfDisconnected();
			this.lock.unlock();
		}
	}

	@Override
	public void onConnected(MqttClientConnectedContext context) {
		// TODO until the fix in the HiveMQ client: https://github.com/spring-projects/spring-integration/issues/12045
		if (isStopPending()) {
			// The client has reconnected after stop().
			getClient().toAsync().disconnect()
					.whenComplete((result, ex) -> {
						if (ex != null) {
							logger.warn(ex, "Could not disconnect the client reconnected after stop()");
						}
					});
			return;
		}
		this.connectCallbacks.forEach(connectCallback -> connectCallback.onClientConnected(context));
	}

}
