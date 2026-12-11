package us.bringardner.parley.mail.admin.users;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.PrincipalChanges;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.smtp.queue.DeliveryConfig;

/**
 * The aliases of parley-smtp, kept in the user registry: an alias is an attribute
 * ({@code alias.NAME=true}, {@link DeliveryConfig#ALIAS_PREFIX}) of each user or group that has it, so an alias goes
 * with its users, and the SMTP servers find it as mail arrives (no file to read again). Its members are the
 * users and groups that have it. An address outside the registry can't be a member: a user's {@code forward}
 * attribute sends the user's mail on.
 */
public final class AliasService {
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._%+\\-]{1,64}(@[A-Za-z0-9][A-Za-z0-9.\\-]{0,252})?");

	/** What reading an old aliases file moved, and what it couldn't */
	public static final class Imported {
		/** The aliases moved into the registry (name to the holders that got it) */
		public final Map<String, List<String>> moved = new LinkedHashMap<>();
		/** Members that are no user or group of the registry (so the alias lost them), by alias */
		public final Map<String, List<String>> skipped = new LinkedHashMap<>();
	}

	private final UserService users;

	public AliasService(UserService users) {
		this.users = users;
	}

	/** An alias's name as the attribute and the SMTP servers have it: lower case */
	static String normalize(String name) {
		return name.trim().toLowerCase(Locale.ROOT);
	}

	private static String attribute(String name) {
		return DeliveryConfig.ALIAS_PREFIX + normalize(name);
	}

	/**
	 * The aliases by name (lower case), in the registry's order: the names of the users and groups that have each.
	 *
	 * @throws UncheckedIOException when the registry can't answer now
	 */
	public Map<String, List<String>> list() {
		Map<String, List<String>> ret = new LinkedHashMap<>();
		try {
			for (ParleyPrincipal p : users.registry().findPrincipals("", UserRegistry.Kind.ANY, Integer.MAX_VALUE)) {
				if (p.getKind() == UserRegistry.Kind.DOMAIN) {
					continue;
				}
				for (String a : p.getAttributeNames()) {
					if (a.startsWith(DeliveryConfig.ALIAS_PREFIX) && "true".equalsIgnoreCase(String.valueOf(p.getAttribute(a)))) {
						ret.computeIfAbsent(a.substring(DeliveryConfig.ALIAS_PREFIX.length()), k -> new ArrayList<>()).add(p.getName());
					}
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return ret;
	}

	/** The user or group a member names (the name as it is, else a bare local part of an address), or null */
	private ParleyPrincipal resolve(String member, String alias) throws IOException {
		ParleyPrincipal p = resolve(member);
		int aliasAt = alias == null ? -1 : alias.lastIndexOf('@');
		if (p == null && member.indexOf('@') < 0 && aliasAt > 0) {
			// a bare name in an alias of a domain is that domain's user
			p = resolve(member + alias.substring(aliasAt));
		}
		return p;
	}

	private ParleyPrincipal resolve(String member) throws IOException {
		UserRegistry registry = users.registry();
		ParleyPrincipal p = registry.findPrincipal(member);
		int at = member.lastIndexOf('@');
		if ((p == null || p.getKind() == UserRegistry.Kind.DOMAIN) && at > 0 && registry.findDomain(member.substring(at + 1).toLowerCase(Locale.ROOT)) != null) {
			// an address at one of the registry's domains: a user of every domain is named by its local part
			p = registry.findPrincipal(member.substring(0, at));
		}
		return p == null || p.getKind() == UserRegistry.Kind.DOMAIN ? null : p;
	}

	/**
	 * Set an alias's members, adding the alias if it's new: the users and groups named have it, and every other
	 * one that had it doesn't any more.
	 *
	 * @param actor the administrator who changes it (the registry decides whether they may)
	 * @throws IllegalArgumentException when a member is no user or group of the registry, or the name isn't one
	 */
	public void put(ParleyPrincipal actor, String name, List<String> members) throws IOException {
		if (name == null || !NAME.matcher(name.trim()).matches()) {
			throw new IllegalArgumentException("An alias name is letters, digits and . _ % + -, optionally followed by @domain");
		}
		String attr = attribute(name);
		Set<String> want = new LinkedHashSet<>();
		for (String m : members == null ? Collections.<String>emptyList() : members) {
			if (m == null || m.trim().isEmpty()) {
				continue;
			}
			ParleyPrincipal p = resolve(m.trim(), name.trim());
			if (p == null) {
				throw new IllegalArgumentException("'" + m.trim() + "' is not a user or group here: an alias is made of the registry's users and groups"
						+ " (to send a user's mail to an address outside, set the user's forward)");
			}
			want.add(p.getName());
		}
		if (want.isEmpty()) {
			throw new IllegalArgumentException("An alias needs at least one member");
		}
		PrincipalChanges changes = new PrincipalChanges();
		List<String> current = holders(attr);
		for (String holder : current) {
			if (!want.contains(holder)) {
				changes.setAttribute(holder, attr, null);
			}
		}
		for (String w : want) {
			if (!current.contains(w)) {
				changes.setAttribute(w, attr, "true");
			}
		}
		if (!changes.isEmpty()) {
			users.applyChanges(actor, changes);
		} else {
			changes.clear();
		}
	}

	/** @return false when nothing had the alias */
	public boolean delete(ParleyPrincipal actor, String name) throws IOException {
		String attr = attribute(name);
		List<String> holders = holders(attr);
		if (holders.isEmpty()) {
			return false;
		}
		PrincipalChanges changes = new PrincipalChanges();
		for (String h : holders) {
			changes.setAttribute(h, attr, null);
		}
		users.applyChanges(actor, changes);
		return true;
	}

	private List<String> holders(String attr) throws IOException {
		List<String> ret = new ArrayList<>();
		for (ParleyPrincipal p : users.registry().findPrincipals("", UserRegistry.Kind.ANY, Integer.MAX_VALUE)) {
			if (p.getKind() != UserRegistry.Kind.DOMAIN && "true".equalsIgnoreCase(String.valueOf(p.getAttribute(attr)))) {
				ret.add(p.getName());
			}
		}
		return ret;
	}

	/**
	 * Move an old aliases file (lines like {@code sales: tony, jose@example.org}) into the registry, once: each
	 * member that is a user or group gets the alias; a member that is not (an address outside) can't be kept, and
	 * is reported. The file is left as it is.
	 *
	 * @return what moved and what couldn't; empty when the file isn't there
	 */
	public Imported importFile(FileSource file) throws IOException {
		Imported ret = new Imported();
		if (file == null || !file.isFile()) {
			return ret;
		}
		String text;
		try (InputStream in = file.getInputStream()) {
			text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		PrincipalChanges changes = new PrincipalChanges();
		for (Map.Entry<String, List<String>> e : DeliveryConfig.parseAliases(text).entrySet()) {
			String attr = attribute(e.getKey());
			Set<String> already = new LinkedHashSet<>(holders(attr));
			for (String m : e.getValue()) {
				ParleyPrincipal p = resolve(m, e.getKey());
				if (p == null) {
					ret.skipped.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(m);
				} else if (!already.contains(p.getName())) {
					changes.setAttribute(p.getName(), attr, "true");
					already.add(p.getName());
					ret.moved.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(p.getName());
				}
			}
		}
		if (!changes.isEmpty()) {
			users.applyChanges(us.bringardner.parley.iam.UserRegistry.SUPER_USER, changes); // no administrator is asking: this application does it
		}
		changes.clear();
		return ret;
	}
}
