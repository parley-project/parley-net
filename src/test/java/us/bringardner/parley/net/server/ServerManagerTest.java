package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.net.TestFiles;
import us.bringardner.parley.net.server.ServerManagerMBean.ProblemInfo;
import us.bringardner.parley.net.server.ServerManagerMBean.SettingInfo;
import us.bringardner.parley.net.server.ServerManagerMBean.SetupInfo;

/** The manager on its own, with no JMX: what it keeps, what it starts and stops, and what it tells. */
public class ServerManagerTest {

	/** a server that accepts connections and does nothing with them */
	public static class QuietServer extends ParleyServer {
		public QuietServer() {
			super(0);
			setProcessorFactory(() -> new AbstractEventProcessor() {
				private static final long serialVersionUID = 1L;
			});
		}
	}

	/** a server that needs a class that isn't there, as one whose optional jar is missing does */
	public static class MissingClassServer extends QuietServer {
		@Override
		public void applySettings(Map<String, String> values) {
			throw new NoClassDefFoundError("some/missing/Thing");
		}
	}

	@TempDir
	Path tempDir;

	private FileSource folder;
	private ServerManager manager;
	private Set<Thread> threadsBefore;

	@BeforeEach
	void setUp() throws Exception {
		threadsBefore = Thread.getAllStackTraces().keySet();
		folder = TestFiles.local(tempDir).getChild("record");
		manager = open();
	}

	@AfterEach
	void tearDown() throws Exception {
		manager.close();
		// no thread of a server or of its hub is left
		long end = System.currentTimeMillis() + 5000;
		String left = "";
		while (System.currentTimeMillis() < end) {
			left = leftThreads();
			if (left.isEmpty()) {
				break;
			}
			Thread.sleep(20);
		}
		assertEquals("", left, "threads left behind");
	}

