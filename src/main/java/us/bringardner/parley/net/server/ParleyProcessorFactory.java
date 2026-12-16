package us.bringardner.parley.net.server;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;

/**
 * Makes the processor of each connection a {@link ParleyServer} accepts. The session is the server's side of
 * the connection: who is asking, who is logged in, the login attempts.
 */
@FunctionalInterface
public interface ParleyProcessorFactory {

	/**
	 * @param connection the new connection
	 * @param session its session, the same object for the whole life of the connection
	 * @return the processor of the connection
	 */
	HubProcessor create(HubConnection connection, ParleySession session);
}
