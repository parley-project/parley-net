/**
 * <PRE>
 *
 * Copyright Tony Bringardner 1998, 2026 <A href="http://bringardner.com/tony">Tony Bringardner</A>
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
package us.bringardner.parley.net.nio;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import javax.net.ssl.SSLEngine;

import us.bringardner.parley.core.LogContext;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.core.util.AbstractCoreServer;
import us.bringardner.parley.core.util.Durations;
import us.bringardner.parley.io.IoUtils;
import us.bringardner.parley.net.server.AbstractNetServer;
import us.bringardner.parley.net.server.ListenerInfo;
import us.bringardner.parley.net.server.SessionLog;

/**
 * A non-blocking server, the NIO counterpart of the framework's Server. Both are an
 * {@link AbstractNetServer}; the thread-per-connection parts of {@link us.bringardner.parley.net.server.Server}
 * (processors, connection factories, accept timeout) have no meaning here.
 * <p>
 * The server thread accepts connections on a non-blocking ServerSocketChannel and hands
 * each one to one of a few {@link NioReactor}s (round robin). A reactor thread serves all
 * of its connections, so a few threads serve thousands of connections instead of one
 * thread per connection.
 * <p>
 * Each connection gets a handler from the {@link INioHandlerFactory} and a decoder from
 * the decoder factory. The handler calls run on the reactor thread, or on the
 * handler executor if one is set (use one when handlers block: authentication,
 * file I/O, starting processes...).
 * <p>
 * Like every Parley server it extends parley-core's AbstractCoreServer, so the same properties 
 * configure it (port, bindAddress, backlog, keepAlive, tcpNoDelay, maxConnections, the key 
 * store settings of SecureBaseObject...), and the server attributes are shared by all connections.
 * Its own properties are {@value #PROPERTY_FRAME_TIMEOUT}, {@value AbstractNetServer#PROPERTY_MAX_IDLE_TIME},
 * {@value AbstractCoreServer#PROPERTY_REUSE_ADDRESS},
 * {@value #PROPERTY_REACTOR_COUNT}, {@value #PROPERTY_INITIAL_INPUT_BUFFER},
 * {@value #PROPERTY_MAX_INPUT_BUFFER}, {@value #PROPERTY_RECEIVE_BUFFER_SIZE} and
 * {@value #PROPERTY_SEND_BUFFER_SIZE}. For each, a value set in code wins, else the property
 * (read the first time it's needed), else the default.
 * <p>
 * A server can listen on more than one port. Its own port (see {@link #getPort()}) is the listener
 * {@value NioListener#MAIN}; {@link #addListener} and the {@value #PROPERTY_LISTENERS} setting add more,
 * each with its own bind address and secure flag. The listeners only accept connections: the handler, the
 * limits, the login bans, the registry and the TLS settings are the server's and shared by all of them. A
 * connection can ask {@link INioConnection#getListener()} which one it came in on. The server's own
 * listener starts first and the others in the order given; the server does not start if a listener that is
 * required (all are, unless marked optional) can't be opened. An optional listener that can't be opened, or fails
 * later, is down and is opened again at {@link #getListenerRetryInterval()}. A server without the setting or an
 * added listener works as it always has.
 * <p>
 * TLS uses the server's SSLContext ({@code getSSLContext()}, from the key store settings): a 
 * secure server ({@code setSecure(true)} or the {@code secure} property) speaks TLS from the 
 * first byte, and any connection can switch with {@link INioConnection#startTls()}.
 *
 * <pre>
 * NioServer server = new NioServer(2222);
 * server.setHandlerFactory(() -&gt; new MyHandler());
 * server.setDecoderFactory(LineFrameDecoder::new);
 * server.startAndWait(5000);
 * </pre>
 *
 * @author Tony Bringardner
 */
public class NioServer extends AbstractNetServer {

	/** Close connections idle for 24 hours, as the framework's Server does */
	public static final int DEFAULT_REACTOR_COUNT = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
	/**
	 * How long (ms) the server stops accepting after accept() fails, e.g. with too many open
	 * files: the connections waiting in the backlog would fail the same way, so retrying at
	 * once only spins.
	 */
	public static final long ACCEPT_ERROR_PAUSE = 1000;

	// Settings: set on any thread, read by the server thread. null until set, or read from the property
	// null until set or read from the tcpNoDelay property; unlike AbstractCoreServer (false) the default is true
	/** Property: SO_RCVBUF (bytes) for accepted sockets, 0 = the OS default */
	public static final String PROPERTY_RECEIVE_BUFFER_SIZE = "receiveBufferSize";
	/** Property: SO_SNDBUF (bytes) for accepted sockets, 0 = the OS default */
	public static final String PROPERTY_SEND_BUFFER_SIZE = "sendBufferSize";
	/** Property: the number of reactor (selector) threads */
	public static final String PROPERTY_REACTOR_COUNT = "reactorCount";
	/** Property: the starting size (bytes) of a connection's input buffer */
	public static final String PROPERTY_INITIAL_INPUT_BUFFER = "initialInputBuffer";
	/** Property: the largest size (bytes) of a connection's input buffer; it must hold the largest frame */
	public static final String PROPERTY_MAX_INPUT_BUFFER = "maxInputBuffer";
	//  For each setting below: null until set, or until read from its property the first time it's needed
	private volatile Integer receiveBufferSize;
	private volatile Integer sendBufferSize;
	//  setServerChannel: a channel bound by the caller, for the next start
	private volatile ServerSocketChannel boundChannel;
	/** Property: the most time (ms) a frame may take to arrive once it has started, 0 = no limit */
	public static final String PROPERTY_FRAME_TIMEOUT = "frameTimeout";
	private volatile long frameTimeout = -1;
	/** Property: how long (ms) a connection waits for the peer's TLS close_notify after {@link INioConnection#stopTls()} */
	public static final String PROPERTY_TLS_SHUTDOWN_TIMEOUT = "tlsShutdownTimeout";
	/** The default for {@value #PROPERTY_TLS_SHUTDOWN_TIMEOUT}, in milliseconds */
	public static final long DEFAULT_TLS_SHUTDOWN_TIMEOUT = 2000;
	private volatile long tlsShutdownTimeout = -1;
	//  The client address of each connection, to give back its per-client place
	private final Map<Long, InetAddress> clientAddresses = new ConcurrentHashMap<Long, InetAddress>();
	private volatile Integer reactorCount;
	private volatile Integer initialInputBuffer;
	private volatile Integer maxInputBuffer;
	private volatile INioHandlerFactory handlerFactory;
	private volatile Supplier<IFrameDecoder> decoderFactory = RawFrameDecoder::new;
	private volatile Executor handlerExecutor;

