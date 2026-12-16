package us.bringardner.parley.net.server;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import us.bringardner.parley.core.LogContext;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;

/**
 * The server's side of one connection of a {@link ParleyServer}, written once for every protocol and for both
 * ways of reading a connection (events or streams): the session's ID, who is asking, who is logged in, the
 * failed logins and why the connection closed. It is a {@link LoginSession}, so what a protocol does to log
 * in is the same as it is on the other servers.
 */
public class ParleySession implements LoginSession {

	private final ParleyServer server;
	private final HubConnection connection;
	private final SessionState state;
	private final InetAddress client;
	private final int clientPort;
	private final long connectTime = System.currentTimeMillis();

	// the time the login limit ends, 0 = no limit (or it ended with a login)
	private volatile long loginDeadline;

	ParleySession(ParleyServer server, HubConnection connection, String id, InetAddress client, int clientPort) {
		this.server = server;
		this.connection = connection;
		this.state = new SessionState(id);
		this.client = client;
		this.clientPort = clientPort;
	}

	/** @return the ID in front of this session's log lines */
	public String getId() {
		return state.getId();
	}

	public HubConnection getConnection() {
		return connection;
	}

	/** @return when the connection was accepted, in milliseconds since 1970 */
	public long getConnectTime() {
		return connectTime;
	}

	/** @return the client's address, null if it has none */
	public InetAddress getClientAddress() {
		return client;
	}

	public InetSocketAddress getRemoteAddress() {
		return client == null ? null : new InetSocketAddress(client, clientPort);
	}

	/**
	 * Say why the connection is closing, for the line the server logs when it has closed. The first reason said stays.
	 * @param reason one of the {@link SessionLog} reasons or the words of the protocol
	 */
	public void setCloseReason(String reason) {
		state.setCloseReason(reason);
	}

	public String getCloseReason() {
		return state.getCloseReason();
	}

	@Override
	public ParleyServer getServer() {
		return server;
	}

	@Override
	public Requester getRequester() {
		return state.getRequester(connection.isSecure(), this::newRequester);
	}

	private Requester newRequester() {
		String serverName = server.getPropertyPrefix() == null ? "" : server.getPropertyPrefix();
		return Requester.connected(client, connection.getLocalPort(), connection.isSecure(), Requester.Transport.TCP, serverName);
	}

	@Override
	public ParleyPrincipal getPrincipal() {
		return state.getPrincipal();
	}

	@Override
	public AuthenticationResult authenticate(Credential credential) {
		AuthenticationResult result = server.authenticate(credential);
		if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED ) {
			state.loggedIn(result, connection.isSecure(), this::newRequester);
			endLoginLimit();
		}
		server.logInfo(SessionLog.login(credential, result));
		server.recordLogin(client, result);
		if( state.getLoginFailures(server).record(result) ) {
			afterFailedLogin();
		}
		return result;
	}

	@Override
	public AuthenticationResult refuseLogin(String reason) {
		AuthenticationResult result = AuthenticationResult.refused(reason);
		server.logInfo(SessionLog.loginRefused(reason));
		server.recordLogin(client, result);
		if( state.getLoginFailures(server).record(result) ) {
			afterFailedLogin();
		}
		return result;
	}

	@Override
	public boolean isTooManyLoginFailures() {
		return state.isTooManyLoginFailures(server);
	}

	@Override
	public void logout() {
		state.loggedOut();
	}

	@Override
	public AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
		return server.checkPermission(getRequester(), needed, resource);
	}

	/**
	 * A refused login holds the connection for the server's delay: the event that made it waits, so the reply it is about
	 * to write, and every message behind it, wait too. Too many of them closes the connection once the event is over,
	 * after the reply is sent and the processor has said goodbye in onTooManyLoginFailures.
	 */
	private void afterFailedLogin() {
		LoginFailures failures = state.getLoginFailures(server);
		int delay = failures.getDelayMillis();
		if( delay > 0 ) {
			try {
				Thread.sleep(delay);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		if( failures.isTooMany() && connection.isOpen() ) {
			server.logInfo("Too many failed logins, closing "+connection);
			state.setCloseReason(SessionLog.REASON_TOO_MANY_LOGIN_FAILURES);
			connection.tooManyLoginFailures();
		}
	}

	void startLoginLimit(int millis) {
		long at = System.currentTimeMillis()+millis;
		loginDeadline = at;
		connection.setDeadline(at);
	}

	boolean isLoginLimitDue() {
		long at = loginDeadline;
		return at != 0 && getPrincipal() == null && System.currentTimeMillis() >= at-100;
	}

	private void endLoginLimit() {
		long at = loginDeadline;
		if( at != 0 ) {
			loginDeadline = 0;
			if( connection.getDeadline() == at ) {
				connection.setDeadline(0);
			}
		}
	}

	/** Run something with this session's ID in front of what is logged */
	LogContext.Scope enter() {
		return LogContext.enter(state.getId());
	}

	@Override
	public String toString() {
		return "ParleySession[id="+getId()+", remote="+getRemoteAddress()+"]";
	}
}
