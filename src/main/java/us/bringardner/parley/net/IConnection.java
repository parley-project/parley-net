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
/**
 * 
 */
package us.bringardner.parley.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;


import us.bringardner.parley.io.ILineReader;
import us.bringardner.parley.io.ILineWriter;

/**
 * Objects that implement this Interface know how to
 * manage the communication with a client on a connection 
 * accepted by a Server.
 * 
 * @author Tony Bringardner
 *
 */
public interface IConnection extends ILineReader, ILineWriter {

	
	
	/**
	 * @param socket The Socket 
	 * @throws IOException 
	 */
	public void setSocket(Socket socket) throws IOException;
	
	/**
	 * @return The Socket 
	 */
	public Socket getSocket();

	/**
	 * The peer's address. This and the next four are what a processor needs of a connection, so it doesn't have to go to
	 * the socket: a connection that has none (one on a hub, {@link HubLineConnection}) answers them itself.
	 *
	 * @return the address, or null when there is no connection
	 */
	public default InetAddress getRemoteAddress() {
		Socket s = getSocket();
		return s == null ? null : s.getInetAddress();
	}

	/** @return the port on this side, 0 when there is no connection */
	public default int getLocalPort() {
		Socket s = getSocket();
		return s == null ? 0 : s.getLocalPort();
	}

	/** @return true once the connection is closed, or before there is one */
	public default boolean isClosed() {
		Socket s = getSocket();
		return s == null || s.isClosed();
	}

	/**
	 * The bytes as they arrive, for a protocol that does its own framing. A read waits at most {@link #getTimeout()}.
	 * Lines read with {@link #readLine()} and bytes read here are not to be mixed: the line reader reads ahead.
	 */
	public default InputStream getInputStream() throws IOException {
		return openSocket().getInputStream();
	}

	/** @return where bytes are written as they are; flush what was written with {@link #writeLine} first */
	public default OutputStream getOutputStream() throws IOException {
		return openSocket().getOutputStream();
	}

	private Socket openSocket() throws IOException {
		Socket s = getSocket();
		if( s == null ) {
			throw new IOException("Connection is closed");
		}
		return s;
	}

	
	
	
	
	public void setSecure(boolean newSecure);
	public boolean isSecure();
		
	public void setTimeout(int milliSeconds);
	public int getTimeout();

	
	/**
	 * Close this Connection. 
	 * @throws IOException 
	 */
	public void close() throws IOException;

	/**
	 * @param sslOrTsl
	 */
	public void negotiateSecureSocket(String sslOrTsl) throws IOException;

	/**
	 * Write several lines and flush once, so they go out together (one write, one TCP segment
	 * or TLS record when they fit) instead of one per line.
	 * @param lines the lines, without line ends
	 * @throws IOException if the connection fails
	 */
	public default void writeLines(java.util.List<String> lines) throws IOException {
		for (String line : lines) {
			writeLine(line);
		}
		flush();
	}
	
	/**
	 * Compress what is written and inflate what is read, from now on (the COMPRESS command of IMAP). Lines already
	 * written are flushed first, in the clear. The caller starts it when the peer will not send until it has seen the
	 * answer, as the commands that start compression make it: bytes of the peer's already read ahead are not taken to
	 * be compressed.
	 *
	 * @param compression how: {@link us.bringardner.parley.io.compress.Compression#DEFLATE} is the stream a connection has
	 * @throws IOException if the connection fails
	 * @throws IllegalStateException if compression has already started, or TLS is started after it
	 * @throws UnsupportedOperationException if this connection can't compress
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

}
