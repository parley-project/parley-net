package us.bringardner.parley.net.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.plugin.Plugins;

/**
 * Runs the set-ups an administrator asks for and keeps what it was told, so the servers come back when the process
 * does: the object behind {@link ServerManagerMBean}. A <i>set-up</i> is one server of one type of server, with a
 * name and settings; the type is where the server's class and its settings descriptions come from.
 * <p>
 * The record of the set-ups is a folder (any {@link FileSource}): one file {@code <id>.setup} for each, with the type,
 * the name, whether it is on, and the settings by full name. The manager knows nothing about the administrator that
 * sends them: a group of servers sharing settings is the administrator's business, and what the manager gets is each
 * server's final settings.
 * <p>
 * A server's thread can't be started twice, so each start makes a new server of the type, gives it the settings kept
 * now ({@link us.bringardner.parley.core.util.AbstractCoreServer#applySettings}) and starts it. One set-up that
 * can't start is FAILED with its error and never stops another.
 *
 * @since 2.0.1
 */
public final class ServerManager implements ServerManagerMBean, AutoCloseable {

	/** how long Start waits for a server to accept connections */
	public static final long START_TIMEOUT = ServerMain.START_TIMEOUT;
	/** how long Stop waits for a server to finish */
	public static final long STOP_TIMEOUT = ServerMain.STOP_TIMEOUT;

	private static final String EXTENSION = ".setup";
	private static final String KEY_TYPE = "type";
	private static final String KEY_NAME = "name";
	private static final String KEY_ON = "on";
	/** a setting is kept as this and its full name, which can't clash with the keys above */
	private static final String SETTING_PREFIX = "s.";
	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");
	private static final System.Logger LOG = System.getLogger(ServerManager.class.getName());

	/** A type of server the manager can make servers of */
	public static final class ServerType {
		private final String id;
		private final String label;
		private final String description;
		private final Supplier<? extends ParleyServer> factory;

		/**
		 * @param id the last part of the server's class name
		 * @param label what a person is shown
		 * @param description one line, may be empty
		 * @param factory makes a new server that is not started
		 */
		public ServerType(String id, String label, String description, Supplier<? extends ParleyServer> factory) {
			this.id = id;
			this.label = label;
			this.description = description == null ? "" : description;
			this.factory = factory;
		}

		public String getId() {
			return id;
		}

		public String getLabel() {
			return label;
		}

		public String getDescription() {
			return description;
		}

		/** @return a server of this type that is not started */
		public ParleyServer newServer() {
			return factory.get();
		}
	}

	/** One set-up, and the server that is running for it, if one is */
	private static final class Entry {
		final String id;
		volatile String type;
		volatile String name;
		volatile boolean on;
		volatile Map<String, String> settings;
		// what is running, and what it started with
		volatile ParleyServer server;
		volatile Map<String, String> runningSettings;
		volatile long started;
		volatile String error = "";

		Entry(String id, String type, String name, boolean on, Map<String, String> settings) {
			this.id = id;
			this.type = type;
			this.name = name;
			this.on = on;
			this.settings = settings;
		}
	}

	private volatile FileSource folder;
	/** how the process was started: {@value #STARTED_BY_SYSTEM} unless the program that runs it says otherwise */
	private volatile String startedBy = STARTED_BY_SYSTEM;
	/** what makes the process read where its record is again, or null when it is told only once, as it starts */
	private volatile java.util.concurrent.Callable<Boolean> storeReloader;
	private volatile UserRegistry userRegistry;
	private volatile RegistryAdmin registryAdmin = new RegistryAdmin(null, null, false);
	private final Map<String, ServerType> types = new LinkedHashMap<>();
	private final Map<String, Entry> entries = new LinkedHashMap<>();

	/**
	 * @param folder where the record is kept; made when the first set-up is kept. Null: there is no place for it yet, so
	 *        there are no set-ups and none can be made until {@link #useFolder(FileSource)} gives one
	 * @param serverTypes the types of server there are
	 * @throws IOException if the record can't be read
	 */
	public ServerManager(FileSource folder, Collection<ServerType> serverTypes) throws IOException {
		this.folder = folder;
		for (ServerType t : serverTypes) {
			types.putIfAbsent(t.getId(), t);
		}
		load();
	}

