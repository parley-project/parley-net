package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * How a person ends the manager from its console: the words that do it, and that a console with nothing to read leaves
 * the process alone
 */
class ServerManagerConsoleTest {

	@Test
	void stopQuitAndExitEndItInAnyCaseAndNothingElseDoes() {
		for (String w : new String[] { "stop", "STOP", "  quit ", "Exit" }) {
			assertTrue(ServerManagerMain.isStopWord(w), w);
		}
		for (String w : new String[] { "", "stopping", "restart", "s", null }) {
			assertFalse(ServerManagerMain.isStopWord(w), String.valueOf(w));
		}
	}

	@Test
	void typingStopEndsItOnceAndAnythingBeforeItIsIgnored() throws Exception {
		CountDownLatch ended = new CountDownLatch(1);
		AtomicInteger times = new AtomicInteger();
		byte[] typed = "hello\n\nstop\nstop\n".getBytes(StandardCharsets.UTF_8);
		Thread t = ServerManagerMain.watchConsole(new ByteArrayInputStream(typed), () -> {
			times.incrementAndGet();
			ended.countDown();
		});
		assertTrue(ended.await(10, TimeUnit.SECONDS));
		t.join(10000);
		assertFalse(t.isAlive(), "it stops watching once it has ended the process");
		assertEquals(1, times.get());
	}

	@Test
	void aConsoleWithNothingToReadLeavesTheProcessAlone() throws Exception {
		AtomicInteger times = new AtomicInteger();
		// a service: its input is closed at once
		Thread t = ServerManagerMain.watchConsole(new ByteArrayInputStream(new byte[0]), times::incrementAndGet);
		t.join(10000);
		assertFalse(t.isAlive());
		assertEquals(0, times.get());
	}

	@Test
	void aConsoleThatIsClosedAfterOtherWordsLeavesItAloneToo() throws Exception {
		AtomicInteger times = new AtomicInteger();
		try (PipedOutputStream out = new PipedOutputStream(); PipedInputStream in = new PipedInputStream(out)) {
			Thread t = ServerManagerMain.watchConsole(in, times::incrementAndGet);
			out.write("status\n".getBytes(StandardCharsets.UTF_8));
			out.flush();
			out.close();
			t.join(10000);
			assertFalse(t.isAlive());
		}
		assertEquals(0, times.get());
	}
}
