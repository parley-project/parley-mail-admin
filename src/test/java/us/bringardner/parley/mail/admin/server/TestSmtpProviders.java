package us.bringardner.parley.mail.admin.server;


import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.mail.admin.TestFiles;
import us.bringardner.parley.smtp.server.SmtpServer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import javax.management.JMX;
import javax.management.MBeanServer;
import javax.management.ObjectName;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.smtp.queue.MailQueueMXBean;
import us.bringardner.parley.smtp.queue.QueueHistory;
import us.bringardner.parley.logging.testing.ErrorsExpected;

/**
 * The SMTP providers: the relay and submission servers, each reading its own settings when it starts, using the
 * queue their settings name, each queue's JMX bean, its history, and what a server needs to start.
 */
@ErrorsExpected
public class TestSmtpProviders {

	private static final String[] CLEARED = { "parley.mail.smtp.configFile", "parley.mail.smtp.port", "parley.mail.submission.port", "parley.mail.submissions.port",
			"parley.mail.smtp.secure", "parley.iam.registry", "parley.iam.registry.file", "parley.mail.root", "parley.mail.smtp.domains", "parley.mail.smtp.hostname",
			"parley.mail.smtp.authenticationProvider", "parley.mail.smtp.userFile", "parley.mail.submission.authenticationProvider",
			"parley.mail.submission.userFile", "parley.mail.tls.keyStore", "parley.mail.submissions.keyStoreName", QueueHistory.HISTORY_PROP,
			QueueHistory.DIRECTORY_PROP };

	@TempDir
	Path tempDir;

	/** The @TempDir, on the local file system */
	private FileSource dir() throws java.io.IOException {
		return TestFiles.local(tempDir);
	}

	private final Map<String, String> saved = new HashMap<>();
	private ServerLauncher launcher;

	@BeforeEach
	public void clear() {
		us.bringardner.parley.core.BaseObject.clearSettings(); // the settings of a file read before stay for the process
		for (String n : CLEARED) {
			saved.put(n, System.getProperty(n));
			System.clearProperty(n);
		}
	}

	@AfterEach
	public void restore() {
		us.bringardner.parley.core.BaseObject.clearSettings();
		if (launcher != null) {
			launcher.close();
		}
		for (String n : CLEARED) {
			System.clearProperty(n);
			if (saved.get(n) != null) {
				System.setProperty(n, saved.get(n));
			}
		}
	}

	private static int freePort() throws Exception {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	private void write(String name, String... lines) throws Exception {
		// (a .properties file reads \ as an escape: the paths in it have / on Windows)
		TestFiles.writeBytes(dir().getChild(name), (String.join("\n", lines).replace('\\', '/') + "\n").getBytes(StandardCharsets.UTF_8));
	}

	private static String reply(BufferedReader in) throws IOException {
		String line;
		do {
			line = in.readLine();
		} while (line != null && line.length() > 3 && line.charAt(3) == '-');
		return line;
	}

	private static void send(int port) throws Exception {
		try (Socket s = new Socket("127.0.0.1", port)) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
			OutputStream out = s.getOutputStream();
			assertTrue(reply(in).startsWith("220"));
			String[][] dialog = { { "EHLO client.example", "250" }, { "MAIL FROM:<someone@example.com>", "250" },
					{ "RCPT TO:<tony@localhost>", "250" }, { "DATA", "354" },
					{ "Subject: hi\r\nFrom: someone@example.com\r\nTo: tony@localhost\r\n\r\nHello\r\n.", "250" }, { "QUIT", "221" } };
			for (String[] step : dialog) {
				out.write((step[0] + "\r\n").getBytes(StandardCharsets.US_ASCII));
				String r = reply(in);
				assertTrue(r != null && r.startsWith(step[1]), step[0] + ": " + r);
			}
		}
	}

	@Test
	public void providersFound() {
		assertTrue(ServerLauncher.providers().keySet().containsAll(Arrays.asList("smtp", "submission", "submissions")));
	}

