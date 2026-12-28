package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.BaseObject;

/** loadSettings gives these to the server itself, so they don't depend on the shared settings list */
public class DescribedFromFileTest {

	@TempDir
	Path dir;

	@Test
	void theServerKeepsTheTlsNamesAndTheSharedRegistry() throws Exception {
		Path file = Files.writeString(dir.resolve("s.properties"),
				"described.protocol=TLSv1.3\ndescribed.algorithm=PKIX\nparley.iam.registry=example.Registry\n");
		ParleyServer server = new ParleyServer(0, "described");
		server.setPropertyPrefix("described");
		Properties handed = new Properties();
		handed.setProperty("described.configFile", file.toString());
		server.setConfiguration(handed);
		try {
			server.loadSettings();
			BaseObject.clearSettings();
			assertEquals("TLSv1.3", server.getProtocol());
			assertEquals("PKIX", server.getAlgorithm());
			assertEquals("example.Registry", server.getUserRegistryClassName());
		} finally {
			BaseObject.clearSettings();
		}
	}
}
