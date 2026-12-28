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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The values a server takes from its settings files. No server is started, so nothing is left open. */
public class GatherFileSettingsTest {

	@TempDir
	Path tempDir;

	@AfterEach
	public void clear() {
		us.bringardner.parley.core.BaseObject.clearSettings();
	}

	/** a server that has default files, which gathering must not read */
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

	private static ParleyServer given(ParleyServer s, Path file) {
		Properties handed = new Properties();
		handed.setProperty("gfs.configFile", file.toString());
		s.setConfiguration(handed);
		return s;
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
	public void aServerThatIsGivenNoFileReadsNone() throws Exception {
		file("shared.properties", "gfs.a=shared");
		file("own.properties", "gfs.b=own");
		assertTrue(gather(server()).isEmpty());
	}

	@Test
	public void theNamedFileIsRead() throws Exception {
		file("own.properties", "gfs.b=own");
		Path named = file("named.properties", "gfs.a=named");
		ParleyServer s = given(server(), named);
		Properties values = gather(s);
		assertEquals("named", values.getProperty("gfs.a"));
		assertNull(values.getProperty("gfs.b"), "from the default file");
		assertEquals("named", s.getProperty("gfs.a"), "objects that don't ask the server still see it");
	}

	@Test
	public void sharedSettingsAreIncludedByTheNamedFile() throws Exception {
		file("shared.properties", "gfs.a=shared", "gfs.b=shared");
		Path named = file("named.properties", "parley.include=shared.properties", "gfs.a=named");
		Properties values = gather(given(server(), named));
		assertEquals("named", values.getProperty("gfs.a"));
		assertEquals("shared", values.getProperty("gfs.b"));
	}

	@Test
	public void aNamedFileThatIsNotThereIsAProblem() {
		ParleyServer s = given(server(), tempDir.resolve("no.properties"));
		List<String> problems = new ArrayList<>();
		s.gatherFileSettings(problems);
		assertEquals(1, problems.size());
		assertTrue(problems.get(0).contains("no.properties"), problems.get(0));
	}
}
