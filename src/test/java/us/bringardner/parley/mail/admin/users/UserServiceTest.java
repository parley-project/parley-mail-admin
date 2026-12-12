package us.bringardner.parley.mail.admin.users;

import us.bringardner.parley.mail.admin.TestUsers;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.registry.ForwardingUserRegistry;
import us.bringardner.parley.mail.admin.TestFiles;
import us.bringardner.parley.net.server.FileUserRegistry;

/** parley-mail-admin's rules for users, kept in the users file through its parley-iam registry. */
public class UserServiceTest {

	@TempDir
	Path dir;

	private FileSource file(String text) throws Exception {
		return TestFiles.write(TestFiles.local(dir).getChild("users.txt"), text);
	}

	private static String read(FileSource f) throws Exception {
		return TestFiles.read(f);
	}

	private static AuthenticationResult.Status login(UserService users, String name, String password) throws Exception {
		return users.registry().authenticate(new PasswordCredential(name, password.toCharArray(), Requester.withoutAddress("test"))).getStatus();
	}

	@Test
	public void groupLinesSurviveAnEditFromTheUsersPage() throws Exception {
		FileSource f = file("# users\n"
				+ "boss@a.test , bosspassword , READ|ADMIN\n"
				+ "tony@a.test , secret , READ\n"
				+ "group: support@a.test\n");
		UserService users = TestUsers.service(f);
		users.update(TestUsers.actor(users), "tony@a.test", null, Arrays.asList("READ", "WRITE"), null);

		String text = read(f);
		assertTrue(text.contains("group: support@a.test\n"), text);
		assertTrue(text.startsWith("# users\n"), text);

		FileUserRegistry registry = new FileUserRegistry();
		registry.initialize(f);
		ParleyPrincipal support = registry.findPrincipal("support@a.test");
		assertNotNull(support, "the group is still there");
		assertEquals(UserRegistry.Kind.GROUP, support.getKind());
		assertEquals(2, users.get("tony@a.test").getPermissions().size());
	}

	@Test
	public void addingAUserIsOneChangeWithItsGroups() throws Exception {
		FileSource f = file("# users\nboss@a.test , bosspassword , READ|WRITE|ADMIN\ngroup: sales@a.test\n");
		UserService users = TestUsers.service(f);
		int[] heard = { 0 };
		users.addListener(() -> heard[0]++);

		users.add(TestUsers.actor(users), "Ann@A.test", "annpassword".toCharArray(), List.of("READ"), null, List.of("sales@a.test", "$support@a.test"), true);
		assertEquals(1, heard[0], "one change");
		UserRecord ann = users.get("ann@a.test");
		assertEquals("ann@a.test", ann.getName(), "names are kept in lower case");
		assertEquals("a.test/ann", ann.getMaildrop());
		assertEquals(List.of("sales@a.test", "support@a.test"), ann.getGroups(), "a group that didn't exist is made");
		assertEquals(Set.of("READ"), ann.getPermissions());
		assertEquals(AuthenticationResult.Status.AUTHENTICATED, login(users, "ann@a.test", "annpassword"));

		// a step that can't work: nothing is made, not even the user
		String before = read(f);
		assertThrows(IllegalArgumentException.class,
				() -> users.add(TestUsers.actor(users), "carl@a.test", "carlpassword".toCharArray(), List.of("READ"), null, List.of("ann@a.test"), true), "ann is a user");
		assertNull(users.get("carl@a.test"));
		assertEquals(before, read(f), "the file wasn't written");
	}

