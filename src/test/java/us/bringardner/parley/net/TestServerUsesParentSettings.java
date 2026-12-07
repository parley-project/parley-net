package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;

import javax.net.ServerSocketFactory;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.server.BlockingServer;

/**
 * Server used to keep its own copies of secure, backlog, the accept timeout, TCP_NODELAY and the
 * server socket factory, so the properties and setters of AbstractCoreServer did not reach it.
 * These tests check that Server now uses its parent's. No socket is opened.
 */
public class TestServerUsesParentSettings {

	/** Gives the test access to the start up step without starting a thread or opening a port */
	static class TestSrv extends BlockingServer {
		TestSrv(String name) {
			super(0, name);
		}

		void prepare() {
			prepareToStart();
		}
	}

	private static void withProperty(String name, String value, Runnable test) {
		System.setProperty(name, value);
		try {
			test.run();
		} finally {
			System.clearProperty(name);
		}
	}

	@Test
	public void testAcceptTimeoutDefaultIsServersOwnDefault() {
		TestSrv svr = new TestSrv("tsrvAcceptDefault");
		svr.prepare();
		assertEquals(BlockingServer.DEFAULT_ACCEPT_TIMEOUT, svr.getAcceptTimeout());
	}

	@Test
	public void testAcceptTimeoutSetInCodeIsKept() {
		TestSrv svr = new TestSrv("tsrvAcceptCode");
		svr.setAcceptTimeout(123);
		svr.prepare();
		assertEquals(123, svr.getAcceptTimeout());
	}

	@Test
	public void testAcceptTimeoutPropertyIsKept() {
		withProperty("tsrvAcceptProp.acceptTimeout", "777ms", () -> {
			TestSrv svr = new TestSrv("tsrvAcceptProp");
			svr.prepare();
			assertEquals(777, svr.getAcceptTimeout());
		});
	}

	@Test
	public void testSecurePropertyReachesServer() {
		withProperty("tsrvSecureProp.secure", "true", () -> {
			assertTrue(new BlockingServer(0, "tsrvSecureProp").isSecure());
		});
		assertFalse(new BlockingServer(0, "tsrvSecureOff").isSecure());
	}

	@Test
	public void testSetSecureResetsTheSocketFactory() throws Exception {
		BlockingServer svr = new BlockingServer(0, "tsrvFactory");
		//  ServerSocketFactory.getDefault() is one shared instance, so use a factory of our own
		ServerSocketFactory custom = new ServerSocketFactory() {
			@Override
			public ServerSocket createServerSocket(int port) throws IOException {
				throw new UnsupportedOperationException();
			}

			@Override
			public ServerSocket createServerSocket(int port, int backlog) throws IOException {
				throw new UnsupportedOperationException();
			}

			@Override
			public ServerSocket createServerSocket(int port, int backlog, InetAddress ifAddress) throws IOException {
				throw new UnsupportedOperationException();
			}
		};
		svr.setServerSocketFactory(custom);
		assertSame(custom, svr.getServerSocketFactory());
		//  A change to the security settings makes the factory be built again
		svr.setSecure(false);
		assertNotSame(custom, svr.getServerSocketFactory());
	}

	@Test
	public void testBacklogDefaultAndProperty() {
		assertEquals(0, new BlockingServer(0, "tsrvBacklogDefault").getBacklog());
		withProperty("tsrvBacklogProp.backlog", "5", () -> {
			assertEquals(5, new BlockingServer(0, "tsrvBacklogProp").getBacklog());
		});
	}

	@Test
	public void testTcpNoDelayAndReuseAddressDefaultToTrue() {
		BlockingServer svr = new BlockingServer(0, "tsrvOptions");
		assertTrue(svr.isTcpNoDelay());
		assertTrue(svr.isReuseAddress());
	}

	@Test
	public void testLocalPortIsMinusOneWhenNotListening() {
		assertEquals(-1, new BlockingServer(0, "tsrvPort").getLocalPort());
	}
}
