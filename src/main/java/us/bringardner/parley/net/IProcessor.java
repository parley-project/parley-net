/**
 * <PRE>
 * 
 * Copyright 1998-2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
 * 
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *   
 *   
 *	@author Tony Bringardner   
 *
 *
 */
package us.bringardner.parley.net;


import java.util.Map;

import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.net.server.LoginSession;
import us.bringardner.parley.net.server.Server;






/**
 * Objects that implement this Interface know how
 * to process client connections accepted by a server. There are two kinds: one that reads its connection on a thread
 * of its own ({@link us.bringardner.parley.net.server.AbstractProcessor}), and one that is given the connection's
 * events ({@link us.bringardner.parley.net.server.AbstractEventProcessor}), which only {@link
 * us.bringardner.parley.net.server.ParleyServer} runs.
 * 
 * 
 * @author Tony Bringardner
 */
public interface IProcessor extends LoginSession {

	/**
	 * Begin the session: the server has given the processor its connection. A processor that reads its connection on a
	 * thread of its own starts it; one that is given the connection's events has nothing to start.
	 */
	public void start();

	/** End the session. */
	public void stop();

		/**
	 * Set the Server that accepted this connection.
	 * 
	 * @param server
	 */
	public void setServer(Server server);
	
	/**
	 * @return The Server that accepted this connection.
	 */
	public Server getServer();

	/**
	 * @return true if a login must be refused on this connection while it is not using TLS. It is the setting of the
	 * port the client came in on, which may not be the server's own.
	 */
	public boolean isRequireTls();

	/** Set by the server, from the port the client came in on, after {@link #setServer(Server)}. */
	public void setRequireTls(boolean requireTls);

	/** @return what this session knows about itself: its ID, close reason, requester and failed logins */
	public us.bringardner.parley.net.server.SessionState getSession();

	/**
	 *  Process an incoming connection.
	 *  
	 * @param connection
	 */
	public void setConnection(IConnection connection);
	
	/**
	 * @return the current connection
	 */
	public IConnection getConnection();
	
	
	public Map<String,Object> getSessionValues() ;
	public void setSessionValue(String name, Object value) ;
	public Object getSessionValue(String name) ;
	public Object removeSessionValue(String name);
	
	
	/**
	 * The server is about to close this session on its own: it has been idle too long, nobody
	 * logged in in time, or the server is stopping. A protocol overrides this to say goodbye in
	 * its own way (FTP and SMTP: 421). The default sends nothing, which is what POP3 does (RFC 1939).
	 * <p>
	 * It is called on a thread of its own, and the connection is closed after it returns or after
	 * {@link us.bringardner.parley.net.server.Server#GOODBYE_WAIT_MS} ms, whichever is first, so a
	 * client that doesn't read can't hold the server up.
	 *
	 * @param reason why the session is being closed
	 * @since 2.0.0
	 */
	public default void replyClosing(us.bringardner.parley.net.server.CloseReason reason) throws java.io.IOException {
	}

	/**
	 * The lock every write to this session's client takes, so the replies of the session's own
	 * thread, a goodbye ({@link #replyClosing}) and any other thread of the session (FTP's
	 * transfer thread) never mix. There is one per session, never shared with another client.
	 * Hold it from the first write of a reply to its flush; {@link
	 * us.bringardner.parley.net.server.SessionOutputStream} does that for a protocol that collects
	 * its replies and flushes once. It is a {@link java.util.concurrent.locks.ReentrantLock}, not
	 * {@code synchronized}: a write can block on a slow client, and on Java 21-23 a virtual thread
	 * blocked inside a monitor pins its carrier thread (BJL-52).
	 *
	 * @return this session's output lock; always the same one
	 * @since 2.0.0
	 */
	public java.util.concurrent.locks.ReentrantLock getOutputLock();

	/** Asks the server ({@link Server#checkPermission}) with {@link #getRequester()}. */
	@Override
	public default AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
		return getServer().checkPermission(getRequester(), needed, resource);
	}
	
	
}