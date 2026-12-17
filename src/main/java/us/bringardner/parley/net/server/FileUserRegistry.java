package us.bringardner.parley.net.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.GroupPrincipal;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.EntityId;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.StoredCredential;
import us.bringardner.parley.iam.StoredCredentialType;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.UserRegistryUnavailableException;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.credential.ProofCredential;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.iam.permission.StandardPermissions;
import us.bringardner.parley.iam.principal.BasicParleyPrincipal;
import us.bringardner.parley.io.IoUtils;
import us.bringardner.parley.iam.ScramCredentials;
import us.bringardner.parley.net.sasl.ScramMechanism;


/**
 * A {@link UserRegistry} read from a file. Users are defined one per line:
 * <pre>
 * name , password , perm1|perm2 , key=val|key=val
 * </pre>
 * The permissions are held on the server as a whole (no resource). The parameters become the
 * principal's attributes, except two the file keeps for itself: {@code groups}, which lists the
 * user's groups separated by {@code ;} ({@code groups=sales@bringardner.us;support@bringardner.us}),
 * and {@code enabled=false}, which turns the user off. An empty password field means no password.
 * Each group name seen is a group principal; groups hold no permissions and don't nest. A group
 * with no members, or with attributes, is kept on a line of its own:
 * <pre>
 * group: sales@bringardner.us , key=val|key=val
 * </pre>
 * A domain is a principal of its own kind, kept on a line like a group's. It has no password,
 * holds no permissions and is in no group:
 * <pre>
 * domain: bringardner.us , key=val|key=val
 * </pre>
 * <p>
 * Users and groups can be changed through {@link #apply(ParleyPrincipal, PrincipalChanges)} when
 * they were read from a file (not a class path resource), by a user who holds {@code admin}
 * (see {@link #canModify}). A change rewrites the file, keeping its other lines,
 * comments, permissions and group, and every registry reading the file sees it at its next
 * check. Only users can be members, since groups don't nest here. A turned-off user can't log in,
 * holds nothing and isn't found, except by {@link #findPrincipals} and {@link #findDirectGroups}. Grants are changed the same way: this file
 * keeps grants to users about the whole server (the permissions field), not grants to groups or
 * about one resource. A user can therefore hold authority over the whole file only, never over one
 * group.
 * <p>
 * The file has no ids, so a user's id is {@code user:} followed by its name, and a group's is
 * {@code group:} followed by its name. Renaming a user or group in the file therefore makes a
 * new principal: what the old name owned or was granted elsewhere is not carried over. Names
 * are matched exactly, case included.
 * <p>
 * The password may be plain text (not recommended) or a hash created with
 * {@link #hashPassword(char[])}, e.g.
 * <pre>
 * java -cp ... us.bringardner.parley.net.server.FileUserRegistry mySecret
 * </pre>
 * which prints a value like {PBKDF2}210000:salt:hash to paste into the password field.
 * <p>
 * For SCRAM logins (SCRAM-SHA-1, SCRAM-SHA-256) a hashed password can carry SCRAM credentials
 * after it, each after a {@code ;}:
 * <pre>
 * {PBKDF2}210000:salt:hash;{SCRAM-SHA-256}4096:salt:storedKey:serverKey;{SCRAM-SHA-1}4096:...
 * </pre>
 * {@code FileUserRegistry --scram mySecret} prints such a value ({@link #hashPasswordWithScram(char[])}).
 * A plain text password serves SCRAM too (its credentials are made when first asked for).
 * When a password changes, replace the whole field: SCRAM credentials left from the old password
 * would still let the old password in with SCRAM.
 * SCRAM is offered ({@link #supports(Class, StoredCredentialType)}) only when every user in the
 * file who can log in with a password can use it, since a client that picks SCRAM can't fall back to a password for a user who can't.
 * <p>
 * APOP (RFC 1939 section 7) needs the plain text secret: {@link #findStoredCredential} gives it
 * as {@link StoredCredentialType#PLAIN_TEXT} for users whose password is plain text, and APOP is
 * offered when at least one user has one (a POP3 client can still use USER and PASS).
 * <p>
 * A user file on the file system is read again when it changes (checked at most every
 * {@value #PROP_RELOAD_INTERVAL}, default 15s), so users can be added, removed or given new
 * passwords while the server runs. If the new file can't be read, the users read before stay.
 *
 * <PRE>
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
 */
public class FileUserRegistry extends BaseObject implements UserRegistry {

	/**
	 * Setting ({@code <prefix>.file}) naming the user file: a class path resource, else a path on the
	 * default file system or a {@code filesource:} URL ({@link FileSource#of(String)}).
	 * When the prefix has none, {@link #PROPERTY_REGISTRY_FILE} is read.
	 *
	 * @since 2.0.0
	 */
	public static final String PROPERTY_FILE = "file";

	/**
	 * The setting every application shares to name the user file, read when {@code <prefix>.file} is not set:
	 * {@value}.
	 *
	 * @since 2.0.0
	 */
	public static final String PROPERTY_REGISTRY_FILE = PROPERTY_REGISTRY + "." + PROPERTY_FILE;

	public static final String HASH_PREFIX = "{PBKDF2}";
	/** Starts SCRAM-SHA-256 credentials after a hashed password, see the class comment. @since 1.1.0 */
	public static final String SCRAM_SHA_256_PREFIX = "{SCRAM-SHA-256}";
	/** Starts SCRAM-SHA-1 credentials after a hashed password, see the class comment. @since 1.1.0 */
	public static final String SCRAM_SHA_1_PREFIX = "{SCRAM-SHA-1}";
	/** The login method reported for a password login. @since 2.0.0 */
	public static final String PASSWORD_METHOD = "password";
	/** Groups in the parameters field: {@code groups=sales@bringardner.us;support@bringardner.us}. @since 2.0.0 */
	public static final String PARAMETER_GROUPS = "groups";
	/** Starts the id of a user: {@code user:} and the name. @since 2.0.0 */
	public static final String USER_ID_PREFIX = "user:";
	/** Starts the id of a group: {@code group:} and the name. @since 2.0.0 */
	public static final String GROUP_ID_PREFIX = "group:";
	/** Starts a line that keeps a group, members or not: {@code group: sales@bringardner.us}. @since 2.0.0 */
	public static final String GROUP_LINE_PREFIX = "group:";
	/** Starts the id of a domain: {@code domain:} and the name. @since 2.0.0 */
	public static final String DOMAIN_ID_PREFIX = "domain:";
	/** Starts a line that keeps a domain: {@code domain: example.com}. @since 2.0.0 */
	public static final String DOMAIN_LINE_PREFIX = "domain:";
	/** In the parameters field, {@code enabled=false} turns a user off. @since 2.0.0 */
	public static final String PARAMETER_ENABLED = "enabled";

	private static final String HASH_ALGORITHM = "PBKDF2WithHmacSHA256";
	private static final int HASH_ITERATIONS = 210000;
	private static final int HASH_BITS = 256;
	private static final int SALT_BYTES = 16;

	/*
	 * Each PBKDF2 hash takes a few hundred ms of CPU by design. Unlimited, a burst of login
	 * attempts (wrong passwords or made-up user names cost the same) uses every core and slows
	 * every transfer and session. So only a few run at once; the rest wait their turn.
	 */
	/** System property: how many password hashes may run at once (default: half the cores, at least 1) */
	public static final String PROP_MAX_CONCURRENT_HASHES = "parley.net.acl.maxConcurrentHashes";
	/** System property: how long a login waits for its turn before it fails, a duration (default 30s) */
	public static final String PROP_HASH_WAIT = "parley.net.acl.hashWait";
	public static final int DEFAULT_HASH_WAIT_MS = 30000;

	private static volatile int maxConcurrentHashes = Math.max(1, Integer.getInteger(PROP_MAX_CONCURRENT_HASHES,
			Runtime.getRuntime().availableProcessors() / 2));
	private static volatile Semaphore hashPermits = new Semaphore(maxConcurrentHashes, true);
	private static volatile long hashWaitMs = systemDuration(PROP_HASH_WAIT, DEFAULT_HASH_WAIT_MS);
	private static final AtomicInteger hashesInProgress = new AtomicInteger();

	/** A duration system property (see parley-core's Durations), or the default when it isn't set or isn't one */
	private static long systemDuration(String name, long defaultMillis) {
		String v = System.getProperty(name);
		if( v == null || v.trim().isEmpty() ) {
			return defaultMillis;
		}
		try {
			return us.bringardner.parley.core.util.Durations.parse(v);
		} catch (IllegalArgumentException e) {
			System.err.println("Invalid "+name+": "+e.getMessage()+". Using "+us.bringardner.parley.core.util.Durations.format(defaultMillis));
			return defaultMillis;
		}
	}

	/** @return how many password hashes may run at once */
	public static int getMaxConcurrentHashes() {
		return maxConcurrentHashes;
	}

	/**
	 * @param max how many password hashes may run at once (at least 1). Hashes already running
	 * or waiting finish under the old limit.
	 */
	public static synchronized void setMaxConcurrentHashes(int max) {
		if( max < 1 ) {
			throw new IllegalArgumentException("max must be at least 1");
		}
		maxConcurrentHashes = max;
		hashPermits = new Semaphore(max, true);
	}

	/** @return ms a password check waits for its turn before it fails */
	public static long getHashWaitMs() {
		return hashWaitMs;
	}

