package us.bringardner.parley.mail.admin.server;

import java.io.IOException;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.mail.server.AbstractMailServer;
import us.bringardner.parley.mqtt.MqttServer;
import us.bringardner.parley.net.server.AbstractNetServer;
import us.bringardner.parley.net.server.ServerMain;

/**
 * The MQTT broker a launcher can run ({@code parley.servers=...,mqtt}): one {@link MqttServer}, made from its own
 * configuration ({@code parley-mqtt.properties}, then the suite's {@code parley-mail.properties}), with the users the
 * launcher's servers share. It listens on {@code parley.mqtt.port} (1883) and on the {@code parley.mqtt.listeners}, so one
 * server can serve a plain port and a TLS port.
 * <p>
 * The broker keeps its data in the mail suite's store, in a folder of it ({@value #FOLDER_SETTING}, {@value #DEFAULT_FOLDER}
 * unless set), so there is nothing more to set up. A {@code parley.mqtt.dataStore} setting, when there is one, is used
 * as it is instead. A suite store shared by several hosts needs a folder of its own on each host (a broker holds its
 * folder's lock while it runs).
 *
 * @since 2.0.1
 */
public final class MqttProviders {

	/** The setting for the broker's folder in the suite's store */
	public static final String FOLDER_SETTING = MqttServer.PROPERTY_PREFIX + ".storeFolder";
	/** The folder in the suite's store when {@value #FOLDER_SETTING} isn't set */
	public static final String DEFAULT_FOLDER = "/mqtt";

	private MqttProviders() {
	}

	/** The MQTT broker: {@code mqtt} */
	public static final class Mqtt implements ServerProvider {

		@Override
		public String id() {
			return "mqtt";
		}

		@Override
		public String description() {
			return "MQTT broker";
		}

		@Override
		public ServerMain.Service create(ServerContext context) throws Exception {
			MqttServer server = new MqttServer() {
				@Override
				protected void settingsRead(boolean fromFile) throws IOException {
					super.settingsRead(fromFile);
					useSuiteSettings(this, context);
				}
			};
			if (context.users() != null) {
				server.setUserRegistry(context.users());
			}
			return ServerMain.service(server, "MQTT broker");
		}
	}

	/**
	 * Give the broker what the suite shares, for what it doesn't set itself: the folder of the suite's store as its data
	 * store, and the suite's TLS key store.
	 */
	static void useSuiteSettings(MqttServer server, ServerContext context) throws IOException {
		useSuiteStore(server, context);
		useSuiteKeyStore(server);
	}

	private static void useSuiteStore(MqttServer server, ServerContext context) throws IOException {
		if (trimmed(server.getProperty(MqttServer.PROPERTY_PREFIX + "." + AbstractNetServer.PROPERTY_DATA_STORE)) != null) {
			return; // its own data store wins
		}
		String store = trimmed(server.getProperty(SuiteStore.DATA_STORE));
		if (store == null) {
			return; // the server says it needs a place to keep its messages
		}
		String folder = trimmed(server.getProperty(FOLDER_SETTING));
		FileSource opened;
		try {
			opened = SuiteStore.open(store, folder == null ? DEFAULT_FOLDER : folder);
		} catch (IOException | RuntimeException e) {
			throw new IOException("Can't open the MQTT folder " + (folder == null ? DEFAULT_FOLDER : folder)
					+ " in the mail store: " + e.getMessage(), e);
		}
		server.setDataStore(opened);
		if (opened instanceof AutoCloseable) {
			context.onClose((AutoCloseable) opened);
		}
	}

	private static void useSuiteKeyStore(MqttServer server) {
		String keyStore = trimmed(server.getProperty(AbstractMailServer.MAIL_TLS_KEY_STORE_PROP));
		if (keyStore == null || server.getProperty(MqttServer.PROPERTY_PREFIX + ".keyStoreName") != null) {
			return;
		}
		server.setKeyStoreFileName(keyStore);
		String password = server.getProperty(AbstractMailServer.MAIL_TLS_KEY_STORE_PASSWORD_PROP);
		if (password != null) {
			server.setKeyStorePassword(password);
		}
		server.setKeyStoreType(server.getProperty(AbstractMailServer.MAIL_TLS_KEY_STORE_TYPE_PROP, "PKCS12"));
	}

	private static String trimmed(String s) {
		return s == null || s.trim().isEmpty() ? null : s.trim();
	}
}
