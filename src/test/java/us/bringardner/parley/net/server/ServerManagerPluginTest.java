package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A server listed only by a jar in a plugin folder is found. Plugins are loaded once in a Java virtual machine and stay,
 * so this runs in its own.
 */
public class ServerManagerPluginTest {

	/** A server no service file on the class path lists */
	public static class PluginOnlyServer extends ParleyServer {
	}

	/** Run in the other virtual machine: prints the types found once the plugin folders are loaded */
	public static class Discover {
		public static void main(String[] args) {
			ServerManagerMain.loadPlugins();
			for (ServerManager.ServerType type : ServerManager.discover()) {
				System.out.println("type:" + type.getId());
			}
		}
	}

	@Test
	public void aServerInAPluginFolderIsFound(@TempDir Path dir) throws Exception {
		Path folder = Files.createDirectory(dir.resolve("plugins"));
		try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(folder.resolve("one-server.jar")))) {
			jar.putNextEntry(new JarEntry("META-INF/services/" + ParleyServer.class.getName()));
			jar.write(PluginOnlyServer.class.getName().getBytes(StandardCharsets.UTF_8));
			jar.closeEntry();
		}
		File out = dir.resolve("out.txt").toFile();
		Process process = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java",
				"-Dparley." + ServerManagerMain.PLUGIN_APPLICATION + ".plugins.path=" + folder,
				"-cp", System.getProperty("java.class.path"), Discover.class.getName())
				.redirectErrorStream(true).redirectOutput(out).start();
		try {
			assertTrue(process.waitFor(60, TimeUnit.SECONDS), "it did not end");
		} finally {
			process.destroyForcibly();
		}
		String printed = Files.readString(out.toPath());
		assertTrue(printed.contains("type:" + PluginOnlyServer.class.getSimpleName()), printed);
	}
}
