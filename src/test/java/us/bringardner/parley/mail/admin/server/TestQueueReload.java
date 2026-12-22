package us.bringardner.parley.mail.admin.server;

import us.bringardner.parley.mail.admin.TestFiles;
import us.bringardner.parley.smtp.server.SmtpServer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import javax.management.JMX;
import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.smtp.dkim.DkimKeys;
import us.bringardner.parley.smtp.queue.MailQueue;
import us.bringardner.parley.smtp.queue.MailQueueMXBean;

/**
 * The queue's reload over JMX: a domain, its aliases and its DKIM key added to the queue's settings
 * are used at once by a running server, with no restart; settings that can't be read change nothing;
 * a domain taken out is no longer local.
 */
public class TestQueueReload {

	private static final String[] CLEARED = { "parley.mail.smtp.configFile", "parley.mail.smtp.port", "parley.mail.submission.port", "parley.mail.submissions.port",
			"parley.iam.registry", "parley.iam.registry.file", "parley.mail.root", "parley.mail.smtp.hostname" };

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

	private void write(FileSource f, String... lines) throws Exception {
		TestFiles.writeBytes(f, (String.join("\n", lines).replace('\\', '/') + "\n").getBytes(StandardCharsets.UTF_8));
	}

	private static String reply(BufferedReader in) throws IOException {
		String line;
		do {
			line = in.readLine();
		} while (line != null && line.length() > 3 && line.charAt(3) == '-');
		return line;
	}

