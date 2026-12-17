package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.files.FileSource;

/**
 * The DataStore of AbstractNetServer: given by code, named by text, or read from the dataStore setting
 * when the server prepares to start. No socket is opened and every directory is a TempDir.
 */
public class DataStoreTest {

	private static final String KEY = "dsx.dataStore";

	@TempDir
	Path tempDir;

	@AfterEach
	public void clearProperty() {
		System.clearProperty(KEY);
	}

	/** Exposes prepareToStart and the descriptor helper */
	private static class TestServer extends BlockingServer {
		TestServer() {
			super(0, "dsx");
		}

		Throwable prepare() {
			return prepareToStart();
		}

		SettingDescriptor descriptor() {
			return dataStoreDescriptor();
		}
	}

	/** Decision (Dec 16 2026): the data store is described for every server, once, like any other setting */
	@Test
	public void testEveryServerDescribesTheDataStoreOnce() {
		TestServer s = new TestServer();
		long count = s.getSettingDescriptors().stream().filter(d -> d.getKey().equals(AbstractNetServer.PROPERTY_DATA_STORE)).count();
		assertEquals(1, count);
		assertEquals("", s.getSettingDescriptors().stream().filter(d -> d.getKey().equals(AbstractNetServer.PROPERTY_DATA_STORE))
				.findFirst().get().currentValue(), "none until one is given");
	}

	@Test
	public void testNoDataStoreByDefault() {
		TestServer s = new TestServer();
		assertNull(s.getDataStore());
		assertNull(s.getDataStoreLocation());
		assertNull(s.getDataStoreError());
		assertNull(s.prepare());
		assertNull(s.getDataStore());
		assertNull(s.getDataStoreError());
	}

	@Test
	public void testGivenFileSourceSurvivesPrepareToStart() throws IOException {
		TestServer s = new TestServer();
		FileSource dir = FileSource.of(tempDir.toString());
		s.setDataStore(dir);
		System.setProperty(KEY, tempDir.resolve("other").toString());
		assertNull(s.prepare());
		assertSame(dir, s.getDataStore());
	}

	@Test
	public void testTextIsConvertedWhenPreparingToStart() throws IOException {
		TestServer s = new TestServer();
		s.setDataStoreLocation(tempDir.toString());
		assertNull(s.getDataStore());
		assertNull(s.prepare());
		assertNotNull(s.getDataStore());
		assertEquals(tempDir.toString(), s.getDataStore().getAbsolutePath());
		assertEquals(tempDir.toString(), s.getDataStoreLocation());
	}

	@Test
	public void testReadFromTheProperty() throws IOException {
		Files.createDirectory(tempDir.resolve("data"));
		System.setProperty(KEY, tempDir.resolve("data").toString());
		TestServer s = new TestServer();
		assertNull(s.getDataStore());
		assertNull(s.prepare());
		assertNotNull(s.getDataStore());
		assertEquals(tempDir.resolve("data").toString(), s.getDataStore().getAbsolutePath());
	}

	@Test
	public void testSameTextKeepsTheSameObject() {
		TestServer s = new TestServer();
		s.setDataStoreLocation(tempDir.toString());
		s.prepare();
		FileSource first = s.getDataStore();
		s.setDataStoreLocation(tempDir.toString());
		s.prepare();
		assertSame(first, s.getDataStore());
	}

	@Test
	public void testNewTextMakesANewOne() {
		TestServer s = new TestServer();
		s.setDataStoreLocation(tempDir.toString());
		s.prepare();
		FileSource first = s.getDataStore();
		s.setDataStoreLocation(tempDir.resolve("two").toString());
		s.prepare();
		assertFalse(first == s.getDataStore());
		assertEquals(tempDir.resolve("two").toString(), s.getDataStore().getAbsolutePath());
	}

	@Test
	public void testGivenWinsOverTextAndClearingGoesBackToTheSetting() throws IOException {
		TestServer s = new TestServer();
		FileSource given = FileSource.of(tempDir.toString());
		s.setDataStoreLocation(tempDir.resolve("text").toString());
		s.setDataStore(given);
		s.prepare();
		assertSame(given, s.getDataStore());
		s.setDataStore(null);
		s.prepare();
		assertEquals(tempDir.resolve("text").toString(), s.getDataStore().getAbsolutePath());
	}

	@Test
	public void testBadLocationLeavesNoDataStoreAndAnErrorWithoutTheQuery() {
		TestServer s = new TestServer();
		s.setDataStoreLocation("filesource:/x?sourcetype=nosuchtype&password=secret123");
		Throwable problem = s.prepare();
		assertNotNull(problem, "a data store that was named and can't be opened stops the start");
		assertEquals(s.getDataStoreError(), problem.getMessage());
		assertNull(s.getDataStore());
		String err = s.getDataStoreError();
		assertNotNull(err);
		assertFalse(err.contains("secret123"), err);
		String shown = s.getDataStoreLocation();
		assertFalse(shown.contains("secret123"), shown);
	}

	@Test
	public void testChildrenComeFromTheDataStore() throws IOException {
		TestServer s = new TestServer();
		s.setDataStoreLocation(tempDir.toString());
		s.prepare();
		FileSource child = s.getDataStore().getChild("ftp");
		assertTrue(child.mkdirs());
		assertTrue(Files.isDirectory(tempDir.resolve("ftp")));
	}

	@Test
	public void testDescriptorRoundTrip() {
		TestServer s = new TestServer();
		SettingDescriptor d = s.descriptor();
		assertEquals("dataStore", d.getKey());
		assertEquals("", d.getDefaultValue());
		d.apply(tempDir.toString());
		assertEquals(tempDir.toString(), d.currentValue());
		assertNull(s.getDataStore(), "converted only when preparing to start");
	}
}
