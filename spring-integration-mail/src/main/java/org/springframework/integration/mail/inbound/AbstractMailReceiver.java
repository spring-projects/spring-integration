/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.mail.inbound;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import jakarta.mail.Authenticator;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.URLName;
import jakarta.mail.internet.MimeMessage;
import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.context.IntegrationObjectSupport;
import org.springframework.integration.expression.ExpressionUtils;
import org.springframework.integration.mail.MailHeaders;
import org.springframework.integration.mail.MailTransportUtils;
import org.springframework.integration.mapping.HeaderMapper;
import org.springframework.integration.support.AbstractIntegrationMessageBuilder;
import org.springframework.messaging.MessageHeaders;
import org.springframework.util.Assert;
import org.springframework.util.FileCopyUtils;
import org.springframework.util.MimeTypeUtils;
import org.springframework.util.ObjectUtils;

/**
 * Base class for {@link MailReceiver} implementations.
 *
 * @author Arjen Poutsma
 * @author Jonas Partner
 * @author Mark Fisher
 * @author Iwein Fuld
 * @author Oleg Zhurakousky
 * @author Gary Russell
 * @author Artem Bilan
 * @author Dominik Simmen
 * @author Yuxin Wang
 * @author Ngoc Nhan
 * @author Filip Hrisafov
 * @author Jiandong Ma
 * @author Glenn Renfro
 *
 * @since 7.0
 */
public abstract class AbstractMailReceiver extends IntegrationObjectSupport implements MailReceiver, DisposableBean {

	/**
	 * Default user flag for marking messages as seen by this receiver:
	 * {@value}.
	 */
	public static final String DEFAULT_SI_USER_FLAG = "spring-integration-mail-adapter";

	private final @Nullable URLName url;

	private final ReentrantReadWriteLock folderLock = new ReentrantReadWriteLock();

	private final Lock folderReadLock = this.folderLock.readLock();

	private final Lock folderWriteLock = this.folderLock.writeLock();

	private @Nullable String protocol;

	private int maxFetchSize = -1;

	private @Nullable Session session;

	private boolean shouldDeleteMessages;

	private int folderOpenMode = Folder.READ_ONLY;

	private Properties javaMailProperties = new Properties();

	private @Nullable Authenticator javaMailAuthenticator;

	@SuppressWarnings("NullAway.Init")
	private StandardEvaluationContext evaluationContext;

	private @Nullable Expression selectorExpression;

	private @Nullable HeaderMapper<MimeMessage> headerMapper;

	private String userFlag = DEFAULT_SI_USER_FLAG;

	private boolean embeddedPartsAsBytes = true;

	private boolean simpleContent;

	private boolean autoCloseFolder = true;

	private boolean flaggedAsFallback = true;

	private volatile @Nullable Store store;

	private volatile @Nullable Folder folder;

	public AbstractMailReceiver() {
		this.url = null;
	}

	public AbstractMailReceiver(URLName urlName) {
		Assert.notNull(urlName, "urlName must not be null");
		this.url = urlName;
	}

	public AbstractMailReceiver(@Nullable String url) {
		this.url = url != null ? new URLName(url) : null;
	}

	public void setSelectorExpression(@Nullable Expression selectorExpression) {
		this.selectorExpression = selectorExpression;
	}

	public void setProtocol(String protocol) {
		if (this.url != null) {
			Assert.isTrue(this.url.getProtocol().equals(protocol),
					"The 'protocol' does not match that provided by the Store URI.");
		}
		this.protocol = protocol;
	}

	/**
	 * Set the {@link Session}. Otherwise, the Session will be created by invocation of
	 * {@link Session#getInstance(Properties)} or {@link Session#getInstance(Properties, Authenticator)}.
	 * @param session The session.
	 * @see #setJavaMailProperties(Properties)
	 * @see #setJavaMailAuthenticator(Authenticator)
	 */
	public void setSession(Session session) {
		Assert.notNull(session, "Session must not be null");
		this.session = session;
	}

