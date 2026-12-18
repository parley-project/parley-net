package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.net.TestFiles;

/**
 * Decision (Dec 18 2026, T235): a setting says which group of settings it belongs to, so a screen can show them under
 * headings. Nothing here opens a socket, so there is nothing to close.
 */
public class SettingSectionsTest {

	private static Map<String, String> sections(List<ServerManagerMBean.SettingInfo> list) {
		Map<String, String> ret = new TreeMap<>();
		for (ServerManagerMBean.SettingInfo i : list) {
			ret.put(i.getName(), i.getSection());
		}
		return ret;
	}

	@Test
	public void everySettingEveryServerHasIsInAGroupAndTheProcessSaysWhich() throws Exception {
		try (ServerManager manager = new ServerManager(TestFiles.local(java.nio.file.Files.createTempDirectory("sections").toFile().toPath())
				.getChild("record"), List.of())) {
			List<ServerManagerMBean.SettingInfo> common = manager.describeCommon();
			Map<String, String> by = sections(common);
			assertEquals(SettingSections.PORTS, by.get("port"));
			assertEquals(SettingSections.PORTS, by.get("listeners"));
			assertEquals(SettingSections.TLS, by.get("secure"));
			assertEquals(SettingSections.TLS, by.get("requireTls"));
			assertEquals(SettingSections.CONNECTIONS, by.get("allowedClients"));
			assertEquals(SettingSections.LOGINS, by.get("maxLoginAttempts"));
			assertEquals(SettingSections.TIMEOUTS, by.get("maxIdleTime"));
			assertEquals(SettingSections.STORAGE, by.get("dataStore"));
			for (Map.Entry<String, String> e : by.entrySet()) {
				assertFalse(e.getValue().isEmpty(), e.getKey() + " is in no group");
			}
			// the four TLS settings of a server are together
			long tls = common.stream().filter(i -> i.getSection().equals(SettingSections.TLS)).count();
			assertTrue(tls >= 5, "use TLS, require TLS, the key store, its password and its type: " + tls);
			// a field of a record has no group of its own
			for (ServerManagerMBean.SettingInfo i : common) {
				for (ServerManagerMBean.FieldInfo f : i.getFields()) {
					assertEquals("", f.getSection());
				}
			}
		}
	}
}
