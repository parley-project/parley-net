package us.bringardner.parley.net.server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import javax.net.ssl.SSLContext;

import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.core.LogContext;
import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubAdmission;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.hub.Hubs;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.core.util.Durations;
import us.bringardner.parley.net.HubLineConnection;
import us.bringardner.parley.net.IConnection;
import us.bringardner.parley.net.IProcessor;
import us.bringardner.parley.net.IProcessorFactory;

/**
 * A server built on a {@link Hub}: it listens through the hub, and every connection it accepts is a
 * {@link HubConnection} with an {@link IProcessor} made by the {@link IProcessorFactory}.
 * Nothing here, and nothing in a processor, knows how the connections are made. A processor may use the connection's
 * events (the way an {@link us.bringardner.parley.net.nio.INioHandler} does) or read its streams on a thread of its own.
 * <p>
 * What every server needs is written once, here and in {@link AbstractEventProcessor}: the listeners (the server's own and
 * more, from code or the {@value #PROPERTY_LISTENERS} setting, each with its limit and whether the server can run
 * without it), who may connect (the server's {@link #admit} and the per-listener limit), TLS, the login limits, the idle time,
 * the log lines of a session, and the list of connections.
 * <p>
 * The hub is found with {@link Hubs} when the server starts, unless {@link #setHub} gave it one. A hub the server
 * made is closed when the server stops; one it was given is left open (its listeners and the server's
 * connections are closed). The server is the owner of its hub, so a hub serves one server.
 */
public class ParleyServer extends AbstractNetServer implements HubOwner {

	public static final String PROPERTY_LISTENERS = "listeners";
	public static final String PROPERTY_LISTENER_RETRY_INTERVAL = "listenerRetryInterval";
	public static final long DEFAULT_LISTENER_RETRY_INTERVAL = 60000;

	public static final String PROPERTY_RECEIVE_BUFFER_SIZE = "receiveBufferSize";
	public static final String PROPERTY_SEND_BUFFER_SIZE = "sendBufferSize";

	private volatile Integer receiveBufferSize;
	private volatile Integer sendBufferSize;
	private volatile IProcessorFactory processorFactory;
	private volatile Hub hub;
	private volatile boolean ownHub;

	private volatile String listenersSetting;
	private volatile long listenerRetryInterval = -1;
	private final List<ParleyListener> addedListeners = new CopyOnWriteArrayList<ParleyListener>();
	private volatile List<ParleyListener> listeners = Collections.emptyList();

	private final Map<Long, SessionProcessor> sessions = new ConcurrentHashMap<Long, SessionProcessor>();
	private final Object stopLock = new Object();
	private volatile ScheduledExecutorService retryTimer;

	public ParleyServer() {		
		super(-1);
	}

	public ParleyServer(int port) {
		this();
		setDefaultPort(port);
	}

	public ParleyServer(int port, String name) {
		this(port);
		setName(name);
		if( name != null && !name.isEmpty() ) {
			setPropertyPrefix(name);
		}
	}

	public ParleyServer(int port, IProcessorFactory factory) {
		this(port);
		setProcessorFactory(factory);
	}

	// ------------------------------------------------------------------ settings in code

	/**
	 * @return the page this server supplies for working with what it serves, or null when it has none, as here. A
	 *         server that has one overrides this; it is asked for only while the server is running
	 */
	public WebInterface getWebInterface() {
		return null;
	}

	/**
	 * @return what lists what this server hands over to others, or null when it has nothing to hand over, as here. A server that does
	 *         overrides this; it is asked for only while the server is running
	 */
	public AdminRequestProducer getAdminRequestProducer() {
		return null;
	}

	/**
	 * @return what takes and carries out what others hand over, or null when this server takes nothing, as here. A server that
	 *         does overrides this; it is asked for only while the server is running
	 */
	public AdminRequestConsumer getAdminRequestConsumer() {
		return null;
	}

	/** @return what makes the processor of each connection */
	public IProcessorFactory getProcessorFactory() {
		return processorFactory;
	}

	/**
	 * Each protocol makes the processor that suits it: one that reads its connection on a thread of its own (an
	 * {@link AbstractCommandProcessor}, say), which reads and writes a {@link HubLineConnection}; or one that is also a
	 * {@link HubProcessor} (an {@link AbstractEventProcessor}), which is given the connection's events.
	 *
	 * @param factory makes the processor of each connection, set before the server starts
	 */
	public void setProcessorFactory(IProcessorFactory factory) {
		this.processorFactory = factory;
	}

	/** @return the hub of the running server, or the one given by {@link #setHub}, else null */
	public Hub getHub() {
		return hub;
	}

	/**
	 * @param hub the hub to use in place of the one {@link Hubs} finds when the server starts (null: find one).
	 * The server becomes its owner and does not close it.
	 */
	public void setHub(Hub hub) {
		if( isRunning() ) {
			throw new IllegalStateException("Set the hub before the server starts");
		}
		this.hub = hub;
		this.ownHub = false;
	}

	/** @return SO_RCVBUF in bytes for accepted sockets, 0 = the system's default: the value set, else the property, else 0 */
	public int getReceiveBufferSize() {
		Integer ret = receiveBufferSize;
		if( ret == null ) {
			ret = Math.max(0, getIntProperty(propertyName(PROPERTY_RECEIVE_BUFFER_SIZE), 0));
			receiveBufferSize = ret;
		}
		return ret;
	}

