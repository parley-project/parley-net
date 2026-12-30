package us.bringardner.parley.net.server;

import java.beans.ConstructorProperties;
import java.util.List;
import java.util.Map;

/**
 * What an administrator (a program such as parley-server-admin) can ask of the process that runs Parley servers
 * ({@link ServerManagerMain}): which types of server it has, what settings each has, and the set-ups made from them
 * (a set-up is one server of one type with its own name and settings), with start, stop and state.
 * <p>
 * It is registered as an MXBean, so everything it takes and gives is plain data (strings, numbers, lists and maps and
 * the small read only classes below). A client that does not have Parley's classes sees the same data as JMX's open
 * types. The settings of a set-up are by full name ({@code parley.irc.port}), as they are in a properties file.
 * <p>
 * Nothing here starts by itself: a set-up that is on is started when the process starts ({@link ServerManager#startAll()}),
 * and Start, Stop and Restart act on one set-up. Saving new settings for a server that is running does not change it
 * until it is restarted ({@link SetupInfo#isRestartNeeded()}).
 *
 * @since 2.0.1
 */
public interface ServerManagerMBean {

	/** The JMX name the process registers the manager under */
	String OBJECT_NAME = "us.bringardner.parley:type=ServerManager";

	/**
	 * The permission a user must hold, in the user registry the process uses, to call anything here: the registry's own
	 * {@code admin} permission ({@code StandardPermissions.ADMIN}), which covers every other permission
	 */
	String ADMIN_PERMISSION = "admin";

	/**
	 * @return the full path of the process's own folder, where it keeps its set-ups. A server's data can go in
	 *         {@code <folder>/data/<id>} ({@link #dataFolder(String)}); the process makes that folder when it starts
	 *         the set-up, and never takes it away
	 */
	String getFolder();

	/**
	 * @return where the data store is, as the process was told in its settings ({@code parley.manager.dataStore}), so a
	 *         page can tell whether its own setting is the one the process runs with
	 */
	String getDataStore();

	/** @return who started the process: {@code system} (a service, or a person at a prompt) or {@code admin} (the administration page) */
	String getStartedBy();

	/**
	 * @param id the id of a set-up
	 * @return the full path of the folder a set-up's data can go in: {@code <folder>/data/<id>}. Nothing is made until
	 *         the set-up starts with that path as its data store.
	 * @throws IllegalArgumentException if the id is not usable
	 */
	String dataFolder(String id);

	/**
	 * Say where a set-up runs. Set-ups with the same VM name run together in a server VM, a Java virtual machine the
	 * manager starts for them; with no name a set-up runs in the manager's own. A set-up that is running moves when it is
	 * restarted.
	 *
	 * @param id     the set-up
	 * @param vmName letters, digits, - and _ (at most 50), or empty
	 * @throws IllegalArgumentException if there is no such set-up or the name can't be used
	 */
	void setVmName(String id, String vmName);

	/** @return which Java and which Java options server VMs are started with */
	JavaInfo javaSettings();

	/**
	 * Keep the Java and the Java options of every server VM, or of one. Empty text takes the choice away: the Java is then
	 * the shared one, or the manager's own. A change takes effect the next time a server VM starts.
	 *
	 * @param vmName  the VM name, or empty for the settings every server VM shares
	 * @param java    the full path of a Java program or Java installation, or empty
	 * @param options Java options separated by spaces, or empty; one VM name's are added after the shared ones
	 * @return what is wrong, by {@code java} or {@code options}; empty when they were kept
	 */
	List<ProblemInfo> setJavaSettings(String vmName, String java, String options);

	/** @return whether a Java can be chosen, and its version; nothing is run unless it is a Java installation in an allowed folder */
	JavaCheckInfo checkJava(String java);

	/** @return the types of server the process has, in the order it found them */
	List<ServerTypeInfo> serverTypes();

	/**
	 * @param serverType the id of a type of server, see {@link #serverTypes()}
	 * @return the settings that type has, in the order it lists them
	 * @throws IllegalArgumentException if the process has no such type
	 */
	List<SettingInfo> describe(String serverType);

