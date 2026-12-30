/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ip.tcp.connection;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;
import java.security.GeneralSecurityException;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;

import org.jspecify.annotations.Nullable;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.log.LogAccessor;
import org.springframework.util.Assert;

/**
 * Implementation of {@link TcpNioConnectionSupport} for SSL NIO connections.
 *
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 2.2
 *
 */
public class DefaultTcpNioSSLConnectionSupport extends AbstractTcpConnectionSupport implements TcpNioConnectionSupport {

	private static final LogAccessor LOGGER = new LogAccessor(DefaultTcpNioSSLConnectionSupport.class);

	private final SSLContext sslContext;

	private final boolean sslVerifyHost;

	/**
	 * Create an instance with host verification enabled.
	 * @param sslContextSupport the ssl context support.
	 */
	public DefaultTcpNioSSLConnectionSupport(TcpSSLContextSupport sslContextSupport) {
		this(sslContextSupport, true);
	}

	/**
	 * Create an instance.
	 * @param sslContextSupport the ssl context support.
	 * @param sslVerifyHost true to verify the host during handshake.
	 * Applies to client connections only; servers authenticate clients through the trust store.
	 * @since 5.0.8
	 */
	public DefaultTcpNioSSLConnectionSupport(TcpSSLContextSupport sslContextSupport, boolean sslVerifyHost) {
		Assert.notNull(sslContextSupport, "TcpSSLContextSupport must not be null");
		try {
			this.sslContext = sslContextSupport.getSSLContext();
		}
		catch (GeneralSecurityException | IOException e) {
			throw new IllegalArgumentException("Invalid TcpSSLContextSupport - it failed to provide an SSLContext", e);
		}
		Assert.notNull(this.sslContext, "SSLContext retrieved from context support must not be null");
		this.sslVerifyHost = sslVerifyHost;
	}

	/**
	 * Creates a {@link TcpNioSSLConnection}.
	 */
	@Override
	public TcpNioConnection createNewConnection(SocketChannel socketChannel, boolean server, boolean lookupHost,
			@Nullable ApplicationEventPublisher applicationEventPublisher, @Nullable String connectionFactoryName) {

		SSLEngine sslEngine = createSslEngine(socketChannel, server);
		TcpNioSSLConnection tcpNioSSLConnection;
		if (isPushbackCapable()) {
			tcpNioSSLConnection = new PushBackTcpNioSSLConnection(socketChannel, server, lookupHost,
					applicationEventPublisher, connectionFactoryName, sslEngine, getPushbackBufferSize());
		}
		else {
			tcpNioSSLConnection = new TcpNioSSLConnection(socketChannel, server, lookupHost, applicationEventPublisher,
					connectionFactoryName, sslEngine);
		}
		tcpNioSSLConnection.init();
		return tcpNioSSLConnection;
	}

	/**
	 * Create the {@link SSLEngine} for a new connection.
	 * A client engine is created with the peer host and port, which hostname verification
	 * and SNI need; the host is the one the client connection factory connected to.
	 * @param socketChannel the channel.
	 * @param server true if this is a server connection.
	 * @return the engine.
	 */
	private SSLEngine createSslEngine(SocketChannel socketChannel, boolean server) {
		InetSocketAddress remoteAddress = server ? null : remoteAddress(socketChannel);
		SSLEngine sslEngine = remoteAddress != null
				? this.sslContext.createSSLEngine(remoteAddress.getHostString(), remoteAddress.getPort())
				: this.sslContext.createSSLEngine();
		if (this.sslVerifyHost && !server) {
			SSLParameters sslParameters = sslEngine.getSSLParameters();
			// HTTPS works for any TCP connection.
			// It checks SAN (Subject Alternative Name) as well as CN.
			sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
			sslEngine.setSSLParameters(sslParameters);
		}
		postProcessSSLEngine(sslEngine);
		return sslEngine;
	}

	private static @Nullable InetSocketAddress remoteAddress(SocketChannel socketChannel) {
		// The channel keeps the unresolved address the client connection factory connected to,
		// so getHostString() returns the configured host (needed for hostname verification and SNI);
		// do not resolve it again.
		try {
			return socketChannel.getRemoteAddress() instanceof InetSocketAddress inetSocketAddress
					? inetSocketAddress
					: null;
		}
		catch (IOException ex) {
			LOGGER.debug(ex, "Could not obtain the remote address; creating the SSLEngine without a peer host");
			return null;
		}
	}

	/**
	 * Subclasses can post-process the ssl engine (set properties).
	 * Invoked after the endpoint identification algorithm has been applied,
	 * so any {@link SSLParameters} changes made here take precedence.
	 * @param sslEngine the engine.
	 * @since 4.3.7
	 */
	protected void postProcessSSLEngine(SSLEngine sslEngine) {
		// NOSONAR (empty)
	}

	private static final class PushBackTcpNioSSLConnection extends TcpNioSSLConnection {

		private final int pushbackBufferSize;

		private final String connectionId;

		private volatile @Nullable PushbackInputStream pushbackStream;

		private volatile @Nullable InputStream wrapped;

		PushBackTcpNioSSLConnection(SocketChannel socketChannel, boolean server, boolean lookupHost,
				@Nullable ApplicationEventPublisher applicationEventPublisher, @Nullable String connectionFactoryName,
				SSLEngine sslEngine,
				int bufferSize) {

			super(socketChannel, server, lookupHost, applicationEventPublisher, connectionFactoryName, sslEngine);
			this.pushbackBufferSize = bufferSize;
			this.connectionId = "pushback:" + super.getConnectionId();
		}

		@Override
		protected InputStream inputStream() {
			InputStream wrappedStream = super.inputStream();
			// It shouldn't be possible for the wrapped stream to change but, just in case...
			PushbackInputStream pushbackStreamToUse = this.pushbackStream;
			if (pushbackStreamToUse == null || !wrappedStream.equals(this.wrapped)) {
				pushbackStreamToUse = new PushbackInputStream(wrappedStream, this.pushbackBufferSize);
				this.pushbackStream = pushbackStreamToUse;
				this.wrapped = wrappedStream;
			}
			return pushbackStreamToUse;
		}

		@Override
		public String getConnectionId() {
			return this.connectionId;
		}

	}

}
