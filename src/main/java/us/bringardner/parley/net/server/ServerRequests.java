package us.bringardner.parley.net.server;

import java.util.List;
import java.util.Set;

/**
 * What a server needs from others, and what it can do for them. A server that takes part returns one from
 * {@link ParleyServer#getServerRequests()}; one that only asks, or only accepts, leaves the other methods as they are.
 * A web application (parley-server-admin, say) carries a request from one server to another without knowing anything
 * about either.
 * <p>
 * Nothing is sent or queued: a server lists what is still not done, so a request is gone from the list once the server
 * sees that it has been done, whoever did it.
 * <p>
 * The interface trusts its caller: the host passes a request on only for someone allowed to manage the whole server.
 *
 * @since 2.0.1
 */
public interface ServerRequests {

	/** @return what the server needs now; empty when nothing, as here */
	default List<ServerRequest> getRequests() {
		return List.of();
	}

	/** @return the labels of the requests this server can carry out; empty when none, as here */
	default Set<String> getAcceptedLabels() {
		return Set.of();
	}

	/**
	 * Carry out a request. Doing what has already been done is not an error.
	 *
	 * @param label   one of {@link #getAcceptedLabels()}
	 * @param details the {@link ServerRequest#getDetails() details} of the request
	 * @param user    who asks, for the log
	 * @throws IllegalArgumentException if the request can't be used; the message says why
	 * @throws IllegalStateException    if it can't be done now; the message says why
	 */
	default void accept(String label, String details, String user) {
		throw new IllegalArgumentException("This server accepts no requests");
	}
}
