package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.logging.testing.ErrorsExpected;
import us.bringardner.parley.net.server.AbstractNetServer;
import us.bringardner.parley.net.server.BlockingServer;
import us.bringardner.parley.net.server.FileUserRegistry;
import us.bringardner.parley.net.server.PropertiesUserRegistry;

/**
 * A server makes its registry from settings: {@code <prefix>.authenticationProvider}, else
 * {@code parley.iam.registry}; the class is built with its no-argument constructor and initialized
 * with the server's prefix, so it reads its own settings.
 */
public class TestRegistryFromSettings {

	private static final String NAME = "RegFromSettings";
	private static final String PROVIDER = NAME + "." + AbstractNetServer.AUTHENTICATION_PROVIDER_PROPERTY;
	private static final String FILE = NAME + "." + FileUserRegistry.PROPERTY_FILE;

	/** A server that shows what its start would find, without opening a port */
	private static class Probe extends BlockingServer {
		Probe() {
			super(0, NAME);
		}

		@Override
		public void closeOwnUserRegistry() {
			super.closeOwnUserRegistry();
		}

		Throwable prepareToStartForTest() {
			return prepareToStart();
		}
	}

	@TempDir
	Path tempDir;

	@AfterEach
	public void clear() {
		System.clearProperty(PROVIDER);
		System.clearProperty(FILE);
		System.clearProperty(UserRegistry.PROPERTY_REGISTRY);
		System.clearProperty(FileUserRegistry.PROPERTY_REGISTRY_FILE);
		System.clearProperty(NAME + "." + PropertiesUserRegistry.USER_PROPERTY + "0");
	}

	private String users(String line) throws IOException {
		Path f = tempDir.resolve("users.txt");
		Files.write(f, (line + "\n").getBytes(StandardCharsets.UTF_8));
		return f.toString();
	}

	@Test
	public void theServerSpecificSettingNamesTheClassAndItsFile() throws Exception {
		System.setProperty(PROVIDER, FileUserRegistry.class.getName());
		System.setProperty(FILE, users("alice,pw,Echo"));
		Probe svr = new Probe();
		try {
			UserRegistry made = svr.getUserRegistry();
			assertNotNull(made);
			assertNotNull(made.findPrincipal("alice"));
		} finally {
			svr.closeOwnUserRegistry();
		}
	}

	@Test
	public void theSharedSettingsAreUsedWhenTheServerHasNone() throws Exception {
		System.setProperty(UserRegistry.PROPERTY_REGISTRY, FileUserRegistry.class.getName());
		System.setProperty(FileUserRegistry.PROPERTY_REGISTRY_FILE, users("bob,pw,Echo"));
		Probe svr = new Probe();
		try {
			assertNotNull(svr.getUserRegistry().findPrincipal("bob"));
		} finally {
			svr.closeOwnUserRegistry();
		}
	}

	@Test
	public void theServerSettingWinsOverTheSharedOne() throws Exception {
		System.setProperty(UserRegistry.PROPERTY_REGISTRY, String.class.getName());
		System.setProperty(PROVIDER, PropertiesUserRegistry.class.getName());
		System.setProperty(NAME + "." + PropertiesUserRegistry.USER_PROPERTY + "0", "carol,pw,Echo");
		Probe svr = new Probe();
		try {
			assertNotNull(svr.getUserRegistry().findPrincipal("carol"));
		} finally {
			svr.closeOwnUserRegistry();
		}
	}

	@Test
	public void aRegistryTheApplicationSetsWins() throws Exception {
		System.setProperty(PROVIDER, FileUserRegistry.class.getName());
		Probe svr = new Probe();
		try (FileUserRegistry mine = new FileUserRegistry()) {
			svr.setUserRegistry(mine);
			assertSame(mine, svr.getUserRegistry());
			assertNull(svr.prepareToStartForTest());
			assertSame(mine, svr.getUserRegistry());
		} finally {
			svr.closeOwnUserRegistry();
		}
	}

	@Test
	public void noSettingMeansNoRegistryAndTheServerStillStarts() {
		Probe svr = new Probe();
		try {
			assertNull(svr.getUserRegistry());
			assertNull(svr.prepareToStartForTest());
		} finally {
			svr.closeOwnUserRegistry();
		}
	}

	@ErrorsExpected
	@Test
	public void aRegistryThatCantBeInitializedStopsTheServer() {
		System.setProperty(PROVIDER, FileUserRegistry.class.getName());
		// no file named anywhere
		Probe svr = new Probe();
		TestLogging.setLevel(svr, System.Logger.Level.OFF);
		try {
			Throwable error = svr.prepareToStartForTest();
			assertNotNull(error);
			assertTrue(error.getMessage().contains("user file"), error.getMessage());
			assertThrows(IllegalStateException.class, svr::getUserRegistry);
		} finally {
			svr.closeOwnUserRegistry();
		}
	}

	@Test
	public void theFileRegistryNamesTheSettingsItLooksFor() {
		FileUserRegistry registry = new FileUserRegistry();
		IOException e = assertThrows(IOException.class, () -> registry.initialize(NAME));
		assertTrue(e.getMessage().contains(FILE), e.getMessage());
		assertTrue(e.getMessage().contains(FileUserRegistry.PROPERTY_REGISTRY_FILE), e.getMessage());
		assertEquals("parley.iam.registry.file", FileUserRegistry.PROPERTY_REGISTRY_FILE);
	}
}
