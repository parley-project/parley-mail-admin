package us.bringardner.parley.mail.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.iam.StoredCredentialType;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.credential.ProofCredential;
import us.bringardner.parley.mail.admin.settings.PropertiesFile;
import us.bringardner.parley.mail.admin.settings.SettingsCatalog;
import us.bringardner.parley.mail.admin.settings.SettingsService;
import us.bringardner.parley.mail.admin.suite.ServiceId;
import us.bringardner.parley.mail.admin.users.AliasService;
import us.bringardner.parley.mail.admin.users.UserRecord;
import us.bringardner.parley.mail.admin.users.UserService;
import us.bringardner.parley.net.server.FileUserRegistry;

/**
 * The files the pages edit: settings, users and aliases, and the log and history files they read.
 * Those that are on the file system the settings name run on the local disk and on a memory file
 * system too, so nothing assumes the local disk.
 */
public class StoresTest {

	@TempDir
	Path tempDir;
	/** The @TempDir, on the local file system */
	FileSource dir;

	@BeforeEach
	public void localDir() throws Exception {
		dir = TestFiles.local(tempDir);
	}

	private static String read(FileSource f) throws Exception {
		return TestFiles.read(f);
	}

	private static void write(FileSource f, String text) throws Exception {
		TestFiles.write(f, text);
	}

