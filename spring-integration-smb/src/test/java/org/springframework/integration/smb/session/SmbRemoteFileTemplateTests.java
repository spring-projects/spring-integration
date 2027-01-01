/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.smb.session;

import org.codelibs.jcifs.smb.impl.SmbFile;
import org.junit.jupiter.api.Test;

import org.springframework.integration.file.remote.session.Session;
import org.springframework.integration.file.remote.session.SessionFactory;
import org.springframework.messaging.MessagingException;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Yingzi Zhang
 *
 * @since 7.1.5
 */
class SmbRemoteFileTemplateTests {

	@Test
	void sessionIsDirtyOnCircularCauseChain() {
		SessionFactory<SmbFile> sessionFactory = mock();
		Session<SmbFile> session = mock();
		when(sessionFactory.getSession()).thenReturn(session);
		SmbRemoteFileTemplate template = new SmbRemoteFileTemplate(sessionFactory);
		RuntimeException outer = new RuntimeException("outer");
		RuntimeException inner = new RuntimeException("inner", outer);
		outer.initCause(inner);

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> template.execute(s -> {
					throw outer;
				}))
				.withCause(outer);

		verify(session).dirty();
		verify(session).close();
	}

}
