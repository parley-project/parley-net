/**
 * <PRE>
 *
 * Copyright Tony Bringardner 1998, 2026 <A href="http://bringardner.com/tony">Tony Bringardner</A>
 *
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *
 *
 *	@author Tony Bringardner
 *
 *
 */
package us.bringardner.parley.net.nio;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.Map;
import java.util.Objects;
import java.util.Arrays;
import java.util.function.Supplier;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.LogContext;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.io.IoUtils;
import us.bringardner.parley.io.compress.Compression;
import us.bringardner.parley.io.compress.StreamEncoder;
import us.bringardner.parley.io.compress.StreamDecoder;
import us.bringardner.parley.net.server.InputThrottle;
import us.bringardner.parley.net.server.LoginFailures;
import us.bringardner.parley.net.server.SessionLog;
import us.bringardner.parley.net.server.SessionState;

/**
 * A connection on a non-blocking SocketChannel, served by one {@link NioReactor}.
 * <p>
 * The reactor thread does all the channel I/O: it reads into the input buffer, and sends
 * what write() queued. The input is split into frames by the decoder and passed to the
 * handler through a serial dispatcher, so a connection's handler calls never overlap and
 * stay in order, whether they run on the reactor thread or on a handler executor.
 * <p>
 * TLS is optional: from the first byte (a secure server or client), or started later with
 * {@link #startTls()} (STARTTLS, AUTH TLS). The handler sees plain text either way.
 * <p>
 * Created by {@link NioServer} and {@link NioClient}.
 *
 * @author Tony Bringardner
 */
public class NioConnection extends BaseObject implements INioConnection {

	public static final int DEFAULT_INITIAL_INPUT_BUFFER = 8*1024;
	public static final int DEFAULT_MAX_INPUT_BUFFER = 1024*1024;

	private static final AtomicLong NEXT_ID = new AtomicLong();
	// Queued by startTls(): output after it is encrypted. Compared by identity.
	private static final ByteBuffer START_TLS = ByteBuffer.allocate(0);
	// Queued by stopTls(): everything before it is sent encrypted, then close_notify; after it, clear text
	private static final ByteBuffer STOP_TLS = ByteBuffer.allocate(0);

	private final long id = NEXT_ID.incrementAndGet();
	/** The ID in front of this session's log lines; null for a client connection */
	private final String sessionId;
	/** The session's ID, why it is closing, who is asking and who is logged in, failed logins */
	private final SessionState session = new SessionState();
	/** Set while a handler call runs that closes the connection by default (onIdle, onDeadline) */
	private volatile String closingBecause;
	private final SocketChannel channel;
	private final NioReactor reactor;
	private final NioServer server;
	private final INioHandler handler;
	private final SerialExecutor dispatcher;
	private int maxInputBuffer;
	private final long maxIdleTime;
	private final Map<String,Object> attributes = new ConcurrentHashMap<String, Object>();
	private volatile IFrameDecoder decoder;
	private volatile SelectionKey key;
	private volatile CompletableFuture<INioConnection> connectFuture;
	private final TlsLayer.EngineFactory engineFactory;
	// Set (under inLock) when TLS starts: from then on the input is decrypted
	private volatile TlsLayer tls;
	// The output passed the START_TLS marker (or TLS from the start). Reactor thread only.
	private boolean outputTls;
	// The handler has had onConnect (with implicit TLS, after the handshake)
	private volatile boolean appConnected;

	// Set (under outOrder) by startCompression: what is written from then on is compressed
	private volatile StreamEncoder compressOut;
	private volatile InflatingDecoder compressIn;
	private volatile Compression compression;

	// Input: written by the reactor, decoded by the dispatcher. Guarded by inLock.
	// At rest the buffer is ready for put(), the bytes from readIndex to position are not decoded yet.
	private final ReentrantLock inLock = new ReentrantLock();
	// Held by the dispatcher while it takes a frame and hands it to the handler, so that a start of TLS by
	// another thread can ask the handler for what it has not used (startTls(Supplier)). Taken before inLock.
	private final ReentrantLock deliveryLock = new ReentrantLock();
	// The first byte of a TLS handshake record
	private static final byte TLS_HANDSHAKE = 22;
	private ByteBuffer in;
	private volatile int readGrowthLimit;
	private int readIndex;
	// The buffer is full at its maximum size, reading waits for the dispatcher to make room
	//  volatile: also read (without the lock) by the reactor's idle check
	private volatile boolean inputFull;

	// Output: queued by any thread, written by the reactor
	private final Queue<ByteBuffer> out = new ConcurrentLinkedQueue<ByteBuffer>();
	/**
	 * Held while data or the START_TLS marker goes into {@link #out}, and while startTls sets
	 * {@link #tls}: a write by a thread that sees TLS started is queued after the marker, so it is
	 * encrypted.
	 */
	private final Object outOrder = new Object();
	private final AtomicLong pendingWriteBytes = new AtomicLong();
	private final AtomicBoolean flushScheduled = new AtomicBoolean();
	private final AtomicBoolean processScheduled = new AtomicBoolean();
	private final AtomicBoolean closed = new AtomicBoolean();
	private volatile boolean closeAfterFlush;
	private volatile boolean connected;
	private volatile boolean readingPaused;
	/** After a refused login: nothing is sent until the failure delay has passed */
	private volatile boolean outputHeld;
	/** After a refused login: nothing is read until the delay has passed (for good once too many) */
	private volatile boolean inputHeld;
	/** The input throttle (null: none); a message that has to wait for it is kept in pendingFrame, and nothing is read meanwhile */
	private volatile InputThrottle throttle;
	private volatile boolean throttleHeld;
	/** Which throttle hold is the latest; an older hold's end is ignored. Changed under the connection's lock. */
	private int throttleGeneration;
	/** A frame the throttle made wait: it is the next one handled. Set and taken on the dispatcher. */
	private volatile ByteBuffer pendingFrame;
	/** Which hold is the latest; an older hold's end is ignored. Changed on the dispatcher. */
	private volatile int holdGeneration;
	private volatile boolean idleNotified;
	//  setDeadline: when it passes (0 = none); each set or clear is a new generation, so an
	//  onDeadline already queued for an older deadline is dropped
	private final java.util.concurrent.atomic.AtomicLong deadline = new java.util.concurrent.atomic.AtomicLong();
	private volatile int deadlineGeneration;
	//  The frame time limit (0 = none), and since when an incomplete frame has waited (0 = none):
	//  decrypted bytes in the input buffer, or an incomplete TLS record
	private volatile long frameTimeout;
	private volatile long partialSince;
	private volatile long tlsPartialSince;
	// The peer closed its side, stop selecting OP_READ (EOF stays readable)
	private volatile boolean inputShutdown;

