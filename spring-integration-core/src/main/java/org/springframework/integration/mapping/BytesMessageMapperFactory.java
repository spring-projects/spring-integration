/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mapping;

/**
 * Strategy for creating a default {@link BytesMessageMapper}.
 *
 * @author Artem Bilan
 */
public interface BytesMessageMapperFactory {

	boolean isAvailable();

	BytesMessageMapper createMapper();

}