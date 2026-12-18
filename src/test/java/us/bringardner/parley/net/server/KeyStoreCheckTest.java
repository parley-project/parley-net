package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.TestFiles;

/**
 * Decision (Dec 18 2026, T237, T238): the page can ask the manager whether a key store can be used, with the values on
 * the screen: the file, the password (a reference or the password itself) and the type. Nothing is changed and the
 * password is never given back. Nothing here opens a socket; the key store files are removed at the end.
 */
public class KeyStoreCheckTest {
	private static File dir;
	private static File store;
	private static final String PASSWORD = "check-me-1";

	@BeforeAll
	public static void makeKeyStore() throws Exception {
		dir = Files.createTempDirectory("keystorecheck").toFile();
		store = new File(dir, "one.p12");
		String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
		ProcessBuilder pb = new ProcessBuilder(keytool, "-genkeypair", "-noprompt", "-alias", "server", "-dname", "CN=check.example.com",
				"-keystore", store.getAbsolutePath(), "-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD,
				"-keyalg", "RSA", "-keysize", "2048", "-validity", "30");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		String out = new String(p.getInputStream().readAllBytes());
		assertTrue(p.waitFor(60, TimeUnit.SECONDS), "keytool did not finish");
		assertEquals(0, p.exitValue(), "keytool failed: " + out);
	}

	@AfterAll
	public static void removeFiles() {
		File[] list = dir.listFiles();
		if (list != null) {
			for (File f : list) {
				f.delete();
			}
		}
		dir.delete();
	}

	private ServerManager manager() throws Exception {
		return new ServerManager(TestFiles.local(Files.createTempDirectory("checkmgr").toFile().toPath()).getChild("record"), List.of());
	}

	@Test
	public void aKeyStoreThatOpensGivesItsCertificatesWithTheirLastDay() throws Exception {
		try (ServerManager m = manager()) {
			ServerManagerMBean.KeyStoreCheck r = m.checkKeyStore(store.getAbsolutePath(), PASSWORD, "");
			assertTrue(r.isFound());
			assertTrue(r.isOpened());
			assertEquals("", r.getProblem());
			assertEquals(1, r.getCertificates().size());
			ServerManagerMBean.CertificateInfo c = r.getCertificates().get(0);
			assertEquals("server", c.getAlias());
			assertTrue(c.getSubject().contains("check.example.com"));
			assertTrue(c.isPrivateKey());
			assertTrue(c.getDaysLeft() >= 28 && c.getDaysLeft() <= 30, "days left " + c.getDaysLeft());
			assertFalse(r.toString().contains(PASSWORD));
		}
	}

	@Test
	public void aReferenceToAFileHoldingThePasswordWorksToo() throws Exception {
		File secret = new File(dir, "pw.txt");
		Files.writeString(secret.toPath(), PASSWORD + "\n");
		Files.setPosixFilePermissions(secret.toPath(), PosixFilePermissions.fromString("rw-------"));
		try (ServerManager m = manager()) {
			ServerManagerMBean.KeyStoreCheck r = m.checkKeyStore(store.getAbsolutePath(), "@file:" + secret.getAbsolutePath(), "PKCS12");
			assertTrue(r.isOpened(), r.getProblem());
		}
	}

	@Test
	public void eachWayItCanFailIsSaidInAWordsAndNeverShowsThePassword() throws Exception {
		try (ServerManager m = manager()) {
			ServerManagerMBean.KeyStoreCheck none = m.checkKeyStore("", PASSWORD, "");
			assertFalse(none.isFound());
			assertTrue(none.getProblem().contains("No key store"));

			ServerManagerMBean.KeyStoreCheck missing = m.checkKeyStore(new File(dir, "nothing.p12").getAbsolutePath(), PASSWORD, "");
			assertFalse(missing.isFound());
			assertTrue(missing.getProblem().contains("There is no file"));

			ServerManagerMBean.KeyStoreCheck wrong = m.checkKeyStore(store.getAbsolutePath(), "not-the-password", "");
			assertTrue(wrong.isFound());
			assertFalse(wrong.isOpened());
			assertTrue(wrong.getProblem().contains("password did not open"), wrong.getProblem());
			assertFalse(wrong.getProblem().contains("not-the-password"));

			ServerManagerMBean.KeyStoreCheck blank = m.checkKeyStore(store.getAbsolutePath(), "", "");
			assertFalse(blank.isOpened());
			assertTrue(blank.getProblem().contains("No password"));

			ServerManagerMBean.KeyStoreCheck badRef = m.checkKeyStore(store.getAbsolutePath(), "@file:" + new File(dir, "gone.txt").getAbsolutePath(), "");
			assertFalse(badRef.isOpened());
			assertFalse(badRef.getProblem().isEmpty());
		}
	}

