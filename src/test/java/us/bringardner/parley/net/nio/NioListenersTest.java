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
package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.logging.testing.ErrorsExpected;
import us.bringardner.parley.net.server.KnownSettings;
import us.bringardner.parley.net.server.ListenerInfo;
import us.bringardner.parley.net.server.ServerMain;

/**
 * A server that listens on more than one port: the listeners added in code or named by the
 * {@code listeners} setting, which one a connection came in on, what a listener that can't open
 * or fails does, and the limit of one listener. A server with no listener but its own works as before.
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
public class NioListenersTest {

	private static final String KEYSTORE = "/test-keystore.p12";
	private static final String PASSWORD = "changeit";

	private NioServer server;
	private final List<String> systemProperties = new ArrayList<String>();

	@AfterEach
	public void tearDown() throws InterruptedException {
		if( server != null ) {
			server.stop(5000, false);
		}
		for (String name : systemProperties) {
			System.clearProperty(name);
		}
	}

	/** Greets with the name of the listener the connection came in on, and whether it is secure; echoes lines */
	private static class Greeter implements INioHandler {
		@Override
		public void onConnect(INioConnection connection) throws Exception {
			NioListener l = connection.getListener();
			connection.writeLine("220 "+(l == null ? "none" : l.getName())+" secure="+connection.isSecure());
		}

		@Override
		public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			connection.writeLine("echo "+LineFrameDecoder.toString(frame));
		}
	}

	private NioServer newServer() {
		NioServer ret = new NioServer(0, "nio-listeners-"+System.nanoTime());
		ret.setHandlerFactory(Greeter::new);
		ret.setDecoderFactory(LineFrameDecoder::new);
		ret.setBindAddr(InetAddress.getLoopbackAddress());
		return ret;
	}

	private void useSystemProperty(String name, String value) {
		System.setProperty(name, value);
		systemProperties.add(name);
	}

	private static BufferedReader reader(Socket s) throws IOException {
		s.setSoTimeout(5000);
		return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
	}

	/** @return the greeting a plain connection to the port gets */
	private static String greeting(int port) throws IOException {
		try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
			return reader(s).readLine();
		}
	}

	/** @return the greeting a TLS connection to the port gets, the certificate is trusted */
	private static String tlsGreeting(int port) throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		try (InputStream in = NioListenersTest.class.getResourceAsStream(KEYSTORE)) {
			ks.load(in, PASSWORD.toCharArray());
		}
		TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(ks);
		SSLContext ctx = SSLContext.getInstance("TLS");
		ctx.init(null, tmf.getTrustManagers(), null);
		try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(InetAddress.getLoopbackAddress(), port)) {
			s.setSoTimeout(5000);
			s.startHandshake();
			return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
		}
	}

	private static int freePort() throws IOException {
		try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			return s.getLocalPort();
		}
	}

	private static void useTestKeyStore(NioServer s) {
		s.setKeyStoreType("PKCS12");
		s.setKeyStoreFileName(KEYSTORE);
		s.setKeyStorePassword(PASSWORD);
	}

	private static Map<String, ListenerInfo> byName(List<ListenerInfo> infos) {
		Map<String, ListenerInfo> ret = new HashMap<String, ListenerInfo>();
		for (ListenerInfo i : infos) {
			ret.put(i.getName(), i);
		}
		return ret;
	}

	private static void waitFor(java.util.function.BooleanSupplier condition, String what) throws InterruptedException {
		long end = System.currentTimeMillis()+5000;
		while( !condition.getAsBoolean() ) {
			assertTrue(System.currentTimeMillis() < end, "Timed out waiting for "+what);
			Thread.sleep(20);
		}
	}

	/** With no added listener and no setting the server is what it always was: one port, its own */
	@Test
	public void aServerWithoutListenersHasOnlyItsOwn() throws Exception {
		server = newServer();
		server.startAndWait(5000);

		List<ListenerInfo> infos = server.getListenerInfo();
		assertEquals(1, infos.size());
		ListenerInfo main = infos.get(0);
		assertEquals(NioListener.MAIN, main.getName());
		assertEquals(server.getLocalPort(), main.getPort());
		assertFalse(main.isSecure());
		assertTrue(main.isOpen());
		assertEquals("220 main secure=false", greeting(server.getLocalPort()));
		assertEquals(1, server.getListeners().size());
	}

	@Test
	public void anAddedListenerAcceptsAndTheConnectionKnowsWhichOne() throws Exception {
		server = newServer();
		server.addListener("second", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);

		Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
		assertEquals(2, infos.size());
		int main = infos.get("main").getPort();
		int second = infos.get("second").getPort();
		assertTrue(main != second && second > 0);
		assertEquals(server.getLocalPort(), main, "getLocalPort is still the server's own port");
		assertEquals("220 main secure=false", greeting(main));
		assertEquals("220 second secure=false", greeting(second));
	}

	@Test
	public void theListenersSettingAddsListenersInTheOrderGiven() throws Exception {
		server = newServer();
		server.setListenersSetting("a,0,127.0.0.1,false, b ,0,,false");
		server.startAndWait(5000);

		List<ListenerInfo> infos = server.getListenerInfo();
		assertEquals(3, infos.size());
		assertEquals("main", infos.get(0).getName());
		assertEquals("a", infos.get(1).getName());
		assertEquals("127.0.0.1", infos.get(1).getAddress());
		assertEquals("b", infos.get(2).getName());
		assertEquals("*", infos.get(2).getAddress(), "no address is all of them");
		assertEquals("220 a secure=false", greeting(infos.get(1).getPort()));
		assertEquals("220 b secure=false", greeting(infos.get(2).getPort()));
	}

	@Test
	public void theListenersPropertyIsReadAtStart() throws Exception {
		server = newServer();
		useSystemProperty(server.propertyName(NioServer.PROPERTY_LISTENERS), "viaProperty,0,127.0.0.1,false");
		server.startAndWait(5000);
		assertEquals("220 viaProperty secure=false", greeting(byName(server.getListenerInfo()).get("viaProperty").getPort()));
	}

	/** The own port plain and a secure listener: the connection is TLS from the first byte on the one that is secure */
	@Test
	public void aPlainPortAndATlsPortOfOneServer() throws Exception {
		server = newServer();
		useTestKeyStore(server);
		server.addListener("tls", 0, InetAddress.getLoopbackAddress(), true);
		server.startAndWait(5000);

		Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
		assertFalse(infos.get("main").isSecure());
		assertTrue(infos.get("tls").isSecure());
		assertEquals("220 main secure=false", greeting(infos.get("main").getPort()));
		assertEquals("220 tls secure=true", tlsGreeting(infos.get("tls").getPort()));
	}

	/** A TLS-only server is the own port made secure: nothing else is needed */
	@Test
	public void aTlsOnlyServerIsItsOwnPortSecure() throws Exception {
		server = newServer();
		useTestKeyStore(server);
		server.setSecure(true);
		server.startAndWait(5000);
		assertEquals(1, server.getListenerInfo().size());
		assertTrue(server.getListenerInfo().get(0).isSecure());
		assertEquals("220 main secure=true", tlsGreeting(server.getLocalPort()));
	}

	/** The same port on two addresses is allowed: the names tell the listeners apart */
	@Test
	public void theSamePortOnTwoAddresses() throws Exception {
		InetAddress v6 = InetAddress.getByName("::1");
		boolean usable;
		try (ServerSocket probe = new ServerSocket(0, 1, v6)) {
			usable = true;
		} catch (IOException e) {
			usable = false;
		}
		Assumptions.assumeTrue(usable, "no IPv6 loopback on this machine");

		int port = freePort();
		server = newServer();
		server.setPort(port);
		server.setBindAddr(InetAddress.getByName("127.0.0.1"));
		server.addListener("v6", port, v6, false);
		server.startAndWait(5000);

		assertEquals("220 main secure=false", greeting(port));
		try (Socket s = new Socket(v6, port)) {
			assertEquals("220 v6 secure=false", reader(s).readLine());
		}
	}

	@Test
	@ErrorsExpected
	public void aRequiredListenerThatCantOpenStopsTheStart() throws Exception {
		int mainPort = freePort();
		try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			server = newServer();
			server.setPort(mainPort);
			server.addListener("busy", taken.getLocalPort(), InetAddress.getLoopbackAddress(), false);

			IOException e = assertThrows(IOException.class, () -> server.startAndWait(5000));
			assertTrue(e.getMessage().contains("busy"), e.getMessage());
			assertTrue(e.getMessage().contains(String.valueOf(taken.getLocalPort())), e.getMessage());
			waitFor(() -> !server.isRunning(), "the server to stop");
			assertThrows(IOException.class, () -> new Socket(InetAddress.getLoopbackAddress(), mainPort).close(),
					"the own listener that did open was closed again");
			assertEquals(-1, server.getLocalPort());
		}
	}

	@Test
	@ErrorsExpected
	public void anOptionalListenerThatCantOpenIsDownAndTheRestRun() throws Exception {
		try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			server = newServer();
			server.addListener("busy", taken.getLocalPort(), InetAddress.getLoopbackAddress(), false).setRequired(false);
			server.addListener("fine", 0, InetAddress.getLoopbackAddress(), false);
			server.startAndWait(5000);

			Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
			assertTrue(infos.get("main").isOpen());
			assertFalse(infos.get("busy").isOpen());
			assertTrue(infos.get("fine").isOpen());
			assertEquals("220 main secure=false", greeting(infos.get("main").getPort()));
			assertEquals("220 fine secure=false", greeting(infos.get("fine").getPort()));
		}
	}

	/** optional is also a setting named for the listener */
	@Test
	@ErrorsExpected
	public void optionalCanBeSetByProperty() throws Exception {
		try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			server = newServer();
			useSystemProperty(server.propertyName("listener.busy.optional"), "true");
			server.setListenersSetting("busy,"+taken.getLocalPort()+",127.0.0.1,false");
			server.startAndWait(5000);
			assertFalse(byName(server.getListenerInfo()).get("busy").isOpen());
			assertEquals("220 main secure=false", greeting(server.getLocalPort()));
		}
	}

	@Test
	@ErrorsExpected
	public void theOwnListenerCantBeOptional() throws Exception {
		try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			server = newServer();
			server.setPort(taken.getLocalPort());
			useSystemProperty(server.propertyName("listener.main.optional"), "true");
			assertThrows(IOException.class, () -> server.startAndWait(5000));
		}
	}

	/** A key store that can't be used is found when the server starts, whichever listener needs it */
	@Test
	@ErrorsExpected
	public void aKeyStoreThatCantBeUsedRefusesTheStart() throws Exception {
		server = newServer();
		useTestKeyStore(server);
		server.setKeyStorePassword("wrong");
		server.addListener("tls", 0, InetAddress.getLoopbackAddress(), true);
		IOException e = assertThrows(IOException.class, () -> server.startAndWait(5000));
		assertTrue(e.getMessage().contains("key store"), e.getMessage());
		assertEquals(-1, server.getLocalPort());
	}

	/** As a secure server with no key store is refused at start, so is a secure listener: it could never complete a handshake */
	@Test
	@ErrorsExpected
	public void aSecureListenerWithNoKeyStoreIsAFailedListener() throws Exception {
		server = newServer();
		server.addListener("tls", 0, InetAddress.getLoopbackAddress(), true);
		IOException e = assertThrows(IOException.class, () -> server.startAndWait(5000));
		assertTrue(e.getMessage().contains("tls"), e.getMessage());
		assertTrue(e.getMessage().contains("no key store is set"), e.getMessage());
		assertEquals(-1, server.getLocalPort());
	}

	/** An optional secure listener with no key store is down, the rest run */
	@Test
	@ErrorsExpected
	public void anOptionalSecureListenerWithNoKeyStoreIsDown() throws Exception {
		server = newServer();
		server.addListener("tls", 0, InetAddress.getLoopbackAddress(), true).setRequired(false);
		server.startAndWait(5000);
		assertFalse(byName(server.getListenerInfo()).get("tls").isOpen());
		assertEquals("220 main secure=false", greeting(server.getLocalPort()));
	}

	@Test
	public void badListenersSettingsAreRefused() {
		server = newServer();
		String[] bad = {
			"a,1,,false,b,2,,false,c",
			"a,x,,false",
			"a,70000,,false",
			"a,0,,maybe",
			",0,,false",
			"main,0,,false",
			"a b,0,,false",
			"a,0,,false,a,0,,false",
			"a,0,no.such.host.invalid,false",
		};
		for (String text : bad) {
			assertThrows(IllegalArgumentException.class, () -> server.setListenersSetting(text), text);
		}
		assertEquals("", server.getListenersSetting(), "a refused value changes nothing");
	}

	@Test
	@ErrorsExpected
	public void aBadListenersPropertyStopsTheStartWithAMessage() throws Exception {
		server = newServer();
		useSystemProperty(server.propertyName(NioServer.PROPERTY_LISTENERS), "a,0,127.0.0.1");
		IOException e = assertThrows(IOException.class, () -> server.startAndWait(5000));
		assertTrue(e.getMessage().contains(NioServer.PROPERTY_LISTENERS), e.getMessage());
	}

	@Test
	public void theListenersSettingIsCheckedWithTheOthers() {
		server = newServer();
		Map<String, String> values = new HashMap<String, String>();
		values.put(server.propertyName(NioServer.PROPERTY_LISTENERS), "a,0,,false,a,0,,false");
		assertEquals(1, server.validateSettings(values).stream().filter(p -> p.getKey().endsWith(NioServer.PROPERTY_LISTENERS)).count());
		values.put(server.propertyName(NioServer.PROPERTY_LISTENERS), "a,0,,false,b,0,,true");
		assertTrue(server.validateSettings(values).isEmpty());
	}

	/** The start-up check of unknown settings knows the listeners' names, so none is reported as a typo */
	@Test
	public void theListenerSettingsAreKnown() throws Exception {
		KnownSettings known = KnownSettings.load().addPrefix("parley.example");
		assertTrue(known.isKnown("parley.example.listeners"));
		assertTrue(known.isKnown("parley.example.listener.tls.maxConnections"));
		assertTrue(known.isKnown("parley.example.listener.main.optional"));
		assertTrue(known.isKnown("parley.example.listenerRetryInterval"));
		assertTrue(known.isKnown("parley.example.listener.tls.retryInterval"));
		assertFalse(known.isKnown("parley.example.listener.tls.maxConnection"));
	}

	@Test
	public void addListenerChecksItsArguments() throws Exception {
		server = newServer();
		assertThrows(IllegalArgumentException.class, () -> server.addListener("main", 0, null, false));
		assertThrows(IllegalArgumentException.class, () -> server.addListener("", 0, null, false));
		assertThrows(IllegalArgumentException.class, () -> server.addListener("x", -1, null, false));
		server.addListener("x", 0, null, false);
		assertThrows(IllegalArgumentException.class, () -> server.addListener("x", 0, null, false));
		server.addListener("y", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		assertThrows(IllegalStateException.class, () -> server.addListener("z", 0, null, false));
	}

	/** A listener's own maximum leaves the others, and the server's, alone */
	@Test
	public void theMaximumOfOneListenerLimitsOnlyThatListener() throws Exception {
		server = newServer();
		server.addListener("plain", 0, InetAddress.getLoopbackAddress(), false).setMaxConnections(1);
		server.startAndWait(5000);
		Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
		int plain = infos.get("plain").getPort();
		int main = infos.get("main").getPort();

		try (Socket first = new Socket(InetAddress.getLoopbackAddress(), plain)) {
			assertEquals("220 plain secure=false", reader(first).readLine());
			// the second is refused: closed without a greeting
			try (Socket second = new Socket(InetAddress.getLoopbackAddress(), plain)) {
				assertNull(reader(second).readLine(), "closed with no greeting");
			}
			// the own listener has no maximum of its own
			assertEquals("220 main secure=false", greeting(main));
			assertEquals(1, byName(server.getListenerInfo()).get("plain").getConnections());
		}
		waitFor(() -> byName(server.getListenerInfo()).get("plain").getConnections() == 0, "the place to be given back");
		assertEquals("220 plain secure=false", greeting(plain), "a place is free again");
		assertEquals(1, byName(server.getListenerInfo()).get("plain").getMaxConnections());
	}

	@Test
	public void theMaximumCanBeAPropertyNamedForTheListener() throws Exception {
		server = newServer();
		useSystemProperty(server.propertyName("listener.main.maxConnections"), "1");
		server.startAndWait(5000);
		try (Socket first = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
			assertEquals("220 main secure=false", reader(first).readLine());
			try (Socket second = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
				assertNull(reader(second).readLine());
			}
		}
	}

	/** The server's own maximum counts every listener together */
	@Test
	public void theServersMaximumCountsEveryListener() throws Exception {
		server = newServer();
		server.setMaxConnections(1);
		server.addListener("other", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
		try (Socket first = new Socket(InetAddress.getLoopbackAddress(), infos.get("main").getPort())) {
			assertEquals("220 main secure=false", reader(first).readLine());
			try (Socket second = new Socket(InetAddress.getLoopbackAddress(), infos.get("other").getPort())) {
				assertNull(reader(second).readLine(), "the server has its one connection");
			}
		}
	}

	/** An accept that fails with the channel still open pauses that listener, the others go on accepting */
	@Test
	@ErrorsExpected
	public void anAcceptErrorPausesOnlyThatListener() throws Exception {
		AtomicReference<ServerSocketChannel> failing = new AtomicReference<ServerSocketChannel>();
		AtomicReference<Boolean> failed = new AtomicReference<Boolean>(false);
		server = new NioServer(0, "nio-listeners-"+System.nanoTime()) {
			@Override
			SocketChannel accept(ServerSocketChannel ch) throws IOException {
				if( ch == failing.get() && !failed.getAndSet(true) ) {
					throw new IOException("Too many open files");
				}
				return super.accept(ch);
			}
		};
		server.setHandlerFactory(Greeter::new);
		server.setDecoderFactory(LineFrameDecoder::new);
		server.setBindAddr(InetAddress.getLoopbackAddress());
		NioListener slow = server.addListener("slow", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		failing.set(slow.channel);

		try (Socket waiting = new Socket(InetAddress.getLoopbackAddress(), slow.getLocalPort())) {
			waitFor(() -> failed.get(), "the accept to fail");
			long start = System.currentTimeMillis();
			assertEquals("220 main secure=false", greeting(server.getLocalPort()));
			assertTrue(System.currentTimeMillis()-start < NioServer.ACCEPT_ERROR_PAUSE, "the own listener did not wait");
			// the paused one accepts again when its pause is over
			assertEquals("220 slow secure=false", reader(waiting).readLine());
		}
	}

	/** A required listener whose channel is closed under it stops the server, as the own listener always has */
	@Test
	@ErrorsExpected
	public void aRequiredListenerThatFailsStopsTheServer() throws Exception {
		AtomicReference<ServerSocketChannel> failing = new AtomicReference<ServerSocketChannel>();
		server = failingServer(failing);
		NioListener l = server.addListener("req", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		failing.set(l.channel);

		try (Socket s = new Socket(InetAddress.getLoopbackAddress(), l.getLocalPort())) {
			waitFor(() -> !server.isRunning(), "the server to stop");
		}
	}

	@Test
	@ErrorsExpected
	public void anOptionalListenerThatFailsIsDownAndTheRestRun() throws Exception {
		AtomicReference<ServerSocketChannel> failing = new AtomicReference<ServerSocketChannel>();
		server = failingServer(failing);
		NioListener l = server.addListener("opt", 0, InetAddress.getLoopbackAddress(), false);
		l.setRequired(false);
		server.startAndWait(5000);
		failing.set(l.channel);

		try (Socket s = new Socket(InetAddress.getLoopbackAddress(), l.getLocalPort())) {
			waitFor(() -> !byName(server.getListenerInfo()).get("opt").isOpen(), "the listener to go down");
		}
		assertTrue(server.isRunning());
		assertEquals("220 main secure=false", greeting(server.getLocalPort()));
	}

	/** An optional listener that could not open is opened again, with no restart, when the retry interval has passed */
	@Test
	@ErrorsExpected
	public void anOptionalListenerThatCantOpenIsOpenedAgainWhenItsPortIsFree() throws Exception {
		ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		try {
			int port = taken.getLocalPort();
			server = newServer();
			server.setListenerRetryInterval(100);
			server.addListener("late", port, InetAddress.getLoopbackAddress(), false).setRequired(false);
			server.startAndWait(5000);
			assertFalse(byName(server.getListenerInfo()).get("late").isOpen());

			// still taken: it stays down, and the server goes on
			Thread.sleep(350);
			assertFalse(byName(server.getListenerInfo()).get("late").isOpen());
			assertEquals("220 main secure=false", greeting(server.getLocalPort()));

			taken.close();
			waitFor(() -> byName(server.getListenerInfo()).get("late").isOpen(), "the listener to open again");
			assertEquals("220 late secure=false", greeting(port));
			assertEquals(0, server.getListeners().get(1).downSince);
		} finally {
			taken.close();
		}
	}

	/** An optional listener that failed after it started is opened again too */
	@Test
	@ErrorsExpected
	public void anOptionalListenerThatFailedAfterTheStartIsOpenedAgain() throws Exception {
		AtomicReference<ServerSocketChannel> failing = new AtomicReference<ServerSocketChannel>();
		server = failingServer(failing);
		server.setListenerRetryInterval(100);
		int port = freePort();
		NioListener l = server.addListener("opt", port, InetAddress.getLoopbackAddress(), false);
		l.setRequired(false);
		server.startAndWait(5000);
		ServerSocketChannel first = l.channel;
		failing.set(first);

		try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
			waitFor(() -> l.channel != null && l.channel != first && l.isOpen(), "the listener to open again");
		}
		assertEquals("220 opt secure=false", greeting(port));
		assertTrue(server.isRunning());
	}

	/** A retry interval of 0 leaves the listener down until the server restarts */
	@Test
	@ErrorsExpected
	public void aRetryIntervalOfZeroNeverOpensTheListenerAgain() throws Exception {
		ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		try {
			server = newServer();
			server.setListenerRetryInterval(100);
			NioListener l = server.addListener("never", taken.getLocalPort(), InetAddress.getLoopbackAddress(), false);
			l.setRequired(false);
			l.setRetryInterval(0);
			server.startAndWait(5000);
			taken.close();
			Thread.sleep(600);
			assertFalse(l.isOpen(), "the listener's own interval of 0 beats the server's 100 ms");
		} finally {
			taken.close();
		}
	}

	/** The failure that is the same as the last is not an error in the log again, a different one is */
	@Test
	public void onlyANewKindOfFailureIsWorthAnError() {
		server = newServer();
		server.setListenerRetryInterval(100);
		NioListener l = server.addListener("n", 0, null, false);
		assertTrue(l.markDown("address in use", 1000), "the first");
		assertEquals(1100, l.nextRetry);
		assertFalse(l.markDown("address in use", 1100), "the same again");
		assertEquals(1200, l.nextRetry);
		assertTrue(l.markDown("permission denied", 1200), "a different one");
		assertEquals(1000, l.downSince, "down since the first failure");
		assertEquals(500, l.markUp(1500), "how long it was down");
		assertEquals(0, l.downSince);
		assertEquals(0, l.nextRetry);
		assertTrue(l.markDown("address in use", 2000), "a failure after it came back is new again");
	}

	/** The interval: the server's setting or property, and a listener's own */
	@Test
	public void theRetryIntervalComesFromTheServerOrTheListener() {
		server = newServer();
		assertEquals(NioServer.DEFAULT_LISTENER_RETRY_INTERVAL, server.getListenerRetryInterval());
		assertEquals(60000, server.addListener("a", 0, null, false).getRetryInterval());

		NioServer other = newServer();
		useSystemProperty(other.propertyName(NioServer.PROPERTY_LISTENER_RETRY_INTERVAL), "2s");
		useSystemProperty(other.propertyName("listener.b.retryInterval"), "3s");
		assertEquals(2000, other.getListenerRetryInterval());
		assertEquals(2000, other.addListener("a", 0, null, false).getRetryInterval());
		NioListener b = other.addListener("b", 0, null, false);
		assertEquals(3000, b.getRetryInterval());
		b.setRetryInterval(500);
		assertEquals(500, b.getRetryInterval(), "set in code wins");
	}

	/** A server whose accept fails as if the listener's channel had been closed */
	private static NioServer failingServer(AtomicReference<ServerSocketChannel> failing) {
		NioServer ret = new NioServer(0, "nio-listeners-"+System.nanoTime()) {
			@Override
			SocketChannel accept(ServerSocketChannel ch) throws IOException {
				if( ch == failing.get() ) {
					throw new ClosedChannelException();
				}
				return super.accept(ch);
			}
		};
		ret.setHandlerFactory(Greeter::new);
		ret.setDecoderFactory(LineFrameDecoder::new);
		ret.setBindAddr(InetAddress.getLoopbackAddress());
		return ret;
	}

	@Test
	public void stoppingClosesEveryListener() throws Exception {
		server = newServer();
		server.addListener("second", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
		int main = infos.get("main").getPort();
		int second = infos.get("second").getPort();

		server.stop(5000, false);
		assertThrows(IOException.class, () -> new Socket(InetAddress.getLoopbackAddress(), main).close());
		assertThrows(IOException.class, () -> new Socket(InetAddress.getLoopbackAddress(), second).close());
		for (ListenerInfo i : server.getListenerInfo()) {
			assertFalse(i.isOpen(), i.toString());
		}
	}

	/** A server restarts with the same listeners */
	@Test
	public void theListenersOpenAgainAtARestart() throws Exception {
		server = newServer();
		server.addListener("second", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		server.stop(5000, false);
		server.startAndWait(5000);
		Map<String, ListenerInfo> infos = byName(server.getListenerInfo());
		assertEquals("220 main secure=false", greeting(infos.get("main").getPort()));
		assertEquals("220 second secure=false", greeting(infos.get("second").getPort()));
	}

	@Test
	public void theServiceReportsTheListeners() throws Exception {
		server = newServer();
		server.addListener("second", 0, InetAddress.getLoopbackAddress(), false);
		server.startAndWait(5000);
		ServerMain.Service service = ServerMain.service(server, "test");
		assertEquals(server.getLocalPort(), service.port());
		assertEquals(2, service.listeners().size());
		assertEquals("main", service.listeners().get(0).getName());
		assertNotNull(service.listeners().get(1).getAddress());
	}

	/** A Service that says nothing about listeners has none: existing implementations are unchanged */
	@Test
	public void aServiceThatDoesntSayHasNoListeners() {
		ServerMain.Service service = new ServerMain.Service() {
			@Override
			public String name() {
				return "plain";
			}

			@Override
			public void startAndWait(long timeoutMillis) {
			}

			@Override
			public int port() {
				return 0;
			}

			@Override
			public void stop(long timeoutMillis) {
			}

			@Override
			public void awaitStop() {
			}
		};
		assertTrue(service.listeners().isEmpty());
	}
}
