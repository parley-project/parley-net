package us.bringardner.parley.net.nio;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;

/** A listener may be closed as soon as it is open, while the hub's accept thread is still starting */
public class HubCloseRaceTest {

	@Test
	void closingAListenerWhileTheAcceptThreadStartsDoesNotHang() {
		assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
			for (int i = 0; i < 2000; i++) {
				try (ChannelHub hub = new ChannelHub("race", null)) {
					HubListener l = hub.listen(new HubListenerSettings(0).factory(c -> null));
					l.close();
					assertFalse(l.isOpen());
				}
			}
		});
	}
}