	private final Map<Long, NioConnection> connections = new ConcurrentHashMap<Long, NioConnection>();

	private volatile Selector acceptSelector;
	// The channel of the server's own listener
	private volatile ServerSocketChannel serverChannel;
	/**
	 * Property: more ports to listen on, as groups of four values {@code name,port,address,secure}, for example
	 * {@code tls,8883,,true} (a TLS port on all addresses). The address may be empty for all of the machine's
	 * addresses. These are in addition to the server's own port.
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LISTENERS = "listeners";
	//  null until set, or until read from the property
	private volatile String listenersSetting;
	/**
	 * Property: how long (ms) to wait before an optional listener that is down (it could not open, or has failed) is
	 * opened again, 0 for never. A listener can have its own, {@code listener.<name>.retryInterval}.
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LISTENER_RETRY_INTERVAL = "listenerRetryInterval";
	/** The default for {@value #PROPERTY_LISTENER_RETRY_INTERVAL}: one minute */
	public static final long DEFAULT_LISTENER_RETRY_INTERVAL = 60000;
	private volatile long listenerRetryInterval = -1;
	//  The listeners added in code, and the ones of the current (or last) start: the server's own first
	private final List<NioListener> addedListeners = new CopyOnWriteArrayList<NioListener>();
	private volatile List<NioListener> listeners = Collections.emptyList();
	private volatile NioReactor[] reactors;
	private final AtomicInteger nextReactor = new AtomicInteger();
	// True once the provider setting has been looked at and named no registry
	// True when userRegistry was made here from the provider setting: it is closed when the server stops
	// Why the last start() failed (null if it started or is still starting)

	public NioServer() {
		this(-1);
	}

	public NioServer(int port) {
		super(port);
		
	}

	/**
	 * @param name the server's name, which is also the prefix of its properties (name.port,
	 *  name.user0 ...) unless a subclass sets another one
	 */
	public NioServer(int port, String name) {
		this(port);
		setName(name);
		if( name != null && !name.isEmpty() ) {
			setPropertyPrefix(name);
		}
	}

	public NioServer(int port, INioHandlerFactory handlerFactory) {
		this(port);
		setHandlerFactory(handlerFactory);
	}

	// ------------------------------------------------------------------ life cycle

	/**
	 * Stop accepting, close every connection and stop the reactors.
	 * Returns at once, the server thread does the work.
	 */
	@Override
	public void stop() {
		// AbstractCoreServer's stop() also closes its (unused) blocking ServerSocket
		super.stop();
		Selector s = acceptSelector;
		if( s != null ) {
			s.wakeup();
		}
	}

	@Override
	public void run() {
		if( handlerFactory == null ) {
			logError("No handler factory defined.");
			startupError = new IllegalStateException("No handler factory defined.");
			return;
		}

		try {
			open();
		} catch (IOException | RuntimeException e) {
			// e.g. port in use
			if( e instanceof ListenerOpenException ) {
				logError(e.getMessage());
			} else {
				logError("Can't open server "+getName()+" on port "+getPort(), e);
			}
			startupError = e;
			cleanup();
			// as when it stops: a registry made from the provider setting before start() isn't left open
			closeOwnUserRegistry();
			return;
		}

		started = running = true;
		logInfo("Server "+getName()+" is running on port "+getLocalPort()+".");
		for (NioListener l : listeners) {
			if( l.isOpen() && !NioListener.MAIN.equals(l.getName()) ) {
				logInfo("Listener "+l.getName()+" of server "+getName()+" is listening on "+(l.getBindAddress() == null ? "*" : l.getBindAddress().getHostAddress())
						+":"+l.getLocalPort()+(l.isSecure() ? " (TLS)" : "")+".");
			}
		}
		try {
			while( !stopping ) {
				// each listener that is paused after an accept error has its own time to start accepting again
				long now = System.currentTimeMillis();
				long soonest = 0;
				for (NioListener l : listeners) {
					long until = l.pausedUntil;
					if( until == 0 ) {
						continue;
					}
					if( until <= now ) {
						l.pausedUntil = 0;
						SelectionKey k = l.key;
						if( k != null && k.isValid() ) {
							k.interestOps(SelectionKey.OP_ACCEPT);
						}
					} else if( soonest == 0 || until < soonest ) {
						soonest = until;
					}
				}
				// an optional listener that is down is opened again when its time comes
				for (NioListener l : listeners) {
					long due = l.nextRetry;
					if( due == 0 ) {
						continue;
					}
					if( due <= now ) {
						retryListener(l);
						now = System.currentTimeMillis();
						due = l.nextRetry;
						if( due == 0 ) {
							continue;
						}
					}
					if( soonest == 0 || due < soonest ) {
						soonest = due;
					}
				}
				if( soonest != 0 ) {
					// a paused or down listener selects nothing: this waits for the pause or the retry, for stop(), or for another listener
					acceptSelector.select(Math.max(1, soonest-now));
				} else {
					acceptSelector.select();
				}
				Iterator<SelectionKey> it = acceptSelector.selectedKeys().iterator();
				while( it.hasNext() ) {
					SelectionKey key = it.next();
					it.remove();
					if( key.isValid() && key.isAcceptable() ) {
						NioListener l = (NioListener) key.attachment();
						try {
							acceptAll(l);
						} catch (IOException e) {
							if( l.isRequired() || stopping ) {
								throw e;
							}
							// an optional listener that fails is down, the others go on
							closeListener(l);
							listenerDown(l, "Listener "+l.describe()+" of server "+getName()+" has failed and is down", e);
						}
					}
				}
			}
		} catch (IOException | ClosedSelectorException e) {
			if( !stopping ) {
				logError("Error in server "+getName(), e);
			}
		} catch (RuntimeException | Error e) {
			logError("Error in server "+getName(), e);
		} finally {
			cleanup();
			closeOwnUserRegistry();
			running = false;
			logInfo("Server "+getName()+" has stopped.");
		}
	}

