package us.bringardner.parley.mail.admin.users;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import us.bringardner.parley.smtp.abuse.AccessList;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.StoredCredentialType;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.iam.permission.BasicParleyPermission;

/**
 * The mail suite's users, kept in the user registry the mail servers read (parley-iam), with
 * parley-mail-admin's own rules for them. The Users page, the admin logins and the other pages
 * read and change users only through this.
 * <p>
 * The registry is the application's own; its servers are given a read-only view of it. The registry is the authority:
 * a change is made with {@link UserRegistry#apply} on behalf of the administrator who asks, and the registry decides
 * whether that administrator may and which rules a change must meet (for example, that the last administrator stays).
 * Adding or changing a user is one {@link PrincipalChanges}, applied once, so a user is never half made.
 * <p>
 * The application's rules (the registry makes its own):
 * <ol>
 * <li>a password has at least {@value #MIN_PASSWORD_LENGTH} characters and no control characters;</li>
 * <li>a name is letters, digits and {@code . _ % + -}, optionally followed by {@code @domain}, and the
 * domain must be a local domain; names are kept in lower case, and a name someone types is
 * lower-cased before it is looked up;</li>
 * <li>a user of a domain gets the maildrop {@code domain/name} unless another is given;</li>
 * <li>a group is named with its domain ({@code sales@example.com}); putting a user in a group
 * that doesn't exist yet makes the group;</li>
 * </ol>
 * A turned-off user can't log in and gets no mail. Its groups are kept, shown and can be changed
 * while it is off (the registry's {@code findDirectGroups}); they count again when it is turned on.
 *
 * @since 2.0.0
 */
public final class UserService {

