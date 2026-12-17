package us.bringardner.parley.net.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.RMIServerSocketFactory;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;

import javax.management.MBeanServer;
import javax.management.ObjectName;
import javax.management.StandardMBean;
import javax.management.remote.JMXAuthenticator;
import javax.management.remote.JMXConnectorServer;
import javax.management.remote.JMXPrincipal;
import javax.management.remote.JMXServiceURL;
import javax.management.remote.rmi.RMIConnectorServer;
import javax.security.auth.Subject;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.permission.BasicParleyPermission;

/**
 * The process that runs Parley servers for an administrator: it makes a {@link ServerManager}, starts the set-ups
 * that are on, and registers the manager's {@link ServerManagerMBean} on a JMX connector that accepts only this
 * machine and only a user who holds {@value ServerManagerMBean#ADMIN_PERMISSION} in the user registry the settings name.
 * It has no password of its own: the users are the ones every Parley server has ({@code parley.iam.registry}).
 * <p>
 * Settings, as everywhere in Parley ({@code -Dname=value} on the command line, or the file
 * {@code parley-manager.properties} in the settings folder, the command line winning):
 * <ul>
 * <li>{@code parley.manager.folder}: where the set-ups are kept (default: {@code manager} in the settings folder)</li>
 * <li>{@code parley.manager.jmxPort}: the port the JMX connector listens on, on this machine's loopback address only
 * (default {@value #DEFAULT_JMX_PORT})</li>
 * <li>{@code parley.iam.registry} and its own settings: the user registry. Without one the process does not start, so
 * that it is never open to anyone.</li>
 * </ul>
 *
 * @since 2.0.1
 */
public final class ServerManagerMain {

	public static final String PROPERTY_FOLDER = "parley.manager.folder";
	public static final String PROPERTY_JMX_PORT = "parley.manager.jmxPort";
	public static final int DEFAULT_JMX_PORT = 9020;
	/** the settings file in the settings folder */
	public static final String SETTINGS_FILE = "parley-manager.properties";
	/** the name logins are made under in the user registry ({@link Requester#getServerName()}) */
	public static final String LOGIN_SERVER_NAME = "parley-server-manager";

	/**
	 * A third credential, after the user name and the password, that asks to make the first administrator: the registry
	 * has none yet, and the person who connects with this chooses the name and password.
	 */
	public static final String FIRST_ADMINISTRATOR = "first-administrator";

	/**
	 * What a refused sign-in says while there is no administrator yet, in place of "Not let in", so a client that tries
	 * with empty credentials can tell that the first administrator is to be made.
	 */
	public static final String NO_ADMINISTRATOR = "No administrator yet";

	/** The name of the user file the process makes in its own folder when no user registry is set */
	public static final String DEFAULT_USER_FILE = "users.txt";

	/**
	 * The setting that names the administration page's settings file. With it the process keeps nothing of its own on a
	 * disk: where it keeps the set-ups and which user registry it uses are read from the data store that file names, and
	 * until an administrator has chosen a data store it runs nothing and writes nothing (see {@link #runWithAdminFiles}).
	 */
	public static final String PROPERTY_ADMIN_SETTINGS = "parley.admin.settings";

	/** The setting that says who started the process ({@value ServerManager#STARTED_BY_ADMIN} or {@value ServerManager#STARTED_BY_SYSTEM}) */
	public static final String PROPERTY_STARTED_BY = "parley.manager.startedBy";

	/** the administration page's own name for its one setting, where the data store is (its {@code AdminSettings.DATA_STORE}) */
	static final String ADMIN_DATA_STORE = "dataStore";

	/** the folder of the data store that is the process's own */
	static final String STORE_FOLDER = "manager";

	/** the file, in the process's folder of the data store, that holds the registry choice */
	static final String REGISTRY_FILE = "registry.properties";

	private ServerManagerMain() {
	}

	/** A JMX connector on this machine's loopback address that is open only to a user the registry says may manage servers */
	public static final class Connection implements AutoCloseable {
		private final JMXConnectorServer connector;
		private final java.rmi.registry.Registry rmiRegistry;
		private final int port;

		Connection(JMXConnectorServer connector, java.rmi.registry.Registry rmiRegistry, int port) {
			this.connector = connector;
			this.rmiRegistry = rmiRegistry;
			this.port = port;
		}

		/** @return the port the connector is on */
		public int getPort() {
			return port;
		}

		/** @return what a client connects to */
		public JMXServiceURL getUrl() {
			return url(port);
		}

