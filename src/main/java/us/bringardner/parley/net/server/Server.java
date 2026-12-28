/**
 * <PRE>
 * 
 * Copyright 2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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
import java.net.InetAddress;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLContext;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.iam.AuthenticationResult;

/**
 * The contract of a server: what code that starts, configures or looks at a server may rely on,
 * whichever implementation it is ({@link ParleyServer} or another). It says nothing about threads: how connections are read and run is each
 * implementation's business.
 * <p>
 * Only what every implementation gives real behavior is here. The narrower contracts are separate
 * interfaces: {@link ServerLimits}, {@link ServerSecurity} and {@link ServerStore}.
 *
 * @since 2.0.0
 */
public interface Server extends ServerLimits,ServerSecurity,ServerStore{

	/** Property (prefix.authenticationProvider) naming the {@link us.bringardner.parley.iam.UserRegistry} class */
	String AUTHENTICATION_PROVIDER_PROPERTY = "authenticationProvider";

	/** @return the name the server's settings are found under */
	String getName();

	/** @return the id of this server among the servers that share its store */
	String getServerId();

	/** @return the port asked for; 0 lets the system choose */
	int getPort();

	/** @return the port the server is listening on, or -1 when it is not */
	int getLocalPort();

	/** @return true when connections start in TLS */
	boolean isSecure();

	/** @return true when the server refuses logins on a connection that is not protected by TLS */
	boolean isRequireTls();

	/**
	 * @return the TLS configuration of the server (key, trust, protocol): what its connections use to negotiate TLS
	 * @throws IOException if there is none and one can't be made
	 */
	SSLContext getSSLContext() throws IOException;

	/**
	 * A session is over, however it ended (the client left, the server closed it, an idle or login time limit,
	 * the server stopping): the server gives back what it reserved for it, such as the place it holds against
	 * {@link #getMaxConnections()} and {@link #getMaxConnectionsPerClient()}, and logs that the session ended.
	 * It does nothing for a session it has already given back or doesn't know, so it can be called more than once.
	 *
	 * @param session the session that ended
	 */
	void sessionClosed(SessionState session);

	/** Start the server. It does not wait for it to be listening: see {@link #startAndWait(long)}. */
	void start();

	/**
	 * Start the server and wait until it is listening or has failed.
	 *
	 * @param timeoutMillis how long to wait
	 * @throws IOException when the server could not start, or did not within the time
	 */
	void startAndWait(long timeoutMillis) throws IOException;

	/** Stop the server and close the connections it has. */
	void stop();

	/**
	 * Stop the server, close the connections it has and wait for it to end.
	 *
	 * @param timeoutMillis how long to wait, 0 for as long as it takes
	 * @return true if the server had ended when this returns
	 * @throws InterruptedException if the wait is interrupted
	 */
	boolean stop(long timeoutMillis) throws InterruptedException;

	/** @return true while the server is running */
	boolean isRunning();

	/** @return how many connections the server has now */
	int getConnectionCount();

	/**
	 * @return a description of each connection the server has now (who, as whom, secure or not), for
	 * monitoring; a copy, so it does not change as connections come and go
	 */
	java.util.List<ParleyConnection> getConnectionList();

	/** @return why the server could not start, or null */
	Throwable getStartupError();

	/** @return the settings the server understands */
	List<SettingDescriptor> getSettingDescriptors();

	/**
	 * @param values setting values by name
	 * @return what is wrong with them; empty when they are all good
	 */
	List<SettingProblem> validateSettings(Map<String, String> values);

	/** @param values setting values by name, applied after they validate */
	void applySettings(Map<String, String> values);

	/**
	 * Configures the server from its settings file, the environment, the system properties and the configuration
	 * handed to it. Call it before the start; a start doesn't.
	 *
	 * @throws IllegalArgumentException with everything that can't be used
	 */
	void loadSettings();

	/** @return a value the owner of the server attached to it, or null */
	Object getAttribute(String name);

	/** Attach a value to the server. */
	void setAttribute(String name, Object attribute);

	/** @return the value that was attached, or null */
	Object removeAttribute(String name);

	String getPropertyPrefix();

	void recordLogin(InetAddress clientAddress, AuthenticationResult result);
}
