package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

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
import us.bringardner.parley.iam.registry.BasicUserRegistry;
import us.bringardner.parley.iam.registry.UnavailableUserRegistry;
import us.bringardner.parley.net.TestFiles;

/**
 * A manager that the administration page owns the files of: it starts with nothing on any disk, takes its place from the
 * data store the page's settings file names, and reads the registry choice from there.
 */
public class ServerManagerAdminFilesTest {

	private static final String FILE = FileUserRegistry.PROPERTY_REGISTRY_FILE;
	private static final String TYPE = FileUserRegistry.class.getName();

	@TempDir
	Path tempDir;

	private FileSource dir;
	private FileSource adminSettings;
	private ServerManager manager;
	private ServerManagerMain.Connection connection;

	@BeforeEach
	void setUp() throws Exception {
		dir = TestFiles.local(tempDir);
		adminSettings = dir.getChild("admin").getChild("settings.properties");
		manager = new ServerManager(null, List.of());
		manager.setStoreReloader(() -> {
			ServerManagerMain.applyAdminFiles(adminSettings, manager);
			return true;
		});
		ServerManagerMain.applyAdminFiles(adminSettings, manager);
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

	private static void write(FileSource file, String text) throws Exception {
		file.getParentFile().mkdirs();
		TestFiles.write(file, text);
	}

	private void chooseDataStore(FileSource store) throws Exception {
		write(adminSettings, "dataStore=" + store.getAbsolutePath() + "\n");
	}

	private long filesUnder(Path p) throws Exception {
		try (Stream<Path> s = Files.walk(p)) {
			return s.filter(Files::isRegularFile).count();
		}
	}

	@Test
	void withNoDataStoreNothingIsWrittenAndTheFirstSignInMakesTheFirstAdministrator() throws Exception {
		assertFalse(manager.isConfigured());
		assertEquals("", manager.getFolder());
		assertTrue(manager.getUserRegistry() instanceof BasicUserRegistry, "the registry lives in memory");
		assertTrue(ServerManagerMain.needsFirstAdministrator(manager.getUserRegistry()));
		assertEquals(0, filesUnder(tempDir), "no file anywhere");
		try (JMXConnector c = connect("alice@example.com", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR)) {
			ServerManagerMBean m = proxy(c);
			assertFalse(m.isConfigured());
			assertEquals("alice@example.com", m.signedInAs());
			assertTrue(m.isPrimaryDomainAdministrator());
			assertEquals(ServerManager.STARTED_BY_SYSTEM, m.getStartedBy());
			assertThrows(RuntimeException.class, () -> m.createRegistry(TYPE, Map.of(FILE, dir.getChild("u.txt").getAbsolutePath()), "bob@example.com", "pw"),
					"a registry is chosen after the data store");
			assertThrows(RuntimeException.class, () -> m.create("one", "FtpServer", "x", Map.of()), "nothing can be installed yet");
		}
		assertEquals(0, filesUnder(tempDir), "still no file anywhere");
		try (JMXConnector c = connect("alice@example.com", "pw-one")) {
			assertTrue(proxy(c).isPrimaryDomainAdministrator(), "the same sign-in works again");
		}
	}

	@Test
	void theDataStoreMovesTheManagerThereAndTheRegistryChoiceIsKeptInIt() throws Exception {
		FileSource store = dir.getChild("store");
		try (JMXConnector c = connect("alice@example.com", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR)) {
			ServerManagerMBean m = proxy(c);
			chooseDataStore(store);
			assertTrue(m.reloadStore());
			assertTrue(m.isConfigured());
			assertEquals(store.getChild("manager").getAbsolutePath(), m.getFolder());
			assertFalse(m.isRegistryChosen());
			assertTrue(m.isPrimaryDomainAdministrator(), "the person who started is still the administrator");

			FileSource users = store.getChild("manager").getChild("users.txt");
			Map<String, String> settings = Map.of(FILE, users.getAbsolutePath());
			assertFalse(m.registryExists(TYPE, settings));
			m.createRegistry(TYPE, settings, "erin@made.org", "erin-pw");
			assertTrue(users.exists(), "a file registry is in the data store");
			m.useRegistry(TYPE, settings, "erin@made.org", "erin-pw");
			assertTrue(m.isRegistryChosen());
		}
		FileSource registryFile = store.getChild("manager").getChild(ServerManagerMain.REGISTRY_FILE);
		assertTrue(registryFile.exists(), "the choice is kept in the data store");
		try (JMXConnector c = connect("erin@made.org", "erin-pw")) {
			assertEquals("erin@made.org", proxy(c).signedInAs());
		}
		assertThrows(SecurityException.class, () -> connect("alice@example.com", "pw-one").close(), "the first administrator was in memory only");

		// a new process finds the same registry from the files alone
		System.clearProperty(UserRegistry.PROPERTY_REGISTRY);
		System.clearProperty(FILE);
		try (ServerManager again = new ServerManager(null, List.of())) {
			ServerManagerMain.applyAdminFiles(adminSettings, again);
			assertTrue(again.isConfigured());
			assertTrue(again.isRegistryChosen());
			assertEquals(TYPE, again.getRegistryType());
			assertFalse(ServerManagerMain.needsFirstAdministrator(again.getUserRegistry()));
			again.getUserRegistry().close();
		}
	}

	@Test
	void aRegistryThatWasChosenAndCanNotBeStartedLetsNoOneIn() throws Exception {
		FileSource store = dir.getChild("store");
		write(store.getChild("manager").getChild(ServerManagerMain.REGISTRY_FILE),
				UserRegistry.PROPERTY_REGISTRY + "=no.such.Registry\n");
		chooseDataStore(store);
		try (ServerManager again = new ServerManager(null, List.of())) {
			ServerManagerMain.applyAdminFiles(adminSettings, again);
			assertTrue(again.getUserRegistry() instanceof UnavailableUserRegistry);
			assertFalse(ServerManagerMain.needsFirstAdministrator(again.getUserRegistry()), "no one can make themselves the administrator");
			assertNotNull(again.getFolder());
		}
	}

	@Test
	void aProcessToldOnlyAtStartDoesNotReload() throws Exception {
		try (ServerManager legacy = new ServerManager(dir.getChild("record"), List.of())) {
			assertTrue(legacy.isConfigured());
			legacy.setUserRegistry(new BasicUserRegistry());
			// no reloader: not an administrator call either, so it is refused first
			assertThrows(SecurityException.class, legacy::reloadStore);
		}
	}
}
