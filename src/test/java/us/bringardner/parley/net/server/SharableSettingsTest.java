package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.net.nio.NioServer;

/**
 * Decision (Dec 18 2026, T221 to T224): a server says which of its settings hold one value for each server, so a group of
 * servers can't share them. Nothing here opens a socket, so there is nothing to close.
 */
public class SharableSettingsTest {

	private static TreeSet<String> notSharable(AbstractNetServer server) {
		TreeSet<String> ret = new TreeSet<>();
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			if (!d.isSharable()) {
				ret.add(d.getKey());
			}
		}
		return ret;
	}

	@Test
	public void everyKindOfServerHasOneValueForEachServerOnlyForItsPorts() {
		assertEquals(new TreeSet<>(List.of("port")), notSharable(new BlockingServer(0)));
		assertEquals(new TreeSet<>(List.of("port", "listeners")), notSharable(new NioServer(0)));
		assertEquals(new TreeSet<>(List.of("port", "listeners")), notSharable(new ParleyServer(0)));
	}

	@Test
	public void theIdAServerGivesItselfAmongTheServersThatShareAStoreIsOneToo() {
		List<SettingDescriptor> list = new ParleyServer(0).storeSharingDescriptors();
		assertEquals(List.of("serverId"), list.stream().filter(d -> !d.isSharable()).map(SettingDescriptor::getKey).collect(java.util.stream.Collectors.toList()));
		assertTrue(list.stream().filter(d -> !d.getKey().equals("serverId")).allMatch(SettingDescriptor::isSharable),
				"whether the store is shared is for every server to say, so it is sharable");
	}

	@Test
	public void theProcessPassesItOnWithTheRestOfTheDescription() throws Exception {
		try (ServerManager manager = new ServerManager(us.bringardner.parley.net.TestFiles.local(java.nio.file.Files.createTempDirectory("sharable").toFile().toPath())
				.getChild("record"), List.of(new ServerManager.ServerType("QuietServer", "Quiet", "does nothing", ServerManagerTest.QuietServer::new)))) {
			TreeSet<String> own = new TreeSet<>();
			for (ServerManagerMBean.SettingInfo i : manager.describe("QuietServer")) {
				assertTrue(i.isSharable() || !i.getName().equals("backlog"), "a setting nobody marked is sharable");
				if (!i.isSharable()) {
					own.add(i.getName());
				}
			}
			assertEquals(new TreeSet<>(List.of("port", "listeners")), own);
		}
	}
}
