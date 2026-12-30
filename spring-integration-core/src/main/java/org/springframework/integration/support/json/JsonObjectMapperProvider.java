/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import java.util.List;

import org.jspecify.annotations.Nullable;

import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.util.ClassUtils;

/**
 * Simple factory to provide {@linkplain JsonObjectMapper}
 * instances based on jackson-databind lib in the classpath.
 * If there is no JSON processor in classpath, {@linkplain IllegalStateException} will be thrown.
 *
 * @author Artem Bilan
 * @author Gary Russell
 * @author Vikas Prasad
 * @author Jooyoung Pyoung
 *
 * @since 3.0
 *
 * @see JsonObjectMapperFactory
 */
public final class JsonObjectMapperProvider {

	/**
	 * The packages to trust on JSON deserialization by default.
	 * A package is matched exactly: its subpackages are not trusted.
	 */
	public static final List<String> DEFAULT_TRUSTED_PACKAGES =
			List.of(
					"java.util",
					"java.lang",
					"org.springframework.messaging.support",
					"org.springframework.integration.support",
					"org.springframework.integration.message",
					"org.springframework.integration.store",
					"org.springframework.integration.history",
					"org.springframework.integration.handler"
			);

        private JsonObjectMapperProvider() {
        }

        /**
         * Return an object mapper if available.
         * @return the mapper.
         * @throws IllegalStateException if an implementation is not available.
         */
        public static JsonObjectMapper<?, ?> newInstance() {
                return getFactory().newInstance();
        }

        /**
         * Return an object mapper (if available) aware of messaging classes to (de)serialize.
         * @return the mapper.
         * @throws IllegalStateException if an implementation is not available.
         * @since 7.0
         */
        public static JsonObjectMapper<?, ?> newMessagingAwareInstance(String @Nullable ... trustedPackages) {
                return getFactory().newMessagingAwareInstance(trustedPackages);
        }

        /**
         * Returns true if a supported JSON implementation is on the class path.
         * @return true if {@link #newInstance()} will return a mapper.
         * @since 4.2.7
         */
        public static boolean jsonAvailable() {
                return getFactories().stream().anyMatch(JsonObjectMapperFactory::isAvailable);
        }

        private static JsonObjectMapperFactory getFactory() {
                return getFactories().stream()
                                .filter(JsonObjectMapperFactory::isAvailable)
                                .findFirst()
                                .orElseThrow(() ->
                                                new IllegalStateException("No jackson-databind.jar is present in the classpath."));
        }

        private static List<JsonObjectMapperFactory> getFactories() {
                return SpringFactoriesLoader.loadFactories(JsonObjectMapperFactory.class,
                                ClassUtils.getDefaultClassLoader());
        }

}
