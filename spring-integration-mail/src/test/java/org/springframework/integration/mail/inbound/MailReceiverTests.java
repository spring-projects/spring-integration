/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mail.inbound;

import java.util.Properties;

import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Store;
import org.junit.jupiter.api.Test;

import org.springframework.beans.DirectFieldAccessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 3.0.6
 *
 */
public class MailReceiverTests {

	@Test
	void toStringWithMalformedEncodedPasswordDoesNotThrow() {
		assertThat(new ImapMailReceiver("imaps://user:100%@mail.example.com/INBOX").toString())
				.isEqualTo("imaps://mail.example.com/INBOX")
				.doesNotContain("100%");
	}

	@Test
	void toStringMasksPassword() {
		assertThat(new ImapMailReceiver("imaps://user:secret@mail.example.com/INBOX").toString())
				.isEqualTo("imaps://user:*****@mail.example.com/INBOX")
				.doesNotContain("secret");
	}

	@Test
	void toStringMasksPasswordAndKeepsPort() {
		assertThat(new ImapMailReceiver("imaps://user:secret@mail.example.com:993/INBOX").toString())
				.isEqualTo("imaps://user:*****@mail.example.com:993/INBOX");
	}

	@Test
	void toStringMasksEncodedPassword() {
		assertThat(new ImapMailReceiver("imaps://user:p%40ss@mail.example.com/INBOX").toString())
				.doesNotContain("p%40ss")
				.doesNotContain("p@ss")
				.contains("user:*****@");
	}

	@Test
	void toStringWithoutPasswordIsUnmasked() {
		assertThat(new ImapMailReceiver("imaps://user@mail.example.com/INBOX").toString())
				.isEqualTo("imaps://user@mail.example.com/INBOX");
	}

	@Test
	void toStringWithoutUrlIsEmpty() {
		assertThat(new ImapMailReceiver().toString()).isEmpty();
	}

	@Test
	public void testStoreConnectAndFolderCloseWhenNoMessages() throws Exception {
		AbstractMailReceiver receiver = new AbstractMailReceiver() {

			@Override
			protected Message[] searchForNewMessages() {
				return new Message[0];
			}

		};
		Properties props = new Properties();
		Session session = Session.getInstance(props);
		receiver.setSession(session);
		receiver.setProtocol("imap");
		receiver.setAutoCloseFolder(false);
		Store store = session.getStore("imap");
		store = spy(store);
		new DirectFieldAccessor(receiver).setPropertyValue("store", store);
		when(store.isConnected()).thenReturn(false);
		Folder folder = mock();
		when(folder.exists()).thenReturn(true);
		when(folder.isOpen()).thenReturn(false, true);
		doReturn(folder).when(store).getDefaultFolder();
		doNothing().when(store).connect();
		receiver.openFolder();
		receiver.openFolder();
		verify(store, times(2)).connect();

		Object[] receive = receiver.receive();
		assertThat(receive).isEmpty();

		verify(folder).close(anyBoolean());
	}

}
