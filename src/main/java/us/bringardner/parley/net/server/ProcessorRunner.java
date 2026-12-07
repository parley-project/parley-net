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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.io.LineTooLongException;
import us.bringardner.parley.net.BlockingConnection;
import us.bringardner.parley.net.IConnection;
import us.bringardner.parley.net.IProcessor;
import us.bringardner.parley.net.Processor;
import us.bringardner.parley.net.SocketConnection;
import us.bringardner.parley.net.frame.FrameDecoder;

/**
 * Runs a thread-free {@link Processor} on a thread of {@link BlockingServer}: it reads the
 * connection, cuts what it reads into frames with the processor's {@link FrameDecoder}, and raises
 * the processor's events. To the server it is an {@link IProcessor}, so what the server does for
 * the processors it has (the session list, the idle sweep, closing at stop) works for it unchanged.
 * <p>
 * The session's state is the processor's own; this class passes the calls on.
 *
 * @since 2.0.0
 */
public class ProcessorRunner extends BaseThread implements IProcessor {

	/** The most a frame may hold back while the stream is marked, so a read that times out can start again. */
	private static final int MARK_LIMIT = 1 << 20;

	private final Processor processor;
	private BlockingServer server;
	private IConnection connection;
	private BlockingConnection shared;
	private volatile String pendingGreeting;

	public ProcessorRunner(Processor processor) {
		this.processor = processor;
	}

	/** @return the processor this thread runs */
	public Processor getProcessor() {
		return processor;
	}

	/** Set by the server: the greeting its setting asks for, which is written before the first event. */
	public void setPendingGreeting(String greeting) {
		this.pendingGreeting = greeting;
	}

	// ------------------------------------------------------------------ the session, which is the processor's

	@Override
	public void setServer(BlockingServer server) {
		setSecure(server.isSecure());
		this.server = server;
		processor.setServer(server);
	}

	@Override
	public BlockingServer getServer() {
		return server;
	}

	@Override
	public SessionState getSession() {
		return processor.getSession();
	}

	@Override
	public void setConnection(IConnection connection) {
		if (!(connection instanceof SocketConnection)) {
			throw new IllegalArgumentException("A Processor runs on a socket connection, not on " + connection);
		}
		this.connection = connection;
		this.shared = new BlockingConnection((SocketConnection) connection, server::schedule, this::deadlinePassed);
		processor.setConnection(shared);
	}

	@Override
	public IConnection getConnection() {
		return connection;
	}

	@Override
	public Requester getRequester() {
		return processor.getRequester();
	}

	@Override
	public ParleyPrincipal getPrincipal() {
		return processor.getPrincipal();
	}

	@Override
	public AuthenticationResult authenticate(Credential credential) {
		return processor.authenticate(credential);
	}

	@Override
	public AuthenticationResult refuseLogin(String reason) {
		return processor.refuseLogin(reason);
	}

	@Override
	public boolean isTooManyLoginFailures() {
		return processor.isTooManyLoginFailures();
	}

	@Override
	public void logout() {
		processor.logout();
	}

	@Override
	public Map<String, Object> getSessionValues() {
		return processor.getSessionValues();
	}

	@Override
	public void setSessionValue(String name, Object value) {
		processor.setSessionValue(name, value);
	}

	@Override
	public Object getSessionValue(String name) {
		return processor.getSessionValue(name);
	}

	@Override
	public Object removeSessionValue(String name) {
		return processor.removeSessionValue(name);
	}

	@Override
	public Object removeServerRuntimeValue(String name) {
		return processor.removeServerRuntimeValue(name);
	}

	@Override
	public Map<String, Object> getServerRuntimeValues() {
		return processor.getServerRuntimeValues();
	}

	@Override
	public void setServerRuntimeValue(String name, Object value) {
		processor.setServerRuntimeValue(name, value);
	}

	@Override
	public Object getServerRuntimeValue(String name) {
		return processor.getServerRuntimeValue(name);
	}

	@Override
	public void replyClosing(CloseReason reason) throws IOException {
		processor.replyClosing(reason);
	}

	@Override
	public ReentrantLock getOutputLock() {
		return processor.getOutputLock();
	}

	// ------------------------------------------------------------------ the events