	/**
	 * A new {@link Session} will be created with these properties (and the JavaMailAuthenticator if provided).
	 * Use either this method or {@link #setSession}, but not both.
	 * @param javaMailProperties The javamail properties.
	 * @see #setJavaMailAuthenticator(Authenticator)
	 * @see #setSession(Session)
	 */
	public void setJavaMailProperties(Properties javaMailProperties) {
		this.javaMailProperties = javaMailProperties;
	}

	protected Properties getJavaMailProperties() {
		return this.javaMailProperties;
	}

	/**
	 * Optional, sets the Authenticator to be used to obtain a session. This will not be used if
	 * {@link AbstractMailReceiver#setSession} has been used to configure the {@link Session} directly.
	 * @param javaMailAuthenticator The javamail authenticator.
	 * @see #setSession(Session)
	 */
	public void setJavaMailAuthenticator(Authenticator javaMailAuthenticator) {
		this.javaMailAuthenticator = javaMailAuthenticator;
	}

	/**
	 * Specify the maximum number of Messages to fetch per call to {@link #receive()}.
	 * @param maxFetchSize The max fetch size.
	 */
	public void setMaxFetchSize(int maxFetchSize) {
		this.maxFetchSize = maxFetchSize;
	}

	/**
	 * Specify whether mail messages should be deleted after retrieval.
	 * @param shouldDeleteMessages true to delete messages.
	 */
	public void setShouldDeleteMessages(boolean shouldDeleteMessages) {
		this.shouldDeleteMessages = shouldDeleteMessages;
	}

	/**
	 * Indicates whether the mail messages should be deleted after being received.
	 * @return true when messages will be deleted.
	 */
	protected boolean shouldDeleteMessages() {
		return this.shouldDeleteMessages;
	}

	protected String getUserFlag() {
		return this.userFlag;
	}

	/**
	 * Set the name of the flag to use to flag messages when the server does
	 * not support \Recent but supports user flags; default {@value #DEFAULT_SI_USER_FLAG}.
	 * @param userFlag the flag.
	 * @since 4.2.2
	 */
	public void setUserFlag(String userFlag) {
		this.userFlag = userFlag;
	}

	/**
	 * Set the header mapper; if a header mapper is not provided, the message payload is
	 * a {@link MimeMessage}, when provided, the headers are mapped and the payload is
	 * the {@link MimeMessage} content.
	 * @param headerMapper the header mapper.
	 * @since 4.3
	 * @see #setEmbeddedPartsAsBytes(boolean)
	 */
	public void setHeaderMapper(HeaderMapper<MimeMessage> headerMapper) {
		this.headerMapper = headerMapper;
	}

	/**
	 * When a header mapper is provided determine whether an embedded {@link Part} (e.g.
	 * {@link Message} or {@link Multipart} content is rendered as a byte[] in the
	 * payload). Otherwise, leave as a {@link Part}. These objects are not suitable for
	 * downstream serialization. Default: true.
	 * <p>This has no effect if there is no header mapper, in that case the payload is the
	 * {@link MimeMessage}.
	 * @param embeddedPartsAsBytes the embeddedPartsAsBytes to set.
	 * @since 4.3
	 * @see #setHeaderMapper(HeaderMapper)
	 */
	public void setEmbeddedPartsAsBytes(boolean embeddedPartsAsBytes) {
		this.embeddedPartsAsBytes = embeddedPartsAsBytes;
	}

	/**
	 * {@link MimeMessage#getContent()} returns just the email body.
	 * <pre class="code">
	 * test body
	 * </pre>
	 * Some subclasses, such as {@code IMAPMessage} return some headers with the body.
	 * <pre class="code">
	 * To: to@example
	 * From: from@example
	 * Subject: Test Email
	 *
	 *  test body
	 * </pre>
	 * Starting with version 5.0, messages emitted by mail receivers will render the
	 * content in the same way as the {@link MimeMessage} implementation returned by
	 * javamail. In versions 2.2 through 4.3, the content was always just the body,
	 * regardless of the underlying message type (unless a header mapper was provided,
	 * in which case the payload was rendered by the underlying {@link MimeMessage}).
	 * <p>To revert to the previous behavior, set this flag to true. In addition, even
	 * if a header mapper is provided, the payload will just be the email body.
	 * @param simpleContent true to render simple content.
	 */
	public void setSimpleContent(boolean simpleContent) {
		this.simpleContent = simpleContent;
	}

