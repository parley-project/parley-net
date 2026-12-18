package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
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

/**
 * A manager that is set up by its settings alone: the data store and the user registry it is told, the first
 * administrator made by {@code add-administrator}, who may sign in, and what a process that is not set up says.
 */
public class ServerManagerSetupTest {

	private static final String[] SETTINGS = { ServerManagerMain.PROPERTY_DATA_STORE, UserRegistry.PROPERTY_REGISTRY,
			FileUserRegistry.PROPERTY_REGISTRY_FILE };

	@TempDir
	Path tempDir;

	private final Map<String, String> saved = new HashMap<>();
	private FileSource dir;
	private FileSource usersFile;

	@BeforeEach
	void setUp() throws Exception {
		for (String name : SETTINGS) {
			saved.put(name, System.getProperty(name));
			System.clearProperty(name);
		}
		dir = TestFiles.local(tempDir);
		usersFile = TestFiles.write(dir.getChild("users.txt"), "");
		useFileRegistry();
	}

	@AfterEach
	void tearDown() {
		for (String name : SETTINGS) {
			if (saved.get(name) == null) {
				System.clearProperty(name);
			} else {
				System.setProperty(name, saved.get(name));
			}
		}
	}

	private void useFileRegistry() {
		System.setProperty(UserRegistry.PROPERTY_REGISTRY, FileUserRegistry.class.getName());
		System.setProperty(FileUserRegistry.PROPERTY_REGISTRY_FILE, usersFile.getAbsolutePath());
	}

	private static String add(String name, String password, ByteArrayOutputStream said) {
		char[] chars = password.toCharArray();
		String problem = ServerManagerMain.addAdministrator(name, chars, new PrintStream(said));
		for (char c : chars) {
			assertEquals(' ', c, "the password is cleared once it is used");
		}
		return problem;
	}

	/** a server whose setting starts with a name in the primary domain of the administration, as an IRC server's name does */
	public static class NamedServer extends ServerManagerTest.QuietServer {
		@Override
		public java.util.List<us.bringardner.parley.core.setting.SettingDescriptor> getSettingDescriptors() {
			java.util.List<us.bringardner.parley.core.setting.SettingDescriptor> ret = super.getSettingDescriptors();
			ret.add(us.bringardner.parley.core.setting.SettingDescriptor
					.builder("hostName", us.bringardner.parley.core.setting.SettingType.TEXT)
					.label("Host name").description("The name of this server.")
					.defaultValue("irc." + ServerManager.PRIMARY_DOMAIN).required(true)
					.setter(v -> {
					}).getter(() -> "").build());
			return ret;
		}
	}

	private static String defaultOfHostName(ServerManager manager) {
		for (ServerManagerMBean.SettingInfo i : manager.describe("NamedServer")) {
			if (i.getName().equals("hostName")) {
				return i.getDefaultValue();
			}
		}
		throw new AssertionError("hostName is not described");
	}

	@Test
	void aDefaultMayHoldThePrimaryDomainAndIsEmptyWhenThereIsNone() throws Exception {
		useFileRegistry();
		ServerManager.ServerType type = new ServerManager.ServerType("NamedServer", "Named", "has a host name", NamedServer::new);
		ServerManager manager = new ServerManager(us.bringardner.parley.net.TestFiles.local(usersFile.getParentFile().toPath()).getChild("rec"),
				List.of(type));
		try {
			assertEquals("", defaultOfHostName(manager), "no registry: no domain, so the person gives the name");
			assertNull(add("admin@example.com", "secret-pw", new ByteArrayOutputStream()));
			UserRegistry registry = ServerManagerMain.registry();
			try {
				manager.setUserRegistry(registry);
				assertEquals("irc.example.com", defaultOfHostName(manager));
			} finally {
				registry.close();
			}
		} finally {
			manager.close();
		}
	}

	@Test
	void theFirstAdministratorMakesItsDomainThePrimaryOne() throws Exception {
		ByteArrayOutputStream said = new ByteArrayOutputStream();
		assertNull(add("admin@example.com", "secret-pw", said));
		assertTrue(said.toString().contains("primary domain"), said.toString());

		UserRegistry registry = ServerManagerMain.registry();
		try {
			assertEquals("example.com", RegistryAdmin.primaryDomainOf(registry));
			assertTrue(ServerManager.hasAdministrator(registry));
			assertTrue(RegistryAdmin.isPrimaryDomainAdministrator(registry, "admin@example.com"));
		} finally {
			registry.close();
		}
		// a later administrator of another domain does not take the primary domain away
		said.reset();
		assertNull(add("ops@other.org", "other-pw", said));
		assertFalse(said.toString().contains("made other.org the primary domain"), said.toString());
		registry = ServerManagerMain.registry();
		try {
			assertEquals("example.com", RegistryAdmin.primaryDomainOf(registry));
			assertTrue(RegistryAdmin.isPrimaryDomainAdministrator(registry, "admin@example.com"));
			assertFalse(RegistryAdmin.isPrimaryDomainAdministrator(registry, "ops@other.org"));
		} finally {
			registry.close();
		}
	}

