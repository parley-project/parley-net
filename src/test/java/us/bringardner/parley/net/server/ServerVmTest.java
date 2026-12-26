package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.net.TestFiles;
import us.bringardner.parley.net.server.ServerManagerMBean.ProblemInfo;
import us.bringardner.parley.net.server.ServerManagerMBean.SetupInfo;
import us.bringardner.parley.net.server.ServerManagerMBean.VmInfo;

/** Set-ups that run in server VMs: these tests start real child Java processes. */
public class ServerVmTest {

	@TempDir
	Path tempDir;

	private FileSource folder;
	private ServerManager manager;
	private Set<Long> childrenBefore;

	@BeforeEach
	void setUp() throws Exception {
		childrenBefore = children();
		folder = TestFiles.local(tempDir).getChild("store").getChild("record");
		manager = open();
	}

	@AfterEach
	void tearDown() throws Exception {
		manager.close();
		// no server VM is left running
		long end = System.currentTimeMillis() + 10000;
		while (!newChildren().isEmpty() && System.currentTimeMillis() < end) {
			Thread.sleep(50);
		}
		assertEquals(Set.of(), newChildren(), "child processes left behind");
	}

	private static Set<Long> children() {
		return ProcessHandle.current().children().filter(ProcessHandle::isAlive).map(ProcessHandle::pid).collect(Collectors.toSet());
	}

	private Set<Long> newChildren() {
		Set<Long> ret = new HashSet<>(children());
		ret.removeAll(childrenBefore);
		return ret;
	}

	private ServerManager open() throws IOException {
		ServerManager m = new ServerManager(folder, List.of(new ServerManager.ServerType("QuietServer", "Quiet server", "does nothing",
				ServerManagerTest.QuietServer::new)));
		// the server VM finds the test's server type the way it finds any: a service file on its class path
		Path services = Files.createDirectories(tempDir.resolve("types/META-INF/services"));
		Files.writeString(services.resolve(ParleyServer.class.getName()), ServerManagerTest.QuietServer.class.getName() + "\n");
		m.setServerVmClassPath(tempDir.resolve("types") + File.pathSeparator + System.getProperty("java.class.path"));
		return m;
	}

	private static Map<String, String> settings(int port) {
		Map<String, String> m = new LinkedHashMap<>();
		m.put(new ServerManagerTest.QuietServer().propertyName("port"), String.valueOf(port));
		m.put(new ServerManagerTest.QuietServer().propertyName(AbstractNetServer.PROPERTY_DATA_STORE), "quiet");
		return m;
	}

