package us.bringardner.parley.net;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Objects;

import javax.net.ssl.SSLHandshakeException;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.io.AbstractLineReader;
import us.bringardner.parley.io.CRLFLineReader;
import us.bringardner.parley.io.CRLFLineWriter;
import us.bringardner.parley.io.ILineReader;
import us.bringardner.parley.io.ILineWriter;
import us.bringardner.parley.io.compress.Compression;
import us.bringardner.parley.net.server.InputThrottle;

/**
 * A {@link HubConnection} as an {@link IConnection}, so that a processor written for a thread of its own (an
 * {@link us.bringardner.parley.net.server.AbstractCommandProcessor}, say) serves a connection of a hub. There is no socket:
 * {@link #getSocket()} is null, and what a processor wants of one is asked here ({@link #getRemoteAddress()},
 * {@link #getInputStream()}...).
 * <p>
 * It takes the connection's input stream as it is made, so the hub delivers no messages to the connection's hub processor.
 * A write waits while the peer is behind, as a socket's does.
 *
 * @since 2.0.0
 */
public class HubLineConnection implements IConnection {

	/** How many bytes may be waiting to be sent before a write waits for the peer */
	private static final int MAX_PENDING = 256 * 1024;
	private static final long TLS_HANDSHAKE_WAIT = 30000;

	private final HubConnection hub;
	private InputStream hubStream;
	private InputStream fromHub;
	private final OutputStream toHub;
	private final long connectTime = System.currentTimeMillis();

	private volatile ILineReader reader;
	private volatile ILineWriter writer;
	private volatile Compression compression;
	private volatile int maxLineLength;
	private volatile long writeStallTimeout = 60000;
	private volatile InputThrottle throttle;
	private final Object throttleLock = new Object();

	/** Takes the connection's input stream at once, for a processor that reads it */
	public HubLineConnection(HubConnection hub) {
		this(hub, true);
	}

	/**
	 * @param takeStream false for a processor that is given the hub's events: the input stream is left to the hub until
	 * something reads from this connection
	 */
	public HubLineConnection(HubConnection hub, boolean takeStream) {
		this.hub = Objects.requireNonNull(hub, "hub");
		this.toHub = new PacedOutputStream(hub.getOutputStream());
		if( takeStream ) {
			stream();
		}
	}

	private synchronized InputStream stream() {
		if( fromHub == null ) {
			hubStream = hub.getInputStream();
			fromHub = new FilterInputStream(hubStream) {
				@Override
				public void close() {
					// given up only with the connection: a line reader that is replaced must not give the stream back to the hub
				}
			};
		}
		return fromHub;
	}

	/** @return the hub's connection */
	public HubConnection getHubConnection() {
		return hub;
	}

	// ------------------------------------------------------------------ what a socket would answer

	@Override
	public void setSocket(Socket socket) {
		throw new UnsupportedOperationException("A connection on a hub has no socket");
	}

	/** @return null */
	@Override
	public Socket getSocket() {
		return null;
	}

	@Override
	public InetAddress getRemoteAddress() {
		try {
			String host = hub.getRemoteHost();
			return host == null ? null : InetAddress.getByName(host);
		} catch (UnknownHostException e) {
			return null;
		}
	}

	@Override
	public int getLocalPort() {
		return hub.getLocalPort();
	}

	@Override
	public boolean isClosed() {
		return !hub.isOpen();
	}

	@Override
	public InputStream getInputStream() {
		return compression == null ? stream() : openReaderStream();
	}

	@Override
	public OutputStream getOutputStream() {
		return toHub;
	}

	// ------------------------------------------------------------------ TLS, time, compression

	/** @return true once TLS is on, and from the start on a port that is TLS from the first byte */
	@Override
	public boolean isSecure() {
		HubListener l = hub.getListener();
		return hub.isSecure() || (l != null && l.isSecure());
	}

	/** Does nothing: the hub knows whether the connection is secure */
	@Override
	public void setSecure(boolean newSecure) {
	}

	/** Starts TLS with the server's own settings (the argument is not used) and waits for the handshake */
	@Override
	public void negotiateSecureSocket(String sslOrTsl) throws IOException {
		if( isSecure() ) {
			throw new IOException("Connection is already secure");
		}
		flush();
		hub.startTls();
		long end = System.currentTimeMillis() + TLS_HANDSHAKE_WAIT;
		while( !hub.isSecure() ) {
			if( !hub.isOpen() ) {
				throw new SSLHandshakeException("The connection closed during the TLS handshake");
			}
			if( System.currentTimeMillis() > end ) {
				throw new SSLHandshakeException("The TLS handshake did not finish");
			}
			pause(5);
		}
		// what was read ahead in the clear is dropped, as with a socket
		reader = null;
	}

	@Override
	public void setTimeout(int milliSeconds) {
		hub.setReadTimeout(milliSeconds);
	}

	@Override
	public int getTimeout() {
		return (int) hub.getReadTimeout();
	}

	@Override
	public synchronized void startCompression(Compression how) throws IOException {
		Objects.requireNonNull(how, "compression");
		if( !how.isStream() ) {
			throw new UnsupportedOperationException(how + " is not a stream a connection can have");
		}
		if( compression != null ) {
			throw new IllegalStateException("Compression has already started on this connection.");
		}
		flush();
		compression = how;
		reader = null;
		writer = null;
		compressedIn = null;
	}

