/**
 * <PRE>
 *
 * Copyright 1998-2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
 *
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *
 *
 *	@author Tony Bringardner
 *
 *
 */
package us.bringardner.parley.net.server;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.security.KeyStore;

import javax.net.ssl.KeyManagerFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.core.SettingsFile;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.core.util.AbstractCoreServer;
import us.bringardner.parley.core.util.Durations;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.credentials.CredentialException;
import us.bringardner.parley.files.credentials.CredentialRequest;
import us.bringardner.parley.files.credentials.Credentials;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.StoredCredential;
import us.bringardner.parley.iam.StoredCredentialType;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.UserRegistryUnavailableException;
import us.bringardner.parley.iam.credential.ProofCredential;
import us.bringardner.parley.net.sasl.ScramMechanism;

/**
 * What every Parley network server has, whatever way it serves its connections
 * ({@link ParleyServer} is the one the framework provides).
 * <p>
 * On top of {@link AbstractCoreServer} it has a start that records why it failed
 * ({@link #startAndWait(long)}, {@link #getStartupError()}), the busy message, and a
 * {@link UserRegistry} that logs users in and decides what they may do. It implements
 * {@link AbstractNetServer}, so code can hold either kind of server by that type.
 *
 * @since 2.0.0
 * @author Tony Bringardner
 */
public abstract class AbstractNetServer extends AbstractCoreServer implements Server {

	/**
	 * How long (ms) a session's goodbye ({@link us.bringardner.parley.net.IProcessor#replyClosing(CloseReason)}) may take
	 * before its connection is closed anyway.
	 * @since 2.0.0
	 */
	public static final long GOODBYE_WAIT_MS = 2000;

	/**
	 * @param port the port to listen on unless the server's {@code <prefix>.port} setting says another;
	 *             whether the server is secure comes from its {@code <prefix>.secure} setting (default false)
	 */
	public AbstractNetServer(int port) {
		super(port);
	}

	public AbstractNetServer(int port , boolean secure) {
		super(port,secure);
	}
	
	/** {@inheritDoc} Ends the server's thread without interrupting it. */
	@Override
	public boolean stop(long timeoutMillis) throws InterruptedException {
		return stop(timeoutMillis, false);
	}



	/**
	 * The JMX domain of Parley's management beans ({@code us.bringardner.parley:type=...,name=...})
	 * @since 2.0.0
	 */
	public static final String JMX_DOMAIN = "us.bringardner.parley";

	/**
	 * Property: how long a connection may send nothing before the server closes it (a duration,
	 * {@code 30m}), 0 = never; read by every server
	 * @since 2.0.0
	 */
	public static final String PROPERTY_MAX_IDLE_TIME = "maxIdleTime";

	/** Default for {@link #getMaxIdleTime()}: 24 hours */
	public static final long DEFAULT_MAX_IDLE_TIME = 1000L*60*60*24;

	/**
	 * Default for {@link #getMaxConnections()}: 1000. A server uses memory, and perhaps a thread, for each
	 * connection, so a server with no limit can be run out of
	 * threads or memory by a flood of connections. A deployer who needs more sets
	 * {@code maxConnections} (0 means no limit).
	 * @since 2.0.1
	 */
	public static final int DEFAULT_NET_MAX_CONNECTIONS = 1000;

	/**
	 * Property: the longest line (bytes, not counting the terminator) a client may send, 0 = no limit.
	 * A longer line ends the session; without a limit a client can exhaust memory by sending data
	 * with no line terminator. Read by the server for every connection that reads lines; a protocol with its own decoder gives
	 * it to that decoder ({@link #getMaxLineLength()}).
	 * @since 2.0.0
	 */
	public static final String PROPERTY_MAX_LINE_LENGTH = "maxLineLength";

	/** Default for {@link #getMaxLineLength()}: 64 KB */
	public static final int DEFAULT_MAX_LINE_LENGTH = 64*1024;

	/** Property: the settings file to read, when the server is not given one (see {@link #getSettingsFileProperty()}) */
	public static final String PROPERTY_CONFIG_FILE = "configFile";
	/**
	 * Property: where the server keeps its data, the DataStore: a {@code filesource:} URL or a path on the
	 * default file system (see {@link #getDataStore()}). Every server describes it ({@link #dataStoreDescriptor()}), like any
	 * other setting, so an application can show and set it; a server that keeps no data in it starts without one.
	 * @since 2.0.0
	 */
	public static final String PROPERTY_DATA_STORE = "dataStore";

	/**
	 * Property: how the servers that use this server's store are let in ({@code off}, {@code host} or {@code cluster}), see
	 * {@link #getStoreSharing()}.
	 * @since 2.0.0
	 */
	public static final String PROPERTY_SHARED_STORE = "sharedStore";

	/**
	 * Property: this server's id among the servers that share its store, see {@link #getServerId()}.
	 * @since 2.0.0
	 */
	public static final String PROPERTY_SERVER_ID = "serverId";

	/**
	 * Property: failed logins from one client address, within {@link #PROPERTY_LOGIN_BAN_WINDOW}, that ban the
	 * address for {@link #PROPERTY_LOGIN_BAN_TIME}; 0 = never ban. The failures of every connection of the
	 * address are counted together ({@link LoginBans}); {@code maxLoginAttempts} counts one connection's.
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LOGIN_BAN_FAILURES = "loginBanFailures";

	/** Default for {@link #getLoginBanFailures()}: 10 */
	public static final int DEFAULT_LOGIN_BAN_FAILURES = 10;

	/**
	 * Property: how long a failed login counts towards a ban (a duration, {@code 10m}).
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LOGIN_BAN_WINDOW = "loginBanWindow";

	/** Default for {@link #getLoginBanWindow()}: 10 minutes */
	public static final long DEFAULT_LOGIN_BAN_WINDOW = 10L*60*1000;

	/**
	 * Property: how long a banned address is refused (a duration, {@code 15m}).
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LOGIN_BAN_TIME = "loginBanTime";

	/** Default for {@link #getLoginBanTime()}: 15 minutes */
	public static final long DEFAULT_LOGIN_BAN_TIME = 15L*60*1000;

	/**
	 * Property: true to log the bans without refusing the connections of a banned address, to try
	 * the limits on live traffic first.
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LOGIN_BAN_LOG_ONLY = "loginBanLogOnly";

	/**
	 * Property: true (the default) when every session must log in, so the login time limit
	 * ({@code loginTimeLimit}) applies to it; false for a protocol that can be used without logging in.
	 * @since 2.0.1
	 */
	public static final String PROPERTY_LOGIN_REQUIRED = "loginRequired";

	// Why the last start() failed (null if it started or is still starting)
	protected volatile Throwable startupError;

	// null until set, or until read from the maxIdleTime property the first time it's needed
	private volatile Long maxIdleTime;

	// null until set, or until read from the maxLineLength property the first time it's needed
	private volatile Integer maxLineLength;

	/** The DataStore: given by code, or made from {@link #dataStoreText} when the server prepares to start */
	private volatile us.bringardner.parley.files.FileSource dataStore;
	/** True when the application gave the DataStore ({@link #setDataStore}): the settings never replace it */
	private volatile boolean dataStoreGiven;
	/** The location set by {@link #setDataStoreLocation}, or null: the property is read instead */
	private volatile String dataStoreText;
	/** The text the DataStore was made from, so the same text doesn't make it again */
	private volatile String dataStoreMadeFrom;
	/** Why the DataStore couldn't be made, or null */
	private volatile String dataStoreError;

