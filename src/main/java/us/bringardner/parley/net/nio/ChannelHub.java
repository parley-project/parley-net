package us.bringardner.parley.net.nio;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.core.NamedExecutors;
import us.bringardner.parley.core.NamedThreadFactory;
import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubAdmission;
import us.bringardner.parley.core.hub.HubConnectSettings;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubDirection;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProcessorFactory;
import us.bringardner.parley.io.IoUtils;

/**
 * The hub that moves bytes over SocketChannels. It is the one place that knows about sockets, channels, selectors and
 * SSLEngines: the connections it makes are {@link ChannelConnection}s, and nothing else is handed out.
 * <p>
 * It is made from these parts: a
 * {@link NioReactor} reads and writes, {@link NioConnection} does framing-free byte moving, TLS and compression, and
 * {@link TlsLayer} makes the engines. An acceptor thread (one selector for all the hub's listeners) accepts connections.
 * Processors run on a pool of the hub's own, so a processor that blocks (reading its input stream) never holds up the
 * reactor or another connection.
 */
public class ChannelHub extends BaseObject implements Hub {

	/** How long {@link #connect} waits for the connection to be made. */
	public static final int DEFAULT_CONNECT_TIMEOUT = 30000;
	private static final int CLOSE_WAIT_SECONDS = 10;

	private final String name;
	private volatile HubOwner owner;
	private volatile HubProcessorFactory defaultFactory;
	private volatile int connectTimeout = DEFAULT_CONNECT_TIMEOUT;
	private final List<ChannelListener> listeners = new CopyOnWriteArrayList<>();
	private final Set<ChannelConnection> connections = ConcurrentHashMap.newKeySet();
	private final AtomicLong ids = new AtomicLong();
	private final AtomicBoolean closed = new AtomicBoolean();
	private final ThreadLocal<Boolean> inEvent = new ThreadLocal<>();
	private final Object closeLock = new Object();

	private NioReactor reactor;
	private Acceptor acceptor;
	private ExecutorService eventExecutor;
	private ScheduledExecutorService scheduler;

	public ChannelHub(String name, HubOwner owner) {
		this.name = name;
		this.owner = owner;
	}

	public ChannelHub(HubOwner owner) {
		this("ChannelHub", owner);
	}

	@Override
	public void setOwner(HubOwner owner) {
		this.owner = owner;
	}

	@Override
	public HubOwner getOwner() {
		return owner;
	}

	@Override
	public void setDefaultFactory(HubProcessorFactory factory) {
		this.defaultFactory = factory;
	}

	@Override
	public HubProcessorFactory getDefaultFactory() {
		return defaultFactory;
	}

	/** @param milliSeconds how long {@link #connect} waits to be connected, 0 for as long as the system allows */
	public void setConnectTimeout(int milliSeconds) {
		this.connectTimeout = Math.max(0, milliSeconds);
	}

	public int getConnectTimeout() {
		return connectTimeout;
	}

	private void checkOpen() throws IOException {
		if (closed.get()) {
			throw new IOException("Hub is closed");
		}
	}

	// ---- the threads, made when first needed

	private synchronized NioReactor reactor() throws IOException {
		checkOpen();
		if (reactor == null) {
			reactor = new NioReactor(name + "-reactor");
			reactor.start();
		}
		return reactor;
	}

	private synchronized ExecutorService events() {
		if (eventExecutor == null) {
			eventExecutor = Executors.newCachedThreadPool(
					new NamedThreadFactory(name + "-events").daemon(true).virtual(BaseThread.isVirtualDefault()));
		}
		return eventExecutor;
	}

	private synchronized ScheduledExecutorService scheduler() {
		if (scheduler == null) {
			scheduler = NamedExecutors.singleThreadScheduled(name + "-timer");
		}
		return scheduler;
	}

	private synchronized Acceptor acceptor() throws IOException {
		checkOpen();
		if (acceptor == null) {
			acceptor = new Acceptor(name + "-acceptor");
			acceptor.start();
		}
		return acceptor;
	}

	// ---- listening

