/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.sftp.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import org.apache.sshd.client.ClientFactoryManager;
import org.apache.sshd.client.config.hosts.HostPatternsHolder;
import org.apache.sshd.client.config.hosts.KnownHostEntry;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.Factory;
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.apache.sshd.common.random.JceRandomFactory;
import org.apache.sshd.common.util.GenericUtils;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 *
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 6.0
 */
@EnabledIf("isDefaultKnownHostsFilePresent")
public class ResourceKnownHostsServerKeyVerifierTests {

	private static final String HASHED_HOST = "192.168.1.61";

	private static final Map<SshdSocketAddress, PublicKey> HOST_KEYS = new TreeMap<>(SshdSocketAddress.BY_HOST_AND_PORT);

	@BeforeAll
	static void loadHostKeys() throws GeneralSecurityException, IOException {
		Map<SshdSocketAddress, KnownHostEntry> hostsEntries = loadEntries(KnownHostEntry.getDefaultKnownHostsFile());
		for (Map.Entry<SshdSocketAddress, KnownHostEntry> ke : hostsEntries.entrySet()) {
			SshdSocketAddress hostIdentity = ke.getKey();
			KnownHostEntry entry = ke.getValue();
			AuthorizedKeyEntry authEntry = entry.getKeyEntry();
			PublicKey key = authEntry.resolvePublicKey(null, Collections.emptyMap(), PublicKeyEntryResolver.FAILING);
			HOST_KEYS.put(hostIdentity, key);
		}
	}

	@Test
	@SuppressWarnings({"unchecked", "rawtypes"})
	void testServerKeys() {
		ResourceKnownHostsServerKeyVerifier verifier
				= new ResourceKnownHostsServerKeyVerifier(
				new FileSystemResource(KnownHostEntry.getDefaultKnownHostsFile()));

		ClientFactoryManager manager = mock();
		when(manager.getRandomFactory()).thenReturn((Factory) JceRandomFactory.INSTANCE);

		HOST_KEYS.forEach((key, value) -> {
			ClientSession session = mock();
			when(session.getFactoryManager()).thenReturn(manager);

			when(session.getConnectAddress()).thenReturn(key);
			assertThat(verifier.verifyServerKey(session, key, value)).isTrue();
		});
	}

	@Test
	@SuppressWarnings({"unchecked", "rawtypes"})
	void revokedEntryIsRejectedEvenWhenStaleNonRevokedDuplicateIsPresent() throws GeneralSecurityException {
		String host = "sftp.example.com";

		PublicKey key = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPublic();
		String encodedKey = PublicKeyEntry.toString(key);

		// A stale, non-revoked line for the key is still present alongside
		// the '@revoked' entry that an administrator added after the key was compromised.
		String knownHosts =
				host + " " + encodedKey + "\n" + "@revoked " + host + " " + encodedKey + "\n";

		ResourceKnownHostsServerKeyVerifier verifier =
				new ResourceKnownHostsServerKeyVerifier(new ByteArrayResource(knownHosts.getBytes()));

		var address = new SshdSocketAddress(host, 22);
		ClientSession session = mock(RETURNS_DEEP_STUBS);
		when(session.getFactoryManager().getRandomFactory()).thenReturn((Factory) JceRandomFactory.INSTANCE);
		when(session.getConnectAddress()).thenReturn(address);

		assertThat(verifier.verifyServerKey(session, address, key))
				.isFalse();
	}

	@Test
	@SuppressWarnings({"unchecked", "rawtypes"})
	void unsupportedKeyTypeEntryIsSkippedAndValidEntriesStillLoad() throws GeneralSecurityException {
		String unsupportedHost = "unsupported.example.com";
		String supportedHost = "supported.example.com";

		PublicKey validKey = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPublic();
		String encodedValidKey = PublicKeyEntry.toString(validKey);
		String base64KeyData = encodedValidKey.substring(encodedValidKey.indexOf(' ') + 1);

		String knownHosts =
				unsupportedHost + " ssh-unsupported " + base64KeyData + "\n"
						+ supportedHost + " " + encodedValidKey + "\n";

		ResourceKnownHostsServerKeyVerifier verifier =
				new ResourceKnownHostsServerKeyVerifier(
						new ByteArrayResource(knownHosts.getBytes(StandardCharsets.UTF_8)));

		var supportedAddress = new SshdSocketAddress(supportedHost, 22);
		ClientSession supportedSession = mock(RETURNS_DEEP_STUBS);
		when(supportedSession.getFactoryManager().getRandomFactory())
				.thenReturn((Factory) JceRandomFactory.INSTANCE);
		when(supportedSession.getConnectAddress()).thenReturn(supportedAddress);

		assertThat(verifier.verifyServerKey(supportedSession, supportedAddress, validKey))
				.isTrue();

		var unsupportedAddress = new SshdSocketAddress(unsupportedHost, 22);
		ClientSession unsupportedSession = mock(RETURNS_DEEP_STUBS);
		when(unsupportedSession.getFactoryManager().getRandomFactory())
				.thenReturn((Factory) JceRandomFactory.INSTANCE);
		when(unsupportedSession.getConnectAddress()).thenReturn(unsupportedAddress);

		assertThat(verifier.verifyServerKey(unsupportedSession, unsupportedAddress, validKey))
				.isFalse();
	}

	private static Map<SshdSocketAddress, KnownHostEntry> loadEntries(Path file) throws IOException {
		Collection<KnownHostEntry> entries = KnownHostEntry.readKnownHostEntries(file);
		if (GenericUtils.isEmpty(entries)) {
			return Collections.emptyMap();
		}

		Map<SshdSocketAddress, KnownHostEntry> hostsMap = new TreeMap<>(SshdSocketAddress.BY_HOST_AND_PORT);
		for (KnownHostEntry entry : entries) {
			String line = entry.getConfigLine();
			// extract hosts
			int pos = line.indexOf(' ');
			String patterns = line.substring(0, pos);
			if (entry.getHashedEntry() != null) {
				hostsMap.put(new SshdSocketAddress(HASHED_HOST, 0), entry);
			}
			else {
				String[] addrs = GenericUtils.split(patterns, ',');
				for (String a : addrs) {
					int port = 0;
					if (a.charAt(0) == HostPatternsHolder.NON_STANDARD_PORT_PATTERN_ENCLOSURE_START_DELIM) {
						pos = a.indexOf(HostPatternsHolder.NON_STANDARD_PORT_PATTERN_ENCLOSURE_END_DELIM, 1);

						port = Integer.parseInt(a.substring(pos + 2));
						a = a.substring(1, pos);
					}
					hostsMap.put(new SshdSocketAddress(a, port), entry);
				}
			}
		}

		return hostsMap;
	}

	static boolean isDefaultKnownHostsFilePresent() {
		return KnownHostEntry.getDefaultKnownHostsFile().toFile().exists();
	}

}
