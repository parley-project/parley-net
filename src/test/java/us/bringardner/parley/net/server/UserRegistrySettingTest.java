package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.iam.registry.CachingUserRegistry;

/** The user registry class is a setting of the server, kept on the server. No server is started. */
public class UserRegistrySettingTest {

	private static final String NAME = "urs.authenticationProvider";

	@AfterEach
	public void clear() {
		System.clearProperty(NAME);
		BaseObject.clearSettings();
	}

	@Test
	public void loadSettingsGivesTheClassToTheServer() {
		System.setProperty(NAME, PropertiesUserRegistry.class.getName());
		ParleyServer s = new ParleyServer(0, "urs");
		s.loadSettings();
		System.clearProperty(NAME);
		assertEquals(PropertiesUserRegistry.class.getName(), s.getUserRegistryClassName());
		assertInstanceOf(PropertiesUserRegistry.class, s.getUserRegistry());
		s.setUserRegistryClassName(null);
		assertNull(s.getUserRegistry(), "the registry made from the old class is forgotten");
	}

	/** A registry that only notes what it finds for a setting when it starts */
	public static class NotingRegistry extends FileUserRegistry {
		/** the one made last, for the one that is wrapped and so can't be asked for */
		static volatile NotingRegistry last;
		String found;

		public NotingRegistry() {
			last = this;
		}

		@Override
		public void initialize(String propertyPrefix) {
			found = getProperty("urs.noted");
		}

		@Override
		public void initialize() {
			initialize("");
		}
	}

	/** Two servers with different settings files: each one's registry, wrapped or not, has its own server's values */
	@Test
	public void theRegistryGetsItsServersFileSettings(@TempDir Path dir) throws Exception {
		ParleyServer one = server(dir, "one", NAME+"="+NotingRegistry.class.getName());
		ParleyServer two = server(dir, "two", NAME+"="+CachingUserRegistry.class.getName(),
				"urs.cache.delegate="+NotingRegistry.class.getName());
		try {
			assertEquals("one", ((NotingRegistry) one.getUserRegistry()).found);
			assertInstanceOf(CachingUserRegistry.class, two.getUserRegistry());
			assertEquals("two", NotingRegistry.last.found);
		} finally {
			NotingRegistry.last = null;
			one.setUserRegistryClassName(null);
			two.setUserRegistryClassName(null);
		}
	}

	private static ParleyServer server(Path dir, String noted, String... lines) throws Exception {
		List<String> all = new ArrayList<>(List.of(lines));
		all.add("urs.noted="+noted);
		Path file = Files.write(dir.resolve(noted+".properties"), all);
		ParleyServer ret = new ParleyServer(0, "urs");
		Properties handed = new Properties();
		handed.setProperty("urs.configFile", file.toString());
		ret.setConfiguration(handed);
		ret.loadSettings();
		return ret;
	}
}
