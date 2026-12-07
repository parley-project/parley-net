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

import java.util.Locale;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.net.ProcessorFactory;
import us.bringardner.parley.net.nio.NioServer;

/**
 * Builds the server implementation a deployment asks for, so a protocol is written once and the
 * choice between {@link BlockingServer} and {@link NioServer} is made when it runs.
 * <p>
 * The choice is the {@value #PROPERTY_IMPLEMENTATION} setting of the server, found like the server's
 * other settings under its name as prefix (<code>myserver.implementation</code>). The values are the
 * names of {@link ServerImplementation}, in any case. Without the setting the server is a
 * {@link BlockingServer}, what a server was before the choice existed.
 *
 * @author Tony Bringardner
 */
public class DefaultServerFactory implements ServerFactory {

	/** Setting: which implementation, BLOCKING or NIO */
	public static final String PROPERTY_IMPLEMENTATION = "implementation";

	/** What is built when the setting is not there */
	public static final ServerImplementation DEFAULT_IMPLEMENTATION = ServerImplementation.BLOCKING;

	@Override
	public Server newServer(String name, int port, ProcessorFactory processors) {
		switch (getImplementation(name)) {
		case NIO: {
			NioServer ret = new NioServer(port, name);
			ret.setProcessors(processors);
			return ret;
		}
		default: {
			BlockingServer ret = new BlockingServer(port, name);
			ret.setProcessors(processors);
			return ret;
		}
		}
	}

	/**
	 * @param serverName the name of the server, which is its settings' prefix
	 * @return the implementation set for the server, else {@link #DEFAULT_IMPLEMENTATION}
	 * @throws IllegalArgumentException if the setting is not the name of an implementation: a typo does not
	 * quietly start the other one
	 */
	public ServerImplementation getImplementation(String serverName) {
		Lookup lookup = new Lookup(serverName);
		String value = lookup.getProperty(lookup.propertyName(PROPERTY_IMPLEMENTATION));
		if( value == null || value.trim().isEmpty() ) {
			return DEFAULT_IMPLEMENTATION;
		}
		try {
			return ServerImplementation.valueOf(value.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Invalid "+lookup.propertyName(PROPERTY_IMPLEMENTATION)+" '"+value
					+"', expected one of "+java.util.Arrays.toString(ServerImplementation.values()));
		}
	}

	/** Reads settings under a server's name before the server exists */
	private static final class Lookup extends BaseObject {
		Lookup(String serverName) {
			setPropertyPrefix(serverName);
		}
	}
}
