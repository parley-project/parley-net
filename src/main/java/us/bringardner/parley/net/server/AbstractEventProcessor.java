package us.bringardner.parley.net.server;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.net.HubLineConnection;
import us.bringardner.parley.net.IConnection;
import us.bringardner.parley.net.IProcessor;

/**
 * A processor that is given its connection's events ({@link HubProcessor}) and has no thread: the other kind of
 * {@link IProcessor} beside {@link AbstractProcessor}, for {@link ParleyServer}. It keeps the session: who is asking,
 * who is logged in, the failed logins and why the connection is closing.
 * <p>
 * The server gives it its server and its connection, calls {@link #start()} and then delivers the events, one at a time.
 * A protocol that wants the hub's connection before the first event (to set its decoder) overrides
 * {@link #setConnection(IConnection)}.
 *
 * @since 2.0.0
 */
public abstract class AbstractEventProcessor extends BaseObject implements IProcessor, HubProcessor {

	private static final long serialVersionUID = 1L;

	private final SessionState state = new SessionState();
	private final ReentrantLock outputLock = new ReentrantLock();
	private final Map<String, Object> sessionValues = new HashMap<String, Object>();
	private final long connectTime = System.currentTimeMillis();

	private volatile Server server;
	private volatile IConnection connection;
	private volatile HubConnection hub;
	private volatile boolean requireTls;
	private volatile InetAddress client;
	// what the server does when a login succeeds (the login time limit ends)
	private volatile Runnable afterLogin;

	// ------------------------------------------------------------------ the server and the connection

	@Override
	public void setServer(Server server) {
		this.server = server;
		this.requireTls = server != null && server.isRequireTls();
	}

	@Override
	public boolean isRequireTls() {
		return requireTls;
	}

	@Override
	public void setRequireTls(boolean requireTls) {
		this.requireTls = requireTls;
	}

	@Override
	public Server getServer() {
		return server;
	}

	/** A new connection has a new requester, with nobody logged in. */
	@Override
	public void setConnection(IConnection connection) {
		this.connection = connection;
		if( connection instanceof HubLineConnection ) {
			this.hub = ((HubLineConnection) connection).getHubConnection();
		}
		this.client = connection == null ? null : connection.getRemoteAddress();
		state.reset();
	}

	@Override
	public IConnection getConnection() {
		return connection;
	}

	/** @return the hub's connection, null before the server has given one */
	public HubConnection getHubConnection() {
		return hub;
	}

	/** Does nothing: there is no thread to start, the events begin with {@link HubProcessor#onConnect} */
	@Override
	public void start() {
	}

	/** Ends the session: the connection closes once what was written is sent */
	@Override
	public void stop() {
		HubConnection c = hub;
		if( c != null ) {
			c.closeAfterFlush();
		}
	}

	// ------------------------------------------------------------------ the session

	@Override
	public SessionState getSession() {
		return state;
	}

	/** @return the ID in front of this session's log lines */
	public String getId() {
		return state.getId();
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
		InetAddress a = client;
		HubConnection c = hub;
		return a == null || c == null ? null : new InetSocketAddress(a, c.getRemotePort());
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
	public ReentrantLock getOutputLock() {
		return outputLock;
	}

	@Override
	public Map<String, Object> getSessionValues() {
		return sessionValues;
	}

	@Override
	public void setSessionValue(String name, Object value) {
		sessionValues.put(name, value);
	}

	@Override
	public Object getSessionValue(String name) {
		return sessionValues.get(name);
	}

	@Override
	public Object removeSessionValue(String name) {
		return sessionValues.remove(name);
	}

	// ------------------------------------------------------------------ the login

	private boolean isConnectionSecure() {
		IConnection con = connection;
		return con != null && con.isSecure();
	}

	@Override
	public Requester getRequester() {
		return state.getRequester(isConnectionSecure(), this::newRequester);
	}

	private Requester newRequester() {
		Server svr = server;
		IConnection con = connection;
		String serverName = svr == null || svr.getPropertyPrefix() == null ? "" : svr.getPropertyPrefix();
		return Requester.connected(client, con == null ? 0 : con.getLocalPort(), isConnectionSecure(), Requester.Transport.TCP,
				serverName);
	}

	@Override
	public ParleyPrincipal getPrincipal() {
		return state.getPrincipal();
	}

	@Override
	public AuthenticationResult authenticate(Credential credential) {
		AuthenticationResult result = server.authenticate(credential);
		if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED ) {
			state.loggedIn(result, isConnectionSecure(), this::newRequester);
			Runnable r = afterLogin;
			if( r != null ) {
				r.run();
			}
		}
		logInfo(SessionLog.login(credential, result));
		server.recordLogin(client, result);
		if( state.getLoginFailures(server).record(result) ) {
			afterFailedLogin();
		}
		return result;
	}

	@Override
	public AuthenticationResult refuseLogin(String reason) {
		AuthenticationResult result = AuthenticationResult.refused(reason);
		logInfo(SessionLog.loginRefused(reason));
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
		HubConnection c = hub;
		if( failures.isTooMany() && c != null && c.isOpen() ) {
			logInfo("Too many failed logins, closing "+c);
			state.setCloseReason(SessionLog.REASON_TOO_MANY_LOGIN_FAILURES);
			c.tooManyLoginFailures();
		}
	}

	/** @param action run when a login succeeds */
	void setAfterLogin(Runnable action) {
		this.afterLogin = action;
	}

	@Override
	public String toString() {
		return getClass().getSimpleName()+"[id="+getId()+", remote="+getRemoteAddress()+"]";
	}
}
