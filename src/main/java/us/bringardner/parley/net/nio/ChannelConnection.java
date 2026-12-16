package us.bringardner.parley.net.nio;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import us.bringardner.parley.core.hub.AbstractHubConnection;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubDirection;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.hub.HubTlsRole;
import us.bringardner.parley.io.compress.Compression;

/**
 * A {@link HubConnection} on a {@link NioConnection}: the NioConnection moves the bytes and does TLS and compression,
 * this class gives it the hub's contract. Events, decoder, streams and timers come from {@link AbstractHubConnection}, so
 * they behave as they do on every hub. Nothing outside the hub sees the NioConnection.
 */
class ChannelConnection extends AbstractHubConnection {

	private static final int BUFFER_FULL = 1;
	private static final int THROTTLED = 2;

	private final ChannelHub hub;
	private final HubOwner owner;
	private volatile NioConnection nio;

	// the TLS the next engine is made for; set by startTls (or the listener's/connect's secure flag) before the engine is asked for
	private final Object tlsLock = new Object();
	private HubTlsProfile profile;
	private HubTlsRole role;
	private String resumeHost;
	private int resumePort;

	// reasons the channel is not being read: buffer full, throttled
	private int pauseReasons;
	private long throttle;
	private long windowStart;
	private long windowBytes;

	ChannelConnection(ChannelHub hub, ChannelListener listener, HubDirection direction, SocketAddress local,
			SocketAddress remote, String remoteHostGiven, Executor executor, ScheduledExecutorService scheduler) {
		super(hub.nextId(), listener, direction, hostOf(local), portOf(local),
				remoteHostGiven != null ? remoteHostGiven : hostOf(remote), portOf(remote), executor, scheduler);
		this.hub = hub;
		this.owner = hub.getOwner();
	}

	private static String hostOf(SocketAddress a) {
		if (a instanceof InetSocketAddress) {
			InetSocketAddress i = (InetSocketAddress) a;
			return i.getAddress() != null ? i.getAddress().getHostAddress() : i.getHostString();
		}
		return String.valueOf(a);
	}

	private static int portOf(SocketAddress a) {
		return a instanceof InetSocketAddress ? ((InetSocketAddress) a).getPort() : -1;
	}

	/** @return what the NioConnection tells this connection */
	INioHandler handler() {
		return new INioHandler() {
			@Override
			public void onMessage(INioConnection connection, ByteBuffer frame) {
				byte[] bytes = new byte[frame.remaining()];
				frame.get(bytes);
				addAndThrottle(bytes.length);
				received(bytes);
			}

			@Override
			public void onError(INioConnection connection, Throwable error) {
				failed(error);
			}

			@Override
			public void onClose(INioConnection connection) {
				inputEnded();
			}
		};
	}

	/** Make the processor and start delivering events. */
	void activateWith(us.bringardner.parley.core.hub.HubProcessorFactory factory) {
		activate(factory.create(this));
	}

	void bind(NioConnection connection) {
		this.nio = connection;
	}

	/** TLS from the first byte: the listener's secure flag, or a connect with secure=true. */
	void planImplicitTls() throws IOException {
		synchronized (tlsLock) {
			profile = profileOrFail();
			role = getDirection() == HubDirection.OUTBOUND ? HubTlsRole.CLIENT : HubTlsRole.SERVER;
		}
	}

	private HubTlsProfile profileOrFail() throws IOException {
		HubTlsProfile p = owner == null ? null : owner.getTlsProfile(getListener());
		if (p == null) {
			throw new IOException("No TLS profile");
		}
		return p;
	}

	/** Called by the NioConnection when TLS starts: makes the engine for the plan. */
	SSLEngine createEngine() throws IOException {
		HubTlsProfile p;
		HubTlsRole r;
		String host;
		int port;
		synchronized (tlsLock) {
			p = profile;
			r = role;
			host = resumeHost != null ? resumeHost : getRemoteHost();
			port = resumeHost != null ? resumePort : getRemotePort();
		}
		if (p == null || r == null) {
			throw new IOException("TLS was not planned for this connection");
		}
		SSLContext ctx = p.getSslContext();
		SSLEngine engine = r == HubTlsRole.SERVER ? TlsLayer.serverEngine(ctx, p.isClientAuthRequired())
				: TlsLayer.clientEngine(ctx, host, port, p.isHostnameVerified());
		if (r == HubTlsRole.SERVER && !p.isClientAuthRequired() && p.isClientAuthWanted()) {
			engine.setWantClientAuth(true);
		}
		if (p.getProtocols() != null) {
			engine.setEnabledProtocols(p.getProtocols());
		}
		if (p.getCipherSuites() != null) {
			engine.setEnabledCipherSuites(p.getCipherSuites());
		}
		return engine;
	}

	// ---- transport

	@Override
	protected void sendBytes(byte[] data, int offset, int length) throws IOException {
		// the NioConnection keeps the buffer until it is sent, so it gets its own copy
		nio.write(ByteBuffer.wrap(Arrays.copyOfRange(data, offset, offset + length)));
	}

