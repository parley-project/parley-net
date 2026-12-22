package us.bringardner.parley.net.server;

import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicReference;

import us.bringardner.parley.core.hub.HubListener;

/**
 * A port a {@link ParleyServer} listens on: what the server was told to open (name, port, address, TLS, limit,
 * whether the server can run without it, whether logins on it need TLS) and, while it is open, the hub's listener for it.
 * The settings are read like {@link us.bringardner.parley.net.nio.NioListener}'s: a value set in code, else the
 * property {@code listener.<name>.optional}, {@code .maxConnections}, {@code .retryInterval} or {@code .requireTls}.
 */
public class ParleyListener {

	/** The name of the server's own listener */
	public static final String MAIN = "main";

	private final ParleyServer server;
	private final String name;
	private final int port;
	private final InetAddress bindAddress;
	private final boolean secure;

	private volatile Boolean required;
	private volatile Integer maxConnections;
	private volatile Long retryInterval;
	// null: the server's setting
	private volatile Boolean requireTls;

	private final AtomicReference<HubListener> hubListener = new AtomicReference<HubListener>();

	// Down (an optional listener that could not open or has failed): since when (0 = not down), and what the
	// failure was, so the same failure is not logged as an error again
	volatile long downSince;
	private volatile String lastFailure;

	ParleyListener(ParleyServer server, String name, int port, InetAddress bindAddress, boolean secure) {
		this.server = server;
		this.name = name;
		this.port = port;
		this.bindAddress = bindAddress;
		this.secure = secure;
	}

	public String getName() {
		return name;
	}

	/** @return the port it was told to open, 0 for any free port */
	public int getPort() {
		return port;
	}

	/** @return the address it is bound to, null for all of the machine's addresses */
	public InetAddress getBindAddress() {
		return bindAddress;
	}

	/** @return true if connections to it are TLS from the first byte */
	public boolean isSecure() {
		return secure;
	}

	/** @return true if the server can not run without it (the server's own listener always is) */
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

	public void setRequired(boolean required) {
		this.required = required;
	}

	/** @return the most connections it accepts at once, 0 = no limit */
	public int getMaxConnections() {
		Integer ret = maxConnections;
		if( ret == null ) {
			ret = Math.max(0, server.getIntProperty(server.propertyName("listener."+name+".maxConnections"), 0));
			maxConnections = ret;
		}
		return ret;
	}

	public void setMaxConnections(int max) {
		this.maxConnections = Math.max(0, max);
	}

	/** @return how long to wait before opening it again after it failed, 0 = never; the server's when not set for this one */
	public long getRetryInterval() {
		Long ret = retryInterval;
		if( ret == null ) {
			long v = server.getDuration(server.propertyName("listener."+name+".retryInterval"), -1);
			return v >= 0 ? v : server.getListenerRetryInterval();
		}
		return ret;
	}

	public void setRetryInterval(long milliSeconds) {
		this.retryInterval = Math.max(0, milliSeconds);
	}

	/**
	 * @return true if logins must be refused on a connection to this port that is not using TLS: the value set in
	 * code, else the property {@code listener.<name>.requireTls}, else the server's {@code requireTls}. The server's
	 * own listener always has the server's.
	 */
	public boolean isRequireTls() {
		Boolean ret = requireTls;
		if( ret == null && !MAIN.equals(name) ) {
			String value = server.getProperty(server.propertyName("listener."+name+".requireTls"));
			if( value != null && !value.trim().isEmpty() ) {
				ret = Boolean.parseBoolean(value.trim());
			}
		}
		return ret == null ? server.isRequireTls() : ret.booleanValue();
	}

	/** Say whether this port needs TLS for logins, whatever the server's setting is; not for the server's own listener. */
	public void setRequireTls(boolean requireTls) {
		if( MAIN.equals(name) ) {
			throw new IllegalStateException("The server's own listener has the server's requireTls");
		}
		this.requireTls = requireTls;
	}

	/** @return the hub's listener while this one is open, else null */
	public HubListener getHubListener() {
		return hubListener.get();
	}

	void setHubListener(HubListener l) {
		hubListener.set(l);
	}

	public boolean isOpen() {
		HubListener l = hubListener.get();
		return l != null && l.isOpen();
	}

	/** @return the port it is really on (when it was told port 0), or -1 while it is not open */
	public int getLocalPort() {
		HubListener l = hubListener.get();
		return l != null && l.isOpen() ? l.getPort() : -1;
	}

	public int getConnectionCount() {
		HubListener l = hubListener.get();
		return l == null ? 0 : l.getConnectionCount();
	}

	public ListenerInfo getInfo() {
		int local = getLocalPort();
		return new ListenerInfo(name, bindAddress == null ? "*" : bindAddress.getHostAddress(), local >= 0 ? local : port, secure, isOpen(),
				getMaxConnections(), getConnectionCount());
	}

	boolean markDown(String failure, long now) {
		if( downSince == 0 ) {
			downSince = now;
		}
		boolean isNew = !failure.equals(lastFailure);
		lastFailure = failure;
		return isNew;
	}

	long markUp(long now) {
		long was = downSince == 0 ? 0 : now-downSince;
		downSince = 0;
		lastFailure = null;
		return was;
	}

	String describe() {
		return name+" (address "+(bindAddress == null ? "*" : bindAddress.getHostAddress())+", port "+port+(secure ? ", TLS" : "")+")";
	}

	@Override
	public String toString() {
		return "ParleyListener "+describe();
	}
}