	private volatile SocketAddress remoteAddress;
	private volatile SocketAddress localAddress;
	private volatile long connectTime;
	private volatile long lastReadTime;
	private volatile long lastWriteTime;
	// Only changed on the reactor thread
	private volatile long bytesIn;
	private volatile long bytesOut;

	/**
	 * @param channel a non-blocking channel, connected or connecting
	 * @param reactor the reactor that will serve it
	 * @param server the server that accepted it, null for a client connection
	 * @param handler receives the events
	 * @param decoder splits the input into frames
	 * @param handlerExecutor runs the handler calls, null to run them on the reactor thread
	 * @param initialInputBuffer starting size of the input buffer
	 * @param maxInputBuffer the input buffer grows up to this, it must hold the largest frame
	 * @param maxIdleTime ms without reads or writes before onIdle, 0 = never
	 * @param engineFactory makes the SSLEngine when TLS starts, null if TLS isn't available
	 * @param implicitTls true for TLS from the first byte (needs engineFactory)
	 * @throws IOException if implicit TLS is asked for and the engine can't be made
	 */
	NioConnection(SocketChannel channel, NioReactor reactor, NioServer server, INioHandler handler, IFrameDecoder decoder,
			Executor handlerExecutor, int initialInputBuffer, int maxInputBuffer, long maxIdleTime,
			TlsLayer.EngineFactory engineFactory, boolean implicitTls) throws IOException {
		this.channel = Objects.requireNonNull(channel, "channel");
		this.reactor = Objects.requireNonNull(reactor, "reactor");
		this.handler = Objects.requireNonNull(handler, "handler");
		this.decoder = Objects.requireNonNull(decoder, "decoder");
		this.server = server;
		// a server's connection is a session: its ID is in front of everything logged for it
		this.sessionId = server == null ? null : SessionLog.id(server.getName(), id);
		this.session.setId(sessionId);
		this.dispatcher = new SerialExecutor(handlerExecutor);
		this.maxInputBuffer = Math.max(1, maxInputBuffer);
		this.in = ByteBuffer.allocate(Math.max(1, Math.min(initialInputBuffer, this.maxInputBuffer)));
		this.maxIdleTime = maxIdleTime;
		this.connectTime = System.currentTimeMillis();
		this.engineFactory = engineFactory;
		if( implicitTls ) {
			if( engineFactory == null ) {
				throw new IllegalArgumentException("Implicit TLS needs an engine factory");
			}
			TlsLayer t = new TlsLayer(engineFactory.create(this));
			fitInputBuffer(t);
			tls = t;
			outputTls = true;
		}
	}

	// ------------------------------------------------------------------ INioConnection

	@Override
	public long getId() {
		return id;
	}

	@Override
	public SessionState getSession() {
		return session;
	}

	/**
	 * @return the ID in front of this session's log lines, the server's name and {@link #getId()}
	 *         ({@code DnsServer-17}); null for a client connection
	 * @since 2.0.0
	 */
	public String getSessionId() {
		return sessionId;
	}

	/** What this connection logs outside its handler's calls (TLS, idle checks) carries its ID too. */
	@Override
	protected String getLogContext() {
		return sessionId;
	}

	/**
	 * Before a handler call: this thread works for this session until the returned scope is closed.
	 * A client connection has no session ID and leaves the thread's ID as it is (null is returned,
	 * which try-with-resources accepts), so a session that makes a client call keeps its own ID.
	 */
	private LogContext.Scope enterSession() {
		return sessionId == null ? null : LogContext.enter(sessionId);
	}

	/**
	 * Says why the connection is being closed, for its "Disconnected" line. The first reason given is kept.
	 */
	void setCloseReason(String reason) {
		session.setCloseReason(reason);
	}

	@Override
	public SocketAddress getRemoteAddress() {
		SocketAddress ret = remoteAddress;
		if( ret == null ) {
			try {
				ret = remoteAddress = channel.getRemoteAddress();
			} catch (IOException e) {
				// closed
			}
		}
		return ret;
	}

	@Override
	public SocketAddress getLocalAddress() {
		SocketAddress ret = localAddress;
		if( ret == null ) {
			try {
				ret = localAddress = channel.getLocalAddress();
			} catch (IOException e) {
				// closed
			}
		}
		return ret;
	}

	@Override
	public boolean isOpen() {
		return !closed.get();
	}

	@Override
	public boolean isClientMode() {
		return server == null;
	}

	@Override
	public NioServer getServer() {
		return server;
	}

	@Override
	public INioHandler getHandler() {
		return handler;
	}

	/**
	 * @return the channel, for socket options. Don't read or write it directly.
	 */
	public SocketChannel getChannel() {
		return channel;
	}

	public NioReactor getReactor() {
		return reactor;
	}

	@Override
	public void startTls() throws IOException {
		startTls((byte[]) null);
	}

	/**
	 * Start TLS for a handler that keeps what it is given until something reads it: a TLS handshake that
	 * arrived in clear text mode, and is still unread there, goes to TLS. Anything else unread there is
	 * dropped, as clear text sent behind the command that started TLS.
	 *
	 * @param handlerUnread takes the handler's unread bytes; called once nothing more is being given to it
	 */
	void startTls(Supplier<byte[]> handlerUnread) throws IOException {
		deliveryLock.lock();
		try {
			byte[] unread = handlerUnread.get();
			ByteBuffer waiting = pendingFrame; // the frame the throttle made wait was not given yet
			if( waiting != null ) {
				pendingFrame = null;
				byte[] more = Arrays.copyOf(unread, unread.length+waiting.remaining());
				waiting.get(more, unread.length, waiting.remaining());
				unread = more;
			}
			startTls(unread.length > 0 && unread[0] == TLS_HANDSHAKE ? unread : null);
		} finally {
			deliveryLock.unlock();
		}
	}

	/** @param earlier TLS bytes that were already taken from the input, ahead of what it still holds; or null */
	private void startTls(byte[] earlier) throws IOException {
		if( closed.get() || closeAfterFlush ) {
			throw new ClosedChannelException();
		}
		if( engineFactory == null ) {
			throw new IOException("TLS is not available on this connection (no SSLContext)");
		}
		if( tls != null ) {
			throw new IllegalStateException("Can not negotiate a secure channel from a secure channel.");
		}
		TlsLayer t = new TlsLayer(engineFactory.create(this));
		inLock.lock();
		try {
			if( tls != null ) {
				throw new IllegalStateException("Can not negotiate a secure channel from a secure channel.");
			}
			// Bytes not decoded yet came after the command that started TLS: they are TLS records
			if( earlier != null ) {
				t.growNetIn(earlier.length);
				t.netIn.put(earlier);
			}
			int left = in.position()-readIndex;
			if( left > 0 ) {
				t.growNetIn(left);
				ByteBuffer view = in.duplicate();
				view.flip();
				view.position(readIndex);
				t.netIn.put(view);
			}
			in.clear();
			readIndex = 0;
			fitInputBuffer(t);
			// What is already queued goes out in clear text, the rest encrypted: the marker goes in
			// as TLS starts, so no write lands between the two
			synchronized (outOrder) {
				tls = t;
				out.add(START_TLS);
			}
		} finally {
			inLock.unlock();
		}
		reactor.execute(() -> {
			flush();
			readTls();
		});
	}