	@Test
	void aUsersFileThatIsNotThereIsMadeAndAnExistingUserIsNotChanged() throws Exception {
		FileSource missing = dir.getChild("new-folder").getChild("users.txt");
		System.setProperty(FileUserRegistry.PROPERTY_REGISTRY_FILE, missing.getAbsolutePath());
		ByteArrayOutputStream said = new ByteArrayOutputStream();
		assertNull(add("admin@example.com", "first-pw", said), said.toString());
		assertTrue(FileSource.of(missing.getAbsolutePath()).exists(), "the users file and its folder are made");

		assertNotNull(add("admin@example.com", "other-pw", said), "the user is already there");
		UserRegistry registry = ServerManagerMain.registry();
		try {
			us.bringardner.parley.iam.credential.PasswordCredential credential = new us.bringardner.parley.iam.credential.PasswordCredential(
					"admin@example.com", "first-pw".toCharArray(), us.bringardner.parley.iam.Requester.withoutAddress("test"));
			try {
				assertEquals(us.bringardner.parley.iam.AuthenticationResult.Status.AUTHENTICATED, registry.authenticate(credential).getStatus(),
						"the first password still works");
			} finally {
				credential.clear();
			}
		} finally {
			registry.close();
		}
	}

	@Test
	void anAdministratorIsRefusedForABadNameNoPasswordOrNoRegistry() throws Exception {
		ByteArrayOutputStream said = new ByteArrayOutputStream();
		assertNotNull(add("admin", "pw", said), "a name without a domain");
		assertNotNull(add("a@b@c", "pw", said));
		assertNotNull(ServerManagerMain.addAdministrator("admin@example.com", new char[0], new PrintStream(said)));
		assertNull(add("admin@example.com", "pw", said));
		assertNotNull(add("admin@example.com", "pw2", said), "the user is already there");

		System.clearProperty(UserRegistry.PROPERTY_REGISTRY);
		String problem = add("one@example.com", "pw", said);
		assertTrue(problem.contains(UserRegistry.PROPERTY_REGISTRY), problem);
	}

	@Test
	void theFolderOfTheManagerIsInsideTheDataStoreAndIsMissingWithoutTheSetting() throws Exception {
		assertNull(ServerManagerMain.managerFolder());
		System.setProperty(ServerManagerMain.PROPERTY_DATA_STORE, dir.getChild("store").getAbsolutePath());
		assertEquals(dir.getChild("store").getChild(ServerManagerMain.STORE_FOLDER).getAbsolutePath(),
				ServerManagerMain.managerFolder().getAbsolutePath());
	}

	private int freePort() throws Exception {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	private static void forget() throws Exception {
		MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		ObjectName name = new ObjectName(ServerManagerMBean.OBJECT_NAME);
		if (mbs.isRegistered(name)) {
			mbs.unregisterMBean(name);
		}
	}

	private static JMXConnector connect(ServerManagerMain.Connection connection, String user, String password) throws Exception {
		Map<String, Object> env = new HashMap<>();
		env.put(JMXConnector.CREDENTIALS, new String[] { user, password });
		return JMXConnectorFactory.connect(connection.getUrl(), env);
	}

	@Test
	void aProcessThatIsNotSetUpLetsNoOneInAndSaysWhatIsMissing() throws Exception {
		String problem = "the setting " + ServerManagerMain.PROPERTY_DATA_STORE + " (where the data store is) is missing";
		try (ServerManagerMain.Connection connection = ServerManagerMain.open(null, freePort(), ServerManagerMain.refusing(problem))) {
			SecurityException e = assertThrows(SecurityException.class, () -> connect(connection, "admin", "secret-pw").close());
			assertTrue(e.getMessage().startsWith(ServerManagerMain.NOT_SET_UP), e.getMessage());
			assertTrue(e.getMessage().contains(ServerManagerMain.PROPERTY_DATA_STORE), e.getMessage());
		} finally {
			forget();
		}
	}

	@Test
	void theManagerReportsTheValuesItRunsWithAndOnlyAPrimaryDomainAdministratorIsOne() throws Exception {
		assertNull(add("admin@example.com", "secret-pw", new ByteArrayOutputStream()));
		assertNull(add("ops@other.org", "other-pw", new ByteArrayOutputStream()));
		String store = dir.getChild("store").getAbsolutePath();
		System.setProperty(ServerManagerMain.PROPERTY_DATA_STORE, store);
		UserRegistry registry = ServerManagerMain.registry();
		ServerManager manager = new ServerManager(ServerManagerMain.managerFolder(), List.of());
		manager.setUserRegistry(registry);
		manager.setDataStore(store);
		manager.setStartedBy("admin");
		try (ServerManagerMain.Connection connection = ServerManagerMain.open(manager, freePort(),
				ServerManagerMain.authenticator(registry))) {
			try (JMXConnector c = connect(connection, "admin@example.com", "secret-pw")) {
				ServerManagerMBean m = JMX.newMXBeanProxy(c.getMBeanServerConnection(), new ObjectName(ServerManagerMBean.OBJECT_NAME),
						ServerManagerMBean.class);
				assertEquals(store, m.getDataStore());
				assertEquals("admin", m.getStartedBy());
				assertEquals(FileUserRegistry.class.getName(), m.getRegistryType());
				assertEquals(Map.of(UserRegistry.PROPERTY_REGISTRY, FileUserRegistry.class.getName(),
						FileUserRegistry.PROPERTY_REGISTRY_FILE, usersFile.getAbsolutePath()), m.getRegistryValues());
				assertEquals("example.com", m.primaryDomain());
				assertEquals("admin@example.com", m.signedInAs());
				assertTrue(m.isPrimaryDomainAdministrator());
			}
			// an administrator of another domain is let in by the registry, and the manager says that is not the primary domain
			try (JMXConnector c = connect(connection, "ops@other.org", "other-pw")) {
				ServerManagerMBean m = JMX.newMXBeanProxy(c.getMBeanServerConnection(), new ObjectName(ServerManagerMBean.OBJECT_NAME),
						ServerManagerMBean.class);
				assertFalse(m.isPrimaryDomainAdministrator());
			}
			assertThrows(SecurityException.class, () -> connect(connection, "admin@example.com", "wrong").close());
		} finally {
			forget();
			manager.close();
			registry.close();
		}
	}
}
