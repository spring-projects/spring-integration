/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.splitter;

/**
 * Strategy for obtaining the size of an iterable object that is not a Collection.
 *
 * @author Artem Bilan
 */
public interface IterableSizeProvider {

	boolean isAvailable();

	boolean supports(Object object);

	int size(Object object);

}