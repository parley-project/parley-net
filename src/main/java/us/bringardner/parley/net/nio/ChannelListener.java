package us.bringardner.parley.net.nio;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;
import us.bringardner.parley.core.hub.HubProcessorFactory;

/** A listener of a {@link ChannelHub}: a ServerSocketChannel and what the hub needs to decide about its connections. */
class ChannelListener implements HubListener {

	private final ChannelHub hub;
	private final String name;
	private final String bindAddress;
	private final boolean secure;
	private final int maxConnections;
	private final boolean oneShot;
	final HubProcessorFactory factory;
	final ServerSocketChannel channel;
	volatile SelectionKey key;
	private final int port;
	private final AtomicInteger count = new AtomicInteger();
	private final AtomicBoolean open = new AtomicBoolean(true);

	final HubListenerSettings settings;

	ChannelListener(ChannelHub hub, HubListenerSettings settings, ServerSocketChannel channel) throws IOException {
		this.hub = hub;
		this.settings = settings;
		this.name = settings.getName();
		this.bindAddress = settings.getBindAddress();
		this.secure = settings.isSecure();
		this.maxConnections = settings.getMaxConnections();
		this.oneShot = settings.isOneShot();
		this.factory = settings.getFactory();
		this.channel = channel;
		this.port = ((InetSocketAddress) channel.getLocalAddress()).getPort();
	}

	@Override
	public String getName() {
		return name;
	}

	@Override
	public int getPort() {
		return port;
	}

	@Override
	public String getBindAddress() {
		return bindAddress;
	}

	@Override
	public boolean isSecure() {
		return secure;
	}

	@Override
	public int getMaxConnections() {
		return maxConnections;
	}

	@Override
	public int getConnectionCount() {
		return count.get();
	}

	@Override
	public boolean isOneShot() {
		return oneShot;
	}

	@Override
	public boolean isOpen() {
		return open.get();
	}

	/** Takes a place if the listener is under its limit. */
	boolean tryReserve() {
		for (;;) {
			int c = count.get();
			if (maxConnections > 0 && c >= maxConnections) {
				return false;
			}
			if (count.compareAndSet(c, c + 1)) {
				return true;
			}
		}
	}

	void release() {
		count.decrementAndGet();
	}

	@Override
	public void close() {
		if (open.compareAndSet(true, false)) {
			hub.listenerClosed(this);
		}
	}

	@Override
	public String toString() {
		return "ChannelListener[" + (name == null ? "" : name + " ") + (bindAddress == null ? "*" : bindAddress) + ":"
				+ port + (secure ? " TLS" : "") + "]";
	}
}