	/**
	 * @return the settings every type of server has, in the order a plain {@link ParleyServer} lists them: the ones
	 *         declared from ParleyServer down, which each type adds to. An application that gives every server the same
	 *         values asks for them here.
	 */
	List<SettingInfo> describeCommon();

	/**
	 * Check settings for a type of server without keeping or starting anything.
	 *
	 * @param serverType the id of a type of server
	 * @param settings the settings by full name
	 * @return one problem for each value that can't be used, empty if all can
	 * @throws IllegalArgumentException if the process has no such type
	 */
	List<ProblemInfo> check(String serverType, Map<String, String> settings);

	/**
	 * Open a key store on the machine the servers run on, to see whether a server could use it, without keeping,
	 * changing or starting anything. The password is the one a server's key store password setting takes: a reference
	 * ({@code @file:...}, {@code @keychain:...}, {@code @env:...}) or the password itself. Nothing returned holds it.
	 *
	 * @param keyStore the key store file, as the server's key store setting would have it
	 * @param password a reference to the password, or the password
	 * @param type the key store type (PKCS12, JKS ...), blank for the default
	 * @return what was found; a problem in a sentence when it can't be used
	 */
	KeyStoreCheck checkKeyStore(String keyStore, String password, String type);

	/**
	 * Keep a secret, such as a key store password typed in a page, in a file in the {@code tls} folder of the
	 * {@code servers} folder of the administration's data store, so a setting can hold a reference to it and never the
	 * secret itself. On a data store that is a folder on this machine's disk the file can be read by the user the servers
	 * run as only; any other data store has no such permissions, so the file is only as private as the data store.
	 * A secret kept again under the same name replaces the file.
	 *
	 * @param name what the file is for, such as the id of a set-up; only letters, digits, {@code . _ -} are kept
	 * @param secret the secret
	 * @return the file's path relative to the {@code servers} folder ({@code tls/NAME.pw}); the administration makes the
	 *         reference to put in the setting from it, and it never holds the secret
	 * @throws IllegalStateException if the file can't be written
	 */
	String storeSecret(String name, String secret);

	/** @return every set-up, in the order they were made */
	List<SetupInfo> setups();

	/**
	 * @return the set-up with that id
	 * @throws IllegalArgumentException if there is none
	 */
	SetupInfo setup(String id);

	/**
	 * @return the settings kept for the set-up, by full name, which a server that is running may not be using yet
	 * @throws IllegalArgumentException if there is no such set-up
	 */
	Map<String, String> settings(String id);

	/**
	 * Keep a new set-up, on and not started.
	 *
	 * @param id its id: letters, digits, {@code -} and {@code _}, not used by another set-up (the administrator makes it,
	 *           for example a UUID)
	 * @param serverType the id of a type of server
	 * @param name what people call it
	 * @param settings the settings by full name
	 * @return the problems that kept it from being made, empty when it was made
	 * @throws IllegalArgumentException if the id is not usable or is taken, or there is no such type
	 */
	List<ProblemInfo> create(String id, String serverType, String name, Map<String, String> settings);

	/**
	 * Keep a new name and new settings for a set-up. A server that is running goes on running with the settings it
	 * started with until it is restarted.
	 *
	 * @return the problems that kept it from being changed, empty when it was
	 * @throws IllegalArgumentException if there is no such set-up
	 */
	List<ProblemInfo> change(String id, String name, Map<String, String> settings);

	/**
	 * Take a set-up away.
	 *
	 * @throws IllegalArgumentException if there is no such set-up
	 * @throws IllegalStateException if its server is running
	 */
	void delete(String id);

	/** Turn a set-up on: it starts when the process starts, and Start works. */
	void turnOn(String id);

	/** Turn a set-up off: it does not start when the process starts and Start is refused. A server that is running keeps running. */
	void turnOff(String id);

