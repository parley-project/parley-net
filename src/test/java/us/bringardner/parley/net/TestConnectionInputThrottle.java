package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link IConnection#setInputThrottle} on a blocking connection: readLine waits until the throttle lets the line through. */
public class TestConnectionInputThrottle {

	private ServerSocket listener;
	private Connection server;
	private Connection client;

	@BeforeEach
	public void connect() throws Exception {
		listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		CompletableFuture<Connection> accepted = CompletableFuture.supplyAsync(() -> {
			try {
				Socket s = listener.accept();
				s.setSoTimeout(5000);
				return new Connection(s, true);
			} catch (IOException e) {
				throw new IllegalStateException(e);
			}
		});
		Socket clientSocket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
		clientSocket.setSoTimeout(5000);
		client = new Connection(clientSocket, true);
		server = accepted.get();
	}

	@AfterEach
	public void close() throws IOException {
		if( client != null ) {
			client.close();
		}
		if( server != null ) {
			server.close();
		}
		listener.close();
	}

	private void sendLines(int count) throws IOException {
		for (int i = 0; i < count; i++) {
			client.writeLine("line "+i);
		}
	}

	@Test
	public void aBurstGoesThroughThenOneLineForEachPenalty() throws Exception {
		server.setInputThrottle(100, 200);
		assertEquals(100, server.getInputPenalty());
		assertEquals(200, server.getInputLimit());
		sendLines(10);
		long start = System.currentTimeMillis();
		for (int i = 0; i < 10; i++) {
			assertEquals("line "+i, server.readLine());
			if( i == 2 ) {
				assertTrue(System.currentTimeMillis()-start < 250, "three lines are the burst");
			}
		}
		long took = System.currentTimeMillis()-start;
		assertTrue(took >= 600 && took < 3000, "the other seven come one for each penalty: "+took);
	}

	@Test
	public void withNoThrottleNothingWaits() throws Exception {
		assertEquals(0, server.getInputPenalty());
		sendLines(100);
		long start = System.currentTimeMillis();
		for (int i = 0; i < 100; i++) {
			assertEquals("line "+i, server.readLine());
		}
		assertTrue(System.currentTimeMillis()-start < 2000);
	}

	@Test
	public void turningItOffEndsTheWait() throws Exception {
		server.setInputThrottle(5000, 0);
		sendLines(3);
		assertEquals("line 0", server.readLine());
		AtomicReference<String> second = new AtomicReference<String>();
		Thread reader = new Thread(() -> {
			try {
				second.set(server.readLine());
			} catch (IOException e) {
				second.set("failed "+e);
			}
		}, "throttle-reader");
		reader.start();
		Thread.sleep(200);
		assertNull(second.get(), "the line waits for the penalty");
		server.setInputThrottle(0, 0);
		reader.join(2000);
		assertEquals("line 1", second.get());
		assertEquals("line 2", server.readLine());
	}

	@Test
	public void aThreadInterruptedWhileALineWaitsGetsAnInterruptedIOException() throws Exception {
		server.setInputThrottle(5000, 0);
		sendLines(2);
		assertEquals("line 0", server.readLine());
		AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		AtomicReference<Boolean> interrupted = new AtomicReference<Boolean>();
		Thread reader = new Thread(() -> {
			try {
				server.readLine();
			} catch (IOException e) {
				failure.set(e);
				interrupted.set(Thread.currentThread().isInterrupted());
			}
		}, "throttle-reader");
		reader.start();
		Thread.sleep(200);
		reader.interrupt();
		reader.join(2000);
		assertTrue(failure.get() instanceof InterruptedIOException, String.valueOf(failure.get()));
		assertEquals(Boolean.TRUE, interrupted.get(), "the interrupt is not lost");
	}

	@Test
	public void theEndOfTheStreamIsNotHeld() throws Exception {
		server.setInputThrottle(5000, 0);
		client.close();
		long start = System.currentTimeMillis();
		assertNull(server.readLine());
		assertTrue(System.currentTimeMillis()-start < 2000);
	}

	@Test
	public void aNegativeLimitIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> server.setInputThrottle(100, -1));
		server.setInputThrottle(0, -1);
		assertEquals(0, server.getInputPenalty());
	}
}
