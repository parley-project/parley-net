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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLSession;

/**
 * One connection between a server (or a client) and its peer, as far as every implementation can
 * give it. A processor reads and writes through the streams, wraps them in line readers and
 * writers (parley-io) when its protocol is made of lines, and uses them directly when it is not.
 * <p>
 * It has no {@link java.net.Socket} and no {@link java.nio.ByteBuffer}: neither belongs to a
 * contract that must also hold when the connection is not a plain socket. What only one
 * implementation can give (pausing reads, byte counts) stays on that implementation's own type.
 *
 * @since 2.0.0
 */
public interface Connection extends Closeable {

	/** @return a number that identifies this connection among those of its server */
	long getId();

	SocketAddress getRemoteAddress();

	SocketAddress getLocalAddress();

	boolean isOpen();

	/** @return true when the connection is in TLS now: it changes with {@link #startTls()} and {@link #stopTls()} */
	boolean isSecure();

	/**
	 * What the processor reads from. While the processor reads from it inline (to take the rest of
	 * a request), the events are suspended: it is read by one party at a time.
	 */
	InputStream getInputStream() throws IOException;

	/** What the processor writes to; {@link OutputStream#flush()} sends what was written. */
	OutputStream getOutputStream() throws IOException;

	default void write(byte[] data) throws IOException {
		OutputStream out = getOutputStream();
		out.write(data);
		out.flush();
	}

	/** Write a line in UTF-8, ended with CRLF, and send it. */
	default void writeLine(String line) throws IOException {
		write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
	}

	/** Close the connection now. */
	@Override
	void close() throws IOException;

	/** Send what is waiting to be written, then close. */
	void closeAfterFlush() throws IOException;

	/**
	 * Start TLS on this connection, using the TLS settings of its server (or client). It replaces
	 * negotiating a secure socket by name.
	 */
	void startTls() throws IOException;

	/**
	 * End TLS and go on in clear text, as FTP's CCC does: close_notify is sent, and the peer's is
	 * waited for a bounded time.
	 */
	void stopTls() throws IOException;

	/** @return the TLS session (what the peer asked for by name, its certificates), or null when not secure */
	SSLSession getSslSession();

	/**
	 * Set a deadline: once it passes, {@link ProcessorListener#onDeadline} is raised. It is for
	 * what must happen within a time however much traffic there is (logging in, finishing a
	 * request); the idle time can't do that because any byte resets it. It is "about": an
	 * implementation checks deadlines at its own interval, so it may fire a little late.
	 *
	 * @param milliSeconds from now; 0 or less clears the deadline
	 */
	void setDeadline(long milliSeconds);

	default void clearDeadline() {
		setDeadline(0);
	}

	/** @return the time of the deadline in milliseconds since 1970, or 0 when there is none */
	long getDeadline();

	Object getAttribute(String name);

	void setAttribute(String name, Object value);

	Object removeAttribute(String name);
}
