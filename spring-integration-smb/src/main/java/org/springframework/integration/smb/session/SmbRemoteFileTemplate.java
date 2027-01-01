/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.smb.session;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.codelibs.jcifs.smb.impl.NtStatus;
import org.codelibs.jcifs.smb.impl.SmbException;
import org.codelibs.jcifs.smb.impl.SmbFile;
import org.jspecify.annotations.Nullable;

import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.integration.file.remote.session.SessionFactory;

/**
 * The SMB-specific {@link RemoteFileTemplate} implementation.
 *
 * @author Artem Bilan
 * @author Daniel Frey
 * @author Yingzi Zhang
 *
 * @since 6.0
 */
public class SmbRemoteFileTemplate extends RemoteFileTemplate<SmbFile> {

	protected static final List<Integer> NOT_DIRTY_STATUSES = // NOSONAR
			List.of(
					NtStatus.NT_STATUS_INVALID_HANDLE,
					NtStatus.NT_STATUS_END_OF_FILE,
					NtStatus.NT_STATUS_NO_SUCH_FILE,
					NtStatus.NT_STATUS_DUPLICATE_NAME,
					NtStatus.NT_STATUS_FILE_IS_A_DIRECTORY,
					NtStatus.NT_STATUS_NOT_A_DIRECTORY,
					NtStatus.NT_STATUS_NOT_FOUND,
					NtStatus.NT_STATUS_OBJECT_NAME_COLLISION,
					NtStatus.NT_STATUS_OBJECT_NAME_INVALID,
					NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND,
					NtStatus.NT_STATUS_OBJECT_PATH_INVALID,
					NtStatus.NT_STATUS_OBJECT_PATH_NOT_FOUND,
					NtStatus.NT_STATUS_OBJECT_PATH_SYNTAX_BAD,
					NtStatus.NT_STATUS_CANNOT_DELETE
			);

	/**
	 * Construct a {@link SmbRemoteFileTemplate} with the supplied session factory.
	 *
	 * @param sessionFactory the session factory.
	 */
	public SmbRemoteFileTemplate(SessionFactory<SmbFile> sessionFactory) {
		super(sessionFactory);
	}

	@Override
	protected boolean shouldMarkSessionAsDirty(Exception ex) {
		SmbException smbException = findSmbException(ex);
		if (smbException != null) {
			return isStatusDirty(smbException.getNtStatus());
		}
		else {
			return super.shouldMarkSessionAsDirty(ex);
		}
	}

	/**
	 * Check if {@link SmbException#getNtStatus()} is treated as fatal.
	 * @param status the value from {@link SmbException#getNtStatus()}.
	 * @return true if {@link SmbException#getNtStatus()} is treated as fatal.
	 * @since 6.0.8
	 */
	protected boolean isStatusDirty(int status) {
		return !NOT_DIRTY_STATUSES.contains(status);
	}

	private static @Nullable SmbException findSmbException(@Nullable Throwable ex) {
		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>(4));
		Throwable t = ex;
		while (t != null && visited.add(t)) {
			if (t instanceof SmbException smbException) {
				return smbException;
			}
			t = t.getCause();
		}
		return null;
	}

}