	/**
	 * The relay and submission servers, each from its own configuration, given the same queue: each
	 * opens it (as servers in two processes would) and its queue is a JMX bean named after it.
	 */
	@Test
	public void relayAndSubmissionUseTheQueueTheirSettingsName() throws Exception {
		int smtp = freePort();
		int submission = freePort();
		FileSource mail = dir().getChild("mail");
		MailStoreSetup.setUp(mail, "localhost"); // the administrator
		write("users.txt", "tony , secret , READ|WRITE", "domain: localhost");
		// the servers read the file their configFile setting names, when they start
		write("smtp.properties", "parley.mail.root=" + mail.getPath(), "parley.iam.registry=us.bringardner.parley.net.server.FileUserRegistry\nparley.iam.registry.file=" + dir().getChild("users.txt").getPath(), "parley.mail.smtp.port=" + smtp, "parley.mail.submission.port=" + submission,
				"parley.mail.smtp.hostname=mx.localhost", "parley.mail.submission.hostname=submit.localhost");
		System.setProperty("parley.mail.smtp.configFile", dir().getChild("smtp.properties").getPath());
		ServerContext context = new ServerContext();
		launcher = new ServerLauncher("SmtpTest", new LaunchSettings(new Properties()), Arrays.asList("smtp", "submission", "submissions"),
				context);
		launcher.init();
		launcher.startAll();
		assertEquals(ServerLauncher.State.FAILED, launcher.getState("submissions"), "no key store: it refuses to start");
		assertTrue(launcher.getServer("submissions").getError().contains("key store"), launcher.getServer("submissions").getError());
		assertEquals(ServerLauncher.State.RUNNING, launcher.getState("smtp"));
		assertEquals(ServerLauncher.State.RUNNING, launcher.getState("submission"));

		MBeanServer mbs = ManagementFactory.getPlatformMBeanServer();
		ObjectName name = new ObjectName("us.bringardner.parley:type=MailQueue,name=smtp");
		ObjectName subName = new ObjectName("us.bringardner.parley:type=MailQueue,name=submission");
		assertTrue(mbs.isRegistered(name));
		assertTrue(mbs.isRegistered(subName));
		MailQueueMXBean q = JMX.newMXBeanProxy(mbs, name, MailQueueMXBean.class);
		assertTrue(q.isRunning());
		assertEquals(mail.getChild(QueueHistory.DEFAULT_DIRECTORY).getAbsolutePath(), q.getHistoryDirectory());

		// each server's own hostname
		try (Socket s = new Socket("127.0.0.1", smtp)) {
			assertTrue(new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine().contains("mx.localhost"));
		}
		try (Socket s = new Socket("127.0.0.1", submission)) {
			assertTrue(new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine().contains("submit.localhost"));
		}

		send(smtp);
		FileSource history = FileSource.of(q.getHistoryDirectory()).getChild(QueueHistory.PREFIX + LocalDate.now() + QueueHistory.SUFFIX);
		String text = "";
		for (int i = 0; i < 100 && !text.contains("\"DELIVERED\""); i++) {
			Thread.sleep(100);
			text = history.isFile() ? new String(TestFiles.bytes(history), StandardCharsets.UTF_8) : "";
		}
		assertTrue(text.contains("\"type\":\"QUEUED\"") && text.contains("\"recipient\":\"tony@localhost\""), text);
		assertTrue(text.contains("\"type\":\"DELIVERED\""), text);

		// the open connections
		try (Socket open = new Socket("127.0.0.1", submission)) {
			new BufferedReader(new InputStreamReader(open.getInputStream(), StandardCharsets.US_ASCII)).readLine(); // the greeting
			us.bringardner.parley.net.server.ParleyConnection[] list = launcher.getServer("submission").getConnectionList();
			assertEquals(1, list.length);
			assertTrue(list[0].getRemote().startsWith("127.0.0.1:"), list[0].getRemote());
			assertEquals(null, list[0].getUser(), "not logged in");
			assertFalse(list[0].isSecure());
		}

		// each server's queue goes with it
		launcher.restart("submission");
		assertTrue(mbs.isRegistered(name));
		assertTrue(mbs.isRegistered(subName));
		launcher.stop("submission");
		assertFalse(mbs.isRegistered(subName));
		assertTrue(mbs.isRegistered(name), "the relay still runs");
		launcher.stop("smtp");
		assertFalse(mbs.isRegistered(name));
	}

