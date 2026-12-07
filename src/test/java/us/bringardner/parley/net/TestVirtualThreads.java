package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.logging.testing.ErrorsExpected;
import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.net.ServerTestSupport.TestServer;
import us.bringardner.parley.net.client.CommandClient;
import us.bringardner.parley.net.client.ICommandResponse;
import us.bringardner.parley.net.server.BlockingServer;
import us.bringardner.parley.net.server.BlockingServer.VirtualThreads;

/**
 * Server.setVirtualThreads(OFF | ON | AUTO) decides what runs each session. The tests
 * use parley-core's multi-release jar, so on JDK 21+ ON gives virtual threads and on JDK 11 it
 * quietly stays on platform threads.
 *
 * <PRE>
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
 */
public class TestVirtualThreads {

	private static final String THREAD = "Thread";

	private static TestServer server(String name) {
		Map<String, us.bringardner.parley.net.server.ICommand> commands = ServerTestSupport.standardCommands();
		commands.put(THREAD, ServerTestSupport.command(THREAD, false, (p, c) ->
			p.reply(IGenericResponseCode.REPLY_200_GENERIC_OK,
					((BaseThread) p).isVirtualThread() ? "virtual" : "platform")));
		return ServerTestSupport.create(name, commands, null);
	}

	private static String sessionThread(CommandClient client) throws Exception {
		ICommandResponse resp = client.executeCommand(THREAD);
		assertTrue(resp.isPositive(), resp.toString());
		return resp.toString().contains("virtual") ? "virtual" : "platform";
	}

	@Test
	public void autoByDefault() {
		BlockingServer svr = server("VtDefault");
		assertEquals(VirtualThreads.AUTO, BlockingServer.DEFAULT_VIRTUAL_THREADS);
		assertEquals(VirtualThreads.AUTO, svr.getVirtualThreads());
		// virtual threads where they pay off (Java 24+), platform threads before that
		assertEquals(Runtime.version().feature() >= 24, svr.isUsingVirtualThreads());
	}

	@Test
	public void settingFollowsTheJvm() {
		BlockingServer svr = server("VtSetting");
		svr.setVirtualThreads(VirtualThreads.ON);
		assertEquals(BaseThread.isVirtualSupported(), svr.isUsingVirtualThreads());
		svr.setVirtualThreads(VirtualThreads.AUTO);
		assertEquals(BaseThread.isVirtualRecommended(), svr.isUsingVirtualThreads());
		assertEquals(Runtime.version().feature() >= 24, svr.isUsingVirtualThreads());
		svr.setVirtualThreads(VirtualThreads.OFF);
		assertFalse(svr.isUsingVirtualThreads());
	}

	@ErrorsExpected
	@Test
	public void propertySetsIt() {
		BlockingServer svr = server("VtProperty");
		try {
			System.setProperty(svr.propertyName(BlockingServer.PROPERTY_VIRTUAL_THREADS), "on");
			svr.setVirtualThreads(null); // read the property again
			assertEquals(VirtualThreads.ON, svr.getVirtualThreads());
			System.setProperty(svr.propertyName(BlockingServer.PROPERTY_VIRTUAL_THREADS), " Auto ");
			svr.setVirtualThreads(null);
			assertEquals(VirtualThreads.AUTO, svr.getVirtualThreads());
			System.setProperty(svr.propertyName(BlockingServer.PROPERTY_VIRTUAL_THREADS), "nonsense");
			svr.setVirtualThreads(null);
			assertEquals(BlockingServer.DEFAULT_VIRTUAL_THREADS, svr.getVirtualThreads(), "an invalid value falls back to the default");
		} finally {
			System.clearProperty(svr.propertyName(BlockingServer.PROPERTY_VIRTUAL_THREADS));
		}
	}

	@Test
	public void sessionsRunOnTheChosenThreads() throws Exception {
		TestServer svr = server("VtSessions");
		ServerTestSupport.start(svr);
		try {
			try (CommandClient client = ServerTestSupport.connect(svr)) {
				assertEquals(BaseThread.isVirtualRecommended() ? "virtual" : "platform", sessionThread(client), "default (AUTO)");
			}
			svr.setVirtualThreads(VirtualThreads.OFF);
			try (CommandClient client = ServerTestSupport.connect(svr)) {
				assertEquals("platform", sessionThread(client), "OFF");
			}
			svr.setVirtualThreads(VirtualThreads.ON);
			try (CommandClient client = ServerTestSupport.connect(svr)) {
				assertEquals(BaseThread.isVirtualSupported() ? "virtual" : "platform", sessionThread(client), "ON");
				ICommandResponse echo = client.executeCommand(ServerTestSupport.ECHO, "hi");
				assertTrue(echo.isPositive(), echo.toString());
			}
		} finally {
			ServerTestSupport.stop(svr);
		}
	}

	/**
	 * The point of it: many open sessions without a platform thread each. On Java 21-23 this
	 * stalled with a synchronized reader: every idle session pinned a carrier thread in the synchronized
	 * readLine, so the server stopped answering once there were as many sessions as CPUs.
	 */
	@Test
	public void manySessionsFewPlatformThreads() throws Exception {
		final int sessions = 300;
		ThreadMXBean mx = ManagementFactory.getThreadMXBean();
		TestServer svr = server("VtMany");
		svr.setVirtualThreads(VirtualThreads.ON);
		ServerTestSupport.start(svr);
		List<CommandClient> clients = new ArrayList<>();
		try {
			int before = mx.getThreadCount();
			for (int i = 0; i < sessions; i++) {
				CommandClient c = ServerTestSupport.connect(svr);
				clients.add(c);
			}
			for (CommandClient c : clients) {
				assertTrue(c.executeCommand(ServerTestSupport.ECHO, "x").isPositive());
			}
			ServerTestSupport.waitFor(() -> svr.getActiveClients().size() == sessions, 5000, "sessions not active");
			int added = mx.getThreadCount() - before;
			if (BaseThread.isVirtualSupported()) {
				// Virtual threads aren't counted; only a few carrier threads may be added
				assertTrue(added < 100, sessions + " sessions added " + added + " platform threads");
			} else {
				assertTrue(added >= sessions, "one platform thread per session on this JDK, added " + added);
			}
		} finally {
			for (CommandClient c : clients) {
				c.close();
			}
			ServerTestSupport.stop(svr);
		}
	}
}
