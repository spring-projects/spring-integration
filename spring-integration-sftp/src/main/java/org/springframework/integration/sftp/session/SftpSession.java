/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.sftp.session;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.apache.sshd.sftp.SftpModuleProperties;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.jspecify.annotations.Nullable;

import org.springframework.integration.file.remote.session.Session;
import org.springframework.util.Assert;
import org.springframework.util.FileCopyUtils;
import org.springframework.util.PatternMatchUtils;
import org.springframework.util.StringUtils;

/**
 * Default SFTP {@link Session} implementation. Wraps a MINA SSHD session instance.
 *
 * @author Josh Long
 * @author Mario Gray
 * @author Mark Fisher
 * @author Oleg Zhurakousky
 * @author Gary Russell
 * @author Artem Bilan
 * @author Christian Tzolov
 * @author Darryl Smith
 * @author Adam Yang
 * @since 2.0
 */
public class SftpSession implements Session<SftpClient.DirEntry> {

	private final SftpClient sftpClient;

	private final boolean isSharedClient;

	public SftpSession(SftpClient sftpClient) {
		this(sftpClient, false);
	}

	/**
	 * Construct an instance based on a {@link SftpClient} and its {@code shared} status.
	 * When {@code isSharedClient == true}, the {@link #close()} is void.
	 * @param sftpClient the {@link SftpClient} to use.
	 * @param isSharedClient whether the {@link SftpClient} is shared.
	 * @since 6.3.9
	 */
	public SftpSession(SftpClient sftpClient, boolean isSharedClient) {
		Assert.notNull(sftpClient, "'sftpClient' must not be null");
		this.sftpClient = sftpClient;
		this.isSharedClient = isSharedClient;
	}

	@Override
	public boolean remove(String path) throws IOException {
		try {
			this.sftpClient.remove(path);
		}
		catch (SftpException sftpEx) {
			if (SftpConstants.SSH_FX_NO_SUCH_FILE == sftpEx.getStatus()) {
				return false;
			}
			else {
				throw sftpEx;
			}
		}

		return true;
	}

	@Override
	public SftpClient.DirEntry[] list(@Nullable String path) throws IOException {
		return doList(path)
				.toArray(SftpClient.DirEntry[]::new);
	}

	@Override
	public String[] listNames(@Nullable String path) throws IOException {
		return doList(path)
				.map(SftpClient.DirEntry::getFilename)
				.toArray(String[]::new);
	}

	public Stream<SftpClient.DirEntry> doList(@Nullable String path) throws IOException {
		String validPath = path != null ? path : ".";
		String remotePath = StringUtils.trimTrailingCharacter(validPath, '/');
		String remoteDir = remotePath;
		int lastIndex = remotePath.lastIndexOf('/');
		if (lastIndex > 0) {
			remoteDir = remoteDir.substring(0, lastIndex);
		}
		else if (lastIndex == 0) {
			remoteDir = "/";
		}
		String remoteFile = lastIndex >= 0 ? remotePath.substring(lastIndex + 1) : null;
		boolean isPattern = remoteFile != null && remoteFile.contains("*");

		if (!isPattern && remoteFile != null) {
			SftpClient.Attributes attributes = this.sftpClient.stat(validPath);
			if (!attributes.isDirectory()) {
				return Stream.of(new SftpClient.DirEntry(remoteFile, validPath, attributes));
			}
			else {
				remoteDir = remotePath;
			}
		}
		remoteDir = normalizePath(remoteDir);
		String longNameDirPrefix = remoteDir.endsWith("/") ? remoteDir : remoteDir + '/';
		return StreamSupport.stream(this.sftpClient.readDir(remoteDir).spliterator(), false)
				.filter((entry) -> !isPattern || PatternMatchUtils.simpleMatch(remoteFile, entry.getFilename()))
				.map((entry) -> {
					String filename = entry.getFilename();
					return new SftpClient.DirEntry(filename, longNameDirPrefix + filename, entry.getAttributes());
				});
	}

	@Override
	public void read(String source, OutputStream os) throws IOException {
		InputStream is = readRaw(source);
		FileCopyUtils.copy(is, os);
	}

	@Override
	public InputStream readRaw(String source) throws IOException {
		return this.sftpClient.read(normalizePath(source));
	}

