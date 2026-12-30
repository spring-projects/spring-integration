/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.converter;

import java.util.Collection;

import org.springframework.messaging.converter.MessageConverter;

/**
 * Strategy for providing optional message converters.
 *
 * @author Artem Bilan
 */
public interface IntegrationMessageConverterFactory {

	Collection<MessageConverter> createMessageConverters();

}