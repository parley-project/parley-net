package us.bringardner.parley.net.server;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.ObjectInputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.management.JMX;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.rmi.RMIConnector;
import javax.management.remote.rmi.RMIServer;

/** The manager's end of one server VM: the child process, and the connection to its {@link ServerRunner}. */
class ServerVm implements AutoCloseable {

	private static final long LAUNCH_TIMEOUT_SECONDS = 60;

	private final Process process;
	private JMXConnector connector;
	private ServerRunner runner;

	private ServerVm(Process process) {
		this.process = process;
	}

	/**
	 * Start a server VM and connect to it.
	 *
	 * @param command  the Java program, its options, the class path and {@link ServerVmMain}
	 * @param settings the system properties the child is to have
	 * @throws IOException if it can't be started or does not answer
	 */
	static ServerVm launch(List<String> command, Map<String, String> settings) throws IOException {
		byte[] random = new byte[32];
		new SecureRandom().nextBytes(random);
		String password = Base64.getEncoder().encodeToString(random);

		Process p = new ProcessBuilder(command).start();
		ServerVm vm = new ServerVm(p);
		boolean connected = false;
		try {
			CompletableFuture<String> stub = new CompletableFuture<>();
			pump(p.getInputStream(), System.out, stub);
			pump(p.getErrorStream(), System.err, null);
			DataOutputStream out = new DataOutputStream(p.getOutputStream());
			out.writeInt(settings.size());
			for (Map.Entry<String, String> e : settings.entrySet()) {
				out.writeUTF(e.getKey());
				out.writeUTF(e.getValue());
			}
			out.writeUTF(password);
			// left open: the child ends when it closes
			out.flush();
			RMIServer server;
			try (ObjectInputStream in = new ObjectInputStream(
					new ByteArrayInputStream(Base64.getDecoder().decode(stub.get(LAUNCH_TIMEOUT_SECONDS, TimeUnit.SECONDS))))) {
				server = (RMIServer) in.readObject();
			}
			RMIConnector c = new RMIConnector(server, null);
			c.connect(Map.of(JMXConnector.CREDENTIALS, new String[] { ServerVmMain.USER, password }));
			vm.connector = c;
			vm.runner = JMX.newMXBeanProxy(c.getMBeanServerConnection(), new ObjectName(ServerVmMain.OBJECT_NAME), ServerRunner.class);
			connected = true;
			return vm;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted while the server VM started", e);
		} catch (ExecutionException e) {
			throw new IOException(e.getCause().getMessage(), e);
		} catch (TimeoutException e) {
			throw new IOException("the server VM did not answer in " + LAUNCH_TIMEOUT_SECONDS + " seconds", e);
		} catch (ClassNotFoundException | javax.management.MalformedObjectNameException e) {
			throw new IOException(e);
		} finally {
			if (!connected) {
				vm.close();
			}
		}
	}

	/** copy what the child prints to what this process prints; the stub's line is taken out */
	private static void pump(InputStream from, PrintStream to, CompletableFuture<String> stub) {
		Thread t = new Thread(() -> {
			String last = "";
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(from, Charset.defaultCharset()))) {
				for (String line = reader.readLine(); line != null; line = reader.readLine()) {
					if (stub != null && !stub.isDone() && line.startsWith(ServerVmMain.STUB_LINE)) {
						stub.complete(line.substring(ServerVmMain.STUB_LINE.length()));
					} else {
						last = line;
						to.println(line);
					}
				}
			} catch (IOException e) {
				// the child is gone
			}
			if (stub != null) {
				stub.completeExceptionally(new IOException("the server VM ended as it started" + (last.isEmpty() ? "" : ": " + last)));
			}
		}, "ServerVm-output");
		t.setDaemon(true);
		t.start();
	}

	ServerRunner runner() {
		return runner;
	}

	boolean isAlive() {
		return process.isAlive();
	}

	/** @return the exit code; only for one that has ended */
	int exitCode() {
		return process.exitValue();
	}

	long pid() {
		return process.pid();
	}

	/** End the child: its input is closed, so it stops its servers and exits; one that does not is killed. */
	@Override
	public void close() {
		if (connector != null) {
			try {
				connector.close();
			} catch (IOException e) {
				// it has gone
			}
		}
		try {
			process.getOutputStream().close();
		} catch (IOException e) {
			// it has gone
		}
		try {
			if (!process.waitFor(ServerManager.STOP_TIMEOUT + 5000, TimeUnit.MILLISECONDS)) {
				process.destroyForcibly();
			}
		} catch (InterruptedException e) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
		}
	}
}