	private String normalizePath(String path) throws IOException {
		return !path.isEmpty() && path.charAt(0) == '/' ? path : this.sftpClient.canonicalPath(path);
	}

	@Override
	public boolean finalizeRaw() {
		return true;
	}

	@Override
	public void write(InputStream inputStream, String destination) throws IOException {
		OutputStream outputStream = this.sftpClient.write(destination);
		FileCopyUtils.copy(inputStream, outputStream);
	}

	@Override
	public void append(InputStream inputStream, String destination) throws IOException {
		OutputStream outputStream =
				this.sftpClient.write(destination,
						SftpClient.OpenMode.Create,
						SftpClient.OpenMode.Write,
						SftpClient.OpenMode.Append);
		FileCopyUtils.copy(inputStream, outputStream);
	}

	@Override
	public void close() {
		if (this.isSharedClient) {
			return;
		}

		try {
			this.sftpClient.close();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("failed to close an SFTP client", ex);
		}

		try {
			ClientSession session = this.sftpClient.getSession();
			if (session != null && session.isOpen()) {
				session.close();
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException("failed to close an SFTP client (session)", ex);
		}
	}

	@Override
	public boolean isOpen() {
		return this.sftpClient.isOpen();
	}

	@Override
	public void rename(String pathFrom, String pathTo) throws IOException {
		if (this.sftpClient.getVersion() >= SftpConstants.SFTP_V5) {
			this.sftpClient.rename(pathFrom, pathTo, SftpClient.CopyMode.Overwrite);
		}
		else {
			try {
				this.sftpClient.rename(pathFrom, pathTo);
			}
			catch (SftpException ex) {
				// Before SFTP v5, a rename onto an existing file is rejected.
				// Remove the target file and retry only for a failure status which may mean that.
				int status = ex.getStatus();
				if (pathFrom.equals(pathTo)
						|| (status != SftpConstants.SSH_FX_FAILURE
						&& status != SftpConstants.SSH_FX_FILE_ALREADY_EXISTS)
						|| !removeRenameTarget(pathTo, ex)) {

					throw ex;
				}
				this.sftpClient.rename(pathFrom, pathTo);
			}
		}
	}

	private boolean removeRenameTarget(String pathTo, SftpException renameException) {
		try {
			return remove(pathTo);
		}
		catch (IOException ex) {
			renameException.addSuppressed(ex);
			return false;
		}
	}

	@Override
	public boolean mkdir(String remoteDirectory) throws IOException {
		this.sftpClient.mkdir(remoteDirectory);
		return true;
	}

	@Override
	public boolean rmdir(String remoteDirectory) throws IOException {
		this.sftpClient.rmdir(remoteDirectory);
		return true;
	}

	@Override
	public boolean exists(String path) {
		try {
			this.sftpClient.stat(normalizePath(path));
			return true;
		}
		catch (SftpException ex) {
			if (SftpConstants.SSH_FX_NO_SUCH_FILE == ex.getStatus()) {
				return false;
			}
			else {
				throw new UncheckedIOException("Cannot check 'lstat' for path " + path, ex);
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Cannot check 'lstat' for path " + path, ex);
		}
	}

	void connect() {
		try {
			if (!this.sftpClient.isOpen()) {
				Duration initializationTimeout =
						SftpModuleProperties.SFTP_CHANNEL_OPEN_TIMEOUT.getRequired(this.sftpClient.getSession());
				this.sftpClient.getClientChannel().open().verify(initializationTimeout);
			}
		}
		catch (IOException ex) {
			close();
			throw new UncheckedIOException("failed to connect an SFTP client", ex);
		}
	}

	@Override
	public SftpClient getClientInstance() {
		return this.sftpClient;
	}

	@Override
	public String getHostPort() {
		SocketAddress connectAddress = this.sftpClient.getSession().getConnectAddress();
		return SshdSocketAddress.toAddressString(connectAddress) + ':' + SshdSocketAddress.toAddressPort(connectAddress);
	}

	@Override
	public boolean test() {
		return isOpen() && doTest();
	}

	private boolean doTest() {
		try {
			this.sftpClient.canonicalPath("");
			return true;
		}
		catch (@SuppressWarnings("unused") Exception ex) {
			return false;
		}
	}

}
