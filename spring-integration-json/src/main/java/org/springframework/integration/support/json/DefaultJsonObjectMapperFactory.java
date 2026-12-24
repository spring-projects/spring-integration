/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import org.jspecify.annotations.Nullable;

/**
 * Default {@link JsonObjectMapperFactory} implementation backed by Jackson.
 *
 * @author Artem Bilan
 */
@SuppressWarnings("removal")
public class DefaultJsonObjectMapperFactory implements JsonObjectMapperFactory {

        @Override
        public boolean isAvailable() {
                return JacksonPresent.isJackson3Present() || JacksonPresent.isJackson2Present();
        }

        @Override
        public JsonObjectMapper<?, ?> newInstance() {
                if (JacksonPresent.isJackson3Present()) {
                        return new JacksonJsonObjectMapper();
                }
                else if (JacksonPresent.isJackson2Present()) {
                        return new Jackson2JsonObjectMapper();
                }
                else {
                        throw new IllegalStateException("No jackson-databind.jar is present in the classpath.");
                }
        }

        @Override
        public JsonObjectMapper<?, ?> newMessagingAwareInstance(String @Nullable ... trustedPackages) {
                if (JacksonPresent.isJackson3Present()) {
                        return new JacksonJsonObjectMapper(JacksonMessagingUtils.messagingAwareMapper(trustedPackages));
                }
                else if (JacksonPresent.isJackson2Present()) {
                        return new Jackson2JsonObjectMapper(JacksonJsonUtils.messagingAwareMapper(trustedPackages));
                }
                else {
                        throw new IllegalStateException("No jackson-databind.jar is present in the classpath.");
                }
        }

}
