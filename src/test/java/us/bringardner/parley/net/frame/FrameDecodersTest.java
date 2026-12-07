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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.io.LineTooLongException;
import us.bringardner.parley.net.nio.LineFrameDecoder.LineEnd;

/** The stream decoders give the frames the ByteBuffer ones do. */
class FrameDecodersTest {

	private static ByteArrayInputStream in(String s) {
		return new ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1));
	}

	private static String next(FrameDecoder d, ByteArrayInputStream in) throws IOException {
		in.mark(1 << 20);
		byte[] f = d.decode(in);
		return f == null ? null : new String(f, StandardCharsets.ISO_8859_1);
	}

	@Test
	void lfAndCrlfLines() throws IOException {
		LineDecoder d = new LineDecoder();
		ByteArrayInputStream in = in("one\ntwo\r\n\r\nthree");
		assertEquals("one", next(d, in));
		assertEquals("two", next(d, in));
		assertEquals("", next(d, in));
		assertNull(next(d, in), "the last line has no end yet");
	}

	@Test
	void anIncompleteLineCanBeResetAndReadAgain() throws IOException {
		LineDecoder d = new LineDecoder();
		ByteArrayInputStream in = in("abc");
		in.mark(100);
		assertNull(d.decode(in));
		in.reset();
		assertEquals(3, in.available());
	}

	@Test
	void crlfOnlyKeepsALoneLf() throws IOException {
		LineDecoder d = new LineDecoder(100, LineEnd.CRLF, false, false);
		ByteArrayInputStream in = in("a\nb\r\nc\rd\r\n");
		assertEquals("a\nb", next(d, in));
		assertEquals("c\rd", next(d, in));
	}

	@Test
	void crOrLfIncludingCrLfAsOne() throws IOException {
		LineDecoder d = new LineDecoder(100, LineEnd.CR_OR_LF, false, false);
		ByteArrayInputStream in = in("a\rb\nc\r\nd\r\n");
		assertEquals("a", next(d, in));
		assertEquals("b", next(d, in));
		assertEquals("c", next(d, in));
		assertEquals("d", next(d, in));
		assertNull(next(d, in));
	}

	@Test
	void emptyLinesCanBeSkipped() throws IOException {
		LineDecoder d = new LineDecoder(100, LineEnd.LF, true, false);
		ByteArrayInputStream in = in("\n\r\nx\n");
		assertEquals("x", next(d, in));
	}

	@Test
	void aLineOverTheLimitIsAnError() {
		LineDecoder d = new LineDecoder(5);
		assertThrows(LineTooLongException.class, () -> d.decode(in("123456\n")));
		assertThrows(LineTooLongException.class, () -> d.decode(in("1234567890123456789")), "refused before its end");
	}

	@Test
	void aLineAtTheLimitIsFineEvenWithACr() throws IOException {
		LineDecoder d = new LineDecoder(5);
		ByteArrayInputStream in = in("12345\r\n12345\n");
		assertEquals("12345", next(d, in));
		assertEquals("12345", next(d, in));
	}

	@Test
	void aLongLineCanBeCut() throws IOException {
		LineDecoder d = new LineDecoder(5, LineEnd.LF, false, true);
		ByteArrayInputStream in = in("123456789\nok\n");
		assertEquals("12345", next(d, in));
		assertEquals("ok", next(d, in));
	}

	@Test
	void aCutKeepsAUtf8CharacterWhole() throws IOException {
		LineDecoder d = new LineDecoder(4, LineEnd.LF, false, true);
		// 'abc' + e-acute (2 bytes): the cut at 4 would split it
		ByteArrayInputStream in = new ByteArrayInputStream("abcéxyz\n".getBytes(StandardCharsets.UTF_8));
		in.mark(100);
		assertArrayEquals("abc".getBytes(StandardCharsets.UTF_8), d.decode(in));
	}

	@Test
	void lengthFieldFrames() throws IOException {
		LengthFieldDecoder d = new LengthFieldDecoder(2, 100, true);
		ByteArrayInputStream in = new ByteArrayInputStream(new byte[] { 0, 3, 'a', 'b', 'c', 0, 1, 'd', 0, 5, 'x' });
		in.mark(100);
		assertArrayEquals(new byte[] { 'a', 'b', 'c' }, d.decode(in));
		in.mark(100);
		assertArrayEquals(new byte[] { 'd' }, d.decode(in));
		in.mark(100);
		assertNull(d.decode(in), "the third frame is not all there");
	}

	@Test
	void lengthFieldKeptWhenNotStripped() throws IOException {
		LengthFieldDecoder d = new LengthFieldDecoder(1, 100, false);
		ByteArrayInputStream in = new ByteArrayInputStream(new byte[] { 2, 'h', 'i' });
		assertArrayEquals(new byte[] { 2, 'h', 'i' }, d.decode(in));
	}

	@Test
	void lengthFieldOverTheLimitIsAnError() {
		LengthFieldDecoder d = new LengthFieldDecoder(1, 3, true);
		assertThrows(IOException.class, () -> d.decode(new ByteArrayInputStream(new byte[] { 9, 1, 2 })));
	}
}
