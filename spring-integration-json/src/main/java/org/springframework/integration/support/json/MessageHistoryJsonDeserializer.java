/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.deser.std.StdNodeBasedDeserializer;

import org.springframework.integration.history.MessageHistory;

/**
 * Jackson 3 deserializer for {@link MessageHistory}.
 *
 * @since 7.2
 */
public class MessageHistoryJsonDeserializer extends StdNodeBasedDeserializer<MessageHistory> {

	private static final Constructor<MessageHistory> MESSAGE_HISTORY_CONSTRUCTOR = findConstructor();

	public MessageHistoryJsonDeserializer() {
		super(MessageHistory.class);
	}

	@Override
	public MessageHistory convert(JsonNode root, DeserializationContext ctxt) throws JacksonException {
		List<Properties> components = new ArrayList<>();

		for (JsonNode componentNode : root) {
			components.add(ctxt.readTreeAsValue(componentNode, Properties.class));
		}

		try {
			return MESSAGE_HISTORY_CONSTRUCTOR.newInstance(components);
		}
		catch (InstantiationException | IllegalAccessException | InvocationTargetException ex) {
			throw new IllegalStateException("Failed to deserialize MessageHistory", ex);
		}
	}

	private static Constructor<MessageHistory> findConstructor() {
		try {
			Constructor<MessageHistory> constructor =
					MessageHistory.class.getDeclaredConstructor(List.class);
			constructor.setAccessible(true);
			return constructor;
		}
		catch (NoSuchMethodException ex) {
			throw new IllegalStateException("MessageHistory constructor not found", ex);
		}
	}

}