	public static final int MIN_PASSWORD_LENGTH = 8;
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._%+\\-]{1,64}(@[A-Za-z0-9][A-Za-z0-9.\\-]{0,252})?");
	private static final Pattern MAILDROP = Pattern.compile("[A-Za-z0-9._@%+\\-]+(/[A-Za-z0-9._@%+\\-]+)*");
	private static final Pattern PERMISSION = Pattern.compile("[A-Za-z0-9_\\-]+");

	/** Why a change is refused: the registry decided */
	public static final String NOT_ALLOWED = "the user registry doesn't allow this change";

	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final ReadOnlyUsers.Source source;
	private volatile Predicate<String> domainCheck = d -> true;
	private volatile java.util.function.Function<String, String> userRoots = d -> null;

	/**
	 * @param source gives the application's user registry, as it is now (it may be a new one when the settings change)
	 */
	public UserService(ReadOnlyUsers.Source source) {
		this.source = source;
	}

	/**
	 * The rule for a user's FTP folder: given the user's domain it returns the folder (a path below the FTP
	 * server's root), or null for none. The application owns the rule; the FTP server only reads the
	 * {@link UserRecord#USER_ROOT} attribute.
	 */
	public void setUserRoots(java.util.function.Function<String, String> rule) {
		this.userRoots = rule == null ? d -> null : rule;
	}

	private String userRootOf(String name) {
		int at = name.lastIndexOf('@');
		return at < 0 ? null : userRoots.apply(name.substring(at + 1));
	}

	/**
	 * Give every user that has no FTP folder the one the rule gives, on behalf of this administrator. A folder a user
	 * already has is never changed.
	 *
	 * @return how many users got one
	 */
	public int fillUserRoots(ParleyPrincipal actor) throws IOException {
		int count = 0;
		java.util.Map<String, String> wanted = new java.util.LinkedHashMap<>();
		for (UserRecord u : list()) {
			String root = userRootOf(u.getName()); // (the application's rule, asked before this service is locked)
			if (root != null) {
				wanted.put(u.getName(), root);
			}
		}
		synchronized (this) {
			PrincipalChanges changes = new PrincipalChanges();
			for (java.util.Map.Entry<String, String> e : wanted.entrySet()) {
				ParleyPrincipal p = find(registry(), e.getKey());
				if (p != null && p.getAttribute(UserRecord.USER_ROOT) == null) {
					changes.setAttribute(e.getKey(), UserRecord.USER_ROOT, e.getValue());
					count++;
				}
			}
			if (count > 0) {
				apply(actor, changes);
			}
		}
		if (count > 0) {
			fire();
		}
		return count;
	}

	/** Names with a domain must have one of these (the local domains). */
	public void setDomainCheck(Predicate<String> check) {
		this.domainCheck = check;
	}

	/** Called after a change. */
	public void addListener(Runnable r) {
		listeners.add(r);
	}

	// ------------------------------------------------------------------ the registry

	/**
	 * The application's user registry. Its servers are given a read-only view of it ({@link ReadOnlyUsers}).
	 *
	 * @throws IOException if the registry can't be made or used
	 */
	public UserRegistry registry() throws IOException {
		return source.get();
	}

	/** The administrator with this name, as the registry knows them, or null: who a change is made on behalf of. */
	public ParleyPrincipal principal(String name) throws IOException {
		return name == null ? null : registry().findPrincipal(name);
	}

	/** True when this administrator may change the users (else the Users page is read-only). */
	public boolean isEditable(ParleyPrincipal actor) {
		try {
			return registry().canModify(actor);
		} catch (IOException e) {
			return false;
		}
	}

	// ------------------------------------------------------------------ reading

	/**
	 * Every user, turned on or off, by name.
	 *
	 * @throws UncheckedIOException when the registry can't answer now (its cause is the
	 *             {@link IOException}, a {@code UserRegistryUnavailableException} when the registry
	 *             is unavailable)
	 */
	public synchronized List<UserRecord> list() {
		List<UserRecord> ret = new ArrayList<>();
		try {
			UserRegistry r = registry();
			for (ParleyPrincipal p : r.findPrincipals(null, UserRegistry.Kind.USER, 0)) {
				ret.add(record(r, p));
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e.getMessage(), e);
		}
		return ret;
	}

	/**
	 * The user with this name, turned on or off. The name is lower-cased first, as the pages save
	 * names; a name kept in another case (written outside these pages) is found as given.
	 *
	 * @return the user, or null if there is none
	 * @throws UncheckedIOException when the registry can't answer now (see {@link #list()})
	 */
	public synchronized UserRecord get(String name) {
		if (name == null || name.trim().isEmpty()) {
			return null;
		}
		String given = name.trim();
		String lower = given.toLowerCase(Locale.ROOT);
		try {
			UserRegistry r = registry();
			ParleyPrincipal p = find(r, lower);
			if (p == null && !lower.equals(given)) {
				p = find(r, given);
			}
			return p == null ? null : record(r, p);
		} catch (IOException e) {
			throw new UncheckedIOException(e.getMessage(), e);
		}
	}

	/** @return the user (turned on or off) with exactly this name, or null */
	private static ParleyPrincipal find(UserRegistry r, String name) throws IOException {
		for (ParleyPrincipal p : r.findPrincipals(name, UserRegistry.Kind.USER, 0)) {
			if (p.getName().equals(name)) {
				return p;
			}
		}
		return null;
	}

	/** The user as the pages show it, read from the registry. */
	private static UserRecord record(UserRegistry r, ParleyPrincipal p) throws IOException {
		String name = p.getName();
		List<String> permissions = new ArrayList<>();
		for (ParleyPermission grant : r.findGrants(p)) {
			// the pages show grants about the whole server (the only ones a users file keeps)
			if (grant.getResourceId() == null) {
				permissions.add(grant.getName());
			}
		}
		Object maildrop = p.getAttribute(UserRecord.MAILDROP);
		boolean enabled = r.isEnabled(p);
		// the groups the user was put in, turned off or not: what the page shows and changes
		Set<ParleyPrincipal> in = r.findDirectGroups(p);
		List<String> groups = new ArrayList<>();
		for (ParleyPrincipal g : in) {
			groups.add(g.getName());
		}
		boolean plainText = r.findStoredCredential(name, StoredCredentialType.PLAIN_TEXT) != null;
		boolean scram = r.findStoredCredential(name, StoredCredentialType.SCRAM_SHA_256) != null;
		Object forward = p.getAttribute(FORWARD);
		List<String> copies = new ArrayList<>();
		if (forward != null) {
			for (String a : forward.toString().split(";")) {
				if (!a.trim().isEmpty()) {
					copies.add(a.trim());
				}
			}
		}
		return new UserRecord(name, permissions, maildrop == null ? null : maildrop.toString(), groups, enabled, plainText, scram, copies,
				AccessList.parse(p.getAttribute(AccessList.ATTRIBUTE)).toTexts());
	}

	/**
	 * True if some user holds ADMIN, turned on or off. While none does, the first administrator
	 * can be made without logging in, so a turned-off administrator still counts.
	 */
	public boolean hasAdmin() {
		for (UserRecord u : list()) {
			if (u.hasPermission(UserRecord.ADMIN)) {
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------ changing

	/**
	 * Add a user, turned on, with no groups.
	 *
	 * @param maildrop the directory under the mail root, or null for the default ({@code domain/name}
	 *                 for a user with a domain, the name for one without)
	 */
	public void add(ParleyPrincipal actor, String name, char[] password, Collection<String> permissions, String maildrop) throws IOException {
		add(actor, name, password, permissions, maildrop, null, true);
	}

	/**
	 * Add a user: one change set (the user, its password, maildrop, permissions, groups and
	 * whether it is on), applied once.
	 *
	 * @param actor the administrator who adds the user, or {@link UserRegistry#SUPER_USER} when this application does (the registry decides)
	 * @param groups the user's groups (full names with their domain, sales@example.com), or null
	 *               for none; a group that doesn't exist is made; mailbox ACLs name a group as
	 *               {@code $sales@example.com}
	 * @param enabled false to add the user turned off
	 */
	public void add(ParleyPrincipal actor, String name, char[] password, Collection<String> permissions, String maildrop,
			Collection<String> groups, boolean enabled) throws IOException {
		List<String> grp = groups == null ? new ArrayList<>() : checkGroups(groups);
		String n = checkName(name);
		checkPassword(password);
		Set<String> perms = checkPermissions(permissions);
		String drop = checkMaildrop(maildrop);
		String root = userRootOf(n); // (the application's rule, asked before this service is locked)
		synchronized (this) {
			UserRegistry m = registry();
			if (get(n) != null) {
				throw new IllegalArgumentException("The user " + n + " already exists");
			}
			PrincipalChanges changes = new PrincipalChanges();
			changes.createUser(n);
			changes.setPassword(n, password);
			String value = drop == null ? defaultMaildrop(n) : drop;
			if (value != null) {
				changes.setAttribute(n, UserRecord.MAILDROP, value);
			}
			if (root != null) {
				changes.setAttribute(n, UserRecord.USER_ROOT, root);
			}
			for (String p : perms) {
				changes.grant(n, permission(p));
			}
			for (String g : grp) {
				joinGroup(m, changes, n, g);
			}
			if (!enabled) {
				changes.setEnabled(n, false);
			}
			apply(actor, changes);
		}
		fire();
	}

	/**
	 * Change a user's password, permissions or maildrop; null leaves that one as it is, and an
	 * empty maildrop means the default.
	 */
	public void update(ParleyPrincipal actor, String name, char[] password, Collection<String> permissions, String maildrop) throws IOException {
		update(actor, name, password, permissions, maildrop, null, null);
	}

	/**
	 * Change a user: one change set, applied once (nothing is written when nothing changes).
	 * A null argument leaves that part as it is.
	 *
	 * @param permissions the permissions the user is to hold (granted and revoked to match)
	 * @param maildrop the maildrop; empty for the default
	 * @param groups the groups the user is to be in (an empty list takes it out of every group); a
	 *            group that doesn't exist is made. A turned-off user's groups can be changed too.
	 * @param enabled true to turn the user on, false to turn it off
	 */
	public void update(ParleyPrincipal actor, String name, char[] password, Collection<String> permissions, String maildrop,
			Collection<String> groups, Boolean enabled) throws IOException {
		update(actor, name, password, permissions, maildrop, groups, enabled, null);
	}

	/** The attribute that holds the addresses a user's mail is copied to, separated by {@code ;} (what the SMTP queue reads). */
	public static final String FORWARD = "forward";
	/** The most addresses a user's mail is copied to (parley-mail-web gives a user the same limit). */
	public static final int MAX_FORWARDS = 5;

	private static final java.util.regex.Pattern ADDRESS = java.util.regex.Pattern.compile("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");

	/** The addresses as one attribute value (null for none); an administrator's list takes effect without a confirmation. */
	static String checkForward(String user, Collection<String> forward) {
		java.util.LinkedHashMap<String, String> seen = new java.util.LinkedHashMap<>();
		for (String raw : forward) {
			String a = raw == null ? "" : raw.trim();
			if (a.isEmpty()) {
				continue;
			}
			if (a.length() > 254 || !ADDRESS.matcher(a).matches()) {
				throw new IllegalArgumentException("'" + a + "' is not a mail address");
			}
			if (a.equalsIgnoreCase(user)) {
				throw new IllegalArgumentException("A user's mail can't be forwarded to the user's own address");
			}
			seen.putIfAbsent(a.toLowerCase(java.util.Locale.ROOT), a);
		}
		if (seen.size() > MAX_FORWARDS) {
			throw new IllegalArgumentException("At most " + MAX_FORWARDS + " forwarding addresses");
		}
		return seen.isEmpty() ? null : String.join(";", seen.values());
	}

	/**
	 * Change a user as {@link #update(ParleyPrincipal, String, char[], Collection, String, Collection, Boolean)}, and the
	 * addresses a copy of the user's mail is sent to.
	 *
	 * @param forward the addresses (an empty list takes them all away); null leaves them as they are
	 */
	public void update(ParleyPrincipal actor, String name, char[] password, Collection<String> permissions, String maildrop,
			Collection<String> groups, Boolean enabled, Collection<String> forward) throws IOException {
		update(actor, name, password, permissions, maildrop, groups, enabled, forward, null);
	}

	/**
	 * Change a user as {@link #update(ParleyPrincipal, String, char[], Collection, String, Collection, Boolean, Collection)},
	 * and the user's allow, deny and junk list.
	 *
	 * @param accessList the entries, one text each ({@code deny example.org}; an empty list takes them all away); null leaves them as they are
	 */
	public void update(ParleyPrincipal actor, String name, char[] password, Collection<String> permissions, String maildrop,
			Collection<String> groups, Boolean enabled, Collection<String> forward, Collection<String> accessList) throws IOException {
		String access = accessList == null ? null : AccessList.parseStrict(accessList).toAttribute();
		List<String> grp = groups == null ? null : checkGroups(groups);
		if (password != null) {
			checkPassword(password);
		}
		Set<String> perms = permissions == null ? null : checkPermissions(permissions);
		String drop = maildrop == null ? null : checkMaildrop(maildrop);
		synchronized (this) {
			UserRegistry m = registry();
			UserRecord u = get(name);
			if (u == null) {
				throw new IllegalArgumentException("No user " + name);
			}
			String n = u.getName();
			PrincipalChanges changes = new PrincipalChanges();
			if (password != null) {
				changes.setPassword(n, password);
			}
			if (perms != null) {
				for (String held : u.getPermissions()) {
					if (perms.stream().noneMatch(held::equalsIgnoreCase)) {
						changes.revoke(n, permission(held));
					}
				}
				for (String p : perms) {
					if (!u.hasPermission(p)) {
						changes.grant(n, permission(p));
					}
				}
			}
			if (maildrop != null) {
				String value = drop == null ? defaultMaildrop(n) : drop;
				String now = u.getMaildropAttribute();
				if (value == null ? now != null : !value.equals(now)) {
					changes.setAttribute(n, UserRecord.MAILDROP, value);
				}
			}
			if (forward != null) {
				String value = checkForward(n, forward);
				String now = u.getForward().isEmpty() ? null : String.join(";", u.getForward());
				if (value == null ? now != null : !value.equals(now)) {
					changes.setAttribute(n, FORWARD, value);
				}
			}
			if (accessList != null) {
				String now = u.getAccessList().isEmpty() ? null : String.join(";", u.getAccessList());
				if (access == null ? now != null : !access.equals(now)) {
					changes.setAttribute(n, AccessList.ATTRIBUTE, access);
				}
			}
			if (grp != null) {
				for (String g : u.getGroups()) {
					if (!grp.contains(g)) {
						changes.removeMember(g, n);
					}
				}
				for (String g : grp) {
					if (!u.getGroups().contains(g)) {
						joinGroup(m, changes, n, g);
					}
				}
			}
			if (enabled != null && enabled != u.isEnabled()) {
				changes.setEnabled(n, enabled);
			}
			if (changes.isEmpty()) {
				return;
			}
			apply(actor, changes);
		}
		fire();
	}

	/** Delete a user: its mail is kept. */
	public void delete(ParleyPrincipal actor, String name) throws IOException {
		synchronized (this) {
			UserRecord u = get(name);
			if (u == null) {
				throw new IllegalArgumentException("No user " + name);
			}
			apply(actor, new PrincipalChanges().delete(u.getName()));
		}
		fire();
	}

	/** Put the user in the group, making the group first when it doesn't exist. */
	private static void joinGroup(UserRegistry m, PrincipalChanges changes, String user, String group) throws IOException {
		ParleyPrincipal p = m.findPrincipal(group);
		if (p == null) {
			changes.createGroup(group);
		} else if (p.getKind() != UserRegistry.Kind.GROUP) {
			throw new IllegalArgumentException(group + " is a " + p.getKind().name().toLowerCase(java.util.Locale.ROOT) + ", not a group");
		}
		changes.addMember(group, user);
	}

	/**
	 * Apply the changes on behalf of the administrator, then wipe the passwords they hold. The registry decides
	 * whether the administrator may: when it refuses, nothing is changed.
	 */
	private void apply(ParleyPrincipal actor, PrincipalChanges changes) throws IOException {
		try {
			if (!registry().apply(actor, changes)) {
				throw new IllegalStateException(actor == null ? NOT_ALLOWED : actor.getName() + " may not change the users: " + NOT_ALLOWED);
			}
		} finally {
			changes.clear();
		}
	}

	/**
	 * Apply changes of the registry's principals (a domain's attributes, an alias) on behalf of an administrator,
	 * which the registry decides, or of this application itself ({@link UserRegistry#SUPER_USER}). The changes are
	 * wiped after.
	 *
	 * @throws IllegalStateException when the registry doesn't let the actor
	 */
	public void applyChanges(ParleyPrincipal actor, PrincipalChanges changes) throws IOException {
		try {
			if (!registry().apply(actor, changes)) {
				throw new IllegalStateException(actor == null ? NOT_ALLOWED
						: actor.getName() + " may not change the registry: " + NOT_ALLOWED);
			}
		} finally {
			changes.clear();
		}
	}

	private static ParleyPermission permission(String name) {
		return new BasicParleyPermission(name, null);
	}

	/** domain/name for a user of one domain; null (the name) for a user of every domain. */
	private static String defaultMaildrop(String name) {
		int at = name.lastIndexOf('@');
		return at < 0 ? null : name.substring(at + 1) + "/" + name.substring(0, at);
	}

	private void fire() {
		for (Runnable r : listeners) {
			r.run();
		}
	}

	// ------------------------------------------------------------------ the application's checks

	/**
	 * Check group names: each one with its domain (sales@example.com), as mailbox ACLs name them,
	 * and none of the users file's separators.
	 *
	 * @return the names, trimmed, without repeats
	 */
	public static List<String> checkGroups(Collection<String> groups) {
		List<String> ret = new ArrayList<>();
		for (String g : groups) {
			String n = g == null ? "" : g.trim();
			if (n.isEmpty()) {
				continue;
			}
			if (n.startsWith("$")) {
				n = n.substring(1);
			}
			int at = n.lastIndexOf('@');
			if (at <= 0 || at == n.length() - 1 || n.indexOf('@') != at) {
				throw new IllegalArgumentException("A group is named with its domain, like sales@example.com: " + g);
			}
			if (!n.matches("[^\\s,|=;$]+")) {
				throw new IllegalArgumentException("A group name can't have spaces or , | = ; $: " + g);
			}
			if (!ret.contains(n)) {
				ret.add(n);
			}
		}
		return ret;
	}

	private String checkName(String name) {
		if (name == null || !NAME.matcher(name.trim()).matches()) {
			throw new IllegalArgumentException("A user name is letters, digits and . _ % + -, optionally followed by @domain");
		}
		// lower case: SMTP finds a recipient by its address as written or in lower case
		String n = name.trim().toLowerCase(Locale.ROOT);
		int at = n.lastIndexOf('@');
		if (at > 0 && !domainCheck.test(n.substring(at + 1))) {
			throw new IllegalArgumentException(n.substring(at + 1) + " is not one of the local domains (add it on the Domains page first)");
		}
		return n;
	}

	private static void checkPassword(char[] password) {
		if (password == null || password.length < MIN_PASSWORD_LENGTH) {
			throw new IllegalArgumentException("A password needs at least " + MIN_PASSWORD_LENGTH + " characters");
		}
		for (char c : password) {
			if (c < ' ') {
				throw new IllegalArgumentException("A password can't contain control characters");
			}
		}
	}

	private static Set<String> checkPermissions(Collection<String> permissions) {
		Set<String> ret = new LinkedHashSet<>();
		if (permissions != null) {
			for (String p : permissions) {
				if (p == null || !PERMISSION.matcher(p.trim()).matches()) {
					throw new IllegalArgumentException("Invalid permission '" + p + "'");
				}
				ret.add(p.trim().toUpperCase(Locale.ROOT));
			}
		}
		return ret;
	}

	private static String checkMaildrop(String maildrop) {
		if (maildrop == null || maildrop.trim().isEmpty()) {
			return null;
		}
		String m = maildrop.trim();
		if (!MAILDROP.matcher(m).matches() || m.contains("..")) {
			throw new IllegalArgumentException("A maildrop is a path under the mail root, like example.com/tony");
		}
		return m;
	}
}
