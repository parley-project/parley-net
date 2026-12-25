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

/** A request carried from its producer to a consumer through the manager: in its own Java virtual machine and in a server VM. */
public class AdminRequestTest {

	/** a server that needs one thing, and only produces */
	public static class ProducingServer extends ServerManagerTest.QuietServer {
		@Override
		public AdminRequestProducer getAdminRequestProducer() {
			return () -> List.of(new AdminRequest("1", "test.thing", "I need a thing", "thing=a\nsize=2"));
		}
	}

	/** a server that consumes it, and also produces what it was given so that the test can see it from another VM */
	public static class ConsumingServer extends ServerManagerTest.QuietServer {
		private volatile String got;

		@Override
		public AdminRequestProducer getAdminRequestProducer() {
			return () -> got == null ? List.of() : List.of(new AdminRequest("got", "test.got", "", got));
		}

		@Override
		public AdminRequestConsumer getAdminRequestConsumer() {
			return new AdminRequestConsumer() {
				@Override
				public Set<String> getConsumedLabels() {
					return Set.of("test.thing");
				}

				@Override
				public void consume(String label, String details, String user) {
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
	void aRequestGoesFromItsProducerToAConsumer(String vm) throws Exception {
		try (ServerManager manager = manager()) {
			assertEquals(List.of(), manager.create("a", "ProducingServer", "a", settings(new ProducingServer())));
			assertEquals(List.of(), manager.create("b", "ConsumingServer", "b", settings(new ConsumingServer())));
			manager.setVmName("b", vm);

			// not running: nothing produced and nothing consumed
			assertEquals(List.of(), manager.producedAdminRequests("a"));
			assertEquals(List.of(), manager.consumedAdminRequestLabels("b"));
			assertThrows(IllegalStateException.class, () -> manager.consumeAdminRequest("b", "test.thing", "x"));
			assertThrows(IllegalArgumentException.class, () -> manager.producedAdminRequests("none"));

			manager.start("a");
			manager.start("b");
			assertEquals(List.of(), manager.consumedAdminRequestLabels("a"));
			assertEquals(List.of("test.thing"), manager.consumedAdminRequestLabels("b"));
			AdminRequest asked = manager.producedAdminRequests("a").get(0);
			assertEquals("1", asked.getId());
			assertEquals("I need a thing", asked.getSummary());

			manager.consumeAdminRequest("b", asked.getLabel(), asked.getDetails());
			assertEquals("test.thing thing=a\nsize=2 " + manager.signedInAs(),
					manager.producedAdminRequests("b").get(0).getDetails());

			assertThrows(IllegalArgumentException.class, () -> manager.consumeAdminRequest("b", "test.other", "x"));
			assertThrows(IllegalArgumentException.class, () -> manager.consumeAdminRequest("b", "test.thing", ""));
			assertThrows(IllegalStateException.class, () -> manager.consumeAdminRequest("a", "test.thing", "x"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "quiet" })
	void aServerThatIsNeitherSaysSo(String vm) throws Exception {
		try (ServerManager manager = manager()) {
			assertEquals(List.of(), manager.create("q", "QuietServer", "q", settings(new ServerManagerTest.QuietServer())));
			manager.setVmName("q", vm);
			manager.start("q");
			assertEquals(List.of(), manager.producedAdminRequests("q"));
			assertEquals(List.of(), manager.consumedAdminRequestLabels("q"));
			IllegalStateException e = assertThrows(IllegalStateException.class,
					() -> manager.consumeAdminRequest("q", "test.thing", "x"));
			assertEquals("The server consumes no requests", e.getMessage());
		}
	}

	private ServerManager manager() throws IOException {
		Path services = Files.createDirectories(tempDir.resolve("types/META-INF/services"));
		Files.writeString(services.resolve(ParleyServer.class.getName()), ProducingServer.class.getName() + "\n"
				+ ConsumingServer.class.getName() + "\n" + ServerManagerTest.QuietServer.class.getName() + "\n");
		ServerManager manager = new ServerManager(TestFiles.local(tempDir).getChild("record"),
				List.of(new ServerManager.ServerType("ProducingServer", "Producing server", "", ProducingServer::new),
						new ServerManager.ServerType("ConsumingServer", "Consuming server", "", ConsumingServer::new),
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
