package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.ServerTestSupport;

/** ParleyServer serving the processors and commands of {@link AbstractCommandProcessor}, each on a thread of its own */
public class ParleyServerThreadProcessorTest {

	private static final int BIG = 3*1024*1024;

	private ParleyServer server;
	private Set<Thread> threadsBefore;
	private SSLContext trusting;

	@BeforeEach
	public void remember() throws Exception {
		threadsBefore = Thread.getAllStackTraces().keySet();
		trusting = SSLContext.getInstance("TLS");
		trusting.init(null, ServerTestSupport.trustingTestCertificate(), null);
	}

	@AfterEach
	public void tearDown() throws Exception {
		if( server != null ) {
			server.stop(5000, false);
			assertEquals(0, server.getConnectionCount(), "the server has no connections after it stopped");
		}
		long end = System.currentTimeMillis()+5000;
		String left;
		do {
			StringBuilder b = new StringBuilder();
			for (Thread t : Thread.getAllStackTraces().keySet()) {
				String n = t.getName();
				if( !threadsBefore.contains(t) && t.isAlive() && (n.startsWith("tserver") || n.startsWith("Thread-") || n.startsWith("goodbye-") || n.contains("hub")) ) {
					b.append(n).append(' ');
				}
			}
			left = b.toString();
			if( !left.isEmpty() ) {
				Thread.sleep(20);
			}
		} while( !left.isEmpty() && System.currentTimeMillis() < end );
		assertEquals("", left, "threads left behind");
	}

	private static byte[] big() {
		byte[] ret = new byte[BIG];
		new Random(1).nextBytes(ret);
		return ret;
	}

	private ParleyServer newServer() throws Exception {
		ParleyServer ret = new ParleyServer(0, "tserver");
		ret.setKeyStoreType("PKCS12");
		ret.setKeyStoreFileName(ServerTestSupport.KEYSTORE);
		ret.setKeyStorePassword(ServerTestSupport.KEYSTORE_PASSWORD);
		ret.setUserRegistry(ServerTestSupport.registry("alice, secret, echo"));
		ret.setLoginFailureDelay(10);
		Map<String, ICommand> commands = ServerTestSupport.standardCommands();
		commands.put("Who", ServerTestSupport.command("Who", false, (p, c) -> p.reply(200,
				p.getRequester().getClientAddress().getHostAddress()+" "+p.getConnection().getLocalPort()+" "+p.getConnection().isSecure())));
		commands.put("Waive", ServerTestSupport.command("Waive", false, (p, c) -> {
			p.getSession().waiveLoginTimeLimit();
			p.reply(200, "waived");
		}));
		// STARTTLS where the switch to TLS comes late: the client's first TLS bytes are already there
		commands.put("LateTls", ServerTestSupport.command("LateTls", false, (p, c) -> {
			p.reply(220, "Ready to start TLS");
			p.getConnection().flush();
			try {
				Thread.sleep(300);
			} catch (InterruptedException e) {
				throw new InterruptedIOException();
			}
			p.getConnection().negotiateSecureSocket("TLS");
		}));
		commands.put("Big", ServerTestSupport.command("Big", false, (p, c) -> {
			p.getConnection().getOutputStream().write(big());
			p.getConnection().getOutputStream().flush();
		}));
		commands.put("Raw", ServerTestSupport.command("Raw", false, (p, c) -> p.reply(200, String.valueOf(p.getConnection().getRemoteAddress()))));
		ret.setProcessorFactory(() -> new AbstractCommandProcessor() {
			private static final long serialVersionUID = 1L;

			@Override
			public String translateResponseCode(int code) {
				return "" + code;
			}

			@Override
			public ICommandFactory getCommandFactory() {
				return context -> {
					String name = context.getNextToken();
					return name == null ? null : commands.get(name);
				};
			}

			@Override
			protected void sendGreeting() throws IOException {
				reply("220 ready");
			}

			@Override
			protected void replyTooManyLoginFailures() throws IOException {
				reply("421 too many");
			}

			@Override
			public void replyClosing(CloseReason reason) throws IOException {
				reply("421 "+reason);
			}
		});
		return ret;
	}

