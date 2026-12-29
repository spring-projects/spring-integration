/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.file.remote;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.expression.spel.support.MapAccessor;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.integration.StaticMessageHeaderAccessor;
import org.springframework.integration.file.filters.FileListFilter;
import org.springframework.integration.file.remote.session.CachingSessionFactory;
import org.springframework.integration.file.remote.session.Session;
import org.springframework.integration.file.remote.session.SessionFactory;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Lukas Gemela
 * @author Artem Bilan
 * @author DaZuiZui
 *
 * @since 5.2.2
 *
 */
public class RemoteFileStreamingMessageSourceTests implements TestApplicationContextAware {

	@Test
	public void fetchFilesFromRemoteAfterClearingFetchedCache() throws IOException {
		RemoteFileTemplate<String> remoteFileTemplate = mock();
		when(remoteFileTemplate.list("remoteDirectory")).thenReturn(new String[] {"file1", "file2"});
		Session<String> session = mock();
		when(session.readRaw(anyString())).thenReturn(mock());
		when(remoteFileTemplate.getSession()).thenReturn(session);

		Comparator<String> comparator = mock();
		TestRemoteFileStreamingMessageSource testRemoteFileStreamingMessageSource =
				new TestRemoteFileStreamingMessageSource(remoteFileTemplate, comparator);

		testRemoteFileStreamingMessageSource.setRemoteDirectory("remoteDirectory");
		testRemoteFileStreamingMessageSource.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		testRemoteFileStreamingMessageSource.start();

		assertThat(testRemoteFileStreamingMessageSource.doReceive(2))
				.isNotNull();

		testRemoteFileStreamingMessageSource.clearFetchedCache();

		assertThat(testRemoteFileStreamingMessageSource.doReceive(2))
				.isNotNull();

		verify(remoteFileTemplate, times(2)).list("remoteDirectory");

	}

	@Test
	public void filterOutFilesNotAcceptedByFilter() throws IOException {
		RemoteFileTemplate<String> remoteFileTemplate = mock();
		when(remoteFileTemplate.list("remoteDirectory")).thenReturn(new String[] {"file1", "file2"});
		Session<String> session = mock();
		when(session.readRaw(anyString())).thenReturn(mock());
		when(remoteFileTemplate.getSession()).thenReturn(session);

		FileListFilter<String> fileListFilter = mock();
		when(fileListFilter.supportsSingleFileFiltering()).thenReturn(true);
		when(fileListFilter.accept("file1")).thenReturn(false);
		when(fileListFilter.accept("file2")).thenReturn(false);

		Comparator<String> comparator = mock();
		TestRemoteFileStreamingMessageSource testRemoteFileStreamingMessageSource =
				new TestRemoteFileStreamingMessageSource(remoteFileTemplate, comparator);

		testRemoteFileStreamingMessageSource.setFilter(fileListFilter);
		testRemoteFileStreamingMessageSource.setRemoteDirectory("remoteDirectory");
		testRemoteFileStreamingMessageSource.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		testRemoteFileStreamingMessageSource.start();

		assertThat(testRemoteFileStreamingMessageSource.doReceive(-1)).isNull();
	}

	@Test
	public void sessionReturnedToCacheProperlyOnDoReceive() throws IOException {
		Session<String> session = mock();
		when(session.readRaw(anyString())).thenThrow(IOException.class);
		when(session.list("remoteDirectory")).thenReturn(new String[] {"file1"});

		SessionFactory<String> sessionFactory = mock();
		when(sessionFactory.getSession()).thenReturn(session);

		CachingSessionFactory<String> cachingSessionFactory = new CachingSessionFactory<>(sessionFactory, 1);
		RemoteFileTemplate<String> remoteFileTemplate = new RemoteFileTemplate<>(cachingSessionFactory);

		TestRemoteFileStreamingMessageSource testRemoteFileStreamingMessageSource =
				new TestRemoteFileStreamingMessageSource(remoteFileTemplate, null);

		testRemoteFileStreamingMessageSource.setRemoteDirectory("remoteDirectory");
		testRemoteFileStreamingMessageSource.setBeanFactory(createTestEvaluationContext());
		testRemoteFileStreamingMessageSource.start();

		assertThatExceptionOfType(UncheckedIOException.class)
				.isThrownBy(() -> testRemoteFileStreamingMessageSource.doReceive(anyInt()));

		assertThat(cachingSessionFactory.getSession()).isNotNull();
	}

