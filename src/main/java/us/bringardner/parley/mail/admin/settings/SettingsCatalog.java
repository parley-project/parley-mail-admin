package us.bringardner.parley.mail.admin.settings;

import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.BOOLEAN;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.CHOICE;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.DURATION;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.DURATIONS;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.LIST;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.NUMBER;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.PATH;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.PORT;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.SECRET;
import static us.bringardner.parley.mail.admin.settings.SettingDef.Type.TEXT;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import us.bringardner.parley.mail.admin.suite.ServiceId;
import us.bringardner.parley.smtp.spam.NullSpamFilter;
import us.bringardner.parley.files.ConnectionSetting;
import us.bringardner.parley.smtp.spam.SpamProvider;
import us.bringardner.parley.smtp.spam.SpamProviders;

/**
 * The settings the Settings page offers, in groups. The names are Parley 2.0.0's; the descriptions
 * and defaults follow the parley-smtp, parley-imap, parley-pop3, parley-mail and parley-core
 * READMEs. Settings that aren't listed here can still be set (the page's "Other settings").
 * <p>
 * Each server reads only its own settings, under its prefix ({@code parley.mail.submission.requireTls}
 * is the submission server's, {@code parley.mail.smtp.requireTls} the relay's), so a group of one
 * protocol's servers lists its settings once per server ({@link Group#servers}). The mail store and the
 * SMTP queue carry their own settings, in their own files: {@value #STORE_PREFIX}NAME is NAME in the
 * store's {@code .parley-store.properties}, {@value #QUEUE_PREFIX}NAME is NAME in the queue's
 * {@code queue.properties} ({@link SettingsService}).
 */
public final class SettingsCatalog {

	/** A group of settings: one tab of the Settings page. */
	public static final class Group {
		public final String id;
		public final String label;
		public final String description;
		public final List<SettingDef> settings = new ArrayList<>();
		/** The servers whose own settings the group has (each setting once per server), or empty */
		public final List<ServiceId> servers;

		Group(String id, String label, String description, ServiceId... servers) {
			this.id = id;
			this.label = label;
			this.description = description;
			this.servers = Collections.unmodifiableList(Arrays.asList(servers));
		}
	}

	/** The settings of the mail store's own file (.parley-store.properties in the mail root) */
	public static final String STORE_PREFIX = "store.";
	/** The settings of the SMTP queue's own file (queue.properties in the queue's folder) */
	public static final String QUEUE_PREFIX = "queue.";

	public static final String ROOT = "parley.mail.root";
	public static final String DATA_STORE = us.bringardner.parley.mail.admin.server.SuiteStore.DATA_STORE;
	/** The class of the user registry every server and this application make ({@code parley.iam.registry}) */
	public static final String REGISTRY = us.bringardner.parley.iam.UserRegistry.PROPERTY_REGISTRY;
	/** The users file of a file registry ({@code parley.iam.registry.file}) */
	public static final String REGISTRY_FILE = REGISTRY + ".file";
	/** The registry a new installation uses: parley-net's file registry */
	public static final String DEFAULT_REGISTRY = "us.bringardner.parley.net.server.FileUserRegistry";
	public static final String TLS_KEY_STORE = "parley.mail.tls.keyStore";
	public static final String TLS_KEY_STORE_PASSWORD = "parley.mail.tls.keyStorePassword";
	public static final String TLS_KEY_STORE_TYPE = "parley.mail.tls.keyStoreType";
	/** The relay's queue (a folder under the mail root, default {@value #DEFAULT_QUEUE}): the one the Queue tab and page show */
	public static final String SMTP_QUEUE = "parley.mail.smtp.queue";
	public static final String DEFAULT_QUEUE = ".smtp-queue";
	public static final String STORE_SHARING = STORE_PREFIX + "sharing";
	/**
	 * The mail servers' name: the SMTP server's own {@code hostname}, which the submission servers share unless
	 * they have one of their own. It is not the queue's (the queue's settings are shared by every machine that
	 * uses the store; the name is each machine's own).
	 */
	public static final String SMTP_HOSTNAME = ServiceId.SMTP.prefix + ".hostname";
	public static final String QUEUE_DOMAINS = QUEUE_PREFIX + "domains";
	public static final String QUEUE_ALIASES = QUEUE_PREFIX + "aliases";
	public static final String QUEUE_DKIM_KEYS = QUEUE_PREFIX + "dkim.keys";
	public static final String QUEUE_DKIM_SHARED = QUEUE_PREFIX + "dkim.shared";
	/** Whether incoming mail is checked for spam, and with which filter, for the domains without an override. */
	public static final String SPAM_ENABLED = ServiceId.SMTP.prefix + ".spam.enabled";
	public static final String SPAM_PROVIDER = ServiceId.SMTP.prefix + ".spam.provider";
	/** The overrides by recipient domain, domain:off or domain:filter, comma separated. */
	public static final String QUEUE_SPAM_DOMAINS = QUEUE_PREFIX + "spam.domains";
	/** Days of history the queue keeps (parley-smtp's QueueHistory). */
	public static final String QUEUE_HISTORY_DAYS = QUEUE_PREFIX + "historyDays";
	public static final String QUEUE_HISTORY = QUEUE_PREFIX + "history";
	public static final String QUEUE_HISTORY_DIRECTORY = QUEUE_PREFIX + "historyDirectory";
	public static final String QUEUE_HISTORY_FILE_SOURCE = QUEUE_PREFIX + "historyFileSource";
	public static final String ADMIN_AUTO_START = "parley.mail.admin.autoStart";
	/** The primary domain: its administrators manage every domain, other administrators only their own. */
	public static final String ADMIN_PRIMARY_DOMAIN = "parley.mail.admin.primaryDomain";
	/** One or more JMX service URLs of launcher processes; empty: the servers run in this application. */
	public static final String ADMIN_JMX_URL = "parley.mail.admin.jmxUrl";
	public static final String ADMIN_JMX_USER = "parley.mail.admin.jmxUser";
	public static final String ADMIN_JMX_PASSWORD = "parley.mail.admin.jmxPassword";
	/** A file whose first line is the JMX password (the parley-servers package makes it): used when the password isn't set */
	public static final String ADMIN_JMX_PASSWORD_FILE = "parley.mail.admin.jmxPasswordFile";
	public static final String ADMIN_LOG_FILES = "parley.mail.admin.logFiles";
	/** The TSIG key file (name algorithm secret per line) the DNS page signs its updates with */
	public static final String ADMIN_DNS_KEY_FILE = "parley.mail.admin.dnsKeyFile";
	/** The address the DNS page sends updates to, when it isn't the host of the DNS server's JMX address */
	public static final String ADMIN_DNS_HOST = "parley.mail.admin.dnsHost";
	public static final String ACL_RELOAD_INTERVAL = us.bringardner.parley.net.server.FileUserRegistry.PROP_RELOAD_INTERVAL;
	public static final String ADMIN_LOG_BUFFER = "parley.mail.admin.logBufferSize";
	public static final String ADMIN_LOG_FILE_SIZE = "parley.mail.admin.logFileSize";

