package us.bringardner.parley.mail.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.CookieManager;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Tag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.logging.testing.ErrorsExpected;

/**
 * The whole application in an embedded Tomcat, as a browser uses it: the first administrator,
 * domains, users, the services, mail through SMTP into POP3, the queue's history, the logs and
 * the settings. The mail servers run on free ports with a scratch home.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@ErrorsExpected
@Tag("smoke")
public class WebAppTest {

	private static DevServer server;
	/** The admin's home, on the local file system (the application's default) */
	private static FileSource home;
	private static String base;
	private static final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
	private static final ObjectMapper json = new ObjectMapper();
	private static String csrf = "none";
	private static int smtpPort;
	private static int submissionPort;
	private static int pop3Port;
	private static int imapPort;
	private static int ftpPort;
	private static Path keyStore;
	private static final String KEY_STORE_PASSWORD = "test-only-secret";

	private static JsonNode domainNamed(String name) throws Exception {
		for (JsonNode x : ok("GET", "/domains", null)) {
			if (x.get("domain").asText().equals(name)) {
				return x;
			}
		}
		throw new AssertionError("no domain " + name);
	}

	private static String queueProperties() throws IOException {
		return new String(TestFiles.bytes(home.getChild("mail").getChild(".smtp-queue").getChild("queue.properties")), StandardCharsets.UTF_8);
	}

	private static int freePort() throws IOException {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	/** The FTP service requires TLS by default, so it won't start without a key store; any self-signed one will do here */
	private static Path makeKeyStore() throws Exception {
		Path file = Files.createTempFile("mail-admin-test", ".p12");
		Files.delete(file);
		boolean windows = System.getProperty("os.name").toLowerCase().contains("windows");
		Path keytool = Paths.get(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
		Process p = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048",
				"-validity", "2", "-dname", "CN=mx.a.test", "-storetype", "PKCS12", "-keystore", file.toString(),
				"-storepass", KEY_STORE_PASSWORD, "-keypass", KEY_STORE_PASSWORD)
				.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
		try {
			if (!p.waitFor(60, TimeUnit.SECONDS)) {
				throw new IOException("keytool did not finish");
			}
		} finally {
			p.destroyForcibly();
		}
		if (p.exitValue() != 0 || !Files.isRegularFile(file)) {
			throw new IOException("keytool made no key store, exit " + p.exitValue());
		}
		return file;
	}

	@BeforeAll
	public static void start() throws Exception {
		// as the web application's listener does, before the first FileSource is made
		AdminApp.installLogger();
		home = FileSourceFactory.fileProxyFactory.createTempDirectory("mail-admin-home");
		smtpPort = freePort();
		submissionPort = freePort();
		pop3Port = freePort();
		imapPort = freePort();
		ftpPort = freePort();
		keyStore = makeKeyStore();
		String root = home.getChild("mail").getAbsolutePath().replace('\\', '/');
		// the store's and the queue's own settings, as parley-servers-setup makes them (the queue names
		// no aliases file: the application's own is used, and named when the queue's settings change)
		home.getChild("mail").getChild(".smtp-queue").mkdirs();
		TestFiles.writeBytes(home.getChild("mail").getChild(".parley-store.properties"), "sharing=host\n".getBytes(StandardCharsets.UTF_8));
		TestFiles.writeBytes(home.getChild("mail").getChild(".smtp-queue").getChild("queue.properties"), "# the queue\nhostname=mx.a.test\ndomains=a.test\n".getBytes(StandardCharsets.UTF_8));
		TestFiles.writeBytes(home.getChild("parley-mail.properties"), ("# test settings\n"
				+ "parley.mail.root=" + root + "\n"
				+ "parley.mail.smtp.hostname=mx.a.test\n"
				+ "parley.mail.submission.hostname=mx.a.test\n"
				+ "parley.mail.smtp.relayNetworks=127.0.0.1/32\n"
				+ "parley.mail.smtp.port=" + smtpPort + "\n"
				+ "parley.mail.submission.port=" + submissionPort + "\n"
				+ "parley.mail.imap.port=" + imapPort + "\n"
				+ "parley.mail.pop3.port=" + pop3Port + "\n"
				+ "parley.mail.ftp.port=" + ftpPort + "\n"
				+ "parley.mail.ftp.keyStoreName=" + keyStore.toString().replace('\\', '/') + "\n"
				+ "parley.mail.ftp.keyStorePassword=" + KEY_STORE_PASSWORD + "\n"
				+ "parley.mail.ftp.keyStoreType=PKCS12\n"
				// the services that run (the implicit TLS ones, on their standard ports, would need a key store)
				+ "parley.servers=smtp,submission,imap,pop3,ftp\n"
				+ "parley.mail.admin.autoStart=true\n").getBytes(StandardCharsets.UTF_8));
		System.setProperty(AdminHome.HOME_PROPERTY, home.getAbsolutePath());
		// the settings files in the home (not /etc/parley, which a test machine may have)
		System.setProperty(AdminHome.SETTINGS_PROPERTY, home.getAbsolutePath());
		// a test can't change the environment, so the servers are told the file PARLEY_CONF would have given them
		for (String p : CONFIG_PROPS) {
			System.setProperty(p, home.getChild("parley-mail.properties").getAbsolutePath());
		}
		// a JVM has one URL handler factory: parley-files installs its own when another test of this JVM
		// ran mail servers first (in a real Tomcat, Tomcat's is installed first and parley-files uses
		// java.protocol.handler.pkgs instead); this application doesn't need Tomcat's (war: URLs)
		org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.disable();
		server = new DevServer(0, "/admin", DevServer.webappDirectory(), home.getChild("tomcat"));
		server.start();
		base = "http://localhost:" + server.getPort() + "/admin/";
	}

	@AfterAll
	public static void stop() throws Exception {
		if (server != null) {
			server.stop();
		}
		if (keyStore != null) {
			Files.deleteIfExists(keyStore);
		}
		System.clearProperty(AdminHome.HOME_PROPERTY);
		System.clearProperty(AdminHome.SETTINGS_PROPERTY);
		for (String p : CONFIG_PROPS) {
			System.clearProperty(p);
		}
		us.bringardner.parley.core.BaseObject.clearSettings();
	}

	private static final String[] CONFIG_PROPS = { "parley.mail.smtp.configFile", "parley.mail.submission.configFile", "parley.mail.imap.configFile",
			"parley.mail.pop3.configFile", us.bringardner.parley.mail.admin.server.FtpProviders.CONFIG_PROP };

	private static HttpResponse<String> call(String method, String path, Object body) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "api" + path)).header("X-CSRF-Token", csrf);
		if (body != null) {
			b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
		} else {
			b.method(method, HttpRequest.BodyPublishers.noBody());
		}
		return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static JsonNode ok(String method, String path, Object body) throws Exception {
		HttpResponse<String> r = call(method, path, body);
		assertTrue(r.statusCode() / 100 == 2, method + " " + path + ": " + r.statusCode() + " " + r.body());
		return r.body().isEmpty() ? null : json.readTree(r.body());
	}

	private static void waitFor(BooleanSupplier test, String what) throws InterruptedException {
		long end = System.currentTimeMillis() + 20000;
		while (!test.getAsBoolean()) {
			if (System.currentTimeMillis() > end) {
				throw new AssertionError("Timed out waiting for " + what);
			}
			Thread.sleep(100);
		}
	}

	@Test
	@Order(1)
	public void pagesAndSecurity() throws Exception {
		HttpResponse<String> page = http.send(HttpRequest.newBuilder(URI.create(base)).build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("js/app.js"));
		assertTrue(page.headers().firstValue("Content-Security-Policy").isPresent());
		HttpResponse<String> logo = http.send(HttpRequest.newBuilder(URI.create(base + "brand/margot-smtp.svg")).build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(200, logo.statusCode());
		assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "brand/secret.txt")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

		assertEquals(401, call("GET", "/status", null).statusCode(), "not logged in");
		JsonNode s = ok("GET", "/session", null);
		assertTrue(s.get("setupRequired").asBoolean(), "no administrator yet");
		assertFalse(s.get("authenticated").asBoolean());
	}

	@Test
	@Order(2)
	public void setupAndLogin() throws Exception {
		HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "api/setup")).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"user\":\"admin@a.test\",\"password\":\"adminpass1\"}")).build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(403, r.statusCode(), "no CSRF header");
		assertEquals(400, call("POST", "/setup", Map.of("user", "admin@new.test", "password", "short")).statusCode());
		assertFalse(ok("GET", "/session", null).get("domains").toString().contains("new.test"), "a failed setup adds no domain");
		JsonNode s = ok("POST", "/setup", Map.of("user", "admin@a.test", "password", "adminpass1"));
		assertTrue(s.get("authenticated").asBoolean());
		csrf = s.get("csrf").asText();
		assertEquals(409, call("POST", "/setup", Map.of("user", "x", "password", "adminpass2")).statusCode(), "only once");

		ok("POST", "/logout", null);
		csrf = "none";
		assertEquals(401, call("POST", "/login", Map.of("user", "admin@a.test", "password", "wrong-one")).statusCode());
		s = ok("POST", "/login", Map.of("user", "admin@a.test", "password", "adminpass1"));
		csrf = s.get("csrf").asText();
		String good = csrf;
		csrf = "forged";
		assertEquals(403, call("POST", "/services/all/stop", null).statusCode(), "wrong CSRF token");
		csrf = good;
	}

	@Test
	@Order(3)
	public void servicesStarted() throws Exception {
		JsonNode st = ok("GET", "/status", null);
		for (JsonNode svc : st.get("services")) {
			String id = svc.get("id").asText();
			boolean enabled = svc.get("enabled").asBoolean();
			assertEquals(enabled ? "RUNNING" : "OFF", svc.get("state").asText(), id + ": " + svc);
		}
		boolean ftp = false;
		for (JsonNode svc : st.get("services")) {
			if (svc.get("id").asText().equals("ftp")) {
				ftp = true;
				assertEquals("RUNNING", svc.get("state").asText(), "FTP is a service of the suite: " + svc);
				assertEquals(ftpPort, svc.get("port").asInt());
			}
		}
		assertTrue(ftp, "the services include ftp");
		assertTrue(st.get("queue").get("running").asBoolean());
		assertTrue(st.get("local").asBoolean(), "the servers run in the application");
		try (Socket client = new Socket("localhost", pop3Port)) {
			new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII)).readLine(); // +OK
			JsonNode conns = ok("GET", "/services/pop3/connections", null);
			assertEquals(1, conns.size(), conns.toString());
			assertTrue(conns.get(0).get("user").isNull(), "not logged in");
		}
		assertEquals(home.getCanonicalPath(), st.get("settingsDirectory").asText());
		assertEquals(home.getChild("mail").getChild(".smtp-history").getAbsolutePath(), st.get("historyDirectory").asText(), "from the SMTP queue's bean");
		// the servers are parley-net's, with their JMX beans
		javax.management.MBeanServer mbs = java.lang.management.ManagementFactory.getPlatformMBeanServer();
		assertEquals("RUNNING", mbs.getAttribute(new javax.management.ObjectName("us.bringardner.parley:type=Server,name=pop3"), "State"));
		assertTrue(mbs.isRegistered(new javax.management.ObjectName("us.bringardner.parley:type=MailQueue,name=smtp")));

		// turned off and on: parley.servers is what changes
		JsonNode imap = service(ok("POST", "/services/imap/off", null), "imap");
		assertFalse(imap.get("enabled").asBoolean(), imap.toString());
		assertEquals("OFF", imap.get("state").asText(), imap.toString());
		assertTrue(TestFiles.read(home.getChild("parley-mail.properties")).contains("parley.servers=smtp,submission,pop3,ftp\n"));
		assertEquals(409, call("POST", "/services/imap/start", null).statusCode(), "off: it can't be started");
		imap = service(ok("POST", "/services/imap/on", null), "imap");
		assertTrue(imap.get("enabled").asBoolean());
		assertEquals("RUNNING", imap.get("state").asText(), imap.toString());
		assertTrue(TestFiles.read(home.getChild("parley-mail.properties")).contains("parley.servers=smtp,submission,imap,pop3,ftp\n"),
				"back in the services' order");
		// on, but with no key store it can't run
		assertTrue(call("POST", "/services/pop3s/on", null).statusCode() >= 400);
		JsonNode pop3s = service(ok("GET", "/services", null), "pop3s");
		assertTrue(pop3s.get("enabled").asBoolean());
		assertEquals("FAILED", pop3s.get("state").asText(), pop3s.toString());
		assertTrue(pop3s.get("error").asText().contains("key store"), pop3s.toString());
		assertEquals(995, pop3s.get("port").asInt(), "its standard port");
		pop3s = service(ok("POST", "/services/pop3s/off", null), "pop3s");
		assertFalse(pop3s.get("enabled").asBoolean());
		assertTrue(TestFiles.read(home.getChild("parley-mail.properties")).contains("parley.servers=smtp,submission,imap,pop3,ftp\n"));
		for (JsonNode svc : ok("GET", "/services", null)) {
			assertFalse(svc.get("restartNeeded").asBoolean(), "changing parley.servers needs no restart: " + svc);
		}
	}

	private static JsonNode service(JsonNode services, String id) {
		for (JsonNode s : services) {
			if (s.get("id").asText().equals(id)) {
				return s;
			}
		}
		throw new AssertionError("no service " + id + " in " + services);
	}

	@Test
	@Order(4)
	public void domainsUsersAndMail() throws Exception {
		JsonNode domains = ok("POST", "/domains", Map.of("domain", "B.test"));
		assertEquals(2, domains.size());
		assertEquals(400, call("POST", "/domains", Map.of("domain", "not a domain")).statusCode());
		JsonNode b = ok("POST", "/domains/b.test/dkim", Map.of("selector", "sel1", "type", "rsa"));
		assertEquals("sel1", b.get("dkim").get("selector").asText());
		boolean dkimRecord = false;
		for (JsonNode r : b.get("dns")) {
			dkimRecord |= r.get("name").asText().equals("sel1._domainkey.b.test.") && r.get("value").asText().startsWith("v=DKIM1; k=rsa; p=");
		}
		assertTrue(dkimRecord, b.toString());

		// the spam filter: the global choice, and a domain's own over it
		JsonNode spam = b.get("spam");
		assertEquals("default", spam.get("override").asText());
		assertEquals("off", spam.get("effective").asText(), "checking is off until it is turned on");
		String filterIds = spam.get("filters").toString();
		assertTrue(filterIds.contains("\"rspamd\"") && filterIds.contains("\"spamassassin\""), filterIds);
		boolean spamGroup = false;
		for (JsonNode g : ok("GET", "/settings", null).get("groups")) {
			if (g.get("id").asText().equals("smtp")) {
				// the spam settings are the SMTP server's own, and each provider's show while it is the one chosen
				String keys = g.toString();
				assertTrue(keys.contains("parley.mail.smtp.spam.provider") && keys.contains("parley.mail.smtp.spam.rspamd.url")
						&& keys.contains("parley.mail.smtp.spam.spamassassin.port"), keys);
				for (JsonNode d : g.get("settings")) {
					if (d.get("key").asText().equals("parley.mail.smtp.spam.rspamd.url")) {
						spamGroup = true;
						assertEquals("parley.mail.smtp.spam.provider", d.get("showWhenKey").asText());
						assertEquals("rspamd", d.get("showWhenValue").asText());
					}
					if (d.get("key").asText().equals("parley.mail.smtp.spam.provider")) {
						assertEquals("none", d.get("options").get(0).asText(), "none first");
						assertTrue(d.get("options").toString().contains("spamassassin"), d.toString());
						assertEquals(d.get("options").size(), d.get("optionLabels").size());
						assertEquals(d.get("options").size(), d.get("optionDescriptions").size());
					}
					if (d.get("key").asText().equals("parley.mail.smtp.spam.rejectScore")) {
						assertEquals("parley.mail.smtp.spam.provider", d.get("hideWhenKey").asText());
						assertEquals("none", d.get("hideWhenValue").asText(), "scores mean nothing without a provider");
					}
					assertFalse(d.get("key").asText().startsWith("parley.mail.submission.spam"), "only the smtp server has them");
				}
			}
		}
		assertTrue(spamGroup, "a provider's settings are on the SMTP tab");
		JsonNode providers = ok("GET", "/spam/providers", null).get("providers");
		assertEquals(3, providers.size(), providers.toString());
		assertTrue(providers.toString().contains("\"LEARN\"") && providers.toString().contains("\"controllerUrl\""), providers.toString());
		int gone;
		try (java.net.ServerSocket ss = new java.net.ServerSocket(0)) {
			gone = ss.getLocalPort();
		}
		JsonNode t = ok("POST", "/spam/test", Map.of("provider", "rspamd", "settings", Map.of("url", "http://127.0.0.1:" + gone)));
		assertFalse(t.get("available").asBoolean(), t.toString());
		assertTrue(t.get("message").asText().contains("127.0.0.1:" + gone), t.toString());
		com.sun.net.httpserver.HttpServer ping = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		ping.createContext("/ping", ex -> {
			ex.getResponseHeaders().add("Server", "rspamd/9.9.9");
			ex.sendResponseHeaders(200, 0);
			ex.getResponseBody().write("pong".getBytes());
			ex.close();
		});
		ping.start();
		try {
			t = ok("POST", "/spam/test", Map.of("provider", "rspamd", "settings", Map.of("url", "http://127.0.0.1:" + ping.getAddress().getPort())));
			assertTrue(t.get("available").asBoolean(), t.toString());
			assertEquals("9.9.9", t.get("version").asText());
		} finally {
			ping.stop(0);
		}
		assertEquals(400, call("POST", "/spam/test", Map.of("provider", "nosuch")).statusCode());
		ok("PUT", "/settings", Map.of("changes", Map.of("parley.mail.smtp.spam.enabled", "true", "parley.mail.smtp.spam.provider", "rspamd")));
		assertEquals("rspamd", domainNamed("b.test").get("spam").get("effective").asText(), "the global choice applies to the domain");
		JsonNode own = ok("POST", "/domains/b.test/spam", Map.of("filter", "off"));
		assertEquals("off", own.get("spam").get("override").asText());
		assertEquals("off", own.get("spam").get("effective").asText());
		assertEquals("rspamd", domainNamed("a.test").get("spam").get("effective").asText(), "other domains keep the global choice");
		assertTrue(queueProperties().contains("spam.domains=b.test:off"), queueProperties());
		own = ok("POST", "/domains/b.test/spam", Map.of("filter", "SpamAssassin"));
		assertEquals("spamassassin", own.get("spam").get("effective").asText());
		assertEquals(400, call("POST", "/domains/b.test/spam", Map.of("filter", "bogus")).statusCode());
		assertEquals(400, call("POST", "/domains/nowhere.test/spam", Map.of("filter", "off")).statusCode());
		own = ok("POST", "/domains/b.test/spam", Map.of("filter", "default"));
		assertEquals("default", own.get("spam").get("override").asText());
		assertFalse(queueProperties().contains("b.test:off") || queueProperties().contains("b.test:spamassassin"), "the override is gone: " + queueProperties());
		// off for everyone but one domain
		ok("PUT", "/settings", Map.of("changes", Map.of("parley.mail.smtp.spam.enabled", "false")));
		assertEquals("off", domainNamed("b.test").get("spam").get("effective").asText());
		ok("POST", "/domains/b.test/spam", Map.of("filter", "rspamd"));
		assertEquals("rspamd", domainNamed("b.test").get("spam").get("effective").asText(), "on for a domain though off globally");
		ok("POST", "/domains/b.test/spam", Map.of("filter", "default"));
		ok("PUT", "/settings", Map.of("changes", Map.of("parley.mail.smtp.spam.provider", "none")));
		// A4.1: the key file gets the permissions any new file of the process gets (the servers may be another user of its group)
		FileSource keys = home.getChild("mail").getChild(".smtp-queue").getChild("dkim"); // the queue's own folder, where the servers read keys
		FileSource key = keys.getChild("b.test-sel1.pem");
		assertTrue(key.isFile());
		if (!FileSourceFactory.isWindows()) {
			FileSource fresh = keys.getChild("fresh.txt");
			TestFiles.writeBytes(fresh, new byte[0]);
			assertEquals(TestFiles.perms(fresh), TestFiles.perms(key));
			fresh.delete();
		}

		ok("POST", "/users", Map.of("name", "tony@b.test", "password", "tonypass1", "permissions", java.util.List.of("READ", "WRITE")));
		assertEquals(400, call("POST", "/users", Map.of("name", "x@c.test", "password", "xxxxxxxx1")).statusCode(), "not a local domain");
		ok("PUT", "/aliases/sales@b.test", Map.of("members", java.util.List.of("tony")));
		// the Users page asks for a page at a time: of a domain, a search, from an offset
		JsonNode page = ok("GET", "/users?domain=b.test&limit=10", null);
		assertEquals(1, page.get("total").asInt(), page.toString());
		assertEquals("tony@b.test", page.get("users").get(0).get("name").asText());
		JsonNode every = ok("GET", "/users?domain=*&q=TONY&limit=1&offset=0", null);
		assertEquals(1, every.get("users").size());
		assertTrue(every.get("total").asInt() >= 1);
		assertEquals(0, ok("GET", "/users?domain=b.test&q=nobody&limit=10", null).get("total").asInt());
		JsonNode past = ok("GET", "/users?domain=b.test&limit=10&offset=50", null);
		assertEquals(0, past.get("users").size(), "an offset past the end gives no users");
		assertTrue(ok("GET", "/users", null).isArray(), "without limit: every user, as before");
		assertTrue(page.get("editable").asBoolean(), "the users file's registry can change users");
		assertTrue(page.get("users").get(0).get("enabled").asBoolean(), "a user is added turned on");

		// the Active checkbox: turned off, a user is kept but can't log in; turned on again, it can
		ok("PUT", "/users/tony@b.test", Map.of("active", false));
		assertFalse(ok("GET", "/users?domain=b.test&limit=10", null).get("users").get(0).get("enabled").asBoolean());
		ok("PUT", "/users/Tony@B.test", Map.of("active", true));
		assertTrue(ok("GET", "/users?domain=b.test&limit=10", null).get("users").get(0).get("enabled").asBoolean(), "a name in any case");
		assertEquals(400, call("PUT", "/users/admin@a.test", Map.of("active", false)).statusCode(), "you can't turn yourself off");
		assertEquals(400, call("PUT", "/users/tony@b.test", Map.of("active", "no")).statusCode(), "active is true or false");

		// domains, DKIM and aliases are used at once: no service needs a restart for them (the SMTP server's own spam
		// settings, changed above, are read when it starts)
		for (JsonNode s : ok("GET", "/services", null)) {
			if (s.get("id").asText().equals("smtp")) {
				assertTrue(s.get("restartNeeded").asBoolean(), "its spam settings changed: " + s);
			} else {
				assertFalse(s.get("restartNeeded").asBoolean(), s.toString());
			}
		}
		// a queue setting the reload doesn't apply still needs one
		ok("PUT", "/settings", Map.of("changes", Map.of("queue.workers", "3")));
		boolean restart = false;
		for (JsonNode s : ok("GET", "/services", null)) {
			if (s.get("id").asText().equals("smtp")) {
				restart = s.get("restartNeeded").asBoolean();
			}
			if (s.get("id").asText().equals("pop3")) {
				assertFalse(s.get("restartNeeded").asBoolean(), "POP3 isn't affected");
			}
		}
		assertTrue(restart);
		ok("POST", "/services/all/restart-changed", null);
		for (JsonNode s : ok("GET", "/services", null)) {
			assertFalse(s.get("restartNeeded").asBoolean(), s.toString());
		}
		// mail to the alias of the new domain, through SMTP, reaches tony@b.test's maildrop
		smtp(smtpPort, "x@far.test", "sales@b.test", "Subject: hello\r\n\r\nHi Tony\r\n");
		waitFor(() -> {
			try {
				JsonNode h = ok("GET", "/history?q=tony%40b.test&type=DELIVERED", null);
				return h.size() > 0;
			} catch (Exception e) {
				return false;
			}
		}, "the delivery in the history");
		JsonNode hist = ok("GET", "/history?type=DELIVERED,EXPANDED,QUEUED,COMPLETED", null);
		String id = null;
		for (JsonNode e : hist) {
			if (e.get("type").asText().equals("DELIVERED")) {
				id = e.get("id").asText();
				assertEquals("delivered to tony@b.test", e.get("result").asText());
			}
		}
		assertNotNull(id);
		JsonNode timeline = ok("GET", "/history/" + id, null);
		assertEquals("QUEUED", timeline.get(0).get("type").asText());
		assertEquals("COMPLETED", timeline.get(timeline.size() - 1).get("type").asText());
		// the History page: one row per message, its latest event, by the viewer's day
		int rows = 0;
		for (JsonNode e : ok("GET", "/history?latest=true&tz=Pacific%2FKiritimati&from="
				+ java.time.LocalDate.now(java.time.ZoneId.of("Pacific/Kiritimati")), null)) {
			if (e.get("id").asText().equals(id)) {
				rows++;
				assertEquals("COMPLETED", e.get("type").asText());
			}
		}
		assertEquals(1, rows);
		assertTrue(home.getChild("mail").getChild("b.test").getChild("tony").isDirectory());

		assertEquals(1, pop3Count("tony@b.test", "tonypass1"));
		JsonNode usage = ok("GET", "/users/" + URLEncoder.encode("tony@b.test", StandardCharsets.UTF_8) + "/usage", null);
		assertTrue(usage.get("exists").asBoolean());
		assertTrue(usage.get("bytes").asLong() > 0);

		// and a domain added to the running servers is received at once (no restart)
		ok("POST", "/domains", Map.of("domain", "d.test"));
		ok("PUT", "/aliases/info@d.test", Map.of("members", java.util.List.of("tony@b.test")));
		smtp(smtpPort, "x@far.test", "info@d.test", "Subject: first\r\n\r\nTo d.test\r\n");
		waitFor(() -> {
			try {
				return pop3Count("tony@b.test", "tonypass1") == 2;
			} catch (Exception e) {
				return false;
			}
		}, "the mail to the new domain's alias delivered");

		// the primary domain's key is the shared one: a domain without its own signs with it
		JsonNode d = null;
		for (JsonNode x : ok("GET", "/domains", null)) {
			if (x.get("domain").asText().equals("d.test")) {
				d = x;
			}
		}
		assertNull(d.get("dkim"), "no key yet: the primary domain has none");
		ok("POST", "/domains/a.test/dkim", Map.of("selector", "prim", "type", "rsa"));
		String queue = new String(TestFiles.bytes(home.getChild("mail").getChild(".smtp-queue").getChild("queue.properties")), StandardCharsets.UTF_8);
		assertFalse(queue.contains("dkim.shared"), "the shared key is the primary domain's, in the user registry: " + queue);
		for (JsonNode x : ok("GET", "/domains", null)) {
			String name = x.get("domain").asText();
			JsonNode k = x.get("dkim");
			if (name.equals("d.test")) {
				assertEquals("prim", k.get("selector").asText());
				assertFalse(k.get("own").asBoolean());
				assertEquals("a.test", k.get("domain").asText());
				boolean record = false;
				for (JsonNode r : x.get("dns")) {
					record |= r.get("name").asText().equals("prim._domainkey.d.test.") && r.get("value").asText().startsWith("v=DKIM1");
				}
				assertTrue(record, x.toString());
			} else if (name.equals("b.test")) {
				assertTrue(k.get("own").asBoolean(), "b.test keeps its own key");
				assertEquals("sel1", k.get("selector").asText());
			} else if (name.equals("a.test")) {
				assertTrue(k.get("own").asBoolean() && k.get("shared").asBoolean(), x.toString());
			}
		}
		for (JsonNode s : ok("GET", "/services", null)) {
			assertFalse(s.get("restartNeeded").asBoolean(), s.toString());
		}
		for (JsonNode s : ok("GET", "/services", null)) {
			assertFalse(s.get("restartNeeded").asBoolean(), s.toString());
		}
	}

	@Test
	@Order(5)
	public void queueActions() throws Exception {
		// to a smart host that refuses connections, with a retry schedule far away: it stays in the queue
		ok("PUT", "/settings", Map.of("changes", Map.of("queue.retry", "10h", "queue.smartHost", "127.0.0.1", "queue.smartHost.port",
				Integer.toString(freePort()), "queue.smartHost.tls", "none")));
		ok("POST", "/services/all/restart-changed", null);
		smtp(smtpPort, "admin@a.test", "someone@remote.invalid", "Subject: stuck\r\n\r\nbody\r\n");
		waitFor(() -> {
			try {
				return ok("GET", "/queue", null).get("entries").size() == 1;
			} catch (Exception e) {
				return false;
			}
		}, "the message in the queue");
		JsonNode e = ok("GET", "/queue", null).get("entries").get(0);
		String id = e.get("id").asText();
		HttpResponse<String> message = call("GET", "/queue/" + id + "/message", null);
		assertTrue(message.body().contains("Subject: stuck"), message.body());
		waitFor(() -> {
			try {
				JsonNode q = ok("GET", "/queue", null).get("entries");
				return q.size() == 1 && q.get(0).get("recipients").get(0).get("attempts").asInt() > 0;
			} catch (Exception ex) {
				return false;
			}
		}, "the first attempt");
		ok("POST", "/queue/" + id + "/retry", null);
		// the retry may be under way: then delete says 409 until it's done
		waitFor(() -> {
			try {
				return call("DELETE", "/queue/" + id, null).statusCode() == 200;
			} catch (Exception ex) {
				return false;
			}
		}, "the delete");
		assertEquals(0, ok("GET", "/queue", null).get("entries").size());
		waitFor(() -> {
			try {
				return ok("GET", "/history?type=DELETED", null).size() == 1;
			} catch (Exception ex) {
				return false;
			}
		}, "DELETED in the history");
		assertEquals(404, call("DELETE", "/queue/" + id, null).statusCode());
	}

	@Test
	@Order(6)
	public void logsAndLevels() throws Exception {
		JsonNode logs = ok("GET", "/logs?source=ADMIN", null);
		assertTrue(logs.get("entries").size() > 0, "the admin application's entries");
		boolean smtpSeen = false;
		for (JsonNode e : ok("GET", "/logs?source=SMTP", null).get("entries")) {
			smtpSeen = true;
			assertEquals("SMTP", e.get("source").asText());
		}
		assertTrue(smtpSeen, "the SMTP server's entries (Parley loggers)");
		ok("PUT", "/logs/levels", Map.of("source", "POP3", "level", "DEBUG"));
		assertEquals("DEBUG", ok("GET", "/logs/levels", null).get("POP3").asText());
		pop3Count("tony@b.test", "tonypass1");
		long debug = 0;
		for (JsonNode e : ok("GET", "/logs?source=POP3&level=DEBUG", null).get("entries")) {
			if (e.get("level").asText().equals("DEBUG")) {
				debug++;
			}
		}
		assertTrue(debug > 0, "POP3 logs at DEBUG now");
		HttpResponse<String> file = call("GET", "/logs/download", null);
		assertEquals(200, file.statusCode());
		assertTrue(file.body().contains("Parley mail admin starting"));

		// the log files: this application's, and only those
		JsonNode files = ok("GET", "/logs/files", null);
		assertTrue(files.size() > 0);
		String path = files.get(0).get("path").asText();
		assertTrue(path.endsWith("parley-mail.log"), path);
		HttpResponse<String> tail = call("GET", "/logs/files/read?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8), null);
		assertEquals(200, tail.statusCode());
		assertTrue(tail.body().contains("INFO"), tail.body());
		assertEquals(404, call("GET", "/logs/files/read?path=" + URLEncoder.encode(home.getChild("users.txt").getPath(), StandardCharsets.UTF_8), null).statusCode(),
				"no other files");
	}

	@Test
	@Order(7)
	public void storeQueueAndEachServersSettings() throws Exception {
		JsonNode s = ok("GET", "/settings", null);
		JsonNode store = null, queue = null, smtp = null;
		for (JsonNode g : s.get("groups")) {
			String id = g.get("id").asText();
			if (id.equals("store")) {
				store = g;
			} else if (id.equals("queue")) {
				queue = g;
			} else if (id.equals("smtp")) {
				smtp = g;
			}
		}
		assertNotNull(store);
		assertNotNull(queue);
		assertEquals("store", store.get("asset").asText());
		assertTrue(s.get("assets").get("store").get("exists").asBoolean());
		assertEquals(home.getChild("mail").getChild(".smtp-queue").getChild("queue.properties").getAbsolutePath().replace('\\', '/'), s.get("assets").get("queue").get("path").asText());
		assertEquals(java.util.List.of("smtp", "submission", "submissions"), smtp.get("servers").findValuesAsText("id"));
		boolean submissionTls = false;
		for (JsonNode x : smtp.get("settings")) {
			submissionTls |= x.get("key").asText().equals("parley.mail.submission.requireTls") && x.get("server").asText().equals("submission");
		}
		assertTrue(submissionTls, "each server's own settings");
		for (JsonNode x : store.get("settings")) {
			if (x.get("key").asText().equals("store.sharing")) {
				assertEquals("host", x.get("value").asText());
				assertEquals("sharing", x.get("name").asText());
			}
		}
		// queueActions put the queue's settings in its own file
		String q = TestFiles.read(home.getChild("mail").getChild(".smtp-queue").getChild("queue.properties"));
		assertTrue(q.contains("retry=10h"), q);
		assertTrue(q.startsWith("# the queue\n"), "the file's comments are kept");
		for (String f : new String[] { "parley-mail.properties", "parley-smtp.properties" }) {
			FileSource file = home.getChild(f);
			assertFalse(file.exists() && TestFiles.read(file).contains("retry"), f);
		}
		// the Domains page and the Aliases page changed it too
		assertFalse(q.contains("domains="), "the domains are the user registry's, not the queue's settings (a.test was made into one when the application started): " + q);
		assertNotNull(domainNamed("a.test"));
		assertNotNull(domainNamed("b.test"));
		assertFalse(q.contains("dkim.keys") || q.contains("aliases="), "the keys and aliases are the user registry's, not the queue's settings: " + q);
		assertEquals("sel1", domainNamed("b.test").get("dkim").get("selector").asText());

		// the host name is the relay's, which the submission servers share; the SMTP servers need a restart, IMAP doesn't
		JsonNode r = ok("PUT", "/settings", Map.of("changes", Map.of("parley.mail.smtp.hostname", "mx2.a.test")));
		assertTrue(r.get("restartNeeded").toString().contains("submission"), r.toString());
		assertFalse(r.get("restartNeeded").toString().contains("imap"), r.toString());
		assertFalse(TestFiles.read(home.getChild("mail").getChild(".smtp-queue").getChild("queue.properties")).contains("hostname=mx2.a.test"));
		assertEquals("mx2.a.test", ok("GET", "/status", null).get("hostname").asText());
		ok("POST", "/services/all/restart-changed", null);

		// a submission server's own setting: only it needs a restart
		r = ok("PUT", "/settings", Map.of("changes", Map.of("parley.mail.submission.maxRecipients", "50")));
		assertEquals("[\"submission\"]", r.get("restartNeeded").toString());
		ok("POST", "/services/all/restart-changed", null);
		for (JsonNode svc : ok("GET", "/services", null)) {
			assertFalse(svc.get("restartNeeded").asBoolean(), svc.toString());
			if (svc.get("enabled").asBoolean()) {
				assertEquals("RUNNING", svc.get("state").asText(), svc.toString());
			}
		}
	}

	@Test
	@Order(8)
	public void settingsPage() throws Exception {
		JsonNode s = ok("GET", "/settings", null);
		assertTrue(s.get("groups").size() > 5);
		assertEquals("[\"parley-mail.properties\",\"parley-smtp.properties\",\"parley-imap.properties\",\"parley-pop3.properties\",\"parley-mail-ftp.properties\",\"parley-mqtt.properties\"]", s.get("files").toString());
		HttpResponse<String> bad = call("PUT", "/settings", Map.of("changes", Map.of("parley.mail.pop3.port", "abc")));
		assertEquals(400, bad.statusCode());
		ok("PUT", "/settings", Map.of("changes", Map.of("parley.mail.tls.keyStorePassword", "s3cret")));
		String text = ok("GET", "/settings", null).toString();
		assertFalse(text.contains("s3cret"), "secrets aren't sent to the browser");
		ok("POST", "/queue/flush", null);
		ok("POST", "/services/pop3/stop", null);
		for (JsonNode svc : ok("GET", "/services", null)) {
			if (svc.get("id").asText().equals("pop3")) {
				assertEquals("STOPPED", svc.get("state").asText());
			}
		}
		ok("POST", "/services/all/stop", null);
		assertEquals(409, call("POST", "/queue/flush", null).statusCode(), "no queue without SMTP");
	}

	// ------------------------------------------------------------------ tiny clients

	private static String line(BufferedReader in) throws IOException {
		String l = in.readLine();
		if (l == null) {
			throw new IOException("closed");
		}
		return l;
	}

	/** Read a reply (multi-line ones too); fail unless it starts with the code's first digit. */
	private static String reply(BufferedReader in, char ok) throws IOException {
		String l;
		do {
			l = line(in);
		} while (l.length() > 3 && l.charAt(3) == '-');
		if (l.charAt(0) != ok) {
			throw new IOException("Unexpected reply: " + l);
		}
		return l;
	}

	private static void smtp(int port, String from, String to, String message) throws IOException {
		try (Socket s = new Socket("localhost", port)) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			OutputStream out = s.getOutputStream();
			reply(in, '2');
			send(out, "EHLO client.test");
			reply(in, '2');
			send(out, "MAIL FROM:<" + from + ">");
			reply(in, '2');
			send(out, "RCPT TO:<" + to + ">");
			reply(in, '2');
			send(out, "DATA");
			reply(in, '3');
			out.write((message + ".\r\n").getBytes(StandardCharsets.UTF_8));
			reply(in, '2');
			send(out, "QUIT");
		}
	}

	private static void send(OutputStream out, String cmd) throws IOException {
		out.write((cmd + "\r\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	/** Log in with POP3 and return the number of messages (STAT). */
	private static int pop3Count(String user, String password) throws IOException {
		try (Socket s = new Socket("localhost", pop3Port)) {
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			OutputStream out = s.getOutputStream();
			expectOk(line(in));
			send(out, "USER " + user);
			expectOk(line(in));
			send(out, "PASS " + password);
			expectOk(line(in));
			send(out, "STAT");
			String stat = line(in);
			expectOk(stat);
			send(out, "QUIT");
			return Integer.parseInt(stat.split(" ")[1]);
		}
	}

	private static void expectOk(String l) throws IOException {
		if (!l.startsWith("+OK")) {
			throw new IOException("POP3: " + l);
		}
	}

	/** A call as another browser: its own cookies (session) and CSRF token. */
	private static HttpResponse<String> callAs(HttpClient client, String token, String method, String path, Object body) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "api" + path)).header("X-CSRF-Token", token);
		if (body != null) {
			b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
		} else {
			b.method(method, HttpRequest.BodyPublishers.noBody());
		}
		return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	@Order(8)
	public void everyServerAndTheModules() throws Exception {
		// the generic list: every server the launcher runs, here the mail suite's listeners
		JsonNode servers = ok("GET", "/servers", null);
		java.util.Set<String> ids = new java.util.TreeSet<>();
		for (JsonNode s : servers) {
			ids.add(s.get("id").asText());
			assertTrue(s.get("mail").asBoolean(), s.toString());
			assertEquals("this application", s.get("where").asText());
		}
		assertTrue(ids.containsAll(List.of("smtp", "imap", "pop3")), ids.toString());
		JsonNode smtp = null;
		for (JsonNode s : servers) {
			if (s.get("id").asText().equals("smtp")) {
				smtp = s;
			}
		}
		assertEquals("RUNNING", smtp.get("state").asText());
		assertEquals("[\"MailQueue\"]", smtp.get("types").toString(), "the queue's bean, for the Queue page");
		JsonNode modules = ok("GET", "/modules", null);
		assertEquals("[\"queue\"]", modules.get("modules").toString(), "no DNS server runs here");
		assertEquals(400, call("POST", "/servers/smtp/dance", Map.of()).statusCode());
		assertEquals(409, call("POST", "/servers/nothing/start", Map.of()).statusCode());
		assertEquals(200, call("GET", "/servers/pop3/connections", null).statusCode());
	}

	@Test
	@Order(9)
	public void domainAdministrators() throws Exception {
		// the first administrator's domain is the primary one, recorded in the settings
		JsonNode s = ok("GET", "/session", null);
		assertTrue(s.get("primary").asBoolean(), s.toString());
		assertEquals("a.test", s.get("adminDomain").asText());
		boolean recorded = false;
		for (JsonNode g : ok("GET", "/settings", null).get("groups")) {
			for (JsonNode d : g.get("settings")) {
				if (d.get("key").asText().equals("parley.mail.admin.primaryDomain")) {
					assertEquals("a.test", d.get("value").asText());
					recorded = true;
				}
			}
		}
		assertTrue(recorded, "the primary domain is a setting");

		ok("POST", "/domains", Map.of("domain", "c.test"));
		ok("POST", "/users", Map.of("name", "boss@c.test", "password", "bosspass12", "permissions", List.of("READ", "WRITE", "ADMIN")));
		ok("POST", "/users", Map.of("name", "nodomain", "password", "nodomain12", "permissions", List.of("READ", "WRITE", "ADMIN")));
		ok("PUT", "/aliases/" + "sales@c.test", Map.of("members", List.of("boss@c.test")));

		HttpClient other = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
		// an administrator with no domain administers nothing
		assertEquals(401, callAs(other, "none", "POST", "/login", Map.of("user", "nodomain", "password", "nodomain12")).statusCode());
		// the users file's registry checks the password and the admin permission, as soon as a user is added
		ok("POST", "/users", Map.of("name", "mailer@c.test", "password", "mailerpass1", "permissions", List.of("READ", "WRITE")));
		assertEquals(401, callAs(other, "none", "POST", "/login", Map.of("user", "mailer@c.test", "password", "mailerpass1")).statusCode(),
				"a mail user without admin");
		ok("DELETE", "/users/mailer@c.test", null);

		HttpResponse<String> r = callAs(other, "none", "POST", "/login", Map.of("user", "boss@c.test", "password", "bosspass12"));
		assertEquals(200, r.statusCode(), r.body());
		s = json.readTree(r.body());
		String token = s.get("csrf").asText();
		assertFalse(s.get("primary").asBoolean());
		assertEquals("c.test", s.get("adminDomain").asText());
		assertEquals("[\"c.test\"]", s.get("domains").toString(), "only its domain");

		// its domain's users, aliases and domain only
		JsonNode users = json.readTree(callAs(other, token, "GET", "/users", null).body());
		for (JsonNode u : users) {
			assertEquals("c.test", u.get("domain").asText(), users.toString());
		}
		JsonNode paged = json.readTree(callAs(other, token, "GET", "/users?domain=*&limit=100", null).body());
		for (JsonNode u : paged.get("users")) {
			assertEquals("c.test", u.get("domain").asText(), paged.toString());
		}
		assertEquals(users.size(), paged.get("total").asInt(), "a page too has only its domain's users");
		JsonNode aliases = json.readTree(callAs(other, token, "GET", "/aliases", null).body()).get("aliases");
		assertEquals(1, aliases.size(), aliases.toString());
		JsonNode domains = json.readTree(callAs(other, token, "GET", "/domains", null).body());
		assertEquals(1, domains.size(), domains.toString());

		// it manages users of its domain, and may make them administrators of it
		assertEquals(200, callAs(other, token, "POST", "/users", Map.of("name", "clerk@c.test", "password", "clerkpass1", "permissions", List.of("READ", "WRITE", "ADMIN"))).statusCode());
		assertEquals(200, callAs(other, token, "PUT", "/users/clerk@c.test", Map.of("permissions", List.of("READ", "WRITE"))).statusCode());
		assertEquals(200, callAs(other, token, "DELETE", "/users/clerk@c.test", null).statusCode());
		// but not another domain's, nor users of every domain, nor a maildrop outside its folder
		assertEquals(403, callAs(other, token, "POST", "/users", Map.of("name", "spy@a.test", "password", "spypass123")).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/users", Map.of("name", "spy", "password", "spypass123")).statusCode());
		assertEquals(403, callAs(other, token, "PUT", "/users/admin@a.test", Map.of("password", "takeover12")).statusCode());
		assertEquals(403, callAs(other, token, "DELETE", "/users/admin@a.test", null).statusCode());
		assertEquals(403, callAs(other, token, "GET", "/users/admin@a.test/usage", null).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/users", Map.of("name", "peek@c.test", "password", "peekpass12", "maildrop", "a.test/admin")).statusCode());
		assertEquals(403, callAs(other, token, "PUT", "/aliases/admin@a.test", Map.of("members", List.of("boss@c.test"))).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/domains/a.test/dkim", Map.of("selector", "x")).statusCode());
		// the spam filter of its own domain, not another's
		assertEquals(403, callAs(other, token, "POST", "/domains/a.test/spam", Map.of("filter", "off")).statusCode());
		assertEquals(200, callAs(other, token, "POST", "/domains/c.test/spam", Map.of("filter", "off")).statusCode());
		assertEquals(200, callAs(other, token, "POST", "/domains/c.test/spam", Map.of("filter", "default")).statusCode());

		// what spans every domain is the primary domain's administrators' only
		for (String[] c : new String[][] { { "GET", "/status" }, { "GET", "/services" }, { "GET", "/settings" }, { "PUT", "/settings" }, { "GET", "/logs" },
				{ "POST", "/domains" }, { "DELETE", "/domains/c.test" }, { "POST", "/queue/flush" }, { "POST", "/services/all/stop" } }) {
			assertEquals(403, callAs(other, token, c[0], c[1], c[0].equals("GET") ? null : Map.of()).statusCode(), c[0] + " " + c[1]);
		}

		// the queue and history only of its domain's mail (the mail so far was a.test's and b.test's)
		assertEquals(200, callAs(other, token, "GET", "/queue", null).statusCode());
		assertTrue(ok("GET", "/history?days=1", null).size() > 0, "the primary sees the history");
		JsonNode history = json.readTree(callAs(other, token, "GET", "/history", null).body());
		assertEquals(0, history.size(), history.toString());

		// the primary domain's administrators may change it: to a local domain with an administrator
		String key = "parley.mail.admin.primaryDomain";
		assertEquals(403, callAs(other, token, "PUT", "/settings", Map.of("changes", Map.of(key, "c.test"))).statusCode(), "not by another domain's");
		assertEquals(400, call("PUT", "/settings", Map.of("changes", Map.of(key, "nowhere.test"))).statusCode(), "not a local domain");
		assertEquals(400, call("PUT", "/settings", Map.of("changes", Map.of(key, "b.test"))).statusCode(), "b.test has no administrator");
		assertEquals(400, call("PUT", "/settings", Map.of("changes", Map.of(key, ""))).statusCode(), "never empty");
		ok("PUT", "/settings", Map.of("changes", Map.of(key, "C.Test")));
		assertFalse(ok("GET", "/session", null).get("primary").asBoolean(), "a.test's administrator manages only a.test now");
		assertEquals(403, call("GET", "/settings", null).statusCode());
		assertTrue(json.readTree(callAs(other, token, "GET", "/session", null).body()).get("primary").asBoolean(), "c.test's manages every domain");
		assertEquals(200, callAs(other, token, "PUT", "/settings", Map.of("changes", Map.of(key, "a.test"))).statusCode(), "and may give it back");
		assertTrue(ok("GET", "/session", null).get("primary").asBoolean());

		// DNS: its domain's zone only (no DNS server runs here: allowed, then 409 for that reason);
		// the DNS server itself and the list of every server are the primary domain's administrators'
		assertEquals(200, callAs(other, token, "GET", "/modules", null).statusCode());
		assertEquals(409, callAs(other, token, "GET", "/dns/zones/c.test", null).statusCode());
		assertEquals(409, callAs(other, token, "POST", "/dns/zones/c.test/publish", Map.of()).statusCode());
		assertEquals(403, callAs(other, token, "GET", "/dns/zones/a.test", null).statusCode());
		assertEquals(409, callAs(other, token, "POST", "/dns/zones/c.test/records/add", Map.of("name", "www", "type", "A", "values", List.of("192.0.2.1"))).statusCode());
		assertEquals(409, callAs(other, token, "POST", "/dns/zones/c.test/records/change", Map.of("name", "www", "type", "A", "data", "192.0.2.1", "newType", "A", "newData", "192.0.2.2")).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/dns/zones/a.test/records/add", Map.of("name", "www", "type", "A", "values", List.of("192.0.2.1"))).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/dns/zones/a.test/records/change", Map.of("name", "www", "type", "A", "data", "192.0.2.1", "newType", "A", "newData", "192.0.2.2")).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/dns/zones/a.test", Map.of()).statusCode());
		assertEquals(403, callAs(other, token, "POST", "/dns/zones/a.test/delete", Map.of("type", "A", "data", "192.0.2.1")).statusCode());
		for (String[] c : new String[][] { { "GET", "/dns" }, { "POST", "/dns/reload" }, { "GET", "/dns/shared" }, { "POST", "/dns/shared/add" }, { "POST", "/dns/shared/change" }, { "POST", "/dns/shared/delete" }, { "GET", "/servers" }, { "POST", "/servers/smtp/stop" }, { "GET", "/servers/smtp/connections" } }) {
			assertEquals(403, callAs(other, token, c[0], c[1], c[0].equals("GET") ? null : Map.of()).statusCode(), c[0] + " " + c[1]);
		}
		assertEquals(false, ok("GET", "/dns", null).get("available").asBoolean());

		// taking the permission away ends its session
		ok("PUT", "/users/boss@c.test", Map.of("permissions", List.of("READ", "WRITE")));
		assertEquals(401, callAs(other, token, "GET", "/users", null).statusCode());
	}

	/** IMAP LOGIN and a command; the untagged lines and the tagged answer */
	private static List<String> imap(String user, String password, String command) throws IOException {
		try (Socket s = new Socket("localhost", imapPort)) {
			s.setSoTimeout(10000);
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			OutputStream out = s.getOutputStream();
			line(in);
			java.util.List<String> got = new java.util.ArrayList<>();
			String[] cmds = { "a LOGIN \"" + user + "\" \"" + password + "\"", "b " + command, "c LOGOUT" };
			for (String c : cmds) {
				send(out, c);
				String tag = c.substring(0, 2);
				String l;
				while ((l = line(in)) != null) {
					if (c.startsWith("b ")) {
						got.add(l);
					}
					if (l.startsWith(tag)) {
						if (c.startsWith("a ") && !l.startsWith("a OK")) {
							throw new IOException("IMAP: " + l);
						}
						break;
					}
				}
			}
			return got;
		}
	}

	private static String path(String user) {
		return "/users/" + URLEncoder.encode(user, StandardCharsets.UTF_8);
	}

	private static JsonNode entries(JsonNode boxes, String mailbox) {
		for (JsonNode b : boxes.get("mailboxes")) {
			if (b.get("name").asText().equals(mailbox)) {
				return b;
			}
		}
		throw new AssertionError("no mailbox " + mailbox + " in " + boxes);
	}

	@Test
	@Order(10)
	public void mailboxAcls() throws Exception {
		// the ACLs are changed through a running mail server
		ok("POST", "/services/all/start", null);
		waitFor(() -> {
			try {
				for (JsonNode svc : ok("GET", "/status", null).get("services")) {
					if (svc.get("id").asText().equals("imap")) {
						return svc.get("state").asText().equals("RUNNING");
					}
				}
			} catch (Exception e) {
				// not yet
			}
			return false;
		}, "IMAP running");
		// groups are kept with the user, each with its domain
		ok("POST", "/users", Map.of("name", "bob@b.test", "password", "bobpass123", "permissions", List.of("READ", "WRITE")));
		JsonNode users = ok("POST", "/users", Map.of("name", "carol@b.test", "password", "carolpass1", "permissions", List.of("READ", "WRITE"),
				"groups", List.of("sales@b.test", "$sales@b.test")));
		for (JsonNode u : users) {
			if (u.get("name").asText().equals("carol@b.test")) {
				assertEquals("[\"sales@b.test\"]", u.get("groups").toString());
			}
		}
		assertTrue(TestFiles.read(home.getChild("users.txt")).contains("groups=sales@b.test"), "FileBasedAcl's format");
		assertEquals(400, call("PUT", path("carol@b.test"), Map.of("groups", List.of("sales"))).statusCode(), "a group needs its domain");

		// tony's mailboxes: no ACL yet, the owner has every right
		JsonNode boxes = ok("GET", path("tony@b.test") + "/mailboxes", null);
		assertTrue(boxes.get("available").asBoolean(), boxes.toString());
		JsonNode inbox = entries(boxes, "INBOX");
		assertTrue(inbox.get("ownerDefault").asBoolean());
		assertEquals(0, inbox.get("entries").size());

		boolean listed = false;
		for (String l : imap("bob@b.test", "bobpass123", "LIST \"\" \"Other Users/*\"")) {
			listed |= l.contains("tony@b.test");
		}
		assertFalse(listed, "nothing shared yet");

		// share tony's INBOX with bob and with the sales group
		boxes = ok("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "bob@b.test", "rights", "rl"));
		boxes = ok("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "$sales@b.test", "rights", "lrs"));
		assertEquals(2, entries(boxes, "INBOX").get("entries").size(), boxes.toString());
		assertEquals(400, call("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "nobody@b.test", "rights", "l")).statusCode());
		assertEquals(400, call("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "bob@b.test", "rights", "lz")).statusCode());
		assertEquals(400, call("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "Nope", "identifier", "bob@b.test", "rights", "l")).statusCode());

		for (String[] who : new String[][] { { "bob@b.test", "bobpass123", "lr" }, { "carol@b.test", "carolpass1", "lrs" } }) {
			listed = false;
			for (String l : imap(who[0], who[1], "LIST \"\" \"Other Users/*\"")) {
				listed |= l.contains("tony@b.test");
			}
			assertTrue(listed, who[0] + " sees tony's INBOX");
			String rights = null;
			for (String l : imap(who[0], who[1], "MYRIGHTS \"Other Users/tony@b.test/INBOX\"")) {
				if (l.startsWith("* MYRIGHTS")) {
					rights = l.substring(l.lastIndexOf(' ') + 1);
				}
			}
			assertEquals(who[2], rights, who[0]);
		}
		// what an IMAP client sets, the admin sees
		java.util.List<String> getacl = imap("tony@b.test", "tonypass1", "GETACL INBOX");
		assertTrue(getacl.toString().contains("bob@b.test lr"), getacl.toString());

		// a negative entry, then removed
		ok("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "carol@b.test", "negative", true, "rights", "s"));
		boolean neg = false;
		for (JsonNode e : entries(ok("GET", path("tony@b.test") + "/mailboxes", null), "INBOX").get("entries")) {
			neg |= e.get("negative").asBoolean() && e.get("identifier").asText().equals("carol@b.test");
		}
		assertTrue(neg);
		ok("POST", path("tony@b.test") + "/mailboxes/acl/delete", Map.of("mailbox", "INBOX", "identifier", "carol@b.test", "negative", true));

		// deleting bob takes bob out of tony's ACL and the share index
		HttpResponse<String> del = call("DELETE", path("bob@b.test"), null);
		assertEquals(200, del.statusCode());
		assertFalse(del.headers().firstValue("X-Parley-Warning").isPresent(), del.headers().toString());
		inbox = entries(ok("GET", path("tony@b.test") + "/mailboxes", null), "INBOX");
		assertEquals(1, inbox.get("entries").size(), inbox.toString());
		assertEquals("$sales@b.test", inbox.get("entries").get(0).get("identifier").asText());
		assertFalse(TestFiles.read(home.getChild("mail").getChild(".imap-shares")).contains("bob@b.test"));

		// the owner's own rights can be narrowed, never below l and a, and reset
		ok("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "tony@b.test", "rights", ""));
		assertFalse(entries(ok("GET", path("tony@b.test") + "/mailboxes", null), "INBOX").get("ownerDefault").asBoolean());
		ok("POST", path("tony@b.test") + "/mailboxes/acl/delete", Map.of("mailbox", "INBOX", "identifier", "tony@b.test"));
		assertTrue(entries(ok("GET", path("tony@b.test") + "/mailboxes", null), "INBOX").get("ownerDefault").asBoolean());

		// with no mail server running there's nothing to change through
		ok("POST", "/services/all/stop", null);
		try {
			JsonNode off = ok("GET", path("tony@b.test") + "/mailboxes", null);
			assertFalse(off.get("available").asBoolean(), off.toString());
			assertEquals(409, call("POST", path("tony@b.test") + "/mailboxes/acl", Map.of("mailbox", "INBOX", "identifier", "carol@b.test", "rights", "l")).statusCode());
			HttpResponse<String> d = call("DELETE", path("carol@b.test"), null);
			assertEquals(200, d.statusCode());
			assertTrue(d.headers().firstValue("X-Parley-Warning").isPresent(), "the page is told the ACLs still name carol");
		} finally {
			ok("POST", "/services/all/start", null);
		}
	}
}