	@Test
	public void aPasswordTypedInThePageIsKeptInAnOwnerOnlyFileAndTheReferenceOpensTheKeyStore() throws Exception {
		File root = Files.createTempDirectory("secretstore").toFile();
		File manager = new File(root, "manager");
		assertTrue(manager.mkdirs());
		try (ServerManager m = new ServerManager(TestFiles.local(manager.toPath()), List.of())) {
			String path = m.storeSecret("setup 1/../x", PASSWORD);
			assertTrue(path.startsWith(ServerManager.TLS_FOLDER + "/"), path);
			assertFalse(path.contains(PASSWORD));
			File servers = new File(root, ServerManager.FILES_FOLDER);
			File kept = new File(servers, path);
			assertTrue(kept.isFile(), "kept under the servers folder of the store");
			assertEquals(new File(servers, "tls").getCanonicalFile(), kept.getParentFile().getCanonicalFile(), "inside the tls folder");
			assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(kept.toPath())));
			assertTrue(m.checkKeyStore(store.getAbsolutePath(), "@file:" + kept.getAbsolutePath(), "").isOpened());
			// kept again under the same name: replaced, not added
			assertEquals(path, m.storeSecret("setup 1/../x", PASSWORD));
			assertEquals(1, new File(servers, "tls").list().length);
			org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> m.storeSecret("a", ""));
			kept.delete();
			new File(servers, "tls").delete();
			servers.delete();
		} finally {
			manager.delete();
			root.delete();
		}
	}

	@Test
	public void aKeyStoreAndItsPasswordInAFileSystemThatIsNotTheLocalDiskAreCheckedAndOpened() throws Exception {
		us.bringardner.parley.files.memory.MemoryFileSourceFactory mem = new us.bringardner.parley.files.memory.MemoryFileSourceFactory();
		us.bringardner.parley.files.FileSource servers = mem.createFileSource("/store/servers");
		assertTrue(servers.mkdirs());
		us.bringardner.parley.files.FileSource keys = servers.getChild("server.p12");
		try (java.io.OutputStream out = keys.getOutputStream()) {
			out.write(Files.readAllBytes(store.toPath()));
		}
		try (ServerManager m = new ServerManager(mem.createFileSource("/store/manager"), List.of())) {
			String path = m.storeSecret("setup 1", PASSWORD);
			assertEquals("tls/setup-1.pw", path);
			us.bringardner.parley.files.FileSource kept = servers.getChild(path);
			assertTrue(kept.isFile(), "written through the file system");

			String keyStoreUrl = keys.toURL().toString();
			String passwordRef = "@file:" + kept.toURL();
			ServerManagerMBean.KeyStoreCheck r = m.checkKeyStore(keyStoreUrl, passwordRef, "");
			assertTrue(r.isFound(), r.getProblem());
			assertTrue(r.isOpened(), r.getProblem());
			assertEquals("", r.getProblem());
			assertEquals("server", r.getCertificates().get(0).getAlias());

			ServerManagerMBean.KeyStoreCheck missing = m.checkKeyStore(servers.getChild("nothing.p12").toURL().toString(), passwordRef, "");
			assertFalse(missing.isFound());
			assertTrue(missing.getProblem().startsWith("There is no file"), missing.getProblem());

			// a server opens the same key store through the same URL
			ParleyServer server = new ParleyServer();
			server.setKeyStoreFileName(keyStoreUrl);
			assertTrue(server.getKeyStore(PASSWORD.toCharArray()).isKeyEntry("server"));
		}
	}
}
