package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.net.server.AbstractEventProcessor;
import us.bringardner.parley.net.server.CloseReason;
import us.bringardner.parley.net.server.ParleyServer;

/** A hub connection reads in bigger pieces only when it is busy */
public class HubReadBufferTest {

	private static int bufferSize(HubConnection c) throws Exception {
		Field f = ChannelConnection.class.getDeclaredField("nio");
		f.setAccessible(true);
		return ((NioConnection) f.get(c)).getInputBufferSize();
	}

	private static void await(AtomicLong count, long target) throws InterruptedException {
		while( count.get() < target ) {
			Thread.sleep(5);
		}
	}

	@Test
	@Timeout(30)
	public void theBufferGrowsWhenReadsFillIt() throws Exception {
		AtomicLong received = new AtomicLong();
		AtomicReference<HubConnection> connection = new AtomicReference<HubConnection>();
		ParleyServer server = new ParleyServer(0, () -> new AbstractEventProcessor() {
			@Override
			public void onConnect(HubConnection c) {
				connection.set(c);
			}

			@Override
			public void onMessage(HubConnection c, Object message) {
				received.addAndGet(((byte[]) message).length);
			}

			@Override
			public void replyClosing(CloseReason reason) throws IOException {
			}
		}) {
			@Override
			protected boolean isLoginRequired() {
				return false;
			}
		};
		server.startAndWait(5000);
		try (Socket s = new Socket("127.0.0.1", server.getLocalPort())) {
			OutputStream out = s.getOutputStream();
			out.write(1);
			await(received, 1);
			assertEquals(NioConnection.DEFAULT_INITIAL_INPUT_BUFFER, bufferSize(connection.get()), "quiet");
			byte[] data = new byte[4*1024*1024];
			out.write(data);
			await(received, 1+data.length);
			int size = bufferSize(connection.get());
			assertTrue(size > NioConnection.DEFAULT_INITIAL_INPUT_BUFFER && size <= ChannelHub.MAX_READ_BUFFER, "busy: "+size);
		} finally {
			server.stop();
		}
	}
}
