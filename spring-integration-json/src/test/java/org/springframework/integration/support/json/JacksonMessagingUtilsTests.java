/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.module.kotlin.KotlinModule;

import org.springframework.integration.message.AdviceMessage;
import org.springframework.integration.support.MutableMessage;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.support.ErrorMessage;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.UUID;

import org.springframework.integration.store.MessageGroupMetadata;
import org.springframework.integration.store.MessageMetadata;

import org.springframework.integration.store.MessageHolder;
import org.springframework.integration.handler.DelayHandler.DelayedMessageWrapper;

/**
 * @author Jooyoung Pyoung
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 7.0
 */
class JacksonMessagingUtilsTests {

	private JsonMapper mapper;

	@BeforeEach
	void setUp() {
		mapper = JacksonMessagingUtils.messagingAwareMapper();
	}

	@Test
	void shouldIncludeKotlinModule() {
		KotlinModule kotlinModule = new KotlinModule.Builder().build();
		Set<String> registeredModuleNames = getModuleNames(mapper.registeredModules().stream());
		assertThat(registeredModuleNames).contains(kotlinModule.getModuleName());
		assertThat(registeredModuleNames).contains("SpringIntegrationJson");
	}

	@Test
	void shouldSerializeAndDeserializeGenericMessage() {
		GenericMessage<String> originalMessage = new GenericMessage<>("Hello World");

		String json = mapper.writeValueAsString(originalMessage);
		GenericMessage<?> deserializedMessage = mapper.readValue(json, GenericMessage.class);

		assertThat(deserializedMessage).isNotNull();
		assertThat(deserializedMessage.getPayload()).isEqualTo("Hello World");
	}

	@Test
	void shouldSerializeAndDeserializeErrorMessage() {
		Exception exception = new RuntimeException("Test error");
		ErrorMessage originalMessage = new ErrorMessage(exception);

		String json = mapper.writeValueAsString(originalMessage);
		ErrorMessage deserializedMessage = mapper.readValue(json, ErrorMessage.class);

		assertThat(deserializedMessage).isNotNull();
		assertThat(deserializedMessage.getPayload()).isInstanceOf(Throwable.class);
	}

	@Test
	void shouldSerializeAndDeserializeAdviceMessage() {
		GenericMessage<String> originalMessage = new GenericMessage<>("Original");
		AdviceMessage<String> adviceMessage = new AdviceMessage<>("Advice payload", originalMessage);

		String json = mapper.writeValueAsString(adviceMessage);
		@SuppressWarnings("unchecked")
		AdviceMessage<String> deserializedMessage = mapper.readValue(json, AdviceMessage.class);

		assertThat(deserializedMessage).isNotNull();
		assertThat(deserializedMessage.getPayload()).isEqualTo("Advice payload");
	}

	@Test
	void shouldSerializeAndDeserializeMutableMessage() {
		MutableMessage<String> originalMessage = new MutableMessage<>("Mutable payload");

		String json = mapper.writeValueAsString(originalMessage);
		@SuppressWarnings("unchecked")
		MutableMessage<String> deserializedMessage = mapper.readValue(json, MutableMessage.class);

		assertThat(deserializedMessage).isNotNull();
		assertThat(deserializedMessage.getPayload()).isEqualTo("Mutable payload");
	}

	@Test
	void shouldSerializeMessageHeaders() {
		MessageHeaders headers = new MessageHeaders(null);

		String json = mapper.writeValueAsString(headers);

		assertThat(json).isNotNull();
		assertThat(json).contains("\"id\":");
		assertThat(json).contains("\"timestamp\":");
	}

