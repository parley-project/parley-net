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
	private volatile String pendingGreeting;

	/** The session's state is kept by {@link SessionSupport}, which a processor that isn't a thread uses too. */
	private final SessionSupport state = new SessionSupport(new SessionSupport.Owner() {
		@Override
		public AbstractNetServer server() {
			return getServer();
		}

		@Override
		public boolean connectionSecure() {
			return isConnectionSecure();
		}

		@Override
		public InetAddress clientAddress() {
			Socket socket = socket();
			return socket == null ? null : socket.getInetAddress();
		}

		@Override
		public int localPort() {
			Socket socket = socket();
			return socket == null ? 0 : socket.getLocalPort();
		}

		@Override
		public void logInfo(String line) {
			AbstractProcessor.this.logInfo(line);
		}
	});

	public AbstractProcessor() {
	}

	@Override
	public final java.util.concurrent.locks.ReentrantLock getOutputLock() {
		return state.getOutputLock();
	}

	public BlockingServer getServer() {
		return server;
	}

	/** @return what this session knows about itself: its ID, close reason, requester and failed logins */
	@Override
	public final SessionState getSession() {
		return state.getSession();
	}

	/** Made on first use from the connection; says the connection is secure once TLS has started. */
	@Override
	public final Requester getRequester() {
		return state.getRequester();
	}

	private boolean isConnectionSecure() {
		IConnection con = getConnection();
		return con != null && con.isSecure();
	}

	private Socket socket() {
		IConnection con = getConnection();
		return con == null ? null : con.getSocket();
	}

	/** Doesn't make a requester just to say nobody is logged in. */
	@Override
	public final ParleyPrincipal getPrincipal() {
		return state.getPrincipal();
	}

	@Override
	public final AuthenticationResult authenticate(Credential credential) {
		return state.authenticate(credential);
	}

	@Override
	public final AuthenticationResult refuseLogin(String reason) {
		return state.refuseLogin(reason);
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
		state.setCloseReason(reason);
	}

	/**
	 * @return why the session is ending ({@link #setCloseReason(String)}), null when nothing has said
	 * @since 2.0.0
	 */
	public String getCloseReason() {
		return state.getCloseReason();
	}

	/**
	 * @return this connection's failed logins, or null when the server has no login limits
	 * (it isn't an {@link AbstractCoreServer})
	 */
	protected LoginFailures getLoginFailures() {
		return state.getLoginFailures();
	}

	/** @return true once this connection has had as many failed logins as the application allows */
	@Override
	public boolean isTooManyLoginFailures() {
		return state.isTooManyLoginFailures();
	}

	@Override
	public final void logout() {
		state.logout();
	}

	public void setServer(BlockingServer server) {
		setSecure(server.isSecure());
		this.server = server;
	}

	/** A new connection has a new requester, with nobody logged in. */
	public void setConnection(IConnection connection) {
		this.connection = connection;
		state.connectionChanged();
	}

	public IConnection getConnection() {
		return connection;
	}

	public Map<String, Object> getSessionValues() {
		return state.getSessionValues();
	}

	public void setSessionValues(Map<String, Object> sessionValues) {
		state.setSessionValues(sessionValues);
	}

	public void setSessionValue(String name, Object value) {
		state.setSessionValue(name, value);
	}

	public Object getSessionValue(String name) {
		return state.getSessionValue(name);
	}

	public Object removeSessionValue(String name) {
		return state.removeSessionValue(name);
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
