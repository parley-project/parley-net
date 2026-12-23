package us.bringardner.parley.net.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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
import us.bringardner.parley.plugin.PluginReport;
import us.bringardner.parley.plugin.Plugins;

/**
 * The process that runs Parley servers for an administrator: it makes a {@link ServerManager}, starts the set-ups
 * that are on, and registers the manager's {@link ServerManagerMBean} on a JMX connector that accepts only this
 * machine and only a user who holds {@value ServerManagerMBean#ADMIN_PERMISSION} in the user registry the settings name.
 * It has no password of its own: the users are the ones every Parley server has ({@code parley.iam.registry}).
 * <p>
 * It needs two settings, as everywhere in Parley ({@code -Dname=value} on the command line, or the file
 * {@code parley-manager.properties} in the settings folder, the command line winning), and runs nothing without them:
 * <ul>
 * <li>{@code parley.manager.dataStore}: where the data store is, a path or a file source address. The process keeps its
 * set-ups in the folder {@value #STORE_FOLDER} of it.</li>
 * <li>{@code parley.iam.registry} and its own settings: the user registry, who may sign in.</li>
 * </ul>
 * Without one of them the process stays up, so that the administration page can say what is missing, and lets nobody in:
 * every sign-in is refused with a message naming the setting. Another setting is
 * {@code parley.manager.jmxPort}, the port the JMX connector listens on, on this machine's loopback address only
 * (default {@value #DEFAULT_JMX_PORT}).
 * <p>
 * A server is found on the class path, or in a plugin folder: its jar, listed in
 * {@code META-INF/services/us.bringardner.parley.net.server.ParleyServer}, in the {@value #PLUGIN_APPLICATION} or the shared
 * folder of {@link us.bringardner.parley.plugin.PluginFolders} (for example
 * {@code /usr/local/lib/parley/manager/plugins}). The folders are read once, as the process starts.
 * <p>
 * The first administrator is made with {@code add-administrator name@domain} as the first argument, once, by the person
 * who installs it: see {@link #addAdministrator}.
 *
 * @since 2.0.1
 */
public final class ServerManagerMain {

	public static final String PROPERTY_JMX_PORT = "parley.manager.jmxPort";
	public static final int DEFAULT_JMX_PORT = 9020;
	/** the settings file in the settings folder */
	public static final String SETTINGS_FILE = "parley-manager.properties";
	/** the name logins are made under in the user registry ({@link Requester#getServerName()}) */
	public static final String LOGIN_SERVER_NAME = "parley-server-manager";

	/** The setting that says where the data store is: a path or a file source address */
	public static final String PROPERTY_DATA_STORE = "parley.manager.dataStore";

	/**
	 * The folders, separated by commas, that a Java for a server VM may be chosen from. The Java that runs the manager is
	 * always allowed. Only the settings give this: the administration page can't change it.
	 */
	public static final String PROPERTY_JAVA_FOLDERS = "parley.manager.javaFolders";

	/**
	 * Java options of every server VM; with {@code .<VM name>} added, of that one. The administration page can't change
	 * them, and they may hold what it refuses.
	 */
	public static final String PROPERTY_JAVA_OPTIONS = "parley.manager.javaOptions";

	/** The setting that says who started the process ({@value ServerManager#STARTED_BY_ADMIN} or {@value ServerManager#STARTED_BY_SYSTEM}) */
	public static final String PROPERTY_STARTED_BY = "parley.manager.startedBy";

	/** the first argument that makes the program add an administrator and end, instead of running servers */
	public static final String ADD_ADMINISTRATOR = "add-administrator";
	/** The command that asks a process that is running to end: {@code stop name@domain} */
	public static final String STOP = "stop";

	/** the name the process's plugin folders are found under */
	public static final String PLUGIN_APPLICATION = "manager";

