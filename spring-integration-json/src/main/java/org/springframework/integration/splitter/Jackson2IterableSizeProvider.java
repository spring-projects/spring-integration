/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.splitter;

import com.fasterxml.jackson.core.TreeNode;
import org.springframework.integration.support.json.JacksonPresent;

/**
 * Jackson 2 implementation of {@link IterableSizeProvider}.
 *
 * @author Artem Bilan
 */
public class Jackson2IterableSizeProvider implements IterableSizeProvider {

	@Override
	public boolean isAvailable() {
		return JacksonPresent.isJackson2Present();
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