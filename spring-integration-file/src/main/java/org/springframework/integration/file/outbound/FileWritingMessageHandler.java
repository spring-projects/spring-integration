/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.file.outbound;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.expression.Expression;
import org.springframework.expression.common.LiteralExpression;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.integration.IntegrationPatternType;
import org.springframework.integration.expression.ExpressionUtils;
import org.springframework.integration.file.DefaultFileNameGenerator;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.FileNameGenerator;
import org.springframework.integration.file.support.FileExistsMode;
import org.springframework.integration.file.support.FileUtils;
import org.springframework.integration.handler.AbstractReplyProducingMessageHandler;
import org.springframework.integration.handler.MessageTriggerAction;
import org.springframework.integration.support.locks.DefaultLockRegistry;
import org.springframework.integration.support.locks.LockRegistry;
import org.springframework.integration.support.locks.PassThruLockRegistry;
import org.springframework.integration.support.management.ManageableLifecycle;
import org.springframework.integration.support.utils.IntegrationUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.MessagingException;
import org.springframework.util.Assert;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;

/**
 * A {@link org.springframework.messaging.MessageHandler} implementation
 * that writes the Message payload to a
 * file. If the payload is a File object, it will copy the File to the specified
 * destination directory. If the payload is a byte array, a String or an
 * InputStream it will be written directly. Otherwise, the payload type is
 * unsupported, and an Exception will be thrown.
 * <p>
 * To append a new-line after each write, set the
 * {@link #setAppendNewLine(boolean) appendNewLine} flag to 'true'. It is 'false' by default.
 * <p>
 * If the 'deleteSourceFiles' flag is set to true, the original Files will be
 * deleted. The default value for that flag is <em>false</em>. See the
 * {@link #setDeleteSourceFiles(boolean)} method javadoc for more information.
 * <p>
 * Other transformers may be useful to precede this handler. For example, any
 * Serializable object payload can be converted into a byte array by the
 * {@link org.springframework.integration.transformer.PayloadSerializingTransformer}.
 * Likewise, any Object can be converted to a String based on its
 * <code>toString()</code> method by the
 * {@link org.springframework.integration.transformer.ObjectToStringTransformer}.
 * <p>
 * {@link FileExistsMode#APPEND} adds content to an existing file; the file is closed after
 * each write.
 * {@link FileExistsMode#APPEND_NO_FLUSH} adds content to an existing file and the file
 * is left open without flushing any data. Data will be flushed based on the
 * {@link #setFlushInterval(long) flushInterval} or when a message is sent to the
 * {@link #trigger(Message)} method, or a
 * {@link #flushIfNeeded(MessageFlushPredicate, Message) flushIfNeeded}
 * method is called.
 *
 * @author Mark Fisher
 * @author Iwein Fuld
 * @author Alex Peters
 * @author Oleg Zhurakousky
 * @author Artem Bilan
 * @author Gunnar Hillert
 * @author Gary Russell
 * @author Tony Falabella
 * @author Alen Turkovic
 * @author Trung Pham
 * @author Christian Tzolov
 * @author Ngoc Nhan
 * @author Thomas Knall
 * @author Jiwoo Lee
 *
 * @since 7.0
 */