	public void setReceiveBufferSize(int bytes) {
		this.receiveBufferSize = bytes;
	}

	/** @return SO_SNDBUF in bytes for accepted sockets, 0 = the system's default: the value set, else the property, else 0 */
	public int getSendBufferSize() {
		Integer ret = sendBufferSize;
		if( ret == null ) {
			ret = Math.max(0, getIntProperty(propertyName(PROPERTY_SEND_BUFFER_SIZE), 0));
			sendBufferSize = ret;
		}
		return ret;
	}

	public void setSendBufferSize(int bytes) {
		this.sendBufferSize = bytes;
	}

	// ------------------------------------------------------------------ life cycle

	@Override
	public void stop() {
		super.stop();
		synchronized (stopLock) {
			stopLock.notifyAll();
		}
	}

	@Override
	public void run() {
		if( processorFactory == null ) {
			logError("No processor factory defined.");
			startupError = new IllegalStateException("No processor factory defined.");
			return;
		}
		try {
			open();
		} catch (IOException | RuntimeException e) {
			if( e instanceof ListenerOpenException ) {
				logError(e.getMessage());
			} else {
				logError("Can't open server "+getName()+" on port "+getPort(), e);
			}
			startupError = e;
			cleanup();
			closeOwnUserRegistry();
			return;
		}
		started = running = true;
		logInfo("Server "+getName()+" is running on port "+getLocalPort()+".");
		for (ParleyListener l : listeners) {
			if( l.isOpen() && !ParleyListener.MAIN.equals(l.getName()) ) {
				logListening(l, "is listening");
			}
		}
		try {
			synchronized (stopLock) {
				while( !stopping ) {
					stopLock.wait();
				}
			}
		} catch (InterruptedException e) {
			// stopping
		} finally {
			cleanup();
			closeOwnUserRegistry();
			running = false;
			logInfo("Server "+getName()+" has stopped.");
		}
	}

	private static final class ListenerOpenException extends IOException {
		private static final long serialVersionUID = 1L;

		ListenerOpenException(String message, Throwable cause) {
			super(message, cause);
		}
	}

	private void open() throws IOException {
		List<ParleyListener> all;
		try {
			all = buildListeners();
		} catch (IllegalArgumentException e) {
			throw new ListenerOpenException("Can't start server "+getName()+": "+e.getMessage(), e);
		}
		listeners = all;
		if( isSecure() ) {
			// A missing key store or wrong password is a startup error, not a failed handshake later
			getSSLContext();
		}
		Hub h = hub;
		if( h == null ) {
			h = Hubs.create(this);
			ownHub = true;
			hub = h;
		} else {
			h.setOwner(this);
		}
		// the server's own listener first, then the others in the order given. A failure to open the own
		// listener, or a required one, ends the start: cleanup() closes the ones that opened, in reverse order.
		for (int i = 0; i < all.size(); i++) {
			ParleyListener l = all.get(i);
			if( i == 0 ) {
				openListener(l);
				continue;
			}
			try {
				openListener(l);
			} catch (IOException | RuntimeException e) {
				if( l.isRequired() ) {
					throw new ListenerOpenException("Can't open listener "+l.describe()+" of server "+getName()+": "+e, e);
				}
				listenerDown(l, "Can't open optional listener "+l.describe()+" of server "+getName()+", going on without it", e);
			}
		}
	}

	private void openListener(ParleyListener l) throws IOException {
		if( l.isSecure() ) {
			// TLS that can't be used is found now, not at the first handshake
			String problem = getTlsProblem();
			if( problem != null ) {
				throw new IOException("TLS can't be used: "+problem);
			}
		}
		HubListenerSettings s = new HubListenerSettings(l.getPort())
				.name(l.getName())
				.secure(l.isSecure())
				.maxConnections(l.getMaxConnections())
				.backlog(getBacklog())
				.reuseAddress(isReuseAddress())
				.receiveBufferSize(getReceiveBufferSize())
				.sendBufferSize(getSendBufferSize())
				.tcpNoDelay(isTcpNoDelay())
				.keepAlive(isKeepAlive())
				.factory(connection -> makeProcessor(connection, l));
		if( l.getBindAddress() != null ) {
			s.bindAddress(l.getBindAddress().getHostAddress());
		}
		l.setHubListener(hub.listen(s));
	}

	private void closeListener(ParleyListener l) {
		HubListener h = l.getHubListener();
		l.setHubListener(null);
		if( h != null ) {
			h.close();
		}
	}

	private void listenerDown(ParleyListener l, String message, Throwable cause) {
		String failure = cause.getClass().getName()+": "+cause.getMessage();
		if( l.markDown(failure, System.currentTimeMillis()) ) {
			logError(message, cause);
		} else {
			logDebug(() -> message+": "+failure);
		}
		long interval = l.getRetryInterval();
		if( interval > 0 && !stopping ) {
			ScheduledExecutorService t = timer();
			try {
				t.schedule(() -> retryListener(l), interval, TimeUnit.MILLISECONDS);
			} catch (RuntimeException e) {
				// the timer is shut down: the server is stopping
			}
		}
	}

	private ScheduledExecutorService timer() {
		synchronized (stopLock) {
			ScheduledExecutorService t = retryTimer;
			if( t == null ) {
				ThreadFactory f = r -> {
					Thread th = new Thread(r, getName()+"-listener-retry");
					th.setDaemon(true);
					return th;
				};
				t = Executors.newSingleThreadScheduledExecutor(f);
				retryTimer = t;
			}
			return t;
		}
	}

