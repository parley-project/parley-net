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
package us.bringardner.parley.net.frame;

import java.io.IOException;
import java.io.InputStream;

/**
 * Frames that start with their length: a 1, 2 or 4 byte big-endian length, then that many bytes.
 * Options are those of {@link us.bringardner.parley.net.nio.LengthFieldFrameDecoder}.
 *
 * @since 2.0.0
 */
public class LengthFieldDecoder implements FrameDecoder {

	public static final int DEFAULT_MAX_FRAME_LENGTH = 256 * 1024;

	private final int lengthFieldSize;
	private final int maxFrameLength;
	private final boolean stripLength;

	/** A 4 byte length that is kept in the frame. */
	public LengthFieldDecoder() {
		this(4, DEFAULT_MAX_FRAME_LENGTH, false);
	}

	/**
	 * @param lengthFieldSize 1, 2 or 4
	 * @param maxFrameLength the longest payload accepted; a longer one is an error, so a peer can't use up the memory
	 * @param stripLength true to leave the length field off the frame
	 */
	public LengthFieldDecoder(int lengthFieldSize, int maxFrameLength, boolean stripLength) {
		if (lengthFieldSize != 1 && lengthFieldSize != 2 && lengthFieldSize != 4) {
			throw new IllegalArgumentException("lengthFieldSize must be 1, 2 or 4");
		}
		if (maxFrameLength <= 0) {
			throw new IllegalArgumentException("maxFrameLength must be > 0");
		}
		this.lengthFieldSize = lengthFieldSize;
		this.maxFrameLength = maxFrameLength;
		this.stripLength = stripLength;
	}

	@Override
	public byte[] decode(InputStream in) throws IOException {
		byte[] header = in.readNBytes(lengthFieldSize);
		if (header.length < lengthFieldSize) {
			return null;
		}
		long len = 0;
		for (byte h : header) {
			len = (len << 8) | (h & 0xffL);
		}
		if (len > maxFrameLength) {
			throw new IOException("Frame length " + len + " is larger than the maximum " + maxFrameLength);
		}
		byte[] payload = in.readNBytes((int) len);
		if (payload.length < len) {
			return null;
		}
		if (stripLength) {
			return payload;
		}
		byte[] ret = new byte[lengthFieldSize + payload.length];
		System.arraycopy(header, 0, ret, 0, lengthFieldSize);
		System.arraycopy(payload, 0, ret, lengthFieldSize, payload.length);
		return ret;
	}
}
