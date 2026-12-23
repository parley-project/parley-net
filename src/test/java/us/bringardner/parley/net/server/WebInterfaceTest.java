package us.bringardner.parley.net.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import us.bringardner.parley.net.TestFiles;

/** A server's page and its requests, through the manager: in its own Java virtual machine and in a server VM. */
public class WebInterfaceTest {

	/** a server with a page of one file, which answers with what it was asked */
	public static class PageServer extends ServerManagerTest.QuietServer {
		@Override
		public WebInterface getWebInterface() {
			return new WebInterface() {
				@Override
				public byte[] resource(String name) {
					return SCRIPT.equals(name) ? "export function mount() {}".getBytes(UTF_8) : null;
				}

				@Override
				public String call(String method, String path, String body, String user) {
					if (!path.equals("/echo")) {
						throw new IllegalArgumentException("Nothing at " + path);
					}
					return method + " " + body + " " + user;
				}
			};
		}
	}

	@TempDir
	Path tempDir;

	@ParameterizedTest
	@ValueSource(strings = { "", "web" })
	void thePageOfARunningServerIsReachedThroughTheManager(String vm) throws Exception {
		Path services = Files.createDirectories(tempDir.resolve("types/META-INF/services"));
		Files.writeString(services.resolve(ParleyServer.class.getName()), PageServer.class.getName() + "\n");
		try (ServerManager manager = new ServerManager(TestFiles.local(tempDir).getChild("record"),
				List.of(new ServerManager.ServerType("PageServer", "Page server", "", PageServer::new),
						new ServerManager.ServerType("QuietServer", "Quiet server", "", ServerManagerTest.QuietServer::new)))) {
			manager.setServerVmClassPath(tempDir.resolve("types") + File.pathSeparator + System.getProperty("java.class.path"));
			assertEquals(List.of(), manager.create("p", "PageServer", "p", settings(new PageServer())));
			manager.setVmName("p", vm);

			// not running: no page
			assertNull(manager.webResource("p", WebInterface.SCRIPT));
			assertThrows(IllegalStateException.class, () -> manager.webCall("p", "GET", "/echo", null));
			assertThrows(IllegalArgumentException.class, () -> manager.webResource("none", WebInterface.SCRIPT));

			manager.start("p");
			assertArrayEquals("export function mount() {}".getBytes(UTF_8), manager.webResource("p", WebInterface.SCRIPT));
			assertNull(manager.webResource("p", "other.js"));
			assertEquals("POST {} " + manager.signedInAs(), manager.webCall("p", "POST", "/echo", "{}"));
			assertThrows(IllegalArgumentException.class, () -> manager.webCall("p", "GET", "/nothing", null));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "web" })
	void aServerWithNoPageSaysSo(String vm) throws Exception {
		Path services = Files.createDirectories(tempDir.resolve("types/META-INF/services"));
		Files.writeString(services.resolve(ParleyServer.class.getName()), ServerManagerTest.QuietServer.class.getName() + "\n");
		try (ServerManager manager = new ServerManager(TestFiles.local(tempDir).getChild("record"),
				List.of(new ServerManager.ServerType("QuietServer", "Quiet server", "", ServerManagerTest.QuietServer::new)))) {
			manager.setServerVmClassPath(tempDir.resolve("types") + File.pathSeparator + System.getProperty("java.class.path"));
			assertEquals(List.of(), manager.create("q", "QuietServer", "q", settings(new ServerManagerTest.QuietServer())));
			manager.setVmName("q", vm);
			manager.start("q");
			assertNull(manager.webResource("q", WebInterface.SCRIPT));
			IllegalStateException e = assertThrows(IllegalStateException.class, () -> manager.webCall("q", "GET", "/", null));
			assertEquals("The server has no page", e.getMessage());
		}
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
