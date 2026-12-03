package us.bringardner.parley.mail.admin.server;

import java.io.IOException;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.ftp.server.FtpServer;
import us.bringardner.parley.mail.server.AbstractMailServer;
import us.bringardner.parley.mail.store.MailLocks;
import static us.bringardner.parley.net.server.AbstractNetServer.PROPERTY_DATA_STORE;
import us.bringardner.parley.net.server.Server;
import us.bringardner.parley.net.server.ServerMain;

/**
 * Makes one FTP server of the suite ({@link FtpProviders}). The server finds its own settings when it
 * starts, as the mail servers do: {@code parley-mail.properties}, then {@code parley-mail-ftp.properties}
 * (or the file {@code parley.mail.ftp.configFile} names). Its users are the application's registry
 * ({@link ServerContext#users()}); each user's root is the registry's {@code userRoot} attribute, which the
 * application keeps, so the server knows nothing of domains.
 *
 * @since 2.0.0
 */
final class SuiteFtp {

	private SuiteFtp() {
	}

	/**
	 * The prefixes a server also reads the settings the FTP servers share from (the external address and the
	 * passive ports): the FTPS server takes the FTP server's when it has none of its own.
	 */
	static String[] sharedWith(String prefix) {
		return FtpProviders.FTPS_PREFIX.equals(prefix) ? new String[] { FtpProviders.FTP_PREFIX } : new String[0];
	}

	/**
	 * An FTP server of the suite: it opens the mail store when it starts (the store is named in the
	 * suite's settings, which it reads then), puts its own folder in it and claims the store's sharing.
	 */
	/** The setting (after the prefix) naming the permission a user needs to log in */
	static final String LOGIN_PERMISSION = "loginPermission";

	private static final class SuiteFtpServer extends FtpServer {

		private FileSource mailRoot;
		private String rootProblem;
		/** True when the application gave the users: the users file never replaces them */
		private volatile boolean usersGiven;
		/** The registry made from the users file ({@code parley.mail.users}) when the application gave none */
		private us.bringardner.parley.net.server.FileUserRegistry ownUsers;

		void useUsers(us.bringardner.parley.iam.UserRegistry users) {
			usersGiven = true;
			setUserRegistry(users);
		}

		/**
		 * Without users from the application (a server run on its own) the users are the suite's users file,
		 * as the mail servers have them.
		 */
		private void readUsers() throws IOException {
			if (usersGiven || getProperty(propertyName(AbstractMailServer.AUTHENTICATION_PROVIDER_PROPERTY)) != null) {
				return;
			}
			String file = trimmed(getProperty(AbstractMailServer.MAIL_USERS_PROP));
			if (file == null) {
				return;
			}
			closeOwnUsers();
			us.bringardner.parley.net.server.FileUserRegistry registry = new us.bringardner.parley.net.server.FileUserRegistry();
			registry.initialize(FileSource.of(file).getCanonicalFile());
			ownUsers = registry;
			setUserRegistry(registry);
		}

		private void closeOwnUsers() {
			if (ownUsers != null) {
				try {
					ownUsers.close();
				} catch (IOException | RuntimeException e) {
					logError("Can't close the user registry of " + getName(), e);
				}
				ownUsers = null;
			}
		}

		@Override
		public synchronized void stop() {
			super.stop();
			closeOwnUsers();
		}

		SuiteFtpServer(int port, boolean secure, String prefix) {
			// the folder it serves is the store's, known when its settings are read: until then a folder that is always there
			super(port, FTP_NAME, secure, prefix, placeholderRoot(), sharedWith(prefix));
		}

