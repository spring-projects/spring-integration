/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.config;

import java.util.Collection;

/**
 * Strategy for providing optional integration converters.
 *
 * @author Artem Bilan
 */
public interface IntegrationConverterFactory {

	Collection<?> createConverters();

}