	@Override
	public HubListener listen(HubListenerSettings settings) throws IOException {
		checkOpen();
		if (settings.getFactory() == null && defaultFactory == null) {
			throw new IllegalStateException("No processor factory for the listener or the hub");
		}
		if (settings.isSecure() && (owner == null || owner.getTlsProfile(null) == null)) {
			throw new IOException("A secure listener needs a TLS profile");
		}
		ServerSocketChannel ch = ServerSocketChannel.open();
		ChannelListener l;
		try {
			ch.configureBlocking(false);
			ch.setOption(StandardSocketOptions.SO_REUSEADDR, settings.isReuseAddress());
			if (settings.getReceiveBufferSize() > 0) {
				// before binding, so it applies to the window of the accepted sockets
				ch.setOption(StandardSocketOptions.SO_RCVBUF, settings.getReceiveBufferSize());
			}
			InetAddress bind = settings.getBindAddress() == null ? null : InetAddress.getByName(settings.getBindAddress());
			ch.bind(new InetSocketAddress(bind, settings.getPort()), settings.getBacklog());
			l = new ChannelListener(this, settings, ch);
		} catch (IOException | RuntimeException e) {
			IoUtils.closeQuietly(ch);
			throw e;
		}
		listeners.add(l);
		try {
			acceptor().add(l);
		} catch (IOException | RuntimeException e) {
			l.close();
			throw e;
		}
		return l;
	}

	void listenerClosed(ChannelListener l) {
		listeners.remove(l);
		Acceptor a;
		synchronized (this) {
			a = acceptor;
		}
		if (a != null) {
			a.remove(l);
		} else {
			IoUtils.closeQuietly(l.channel);
		}
	}

	/** Accepts the connections of every listener, on one selector. */
	private final class Acceptor extends BaseThread {
		private final Selector selector;
		private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
		private volatile Thread acceptThread;
		/** set when the accept thread has left its loop: it runs no task added after it has looked for the last time */
		private volatile boolean finished;

		Acceptor(String threadName) throws IOException {
			super(threadName, true);
			selector = Selector.open();
		}

		void add(ChannelListener l) throws IOException {
			try {
				l.key = l.channel.register(selector, 0);
				l.key.attach(l);
				l.key.interestOps(SelectionKey.OP_ACCEPT);
			} catch (ClosedSelectorException e) {
				throw new IOException("Hub is closed");
			}
			wakeup();
		}

