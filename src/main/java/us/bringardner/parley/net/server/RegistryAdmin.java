package us.bringardner.parley.net.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.plugin.Plugins;

/**
 * Everything the manager does about <em>which</em> user registry it uses: the types there are, what each needs, whether
 * one exists where settings point, making one, and switching to one (kept in the manager's settings file, with a secret
 * kept in a file of its own that the setting refers to). Also who the caller is and whether the caller is an
 * administrator of the <em>primary domain</em>, the only kind of user who may change the registry (or the data store
 * that an administration page keeps).
 *
 * @since 2.0.1
 */
final class RegistryAdmin {

	private static final System.Logger LOG = System.getLogger(RegistryAdmin.class.getName());

	/** the attribute of a domain that marks the primary domain, set once for the first administrator's domain */
	static final String PRIMARY = "primary";

	private final FileSource settingsFile;
	private final FileSource folder;
	private volatile boolean chosen;

	/**
	 * @param settingsFile the manager's settings file ({@code parley-manager.properties}), or null: a choice is then not kept
	 * @param folder where a secret is kept, one owner-only file for each
	 * @param chosen true when the registry was named by the settings (not the default one made on the first run)
	 */
	RegistryAdmin(FileSource settingsFile, FileSource folder, boolean chosen) {
		this.settingsFile = settingsFile;
		this.folder = folder;
		this.chosen = chosen;
	}

	boolean isChosen() {
		return chosen;
	}

	// ---- types and what they need ----

	/** The registry types on the class path that describe themselves (a registry with no settings is not offered), by class name */
	static Map<String, UserRegistry> types() {
		Map<String, UserRegistry> ret = new LinkedHashMap<>();
		ServiceLoader<UserRegistry> loader = Plugins.services(UserRegistry.class);
		for (java.util.Iterator<ServiceLoader.Provider<UserRegistry>> it = loader.stream().iterator();;) {
			try {
				if (!it.hasNext()) {
					break;
				}
				ServiceLoader.Provider<UserRegistry> p = it.next();
				UserRegistry r = p.get();
				if (!r.getSettingDescriptors().isEmpty()) {
					ret.putIfAbsent(p.type().getName(), r);
				}
			} catch (ServiceConfigurationError | LinkageError | RuntimeException e) {
				LOG.log(System.Logger.Level.WARNING, "A user registry can't be loaded: " + e.getMessage(), e);
			}
		}
		return ret;
	}

	static UserRegistry type(String className) {
		UserRegistry r = types().get(className);
		if (r == null) {
			throw new IllegalArgumentException("There is no user registry type " + className);
		}
		return r;
	}

	private static Map<String, String> clean(UserRegistry type, Map<String, String> given) {
		Map<String, String> ret = new LinkedHashMap<>();
		for (SettingDescriptor d : type.getSettingDescriptors()) {
			String v = given == null ? null : given.get(d.getKey());
			if (v != null && !v.trim().isEmpty()) {
				ret.put(d.getKey(), v.trim());
			}
		}
		for (SettingDescriptor d : type.getSettingDescriptors()) {
			if (d.isRequired() && !ret.containsKey(d.getKey())) {
				throw new IllegalArgumentException(d.getLabel() + " is needed");
			}
		}
		return ret;
	}

