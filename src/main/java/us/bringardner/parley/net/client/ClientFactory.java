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
package us.bringardner.parley.net.client;

import java.io.IOException;

import us.bringardner.parley.net.Connection;
import us.bringardner.parley.net.ProcessorListener;

/**
 * Makes the connection of a client. It is the client's side of {@link
 * us.bringardner.parley.net.server.ServerFactory}: it chooses between a blocking and a
 * non-blocking connection, and hands back the same {@link Connection} a server's processor has.
 * Sending a command and waiting for its response is not here; it is a layer above.
 *
 * @since 2.0.0
 */
public interface ClientFactory {

	/** @param milliSeconds how long to wait for the connection to be made; 0 waits as long as the system does */
	void setConnectTimeout(int milliSeconds);

	/** @param secure true to start TLS as soon as the connection is made */
	void setSecure(boolean secure);

	/**
	 * Connect to a server.
	 *
	 * @param host the server's name or address
	 * @param port the server's port
	 * @param listener gets what the server sends that nobody asked for, as events
	 * @return the connection
	 */
	Connection connect(String host, int port, ProcessorListener listener) throws IOException;
}
