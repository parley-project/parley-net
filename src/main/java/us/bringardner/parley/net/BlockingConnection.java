/**
 * <PRE>
 * 
 * Copyright 2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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
package us.bringardner.parley.net;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;

/**
 * The {@link Connection} of a thread-per-connection server: it gives the shared contract over a
 * {@link SocketConnection}, which does the work of the socket and of TLS.
 * <p>
 * A processor that is given this connection reads and writes through its streams. The line
 * reader and writer of the {@link SocketConnection} are not used at the same time: they buffer,
 * and bytes they have taken are not in the stream.
 *
 * @since 2.0.0
 */
public class BlockingConnection implements Connection {

	/** What {@link #setDeadline} uses to be called at the deadline: the server's scheduler. */
	@FunctionalInterface
	public interface Scheduler {
		ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit);
	}

	/** How long {@link #stopTls()} waits for the peer's close_notify, in milliseconds */
	public static final int DEFAULT_TLS_SHUTDOWN_TIMEOUT = 2000;

	private static final AtomicLong IDS = new AtomicLong();
	private static final int BUFFER_SIZE = 8192;

	private final SocketConnection connection;
	private final long id = IDS.incrementAndGet();
	private final Scheduler scheduler;
	private final Runnable onDeadline;
	private final Map<String, Object> attributes = new ConcurrentHashMap<>();
	private volatile int tlsShutdownTimeout = DEFAULT_TLS_SHUTDOWN_TIMEOUT;

	private InputStream in;
	private OutputStream out;
	private ScheduledFuture<?> deadlineTask;
	private volatile long deadline;

	/**
	 * @param connection the connection that owns the socket
	 * @param scheduler calls {@code onDeadline} when a deadline passes
	 * @param onDeadline what to do when the deadline passes
	 */
	public BlockingConnection(SocketConnection connection, Scheduler scheduler, Runnable onDeadline) {
		this.connection = connection;
		this.scheduler = scheduler;
		this.onDeadline = onDeadline;
	}

	/** @return the connection this one is over, for what only a blocking connection can do */
	public SocketConnection getSocketConnection() {
		return connection;
	}

	public void setTlsShutdownTimeout(int milliSeconds) {
		this.tlsShutdownTimeout = milliSeconds;
	}

	@Override
	public long getId() {
		return id;
	}

	@Override
	public SocketAddress getRemoteAddress() {
		Socket s = connection.getSocket();
		return s == null ? null : s.getRemoteSocketAddress();
	}

	@Override
	public SocketAddress getLocalAddress() {
		Socket s = connection.getSocket();
		return s == null ? null : s.getLocalSocketAddress();
	}

	@Override
	public boolean isOpen() {
		Socket s = connection.getSocket();
		return s != null && !s.isClosed();
	}

	@Override
	public boolean isSecure() {
		return connection.isSecure();
	}

	/** The input, which supports mark and reset so a {@link us.bringardner.parley.net.frame.FrameDecoder} can use it. */
	@Override
	public synchronized InputStream getInputStream() throws IOException {
		if (in == null) {
			in = new BufferedInputStream(socket().getInputStream(), BUFFER_SIZE);
		}
		return in;
	}

	@Override
	public synchronized OutputStream getOutputStream() throws IOException {
		if (out == null) {
			out = new BufferedOutputStream(socket().getOutputStream(), BUFFER_SIZE);
		}
		return out;
	}

	private Socket socket() throws IOException {
		Socket s = connection.getSocket();
		if (s == null || s.isClosed()) {
			throw new IOException("Connection is closed");
		}
		return s;
	}

	// the streams are made again over the socket in use now (TLS came or went)
	private synchronized void streamsChanged() {
		in = null;
		out = null;
	}

	@Override
	public void close() throws IOException {
		clearDeadline();
		connection.close();
	}

	@Override
	public void closeAfterFlush() throws IOException {
		try {
			if (isOpen()) {
				getOutputStream().flush();
			}
		} finally {
			close();
		}
	}

	@Override
	public void startTls() throws IOException {
		if (isOpen()) {
			getOutputStream().flush();
		}
		connection.negotiateSecureSocket("TLS");
		streamsChanged();
	}

	@Override
	public void stopTls() throws IOException {
		Socket s = connection.getSocket();
		if (!(s instanceof SSLSocket)) {
			return;
		}
		SSLSocket ssl = (SSLSocket) s;
		getOutputStream().flush();
		try {
			ssl.shutdownOutput();
		} catch (IOException | UnsupportedOperationException e) {
			// the peer may be gone; go on and leave TLS
		}
		try {
			ssl.setSoTimeout(tlsShutdownTimeout);
			InputStream tlsIn = ssl.getInputStream();
			while (tlsIn.read() >= 0) {
				// nothing should come but the peer's close_notify
			}
		} catch (IOException e) {
			// no close_notify in time: go on in clear text
		}
		connection.negotiateSecureSocket(null);
		streamsChanged();
	}

	@Override
	public SSLSession getSslSession() {
		Socket s = connection.getSocket();
		return s instanceof SSLSocket ? ((SSLSocket) s).getSession() : null;
	}

	@Override
	public synchronized void setDeadline(long milliSeconds) {
		if (deadlineTask != null) {
			deadlineTask.cancel(false);
			deadlineTask = null;
		}
		if (milliSeconds <= 0) {
			deadline = 0;
			return;
		}
		deadline = System.currentTimeMillis() + milliSeconds;
		deadlineTask = scheduler.schedule(onDeadline, milliSeconds, TimeUnit.MILLISECONDS);
	}

	@Override
	public long getDeadline() {
		return deadline;
	}

	@Override
	public Object getAttribute(String name) {
		return attributes.get(name);
	}

	@Override
	public void setAttribute(String name, Object value) {
		if (value == null) {
			attributes.remove(name);
		} else {
			attributes.put(name, value);
		}
	}

	@Override
	public Object removeAttribute(String name) {
		return attributes.remove(name);
	}
}