	/**
	 * Start a set-up's server and wait until it accepts connections.
	 *
	 * @throws IllegalStateException with the reason if it is off or can't start
	 * @throws IllegalArgumentException if there is no such set-up
	 */
	void start(String id);

	/** Stop a set-up's server; nothing happens if it is not running. */
	void stop(String id);

	/** Stop a set-up's server if it is running, then start it with the settings kept now. */
	void restart(String id);

	// ---- a server's own page ----

	/**
	 * @return a file of the page a running set-up's server supplies ({@link WebInterface}), or null when it is not
	 *         running, has no page or has no such file
	 * @throws IllegalArgumentException if there is no such set-up
	 */
	byte[] webResource(String id, String name);

	/**
	 * Give a request from that page to the set-up's server. The server is told who is signed in
	 * ({@link #signedInAs()}).
	 *
	 * @return the answer as JSON text
	 * @throws IllegalStateException    if the server is not running or has no page, or it can't be done now
	 * @throws IllegalArgumentException if there is no such set-up or the request can't be used
	 */
	String webCall(String id, String method, String path, String body);

	// ---- what servers hand over to each other ----

	/**
	 * @return what a running set-up's server has to hand over now ({@link AdminRequestProducer}); empty when it is not running or
	 *         produces no requests
	 * @throws IllegalArgumentException if there is no such set-up
	 */
	List<AdminRequest> producedAdminRequests(String id);

	/**
	 * @return the labels of the requests a running set-up's server can carry out ({@link AdminRequestConsumer}); empty when it
	 *         is not running or consumes no requests
	 * @throws IllegalArgumentException if there is no such set-up
	 */
	List<String> consumedAdminRequestLabels(String id);

	/**
	 * Give a request to a set-up's server to carry out. The server is told who is signed in ({@link #signedInAs()}).
	 *
	 * @throws IllegalStateException    if the server is not running or consumes no requests, or it can't be done now
	 * @throws IllegalArgumentException if there is no such set-up, the server does not consume the label or the request
	 *                                  can't be used
	 */
	void consumeAdminRequest(String id, String label, String details);

	// ---- ending the process ----

	/**
	 * End the process: every server it runs is stopped, then the process exits. The call returns at once; the process ends
	 * a moment after.
	 *
	 * @throws IllegalStateException if this manager does not run in a process of its own, so there is nothing to end
	 */
	void shutdown();

	// ---- which user registry the process uses ----

	/** @return the class name of the registry the process uses now */
	String getRegistryType();

	/**
	 * @return the settings of the registry in use as the process runs with them, by their full names, without any secret
	 *         (a password): what a page compares with its own to tell whether they are the same registry
	 */
	Map<String, String> getRegistryValues();

	/** @return the name of the user this call is made for, or empty when it is not known */
	String signedInAs();

	/** @return true if the user this call is made for is an administrator of the primary domain, the only kind of user who may sign in to the administration page */
	boolean isPrimaryDomainAdministrator();

	/** @return the name of the primary domain of the registry in use, or empty when it has none */
	String primaryDomain();


	/** One type of server the process has */
	final class ServerTypeInfo {
		private final String id;
		private final String label;
		private final String description;

		@ConstructorProperties({ "id", "label", "description" })
		public ServerTypeInfo(String id, String label, String description) {
			this.id = id;
			this.label = label;
			this.description = description == null ? "" : description;
		}

		/** @return the last part of the server's class name, such as {@code IrcServer} */
		public String getId() {
			return id;
		}

		public String getLabel() {
			return label;
		}

		public String getDescription() {
			return description;
		}
	}

	/** One value that can't be used, or a problem with the whole of it (the key is then empty) */
	final class ProblemInfo {
		private final String key;
		private final String message;

		@ConstructorProperties({ "key", "message" })
		public ProblemInfo(String key, String message) {
			this.key = key == null ? "" : key;
			this.message = message;
		}

		/** @return the full name of the setting, empty for a problem that is not about one */
		public String getKey() {
			return key;
		}

		public String getMessage() {
			return message;
		}
	}

