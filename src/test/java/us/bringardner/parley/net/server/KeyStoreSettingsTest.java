package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.net.ssl.KeyManager;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.net.ServerTestSupport;
import us.bringardner.parley.net.nio.NioServer;

/**
 * Decision (Dec 17 2026): every server describes the settings of its key store (file, password, type), once, so a tool that edits
 * settings can give a server's TLS ports what they need. Nothing here opens a socket, so there is nothing to close.
 */
public class KeyStoreSettingsTest {

	private static final String PREFIX = "parley.test";

	@TempDir
	File temp;

	private static Optional<SettingDescriptor> find(AbstractNetServer server, String key) {
		return server.getSettingDescriptors().stream().filter(d -> d.getKey().equals(key)).findFirst();
	}

	private static String name(AbstractNetServer server, String key) {
		return server.propertyName(key);
	}

	@Test
	public void everyKindOfServerDescribesTheKeyStoreOnce() {
		BlockingServer blocking = new BlockingServer(0);
		NioServer nio = new NioServer(0);
		ParleyServer hub = new ParleyServer(0);
		for (AbstractNetServer s : List.of(blocking, nio, hub)) {
			for (String key : List.of("secure", "keyStoreName", "keyStorePassword", "keyStoreType")) {
				long count = s.getSettingDescriptors().stream().filter(d -> d.getKey().equals(key)).count();
				assertEquals(1, count, s.getClass().getSimpleName() + " describes " + key + " once");
			}
			assertEquals(SettingType.SECRET, find(s, "keyStorePassword").get().getType(), "the password is a secret");
			assertTrue(find(s, "keyStoreType").get().isAdvanced(), "the type is an advanced setting");
			assertEquals(SettingType.TRUE_FALSE, find(s, "secure").get().getType());
			assertEquals("false", find(s, "secure").get().getDefaultValue(), "a port is plain unless TLS is asked for");
		}
	}

	@Test
	public void theSettingsTurnTlsOnForTheServersOwnPort() {
		for (AbstractNetServer s : List.of(new BlockingServer(0), new NioServer(0), new ParleyServer(0))) {
			s.setPropertyPrefix(PREFIX);
			assertFalse(s.isSecure());
			s.applySettings(Map.of(name(s, "secure"), "true"));
			assertTrue(s.isSecure(), s.getClass().getSimpleName());
			assertEquals("true", find(s, "secure").get().currentValue());
			s.applySettings(Map.of(name(s, "secure"), "false"));
			assertFalse(s.isSecure());
		}
	}

	@Test
	public void theSettingsGiveTheServerItsKeyStore() throws Exception {
		BlockingServer server = new BlockingServer(0);
		server.setPropertyPrefix(PREFIX);
		server.applySettings(Map.of(
				name(server, "keyStoreName"), ServerTestSupport.KEYSTORE,
				name(server, "keyStorePassword"), ServerTestSupport.KEYSTORE_PASSWORD,
				name(server, "keyStoreType"), "PKCS12"));
		assertEquals(ServerTestSupport.KEYSTORE, server.getKeyStoreFileName());
		assertEquals(ServerTestSupport.KEYSTORE_PASSWORD, server.getKeyStorePassword());
		assertEquals("PKCS12", server.getKeyStoreType());
		assertTrue(server.isKeyStoreConfigured());
		KeyManager[] keys = server.getKeyManagers();
		assertNotNull(keys);
		assertTrue(keys.length > 0, "the key store was read with the password the settings gave");
		assertEquals(ServerTestSupport.KEYSTORE, find(server, "keyStoreName").get().currentValue());
	}

	@Test
	public void thePasswordMayBeAReferenceToWhereItIsKept() throws Exception {
		File secret = new File(temp, "keystore.pass");
		Files.write(secret.toPath(), ServerTestSupport.KEYSTORE_PASSWORD.getBytes(StandardCharsets.UTF_8));
		// a file that others can read is refused as the home of a secret
		Assumptions.assumeTrue(secret.setReadable(false, false) && secret.setReadable(true, true) && secret.setWritable(true, true),
				"the file system keeps owner-only permissions");
		String reference = "@file:" + secret.getAbsolutePath();
		BlockingServer server = new BlockingServer(0);
		server.setPropertyPrefix(PREFIX);
		server.applySettings(Map.of(
				name(server, "keyStoreName"), ServerTestSupport.KEYSTORE,
				name(server, "keyStorePassword"), reference));
		assertEquals(ServerTestSupport.KEYSTORE_PASSWORD, server.getKeyStorePassword(), "the secret the reference stands for");
		assertTrue(server.getKeyManagers().length > 0);
		assertEquals(reference, find(server, "keyStorePassword").get().currentValue(), "what was given is shown, not the password");
	}

	@Test
	public void aReferenceThatCantBeReadIsRefusedAndNothingIsHalfApplied() {
		BlockingServer server = new BlockingServer(0);
		server.setPropertyPrefix(PREFIX);
		String missing = "@file:" + new File(temp, "nothing-here").getAbsolutePath();
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> server.applySettings(Map.of(name(server, "keyStorePassword"), missing)));
		assertTrue(e.getMessage().contains("keyStorePassword"), e.getMessage());
		assertNotEquals(missing, find(server, "keyStorePassword").get().currentValue());
	}

	@Test
	public void aServerWithNoKeyStoreSettingsHasNone() {
		BlockingServer server = new BlockingServer(0);
		server.setPropertyPrefix(PREFIX);
		assertEquals("", find(server, "keyStoreName").get().currentValue());
		assertEquals("", find(server, "keyStorePassword").get().currentValue());
	}
}
