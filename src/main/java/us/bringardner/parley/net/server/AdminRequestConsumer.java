package us.bringardner.parley.net.server;

import java.util.Set;

/**
 * A server that takes what other servers hand over ({@link AdminRequestProducer}) and carries it out: a DNS server
 * publishes a mail server's record, say. It returns one of these from
 * {@link ParleyServer#getAdminRequestConsumer()}.
 * <p>
 * The interface trusts its caller: the host passes a request on only for someone allowed to manage the whole server.
 *
 * @since 2.0.1
 */
public interface AdminRequestConsumer {

	/** @return the labels of the requests this server can carry out */
	Set<String> getConsumedLabels();

	/**
	 * Carry out a request. Doing what has already been done is not an error.
	 *
	 * @param label   one of {@link #getConsumedLabels()}
	 * @param details the {@link AdminRequest#getDetails() details} of the request
	 * @param user    who asks, for the log
	 * @throws IllegalArgumentException if the request can't be used; the message says why
	 * @throws IllegalStateException    if it can't be done now; the message says why
	 */
	void consume(String label, String details, String user);
}
