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
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.net.TestFiles;
import us.bringardner.parley.net.server.ServerManagerMBean.SettingInfo;

/** Choosing the user registry through the manager: types, what they need, exists, create, and switching to one. */
public class ServerManagerRegistryTest {

	private static final String FILE = FileUserRegistry.PROPERTY_REGISTRY_FILE;

	@TempDir
	Path tempDir;

	private FileSource dir;
	private FileUserRegistry registry;
	private ServerManager manager;
	private ServerManagerMain.Connection connection;

	@BeforeEach
	void setUp() throws Exception {
		dir = TestFiles.local(tempDir);
		registry = new FileUserRegistry();
		registry.initialize(TestFiles.write(dir.getChild("users.txt"), "# no users\n"));
		manager = new ServerManager(dir.getChild("record"), List.of());
		manager.setUserRegistry(registry);
		manager.setRegistrySettings(dir.getChild(ServerManagerMain.SETTINGS_FILE), dir, false);
		int port;
		try (ServerSocket s = new ServerSocket(0)) {
			port = s.getLocalPort();
		}
		connection = ServerManagerMain.open(manager, port, ServerManagerMain.authenticator(manager::getUserRegistry));
	}

	@AfterEach
	void tearDown() throws Exception {
		System.clearProperty(UserRegistry.PROPERTY_REGISTRY);
		System.clearProperty(FILE);
		connection.close();
		MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		ObjectName name = new ObjectName(ServerManagerMBean.OBJECT_NAME);
		if (mbs.isRegistered(name)) {
			mbs.unregisterMBean(name);
		}
		manager.close();
		manager.getUserRegistry().close();
	}

	private JMXConnector connect(String... credentials) throws Exception {
		Map<String, Object> env = new HashMap<>();
		env.put(JMXConnector.CREDENTIALS, credentials);
		return JMXConnectorFactory.connect(connection.getUrl(), env);
	}

	private ServerManagerMBean proxy(JMXConnector c) throws Exception {
		return JMX.newMXBeanProxy(c.getMBeanServerConnection(), new ObjectName(ServerManagerMBean.OBJECT_NAME), ServerManagerMBean.class);
	}

	@Test
	void theFileRegistryIsOfferedAndSaysWhatItNeeds() throws Exception {
		try (JMXConnector c = connect("alice@example.com", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR)) {
			ServerManagerMBean m = proxy(c);
			assertFalse(m.isRegistryChosen());
			assertEquals(FileUserRegistry.class.getName(), m.getRegistryType());
			assertTrue(m.registryTypes().stream().anyMatch(t -> t.getId().equals(FileUserRegistry.class.getName())));
			List<SettingInfo> settings = m.describeRegistry(FileUserRegistry.class.getName());
			assertEquals(1, settings.size());
			assertEquals(FILE, settings.get(0).getKey());
			assertTrue(settings.get(0).isRequired());
		}
	}

	@Test
	void aRegistryIsMadeWhereNoneIsAndSwitchedToOnlyWithAKnownAdministrator() throws Exception {
		String type = FileUserRegistry.class.getName();
		FileSource made = dir.getChild("made.txt");
		FileSource corp = TestFiles.write(dir.getChild("corp.txt"), "domain: corp.org , primary=true\nbob@corp.org , bob-pw , admin\n");
		FileSource noPrimary = TestFiles.write(dir.getChild("noprimary.txt"), "carol , carol-pw , admin\n");
		try (JMXConnector c = connect("alice@example.com", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR)) {
			ServerManagerMBean m = proxy(c);
			Map<String, String> madeSettings = Map.of(FILE, made.getAbsolutePath());
			assertFalse(m.registryExists(type, madeSettings));
			assertThrows(RuntimeException.class, () -> m.createRegistry(type, madeSettings, "no-domain", "pw"), "the name needs a domain");
			assertFalse(m.registryExists(type, madeSettings), "nothing is made when the administrator is refused");
			m.createRegistry(type, madeSettings, "erin@made.org", "erin-pw");
			assertTrue(m.registryExists(type, madeSettings));
			assertThrows(RuntimeException.class, () -> m.createRegistry(type, madeSettings, "erin@made.org", "erin-pw"), "one that is there is not replaced");

			// not there: make it first
			assertThrows(RuntimeException.class, () -> m.useRegistry(type, Map.of(FILE, dir.getChild("nowhere.txt").getAbsolutePath()), "bob@corp.org", "bob-pw"));
			assertThrows(RuntimeException.class, () -> m.useRegistry(type, madeSettings, "bob@corp.org", "bob-pw"), "bob is not in that one");
			// a wrong password, and a registry with no primary domain
			assertThrows(RuntimeException.class, () -> m.useRegistry(type, Map.of(FILE, corp.getAbsolutePath()), "bob@corp.org", "wrong"));
			assertThrows(RuntimeException.class, () -> m.useRegistry(type, Map.of(FILE, noPrimary.getAbsolutePath()), "carol", "carol-pw"));
			assertFalse(m.isRegistryChosen(), "nothing was kept");
			assertFalse(dir.getChild(ServerManagerMain.SETTINGS_FILE).exists());

			m.useRegistry(type, Map.of(FILE, corp.getAbsolutePath()), "bob@corp.org", "bob-pw");
			assertTrue(m.isRegistryChosen());
			assertEquals("corp.org", m.primaryDomain());
		}
		String kept = TestFiles.read(dir.getChild(ServerManagerMain.SETTINGS_FILE));
		assertTrue(kept.contains(UserRegistry.PROPERTY_REGISTRY + "=" + FileUserRegistry.class.getName()), kept);
		assertTrue(kept.contains(FILE + "=" + corp.getAbsolutePath()), kept);
		// the old administrator is not known any more, and the new one is
		assertThrows(SecurityException.class, () -> connect("alice@example.com", "pw-one").close());
		try (JMXConnector c = connect("bob@corp.org", "bob-pw")) {
			assertTrue(proxy(c).isPrimaryDomainAdministrator());
		}
	}
}