	private void start(ParleyServer s) throws IOException {
		server = s;
		server.startAndWait(5000);
	}

	/** A client on a plain or TLS socket */
	private final class Client implements AutoCloseable {
		private Socket socket;
		private BufferedReader in;
		private OutputStream out;

		Client(int port, boolean tls) throws IOException {
			Socket s = new Socket("localhost", port);
			s.setSoTimeout(10000);
			use(tls ? secure(s) : s);
		}

		private Socket secure(Socket s) throws IOException {
			SSLSocket ret = (SSLSocket) trusting.getSocketFactory().createSocket(s, "localhost", s.getPort(), true);
			ret.startHandshake();
			return ret;
		}

		private void use(Socket s) throws IOException {
			socket = s;
			in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
			out = s.getOutputStream();
		}

		void startTls() throws IOException {
			use(secure(socket));
		}

		void send(String line) throws IOException {
			out.write((line+"\r\n").getBytes(StandardCharsets.UTF_8));
			out.flush();
		}

		String ask(String line) throws IOException {
			send(line);
			return in.readLine();
		}

		String read() throws IOException {
			return in.readLine();
		}

		@Override
		public void close() throws IOException {
			socket.close();
		}
	}

	private static void awaitNoConnections(ParleyServer s) {
		ServerTestSupport.waitFor(() -> s.getConnectionCount() == 0, 5000, "the connection is still counted");
	}

