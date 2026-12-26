package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.files.FileSource;

/** A data store that is not on the local disk, as one in a database is. The memory file system stands for it: each
 * address opens one of its own, so what is checked is the address a server is given */
class ServerManagerRemoteStoreTest {

	/** what the server was given to run with */
	private static final List<Map<String, String>> GIVEN = new ArrayList<>();

	/** the data store of each server that was started */
	private static final List<FileSource> STORES = new ArrayList<>();

	/** a server that keeps what it is given */
	public static class RecordingServer extends ServerManagerTest.QuietServer {
		@Override
		public void applySettings(Map<String, String> values) {
			GIVEN.add(values);
			super.applySettings(values);
		}

		@Override
		protected Throwable prepareToStart() {
			Throwable ret = super.prepareToStart();
			STORES.add(getDataStore());
			return ret;
		}
	}

	@Test
	void aServerInTheProcessWorksThroughTheOpenDataStore() throws Exception {
		String name = "store-" + UUID.randomUUID();
		String store = "filesource:/" + name + "?sourcetype=memory";
		FileSource root = FileSource.of(store);
		assertTrue(root.mkdirs());
		ServerManager.ServerType type = new ServerManager.ServerType("RecordingServer", "Recording", "does nothing",
				RecordingServer::new);
		ServerManager manager = new ServerManager(root.getChild("manager"), List.of(type));
		try {
			manager.canShare = data -> true; // the memory file system stands for a database
			manager.setDataStore(store);
			Map<String, String> settings = new HashMap<>();
			settings.put(new RecordingServer().propertyName("port"), "0");
			settings.put(new RecordingServer().propertyName(AbstractNetServer.PROPERTY_DATA_STORE), "ftp");
			assertEquals(List.of(), manager.create("one", "RecordingServer", "First", settings));
			STORES.clear();

			manager.start("one");

			assertEquals("RUNNING", manager.setup("one").getState());
			assertSame(root.getFileSourceFactory(), STORES.get(0).getFileSourceFactory(), "not opened again");
			assertEquals(root.getChild("ftp").getAbsolutePath(), STORES.get(0).getAbsolutePath());
			manager.stop("one");
		} finally {
			manager.close();
			deleteAll(root);
		}
	}

	@Test
	void aServerIsGivenItsFolderInTheDataStoreNotAPathOnTheLocalDisk() throws Exception {
		String name = "store-" + UUID.randomUUID();
		String query = "?sourcetype=memory";
		String store = "filesource:/" + name + query;
		FileSource root = FileSource.of(store);
		assertTrue(root.mkdirs());
		ServerManager.ServerType type = new ServerManager.ServerType("RecordingServer", "Recording", "does nothing",
				RecordingServer::new);
		ServerManager manager = new ServerManager(root.getChild("manager"), List.of(type));
		try {
			manager.setDataStore(store);
			String key = new RecordingServer().propertyName(AbstractNetServer.PROPERTY_DATA_STORE);
			Map<String, String> settings = new HashMap<>();
			settings.put(new RecordingServer().propertyName("port"), "0");
			settings.put(key, "ftp");
			assertEquals(List.of(), manager.create("one", "RecordingServer", "First", settings));
			GIVEN.clear();

			manager.start("one");

			assertEquals("RUNNING", manager.setup("one").getState());
			assertEquals("filesource:/" + name + "/ftp" + query, GIVEN.get(GIVEN.size() - 1).get(key));
			assertTrue(root.getChild("ftp").isDirectory(), "and the folder is made there");
			manager.stop("one");
		} finally {
			manager.close();
			deleteAll(root);
		}
	}

	private static void deleteAll(FileSource file) throws Exception {
		if (file.isDirectory()) {
			for (FileSource child : file.listFiles()) {
				deleteAll(child);
			}
		}
		file.delete();
	}
}
