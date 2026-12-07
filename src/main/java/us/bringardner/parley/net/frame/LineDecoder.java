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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import us.bringardner.parley.io.LineTooLongException;
import us.bringardner.parley.net.nio.LineFrameDecoder.LineEnd;

/**
 * Frames that are lines. The frame does not include the line end. Options are those of
 * {@link us.bringardner.parley.net.nio.LineFrameDecoder}: how a line ends, whether empty lines
 * are skipped, and whether a line over the limit is cut or is an error.
 *
 * @since 2.0.0
 */
public class LineDecoder implements FrameDecoder {

	/** Longest line accepted by default (bytes, not counting the line end) */
	public static final int DEFAULT_MAX_LINE_LENGTH = 64 * 1024;

	private final int maxLineLength;
	private final LineEnd lineEnd;
	private final boolean skipEmptyLines;
	private final boolean truncateLongLines;
	// CR_OR_LF: the last line ended in a CR, so a LF that comes next belongs to it
	private boolean skipLf;

	public LineDecoder() {
		this(DEFAULT_MAX_LINE_LENGTH);
	}

	/** Lines end in LF or CR LF, empty lines are frames, and a line over the limit is an error. */
	public LineDecoder(int maxLineLength) {
		this(maxLineLength, LineEnd.LF, false, false);
	}

	public LineDecoder(int maxLineLength, LineEnd lineEnd, boolean skipEmptyLines, boolean truncateLongLines) {
		if (maxLineLength <= 0) {
			throw new IllegalArgumentException("maxLineLength must be > 0");
		}
		if (lineEnd == null) {
			throw new IllegalArgumentException("lineEnd must not be null");
		}
		this.maxLineLength = maxLineLength;
		this.lineEnd = lineEnd;
		this.skipEmptyLines = skipEmptyLines;
		this.truncateLongLines = truncateLongLines;
	}

	@Override
	public byte[] decode(InputStream in) throws IOException {
		while (true) {
			byte[] line = readLine(in);
			if (line == null) {
				return null;
			}
			if (line.length > 0 || !skipEmptyLines) {
				return line;
			}
		}
	}

	/**
	 * One line, or null when the input ends before its end. The state changes only when a line is
	 * returned, so a caller that resets the stream after a null starts again from the same place.
	 */
	private byte[] readLine(InputStream in) throws IOException {
		int b = in.read();
		if (b >= 0 && skipLf && b == '\n') {
			// the LF of a CR LF whose CR ended the last line
			b = in.read();
		}
		// the first max+2 bytes of the line: enough to cut it and to see a CR at its end
		ByteArrayOutputStream kept = new ByteArrayOutputStream();
		long count = 0;
		int prev = -1;
		boolean endedByCr = false;
		while (true) {
			if (b < 0) {
				return null;
			}
			boolean end;
			if (lineEnd == LineEnd.CR_OR_LF) {
				end = b == '\r' || b == '\n';
				endedByCr = b == '\r';
			} else if (lineEnd == LineEnd.CRLF) {
				end = b == '\n' && prev == '\r';
			} else {
				end = b == '\n';
			}
			if (end) {
				break;
			}
			count++;
			if (kept.size() < maxLineLength + 2) {
				kept.write(b);
			}
			if (!truncateLongLines && count > maxLineLength + 1L) {
				throw new LineTooLongException(maxLineLength);
			}
			prev = b;
			b = in.read();
		}
		byte[] line = kept.toByteArray();
		long length = count;
		if (lineEnd != LineEnd.CR_OR_LF && prev == '\r') {
			// the CR belongs to the line end
			length--;
			if (count == line.length) {
				line = java.util.Arrays.copyOf(line, line.length - 1);
			}
		}
		if (length > maxLineLength) {
			if (!truncateLongLines) {
				throw new LineTooLongException(maxLineLength);
			}
			line = cutAt(line, maxLineLength);
		}
		skipLf = endedByCr;
		return line;
	}

	// The first max bytes (fewer, to keep a UTF-8 character whole): line holds at least max+1 bytes here
	private static byte[] cutAt(byte[] line, int max) {
		int keep = max;
		int back = 0;
		while (keep > 0 && back < 3 && (line[keep] & 0xC0) == 0x80) {
			keep--;
			back++;
		}
		if ((line[keep] & 0xC0) == 0x80) {
			keep = max;
		}
		return java.util.Arrays.copyOf(line, keep);
	}
}
