/**
 * Copyright 2026 Tony Bringardner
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
 */
package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Map;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.server.ParleyServer;
import us.bringardner.parley.net.client.CommandClient;
import us.bringardner.parley.net.server.ICommand;

/** The ban of an address after failed logins over several connections. */
public class TestLoginBan {

	private static final String BUSY = "421 try later";

	private static ParleyServer server(int banFailures) {
		Map<String, ICommand> commands = ServerTestSupport.standardCommands();
		ParleyServer svr = ServerTestSupport.create("Ban-"+System.nanoTime(), commands, null);
		svr.setUserRegistry(ServerTestSupport.registry("alice, secret, Secret"));
		svr.setMaxLoginAttempts(10);
		svr.setLoginFailureDelay(0);
		svr.setLoginBanFailures(banFailures);
		svr.setServerBusyMessage(BUSY);
		return ServerTestSupport.start(svr);
	}

	/** One bad login on a connection of its own, so only the ban can see them together. */
	private static void badLogin(ParleyServer svr) throws IOException {
		try (CommandClient client = ServerTestSupport.connect(svr)) {
			assertTrue(!client.executeCommand(ServerTestSupport.LOGIN, "alice", "wrong").isPositive());
		}
	}

	/** @return the line a new connection is given, null when it was closed without one */
	private static String firstLine(ParleyServer svr) throws IOException {
		try (java.net.Socket s = new java.net.Socket("localhost", svr.getLocalPort())) {
			s.setSoTimeout(3000);
			java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(s.getInputStream()));
			try {
				return in.readLine();
			} catch (IOException e) {
				return null;
			}
		}
	}

	@Test
	public void anAddressIsBannedAcrossConnections() throws Exception {
		ParleyServer svr = server(3);
		try {
			badLogin(svr);
			badLogin(svr);
			assertEquals(0, svr.getLoginBans().bannedFor(InetAddress.getLoopbackAddress()));
			badLogin(svr);
			assertTrue(svr.getLoginBans().bannedFor(InetAddress.getLoopbackAddress()) > 0);
			assertEquals(BUSY, firstLine(svr), "the banned address gets the busy line, then is closed");
		} finally {
			ServerTestSupport.stop(svr);
		}
	}

	@Test
	public void zeroNeverBans() throws Exception {
		ParleyServer svr = server(0);
		try {
			for( int i = 0; i < 15; i++ ) {
				badLogin(svr);
			}
			try (CommandClient client = ServerTestSupport.connect(svr)) {
				assertTrue(client.executeCommand(ServerTestSupport.LOGIN, "alice", "secret").isPositive());
			}
		} finally {
			ServerTestSupport.stop(svr);
		}
	}

	@Test
	public void aGoodLoginBetweenFailuresStartsTheCountAgain() throws Exception {
		ParleyServer svr = server(3);
		try {
			badLogin(svr);
			badLogin(svr);
			try (CommandClient client = ServerTestSupport.connect(svr)) {
				assertTrue(client.executeCommand(ServerTestSupport.LOGIN, "alice", "secret").isPositive());
			}
			badLogin(svr);
			badLogin(svr);
			assertEquals(0, svr.getLoginBans().bannedFor(InetAddress.getLoopbackAddress()));
		} finally {
			ServerTestSupport.stop(svr);
		}
	}

	@Test
	public void logOnlyDoesNotRefuse() throws Exception {
		ParleyServer svr = server(2);
		svr.setLoginBanLogOnly(true);
		try {
			badLogin(svr);
			badLogin(svr);
			assertTrue(svr.getLoginBans().bannedFor(InetAddress.getLoopbackAddress()) > 0, "it is counted");
			try (CommandClient client = ServerTestSupport.connect(svr)) {
				assertTrue(client.executeCommand(ServerTestSupport.LOGIN, "alice", "secret").isPositive(), "but not refused");
			}
		} finally {
			ServerTestSupport.stop(svr);
		}
	}

	@Test
	public void theSettingsAreDescribed() throws Exception {
		ParleyServer svr = server(10);
		try {
			java.util.Set<String> names = new java.util.HashSet<>();
			svr.getSettingDescriptors().forEach(d -> names.add(d.getKey()));
			assertTrue(names.containsAll(java.util.List.of("loginBanFailures", "loginBanWindow", "loginBanTime", "loginBanLogOnly")), names.toString());
		} finally {
			ServerTestSupport.stop(svr);
		}
	}
}
