package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.InetAddress;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.net.ServerTestSupport;

/**
 * Before Java 13 a server offers TLS 1.2 only: a TLS 1.3 session can be resumed just once there,
 * which breaks a client that resumes one session for several connections (FTP data connections).
 */
public class TestTlsProtocols {

	private static final boolean OLD_JAVA = Runtime.version().feature() < 13;

	private ParleyServer server;

	@AfterEach
	public void tearDown() throws Exception {
		if( server != null ) {
			server.stop(5000, false);
			assertEquals(0, server.getConnectionCount(), "the server has no connections after it stopped");
		}
	}

	private static final class Quiet extends AbstractEventProcessor implements HubProcessor {
		private static final long serialVersionUID = 1L;

		@Override
		public void onConnect(HubConnection connection) {
		}
	}

	private ParleyServer newServer() {
		ParleyServer ret = new ParleyServer(0, "tlsprotocols");
		ret.setKeyStoreType("PKCS12");
		ret.setKeyStoreFileName(ServerTestSupport.KEYSTORE);
		ret.setKeyStorePassword(ServerTestSupport.KEYSTORE_PASSWORD);
		ret.setSecure(true);
		ret.setProcessorFactory(Quiet::new);
		return ret;
	}

	/** @return the protocol a client that offers everything it has ends up with */
	private String negotiated() throws Exception {
		SSLContext ctx = SSLContext.getInstance("TLS");
		ctx.init(null, new TrustManager[] { new X509TrustManager() {
			@Override
			public void checkClientTrusted(X509Certificate[] chain, String authType) {
			}

			@Override
			public void checkServerTrusted(X509Certificate[] chain, String authType) {
			}

			@Override
			public X509Certificate[] getAcceptedIssuers() {
				return new X509Certificate[0];
			}
		} }, null);
		try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(InetAddress.getLoopbackAddress(),
				server.getListeners().get(0).getLocalPort())) {
			s.setSoTimeout(10000);
			s.startHandshake();
			return s.getSession().getProtocol();
		}
	}

	@Test
	public void theDefaultDependsOnTheJavaVersion() throws Exception {
		server = newServer();
		server.startAndWait(5000);
		assertEquals(OLD_JAVA ? "TLSv1.2" : "TLSv1.3", negotiated());
	}

	@Test
	public void aProtocolThatWasChosenIsKept() throws Exception {
		server = newServer();
		server.setProtocol("TLSv1.3");
		assertNull(server.getTlsProtocols());
		server.startAndWait(5000);
		assertEquals("TLSv1.3", negotiated());
	}

	@Test
	public void aForcedVersionIsKept() {
		String old = System.getProperty(SecureBaseObject.PROPERTY_FORCE_TLS_VERSION);
		System.setProperty(SecureBaseObject.PROPERTY_FORCE_TLS_VERSION, "TLSv1.3");
		try {
			assertNull(newServer().getTlsProtocols());
		} finally {
			if( old == null ) {
				System.clearProperty(SecureBaseObject.PROPERTY_FORCE_TLS_VERSION);
			} else {
				System.setProperty(SecureBaseObject.PROPERTY_FORCE_TLS_VERSION, old);
			}
		}
	}
}
