package us.bringardner.parley.mail.admin.server;

import java.io.IOException;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.mail.server.AbstractMailServer;
import us.bringardner.parley.mail.store.MailLocks;
import us.bringardner.parley.net.lock.Sharing;
import us.bringardner.parley.net.server.AbstractNetServer;

/**
 * The mail suite's store as the mail servers find it, for the application: the DataStore
 * ({@value #DATA_STORE}, a path or a {@code filesource:} URL), the root ({@value #ROOT}, a path inside it or
 * a URL of its own; with no root the DataStore itself), and how the store is shared, which the application
 * tells the servers (the store's own file, {@code .parley-store.properties}, is the application's way of
 * keeping it for every server that uses the store).
 *
 * @since 2.0.0
 */
public final class SuiteStore {

	/** The suite's setting for the DataStore */
	public static final String DATA_STORE = AbstractMailServer.MAIL_PREFIX + "." + AbstractNetServer.PROPERTY_DATA_STORE;
	/** The suite's setting for the root */
	public static final String ROOT = AbstractMailServer.MAIL_ROOT_PROP;

	private SuiteStore() {
	}

	/** @return true if the text is a {@code filesource:} URL */
	public static boolean isUrl(String text) {
		return text != null && text.regionMatches(true, 0, "filesource:", 0, 11);
	}

	/**
	 * The text of a store as it may be shown: a URL without its query (which may hold a password).
	 *
	 * @param dataStore the DataStore setting, or null
	 * @param root      the root setting, or null
	 */
	public static String describe(String dataStore, String root) {
		String store = dataStore == null ? null : FileSourceFactory.safe(dataStore);
		String path = root == null ? null : FileSourceFactory.safe(root);
		if (store == null) {
			return path;
		}
		return path == null || path.isEmpty() ? store : store + " " + path;
	}

	/**
	 * The mail root, opened as the mail servers open it, and made if it isn't there.
	 *
	 * @param dataStore the DataStore setting (a path or a URL), or null for the default file system
	 * @param root      the root setting: a path inside the DataStore, or a URL; null or empty: the DataStore itself
	 * @throws IOException if it can't be opened (the message never holds a URL's query)
	 */
	public static FileSource open(String dataStore, String root) throws IOException {
		boolean hasStore = dataStore != null && !dataStore.isEmpty();
		FileSource ret;
		if (root != null && !root.isEmpty() && (isUrl(root) || !hasStore)) {
			ret = openText(root); // a URL names its own file system: the DataStore isn't opened for it
		} else if (!hasStore) {
			throw new IOException("The mail root isn't set (" + ROOT + ")");
		} else {
			FileSource store = openText(dataStore);
			String path = root == null ? "" : root.startsWith("/") ? root.substring(1) : root;
			ret = path.isEmpty() ? store : store.getChild(path);
		}
		try {
			if (!ret.exists() && !ret.mkdirs()) {
				throw new IOException("Can't make it");
			}
			if (!ret.isDirectory()) {
				throw new IOException("It is not a directory");
			}
		} catch (RuntimeException e) {
			throw new IOException(e.getMessage() != null ? e.getMessage() : e.toString(), e);
		}
		return ret;
	}

	private static FileSource openText(String text) throws IOException {
		try {
			return isUrl(text) ? FileSource.of(text) : FileSourceFactory.getDefaultFactory().createFileSource(text);
		} catch (RuntimeException e) {
			throw new IOException(e.getMessage() != null ? e.getMessage() : e.toString(), e);
		}
	}

	/**
	 * The sharing the store's file says, or null when the store has none (the servers then assume host).
	 */
	public static Sharing sharingOf(FileSource root) {
		try {
			FileSource f = root.getChild(MailLocks.STORE_SETTINGS_FILE);
			return f != null && f.isFile() ? MailLocks.sharing(root) : null;
		} catch (IOException | RuntimeException e) {
			return null; // the server says what is wrong with the store when it starts
		}
	}

	/**
	 * Tell a mail server how its store is shared, from the store's file, unless the application or a setting
	 * ({@code sharedStore}) already told it. Called when the server has read its settings.
	 */
	public static void tell(AbstractMailServer server) {
		if (server.isStoreSharingTold()) {
			return;
		}
		String root = trimmed(server.getProperty(ROOT));
		String store = trimmed(server.getProperty(DATA_STORE));
		if (root == null && store == null) {
			return;
		}
		try {
			Sharing sharing = sharingOf(open(store, root));
			if (sharing != null) {
				server.setStoreSharing(sharing);
			}
		} catch (IOException | RuntimeException e) {
			// the server reports the store when it starts
		}
	}

	private static String trimmed(String s) {
		return s == null || s.trim().isEmpty() ? null : s.trim();
	}
}