	private void retryListener(ParleyListener l) {
		if( stopping || !running ) {
			return;
		}
		try {
			openListener(l);
		} catch (IOException | RuntimeException e) {
			closeListener(l);
			listenerDown(l, "Can't open optional listener "+l.describe()+" of server "+getName()+", trying again in "
					+Durations.format(l.getRetryInterval()), e);
			return;
		}
		long was = l.markUp(System.currentTimeMillis());
		logInfo("Listener "+l.getName()+" of server "+getName()+" is listening on "+where(l)+" again, it was down for "+Durations.format(was)+".");
		if( stopping ) {
			closeListener(l);
		}
	}

	private void logListening(ParleyListener l, String what) {
		logInfo("Listener "+l.getName()+" of server "+getName()+" "+what+" on "+where(l)+".");
	}

	private String where(ParleyListener l) {
		return (l.getBindAddress() == null ? "*" : l.getBindAddress().getHostAddress())+":"+l.getLocalPort()+(l.isSecure() ? " (TLS)" : "");
	}

	private void cleanup() {
		ScheduledExecutorService t;
		synchronized (stopLock) {
			t = retryTimer;
			retryTimer = null;
		}
		if( t != null ) {
			t.shutdownNow();
		}
		// the listeners close in the reverse of the order they opened, the server's own last
		List<ParleyListener> all = listeners;
		for (int i = all.size()-1; i >= 0; i--) {
			closeListener(all.get(i));
		}
		sayGoodbye();
		for (SessionProcessor s : new ArrayList<SessionProcessor>(sessions.values())) {
			s.connection.close();
		}
		Hub h = hub;
		if( h != null && ownHub ) {
			hub = null;
			ownHub = false;
			h.close();
		}
		sessions.clear();
	}