	/** A listener that can't be opened or has failed: names it and says why */
	private static final class ListenerOpenException extends IOException {
		private static final long serialVersionUID = 1L;

		ListenerOpenException(String message, Throwable cause) {
			super(message, cause);
		}
	}

	private void open() throws IOException {
		List<NioListener> all;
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
		acceptSelector = Selector.open();
		// The server's own listener first, then the others in the order given. A failure to open the own
		// listener, or a required one, ends the start: cleanup() closes the ones that opened, in reverse order.
		for (int i = 0; i < all.size(); i++) {
			NioListener l = all.get(i);
			if( i == 0 ) {
				openListener(l, boundChannel);
				boundChannel = null;
				serverChannel = l.channel;
				continue;
			}
			try {
				if( l.isSecure() ) {
					// as the start of a secure server checks its own port: TLS that can't be used is found now,
					// not at the first handshake
					String problem = getTlsProblem();
					if( problem != null ) {
						throw new IOException("TLS can't be used: "+problem);
					}
				}
				openListener(l, null);
			} catch (IOException | RuntimeException e) {
				closeListener(l);
				if( l.isRequired() ) {
					throw new ListenerOpenException("Can't open listener "+l.describe()+" of server "+getName()+": "+e, e);
				}
				listenerDown(l, "Can't open optional listener "+l.describe()+" of server "+getName()+", going on without it", e);
			}
		}

		int count = Math.max(1, getReactorCount());
		NioReactor[] rs = new NioReactor[count];
		reactors = rs;
		String name = getName();
		for (int i = 0; i < count; i++) {
			rs[i] = new NioReactor(name+"-reactor-"+i);
			rs[i].start();
		}
	}

	/**
	 * Open a listener's channel and watch it for connections. 
	 * @param bound a channel the caller bound (setServerChannel), null to open and bind one
	 */
	private void openListener(NioListener l, ServerSocketChannel bound) throws IOException {
		ServerSocketChannel ch = bound;
		l.pausedUntil = 0;
		if( ch != null ) {
			// Bound by the caller (setServerChannel): its address and options are the caller's
			l.channel = ch;
			ch.configureBlocking(false);
		} else {
			ch = ServerSocketChannel.open();
			l.channel = ch;
			ch.configureBlocking(false);
			// set before binding so a restart doesn't fail while the old port is in TIME_WAIT
			ch.setOption(StandardSocketOptions.SO_REUSEADDR, isReuseAddress());
			int rcvbuf = getReceiveBufferSize();
			if( rcvbuf > 0 ) {
				// set before binding so it applies to the window of accepted sockets
				ch.setOption(StandardSocketOptions.SO_RCVBUF, rcvbuf);
			}
			ch.bind(new InetSocketAddress(l.getBindAddress(), l.getPort()), getBacklog());
		}
		l.key = ch.register(acceptSelector, SelectionKey.OP_ACCEPT, l);
	}

	/**
	 * An optional listener is down. The first failure, and one that is not the same as the last, is an error in the
	 * log; the same failure again is only debug, so a port that stays down does not fill the log.
	 */
	private void listenerDown(NioListener l, String message, Throwable cause) {
		String failure = cause.getClass().getName()+": "+cause.getMessage();
		if( l.markDown(failure, System.currentTimeMillis()) ) {
			logError(message, cause);
		} else {
			logDebug(() -> message+": "+failure);
		}
	}

	/** Try to open an optional listener that is down; the accept thread calls it when its time has come */
	private void retryListener(NioListener l) {
		try {
			if( l.isSecure() ) {
				String problem = getTlsProblem();
				if( problem != null ) {
					throw new IOException("TLS can't be used: "+problem);
				}
			}
			openListener(l, null);
		} catch (IOException | RuntimeException e) {
			closeListener(l);
			listenerDown(l, "Can't open optional listener "+l.describe()+" of server "+getName()+", trying again in "
					+Durations.format(l.getRetryInterval()), e);
			return;
		}
		long was = l.markUp(System.currentTimeMillis());
		logInfo("Listener "+l.getName()+" of server "+getName()+" is listening on "+(l.getBindAddress() == null ? "*" : l.getBindAddress().getHostAddress())
				+":"+l.getLocalPort()+(l.isSecure() ? " (TLS)" : "")+" again, it was down for "+Durations.format(was)+".");
	}

