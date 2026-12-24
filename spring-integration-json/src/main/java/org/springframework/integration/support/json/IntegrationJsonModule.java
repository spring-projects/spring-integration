package org.springframework.integration.support.json;

import tools.jackson.databind.module.SimpleModule;
import org.springframework.integration.history.MessageHistory;

/**
 * Jackson module providing Spring Integration JSON mix-ins.
 */
public class IntegrationJsonModule extends SimpleModule {

	public IntegrationJsonModule() {
		super("SpringIntegrationJson");
		Jackson3IntegrationJsonMixins.register(this);
		addDeserializer(MessageHistory.class, new MessageHistoryJsonDeserializer());
	}

}