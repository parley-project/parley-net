package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link INioConnection#stopTls()}: the server ends TLS (FTP's CCC) and the connection goes on
 * in clear text, with a client that behaves as an FTP client does: a plain Socket, an SSLSocket
 * over it for the secure part, close_notify, then the plain socket again.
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
public class NioStopTlsTest {

	private static final String KEYSTORE = "/test-keystore.p12";
	private static final String PASSWORD = "changeit";

	private NioServer server;
	private final List<Socket> sockets = new ArrayList<Socket>();
	private final CountDownLatch handlerClosed = new CountDownLatch(1);
	private final List<Throwable> errors = Collections.synchronizedList(new ArrayList<Throwable>());
	private final List<Throwable> clientErrors = new ArrayList<Throwable>();

	@AfterEach
	public void tearDown() throws Exception {
		for(Socket s : sockets) {
			s.close();
		}
		if( server != null ) {
			server.stop(5000, false);
		}
		assertTrue(errors.isEmpty(), errors.toString());
	}

	/**
	 * Greets in clear text, STARTTLS switches to TLS, CCC replies two lines and ends TLS, 
	 * "write-after" ends TLS with a reply written in the same call, anything else is echoed with
	 * the connection's TLS state.
	 */
	/** The server's end of the last connection, to resume reading from the test */
	private volatile INioConnection serverSide;

	private class Handler implements INioHandler {

		@Override
		public void onConnect(INioConnection connection) throws Exception {
			serverSide = connection;
			connection.writeLine("220 ready");
		}

		@Override
		public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
			String line = LineFrameDecoder.toString(frame);
			switch (line) {
			case "STARTTLS":
				connection.writeLine("220 Ready to start TLS");
				connection.startTls();
				break;
			case "CCC":
				// two replies before it go encrypted, the one after it in clear text
				connection.writeLine("200 ok");
				connection.writeLine("200 second");
				connection.stopTls();
				connection.writeLine("clear after ccc");
				break;
			case "AGAIN":
				connection.stopTls();
				break;
			case "PAUSE":
				connection.pauseReading();
				connection.writeLine("paused");
				break;
			case "DOUBLE":
				connection.stopTls();
				try {
					connection.stopTls();
					connection.writeLine("second accepted");
				} catch (IllegalStateException e) {
					connection.writeLine("second refused");
				}
				break;
			case "state":
				connection.writeLine("state secure="+connection.isSecure());
				break;
			default:
				connection.writeLine("echo "+line+" secure="+connection.isSecure());
			}
		}

		@Override
		public void onError(INioConnection connection, Throwable error) {
			errors.add(error);
		}

