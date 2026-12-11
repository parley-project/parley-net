package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.net.TestFiles;

/** The registry makes its first administrator, and keeps its last one. */
public class FileUserRegistryAdministratorTest {

	@TempDir
	Path tempDir;

	private FileUserRegistry registry(String text) throws Exception {
		FileSource dir = TestFiles.local(tempDir);
		FileUserRegistry r = new FileUserRegistry();
		r.initialize(TestFiles.write(dir.getChild("users.txt"), text));
		return r;
	}

	private static BasicParleyPermission admin() {
		return new BasicParleyPermission("ADMIN", null);
	}

	@Test
	public void withNoAdministratorTheSuperUserMakesOneAndNoPrincipalChangesAnything() throws Exception {
		try (FileUserRegistry r = registry("# none\n")) {
			PrincipalChanges c = new PrincipalChanges().createUser("tony@example.com").setPassword("tony@example.com", "secret-pw".toCharArray())
					.setAttribute("tony@example.com", "maildrop", "example.com/tony").grant("tony@example.com", admin());
			assertFalse(r.apply(null, c), "null is nobody, even with no administrator");
			assertEquals(null, r.findPrincipal("tony@example.com"));
			assertTrue(r.canModify(UserRegistry.SUPER_USER));
			assertTrue(r.apply(UserRegistry.SUPER_USER, c));
			ParleyPrincipal tony = r.findPrincipal("tony@example.com");
			assertNotNull(tony);
			assertTrue(r.canModify(tony));
		}
	}

	@Test
	public void onceThereIsAnAdministratorNoPrincipalChangesAnything() throws Exception {
		try (FileUserRegistry r = registry("root , pw , ADMIN\n")) {
			PrincipalChanges c = new PrincipalChanges().createUser("eve").grant("eve", admin());
			assertFalse(r.apply(null, c));
			assertEquals(null, r.findPrincipal("eve"));
		}
	}

	@Test
	public void theSuperUserIsNotInTheFileAndItsNameIsReserved() throws Exception {
		try (FileUserRegistry r = registry("root , pw , ADMIN\n")) {
			assertEquals(null, r.findPrincipal(UserRegistry.SUPER_USER.getName()));
			assertEquals(null, r.findPrincipal(UserRegistry.SUPER_USER.getId()));
			assertThrows(IllegalArgumentException.class,
					() -> r.apply(UserRegistry.SUPER_USER, new PrincipalChanges().createUser(UserRegistry.SUPER_USER.getName())));
		}
	}

	@Test
	public void theLastEnabledAdministratorCantBeDeletedLoseAdminOrBeTurnedOff() throws Exception {
		try (FileUserRegistry r = registry("root , pw , ADMIN|READ\nuser , pw , READ\n")) {
			ParleyPrincipal root = r.findPrincipal("root");
			assertThrows(IllegalArgumentException.class, () -> r.apply(root, new PrincipalChanges().delete("root")));
			assertThrows(IllegalArgumentException.class, () -> r.apply(root, new PrincipalChanges().revoke("root", admin())));
			assertThrows(IllegalArgumentException.class, () -> r.apply(root, new PrincipalChanges().setEnabled("root", false)));
			assertNotNull(r.findPrincipal("root"));
			// a second administrator lets the first go
			assertTrue(r.apply(root, new PrincipalChanges().grant("user", admin())));
			assertTrue(r.apply(root, new PrincipalChanges().delete("root")));
			assertEquals(null, r.findPrincipal("root"));
		}
	}
}