	/** Given by the application ({@link #setStoreSharing}), or null: the setting is read */
	private volatile us.bringardner.parley.net.lock.Sharing storeSharing;
	/** Given by the application ({@link #setServerId}), or null: the setting is read */
	private volatile String serverId;

	// null until set, or until read from the login ban properties the first time they're needed
	private volatile Integer loginBanFailures;
	private volatile Long loginBanWindow;
	private volatile Long loginBanTime;
	private volatile Boolean loginBanLogOnly;

	// null until set, or until read from the loginRequired property the first time it's needed
	private volatile Boolean loginRequired;

	/** The failed logins of the client addresses, across their connections */
	private final LoginBans loginBans = new LoginBans();

	private volatile String serverBusyMessage;

	private volatile UserRegistry userRegistry;

	/** Given by {@link #setUserRegistryClassName}, or null: the setting is read */
	private volatile String userRegistryClassName;

	/**
	 * True once the provider setting has been looked at and named no registry, so every
	 * command doesn't take the server lock, look the setting up again and log
	 * "No user registry defined". Cleared by setUserRegistry.
	 */
	private volatile boolean noUserRegistry;

	/** True when userRegistry was made here from the provider setting: it is closed when the server stops */
	private volatile boolean ownsUserRegistry;

	/**
	 * @return time (ms) without reads or writes before a connection is idle, 0 = never: the value
	 * set, else the {@value #PROPERTY_MAX_IDLE_TIME} property (a duration, {@code 30m}), else
	 * {@link #DEFAULT_MAX_IDLE_TIME} (24 hours)
	 */
	public long getMaxIdleTime() {
		Long ret = maxIdleTime;
		if( ret == null ) {
			ret = Math.max(0, getDuration(propertyName(PROPERTY_MAX_IDLE_TIME), getDefaultMaxIdleTime()));
			maxIdleTime = ret;
		}
		return ret;
	}

	// ------------------------------------------------------------------ the DataStore

	/**
	 * The DataStore: where this server keeps its data, a directory on any file system. What is inside it,
	 * and how it is arranged, is the server's own business. The application gives it with
	 * {@link #setDataStore(us.bringardner.parley.files.FileSource)}, or the server makes it from the
	 * {@value #PROPERTY_DATA_STORE} setting when it prepares to start ({@link #prepareToStart()}).
	 * <p>
	 * Before that a server can't count on a DataStore: this is only what code gave it. This class makes
	 * it but doesn't require it, because not every server keeps data. A server that needs one checks it
	 * ({@link #getDataStoreError()} says why it couldn't be made).
	 *
	 * @return the DataStore, or null if there is none (yet)
	 * @since 2.0.0
	 */
	public us.bringardner.parley.files.FileSource getDataStore() {
		return dataStore;
	}

	/**
	 * Use this directory as the DataStore, in place of the setting. The server keeps it as it is: the
	 * settings never replace it. Several servers can be given the same one.
	 *
	 * @param store the DataStore, or null to go back to the setting
	 * @since 2.0.0
	 */
	public void setDataStore(us.bringardner.parley.files.FileSource store) {
		synchronized (this) {
			this.dataStore = store;
			this.dataStoreGiven = store != null;
			this.dataStoreMadeFrom = null;
			this.dataStoreError = null;
		}
	}

	/**
	 * Name the DataStore with text, as the {@value #PROPERTY_DATA_STORE} setting does: a {@code filesource:}
	 * URL or a path on the default file system. It becomes a FileSource when the server prepares to start;
	 * the same text again changes nothing.
	 *
	 * @param location the URL or path, or null to read the setting
	 * @since 2.0.0
	 */
	public void setDataStoreLocation(String location) {
		this.dataStoreText = location == null || location.trim().isEmpty() ? null : location.trim();
	}

	/**
	 * @return where the DataStore is, as text that is safe to show (a URL without its query, where connection
	 * settings and secrets would be), or null if there is none
	 * @since 2.0.0
	 */
	public String getDataStoreLocation() {
		us.bringardner.parley.files.FileSource store = dataStore;
		if( store != null ) {
			return us.bringardner.parley.files.FileSourceFactory.safe(store.getAbsolutePath());
		}
		String text = dataStoreText;
		if( text == null ) {
			text = getInheritedProperty(PROPERTY_DATA_STORE);
		}
		return text == null || text.trim().isEmpty() ? null : us.bringardner.parley.files.FileSourceFactory.safe(text.trim());
	}

	/**
	 * @return why the DataStore named by the setting couldn't be made when the server prepared to start
	 * (the message never holds a URL's query), or null
	 * @since 2.0.0
	 */
	public String getDataStoreError() {
		return dataStoreError;
	}

	/**
	 * A place a server keeps something, named by a setting, for a server to call once its DataStore is made
	 * ({@link #prepareToStart()} has run): a {@code filesource:} URL names its own file system and is used as it is; any
	 * other text is a path inside the DataStore ({@code /pub} and {@code pub} are both its folder {@code pub}); with no
	 * DataStore it is a path on the default file system.
	 *
	 * @param text the URL or path
	 * @return the place, not yet made if it doesn't exist
	 * @throws IOException if the file system can't be reached
	 * @since 2.0.0
	 */
	protected us.bringardner.parley.files.FileSource resolveInDataStore(String text) throws IOException {
		String t = text.trim();
		if( us.bringardner.parley.files.FileSourceFactory.isUrl(t) ) {
			return us.bringardner.parley.files.FileSource.of(t);
		}
		us.bringardner.parley.files.FileSource store = dataStore;
		if( store == null ) {
			return us.bringardner.parley.files.FileSourceFactory.getDefaultFactory().createFileSource(t);
		}
		String rel = t.replace('\\', '/');
		while( rel.startsWith("/") ) {
			rel = rel.substring(1);
		}
		return rel.isEmpty() ? store : store.getChild(rel);
	}

	/**
	 * The short name of this kind of server, such as {@code ftp} or {@code irc}: what an administration tool pre-fills the
	 * data store with, so each kind of server has a place of its own unless the person names another. A server that doesn't say
	 * has its class name, in lower case.
	 *
	 * @return a name made of letters and digits
	 * @since 2.0.0
	 */
	public String getShortName() {
		return getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
	}

	/**
	 * The setting for the DataStore. {@link #getSettingDescriptors()} has it for every server, so a server doesn't add it.
	 * Its default is empty: that is what a server does with no value. (A server that an administration tool runs is given its
	 * {@link #getShortName() short name} to start with: the manager says so when it describes the setting.)
	 *
	 * @since 2.0.0
	 */
	protected SettingDescriptor dataStoreDescriptor() {
		return SettingDescriptor.builder(PROPERTY_DATA_STORE, SettingType.TEXT)
				.section(SettingSections.STORAGE)
				.label("Data store")
				.description("Where the server keeps its data. A server that an administration tool runs always has one, named relative to "
						+ "the administration's own data store: ftp is the folder ftp in it, and /mail/data is mail/data. Servers that name "
						+ "the same place share it. A server that runs on its own may also use a path or a filesource: URL, and with none "
						+ "has no data store.")
				.defaultValue("")
				.setter(value -> setDataStoreLocation(value))
				.getter(() -> {
					String ret = getDataStoreLocation();
					return ret == null ? "" : ret;
				})
				.build();
	}

