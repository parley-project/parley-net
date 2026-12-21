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

import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.UserRegistry;

/**
 * How a server decides who may log in and what they may do. The same for every implementation.
 *
 * @since 2.0.0
 */
public interface ServerSecurity {

	/** @return true when a client must present a certificate */
	boolean isNeedClientAuth();

	/**
	 * @param credential what the client offered
	 * @return the server's answer
	 */
	AuthenticationResult authenticate(Credential credential);

	/**
	 * @param requester who is asking
	 * @param needed what they want to do
	 * @param resource what they want to do it to
	 * @return the server's answer
	 */
	AuthorizationResult checkPermission(Requester requester, ParleyPermission needed, ProtectedResource resource);

	/**
	 * @return the user registry the server logs users in against, null when it has none
	 * @throws IllegalStateException when a registry is configured and can't be made
	 */
	UserRegistry getUserRegistry();

	/**
	 * @return the user registry; never null
	 * @throws IllegalStateException when there is none, naming the setting that would give one
	 */
	UserRegistry requireUserRegistry();
}