	private static final ServiceId[] SMTP_SERVERS = { ServiceId.SMTP, ServiceId.SUBMISSION, ServiceId.SUBMISSIONS };

	private final Map<String, Group> groups = new LinkedHashMap<>();
	private final Map<String, SettingDef> byKey = new LinkedHashMap<>();

	public SettingsCatalog() {
		Group g = group("general", "General", "The mail store's place, the users and the settings every server shares.");
		add(g, ROOT, "Mail root", PATH, null,
				"Where the mail lives, inside the data store: one directory per user (or per domain/user), the SMTP queue (.smtp-queue) and DMARC report data. Shared by SMTP, IMAP and POP3. A path in the data store, or a filesource: URL; empty: the data store itself. Required unless there is a data store. The store's own settings are on the Store tab.");
		add(g, DATA_STORE, "Data store", TEXT, "the default (local files)",
				"Where the servers keep their data: a path on the default file system, or a filesource: URL for any other (a database, SFTP ...), which carries its connection settings; a password in it is a reference (@file:...). The mail root is a path inside it.");
		add(g, REGISTRY, "User registry", TEXT, null,
				"The class of the user registry every server and this application make: it reads its own settings. A file registry is us.bringardner.parley.net.server.FileUserRegistry.");
		add(g, REGISTRY_FILE, "Users file", PATH, null,
				"The users file of a file registry (parley-net's FileUserRegistry format), unless a server has a file of its own (its prefix.file). A file registry reads it again when it changes (Users page or not), within the time below.");
		add(g, ACL_RELOAD_INTERVAL, "Users file check", DURATION, "15s",
				"How often the servers look for changes to the users file (30s, 1m); 0: never (a restart reads it).");
		add(g, "parley.net.acl.maxConcurrentHashes", "Password checks at once", NUMBER, "the number of processors",
				"How many password hashes are checked at the same time (each takes about 0.1 s of a processor), so a flood of logins can't use every processor.");
		add(g, us.bringardner.parley.net.server.FileUserRegistry.PROP_HASH_WAIT, "Password check wait", DURATION, "30s",
				"How long a login waits for its turn to check a password before it fails.");

		g = group("store", "Store", "The mail store's own settings, in .parley-store.properties in the mail root: every server that uses the store reads them, so they can't disagree. A store without the file isn't used.");
		add(g, STORE_SHARING, "Sharing", CHOICE, null,
				"Required. off: one server at a time (a second is refused, in this process or another). host: several servers on this machine. cluster: several on any machines. The servers of one process count as several: the parley-mail service needs host.",
				"off", "host", "cluster");
		add(g, STORE_PREFIX + "lockDomain", "Lock domain", TEXT, "mail", "The name of the store's lock domain (parley-net locks); the same for every server.");
		add(g, STORE_PREFIX + "lockProvider", "Lock provider", TEXT, "auto",
				"How the store's locks are kept between servers: auto, region, lease or a class name (parley-net's README).");
		add(g, STORE_PREFIX + "allowUnsafe", "Allow unsafe locks", BOOLEAN, "false", "Allow a lock provider whose locks wouldn't reach every server.");

		g = group("tls", "TLS", "The key store for STARTTLS, STLS and implicit TLS. A service with a key store of its own (Listeners) uses that instead.");
		add(g, TLS_KEY_STORE, "Key store", PATH, null, "The key store file (e.g. made from a Let's Encrypt certificate). Without one, STARTTLS isn't offered and the implicit TLS services can't start.");
		add(g, TLS_KEY_STORE_PASSWORD, "Key store password", SECRET, null, "The key store's password.");
		add(g, TLS_KEY_STORE_TYPE, "Key store type", CHOICE, "PKCS12", "The key store's format.", "PKCS12", "JKS");
		add(g, "parley.core.forceTlsVersion", "Force TLS version", TEXT, null, "Allow only this TLS version (e.g. TLSv1.3). Empty: the JVM's defaults.");

		g = group("smtp", "SMTP", "Each SMTP server's own settings: choose the server. The host name is one for all of them.", SMTP_SERVERS);
		add(g, SMTP_HOSTNAME, "Host name", TEXT, null,
				"Required. The name in the greeting, EHLO, Received fields, bounces and reports: this machine's own, for the relay and (unless one is set for it) the submission servers. It must match the PTR record of the server's public address and the MX records.");
		perServer(g, "relayNetworks", "Relay networks", LIST, null,
				"Client networks that may send to other domains without logging in, e.g. 127.0.0.1/32,10.0.0.0/8.");
		perServer(g, "requireTls", "Require TLS", BOOLEAN, "false", "Offer AUTH, and accept MAIL, only after STARTTLS.");
		perServer(g, "maxNonMailCommands", "Commands that send no mail", NUMBER, "20", "A connection that sends more NOOP, RSET or VRFY than this since its last MAIL is closed. 0: no limit.");
		perServer(g, "maxMessageSize", "Largest message (bytes)", NUMBER, "52428800", "The SIZE limit.");
		perServer(g, "maxRecipients", "Recipients per message", NUMBER, "100", "More are refused (452).");
		perServer(g, "rate.userMessagesPerMinute", "Messages per minute, per logged-in user", NUMBER, "30", "A logged-in user who sends more is refused (450 4.7.1) and the refusal is logged. 0 means no limit.");
		perServer(g, "rate.userRecipientsPerMinute", "Recipients per minute, per logged-in user", NUMBER, "100", "A logged-in user who addresses more is refused (450 4.7.1). 0 means no limit.");
		perServer(g, "rate.userMessagesPerDay", "Messages per day, per logged-in user", NUMBER, "1000", "The same over 24 hours. 0 means no limit.");
		perServer(g, "rate.userRecipientsPerDay", "Recipients per day, per logged-in user", NUMBER, "2000", "The same over 24 hours. 0 means no limit.");
		perServer(g, "dnsbl.zones", "Block lists (DNSBL)", LIST, null,
				"DNS block lists to check every client address against when it connects, comma separated (e.g. zen.spamhaus.org). A listed client is refused (554 5.7.1). A list that can't be reached never blocks mail. Clients that may relay (a trusted network or a login) are not checked.");
		perServer(g, "rdns.require", "Require reverse DNS", BOOLEAN, "false", "Refuse MAIL (450 4.7.25) from a client address with no reverse name that resolves back to the address.");
		perServer(g, "helo.check", "Check the HELO name", BOOLEAN, "false", "Refuse a HELO/EHLO name that isn't a host name or address, or that claims to be this server or one of its domains (550 5.7.1).");
		perServer(g, "pregreet.delay", "Wait before the greeting", DURATION, "0 (off)", "Wait this long before the greeting and refuse a client that speaks meanwhile (a real server waits for the greeting; many spam tools don't), e.g. 2s.");
		perServer(g, "rate.connectionsPerMinute", "Connections per minute, per address", NUMBER, "0 (no limit)", "More connections from one address in a minute are refused (421 4.7.0). Clients that may relay are not limited.");
		perServer(g, "rate.maxConcurrent", "Connections at once, per address", NUMBER, "0 (no limit)", "More connections open at the same time from one address are refused (421 4.7.0).");
		perServer(g, "rate.messagesPerMinute", "Messages per minute, per address", NUMBER, "0 (no limit)", "More messages from one client address in a minute are refused (450 4.7.1). Clients that may relay are not limited.");
		perServer(g, "rate.recipientsPerMinute", "Recipients per minute, per address", NUMBER, "0 (no limit)", "More recipients from one client address in a minute are refused (450 4.7.1).");
		perServer(g, "checks.logOnly", "Only log failed checks", BOOLEAN, "false", "A failed check above (block list, reverse DNS, HELO, pregreet, the rate limits) is logged but nothing is refused, to try a new rule on live mail first.");
		perServer(g, "timeout", "Idle timeout", DURATION, "5m", "Sessions idle this long are closed. RFC 5321 requires at least 5 minutes.");
		perServer(g, "maxHops", "Most Received fields", NUMBER, "100", "A message with more counts as a loop and is refused.");

		g = group("queue", "Queue", "The SMTP queue's own settings, in queue.properties in its folder: every SMTP server that uses the queue reads them when it starts, so they can't disagree about how mail is delivered. A queue without the file isn't used.");
		add(g, QUEUE_DOMAINS, "Local domains", LIST, null, "No longer read: the local domains are the domains in the user registry, managed on the Domains page. A value here is made into domains once, when this application starts, and then removed.");
		add(g, QUEUE_ALIASES, "Aliases file", PATH, null, "No longer read: the aliases are attributes of the users and groups in the user registry, managed on the Aliases page. A file named here is moved into the registry once, when this application starts, and then the setting is removed.");
		add(g, QUEUE_PREFIX + "postmaster", "Postmaster", TEXT, "postmaster", "The user who receives postmaster mail.");
		add(g, QUEUE_PREFIX + "resolver", "MX resolver", CHOICE, "jdk",
				"jdk: the JDK's DNS. parley-dns: parley-dns with the DNS servers below, or from the root servers if there are none. parley-dns-iterative: parley-dns from the root servers.",
				"jdk", "parley-dns", "parley-dns-iterative");
		add(g, QUEUE_PREFIX + "dnsServers", "DNS servers", LIST, "the root servers", "Forwarders for parley-dns, comma separated; without them parley-dns resolves from the root servers. The checks of incoming mail use the same.");
		add(g, QUEUE_PREFIX + "preferIpv6", "Prefer IPv6", BOOLEAN, "false", "With parley-dns: try mail hosts' IPv6 addresses first.");
		add(g, QUEUE_PREFIX + "tls", "STARTTLS to other servers", CHOICE, "opportunistic", "none, opportunistic or required.", "none", "opportunistic", "required");
		add(g, QUEUE_PREFIX + "remotePort", "Other servers' port", PORT, "25", "The port of other mail servers.");
		add(g, QUEUE_PREFIX + "smartHost", "Smart host", TEXT, null,
				"The host name of a server (your provider's) that sends all outgoing mail; its port is the next setting. Many networks block outgoing port 25.");
		add(g, QUEUE_PREFIX + "smartHost.port", "Smart host port", PORT, "587", "The smart host's port.");
		add(g, QUEUE_PREFIX + "smartHost.user", "Smart host user", TEXT, null, "The user for the smart host.");
		add(g, QUEUE_PREFIX + "smartHost.password", "Smart host password", TEXT, null,
				"Where the password is kept, never the password: @keychain:parley/smarthost (parley-credentials-keychain), @file:/etc/parley/smarthost.secret or @env:NAME.");
		add(g, QUEUE_PREFIX + "smartHost.auth", "Smart host SASL", LIST, "PLAIN", "SASL mechanisms for the smart host, best first, e.g. SCRAM-SHA-256,PLAIN.");
		add(g, QUEUE_PREFIX + "smartHost.tls", "Smart host TLS", CHOICE, "required", "TLS to the smart host.", "none", "opportunistic", "required");
		add(g, QUEUE_PREFIX + "workers", "Delivery threads", NUMBER, "4", "Messages delivered at the same time.");
		add(g, QUEUE_PREFIX + "retry", "Retry schedule", DURATIONS, "1m,5m,15m,30m,1h,2h", "The waits between attempts after a temporary failure, comma separated; the last repeats.");
		add(g, QUEUE_PREFIX + "delayWarning", "Delay warning", DURATION, "4h", "The sender is told the message is delayed after this long.");
		add(g, QUEUE_PREFIX + "maxAge", "Give up after", DURATION, "5d", "The message is returned to the sender after this long.");
		add(g, QUEUE_HISTORY, "Keep SMTP history", BOOLEAN, "true", "The queue writes the history the SMTP History page shows.");
		add(g, QUEUE_HISTORY_DIRECTORY, "SMTP history folder", PATH, "<mail root>/.smtp-history", "Where the queue writes it.");
		add(g, QUEUE_HISTORY_FILE_SOURCE, "SMTP history file system", TEXT, "<mail root's>",
				"The file system of the history folder, a type id such as FileProxy (local disk). Needs the history folder. Use FileProxy when the mail is in a database.");
		add(g, QUEUE_HISTORY_DAYS, "Keep SMTP history (days)", NUMBER, "30", "Older history files are deleted; 0 keeps every day.");
		add(g, QUEUE_DKIM_KEYS, "DKIM keys", LIST, null, "No longer read: a domain's key is its dkim.selector and dkim.key attributes in the user registry, made on the Domains page. A value here is moved onto the domains once, when this application starts, and then removed.");
		add(g, QUEUE_DKIM_SHARED, "Shared DKIM key", TEXT, null,
				"No longer read: the key of the primary domain signs mail from every domain without one of its own.");
		add(g, QUEUE_PREFIX + "dkim.headers", "DKIM signed fields", LIST, "From, To, Cc, Subject, Date, Message-ID, MIME and List-* fields", "Fields to sign, comma separated (From is required).");
		add(g, QUEUE_PREFIX + "arc.seal", "ARC seal", BOOLEAN, "true", "Seal received mail that is forwarded (when a DKIM key fits the seal domain).");
		add(g, QUEUE_PREFIX + "arc.domain", "ARC domain", TEXT, null, "The d= of our ARC seals; none: no seal.");
		add(g, QUEUE_PREFIX + "arc.trustedSealers", "Trusted ARC sealers", LIST, null, "Domains whose passing ARC chains override a DMARC failure.");
		add(g, QUEUE_PREFIX + "dmarc.aggregateReports", "DMARC aggregate reports", BOOLEAN, "false", "Send rua= reports to the domains that ask for them.");
		add(g, QUEUE_PREFIX + "dmarc.failureReports", "DMARC failure reports", BOOLEAN, "false", "Send ruf= reports.");
		add(g, QUEUE_PREFIX + "dmarc.reportEmail", "Report sender", TEXT, null, "The reports' From address; required with reports.");
		add(g, QUEUE_PREFIX + "dmarc.reportOrgName", "Reporting organization", TEXT, null, "The org_name of the reports; required with reports.");
		add(g, QUEUE_PREFIX + "dmarc.reportInterval", "Report interval", DURATION, "24h", "How often aggregate reports go out.");
		add(g, QUEUE_PREFIX + "dmarc.maxFailureReportsPerHour", "Failure reports per hour", NUMBER, "10", "Per domain.");

		g = group("smtp-auth", "Authentication", "Each SMTP server's checks of incoming mail: DKIM, SPF, DMARC and ARC (signing and sealing outgoing mail is the queue's).", SMTP_SERVERS);
		perServer(g, "dkim.verify", "Verify DKIM", BOOLEAN, "true", "Verify the signatures of incoming mail.");
		perServer(g, "spf.check", "Check SPF", BOOLEAN, "true", "Check SPF for incoming mail.");
		perServer(g, "spf.rejectFail", "Refuse SPF fail", BOOLEAN, "false", "Refuse MAIL FROM when SPF says fail (550 5.7.23).");
		perServer(g, "dmarc.check", "Check DMARC", BOOLEAN, "true", "Check DMARC for incoming mail.");
		perServer(g, "dmarc.enforce", "Enforce DMARC", BOOLEAN, "false", "Refuse p=reject mail, deliver p=quarantine mail to Junk.");
		perServer(g, "dmarc.publicSuffixList", "Public suffix list", PATH, "the included copy", "A newer public_suffix_list.dat.");
		perServer(g, "arc.verify", "Verify ARC", BOOLEAN, "true", "Validate the ARC chains of incoming mail.");

		g = groups.get("smtp");
		// Spam: the SMTP server that receives mail from other servers checks it (the others' users have logged in). The providers
		// are found at run time (SpamProviders), and each one's settings are shown while it is the one chosen.
		smtpOnly(g, "spam.enabled", "Check for spam", BOOLEAN, "false",
				"Check mail from other servers (not your users' own) with the spam provider below. A domain can override this on the Domains page. A provider that is down never stops mail: it is delivered unscored.");
		List<String> ids = new ArrayList<>();
		List<String> titles = new ArrayList<>();
		List<String> help = new ArrayList<>();
		for (SpamProvider p : SpamProviders.all()) {
			ids.add(p.getId());
			titles.add(p.getTitle());
			help.add(p.getDescription());
		}
		smtpOnly(g, "spam.provider", "Spam provider", CHOICE, NullSpamFilter.ID,
				"The scanner used where a domain has no override. The list is what this installation has (plugins add more); its settings appear below once chosen.",
				ids.toArray(new String[0])).withOptionInfo(titles, help);
		smtpOnly(g, "spam.rejectScore", "Refuse from score", NUMBER, "the provider's own decision",
				"Messages scored at or above this are refused (550). When this or the next is set, scores decide and the provider's own action is ignored.").hideWhen(SPAM_PROVIDER, NullSpamFilter.ID);
		smtpOnly(g, "spam.quarantineScore", "Junk from score", NUMBER, "the provider's own decision", "Messages scored at or above this go to the Junk mailbox.").hideWhen(SPAM_PROVIDER, NullSpamFilter.ID);
		smtpOnly(g, "spam.maxSize", "Largest message checked (bytes)", NUMBER, "2097152", "Larger messages are not sent to the provider.").hideWhen(SPAM_PROVIDER, NullSpamFilter.ID);
		smtpOnly(g, "spam.timeout", "Provider timeout", DURATION, "5s", "A provider that takes longer is skipped and the message delivered.").hideWhen(SPAM_PROVIDER, NullSpamFilter.ID);
		for (SpamProvider p : SpamProviders.all()) {
			for (ConnectionSetting cs : p.getSettings()) {
				SettingDef.Type type;
				switch (cs.kind()) {
				case INTEGER:
					type = NUMBER;
					break;
				case DURATION:
					type = DURATION;
					break;
				case BOOLEAN:
					type = BOOLEAN;
					break;
				case SECRET:
				case MULTILINE_SECRET:
					type = SECRET;
					break;
				case LOCAL_FILE:
					type = PATH;
					break;
				case CHOICE:
					type = CHOICE;
					break;
				default:
					type = TEXT;
				}
				SettingDef d = smtpOnly(g, "spam." + p.getId() + "." + cs.key(), cs.label(), type,
						cs.defaultValue().isEmpty() ? null : cs.defaultValue(), cs.description(), cs.choices().toArray(new String[0]));
				d.showWhen(SPAM_PROVIDER, p.getId());
				if (cs.advanced()) {
					d.asAdvanced();
				}
			}
		}

		add(groups.get("queue"), QUEUE_SPAM_DOMAINS, "Spam overrides by domain", LIST, null,
				"domain:off or domain:provider, comma separated: the queue's, so every SMTP server sees it. Managed on the Domains page.");

		g = group("imap", "IMAP", "Each IMAP server's own settings: choose the server.", ServiceId.IMAP, ServiceId.IMAPS);
		perServer(g, "requireTls", "Require TLS", BOOLEAN, "false", "Refuse LOGIN and AUTHENTICATE until STARTTLS.");
		perServer(g, "maxIdleTime", "Idle timeout", DURATION, "30m", "Idle sessions are closed. RFC 9051 requires at least 30 minutes.");
		perServer(g, "appendLimit", "Largest APPEND (bytes)", NUMBER, "104857600", "Larger messages get NO [TOOBIG].");
		perServer(g, "defaultMailboxes", "Default mailboxes", BOOLEAN, "true", "Create Sent, Drafts, Trash, Junk and Archive for new users.");

		g = group("pop3", "POP3", "Each POP3 server's own settings: choose the server.", ServiceId.POP3, ServiceId.POP3S);
		perServer(g, "requireTls", "Require TLS", BOOLEAN, "false", "Refuse USER, PASS, APOP and AUTH until STLS.");
		perServer(g, "maxIdleTime", "Idle timeout", DURATION, "10m", "Idle sessions are closed. RFC 1939 requires at least 10 minutes.");
		perServer(g, "utf8Downgrade", "UTF-8 for old clients", CHOICE, "surrogate",
				"What a client that didn't send UTF8 gets for a message with UTF-8 headers: the RFC 6858 surrogate, or reject.", "surrogate", "reject");

		g = group("ftp", "FTP", "Each FTP server's own settings: choose the server. FTP uses the mail suite's users (log in as name@domain), local domains and store: each user's files are in the store, in the folder <root>/<domain>/<name>, or in the roots below.", ServiceId.FTP, ServiceId.FTPS);
		perServer(g, "requireTls", "Require TLS", BOOLEAN, "true", "Refuse USER and PASS until AUTH TLS (or on implicit TLS): the mail passwords never cross the network in the clear. Needs a key store.");
		perServer(g, "root", "Folder in the store", TEXT, ".ftp", "The folder under the mail root that holds the users' folders. Hidden by default, so it is no maildrop.");
		perServer(g, "loginPermission", "Permission to log in", TEXT, "every mail user of a local domain", "Only users who have this permission may log in, for example admin.");
		perServer(g, "primaryRoot", "Primary domain's root", TEXT, "the user's folder in the store", "The root of the primary domain's users, a path in the mail store's file system (the one email uses), for example /ftp. Set it with the other domains' root; a root that is missing is made when its user logs in.");
		perServer(g, "domainRoot", "Other domains' root", TEXT, "the user's folder in the store", "The root of the other domains' users, {domain} and {name} filled in, for example /ftp/{domain}. Set it with the primary domain's root.");
		perServer(g, "externalAddress", "External address", TEXT, "the address the client connected to", "The address passive replies name, for a server behind address translation (a cloud host's public address).");
		perServer(g, "passiveMinPort", "Lowest passive port", PORT, "10333", "Data connections use ports from this one up. The same for every FTP server.");
		perServer(g, "passiveMaxPort", "Highest passive port", PORT, "65333", "Data connections use ports up to this one. Open this range in the firewall.");
		perServer(g, "uploadMode", "Upload mode", CHOICE, "atomic", "atomic: an upload replaces the file only when it is complete. inPlace: it goes into the file, so a broken upload can be resumed.", "atomic", "inPlace");
		perServer(g, "dataTimeout", "Data timeout", DURATION, "10m", "A transfer that moves no data for this long is aborted.");
		perServer(g, "serverId", "Server id", TEXT, "from its name and port", "This server's id among those sharing the store.");

		g = group("mqtt", "MQTT", "The MQTT broker's own settings. Its data is kept in a folder of the mail store. A TLS port is added as a listener (parley.mqtt.listeners, e.g. tls,8883,,true) and needs a key store.", ServiceId.MQTT);
		perServer(g, "storeFolder", "Folder in the store", TEXT, "/mqtt", "The folder of the mail store that holds the broker's data. A store shared by several hosts needs a folder of its own on each host, for example /mqtt-mx2.");
		perServer(g, "allowAnonymous", "Allow anonymous clients", BOOLEAN, "false", "Let a client connect without a user name.");
		perServer(g, "protocolVersions", "Protocol versions", CHOICE, "both", "The MQTT versions a client may ask for.", "both", "3.1.1", "5.0");
		perServer(g, "sessionExpiry", "Session expiry", DURATION, "7d", "How long a client may be offline before its session is deleted.");
		perServer(g, "maxInflight", "Most messages in flight", NUMBER, "20", "QoS 1 and 2 messages sent to one client and not yet acknowledged.");
		perServer(g, "maxQueuedMessages", "Most queued messages", NUMBER, "1000", "QoS 1 and 2 messages held for one offline client.");
		perServer(g, "queueFullPolicy", "When a queue is full", CHOICE, "dropOldest", "What happens to a message for a client whose queue is full.", "dropOldest", "dropNewest", "reject");

		g = group("listeners", "Listeners", "Each service's own settings: its port and limits. Empty uses the default. Which services run is set on the Dashboard (Turn on, Turn off).");
		for (ServiceId s : ServiceId.values()) {
			String p = s.prefix + ".";
			String l = s.label + ": ";
			add(g, s.portProperty(), l + "port", PORT, Integer.toString(s.standardPort),
					s.description + "." + (s.secure ? " It needs a key store (the TLS page's or its own): without one it doesn't start." : ""));
			add(g, p + "bindAddress", l + "bind address", TEXT, "every address", "Listen on this address only.");
			add(g, p + "maxConnections", l + "most connections", NUMBER, "0 (no limit)", "Connections at once.");
			add(g, p + "maxConnectionsPerClient", l + "most connections per client", NUMBER, "0 (no limit)", "Connections at once from one address.");
			add(g, p + "allowedClients", l + "allowed clients", LIST, "everyone", "Addresses and networks allowed to connect, e.g. 127.0.0.1 10.0.0.0/8 ::1.");
			add(g, p + "maxLoginAttempts", l + "login attempts", NUMBER, "3", "Failed logins before the connection is closed.");
			add(g, p + "loginFailureDelay", l + "failed login delay", DURATION, "1s", "Delay before answering a failed login.");
			add(g, p + "loginBanFailures", l + "failed logins that ban an address", NUMBER, "10", "Failed logins from one address, over all its connections within the ban window, that ban it: its new connections are refused for the ban time. 0 means never ban.");
			add(g, p + "loginBanWindow", l + "ban window", DURATION, "10m", "How long a failed login counts towards a ban.");
			add(g, p + "loginBanTime", l + "ban time", DURATION, "15m", "How long a banned address is refused.");
			add(g, p + "loginBanLogOnly", l + "log bans only", BOOLEAN, "false", "Log the bans without refusing the banned address, to try the limits first.");
			add(g, p + "loginTimeLimit", l + "login time limit", DURATION, "0 (no limit)", "Time a connection has to log in.");
			add(g, p + "virtualThreads", l + "virtual threads", CHOICE, "AUTO", "Run sessions on virtual threads (Java 21).", "AUTO", "ON", "OFF");
			add(g, p + "keyStoreName", l + "key store", PATH, "the TLS page's", "A key store for this service only.");
			add(g, p + "keyStorePassword", l + "key store password", SECRET, null, "Its password.");
		}

		g = group("admin", "Admin", "This web application's own settings.");
		add(g, ADMIN_JMX_URL, "Servers' JMX address", LIST, "empty: the servers run in this application",
				"Where the servers run: empty runs them in this application (parley-net's launcher). One or more JMX service URLs, comma separated "
						+ "(service:jmx:rmi:///jndi/rmi://localhost:9010/jmxrmi), manage launcher processes run as services instead. They must read the settings files of this page.");
		add(g, ADMIN_JMX_USER, "JMX user", TEXT, null, "The user for the JMX addresses, if they need one.");
		add(g, ADMIN_JMX_PASSWORD, "JMX password", SECRET, null, "Its password.");
		add(g, ADMIN_JMX_PASSWORD_FILE, "JMX password file", PATH, null,
				"A file whose first line is the password (the parley-servers package makes /etc/parley/jmx/admin.password); used when the password above isn't set.");
		add(g, ADMIN_DNS_KEY_FILE, "DNS key file", PATH, null,
				"A TSIG key file (one 'name algorithm secret' per line) with a key the DNS server lets send updates (its parley.dns.updateKeys): "
						+ "the DNS page changes records with it. The parley-servers package makes /etc/parley/dns/admin.key.");
		add(g, ADMIN_DNS_HOST, "DNS server address", TEXT, "the host of its JMX address",
				"Where the DNS page sends record changes, when the DNS server doesn't listen on the host of its JMX address.");
		add(g, ADMIN_PRIMARY_DOMAIN, "Primary domain", TEXT, "the first administrator's domain",
				"Administrators of this domain manage every domain; an administrator of another domain manages only that domain's users, aliases and DKIM keys, and the queue and history of its mail. "
						+ "It is the primary attribute of the domain in the user registry: set when the first administrator is made (or, if no domain has it, from the first administrator in the users file).");
		add(g, ADMIN_AUTO_START, "Start services with the application", BOOLEAN, "true",
				"When the servers run in this application: start the services parley.servers lists (turned on on the Dashboard) when the web application starts.");
		add(g, ADMIN_LOG_BUFFER, "Log entries kept in memory", NUMBER, "5000", "The Logs page shows these.");
		add(g, ADMIN_LOG_FILE_SIZE, "Log file size (bytes)", NUMBER, "10485760", "The log file (logs/parley-mail.log in the admin home) is rotated at this size; 5 old files are kept.");
		add(g, ADMIN_LOG_FILES, "More log files", LIST, null,
				"Log files the Logs page shows besides its own, comma separated: the servers' (Logback's, set in /etc/parley/logback.xml; parley-NAME.log in the logs folder).");
	}

