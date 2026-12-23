/**
 * The non-blocking (NIO) implementation of parley-core's hub, {@link us.bringardner.parley.net.nio.ChannelHub}.
 * <p>
 * A {@link us.bringardner.parley.net.nio.NioReactor} selector thread serves each
 * {@link us.bringardner.parley.net.nio.NioConnection}; the input is split into frames by an
 * {@link us.bringardner.parley.net.nio.IFrameDecoder}, and TLS uses an SSLEngine configured like the
 * framework's sockets. Servers use it through {@link us.bringardner.parley.net.server.ParleyServer},
 * clients through parley-core's {@code Hubs}. Protocol code written for
 * {@link us.bringardner.parley.net.nio.INioConnection} and {@link us.bringardner.parley.net.nio.INioHandler}
 * runs on a hub through {@code HubNioConnection}.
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
package us.bringardner.parley.net.nio;
