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
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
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
 * Each start gives a {@link ServerRunner} the settings kept now, and the runner makes a new server of the type and starts
 * it. A set-up with no VM name is run here; set-ups with the same VM name are run together in a server VM, a Java virtual
 * machine that is started for the first of them and ended after the last. One set-up that can't start is FAILED with its
 * error and never stops another.
 *
 * @since 2.0.1
 */
public class ServerManager implements ServerManagerMBean, AutoCloseable {

	/** how long Start waits for a server to accept connections */
	public static final long START_TIMEOUT = ServerMain.START_TIMEOUT;
	/** how long Stop waits for a server to finish */
	public static final long STOP_TIMEOUT = ServerMain.STOP_TIMEOUT;

	private static final String EXTENSION = ".setup";
	private static final String KEY_TYPE = "type";
	private static final String KEY_NAME = "name";
	private static final String KEY_ON = "on";
	private static final String KEY_VM = "vm";
	/** the file, in the manager's folder, that keeps which Java and which options server VMs get */
	private static final String JAVA_FILE = "java.properties";
	private static final Pattern VM_NAME = Pattern.compile("[A-Za-z0-9_-]{1,50}");
	/** a setting is kept as this and its full name, which can't clash with the keys above */
	private static final String SETTING_PREFIX = "s.";
	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");
	private static final System.Logger LOG = System.getLogger(ServerManager.class.getName());

	/** A type of server the manager can make servers of */
	public static class ServerType {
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
		volatile String vm = "";
		// what is running, and what it started with
		volatile Host host;
		volatile String runningVm = "";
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

	/** Where set-ups run: this Java virtual machine, or one server VM */
	private static final class Host {
		final String name;
		/** the set-ups using it; guarded by {@link ServerManager#hosts} */
		final java.util.Set<String> ids = new java.util.HashSet<>();
		volatile ServerVm vm;
		volatile ServerRunner runner;

		Host(String name) {
			this.name = name;
		}
	}

	private final DefaultServerRunner local;
	/**
	 * Whether several servers can work through one connection of the file system a data store is in. Only a database
	 * ({@code jdbc}) is known to: a file system with a single connection, such as FTP, would have them take turns or
	 * fail, and a folder on the local disk has no connection. A test sets its own.
	 */
	java.util.function.Predicate<FileSource> canShare = data -> "jdbc".equals(data.getFileSourceFactory().getTypeId());
	private final Host here = new Host("");
	/** the server VMs, by VM name */
	private final Map<String, Host> hosts = new java.util.HashMap<>();
	private volatile Supplier<Map<String, String>> serverVmSettings = ServerManager::parleyProperties;
	private volatile String serverVmClassPath = System.getProperty("java.class.path");

	private final FileSource folder;
	/** how the process was started: {@value #STARTED_BY_SYSTEM} unless the program that runs it says otherwise */
	private volatile String startedBy = STARTED_BY_SYSTEM;
	/** where the data store is, as the process was told */
	private volatile String dataStore = "";
	private volatile UserRegistry userRegistry;
	private final Map<String, ServerType> types = new LinkedHashMap<>();
	private final Map<String, Entry> entries = new LinkedHashMap<>();

	/**
	 * @param folder where the record is kept; made when the first set-up is kept
	 * @param serverTypes the types of server there are
	 * @throws IOException if the record can't be read
	 */
	public ServerManager(FileSource folder, Collection<ServerType> serverTypes) throws IOException {
		this.folder = java.util.Objects.requireNonNull(folder, "folder");
		for (ServerType t : serverTypes) {
			types.putIfAbsent(t.getId(), t);
		}
		local = new DefaultServerRunner(types.values());
		here.runner = local;
		load();
	}

	private static Map<String, String> parleyProperties() {
		Map<String, String> ret = new LinkedHashMap<>();
		for (String name : new TreeSet<>(System.getProperties().stringPropertyNames())) {
			if (name.startsWith("parley.")) {
				ret.put(name, System.getProperty(name));
			}
		}
		return ret;
	}

	/** @param settings gives the system properties a server VM is started with; by default this process's {@code parley.} ones */
	public void setServerVmSettings(Supplier<Map<String, String>> settings) {
		this.serverVmSettings = java.util.Objects.requireNonNull(settings, "settings");
	}

