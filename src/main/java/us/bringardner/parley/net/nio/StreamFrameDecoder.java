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
import java.nio.ByteBuffer;

import us.bringardner.parley.net.frame.FrameDecoder;

/**
 * Lets a stream based {@link FrameDecoder} cut frames out of NIO's buffer, so a decoder is written
 * once for both server implementations.
 * <p>
 * The decoder reads a stream over the bytes received. If it finds the input ends before a whole frame
 * (it returns null) nothing is consumed and the bytes are offered again when more have come.
 *
 * @author Tony Bringardner
 */
public class StreamFrameDecoder implements IFrameDecoder {

	private final FrameDecoder decoder;

	public StreamFrameDecoder(FrameDecoder decoder) {
		this.decoder = java.util.Objects.requireNonNull(decoder, "decoder");
	}

	@Override
	public ByteBuffer decode(ByteBuffer in) throws IOException {
		BufferStream stream = new BufferStream(in.duplicate());
		byte[] frame = decoder.decode(stream);
		if( frame == null ) {
			return null;
		}
		in.position(stream.buffer.position());
		return ByteBuffer.wrap(frame);
	}

	/** The bytes of a buffer as a stream that supports mark and reset */
	private static final class BufferStream extends InputStream {
		private final ByteBuffer buffer;
		private int mark;

		BufferStream(ByteBuffer buffer) {
			this.buffer = buffer;
			this.mark = buffer.position();
		}

		@Override
		public int read() {
			return buffer.hasRemaining() ? buffer.get() & 0xff : -1;
		}

		@Override
		public int read(byte[] b, int off, int len) {
			if( len == 0 ) {
				return 0;
			}
			if( !buffer.hasRemaining() ) {
				return -1;
			}
			int n = Math.min(len, buffer.remaining());
			buffer.get(b, off, n);
			return n;
		}

		@Override
		public int available() {
			return buffer.remaining();
		}

		@Override
		public boolean markSupported() {
			return true;
		}

		@Override
		public void mark(int readlimit) {
			mark = buffer.position();
		}

		@Override
		public void reset() {
			buffer.position(mark);
		}
	}
}
