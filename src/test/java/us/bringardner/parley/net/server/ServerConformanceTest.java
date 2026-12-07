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
package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.AbstractSessionProcessor;
import us.bringardner.parley.net.Connection;

/**
 * What a {@link Server} implementation must do for a processor (D21 of the design). It is written
 * once against the contract; a subclass says which implementation the factory builds, and the same
 * tests run on each. An implementation counts as one only when it passes.
 * <p>
 * The processor is the same for every implementation: it says hello, echoes lines, and does what a
 * line asks (quit, close, data N, deadline, STARTTLS, CCC).
 */
abstract class ServerConformanceTest {

	private static final String KEYSTORE = "/test-keystore.p12";
	private static final String PASSWORD = "changeit";

	/** What the processor saw, in order */
	private final List<String> events = Collections.synchronizedList(new ArrayList<>());
	private final CountDownLatch closed = new CountDownLatch(1);
	private final List<Socket> sockets = Collections.synchronizedList(new ArrayList<>());
	private final String name = getClass().getSimpleName() + System.nanoTime();
	private AbstractNetServer server;

	/** @return the implementation the factory is asked for */
	abstract ServerImplementation implementation();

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
			switch (line) {
			case "boom":
				throw new IllegalStateException("boom");
			case "quit":
				connection.writeLine("bye");
				connection.closeAfterFlush();
				return;
			case "close":
				connection.close();
				return;
			case "deadline":
				connection.setDeadline(300);
				connection.writeLine("deadline set");
				return;
			case "STARTTLS":
				connection.writeLine("220 ready for tls");
				connection.startTls();
				return;
			case "CCC":
				connection.writeLine("200 ok");
				connection.stopTls();
				connection.writeLine("clear after ccc");
				return;
			default:
				break;
			}
			if (line.startsWith("data ")) {
				byte[] data = connection.getInputStream().readNBytes(Integer.parseInt(line.substring(5)));
				connection.writeLine("got:" + new String(data, StandardCharsets.UTF_8));
				return;
			}
			connection.writeLine("echo:" + line + " secure=" + connection.isSecure());
		}

		@Override
		public void onIdle(Connection connection) throws Exception {
			events.add("idle");
			super.onIdle(connection);
		}

		@Override
		public void onDeadline(Connection connection) throws Exception {
			events.add("deadline");
			connection.writeLine("deadline passed");
			connection.closeAfterFlush();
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
	void setUp() throws Exception {
		System.setProperty(name + ".implementation", implementation().name());
		server = (AbstractNetServer) new DefaultServerFactory().newServer(name, 0, EchoProcessor::new);
		server.setKeyStoreType("PKCS12");
		server.setKeyStoreFileName(KEYSTORE);
		server.setKeyStorePassword(PASSWORD);
	}

	@AfterEach
	void tearDown() throws Exception {
		System.clearProperty(name + ".implementation");
		for (Socket s : sockets) {
			s.close();
		}
		server.stop();
	}

	private void start() throws IOException {
		server.startAndWait(5000);
	}

	private Socket connect() throws IOException {
		Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
		s.setSoTimeout(5000);
		sockets.add(s);
		return s;
	}

	/** One byte at a time: nothing is read ahead of what the caller asks for */
	private static String readLine(InputStream in) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		int b;
		while ((b = in.read()) >= 0 && b != '\n') {
			if (b != '\r') {
				bytes.write(b);
			}
		}
		if (b < 0 && bytes.size() == 0) {
			return null;
		}
		return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
	}

	private static void writeLine(OutputStream out, String line) throws IOException {
		out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	private static SSLContext trustingContext() throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		try (InputStream in = ServerConformanceTest.class.getResourceAsStream(KEYSTORE)) {
			ks.load(in, PASSWORD.toCharArray());
		}
		TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(ks);
		SSLContext ret = SSLContext.getInstance("TLS");
		ret.init(null, tmf.getTrustManagers(), null);
		return ret;
	}

	private SSLSocket startTls(Socket raw) throws Exception {
		assertEquals("hello", readLine(raw.getInputStream()));
		writeLine(raw.getOutputStream(), "STARTTLS");
		assertEquals("220 ready for tls", readLine(raw.getInputStream()));
		SSLSocket ssl = (SSLSocket) trustingContext().getSocketFactory().createSocket(raw, "localhost", raw.getPort(), false);
		ssl.startHandshake();
		return ssl;
	}

	// ---------------------------------------------------------------- connect and frames

	@Test
	void connectGreetsAndFramesArriveInOrder() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		s.getOutputStream().write("one\r\ntwo\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("echo:one secure=false", readLine(s.getInputStream()));
		assertEquals("echo:two secure=false", readLine(s.getInputStream()));
		s.close();
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		assertEquals(List.of("connect", "frame:one", "frame:two", "close"), events);
	}

	@Test
	void aFrameInTwoPartsIsOneFrame() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		s.getOutputStream().write("par".getBytes(StandardCharsets.UTF_8));
		s.getOutputStream().flush();
		Thread.sleep(200);
		s.getOutputStream().write("tial\r\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("echo:partial secure=false", readLine(s.getInputStream()));
	}

	@Test
	void aFailedFrameDoesNotEndTheSession() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		s.getOutputStream().write("boom\r\nafter\r\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("echo:after secure=false", readLine(s.getInputStream()));
		assertTrue(events.contains("error:boom"));
	}

	@Test
	void aHandlerReadsTheRestOfARequestInline() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		s.getOutputStream().write("data 10\r\nabcd".getBytes(StandardCharsets.UTF_8));
		s.getOutputStream().flush();
		Thread.sleep(200);
		s.getOutputStream().write("efghij".getBytes(StandardCharsets.UTF_8));
		assertEquals("got:abcdefghij", readLine(s.getInputStream()));
		writeLine(s.getOutputStream(), "next");
		assertEquals("echo:next secure=false", readLine(s.getInputStream()));
	}

	// ---------------------------------------------------------------- close

	@Test
	void closeAfterFlushSendsWhatWasWrittenThenCloses() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		writeLine(s.getOutputStream(), "quit");
		assertEquals("bye", readLine(s.getInputStream()));
		assertNull(readLine(s.getInputStream()), "the server closed after the flush");
		assertTrue(closed.await(5, TimeUnit.SECONDS));
	}

	@Test
	void theProcessorClosingTheConnectionEndsTheSessionOnce() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		writeLine(s.getOutputStream(), "close");
		assertNull(readLine(s.getInputStream()));
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		Thread.sleep(200);
		assertEquals(1, events.stream().filter("close"::equals).count());
	}

	@Test
	void stoppingTheServerClosesTheSession() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		server.stop();
		assertTrue(closed.await(10, TimeUnit.SECONDS));
	}

	@Test
	void theServerCountsAndListsItsConnections() throws Exception {
		start();
		assertEquals(0, server.getConnectionCount());
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		assertEquals(1, server.getConnectionCount());
		List<ParleyConnection> list = server.getConnectionList();
		assertEquals(1, list.size());
		assertFalse(list.get(0).isSecure());
		assertTrue(list.get(0).getRemote().startsWith("127.0.0.1:") || list.get(0).getRemote().contains(":"), list.get(0).getRemote());
		s.close();
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		long end = System.currentTimeMillis() + 5000;
		while (server.getConnectionCount() > 0 && System.currentTimeMillis() < end) {
			Thread.sleep(20);
		}
		assertEquals(0, server.getConnectionCount());
		assertTrue(server.getConnectionList().isEmpty());
	}

	@Test
	void stopWithATimeoutWaitsForTheServerToEnd() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		assertTrue(server.stop(10000), "the server ended within the time");
		assertFalse(server.isRunning());
		assertTrue(closed.await(5, TimeUnit.SECONDS));
	}

	// ---------------------------------------------------------------- idle and deadline

	@Test
	void anIdleConnectionRaisesIdleAndIsClosed() throws Exception {
		server.setMaxIdleTime(500);
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		assertNull(readLine(s.getInputStream()), "closed when idle");
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		assertTrue(events.contains("idle"));
	}

	@Test
	void theDeadlineRaisesOnDeadline() throws Exception {
		start();
		Socket s = connect();
		assertEquals("hello", readLine(s.getInputStream()));
		writeLine(s.getOutputStream(), "deadline");
		assertEquals("deadline set", readLine(s.getInputStream()));
		assertEquals("deadline passed", readLine(s.getInputStream()));
		assertNull(readLine(s.getInputStream()));
		assertTrue(closed.await(5, TimeUnit.SECONDS));
		assertTrue(events.contains("deadline"));
	}

	// ---------------------------------------------------------------- TLS

	@Test
	void startTlsSecuresTheConnection() throws Exception {
		start();
		SSLSocket ssl = startTls(connect());
		writeLine(ssl.getOutputStream(), "hi");
		assertEquals("echo:hi secure=true", readLine(ssl.getInputStream()));
	}

	@Test
	void stopTlsGoesOnInClearText() throws Exception {
		start();
		Socket raw = connect();
		SSLSocket ssl = startTls(raw);
		writeLine(ssl.getOutputStream(), "CCC");
		assertEquals("200 ok", readLine(ssl.getInputStream()));
		ssl.shutdownOutput();
		assertEquals(-1, ssl.getInputStream().read());
		assertEquals("clear after ccc", readLine(raw.getInputStream()));
		writeLine(raw.getOutputStream(), "hello");
		assertEquals("echo:hello secure=false", readLine(raw.getInputStream()));
	}
}