	/**
	 * The types of server the class path and the plugin folders list, as parley-server-admin lists them today: the
	 * classes named in {@code META-INF/services/us.bringardner.parley.net.server.ParleyServer}, each with the last
	 * part of its class name as its id.
	 */
	public static List<ServerType> discover() {
		List<ServerType> ret = new ArrayList<>();
		ServiceLoader<ParleyServer> loader = Plugins.services(ParleyServer.class);
		for (java.util.Iterator<ServiceLoader.Provider<ParleyServer>> it = loader.stream().iterator();;) {
			try {
				if (!it.hasNext()) {
					break;
				}
				ServiceLoader.Provider<ParleyServer> p = it.next();
				Class<? extends ParleyServer> type = p.type();
				String id = idOf(type);
				ret.add(new ServerType(id, id, "", () -> {
					try {
						return type.getDeclaredConstructor().newInstance();
					} catch (ReflectiveOperationException e) {
						throw new IllegalStateException(id + " can't be made: " + e, e);
					}
				}));
			} catch (ServiceConfigurationError | LinkageError e) {
				// a server that can't be loaded is left out; the others are still offered
				LOG.log(System.Logger.Level.WARNING, "A server can't be loaded: " + e.getMessage(), e);
			}
		}
		return ret;
	}

	/** @return the id of a server class: the last part of its canonical name */
	public static String idOf(Class<?> type) {
		String name = type.getCanonicalName();
		if (name == null) {
			name = type.getName();
		}
		return name.substring(name.lastIndexOf('.') + 1);
	}

	// ------------------------------------------------------------------ where things are

	/** The name of the folder, inside the process's own, that holds the data of the set-ups */
	static final String DATA_FOLDER = "data";

	/** what {@link #getStartedBy()} says for a process the system started (a service, or a person at a prompt) */
	public static final String STARTED_BY_SYSTEM = "system";
	/** what {@link #getStartedBy()} says for a process the administration page started */
	public static final String STARTED_BY_ADMIN = "admin";

	/** what a refused call says while there is no place to keep the set-ups yet */
	static final String NOT_CONFIGURED = "The data store has not been chosen yet";

	private FileSource folder() {
		FileSource f = folder;
		if (f == null) {
			throw new IllegalStateException(NOT_CONFIGURED);
		}
		return f;
	}

	@Override
	public String getFolder() {
		FileSource f = folder;
		return f == null ? "" : f.getAbsolutePath();
	}

	@Override
	public boolean isConfigured() {
		return folder != null;
	}

	/**
	 * Keep the set-ups in another folder from now on (or, with null, in none): what ran is stopped, and the record of the
	 * new folder is read. Nothing is started.
	 */
	public void useFolder(FileSource newFolder) throws IOException {
		synchronized (entries) {
			stopAll();
			entries.clear();
			this.folder = newFolder;
			load();
		}
	}

	@Override
	public String getStartedBy() {
		return startedBy;
	}

	/** @param by {@value #STARTED_BY_SYSTEM} or {@value #STARTED_BY_ADMIN} */
	public void setStartedBy(String by) {
		this.startedBy = by == null || by.trim().isEmpty() ? STARTED_BY_SYSTEM : by.trim();
	}

	/** What {@link #reloadStore()} does, or null for a process that is told where its record is only as it starts. */
	public void setStoreReloader(java.util.concurrent.Callable<Boolean> reloader) {
		this.storeReloader = reloader;
	}

	@Override
	public boolean reloadStore() {
		RegistryAdmin.allowedOrRefuse(isPrimaryDomainAdministrator());
		java.util.concurrent.Callable<Boolean> r = storeReloader;
		if (r == null) {
			return false;
		}
		try {
			return Boolean.TRUE.equals(r.call());
		} catch (RuntimeException e) {
			throw e;
		} catch (Exception e) {
			throw new IllegalStateException("The data store can't be used: " + e.getMessage(), e);
		}
	}