	// ------------------------------------------------------------------ the key store (TLS)

	/** the text the key store password setting was given (a reference or the password), which is all it ever shows */
	private volatile String keyStorePasswordText = "";

	/**
	 * A key store named by a {@code filesource:} URL is read through that file system (a data store that is not a folder
	 * on this machine's disk, for one); any other name is opened as {@link SecureBaseObject#openKeyStore(String)} does.
	 */
	@Override
	protected java.io.InputStream openKeyStore(String name) throws IOException {
		if( us.bringardner.parley.files.FileSourceFactory.isUrl(name) ) {
			us.bringardner.parley.files.FileSource file = us.bringardner.parley.files.FileSource.of(name);
			if( !file.isFile() ) {
				throw new IllegalStateException("KeyStore file not found ("+us.bringardner.parley.files.FileSourceFactory.safe(name)+")");
			}
			return file.getInputStream();
		}
		return super.openKeyStore(name);
	}

	/** A server with no registry class of its own takes the one every server shares */
	@Override
	protected List<String> settingNames(String key) {
		List<String> ret = super.settingNames(key);
		if (AUTHENTICATION_PROVIDER_PROPERTY.equals(key)) {
			ret.add(UserRegistry.PROPERTY_REGISTRY);
		}
		return ret;
	}

	/**
	 * A setting of a part a deployment adds to the server, such as its own domain list or spam filter. The server
	 * can't describe those, so it looks them up by their full name: environment variable, system property,
	 * handed configuration, the server's settings file, then the class's properties files.
	 *
	 * @return the value, or null when the setting is given nowhere
	 * @since 2.0.1
	 */
	protected String addOnSetting(String name) {
		String ret = settingValue(name, getConfiguration(), fileSettings);
		return ret != null ? ret : getProperty(name);
	}

