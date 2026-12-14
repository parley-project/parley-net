/**
 * <PRE>
 * 
 * Copyright 1998-2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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

/**
 * Slows a client that sends messages faster than a protocol allows, without losing one: the messages
 * wait, they are not dropped, and the connection is not closed. It is the rule of RFC 2812 section 5.8 (IRC), kept
 * here so that any protocol, on a non-blocking or a blocking connection, can use it.
 * <p>
 * Each connection has a timer. Handling a message moves the timer on by the <em>penalty</em> (counted from now when the timer
 * has fallen behind). While the timer is more than the <em>limit</em> ahead of now, the next message has to wait until it is
 * not. So a client can send {@code limit/penalty} messages at once (a burst), and after that one message for each penalty.
 * <p>
 * It counts messages (a frame, or a line), not bytes. This class only does the arithmetic; the connection does the waiting,
 * because a thread-per-connection session can sleep and a non-blocking one can't (as {@link LoginFailures} does for logins).
 * Use {@code setInputThrottle} on a connection rather than this class directly.
 * <p>
 * One instance per connection. Safe for any number of threads.
 *
 * @since 2.0.0
 */
public class InputThrottle {

	private final long penalty;
	private final long limit;
	private long timer;

	/**
	 * @param penaltyMillis how far each message moves the timer on; more than 0
	 * @param limitMillis how far ahead of now the timer may run before messages wait; 0 or more (0 allows one message at a time)
	 * @throws IllegalArgumentException if a value is out of range
	 */
	public InputThrottle(long penaltyMillis, long limitMillis) {
		if( penaltyMillis <= 0 ) {
			throw new IllegalArgumentException("The penalty must be more than 0: "+penaltyMillis);
		}
		if( limitMillis < 0 ) {
			throw new IllegalArgumentException("The limit can't be negative: "+limitMillis);
		}
		this.penalty = penaltyMillis;
		this.limit = limitMillis;
	}

	/** @return how far each message moves the timer on, in milliseconds */
	public long getPenalty() {
		return penalty;
	}

	/** @return how far ahead of now the timer may run, in milliseconds */
	public long getLimit() {
		return limit;
	}

	/**
	 * A message is here: may it be handled now?
	 *
	 * @param nowMillis the time, in milliseconds (the same clock on every call)
	 * @return 0 when it may be handled, and the penalty is charged; otherwise how many milliseconds to wait before asking
	 *         again, and nothing is charged
	 */
	public synchronized long admit(long nowMillis) {
		if( timer < nowMillis ) {
			timer = nowMillis;
		}
		long ahead = timer-nowMillis;
		if( ahead > limit ) {
			return ahead-limit;
		}
		timer += penalty;
		return 0;
	}
}
