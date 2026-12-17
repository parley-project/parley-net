package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.net.TestFiles;
import us.bringardner.parley.net.server.ServerManagerMBean.UserInfo;

/**
 * The first administrator, and the users of the process's own registry, over a real JMX connection on the loopback
 * address: a new process has no users, the first person to sign in makes the first administrator once, and the
 * administrator then adds, changes and removes users.
 */
public class ServerManagerUsersTest {

	@TempDir
	Path tempDir;

	private FileSource dir;
	private FileUserRegistry registry;
	private ServerManager manager;
	private ServerManagerMain.Connection connection;

	/** A registry that can be read but not changed, as a directory service would be */
	private static final class ReadOnlyRegistry extends FileUserRegistry {
		@Override
		public boolean canModify(ParleyPrincipal principal) {
			return false;
		}
	}

	@BeforeEach
	void setUp() throws Exception {
		dir = TestFiles.local(tempDir);
	}

	private void open(FileUserRegistry r, String users) throws Exception {
		registry = r;
		registry.initialize(TestFiles.write(dir.getChild("users.txt"), users));
		manager = new ServerManager(dir.getChild("record"), List.of(new ServerManager.ServerType("QuietServer", "Quiet server",
				"does nothing", ServerManagerTest.QuietServer::new)));
		manager.setUserRegistry(registry);
		int port;
		try (ServerSocket s = new ServerSocket(0)) {
			port = s.getLocalPort();
		}
		connection = ServerManagerMain.open(manager, port, ServerManagerMain.authenticator(registry));
	}

	@AfterEach
	void tearDown() throws Exception {
		if (connection != null) {
			connection.close();
		}
		MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		ObjectName name = new ObjectName(ServerManagerMBean.OBJECT_NAME);
		if (mbs.isRegistered(name)) {
			mbs.unregisterMBean(name);
		}
		if (manager != null) {
			manager.close();
		}
		if (registry != null) {
			registry.close();
		}
	}

	private JMXConnector connect(String... credentials) throws Exception {
		Map<String, Object> env = new HashMap<>();
		env.put(JMXConnector.CREDENTIALS, credentials);
		return JMXConnectorFactory.connect(connection.getUrl(), env);
	}

	private ServerManagerMBean proxy(JMXConnector c) throws Exception {
		return JMX.newMXBeanProxy(c.getMBeanServerConnection(), new ObjectName(ServerManagerMBean.OBJECT_NAME), ServerManagerMBean.class);
	}

	private String refusal(String... credentials) {
		SecurityException e = assertThrows(SecurityException.class, () -> connect(credentials).close());
		return e.getMessage();
	}

	@Test
	void theFirstPersonToSignInMakesTheFirstAdministratorOnce() throws Exception {
		open(new FileUserRegistry(), "# no users\n");
		assertTrue(ServerManagerMain.needsFirstAdministrator(registry));
		// an attempt with empty credentials says what is needed
		assertEquals(ServerManagerMain.NO_ADMINISTRATOR, refusal("", ""));
		assertEquals(ServerManagerMain.NO_ADMINISTRATOR, refusal("alice@example.com", "pw-one"));

		try (JMXConnector c = connect("alice@example.com", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR)) {
			ServerManagerMBean m = proxy(c);
			assertTrue(m.isUsersChangeable());
			List<UserInfo> users = m.users();
			assertEquals(1, users.size());
			assertEquals("alice@example.com", users.get(0).getName());
			assertTrue(users.get(0).isAdministrator());
			assertTrue(users.get(0).isEnabled());
			// the caller is known through the real connection, and the domain of the name is the primary domain
			assertEquals("alice@example.com", m.signedInAs());
			assertEquals("example.com", m.primaryDomain());
			assertTrue(m.isPrimaryDomainAdministrator());
		}
		assertFalse(ServerManagerMain.needsFirstAdministrator(registry));

		// it works once: nobody else can make an administrator this way, and the refusal no longer says it is needed
		assertEquals("Not let in", refusal("mallory@example.com", "pw-two", ServerManagerMain.FIRST_ADMINISTRATOR));
		assertEquals("Not let in", refusal("alice@example.com", "wrong"));
		assertEquals("Not let in", refusal("", ""));
		// the person signs in the usual way afterwards
		try (JMXConnector c = connect("alice@example.com", "pw-one")) {
			assertEquals(1, proxy(c).users().size());
		}
		// the password was kept as a hash, not as it was typed
		assertFalse(TestFiles.read(dir.getChild("users.txt")).contains("pw-one"));
	}

	@Test
	void theFirstAdministratorNeedsADomain() throws Exception {
		open(new FileUserRegistry(), "# no users\n");
		assertTrue(refusal("alice", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR).contains("name@domain"));
		assertTrue(ServerManagerMain.needsFirstAdministrator(registry), "nothing was made");
	}

	@Test
	void anAdministratorWithoutThePrimaryDomainMayNotChangeTheRegistry() throws Exception {
		open(new FileUserRegistry(), "admin , secret-pw , admin\n");
		try (JMXConnector c = connect("admin", "secret-pw")) {
			ServerManagerMBean m = proxy(c);
			assertEquals("admin", m.signedInAs());
			assertEquals("", m.primaryDomain());
			assertFalse(m.isPrimaryDomainAdministrator());
			assertThrows(SecurityException.class, () -> m.createRegistry(FileUserRegistry.class.getName(),
					Map.of("parley.iam.registry.file", dir.getChild("other.txt").getAbsolutePath()), "x@y.org", "pw"));
		}
	}

