package us.bringardner.parley.mail.admin.domains;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.mail.admin.TestFiles;
import us.bringardner.parley.mail.admin.TestUsers;
import us.bringardner.parley.mail.admin.settings.SettingsCatalog;
import us.bringardner.parley.mail.admin.settings.SettingsService;
import us.bringardner.parley.mail.admin.users.AliasService;
import us.bringardner.parley.mail.admin.users.UserService;

/** The local domains are the domains in the user registry */
public class DomainServiceTest {

	@TempDir
	Path tempDir;

	private SettingsService settings;
	private FileSource usersFile;

	@AfterEach
	public void disconnect() throws Exception {
		if (settings != null && settings.getQueueFile() != null) {
			settings.getMailRoot().getFileSourceFactory().disConnect();
		}
	}

	private DomainService service(String users) throws Exception {
		FileSource dir = FileSourceFactory.fileProxyFactory.createFileSource(tempDir.toString());
		TestFiles.write(dir.getChild("parley-mail.properties"), "parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=memory\n");
		usersFile = dir.getChild("users.txt");
		TestFiles.write(usersFile, users);
		FileSource homeDkim = dir.getChild("home-dkim");
		homeDkim.mkdirs();
		settings = new SettingsService(dir, new SettingsCatalog());
		settings.load();
		UserService us = TestUsers.service(usersFile);
		return new DomainService(settings, us, new AliasService(us), homeDkim);
	}

	@Test
	public void theDomainsAreTheRegistrys() throws Exception {
		DomainService d = service("domain: a.test\ndomain: B.test\n");
		assertEquals(List.of("a.test", "b.test"), d.list(), "A-labels in lower case, in the registry's order");
		assertTrue(d.isLocal("A.TEST"));
		assertFalse(d.isLocal("c.test"));
	}

	@Test
	public void anAdministratorAddsAndRemovesADomain() throws Exception {
		UserService users = null;
		DomainService d = service("root , pw , ADMIN\ndomain: a.test\n");
		users = TestUsers.service(usersFile);
		ParleyPrincipal root = TestUsers.actor(users);
		assertNotNull(root);
		d.add(root, "New.Test");
		assertEquals(List.of("a.test", "new.test"), d.list());
		assertTrue(TestFiles.read(usersFile).contains("domain: new.test"), TestFiles.read(usersFile));
		assertThrows(IllegalArgumentException.class, () -> d.add(root, "new.test"), "already local");
		assertThrows(IllegalArgumentException.class, () -> d.add(root, "not a domain"));
		d.remove(root, "a.test");
		assertEquals(List.of("new.test"), d.list());
		assertThrows(IllegalArgumentException.class, () -> d.remove(root, "new.test"), "the last one stays");
		assertThrows(IllegalArgumentException.class, () -> d.remove(root, "nowhere.test"));
	}

	@Test
	public void aUserWhoIsNotAnAdministratorMayNot() throws Exception {
		DomainService d = service("root , pw , ADMIN\njoe , pw , READ\ndomain: a.test\n");
		UserService users = TestUsers.service(usersFile);
		ParleyPrincipal joe = users.principal("joe");
		assertNotNull(joe);
		assertThrows(IllegalStateException.class, () -> d.add(joe, "new.test"));
		assertEquals(List.of("a.test"), d.list());
		assertThrows(IllegalStateException.class, () -> d.add(null, "new.test"), "null is nobody");
	}

	@Test
	public void theApplicationMakesTheFirstUsersDomainAsTheSuperUser() throws Exception {
		DomainService d = service("");
		assertThrows(IllegalStateException.class, () -> d.add(null, "a.test"), "null is nobody");
		d.add(us.bringardner.parley.iam.UserRegistry.SUPER_USER, "a.test");
		assertEquals(List.of("a.test"), d.list());
	}

	@Test
	public void theQueuesOldDomainsSettingBecomesDomainsOnce() throws Exception {
		DomainService d = service("root , pw , ADMIN\ndomain: a.test\n");
		settings.set("queue.domains", "a.test, B.test,,c.test");
		assertEquals(List.of("b.test", "c.test"), d.importQueueDomains(), "a.test was a domain already");
		assertEquals(List.of("a.test", "b.test", "c.test"), d.list());
		assertNull(settings.getEffective(SettingsCatalog.QUEUE_DOMAINS), "the setting is gone");

		// a domain taken out stays out: the setting isn't there to bring it back
		d.remove(TestUsers.actor(TestUsers.service(usersFile)), "c.test");
		assertEquals(List.of(), d.importQueueDomains());
		assertEquals(List.of("a.test", "b.test"), d.list());
	}

	@Test
	public void noOldSettingMeansNothingToImport() throws Exception {
		DomainService d = service("domain: a.test\n");
		assertEquals(List.of(), d.importQueueDomains());
		assertEquals(List.of("a.test"), d.list());
	}