	/** the folder of the data store that is the process's own */
	static final String STORE_FOLDER = "manager";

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
	 * @param manager what to register, or null when the process is not set up (the connector is up, but lets no one in)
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
		if (manager != null) {
			mbs.registerMBean(new StandardMBean(manager, ServerManagerMBean.class, true), name);
		}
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
	static final class LoopbackSocketFactory implements RMIServerSocketFactory, java.io.Serializable {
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
			if (credentials instanceof String[]) {
				String[] given = (String[]) credentials;
				if (given.length == 2) {
					user = given[0];
					password = given[1] == null ? null : given[1].toCharArray();
				}
			}
			if (user == null || password == null) {
				throw new SecurityException("A user name and password are needed");
			}
			try {
				Requester requester = Requester.withoutAddress(LOGIN_SERVER_NAME);
				PasswordCredential credential = new PasswordCredential(user, password, requester);
				AuthenticationResult result;
				try {
					result = registry.authenticate(credential);
				} finally {
					credential.clear();
				}
				if (result.getStatus() != AuthenticationResult.Status.AUTHENTICATED) {
					throw refused();
				}
				AuthorizationResult allowed = registry.checkPermission(requester.loggedIn(result),
						new BasicParleyPermission(ServerManagerMBean.ADMIN_PERMISSION, null), null);
				if (allowed.getStatus() != AuthorizationResult.Status.ALLOWED) {
					throw refused();
				}
				Subject subject = new Subject();
				subject.getPrincipals().add(new JMXPrincipal(result.getPrincipal().getName()));
				return subject;
			} finally {
				java.util.Arrays.fill(password, ' ');
			}
		};
	}

	/**
	 * The authenticator of a process that is not set up: it lets no one in, and says why, so that the administration page
	 * can tell its user which setting is missing.
	 *
	 * @param problem what is missing, in words
	 */
	public static JMXAuthenticator refusing(String problem) {
		return credentials -> {
			slowDown();
			throw new SecurityException(NOT_SET_UP + problem);
		};
	}

	/** what a refused sign-in starts with while the process is not set up; the rest names the missing setting */
	public static final String NOT_SET_UP = "The process that runs the servers is not set up: ";

	/** a refused sign-in, after the wait */
	private static SecurityException refused() {
		slowDown();
		return new SecurityException("Not let in");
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
		String className = System.getProperty(UserRegistry.PROPERTY_REGISTRY);
		if (className == null || className.trim().isEmpty()) {
			throw new IllegalStateException("The setting " + UserRegistry.PROPERTY_REGISTRY + " (the user registry) is missing");
		}
		Object made = Class.forName(className.trim()).getDeclaredConstructor().newInstance();
		if (!(made instanceof UserRegistry)) {
			throw new IllegalArgumentException(className + " is not a " + UserRegistry.class.getName());
		}
		UserRegistry registry = (UserRegistry) made;
		registry.initialize();
		return registry;
	}

	/**
	 * When the settings name a users file ({@link FileUserRegistry}) that is not there yet, make it, empty, with the folders
	 * above it: the first administrator is what puts the first user in it. A file that is there is left alone, and so is any
	 * other kind of registry.
	 */
	private static void createUsersFile() throws Exception {
		String className = System.getProperty(UserRegistry.PROPERTY_REGISTRY);
		String path = System.getProperty(FileUserRegistry.PROPERTY_REGISTRY_FILE);
		if (className == null || path == null || path.trim().isEmpty()
				|| !FileUserRegistry.class.isAssignableFrom(Class.forName(className.trim()))) {
			return;
		}
		FileSource file = FileSource.of(path.trim());
		if (file.exists()) {
			return;
		}
		FileSource parent = file.getParentFile();
		if (parent != null && !parent.exists() && !parent.mkdirs()) {
			throw new IOException("The folder " + parent + " for the users file can't be made");
		}
		if (!file.createNewFile()) {
			throw new IOException("The users file " + file + " can't be made");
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

	/** @return the folder the set-ups are kept in, inside the data store the settings name, or null when the setting is missing */
	static FileSource managerFolder() throws IOException {
		String store = System.getProperty(PROPERTY_DATA_STORE);
		if (store == null || store.trim().isEmpty()) {
			return null;
		}
		return FileSource.of(store.trim()).getChild(STORE_FOLDER);
	}

	/**
	 * Add a user who holds {@value ServerManagerMBean#ADMIN_PERMISSION} to the user registry the settings name, for the
	 * person who installs the system: nothing else can make the first one. The registry's primary domain is the domain of
	 * the first administrator: when the registry has none yet, this user's domain becomes it. The registry is whatever the
	 * settings name (a file, a database, ...), read from the same settings as the process that runs the servers.
	 *
	 * @param name name@domain
	 * @param password the password to give the user; cleared before this returns
	 * @param out where a message for the person goes
	 * @return null when the user was added, otherwise why not
	 */
	static String addAdministrator(String name, char[] password, java.io.PrintStream out) {
		try {
			if (name == null || name.trim().isEmpty() || password == null || password.length == 0) {
				return "A user name and password are needed";
			}
			int at = name.lastIndexOf('@');
			if (at <= 0 || at == name.length() - 1 || name.indexOf('@') != at) {
				return "The name is name@domain, such as admin@example.com";
			}
			String domain = name.substring(at + 1);
			UserRegistry registry;
			try {
				createUsersFile();
				registry = registry();
			} catch (Exception e) {
				return "The user registry can't be started: " + e.getMessage();
			}
			try {
				if (!canChange(registry)) {
					return "The user registry can't be changed from here";
				}
				boolean domainThere = false;
				for (us.bringardner.parley.iam.ParleyPrincipal d : registry.findDomains()) {
					domainThere |= d.getName().equalsIgnoreCase(domain);
				}
				boolean makePrimary = RegistryAdmin.primaryDomainOf(registry) == null;
				PrincipalChanges changes = new PrincipalChanges();
				if (!domainThere) {
					changes.createDomain(domain);
				}
				if (makePrimary) {
					changes.setAttribute(domain, RegistryAdmin.PRIMARY, "true");
				}
				changes.createUser(name).setPassword(name, password)
						.grant(name, new BasicParleyPermission(ServerManagerMBean.ADMIN_PERMISSION, null));
				try {
					if (!registry.apply(UserRegistry.SUPER_USER, changes)) {
						return "The user registry did not accept the change";
					}
				} finally {
					changes.clear();
				}
				out.println("Added " + name + " as an administrator" + (makePrimary ? ", and made " + domain + " the primary domain" : "")
						+ ". Only administrators of the primary domain can sign in to the administration page.");
				return null;
			} finally {
				try {
					registry.close();
				} catch (IOException | RuntimeException e) {
					// nothing more to do
				}
			}
		} catch (IllegalArgumentException e) {
			// a name the registry can't use, or one that is taken
			return e.getMessage();
		} catch (IOException e) {
			return "The user registry can't be read or changed: " + e.getMessage();
		} finally {
			if (password != null) {
				java.util.Arrays.fill(password, ' ');
			}
		}
	}

	/** the password, asked for at the keyboard (twice, not shown) or, with no keyboard, one line of standard input */
	private static char[] readPassword(String name) throws IOException {
		return readPassword(name, true);
	}

	/** @param confirm whether to ask a second time, for a password that is being made */
	private static char[] readPassword(String name, boolean confirm) throws IOException {
		return readPassword(name, confirm, System.console(), System.in);
	}

	/**
	 * @param console the keyboard, or null when there is none: then one line of {@code in} is the password
	 * @param in      where the line is read from when there is no console
	 */
	static char[] readPassword(String name, boolean confirm, java.io.Console console, java.io.InputStream in) throws IOException {
		if (console != null) {
			char[] first = console.readPassword("Password for %s: ", name);
			if (first == null || !confirm) {
				return first;
			}
			char[] again = console.readPassword("Password again: ");
			if (again == null || !java.util.Arrays.equals(first, again)) {
				java.util.Arrays.fill(first, ' ');
				if (again != null) {
					java.util.Arrays.fill(again, ' ');
				}
				System.err.println("The two passwords are not the same");
				return null;
			}
			java.util.Arrays.fill(again, ' ');
			return first;
		}
		java.io.BufferedReader reader = new java.io.BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
		String line = reader.readLine();
		return line == null ? null : line.toCharArray();
	}

	/** {@code add-administrator name@domain [-Dname=value ...]}: returns the exit status */
	static int runAddAdministrator(String[] args) throws IOException {
		if (args.length < 2) {
			System.err.println("Usage: add-administrator name@domain [-Dsetting=value ...]");
			return 2;
		}
		for (int i = 2; i < args.length; i++) {
			if (args[i].startsWith("-D") && args[i].indexOf('=') > 2) {
				System.setProperty(args[i].substring(2, args[i].indexOf('=')), args[i].substring(args[i].indexOf('=') + 1));
			}
		}
		readSettingsFile(ServerMain.confDir());
		char[] password = readPassword(args[1]);
		if (password == null) {
			System.err.println("No password was given");
			return 1;
		}
		String problem = addAdministrator(args[1], password, System.out);
		if (problem != null) {
			System.err.println("Not added: " + problem);
			return 1;
		}
		return 0;
	}

	/** What the process does when it is asked to end: exit a moment later, so the call that asked gets its answer first */
	static Runnable endTheProcess() {
		return () -> {
			Thread t = new Thread(() -> {
				try {
					Thread.sleep(300);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				System.exit(0);
			}, "ServerManager-end");
			t.setDaemon(true);
			t.start();
		};
	}

	/** @return true for what a person types at the console to end the process */
	static boolean isStopWord(String line) {
		if (line == null) {
			return false;
		}
		String w = line.trim().toLowerCase(java.util.Locale.ROOT);
		return w.equals("stop") || w.equals("quit") || w.equals("exit");
	}

	/**
	 * Watch what is typed at the console and end the process when it is {@code stop}, {@code quit} or {@code exit}. With no
	 * console (a service, whose input is closed) it ends quietly and the process is not affected.
	 *
	 * @param in what is typed
	 * @param end what to do when the process is asked to end
	 * @return the thread that reads, already started
	 */
	static Thread watchConsole(java.io.InputStream in, Runnable end) {
		Thread t = new Thread(() -> {
			try (java.io.BufferedReader reader = new java.io.BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
				for (String line = reader.readLine(); line != null; line = reader.readLine()) {
					if (isStopWord(line)) {
						System.out.println("ServerManager: ending");
						end.run();
						return;
					}
				}
			} catch (IOException e) {
				// no console: nothing to watch
			}
		}, "ServerManager-console");
		t.setDaemon(true);
		t.start();
		return t;
	}

	/** {@code stop name@domain [-Dname=value ...]}: asks the manager that is running to end; returns the exit status */
	static int runStop(String[] args) throws IOException {
		return runStop(args, System.console(), System.in);
	}

	/** @param console the keyboard, or null when there is none (a test, a script): the password is then a line of {@code in} */
	static int runStop(String[] args, java.io.Console console, java.io.InputStream in) throws IOException {
		if (args.length < 2) {
			System.err.println("Usage: " + STOP + " name@domain [-Dsetting=value ...]");
			return 2;
		}
		for (int i = 2; i < args.length; i++) {
			if (args[i].startsWith("-D") && args[i].indexOf('=') > 2) {
				System.setProperty(args[i].substring(2, args[i].indexOf('=')), args[i].substring(args[i].indexOf('=') + 1));
			}
		}
		readSettingsFile(ServerMain.confDir());
		int port = Integer.getInteger(PROPERTY_JMX_PORT, DEFAULT_JMX_PORT);
		char[] password = readPassword(args[1], false, console, in);
		if (password == null) {
			System.err.println("No password was given");
			return 1;
		}
		try {
			Map<String, Object> env = new HashMap<>();
			env.put(javax.management.remote.JMXConnector.CREDENTIALS, new String[] { args[1], new String(password) });
			try (javax.management.remote.JMXConnector c = javax.management.remote.JMXConnectorFactory.connect(url(port), env)) {
				ServerManagerMBean m = javax.management.JMX.newMXBeanProxy(c.getMBeanServerConnection(),
						new ObjectName(ServerManagerMBean.OBJECT_NAME), ServerManagerMBean.class);
				m.shutdown();
			}
			System.out.println("ServerManager: asked to end");
			return 0;
		} catch (SecurityException e) {
			System.err.println("Not let in: " + e.getMessage());
			return 1;
		} catch (IllegalStateException e) {
			System.err.println("Not ended: " + e.getMessage());
			return 1;
		} catch (IOException | javax.management.JMException e) {
			System.err.println("There is no manager to ask on 127.0.0.1:" + port + ": " + e.getMessage());
			return 1;
		} finally {
			java.util.Arrays.fill(password, ' ');
		}
	}

	private static void waitForEnd(Connection connection, ServerManager manager) throws InterruptedException {
		CountDownLatch done = new CountDownLatch(1);
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				connection.close();
			} catch (IOException e) {
				// the process is ending
			}
			if (manager != null) {
				manager.stopAll();
				try {
					manager.getUserRegistry().close();
				} catch (IOException | RuntimeException e) {
					// the process is ending
				}
			}
			done.countDown();
		}, "ServerManager-shutdown"));
		done.await();
	}

	/**
	 * Load the jars in the process's plugin folders, so that {@link ServerManager#discover()} finds the servers in them,
	 * and say what was loaded and what was left out.
	 */
	static void loadPlugins() {
		PluginReport report = Plugins.load(PLUGIN_APPLICATION, false);
		if (!report.entries().isEmpty() || !report.warnings().isEmpty() || report.notLoaded() != null) {
			System.out.println(report.text());
		}
	}

	/**
	 * What a server VM is given as system properties: the manager's Parley settings, and what was set for it on its command
	 * line or in its settings file.
	 *
	 * @param before the system properties the process began with, before the settings were read
	 */
	static Map<String, String> serverVmSettings(Properties before) {
		java.util.Set<String> wanted = new java.util.TreeSet<>();
		for (String name : System.getProperties().stringPropertyNames()) {
			if (name.startsWith("parley.") || name.startsWith("javax.net.ssl.")
					|| !java.util.Objects.equals(System.getProperty(name), before.getProperty(name))) {
				wanted.add(name);
			}
		}
		for (String arg : java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()) {
			if (arg.startsWith("-D")) {
				int eq = arg.indexOf('=');
				wanted.add(eq < 0 ? arg.substring(2) : arg.substring(2, eq));
			}
		}
		Map<String, String> ret = new java.util.LinkedHashMap<>();
		for (String name : wanted) {
			String value = System.getProperty(name);
			if (value != null && !name.startsWith("com.sun.management.") && !name.startsWith("java.")) {
				ret.put(name, value);
			}
		}
		return ret;
	}

	public static void main(String[] args) throws Exception {
		if (ServerMain.printVersion("ServerManager", args)) {
			return;
		}
		if (args.length > 0 && ADD_ADMINISTRATOR.equals(args[0])) {
			System.exit(runAddAdministrator(args));
			return;
		}
		if (args.length > 0 && STOP.equals(args[0])) {
			System.exit(runStop(args));
			return;
		}
		Properties before = (Properties) System.getProperties().clone();
		// every address the connector gives out is the loopback address, the only one it listens on
		System.setProperty("java.rmi.server.hostname", InetAddress.getLoopbackAddress().getHostAddress());
		us.bringardner.parley.net.FatalErrorHandler.install(true);
		ServerMain.configure("ServerManager", args);
		readSettingsFile(ServerMain.confDir());
		int port = Integer.getInteger(PROPERTY_JMX_PORT, DEFAULT_JMX_PORT);
		// after the settings file, which may say where the folders are
		loadPlugins();
		ServerManager manager = null;
		String problem = null;
		try {
			FileSource folder = managerFolder();
			if (folder == null) {
				problem = "the setting " + PROPERTY_DATA_STORE + " (where the data store is) is missing";
			} else if (System.getProperty(UserRegistry.PROPERTY_REGISTRY, "").trim().isEmpty()) {
				problem = "the setting " + UserRegistry.PROPERTY_REGISTRY + " (the user registry) is missing";
			} else {
				UserRegistry registry = registry();
				manager = new ServerManager(folder, ServerManager.discover());
				manager.setUserRegistry(registry);
				manager.setDataStore(System.getProperty(PROPERTY_DATA_STORE));
				manager.setStartedBy(System.getProperty(PROPERTY_STARTED_BY));
				manager.setShutdownAction(endTheProcess());
				Map<String, String> forServerVms = serverVmSettings(before);
				manager.setServerVmSettings(() -> forServerVms);
			}
		} catch (Exception e) {
			problem = "the data store or the user registry can't be used: " + e.getMessage();
			manager = null;
		}
		if (manager == null) {
			System.err.println("ServerManager is not set up: " + problem + ". It runs nothing and lets no one in until that is fixed and it is started again.");
			Connection connection = open(null, port, refusing(problem));
			System.out.println("ServerManager: not set up, JMX on 127.0.0.1:" + connection.getPort() + ". Type stop and press Enter to end it.");
			watchConsole(System.in, endTheProcess());
			waitForEnd(connection, null);
			return;
		}
		int running = manager.startAll();
		Connection connection = open(manager, port, authenticator(manager::getUserRegistry));
		System.out.println("ServerManager: " + manager.setups().size() + " set-ups, " + running + " running, JMX on 127.0.0.1:"
				+ connection.getPort() + " for users who hold " + ServerManagerMBean.ADMIN_PERMISSION);
		if (!hasAdministratorHint(manager.getUserRegistry())) {
			System.out.println("ServerManager: the user registry has no administrator yet. Make one with: parley-manager "
					+ ADD_ADMINISTRATOR + " name@domain");
		}
		System.out.println("ServerManager: type stop and press Enter to end it, or run: parley-manager " + STOP + " name@domain");
		watchConsole(System.in, endTheProcess());
		waitForEnd(connection, manager);
	}

	/** @return false when the registry can be changed and has no administrator, so no one can sign in */
	private static boolean hasAdministratorHint(UserRegistry registry) {
		return !canChange(registry) || ServerManager.hasAdministrator(registry);
	}

	/** @return true if there is a registry and it lets the process change it */
	static boolean canChange(UserRegistry registry) {
		return ServerManager.canChange(registry);
	}
}
