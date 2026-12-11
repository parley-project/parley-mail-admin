package us.bringardner.parley.mail.admin.suite;

import java.io.IOException;
import java.lang.reflect.UndeclaredThrowableException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.management.JMX;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.mail.admin.server.LaunchSettings;
import us.bringardner.parley.mail.admin.server.ParleyLauncherMBean;
import us.bringardner.parley.mail.admin.server.ParleyServerMBean;
import us.bringardner.parley.mail.admin.server.ServerContext;
import us.bringardner.parley.mail.admin.server.ServerLauncher;
import us.bringardner.parley.mail.admin.settings.PropertiesFile;
import us.bringardner.parley.mail.admin.settings.SettingsCatalog;
import us.bringardner.parley.mail.admin.settings.SettingsService;
import us.bringardner.parley.net.server.ParleyConnection;
import us.bringardner.parley.smtp.queue.MailQueueMXBean;

/**
 * Manages the mail suite's servers through JMX: parley-net's {@link ParleyServerMBean} for each
 * server (state, start, stop, restart, connections) and parley-smtp's {@link MailQueueMXBean} for
 * the SMTP queue. The servers run either
 * <ol>
 * <li>in this application (local): a parley-net {@link ServerLauncher} in this JVM runs every
 * {@link ServiceId}, reading the settings folder's files; or</li>
 * <li>in launcher processes run as services (remote): {@value SettingsCatalog#ADMIN_JMX_URL} lists
 * their JMX service URLs, and each server is managed where it runs.</li>
 * </ol>
 * The servers read the settings files themselves; a start (or restart) reads them again first. A
 * running server whose settings changed since it started says so ({@link #isRestartNeeded}): its own
 * settings, those every server reads, the store's own file and, for an SMTP server, its queue's own
 * file and the aliases file the queue names. Each SMTP server opens its queue itself (the bean
 * {@code MailQueue,name=<its id>}); servers given the same queue folder share it.
 */
public final class MailSuite extends BaseObject implements AutoCloseable {

	/** The local launcher's name (its JMX bean is us.bringardner.parley:type=Launcher,name=ParleyMailAdmin). */
	public static final String LOCAL_NAME = "ParleyMailAdmin";
	/** How long to wait for a remote launcher to answer when connecting. */
	static final long CONNECT_TIMEOUT = 10000;
	/** Least time between two attempts to reach remote launchers that couldn't be reached. */
	static final long RETRY_INTERVAL = 10000;

	public enum State {
		STOPPED, RUNNING, FAILED,
		/**
		 * not run: not listed in {@value ServiceId#SERVERS}, or it can't run with its settings (a
		 * service with implicit TLS and no key store); its error says which
		 */
		OFF,
		/** no launcher that could be reached runs it */
		UNAVAILABLE
	}

	/** Where some servers run: the local launcher, or one remote launcher process. */
	private static final class Target {
		/** the JMX service URL, or null for this application */
		final String url;
		final JMXConnector connector;
		final MBeanServerConnection mbeans;
		final ServerLauncher local;
		volatile boolean broken;

		Target(String url, JMXConnector connector, MBeanServerConnection mbeans, ServerLauncher local) {
			this.url = url;
			this.connector = connector;
			this.mbeans = mbeans;
			this.local = local;
		}

		String where() {
			return url == null ? "this application" : url;
		}

		ParleyLauncherMBean launcher(String serverId) throws IOException {
			if (local != null) {
				return local;
			}
			for (ObjectName n : mbeans.queryNames(name("Launcher", "*"), null)) {
				ParleyLauncherMBean l = JMX.newMBeanProxy(mbeans, n, ParleyLauncherMBean.class);
				if (serverId == null) {
					return l;
				}
				for (String s : l.getServers()) {
					if (s.equalsIgnoreCase(serverId)) {
						return l;
					}
				}
			}
			return null;
		}

		ParleyServerMBean server(String id) throws IOException {
			if (local != null) {
				for (String s : local.getServers()) {
					if (s.equals(id)) {
						return local.getServer(id);
					}
				}
				return null;
			}
			for (ObjectName n : mbeans.queryNames(name("Server", id), null)) {
				return JMX.newMXBeanProxy(mbeans, n, ParleyServerMBean.class); // an MXBean (parley-net)
			}
			return null;
		}

		/** Every launcher here reads its settings again (and, from its settings file, parley.servers) */
		void reloadAll() throws Exception {
			if (local != null) {
				local.reloadSettings();
				return;
			}
			for (ObjectName n : mbeans.queryNames(name("Launcher", "*"), null)) {
				JMX.newMBeanProxy(mbeans, n, ParleyLauncherMBean.class).reloadSettings();
			}
		}

		/** The queue of the SMTP server with this id (smtp, submission, ...), while it runs */
		MailQueueMXBean queue(String serverId) throws IOException {
			for (ObjectName n : mbeans.queryNames(name("MailQueue", serverId), null)) {
				return JMX.newMXBeanProxy(mbeans, n, MailQueueMXBean.class);
			}
			return null;
		}

		void close() {
			if (connector != null) {
				try {
					connector.close();
				} catch (IOException | RuntimeException e) {
					// gone anyway
				}
			}
		}
	}

	/** The beans' names, with or without the instance number parley-net adds when one is taken. */
	static ObjectName name(String type, String name) {
		try {
			return new ObjectName(ServerContext.JMX_DOMAIN + ":type=" + type + ",name=" + (name.equals("*") ? "*" : name) + (name.equals("*") ? "" : ",*"));
		} catch (javax.management.MalformedObjectNameException e) {
			throw new IllegalArgumentException(e);
		}
	}

	/** What the admin knows of a running server: when it started and the settings it started with. */
	private static final class Seen {
		final long started;
		final String fingerprint;

		Seen(long started, String fingerprint) {
			this.started = started;
			this.fingerprint = fingerprint;
		}
	}

