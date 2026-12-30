/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mapping;

import org.springframework.integration.support.json.EmbeddedHeadersJsonMessageMapper;
import org.springframework.integration.support.json.JacksonPresent;

/**
 * Jackson-based bytes message mapper factory.
 *
 * @author Artem Bilan
 */
public class JsonBytesMessageMapperFactory implements BytesMessageMapperFactory {

	@Override
	public boolean isAvailable() {
		return JacksonPresent.isJackson3Present() || JacksonPresent.isJackson2Present();
	}

	@Override
	public BytesMessageMapper createMapper() {
		return new EmbeddedHeadersJsonMessageMapper();
	}

}