package us.bringardner.parley.mail.admin;

import java.io.IOException;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.UserRegistry;
import us.bringardner.parley.mail.admin.users.UserService;
import us.bringardner.parley.net.server.FileUserRegistry;

/** Makes a {@link UserService} over a users file, the way the application does over its registry. The registry reads the file lazily (no thread, nothing to close). */
public final class TestUsers {

	private TestUsers() {
	}

	public static UserService service(FileSource file) throws IOException {
		FileUserRegistry registry = new FileUserRegistry();
		registry.initialize(file);
		return new UserService(() -> registry);
	}

	/** The principal that acts: the first enabled user who may administer, or the super user (the application) while there is none, as when the application makes its first user */
	public static ParleyPrincipal actor(UserService users) throws IOException {
		for (var record : users.list()) {
			if (record.isEnabled() && record.getPermissions().contains("ADMIN")) {
				return users.principal(record.getName());
			}
		}
		return UserRegistry.SUPER_USER;
	}
}
