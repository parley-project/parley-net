package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubFrame;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.net.IConnection;
import us.bringardner.parley.net.ServerTestSupport;

/**
 * ParleyServer: the behaviour of listeners, admission, the login limits and the idle time,
 * on a hub. The processor is a line protocol (LOGIN, ECHO, STREAM).
 */
@Tag("smoke")
public class ParleyServerTest {

	private static final int DELAY = 300;

	private ParleyServer server;
	private Set<Thread> threadsBefore;

	@BeforeEach
	public void remember() {
		threadsBefore = Thread.getAllStackTraces().keySet();
	}

	@AfterEach
	public void tearDown() throws Exception {
		if( server != null ) {
			server.stop(5000, false);
			assertEquals(0, server.getConnectionCount(), "the server has no connections after it stopped");
		}
		// no thread of the server or of its hub is left
		long end = System.currentTimeMillis()+5000;
		String left = "";
		while( System.currentTimeMillis() < end ) {
			left = leftThreads();
			if( left.isEmpty() ) {
				break;
			}
			Thread.sleep(20);
		}
		assertEquals("", left, "threads left behind");
	}

	private String leftThreads() {
		StringBuilder b = new StringBuilder();
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			if( !threadsBefore.contains(t) && t.isAlive() && isOurs(t) ) {
				b.append(t.getName()).append(' ');
			}
		}
		return b.toString().trim();
	}

	private boolean isOurs(Thread t) {
		String n = t.getName();
		return n.startsWith("pserver-") || n.contains("reactor") || n.contains("Acceptor") || n.contains("hub") || n.contains("listener-retry");
	}

	/** LOGIN user password, ECHO text, REFUSE, WHO: a processor that is given the connection's events */
	private static final class Lines extends AbstractEventProcessor {
		private static final long serialVersionUID = 1L;

		@Override
		public void setConnection(IConnection connection) {
			super.setConnection(connection);
			getHubConnection().setDecoder(ParleyServerTest::line);
		}

		@Override
		public void onConnect(HubConnection c) {
			send(c, "220 ready");
		}

		@Override
		public void onMessage(HubConnection c, Object message) {
			String[] words = message.toString().split(" ");
			if( words[0].equals("LOGIN") && words.length == 3 ) {
				AuthenticationResult result = authenticate(new PasswordCredential(words[1], words[2].toCharArray(), getRequester()));
				send(c, result.getStatus() == AuthenticationResult.Status.AUTHENTICATED ? "200 ok" : "500 failed");
			} else if( words[0].equals("REFUSE") ) {
				refuseLogin("refused before the registry");
				send(c, "500 refused");
			} else if( words[0].equals("WHO") ) {
				send(c, "200 "+(getPrincipal() == null ? "nobody" : getPrincipal().getName()));
			} else {
				send(c, "200 "+String.join(" ", words));
			}
		}

		@Override
		public void onTooManyLoginFailures(HubConnection c) {
			send(c, "421 goodbye");
		}

		@Override
		public void onIdle(HubConnection c) {
			send(c, "421 idle");
		}
	}

	private static HubFrame line(byte[] data, int length) {
		for (int i = 0; i < length-1; i++) {
			if( data[i] == '\r' && data[i+1] == '\n' ) {
				return new HubFrame(new String(data, 0, i, StandardCharsets.UTF_8), i+2);
			}
		}
		return null;
	}

	private static void send(HubConnection c, String text) {
		try {
			c.write((text+"\r\n").getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private ParleyServer newServer() {
		server = new ParleyServer(0, "pserver-"+System.nanoTime());
		server.setProcessorFactory(Lines::new);
		server.setUserRegistry(ServerTestSupport.registry("alice, secret, echo"));
		server.setMaxLoginAttempts(3);
		server.setLoginFailureDelay(DELAY);
		return server;
	}

	private Socket connect(ParleyServer s) throws IOException {
		Socket socket = new Socket("localhost", s.getLocalPort());
		socket.setSoTimeout(5000);
		return socket;
	}

	private Socket start(int loginTimeLimit) throws IOException {
		newServer();
		server.setLoginTimeLimit(loginTimeLimit);
		server.startAndWait(5000);
		return connect(server);
	}

	private static BufferedReader reader(Socket socket) throws IOException {
		return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
	}

	private static String send(Socket socket, BufferedReader in, String line) throws IOException {
		OutputStream out = socket.getOutputStream();
		out.write((line+"\r\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
		return in.readLine();
	}

	private static long timedLogin(Socket socket, BufferedReader in, String password, String expected) throws IOException {
		long start = System.currentTimeMillis();
		assertEquals(expected, send(socket, in, "LOGIN alice "+password));
		return System.currentTimeMillis()-start;
	}

	private static void waitFor(BooleanSupplier condition, String what) throws InterruptedException {
		long end = System.currentTimeMillis()+5000;
		while( !condition.getAsBoolean() ) {
			assertTrue(System.currentTimeMillis() < end, "timed out waiting for "+what);
			Thread.sleep(10);
		}
	}

	@Test
	public void servesAConnectionAndListsIt() throws Exception {
		try (Socket socket = start(0)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			assertEquals("200 ECHO hi", send(socket, in, "ECHO hi"));
			assertEquals("200 nobody", send(socket, in, "WHO"));
			timedLogin(socket, in, "secret", "200 ok");
			assertEquals("200 alice", send(socket, in, "WHO"));
			assertEquals(1, server.getConnectionCount());
			assertEquals(1, server.getConnectionList().size());
			assertEquals("alice", server.getConnectionList().get(0).getUser());
			assertEquals(1, server.getListenerInfo().get(0).getConnections());
		}
		waitFor(() -> server.getConnectionCount() == 0, "the connection to be forgotten");
		waitFor(() -> server.getListenerInfo().get(0).getConnections() == 0, "the listener to count it out");
	}

	@Test
	public void refusalsAreHeldAndCounted() throws Exception {
		try (Socket socket = start(0)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			assertTrue(timedLogin(socket, in, "wrong", "500 failed") >= DELAY-20, "held");
			assertTrue(timedLogin(socket, in, "wrong", "500 failed") >= DELAY-20);
			assertTrue(timedLogin(socket, in, "secret", "200 ok") < DELAY, "not held");
			timedLogin(socket, in, "wrong", "500 failed");
			timedLogin(socket, in, "wrong", "500 failed");
			assertEquals("200 ECHO still here", send(socket, in, "ECHO still here"));
		}
	}

	@Test
	public void pipelinedGuessesWaitEachTime() throws Exception {
		try (Socket socket = start(0)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			long start = System.currentTimeMillis();
			OutputStream out = socket.getOutputStream();
			out.write("LOGIN alice a\r\nLOGIN alice b\r\n".getBytes(StandardCharsets.UTF_8));
			out.flush();
			assertEquals("500 failed", in.readLine());
			assertEquals("500 failed", in.readLine());
			assertTrue(System.currentTimeMillis()-start >= 2*DELAY-40, "each guess waited");
		}
	}

	@Test
	public void tooManyClosesAfterTheReply() throws Exception {
		try (Socket socket = start(0)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			timedLogin(socket, in, "wrong", "500 failed");
			timedLogin(socket, in, "wrong", "500 failed");
			timedLogin(socket, in, "wrong", "500 failed");
			assertEquals("421 goodbye", in.readLine());
			assertNull(in.readLine(), "closed");
		}
	}

	@Test
	public void aRefusalByTheProtocolIsHeldAndCounted() throws Exception {
		try (Socket socket = start(0)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			long start = System.currentTimeMillis();
			assertEquals("500 refused", send(socket, in, "REFUSE"));
			assertTrue(System.currentTimeMillis()-start >= DELAY-20, "held");
			timedLogin(socket, in, "wrong", "500 failed");
			assertEquals("500 refused", send(socket, in, "REFUSE"));
			assertEquals("421 goodbye", in.readLine());
			assertNull(in.readLine(), "closed after the third refusal");
		}
	}

	@Test
	public void loginTimeLimit() throws Exception {
		try (Socket socket = start(300)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			long start = System.currentTimeMillis();
			assertNull(in.readLine(), "closed");
			assertTrue(System.currentTimeMillis()-start < 3000);
		}
		server.stop(5000, false);
		try (Socket socket = start(300)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			timedLogin(socket, in, "secret", "200 ok");
			Thread.sleep(600);
			assertEquals("200 ECHO logged in", send(socket, in, "ECHO logged in"), "stays open");
		}
	}

	@Test
	public void anIdleConnectionIsToldAndClosed() throws Exception {
		newServer();
		server.setMaxIdleTime(300);
		server.startAndWait(5000);
		try (Socket socket = connect(server)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			assertEquals("421 idle", in.readLine());
			assertNull(in.readLine(), "closed");
		}
	}

	@Test
	public void theServersOwnLimitAnswersBusyAndGivesTheSlotBack() throws Exception {
		newServer();
		server.setMaxConnections(1);
		server.startAndWait(5000);
		try (Socket first = connect(server)) {
			BufferedReader in = reader(first);
			assertEquals("220 ready", in.readLine());
			try (Socket second = connect(server)) {
				// the busy reply, if the server has one, then closed: never the greeting
				String got = reader(second).readLine();
				assertTrue(got == null || !got.equals("220 ready"), "refused: "+got);
			}
			assertEquals(1, server.getConnectionCount());
		}
		waitFor(() -> server.getConnectionCount() == 0, "the first connection to be forgotten");
		try (Socket third = connect(server)) {
			assertEquals("220 ready", reader(third).readLine(), "the slot was given back");
		}
	}

	@Test
	public void anExtraListenerHasItsOwnLimit() throws Exception {
		newServer();
		ParleyListener extra = server.addListener("extra", 0, null, false);
		extra.setMaxConnections(1);
		server.startAndWait(5000);
		assertEquals(2, server.getListenerInfo().size());
		int port = extra.getLocalPort();
		assertTrue(port > 0);
		try (Socket a = new Socket("localhost", port)) {
			a.setSoTimeout(5000);
			assertEquals("220 ready", reader(a).readLine());
			try (Socket b = new Socket("localhost", port)) {
				b.setSoTimeout(5000);
				String got = reader(b).readLine();
				assertTrue(got == null || !got.equals("220 ready"), "refused: "+got);
			}
			// the server's own port is not limited by it
			try (Socket c = connect(server)) {
				assertEquals("220 ready", reader(c).readLine());
			}
		}
	}

	/** the listeners setting is one an application is offered: a list of records, one for each port */
	@Test
	public void theListenersSettingIsDescribedAsRecordsOfPorts() throws Exception {
		newServer();
		us.bringardner.parley.core.setting.SettingDescriptor listeners = null;
		for (us.bringardner.parley.core.setting.SettingDescriptor d : server.getSettingDescriptors()) {
			if( d.getKey().equals(ParleyServer.PROPERTY_LISTENERS) ) {
				listeners = d;
			}
		}
		assertNotNull(listeners, "listeners is described");
		assertEquals(us.bringardner.parley.core.setting.SettingType.RECORDS, listeners.getType());
		java.util.List<String> keys = new java.util.ArrayList<String>();
		for (us.bringardner.parley.core.setting.SettingDescriptor f : listeners.getFields()) {
			keys.add(f.getKey());
		}
		assertEquals(java.util.List.of("name", "port", "address", "secure", "maxConnections", "required", "retryInterval", "requireTls"), keys);
		// it gives and takes the value the server reads
		listeners.apply("name=more,port=0;name=two,port=0,maxConnections=3");
		assertEquals("name=more,port=0;name=two,port=0,maxConnections=3", listeners.currentValue());
		String name = server.propertyName(ParleyServer.PROPERTY_LISTENERS);
		assertEquals(1, server.validateSettings(java.util.Map.of(name, "not,enough")).size(), "a bad value is refused once");
		assertEquals(1, server.validateSettings(java.util.Map.of(name, "name=a")).size(), "a record without a port is refused once");
		assertEquals(1, server.validateSettings(java.util.Map.of(name, "name=main,port=1")).size(), "the server's own name can't be used");
		assertEquals(0, server.validateSettings(java.util.Map.of(name, "more,0,,false")).size(), "the older form is still read");
		assertEquals(0, server.validateSettings(java.util.Map.of(name, "name=more,port=0")).size());
	}

	@Test
	public void theListenersSettingOpensMorePorts() throws Exception {
		newServer();
		server.setListenersSetting("more,0,,false");
		server.startAndWait(5000);
		ParleyListener more = server.getListeners().get(1);
		assertEquals("more", more.getName());
		try (Socket a = new Socket("localhost", more.getLocalPort())) {
			a.setSoTimeout(5000);
			assertEquals("220 ready", reader(a).readLine());
		}
	}

	@Test
	public void theNamedListenersSettingOpensMorePortsWithTheirOwnFields() throws Exception {
		newServer();
		server.setListenersSetting("name=one,port=0,maxConnections=1,required=false,retryInterval=5s; name=two,port=0,secure=false");
		server.startAndWait(5000);
		assertEquals(3, server.getListeners().size());
		ParleyListener one = server.getListeners().get(1);
		assertEquals("one", one.getName());
		assertEquals(1, one.getMaxConnections());
		assertFalse(one.isRequired());
		assertEquals(5000, one.getRetryInterval());
		ParleyListener two = server.getListeners().get(2);
		assertEquals("two", two.getName());
		assertEquals(0, two.getMaxConnections());
		assertTrue(two.isRequired());
		try (Socket a = new Socket("localhost", two.getLocalPort())) {
			a.setSoTimeout(5000);
			assertEquals("220 ready", reader(a).readLine());
		}
	}

	@Test
	public void theNamedListenersSettingIsChecked() throws Exception {
		newServer();
		String name = server.propertyName(ParleyServer.PROPERTY_LISTENERS);
		String[] bad = {
				"port=1",
				"name=a",
				"name=a,port=x",
				"name=a,port=99999",
				"name=a,port=1,secure=maybe",
				"name=a,port=1,maxConnections=-1",
				"name=a,port=1,required=sometimes",
				"name=a,port=1,retryInterval=soon",
				"name=a,port=1,colour=red",
				"name=a,port=1,port=2",
				"name=a,port=1;name=a,port=2",
				"name=main,port=1",
				"name=a,port=1,oops"
		};
		for (String value : bad) {
			assertEquals(1, server.validateSettings(java.util.Map.of(name, value)).size(), "refused: "+value);
		}
		assertEquals(0, server.validateSettings(java.util.Map.of(name, "name=a,port=1;name=b,port=2,address=127.0.0.1,secure=true,maxConnections=3,required=false,retryInterval=1m")).size());
		assertEquals(0, server.validateSettings(java.util.Map.of(name, "name=a,port=1;")).size(), "an empty port is skipped");
	}

	@Test
	public void theOlderFourFieldFormIsStillRead() throws Exception {
		newServer();
		server.setListenersSetting("a,0,,false,b,0,,false");
		assertEquals(0, server.validateSettings(java.util.Map.of(server.propertyName(ParleyServer.PROPERTY_LISTENERS), "a,0,,false,b,0,,false")).size());
		server.startAndWait(5000);
		assertEquals(3, server.getListeners().size());
		assertEquals("b", server.getListeners().get(2).getName());
	}

	@Test
	public void anAddedListenerCanBeRemovedBeforeTheServerStarts() throws Exception {
		newServer();
		server.addListener("gone", 0, null, false);
		server.addListener("kept", 0, null, false);
		assertFalse(server.removeListener("nothere"));
		assertTrue(server.removeListener("gone"));
		assertFalse(server.removeListener("gone"));
		server.addListener("gone", 0, null, false);
		assertTrue(server.removeListener("gone"));
		server.startAndWait(5000);
		assertEquals(2, server.getListeners().size());
		assertEquals("kept", server.getListeners().get(1).getName());
	}

	@Test
	public void theServersOwnListenerAndARunningServerKeepTheirListeners() throws Exception {
		newServer();
		assertThrows(IllegalArgumentException.class, () -> server.removeListener(ParleyListener.MAIN));
		server.addListener("extra", 0, null, false);
		server.startAndWait(5000);
		assertThrows(IllegalStateException.class, () -> server.removeListener("extra"));
		assertEquals(2, server.getListeners().size());
	}

	@Test
	public void aRequiredListenerThatCanNotOpenStopsTheStart() throws Exception {
		try (ServerSocket taken = new ServerSocket(0)) {
			newServer();
			server.addListener("extra", taken.getLocalPort(), null, false);
			try {
				server.startAndWait(5000);
			} catch (Exception e) {
				// the start failed
			}
			assertNotNull(server.getStartupError(), "the start failed");
			assertFalse(server.isRunning());
			assertEquals(-1, server.getLocalPort(), "the server's own listener was closed again");
		}
	}

	@Test
	public void anOptionalListenerThatCanNotOpenIsOpenedWhenItCan() throws Exception {
		int port;
		ServerSocket taken = new ServerSocket(0);
		try {
			port = taken.getLocalPort();
			newServer();
			ParleyListener extra = server.addListener("extra", port, null, false);
			extra.setRequired(false);
			extra.setRetryInterval(200);
			server.startAndWait(5000);
			assertFalse(extra.isOpen(), "down");
			try (Socket socket = connect(server)) {
				assertEquals("220 ready", reader(socket).readLine(), "the server's own port works");
			}
		} finally {
			taken.close();
		}
		waitFor(() -> server.getListeners().get(1).isOpen(), "the optional listener to open");
		try (Socket socket = new Socket("localhost", port)) {
			socket.setSoTimeout(5000);
			assertEquals("220 ready", reader(socket).readLine());
		}
	}

	@Test
	public void stoppingClosesTheConnections() throws Exception {
		Socket socket = start(0);
		try {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			server.stop(5000, false);
			assertNull(in.readLine(), "closed by the stop");
			assertEquals(0, server.getConnectionCount());
		} finally {
			socket.close();
		}
	}

	@Test
	public void noProcessorFactoryIsAStartupError() throws Exception {
		server = new ParleyServer(0, "pserver-"+System.nanoTime());
		try {
			server.startAndWait(5000);
		} catch (Exception e) {
			// expected
		}
		assertNotNull(server.getStartupError());
	}

	/** Takes the connection's input stream in the middle of its events */
	private static final class Streams extends AbstractEventProcessor {
		private static final long serialVersionUID = 1L;

		@Override
		public void setConnection(IConnection connection) {
			super.setConnection(connection);
			getHubConnection().setDecoder(ParleyServerTest::line);
		}

		@Override
		public void onMessage(HubConnection conn, Object message) {
			try {
				java.io.InputStream in = conn.getInputStream();
				byte[] b = new byte[5];
				int n = 0;
				while( n < b.length ) {
					int r = in.read(b, n, b.length-n);
					if( r < 0 ) {
						break;
					}
					n += r;
				}
				send(conn, "GOT "+new String(b, 0, n, StandardCharsets.UTF_8));
			} catch (IOException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	@Test
	public void aProcessorCanTakeTheInputStream() throws Exception {
		newServer();
		server.setProcessorFactory(Streams::new);
		server.startAndWait(5000);
		try (Socket socket = connect(server)) {
			OutputStream out = socket.getOutputStream();
			out.write("STREAM\r\nhello".getBytes(StandardCharsets.UTF_8));
			out.flush();
			assertEquals("GOT hello", reader(socket).readLine());
		}
	}

	@Test
	public void theSocketSettingsGoToTheHub() throws Exception {
		newServer();
		server.setReceiveBufferSize(65536);
		server.setSendBufferSize(65536);
		server.startAndWait(5000);
		try (Socket socket = connect(server)) {
			BufferedReader in = reader(socket);
			assertEquals("220 ready", in.readLine());
			assertEquals("200 ECHO ok", send(socket, in, "ECHO ok"));
		}
	}
}