	/**
	 * A setting of a type of server, or one field of a list of records, as the server describes it. Text that a
	 * setting does not have is empty, never null.
	 */
	class FieldInfo {
		private final String key;
		private final String label;
		private final String description;
		private final String type;
		private final String defaultValue;
		private final boolean required;
		private final boolean advanced;
		private final List<String> allowed;
		private final String min;
		private final String max;
		private final String unit;
		private final boolean sharable;
		private final String section;

		@ConstructorProperties({ "key", "label", "description", "type", "defaultValue", "required", "advanced", "allowed", "min", "max", "unit",
				"sharable", "section" })
		public FieldInfo(String key, String label, String description, String type, String defaultValue, boolean required,
				boolean advanced, List<String> allowed, String min, String max, String unit, boolean sharable, String section) {
			this.key = key;
			this.label = label == null ? "" : label;
			this.description = description == null ? "" : description;
			this.type = type;
			this.defaultValue = defaultValue == null ? "" : defaultValue;
			this.required = required;
			this.advanced = advanced;
			this.allowed = allowed == null ? List.of() : List.copyOf(allowed);
			this.min = min == null ? "" : min;
			this.max = max == null ? "" : max;
			this.unit = unit == null ? "" : unit;
			this.sharable = sharable;
			this.section = section == null ? "" : section;
		}

		/** @return for a setting its full name (such as {@code parley.irc.port}); for a field of a record its own name */
		public String getKey() {
			return key;
		}

		public String getLabel() {
			return label;
		}

		public String getDescription() {
			return description;
		}

		/** @return the kind of value, lower case: whole_number, true_false, time_span, choice, file_path, secret, list, text or records */
		public String getType() {
			return type;
		}

		public String getDefaultValue() {
			return defaultValue;
		}

		public boolean isRequired() {
			return required;
		}

		public boolean isAdvanced() {
			return advanced;
		}

		/** @return the words a choice allows, empty for any other kind */
		public List<String> getAllowed() {
			return allowed;
		}

		public String getMin() {
			return min;
		}

		public String getMax() {
			return max;
		}

		/** @return for a time span the unit its numbers are in, such as {@code milliseconds}, else empty */
		public String getUnit() {
			return unit;
		}

		/** @return false when the setting holds one value for each server (a port), so a group of servers can't share it */
		public boolean isSharable() {
			return sharable;
		}

		/** @return the group of settings it belongs to, which a screen shows as a heading over them; empty for none */
		public String getSection() {
			return section;
		}
	}

	/** A setting of a type of server; a list of records also has the fields of one record */
	final class SettingInfo extends FieldInfo {
		private final String name;
		private final List<FieldInfo> fields;
		private final String suggestedValue;

		@ConstructorProperties({ "key", "name", "label", "description", "type", "defaultValue", "required", "advanced", "allowed", "min",
				"max", "unit", "fields", "sharable", "section", "suggestedValue" })
		public SettingInfo(String key, String name, String label, String description, String type, String defaultValue,
				boolean required, boolean advanced, List<String> allowed, String min, String max, String unit, List<FieldInfo> fields,
				boolean sharable, String section, String suggestedValue) {
			super(key, label, description, type, defaultValue, required, advanced, allowed, min, max, unit, sharable, section);
			this.name = name;
			this.fields = fields == null ? List.of() : List.copyOf(fields);
			this.suggestedValue = suggestedValue == null ? "" : suggestedValue;
		}

		/** A setting with no suggested value */
		public SettingInfo(String key, String name, String label, String description, String type, String defaultValue,
				boolean required, boolean advanced, List<String> allowed, String min, String max, String unit, List<FieldInfo> fields,
				boolean sharable, String section) {
			this(key, name, label, description, type, defaultValue, required, advanced, allowed, min, max, unit, fields, sharable,
					section, "");
		}

		/** @return what an installer fills in at first set-up, or empty; it is not the default */
		public String getSuggestedValue() {
			return suggestedValue;
		}