	/**
	 * The processors with a thread say goodbye, all at once, and get {@link AbstractNetServer#GOODBYE_WAIT_MS} for it. One
	 * that is given events is closed.
	 */
	private void sayGoodbye() {
		List<Thread> goodbyes = new ArrayList<Thread>();
		List<HubConnection> said = new ArrayList<HubConnection>();
		for (SessionProcessor s : new ArrayList<SessionProcessor>(sessions.values())) {
			if( s.events != null ) {
				continue;
			}
			said.add(s.connection);
			s.processor.getSession().setCloseReason(SessionLog.REASON_SERVER_STOPPING);
			Thread t = new Thread(() -> {
				s.goodbye(CloseReason.SERVER_STOPPING);
				s.processor.stop();
				s.connection.closeAfterFlush();
			}, "goodbye-"+s.connection.getId());
			t.setDaemon(true);
			t.start();
			goodbyes.add(t);
		}
		long until = System.currentTimeMillis()+GOODBYE_WAIT_MS;
		for (Thread t : goodbyes) {
			try {
				t.join(Math.max(1, until-System.currentTimeMillis()));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
		// what was said is sent by the hub's threads: closing now would drop it
		for (HubConnection c : said) {
			while( c.getPendingBytes() > 0 && System.currentTimeMillis() < until ) {
				try {
					Thread.sleep(2);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
	}

	// ------------------------------------------------------------------ the hub's owner

	@Override
	public HubAdmission admit(HubListener listener, String remoteHost, int remotePort) {
		InetAddress client = address(remoteHost);
		Admission admission = admit(client, client == null ? null : new java.net.InetSocketAddress(client, remotePort));
		switch( admission ) {
		case ADMITTED:
			return HubAdmission.ADMITTED;
		case BANNED: // told the server is busy, as a server tells it (HubAdmission.BANNED says nothing)
		case BUSY:
			return HubAdmission.BUSY;
		default:
			return HubAdmission.NOT_ALLOWED;
		}
	}

	@Override
	public void admissionRevoked(HubListener listener, String remoteHost, int remotePort) {
		releaseConnection(address(remoteHost));
	}

	@Override
	public byte[] getBusyReply(HubListener listener) {
		byte[] ret = busyReply();
		return ret == null ? new byte[0] : ret;
	}

	@Override
	public HubTlsProfile getTlsProfile(HubListener listener) {
		if( getTlsProblem() != null ) {
			return null;
		}
		final boolean clientAuth = isNeedClientAuth();
		final String[] protocols = getTlsProtocols();
		return new HubTlsProfile() {
			@Override
			public SSLContext getSslContext() {
				try {
					return ParleyServer.this.getSSLContext();
				} catch (IOException e) {
					throw new IllegalStateException("TLS can't be used: "+e.getMessage(), e);
				}
			}

			@Override
			public boolean isClientAuthRequired() {
				return clientAuth;
			}

			@Override
			public String[] getProtocols() {
				return protocols;
			}
		};
	}

	/**
	 * The TLS protocols this server offers. Before Java 13 a TLS 1.3 session can be resumed only once
	 * (the server keeps it and drops it when it is used), so a client that resumes one session for
	 * several connections, as FTP clients do for their data connections, gets a full handshake and may
	 * refuse it. TLS 1.2 sessions can be resumed again and again, so that is what is offered there.
	 * <p>
	 * Null (the SSLContext's own protocols) on Java 13 and later, and when a version was chosen with the
	 * <code>protocol</code> setting or the <code>parley.core.forceTlsVersion</code> system property.
	 *
	 * @return the protocols, or null
	 * @since 2.0.1
	 */
	protected String[] getTlsProtocols() {
		if( Runtime.version().feature() >= 13
				|| SecureBaseObject.getForcedTlsProtocols() != null
				|| !SecureBaseObject.PROTOCOL_TLS.equals(getProtocol()) ) {
			return null;
		}
		return new String[] {"TLSv1.2"};
	}

	private static InetAddress address(String host) {
		try {
			return host == null ? null : InetAddress.getByName(host);
		} catch (UnknownHostException e) {
			return null;
		}
	}

	// ------------------------------------------------------------------ connections

	/** Makes the processor of a new connection: called by the hub, for every listener */
	private HubProcessor makeProcessor(HubConnection connection, ParleyListener port) {
		InetAddress client = address(connection.getRemoteHost());
		String id = SessionLog.id(getName(), connection.getId());
		IProcessor processor;
		try {
			processor = newProcessor(connection, id, port);
		} catch (RuntimeException e) {
			releaseConnection(client);
			throw e;
		}
		SessionProcessor ret = new SessionProcessor(connection, processor, client);
		sessions.put(connection.getId(), ret);
		long idle = getMaxIdleTime();
		// a command processor with a thread checks its idle time itself
		if( idle > 0 && !(processor instanceof AbstractCommandProcessor) ) {
			connection.setIdleTimeout(idle);
		}
		try (LogContext.Scope scope = ret.enter()) {
			logInfo(SessionLog.connected(client == null ? null : new java.net.InetSocketAddress(client, connection.getRemotePort())));
		}
		int limit = getLoginTimeLimit();
		if( limit > 0 && isLoginRequired() ) {
			ret.startLoginLimit(limit);
		}
		return ret;
	}

	/** The processor of a new connection, with its server and connection, not yet started */
	private IProcessor newProcessor(HubConnection connection, String id, ParleyListener port) {
		IProcessor processor = processorFactory.getProcessor();
		if( processor == null ) {
			throw new IllegalStateException("The processor factory returned null");
		}
		IConnection line = newConnection(connection, processor);
		processor.setServer(this);
		// the port the client came in on says whether a login needs TLS, not the server alone
		processor.setRequireTls(port.isRequireTls());
		processor.setConnection(line);
		processor.getSession().setId(id);
		HubListener listener = connection.getListener();
		if( processor instanceof AbstractProcessor && listener != null ) {
			// the port the client came in on, not the server's own
			((AbstractProcessor) processor).setSecure(listener.isSecure());
		}
		if( processor instanceof BaseThread ) {
			((BaseThread) processor).setLogContext(id);
			((BaseThread) processor).setVirtual(BaseThread.isVirtualRecommended());
		}
		return processor;
	}

	/**
	 * The connection a new processor reads and writes. The default is a {@link HubLineConnection}, which reads and writes
	 * lines. A protocol whose messages are not lines returns its own, a subclass of it say, that reads and writes them.
	 * A processor that is also a {@link HubProcessor} is given the hub's events, so its connection must leave the hub's
	 * input stream alone until something reads from it.
	 *
	 * @param connection the hub's connection
	 * @param processor the processor that will have the connection, not yet set up
	 * @return the processor's connection, not null
	 * @since 2.0.1
	 */
	protected IConnection newConnection(HubConnection connection, IProcessor processor) {
		HubLineConnection line = new HubLineConnection(connection, !(processor instanceof HubProcessor));
		line.setMaxLineLength(getMaxLineLength());
		return line;
	}

	/**
	 * The server's part of the hub's events of a connection. The session's ID goes in front of what is logged during every
	 * one. A processor that is also a {@link HubProcessor} is then given the event; for one with a thread of its own, the
	 * thread is started and the server says goodbye when it ends the session.
	 */
	private final class SessionProcessor implements HubProcessor {
		private final HubConnection connection;
		private final IProcessor processor;
		/** the processor as the receiver of the events, null when it has a thread of its own */
		private final HubProcessor events;
		private final InetAddress client;
		private final long connectTime = System.currentTimeMillis();
		// the time the login limit ends, 0 = no limit (or it ended with a login)
		private volatile long loginDeadline;

		SessionProcessor(HubConnection connection, IProcessor processor, InetAddress client) {
			this.connection = connection;
			this.processor = processor;
			this.events = processor instanceof HubProcessor ? (HubProcessor) processor : null;
			this.client = client;
			if( processor instanceof AbstractEventProcessor ) {
				((AbstractEventProcessor) processor).setAfterLogin(this::endLoginLimit);
			}
		}

		LogContext.Scope enter() {
			return LogContext.enter(processor.getSession().getId());
		}

		private String closeReason() {
			return processor.getSession().getCloseReason();
		}

		private void setCloseReason(String reason) {
			processor.getSession().setCloseReason(reason);
		}

		void startLoginLimit(int millis) {
			long at = System.currentTimeMillis()+millis;
			loginDeadline = at;
			connection.setDeadline(at);
		}

		private boolean isLoginLimitDue() {
			long at = loginDeadline;
			return at != 0 && processor.getPrincipal() == null && !processor.getSession().isLoginTimeLimitWaived()
					&& System.currentTimeMillis() >= at-100;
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

		/** After any reply the processor is writing, never inside it */
		void goodbye(CloseReason reason) {
			ReentrantLock lock = processor.getOutputLock();
			try {
				if( !lock.tryLock(GOODBYE_WAIT_MS, TimeUnit.MILLISECONDS) ) {
					logDebug("No goodbye ("+reason+") to "+connection+": the session is still writing");
					return;
				}
				try {
					processor.replyClosing(reason);
				} finally {
					lock.unlock();
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (IOException | RuntimeException e) {
				logDebug("No goodbye ("+reason+") to "+connection, e);
			}
		}

		@Override
		public void onConnect(HubConnection c) {
			try (LogContext.Scope scope = enter()) {
				processor.start();
				if( events != null ) {
					events.onConnect(c);
				}
			}
		}

		@Override
		public void onMessage(HubConnection c, Object message) {
			if( events != null ) {
				try (LogContext.Scope scope = enter()) {
					events.onMessage(c, message);
				}
			}
		}

		@Override
		public void onIdle(HubConnection c) {
			try (LogContext.Scope scope = enter()) {
				// the timer may have fired while an event was running (a slow request): it is idle only if nothing was read or
				// written since
				long idle = c.getIdleTimeout();
				if( idle > 0 && System.currentTimeMillis()-c.getLastActivity() < idle ) {
					return;
				}
				// the server's rule is that an idle connection ends: the processor may say goodbye first
				setCloseReason(SessionLog.REASON_IDLE);
				if( events != null ) {
					events.onIdle(c);
				} else {
					goodbye(CloseReason.IDLE);
					processor.stop();
				}
				c.closeAfterFlush();
			}
		}

		@Override
		public void onDeadline(HubConnection c) {
			try (LogContext.Scope scope = enter()) {
				if( isLoginLimitDue() ) {
					logInfo("Login time limit reached, closing "+c);
					setCloseReason(SessionLog.REASON_LOGIN_TIME_LIMIT);
					if( events != null ) {
						events.onLoginTimeLimit(c);
					} else {
						goodbye(CloseReason.LOGIN_TIME_LIMIT);
						processor.stop();
					}
					c.closeAfterFlush();
					return;
				}
				long at = loginDeadline;
				if( at != 0 && processor.getSession().isLoginTimeLimitWaived() && c.getDeadline() == at ) {
					// a waived login limit, not a deadline of the processor's own
					endLoginLimit();
					return;
				}
				if( events != null ) {
					events.onDeadline(c);
				}
			}
		}

		@Override
		public void onLoginTimeLimit(HubConnection c) {
			try (LogContext.Scope scope = enter()) {
				if( events != null ) {
					events.onLoginTimeLimit(c);
				} else {
					goodbye(CloseReason.LOGIN_TIME_LIMIT);
					processor.stop();
				}
			}
		}

		@Override
		public void onTooManyLoginFailures(HubConnection c) {
			if( events != null ) {
				try (LogContext.Scope scope = enter()) {
					events.onTooManyLoginFailures(c);
				}
			}
		}

		@Override
		public void onError(HubConnection c, Throwable error) {
			try (LogContext.Scope scope = enter()) {
				setCloseReason(error instanceof IOException ? SessionLog.REASON_CONNECTION_LOST : SessionLog.REASON_ERROR);
				if( events != null ) {
					events.onError(c, error);
				}
			}
		}

		@Override
		public void onClose(HubConnection c) {
			try (LogContext.Scope scope = enter()) {
				try {
					if( events != null ) {
						events.onClose(c);
					} else {
						processor.stop();
					}
				} finally {
					String why = closeReason();
					if( why == null && stopping ) {
						why = SessionLog.REASON_SERVER_STOPPING;
					}
					logInfo(SessionLog.disconnected(why, System.currentTimeMillis()-connectTime));
					if( sessions.remove(c.getId(), this) ) {
						releaseConnection(client);
					}
				}
			}
		}
	}

	@Override
	public int getConnectionCount() {
		return sessions.size();
	}

	/**
	 * A session is over: its connection is closed (one already closed finds nothing here), and the
	 * connection's close gives back what the server held for it.
	 */
	@Override
	public void sessionClosed(SessionState session) {
		String id = session == null ? null : session.getId();
		if( id == null ) {
			return;
		}
		for (SessionProcessor s : sessions.values()) {
			if( id.equals(s.processor.getSession().getId()) ) {
				s.connection.close();
				return;
			}
		}
	}

	/** @return the processors of the open connections (a copy) */
	public List<IProcessor> getSessions() {
		List<IProcessor> ret = new ArrayList<IProcessor>();
		for (SessionProcessor s : sessions.values()) {
			ret.add(s.processor);
		}
		return ret;
	}

	@Override
	public List<ParleyConnection> getConnectionList() {
		List<ParleyConnection> ret = new ArrayList<ParleyConnection>();
		for (SessionProcessor s : sessions.values()) {
			us.bringardner.parley.iam.ParleyPrincipal p = s.processor.getPrincipal();
			java.net.InetSocketAddress remote = s.client == null ? null : new java.net.InetSocketAddress(s.client, s.connection.getRemotePort());
			ret.add(new ParleyConnection(ParleyConnection.address(remote), p == null ? null : p.getName(), s.connection.isSecure()));
		}
		return ret;
	}

	/** @return the port of the server's own listener, -1 while it is not open */
	@Override
	public int getLocalPort() {
		List<ParleyListener> all = listeners;
		return all.isEmpty() ? -1 : all.get(0).getLocalPort();
	}

	// ------------------------------------------------------------------ listeners

	/**
	 * Add a listener, before the server starts.
	 * @param name letters, digits, - and _
	 * @param port the port, 0 for any free port
	 * @param bindAddress the address to bind to, null for all of them
	 * @param secure true if connections are TLS from the first byte
	 * @return the listener, to set its limit and whether the server can run without it
	 */
	public ParleyListener addListener(String name, int port, InetAddress bindAddress, boolean secure) {
		if( isRunning() ) {
			throw new IllegalStateException("Add listeners before the server starts");
		}
		checkListenerName(name);
		checkListenerPort(name, port);
		for (ParleyListener l : addedListeners) {
			if( l.getName().equals(name) ) {
				throw new IllegalArgumentException("The server already has a listener named "+name);
			}
		}
		ParleyListener ret = new ParleyListener(this, name, port, bindAddress, secure);
		addedListeners.add(ret);
		return ret;
	}

	/**
	 * Remove a listener that {@link #addListener} added, before the server starts. The server's own listener
	 * ({@value ParleyListener#MAIN}) can not be removed, and a port of the {@value #PROPERTY_LISTENERS} setting
	 * is removed by changing the setting.
	 * @param name the listener's name
	 * @return true if it was removed, false if the server has no added listener of that name
	 */
	public boolean removeListener(String name) {
		if( isRunning() ) {
			throw new IllegalStateException("Remove listeners before the server starts");
		}
		if( ParleyListener.MAIN.equals(name) ) {
			throw new IllegalArgumentException("'"+ParleyListener.MAIN+"' is the server's own listener and can not be removed");
		}
		for (ParleyListener l : addedListeners) {
			if( l.getName().equals(name) ) {
				return addedListeners.remove(l);
			}
		}
		return false;
	}

	/** @return the listeners of the current (or last) start, the server's own first */
	public List<ParleyListener> getListeners() {
		return Collections.unmodifiableList(listeners);
	}

	@Override
	public List<ListenerInfo> getListenerInfo() {
		List<ListenerInfo> ret = new ArrayList<ListenerInfo>();
		for (ParleyListener l : listeners) {
			ret.add(l.getInfo());
		}
		return ret;
	}

	public long getListenerRetryInterval() {
		if( listenerRetryInterval < 0 ) {
			listenerRetryInterval = Math.max(0, getDuration(propertyName(PROPERTY_LISTENER_RETRY_INTERVAL), DEFAULT_LISTENER_RETRY_INTERVAL));
		}
		return listenerRetryInterval;
	}

	public void setListenerRetryInterval(long milliSeconds) {
		this.listenerRetryInterval = Math.max(0, milliSeconds);
	}

	/**
	 * @return the {@value #PROPERTY_LISTENERS} setting: ports named as name=x,port=n,address=a,secure=b,maxConnections=n,required=b,
	 * retryInterval=t,requireTls=b, separated by ;. Only name and port are required. The older form, groups of name,port,address,secure, is still read.
	 */
	public String getListenersSetting() {
		String ret = listenersSetting;
		if( ret == null ) {
			ret = getProperty(propertyName(PROPERTY_LISTENERS));
			ret = ret == null ? "" : ret.trim();
			listenersSetting = ret;
		}
		return ret;
	}

	public void setListenersSetting(String setting) {
		String value = setting == null ? "" : setting.trim();
		parseListeners(value, new HashSet<String>());
		this.listenersSetting = value;
	}

	private static void checkListenerName(String name) {
		if( name == null || !name.matches("[A-Za-z0-9_-]+") ) {
			throw new IllegalArgumentException("A listener's name is letters, digits, - and _, not '"+name+"'");
		}
		if( ParleyListener.MAIN.equals(name) ) {
			throw new IllegalArgumentException("'"+ParleyListener.MAIN+"' is the name of the server's own listener");
		}
	}

	private static void checkListenerPort(String name, int port) {
		if( port < 0 || port > 65535 ) {
			throw new IllegalArgumentException("Listener "+name+": the port "+port+" is not 0 to 65535");
		}
	}

	private List<ParleyListener> buildListeners() {
		List<ParleyListener> ret = new ArrayList<ParleyListener>();
		ret.add(new ParleyListener(this, ParleyListener.MAIN, getPort(), getBindAddr(), isSecure()));
		Set<String> names = new HashSet<String>();
		names.add(ParleyListener.MAIN);
		for (ParleyListener l : addedListeners) {
			names.add(l.getName());
			ret.add(l);
		}
		ret.addAll(parseListeners(getListenersSetting(), names));
		return ret;
	}

	/** the fields of a port in the named form of the setting */
	private static final List<String> LISTENER_FIELDS = Collections.unmodifiableList(java.util.Arrays.asList(
			"name", "port", "address", "secure", "maxConnections", "required", "retryInterval", "requireTls"));

	/** the setting: ports named as name=x,port=n,... separated by ;, or the older groups of name,port,address,secure */
	private List<ParleyListener> parseListeners(String text, Set<String> names) {
		if( text == null || text.trim().isEmpty() ) {
			return new ArrayList<ParleyListener>();
		}
		return text.indexOf('=') >= 0 ? parseNamedListeners(text, names) : parseOldListeners(text, names);
	}

	private List<ParleyListener> parseNamedListeners(String text, Set<String> names) {
		List<ParleyListener> ret = new ArrayList<ParleyListener>();
		String[] ports = text.split(";", -1);
		int number = 0;
		for (String portText : ports) {
			if( portText.trim().isEmpty() ) {
				continue;
			}
			number++;
			Map<String, String> f = new java.util.LinkedHashMap<String, String>();
			String where = "Listener number "+number+" of the "+propertyName(PROPERTY_LISTENERS)+" setting";
			for (String field : portText.split(",", -1)) {
				int eq = field.indexOf('=');
				if( eq < 0 ) {
					throw new IllegalArgumentException(where+": '"+field.trim()+"' is not name=value");
				}
				String key = field.substring(0, eq).trim();
				if( !LISTENER_FIELDS.contains(key) ) {
					throw new IllegalArgumentException(where+": '"+key+"' is not one of "+String.join(", ", LISTENER_FIELDS));
				}
				if( f.put(key, field.substring(eq+1).trim()) != null ) {
					throw new IllegalArgumentException(where+": "+key+" is given twice");
				}
			}
			String name = f.get("name");
			if( name == null || name.isEmpty() ) {
				throw new IllegalArgumentException(where+": name is required");
			}
			where = "Listener "+name+" of the "+propertyName(PROPERTY_LISTENERS)+" setting";
			try {
				checkListenerName(name);
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException(where+": "+e.getMessage());
			}
			if( !names.add(name) ) {
				throw new IllegalArgumentException(where+": the name is used twice");
			}
			if( f.get("port") == null ) {
				throw new IllegalArgumentException(where+": port is required");
			}
			ParleyListener l = listenerOf(where, name, f.get("port"), f.getOrDefault("address", ""), f.getOrDefault("secure", "false"));
			String max = f.get("maxConnections");
			if( max != null ) {
				try {
					int n = Integer.parseInt(max);
					if( n < 0 ) {
						throw new NumberFormatException();
					}
					l.setMaxConnections(n);
				} catch (NumberFormatException e) {
					throw new IllegalArgumentException(where+": maxConnections '"+max+"' is not a whole number, 0 or more");
				}
			}
			String required = f.get("required");
			if( required != null ) {
				if( !required.equalsIgnoreCase("true") && !required.equalsIgnoreCase("false") ) {
					throw new IllegalArgumentException(where+": required is true or false, not '"+required+"'");
				}
				l.setRequired(Boolean.parseBoolean(required));
			}
			String retry = f.get("retryInterval");
			if( retry != null ) {
				try {
					l.setRetryInterval(Durations.parse(retry));
				} catch (RuntimeException e) {
					throw new IllegalArgumentException(where+": retryInterval '"+retry+"' is not a time span");
				}
			}
			String tls = f.get("requireTls");
			if( tls != null && !tls.isEmpty() ) {
				if( !tls.equalsIgnoreCase("true") && !tls.equalsIgnoreCase("false") ) {
					throw new IllegalArgumentException(where+": requireTls is true or false, not '"+tls+"'");
				}
				l.setRequireTls(Boolean.parseBoolean(tls));
			}
			ret.add(l);
		}
		return ret;
	}

	private ParleyListener listenerOf(String where, String name, String portText, String address, String secure) {
		int port;
		try {
			port = Integer.parseInt(portText.trim());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(where+": the port '"+portText.trim()+"' is not a number");
		}
		try {
			checkListenerPort(name, port);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(where+": "+e.getMessage());
		}
		address = address.trim();
		InetAddress bind = null;
		if( !address.isEmpty() ) {
			try {
				bind = InetAddress.getByName(address);
			} catch (UnknownHostException e) {
				throw new IllegalArgumentException(where+": the address '"+address+"' is not known");
			}
		}
		secure = secure.trim();
		if( !secure.equalsIgnoreCase("true") && !secure.equalsIgnoreCase("false") ) {
			throw new IllegalArgumentException(where+": secure is true or false, not '"+secure+"'");
		}
		return new ParleyListener(this, name, port, bind, Boolean.parseBoolean(secure));
	}

	private List<ParleyListener> parseOldListeners(String text, Set<String> names) {
		List<ParleyListener> ret = new ArrayList<ParleyListener>();
		String[] f = text.split(",", -1);
		if( f.length % 4 != 0 ) {
			throw new IllegalArgumentException("The "+propertyName(PROPERTY_LISTENERS)+" setting is groups of name,port,address,secure; "
					+f.length+" values is not a multiple of 4: '"+text+"'");
		}
		for (int i = 0; i < f.length; i += 4) {
			String name = f[i].trim();
			String where = "Listener "+(name.isEmpty() ? "number "+(i/4+1) : name)+" of the "+propertyName(PROPERTY_LISTENERS)+" setting";
			try {
				checkListenerName(name);
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException(where+": "+e.getMessage());
			}
			if( !names.add(name) ) {
				throw new IllegalArgumentException(where+": the name is used twice");
			}
			int port;
			try {
				port = Integer.parseInt(f[i+1].trim());
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException(where+": the port '"+f[i+1].trim()+"' is not a number");
			}
			checkListenerPort(name, port);
			String address = f[i+2].trim();
			InetAddress bind = null;
			if( !address.isEmpty() ) {
				try {
					bind = InetAddress.getByName(address);
				} catch (UnknownHostException e) {
					throw new IllegalArgumentException(where+": the address '"+address+"' is not known");
				}
			}
			String secure = f[i+3].trim();
			if( !secure.equalsIgnoreCase("true") && !secure.equalsIgnoreCase("false") ) {
				throw new IllegalArgumentException(where+": secure is true or false, not '"+secure+"'");
			}
			ret.add(new ParleyListener(this, name, port, bind, Boolean.parseBoolean(secure)));
		}
		return ret;
	}

	/** A port that requires TLS needs a usable key store, as the server's own {@code requireTls} does. */
	@Override
	protected void checkSettings(List<String> problems) {
		super.checkSettings(problems);
		if( isSecure() || isRequireTls() || isKeyStoreConfigured() ) {
			return;		// the key store has been checked
		}
		List<ParleyListener> ports;
		try {
			ports = buildListeners();
		} catch (IllegalArgumentException e) {
			return;		// opening the ports says what is wrong with them
		}
		for (ParleyListener l : ports) {
			if( !l.isSecure() && l.isRequireTls() ) {
				String tls = getTlsProblem();
				if( tls != null ) {
					problems.add("TLS can't be used (listener "+l.getName()+" requires it): "+tls);
				}
				return;
			}
		}
	}

	@Override
	public List<SettingProblem> validateSettings(Map<String, String> values) {
		List<SettingProblem> ret = super.validateSettings(values);
		String text = values.get(propertyName(PROPERTY_LISTENERS));
		boolean said = false;
		for (SettingProblem p : ret) {
			said |= p.getKey().equals(propertyName(PROPERTY_LISTENERS));
		}
		// what the descriptor says is wrong with the ports is not said twice
		if( !said && text != null && !text.trim().isEmpty() ) {
			try {
				parseListeners(text, new HashSet<String>(Collections.singleton(ParleyListener.MAIN)));
			} catch (IllegalArgumentException e) {
				ret.add(new SettingProblem(propertyName(PROPERTY_LISTENERS), e.getMessage()));
			}
		}
		return ret;
	}

	@Override
	public List<SettingDescriptor> getSettingDescriptors() {
		List<SettingDescriptor> ret = super.getSettingDescriptors();
		ret.add(SettingDescriptor.builder(PROPERTY_LISTENERS, SettingType.RECORDS)
				.section(SettingSections.PORTS)
				.label("Ports")
				.description("The ports the server listens on besides its own (which is one of the settings above): one record for each, "
						+"each with its own address, TLS setting and limit. They are opened when the server starts.")
				.fields(
						SettingDescriptor.builder("name", SettingType.TEXT).label("Name")
								.description("Letters, digits, - and _. The server's own port is called "+ParleyListener.MAIN+".").required(true).build(),
						SettingDescriptor.builder("port", SettingType.WHOLE_NUMBER).label("Port")
								.description("0 to 65535; 0 is any free port.").min(0).max(65535).required(true).build(),
						SettingDescriptor.builder("address", SettingType.TEXT).label("Address")
								.description("The address to listen on. Empty is all of them.").build(),
						SettingDescriptor.builder("secure", SettingType.TRUE_FALSE).label("TLS")
								.description("true if connections are TLS from the first byte.").defaultValue("false").build(),
						SettingDescriptor.builder("maxConnections", SettingType.WHOLE_NUMBER).label("Most connections")
								.description("The most connections the port accepts at once. Empty or 0 is no limit.").min(0).build(),
						SettingDescriptor.builder("required", SettingType.TRUE_FALSE).label("Required")
								.description("true: the server doesn't start if the port can't be opened. false: the server runs without it.")
								.defaultValue("true").build(),
						SettingDescriptor.builder("retryInterval", SettingType.TIME_SPAN).label("Try again after")
								.description("For a port the server can run without: how long to wait before opening it again after it failed, such as 30s or 5m. 0 never.")
								.min(0).build(),
						SettingDescriptor.builder("requireTls", SettingType.TRUE_FALSE).label("Require TLS")
								.description("true: a login on this port needs TLS first. false: it doesn't. Empty is the server's "
										+"Require TLS setting. It makes no difference to a port that is TLS from the first byte.")
								.build())
				.sharable(false)
				.setter(value -> setListenersSetting(value))
				.getter(() -> getListenersSetting())
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_RECEIVE_BUFFER_SIZE, SettingType.WHOLE_NUMBER)
				.section(SettingSections.PORTS)
				.label("Receive buffer size")
				.description("SO_RCVBUF in bytes for accepted sockets. 0 uses the system's default.")
				.defaultValue("0")
				.min(0)
				.advanced(true)
				.setter(value -> setReceiveBufferSize(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getReceiveBufferSize()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_SEND_BUFFER_SIZE, SettingType.WHOLE_NUMBER)
				.section(SettingSections.PORTS)
				.label("Send buffer size")
				.description("SO_SNDBUF in bytes for accepted sockets. 0 uses the system's default.")
				.defaultValue("0")
				.min(0)
				.advanced(true)
				.setter(value -> setSendBufferSize(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getSendBufferSize()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LISTENER_RETRY_INTERVAL, SettingType.TIME_SPAN)
				.section(SettingSections.PORTS)
				.label("Retry a down listener")
				.description("How long to wait before opening again an optional extra port that could not open or has failed. 0 never opens it again. "
						+"A listener can have its own as listener.<name>.retryInterval.")
				.defaultValue(Durations.format(DEFAULT_LISTENER_RETRY_INTERVAL))
				.min(0)
				.advanced(true)
				.setter(value -> setListenerRetryInterval(Durations.parse(value)))
				.getter(() -> Durations.format(getListenerRetryInterval()))
				.build());
		return ret;
	}
}
