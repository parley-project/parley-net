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
	 */
	public static JMXAuthenticator authenticator(UserRegistry registry) {
		return credentials -> {
			String user = null;
			char[] password = null;
			if (credentials instanceof String[] && ((String[]) credentials).length == 2) {
				user = ((String[]) credentials)[0];
				password = ((String[]) credentials)[1] == null ? null : ((String[]) credentials)[1].toCharArray();
			}
			if (user == null || password == null) {
				throw new SecurityException("A user name and password are needed");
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
				slowDown();
				throw new SecurityException("Not let in");
			}
			AuthorizationResult allowed = registry.checkPermission(requester.loggedIn(result),
					new BasicParleyPermission(ServerManagerMBean.ADMIN_PERMISSION, null), null);
			if (allowed.getStatus() != AuthorizationResult.Status.ALLOWED) {
				slowDown();
				throw new SecurityException("Not let in");
			}
			Subject subject = new Subject();
			subject.getPrincipals().add(new JMXPrincipal(result.getPrincipal().getName()));
			return subject;
		};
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
			throw new IllegalStateException("No user registry: set " + UserRegistry.PROPERTY_REGISTRY
					+ ", so that only an administrator can manage servers");
		}
		Object made = Class.forName(className.trim()).getDeclaredConstructor().newInstance();
		if (!(made instanceof UserRegistry)) {
			throw new IllegalArgumentException(className + " is not a " + UserRegistry.class.getName());
		}
		UserRegistry registry = (UserRegistry) made;
		registry.initialize();
		return registry;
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

	public static void main(String[] args) throws Exception {
		if (ServerMain.printVersion("ServerManager", args)) {
			return;
		}
		// every address the connector gives out is the loopback address, the only one it listens on
		System.setProperty("java.rmi.server.hostname", InetAddress.getLoopbackAddress().getHostAddress());
		us.bringardner.parley.net.FatalErrorHandler.install(true);
		ServerMain.configure("ServerManager", args);
		FileSource conf = ServerMain.confDir();
		readSettingsFile(conf);
		UserRegistry registry;
		try {
			registry = registry();
		} catch (Exception e) {
			System.err.println("ServerManager can't start: " + e.getMessage());
			System.exit(1);
			return;
		}
		String folderSetting = System.getProperty(PROPERTY_FOLDER);
		FileSource folder = folderSetting == null || folderSetting.trim().isEmpty() ? conf.getChild("manager")
				: FileSource.of(folderSetting.trim());
		int port = Integer.getInteger(PROPERTY_JMX_PORT, DEFAULT_JMX_PORT);
		ServerManager manager = new ServerManager(folder, ServerManager.discover());
		int running = manager.startAll();
		Connection connection = open(manager, port, authenticator(registry));
		System.out.println("ServerManager: " + manager.setups().size() + " set-ups, " + running + " running, JMX on 127.0.0.1:"
				+ connection.getPort() + " for users who hold " + ServerManagerMBean.ADMIN_PERMISSION);
		CountDownLatch done = new CountDownLatch(1);
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				connection.close();
			} catch (IOException e) {
				// the process is ending
			}
			manager.stopAll();
			try {
				registry.close();
			} catch (IOException e) {
				// the process is ending
			}
			done.countDown();
		}, "ServerManager-shutdown"));
		done.await();
	}
}
