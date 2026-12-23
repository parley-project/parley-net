package us.bringardner.parley.net.server;

import java.beans.ConstructorProperties;
import java.util.List;
import java.util.Map;

/**
 * Runs servers. The manager has one for the set-ups that run in its own Java virtual machine (JVM), and each server VM
 * (a child JVM the manager starts) has one, which the manager calls over JMX.
 *
 * @since 2.0.1
 */
public interface ServerRunner {

	/** the server is running */
	String RUNNING = "RUNNING";
	/** it was started and is not running now, and nobody stopped it */
	String FAILED = "FAILED";
	/** the runner has no server for the set-up */
	String STOPPED = "STOPPED";

	/**
	 * Start the server of a set-up and wait until it accepts connections. Nothing happens if it is running.
	 *
	 * @param id         the set-up
	 * @param serverType the id of its type of server
	 * @param settings   the settings to give it, as they are to be used
	 * @throws IllegalStateException if it can't start; the message says why
	 */
	void start(String id, String serverType, Map<String, String> settings);

	/** Stop the server of a set-up, if there is one, and forget it. */
	void stop(String id);

	/** @return what the set-up's server is doing now */
	Status status(String id);

	/** What one server is doing */
	final class Status {
		private final String state;
		private final String error;
		private final int connections;
		private final List<ListenerInfo> listeners;

		@ConstructorProperties({ "state", "error", "connections", "listeners" })
		public Status(String state, String error, int connections, List<ListenerInfo> listeners) {
			this.state = state;
			this.error = error == null ? "" : error;
			this.connections = connections;
			this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
		}

		/** @return {@value ServerRunner#RUNNING}, {@value ServerRunner#FAILED} or {@value ServerRunner#STOPPED} */
		public String getState() {
			return state;
		}

		public String getError() {
			return error;
		}

		public int getConnections() {
			return connections;
		}

		public List<ListenerInfo> getListeners() {
			return listeners;
		}
	}
}
