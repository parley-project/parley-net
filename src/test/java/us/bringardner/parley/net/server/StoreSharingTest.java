package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.net.lock.Sharing;

/**
 * How a server is told its store is shared: by the application in code, or by the sharedStore and serverId
 * settings. The default is off, and a server can make being told a condition of starting.
 */
public class StoreSharingTest {

	private static final String SHARED = "shx.sharedStore";
	private static final String ID = "shx.serverId";

	@AfterEach
	public void clearProperties() {
		System.clearProperty(SHARED);
		System.clearProperty(ID);
	}

	private static class TestServer extends BlockingServer {
		private final boolean required;
		private final Sharing dflt;

		TestServer(boolean required, Sharing dflt) {
			super(0, "shx");
			this.required = required;
			this.dflt = dflt;
		}

		@Override
		protected boolean isStoreSharingRequired() {
			return required;
		}

		@Override
		protected Sharing getDefaultStoreSharing() {
			return dflt == null ? super.getDefaultStoreSharing() : dflt;
		}

		Throwable prepare() {
			return prepareToStart();
		}

		List<SettingDescriptor> descriptors() {
			return storeSharingDescriptors();
		}
	}

	@Test
	public void testOffUnlessTold() {
		TestServer s = new TestServer(false, null);
		assertEquals(Sharing.OFF, s.getStoreSharing());
		assertFalse(s.isStoreSharingTold());
		assertNull(s.prepare(), "most servers start without being told");
	}

	@Test
	public void testAProtocolMayHaveItsOwnDefault() {
		TestServer s = new TestServer(false, Sharing.HOST);
		assertEquals(Sharing.HOST, s.getStoreSharing());
		assertFalse(s.isStoreSharingTold(), "a default isn't being told");
	}

	@Test
	public void testToldInCode() {
		TestServer s = new TestServer(false, Sharing.HOST);
		s.setStoreSharing(Sharing.CLUSTER);
		assertEquals(Sharing.CLUSTER, s.getStoreSharing());
		assertTrue(s.isStoreSharingTold());
		s.setStoreSharing(null);
		assertEquals(Sharing.HOST, s.getStoreSharing());
	}

	@Test
	public void testToldBySetting() {
		System.setProperty(SHARED, "Cluster");
		TestServer s = new TestServer(false, null);
		assertEquals(Sharing.CLUSTER, s.getStoreSharing());
		assertTrue(s.isStoreSharingTold());
	}

	@Test
	public void testCodeWinsOverSetting() {
		System.setProperty(SHARED, "cluster");
		TestServer s = new TestServer(false, null);
		s.setStoreSharing(Sharing.HOST);
		assertEquals(Sharing.HOST, s.getStoreSharing());
	}

	@Test
	public void testBadSettingIsAnError() {
		System.setProperty(SHARED, "everywhere");
		assertThrows(IllegalArgumentException.class, () -> new TestServer(false, null).getStoreSharing());
	}

	@Test
	public void testARequiringServerDoesNotStartUntilTold() {
		TestServer s = new TestServer(true, Sharing.HOST);
		Throwable problem = s.prepare();
		assertNotNull(problem);
		assertTrue(problem.getMessage().contains(SHARED), problem.getMessage());
		s.setStoreSharing(Sharing.HOST);
		assertNull(s.prepare());
	}

	@Test
	public void testARequiringServerStartsWhenTheSettingTellsIt() {
		System.setProperty(SHARED, "off");
		assertNull(new TestServer(true, null).prepare());
	}

	@Test
	public void testServerIdIsGivenOrSetOrMade() {
		TestServer s = new TestServer(false, null);
		String made = s.getServerId();
		assertTrue(made.contains("shx"), made);
		System.setProperty(ID, "from-setting");
		assertEquals("from-setting", s.getServerId());
		s.setServerId("from-code");
		assertEquals("from-code", s.getServerId());
		s.setServerId(null);
		assertEquals("from-setting", s.getServerId());
	}

	@Test
	public void testDescriptorsRoundTrip() {
		TestServer s = new TestServer(false, null);
		List<SettingDescriptor> list = s.descriptors();
		assertEquals(2, list.size());
		SettingDescriptor sharing = list.get(0);
		assertEquals("sharedStore", sharing.getKey());
		assertEquals("off", sharing.getDefaultValue());
		sharing.apply("host");
		assertEquals(Sharing.HOST, s.getStoreSharing());
		assertEquals("host", sharing.currentValue());
		SettingDescriptor id = list.get(1);
		assertEquals("serverId", id.getKey());
		id.apply("node-1");
		assertEquals("node-1", s.getServerId());
		assertEquals("node-1", id.currentValue());
	}
}
