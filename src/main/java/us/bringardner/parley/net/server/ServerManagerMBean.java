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
	 * @return false while the process has no place to keep its set-ups yet (an administrator has not chosen the data store):
	 *         it runs nothing and keeps nothing on any disk, and the set-up calls are refused
	 */
	boolean isConfigured();

	/**
	 * Read where the data store is again (the administration page has just chosen or changed it), keep the set-ups there from
	 * now on, use the user registry the data store holds, if it holds one, and start what is on. Only an administrator of the
	 * primary domain may.
	 *
	 * @return false for a process that is told where its data is only as it starts (nothing was changed)
	 */
	boolean reloadStore();

	/** @return who started the process: {@code system} (a service, or a person at a prompt) or {@code admin} (the administration page) */
	String getStartedBy();

	/**
	 * @param id the id of a set-up
	 * @return the full path of the folder a set-up's data can go in: {@code <folder>/data/<id>}. Nothing is made until
	 *         the set-up starts with that path as its data store.
	 * @throws IllegalArgumentException if the id is not usable
	 */
	String dataFolder(String id);

	/** @return the types of server the process has, in the order it found them */
	List<ServerTypeInfo> serverTypes();

	/**
	 * @param serverType the id of a type of server, see {@link #serverTypes()}
	 * @return the settings that type has, in the order it lists them
	 * @throws IllegalArgumentException if the process has no such type
	 */
	List<SettingInfo> describe(String serverType);

	/**
	 * Check settings for a type of server without keeping or starting anything.
	 *
	 * @param serverType the id of a type of server
	 * @param settings the settings by full name
	 * @return one problem for each value that can't be used, empty if all can
	 * @throws IllegalArgumentException if the process has no such type
	 */
	List<ProblemInfo> check(String serverType, Map<String, String> settings);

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

	/**
	 * @return true when the process's user registry can be changed through {@link #users()}, {@link #addUser},
	 *         {@link #changePassword} and {@link #removeUser}; false for a registry that can only be read (a directory
	 *         service, say) or when the process has none that can be changed
	 */
	boolean isUsersChangeable();

	/**
	 * @return the users of the process's user registry, by name, those turned off included
	 * @throws IllegalStateException if the registry can't be changed ({@link #isUsersChangeable()}), since a page that
	 *         can't change it has no use for the list
	 */
	List<UserInfo> users();

	/**
	 * Make a user.
	 *
	 * @param name the user's name
	 * @param password the user's password; not empty
	 * @param administrator true to give the user {@value #ADMIN_PERMISSION}, which every call here needs
	 * @throws IllegalArgumentException if the name is not usable or is taken, or the password is empty
	 * @throws IllegalStateException if the registry can't be changed
	 */
	void addUser(String name, String password, boolean administrator);

	/**
	 * Give a user a new password.
	 *
	 * @throws IllegalArgumentException if there is no such user or the password is empty
	 * @throws IllegalStateException if the registry can't be changed
	 */
	void changePassword(String name, String password);

	/**
	 * Take a user away.
	 *
	 * @throws IllegalArgumentException if there is no such user, or it is the last administrator (the process could
	 *         then no longer be managed)
	 * @throws IllegalStateException if the registry can't be changed
	 */
	void removeUser(String name);

	/** One user of the process's user registry */
	final class UserInfo {
		private final String name;
		private final boolean administrator;
		private final boolean enabled;

		@ConstructorProperties({ "name", "administrator", "enabled" })
		public UserInfo(String name, boolean administrator, boolean enabled) {
			this.name = name;
			this.administrator = administrator;
			this.enabled = enabled;
		}

		public String getName() {
			return name;
		}

		/** @return true if the user holds {@value ServerManagerMBean#ADMIN_PERMISSION} (and is not turned off) */
		public boolean isAdministrator() {
			return administrator;
		}

		/** @return false if the registry has the user turned off, so they can't sign in */
		public boolean isEnabled() {
			return enabled;
		}
	}

	// ---- which user registry the process uses ----

	/**
	 * @return false while the process uses the one it made for itself on the first run (a users file in its own folder), true
	 *         once a registry was named, by the settings or by {@link #useRegistry}
	 */
	boolean isRegistryChosen();

	/** @return the class name of the registry the process uses now */
	String getRegistryType();

	/** @return the registry types there are that an application can set up (those that describe their settings), id = class name */
	List<ServerTypeInfo> registryTypes();

	/** @return what a registry type needs to be started, in the order a form shows it */
	List<SettingInfo> describeRegistry(String registryType);

	/** @return true if a registry of that type is already where the settings point; nothing is changed */
	boolean registryExists(String registryType, Map<String, String> settings);

	/**
	 * Make a registry where the settings point, with one user in it: its first administrator, who is {@code name@domain}
	 * (the domain becomes the registry's primary one), so there is someone to sign in with when it is used. Only an
	 * administrator of the primary domain may.
	 *
	 * @param admin the new registry's first administrator, name@domain
	 * @param password that administrator's password
	 * @throws IllegalArgumentException when the type can't be made here, or one is there, or the name is not name@domain
	 */
	void createRegistry(String registryType, Map<String, String> settings, String admin, String password);

	/**
	 * Use the registry the settings point to from now on, and keep the choice in the process's settings file (a secret in a
	 * file of its own that the setting refers to). The registry must exist, and the administrator named must be known to it
	 * and an administrator of its primary domain; the signed-in users of the old one are not let in afterwards unless the new
	 * one has them too. Only an administrator of the primary domain of the registry in use may.
	 *
	 * @param admin the name of an administrator of the registry to use
	 * @param password that administrator's password
	 */
	void useRegistry(String registryType, Map<String, String> settings, String admin, String password);

	/** @return the name of the user this call is made for, or empty when it is not known */
	String signedInAs();

	/** @return true if the user this call is made for is an administrator of the primary domain, the only kind who may change the registry or the data store */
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

		@ConstructorProperties({ "key", "label", "description", "type", "defaultValue", "required", "advanced", "allowed", "min", "max", "unit" })
		public FieldInfo(String key, String label, String description, String type, String defaultValue, boolean required,
				boolean advanced, List<String> allowed, String min, String max, String unit) {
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
	}

	/** A setting of a type of server; a list of records also has the fields of one record */
	final class SettingInfo extends FieldInfo {
		private final String name;
		private final List<FieldInfo> fields;

		@ConstructorProperties({ "key", "name", "label", "description", "type", "defaultValue", "required", "advanced", "allowed", "min",
				"max", "unit", "fields" })
		public SettingInfo(String key, String name, String label, String description, String type, String defaultValue,
				boolean required, boolean advanced, List<String> allowed, String min, String max, String unit, List<FieldInfo> fields) {
			super(key, label, description, type, defaultValue, required, advanced, allowed, min, max, unit);
			this.name = name;
			this.fields = fields == null ? List.of() : List.copyOf(fields);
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

		@ConstructorProperties({ "id", "serverType", "name", "on", "state", "error", "started", "connections", "restartNeeded", "listeners" })
		public SetupInfo(String id, String serverType, String name, boolean on, String state, String error, long started,
				int connections, boolean restartNeeded, List<ListenerInfo> listeners) {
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
}
