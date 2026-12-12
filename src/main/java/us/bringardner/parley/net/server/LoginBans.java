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
 */
package us.bringardner.parley.net.server;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Remembers the failed logins of a server's clients across their connections, and bans an address
 * that has too many of them.
 * <p>
 * {@link LoginFailures} counts one connection's failed logins and forgets them when it ends, so a
 * client that connects again starts at zero. This class counts per client address instead: when an
 * address has had {@code failures} refused logins within {@code window}, it is banned for
 * {@code banTime}, and the server refuses its new connections ({@link #bannedFor}). A good login
 * from an address starts its count again, but doesn't lift a ban.
 * <p>
 * An IPv6 address is counted as its /64, since a client of that network has the whole /64 to take
 * addresses from. The counts are this server's own, in memory: a restart forgets them, and servers
 * that share users each keep theirs. An address with nothing left to remember costs nothing, and
 * at most {@value #MAX_ADDRESSES} addresses are kept.
 *
 * @since 2.0.1
 */
public final class LoginBans {

	/** The most addresses remembered at once, so a flood of addresses can't use up the server's memory */
	public static final int MAX_ADDRESSES = 100_000;

	private static final class Entry {
		/** The times of the failed logins that are inside the window (guarded by the entry) */
		private final ArrayDeque<Long> failures = new ArrayDeque<>();
		private long bannedUntil;
	}

	private final Map<String, Entry> entries = new ConcurrentHashMap<>();
	private final LongSupplier clock;
	private long lastSweep;

	public LoginBans() {
		this(System::currentTimeMillis);
	}

	/** @param clock the time in milliseconds, for tests */
	public LoginBans(LongSupplier clock) {
		this.clock = clock;
		this.lastSweep = clock.getAsLong();
	}

	/**
	 * A login from the address was refused.
	 *
	 * @param failures the failed logins in the window that ban the address; 0 or less: never ban
	 * @param window how long a failed login is counted, in milliseconds
	 * @param banTime how long the ban lasts, in milliseconds
	 * @return true when this failure banned the address
	 */
	public boolean recordFailure(InetAddress client, int failures, long window, long banTime) {
		if( client == null || failures <= 0 || window <= 0 || banTime <= 0 ) {
			return false;
		}
		long now = clock.getAsLong();
		sweep(now, window);
		String key = key(client);
		Entry e = entries.get(key);
		if( e == null ) {
			if( entries.size() >= MAX_ADDRESSES ) {
				// full: a new address is not remembered (an address that is already is)
				return false;
			}
			e = entries.computeIfAbsent(key, k -> new Entry());
		}
		synchronized (e) {
			if( e.bannedUntil > now ) {
				// already banned: its failures on a connection that was open don't extend the ban
				return false;
			}
			while( !e.failures.isEmpty() && e.failures.peekFirst() <= now - window ) {
				e.failures.removeFirst();
			}
			e.failures.addLast(now);
			if( e.failures.size() >= failures ) {
				e.failures.clear();
				e.bannedUntil = now + banTime;
				return true;
			}
			return false;
		}
	}

	/** A login from the address was good: its failures are forgotten (a ban stays until it ends). */
	public void recordSuccess(InetAddress client) {
		if( client == null ) {
			return;
		}
		Entry e = entries.get(key(client));
		if( e != null ) {
			synchronized (e) {
				e.failures.clear();
			}
		}
	}

	/** @return how many milliseconds the address stays banned, 0 when it is not banned */
	public long bannedFor(InetAddress client) {
		if( client == null ) {
			return 0;
		}
		Entry e = entries.get(key(client));
		if( e == null ) {
			return 0;
		}
		long now = clock.getAsLong();
		synchronized (e) {
			return Math.max(0, e.bannedUntil - now);
		}
	}

	/** @return the addresses remembered now */
	public int size() {
		return entries.size();
	}

	/** Forget everything, bans too. */
	public void clear() {
		entries.clear();
	}

	/** The key an address is counted under: the address, or the /64 of an IPv6 address. */
	static String key(InetAddress client) {
		byte[] b = client.getAddress();
		if( client instanceof Inet6Address && b.length == 16 ) {
			StringBuilder sb = new StringBuilder("v6:");
			for( int i = 0; i < 8; i++ ) {
				sb.append(String.format("%02x", b[i] & 0xff));
			}
			return sb.toString();
		}
		return client.getHostAddress();
	}

	/** Forget the addresses with nothing to remember, once in a window. */
	private synchronized void sweep(long now, long window) {
		if( now - lastSweep < window && entries.size() < MAX_ADDRESSES ) {
			return;
		}
		lastSweep = now;
		entries.entrySet().removeIf(en -> {
			Entry e = en.getValue();
			synchronized (e) {
				while( !e.failures.isEmpty() && e.failures.peekFirst() <= now - window ) {
					e.failures.removeFirst();
				}
				return e.failures.isEmpty() && e.bannedUntil <= now;
			}
		});
	}
}
