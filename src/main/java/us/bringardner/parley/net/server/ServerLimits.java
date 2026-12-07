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

/**
 * The limits a server enforces on its connections. Every implementation counts connections and
 * clients the same way; how it measures time on a connection is its own.
 *
 * @since 2.0.0
 */
public interface ServerLimits {

	/** @return the most connections at once; 0 or less means no limit */
	int getMaxConnections();

	void setMaxConnections(int value);

	/** @return the most connections from one client address; 0 or less means no limit */
	int getMaxConnectionsPerClient();

	void setMaxConnectionsPerClient(int value);

	/** @return the connections that are open now */
	int getActiveConnections();

	/** @return how long a connection may be idle, in milliseconds */
	long getMaxIdleTime();

	void setMaxIdleTime(long milliSeconds);

	/** @return how long a client has to log in, in milliseconds; 0 or less means no limit */
	int getLoginTimeLimit();

	void setLoginTimeLimit(int milliSeconds);

	/** @return the failed logins after which the connection is closed */
	int getMaxLoginAttempts();

	void setMaxLoginAttempts(int attempts);

	/** @return how long a wrong login is held before it is answered, in milliseconds */
	int getLoginFailureDelay();

	void setLoginFailureDelay(int milliSeconds);

	/** @return the longest line a client may send */
	int getMaxLineLength();

	void setMaxLineLength(int max);
}
