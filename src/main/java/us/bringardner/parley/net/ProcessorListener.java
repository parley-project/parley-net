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

import java.io.InputStream;

/**
 * What a server tells a processor about its connection. The same events come from every
 * implementation.
 * <p>
 * A frame is one unit of the protocol (a line, a length-prefixed message) and is delivered as a
 * stream. A handler that needs more than the frame (the body of a request) may read it inline
 * from {@link Connection#getInputStream()}; the events are suspended while it does.
 * <p>
 * Events of one connection come one at a time and may block.
 *
 * @since 2.0.0
 */
public interface ProcessorListener {

	/** The connection is accepted (or made, for a client). */
	default void onConnect(Connection connection) throws Exception {
	}

	/**
	 * A frame arrived.
	 *
	 * @param frame the frame; it is only good for the duration of the call
	 */
	void onFrame(Connection connection, InputStream frame) throws Exception;

	/** The connection was idle too long. The default closes it. */
	default void onIdle(Connection connection) throws Exception {
		connection.close();
	}

	/** The connection's deadline passed ({@link Connection#setDeadline}). The default closes it. */
	default void onDeadline(Connection connection) throws Exception {
		connection.close();
	}

	/** The client failed to log in too many times. The default does nothing; the server closes the connection. */
	default void onTooManyLoginFailures(Connection connection) throws Exception {
	}

	/** Something went wrong on the connection, or in one of these events. */
	default void onError(Connection connection, Throwable error) {
	}

	/** The connection is closed, whoever closed it. Release what belongs to it here. */
	default void onClose(Connection connection) {
	}
}