	@Override
	public String dataFolder(String id) {
		if (id == null || !ID.matcher(id).matches()) {
			throw new IllegalArgumentException("Not a set-up id: " + id);
		}
		try {
			return folder().getChild(DATA_FOLDER).getChild(id).getAbsolutePath();
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	/**
	 * A set-up whose data store is the folder this process gives it ({@link #dataFolder(String)}) gets that folder when it
	 * starts. Any other data store is the administrator's to make: it is used as it is.
	 */
	private void makeDataFolder(String id, ParleyServer server, Map<String, String> settings) throws IOException {
		if (!(server instanceof AbstractNetServer)) {
			return;
		}
		String value = settings.get(server.propertyName(AbstractNetServer.PROPERTY_DATA_STORE));
		if (value == null || !value.equals(dataFolder(id))) {
			return;
		}
		FileSource data = folder().getChild(DATA_FOLDER).getChild(id);
		if (!data.isDirectory() && !data.mkdirs()) {
			throw new IOException("Can't make the data folder " + data.getAbsolutePath());
		}
	}

	// ------------------------------------------------------------------ the record

	private void load() throws IOException {
		if (folder == null || !folder.exists()) {
			return;
		}
		FileSource[] files = folder().listFiles();
		if (files == null) {
			return;
		}
		TreeSet<String> names = new TreeSet<>();
		for (FileSource f : files) {
			if (f.getName().endsWith(EXTENSION) && !f.getName().startsWith(".")) {
				names.add(f.getName());
			}
		}
		for (String fileName : names) {
			String id = fileName.substring(0, fileName.length() - EXTENSION.length());
			if (!ID.matcher(id).matches()) {
				LOG.log(System.Logger.Level.WARNING, "Not a set-up id, left alone: " + fileName);
				continue;
			}
			try {
				entries.put(id, read(id));
			} catch (IOException | RuntimeException e) {
				LOG.log(System.Logger.Level.WARNING, "A set-up can't be read, left out: " + fileName + ": " + e.getMessage(), e);
			}
		}
	}

	private Entry read(String id) throws IOException {
		Properties p = new Properties();
		try (InputStream in = folder().getChild(id + EXTENSION).getInputStream()) {
			p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
		}
		String type = p.getProperty(KEY_TYPE);
		if (type == null || type.isEmpty()) {
			throw new IOException("it has no type");
		}
		Map<String, String> settings = new LinkedHashMap<>();
		for (String key : new TreeSet<>(p.stringPropertyNames())) {
			if (key.startsWith(SETTING_PREFIX)) {
				settings.put(key.substring(SETTING_PREFIX.length()), p.getProperty(key));
			}
		}
		return new Entry(id, type, p.getProperty(KEY_NAME, id), !"false".equals(p.getProperty(KEY_ON)), settings);
	}

	/** keep one set-up: written beside the file and moved into place, so a file is never half written */
	private void write(Entry e) {
		try {
			Properties p = new Properties();
			p.setProperty(KEY_TYPE, e.type);
			p.setProperty(KEY_NAME, e.name);
			p.setProperty(KEY_ON, String.valueOf(e.on));
			e.settings.forEach((k, v) -> p.setProperty(SETTING_PREFIX + k, v));
			java.io.StringWriter w = new java.io.StringWriter();
			p.store(w, null);
			if (!folder().exists() && !folder().mkdirs()) {
				throw new IOException("Can't make " + folder());
			}
			FileSource file = folder().getChild(e.id + EXTENSION);
			FileSource temp = folder().getChild("." + file.getName() + ".new");
			try (OutputStream out = temp.getOutputStream()) {
				out.write(w.toString().getBytes(StandardCharsets.UTF_8));
			}
			if (!temp.renameTo(file, true)) {
				temp.delete();
				throw new IOException("Can't replace " + file);
			}
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	// ------------------------------------------------------------------ the types

	private ServerType type(String id) {
		ServerType t = types.get(id);
		if (t == null) {
			throw new IllegalArgumentException("There is no server type " + id);
		}
		return t;
	}

	@Override
	public List<ServerTypeInfo> serverTypes() {
		List<ServerTypeInfo> ret = new ArrayList<>();
		for (ServerType t : types.values()) {
			ret.add(new ServerTypeInfo(t.getId(), t.getLabel(), t.getDescription()));
		}
		return ret;
	}

	@Override
	public List<SettingInfo> describe(String serverType) {
		ParleyServer server = type(serverType).newServer();
		List<SettingInfo> ret = new ArrayList<>();
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			List<FieldInfo> fields = new ArrayList<>();
			for (SettingDescriptor f : d.getFields()) {
				fields.add(field(f.getKey(), f));
			}
			FieldInfo base = field(server.propertyName(d.getKey()), d);
			ret.add(new SettingInfo(base.getKey(), d.getKey(), base.getLabel(), base.getDescription(), base.getType(),
					base.getDefaultValue(), base.isRequired(), base.isAdvanced(), base.getAllowed(), base.getMin(), base.getMax(),
					base.getUnit(), fields));
		}
		return ret;
	}

	private static FieldInfo field(String key, SettingDescriptor d) {
		return new FieldInfo(key, d.getLabel(), d.getDescription(), d.getType().name().toLowerCase(), d.getDefaultValue(),
				d.isRequired(), d.isAdvanced(), d.getAllowed(), d.getMin() == null ? "" : String.valueOf(d.getMin()),
				d.getMax() == null ? "" : String.valueOf(d.getMax()), d.getUnit() == null ? "" : d.getUnit().name().toLowerCase());
	}

	@Override
	public List<ProblemInfo> check(String serverType, Map<String, String> settings) {
		List<ProblemInfo> ret = new ArrayList<>();
		for (SettingProblem p : type(serverType).newServer().validateSettings(clean(settings))) {
			ret.add(new ProblemInfo(p.getKey(), p.getMessage()));
		}
		return ret;
	}

	/** only text, no blank values: a setting with no value is left to the server's default */
	private static Map<String, String> clean(Map<String, String> settings) {
		Map<String, String> ret = new LinkedHashMap<>();
		if (settings != null) {
			settings.forEach((k, v) -> {
				if (k != null && v != null && !v.trim().isEmpty()) {
					ret.put(k, v.trim());
				}
			});
		}
		return ret;
	}

	// ------------------------------------------------------------------ the set-ups

	private Entry entry(String id) {
		Entry e;
		synchronized (entries) {
			e = entries.get(id);
		}
		if (e == null) {
			throw new IllegalArgumentException("There is no set-up " + id);
		}
		return e;
	}

	@Override
	public List<SetupInfo> setups() {
		List<Entry> all;
		synchronized (entries) {
			all = new ArrayList<>(entries.values());
		}
		List<SetupInfo> ret = new ArrayList<>();
		for (Entry e : all) {
			ret.add(info(e));
		}
		return ret;
	}

	@Override
	public SetupInfo setup(String id) {
		return info(entry(id));
	}

	@Override
	public Map<String, String> settings(String id) {
		return new LinkedHashMap<>(entry(id).settings);
	}

	private static SetupInfo info(Entry e) {
		ParleyServer server = e.server;
		boolean running = server != null && server.isRunning();
		String state;
		String error = e.error;
		if (running) {
			state = "RUNNING";
		} else if (server != null) {
			// it was started and is not running now, and nobody stopped it
			state = "FAILED";
			Throwable t = server.getStartupError();
			error = t == null ? "It stopped by itself" : t.getMessage();
		} else if (!error.isEmpty()) {
			state = "FAILED";
		} else {
			state = e.on ? "STOPPED" : "OFF";
		}
		List<ListenerInfo> listeners = running ? server.getListenerInfo() : List.of();
		return new SetupInfo(e.id, e.type, e.name, e.on, state, error, running ? e.started : 0,
				running ? server.getConnectionCount() : 0, running && !e.settings.equals(e.runningSettings), listeners);
	}

	@Override
	public List<ProblemInfo> create(String id, String serverType, String name, Map<String, String> settings) {
		if (id == null || !ID.matcher(id).matches()) {
			throw new IllegalArgumentException("An id is letters, digits, - and _");
		}
		type(serverType);
		Map<String, String> kept = clean(settings);
		List<ProblemInfo> problems = problems(serverType, name, kept);
		if (!problems.isEmpty()) {
			return problems;
		}
		synchronized (entries) {
			if (entries.containsKey(id)) {
				throw new IllegalArgumentException("There is already a set-up " + id);
			}
			Entry e = new Entry(id, serverType, name.trim(), true, kept);
			write(e);
			entries.put(id, e);
		}
		return List.of();
	}

	@Override
	public List<ProblemInfo> change(String id, String name, Map<String, String> settings) {
		Entry e = entry(id);
		Map<String, String> kept = clean(settings);
		List<ProblemInfo> problems = problems(e.type, name, kept);
		if (!problems.isEmpty()) {
			return problems;
		}
		synchronized (e) {
			e.name = name.trim();
			e.settings = kept;
			write(e);
		}
		return List.of();
	}

	private List<ProblemInfo> problems(String serverType, String name, Map<String, String> settings) {
		List<ProblemInfo> ret = new ArrayList<>();
		if (name == null || name.trim().isEmpty()) {
			ret.add(new ProblemInfo("name", "needs a name"));
		}
		ret.addAll(check(serverType, settings));
		return ret;
	}

	@Override
	public void delete(String id) {
		Entry e = entry(id);
		synchronized (e) {
			if (e.server != null && e.server.isRunning()) {
				throw new IllegalStateException(e.name + " is running: stop it first");
			}
			synchronized (entries) {
				try {
					FileSource file = folder().getChild(id + EXTENSION);
					if (file.exists() && !file.delete()) {
						throw new IOException("Can't delete " + file);
					}
				} catch (IOException ex) {
					throw new UncheckedIOException(ex);
				}
				entries.remove(id);
			}
		}
	}

	@Override
	public void turnOn(String id) {
		Entry e = entry(id);
		synchronized (e) {
			e.on = true;
			write(e);
		}
	}

	@Override
	public void turnOff(String id) {
		Entry e = entry(id);
		synchronized (e) {
			e.on = false;
			write(e);
		}
	}

	@Override
	public void start(String id) {
		Entry e = entry(id);
		synchronized (e) {
			if (e.server != null && e.server.isRunning()) {
				return;
			}
			if (!e.on) {
				throw new IllegalStateException(e.name + " is turned off");
			}
			e.server = null;
			e.error = "";
			ParleyServer server = null;
			try {
				ServerType t = types.get(e.type);
				if (t == null) {
					throw new IllegalStateException("This process has no server type " + e.type);
				}
				server = t.newServer();
				Map<String, String> settings = e.settings;
				makeDataFolder(id, server, settings);
				server.applySettings(settings);
				server.startAndWait(START_TIMEOUT);
				e.runningSettings = settings;
				e.started = System.currentTimeMillis();
				e.server = server;
			} catch (IOException | RuntimeException ex) {
				if (server != null) {
					quietlyStop(server);
				}
				e.error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
				LOG.log(System.Logger.Level.WARNING, e.name + " can't start: " + e.error, ex);
				throw new IllegalStateException(e.name + " can't start: " + e.error, ex);
			}
		}
	}

	@Override
	public void stop(String id) {
		Entry e = entry(id);
		synchronized (e) {
			ParleyServer server = e.server;
			e.server = null;
			e.error = "";
			if (server != null) {
				quietlyStop(server);
			}
		}
	}

	@Override
	public void restart(String id) {
		stop(id);
		start(id);
	}

	private static void quietlyStop(ParleyServer server) {
		try {
			server.stop(STOP_TIMEOUT, false);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException ex) {
			LOG.log(System.Logger.Level.WARNING, "A server did not stop cleanly: " + ex, ex);
		}
	}

	/**
	 * Start every set-up that is on, as the process starts. One that can't start is FAILED and the others go on.
	 *
	 * @return the number that are running
	 */
	public int startAll() {
		List<Entry> all;
		synchronized (entries) {
			all = new ArrayList<>(entries.values());
		}
		int running = 0;
		for (Entry e : all) {
			if (!e.on) {
				continue;
			}
			try {
				start(e.id);
				running++;
			} catch (RuntimeException ex) {
				// recorded as the set-up's error, and logged
			}
		}
		return running;
	}

	/** Stop every server that is running, as the process ends. */
	public void stopAll() {
		List<Entry> all;
		synchronized (entries) {
			all = new ArrayList<>(entries.values());
		}
		for (Entry e : all) {
			stop(e.id);
		}
	}

	// ---- users of the process's own user registry ------------------------------------------------------------------

	/**
	 * The registry whose users {@link #users()}, {@link #addUser} and the rest change. The process gives it the one it
	 * checks sign-ins against. Without one, those calls are refused.
	 */
	public void setUserRegistry(UserRegistry registry) {
		this.userRegistry = registry;
	}

	/** The registry the process checks sign-ins against now (it changes when {@link #useRegistry} switches). */
	public UserRegistry getUserRegistry() {
		return userRegistry;
	}

	/**
	 * Where a registry choice is kept ({@code parley-manager.properties}), the folder for a secret that a setting refers to, and
	 * whether the registry in use was named by the settings.
	 */
	public void setRegistrySettings(FileSource settingsFile, FileSource secretFolder, boolean chosen) {
		this.registryAdmin = new RegistryAdmin(settingsFile, secretFolder, chosen);
	}

	@Override
	public boolean isRegistryChosen() {
		return registryAdmin.isChosen();
	}

	@Override
	public String getRegistryType() {
		UserRegistry r = userRegistry;
		return r == null ? "" : r.getClass().getName();
	}

	@Override
	public List<ServerTypeInfo> registryTypes() {
		List<ServerTypeInfo> ret = new ArrayList<>();
		for (Map.Entry<String, UserRegistry> e : RegistryAdmin.types().entrySet()) {
			String name = e.getKey();
			ret.add(new ServerTypeInfo(name, name.substring(name.lastIndexOf('.') + 1), ""));
		}
		return ret;
	}

	@Override
	public List<SettingInfo> describeRegistry(String registryType) {
		List<SettingInfo> ret = new ArrayList<>();
		for (SettingDescriptor d : RegistryAdmin.type(registryType).getSettingDescriptors()) {
			FieldInfo base = field(d.getKey(), d);
			ret.add(new SettingInfo(base.getKey(), d.getKey(), base.getLabel(), base.getDescription(), base.getType(),
					base.getDefaultValue(), base.isRequired(), base.isAdvanced(), base.getAllowed(), base.getMin(), base.getMax(),
					base.getUnit(), List.of()));
		}
		return ret;
	}

	@Override
	public boolean registryExists(String registryType, Map<String, String> settings) {
		return registryAdmin.exists(registryType, settings);
	}

	@Override
	public void createRegistry(String registryType, Map<String, String> settings, String admin, String password) {
		RegistryAdmin.allowedOrRefuse(isPrimaryDomainAdministrator());
		folder();
		registryAdmin.create(registryType, settings, admin, password);
	}

	@Override
	public synchronized void useRegistry(String registryType, Map<String, String> settings, String admin, String password) {
		RegistryAdmin.allowedOrRefuse(isPrimaryDomainAdministrator());
		folder();
		UserRegistry made = registryAdmin.use(registryType, settings, admin, password);
		UserRegistry old = userRegistry;
		userRegistry = made;
		if (old != null) {
			try {
				old.close();
			} catch (IOException | RuntimeException e) {
				LOG.log(System.Logger.Level.WARNING, "The old user registry did not close cleanly: " + e);
			}
		}
	}

	@Override
	public String signedInAs() {
		String name = RegistryAdmin.caller();
		return name == null ? "" : name;
	}

	@Override
	public boolean isPrimaryDomainAdministrator() {
		return RegistryAdmin.isPrimaryDomainAdministrator(userRegistry, RegistryAdmin.caller());
	}

	@Override
	public String primaryDomain() {
		UserRegistry r = userRegistry;
		String name = r == null ? null : RegistryAdmin.primaryDomainOf(r);
		return name == null ? "" : name;
	}

	/**
	 * Does the registry hold a user, not turned off, who has {@value ServerManagerMBean#ADMIN_PERMISSION}?
	 *
	 * @return false also when the registry can't list its users or can't be read, since then nobody can say
	 */
	static boolean hasAdministrator(UserRegistry registry) {
		try {
			for (ParleyPrincipal p : registry.findPrincipals(null, UserRegistry.Kind.USER, 0)) {
				if (isAdministrator(registry, p)) {
					return true;
				}
			}
		} catch (IOException | RuntimeException e) {
			LOG.log(System.Logger.Level.WARNING, "Can't tell whether there is an administrator: " + e);
		}
		return false;
	}

	/** @return true if the registry has this user turned on and the user holds {@value ServerManagerMBean#ADMIN_PERMISSION} */
	static boolean isAdministrator(UserRegistry registry, ParleyPrincipal user) {
		try {
			if (!registry.isEnabled(user)) {
				return false;
			}
			Requester asker = Requester.withoutAddress(ServerManagerMain.LOGIN_SERVER_NAME)
					.loggedIn(AuthenticationResult.authenticated(user, "manager"));
			return registry.checkPermission(asker, new BasicParleyPermission(ADMIN_PERMISSION, null), null)
					.getStatus() == AuthorizationResult.Status.ALLOWED;
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	/** @return true if there is a registry and it lets the process change it */
	static boolean canChange(UserRegistry registry) {
		try {
			return registry != null && registry.canModify(UserRegistry.SUPER_USER);
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	private UserRegistry changeableRegistry() {
		UserRegistry r = userRegistry;
		if (!canChange(r)) {
			throw new IllegalStateException("The user registry of this process can't be changed here");
		}
		return r;
	}

	/** Make every change in the set as the process itself; the registry may refuse a step with an IllegalArgumentException. */
	private void change(UserRegistry r, PrincipalChanges changes) {
		try {
			if (!r.apply(UserRegistry.SUPER_USER, changes)) {
				throw new IllegalStateException("The user registry of this process can't be changed here");
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} finally {
			changes.clear();
		}
	}

	@Override
	public boolean isUsersChangeable() {
		return canChange(userRegistry);
	}

	@Override
	public List<UserInfo> users() {
		UserRegistry r = changeableRegistry();
		try {
			List<UserInfo> ret = new ArrayList<>();
			for (ParleyPrincipal p : r.findPrincipals(null, UserRegistry.Kind.USER, 0)) {
				boolean enabled = r.isEnabled(p);
				ret.add(new UserInfo(p.getName(), enabled && isAdministrator(r, p), enabled));
			}
			return ret;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Override
	public void addUser(String name, String password, boolean administrator) {
		UserRegistry r = changeableRegistry();
		if (password == null || password.isEmpty()) {
			throw new IllegalArgumentException("A password can't be empty");
		}
		char[] chars = password.toCharArray();
		try {
			PrincipalChanges changes = new PrincipalChanges().createUser(name).setPassword(name, chars);
			if (administrator) {
				changes.grant(name, new BasicParleyPermission(ADMIN_PERMISSION, null));
			}
			change(r, changes);
		} finally {
			java.util.Arrays.fill(chars, ' ');
		}
	}

	@Override
	public void changePassword(String name, String password) {
		UserRegistry r = changeableRegistry();
		if (password == null || password.isEmpty()) {
			throw new IllegalArgumentException("A password can't be empty");
		}
		char[] chars = password.toCharArray();
		try {
			change(r, new PrincipalChanges().setPassword(requireUser(r, name), chars));
		} finally {
			java.util.Arrays.fill(chars, ' ');
		}
	}

	@Override
	public void removeUser(String name) {
		UserRegistry r = changeableRegistry();
		String user = requireUser(r, name);
		synchronized (this) {
			ParleyPrincipal p = findUser(r, user);
			if (p != null && isAdministrator(r, p)) {
				int others = 0;
				try {
					for (ParleyPrincipal o : r.findPrincipals(null, UserRegistry.Kind.USER, 0)) {
						if (!o.getName().equals(user) && isAdministrator(r, o)) {
							others++;
						}
					}
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
				if (others == 0) {
					throw new IllegalArgumentException("The last administrator can't be taken away: no one could manage the servers then");
				}
			}
			change(r, new PrincipalChanges().delete(user));
		}
	}

	private static ParleyPrincipal findUser(UserRegistry r, String name) {
		try {
			for (ParleyPrincipal p : r.findPrincipals(name, UserRegistry.Kind.USER, 0)) {
				if (p.getName().equals(name)) {
					return p;
				}
			}
			return null;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static String requireUser(UserRegistry r, String name) {
		if (name == null || findUser(r, name) == null) {
			throw new IllegalArgumentException("There is no user " + name);
		}
		return name;
	}

	@Override
	public void close() {
		stopAll();
	}
}
