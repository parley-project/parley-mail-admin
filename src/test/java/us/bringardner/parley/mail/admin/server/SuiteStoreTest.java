package us.bringardner.parley.mail.admin.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.mail.store.MailLocks;
import us.bringardner.parley.net.lock.Sharing;
import us.bringardner.parley.pop3.server.Pop3Server;

/** The mail store as the application finds it: the DataStore, the root inside it, and the sharing it tells the servers. */
public class SuiteStoreTest {

	@TempDir
	Path tempDir;

	@AfterEach
	public void clear() {
		System.clearProperty(SuiteStore.DATA_STORE);
		System.clearProperty(SuiteStore.ROOT);
		System.clearProperty("parley.mail.sharedStore");
	}

	private FileSource dir(String name) throws IOException {
		return FileSourceFactory.getDefaultFactory().createFileSource(tempDir.resolve(name).toString());
	}

	@Test
	public void theRootIsAPathInsideTheDataStore() throws Exception {
		FileSource store = dir("data");
		FileSource root = SuiteStore.open(store.getPath(), "/mail");
		assertEquals(store.getChild("mail").getAbsolutePath(), root.getAbsolutePath());
		assertTrue(root.isDirectory(), "made");
	}

	@Test
	public void withNoRootTheDataStoreIsTheRoot() throws Exception {
		FileSource store = dir("data");
		assertEquals(store.getAbsolutePath(), SuiteStore.open(store.getPath(), null).getAbsolutePath());
	}

	@Test
	public void withNoDataStoreTheRootIsOnTheDefaultFileSystem() throws Exception {
		FileSource store = dir("plain");
		assertEquals(store.getAbsolutePath(), SuiteStore.open(null, store.getPath()).getAbsolutePath());
		assertThrows(IOException.class, () -> SuiteStore.open(null, null));
	}

	@Test
	public void aUrlRootNeedsNoDataStore() throws Exception {
		// the data store isn't opened for a root that names its own file system
		FileSource root = SuiteStore.open("filesource:/?sourcetype=nosuch", "filesource:/mail?sourcetype=memory");
		assertEquals("memory", root.getFileSourceFactory().getTypeId());
	}

	@Test
	public void aUrlIsOpenedWithItsOwnHandlerNotTheOneTheJdkFinds() throws Exception {
		// (in Tomcat the JDK can't find the handler: the URL must carry it)
		FileSource f = SuiteStore.ofUrl("  filesource:/mail?sourcetype=memory  ");
		assertEquals("memory", f.getFileSourceFactory().getTypeId());
	}

	@Test
	public void fileOfTakesAUrlOrAPath() throws Exception {
		assertEquals("memory", SuiteStore.fileOf("filesource:/mail?sourcetype=memory").getFileSourceFactory().getTypeId());
		FileSource d = dir("fileof");
		assertEquals(d.getAbsolutePath(), SuiteStore.fileOf(" " + d.getPath() + " ").getAbsolutePath());
	}

	@Test
	public void aStoreThatCantBeOpenedSaysSoWithoutTheQuery() {
		IOException e = assertThrows(IOException.class, () -> SuiteStore.open("filesource:/?sourcetype=nosuch&password=hunter2", "/mail"));
		assertFalse(String.valueOf(e.getMessage()).contains("hunter2"), e.getMessage());
		assertEquals("filesource:/?... /mail", SuiteStore.describe("filesource:/?sourcetype=nosuch&password=hunter2", "/mail"));
	}

	@Test
	public void theSharingIsWhatTheStoresFileSays() throws Exception {
		FileSource root = SuiteStore.open(dir("data").getPath(), "/mail");
		assertNull(SuiteStore.sharingOf(root), "no file: the servers assume host");
		MailLocks.writeStoreSettings(root, Sharing.CLUSTER);
		assertSame(Sharing.CLUSTER, SuiteStore.sharingOf(root));
	}

	@Test
	public void aServerIsToldTheSharingOfItsStore() throws Exception {
		FileSource store = dir("data");
		FileSource root = SuiteStore.open(store.getPath(), "/mail");
		MailLocks.writeStoreSettings(root, Sharing.CLUSTER);
		System.setProperty(SuiteStore.DATA_STORE, store.getPath());
		System.setProperty(SuiteStore.ROOT, "/mail");
		Pop3Server s = new Pop3Server(0, Pop3Server.POP3_NAME, false);
		assertFalse(s.isStoreSharingTold());
		SuiteStore.tell(s);
		assertSame(Sharing.CLUSTER, s.getStoreSharing());
		assertTrue(s.isStoreSharingTold());
	}

	@Test
	public void aServerTheApplicationAlreadyToldIsLeftAlone() throws Exception {
		FileSource store = dir("data");
		MailLocks.writeStoreSettings(SuiteStore.open(store.getPath(), "/mail"), Sharing.CLUSTER);
		System.setProperty(SuiteStore.DATA_STORE, store.getPath());
		System.setProperty(SuiteStore.ROOT, "/mail");
		Pop3Server s = new Pop3Server(0, Pop3Server.POP3_NAME, false);
		s.setStoreSharing(Sharing.OFF);
		SuiteStore.tell(s);
		assertSame(Sharing.OFF, s.getStoreSharing());
	}

	@Test
	public void aStoreWithNoFileLeavesTheServersDefault() throws Exception {
		System.setProperty(SuiteStore.DATA_STORE, dir("data").getPath());
		Pop3Server s = new Pop3Server(0, Pop3Server.POP3_NAME, false);
		SuiteStore.tell(s);
		assertFalse(s.isStoreSharingTold());
		assertSame(Sharing.HOST, s.getStoreSharing());
	}
}