	private static int freePort() throws IOException {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	private int install(String id, String vm) throws IOException {
		int port = freePort();
		assertEquals(List.of(), manager.create(id, "QuietServer", id, settings(port)));
		manager.setVmName(id, vm);
		return port;
	}

	private static void connects(int port) throws IOException {
		new Socket("127.0.0.1", port).close();
	}

	@Test
	void setUpsWithOneNameShareAServerVmWhichEndsAfterTheLast() throws Exception {
		int a = install("a", "mail");
		int b = install("b", "mail");
		int c = install("c", "other");
		int d = install("d", "");
		assertEquals(4, manager.startAll());
		assertEquals(2, newChildren().size(), "one for mail, one for other, none for the blank name");
		for (int port : new int[] { a, b, c, d }) {
			connects(port);
		}
		SetupInfo info = manager.setup("a");
		assertEquals("RUNNING", info.getState());
		assertEquals("mail", info.getVmName());
		assertEquals(a, info.getListeners().get(0).getPort());
		assertThrows(IllegalStateException.class, () -> manager.delete("a"));

		manager.stop("a");
		assertEquals(2, newChildren().size(), "b still uses mail");
		assertEquals("RUNNING", manager.setup("b").getState());
		assertThrows(IOException.class, () -> connects(a));
		manager.stop("b");
		assertEquals(1, newChildren().size(), "the last set-up of mail ended its server VM");
		manager.restart("c");
		connects(c);
		assertEquals(1, newChildren().size());
	}

	@Test
	void aServerVmThatDiesFailsItsSetUpsAndNoOthers() throws Exception {
		int a = install("a", "mail");
		int c = install("c", "other");
		manager.start("a");
		long mail = newChildren().iterator().next();
		manager.start("c");
		ProcessHandle vm = ProcessHandle.of(mail).get();
		vm.destroyForcibly();
		vm.onExit().get();
		long end = System.currentTimeMillis() + 5000;
		while (manager.setup("a").getState().equals("RUNNING") && System.currentTimeMillis() < end) {
			Thread.sleep(20);
		}
		assertEquals("FAILED", manager.setup("a").getState());
		assertTrue(manager.setup("a").getError().contains("server VM mail stopped"), manager.setup("a").getError());
		assertEquals("RUNNING", manager.setup("c").getState());
		connects(c);
		manager.start("a");
		connects(a);
		assertEquals("RUNNING", manager.setup("a").getState());
	}

	@Test
	void aServerThatCannotStartSaysWhyAndLeavesNoServerVm() throws Exception {
		try (ServerSocket taken = new ServerSocket(0)) {
			assertEquals(List.of(), manager.create("a", "QuietServer", "a", settings(taken.getLocalPort())));
			manager.setVmName("a", "mail");
			IllegalStateException e = assertThrows(IllegalStateException.class, () -> manager.start("a"));
			assertTrue(e.getMessage().startsWith("a can't start: "), e.getMessage());
			assertEquals("FAILED", manager.setup("a").getState());
		}
	}

	@Test
	void theVmNameIsKeptAndMovingARunningSetUpNeedsARestart() throws Exception {
		int a = install("a", "mail");
		assertThrows(IllegalArgumentException.class, () -> manager.setVmName("a", "two words"));
		manager.close();
		manager = open();
		assertEquals("mail", manager.setup("a").getVmName());
		manager.start("a");
		manager.setVmName("a", "");
		assertTrue(manager.setup("a").isRestartNeeded());
		manager.restart("a");
		assertFalse(manager.setup("a").isRestartNeeded());
		assertEquals(Set.of(), newChildren());
		connects(a);
	}

	@Test
	void sharedOptionsComeFirstAndAServerVmGetsThem() throws Exception {
		install("a", "mail");
		assertEquals(List.of(), manager.setJavaSettings("", "", "-Xmx200m -Dquiet.shared=yes"));
		assertEquals(List.of(), manager.setJavaSettings("mail", "", "-Xmx100m"));
		VmInfo vm = manager.javaSettings().getVms().get(0);
		assertEquals("mail", vm.getName());
		assertFalse(vm.isRunning());
		List<String> command = vm.getCommand();
		assertTrue(command.indexOf("-Xmx200m") < command.indexOf("-Xmx100m"), command.toString());
		manager.start("a");
		assertTrue(manager.javaSettings().getVms().get(0).isRunning());
		String line = ProcessHandle.of(newChildren().iterator().next()).get().info().commandLine().orElse("-Xmx100m");
		assertTrue(line.contains("-Xmx100m"), line);
		// taken away
		assertEquals(List.of(), manager.setJavaSettings("mail", "", ""));
		assertFalse(manager.javaSettings().getVms().get(0).getCommand().contains("-Xmx100m"));
	}

	@Test
	void anOptionThatCanRunCodeIsRefusedUnlessTheSettingsFileGivesIt() throws Exception {
		install("a", "mail");
		for (String option : new String[] { "-XX:OnError=touch x", "\"-XX:OnOutOfMemoryError=touch x\"", "-javaagent:x.jar", "-agentlib:jdwp",
				"-agentpath:/x", "-Xrunx", "-cp", "-classpath", "--module-path=x", "--patch-module=x", "-Xbootclasspath/a:x", "-jar", "-m",
				"@args", "-XX:VMOptionsFile=x", "-XX:Flags=x", "Main", "-Dcom.sun.management.jmxremote.port=1" }) {
			List<ProblemInfo> problems = manager.setJavaSettings("", "", option);
			assertFalse(problems.isEmpty(), option);
			assertEquals("options", problems.get(0).getKey(), option);
		}
		assertEquals(List.of(), manager.setJavaSettings("", "", "-Xss1m -Dname=\"two words\" --add-opens=java.base/java.lang=ALL-UNNAMED -XX:+UseG1GC"));
		System.setProperty(ServerManagerMain.PROPERTY_JAVA_OPTIONS + ".mail", "-XX:OnOutOfMemoryError=true");
		try {
			assertTrue(manager.javaSettings().getVms().get(0).getCommand().contains("-XX:OnOutOfMemoryError=true"));
		} finally {
			System.clearProperty(ServerManagerMain.PROPERTY_JAVA_OPTIONS + ".mail");
		}
	}

	@Test
	void optionsJavaWouldNotStartWithAreNotSaved() throws Exception {
		install("a", "mail");
		assertEquals(List.of(), manager.setJavaSettings("", "", "-Xmx200m"));
		for (String option : new String[] { "-Xmx512m.", "-Xmx512mb", "-XX:NoSuchOption", "-Xnothing" }) {
			for (String vm : new String[] { "", "mail" }) {
				List<ProblemInfo> problems = manager.setJavaSettings(vm, "", option);
				assertEquals(1, problems.size(), option);
				assertEquals("options", problems.get(0).getKey(), option);
				assertTrue(problems.get(0).getMessage().startsWith("Java would not start with these options: "),
						problems.get(0).getMessage());
			}
		}
		assertEquals("-Xmx200m", manager.javaSettings().getOptions());
		assertEquals("", manager.javaSettings().getVms().get(0).getOptions());
	}

	@Test
	void onlyAJavaInstallationInAnAllowedFolderIsRunOrKept() throws Exception {
		assertTrue(manager.checkJava(JavaLaunch.ownJava()).isOk(), manager.checkJava(JavaLaunch.ownJava()).getMessage());
		assertTrue(manager.checkJava(System.getProperty("java.home")).isOk());

		// a program that only looks like it: it must not be run
		Path home = Files.createDirectories(tempDir.resolve("fake/jdk"));
		Path ran = tempDir.resolve("ran");
		Path program = Files.createDirectories(home.resolve("bin")).resolve("java");
		Files.writeString(program, "#!/bin/sh\ntouch '" + ran + "'\necho 'openjdk version \"99\"'\n");
		program.toFile().setExecutable(true);
		assertTrue(manager.checkJava(program.toString()).getMessage().contains("not a Java installation"));
		Files.writeString(home.resolve("release"), "JAVA_VERSION=\"99\"\n");
		Files.createDirectories(home.resolve("lib"));
		Files.writeString(home.resolve("lib/modules"), "x");
		assertTrue(manager.checkJava(program.toString()).getMessage().contains("not under a folder"));
		assertFalse(Files.exists(ran), "nothing was run");

		System.setProperty(ServerManagerMain.PROPERTY_JAVA_FOLDERS, tempDir.toString());
		try {
			// the same installation inside the data store, where files can be uploaded
			Path uploaded = Files.createDirectories(tempDir.resolve("store/servers/jdk"));
			Files.createDirectories(uploaded.resolve("bin"));
			Files.createDirectories(uploaded.resolve("lib"));
			Path inStore = Files.copy(program, uploaded.resolve("bin/java"), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
			Files.copy(home.resolve("release"), uploaded.resolve("release"));
			Files.copy(home.resolve("lib/modules"), uploaded.resolve("lib/modules"));
			assertTrue(manager.checkJava(inStore.toString()).getMessage().contains("data store"));
			assertFalse(Files.exists(ran), "nothing was run");
			assertEquals("java", manager.setJavaSettings("", inStore.toString(), "").get(0).getKey());
			// outside it and in an allowed folder it is run, and what it says is believed
			assertTrue(manager.checkJava(program.toString()).isOk());
			assertTrue(Files.exists(ran));
		} finally {
			System.clearProperty(ServerManagerMain.PROPERTY_JAVA_FOLDERS);
		}
		assertFalse(manager.checkJava("/bin/sh").isOk());
		assertFalse(manager.checkJava("java").isOk());
	}

	@Test
	void javasAreFoundWithoutRunningThem() throws Exception {
		java.nio.file.Path folder = java.nio.file.Files.createDirectories(tempDir.resolve("jvms"));
		java.nio.file.Path older = fakeJava(folder.resolve("old"), "1.8.0_402");
		java.nio.file.Path mac = fakeJava(folder.resolve("new.jdk").resolve("Contents").resolve("Home"), "99.0.1");
		java.nio.file.Files.createDirectories(folder.resolve("not-java").resolve("bin"));
		java.util.List<ServerManagerMBean.FoundJava> found = JavaLaunch.find(java.util.List.of(folder, folder.resolve("missing")), null);
		assertEquals(2, found.size());
		assertEquals(mac.toRealPath().toString(), found.get(0).getProgram(), "the newest first");
		assertEquals("99.0.1", found.get(0).getVersion());
		assertTrue(found.get(0).isNewEnough());
		assertEquals(older.toRealPath().toString(), found.get(1).getProgram());
		assertFalse(found.get(1).isNewEnough());
		assertTrue(JavaLaunch.find(java.util.List.of(folder), folder).isEmpty(), "none in a folder that may not hold one");
	}

	@Test
	void eachOperatingSystemHasItsPlaces() {
		assertEquals(java.util.List.of(java.nio.file.Path.of("/usr/lib/jvm")), JavaLaunch.standardFolders("Linux", "/home/x", java.util.Map.of()));
		assertEquals(java.nio.file.Path.of("/home/x/Library/Java/JavaVirtualMachines"),
				JavaLaunch.standardFolders("Mac OS X", "/home/x", java.util.Map.of()).get(1));
		assertEquals(4, JavaLaunch.standardFolders("Windows 11", "x", java.util.Map.of()).size());
	}

	private static java.nio.file.Path fakeJava(java.nio.file.Path home, String version) throws java.io.IOException {
		java.nio.file.Files.createDirectories(home.resolve("bin"));
		java.nio.file.Files.createDirectories(home.resolve("lib"));
		java.nio.file.Files.writeString(home.resolve("lib").resolve("modules"), "x");
		java.nio.file.Files.writeString(home.resolve("release"), "JAVA_VERSION=\"" + version + "\"\n");
		String program = java.io.File.separatorChar == '\\' ? "java.exe" : "java";
		return java.nio.file.Files.writeString(home.resolve("bin").resolve(program), "not run");
	}
}