	private void deadlinePassed() {
		try {
			processor.onDeadline(shared);
		} catch (Throwable e) {
			processor.onError(shared, e);
		}
	}

	@Override
	public void run() {
		running = true;
		try {
			if (startSession()) {
				loop();
			}
		} finally {
			if (!stopping) {
				stop();
			}
			running = false;
			// a write that failed half way may have left the output lock held: a goodbye must not wait for it
			ReentrantLock lock = getOutputLock();
			while (lock.isHeldByCurrentThread()) {
				lock.unlock();
			}
			endSession();
		}
	}

	/** The greeting the server's setting asks for, then the connect event; false if the session can't go on. */
	private boolean startSession() {
		try {
			// wake up every poll to see whether the session is idle (a read that times out is not an error)
			connection.setTimeout(AbstractCommandProcessor.IDLE_POLL_MS);
			String greeting = pendingGreeting;
			pendingGreeting = null;
			if (greeting != null) {
				shared.writeLine(greeting);
			}
			processor.onConnect(shared);
			return true;
		} catch (IOException e) {
			failed(e);
		} catch (Exception e) {
			processor.onError(shared, e);
			processor.getSession().setCloseReason(SessionLog.REASON_ERROR);
		}
		return false;
	}

	private void loop() {
		FrameDecoder decoder = processor.newFrameDecoder();
		while (running && !stopping && shared.isOpen()) {
			byte[] frame;
			try {
				InputStream in = shared.getInputStream();
				in.mark(MARK_LIMIT);
				try {
					frame = decoder.decode(in);
				} catch (SocketTimeoutException e) {
					// the read timeout is the poll: what was read of the frame is read again
					in.reset();
					if (isIdle()) {
						processor.onIdle(shared);
					}
					continue;
				}
			} catch (LineTooLongException e) {
				processor.getSession().setCloseReason(SessionLog.REASON_LINE_TOO_LONG);
				processor.onError(shared, e);
				return;
			} catch (IOException e) {
				failed(e);
				return;
			} catch (Exception e) {
				processor.onError(shared, e);
				return;
			}
			if (frame == null) {
				// the client closed the connection
				return;
			}
			try {
				processor.onFrame(shared, new ByteArrayInputStream(frame));
			} catch (IOException e) {
				failed(e);
				return;
			} catch (Exception e) {
				// a failed frame does not end the session
				processor.onError(shared, e);
			}
			try {
				if (shared.isOpen() && processor.isTooManyLoginFailures()) {
					processor.getSession().setCloseReason(SessionLog.REASON_TOO_MANY_LOGIN_FAILURES);
					processor.onTooManyLoginFailures(shared);
					return;
				}
			} catch (Exception e) {
				processor.onError(shared, e);
				return;
			}
		}
	}

	// idle for longer than the server allows, by the time of the last read
	private boolean isIdle() {
		long max = server == null ? 0 : server.getMaxIdleTime();
		return max > 0 && System.currentTimeMillis() - connection.getLastReadTime() > max;
	}

	private void failed(IOException e) {
		SessionState session = processor.getSession();
		if (AbstractCommandProcessor.isTlsHandshakeFailure(e)) {
			session.setCloseReason(SessionLog.REASON_TLS_HANDSHAKE_FAILED);
		} else if (e instanceof java.net.SocketException || e instanceof ConnectionLostException) {
			session.setCloseReason(SessionLog.REASON_CONNECTION_LOST);
		} else if (shared.isOpen() && !stopping) {
			session.setCloseReason(SessionLog.REASON_ERROR);
		}
		processor.onError(shared, e);
	}

	/**
	 * Let the processor release what the session holds, close the connection, and take the session
	 * off the server's list. The clean-up comes before the close, so a client that reconnects as
	 * soon as it sees the close finds what the session held free.
	 */
	private void endSession() {
		try {
			processor.onClose(shared);
		} catch (Throwable e) {
			logError("Error ending the session", e);
		}
		try {
			shared.close();
		} catch (IOException e) {
			logDebug("Error closing the connection: " + e);
		}
		try {
			server.removeClient(this);
		} catch (RuntimeException e) {
			logError("Error removing the session from the server", e);
		}
	}
}