	@Test
	public void commandsRunAndTheProcessorKnowsTheClient() throws Exception {
		start(newServer());
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("200 hello there", c.ask("Echo hello there"));
			String loopback = InetAddress.getByName("localhost").getHostAddress();
			assertEquals("200 "+loopback+" "+server.getLocalPort()+" false", c.ask("Who"));
			assertEquals("200 Ok", c.ask("Login alice secret"));
			List<ParleyConnection> list = server.getConnectionList();
			assertEquals(1, list.size());
			assertTrue(list.get(0).toString().contains("alice"), list.get(0).toString());
			// two commands in one packet
			c.send("Echo one\r\nEcho two");
			assertEquals("200 one", c.read());
			assertEquals("200 two", c.read());
		}
		awaitNoConnections(server);
	}

	@Test
	public void aLargeReplyWaitsForASlowClientAndArrivesWhole() throws Exception {
		start(newServer());
		try( Socket s = new Socket("localhost", server.getLocalPort()) ) {
			s.setSoTimeout(20000);
			DataInputStream in = new DataInputStream(s.getInputStream());
			byte[] greeting = new byte["220 ready\r\n".length()];
			in.readFully(greeting);
			s.getOutputStream().write("Big\r\n".getBytes(StandardCharsets.UTF_8));
			Thread.sleep(500);
			byte[] got = new byte[BIG];
			in.readFully(got);
			assertArrayEquals(big(), got);
		}
		awaitNoConnections(server);
	}

	@Test
	public void startTls() throws Exception {
		start(newServer());
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("220 Ready to start TLS", c.ask("StartTls"));
			c.startTls();
			assertEquals("200 secured", c.ask("Echo secured"));
			assertTrue(c.ask("Who").endsWith(" true"));
		}
		awaitNoConnections(server);
	}

	@Test
	public void tlsBytesThatArriveBeforeTheServerStartsTlsAreNotLost() throws Exception {
		start(newServer());
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("220 Ready to start TLS", c.ask("LateTls"));
			c.startTls();
			assertEquals("200 secured", c.ask("Echo secured"));
			assertTrue(c.ask("Who").endsWith(" true"));
		}
		awaitNoConnections(server);
	}

	@Test
	public void clearTextSentBehindTheCommandIsNotAnsweredAfterTlsStarts() throws Exception {
		start(newServer());
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			c.send("LateTls\r\nEcho injected");
			assertEquals("220 Ready to start TLS", c.read());
			c.startTls();
			assertEquals("200 secured", c.ask("Echo secured"));
		}
		awaitNoConnections(server);
	}

	@Test
	public void aPortThatIsTlsFromTheFirstByteIsSecureAndTheOtherIsNot() throws Exception {
		ParleyServer s = newServer();
		ParleyListener tls = s.addListener("tls", 0, null, true);
		start(s);
		try( Client clear = new Client(server.getLocalPort(), false); Client secure = new Client(tls.getLocalPort(), true) ) {
			assertEquals("220 ready", clear.read());
			assertEquals("220 ready", secure.read());
			assertTrue(clear.ask("Who").endsWith(" "+server.getLocalPort()+" false"));
			assertTrue(secure.ask("Who").endsWith(" "+tls.getLocalPort()+" true"));
		}
		awaitNoConnections(server);
	}

	@Test
	public void aBannedClientGetsTheBusyReplyAndNoSession() throws Exception {
		ParleyServer s = newServer();
		s.setLoginBanFailures(2);
		s.setServerBusyMessage("421 not now");
		start(s);
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("400 User not identified", c.ask("Login alice no"));
			assertEquals("400 User not identified", c.ask("Login alice no"));
		}
		awaitNoConnections(server);
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("421 not now", c.read());
			assertNull(c.read());
		}
		awaitNoConnections(server);
	}

	@Test
	public void tooManyLoginFailuresEndTheSession() throws Exception {
		ParleyServer s = newServer();
		s.setMaxLoginAttempts(2);
		start(s);
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("400 User not identified", c.ask("Login alice no"));
			assertEquals("400 User not identified", c.ask("Login alice no"));
			assertEquals("421 too many", c.read());
			assertNull(c.read());
		}
		awaitNoConnections(server);
	}

	@Test
	public void anIdleSessionIsToldAndClosed() throws Exception {
		ParleyServer s = newServer();
		s.setMaxIdleTime(300);
		start(s);
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("421 IDLE", c.read());
			assertNull(c.read());
		}
		awaitNoConnections(server);
	}

	@Test
	public void aSessionThatDoesNotLogInInTimeIsClosed() throws Exception {
		ParleyServer s = newServer();
		s.setLoginTimeLimit(500);
		s.setLoginRequired(true);
		start(s);
		try( Client c = new Client(server.getLocalPort(), false); Client in = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			assertEquals("220 ready", in.read());
			assertEquals("200 Ok", in.ask("Login alice secret"));
			assertEquals("421 LOGIN_TIME_LIMIT", c.read());
			assertNull(c.read());
			Thread.sleep(300);
			assertEquals("200 still here", in.ask("Echo still here"));
		}
		awaitNoConnections(server);
	}

	@Test
	public void aSessionThatWaivesTheLoginLimitStaysAndAnotherDoesNot() throws Exception {
		ParleyServer s = newServer();
		s.setLoginTimeLimit(500);
		s.setLoginRequired(true);
		start(s);
		try( Client idle = new Client(server.getLocalPort(), false); Client used = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", idle.read());
			assertEquals("220 ready", used.read());
			assertEquals("200 waived", used.ask("Waive"));
			assertEquals("421 LOGIN_TIME_LIMIT", idle.read());
			assertNull(idle.read());
			Thread.sleep(300);
			assertEquals("200 still here", used.ask("Echo still here"));
		}
		awaitNoConnections(server);
	}

	@Test
	public void aStoppingServerSaysGoodbye() throws Exception {
		start(newServer());
		try( Client c = new Client(server.getLocalPort(), false) ) {
			assertEquals("220 ready", c.read());
			server.stop();
			assertEquals("421 SERVER_STOPPING", c.read());
			assertNull(c.read());
		}
	}
}