	/** The application's rule gives each user an FTP folder; the FTP server only reads the attribute */
	@Test
	public void eachUserGetsTheFtpFolderTheApplicationsRuleGives() throws Exception {
		FileSource f = file("# users\nboss@a.test , bosspassword , READ|WRITE|ADMIN\nold@a.test , oldpassword , READ\nother@b.test , otherpassword , READ , userRoot=/mine\n");
		UserService users = TestUsers.service(f);
		users.setUserRoots(d -> d.equals("a.test") ? "/" : "/" + d);

		users.add(TestUsers.actor(users), "ann@a.test", "annpassword".toCharArray(), List.of("READ"), null);
		users.add(TestUsers.actor(users), "bob@b.test", "bobpassword".toCharArray(), List.of("READ"), null);
		users.add(TestUsers.actor(users), "local", "localpassword".toCharArray(), List.of("READ"), null);
		assertEquals(2, users.fillUserRoots(TestUsers.actor(users)), "only boss@a.test and old@a.test had none: the others were given theirs when added or already had one");

		FileUserRegistry registry = new FileUserRegistry();
		try {
			registry.initialize(f);
			assertEquals("/", registry.findPrincipal("ann@a.test").getAttribute(UserRecord.USER_ROOT), "the primary domain works in the root");
			assertEquals("/b.test", registry.findPrincipal("bob@b.test").getAttribute(UserRecord.USER_ROOT), "another domain has a folder of its name");
			assertEquals("/", registry.findPrincipal("old@a.test").getAttribute(UserRecord.USER_ROOT), "a user that was there gets one too");
			assertNull(registry.findPrincipal("local").getAttribute(UserRecord.USER_ROOT), "a name without a domain has no rule");
		} finally {
			registry.close();
		}
		assertEquals(0, users.fillUserRoots(TestUsers.actor(users)), "nothing is given twice");
		FileUserRegistry again = new FileUserRegistry();
		try {
			again.initialize(f);
			assertEquals("/mine", again.findPrincipal("other@b.test").getAttribute(UserRecord.USER_ROOT), "a folder a user has is never changed");
		} finally {
			again.close();
		}
	}

	@Test
	public void namesTypedInAnyCaseAreFound() throws Exception {
		FileSource f = file("boss@a.test , bosspassword , READ|WRITE|ADMIN\ntony@a.test , tonypassword , READ\nOld , oldpassword , READ\n");
		UserService users = TestUsers.service(f);
		assertEquals("tony@a.test", users.get("  Tony@A.Test ").getName(), "lower-cased before the lookup");
		assertEquals("Old", users.get("Old").getName(), "a name kept in another case is found as written");
		assertNull(users.get("nobody"));
		users.update(TestUsers.actor(users), "TONY@a.test", null, List.of("READ", "WRITE"), null);
		assertTrue(users.get("tony@a.test").hasPermission("WRITE"));
	}

	@Test
	public void turningAUserOffAndOn() throws Exception {
		FileSource f = file("boss@a.test , bosspassword , READ|WRITE|ADMIN\n");
		UserService users = TestUsers.service(f);
		users.add(TestUsers.actor(users), "ann@a.test", "annpassword".toCharArray(), List.of("READ", "WRITE"), null, List.of("sales@a.test"), true);

		users.update(TestUsers.actor(users), "ann@a.test", null, null, null, null, false);
		UserRecord ann = users.get("ann@a.test");
		assertNotNull(ann, "a turned-off user is still listed");
		assertFalse(ann.isEnabled());
		assertEquals(Set.of("READ", "WRITE"), ann.getPermissions(), "its permissions are kept");
		assertEquals(List.of("sales@a.test"), ann.getGroups(), "its groups are kept and shown");
		assertTrue(read(f).contains("enabled=false"));
		assertEquals(AuthenticationResult.Status.REFUSED, login(users, "ann@a.test", "annpassword"), "it can't log in");

		// its groups can be changed without turning it on, and the servers still see it as gone
		users.update(TestUsers.actor(users), "ann@a.test", null, null, null, List.of("other@a.test"), null);
		ann = users.get("ann@a.test");
		assertFalse(ann.isEnabled(), "still off");
		assertEquals(List.of("other@a.test"), ann.getGroups());
		UserRegistry servers = users.registry();
		assertNull(servers.findPrincipal("ann@a.test"), "the servers don't find it");
		ParleyPrincipal other = servers.findPrincipal("other@a.test");
		assertNotNull(other, "the group was made");
		assertEquals(0, servers.findMembers(other).size(), "a turned-off user isn't listed as a member");

		users.update(TestUsers.actor(users), "ann@a.test", null, null, null, null, true);
		ann = users.get("ann@a.test");
		assertTrue(ann.isEnabled());
		assertEquals(List.of("other@a.test"), ann.getGroups(), "the groups changed while it was off count now");
		assertEquals(1, servers.findMembers(servers.findPrincipal("other@a.test")).size());
		assertEquals(AuthenticationResult.Status.AUTHENTICATED, login(users, "ann@a.test", "annpassword"));

		users.add(TestUsers.actor(users), "carl@a.test", "carlpassword".toCharArray(), List.of("READ"), null, null, false);
		assertFalse(users.get("carl@a.test").isEnabled(), "added turned off");
	}

