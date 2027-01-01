/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.sftp.session;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.jspecify.annotations.Nullable;

import org.springframework.integration.file.remote.ClientCallback;
import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.integration.file.remote.session.SessionFactory;

/**
 * SFTP version of {@code RemoteFileTemplate} providing type-safe access to
 * the underlying ChannelSftp object.
 *
 * @author Gary Russell
 * @author Artem Bilan
 * @author Yingzi Zhang
 *
 * @since 4.1
 *
 */
public class SftpRemoteFileTemplate extends RemoteFileTemplate<SftpClient.DirEntry> {

	protected static final List<Integer> NOT_DIRTY_STATUSES = // NOSONAR
			List.of(
					SftpConstants.SSH_FX_NO_SUCH_FILE,
					SftpConstants.SSH_FX_NO_SUCH_PATH,
					SftpConstants.SSH_FX_INVALID_FILENAME,
					SftpConstants.SSH_FX_INVALID_HANDLE,
					SftpConstants.SSH_FX_FILE_ALREADY_EXISTS,
					SftpConstants.SSH_FX_DIR_NOT_EMPTY,
					SftpConstants.SSH_FX_NOT_A_DIRECTORY,
					SftpConstants.SSH_FX_EOF,
					SftpConstants.SSH_FX_CANNOT_DELETE,
					SftpConstants.SSH_FX_FILE_IS_A_DIRECTORY,
					SftpConstants.SSH_FX_FILE_CORRUPT
			);

	public SftpRemoteFileTemplate(SessionFactory<SftpClient.DirEntry> sessionFactory) {
		super(sessionFactory);
	}

	@SuppressWarnings("unchecked")
	@Override
	public <T, C> @Nullable T executeWithClient(final ClientCallback<C, T> callback) {
		return doExecuteWithClient((ClientCallback<SftpClient, T>) callback);
	}

	protected <T> @Nullable T doExecuteWithClient(final ClientCallback<SftpClient, T> callback) {
		return execute(session -> callback.doWithClient((SftpClient) session.getClientInstance()));
	}

	@Override
	protected boolean shouldMarkSessionAsDirty(Exception ex) {
		SftpException sftpException = findSftpException(ex);
		if (sftpException != null) {
			return isStatusDirty(sftpException.getStatus());
		}
		else {
			return super.shouldMarkSessionAsDirty(ex);
		}
	}

	/**
	 * Check if {@link SftpException#getStatus()} is treated as fatal.
	 * @param status the value from {@link SftpException#getStatus()}.
	 * @return true if {@link SftpException#getStatus()} is treated as fatal.
	 * @since 6.0.8
	 */
	protected boolean isStatusDirty(int status) {
		return !NOT_DIRTY_STATUSES.contains(status);
	}

	private static @Nullable SftpException findSftpException(@Nullable Throwable ex) {
		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>(4));
		Throwable t = ex;
		while (t != null && visited.add(t)) {
			if (t instanceof SftpException sftpException) {
				return sftpException;
			}
			t = t.getCause();
		}
		return null;
	}

}
