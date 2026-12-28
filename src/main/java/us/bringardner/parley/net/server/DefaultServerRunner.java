package us.bringardner.parley.net.server;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs servers in this Java virtual machine. A server's thread can't be started twice, so each start makes a new server of
 * the type.
 *
 * @since 2.0.1
 */
public class DefaultServerRunner implements ServerRunner, AutoCloseable {

	private static final System.Logger LOG = System.getLogger(DefaultServerRunner.class.getName());

	private final Map<String, ServerManager.ServerType> types = new LinkedHashMap<>();
	private final Map<String, ParleyServer> servers = new ConcurrentHashMap<>();
	private final Map<String, Object> locks = new ConcurrentHashMap<>();

	public DefaultServerRunner(Collection<ServerManager.ServerType> serverTypes) {
		for (ServerManager.ServerType t : serverTypes) {
			types.putIfAbsent(t.getId(), t);
		}
	}

	private Object lock(String id) {
		return locks.computeIfAbsent(id, k -> new Object());
	}

	@Override
	public void start(String id, String serverType, Map<String, String> settings) {
		start(id, serverType, settings, null);
	}

	/**
	 * {@link #start(String, String, Map)}, with the data store already open ({@link AbstractNetServer#setDataStore}):
	 * the server uses it and does not open the one its settings name.
	 *
	 * @param dataStore the server's data store, or null to open it from the settings
	 */
	void start(String id, String serverType, Map<String, String> settings, us.bringardner.parley.files.FileSource dataStore) {
		synchronized (lock(id)) {
			ParleyServer server = servers.get(id);
			if (server != null && server.isRunning()) {
				return;
			}
			servers.remove(id);
			server = null;
			try {
				ServerManager.ServerType t = types.get(serverType);
				if (t == null) {
					throw new IllegalStateException("This process has no server type " + serverType);
				}
				server = t.newServer();
				// its settings are the ones given here: a file left on this machine doesn't change them
				server.setReadDefaultSettingsFiles(false);
				if (dataStore != null && server instanceof AbstractNetServer) {
					((AbstractNetServer) server).setDataStore(dataStore);
				}
				java.util.Properties given = new java.util.Properties();
				settings.forEach((name, value) -> {
					if (value != null && !value.isBlank()) {
						given.setProperty(name, value);
					}
				});
				server.setConfiguration(given);
				server.loadSettings();
				server.startAndWait(ServerManager.START_TIMEOUT);
				servers.put(id, server);
			} catch (java.io.IOException | RuntimeException | LinkageError ex) {
				// a LinkageError: a jar this server needs isn't on the class path. Only this server fails
				if (server != null) {
					quietlyStop(server);
				}
				String why = ex instanceof LinkageError ? "a class it needs can't be loaded: " + ex.getMessage()
						: ex.getMessage() == null ? ex.toString() : ex.getMessage();
				LOG.log(System.Logger.Level.WARNING, "A server can't start: " + why, ex);
				throw new IllegalStateException(why);
			}
		}
	}

	@Override
	public void stop(String id) {
		synchronized (lock(id)) {
			ParleyServer server = servers.remove(id);
			if (server != null) {
				quietlyStop(server);
			}
		}
	}

	@Override
	public byte[] webResource(String id, String name) {
		ParleyServer server = servers.get(id);
		WebInterface web = server == null || !server.isRunning() ? null : server.getWebInterface();
		return web == null ? null : web.resource(name);
	}

	@Override
	public String webCall(String id, String method, String path, String body, String user) {
		ParleyServer server = servers.get(id);
		if (server == null || !server.isRunning()) {
			throw new IllegalStateException("The server is not running");
		}
		WebInterface web = server.getWebInterface();
		if (web == null) {
			throw new IllegalStateException("The server has no page");
		}
		return web.call(method, path, body, user);
	}

	@Override
	public List<AdminRequest> producedAdminRequests(String id) {
		ParleyServer server = servers.get(id);
		AdminRequestProducer producer = server == null || !server.isRunning() ? null : server.getAdminRequestProducer();
		return producer == null ? List.of() : List.copyOf(producer.getRequests());
	}

	@Override
	public List<String> consumedAdminRequestLabels(String id) {
		ParleyServer server = servers.get(id);
		AdminRequestConsumer consumer = server == null || !server.isRunning() ? null : server.getAdminRequestConsumer();
		return consumer == null ? List.of() : List.copyOf(consumer.getConsumedLabels());
	}

	@Override
	public void consumeAdminRequest(String id, String label, String details, String user) {
		ParleyServer server = servers.get(id);
		if (server == null || !server.isRunning()) {
			throw new IllegalStateException("The server is not running");
		}
		AdminRequestConsumer consumer = server.getAdminRequestConsumer();
		if (consumer == null) {
			throw new IllegalStateException("The server consumes no requests");
		}
		if (label == null || !consumer.getConsumedLabels().contains(label)) {
			throw new IllegalArgumentException("The server does not consume " + label);
		}
		consumer.consume(label, details, user);
	}

	@Override
	public Status status(String id) {
		ParleyServer server = servers.get(id);
		if (server == null) {
			return new Status(STOPPED, "", 0, List.of());
		}
		if (server.isRunning()) {
			return new Status(RUNNING, "", server.getConnectionCount(), server.getListenerInfo());
		}
		Throwable t = server.getStartupError();
		return new Status(FAILED, t == null ? "It stopped by itself" : t.getMessage(), 0, List.of());
	}

	/** Stop every server this runner has. */
	@Override
	public void close() {
		for (String id : List.copyOf(servers.keySet())) {
			stop(id);
		}
	}

	private static void quietlyStop(ParleyServer server) {
		try {
			server.stop(ServerManager.STOP_TIMEOUT, false);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException ex) {
			LOG.log(System.Logger.Level.WARNING, "A server did not stop cleanly: " + ex, ex);
		}
	}
}
