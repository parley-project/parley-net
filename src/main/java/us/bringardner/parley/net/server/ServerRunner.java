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

	/**
	 * @return a file of the page of the set-up's server ({@link WebInterface#resource(String)}), or null when the
	 *         server is not running, has no page or has no such file
	 */
	default byte[] webResource(String id, String name) {
		return null;
	}

	/**
	 * Give a request from its page to the set-up's server ({@link WebInterface#call}).
	 *
	 * @throws IllegalStateException    if the server is not running or has no page, or it can't be done now
	 * @throws IllegalArgumentException if the request can't be used
	 */
	default String webCall(String id, String method, String path, String body, String user) {
		throw new IllegalStateException("This process can't pass on a request to a server's page");
	}

	/**
	 * @return what the set-up's server has to hand over now ({@link AdminRequestProducer#getRequests()}); empty when it is not running or
	 *         produces no requests
	 */
	default List<AdminRequest> producedAdminRequests(String id) {
		return List.of();
	}

	/**
	 * @return the labels the set-up's server consumes ({@link AdminRequestConsumer#getConsumedLabels()}); empty when it is not
	 *         running or consumes no requests
	 */
	default List<String> consumedAdminRequestLabels(String id) {
		return List.of();
	}

	/**
	 * Give a request to the set-up's server ({@link AdminRequestConsumer#consume}).
	 *
	 * @throws IllegalStateException    if the server is not running or consumes no requests, or it can't be done now
	 * @throws IllegalArgumentException if the server does not consume the label or the request can't be used
	 */
	default void consumeAdminRequest(String id, String label, String details, String user) {
		throw new IllegalStateException("This process can't pass on a request to a server");
	}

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