		/** @return the setting's key without the server's prefix, which is what a group of servers shares it as (such as {@code port}) */
		public String getName() {
			return name;
		}

		/** @return the fields of one record when the type is records, else empty */
		public List<FieldInfo> getFields() {
			return fields;
		}
	}

	/** One set-up as the process has it now */
	final class SetupInfo {
		private final String id;
		private final String serverType;
		private final String name;
		private final boolean on;
		private final String state;
		private final String error;
		private final long started;
		private final int connections;
		private final boolean restartNeeded;
		private final List<ListenerInfo> listeners;

		private final String vmName;

		@ConstructorProperties({ "id", "serverType", "name", "on", "state", "error", "started", "connections", "restartNeeded", "listeners",
				"vmName" })
		public SetupInfo(String id, String serverType, String name, boolean on, String state, String error, long started,
				int connections, boolean restartNeeded, List<ListenerInfo> listeners, String vmName) {
			this.vmName = vmName == null ? "" : vmName;
			this.id = id;
			this.serverType = serverType;
			this.name = name;
			this.on = on;
			this.state = state;
			this.error = error == null ? "" : error;
			this.started = started;
			this.connections = connections;
			this.restartNeeded = restartNeeded;
			this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
		}

		public String getId() {
			return id;
		}

		/** @return the VM name it is to run under, empty for the manager's own Java virtual machine */
		public String getVmName() {
			return vmName;
		}

		/** @return the id of its type of server */
		public String getServerType() {
			return serverType;
		}

		public String getName() {
			return name;
		}

		/** @return true if it is turned on (starts with the process), false if off */
		public boolean isOn() {
			return on;
		}

		/** @return RUNNING; STOPPED (on, not running); OFF (off, not running); FAILED (it could not start, or stopped by itself: see the error) */
		public String getState() {
			return state;
		}

		/** @return why it is FAILED, otherwise empty */
		public String getError() {
			return error;
		}

		/** @return when it started (milliseconds since 1970), 0 if it is not running */
		public long getStarted() {
			return started;
		}

		/** @return the connections open now */
		public int getConnections() {
			return connections;
		}

		/** @return true if it is running and the settings kept now are not the ones it started with: restart it to use them */
		public boolean isRestartNeeded() {
			return restartNeeded;
		}

		/** @return each port the server listens on, empty if it is not running */
		public List<ListenerInfo> getListeners() {
			return listeners;
		}
	}

	/** What opening a key store found: the file, whether the password opened it, and the certificates in it */
	final class KeyStoreCheck {
		private final boolean found;
		private final boolean opened;
		private final String problem;
		private final List<CertificateInfo> certificates;

		@ConstructorProperties({ "found", "opened", "problem", "certificates" })
		public KeyStoreCheck(boolean found, boolean opened, String problem, List<CertificateInfo> certificates) {
			this.found = found;
			this.opened = opened;
			this.problem = problem == null ? "" : problem;
			this.certificates = certificates == null ? List.of() : List.copyOf(certificates);
		}

		/** @return true if the file is there and can be read */
		public boolean isFound() {
			return found;
		}

		/** @return true if the password opened it */
		public boolean isOpened() {
			return opened;
		}

		/** @return why it can't be used, in a sentence; empty if it can */
		public String getProblem() {
			return problem;
		}

		public List<CertificateInfo> getCertificates() {
			return certificates;
		}
	}

	/** One entry of a key store */
	final class CertificateInfo {
		private final String alias;
		private final String subject;
		private final String issuer;
		private final String notAfter;
		private final long daysLeft;
		private final boolean privateKey;

		@ConstructorProperties({ "alias", "subject", "issuer", "notAfter", "daysLeft", "privateKey" })
		public CertificateInfo(String alias, String subject, String issuer, String notAfter, long daysLeft, boolean privateKey) {
			this.alias = alias;
			this.subject = subject == null ? "" : subject;
			this.issuer = issuer == null ? "" : issuer;
			this.notAfter = notAfter == null ? "" : notAfter;
			this.daysLeft = daysLeft;
			this.privateKey = privateKey;
		}

