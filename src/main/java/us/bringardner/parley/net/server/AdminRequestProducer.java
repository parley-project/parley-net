package us.bringardner.parley.net.server;

import java.util.List;

/**
 * A server that needs things it can't do itself. It returns one of these from {@link ParleyServer#getAdminRequestProducer()}.
 * A web application (parley-server-admin, say) carries each request to a {@link AdminRequestConsumer} that takes its label,
 * or shows it to a person, without knowing anything about either server.
 * <p>
 * Nothing is sent or queued: a producer lists what is still not done, so a request is gone from the list once the
 * producer sees that it has been done, whoever did it.
 *
 * @since 2.0.1
 */
public interface AdminRequestProducer {

	/** @return what the server needs now; empty when nothing */
	List<AdminRequest> getRequests();
}
