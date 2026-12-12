/**
 * Copyright 2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */
package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

public class LoginBansTest {

	private final AtomicLong now = new AtomicLong(1_000_000);
	private final LoginBans bans = new LoginBans(now::get);

	private static InetAddress addr(String text) throws Exception {
		return InetAddress.getByName(text);
	}

	@Test
	public void banAfterTheLimitWithinTheWindow() throws Exception {
		InetAddress a = addr("192.0.2.1");
		assertFalse(bans.recordFailure(a, 3, 600_000, 900_000));
		assertFalse(bans.recordFailure(a, 3, 600_000, 900_000));
		assertEquals(0, bans.bannedFor(a));
		assertTrue(bans.recordFailure(a, 3, 600_000, 900_000));
		assertEquals(900_000, bans.bannedFor(a));
		now.addAndGet(899_000);
		assertEquals(1_000, bans.bannedFor(a));
		now.addAndGet(1_000);
		assertEquals(0, bans.bannedFor(a), "the ban ends");
	}

	@Test
	public void failuresOutsideTheWindowAreForgotten() throws Exception {
		InetAddress a = addr("192.0.2.2");
		bans.recordFailure(a, 3, 1_000, 5_000);
		bans.recordFailure(a, 3, 1_000, 5_000);
		now.addAndGet(1_001);
		assertFalse(bans.recordFailure(a, 3, 1_000, 5_000), "the first two are too old");
		assertEquals(0, bans.bannedFor(a));
	}

	@Test
	public void aGoodLoginStartsTheCountAgainButKeepsABan() throws Exception {
		InetAddress a = addr("192.0.2.3");
		bans.recordFailure(a, 3, 60_000, 5_000);
		bans.recordFailure(a, 3, 60_000, 5_000);
		bans.recordSuccess(a);
		assertFalse(bans.recordFailure(a, 3, 60_000, 5_000));
		assertFalse(bans.recordFailure(a, 3, 60_000, 5_000));
		assertTrue(bans.recordFailure(a, 3, 60_000, 5_000));
		bans.recordSuccess(a);
		assertTrue(bans.bannedFor(a) > 0, "a good login doesn't lift a ban");
	}

	@Test
	public void zeroTurnsItOffAndOtherAddressesAreNotAffected() throws Exception {
		InetAddress a = addr("192.0.2.4");
		for( int i = 0; i < 50; i++ ) {
			assertFalse(bans.recordFailure(a, 0, 60_000, 5_000));
		}
		assertEquals(0, bans.size());
		assertTrue(bans.recordFailure(a, 1, 60_000, 5_000));
		assertEquals(0, bans.bannedFor(addr("192.0.2.5")));
	}

	@Test
	public void anIpv6NetworkIsOneAddress() throws Exception {
		assertTrue(bans.recordFailure(addr("2001:db8:0:1::1"), 2, 60_000, 5_000) == false);
		assertTrue(bans.recordFailure(addr("2001:db8:0:1:aaaa::2"), 2, 60_000, 5_000));
		assertTrue(bans.bannedFor(addr("2001:db8:0:1::99")) > 0);
		assertEquals(0, bans.bannedFor(addr("2001:db8:0:2::1")));
	}

	@Test
	public void idleAddressesAreForgotten() throws Exception {
		bans.recordFailure(addr("192.0.2.6"), 5, 1_000, 5_000);
		assertEquals(1, bans.size());
		now.addAndGet(2_000);
		bans.recordFailure(addr("192.0.2.7"), 5, 1_000, 5_000);
		assertEquals(1, bans.size(), "the first address had nothing left to remember");
	}
}
