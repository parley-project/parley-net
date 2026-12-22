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

import java.io.Closeable;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import javax.net.ssl.SSLSession;

import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.net.server.LoginSession;
import us.bringardner.parley.net.server.SessionState;

/**
 * A non-blocking connection, the NIO counterpart of the framework's IConnection.
 * <p>
 * Nothing here blocks: writes are queued and sent by the connection's reactor thread, and
 * input arrives as frames (see {@link IFrameDecoder}) passed to the connection's
 * {@link INioHandler}. All methods may be called from any thread.
 *
 * @author Tony Bringardner
 */
public interface INioConnection extends Closeable, LoginSession {

	/**
	 * @return a number unique to this connection within the JVM
	 */
	public long getId();

	public SocketAddress getRemoteAddress();
	public SocketAddress getLocalAddress();

	/**
	 * @return true until the connection is closed
	 */
	public boolean isOpen();

	/**
	 * @return true if this end made the connection ({@link NioClient}), false if a server accepted it
	 */
	public boolean isClientMode();

	/**
	 * @return the server that accepted this connection, or null for a client connection
	 */
	public NioServer getServer();

	/**
	 * @return the handler that receives this connection's events
	 */
	public INioHandler getHandler();

	/**
	 * Queue data to be sent. The buffer (position to limit) now belongs to the connection,
	 * the caller must not change it after this call.
	 *
	 * @param data the bytes to send
	 * @throws IOException if the connection is closed (or closing)
	 */
	public void write(ByteBuffer data) throws IOException;

	/**
	 * Queue a copy of the bytes to be sent.
	 * @throws IOException if the connection is closed (or closing)
	 */
	public default void write(byte[] data) throws IOException {
		write(ByteBuffer.wrap(data.clone()));
	}

	/**
	 * Queue a line (UTF-8) followed by CR LF, e.g. the SSH identification string.
	 * @throws IOException if the connection is closed (or closing)
	 */
	public default void writeLine(String line) throws IOException {
		write(ByteBuffer.wrap((line+"\r\n").getBytes(StandardCharsets.UTF_8)));
	}

	/**
	 * @return bytes queued by write() and not yet sent. Use it to stop producing data
	 * for a slow peer.
	 */
	public long getPendingWriteBytes();

	/**
	 * Close at once, data not yet sent is dropped. Calling it more than once does nothing.
	 */
	@Override
	public void close();

	/**
	 * Close once all the data already queued has been sent. Later writes are refused.
	 */
	public void closeAfterFlush();

	/**
	 * Stop reading from the peer (flow control): the peer is slowed by TCP once the
	 * socket buffers fill. Frames already read are still delivered.
	 */
	public void pauseReading();

	/**
	 * Start reading again after {@link #pauseReading()}.
	 */
	public void resumeReading();

	public boolean isReadingPaused();

	/**
	 * Switch to TLS, the NIO counterpart of the framework's negotiateSecureSocket (STARTTLS, 
	 * AUTH TLS...). Data queued before this call is sent in clear text, data after it 
	 * encrypted, so a server replies (e.g. "220 Ready to start TLS") and then calls this; 
	 * a client calls it when that reply arrives. Input not yet passed to the handler is 
	 * treated as TLS. Writes may go on at once, they are sent once the handshake is done.
	 * <p>
	 * The server's TLS settings (SecureBaseObject: key store...) or the client's (trust 
	 * managers, host name check) are used.
	 * 
	 * @throws IOException if the connection is closed or TLS isn't available (no SSLContext)
	 * @throws IllegalStateException if TLS has already started
	 */
	public void startTls() throws IOException;

	/**
	 * End TLS on this connection, the counterpart of {@link #startTls()} (FTP's CCC, RFC 4217).
	 * It does not wait: data queued before this call is sent encrypted, then our close_notify;
	 * data written after it goes out in clear text, and from the peer's close_notify on, input
	 * arrives as clear text. Bytes the peer sent after its close_notify, already received, are
	 * clear text too. The handler sees nothing special, only that later frames are clear.
	 * <p>
	 * If the peer's close_notify does not arrive within the server's tlsShutdownTimeout, the
	 * connection goes on in clear text anyway and discards the TLS bytes it could not read.
	 * {@link #isSecure()} is false from this call on.
	 *
	 * @throws IOException if the connection is closed
	 * @throws IllegalStateException if TLS is not on, or is already being ended
	 */
	public void stopTls() throws IOException;

