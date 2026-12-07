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
package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.AbstractSessionProcessor;
import us.bringardner.parley.net.Connection;

/** A Processor runs on NioServer, gets the same events as on BlockingServer, and may read inline. */
class NioServerProcessorTest {

	private final List<String> events = new CopyOnWriteArrayList<>();
	private final CountDownLatch closed = new CountDownLatch(1);
	private NioServer server;

	/** Says hello when connected, echoes frames, fails on "boom", closes on "quit". */
	private class EchoProcessor extends AbstractSessionProcessor {
		@Override
		public void onConnect(Connection connection) throws Exception {
			events.add("connect");
			connection.writeLine("hello");
		}

		@Override
		public void onFrame(Connection connection, InputStream frame) throws Exception {
			String line = new String(frame.readAllBytes(), StandardCharsets.UTF_8);
			events.add("frame:" + line);
			if ("boom".equals(line)) {
				throw new IllegalStateException("boom");
			}
			if (line.startsWith("data ")) {
				// the rest of the request is read inline from the connection
				byte[] data = connection.getInputStream().readNBytes(Integer.parseInt(line.substring(5)));
				connection.writeLine("got:" + new String(data, StandardCharsets.UTF_8));
				return;
			}
			if ("quit".equals(line)) {
				connection.writeLine("bye");
				connection.closeAfterFlush();
				return;
			}
			connection.writeLine("echo:" + line);
		}

		@Override
		public void onError(Connection connection, Throwable error) {
			events.add("error:" + error.getMessage());
		}

		@Override
		public void onClose(Connection connection) {
			events.add("close");
			closed.countDown();
		}
	}

	@BeforeEach
	void setUp() throws IOException {
		server = new NioServer(0, "NioProcessorEcho-" + System.nanoTime());
		server.setProcessors(EchoProcessor::new);
		server.startAndWait(5000);
	}

	@AfterEach
	void tearDown() {
		server.stop();
	}

	private Socket connect() throws IOException {
		Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
		s.setSoTimeout(5000);
		return s;
	}

	@Test
	void greetsEchoesAndEndsOnQuit() throws Exception {
		try (Socket s = connect()) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			assertEquals("hello", in.readLine());
			s.getOutputStream().write("one\r\ntwo\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("echo:one", in.readLine());
			assertEquals("echo:two", in.readLine());
			s.getOutputStream().write("quit\r\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("bye", in.readLine());
			assertNull(in.readLine(), "the server closed after the flush");
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		assertEquals(List.of("connect", "frame:one", "frame:two", "frame:quit", "close"), events);
	}

	@Test
	void aLineInTwoPartsIsOneFrame() throws Exception {
		try (Socket s = connect()) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			assertEquals("hello", in.readLine());
			s.getOutputStream().write("par".getBytes(StandardCharsets.UTF_8));
			s.getOutputStream().flush();
			Thread.sleep(200);
			s.getOutputStream().write("tial\r\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("echo:partial", in.readLine());
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS));
	}

	@Test
	void aFailedFrameDoesNotEndTheSession() throws Exception {
		try (Socket s = connect()) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			assertEquals("hello", in.readLine());
			s.getOutputStream().write("boom\r\nafter\r\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("echo:after", in.readLine());
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		assertTrue(events.contains("error:boom"));
	}

	@Test
	void theClientClosingEndsTheSessionAndTakesItOffTheServer() throws Exception {
		try (Socket s = connect()) {
			new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
			assertEquals(1, server.getConnectionCount());
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		long end = System.currentTimeMillis() + 5000;
		while (server.getConnectionCount() > 0 && System.currentTimeMillis() < end) {
			Thread.sleep(20);
		}
		assertEquals(0, server.getConnectionCount());
	}

	@Test
	void aHandlerReadsTheRestOfARequestInline() throws Exception {
		try (Socket s = connect()) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			assertEquals("hello", in.readLine());
			// part of the data comes with the command, the rest later: the handler waits for it
			s.getOutputStream().write("data 10\r\nabcd".getBytes(StandardCharsets.UTF_8));
			s.getOutputStream().flush();
			Thread.sleep(200);
			s.getOutputStream().write("efghij".getBytes(StandardCharsets.UTF_8));
			assertEquals("got:abcdefghij", in.readLine());
			// the next frame is decoded after the inline read
			s.getOutputStream().write("next\r\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("echo:next", in.readLine());
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS));
	}

	@Test
	void theClientClosingWhileAHandlerReadsInlineEndsTheRead() throws Exception {
		try (Socket s = connect()) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			assertEquals("hello", in.readLine());
			s.getOutputStream().write("data 10\r\nab".getBytes(StandardCharsets.UTF_8));
			s.getOutputStream().flush();
			Thread.sleep(200);
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		assertTrue(events.contains("frame:data 10"));
	}

	@Test
	void stoppingTheServerClosesTheSession() throws Exception {
		try (Socket s = connect()) {
			new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
			server.stop();
			assertTrue(closed.await(10, TimeUnit.SECONDS));
		}
	}
}
