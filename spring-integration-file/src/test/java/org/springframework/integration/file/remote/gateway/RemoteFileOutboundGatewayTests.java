/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.file.remote.gateway;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.expression.common.LiteralExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.filters.AbstractSimplePatternFileListFilter;
import org.springframework.integration.file.remote.AbstractFileInfo;
import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.integration.file.remote.handler.FileTransferringMessageHandler;
import org.springframework.integration.file.remote.session.Session;
import org.springframework.integration.file.remote.session.SessionFactory;
import org.springframework.integration.file.support.FileExistsMode;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatException;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Gary Russell
 * @author Liu Jiong
 * @author Artem Bilan
 * @author Jooyoung Pyoung
 * @author Glenn Renfro
 *
 * @since 2.1
 */
@SuppressWarnings("rawtypes")
public class RemoteFileOutboundGatewayTests implements TestApplicationContextAware {

	private static final SpelExpressionParser PARSER = new SpelExpressionParser();

	private final String tmpDir = System.getProperty("java.io.tmpdir");

	@TempDir
	public static File tempFolder;

	@Test
	public void testBad() {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new TestRemoteFileOutboundGateway(sessionFactory, "bad", "payload"));
	}

	@Test
	public void testBadFilterGet() {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setFilter(new TestPatternFilter(""));

		assertThatIllegalArgumentException()
				.isThrownBy(gw::afterPropertiesSet)
				.withMessageStartingWith("Filters are not supported");
	}

	@Test
	public void testBadFilterRm() {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "rm", "payload");
		gw.setFilter(new TestPatternFilter(""));

		assertThatIllegalArgumentException()
				.isThrownBy(gw::afterPropertiesSet)
				.withMessageStartingWith("Filters are not supported");
	}

	@Test
	public void testLs() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/x/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<TestLsEntry>> out = (MessageBuilder<List<TestLsEntry>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/x"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(2);
		assertThat(out.getPayload().get(0)).isSameAs(files[1]); // sort by default
		assertThat(out.getPayload().get(1)).isSameAs(files[0]);
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/x/");
	}

	@Test
	public void testMGetWild() {
		testMGetWildGuts("f1", "f2");
	}

	@Test
	public void testMGetWildFullPath() {
		testMGetWildGuts("testremote/f1", "testremote/f2");
	}

	private void testMGetWildGuts(final String path1, final String path2) {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mget", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.afterPropertiesSet();
		new File(this.tmpDir + "/f1").delete();
		new File(this.tmpDir + "/f2").delete();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			int n;

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				if (n++ == 0) {
					assertThat(source).isEqualTo("testremote/f1");
				}
				else {
					assertThat(source).isEqualTo("testremote/f2");
				}
				outputStream.write("testData".getBytes());
			}

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry(path1.replaceFirst("testremote/", ""), 123, false, false, 1234, "-r--r--r--"),
						new TestLsEntry(path2.replaceFirst("testremote/", ""), 123, false, false, 1234,
								"-r--r--r--")};
			}

		});
		@SuppressWarnings("unchecked")
		MessageBuilder<List<File>> out = (MessageBuilder<List<File>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/*"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(2);
		assertThat(out.getPayload().get(0).getName()).isEqualTo("f1");
		assertThat(out.getPayload().get(1).getName()).isEqualTo("f2");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/");
	}

	@Test
	public void testMGetSingle() {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mget", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.afterPropertiesSet();
		new File(this.tmpDir + "/f1").delete();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				outputStream.write("testData".getBytes());
			}

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {new TestLsEntry("f1", 123, false, false, 1234, "-r--r--r--")};
			}

		});
		@SuppressWarnings("unchecked")
		MessageBuilder<List<File>> out = (MessageBuilder<List<File>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/f1"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(1);
		assertThat(out.getPayload().get(0).getName()).isEqualTo("f1");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/");
	}

	@Test
	public void testMGetEmpty() {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mget", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.setOptions("   -x   ");
		gw.afterPropertiesSet();
		new File(this.tmpDir + "/f1").delete();
		new File(this.tmpDir + "/f2").delete();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				outputStream.write("testData".getBytes());
			}

		});

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("testremote/*")));
	}

	@Test
	public void testMove() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mv", "payload");
		gw.afterPropertiesSet();
		Session<?> session = mock(Session.class);
		final AtomicReference<String> args = new AtomicReference<>();
		doAnswer(invocation -> {
			Object[] arguments = invocation.getArguments();
			args.set((String) arguments[0] + arguments[1]);
			return null;
		}).when(session).rename(anyString(), anyString());
		when(sessionFactory.getSession()).thenReturn(session);
		Message<String> requestMessage = MessageBuilder.withPayload("foo")
				.setHeader(FileHeaders.RENAME_TO, "bar")
				.build();
		MessageBuilder<?> out = (MessageBuilder<?>) gw.handleRequestMessage(requestMessage);
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_FILE)).isEqualTo("foo");
		assertThat(args.get()).isEqualTo("foobar");
		assertThat(out.getPayload()).isEqualTo(Boolean.TRUE);
	}

	@Test
	public void testMoveWithExpression() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mv", "payload");
		gw.setRenameExpression(PARSER.parseExpression("payload.substring(1)"));
		gw.afterPropertiesSet();
		Session<?> session = mock(Session.class);
		final AtomicReference<String> args = new AtomicReference<>();
		doAnswer(invocation -> {
			Object[] arguments = invocation.getArguments();
			args.set((String) arguments[0] + arguments[1]);
			return null;
		}).when(session).rename(anyString(), anyString());
		when(sessionFactory.getSession()).thenReturn(session);
		MessageBuilder<?> out = (MessageBuilder<?>) gw.handleRequestMessage(new GenericMessage<>("foo"));
		assertThat(out.getHeaders().get(FileHeaders.RENAME_TO)).isEqualTo("oo");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_FILE)).isEqualTo("foo");
		assertThat(args.get()).isEqualTo("foooo");
		assertThat(out.getPayload()).isEqualTo(Boolean.TRUE);
	}

	@Test
	public void testMoveWithMkDirs() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mv", "payload");
		gw.setRenameExpression(PARSER.parseExpression("'foo/bar/baz'"));
		gw.afterPropertiesSet();
		Session<?> session = mock(Session.class);
		final AtomicReference<String> args = new AtomicReference<>();
		doAnswer(invocation -> {
			Object[] arguments = invocation.getArguments();
			args.set((String) arguments[0] + arguments[1]);
			return null;
		}).when(session).rename(anyString(), anyString());
		final List<String> madeDirs = new ArrayList<>();
		doAnswer(invocation -> {
			madeDirs.add(invocation.getArgument(0));
			return true;
		}).when(session).mkdir(anyString());
		when(sessionFactory.getSession()).thenReturn(session);
		Message<String> requestMessage = MessageBuilder.withPayload("foo")
				.setHeader(FileHeaders.RENAME_TO, "bar")
				.build();
		MessageBuilder<?> out = (MessageBuilder<?>) gw.handleRequestMessage(requestMessage);
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_FILE)).isEqualTo("foo");
		assertThat(args.get()).isEqualTo("foofoo/bar/baz");
		assertThat(out.getPayload()).isEqualTo(Boolean.TRUE);
		assertThat(madeDirs.size()).isEqualTo(2);
		assertThat(madeDirs.get(0)).isEqualTo("foo");
		assertThat(madeDirs.get(1)).isEqualTo("foo/bar");
	}

	public TestLsEntry[] fileList() {
		TestLsEntry[] files = new TestLsEntry[6];
		files[0] = new TestLsEntry("f2", 123, false, false, 1234, "-r--r--r--");
		files[1] = new TestLsEntry("f1", 1234, false, false, 12345, "-rw-r--r--");
		files[2] = new TestLsEntry("f3", 12345, true, false, 123456, "drw-r--r--");
		files[3] = new TestLsEntry("f4", 12346, false, true, 1234567, "lrw-r--r--");
		files[4] = new TestLsEntry(".f5", 12347, false, false, 12345678, "-rw-r--r--");
		files[5] = new TestLsEntry(".f6", 12347, true, false, 123456789, "drw-r--r--");
		return files;
	}

	@Test
	public void testLs_f() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-f");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/x/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<TestLsEntry>> out = (MessageBuilder<List<TestLsEntry>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/x"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(2);
		assertThat(out.getPayload().get(0)).isSameAs(files[0]);
		assertThat(out.getPayload().get(1)).isSameAs(files[1]);
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/x/");
	}

	@Test
	void lsRecursiveFailsBeyondDefaultMaxDepth() throws IOException {
		TestRemoteFileOutboundGateway gw =
				recursiveGateway("ls", 2 * AbstractRemoteFileOutboundGateway.DEFAULT_MAX_RECURSION_DEPTH);

		assertThatException()
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("testremote/x")))
				.extracting(NestedExceptionUtils::getMostSpecificCause,
						InstanceOfAssertFactories.throwable(IllegalStateException.class))
				.hasMessage("Maximum recursion depth of 100 exceeded at 'testremote/x/" + "d/".repeat(101) + "'");
	}

	@Test
	void lsRecursiveFailsBeyondConfiguredMaxDepth() throws IOException {
		TestRemoteFileOutboundGateway gw = recursiveGateway("ls", 200, gateway -> gateway.setMaxRecursionDepth(2));

		assertThatException()
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("testremote/x")))
				.extracting(NestedExceptionUtils::getMostSpecificCause,
						InstanceOfAssertFactories.throwable(IllegalStateException.class))
				.hasMessage("Maximum recursion depth of 2 exceeded at 'testremote/x/d/d/d/'");
	}

	@Test
	@SuppressWarnings("unchecked")
	void lsRecursiveListsTreeExactlyAtMaxDepth() throws IOException {
		TestRemoteFileOutboundGateway gw = recursiveGateway("ls", 2, gateway -> gateway.setMaxRecursionDepth(2));

		MessageBuilder<List<TestLsEntry>> out =
				(MessageBuilder<List<TestLsEntry>>) gw.handleRequestMessage(new GenericMessage<>("testremote/x"));

		assertThat(out).isNotNull();
		assertThat(out.getPayload())
				.extracting(TestLsEntry::getFilename)
				.containsExactly("d/d/f", "d/f", "f");
	}

	@Test
	void mgetRecursiveFailsBeyondConfiguredMaxDepth() throws IOException {
		TestRemoteFileOutboundGateway gw = recursiveGateway("mget", 200, gateway -> {
			gateway.setLocalDirectory(tempFolder);
			gateway.setMaxRecursionDepth(2);
		});

		assertThatException()
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("testremote/x/*")))
				.extracting(NestedExceptionUtils::getMostSpecificCause,
						InstanceOfAssertFactories.throwable(IllegalStateException.class))
				.hasMessageContaining("Maximum recursion depth of 2 exceeded");
	}

	@Test
	void maxRecursionDepthMustBePositive() {
		SessionFactory<TestLsEntry> sessionFactory = mock();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");

		assertThatIllegalArgumentException().isThrownBy(() -> gw.setMaxRecursionDepth(0));
	}

	private static TestRemoteFileOutboundGateway recursiveGateway(String command, int serverStopDepth)
			throws IOException {

		return recursiveGateway(command, serverStopDepth, gateway -> { });
	}

	/**
	 * Create a gateway with the {@code -R} option against {@link #endlessDirectoryServer(int)}.
	 * The {@code configurer} applies additional settings before {@code afterPropertiesSet()}.
	 */
	private static TestRemoteFileOutboundGateway recursiveGateway(String command, int serverStopDepth,
			Consumer<TestRemoteFileOutboundGateway> configurer) throws IOException {

		TestRemoteFileOutboundGateway gateway =
				new TestRemoteFileOutboundGateway(endlessDirectoryServer(serverStopDepth), command, "payload");
		gateway.setOptions("-R");
		configurer.accept(gateway);
		gateway.afterPropertiesSet();
		return gateway;
	}

	/**
	 * Simulate a remote server which reports a file {@code f} on every directory level
	 * and a subdirectory {@code d} until {@code stopDepth} is reached.
	 */
	private static SessionFactory<TestLsEntry> endlessDirectoryServer(int stopDepth) throws IOException {
		Session<TestLsEntry> session = mock();
		when(session.list(anyString())).thenAnswer(invocation -> {
			String path = invocation.getArgument(0);
			int depth = (path.length() - path.replace("d/", "").length()) / 2;
			TestLsEntry file = new TestLsEntry("f", 1, false, false, 1, "-rw-r--r--");
			return depth < stopDepth
					? new TestLsEntry[] {file, new TestLsEntry("d", 0, true, false, 1, "drw-r--r--")}
					: new TestLsEntry[] {file};
		});
		SessionFactory<TestLsEntry> sessionFactory = mock();
		when(sessionFactory.getSession()).thenReturn(session);
		return sessionFactory;
	}

	public TestLsEntry[] level1List() {
		return new TestLsEntry[] {
				new TestLsEntry("f1", 123, false, false, 1234, "-r--r--r--"),
				new TestLsEntry("d1", 0, true, false, 12345, "drw-r--r--"),
				new TestLsEntry("f2", 12345, false, false, 123456, "-rw-r--r--")
		};
	}

	public TestLsEntry[] level2List() {
		return new TestLsEntry[] {
				new TestLsEntry("d2", 0, true, false, 12345, "drw-r--r--"),
				new TestLsEntry("f3", 12345, false, false, 123456, "-rw-r--r--")
		};
	}

	public TestLsEntry[] level3List() {
		return new TestLsEntry[] {
				new TestLsEntry("f4", 12345, false, false, 123456, "-rw-r--r--")
		};
	}

	@Test
	public void testLs_f_R() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-f -R");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] level1 = level1List();
		TestLsEntry[] level2 = level2List();
		TestLsEntry[] level3 = level3List();
		when(session.list("testremote/x/")).thenReturn(level1);
		when(session.list("testremote/x/d1/")).thenReturn(level2);
		when(session.list("testremote/x/d1/d2/")).thenReturn(level3);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<TestLsEntry>> out = (MessageBuilder<List<TestLsEntry>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/x"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(4);
		assertThat(out.getPayload().get(0).getFilename()).isEqualTo("f1");
		assertThat(out.getPayload().get(1).getFilename()).isEqualTo("d1/d2/f4");
		assertThat(out.getPayload().get(2).getFilename()).isEqualTo("d1/f3");
		assertThat(out.getPayload().get(3).getFilename()).isEqualTo("f2");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/x/");
	}

	@Test
	public void testLs_f_R_dirs() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-f -R -dirs");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] level1 = level1List();
		TestLsEntry[] level2 = level2List();
		TestLsEntry[] level3 = level3List();
		when(session.list("testremote/x/")).thenReturn(level1);
		when(session.list("testremote/x/d1/")).thenReturn(level2);
		when(session.list("testremote/x/d1/d2/")).thenReturn(level3);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<TestLsEntry>> out = (MessageBuilder<List<TestLsEntry>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/x"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(6);
		assertThat(out.getPayload().get(0).getFilename()).isEqualTo("f1");
		assertThat(out.getPayload().get(1).getFilename()).isEqualTo("d1");
		assertThat(out.getPayload().get(2).getFilename()).isEqualTo("d1/d2");
		assertThat(out.getPayload().get(3).getFilename()).isEqualTo("d1/d2/f4");
		assertThat(out.getPayload().get(4).getFilename()).isEqualTo("d1/f3");
		assertThat(out.getPayload().get(5).getFilename()).isEqualTo("f2");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/x/");
	}

	@Test
	public void testLs_None() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = new TestLsEntry[0];
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<TestLsEntry>> out = (MessageBuilder<List<TestLsEntry>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(0);
	}

	@Test
	public void testLs_1() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-1");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<String>> out = (MessageBuilder<List<String>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out).isNotNull();
		assertThat(out.getPayload()).hasSize(2);
		assertThat(out.getPayload().get(0)).isEqualTo("f1");
		assertThat(out.getPayload().get(1)).isEqualTo("f2");
	}

	@Test
	public void testLs_1_f() throws Exception { //no sort
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-1 -f");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<String>> out = (MessageBuilder<List<String>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out.getPayload()).hasSize(2);
		assertThat(out.getPayload().get(0)).isEqualTo("f2");
		assertThat(out.getPayload().get(1)).isEqualTo("f1");
	}

	@Test
	public void testLs_1_dirs() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-1 -dirs");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<String>> out = (MessageBuilder<List<String>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out.getPayload()).hasSize(3);
		assertThat(out.getPayload().get(0)).isEqualTo("f1");
		assertThat(out.getPayload().get(1)).isEqualTo("f2");
		assertThat(out.getPayload().get(2)).isEqualTo("f3");
	}

	@Test
	public void testLs_1_dirs_links() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-1 -dirs -links");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<String>> out = (MessageBuilder<List<String>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out.getPayload()).hasSize(4);
		assertThat(out.getPayload().get(0)).isEqualTo("f1");
		assertThat(out.getPayload().get(1)).isEqualTo("f2");
		assertThat(out.getPayload().get(2)).isEqualTo("f3");
		assertThat(out.getPayload().get(3)).isEqualTo("f4");
	}

	@Test
	public void testLs_1_a_f_dirs_links() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-1 -a -f -dirs -links");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<String>> out = (MessageBuilder<List<String>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out.getPayload()).hasSize(6);
		assertThat(out.getPayload().get(0)).isEqualTo("f2");
		assertThat(out.getPayload().get(1)).isEqualTo("f1");
		assertThat(out.getPayload().get(2)).isEqualTo("f3");
		assertThat(out.getPayload().get(3)).isEqualTo("f4");
		assertThat(out.getPayload().get(4)).isEqualTo(".f5");
		assertThat(out.getPayload().get(5)).isEqualTo(".f6");
	}

	@Test
	public void testLs_1_a_f_dirs_links_filtered() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "ls", "payload");
		gw.setOptions("-1 -a -f -dirs -links");
		gw.setFilter(new TestPatternFilter("*4"));
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		TestLsEntry[] files = fileList();
		when(session.list("testremote/")).thenReturn(files);
		@SuppressWarnings("unchecked")
		MessageBuilder<List<String>> out = (MessageBuilder<List<String>>) gw
				.handleRequestMessage(new GenericMessage<>("testremote"));
		assertThat(out.getPayload()).hasSize(1);
		assertThat(out.getPayload().get(0)).isEqualTo("f4");
	}

	@Test
	public void testGet() throws IOException {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.afterPropertiesSet();
		new File(this.tmpDir + "/f1").delete();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("f1", 1234, false, false, 12345, "-rw-r--r--")
				};
			}

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				outputStream.write("testfile".getBytes());
			}

		});
		@SuppressWarnings("unchecked")
		MessageBuilder<File> out = (MessageBuilder<File>) gw.handleRequestMessage(new GenericMessage<>("f1"));
		File outFile = new File(this.tmpDir + "/f1").getCanonicalFile();
		assertThat(out.getPayload()).isEqualTo(outFile.getCanonicalFile());
		assertThat(outFile.exists()).isTrue();
		outFile.delete();
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isNull();
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_FILE)).isEqualTo("f1");
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testGetExists() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.afterPropertiesSet();
		File outFile = new File(this.tmpDir + "/f1").getCanonicalFile();
		FileOutputStream fos = new FileOutputStream(outFile);
		fos.write("foo".getBytes());
		fos.close();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("f1", 1234, false, false, 12345, "-rw-r--r--")
				};
			}

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				outputStream.write("testfile".getBytes());
			}

		});

		// default (null)
		MessageBuilder<File> out;

		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("f1")))
				.withMessageContaining("already exists");

		gw.setFileExistsMode(FileExistsMode.FAIL);

		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("f1")))
				.withMessageContaining("already exists");

		gw.setFileExistsMode(FileExistsMode.IGNORE);
		out = (MessageBuilder<File>) gw.handleRequestMessage(new GenericMessage<>("f1"));
		assertThat(out.getPayload()).isEqualTo(outFile.getCanonicalFile());
		assertContents("foo", outFile);

		gw.setFileExistsMode(FileExistsMode.APPEND);
		out = (MessageBuilder<File>) gw.handleRequestMessage(new GenericMessage<>("f1"));
		assertThat(out.getPayload()).isEqualTo(outFile.getCanonicalFile());
		assertContents("footestfile", outFile);

		gw.setFileExistsMode(FileExistsMode.REPLACE);
		out = (MessageBuilder<File>) gw.handleRequestMessage(new GenericMessage<>("f1"));
		assertThat(out.getPayload()).isEqualTo(outFile.getCanonicalFile());
		assertContents("testfile", outFile);

		outFile.delete();
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testGetExistsExpression() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setFileExistsModeExpressionString("headers[\"file.exists.mode\"]");

		gw.setLocalDirectory(new File(this.tmpDir));
		gw.afterPropertiesSet();
		File outFile = new File(this.tmpDir + "/f1").getCanonicalFile();
		FileOutputStream fos = new FileOutputStream(outFile);
		fos.write("foo".getBytes());
		fos.close();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("f1", 1234, false, false, 12345, "-rw-r--r--")
				};
			}

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				outputStream.write("testfile".getBytes());
			}

		});

		// default (null)
		MessageBuilder<File> out;

		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("f1")))
				.withMessageContaining("already exists");

		assertThatExceptionOfType(MessageHandlingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(
						new GenericMessage<>("f1", Map.of("file.exists.mode", FileExistsMode.FAIL))))
				.withMessageContaining("already exists");

		out = (MessageBuilder<File>) gw.handleRequestMessage(
				new GenericMessage<>("f1", Map.of("file.exists.mode", "IGNORE")));
		assertThat(out.getPayload()).isEqualTo(outFile);
		assertContents("foo", outFile);

		out = (MessageBuilder<File>) gw.handleRequestMessage(
				new GenericMessage<>("f1", Map.of("file.exists.mode", "append")));
		assertThat(out.getPayload()).isEqualTo(outFile);
		assertContents("footestfile", outFile);

		out = (MessageBuilder<File>) gw.handleRequestMessage(
				new GenericMessage<>("f1", Map.of("file.exists.mode", FileExistsMode.REPLACE)));
		assertThat(out.getPayload()).isEqualTo(outFile);
		assertContents("testfile", outFile);

		outFile.delete();
	}

	private void assertContents(String expected, File outFile) throws Exception {
		BufferedReader reader = new BufferedReader(new FileReader(outFile));
		assertThat(reader.readLine()).isEqualTo(expected);
		reader.close();
	}

	@Test
	public void testGetTempFileDelete() {
		@SuppressWarnings("unchecked")
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.afterPropertiesSet();
		new File(this.tmpDir + "/f1").delete();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("f1", 1234, false, false, 12345, "-rw-r--r--")
				};
			}

			@Override
			public void read(String source, OutputStream outputStream) {
				throw new RuntimeException("test remove .writing");
			}

		});

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("f1")))
				.withCauseInstanceOf(RuntimeException.class)
				.withStackTraceContaining("test remove .writing");

		RemoteFileTemplate<?> template = new RemoteFileTemplate<>(sessionFactory);
		File outFile = new File(this.tmpDir + "/f1" + template.getTemporaryFileSuffix());
		assertThat(outFile.exists()).isFalse();
	}

	@Test
	public void testGet_P() throws IOException {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setLocalDirectory(new File(this.tmpDir));
		gw.setOptions("-P");
		gw.afterPropertiesSet();
		new File(this.tmpDir + "/f1").delete();
		Calendar cal = Calendar.getInstance();
		cal.add(Calendar.MONTH, -1);
		final Date modified = new Date(cal.getTime().getTime() / 1000 * 1000);
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("f1", 1234, false, false, modified.getTime(), "-rw-r--r--")
				};
			}

			@Override
			public void read(String source, OutputStream outputStream)
					throws IOException {
				outputStream.write("testfile".getBytes());
			}

		});
		@SuppressWarnings("unchecked")
		MessageBuilder<File> out = (MessageBuilder<File>) gw.handleRequestMessage(new GenericMessage<>("x/f1"));
		File outFile = new File(this.tmpDir + "/f1").getCanonicalFile();
		assertThat(out.getPayload()).isEqualTo(outFile.getCanonicalFile());
		assertThat(outFile.exists()).isTrue();
		assertThat(outFile.lastModified()).isEqualTo(modified.getTime());
		outFile.delete();
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("x/");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_FILE)).isEqualTo("f1");
	}

	@Test
	public void testGet_create_dir() {
		new File(this.tmpDir + "/x/f1").delete();
		new File(this.tmpDir + "/x").delete();
		SessionFactory sessionFactory = mock(SessionFactory.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "get", "payload");
		gw.setLocalDirectory(new File(this.tmpDir + "/x"));
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("f1", 1234, false, false, 12345, "-rw-r--r--")
				};
			}

			@Override
			public void read(String source, OutputStream outputStream) throws IOException {
				outputStream.write("testfile".getBytes());
			}

		});
		gw.handleRequestMessage(new GenericMessage<>("f1"));
		File out = new File(this.tmpDir + "/x/f1");
		assertThat(out.exists()).isTrue();
		out.delete();
	}

	@Test
	public void testRm() throws Exception {
		SessionFactory sessionFactory = mock(SessionFactory.class);
		Session session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "rm", "payload");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		when(session.remove("testremote/x/f1")).thenReturn(Boolean.TRUE);
		@SuppressWarnings("unchecked")
		MessageBuilder<Boolean> out = (MessageBuilder<Boolean>) gw
				.handleRequestMessage(new GenericMessage<>("testremote/x/f1"));
		assertThat(out.getPayload()).isTrue();
		verify(session).remove("testremote/x/f1");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_DIRECTORY)).isEqualTo("testremote/x/");
		assertThat(out.getHeaders().get(FileHeaders.REMOTE_FILE)).isEqualTo("f1");
	}

	@Test
	public void testPut() throws Exception {
		@SuppressWarnings("unchecked")
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		@SuppressWarnings("unchecked")
		Session<TestLsEntry> session = mock(Session.class);
		RemoteFileTemplate<TestLsEntry> template = new RemoteFileTemplate<TestLsEntry>(sessionFactory) {

			@Override
			public boolean exists(String path) {
				return false;
			}

		};
		template.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		template.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		template.afterPropertiesSet();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(template, "put", "payload");
		FileTransferringMessageHandler<TestLsEntry> handler = new FileTransferringMessageHandler<>(sessionFactory);
		handler.setRemoteDirectoryExpressionString("'foo/'");
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.afterPropertiesSet();
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		Message<String> requestMessage = MessageBuilder.withPayload("hello")
				.setHeader(FileHeaders.FILENAME, "bar.txt")
				.build();
		String path = (String) gw.handleRequestMessage(requestMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
		verify(session).write(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt.writing");
		verify(session).rename("foo/bar.txt.writing", "foo/bar.txt");
	}

	@Test
	public void testPutExists() throws Exception {
		@SuppressWarnings("unchecked")
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		@SuppressWarnings("unchecked")
		Session<TestLsEntry> session = mock(Session.class);
		willReturn(Boolean.TRUE)
				.given(session)
				.exists(anyString());
		RemoteFileTemplate<TestLsEntry> template = new RemoteFileTemplate<>(sessionFactory);
		template.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		template.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		template.afterPropertiesSet();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(template, "put", "payload");
		FileTransferringMessageHandler<TestLsEntry> handler = new FileTransferringMessageHandler<>(sessionFactory);
		handler.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.afterPropertiesSet();
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		Message<String> requestMessage = MessageBuilder.withPayload("hello")
				.setHeader(FileHeaders.FILENAME, "bar.txt")
				.build();

		// default (null) == REPLACE
		String path = (String) gw.handleRequestMessage(requestMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
		verify(session).write(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt.writing");
		verify(session).rename("foo/bar.txt.writing", "foo/bar.txt");

		gw.setFileExistsMode(FileExistsMode.FAIL);

		assertThatExceptionOfType(MessageDeliveryException.class)
				.isThrownBy(() -> gw.handleRequestMessage(requestMessage))
				.withStackTraceContaining("The destination file already exists");

		gw.setFileExistsMode(FileExistsMode.REPLACE);
		path = (String) gw.handleRequestMessage(requestMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		captor = ArgumentCaptor.forClass(String.class);
		verify(session, times(2)).write(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt.writing");
		verify(session, times(2)).rename("foo/bar.txt.writing", "foo/bar.txt");

		gw.setFileExistsMode(FileExistsMode.APPEND);
		path = (String) gw.handleRequestMessage(requestMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		captor = ArgumentCaptor.forClass(String.class);
		verify(session).append(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt");

		gw.setFileExistsMode(FileExistsMode.IGNORE);
		path = (String) gw.handleRequestMessage(requestMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		// no more writes/appends
		verify(session, times(2)).write(any(InputStream.class), anyString());
		verify(session, times(1)).append(any(InputStream.class), anyString());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testPutExistsExpression() throws Exception {
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		Session<TestLsEntry> session = mock(Session.class);
		willReturn(Boolean.TRUE)
				.given(session)
				.exists(anyString());
		RemoteFileTemplate<TestLsEntry> template = new RemoteFileTemplate<>(sessionFactory);
		template.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		template.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		template.afterPropertiesSet();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(template, "put", "payload");
		FileTransferringMessageHandler<TestLsEntry> handler = new FileTransferringMessageHandler<>(sessionFactory);
		handler.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		handler.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		handler.afterPropertiesSet();
		gw.afterPropertiesSet();
		gw.setFileExistsModeExpressionString("headers[\"file.exists.mode\"]");
		when(sessionFactory.getSession()).thenReturn(session);
		MessageBuilder<String> requestMessageBuilder = MessageBuilder.withPayload("hello")
				.setHeader(FileHeaders.FILENAME, "bar.txt");

		Message<String> defaultMessage = requestMessageBuilder.build();
		String path = (String) gw.handleRequestMessage(defaultMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
		verify(session).write(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt.writing");
		verify(session).rename("foo/bar.txt.writing", "foo/bar.txt");

		Message<String> failMessage = requestMessageBuilder.setHeader("file.exists.mode", FileExistsMode.FAIL)
				.build();
		assertThatExceptionOfType(MessageDeliveryException.class)
				.isThrownBy(() -> gw.handleRequestMessage(failMessage))
				.withStackTraceContaining("The destination file already exists");

		Message<String> replaceMessage = requestMessageBuilder.setHeader("file.exists.mode", "replace")
				.build();
		path = (String) gw.handleRequestMessage(replaceMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		captor = ArgumentCaptor.forClass(String.class);
		verify(session, times(2)).write(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt.writing");
		verify(session, times(2)).rename("foo/bar.txt.writing", "foo/bar.txt");

		Message<String> appendMessage = requestMessageBuilder.setHeader("file.exists.mode", "APPEND")
				.build();
		path = (String) gw.handleRequestMessage(appendMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		captor = ArgumentCaptor.forClass(String.class);
		verify(session).append(any(InputStream.class), captor.capture());
		assertThat(captor.getValue()).isEqualTo("foo/bar.txt");

		Message<String> ignoreMessage = requestMessageBuilder.setHeader("file.exists.mode", FileExistsMode.IGNORE)
				.build();
		path = (String) gw.handleRequestMessage(ignoreMessage);
		assertThat(path).isEqualTo("foo/bar.txt");
		// no more writes/appends
		verify(session, times(2)).write(any(InputStream.class), anyString());
		verify(session, times(1)).append(any(InputStream.class), anyString());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testMput() throws Exception {
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		Session<TestLsEntry> session = mock(Session.class);
		RemoteFileTemplate<TestLsEntry> template = new RemoteFileTemplate<>(sessionFactory);
		template.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		template.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		template.afterPropertiesSet();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(template, "mput", "payload");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		final AtomicReference<String> written = new AtomicReference<>();
		doAnswer(invocation -> {
			written.set(invocation.getArgument(1));
			return null;
		}).when(session).write(any(InputStream.class), anyString());
		assertThat(new File(tempFolder, "baz.txt").createNewFile()).isTrue();
		assertThat(new File(tempFolder, "qux.txt").createNewFile()).isTrue();
		Message<File> requestMessage = MessageBuilder.withPayload(tempFolder).build();
		List<String> out = (List<String>) gw.handleRequestMessage(requestMessage);
		assertThat(out).hasSize(2);
		assertThat(out.get(0)).isNotEqualTo(out.get(1));
		assertThat(out.get(0)).isIn("foo/baz.txt", "foo/qux.txt");
		assertThat(out.get(1)).isIn("foo/baz.txt", "foo/qux.txt");
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testMputRecursive() throws Exception {
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		Session<TestLsEntry> session = mock(Session.class);
		RemoteFileTemplate<TestLsEntry> template = new RemoteFileTemplate<>(sessionFactory);
		template.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		template.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		template.afterPropertiesSet();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(template, "mput", null);
		gw.setOptions("-R");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		final AtomicReference<String> written = new AtomicReference<>();
		doAnswer(invocation -> {
			written.set(invocation.getArgument(1));
			return null;
		}).when(session).write(any(InputStream.class), anyString());
		new File(tempFolder, "baz.txt").createNewFile();
		new File(tempFolder, "qux.txt").createNewFile();
		File dir1 = Files.createTempDirectory(tempFolder.toPath(), "junit").toFile();
		File file3 = File.createTempFile("foo", ".txt", dir1);

		Message<File> requestMessage = MessageBuilder.withPayload(tempFolder)
				.build();
		List<String> out = (List<String>) gw.handleRequestMessage(requestMessage);
		assertThat(out).hasSize(3);
		assertThat(out.get(0)).isNotEqualTo(out.get(1));
		assertThat(out.get(0)).isIn("foo/baz.txt", "foo/qux.txt", "foo/" + dir1.getName() + "/" + file3.getName());
		assertThat(out.get(1)).isIn("foo/baz.txt", "foo/qux.txt", "foo/" + dir1.getName() + "/" + file3.getName());
		assertThat(out.get(2)).isIn("foo/baz.txt", "foo/qux.txt", "foo/" + dir1.getName() + "/" + file3.getName());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testRemoteFileTemplateImmutability() {
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		RemoteFileTemplate<TestLsEntry> template = new RemoteFileTemplate<>(sessionFactory);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(template, "mput", null);
		assertThatIllegalStateException()
				.isThrownBy(() -> gw.setRemoteDirectoryExpression(new LiteralExpression("testRemoteDirectory")))
				.withMessageContaining("The 'remoteDirectoryExpression' must be set on the externally provided");
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testMputCollection() throws Exception {
		SessionFactory<TestLsEntry> sessionFactory = mock(SessionFactory.class);
		Session<TestLsEntry> session = mock(Session.class);
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mput", "payload");
		gw.setRemoteDirectoryExpression(new LiteralExpression("foo/"));
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(session);
		final AtomicReference<String> written = new AtomicReference<>();
		doAnswer(invocation -> {
			written.set(invocation.getArgument(1));
			return null;
		}).when(session).write(any(InputStream.class), anyString());
		List<File> files = new ArrayList<>();
		File file1 = new File(tempFolder, "fiz.txt");
		file1.createNewFile();
		files.add(file1);
		File file2 = new File(tempFolder, "buz.txt");
		file2.createNewFile();
		files.add(file2);
		Message<List<File>> requestMessage = MessageBuilder.withPayload(files)
				.build();
		List<String> out = (List<String>) gw.handleRequestMessage(requestMessage);
		assertThat(out).isNotNull().hasSize(2);
		assertThat(out.get(0)).isNotEqualTo(out.get(1));
		assertThat(out.get(0)).isEqualTo("foo/fiz.txt");
		assertThat(out.get(1)).isEqualTo("foo/buz.txt");
		assertThat(written.get()).isEqualTo("foo/buz.txt.writing");
		verify(session).rename("foo/buz.txt.writing", "foo/buz.txt");
	}

	@Test
	void testMGetLocalDirectoryExpressionRejectsRemoteDirectoryTraversal() {
		SessionFactory sessionFactory = mock();
		TestRemoteFileOutboundGateway gw = createGateway(sessionFactory, new File(tempFolder, "localDirectory"));
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public void read(String source, OutputStream outputStream) throws IOException {
				outputStream.write("test".getBytes());
			}

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("a/../../../../../test.txt", 5, false, false, 1234,
								"-r--r--r--")};
			}

		});
		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("testremote/x/*")))
				.havingRootCause()
				.isInstanceOf(InvalidPathException.class)
				.withMessageStartingWith("The provided directory cannot be traversal path");
		assertThat(new File(tempFolder.getParentFile(), "test.txt")).doesNotExist();
	}

	/*
	 * Covers the recursive reachability path to the same containment guard as
	 * testMGetLocalDirectoryExpressionRejectsRemoteDirectoryTraversal: here the traversal arrives
	 * through a server-supplied sub-directory name that recursion descends into and prepends via
	 * enhanceNameWithSubDirectory, rather than through a single listing entry's file name.
	 */
	@Test
	void testMGetRecursiveTraversalViaServerSuppliedSubDirectoryIsRejected() {
		SessionFactory sessionFactory = mock();
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mget", "payload");
		File localDirectoryRoot = new File(tempFolder, "recursiveRoot");
		gw.setLocalDirectoryExpressionString(
				"'" + localDirectoryRoot.getAbsolutePath().replace(File.separatorChar, '/') + "/' + #remoteDirectory");
		gw.setOptions("-R");
		gw.afterPropertiesSet();
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public void read(String source, OutputStream outputStream) throws IOException {
				outputStream.write("test".getBytes());
			}

			@Override
			public TestLsEntry[] list(String path) {
				if ("testremote/x/".equals(path)) {
					return new TestLsEntry[] {
							new TestLsEntry("b/../../../../../../c", 0, true, false, 1234, "drw-r--r--")};
				}
				else {
					return new TestLsEntry[] {
							new TestLsEntry("test.txt", 4, false, false, 1234, "-r--r--r--")};
				}
			}

		});
		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(new GenericMessage<>("testremote/x/*")))
				.havingRootCause()
				.isInstanceOf(InvalidPathException.class)
				.withMessageStartingWith("The provided directory cannot be traversal path");
		assertThat(new File(tempFolder.getParentFile(), "test.txt")).doesNotExist();
	}

	@Test
	void testMGetRejectsTraversalWhenEscapedLocalDirectoryAlreadyExists() throws IOException {
		SessionFactory sessionFactory = mock();
		File canonicalRoot = tempFolder.getCanonicalFile();
		File localDirectoryRoot = new File(canonicalRoot, "existingEscapeRoot");
		File escapedDirectory = new File(canonicalRoot, "existingEscapeTarget");
		assertThat(localDirectoryRoot.mkdirs()).isTrue();
		assertThat(escapedDirectory.mkdirs()).isTrue();
		File escapedFile = new File(escapedDirectory, "test.txt");
		TestRemoteFileOutboundGateway gw = createGateway(sessionFactory, localDirectoryRoot);
		when(sessionFactory.getSession()).thenReturn(new TestSession() {

			@Override
			public void read(String source, OutputStream outputStream) throws IOException {
				outputStream.write("test".getBytes());
			}

			@Override
			public TestLsEntry[] list(String path) {
				return new TestLsEntry[] {
						new TestLsEntry("test.txt", 4, false, false, 1234, "-r--r--r--")};
			}

		});
		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gw.handleRequestMessage(
						new GenericMessage<>("../" + escapedDirectory.getName() + "/*")))
				.havingRootCause()
				.isInstanceOf(InvalidPathException.class)
				.withMessageStartingWith("The provided directory cannot be traversal path");
		assertThat(escapedFile).doesNotExist();
	}

	private static TestRemoteFileOutboundGateway createGateway(SessionFactory sessionFactory, File localDirectoryRoot) {
		TestRemoteFileOutboundGateway gw = new TestRemoteFileOutboundGateway(sessionFactory, "mget", "payload");
		gw.setLocalDirectoryExpressionString(
				"'" + localDirectoryRoot.getAbsolutePath().replace(File.separatorChar, '/') + "/' + #remoteDirectory");
		gw.afterPropertiesSet();
		return gw;
	}

	abstract static class TestSession implements Session<TestLsEntry> {

		private boolean open;

		@Override
		public boolean remove(String path) {
			return false;
		}

		@Override
		public TestLsEntry[] list(String path) {
			return null;
		}

		@Override
		public void read(String source, OutputStream outputStream)
				throws IOException {
		}

		@Override
		public void write(InputStream inputStream, String destination) {
		}

		@Override
		public void append(InputStream inputStream, String destination) {
		}

		@Override
		public boolean mkdir(String directory) {
			return true;
		}

		@Override
		public boolean rmdir(String directory) {
			return true;
		}

		@Override
		public void rename(String pathFrom, String pathTo) {
		}

		@Override
		public void close() {
			open = false;
		}

		@Override
		public boolean isOpen() {
			return this.open;
		}

		@Override
		public boolean exists(String path) {
			return true;
		}

		@Override
		public String[] listNames(String path) {
			return null;
		}

		@Override
		public InputStream readRaw(String source) {
			return null;
		}

		@Override
		public boolean finalizeRaw() {
			return false;
		}

		@Override
		public Object getClientInstance() {
			return null;
		}

		@Override
		public String getHostPort() {
			return null;
		}

	}

	static class TestRemoteFileOutboundGateway extends AbstractRemoteFileOutboundGateway<TestLsEntry> {

		@SuppressWarnings("unchecked")
		TestRemoteFileOutboundGateway(SessionFactory sessionFactory,
				String command, String expression) {
			super(sessionFactory, Command.toCommand(command), expression);
			this.setBeanFactory(TEST_INTEGRATION_CONTEXT);
			remoteFileTemplateExplicitlySet(false);
		}

		TestRemoteFileOutboundGateway(RemoteFileTemplate<TestLsEntry> remoteFileTemplate, String command,
				String expression) {
			super(remoteFileTemplate, command, expression);
			this.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		}

		@Override
		protected boolean isDirectory(TestLsEntry file) {
			return file.isDirectory();
		}

		@Override
		protected boolean isLink(TestLsEntry file) {
			return file.isLink();
		}

		@Override
		protected String getFilename(TestLsEntry file) {
			return file.getFilename();
		}

		@Override
		protected String getFilename(AbstractFileInfo<TestLsEntry> file) {
			return file.getFilename();
		}

		@Override
		protected long getModified(TestLsEntry file) {
			return file.getModified();
		}

		@Override
		protected List<AbstractFileInfo<TestLsEntry>> asFileInfoList(
				Collection<TestLsEntry> files) {

			return new ArrayList<>(files);
		}

		@Override
		protected TestLsEntry enhanceNameWithSubDirectory(TestLsEntry file, String directory) {
			file.setFilename(directory + file.getFilename());
			return file;
		}

	}

	static class TestLsEntry extends AbstractFileInfo<TestLsEntry> {

		private volatile String filename;

		private final long size;

		private final boolean dir;

		private final boolean link;

		private final long modified;

		private final String permissions;

		TestLsEntry(String filename, long size, boolean dir, boolean link,
				long modified, String permissions) {

			this.filename = filename;
			this.size = size;
			this.dir = dir;
			this.link = link;
			this.modified = modified;
			this.permissions = permissions;
		}

		@Override
		public boolean isDirectory() {
			return this.dir;
		}

		@Override
		public long getModified() {
			return this.modified;
		}

		@Override
		public String getFilename() {
			return this.filename;
		}

		@Override
		public boolean isLink() {
			return this.link;
		}

		@Override
		public long getSize() {
			return this.size;
		}

		@Override
		public String getPermissions() {
			return this.permissions;
		}

		@Override
		public TestLsEntry getFileInfo() {
			return this;
		}

		public void setFilename(String filename) {
			this.filename = filename;
		}

	}

	static class TestPatternFilter extends AbstractSimplePatternFileListFilter<TestLsEntry> {

		TestPatternFilter(String path) {
			super(path);
		}

		@Override
		protected String getFilename(TestLsEntry file) {
			return file.getFilename();
		}

		@Override
		protected boolean isDirectory(TestLsEntry file) {
			return file.isDirectory();
		}

	}

}
