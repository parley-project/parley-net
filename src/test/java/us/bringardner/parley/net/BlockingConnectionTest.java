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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** BlockingConnection gives the shared contract over a socket. */
class BlockingConnectionTest {

	private ScheduledExecutorService scheduler;
	private ServerSocket listener;
	private Socket peer;
	private BlockingConnection connection;
	private final AtomicInteger deadlines = new AtomicInteger();
	private CountDownLatch deadlineFired = new CountDownLatch(1);

	@BeforeEach
	void setUp() throws IOException {
		scheduler = Executors.newSingleThreadScheduledExecutor();
		listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		peer = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
		Socket accepted = listener.accept();
		connection = new BlockingConnection(new SocketConnection(accepted, true), scheduler::schedule, () -> {
			deadlines.incrementAndGet();
			deadlineFired.countDown();
		});
	}

	@AfterEach
	void tearDown() throws IOException {
		connection.close();
		peer.close();
		listener.close();
		scheduler.shutdownNow();
	}

	@Test
	void whatIsWrittenArrivesAndWhatIsSentCanBeRead() throws IOException {
		connection.writeLine("hello");
		byte[] got = peer.getInputStream().readNBytes(7);
		assertEquals("hello\r\n", new String(got, StandardCharsets.UTF_8));

		peer.getOutputStream().write("abc".getBytes(StandardCharsets.UTF_8));
		peer.getOutputStream().flush();
		InputStream in = connection.getInputStream();
		assertTrue(in.markSupported());
		assertEquals("abc", new String(in.readNBytes(3), StandardCharsets.UTF_8));
	}

	@Test
	void closeAfterFlushSendsWhatWasWrittenThenCloses() throws IOException {
		connection.getOutputStream().write("bye".getBytes(StandardCharsets.UTF_8));
		connection.closeAfterFlush();
		assertEquals("bye", new String(peer.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
		assertFalse(connection.isOpen());
	}

	@Test
	void theDeadlinePassesOnce() throws Exception {
		connection.setDeadline(50);
		assertTrue(connection.getDeadline() > 0);
		assertTrue(deadlineFired.await(5, TimeUnit.SECONDS));
		Thread.sleep(100);
		assertEquals(1, deadlines.get());
	}

	@Test
	void aClearedDeadlineDoesNotPass() throws Exception {
		connection.setDeadline(100);
		connection.clearDeadline();
		assertEquals(0, connection.getDeadline());
		assertFalse(deadlineFired.await(400, TimeUnit.MILLISECONDS));
		assertEquals(0, deadlines.get());
	}

	@Test
	void aNewDeadlineReplacesTheOldOne() throws Exception {
		connection.setDeadline(100);
		connection.setDeadline(60_000);
		assertFalse(deadlineFired.await(400, TimeUnit.MILLISECONDS));
		connection.clearDeadline();
	}

	@Test
	void attributes() {
		connection.setAttribute("k", "v");
		assertEquals("v", connection.getAttribute("k"));
		assertEquals("v", connection.removeAttribute("k"));
		assertNull(connection.getAttribute("k"));
	}

	@Test
	void addressesAndState() {
		assertTrue(connection.isOpen());
		assertFalse(connection.isSecure());
		assertNull(connection.getSslSession());
		assertEquals(peer.getLocalSocketAddress(), connection.getRemoteAddress());
	}
}