		@Override
		public void close() throws IOException {
			try {
				connector.stop();
			} finally {
				try {
					java.rmi.server.UnicastRemoteObject.unexportObject(rmiRegistry, true);
				} catch (java.rmi.NoSuchObjectException e) {
					// already gone
				}
			}
		}
	}

	/** @return the address a client connects to for a manager on that port of this machine */
	public static JMXServiceURL url(int port) {
		try {
			return new JMXServiceURL("service:jmx:rmi://127.0.0.1:" + port + "/jndi/rmi://127.0.0.1:" + port + "/manager");
		} catch (java.net.MalformedURLException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Register the manager on the platform's MBean server and open the connector for it.
	 *
	 * @param manager what to register
	 * @param port the port to listen on, on the loopback address
	 * @param authenticator who is let in
	 */
	public static Connection open(ServerManager manager, int port, JMXAuthenticator authenticator) throws Exception {
		if (port <= 0 || port > 65535) {
			throw new IllegalArgumentException("The JMX port must be given, 1 to 65535");
		}
		MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		ObjectName name = new ObjectName(ServerManagerMBean.OBJECT_NAME);
		if (mbs.isRegistered(name)) {
			mbs.unregisterMBean(name);
		}
		mbs.registerMBean(new StandardMBean(manager, ServerManagerMBean.class, true), name);
		// only this machine: the registry, and the connector's own objects, accept on the loopback address only
		RMIServerSocketFactory loopback = new LoopbackSocketFactory();
		java.rmi.registry.Registry rmi = LocateRegistry.createRegistry(port, null, loopback);
		Map<String, Object> env = new HashMap<>();
		env.put(JMXConnectorServer.AUTHENTICATOR, authenticator);
		env.put(RMIConnectorServer.RMI_SERVER_SOCKET_FACTORY_ATTRIBUTE, loopback);
		// The connector is made and put in the registry by hand, not through a jndi: address: that needs the module
		// jdk.naming.rmi, which a trimmed Java runtime (the one the servers run on) does not have. The address a client
		// uses (url) is still the jndi one, which the full Java it connects with can read.
		System.setProperty("java.rmi.server.hostname", InetAddress.getLoopbackAddress().getHostAddress());
		javax.management.remote.rmi.RMIJRMPServerImpl impl = new javax.management.remote.rmi.RMIJRMPServerImpl(0, null, loopback, env);
		JMXConnectorServer connector = new RMIConnectorServer(new JMXServiceURL("service:jmx:rmi://127.0.0.1"), env, impl, mbs);
		connector.start();
		rmi.rebind("manager", impl.toStub());
		return new Connection(connector, rmi, port);
	}

	/** accepts connections on the loopback address only */
	private static final class LoopbackSocketFactory implements RMIServerSocketFactory, java.io.Serializable {
		private static final long serialVersionUID = 1L;

		@Override
		public ServerSocket createServerSocket(int port) throws IOException {
			return new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof LoopbackSocketFactory;
		}

		@Override
		public int hashCode() {
			return LoopbackSocketFactory.class.hashCode();
		}
	}

	/**
	 * Let in the user who gives a name and password ({@code String[] {name, password}}, which is what JMX clients send as
	 * their credentials) when the registry says the password is right and the user holds
	 * {@value ServerManagerMBean#ADMIN_PERMISSION}.
	 * <p>
	 * While the registry can be changed and has no such user, a third credential, {@value #FIRST_ADMINISTRATOR}, makes
	 * the first administrator from the name and password given, and lets that user in. It works once: from then on there
	 * is an administrator, and it is refused. The connector is open to this machine only, so only a program on this
	 * machine can do it. While there is no administrator, every other refused sign-in says {@value #NO_ADMINISTRATOR}.
	 */
	public static JMXAuthenticator authenticator(UserRegistry registry) {
		return authenticator(() -> registry);
	}

	/**
	 * Like {@link #authenticator(UserRegistry)} for a registry that can change while the process runs: each sign-in is
	 * checked against the one the supplier gives then.
	 */
	public static JMXAuthenticator authenticator(java.util.function.Supplier<UserRegistry> current) {
		return credentials -> {
			UserRegistry registry = current.get();
			String user = null;
			char[] password = null;
			boolean first = false;
			if (credentials instanceof String[]) {
				String[] given = (String[]) credentials;
				if (given.length == 2 || given.length == 3) {
					user = given[0];
					password = given[1] == null ? null : given[1].toCharArray();
					first = given.length == 3 && FIRST_ADMINISTRATOR.equals(given[2]);
				}
			}
			if (user == null || password == null) {
				throw new SecurityException("A user name and password are needed");
			}
			try {
				if (first) {
					makeFirstAdministrator(registry, user, password);
				}
				Requester requester = Requester.withoutAddress(LOGIN_SERVER_NAME);
				PasswordCredential credential = new PasswordCredential(user, password, requester);
				AuthenticationResult result;
				try {
					result = registry.authenticate(credential);
				} finally {
					credential.clear();
				}
				if (result.getStatus() != AuthenticationResult.Status.AUTHENTICATED) {
					throw refused(registry);
				}
				AuthorizationResult allowed = registry.checkPermission(requester.loggedIn(result),
						new BasicParleyPermission(ServerManagerMBean.ADMIN_PERMISSION, null), null);
				if (allowed.getStatus() != AuthorizationResult.Status.ALLOWED) {
					throw refused(registry);
				}
				Subject subject = new Subject();
				subject.getPrincipals().add(new JMXPrincipal(result.getPrincipal().getName()));
				return subject;
			} finally {
				java.util.Arrays.fill(password, ' ');
			}
		};
	}

	/** @return true when there is no administrator and the registry can be changed, so the first one can be made */
	public static boolean needsFirstAdministrator(UserRegistry registry) {
		return ServerManager.canChange(registry) && !ServerManager.hasAdministrator(registry);
	}

	/** a refused sign-in, after the wait */
	private static SecurityException refused(UserRegistry registry) {
		slowDown();
		return new SecurityException(needsFirstAdministrator(registry) ? NO_ADMINISTRATOR : "Not let in");
	}

	/** Make the user, with the permission, if and only if there is no administrator. */
	static void makeFirstAdministrator(UserRegistry registry, String user, char[] password) {
		synchronized (registry) {
			if (!needsFirstAdministrator(registry)) {
				throw refused(registry);
			}
			if (user.trim().isEmpty() || password.length == 0) {
				throw new SecurityException("A user name and password are needed");
			}
			int at = user.lastIndexOf('@');
			if (at <= 0 || at == user.length() - 1 || user.indexOf('@') != at) {
				throw new SecurityException("The name is name@domain, such as admin@example.com: the domain becomes the primary domain");
			}
			String domain = user.substring(at + 1);
			PrincipalChanges changes = new PrincipalChanges();
			boolean domainThere = false;
			try {
				for (us.bringardner.parley.iam.ParleyPrincipal d : registry.findDomains()) {
					domainThere |= d.getName().equalsIgnoreCase(domain);
				}
			} catch (IOException e) {
				throw new SecurityException("The user registry can't be read now: " + e.getMessage());
			}
			if (!domainThere) {
				changes.createDomain(domain);
			}
			changes.setAttribute(domain, RegistryAdmin.PRIMARY, "true").createUser(user).setPassword(user, password)
					.grant(user, new BasicParleyPermission(ServerManagerMBean.ADMIN_PERMISSION, null));
			try {
				if (!registry.apply(UserRegistry.SUPER_USER, changes)) {
					throw new SecurityException("Not let in");
				}
			} catch (IllegalArgumentException e) {
				// a name the registry can't use, or one that is taken by a user who is not an administrator
				throw new SecurityException(e.getMessage());
			} catch (IOException e) {
				throw new SecurityException("The user registry can't be changed now: " + e.getMessage());
			} finally {
				changes.clear();
			}
		}
	}

	/** a failed login waits, so guessing is slow */
	private static void slowDown() {
		try {
			Thread.sleep(500);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * The user registry the settings name ({@code parley.iam.registry}), started.
	 *
	 * @throws IllegalStateException if none is named
	 */
	static UserRegistry registry() throws Exception {
		return registry(null);
	}

	/**
	 * The user registry the settings name ({@code parley.iam.registry}), started. When they name none, it is a
	 * {@link FileUserRegistry} on {@value #DEFAULT_USER_FILE} in the folder, made empty with only its owner able to read
	 * it if it is not there yet: a new process has no users, and the first person to sign in makes the first
	 * administrator ({@link #FIRST_ADMINISTRATOR}).
	 *
	 * @param folder the process's own folder, or null for none (then a registry must be named)
	 * @throws IllegalStateException if none is named and there is no folder
	 */
	static UserRegistry registry(FileSource folder) throws Exception {
		String className = System.getProperty(UserRegistry.PROPERTY_REGISTRY);
		if (className == null || className.trim().isEmpty()) {
			if (folder == null) {
				throw new IllegalStateException("No user registry: set " + UserRegistry.PROPERTY_REGISTRY
						+ ", so that only an administrator can manage servers");
			}
			FileSource file = folder.getChild(DEFAULT_USER_FILE);
			FileUserRegistry made = new FileUserRegistry();
			if (!made.exists(Map.of(UserRegistry.PROPERTY_REGISTRY + ".file", file.getAbsolutePath()))) {
				made.create(Map.of(UserRegistry.PROPERTY_REGISTRY + ".file", file.getAbsolutePath()));
			}
			made.initialize(file);
			return made;
		}
		Object made = Class.forName(className.trim()).getDeclaredConstructor().newInstance();
		if (!(made instanceof UserRegistry)) {
			throw new IllegalArgumentException(className + " is not a " + UserRegistry.class.getName());
		}
		UserRegistry registry = (UserRegistry) made;
		registry.initialize();
		return registry;
	}

	/** only the owner can read or change the file; where the file system can't, it is left as it is */
	static void ownerOnly(FileSource file) {
		try {
			file.setGroupReadable(false);
			file.setGroupWritable(false);
			file.setOtherReadable(false);
			file.setOtherWritable(false);
		} catch (IOException | RuntimeException e) {
			System.err.println("ServerManager: can't make " + file + " readable by its owner only: " + e);
		}
	}

	/** Read the settings file, if there is one, as defaults under the command line and the -D options. */
	static void readSettingsFile(FileSource confDir) throws IOException {
		FileSource file = confDir.getChild(SETTINGS_FILE);
		if (!file.exists()) {
			return;
		}
		Properties p = new Properties();
		try (InputStream in = file.getInputStream()) {
			p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		}
		for (String name : p.stringPropertyNames()) {
			if (System.getProperty(name) == null) {
				System.setProperty(name, p.getProperty(name));
			}
		}
	}

	/**
	 * The folder of the data store that is the process's own, read from the administration page's settings file.
	 *
	 * @return null while the settings file is not there or names no data store
	 */
	static FileSource storeFolder(FileSource adminSettings) throws IOException {
		if (!adminSettings.exists()) {
			return null;
		}
		Properties p = new Properties();
		try (InputStream in = adminSettings.getInputStream()) {
			p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		}
		String store = p.getProperty(ADMIN_DATA_STORE);
		if (store == null || store.trim().isEmpty()) {
			return null;
		}
		return FileSource.of(store.trim()).getChild(STORE_FOLDER);
	}

	/**
	 * The user registry that the registry file holds, started, or null when there is no such file (no registry was chosen).
	 * A registry that was chosen and can't be started refuses everyone, so that it is never replaced by one that anyone could
	 * make the first administrator of.
	 */
	static UserRegistry storedRegistry(FileSource file) throws IOException {
		if (!file.exists()) {
			return null;
		}
		Properties p = new Properties();
		try (InputStream in = file.getInputStream()) {
			p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		}
		String prefix = UserRegistry.PROPERTY_REGISTRY + ".";
		for (String name : System.getProperties().stringPropertyNames()) {
			if (name.equals(UserRegistry.PROPERTY_REGISTRY) || name.startsWith(prefix)) {
				System.clearProperty(name);
			}
		}
		for (String name : p.stringPropertyNames()) {
			System.setProperty(name, p.getProperty(name));
		}
		try {
			return registry(null);
		} catch (Exception e) {
			System.err.println("ServerManager: the user registry can't be started, so no one is let in: " + e);
			return new us.bringardner.parley.iam.registry.UnavailableUserRegistry(String.valueOf(e.getMessage()));
		}
	}

	/**
	 * Read where the data store is, and set the manager up to match: keep the set-ups in the data store's folder, use the
	 * registry it holds, and start what is on. With no data store chosen the manager has no folder, runs nothing, and uses
	 * a registry that lives in memory only, so the first person to sign in can make the first administrator and nothing
	 * is written anywhere. A registry the manager already uses is kept when the data store holds none.
	 */
	static void applyAdminFiles(FileSource adminSettings, ServerManager manager) throws Exception {
		FileSource folder = storeFolder(adminSettings);
		manager.useFolder(folder);
		if (folder == null) {
			manager.setRegistrySettings(null, null, false);
			if (manager.getUserRegistry() == null) {
				manager.setUserRegistry(new us.bringardner.parley.iam.registry.BasicUserRegistry());
			}
			return;
		}
		FileSource file = folder.getChild(REGISTRY_FILE);
		UserRegistry stored = storedRegistry(file);
		manager.setRegistrySettings(file, folder, stored != null);
		if (stored != null) {
			UserRegistry old = manager.getUserRegistry();
			manager.setUserRegistry(stored);
			if (old != null) {
				try {
					old.close();
				} catch (IOException | RuntimeException e) {
					System.err.println("ServerManager: the old user registry did not close cleanly: " + e);
				}
			}
		} else if (manager.getUserRegistry() == null) {
			manager.setUserRegistry(new us.bringardner.parley.iam.registry.BasicUserRegistry());
		}
		manager.startAll();
	}

	/**
	 * Run for an administration page that owns the files: see {@link #PROPERTY_ADMIN_SETTINGS}.
	 */
	static void runWithAdminFiles(FileSource adminSettings) throws Exception {
		int port = Integer.getInteger(PROPERTY_JMX_PORT, DEFAULT_JMX_PORT);
		ServerManager manager = new ServerManager(null, ServerManager.discover());
		manager.setStartedBy(System.getProperty(PROPERTY_STARTED_BY));
		manager.setStoreReloader(() -> {
			applyAdminFiles(adminSettings, manager);
			return true;
		});
		applyAdminFiles(adminSettings, manager);
		Connection connection = open(manager, port, authenticator(manager::getUserRegistry));
		System.out.println("ServerManager: " + (manager.isConfigured() ? manager.setups().size() + " set-ups" : "no data store yet")
				+ ", JMX on 127.0.0.1:" + connection.getPort() + " for users who hold " + ServerManagerMBean.ADMIN_PERMISSION);
		if (needsFirstAdministrator(manager.getUserRegistry())) {
			System.out.println("ServerManager: there is no administrator yet. The first person to sign in on the administration page makes one.");
		}
		waitForEnd(connection, manager);
	}

	private static void waitForEnd(Connection connection, ServerManager manager) throws InterruptedException {
		CountDownLatch done = new CountDownLatch(1);
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				connection.close();
			} catch (IOException e) {
				// the process is ending
			}
			manager.stopAll();
			try {
				manager.getUserRegistry().close();
			} catch (IOException | RuntimeException e) {
				// the process is ending
			}
			done.countDown();
		}, "ServerManager-shutdown"));
		done.await();
	}

