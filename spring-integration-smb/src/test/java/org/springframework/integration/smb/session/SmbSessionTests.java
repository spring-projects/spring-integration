/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.smb.session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.codelibs.jcifs.smb.impl.SmbFile;
import org.junit.jupiter.api.Test;

import org.springframework.integration.file.remote.session.CachingSessionFactory;
import org.springframework.integration.file.remote.session.Session;
import org.springframework.integration.smb.SmbTestSupport;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.MessagingException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIOException;

/**
 *
 * @author Gunnar Hillert
 * @author Gregory Bragg
 * @author Artem Bilan
 * @author Daniel Frey
 * @author Glenn Renfro
 *
 */
public class SmbSessionTests extends SmbTestSupport {

	@Test
	public void testCreateSmbFileObjectWithBackSlash1() throws IOException {
		System.setProperty("file.separator", "\\");
		try (SmbSession smbSession = smbSessionFactory.getSession()) {
			SmbFile smbFile = smbSession.createSmbFileObject("smb://localhost\\blubba\\");
			assertThat("smb://localhost/blubba/").isEqualTo(smbFile.getPath());
		}
	}

	@Test
	public void testCreateOtherSmbFileObject() throws IOException {
		System.setProperty("file.separator", "\\");
		try (SmbSession smbSession = smbSessionFactory.getSession()) {
			SmbFile smbFile = smbSession.createSmbFileObject("..\\another");
			assertThat(smbServerUrl() + "/another").isEqualTo(smbFile.getPath());
		}
	}

	@Test
	public void testCreateSmbFileObjectWithBackSlash4() throws IOException {
		System.setProperty("file.separator", "/");
		try (SmbSession smbSession = smbSessionFactory.getSession()) {
			SmbFile smbFile = smbSession.createSmbFileObject("smb://localhost\\blubba\\");
			assertThat("smb://localhost/blubba/").isEqualTo(smbFile.getPath());
		}
	}

	@Test
	public void testCreateSmbFileObjectWithMissingTrailingSlash1() throws IOException {
		try (SmbSession smbSession = smbSessionFactory.getSession()) {
			SmbFile smbFile = smbSession.createSmbFileObject("smb://localhost\\blubba");
			assertThat("smb://localhost/blubba").isEqualTo(smbFile.getPath());
		}
	}

	@Test
	public void testCreateSmbFileObjectWithMissingTrailingSlash2() throws IOException {
		try (SmbSession smbSession = smbSessionFactory.getSession()) {
			SmbFile smbFile = smbSession.createSmbFileObject(".");
			assertThat(smbServerUrl() + '/' + SHARE_AND_DIR + '/').isEqualTo(smbFile.getPath());
		}
	}

	@Test
	public void testCreateSmbFileObjectWithMissingTrailingSlash3() throws IOException {
		try (SmbSession smbSession = smbSessionFactory.getSession()) {
			SmbFile smbFile = smbSession.createSmbFileObject("..\\anotherShare");
			assertThat(smbServerUrl() + "/anotherShare").isEqualTo(smbFile.getPath());
		}
	}

	@Test
	public void sessionIsNotDirtyOnNoSuchFileError() {
		CachingSessionFactory<SmbFile> cachingSessionFactory = new CachingSessionFactory<>(smbSessionFactory);
		Session<SmbFile> session = cachingSessionFactory.getSession();
		session.close();

		SmbRemoteFileTemplate template = new SmbRemoteFileTemplate(cachingSessionFactory);

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> template.rename("No_such_file1", "No_such_file2"))
				.withRootCauseInstanceOf(IOException.class)
				.withStackTraceContaining("The system cannot find the file specified");

		Session<SmbFile> newSession = cachingSessionFactory.getSession();
		assertThat(TestUtils.<Object>getPropertyValue(newSession, "targetSession"))
				.isSameAs(TestUtils.getPropertyValue(session, "targetSession"));

		newSession.close();
	}

	@Test
	public void renameReplacesOnlyExistingFileAndKeepsTargetOnFailure() throws IOException {
		try (SmbSession session = smbSessionFactory.getSession()) {
			write(session, "source", "renameTest/source.txt");
			write(session, "target", "renameTest/target.txt");
			write(session, "nested", "renameTest/targetDir/nested.txt");

			assertThatIOException()
					.isThrownBy(() -> session.rename("renameTest/noSuchFile.txt", "renameTest/target.txt"));
			assertThat(read(session, "renameTest/target.txt")).isEqualTo("target");

			assertThatIOException()
					.isThrownBy(() -> session.rename("renameTest/source.txt", "renameTest/targetDir"));
			assertThat(read(session, "renameTest/targetDir/nested.txt")).isEqualTo("nested");

			session.rename("renameTest/source.txt", "renameTest/target.txt");
			assertThat(session.exists("renameTest/source.txt")).isFalse();
			assertThat(read(session, "renameTest/target.txt")).isEqualTo("source");
		}
	}

	private static void write(SmbSession session, String content, String path) throws IOException {
		session.write(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), path);
	}

	private static String read(SmbSession session, String path) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		session.read(path, out);
		return out.toString(StandardCharsets.UTF_8);
	}

}