	@Test
	void uncheckedReadFailureReturnsSessionToSingleEntryCache() throws IOException {
		Session<String> session = mock();
		when(session.isOpen()).thenReturn(true);
		when(session.list("inbox")).thenReturn(new String[] {"invoice.csv"});
		IllegalStateException failure = new IllegalStateException("Read failed");
		InputStream stream = mock();
		when(session.readRaw("inbox/invoice.csv")).thenThrow(failure).thenReturn(stream);
		CachingSessionFactory<String> cache = new CachingSessionFactory<>(() -> session, 1);
		cache.setSessionWaitTimeout(0);
		TestRemoteFileStreamingMessageSource source = streamingSource(new RemoteFileTemplate<>(cache));

		assertThatThrownBy(source::receive).isSameAs(failure);
		Message<InputStream> retry = source.receive();
		assertThat(retry).isNotNull();
		assertThat(retry.getPayload()).isSameAs(stream);
		verify(stream, never()).close();
		stream.close();
		StaticMessageHeaderAccessor.getCloseableResource(retry).close();
		cache.destroy();
	}

	@Test
	void closesStreamBeforeSessionWhenHeaderLookupFails() throws IOException {
		RemoteFileTemplate<String> template = mock();
		when(template.list("inbox")).thenReturn(new String[] {"invoice.csv"});
		Session<String> session = mock();
		when(template.getSession()).thenReturn(session);
		InputStream stream = mock();
		when(session.readRaw("inbox/invoice.csv")).thenReturn(stream);
		IllegalStateException failure = new IllegalStateException("Host lookup failed");
		when(session.getHostPort()).thenThrow(failure);
		IOException closeFailure = new IOException("Stream close failed");
		doThrow(closeFailure).when(stream).close();
		TestRemoteFileStreamingMessageSource source = streamingSource(template);

		assertThatThrownBy(source::receive).isSameAs(failure);
		InOrder order = inOrder(stream, session);
		order.verify(stream).close();
		order.verify(session).close();
		assertThat(failure.getSuppressed()).containsExactly(closeFailure);
	}

	private static TestRemoteFileStreamingMessageSource streamingSource(RemoteFileTemplate<String> template) {
		TestRemoteFileStreamingMessageSource source = new TestRemoteFileStreamingMessageSource(template, null);
		source.setRemoteDirectory("inbox");
		source.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		source.start();
		return source;
	}

	private static BeanFactory createTestEvaluationContext() {
		final String integrationEvaluationContextBeanName = "integrationEvaluationContext";
		BeanFactory beanFactory = mock(BeanFactory.class);
		when(beanFactory.containsBean(eq(integrationEvaluationContextBeanName)))
				.thenReturn(true);
		StandardEvaluationContext evaluationContext = new StandardEvaluationContext();
		evaluationContext.addPropertyAccessor(new MapAccessor());
		when(beanFactory
				.getBean(eq(integrationEvaluationContextBeanName), Mockito.<Class<StandardEvaluationContext>>any()))
				.thenReturn(evaluationContext);
		return beanFactory;
	}

	static class TestRemoteFileStreamingMessageSource extends AbstractRemoteFileStreamingMessageSource<String> {

		TestRemoteFileStreamingMessageSource(RemoteFileTemplate<String> template, Comparator<String> comparator) {
			super(template, comparator);
		}

		@Override
		protected List<AbstractFileInfo<String>> asFileInfoList(Collection<String> files) {
			return files
					.stream()
					.map(TestFileInfo::new)
					.collect(Collectors.toList());
		}

		@Override
		protected boolean isDirectory(String file) {
			return false;
		}

		@Override
		public String getComponentType() {
			return null;
		}

	}

	static class TestFileInfo extends AbstractFileInfo<String> {

		TestFileInfo(String fileName) {
			this.fileName = fileName;
		}

		private final String fileName;

		@Override
		public boolean isDirectory() {
			return false;
		}

		@Override
		public boolean isLink() {
			return false;
		}

		@Override
		public long getSize() {
			return 0;
		}

		@Override
		public long getModified() {
			return 0;
		}

		@Override
		public String getFilename() {
			return fileName;
		}

		@Override
		public String getPermissions() {
			return null;
		}

		@Override
		public String getFileInfo() {
			return null;
		}

	}

}