	public static void main(String[] args) throws Exception {
		if (ServerMain.printVersion("ServerManager", args)) {
			return;
		}
		// every address the connector gives out is the loopback address, the only one it listens on
		System.setProperty("java.rmi.server.hostname", InetAddress.getLoopbackAddress().getHostAddress());
		us.bringardner.parley.net.FatalErrorHandler.install(true);
		ServerMain.configure("ServerManager", args);
		String adminSettings = System.getProperty(PROPERTY_ADMIN_SETTINGS);
		if (adminSettings != null && !adminSettings.trim().isEmpty()) {
			runWithAdminFiles(FileSource.of(adminSettings.trim()));
			return;
		}
		FileSource conf = ServerMain.confDir();
		readSettingsFile(conf);
		String folderSetting = System.getProperty(PROPERTY_FOLDER);
		FileSource folder = folderSetting == null || folderSetting.trim().isEmpty() ? conf.getChild("manager")
				: FileSource.of(folderSetting.trim());
		UserRegistry registry;
		try {
			registry = registry(folder);
		} catch (Exception e) {
			System.err.println("ServerManager can't start: " + e.getMessage());
			System.exit(1);
			return;
		}
		int port = Integer.getInteger(PROPERTY_JMX_PORT, DEFAULT_JMX_PORT);
		ServerManager manager = new ServerManager(folder, ServerManager.discover());
		manager.setUserRegistry(registry);
		String named = System.getProperty(UserRegistry.PROPERTY_REGISTRY);
		manager.setRegistrySettings(conf.getChild(SETTINGS_FILE), folder, named != null && !named.trim().isEmpty());
		int running = manager.startAll();
		Connection connection = open(manager, port, authenticator(manager::getUserRegistry));
		System.out.println("ServerManager: " + manager.setups().size() + " set-ups, " + running + " running, JMX on 127.0.0.1:"
				+ connection.getPort() + " for users who hold " + ServerManagerMBean.ADMIN_PERMISSION);
		if (needsFirstAdministrator(manager.getUserRegistry())) {
			System.out.println("ServerManager: there is no administrator yet. The first person to sign in on the administration page makes one.");
		}
		waitForEnd(connection, manager);
	}
}
