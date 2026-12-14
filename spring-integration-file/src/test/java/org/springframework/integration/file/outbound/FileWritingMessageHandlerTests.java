/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.file.outbound;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;

import org.apache.commons.io.output.ByteArrayOutputStream;
import org.apache.commons.logging.Log;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.beans.DirectFieldAccessor;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.expression.Expression;
import org.springframework.integration.channel.NullChannel;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.expression.FunctionExpression;
import org.springframework.integration.file.DefaultFileNameGenerator;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.support.FileExistsMode;
import org.springframework.integration.file.support.FileUtils;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.FileCopyUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Mark Fisher
 * @author Iwein Fuld
 * @author Alex Peters
 * @author Gary Russell
 * @author Tony Falabella
 * @author Gunnar Hillert
 * @author Artem Bilan
 * @author Alen Turkovic
 * @author Glenn Renfro
 * @author Thomas Knall
 * @author Jiwoo Lee
 */
public class FileWritingMessageHandlerTests implements TestApplicationContextAware {

	static final String DEFAULT_ENCODING = "UTF-8";

	static final String SAMPLE_CONTENT = "HelloWorld\näöüß";

	private File sourceFile;

	@TempDir
	File tempDir;

	private File outputDirectory;

	private FileWritingMessageHandler handler;

	@BeforeEach
	void setup() throws IOException {
		outputDirectory = new File(tempDir, "outputDirectory");
		sourceFile = new File(tempDir, "sourceFile");
		FileCopyUtils.copy(SAMPLE_CONTENT.getBytes(DEFAULT_ENCODING),
				new FileOutputStream(sourceFile, false));

		this.handler = new FileWritingMessageHandler(this.outputDirectory);
		this.handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		this.handler.setApplicationContext(new GenericApplicationContext());
		this.handler.afterPropertiesSet();

	}

