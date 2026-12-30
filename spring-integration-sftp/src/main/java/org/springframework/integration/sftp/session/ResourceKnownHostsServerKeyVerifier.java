/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.sftp.session;

import java.io.IOException;
import java.net.SocketAddress;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.sshd.client.config.hosts.KnownHostEntry;
import org.apache.sshd.client.keyverifier.KnownHostsServerKeyVerifier;
import org.apache.sshd.client.keyverifier.ServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.apache.sshd.common.util.GenericUtils;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.jspecify.annotations.Nullable;

import org.springframework.core.io.Resource;
import org.springframework.util.Assert;

/**
 * A {@link ServerKeyVerifier} implementation for a {@link Resource} abstraction.
 * The logic is similar to the {@link KnownHostsServerKeyVerifier}, but in read-only mode.
 *
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author Seunghyeon An
 *
 * @since 6.0
 *
 * @see KnownHostsServerKeyVerifier
 */
public class ResourceKnownHostsServerKeyVerifier implements ServerKeyVerifier {

	private static final Log logger = LogFactory.getLog(ResourceKnownHostsServerKeyVerifier.class);

	private final Supplier<Collection<KnownHostsServerKeyVerifier.HostEntryPair>> keysSupplier;

	public ResourceKnownHostsServerKeyVerifier(Resource knownHostsResource) {
		Assert.notNull(knownHostsResource, "'knownHostsResource' must not be null");
		this.keysSupplier = GenericUtils.memoizeLock(getKnownHostSupplier(knownHostsResource));
	}

	@Override
	public boolean verifyServerKey(ClientSession clientSession, SocketAddress remoteAddress, PublicKey serverKey) {
		Collection<KnownHostsServerKeyVerifier.HostEntryPair> knownHosts = this.keysSupplier.get();
		List<KnownHostsServerKeyVerifier.HostEntryPair> matches =
				findKnownHostEntries(clientSession, remoteAddress, knownHosts);

		if (matches.isEmpty()) {
			return false;
		}

		String serverKeyType = KeyUtils.getKeyType(serverKey);

		boolean foundMatch = false;

		for (KnownHostsServerKeyVerifier.HostEntryPair match : matches) {
			KnownHostEntry hostEntry = match.getHostEntry();
			if (serverKeyType.equals(hostEntry.getKeyEntry().getKeyType())
					&& KeyUtils.compareKeys(match.getServerKey(), serverKey)) {

				// Immediate fail: A revoked entry overrides any non-revoked entry
				if ("revoked".equals(hostEntry.getMarker())) {
					return false;
				}
				foundMatch = true;
			}
		}
		return foundMatch;
	}

	private static Supplier<Collection<KnownHostsServerKeyVerifier.HostEntryPair>> getKnownHostSupplier(
			Resource knownHostsResource) {

		return () -> {
			try {
				Collection<KnownHostEntry> entries =
						KnownHostEntry.readKnownHostEntries(knownHostsResource.getInputStream(), true);
				List<KnownHostsServerKeyVerifier.HostEntryPair> keys = new ArrayList<>(entries.size());
				for (KnownHostEntry entry : entries) {
					PublicKey key = resolveHostKey(entry);
					if (key != null) {
						keys.add(new KnownHostsServerKeyVerifier.HostEntryPair(entry, key));
					}
					else if (logger.isDebugEnabled()) {
						logger.debug("Skipping known host entry with unsupported key type: "
								+ entry.getKeyEntry().getKeyType());
					}
				}
				return keys;
			}
			catch (Exception ex) {
				logger.warn("Known hosts cannot be loaded from the: " + knownHostsResource, ex);
				return Collections.emptyList();
			}
		};
	}

	private static @Nullable PublicKey resolveHostKey(KnownHostEntry entry) throws IOException, GeneralSecurityException {
		AuthorizedKeyEntry authEntry = entry.getKeyEntry();
		Assert.notNull(authEntry, () -> "No key extracted from " + entry);
		return authEntry.resolvePublicKey(null, PublicKeyEntryResolver.IGNORING);
	}

	private static List<KnownHostsServerKeyVerifier.HostEntryPair> findKnownHostEntries(
			ClientSession clientSession, SocketAddress remoteAddress,
			Collection<KnownHostsServerKeyVerifier.HostEntryPair> knownHosts) {

		if (GenericUtils.isEmpty(knownHosts)) {
			return Collections.emptyList();
		}

		Collection<SshdSocketAddress> candidates = resolveHostNetworkIdentities(clientSession, remoteAddress);

		if (GenericUtils.isEmpty(candidates)) {
			return Collections.emptyList();
		}

		List<KnownHostsServerKeyVerifier.HostEntryPair> matches = new ArrayList<>(knownHosts.size());
		for (KnownHostsServerKeyVerifier.HostEntryPair match : knownHosts) {
			KnownHostEntry entry = match.getHostEntry();
			for (SshdSocketAddress host : candidates) {
				if (entry.isHostMatch(host.getHostName(), host.getPort())) {
					matches.add(match);
					break;
				}
			}
		}

		return matches;
	}

	private static Collection<SshdSocketAddress> resolveHostNetworkIdentities(
			ClientSession clientSession, SocketAddress remoteAddress) {
		/*
		 * NOTE !!! we do not resolve the fully-qualified name to avoid long DNS timeouts.
		 * Instead, we use the reported peer address and the original connection target host
		 */
		Collection<SshdSocketAddress> candidates = new TreeSet<>(SshdSocketAddress.BY_HOST_AND_PORT);
		candidates.add(SshdSocketAddress.toSshdSocketAddress(remoteAddress));
		SocketAddress connectAddress = clientSession.getConnectAddress();
		candidates.add(SshdSocketAddress.toSshdSocketAddress(connectAddress));
		return candidates;
	}

}
