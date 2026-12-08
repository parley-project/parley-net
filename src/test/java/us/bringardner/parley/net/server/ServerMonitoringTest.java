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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.net.Connection;
import us.bringardner.parley.net.nio.INioConnection;
import us.bringardner.parley.net.nio.INioHandler;
import us.bringardner.parley.net.nio.LineFrameDecoder;
import us.bringardner.parley.net.nio.NioServer;

/**
 * What an application that holds a {@link Server} asks of it: how many connections there are, the limit on them,
 * who they are, and a stop that waits. Each server gives it its own way, so it is tested on both.
 */
class ServerMonitoringTest {

	private Server server;
	private final java.util.List<Socket> sockets = new java.util.ArrayList<>();

	@AfterEach
	void cleanUp() throws Exception {
		for (Socket s : sockets) {
			s.close();
		}
		sockets.clear();
		if (server != null && server.isRunning()) {
			server.stop(10000);
		}
		server = null;
	}

	private void startBlocking() throws Exception {
		BlockingServer svr = new BlockingServer(0, "MonitoredBlocking");
		svr.setConnectionFactory(socket -> new Connection(socket, true));
		svr.setProcessorFactory(() -> new AbstractCommandProcessor() {
			private static final long serialVersionUID = 1L;

			@Override
			public String translateResponseCode(int code) {
				return "" + code;
			}

			@Override
			public AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
				return AuthorizationResult.allowed("everyone");
			}

			@Override
			protected void sendGreeting() throws IOException {
				reply("hello");
			}

			@Override
			public ICommandFactory getCommandFactory() {
				return context -> null;
			}
		});
		svr.startAndWait(5000);
		server = svr;
	}

	private void startNio() throws Exception {
		NioServer svr = new NioServer(0, "MonitoredNio");
		svr.setDecoderFactory(LineFrameDecoder::new);
		svr.setHandlerFactory(() -> new INioHandler() {
			@Override
			public void onConnect(INioConnection connection) throws Exception {
				connection.writeLine("hello");
			}

			@Override
			public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			}
		});
		svr.startAndWait(5000);
		server = svr;
	}

	private int port() {
		return server instanceof BlockingServer ? ((BlockingServer) server).getLocalPort()
				: ((NioServer) server).getLocalPort();
	}

	/** Connect and wait for the greeting, so the server has the session */
	private Socket connect() throws IOException {
		Socket s = new Socket("127.0.0.1", port());
		sockets.add(s);
		s.setSoTimeout(5000);
		BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
		assertEquals("hello", in.readLine());
		return s;
	}

	private void waitForCount(int expected) throws InterruptedException {
		long end = System.currentTimeMillis() + 5000;
		while (server.getConnectionCount() != expected && System.currentTimeMillis() < end) {
			Thread.sleep(20);
		}
		assertEquals(expected, server.getConnectionCount());
	}

	private void countsAndListsConnections() throws Exception {
		assertEquals(0, server.getConnectionCount());
		assertTrue(server.getConnectionList().isEmpty());
		Socket first = connect();
		waitForCount(1);
		List<ParleyConnection> list = server.getConnectionList();
		assertEquals(1, list.size());
		assertFalse(list.get(0).isSecure());
		assertTrue(list.get(0).getRemote().contains(":"), list.get(0).getRemote());
		connect();
		waitForCount(2);
		assertEquals(2, server.getConnectionList().size());
		first.close();
		waitForCount(1);
		assertEquals(1, server.getConnectionList().size());
	}

	private void stopWithATimeoutWaitsForTheServerToEnd() throws Exception {
		Socket s = connect();
		waitForCount(1);
		assertTrue(server.stop(10000), "the server ended within the time");
		assertFalse(server.isRunning());
		// the client sees the connection end
		OutputStream out = s.getOutputStream();
		try {
			assertEquals(-1, s.getInputStream().read());
		} finally {
			out.close();
		}
	}

	@Test
	void blockingServerCountsAndListsConnections() throws Exception {
		startBlocking();
		countsAndListsConnections();
	}

	@Test
	void nioServerCountsAndListsConnections() throws Exception {
		startNio();
		countsAndListsConnections();
	}

	@Test
	void blockingServerStopWithATimeout() throws Exception {
		startBlocking();
		stopWithATimeoutWaitsForTheServerToEnd();
	}

	@Test
	void nioServerStopWithATimeout() throws Exception {
		startNio();
		stopWithATimeoutWaitsForTheServerToEnd();
	}

	// ---------------------------------------------------------------- the limit on connections

	/** A server of this framework has a limit unless the deployer turns it off */
	private void hasANonZeroDefaultLimit(AbstractNetServer s) {
		assertEquals(1000, AbstractNetServer.DEFAULT_NET_MAX_CONNECTIONS);
		assertEquals(AbstractNetServer.DEFAULT_NET_MAX_CONNECTIONS, s.getMaxConnections());
		String shown = null;
		for (us.bringardner.parley.core.setting.SettingDescriptor d : s.getSettingDescriptors()) {
			if (AbstractNetServer.PROPERTY_MAX_CONNECTIONS.equals(d.getKey())) {
				shown = d.getDefaultValue();
			}
		}
		assertEquals("1000", shown, "the setting shows the default");
	}

	@Test
	void blockingServerHasANonZeroDefaultLimit() {
		hasANonZeroDefaultLimit(new BlockingServer(0, "DefaultLimitBlocking"));
	}

	@Test
	void nioServerHasANonZeroDefaultLimit() {
		hasANonZeroDefaultLimit(new NioServer(0, "DefaultLimitNio"));
	}

	private void refusesAConnectionOverTheLimit() throws Exception {
		((AbstractNetServer) server).setMaxConnections(2);
		connect();
		connect();
		waitForCount(2);
		Socket over = new Socket("127.0.0.1", port());
		sockets.add(over);
		over.setSoTimeout(5000);
		int first;
		try {
			first = over.getInputStream().read();
		} catch (java.net.SocketException e) {
			first = -1; // the server closed it with unread data on its side
		}
		assertEquals(-1, first, "the connection over the limit is closed without a greeting");
		assertEquals(2, server.getConnectionCount(), "the refused connection is not counted");
	}

	@Test
	void blockingServerRefusesAConnectionOverTheLimit() throws Exception {
		startBlocking();
		refusesAConnectionOverTheLimit();
	}

	@Test
	void nioServerRefusesAConnectionOverTheLimit() throws Exception {
		startNio();
		refusesAConnectionOverTheLimit();
	}
}
