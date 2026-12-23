package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.core.hub.Hubs;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.net.nio.INioConnection;

/** A HubNioConnection over a connection a client opened */
public class HubNioConnectionClientTest {

	@Test
	@Timeout(30)
	public void aClientConnection() throws Exception {
		try (ServerSocket server = new ServerSocket(0); Hub hub = Hubs.create(null)) {
			HubConnection made = hub.connect("127.0.0.1", server.getLocalPort(), false, c -> new HubProcessor() {
			});
			try (java.net.Socket peer = server.accept()) {
				INioConnection c = new HubNioConnection(made, (connection, frame) -> {
				});
				assertTrue(c.isClientMode());
				assertTrue(c.isOpen());
				assertEquals(server.getLocalPort(), ((InetSocketAddress) c.getRemoteAddress()).getPort());
				assertEquals(server.getLocalPort(), made.getRemotePort());
				assertFalse(c.isTooManyLoginFailures());
				assertThrows(IllegalStateException.class, () -> c.authenticate(null));
				assertEquals(AuthorizationResult.denied("a client connection").toString(), c.checkPermission(null, null).toString());
				c.write(ByteBuffer.wrap(new byte[] { 7 }));
				assertEquals(7, peer.getInputStream().read());
			}
		}
	}
}