	/** @param classPath the class path of a server VM; by default this process's own */
	public void setServerVmClassPath(String classPath) {
		this.serverVmClassPath = java.util.Objects.requireNonNull(classPath, "classPath");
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

	@Override
	public String getFolder() {
		return folder.getAbsolutePath();
	}

	@Override
	public String getStartedBy() {
		return startedBy;
	}

	/** @param by {@value #STARTED_BY_SYSTEM} or {@value #STARTED_BY_ADMIN} */
	public void setStartedBy(String by) {
		this.startedBy = by == null || by.trim().isEmpty() ? STARTED_BY_SYSTEM : by.trim();
	}

	@Override
	public String getDataStore() {
		return dataStore;
	}

	/** @param where the data store the process was told to use, as it was written in the settings */
	public void setDataStore(String where) {
		this.dataStore = where == null ? "" : where.trim();
	}

	@Override
	public String dataFolder(String id) {
		if (id == null || !ID.matcher(id).matches()) {
			throw new IllegalArgumentException("Not a set-up id: " + id);
		}
		try {
			return folder.getChild(DATA_FOLDER).getChild(id).getAbsolutePath();
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	/** the data store of the administration: the folder that holds the process's own folder and the data stores of the servers */
	private FileSource storeRoot() throws IOException {
		FileSource parent = folder.getParentFile();
		return parent == null ? folder : parent;
	}

	/**
	 * A server's data store is a name, and it is always relative to the data store of the administration, which is the folder
	 * that holds this process's own: {@code ftp} is {@code <store>/ftp}, and {@code /mail/data} is {@code <store>/mail/data}.
	 * Servers that name the same place share it. The name can't be empty, can't be a file source address, can't leave the
	 * store with {@code ..} and can't be the process's own folder or inside it. The folder is made when it is not there,
	 * and so is the store's {@code .parley-locks} folder, where the file locks of every server in the store are kept.
	 *
	 * @return the settings to give the server: the same, with the data store written as the place it will be
	 * @throws IOException if the folder can't be made
	 */
	private Map<String, String> atTheStore(ParleyServer server, Map<String, String> settings) throws IOException {
		if (!(server instanceof AbstractNetServer)) {
			return settings;
		}
		String key = server.propertyName(AbstractNetServer.PROPERTY_DATA_STORE);
		FileSource data = confine(storeRoot(), folder.getName(), settings.get(key));
		// every data store is in the store, so one lock folder there is the nearest one for all of them: the servers
		// share their file locks, and none of them warns that it has to use a private folder
		FileSource locks = storeRoot().getChild(us.bringardner.parley.files.fileproxy.FileProxyFactory.LOCK_DIRECTORY_NAME);
		if (!locks.isDirectory() && !locks.mkdirs() && !locks.isDirectory()) {
			throw new IOException("Can't make the lock folder " + locks.getAbsolutePath());
		}
		if (!data.isDirectory() && !data.mkdirs()) {
			throw new IOException("Can't make the data folder " + data.getAbsolutePath());
		}
		Map<String, String> ret = new LinkedHashMap<>(settings);
		ret.put(key, addressOf(data));
		return ret;
	}

	/**
	 * The open data store to hand to a server that runs in this process, in place of opening its address again: each
	 * opening is a new connection of the file system, which checks its database again.
	 *
	 * @return the server's folder, or null when the server is to open it from its settings
	 */
	private FileSource openStore(ParleyServer server, Map<String, String> settings) throws IOException {
		if (!(server instanceof AbstractNetServer)) {
			return null;
		}
		FileSource data = confine(storeRoot(), folder.getName(), settings.get(server.propertyName(AbstractNetServer.PROPERTY_DATA_STORE)));
		return canShare.test(data) ? data : null;
	}

	/**
	 * How a server is told where a folder of the data store is. A folder on the local disk is its path. A folder anywhere
	 * else, such as in a database, is the data store's file source address with the folder's place in it: a path alone
	 * would be looked for on the local disk. The address keeps the query of the data store as it was written, so a
	 * password given as a reference stays one.
	 *
	 * @param data a folder inside {@link #storeRoot()}
	 */
	private String addressOf(FileSource data) throws IOException {
		if (!FileSourceFactory.isUrl(dataStore) || isLocal(data)) {
			return data.getAbsolutePath();
		}
		String inStore = data.getAbsolutePath().substring(storeRoot().getAbsolutePath().length()).replace('\\', '/');
		if (inStore.indexOf('?') >= 0 || inStore.indexOf('#') >= 0) {
			throw new IllegalStateException("The data store's name can't have a ? or a # in it.");
		}
		int query = dataStore.indexOf('?');
		String base = query < 0 ? dataStore : dataStore.substring(0, query);
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		while (inStore.startsWith("/")) {
			inStore = inStore.substring(1);
		}
		return base + "/" + inStore + (query < 0 ? "" : dataStore.substring(query));
	}

	private static boolean isLocal(FileSource file) {
		try {
			return file.toFile() != null;
		} catch (UnsupportedOperationException e) {
			return false;
		}
	}

	/**
	 * @param root the data store of the administration
	 * @param own the name of the process's own folder in root, which no data store can be or be inside
	 * @param value the data store as written
	 * @return the place in root it names
	 * @throws IllegalStateException if the name is empty, is a file source address, leaves root or is the process's own folder
	 */
	static FileSource confine(FileSource root, String own, String value) throws IOException {
		if (value == null || value.trim().isEmpty()) {
			throw new IllegalStateException("The data store needs a name, such as ftp. It is the folder in the data store of the administration where the server keeps its data.");
		}
		String v = value.trim().replace('\\', '/');
		if (v.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*")) {
			throw new IllegalStateException("The data store " + us.bringardner.parley.files.FileSourceFactory.safe(value)
					+ " is a place, not a name. Name a folder in the data store of the administration, like ftp or files/pub.");
		}
		java.util.ArrayList<String> parts = new java.util.ArrayList<>();
		for (String part : v.split("/")) {
			if (part.isEmpty() || part.equals(".")) {
				continue;
			}
			if (part.equals("..")) {
				if (parts.isEmpty()) {
					throw new IllegalStateException("The data store " + value + " leaves the data store of the administration.");
				}
				parts.remove(parts.size() - 1);
				continue;
			}
			parts.add(part);
		}
		if (parts.isEmpty()) {
			throw new IllegalStateException("The data store " + value + " is the whole data store of the administration. Name a folder in it, like ftp.");
		}
		if (parts.get(0).equals(own)) {
			throw new IllegalStateException("The data store " + value + " is in the folder the manager keeps its own records in. Use another name.");
		}
		FileSource ret = root;
		for (String part : parts) {
			ret = ret.getChild(part);
		}
		return ret;
	}

	// ------------------------------------------------------------------ the record

	private void load() throws IOException {
		if (!folder.exists()) {
			return;
		}
		FileSource[] files = folder.listFiles();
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
		try (InputStream in = folder.getChild(id + EXTENSION).getInputStream()) {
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
		Entry e = new Entry(id, type, p.getProperty(KEY_NAME, id), !"false".equals(p.getProperty(KEY_ON)), settings);
		e.vm = p.getProperty(KEY_VM, "");
		return e;
	}

	/** keep one set-up: written beside the file and moved into place, so a file is never half written */
	private void write(Entry e) {
		try {
			Properties p = new Properties();
			p.setProperty(KEY_TYPE, e.type);
			p.setProperty(KEY_NAME, e.name);
			p.setProperty(KEY_ON, String.valueOf(e.on));
			e.settings.forEach((k, v) -> p.setProperty(SETTING_PREFIX + k, v));
			if (!e.vm.isEmpty()) {
				p.setProperty(KEY_VM, e.vm);
			}
			keep(e.id + EXTENSION, p);
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	private void keep(String fileName, Properties p) throws IOException {
			java.io.StringWriter w = new java.io.StringWriter();
			p.store(w, null);
			if (!folder.exists() && !folder.mkdirs()) {
				throw new IOException("Can't make " + folder);
			}
			FileSource file = folder.getChild(fileName);
			FileSource temp = folder.getChild("." + file.getName() + ".new");
			try (OutputStream out = temp.getOutputStream()) {
				out.write(w.toString().getBytes(StandardCharsets.UTF_8));
			}
			if (!temp.renameTo(file, true)) {
				temp.delete();
				throw new IOException("Can't replace " + file);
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
		return describe(type(serverType).newServer());
	}

	@Override
	public List<SettingInfo> describeCommon() {
		return describe(new ParleyServer());
	}

	private List<SettingInfo> describe(ParleyServer server) {
		List<SettingInfo> ret = new ArrayList<>();
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			List<FieldInfo> fields = new ArrayList<>();
			for (SettingDescriptor f : d.getFields()) {
				fields.add(field(f.getKey(), f));
			}
			FieldInfo base = field(server.propertyName(d.getKey()), d);
			// a server that is run here always has a data store, and starts with its short name
			boolean store = server instanceof AbstractNetServer && d.getKey().equals(AbstractNetServer.PROPERTY_DATA_STORE);
			ret.add(new SettingInfo(base.getKey(), d.getKey(), base.getLabel(), base.getDescription(), base.getType(),
					store ? ((AbstractNetServer) server).getShortName() : withDomain(base.getDefaultValue()), store || base.isRequired(), base.isAdvanced(), base.getAllowed(), base.getMin(), base.getMax(),
					base.getUnit(), fields, base.isSharable(), base.getSection(), d.getSuggestedValue()));
		}
		return ret;
	}

	/** What a server's setting default may hold where the primary domain of this administration goes, as in {@code irc.${primaryDomain}} */
	public static final String PRIMARY_DOMAIN = "${primaryDomain}";

	/** @return the default with the primary domain in it; empty when it needs the domain and there is none, so the person gives one */
	private String withDomain(String value) {
		if (value == null || !value.contains(PRIMARY_DOMAIN)) {
			return value;
		}
		String domain = primaryDomain();
		return domain.isEmpty() ? "" : value.replace(PRIMARY_DOMAIN, domain);
	}

	private static FieldInfo field(String key, SettingDescriptor d) {
		return new FieldInfo(key, d.getLabel(), d.getDescription(), d.getType().name().toLowerCase(), d.getDefaultValue(),
				d.isRequired(), d.isAdvanced(), d.getAllowed(), d.getMin() == null ? "" : String.valueOf(d.getMin()),
				d.getMax() == null ? "" : String.valueOf(d.getMax()), d.getUnit() == null ? "" : d.getUnit().name().toLowerCase(), d.isSharable(), d.getSection());
	}

	@Override
	public List<ProblemInfo> check(String serverType, Map<String, String> settings) {
		List<ProblemInfo> ret = new ArrayList<>();
		for (SettingProblem p : type(serverType).newServer().validateSettings(clean(settings))) {
			ret.add(new ProblemInfo(p.getKey(), p.getMessage()));
		}
		return ret;
	}

	@Override
	public KeyStoreCheck checkKeyStore(String keyStore, String password, String type) {
		String name = keyStore == null ? "" : keyStore.trim();
		if (name.isEmpty()) {
			return new KeyStoreCheck(false, false, "No key store is set.", List.of());
		}
		String shown = us.bringardner.parley.files.FileSourceFactory.safe(name);
		try {
			FileSource file = FileSource.of(name);
			if (!file.isFile()) {
				return new KeyStoreCheck(false, false, "There is no file " + shown + ".", List.of());
			}
			if (!file.canRead()) {
				return new KeyStoreCheck(false, false, "The file " + shown + " can't be read by the user the servers run as.", List.of());
			}
		} catch (IOException | RuntimeException e) {
			return new KeyStoreCheck(false, false, "The file " + shown + " can't be opened: " + e.getMessage(), List.of());
		}
		ParleyServer probe = new ParleyServer();
		char[] secret = null;
		try {
			probe.setKeyStoreFileName(name);
			if (type != null && !type.trim().isEmpty()) {
				probe.setKeyStoreType(type.trim());
			}
			String word = password == null ? "" : password.trim();
			if (word.isEmpty()) {
				return new KeyStoreCheck(true, false, "No password is set.", List.of());
			}
			for (SettingDescriptor d : probe.getSettingDescriptors()) {
				if (d.getKey().equals(ParleyServer.PROPERTY_PASS_PHRASE)) {
					d.apply(word);
				}
			}
			String plain = probe.getKeyStorePassword();
			if (plain == null) {
				return new KeyStoreCheck(true, false, "No password is set.", List.of());
			}
			secret = plain.toCharArray();
			java.security.KeyStore ks = probe.getKeyStore(secret);
			List<CertificateInfo> list = new ArrayList<>();
			java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
			for (String alias : java.util.Collections.list(ks.aliases())) {
				java.security.cert.Certificate c = ks.getCertificate(alias);
				if (c instanceof java.security.cert.X509Certificate) {
					java.security.cert.X509Certificate x = (java.security.cert.X509Certificate) c;
					java.time.LocalDate last = x.getNotAfter().toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDate();
					list.add(new CertificateInfo(alias, x.getSubjectX500Principal().getName(), x.getIssuerX500Principal().getName(),
							last.toString(), java.time.temporal.ChronoUnit.DAYS.between(today, last), ks.isKeyEntry(alias)));
				} else {
					list.add(new CertificateInfo(alias, "", "", "", 0, ks.isKeyEntry(alias)));
				}
			}
			if (list.stream().noneMatch(CertificateInfo::isPrivateKey)) {
				return new KeyStoreCheck(true, true, "The key store opened but holds no private key, which a server needs.", list);
			}
			return new KeyStoreCheck(true, true, "", list);
		} catch (IllegalArgumentException e) {
			return new KeyStoreCheck(true, false, e.getMessage(), List.of());
		} catch (IOException | java.security.GeneralSecurityException | RuntimeException e) {
			Throwable root = e;
			while (root.getCause() != null && root.getCause() != root) {
				root = root.getCause();
			}
			String why = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
			boolean wrong = root instanceof java.security.UnrecoverableKeyException || why.toLowerCase().contains("password")
					|| why.toLowerCase().contains("integrity");
			return new KeyStoreCheck(true, false, wrong ? "The password did not open the key store." : "The key store can't be read: " + why, List.of());
		} finally {
			if (secret != null) {
				java.util.Arrays.fill(secret, '\0');
			}
		}
	}

	/** the folder of the administration's data store that every file a setting names is relative to */
	public static final String FILES_FOLDER = "servers";

	/** the folder of {@link #FILES_FOLDER} where secrets and key stores kept for the page are */
	public static final String TLS_FOLDER = "tls";

	@Override
	public String storeSecret(String name, String secret) {
		if (secret == null || secret.isEmpty()) {
			throw new IllegalArgumentException("There is no secret to keep.");
		}
		String safe = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9._-]", "-");
		if (safe.isEmpty() || safe.startsWith(".")) {
			safe = "secret" + safe;
		}
		if (safe.length() > 80) {
			safe = safe.substring(0, 80);
		}
		char[] chars = secret.toCharArray();
		try {
			FileSource folder = storeRoot().getChild(FILES_FOLDER).getChild(TLS_FOLDER);
			FileSource file = folder.getChild(safe + ".pw");
			java.io.File local = null;
			try {
				local = file.toFile();
			} catch (UnsupportedOperationException e) {
				// not on the local disk: written through the file system below
			}
			if (local != null) {
				// on the local disk the file is owner-only
				us.bringardner.parley.files.credentials.CredentialRef ref = new us.bringardner.parley.files.credentials.CredentialRef("file", local.getAbsolutePath());
				us.bringardner.parley.files.credentials.Credentials.store(ref, chars);
			} else {
				byte[] bytes = new String(chars).getBytes(java.nio.charset.StandardCharsets.UTF_8);
				try {
					if (!folder.exists()) {
						folder.mkdirs();
					}
					try (java.io.OutputStream out = file.getOutputStream()) {
						out.write(bytes);
					}
				} finally {
					java.util.Arrays.fill(bytes, (byte) 0);
				}
			}
			// the file as a setting names it: relative to the servers folder (the administration says where that is)
			return TLS_FOLDER + "/" + safe + ".pw";
		} catch (IOException e) {
			throw new IllegalStateException("The password could not be kept: " + e.getMessage(), e);
		} finally {
			java.util.Arrays.fill(chars, '\0');
		}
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

	private SetupInfo info(Entry e) {
		Host host = e.host;
		ServerRunner.Status status = host == null ? null : status(host, e.id);
		boolean running = status != null && status.getState().equals(ServerRunner.RUNNING);
		String state;
		String error = e.error;
		if (running) {
			state = "RUNNING";
		} else if (status != null) {
			// it was started and is not running now, and nobody stopped it
			state = "FAILED";
			error = status.getError().isEmpty() ? "It stopped by itself" : status.getError();
		} else if (!error.isEmpty()) {
			state = "FAILED";
		} else {
			state = e.on ? "STOPPED" : "OFF";
		}
		boolean restartNeeded = running && (!e.settings.equals(e.runningSettings) || !e.vm.equals(e.runningVm));
		return new SetupInfo(e.id, e.type, e.name, e.on, state, error, running ? e.started : 0,
				running ? status.getConnections() : 0, restartNeeded, running ? status.getListeners() : List.of(), e.vm);
	}

	/** what the set-up's server is doing, also when its server VM has gone */
	private static ServerRunner.Status status(Host host, String id) {
		ServerVm vm = host.vm;
		if (vm != null && !vm.isAlive()) {
			return new ServerRunner.Status(ServerRunner.FAILED, "The server VM " + host.name + " stopped (exit code " + vm.exitCode() + ")", 0, List.of());
		}
		try {
			return host.runner.status(id);
		} catch (RuntimeException e) {
			return new ServerRunner.Status(ServerRunner.FAILED, "The server VM " + host.name + " does not answer: " + e.getMessage(), 0, List.of());
		}
	}

	private boolean isRunning(Entry e) {
		Host host = e.host;
		return host != null && status(host, e.id).getState().equals(ServerRunner.RUNNING);
	}

	// ------------------------------------------------------------------ server VMs

	/** the place a set-up runs, its server VM started if this is the first set-up to use it */
	private Host acquire(String vmName, String id) throws IOException {
		if (vmName.isEmpty()) {
			return here;
		}
		Host host;
		synchronized (hosts) {
			host = hosts.get(vmName);
			if (host == null || (host.vm != null && !host.vm.isAlive())) {
				host = new Host(vmName);
				hosts.put(vmName, host);
			}
			host.ids.add(id);
		}
		boolean ready = false;
		try {
			synchronized (host) {
				if (host.runner == null) {
					ServerVm vm = ServerVm.launch(command(vmName, true), serverVmSettings.get());
					host.runner = vm.runner();
					host.vm = vm;
					LOG.log(System.Logger.Level.INFO, "Server VM " + vmName + " started, process " + vm.pid());
				}
			}
			ready = true;
			return host;
		} finally {
			if (!ready) {
				release(host, id);
			}
		}
	}

	/** a set-up no longer runs there; a server VM with none left is ended */
	private void release(Host host, String id) {
		if (host == here) {
			return;
		}
		synchronized (hosts) {
			host.ids.remove(id);
			if (!host.ids.isEmpty()) {
				return;
			}
			hosts.remove(host.name, host);
		}
		synchronized (host) {
			if (host.vm != null) {
				host.vm.close();
				LOG.log(System.Logger.Level.INFO, "Server VM " + host.name + " ended");
			}
		}
	}

	/** stop what runs for a set-up, if anything does; the caller holds the entry */
	private void drop(Entry e) {
		Host host = e.host;
		e.host = null;
		if (host == null) {
			return;
		}
		try {
			if (host.vm == null || host.vm.isAlive()) {
				host.runner.stop(e.id);
			}
		} catch (RuntimeException ex) {
			LOG.log(System.Logger.Level.WARNING, e.name + " did not stop cleanly: " + ex, ex);
		} finally {
			release(host, e.id);
		}
	}

	@Override
	public void setVmName(String id, String vmName) {
		Entry e = entry(id);
		String name = vmName == null ? "" : vmName.trim();
		if (!name.isEmpty() && !VM_NAME.matcher(name).matches()) {
			throw new IllegalArgumentException("A VM name is letters, digits, - and _, at most 50 of them.");
		}
		synchronized (e) {
			if (!name.equals(e.vm)) {
				e.vm = name;
				write(e);
			}
		}
	}

	// ------------------------------------------------------------------ which Java, and its options

	private synchronized Properties javaProperties() {
		Properties p = new Properties();
		try {
			FileSource file = folder.getChild(JAVA_FILE);
			if (file.exists()) {
				try (InputStream in = file.getInputStream()) {
					p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return p;
	}

	private static String javaKey(String vmName, String what) {
		return vmName.isEmpty() ? "shared." + what : "vm." + vmName + "." + what;
	}

	/**
	 * the folders a Java may be under: the places Java is usually installed that exist, the manager's own Java, and those
	 * the settings list; none inside another
	 */
	private static List<java.nio.file.Path> javaFolders() {
		List<java.nio.file.Path> ret = new ArrayList<>();
		for (java.nio.file.Path p : JavaLaunch.standardFolders(System.getProperty("os.name"), System.getProperty("user.home"),
				System.getenv())) {
			if (java.nio.file.Files.isDirectory(p)) {
				ret.add(p);
			}
		}
		ret.add(java.nio.file.Path.of(System.getProperty("java.home")));
		for (String s : System.getProperty(ServerManagerMain.PROPERTY_JAVA_FOLDERS, "").split(",")) {
			if (!s.trim().isEmpty()) {
				try {
					ret.add(java.nio.file.Path.of(s.trim()));
				} catch (java.nio.file.InvalidPathException e) {
					LOG.log(System.Logger.Level.WARNING, "Not a folder, in " + ServerManagerMain.PROPERTY_JAVA_FOLDERS + ": " + s);
				}
			}
		}
		List<java.nio.file.Path> outer = new ArrayList<>();
		for (java.nio.file.Path p : ret) {
			if (!outer.contains(p) && ret.stream().noneMatch(o -> !o.equals(p) && p.startsWith(o))) {
				outer.add(p);
			}
		}
		return outer;
	}

	/** the data store, when it is on this machine's disk, else null */
	private java.nio.file.Path localStore() {
		try {
			return storeRoot().toFile().toPath();
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** the program of a choice the administration page made, checked */
	private java.nio.file.Path chosenJava(String choice) {
		return JavaLaunch.check(choice, javaFolders(), localStore());
	}

	/**
	 * The command line of a server VM: the Java program, the options of the settings file and then the administration's, the
	 * shared ones and then the VM name's, so that the last of a repeated option wins.
	 *
	 * @param check refuse a choice that is no longer acceptable, as when it is about to be run
	 */
	private List<String> command(String vmName, boolean check) {
		Properties p = javaProperties();
		String java = p.getProperty(javaKey(vmName, "java"), "");
		if (java.isEmpty()) {
			java = p.getProperty(javaKey("", "java"), "");
		}
		List<String> ret = new ArrayList<>();
		ret.add(java.isEmpty() ? JavaLaunch.ownJava() : check ? chosenJava(java).toString() : java);
		for (String name : new String[] { "", vmName }) {
			String setting = ServerManagerMain.PROPERTY_JAVA_OPTIONS + (name.isEmpty() ? "" : "." + name);
			ret.addAll(JavaLaunch.split(System.getProperty(setting)));
			for (String option : JavaLaunch.split(p.getProperty(javaKey(name, "options")))) {
				String why = JavaLaunch.refusal(option);
				if (why != null && check) {
					throw new IllegalStateException(why);
				}
				ret.add(option);
			}
			if (vmName.isEmpty()) {
				break;
			}
		}
		ret.add("-cp");
		ret.add(serverVmClassPath);
		ret.add(ServerVmMain.class.getName());
		return ret;
	}

	@Override
	public JavaInfo javaSettings() {
		Properties p = javaProperties();
		TreeSet<String> names = new TreeSet<>();
		synchronized (entries) {
			for (Entry e : entries.values()) {
				names.add(e.vm);
			}
		}
		for (String key : p.stringPropertyNames()) {
			if (key.startsWith("vm.") && key.lastIndexOf('.') > 3) {
				names.add(key.substring(3, key.lastIndexOf('.')));
			}
		}
		names.remove("");
		List<VmInfo> vms = new ArrayList<>();
		for (String name : names) {
			boolean running;
			synchronized (hosts) {
				Host host = hosts.get(name);
				running = host != null && host.vm != null && host.vm.isAlive();
			}
			vms.add(new VmInfo(name, p.getProperty(javaKey(name, "java"), ""), p.getProperty(javaKey(name, "options"), ""),
					command(name, false), running));
		}
		List<java.nio.file.Path> allowed = javaFolders();
		List<String> folders = new ArrayList<>();
		allowed.forEach(f -> folders.add(f.toString()));
		return new JavaInfo(JavaLaunch.ownJava(), folders, p.getProperty(javaKey("", "java"), ""),
				p.getProperty(javaKey("", "options"), ""), vms, JavaLaunch.find(allowed, localStore()));
	}

	@Override
	public List<ProblemInfo> setJavaSettings(String vmName, String java, String options) {
		String name = vmName == null ? "" : vmName.trim();
		if (!name.isEmpty() && !VM_NAME.matcher(name).matches()) {
			throw new IllegalArgumentException("A VM name is letters, digits, - and _, at most 50 of them.");
		}
		String program = java == null ? "" : java.trim();
		String text = options == null ? "" : options.trim();
		List<ProblemInfo> problems = new ArrayList<>();
		if (!program.isEmpty()) {
			JavaCheckInfo check = checkJava(program);
			if (!check.isOk()) {
				problems.add(new ProblemInfo("java", check.getMessage()));
			}
		}
		try {
			for (String option : JavaLaunch.split(text)) {
				String why = JavaLaunch.refusal(option);
				if (why != null) {
					problems.add(new ProblemInfo("options", why));
				}
			}
		} catch (IllegalArgumentException e) {
			problems.add(new ProblemInfo("options", e.getMessage()));
		}
		if (problems.isEmpty()) {
			String why = startRefusal(name, program, text);
			if (why != null) {
				problems.add(new ProblemInfo("options", "Java would not start with these options: " + why));
			}
		}
		if (!problems.isEmpty()) {
			return problems;
		}
		synchronized (this) {
			Properties p = javaProperties();
			p.remove(javaKey(name, "java"));
			p.remove(javaKey(name, "options"));
			if (!program.isEmpty()) {
				p.setProperty(javaKey(name, "java"), program);
			}
			if (!text.isEmpty()) {
				p.setProperty(javaKey(name, "options"), text);
			}
			try {
				keep(JAVA_FILE, p);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		LOG.log(System.Logger.Level.INFO, "Java settings of " + (name.isEmpty() ? "every server VM" : "server VM " + name)
				+ " changed by " + signedInAs());
		return List.of();
	}

	/**
	 * Try the command line a server VM would have with a Java program and options that are about to be saved.
	 *
	 * @return why Java would not start, or null
	 */
	private String startRefusal(String vmName, String java, String options) {
		Properties p = javaProperties();
		String program = java.isEmpty() && !vmName.isEmpty() ? p.getProperty(javaKey("", "java"), "") : java;
		List<String> command = new ArrayList<>();
		try {
			command.add(program.isEmpty() ? JavaLaunch.ownJava() : chosenJava(program).toString());
			command.addAll(JavaLaunch.split(System.getProperty(ServerManagerMain.PROPERTY_JAVA_OPTIONS)));
			if (!vmName.isEmpty()) {
				command.addAll(JavaLaunch.split(p.getProperty(javaKey("", "options"))));
				command.addAll(JavaLaunch.split(System.getProperty(ServerManagerMain.PROPERTY_JAVA_OPTIONS + "." + vmName)));
			}
			command.addAll(JavaLaunch.split(options));
		} catch (IllegalArgumentException e) {
			return e.getMessage();
		}
		// an agent from the settings file may be on the class path
		command.add("-cp");
		command.add(serverVmClassPath);
		return JavaLaunch.startRefusal(command);
	}

	@Override
	public JavaCheckInfo checkJava(String java) {
		if (java == null || java.trim().isEmpty()) {
			return new JavaCheckInfo(false, "No Java is given.");
		}
		try {
			return new JavaCheckInfo(true, JavaLaunch.version(chosenJava(java)));
		} catch (IllegalArgumentException e) {
			return new JavaCheckInfo(false, e.getMessage());
		}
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
		ParleyServer server = type(serverType).newServer();
		if (server instanceof AbstractNetServer) {
			String key = server.propertyName(AbstractNetServer.PROPERTY_DATA_STORE);
			try {
				confine(storeRoot(), folder.getName(), settings.get(key));
			} catch (IllegalStateException e) {
				ret.add(new ProblemInfo(key, e.getMessage()));
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}
		return ret;
	}

	@Override
	public void delete(String id) {
		Entry e = entry(id);
		synchronized (e) {
			if (isRunning(e)) {
				throw new IllegalStateException(e.name + " is running: stop it first");
			}
			drop(e);
			synchronized (entries) {
				try {
					FileSource file = folder.getChild(id + EXTENSION);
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
			if (isRunning(e)) {
				return;
			}
			if (!e.on) {
				throw new IllegalStateException(e.name + " is turned off");
			}
			drop(e);
			e.error = "";
			Host host = null;
			boolean started = false;
			try {
				ServerType t = types.get(e.type);
				if (t == null) {
					throw new IllegalStateException("This process has no server type " + e.type);
				}
				Map<String, String> settings = e.settings;
				String vm = e.vm;
				Map<String, String> used = atTheStore(t.newServer(), settings);
				host = acquire(vm, id);
				if (host == here) {
					// in this process, so it can work through the folder this manager already has open
					local.start(id, e.type, used, openStore(t.newServer(), settings));
				} else {
					host.runner.start(id, e.type, used);
				}
				e.runningSettings = settings;
				e.runningVm = vm;
				e.started = System.currentTimeMillis();
				e.host = host;
				started = true;
			} catch (IOException | RuntimeException | LinkageError ex) {
				if (ex instanceof LinkageError) {
					e.error = "a class it needs can't be loaded: " + ex.getMessage();
				} else if (host != null && host.vm != null && !host.vm.isAlive()) {
					e.error = "The server VM " + host.name + " stopped (exit code " + host.vm.exitCode() + ")";
				} else {
					e.error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
				}
				LOG.log(System.Logger.Level.WARNING, e.name + " can't start: " + e.error, ex);
				throw new IllegalStateException(e.name + " can't start: " + e.error, ex);
			} finally {
				if (!started && host != null) {
					release(host, id);
				}
			}
		}
	}

	/** what ends the process, given by the program that runs the manager; none when it does not run in a process of its own */
	private volatile Runnable shutdownAction;

	/** @param action what ends the process; null for none, which is how a manager in a test or in another program starts */
	public void setShutdownAction(Runnable action) {
		this.shutdownAction = action;
	}

	@Override
	public void shutdown() {
		Runnable action = shutdownAction;
		if (action == null) {
			throw new IllegalStateException("This manager does not run in a process of its own, so it can't end it.");
		}
		LOG.log(System.Logger.Level.INFO, "The process is ending: asked for by {0}", signedInAs());
		action.run();
	}

	@Override
	public byte[] webResource(String id, String name) {
		Entry e = entry(id);
		Host host = e.host;
		if (host == null || host.runner == null) {
			return null;
		}
		try {
			return host.runner.webResource(id, name);
		} catch (java.lang.reflect.UndeclaredThrowableException ex) {
			throw unanswered(host, ex);
		}
	}

	@Override
	public String webCall(String id, String method, String path, String body) {
		Entry e = entry(id);
		Host host = e.host;
		if (host == null || host.runner == null) {
			throw new IllegalStateException("The server is not running");
		}
		try {
			return host.runner.webCall(id, method, path, body, signedInAs());
		} catch (java.lang.reflect.UndeclaredThrowableException ex) {
			throw unanswered(host, ex);
		}
	}

	@Override
	public List<AdminRequest> producedAdminRequests(String id) {
		Host host = entry(id).host;
		if (host == null || host.runner == null) {
			return List.of();
		}
		try {
			return host.runner.producedAdminRequests(id);
		} catch (java.lang.reflect.UndeclaredThrowableException ex) {
			throw unanswered(host, ex);
		}
	}

	@Override
	public List<String> consumedAdminRequestLabels(String id) {
		Host host = entry(id).host;
		if (host == null || host.runner == null) {
			return List.of();
		}
		try {
			return host.runner.consumedAdminRequestLabels(id);
		} catch (java.lang.reflect.UndeclaredThrowableException ex) {
			throw unanswered(host, ex);
		}
	}

	@Override
	public void consumeAdminRequest(String id, String label, String details) {
		Host host = entry(id).host;
		if (host == null || host.runner == null) {
			throw new IllegalStateException("The server is not running");
		}
		try {
			host.runner.consumeAdminRequest(id, label, details, signedInAs());
		} catch (java.lang.reflect.UndeclaredThrowableException ex) {
			throw unanswered(host, ex);
		}
	}

	private static IllegalStateException unanswered(Host host, RuntimeException ex) {
		return new IllegalStateException("The server VM " + host.name + " does not answer: " + ex.getCause());
	}

	@Override
	public void stop(String id) {
		Entry e = entry(id);
		synchronized (e) {
			e.error = "";
			drop(e);
		}
	}

	@Override
	public void restart(String id) {
		stop(id);
		start(id);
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

	@Override
	public String getRegistryType() {
		UserRegistry r = userRegistry;
		return r == null ? "" : r.getClass().getName();
	}

	@Override
	public Map<String, String> getRegistryValues() {
		return RegistryAdmin.values(userRegistry);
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

	@Override
	public void close() {
		stopAll();
	}
}