	/** A queue without settings isn't used: the server doesn't start. */
	@Test
	public void aQueueWithoutSettingsIsRefused() throws Exception {
		FileSource mail = dir().getChild("mail");
		us.bringardner.parley.mail.store.MailLocks.writeStoreSettings(mail, us.bringardner.parley.net.lock.Sharing.HOST);
		// the servers read the file their configFile setting names, when they start
		write("smtp.properties", "parley.mail.root=" + mail.getPath(), "parley.mail.smtp.port=" + freePort(), "parley.mail.smtp.hostname=mx.localhost");
		System.setProperty("parley.mail.smtp.configFile", dir().getChild("smtp.properties").getPath());
		launcher = new ServerLauncher("SmtpNoQueue", new LaunchSettings(new Properties()), Arrays.asList("smtp"),
				new ServerContext(javax.management.MBeanServerFactory.newMBeanServer()));
		launcher.init();
		launcher.startAll(); // the server can't start: FAILED, with why
		assertEquals(ServerLauncher.State.FAILED, launcher.getState("smtp"));
		String error = launcher.getServer("smtp").getError();
		assertTrue(error.contains(us.bringardner.parley.smtp.queue.MailQueue.SETTINGS_FILE), error);
	}

	/** No hostname: no default from the machine's name, the server doesn't start. */
	@Test
	public void aServerWithoutAHostnameIsRefused() throws Exception {
		FileSource mail = dir().getChild("mail");
		MailStoreSetup.setUp(mail, "localhost");
		// the servers read the file their configFile setting names, when they start
		write("smtp.properties", "parley.mail.root=" + mail.getPath(), "parley.mail.smtp.port=" + freePort());
		System.setProperty("parley.mail.smtp.configFile", dir().getChild("smtp.properties").getPath());
		launcher = new ServerLauncher("SmtpNoHost", new LaunchSettings(new Properties()), Arrays.asList("smtp"),
				new ServerContext(javax.management.MBeanServerFactory.newMBeanServer()));
		launcher.init();
		launcher.startAll(); // the server can't start: FAILED, with why
		assertEquals(ServerLauncher.State.FAILED, launcher.getState("smtp"));
		String error = launcher.getServer("smtp").getError();
		assertTrue(error.contains("parley.mail.smtp.hostname"), error);
	}

	/** AUTH PLAIN on a server; the reply's code */
	private static String auth(int port, String user, String password) throws Exception {
		try (Socket s = new Socket("127.0.0.1", port)) {
			s.setSoTimeout(20000);
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
			OutputStream out = s.getOutputStream();
			assertTrue(reply(in).startsWith("220"));
			out.write("EHLO client.example\r\n".getBytes(StandardCharsets.US_ASCII));
			assertTrue(reply(in).startsWith("250"));
			String token = java.util.Base64.getEncoder().encodeToString(("\0" + user + "\0" + password).getBytes(StandardCharsets.UTF_8));
			out.write(("AUTH PLAIN " + token + "\r\n").getBytes(StandardCharsets.US_ASCII));
			String r = reply(in);
			return r.substring(0, 3);
		}
	}

	@Test
	public void aSubmissionServerWithItsOwnUsersKeepsThem() throws Exception {
		int smtp = freePort();
		int submission = freePort();
		write("users.txt", "tony , secret , READ|WRITE", "domain: localhost");
		write("own.txt", "jose , other , READ|WRITE");
		MailStoreSetup.setUp(dir().getChild("mail"), "localhost");
		// the servers read the file their configFile setting names, when they start
		write("smtp.properties", "parley.mail.root=" + dir().getChild("mail").getPath(), "parley.iam.registry=us.bringardner.parley.net.server.FileUserRegistry\nparley.iam.registry.file=" + dir().getChild("users.txt").getPath(), "parley.mail.smtp.port=" + smtp, "parley.mail.submission.port=" + submission,
				"parley.mail.smtp.hostname=localhost", "parley.mail.submission.hostname=localhost",
				"parley.mail.submission.authenticationProvider=us.bringardner.parley.net.server.FileUserRegistry",
				"parley.mail.submission.file=" + dir().getChild("own.txt").getPath());
		System.setProperty("parley.mail.smtp.configFile", dir().getChild("smtp.properties").getPath());
		ServerContext context = new ServerContext(javax.management.MBeanServerFactory.newMBeanServer());
		launcher = new ServerLauncher("SmtpUsersTest", new LaunchSettings(new Properties()), Arrays.asList("smtp", "submission"), context);
		launcher.init();
		launcher.startAll();
		assertEquals("235", auth(submission, "jose", "other"), "its own users");
		assertEquals("535", auth(submission, "tony", "secret"), "not the shared users");
		assertEquals("235", auth(smtp, "tony", "secret"), "the relay has the shared users");
	}