	/** the settings with a secret as it would be read (a secret not yet in a file is shown as given, for the check) */
	boolean exists(String className, Map<String, String> settings) {
		UserRegistry type = type(className);
		try {
			return type.exists(clean(type, settings));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Make the registry where the settings point and put its first administrator in it (a name@domain, whose domain becomes
	 * the primary one), so there is someone to sign in with when it is used.
	 */
	void create(String className, Map<String, String> settings, String admin, String password) {
		UserRegistry type = type(className);
		Map<String, String> values = clean(type, settings);
		if (admin == null || password == null || password.isEmpty()) {
			throw new IllegalArgumentException("The new registry's first administrator needs a name and a password");
		}
		int at = admin.lastIndexOf('@');
		if (at <= 0 || at == admin.length() - 1 || admin.indexOf('@') != at) {
			throw new IllegalArgumentException("The name is name@domain, such as admin@example.com: the domain becomes the primary domain");
		}
		try {
			type.create(values);
		} catch (UnsupportedOperationException e) {
			throw new IllegalArgumentException(e.getMessage());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		Map<String, String> previous = new LinkedHashMap<>();
		UserRegistry made = null;
		char[] chars = password.toCharArray();
		try {
			made = type.getClass().getDeclaredConstructor().newInstance();
			for (Map.Entry<String, String> e : values.entrySet()) {
				previous.put(e.getKey(), System.getProperty(e.getKey()));
				System.setProperty(e.getKey(), e.getValue());
			}
			made.initialize();
			try {
				ServerManagerMain.makeFirstAdministrator(made, admin, chars);
			} catch (SecurityException e) {
				throw new IllegalArgumentException(e.getMessage());
			}
		} catch (ReflectiveOperationException | IOException e) {
			throw new IllegalStateException("The new registry can't be started: " + e.getMessage(), e);
		} finally {
			java.util.Arrays.fill(chars, ' ');
			for (Map.Entry<String, String> p : previous.entrySet()) {
				if (p.getValue() == null) {
					System.clearProperty(p.getKey());
				} else {
					System.setProperty(p.getKey(), p.getValue());
				}
			}
			if (made != null) {
				try {
					made.close();
				} catch (IOException | RuntimeException e) {
					LOG.log(System.Logger.Level.WARNING, "The new user registry did not close cleanly: " + e);
				}
			}
		}
	}

	/**
	 * Start the registry the settings name and make sure the administrator is known to it, then keep the choice. The
	 * registry is returned for the caller to switch to; nothing is kept when it can't be used.
	 */
	UserRegistry use(String className, Map<String, String> settings, String admin, String password) {
		UserRegistry type = type(className);
		Map<String, String> values = clean(type, settings);
		try {
			if (!type.exists(values)) {
				throw new IllegalArgumentException("There is no user registry there yet: make it first");
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		Map<String, String> kept = new LinkedHashMap<>(values);
		List<String> secretFiles = new ArrayList<>();
		for (SettingDescriptor d : type.getSettingDescriptors()) {
			String v = kept.get(d.getKey());
			if (v != null && d.getType() == SettingType.SECRET && !v.startsWith("@")) {
				kept.put(d.getKey(), "@file:" + secretFile(v, secretFiles));
			}
		}
		UserRegistry registry;
		Map<String, String> previous = new LinkedHashMap<>();
		try {
			registry = type.getClass().getDeclaredConstructor().newInstance();
			for (Map.Entry<String, String> e : kept.entrySet()) {
				previous.put(e.getKey(), System.getProperty(e.getKey()));
				System.setProperty(e.getKey(), e.getValue());
			}
			registry.initialize();
			if (!ServerManager.isAdministrator(registry, signIn(registry, admin, password))) {
				throw new SecurityException("Not an administrator of that registry");
			}
			if (primaryDomainOf(registry) == null) {
				throw new IllegalArgumentException("That registry has no primary domain, so no one could change the data store or the registry later");
			}
			keep(className, kept);
		} catch (RuntimeException | ReflectiveOperationException | IOException e) {
			for (Map.Entry<String, String> p : previous.entrySet()) {
				if (p.getValue() == null) {
					System.clearProperty(p.getKey());
				} else {
					System.setProperty(p.getKey(), p.getValue());
				}
			}
			for (String f : secretFiles) {
				try {
					FileSource.of(f).delete();
				} catch (IOException | RuntimeException ignore) {
					// a file that is left is owner-only
				}
			}
			if (e instanceof RuntimeException) {
				throw (RuntimeException) e;
			}
			throw new IllegalStateException("That registry can't be used: " + e.getMessage(), e);
		}
		System.setProperty(UserRegistry.PROPERTY_REGISTRY, className);
		chosen = true;
		return registry;
	}

	private static ParleyPrincipal signIn(UserRegistry registry, String admin, String password) throws IOException {
		if (admin == null || password == null) {
			throw new SecurityException("The administrator's name and password are needed");
		}
		Requester requester = Requester.withoutAddress(ServerManagerMain.LOGIN_SERVER_NAME);
		char[] chars = password.toCharArray();
		PasswordCredential credential = new PasswordCredential(admin, chars, requester);
		try {
			AuthenticationResult result = registry.authenticate(credential);
			if (result.getStatus() != AuthenticationResult.Status.AUTHENTICATED) {
				throw new SecurityException("That administrator is not known to that registry, or the password is wrong");
			}
			return result.getPrincipal();
		} finally {
			credential.clear();
			java.util.Arrays.fill(chars, ' ');
		}
	}

	private String secretFile(String secret, List<String> made) {
		try {
			folder.mkdirs();
			FileSource file = folder.getChild("registry-" + java.util.UUID.randomUUID() + ".secret");
			try (OutputStream out = file.getOutputStream()) {
				out.write(secret.getBytes(StandardCharsets.UTF_8));
			}
			ServerManagerMain.ownerOnly(file);
			made.add(file.getAbsolutePath());
			return file.getAbsolutePath();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Put the registry class and its settings in the settings file, in place of what it had for them */
	private void keep(String className, Map<String, String> values) throws IOException {
		if (settingsFile == null) {
			throw new IllegalStateException("There is no settings file to keep the choice in");
		}
		Set<String> managed = new LinkedHashSet<>(values.keySet());
		managed.add(UserRegistry.PROPERTY_REGISTRY);
		List<String> lines = new ArrayList<>();
		if (settingsFile.exists()) {
			try (InputStream in = settingsFile.getInputStream()) {
				for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n", -1)) {
					String key = line.contains("=") ? line.substring(0, line.indexOf('=')).trim() : "";
					if (!managed.contains(key)) {
						lines.add(line);
					}
				}
			}
			while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
				lines.remove(lines.size() - 1);
			}
		}
		lines.add(UserRegistry.PROPERTY_REGISTRY + "=" + className);
		for (Map.Entry<String, String> e : values.entrySet()) {
			lines.add(e.getKey() + "=" + e.getValue().replace("\\", "\\\\"));
		}
		FileSource parent = settingsFile.getParentFile();
		if (parent != null && !parent.exists()) {
			parent.mkdirs();
		}
		FileSource temp = settingsFile.getParentFile().getChild(settingsFile.getName() + ".new");
		try (OutputStream out = temp.getOutputStream()) {
			out.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
		}
		ServerManagerMain.ownerOnly(temp);
		if (!temp.renameTo(settingsFile, true)) {
			throw new IOException("Can't replace " + settingsFile);
		}
	}

	// ---- who is calling, and the primary domain ----

	/** @return the name of the user the JMX call is for, or null when it is not a signed-in call */
	static String caller() {
		javax.security.auth.Subject subject = null;
		try {
			subject = (javax.security.auth.Subject) javax.security.auth.Subject.class.getMethod("current").invoke(null);
		} catch (ReflectiveOperationException e) {
			// before Java 18
		}
		if (subject == null) {
			subject = legacySubject();
		}
		if (subject != null) {
			for (javax.management.remote.JMXPrincipal p : subject.getPrincipals(javax.management.remote.JMXPrincipal.class)) {
				return p.getName();
			}
		}
		return null;
	}

	@SuppressWarnings({ "deprecation", "removal" })
	private static javax.security.auth.Subject legacySubject() {
		try {
			return javax.security.auth.Subject.getSubject(java.security.AccessController.getContext());
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** @return the name of the domain that has the primary attribute, or null when none has it */
	static String primaryDomainOf(UserRegistry registry) {
		try {
			for (ParleyPrincipal p : registry.findDomains()) {
				if ("true".equalsIgnoreCase(String.valueOf(p.getAttribute(PRIMARY)))) {
					return p.getName();
				}
			}
		} catch (IOException | RuntimeException e) {
			LOG.log(System.Logger.Level.WARNING, "Can't tell the primary domain: " + e);
		}
		return null;
	}

	/** @return true if the user is an administrator (turned on, holds the admin permission) of the primary domain */
	static boolean isPrimaryDomainAdministrator(UserRegistry registry, String user) {
		if (registry == null || user == null) {
			return false;
		}
		String primary = primaryDomainOf(registry);
		int at = user.lastIndexOf('@');
		if (primary == null || at < 0 || !user.substring(at + 1).equalsIgnoreCase(primary)) {
			return false;
		}
		try {
			for (ParleyPrincipal p : registry.findPrincipals(user, UserRegistry.Kind.USER, 0)) {
				if (p.getName().equalsIgnoreCase(user)) {
					return ServerManager.isAdministrator(registry, p);
				}
			}
		} catch (IOException | RuntimeException e) {
			return false;
		}
		return false;
	}

	static void allowedOrRefuse(boolean allowed) {
		if (!allowed) {
			throw new SecurityException("Only an administrator of the primary domain may do that");
		}
	}
}