	@Override
	protected void closeTransport() {
		nio.close();
	}

	@Override
	protected void flushThenClose() {
		nio.closeAfterFlush();
	}

	@Override
	protected void pauseTransport() {
		setPauseReason(BUFFER_FULL, true);
	}

	@Override
	protected void resumeTransport() {
		setPauseReason(BUFFER_FULL, false);
	}

	private void setPauseReason(int reason, boolean on) {
		boolean pause;
		synchronized (tlsLock) {
			int was = pauseReasons;
			pauseReasons = on ? was | reason : was & ~reason;
			if ((was == 0) == (pauseReasons == 0)) {
				return;
			}
			pause = pauseReasons != 0;
		}
		if (pause) {
			nio.pauseReading();
		} else {
			nio.resumeReading();
		}
	}

	/** The input throttle: more than the limit in one second stops reading until the second is over. */
	private void addAndThrottle(int bytes) {
		long wait = 0;
		synchronized (tlsLock) {
			if (throttle <= 0) {
				return;
			}
			long now = System.currentTimeMillis();
			if (now - windowStart >= 1000) {
				windowStart = now;
				windowBytes = 0;
			}
			windowBytes += bytes;
			if (windowBytes >= throttle) {
				wait = Math.max(1, windowStart + 1000 - now);
			}
		}
		if (wait > 0) {
			setPauseReason(THROTTLED, true);
			nio.getReactor().schedule(() -> {
				setPauseReason(THROTTLED, false);
			}, wait);
		}
	}

	@Override
	public void setInputThrottle(long bytesPerSecond) {
		if (bytesPerSecond < 0) {
			throw new IllegalArgumentException("bytesPerSecond: " + bytesPerSecond);
		}
		synchronized (tlsLock) {
			throttle = bytesPerSecond;
			windowStart = 0;
			windowBytes = 0;
		}
		if (bytesPerSecond == 0) {
			setPauseReason(THROTTLED, false);
		}
	}

	@Override
	public long getInputThrottle() {
		synchronized (tlsLock) {
			return throttle;
		}
	}

	@Override
	protected void enterEvent() {
		hub.enterEvent();
	}

	@Override
	protected void leaveEvent() {
		hub.leaveEvent();
	}

	@Override
	protected void closed() {
		nio.close();
		hub.connectionClosed(this);
	}

	@Override
	public long getPendingBytes() {
		return nio.getPendingWriteBytes();
	}

	// ---- TLS

	@Override
	public void startTls(HubTlsRole wanted, HubConnection resume) throws IOException {
		if (!isOpen()) {
			throw new IOException("Connection is closed");
		}
		if (isSecure() || isTlsPending()) {
			throw new IOException("Connection is already secure");
		}
		HubTlsProfile p = profileOrFail();
		String rh = null;
		int rp = 0;
		if (resume != null) {
			if (!(resume instanceof ChannelConnection) || !resume.isSecure()) {
				throw new IOException("The connection to resume is not secure");
			}
			rh = resume.getRemoteHost();
			rp = resume.getRemotePort();
		}
		synchronized (tlsLock) {
			profile = p;
			role = wanted != null ? wanted : getDirection() == HubDirection.OUTBOUND ? HubTlsRole.CLIENT : HubTlsRole.SERVER;
			resumeHost = rh;
			resumePort = rp;
		}
		try {
			nio.startTls();
		} catch (IllegalStateException e) {
			throw new IOException(e.getMessage(), e);
		}
	}

	private boolean isTlsPending() {
		return nio.getSslSession() != null && !nio.isSecure();
	}

	@Override
	public void stopTls() throws IOException {
		try {
			nio.stopTls();
		} catch (IllegalStateException e) {
			throw new IOException(e.getMessage(), e);
		}
	}

	@Override
	public boolean isSecure() {
		NioConnection n = nio;
		return n != null && n.isSecure();
	}

	@Override
	public String getTlsProtocol() {
		SSLSession s = isSecure() ? nio.getSslSession() : null;
		return s == null ? null : s.getProtocol();
	}

	@Override
	public String getTlsCipherSuite() {
		SSLSession s = isSecure() ? nio.getSslSession() : null;
		return s == null ? null : s.getCipherSuite();
	}

	@Override
	public HubTlsRole getTlsRole() {
		if (!isSecure()) {
			return null;
		}
		synchronized (tlsLock) {
			return role;
		}
	}

	@Override
	public Certificate[] getPeerCertificates() {
		SSLSession s = isSecure() ? nio.getSslSession() : null;
		if (s == null) {
			return null;
		}
		try {
			return s.getPeerCertificates();
		} catch (SSLPeerUnverifiedException e) {
			return null;
		}
	}

	@Override
	public void startCompression() throws IOException {
		try {
			nio.startCompression(Compression.DEFLATE);
		} catch (IllegalStateException e) {
			throw new IOException(e.getMessage(), e);
		}
	}

	@Override
	public boolean isCompressed() {
		return nio.getCompression() != null;
	}
}
