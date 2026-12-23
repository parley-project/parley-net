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
 * Cuts the input of a connection into frames: the units of a protocol (a line, a length-prefixed
 * message). It works on a stream, so code that reads a stream (a processor on a
 * {@link us.bringardner.parley.net.server.Server}, say) can use it. The
 * connections of a hub have their own decoders on byte buffers ({@link us.bringardner.parley.net.nio.IFrameDecoder}).
 * <p>
 * The caller marks the stream before each call. A decoder that finds the input ends before a
 * whole frame returns null and the caller resets the stream to the mark and calls again when
 * more has come. On a blocking stream the read waits for the input, so null means the stream
 * ended. A decoder has state for one connection and is not shared.
 * <p>
 * {@link us.bringardner.parley.net.nio.IFrameDecoder} does the same on a
 * {@link java.nio.ByteBuffer}, for the NIO server.
 *
 * @since 2.0.0
 */
public interface FrameDecoder {

	/**
	 * @param in the input, which supports mark and reset and is marked at the start of the frame
	 * @return the next frame, with whatever the protocol drops (a line end, a length field) already
	 * left off, or null when the input ends before the frame does
	 * @throws IOException when the input is not a frame the decoder accepts (a line that is too
	 * long); the connection is closed
	 */
	byte[] decode(InputStream in) throws IOException;
}