	/**
	 * Compress what is sent and inflate what is received, from now on (the COMPRESS command of IMAP, IRC's Z option).
	 * What was written before the call goes out as it was, what is written after it is compressed (and then encrypted,
	 * if TLS is on). What the connection has already received and not decoded is taken to be compressed: the caller
	 * is to call this as the peer starts compressing, as it does with {@link #startTls()}. The frames the handler is
	 * given are the same as before, only the bytes on the wire differ.
	 * <p>
	 * The connection ends the compression's memory when it closes.
	 *
	 * @param compression how: only {@link us.bringardner.parley.io.compress.Compression#DEFLATE} is a stream
	 * @throws IOException if the connection is closed
	 * @throws IllegalStateException if compression has already started
	 * @throws UnsupportedOperationException if the compression can't be a stream, or this connection can't compress
	 */
	public default void startCompression(us.bringardner.parley.io.compress.Compression compression) throws IOException {
		throw new UnsupportedOperationException("This connection can't compress");
	}

	/**
	 * @return how the connection is compressed since {@link #startCompression}, or null
	 */
	public default us.bringardner.parley.io.compress.Compression getCompression() {
		return null;
	}

	/**
	 * Slow a client that sends messages faster than the protocol allows, without losing one (RFC 2812 section 5.8 is the
	 * model, see {@link us.bringardner.parley.net.server.InputThrottle}): each message handled moves a timer on by the penalty,
	 * and while the timer is more than the limit ahead of now the next message waits. It counts messages, not bytes. A call
	 * replaces the throttle, and a message that is waiting is let through again by the new one.
	 *
	 * @param penaltyMillis how far each message moves the timer on; 0 or less turns the throttle off
	 * @param limitMillis how far ahead of now the timer may run; 0 or more (a burst of limit/penalty messages is not held)
	 * @throws IllegalArgumentException if the limit is negative
	 * @throws UnsupportedOperationException if this connection can't throttle its input
	 * @since 2.0.0
	 */
	public default void setInputThrottle(long penaltyMillis, long limitMillis) {
		throw new UnsupportedOperationException("This connection can't throttle its input");
	}

	/** @return the penalty of the input throttle in milliseconds, 0 if there is none */
	public default long getInputPenalty() {
		return 0;
	}

	/** @return the limit of the input throttle in milliseconds, 0 if there is none (see {@link #getInputPenalty()}) */
	public default long getInputLimit() {
		return 0;
	}

	/**
	 * @return true once a TLS handshake has finished on this connection
	 */
	public boolean isSecure();

	/**
	 * @return the TLS session (peer certificates, cipher...), null if TLS has not started
	 */
	public SSLSession getSslSession();

	/**
	 * @return the listener of the server this connection came in on, null if it didn't come in on one (a client
	 *  connection). A protocol reads it to treat the ports of one server differently, for example by
	 *  {@link NioListener#getName()}.
	 * @since 2.0.1
	 */
	default NioListener getListener() {
		return null;
	}

	/**
	 * @return the decoder that splits the input into frames
	 */
	public IFrameDecoder getDecoder();

	/**
	 * Change how the input is split into frames. Takes effect with the next frame, so a
	 * handler can switch protocols in onMessage (SSH: a version line, then binary packets).
	 *
	 * @param decoder the new decoder (not null)
	 */
	public void setDecoder(IFrameDecoder decoder);

	/**
	 * Asks the server ({@link NioServer#checkPermission}) with {@link #getRequester()}. A client
	 * connection has no server, so it is DENIED.
	 */
	@Override
	public default AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
		NioServer server = getServer();
		if( server == null ) {
			return AuthorizationResult.denied("a client connection");
		}
		return server.checkPermission(getRequester(), needed, resource);
	}

	public Object getAttribute(String name);

	/**
	 * Setting a null value removes the name.
	 */
	public void setAttribute(String name, Object value);
	public Object removeAttribute(String name);

	/**
	 * @return this connection's attributes (session values), a thread safe map
	 */
	public Map<String,Object> getAttributes();

	/**
	 * Set a deadline: once it passes, the handler's {@link INioHandler#onDeadline} is called
	 * (which closes the connection unless the handler overrides it). Use it for anything that
	 * must happen within a time limit however much traffic there is, e.g. logging in, or
	 * finishing a request. The idle time can't do that: any byte resets it.
	 * <p>
	 * The reactor checks deadlines with its idle checks, about once a second by default
	 * ({@link NioReactor#setIdleCheckInterval}), so they fire up to that much late.
	 *
	 * @param milliSeconds from now; 0 or less clears the deadline
	 */
	public void setDeadline(long milliSeconds);

	/** Clear the deadline (same as setDeadline(0)). */
	public default void clearDeadline() {
		setDeadline(0);
	}

	/** @return when the deadline passes (System.currentTimeMillis() time), 0 if none is set */
	public long getDeadline();

	public long getBytesIn();
	public long getBytesOut();
	public long getConnectTime();
	public long getLastReadTime();
	public long getLastWriteTime();

	/**
	 * @return what this connection knows about its session, to waive its login time limit
	 *         ({@link SessionState#waiveLoginTimeLimit()}) for one
	 * @since 2.0.1
	 */
	SessionState getSession();
}