	@Override
	public Compression getCompression() {
		return compression;
	}

	public int getMaxLineLength() {
		return maxLineLength;
	}

	/** Longest line {@link #readLine()} accepts, 0 = no limit */
	public void setMaxLineLength(int max) {
		maxLineLength = max;
		ILineReader r = reader;
		if( r instanceof AbstractLineReader ) {
			((AbstractLineReader) r).setMaxLineLength(max);
		}
	}

	/** @return how long a write waits for a peer that takes nothing, before it fails */
	public long getWriteStallTimeout() {
		return writeStallTimeout;
	}

	public void setWriteStallTimeout(long milliSeconds) {
		writeStallTimeout = milliSeconds;
	}

	@Override
	public void close() throws IOException {
		try {
			ILineWriter w = writer;
			if( w != null && hub.isOpen() ) {
				w.flush();
			}
		} finally {
			hub.closeAfterFlush();
			// the hub says the connection is closed (onClose) only once nothing holds its stream
			InputStream held;
			synchronized (this) {
				held = hubStream;
			}
			if( held != null ) {
				held.close();
			}
		}
	}

	// ------------------------------------------------------------------ lines

	private InputStream compressedIn;

	private synchronized InputStream openReaderStream() {
		try {
			if( compressedIn == null ) {
				compressedIn = compression.decompress(stream());
			}
			return compressedIn;
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The reader is made on the first use: it reads ahead, and a processor may want the stream to itself */
	private synchronized ILineReader reader() {
		ILineReader ret = reader;
		if( ret == null ) {
			CRLFLineReader r = new CRLFLineReader(getInputStream());
			r.setMaxLineLength(maxLineLength);
			reader = ret = r;
		}
		return ret;
	}

	private synchronized ILineWriter writer() throws IOException {
		ILineWriter ret = writer;
		if( ret == null ) {
			Compression how = compression;
			// each flush of the writer is a sync flush, so the peer can read what was written at once
			writer = ret = new CRLFLineWriter(how == null ? toHub : how.compress(toHub, -1, true), 8192);
		}
		return ret;
	}

	@Override
	public String readLine() throws IOException {
		String ret = reader().readLine();
		if( ret != null ) {
			waitForThrottle();
		}
		return ret;
	}

	@Override
	public int inputAvailable() throws IOException {
		return reader().inputAvailable();
	}

	@Override
	public long getBytesIn() {
		ILineReader r = reader;
		return r == null ? 0 : r.getBytesIn();
	}

	@Override
	public long getLastReadTime() {
		ILineReader r = reader;
		return r == null ? connectTime : Math.max(r.getLastReadTime(), connectTime);
	}

	@Override
	public void writeLine(String line) throws IOException {
		writer().writeLine(line);
	}

	@Override
	public void write(String line) throws IOException {
		writer().write(line);
	}

	@Override
	public void flush() throws IOException {
		ILineWriter w = writer;
		if( w != null ) {
			w.flush();
		}
	}

	@Override
	public void setAutoFlush(boolean trueOrFalse) {
		try {
			writer().setAutoFlush(trueOrFalse);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public boolean isAutoFlush() {
		ILineWriter w = writer;
		return w == null || w.isAutoFlush();
	}

	@Override
	public long getBytesOut() {
		ILineWriter w = writer;
		return w == null ? 0 : w.getBytesOut();
	}

	@Override
	public long getLastWriteTime() {
		ILineWriter w = writer;
		return w == null ? connectTime : Math.max(w.getLastWriteTime(), connectTime);
	}

	// ------------------------------------------------------------------ the input throttle

	private void waitForThrottle() throws IOException {
		while( true ) {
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
					if( throttle == t ) {
						throttleLock.wait(wait);
					}
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new InterruptedIOException("Interrupted while a line waited for the input throttle");
			}
		}
	}

	@Override
	public void setInputThrottle(long penaltyMillis, long limitMillis) {
		if( penaltyMillis > 0 && limitMillis < 0 ) {
			throw new IllegalArgumentException("The limit can't be negative: " + limitMillis);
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

	private static void pause(long millis) throws InterruptedIOException {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException();
		}
	}

	/** The hub takes writes without waiting; this waits, so that a slow peer doesn't make the bytes pile up */
	private final class PacedOutputStream extends OutputStream {
		private final OutputStream out;

		PacedOutputStream(OutputStream out) {
			this.out = out;
		}

		@Override
		public void write(int b) throws IOException {
			write(new byte[] { (byte) b }, 0, 1);
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			long pending = hub.getPendingBytes();
			long since = System.currentTimeMillis();
			while( pending > MAX_PENDING && hub.isOpen() ) {
				pause(5);
				long now = hub.getPendingBytes();
				if( now < pending ) {
					since = System.currentTimeMillis();
				} else if( System.currentTimeMillis() - since > writeStallTimeout ) {
					hub.close();
					throw new SocketTimeoutException("The peer has taken nothing for " + writeStallTimeout + " ms");
				}
				pending = now;
			}
			out.write(b, off, len);
		}
	}
}
