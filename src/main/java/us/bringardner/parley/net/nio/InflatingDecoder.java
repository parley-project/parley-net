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
import java.nio.ByteBuffer;

import us.bringardner.parley.io.compress.StreamDecoder;

/**
 * A decoder for a connection whose input is compressed (see {@link INioConnection#startCompression}): what arrives is
 * inflated, and the inflated bytes go to the decoder the connection had, which splits them into frames as before.
 * <p>
 * How much is inflated is decided here, not by the peer: the inflated bytes wait in a buffer until the inner decoder
 * has made a frame of them, and a peer whose compressed bytes make more than {@link #getMaxPending()} bytes
 * without ending a frame is cut off, as an overlong frame is.
 *
 * @author Tony Bringardner
 */
public class InflatingDecoder implements IFrameDecoder, Closeable {

	/**
	 * How many inflated bytes may wait for the end of a frame, when nothing else is said. A connection allows as many as
	 * its input buffer holds, as it does for bytes that were not compressed.
	 */
	public static final int DEFAULT_MAX_PENDING = 64*1024;

	private final IFrameDecoder inner;
	private final StreamDecoder engine;
	private final int maxPending;
	private final byte[] chunk = new byte[8192];
	// Inflated, not yet made into frames: from position to limit
	private ByteBuffer plain = ByteBuffer.allocate(0);
	private boolean closed;

	public InflatingDecoder(IFrameDecoder inner, StreamDecoder engine) {
		this(inner, engine, DEFAULT_MAX_PENDING);
	}

	/**
	 * @param inner splits the inflated bytes into frames
	 * @param engine inflates; closed with this
	 * @param maxPending the most inflated bytes that may wait for the end of a frame
	 */
	public InflatingDecoder(IFrameDecoder inner, StreamDecoder engine, int maxPending) {
		if( inner == null || engine == null ) {
			throw new IllegalArgumentException("inner and engine are needed");
		}
		this.inner = inner;
		this.engine = engine;
		this.maxPending = Math.max(1, maxPending);
	}

	public int getMaxPending() {
		return maxPending;
	}

	/** @return the decoder the inflated bytes go to */
	public IFrameDecoder getInner() {
		return inner;
	}

	@Override
	public synchronized ByteBuffer decode(ByteBuffer in) throws IOException {
		if( closed ) {
			// the connection closed: nothing more is made of what arrived
			in.position(in.limit());
			return null;
		}
		// all that arrived is the engine's now; it is inflated as the inner decoder asks for more
		engine.feed(in);
		while( true ) {
			ByteBuffer frame = inner.decode(plain);
			if( frame != null ) {
				return frame;
			}
			if( plain.remaining() >= maxPending ) {
				throw new IOException("Compressed input has no end of a frame in "+maxPending+" bytes");
			}
			int n = engine.read(chunk, 0, Math.min(chunk.length, maxPending-plain.remaining()));
			if( n == 0 ) {
				return null;
			}
			ByteBuffer next = ByteBuffer.allocate(plain.remaining()+n);
			next.put(plain);
			next.put(chunk, 0, n);
			next.flip();
			plain = next;
		}
	}

	/** Ends the engine; the connection does this when it closes */
	@Override
	public synchronized void close() {
		closed = true;
		engine.close();
	}
}
