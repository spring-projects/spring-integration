/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mqtt.client.event;

import java.io.Serial;

/**
 * An event emitted (when using aysnc) when the client indicates the message
 * was not delivered on publish operation.
 * Since there is no publish result on failure, the {@link #getMqttPublishResult()}
 * returns the HiveMQ publish object which has failed.
 * This is the same instance as in the respective {@link MqttMessageSentEvent}.
 *
 * @author Artem Bilan
 * @author Jiandong Ma
 * @author Kanaiya Thacker
 *
 * @since 7.2
 */
public class MqttMessageNotDeliveredEvent extends MqttMessageDeliveryEvent {

	@Serial
	private static final long serialVersionUID = 8983514811627569920L;

	private final Throwable exception;

	public MqttMessageNotDeliveredEvent(Object source, Object mqttPublishResult, Throwable exception) {
		super(source, mqttPublishResult);
		this.exception = exception;
	}

	public Throwable getException() {
		return this.exception;
	}

}
