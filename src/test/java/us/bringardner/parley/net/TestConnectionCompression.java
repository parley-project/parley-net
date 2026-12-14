package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.io.compress.Compression;

/**
 * Connection.startCompression: the way a blocking server does a COMPRESS command. The reply is written in the clear,
 * then both ends compress; the lines read and written are the same as before.
 */
public class TestConnectionCompression {

	private ServerSocket listener;
	private Connection server;
	private Connection client;
	private Socket clientSocket;

	@BeforeEach
	public void connect() throws Exception {
		listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		CompletableFuture<Connection> accepted = CompletableFuture.supplyAsync(() -> {
			try {
				Socket s = listener.accept();
				s.setSoTimeout(5000);
				return new Connection(s, true);
			} catch (IOException e) {
				throw new IllegalStateException(e);
			}
		});
		clientSocket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
		clientSocket.setSoTimeout(5000);
		client = new Connection(clientSocket, true);
		server = accepted.get();
	}

	@AfterEach
	public void close() throws IOException {
		if( client != null ) {
			client.close();
		}
		if( server != null ) {
			server.close();
		}
		listener.close();
	}

	@Test
	public void linesAreTheSameAfterBothEndsCompress() throws Exception {
		client.writeLine("before");
		client.flush();
		assertEquals("before", server.readLine());
		assertNull(server.getCompression());

		// the answer is in the clear; both ends start after it
		server.writeLine("OK compress");
		server.flush();
		server.startCompression(Compression.DEFLATE);
		assertEquals("OK compress", client.readLine());
		client.startCompression(Compression.DEFLATE);
		assertSame(Compression.DEFLATE, client.getCompression());

		String big = "abcdefghij".repeat(6000);
		client.writeLine(big);
		client.flush();
		assertEquals(big, server.readLine());
		server.writeLine("echo "+big);
		server.flush();
		assertEquals("echo "+big, client.readLine());
		for (int i = 0; i < 100; i++) {
			client.writeLine("line "+i);
			client.flush();
			assertEquals("line "+i, server.readLine());
			server.writeLine("ack "+i);
			server.flush();
			assertEquals("ack "+i, client.readLine());
		}
	}

	@Test
	public void aCompressionThatIsAFileIsRefused() throws Exception {
		assertThrows(UnsupportedOperationException.class, () -> server.startCompression(Compression.GZIP));
		assertNull(server.getCompression());
		client.writeLine("still works");
		client.flush();
		assertEquals("still works", server.readLine());
	}

	@Test
	public void twiceIsRefusedAndTlsAfterCompressionToo() throws Exception {
		server.startCompression(Compression.DEFLATE);
		assertThrows(IllegalStateException.class, () -> server.startCompression(Compression.DEFLATE));
		assertThrows(IllegalStateException.class, () -> server.negotiateSecureSocket("TLS"));
		assertSame(Compression.DEFLATE, server.getCompression());
	}

	@Test
	public void closingEndsTheCompression() throws Exception {
		server.writeLine("OK");
		server.flush();
		server.startCompression(Compression.DEFLATE);
		assertEquals("OK", client.readLine());
		client.startCompression(Compression.DEFLATE);
		server.writeLine("last");
		server.flush();
		assertEquals("last", client.readLine());
		// closing the compressed streams is quiet, and harmless more than once
		server.close();
		client.close();
		server.close();
	}
}
