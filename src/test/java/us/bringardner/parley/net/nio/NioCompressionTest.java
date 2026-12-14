package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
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

import us.bringardner.parley.io.compress.Compression;

/**
 * {@link INioConnection#startCompression}: the way a protocol's COMPRESS command works. The server answers COMPRESS
 * in the clear and then both ends compress; frames are the same as before.
 */
public class NioCompressionTest {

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

	private static class Collector implements INioHandler {
		final BlockingQueue<ByteBuffer> frames = new LinkedBlockingQueue<ByteBuffer>();
		final CountDownLatch closed = new CountDownLatch(1);
		final List<Throwable> errors = Collections.synchronizedList(new ArrayList<Throwable>());

		@Override
		public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			// Switch before the test thread sees the answer, so what it writes next is compressed
			if( LineFrameDecoder.toString(frame.duplicate()).equals("OK compress") ) {
				connection.startCompression(Compression.DEFLATE);
			}
			frames.add(frame);
		}

		@Override
		public void onError(INioConnection connection, Throwable error) {
			errors.add(error);
		}

		@Override
		public void onClose(INioConnection connection) {
			closed.countDown();
		}

		String nextLine() throws InterruptedException {
			ByteBuffer b = frames.poll(5, TimeUnit.SECONDS);
			assertNotNull(b, "No line received");
			return LineFrameDecoder.toString(b);
		}
	}

	/** Echoes lines with the connection's compression; COMPRESS starts it (answered in the clear), STARTTLS starts TLS */
	private static class Echo implements INioHandler {
		final List<Throwable> errors = Collections.synchronizedList(new ArrayList<Throwable>());
		volatile INioConnection last;
		final CountDownLatch closed = new CountDownLatch(1);

		@Override
		public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			last = connection;
			String line = LineFrameDecoder.toString(frame);
			if( line.equals("COMPRESS") ) {
				connection.writeLine("OK compress");
				connection.startCompression(Compression.DEFLATE);
				return;
			}
			if( line.equals("STARTTLS") ) {
				connection.writeLine("OK starttls");
				connection.startTls();
				return;
			}
			if( line.equals("TWICE") ) {
				try {
					connection.startCompression(Compression.DEFLATE);
					connection.writeLine("no error");
				} catch (IllegalStateException e) {
					connection.writeLine("refused twice");
				}
				return;
			}
			if( line.equals("GZIP") ) {
				try {
					connection.startCompression(Compression.GZIP);
					connection.writeLine("no error");
				} catch (UnsupportedOperationException e) {
					connection.writeLine("refused gzip "+connection.getCompression());
				}
				return;
			}
			connection.writeLine("echo "+line.length()+" "+(line.length() > 40 ? line.substring(0, 40) : line)+" "+connection.getCompression());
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

	private NioServer start(String name, boolean tls, Echo echo) throws Exception {
		NioServer ret = new NioServer(0, name);
		if( tls ) {
			ret.setSecure(false);
			ret.setKeyStoreType("PKCS12");
			ret.setKeyStoreFileName(KEYSTORE);
			ret.setKeyStorePassword(PASSWORD);
		}
		ret.setHandlerFactory(() -> echo);
		ret.setDecoderFactory(LineFrameDecoder::new);
		ret.setMaxInputBuffer(4*1024*1024);
		ret.startAndWait(5000);
		return ret;
	}

	private static TrustManager[] trustTestCertificate() throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		try (InputStream in = NioCompressionTest.class.getResourceAsStream(KEYSTORE)) {
			ks.load(in, PASSWORD.toCharArray());
		}
		TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(ks);
		return tmf.getTrustManagers();
	}

	private INioConnection connect(Collector c, boolean tls) throws Exception {
		client = new NioClient("compress-client");
		if( tls ) {
			client.setSecure(false);
			client.setTrustManagers(trustTestCertificate());
		}
		client.setMaxInputBuffer(4*1024*1024);
		return client.connectAndWait(new InetSocketAddress("localhost", server.getLocalPort()), c, new LineFrameDecoder());
	}

	@Test
	public void framesAreTheSameAndTheWireIsSmaller() throws Exception {
		Echo echo = new Echo();
		server = start("compress-basic", false, echo);
		Collector c = new Collector();
		INioConnection con = connect(c, false);

		con.writeLine("before");
		assertEquals("echo 6 before null", c.nextLine());
		con.writeLine("COMPRESS");
		assertEquals("OK compress", c.nextLine());
		assertSame(Compression.DEFLATE, con.getCompression());

		con.writeLine("after");
		assertEquals("echo 5 after deflate", c.nextLine());
		long out = con.getBytesOut();
		long in = con.getBytesIn();
		String big = "abcdefghij".repeat(6000);
		con.writeLine(big);
		assertEquals("echo "+big.length()+" abcdefghijabcdefghijabcdefghijabcdefghij deflate", c.nextLine());
		assertTrue(con.getBytesOut()-out < 20*1024, "Sixty thousand bytes of a repeated text is small on the wire: "+(con.getBytesOut()-out));
		assertTrue(con.getBytesIn()-in < 20*1024, "and so is the answer: "+(con.getBytesIn()-in));

		for (int i = 0; i < 200; i++) {
			con.writeLine("line "+i);
		}
		for (int i = 0; i < 200; i++) {
			assertEquals("echo "+("line "+i).length()+" line "+i+" deflate", c.nextLine());
		}
		con.close();
		assertTrue(echo.closed.await(5, TimeUnit.SECONDS));
		assertTrue(c.errors.isEmpty(), c.errors.toString());
		assertTrue(echo.errors.isEmpty(), echo.errors.toString());
	}

	@Test
	public void twiceAndGzipAreRefusedAndTheConnectionGoesOn() throws Exception {
		Echo echo = new Echo();
		server = start("compress-refused", false, echo);
		Collector c = new Collector();
		INioConnection con = connect(c, false);
		con.writeLine("GZIP");
		assertEquals("refused gzip null", c.nextLine());
		con.writeLine("COMPRESS");
		assertEquals("OK compress", c.nextLine());
		con.writeLine("TWICE");
		assertEquals("refused twice", c.nextLine());
		assertThrows(IllegalStateException.class, () -> con.startCompression(Compression.DEFLATE));
		con.writeLine("still here");
		assertEquals("echo 10 still here deflate", c.nextLine());
		assertTrue(c.errors.isEmpty(), c.errors.toString());
		assertTrue(echo.errors.isEmpty(), echo.errors.toString());
	}

	@Test
	public void compressionInsideTls() throws Exception {
		Echo echo = new Echo();
		server = start("compress-tls", true, echo);
		Collector c = new Collector() {
			@Override
			public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
				if( LineFrameDecoder.toString(frame.duplicate()).equals("OK starttls") ) {
					connection.startTls();
				}
				super.onMessage(connection, frame);
			}
		};
		INioConnection con = connect(c, true);
		con.writeLine("STARTTLS");
		assertEquals("OK starttls", c.nextLine());
		con.writeLine("COMPRESS");
		assertEquals("OK compress", c.nextLine());
		assertTrue(con.isSecure());
		con.writeLine("both");
		assertEquals("echo 4 both deflate", c.nextLine());
		String big = "0123456789".repeat(5000);
		con.writeLine(big);
		assertEquals("echo "+big.length()+" 0123456789012345678901234567890123456789 deflate", c.nextLine());
		assertTrue(c.errors.isEmpty(), c.errors.toString());
		assertTrue(echo.errors.isEmpty(), echo.errors.toString());
	}

	// A raw client: a peer that doesn't follow the protocol
	private Socket rawAfterCompress() throws Exception {
		Socket s = new Socket("localhost", server.getLocalPort());
		s.setSoTimeout(5000);
		OutputStream out = s.getOutputStream();
		out.write("COMPRESS\r\n".getBytes(StandardCharsets.US_ASCII));
		out.flush();
		InputStream in = s.getInputStream();
		byte[] expect = "OK compress\r\n".getBytes(StandardCharsets.US_ASCII);
		byte[] got = in.readNBytes(expect.length);
		assertEquals("OK compress\r\n", new String(got, StandardCharsets.US_ASCII));
		return s;
	}

	private static void assertClosedByServer(Socket s) throws IOException {
		try {
			byte[] b = new byte[1024];
			int r;
			// whatever the server sent first, then the end
			while( (r = s.getInputStream().read(b)) > 0 ) {
				// reading on
			}
			assertEquals(-1, r);
		} catch (java.net.SocketException e) {
			// a reset is a close too
		}
	}

	@Test
	public void whatIsNotCompressedAfterCompressClosesTheConnection() throws Exception {
		Echo echo = new Echo();
		server = start("compress-garbage", false, echo);
		try (Socket s = rawAfterCompress()) {
			s.getOutputStream().write("this is plain text, not zlib\r\n".getBytes(StandardCharsets.US_ASCII));
			s.getOutputStream().flush();
			assertClosedByServer(s);
		}
		assertTrue(echo.closed.await(5, TimeUnit.SECONDS));
	}

	@Test
	public void aCompressionBombClosesTheConnectionWithoutBeingInflated() throws Exception {
		Echo echo = new Echo();
		server = start("compress-bomb", false, echo);
		try (Socket s = rawAfterCompress()) {
			// 300 MB of one line with no end, 300 KB or so on the wire
			java.io.ByteArrayOutputStream wire = new java.io.ByteArrayOutputStream();
			try (OutputStream z = Compression.DEFLATE.compress(wire, 9, true)) {
				byte[] chunk = new byte[1024*1024];
				java.util.Arrays.fill(chunk, (byte)'a');
				for (int i = 0; i < 300; i++) {
					z.write(chunk);
				}
				z.flush();
			}
			assertTrue(wire.size() < 1024*1024, "the bomb is small: "+wire.size());
			try {
				s.getOutputStream().write(wire.toByteArray());
				s.getOutputStream().flush();
			} catch (IOException e) {
				// the server may close before it has read it all
			}
			assertClosedByServer(s);
		}
		assertTrue(echo.closed.await(5, TimeUnit.SECONDS));
	}
}