	/** The file NAME in the @TempDir */
	private FileSource file(String name) throws Exception {
		return dir.getChild(name);
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void propertiesFileKeepsCommentsAndOrder(String type) throws Exception {
		FileSource f = TestFiles.folder(type, tempDir).getChild("a.properties");
		write(f, "# top\n\na=1\n# about b\nb = two \\\n  lines\nc:3\n");
		PropertiesFile p = new PropertiesFile(f);
		p.load();
		assertEquals("1", p.get("a"));
		assertEquals("two lines", p.get("b"));
		assertEquals("3", p.get("c"));
		p.set("b", "changed");
		p.set("a", null);
		p.set("d", "x=y #not a comment");
		p.set("e", " leading space");
		p.save();
		assertEquals("# top\n\n# about b\nb=changed\nc:3\nd=x=y #not a comment\ne=\\ leading space\n", read(f));
		PropertiesFile again = new PropertiesFile(f);
		again.load();
		assertEquals("x=y #not a comment", again.get("d"));
		assertEquals(" leading space", again.get("e"));
		assertEquals(Arrays.asList("b", "c", "d", "e"), List.copyOf(again.getValues().keySet()));
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void settingsAreCheckedAndKeptInTheServersFiles(String type) throws Exception {
		FileSource dir = TestFiles.folder(type, tempDir);
		write(dir.getChild("parley-mail.properties"), "# shared\nparley.mail.root=/mail\nparley.mail.smtp.port=2525\n");
		write(dir.getChild("parley-pop3.properties"), "parley.mail.root=/pop3-only\n");
		SettingsService s = new SettingsService(dir, new SettingsCatalog());
		s.load();
		assertNull(System.getProperty("parley.mail.smtp.port"), "the servers read the files: no system properties");
		assertEquals("2525", s.get("parley.mail.smtp.port"));
		assertEquals("parley-mail.properties", s.findFile("parley.mail.smtp.port").getFile().getName(), "kept where it is");
		assertEquals("/pop3-only", s.readBy(ServiceId.Protocol.POP3).get("parley.mail.root"), "a protocol's file wins for its servers");
		assertEquals("/mail", s.readBy(ServiceId.Protocol.IMAP).get("parley.mail.root"));

		assertThrows(IllegalArgumentException.class, () -> s.set("parley.mail.smtp.port", "70000"));
		assertThrows(IllegalArgumentException.class, () -> s.set("parley.mail.smtp.requireTls", "yes"));
		assertThrows(IllegalArgumentException.class, () -> s.set("bad name", "x"));
		assertThrows(IllegalArgumentException.class, () -> s.set("user.home", "/x"), "only Parley settings");

		// a new setting goes to its protocol's file; others to the shared one
		Set<String> changed = s.update(Map.of("parley.mail.submission.maxConnections", "10", "parley.mail.imaps.port", "993", "parley.mail.lockDomain", "m"));
		assertEquals(3, changed.size());
		assertTrue(read(dir.getChild("parley-smtp.properties")).contains("parley.mail.submission.maxConnections=10"));
		assertTrue(read(dir.getChild("parley-imap.properties")).contains("parley.mail.imaps.port=993"));
		assertTrue(read(dir.getChild("parley-mail.properties")).endsWith("parley.mail.lockDomain=m\n"));
		assertEquals(Set.of("parley.mail.smtp.port"), s.set("parley.mail.smtp.port", "2526"));
		assertTrue(read(dir.getChild("parley-mail.properties")).startsWith("# shared\nparley.mail.root=/mail\nparley.mail.smtp.port=2526\n"));
		assertEquals(Set.of(), s.set("parley.mail.smtp.port", "2526"), "no change");

		// removed from every file
		s.set("parley.mail.root", null);
		assertNull(s.get("parley.mail.root"));
		assertFalse(read(dir.getChild("parley-pop3.properties")).contains("parley.mail.root"));

		// changed outside: read again, and the listeners hear of it
		java.util.List<Set<String>> heard = new java.util.ArrayList<>();
		s.addListener(heard::add);
		assertFalse(s.reloadIfChanged());
		write(dir.getChild("parley-pop3.properties"), "parley.mail.pop3.port=1110\n# a longer file\n");
		assertTrue(s.reloadIfChanged());
		assertEquals("1110", s.get("parley.mail.pop3.port"));
		assertEquals(List.of(Set.of("parley.mail.pop3.port")), heard);
	}

	@Test
	public void rewrittenFilesKeepTheirPermissions() throws Exception {
		FileSource f = file("users.txt");
		write(f, "a , b , READ\n");
		org.junit.jupiter.api.Assumptions.assumeFalse(FileSourceFactory.isWindows(), "POSIX permissions");
		String perms = "rw-r-----";
		assertTrue(TestFiles.setPerms(f, perms));
		java.nio.file.attribute.GroupPrincipal group = f.getGroup();
		FileRewrite.write(f, "c , d , READ\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("c , d , READ\n", read(f));
		assertEquals(perms, TestFiles.perms(f));
		assertEquals(group, f.getGroup());
		assertEquals(List.of("users.txt"), Arrays.asList(dir.list()), "no temporary file is left");

		// the user registry rewrites the users file keeping them too
		FileRewrite.write(f, "boss , bosspassword , READ|WRITE|ADMIN\n".getBytes(StandardCharsets.UTF_8));
		UserService u = TestUsers.service(f);
		u.add(TestUsers.actor(u), "someone", "password1".toCharArray(), null, null);
		assertEquals(perms, TestFiles.perms(f));
		PropertiesFile p = new PropertiesFile(file("p.properties"));
		p.set("a", "b");
		p.save();
		assertTrue(TestFiles.setPerms(p.getFile(), perms));
		p.set("a", "c");
		p.save();
		assertEquals(perms, TestFiles.perms(p.getFile()));
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void fileRewriteReplacesTheFile(String type) throws Exception {
		FileSource d = TestFiles.folder(type, tempDir);
		FileSource f = d.getChild("sub").getChild("f.txt");
		FileRewrite.write(f, "one\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("one\n", read(f), "made, with its folder");
		FileRewrite.write(f, "two\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("two\n", read(f));
		assertEquals(List.of("f.txt"), Arrays.asList(f.getParentFile().list()), "no temporary file is left");
	}

	@Test
	public void whichServicesASettingAffects() {
		// each server reads only its own prefix: the relay's settings aren't the submission server's
		assertTrue(ServiceId.SMTP.isAffectedBy("parley.mail.smtp.requireTls"));
		assertFalse(ServiceId.SUBMISSION.isAffectedBy("parley.mail.smtp.requireTls"), "the relay's own");
		assertTrue(ServiceId.SUBMISSION.isAffectedBy("parley.mail.submission.requireTls"));
		assertFalse(ServiceId.SMTP.isAffectedBy("parley.mail.submission.port"));
		assertFalse(ServiceId.IMAPS.isAffectedBy("parley.mail.imap.requireTls"), "imap's own");
		assertTrue(ServiceId.IMAPS.isAffectedBy("parley.mail.imaps.port"));
		assertFalse(ServiceId.IMAP.isAffectedBy("parley.mail.imaps.port"));
		assertFalse(ServiceId.POP3.isAffectedBy("parley.mail.imap.port"));
		assertTrue(ServiceId.FTP.isAffectedBy("parley.mail.ftp.root"));
		assertFalse(ServiceId.FTP.isAffectedBy("parley.mail.ftps.port"), "ftps' own");
		assertFalse(ServiceId.FTPS.isAffectedBy("parley.mail.ftp.root"), "ftp's own");
		assertTrue(ServiceId.FTP.isAffectedBy("store.sharing"));
		assertFalse(ServiceId.FTP.isAffectedBy("queue.domains"), "the domains are read again by FTP without a restart");
		// the queue's settings: every SMTP server; the store's: every server
		assertTrue(ServiceId.SUBMISSION.isAffectedBy("queue.domains"));
		assertFalse(ServiceId.POP3.isAffectedBy("queue.domains"));
		assertTrue(ServiceId.POP3.isAffectedBy("store.sharing"));
		assertTrue(ServiceId.POP3.isAffectedBy("parley.mail.root"));
		assertTrue(ServiceId.POP3.isAffectedBy("parley.mail.tls.keyStore"));
		assertFalse(ServiceId.POP3.isAffectedBy("parley.iam.registry.file"), "users are reloaded without a restart");
		assertFalse(ServiceId.POP3.isAffectedBy("parley.mail.admin.autoStart"));
	}

	@Test
	public void theStoresAndTheQueuesOwnSettings() throws Exception {
		FileSource root = file("mail");
		write(file("parley-mail.properties"), "parley.mail.root=" + root.getAbsolutePath().replace('\\', '/') + "\n");
		SettingsService s = new SettingsService(dir, new SettingsCatalog());
		s.setNewQueueDefaults(Map.of("aliases", "/etc/parley/aliases.txt"));
		s.load();
		FileSource store = root.getChild(".parley-store.properties");
		FileSource queue = root.getChild(".smtp-queue").getChild("queue.properties");
		assertEquals(store.getAbsolutePath().replace('\\', '/'), s.getStoreFile().getPath());
		assertEquals(queue.getAbsolutePath().replace('\\', '/'), s.getQueueFile().getPath());
		assertFalse(s.getStoreFile().exists(), "not made until something is set");
		assertNull(s.get("store.sharing"));

		// setting one makes its file; the queue has no host name: it is the SMTP server's own
		s.update(Map.of("store.sharing", "host", "parley.mail.smtp.hostname", "mx.a.test", "queue.domains", "a.test,b.test"));
		assertEquals("sharing=host\n", read(store));
		java.util.Properties q = new java.util.Properties();
		q.load(new java.io.StringReader(read(queue)));
		assertNull(q.getProperty("hostname"), "the queue's file is shared by every machine");
		assertEquals("a.test,b.test", q.getProperty("domains"));
		assertEquals("/etc/parley/aliases.txt", q.getProperty("aliases"), "a new queue names the aliases file");
		String smtp = read(file("parley-smtp.properties"));
		assertTrue(smtp.contains(SettingsCatalog.SMTP_HOSTNAME + "=mx.a.test"), smtp);
		assertFalse(read(file("parley-mail.properties")).contains("hostname"));
		assertEquals("a.test,b.test", s.get("queue.domains"));
		assertEquals("host", s.getAll().get("store.sharing"));
		assertThrows(IllegalArgumentException.class, () -> s.set("store.sharing", "sometimes"));

		// edited outside: read again
		write(queue, read(queue).replace("domains=a.test,b.test", "domains=c.test"));
		assertTrue(s.reloadIfChanged());
		assertEquals("c.test", s.get("queue.domains"));

		// another queue folder: the files follow
		s.set(SettingsCatalog.SMTP_QUEUE, "queues/main");
		assertEquals(root.getChild("queues").getChild("main").getChild("queue.properties").getAbsolutePath().replace('\\', '/'), s.getQueueFile().getPath());
		assertNull(s.get("queue.domains"));
		s.set(SettingsCatalog.SMTP_QUEUE, "../outside");
		assertNull(s.getQueueFile(), "under the mail root only");
		assertTrue(s.getAssetError().contains("must be under the mail root"), s.getAssetError());
		assertThrows(IllegalArgumentException.class, () -> s.set("queue.domains", "a.test"));
	}

	@Test
	public void theStoresSettingsOnAnotherFileSystem() throws Exception {
		write(file("parley-mail.properties"), "parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=memory\n");
		SettingsService s = new SettingsService(dir, new SettingsCatalog());
		s.load();
		assertNull(s.getAssetError());
		assertEquals("memory", s.getStoreFile().getFile().getFileSourceFactory().getTypeId(), "on the store's file system");
		s.set("store.sharing", "cluster");
		assertTrue(s.getStoreFile().exists());
		s.getStoreFile().load();
		assertEquals("cluster", s.getStoreFile().get("sharing"));
		assertEquals("/mail/.parley-store.properties", s.getStoreFile().getPath());
	}

	/** Whether this process can make a file in DIR (as root, it can even when the permissions say it can't) 
	 * @throws IOException */
	private static boolean canAddTo(FileSource dir) throws IOException {
		FileSource probe = dir.getChild("probe");
		try {
			return probe.createNewFile() && probe.delete();
		} catch (IOException e) {
			// macOS and Linux say "Permission denied" with an exception, not false
			return false;
		}
	}

	@Test
	public void aFileInAFolderThisProcessCantAddTo() throws Exception {
		FileSource locked = file("root");
		locked.mkdirs();
		FileSource f = locked.getChild(".parley-store.properties");
		write(f, "sharing=off\n");
		org.junit.jupiter.api.Assumptions.assumeFalse(FileSourceFactory.isWindows(), "POSIX permissions");
		TestFiles.setPerms(locked, "r-xr-x---");
		try {
			org.junit.jupiter.api.Assumptions.assumeFalse(canAddTo(locked), "not as root");
			FileRewrite.write(f, "sharing=host\n".getBytes(StandardCharsets.UTF_8));
			assertEquals("sharing=host\n", read(f), "written in place");
		} finally {
			TestFiles.setPerms(locked, "rwx------");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void usersFileIsReadByTheServersList(String type) throws Exception {
		FileSource f = TestFiles.folder(type, tempDir).getChild("users.txt");
		write(f, "# users\nold , secret , READ\n");
		UserService u = TestUsers.service(f);
		u.setDomainCheck(d -> d.equals("a.test"));
		assertEquals(1, u.list().size());
		assertFalse(u.get("old").isHashed(), "a plain text password");
		assertEquals(AuthenticationResult.Status.AUTHENTICATED, u.registry().authenticate(
				new PasswordCredential("old", "secret".toCharArray(), Requester.withoutAddress("test"))).getStatus(), "a plain text password works");

		u.add(TestUsers.actor(u), "Tony@A.test", "password1".toCharArray(), List.of("read", "WRITE", "ADMIN"), null);
		UserRecord tony = u.get("tony@a.test");
		assertEquals("tony@a.test", tony.getName(), "names are kept in lower case");
		assertEquals("a.test/tony", tony.getMaildrop(), "a domain's user lives in domain/user");
		assertEquals(Set.of("READ", "WRITE", "ADMIN"), tony.getPermissions());
		assertTrue(tony.isHashed());
		assertTrue(tony.hasScram());
		assertTrue(tony.isEnabled());
		assertEquals(AuthenticationResult.Status.AUTHENTICATED, u.registry().authenticate(
				new PasswordCredential("tony@a.test", "password1".toCharArray(), Requester.withoutAddress("test"))).getStatus());
		assertEquals(AuthenticationResult.Status.REFUSED, u.registry().authenticate(
				new PasswordCredential("tony@a.test", "password2".toCharArray(), Requester.withoutAddress("test"))).getStatus());

		assertThrows(IllegalArgumentException.class, () -> u.add(TestUsers.actor(u), "x@b.test", "password1".toCharArray(), null, null), "not a local domain");
		assertThrows(IllegalArgumentException.class, () -> u.add(TestUsers.actor(u), "bad,name", "password1".toCharArray(), null, null));
		assertThrows(IllegalArgumentException.class, () -> u.add(TestUsers.actor(u), "short", "pw".toCharArray(), null, null));
		assertThrows(IllegalArgumentException.class, () -> u.add(TestUsers.actor(u), "x", "password1".toCharArray(), null, "../etc"));
		assertThrows(IllegalArgumentException.class, () -> u.add(TestUsers.actor(u), "old", "password1".toCharArray(), null, null), "exists");
		assertThrows(IllegalArgumentException.class, () -> u.delete(TestUsers.actor(u), "tony@a.test"), "the last administrator");
		assertThrows(IllegalArgumentException.class, () -> u.update(TestUsers.actor(u), "tony@a.test", null, List.of("READ"), null), "the last administrator");

		String text = read(f);
		assertTrue(text.startsWith("# users\nold , secret , READ\ntony@a.test , {PBKDF2}"), text);
		assertTrue(text.contains(" , READ|WRITE|ADMIN , maildrop=a.test/tony\n"), text);

		// the servers' registry (parley-net's FileUserRegistry) reads the same file
		FileUserRegistry registry = new FileUserRegistry();
		registry.initialize(f);
		ParleyPrincipal p = registry.findPrincipal("tony@a.test");
		assertNotNull(p);
		assertEquals("a.test/tony", p.getAttribute("maildrop"));
		assertEquals(AuthenticationResult.Status.AUTHENTICATED, registry.authenticate(
				new PasswordCredential("tony@a.test", "password1".toCharArray(), Requester.withoutAddress("test"))).getStatus());
		assertTrue(registry.supports(ProofCredential.class, StoredCredentialType.SCRAM_SHA_256), "every user can log in with SCRAM");

		u.update(TestUsers.actor(u), "tony@a.test", null, null, "somewhere/else");
		assertEquals("somewhere/else", u.get("tony@a.test").getMaildrop());
		u.update(TestUsers.actor(u), "tony@a.test", null, null, "");
		assertEquals("a.test/tony", u.get("tony@a.test").getMaildrop(), "empty: the default again");
		u.update(TestUsers.actor(u), "old", "newpassword".toCharArray(), List.of("READ", "WRITE"), "elsewhere/old");
		assertEquals("elsewhere/old", u.get("old").getMaildrop());
		assertTrue(u.get("old").isHashed());
		u.delete(TestUsers.actor(u), "old");
		assertNull(u.get("old"));
		assertFalse(read(f).contains("old ,"));
		assertTrue(read(f).startsWith("# users\n"), "comments are kept");
	}

	@ParameterizedTest
	@ValueSource(strings = { TestFiles.LOCAL, TestFiles.MEMORY })
	public void aliases(String type) throws Exception {
		FileSource f = TestFiles.folder(type, tempDir).getChild("users.txt");
		write(f, "# users\nroot , pw , ADMIN\ntony , pw , READ\njose , pw , READ\n");
		UserService u = TestUsers.service(f);
		AliasService a = new AliasService(u);
		ParleyPrincipal root = TestUsers.actor(u);
		assertTrue(a.list().isEmpty());
		a.put(root, "Sales@A.test", List.of("tony", " jose "));
		Map<String, List<String>> list = a.list();
		assertEquals(java.util.Set.of("tony", "jose"), new java.util.HashSet<>(list.get("sales@a.test")));
		assertTrue(read(f).contains("alias.sales@a.test=true"), read(f));
		a.put(root, "sales@a.test", List.of("jose"));
		assertEquals(List.of("jose"), a.list().get("sales@a.test"), "tony no longer has it");
		assertTrue(a.delete(root, "sales@a.test"));
		assertFalse(a.delete(root, "sales@a.test"));
		assertFalse(read(f).contains("alias."));
		assertThrows(IllegalArgumentException.class, () -> a.put(root, "x", List.of()));
		assertThrows(IllegalArgumentException.class, () -> a.put(root, "x y", List.of("tony")));
		assertThrows(IllegalArgumentException.class, () -> a.put(root, "x", List.of("jose@example.org")), "an address outside is not a member");
	}

	@Test
	public void logFilesAreReadFromTheEnd() throws Exception {
		FileSource log = file("servers.log");
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < 1000; i++) {
			b.append("line ").append(i).append('\n');
		}
		write(log, b.toString());
		write(file("servers.log.1"), "older\n");
		write(file("secret.txt"), "not a log\n");
		FileSource missing = file("missing.log");
		us.bringardner.parley.mail.admin.log.LogFiles files = new us.bringardner.parley.mail.admin.log.LogFiles(() -> List.of(log, missing));
		assertEquals(List.of(log, file("servers.log.1")), files.list(), "the file and its rotated copy");
		assertNotNull(files.find(log.getPath()));
		assertNull(files.find(file("secret.txt").getPath()), "only the log files");
		assertNull(files.find(dir.getPath() + "/../" + dir.getName() + "/secret.txt"));
		String tail = us.bringardner.parley.mail.admin.log.LogFiles.tail(log, 30);
		assertTrue(tail.startsWith("line 99"), "from the start of a line: " + tail);
		assertTrue(tail.endsWith("line 999\n"));
	}

	@Test
	public void historyIsReadFromTheServersFiles() throws Exception {
		FileSource h = file(".smtp-history");
		h.mkdirs();
		java.time.LocalDate today = java.time.LocalDate.now();
		long now = System.currentTimeMillis();
		write(h.getChild("smtp-" + today + ".jsonl"), "{\"time\":" + (now - 2) + ",\"type\":\"QUEUED\",\"id\":\"m1\",\"from\":\"a@x\",\"recipients\":[\"b@y\"]}\n"
				+ "{\"time\":" + (now - 1) + ",\"type\":\"DELIVERED\",\"id\":\"m1\",\"from\":\"a@x\",\"recipient\":\"b@y\",\"result\":\"ok\"}\n"
				+ "{\"time\":" + now + ",\"type\"\n");
		write(h.getChild("smtp-" + today.minusDays(1) + ".jsonl"), "{\"time\":1,\"type\":\"QUEUED\",\"id\":\"m0\"}\n");
		us.bringardner.parley.mail.admin.history.HistoryStore store = new us.bringardner.parley.mail.admin.history.HistoryStore(() -> h,
				new com.fasterxml.jackson.databind.ObjectMapper());
		List<Map<String, Object>> rows = store.query(today, today, null, null, 100);
		assertEquals(2, rows.size(), "a line being written is skipped");
		assertEquals("DELIVERED", rows.get(0).get("type"), "newest first");
		assertEquals(3, store.query(today.minusDays(1), today, null, null, 100).size());
		assertEquals(1, store.query(today, today, "B@Y", Set.of("DELIVERED"), 100).size());
		assertEquals(0, new us.bringardner.parley.mail.admin.history.HistoryStore(() -> null, new com.fasterxml.jackson.databind.ObjectMapper())
				.query(today, today, null, null, 10).size(), "no history yet");
	}
}