public class FileWritingMessageHandler extends AbstractReplyProducingMessageHandler
		implements ManageableLifecycle, MessageTriggerAction {

	private static final int DEFAULT_BUFFER_SIZE = 8192;

	private static final long DEFAULT_FLUSH_INTERVAL = 30000L;

	private static final PosixFilePermission[] POSIX_FILE_PERMISSIONS =
			{
					PosixFilePermission.OTHERS_EXECUTE,
					PosixFilePermission.OTHERS_WRITE,
					PosixFilePermission.OTHERS_READ,
					PosixFilePermission.GROUP_EXECUTE,
					PosixFilePermission.GROUP_WRITE,
					PosixFilePermission.GROUP_READ,
					PosixFilePermission.OWNER_EXECUTE,
					PosixFilePermission.OWNER_WRITE,
					PosixFilePermission.OWNER_READ
			};

	private final Lock lock = new ReentrantLock();

	private final Map<String, FileState> fileStates = new HashMap<>();

	private final Expression destinationDirectoryExpression;

	private String temporaryFileSuffix = ".writing";

	private boolean temporaryFileSuffixSet = false;

	private FileExistsMode fileExistsMode = FileExistsMode.REPLACE;

	private FileNameGenerator fileNameGenerator = new DefaultFileNameGenerator();

	private boolean fileNameGeneratorSet;

	@SuppressWarnings("NullAway.Init")
	private StandardEvaluationContext evaluationContext;

	private boolean autoCreateDirectory = true;

	private boolean deleteSourceFiles;

	private Charset charset = Charset.defaultCharset();

	private boolean expectReply = true;

	private boolean appendNewLine = false;

	private LockRegistry<Lock> lockRegistry = new PassThruLockRegistry();

	private int bufferSize = DEFAULT_BUFFER_SIZE;

	private long flushInterval = DEFAULT_FLUSH_INTERVAL;

	private boolean flushWhenIdle = true;

	private MessageFlushPredicate flushPredicate = new DefaultFlushPredicate();

	private boolean preserveTimestamp;

	private @Nullable Set<PosixFilePermission> permissions;

	private @Nullable BiConsumer<File, Message<?>> newFileCallback;

	private volatile @Nullable ScheduledFuture<?> flushTask;

	/**
	 * Constructor which sets the {@link #destinationDirectoryExpression} using
	 * a {@link LiteralExpression}.
	 * @param destinationDirectory must not be null
	 * @see #FileWritingMessageHandler(Expression)
	 */
	public FileWritingMessageHandler(File destinationDirectory) {
		Assert.notNull(destinationDirectory, "Destination directory must not be null.");
		this.destinationDirectoryExpression = new LiteralExpression(destinationDirectory.getPath());
	}

	/**
	 * Constructor which sets the {@link #destinationDirectoryExpression}.
	 * @param destinationDirectoryExpression must not be null
	 * @see #FileWritingMessageHandler(File)
	 */
	public FileWritingMessageHandler(Expression destinationDirectoryExpression) {
		Assert.notNull(destinationDirectoryExpression, "Destination directory expression must not be null.");
		this.destinationDirectoryExpression = destinationDirectoryExpression;
	}

	/**
	 * Specify whether to create the destination directory automatically if it
	 * does not yet exist upon initialization. By default, this value is
	 * <em>true</em>. If set to <em>false</em> and the
	 * destination directory does not exist, an Exception will be thrown upon
	 * initialization.
	 * @param autoCreateDirectory true to create the directory if needed.
	 */
	public void setAutoCreateDirectory(boolean autoCreateDirectory) {
		this.autoCreateDirectory = autoCreateDirectory;
	}

	/**
	 * By default, every file that is in the process of being transferred will
	 * appear in the file system with an additional suffix, which by default is
	 * ".writing". This can be changed by setting this property.
	 * @param temporaryFileSuffix The temporary file suffix.
	 */
	public void setTemporaryFileSuffix(String temporaryFileSuffix) {
		Assert.notNull(temporaryFileSuffix, "'temporaryFileSuffix' must not be null"); // empty string is OK
		this.temporaryFileSuffix = temporaryFileSuffix;
		this.temporaryFileSuffixSet = true;
	}

	/**
	 * Will set the {@link FileExistsMode} that specifies what will happen in
	 * case the destination exists. For example {@link FileExistsMode#APPEND}
	 * instructs this handler to append data to the existing file rather then
	 * creating a new file for each {@link Message}.
	 * <p> If set to {@link FileExistsMode#APPEND}, the adapter will also
	 * create a real instance of the {@link LockRegistry} to ensure that there
	 * is no collisions when multiple threads are writing to the same file.
	 * <p> Otherwise the LockRegistry is set to {@link PassThruLockRegistry} which
	 * has no effect.
	 * <p> With {@link FileExistsMode#REPLACE_IF_MODIFIED}, if the file exists,
	 * it is only replaced if its last modified timestamp is different to the
	 * source; otherwise, the {@code write} is ignored. For {@link File} payloads,
	 * the actual timestamp of the {@link File} is compared; for other payloads,
	 * the {@link FileHeaders#SET_MODIFIED} is compared to the existing file.
	 * If the header is missing, or its value is not a {@link Number}, the file
	 * is always replaced. This mode will typically only make sense if
	 * {@link #setPreserveTimestamp(boolean) preserveTimestamp} is true.
	 * <p> With {@link FileExistsMode#RENAME}, if the file exists, the new content is
	 * written to a file whose name is the destination name with a timestamp suffix
	 * appended, and the existing file is left unchanged.
	 * @param fileExistsMode Must not be null
	 * @see #setPreserveTimestamp(boolean)
	 */
	public void setFileExistsMode(FileExistsMode fileExistsMode) {
		Assert.notNull(fileExistsMode, "'fileExistsMode' must not be null.");
		this.fileExistsMode = fileExistsMode;

		if (FileExistsMode.APPEND.equals(fileExistsMode)
				|| FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode)) {
			this.lockRegistry = this.lockRegistry instanceof PassThruLockRegistry
					? new DefaultLockRegistry()
					: this.lockRegistry;
		}
	}

	/**
	 * Specify whether a reply Message is expected. If not, this handler will simply return null for a
	 * successful response or throw an Exception for a non-successful response. The default is true.
	 * @param expectReply true if a reply is expected.
	 */
	public void setExpectReply(boolean expectReply) {
		this.expectReply = expectReply;
	}

	/**
	 * If 'true' will append a new-line after each write. It is 'false' by default.
	 * @param appendNewLine true if a new-line should be written to the file after payload is written
	 * @since 4.0.7
	 */
	public void setAppendNewLine(boolean appendNewLine) {
		this.appendNewLine = appendNewLine;
	}

	protected String getTemporaryFileSuffix() {
		return this.temporaryFileSuffix;
	}

	/**
	 * Provide the {@link FileNameGenerator} strategy to use when generating
	 * the destination file's name.
	 * @param fileNameGenerator The file name generator.
	 */
	public void setFileNameGenerator(FileNameGenerator fileNameGenerator) {
		Assert.notNull(fileNameGenerator, "FileNameGenerator must not be null");
		this.fileNameGenerator = fileNameGenerator;
		this.fileNameGeneratorSet = true;
	}

	/**
	 * Specify whether to delete source Files after writing to the destination
	 * directory. The default is <em>false</em>. When set to <em>true</em>, it
	 * will only have an effect if the inbound Message has a File payload or
	 * a {@link FileHeaders#ORIGINAL_FILE} header value containing either a
	 * File instance or a String representing the original file path.
	 * @param deleteSourceFiles true to delete the source files.
	 */
	public void setDeleteSourceFiles(boolean deleteSourceFiles) {
		this.deleteSourceFiles = deleteSourceFiles;
	}

	/**
	 * Set the charset name to use when writing a File from a String-based
	 * Message payload.
	 * @param charset The charset.
	 */
	public void setCharset(String charset) {
		Assert.notNull(charset, "charset must not be null");
		Assert.isTrue(Charset.isSupported(charset), () -> "Charset '" + charset + "' is not supported.");
		this.charset = Charset.forName(charset);
	}

	/**
	 * Set the buffer size to use while writing to files; default 8192.
	 * @param bufferSize the buffer size.
	 */
	public void setBufferSize(int bufferSize) {
		this.bufferSize = bufferSize;
	}

	/**
	 * Set the frequency to flush buffers when {@link FileExistsMode#APPEND_NO_FLUSH} is
	 * being used. The interval is approximate; the actual interval will be between
	 * {@code flushInterval} and {@code flushInterval * 1.33} with an average of
	 * {@code flushInterval * 1.167}.
	 * @param flushInterval the interval.
	 * @see #setFlushWhenIdle(boolean)
	 */
	public void setFlushInterval(long flushInterval) {
		this.flushInterval = flushInterval;
	}

	/**
	 * Determine whether the {@link #setFlushInterval(long) flushInterval} applies only
	 * to idle files (default) or whether to flush on that interval after the first
	 * write to a previously flushed or new file.
	 * @param flushWhenIdle false to flush on the interval after the first write
	 * to a closed file.
	 * @see #setFlushInterval(long)
	 * @see #setBufferSize(int)
	 */
	public void setFlushWhenIdle(boolean flushWhenIdle) {
		this.flushWhenIdle = flushWhenIdle;
	}

	/**
	 * Set a {@link MessageFlushPredicate} to use when flushing files when
	 * {@link FileExistsMode#APPEND_NO_FLUSH} is being used.
	 * See {@link #trigger(Message)}.
	 * @param flushPredicate the predicate.
	 */
	public void setFlushPredicate(MessageFlushPredicate flushPredicate) {
		Assert.notNull(flushPredicate, "'flushPredicate' cannot be null");
		this.flushPredicate = flushPredicate;
	}

	/**
	 * Set to true to preserve the destination file timestamp. If true and
	 * the payload is a {@link File}, the payload's {@code lastModified} time will be
	 * transferred to the destination file. For other payloads, the
	 * {@link FileHeaders#SET_MODIFIED} header {@value FileHeaders#SET_MODIFIED}
	 * will be used if present, and it's a {@link Number}.
	 * @param preserveTimestamp the preserveTimestamp to set.
	 */
	public void setPreserveTimestamp(boolean preserveTimestamp) {
		this.preserveTimestamp = preserveTimestamp;
	}

	/**
	 * String setter for Spring XML convenience.
	 * @param chmod permissions as an octal string e.g "600";
	 * @see #setChmod(int)
	 */
	public void setChmodOctal(String chmod) {
		Assert.notNull(chmod, "'chmod' cannot be null");
		setChmod(Integer.parseInt(chmod, 8)); // NOSONAR 8-bit
	}

	/**
	 * Set the file permissions after uploading, e.g. 0600 for
	 * owner read/write. Only applies to file systems that support posix
	 * file permissions.
	 * @param chmod the permissions.
	 * @throws IllegalArgumentException if the value is higher than 0777.
	 */
	public void setChmod(int chmod) {
		Assert.isTrue(chmod >= 0 && chmod <= 0777, // NOSONAR permissions octal
				"'chmod' must be between 0 and 0777 (octal)");
		if (!FileUtils.IS_POSIX) {
			this.logger.error("'chmod' setting ignored - the file system does not support Posix attributes");
			return;
		}
		BitSet bits = BitSet.valueOf(new byte[] {(byte) chmod, (byte) (chmod >> 8)}); // NOSONAR
		this.permissions = bits.stream()
				.boxed()
				.map((b) -> POSIX_FILE_PERMISSIONS[b])
				.collect(Collectors.toSet());
	}

	/**
	 * Set the callback to use when creating new files. This callback will only be called
	 * if {@link #fileExistsMode} is {@link FileExistsMode#APPEND} or {@link FileExistsMode#APPEND_NO_FLUSH}
	 * and new file has to be created. The callback receives the new result file and the message that
	 * triggered the handler.
	 * @param newFileCallback a {@link BiConsumer} callback to be invoked when new file is created.
	 */
	public void setNewFileCallback(final BiConsumer<File, Message<?>> newFileCallback) {
		this.newFileCallback = newFileCallback;
	}

	@Override
	public String getComponentType() {
		return this.expectReply ? "file:outbound-gateway" : "file:outbound-channel-adapter";
	}

	@Override
	public IntegrationPatternType getIntegrationPatternType() {
		return this.expectReply ? super.getIntegrationPatternType() : IntegrationPatternType.outbound_channel_adapter;
	}

	@Override
	protected void doInit() {
		this.evaluationContext = ExpressionUtils.createStandardEvaluationContext(getBeanFactory());

		if (this.destinationDirectoryExpression instanceof LiteralExpression) {
			final File directory = ExpressionUtils.expressionToFile(this.destinationDirectoryExpression,
					this.evaluationContext, null, "destinationDirectoryExpression");
			validateDestinationDirectory(directory, this.autoCreateDirectory);
		}

		Assert.state(!(this.temporaryFileSuffixSet
						&& (FileExistsMode.APPEND.equals(this.fileExistsMode)
						|| FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode))),
				"'temporaryFileSuffix' can not be set when appending to an existing file");

		if (!this.fileNameGeneratorSet && this.fileNameGenerator instanceof BeanFactoryAware) {
			((BeanFactoryAware) this.fileNameGenerator).setBeanFactory(getBeanFactory());
		}

	}

	@Override
	public void start() {
		if (this.flushTask == null && FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode)) {
			this.flushTask = getTaskScheduler()
					.scheduleAtFixedRate(new Flusher(), Duration.ofMillis(this.flushInterval / 3));
		}
	}

	@Override
	public void stop() {
		this.lock.lock();
		try {
			ScheduledFuture<?> flushTaskToCancel = this.flushTask;
			if (flushTaskToCancel != null) {
				flushTaskToCancel.cancel(true);
				this.flushTask = null;
			}
		}
		finally {
			this.lock.unlock();
		}
		Flusher flusher = new Flusher();
		flusher.run();
		boolean needInterrupt = !this.fileStates.isEmpty();
		int n = 0;
		while (n++ < 10 && !this.fileStates.isEmpty()) {
			try {
				Thread.sleep(1);
			}
			catch (InterruptedException e) {
				// cancel the interrupt
			}
			flusher.run();
		}
		if (!this.fileStates.isEmpty()) {
			this.logger.error("Failed to flush after multiple attempts, while stopping: " + this.fileStates.keySet());
		}
		if (needInterrupt) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public boolean isRunning() {
		return this.flushTask != null;
	}

	@Override // NOSONAR
	protected @Nullable Object handleRequestMessage(Message<?> requestMessage) {
		Object payload = requestMessage.getPayload();
		String generatedFileName = this.fileNameGenerator.generateFileName(requestMessage);
		File originalFileFromHeader = retrieveOriginalFileFromHeader(requestMessage);

		File destinationDirectoryToUse = evaluateDestinationDirectoryExpression(requestMessage);

		File tempFile = FileUtils.newFileInDirectoryIfValid(destinationDirectoryToUse,
				generatedFileName + this.temporaryFileSuffix);
		// Validation above prevents Path Traversal for the line below; no redundant check needed.
		File resultFile = new File(destinationDirectoryToUse, generatedFileName);

		boolean exists = resultFile.exists();
		if (exists && FileExistsMode.RENAME.equals(this.fileExistsMode)) {
			generatedFileName = renameTarget(generatedFileName, destinationDirectoryToUse);
			tempFile = FileUtils.newFileInDirectoryIfValid(destinationDirectoryToUse,
					generatedFileName + this.temporaryFileSuffix);
			resultFile = new File(destinationDirectoryToUse, generatedFileName);
			exists = false;
		}
		if (exists && FileExistsMode.FAIL.equals(this.fileExistsMode)) {
			throw new MessageHandlingException(requestMessage,
					"Failed to process message in the [" + this
							+ "]. The destination file already exists at '" + resultFile.getAbsolutePath() + "'.");
		}

		Object timestamp = requestMessage.getHeaders().get(FileHeaders.SET_MODIFIED);
		if (payload instanceof File filePayload) {
			timestamp = filePayload.lastModified();
		}
		boolean ignore = (FileExistsMode.IGNORE.equals(this.fileExistsMode) // NOSONAR
				&& (exists || (StringUtils.hasText(this.temporaryFileSuffix) && tempFile.exists())))
				|| ((exists && FileExistsMode.REPLACE_IF_MODIFIED.equals(this.fileExistsMode))
				&& (timestamp instanceof Number
				&& ((Number) timestamp).longValue() == resultFile.lastModified()));
		if (!ignore) {
			try {
				if (!exists &&
						generatedFileName.replaceAll("/", Matcher.quoteReplacement(File.separator))
								.contains(File.separator)) {
					resultFile.getParentFile().mkdirs(); //NOSONAR - will fail on the writing below
				}

				resultFile = writeMessageToFile(requestMessage, originalFileFromHeader, tempFile, resultFile,
						timestamp);
			}
			catch (Exception e) {
				throw IntegrationUtils.wrapInHandlingExceptionIfNecessary(requestMessage,
						() -> "failed to write Message payload to file in the [" + this + ']', e);
			}
		}

		if (!this.expectReply) {
			return null;
		}

		if (originalFileFromHeader == null && payload instanceof File) {
			return getMessageBuilderFactory()
					.withPayload(resultFile)
					.setHeader(FileHeaders.ORIGINAL_FILE, payload);
		}
		return resultFile;
	}

	private File writeMessageToFile(Message<?> requestMessage, @Nullable File originalFileFromHeader, File tempFile,
			File resultFile, @Nullable Object timestamp) throws IOException {

		File fileToReturn;
		Object payload = requestMessage.getPayload();
		if (payload instanceof File) {
			fileToReturn = handleFileMessage((File) payload, tempFile, resultFile, requestMessage);
		}
		else if (payload instanceof InputStream streamPayload) {
			fileToReturn = handleInputStreamMessage(streamPayload, originalFileFromHeader, tempFile,
					resultFile, requestMessage);
		}
		else if (payload instanceof byte[] bytesPayload) {
			fileToReturn = handleByteArrayMessage(bytesPayload, originalFileFromHeader, tempFile, resultFile,
					requestMessage);
		}
		else if (payload instanceof String stringPayload) {
			fileToReturn = handleStringMessage(stringPayload, originalFileFromHeader, tempFile, resultFile,
					requestMessage);
		}
		else {
			throw new IllegalArgumentException(
					"Unsupported Message payload type [" + payload.getClass().getName() + "]");
		}

		if (this.preserveTimestamp) {
			if (timestamp instanceof Number) {
				if (!fileToReturn.setLastModified(((Number) timestamp).longValue())) {
					throw new IllegalStateException("Could not set last modified '" + timestamp
							+ "' timestamp on file: " + fileToReturn);
				}
			}
			else {
				this.logger.warn(() -> "Could not set lastModified, header " + FileHeaders.SET_MODIFIED
						+ " must be a Number, not " + (timestamp == null ? "null" : timestamp.getClass()));
			}
		}
		return fileToReturn;
	}

	private File handleFileMessage(File sourceFile, File tempFile, File resultFile, Message<?> requestMessage)
			throws IOException {

		if (!FileExistsMode.APPEND.equals(this.fileExistsMode) && this.deleteSourceFiles) {
			rename(sourceFile, resultFile);
			setPermissions(resultFile);
			return resultFile;
		}
		else {
			BufferedInputStream bis = new BufferedInputStream(new FileInputStream(sourceFile));
			return handleInputStreamMessage(bis, sourceFile, tempFile, resultFile, requestMessage);
		}
	}

	private File handleInputStreamMessage(InputStream sourceFileInputStream, @Nullable File originalFile, File tempFile,
			File resultFile, Message<?> requestMessage) throws IOException {

		boolean append =
				FileExistsMode.APPEND.equals(this.fileExistsMode)
						|| FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode);

		File fileToCleanUpAfterCopy = tempFile;

		if (append) {
			File fileToWriteTo = determineFileToWrite(resultFile, tempFile);

			try {
				this.lockRegistry.executeLocked(fileToWriteTo.getAbsolutePath(),
						() -> {
							if (this.newFileCallback != null && !fileToWriteTo.exists()) {
								this.newFileCallback.accept(fileToWriteTo, requestMessage);
							}

							appendStreamToFile(fileToWriteTo, sourceFileInputStream);
						});
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new MessagingException(requestMessage, "Thread was interrupted while performing task", ex);
			}

			fileToCleanUpAfterCopy = fileToWriteTo;
		}
		else {
			try (InputStream inputStream = sourceFileInputStream; OutputStream outputStream =
					new BufferedOutputStream(new FileOutputStream(tempFile), this.bufferSize)) {

				byte[] buffer = new byte[StreamUtils.BUFFER_SIZE];
				int bytesRead;
				while ((bytesRead = inputStream.read(buffer)) != -1) { // NOSONAR
					outputStream.write(buffer, 0, bytesRead);
				}
				if (this.appendNewLine) {
					outputStream.write(System.lineSeparator().getBytes());
				}
				outputStream.flush();
			}
		}

		cleanUpAfterCopy(fileToCleanUpAfterCopy, resultFile, originalFile);
		return resultFile;
	}

	@SuppressWarnings("NullAway") // Data analysis limitation
	private void appendStreamToFile(File fileToWriteTo, InputStream sourceFileInputStream) throws IOException {
		FileState state = getFileState(fileToWriteTo, false);
		BufferedOutputStream bos = null;
		try (InputStream inputStream = sourceFileInputStream) {
			bos = state != null ? state.stream : createOutputStream(fileToWriteTo, true);
			byte[] buffer = new byte[StreamUtils.BUFFER_SIZE];
			int bytesRead;
			while ((bytesRead = inputStream.read(buffer)) != -1) { // NOSONAR
				bos.write(buffer, 0, bytesRead);
			}
			if (this.appendNewLine) {
				bos.write(System.lineSeparator().getBytes());
			}
		}
		catch (IOException | RuntimeException ex) {
			cleanUpFileStateSuppressing(ex, fileToWriteTo, state, bos);
			throw ex;
		}
		cleanUpFileState(fileToWriteTo, state, bos);
	}

	private void cleanUpFileState(File fileToWriteTo, @Nullable FileState state, @Nullable Closeable closeable)
			throws IOException {

		if (state == null || this.flushTask == null) {
			try {
				if (closeable != null) {
					closeable.close();
				}
			}
			finally {
				clearState(fileToWriteTo, state);
			}
		}
		else {
			state.lastWrite = System.currentTimeMillis();
		}
	}

	/**
	 * Clean up after a write that has already failed, adding any failure from the clean up
	 * to the exception which is on its way out, the way try-with-resources does.
	 */
	private void cleanUpFileStateSuppressing(Throwable primary, File fileToWriteTo, @Nullable FileState state,
			@Nullable Closeable closeable) {

		try {
			cleanUpFileState(fileToWriteTo, state, closeable);
		}
		catch (IOException ex) {
			primary.addSuppressed(ex);
		}
	}

	private File handleByteArrayMessage(byte[] bytes, @Nullable File originalFile, File tempFile, File resultFile,
			Message<?> requestMessage) throws IOException {

		final File fileToWriteTo = determineFileToWrite(resultFile, tempFile);

		boolean append = FileExistsMode.APPEND.equals(this.fileExistsMode)
				|| FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode);

		try {
			this.lockRegistry.executeLocked(fileToWriteTo.getAbsolutePath(),
					() -> {
						if (append && this.newFileCallback != null && !fileToWriteTo.exists()) {
							this.newFileCallback.accept(fileToWriteTo, requestMessage);
						}

						writeBytesToFile(fileToWriteTo, append, bytes);
					});
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new MessagingException(requestMessage, "Thread was interrupted while performing task", ex);
		}

		cleanUpAfterCopy(fileToWriteTo, resultFile, originalFile);
		return resultFile;
	}

	@SuppressWarnings("NullAway") // Data analysis limitation
	private void writeBytesToFile(File fileToWriteTo, boolean append, byte[] bytes) throws IOException {
		FileState state = getFileState(fileToWriteTo, false);
		BufferedOutputStream bos = null;
		try {
			bos = state != null ? state.stream : createOutputStream(fileToWriteTo, append);
			bos.write(bytes);
			if (this.appendNewLine) {
				bos.write(System.lineSeparator().getBytes());
			}
		}
		catch (IOException | RuntimeException ex) {
			cleanUpFileStateSuppressing(ex, fileToWriteTo, state, bos);
			throw ex;
		}
		cleanUpFileState(fileToWriteTo, state, bos);
	}

	private File handleStringMessage(String content, @Nullable File originalFile, File tempFile, File resultFile,
			Message<?> requestMessage) throws IOException {

		File fileToWriteTo = determineFileToWrite(resultFile, tempFile);

		boolean append = FileExistsMode.APPEND.equals(this.fileExistsMode)
				|| FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode);

		try {
			this.lockRegistry.executeLocked(fileToWriteTo.getAbsolutePath(),
					() -> {
						if (append && this.newFileCallback != null && !fileToWriteTo.exists()) {
							this.newFileCallback.accept(fileToWriteTo, requestMessage);
						}

						writeStringToFile(fileToWriteTo, append, content);
					});
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new MessagingException(requestMessage, "Thread was interrupted while performing task", ex);
		}

		cleanUpAfterCopy(fileToWriteTo, resultFile, originalFile);
		return resultFile;
	}

	@SuppressWarnings("NullAway") // Data analysis limitation
	private void writeStringToFile(File fileToWriteTo, boolean append, String content) throws IOException {
		FileState state = getFileState(fileToWriteTo, true);
		BufferedWriter writer = null;
		try {
			writer = state != null ? state.writer : createWriter(fileToWriteTo, append);
			writer.write(content);
			if (FileWritingMessageHandler.this.appendNewLine) {
				writer.newLine();
			}
		}
		catch (IOException | RuntimeException ex) {
			cleanUpFileStateSuppressing(ex, fileToWriteTo, state, writer);
			throw ex;
		}
		cleanUpFileState(fileToWriteTo, state, writer);
	}

	private File determineFileToWrite(File resultFile, File tempFile) {
		return switch (this.fileExistsMode) {
			case APPEND, APPEND_NO_FLUSH -> resultFile;
			case FAIL, IGNORE, REPLACE, REPLACE_IF_MODIFIED, RENAME -> tempFile;
		};
	}

	/**
	 * Return a file name that does not exist in the destination directory, by appending
	 * the current time in milliseconds to the supplied name.
	 * @param generatedFileName the name generated for the destination file.
	 * @param destinationDirectory the directory the file is written to.
	 * @return the name to use for the new file.
	 */
	private static String renameTarget(String generatedFileName, File destinationDirectory) {

		int lastSeparator = Math.max(generatedFileName.lastIndexOf('/'),
				generatedFileName.lastIndexOf(File.separatorChar));
		String directory = lastSeparator >= 0 ? generatedFileName.substring(0, lastSeparator + 1) : "";
		String name = generatedFileName.substring(lastSeparator + 1);
		String suffix = "." + System.currentTimeMillis();
		String renamed = directory + name + suffix;
		File candidate = new File(destinationDirectory, renamed);
		int counter = 1;

		while (candidate.exists()) {
			renamed = directory + name + suffix + "-" + counter++;
			candidate = new File(destinationDirectory, renamed);
		}

		return renamed;
	}

	private void cleanUpAfterCopy(File fileToWriteTo, File resultFile, @Nullable File originalFile) throws IOException {
		if (!FileExistsMode.APPEND.equals(this.fileExistsMode)
				&& !FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode)
				&& StringUtils.hasText(this.temporaryFileSuffix)) {

			renameTo(fileToWriteTo, resultFile);
		}

		if (this.deleteSourceFiles && originalFile != null && !originalFile.delete()) {
			throw new IllegalStateException("Could not delete original file: " + originalFile);
		}

		setPermissions(resultFile);
	}

	/**
	 * Set permissions on newly written files.
	 * @param resultFile the file.
	 * @throws IOException any exception.
	 * @since 5.0
	 */
	protected void setPermissions(File resultFile) throws IOException {
		if (this.permissions != null) {
			Files.setPosixFilePermissions(resultFile.toPath(), this.permissions);
		}
	}

	private File evaluateDestinationDirectoryExpression(Message<?> message) {
		final File destinationDirectory = ExpressionUtils.expressionToFile(this.destinationDirectoryExpression,
				this.evaluationContext, message, "Destination Directory");
		validateDestinationDirectory(destinationDirectory, this.autoCreateDirectory);
		return destinationDirectory;
	}

	private @Nullable FileState getFileState(File fileToWriteTo, boolean isString) throws FileNotFoundException {
		this.lock.lock();
		try {
			FileState state;
			boolean appendNoFlush = FileExistsMode.APPEND_NO_FLUSH.equals(this.fileExistsMode);
			if (appendNoFlush) {
				String absolutePath = fileToWriteTo.getAbsolutePath();
				state = this.fileStates.get(absolutePath);

				if (state != null &&
						(state.closing || (isString && state.stream != null) ||
								(!isString && state.writer != null))) {

					if (!state.closing) {
						state.close();
					}
					state = null;
				}

				if (state == null) {
					if (isString) {
						state = new FileState(createWriter(fileToWriteTo, true),
								this.lockRegistry.obtain(fileToWriteTo.getAbsolutePath()));
					}
					else {
						state = new FileState(createOutputStream(fileToWriteTo, true),
								this.lockRegistry.obtain(fileToWriteTo.getAbsolutePath()));
					}
					this.fileStates.put(absolutePath, state);
				}
				state.lastWrite = Long.MAX_VALUE; // prevent flush while we write
			}
			else {
				state = null;
			}
			return state;
		}
		finally {
			this.lock.unlock();
		}
	}

	/**
	 * Create a buffered writer for the file, for String payloads.
	 * @param fileToWriteTo the file.
	 * @param append true if we are appending.
	 * @return the writer.
	 * @throws FileNotFoundException if the file does not exist.
	 */
	protected BufferedWriter createWriter(File fileToWriteTo, boolean append) throws FileNotFoundException {
		return new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fileToWriteTo, append), this.charset),
				this.bufferSize);
	}

	/**
	 * Create a buffered output stream for the file.
	 * @param fileToWriteTo the file.
	 * @param append true if we are appending.
	 * @return the stream.
	 * @throws FileNotFoundException if not found.
	 * @since 4.3.8
	 */
	protected BufferedOutputStream createOutputStream(File fileToWriteTo, final boolean append)
			throws FileNotFoundException {

		return new BufferedOutputStream(new FileOutputStream(fileToWriteTo, append), this.bufferSize);
	}

	/**
	 * When using {@link FileExistsMode#APPEND_NO_FLUSH}, you can send a message to this
	 * method to flush any file(s) that needs it. By default, the payload must be a regular
	 * expression ({@link String} or {@link Pattern}) that matches the absolutePath
	 * of any in-process files. However, if a custom {@link MessageFlushPredicate} is provided,
	 * the payload can be of any type supported by that implementation.
	 * <p> The Regular expression Denial of Service (ReDoS) vulnerability should be taken into account
	 * if this action is exposed as an externally available endpoint.
	 */
	@Override
	public void trigger(Message<?> message) {
		flushIfNeeded(this.flushPredicate, message);
	}

	/**
	 * When using {@link FileExistsMode#APPEND_NO_FLUSH} you can invoke this method to
	 * selectively flush and close open files. For each open file the supplied
	 * {@link MessageFlushPredicate#shouldFlush(String, long, long, Message)}
	 * method is invoked and if true is returned, the file is flushed.
	 * @param flushPredicate the {@link FlushPredicate}.
	 */
	public void flushIfNeeded(FlushPredicate flushPredicate) {
		flushIfNeeded((fileAbsolutePath, firstWrite, lastWrite, filterMessage) ->
						flushPredicate.shouldFlush(fileAbsolutePath, firstWrite, lastWrite),
				null);
	}

	/**
	 * When using {@link FileExistsMode#APPEND_NO_FLUSH} you can invoke this method to
	 * selectively flush and close open files. For each open file the supplied
	 * {@link MessageFlushPredicate#shouldFlush(String, long, long, Message)}
	 * method is invoked and if true is returned, the file is flushed.
	 * @param flushPredicate the {@link MessageFlushPredicate}.
	 * @param filterMessage an optional message passed into the predicate.
	 */
	public void flushIfNeeded(MessageFlushPredicate flushPredicate, @Nullable Message<?> filterMessage) {
		doFlush(findFilesToFlush(flushPredicate, filterMessage));
	}

	private Map<String, FileState> findFilesToFlush(MessageFlushPredicate flushPredicate,
			@Nullable Message<?> filterMessage) {

		Map<String, FileState> toRemove = new HashMap<>();
		this.lock.lock();
		try {
			for (Entry<String, FileState> entry : this.fileStates.entrySet()) {
				FileState state = entry.getValue();
				if (!state.closing &&
						flushPredicate.shouldFlush(entry.getKey(), state.firstWrite, state.lastWrite, filterMessage)) {

					state.closing = true;
					toRemove.put(entry.getKey(), state);
				}
			}
		}
		finally {
			this.lock.unlock();
		}
		return toRemove;
	}

	private void clearState(File fileToWriteTo, @Nullable FileState state) {
		if (state != null) {
			this.lock.lock();
			try {
				this.fileStates.remove(fileToWriteTo.getAbsolutePath());
			}
			finally {
				this.lock.unlock();
			}
		}
	}

	private void doFlush(Map<String, FileState> toRemove) {
		boolean interrupted = false;
		for (Entry<String, FileState> entry : toRemove.entrySet()) {
			FileState state = entry.getValue();
			String key = entry.getKey();
			if (!interrupted && state.close()) {
				this.lock.lock();
				try {
					this.fileStates.remove(key, state);
				}
				finally {
					this.lock.unlock();
				}
				FileWritingMessageHandler.this.logger.debug(() -> "Flushed: " + key);
			}
			else { // interrupted (stop); leave it in 'fileStates' to be retried
				interrupted = true;
				state.closing = false;
			}
		}
		if (interrupted) {
			FileWritingMessageHandler.this.logger.debug("Interrupted during flush");
		}
	}

	private static void validateDestinationDirectory(File destinationDirectory, boolean autoCreateDirectory) {
		try {
			if (!destinationDirectory.exists() && autoCreateDirectory) {
				Files.createDirectories(destinationDirectory.toPath());
			}
		}
		catch (IOException ex) {
			throw new IllegalArgumentException(
					"Destination directory [" + destinationDirectory + "] could not be created.", ex);
		}
		Assert.isTrue(destinationDirectory.exists(),
				() -> "Destination directory [" + destinationDirectory + "] does not exist.");
		Assert.isTrue(destinationDirectory.isDirectory(),
				() -> "Destination path [" + destinationDirectory + "] does not point to a directory.");
		Assert.isTrue(Files.isWritable(destinationDirectory.toPath()),
				() -> "Destination directory [" + destinationDirectory + "] is not writable.");
	}

	/**
	 * Retrieve the File instance from the {@link FileHeaders#ORIGINAL_FILE}
	 * header if available. If the value is not a File instance or a String
	 * representation of a file path, this will return {@code null}.
	 */
	private static @Nullable File retrieveOriginalFileFromHeader(Message<?> message) {
		Object value = message.getHeaders().get(FileHeaders.ORIGINAL_FILE);
		if (value instanceof File) {
			return (File) value;
		}
		if (value instanceof String) {
			return new File((String) value);
		}
		return null;
	}

	private static void renameTo(File tempFile, File resultFile) throws IOException {
		Assert.notNull(resultFile, "'resultFile' must not be null");
		Assert.notNull(tempFile, "'tempFile' must not be null");

		if (resultFile.exists()) {
			if (resultFile.setWritable(true, false) && resultFile.delete()) {
				rename(tempFile, resultFile);
			}
			else {
				throw new IOException("Failed to rename file '" + tempFile.getAbsolutePath() +
						"' to '" + resultFile.getAbsolutePath() +
						"' since '" + resultFile.getName() + "' is not writable or can not be deleted");
			}
		}
		else {
			rename(tempFile, resultFile);
		}
	}

	private static void rename(File source, File target) throws IOException {
		Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
	}

	private static final class FileState {

		private final @Nullable BufferedWriter writer;

		private final @Nullable BufferedOutputStream stream;

		private final Lock lock;

		private final long firstWrite = System.currentTimeMillis();

		private volatile long lastWrite;

		private volatile boolean closing;

		FileState(BufferedWriter writer, Lock lock) {
			this.writer = writer;
			this.stream = null;
			this.lock = lock;
		}

		FileState(BufferedOutputStream stream, Lock lock) {
			this.writer = null;
			this.stream = stream;
			this.lock = lock;
		}

		private boolean close() {
			try {
				this.lock.lockInterruptibly();
				try {
					if (this.writer != null) {
						this.writer.close();
					}
					else if (this.stream != null) {
						this.stream.close();
					}
				}
				catch (IOException e) {
					// ignore
				}
				finally {
					this.lock.unlock();
				}
				return true;
			}
			catch (InterruptedException e1) {
				Thread.currentThread().interrupt();
				return false;
			}
		}

	}

	private final class Flusher implements Runnable {

		Flusher() {
		}

		@Override
		public void run() {
			Map<String, FileState> toRemove = new HashMap<>();
			FileWritingMessageHandler.this.lock.lock();
			try {
				long expired = FileWritingMessageHandler.this.flushTask == null ? Long.MAX_VALUE
						: (System.currentTimeMillis() - FileWritingMessageHandler.this.flushInterval);
				for (Entry<String, FileState> entry : FileWritingMessageHandler.this.fileStates.entrySet()) {
					FileState state = entry.getValue();
					if (!state.closing && (state.lastWrite < expired ||
							(!FileWritingMessageHandler.this.flushWhenIdle && state.firstWrite < expired))) {

						state.closing = true;
						toRemove.put(entry.getKey(), state);
					}
				}
			}
			finally {
				FileWritingMessageHandler.this.lock.unlock();
			}
			doFlush(toRemove);
		}

	}

	/**
	 * When using {@link FileExistsMode#APPEND_NO_FLUSH}, an implementation of this
	 * interface is called for each file that has pending data to flush and close when
	 * {@link FileWritingMessageHandler#flushIfNeeded(FlushPredicate)} is invoked.
	 */
	@FunctionalInterface
	public interface FlushPredicate {

		/**
		 * Return true to cause the file to be flushed and closed.
		 * @param fileAbsolutePath the path to the file.
		 * @param firstWrite the time of the first write to a new or previously closed
		 * file.
		 * @param lastWrite the time of the last write -
		 * {@link System#currentTimeMillis()}.
		 * @return true if the file should be flushed and closed.
		 */
		boolean shouldFlush(String fileAbsolutePath, long firstWrite, long lastWrite);

	}

	/**
	 * When using {@link FileExistsMode#APPEND_NO_FLUSH}
	 * an implementation of this interface is called for each file that has pending data
	 * to flush when a trigger message is received.
	 * @see FileWritingMessageHandler#trigger(Message)
	 *
	 */
	@FunctionalInterface
	public interface MessageFlushPredicate {

		/**
		 * Return true to cause the file to be flushed and closed.
		 * @param fileAbsolutePath the path to the file.
		 * @param firstWrite the time of the first write to a new or previously closed
		 * file.
		 * @param lastWrite the time of the last write - {@link System#currentTimeMillis()}.
		 * @param filterMessage an optional message to be used in the decision process.
		 * @return true if the file should be flushed and closed.
		 */
		boolean shouldFlush(String fileAbsolutePath, long firstWrite, long lastWrite,
				@Nullable Message<?> filterMessage);

	}

	/**
	 * Flushes files where the path matches a pattern, regardless of last write time.
	 */
	private static final class DefaultFlushPredicate implements MessageFlushPredicate {

		DefaultFlushPredicate() {
		}

		@Override
		public boolean shouldFlush(String fileAbsolutePath, long firstWrite, long lastWrite,
				@Nullable Message<?> triggerMessage) {

			Pattern pattern = null;
			if (triggerMessage != null) {
				Object payload = triggerMessage.getPayload();
				if (payload instanceof String stringPayload) {
					pattern = Pattern.compile(stringPayload);
				}
				else if (payload instanceof Pattern patternPayload) {
					pattern = patternPayload;
				}
			}

			Assert.notNull(pattern, () -> "Invalid payload type, must be a String or Pattern, but: " + triggerMessage);

			return pattern.matcher(fileAbsolutePath).matches();
		}

	}

}
