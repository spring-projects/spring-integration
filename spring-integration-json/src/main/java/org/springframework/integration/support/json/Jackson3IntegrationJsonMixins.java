
/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import java.util.List;
import java.util.Properties;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.module.SimpleModule;

import org.springframework.integration.handler.DelayHandler;
import org.springframework.integration.history.MessageHistory;
import org.springframework.integration.store.MessageGroupMetadata;
import org.springframework.integration.store.MessageHolder;
import org.springframework.integration.store.MessageMetadata;
import org.springframework.messaging.Message;

final class Jackson3IntegrationJsonMixins {

	private Jackson3IntegrationJsonMixins() {
	}

	abstract static class DelayedMessageWrapperMixin {

		@JsonCreator
		DelayedMessageWrapperMixin(
				@JsonProperty("original") Message<?> original,
				@JsonProperty("requestDate") long requestDate) {
		}

	}



	abstract static class MessageGroupMetadataMixin {

		@JsonCreator
		MessageGroupMetadataMixin(@JsonProperty("messageIds") List<UUID> messageIds) {
		}

	}

	abstract static class MessageHolderMixin {

		@JsonCreator
		MessageHolderMixin(@JsonProperty("message") Message<?> message) {
		}

	}

	abstract static class MessageMetadataMixin {

		@JsonCreator
		MessageMetadataMixin(@JsonProperty("messageId") UUID messageId) {
		}

	}

	static void register(SimpleModule module) {
		module.setMixInAnnotation(
				DelayHandler.DelayedMessageWrapper.class,
				DelayedMessageWrapperMixin.class);
		module.setMixInAnnotation(
				MessageGroupMetadata.class,
				MessageGroupMetadataMixin.class);
		module.setMixInAnnotation(
				MessageHolder.class,
				MessageHolderMixin.class);
		module.setMixInAnnotation(
				MessageMetadata.class,
				MessageMetadataMixin.class);
	}

}
