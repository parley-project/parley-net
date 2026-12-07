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
package us.bringardner.parley.net.server;

import us.bringardner.parley.net.IProcessorFactory;

/**
 * Builds the implementation of {@link Server} that a setting names. A protocol gives it a
 * processor factory and its settings, and does not extend an implementation class.
 *
 * @since 2.0.0
 */
public interface ServerFactory {

	/**
	 * @param name the name the server's settings are found under
	 * @param port the port to listen on; 0 lets the system choose
	 * @param processors makes the processor of each connection
	 * @return a server that is not started
	 * @throws IllegalArgumentException when the setting names an implementation that is not there
	 */
	Server newServer(String name, int port, IProcessorFactory processors);
}