	/** The server's answer to RCPT TO for this address (from a client it doesn't relay for) */
	private static String rcpt(int port, String address) throws Exception {
		try (Socket s = new Socket("127.0.0.1", port)) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
			OutputStream out = s.getOutputStream();
			assertTrue(reply(in).startsWith("220"));
			out.write("EHLO client.example\r\n".getBytes(StandardCharsets.US_ASCII));
			assertTrue(reply(in).startsWith("250"));
			out.write("MAIL FROM:<someone@example.com>\r\n".getBytes(StandardCharsets.US_ASCII));
			assertTrue(reply(in).startsWith("250"));
			out.write(("RCPT TO:<" + address + ">\r\n").getBytes(StandardCharsets.US_ASCII));
			String r = reply(in);
			out.write("QUIT\r\n".getBytes(StandardCharsets.US_ASCII));
			return r;
		}
	}

	/** What the server answers to DATA after a recipient it accepted: 354 starts the message, 554 refuses it */
	private static String data(int port, String address) throws Exception {
		try (Socket s = new Socket("127.0.0.1", port)) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
			OutputStream out = s.getOutputStream();
			assertTrue(reply(in).startsWith("220"));
			out.write("EHLO client.example\r\n".getBytes(StandardCharsets.US_ASCII));
			assertTrue(reply(in).startsWith("250"));
			out.write("MAIL FROM:<someone@example.com>\r\n".getBytes(StandardCharsets.US_ASCII));
			assertTrue(reply(in).startsWith("250"));
			out.write(("RCPT TO:<" + address + ">\r\n").getBytes(StandardCharsets.US_ASCII));
			assertTrue(reply(in).startsWith("250"), "the recipient is accepted at RCPT: " + address);
			out.write("DATA\r\n".getBytes(StandardCharsets.US_ASCII));
			String r = reply(in);
			out.write("QUIT\r\n".getBytes(StandardCharsets.US_ASCII));
			return r;
		}
	}

	/** The user file the server reads, with the domains as the registry's domains */
	private FileSource usersFile;

	/** The local domains are the user registry's: the user file holds them, one line each */
	private void domains(String domains) throws Exception {
		List<String> lines = new ArrayList<>();
		lines.add("tony , secret , READ|WRITE");
		for (String d : domains.split(",")) {
			lines.add("domain: " + d.trim());
		}
		write(usersFile, lines.toArray(new String[0]));
	}

	private void queueSettings(FileSource queueDir, String domains, String... more) throws Exception {
		domains(domains);
		Properties q = MailQueue.readSettings(queueDir);
		for (int i = 0; i + 1 < more.length; i += 2) {
			if (more[i + 1] == null) {
				q.remove(more[i]);
			} else {
				q.setProperty(more[i], more[i + 1]);
			}
		}
		MailQueue.writeSettings(queueDir, q);
	}

	@Test
	public void aNewDomainItsAliasesAndKeyAreUsedWithoutARestart() throws Exception {
		int port = freePort();
		FileSource mail = dir().getChild("mail");
		MailStoreSetup.setUp(mail, "mx.localhost");
		FileSource users = dir().getChild("users.txt");
		usersFile = users;
		write(users, "tony , secret , READ|WRITE", "domain: localhost");
		write(dir().getChild("smtp.properties"), "parley.mail.root=" + mail.getPath(), "parley.iam.registry=us.bringardner.parley.net.server.FileUserRegistry\nparley.iam.registry.file=" + users.getPath(),
				"parley.mail.smtp.port=" + port, "parley.mail.smtp.hostname=mx.localhost");
		System.setProperty("parley.mail.smtp.configFile", dir().getChild("smtp.properties").getPath()); // read when the server starts
		MBeanServer mbs = MBeanServerFactory.newMBeanServer();
		launcher = new ServerLauncher("SmtpReload", new LaunchSettings(new Properties()), Arrays.asList("smtp"), new ServerContext(mbs));
		launcher.init();
		launcher.startAll();
		MailQueueMXBean bean = JMX.newMXBeanProxy(mbs, new ObjectName("us.bringardner.parley:type=MailQueue,name=smtp"), MailQueueMXBean.class);

		assertTrue(rcpt(port, "tony@localhost").startsWith("250"));
		// a recipient of another domain is accepted at RCPT whoever the client is and refused at DATA when the
		// client may not relay, so an unknown user is how a local domain is told from one that is not: a local
		// domain refuses the user, any other domain accepts it
		String notLocal = rcpt(port, "nobody@new.example");
		assertTrue(notLocal.startsWith("250"), "not a local domain yet, the server answered: " + notLocal);
		// the refusal is at DATA: a client that may not relay is refused whole for a recipient of another domain
		String refused = data(port, "boss@new.example");
		assertTrue(refused.startsWith("554 5.7.1 Relay access denied"), "not a local domain yet, so no relay: " + refused);
		assertTrue(data(port, "tony@localhost").startsWith("354"), "a local recipient is not refused");

		// the administrator adds the domain, an alias and a DKIM key: all in the user registry
		FileSource key = dir().getChild("new.example.pem");
		TestFiles.writeBytes(key, DkimKeys.toPem(DkimKeys.generate("rsa").getPrivate()).getBytes(StandardCharsets.US_ASCII));
		String keyed = "domain: new.example , dkim.selector=s1|dkim.key=" + key.getPath() + "|primary=true";
		write(users, "tony , secret , READ|WRITE , alias.boss@new.example=true", "domain: localhost", keyed);
		assertTrue(rcpt(port, "nobody@new.example").startsWith("250"), "not before the reload");

		String used = bean.reload();
		assertTrue(used.contains("domains [localhost, new.example]") && used.contains("DKIM keys for [new.example]") && used.contains("shared key new.example"), used);
		assertTrue(rcpt(port, "boss@new.example").startsWith("250"), "the alias of the new domain");
		assertTrue(rcpt(port, "nobody@new.example").startsWith("5"), "a local domain refuses a user it does not have");
		assertTrue(data(port, "boss@new.example").startsWith("354"), "the new domain is local now: DATA is not refused");
		assertTrue(rcpt(port, "tony@localhost").startsWith("250"), "the other domain still");

		// a key that can't be read: an error, and nothing changes
		write(users, "tony , secret , READ|WRITE , alias.boss@new.example=true", "domain: localhost",
				"domain: new.example , dkim.selector=s1|dkim.key=" + dir().getChild("nokey.pem").getPath());
		IOException e = assertThrows(IOException.class, () -> bean.reload());
		assertTrue(e.getMessage().contains("DKIM"), e.getMessage());
		assertTrue(rcpt(port, "boss@new.example").startsWith("250"), "the aliases read before are still used");

		// the domain and its key taken out
		write(users, "tony , secret , READ|WRITE", "domain: localhost");
		used = bean.reload();
		assertTrue(used.contains("domains [localhost]") && used.contains("DKIM keys for []"), used);
		assertTrue(rcpt(port, "nobody@new.example").startsWith("250"), "no longer a local domain");
		assertTrue(data(port, "nobody@new.example").startsWith("554 5.7.1 Relay access denied"), "no longer a local domain: refused at DATA");
		assertTrue(rcpt(port, "tony@localhost").startsWith("250"));
	}
}
