/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.splitter;

import tools.jackson.core.TreeNode;
import org.springframework.integration.support.json.JacksonPresent;

/**
 * Jackson 3 implementation of {@link IterableSizeProvider}.
 *
 * @author Artem Bilan
 */
public class Jackson3IterableSizeProvider implements IterableSizeProvider {

	@Override
	public boolean isAvailable() {
		return JacksonPresent.isJackson3Present();
	}

	@Override
	public boolean supports(Object object) {
		return object instanceof TreeNode;
	}

	@Override
	public int size(Object object) {
		return ((TreeNode) object).size();
	}

}