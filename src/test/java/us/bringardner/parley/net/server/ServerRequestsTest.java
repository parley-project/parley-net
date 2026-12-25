package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import us.bringardner.parley.net.TestFiles;

/** A request carried from one server to another through the manager: in its own Java virtual machine and in a server VM. */
public class ServerRequestsTest {

	/** a server that needs one thing, and only asks */
	public static class AskingServer extends ServerManagerTest.QuietServer {
		@Override
		public ServerRequests getServerRequests() {
			return new ServerRequests() {
				@Override
				public List<ServerRequest> getRequests() {
					return List.of(new ServerRequest("1", "test.thing", "I need a thing", "thing=a\nsize=2"));
				}
			};
		}
	}

	/** a server that accepts it, and lists what it was given so that the test can see it from another VM */
	public static class AcceptingServer extends ServerManagerTest.QuietServer {
		private volatile String got;

		@Override
		public ServerRequests getServerRequests() {
			return new ServerRequests() {
				@Override
				public List<ServerRequest> getRequests() {
					String seen = got;
					return seen == null ? List.of() : List.of(new ServerRequest("got", "test.got", "", seen));
				}

				@Override
				public Set<String> getAcceptedLabels() {
					return Set.of("test.thing");
				}

				@Override
				public void accept(String label, String details, String user) {
					if (details.isEmpty()) {
						throw new IllegalArgumentException("No thing given");
					}
					got = label + " " + details + " " + user;
				}
			};
		}
	}

	@TempDir
	Path tempDir;

	@ParameterizedTest
	@ValueSource(strings = { "", "other" })
	void aRequestGoesFromTheServerThatAsksToOneThatAccepts(String vm) throws Exception {
		try (ServerManager manager = manager()) {
			assertEquals(List.of(), manager.create("a", "AskingServer", "a", settings(new AskingServer())));
			assertEquals(List.of(), manager.create("b", "AcceptingServer", "b", settings(new AcceptingServer())));
			manager.setVmName("b", vm);

			// not running: nothing asked and nothing accepted
			assertEquals(List.of(), manager.serverRequests("a"));
			assertEquals(List.of(), manager.acceptedRequests("b"));
			assertThrows(IllegalStateException.class, () -> manager.acceptRequest("b", "test.thing", "x"));
			assertThrows(IllegalArgumentException.class, () -> manager.serverRequests("none"));

			manager.start("a");
			manager.start("b");
			assertEquals(List.of(), manager.acceptedRequests("a"));
			assertEquals(List.of("test.thing"), manager.acceptedRequests("b"));
			ServerRequest asked = manager.serverRequests("a").get(0);
			assertEquals("1", asked.getId());
			assertEquals("I need a thing", asked.getSummary());

			manager.acceptRequest("b", asked.getLabel(), asked.getDetails());
			assertEquals("test.thing thing=a\nsize=2 " + manager.signedInAs(),
					manager.serverRequests("b").get(0).getDetails());

			assertThrows(IllegalArgumentException.class, () -> manager.acceptRequest("b", "test.other", "x"));
			assertThrows(IllegalArgumentException.class, () -> manager.acceptRequest("b", "test.thing", ""));
			assertThrows(IllegalArgumentException.class, () -> manager.acceptRequest("a", "test.thing", "x"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "quiet" })
	void aServerThatTakesNoPartSaysSo(String vm) throws Exception {
		try (ServerManager manager = manager()) {
			assertEquals(List.of(), manager.create("q", "QuietServer", "q", settings(new ServerManagerTest.QuietServer())));
			manager.setVmName("q", vm);
			manager.start("q");
			assertEquals(List.of(), manager.serverRequests("q"));
			assertEquals(List.of(), manager.acceptedRequests("q"));
			IllegalStateException e = assertThrows(IllegalStateException.class,
					() -> manager.acceptRequest("q", "test.thing", "x"));
			assertEquals("The server takes no requests", e.getMessage());
		}
	}

	private ServerManager manager() throws IOException {
		Path services = Files.createDirectories(tempDir.resolve("types/META-INF/services"));
		Files.writeString(services.resolve(ParleyServer.class.getName()), AskingServer.class.getName() + "\n"
				+ AcceptingServer.class.getName() + "\n" + ServerManagerTest.QuietServer.class.getName() + "\n");
		ServerManager manager = new ServerManager(TestFiles.local(tempDir).getChild("record"),
				List.of(new ServerManager.ServerType("AskingServer", "Asking server", "", AskingServer::new),
						new ServerManager.ServerType("AcceptingServer", "Accepting server", "", AcceptingServer::new),
						new ServerManager.ServerType("QuietServer", "Quiet server", "", ServerManagerTest.QuietServer::new)));
		manager.setServerVmClassPath(tempDir.resolve("types") + File.pathSeparator + System.getProperty("java.class.path"));
		return manager;
	}

	private static Map<String, String> settings(ParleyServer server) throws IOException {
		try (ServerSocket s = new ServerSocket(0)) {
			Map<String, String> m = new LinkedHashMap<>();
			m.put(server.propertyName("port"), String.valueOf(s.getLocalPort()));
			m.put(server.propertyName(AbstractNetServer.PROPERTY_DATA_STORE), "quiet");
			return m;
		}
	}
}
