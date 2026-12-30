
package org.springframework.integration.kafka;

import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.integration.history.MessageHistory;
import org.springframework.integration.support.context.NamedComponent;
import org.springframework.kafka.support.JsonKafkaHeaderMapper;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;

class JsonKafkaHeaderMapperTests {

	@Test
	void shouldLoadSpringIntegrationJsonModule() {
		TestJsonKafkaHeaderMapper headerMapper = new TestJsonKafkaHeaderMapper();

		JsonMapper mapper = headerMapper.getMapper();

		var registeredModuleNames = mapper.registeredModules()
				.stream()
				.map(module -> module.getModuleName())
				.collect(Collectors.toSet());

		assertThat(registeredModuleNames)
				.contains("SpringIntegrationJson");
	}

	@Test
	void shouldSerializeAndDeserializeMessageHistory() throws Exception {
		TestJsonKafkaHeaderMapper headerMapper = new TestJsonKafkaHeaderMapper();

		JsonMapper mapper = headerMapper.getMapper();

		MessageHistory history = MessageHistory.write(
				new GenericMessage<>("test"),
				new NamedComponent() {

					@Override
					public String getComponentName() {
						return "testComponent";
					}

					@Override
					public String getComponentType() {
						return "test";
					}

				}
		).getHeaders().get(MessageHistory.HEADER_NAME, MessageHistory.class);

		String json = mapper.writeValueAsString(history);

		MessageHistory result = mapper.readValue(json, MessageHistory.class);

		assertThat(result).isEqualTo(history);
	}

	private static class TestJsonKafkaHeaderMapper extends JsonKafkaHeaderMapper {

		JsonMapper getMapper() {
			return getJsonMapper();
		}

	}

}
