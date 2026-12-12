package us.bringardner.parley.mail.admin.domains;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Collection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.smtp.abuse.AccessList;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.mail.admin.FileRewrite;
import us.bringardner.parley.mail.admin.settings.PropertiesFile;
import us.bringardner.parley.mail.admin.settings.SettingsCatalog;
import us.bringardner.parley.mail.admin.settings.SettingsService;
import us.bringardner.parley.mail.admin.users.AliasService;
import us.bringardner.parley.mail.admin.users.UserRecord;
import us.bringardner.parley.mail.admin.users.UserService;
import us.bringardner.parley.smtp.dkim.DkimKeys;
import us.bringardner.parley.smtp.spam.NullSpamFilter;
import us.bringardner.parley.smtp.spam.Spam;
import us.bringardner.parley.smtp.spam.SpamProvider;
import us.bringardner.parley.smtp.spam.SpamProviders;

/**
 * The local domains: the domains in the user registry (a domain is a principal of its own kind there).
 * Adding and removing them, each one's users and aliases, its DKIM signing key (the domain's {@code dkim.selector} and {@code dkim.key} attributes) and the DNS records it
 * needs (MX, SPF, DKIM, DMARC).
 */
public final class DomainService {

	private static final Pattern DOMAIN = Pattern.compile("(?=.{1,253}$)([a-z0-9]([a-z0-9\\-]{0,61}[a-z0-9])?)(\\.[a-z0-9]([a-z0-9\\-]{0,61}[a-z0-9])?)*");
	private static final Pattern SELECTOR = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9\\-_]{0,62})");

	/** One entry of parley.mail.smtp.dkim.keys. */
	public static final class DkimEntry {
		public final String domain;
		public final String selector;
		public final String keyFile;

		DkimEntry(String domain, String selector, String keyFile) {
			this.domain = domain;
			this.selector = selector;
			this.keyFile = keyFile;
		}

		String format() {
			return domain + ":" + selector + ":" + keyFile;
		}
	}

	private final SettingsService settings;
	private final UserService users;
	private final AliasService aliases;
	private final FileSource dkimDir;

	/**
	 * @param dkimDir where new DKIM keys go while the queue has no folder (no mail root): the admin
	 *            home's dkim folder. Otherwise they go in the queue's own dkim folder, on the mail
	 *            root's file system, where parley-smtp's servers read them (see {@link #keyDirectory()}).
	 */
	public DomainService(SettingsService settings, UserService users, AliasService aliases, FileSource dkimDir) {
		this.settings = settings;
		this.users = users;
		this.aliases = aliases;
		this.dkimDir = dkimDir;
	}

	/**
	 * The local domains (A-labels, lower case): the registry's domains, in its order.
	 *
	 * @throws UncheckedIOException when the registry can't answer now
	 */
	public List<String> list() {
		Set<String> ret = new LinkedHashSet<>();
		try {
			for (ParleyPrincipal p : users.registry().findDomains()) {
				ret.add(normalize(p.getName()));
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return new ArrayList<>(ret);
	}

	/**
	 * Make the domains the queue's old {@code domains} setting names into domains of the user registry,
	 * once: a domain the registry has is left as it is. The setting is removed after, since the servers
	 * read the registry and not it. Nothing is done when the setting isn't there, or the registry can't keep a
	 * domain (a registry of another kind than the file registry here).
	 *
	 * @return the domains made
	 */
	public List<String> importQueueDomains() throws IOException {
		String old = settings.getEffective(SettingsCatalog.QUEUE_DOMAINS);
		List<String> made = new ArrayList<>();
		if (old == null || old.trim().isEmpty()) {
			return made;
		}
		UserRegistry registry = users.registry();
		List<String> have = list();
		PrincipalChanges changes = new PrincipalChanges();
		for (String d : old.split(",")) {
			String name = normalize(d);
			if (!name.isEmpty() && !have.contains(name) && !made.contains(name)) {
				changes.createDomain(name);
				made.add(name);
			}
		}
		if (!made.isEmpty()) {
			users.applyChanges(UserRegistry.SUPER_USER, changes); // no administrator is asking: this application does it
		}
		settings.set(SettingsCatalog.QUEUE_DOMAINS, null);
		return made;
	}

	public boolean isLocal(String domain) {
		return list().contains(normalize(domain));
	}

	/** The mail servers' host name (the SMTP server's own), or null: it isn't taken from the machine's name */
	private String hostname() {
		String h = settings.getEffective(SettingsCatalog.SMTP_HOSTNAME);
		return h == null || h.trim().isEmpty() ? null : h.trim();
	}

	/** A domain as an A-label in lower case. */
	public static String normalize(String domain) {
		String d = domain.trim();
		if (d.endsWith(".")) {
			d = d.substring(0, d.length() - 1);
		}
		try {
			return IDN.toASCII(d, IDN.ALLOW_UNASSIGNED).toLowerCase(Locale.ROOT);
		} catch (IllegalArgumentException e) {
			return d.toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * Add a local domain: a domain in the user registry.
	 *
	 * @param actor the administrator who adds it, or {@link UserRegistry#SUPER_USER} when this application does (the registry decides)
	 * @throws IllegalStateException when the registry doesn't let the administrator
	 */
	public void add(ParleyPrincipal actor, String domain) throws IOException {
		String d = normalize(domain == null ? "" : domain);
		if (!DOMAIN.matcher(d).matches() || !d.contains(".") && !d.equals("localhost")) {
			throw new IllegalArgumentException("'" + domain + "' is not a domain name");
		}
		List<String> list = list();
		if (list.contains(d)) {
			throw new IllegalArgumentException(d + " is already a local domain");
		}
		apply(actor, new PrincipalChanges().createDomain(d));
	}

	/** The domain's allow, deny and junk entries, as written ({@code deny example.org}); empty for none. */
	public List<String> accessList(String domain) {
		try {
			ParleyPrincipal p = users.registry().findDomain(normalize(domain));
			if (p == null) {
				throw new IllegalArgumentException(domain + " is not a local domain");
			}
			return AccessList.parse(p.getAttribute(AccessList.ATTRIBUTE)).toTexts();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Set the domain's allow, deny and junk list, which holds for every user of the domain whose own list says nothing
	 * about the message.
	 *
	 * @param entries one text each ({@code deny example.org}); an empty list takes them all away
	 * @throws IllegalArgumentException if an entry can't be read, or there are too many
	 */
	public void setAccessList(ParleyPrincipal actor, String domain, Collection<String> entries) throws IOException {
		String d = normalize(domain);
		ParleyPrincipal p = users.registry().findDomain(d);
		if (p == null) {
			throw new IllegalArgumentException(d + " is not a local domain");
		}
		String value = AccessList.parseStrict(entries).toAttribute();
		Object now = p.getAttribute(AccessList.ATTRIBUTE);
		if (value == null ? now == null : value.equals(String.valueOf(now))) {
			return;
		}
		apply(actor, new PrincipalChanges().setAttribute(p.getName(), AccessList.ATTRIBUTE, value));
	}

	/** Ask the registry, which decides whether the administrator may */
	private void apply(ParleyPrincipal actor, PrincipalChanges changes) throws IOException {
		users.applyChanges(actor, changes);
	}

	/**
	 * Remove a local domain. Its users and aliases stay (they get no mail until the domain is added
	 * again); its DKIM key goes with it (the key file is kept).
	 */
	public void remove(ParleyPrincipal actor, String domain) throws IOException {
		String d = normalize(domain);
		List<String> list = list();
		if (!list.remove(d)) {
			throw new IllegalArgumentException(d + " is not a local domain");
		}
		if (list.isEmpty()) {
			throw new IllegalArgumentException("The last local domain can't be removed");
		}
		apply(actor, new PrincipalChanges().delete(d));
		// its DKIM key and whether it is the primary domain go with it: they are attributes of the domain
		Map<String, String> changes = new LinkedHashMap<>();
		Map<String, String> spam = spamOverrides();
		if (spam.remove(d) != null) {
			changes.put(SettingsCatalog.QUEUE_SPAM_DOMAINS, formatSpam(spam));
		}
		if (!changes.isEmpty()) {
			settings.update(changes);
		}
	}

	/** The value of the spam override of a domain that has none: it follows the global choice. */
	public static final String SPAM_DEFAULT = "default";

	/** The spam overrides (lower case domain to "off" or a filter id), in the order of the setting. */
	private Map<String, String> spamOverrides() {
		Map<String, String> ret = new LinkedHashMap<>();
		String v = settings.getEffective(SettingsCatalog.QUEUE_SPAM_DOMAINS);
		if (v != null && !v.trim().isEmpty()) {
			ret.putAll(Spam.parseDomains(v));
		}
		return ret;
	}

	private static String formatSpam(Map<String, String> overrides) {
		List<String> parts = new ArrayList<>();
		for (Map.Entry<String, String> e : overrides.entrySet()) {
			parts.add(e.getKey() + ":" + e.getValue());
		}
		return parts.isEmpty() ? null : String.join(",", parts);
	}

	/** The spam override of a domain: {@value #SPAM_DEFAULT} (follow the global choice), "off" or a filter id. */
	public String spamOverride(String domain) {
		String v = spamOverrides().get(normalize(domain));
		return v == null ? SPAM_DEFAULT : v;
	}

	/** The filter id that checks a domain's mail ("off" if none): its override, else the global choice. */
	public String spamEffective(String domain) {
		String o = spamOverride(domain);
		if (!o.equals(SPAM_DEFAULT)) {
			return o;
		}
		String enabled = settings.getEffective(SettingsCatalog.SPAM_ENABLED);
		String provider = settings.getEffective(SettingsCatalog.SPAM_PROVIDER);
		if (enabled == null || !Boolean.parseBoolean(enabled.trim()) || provider == null || provider.trim().isEmpty()
				|| provider.trim().equalsIgnoreCase(NullSpamFilter.ID)) {
			return Spam.OFF;
		}
		return provider.trim().toLowerCase(Locale.ROOT);
	}

	/**
	 * Set the spam filter of a domain.
	 *
	 * @param filter {@value #SPAM_DEFAULT} (follow the global choice), "off" (or "none"), or the id of a filter
	 */
	public void setSpam(String domain, String filter) throws IOException {
		String d = normalize(domain);
		if (!isLocal(d)) {
			throw new IllegalArgumentException(d + " is not a local domain");
		}
		String f = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
		if (f.equals(NullSpamFilter.ID)) {
			f = Spam.OFF;
		}
		if (!f.equals(SPAM_DEFAULT) && !f.equals(Spam.OFF) && SpamProviders.get(f) == null) {
			throw new IllegalArgumentException("'" + filter + "' is not a spam provider (" + SPAM_DEFAULT + ", " + Spam.OFF + " or " + SpamProviders.ids() + ")");
		}
		Map<String, String> overrides = spamOverrides();
		if (f.equals(SPAM_DEFAULT)) {
			overrides.remove(d);
		} else {
			overrides.put(d, f);
		}
		settings.set(SettingsCatalog.QUEUE_SPAM_DOMAINS, formatSpam(overrides));
	}

	/** The DKIM keys of the domains that have one: the domain's dkim.selector and dkim.key attributes */
	public List<DkimEntry> dkimEntries() {
		List<DkimEntry> ret = new ArrayList<>();
		try {
			for (ParleyPrincipal p : users.registry().findDomains()) {
				Object selector = p.getAttribute(DKIM_SELECTOR);
				Object key = p.getAttribute(DKIM_KEY);
				if (selector != null && key != null) {
					ret.add(new DkimEntry(normalize(p.getName()), selector.toString().trim(), key.toString().trim()));
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return ret;
	}

	/** A domain's DKIM selector (an attribute of the domain; parley-smtp reads it) */
	public static final String DKIM_SELECTOR = "dkim.selector";
	/** A domain's DKIM private key file (an attribute of the domain; parley-smtp reads it) */
	public static final String DKIM_KEY = "dkim.key";
	/** The attribute of the primary domain: {@code true} */
	public static final String PRIMARY = "primary";

	public DkimEntry dkimFor(String domain) {
		String d = normalize(domain);
		for (DkimEntry k : dkimEntries()) {
			if (k.domain.equals(d)) {
				return k;
			}
		}
		return null;
	}

	/**
	 * Make a DKIM key of a domain's own and make it the domain's dkim.selector and dkim.key attributes (replacing the domain's
	 * key); mail from the domain is signed with it instead of the shared key. The key file goes
	 * in the queue's dkim folder (see {@link #keyDirectory()}), with the TXT record to publish next to it.
	 *
	 * @param type "rsa" (2048 bits) or "ed25519"
	 */
	public DkimEntry generateDkim(ParleyPrincipal actor, String domain, String selector, String type) throws IOException {
		String d = normalize(domain);
		if (!isLocal(d)) {
			throw new IllegalArgumentException(d + " is not a local domain");
		}
		if (selector == null || !SELECTOR.matcher(selector.trim()).matches()) {
			throw new IllegalArgumentException("A selector is letters, digits, - and _ (e.g. mail2026)");
		}
		String sel = selector.trim();
		String t = type == null || type.isEmpty() ? "rsa" : type.toLowerCase(Locale.ROOT);
		if (!t.equals("rsa") && !t.equals("ed25519")) {
			throw new IllegalArgumentException("The key type is rsa or ed25519");
		}
		KeyPair pair;
		try {
			pair = DkimKeys.generate(t);
		} catch (GeneralSecurityException e) {
			throw new IOException("Can't make a " + t + " key: " + e.getMessage(), e);
		}
		FileSource key = keyDirectory().getChild(d + "-" + sel + ".pem");
		// the folder's and the process's usual permissions (the SMTP servers, maybe another user in the
		// same group, read the key); a key file made again keeps its permissions and group
		FileRewrite.write(key, DkimKeys.toPem(pair.getPrivate()).getBytes(StandardCharsets.US_ASCII));
		FileRewrite.write(dnsFile(key), DkimKeys.dnsRecord(pair.getPublic()).getBytes(StandardCharsets.US_ASCII));
		DkimEntry e = new DkimEntry(d, sel, key.getAbsolutePath().replace('\\', '/'));
		ParleyPrincipal principal = users.registry().findDomain(d);
		String name = principal == null ? d : principal.getName();
		apply(actor, new PrincipalChanges().setAttribute(name, DKIM_SELECTOR, sel).setAttribute(name, DKIM_KEY, e.keyFile));
		return e;
	}

	private static FileSource dnsFile(FileSource key) throws IOException {
		return key.getParentFile().getChild(key.getName() + ".txt");
	}

	/**
	 * A key file dkim.keys names: on the file system parley-smtp's servers read it from, the mail
	 * root's (or the one a {@code filesource:} URL names)
	 */
	private FileSource keyFile(String path) throws IOException {
		return settings.onQueueFileSystem(path);
	}

	/**
	 * The folder new DKIM keys go in: the queue's {@code dkim} folder, on the mail root's file system,
	 * so every server that shares the store (a cluster's) reads the same keys; the admin home's dkim
	 * folder while there is no queue folder.
	 */
	private FileSource keyDirectory() throws IOException {
		PropertiesFile q = settings.getQueueFile();
		if (q == null) {
			return dkimDir;
		}
		FileSource ret = q.getFile().getParentFile().getChild("dkim");
		if (!ret.isDirectory() && !ret.mkdirs() && !ret.isDirectory()) {
			throw new IOException("Can't make the DKIM key folder " + ret.getAbsolutePath());
		}
		return ret;
	}

	private boolean keyFileExists(String path) {
		try {
			return keyFile(path).isFile();
		} catch (IOException e) {
			return false;
		}
	}

	private static String read(FileSource f, java.nio.charset.Charset charset) throws IOException {
		try (InputStream in = f.getInputStream()) {
			return new String(in.readAllBytes(), charset);
		}
	}

	/**
	 * The primary domain, the domain with the {@value #PRIMARY} attribute, or null when none has it.
	 *
	 * @throws UncheckedIOException when the registry can't answer now
	 */
	public String primaryDomain() {
		try {
			for (ParleyPrincipal p : users.registry().findDomains()) {
				if ("true".equalsIgnoreCase(String.valueOf(p.getAttribute(PRIMARY)))) {
					return normalize(p.getName());
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return null;
	}

	/**
	 * Make a local domain the primary domain: the one that has the attribute now doesn't, in the same change.
	 *
	 * @param actor the administrator, or {@link UserRegistry#SUPER_USER} when this application does it (the first user's domain)
	 */
	public void setPrimary(ParleyPrincipal actor, String domain) throws IOException {
		String d = normalize(domain == null ? "" : domain);
		ParleyPrincipal want = users.registry().findDomain(d);
		if (want == null) {
			throw new IllegalArgumentException(d + " is not a local domain");
		}
		if (d.equals(primaryDomain())) {
			return;
		}
		PrincipalChanges changes = new PrincipalChanges();
		for (ParleyPrincipal p : users.registry().findDomains()) {
			if (!p.getName().equals(want.getName()) && p.getAttribute(PRIMARY) != null) {
				changes.setAttribute(p.getName(), PRIMARY, null);
			}
		}
		changes.setAttribute(want.getName(), PRIMARY, "true");
		apply(actor, changes);
	}

	/**
	 * The domain whose key signs mail from every local domain without one of its own (parley-smtp):
	 * the primary domain while it has a key, else null.
	 */
	public String sharedDomain() {
		String p = primaryDomain();
		return p == null || dkimFor(p) == null ? null : p;
	}

	/** The shared key's entry, or null when no key is shared or the shared domain has none. */
	public DkimEntry sharedKey() {
		String s = sharedDomain();
		return s == null ? null : dkimFor(s);
	}

	/**
	 * Move what an older version kept in the queue's settings into the registry, once: the domains' DKIM keys
	 * ({@code dkim.keys}) become attributes of their domains, and the primary domain
	 * ({@code parley.mail.admin.primaryDomain}) the primary attribute of its domain (when no domain has it already).
	 * The settings are removed after, since the servers read the registry and not them; {@code dkim.shared} is
	 * dropped (the shared key is the primary domain's). A key of a domain the registry doesn't have is left out.
	 *
	 * @return what was moved, one line each, for the log
	 */
	public List<String> importQueueKeysAndPrimary() throws IOException {
		List<String> done = new ArrayList<>();
		String keys = settings.getEffective(SettingsCatalog.QUEUE_DKIM_KEYS);
		PrincipalChanges changes = new PrincipalChanges();
		if (keys != null && !keys.trim().isEmpty()) {
			for (String e : keys.split(",")) {
				String[] p = e.trim().split(":", 3);
				if (p.length != 3) {
					continue;
				}
				ParleyPrincipal d = users.registry().findDomain(normalize(p[0]));
				if (d == null) {
					done.add("the DKIM key of " + p[0].trim() + " was not kept: it is not a domain of the registry");
				} else if (d.getAttribute(DKIM_KEY) == null) {
					changes.setAttribute(d.getName(), DKIM_SELECTOR, p[1].trim()).setAttribute(d.getName(), DKIM_KEY, p[2].trim());
					done.add("the DKIM key of " + d.getName());
				}
			}
		}
		String primary = settings.getEffective(SettingsCatalog.ADMIN_PRIMARY_DOMAIN);
		if (primary != null && !primary.trim().isEmpty() && primaryDomain() == null) {
			ParleyPrincipal d = users.registry().findDomain(normalize(primary));
			if (d != null) {
				changes.setAttribute(d.getName(), PRIMARY, "true");
				done.add("the primary domain " + d.getName());
			}
		}
		if (!changes.isEmpty()) {
			users.applyChanges(UserRegistry.SUPER_USER, changes);
		}
		changes.clear();
		for (String old : new String[] { SettingsCatalog.QUEUE_DKIM_KEYS, SettingsCatalog.QUEUE_DKIM_SHARED, SettingsCatalog.ADMIN_PRIMARY_DOMAIN }) {
			if (settings.getEffective(old) != null && !settings.getEffective(old).trim().isEmpty()) {
				settings.set(old, null);
			}
		}
		return done;
	}

	/** The DKIM TXT record of a domain's key, or null if it can't be worked out. */
	public String dkimRecord(DkimEntry e) {
		try {
			FileSource key = keyFile(e.keyFile);
			FileSource txt = dnsFile(key);
			if (txt.isFile()) {
				return read(txt, StandardCharsets.US_ASCII).trim();
			}
			if (key.isFile()) {
				// (DkimKeys.privateKey(File) reads the PEM as US-ASCII: its text, read here)
				PrivateKey pk = DkimKeys.privateKey(read(key, StandardCharsets.US_ASCII));
				if (pk instanceof RSAPrivateCrtKey) {
					RSAPrivateCrtKey rsa = (RSAPrivateCrtKey) pk;
					PublicKey pub = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(rsa.getModulus(), rsa.getPublicExponent()));
					return DkimKeys.dnsRecord(pub);
				}
			}
		} catch (IOException | GeneralSecurityException | RuntimeException ex) {
			return null;
		}
		return null;
	}

	/** What the Domains page shows for a domain. */
	public Map<String, Object> describe(String domain) {
		String d = normalize(domain);
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("domain", d);
		String unicode = IDN.toUnicode(d, IDN.ALLOW_UNASSIGNED);
		if (!unicode.equals(d)) {
			m.put("unicode", unicode);
		}
		int userCount = 0;
		for (UserRecord u : users.list()) {
			if (d.equals(u.getDomain())) {
				userCount++;
			}
		}
		m.put("users", userCount);
		m.put("access", accessList(d));
		int aliasCount = 0;
		for (String a : aliases.list().keySet()) {
			int at = a.lastIndexOf('@');
			if (at > 0 && normalize(a.substring(at + 1)).equals(d)) {
				aliasCount++;
			}
		}
		m.put("aliases", aliasCount);
		DkimEntry k = dkimFor(d);
		String shared = sharedDomain();
		DkimEntry signing = k != null ? k : sharedKey();
		if (signing != null) {
			Map<String, Object> dk = new LinkedHashMap<>();
			dk.put("selector", signing.selector);
			dk.put("keyFile", signing.keyFile);
			dk.put("keyFileExists", keyFileExists(signing.keyFile));
			// own: the domain has a key of its own; shared: it's the key the others sign with
			dk.put("own", k != null);
			dk.put("shared", signing.domain.equals(shared));
			dk.put("domain", signing.domain);
			m.put("dkim", dk);
		}
		Map<String, Object> spam = new LinkedHashMap<>();
		spam.put("override", spamOverride(d));
		spam.put("effective", spamEffective(d));
		List<Map<String, String>> filters = new ArrayList<>();
		for (SpamProvider f : SpamProviders.all()) {
			if (!f.getId().equals(NullSpamFilter.ID)) {
				Map<String, String> fm = new LinkedHashMap<>();
				fm.put("id", f.getId());
				fm.put("label", f.getTitle());
				filters.add(fm);
			}
		}
		spam.put("filters", filters);
		m.put("spam", spam);
		m.put("dns", dnsRecords(d, k));
		return m;
	}

	/**
	 * The records to publish for a domain: with no key of its own, the shared key's record at its
	 * selector in this domain (with Parley DNS, from the shared zone).
	 */
	public List<Map<String, String>> dnsRecords(String d, DkimEntry k) {
		if (k == null) {
			k = sharedKey();
		}
		String host = hostname();
		List<Map<String, String>> ret = new ArrayList<>();
		ret.add(record("MX", d + ".", host == null ? "10 (set the host name on Settings > SMTP)" : "10 " + host + "."));
		ret.add(record("TXT", d + ".", "v=spf1 mx -all"));
		if (k != null) {
			String txt = dkimRecord(k);
			if (txt != null) {
				ret.add(record("TXT", k.selector + "._domainkey." + d + ".", txt));
			}
		}
		ret.add(record("TXT", "_dmarc." + d + ".", "v=DMARC1; p=none; rua=mailto:postmaster@" + d));
		return ret;
	}

	private static Map<String, String> record(String type, String name, String value) {
		Map<String, String> r = new LinkedHashMap<>();
		r.put("type", type);
		r.put("name", name);
		r.put("value", value);
		return r;
	}
}
