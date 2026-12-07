package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.net.nio.NioServer;
import us.bringardner.parley.net.server.AbstractNetServer;
import us.bringardner.parley.net.server.BlockingServer;

/**
 * What Server and NioServer now share through AbstractNetServer. No socket is opened.
 */
public class TestAbstractNetServer {

	@Test
	public void testBothServersAreAbstractNetServers() {
		assertTrue(AbstractNetServer.class.isAssignableFrom(BlockingServer.class));
		assertTrue(AbstractNetServer.class.isAssignableFrom(NioServer.class));
	}

	@Test
	public void testBusyMessageIsSharedState() {
		for (AbstractNetServer svr : new AbstractNetServer[] { new BlockingServer(0, "tabsBusy1"), new NioServer(0, "tabsBusy2") }) {
			assertNull(svr.getServerBusyMessage());
			svr.setServerBusyMessage("421 busy");
			assertEquals("421 busy", svr.getServerBusyMessage());
		}
	}

	@Test
	public void testNoStartupErrorBeforeStart() {
		assertNull(new BlockingServer(0, "tabsStart1").getStartupError());
		assertNull(new NioServer(0, "tabsStart2").getStartupError());
	}

	@Test
	public void testRegistryGivenWithSetUserRegistryIsLeftAlone() throws IOException {
		for (AbstractNetServer svr : new AbstractNetServer[] { new BlockingServer(0, "tabsReg1"), new NioServer(0, "tabsReg2") }) {
			UserRegistry reg = new us.bringardner.parley.net.server.PropertiesUserRegistry(svr);
			svr.setUserRegistry(reg);
			assertSame(reg, svr.getUserRegistry());
			//  It is the caller's, so the server doesn't close it
			svr.setUserRegistry(null);
			reg.close();
		}
	}

	@Test
	public void testNoRegistryNamedGivesNull() {
		assertNull(new BlockingServer(0, "tabsNoReg").getUserRegistry());
	}

	@Test
	public void testMaxIdleTimeIsOneSettingInBothServers() {
		BlockingServer old = new BlockingServer(0, "tabsIdle1");
		NioServer nio = new NioServer(0, "tabsIdle2");
		assertEquals(AbstractNetServer.DEFAULT_MAX_IDLE_TIME, old.getMaxIdleTime());
		assertEquals(AbstractNetServer.DEFAULT_MAX_IDLE_TIME, nio.getMaxIdleTime());
		assertEquals(old.getMaxIdleTime(), old.getMaxIdleConnection());
		old.setMaxIdleConnection(1234);
		assertEquals(1234, old.getMaxIdleTime());
		nio.setMaxIdleTime(5678);
		assertEquals(5678, nio.getMaxIdleTime());
	}

	@Test
	public void testAProtocolMayHaveItsOwnDefaultIdleTime() {
		BlockingServer svr = new BlockingServer(0, "tabsOwnIdle") {
			@Override
			protected long getDefaultMaxIdleTime() {
				return 10 * 60 * 1000L;
			}
		};
		assertEquals(10 * 60 * 1000L, svr.getMaxIdleTime());
		for(us.bringardner.parley.core.setting.SettingDescriptor d : svr.getSettingDescriptors()) {
			if( d.getKey().equals(AbstractNetServer.PROPERTY_MAX_IDLE_TIME) ) {
				assertEquals("10m", d.getDefaultValue());
			}
		}
	}

	@Test
	public void testServerReadTimeoutIsTheParents() {
		BlockingServer svr = new BlockingServer(0, "tabsTimeout");
		assertEquals(60000, svr.getSocketTimeout());
		svr.setSocketTimeout(1234);
		assertEquals(1234, svr.getSocketTimeout());
	}
}
