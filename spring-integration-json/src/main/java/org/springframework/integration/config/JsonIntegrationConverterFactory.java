/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.config;

import java.util.ArrayList;
import java.util.Collection;

import org.springframework.integration.json.JsonNodeWrapperConverter;
import org.springframework.integration.json.JsonNodeWrapperToJsonNodeConverter;
import org.springframework.integration.support.json.JacksonPresent;

/**
 * Jackson-based integration converter factory.
 *
 * @author Artem Bilan
 */
public class JsonIntegrationConverterFactory implements IntegrationConverterFactory {

	@Override
	@SuppressWarnings("removal")
	public Collection<?> createConverters() {
		Collection<Object> converters = new ArrayList<>();

		if (JacksonPresent.isJackson3Present()) {
			converters.add(new JsonNodeWrapperConverter());
		}

		if (JacksonPresent.isJackson2Present()) {
			converters.add(new JsonNodeWrapperToJsonNodeConverter());
		}

		return converters;
	}

}