/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.utils;

import org.junit.jupiter.api.Test;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link IntegrationUtils} tests.
 *
 * @author Beehtrix
 * @since 7.2
 */
class IntegrationUtilsTests {

	@Test
	void wrapInHandlingExceptionPreservesIllegalStateExceptionWithCause() {
		Message<String> message = new GenericMessage<>("test");
		IllegalArgumentException cause = new IllegalArgumentException("root cause");
		IllegalStateException ex = new IllegalStateException("handler failed", cause);

		RuntimeException wrapped = IntegrationUtils.wrapInHandlingExceptionIfNecessary(message, () -> "handling failed", ex);

		assertThat(wrapped).isInstanceOf(MessageHandlingException.class);
		assertThat(wrapped.getCause()).isSameAs(ex);
		assertThat(wrapped.getCause().getCause()).isSameAs(cause);
	}

}