	/**
	 * Configure a {@code boolean} flag to close the folder automatically after a fetch (default) or
	 * populate an additional {@link IntegrationMessageHeaderAccessor#CLOSEABLE_RESOURCE} message header instead.
	 * It is the downstream flow's responsibility to obtain this header and call its {@code close()} whenever
	 * it is necessary.
	 * <p> Keeping the folder open is useful in cases where communication with the server is needed
	 * when parsing multipart content of the email with attachments.
	 * <p> The {@link #setSimpleContent(boolean)} and {@link #setHeaderMapper(HeaderMapper)} options are not
	 * affected by this flag.
	 * @param autoCloseFolder {@code false} do not close the folder automatically after a fetch.
	 */
	public void setAutoCloseFolder(boolean autoCloseFolder) {
		this.autoCloseFolder = autoCloseFolder;
	}

	/**
	 * Whether the {@link Flags.Flag#FLAGGED} flag should be added to the message
	 * when {@code \Recent} or user flags are not supported on mail server.
	 * @param flaggedAsFallback {@code false} to not add {@link Flags.Flag#FLAGGED} flag as a fallback.
	 * @since 6.4
	 */
	public void setFlaggedAsFallback(boolean flaggedAsFallback) {
		this.flaggedAsFallback = flaggedAsFallback;
	}

	protected @Nullable Folder getFolder() {
		return this.folder;
	}

	protected int getFolderOpenMode() {
		return this.folderOpenMode;
	}

	/**
	 * Subclasses must implement this method to return new mail messages.
	 * @return An array of messages.
	 * @throws MessagingException Any MessagingException.
	 */
	protected abstract Message[] searchForNewMessages() throws MessagingException;

	private void openSession() {
		if (this.session == null) {
			if (this.javaMailAuthenticator != null) {
				this.session = Session.getInstance(this.javaMailProperties, this.javaMailAuthenticator);
			}
			else {
				this.session = Session.getInstance(this.javaMailProperties);
			}
		}
	}

	private void connectStoreIfNecessary() throws MessagingException {
		if (this.store == null) {
			Assert.state(this.session != null, "'session' should not be null");
			if (this.url != null) {
				this.store = this.session.getStore(this.url);
			}
			else if (this.protocol != null) {
				this.store = this.session.getStore(this.protocol);
			}
			else {
				this.store = this.session.getStore();
			}
		}
		if (!this.store.isConnected()) {
			URLName urlName = this.store.getURLName();
			this.logger.debug(() -> "connecting to store [" + toPasswordProtectedString(urlName) + "]");
			this.store.connect();
		}
	}

	protected void openFolder() throws MessagingException {
		if (this.folder == null) {
			openSession();
			connectStoreIfNecessary();
			this.folder = obtainFolderInstance();
		}
		else {
			connectStoreIfNecessary();
		}
		if (this.folder == null || !this.folder.exists()) {
			String file = this.url != null ? this.url.getFile() : "";
			throw new IllegalStateException("no such folder [" + file + "]");
		}
		if (this.folder.isOpen()) {
			return;
		}
		URLName urlName = this.folder.getURLName();
		this.logger.debug(() -> "opening folder [" + toPasswordProtectedString(urlName) + "]");
		this.folder.open(this.folderOpenMode);
	}

	private Folder obtainFolderInstance() throws MessagingException {
		Assert.state(this.store != null, "'store' should not be null");
		if (this.url == null) {
			return this.store.getDefaultFolder();
		}
		return this.store.getFolder(this.url);
	}

	@Override
	public Object[] receive() throws jakarta.mail.MessagingException {
		this.folderReadLock.lock(); // NOSONAR - guarded with the getReadHoldCount()
		try {
			Object[] messagesToReturn = null;
			try {
				Folder folderToCheck = getFolder();
				if (folderToCheck == null || !folderToCheck.isOpen()) {
					this.folderReadLock.unlock();
					this.folderWriteLock.lock();
					try {
						openFolder();
						this.folderReadLock.lock();
					}
					finally {
						this.folderWriteLock.unlock();
					}
				}
				messagesToReturn = convertMessagesIfNecessary(searchAndFilterMessages());
				return messagesToReturn;
			}
			finally {
				if (this.autoCloseFolder || ObjectUtils.isEmpty(messagesToReturn)) {
					closeFolder();
				}
			}
		}
		finally {
			if (this.folderLock.getReadHoldCount() > 0) {
				this.folderReadLock.unlock();
			}
		}
	}