	/** Close a listener's channel, the accepting of it stops */
	private void closeListener(NioListener l) {
		ServerSocketChannel ch = l.channel;
		l.channel = null;
		SelectionKey k = l.key;
		l.key = null;
		if( k != null ) {
			k.cancel();
		}
		IoUtils.closeQuietly(ch);
	}

	private void cleanup() {
		ServerSocketChannel ch = serverChannel;
		serverChannel = null;
		// the listeners close in the reverse of the order they opened, the server's own last
		List<NioListener> all = listeners;
		for (int i = all.size()-1; i >= 0; i--) {
			closeListener(all.get(i));
		}
		IoUtils.closeQuietly(ch);
		Selector s = acceptSelector;
		acceptSelector = null;
		IoUtils.closeQuietly(s);
		for (NioConnection conn : new ArrayList<NioConnection>(connections.values())) {
			conn.close();
		}
		connections.clear();
		NioReactor[] rs = reactors;
		reactors = null;
		if( rs != null ) {
			for (NioReactor r : rs) {
				if( r != null ) {
					r.stop();
				}
			}
			for (NioReactor r : rs) {
				try {
					if( r != null ) {
						r.join(5000);
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
	}

	/**
	 * Accept every waiting connection of a listener. An accept that fails while the listener's channel is
	 * still open (too many open files...) pauses accepting on it for {@link #ACCEPT_ERROR_PAUSE} ms, as the
	 * framework's Server logs it and goes on; only a closed channel ends the listener.
	 *
	 * @throws IOException if the listener's channel is closed
	 */
	private void acceptAll(NioListener l) throws IOException {
		ServerSocketChannel ch = l.channel;
		while( ch != null && !stopping ) {
			SocketChannel sc;
			try {
				sc = accept(ch);
			} catch (IOException e) {
				if( e instanceof ClosedChannelException || !ch.isOpen() ) {
					throw e;
				}
				logError("Can't accept a connection in server "+getName()+(NioListener.MAIN.equals(l.getName()) ? "" : ", listener "+l.getName())
						+", not accepting for "+ACCEPT_ERROR_PAUSE+" ms", e);
				l.pausedUntil = System.currentTimeMillis()+ACCEPT_ERROR_PAUSE;
				SelectionKey k = l.key;
				if( k != null ) {
					k.interestOps(0);
				}
				return;
			}
			if( sc == null ) {
				return;
			}
			handleNewConnection(sc, l);
		}
	}

	/** The accept itself, separate so a test can make it fail */
	SocketChannel accept(ServerSocketChannel ch) throws IOException {
		return ch.accept();
	}

	/**
	 * Hand a newly accepted channel to a reactor. Runs on the accept thread so it must 
	 * not block and must never throw. If the hand off fails the channel is closed.
	 */
	protected void handleNewConnection(SocketChannel sc) {
		List<NioListener> all = listeners;
		handleNewConnection(sc, all.isEmpty() ? null : all.get(0));
	}

	/**
	 * Hand a newly accepted channel to a reactor, as {@link #handleNewConnection(SocketChannel)}, for a
	 * connection that came in on a listener.
	 * 
	 * @param listener the listener it came in on, null for none (the server's own settings apply)
	 */
	protected void handleNewConnection(SocketChannel sc, NioListener listener) {
		boolean acquired = false;
		boolean listenerAcquired = false;
		InetAddress acquiredFor = null;
		NioConnection conn = null;
		try {
			sc.configureBlocking(false);
			InetAddress client = sc.getRemoteAddress() instanceof InetSocketAddress
					? ((InetSocketAddress)sc.getRemoteAddress()).getAddress() : null;
			Admission admission = admit(client, sc.getRemoteAddress());
			if( admission != Admission.ADMITTED ) {
				if( admission == Admission.BUSY || admission == Admission.BANNED ) {
					rejectBusy(sc);
				}
				IoUtils.closeQuietly(sc);
				return;
			}
			acquired = true;
			acquiredFor = client;
			if( listener != null ) {
				if( !listener.tryAcquire() ) {
					logInfo("Rejecting connection from "+sc.getRemoteAddress()+", listener "+listener.getName()+" has "+listener.getConnectionCount()
							+" connections (max="+listener.getMaxConnections()+")");
					releaseConnection(client);
					rejectBusy(sc);
					IoUtils.closeQuietly(sc);
					return;
				}
				listenerAcquired = true;
			}
			sc.setOption(StandardSocketOptions.TCP_NODELAY, isTcpNoDelay());
			sc.setOption(StandardSocketOptions.SO_KEEPALIVE, isKeepAlive());
			int sndbuf = getSendBufferSize();
			if( sndbuf > 0 ) {
				sc.setOption(StandardSocketOptions.SO_SNDBUF, sndbuf);
			}

			NioReactor reactor = nextReactor();
			INioHandler handler = handlerFactory.getHandler();
			if( handler == null ) {
				throw new IllegalStateException("The handler factory returned null");
			}
			conn = new NioConnection(sc, reactor, this, handler, decoderFactory.get(), 
					handlerExecutor, getInitialInputBuffer(), getMaxInputBuffer(), getMaxIdleTime(), this::createSSLEngine,
					listener != null && !NioListener.MAIN.equals(listener.getName()) ? listener.isSecure() : isSecure());
			conn.setListener(listener);
			conn.setFrameTimeout(getFrameTimeout());
			if( client != null ) {
				clientAddresses.put(conn.getId(), client);
			}
			connections.put(conn.getId(), conn);
			NioConnection accepted = conn;
			logDebug(() -> "Accepted "+accepted);
			try (LogContext.Scope scope = LogContext.enter(conn.getSessionId())) {
				logInfo(SessionLog.connected(sc.getRemoteAddress()));
			}
			reactor.register(conn, true);
			startLoginTimer(conn, reactor);
		} catch (Exception e) {
			logError("Can't start connection for "+sc, e);
			if( conn != null ) {
				// releases the connection through connectionClosed()
				conn.close();
			} else {
				if( acquired ) {
					releaseConnection(acquiredFor);
				}
				if( listenerAcquired ) {
					listener.release();
				}
				IoUtils.closeQuietly(sc);
			}
		}
	}

	/**
	 * Make the SSLEngine for a connection, from the server's SSLContext. Override to change 
	 * the protocols, cipher suites or client certificate settings.
	 * 
	 * @throws IOException if the SSLContext can't be created (no key store...)
	 */
	protected SSLEngine createSSLEngine(INioConnection connection) throws IOException {
		return TlsLayer.serverEngine(getSSLContext(), isNeedClientAuth());
	}

	/**
	 * Called when max clients has been reached, the channel is closed by the caller.
	 * The busy message is sent with one non-blocking write (it fits an empty socket buffer).
	 */
	protected void rejectBusy(SocketChannel sc) {
		byte[] reply = busyReply();
		if( reply != null ) {
			try {
				sc.write(ByteBuffer.wrap(reply));
			} catch (IOException e) {
				// Ignore, we're closing it anyway
			}
		}
	}

	private NioReactor nextReactor() {
		NioReactor[] rs = reactors;
		if( rs == null ) {
			throw new IllegalStateException("Server "+getName()+" is not running");
		}
		return rs[Math.floorMod(nextReactor.getAndIncrement(), rs.length)];
	}

	/**
	 * Called by a connection as it closes (once per connection).
	 */
	@Override
	public void connectionClosed(Object connectionObject) {
		if( connectionObject instanceof NioConnection ) {
			NioConnection conn = (NioConnection) connectionObject;
			if( connections.remove(conn.getId(), conn) ) {
				releaseConnection(clientAddresses.remove(conn.getId()));
				NioListener l = conn.getListener();
				if( l != null ) {
					l.release();
				}
			}
		}
	}

	/**
	 * A session is over: its connection is closed (a connection already closed finds nothing here, and
	 * closing one a second time does nothing), and {@link #connectionClosed(Object)} gives back what
	 * the server held for it.
	 */
	@Override
	public void sessionClosed(us.bringardner.parley.net.server.SessionState session) {
		String id = session == null ? null : session.getId();
		if( id == null ) {
			return;
		}
		for (NioConnection conn : connections.values()) {
			if( id.equals(conn.getSessionId()) ) {
				conn.close();
				return;
			}
		}
	}

	// ------------------------------------------------------------------ properties

	/**
	 * Serve connections from a channel that is already bound, instead of opening one on
	 * port / bindAddress at start: e.g. when the caller has to know the port before the
	 * server runs, or was handed the channel (an inherited channel). The server owns it
	 * from then on and closes it when it stops. Used by the next start only.
	 * @param channel a bound ServerSocketChannel
	 */
	public void setServerChannel(ServerSocketChannel channel) {
		boundChannel = channel;
	}

	/**
	 * @return the port the server is listening on (useful when the port was 0), or -1 if not bound.
	 */
	public int getLocalPort() {
		ServerSocketChannel ch = serverChannel;
		if( ch != null ) {
			try {
				SocketAddress addr = ch.getLocalAddress();
				if( addr instanceof InetSocketAddress ) {
					return ((InetSocketAddress) addr).getPort();
				}
			} catch (IOException e) {
				// closed
			}
		}
		return -1;
	}

	/**
	 * Add a port to listen on, in addition to the server's own. It starts with the server, after the ones
	 * added before it (the server's own port starts first). Call it before the server starts; the
	 * {@value #PROPERTY_LISTENERS} setting adds listeners the same way, after the ones added here.
	 *
	 * @param name the listener's name, which is also its settings' name ({@code <prefix>.listener.<name>.maxConnections})
	 *  and what a connection asks for to know which listener it came in on. Letters, digits, {@code -} and {@code _},
	 *  not {@value NioListener#MAIN}, unique in this server.
	 * @param port the port, 0 for any free port
	 * @param bindAddress the address to listen on, null for all of the machine's addresses
	 * @param secure true if its connections use TLS from the first byte; the server's key store settings are used
	 * @return the listener, to be set optional or limited before the server starts
	 * @throws IllegalArgumentException if the name or the port can't be used
	 * @throws IllegalStateException if the server is running
	 * @since 2.0.1
	 */
	public NioListener addListener(String name, int port, InetAddress bindAddress, boolean secure) {
		if( isRunning() ) {
			throw new IllegalStateException("Add listeners before the server starts");
		}
		checkListenerName(name);
		checkListenerPort(name, port);
		for (NioListener l : addedListeners) {
			if( l.getName().equals(name) ) {
				throw new IllegalArgumentException("The server already has a listener named "+name);
			}
		}
		NioListener ret = new NioListener(this, name, port, bindAddress, secure);
		addedListeners.add(ret);
		return ret;
	}

	/**
	 * @return the listeners of the current start, or of the last one, the server's own first: empty
	 *  before the server has started
	 */
	public List<NioListener> getListeners() {
		return Collections.unmodifiableList(listeners);
	}

	/**
	 * What each listener is now: the name, the address and port it is bound to, whether it is TLS, whether it is
	 * open, and its connections. The server's own listener is first.
	 */
	@Override
	public List<ListenerInfo> getListenerInfo() {
		List<ListenerInfo> ret = new ArrayList<ListenerInfo>();
		for (NioListener l : listeners) {
			ret.add(l.getInfo());
		}
		return ret;
	}

	/**
	 * @return how long (ms) to wait before an optional listener that is down is opened again, 0 for never: the value
	 *  set, else the {@value #PROPERTY_LISTENER_RETRY_INTERVAL} property, else {@value #DEFAULT_LISTENER_RETRY_INTERVAL}.
	 *  A listener can have its own ({@link NioListener#getRetryInterval()}).
	 */
	public long getListenerRetryInterval() {
		if( listenerRetryInterval < 0 ) {
			listenerRetryInterval = Math.max(0, getDuration(propertyName(PROPERTY_LISTENER_RETRY_INTERVAL), DEFAULT_LISTENER_RETRY_INTERVAL));
		}
		return listenerRetryInterval;
	}

	/** @param milliSeconds see {@link #getListenerRetryInterval()}; applies to the next failure */
	public void setListenerRetryInterval(long milliSeconds) {
		this.listenerRetryInterval = Math.max(0, milliSeconds);
	}

	/**
	 * @return the {@value #PROPERTY_LISTENERS} setting: the value set, else the property, else empty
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

	/**
	 * @param setting the listeners in addition to the server's own port, in place of the property: groups of
	 *  {@code name,port,address,secure}, for example {@code tls,8883,,true}; empty for none. Applies from the next start.
	 * @throws IllegalArgumentException if it can't be used
	 */
	public void setListenersSetting(String setting) {
		String value = setting == null ? "" : setting.trim();
		parseListeners(value, new HashSet<String>());
		this.listenersSetting = value;
	}

	private static void checkListenerName(String name) {
		if( name == null || !name.matches("[A-Za-z0-9_-]+") ) {
			throw new IllegalArgumentException("A listener's name is letters, digits, - and _, not '"+name+"'");
		}
		if( NioListener.MAIN.equals(name) ) {
			throw new IllegalArgumentException("'"+NioListener.MAIN+"' is the name of the server's own listener");
		}
	}

	private static void checkListenerPort(String name, int port) {
		if( port < 0 || port > 65535 ) {
			throw new IllegalArgumentException("Listener "+name+": the port "+port+" is not 0 to 65535");
		}
	}

	/**
	 * The listeners of a start: the server's own, the ones added in code, then the ones of the setting.
	 * Their own settings (optional, maxConnections) are read from the properties unless set in code.
	 */
	private List<NioListener> buildListeners() {
		List<NioListener> ret = new ArrayList<NioListener>();
		ret.add(new NioListener(this, NioListener.MAIN, getPort(), getBindAddr(), isSecure()));
		Set<String> names = new HashSet<String>();
		names.add(NioListener.MAIN);
		for (NioListener l : addedListeners) {
			names.add(l.getName());
			ret.add(l);
		}
		ret.addAll(parseListeners(getListenersSetting(), names));
		return ret;
	}

	/**
	 * @param names the names in use, each new one is added
	 * @throws IllegalArgumentException if the text isn't groups of name,port,address,secure with unique names
	 */
	private List<NioListener> parseListeners(String text, Set<String> names) {
		List<NioListener> ret = new ArrayList<NioListener>();
		if( text == null || text.trim().isEmpty() ) {
			return ret;
		}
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
				} catch (java.net.UnknownHostException e) {
					throw new IllegalArgumentException(where+": the address '"+address+"' is not known");
				}
			}
			String secure = f[i+3].trim();
			if( !secure.equalsIgnoreCase("true") && !secure.equalsIgnoreCase("false") ) {
				throw new IllegalArgumentException(where+": secure is true or false, not '"+secure+"'");
			}
			ret.add(new NioListener(this, name, port, bind, Boolean.parseBoolean(secure)));
		}
		return ret;
	}

	/** The listeners setting is checked with the others */
	@Override
	public List<SettingProblem> validateSettings(Map<String, String> values) {
		List<SettingProblem> ret = super.validateSettings(values);
		String text = values.get(propertyName(PROPERTY_LISTENERS));
		if( text != null && !text.trim().isEmpty() ) {
			try {
				parseListeners(text, new HashSet<String>(Collections.singleton(NioListener.MAIN)));
			} catch (IllegalArgumentException e) {
				ret.add(new SettingProblem(propertyName(PROPERTY_LISTENERS), e.getMessage()));
			}
		}
		return ret;
	}

	/**
	 * @return the open connections (a read only view)
	 */
	public Collection<INioConnection> getConnections() {
		return Collections.unmodifiableCollection(connections.values());
	}

	@Override
	public int getConnectionCount() {
		return connections.size();
	}

	@Override
	public java.util.List<us.bringardner.parley.net.server.ParleyConnection> getConnectionList() {
		java.util.List<us.bringardner.parley.net.server.ParleyConnection> ret = new java.util.ArrayList<>();
		for (NioConnection c : connections.values()) {
			us.bringardner.parley.iam.ParleyPrincipal p = c.getPrincipal();
			ret.add(new us.bringardner.parley.net.server.ParleyConnection(
					us.bringardner.parley.net.server.ParleyConnection.address(c.getRemoteAddress()), p == null ? null : p.getName(), c.isSecure()));
		}
		return ret;
	}

	/**
	 * @return SO_RCVBUF (bytes) for accepted sockets, 0 = the OS default: the value set, else the
	 * {@value #PROPERTY_RECEIVE_BUFFER_SIZE} property, else 0
	 */
	public int getReceiveBufferSize() {
		Integer ret = receiveBufferSize;
		if( ret == null ) {
			ret = Math.max(0, getIntProperty(propertyName(PROPERTY_RECEIVE_BUFFER_SIZE), 0));
			receiveBufferSize = ret;
		}
		return ret;
	}

	/**
	 * SO_RCVBUF for accepted sockets, 0 = OS default, in place of the property. Applies from the next start.
	 */
	public void setReceiveBufferSize(int receiveBufferSize) {
		this.receiveBufferSize = receiveBufferSize;
	}

	/**
	 * @return SO_SNDBUF (bytes) for accepted sockets, 0 = the OS default: the value set, else the
	 * {@value #PROPERTY_SEND_BUFFER_SIZE} property, else 0
	 */
	public int getSendBufferSize() {
		Integer ret = sendBufferSize;
		if( ret == null ) {
			ret = Math.max(0, getIntProperty(propertyName(PROPERTY_SEND_BUFFER_SIZE), 0));
			sendBufferSize = ret;
		}
		return ret;
	}

	/**
	 * SO_SNDBUF for accepted sockets, 0 = OS default, in place of the property.
	 */
	public void setSendBufferSize(int sendBufferSize) {
		this.sendBufferSize = sendBufferSize;
	}

	/**
	 * @return the most time (ms) a frame may take to arrive once its first byte is here, 0 for
	 *  no limit: the value set, else the {@value #PROPERTY_FRAME_TIMEOUT} property (read the first
	 *  time it's needed), else 0. A peer that trickles a frame one byte at a time is never idle;
	 *  this closes it.
	 */
	public long getFrameTimeout() {
		if( frameTimeout < 0 ) {
			frameTimeout = Math.max(0, getDuration(propertyName(PROPERTY_FRAME_TIMEOUT), 0));
		}
		return frameTimeout;
	}

	/**
	 * @return the most time (ms) a connection waits for the peer's close_notify after
	 *  {@link INioConnection#stopTls()}, before it goes on in clear text without it: the value set,
	 *  else the {@value #PROPERTY_TLS_SHUTDOWN_TIMEOUT} property, else {@value #DEFAULT_TLS_SHUTDOWN_TIMEOUT}
	 */
	public long getTlsShutdownTimeout() {
		if( tlsShutdownTimeout < 0 ) {
			tlsShutdownTimeout = Math.max(0, getDuration(propertyName(PROPERTY_TLS_SHUTDOWN_TIMEOUT), DEFAULT_TLS_SHUTDOWN_TIMEOUT));
		}
		return tlsShutdownTimeout;
	}

	/** @param milliSeconds see {@link #getTlsShutdownTimeout()}; 0 does not wait */
	public void setTlsShutdownTimeout(long milliSeconds) {
		tlsShutdownTimeout = Math.max(0, milliSeconds);
	}

	/** @param milliSeconds see {@link #getFrameTimeout()}; applies to connections accepted after this */
	public void setFrameTimeout(long milliSeconds) {
		frameTimeout = Math.max(0, milliSeconds);
	}

	/**
	 * @return the number of reactor (selector) threads: the value set, else the
	 * {@value #PROPERTY_REACTOR_COUNT} property, else {@link #DEFAULT_REACTOR_COUNT}
	 * (the processors, 1 to 4)
	 */
	public int getReactorCount() {
		Integer ret = reactorCount;
		if( ret == null ) {
			ret = getIntProperty(propertyName(PROPERTY_REACTOR_COUNT), DEFAULT_REACTOR_COUNT);
			if( ret < 1 ) {
				logError("Invalid "+propertyName(PROPERTY_REACTOR_COUNT)+" "+ret+", using "+DEFAULT_REACTOR_COUNT);
				ret = DEFAULT_REACTOR_COUNT;
			}
			reactorCount = ret;
		}
		return ret;
	}

	/**
	 * @param reactorCount number of selector threads, in place of the property; applies from the next start
	 */
	public void setReactorCount(int reactorCount) {
		this.reactorCount = reactorCount;
	}

	/**
	 * @return the starting size (bytes) of a connection's input buffer: the value set, else the
	 * {@value #PROPERTY_INITIAL_INPUT_BUFFER} property, else NioConnection's default
	 */
	public int getInitialInputBuffer() {
		Integer ret = initialInputBuffer;
		if( ret == null ) {
			ret = getIntProperty(propertyName(PROPERTY_INITIAL_INPUT_BUFFER), NioConnection.DEFAULT_INITIAL_INPUT_BUFFER);
			initialInputBuffer = ret;
		}
		return ret;
	}

	/**
	 * @param size the starting size of a connection's input buffer, in place of the property;
	 * applies to new connections
	 */
	public void setInitialInputBuffer(int size) {
		this.initialInputBuffer = size;
	}

	/**
	 * @return the largest size (bytes) of a connection's input buffer, which must hold the largest
	 * frame: the value set, else the {@value #PROPERTY_MAX_INPUT_BUFFER} property, else
	 * NioConnection's default
	 */
	public int getMaxInputBuffer() {
		Integer ret = maxInputBuffer;
		if( ret == null ) {
			ret = getIntProperty(propertyName(PROPERTY_MAX_INPUT_BUFFER), NioConnection.DEFAULT_MAX_INPUT_BUFFER);
			maxInputBuffer = ret;
		}
		return ret;
	}

	/**
	 * @param size the largest input buffer of a connection, in place of the property; it must
	 * hold the largest frame. Applies to new connections.
	 */
	public void setMaxInputBuffer(int size) {
		this.maxInputBuffer = size;
	}

	public INioHandlerFactory getHandlerFactory() {
		return handlerFactory;
	}

	public void setHandlerFactory(INioHandlerFactory handlerFactory) {
		this.handlerFactory = handlerFactory;
	}

	public Supplier<IFrameDecoder> getDecoderFactory() {
		return decoderFactory;
	}

	/**
	 * With a loginTimeLimit, close the connection if nobody has logged in (it has no
	 * principal) by then, unless it waived the limit. Runs on the connection's reactor, so no thread waits.
	 * The timer holds only the connection's ID: a connection that closes sooner isn't kept
	 * in memory until the limit is up.
	 */
	private void startLoginTimer(NioConnection connection, NioReactor reactor) {
		int limit = getLoginTimeLimit();
		if( limit <= 0 || !isLoginRequired() ) {
			return;
		}
		long id = connection.getId();
		reactor.schedule(() -> {
			// gone from connections once it has closed
			NioConnection conn = connections.get(id);
			if( conn != null && conn.isOpen() && conn.getPrincipal() == null && !conn.getSession().isLoginTimeLimitWaived() ) {
				try (LogContext.Scope scope = LogContext.enter(conn.getSessionId())) {
					logInfo("Login time limit reached, closing "+conn);
				}
				conn.setCloseReason(SessionLog.REASON_LOGIN_TIME_LIMIT);
				conn.close();
			}
		}, limit);
	}

	/**
	 * @param decoderFactory makes the decoder of each new connection (default {@link RawFrameDecoder})
	 */
	public void setDecoderFactory(Supplier<IFrameDecoder> decoderFactory) {
		this.decoderFactory = decoderFactory == null ? RawFrameDecoder::new : decoderFactory;
	}

	public Executor getHandlerExecutor() {
		return handlerExecutor;
	}

	/**
	 * @param handlerExecutor runs the handler calls of new connections (each connection's
	 * calls still one at a time, in order), null to run them on the reactor threads
	 */
	public void setHandlerExecutor(Executor handlerExecutor) {
		this.handlerExecutor = handlerExecutor;
	}

	// ------------------------------------------------------------------ users

	/** The settings of AbstractNetServer and, added here, the ones only this server has. */
	@Override
	public List<SettingDescriptor> getSettingDescriptors() {
		List<SettingDescriptor> ret = super.getSettingDescriptors();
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
		ret.add(SettingDescriptor.builder(PROPERTY_REACTOR_COUNT, SettingType.WHOLE_NUMBER)
				.section(SettingSections.SOCKETS)
				.label("Reactor threads")
				.description("How many threads wait for connections to have something to read.")
				.defaultValue(String.valueOf(DEFAULT_REACTOR_COUNT))
				.min(1)
				.advanced(true)
				.setter(value -> setReactorCount(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getReactorCount()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LISTENERS, SettingType.TEXT)
				.section(SettingSections.PORTS)
				.label("More ports")
				.description("Ports to listen on besides the server's own, as groups of name,port,address,secure with no spaces, "
						+"for example tls,8883,,true for a TLS port on every address. An empty address is all of the machine's addresses. "
						+"Each listener's maxConnections and optional can be set as listener.<name>.maxConnections and listener.<name>.optional.")
				.advanced(true)
				.sharable(false)
				.setter(value -> setListenersSetting(value))
				.getter(() -> getListenersSetting())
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
		ret.add(SettingDescriptor.builder(PROPERTY_FRAME_TIMEOUT, SettingType.TIME_SPAN)
				.section(SettingSections.TIMEOUTS)
				.label("Frame timeout")
				.description("The most time a frame may take to arrive once its first byte is here. 0 means no limit.")
				.defaultValue("0")
				.min(0)
				.advanced(true)
				.setter(value -> setFrameTimeout(Durations.parse(value)))
				.getter(() -> Durations.format(getFrameTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_TLS_SHUTDOWN_TIMEOUT, SettingType.TIME_SPAN)
				.section(SettingSections.TIMEOUTS)
				.label("TLS shutdown timeout")
				.description("How long to wait for the client's TLS close_notify after TLS is ended on a connection (FTP CCC) before going on in clear text. 0 does not wait.")
				.defaultValue(Durations.format(DEFAULT_TLS_SHUTDOWN_TIMEOUT))
				.min(0)
				.advanced(true)
				.setter(value -> setTlsShutdownTimeout(Durations.parse(value)))
				.getter(() -> Durations.format(getTlsShutdownTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_INITIAL_INPUT_BUFFER, SettingType.WHOLE_NUMBER)
				.section(SettingSections.SOCKETS)
				.label("First input buffer")
				.description("The size in bytes of a connection's input buffer when it starts.")
				.defaultValue(String.valueOf(NioConnection.DEFAULT_INITIAL_INPUT_BUFFER))
				.min(1)
				.advanced(true)
				.setter(value -> setInitialInputBuffer(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getInitialInputBuffer()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_INPUT_BUFFER, SettingType.WHOLE_NUMBER)
				.section(SettingSections.SOCKETS)
				.label("Largest input buffer")
				.description("The most bytes a connection's input buffer may grow to, which must hold the largest frame.")
				.defaultValue(String.valueOf(NioConnection.DEFAULT_MAX_INPUT_BUFFER))
				.min(1)
				.advanced(true)
				.setter(value -> setMaxInputBuffer(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getMaxInputBuffer()))
				.build());
		return ret;
	}

}