	@Override
	public void stopTls() throws IOException {
		if( closed.get() || closeAfterFlush ) {
			throw new ClosedChannelException();
		}
		TlsLayer t = tls;
		if( t == null ) {
			throw new IllegalStateException("TLS is not on this connection.");
		}
		// The marker goes in with the flag, so no write lands between the two
		synchronized (outOrder) {
			if( t.stopRequested ) {
				throw new IllegalStateException("TLS is already being ended on this connection.");
			}
			t.stopRequested = true;
			out.add(STOP_TLS);
		}
		scheduleFlush();
	}

	//  Set by the server before the connection is registered
	private volatile NioListener listener;

	void setListener(NioListener listener) {
		this.listener = listener;
	}

	@Override
	public NioListener getListener() {
		return listener;
	}

	@Override
	public boolean isSecure() {
		TlsLayer t = tls;
		return t != null && t.handshakeDone && !t.stopRequested;
	}

	@Override
	public SSLSession getSslSession() {
		TlsLayer t = tls;
		return t == null ? null : t.engine.getSession();
	}

	@Override
	public void write(ByteBuffer data) throws IOException {
		Objects.requireNonNull(data, "data");
		if( closed.get() || closeAfterFlush ) {
			throw new ClosedChannelException();
		}
		int len = data.remaining();
		if( len == 0 ) {
			return;
		}
		synchronized (outOrder) {
			// compressed under the lock, so the bytes are in the order the stream was made in
			StreamEncoder enc = compressOut;
			ByteBuffer queued;
			try {
				queued = enc == null ? data : enc.encode(data);
			} catch (IllegalStateException e) {
				// closed between the check above and here
				throw new ClosedChannelException();
			}
			pendingWriteBytes.addAndGet(queued.remaining());
			out.add(queued);
		}
		scheduleFlush();
	}

	@Override
	public void startCompression(Compression how) throws IOException {
		Objects.requireNonNull(how, "compression");
		if( closed.get() || closeAfterFlush ) {
			throw new ClosedChannelException();
		}
		// both made first: gzip is refused here, with nothing changed
		StreamEncoder enc = how.newEncoder(-1);
		StreamDecoder dec = how.newDecoder();
		boolean started = false;
		try {
			inLock.lock();
			try {
				synchronized (outOrder) {
					if( compression != null ) {
						throw new IllegalStateException("Compression has already started on this connection.");
					}
					compression = how;
					compressOut = enc;
					InflatingDecoder in = new InflatingDecoder(decoder, dec, Math.max(InflatingDecoder.DEFAULT_MAX_PENDING, maxInputBuffer));
					compressIn = in;
					decoder = in;
					started = true;
				}
			} finally {
				inLock.unlock();
			}
		} finally {
			if( !started ) {
				enc.close();
				dec.close();
			}
		}
		// Bytes the old decoder left are offered to the new one
		scheduleProcess();
		if( closed.get() ) {
			// closed meanwhile: nobody else will end them
			enc.close();
			dec.close();
		}
	}

	@Override
	public Compression getCompression() {
		return compression;
	}

	@Override
	public long getPendingWriteBytes() {
		return pendingWriteBytes.get();
	}

	@Override
	public void close() {
		if( !closed.compareAndSet(false, true) ) {
			return;
		}
		logDebug(() -> "Closing connection "+id+" "+remoteAddress);
		if( sessionId != null ) {
			// with the session's ID, whichever thread closes it
			try (LogContext.Scope scope = LogContext.enter(sessionId)) {
				String why = session.getCloseReason() != null ? session.getCloseReason() : closingBecause;
				if( why == null && server.isStopping() ) {
					why = SessionLog.REASON_SERVER_STOPPING;
				}
				logInfo(SessionLog.disconnected(why, System.currentTimeMillis()-connectTime));
			}
		}
		SelectionKey k = key;
		if( k != null ) {
			k.cancel();
		}
		// Safe from any thread, the selector drops the channel on its next select
		IoUtils.closeQuietly(channel);
		out.clear();
		pendingWriteBytes.set(0);
		endCompression();
		reactor.wakeup();
		if( server != null ) {
			server.connectionClosed(this);
		}
		CompletableFuture<INioConnection> f = connectFuture;
		if( f != null ) {
			f.completeExceptionally(new ClosedChannelException());
		}
		if( appConnected ) {
			dispatch(() -> handler.onClose(this));
		}
	}

	// The compression holds native memory: ended when the connection closes
	private void endCompression() {
		StreamEncoder enc = compressOut;
		if( enc != null ) {
			enc.close();
		}
		InflatingDecoder in = compressIn;
		if( in != null ) {
			in.close();
		}
	}

	@Override
	public void closeAfterFlush() {
		if( closed.get() ) {
			return;
		}
		closeAfterFlush = true;
		// the flush closes the connection once nothing is left to send
		flushScheduled.set(true);
		reactor.execute(this::flush);
	}

	@Override
	public void pauseReading() {
		readingPaused = true;
		reactor.execute(this::updateInterest);
	}

	@Override
	public void resumeReading() {
		restartFrameTimer();
		readingPaused = false;
		reactor.execute(this::updateInterest);
	}

	@Override
	public boolean isReadingPaused() {
		return readingPaused;
	}

	@Override
	public IFrameDecoder getDecoder() {
		return decoder;
	}

	@Override
	public void setDecoder(IFrameDecoder decoder) {
		this.decoder = Objects.requireNonNull(decoder, "decoder");
		// Bytes the old decoder left are offered to the new one
		scheduleProcess();
	}

	/** Made on first use; says the connection is secure once TLS has started. */
	@Override
	public final Requester getRequester() {
		return session.getRequester(isSecure(), this::newRequester);
	}

	private Requester newRequester() {
		InetAddress client = null;
		SocketAddress remote = getRemoteAddress();
		if( remote instanceof InetSocketAddress ) {
			client = ((InetSocketAddress) remote).getAddress();
		}
		int localPort = 0;
		SocketAddress local = getLocalAddress();
		if( local instanceof InetSocketAddress ) {
			localPort = ((InetSocketAddress) local).getPort();
		}
		String serverName = server == null || server.getPropertyPrefix() == null ? "" : server.getPropertyPrefix();
		return Requester.connected(client, localPort, isSecure(), Requester.Transport.TCP, serverName);
	}

