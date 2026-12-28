package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The values a server takes from its settings files. No server is started, so nothing is left open. */
public class GatherFileSettingsTest {

	@TempDir
	Path tempDir;

	private ParleyServer server() {
		return new ParleyServer(0, "gfs") {
			@Override
			protected String getSettingsFolder() {
				return tempDir.toString();
			}

			@Override
			protected String getSharedSettingsFileName() {
				return "shared.properties";
			}

			@Override
			protected String getSettingsFileName() {
				return "own.properties";
			}
		};
	}

	private Path file(String name, String... lines) throws IOException {
		return Files.write(tempDir.resolve(name), List.of(lines));
	}

	private static Properties gather(ParleyServer s) {
		List<String> problems = new ArrayList<>();
		Properties ret = s.gatherFileSettings(problems);
		assertEquals(List.of(), problems);
		return ret;
	}

	@Test
	public void theServersOwnFileWinsOverTheSharedOne() throws Exception {
		file("shared.properties", "gfs.a=shared", "gfs.b=shared");
		file("own.properties", "gfs.a=own");
		ParleyServer s = server();
		Properties values = gather(s);
		assertEquals("own", values.getProperty("gfs.a"));
		assertEquals("shared", values.getProperty("gfs.b"));
		assertNull(s.getProperty("gfs.a"), "nothing is added to what objects see");
	}

	@Test
	public void aNamedFileTakesThePlaceOfTheServersOwn() throws Exception {
		file("own.properties", "gfs.a=own");
		Path named = file("named.properties", "gfs.a=named");
		file("shared.properties", "gfs.configFile=" + named.toString().replace("\\", "/"), "gfs.b=shared");
		Properties values = gather(server());
		assertEquals("named", values.getProperty("gfs.a"));
		assertEquals("shared", values.getProperty("gfs.b"));
	}

	@Test
	public void aNamedFileThatIsNotThereIsAProblem() {
		ParleyServer s = server();
		Properties handed = new Properties();
		handed.setProperty("gfs.configFile", tempDir.resolve("no.properties").toString());
		s.setConfiguration(handed);
		List<String> problems = new ArrayList<>();
		s.gatherFileSettings(problems);
		assertEquals(1, problems.size());
		assertTrue(problems.get(0).contains("no.properties"), problems.get(0));
	}

	@Test
	public void aServerThatWasHandedAConfigurationReadsNoDefaultFile() throws Exception {
		file("shared.properties", "gfs.a=shared");
		file("own.properties", "gfs.b=own");
		ParleyServer s = server();
		s.setConfiguration(new Properties());
		assertTrue(gather(s).isEmpty());
	}
}
