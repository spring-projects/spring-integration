/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.converter;

import java.util.Collection;
import java.util.List;

import org.springframework.integration.support.json.JacksonPresent;
import org.springframework.integration.support.json.Jackson2JsonObjectMapper;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.converter.MessageConverter;

/**
 * Jackson-based message converter factory.
 *
 * @author Artem Bilan
 */
@SuppressWarnings("removal")
public class JsonMessageConverterFactory implements IntegrationMessageConverterFactory {

        @Override
        public Collection<MessageConverter> createMessageConverters() {
                if (JacksonPresent.isJackson3Present()) {
                        JacksonJsonMessageConverter converter = new JacksonJsonMessageConverter();
                        converter.setStrictContentTypeMatch(true);
                        return List.of(converter);
                }
                else if (JacksonPresent.isJackson2Present()) {
                        MappingJackson2MessageConverter converter = new MappingJackson2MessageConverter();
                        converter.setStrictContentTypeMatch(true);
                        converter.setObjectMapper(new Jackson2JsonObjectMapper().getObjectMapper());
                        return List.of(converter);
                }

                return List.of();
        }

}