	private Group group(String id, String label, String description, ServiceId... servers) {
		Group g = new Group(id, label, description, servers);
		groups.put(id, g);
		return g;
	}

	private void add(Group g, String key, String label, SettingDef.Type type, String defaultValue, String description, String... options) {
		SettingDef d = new SettingDef(key, g.id, label, type, defaultValue, description, options);
		g.settings.add(d);
		byKey.put(key, d);
	}

	/** A setting only the SMTP server (port 25, mail from other servers) has */
	private SettingDef smtpOnly(Group g, String name, String label, SettingDef.Type type, String defaultValue, String description, String... options) {
		String key = ServiceId.SMTP.prefix + "." + name;
		SettingDef d = new SettingDef(key, g.id, ServiceId.SMTP.id(), label, type, defaultValue, description, options);
		g.settings.add(d);
		byKey.put(key, d);
		return d;
	}

	/** A setting each of the group's servers has, under its own prefix */
	private void perServer(Group g, String name, String label, SettingDef.Type type, String defaultValue, String description, String... options) {
		for (ServiceId s : g.servers) {
			String key = s.prefix + "." + name;
			SettingDef d = new SettingDef(key, g.id, s.id(), label, type, defaultValue, description, options);
			g.settings.add(d);
			byKey.put(key, d);
		}
	}

	public List<Group> getGroups() {
		return Collections.unmodifiableList(new ArrayList<>(groups.values()));
	}

	public SettingDef get(String key) {
		return byKey.get(key);
	}

	/** True for settings whose values are never sent to the browser. */
	public boolean isSecret(String key) {
		SettingDef d = byKey.get(key);
		if (d != null) {
			return d.getType() == SECRET;
		}
		String lower = key.toLowerCase(java.util.Locale.ROOT);
		return lower.contains("password") || lower.contains("secret");
	}

	/** True for the store's and the queue's own settings ({@value #STORE_PREFIX}NAME, {@value #QUEUE_PREFIX}NAME). */
	public static boolean isAssetKey(String key) {
		return key.startsWith(STORE_PREFIX) || key.startsWith(QUEUE_PREFIX);
	}
}