	/**
	 * Logs in through the server, the one door (rule 1); counts a refusal and holds the reply
	 * for the failure delay (rule 8).
	 * @throws IllegalStateException for a client connection, which has no server to ask
	 */
	@Override
	public final AuthenticationResult authenticate(Credential credential) {
		if( server == null ) {
			throw new IllegalStateException("A client connection has no server to log in to");
		}
		AuthenticationResult result = server.authenticate(credential);
		if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED ) {
			session.loggedIn(result, isSecure(), this::newRequester);
		}
		logInfo(SessionLog.login(credential, result));
		server.recordLogin(getRequester().getClientAddress(), result);
		if( session.getLoginFailures(server).record(result) ) {
			holdAfterFailedLogin();
		}
		return result;
	}

	/**
	 * Counts a login refused before (or without) the registry's check, and holds the reply for
	 * the failure delay, like a wrong password (rule 8).
	 */
	@Override
	public final AuthenticationResult refuseLogin(String reason) {
		AuthenticationResult result = AuthenticationResult.refused(reason);
		if( sessionId != null ) {
			logInfo(SessionLog.loginRefused(reason));
		}
		if( server != null ) {
			server.recordLogin(getRequester().getClientAddress(), result);
		}
		LoginFailures failures = session.getLoginFailures(server);
		if( failures != null && failures.record(result) ) {
			holdAfterFailedLogin();
		}
		return result;
	}

	/**
	 * @return true once this connection has had as many failed logins as the application
	 * allows; it is closed after the reply to the last one
	 * @since 2.0.0
	 */
	@Override
	public boolean isTooManyLoginFailures() {
		return session.isTooManyLoginFailures(server);
	}

	/**
	 * A login was refused. A non-blocking connection can't sleep, so instead the reply the
	 * protocol is about to write is held: nothing is sent or read until the application's
	 * failure delay has passed. After too many failed logins the protocol may add a closing
	 * line ({@link INioHandler#onTooManyLoginFailures}) and the connection is closed once
	 * everything is sent.
	 */
	private void holdAfterFailedLogin() {
		LoginFailures failures = session.getLoginFailures(server);
		boolean tooMany = failures.isTooMany();
		int generation = ++holdGeneration;
		outputHeld = true;
		inputHeld = true;
		reactor.execute(this::updateInterest);
		reactor.schedule(() -> endLoginHold(generation, tooMany), failures.getDelayMillis());
	}

	/** The failure delay has passed. Reactor thread. */
	private void endLoginHold(int generation, boolean tooMany) {
		if( generation != holdGeneration ) {
			// a later refusal holds the connection longer
			return;
		}
		outputHeld = false;
		if( tooMany ) {
			// the protocol's reply goes out first; its closing line, if any, after it
			dispatch(() -> {
				logInfo("Too many failed logins, closing "+this);
				setCloseReason(SessionLog.REASON_TOO_MANY_LOGIN_FAILURES);
				handler.onTooManyLoginFailures(this);
				closeAfterFlush();
			});
		} else {
			inputHeld = false;
			restartFrameTimer();
			updateInterest();
			// lines that arrived during the hold are handled now, one login at a time
			scheduleProcess();
		}
		flush();
	}

	@Override
	public final void logout() {
		session.loggedOut();
	}

	/** Doesn't make a requester just to say nobody is logged in. */
	@Override
	public final ParleyPrincipal getPrincipal() {
		return session.getPrincipal();
	}

	@Override
	public Object getAttribute(String name) {
		return name == null ? null : attributes.get(name);
	}

	@Override
	public void setAttribute(String name, Object value) {
		if( name == null ) {
			return;
		}
		if( value == null ) {
			attributes.remove(name);
		} else {
			attributes.put(name, value);
		}
	}

	@Override
	public Object removeAttribute(String name) {
		return name == null ? null : attributes.remove(name);
	}

	@Override
	public Map<String, Object> getAttributes() {
		return attributes;
	}

	@Override
	public long getBytesIn() {
		return bytesIn;
	}

	@Override
	public long getBytesOut() {
		return bytesOut;
	}

	@Override
	public long getConnectTime() {
		return connectTime;
	}

	@Override
	public long getLastReadTime() {
		return Math.max(lastReadTime, connectTime);
	}

	@Override
	public long getLastWriteTime() {
		return Math.max(lastWriteTime, connectTime);
	}

	@Override
	public String toString() {
		return "NioConnection[id="+id+", remote="+getRemoteAddress()+(closed.get() ? ", closed" : "")+"]";
	}

	// ------------------------------------------------------------------ called by the reactor thread

	void setConnectFuture(CompletableFuture<INioConnection> future) {
		this.connectFuture = future;
	}

	/**
	 * The channel is registered with the reactor's selector.
	 */
	void attach(SelectionKey key) {
		this.key = key;
	}

	/**
	 * A client's OP_CONNECT fired.
	 */
	void handleConnect() throws IOException {
		if( channel.finishConnect() ) {
			fireConnected();
		}
	}

	void fireConnected() {
		if( closed.get() ) {
			return;
		}
		connected = true;
		connectTime = System.currentTimeMillis();
		TlsLayer t = tls;
		if( t != null ) {
			// The handler hears about the connection once the handshake is done
			try {
				t.engine.beginHandshake();
			} catch (SSLException e) {
				fail(e);
				return;
			}
			flush();
		} else {
			fireAppConnected();
		}
		updateInterest();
	}

	private void fireAppConnected() {
		if( appConnected || closed.get() ) {
			return;
		}
		appConnected = true;
		dispatch(() -> handler.onConnect(this));
		CompletableFuture<INioConnection> f = connectFuture;
		if( f != null ) {
			connectFuture = null;
			f.complete(this);
		}
	}

	void handleRead() throws IOException {
		if( tls != null || !readClear() ) {
			readTls();
		}
	}

	/**
	 * Read from a connection that has no TLS. Called on the reactor thread.
	 *
	 * @return false if another thread has started TLS in the meantime: nothing was read, what is
	 * waiting on the channel are TLS records
	 */
	private boolean readClear() throws IOException {
		int n;
		inLock.lock();
		try {
			if( tls != null ) {
				return false;
			}
			if( !in.hasRemaining() ) {
				makeRoom();
			}
			if( !in.hasRemaining() ) {
				// Full at the maximum: wait for the dispatcher to take frames out
				inputFull = true;
				updateInterest();
				return true;
			}
			n = channel.read(in);
			if( n > 0 && !in.hasRemaining() && in.capacity() < readGrowthLimit ) {
				// the read filled the buffer, so there is probably more: the next reads can be bigger
				enlarge(Math.min(readGrowthLimit, in.capacity()*2));
			}
		} finally {
			inLock.unlock();
		}

		if( n > 0 ) {
			bytesIn += n;
			lastReadTime = System.currentTimeMillis();
			idleNotified = false;
			scheduleProcess();
		} else if( n < 0 ) {
			endOfInput();
		}
		return true;
	}

	/**
	 * End of stream: what was read is still delivered (queued first), then onClose.
	 */
	private void endOfInput() {
		logDebug(() -> "Peer closed connection "+id);
		setCloseReason(SessionLog.REASON_CLIENT_CLOSED);
		inputShutdown = true;
		updateInterest();
		scheduleProcess();
		dispatch(this::close);
	}

	void handleWrite() {
		flush();
	}

	@Override
	public synchronized void setDeadline(long milliSeconds) {
		deadlineGeneration++;
		deadline.set(milliSeconds > 0 ? System.currentTimeMillis()+milliSeconds : 0);
	}

	@Override
	public long getDeadline() {
		return deadline.get();
	}

	/**
	 * @param milliSeconds the most time a frame may take to arrive once its first byte is
	 *  here, 0 for no limit. A peer that sends a frame one byte at a time is never idle, but
	 *  it doesn't get a whole frame in either: it is closed.
	 */
	void setFrameTimeout(long milliSeconds) {
		frameTimeout = Math.max(0, milliSeconds);
	}

	long getFrameTimeout() {
		return frameTimeout;
	}

	private static long earliest(long a, long b) {
		return a <= 0 ? b : b <= 0 ? a : Math.min(a, b);
	}

	/** The frame time limit restarts: the wait was ours (paused, or a full buffer), not the peer's. */
	private void restartFrameTimer() {
		long now = System.currentTimeMillis();
		if( partialSince > 0 ) {
			partialSince = now;
		}
		if( tlsPartialSince > 0 ) {
			tlsPartialSince = now;
		}
	}

	/**
	 * Called periodically by the reactor.
	 */
	void checkIdle(long now) {
		if( !connected || closed.get() ) {
			return;
		}
		// the generation is read before the deadline: a setDeadline in between makes it a newer
		// generation (or changes the deadline, so the compareAndSet fails), never this one's
		int generation = deadlineGeneration;
		long d = deadline.get();
		if( d > 0 && now >= d && deadline.compareAndSet(d, 0) ) {
			logDebug(() -> "Connection "+id+" passed its deadline");
			dispatch(() -> {
				//  not if the deadline was set again or cleared since
				if( generation == deadlineGeneration ) {
					// if the handler closes the connection here (the default), the deadline is why
					closingBecause = SessionLog.REASON_TIMEOUT;
					try {
						handler.onDeadline(this);
					} finally {
						closingBecause = null;
					}
				}
			});
		}
		long ft = frameTimeout;
		//  Only while we are waiting for the peer: not while reading is paused, the input
		//  buffer is full, or the handler hasn't taken what is already here
		if( ft > 0 && !readingPaused && !inputHeld && !throttleHeld && !inputFull && !processScheduled.get() ) {
			long since = earliest(partialSince, tlsPartialSince);
			if( tls != null && !appConnected ) {
				//  the TLS handshake must be done in time too
				since = earliest(since, connectTime);
			}
			if( since > 0 && now-since > ft ) {
				logDebug(() -> "Connection "+id+": a frame took more than "+ft+" ms, closing");
				setCloseReason(SessionLog.REASON_TIMEOUT);
				close();
				return;
			}
		}
		if( maxIdleTime <= 0 || idleNotified ) {
			return;
		}
		long last = Math.max(getLastReadTime(), getLastWriteTime());
		if( now-last > maxIdleTime ) {
			idleNotified = true;
			if( !appConnected ) {
				// e.g. a TLS handshake that never finished
				setCloseReason(SessionLog.REASON_IDLE);
				close();
				return;
			}
			logDebug(() -> "Connection "+id+" idle for "+(now-last)+" ms");
			dispatch(() -> {
				// if the handler closes the connection here (the default), being idle is why
				closingBecause = SessionLog.REASON_IDLE;
				try {
					handler.onIdle(this);
				} finally {
					closingBecause = null;
				}
			});
		}
	}

	/**
	 * Something failed: tell the handler and close.
	 */
	void fail(Throwable error) {
		if( closed.get() ) {
			logDebug("Error on closed connection "+id, error);
			return;
		}
		logDebug("Error on connection "+id, error);
		setCloseReason(error instanceof IOException ? SessionLog.REASON_CONNECTION_LOST : SessionLog.REASON_ERROR);
		CompletableFuture<INioConnection> f = connectFuture;
		if( f != null ) {
			f.completeExceptionally(error);
		}
		dispatchError(error);
		close();
	}

	// ------------------------------------------------------------------ internals

	/**
	 * Interest ops from the current state. Reactor thread only.
	 */
	private void updateInterest() {
		SelectionKey k = key;
		if( k == null || !k.isValid() ) {
			return;
		}
		int ops;
		if( !connected ) {
			ops = SelectionKey.OP_CONNECT;
		} else {
			ops = 0;
			boolean full;
			inLock.lock();
			try {
				full = inputFull;
			} finally {
				inLock.unlock();
			}
			TlsLayer tt = tls;
			boolean tlsInputEnded = tt != null && tt.peerClosed;
			if( !readingPaused && !inputHeld && !throttleHeld && !full && !inputShutdown && !tlsInputEnded ) {
				ops |= SelectionKey.OP_READ;
			}
			if( wantWrite() ) {
				ops |= SelectionKey.OP_WRITE;
			}
		}
		k.interestOps(ops);
	}

	private void scheduleFlush() {
		if( flushScheduled.compareAndSet(false, true) ) {
			reactor.execute(this::flush);
		}
	}

	/**
	 * True if flush() has something it can send now. Reactor thread only.
	 */
	private boolean wantWrite() {
		if( outputHeld ) {
			return false;
		}
		TlsLayer t = tls;
		if( !outputTls || t == null ) {
			return !out.isEmpty();
		}
		if( t.netOut.hasRemaining() ) {
			return true;
		}
		HandshakeStatus hs = t.engine.getHandshakeStatus();
		if( hs == HandshakeStatus.NEED_WRAP ) {
			return !t.engine.isOutboundDone();
		}
		boolean handshaking = hs != HandshakeStatus.NOT_HANDSHAKING && hs != HandshakeStatus.FINISHED;
		// Application data waits for a handshake that needs the peer
		return !handshaking && (!out.isEmpty() || (closeAfterFlush && !t.engine.isOutboundDone()));
	}

	/**
	 * Write as much of the queue as the socket takes. Reactor thread only.
	 */
	private void flush() {
		flushScheduled.set(false);
		if( closed.get() || !connected ) {
			// a client still connecting flushes from fireConnected
			return;
		}
		if( outputHeld ) {
			// the reply to a refused login waits; endLoginHold flushes
			updateInterest();
			return;
		}
		try {
			boolean again;
			do {
				again = false;
				if( !outputTls ) {
					ByteBuffer b;
					while( (b = out.peek()) != null ) {
						if( b == START_TLS ) {
							out.poll();
							outputTls = true;
							tls.engine.beginHandshake();
							break;
						}
						writeToChannel(b, true);
						if( b.hasRemaining() ) {
							// The socket buffer is full, OP_WRITE says when to go on
							break;
						}
						out.poll();
					}
				}
				if( outputTls ) {
					if( !flushTls(tls) ) {
						return;
					}
					// stopTls() ended the encrypted output: what is queued after it goes out in clear text
					again = !outputTls;
				}
			} while( again );
		} catch (IOException | RuntimeException e) {
			fail(e);
			return;
		}
		if( !outputTls && out.isEmpty() && closeAfterFlush ) {
			close();
			return;
		}
		updateInterest();
	}

	/**
	 * @param application true if b is application data (counted in the pending write bytes)
	 */
	private int writeToChannel(ByteBuffer b, boolean application) throws IOException {
		int n = channel.write(b);
		if( n > 0 ) {
			bytesOut += n;
			if( application ) {
				pendingWriteBytes.addAndGet(-n);
			}
			lastWriteTime = System.currentTimeMillis();
			idleNotified = false;
		}
		return n;
	}

	/**
	 * Encrypt and send: handshake records, application data, and close_notify after
	 * closeAfterFlush. Reactor thread only.
	 *
	 * @return false if the connection was closed
	 */
	private boolean flushTls(TlsLayer t) throws IOException {
		SSLEngine engine = t.engine;
		while( true ) {
			if( t.netOut.hasRemaining() ) {
				writeToChannel(t.netOut, false);
				if( t.netOut.hasRemaining() ) {
					return true;
				}
			}
			HandshakeStatus hs = engine.getHandshakeStatus();
			if( hs == HandshakeStatus.NEED_TASK ) {
				runDelegatedTasks(engine);
				continue;
			}
			if( hs == HandshakeStatus.NEED_UNWRAP || hs == HandshakeStatus.NEED_UNWRAP_AGAIN ) {
				// Records may already be waiting in netIn
				if( !unwrapTls(t) || engine.getHandshakeStatus() == hs ) {
					break;
				}
				continue;
			}
			ByteBuffer src;
			if( hs == HandshakeStatus.NEED_WRAP ) {
				if( engine.isOutboundDone() ) {
					break;
				}
				src = TlsLayer.EMPTY;
			} else if( !out.isEmpty() ) {
				src = out.peek();
				if( src == STOP_TLS ) {
					if( !engine.isOutboundDone() ) {
						// close_notify goes out next (NEED_WRAP)
						engine.closeOutbound();
						continue;
					}
					// everything before the marker and our close_notify are sent
					out.poll();
					outputTls = false;
					tlsOutputEnded(t);
					return true;
				}
			} else if( closeAfterFlush && !engine.isOutboundDone() ) {
				// Everything is sent, end the session with close_notify
				engine.closeOutbound();
				continue;
			} else if( t.netIn.position() > 0 && unwrapTls(t) ) {
				// Records that came with the end of the handshake waited for our reply
				// (a TLS 1.3 session ticket): decrypt them now, the peer may send nothing else
				continue;
			} else {
				break;
			}
			if( !wrap(t, src) ) {
				break;
			}
		}
		if( closeAfterFlush && out.isEmpty() && engine.isOutboundDone() && !t.netOut.hasRemaining() ) {
			close();
			return false;
		}
		return true;
	}

	/**
	 * @return true if the engine made progress
	 */
	private boolean wrap(TlsLayer t, ByteBuffer src) throws IOException {
		t.netOut.clear();
		SSLEngineResult r;
		try {
			r = t.engine.wrap(src, t.netOut);
		} finally {
			t.netOut.flip();
		}
		if( src != TlsLayer.EMPTY ) {
			pendingWriteBytes.addAndGet(-r.bytesConsumed());
			if( !src.hasRemaining() ) {
				out.poll();
			}
		}
		if( r.getHandshakeStatus() == HandshakeStatus.FINISHED ) {
			handshakeFinished(t);
		}
		switch (r.getStatus()) {
		case BUFFER_OVERFLOW:
			int size = t.engine.getSession().getPacketBufferSize();
			if( t.netOut.capacity() >= size ) {
				throw new SSLException("TLS output buffer overflow");
			}
			t.netOut = ByteBuffer.allocate(size);
			t.netOut.flip();
			return true;
		case CLOSED:
			return r.bytesProduced() > 0;
		default:
			return r.bytesConsumed() > 0 || r.bytesProduced() > 0;
		}
	}

	/**
	 * Read encrypted bytes, decrypt them into the input buffer, then send whatever the
	 * engine needs to send. Reactor thread only.
	 */
	private void readTls() {
		TlsLayer t = tls;
		if( t == null || closed.get() || !connected ) {
			return;
		}
		int n = 0;
		try {
			inLock.lock();
			try {
				if( !t.netIn.hasRemaining() ) {
					unwrapTls(t);
					if( !t.netIn.hasRemaining() ) {
						if( inputFull ) {
							updateInterest();
							return;
						}
						t.growNetIn(t.engine.getSession().getPacketBufferSize());
					}
				}
				if( !inputShutdown && !t.peerClosed ) {
					n = channel.read(t.netIn);
				}
				if( n > 0 ) {
					bytesIn += n;
					lastReadTime = System.currentTimeMillis();
					idleNotified = false;
				}
				unwrapTls(t);
				if( t.netIn.position() > 0 ) {
					//  part of a TLS record: the frame time limit runs
					if( tlsPartialSince == 0 ) {
						tlsPartialSince = System.currentTimeMillis();
					}
				} else {
					tlsPartialSince = 0;
				}
				if( n < 0 ) {
					try {
						t.engine.closeInbound();
					} catch (SSLException e) {
						// The peer closed without close_notify (a truncation attack, or just a rude peer)
						logDebug("Connection "+id+" closed without a TLS close_notify", e);
					}
				}
			} finally {
				inLock.unlock();
			}
			if( n < 0 ) {
				endOfInput();
				return;
			}
			flush();
		} catch (IOException | RuntimeException e) {
			fail(e);
		}
	}

	/**
	 * Decrypt what netIn holds into the input buffer. Called on the reactor thread.
	 *
	 * @return true if the engine made progress
	 */
	private boolean unwrapTls(TlsLayer t) throws IOException {
		boolean progress = false;
		boolean produced = false;
		boolean peerCloseNotify = false;
		inLock.lock();
		try {
			SSLEngine engine = t.engine;
			while( !engine.isInboundDone() ) {
				HandshakeStatus hs = engine.getHandshakeStatus();
				if( hs == HandshakeStatus.NEED_TASK ) {
					runDelegatedTasks(engine);
					progress = true;
					continue;
				}
				if( hs == HandshakeStatus.NEED_WRAP || t.netIn.position() == 0 ) {
					break;
				}
				int appSize = t.getApplicationBufferSize();
				if( in.remaining() < appSize ) {
					makeRoom(appSize);
					if( in.remaining() < appSize ) {
						// Wait for the handler to take frames out
						inputFull = true;
						break;
					}
				}
				t.netIn.flip();
				SSLEngineResult r;
				try {
					r = engine.unwrap(t.netIn, in);
				} finally {
					t.netIn.compact();
				}
				if( r.bytesProduced() > 0 ) {
					produced = true;
				}
				if( r.getHandshakeStatus() == HandshakeStatus.FINISHED ) {
					handshakeFinished(t);
				}
				if( r.getStatus() == SSLEngineResult.Status.BUFFER_UNDERFLOW ) {
					// Not a whole record yet
					t.growNetIn(engine.getSession().getPacketBufferSize()-t.netIn.position());
					break;
				}
				if( r.getStatus() == SSLEngineResult.Status.CLOSED && t.stopRequested ) {
					// the answer to stopTls(): what is left in netIn is clear text, switch once our close_notify is sent
					t.peerClosed = true;
					progress = true;
					break;
				}
				if( r.getStatus() == SSLEngineResult.Status.CLOSED ) {
					// close_notify from the peer: answer with ours once the handler has the input,
					// including what came in the same read (queued after the loop, behind it)
					inputShutdown = true;
					progress = true;
					peerCloseNotify = true;
					break;
				}
				if( r.bytesConsumed() == 0 && r.bytesProduced() == 0 ) {
					break;
				}
				progress = true;
			}
		} finally {
			inLock.unlock();
		}
		if( produced ) {
			scheduleProcess();
		}
		if( peerCloseNotify ) {
			dispatch(() -> {
				if( !closed.get() ) {
					closeAfterFlush();
				}
			});
		}
		if( t.peerClosed && t.ourClosed && tls == t ) {
			endTlsInput(t, false);
		}
		return progress || produced;
	}

	/**
	 * stopTls(): our close_notify is sent, so the output is clear text from here. The input
	 * follows when the peer's close_notify is in, or when the tlsShutdownTimeout is over.
	 * Reactor thread only.
	 */
	private void tlsOutputEnded(TlsLayer t) {
		t.ourClosed = true;
		if( t.peerClosed ) {
			endTlsInput(t, false);
			return;
		}
		long wait = server == null ? NioServer.DEFAULT_TLS_SHUTDOWN_TIMEOUT : server.getTlsShutdownTimeout();
		if( wait <= 0 ) {
			endTlsInput(t, true);
			return;
		}
		reactor.schedule(() -> {
			if( tls == t && !closed.get() ) {
				logDebug(() -> "Connection "+id+": no TLS close_notify from the peer in "+wait+" ms, going on in clear text");
				endTlsInput(t, true);
			}
		}, wait);
	}

	/**
	 * The input is clear text from here: the bytes after the peer's close_notify go to the decoder.
	 *
	 * @param discard true if the peer's close_notify never came: what is in netIn is not clear
	 * text (it is part of a TLS record), so it is dropped
	 */
	private void endTlsInput(TlsLayer t, boolean discard) {
		try {
			inLock.lock();
			try {
				if( tls != t ) {
					return;
				}
				int left = discard ? 0 : t.netIn.position();
				if( left > 0 ) {
					if( in.remaining() < left ) {
						makeRoom(left);
					}
					if( in.remaining() < left ) {
						throw new IOException("No room in the input buffer for the clear text after TLS ended");
					}
					t.netIn.flip();
					in.put(t.netIn);
				}
				t.netIn.clear();
				tlsPartialSince = 0;
				tls = null;
			} finally {
				inLock.unlock();
			}
		} catch (IOException | RuntimeException e) {
			fail(e);
			return;
		}
		scheduleProcess();
		updateInterest();
		if( !closed.get() ) {
			// the peer may already have sent more
			handleReadAfterTls();
		}
	}

	private void handleReadAfterTls() {
		try {
			handleRead();
		} catch (IOException | RuntimeException e) {
			fail(e);
		}
	}

	private void runDelegatedTasks(SSLEngine engine) {
		// Certificate checks and the like, short CPU work: run here on the reactor thread
		Runnable task;
		while( (task = engine.getDelegatedTask()) != null ) {
			task.run();
		}
	}

	private void handshakeFinished(TlsLayer t) {
		if( !t.handshakeDone ) {
			t.handshakeDone = true;
			logDebug(() -> "TLS started on connection "+id+" "+t.engine.getSession().getProtocol());
			// Implicit TLS: the handler hears about the connection now
			fireAppConnected();
		}
	}

	/**
	 * The input buffer must hold a whole decrypted record. Called with inLock held, or before
	 * the connection is shared.
	 */
	private void fitInputBuffer(TlsLayer t) {
		int min = 2*t.getApplicationBufferSize();
		if( maxInputBuffer < min ) {
			maxInputBuffer = min;
		}
	}

	/**
	 * Compact, then grow if still full. Called with inLock held.
	 */
	private void makeRoom() {
		makeRoom(1);
	}

	/**
	 * Compact, then grow (up to the maximum) until min bytes fit. Called with inLock held.
	 */
	private void makeRoom(int min) {
		if( readIndex > 0 && in.remaining() < min ) {
			compact();
		}
		if( in.remaining() < min && in.capacity() < maxInputBuffer ) {
			long want = Math.max(in.capacity()*2L, (long) in.position()+min);
			enlarge((int) Math.min((long) maxInputBuffer, want));
		}
	}

	/** Move what is in the input buffer to one of size bytes. Called with inLock held. */
	private void enlarge(int size) {
		ByteBuffer tmp = ByteBuffer.allocate(size);
		in.flip();
		tmp.put(in);
		in = tmp;
	}

	/**
	 * Let the input buffer double, up to limit bytes, each time a read fills it. For a connection whose frames are
	 * whatever was read (a hub's), which would otherwise always read in pieces of the initial size.
	 */
	void setReadGrowthLimit(int limit) {
		readGrowthLimit = Math.min(limit, maxInputBuffer);
	}

	/** @return the size of the input buffer now */
	int getInputBufferSize() {
		inLock.lock();
		try {
			return in.capacity();
		} finally {
			inLock.unlock();
		}
	}

	/**
	 * Drop the decoded bytes. Called with inLock held.
	 */
	private void compact() {
		in.flip();
		in.position(readIndex);
		in.compact();
		readIndex = 0;
	}

	private void scheduleProcess() {
		if( processScheduled.compareAndSet(false, true) ) {
			dispatch(this::process);
		}
	}

	/**
	 * Decode frames and hand them to the handler, one at a time so a handler can change
	 * the decoder between frames. Runs on the dispatcher.
	 */
	private void process() throws Exception {
		processScheduled.set(false);
		while( !closed.get() && !inputHeld && !throttleHeld ) {
			deliveryLock.lock();
			try {
				if( !processFrame() ) {
					return;
				}
			} finally {
				deliveryLock.unlock();
			}
		}
	}

	/**
	 * Hand the next frame to the handler. Called with deliveryLock held, on the dispatcher.
	 *
	 * @return false when there is nothing to do until more arrives, or the throttle lets the frame through
	 */
	private boolean processFrame() throws Exception {
		// the frame the throttle made wait comes first
		ByteBuffer frame = pendingFrame;
		pendingFrame = null;
		if( frame == null ) {
			boolean resume = false;
			inLock.lock();
			try {
				ByteBuffer view = in.duplicate();
				view.flip();
				view.position(readIndex);
				frame = decoder.decode(view);
				readIndex = view.position();
				if( frame == null || readIndex > in.capacity()/2 ) {
					compact();
				}
				if( frame != null ) {
					partialSince = 0;
				} else if( in.position() > readIndex ) {
					//  Part of a frame is here: the frame time limit runs from now
					if( partialSince == 0 ) {
						partialSince = System.currentTimeMillis();
					}
				} else {
					partialSince = 0;
				}
				// Room the reactor needs to go on reading: one byte, or a whole TLS record
				TlsLayer t = tls;
				int need = t == null ? 1 : t.getApplicationBufferSize();
				if( frame == null && in.remaining() < need && in.capacity() >= maxInputBuffer ) {
					throw new IOException("Frame larger than the input buffer ("+maxInputBuffer+" bytes)");
				}
				if( inputFull && in.remaining() >= need ) {
					inputFull = false;
					resume = true;
				}
			} finally {
				inLock.unlock();
			}
			if( resume ) {
				reactor.execute(this::resumeInput);
			}
			if( frame == null ) {
				return false;
			}
		}
		InputThrottle t = throttle;
		if( t != null ) {
			long wait = t.admit(System.currentTimeMillis());
			if( wait > 0 ) {
				pendingFrame = frame;
				holdForThrottle(wait);
				return false;
			}
		}
		handler.onMessage(this, frame);
		return true;
	}

	/**
	 * The handler made room in the input buffer: decrypt what is waiting, read again.
	 */
	private void resumeInput() {
		restartFrameTimer();
		if( tls != null ) {
			readTls();
		}
		updateInterest();
	}

	@Override
	public void setInputThrottle(long penaltyMillis, long limitMillis) {
		if( penaltyMillis > 0 && limitMillis < 0 ) {
			throw new IllegalArgumentException("The limit can't be negative: "+limitMillis);
		}
		boolean release;
		synchronized (this) {
			throttle = penaltyMillis > 0 ? new InputThrottle(penaltyMillis, limitMillis) : null;
			// a message that is waiting is let through again, by the new throttle
			release = throttleHeld;
			if( release ) {
				throttleGeneration++;
				throttleHeld = false;
			}
		}
		if( release && !closed.get() ) {
			restartFrameTimer();
			reactor.execute(this::updateInterest);
			scheduleProcess();
		}
	}

	@Override
	public long getInputPenalty() {
		InputThrottle t = throttle;
		return t == null ? 0 : t.getPenalty();
	}

	@Override
	public long getInputLimit() {
		InputThrottle t = throttle;
		return t == null ? 0 : t.getLimit();
	}

	/** The throttle says the next frame has to wait: nothing is handled or read until it may go. Dispatcher. */
	private void holdForThrottle(long wait) {
		int generation;
		synchronized (this) {
			if( throttle == null ) {
				// it was turned off in the meantime
				scheduleProcess();
				return;
			}
			generation = ++throttleGeneration;
			throttleHeld = true;
		}
		reactor.execute(this::updateInterest);
		reactor.schedule(() -> endThrottleHold(generation), wait);
	}

	/** The wait is over. Reactor thread. */
	private void endThrottleHold(int generation) {
		synchronized (this) {
			if( generation != throttleGeneration || !throttleHeld ) {
				// the throttle was changed since: its change did this
				return;
			}
			throttleHeld = false;
		}
		if( closed.get() ) {
			return;
		}
		restartFrameTimer();
		updateInterest();
		scheduleProcess();
	}

	private interface HandlerCall {
		void run() throws Exception;
	}

	/**
	 * Run a handler call on the dispatcher. If it throws, the handler's onError is called
	 * and the connection closed.
	 */
	private void dispatch(HandlerCall call) {
		try {
			dispatcher.execute(() -> {
				// While the handler runs, this thread works for this connection: everything logged
				// carries its ID. Closing the scope clears it, so the thread (a reactor or a pool
				// thread that serves many connections) never keeps the ID of a call that is over.
				try (LogContext.Scope scope = enterSession()) {
					call.run();
				} catch (Throwable e) {
					fail(e);
				}
			});
		} catch (RejectedExecutionException e) {
			// The handler executor has shut down
			logError("Handler executor rejected a call for connection "+id, e);
			if( !closed.get() ) {
				close();
			}
		}
	}

	private void dispatchError(Throwable error) {
		try {
			dispatcher.execute(() -> {
				try (LogContext.Scope scope = enterSession()) {
					handler.onError(this, error);
				} catch (Throwable e) {
					logError("Error in onError of connection "+id, e);
				}
			});
		} catch (RejectedExecutionException e) {
			logError("Handler executor rejected onError for connection "+id, error);
		}
	}

	/**
	 * Runs tasks one at a time, in order, on the target executor (or the calling thread when
	 * there is none). A task submitted while one is running is run after it by the same drain.
	 */
	private static final class SerialExecutor implements Executor {
		private final Executor target;
		private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<Runnable>();
		private final AtomicBoolean active = new AtomicBoolean();

		SerialExecutor(Executor target) {
			this.target = target;
		}

		@Override
		public void execute(Runnable task) {
			tasks.add(task);
			schedule();
		}

		private void schedule() {
			if( active.compareAndSet(false, true) ) {
				if( target == null ) {
					drain();
				} else {
					try {
						target.execute(this::drain);
					} catch (RejectedExecutionException e) {
						active.set(false);
						tasks.clear();
						throw e;
					}
				}
			}
		}

		private void drain() {
			try {
				Runnable r;
				while( (r = tasks.poll()) != null ) {
					r.run();
				}
			} finally {
				active.set(false);
			}
			// A task added after the last poll but before active was cleared
			if( !tasks.isEmpty() ) {
				schedule();
			}
		}
	}
}
