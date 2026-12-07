/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ftp.session;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;

import javax.net.SocketFactory;

import org.jspecify.annotations.Nullable;

import org.springframework.util.Assert;

/**
 * A {@link SocketFactory} for sockets tunneled through an HTTP proxy with the {@code CONNECT} method.
 * <p>
 * <b>This is a workaround for a JDK problem, and it should be removed when the problem is fixed
 * in the JDK versions supported by the framework.</b>
 * <p>
 * The {@link org.apache.commons.net.ftp.FTPClient#setProxy(Proxy)} installs a
 * {@link org.apache.commons.net.DefaultSocketFactory} which just creates a {@code new Socket(proxy)}.
 * For a {@link Proxy.Type#HTTP} proxy, the JDK tunnels such a socket in the
 * {@code java.net.HttpConnectSocketImpl}, which delegates the {@code CONNECT} request
 * to an internal {@code HttpURLConnection}.
 * That connection parses the response of the proxy through a {@code BufferedInputStream},
 * and then the raw socket is taken from it via reflection, while the buffer is discarded.
 * Any bytes the target server has sent right after the tunnel is established, and which have been read
 * into that buffer together with the proxy response, are lost.
 * For a protocol where the server speaks first, like the {@code 220} greeting of FTP on the control
 * connection, the client then waits for the greeting until the timeout:
 * {@code IOException: Timed out waiting for initial connect reply}.
 * The failure is random: it depends on whether the proxy response and the greeting arrive in the same read.
 * <p>
 * This factory performs the {@code CONNECT} handshake itself and reads the response of the proxy
 * byte by byte, up to the end of its headers, so nothing after the response is consumed.
 * The {@link org.apache.commons.net.ftp.FTPHTTPClient} works the same way, but it is not an
 * {@link org.apache.commons.net.ftp.FTPSClient}, therefore it cannot serve the FTPS session factory.
 * <p>
 * The {@link org.apache.commons.net.ftp.FTPSClient} replaces the socket factory on the {@code PROT} command
 * and opens its data connections with the {@code new Socket(getProxy())} instead.
 * Those data connections are not affected by the JDK problem: there the client speaks first (TLS handshake).
 * <p>
 * The proxy credentials are not supported.
 *
 * @author Artem Bilan
 *
 * @since 7.2.1
 */
class HttpConnectSocketFactory extends SocketFactory {

	private static final int MAX_RESPONSE_HEADERS_LENGTH = 8192;

	private final InetSocketAddress proxyAddress;

	HttpConnectSocketFactory(Proxy proxy) {
		Assert.isTrue(Proxy.Type.HTTP.equals(proxy.type()), () -> "An HTTP proxy is required. Was: " + proxy);
		this.proxyAddress = (InetSocketAddress) proxy.address();
	}

	@Override
	public Socket createSocket() {
		return new HttpConnectSocket(this.proxyAddress);
	}

	@Override
	public Socket createSocket(String host, int port) throws IOException {
		Socket socket = createSocket();
		socket.connect(new InetSocketAddress(host, port));
		return socket;
	}

