/**
 * Copyright 1998-2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 *	@author Tony Bringardner
 */
package us.bringardner.parley.net.nio;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLContext;

import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.net.server.ListenerInfo;

/**
 * One port a {@link NioServer} accepts connections on. A listener only accepts connections and hands
 * them to the server, which has the handler, the limits, the login bans and the registry that every
 * listener shares. Every server has the listener {@value #MAIN}, which is the server's own port, bind
 * address and secure flag; more are added with {@link NioServer#addListener} or the server's
 * {@code listeners} setting.
 * <p>
 * It is a {@link SecureBaseObject}, so {@link #isSecure()} says whether its connections use TLS from the
 * first byte. The key store and the other TLS settings are the server's: every secure listener shares
 * them, so {@link #getSSLContext()} is the server's.
 * <p>
 * The settings of a listener are read from the server's properties, by the listener's name:
 * {@code <prefix>.listener.<name>.maxConnections} (the most connections it may have at once, 0 = only the
 * server's limit), {@code <prefix>.listener.<name>.optional} (true if the server may run without it
 * when it can't be opened) and {@code <prefix>.listener.<name>.retryInterval} (how long an optional listener
 * that is down waits before it is opened again, see {@link NioServer#getListenerRetryInterval()}).
 * A value set in code wins.
 *
 * @author Tony Bringardner
 */
public class NioListener extends SecureBaseObject {

	/** The name of the server's own listener, which is always required */
	public static final String MAIN = "main";

	private final NioServer server;
	private final String name;
	private volatile int port;
	private volatile InetAddress bindAddress;
	//  null until set, or until read from the listener.<name>.optional property
	private volatile Boolean required;
	//  null until set, or until read from the listener.<name>.maxConnections property
	private volatile Integer maxConnections;
	//  null until set, or until read from the listener.<name>.retryInterval property, else the server's
	private volatile Long retryInterval;
	private final AtomicInteger connectionCount = new AtomicInteger();

	//  The server's accept thread and start()/stop() use these
	volatile ServerSocketChannel channel;
	volatile SelectionKey key;
	volatile long pausedUntil;
	//  Down (an optional listener that could not open or has failed): since when (0 = not down), when to try again
	//  (0 = never), and what the failure was, so the same failure is not logged as an error again
	volatile long downSince;
	volatile long nextRetry;
	private volatile String lastFailure;

	NioListener(NioServer server, String name, int port, InetAddress bindAddress, boolean secure) {
		this.server = server;
		this.name = name;
		this.port = port;
		this.bindAddress = bindAddress;
		setSecure(secure);
	}

	/** @return the name, unique in its server */
	public String getName() {
		return name;
	}

	/** @return the port to listen on, 0 for any free port */
	public int getPort() {
		return port;
	}

	/** @return the address to listen on, null for all of the machine's addresses */
	public InetAddress getBindAddress() {
		return bindAddress;
	}

	/**
	 * @return true if the server can't run without this listener: when it can't be opened the server doesn't
	 *  start, and when it fails later the server stops. The server's own listener is always required.
	 */
	public boolean isRequired() {
		if( MAIN.equals(name) ) {
			return true;
		}
		Boolean ret = required;
		if( ret == null ) {
			ret = !server.getBooleanProperty(server.propertyName("listener."+name+".optional"), false);
			required = ret;
		}
		return ret;
	}

	/**
	 * @param required false to let the server run without this listener when it can't be opened; applies
	 *  from the next start. Ignored by the server's own listener.
	 */
	public void setRequired(boolean required) {
		this.required = required;
	}

	/** @return the most connections this listener may have at once, 0 for only the server's limit */
	public int getMaxConnections() {
		Integer ret = maxConnections;
		if( ret == null ) {
			ret = Math.max(0, server.getIntProperty(server.propertyName("listener."+name+".maxConnections"), 0));
			maxConnections = ret;
		}
		return ret;
	}

	/** @param max see {@link #getMaxConnections()}; applies to new connections */
	public void setMaxConnections(int max) {
		this.maxConnections = Math.max(0, max);
	}

