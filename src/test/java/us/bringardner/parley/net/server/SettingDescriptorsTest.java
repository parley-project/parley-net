package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.util.AbstractCoreServer;
import us.bringardner.parley.net.nio.NioServer;

/**
 * Each server class lists its own settings in code, on top of its super class's. Nothing here
 * starts a server or opens a socket, so there is nothing to close.
 */
public class SettingDescriptorsTest {

	private static final String PREFIX = "parley.test";

	private static BlockingServer blocking() {
		BlockingServer ret = new BlockingServer(0);
		ret.setPropertyPrefix(PREFIX);
		return ret;
	}

	private static NioServer nio() {
		NioServer ret = new NioServer(0);
		ret.setPropertyPrefix(PREFIX);
		return ret;
	}

	private static Set<String> keys(AbstractCoreServer server) {
		Set<String> ret = new HashSet<>();
		for(SettingDescriptor d : server.getSettingDescriptors()) {
			assertTrue(ret.add(d.getKey()), "listed twice: " + d.getKey());
		}
		return ret;
	}

	@Test
	public void serverListsItsOwnSettingsAndTheBaseClasses() {
		Set<String> keys = keys(blocking());
		assertTrue(keys.contains("port"), "AbstractCoreServer's");
		assertTrue(keys.contains("backlog"), "AbstractCoreServer's");
		assertTrue(keys.contains("tcpNoDelay"), "AbstractCoreServer's");
		assertTrue(keys.contains("virtualThreads"), "Server's");
		assertFalse(keys.contains("reactorCount"), "NioServer's, not Server's");
	}

	@Test
	public void nioServerListsItsOwnSettingsAndTheBaseClasses() {
		Set<String> keys = keys(nio());
		assertTrue(keys.contains("port"), "AbstractCoreServer's");
		assertTrue(keys.contains("reactorCount"), "NioServer's");
		assertTrue(keys.contains("maxIdleTime"), "AbstractNetServer's");
		assertFalse(keys.contains("virtualThreads"), "Server's, not NioServer's");
	}

	@Test
	public void bothServersShareTheSettingsOfTheirBaseClasses() {
		Set<String> blocking = keys(blocking());
		Set<String> nio = keys(nio());
		for(String key : new String[] { "reuseAddress", "tcpNoDelay", "maxIdleTime" }) {
			assertTrue(blocking.contains(key), "Server: " + key);
			assertTrue(nio.contains(key), "NioServer: " + key);
		}
	}

	@Test
	public void blockingServerConfiguresItselfFromValues() {
		BlockingServer s = blocking();
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".port", "2525");
		values.put(PREFIX + ".tcpNoDelay", "false");
		values.put(PREFIX + ".reuseAddress", "false");
		values.put(PREFIX + ".virtualThreads", "off");
		values.put(PREFIX + ".maxIdleTime", "10m");
		s.applySettings(values);
		assertEquals(10L * 60 * 1000, s.getMaxIdleTime());
		assertEquals(2525, s.getPort());
		assertFalse(s.isTcpNoDelay());
		assertFalse(s.isReuseAddress());
		assertEquals(BlockingServer.VirtualThreads.OFF, s.getVirtualThreads());
	}

	@Test
	public void nioServerConfiguresItselfFromValues() {
		NioServer s = nio();
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".maxIdleTime", "30m");
		values.put(PREFIX + ".frameTimeout", "5s");
		values.put(PREFIX + ".reactorCount", "2");
		values.put(PREFIX + ".maxInputBuffer", "65536");
		s.applySettings(values);
		assertEquals(30L * 60 * 1000, s.getMaxIdleTime());
		assertEquals(5000L, s.getFrameTimeout());
		assertEquals(2, s.getReactorCount());
		assertEquals(65536, s.getMaxInputBuffer());
	}

	@Test
	public void validateNamesTheSettingThatCantBeUsed() {
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".virtualThreads", "sometimes");
		values.put(PREFIX + ".port", "70000");
		List<String> keys = new ArrayList<>();
		for(SettingProblem p : blocking().validateSettings(values)) {
			keys.add(p.getKey());
		}
		assertTrue(keys.contains(PREFIX + ".virtualThreads"));
		assertTrue(keys.contains(PREFIX + ".port"));
		assertEquals(2, keys.size());
	}

	@Test
	public void aBadValueChangesNothing() {
		NioServer s = nio();
		int count = s.getReactorCount();
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".reactorCount", "3");
		values.put(PREFIX + ".maxIdleTime", "soon");
		assertThrows(IllegalArgumentException.class, () -> s.applySettings(values));
		assertEquals(count, s.getReactorCount());
	}

	@Test
	public void theDefaultsAreWhatTheServerDoesWithNoValue() {
		for(AbstractCoreServer s : new AbstractCoreServer[] { blocking(), nio() }) {
			for(SettingDescriptor d : s.getSettingDescriptors()) {
				if( d.getDefaultValue() == null || d.currentValue() == null ) {
					continue;
				}
				// The value the server has now, with nothing set, is the described default
				if( d.getType() == us.bringardner.parley.core.setting.SettingType.TIME_SPAN ) {
					assertEquals(us.bringardner.parley.core.util.Durations.parse(d.getDefaultValue()),
							us.bringardner.parley.core.util.Durations.parse(d.currentValue()),
							s.getClass().getSimpleName() + " " + d.getKey());
				} else if( d.getKey().equals("port") ) {
					// 0 for a server made with new Server(0)
					continue;
				} else {
					assertEquals(d.getDefaultValue().toLowerCase(), d.currentValue().toLowerCase(),
							s.getClass().getSimpleName() + " " + d.getKey());
				}
			}
		}
	}

	@Test
	public void everyDescribedSettingIsAlsoInASettingsList() throws IOException {
		KnownSettings known = KnownSettings.load().addPrefix(PREFIX);
		List<String> missing = new ArrayList<>();
		for(AbstractCoreServer s : new AbstractCoreServer[] { blocking(), nio() }) {
			for(SettingDescriptor d : s.getSettingDescriptors()) {
				String full = PREFIX + "." + d.getKey();
				if( !known.isKnown(full) ) {
					missing.add(s.getClass().getSimpleName() + ": " + full);
				}
			}
		}
		assertEquals(new ArrayList<String>(), missing, "described in code but in no settings.list");
	}

	@Test
	public void theDefaultsFileHasTheServersOwnSettings() {
		String text = nio().defaultSettingsText();
		assertNotNull(text);
		assertTrue(text.contains(PREFIX + ".reactorCount="));
		assertTrue(text.contains("# Idle time: "));
		assertTrue(text.contains(PREFIX + ".maxIdleTime=1d"), text);
	}
}