		public String getAlias() {
			return alias;
		}

		public String getSubject() {
			return subject;
		}

		public String getIssuer() {
			return issuer;
		}

		/** @return the last day it is good for, as a date (yyyy-MM-dd); empty for an entry that is not a certificate */
		public String getNotAfter() {
			return notAfter;
		}

		/** @return days from now to the last day (negative: it has expired) */
		public long getDaysLeft() {
			return daysLeft;
		}

		/** @return true if the entry has a private key (a server needs one) */
		public boolean isPrivateKey() {
			return privateKey;
		}
	}

	/** Which Java and Java options server VMs are started with */
	final class JavaInfo {
		private final String managerJava;
		private final List<String> javaFolders;
		private final String java;
		private final String options;
		private final List<VmInfo> vms;

		private final List<FoundJava> found;

		@ConstructorProperties({ "managerJava", "javaFolders", "java", "options", "vms", "found" })
		public JavaInfo(String managerJava, List<String> javaFolders, String java, String options, List<VmInfo> vms,
				List<FoundJava> found) {
			this.found = List.copyOf(found);
			this.managerJava = managerJava;
			this.javaFolders = List.copyOf(javaFolders);
			this.java = java == null ? "" : java;
			this.options = options == null ? "" : options;
			this.vms = List.copyOf(vms);
		}

		/** @return the Java that runs the manager, which is used when none is chosen */
		public String getManagerJava() {
			return managerJava;
		}

		/** @return the Java installations in those folders, the newest first */
		public List<FoundJava> getFound() {
			return found;
		}

		/** @return the folders a Java may be chosen from */
		public List<String> getJavaFolders() {
			return javaFolders;
		}

		/** @return the Java chosen for every server VM, empty for the manager's */
		public String getJava() {
			return java;
		}

		/** @return the options every server VM shares */
		public String getOptions() {
			return options;
		}

		/** @return each VM name a set-up has or that has settings of its own */
		public List<VmInfo> getVms() {
			return vms;
		}
	}

	/** A Java installation the manager found */
	final class FoundJava {
		private final String program;
		private final String version;
		private final boolean newEnough;

		@ConstructorProperties({ "program", "version", "newEnough" })
		public FoundJava(String program, String version, boolean newEnough) {
			this.program = program;
			this.version = version;
			this.newEnough = newEnough;
		}

		/** @return the full path of its java program */
		public String getProgram() {
			return program;
		}

		/** @return the version its release file names */
		public String getVersion() {
			return version;
		}

		/** @return true if it can run Parley */
		public boolean isNewEnough() {
			return newEnough;
		}
	}

	/** One VM name */
	final class VmInfo {
		private final String name;
		private final String java;
		private final String options;
		private final List<String> command;
		private final boolean running;

		@ConstructorProperties({ "name", "java", "options", "command", "running" })
		public VmInfo(String name, String java, String options, List<String> command, boolean running) {
			this.name = name;
			this.java = java == null ? "" : java;
			this.options = options == null ? "" : options;
			this.command = List.copyOf(command);
			this.running = running;
		}

		public String getName() {
			return name;
		}

		/** @return the Java chosen for this VM name, empty for the shared choice */
		public String getJava() {
			return java;
		}

		/** @return the options added for this VM name */
		public String getOptions() {
			return options;
		}

		/** @return the command line the server VM would be started with now */
		public List<String> getCommand() {
			return command;
		}

		/** @return true if its server VM is running */
		public boolean isRunning() {
			return running;
		}
	}

	/** Whether a Java can be chosen */
	final class JavaCheckInfo {
		private final boolean ok;
		private final String message;

		@ConstructorProperties({ "ok", "message" })
		public JavaCheckInfo(boolean ok, String message) {
			this.ok = ok;
			this.message = message;
		}

		public boolean isOk() {
			return ok;
		}

		/** @return the version it says it is, or why it can't be chosen */
		public String getMessage() {
			return message;
		}
	}
}
