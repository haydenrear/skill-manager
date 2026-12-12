package dev.skillmanager.source;

import dev.skillmanager._lib.fixtures.ContainedSkillSpec;
import dev.skillmanager._lib.fixtures.DepSpec;
import dev.skillmanager._lib.fixtures.UnitFixtures;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectContext;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.Executor;
import dev.skillmanager.effects.Program;
import dev.skillmanager.effects.SkillEffect;
import dev.skillmanager.effects.SyncGitHandler;
import dev.skillmanager.lock.LockedUnit;
import dev.skillmanager.lock.UnitsLock;
import dev.skillmanager.lock.UnitsLockReader;
import dev.skillmanager.lock.UnitsLockWriter;
import dev.skillmanager.model.Coord;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.project.PullRequestOpener;
import dev.skillmanager.project.UnitPublisher;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.resolve.Resolver;
import dev.skillmanager.store.Fetcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-6 (#469): a unit installed from a subdirectory of a git repository keeps
 * its git identity. The desired model's {@code InstallUnitFromRepoPath} and
 * {@code ASubpathInstallKeepsItsGitIdentity}: the record is GIT with the
 * repository and the subpath, never LOCAL_DIR, never NEEDS_GIT_MIGRATION.
 *
 * <p>Every repository here is built fresh under the system temp directory and
 * reached by path; nothing touches the network.
 */
public final class SubpathInstallTest {

    private static final String UNIT = "hello-below";
    private static final String SUBPATH = "skills/group/" + UNIT;

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("SubpathInstallTest");

        // ------------------------------------------------------- coordinate

        suite.test("github: and git+ share one #ref:path spelling", () -> {
            Coord.DirectGit gh = (Coord.DirectGit) Coord.parse("github:owner/repo#main:skills/hello");
            assertEquals("https://github.com/owner/repo", gh.url(), "github url");
            assertEquals("main", gh.ref(), "github ref");
            assertEquals("skills/hello", gh.subpath(), "github subpath");

            Coord.DirectGit plus = (Coord.DirectGit) Coord.parse("git+https://host/x.git#v1.2:plugins/p");
            assertEquals("https://host/x.git", plus.url(), "git+ url");
            assertEquals("v1.2", plus.ref(), "git+ ref");
            assertEquals("plugins/p", plus.subpath(), "git+ subpath");
        });

        suite.test("a path with no ref is #:path, and a fragment with no colon is still a ref", () -> {
            Coord.DirectGit noRef = (Coord.DirectGit) Coord.parse("github:owner/repo#:skills/hello");
            assertEquals(null, noRef.ref(), "no ref");
            assertEquals("skills/hello", noRef.subpath(), "subpath without a ref");

            Coord.DirectGit refOnly = (Coord.DirectGit) Coord.parse("git+https://host/x.git#release/1.0");
            assertEquals("release/1.0", refOnly.ref(), "a ref may contain slashes");
            assertEquals(null, refOnly.subpath(), "no colon, no subpath");

            Coord.DirectGit bare = (Coord.DirectGit) Coord.parse("github:owner/repo");
            assertEquals(null, bare.ref(), "no fragment, no ref");
            assertEquals(null, bare.subpath(), "no fragment, no subpath");
        });

        suite.test("the subpath is normalized, and .. is not a path inside the repository", () -> {
            Coord.DirectGit g = (Coord.DirectGit) Coord.parse("github:o/r#main:/skills//hello/");
            assertEquals("skills/hello", g.subpath(), "slashes normalized");
            assertEquals(null, ((Coord.DirectGit) Coord.parse("github:o/r#main:")).subpath(),
                    "an empty path names the repository root");
            assertTrue(Coord.validSubpath("skills/hello"), "ordinary path is valid");
            assertFalse(Coord.validSubpath("skills/../../etc"), ".. leaves the repository");
        });

        suite.test("source() carries the subpath and not the ref; the bare clone forms parse too", () -> {
            Coord.DirectGit g = (Coord.DirectGit) Coord.parse("github:owner/repo#main:skills/hello");
            assertEquals("git+https://github.com/owner/repo#:skills/hello", g.source(), "source with subpath");
            assertEquals("git+https://github.com/owner/repo",
                    ((Coord.DirectGit) Coord.parse("github:owner/repo#main")).source(), "source without");

            Coord.DirectGit ssh = Coord.gitSource("git@host:owner/repo.git#dev:a/b").orElseThrow();
            assertEquals("git@host:owner/repo.git", ssh.url(), "ssh url");
            assertEquals("dev", ssh.ref(), "ssh ref");
            assertEquals("a/b", ssh.subpath(), "ssh subpath");
            assertTrue(Coord.gitSource("/tmp/some/dir").isEmpty(), "a local directory is not a git source");
            assertTrue(Coord.gitSource("hello").isEmpty(), "a bare name is not a git source");
        });

        // ----------------------------------------------------------- record

        suite.test("a record written before MRC-6 reads unchanged and writes back without the new fields", () -> {
            try (TestHarness h = TestHarness.create()) {
                UnitStore units = new UnitStore(h.store());
                Files.createDirectories(h.store().installedDir());
                String legacy = """
                        {
                          "name" : "old",
                          "version" : "1.0.0",
                          "kind" : "GIT",
                          "installSource" : "GIT",
                          "origin" : "https://github.com/owner/old.git",
                          "gitHash" : "0123456789abcdef0123456789abcdef01234567",
                          "gitRef" : "main",
                          "installedAt" : "2026-01-01T00:00:00Z",
                          "errors" : [ ],
                          "unitKind" : "SKILL"
                        }""";
                Files.writeString(units.file("old"), legacy);

                InstalledUnit read = units.read("old").orElseThrow();
                assertEquals(null, read.repository(), "no repository field");
                assertEquals(null, read.subpath(), "no subpath field");
                assertFalse(read.isSubpathInstall(), "an old record is a repository-root unit");
                assertEquals("https://github.com/owner/old", read.repositoryIdentity(),
                        "identity derived from the origin");

                UnitRepo.Location loc = UnitRepo.of(h.store(), read).orElseThrow();
                assertEquals(h.store().skillDir("old"), loc.root(), "its repository is its unit directory");
                assertEquals("", loc.subpath(), "at the root");

                units.write(read.withGitMoved("89abcdef0123456789abcdef0123456789abcdef", "2026-02-02T00:00:00Z"));
                String written = Files.readString(units.file("old"));
                assertFalse(written.contains("repository"), "no repository key is added: " + written);
                assertFalse(written.contains("subpath"), "no subpath key is added: " + written);
            }
        });

        suite.test("a subpath record round-trips, and every with* keeps the repository and the path", () -> {
            try (TestHarness h = TestHarness.create()) {
                UnitStore units = new UnitStore(h.store());
                InstalledUnit rec = new InstalledUnit(UNIT, "0.1.0", InstalledUnit.Kind.GIT,
                        InstalledUnit.InstallSource.GIT, "https://host/mono.git", "aaaa", "main",
                        UnitStore.nowIso(), null, UnitKind.SKILL, "https://host/mono", SUBPATH);
                units.write(rec);
                InstalledUnit read = units.read(UNIT).orElseThrow();
                assertEquals(rec, read, "round trip");
                assertTrue(read.isSubpathInstall(), "below the root");

                for (InstalledUnit next : List.of(
                        read.withGitMoved("bbbb", UnitStore.nowIso()),
                        read.withVersion("0.2.0"),
                        read.withErrorAdded(new InstalledUnit.UnitError(
                                InstalledUnit.ErrorKind.MERGE_CONFLICT, "x", UnitStore.nowIso())),
                        read.withErrorRemoved(InstalledUnit.ErrorKind.MERGE_CONFLICT))) {
                    assertEquals("https://host/mono", next.repository(), "repository kept");
                    assertEquals(SUBPATH, next.subpath(), "subpath kept");
                }

                UnitRepo.Location loc = UnitRepo.of(h.store(), read).orElseThrow();
                assertEquals("https://host/mono", loc.identity(), "identity");
                assertEquals(SUBPATH, loc.subpath(), "subpath");
                assertEquals(UnitRepo.checkoutDir(h.store(), UNIT, UnitKind.SKILL), loc.root(), "checkout root");
                assertTrue(loc.root().startsWith(h.store().cacheDir()), "the checkout is under cache/");

                InstalledUnit local = new InstalledUnit("loc", "0.1.0", InstalledUnit.Kind.LOCAL_DIR,
                        InstalledUnit.InstallSource.LOCAL_FILE, "/x", null, null, UnitStore.nowIso(), null,
                        UnitKind.SKILL);
                assertTrue(UnitRepo.of(h.store(), local).isEmpty(), "a local unit has no repository");
            }
        });

        // ------------------------------------------------------- units.lock

        suite.test("an old units.lock reads and re-renders byte for byte", () -> {
            Path tmp = Files.createTempDirectory("lock-subpath-");
            Path file = tmp.resolve(UnitsLockReader.FILENAME);
            String old = """
                    schema_version = 1

                    [[units]]
                    name = "alpha"
                    kind = "skill"
                    version = "1.0.0"
                    install_source = "GIT"
                    origin = "https://host/alpha.git"
                    ref = "main"
                    resolved_sha = "deadbeef"
                    """.replace("schema_version = 1", "schema_version = " + UnitsLock.CURRENT_SCHEMA);
            Files.writeString(file, old);
            UnitsLock lock = UnitsLockReader.read(file);
            LockedUnit row = lock.get("alpha").orElseThrow();
            assertEquals(null, row.repository(), "no repository");
            assertEquals(null, row.subpath(), "no subpath");
            assertEquals(old, UnitsLockWriter.render(lock), "re-rendered unchanged");
            assertEquals(new LockedUnit("alpha", UnitKind.SKILL, "1.0.0", InstalledUnit.InstallSource.GIT,
                    "https://host/alpha.git", "main", "deadbeef"), row, "equal to the pre-MRC-6 row shape");
        });

        suite.test("a subpath row round-trips through units.lock", () -> {
            Path tmp = Files.createTempDirectory("lock-subpath-");
            Path file = tmp.resolve(UnitsLockReader.FILENAME);
            InstalledUnit rec = new InstalledUnit(UNIT, "0.1.0", InstalledUnit.Kind.GIT,
                    InstalledUnit.InstallSource.GIT, "https://host/mono.git", "aaaa", "main",
                    UnitStore.nowIso(), null, UnitKind.SKILL, "https://host/mono", SUBPATH);
            LockedUnit row = LockedUnit.fromInstalled(rec);
            assertEquals("https://host/mono", row.repository(), "repository from the record");
            assertEquals(SUBPATH, row.subpath(), "subpath from the record");
            UnitsLockWriter.atomicWrite(new UnitsLock(UnitsLock.CURRENT_SCHEMA, List.of(row)), file);
            assertContains(Files.readString(file), "subpath = \"" + SUBPATH + "\"", "subpath written");
            assertEquals(row, UnitsLockReader.read(file).get(UNIT).orElseThrow(), "round trip");
        });

        if (!gitAvailable()) {
            System.out.println("  [SKIP] git not on PATH — fetch, install and sync cases not run");
            return suite.runAll();
        }

        // ------------------------------------------------------ locate-root

        suite.test("a stated subpath is honoured exactly, whatever else the repository holds", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                Fetcher.FetchResult hello = Fetcher.fetch("git+" + m.bare + "#:" + SUBPATH, null,
                        Files.createTempDirectory(h.store().cacheDir(), "stage-"), h.store());
                assertTrue(hello.dir().endsWith(SUBPATH), "the stated skill: " + hello.dir());
                assertEquals(ResolvedGraph.SourceKind.GIT, hello.kind(), "a git source");

                Fetcher.FetchResult plugin = Fetcher.fetch("git+" + m.bare + "#main:plugins/packed", null,
                        Files.createTempDirectory(h.store().cacheDir(), "stage-"), h.store());
                assertTrue(plugin.dir().endsWith("plugins/packed"), "the stated plugin: " + plugin.dir());
                assertTrue(Files.isRegularFile(plugin.dir().resolve(".claude-plugin/plugin.json")),
                        "the plugin root, not a skill inside it");

                // A ref passed beside the source and a subpath in it: `--ref`.
                Fetcher.FetchResult withRef = Fetcher.fetch(m.bare + "#:" + SUBPATH, "main",
                        Files.createTempDirectory(h.store().cacheDir(), "stage-"), h.store());
                assertTrue(withRef.dir().endsWith(SUBPATH), "bare clone-URL form with a subpath");
            }
        });

        suite.test("a stated subpath holding no unit, or leaving the repository, is refused", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                assertContains(fetchFailure(h, "git+" + m.bare + "#:skills/group"), "no unit at 'skills/group'",
                        "a directory with no manifest");
                assertContains(fetchFailure(h, "git+" + m.bare + "#:skills/absent"), "no directory 'skills/absent'",
                        "a missing directory");
                assertContains(fetchFailure(h, "git+" + m.bare + "#:../outside"), "leaves the repository",
                        "a path out of the repository");
            }
        });

        suite.test("with no subpath the walk is unchanged: a unit below the root, and a plugin at it", () -> {
            try (TestHarness h = TestHarness.create()) {
                Path single = Files.createTempDirectory("single-below-");
                UnitFixtures.scaffoldSkill(single.resolve("work/pkg"), "solo", DepSpec.empty());
                Path singleBare = publish(single.resolve("work"));
                Fetcher.FetchResult walked = Fetcher.fetch("git+" + singleBare, null,
                        Files.createTempDirectory(h.store().cacheDir(), "stage-"), h.store());
                assertTrue(walked.dir().endsWith("pkg/solo"), "found by the walk: " + walked.dir());

                Path plug = Files.createTempDirectory("plugin-root-");
                UnitFixtures.scaffoldPlugin(plug, "work", DepSpec.empty(),
                        new ContainedSkillSpec("inner", DepSpec.empty()));
                Path plugBare = publish(plug.resolve("work"));
                Fetcher.FetchResult root = Fetcher.fetch("git+" + plugBare, null,
                        Files.createTempDirectory(h.store().cacheDir(), "stage-"), h.store());
                assertTrue(root.dir().endsWith("clone"), "the plugin is the repository root: " + root.dir());
                assertFalse(root.dir().toString().contains("skills/inner"),
                        "the contained skill is not descended into");
            }
        });

        // ---------------------------------------------------------- install

        suite.test("installed from a subpath: GIT, the repository, the path, no error, and no .git in the unit", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                assertEquals(InstalledUnit.Kind.GIT, rec.kind(), "source kind");
                assertEquals(InstalledUnit.InstallSource.GIT, rec.installSource(), "install source");
                assertEquals(SUBPATH, rec.subpath(), "subpath");
                assertEquals(UnitRepo.identity(m.bare.toString()), rec.repository(), "repository identity");
                assertEquals(m.bare.toString(), rec.origin(), "origin is the repository, not the fragment");
                assertEquals(m.head(), rec.gitHash(), "the repository's commit");
                assertFalse(rec.hasErrors(), "no error kind: " + rec.errors());

                Path unitDir = h.store().skillDir(UNIT);
                assertTrue(Files.isRegularFile(unitDir.resolve("SKILL.md")), "the unit's files are at its root");
                assertFalse(Files.exists(unitDir.resolve(".git")), "a plain directory");
                assertFalse(Files.exists(unitDir.resolve("skills")), "nothing else of the repository");

                UnitRepo.Location loc = UnitRepo.of(h.store(), rec).orElseThrow();
                assertTrue(GitOps.isGitRepo(loc.root()), "the repository is on disk at " + loc.root());
                assertTrue(Files.isRegularFile(loc.unitDir().resolve("SKILL.md")), "and holds the unit");
                assertEquals(UNIT, new UnitStore(h.store())
                                .findInstalledNameByOrigin(m.bare.toString(), SUBPATH).orElseThrow(),
                        "found by repository and path");
            }
        });

        suite.test("a unit the walk finds below the root is GIT with its subpath too", () -> {
            try (TestHarness h = TestHarness.create()) {
                Path single = Files.createTempDirectory("single-below-");
                UnitFixtures.scaffoldSkill(single.resolve("work/pkg"), "solo", DepSpec.empty());
                Path bare = publish(single.resolve("work"));
                InstalledUnit rec = install(h, "git+" + bare, null);
                assertEquals("solo", rec.name(), "the unit");
                assertEquals(InstalledUnit.Kind.GIT, rec.kind(), "not LOCAL_DIR");
                assertEquals("pkg/solo", rec.subpath(), "the path the walk found");
                assertFalse(rec.hasError(InstalledUnit.ErrorKind.NEEDS_GIT_MIGRATION), "no migration error");
                assertEquals("solo", new UnitStore(h.store())
                                .findInstalledNameByOrigin(bare.toString()).orElseThrow(),
                        "a root coordinate still finds the one unit below it");
            }
        });

        suite.test("review #483-2: a root coordinate is not answered by a subpath unit when the repository has a root unit", () -> {
            try (TestHarness h = TestHarness.create()) {
                Path top = Files.createTempDirectory("root-and-below-");
                UnitFixtures.scaffoldSkill(top, "work", DepSpec.empty());
                UnitFixtures.scaffoldSkill(top.resolve("work/pkg"), "solo", DepSpec.empty());
                Path bare = publish(top.resolve("work"));
                InstalledUnit rec = install(h, "git+" + bare + "#:pkg/solo", null);
                assertEquals("solo", rec.name(), "only the unit below the root is installed");
                assertTrue(new UnitStore(h.store()).findInstalledNameByOrigin(bare.toString()).isEmpty(),
                        "the root coordinate names the root unit, which is not installed, not solo");
                assertEquals("solo", new UnitStore(h.store())
                                .findInstalledNameByOrigin(bare.toString(), "pkg/solo").orElseThrow(),
                        "solo is still found by its own path");
            }
        });

        suite.test("two units of one repository are two resolutions, each found by its own path", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                Resolver.ResolveOutcome outcome = new Resolver(h.store()).resolveAll(List.of(
                        new Resolver.Coord("git+" + m.bare + "#:" + SUBPATH, "main"),
                        new Resolver.Coord("git+" + m.bare + "#:skills/group/other-below", "main")));
                assertEquals(List.of(), outcome.failures(), "both resolve");
                assertEquals(2, outcome.graph().resolved().size(), "neither is taken for the other");
                commit(h, outcome.graph());
                UnitStore units = new UnitStore(h.store());
                assertEquals(UNIT, units.findInstalledNameByOrigin(m.bare.toString(), SUBPATH).orElseThrow(), "first");
                assertEquals("other-below", units.findInstalledNameByOrigin(m.bare.toString(),
                        "skills/group/other-below").orElseThrow(), "second");
                assertTrue(units.findInstalledNameByOrigin(m.bare.toString()).isEmpty(),
                        "a root coordinate names neither of two");
            }
        });

        suite.test("a unit at its repository's root is recorded exactly as before", () -> {
            try (TestHarness h = TestHarness.create()) {
                Path top = Files.createTempDirectory("root-unit-");
                UnitFixtures.scaffoldSkill(top, "work", DepSpec.empty());
                Path bare = publish(top.resolve("work"));
                InstalledUnit rec = install(h, "git+" + bare, null);
                assertEquals(InstalledUnit.Kind.GIT, rec.kind(), "git");
                assertEquals(null, rec.subpath(), "no subpath");
                assertEquals(null, rec.repository(), "no repository field");
                assertTrue(GitOps.isGitRepo(h.store().skillDir(rec.name())), "the unit is its repository");
                assertFalse(Files.exists(UnitRepo.checkoutDir(h.store(), rec.name(), UnitKind.SKILL)),
                        "and has no separate checkout");
            }
        });

        // ------------------------------------------------------------- sync

        suite.test("sync after an upstream commit moves the unit and its record", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit before = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                String moved = m.commit(SUBPATH + "/notes.md", "second\n");

                EffectReceipt r = sync(h, false);
                assertEquals(EffectStatus.OK, r.status(), "sync ok: " + r.errorMessage());
                InstalledUnit after = h.sourceOf(UNIT).orElseThrow();
                assertFalse(before.gitHash().equals(after.gitHash()), "the record moved");
                assertEquals(moved, after.gitHash(), "to the upstream commit");
                assertEquals(SUBPATH, after.subpath(), "still the same path");
                assertEquals(InstalledUnit.Kind.GIT, after.kind(), "still GIT");
                assertFalse(after.hasErrors(), "no error: " + after.errors());
                assertEquals("second\n", Files.readString(h.store().skillDir(UNIT).resolve("notes.md")),
                        "the new file reached the unit directory");
            }
        });

        suite.test("a local edit is refused without --merge, and carried across the sync with it", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                Path unitDir = h.store().skillDir(UNIT);
                Files.writeString(unitDir.resolve("local.md"), "mine\n");
                String moved = m.commit(SUBPATH + "/notes.md", "second\n");

                EffectReceipt refused = sync(h, false);
                assertTrue(refused.facts().stream().anyMatch(f -> f instanceof ContextFact.SyncGitRefused),
                        "refused: " + refused.facts());
                assertEquals("mine\n", Files.readString(unitDir.resolve("local.md")), "the edit is untouched");
                assertFalse(Files.exists(unitDir.resolve("notes.md")), "nothing was merged");

                EffectReceipt merged = sync(h, true);
                assertEquals(EffectStatus.OK, merged.status(), "merge ok: " + merged.errorMessage());
                assertEquals("mine\n", Files.readString(unitDir.resolve("local.md")), "the edit survived");
                assertEquals("second\n", Files.readString(unitDir.resolve("notes.md")), "upstream arrived");
                assertEquals(moved, h.sourceOf(UNIT).orElseThrow().gitHash(), "the record moved");
            }
        });

        suite.test("a conflicting edit changes nothing and leaves no MERGE_CONFLICT behind", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit before = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                Path unitDir = h.store().skillDir(UNIT);
                Files.writeString(unitDir.resolve("shared.md"), "mine\n");
                m.commit(SUBPATH + "/shared.md", "theirs\n");

                EffectReceipt r = sync(h, true);
                assertTrue(r.facts().stream().anyMatch(f -> f instanceof ContextFact.SyncGitFailed),
                        "reported as a failure naming the files: " + r.facts());
                assertEquals("mine\n", Files.readString(unitDir.resolve("shared.md")), "the edit is intact");
                InstalledUnit after = h.sourceOf(UNIT).orElseThrow();
                assertEquals(before.gitHash(), after.gitHash(), "the record did not move");
                assertFalse(after.hasError(InstalledUnit.ErrorKind.MERGE_CONFLICT), "no conflict record");
                assertFalse(after.hasError(InstalledUnit.ErrorKind.NEEDS_GIT_MIGRATION), "no migration record");
            }
        });

        suite.test("the checkout is a cache: sync clones it again when it is gone", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                UnitRepo.discard(h.store(), UNIT, UnitKind.SKILL);
                assertFalse(Files.exists(UnitRepo.of(h.store(), rec).orElseThrow().root()), "checkout gone");
                String moved = m.commit(SUBPATH + "/notes.md", "second\n");

                EffectReceipt r = sync(h, false);
                assertEquals(EffectStatus.OK, r.status(), "sync ok: " + r.errorMessage());
                assertEquals(moved, h.sourceOf(UNIT).orElseThrow().gitHash(), "moved");
                assertFalse(h.sourceOf(UNIT).orElseThrow().hasErrors(), "no error");
            }
        });

        suite.test("a pin moves the unit to that commit, and offPin reads the unit's repository", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit first = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                String second = m.commit(SUBPATH + "/notes.md", "second\n");
                assertEquals(EffectStatus.OK, sync(h, false).status(), "moved forward");

                EffectReceipt r = SyncGitHandler.run(new SkillEffect.SyncGit(UNIT, UnitKind.SKILL,
                        InstalledUnit.InstallSource.GIT, false, false,
                        new SkillEffect.SyncGit.Pin(null, null, first.gitHash())),
                        new EffectContext(h.store(), null));
                assertEquals(EffectStatus.OK, r.status(), "pinned back: " + r.errorMessage() + " " + r.facts());
                assertEquals(first.gitHash(), h.sourceOf(UNIT).orElseThrow().gitHash(), "record at the pin");
                assertFalse(Files.exists(h.store().skillDir(UNIT).resolve("notes.md")),
                        "the unit directory is the pinned tree");
                assertFalse(second.equals(GitOps.headHash(UnitRepo.gitRoot(h.store(), UNIT, UnitKind.SKILL))),
                        "the repository is no longer at the later commit");
                assertEquals(SUBPATH, h.sourceOf(UNIT).orElseThrow().subpath(), "still a subpath install");
            }
        });

        // ---------------------------------------------------------- publish

        suite.test("unit publish commits the edit at the unit's path in its repository", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                Files.writeString(h.store().skillDir(UNIT).resolve("published.md"), "from the home\n");

                UnitPublisher.Result result = new UnitPublisher(h.store(), PullRequestOpener.none())
                        .publish(UNIT, new UnitPublisher.Options("T1", null, "main", "origin", false, false, null));
                assertTrue(result.ok(), "published: " + result.status() + " " + result.detail());
                assertEquals("from the home\n",
                        gitOut(m.bare, "show", result.branch() + ":" + SUBPATH + "/published.md"),
                        "the remote branch holds the edit under the unit's path");
            }
        });

        // ----------------------------------------------------------- remove

        suite.test("removing the unit removes its checkout", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                Path checkout = UnitRepo.of(h.store(), rec).orElseThrow().root();
                assertTrue(Files.isDirectory(checkout), "kept");
                h.run(new SkillEffect.RemoveUnitFromStore(UNIT, UnitKind.SKILL));
                assertFalse(Files.exists(checkout), "gone with the unit");
                assertFalse(Files.exists(h.store().skillDir(UNIT)), "unit gone");
            }
        });

        // MRC-23 (#508), review #483-1: a subpath unit's directory is a plain
        // copy, so `isGitRepo(dir)` said "nothing to protect" and a retirement
        // deleted its local edits.
        suite.test("#483-1: a retirement is blocked by a local edit in a subpath unit's directory", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                Path unitDir = h.store().skillDir(UNIT);
                assertEquals(null, dev.skillmanager.lifecycle.UnitSupersession.blockedFrom(h.store(), UNIT),
                        "an untouched, published subpath unit may be retired");

                Files.writeString(unitDir.resolve("LOCAL-EDIT.md"), "uncommitted work\n");
                String why = dev.skillmanager.lifecycle.UnitSupersession.blockedFrom(h.store(), UNIT);
                assertTrue(why != null && why.contains("local edits") && why.contains("LOCAL-EDIT.md"),
                        "an added file blocks, named: " + why);

                Files.delete(unitDir.resolve("LOCAL-EDIT.md"));
                Files.writeString(unitDir.resolve("SKILL.md"), Files.readString(unitDir.resolve("SKILL.md")) + "\nmine\n");
                why = dev.skillmanager.lifecycle.UnitSupersession.blockedFrom(h.store(), UNIT);
                assertTrue(why != null && why.contains("SKILL.md"), "a changed file blocks: " + why);
                assertTrue(Files.readString(unitDir.resolve("SKILL.md")).endsWith("mine\n"), "the check wrote nothing");
            }
        });

        suite.test("#483-1: a subpath unit whose checkout is gone cannot be shown clean, and blocks", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                UnitRepo.discard(h.store(), UNIT, UnitKind.SKILL);
                String why = dev.skillmanager.lifecycle.UnitSupersession.blockedFrom(h.store(), UNIT);
                assertTrue(why != null && why.contains("holds no checkout"), "blocked: " + why);
            }
        });

        suite.test("#483-1: a subpath unit whose checkout holds a commit on no remote blocks", () -> {
            Mono m = Mono.create();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + m.bare + "#:" + SUBPATH, null);
                Path checkout = UnitRepo.of(h.store(), rec).orElseThrow().root();
                Files.writeString(checkout.resolve(SUBPATH).resolve("committed.md"), "local commit\n");
                Files.writeString(h.store().skillDir(UNIT).resolve("committed.md"), "local commit\n");
                git(checkout, "add", "-A");
                git(checkout, "commit", "-q", "-m", "local only");
                assertEquals("it has commits that are on no remote",
                        dev.skillmanager.lifecycle.UnitSupersession.blockedFrom(h.store(), UNIT), "blocked");
            }
        });

        return suite.runAll();
    }

    // ------------------------------------------------------------- fixtures

    /** A repository holding two skills two levels down and a plugin, published to a bare remote. */
    private static final class Mono {
        final Path work;
        final Path bare;

        private Mono(Path work, Path bare) {
            this.work = work;
            this.bare = bare;
        }

        static Mono create() throws Exception {
            Path root = Files.createTempDirectory("mono-subpath-");
            Path work = root.resolve("work");
            UnitFixtures.scaffoldSkill(work.resolve("skills/group"), UNIT, DepSpec.empty());
            UnitFixtures.scaffoldSkill(work.resolve("skills/group"), "other-below", DepSpec.empty());
            UnitFixtures.scaffoldPlugin(work.resolve("plugins"), "packed", DepSpec.empty(),
                    new ContainedSkillSpec("inner", DepSpec.empty()));
            Files.writeString(work.resolve("README.md"), "a repository of several units\n");
            return new Mono(work, publish(work));
        }

        String head() throws Exception {
            return gitOut(work, "rev-parse", "HEAD").trim();
        }

        /** Commit {@code content} at {@code rel} and push it; returns the new commit. */
        String commit(String rel, String content) throws Exception {
            Path file = work.resolve(rel);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
            git(work, "add", "-A");
            git(work, "commit", "-q", "-m", "change " + rel);
            git(work, "push", "-q", "origin", "main");
            return head();
        }
    }

    /** Turn {@code work} into a repository on {@code main} and push it to a new bare remote. */
    private static Path publish(Path work) throws Exception {
        Path bare = work.resolveSibling(work.getFileName() + ".git");
        git(work.getParent(), "init", "-q", "--bare", "-b", "main", bare.toString());
        git(work, "init", "-q", "-b", "main");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "initial");
        git(work, "remote", "add", "origin", bare.toString());
        git(work, "push", "-q", "origin", "main");
        return bare;
    }

    private static InstalledUnit install(TestHarness h, String source, String version) throws Exception {
        Resolver.ResolveOutcome outcome = new Resolver(h.store())
                .resolveAll(List.of(new Resolver.Coord(source, version)));
        assertEquals(List.of(), outcome.failures(), "resolves");
        String name = outcome.graph().resolved().get(0).name();
        commit(h, outcome.graph());
        return h.sourceOf(name).orElseThrow();
    }

    private static void commit(TestHarness h, ResolvedGraph graph) throws Exception {
        try {
            new Executor(h.store(), null).runWithContext(new Program<>("subpath-install",
                    List.of(new SkillEffect.CommitUnitsToStore(graph),
                            new SkillEffect.RecordSourceProvenance(graph)),
                    receipts -> null), h.context());
        } finally {
            graph.cleanup();
        }
    }

    private static EffectReceipt sync(TestHarness h, boolean merge) throws Exception {
        return SyncGitHandler.run(new SkillEffect.SyncGit(UNIT, UnitKind.SKILL,
                InstalledUnit.InstallSource.GIT, true, merge), new EffectContext(h.store(), null));
    }

    private static String fetchFailure(TestHarness h, String source) throws Exception {
        try {
            Fetcher.fetch(source, null, Files.createTempDirectory(h.store().cacheDir(), "stage-"), h.store());
        } catch (java.io.IOException | RuntimeException expected) {
            return String.valueOf(expected.getMessage());
        }
        throw new AssertionError("expected " + source + " to be refused");
    }

    private static void git(Path dir, String... args) throws Exception {
        gitOut(dir, args);
    }

    private static String gitOut(Path dir, String... args) throws Exception {
        List<String> argv = new ArrayList<>(List.of("git", "-c", "user.name=test", "-c", "user.email=test@example.invalid",
                "-c", "commit.gpgsign=false"));
        argv.addAll(List.of(args));
        Process p = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) {
            throw new IllegalStateException("git " + String.join(" ", args) + " in " + dir + ": " + out);
        }
        return out;
    }

    private static boolean gitAvailable() {
        try {
            return new ProcessBuilder("git", "--version").redirectErrorStream(true).start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
