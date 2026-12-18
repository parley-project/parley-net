package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.setting.SettingDescriptor;

import us.bringardner.parley.net.TestFiles;
import us.bringardner.parley.net.server.ServerManagerMBean.SettingInfo;



/**
 * Every server has a short name, and its data store setting starts with it
 *
 * @author Tony Bringardner
 */
class DataStoreNameTest {

	/** a server that says its own short name */
	static class FtpLike extends ServerManagerTest.QuietServer {
		@Override
		public String getShortName() {
			return "ftp";
		}
	}

	/** what the manager shows a person for the data store of a server type */
	private static SettingInfo described(ServerManager m, String type) {
		for (SettingInfo i : m.describe(type)) {
			if (i.getName().equals(AbstractNetServer.PROPERTY_DATA_STORE)) {
				return i;
			}
		}
		throw new AssertionError("no data store setting");
	}

	@Test
	void aServerThatDoesNotSayHasItsClassNameInLowerCase() {
		assertEquals("quietserver", new ServerManagerTest.QuietServer().getShortName());
	}

	@Test
	void theManagerShowsADataStoreThatIsRequiredAndStartsWithTheShortName(@TempDir Path temp) throws Exception {
		ServerManager m = new ServerManager(TestFiles.local(temp).getChild("store").getChild("manager"),
				List.of(new ServerManager.ServerType("FtpLike", "FtpLike", "", FtpLike::new)));
		try {
			SettingInfo i = described(m, "FtpLike");
			assertEquals("ftp", i.getDefaultValue());
			assertTrue(i.isRequired());
		} finally {
			m.close();
		}
	}

	@Test
	void theServersOwnDescriptionStaysAsTheServerDoesWithNoValue() {
		for (SettingDescriptor d : new FtpLike().getSettingDescriptors()) {
			if (d.getKey().equals(AbstractNetServer.PROPERTY_DATA_STORE)) {
				assertEquals("", d.getDefaultValue());
			}
		}
	}
}
