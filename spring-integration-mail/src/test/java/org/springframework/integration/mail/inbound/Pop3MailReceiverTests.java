/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mail.inbound;

import java.lang.reflect.Field;

import com.icegreen.greenmail.util.GreenMailUtil;
import jakarta.mail.Flags;
import jakarta.mail.Flags.Flag;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import org.junit.jupiter.api.Test;

import org.springframework.beans.DirectFieldAccessor;
import org.springframework.integration.test.support.TestApplicationContextAware;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * @author Oleg Zhurakousky
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 */
public class Pop3MailReceiverTests implements TestApplicationContextAware {

	@Test
	void toStringMasksPassword() {
		assertThat(new Pop3MailReceiver("pop3://user:secret@mail.example.com/INBOX").toString())
				.isEqualTo("pop3://user:*****@mail.example.com/INBOX")
				.doesNotContain("secret");
	}

	@Test
	void toStringMasksPasswordFromHostUserPasswordConstructor() {
		assertThat(new Pop3MailReceiver("mail.example.com", "user", "secret").toString())
				.contains("user:*****@mail.example.com")
				.doesNotContain("secret");
	}

	@Test
	public void receiveAndDelete() throws Exception {
		AbstractMailReceiver receiver = new Pop3MailReceiver();
		receiver.setShouldDeleteMessages(true);
		receiver = spy(receiver);
		receiver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		receiver.afterPropertiesSet();

		Field folderField = AbstractMailReceiver.class.getDeclaredField("folder");
		folderField.setAccessible(true);
		Folder folder = mock();
		when(folder.getPermanentFlags()).thenReturn(new Flags(Flags.Flag.USER));
		folderField.set(receiver, folder);

		Message msg1 = GreenMailUtil.newMimeMessage("test1");
		Message msg2 = GreenMailUtil.newMimeMessage("test2");
		final Message[] messages = new Message[] {msg1, msg2};
		doAnswer(invocation -> {
			DirectFieldAccessor accessor = new DirectFieldAccessor(invocation.getMock());
			int folderOpenMode = (Integer) accessor.getPropertyValue("folderOpenMode");
			if (folderOpenMode != Folder.READ_WRITE) {
				throw new IllegalArgumentException("Folder had to be open in READ_WRITE mode");
			}
			return null;
		}).when(receiver).openFolder();

		doAnswer(invocation -> messages).when(receiver).searchForNewMessages();

		doAnswer(invocation -> null).when(receiver).fetchMessages(messages);
		receiver.afterPropertiesSet();
		receiver.receive();

		assertThat(msg1.getFlags().contains(Flag.DELETED)).isTrue();
		assertThat(msg2.getFlags().contains(Flag.DELETED)).isTrue();
	}

	@Test
	public void receiveAndDontDelete() throws Exception {
		AbstractMailReceiver receiver = new Pop3MailReceiver();
		receiver.setShouldDeleteMessages(false);
		receiver = spy(receiver);
		receiver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		receiver.afterPropertiesSet();

		Field folderField = AbstractMailReceiver.class.getDeclaredField("folder");
		folderField.setAccessible(true);
		Folder folder = mock();
		when(folder.getPermanentFlags()).thenReturn(new Flags(Flags.Flag.USER));
		folderField.set(receiver, folder);

		Message msg1 = GreenMailUtil.newMimeMessage("test1");
		Message msg2 = GreenMailUtil.newMimeMessage("test2");
		final Message[] messages = new Message[] {msg1, msg2};
		doAnswer(invocation -> null).when(receiver).openFolder();

		doAnswer(invocation -> messages).when(receiver).searchForNewMessages();

		doAnswer(invocation -> null).when(receiver).fetchMessages(messages);
		receiver.afterPropertiesSet();
		receiver.receive();

		assertThat(msg1.getFlags().contains(Flag.DELETED)).isFalse();
		assertThat(msg2.getFlags().contains(Flag.DELETED)).isFalse();
	}

	@Test
	public void receiveAndDontSetDeleteWithUrl() throws Exception {
		AbstractMailReceiver receiver = new Pop3MailReceiver("pop3://some.host");
		receiver = spy(receiver);
		receiver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		receiver.afterPropertiesSet();

		Field folderField = AbstractMailReceiver.class.getDeclaredField("folder");
		folderField.setAccessible(true);
		Folder folder = mock();
		when(folder.getPermanentFlags()).thenReturn(new Flags(Flags.Flag.USER));
		folderField.set(receiver, folder);

		Message msg1 = GreenMailUtil.newMimeMessage("test1");
		Message msg2 = GreenMailUtil.newMimeMessage("test2");
		final Message[] messages = new Message[] {msg1, msg2};
		doAnswer(invocation -> null).when(receiver).openFolder();

		doAnswer(invocation -> messages).when(receiver).searchForNewMessages();

		doAnswer(invocation -> null).when(receiver).fetchMessages(messages);
		receiver.afterPropertiesSet();
		receiver.receive();

		assertThat(msg1.getFlags().contains(Flag.DELETED)).isFalse();
		assertThat(msg2.getFlags().contains(Flag.DELETED)).isFalse();
	}

	@Test
	public void receiveAndDontSetDeleteWithoutUrl() throws Exception {
		AbstractMailReceiver receiver = new Pop3MailReceiver();
		receiver = spy(receiver);
		receiver.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		receiver.afterPropertiesSet();

		Field folderField = AbstractMailReceiver.class.getDeclaredField("folder");
		folderField.setAccessible(true);
		Folder folder = mock();
		when(folder.getPermanentFlags()).thenReturn(new Flags(Flags.Flag.USER));
		folderField.set(receiver, folder);

		Message msg1 = GreenMailUtil.newMimeMessage("test1");
		Message msg2 = GreenMailUtil.newMimeMessage("test2");
		final Message[] messages = new Message[] {msg1, msg2};
		doAnswer(invocation -> null).when(receiver).openFolder();

		doAnswer(invocation -> messages).when(receiver).searchForNewMessages();

		doAnswer(invocation -> null).when(receiver).fetchMessages(messages);
		receiver.afterPropertiesSet();
		receiver.receive();

		assertThat(msg1.getFlags().contains(Flag.DELETED)).isFalse();
		assertThat(msg2.getFlags().contains(Flag.DELETED)).isFalse();
	}

}
