/**
 * <PRE>
 * 
 * Copyright 2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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
import java.util.concurrent.locks.ReentrantLock;

import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.net.frame.FrameDecoder;
import us.bringardner.parley.net.frame.LineDecoder;
import us.bringardner.parley.net.server.AbstractNetServer;
import us.bringardner.parley.net.server.CloseReason;
import us.bringardner.parley.net.server.LoginSession;
import us.bringardner.parley.net.server.SessionState;

/**
 * The worker of one client connection: it receives what happens on the connection as events
 * ({@link ProcessorListener}) and holds the session's state ({@link LoginSession}).
 * <p>
 * It is not a thread and does not run: {@link IProcessor} is the same thing with a thread's
 * methods, and stays for the processors that exist. A server runs a processor the way it
 * likes: {@link us.bringardner.parley.net.server.BlockingServer} on the connection's thread,
 * {@link us.bringardner.parley.net.nio.NioServer} from its reactor.
 *
 * @since 2.0.0
 */
public interface Processor extends ProcessorListener, LoginSession {

	/** @param server the server that accepted the connection */
	void setServer(AbstractNetServer server);

	/** @param connection the connection this processor works for; set before {@link #onConnect} */
	void setConnection(Connection connection);

	/** @return the connection this processor works for */
	Connection getConnection();

	/** @return what this session knows about itself: its id, close reason, requester and failed logins */
	SessionState getSession();

	Map<String, Object> getSessionValues();

	void setSessionValue(String name, Object value);

	Object getSessionValue(String name);

	Object removeSessionValue(String name);

	Object removeServerRuntimeValue(String name);

	Map<String, Object> getServerRuntimeValues();

	void setServerRuntimeValue(String name, Object value);

	Object getServerRuntimeValue(String name);

	/**
	 * The server is about to close this session on its own (idle too long, nobody logged in in
	 * time, the server is stopping). A protocol overrides this to say goodbye in its own way.
	 * The default sends nothing.
	 */
	default void replyClosing(CloseReason reason) throws java.io.IOException {
	}

	/**
	 * The lock every write to this session's client takes, so replies from different threads of
	 * the session never mix. One per session.
	 */
	ReentrantLock getOutputLock();

	/**
	 * How the input is cut into the frames {@link #onFrame} gets. The default is lines, of the
	 * longest length the server accepts; a protocol with other frames overrides it. It is asked
	 * once, when the connection is made, and the decoder is used for this connection only.
	 */
	default FrameDecoder newFrameDecoder() {
		AbstractNetServer server = getServer();
		int max = server == null ? LineDecoder.DEFAULT_MAX_LINE_LENGTH : server.getMaxLineLength();
		return new LineDecoder(max > 0 ? max : LineDecoder.DEFAULT_MAX_LINE_LENGTH);
	}

	@Override
	default AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
		return getServer().checkPermission(getRequester(), needed, resource);
	}
}
