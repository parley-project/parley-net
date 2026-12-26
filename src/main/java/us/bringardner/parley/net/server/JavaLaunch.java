package us.bringardner.parley.net.server;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import us.bringardner.parley.net.server.ServerManagerMBean.FoundJava;

/**
 * Which Java runs a server VM and with what options: what may be chosen, and how a choice is checked. A chosen Java is
 * looked at before anything is run, so that choosing a program that is not Java runs nothing.
 */
final class JavaLaunch {

	private static final boolean WINDOWS = File.separatorChar == '\\';
	private static final String PROGRAM = WINDOWS ? "java.exe" : "java";

	/**
	 * Options that can run programs or code, or take more options from a file. A name that ends with a space is matched
	 * only whole; any other matches the start of an option. The list reduces the risk; it can't be complete.
	 */
	private static final String[] REFUSED = { "-XX:OnError", "-XX:OnOutOfMemoryError", "-javaagent", "-agentlib", "-agentpath",
			"-Xrun", "-cp ", "-classpath ", "--class-path", "--module-path", "-p ", "--upgrade-module-path", "--patch-module",
			"-Xbootclasspath", "-jar ", "-m ", "--module ", "--module=", "--source", "-XX:Flags", "-XX:VMOptionsFile",
			"-XX:SharedArchiveFile", "-XX:AOT", "-XX:+ShowMessageBoxOnError", "-Dcom.sun.management", "-Djava.class.path",
			"-Djava.system.class.loader", "-Djava.library.path", "-Djava.security.manager", "-Djdk.module." };

	private JavaLaunch() {
	}