	protected void closeFolder() {
		this.folderReadLock.lock();
		try {
			MailTransportUtils.closeFolder(this.folder, this.shouldDeleteMessages);
		}
		finally {
			this.folderReadLock.unlock();
		}
	}

	private MimeMessage[] searchAndFilterMessages() throws MessagingException {
		Assert.state(this.folder != null, "'folder' should not be null");
		String fullName = this.folder.getFullName();
		this.logger.debug(() -> "attempting to receive mail from folder [" + fullName + "]");
		Message[] messagesToProcess;
		Message[] messages = searchForNewMessages();
		if (this.maxFetchSize > 0 && messages.length > this.maxFetchSize) {
			Message[] reducedMessages = new Message[this.maxFetchSize];
			System.arraycopy(messages, 0, reducedMessages, 0, this.maxFetchSize);
			messagesToProcess = reducedMessages;
		}
		else {
			messagesToProcess = messages;
		}
		this.logger.debug(() -> "found " + messagesToProcess.length + " new messages");
		if (messagesToProcess.length > 0) {
			fetchMessages(messagesToProcess);
		}

		this.logger.debug(() -> "Received " + messagesToProcess.length + " messages");

		MimeMessage[] filteredMessages = filterMessagesThruSelector(messagesToProcess);

		postProcessFilteredMessages(filteredMessages);
		return filteredMessages;
	}

	private Object[] convertMessagesIfNecessary(MimeMessage[] filteredMessages) {
		if (this.headerMapper != null || !this.autoCloseFolder) {
			org.springframework.messaging.Message<?>[] converted =
					new org.springframework.messaging.Message<?>[filteredMessages.length];
			int n = 0;
			for (MimeMessage message : filteredMessages) {
				Object payload = message;
				Map<String, Object> headers = null;
				if (this.headerMapper != null) {
					headers = this.headerMapper.toHeaders(message);
					payload = extractContent(message, headers);
				}
				AbstractIntegrationMessageBuilder<Object> messageBuilder =
						getMessageBuilderFactory()
								.withPayload(payload)
								.copyHeaders(headers);
				if (!this.autoCloseFolder) {
					messageBuilder.setHeader(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE,
							(Closeable) this::closeFolder);
				}
				converted[n++] = messageBuilder.build();
			}
			return converted;
		}
		else {
			return filteredMessages;
		}
	}

	private Object extractContent(MimeMessage message, Map<String, Object> headers) { // NOSONAR
		Object content;
		try {
			MimeMessage theMessage = message;
			if (this.simpleContent) {
				theMessage = new IntegrationMimeMessage(message);
			}
			content = theMessage.getContent();
			if (content instanceof String) {
				String mailContentType = (String) headers.get(MailHeaders.CONTENT_TYPE);
				if (MimeTypeUtils.TEXT_PLAIN.getType().equals(mailContentType)) {
					headers.put(MessageHeaders.CONTENT_TYPE, mailContentType);
				}
				else {
					headers.put(MessageHeaders.CONTENT_TYPE, MimeTypeUtils.TEXT_PLAIN_VALUE);
				}
			}
			else if (content instanceof InputStream inputStream) {
				ByteArrayOutputStream baos = new ByteArrayOutputStream();
				FileCopyUtils.copy(inputStream, baos);
				content = byteArrayToContent(headers, baos);
			}
			else if (content instanceof Multipart multipart && this.embeddedPartsAsBytes) {
				ByteArrayOutputStream baos = new ByteArrayOutputStream();
				multipart.writeTo(baos);
				content = byteArrayToContent(headers, baos);
			}
			else if (content instanceof Part part && this.embeddedPartsAsBytes) {
				ByteArrayOutputStream baos = new ByteArrayOutputStream();
				part.writeTo(baos);
				content = byteArrayToContent(headers, baos);
			}
			return content;
		}
		catch (Exception e) {
			throw new org.springframework.messaging.MessagingException("Failed to extract content from " + message, e);
		}
	}

