package us.bringardner.parley.net.server;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import javax.management.MBeanServer;
import javax.management.ObjectName;
import javax.management.StandardMBean;
import javax.management.remote.JMXAuthenticator;
import javax.management.remote.JMXConnectorServer;
import javax.management.remote.JMXPrincipal;
import javax.management.remote.JMXServiceURL;
import javax.management.remote.rmi.RMIConnectorServer;
import javax.management.remote.rmi.RMIJRMPServerImpl;
import javax.security.auth.Subject;

/**
 * The main class of a server VM: a child Java process the manager starts to run one or more set-ups. It is not run by
 * hand. On standard input it reads the manager's settings and a one-time password; it then listens on a loopback port and
 * writes what the manager needs to connect (the connector's stub, which holds the port) on standard output. No RMI
 * registry is used, so no other program can put something else in its place. It stops its servers and ends when standard
 * input closes, which is what happens when the manager ends, however it ends.
 *
 * @since 2.0.1
 */
public final class ServerVmMain {

	/** the name the runner is registered under */
	static final String OBJECT_NAME = "us.bringardner.parley:type=ServerRunner";
	/** the user name that goes with the one-time password */
	static final String USER = "manager";
	/** what the line with the connector's stub starts with */
	static final String STUB_LINE = "PARLEY-SERVER-VM ";

	private ServerVmMain() {
	}

	public static void main(String[] args) throws Exception {
		System.setProperty("java.rmi.server.hostname", InetAddress.getLoopbackAddress().getHostAddress());
		DataInputStream in = new DataInputStream(System.in);
		int count = in.readInt();
		for (int i = 0; i < count; i++) {
			System.setProperty(in.readUTF(), in.readUTF());
		}
		byte[] password = in.readUTF().getBytes(StandardCharsets.UTF_8);
		us.bringardner.parley.net.FatalErrorHandler.install(true);
		ServerManagerMain.loadPlugins();
		DefaultServerRunner runner = new DefaultServerRunner(ServerManager.discover());
		Runtime.getRuntime().addShutdownHook(new Thread(runner::close, "ServerVm-shutdown"));

		MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		mbs.registerMBean(new StandardMBean(runner, ServerRunner.class, true), new ObjectName(OBJECT_NAME));
		Map<String, Object> env = new HashMap<>();
		env.put(JMXConnectorServer.AUTHENTICATOR, authenticator(password));
		ServerManagerMain.LoopbackSocketFactory loopback = new ServerManagerMain.LoopbackSocketFactory();
		env.put(RMIConnectorServer.RMI_SERVER_SOCKET_FACTORY_ATTRIBUTE, loopback);
		RMIJRMPServerImpl impl = new RMIJRMPServerImpl(0, null, loopback, env);
		JMXConnectorServer connector = new RMIConnectorServer(new JMXServiceURL("service:jmx:rmi://127.0.0.1"), env, impl, mbs);
		connector.start();

		java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
		try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
			out.writeObject(impl.toStub());
		}
		System.out.println(STUB_LINE + Base64.getEncoder().encodeToString(bytes.toByteArray()));
		System.out.flush();

		try {
			while (in.read() >= 0) {
				// nothing more is sent: only the end matters
			}
		} catch (IOException e) {
			// the manager is gone
		}
		runner.close();
		System.exit(0);
	}

	private static JMXAuthenticator authenticator(byte[] password) {
		return credentials -> {
			if (credentials instanceof String[]) {
				String[] given = (String[]) credentials;
				if (given.length == 2 && USER.equals(given[0]) && given[1] != null
						&& MessageDigest.isEqual(password, given[1].getBytes(StandardCharsets.UTF_8))) {
					Subject subject = new Subject();
					subject.getPrincipals().add(new JMXPrincipal(USER));
					return subject;
				}
			}
			throw new SecurityException("Not let in");
		};
	}
}
