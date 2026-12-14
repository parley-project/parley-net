package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** The arithmetic of {@link InputThrottle}, with a clock the test gives: no connection, no waiting. */
public class InputThrottleTest {

	@Test
	public void aBurstOfLimitOverPenaltyPlusOneIsNotHeld() {
		InputThrottle t = new InputThrottle(2000, 10000);
		for (int i = 0; i < 6; i++) {
			assertEquals(0, t.admit(1000), "message "+i);
		}
		// the timer is now 13000, which is 12000 ahead: 2000 over the limit
		assertEquals(2000, t.admit(1000));
	}

	@Test
	public void afterTheBurstOneMessageForEachPenalty() {
		InputThrottle t = new InputThrottle(100, 300);
		long now = 5000;
		for (int i = 0; i < 4; i++) {
			assertEquals(0, t.admit(now));
		}
		// timer is 5400: 400 ahead, 100 over the limit
		assertEquals(100, t.admit(now));
		assertEquals(0, t.admit(now+100));
		assertEquals(100, t.admit(now+100));
		assertEquals(50, t.admit(now+150));
		assertEquals(0, t.admit(now+200));
	}

	@Test
	public void askingAndBeingToldToWaitChargesNothing() {
		InputThrottle t = new InputThrottle(100, 0);
		assertEquals(0, t.admit(0));
		assertEquals(100, t.admit(0));
		assertEquals(100, t.admit(0));
		assertEquals(60, t.admit(40));
		assertEquals(0, t.admit(100));
	}

	@Test
	public void aQuietClientStartsAgainWithTheWholeBurst() {
		InputThrottle t = new InputThrottle(100, 200);
		for (int i = 0; i < 3; i++) {
			assertEquals(0, t.admit(0));
		}
		assertEquals(100, t.admit(0));
		// a long quiet time: the timer fell behind and counts from now
		for (int i = 0; i < 3; i++) {
			assertEquals(0, t.admit(1_000_000), "message "+i);
		}
		assertEquals(100, t.admit(1_000_000));
	}

	@Test
	public void aLimitOfZeroAllowsOneMessageAtATime() {
		InputThrottle t = new InputThrottle(500, 0);
		assertEquals(0, t.admit(10));
		assertEquals(500, t.admit(10));
		assertEquals(0, t.admit(510));
	}

	@Test
	public void theValuesAreKept() {
		InputThrottle t = new InputThrottle(2000, 10000);
		assertEquals(2000, t.getPenalty());
		assertEquals(10000, t.getLimit());
	}

	@Test
	public void aValueOutOfRangeIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> new InputThrottle(0, 100));
		assertThrows(IllegalArgumentException.class, () -> new InputThrottle(-5, 100));
		assertThrows(IllegalArgumentException.class, () -> new InputThrottle(100, -1));
	}

	@Test
	public void threadsTogetherAreAdmittedNoMoreThanTheBurst() throws Exception {
		InputThrottle t = new InputThrottle(100, 400);
		AtomicInteger admitted = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			java.util.List<Future<?>> done = new java.util.ArrayList<>();
			for (int i = 0; i < 8; i++) {
				done.add(pool.submit(() -> {
					for (int j = 0; j < 50; j++) {
						if( t.admit(0) == 0 ) {
							admitted.incrementAndGet();
						}
					}
				}));
			}
			for (Future<?> f : done) {
				f.get(10, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
		}
		assertEquals(5, admitted.get(), "limit/penalty+1 at the same moment, however many threads ask");
	}
}