	@Test
	public void theLastActiveAdministrator() throws Exception {
		FileSource f = file("boss@a.test , bosspassword , READ|WRITE|ADMIN\n");
		UserService users = TestUsers.service(f);
		assertTrue(users.hasAdmin());
		assertThrows(IllegalArgumentException.class, () -> users.update(TestUsers.actor(users), "boss@a.test", null, null, null, null, false), "can't be turned off");
		assertThrows(IllegalArgumentException.class, () -> users.update(TestUsers.actor(users), "boss@a.test", null, List.of("READ"), null), "can't lose ADMIN");
		assertThrows(IllegalArgumentException.class, () -> users.delete(TestUsers.actor(users), "boss@a.test"), "can't be deleted");

		// a second administrator who is turned off doesn't count
		users.add(TestUsers.actor(users), "deputy@a.test", "deputypassword".toCharArray(), List.of("READ", "ADMIN"), null, null, false);
		assertThrows(IllegalArgumentException.class, () -> users.update(TestUsers.actor(users), "boss@a.test", null, null, null, null, false));
		// turned on, it does
		users.update(TestUsers.actor(users), "deputy@a.test", null, null, null, null, true);
		users.update(TestUsers.actor(users), "boss@a.test", null, null, null, null, false);
		assertFalse(users.get("boss@a.test").isEnabled());
		assertThrows(IllegalArgumentException.class, () -> users.update(TestUsers.actor(users), "deputy@a.test", null, null, null, null, false),
				"now the deputy is the last one turned on");
	}

	@Test
	public void anEditThatChangesNothingWritesNothing() throws Exception {
		FileSource f = file("tony@a.test , tonypassword , READ , maildrop=a.test/tony\n");
		UserService users = TestUsers.service(f);
		int[] heard = { 0 };
		users.addListener(() -> heard[0]++);
		String before = read(f);
		users.update(TestUsers.actor(users), "tony@a.test", null, List.of("read"), "a.test/tony", List.of(), true);
		assertEquals(before, read(f));
		assertEquals(0, heard[0]);
	}

	@Test
	public void theApplicationsChecks() throws Exception {
		FileSource f = file("");
		UserService users = TestUsers.service(f);
		users.setDomainCheck(d -> d.equals("a.test"));
		assertThrows(IllegalArgumentException.class, () -> users.add(TestUsers.actor(users), "x@b.test", "password1".toCharArray(), null, null), "not a local domain");
		assertThrows(IllegalArgumentException.class, () -> users.add(TestUsers.actor(users), "short@a.test", "pw".toCharArray(), null, null));
		assertThrows(IllegalArgumentException.class, () -> users.add(TestUsers.actor(users), "x@a.test", "password1".toCharArray(), null, null, List.of("nodomain"), true));
		assertThrows(IllegalArgumentException.class, () -> users.add(TestUsers.actor(users), "x@a.test", "password1".toCharArray(), null, "../etc"));
		assertEquals(List.of(), users.list());
		assertFalse(users.hasAdmin());
	}

