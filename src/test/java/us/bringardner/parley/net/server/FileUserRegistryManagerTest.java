package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.EntityId;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.StoredCredentialType;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.credential.ProofCredential;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.net.TestFiles;

/**
 * A user file's users and groups found and managed through UserRegistry, on the local file system
 * and on a memory file system (To-Do 18.8 C6).
 */
public class FileUserRegistryManagerTest {

	@TempDir
	Path tempDir;

	private FileSource dir;

	private void on(String type) throws Exception {
		dir = TestFiles.folder(type, tempDir);
	}

	private static final String FILE = "# the users\n"
			+ "alice , secret , READ|WRITE , maildrop=alice\n"
			+ "bob , other , READ , groups=sales\n"
			+ "\n"
			+ "carol , third , READ\n";

	private FileSource users(String text) throws Exception {
		return TestFiles.write(dir.getChild("users.txt"), text);
	}

	private static FileUserRegistry open(FileSource f) throws Exception {
		FileUserRegistry registry = new FileUserRegistry();
		registry.initialize(f);
		return registry;
	}

	private static String read(FileSource f) throws Exception {
		return TestFiles.read(f);
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void groupsAreFoundBothWays(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE + "dave , fourth , READ , groups=sales;support\n"))) {
			ParleyPrincipal sales = registry.findPrincipal("sales");
			ParleyPrincipal bob = registry.findPrincipal("bob");
			ParleyPrincipal dave = registry.findPrincipal("dave");
			assertEquals(UserRegistry.Kind.GROUP, sales.getKind());
			assertEquals(Set.of(sales), registry.findGroups(bob));
			assertEquals(2, registry.findGroups(dave).size());
			assertEquals(Set.of(bob, dave), registry.findMembers(sales));
			assertEquals(0, registry.findMembers(bob).size(), "a user has no members");
			assertEquals(0, registry.findGroups(sales).size(), "groups don't nest here");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aNewGroupIsKeptOnItsOwnLine(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal support = registry.createGroup("support@bringardner.us");
			assertEquals(UserRegistry.Kind.GROUP, support.getKind());
			assertEquals(0, registry.findMembers(support).size());
			assertTrue(read(f).endsWith("carol , third , READ\ngroup: support@bringardner.us\n"), read(f));

			// another registry reading the same file sees it
			try (FileUserRegistry other = open(f)) {
				ParleyPrincipal found = other.findPrincipal("support@bringardner.us");
				assertNotNull(found);
				assertEquals(support.getId(), found.getId());
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void addingAndRemovingMembersEditsTheUsersLines(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal alice = registry.findPrincipal("alice");
			ParleyPrincipal bob = registry.findPrincipal("bob");
			ParleyPrincipal support = registry.createGroup("support");
			ParleyPrincipal sales = registry.findPrincipal("sales");

			assertTrue(registry.addMember(support, alice));
			assertFalse(registry.addMember(support, alice), "already a member");
			assertTrue(registry.addMember(sales, alice));
			assertTrue(read(f).contains("alice , secret , READ|WRITE , maildrop=alice|groups=support;sales\n"), read(f));
			assertEquals("alice", registry.findPrincipal("alice").getAttribute("maildrop"), "other parameters are kept");
			assertEquals(Set.of(alice, bob), registry.findMembers(sales));

			assertTrue(registry.removeMember(sales, bob));
			assertFalse(registry.removeMember(sales, bob));
			assertTrue(read(f).contains("bob , other , READ\n"), "the groups field goes when it's empty: " + read(f));
			assertEquals(Set.of(alice), registry.findMembers(sales));

			assertTrue(registry.removeMember(sales, alice));
			assertNotNull(registry.findPrincipal("sales"), "a group left empty stays");
			assertTrue(read(f).contains("group: sales\n"), read(f));
			assertTrue(read(f).startsWith("# the users\n"), "comments are kept");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void deletingAGroupTakesItOffEveryLine(String type) throws Exception {
		on(type);
		FileSource f = users(FILE + "dave , fourth , READ , groups=sales;support\ngroup: sales\n");
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal sales = registry.findPrincipal("sales");
			assertTrue(registry.deletePrincipal(sales));
			assertFalse(registry.deletePrincipal(sales));
			assertNull(registry.findPrincipal("sales"));
			String text = read(f);
			assertFalse(text.contains("sales"), text);
			assertTrue(text.contains("dave , fourth , READ , groups=support\n"), text);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void changesThatCantWorkAreRefused(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE))) {
			final ParleyPrincipal sales = registry.findPrincipal("sales");
			final ParleyPrincipal alice = registry.findPrincipal("alice");
			final ParleyPrincipal support = registry.createGroup("support");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.createGroup("alice");
				}
			}, "the name of a user");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.createGroup("sales");
				}
			}, "the name of a group");
			for (final String bad : Arrays.asList("a,b", "a;b", "a|b", "a=b", " a", "#a", "")) {
				assertRefused(new Executable() {
					@Override
					public void execute() throws Throwable {
						registry.createGroup(bad);
					}
				}, "a name the file can't hold: '" + bad + "'");
			}
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.addMember(sales, support);
				}
			}, "groups don't nest");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.addMember(alice, alice);
				}
			}, "a user isn't a group");
		}
	}

	@Test
	public void usersFromAClassPathResourceCantBeChanged() throws Exception {
		try (final FileUserRegistry registry = new FileUserRegistry()) {
			registry.parseLine("bob , other , READ , groups=sales");
			final ParleyPrincipal sales = registry.findPrincipal("sales");
			assertNotNull(sales);
			assertThrows(UnsupportedOperationException.class, new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.deletePrincipal(sales);
				}
			});
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void theFileKeepsItsPermissions(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		if (TestFiles.LOCAL.equals(type) && us.bringardner.parley.files.FileSourceFactory.isWindows()) {
			return; // no owner, group and other bits on Windows
		}
		// rw-------
		assertTrue(f.setOwnerReadable(true) & f.setOwnerWritable(true) & f.setOwnerExecutable(false)
				& f.setGroupReadable(false) & f.setGroupWritable(false) & f.setGroupExecutable(false)
				& f.setOtherReadable(false) & f.setOtherWritable(false) & f.setOtherExecutable(false));
		java.nio.file.attribute.GroupPrincipal group = f.getGroup();
		try (FileUserRegistry registry = open(f)) {
			registry.createGroup("support");
		}
		FileSource now = dir.getChild("users.txt");
		assertTrue(read(now).contains("group: support"), "it was changed");
		assertEquals("rw-------", bits(now));
		assertEquals(group, now.getGroup());
		assertEquals(1, dir.list().length, "no temporary file is left: " + Arrays.toString(dir.list()));
	}

	@Test
	public void withGroupsKeepsTheOtherFields() {
		List<String> none = new ArrayList<String>();
		assertEquals("a , p , READ , groups=x", FileUserRegistry.withGroups("a , p , READ", Arrays.asList("x")));
		assertEquals("a , p , READ , groups=x;y", FileUserRegistry.withGroups("a , p , READ ", Arrays.asList("x", "y")));
		assertEquals("a , p , READ , m=1|groups=y", FileUserRegistry.withGroups("a , p , READ , m=1|groups=x", Arrays.asList("y")));
		assertEquals("a , p , READ , m=1", FileUserRegistry.withGroups("a , p , READ , groups=x|m=1", none));
		assertEquals("a , p , READ", FileUserRegistry.withGroups("a , p , READ , groups=x", none));
		assertEquals("a , p , READ , , extra", FileUserRegistry.withGroups("a , p , READ , groups=x, extra", none));
	}

	private static String bits(FileSource f) throws Exception {
		return (f.canOwnerRead() ? "r" : "-") + (f.canOwnerWrite() ? "w" : "-") + (f.canOwnerExecute() ? "x" : "-")
				+ (f.canGroupRead() ? "r" : "-") + (f.canGroupWrite() ? "w" : "-") + (f.canGroupExecute() ? "x" : "-")
				+ (f.canOtherRead() ? "r" : "-") + (f.canOtherWrite() ? "w" : "-") + (f.canOtherExecute() ? "x" : "-");
	}

	private static AuthenticationResult.Status login(FileUserRegistry registry, String user, String password) {
		Requester r = Requester.connected(null, 110, true, Requester.Transport.TCP, "pop3");
		return registry.authenticate(new PasswordCredential(user, password.toCharArray(), r)).getStatus();
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void usersAreManagedThroughTheFile(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal jose = registry.createUser("jose@bringardner.us");
			assertTrue(read(f).endsWith("jose@bringardner.us , , \n"), read(f));
			assertEquals(AuthenticationResult.Status.REFUSED, login(registry, "jose@bringardner.us", ""), "no password: no login, not even an empty one");

			registry.setPassword(jose, "pw".toCharArray());
			assertTrue(read(f).contains("jose@bringardner.us , {PBKDF2}"), read(f));
			assertEquals(AuthenticationResult.Status.AUTHENTICATED, login(registry, "jose@bringardner.us", "pw"));

			ParleyPrincipal changed = registry.setAttribute(jose, "maildrop", "jose");
			assertEquals("jose", changed.getAttribute("maildrop"));
			assertEquals(jose, changed);
			assertEquals(null, registry.setAttribute(jose, "maildrop", null).getAttribute("maildrop"));

			assertTrue(registry.removePassword(jose));
			assertFalse(registry.removePassword(jose));
			assertEquals(AuthenticationResult.Status.REFUSED, login(registry, "jose@bringardner.us", "pw"));

			assertTrue(registry.deletePrincipal(jose));
			assertFalse(read(f).contains("jose"), read(f));
			assertNull(registry.findPrincipal("jose@bringardner.us"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aNewUserDoesntTurnScramOff(String type) throws Exception {
		on(type);
		FileSource f = users("a , " + FileUserRegistry.hashPasswordWithScram("pw".toCharArray()) + " , READ\n");
		try (FileUserRegistry registry = open(f)) {
			assertTrue(registry.supports(ProofCredential.class, StoredCredentialType.SCRAM_SHA_256));
			registry.createUser("b");
			assertTrue(registry.supports(ProofCredential.class, StoredCredentialType.SCRAM_SHA_256), "b has no password, so it doesn't count");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aTurnedOffUserIsAsIfGone(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal bob = registry.findPrincipal("bob");
			ParleyPrincipal sales = registry.findPrincipal("sales");
			registry.setEnabled(bob, false);
			assertTrue(read(f).contains("bob , other , READ , groups=sales|enabled=false\n"), read(f));
			assertFalse(registry.isEnabled(bob));
			assertTrue(registry.isEnabled(sales), "a group is always on");
			assertEquals(AuthenticationResult.Status.REFUSED, login(registry, "bob", "other"));
			assertNull(registry.findPrincipal("bob"));
			assertNull(registry.findPrincipal(bob.getId()));
			assertEquals(0, registry.findMembers(sales).size());
			assertEquals(java.util.List.of(bob), registry.findPrincipals("b", UserRegistry.Kind.USER, 0), "listed, so it can be turned on");
			assertEquals(null, bob.getAttribute("enabled"), "not an attribute");
			assertEquals(java.util.Set.of(sales), registry.findDirectGroups(bob), "a management page still sees its groups");
			assertEquals(0, registry.findDirectGroups(sales).size(), "groups don't nest in a user file");

			// changed while it is off: written to the file, and the servers still see none of it
			registry.removeMember(sales, bob);
			assertEquals(0, registry.findDirectGroups(bob).size());
			registry.addMember(sales, bob);
			assertEquals(java.util.Set.of(sales), registry.findDirectGroups(bob));
			assertEquals(0, registry.findMembers(sales).size());
			assertEquals(0, registry.findGroups(bob).size());

			registry.setEnabled(bob, true);
			assertTrue(read(f).contains("bob , other , READ , groups=sales\n"), read(f));
			assertEquals(AuthenticationResult.Status.AUTHENTICATED, login(registry, "bob", "other"));
			assertEquals(java.util.Set.of(sales), registry.findGroups(bob));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void groupsHaveAttributesOnTheirOwnLine(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal sales = registry.findPrincipal("sales");
			ParleyPrincipal changed = registry.setAttribute(sales, "mailbox", "Sales");
			assertEquals("Sales", changed.getAttribute("mailbox"));
			assertTrue(read(f).endsWith("group: sales , mailbox=Sales\n"), read(f));
			ParleyPrincipal bob = registry.findPrincipal("bob");
			assertEquals("Sales", registry.findGroups(bob).iterator().next().getAttribute("mailbox"), "found through a member too");
			registry.setAttribute(sales, "mailbox", "S2");
			assertTrue(read(f).endsWith("group: sales , mailbox=S2\n"), read(f));
			registry.setAttribute(sales, "mailbox", null);
			assertTrue(read(f).endsWith("group: sales\n"), read(f));
			assertNotNull(registry.findPrincipal("sales"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void principalsAreListedByName(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE + "group: support\n"))) {
			assertEquals(java.util.List.of("alice", "bob", "carol", "sales", "support"),
					names(registry.findPrincipals(null, UserRegistry.Kind.ANY, 0)));
			assertEquals(java.util.List.of("sales", "support"), names(registry.findPrincipals("", UserRegistry.Kind.GROUP, 0)));
			assertEquals(java.util.List.of("sales"), names(registry.findPrincipals("s", UserRegistry.Kind.ANY, 1)), "the limit");
			assertEquals(0, registry.findPrincipals("S", UserRegistry.Kind.ANY, 0).size(), "case counts here");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void attributesTheFileCantHoldAreRefused(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE))) {
			final ParleyPrincipal alice = registry.findPrincipal("alice");
			for (final String[] bad : new String[][] { { "groups", "x" }, { "enabled", "false" }, { "a", "b,c" }, { "a", "b|c" },
					{ "a", "b=c" }, { "a", "" }, { "a b ", "c" } }) {
				assertRefused(new Executable() {
					@Override
					public void execute() throws Throwable {
						registry.setAttribute(alice, bad[0], bad[1]);
					}
				}, bad[0] + "=" + bad[1]);
			}
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.setPassword(registry.findPrincipal("sales"), "pw".toCharArray());
				}
			}, "a group doesn't log in");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.createUser("sales");
				}
			}, "the name of a group");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void grantsToUsersAreKeptInThePermissionsField(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			final ParleyPrincipal carol = registry.findPrincipal("carol");
			final ParleyPrincipal sales = registry.findPrincipal("sales");
			ParleyPermission write = new BasicParleyPermission("write", null);
			assertTrue(registry.supportsGrant(false, false));
			assertFalse(registry.supportsGrant(true, false), "no grants to groups here");
			assertFalse(registry.supportsGrant(false, true), "no grants about one resource here");

			assertTrue(registry.grant(carol, write));
			assertFalse(registry.grant(carol, new BasicParleyPermission("WRITE", null)), "names ignore case");
			assertTrue(read(f).contains("carol , third , READ|write\n"), read(f));
			assertEquals(2, registry.findGrants(carol).size());
			assertEquals(0, registry.findGrants(sales).size(), "a group holds none here");

			assertTrue(registry.revoke(carol, new BasicParleyPermission("Read", null)));
			assertFalse(registry.revoke(carol, new BasicParleyPermission("read", null)));
			assertTrue(read(f).contains("carol , third , write\n"), read(f));
			assertTrue(registry.revoke(carol, write));
			assertTrue(read(f).contains("carol , third , \n"), read(f));
			assertEquals(0, registry.findGrants(carol).size());
			assertNotNull(registry.findPrincipal("carol"), "a user with no permissions is still a user");

			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.grant(sales, new BasicParleyPermission("read", null));
				}
			}, "a grant to a group");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.grant(carol, new BasicParleyPermission("read", EntityId.of("mailbox:carol/INBOX")));
				}
			}, "a grant about one resource");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aChangeSetIsOneChangeToTheFile(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			PrincipalChanges changes = new PrincipalChanges()
					.createUser("jose@bringardner.us")
					.setPassword("jose@bringardner.us", "pw".toCharArray())
					.setAttribute("jose@bringardner.us", "maildrop", "jose")
					.createGroup("support")
					.addMember("support", "jose@bringardner.us")
					.addMember("sales", "jose@bringardner.us")
					.grant("jose@bringardner.us", new BasicParleyPermission("read", null));
			registry.apply(UserRegistry.SUPER_USER, changes);
			changes.clear();
			String text = read(f);
			assertTrue(text.contains("jose@bringardner.us , {PBKDF2}"), text);
			assertTrue(text.contains(" , read , maildrop=jose|groups=support;sales\n"), text);
			assertTrue(text.contains("group: support\n"), text);
			ParleyPrincipal jose = registry.findPrincipal("jose@bringardner.us");
			assertEquals("jose", jose.getAttribute("maildrop"));
			assertEquals(2, registry.findGroups(jose).size());
			assertEquals(AuthenticationResult.Status.AUTHENTICATED, login(registry, "jose@bringardner.us", "pw"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aChangeSetThatFailsLeavesTheFileAsItWas(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (final FileUserRegistry registry = open(f)) {
			final PrincipalChanges changes = new PrincipalChanges()
					.createUser("jose@bringardner.us")
					.setPassword("jose@bringardner.us", "pw".toCharArray())
					.addMember("sales", "jose@bringardner.us")
					.setAttribute("alice", "maildrop", "elsewhere")
					.grant("sales", new BasicParleyPermission("read", null)); // a user file keeps no grants to groups
			IllegalArgumentException e = assertThrows(IllegalArgumentException.class, new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.apply(UserRegistry.SUPER_USER, changes);
				}
			});
			assertTrue(e.getMessage().startsWith("GRANT"), e.getMessage());
			assertEquals(FILE, read(f), "nothing written");
			assertNull(registry.findPrincipal("jose@bringardner.us"));
			assertEquals("alice", registry.findPrincipal("alice").getAttribute("maildrop"));
		}
	}

	private static final String WITH_ADMIN = FILE + "root , pw , admin\n" + "off , pw , admin , enabled=false\n";

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void anAdministratorChangesTheFile(String type) throws Exception {
		on(type);
		FileSource f = users(WITH_ADMIN);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal root = registry.findPrincipal("root");
			assertTrue(registry.canModify(root));
			PrincipalChanges changes = new PrincipalChanges().createUser("ann").addMember("sales", "ann");
			assertTrue(registry.apply(root, changes));
			assertNotNull(registry.findPrincipal("ann"));
			assertTrue(read(f).contains("ann"), read(f));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aUserChangesTheirOwnPasswordAndAttributesAndNothingElse(String type) throws Exception {
		on(type);
		FileSource f = users(WITH_ADMIN);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal alice = registry.findPrincipal("alice");
			assertFalse(registry.canModify(alice), "own data makes no administrator");
			assertTrue(registry.apply(alice, new PrincipalChanges().setAttribute("alice", "forward", "a@example.org")
					.setAttribute("alice", "alias.sales", "true")));
			assertEquals("a@example.org", registry.findPrincipal("alice").getAttribute("forward"));
			assertTrue(read(f).contains("alias.sales=true"), read(f));
			assertTrue(read(f).contains("maildrop=alice"), "her other attributes stay: " + read(f));
			assertTrue(registry.apply(alice, new PrincipalChanges().setPassword("alice", "newpass".toCharArray())));
			// not another user's data, not a group, not her own standing, permissions or membership
			assertFalse(registry.apply(alice, new PrincipalChanges().setAttribute("bob", "forward", "x@example.org")));
			assertFalse(registry.apply(alice, new PrincipalChanges().setAttribute("sales", "k", "v")));
			assertFalse(registry.apply(alice, new PrincipalChanges().setEnabled("alice", false)));
			assertFalse(registry.apply(alice, new PrincipalChanges().addMember("sales", "alice")));
			assertFalse(registry.apply(alice, new PrincipalChanges().removePassword("alice")));
			// all or none
			String before = read(f);
			assertFalse(registry.apply(alice, new PrincipalChanges().setAttribute("alice", "forward", "b@example.org")
					.setAttribute("bob", "forward", "c@example.org")));
			assertEquals(before, read(f));
			assertFalse(registry.apply(alice, new PrincipalChanges()), "no steps");
			// a user who is turned off and a stranger change nothing
			ParleyPrincipal off = registry.findPrincipals("off", UserRegistry.Kind.USER, 1).get(0);
			assertFalse(registry.apply(off, new PrincipalChanges().setAttribute("off", "forward", "o@example.org")));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void othersAreRefusedAndNothingIsWritten(String type) throws Exception {
		on(type);
		FileSource f = users(WITH_ADMIN);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal alice = registry.findPrincipal("alice");
			ParleyPrincipal sales = registry.findPrincipal("sales");
			ParleyPrincipal off = registry.findPrincipal("off");
			ParleyPrincipal stranger = new us.bringardner.parley.iam.principal.BasicParleyPrincipal(
					EntityId.of("user:nobody"), "nobody", false, new java.util.HashMap<>());
			for (ParleyPrincipal asker : new ParleyPrincipal[] { alice, sales, off, stranger, null }) {
				assertFalse(registry.canModify(asker), String.valueOf(asker));
				assertFalse(registry.apply(asker, new PrincipalChanges().createUser("eve")), String.valueOf(asker));
			}
			assertEquals(WITH_ADMIN, read(f), "nothing written");
			assertNull(registry.findPrincipal("eve"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aStepThatCannotWorkWritesNothingForAnAdministrator(String type) throws Exception {
		on(type);
		FileSource f = users(WITH_ADMIN);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal root = registry.findPrincipal("root");
			PrincipalChanges changes = new PrincipalChanges().createUser("ann").addMember("nogroup", "ann");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.apply(root, changes);
				}
			}, "no such group");
			assertEquals(WITH_ADMIN, read(f));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aNewDomainIsKeptOnItsOwnLine(String type) throws Exception {
		on(type);
		FileSource f = users(FILE);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal domain = registry.createDomain("bringardner.us");
			assertEquals(UserRegistry.Kind.DOMAIN, domain.getKind());
			assertEquals(EntityId.of("domain:bringardner.us"), domain.getId());
			assertTrue(read(f).endsWith("carol , third , READ\ndomain: bringardner.us\n"), read(f));
			assertEquals(Set.of(domain), registry.findDomains());
			assertEquals(domain, registry.findDomain("bringardner.us"));
			assertEquals(domain, registry.findPrincipal(domain.getId()));

			// another registry reading the same file sees it
			try (FileUserRegistry other = open(f)) {
				assertEquals(Set.of(domain), other.findDomains());
			}
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.createDomain("bringardner.us");
				}
			}, "the name is taken");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.createDomain("domain:x");
				}
			}, "a name can't look like a domain line");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aDomainLineIsReadWithItsAttributes(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE + "domain: bringardner.us , owner=tony|dkim=on\n"))) {
			ParleyPrincipal domain = registry.findDomain("bringardner.us");
			assertNotNull(domain);
			assertTrue(domain.hasAttribute("owner", "tony"));
			assertTrue(domain.hasAttribute("dkim", "on"));
			assertNull(registry.findUser("bringardner.us"), "a domain is not a user");
			assertNull(registry.findDomain("alice"), "a user is not a domain");
			assertNull(registry.findDomain("sales"), "a group is not a domain");
			assertEquals(3, registry.findPrincipals(null, UserRegistry.Kind.USER, 0).size(), "the domain line is not a user line");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void principalsAreListedByKindIncludingDomains(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE + "domain: bringardner.us\ndomain: example.com\n"))) {
			assertEquals(Arrays.asList("bringardner.us", "example.com"), names(registry.findPrincipals(null, UserRegistry.Kind.DOMAIN, 0)));
			assertEquals(Arrays.asList("alice", "bob", "carol"), names(registry.findPrincipals(null, UserRegistry.Kind.USER, 0)));
			assertEquals(Arrays.asList("sales"), names(registry.findPrincipals(null, UserRegistry.Kind.GROUP, 0)));
			assertEquals(6, registry.findPrincipals(null, UserRegistry.Kind.ANY, 0).size(), "ANY includes the domains");
			assertEquals(Arrays.asList("example.com"), names(registry.findPrincipals("e", UserRegistry.Kind.ANY, 0)));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aDomainCannotLogInHoldGrantsOrJoinAGroup(String type) throws Exception {
		on(type);
		try (FileUserRegistry registry = open(users(FILE + "domain: bringardner.us\n"))) {
			ParleyPrincipal domain = registry.findDomain("bringardner.us");
			ParleyPrincipal sales = registry.findPrincipal("sales");
			Requester connected = Requester.connected(null, 143, true, Requester.Transport.TCP, "imap");
			assertEquals(AuthenticationResult.Status.REFUSED,
					registry.authenticate(new PasswordCredential("bringardner.us", "x".toCharArray(), connected)).getStatus());
			assertEquals(0, registry.findGroups(domain).size());
			assertTrue(registry.isEnabled(domain));
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.addMember(sales, domain);
				}
			}, "a domain is in no group");
			assertRefused(new Executable() {
				@Override
				public void execute() throws Throwable {
					registry.grant(domain, new BasicParleyPermission("READ", null));
				}
			}, "a domain holds no grants");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aDomainsAttributeIsKeptOnItsLine(String type) throws Exception {
		on(type);
		FileSource f = users(FILE + "domain: bringardner.us\n");
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal domain = registry.findDomain("bringardner.us");
			ParleyPrincipal changed = registry.setAttribute(domain, "owner", "tony");
			assertEquals(UserRegistry.Kind.DOMAIN, changed.getKind());
			assertTrue(changed.hasAttribute("owner", "tony"));
			assertTrue(read(f).contains("domain: bringardner.us , owner=tony"), read(f));
			assertFalse(registry.setAttribute(changed, "owner", null).hasAttribute("owner", "tony"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aChangeSetCreatesAndDeletesADomain(String type) throws Exception {
		on(type);
		FileSource f = users(WITH_ADMIN);
		try (FileUserRegistry registry = open(f)) {
			ParleyPrincipal root = registry.findPrincipal("root");
			assertTrue(registry.apply(root, new PrincipalChanges().createDomain("bringardner.us").createDomain("example.com")));
			assertEquals(2, registry.findDomains().size());
			assertTrue(read(f).endsWith("domain: bringardner.us\ndomain: example.com\n"), read(f));

			assertTrue(registry.apply(root, new PrincipalChanges().delete("bringardner.us")));
			assertNull(registry.findDomain("bringardner.us"));
			assertEquals(1, registry.findDomains().size());
			assertFalse(read(f).contains("bringardner.us"), read(f));
			assertTrue(read(f).contains("domain: example.com"), read(f));

			ParleyPrincipal alice = registry.findPrincipal("alice");
			assertFalse(registry.apply(alice, new PrincipalChanges().createDomain("other.org")), "only an administrator");
			assertNull(registry.findDomain("other.org"));
		}
	}

	private static List<String> names(List<ParleyPrincipal> principals) {
		List<String> ret = new ArrayList<String>();
		for (ParleyPrincipal p : principals) {
			ret.add(p.getName());
		}
		return ret;
	}

	private static void assertRefused(Executable change, String why) {
		assertThrows(IllegalArgumentException.class, change, why);
	}
}
