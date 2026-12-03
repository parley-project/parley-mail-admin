package us.bringardner.parley.mail.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.mail.admin.history.HistoryStore;
import us.bringardner.parley.mail.admin.settings.SettingsCatalog;
import us.bringardner.parley.mail.admin.settings.SettingsService;
import us.bringardner.parley.logging.testing.ErrorsExpected;

/**
 * A mail store that isn't on this machine's disk (a database several servers share, say): the
 * admin opens it as the servers do, from parley.mail.dataStore (a filesource: URL carrying the connection) or a
 * filesource: URL as the root, for the store's and queue's settings, mailbox sizes and the SMTP history.
 */
public class RemoteStoreTest {

	@TempDir
	Path tempDir;

	/** The @TempDir, on the local file system */
	private FileSource dir() throws java.io.IOException {
		return TestFiles.local(tempDir);
	}

	@AfterEach
	public void close() {
		RecordingFileSourceFactory.last = null;
	}

	private void settings(String text) throws IOException {
		TestFiles.write(dir().getChild("parley-mail.properties"), text);
	}

	private static void write(FileSource f, String text) throws IOException {
		f.getParentFile().mkdirs();
		try (OutputStream o = f.getOutputStream()) {
			o.write(text.getBytes(StandardCharsets.UTF_8));
		}
	}

	@ErrorsExpected
	@Test
	public void theDataStoreGetsItsConnectionFromTheUrl() throws Exception {
		settings("parley.mail.root=/mail\n"
				+ "parley.mail.dataStore=filesource:/?sourcetype=recording&host=db1.example.test&password=@file:/etc/parley/db.secret\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		assertNull(s.getAssetError());
		assertFalse(s.isLocalMailRoot());
		RecordingFileSourceFactory f = RecordingFileSourceFactory.last;
		assertTrue(f.url.getQuery().contains("host=db1.example.test"), f.url.getQuery());
		assertTrue(f.url.getQuery().contains("password=@file:/etc/parley/db.secret"), "the reference: the file system reads it");

		s.set("store.sharing", "cluster");
		s.set("queue.domains", "example.test");
		FileSource root = s.getMailRoot();
		assertSame(f, root.getFileSourceFactory(), "one connection, kept");
		assertTrue(root.getChild(".parley-store.properties").isFile(), "written to the store's file system");
		assertTrue(root.getChild(".smtp-queue").getChild("queue.properties").isFile());
	}

	@Test
	public void aFilesourceUrlRoot() throws Exception {
		settings("parley.mail.root=filesource:/mail?sourcetype=recording&host=db2.example.test\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		assertNull(s.getAssetError());
		assertFalse(s.isLocalMailRoot(), "a URL is never a local path");
		assertTrue(RecordingFileSourceFactory.last.url.getQuery().contains("host=db2.example.test"));
		assertEquals(RecordingFileSourceFactory.ID, s.getStoreFile().getFile().getFileSourceFactory().getTypeId(), "on the URL's file system");
		assertEquals("/mail/.parley-store.properties", s.getStoreFile().getPath());
	}

	@Test
	public void aStoreThatCantBeReachedIsSaidWithoutTheUrlsSettings() throws Exception {
		settings("parley.mail.root=filesource:/mail?sourcetype=nosuch&password=hunter2\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		assertNull(s.getStoreFile());
		assertNotNull(s.getAssetError());
		assertTrue(s.getAssetError().startsWith("Can't reach the mail root filesource:/mail?..."), s.getAssetError());
		assertFalse(s.getAssetError().contains("hunter2"), s.getAssetError());
		IOException e = assertThrows(IOException.class, s::getMailRoot);
		assertFalse(e.getMessage().contains("hunter2"), e.getMessage());

		settings("parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=nosuch&password=hunter2\n");
		s.load();
		assertTrue(s.getAssetError().startsWith("Can't reach the mail root filesource:/?..."), s.getAssetError());
		assertFalse(s.getAssetError().contains("hunter2"), s.getAssetError());
	}

	@Test
	public void theStorePagesSayWhyAStoreCantBeUsed() throws Exception {
		// a mail root that can't be opened is a problem the pages say, without the URL's settings
		settings("parley.mail.root=filesource:/mail?sourcetype=nosuch&password=hunter2\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		String problem = s.getStoreProblem();
		assertNotNull(problem);
		assertTrue(problem.startsWith("Can't reach the mail root filesource:/mail?..."), problem);
		assertFalse(problem.contains("hunter2"), problem);

		// one that is reachable is none
		settings("parley.mail.root=" + tempDir.resolve("mail").toString().replace('\\', '/') + "\n");
		s.load();
		assertNull(s.getStoreProblem());

		// and so is one that isn't set: the pages serve their own folder then
		settings("# no mail root\n");
		s.load();
		assertNotNull(s.getAssetError());
		assertNull(s.getStoreProblem());
	}

	@Test
	public void aNewConnectionOnlyWhenItsSettingsChange() throws Exception {
		settings("parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=recording&host=a\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		FileSource first = s.getMailRoot();
		assertSame(first, s.getMailRoot());
		s.set(SettingsCatalog.DATA_STORE, "filesource:/?sourcetype=recording&host=b");
		FileSource second = s.getMailRoot();
		assertFalse(first == second);
		assertTrue(((RecordingFileSourceFactory) second.getFileSourceFactory()).url.getQuery().contains("host=b"));
	}

	@Test
	public void theHistoryOnTheStoresFileSystem() throws Exception {
		settings("parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=recording\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		FileSource h = s.getMailRoot().getChild(".smtp-history");
		java.time.LocalDate today = java.time.LocalDate.now();
		write(h.getChild("smtp-" + today + ".jsonl"), "{\"time\":1,\"type\":\"QUEUED\",\"id\":\"m1\"}\n");
		List<Map<String, Object>> rows = new HistoryStore(() -> h, new com.fasterxml.jackson.databind.ObjectMapper()).query(today, today, null,
				null, 10);
		assertEquals(1, rows.size());
		assertEquals("m1", rows.get(0).get("id"));
	}

	@Test
	public void theHistoryOnLocalDiskBesideAStoreOnAnotherFileSystem() throws Exception {
		FileSource local = dir().getChild("local-history");
		settings("parley.mail.root=/mail\nparley.mail.dataStore=filesource:/?sourcetype=recording\n");
		SettingsService s = new SettingsService(dir(), new SettingsCatalog());
		s.load();
		s.set(SettingsCatalog.QUEUE_HISTORY_FILE_SOURCE, "FileProxy");
		s.set(SettingsCatalog.QUEUE_HISTORY_DIRECTORY, local.getPath());
		assertEquals("FileProxy", s.get(SettingsCatalog.QUEUE_HISTORY_FILE_SOURCE, null));
		FileSource h = us.bringardner.parley.smtp.queue.QueueHistory.folder(s.getMailRoot(),
				s.get(SettingsCatalog.QUEUE_HISTORY_FILE_SOURCE, null), s.get(SettingsCatalog.QUEUE_HISTORY_DIRECTORY, null));
		assertEquals("fileproxy", h.getFileSourceFactory().getTypeId());
		assertEquals(local.getAbsolutePath(), h.getAbsolutePath());
		assertEquals("recording", s.getMailRoot().getFileSourceFactory().getTypeId(), "the mail itself stays on its own file system");
	}
}
