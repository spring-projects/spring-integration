/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import com.hivemq.client.mqtt.MqttClientBuilder;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;

/**
 * Runs the reconnect lifecycle tests against the {@link Mqtt3ClientManager}.
 *
 * @author Byeonghun Hwang
 *
 * @since 7.2.2
 */
class Mqtt3ClientManagerReconnectLifecycleTests extends AbstractClientManagerReconnectLifecycleTests<Mqtt3Client> {

	Mqtt3ClientManagerReconnectLifecycleTests() {
		super(PROXY_PORT_FOR_MQTT + 2);
	}

	@Override
	protected Mqtt3ClientManager createClientManager(MqttClientBuilder clientBuilder) {
		return new Mqtt3ClientManager(clientBuilder.useMqttVersion3().build().getConfig());
	}

	@Override
	protected Mqtt3ClientManager createClientManagerWithAsyncStart(MqttClientBuilder clientBuilder) {
		return new Mqtt3ClientManager(clientBuilder.useMqttVersion3().build().getConfig()) {

			@Override
			public void start() {
				getClient().toAsync().connect(getMqttConnect());
			}

		};
	}

	@Override
	protected void connectAsync(Mqtt3Client client) {
		client.toAsync().connect();
	}

	@Override
	protected void disconnect(Mqtt3Client client) {
		client.toBlocking().disconnect();
	}

}
