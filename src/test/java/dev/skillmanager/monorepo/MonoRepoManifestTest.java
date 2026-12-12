package dev.skillmanager.monorepo;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoManifest.Member;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-10 (#473): the root manifest {@code skill-manager-repo.toml}, and
 * {@code MonoRepoInternal}'s {@code MembershipIsExactlyTheListedSet}: a member
 * is a directory the manifest lists, by path or by a one-level glob, that
 * holds a unit manifest. Nothing searches the tree.
 */
public final class MonoRepoManifestTest {

    public static int run() throws Exception {
        return Tests.suite("MonoRepoManifestTest")

                .test("the manifest: name, version, members, source roots, and tables it does not read", () -> {
                    Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                    assertTrue(MonoRepoParser.looksLikeMonoRepo(repo), "recognised by its root manifest");
                    MonoRepoManifest m = MonoRepoParser.load(repo);
                    assertEquals("acme", m.name(), "name");
                    assertEquals("1.2.3", m.version(), "version");
                    assertEquals(List.of("skills/*", "plugins/*"), m.members(), "member patterns as written");
                    assertEquals(1, m.sources().size(), "one source root");
                    assertEquals("cli", m.sources().get(0).path(), "source path");
                    assertEquals("python", m.sources().get(0).language(), "source language");
                    assertEquals("cli", m.sources().get(0).name(), "a source is named by its path by default");
                    // [build] (MRC-13) and [agent] (MRC-14) are read by their owners
                    // from this parse: kept, not refused.
                    assertTrue(m.table("build").isPresent(), "[build] is kept");
                    assertEquals("moon", m.table("build").get().getString("runner"), "[build] content is kept");
                    assertTrue(m.table("agent").isPresent(), "[agent] is kept");
                    assertFalse(m.table("nothing").isPresent(), "an absent table is absent");
                })

                .test("membership is the listed set: a glob takes unit directories one level down, and only those", () -> {
                    Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                    List<Member> members = MonoRepoParser.members(repo);
                    assertEquals(List.of("plugins/beta", "skills/alpha"),
                            members.stream().map(Member::path).toList(), "members, by path");
                    assertEquals(UnitKind.PLUGIN, members.get(0).kind(), "plugins/beta is a plugin");
                    assertEquals(UnitKind.SKILL, members.get(1).kind(), "skills/alpha is a skill");
                    assertEquals("alpha", members.get(1).name(), "a member's name is its unit's");
                    // skills/notes has no unit manifest: a glob passes over it.
                    // fixtures/gamma has one and is listed by nothing.
                    // plugins/beta/skills/inner is two levels down: contained, not a member.
                    for (Member m : members) {
                        assertFalse(m.path().contains("gamma") || m.path().contains("notes")
                                || m.path().contains("inner"), "not a member: " + m.path());
                    }
                })

                .test("a manifest-bearing directory nothing lists is not a member; listing it makes it one", () -> {
                    Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                    assertTrue(Files.isRegularFile(repo.resolve("fixtures/gamma/SKILL.md")), "gamma holds a manifest");
                    assertFalse(names(repo).contains("gamma"), "unlisted: not a member");
                    rewriteMembers(repo, "[\"skills/*\", \"plugins/*\", \"fixtures/gamma\"]");
                    assertTrue(names(repo).contains("gamma"), "listed by path: a member");
                })

                .test("a listed path that holds no unit manifest is an error naming it", () -> {
                    Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                    rewriteMembers(repo, "[\"skills/notes\"]");
                    assertContains(failure(() -> MonoRepoParser.members(repo)), "skills/notes", "names the path");
                    rewriteMembers(repo, "[\"skills/absent\"]");
                    assertContains(failure(() -> MonoRepoParser.members(repo)), "holds no unit manifest", "absent path");
                })

                .test("globs are one level: a recursive or partial glob, and a path leaving the repository, are refused", () -> {
                    for (String bad : List.of("**", "skills/**", "**/SKILL.md", "sk*/alpha", "skills/a*",
                            "../outside", "/abs/path", "skills/../../x")) {
                        Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                        rewriteMembers(repo, "[\"" + bad + "\"]");
                        String why = failure(() -> MonoRepoParser.load(repo));
                        assertContains(why, "skill-manager-repo.toml", "refused, naming the manifest: " + bad);
                    }
                })

                .test("two members of one name are refused: names are unique within a mono-repo", () -> {
                    Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                    MonoRepoFixture.skill(repo.resolve("more/alpha"), "alpha");
                    rewriteMembers(repo, "[\"skills/*\", \"more/*\"]");
                    assertContains(failure(() -> MonoRepoParser.members(repo)), "both named \"alpha\"", "says which name");
                })

                .test("a manifest needs [repo], a name that can prefix <repo>/<unit>, and a version", () -> {
                    Path dir = tmp().resolve("r");
                    Files.createDirectories(dir);
                    Path file = dir.resolve(MonoRepoParser.FILENAME);
                    Files.writeString(file, "[other]\nx = 1\n");
                    assertFalse(MonoRepoParser.looksLikeMonoRepo(dir), "no [repo]: not a mono-repo");
                    assertContains(failure(() -> MonoRepoParser.load(dir)), "[repo]", "says what is missing");
                    Files.writeString(file, "[repo]\nversion = \"1\"\n");
                    assertContains(failure(() -> MonoRepoParser.load(dir)), "needs a name", "no name");
                    Files.writeString(file, "[repo]\nname = \"a/b\"\nversion = \"1\"\n");
                    assertContains(failure(() -> MonoRepoParser.load(dir)), "<repo>/<unit>", "a name with a slash");
                    Files.writeString(file, "[repo]\nname = \"a\"\n");
                    assertContains(failure(() -> MonoRepoParser.load(dir)), "needs a version", "no version");
                    Files.writeString(file, "[repo]\nname = \"a\"\nversion = \"1\"\n");
                    assertEquals(List.of(), MonoRepoParser.members(dir), "no members listed: none");
                })

                .test("the repos class defaults to shared at the mono-repo layer, unless the manifest states it", () -> {
                    Path repo = MonoRepoFixture.write(tmp().resolve("r"), "acme");
                    MonoRepoManifest plain = MonoRepoParser.load(repo);
                    assertFalse(plain.cache().classes().containsKey(CacheClass.REPOS), "the manifest does not name repos");
                    assertEquals(Mode.SHARED, plain.cacheForHome().classes().get(CacheClass.REPOS),
                            "stated for the home as shared");
                    Files.writeString(repo.resolve(MonoRepoParser.FILENAME),
                            Files.readString(repo.resolve(MonoRepoParser.FILENAME))
                                    + "\n[cache]\nrepos = \"link\"\nnpm = \"shared\"\n");
                    MonoRepoManifest stated = MonoRepoParser.load(repo);
                    assertEquals(Mode.LINK, stated.cacheForHome().classes().get(CacheClass.REPOS), "the manifest's word stands");
                    assertEquals(Mode.SHARED, stated.cacheForHome().classes().get(CacheClass.NPM), "other classes are carried");
                })

                .runAll();
    }

    private static List<String> names(Path repo) throws IOException {
        return MonoRepoParser.members(repo).stream().map(Member::name).toList();
    }

    private static void rewriteMembers(Path repo, String array) throws IOException {
        Path file = repo.resolve(MonoRepoParser.FILENAME);
        Files.writeString(file, Files.readString(file)
                .replace("members = [\"skills/*\", \"plugins/*\"]", "members = " + array));
    }

    private interface Throwing { void run() throws Exception; }

    private static String failure(Throwing body) {
        try {
            body.run();
        } catch (Exception expected) {
            return String.valueOf(expected.getMessage());
        }
        throw new AssertionError("expected a refusal, and nothing was refused");
    }

    private static Path tmp() throws IOException {
        return Files.createTempDirectory("mono-manifest-").toRealPath();
    }
}
