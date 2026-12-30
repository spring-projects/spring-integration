/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ftp.session;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.jspecify.annotations.Nullable;

import org.springframework.integration.file.remote.session.Session;
import org.springframework.util.Assert;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;

/**
 * Implementation of {@link Session} for FTP.
 *
 * @author Mark Fisher
 * @author Oleg Zhurakousky
 * @author Gary Russell
 * @author Artem Bilan
 * @author Den Ivanov
 *
 * @since 2.0
 */
public class FtpSession implements Session<FTPFile> {

	private static final Log LOGGER = LogFactory.getLog(FtpSession.class);

	private static final String SERVER_REPLIED_WITH = "'. Server replied with: ";

	private final FTPClient client;

	private final AtomicBoolean readingRaw = new AtomicBoolean();

	public FtpSession(FTPClient client) {
		Assert.notNull(client, "client must not be null");
		this.client = client;
	}

	@Override
	public boolean remove(String path) throws IOException {
		Assert.hasText(path, "path must not be null");
		assertValidPath(path);
		if (!this.client.deleteFile(path)) {
			throw new IOException("Failed to delete '" + path + SERVER_REPLIED_WITH + this.client.getReplyString());
		}
		else {
			return true;
		}
	}

	@Override
	public FTPFile[] list(@Nullable String path) throws IOException {
		assertValidPath(path);
		FTPFile[] ftpFiles = this.client.listFiles(path);
		String remoteDir = StringUtils.hasText(path) ? path : ".";
		EnhancedFTPFile[] enhancedFtpFiles = new EnhancedFTPFile[ftpFiles.length];
		for (int i = 0; i < ftpFiles.length; i++) {
			FTPFile ftpFile = ftpFiles[i];
			EnhancedFTPFile enhancedFTPFile = new EnhancedFTPFile(ftpFile);
			enhancedFTPFile.setLongFileName(remoteDir + '/' + ftpFile.getName());
			enhancedFtpFiles[i] = enhancedFTPFile;
		}

		return enhancedFtpFiles;
	}

	@Override
	public String[] listNames(@Nullable String path) throws IOException {
		assertValidPath(path);
		return this.client.listNames(path);
	}

	@Override
	public void read(String path, OutputStream fos) throws IOException {
		Assert.hasText(path, "path must not be null");
		Assert.notNull(fos, "outputStream must not be null");
		assertValidPath(path);
		boolean completed = this.client.retrieveFile(path, fos);
		if (!completed) {
			throw new IOException("Failed to copy '" + path +
					SERVER_REPLIED_WITH + this.client.getReplyString());
		}
		if (LOGGER.isInfoEnabled()) {
			LOGGER.info("File has been successfully transferred from: " + path);
		}
	}

	@Override
	public InputStream readRaw(String source) throws IOException {
		assertValidPath(source);
		if (!this.readingRaw.compareAndSet(false, true)) {
			throw new IOException("Previous raw read was not finalized");
		}
		InputStream inputStream = this.client.retrieveFileStream(source);
		if (inputStream == null) {
			throw new IOException("Failed to obtain InputStream for remote file " + source + ": "
					+ this.client.getReplyCode());
		}
		return inputStream;
	}

	@Override
	public boolean finalizeRaw() throws IOException {
		if (!this.readingRaw.compareAndSet(true, false)) {
			throw new IOException("Raw read is not in process");
		}
		if (FTPReply.isNegativePermanent(this.client.getReplyCode())) {
			// The 'readRaw()' has failed - nothing to complete.
			return true;
		}
		if (this.client.completePendingCommand()) {
			int replyCode = this.client.getReplyCode();
			if (LOGGER.isDebugEnabled()) {
				LOGGER.debug(this + " finalizeRaw - reply code: " + replyCode);
			}
			return FTPReply.isPositiveCompletion(replyCode);
		}
		throw new IOException("completePendingCommandFailed");
	}

	@Override
	public void write(InputStream inputStream, String path) throws IOException {
		Assert.notNull(inputStream, "inputStream must not be null");
		Assert.hasText(path, "path must not be null or empty");
		assertValidPath(path);
		boolean completed = this.client.storeFile(path, inputStream);
		if (!completed) {
			throw new IOException("Failed to write to '" + path
					+ SERVER_REPLIED_WITH + this.client.getReplyString());
		}
		if (LOGGER.isInfoEnabled()) {
			LOGGER.info("File has been successfully transferred to: " + path);
		}
	}

