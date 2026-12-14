package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.ServerTestSupport;

/**
 * {@link INioConnection#setInputThrottle}: a client that sends faster than the throttle allows is slowed, and nothing is lost.
 * Time is real, so the values are small and the checks leave room.
 */
public class NioInputThrottleTest {

	private static final String KEYSTORE = "/test-keystore.p12";
	private static final String PASSWORD = "changeit";

	private NioServer server;
	private NioClient client;

	@AfterEach
	public void tearDown() throws InterruptedException {
		if( client != null ) {
			client.close();
		}
		if( server != null ) {
			server.stop(5000, false);
		}
	}

	/** Answers each line with "ok <line>", when the server got it; REFUSE is a refused login */
	private static class Recorder implements INioHandler {
		final long penalty;
		final long limit;
		final List<String> lines = Collections.synchronizedList(new ArrayList<String>());
		final List<Long> times = Collections.synchronizedList(new ArrayList<Long>());
		final List<Throwable> errors = Collections.synchronizedList(new ArrayList<Throwable>());
		final CountDownLatch closed = new CountDownLatch(1);
		volatile INioConnection connection;

		Recorder(long penalty, long limit) {
			this.penalty = penalty;
			this.limit = limit;
		}

		@Override
		public void onConnect(INioConnection connection) throws Exception {
			this.connection = connection;
			if( penalty > 0 ) {
				connection.setInputThrottle(penalty, limit);
			}
		}

		@Override
		public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			String line = LineFrameDecoder.toString(frame);
			lines.add(line);
			times.add(System.currentTimeMillis());
			if( line.equals("REFUSE") ) {
				connection.refuseLogin("refused");
			}
			connection.writeLine("ok "+line);
		}

		@Override
		public void onError(INioConnection connection, Throwable error) {
			errors.add(error);
		}