	private Object byteArrayToContent(Map<String, Object> headers, ByteArrayOutputStream baos) {
		headers.put(MessageHeaders.CONTENT_TYPE, MimeTypeUtils.APPLICATION_OCTET_STREAM_VALUE);
		return baos.toByteArray();
	}

	private void postProcessFilteredMessages(Message[] filteredMessages) throws MessagingException {
		// Copy messages to cause an eager fetch
		Message[] messages = filteredMessages;
		if (this.headerMapper == null && (this.autoCloseFolder || this.simpleContent)) {
			messages = new Message[filteredMessages.length];
			for (int i = 0; i < filteredMessages.length; i++) {
				Message originalMessage = filteredMessages[i];
				messages[i] = originalMessage;
				MimeMessage mimeMessage = new IntegrationMimeMessage((MimeMessage) originalMessage);
				filteredMessages[i] = mimeMessage;
			}
		}

		setMessageFlagsAndMaybeDeleteMessages(messages);
		if (filteredMessages.length > 0 && filteredMessages[0] instanceof IntegrationMimeMessage) {
			setMessageFlagsAndMaybeDeleteMessages(filteredMessages);
		}
	}

	private void setMessageFlagsAndMaybeDeleteMessages(Message[] messages) throws MessagingException {
		setMessageFlags(messages);

		if (shouldDeleteMessages()) {
			deleteMessages(messages);
		}
	}

	private void setMessageFlags(Message[] filteredMessages) throws MessagingException {
		boolean recentFlagSupported = false;

		Folder folder = getFolder();
		Assert.state(folder != null, "'folder' should not be null");
		Flags flags = folder.getPermanentFlags();

		if (flags != null) {
			recentFlagSupported = flags.contains(Flags.Flag.RECENT);
		}
		for (Message message : filteredMessages) {
			if (!recentFlagSupported) {
				if (flags != null && flags.contains(Flags.Flag.USER)) {
					this.logger.debug(() -> "USER flags are supported by this mail server. Flagging message with '"
							+ this.userFlag + "' user flag");
					Flags siFlags = new Flags();
					siFlags.add(this.userFlag);
					message.setFlags(siFlags, true);
				}
				else if (this.flaggedAsFallback) {
					this.logger.debug("USER flags are not supported by this mail server. " +
							"Flagging message with system flag");
					message.setFlag(Flags.Flag.FLAGGED, true);
				}
			}
			setAdditionalFlags(message);
		}
	}

	private MimeMessage[] filterMessagesThruSelector(Message[] messages) throws MessagingException {
		List<MimeMessage> filteredMessages = new LinkedList<>();
		for (Message message1 : messages) {
			MimeMessage message = (MimeMessage) message1;
			if (this.selectorExpression != null) {
				if (Boolean.TRUE.equals(
						this.selectorExpression.getValue(this.evaluationContext, message, Boolean.class))) {
					filteredMessages.add(message);
				}
				else {
					if (message.isExpunged()) {
						this.logger.debug("Expunged message discarded and will not be further processed.");
					}
					else {
						String subject = message.getSubject();
						this.logger.debug(() -> "Fetched email with subject '" + subject +
								"' will be discarded by the matching filter and will not be flagged as SEEN.");
					}
				}
			}
			else {
				filteredMessages.add(message);
			}
		}
		return filteredMessages.toArray(new MimeMessage[0]);
	}

	/**
	 * Fetch the specified messages from this receiver's folder. Default
	 * implementation {@link Folder#fetch(Message[], FetchProfile) fetches}
	 * every {@link jakarta.mail.FetchProfile.Item}.
	 * @param messages the messages to fetch
	 * @throws MessagingException in case of JavaMail errors
	 */
	protected void fetchMessages(Message[] messages) throws MessagingException {
		FetchProfile contentsProfile = new FetchProfile();
		contentsProfile.add(FetchProfile.Item.ENVELOPE);
		contentsProfile.add(FetchProfile.Item.CONTENT_INFO);
		contentsProfile.add(FetchProfile.Item.FLAGS);
		Assert.state(this.folder != null, "'folder' should not be null");
		this.folder.fetch(messages, contentsProfile);
	}