	/** No server has a role: implicit TLS is a transport setting of any server, and the prefix is the one it is given. */
	@Test
	public void implicitTlsAndThePrefixAreJustSettings() {
		SmtpServer smtp = new SmtpServer(0, SmtpServer.SMTP_NAME, true);
		assertEquals(SmtpServer.SMTP_PREFIX, smtp.getPropertyPrefix());
		SmtpServer submissions = new SmtpServer(0, SmtpServer.SMTP_NAME, true, SmtpServer.SUBMISSIONS_PREFIX);
		assertEquals(SmtpServer.SUBMISSIONS_PREFIX, submissions.getPropertyPrefix());
		SmtpServer submission = new SmtpServer(0, SmtpServer.SMTP_NAME, false, SmtpServer.SUBMISSION_PREFIX);
		assertEquals(SmtpServer.SUBMISSION_PREFIX, submission.getPropertyPrefix());
	}

	/** The machine's settings under parley.mail.smtp are given to a server with none of its own, and a server's own wins. */
	@Test
	public void theMachinesSettingsAreGivenToAServerThatHasNone() {
		System.setProperty("parley.mail.smtp.dnsCache.maxEntries", "77");
		System.setProperty("parley.mail.smtp.dnsCache.share", "mail");
		System.setProperty("parley.mail.smtp.requireTls", "true");
		System.setProperty("parley.mail.submission.dnsCache.share", "own");
		try {
			SmtpProviders.MachineSmtpServer submission = new SmtpProviders.MachineSmtpServer(0, false, SmtpServer.SUBMISSION_PREFIX);
			assertEquals("77", submission.getProperty("parley.mail.submission.dnsCache.maxEntries"), "the machine's");
			assertEquals("own", submission.getProperty("parley.mail.submission.dnsCache.share"), "its own wins");
			assertEquals(null, submission.getProperty("parley.mail.submission.requireTls"), "only the machine's settings are given");
		} finally {
			for (String k : new String[] {"dnsCache.maxEntries", "dnsCache.share", "requireTls"}) {
				System.clearProperty("parley.mail.smtp." + k);
			}
			System.clearProperty("parley.mail.submission.dnsCache.share");
		}
	}

	/** The administrator sets one host name for the machine; a server with none of its own gets it from the application. */
	@Test
	public void aServerWithNoHostnameOfItsOwnGetsTheMachinesFromTheApplication() throws Exception {
		int smtp = freePort();
		int submission = freePort();
		MailStoreSetup.setUp(dir().getChild("mail"), "mx.shared.test");
		write("smtp.properties", "parley.mail.root=" + dir().getChild("mail").getPath(), "parley.mail.smtp.port=" + smtp,
				"parley.mail.submission.port=" + submission, "parley.mail.smtp.hostname=mx.shared.test");
		System.setProperty("parley.mail.smtp.configFile", dir().getChild("smtp.properties").getPath());
		ServerContext context = new ServerContext(javax.management.MBeanServerFactory.newMBeanServer());
		launcher = new ServerLauncher("SmtpHostnameTest", new LaunchSettings(new Properties()), Arrays.asList("smtp", "submission"), context);
		launcher.init();
		launcher.startAll();
		try (java.net.Socket s = new java.net.Socket("localhost", submission)) {
			s.setSoTimeout(10000);
			assertTrue(reply(new java.io.BufferedReader(new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII))).startsWith("220 mx.shared.test"), "the greeting names the machine");
		}
	}
}
