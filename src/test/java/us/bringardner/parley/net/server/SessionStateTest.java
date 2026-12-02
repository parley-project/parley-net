package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.iam.Requester;

class SessionStateTest {

	private static Requester maker() {
		return Requester.connected(null, 0, false, Requester.Transport.TCP, "test");
	}

	@Test
	void theFirstCloseReasonIsKept() {
		SessionState s = new SessionState("Test-1");
		assertEquals("Test-1", s.getId());
		assertNull(s.getCloseReason());
		s.setCloseReason(null);
		assertNull(s.getCloseReason());
		s.setCloseReason(SessionLog.REASON_CLIENT_QUIT);
		s.setCloseReason(SessionLog.REASON_ERROR);
		assertEquals(SessionLog.REASON_CLIENT_QUIT, s.getCloseReason());
	}

	@Test
	void theRequesterIsMadeOnceAndFollowsTls() {
		SessionState s = new SessionState();
		assertNull(s.getPrincipal());
		Requester first = s.getRequester(false, SessionStateTest::maker);
		assertSame(first, s.getRequester(false, () -> {
			throw new AssertionError("made again");
		}));
		assertFalse(first.isSecure());
		assertTrue(s.getRequester(true, SessionStateTest::maker).isSecure());
		s.loggedOut();
		s.reset();
		assertNotNull(s.getRequester(false, SessionStateTest::maker));
	}

	@Test
	void noLoginLimitsWithoutACoreServer() {
		SessionState s = new SessionState();
		assertNull(s.getLoginFailures(null));
		assertFalse(s.isTooManyLoginFailures("not a server"));
	}
}