	/** @param ms ms a password check waits for its turn before it fails (the login fails) */
	public static void setHashWaitMs(long ms) {
		if( ms < 0 ) {
			throw new IllegalArgumentException("ms must be >= 0");
		}
		hashWaitMs = ms;
	}

	/** @return password hashes running right now (for monitoring and tests) */
	public static int getHashesInProgress() {
		return hashesInProgress.get();
	}

	/**
	 * @return a salted PBKDF2 hash of the password, suitable for the password field of the user file.
	 */
	public static String hashPassword(char[] password) {
		byte[] salt = new byte[SALT_BYTES];
		new SecureRandom().nextBytes(salt);
		Semaphore permits = hashPermits;
		permits.acquireUninterruptibly();
		byte[] hash;
		try {
			hash = pbkdf2(password, salt, HASH_ITERATIONS, HASH_BITS);
		} finally {
			permits.release();
		}
		Base64.Encoder enc = Base64.getEncoder();
		return HASH_PREFIX+HASH_ITERATIONS+":"+enc.encodeToString(salt)+":"+enc.encodeToString(hash);
	}

	/**
	 * @return {@link #hashPassword(char[])} followed by SCRAM-SHA-256 and SCRAM-SHA-1 credentials,
	 * for the password field of a user who may log in with SCRAM
	 * @since 1.1.0
	 */
	public static String hashPasswordWithScram(char[] password) {
		String pw = new String(password);
		return hashPassword(password)
				+";"+SCRAM_SHA_256_PREFIX+ScramMechanism.SHA_256.newCredentials(pw).format()
				+";"+SCRAM_SHA_1_PREFIX+ScramMechanism.SHA_1.newCredentials(pw).format();
	}