	/**
	 * Delete the given messages from this receiver's folder.
	 * @param messages the messages to delete
	 * @throws MessagingException in case of JavaMail errors
	 */
	protected void deleteMessages(Message[] messages) throws MessagingException {
		for (Message message : messages) {
			message.setFlag(Flags.Flag.DELETED, true);
		}
	}

	/**
	 * Optional method allowing you to set additional flags.
	 * Currently only implemented in IMapMailReceiver.
	 * @param message The message.
	 * @throws MessagingException A MessagingException.
	 */
	protected void setAdditionalFlags(Message message) throws MessagingException {
	}

	@Override
	public void destroy() {
		this.folderWriteLock.lock();
		try {
			closeFolder();
			MailTransportUtils.closeService(this.store);
			this.folder = null;
			this.store = null;
		}
		finally {
			this.folderWriteLock.unlock();
		}
	}

	@Override
	protected void onInit() {
		super.onInit();
		this.folderOpenMode = Folder.READ_WRITE;
		this.evaluationContext = ExpressionUtils.createStandardEvaluationContext(getBeanFactory());
	}

	@Override
	public String toString() {
		URLName urlName = this.url;
		if (urlName == null && this.store != null) {
			urlName = this.store.getURLName();
		}
		return urlName != null ? toPasswordProtectedString(urlName) : "";
	}

	private static String toPasswordProtectedString(@Nullable URLName urlName) {
		if (urlName == null) {
			return "null";
		}
		try {
			return MailTransportUtils.toPasswordProtectedString(urlName);
		}
		catch (RuntimeException ex) {
			// Malformed URL-encoded user info cannot be decoded: render the URL without it
			return new URLName(urlName.getProtocol(), urlName.getHost(), urlName.getPort(), urlName.getFile(),
					null, null).toString();
		}
	}

	@Override
	public String getComponentType() {
		return "mail-receiver";
	}

	@Nullable
	Store getStore() {
		return this.store;
	}

	/**
	 * Since we copy the message to eagerly fetch the message, it has no folder.
	 * However, we need to make a folder available in case the user wants to
	 * perform operations on the message in the folder later in the flow.
	 *
	 * @author Gary Russell
	 *
	 * @since 2.2
	 */
	private final class IntegrationMimeMessage extends MimeMessage {

		private final MimeMessage source;

		private final @Nullable Object content;

		IntegrationMimeMessage(MimeMessage source) throws MessagingException {
			super(source);
			this.source = source;
			if (AbstractMailReceiver.this.simpleContent) {
				this.content = null;
			}
			else {
				Object complexContent;
				try {
					complexContent = source.getContent();
				}
				catch (IOException ex) {
					complexContent = "Unable to extract content; see logs: " + ex.getMessage();
					AbstractMailReceiver.this.logger.error(ex, () -> "Failed to extract content from " + source);
				}
				this.content = complexContent;
			}
		}

		@Override
		public @Nullable Folder getFolder() {
			if (!AbstractMailReceiver.this.autoCloseFolder) {
				return AbstractMailReceiver.this.folder;
			}
			else {
				try {
					return obtainFolderInstance();
				}
				catch (MessagingException e) {
					throw new org.springframework.messaging.MessagingException("Unable to obtain the mail folder", e);
				}
			}
		}

		@Override
		public Date getReceivedDate() throws MessagingException {
			/*
			 * Basic MimeMessage always returns null; delegate to the original.
			 */
			return this.source.getReceivedDate();
		}

		@Override
		public int getLineCount() throws MessagingException {
			/*
			 * Basic MimeMessage always returns '-1'; delegate to the original.
			 */
			return this.source.getLineCount();
		}

		@Override
		public @Nullable Object getContent() throws IOException, MessagingException {
			if (AbstractMailReceiver.this.simpleContent) {
				return super.getContent();
			}
			else {
				return this.content;
			}
		}

	}

}