	private final SettingsService settings;
	private final List<Target> targets = new ArrayList<>();
	private final Map<ServiceId, Seen> seen = new EnumMap<>(ServiceId.class);
	/** the settings the targets were made from */
	private String targetKey;
	private String connectError;
	private long lastAttempt;
	private ServerLauncher local;
	/** the system properties there were before the local launcher read the settings files */
	private Set<String> propertiesBefore;
	private Runnable serverCreated = () -> {
	};
	private final ExecutorService connecting = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "parley-mail-admin-jmx");
		t.setDaemon(true);
		return t;
	});

	private volatile us.bringardner.parley.iam.UserRegistry users;

	public MailSuite(SettingsService settings) {
		this.settings = settings;
	}

	/**
	 * The users the servers that run in this application are given: a read-only view of the application's
	 * own registry (set before they start).
	 */
	public void setUsers(us.bringardner.parley.iam.UserRegistry users) {
		this.users = users;
	}

	/**
	 * Set the level of the loggers named from a prefix in every launcher that can be reached (not this
	 * application's own: its loggers are Log4j's, set by the Logs page itself). A launcher that is too old
	 * to have the operation, or can't be reached, is left as it is.
	 *
	 * @param logger the start of logger names, e.g. us.bringardner.parley.smtp
	 * @param level  TRACE .. ERROR, or null for the logging configuration's own
	 */
	public synchronized void setLogLevel(String logger, String level) {
		if (!setLogLevelOnce(logger, level)) {
			// a launcher was restarted since the connection was made: connect again now and try once more
			lastAttempt = 0;
			setLogLevelOnce(logger, level);
		}
	}

	/** @return false if a connection turned out to be broken (nothing was set through it) */
	private boolean setLogLevelOnce(String logger, String level) {
		connect();
		boolean ok = true;
		for (Target t : new ArrayList<>(targets)) {
			if (t.local != null) {
				continue;
			}
			if (t.broken) {
				ok = false;
				continue;
			}
			try {
				for (ObjectName n : t.mbeans.queryNames(name("Launcher", "*"), null)) {
					JMX.newMBeanProxy(t.mbeans, n, ParleyLauncherMBean.class).setLogLevel(logger, level);
				}
			} catch (IOException | RuntimeException e) {
				broken(t, e);
				ok &= !t.broken;
				logDebug("Can't set the level of " + logger + " in " + t.where() + ": " + message(e));
			}
		}
		return ok;
	}

	/** Called after servers are started (the Logs page's levels are applied again then). */
	public void setServerCreated(Runnable r) {
		this.serverCreated = r;
	}

	// ------------------------------------------------------------------ where the servers run

	/** True when the servers run in this application (no JMX address in the settings). */
	public boolean isLocal() {
		return urls().isEmpty();
	}

	/** The context of the launcher in this application (what its servers share), or null when there's none yet */
	public synchronized us.bringardner.parley.mail.admin.server.ServerContext localContext() {
		return local == null ? null : local.getContext();
	}

	private List<String> urls() {
		List<String> ret = new ArrayList<>();
		String v = settings.getEffective(SettingsCatalog.ADMIN_JMX_URL);
		if (v != null) {
			for (String u : v.split("[,\\s]+")) {
				if (!u.isEmpty()) {
					ret.add(u);
				}
			}
		}
		return ret;
	}

	private String currentKey() {
		return String.join(",", urls()) + "\u0000" + settings.get(SettingsCatalog.ADMIN_JMX_USER, "") + "\u0000"
				+ jmxPassword().hashCode();
	}

	/**
	 * The JMX password: the setting, else the first line of the file
	 * {@value SettingsCatalog#ADMIN_JMX_PASSWORD_FILE} names (the parley-servers package makes it), else empty.
	 */
	String jmxPassword() {
		String pw = settings.get(SettingsCatalog.ADMIN_JMX_PASSWORD, null);
		if (pw != null) {
			return pw;
		}
		String file = settings.get(SettingsCatalog.ADMIN_JMX_PASSWORD_FILE, null);
		if (file == null) {
			return "";
		}
		try (java.io.BufferedReader in = new java.io.BufferedReader(
				new java.io.InputStreamReader(FileSource.of(file.trim()).getInputStream(), StandardCharsets.UTF_8))) {
			String line = in.readLine();
			return line == null ? "" : line.trim();
		} catch (IOException e) {
			logWarn("Can't read the JMX password file " + FileSourceFactory.safe(file.trim()) + " ("
					+ SettingsCatalog.ADMIN_JMX_PASSWORD_FILE + "): " + e.getMessage());
			return "";
		}
	}

	/**
	 * Make (or make again) the connections the settings ask for: the local launcher, or the remote
	 * launchers' JMX connections. Broken remote connections are made again, at most every
	 * {@value #RETRY_INTERVAL} ms.
	 */
	public synchronized void connect() {
		String key = currentKey();
		boolean broken = false;
		for (Target t : targets) {
			broken |= t.broken;
		}
		boolean same = key.equals(targetKey);
		if (same && !broken && connectError == null) {
			return;
		}
		if (same && System.currentTimeMillis() - lastAttempt < RETRY_INTERVAL) {
			return;
		}
		lastAttempt = System.currentTimeMillis();
		for (Target t : targets) {
			if (t.local == null) {
				t.close();
			}
		}
		targets.clear();
		connectError = null;
		List<String> urls = urls();
		if (urls.isEmpty()) {
			try {
				targets.add(new Target(null, null, localLauncher().getContext().getMBeanServer(), localLauncher()));
			} catch (Exception e) {
				connectError = "The servers can't run in this application: " + message(e);
				logError(connectError, e);
			}
		} else {
			if (local != null) {
				logInfo("The servers are managed over JMX now (" + String.join(", ", urls) + "); stopping those of this application");
				closeLocal();
			}
			List<String> errors = new ArrayList<>();
			for (String u : urls) {
				try {
					targets.add(remote(u));
				} catch (Exception e) {
					errors.add("Can't reach " + u + ": " + message(e));
				}
			}
			if (!errors.isEmpty()) {
				connectError = String.join("; ", errors);
				logWarn(connectError);
			}
		}
		targetKey = key;
	}

	private ServerLauncher localLauncher() throws Exception {
		if (local == null) {
			propertiesBefore = new HashSet<>(System.getProperties().stringPropertyNames());
			List<String> ids = new ArrayList<>();
			for (ServiceId id : ServiceId.values()) {
				ids.add(id.id());
			}
			ServerContext context = new ServerContext();
			context.setUsers(users);
			ServerLauncher l = new ServerLauncher(LOCAL_NAME, new LaunchSettings(new Properties()), ids, context);
			// parley.servers says which run, as for the parley-mail service (only the mail services, here)
			l.setServerList(() -> {
				List<String> on = new ArrayList<>();
				for (String s : listedIds()) {
					if (ServiceId.parse(s) != null) {
						on.add(s);
					}
				}
				return on;
			});
			try {
				l.init();
			} catch (Exception e) {
				l.close();
				clearLocalProperties();
				throw e;
			}
			local = l;
			logInfo("The servers run in this application, with the settings in " + settings.getDirectory());
		}
		return local;
	}

	private Target remote(String url) throws Exception {
		JMXServiceURL u = new JMXServiceURL(url.trim());
		Map<String, Object> env = new HashMap<>();
		String user = settings.get(SettingsCatalog.ADMIN_JMX_USER, null);
		if (user != null) {
			env.put(JMXConnector.CREDENTIALS, new String[] { user, jmxPassword() });
		}
		Future<JMXConnector> f = connecting.submit(() -> JMXConnectorFactory.connect(u, env));
		JMXConnector c;
		try {
			c = f.get(CONNECT_TIMEOUT, TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			f.cancel(true);
			throw new IOException("no answer in " + CONNECT_TIMEOUT / 1000 + " s");
		} catch (java.util.concurrent.ExecutionException e) {
			throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
		}
		Target t = new Target(url, c, c.getMBeanServerConnection(), null);
		// the JMX client says when the connection fails (the launcher restarted, say): the next call
		// connects again, rather than finding out by failing
		c.addConnectionNotificationListener((n, handback) -> {
			if (javax.management.remote.JMXConnectionNotification.FAILED.equals(n.getType())
					|| javax.management.remote.JMXConnectionNotification.CLOSED.equals(n.getType())) {
				t.broken = true;
			}
		}, null, null);
		if (t.launcher(null) == null) {
			t.close();
			throw new IOException("no Parley launcher there (us.bringardner.parley:type=Launcher)");
		}
		logInfo("Connected to the launcher at " + url);
		return t;
	}

	private void closeLocal() {
		if (local != null) {
			try {
				local.close();
			} finally {
				local = null;
				clearLocalProperties();
				seen.clear();
			}
		}
	}

	/**
	 * Remove the system properties the local launcher set from the settings files, so a later
	 * launcher in this JVM (the application started again) doesn't take them for -D settings.
	 */
	private void clearLocalProperties() {
		if (propertiesBefore == null) {
			return;
		}
		Set<String> fromFiles = new HashSet<>();
		for (PropertiesFile f : settings.getFiles()) {
			fromFiles.addAll(f.getValues().keySet());
		}
		for (String k : System.getProperties().stringPropertyNames()) {
			if (!propertiesBefore.contains(k) && (fromFiles.contains(k) || k.startsWith("parley."))) {
				System.clearProperty(k);
			}
		}
		propertiesBefore = null;
	}

	/** Why the servers (or some of them) can't be reached, or null. */
	public synchronized String getConnectError() {
		connect();
		return connectError;
	}

	/** Where the servers run, for the dashboard: "this application" or the JMX addresses. */
	public synchronized List<Map<String, Object>> describeTargets() {
		connect();
		List<Map<String, Object>> ret = new ArrayList<>();
		for (Target t : targets) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("where", t.where());
			m.put("local", t.local != null);
			try {
				ParleyLauncherMBean l = t.launcher(null);
				List<String> files = new ArrayList<>();
				Collections.addAll(files, l.getSettingsFiles());
				m.put("settingsFiles", files);
				List<String> other = new ArrayList<>();
				FileSource dir = canonical(settings.getDirectory());
				for (String f : files) {
					FileSource p = FileSource.of(f).getParentFile();
					if (p != null && !canonical(p).equals(dir)) {
						other.add(f);
					}
				}
				if (!other.isEmpty()) {
					m.put("warning", "It reads settings files outside " + settings.getDirectory().getPath() + ", which this application doesn't edit: " + other);
				}
			} catch (Exception e) {
				broken(t, e);
				m.put("error", message(e));
			}
			ret.add(m);
		}
		return ret;
	}

	/**
	 * F as its canonical path, so the same folder named through a link (macOS's /var is /private/var)
	 * is the same; F as it is if that can't be worked out
	 */
	private static FileSource canonical(FileSource f) {
		try {
			return f.getCanonicalFile();
		} catch (IOException e) {
			return f.getAbsoluteFile();
		}
	}

	private void broken(Target t, Exception e) {
		if (t.local == null && isConnectionProblem(e)) {
			t.broken = true;
		}
	}

	private static boolean isConnectionProblem(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof IOException || t instanceof java.rmi.RemoteException) {
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------ the servers

	/** A server's bean and where it runs, or null when no launcher reached runs it. */
	private Object[] find(ServiceId id) {
		connect();
		for (Target t : targets) {
			if (t.broken) {
				continue;
			}
			try {
				ParleyServerMBean b = t.server(id.id());
				if (b != null) {
					return new Object[] { b, t };
				}
			} catch (Exception e) {
				broken(t, e);
			}
		}
		return null;
	}

	private ParleyServerMBean require(ServiceId id) {
		Object[] f = find(id);
		if (f == null) {
			throw new IllegalStateException(id.label + " isn't run by " + where() + (connectError != null ? " (" + connectError + ")" : ""));
		}
		return (ParleyServerMBean) f[0];
	}

	private String where() {
		List<String> u = urls();
		return u.isEmpty() ? "this application" : "the launchers at " + String.join(", ", u);
	}

	/** The service's port from the settings (its standard port unless set). */
	public int getConfiguredPort(ServiceId id) {
		return (int) settings.getLong(id.portProperty(), id.standardPort);
	}

	/**
	 * The ids {@value ServiceId#SERVERS} lists (the servers the launchers run); every mail service when
	 * it isn't set (as this application's own launcher runs them).
	 */
	public List<String> listedIds() {
		String v = settings.getEffective(ServiceId.SERVERS);
		List<String> ret = new ArrayList<>();
		if (v == null || v.trim().isEmpty()) {
			for (ServiceId id : ServiceId.values()) {
				ret.add(id.id());
			}
			return ret;
		}
		for (String id : v.trim().split("[,\\s]+")) {
			if (!id.isEmpty()) {
				ret.add(id.toLowerCase(java.util.Locale.ROOT));
			}
		}
		return ret;
	}

	/** True if {@value ServiceId#SERVERS} lists the service: it runs (it is on) */
	public boolean isListed(ServiceId id) {
		return listedIds().contains(id.id());
	}

	/**
	 * Turn a service on or off: add it to {@value ServiceId#SERVERS} (in parley-mail.properties) and
	 * start it, or stop it and take it out. The launchers read the list again when their settings are
	 * reloaded; one that doesn't (an older parley-net, or a list given on its command line) runs the
	 * change when it is restarted.
	 */
	public synchronized void setListed(ServiceId id, boolean on) throws IOException {
		if (settings.isSetByJvm(ServiceId.SERVERS)) {
			throw new IllegalStateException(ServiceId.SERVERS + " is set with -D for this application, so it can't be changed here");
		}
		List<String> list = listedIds();
		if (on != list.contains(id.id())) {
			if (on) {
				int at = list.size();
				for (int i = 0; i < list.size(); i++) {
					ServiceId other = ServiceId.parse(list.get(i));
					if (other != null && other.ordinal() > id.ordinal()) {
						at = i; // in the order of the services
						break;
					}
				}
				list.add(at, id.id());
			} else {
				list.remove(id.id());
			}
			settings.set(ServiceId.SERVERS, String.join(",", list));
			logInfo(ServiceId.SERVERS + "=" + String.join(",", list));
		}
		reloadLaunchers();
		if (on) {
			if (find(id) == null) {
				throw new IOException(ServiceId.SERVERS + " lists " + id.id() + " now, but " + where()
						+ " doesn't run it yet: restart the launcher (the parley-mail service) to start it");
			}
			start(id);
		} else if (isRunning(id)) {
			stop(id);
		}
	}

	/** Every launcher reads its settings again */
	private void reloadLaunchers() throws IOException {
		connect();
		List<String> errors = new ArrayList<>();
		for (Target t : targets) {
			if (t.broken) {
				continue;
			}
			try {
				t.reloadAll();
			} catch (Exception e) {
				errors.add(t.where() + ": " + message(e));
			}
		}
		if (!errors.isEmpty()) {
			throw new IOException("Can't reload the settings: " + String.join("; ", errors));
		}
	}

	public synchronized void start(ServiceId id) throws IOException {
		Object[] f = find(id);
		if (f == null) {
			require(id);
		}
		ParleyServerMBean b = (ParleyServerMBean) f[0];
		if (State.RUNNING.name().equals(b.getState())) {
			return;
		}
		if (!isListed(id)) {
			throw new IllegalStateException(id.label + " is off (" + ServiceId.SERVERS + " doesn't list " + id.id() + "): turn it on to start it");
		}
		String fp = fingerprint(id);
		try {
			((Target) f[1]).launcher(id.id()).reloadSettings();
			b.start();
		} catch (Exception e) {
			String msg = message(e);
			logError("Can't start " + id.label + ": " + msg, e);
			throw new IOException("Can't start " + id.label + ": " + msg, e);
		} finally {
			serverCreated.run();
		}
		seen.put(id, new Seen(b.getStarted(), fp));
		logInfo(id.label + " is listening on port " + b.getPort());
	}

	public synchronized void stop(ServiceId id) throws IOException {
		ParleyServerMBean b = require(id);
		try {
			b.stop();
		} catch (Exception e) {
			throw new IOException("Can't stop " + id.label + ": " + message(e), e);
		}
		seen.remove(id);
		logInfo(id.label + " stopped");
	}

	/** Stop and start a service, with the settings as they are now (it reads them again). */
	public synchronized void restart(ServiceId id) throws IOException {
		Object[] f = find(id);
		if (f == null) {
			require(id);
		}
		ParleyServerMBean b = (ParleyServerMBean) f[0];
		String fp = fingerprint(id);
		try {
			b.restart(); // reads the settings files again
		} catch (Exception e) {
			String msg = message(e);
			logError("Can't restart " + id.label + ": " + msg, e);
			throw new IOException("Can't restart " + id.label + ": " + msg, e);
		} finally {
			serverCreated.run();
		}
		seen.put(id, new Seen(b.getStarted(), fp));
		logInfo(id.label + " restarted");
	}

	/** Start every service that is on and can run (a service with implicit TLS and no key store is skipped). */
	public synchronized void startAll() throws IOException {
		List<ServiceId> ids = new ArrayList<>();
		for (ServiceId id : ServiceId.values()) {
			if (isListed(id) && !isRunning(id) && !(id.secure && !tlsConfigured(id))) {
				ids.add(id);
			}
		}
		startEach(ids);
	}

	private void startEach(List<ServiceId> ids) throws IOException {
		List<String> errors = new ArrayList<>();
		for (ServiceId id : ids) {
			try {
				start(id);
			} catch (IOException | RuntimeException e) {
				errors.add(e.getMessage());
			}
		}
		if (!errors.isEmpty()) {
			throw new IOException(String.join("; ", errors));
		}
	}

	/** Stop every running service, the last first. */
	public synchronized void stopAll() throws IOException {
		ServiceId[] ids = ServiceId.values();
		List<String> errors = new ArrayList<>();
		for (int i = ids.length - 1; i >= 0; i--) {
			if (isRunning(ids[i])) {
				try {
					stop(ids[i]);
				} catch (IOException | RuntimeException e) {
					errors.add(e.getMessage());
				}
			}
		}
		if (!errors.isEmpty()) {
			throw new IOException(String.join("; ", errors));
		}
	}

	/** Restart the running services whose settings changed since they started. */
	public synchronized List<ServiceId> restartChanged() throws IOException {
		List<ServiceId> ids = new ArrayList<>();
		for (ServiceId id : ServiceId.values()) {
			if (isRestartNeeded(id)) {
				ids.add(id);
			}
		}
		List<String> errors = new ArrayList<>();
		for (ServiceId id : ids) {
			try {
				restart(id);
			} catch (IOException | RuntimeException e) {
				errors.add(e.getMessage());
			}
		}
		if (!errors.isEmpty()) {
			throw new IOException(String.join("; ", errors));
		}
		return ids;
	}

	/**
	 * Have the running SMTP servers that use the relay's queue read its domains, aliases file and DKIM
	 * keys again and use them at once, with no restart (parley-smtp's {@link MailQueueMXBean#reload}):
	 * each one on every launcher reached. Those changes then no longer count as a reason to restart
	 * ({@link #isRestartNeeded}); any other change still does.
	 *
	 * @return what each queue reached uses now (none when no SMTP server runs: they read them when they
	 *         start)
	 * @throws IOException if one couldn't read them (it keeps what it had); the others have
	 */
	public synchronized List<String> reloadQueue() throws IOException {
		connect();
		String queue = queueOf(ServiceId.SMTP);
		List<String> used = new ArrayList<>();
		List<String> errors = new ArrayList<>();
		List<ServiceId> reloaded = new ArrayList<>();
		for (ServiceId id : getQueueServers()) {
			if (!queue.equals(queueOf(id)) || !isRunning(id)) {
				continue;
			}
			boolean ok = true;
			for (Target t : new ArrayList<>(targets)) {
				if (t.broken) {
					continue;
				}
				MailQueueMXBean q;
				try {
					q = t.queue(id.id());
				} catch (Exception e) {
					broken(t, e);
					continue;
				}
				if (q == null) {
					continue;
				}
				try {
					used.add(id.label + ": " + q.reload());
				} catch (Exception e) {
					ok = false;
					errors.add(id.label + ": " + message(e));
					logError(id.label + " couldn't read the queue's settings again: " + message(e), e);
				}
			}
			if (ok) {
				reloaded.add(id);
			}
		}
		for (ServiceId id : reloaded) {
			Seen s = seen.get(id);
			int bar = s == null ? -1 : s.fingerprint.indexOf('|');
			if (bar >= 0) {
				String now = fingerprint(id);
				seen.put(id, new Seen(s.started, s.fingerprint.substring(0, bar) + now.substring(now.indexOf('|'))));
			}
		}
		for (String u : used) {
			logInfo(u);
		}
		if (!errors.isEmpty()) {
			throw new IOException(String.join("; ", errors));
		}
		return used;
	}

	/**
	 * The mail store's administration bean of a running mail server (IMAP, POP3 or SMTP): mailbox
	 * ACLs are changed through it, under that server's locks on the store.
	 *
	 * @return the bean, or null when no mail server runs (or none can be reached)
	 * @since 2.0.0
	 */
	public synchronized us.bringardner.parley.mail.store.MailStoreAdminMXBean storeAdmin() {
		connect();
		ObjectName pattern;
		try {
			pattern = new ObjectName(ServerContext.JMX_DOMAIN + ":type=" + us.bringardner.parley.mail.store.MailStoreAdminMXBean.TYPE + ",*");
		} catch (javax.management.MalformedObjectNameException e) {
			throw new IllegalStateException(e);
		}
		for (Target t : new ArrayList<>(targets)) {
			if (t.broken) {
				continue;
			}
			try {
				for (ObjectName n : new java.util.TreeSet<>(t.mbeans.queryNames(pattern, null))) {
					return JMX.newMXBeanProxy(t.mbeans, n, us.bringardner.parley.mail.store.MailStoreAdminMXBean.class);
				}
			} catch (Exception e) {
				broken(t, e);
			}
		}
		return null;
	}

	public synchronized boolean isRunning(ServiceId id) {
		return getState(id) == State.RUNNING;
	}

	public synchronized State getState(ServiceId id) {
		Object[] f = find(id);
		if (f == null) {
			return State.UNAVAILABLE;
		}
		try {
			return State.valueOf(((ParleyServerMBean) f[0]).getState());
		} catch (RuntimeException e) {
			broken((Target) f[1], e);
			return State.UNAVAILABLE;
		}
	}

	/**
	 * True if the service runs with settings that changed since it started: those it reads from
	 * the settings files (and, for SMTP, the aliases file). A server started before this
	 * application saw it is taken to need a restart if one of those files changed after it started.
	 */
	public synchronized boolean isRestartNeeded(ServiceId id) {
		Object[] f = find(id);
		if (f == null) {
			return false;
		}
		ParleyServerMBean b = (ParleyServerMBean) f[0];
		long started;
		try {
			if (!State.RUNNING.name().equals(b.getState())) {
				seen.remove(id);
				return false;
			}
			started = b.getStarted();
		} catch (RuntimeException e) {
			broken((Target) f[1], e);
			return false;
		}
		String now = fingerprint(id);
		Seen s = seen.get(id);
		if (s == null || s.started != started) {
			s = new Seen(started, lastModified(id) > started ? "changed before it was seen" : now);
			seen.put(id, s);
		}
		return !now.equals(s.fingerprint);
	}

	/** The service's status, for the dashboard. */
	public synchronized Map<String, Object> status(ServiceId id) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", id.id());
		m.put("label", id.label);
		m.put("description", id.description);
		m.put("protocol", id.protocol.name());
		m.put("secure", id.secure);
		Object[] f = find(id);
		State state = State.UNAVAILABLE;
		int port = getConfiguredPort(id);
		long started = 0;
		int connections = 0;
		String error = null;
		String where = null;
		if (f == null && !isListed(id)) {
			state = State.OFF; // the launchers don't know it: it was never listed
			error = "Not listed in " + ServiceId.SERVERS;
		} else if (f == null) {
			error = "Not run by " + where() + (connectError != null ? ": " + connectError : "");
		} else {
			ParleyServerMBean b = (ParleyServerMBean) f[0];
			where = ((Target) f[1]).where();
			try {
				state = State.valueOf(b.getState());
				if (state == State.RUNNING) {
					port = b.getPort();
					started = b.getStarted();
					connections = Math.max(0, b.getConnections());
				}
				error = b.getError();
			} catch (RuntimeException e) {
				broken((Target) f[1], e);
				state = State.UNAVAILABLE;
				error = message(e);
			}
		}
		m.put("state", state.name());
		m.put("port", port);
		m.put("enabled", isListed(id));
		m.put("started", started);
		m.put("error", error);
		m.put("restartNeeded", state == State.RUNNING && isRestartNeeded(id));
		m.put("connections", connections);
		m.put("tls", tlsConfigured(id));
		m.put("where", where);
		return m;
	}

	/** The open connections of a service: the client's address, the user once logged in, and TLS. */
	public synchronized List<Map<String, Object>> connections(ServiceId id) {
		List<Map<String, Object>> ret = new ArrayList<>();
		Object[] f = find(id);
		if (f == null) {
			return ret;
		}
		ParleyConnection[] list;
		try {
			list = ((ParleyServerMBean) f[0]).getConnectionList();
		} catch (RuntimeException e) {
			broken((Target) f[1], e);
			throw new IllegalStateException("Can't read the connections of " + id.label + ": " + message(e), e);
		}
		for (ParleyConnection c : list == null ? new ParleyConnection[0] : list) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("remote", c.getRemote());
			m.put("user", c.getUser());
			m.put("tls", c.isSecure());
			ret.add(m);
		}
		return ret;
	}

	// ------------------------------------------------------------------ any Parley server

	/**
	 * Every server the launchers reached run, whatever its type: the mail suite's listeners, DNS, FTP,
	 * SSH, or a server this application knows nothing about. Each is a {@code type=Server} bean of
	 * parley-net's launcher: its id, description, state, port, when it started, why it failed, its
	 * connections, where it runs (the JMX address, or this application), the launcher's name, and
	 * the other beans it has (their types, e.g. Dns or MailQueue), which the type-specific pages use.
	 * A launcher that can't be read is listed with its error.
	 */
	public synchronized List<Map<String, Object>> servers() {
		connect();
		List<Map<String, Object>> ret = new ArrayList<>();
		for (Target t : targets) {
			if (t.broken) {
				continue;
			}
			try {
				for (ObjectName ln : t.mbeans.queryNames(name("Launcher", "*"), null)) {
					String launcher = ln.getKeyProperty("name");
					ParleyLauncherMBean l = t.local != null ? t.local : JMX.newMBeanProxy(t.mbeans, ln, ParleyLauncherMBean.class);
					for (String id : l.getServers()) {
						ParleyServerMBean b = t.server(id);
						if (b != null) {
							ret.add(describe(id, b, t, launcher));
						}
					}
				}
			} catch (Exception e) {
				broken(t, e);
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("where", t.where());
				m.put("error", message(e));
				ret.add(m);
			}
		}
		return ret;
	}

	private Map<String, Object> describe(String id, ParleyServerMBean b, Target t, String launcher) throws IOException, javax.management.JMException {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", id);
		m.put("where", t.where());
		m.put("local", t.local != null);
		m.put("launcher", launcher);
		ServiceId known = ServiceId.parse(id);
		m.put("mail", known != null);
		String state = b.getState();
		m.put("state", state);
		m.put("description", b.getDescription());
		m.put("port", b.getPort());
		m.put("started", "RUNNING".equals(state) ? b.getStarted() : 0);
		m.put("connections", "RUNNING".equals(state) ? Math.max(0, b.getConnections()) : 0);
		m.put("error", b.getError());
		m.put("restartNeeded", known != null && "RUNNING".equals(state) && isRestartNeeded(known));
		List<String> types = new ArrayList<>();
		for (ObjectName n : t.mbeans.queryNames(new ObjectName(ServerContext.JMX_DOMAIN + ":name=" + id + ",*"), null)) {
			String type = n.getKeyProperty("type");
			// (the store's bean, named by the server's id too, is for the Users page's Mailboxes, not a page of its own)
			if (type != null && !type.equals("Server") && !type.equals("Launcher")
					&& !type.equals(us.bringardner.parley.mail.store.MailStoreAdminMXBean.TYPE) && !types.contains(type)) {
				types.add(type);
			}
		}
		java.util.Collections.sort(types);
		m.put("types", types);
		return m;
	}

	/** A server's bean and where it runs, by its id (any server), or null. */
	private Object[] findServer(String id) {
		connect();
		for (Target t : targets) {
			if (t.broken) {
				continue;
			}
			try {
				ParleyServerMBean b = t.server(id);
				if (b != null) {
					return new Object[] { b, t };
				}
			} catch (Exception e) {
				broken(t, e);
			}
		}
		return null;
	}

	/**
	 * Start, stop or restart any server by its id. A mail suite listener goes through
	 * {@link #start(ServiceId)} and the others, so its restart bookkeeping is kept.
	 * @throws IllegalArgumentException for another action
	 * @throws IllegalStateException if no launcher reached runs it
	 */
	public synchronized void serverAction(String id, String action) throws IOException {
		ServiceId known = ServiceId.parse(id);
		if (known != null) {
			switch (action) {
			case "start": start(known); return;
			case "stop": stop(known); return;
			case "restart": restart(known); return;
			default: throw new IllegalArgumentException("Unknown action " + action);
			}
		}
		Object[] f = findServer(id);
		if (f == null) {
			throw new IllegalStateException(id + " isn't run by " + where() + (connectError != null ? " (" + connectError + ")" : ""));
		}
		ParleyServerMBean b = (ParleyServerMBean) f[0];
		try {
			switch (action) {
			case "start": b.start(); break;
			case "stop": b.stop(); break;
			case "restart": b.restart(); break;
			default: throw new IllegalArgumentException("Unknown action " + action);
			}
		} catch (IllegalArgumentException e) {
			throw e;
		} catch (Exception e) {
			broken((Target) f[1], e);
			throw new IOException(id + ": " + action + " failed: " + message(e), e);
		}
		if (!"stop".equals(action)) {
			serverCreated.run();
		}
	}

	/** The open connections of any server, as {@link #connections(ServiceId)} gives them. */
	public synchronized List<Map<String, Object>> serverConnections(String id) {
		ServiceId known = ServiceId.parse(id);
		if (known != null) {
			return connections(known);
		}
		List<Map<String, Object>> ret = new ArrayList<>();
		Object[] f = findServer(id);
		if (f == null) {
			return ret;
		}
		ParleyConnection[] list;
		try {
			list = ((ParleyServerMBean) f[0]).getConnectionList();
		} catch (RuntimeException e) {
			broken((Target) f[1], e);
			throw new IllegalStateException("Can't read the connections of " + id + ": " + message(e), e);
		}
		for (ParleyConnection c : list == null ? new ParleyConnection[0] : list) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("remote", c.getRemote());
			m.put("user", c.getUser());
			m.put("tls", c.isSecure());
			ret.add(m);
		}
		return ret;
	}

	/** A type-specific bean (e.g. Dns) found on a launcher, and the host it runs on. */
	public static final class Typed<T> {
		/** the proxy */
		public final T bean;
		/** its server's id (the bean's name) */
		public final String server;
		/** where it runs: the JMX address, or "this application" */
		public final String where;
		/** the host of the JMX address (a server's other ports are on it), or 127.0.0.1 for this application */
		public final String host;

		Typed(T bean, String server, String where, String host) {
			this.bean = bean;
			this.server = server;
			this.where = where;
			this.host = host;
		}
	}

	/**
	 * The first bean of this type ({@code us.bringardner.parley:type=TYPE,name=SERVER}) any launcher
	 * reached has, as an MXBean proxy; null when none has one (its server isn't running, or isn't
	 * run). This is how a page for one kind of server finds it, without this class knowing the kind.
	 */
	public synchronized <T> Typed<T> typed(String type, Class<T> mxbean) {
		connect();
		for (Target t : targets) {
			if (t.broken) {
				continue;
			}
			try {
				for (ObjectName n : t.mbeans.queryNames(name(type, "*"), null)) {
					return new Typed<>(JMX.newMXBeanProxy(t.mbeans, n, mxbean), n.getKeyProperty("name"), t.where(), hostOf(t.url));
				}
			} catch (Exception e) {
				broken(t, e);
			}
		}
		return null;
	}

	/**
	 * The bean types any launcher reached has (Dns, MailQueue, ...): which type-specific pages apply.
	 * A connection found broken (its launcher restarted) is made again and asked once more, so the
	 * pages don't go missing until the next call.
	 */
	public synchronized List<String> types() {
		List<String> ret = typesOnce();
		boolean broken = false;
		for (Target t : targets) {
			broken |= t.broken;
		}
		if (broken) {
			lastAttempt = 0; // connect again now
			ret = typesOnce();
		}
		return ret;
	}

	private List<String> typesOnce() {
		connect();
		java.util.TreeSet<String> ret = new java.util.TreeSet<>();
		for (Target t : targets) {
			if (t.broken) {
				continue;
			}
			try {
				for (ObjectName n : t.mbeans.queryNames(new ObjectName(ServerContext.JMX_DOMAIN + ":*"), null)) {
					String type = n.getKeyProperty("type");
					if (type != null && !type.equals("Server") && !type.equals("Launcher")) {
						ret.add(type);
					}
				}
			} catch (Exception e) {
				broken(t, e);
			}
		}
		return new ArrayList<>(ret);
	}

	/** The host of a JMX service URL (service:jmx:rmi:///jndi/rmi://HOST:PORT/jmxrmi), or 127.0.0.1 */
	static String hostOf(String url) {
		if (url != null) {
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("//(\\[[^\\]]+\\]|[^:/\\[]+)(:\\d+)?/").matcher(url.replace("///", "/x/"));
			String last = null;
			while (m.find()) {
				last = m.group(1);
			}
			if (last != null && !last.equals("x")) {
				return last.startsWith("[") ? last.substring(1, last.length() - 1) : last;
			}
		}
		return "127.0.0.1";
	}

	/** True if the service has a key store (its own or the TLS page's). */
	public boolean tlsConfigured(ServiceId id) {
		return notBlank(settings.getEffective(id.prefix + ".keyStoreName")) || notBlank(settings.getEffective(SettingsCatalog.TLS_KEY_STORE));
	}

	/**
	 * The SMTP queue's bean (the queue folder the relay's settings name, which the Queue tab edits),
	 * from the first running SMTP server that uses that folder; else null.
	 */
	public synchronized MailQueueMXBean getQueue() {
		connect();
		String queue = queueOf(ServiceId.SMTP);
		for (ServiceId id : getQueueServers()) {
			if (!queue.equals(queueOf(id))) {
				continue;
			}
			for (Target t : targets) {
				if (t.broken) {
					continue;
				}
				try {
					MailQueueMXBean q = t.queue(id.id());
					if (q != null) {
						return q;
					}
				} catch (Exception e) {
					broken(t, e);
				}
			}
		}
		return null;
	}

	/** The SMTP servers. */
	public static List<ServiceId> getQueueServers() {
		List<ServiceId> ret = new ArrayList<>();
		for (ServiceId id : ServiceId.values()) {
			if (id.protocol == ServiceId.Protocol.SMTP) {
				ret.add(id);
			}
		}
		return ret;
	}

	/** The queue folder an SMTP server's settings name (its {@code <prefix>.queue}), normalized. */
	public String queueOf(ServiceId id) {
		String q = settings.get(id.prefix + ".queue", SettingsCatalog.DEFAULT_QUEUE).replace('\\', '/');
		StringBuilder b = new StringBuilder();
		for (String seg : q.split("/")) {
			if (!seg.isEmpty() && !seg.equals(".")) {
				b.append(b.length() == 0 ? "" : "/").append(seg);
			}
		}
		return b.toString();
	}

	// ------------------------------------------------------------------ settings fingerprints

	/** When a file a service reads last changed. */
	private long lastModified(ServiceId id) {
		long t = Math.max(settings.getSharedFile().lastModified(), settings.getFile(id.protocol).lastModified());
		for (PropertiesFile f : assetFiles(id)) {
			t = Math.max(t, f.lastModified());
		}
		try {
			FileSource aliases = aliasesFile(id);
			return aliases == null || !aliases.exists() ? t : Math.max(t, aliases.contentLastModified());
		} catch (IOException e) {
			return t;
		}
	}

	/** The store's and, for an SMTP server, the queue's own settings files (those there are) */
	private List<PropertiesFile> assetFiles(ServiceId id) {
		List<PropertiesFile> ret = new ArrayList<>();
		if (settings.getStoreFile() != null) {
			ret.add(settings.getStoreFile());
		}
		if (id.protocol == ServiceId.Protocol.SMTP && settings.getQueueFile() != null && queueOf(id).equals(queueOf(ServiceId.SMTP))) {
			ret.add(settings.getQueueFile());
		}
		return ret;
	}

	/** The aliases file an SMTP server's queue names (where the server reads it), or null */
	private FileSource aliasesFile(ServiceId id) throws IOException {
		if (id.protocol != ServiceId.Protocol.SMTP || !queueOf(id).equals(queueOf(ServiceId.SMTP))) {
			return null;
		}
		String a = settings.get(SettingsCatalog.QUEUE_ALIASES);
		return a == null || a.trim().isEmpty() ? null : settings.onQueueFileSystem(a);
	}

	/** The queue's settings its reload reads again (with the aliases file's contents) */
	private static final java.util.Set<String> RELOADED = java.util.Set.of("aliases", "dkim.keys", "dkim.headers", "dkim.shared");

	/** True if a queue setting (with or without the queue. prefix) is read again by a reload */
	static boolean reloaded(String key) {
		String k = key.startsWith(SettingsCatalog.QUEUE_PREFIX) ? key.substring(SettingsCatalog.QUEUE_PREFIX.length()) : key;
		return RELOADED.contains(k) || k.startsWith("spam."); // the spam filters' settings too
	}

	/**
	 * A hash of what a service reads when it starts (to tell when it needs a restart), in two parts:
	 * what only a restart applies, then "|" and what the queue's reload applies too
	 * ({@link #reloadQueue}).
	 */
	String fingerprint(ServiceId id) {
		boolean smtp = id.protocol == ServiceId.Protocol.SMTP;
		TreeMap<String, String> relevant = new TreeMap<>();
		TreeMap<String, String> reloadable = new TreeMap<>();
		for (Map.Entry<String, String> e : settings.readBy(id.protocol).entrySet()) {
			// (the queue's domains setting isn't read any more: the domains are the user registry's)
			if (id.isAffectedBy(e.getKey()) && !settings.isSetByJvm(e.getKey()) && !SettingsCatalog.QUEUE_DOMAINS.equals(e.getKey())) {
				(smtp && e.getKey().startsWith(SettingsCatalog.QUEUE_PREFIX) && reloaded(e.getKey()) ? reloadable : relevant).put(e.getKey(),
						e.getValue().trim());
			}
		}
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			MessageDigest md2 = MessageDigest.getInstance("SHA-256");
			update(md, relevant);
			update(md2, reloadable);
			PropertiesFile queueFile = smtp ? settings.getQueueFile() : null;
			for (PropertiesFile f : assetFiles(id)) {
				TreeMap<String, String> all = new TreeMap<>(f.getValues());
				TreeMap<String, String> again = new TreeMap<>();
				if (f == queueFile) {
					all.remove("domains"); // not read any more: the domains are the user registry's
					for (String k : new ArrayList<>(all.keySet())) {
						if (reloaded(k)) {
							again.put(k, all.remove(k));
						}
					}
				}
				md.update(f.getPath().getBytes(StandardCharsets.UTF_8));
				md.update((byte) 0);
				md.update(all.toString().getBytes(StandardCharsets.UTF_8));
				md.update((byte) 0);
				md2.update(again.toString().getBytes(StandardCharsets.UTF_8));
			}
			try {
				FileSource aliases = aliasesFile(id);
				if (aliases != null && aliases.isFile()) {
					try (java.io.InputStream in = aliases.getInputStream()) {
						md2.update(in.readAllBytes());
					}
				}
			} catch (IOException e) {
				md2.update((byte) 1);
			}
			return java.util.Base64.getEncoder().encodeToString(md.digest()) + "|" + java.util.Base64.getEncoder().encodeToString(md2.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void update(MessageDigest md, Map<String, String> values) {
		for (Map.Entry<String, String> e : values.entrySet()) {
			md.update(e.getKey().getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
			md.update(e.getValue().getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
		}
	}

	// ------------------------------------------------------------------ helpers

	private static boolean notBlank(String s) {
		return s != null && !s.trim().isEmpty();
	}

	/** The message of an error, from the cause that has one (JMX and RMI wrap them). */
	public static String message(Throwable e) {
		Throwable t = e;
		while (t.getCause() != null && (t.getMessage() == null || t instanceof UndeclaredThrowableException
				|| t instanceof java.io.UncheckedIOException || t instanceof javax.management.MBeanException
				|| t instanceof java.lang.reflect.InvocationTargetException)) {
			t = t.getCause();
		}
		String m = t.getMessage();
		return m == null ? t.getClass().getSimpleName() : m;
	}

	/** Stop the servers of this application (remote ones keep running) and close the connections. */
	@Override
	public synchronized void close() {
		for (Target t : targets) {
			if (t.local == null) {
				t.close();
			}
		}
		targets.clear();
		targetKey = null;
		closeLocal();
		connecting.shutdownNow();
	}
}