	@Test
	void shouldSerializeMimeType() {
		MimeType mimeType = MimeType.valueOf("application/json");

		String json = mapper.writeValueAsString(mimeType);

		assertThat(json).isNotNull();
		assertThat(json).contains("application/json");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"[\"java.util.concurrent.ConcurrentHashMap\",{}]",
			"[\"java.util.concurrent.ForkJoinPool\",{}]",
			"[\"[Ljava.util.concurrent.ConcurrentHashMap;\",[]]",
			"[\"[Ljava.net.URL;\",[\"https://spring.io\"]]",
			"[\"[[Ljava.net.URL;\",[[\"https://spring.io\"]]]"
	})
	void shouldRejectTypeNotInTrustedPackage(String typedValue) {
		assertThatExceptionOfType(DatabindException.class)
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
		assertThatExceptionOfType(DatabindException.class)
				.isThrownBy(() -> readTypedValue(this.mapper, typedValue))
				.withMessageContaining("is never trusted for deserialization");

		JsonMapper trustAllMapper = JacksonMessagingUtils.messagingAwareMapper("*");
		assertThatExceptionOfType(DatabindException.class)
				.isThrownBy(() -> readTypedValue(trustAllMapper, typedValue))
				.withMessageContaining("is never trusted for deserialization");
	}

	@Test
	void shouldTrustSubpackageWhenListedExplicitly() {
		JsonMapper subpackageMapper = JacksonMessagingUtils.messagingAwareMapper("java.util.concurrent");

		Object value = readTypedValue(subpackageMapper, "[\"java.util.concurrent.ConcurrentHashMap\",{}]");

		assertThat(value).isInstanceOf(ConcurrentHashMap.class);
	}

	@Test
	void shouldRoundTripArraysOfTrustedTypesInHeaders() {
		GenericMessage<String> originalMessage =
				new GenericMessage<>("payload", Map.of("names", new String[] {"first", "second"},
								"numbers", new int[] {1, 2}, "bytes", new byte[] {3, 4}));

		String json = this.mapper.writeValueAsString(originalMessage);
		GenericMessage<?> deserializedMessage = this.mapper.readValue(json, GenericMessage.class);

		MessageHeaders headers = deserializedMessage.getHeaders();
		assertThat(headers.get("names", String[].class)).containsExactly("first", "second");
		assertThat(headers.get("numbers", int[].class)).containsExactly(1, 2);
		assertThat(headers.get("bytes", byte[].class)).containsExactly(3, 4);
	}

	private static Object readTypedValue(JsonMapper mapper, String typedValue) {
		String json = "{\"@class\":\"java.util.HashMap\",\"value\":" + typedValue + "}";
		return mapper.readValue(json, Map.class).get("value");
	}

	private static Set<String> getModuleNames(Stream<JacksonModule> modules) {
		return modules
				.map(JacksonModule::getModuleName)
				.collect(Collectors.toUnmodifiableSet());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"[\"java.util.ArrayList<java.net.URL>\",[\"https://spring.io\"]]",
			"[\"java.util.HashMap<java.lang.String,java.util.List<java.net.URL>>\",{\"key\":[\"https://spring.io\"]}]"
	})
	void shouldRejectUntrustedTypeInGenericTypeId(String json) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> mapper.readValue(json, Object.class))
				.withMessageContaining("java.net.URL is not in the trusted packages");
	}

	@Test
	void shouldDeserializeTrustedGenericTypeIds() {
		assertThat(mapper.readValue("[\"java.util.ArrayList<java.lang.String>\",[\"value\"]]", Object.class))
				.isEqualTo(List.of("value"));
	}

	@Test
	void shouldDeserializeMessageMetadata() throws Exception {
		UUID messageId = UUID.randomUUID();

		String json = """
            {
                "@class": "org.springframework.integration.store.MessageMetadata",
                "messageId": "%s",
                "timestamp": 12345
            }
            """.formatted(messageId);

		MessageMetadata metadata = mapper.readValue(json, MessageMetadata.class);

		assertThat(metadata.getMessageId()).isEqualTo(messageId);
		assertThat(metadata.getTimestamp()).isEqualTo(12345);
	}

	@Test
	void shouldDeserializeMessageGroupMetadata() throws Exception {
		UUID messageId = UUID.randomUUID();

		String json = """
            {
                "@class": "org.springframework.integration.store.MessageGroupMetadata",
                "messageIds": ["java.util.LinkedList", ["%s"]],
                "timestamp": 12345,
                "complete": true,
                "lastModified": 67890,
                "lastReleasedMessageSequenceNumber": 3,
                "condition": "test"
            }
            """.formatted(messageId);

		try {
			MessageGroupMetadata metadata = mapper.readValue(json, MessageGroupMetadata.class);
			assertThat(metadata.getMessageIds()).containsExactly(messageId);
		}
		catch (Exception ex) {
			ex.printStackTrace();
			throw ex;
		}
	}

	@Test
	void shouldDeserializeMessageHolder() throws Exception {
		UUID messageId = UUID.randomUUID();

		String json = """
            {
                "@class": "org.springframework.integration.store.MessageHolder",
                "message": {
                    "@class": "org.springframework.messaging.support.GenericMessage",
                    "payload": "test",
                    "headers": {
				            "@class": "java.util.HashMap",
				            "id": "%s"
				    }
                }
            }
            """.formatted(messageId);

		MessageHolder holder = mapper.readValue(json, MessageHolder.class);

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
                        "id": "%s"
                    }
                },
                "requestDate": %d
            }
            """.formatted(messageId, requestDate);

		DelayedMessageWrapper wrapper = mapper.readValue(json, DelayedMessageWrapper.class);

		assertThat(wrapper.getOriginal().getPayload()).isEqualTo("test");
		assertThat(wrapper.getOriginal().getHeaders().getId()).isEqualTo(messageId);
		assertThat(wrapper.getRequestDate()).isEqualTo(requestDate);
	}

}
