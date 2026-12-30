
/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.integration.handler.DelayHandler;
import org.springframework.integration.history.MessageHistory;
import org.springframework.integration.store.MessageGroupMetadata;
import org.springframework.integration.store.MessageHolder;
import org.springframework.integration.store.MessageMetadata;

final class Jackson2IntegrationJsonMixins {

	private Jackson2IntegrationJsonMixins() {
	}

	static void register(ObjectMapper mapper) {
		mapper.addMixIn(
				DelayHandler.DelayedMessageWrapper.class,
				IntegrationJsonMixins.DelayedMessageWrapperMixin.class);

		mapper.addMixIn(
				MessageHistory.class,
				IntegrationJsonMixins.MessageHistoryMixin.class);

		mapper.addMixIn(
				MessageGroupMetadata.class,
				IntegrationJsonMixins.MessageGroupMetadataMixin.class);

		mapper.addMixIn(
				MessageHolder.class,
				IntegrationJsonMixins.MessageHolderMixin.class);

		mapper.addMixIn(
				MessageMetadata.class,
				IntegrationJsonMixins.MessageMetadataMixin.class);
	}

}
