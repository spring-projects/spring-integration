/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.file.remote;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.Nullable;

import org.springframework.core.log.LogMessage;
import org.springframework.expression.Expression;
import org.springframework.expression.common.LiteralExpression;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.endpoint.AbstractFetchLimitingMessageSource;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.filters.FileListFilter;
import org.springframework.integration.file.filters.ResettableFileListFilter;
import org.springframework.integration.file.filters.ReversibleFileListFilter;
import org.springframework.integration.file.remote.session.Session;
import org.springframework.integration.file.support.FileUtils;
import org.springframework.integration.support.management.ManageableLifecycle;
import org.springframework.util.Assert;
import org.springframework.util.ObjectUtils;

/**
 * A message source that produces a message with an {@link InputStream} payload
 * referencing a remote file.
 *
 * @param <F> The target protocol file type.
 *
 * @author Gary Russell
 * @author Artem Bilan
 * @author Lukas Gemela
 * @author Trung Pham
 * @author DaZuiZui
 *
 * @since 4.3
 *
 */
public abstract class AbstractRemoteFileStreamingMessageSource<F>
		extends AbstractFetchLimitingMessageSource<InputStream> implements ManageableLifecycle {

	private final RemoteFileTemplate<? extends F> remoteFileTemplate;

	private final BlockingQueue<AbstractFileInfo<F>> toBeReceived = new LinkedBlockingQueue<>();

	private final @Nullable Comparator<? extends F> comparator;

	private final AtomicBoolean running = new AtomicBoolean();

	private final AtomicInteger fetched = new AtomicInteger();

	private boolean fileInfoJson = true;

	/**
	 * the path on the remote server.
	 */
	@SuppressWarnings("NullAway.Init")
	private Expression remoteDirectoryExpression;

	private String remoteFileSeparator = "/";

	/**
	 * An {@link FileListFilter} that runs against the <em>remote</em> file system view.
	 */
	private @Nullable FileListFilter<F> filter;

	private boolean strictOrder;

	protected AbstractRemoteFileStreamingMessageSource(RemoteFileTemplate<? extends F> template,
			@Nullable Comparator<? extends F> comparator) {

		Assert.notNull(template, "'template' must not be null");
		this.remoteFileTemplate = template;
		this.comparator = comparator;
	}

	/**
	 * Specify the full path to the remote directory.
	 * @param remoteDirectory The remote directory.
	 */
	public void setRemoteDirectory(String remoteDirectory) {
		this.remoteDirectoryExpression = new LiteralExpression(remoteDirectory);
	}

	/**
	 * Specify an expression that evaluates to the full path to the remote directory.
	 * @param remoteDirectoryExpression The remote directory expression.
	 */
	public void setRemoteDirectoryExpression(Expression remoteDirectoryExpression) {
		Assert.notNull(remoteDirectoryExpression, "'remoteDirectoryExpression' must not be null");
		this.remoteDirectoryExpression = remoteDirectoryExpression;
	}

	/**
	 * Set the remote file separator; default '/'.
	 * @param remoteFileSeparator the remote file separator.
	 */
	public void setRemoteFileSeparator(String remoteFileSeparator) {
		Assert.notNull(remoteFileSeparator, "'remoteFileSeparator' must not be null");
		this.remoteFileSeparator = remoteFileSeparator;
	}

	/**
	 * Set the filter to be applied to the remote files before transferring.
	 * @param filter the file list filter.
	 */
	public void setFilter(FileListFilter<F> filter) {
		doSetFilter(filter);
	}

	protected final void doSetFilter(FileListFilter<F> filterToSet) {
		this.filter = filterToSet;
	}

	/**
	 * Set to {@code false} to add the {@link FileHeaders#REMOTE_FILE_INFO}
	 * header to the raw {@link FileInfo}.
	 * Default is true meaning that common file information properties are provided
	 * in that header as JSON.
	 * @param fileInfoJson false to set the raw object.
	 * @since 5.0
	 */
	public void setFileInfoJson(boolean fileInfoJson) {
		this.fileInfoJson = fileInfoJson;
	}

	/**
	 * The flag indicating if the local cache has to be fully clear on failure
	 * to preserve a processing order of remote files on the next {@link #receive()} attempt.
	 * By default, only the failed file will be re-fetched from remote directory,
	 * but only when local cache is already empty, essential out of order.
	 * @param strictOrder if cached files has to be cleared on failure.
	 * @since 5.5.17
	 */
	public void setStrictOrder(boolean strictOrder) {
		this.strictOrder = strictOrder;
	}

	protected RemoteFileTemplate<? extends F> getRemoteFileTemplate() {
		return this.remoteFileTemplate;
	}

	@Override
	public final void onInit() {
		Assert.state(this.remoteDirectoryExpression != null, "'remoteDirectoryExpression' must not be null");
		doInit();
	}

	/**
	 * Subclasses can override to perform initialization - called from
	 * {@link org.springframework.beans.factory.InitializingBean#afterPropertiesSet()}.
	 */
	protected void doInit() {
	}

	@Override
	public void start() {
		this.running.set(true);
	}

	@Override
	public void stop() {
		if (this.running.compareAndSet(true, false)) {
			clearFetchedCache();
		}
	}

	/**
	 * Clear internal queue of fetched remote files.
	 * This functionality might be useful in combination with a
	 * {@link org.springframework.integration.file.remote.aop.RotatingServerAdvice},
	 * when not all fetched files are processed in between rotations.
	 * @since 6.4
	 */
	public void clearFetchedCache() {
		if (this.filter == null || this.filter.supportsSingleFileFiltering()) {
			this.toBeReceived.clear();
		}
		else {
			// remove unprocessed files from the queue (and filter)
			AbstractFileInfo<F> file = this.toBeReceived.poll();
			while (file != null) {
				resetFilterIfNecessary(file);
				file = this.toBeReceived.poll();
			}
		}
	}

	@Override
	public boolean isRunning() {
		return this.running.get();
	}

	@Override
	protected @Nullable Object doReceive(int maxFetchSize) {
		Assert.state(this.running.get(), () -> getComponentName() + " is not running");
		if (maxFetchSize > 0 && this.fetched.get() >= maxFetchSize) {
			this.toBeReceived.clear();
			this.fetched.set(0);
		}
		AbstractFileInfo<F> file = poll();
		while (file != null) {
			if (this.filter != null && this.filter.supportsSingleFileFiltering()
					&& !this.filter.accept(file.getFileInfo())) {

				if (!this.toBeReceived.isEmpty()) { // don't re-fetch already filtered files
					file = poll();
					continue;
				}
				else {
					break;
				}
			}
			if (maxFetchSize > 0) {
				this.fetched.incrementAndGet();
			}
			return remoteFileToMessage(file);
		}
		return null;
	}

	private Object remoteFileToMessage(AbstractFileInfo<F> file) {
		try {
			String remotePath = remotePath(file);
			Session<?> session = this.remoteFileTemplate.getSession();
			InputStream stream = readRemoteFile(session, remotePath);
			try {
				return getMessageBuilderFactory()
						.withPayload(stream)
						.setHeader(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE, session)
						.setHeader(FileHeaders.REMOTE_DIRECTORY, file.getRemoteDirectory())
						.setHeader(FileHeaders.REMOTE_FILE, file.getFilename())
						.setHeader(FileHeaders.REMOTE_HOST_PORT, session.getHostPort())
						.setHeader(FileHeaders.REMOTE_FILE_INFO,
								this.fileInfoJson ? file.toJson() : file);
			}
			catch (RuntimeException ex) {
				closeAfterFailure(stream, ex);
				closeAfterFailure(session, ex);
				throw ex;
			}
		}
		catch (RuntimeException ex) {
			if (this.strictOrder) {
				// If we could not fetch the file content, then it is fatal.
				// Clear the local queue to be refreshed on the next 'receive()' call.
				List<AbstractFileInfo<F>> filesToReset = new ArrayList<>();
				filesToReset.add(file);
				this.toBeReceived.drainTo(filesToReset);
				filesToReset.forEach(this::resetFilterIfNecessary);
			}
			else {
				resetFilterIfNecessary(file);
			}
			throw ex;
		}
	}

	protected @Nullable AbstractFileInfo<F> poll() {
		if (this.toBeReceived.isEmpty()) {
			listFiles();
		}
		return this.toBeReceived.poll();
	}

	private void resetFilterIfNecessary(AbstractFileInfo<F> file) {
		if (this.filter instanceof ResettableFileListFilter) {
			this.logger.info(
					LogMessage.format("Removing the remote file '%s' from the filter for a subsequent transfer attempt",
							file.getFilename()));
			((ResettableFileListFilter<F>) this.filter).remove(file.getFileInfo());
		}
	}

	protected String remotePath(AbstractFileInfo<F> file) {
		String remoteDirectory = file.getRemoteDirectory();
		remoteDirectory = remoteDirectory == null ? "" : remoteDirectory;
		return remoteDirectory.endsWith(this.remoteFileSeparator)
				? remoteDirectory + file.getFilename()
				: remoteDirectory + this.remoteFileSeparator + file.getFilename();
	}

	private void listFiles() {
		String remoteDirectory = this.remoteDirectoryExpression.getValue(getEvaluationContext(), String.class);
		F[] files = this.remoteFileTemplate.list(remoteDirectory);
		if (!ObjectUtils.isEmpty(files)) {
			files = FileUtils.purgeUnwantedElements(files, this::isDirectory, this.comparator);
		}
		if (!ObjectUtils.isEmpty(files)) {
			List<AbstractFileInfo<F>> fileInfoList;
			if (this.filter != null && !this.filter.supportsSingleFileFiltering()) {
				int maxFetchSize = getMaxFetchSize() - this.fetched.get();
				List<F> filteredFiles = this.filter.filterFiles(files);
				if (maxFetchSize > 0 && filteredFiles.size() > maxFetchSize) {
					rollbackFromFileToListEnd(filteredFiles, filteredFiles.get(maxFetchSize));
					List<F> newList = new ArrayList<>(maxFetchSize);
					for (int i = 0; i < maxFetchSize; i++) {
						newList.add(filteredFiles.get(i));
					}
					filteredFiles = newList;
				}
				fileInfoList = asFileInfoList(filteredFiles);
			}
			else {
				fileInfoList = asFileInfoList(Arrays.asList(files));
			}
			fileInfoList.forEach(fi -> fi.setRemoteDirectory(remoteDirectory));
			this.toBeReceived.addAll(fileInfoList);
		}
	}

	protected void rollbackFromFileToListEnd(List<F> filteredFiles, F file) {
		if (this.filter instanceof ReversibleFileListFilter) {
			((ReversibleFileListFilter<F>) this.filter)
					.rollback(file, filteredFiles);
		}
	}

	protected abstract List<AbstractFileInfo<F>> asFileInfoList(Collection<F> files);

	protected abstract boolean isDirectory(F file);

	private static InputStream readRemoteFile(Session<?> session, String remotePath) {
		try {
			return session.readRaw(remotePath);
		}
		catch (IOException ex) {
			closeAfterFailure(session, ex);
			throw new UncheckedIOException("IOException when retrieving " + remotePath, ex);
		}
		catch (RuntimeException ex) {
			closeAfterFailure(session, ex);
			throw ex;
		}
	}

	private static void closeAfterFailure(Closeable resource, Exception failure) {
		try {
			resource.close();
		}
		catch (IOException | RuntimeException ex) {
			if (ex != failure) {
				failure.addSuppressed(ex);
			}
		}
	}

}
