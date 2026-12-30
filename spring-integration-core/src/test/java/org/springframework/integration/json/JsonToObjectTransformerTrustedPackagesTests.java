/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.json;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.integration.mapping.support.JsonHeaders;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.transformer.MessageTransformationException;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for the trusted packages restriction applied to the target type resolved from the
 * {@link JsonHeaders} type id headers of an (untrusted) request message.
 *
 * @author Uwez Khan
 * @author Glenn Renfro
 *
 * @since 5.5.22
 */
class JsonToObjectTransformerTrustedPackagesTests {

	@Test
	void typeIdHeaderFromUntrustedPackageIsRejected() {
		JsonToObjectTransformer transformer = new JsonToObjectTransformer();
		Message<?> message =
				MessageBuilder.withPayload("{\"name\":\"John\"}")
						.setHeader(JsonHeaders.TYPE_ID, UntrustedPojo.class.getName())
						.build();

		assertThatExceptionOfType(MessageTransformationException.class)
				.isThrownBy(() -> transformer.transform(message))
				.havingCause()
				.isInstanceOf(IllegalArgumentException.class)
				.withMessageContaining("is not in the trusted packages");
	}

	@Test
	void typeIdHeaderIsAcceptedWhenItsPackageIsTrusted() {
		JsonToObjectTransformer transformer = new JsonToObjectTransformer();
		transformer.setTrustedPackages(getClass().getPackageName());
		Message<?> message =
				MessageBuilder.withPayload("{\"name\":\"John\"}")
						.setHeader(JsonHeaders.TYPE_ID, UntrustedPojo.class.getName())
						.build();

		Message<?> result = transformer.transform(message);

		assertThat(result.getPayload())
				.isInstanceOfSatisfying(UntrustedPojo.class,
						(pojo) -> assertThat(pojo.getName()).isEqualTo("John"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"java.util.concurrent.ConcurrentHashMap", "[Ljava.util.concurrent.ConcurrentHashMap;"})
	void typeIdHeaderFromSubpackageOfTrustedPackageIsRejected(String typeId) {
		JsonToObjectTransformer transformer = new JsonToObjectTransformer();
		Message<?> message = MessageBuilder.withPayload("{}").setHeader(JsonHeaders.TYPE_ID, typeId).build();

		assertThatThrownBy(() -> transformer.transform(message))
				.isInstanceOf(MessageTransformationException.class)
				.rootCause()
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("is not in the trusted packages");
	}

	@ParameterizedTest
	@ValueSource(strings = {"java.util.Timer", "[Ljava.util.Timer;", "java.lang.Class"})
	void typeIdHeaderOfNeverTrustedTypeIsRejected(String typeId) {
		JsonToObjectTransformer transformer = new JsonToObjectTransformer();
		transformer.setTrustedPackages("*");
		Message<?> message = MessageBuilder.withPayload("{}").setHeader(JsonHeaders.TYPE_ID, typeId).build();

		assertThatThrownBy(() -> transformer.transform(message))
				.isInstanceOf(MessageTransformationException.class)
				.rootCause()
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("is never trusted for deserialization");
	}

	@Test
	void typeIdHeaderOfArrayOfTrustedTypeIsAccepted() {
		JsonToObjectTransformer transformer = new JsonToObjectTransformer();
		Message<?> message = MessageBuilder.withPayload("[\"first\",\"second\"]")
				.setHeader(JsonHeaders.TYPE_ID, "[Ljava.lang.String;").build();

		Message<?> result = transformer.transform(message);

		assertThat((String[]) result.getPayload()).containsExactly("first", "second");
	}

	@Test
	void explicitlyConfiguredTargetTypeIsNotRestricted() {
		JsonToObjectTransformer transformer = new JsonToObjectTransformer(UntrustedPojo.class);
		Message<?> result = transformer.transform(new GenericMessage<>("{\"name\":\"John\"}"));

		assertThat(result.getPayload())
				.isInstanceOfSatisfying(UntrustedPojo.class,
						(pojo) -> assertThat(pojo.getName()).isEqualTo("John"));
	}

	/**
	 * A POJO whose package ({@code org.springframework.integration.json}) is not part of the
	 * default trusted packages, standing in for an attacker-chosen deserialization target.
	 */
	public static class UntrustedPojo {

		private String name;

		public String getName() {
			return this.name;
		}

		public void setName(String name) {
			this.name = name;
		}

	}

}