	@Override
	public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
		Socket socket = createSocket();
		socket.bind(new InetSocketAddress(localHost, localPort));
		socket.connect(new InetSocketAddress(host, port));
		return socket;
	}

	@Override
	public Socket createSocket(InetAddress host, int port) throws IOException {
		Socket socket = createSocket();
		socket.connect(new InetSocketAddress(host, port));
		return socket;
	}

	@Override
	public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
			throws IOException {

		Socket socket = createSocket();
		socket.bind(new InetSocketAddress(localAddress, localPort));
		socket.connect(new InetSocketAddress(address, port));
		return socket;
	}

	/**
	 * The socket connected to the proxy, which tunnels to the target on {@link #connect(SocketAddress, int)}.
	 * It reports the target as its remote end, the same way the {@code java.net.HttpConnectSocketImpl} does,
	 * so the FTP client can verify the data connections against the control connection
	 * and resolve the passive host against the actual server.
	 */
	private static final class HttpConnectSocket extends Socket {

		private final InetSocketAddress proxyAddress;

		private @Nullable InetSocketAddress target;

		HttpConnectSocket(InetSocketAddress proxyAddress) {
			// Connect to the HTTP proxy directly: the default 'Socket()' would consult the 'ProxySelector'.
			super(Proxy.NO_PROXY);
			this.proxyAddress = proxyAddress;
		}

		@Override
		public void connect(SocketAddress endpoint, int timeout) throws IOException {
			Assert.isInstanceOf(InetSocketAddress.class, endpoint, "Only InetSocketAddress is supported");
			InetSocketAddress targetAddress = (InetSocketAddress) endpoint;
			InetSocketAddress proxy = this.proxyAddress;
			if (proxy.isUnresolved()) {
				proxy = new InetSocketAddress(proxy.getHostString(), proxy.getPort());
			}
			super.connect(proxy, timeout);
			int originalSoTimeout = getSoTimeout();
			try {
				if (timeout > 0) {
					setSoTimeout(timeout);
				}
				tunnel(targetAddress);
				setSoTimeout(originalSoTimeout);
			}
			catch (IOException ex) {
				close();
				throw ex;
			}
			this.target = targetAddress;
		}

		private void tunnel(InetSocketAddress targetAddress) throws IOException {
			// Same as the 'java.net.HttpConnectSocketImpl': tunnel to the already resolved address,
			// so the proxy connects to the same server as reported by the 'getInetAddress()'.
			String host = targetAddress.isUnresolved()
					? targetAddress.getHostString()
					: targetAddress.getAddress().getHostAddress();
			if (host.indexOf(':') >= 0) {
				host = "[" + host + "]";
			}
			String authority = host + ":" + targetAddress.getPort();
			OutputStream out = super.getOutputStream();
			out.write(("CONNECT " + authority + " HTTP/1.1\r\nHost: " + authority + "\r\n\r\n")
					.getBytes(StandardCharsets.ISO_8859_1));
			out.flush();

			String headers = readResponseHeaders(super.getInputStream());
			int endOfStatusLine = headers.indexOf("\r\n");
			String statusLine = endOfStatusLine >= 0 ? headers.substring(0, endOfStatusLine) : headers;
			String[] statusParts = statusLine.split(" ", 3);
			if (statusParts.length < 2 || !statusParts[0].startsWith("HTTP/") || !statusParts[1].startsWith("2")) {
				String message = "Unable to tunnel to '" + authority + "' through the proxy '"
						+ this.proxyAddress + "': " + statusLine;
				if (statusParts.length > 1 && "407".equals(statusParts[1])) {
					message += ". The proxy credentials are supported only by the 'FtpHttpProxySessionFactory'";
				}
				throw new IOException(message);
			}
		}

		/**
		 * Read the response up to (including) the empty line after the headers, one byte at a time,
		 * to not consume any data which follows the response in the tunnel.
		 * This is exactly what the {@code java.net.HttpConnectSocketImpl} fails to do.
		 */
		private String readResponseHeaders(InputStream in) throws IOException {
			ByteArrayOutputStream response = new ByteArrayOutputStream();
			int matched = 0;
			while (matched < 4) {
				int next = in.read();
				if (next < 0) {
					throw new IOException("The proxy '" + this.proxyAddress + "' closed the connection; response: "
							+ response.toString(StandardCharsets.ISO_8859_1));
				}
				response.write(next);
				if (response.size() > MAX_RESPONSE_HEADERS_LENGTH) {
					throw new IOException("The response headers from the proxy '" + this.proxyAddress
							+ "' exceed " + MAX_RESPONSE_HEADERS_LENGTH + " bytes");
				}
				boolean expectedCr = matched % 2 == 0;
				if (next == (expectedCr ? '\r' : '\n')) {
					matched++;
				}
				else {
					matched = next == '\r' ? 1 : 0;
				}
			}
			return response.toString(StandardCharsets.ISO_8859_1);
		}

		@Override
		public @Nullable InetAddress getInetAddress() {
			return this.target != null ? this.target.getAddress() : super.getInetAddress();
		}

		@Override
		public int getPort() {
			return this.target != null ? this.target.getPort() : super.getPort();
		}

		@Override
		public @Nullable SocketAddress getRemoteSocketAddress() {
			return this.target != null ? this.target : super.getRemoteSocketAddress();
		}

	}

}
