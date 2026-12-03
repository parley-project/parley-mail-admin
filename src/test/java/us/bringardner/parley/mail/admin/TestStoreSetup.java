package us.bringardner.parley.mail.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.mail.admin.server.StoreSetup;
import us.bringardner.parley.mail.store.MailLocks;

/**
 * StoreSetup makes the store's and the queue's settings in the store, on the file system the
 * servers' settings name (parley-servers-setup uses it for a store that isn't on the local disk),
 * found the way a server finds it, and changes nothing that is there.
 */
public class TestStoreSetup {

	@TempDir
	Path tempDir;
	/** The @TempDir, on the local file system */
	FileSource dir;

	@BeforeEach
	public void localDir() throws IOException {
		dir = TestFiles.local(tempDir);
	}

	@AfterEach
	public void close() {
		RecordingFileSourceFactory.last = null;
	}

	// (a path written into a settings file is a canonical one, with /: in a properties file a \ is an escape)
	private FileSource file(String name, String text) throws IOException {
		return TestFiles.write(dir.getChild(name), text);
	}

	private String run(String... args) throws IOException {
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		new StoreSetup(new PrintStream(b, true, StandardCharsets.UTF_8)).run(args);
		return b.toString(StandardCharsets.UTF_8);
	}

	private static String read(FileSource f) throws IOException {
		try (InputStream in = f.getInputStream()) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private FileSource[] templates() throws IOException {
		return new FileSource[] { file("store.tmpl", "# the store\nsharing=cluster\n"),
				file("queue.tmpl", "# the queue\nhostname=\ndomains=\n#smartHost=x\n") };
	}

	@Test
	public void itWritesIntoTheFileSystemTheSettingsName() throws Exception {
		FileSource[] t = templates();
		FileSource settings = file("parley-mail.properties", "parley.mail.root=/mail\n"
				+ "parley.mail.dataStore=filesource:/?sourcetype=recording&host=db1.example.test&password=@file:/etc/parley/db.secret\n");
		String out = run("--settings", settings.getPath(), "--store-template", t[0].getPath(), "--queue-template", t[1].getPath(),
				"--fill", "hostname=mx1.example.test", "--fill", "domains=", "--require", "hostname", "--require", "domains");

		RecordingFileSourceFactory f = RecordingFileSourceFactory.last;
		assertTrue(f.url.getQuery().contains("host=db1.example.test"), "the connection, as the URL gives it");
		assertTrue(f.url.getQuery().contains("password=@file:/etc/parley/db.secret"));
		FileSource root = f.createFileSource("/mail");
		assertEquals("# the store\nsharing=cluster\n", read(root.getChild(MailLocks.STORE_SETTINGS_FILE)));
		assertEquals("# the queue\nhostname=mx1.example.test\ndomains=\n#smartHost=x\n",
				read(root.getChild(".smtp-queue").getChild("queue.properties")));
		assertTrue(out.contains("made filesource:/?... /mail .parley-store.properties"), out);
		assertTrue(out.contains("set hostname=mx1.example.test in filesource:/?... /mail .smtp-queue/queue.properties"), out);
		assertTrue(out.contains("missing domains= in"), out);
		assertFalse(out.contains("missing hostname"), out);
	}

	@Test
	public void itChangesNothingThatIsThere() throws Exception {
		FileSource[] t = templates();
		FileSource store = dir.getChild("mail");
		FileSource settings = file("parley-mail.properties", "parley.mail.root=" + store.getCanonicalPath() + "\nparley.mail.dataStore=filesource:/?sourcetype=fileproxy\n");
		run("--settings", settings.getPath(), "--store-template", t[0].getPath(), "--queue-template", t[1].getPath(),
				"--fill", "hostname=a.example.test", "--fill", "domains=example.test");
		TestFiles.write(store.getChild(".parley-store.properties"), "sharing=host\n");

		FileSource other = file("other.tmpl", "sharing=off\n");
		String out = run("--settings", settings.getPath(), "--store-template", other.getPath(), "--queue-template", other.getPath(),
				"--fill", "hostname=b.example.test", "--fill", "domains=other.test", "--require", "hostname");
		assertEquals("", out, "nothing to do");
		assertEquals("sharing=host\n", read(store.getChild(".parley-store.properties")));
		String q = read(store.getChild(".smtp-queue").getChild("queue.properties"));
		assertTrue(q.contains("hostname=a.example.test\n") && q.contains("domains=example.test\n"), q);
	}

	@Test
	public void aQueueElsewhereUnderTheRoot() throws Exception {
		FileSource[] t = templates();
		FileSource store = dir.getChild("mail");
		FileSource settings = file("parley-mail.properties", "parley.mail.root=" + store.getCanonicalPath() + "\nparley.mail.dataStore=filesource:/?sourcetype=fileproxy\n");
		run("--settings", settings.getPath(), "--queue", "queues/relay", "--queue-template", t[1].getPath());
		assertTrue(store.getChild("queues").getChild("relay").getChild("queue.properties").isFile());
		assertThrows(IOException.class, () -> run("--settings", settings.getPath(), "--queue", "../out", "--queue-template", t[1].getPath()));
	}

	@Test
	public void aLaterSettingsFileWins() throws Exception {
		FileSource[] t = templates();
		FileSource first = file("a.properties", "parley.mail.root=/nowhere\nparley.mail.dataStore=filesource:/?sourcetype=nosuch\n");
		FileSource second = file("b.properties", "parley.mail.root=filesource:/mail?sourcetype=recording&host=db2.example.test\n");
		run("--settings", first.getPath(), "--settings", second.getPath(), "--store-template", t[0].getPath());
		assertTrue(RecordingFileSourceFactory.last.createFileSource("/mail").getChild(MailLocks.STORE_SETTINGS_FILE).isFile());
	}

	@Test
	public void aStoreThatCantBeOpenedSaysWhyWithoutTheUrlsSettings() throws Exception {
		FileSource settings = file("parley-mail.properties", "parley.mail.root=filesource:/mail?sourcetype=nosuch&password=hunter2\n");
		IOException e = assertThrows(IOException.class, () -> run("--settings", settings.getPath()));
		assertTrue(e.getMessage().startsWith("Can't open the mail store filesource:/mail?..."), e.getMessage());
		assertFalse(e.getMessage().contains("hunter2"), e.getMessage());

		FileSource unknown = file("u.properties", "parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=nosuch\n");
		e = assertThrows(IOException.class, () -> run("--settings", unknown.getPath()));
		assertTrue(e.getMessage().startsWith("Can't open the mail store filesource:/?..."), e.getMessage());
	}
}
