package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;

import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubConformanceTest;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProvider;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.hub.Hubs;
import us.bringardner.parley.net.ServerTestSupport;

/**
 * The channel hub against everything every hub must do. TLS here is real: the handshake runs between the two ends of each
 * connection with the test key, which both sides trust, so the profile has the keys and doesn't check the host name.
 */
@Tag("smoke")
public class ChannelHubConformanceTest extends HubConformanceTest {

	@Override
	protected Hub newHub(HubOwner owner) {
		return new ChannelHub("TestHub", owner);
	}

	@Override
	protected HubTlsProfile tlsProfile() throws Exception {
		KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		kmf.init(ServerTestSupport.keyStore(), ServerTestSupport.PASSWORD);
		final SSLContext context = SSLContext.getInstance("TLS");
		context.init(kmf.getKeyManagers(), ServerTestSupport.trustingTestCertificate(), null);
		return new HubTlsProfile() {
			@Override
			public SSLContext getSslContext() {
				return context;
			}

			@Override
			public boolean isHostnameVerified() {
				return false;
			}
		};
	}

	@Test
	void theProviderIsFoundThroughServiceLoaderAndPickedFirst() {
		boolean found = false;
		for (HubProvider p : Hubs.getProviders()) {
			found |= p instanceof ChannelHubProvider;
		}
		assertTrue(found);
		assertEquals(ChannelHubProvider.NAME, Hubs.getProviders().get(0).getName());
		Hub hub = Hubs.create(null);
		try {
			assertTrue(hub instanceof ChannelHub);
		} finally {
			hub.close();
		}
	}
}
