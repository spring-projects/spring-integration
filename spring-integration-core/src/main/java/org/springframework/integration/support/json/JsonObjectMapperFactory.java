/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import org.jspecify.annotations.Nullable;

/**
 * Strategy for creating JSON object mappers.
 *
 * @author Artem Bilan
 * */
public interface JsonObjectMapperFactory {

	boolean isAvailable();

	JsonObjectMapper<?, ?> newInstance();

	JsonObjectMapper<?, ?> newMessagingAwareInstance(String @Nullable ... trustedPackages);

}