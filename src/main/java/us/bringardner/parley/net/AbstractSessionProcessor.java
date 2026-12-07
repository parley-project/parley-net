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
package us.bringardner.parley.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.net.server.AbstractNetServer;
import us.bringardner.parley.net.server.CloseReason;
import us.bringardner.parley.net.server.SessionLog;
import us.bringardner.parley.net.server.SessionState;
import us.bringardner.parley.net.server.SessionSupport;

/**
 * The state of a session for a {@link Processor}: who is logged in, the session's values, why it
 * closed and the output lock. It is what {@link us.bringardner.parley.net.server.AbstractProcessor}
 * is for an {@link IProcessor}, without the thread, and it logs in the same way because it uses the
 * same {@link SessionSupport}.
 *
 * @since 2.0.0
 */
public abstract class AbstractSessionProcessor extends BaseObject implements Processor {

	private AbstractNetServer server;
	private Connection connection;

	private final SessionSupport state = new SessionSupport(new SessionSupport.Owner() {
		@Override
		public AbstractNetServer server() {
			return server;
		}

		@Override
		public boolean connectionSecure() {
			Connection con = connection;
			return con != null && con.isSecure();
		}

		@Override
		public InetAddress clientAddress() {
			Connection con = connection;
			SocketAddress a = con == null ? null : con.getRemoteAddress();
			return a instanceof InetSocketAddress ? ((InetSocketAddress) a).getAddress() : null;
		}

		@Override
		public int localPort() {
			Connection con = connection;
			SocketAddress a = con == null ? null : con.getLocalAddress();
			return a instanceof InetSocketAddress ? ((InetSocketAddress) a).getPort() : 0;
		}

		@Override
		public void logInfo(String line) {
			AbstractSessionProcessor.this.logInfo(line);
		}
	});

	@Override
	public void setServer(AbstractNetServer server) {
		this.server = server;
	}

	/**
	 * The connection was idle too long: say goodbye in the protocol's own way
	 * ({@link #replyClosing}) and close, as the server does for a processor that is a thread.
	 */
	@Override
	public void onIdle(Connection connection) throws Exception {
		getSession().setCloseReason(SessionLog.REASON_IDLE);
		try {
			replyClosing(CloseReason.IDLE);
		} finally {
			connection.close();
		}
	}

	@Override
	public AbstractNetServer getServer() {
		return server;
	}

	/** A new connection has a new requester, with nobody logged in. */
	@Override
	public void setConnection(Connection connection) {
		this.connection = connection;
		state.connectionChanged();
	}

	@Override
	public Connection getConnection() {
		return connection;
	}

	@Override
	public final SessionState getSession() {
		return state.getSession();
	}

	@Override
	public final Requester getRequester() {
		return state.getRequester();
	}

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

	@Override
	public boolean isTooManyLoginFailures() {
		return state.isTooManyLoginFailures();
	}

	@Override
	public final void logout() {
		state.logout();
	}

	/** The first reason given is kept; see {@link SessionState#setCloseReason}. */
	public void setCloseReason(String reason) {
		state.setCloseReason(reason);
	}

	public String getCloseReason() {
		return state.getCloseReason();
	}

	@Override
	public final ReentrantLock getOutputLock() {
		return state.getOutputLock();
	}

	@Override
	public Map<String, Object> getSessionValues() {
		return state.getSessionValues();
	}

	@Override
	public void setSessionValue(String name, Object value) {
		state.setSessionValue(name, value);
	}

	@Override
	public Object getSessionValue(String name) {
		return state.getSessionValue(name);
	}

	@Override
	public Object removeSessionValue(String name) {
		return state.removeSessionValue(name);
	}

	@Override
	public void setServerRuntimeValue(String name, Object value) {
		server.setRuntimeValue(name, value);
	}

	@Override
	public Object getServerRuntimeValue(String name) {
		return server.getRuntimeValue(name);
	}

	@Override
	public Object removeServerRuntimeValue(String name) {
		return server.removeRuntimeValue(name);
	}

	@Override
	public Map<String, Object> getServerRuntimeValues() {
		return server.getRuntimeValues();
	}
}
