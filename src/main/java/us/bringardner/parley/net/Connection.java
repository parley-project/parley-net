/**
 * <PRE>
 * 
 * Copyright 1998-2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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

import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;

import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import us.bringardner.parley.core.util.TlsSockets;
import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.io.AbstractLineReader;
import us.bringardner.parley.io.CRLFLineReader;
import us.bringardner.parley.io.CRLFLineWriter;
import us.bringardner.parley.io.ILineReader;
import us.bringardner.parley.io.ILineWriter;
import us.bringardner.parley.io.LFLineReader;
import us.bringardner.parley.io.LFLineWriter;
import us.bringardner.parley.net.server.InputThrottle;
import us.bringardner.parley.net.server.Server;
import us.bringardner.parley.net.server.SessionState;
import us.bringardner.parley.io.IoUtils;
import us.bringardner.parley.io.compress.Compression;

public class Connection extends BaseObject implements IConnection {

	private volatile Socket socket;
	// volatile: close() may be called from another thread (e.g. Server.doAdmin) while the processor is reading
	private final java.util.concurrent.locks.ReentrantLock writeLinesLock = new java.util.concurrent.locks.ReentrantLock();
	private volatile ILineReader reader;
	private volatile ILineWriter writer;
	/** The TLS configuration (key, trust, protocol) used by negotiateSecureSocket */
	private volatile SecureBaseObject context;
	/** The server this connection belongs to, told when the session is over (null: none; a client has none) */
	private volatile Server server;
	/** The session this connection carries, told to the server when the connection closes (null: none) */
	private volatile SessionState session;
	/** true once the server has been told the session is closed */
	private final java.util.concurrent.atomic.AtomicBoolean sessionReported = new java.util.concurrent.atomic.AtomicBoolean();
	private int timeout;
	private boolean secure;
	private int outBufSize = 1024*10;
	private volatile SSLSocket sslSocket;
	/** The input throttle (null: none): readLine waits until it lets a line through */
	private volatile InputThrottle throttle;
	/** Set by startCompression: the streams of the socket are compressed */
	private volatile Compression compression;
	private boolean useCRLF=true;
	// Counts as activity so a new connection isn't treated as idle before its first read / write
	private volatile long connectTime;

	/** Longest line accepted by readLine() (bytes), 0 = unlimited. */
	public static final int DEFAULT_MAX_LINE_LENGTH = 64*1024;
	private volatile int maxLineLength = DEFAULT_MAX_LINE_LENGTH;
	
	
	public Connection(boolean useCRLF) {
		super();		
		this.useCRLF = useCRLF;
	}

	
	public Connection(Socket socket,boolean useCRLF) throws IOException {
		this(useCRLF);		
		setSocket(socket);
	}
	
	/**
	 * In many cases, if a secure socket is required, the
	 * SocketFactory takes care of the details.
	 * 
	 * In some cases you need to change an existing socket 
	 * to a secure socket.
	 * 
	 * @param sslOrTsl
	 * 
	 * @throws IOException
	 */
	public void negotiateSecureSocket(String sslOrTsl) throws IOException {
		if( sslOrTsl == null ) {
			// End TLS and go back to the plain socket.
			if( sslSocket != null ) {
				try {
					sslSocket.close();
				} finally {
					sslSocket = null;
					secure = false;
					configureStreams();
				}
			}
			return;
		}

		if( compression != null ) {
			throw new IllegalStateException("Start TLS before compression: the compressed streams can't be moved to a TLS socket.");
		}
		// Check before touching the current socket so a second call can't break a live TLS session.
		if( isSecure() || sslSocket != null ) {
			throw new IllegalStateException("Can not negotiate a secure channel from a secure channel.");
		}

		SSLContext ctx = null;
		try {
			ctx = getSSLContext(sslOrTsl);
		} catch (Throwable e) {
			if (e instanceof IOException) {
				throw (IOException) e;				
			} else {
				throw new IOException(e);
			}			
		}
		if( ctx == null ) {
			throw new IOException("No SSLContext available for "+sslOrTsl);
		}

		SSLSocket tmp = createTlsSocket(ctx, getSocket());
		// Some clients don;t support v1.3
		String[] forced = SecureBaseObject.getForcedTlsProtocols();
		if( forced != null ) {
			tmp.setEnabledProtocols(forced);
		}
		configureTls(tmp);
		try {
			tmp.startHandshake();
		} catch (SSLHandshakeException e) {
			throw e;
		} catch (SSLException e) {
			// The JDK throws some failed handshakes as a plain SSLException (a client that offers no
			// signature algorithm the key can use: "(internal_error) No supported signature algorithm
			// for RSA key"). It is still the handshake that failed, and servers tell a client's failed
			// handshake from a fault of their own by this type.
			throw (SSLHandshakeException) new SSLHandshakeException(e.getMessage()).initCause(e);
		}
		sslSocket = tmp;
		secure = true;
		//  Set after the handshake so a failed negotiation leaves anything the subclass keeps unchanged.
		tlsNegotiated(ctx);

		configureStreams();
	}

	/**
	 * Layer TLS over the plain socket. This end is the TLS server; Client makes the client side.
	 */
	protected SSLSocket createTlsSocket(SSLContext ctx, Socket plain) throws IOException {
		return TlsSockets.layer(ctx, plain, null, false, false, false);
	}

	/**
	 * Settings made before the handshake. This end is the TLS server and does not ask for a
	 * certificate from the other end.
	 */
	protected void configureTls(SSLSocket sock) {
		sock.setWantClientAuth(false);
	}

	/**
	 * Called after the handshake succeeded and this connection is secure.
	 */
	protected void tlsNegotiated(SSLContext ctx) {
	}

	/**
	 * @return the TLS configuration set with {@link #setContext(SecureBaseObject)}, or null if
	 *         none has been set
	 */
	public SecureBaseObject getContext() {
		return context;
	}

	/**
	 * The TLS configuration (key, trust, protocol) {@link #negotiateSecureSocket(String)} uses.
	 * A server gives its own.
	 */
	public void setContext(SecureBaseObject context) {
		this.context = context;
	}

	/**
	 * @return the server set with {@link #setServer(Server)}, or null if none has been set
	 */
	public Server getServer() {
		return server;
	}

	/**
	 * The server this connection belongs to: it is told when the connection's session is over
	 * (see {@link #setSession(SessionState)}).
	 */
	public void setServer(Server server) {
		this.server = server;
	}

	/**
	 * @return the session this connection carries, or null if none has been set
	 */
	public SessionState getSession() {
		return session;
	}

	/**
	 * The session this connection carries. When the connection is closed, the server set with
	 * {@link #setServer(Server)} is told (once) that the session is over: {@link Server#sessionClosed(SessionState)}.
	 */
	public void setSession(SessionState session) {
		this.session = session;
	}

	/**
	 * @return the SSLContext negotiateSecureSocket uses: the one of the context set with
	 *         {@link #setContext(SecureBaseObject)}
	 * @throws IOException if there is no context
	 */
	public SSLContext getSSLContext(String sslOrTsl) throws IOException {
		SecureBaseObject ctx = context;
		if( ctx == null ) {
			throw new IOException("No TLS context set for this connection");
		}
		return ctx.getSSLContext();
	}


	private void configureStreams() throws IOException {
		Socket socket = getSocket();
		
		java.io.InputStream rawIn = socket.getInputStream();
		java.io.OutputStream rawOut = socket.getOutputStream();
		Compression how = compression;
		if( how != null ) {
			// each flush of the writer is a sync flush, so the peer can read what was written at once
			rawIn = how.decompress(rawIn);
			rawOut = how.compress(rawOut, -1, true);
		}
		AbstractLineReader r;
		if (useCRLF) {
			r = new CRLFLineReader(rawIn);
			writer = new CRLFLineWriter(rawOut,outBufSize);
		} else {
			r = new LFLineReader(rawIn);
			writer = new LFLineWriter(rawOut,outBufSize);
		}
		r.setMaxLineLength(maxLineLength);
		reader = r;
	}

	@Override
	public synchronized void startCompression(Compression how) throws IOException {
		java.util.Objects.requireNonNull(how, "compression");
		if( !how.isStream() ) {
			throw new UnsupportedOperationException(how+" is not a stream a connection can have");
		}
		if( compression != null ) {
			throw new IllegalStateException("Compression has already started on this connection.");
		}
		ILineWriter w = writer;
		if( w != null ) {
			// what was written goes out in the clear, before the stream starts
			w.flush();
		}
		compression = how;
		try {
			configureStreams();
		} catch (IOException | RuntimeException e) {
			compression = null;
			throw e;
		}
	}

	@Override
	public Compression getCompression() {
		return compression;
	}

	public int getMaxLineLength() {
		return maxLineLength;
	}

	/**
	 * Longest line readLine() will accept (bytes, not counting the terminator), 0 = unlimited.
	 * A longer line throws an IOException (LineTooLongException) which ends a server session.
	 * Without a limit a client can exhaust memory by sending data with no line terminator.
	 */
	public void setMaxLineLength(int max) {
		maxLineLength = max;
		ILineReader r = reader;
		if( r instanceof AbstractLineReader ) {
			((AbstractLineReader) r).setMaxLineLength(max);
		}
	}

	public boolean isSecure() {
		return secure;
	}

	
	public void setSecure(boolean secure) {
		this.secure = secure;
	}

	public int getTimeout() {
		return timeout;
	}

	public void setTimeout(int timeout) {
		this.timeout = timeout;
		if( socket != null ) {
			try {
				socket.setSoTimeout(timeout);
			} catch (SocketException e) {
				soTimeoutFailed(e);
			}
		}
	}

	public void close() throws IOException {
		logDebug("Clossing socket="+socket);
		SSLSocket tls = sslSocket;
		if( tls != null && !tls.isClosed() && !tls.isOutputShutdown() ) {
			/*
			 * End the TLS session with just a close_notify (RFC 8446 section 6.1). Java's
			 * close() of a TLS 1.3 socket sends a user_canceled alert first, which GnuTLS
			 * peers (FileZilla, lftp) report as a fatal alert.
			 */
			try {
				ILineWriter w = writer;
				if( w != null ) {
					w.flush();
				}
				tls.shutdownOutput();
			} catch (IOException | UnsupportedOperationException e) {
				logDebug("TLS shutdown before close failed", e);
			}
		}
		if( reader != null ) {
			IoUtils.closeQuietly(reader);
			reader = null;
		}
		if( writer != null ) {
			IoUtils.closeQuietly(writer);
			writer = null;
		}
		if( sslSocket != null ) {
			IoUtils.closeQuietly(sslSocket);
			sslSocket = null;
		}
		if( socket != null ) {
			IoUtils.closeQuietly(socket);
			socket = null;
		}
		reportSessionClosed();
	}

	/** Tell the server the session is over, once, whichever thread closes the connection first. */
	private void reportSessionClosed() {
		Server server = this.server;
		SessionState s = session;
		if( server != null && s != null && sessionReported.compareAndSet(false, true) ) {
			try {
				server.sessionClosed(s);
			} catch (RuntimeException e) {
				logError("Error telling the server the session is closed", e);
			}
		}
	}

	public ILineReader openReader() throws IOException {
		ILineReader ret = reader;
		if( ret == null ) {
			throw new IOException("Connection is closed");
		}
		return ret;
	}

	public ILineWriter openWriter() throws IOException {
		ILineWriter ret = writer;
		if( ret == null ) {
			throw new IOException("Connection is closed");
		}
		return ret;
	}


	public Socket getSocket() {
		Socket ret = socket;
		if( sslSocket != null ) {
			ret = sslSocket;
		}
		return ret;
	}


	public void setSocket(Socket socket) throws IOException {
		this.socket = socket;
		connectTime = System.currentTimeMillis();
		try {
			logDebug("Connection from "+socket);
			configureStreams();
			int to = getTimeout();
			if( to > 0 ) {
				logDebug("Setting timeout = "+to);
				socket.setSoTimeout(to);
			} else {
				// No timeout asked for: keep what the socket has (a server sets one when it accepts)
				timeout = socket.getSoTimeout();
			}
		} catch (SocketException e) {
			soTimeoutFailed(e);
		}
	}

	/**
	 * A socket that is already closed (the client left, or the server is stopping) can't be given a timeout,
	 * and that is not an error worth reporting; any other failure is.
	 */
	private void soTimeoutFailed(SocketException e) {
		if( socket == null || socket.isClosed() ) {
			logDebug("Not setting SoTimeout, the connection is closed: "+e);
		} else {
			logError("Error setting SoTimeout", e);
		}
	}

	public long getBytesIn() {
		return reader.getBytesIn();
	}

	/**
	 * Read a line. With an input throttle ({@link #setInputThrottle}) the line is kept back until the throttle lets it through:
	 * the thread sleeps, nothing is lost.
	 *
	 * @throws java.io.InterruptedIOException if the thread is interrupted while the line waits
	 */
	public  String readLine() throws IOException {
		String ret = openReader().readLine();
		if( ret != null ) {
			waitForThrottle();
		}
		return ret;
	}

	private final Object throttleLock = new Object();

	private void waitForThrottle() throws IOException {
		while( true ) {
			// read each time: a throttle set while the line waits applies to it
			InputThrottle t = throttle;
			if( t == null ) {
				return;
			}
			long wait = t.admit(System.currentTimeMillis());
			if( wait <= 0 ) {
				return;
			}
			try {
				synchronized (throttleLock) {
					// a new throttle, or none, wakes the reader early; the loop asks again
					if( throttle == t ) {
						throttleLock.wait(wait);
					}
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new java.io.InterruptedIOException("Interrupted while a line waited for the input throttle");
			}
		}
	}

	@Override
	public void setInputThrottle(long penaltyMillis, long limitMillis) {
		if( penaltyMillis > 0 && limitMillis < 0 ) {
			throw new IllegalArgumentException("The limit can't be negative: "+limitMillis);
		}
		synchronized (throttleLock) {
			throttle = penaltyMillis > 0 ? new InputThrottle(penaltyMillis, limitMillis) : null;
			throttleLock.notifyAll();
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
	

	public final void flush() throws IOException {
		openWriter().flush();
	}

	

	public boolean isAutoFlush() {
		return writer.isAutoFlush();
	}

	public void setAutoFlush(boolean trueOrFalse) {
		writer.setAutoFlush(trueOrFalse);
	}

	/**
	 * Writes all the lines into the output buffer with auto flush off, then flushes once
	 * (with auto flush on, the default, every writeLine is its own write and TCP segment).
	 */
	@Override
	public final void writeLines(java.util.List<String> lines) throws IOException {
		ILineWriter w = openWriter();
		// A lock, not synchronized: the flush can block on a slow client, and on Java 21-23 a
		// virtual thread blocked inside a monitor pins its carrier thread
		writeLinesLock.lock();
		try {
			boolean autoFlush = w.isAutoFlush();
			w.setAutoFlush(false);
			try {
				for (String line : lines) {
					w.writeLine(line);
				}
			} finally {
				w.setAutoFlush(autoFlush);
			}
			w.flush();
		} finally {
			writeLinesLock.unlock();
		}
	}

	public void writeLine(String line) throws IOException {
		openWriter().writeLine(line);
		
	}
	
	public void write(String line) throws IOException {
		openWriter().write(line);		
	}
	

	public final int inputAvailable() throws IOException {
		return openReader().inputAvailable();
	}

	public long getLastReadTime() {
		ILineReader r = reader;
		return r == null ? 0 : Math.max(r.getLastReadTime(), connectTime);
	}

	public long getBytesOut() {
		return writer.getBytesOut();
	}

	public long getLastWriteTime() {
		ILineWriter w = writer;
		return w == null ? 0 : Math.max(w.getLastWriteTime(), connectTime);
	}
	

}

