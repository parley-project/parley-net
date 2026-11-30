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

import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.StoredCredential;
import us.bringardner.parley.iam.StoredCredentialType;
import us.bringardner.parley.iam.UserRegistry;

/**
 * What every Parley server is, whatever way it serves its connections: the thread-per-connection
 * {@link Server} ({@link IServer}) and the non-blocking
 * {@link us.bringardner.parley.net.nio.NioServer}.
 * <p>
 * It has a property prefix, a port, a life cycle that can be started and waited for, stopped and
 * joined (what {@link ServerMain} needs to run any server as a service), and a
 * {@link UserRegistry} that logs users in and decides what they may do.
 *
 * @since 2.0.0
 * @author Tony Bringardner
 */
public interface IBaseServer extends Runnable {

	// What IManagedThread declared; BaseThread implements it.

	/** @return true if the thread is currently running */
	public boolean isRunning();

	/** Start this thread. */
	public void start();

	/** Request the thread stop gracefully. */
	public void stop();

	/** @param name the name of this thread */
	public void setName(String name);

	/** @return the name of this thread */
	public String getName();

	/** @return true if this is a daemon thread (the JVM exits when only daemon threads are left) */
	public boolean isDaemon();

	/** @param trueOrFalse true to make this a daemon thread */
	public void setDaemon(boolean trueOrFalse);


	/**
	 * The JMX domain of Parley's management beans ({@code us.bringardner.parley:type=...,name=...})
	 * @since 2.0.0
	 */
	String JMX_DOMAIN = "us.bringardner.parley";

	/** Property (prefix.authenticationProvider) naming the {@link UserRegistry} class */
	public static final String AUTHENTICATION_PROVIDER_PROPERTY = "authenticationProvider";

	/**
	 * Property: how long a connection may send nothing before the server closes it (a duration,
	 * {@code 30m}), 0 = never; read by Server and NioServer
	 * @since 2.0.0
	 */
	public static final String PROPERTY_MAX_IDLE_TIME = "maxIdleTime";

	/**
	 * The prefix of this server's properties (for example parley.mail.pop3): its own settings, such as
	 * port, and those of its user registry, such as userFile, are read as prefix.name.
	 */
	public String getPropertyPrefix();

	/** @return the port the server listens on (0 means any free port) */
	public int getPort();

	public void setPort(int port);

	/** @return true if the server speaks TLS from the first byte */
	public boolean isSecure();

	public void setSecure(boolean secure);

	// ------------------------------------------------------------------ life cycle

	/**
	 * Start the server and wait until it is accepting connections. Unlike {@link #start()}, a
	 * server that can't start (port in use ...) is reported to the caller instead of only being
	 * logged.
	 *
	 * @throws IOException with the reason if the server did not start within the timeout
	 */
	public void startAndWait(long timeoutMillis) throws IOException;

	/**
	 * @return why the last start() failed, or null if it started (or is still starting)
	 */
	public Throwable getStartupError();

	/**
	 * @return the port the server is listening on (the one chosen when the port is 0), or -1 if
	 * it isn't listening
	 */
	public int getLocalPort();

	/**
	 * Stop the server and wait (up to timeoutMillis) for it to end.
	 *
	 * @param timeoutMillis maximum time to wait; zero means don't wait
	 * @param interrupt if true, the server's thread is also interrupted
	 * @return true if the server has ended
	 * @throws InterruptedException if the calling thread is interrupted while waiting
	 */
	public boolean stop(long timeoutMillis, boolean interrupt) throws InterruptedException;

	/**
	 * Wait for the server to end.
	 *
	 * @param timeoutMillis maximum time to wait (0 means wait forever)
	 * @throws InterruptedException if the calling thread is interrupted while waiting
	 */
	public void join(long timeoutMillis) throws InterruptedException;

	// ------------------------------------------------------------------ users
	// AbstractNetServer implements these.

	/**
	 * Check a credential with the user registry, and record the outcome (a failed login counts).
	 *
	 * @since 2.0.0
	 */
	AuthenticationResult authenticate(Credential credential);

	/**
	 * Like {@link #authenticate(Credential)} but records nothing: for asking whether a
	 * credential is good without it counting as a login.
	 *
	 * @since 2.0.0
	 */
	AuthenticationResult probe(Credential credential);

	/**
	 * @return a credential made up for a user the registry doesn't know, so a login for an unknown
	 * user costs what one for a known user does (null if none can be made for the type)
	 * @since 2.0.0
	 */
	StoredCredential makeUpStoredCredential(String user, StoredCredentialType type);

	/**
	 * May the requester do something? UNAVAILABLE if the registry gives no answer.
	 *
	 * @since 2.0.0
	 */
	AuthorizationResult checkPermission(Requester requester, ParleyPermission needed, ProtectedResource resource);

	/**
	 * @return the user registry
	 * @throws IllegalStateException if the server has none
	 * @since 2.0.0
	 */
	UserRegistry requireUserRegistry();

	/**
	 * The registry set with {@link #setUserRegistry(UserRegistry)}, else one made from the
	 * {@value #AUTHENTICATION_PROVIDER_PROPERTY} setting, else null. To make one from the setting
	 * the server uses the class's public constructor that takes an {@link IBaseServer} when it
	 * has one (so the registry can read the server's settings), otherwise its no-argument one.
	 * A registry made from the setting is the server's: it is closed when the server stops, and
	 * a restart makes a new one.
	 *
	 * @return the registry, or null
	 * @throws IllegalStateException if the setting names a class that can't be made
	 * @since 2.0.0
	 */
	UserRegistry getUserRegistry();

	/**
	 * @param registry the registry to use, ready to use; it is the caller's to close. Null
	 * looks at the setting again on the next use. A registry the server made itself is closed
	 * when it is replaced.
	 * @since 2.0.0
	 */
	void setUserRegistry(UserRegistry registry);
}
