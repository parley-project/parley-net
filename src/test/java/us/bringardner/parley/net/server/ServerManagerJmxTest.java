package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.management.JMX;
import javax.management.MBeanServer;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.net.TestFiles;
import us.bringardner.parley.net.server.ServerManagerMBean.SetupInfo;

/**
 * The manager over a real JMX connection on the loopback address, with real logins: who is let in, and that what it
 * returns arrives as the same data on the other side.
 */
public class ServerManagerJmxTest {

	@TempDir
	Path tempDir;

	private FileUserRegistry registry;
	private ServerManager manager;
	private ServerManagerMain.Connection connection;
	private int port;

	@BeforeEach
	void setUp() throws Exception {
		FileSource dir = TestFiles.local(tempDir);
		registry = new FileUserRegistry();
		registry.initialize(TestFiles.write(dir.getChild("users.txt"),
				"admin , secret-pw , admin\nbob , bobs-pw , read\n"));
		manager = new ServerManager(dir.getChild("record"), List.of(new ServerManager.ServerType("QuietServer", "Quiet server",
				"does nothing", ServerManagerTest.QuietServer::new)));
		try (ServerSocket s = new ServerSocket(0)) {
			port = s.getLocalPort();
		}
		connection = ServerManagerMain.open(manager, port, ServerManagerMain.authenticator(registry));
	}

	@AfterEach
	void tearDown() throws Exception {
		connection.close();
		MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		ObjectName name = new ObjectName(ServerManagerMBean.OBJECT_NAME);
		if (mbs.isRegistered(name)) {
			mbs.unregisterMBean(name);
		}
		manager.close();
		registry.close();
	}

	private JMXConnector connect(String user, String password) throws Exception {
		Map<String, Object> env = new HashMap<>();
		if (user != null) {
			env.put(JMXConnector.CREDENTIALS, new String[] { user, password });
		}
		return JMXConnectorFactory.connect(connection.getUrl(), env);
	}

	private ServerManagerMBean proxy(JMXConnector c) throws Exception {
		return JMX.newMXBeanProxy(c.getMBeanServerConnection(), new ObjectName(ServerManagerMBean.OBJECT_NAME), ServerManagerMBean.class);
	}

	@Test
	void anAdministratorManagesServersAndGetsTheDataBack() throws Exception {
		try (JMXConnector c = connect("admin", "secret-pw")) {
			ServerManagerMBean m = proxy(c);
			assertEquals("QuietServer", m.serverTypes().get(0).getId());
			assertFalse(m.getFolder().isEmpty(), "the folder is read as an attribute");
			assertEquals(m.getFolder() + java.io.File.separator + "data" + java.io.File.separator + "one", m.dataFolder("one"));
			String portKey = new ServerManagerTest.QuietServer().propertyName("port");
			String storeKey = new ServerManagerTest.QuietServer().propertyName("dataStore");
			assertEquals("records", m.describe("QuietServer").stream().filter(s -> s.getName().equals("listeners")).findFirst().get().getType());
			assertEquals(7, m.describe("QuietServer").stream().filter(s -> s.getName().equals("listeners")).findFirst().get().getFields().size());

			assertEquals(1, m.check("QuietServer", Map.of(portKey, "x")).size());
			assertEquals(0, m.create("one", "QuietServer", "First", Map.of(portKey, "0", storeKey, "quiet")).size());
			m.start("one");
			SetupInfo info = m.setup("one");
			assertEquals("RUNNING", info.getState());
			assertEquals(1, info.getListeners().size(), "a listener is rebuilt on this side from what JMX carried");
			assertEquals("main", info.getListeners().get(0).getName());
			assertTrue(info.getListeners().get(0).isOpen());
			assertEquals(Map.of(portKey, "0", storeKey, "quiet"), m.settings("one"));

			assertThrows(IllegalStateException.class, () -> m.delete("one"));
			m.stop("one");
			m.delete("one");
			assertEquals(0, m.setups().size());
		}
	}

	@Test
	void aWrongPasswordAUserWithoutTheRoleAndNoLoginAreRefused() throws Exception {
		assertThrows(SecurityException.class, () -> connect("admin", "wrong").close());
		assertThrows(SecurityException.class, () -> connect("bob", "bobs-pw").close());
		assertThrows(SecurityException.class, () -> connect("nobody", "x").close());
		assertThrows(SecurityException.class, () -> connect(null, null).close());
		assertFalse(manager.setups().size() > 0);
	}

	@Test
	void theConnectorListensOnTheLoopbackAddressOnly() throws Exception {
		assertEquals("127.0.0.1", connection.getUrl().getHost());
		// the registry port answers on the loopback address, not on the machine's other addresses
		java.net.InetAddress other = null;
		for (java.util.Enumeration<java.net.NetworkInterface> e = java.net.NetworkInterface.getNetworkInterfaces(); e.hasMoreElements();) {
			for (java.util.Enumeration<java.net.InetAddress> a = e.nextElement().getInetAddresses(); a.hasMoreElements();) {
				java.net.InetAddress x = a.nextElement();
				if (!x.isLoopbackAddress() && x instanceof java.net.Inet4Address) {
					other = x;
				}
			}
		}
		if (other == null) {
			return; // no other address on this machine to try
		}
		try (java.net.Socket s = new java.net.Socket()) {
			final java.net.InetAddress target = other;
			assertThrows(java.io.IOException.class, () -> s.connect(new java.net.InetSocketAddress(target, port), 1000));
		}
	}
}
