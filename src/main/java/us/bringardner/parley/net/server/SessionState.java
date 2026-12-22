/*
 * Copyright 2021 Tony Bringardner
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package us.bringardner.parley.net.server;

import java.util.function.Supplier;

import us.bringardner.parley.core.util.AbstractCoreServer;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;

/**
 * What a server session knows about itself, the same for a blocking session
 * ({@link AbstractProcessor}) and a non-blocking one ({@code NioConnection}): its ID, when it began,
 * why it ended, who is asking and who is logged in, how many logins failed, and whether its login
 * time limit was waived.
 * <p>
 * The session owns one and hands out what it holds; the session itself knows how to make a
 * {@link Requester} (from its socket or channel) and how to wait after a refused login, which
 * differ between the two.
 * @since 2.0.0
 */
public final class SessionState {

	private volatile String id;
	private final long started = System.currentTimeMillis();
	/** Why the session is ending, see {@link #setCloseReason(String)} */
	private volatile String closeReason;
	/** Who is asking; made on first use, guarded by lock */
	private Requester requester;
	/** This connection's failed logins; made on first use, guarded by lock */
	private LoginFailures loginFailures;
	/** Set by {@link #waiveLoginTimeLimit()} */
	private volatile boolean loginTimeLimitWaived;
	private final Object lock = new Object();

	public SessionState() {
	}

	/** @param id the session's ID ({@link SessionLog#nextId(String)}), see {@link #setId(String)} */
	public SessionState(String id) {
		this.id = id;
	}

	/**
	 * @return the ID in front of the session's log lines ({@code Pop3Server-4127}), null until the
	 *         session begins
	 */
	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	/** @return when the session began (ms since the epoch) */
	public long getStarted() {
		return started;
	}

	/**
	 * Says why the session is ending, for its "Disconnected" line. The first reason given is kept:
	 * what happens while a session closes is a consequence of it.
	 *
	 * @param reason a few words ({@link SessionLog}'s REASON_ constants), null is ignored
	 */
	public void setCloseReason(String reason) {
		if( reason != null && closeReason == null ) {
			synchronized (lock) {
				if( closeReason == null ) {
					closeReason = reason;
				}
			}
		}
	}

	/** @return why the session is ending, null when nothing has said */
	public String getCloseReason() {
		return closeReason;
	}

	/**
	 * Who is asking. Made on first use with {@code maker}; says the connection is secure once TLS has started.
	 *
	 * @param secure whether the connection is secure now
	 * @param maker makes the first requester, from the connection's addresses
	 */
	public Requester getRequester(boolean secure, Supplier<Requester> maker) {
		synchronized (lock) {
			if( requester == null ) {
				requester = maker.get();
			} else if( requester.isSecure() != secure ) {
				requester = requester.withSecure(secure);
			}
			return requester;
		}
	}

	/** Doesn't make a requester just to say nobody is logged in. */
	public ParleyPrincipal getPrincipal() {
		synchronized (lock) {
			return requester == null ? null : requester.getPrincipal();
		}
	}

	/**
	 * Somebody logged in.
	 * @param result the {@link AuthenticationResult.Status#AUTHENTICATED} answer
	 * @param secure and maker as for {@link #getRequester(boolean, Supplier)}
	 */
	public void loggedIn(AuthenticationResult result, boolean secure, Supplier<Requester> maker) {
		synchronized (lock) {
			requester = getRequester(secure, maker).loggedIn(result);
		}
	}

	public void loggedOut() {
		synchronized (lock) {
			if( requester != null ) {
				requester = requester.loggedOut();
			}
		}
	}

	/**
	 * @param server where the limits come from
	 * @return this connection's failed logins, or null when the server has no login limits
	 *         (it isn't an {@link AbstractCoreServer})
	 */
	public LoginFailures getLoginFailures(Object server) {
		synchronized (lock) {
			if( loginFailures == null && server instanceof AbstractCoreServer ) {
				loginFailures = new LoginFailures((AbstractCoreServer) server);
			}
			return loginFailures;
		}
	}

	/** @return true once this connection has had as many failed logins as the application allows */
	public boolean isTooManyLoginFailures(Object server) {
		LoginFailures failures = getLoginFailures(server);
		return failures != null && failures.isTooMany();
	}

	/**
	 * This session is no longer closed for not having logged in within the server's login time limit
	 * ({@link ServerLimits#getLoginTimeLimit()}). A protocol calls it when the session shows it needs no
	 * login (the first mail from another server, for one). The server looks when the limit runs out, so
	 * it does no harm to call it where there is no limit, or more than once. Other sessions, and the idle
	 * time limit, are not affected.
	 *
	 * @since 2.0.1
	 */
	public void waiveLoginTimeLimit() {
		loginTimeLimitWaived = true;
	}

	/** @return true once {@link #waiveLoginTimeLimit()} has been called */
	public boolean isLoginTimeLimitWaived() {
		return loginTimeLimitWaived;
	}

	/** A new connection has a new requester, with nobody logged in, no failed logins and its login time limit. */
	public void reset() {
		synchronized (lock) {
			requester = null;
			loginFailures = null;
			loginTimeLimitWaived = false;
		}
	}
}
