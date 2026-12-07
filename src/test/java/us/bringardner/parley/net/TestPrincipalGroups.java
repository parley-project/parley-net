package us.bringardner.parley.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.net.server.FileUserRegistry;
import us.bringardner.parley.net.server.BlockingServer;

/** Groups from the user file. */
public class TestPrincipalGroups {

	private static List<String> names(Iterable<ParleyPrincipal> principals) {
		List<String> ret = new ArrayList<String>();
		for (ParleyPrincipal p : principals) {
			ret.add(p.getName());
		}
		return ret;
	}

	@Test
	public void groupsComeFromTheGroupsParameter() throws Exception {
		FileUserRegistry registry = ServerTestSupport.registry(
				"tony@bringardner.us, pw, READ|WRITE, maildrop=t|groups=sales@bringardner.us; support@bringardner.us;sales@bringardner.us",
				"bob@bringardner.us, pw, READ, groups=sales@bringardner.us");
		ParleyPrincipal tony = registry.findPrincipal("tony@bringardner.us");
		assertEquals(Arrays.asList("sales@bringardner.us", "support@bringardner.us"), names(registry.findGroups(tony)), "in order, no duplicates");
		assertNull(tony.getAttribute(FileUserRegistry.PARAMETER_GROUPS), "groups aren't an attribute");
		assertEquals("t", tony.getAttribute("maildrop"));
		ParleyPrincipal bob = registry.findPrincipal("bob@bringardner.us");
		assertEquals(Arrays.asList("sales@bringardner.us"), names(registry.findGroups(bob)));
		assertEquals(registry.findGroups(tony).iterator().next(), registry.findGroups(bob).iterator().next(), "one principal per group");

		// a copy
		registry.findGroups(tony).clear();
		assertEquals(2, registry.findGroups(tony).size());

		// groups hold nothing in a file
		ParleyPrincipal sales = registry.findPrincipal("sales@bringardner.us");
		assertTrue(registry.findPermissions(ServerTestSupport.requester(), sales, null).isEmpty());
		assertTrue(registry.findGroups(sales).isEmpty(), "groups don't nest");
	}

	/** Permission names ignore case now (they were compared exactly before parley-iam). */
	@Test
	public void permissionNamesIgnoreCase() {
		FileUserRegistry registry = ServerTestSupport.registry("a, pw, ADMIN");
		BlockingServer svr = new BlockingServer(0, "CaseServer-" + System.nanoTime());
		svr.setUserRegistry(registry);
		AuthenticationResult in = ServerTestSupport.login(svr, "a", "pw");
		assertTrue(svr.checkPermission(ServerTestSupport.requester().loggedIn(in), new BasicParleyPermission("admin", null), null).isAllowed());
	}
}