	@Test
	public void theDkimKeyIsTheDomainsAttributesAndGoesWithIt() throws Exception {
		DomainService d = service("root , pw , ADMIN\ndomain: a.test\ndomain: b.test\n");
		UserService users = TestUsers.service(usersFile);
		ParleyPrincipal root = TestUsers.actor(users);
		DomainService.DkimEntry e = d.generateDkim(root, "a.test", "s1", "rsa");
		assertEquals("s1", e.selector);
		String text = TestFiles.read(usersFile);
		assertTrue(text.contains("domain: a.test") && text.contains("dkim.selector=s1") && text.contains("dkim.key="), text);
		assertNotNull(d.dkimFor("a.test"));
		assertNull(d.dkimFor("b.test"));
		d.remove(root, "a.test");
		assertNull(d.dkimFor("a.test"), "a removed domain's key goes with it");
		assertFalse(TestFiles.read(usersFile).contains("dkim."));
	}

	@Test
	public void thePrimaryDomainIsOneDomainsAttribute() throws Exception {
		DomainService d = service("root , pw , ADMIN\ndomain: a.test\ndomain: b.test\n");
		UserService users = TestUsers.service(usersFile);
		ParleyPrincipal root = TestUsers.actor(users);
		assertNull(d.primaryDomain());
		d.setPrimary(root, "a.test");
		assertEquals("a.test", d.primaryDomain());
		d.setPrimary(root, "B.test");
		assertEquals("b.test", d.primaryDomain(), "the first one gave it up in the same change");
		String text = TestFiles.read(usersFile);
		assertEquals(1, text.split("primary=true", -1).length - 1, text);
		assertThrows(IllegalArgumentException.class, () -> d.setPrimary(root, "c.test"));
		// the shared key is the primary domain's, once it has one
		assertNull(d.sharedDomain());
		d.generateDkim(root, "b.test", "s2", "rsa");
		assertEquals("b.test", d.sharedDomain());
		d.setPrimary(root, "a.test");
		assertNull(d.sharedDomain(), "a.test has no key");
	}

	@Test
	public void theQueuesOldKeysAndPrimaryDomainMoveOntoTheDomainsOnce() throws Exception {
		DomainService d = service("root , pw , ADMIN\ndomain: a.test\ndomain: b.test\n");
		settings.set(SettingsCatalog.QUEUE_DKIM_KEYS, "a.test:s1:/keys/a.pem,gone.test:s2:/keys/g.pem");
		settings.set(SettingsCatalog.QUEUE_DKIM_SHARED, "a.test");
		settings.set(SettingsCatalog.ADMIN_PRIMARY_DOMAIN, "a.test");
		List<String> done = d.importQueueKeysAndPrimary();
		assertEquals(3, done.size(), done.toString());
		assertEquals("s1", d.dkimFor("a.test").selector);
		assertEquals("/keys/a.pem", d.dkimFor("a.test").keyFile);
		assertEquals("a.test", d.primaryDomain());
		assertEquals("a.test", d.sharedDomain());
		assertNull(settings.getEffective(SettingsCatalog.QUEUE_DKIM_KEYS), "the settings are gone");
		assertNull(settings.getEffective(SettingsCatalog.QUEUE_DKIM_SHARED));
		assertNull(settings.getEffective(SettingsCatalog.ADMIN_PRIMARY_DOMAIN));
		assertEquals(List.of(), d.importQueueKeysAndPrimary(), "nothing is left to move");
	}

	@Test
	public void anAdministratorSetsADomainsAllowAndDenyList() throws Exception {
		DomainService d = service("root , pw , ADMIN\ndomain: a.test\ndomain: b.test\n");
		ParleyPrincipal root = TestUsers.actor(TestUsers.service(usersFile));
		assertTrue(d.accessList("a.test").isEmpty());
		d.setAccessList(root, "A.test", java.util.Arrays.asList("junk Bulk@Example.org", "deny 203.0.113.0/24"));
		assertEquals(List.of("junk bulk@example.org", "deny 203.0.113.0/24"), d.accessList("a.test"));
		assertTrue(d.accessList("b.test").isEmpty(), "only that domain");
		assertEquals(List.of("junk bulk@example.org", "deny 203.0.113.0/24"), d.describe("a.test").get("access"));
		assertThrows(IllegalArgumentException.class, () -> d.setAccessList(root, "a.test", java.util.Arrays.asList("nonsense")));
		assertThrows(IllegalArgumentException.class, () -> d.setAccessList(root, "c.test", java.util.Arrays.asList("deny x.test")), "not a local domain");
		assertEquals(2, d.accessList("a.test").size(), "a refused list changes nothing");
		d.setAccessList(root, "a.test", List.of());
		assertTrue(d.accessList("a.test").isEmpty());
		assertFalse(TestFiles.read(usersFile).contains("accessList"), TestFiles.read(usersFile));
	}
}
