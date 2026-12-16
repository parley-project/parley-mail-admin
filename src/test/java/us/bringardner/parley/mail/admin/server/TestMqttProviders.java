package us.bringardner.parley.mail.admin.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.mail.admin.TestFiles;

/** The MQTT broker the launcher runs: it keeps its data in a folder of the suite's store unless it has a data store of its own. */
public class TestMqttProviders {

	/** Settings other tests in this JVM set that would change what these see */
	private static final String[] CLEARED = { "parley.mqtt.port", "parley.mqtt.dataStore", "parley.mqtt.storeFolder",
			"parley.mqtt.configFile", "parley.mqtt.allowAnonymous", "parley.mqtt.listeners", "parley.mqtt.secure",
			"parley.mqtt.keyStoreName", "parley.mail.dataStore", "parley.mail.root", "parley.mail.tls.keyStore",
			"parley.iam.registry", "parley.iam.registry.file" };

	@TempDir
	Path tempDir;

	private final Map<String, String> saved = new HashMap<>();
	private Set<Thread> before;
	private ServerLauncher launcher;

	/** The @TempDir, on the local file system */
	private FileSource dir() throws java.io.IOException {
		return TestFiles.local(tempDir);
	}

	@BeforeEach
	public void clear() {
		us.bringardner.parley.core.BaseObject.clearSettings(); // the settings of a file read before stay for the process
		for (String n : CLEARED) {
			saved.put(n, System.getProperty(n));
			System.clearProperty(n);
		}
		before = new HashSet<>(Thread.getAllStackTraces().keySet());
	}

	@AfterEach
	public void restore() throws Exception {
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
		// nothing the broker started may outlive it
		long end = System.currentTimeMillis() + 10000;
		String left;
		do {
			left = leftOver();
			if (left.isEmpty()) {
				return;
			}
			Thread.sleep(50);
		} while (System.currentTimeMillis() < end);
		throw new AssertionError("Threads left running by the broker: " + left);
	}

	private String leftOver() {
		StringBuilder b = new StringBuilder();
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			String n = t.getName().toLowerCase(java.util.Locale.ROOT);
			if (t.isAlive() && !before.contains(t) && (n.contains("mqtt") || n.contains("hub") || n.contains("nio"))) {
				b.append(t.getName()).append(' ');
			}
		}
		return b.toString().trim();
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

	/** Start the broker with these settings (its own file, named by its configFile setting) and wait until it runs. */
	private void start(int port, String... settings) throws Exception {
		String[] all = new String[settings.length + 1];
		all[0] = "parley.mqtt.port=" + port;
		System.arraycopy(settings, 0, all, 1, settings.length);
		write("mqtt.properties", all);
		System.setProperty("parley.mqtt.configFile", dir().getChild("mqtt.properties").getPath());
		launcher = new ServerLauncher("MqttTest", new LaunchSettings(new Properties()), Arrays.asList("mqtt"), new ServerContext());
		launcher.init();
		launcher.startAll();
		assertEquals(ServerLauncher.State.RUNNING, launcher.getState("mqtt"), String.valueOf(launcher.getServer("mqtt").getError()));
		assertEquals(port, launcher.getServer("mqtt").getPort());
		try (Socket s = new Socket("127.0.0.1", port)) {
			assertTrue(s.isConnected(), "the broker accepts a connection");
		}
	}

	@Test
	public void providerFound() {
		assertTrue(ServerLauncher.providers().containsKey("mqtt"), ServerLauncher.providers().keySet().toString());
	}

	@Test
	public void keepsItsDataInTheMqttFolderOfTheSuitesStore() throws Exception {
		FileSource store = dir().getChild("store");
		store.mkdirs();
		start(freePort(), "parley.mail.dataStore=" + store.getPath());
		assertTrue(store.getChild("mqtt").isDirectory(), "the broker's folder is made in the suite's store");
	}

	@Test
	public void theFolderCanBeChosen() throws Exception {
		FileSource store = dir().getChild("store");
		store.mkdirs();
		start(freePort(), "parley.mail.dataStore=" + store.getPath(), "parley.mqtt.storeFolder=/mqtt-mx2");
		assertTrue(store.getChild("mqtt-mx2").isDirectory());
		assertFalse(store.getChild("mqtt").exists(), "only the chosen folder is made");
	}

	@Test
	public void aDataStoreOfItsOwnWins() throws Exception {
		FileSource suite = dir().getChild("suite");
		FileSource own = dir().getChild("own");
		suite.mkdirs();
		own.mkdirs();
		start(freePort(), "parley.mail.dataStore=" + suite.getPath(), "parley.mqtt.dataStore=" + own.getPath());
		assertFalse(suite.getChild("mqtt").exists(), "the suite's store is not used");
		assertTrue(own.list().length > 0, "the broker's files are in its own store");
	}

	@Test
	public void withoutAPlaceToKeepItsDataItDoesNotStart() throws Exception {
		write("mqtt.properties", "parley.mqtt.port=" + freePort());
		System.setProperty("parley.mqtt.configFile", dir().getChild("mqtt.properties").getPath());
		launcher = new ServerLauncher("MqttTest", new LaunchSettings(new Properties()), Arrays.asList("mqtt"), new ServerContext());
		launcher.init();
		try {
			launcher.startAll();
		} catch (java.io.IOException expected) {
			// startAll reports the server that can't start
		}
		assertEquals(ServerLauncher.State.FAILED, launcher.getState("mqtt"));
		assertTrue(launcher.getServer("mqtt").getError().contains("dataStore"), launcher.getServer("mqtt").getError());
	}
}
