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

import java.net.InetAddress;
import java.net.Socket;
import java.util.HashMap;
import java.util.Map;

import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.core.util.AbstractCoreServer;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.net.IConnection;
import us.bringardner.parley.net.IProcessor;


public abstract class AbstractProcessor extends BaseThread implements IProcessor {

	private IConnection connection;
	private BlockingServer server;
	private Map<String, Object> sessionValues = new HashMap<String, Object>();
	private final SessionState session = new SessionState();
	private volatile String pendingGreeting;
	
	public AbstractProcessor() {
	}

	/** The session's output lock ({@link #getOutputLock()}) */
	private final java.util.concurrent.locks.ReentrantLock outputLock = new java.util.concurrent.locks.ReentrantLock();

	@Override
	public final java.util.concurrent.locks.ReentrantLock getOutputLock() {
		return outputLock;
	}

	
	public BlockingServer getServer() {
		return server;
	}

	
	
	/** @return what this session knows about itself: its ID, close reason, requester and failed logins */
	@Override
	public final SessionState getSession() {
		return session;
	}

	/** Made on first use from the connection; says the connection is secure once TLS has started. */
	@Override
	public final Requester getRequester() {
		return session.getRequester(isConnectionSecure(), this::newRequester);
	}

	private boolean isConnectionSecure() {
		IConnection con = getConnection();
		return con != null && con.isSecure();
	}

	private Requester newRequester() {
		IConnection con = getConnection();
		Socket socket = con == null ? null : con.getSocket();
		InetAddress client = socket == null ? null : socket.getInetAddress();
		int localPort = socket == null ? 0 : socket.getLocalPort();
		BlockingServer svr = getServer();
		String serverName = svr == null || svr.getPropertyPrefix() == null ? "" : svr.getPropertyPrefix();
		return Requester.connected(client, localPort, isConnectionSecure(), Requester.Transport.TCP, serverName);
	}

	/** Doesn't make a requester just to say nobody is logged in. */
	@Override
	public final ParleyPrincipal getPrincipal() {
		return session.getPrincipal();
	}

	@Override
	public final AuthenticationResult authenticate(Credential credential) {
		BlockingServer svr = getServer();
		if( svr == null ) {
			throw new IllegalStateException("No server: a session logs in through its server");
		}
		AuthenticationResult result = svr.authenticate(credential);
		if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED ) {
			session.loggedIn(result, isConnectionSecure(), this::newRequester);
		}
		logInfo(SessionLog.login(credential, result));
		svr.recordLogin(getRequester().getClientAddress(), result);
		LoginFailures failures = getLoginFailures();
		if( failures != null && failures.record(result) ) {
			// a refused login: wait before the protocol answers, to slow down password guessing
			waitMillis(failures.getDelayMillis());
		}
		return result;
	}

	@Override
	public final AuthenticationResult refuseLogin(String reason) {
		AuthenticationResult result = AuthenticationResult.refused(reason);
		logInfo(SessionLog.loginRefused(reason));
		BlockingServer svr = getServer();
		if( svr != null ) {
			svr.recordLogin(getRequester().getClientAddress(), result);
		}
		LoginFailures failures = getLoginFailures();
		if( failures != null && failures.record(result) ) {
			// counted like a wrong password, and answered as late
			waitMillis(failures.getDelayMillis());
		}
		return result;
	}

	/**
	 * Says why the session is ending, for the server's "Disconnected" line. The first reason given
	 * is kept: what happens while a session closes is a consequence of it. A protocol's QUIT
	 * command calls this with {@link SessionLog#REASON_CLIENT_QUIT}.
	 *
	 * @param reason a few words ({@link SessionLog}'s REASON_ constants), null is ignored
	 * @since 2.0.0
	 */
	public void setCloseReason(String reason) {
		session.setCloseReason(reason);
	}

	/**
	 * @return why the session is ending ({@link #setCloseReason(String)}), null when nothing has said
	 * @since 2.0.0
	 */
	public String getCloseReason() {
		return session.getCloseReason();
	}

	/**
	 * @return this connection's failed logins, or null when the server has no login limits
	 * (it isn't an {@link AbstractCoreServer})
	 */
	protected LoginFailures getLoginFailures() {
		return session.getLoginFailures(getServer());
	}

	/** @return true once this connection has had as many failed logins as the application allows */
	@Override
	public boolean isTooManyLoginFailures() {
		LoginFailures failures = getLoginFailures();
		return failures != null && failures.isTooMany();
	}

	private static void waitMillis(int millis) {
		if( millis <= 0 ) {
			return;
		}
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public final void logout() {
		session.loggedOut();
	}

	public void setServer(BlockingServer server) {
		setSecure(server.isSecure());
		this.server = server;
	}

	/** A new connection has a new requester, with nobody logged in. */
	public void setConnection(IConnection connection) {
		this.connection = connection;
		session.reset();
	}

	public IConnection getConnection() {
		return connection;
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
		Object ret = sessionValues.get(name);
		
		return ret;
	}
	
	public Object removeSessionValue(String name) {
		return sessionValues.remove(name);
	}
	

	public void setServerRuntimeValue(String name, Object value) {
		getServer().setRuntimeValue(name, value);
	}
	
	public Object getServerRuntimeValue(String name) {
		return getServer().getRuntimeValue(name);
	}

	public Object removeServerRuntimeValue(String name) {
		return getServer().removeRuntimeValue(name);
	}
	
	public Map<String, Object> getServerRuntimeValues() {
		return getServer().getRuntimeValues();
	}
	
	/**
	 * Set by the server so the greeting is written from this processor's thread
	 * rather than the server's accept thread. 
	 */
	public void setPendingGreeting(String greeting) {
		this.pendingGreeting = greeting;
	}

	/**
	 * @return the greeting the server asked this processor to send (once), or null.
	 */
	protected String takePendingGreeting() {
		String ret = pendingGreeting;
		pendingGreeting = null;
		return ret;
	}

	public String getThreadName() {
		return getName();
	}

}