		private static FileSource placeholderRoot() {
			try {
				return FileSource.of(System.getProperty("java.io.tmpdir"));
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}

		@Override
		protected String getSettingsFileName() {
			return FtpProviders.SETTINGS_FILE;
		}

		@Override
		protected String getSettingsFileProperty() {
			return FtpProviders.CONFIG_PROP;
		}

		/** The suite's settings (the mail root, the TLS key store ...), read before the server's own file */
		@Override
		protected String getSharedSettingsFileName() {
			return "parley-mail.properties";
		}

		@Override
		protected void settingsRead(boolean fromFile) throws IOException {
			super.settingsRead(fromFile);
			readUsers();
			rootProblem = null;
			String root = trimmed(getProperty(AbstractMailServer.MAIL_ROOT_PROP));
			String dataStore = trimmed(getProperty(AbstractMailServer.MAIL_PREFIX + "." + PROPERTY_DATA_STORE));
			if (root == null && dataStore == null) {
				rootProblem = "set " + AbstractMailServer.MAIL_ROOT_PROP + " or " + AbstractMailServer.MAIL_PREFIX + "." + PROPERTY_DATA_STORE;
				return;
			}
			try {
				mailRoot = openMailRoot(dataStore, root);
				String folderName = getProperty(propertyName(FtpProviders.ROOT), FtpProviders.DEFAULT_ROOT).trim();
				FileSource folder = mailRoot.getChild(folderName.isEmpty() ? FtpProviders.DEFAULT_ROOT : folderName);
				if (folder.getAbsolutePath().equals(mailRoot.getAbsolutePath())) {
					rootProblem = propertyName(FtpProviders.ROOT) + " must be a folder under the mail root, not the root itself";
					return;
				}
				setFtpRoot(folder);
				// (how the servers that share the store are let in: the store's own settings, claimed when the server prepares to start)
				setStoreSharing(MailLocks.sharing(mailRoot));
			} catch (IOException | RuntimeException e) {
				rootProblem = "can't open the mail store " + us.bringardner.parley.files.FileSourceFactory.safe(root == null ? dataStore : root) + ": " + e.getMessage();
			}
			useSuiteKeyStore();
			setRequireTls(getBooleanProperty(propertyName("requireTls"), true));
			setServerId(getProperty(propertyName("serverId")));
		}

		/** The suite's TLS key store, unless this server names one of its own */
		private void useSuiteKeyStore() {
			String keyStore = trimmed(getProperty(AbstractMailServer.MAIL_TLS_KEY_STORE_PROP));
			if (keyStore != null && getProperty(propertyName(Server.PROPERTY_KEY_STORE_NAME)) == null) {
				setKeyStoreFileName(keyStore);
				String password = getProperty(AbstractMailServer.MAIL_TLS_KEY_STORE_PASSWORD_PROP);
				if (password != null) {
					setKeyStorePassword(password);
				}
				setKeyStoreType(getProperty(AbstractMailServer.MAIL_TLS_KEY_STORE_TYPE_PROP, "PKCS12"));
			}
		}

		/** Only users with the {@code loginPermission} setting's permission log in, when it is set (the application's rule) */
		@Override
		public us.bringardner.parley.iam.AuthenticationResult authenticate(us.bringardner.parley.iam.Credential credential) {
			us.bringardner.parley.iam.AuthenticationResult result = super.authenticate(credential);
			us.bringardner.parley.iam.AuthenticationResult ret = FtpLogin.admit(requireUserRegistry(), getProperty(propertyName(LOGIN_PERMISSION)), credential, result);
			if (ret.getStatus() == us.bringardner.parley.iam.AuthenticationResult.Status.AUTHENTICATED && ret.getPrincipal() != null) {
				try {
					makeDomainFolder(ret.getPrincipal().getName());
				} catch (IOException | RuntimeException e) {
					logError("Can't make the folder of the domain of " + ret.getPrincipal().getName(), e);
				}
			}
			return ret;
		}

		/** The folder of a user's domain, made under the FTP server's root when it is missing (the primary domain's users work in the root, and its folder is in it) */
		private void makeDomainFolder(String user) throws IOException {
			int at = user == null ? -1 : user.lastIndexOf('@');
			if (at < 0 || at == user.length() - 1) {
				return;
			}
			String path = FtpFolders.domainFolder(
					getProperty(propertyName("primaryRoot")), getProperty(propertyName("domainRoot")), user.substring(at + 1));
			makeFolder(getFtpRoot(), path);
		}

		@Override
		protected void checkSettings(java.util.List<String> problems) {
			super.checkSettings(problems);
			if (rootProblem != null) {
				problems.add(rootProblem);
			}
			if (isSecure()) {
				String own = getKeyStoreFileName();
				if (own == null || own.trim().isEmpty()) {
					problems.add("implicit TLS needs a key store: set " + AbstractMailServer.MAIL_TLS_KEY_STORE_PROP
							+ " (for every mail server) or " + propertyName(Server.PROPERTY_KEY_STORE_NAME) + " (for this one)");
				}
			}
		}

		/**
		 * The mail root as the mail servers find it: the suite's DataStore (a path or a {@code filesource:} URL), the root a
		 * path inside it or a URL of its own; with no root the DataStore itself.
		 */
		private static FileSource openMailRoot(String dataStore, String root) throws IOException {
			FileSource store = dataStore == null ? null : open(dataStore);
			FileSource ret;
			if (root == null || root.isEmpty()) {
				ret = store;
			} else if (root.regionMatches(true, 0, "filesource:", 0, 11) || store == null) {
				ret = open(root);
			} else {
				String path = root.startsWith("/") ? root.substring(1) : root;
				ret = path.isEmpty() ? store : store.getChild(path);
			}
			if (!ret.exists()) {
				ret.mkdirs();
			}
			if (!ret.isDirectory()) {
				throw new IOException("It is not a directory");
			}
			return ret;
		}

		private static FileSource open(String text) throws IOException {
			return text.regionMatches(true, 0, "filesource:", 0, 11) ? FileSource.of(text)
					: us.bringardner.parley.files.FileSourceFactory.getDefaultFactory().createFileSource(text);
		}

		private static String trimmed(String s) {
			return s == null || s.trim().isEmpty() ? null : s.trim();
		}
	}

	/** Makes a folder ("/b.test", "/a/b") below a root when it is missing, one segment at a time so it works on any file system */
	static void makeFolder(FileSource root, String path) throws IOException {
		FileSource dir = root;
		for (String seg : path.split("/")) {
			if (seg.isEmpty()) {
				continue;
			}
			dir = dir.getChild(seg);
		}
		if (!dir.exists() && !dir.mkdirs()) {
			throw new IOException("Can't make the FTP folder " + dir.getAbsolutePath());
		}
	}

	static ServerMain.Service create(ServerContext context, String prefix, boolean secure, int port) {
		SuiteFtpServer server = new SuiteFtpServer(port, secure, prefix);
		if (context.users() != null) {
			server.useUsers(context.users());
		}
		return ServerMain.service(server, secure ? "FTP server (implicit TLS)" : "FTP server");
	}
}