	@Override
	public void append(InputStream inputStream, String path) throws IOException {
		Assert.notNull(inputStream, "inputStream must not be null");
		Assert.hasText(path, "path must not be null or empty");
		assertValidPath(path);
		boolean completed = this.client.appendFile(path, inputStream);
		if (!completed) {
			throw new IOException("Failed to append to '" + path
					+ SERVER_REPLIED_WITH + this.client.getReplyString());
		}
		if (LOGGER.isInfoEnabled()) {
			LOGGER.info("File has been successfully appended to: " + path);
		}
	}

	@Override
	public void close() {
		try {
			if (this.readingRaw.get() && !finalizeRaw() && LOGGER.isDebugEnabled()) {
				LOGGER.debug("Finalize on readRaw() returned false for " + this);
			}
			if (isOpen()) {
				try {
					this.client.logout();
				}
				catch (IOException ex) {
					LOGGER.debug("failed to logout FTPClient", ex);
				}
			}
			this.client.disconnect();
		}
		catch (Exception ex) {
			LOGGER.debug("failed to disconnect FTPClient", ex);
		}
	}

	@Override
	public boolean isOpen() {
		try {
			this.client.noop();
		}
		catch (Exception ex) {
			LOGGER.debug("failed to noop FTPClient", ex);
			return false;
		}
		return true;
	}

	@Override
	public void rename(String pathFrom, String pathTo) throws IOException {
		assertValidPath(pathFrom);
		assertValidPath(pathTo);
		if (!FTPReply.isPositiveIntermediate(this.client.rnfr(pathFrom))) {
			throw new IOException("Failed to rename " + pathFrom +
					" to " + pathTo + SERVER_REPLIED_WITH + this.client.getReplyString());
		}
		boolean completed = FTPReply.isPositiveCompletion(this.client.rnto(pathTo));
		if (!completed) {
			String replyString = this.client.getReplyString();
			// Some FTP servers do not rename onto an existing file.
			// Delete the target and retry only if RNTO failed for a still existing source:
			// not all servers verify the source on RNFR.
			if (!pathFrom.equals(pathTo) && exists(pathFrom) && this.client.deleteFile(pathTo)) {
				completed = this.client.rename(pathFrom, pathTo);
				replyString = this.client.getReplyString();
			}
			if (!completed) {
				throw new IOException("Failed to rename " + pathFrom +
						" to " + pathTo + SERVER_REPLIED_WITH + replyString);
			}
		}
		if (LOGGER.isInfoEnabled()) {
			LOGGER.info("File has been successfully renamed from " + pathFrom + " to " + pathTo);
		}
	}

	@Override
	public boolean mkdir(String remoteDirectory) throws IOException {
		assertValidPath(remoteDirectory);
		return this.client.makeDirectory(remoteDirectory);
	}

	@Override
	public boolean rmdir(String directory) throws IOException {
		assertValidPath(directory);
		return this.client.removeDirectory(directory);
	}

	@Override
	public boolean exists(String path) throws IOException {
		Assert.hasText(path, "'path' must not be empty");
		assertValidPath(path);

		String[] names = this.client.listNames(path);
		boolean exists = !ObjectUtils.isEmpty(names);

		if (!exists) {
			String currentWorkingPath = this.client.printWorkingDirectory();
			Assert.state(currentWorkingPath != null,
					"working directory cannot be determined; exists check can not be completed");

			try {
				exists = this.client.changeWorkingDirectory(path);
			}
			finally {
				this.client.changeWorkingDirectory(currentWorkingPath);
			}

		}

		return exists;
	}

	@Override
	public FTPClient getClientInstance() {
		return this.client;
	}

	@Override
	public String getHostPort() {
		return this.client.getRemoteAddress().getHostName() + ':' + this.client.getRemotePort();
	}

	@Override
	public boolean test() {
		return isOpen() && doTest();
	}

	private boolean doTest() {
		try {
			this.client.noop();
			return true;
		}
		catch (IOException e) {
			return false;
		}
	}

	/**
	 * Assert that a remote path does not contain characters which would break
	 * the structure of an FTP control connection command: {@code CR}, {@code LF} or {@code NUL}.
	 * @param path the remote path to check.
	 * @throws IllegalArgumentException if the path contains any of those characters.
	 * @since 5.5.23
	 */
	public static void assertValidPath(@Nullable String path) {
		if (path != null) {
			for (int i = 0; i < path.length(); i++) {
				char c = path.charAt(i);
				if (c == '\r' || c == '\n' || c == '\0') {
					throw new IllegalArgumentException(
							"The remote path must not contain CR, LF or NUL characters: '" +
									path.replaceAll("[\r\n\0]", "?") + "'");
				}
			}
		}
	}

}