		@Override
		public void onClose(INioConnection connection) {
			closed.countDown();
		}
	}

	private NioServer start(Recorder r, int maxInput, boolean tls) throws Exception {
		NioServer ret = new NioServer(0, "throttle-"+System.nanoTime());
		ret.setHandlerFactory(() -> r);
		ret.setDecoderFactory(LineFrameDecoder::new);
		ret.setUserRegistry(ServerTestSupport.registry("alice, secret, echo"));
		ret.setMaxLoginAttempts(10);
		ret.setLoginFailureDelay(400);
		if( maxInput > 0 ) {
			ret.setMaxInputBuffer(maxInput);
		}
		if( tls ) {
			ret.setSecure(true);
			ret.setKeyStoreType("PKCS12");
			ret.setKeyStoreFileName(KEYSTORE);
			ret.setKeyStorePassword(PASSWORD);
		}
		ret.startAndWait(5000);
		return ret;
	}

	private Socket socket(int timeout) throws IOException {
		Socket s = new Socket("localhost", server.getLocalPort());
		s.setSoTimeout(timeout);
		return s;
	}

	private static void send(Socket s, String text) throws IOException {
		OutputStream out = s.getOutputStream();
		out.write(text.getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	private static BufferedReader reader(Socket s) throws IOException {
		return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
	}

	private static String lines(int from, int to) {
		StringBuilder b = new StringBuilder();
		for (int i = from; i < to; i++) {
			b.append("line ").append(i).append("\r\n");
		}
		return b.toString();
	}

	@Test
	public void aBurstGoesThroughThenOneMessageForEachPenalty() throws Exception {
		Recorder r = new Recorder(100, 300);
		server = start(r, 0, false);
		try (Socket s = socket(5000)) {
			BufferedReader in = reader(s);
			send(s, lines(0, 12));
			for (int i = 0; i < 12; i++) {
				assertEquals("ok line "+i, in.readLine());
			}
		}
		assertEquals(12, r.times.size());
		long first = r.times.get(0);
		assertTrue(r.times.get(3)-first < 250, "four messages are the burst: "+(r.times.get(3)-first));
		long span = r.times.get(11)-first;
		assertTrue(span >= 700 && span < 3000, "the other eight come one for each penalty: "+span);
		for (int i = 1; i < 12; i++) {
			assertTrue(r.times.get(i) >= r.times.get(i-1), "in order");
		}
		assertTrue(r.errors.isEmpty(), r.errors.toString());
	}

	@Test
	public void withNoThrottleNothingIsHeld() throws Exception {
		Recorder r = new Recorder(0, 0);
		server = start(r, 0, false);
		try (Socket s = socket(5000)) {
			BufferedReader in = reader(s);
			send(s, lines(0, 200));
			for (int i = 0; i < 200; i++) {
				assertEquals("ok line "+i, in.readLine());
			}
		}
		assertEquals(0, r.connection.getInputPenalty());
		assertEquals(0, r.connection.getInputLimit());
	}

	@Test
	public void theValuesCanBeRead() throws Exception {
		Recorder r = new Recorder(250, 1000);
		server = start(r, 0, false);
		try (Socket s = socket(5000)) {
			send(s, "hello\r\n");
			assertEquals("ok hello", reader(s).readLine());
			assertEquals(250, r.connection.getInputPenalty());
			assertEquals(1000, r.connection.getInputLimit());
			assertThrows(IllegalArgumentException.class, () -> r.connection.setInputThrottle(100, -1));
			r.connection.setInputThrottle(0, 0);
			assertEquals(0, r.connection.getInputPenalty());
		}
	}

	@Test
	public void turningItOffLetsTheWaitingMessagesThrough() throws Exception {
		Recorder r = new Recorder(5000, 0);
		server = start(r, 0, false);
		try (Socket s = socket(1500)) {
			BufferedReader in = reader(s);
			send(s, lines(0, 5));
			assertEquals("ok line 0", in.readLine());
			long start = System.currentTimeMillis();
			r.connection.setInputThrottle(0, 0);
			for (int i = 1; i < 5; i++) {
				assertEquals("ok line "+i, in.readLine());
			}
			assertTrue(System.currentTimeMillis()-start < 1500, "no longer waiting for the penalty");
		}
	}

	@Test
	public void aNewThrottleReleasesAWaitingMessageAndAppliesToTheNext() throws Exception {
		Recorder r = new Recorder(5000, 0);
		server = start(r, 0, false);
		try (Socket s = socket(2500)) {
			BufferedReader in = reader(s);
			send(s, lines(0, 4));
			assertEquals("ok line 0", in.readLine());
			long start = System.currentTimeMillis();
			r.connection.setInputThrottle(200, 0);
			for (int i = 1; i < 4; i++) {
				assertEquals("ok line "+i, in.readLine());
			}
			long took = System.currentTimeMillis()-start;
			assertTrue(took >= 300 && took < 2500, "one message for each 200 ms: "+took);
		}
	}

	@Test
	public void closingWhileAMessageWaitsLeavesNothingBehind() throws Exception {
		Recorder r = new Recorder(400, 0);
		server = start(r, 0, false);
		try (Socket s = socket(5000)) {
			send(s, lines(0, 3));
			assertEquals("ok line 0", reader(s).readLine());
		}
		// the close is seen when the hold ends; then the connection goes and the timer leaves nothing behind
		assertTrue(r.closed.await(3, TimeUnit.SECONDS), "the connection closed");
		ServerTestSupport.waitFor(() -> server.getConnectionCount() == 0, 5000, "the connection did not close");
		Thread.sleep(500);
		assertTrue(r.lines.size() <= 3);
	}

	@Test
	public void whileAMessageWaitsNothingMoreIsRead() throws Exception {
		Recorder r = new Recorder(10_000, 0);
		server = start(r, 16*1024, false);
		Socket s = socket(5000);
		Thread writer = new Thread(() -> {
			try {
				OutputStream out = s.getOutputStream();
				byte[] line = ("x".repeat(998)+"\r\n").getBytes(StandardCharsets.UTF_8);
				for (int i = 0; i < 4000; i++) {
					out.write(line);
				}
				out.flush();
			} catch (IOException e) {
				// the test closed the socket
			}
		}, "throttle-writer");
		writer.setDaemon(true);
		try {
			writer.start();
			Thread.sleep(800);
			assertTrue(r.connection.getBytesIn() < 300*1024, "the connection stopped reading: "+r.connection.getBytesIn());
			assertEquals(1, r.lines.size());
		} finally {
			s.close();
			writer.join(5000);
		}
	}

	@Test
	public void aRefusedLoginAndTheThrottleHoldTheInputTogether() throws Exception {
		Recorder r = new Recorder(300, 0);
		server = start(r, 0, false);
		try (Socket s = socket(5000)) {
			BufferedReader in = reader(s);
			long start = System.currentTimeMillis();
			send(s, "REFUSE\r\nA\r\nB\r\n");
			assertEquals("ok REFUSE", in.readLine());
			long refused = System.currentTimeMillis()-start;
			assertEquals("ok A", in.readLine());
			assertEquals("ok B", in.readLine());
			long last = System.currentTimeMillis()-start;
			assertTrue(refused >= 350, "the reply to a refused login waits for the failure delay: "+refused);
			assertTrue(last >= 650, "and B waits for the penalty after A: "+last);
		}
		assertEquals(List.of("REFUSE", "A", "B"), new ArrayList<String>(r.lines));
		assertTrue(r.errors.isEmpty(), r.errors.toString());
	}

	private static TrustManager[] trustTestCertificate() throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		try (InputStream in = NioInputThrottleTest.class.getResourceAsStream(KEYSTORE)) {
			ks.load(in, PASSWORD.toCharArray());
		}
		TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(ks);
		return tmf.getTrustManagers();
	}

	private static class Lines implements INioHandler {
		final BlockingQueue<String> lines = new LinkedBlockingQueue<String>();

		@Override
		public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			lines.add(LineFrameDecoder.toString(frame));
		}
	}

	@Test
	public void itWorksInsideTls() throws Exception {
		Recorder r = new Recorder(100, 200);
		server = start(r, 0, true);
		client = new NioClient("throttle-client");
		client.setSecure(true);
		client.setTrustManagers(trustTestCertificate());
		Lines got = new Lines();
		INioConnection con = client.connectAndWait(new InetSocketAddress("localhost", server.getLocalPort()), got, new LineFrameDecoder());
		for (int i = 0; i < 8; i++) {
			con.writeLine("line "+i);
		}
		for (int i = 0; i < 8; i++) {
			String line = got.lines.poll(5, TimeUnit.SECONDS);
			assertNotNull(line, "line "+i);
			assertEquals("ok line "+i, line);
		}
		long span = r.times.get(7)-r.times.get(0);
		assertTrue(span >= 350 && span < 3000, "three are the burst, five come one for each penalty: "+span);
		assertTrue(r.errors.isEmpty(), r.errors.toString());
	}
}
