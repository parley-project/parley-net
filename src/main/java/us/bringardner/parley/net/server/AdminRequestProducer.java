package us.bringardner.parley.net.server;

import java.util.List;

/**
 * A server with something to hand over: a DNS record to be published, say. The producer has it and a consumer takes it.
 * It returns one of these from {@link ParleyServer#getAdminRequestProducer()}. A web application (parley-server-admin,
 * say) carries each request to an {@link AdminRequestConsumer} that takes its label, or shows it to a person, without
 * knowing anything about either server.
 * <p>
 * Nothing is sent or queued: a producer lists what has not been taken yet, so a request is gone from the list once the
 * producer sees that it has been done, whoever did it.
 *
 * @since 2.0.1
 */
public interface AdminRequestProducer {

	/** @return what the server has to hand over now; empty when nothing */
	List<AdminRequest> getRequests();
}