	private String leftThreads() {
		StringBuilder b = new StringBuilder();
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			String n = t.getName();
			if (!threadsBefore.contains(t) && t.isAlive()
					&& (n.startsWith("pserver-") || n.contains("reactor") || n.contains("Acceptor") || n.contains("hub") || n.contains("listener-retry"))) {
				b.append(n).append(' ');
			}
		}
		return b.toString().trim();
	}

	private ServerManager open() throws IOException {
		return new ServerManager(folder, List.of(new ServerManager.ServerType("QuietServer", "Quiet server", "does nothing", QuietServer::new)));
	}

	private static String port() {
		return new QuietServer().propertyName("port");
	}

	private static Map<String, String> settings(String port) {
		Map<String, String> m = new LinkedHashMap<>();
		m.put(port(), port);
		m.put(new QuietServer().propertyName(AbstractNetServer.PROPERTY_DATA_STORE), "quiet");
		return m;
	}

	private static int freePort() throws IOException {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	@Test
	void theServerTypesAndTheirSettingsAreDescribedAsData() {
		assertEquals(1, manager.serverTypes().size());
		assertEquals("QuietServer", manager.serverTypes().get(0).getId());
		assertEquals("Quiet server", manager.serverTypes().get(0).getLabel());

		SettingInfo ports = null;
		SettingInfo main = null;
		for (SettingInfo s : manager.describe("QuietServer")) {
			if (s.getName().equals("listeners")) {
				ports = s;
			}
			if (s.getKey().equals(port())) {
				main = s;
			}
		}
		assertTrue(main != null, "the server's own port is a setting");
		assertEquals("whole_number", main.getType());
		assertTrue(ports != null, "the ports are a setting");
		assertEquals("records", ports.getType());
		assertEquals(8, ports.getFields().size(), "a record of ports has the eight fields");
		assertEquals("name", ports.getFields().get(0).getKey());
		assertThrows(IllegalArgumentException.class, () -> manager.describe("NoSuchServer"));
	}

	@Test
	void settingsAreCheckedWithoutKeepingAnything() {
		assertEquals(List.of(), manager.check("QuietServer", settings("2121")));
		List<ProblemInfo> problems = manager.check("QuietServer", settings("not a number"));
		assertEquals(1, problems.size());
		assertEquals(port(), problems.get(0).getKey());
		assertEquals(0, manager.setups().size());
		assertThrows(IllegalArgumentException.class, () -> manager.check("NoSuchServer", settings("1")));
	}

	@Test
	void aSetupIsKeptAndComesBackWithANewManager() throws Exception {
		assertEquals(List.of(), manager.create("one", "QuietServer", "First", settings("2121")));
		SetupInfo one = manager.setup("one");
		assertEquals("QuietServer", one.getServerType());
		assertEquals("First", one.getName());
		assertTrue(one.isOn());
		assertEquals("STOPPED", one.getState());
		assertEquals(settings("2121"), manager.settings("one"));

		ServerManager again = open();
		try {
			assertEquals(1, again.setups().size());
			assertEquals("First", again.setup("one").getName());
			assertEquals(settings("2121"), again.settings("one"));
		} finally {
			again.close();
		}
	}

	@Test
	void aSetupWithSettingsThatCanNotBeUsedIsNotKept() throws Exception {
		List<ProblemInfo> problems = manager.create("bad", "QuietServer", "Bad", settings("x"));
		assertEquals(1, problems.size());
		assertEquals(0, manager.setups().size());
		assertFalse(folder.exists() && folder.getChild("bad.setup").exists());

		assertEquals("name", manager.create("noname", "QuietServer", " ", settings("2121")).get(0).getKey());
		assertEquals(0, manager.setups().size());
	}

	@Test
	void anIdIsCheckedBecauseItNamesAFile() throws Exception {
		assertThrows(IllegalArgumentException.class, () -> manager.create("../x", "QuietServer", "X", settings("1")));
		assertThrows(IllegalArgumentException.class, () -> manager.create("", "QuietServer", "X", settings("1")));
		assertThrows(IllegalArgumentException.class, () -> manager.create("a b", "QuietServer", "X", settings("1")));
		assertThrows(IllegalArgumentException.class, () -> manager.create("one", "NoSuchServer", "X", settings("1")));
		manager.create("one", "QuietServer", "One", settings("2121"));
		assertThrows(IllegalArgumentException.class, () -> manager.create("one", "QuietServer", "Again", settings("2122")));
		assertEquals("One", manager.setup("one").getName());
	}

	@Test
	void theManagerSaysWhereItsFolderIsAndWhereASetupsDataCanGo() throws Exception {
		String where = folder.getAbsolutePath();
		assertEquals(where, manager.getFolder());
		assertEquals(folder.getChild("data").getChild("one").getAbsolutePath(), manager.dataFolder("one"));
		assertTrue(manager.dataFolder("one").startsWith(where));
		// saying where makes nothing
		assertFalse(folder.getChild("data").exists());
		assertThrows(IllegalArgumentException.class, () -> manager.dataFolder("../x"));
		assertThrows(IllegalArgumentException.class, () -> manager.dataFolder(null));
	}

	private String dataStoreKey() {
		return new QuietServer().propertyName(AbstractNetServer.PROPERTY_DATA_STORE);
	}

	/** the data store of the administration: the folder that holds the manager's own */
	private FileSource store() throws IOException {
		return folder.getParentFile();
	}

	@Test
	void aDataStoreIsMadeAtTheStoreOfTheAdministrationWhenTheSetupStartsAndStaysAfter() throws Exception {
		manager.create("one", "QuietServer", "First", settings("0"));
		FileSource data = store().getChild("quiet");
		assertFalse(data.exists(), "nothing is made until it starts");
		manager.start("one");
		assertEquals("RUNNING", manager.setup("one").getState());
		assertTrue(data.isDirectory());
		assertEquals("quiet", manager.settings("one").get(dataStoreKey()), "the setting stays as it was written");
		manager.stop("one");
		manager.delete("one");
		assertTrue(data.isDirectory(), "the data is never taken away");
		// a new manager still reads the set-ups and ignores the data folder
		manager.close();
		manager = open();
		assertEquals(List.of(), manager.setups());
	}

	private String startWithDataStore(String value) {
		Map<String, String> m = settings("0");
		m.put(dataStoreKey(), value);
		List<ProblemInfo> problems = manager.create("one", "QuietServer", "First", m);
		if (!problems.isEmpty()) {
			return problems.get(0).getMessage();
		}
		try {
			manager.start("one");
			return null;
		} catch (IllegalStateException e) {
			return e.getMessage();
		}
	}

	@Test
	void theStoreGetsOneLockFolderWhenASetupStartsSoNoServerHasToUseAPrivateOne() throws Exception {
		FileSource locks = store().getChild(".parley-locks");
		manager.create("one", "QuietServer", "First", settings("0"));
		assertFalse(locks.exists(), "nothing is made until a set-up starts");
		manager.start("one");
		assertTrue(locks.isDirectory());
		manager.stop("one");
		manager.start("one");
		assertTrue(locks.isDirectory(), "a start with the folder there leaves it");
		manager.stop("one");
	}

	@Test
	void aNameWithFoldersIsTakenFromTheStoreOfTheAdministration() throws Exception {
		assertEquals(null, startWithDataStore("ftp/pub"));
		assertTrue(store().getChild("ftp").getChild("pub").isDirectory());
		assertEquals("ftp/pub", manager.settings("one").get(dataStoreKey()));
	}

	@Test
	void aLeadingSlashIsNotAnAbsolutePath() throws Exception {
		assertEquals(null, startWithDataStore("/d1/d2"));
		assertTrue(store().getChild("d1").getChild("d2").isDirectory());
		assertFalse(TestFiles.local(tempDir).getChild("d1").exists() && !store().getChild("d1").exists());
	}

	@Test
	void setupsThatNameTheSamePlaceShareIt() throws Exception {
		manager.create("one", "QuietServer", "First", settings("0"));
		manager.create("two", "QuietServer", "Second", settings("0"));
		manager.start("one");
		manager.start("two");
		assertEquals("RUNNING", manager.setup("one").getState());
		assertEquals("RUNNING", manager.setup("two").getState());
		assertEquals(manager.settings("one").get(dataStoreKey()), manager.settings("two").get(dataStoreKey()));
	}

	@Test
	void aDataStoreMustHaveAName() throws Exception {
		Map<String, String> m = settings("0");
		m.remove(dataStoreKey());
		List<ProblemInfo> problems = manager.create("one", "QuietServer", "First", m);
		assertEquals(1, problems.size());
		assertEquals(dataStoreKey(), problems.get(0).getKey());
		assertTrue(problems.get(0).getMessage().contains("needs a name"), problems.get(0).getMessage());
		m.put(dataStoreKey(), "   ");
		assertEquals(1, manager.create("one", "QuietServer", "First", m).size());
		assertEquals(List.of(), manager.setups());
	}

	@Test
	void aDataStoreThatLeavesTheStoreOrIsTheManagersOwnFolderIsRefused() throws Exception {
		for (String bad : new String[] { "..", "../two", "a/../../two", "filesource:sftp://host/x", "C:/x", "/", ".", folder.getName(),
				"/" + folder.getName() + "/x", "x/../" + folder.getName() }) {
			try {
				manager.delete("one");
			} catch (IllegalArgumentException none) {
				// the first time there is none
			}
			String why = startWithDataStore(bad);
			assertTrue(why != null && why.contains("data store"), bad + " -> " + why);
		}
		assertFalse(store().getChild("two").exists());
		assertFalse(folder.getChild("x").exists());
	}

	@Test
	void aSetupStartsWithItsSettingsAndStops() throws Exception {
		manager.create("one", "QuietServer", "First", settings("0"));
		manager.start("one");
		SetupInfo info = manager.setup("one");
		assertEquals("RUNNING", info.getState());
		assertTrue(info.getStarted() > 0);
		assertEquals(1, info.getListeners().size());
		assertEquals("main", info.getListeners().get(0).getName());
		assertTrue(info.getListeners().get(0).isOpen());
		assertFalse(info.isRestartNeeded());

		manager.stop("one");
		info = manager.setup("one");
		assertEquals("STOPPED", info.getState());
		assertEquals(0, info.getStarted());
		assertEquals(List.of(), info.getListeners());
		// stopping what is stopped changes nothing
		manager.stop("one");
	}

	@Test
	void newSettingsOfARunningServerWaitForARestart() throws Exception {
		int a = freePort();
		manager.create("one", "QuietServer", "First", settings(String.valueOf(a)));
		manager.start("one");
		assertEquals(a, manager.setup("one").getListeners().get(0).getPort());

		int b = freePort();
		assertEquals(List.of(), manager.change("one", "Renamed", settings(String.valueOf(b))));
		SetupInfo info = manager.setup("one");
		assertEquals("Renamed", info.getName());
		assertEquals("RUNNING", info.getState());
		assertTrue(info.isRestartNeeded(), "the settings kept are not the ones it started with");
		assertEquals(a, info.getListeners().get(0).getPort(), "it goes on as it started");

		manager.restart("one");
		info = manager.setup("one");
		assertFalse(info.isRestartNeeded());
		assertEquals(b, info.getListeners().get(0).getPort());
		assertEquals(List.of(), manager.change("one", "Renamed", settings(String.valueOf(b))));
		assertEquals(1, manager.change("one", "Renamed", settings("x")).size(), "settings that can't be used change nothing");
		assertEquals(settings(String.valueOf(b)), manager.settings("one"));
	}

	@Test
	void aSetupThatIsOffIsNotStartedByStartAllOrByStart() throws Exception {
		manager.create("on", "QuietServer", "On", settings("0"));
		manager.create("off", "QuietServer", "Off", settings("0"));
		manager.turnOff("off");
		assertEquals("OFF", manager.setup("off").getState());
		assertFalse(manager.setup("off").isOn());

		assertEquals(1, manager.startAll());
		assertEquals("RUNNING", manager.setup("on").getState());
		assertEquals("OFF", manager.setup("off").getState());
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> manager.start("off"));
		assertTrue(e.getMessage().contains("turned off"), e.getMessage());

		// off is kept, and so is on
		ServerManager again = open();
		try {
			assertFalse(again.setup("off").isOn());
			assertTrue(again.setup("on").isOn());
		} finally {
			again.close();
		}
		manager.turnOn("off");
		manager.start("off");
		assertEquals("RUNNING", manager.setup("off").getState());
	}

	@Test
	void aServerThatCanNotStartIsFailedAndTheOthersRun() throws Exception {
		try (ServerSocket taken = new ServerSocket(0)) {
			manager.create("bad", "QuietServer", "Bad", settings(String.valueOf(taken.getLocalPort())));
			manager.create("good", "QuietServer", "Good", settings("0"));
			assertEquals(1, manager.startAll());
			SetupInfo bad = manager.setup("bad");
			assertEquals("FAILED", bad.getState());
			assertFalse(bad.getError().isEmpty());
			assertEquals("RUNNING", manager.setup("good").getState());
			assertThrows(IllegalStateException.class, () -> manager.start("bad"));
		}
		// the port is free now: starting it again works, and clears the error
		manager.start("bad");
		assertEquals("RUNNING", manager.setup("bad").getState());
		assertEquals("", manager.setup("bad").getError());
	}

	@Test
	void aSetupIsDeletedOnlyWhenItsServerIsNotRunning() throws Exception {
		manager.create("one", "QuietServer", "First", settings("0"));
		manager.start("one");
		assertThrows(IllegalStateException.class, () -> manager.delete("one"));
		assertEquals(1, manager.setups().size());

		manager.stop("one");
		manager.delete("one");
		assertEquals(0, manager.setups().size());
		assertFalse(folder.getChild("one.setup").exists());
		assertThrows(IllegalArgumentException.class, () -> manager.setup("one"));
		assertThrows(IllegalArgumentException.class, () -> manager.delete("one"));
		ServerManager again = open();
		try {
			assertEquals(0, again.setups().size());
		} finally {
			again.close();
		}
	}

	@Test
	void aSetupOfATypeThisProcessDoesNotHaveIsKeptAndCanNotStart() throws Exception {
		manager.create("one", "QuietServer", "First", settings("0"));
		ServerManager other = new ServerManager(folder, List.of());
		try {
			assertEquals(1, other.setups().size());
			IllegalStateException e = assertThrows(IllegalStateException.class, () -> other.start("one"));
			assertTrue(e.getMessage().contains("QuietServer"), e.getMessage());
			assertEquals("FAILED", other.setup("one").getState());
		} finally {
			other.close();
		}
	}

	@Test
	void aServerMissingAClassFailsAloneAndTheOthersStart() throws Exception {
		manager.close();
		manager = new ServerManager(folder, List.of(
				new ServerManager.ServerType("QuietServer", "Quiet server", "does nothing", QuietServer::new),
				new ServerManager.ServerType("MissingClassServer", "Broken", "lacks a jar", MissingClassServer::new)));
		// "a" is started first
		MissingClassServer named = new MissingClassServer();
		assertEquals(List.of(), manager.create("a", "MissingClassServer", "Broken", Map.of(
				named.propertyName("port"), String.valueOf(freePort()),
				named.propertyName(AbstractNetServer.PROPERTY_DATA_STORE), "quiet")));
		assertEquals(List.of(), manager.create("b", "QuietServer", "Fine", settings(String.valueOf(freePort()))));

		assertEquals(1, manager.startAll());

		SetupInfo broken = manager.setups().stream().filter(x -> x.getId().equals("a")).findFirst().get();
		assertEquals("FAILED", broken.getState());
		assertTrue(broken.getError().contains("some/missing/Thing"), broken.getError());
		assertThrows(IllegalStateException.class, () -> manager.start("a"));
	}
}
