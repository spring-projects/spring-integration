/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.converter;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.mapping.support.JsonHeaders;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 3.0
 *
 */
public class MapMessageConverterTests {

	@Test
	void testFromMessageToMessage() {
		Message<String> message = MessageBuilder.withPayload("payload")
				.setHeader("mapped", "mappedValue")
				.setHeader("unmapped", "unmappedValue")
				.build();
		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("mapped");
		@SuppressWarnings("unchecked")
		Map<String, Object> map = (Map<String, Object>) converter.fromMessage(message, Map.class);
		@SuppressWarnings("unchecked")
		Map<String, Object> headers = (Map<String, Object>) map.get("headers");

		assertThat(map).containsEntry("payload", "payload");
		assertThat(headers)
				.containsEntry("mapped", "mappedValue")
				.doesNotContainKey("unmapped");

		headers.put("unmapped", "unmappedValue");

		Message<?> converted = converter.toMessage(map, null);
		assertThat(converted.getPayload()).isEqualTo("payload");
		assertThat(converted.getHeaders())
				.containsEntry("mapped", "mappedValue")
				.doesNotContainKey("unmapped");

		converter.setFilterHeadersInToMessage(false);

		converted = converter.toMessage(map, null);
		assertThat(converted.getPayload()).isEqualTo("payload");
		assertThat(converted.getHeaders())
				.containsEntry("mapped", "mappedValue")
				.containsEntry("unmapped", "unmappedValue");
	}

	@Test
	void testFrameworkHeadersAreNotMappedByDefault() {
		Map<String, Object> headers = new HashMap<>();
		headers.put(MessageHeaders.REPLY_CHANNEL, "nullChannel");
		headers.put(MessageHeaders.ERROR_CHANNEL, "nullChannel");
		headers.put(IntegrationMessageHeaderAccessor.ROUTING_SLIP, Map.of("channel", 0));
		headers.put(JsonHeaders.TYPE_ID, "java.lang.Object");
		headers.put("expected", "expectedValue");
		Map<String, Object> map = new HashMap<>();
		map.put("payload", "payload");
		map.put("headers", headers);

		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("expected");

		Message<?> converted = converter.toMessage(map, null);
		assertThat(converted.getHeaders())
				.containsEntry("expected", "expectedValue")
				.doesNotContainKeys(MessageHeaders.REPLY_CHANNEL, MessageHeaders.ERROR_CHANNEL,
						IntegrationMessageHeaderAccessor.ROUTING_SLIP, JsonHeaders.TYPE_ID);
	}

	@Test
	void testNoHeaderNamesMapsNoHeadersByDefault() {
		Map<String, Object> map = new HashMap<>();
		map.put("payload", "payload");
		map.put("headers", Map.of("remote", "remoteValue"));

		Message<?> converted = new MapMessageConverter().toMessage(map, null);
		assertThat(converted.getPayload()).isEqualTo("payload");
		assertThat(converted.getHeaders()).doesNotContainKey("remote");
	}

	@Test
	void testReadOnlyHeadersInHeaderNamesAreIgnored() {
		UUID peerId = UUID.randomUUID();
		Map<String, Object> headers = new HashMap<>();
		headers.put("expected", "expectedValue");
		headers.put(MessageHeaders.ID, peerId);
		headers.put(MessageHeaders.TIMESTAMP, 1L);
		Map<String, Object> map = new HashMap<>();
		map.put("payload", "payload");
		map.put("headers", headers);

		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("expected", MessageHeaders.ID, MessageHeaders.TIMESTAMP);

		MessageHeaders msgHeaders = converter.toMessage(map, null).getHeaders();
		assertThat(msgHeaders)
				.containsEntry("expected", "expectedValue")
				.extractingByKeys(MessageHeaders.ID, MessageHeaders.TIMESTAMP)
				.doesNotContain(peerId, 1L);
	}

	@Test
	void testSuppliedHeadersTakePrecedenceOverMapHeaders() {
		Map<String, Object> map = new HashMap<>();
		map.put("payload", "payload");
		map.put("headers", Map.of("source", "fromMap", "extra", "extraValue"));

		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("source", "extra");

		Message<?> converted = converter.toMessage(map, new MessageHeaders(Map.of("source", "supplied")));
		assertThat(converted.getHeaders())
				.containsEntry("source", "supplied")
				.containsEntry("extra", "extraValue");

		converter.setFilterHeadersInToMessage(false);

		converted = converter.toMessage(map, new MessageHeaders(Map.of("source", "supplied")));
		assertThat(converted.getHeaders()).containsEntry("source", "supplied");
	}

	@Test
	void testInvalid() {
		Message<String> message = MessageBuilder.withPayload("payload")
				.setHeader("mapped", "mappedValue")
				.build();
		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("mapped");
		@SuppressWarnings("unchecked")
		Map<String, Object> map = (Map<String, Object>) converter.fromMessage(message, Map.class);

		map.remove("payload");

		assertThatIllegalArgumentException()
				.isThrownBy(() -> converter.toMessage(map, null))
				.withMessage("'payload' entry cannot be null");
	}

	@Test
	void testNoHeaders() {
		Message<String> message = MessageBuilder.withPayload("payload")
				.build();
		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("mapped");
		@SuppressWarnings("unchecked")
		Map<String, Object> map = (Map<String, Object>) converter.fromMessage(message, Map.class);
		@SuppressWarnings("unchecked")
		Map<String, Object> headers = (Map<String, Object>) map.get("headers");

		assertThat(headers).isEmpty();
		map.remove("headers");
		Message<?> converted = converter.toMessage(map, null);
		assertThat(converted.getPayload()).isEqualTo("payload");
	}

	@Test
	void testNotIncludedIfNull() {
		Message<String> message = MessageBuilder.withPayload("payload")
				.setHeader("mapped", null)
				.build();
		MapMessageConverter converter = new MapMessageConverter();
		converter.setHeaderNames("mapped");
		@SuppressWarnings("unchecked")
		Map<String, Object> map = (Map<String, Object>) converter.fromMessage(message, Map.class);
		@SuppressWarnings("unchecked")
		Map<String, Object> headers = (Map<String, Object>) map.get("headers");

		assertThat(map).containsEntry("payload", "payload");
		assertThat(headers).isEmpty();
	}

}
