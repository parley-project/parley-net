/**
 * Copyright 1998-2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 *	@author Tony Bringardner
 */
package us.bringardner.parley.net.server;

/**
 * What one listener of a server is now: a port the server accepts connections on. Read only; a server
 * that listens on more than one port reports them with {@link ServerMain.Service#listeners()}.
 *
 * @author Tony Bringardner
 */
public final class ListenerInfo {

	private final String name;
	private final String address;
	private final int port;
	private final boolean secure;
	private final boolean open;
	private final int maxConnections;
	private final int connections;

	/**
	 * @param name the listener's name in its server
	 * @param address the address it listens on, {@code *} for all of the machine's addresses
	 * @param port the port it listens on
	 * @param secure true if its connections use TLS from the first byte
	 * @param open true while it accepts connections
	 * @param maxConnections the most connections it may have, 0 for only the server's limit
	 * @param connections the connections open now that came in on it
	 */
	@java.beans.ConstructorProperties({ "name", "address", "port", "secure", "open", "maxConnections", "connections" })
	public ListenerInfo(String name, String address, int port, boolean secure, boolean open, int maxConnections, int connections) {
		this.name = name;
		this.address = address;
		this.port = port;
		this.secure = secure;
		this.open = open;
		this.maxConnections = maxConnections;
		this.connections = connections;
	}

	public String getName() {
		return name;
	}

	public String getAddress() {
		return address;
	}

	public int getPort() {
		return port;
	}

	public boolean isSecure() {
		return secure;
	}

	public boolean isOpen() {
		return open;
	}

	public int getMaxConnections() {
		return maxConnections;
	}

	public int getConnections() {
		return connections;
	}

	@Override
	public String toString() {
		return name+" "+address+":"+port+(secure ? " TLS" : "")+(open ? "" : " (down)");
	}
}
