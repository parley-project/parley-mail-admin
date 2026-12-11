package us.bringardner.parley.mail.admin.users;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.mail.admin.TestFiles;
import us.bringardner.parley.mail.admin.TestUsers;

/** The aliases of the user registry, and moving an old aliases file into it */
public class AliasServiceTest {

	@TempDir
	Path tempDir;

	@Test
	public void anOldAliasesFileMovesOntoItsUsersAndGroups() throws Exception {
		FileSource dir = FileSourceFactory.fileProxyFactory.createFileSource(tempDir.toString());
		FileSource users = dir.getChild("users.txt");
		TestFiles.write(users, "root , pw , ADMIN\ntony , pw , READ\njose@a.test , pw , READ\ngroup: crew\n");
		FileSource old = dir.getChild("aliases.txt");
		TestFiles.write(old, "# aliases\nsales: tony, jose@a.test, outside@example.org\nteam: crew\nonlyout: far@example.org\n");
		AliasService a = new AliasService(TestUsers.service(users));

		AliasService.Imported r = a.importFile(old);
		assertEquals(java.util.Set.of("tony", "jose@a.test"), new java.util.HashSet<>(r.moved.get("sales")));
		assertEquals(List.of("crew"), r.moved.get("team"));
		assertEquals(List.of("outside@example.org"), r.skipped.get("sales"));
		assertEquals(List.of("far@example.org"), r.skipped.get("onlyout"));
		assertEquals(java.util.Set.of("tony", "jose@a.test"), new java.util.HashSet<>(a.list().get("sales")));
		assertEquals(List.of("crew"), a.list().get("team"));
		assertTrue(TestFiles.read(old).contains("sales:"), "the file is left as it is");

		// moving it again changes nothing
		AliasService.Imported again = a.importFile(old);
		assertTrue(again.moved.isEmpty(), again.moved.toString());
	}
}