	@Test
	public void unsupportedType() {
		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> this.handler.handleMessage(new GenericMessage<>(99)));
	}

	@Test
	public void permissions() {
		if (FileUtils.IS_POSIX) {
			FileWritingMessageHandler handler = new FileWritingMessageHandler(mock(Expression.class));
			handler.setChmod(0421);
			Set<PosixFilePermission> permissions = TestUtils.getPropertyValue(handler, "permissions");
			assertThat(permissions).hasSize(3)
					.contains(PosixFilePermission.OWNER_READ,
							PosixFilePermission.GROUP_WRITE,
							PosixFilePermission.OTHERS_EXECUTE);
			handler.setChmod(0600);
			permissions = TestUtils.getPropertyValue(handler, "permissions");
			assertThat(permissions).hasSize(2)
					.contains(PosixFilePermission.OWNER_READ,
							PosixFilePermission.OWNER_WRITE);
			handler.setChmod(0777);
			permissions = TestUtils.getPropertyValue(handler, "permissions");
			assertThat(permissions).hasSize(9);
		}
	}

	@Test
	public void supportedTypeAndPermissions() throws Exception {
		if (FileUtils.IS_POSIX) {
			handler.setChmod(0777);
		}
		handler.setOutputChannel(new NullChannel());
		handler.handleMessage(new GenericMessage<>("test"));
		File[] output = outputDirectory.listFiles();
		assertThat(output).hasSize(1);
		assertThat(output[0]).isNotNull();
		if (FileUtils.IS_POSIX) {
			Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(output[0].toPath());
			assertThat(permissions).hasSize(9);
		}
	}

	@Test
	public void stringPayloadCopiedToNewFile() throws Exception {
		long lastModified = 1234000L;
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT)
				.setHeader(FileHeaders.SET_MODIFIED, lastModified)
				.build();
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.setPreserveTimestamp(true);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertLastModifiedIs(result, lastModified);
	}

	@Test
	public void testFileNameHeader() throws Exception {
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT)
				.setHeader(FileHeaders.FILENAME, "dir1" + File.separator + "dir2/test")
				.build();
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		File destFile = (File) result.getPayload();
		assertThat(destFile.getAbsolutePath()).contains(TestUtils.applySystemFileSeparator("/dir1/dir2/test"));
	}

	@Test
	public void stringPayloadCopiedToNewFileWithNewLines() throws Exception {
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT).build();
		QueueChannel output = new QueueChannel();
		String newLine = System.getProperty("line.separator");
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.setAppendNewLine(true);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIs(result, SAMPLE_CONTENT + newLine);
	}

	@Test
	public void byteArrayPayloadCopiedToNewFile() throws Exception {
		Message<?> message = MessageBuilder.withPayload(
				SAMPLE_CONTENT.getBytes(DEFAULT_ENCODING)).build();
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
	}

	@Test
	public void byteArrayPayloadCopiedToNewFileWithNewLines() throws Exception {
		Message<?> message = MessageBuilder.withPayload(
				SAMPLE_CONTENT.getBytes(DEFAULT_ENCODING)).build();
		QueueChannel output = new QueueChannel();
		String newLine = System.getProperty("line.separator");
		handler.setOutputChannel(output);
		handler.setAppendNewLine(true);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIs(result, SAMPLE_CONTENT + newLine);
	}

	@Test
	public void filePayloadCopiedToNewFile() throws Exception {
		Message<?> message = MessageBuilder.withPayload(sourceFile).build();
		long lastModified = 12345000L;
		sourceFile.setLastModified(lastModified);
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		handler.setPreserveTimestamp(true);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertLastModifiedIs(result, lastModified);
	}

	@Test
	public void filePayloadCopiedToNewFileWithNewLines() throws Exception {
		Message<?> message = MessageBuilder.withPayload(sourceFile).build();
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		handler.setAppendNewLine(true);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIs(result, SAMPLE_CONTENT + System.lineSeparator());
	}

	@Test
	public void inputStreamPayloadCopiedToNewFile() throws Exception {
		InputStream is = new FileInputStream(sourceFile);
		Message<?> message = MessageBuilder.withPayload(is).build();
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
	}

	@Test
	public void inputStreamPayloadCopiedToNewFileWithNewLines() throws Exception {
		InputStream is = new FileInputStream(sourceFile);
		Message<?> message = MessageBuilder.withPayload(is).build();
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		handler.setAppendNewLine(true);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIs(result, SAMPLE_CONTENT + System.lineSeparator());
	}

	@Test
	@Disabled("INT-3289: doesn't fail on all OS")
	public void testCreateDirFail() {
		File dir = new File("/test");
		FileWritingMessageHandler handler = new FileWritingMessageHandler(dir);
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		assertThatIllegalArgumentException()
				.isThrownBy(handler::afterPropertiesSet)
				.withMessageContaining("[/test] could not be created");
	}

	@Test
	public void deleteFilesFalseByDefault() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		Message<?> message = MessageBuilder.withPayload(sourceFile).build();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).exists();
	}

	@Test
	public void deleteFilesTrueWithFilePayload() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);
		Message<?> message = MessageBuilder.withPayload(sourceFile).build();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	public void deleteFilesWithChmod() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);
		handler.setChmod(0400);
		Message<?> message = MessageBuilder.withPayload(sourceFile).build();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		File resultFile = messageToFile(result);
		Set<PosixFilePermission> posixFilePermissions = Files.getPosixFilePermissions(resultFile.toPath());
		assertThat(posixFilePermissions).containsOnly(PosixFilePermission.OWNER_READ);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void deleteSourceFileWithStringPayloadAndFileInstanceHeader() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT)
				.setHeader(FileHeaders.ORIGINAL_FILE, sourceFile)
				.build();
		assertThat(sourceFile.exists()).isTrue();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void deleteSourceFileWithStringPayloadAndFilePathHeader() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT)
				.setHeader(FileHeaders.ORIGINAL_FILE, sourceFile.getAbsolutePath())
				.build();
		assertThat(sourceFile.exists()).isTrue();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void deleteSourceFileWithByteArrayPayloadAndFileInstanceHeader() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);
		Message<?> message = MessageBuilder.withPayload(
						SAMPLE_CONTENT.getBytes(DEFAULT_ENCODING))
				.setHeader(FileHeaders.ORIGINAL_FILE, sourceFile)
				.build();
		assertThat(sourceFile).exists();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void deleteSourceFileWithByteArrayPayloadAndFilePathHeader() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);
		Message<?> message = MessageBuilder.withPayload(
						SAMPLE_CONTENT.getBytes(DEFAULT_ENCODING))
				.setHeader(FileHeaders.ORIGINAL_FILE, sourceFile.getAbsolutePath())
				.build();
		assertThat(sourceFile).exists();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void deleteSourceFileWithInputStreamPayloadAndFileInstanceHeader() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);

		InputStream is = new FileInputStream(sourceFile);

		Message<?> message = MessageBuilder.withPayload(is)
				.setHeader(FileHeaders.ORIGINAL_FILE, sourceFile)
				.build();
		assertThat(sourceFile).exists();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void deleteSourceFileWithInputStreamPayloadAndFilePathHeader() throws Exception {
		QueueChannel output = new QueueChannel();
		handler.setCharset(DEFAULT_ENCODING);
		handler.setDeleteSourceFiles(true);
		handler.setOutputChannel(output);

		InputStream is = new FileInputStream(sourceFile);

		Message<?> message = MessageBuilder.withPayload(is)
				.setHeader(FileHeaders.ORIGINAL_FILE, sourceFile.getAbsolutePath())
				.build();
		assertThat(sourceFile).exists();
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIsMatching(result);
		assertThat(sourceFile).doesNotExist();
	}

	@Test
	public void customFileNameGenerator() {
		final String anyFilename = "fooBar.test";
		QueueChannel output = new QueueChannel();
		handler.setOutputChannel(output);
		handler.setFileNameGenerator(message -> anyFilename);
		Message<?> message = MessageBuilder.withPayload("test").build();
		handler.handleMessage(message);
		File result = (File) output.receive(0).getPayload();
		assertThat(result.getName()).isEqualTo(anyFilename);
	}

	@Test
	public void existingFileIgnored() throws Exception {
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT).build();
		QueueChannel output = new QueueChannel();
		File outFile = new File(tempDir, "/outputDirectory/" + message.getHeaders().getId().toString() + ".msg");
		FileCopyUtils.copy("foo".getBytes(), new FileOutputStream(outFile));
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.setFileExistsMode(FileExistsMode.IGNORE);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIs(result, "foo");
	}

	@Test
	public void existingWritingFileIgnored() throws Exception {
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT).build();
		QueueChannel output = new QueueChannel();
		File outFile =
				new File(tempDir, "/outputDirectory/" + message.getHeaders().getId().toString() + ".msg.writing");
		FileCopyUtils.copy("foo".getBytes(), new FileOutputStream(outFile));
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.setFileExistsMode(FileExistsMode.IGNORE);
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		File destFile = (File) result.getPayload();
		assertThat(sourceFile).isNotSameAs(destFile);
		assertThat(destFile).doesNotExist();
		assertThat(outFile).exists();
	}

	@Test
	public void existingWritingFileNotIgnoredIfEmptySuffix() throws Exception {
		Message<?> message = MessageBuilder.withPayload(SAMPLE_CONTENT).build();
		QueueChannel output = new QueueChannel();
		File outFile =
				new File(tempDir, "/outputDirectory/" + message.getHeaders().getId().toString() + ".msg.writing");
		FileCopyUtils.copy("test".getBytes(), new FileOutputStream(outFile));
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.setFileExistsMode(FileExistsMode.IGNORE);
		handler.setTemporaryFileSuffix("");
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		File destFile = (File) result.getPayload();
		assertThat(sourceFile).isNotSameAs(destFile);
		assertFileContentIsMatching(result);
		assertThat(outFile).exists();
		assertFileContentIs(outFile, "test");
	}

	@Test
	public void noFlushAppend() throws Exception {
		File tempFolder = new File(tempDir, UUID.randomUUID().toString());
		FileWritingMessageHandler handler = new FileWritingMessageHandler(tempFolder);
		handler.setFileExistsMode(FileExistsMode.APPEND_NO_FLUSH);
		handler.setFileNameGenerator(message -> "test.txt");
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.afterPropertiesSet();
		handler.setTaskScheduler(taskScheduler);
		handler.setOutputChannel(new NullChannel());
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.setFlushInterval(30000);
		handler.afterPropertiesSet();
		handler.start();
		File file = new File(tempFolder, "test.txt");
		handler.handleMessage(new GenericMessage<>("foo"));
		handler.handleMessage(new GenericMessage<>("bar"));
		handler.handleMessage(new GenericMessage<>("baz"));
		handler.handleMessage(new GenericMessage<>("qux".getBytes())); // change of payload type forces flush
		assertThat(file).size().isGreaterThanOrEqualTo(9L);
		handler.stop(); // forces flush
		assertThat(file).hasSize(12);
		handler.setFlushInterval(100);
		handler.start();
		handler.handleMessage(new GenericMessage<InputStream>(new ByteArrayInputStream("fiz".getBytes())));
		int n = 0;
		while (n++ < 100 && file.length() < 15) {
			Thread.sleep(100);
		}
		assertThat(file).hasSize(15);
		handler.handleMessage(new GenericMessage<InputStream>(new ByteArrayInputStream("buz".getBytes())));
		handler.trigger(new GenericMessage<>(Matcher.quoteReplacement(file.getAbsolutePath())));
		assertThat(file).hasSize(18);
		assertThat(TestUtils.<Map<?, ?>>getPropertyValue(handler, "fileStates")).isEmpty();

		handler.setFlushInterval(30000);
		final AtomicBoolean called = new AtomicBoolean();
		handler.setFlushPredicate((fileAbsolutePath, firstWrite, lastWrite, triggerMessage) -> {
			called.set(true);
			return true;
		});
		handler.handleMessage(new GenericMessage<InputStream>(new ByteArrayInputStream("box".getBytes())));
		handler.trigger(new GenericMessage<>("foo"));
		assertThat(file).hasSize(21);
		assertThat(called.get()).isTrue();

		handler.handleMessage(new GenericMessage<InputStream>(new ByteArrayInputStream("bux".getBytes())));
		called.set(false);
		handler.flushIfNeeded((fileAbsolutePath, firstWrite, lastWrite) -> {
			called.set(true);
			return true;
		});
		assertThat(file).hasSize(24);
		assertThat(called.get()).isTrue();

		handler.stop();
		Log logger = spy(TestUtils.<Log>getPropertyValue(handler, "logger.log"));
		new DirectFieldAccessor(handler).setPropertyValue("logger.log", logger);
		when(logger.isDebugEnabled()).thenReturn(true);
		final AtomicInteger flushes = new AtomicInteger();
		doAnswer(i -> {
			if (i.getArgument(0).toString().startsWith("Flushed:")) {
				flushes.incrementAndGet();
			}
			return null;
		}).when(logger).debug(any());
		handler.setFlushInterval(50);
		handler.setFlushWhenIdle(false);
		handler.start();
		for (int i = 0; i < 40; i++) {
			handler.handleMessage(new GenericMessage<>("foo"));
			Thread.sleep(5);
		}
		assertThat(flushes.get()).isGreaterThanOrEqualTo(2);
		handler.stop();
		taskScheduler.destroy();
	}

	@Test
	public void lockForFlush() throws Exception {
		File tempFolder = new File(tempDir, UUID.randomUUID().toString());
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		final BufferedOutputStream out = spy(new BufferedOutputStream(baos));
		FileWritingMessageHandler handler = new FileWritingMessageHandler(tempFolder) {

			@Override
			protected BufferedOutputStream createOutputStream(File fileToWriteTo, boolean append) {
				return out;
			}

		};
		handler.setFileExistsMode(FileExistsMode.APPEND_NO_FLUSH);
		handler.setFileNameGenerator(message -> "foo.txt");
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.afterPropertiesSet();
		handler.setTaskScheduler(taskScheduler);
		handler.setOutputChannel(new NullChannel());
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.setFlushInterval(10);
		handler.setFlushWhenIdle(false);
		handler.afterPropertiesSet();
		handler.start();

		final AtomicBoolean writing = new AtomicBoolean();
		final AtomicBoolean closeWhileWriting = new AtomicBoolean();
		willAnswer(i -> {
			writing.set(true);
			Thread.sleep(500);
			writing.set(false);
			return null;
		}).given(out).write(any(byte[].class), anyInt(), anyInt());
		willAnswer(i -> {
			closeWhileWriting.compareAndSet(false, writing.get());
			return null;
		}).given(out).close();
		handler.handleMessage(new GenericMessage<>("foo".getBytes()));
		verify(out).write(any(byte[].class), anyInt(), anyInt());
		assertThat(closeWhileWriting.get()).isFalse();
		handler.stop();
		taskScheduler.destroy();
	}

	@Test
	public void fileStateNotRemovedUntilActuallyClosed() throws Exception {
		File tempFolder = new File(tempDir, UUID.randomUUID().toString());
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		BufferedOutputStream out = spy(new BufferedOutputStream(baos));
		FileWritingMessageHandler handler = new FileWritingMessageHandler(tempFolder) {

			@Override
			protected BufferedOutputStream createOutputStream(File fileToWriteTo, boolean append) {
				return out;
			}

		};
		handler.setFileExistsMode(FileExistsMode.APPEND_NO_FLUSH);
		handler.setFileNameGenerator(message -> "foo.txt");
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.afterPropertiesSet();
		handler.setTaskScheduler(taskScheduler);
		handler.setOutputChannel(new NullChannel());
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.setFlushInterval(30000);
		handler.afterPropertiesSet();
		handler.start();

		handler.handleMessage(new GenericMessage<>("foo".getBytes()));

		CountDownLatch closing = new CountDownLatch(1);
		CountDownLatch proceedClose = new CountDownLatch(1);
		willAnswer(invocation -> {
			closing.countDown();
			proceedClose.await(5, TimeUnit.SECONDS);
			return null;
		}).given(out).close();

		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<?> flush = executor.submit(() -> handler.flushIfNeeded((path, first, last) -> true));

			assertThat(closing.await(5, TimeUnit.SECONDS)).isTrue();
			// The close() is in progress (blocked); the file must still be tracked as open
			// so that a concurrent stop() does not consider the handler fully flushed.
			assertThat((Map<?, ?>) TestUtils.getPropertyValue(handler, "fileStates")).hasSize(1);

			proceedClose.countDown();
			flush.get(5, TimeUnit.SECONDS);

			assertThat((Map<?, ?>) TestUtils.getPropertyValue(handler, "fileStates")).isEmpty();
			verify(out).close();
		}
		finally {
			executor.shutdownNow();
			handler.stop();
			taskScheduler.destroy();
		}
	}

	@Test
	public void replaceIfDifferent() throws IOException {
		QueueChannel output = new QueueChannel();
		this.handler.setOutputChannel(output);
		this.handler.setPreserveTimestamp(true);
		this.handler.setFileExistsMode(FileExistsMode.REPLACE_IF_MODIFIED);
		this.handler.handleMessage(MessageBuilder.withPayload("foo")
				.setHeader(FileHeaders.FILENAME, "replaceIfDifferent.txt")
				.setHeader(FileHeaders.SET_MODIFIED, 42_000_000)
				.build());
		Message<?> result = output.receive(0);
		assertFileContentIs(result, "foo");
		assertLastModifiedIs(result, 42_000_000);
		this.handler.handleMessage(MessageBuilder.withPayload("bar")
				.setHeader(FileHeaders.FILENAME, "replaceIfDifferent.txt")
				.setHeader(FileHeaders.SET_MODIFIED, 42_000_000)
				.build());
		result = output.receive(0);
		assertFileContentIs(result, "foo"); // no overwrite - timestamp same
		assertLastModifiedIs(result, 42_000_000);
		this.handler.handleMessage(MessageBuilder.withPayload("bar")
				.setHeader(FileHeaders.FILENAME, "replaceIfDifferent.txt")
				.setHeader(FileHeaders.SET_MODIFIED, 43_000_000)
				.build());
		result = output.receive(0);
		assertFileContentIs(result, "bar");
		assertLastModifiedIs(result, 43_000_000);
	}

	@Test
	public void replaceIfDifferentFile() throws IOException {
		File file = new File(this.tempDir, "foo.txt");
		FileCopyUtils.copy("foo".getBytes(), new FileOutputStream(file));
		file.setLastModified(42_000_000);
		QueueChannel output = new QueueChannel();
		this.handler.setOutputChannel(output);
		this.handler.setPreserveTimestamp(true);
		this.handler.setFileExistsMode(FileExistsMode.REPLACE_IF_MODIFIED);
		this.handler.handleMessage(MessageBuilder.withPayload(file).build());
		Message<?> result = output.receive(0);
		assertFileContentIs(result, "foo");
		assertLastModifiedIs(result, 42_000_000);
		FileCopyUtils.copy("bar".getBytes(), new FileOutputStream(file));
		file.setLastModified(42_000_000);
		this.handler.handleMessage(MessageBuilder.withPayload(file).build());
		result = output.receive(0);
		assertFileContentIs(result, "foo"); // no overwrite - timestamp same
		assertLastModifiedIs(result, 42_000_000);
		file.setLastModified(43_000_000);
		this.handler.handleMessage(MessageBuilder.withPayload(file).build());
		result = output.receive(0);
		assertFileContentIs(result, "bar");
		assertLastModifiedIs(result, 43_000_000);
	}

	@Test
	public void renameWhenTargetExists() throws IOException {
		this.outputDirectory.mkdirs();
		File existing = new File(this.outputDirectory, "rename.txt");
		FileCopyUtils.copy("old".getBytes(DEFAULT_ENCODING), new FileOutputStream(existing));
		QueueChannel output = new QueueChannel();
		this.handler.setOutputChannel(output);
		this.handler.setFileExistsMode(FileExistsMode.RENAME);

		this.handler.handleMessage(MessageBuilder.withPayload("new")
				.setHeader(FileHeaders.FILENAME, "rename.txt")
				.build());

		Message<?> result = output.receive(0);
		assertThat(result).isNotNull();
		File written = (File) result.getPayload();
		assertThat(written.getName()).matches("rename\\.txt\\.\\d+");
		assertThat(written).hasContent("new");
		assertThat(existing).hasContent("old");
		assertThat(this.outputDirectory.listFiles()).hasSize(2);
	}

	@Test
	public void renameWhenTargetDoesNotExist() throws IOException {
		this.outputDirectory.mkdirs();
		QueueChannel output = new QueueChannel();
		this.handler.setOutputChannel(output);
		this.handler.setFileExistsMode(FileExistsMode.RENAME);

		this.handler.handleMessage(MessageBuilder.withPayload("new")
				.setHeader(FileHeaders.FILENAME, "rename.txt")
				.build());

		Message<?> result = output.receive(0);
		assertThat(result).isNotNull();
		File written = (File) result.getPayload();
		assertThat(written.getName()).isEqualTo("rename.txt");
		assertThat(written).hasContent("new");
		assertThat(this.outputDirectory.listFiles()).hasSize(1);
	}

	@Test
	public void newFileCallback() throws Exception {
		long lastModified = 1234000L;
		Message<?> message = MessageBuilder.withPayload("bar")
				.setHeader(FileHeaders.SET_MODIFIED, lastModified)
				.build();
		QueueChannel output = new QueueChannel();
		handler.setFileExistsMode(FileExistsMode.APPEND);
		handler.setCharset(DEFAULT_ENCODING);
		handler.setOutputChannel(output);
		handler.setPreserveTimestamp(true);
		handler.setNewFileCallback((file, msg) -> {
			try {
				FileCopyUtils.copy(("foo" + System.lineSeparator()).getBytes(DEFAULT_ENCODING),
						new FileOutputStream(file, false));
			}
			catch (IOException e) {
				fail("unexpected copy exception");
			}
		});
		handler.handleMessage(message);
		Message<?> result = output.receive(0);
		assertFileContentIs(result, "foo" + System.lineSeparator() + "bar");
		assertLastModifiedIs(result, lastModified);
		handler.handleRequestMessage(message);
		assertFileContentIs(result, "foo" + System.lineSeparator() + "barbar");
	}

	@Test
	public void checkPathThrowsOnDirectoryTraversal() {
		Message<?> message = MessageBuilder.withPayload("testdata").build();
		DefaultFileNameGenerator fileNameGenerator = new DefaultFileNameGenerator();
		fileNameGenerator.setExpression("'base/../../../escaped.txt'");
		handler.setFileNameGenerator(fileNameGenerator);
		handler.setBeanFactory(mock());

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> handler.handleMessage(message))
				.withStackTraceContaining("trying to leave the target output directory")
				.withRootCauseInstanceOf(InvalidPathException.class);
	}

	@Test
	public void concurrentWritesToSameNewDestinationDirectory() throws Exception {
		FileWritingMessageHandler handler = new FileWritingMessageHandler(
				new FunctionExpression<Message<?>>((message) -> message.getHeaders().get("directory")));
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.setExpectReply(false);
		handler.afterPropertiesSet();

		int concurrency = 8;
		ExecutorService executorService = Executors.newFixedThreadPool(concurrency);
		try {
			for (int round = 0; round < 50; round++) {
				File directory = new File(this.tempDir, "destination-" + round);
				CountDownLatch writesDone = new CountDownLatch(concurrency);
				for (int i = 0; i < concurrency; i++) {
					Message<String> message = MessageBuilder.withPayload("test data")
							.setHeader("directory", directory.getAbsolutePath())
							.setHeader(FileHeaders.FILENAME, "file-" + i + ".txt")
							.build();
					executorService.execute(() -> {
						handler.handleMessage(message);
						writesDone.countDown();
					});
				}
				assertThat(writesDone.await(10, TimeUnit.SECONDS)).isTrue();
				for (int i = 0; i < concurrency; i++) {
					assertThat(new File(directory, "file-" + i + ".txt")).exists();
				}
			}
		}
		finally {
			executorService.shutdownNow();
		}
	}

	void assertFileContentIsMatching(Message<?> result) throws IOException {
		assertFileContentIs(result, SAMPLE_CONTENT);
	}

	void assertFileContentIs(Message<?> result, String expected) throws IOException {
		assertFileContentIs(messageToFile(result), expected);
	}

	void assertLastModifiedIs(Message<?> result, long expected) {
		assertThat(messageToFile(result).lastModified()).isEqualTo(expected);
	}

	void assertFileContentIs(File destFile, String expected) throws IOException {
		assertThat(sourceFile).isNotSameAs(destFile);
		assertThat(destFile.exists()).isTrue();
		byte[] destFileContent = FileCopyUtils.copyToByteArray(destFile);
		assertThat(new String(destFileContent, DEFAULT_ENCODING)).isEqualTo(expected);
	}

	protected File messageToFile(Message<?> result) {
		assertThat(result).isNotNull();
		assertThat(result.getPayload()).isInstanceOf(File.class);
		return (File) result.getPayload();
	}

	@Test
	void closeFailureIsReportedAndTheFileIsNotPromoted() throws Exception {
		File out = new File(this.tempDir, "out");
		// A writer whose close() fails the way a full disk does: the buffered content
		// never reaches the file and the IOException surfaces from close().
		FileWritingMessageHandler handler = new FileWritingMessageHandler(out) {

			@Override
			protected BufferedWriter createWriter(File fileToWriteTo, boolean append)
					throws FileNotFoundException {

				Writer target;
				try {
					target = new FileWriter(fileToWriteTo, append);
				}
				catch (IOException ex) {
					throw new FileNotFoundException(ex.getMessage());
				}
				return new BufferedWriter(target) {

					@Override
					public void close() throws IOException {
						target.close();
						throw new IOException("No space left on device");
					}

				};
			}

		};
		handler.setFileNameGenerator(message -> "payload.txt");
		handler.setOutputChannel(new NullChannel());
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.setApplicationContext(new GenericApplicationContext());
		handler.afterPropertiesSet();

		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> handler.handleMessage(new GenericMessage<>("important payload")))
				.withStackTraceContaining("java.io.IOException: No space left on device");

		assertThat(new File(out, "payload.txt")).doesNotExist();
	}

}