		/**
		 * Close a listener's channel. A channel that is registered with a selector is not closed until the selector
		 * has dropped its key, so it is closed here, on the acceptor's thread, and the caller waits until it is: after
		 * this returns nothing can connect to the listener's port.
		 */
		void remove(ChannelListener l) {
			Runnable close = () -> {
				SelectionKey k = l.key;
				if (k != null) {
					k.cancel();
				}
				IoUtils.closeQuietly(l.channel);
				try {
					selector.selectNow();
				} catch (IOException | ClosedSelectorException e) {
					// stopping
				}
			};
			// not "is it running": a thread that has been started may be about to wait on the selector, which a
			// selectNow() here would then wait for
			if (Thread.currentThread() == acceptThread || finished) {
				close.run();
				IoUtils.closeQuietly(l.channel);
				return;
			}
			CompletableFuture<Void> done = new CompletableFuture<>();
			tasks.add(() -> {
				try {
					close.run();
				} finally {
					done.complete(null);
				}
			});
			if (finished) {
				// it finished while the task was being added, and may not have seen it
				runTasks();
			} else {
				wakeup();
			}
			try {
				done.get(CLOSE_WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (ExecutionException | java.util.concurrent.TimeoutException e) {
				IoUtils.closeQuietly(l.channel);
			}
		}

		void post(Runnable task) {
			tasks.add(task);
			wakeup();
		}

		private void runTasks() {
			Runnable t;
			while ((t = tasks.poll()) != null) {
				t.run();
			}
		}

		void wakeup() {
			try {
				selector.wakeup();
			} catch (ClosedSelectorException e) {
				// stopped
			}
		}

		@Override
		public void stop() {
			super.stop();
			wakeup();
		}

		@Override
		public void run() {
			acceptThread = Thread.currentThread();
			started = running = true;
			try {
				while (!stopping) {
					runTasks();
					selector.select();
					runTasks();
					Iterator<SelectionKey> it = selector.selectedKeys().iterator();
					while (it.hasNext()) {
						SelectionKey key = it.next();
						it.remove();
						try {
							if (key.isValid() && key.isAcceptable()) {
								acceptAll((ChannelListener) key.attachment());
							}
						} catch (CancelledKeyException e) {
							// closed meanwhile
						}
					}
				}
			} catch (IOException | ClosedSelectorException e) {
				if (!stopping) {
					logError("Acceptor of " + name + " failed", e);
				}
			} finally {
				running = false;
				finished = true;
				runTasks();
				for (SelectionKey k : new ArrayList<>(selector.keys())) {
					if (k.attachment() instanceof ChannelListener) {
						IoUtils.closeQuietly(((ChannelListener) k.attachment()).channel);
					}
				}
				IoUtils.closeQuietly(selector);
			}
		}
	}

	/** A listener whose accept failed stops accepting for a while, so a failure that repeats does not spin the acceptor */
	private void pauseAccepting(ChannelListener l, long pause) {
		SelectionKey k = l.key;
		if (pause <= 0 || k == null) {
			return;
		}
		try {
			k.interestOps(0);
			scheduler().schedule(() -> {
				Acceptor a;
				synchronized (this) {
					a = acceptor;
				}
				if (a != null) {
					a.post(() -> {
						if (k.isValid() && l.isOpen()) {
							k.interestOps(SelectionKey.OP_ACCEPT);
						}
					});
				}
			}, pause, java.util.concurrent.TimeUnit.MILLISECONDS);
		} catch (CancelledKeyException | java.util.concurrent.RejectedExecutionException e) {
			// closed meanwhile
		}
	}

	private void acceptAll(ChannelListener l) {
		for (;;) {
			SocketChannel sc = null;
			try {
				sc = l.channel.accept();
				if (sc == null) {
					return;
				}
				accepted(l, sc);
			} catch (IOException | RuntimeException e) {
				IoUtils.closeQuietly(sc);
				if (l.isOpen() && !closed.get()) {
					long pause = l.settings.getAcceptErrorPause();
					logError("Can't accept a connection on " + l + ", not accepting for " + pause + " ms", e);
					pauseAccepting(l, pause);
				}
				return;
			}
		}
	}

	/** A channel was accepted: the listener's limit, then the owner, then a connection. */
	private void accepted(ChannelListener l, SocketChannel sc) throws IOException {
		SocketAddress remote = sc.getRemoteAddress();
		String remoteHost = remote instanceof InetSocketAddress ? ((InetSocketAddress) remote).getAddress().getHostAddress()
				: String.valueOf(remote);
		int remotePort = remote instanceof InetSocketAddress ? ((InetSocketAddress) remote).getPort() : -1;
		HubOwner o = owner;

		HubAdmission answer;
		if (!l.tryReserve()) {
			answer = HubAdmission.BUSY;
		} else {
			answer = o == null ? HubAdmission.ADMITTED : o.admit(l, remoteHost, remotePort);
			if (answer == null) {
				answer = HubAdmission.NOT_ALLOWED;
			}
			if (answer != HubAdmission.ADMITTED) {
				l.release();
			}
		}
		HubProcessorFactory factory = l.factory != null ? l.factory : defaultFactory;
		if (answer == HubAdmission.ADMITTED && factory == null) {
			l.release();
			if (o != null) {
				o.admissionRevoked(l, remoteHost, remotePort);
			}
			answer = HubAdmission.NOT_ALLOWED;
		}
		if (answer != HubAdmission.ADMITTED) {
			byte[] reply = answer == HubAdmission.BUSY && o != null ? o.getBusyReply(l) : null;
			refuse(sc, reply);
			return;
		}
		ChannelConnection c = null;
		try {
			sc.configureBlocking(false);
			HubListenerSettings ls = l.settings;
			sc.setOption(StandardSocketOptions.TCP_NODELAY, ls.isTcpNoDelay());
			sc.setOption(StandardSocketOptions.SO_KEEPALIVE, ls.isKeepAlive());
			if (ls.getSendBufferSize() > 0) {
				sc.setOption(StandardSocketOptions.SO_SNDBUF, ls.getSendBufferSize());
			}
			c = new ChannelConnection(this, l, HubDirection.INBOUND, sc.getLocalAddress(), remote, null, events(),
					scheduler());
			start(c, sc, l.isSecure());
		} catch (IOException | RuntimeException e) {
			l.release();
			if (o != null) {
				o.admissionRevoked(l, remoteHost, remotePort);
			}
			if (c != null) {
				connections.remove(c);
			}
			IoUtils.closeQuietly(sc);
			throw e;
		}
		if (l.isOneShot()) {
			l.close();
		}
		c.activateWith(factory);
	}

	/** Write the reply (what fits in one write: it is a line or two) and close. */
	private void refuse(SocketChannel sc, byte[] reply) {
		try {
			if (reply != null && reply.length > 0) {
				sc.configureBlocking(false);
				sc.write(ByteBuffer.wrap(reply));
			}
		} catch (IOException e) {
			// the client is gone
		} finally {
			IoUtils.closeQuietly(sc);
		}
	}

	/** A busy connection reads up to this much at a time; a quiet one keeps {@link NioConnection#DEFAULT_INITIAL_INPUT_BUFFER}. */
	static final int MAX_READ_BUFFER = 64*1024;

	/** Make the NioConnection for a channel, register it with the reactor and remember the connection. */
	private void start(ChannelConnection c, SocketChannel sc, boolean implicitTls) throws IOException {
		if (implicitTls) {
			c.planImplicitTls();
		}
		NioConnection nio = new NioConnection(sc, reactor(), c.handler(), new RawFrameDecoder(), null,
				NioConnection.DEFAULT_INITIAL_INPUT_BUFFER, NioConnection.DEFAULT_MAX_INPUT_BUFFER, 0,
				connection -> c.createEngine(), implicitTls);
		nio.setReadGrowthLimit(MAX_READ_BUFFER);
		c.bind(nio);
		connections.add(c);
		reactor.register(nio, true);
	}

	// ---- connecting

	@Override
	public HubConnection connect(HubConnectSettings settings) throws IOException {
		String host = settings.getHost();
		int port = settings.getPort();
		boolean secure = settings.isSecure();
		HubProcessorFactory factory = settings.getFactory();
		long connectTimeoutMillis = settings.getConnectTimeout();
		checkOpen();
		HubProcessorFactory f = factory != null ? factory : defaultFactory;
		if (f == null) {
			throw new IllegalStateException("No processor factory for the connect or the hub");
		}
		if (secure && (owner == null || owner.getTlsProfile(null) == null)) {
			throw new IOException("A secure connection needs a TLS profile");
		}
		SocketChannel sc = SocketChannel.open();
		ChannelConnection c = null;
		try {
			InetSocketAddress address = new InetSocketAddress(host, port);
			if (address.isUnresolved()) {
				throw new java.net.UnknownHostException(host);
			}
			if (settings.getLocalAddress() != null || settings.getLocalPort() > 0) {
				InetAddress local = settings.getLocalAddress() == null ? null : InetAddress.getByName(settings.getLocalAddress());
				sc.bind(new InetSocketAddress(local, settings.getLocalPort()));
			}
			sc.socket().connect(address, connectTimeoutMillis > 0 ? (int) Math.min(Integer.MAX_VALUE, connectTimeoutMillis) : connectTimeout);
			sc.configureBlocking(false);
			sc.setOption(StandardSocketOptions.TCP_NODELAY, true);
			c = new ChannelConnection(this, null, HubDirection.OUTBOUND, sc.getLocalAddress(), address, host, events(),
					scheduler());
			start(c, sc, secure);
		} catch (IOException | RuntimeException e) {
			if (c != null) {
				connections.remove(c);
			}
			IoUtils.closeQuietly(sc);
			throw e;
		}
		c.activateWith(f);
		return c;
	}

	// ---- bookkeeping

	@Override
	public List<HubListener> getListeners() {
		return new ArrayList<HubListener>(listeners);
	}

	@Override
	public List<HubConnection> getConnections() {
		return new ArrayList<HubConnection>(connections);
	}

	long nextId() {
		return ids.incrementAndGet();
	}

	void enterEvent() {
		inEvent.set(Boolean.TRUE);
	}

	void leaveEvent() {
		inEvent.remove();
	}

	void connectionClosed(ChannelConnection c) {
		if (connections.remove(c) && c.getListener() instanceof ChannelListener) {
			((ChannelListener) c.getListener()).release();
		}
		synchronized (closeLock) {
			closeLock.notifyAll();
		}
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		for (ChannelListener l : new ArrayList<>(listeners)) {
			l.close();
		}
		for (ChannelConnection c : new ArrayList<>(connections)) {
			c.close();
		}
		boolean onEventThread = inEvent.get() != null;
		if (!onEventThread) {
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(CLOSE_WAIT_SECONDS);
			synchronized (closeLock) {
				while (!connections.isEmpty()) {
					long left = end - System.nanoTime();
					if (left <= 0) {
						break;
					}
					try {
						TimeUnit.NANOSECONDS.timedWait(closeLock, left);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						break;
					}
				}
			}
		}
		NioReactor r;
		Acceptor a;
		ExecutorService e;
		ScheduledExecutorService s;
		synchronized (this) {
			r = reactor;
			a = acceptor;
			e = eventExecutor;
			s = scheduler;
		}
		if (a != null) {
			a.stop();
		}
		if (r != null) {
			r.stop();
		}
		if (s != null) {
			s.shutdownNow();
		}
		if (e != null) {
			e.shutdown();
		}
		if (!onEventThread) {
			try {
				if (a != null) {
					a.join(TimeUnit.SECONDS.toMillis(CLOSE_WAIT_SECONDS));
				}
				if (r != null) {
					r.join(TimeUnit.SECONDS.toMillis(CLOSE_WAIT_SECONDS));
				}
				if (e != null) {
					e.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
				}
				if (s != null) {
					s.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
				}
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
	}
}
