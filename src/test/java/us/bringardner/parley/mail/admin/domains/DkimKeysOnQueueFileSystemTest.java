package us.bringardner.parley.mail.admin.domains;

import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.mail.admin.TestUsers;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.mail.admin.TestFiles;
import us.bringardner.parley.mail.admin.domains.DomainService.DkimEntry;
import us.bringardner.parley.mail.admin.settings.SettingsCatalog;
import us.bringardner.parley.mail.admin.settings.SettingsService;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.mail.admin.users.AliasService;
import us.bringardner.parley.mail.admin.users.UserService;
import us.bringardner.parley.mail.admin.users.UserService;

/** DKIM keys are made, found and read on the file system the queue is on, as parley-smtp's servers read them */
public class DkimKeysOnQueueFileSystemTest {

	@TempDir
	Path tempDir;

	private SettingsService settings;

	@AfterEach
	public void disconnect() throws Exception {
		if (settings != null) {
			settings.getMailRoot().getFileSourceFactory().disConnect();
		}
	}

	@Test
	public void aKeyIsMadeAndFoundOnTheMailRootsFileSystem() throws Exception {
		FileSource dir = FileSourceFactory.fileProxyFactory.createFileSource(tempDir.toString());
		TestFiles.write(dir.getChild("parley-mail.properties"), "parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=memory\n");
		FileSource users = dir.getChild("users.txt");
		TestFiles.write(users, "root , pw , ADMIN\ndomain: a.test\ndomain: b.test\n");
		FileSource homeDkim = dir.getChild("home-dkim");
		homeDkim.mkdirs();

		SettingsService s = new SettingsService(dir, new SettingsCatalog());
		settings = s;
		s.load();
		UserService us = TestUsers.service(users);
		DomainService d = new DomainService(s, us, new AliasService(us), homeDkim);

		DkimEntry e = d.generateDkim(TestUsers.actor(us), "a.test", "s1", "rsa");
		assertEquals(List.of("a.test"), d.dkimEntries().stream().map(k -> k.domain).collect(java.util.stream.Collectors.toList()), "the key is the domain's attributes");
		assertEquals("/mail/.smtp-queue/dkim/a.test-s1.pem", e.keyFile, "in the queue's folder on the store");
		assertEquals("memory", s.onQueueFileSystem(e.keyFile).getFileSourceFactory().getTypeId());
		assertTrue(s.onQueueFileSystem(e.keyFile).isFile(), "on the store's file system");
		assertTrue(homeDkim.listFiles().length == 0, "nothing on the admin home's disk");

		assertNotNull(d.dkimRecord(e), "the TXT record is found next to the key");
		@SuppressWarnings("unchecked")
		Map<String, Object> dk = (Map<String, Object>) d.describe("a.test").get("dkim");
		assertEquals(Boolean.TRUE, dk.get("keyFileExists"), "the page finds the key");

		// a key the store doesn't hold is missing
		assertFalse(Boolean.TRUE.equals(describeWith(us, d, "/mail/.smtp-queue/dkim/none.pem")));
	}

	private static Object describeWith(UserService us, DomainService d, String keyFile) throws Exception {
		us.applyChanges(UserRegistry.SUPER_USER, new PrincipalChanges().setAttribute("b.test", "dkim.selector", "s9").setAttribute("b.test", "dkim.key", keyFile));
		@SuppressWarnings("unchecked")
		Map<String, Object> dk = (Map<String, Object>) d.describe("b.test").get("dkim");
		return dk.get("keyFileExists");
	}
}