	/**
	 * @return the options in the text, which are separated by spaces or lines; double quotes keep spaces in one
	 * @throws IllegalArgumentException if a quote is not closed
	 */
	static List<String> split(String text) {
		List<String> ret = new ArrayList<>();
		if (text == null) {
			return ret;
		}
		StringBuilder word = new StringBuilder();
		boolean quoted = false;
		boolean any = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '"') {
				quoted = !quoted;
				any = true;
			} else if (!quoted && Character.isWhitespace(c)) {
				if (any) {
					ret.add(word.toString());
					word.setLength(0);
					any = false;
				}
			} else {
				word.append(c);
				any = true;
			}
		}
		if (quoted) {
			throw new IllegalArgumentException("A double quote is not closed.");
		}
		if (any) {
			ret.add(word.toString());
		}
		return ret;
	}

	/** @return why an option can't be set from the administration page, or null if it can */
	static String refusal(String option) {
		if (option.startsWith("@")) {
			return option + " takes options from a file, which the administration page can't set.";
		}
		if (!option.startsWith("-")) {
			return option + " is not an option: an option starts with -. Write a value in one piece, as in --add-opens=java.base/java.lang=ALL-UNNAMED.";
		}
		for (String name : REFUSED) {
			if (name.endsWith(" ") ? option.equals(name.trim()) : option.startsWith(name)) {
				return option + " can run programs or code, or change what is run, so the administration page can't set it. It can be set in "
						+ ServerManagerMain.SETTINGS_FILE + ".";
			}
		}
		return null;
	}

	/** @return the Java program that runs this process */
	static String ownJava() {
		return Path.of(System.getProperty("java.home"), "bin", PROGRAM).toString();
	}

	/**
	 * The places Java is usually installed on an operating system. They need not exist.
	 *
	 * @param os       the {@code os.name} system property
	 * @param userHome the {@code user.home} system property
	 * @param env      the environment
	 */
	static List<Path> standardFolders(String os, String userHome, Map<String, String> env) {
		List<Path> ret = new ArrayList<>();
		String name = os.toLowerCase(Locale.ROOT);
		if (name.startsWith("windows")) {
			Path programs = Path.of(env.getOrDefault("ProgramFiles", "C:\\Program Files"));
			for (String vendor : new String[] { "Java", "Eclipse Adoptium", "Amazon Corretto", "Microsoft" }) {
				ret.add(programs.resolve(vendor));
			}
		} else if (name.startsWith("mac")) {
			ret.add(Path.of("/Library/Java/JavaVirtualMachines"));
			ret.add(Path.of(userHome, "Library", "Java", "JavaVirtualMachines"));
		} else {
			ret.add(Path.of("/usr/lib/jvm"));
		}
		return ret;
	}

	/**
	 * Look for Java installations without running anything: each folder itself, the folders in it, and the
	 * {@code Contents/Home} of each, as macOS lays one out. Every one returned passes {@link #check}.
	 *
	 * @param folders the folders a Java may be under
	 * @param never   a folder it may not be in, or null
	 * @return each installation once, the newest first
	 */
	static List<FoundJava> find(List<Path> folders, Path never) {
		Map<Path, FoundJava> found = new LinkedHashMap<>();
		Map<Path, Integer> majors = new HashMap<>();
		int required = requiredVersion();
		for (Path folder : folders) {
			List<Path> homes = new ArrayList<>();
			homes.add(folder);
			try (DirectoryStream<Path> children = Files.newDirectoryStream(folder, Files::isDirectory)) {
				children.forEach(homes::add);
			} catch (IOException | DirectoryIteratorException e) {
				// not there, or not readable: only the folder itself is looked at
			}
			for (Path home : homes) {
				for (Path candidate : new Path[] { home, home.resolve("Contents").resolve("Home") }) {
					if (!Files.isRegularFile(candidate.resolve("bin").resolve(PROGRAM))) {
						continue;
					}
					try {
						Path program = check(candidate.toString(), folders, never);
						String version = releaseVersion(program.getParent().getParent());
						int major = major(version);
						majors.put(program, major);
						found.put(program, new FoundJava(program.toString(), version, major >= required));
					} catch (IllegalArgumentException | IOException e) {
						// not a Java that can be chosen
					}
				}
			}
		}
		List<Path> order = new ArrayList<>(found.keySet());
		order.sort(Comparator.<Path, Integer>comparing(majors::get).reversed().thenComparing(Path::toString));
		List<FoundJava> ret = new ArrayList<>();
		order.forEach(o -> ret.add(found.get(o)));
		return ret;
	}

	/** @return the version the {@code release} file of a Java installation names */
	private static String releaseVersion(Path home) throws IOException {
		for (String line : Files.readAllLines(home.resolve("release"), StandardCharsets.ISO_8859_1)) {
			if (line.startsWith("JAVA_VERSION=")) {
				return line.substring("JAVA_VERSION=".length()).replace("\"", "").trim();
			}
		}
		throw new IOException(home + " names no version");
	}

	/** @return the major version of a version such as 21.0.2 or 1.8.0, or 0 if it can't be read */
	private static int major(String version) {
		Matcher m = Pattern.compile("^(?:1\\.)?(\\d{1,4})").matcher(version);
		return m.find() ? Integer.parseInt(m.group(1)) : 0;
	}

	/**
	 * Check, without running anything, that a choice is the program of a Java installation in an allowed place.
	 *
	 * @param choice  the path of a Java program, or of a Java installation's folder
	 * @param allowed the folders a Java may be under
	 * @param never   a folder it may not be in (the data store, where files can be uploaded), or null
	 * @return the program, with links followed
	 * @throws IllegalArgumentException if it is not acceptable; the message says why
	 */
	static Path check(String choice, List<Path> allowed, Path never) {
		try {
			Path p = Path.of(choice.trim());
			if (!p.isAbsolute()) {
				throw new IllegalArgumentException("Give the full path of a Java program.");
			}
			if (Files.isDirectory(p)) {
				p = p.resolve("bin").resolve(PROGRAM);
			}
			if (!Files.isRegularFile(p)) {
				throw new IllegalArgumentException("There is no Java program at " + choice + ".");
			}
			Path real = p.toRealPath();
			Path bin = real.getParent();
			Path home = bin == null ? null : bin.getParent();
			if (home == null || !real.getFileName().toString().equalsIgnoreCase(PROGRAM)
					|| !bin.getFileName().toString().equalsIgnoreCase("bin")) {
				throw new IllegalArgumentException(real + " is not the java program in the bin folder of a Java installation.");
			}
			Path release = home.resolve("release");
			if (!Files.isRegularFile(release) || !Files.isRegularFile(home.resolve("lib").resolve("modules"))
					|| Files.readAllLines(release, StandardCharsets.ISO_8859_1).stream().noneMatch(l -> l.startsWith("JAVA_VERSION="))) {
				throw new IllegalArgumentException(home + " is not a Java installation.");
			}
			if (never != null && Files.exists(never) && real.startsWith(never.toRealPath())) {
				throw new IllegalArgumentException("A Java in the data store can't be used.");
			}
			for (Path folder : allowed) {
				if (Files.isDirectory(folder) && real.startsWith(folder.toRealPath())) {
					return real;
				}
			}
			throw new IllegalArgumentException(home + " is not under a folder where Java may be chosen from. Add its folder to "
					+ ServerManagerMain.PROPERTY_JAVA_FOLDERS + " in " + ServerManagerMain.SETTINGS_FILE + ".");
		} catch (InvalidPathException | IOException e) {
			throw new IllegalArgumentException(choice + " can't be read: " + e.getMessage(), e);
		}
	}

	/** @return the Java version this class was compiled for, which is the oldest that can run it */
	static int requiredVersion() {
		try (InputStream in = JavaLaunch.class.getResourceAsStream("JavaLaunch.class")) {
			byte[] head = in.readNBytes(8);
			return (((head[6] & 0xff) << 8) | (head[7] & 0xff)) - 44;
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	/**
	 * Run a program that {@link #check} accepted with {@code -version}.
	 *
	 * @return the line that names its version
	 * @throws IllegalArgumentException if it does not say, or is too old
	 */
	static String version(Path java) {
		Process p = null;
		try {
			p = new ProcessBuilder(java.toString(), "-version").redirectErrorStream(true).start();
			p.getOutputStream().close();
			if (!p.waitFor(30, TimeUnit.SECONDS)) {
				throw new IllegalArgumentException(java + " did not answer.");
			}
			String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			Matcher m = Pattern.compile("(?m)^.*version \"(\\d+)(?:\\.(\\d+))?.*$").matcher(said);
			if (!m.find()) {
				throw new IllegalArgumentException(java + " did not say which version of Java it is.");
			}
			int major = Integer.parseInt(m.group(1));
			if (major == 1 && m.group(2) != null) {
				major = Integer.parseInt(m.group(2));
			}
			if (major < requiredVersion()) {
				throw new IllegalArgumentException("It is Java " + major + "; Parley needs Java " + requiredVersion() + " or later.");
			}
			return m.group().trim();
		} catch (IOException e) {
			throw new IllegalArgumentException(java + " can't be run: " + e.getMessage(), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalArgumentException("Interrupted while " + java + " was checked.", e);
		} finally {
			if (p != null) {
				p.destroy();
			}
		}
	}

	/**
	 * Ask Java whether it starts with these options, by running it with them and {@code -version}, so that a mistyped
	 * option is found when it is saved and not when a server VM ends as it starts.
	 *
	 * @param command the Java program and the options, without {@code -version}
	 * @return what Java said when it would not start, or null if it started
	 */
	static String startRefusal(List<String> command) {
		List<String> run = new ArrayList<>(command);
		run.add("-version");
		Path out = null;
		Process p = null;
		try {
			// a file, so that a talkative option can't fill a pipe and stop Java
			out = Files.createTempFile("parley-java-check", ".txt");
			p = new ProcessBuilder(run).redirectErrorStream(true).redirectOutput(out.toFile()).start();
			p.getOutputStream().close();
			if (!p.waitFor(30, TimeUnit.SECONDS)) {
				p.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
				return "Java did not finish starting in 30 seconds.";
			}
			if (p.exitValue() == 0) {
				return null;
			}
			// bytes read this way can't fail to decode
			String said = new String(Files.readAllBytes(out), StandardCharsets.UTF_8).lines().map(String::trim)
					.filter(line -> !line.isEmpty() && !line.startsWith("Error: Could not create the Java Virtual Machine")
							&& !line.startsWith("Error: A fatal exception has occurred"))
					.limit(3).collect(Collectors.joining(" "));
			return said.isEmpty() ? "Java ended with code " + p.exitValue() + "." : said;
		} catch (IOException e) {
			return "Java can't be run: " + e.getMessage();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return "Interrupted while Java was checked.";
		} finally {
			if (p != null) {
				p.destroyForcibly();
			}
			if (out != null) {
				out.toFile().delete();
			}
		}
	}
}
