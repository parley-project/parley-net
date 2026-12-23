/**
 * <PRE>
 *
 * Copyright Tony Bringardner 1998, 2026 <A href="http://bringardner.com/tony">Tony Bringardner</A>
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
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLSession;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.net.nio.FrameHubDecoder;
import us.bringardner.parley.net.nio.IFrameDecoder;
import us.bringardner.parley.net.nio.INioConnection;
import us.bringardner.parley.net.nio.INioHandler;
import us.bringardner.parley.net.nio.NioServer;

/**
 * A hub connection as an {@link INioConnection}, for protocol code that is written to one (an {@link INioHandler}).
 * The processor that owns the connection passes the hub's events to that code with this connection; the session,
 * the login and the permissions are the processor's. The code reads with an {@link IFrameDecoder}, set with
 * {@link #setDecoder}, so the processor's messages are the frames (and {@link FrameHubDecoder#NOTHING}, to ignore).
 * <p>
 * It is also used for a connection a client opened, which has no processor: {@link #isClientMode} is true, there is no
 * one to log in to and every permission is denied, as on a {@code NioClient} connection.
 * <p>
 * There is no {@link NioServer} ({@link #getServer} returns null), and TLS can't be started or stopped through it.
 *
 * @author Tony Bringardner
 */
public class HubNioConnection implements INioConnection {

	private final HubConnection hub;
	/** null for a connection a client opened */
	private final AbstractEventProcessor processor;
	/** the session of a client's connection; a server's is its processor's */
	private final SessionState clientSession;
	private volatile SocketAddress remote;
	private final INioHandler handler;
	private final Map<String, Object> attributes = new ConcurrentHashMap<String, Object>();
	private final AtomicLong bytesIn = new AtomicLong();
	private final AtomicLong bytesOut = new AtomicLong();
	private final long connectTime = System.currentTimeMillis();
	private volatile long lastReadTime = connectTime;
	private volatile long lastWriteTime = connectTime;
	private volatile IFrameDecoder decoder;

	public HubNioConnection(HubConnection hub, AbstractEventProcessor processor, INioHandler handler) {
		this.hub = hub;
		this.processor = Objects.requireNonNull(processor, "processor");
		this.handler = handler;
		this.clientSession = null;
	}

	/** For a connection a client opened with {@link us.bringardner.parley.core.hub.Hub#connect} */
	public HubNioConnection(HubConnection hub, INioHandler handler) {
		this.hub = hub;
		this.processor = null;
		this.handler = handler;
		this.clientSession = new SessionState();
	}

	/** Count a frame of this many bytes as read: the processor says so for each message */
	public void received(int length) {
		bytesIn.addAndGet(length);
		lastReadTime = System.currentTimeMillis();
	}

	@Override
	public long getId() {
		return hub.getId();
	}

	@Override
	public SocketAddress getRemoteAddress() {
		if( processor != null ) {
			return processor.getRemoteAddress();
		}
		SocketAddress ret = remote;
		if( ret == null ) {
			ret = remote = new InetSocketAddress(hub.getRemoteHost(), hub.getRemotePort());
		}
		return ret;
	}

	@Override
	public SocketAddress getLocalAddress() {
		return new InetSocketAddress(hub.getLocalHost(), hub.getLocalPort());
	}

	@Override
	public boolean isOpen() {
		return hub.isOpen();
	}

	@Override
	public boolean isClientMode() {
		return processor == null;
	}

	/** @return null: there is no NioServer. {@link #checkPermission} and the logins ask the processor */
	@Override
	public NioServer getServer() {
		return null;
	}

	@Override
	public INioHandler getHandler() {
		return handler;
	}

	@Override
	public void write(ByteBuffer data) throws IOException {
		int length = data.remaining();
		if( length == 0 ) {
			return;
		}
		if( data.hasArray() ) {
			// INioConnection.write says the buffer is the connection's from here on, so it isn't copied
			hub.writeNoCopy(data.array(), data.arrayOffset()+data.position(), length);
			data.position(data.limit());
		} else {
			byte[] bytes = new byte[length];
			data.get(bytes);
			hub.writeNoCopy(bytes, 0, length);
		}
		bytesOut.addAndGet(length);
		lastWriteTime = System.currentTimeMillis();
	}

