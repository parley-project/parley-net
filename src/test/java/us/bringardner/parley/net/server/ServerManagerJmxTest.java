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
	void anAdministratorCanAskTheProcessToEndAndOthersCanNot() throws Exception {
		java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
		// with nothing to end it, the answer says so and nothing ends
		try (JMXConnector c = connect("admin", "secret-pw")) {
			IllegalStateException e = assertThrows(IllegalStateException.class, () -> proxy(c).shutdown());
			assertTrue(e.getMessage().contains("process of its own"), e.getMessage());
		}
		manager.setShutdownAction(asked::incrementAndGet);
		assertThrows(SecurityException.class, () -> connect("bob", "bobs-pw").close());
		assertEquals(0, asked.get());
		try (JMXConnector c = connect("admin", "secret-pw")) {
			proxy(c).shutdown();
		}
		assertEquals(1, asked.get());
	}

	/** runs the stop command as a person would, with no keyboard and the password on the input; returns its exit status */
	private int runStop(String user, String password) throws Exception {
		String before = System.getProperty(ServerManagerMain.PROPERTY_JMX_PORT);
		System.setProperty(ServerManagerMain.PROPERTY_JMX_PORT, String.valueOf(port));
		try {
			return ServerManagerMain.runStop(new String[] { ServerManagerMain.STOP, user }, null,
					new java.io.ByteArrayInputStream((password + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		} finally {
			if (before == null) {
				System.clearProperty(ServerManagerMain.PROPERTY_JMX_PORT);
			} else {
				System.setProperty(ServerManagerMain.PROPERTY_JMX_PORT, before);
			}
		}
	}

	@Test
	void theStopCommandAsksARunningManagerToEnd() throws Exception {
		java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
		manager.setShutdownAction(asked::incrementAndGet);
		assertEquals(1, runStop("admin", "wrong"), "a wrong password is refused");
		assertEquals(1, runStop("bob", "bobs-pw"), "a user who is not an administrator is refused");
		assertEquals(0, asked.get());
		assertEquals(0, runStop("admin", "secret-pw"));
		assertEquals(1, asked.get());
		assertEquals(2, ServerManagerMain.runStop(new String[] { ServerManagerMain.STOP }, null, new java.io.ByteArrayInputStream(new byte[0])), "it needs a user");
	}

	@Test
	void theStopCommandSaysSoWhenNoManagerIsRunning() throws Exception {
		connection.close();
		assertEquals(1, runStop("admin", "secret-pw"));
	}

	@Test
	void aKeyStoreCanBeCheckedOverJmxAndItsAnswerHoldsNoPassword() throws Exception {
		try (JMXConnector c = connect("admin", "secret-pw")) {
			ServerManagerMBean.KeyStoreCheck r = proxy(c).checkKeyStore("/no/such/keystore.p12", "x", "");
			assertFalse(r.isFound());
			assertTrue(r.getProblem().contains("There is no file"));
			assertTrue(r.getCertificates().isEmpty());
		}
	}

	@Test
	void theSettingsEveryServerHasAreDescribedWithoutNamingAType() throws Exception {
		try (JMXConnector c = connect("admin", "secret-pw")) {
			List<ServerManagerMBean.SettingInfo> common = proxy(c).describeCommon();
			List<String> names = common.stream().map(ServerManagerMBean.SettingInfo::getName).collect(java.util.stream.Collectors.toList());
			assertTrue(names.containsAll(List.of("port", "listeners", "maxConnections", "secure", "dataStore")), "ParleyServer's own: " + names);
			// every one of them is also a setting of a server type that is made here
			List<String> quiet = proxy(c).describe("QuietServer").stream().map(ServerManagerMBean.SettingInfo::getName).collect(java.util.stream.Collectors.toList());
			assertTrue(quiet.containsAll(names), "a type has all of them: " + names + " in " + quiet);
			assertFalse(common.stream().filter(s -> s.getName().equals("port")).findFirst().get().isSharable());
		}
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
			assertEquals(8, m.describe("QuietServer").stream().filter(s -> s.getName().equals("listeners")).findFirst().get().getFields().size());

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
