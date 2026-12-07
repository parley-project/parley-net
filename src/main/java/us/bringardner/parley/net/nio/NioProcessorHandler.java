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
package us.bringardner.parley.net.nio;

import java.io.ByteArrayInputStream;

import us.bringardner.parley.net.Processor;
import us.bringardner.parley.net.server.SessionLog;

/**
 * Runs a {@link Processor} from NIO's events: the counterpart of ProcessorRunner on the blocking
 * server. One handler serves one connection.
 *
 * @author Tony Bringardner
 */
final class NioProcessorHandler implements INioHandler {

	private final Processor processor;
	private volatile NioSharedConnection shared;

	NioProcessorHandler(Processor processor) {
		this.processor = processor;
	}

	@Override
	public void onConnect(INioConnection connection) throws Exception {
		NioSharedConnection c = new NioSharedConnection((NioConnection)connection);
		shared = c;
		processor.setServer(connection.getServer());
		processor.setConnection(c);
		connection.setDecoder(new StreamFrameDecoder(processor.newFrameDecoder()));
		processor.onConnect(c);
	}

	@Override
	public void onMessage(INioConnection connection, java.nio.ByteBuffer frame) throws Exception {
		NioSharedConnection c = shared;
		byte[] bytes = new byte[frame.remaining()];
		frame.get(bytes);
		try {
			processor.onFrame(c, new ByteArrayInputStream(bytes));
		} catch (java.io.IOException e) {
			// the session ends, as on the blocking server
			processor.getSession().setCloseReason(SessionLog.REASON_ERROR);
			processor.onError(c, e);
			connection.close();
			return;
		} catch (Exception e) {
			// a failed frame does not end the session
			processor.onError(c, e);
		}
		if( c.isOpen() && processor.isTooManyLoginFailures() ) {
			processor.getSession().setCloseReason(SessionLog.REASON_TOO_MANY_LOGIN_FAILURES);
			processor.onTooManyLoginFailures(c);
			connection.closeAfterFlush();
		}
	}

	@Override
	public void onIdle(INioConnection connection) throws Exception {
		processor.onIdle(shared);
	}

	@Override
	public void onDeadline(INioConnection connection) throws Exception {
		processor.onDeadline(shared);
	}

	@Override
	public void onError(INioConnection connection, Throwable error) {
		processor.onError(shared, error);
	}

	@Override
	public void onClose(INioConnection connection) {
		NioSharedConnection c = shared;
		if( c != null ) {
			processor.onClose(c);
		}
	}
}