	/**
	 * The TLS settings of a server: whether its own port uses TLS, and the key store its TLS ports use (its file, its password and its type). {@link #getSettingDescriptors()}
	 * has them for every server, so a server that is described to an administration tool can be given TLS without that tool
	 * knowing anything about it. The password may be a reference to where it is kept ({@code @file:...}, {@code @keychain:...},
	 * {@code @env:...}) or, as in a properties file, the password itself; it is never shown again, only what was given.
	 *
	 * @since 2.0.1
	 */
	protected List<SettingDescriptor> keyStoreDescriptors() {
		List<SettingDescriptor> ret = new ArrayList<>();
		ret.add(SettingDescriptor.builder(PROPERTY_SECURE, SettingType.TRUE_FALSE)
				.section(SettingSections.TLS)
				.label("Use TLS")
				.description("Use TLS on the server's own port, from the first byte. It is all or nothing: a port is either TLS or plain. "
						+ "Other ports are added with their own TLS setting. TLS needs a key store.")
				.defaultValue("false")
				.setter(value -> setSecure(Boolean.parseBoolean(value.trim())))
				.getter(() -> String.valueOf(isSecure()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_KEY_STORE_NAME, SettingType.FILE_PATH)
				.section(SettingSections.TLS)
				.label("Key store")
				.description("The key store file that holds the certificate and private key the server's TLS ports use. A port with "
						+ "TLS on can't open without one. A path on the machine the server runs on, or a filesource: URL for a file in any file system.")
				.setter(this::setKeyStoreFileName)
				.getter(() -> {
					String ret1 = getKeyStoreFileName();
					return ret1 == null ? "" : ret1;
				})
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_PASS_PHRASE, SettingType.SECRET)
				.section(SettingSections.TLS)
				.label("Key store password")
				.description("Where the key store's password is kept: a reference such as @file:..., @keychain:... or @env:.... "
						+ "In a properties file the password itself is also read.")
				.setter(value -> setKeyStorePasswordFrom(value))
				.getter(() -> keyStorePasswordText)
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_KEY_STORE_TYPE, SettingType.TEXT)
				.section(SettingSections.TLS)
				.label("Key store type")
				.description("The type of the key store file, such as PKCS12 or JKS.")
				.defaultValue(KeyStore.getDefaultType())
				.advanced(true)
				.setter(this::setKeyStoreType)
				.getter(this::getKeyStoreType)
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_PROTOCOL, SettingType.TEXT)
				.section(SettingSections.TLS)
				.label("TLS protocol")
				.description("The protocol TLS connections use, such as TLS or TLSv1.3.")
				.defaultValue(PROTOCOL_TLS)
				.advanced(true)
				.setter(value -> setProtocol(value.trim()))
				.getter(this::getProtocol)
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_ALGORITHM, SettingType.TEXT)
				.section(SettingSections.TLS)
				.label("Key manager algorithm")
				.description("The algorithm that reads the keys of the key store, such as SunX509.")
				.defaultValue(KeyManagerFactory.getDefaultAlgorithm())
				.advanced(true)
				.setter(value -> setAlgorithm(value.trim()))
				.getter(this::getAlgorithm)
				.build());
		return ret;
	}

	/** Gives the key store password: the secret a reference stands for, or the text itself when it is not a reference */
	private void setKeyStorePasswordFrom(String value) {
		String text = value == null ? "" : value.trim();
		if (text.isEmpty()) {
			keyStorePasswordText = "";
			setKeyStorePassword(null);
			return;
		}
		char[] secret;
		try {
			secret = Credentials.secret(text, new CredentialRequest("server", propertyName(PROPERTY_PASS_PHRASE), null, null));
		} catch (CredentialException e) {
			throw new IllegalArgumentException("The " + propertyName(PROPERTY_PASS_PHRASE) + " setting can't be read: " + e.getMessage(), e);
		}
		try {
			setKeyStorePassword(new String(secret));
		} finally {
			Arrays.fill(secret, '\0');
		}
		keyStorePasswordText = text;
	}

	// ------------------------------------------------------------------ sharing a store

	/**
	 * Tell this server how the servers that use its store are let in. Only the application knows whether any
	 * others do, so it is the application's to say, here or with the {@value #PROPERTY_SHARED_STORE} setting.
	 * Read when the server starts.
	 *
	 * @param sharing the sharing, or null to read the setting
	 * @since 2.0.0
	 */
	public void setStoreSharing(us.bringardner.parley.net.lock.Sharing sharing) {
		this.storeSharing = sharing;
	}

	/**
	 * @return how the servers that use this server's store are let in: what the application gave, else the
	 * {@value #PROPERTY_SHARED_STORE} setting, else {@link #getDefaultStoreSharing()}
	 * @throws IllegalArgumentException if the setting isn't {@code off}, {@code host} or {@code cluster}
	 * @since 2.0.0
	 */
	public us.bringardner.parley.net.lock.Sharing getStoreSharing() {
		us.bringardner.parley.net.lock.Sharing ret = storeSharing;
		if( ret == null ) {
			String text = getInheritedProperty(PROPERTY_SHARED_STORE);
			ret = text == null || text.isBlank() ? getDefaultStoreSharing()
					: us.bringardner.parley.net.lock.Sharing.parse(text);
		}
		return ret;
	}

	/**
	 * @return what {@link #getStoreSharing()} is when the application hasn't said: {@code off}, which keeps a second
	 * server out of the store. A protocol that knows better (the mail suite shares one store on its host) overrides it.
	 * @since 2.0.0
	 */
	protected us.bringardner.parley.net.lock.Sharing getDefaultStoreSharing() {
		return us.bringardner.parley.net.lock.Sharing.OFF;
	}

	/**
	 * @return true if the application has said how the store is shared (in code or in the setting), as opposed to
	 * {@link #getStoreSharing()} being the default
	 * @since 2.0.0
	 */
	public boolean isStoreSharingTold() {
		if( storeSharing != null ) {
			return true;
		}
		String text = getInheritedProperty(PROPERTY_SHARED_STORE);
		return text != null && !text.isBlank();
	}

	/**
	 * A server that can't run safely unless it is told how its store is shared says so here, and then doesn't
	 * start until it is told ({@link #isStoreSharingTold()}). Most servers can't know that, so the default is no.
	 *
	 * @since 2.0.0
	 */
	protected boolean isStoreSharingRequired() {
		return false;
	}

	/**
	 * @param id this server's id among the servers that share its store, or null to read the setting
	 * @since 2.0.0
	 */
	public void setServerId(String id) {
		this.serverId = id;
	}

	/**
	 * @return this server's id among the servers that share its store: what the application gave, else the
	 * {@value #PROPERTY_SERVER_ID} setting, else one made of the host, this server's name and its port
	 * @since 2.0.0
	 */
	public String getServerId() {
		String ret = serverId;
		if( ret == null ) {
			ret = getProperty(propertyName(PROPERTY_SERVER_ID));
		}
		return us.bringardner.parley.net.lock.StoreLocks.serverIdOf(ret, getName(), getPort());
	}

	/**
	 * The settings for sharing a store, for a server that keeps one to add in {@link #getSettingDescriptors()}.
	 *
	 * @since 2.0.0
	 */
	protected java.util.List<SettingDescriptor> storeSharingDescriptors() {
		java.util.List<SettingDescriptor> ret = new java.util.ArrayList<>();
		ret.add(SettingDescriptor.builder(PROPERTY_SHARED_STORE, SettingType.CHOICE)
				.section(SettingSections.STORAGE)
				.label("Shared store")
				.description("How the servers that use this server's store are let in: off (this server is the only one), "
						+ "host (others on this machine) or cluster (others on any machine).")
				.defaultValue(getDefaultStoreSharing().name().toLowerCase(java.util.Locale.ROOT))
				.allowed("off", "host", "cluster")
				.advanced(true)
				.setter(value -> setStoreSharing(us.bringardner.parley.net.lock.Sharing.parse(value)))
				.getter(() -> getStoreSharing().name().toLowerCase(java.util.Locale.ROOT))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_SERVER_ID, SettingType.TEXT)
				.section(SettingSections.STORAGE)
				.label("Server id")
				.description("This server's id among the servers that share its store. Empty: the host, the server's name and its port.")
				.defaultValue("")
				.advanced(true)
				.sharable(false)
				.setter(value -> setServerId(value == null || value.isBlank() ? null : value.trim()))
				.getter(() -> serverId == null ? "" : serverId)
				.build());
		return ret;
	}

	// ------------------------------------------------------------------ settings files

	/** @deprecated default settings files aren't read any more, so this does nothing for a server's start */
	@Deprecated
	protected String getSettingsFileName() {
		return null;
	}

	/** @deprecated default settings files aren't read any more, so this does nothing for a server's start */
	@Deprecated
	protected String getSharedSettingsFileName() {
		return null;
	}

	//  False for a server another program manages: see setReadDefaultSettingsFiles
	private volatile boolean readDefaultSettingsFiles = true;

	/** @deprecated default settings files aren't read any more, so this does nothing for a server's start */
	@Deprecated
	public void setReadDefaultSettingsFiles(boolean read) {
		readDefaultSettingsFiles = read;
	}

	/** @see #setReadDefaultSettingsFiles(boolean) */
	public boolean isReadDefaultSettingsFiles() {
		return readDefaultSettingsFiles;
	}

	/** @deprecated default settings files aren't read any more, so this does nothing for a server's start */
	@Deprecated
	protected String getSettingsFolder() {
		return us.bringardner.parley.plugin.PluginFolders.confDir();
	}

	/**
	 * The setting that names a settings file, which has to be there when it is set. It is
	 * read before the file is, so it comes from the system properties or an earlier file.
	 */
	protected String getSettingsFileProperty() {
		return propertyName(PROPERTY_CONFIG_FILE);
	}

	/**
	 * Called when the server starts, after its settings file was looked for and before the settings
	 * are checked. A server that took values from its settings when it was made takes them again when
	 * a file was read (and not otherwise: what was set in code since it was made stays).
	 *
	 * @param fromFile true if a settings file was read
	 * @throws IOException if a setting names something that can't be used
	 */
	protected void settingsRead(boolean fromFile) throws IOException {
	}

	/** true once a settings file has been read ({@link #loadSettings}) */
	private volatile boolean settingsFileWasRead;
	/** what the last {@link #loadSettings} read from the settings file, for the user registry */
	private volatile Properties fileSettings = new Properties();

	/** Calls {@link #settingsRead}, at every start */
	@Override
	protected void prepareSettings(List<String> problems) {
		try {
			settingsRead(settingsFileWasRead);
		} catch(IOException | RuntimeException e) {
			problems.add(e.getMessage());
		}
	}

	/**
	 * The values of the file {@code configFile} names ({@link #getSettingsFileProperty()}), and of the files it
	 * includes. A server that isn't given one reads no file: there is no default file. Servers that share settings
	 * include one file from each of theirs ({@code parley.include}). A name in the file that no Parley module here
	 * reads (a misspelling) is warned about on System.err.
	 * <p>
	 * The values are also added to the settings every object sees, for the objects that don't yet get theirs from
	 * the server.
	 */
	@Override
	protected Properties gatherFileSettings(List<String> problems) {
		Properties ret = new Properties();
		String named = settingValue(getSettingsFileProperty(), getConfiguration(), new Properties());
		named = named == null ? "" : named.trim();
		try {
			if( !named.isEmpty() ) {
				SettingsFile found = readSettingsFile(named);
				java.util.Map<String, java.util.Set<String>> sources = new java.util.LinkedHashMap<>();
				for (String name : found.getProperties().stringPropertyNames()) {
					// (an included file is named too)
					sources.computeIfAbsent(us.bringardner.parley.files.FileSourceFactory.safe(found.getOrigin(name)), k -> new java.util.TreeSet<>()).add(name);
				}
				us.bringardner.parley.net.server.KnownSettings.warn(getName(), sources);
				ret.putAll(found.getProperties());
				addSettings(ret);
				settingsFileWasRead = true;
				logInfo("Server "+getName()+" read its settings from "+named);
			}
		} catch(IOException | RuntimeException e) {
			problems.add("the settings file "+named+" can't be used: "+e.getMessage());
		}
		fileSettings = ret;
		return ret;
	}

	/**
	 * Makes the DataStore from the setting (after the settings files are read), and checks the settings.
	 * It doesn't insist on having one (a server that needs one says so in its own start), but a DataStore that
	 * was named and can't be opened is a problem: the server doesn't start.
	 */
	@Override
	protected Throwable prepareToStart() {
		Throwable ret = super.prepareToStart();
		if( ret == null ) {
			openDataStore();
			ret = prepareUserRegistry();
			if( ret != null ) {
				return ret;
			}
			if( dataStoreError != null ) {
				// not having a DataStore is up to each server, but one that was named and can't be opened is a
				// configuration error: the server doesn't start
				ret = new IllegalStateException(dataStoreError);
			} else if( isStoreSharingRequired() && !isStoreSharingTold() ) {
				ret = new IllegalStateException(getName()+" must be told how its store is shared (off, host or cluster): set "
						+propertyName(PROPERTY_SHARED_STORE)+" or call setStoreSharing");
			}
		}
		return ret;
	}

	/**
	 * Makes the user registry the settings name, so a registry that is configured and can't be made stops the
	 * server with the reason. A server with no registry configured still starts.
	 */
	private Throwable prepareUserRegistry() {
		synchronized (this) {
			if( userRegistry == null ) {
				// the settings are looked at again at every start
				noUserRegistry = false;
			}
		}
		try {
			getUserRegistry();
			return null;
		} catch (IllegalStateException e) {
			return e;
		}
	}

	private synchronized void openDataStore() {
		if( dataStoreGiven ) {
			return;
		}
		String text = dataStoreText;
		if( text == null ) {
			text = getInheritedProperty(PROPERTY_DATA_STORE);
		}
		if( text == null || text.trim().isEmpty() ) {
			dataStore = null;
			dataStoreMadeFrom = null;
			dataStoreError = null;
			return;
		}
		text = text.trim();
		if( dataStore != null && text.equals(dataStoreMadeFrom) ) {
			return;
		}
		try {
			dataStore = us.bringardner.parley.files.FileSource.of(text);
			dataStoreMadeFrom = text;
			dataStoreError = null;
		} catch(IOException | RuntimeException e) {
			dataStore = null;
			dataStoreMadeFrom = null;
			String safe = us.bringardner.parley.files.FileSourceFactory.safe(text);
			String why = e.getMessage() == null ? e.toString() : e.getMessage();
			// a file system's message may repeat the URL, and its query holds the connection settings
			why = why.replace(text, safe);
			dataStoreError = "Can't open the data store "+safe+" ("+propertyName(PROPERTY_DATA_STORE)+"): "+why;
			logError(dataStoreError);
		}
	}

	/**
	 * @return the idle time (ms) of a server whose {@value #PROPERTY_MAX_IDLE_TIME} is not set, shown as the
	 * setting's default: {@link #DEFAULT_MAX_IDLE_TIME} unless the protocol has its own (POP3's is 10 minutes,
	 * IMAP's 30)
	 * @since 2.0.0
	 */
	protected long getDefaultMaxIdleTime() {
		return DEFAULT_MAX_IDLE_TIME;
	}

	/** @param milliSeconds see {@link #getMaxIdleTime()}, in place of the property; 0 = never */
	public void setMaxIdleTime(long milliSeconds) {
		this.maxIdleTime = milliSeconds;
	}

	/**
	 * @return the longest line (bytes) a client may send, 0 = no limit: the value set, else the
	 * {@value #PROPERTY_MAX_LINE_LENGTH} property, else {@link #DEFAULT_MAX_LINE_LENGTH} (64 KB)
	 */
	public int getMaxLineLength() {
		Integer ret = maxLineLength;
		if( ret == null ) {
			ret = Math.max(0, getIntProperty(propertyName(PROPERTY_MAX_LINE_LENGTH), DEFAULT_MAX_LINE_LENGTH));
			maxLineLength = ret;
		}
		return ret;
	}

	/** @param max see {@link #getMaxLineLength()}, in place of the property; 0 = no limit */
	public void setMaxLineLength(int max) {
		this.maxLineLength = Math.max(0, max);
	}

	/**
	 * @return the ports this server accepts connections on, empty if it doesn't say (a server with one port that
	 *  doesn't report it). A server that can listen on several ports overrides this.
	 * @since 2.0.1
	 */
	public java.util.List<ListenerInfo> getListenerInfo() {
		return java.util.Collections.emptyList();
	}

	/** The outcome of {@link #admit(InetAddress, Object)} */
	protected enum Admission {
		/** the client's address is banned for too many failed logins: send {@link #busyReply()}, then close */
		BANNED,
		/** a place is reserved: give it back with {@link #releaseConnection(InetAddress)} */
		ADMITTED,
		/** the client's address is not in the allowed clients: close without a word */
		NOT_ALLOWED,
		/** the server or the client address has the most connections it may have: send {@link #busyReply()}, then close */
		BUSY
	}

	/**
	 * @return {@value #DEFAULT_NET_MAX_CONNECTIONS}: a server of this framework has a limit unless
	 * the deployer sets {@code maxConnections} to 0
	 * @since 2.0.1
	 */
	@Override
	protected int getDefaultMaxConnections() {
		return DEFAULT_NET_MAX_CONNECTIONS;
	}

	/**
	 * Decide whether a new connection may be served, logging why not. Shared by the servers
	 * that accept on a Socket and on a channel.
	 *
	 * @param client the client's address, null if unknown
	 * @param remote what to call the client in the log
	 */
	protected Admission admit(InetAddress client, Object remote) {
		if( !isClientAllowed(client) ) {
			logInfo("Refusing connection from "+client+": not in "+PROPERTY_ALLOWED_CLIENTS);
			return Admission.NOT_ALLOWED;
		}
		long banned = loginBans.bannedFor(client);
		if( banned > 0 ) {
			boolean logOnly = isLoginBanLogOnly();
			logInfo((logOnly ? "Would refuse" : "Refusing")+" connection from "+remote+": banned for "+Durations.format(banned)
					+" more, too many failed logins");
			if( !logOnly ) {
				return Admission.BANNED;
			}
		}
		if( !tryAcquireConnection(client) ) {
			logInfo("Rejecting connection from "+remote+", "+getActiveConnections()+" clients active (max="+getMaxConnections()
					+"), "+getClientConnections(client)+" from this address (max="+getMaxConnectionsPerClient()+")");
			return Admission.BUSY;
		}
		return Admission.ADMITTED;
	}

	/**
	 * A login from a client was answered. A refusal counts towards a ban of the client's address, a good
	 * login starts its count again; an answer that says nothing about the password (UNSUPPORTED,
	 * UNAVAILABLE) changes nothing. Called by both kinds of server for every login, with the address
	 * of the connection.
	 *
	 * @param client the client's address, null if unknown
	 * @since 2.0.1
	 */
	public void recordLogin(InetAddress client, AuthenticationResult result) {
		if( client == null || result == null ) {
			return;
		}
		AuthenticationResult.Status status = result.getStatus();
		if( status == AuthenticationResult.Status.AUTHENTICATED ) {
			loginBans.recordSuccess(client);
		} else if( status == AuthenticationResult.Status.REFUSED ) {
			if( loginBans.recordFailure(client, getLoginBanFailures(), getLoginBanWindow(), getLoginBanTime()) ) {
				logWarn((isLoginBanLogOnly() ? "Would ban " : "Banned ")+client.getHostAddress()+" for "+Durations.format(getLoginBanTime())
						+": "+getLoginBanFailures()+" failed logins in "+Durations.format(getLoginBanWindow()));
			}
		}
	}

	/** @return the failed logins of this server's client addresses; for tests and for a server that shows its bans */
	public LoginBans getLoginBans() {
		return loginBans;
	}

	/** @return the failed logins from one address, within the window, that ban it: the value set, else the {@value #PROPERTY_LOGIN_BAN_FAILURES} property, else 10; 0 = never */
	public int getLoginBanFailures() {
		Integer ret = loginBanFailures;
		if( ret == null ) {
			ret = Math.max(0, getIntProperty(propertyName(PROPERTY_LOGIN_BAN_FAILURES), DEFAULT_LOGIN_BAN_FAILURES));
			loginBanFailures = ret;
		}
		return ret;
	}

	public void setLoginBanFailures(int failures) {
		this.loginBanFailures = Math.max(0, failures);
	}

	/** @return how long (ms) a failed login counts towards a ban: the value set, else the {@value #PROPERTY_LOGIN_BAN_WINDOW} property, else 10 minutes */
	public long getLoginBanWindow() {
		Long ret = loginBanWindow;
		if( ret == null ) {
			ret = Math.max(0, getDuration(propertyName(PROPERTY_LOGIN_BAN_WINDOW), DEFAULT_LOGIN_BAN_WINDOW));
			loginBanWindow = ret;
		}
		return ret;
	}

	public void setLoginBanWindow(long millis) {
		this.loginBanWindow = Math.max(0, millis);
	}

	/** @return how long (ms) a banned address is refused: the value set, else the {@value #PROPERTY_LOGIN_BAN_TIME} property, else 15 minutes */
	public long getLoginBanTime() {
		Long ret = loginBanTime;
		if( ret == null ) {
			ret = Math.max(0, getDuration(propertyName(PROPERTY_LOGIN_BAN_TIME), DEFAULT_LOGIN_BAN_TIME));
			loginBanTime = ret;
		}
		return ret;
	}

	public void setLoginBanTime(long millis) {
		this.loginBanTime = Math.max(0, millis);
	}

	/** @return true when the bans are only logged: the value set, else the {@value #PROPERTY_LOGIN_BAN_LOG_ONLY} property, else false */
	public boolean isLoginBanLogOnly() {
		Boolean ret = loginBanLogOnly;
		if( ret == null ) {
			ret = getBooleanProperty(propertyName(PROPERTY_LOGIN_BAN_LOG_ONLY), false);
			loginBanLogOnly = ret;
		}
		return ret;
	}

	public void setLoginBanLogOnly(boolean logOnly) {
		this.loginBanLogOnly = logOnly;
	}

	/** @return the line (with its CRLF) to tell a refused client the server is busy, null if there is none */
	protected byte[] busyReply() {
		String msg = getServerBusyMessage();
		if( msg == null || msg.isEmpty() ) {
			return null;
		}
		return (msg+"\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
	}

	/**
	 * Clears any previous startup error, see {@link #startAndWait(long)}.
	 */
	@Override
	public synchronized void start() {
		startupError = prepareToStart();
		if( startupError == null ) {
			super.start();
		}
	}

	/**
	 * Start the server and wait until it is accepting connections.
	 * Unlike start(), a server that can't start (port in use, bad key store, 
	 * no factories...) is reported to the caller instead of only being logged.
	 * 
	 * @throws IOException with the reason if the server did not start within the timeout
	 */
	public void startAndWait(long timeoutMillis) throws IOException {
		start();
		long end = System.currentTimeMillis() + timeoutMillis;
		while( !isRunning() ) {
			Throwable error = startupError;
			if( error != null ) {
				if( error instanceof IOException ) {
					throw (IOException) error;
				}
				throw new IOException("Server "+getName()+" failed to start: "+error.getMessage(), error);
			}
			if( System.currentTimeMillis() > end ) {
				throw new IOException("Server "+getName()+" did not start within "+timeoutMillis+" ms");
			}
			try {
				Thread.sleep(10);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new InterruptedIOException("Interrupted waiting for server "+getName()+" to start");
			}
		}
	}

	/**
	 * @return why the last start() failed, or null if it started (or is still starting).
	 */
	public Throwable getStartupError() {
		return startupError;
	}

	/**
	 * @return true if every session must log in, so the loginTimeLimit applies to it: the value set
	 * ({@link #setLoginRequired(boolean)}), else the {@value #PROPERTY_LOGIN_REQUIRED} property, else true;
	 * false for a protocol that can be used without logging in. A server may override it. A server that
	 * can't say when a connection starts being used (mail from another server has no login) leaves it true
	 * and waives the limit of that one session when it does ({@link SessionState#waiveLoginTimeLimit()}).
	 */
	protected boolean isLoginRequired() {
		Boolean ret = loginRequired;
		if( ret == null ) {
			ret = getBooleanProperty(propertyName(PROPERTY_LOGIN_REQUIRED), true);
			loginRequired = ret;
		}
		return ret;
	}

	/**
	 * Turn the login requirement, and with it the login time limit, on or off for the sessions this
	 * server accepts from now on; sessions already open keep what they started with.
	 * @since 2.0.1
	 */
	public void setLoginRequired(boolean required) {
		this.loginRequired = required;
	}

	/**
	 * Optional line sent to clients rejected because {@link #getMaxConnections()} sessions are
	 * open, or their address has {@link #getMaxConnectionsPerClient()} (plain sockets only),
	 * e.g. "421 Too many connections".
	 */
	public String getServerBusyMessage() {
		return serverBusyMessage;
	}

	public void setServerBusyMessage(String serverBusyMessage) {
		this.serverBusyMessage = serverBusyMessage;
	}

	// ------------------------------------------------------------------ users

	/**
	 * Check a credential. A proof (a {@link ProofCredential}) is run here, so every protocol
	 * does it the same way:
	 * <ol>
	 * <li>the registry gives the user's stored secret (quick; no waiting on the client). For a
	 * user without one, {@link #makeUpStoredCredential} gives a made-up one so the exchange fails
	 * the same way; when it can't, the proof is refused without running;</li>
	 * <li>the proof's verifier runs, holding no lock of the registry;</li>
	 * <li>on success the registry gives the principal;</li>
	 * <li>the registry is told the outcome ({@link UserRegistry#recordOutcome}).</li>
	 * </ol>
	 * Every other credential goes to {@link UserRegistry#authenticate(Credential)}.
	 *
	 * @param credential what the client offered
	 * @return AUTHENTICATED (for a proof, the method is the stored secret's kind), REFUSED,
	 * UNSUPPORTED or UNAVAILABLE (the registry can't answer now)
	 * @throws IllegalStateException when there is no user registry ({@link #requireUserRegistry()})
	 * @since 2.0.0
	 */
	public AuthenticationResult authenticate(Credential credential) {
		UserRegistry registry = requireUserRegistry();
		try {
			if( credential instanceof ProofCredential ) {
				return checkProof(registry, (ProofCredential) credential, true);
			}
			return registry.authenticate(credential);
		} catch (UserRegistryUnavailableException e) {
			return AuthenticationResult.unavailable(e.getMessage());
		}
	}

	/**
	 * Would this credential be accepted? Like {@link #authenticate(Credential)}, but the
	 * registry isn't told the outcome of a proof. For a client that asks before it proves
	 * (SSH asks whether a public key would do).
	 *
	 * @param credential what the client offered
	 * @return what {@link #authenticate(Credential)} would answer
	 * @since 2.0.0
	 */
	public AuthenticationResult probe(Credential credential) {
		UserRegistry registry = requireUserRegistry();
		try {
			if( credential instanceof ProofCredential ) {
				return checkProof(registry, (ProofCredential) credential, false);
			}
			return registry.authenticate(credential);
		} catch (UserRegistryUnavailableException e) {
			return AuthenticationResult.unavailable(e.getMessage());
		}
	}

	/** The steps of a proof, see {@link #authenticate(Credential)}. */
	private AuthenticationResult checkProof(UserRegistry registry, ProofCredential proof, boolean record)
			throws UserRegistryUnavailableException {
		String user = proof.getUser();
		StoredCredentialType type = proof.getStoredType();
		StoredCredential stored = user == null ? null : registry.findStoredCredential(user, type);
		boolean known = stored != null;
		if( !known ) {
			stored = makeUpStoredCredential(user, type);
		}
		AuthenticationResult result;
		if( stored == null ) {
			result = AuthenticationResult.refused("no " + type + " secret for " + user);
		} else {
			boolean proven;
			try {
				proven = proof.getVerifier().verify(stored);
			} catch (IOException e) {
				proven = false;
			}
			if( !proven || !known ) {
				result = AuthenticationResult.refused(type + " proof failed for " + user);
			} else {
				// a group doesn't log in, even one a registry keeps a secret for
				ParleyPrincipal principal = registry.findUser(user);
				if( principal == null ) {
					result = AuthenticationResult.refused("no user " + user);
				} else {
					result = AuthenticationResult.authenticated(principal, type.getName());
				}
			}
		}
		if( record ) {
			registry.recordOutcome(user, result);
		}
		return result;
	}

	/**
	 * A stored secret for a user the registry has none for (an unknown user), so a proof
	 * fails the same way as for a known user with a wrong answer. It never proves anything.
	 * <p>
	 * The default makes one for SCRAM (salt the same each time for a user) and for
	 * {@link StoredCredentialType#PLAIN_TEXT}, and null for every other kind; a server that
	 * serves other proofs overrides it.
	 *
	 * @param user the user name the client gave, or null
	 * @param type the kind of secret the proof needs
	 * @return the made-up secret, or null when none can be made for this kind
	 * @since 2.0.0
	 */
	public StoredCredential makeUpStoredCredential(String user, StoredCredentialType type) {
		ScramMechanism scram = ScramMechanism.forStoredType(type);
		if( scram != null ) {
			return new StoredCredential(type, scram.madeUpCredentials(user));
		}
		if( StoredCredentialType.PLAIN_TEXT.equals(type) ) {
			return new StoredCredential(type, UUID.randomUUID().toString());
		}
		return null;
	}

	/**
	 * May the requester do something? The registry answers (rule 5); the server never compares
	 * permissions itself. A null permission (a command that names none) is DENIED. With no user registry this throws
	 * ({@link #requireUserRegistry()}).
	 *
	 * @param requester who is asking
	 * @param needed the permission needed, or null
	 * @param resource what it is about, or null for the server as a whole
	 * @return ALLOWED, DENIED or UNAVAILABLE
	 * @since 2.0.0
	 */
	public AuthorizationResult checkPermission(Requester requester, ParleyPermission needed, ProtectedResource resource) {
		if( needed == null ) {
			return AuthorizationResult.denied("no permission named");
		}
		AuthorizationResult result = requireUserRegistry().checkPermission(requester, needed, resource);
		if( result == null ) {
			return AuthorizationResult.unavailable("the user registry gave no answer");
		}
		return result;
	}

	/**
	 * The user registry, for a part of the server that needs one (logging in, checking a
	 * permission). Using such a part with no registry configured is a mistake in the
	 * configuration, not a refused login or a denied permission (rule 9).
	 *
	 * @return the registry; never null
	 * @throws IllegalStateException when no registry is set or configured, naming the setting
	 * @since 2.0.0
	 */
	public UserRegistry requireUserRegistry() {
		UserRegistry registry = getUserRegistry();
		if( registry == null ) {
			String prefix = getPropertyPrefix();
			String setting = prefix == null || prefix.isEmpty() ? AUTHENTICATION_PROVIDER_PROPERTY
					: prefix+"."+AUTHENTICATION_PROVIDER_PROPERTY;
			throw new IllegalStateException("No user registry: set "+setting
					+" (or call setUserRegistry) to log in or check permissions");
		}
		return registry;
	}

	/**
	 * The user registry: the one the application gave with {@link #setUserRegistry}, else one the server makes
	 * from its settings (see {@link #newUserRegistry()}), else null.
	 *
	 * @throws IllegalStateException when a registry is configured and can't be made
	 */
	public UserRegistry getUserRegistry() {
		if( userRegistry == null && !noUserRegistry ) {
			synchronized (this) {
				if( userRegistry == null && !noUserRegistry ) {
					String tmp = registryClassName();
					if( tmp != null ) {
						try {
							userRegistry = newUserRegistry(tmp);
							ownsUserRegistry = true;
						} catch (Exception e) {
							String message = "Fatal Error! Can't configure the user registry class='"+tmp+"' "+e;
							logError(message,e);
							// Just in case logging is turned off
							System.err.println(message);
							throw new IllegalStateException(message,e);
						}
					} else {
						// remembered and logged once
						noUserRegistry = true;
						logInfo("No user registry defined in server "+getName());
					}
				}
			}
		}

		return userRegistry;
	}

	/**
	 * The class of the user registry this server makes for itself. It doesn't replace a registry given with
	 * {@link #setUserRegistry}; one the server made from another class is closed.
	 *
	 * @param className the class name, or null or blank to read the setting
	 * @since 2.0.1
	 */
	public void setUserRegistryClassName(String className) {
		String name = className == null || className.isBlank() ? null : className.trim();
		if( !java.util.Objects.equals(name, userRegistryClassName) ) {
			userRegistryClassName = name;
			closeOwnUserRegistry();
			noUserRegistry = false;
		}
	}

	/**
	 * @return the class name given with {@link #setUserRegistryClassName}, or null
	 * @since 2.0.1
	 */
	public String getUserRegistryClassName() {
		return userRegistryClassName;
	}

	/**
	 * The class name of the registry to make: the one given with {@link #setUserRegistryClassName}, else
	 * {@code <prefix>.authenticationProvider}, else the setting every server shares,
	 * {@value UserRegistry#PROPERTY_REGISTRY}. Null when none is set.
	 */
	private String registryClassName() {
		String tmp = userRegistryClassName;
		if( tmp == null ) {
			tmp = getProperty(propertyName(AUTHENTICATION_PROVIDER_PROPERTY));
		}
		if( tmp == null || tmp.trim().isEmpty() ) {
			tmp = getProperty(UserRegistry.PROPERTY_REGISTRY);
		}
		return tmp == null || tmp.trim().isEmpty() ? null : tmp.trim();
	}

	/**
	 * Make the registry the settings name: its public no-argument constructor, then
	 * {@link UserRegistry#initialize(String)} with this server's property prefix (or
	 * {@link UserRegistry#initialize()} when the server has none), so the registry reads its own settings.
	 */
	private UserRegistry newUserRegistry(String className) throws ReflectiveOperationException, IOException {
		Class<?> registryClass = Class.forName(className);
		Object made = registryClass.getDeclaredConstructor().newInstance();
		if( !(made instanceof UserRegistry) ) {
			throw new IllegalArgumentException(className+" is not a "+UserRegistry.class.getName());
		}
		UserRegistry registry = (UserRegistry) made;
		if( registry instanceof BaseObject ) {
			giveSettings((BaseObject) registry);
		}
		String prefix = getPropertyPrefix();
		try {
			if( prefix == null || prefix.isEmpty() ) {
				registry.initialize();
			} else {
				registry.initialize(prefix);
			}
		} catch (IOException | RuntimeException e) {
			close(registry);
			throw e;
		}
		return registry;
	}

	/**
	 * Gives an object that works for this server the settings this server has: those of its settings file, and over
	 * them those handed to it ({@link #setConfiguration}). The object looks a name up in the environment and the system
	 * properties first, as the server does.
	 */
	private void giveSettings(BaseObject helper) {
		Properties own = new Properties();
		own.putAll(fileSettings);
		Properties handed = getConfiguration();
		if( handed != null ) {
			own.putAll(handed);
		}
		if( !own.isEmpty() ) {
			helper.setConfiguration(own);
		}
	}

	/**
	 * The registry is the caller's: the server doesn't close it. A registry the server made itself
	 * from the provider setting is closed here when it is replaced.
	 */
	public void setUserRegistry(UserRegistry registry) {
		UserRegistry old;
		synchronized (this) {
			old = ownsUserRegistry && userRegistry != registry ? userRegistry : null;
			// the registry the server made, given back: still the server's
			this.ownsUserRegistry = ownsUserRegistry && userRegistry == registry && registry != null;
			this.userRegistry = registry;
			// null: look at the provider setting again on the next use
			this.noUserRegistry = false;
		}
		close(old);
	}

	/**
	 * Close the registry made from the provider setting, if one was made, and forget it, so a
	 * restart makes a new one. A registry given with setUserRegistry is left alone.
	 */
	protected void closeOwnUserRegistry() {
		UserRegistry registry;
		synchronized (this) {
			registry = ownsUserRegistry ? userRegistry : null;
			if (registry != null) {
				userRegistry = null;
				ownsUserRegistry = false;
			}
		}
		close(registry);
	}

	private void close(UserRegistry registry) {
		if (registry != null) {
			try {
				registry.close();
			} catch (IOException | RuntimeException e) {
				logError("Can't close the user registry of "+getName(), e);
			}
		}
	}

	/**
	 * The settings of AbstractCoreServer and, added here, the one every server of parley-net has
	 * (the idle time): its class, {@link ParleyServer} say,
	 * adds its own after it. (A lambda such as {@code value -> setMaxIdleTime(Durations.parse(value))}
	 * is a setter: it is called with the value as text and gives it to the server.)
	 */
	@Override
	public List<SettingDescriptor> getSettingDescriptors() {
		List<SettingDescriptor> ret = super.getSettingDescriptors();
		ret.add(dataStoreDescriptor());
		ret.addAll(keyStoreDescriptors());
		ret.add(SettingDescriptor.builder(AUTHENTICATION_PROVIDER_PROPERTY, SettingType.TEXT)
				.section(SettingSections.LOGINS)
				.label("User registry class")
				.description("The class that checks logins and permissions for this server. Empty: the "
						+UserRegistry.PROPERTY_REGISTRY+" setting every server shares.")
				.defaultValue("")
				.advanced(true)
				.setter(this::setUserRegistryClassName)
				.getter(() -> userRegistryClassName == null ? "" : userRegistryClassName)
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_IDLE_TIME, SettingType.TIME_SPAN)
				.section(SettingSections.TIMEOUTS)
				.label("Idle time")
				.description("How long a connection may have no reads or writes before the server gives up on it. 0 means never.")
				.defaultValue(Durations.format(getDefaultMaxIdleTime()))
				.min(0)
				.setter(value -> setMaxIdleTime(Durations.parse(value)))
				.getter(() -> Durations.format(getMaxIdleTime()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_LINE_LENGTH, SettingType.WHOLE_NUMBER)
				.section(SettingSections.TIMEOUTS)
				.label("Longest line")
				.description("The longest line, in bytes, a client may send. A longer line ends the session. 0 means no limit, which lets a client use up the server's memory.")
				.defaultValue(String.valueOf(DEFAULT_MAX_LINE_LENGTH))
				.min(0)
				.advanced(true)
				.setter(value -> setMaxLineLength(Integer.parseInt(value.trim())))
				.getter(() -> String.valueOf(getMaxLineLength()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_REQUIRED, SettingType.TRUE_FALSE)
				.section(SettingSections.LOGINS)
				.label("Login required")
				.description("A connection must log in within the login time limit or it is closed. Turn it off for a server that is used without logging in.")
				.defaultValue("true")
				.setter(value -> setLoginRequired(Boolean.parseBoolean(value.trim())))
				.getter(() -> String.valueOf(isLoginRequired()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_BAN_FAILURES, SettingType.WHOLE_NUMBER)
				.section(SettingSections.LOGINS)
				.label("Failed logins that ban an address")
				.description("How many failed logins from one client address, over all its connections and within the ban window, ban the address. A banned address's new connections are refused for the ban time. 0 means never ban.")
				.defaultValue(String.valueOf(DEFAULT_LOGIN_BAN_FAILURES))
				.min(0)
				.setter(value -> setLoginBanFailures(Integer.parseInt(value.trim())))
				.getter(() -> String.valueOf(getLoginBanFailures()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_BAN_WINDOW, SettingType.TIME_SPAN)
				.section(SettingSections.LOGINS)
				.label("Ban window")
				.description("How long a failed login counts towards a ban.")
				.defaultValue(Durations.format(DEFAULT_LOGIN_BAN_WINDOW))
				.min(0)
				.advanced(true)
				.setter(value -> setLoginBanWindow(Durations.parse(value)))
				.getter(() -> Durations.format(getLoginBanWindow()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_BAN_TIME, SettingType.TIME_SPAN)
				.section(SettingSections.LOGINS)
				.label("Ban time")
				.description("How long a banned address is refused.")
				.defaultValue(Durations.format(DEFAULT_LOGIN_BAN_TIME))
				.min(0)
				.advanced(true)
				.setter(value -> setLoginBanTime(Durations.parse(value)))
				.getter(() -> Durations.format(getLoginBanTime()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_BAN_LOG_ONLY, SettingType.TRUE_FALSE)
				.section(SettingSections.LOGINS)
				.label("Log bans only")
				.description("Log the bans without refusing the connections of a banned address, to try the limits on live traffic first.")
				.defaultValue("false")
				.advanced(true)
				.setter(value -> setLoginBanLogOnly(Boolean.parseBoolean(value.trim())))
				.getter(() -> String.valueOf(isLoginBanLogOnly()))
				.build());
		return ret;
	}

}