	/**
	 * @return how long (ms) to wait before an optional listener that is down is opened again, 0 for never: the value
	 *  set, else the {@code listener.<name>.retryInterval} property, else the server's
	 *  {@link NioServer#getListenerRetryInterval()}
	 */
	public long getRetryInterval() {
		Long ret = retryInterval;
		if( ret == null ) {
			long v = server.getDuration(server.propertyName("listener."+name+".retryInterval"), -1);
			return v >= 0 ? v : server.getListenerRetryInterval();
		}
		return ret;
	}

	/** @param milliSeconds see {@link #getRetryInterval()}; 0 never opens it again. Applies from the next failure. */
	public void setRetryInterval(long milliSeconds) {
		this.retryInterval = Math.max(0, milliSeconds);
	}

	/** @return the open connections that came in on this listener */
	public int getConnectionCount() {
		return connectionCount.get();
	}

	/** @return true while the listener accepts connections */
	public boolean isOpen() {
		ServerSocketChannel ch = channel;
		return ch != null && ch.isOpen();
	}

	/** @return the port it is bound to (useful when the port was 0), or -1 if it is not open */
	public int getLocalPort() {
		SocketAddress addr = localSocketAddress();
		return addr instanceof InetSocketAddress ? ((InetSocketAddress) addr).getPort() : -1;
	}

	/** @return the address it is bound to (the wildcard address when none was given), or null if it is not open */
	public InetAddress getLocalAddress() {
		SocketAddress addr = localSocketAddress();
		return addr instanceof InetSocketAddress ? ((InetSocketAddress) addr).getAddress() : null;
	}

	private SocketAddress localSocketAddress() {
		ServerSocketChannel ch = channel;
		if( ch != null ) {
			try {
				return ch.getLocalAddress();
			} catch (IOException e) {
				// closed
			}
		}
		return null;
	}

	/** The TLS settings are the server's, which every secure listener shares */
	@Override
	public SSLContext getSSLContext() throws IOException {
		return server.getSSLContext();
	}

	/** @return a copy of what this listener is now, for a server that reports its listeners */
	public ListenerInfo getInfo() {
		InetAddress addr = getLocalAddress();
		String address = bindAddress == null ? "*" : (addr != null ? addr.getHostAddress() : bindAddress.getHostAddress());
		int local = getLocalPort();
		return new ListenerInfo(name, address, local >= 0 ? local : port, isSecure(), isOpen(), getMaxConnections(), getConnectionCount());
	}

	/**
	 * The listener is down: it could not be opened, or has failed. 
	 * @param failure what went wrong, in words that are the same for the same failure
	 * @param now the time
	 * @return true if this failure is new (the first, or not the same as the last), so it is worth an error in the log
	 */
	boolean markDown(String failure, long now) {
		if( downSince == 0 ) {
			downSince = now;
		}
		boolean isNew = !failure.equals(lastFailure);
		lastFailure = failure;
		long interval = getRetryInterval();
		nextRetry = interval > 0 ? now+interval : 0;
		return isNew;
	}

	/** The listener is open again: @return how long (ms) it was down */
	long markUp(long now) {
		long was = downSince == 0 ? 0 : now-downSince;
		downSince = 0;
		nextRetry = 0;
		lastFailure = null;
		return was;
	}

	/** Reserve a place, false if the listener has its most connections */
	boolean tryAcquire() {
		int max = getMaxConnections();
		while( true ) {
			int now = connectionCount.get();
			if( max > 0 && now >= max ) {
				return false;
			}
			if( connectionCount.compareAndSet(now, now+1) ) {
				return true;
			}
		}
	}

	/** Give back a place reserved by {@link #tryAcquire()} */
	void release() {
		connectionCount.updateAndGet(n -> Math.max(0, n-1));
	}

	/** @return a short description for the log: name, address and port */
	String describe() {
		return name+" (address "+(bindAddress == null ? "*" : bindAddress.getHostAddress())+", port "+port+(isSecure() ? ", TLS" : "")+")";
	}

	@Override
	public String toString() {
		return "NioListener "+describe();
	}
}
