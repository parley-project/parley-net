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
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketAddress;

import javax.net.ssl.SSLSession;

import us.bringardner.parley.net.Connection;

/**
 * The shared {@link Connection} over an {@link INioConnection}.
 * <p>
 * The input stream waits for bytes, so it can only be read on the handler's thread, which for a
 * processor is never a reactor thread ({@link NioServer#setProcessors}). While a handler call reads
 * it, the connection's next frame is not decoded.
 *
 * @author Tony Bringardner
 */
final class NioSharedConnection implements Connection {

	private final NioConnection connection;
	private final InputStream in = new InputStream() {
		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			int n = connection.readInline(one, 0, 1);
			return n < 0 ? -1 : one[0] & 0xff;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			java.util.Objects.checkFromIndexSize(off, len, b.length);
			return connection.readInline(b, off, len);
		}

		@Override
		public int available() {
			return connection.availableInline();
		}
	};
	private final OutputStream out = new OutputStream() {
		@Override
		public void write(int b) throws IOException {
			connection.write(new byte[] { (byte)b });
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			// write(byte[]) copies, the caller may reuse its array
			connection.write(java.util.Arrays.copyOfRange(b, off, off+len));
		}
	};

	NioSharedConnection(NioConnection connection) {
		this.connection = connection;
	}

	/** @return the connection this one is a view of, for the NIO extras */
	NioConnection nio() {
		return connection;
	}

	@Override
	public long getId() {
		return connection.getId();
	}

	@Override
	public SocketAddress getRemoteAddress() {
		return connection.getRemoteAddress();
	}

	@Override
	public SocketAddress getLocalAddress() {
		return connection.getLocalAddress();
	}

	@Override
	public boolean isOpen() {
		return connection.isOpen();
	}

	@Override
	public boolean isSecure() {
		return connection.isSecure();
	}

	@Override
	public InputStream getInputStream() {
		return in;
	}

	@Override
	public OutputStream getOutputStream() {
		return out;
	}

	@Override
	public void close() {
		connection.close();
	}

	@Override
	public void closeAfterFlush() {
		connection.closeAfterFlush();
	}

	@Override
	public void startTls() throws IOException {
		connection.startTls();
	}

	@Override
	public void stopTls() throws IOException {
		connection.stopTls();
	}

	@Override
	public SSLSession getSslSession() {
		return connection.getSslSession();
	}

	@Override
	public void setDeadline(long milliSeconds) {
		connection.setDeadline(milliSeconds);
	}

	@Override
	public long getDeadline() {
		return connection.getDeadline();
	}

	@Override
	public Object getAttribute(String name) {
		return connection.getAttribute(name);
	}

	@Override
	public void setAttribute(String name, Object value) {
		connection.setAttribute(name, value);
	}

	@Override
	public Object removeAttribute(String name) {
		return connection.removeAttribute(name);
	}

	@Override
	public String toString() {
		return connection.toString();
	}
}