	@Test
	void aSecondAdministratorOfThePrimaryDomainIsOneToo() throws Exception {
		open(new FileUserRegistry(), "# no users\n");
		try (JMXConnector c = connect("alice@example.com", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR)) {
			proxy(c).addUser("dave@example.com", "pw-four", true);
		}
		try (JMXConnector c = connect("dave@example.com", "pw-four")) {
			assertTrue(proxy(c).isPrimaryDomainAdministrator());
		}
	}

	@Test
	void anAdministratorAddsChangesAndRemovesUsers() throws Exception {
		open(new FileUserRegistry(), "admin , secret-pw , admin\n");
		assertFalse(ServerManagerMain.needsFirstAdministrator(registry));
		try (JMXConnector c = connect("admin", "secret-pw")) {
			ServerManagerMBean m = proxy(c);
			m.addUser("bob", "bobs-pw", false);
			m.addUser("carol", "carols-pw", true);
			Map<String, UserInfo> byName = new HashMap<>();
			for (UserInfo u : m.users()) {
				byName.put(u.getName(), u);
			}
			assertEquals(3, byName.size());
			assertTrue(byName.get("admin").isAdministrator());
			assertFalse(byName.get("bob").isAdministrator());
			assertTrue(byName.get("carol").isAdministrator());

			assertThrows(IllegalArgumentException.class, () -> m.addUser("bob", "again", false));
			assertThrows(IllegalArgumentException.class, () -> m.addUser("dave", "", false));
			assertThrows(IllegalArgumentException.class, () -> m.changePassword("nobody", "x"));
			assertThrows(IllegalArgumentException.class, () -> m.removeUser("nobody"));
		}
		// bob has no administrator permission, so he is not let in; carol is
		assertEquals("Not let in", refusal("bob", "bobs-pw"));
		try (JMXConnector c = connect("carol", "carols-pw")) {
			ServerManagerMBean m = proxy(c);
			m.changePassword("carol", "new-pw");
			m.removeUser("bob");
			assertEquals(2, m.users().size());
		}
		assertEquals("Not let in", refusal("carol", "carols-pw"));
		try (JMXConnector c = connect("carol", "new-pw")) {
			ServerManagerMBean m = proxy(c);
			m.removeUser("admin");
			// carol is the last administrator now
			IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> m.removeUser("carol"));
			assertTrue(e.getMessage().contains("last administrator"), e.getMessage());
			assertEquals(1, m.users().size());
		}
	}

	@Test
	void aRegistryThatCantBeChangedGivesNoFirstAdministratorAndNoUserList() throws Exception {
		open(new ReadOnlyRegistry(), "# no users\n");
		assertFalse(ServerManagerMain.needsFirstAdministrator(registry));
		assertEquals("Not let in", refusal("", ""));
		assertEquals("Not let in", refusal("alice", "pw-one", ServerManagerMain.FIRST_ADMINISTRATOR));
		assertFalse(manager.isUsersChangeable());
		assertThrows(IllegalStateException.class, manager::users);
		assertThrows(IllegalStateException.class, () -> manager.addUser("x", "y", true));
	}

	@Test
	void aManagerWithNoRegistryRefusesTheUserCalls() throws Exception {
		manager = new ServerManager(dir.getChild("record"), List.of());
		assertFalse(manager.isUsersChangeable());
		assertThrows(IllegalStateException.class, manager::users);
		assertThrows(IllegalStateException.class, () -> manager.removeUser("x"));
	}

	@Test
	void withNoRegistrySetAFileInTheFolderIsMadeEmptyAndKept() throws Exception {
		String before = System.getProperty(UserRegistry.PROPERTY_REGISTRY);
		System.clearProperty(UserRegistry.PROPERTY_REGISTRY);
		try {
			FileSource folder = dir.getChild("manager");
			try (UserRegistry first = ServerManagerMain.registry(folder)) {
				assertTrue(folder.getChild(ServerManagerMain.DEFAULT_USER_FILE).exists());
				assertTrue(ServerManagerMain.needsFirstAdministrator(first));
				assertNotNull(first);
				PrincipalChangesHelper.addAdministrator(first, "alice", "pw-one");
			}
			// started again, it reads the file as it is: the user stays and nothing is made empty
			try (UserRegistry second = ServerManagerMain.registry(folder)) {
				assertFalse(ServerManagerMain.needsFirstAdministrator(second));
			}
			// with no folder and no registry there is nothing to start
			assertThrows(IllegalStateException.class, () -> ServerManagerMain.registry(null));
		} finally {
			if (before != null) {
				System.setProperty(UserRegistry.PROPERTY_REGISTRY, before);
			}
		}
	}

	/** makes a user the way the manager does, without a connection */
	private static final class PrincipalChangesHelper {
		static void addAdministrator(UserRegistry registry, String name, String password) throws Exception {
			us.bringardner.parley.iam.PrincipalChanges changes = new us.bringardner.parley.iam.PrincipalChanges()
					.createUser(name).setPassword(name, password.toCharArray())
					.grant(name, new us.bringardner.parley.iam.permission.BasicParleyPermission(ServerManagerMBean.ADMIN_PERMISSION, null));
			assertTrue(registry.apply(UserRegistry.SUPER_USER, changes));
		}
	}
}
