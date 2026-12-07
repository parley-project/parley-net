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

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;

/**
 * What a session of one client keeps: who is logged in, the session's values, why it closed, the
 * failed logins, and the lock its writes take. It is used by composition, so a processor that is
 * a thread ({@link AbstractProcessor}) and one that is not
 * ({@link us.bringardner.parley.net.AbstractSessionProcessor}) log in the same way.
 * <p>
 * It asks its owner, through {@link Owner}, for what it can't know: the server, the connection
 * and where to log.
 *
 * @since 2.0.0
 */
public final class SessionSupport {

	/** What a session's state needs to know from the processor that has it. */
	public interface Owner {
		/** @return the server, or null before it is set */
		AbstractNetServer server();

		/** @return true when the connection is in TLS now */
		boolean connectionSecure();

		/** @return the client's address, or null when the connection has none */
		InetAddress clientAddress();

		/** @return the local port the client connected to, or 0 */
		int localPort();

		/** Log a line for the session. */
		void logInfo(String line);
	}

	private final Owner owner;
	private Map<String, Object> sessionValues = new HashMap<String, Object>();
	private final SessionState session = new SessionState();
	private final ReentrantLock outputLock = new ReentrantLock();

	public SessionSupport(Owner owner) {
		this.owner = owner;
	}

	/** @return the lock every write to this session's client takes; one per session */
	public ReentrantLock getOutputLock() {
		return outputLock;
	}

	public SessionState getSession() {
		return session;
	}

	/** Made on first use; says the connection is secure once TLS has started. */
	public Requester getRequester() {
		return session.getRequester(owner.connectionSecure(), this::newRequester);
	}

	private Requester newRequester() {
		AbstractNetServer svr = owner.server();
		String serverName = svr == null || svr.getPropertyPrefix() == null ? "" : svr.getPropertyPrefix();
		return Requester.connected(owner.clientAddress(), owner.localPort(), owner.connectionSecure(),
				Requester.Transport.TCP, serverName);
	}

	/** Doesn't make a requester just to say nobody is logged in. */
	public ParleyPrincipal getPrincipal() {
		return session.getPrincipal();
	}

	public AuthenticationResult authenticate(Credential credential) {
		AbstractNetServer svr = owner.server();
		if (svr == null) {
			throw new IllegalStateException("No server: a session logs in through its server");
		}
		AuthenticationResult result = svr.authenticate(credential);
		if (result.getStatus() == AuthenticationResult.Status.AUTHENTICATED) {
			session.loggedIn(result, owner.connectionSecure(), this::newRequester);
		}
		owner.logInfo(SessionLog.login(credential, result));
		LoginFailures failures = getLoginFailures();
		if (failures != null && failures.record(result)) {
			// a refused login: wait before the protocol answers, to slow down password guessing
			waitMillis(failures.getDelayMillis());
		}
		return result;
	}

	public AuthenticationResult refuseLogin(String reason) {
		AuthenticationResult result = AuthenticationResult.refused(reason);
		owner.logInfo(SessionLog.loginRefused(reason));
		LoginFailures failures = getLoginFailures();
		if (failures != null && failures.record(result)) {
			// counted like a wrong password, and answered as late
			waitMillis(failures.getDelayMillis());
		}
		return result;
	}

	/** The first reason given is kept: what happens while a session closes is a consequence of it. */
	public void setCloseReason(String reason) {
		session.setCloseReason(reason);
	}

	public String getCloseReason() {
		return session.getCloseReason();
	}

	/** @return this connection's failed logins, or null when the server has no login limits */
	public LoginFailures getLoginFailures() {
		return session.getLoginFailures(owner.server());
	}

	/** @return true once this connection has had as many failed logins as the application allows */
	public boolean isTooManyLoginFailures() {
		LoginFailures failures = getLoginFailures();
		return failures != null && failures.isTooMany();
	}

	public void logout() {
		session.loggedOut();
	}

	/** A new connection has a new requester, with nobody logged in. */
	public void connectionChanged() {
		session.reset();
	}

	public Map<String, Object> getSessionValues() {
		return sessionValues;
	}

	public void setSessionValues(Map<String, Object> sessionValues) {
		this.sessionValues = sessionValues;
	}

	public void setSessionValue(String name, Object value) {
		sessionValues.put(name, value);
	}

	public Object getSessionValue(String name) {
		return sessionValues.get(name);
	}

	public Object removeSessionValue(String name) {
		return sessionValues.remove(name);
	}

	private static void waitMillis(int millis) {
		if (millis <= 0) {
			return;
		}
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