		@Override
		public void onClose(INioConnection connection) {
			handlerClosed.countDown();
		}
	}

	private void startServer(long shutdownTimeout) throws Exception {
		server = new NioServer(0, "stop-tls");
		server.setSecure(false);
		server.setKeyStoreType("PKCS12");
		server.setKeyStoreFileName(KEYSTORE);
		server.setKeyStorePassword(PASSWORD);
		server.setHandlerFactory(() -> new Handler());
		server.setDecoderFactory(LineFrameDecoder::new);
		server.setTlsShutdownTimeout(shutdownTimeout);
		server.startAndWait(5000);
	}

	private SSLContext trustingContext() throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		try (InputStream in = NioStopTlsTest.class.getResourceAsStream(KEYSTORE)) {
			ks.load(in, PASSWORD.toCharArray());
		}
		TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(ks);
		SSLContext ret = SSLContext.getInstance("TLS");
		ret.init(null, tmf.getTrustManagers(), null);
		return ret;
	}

	private Socket connect() throws IOException {
		Socket ret = new Socket("localhost", server.getLocalPort());
		ret.setSoTimeout(5000);
		sockets.add(ret);
		return ret;
	}

	/** One byte at a time: nothing is read ahead of what the caller asks for */
	private static String readLine(InputStream in) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		int b;
		while( (b = in.read()) >= 0 && b != '\n' ) {
			if( b != '\r' ) {
				bytes.write(b);
			}
		}
		if( b < 0 && bytes.size() == 0 ) {
			throw new IOException("End of stream");
		}
		return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
	}

	private static void writeLine(OutputStream out, String line) throws IOException {
		out.write((line+"\r\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	/** Greeting, STARTTLS and the handshake: the TLS socket over the plain one */
	private SSLSocket secure(Socket raw, String protocol) throws Exception {
		assertEquals("220 ready", readLine(raw.getInputStream()));
		writeLine(raw.getOutputStream(), "STARTTLS");
		assertEquals("220 Ready to start TLS", readLine(raw.getInputStream()));
		SSLSocket ssl = (SSLSocket) trustingContext().getSocketFactory().createSocket(raw, "localhost", raw.getPort(), false);
		if( protocol != null ) {
			ssl.setEnabledProtocols(new String[] { protocol });
		}
		ssl.startHandshake();
		writeLine(ssl.getOutputStream(), "state");
		assertEquals("state secure=true", readLine(ssl.getInputStream()));
		return ssl;
	}

	/** CCC the way a client does it: close_notify when the 200 is in, then clear text on the plain socket */
	private void cccAndGoOnInClear(String protocol) throws Exception {
		startServer(2000);
		Socket raw = connect();
		SSLSocket ssl = secure(raw, protocol);

		writeLine(ssl.getOutputStream(), "CCC");
		assertEquals("200 ok", readLine(ssl.getInputStream()));
		assertEquals("200 second", readLine(ssl.getInputStream()));
		ssl.shutdownOutput();
		// the server's close_notify ends the secure input
		assertEquals(-1, ssl.getInputStream().read());

		// what the server wrote after stopTls() is clear text on the plain socket
		assertEquals("clear after ccc", readLine(raw.getInputStream()));
		writeLine(raw.getOutputStream(), "hello");
		assertEquals("echo hello secure=false", readLine(raw.getInputStream()));
	}

	@Test
	public void stopTlsTls13() throws Exception {
		cccAndGoOnInClear("TLSv1.3");
	}

	@Test
	public void stopTlsTls12() throws Exception {
		cccAndGoOnInClear("TLSv1.2");
	}

	/**
	 * The client's first clear bytes follow its close_notify in the same segment: they are
	 * already in the TLS input buffer when the server sees the close_notify, and are the
	 * server's first clear input.
	 */
	@Test
	public void clearBytesRightAfterCloseNotifyAreDelivered() throws Exception {
		startServer(2000);
		Socket raw = connect();
		SSLSocket ssl = secure(raw, null);

		writeLine(ssl.getOutputStream(), "CCC");
		assertEquals("200 ok", readLine(ssl.getInputStream()));
		assertEquals("200 second", readLine(ssl.getInputStream()));
		ssl.shutdownOutput();
		// no wait for the server's close_notify
		writeLine(raw.getOutputStream(), "first clear line");
		writeLine(raw.getOutputStream(), "second clear line");
		assertEquals(-1, ssl.getInputStream().read());

		assertEquals("clear after ccc", readLine(raw.getInputStream()));
		assertEquals("echo first clear line secure=false", readLine(raw.getInputStream()));
		assertEquals("echo second clear line secure=false", readLine(raw.getInputStream()));
	}

	/**
	 * The client never sends close_notify: after the tlsShutdownTimeout the server goes on in
	 * clear text, and the TLS bytes it could not read are dropped.
	 */
	@Test
	public void noCloseNotifyFromTheClient() throws Exception {
		startServer(300);
		Socket raw = connect();
		SSLSocket ssl = secure(raw, null);

		writeLine(ssl.getOutputStream(), "CCC");
		assertEquals("200 ok", readLine(ssl.getInputStream()));
		assertEquals("200 second", readLine(ssl.getInputStream()));
		assertEquals(-1, ssl.getInputStream().read(), "the server's close_notify");
		long start = System.currentTimeMillis();
		Thread.sleep(700);

		writeLine(raw.getOutputStream(), "late");
		assertEquals("clear after ccc", readLine(raw.getInputStream()));
		assertEquals("echo late secure=false", readLine(raw.getInputStream()));
		assertTrue(System.currentTimeMillis()-start >= 700);
	}

	@Test
	public void stopTlsWithoutTls() throws Exception {
		startServer(2000);
		Socket raw = connect();
		assertEquals("220 ready", readLine(raw.getInputStream()));
		// AGAIN calls stopTls() in the handler, where an IllegalStateException is an error: ask the connection directly
		writeLine(raw.getOutputStream(), "state");
		assertEquals("state secure=false", readLine(raw.getInputStream()));
		writeLine(raw.getOutputStream(), "AGAIN");
		// the handler's exception closes the connection and is reported to onError
		assertTrue(handlerClosed.await(5, TimeUnit.SECONDS));
		assertEquals(1, errors.size());
		assertTrue(errors.get(0) instanceof IllegalStateException, errors.get(0).toString());
		errors.clear();
	}

	@Test
	public void stopTlsTwice() throws Exception {
		startServer(2000);
		Socket raw = connect();
		SSLSocket ssl = secure(raw, null);

		writeLine(ssl.getOutputStream(), "DOUBLE");
		ssl.shutdownOutput();
		assertEquals(-1, ssl.getInputStream().read());
		assertEquals("second refused", readLine(raw.getInputStream()));
	}

	/**
	 * A request and the client's close_notify arrive in one read: the handler still gets the request
	 * before the connection is closed after the flush (it was handed it after the close was queued).
	 */
	@Test
	public void aRequestInTheSameReadAsCloseNotifyIsHandled() throws Exception {
		startServer(2000);
		Socket raw = connect();
		SSLSocket ssl = secure(raw, null);

		writeLine(ssl.getOutputStream(), "PAUSE");
		assertEquals("paused", readLine(ssl.getInputStream()));
		writeLine(ssl.getOutputStream(), "DOUBLE");
		ssl.shutdownOutput();
		// both are in the server's socket buffer when it reads again
		Thread.sleep(300);
		serverSide.resumeReading();
		assertEquals(-1, ssl.getInputStream().read());
		assertEquals("second refused", readLine(raw.getInputStream()));
	}

	@Test
	public void startTlsAgainAfterStopTls() throws Exception {
		startServer(2000);
		Socket raw = connect();
		SSLSocket ssl = secure(raw, null);

		writeLine(ssl.getOutputStream(), "CCC");
		assertEquals("200 ok", readLine(ssl.getInputStream()));
		assertEquals("200 second", readLine(ssl.getInputStream()));
		ssl.shutdownOutput();
		assertEquals(-1, ssl.getInputStream().read());
		assertEquals("clear after ccc", readLine(raw.getInputStream()));

		// back to TLS on the same connection
		writeLine(raw.getOutputStream(), "STARTTLS");
		assertEquals("220 Ready to start TLS", readLine(raw.getInputStream()));
		SSLSocket again = (SSLSocket) trustingContext().getSocketFactory().createSocket(raw, "localhost", raw.getPort(), false);
		again.startHandshake();
		writeLine(again.getOutputStream(), "state");
		assertEquals("state secure=true", readLine(again.getInputStream()));
	}
}