	/**
	 * @return true if the password matches a value created by {@link #hashPassword(char[])}.
	 */
	public static boolean verifyPassword(char[] password, String stored) {
		if( password == null || stored == null || !stored.startsWith(HASH_PREFIX)) {
			return false;
		}
		String parts[] = stored.substring(HASH_PREFIX.length()).split(":");
		if( parts.length != 3 ) {
			return false;
		}
		try {
			int iterations = Integer.parseInt(parts[0]);
			byte[] salt = Base64.getDecoder().decode(parts[1]);
			byte[] expected = Base64.getDecoder().decode(parts[2]);
			// Wait for a turn; a login that can't get one in time fails (the client can retry)
			Semaphore permits = hashPermits;
			if( !permits.tryAcquire(hashWaitMs, TimeUnit.MILLISECONDS) ) {
				return false;
			}
			byte[] actual;
			try {
				actual = pbkdf2(password, salt, iterations, expected.length*8);
			} finally {
				permits.release();
			}
			return MessageDigest.isEqual(expected, actual);
		} catch (IllegalArgumentException e) {
			return false;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	/** Caller holds a permit from hashPermits. */
	private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int bits) {
		hashesInProgress.incrementAndGet();
		try {
			KeySpec spec = new PBEKeySpec(password, salt, iterations, bits);
			return SecretKeyFactory.getInstance(HASH_ALGORITHM).generateSecret(spec).getEncoded();
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(HASH_ALGORITHM+" not available", e);
		} finally {
			hashesInProgress.decrementAndGet();
		}
	}

	/**
	 * Print the hash of each argument, for use in a user file.
	 */
	public static void main(String[] args) {
		boolean scram = args.length > 0 && args[0].equals("--scram");
		if( args.length == (scram ? 1 : 0) ) {
			System.err.println("Usage: FileUserRegistry [--scram] password [password ...]");
			return;
		}
		for (int idx = scram ? 1 : 0; idx < args.length; idx++) {
			char[] pw = args[idx].toCharArray();
			System.out.println(scram ? hashPasswordWithScram(pw) : hashPassword(pw));
		}
	}

	/** Makes the salt of SCRAM credentials for plain text passwords the same each time (this JVM). */
	private static final byte[] SALT_SECRET = new byte[32];
	static {
		new SecureRandom().nextBytes(SALT_SECRET);
	}

	private static byte[] stableSalt(String user, String hash) {
		try {
			javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
			mac.init(new javax.crypto.spec.SecretKeySpec(SALT_SECRET, "HmacSHA256"));
			return java.util.Arrays.copyOf(mac.doFinal((user+"\0"+hash).getBytes(StandardCharsets.UTF_8)), 16);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * A user read from the file, with what stays in the registry: its password, SCRAM
	 * credentials, permissions and groups.
	 */
	private static final class FileUser {

		final ParleyPrincipal principal;
		/** The password field: a {@value FileUserRegistry#HASH_PREFIX} hash or plain text */
		final String secret;
		final List<ParleyPermission> permissions;
		final Set<ParleyPrincipal> groups;
		/** False when the line says {@code enabled=false} */
		final boolean enabled;
		/** By hash name ("SHA-256"); guarded by this */
		private final Map<String, ScramCredentials> scram;

		FileUser(ParleyPrincipal principal, String secret, Map<String, ScramCredentials> scram,
				List<ParleyPermission> permissions, Set<ParleyPrincipal> groups, boolean enabled) {
			this.principal = principal;
			this.secret = secret;
			this.enabled = enabled;
			this.scram = scram;
			this.permissions = Collections.unmodifiableList(permissions);
			this.groups = Collections.unmodifiableSet(groups);
		}

		/** @return true if the password is kept in plain text (so APOP can work) */
		boolean hasPlainSecret() {
			return secret != null && !secret.startsWith(HASH_PREFIX);
		}

		/**
		 * @return the SCRAM credentials for the mechanism's hash: those from the user file, or made
		 * from a plain text password (once); null if there are none
		 */
		synchronized ScramCredentials getScramCredentials(ScramMechanism m) {
			ScramCredentials ret = scram.get(m.getHash());
			if( ret == null && hasPlainSecret() ) {
				// a salt that is the same at every load, so it doesn't tell a real user from
				// an unknown one (whose made up salt never changes)
				ret = m.deriveCredentials(secret, stableSalt(principal.getName(), m.getHash()), ScramMechanism.DEFAULT_ITERATIONS);
				scram.put(m.getHash(), ret);
			}
			return ret;
		}

		/** True if a SCRAM login with this hash can work: credentials kept, or a plain text password. */
		synchronized boolean canUseScram(ScramMechanism m) {
			return scram.containsKey(m.getHash()) || hasPlainSecret();
		}

		boolean checkPassword(char[] password) {
			if( secret == null || password == null ) {
				return false;
			}
			if( secret.startsWith(HASH_PREFIX)) {
				return verifyPassword(password, secret);
			}
			// Plain text password. Constant time compare so response time doesn't leak how much matched.
			return MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),
					new String(password).getBytes(StandardCharsets.UTF_8));
		}
	}

	/** Everything read from one file, replaced as a whole when the file is read again. */
	private static final class Users {
		final Map<String, FileUser> byName = new LinkedHashMap<String, FileUser>();
		final Map<EntityId, FileUser> byId = new HashMap<EntityId, FileUser>();
		final Map<String, ParleyPrincipal> groupsByName = new LinkedHashMap<String, ParleyPrincipal>();
		final Map<EntityId, ParleyPrincipal> groupsById = new HashMap<EntityId, ParleyPrincipal>();
		final Map<String, ParleyPrincipal> domainsByName = new LinkedHashMap<String, ParleyPrincipal>();
		final Map<EntityId, ParleyPrincipal> domainsById = new HashMap<EntityId, ParleyPrincipal>();
		boolean hashedPasswords;

		/** Keep the domain on a {@code domain:} line, with its attributes. */
		void domain(String name, Map<String, Object> attributes) {
			ParleyPrincipal ret = new BasicParleyPrincipal(EntityId.of(DOMAIN_ID_PREFIX+name), name, UserRegistry.Kind.DOMAIN, attributes);
			domainsByName.put(name, ret);
			domainsById.put(ret.getId(), ret);
		}

		/** @return the group with this name, made when it is first seen */
		ParleyPrincipal group(String name) {
			ParleyPrincipal ret = groupsByName.get(name);
			if( ret == null ) {
				ret = BasicParleyPrincipal.group(EntityId.of(GROUP_ID_PREFIX+name), name);
				groupsByName.put(name, ret);
				groupsById.put(ret.getId(), ret);
			}
			return ret;
		}

		/** Give the group (made if it hasn't been seen) its attributes from its own line. */
		void groupAttributes(String name, Map<String, Object> attributes) {
			ParleyPrincipal ret = new BasicParleyPrincipal(EntityId.of(GROUP_ID_PREFIX+name), name, true, attributes);
			groupsByName.put(name, ret);
			groupsById.put(ret.getId(), ret);
		}

		/** @return the group as it is now (with its attributes), for one a user's line named */
		ParleyPrincipal current(ParleyPrincipal group) {
			ParleyPrincipal ret = groupsById.get(group.getId());
			return ret != null ? ret : group;
		}

		void add(FileUser user) {
			byName.put(user.principal.getName(), user);
			byId.put(user.principal.getId(), user);
		}
	}

	private volatile Users users = new Users();
	/** The users parseLine fills while a file is read (then they replace users) */
	private Users loading;

	/**
	 * System property: how often the user file is checked for changes, a duration, so users added or
	 * changed while a server runs can log in without a restart; 0 never checks. Default 15s.
	 * @since 2.0.0
	 */
	public static final String PROP_RELOAD_INTERVAL = "parley.net.acl.reloadInterval";
	public static final long DEFAULT_RELOAD_INTERVAL_MS = 15_000;
	/** The user file when it was read from the file system (not a class path resource), else null */
	private volatile FileSource sourceFile;
	private volatile long sourceModified;
	private volatile long sourceLength;
	private volatile long lastCheck;
	private static volatile String dummyHash;

	/** A registry with no users, until {@link #initialize(String)} or {@link #initialize(FileSource)} reads some. */
	public FileUserRegistry() {
		super();
	}

	/**
	 * The one setting this registry needs: where its users file is ({@value #PROPERTY_REGISTRY_FILE}).
	 *
	 * @since 2.0.1
	 */
	@Override
	public List<SettingDescriptor> getSettingDescriptors() {
		return List.of(SettingDescriptor.builder(PROPERTY_REGISTRY_FILE, SettingType.TEXT)
				.label("Users file")
				.description("Where the file of users is: a path on the default file system or a filesource: URL. "
						+ "Each line is: name , password , permissions , attributes.")
				.required(true)
				.build());
	}

	/**
	 * Is there a users file where the settings say? A path that is not a file (a directory, say) is an error.
	 *
	 * @since 2.0.1
	 */
	@Override
	public boolean exists(Map<String, String> settings) throws IOException {
		FileSource file = fileOf(settings);
		if (!file.exists()) {
			return false;
		}
		if (!file.isFile()) {
			throw new IOException(file + " is not a file");
		}
		return true;
	}

	/**
	 * Make an empty users file (a comment line only) where the settings say, readable by its owner only, with the
	 * folders it needs. A file that is there is not replaced.
	 *
	 * @since 2.0.1
	 */
	@Override
	public void create(Map<String, String> settings) throws IOException {
		FileSource file = fileOf(settings);
		if (file.exists()) {
			throw new IOException(file + " is already there");
		}
		FileSource parent = file.getParentFile();
		if (parent != null && !parent.exists()) {
			parent.mkdirs();
		}
		try (OutputStream out = file.getOutputStream()) {
			out.write("# The users: name , password , permissions , attributes\n".getBytes(StandardCharsets.UTF_8));
		}
		try {
			file.setGroupReadable(false);
			file.setGroupWritable(false);
			file.setOtherReadable(false);
			file.setOtherWritable(false);
		} catch (IOException | RuntimeException e) {
			getLogger().log(System.Logger.Level.WARNING, "Can't make {0} readable by its owner only: {1}", file, e.toString());
		}
	}

	private static FileSource fileOf(Map<String, String> settings) throws IOException {
		String path = settings == null ? null : settings.get(PROPERTY_REGISTRY_FILE);
		if (path == null || path.trim().isEmpty()) {
			throw new IOException("No users file: set " + PROPERTY_REGISTRY_FILE);
		}
		return FileSource.of(path.trim());
	}

	/**
	 * Read the users from the file named by {@code <propertyPrefix>.file}, else by
	 * {@value #PROPERTY_REGISTRY_FILE}: a class path resource, or else a file ({@link FileSource#of(String)}).
	 * The file is read again whenever it changes (see {@link #PROP_RELOAD_INTERVAL}).
	 *
	 * @param propertyPrefix the prefix of this registry's settings
	 * @throws IOException if neither setting is set or the file can't be read
	 * @since 2.0.0
	 */
	@Override
	public void initialize(String propertyPrefix) throws IOException {
		setPropertyPrefix(propertyPrefix);

		String path = getProperty(propertyName(PROPERTY_FILE));
		if( path == null || path.trim().isEmpty() ) {
			path = getProperty(PROPERTY_REGISTRY_FILE);
		}
		if( path == null || path.trim().isEmpty() ) {
			throw new IOException("Can't find a user file: set "+propertyName(PROPERTY_FILE)+" or "+PROPERTY_REGISTRY_FILE);
		}
		path = path.trim();

		// first try to get file from path
		InputStream in = getClass().getResourceAsStream(path);
		if( in == null ) {
			in = getClass().getResourceAsStream("/"+path);
		}
		if( in == null ) {
			initialize(FileSource.of(path));
			return;
		}
		load(in);
	}

	/**
	 * Read the users from this file (and again whenever it changes, see {@link #PROP_RELOAD_INTERVAL}),
	 * without a property naming it.
	 *
	 * @throws IOException if the file can't be read
	 * @since 2.0.0
	 */
	public void initialize(FileSource f) throws IOException {
		FileSource file = f.getCanonicalFile();
		if(!file.exists() || !file.canRead()) {
			throw new IOException(f+" is not a valid file");
		}
		long modified = file.contentLastModified();
		long length = file.contentLength();
		load(file.getInputStream());
		sourceModified = modified;
		sourceLength = length;
		lastCheck = System.currentTimeMillis();
		sourceFile = file;
	}

	/** The file the users were read from, or null (a class path resource) */
	public FileSource getSourceFile() {
		return sourceFile;
	}

	private void load(InputStream in) throws IOException {
		try {
			String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			List<String> lines = new ArrayList<String>();
			for(String line : text.split("[\n]")) {
				lines.add(line);
			}
			load(lines);
		} finally {
			IoUtils.closeQuietly(in);
		}
	}

	/**
	 * Replace the users with those on these lines, in the user file's format. Blank lines and
	 * lines starting with # are skipped.
	 *
	 * @param lines the lines
	 * @since 2.0.0
	 */
	protected synchronized void load(List<String> lines) {
		users = parse(lines);
	}

	/** @return the users and groups on these lines, without putting them in use */
	private synchronized Users parse(List<String> lines) {
		Users read = new Users();
		Users before = loading;
		loading = read;
		try {
			for(String line : lines) {
				line = line.trim();
				if( !line.isEmpty()&& !line.startsWith("#")) {
					parseLine(line);
				}
			}
			return read;
		} finally {
			loading = before;
		}
	}

	/**
	 * Read the user file again if it changed since it was read (checked at most every
	 * {@value #PROP_RELOAD_INTERVAL}). If it can't be read, the users read before stay.
	 *
	 * @return true if the users were read again
	 * @since 2.0.0
	 */
	public boolean reloadIfChanged() {
		FileSource f = sourceFile;
		if( f == null ) {
			return false;
		}
		long now = System.currentTimeMillis();
		long interval = getDuration(PROP_RELOAD_INTERVAL, DEFAULT_RELOAD_INTERVAL_MS);
		if( interval <= 0 || now - lastCheck < interval ) {
			return false;
		}
		return reload(f, now);
	}

	/**
	 * Read the user file again now if it changed, whatever the interval (for an application that
	 * just changed it).
	 *
	 * @return true if the users were read again
	 * @since 2.0.0
	 */
	public boolean reloadNow() {
		FileSource f = sourceFile;
		return f != null && reload(f, System.currentTimeMillis());
	}

	/** Same as {@link #reloadNow()} ({@link UserRegistry#refresh()}). */
	@Override
	public boolean refresh() {
		return reloadNow();
	}

	private synchronized boolean reload(FileSource f, long now) {
		lastCheck = now;
		long modified;
		long length;
		try {
			modified = f.contentLastModified();
			length = f.contentLength();
		} catch (IOException | RuntimeException e) {
			logError("Can't check the user file "+f+"; the users read before stay", e);
			return false;
		}
		if( modified == sourceModified && length == sourceLength ) {
			return false;
		}
		try {
			try (InputStream in = f.getInputStream()) {
				load(in);
			}
			logInfo("Read the user file "+f+" again");
			return true;
		} catch (IOException | RuntimeException e) {
			logError("Can't read the user file "+f+" again; the users read before stay", e);
			return false;
		} finally {
			// don't try again until it changes again
			sourceModified = modified;
			sourceLength = length;
		}
	}

	/**
	 * Add the user on one line of the user file. While a file is read the user goes with the
	 * others read from it; otherwise it is added to the users in use (for setting a registry up).
	 *
	 * @param line {@code name , password , perm1|perm2 , key=val|key=val}, or a group's
	 *            {@code group: name}
	 */
	protected synchronized void parseLine(String line) {

		if( line.startsWith(DOMAIN_LINE_PREFIX)) {
			String fields[] = line.substring(DOMAIN_LINE_PREFIX.length()).split("[,]", -1);
			String domain = fields[0].trim();
			if( !domain.isEmpty()) {
				Map<String, Object> attributes = new LinkedHashMap<String, Object>();
				if( fields.length > 1 ) {
					for (Map.Entry<String, String> e : parameters(fields[1]).entrySet()) {
						attributes.put(e.getKey(), e.getValue());
					}
				}
				(loading != null ? loading : users).domain(domain, attributes);
			}
			return;
		}

		if( line.startsWith(GROUP_LINE_PREFIX)) {
			String fields[] = line.substring(GROUP_LINE_PREFIX.length()).split("[,]", -1);
			String group = fields[0].trim();
			if( !group.isEmpty()) {
				Map<String, Object> attributes = new LinkedHashMap<String, Object>();
				if( fields.length > 1 ) {
					for (Map.Entry<String, String> e : parameters(fields[1]).entrySet()) {
						attributes.put(e.getKey(), e.getValue());
					}
				}
				(loading != null ? loading : users).groupAttributes(group, attributes);
			}
			return;
		}

		String parts[] = line.split("[,]", -1);
		// need at least name and credentials
		if( parts.length < 3) {
			return ;
		}

		// CLean up parts
		for (int idx = 0; idx < parts.length; idx++) {
			parts[idx] = parts[idx].trim();
		}
		Users target = loading != null ? loading : users;

		String name = parts[0];
		//user1  , password   , one|two|three|four|five, key=val|key=val
		String password = parts[1];
		Map<String, ScramCredentials> scram = new HashMap<String, ScramCredentials>();
		if( password.startsWith(HASH_PREFIX)) {
			target.hashedPasswords = true;
			// a hashed password may carry SCRAM credentials: ;{SCRAM-SHA-256}...;{SCRAM-SHA-1}...
			String fields[] = password.split(";");
			password = fields[0].trim();
			for (int idx = 1; idx < fields.length; idx++) {
				String f = fields[idx].trim();
				if( f.startsWith(SCRAM_SHA_256_PREFIX)) {
					putScram(scram, ScramMechanism.SHA_256, name, f.substring(SCRAM_SHA_256_PREFIX.length()));
				} else if( f.startsWith(SCRAM_SHA_1_PREFIX)) {
					putScram(scram, ScramMechanism.SHA_1, name, f.substring(SCRAM_SHA_1_PREFIX.length()));
				} else if( !f.isEmpty()) {
					logError("Ignoring an unknown credential for "+name);
				}
			}
		}

		if( password.isEmpty()) {
			password = null; // no password: this user can't log in with one
		}

		List<ParleyPermission> permissions = new ArrayList<ParleyPermission>();
		if( !parts[2].isEmpty()) {
			for(String p1 : parts[2].split("[|]")) {
				p1 = p1.trim();
				if( !p1.isEmpty()) {
					permissions.add(new BasicParleyPermission(p1, null));
				}
			}
		}

		Map<String, Object> attributes = new LinkedHashMap<String, Object>();
		Set<ParleyPrincipal> groups = new LinkedHashSet<ParleyPrincipal>();
		boolean enabled = true;
		if( parts.length> 3 && !parts[3].isEmpty()) {
			for(String a1 : parts[3].split("[|]")) {
				String a2[] = a1.split("[=]");
				if( a2.length == 2) {
					String key = a2[0].trim();
					if( key.equals(PARAMETER_ENABLED)) {
						enabled = !"false".equalsIgnoreCase(a2[1].trim());
					} else if( key.equals(PARAMETER_GROUPS)) {
						for (String g : a2[1].split(";")) {
							g = g.trim();
							if( !g.isEmpty()) {
								groups.add(target.group(g));
							}
						}
					} else {
						attributes.put(key, a2[1].trim());
					}
				}
			}
		}

		ParleyPrincipal principal = new BasicParleyPrincipal(EntityId.of(USER_ID_PREFIX+name), name, false, attributes);
		target.add(new FileUser(principal, password, scram, permissions, groups, enabled));
	}

	private void putScram(Map<String, ScramCredentials> scram, ScramMechanism m, String user, String text) {
		ScramCredentials credentials = ScramCredentials.parse(text);
		if( credentials == null ) {
			logError("Ignoring malformed SCRAM credentials for "+user);
		} else {
			scram.put(m.getHash(), credentials);
		}
	}

	/** @return the user with this name, turned on, after reading the file again if it changed */
	private FileUser user(String name) {
		reloadIfChanged();
		FileUser ret = name == null ? null : users.byName.get(name);
		return ret != null && ret.enabled ? ret : null;
	}

	// ------------------------------------------------------------------ UserRegistry

	/**
	 * Passwords always. SCRAM proofs when every user who can log in with a password can use them
	 * (and there is at least one). Plain text secrets (APOP) when at least one user has a plain text password.
	 */
	@Override
	public boolean supports(Class<? extends Credential> kind, StoredCredentialType stored) {
		reloadIfChanged();
		if( kind == PasswordCredential.class ) {
			return stored == null;
		}
		if( kind != ProofCredential.class || stored == null ) {
			return false;
		}
		Users u = users;
		ScramMechanism m = ScramMechanism.forStoredType(stored);
		if( m != null ) {
			// every user who can log in with a password; one with none, or turned off, can't log in anyway
			boolean any = false;
			for (FileUser user : u.byName.values()) {
				if( user.secret == null || !user.enabled ) {
					continue;
				}
				any = true;
				if( !user.canUseScram(m) ) {
					return false;
				}
			}
			return any;
		}
		if( StoredCredentialType.PLAIN_TEXT.equals(stored) ) {
			for (FileUser user : u.byName.values()) {
				if( user.enabled && user.hasPlainSecret() ) {
					return true;
				}
			}
		}
		return false;
	}

	/** Passwords only. An unknown user takes as long to refuse as a known one. */
	@Override
	public AuthenticationResult authenticate(Credential credential) {
		if( !(credential instanceof PasswordCredential) ) {
			return AuthenticationResult.unsupported("FileUserRegistry checks passwords only");
		}
		PasswordCredential passwordCredential = (PasswordCredential) credential;
		char[] password = passwordCredential.getPassword();
		try {
			FileUser user = user(passwordCredential.getUser());
			if( user == null ) {
				authenticateUnknownUser(password);
				return AuthenticationResult.refused("no user "+passwordCredential.getUser());
			}
			if( !user.checkPassword(password) ) {
				return AuthenticationResult.refused("wrong password for "+user.principal.getName());
			}
			return AuthenticationResult.authenticated(user.principal, PASSWORD_METHOD);
		} finally {
			java.util.Arrays.fill(password, '\0');
		}
	}

	/** The same work as checking a hashed password, so the response time doesn't tell which users exist. */
	private void authenticateUnknownUser(char[] password) {
		// Plain text compares take no measurable time, only hashed passwords need matching work.
		if( users.hashedPasswords ) {
			String hash = dummyHash;
			if( hash == null ) {
				hash = dummyHash = hashPassword("not a real password".toCharArray());
			}
			verifyPassword(password == null ? new char[0] : password, hash);
		}
	}

	/**
	 * SCRAM credentials ({@link ScramCredentials}) for the SCRAM kinds, and the password itself
	 * (a String) for {@link StoredCredentialType#PLAIN_TEXT} when it is kept in plain text.
	 */
	@Override
	public StoredCredential findStoredCredential(String name, StoredCredentialType type) {
		FileUser user = user(name);
		if( user == null || type == null ) {
			return null;
		}
		ScramMechanism m = ScramMechanism.forStoredType(type);
		if( m != null ) {
			ScramCredentials credentials = user.getScramCredentials(m);
			return credentials == null ? null : new StoredCredential(type, credentials);
		}
		if( StoredCredentialType.PLAIN_TEXT.equals(type) && user.hasPlainSecret() ) {
			return new StoredCredential(type, user.secret);
		}
		return null;
	}

	/** A user with this name, else a group with this name, else null. */
	@Override
	public ParleyPrincipal findPrincipal(String name) {
		FileUser user = user(name);
		if( user != null ) {
			return user.principal;
		}
		ParleyPrincipal group = name == null ? null : users.groupsByName.get(name);
		return group != null || name == null ? group : users.domainsByName.get(name);
	}

	/** A turned-off user isn't found. */
	@Override
	public ParleyPrincipal findPrincipal(EntityId id) {
		reloadIfChanged();
		Users u = users;
		FileUser user = u.byId.get(id);
		if( user != null ) {
			return user.enabled ? user.principal : null;
		}
		ParleyPrincipal group = u.groupsById.get(id);
		return group != null ? group : u.domainsById.get(id);
	}

	/** Every domain on a {@code domain:} line, in the file's order. */
	@Override
	public Set<ParleyPrincipal> findDomains() {
		reloadIfChanged();
		return new LinkedHashSet<ParleyPrincipal>(users.domainsByName.values());
	}

	/**
	 * Users and groups whose line has the attribute (a parameter such as {@code uid=1000}),
	 * found in what the file holds, in the file's order; turned-off users aren't listed.
	 */
	@Override
	public Set<ParleyPrincipal> findByAttribute(String name, Object value) {
		reloadIfChanged();
		Users u = users;
		Set<ParleyPrincipal> ret = new LinkedHashSet<ParleyPrincipal>();
		for (FileUser user : u.byName.values()) {
			if( user.enabled && user.principal.hasAttribute(name, value) ) {
				ret.add(user.principal);
			}
		}
		for (ParleyPrincipal group : u.groupsByName.values()) {
			if( group.hasAttribute(name, value) ) {
				ret.add(group);
			}
		}
		return ret;
	}

	/**
	 * Allowed when the logged-in user's line lists a permission that covers the one needed
	 * ({@link ParleyPermission#implies}). The permissions in the file are on the server as a
	 * whole, and a permission held on the server as a whole holds on every resource, so a check
	 * about a resource is answered from them too; groups grant nothing, and nobody logged in
	 * holds nothing.
	 */
	@Override
	public AuthorizationResult checkPermission(Requester requester, ParleyPermission needed,
			ProtectedResource resource) {
		ParleyPrincipal principal = requester.getPrincipal();
		if( principal == null ) {
			return AuthorizationResult.denied("nobody logged in");
		}
		// What the file holds is about the whole server, so compare it with the server-wide form of what is needed
		ParleyPermission serverWide = needed.getResourceId() == null ? needed
				: new BasicParleyPermission(needed.getName(), null);
		for (ParleyPermission permission : findPermissions(requester, principal, resource)) {
			if( permission.implies(serverWide) ) {
				return AuthorizationResult.allowed(principal.getName()+" holds "+permission);
			}
		}
		return AuthorizationResult.denied(principal.getName()+" holds nothing that covers "+needed);
	}

	/** The groups the user's line names, in order; groups don't nest, so a group is in none. */
	@Override
	public Set<ParleyPrincipal> findGroups(ParleyPrincipal principal) {
		reloadIfChanged();
		Users u = users;
		FileUser user = principal == null ? null : u.byId.get(principal.getId());
		Set<ParleyPrincipal> ret = new LinkedHashSet<ParleyPrincipal>();
		if( user == null || !user.enabled ) {
			return ret;
		}
		for (ParleyPrincipal g : user.groups) {
			ret.add(u.current(g));
		}
		return ret;
	}

	/** The users whose lines name this group, in the file's order; turned-off users aren't listed. */
	@Override
	public Set<ParleyPrincipal> findMembers(ParleyPrincipal group) {
		reloadIfChanged();
		Users u = users;
		Set<ParleyPrincipal> ret = new LinkedHashSet<ParleyPrincipal>();
		if( group == null || !u.groupsById.containsKey(group.getId())) {
			return ret;
		}
		for (FileUser user : u.byName.values()) {
			for (ParleyPrincipal g : user.groups) {
				if( user.enabled && g.getId().equals(group.getId())) {
					ret.add(user.principal);
				}
			}
		}
		return ret;
	}

	// ------------------------------------------------------------------ changing: apply

	/** The thread applying a change set (holding this registry's lock), or null; read by any thread in {@link #view} */
	private volatile Thread editing;
	/** The change set's lines and what they say, step by step; used only by {@link #editing} */
	private List<String> editLines;
	private volatile Users editView;
	private boolean editChanged;

	/** @return the users as a change set has them so far, for the thread applying it; otherwise those in use */
	private Users view() {
		Users e = editView;
		return editing == Thread.currentThread() && e != null ? e : users;
	}

	// ------------------------------------------------------------------ who may change the file

	/**
	 * True for a user of this file, not turned off, whose line holds {@code admin} (the file's
	 * grants are about the whole server, so there is no authority over one group alone). A group,
	 * a principal not in the file, and null are refused. A registry read from a class path
	 * resource can't be changed, but that shows when the change is made.
	 */
	@Override
	public boolean canModify(ParleyPrincipal principal) throws UserRegistryUnavailableException {
		if( principal == null ) {
			return false;
		}
		if( UserRegistry.isSuperUser(principal) ) {
			return true;
		}
		reloadIfChanged();
		FileUser stored = view().byId.get(principal.getId());
		if( stored == null || !stored.enabled ) {
			return false;
		}
		Requester asker = Requester.withoutAddress("registry").loggedIn(AuthenticationResult.authenticated(stored.principal, "registry"));
		return checkPermission(asker, new BasicParleyPermission(StandardPermissions.ADMIN, null), null).getStatus() == AuthorizationResult.Status.ALLOWED;
	}

	/**
	 * All the steps or none: a refusal (the principal can't change the file) writes nothing and
	 * returns false. A user who is not turned off may set their own password and attributes without being an
	 * administrator ({@link PrincipalChanges.Step#isOwnData}). The {@link UserRegistry#SUPER_USER} may make every change; no principal (null)
	 * is nobody and changes nothing. A change that would leave the file with no enabled
	 * administrator, when it has one, is refused with IllegalArgumentException. A step that can't
	 * work throws IllegalArgumentException and writes nothing.
	 */
	@Override
	public synchronized boolean apply(ParleyPrincipal principal, PrincipalChanges changes) throws UserRegistryUnavailableException {
		if( changes == null ) {
			throw new IllegalArgumentException("No changes");
		}
		if( principal == null ) {
			return false;
		}
		if( !canModify(principal) && !onlyOwnData(principal, changes) ) {
			return false;
		}
		applyAll(changes);
		return true;
	}

	/**
	 * A user owns their data: true when this user of the file, not turned off, asks only to set
	 * their own password or their own attributes, which need no administrator. A change set with
	 * no steps, or with any other step, is not.
	 */
	private boolean onlyOwnData(ParleyPrincipal principal, PrincipalChanges changes) throws UserRegistryUnavailableException {
		if( changes.isEmpty() || principal.getKind() != UserRegistry.Kind.USER ) {
			return false;
		}
		reloadIfChanged();
		FileUser stored = view().byId.get(principal.getId());
		if( stored == null || !stored.enabled ) {
			return false;
		}
		for (PrincipalChanges.Step step : changes.getSteps()) {
			if( !step.isOwnData(stored.principal.getName()) ) {
				return false;
			}
		}
		return true;
	}

	private static int enabledAdministrators(Users v) {
		int n = 0;
		for (FileUser u : v.byId.values()) {
			if( u.enabled ) {
				for (ParleyPermission p : u.permissions) {
					if( StandardPermissions.ADMIN.equalsIgnoreCase(p.getName()) ) {
						n++;
						break;
					}
				}
			}
		}
		return n;
	}

	/**
	 * Works on the file's lines step by step, each step seeing what the earlier ones did, and
	 * writes the file once at the end; when a step fails nothing is written.
	 */
	private synchronized void applyAll(PrincipalChanges changes) throws UserRegistryUnavailableException {
		if( changes == null ) {
			throw new IllegalArgumentException("No changes");
		}
		List<String> lines = readForChange();
		editLines = lines;
		editView = parse(lines);
		int administratorsBefore = enabledAdministrators(editView);
		editChanged = false;
		editing = Thread.currentThread();
		try {
			for (PrincipalChanges.Step step : changes.getSteps()) {
				try {
					run(step);
				} catch (IllegalArgumentException e) {
					throw new IllegalArgumentException(step+": "+e.getMessage(), e);
				}
			}
			lines = editLines;
			if( editChanged && administratorsBefore > 0 && enabledAdministrators(parse(lines)) == 0 ) {
				throw new IllegalArgumentException("The last administrator can't be deleted, lose "+StandardPermissions.ADMIN+" or be turned off");
			}
		} finally {
			editing = null;
			editLines = null;
			editView = null;
		}
		if( editChanged ) {
			writeFile(lines);
		}
	}

	/** One step, through the single-step method of the same name; called while applying a change set. */
	private void run(PrincipalChanges.Step step) throws UserRegistryUnavailableException {
		switch (step.getAction()) {
			case CREATE_USER:
				createUser(step.getName());
				return;
			case CREATE_GROUP:
				createGroup(step.getName());
				return;
			case CREATE_DOMAIN:
				createDomain(step.getName());
				return;
			default:
				break;
		}
		ParleyPrincipal principal = byName(step.getName());
		switch (step.getAction()) {
			case DELETE:
				if( principal != null ) {
					deletePrincipal(principal);
				}
				return;
			case ADD_MEMBER:
			case REMOVE_MEMBER: {
				ParleyPrincipal member = byName(step.getMember());
				if( principal == null || member == null ) {
					throw new IllegalArgumentException("No principal "+(principal == null ? step.getName() : step.getMember()));
				}
				if( step.getAction() == PrincipalChanges.Action.ADD_MEMBER ) {
					addMember(principal, member);
				} else {
					removeMember(principal, member);
				}
				return;
			}
			default:
				break;
		}
		if( principal == null ) {
			throw new IllegalArgumentException("No principal "+step.getName());
		}
		switch (step.getAction()) {
			case SET_ATTRIBUTE:
				setAttribute(principal, step.getAttribute(), step.getValue());
				return;
			case SET_PASSWORD:
				setPassword(principal, step.getPassword());
				return;
			case REMOVE_PASSWORD:
				removePassword(principal);
				return;
			case SET_ENABLED:
				setEnabled(principal, step.isEnabled());
				return;
			case GRANT:
				grant(principal, step.getPermission());
				return;
			case REVOKE:
				revoke(principal, step.getPermission());
				return;
			default:
				throw new IllegalArgumentException("Unknown step "+step.getAction());
		}
	}

	/** @return the user (turned off or not) or group with this name, as the change set has them so far */
	private ParleyPrincipal byName(String name) {
		Users u = view();
		FileUser user = name == null ? null : u.byName.get(name);
		if( user != null ) {
			return user.principal;
		}
		ParleyPrincipal group = name == null ? null : u.groupsByName.get(name);
		return group != null || name == null ? group : u.domainsByName.get(name);
	}

	// ------------------------------------------------------------------ grants

	/** Grants to users about the whole server only: the permissions field of a user's line. */
	@Override
	public boolean supportsGrant(boolean toGroup, boolean onResource) {
		return !toGroup && !onResource;
	}

	/** Adds the permission's name to the user's permissions field. */
	public synchronized boolean grant(ParleyPrincipal holder, ParleyPermission permission) throws UserRegistryUnavailableException {
		if( permission == null ) {
			throw new IllegalArgumentException("A permission is needed");
		}
		if( permission.getResourceId() != null ) {
			throw new IllegalArgumentException("A user file keeps grants about the whole server only, not about "+permission.getResourceId());
		}
		checkParameter("permission name", permission.getName());
		List<String> lines = readForChange();
		FileUser user = grantHolder(holder, true);
		List<String> names = permissionsOn(lines, user);
		for (String name : names) {
			if( name.equalsIgnoreCase(permission.getName())) {
				return false;
			}
		}
		names.add(permission.getName());
		int index = lineOf(lines, user.principal.getName());
		lines.set(index, withField(lines.get(index), 2, String.join("|", names)));
		writeChange(lines);
		return true;
	}

	/** Takes the permission's name off the user's permissions field (names ignore case). */
	public synchronized boolean revoke(ParleyPrincipal holder, ParleyPermission permission) throws UserRegistryUnavailableException {
		List<String> lines = readForChange();
		FileUser user = grantHolder(holder, false);
		if( user == null || permission == null || permission.getResourceId() != null ) {
			return false; // a group, or a grant this file can't hold: never granted here
		}
		List<String> names = permissionsOn(lines, user);
		boolean removed = false;
		for (java.util.Iterator<String> it = names.iterator(); it.hasNext();) {
			if( it.next().equalsIgnoreCase(permission.getName())) {
				it.remove();
				removed = true;
			}
		}
		if( !removed ) {
			return false;
		}
		int index = lineOf(lines, user.principal.getName());
		lines.set(index, withField(lines.get(index), 2, String.join("|", names)));
		writeChange(lines);
		return true;
	}

	/** A user's permissions field (a turned-off user's too); a group holds none here. */
	@Override
	public Set<ParleyPermission> findGrants(ParleyPrincipal holder) {
		reloadIfChanged();
		FileUser user = grantHolder(holder, false);
		Set<ParleyPermission> ret = new LinkedHashSet<ParleyPermission>();
		if( user != null ) {
			ret.addAll(user.permissions);
		}
		return ret;
	}

	/**
	 * @param needUser true to refuse a group (for a grant)
	 * @return the user (turned off or not), or null for a group of this file
	 * @throws IllegalArgumentException for a principal that isn't in this file, or a group when a user is needed
	 */
	private FileUser grantHolder(ParleyPrincipal holder, boolean needUser) {
		if( holder == null ) {
			throw new IllegalArgumentException("A user or group is needed");
		}
		Users u = view();
		FileUser user = u.byId.get(holder.getId());
		if( user != null ) {
			return user;
		}
		if( u.groupsById.containsKey(holder.getId())) {
			if( needUser ) {
				throw new IllegalArgumentException("A user file keeps no grants to groups: "+holder.getName()+" is a group");
			}
			return null;
		}
		if( u.domainsById.containsKey(holder.getId())) {
			throw new IllegalArgumentException("A user file keeps no grants to domains: "+holder.getName()+" is a domain");
		}
		throw new IllegalArgumentException("No user or group "+holder.getName()+" in this user file");
	}

	/** @return the permission names on the user's line, in order, in a list that may be changed */
	private static List<String> permissionsOn(List<String> lines, FileUser user) throws UserRegistryUnavailableException {
		String parts[] = lines.get(lineOf(lines, user.principal.getName())).trim().split("[,]", -1);
		List<String> ret = new ArrayList<String>();
		for (String p1 : parts[2].split("[|]")) {
			if( !p1.trim().isEmpty()) {
				ret.add(p1.trim());
			}
		}
		return ret;
	}

	// ------------------------------------------------------------------ the single steps

	/**
	 * Adds a line with no password, no permissions and no parameters: {@code name , , }.
	 *
	 * @throws IllegalArgumentException also for a name with a character the file uses to
	 *             separate fields ({@code , ; | =}), a line break, # at the start, or space at
	 *             either end
	 */
	protected synchronized ParleyPrincipal createUser(String name) throws UserRegistryUnavailableException {
		checkName(name);
		List<String> lines = readForChange();
		checkFree(name);
		lines.add(name+" , , ");
		writeChange(lines);
		return view().byName.get(name).principal;
	}

	/**
	 * Adds a {@code group: name} line.
	 *
	 * @throws IllegalArgumentException also for a name with a character the file uses to
	 *             separate fields ({@code , ; | =}), a line break, # at the start, or space at
	 *             either end
	 */
	protected synchronized ParleyPrincipal createGroup(String name) throws UserRegistryUnavailableException {
		checkName(name);
		List<String> lines = readForChange();
		checkFree(name);
		lines.add(GROUP_LINE_PREFIX+" "+name);
		writeChange(lines);
		return view().groupsByName.get(name);
	}

	/**
	 * Adds a {@code domain: name} line.
	 *
	 * @throws IllegalArgumentException also for a name with a character the file uses to
	 *			 separate fields ({@code , ; | =}), a line break, # at the start, or space at
	 *			 either end
	 */
	protected synchronized ParleyPrincipal createDomain(String name) throws UserRegistryUnavailableException {
		checkName(name);
		List<String> lines = readForChange();
		checkFree(name);
		lines.add(DOMAIN_LINE_PREFIX+" "+name);
		writeChange(lines);
		return view().domainsByName.get(name);
	}

	/**
	 * A user: its lines go. A group: its {@code group:} lines go, and its name is taken off every
	 * user's line. A domain: its {@code domain:} lines go.
	 */
	protected synchronized boolean deletePrincipal(ParleyPrincipal principal) throws UserRegistryUnavailableException {
		if( principal == null ) {
			return false;
		}
		List<String> lines = readForChange();
		Users u = view();
		FileUser user = u.byId.get(principal.getId());
		ParleyPrincipal group = u.groupsById.get(principal.getId());
		ParleyPrincipal domain = u.domainsById.get(principal.getId());
		if( user == null && group == null && domain == null ) {
			return false;
		}
		List<String> changed = new ArrayList<String>();
		for (String line : lines) {
			String t = line.trim();
			if( domain != null ) {
				if( !isNamedLine(t, DOMAIN_LINE_PREFIX, domain.getName())) {
					changed.add(line);
				}
			} else if( user != null ) {
				if( !(isUserLine(t) && nameOf(t).equals(user.principal.getName()))) {
					changed.add(line);
				}
			} else if( !isGroupLine(t, group.getName())) {
				List<String> groups = isUserLine(t) ? groupsOn(t) : null;
				if( groups != null && groups.remove(group.getName())) {
					changed.add(withGroups(line, groups));
				} else {
					changed.add(line);
				}
			}
		}
		writeChange(changed);
		return true;
	}

	/**
	 * A user's attribute is a parameter on its line; a group's is a parameter on its
	 * {@code group:} line, added when the group has none.
	 *
	 * @throws IllegalArgumentException also for {@code groups} and {@code enabled}, which the
	 *             file keeps for itself, an empty value, and a name or value with a character the
	 *             file uses to separate fields ({@code , | =}), a line break, or space at either end
	 */
	protected synchronized ParleyPrincipal setAttribute(ParleyPrincipal principal, String name, String value)
			throws UserRegistryUnavailableException {
		checkParameter("attribute name", name);
		if( name.equals(PARAMETER_GROUPS) || name.equals(PARAMETER_ENABLED) || name.indexOf(';') >= 0 ) {
			throw new IllegalArgumentException("The user file keeps "+name+" for itself; it can't be an attribute");
		}
		if( value != null ) {
			checkParameter("attribute value", value);
		}
		if( principal == null ) {
			throw new IllegalArgumentException("A principal is needed");
		}
		List<String> lines = readForChange();
		Users u = view();
		FileUser user = u.byId.get(principal.getId());
		ParleyPrincipal group = u.groupsById.get(principal.getId());
		ParleyPrincipal domain = u.domainsById.get(principal.getId());
		if( domain != null ) {
			int index = namedLineOf(lines, DOMAIN_LINE_PREFIX, domain.getName());
			if( index >= 0 ) {
				lines.set(index, withParameter(lines.get(index), 1, name, value));
			} else if( value != null ) {
				lines.add(DOMAIN_LINE_PREFIX+" "+domain.getName()+" , "+name+"="+value);
			} else {
				return domain; // nothing to remove
			}
		} else if( user != null ) {
			int index = lineOf(lines, user.principal.getName());
			lines.set(index, withParameter(lines.get(index), 3, name, value));
		} else if( group != null ) {
			int index = groupLineOf(lines, group.getName());
			if( index >= 0 ) {
				lines.set(index, withParameter(lines.get(index), 1, name, value));
			} else if( value != null ) {
				lines.add(GROUP_LINE_PREFIX+" "+group.getName()+" , "+name+"="+value);
			} else {
				return group; // nothing to remove
			}
		} else {
			throw new IllegalArgumentException("No principal "+principal.getName()+" in "+sourceFile);
		}
		writeChange(lines);
		if( domain != null ) {
			return view().domainsById.get(principal.getId());
		}
		return user != null ? view().byId.get(principal.getId()).principal : view().groupsById.get(principal.getId());
	}

	/** Puts the user's name in the group's members: the group's name on the user's line. */
	protected synchronized boolean addMember(ParleyPrincipal group, ParleyPrincipal member) throws UserRegistryUnavailableException {
		if( group == null || member == null ) {
			throw new IllegalArgumentException("A group and a member are needed");
		}
		List<String> lines = readForChange();
		Users u = view();
		ParleyPrincipal storedGroup = u.groupsById.get(group.getId());
		if( storedGroup == null ) {
			throw new IllegalArgumentException("No group "+group.getName()+" in "+sourceFile);
		}
		FileUser user = u.byId.get(member.getId());
		if( user == null ) {
			if( u.groupsById.containsKey(member.getId())) {
				throw new IllegalArgumentException("Groups don't nest in a user file: "+member.getName()+" is a group");
			}
			if( u.domainsById.containsKey(member.getId())) {
				throw new IllegalArgumentException("A domain can't be in a group: "+member.getName()+" is a domain");
			}
			throw new IllegalArgumentException("No user "+member.getName()+" in "+sourceFile);
		}
		if( user.groups.contains(storedGroup)) {
			return false;
		}
		int index = lineOf(lines, user.principal.getName());
		List<String> groups = groupsOn(lines.get(index).trim());
		groups.add(storedGroup.getName());
		lines.set(index, withGroups(lines.get(index), groups));
		writeChange(lines);
		return true;
	}

	/**
	 * Takes the group's name off the user's line. When that leaves a group with no members and
	 * no {@code group:} line, one is added, so the group stays.
	 */
	protected synchronized boolean removeMember(ParleyPrincipal group, ParleyPrincipal member) throws UserRegistryUnavailableException {
		if( group == null || member == null ) {
			return false;
		}
		List<String> lines = readForChange();
		Users u = view();
		ParleyPrincipal storedGroup = u.groupsById.get(group.getId());
		FileUser user = u.byId.get(member.getId());
		if( storedGroup == null || user == null || !user.groups.contains(storedGroup)) {
			return false;
		}
		String name = storedGroup.getName();
		int index = lineOf(lines, user.principal.getName());
		List<String> groups = groupsOn(lines.get(index).trim());
		groups.remove(name);
		lines.set(index, withGroups(lines.get(index), groups));
		boolean kept = groupLineOf(lines, name) >= 0;
		for (String line : lines) {
			String t = line.trim();
			if( kept ) {
				break;
			}
			kept = isUserLine(t) && groupsOn(t).contains(name);
		}
		if( !kept ) {
			lines.add(GROUP_LINE_PREFIX+" "+name);
		}
		writeChange(lines);
		return true;
	}

	/** Writes {@link #hashPasswordWithScram} in the password field, so every login works. */
	protected synchronized void setPassword(ParleyPrincipal user, char[] password) throws UserRegistryUnavailableException {
		if( password == null || password.length == 0 ) {
			throw new IllegalArgumentException("A password can't be empty");
		}
		String hash = hashPasswordWithScram(password); // slow on purpose
		List<String> lines = readForChange();
		FileUser stored = storedUser(user);
		int index = lineOf(lines, stored.principal.getName());
		lines.set(index, withField(lines.get(index), 1, hash));
		writeChange(lines);
	}

	/** Empties the password field. */
	protected synchronized boolean removePassword(ParleyPrincipal user) throws UserRegistryUnavailableException {
		List<String> lines = readForChange();
		FileUser stored = storedUser(user);
		if( stored.secret == null ) {
			return false;
		}
		int index = lineOf(lines, stored.principal.getName());
		lines.set(index, withField(lines.get(index), 1, ""));
		writeChange(lines);
		return true;
	}

	/** Writes or removes {@code enabled=false} on the user's line. */
	protected synchronized void setEnabled(ParleyPrincipal user, boolean enabled) throws UserRegistryUnavailableException {
		List<String> lines = readForChange();
		FileUser stored = storedUser(user);
		if( stored.enabled == enabled ) {
			return;
		}
		int index = lineOf(lines, stored.principal.getName());
		lines.set(index, withParameter(lines.get(index), 3, PARAMETER_ENABLED, enabled ? null : "false"));
		writeChange(lines);
	}

	/**
	 * The groups on the user's line, turned off or not. Groups don't nest in a user file, so a
	 * group is in none.
	 */
	@Override
	public Set<ParleyPrincipal> findDirectGroups(ParleyPrincipal principal) {
		if( principal == null ) {
			throw new IllegalArgumentException("A user or group is needed");
		}
		reloadIfChanged();
		Users u = view();
		Set<ParleyPrincipal> ret = new LinkedHashSet<ParleyPrincipal>();
		FileUser user = u.byId.get(principal.getId());
		if( user != null ) {
			for (ParleyPrincipal g : user.groups) {
				ret.add(u.current(g));
			}
			return ret;
		}
		if( u.groupsById.containsKey(principal.getId()) || u.domainsById.containsKey(principal.getId())) {
			return ret;
		}
		throw new IllegalArgumentException("No user or group "+principal.getName()+" in this user file");
	}

	@Override
	public boolean isEnabled(ParleyPrincipal user) {
		if( user == null ) {
			throw new IllegalArgumentException("A user is needed");
		}
		reloadIfChanged();
		Users u = view();
		FileUser stored = u.byId.get(user.getId());
		if( stored != null ) {
			return stored.enabled;
		}
		if( u.groupsById.containsKey(user.getId()) || u.domainsById.containsKey(user.getId())) {
			return true;
		}
		throw new IllegalArgumentException("No principal "+user.getName()+" in this user file");
	}

	/** Names compared exactly, case included, as everywhere in this file. */
	@Override
	public List<ParleyPrincipal> findPrincipals(String prefix, Kind kind, int limit) {
		reloadIfChanged();
		Users u = view();
		String start = prefix == null ? "" : prefix;
		List<ParleyPrincipal> found = new ArrayList<ParleyPrincipal>();
		boolean any = kind == null || kind == Kind.ANY;
		if( any || kind == Kind.USER ) {
			for (FileUser user : u.byName.values()) {
				if( user.principal.getName().startsWith(start)) {
					found.add(user.principal);
				}
			}
		}
		if( any || kind == Kind.GROUP ) {
			for (ParleyPrincipal group : u.groupsByName.values()) {
				if( group.getName().startsWith(start) && !u.byName.containsKey(group.getName())) {
					found.add(group);
				}
			}
		}
		if( any || kind == Kind.DOMAIN ) {
			for (ParleyPrincipal domain : u.domainsByName.values()) {
				if( domain.getName().startsWith(start)) {
					found.add(domain);
				}
			}
		}
		found.sort(new java.util.Comparator<ParleyPrincipal>() {
			@Override
			public int compare(ParleyPrincipal a, ParleyPrincipal b) {
				return a.getName().compareTo(b.getName());
			}
		});
		if( limit > 0 && found.size() > limit ) {
			return new ArrayList<ParleyPrincipal>(found.subList(0, limit));
		}
		return found;
	}

	/** @return the user (turned off or not); called after readForChange */
	private FileUser storedUser(ParleyPrincipal user) {
		if( user == null ) {
			throw new IllegalArgumentException("A user is needed");
		}
		Users u = view();
		FileUser stored = u.byId.get(user.getId());
		if( stored == null ) {
			if( u.groupsById.containsKey(user.getId())) {
				throw new IllegalArgumentException(user.getName()+" is a group, and a group doesn't log in");
			}
			if( u.domainsById.containsKey(user.getId())) {
				throw new IllegalArgumentException(user.getName()+" is a domain, and a domain doesn't log in");
			}
			throw new IllegalArgumentException("No user "+user.getName()+" in "+sourceFile);
		}
		return stored;
	}

	/** Refuses a name a user or group already has; called after readForChange. */
	private void checkFree(String name) {
		Users u = view();
		if( u.byName.containsKey(name) || u.groupsByName.containsKey(name) || u.domainsByName.containsKey(name)) {
			throw new IllegalArgumentException("The name "+name+" is taken");
		}
	}

	private static void checkName(String name) {
		if( name == null || name.trim().isEmpty()) {
			throw new IllegalArgumentException("A principal needs a name");
		}
		if( name.startsWith("#") || name.startsWith(GROUP_LINE_PREFIX) || name.startsWith(DOMAIN_LINE_PREFIX)) {
			throw new IllegalArgumentException("A name can't start with #, "+GROUP_LINE_PREFIX+" or "+DOMAIN_LINE_PREFIX+" in a user file: "+name);
		}
		if( name.trim().equalsIgnoreCase(UserRegistry.SUPER_USER.getName()) ) {
			throw new IllegalArgumentException("The name "+name+" is reserved for the super user");
		}
		checkParameter("name", name);
		if( name.indexOf(';') >= 0 ) {
			throw new IllegalArgumentException("A name can't hold ';' in a user file: "+name);
		}
	}

	/** Refuses text the parameters field can't hold. */
	private static void checkParameter(String what, String text) {
		if( text == null || text.isEmpty()) {
			throw new IllegalArgumentException("An empty "+what+" can't be stored in a user file (a null value removes an attribute)");
		}
		if( !text.equals(text.trim())) {
			throw new IllegalArgumentException("A "+what+" can't start or end with space in a user file: '"+text+"'");
		}
		for (char c : text.toCharArray()) {
			if( c == ',' || c == '|' || c == '=' || c == '\n' || c == '\r') {
				throw new IllegalArgumentException("A "+what+" can't hold '"+c+"' in a user file: "+text);
			}
		}
	}

	/** @return true for a {@code group: name} line of this group (trimmed line) */
	private static boolean isGroupLine(String trimmed, String name) {
		return isNamedLine(trimmed, GROUP_LINE_PREFIX, name);
	}

	/** @return true for a line that starts with the prefix ({@code group:} or {@code domain:}) and names this one (trimmed line) */
	private static boolean isNamedLine(String trimmed, String prefix, String name) {
		return trimmed.startsWith(prefix)
				&& trimmed.substring(prefix.length()).split("[,]", -1)[0].trim().equals(name);
	}

	/** @return the index of the last line with this prefix that names this one, or -1 */
	private static int namedLineOf(List<String> lines, String prefix, String name) {
		for (int idx = lines.size()-1; idx >= 0; idx--) {
			if( isNamedLine(lines.get(idx).trim(), prefix, name)) {
				return idx;
			}
		}
		return -1;
	}

	/** @return true for a line parseLine reads as a user (trimmed line) */
	private static boolean isUserLine(String trimmed) {
		return !trimmed.isEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith(GROUP_LINE_PREFIX)
				&& !trimmed.startsWith(DOMAIN_LINE_PREFIX) && trimmed.split("[,]", -1).length >= 3;
	}

	/** @return the name field of a user line (trimmed line) */
	private static String nameOf(String trimmed) {
		return trimmed.split("[,]", -1)[0].trim();
	}

	/** @return the index of the last user line with this name, the one in use */
	private static int lineOf(List<String> lines, String user) throws UserRegistryUnavailableException {
		for (int idx = lines.size()-1; idx >= 0; idx--) {
			String t = lines.get(idx).trim();
			if( isUserLine(t) && nameOf(t).equals(user)) {
				return idx;
			}
		}
		// the file changed under us between reading it and now
		throw new UserRegistryUnavailableException("The user file no longer has a line for "+user);
	}

	/** @return the index of the last {@code group:} line of this group, or -1 */
	private static int groupLineOf(List<String> lines, String group) {
		for (int idx = lines.size()-1; idx >= 0; idx--) {
			if( isGroupLine(lines.get(idx).trim(), group)) {
				return idx;
			}
		}
		return -1;
	}

	/** @return the key=value pairs of a parameters field, in order (pairs without one = are skipped) */
	private static Map<String, String> parameters(String field) {
		Map<String, String> ret = new LinkedHashMap<String, String>();
		for (String a1 : field.split("[|]")) {
			String a2[] = a1.split("[=]");
			if( a2.length == 2 ) {
				ret.put(a2[0].trim(), a2[1].trim());
			}
		}
		return ret;
	}

	/** @return the groups a user line names, in order, in a list that may be changed */
	private static List<String> groupsOn(String trimmed) {
		List<String> ret = new ArrayList<String>();
		String parts[] = trimmed.split("[,]", -1);
		if( parts.length > 3 ) {
			String groups = parameters(parts[3]).get(PARAMETER_GROUPS);
			if( groups != null ) {
				for (String g : groups.split(";")) {
					g = g.trim();
					if( !g.isEmpty() && !ret.contains(g)) {
						ret.add(g);
					}
				}
			}
		}
		return ret;
	}

	/**
	 * @return the user line with its {@code groups} parameter set to these groups (removed when
	 * there are none); the other fields and parameters are kept as they are
	 */
	static String withGroups(String line, List<String> groups) {
		return withParameter(line, 3, PARAMETER_GROUPS, groups.isEmpty() ? null : String.join(";", groups));
	}

	/**
	 * @param line a user line (3 fields before the parameters) or a group line (1)
	 * @param fixed how many fields come before the parameters field
	 * @param key the parameter
	 * @param value its value; null removes it
	 * @return the line with that parameter set; the other fields and parameters kept as they are
	 */
	static String withParameter(String line, int fixed, String key, String value) {
		String parts[] = line.split("[,]", -1);
		StringBuilder params = new StringBuilder();
		if( parts.length > fixed ) {
			for (String a1 : parts[fixed].split("[|]")) {
				String a2[] = a1.split("[=]");
				if( a1.trim().isEmpty() || (a2.length >= 1 && a2[0].trim().equals(key))) {
					continue;
				}
				if( params.length() > 0 ) {
					params.append("|");
				}
				params.append(a1.trim());
			}
		}
		if( value != null ) {
			if( params.length() > 0 ) {
				params.append("|");
			}
			params.append(key).append("=").append(value);
		}
		StringBuilder ret = new StringBuilder();
		for (int idx = 0; idx < fixed && idx < parts.length; idx++) {
			if( idx > 0 ) {
				ret.append(",");
			}
			ret.append(parts[idx]);
		}
		// the field before the parameters ends where its text does, then the file's " , "
		String fields = ret.toString().replaceAll("\\s+$", "");
		ret.setLength(0);
		ret.append(fields);
		if( params.length() > 0 || parts.length > fixed+1 ) {
			// a field after the parameters keeps its place, so an empty parameters field stays
			ret.append(" , ").append(params);
		}
		for (int idx = fixed+1; idx < parts.length; idx++) {
			ret.append(",").append(parts[idx]);
		}
		return ret.toString();
	}

	/** @return the line with one field (0 for the first) replaced by this text */
	static String withField(String line, int index, String text) {
		String parts[] = line.split("[,]", -1);
		boolean last = index == parts.length-1;
		parts[index] = text.isEmpty() ? " " : " "+text+(last ? "" : " ");
		return String.join(",", parts);
	}

	/**
	 * Reads the user file again if it changed, then returns its lines as they are, for a change.
	 *
	 * @throws UnsupportedOperationException when the users weren't read from a file
	 */
	private List<String> readForChange() throws UserRegistryUnavailableException {
		if( editing == Thread.currentThread() ) {
			return new ArrayList<String>(editLines);
		}
		FileSource f = sourceFile;
		if( f == null ) {
			throw new UnsupportedOperationException("The users weren't read from a file (a class path resource), so they can't be changed");
		}
		reload(f, System.currentTimeMillis());
		try {
			String text;
			try (InputStream in = f.getInputStream()) {
				text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
			List<String> lines = new ArrayList<String>();
			for (String line : text.split("\r?\n", -1)) {
				lines.add(line);
			}
			// split leaves one empty string after the last line break
			if( !lines.isEmpty() && lines.get(lines.size()-1).isEmpty()) {
				lines.remove(lines.size()-1);
			}
			return lines;
		} catch (IOException e) {
			throw new UserRegistryUnavailableException("Can't read the user file "+f, e);
		}
	}

	/**
	 * Writes the lines through a temporary file in the same folder, giving it the old file's
	 * permissions and group first, then reads the file again.
	 */
	private void writeChange(List<String> lines) throws UserRegistryUnavailableException {
		if( editing == Thread.currentThread() ) {
			// in a change set: the next step works on these lines; the file is written once, at the end
			editLines = lines;
			editView = parse(lines);
			editChanged = true;
			return;
		}
		writeFile(lines);
	}

	/**
	 * Write the lines to the user file, then read it again: a uniquely named temporary file next to
	 * it, renamed over it (To-Do 18.11). The rename is one step where the file system's
	 * getCapabilities().atomicReplace() says so; elsewhere the file is missing for a moment, and a
	 * reload then fails, keeping the users read before.
	 */
	private void writeFile(List<String> lines) throws UserRegistryUnavailableException {
		FileSource f = sourceFile;
		StringBuilder text = new StringBuilder();
		for (String line : lines) {
			text.append(line).append('\n');
		}
		try {
			FileSource folder = f.getParentFile();
			if( folder == null ) {
				throw new UserRegistryUnavailableException("The user file "+f+" has no folder to write in");
			}
			// a name of its own, so another writer of the file (an application's own page) can't collide
			FileSource tmp = folder.getFileSourceFactory().createTempFile("."+f.getName()+".", ".tmp", folder);
			boolean moved = false;
			try {
				try (OutputStream out = tmp.getOutputStream()) {
					out.write(text.toString().getBytes(StandardCharsets.UTF_8));
				}
				copyPermissions(f, tmp);
				moved = tmp.renameTo(f, true);
				if( !moved ) {
					throw new IOException("Can't replace it with "+tmp);
				}
			} finally {
				if( !moved && tmp.exists() ) {
					tmp.delete();
				}
			}
		} catch (UserRegistryUnavailableException e) {
			throw e;
		} catch (IOException e) {
			throw new UserRegistryUnavailableException("Can't change the user file "+f, e);
		}
		// read it now, whatever the time stamps say (a change within the same second, same length)
		synchronized (this) {
			sourceModified = -1;
		}
		reload(f, System.currentTimeMillis());
	}

	/**
	 * Gives the new file the old one's owner, group and other permissions and its group (FileSource's
	 * bits, To-Do 18.11); where the file system can't, that is skipped with a log line.
	 */
	private void copyPermissions(FileSource original, FileSource copy) {
		try {
			boolean all = copy.setOwnerReadable(original.canOwnerRead())
					& copy.setOwnerWritable(original.canOwnerWrite())
					& copy.setOwnerExecutable(original.canOwnerExecute())
					& copy.setGroupReadable(original.canGroupRead())
					& copy.setGroupWritable(original.canGroupWrite())
					& copy.setGroupExecutable(original.canGroupExecute())
					& copy.setOtherReadable(original.canOtherRead())
					& copy.setOtherWritable(original.canOtherWrite())
					& copy.setOtherExecutable(original.canOtherExecute());
			if( !all ) {
				logError("Can't give the changed user file "+original+" all of its permissions again");
			}
		} catch (IOException | RuntimeException e) {
			logError("Can't give the changed user file "+original+" its permissions again: "+e);
		}
		try {
			GroupPrincipal group = original.getGroup();
			if( group != null && !group.equals(copy.getGroup()) && !copy.setGroup(group) ) {
				logError("Can't give the changed user file "+original+" its group "+group.getName()+" again");
			}
		} catch (IOException | RuntimeException e) {
			logError("Can't give the changed user file "+original+" its group again: "+e);
		}
	}

	/**
	 * The user's permissions, which are on the server as a whole and so hold on every resource:
	 * the same for a resource as for none, and empty for a group.
	 */
	public Collection<ParleyPermission> findPermissions(Requester requester, ParleyPrincipal holder,
			ProtectedResource resource) {
		FileUser user = holder == null ? null : users.byId.get(holder.getId());
		if( user == null || !user.enabled ) {
			return new ArrayList<ParleyPermission>();
		}
		return new ArrayList<ParleyPermission>(user.permissions);
	}
}
