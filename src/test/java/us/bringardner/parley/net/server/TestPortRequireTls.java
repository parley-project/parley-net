package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.net.ServerTestSupport;

/** Whether a login needs TLS is a setting of the port the client came in on; empty is the server's. */
public class TestPortRequireTls {

	private static final String PORTS = "name=plain,port=0;name=tls,port=0,requireTls=true;name=open,port=0,requireTls=false";

	private ParleyServer server;

	@AfterEach
	public void tearDown() throws Exception {
		if( server != null ) {
			server.stop(5000, false);
			assertEquals(0, server.getConnectionCount(), "the server has no connections after it stopped");
		}
	}

	/** Greets each connection with what its processor was told */
	private static final class Teller extends AbstractEventProcessor implements HubProcessor {
		private static final long serialVersionUID = 1L;

		@Override
		public void onConnect(HubConnection connection) {
			try {
				connection.write((isRequireTls()+"\r\n").getBytes(StandardCharsets.US_ASCII));
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}
	}

	private ParleyServer newServer(boolean keyStore) {
		ParleyServer ret = new ParleyServer(0, "porttls");
		if( keyStore ) {
			ret.setKeyStoreType("PKCS12");
			ret.setKeyStoreFileName(ServerTestSupport.KEYSTORE);
			ret.setKeyStorePassword(ServerTestSupport.KEYSTORE_PASSWORD);
		}
		ret.setProcessorFactory(Teller::new);
		return ret;
	}

	private String told(String listener) throws IOException {
		for (ParleyListener l : server.getListeners()) {
			if( l.getName().equals(listener) ) {
				try (Socket s = new Socket("localhost", l.getLocalPort())) {
					s.setSoTimeout(10000);
					return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine();
				}
			}
		}
		throw new AssertionError("No listener "+listener);
	}

	@Test
	public void aPortWithoutTheSettingHasTheServers() throws Exception {
		server = newServer(true);
		server.setListenersSetting(PORTS);
		server.startAndWait(5000);
		assertEquals("false", told("main"));
		assertEquals("false", told("plain"));
		assertEquals("true", told("tls"));
		assertEquals("false", told("open"));
	}

	@Test
	public void aPortsSettingIsUsedInsteadOfTheServers() throws Exception {
		server = newServer(true);
		server.setRequireTls(true);
		server.setListenersSetting(PORTS);
		server.startAndWait(5000);
		assertEquals("true", told("main"));
		assertEquals("true", told("plain"));
		assertEquals("true", told("tls"));
		assertEquals("false", told("open"));
	}

	@Test
	public void aPortThatRequiresTlsNeedsAKeyStore() {
		server = newServer(false);
		server.setListenersSetting("name=tls,port=0,requireTls=true");
		assertThrows(IOException.class, () -> server.startAndWait(5000));
		assertNotNull(server.getStartupError());
		assertFalse(server.isRunning());
	}

	@Test
	public void theValueIsTrueOrFalse() {
		server = newServer(false);
		List<SettingProblem> problems = server.validateSettings(Collections.singletonMap(
				server.propertyName(ParleyServer.PROPERTY_LISTENERS), "name=tls,port=0,requireTls=yes"));
		assertTrue(problems.toString().contains("requireTls \"yes\" is not true or false"), problems.toString());
	}

	@Test
	public void theServersOwnPortHasTheServersSetting() throws Exception {
		server = newServer(true);
		server.startAndWait(5000);
		assertThrows(IllegalStateException.class, () -> server.getListeners().get(0).setRequireTls(true));
	}
}