	@Override
	public long getPendingWriteBytes() {
		return hub.getPendingBytes();
	}

	@Override
	public void close() {
		hub.close();
	}

	@Override
	public void closeAfterFlush() {
		hub.closeAfterFlush();
	}

	@Override
	public void pauseReading() {
		hub.pauseReading();
	}

	@Override
	public void resumeReading() {
		hub.resumeReading();
	}

	@Override
	public boolean isReadingPaused() {
		return hub.isReadingPaused();
	}

	@Override
	public void startTls() {
		throw new UnsupportedOperationException("TLS isn't started or stopped through a hub connection's INioConnection");
	}

	@Override
	public void stopTls() {
		throw new UnsupportedOperationException("TLS isn't started or stopped through a hub connection's INioConnection");
	}

	@Override
	public boolean isSecure() {
		return hub.isSecure();
	}

	@Override
	public SSLSession getSslSession() {
		return null;
	}

	@Override
	public IFrameDecoder getDecoder() {
		return decoder;
	}

	@Override
	public void setDecoder(IFrameDecoder decoder) {
		this.decoder = decoder;
		hub.setDecoder(new FrameHubDecoder(decoder));
	}

	@Override
	public Object getAttribute(String name) {
		return name == null ? null : attributes.get(name);
	}

	@Override
	public void setAttribute(String name, Object value) {
		if( name == null ) {
			return;
		}
		if( value == null ) {
			attributes.remove(name);
		} else {
			attributes.put(name, value);
		}
	}

	@Override
	public Object removeAttribute(String name) {
		return name == null ? null : attributes.remove(name);
	}

	@Override
	public Map<String, Object> getAttributes() {
		return attributes;
	}

	@Override
	public void setDeadline(long milliSeconds) {
		hub.setDeadline(milliSeconds > 0 ? System.currentTimeMillis()+milliSeconds : 0);
	}

	@Override
	public long getDeadline() {
		return hub.getDeadline();
	}

	@Override
	public long getBytesIn() {
		return bytesIn.get();
	}

	@Override
	public long getBytesOut() {
		return bytesOut.get();
	}

	@Override
	public long getConnectTime() {
		return connectTime;
	}

	@Override
	public long getLastReadTime() {
		return lastReadTime;
	}

	@Override
	public long getLastWriteTime() {
		return lastWriteTime;
	}

	@Override
	public SessionState getSession() {
		return processor == null ? clientSession : processor.getSession();
	}

	@Override
	public Requester getRequester() {
		if( processor != null ) {
			return processor.getRequester();
		}
		return clientSession.getRequester(isSecure(), () -> Requester.connected(
				((InetSocketAddress) getRemoteAddress()).getAddress(), hub.getLocalPort(), isSecure(), Requester.Transport.TCP, ""));
	}

	@Override
	public ParleyPrincipal getPrincipal() {
		return processor == null ? clientSession.getPrincipal() : processor.getPrincipal();
	}

	@Override
	public AuthenticationResult authenticate(Credential credential) {
		if( processor == null ) {
			throw new IllegalStateException("A client connection has no server to log in to");
		}
		return processor.authenticate(credential);
	}

	@Override
	public AuthenticationResult refuseLogin(String reason) {
		return processor == null ? AuthenticationResult.refused(reason) : processor.refuseLogin(reason);
	}

	@Override
	public boolean isTooManyLoginFailures() {
		return processor != null && processor.isTooManyLoginFailures();
	}

	@Override
	public void logout() {
		if( processor == null ) {
			clientSession.loggedOut();
		} else {
			processor.logout();
		}
	}

	@Override
	public AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
		return processor == null ? AuthorizationResult.denied("a client connection") : processor.checkPermission(needed, resource);
	}

	@Override
	public String toString() {
		return hub.toString();
	}
}