	@Test
	public void anAdministratorSetsWhereAUsersMailIsCopied() throws Exception {
		FileSource f = file("boss@a.test , bosspassword , READ|WRITE|ADMIN\ntony@a.test , secret , READ\n");
		UserService users = TestUsers.service(f);
		ParleyPrincipal boss = TestUsers.actor(users);
		assertTrue(users.get("tony@a.test").getForward().isEmpty());
		users.update(boss, "tony@a.test", null, null, null, null, null, Arrays.asList("home@example.org", " Work@Example.org ", "HOME@example.org", ""));
		assertEquals(Arrays.asList("home@example.org", "Work@Example.org"), users.get("tony@a.test").getForward());
		assertTrue(read(f).contains("forward=home@example.org;Work@Example.org"), read(f));
		// null leaves it, an empty list takes it away
		users.update(boss, "tony@a.test", null, Arrays.asList("READ", "WRITE"), null);
		assertEquals(2, users.get("tony@a.test").getForward().size());
		users.update(boss, "tony@a.test", null, null, null, null, null, Arrays.<String>asList());
		assertTrue(users.get("tony@a.test").getForward().isEmpty());
		assertFalse(read(f).contains("forward"), read(f));
		// what can't be one
		assertThrows(IllegalArgumentException.class, () -> users.update(boss, "tony@a.test", null, null, null, null, null, Arrays.asList("not an address")));
		assertThrows(IllegalArgumentException.class, () -> users.update(boss, "tony@a.test", null, null, null, null, null, Arrays.asList("TONY@a.test")), "the user's own address");
		assertThrows(IllegalArgumentException.class, () -> users.update(boss, "tony@a.test", null, null, null, null, null,
				Arrays.asList("a@x.example", "b@x.example", "c@x.example", "d@x.example", "e@x.example", "f@x.example")), "more than the limit");
		assertFalse(read(f).contains("forward"), "a refused list changes nothing: " + read(f));
	}

	@Test
	public void anAdministratorSetsAUsersAllowAndDenyList() throws Exception {
		FileSource f = file("boss@a.test , bosspassword , READ|WRITE|ADMIN\ntony@a.test , secret , READ\n");
		UserService users = TestUsers.service(f);
		ParleyPrincipal boss = TestUsers.actor(users);
		assertTrue(users.get("tony@a.test").getAccessList().isEmpty());
		users.update(boss, "tony@a.test", null, null, null, null, null, null,
				Arrays.asList("deny Spam.Example.ORG", " allow 192.0.2.77/24 ", "deny spam.example.org", ""));
		assertEquals(Arrays.asList("deny spam.example.org", "allow 192.0.2.0/24"), users.get("tony@a.test").getAccessList());
		assertTrue(read(f).contains("accessList=deny spam.example.org;allow 192.0.2.0/24"), read(f));
		// null leaves it, an empty list takes it away
		users.update(boss, "tony@a.test", null, Arrays.asList("READ", "WRITE"), null);
		assertEquals(2, users.get("tony@a.test").getAccessList().size());
		users.update(boss, "tony@a.test", null, null, null, null, null, null, Arrays.<String>asList());
		assertTrue(users.get("tony@a.test").getAccessList().isEmpty());
		assertFalse(read(f).contains("accessList"), read(f));
		// what can't be an entry changes nothing
		assertThrows(IllegalArgumentException.class, () -> users.update(boss, "tony@a.test", null, null, null, null, null, null, Arrays.asList("block x.test")));
		assertThrows(IllegalArgumentException.class, () -> users.update(boss, "tony@a.test", null, null, null, null, null, null, Arrays.asList("deny a=b@x.test")));
		assertFalse(read(f).contains("accessList"), read(f));
	}
}
