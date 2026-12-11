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
import us.bringardner.parley.mail.admin.users.AliasStore;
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
		FileSource aliases = dir.getChild("aliases.txt");
		TestFiles.write(aliases, "");
		FileSource homeDkim = dir.getChild("home-dkim");
		homeDkim.mkdirs();
		settings = new SettingsService(dir, new SettingsCatalog());
		settings.load();
		return new DomainService(settings, TestUsers.service(usersFile), new AliasStore(aliases), homeDkim);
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
		assertThrows(IllegalStateException.class, () -> d.add(null, "new.test"), "no administrator asks while there is one");
	}

	@Test
	public void theFirstAdministratorsDomainIsMadeWhileThereIsNoAdministrator() throws Exception {
		DomainService d = service("");
		d.add(null, "a.test");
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
}
