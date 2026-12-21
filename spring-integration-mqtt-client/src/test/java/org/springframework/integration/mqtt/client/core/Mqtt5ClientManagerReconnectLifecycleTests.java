/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.core;

import com.hivemq.client.mqtt.MqttClientBuilder;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;

/**
 * Runs the reconnect lifecycle tests against the {@link Mqtt5ClientManager}.
 *
 * @author Byeonghun Hwang
 *
 * @since 7.2.2
 */
class Mqtt5ClientManagerReconnectLifecycleTests extends AbstractClientManagerReconnectLifecycleTests<Mqtt5Client> {

	Mqtt5ClientManagerReconnectLifecycleTests() {
		super(PROXY_PORT_FOR_MQTT + 1);
	}

	@Override
	protected Mqtt5ClientManager createClientManager(MqttClientBuilder clientBuilder) {
		return new Mqtt5ClientManager(clientBuilder.useMqttVersion5().build().getConfig());
	}

	@Override
	protected Mqtt5ClientManager createClientManagerWithAsyncStart(MqttClientBuilder clientBuilder,
			boolean callClearStopRequest, Runnable beforeConnect, Runnable beforeConnectIfStartedWhileDisconnecting) {

		return new Mqtt5ClientManager(clientBuilder.useMqttVersion5().build().getConfig()) {

			@Override
			public void start() {
				Runnable connect = () -> {
					beforeConnect.run();
					getClient().toAsync().connect(getMqttConnect());
				};
				if (callClearStopRequest) {
					clearStopRequest(connect);
				}
				else {
					connect.run();
				}
			}

			@Override
			protected void connectIfStartedWhileDisconnecting(Runnable connect) {
				beforeConnectIfStartedWhileDisconnecting.run();
				super.connectIfStartedWhileDisconnecting(connect);
			}

		};
	}

	@Override
	protected void disconnect(Mqtt5Client client) {
		client.toBlocking().disconnect();
	}

}
