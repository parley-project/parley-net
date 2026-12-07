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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.AbstractSessionProcessor;
import us.bringardner.parley.net.Connection;
import us.bringardner.parley.net.nio.NioServer;

/** The implementation of a server is chosen by a setting, and the same processor runs on both. */
class DefaultServerFactoryTest {

	private final String name = "FactoryTest" + System.nanoTime();
	private final String property = name + ".implementation";
	private Server server;

	private static class EchoProcessor extends AbstractSessionProcessor {
		@Override
		public void onConnect(Connection connection) throws Exception {
			connection.writeLine("hello");
		}

		@Override
		public void onFrame(Connection connection, InputStream frame) throws Exception {
			connection.writeLine("echo:" + new String(frame.readAllBytes(), StandardCharsets.UTF_8));
		}
	}

	@AfterEach
	void tearDown() {
		System.clearProperty(property);
		if (server != null) {
			server.stop();
		}
	}

	private void assertEchoes() throws Exception {
		server.startAndWait(5000);
		try (Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
			s.setSoTimeout(5000);
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			assertEquals("hello", in.readLine());
			s.getOutputStream().write("one\r\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("echo:one", in.readLine());
		}
	}

	@Test
	void withoutTheSettingTheServerIsBlocking() throws Exception {
		server = new DefaultServerFactory().newServer(name, 0, EchoProcessor::new);
		assertInstanceOf(BlockingServer.class, server);
		assertEchoes();
	}

	@Test
	void theSettingChoosesBlocking() throws Exception {
		System.setProperty(property, "blocking");
		server = new DefaultServerFactory().newServer(name, 0, EchoProcessor::new);
		assertInstanceOf(BlockingServer.class, server);
		assertEchoes();
	}

	@Test
	void theSettingChoosesNio() throws Exception {
		System.setProperty(property, "NIO");
		server = new DefaultServerFactory().newServer(name, 0, EchoProcessor::new);
		assertInstanceOf(NioServer.class, server);
		assertEchoes();
	}

	@Test
	void aSettingThatIsNotAnImplementationIsRefused() {
		System.setProperty(property, "nio2");
		assertThrows(IllegalArgumentException.class, () -> new DefaultServerFactory().newServer(name, 0, EchoProcessor::new));
	}
}
