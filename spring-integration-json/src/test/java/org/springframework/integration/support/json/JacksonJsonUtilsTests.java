/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.integration.handler.DelayHandler.DelayedMessageWrapper;
import org.springframework.integration.store.MessageGroupMetadata;
import org.springframework.integration.store.MessageHolder;
import org.springframework.integration.store.MessageMetadata;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;


/**
 * Tests for the trusted packages restriction of the {@link JacksonJsonUtils#messagingAwareMapper(String...)}.
 * <p>These tests use Jackson 2 deliberately: the {@link JacksonJsonUtils} is the Jackson 2 variant
 * of the {@link JacksonMessagingUtils}, and its type id resolver is not reachable from a Jackson 3 mapper.
 * The same cases for Jackson 3 are covered in the {@link JacksonMessagingUtilsTests}.
 * Remove this class together with the deprecated {@link JacksonJsonUtils}.
 *
 * @author Glenn Renfro
 * @author Artem Bilan
 *
 * @since 5.5.24
 */
@SuppressWarnings("removal")
class JacksonJsonUtilsTests {

	private final ObjectMapper mapper = JacksonJsonUtils.messagingAwareMapper();

	@ParameterizedTest
	@ValueSource(strings = {
			"[\"java.util.concurrent.ConcurrentHashMap\",{}]",
			"[\"java.util.concurrent.ForkJoinPool\",{}]",
			"[\"[Ljava.util.concurrent.ConcurrentHashMap;\",[]]",
			"[\"[Ljava.net.URL;\",[\"https://spring.io\"]]",
			"[\"[[Ljava.net.URL;\",[[\"https://spring.io\"]]]"
	})
	void shouldRejectTypeNotInTrustedPackage(String typedValue) {
		assertThatExceptionOfType(JsonMappingException.class)
				.isThrownBy(() -> readTypedValue(this.mapper, typedValue))
				.withMessageContaining("is not in the trusted packages");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"[\"java.lang.Class\",\"java.lang.Runtime\"]",
			"[\"[Ljava.lang.Class;\",[\"java.lang.Runtime\"]]",
			"[\"java.util.Timer\",{}]",
			"[\"[Ljava.util.Timer;\",[[\"java.util.Timer\",{}]]]"
	})
	void shouldNeverTrustDangerousTypes(String typedValue) {
		assertThatExceptionOfType(JsonMappingException.class)
				.isThrownBy(() -> readTypedValue(this.mapper, typedValue))
				.withMessageContaining("is never trusted for deserialization");

		ObjectMapper trustAllMapper = JacksonJsonUtils.messagingAwareMapper("*");
		assertThatExceptionOfType(JsonMappingException.class)
				.isThrownBy(() -> readTypedValue(trustAllMapper, typedValue))
				.withMessageContaining("is never trusted for deserialization");
	}

	@Test
	void shouldTrustSubpackageWhenListedExplicitly() throws Exception {
		ObjectMapper subpackageMapper = JacksonJsonUtils.messagingAwareMapper("java.util.concurrent");

		Object value = readTypedValue(subpackageMapper, "[\"java.util.concurrent.ConcurrentHashMap\",{}]");

		assertThat(value).isInstanceOf(ConcurrentHashMap.class);
	}

	@Test
	void shouldAcceptArraysOfTrustedTypes() throws Exception {
		Object names = readTypedValue(this.mapper, "[\"[Ljava.lang.String;\",[\"first\",\"second\"]]");
		Object numbers = readTypedValue(this.mapper, "[\"[I\",[1,2]]");

		assertThat(names).isEqualTo(new String[] {"first", "second"});
		assertThat(numbers).isEqualTo(new int[] {1, 2});
	}

	private static Object readTypedValue(ObjectMapper mapper, String typedValue) throws Exception {
		String json = "{\"@class\":\"java.util.HashMap\",\"value\":" + typedValue + "}";
		return mapper.readValue(json, Map.class).get("value");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"[\"java.util.ArrayList<java.net.URL>\",[\"https://spring.io\"]]",
			"[\"java.util.HashMap<java.lang.String,java.util.List<java.net.URL>>\",{\"key\":[\"https://spring.io\"]}]"
	})
	void shouldRejectUntrustedTypeInGenericTypeId(String json) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> this.mapper.readValue(json, Object.class))
				.withMessageContaining("java.net.URL is not in the trusted packages");
	}

	@Test
	void shouldDeserializeTrustedGenericTypeIds() throws Exception {
		assertThat(this.mapper.readValue("[\"java.util.ArrayList<java.lang.String>\",[\"value\"]]", Object.class))
				.isEqualTo(List.of("value"));
	}

	@Test
	void shouldDeserializeMessageMetadata() throws Exception {
		UUID messageId = UUID.randomUUID();

		MessageMetadata original = new MessageMetadata(messageId);
		original.setTimestamp(12345);

		String json = this.mapper.writeValueAsString(original);

		MessageMetadata metadata = this.mapper.readValue(json, MessageMetadata.class);

		assertThat(metadata.getMessageId()).isEqualTo(messageId);
		assertThat(metadata.getTimestamp()).isEqualTo(12345);
	}

	@Test
	void shouldDeserializeMessageGroupMetadata() throws Exception {
		String json = """
        {
            "@class": "org.springframework.integration.store.MessageGroupMetadata",
            "messageIds": ["java.util.ArrayList", []],
            "timestamp": 12345,
            "complete": true,
            "lastModified": 67890,
            "lastReleasedMessageSequenceNumber": 3,
            "condition": "test"
        }
        """;

		MessageGroupMetadata metadata = this.mapper.readValue(json, MessageGroupMetadata.class);

		assertThat(metadata.getMessageIds()).isEmpty();
		assertThat(metadata.getTimestamp()).isEqualTo(12345);
		assertThat(metadata.isComplete()).isTrue();
		assertThat(metadata.getLastModified()).isEqualTo(67890);
		assertThat(metadata.getLastReleasedMessageSequenceNumber()).isEqualTo(3);
		assertThat(metadata.getCondition()).isEqualTo("test");
	}

	@Test
	void shouldDeserializeMessageHolder() throws Exception {
		Message<String> message = MessageBuilder.withPayload("test").build();

		MessageHolder original = new MessageHolder(message);

		UUID messageId = original.getMessage().getHeaders().getId();

		String json = this.mapper.writeValueAsString(original);

		MessageHolder holder = this.mapper.readValue(json, MessageHolder.class);

		assertThat(holder.getMessage().getPayload()).isEqualTo("test");
		assertThat(holder.getMessage().getHeaders().getId()).isEqualTo(messageId);
		assertThat(holder.getMessageMetadata().getMessageId()).isEqualTo(messageId);
	}

	@Test
	void shouldDeserializeDelayedMessageWrapper() throws Exception {
		UUID messageId = UUID.randomUUID();
		long requestDate = 123456789L;

		String json = """
                {
                    "@class": "org.springframework.integration.handler.DelayHandler$DelayedMessageWrapper",
                    "original": {
                        "@class": "org.springframework.messaging.support.GenericMessage",
                        "payload": "test",
                        "headers": {
                            "@class": "java.util.HashMap",
                            "id": ["java.util.UUID", "%s"]
                        }
                    },
                    "requestDate": %d
                }
                """.formatted(messageId, requestDate);

		DelayedMessageWrapper wrapper = this.mapper.readValue(json, DelayedMessageWrapper.class);

		assertThat(wrapper.getOriginal().getPayload()).isEqualTo("test");
		assertThat(wrapper.getOriginal().getHeaders().getId()).isEqualTo(messageId);
		assertThat(wrapper.getRequestDate()).isEqualTo(requestDate);
	}



}
