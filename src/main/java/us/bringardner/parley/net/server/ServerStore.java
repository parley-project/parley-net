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

import us.bringardner.parley.files.FileSource;

/**
 * The data store a server keeps its state in (a mail store, a file tree). The same for every
 * implementation.
 *
 * @since 2.0.0
 */
public interface ServerStore {

	/** @return the data store, or null when it can't be opened: see {@link #getDataStoreError()} */
	FileSource getDataStore();

	void setDataStore(FileSource store);

	/** @return where the data store is, as the setting says */
	String getDataStoreLocation();

	void setDataStoreLocation(String location);

	/** @return why the data store can't be opened, or null */
	String getDataStoreError();

	/** @return how servers that share the store share it */
	us.bringardner.parley.net.lock.Sharing getStoreSharing();

	void setStoreSharing(us.bringardner.parley.net.lock.Sharing sharing);
}
