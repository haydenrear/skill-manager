package dev.skillmanager.store;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.artifacts.ColdArtifactShim;
import dev.skillmanager.bindings.ChildHomeMaterializer;
import dev.skillmanager.cli.installer.CliRefusedException;
import dev.skillmanager.cli.installer.InstallerRegistry;
import dev.skillmanager.cli.installer.NpmBackend;
import dev.skillmanager.cli.installer.PipBackend;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.pm.PackageManager;
import dev.skillmanager.pm.PackageManagerRuntime;
import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheGuard;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.policy.CacheResolver.Layer;
import dev.skillmanager.policy.CacheShape;
import dev.skillmanager.policy.HomePolicy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-8 (#471): {@code home clone} shapes each cache class as the new home's
 * cache description says.
 *
 * <p>{@code CacheInternal}'s {@code CloneHomeWithCacheProfile},
 * {@code LinkClassToParentHome} and {@code RefuseWriteThroughLink}, read off
 * production: the shape each mode leaves on disk, what the new home inherits,
 * the refusal a write through a link gets (and that nothing changed in either
 * home), a declared link accepted and an undeclared one rejected by
 * {@code home verify}, close-out and sync with links in place, and
 * MRC-5-DF-01 (a clone told nothing writes no {@code lazy_artifacts}).
 */
public final class CloneCacheProfileTest {

    /** The four toolchain classes a clone has always left out, and pm, which it carries. */
    private static final List<CacheClass> LEFT_OUT_WHEN_PRIVATE = List.of(
            CacheClass.SKILL_SCRIPT, CacheClass.UV_TOOLS, CacheClass.NPM, CacheClass.TOOLS);

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("CloneCacheProfileTest");

        // ------------------------------------------------------------ full

        suite.test("told nothing, a clone is shaped as it always was (profile full)", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();

            HomeCloner.Report report = HomeCloner.cloneHome(parent, dest);

            assertTrue(report.clean(), "clean: " + report.leaks());
            for (String absent : List.of("venvs", "npm", "tools")) {
                assertFalse(Files.exists(dest.resolve(absent), LinkOption.NOFOLLOW_LINKS),
                        absent + " is left out, to be provisioned in this home");
            }
            assertEquals(List.of(), classTreesUnderCache(dest),
                    "cache is left out, to be provisioned in this home");
            assertTrue(Files.isDirectory(dest.resolve("pm"), LinkOption.NOFOLLOW_LINKS),
                    "pm is carried, as a real directory");
            assertTrue(Files.isRegularFile(dest.resolve("pm/uv/0.1/bin/uv")), "with its bytes");
            assertTrue(Files.isRegularFile(dest.resolve("skills/alpha/SKILL.md")),
                    "the unit store is carried");
            for (CacheClass cls : CacheClass.values()) {
                HomeCloner.ClassShape shape = report.shapeOf(cls);
                assertEquals(Mode.PRIVATE, shape.mode(), cls.wire() + ": private");
                assertEquals(Layer.DEFAULT, shape.layer(), cls.wire() + ": decided by the default");
                // MRC-10: repos is never carried. A mono-repo checkout is a git
                // repository, and each one is provisioned (MonoRepoInstallTest).
                CacheShape.CloneShape expected = cls == CacheClass.REPOS
                        ? CacheShape.CloneShape.PROVISIONED
                        : LEFT_OUT_WHEN_PRIVATE.contains(cls)
                                ? CacheShape.CloneShape.LEFT_OUT : CacheShape.CloneShape.CARRIED;
                assertEquals(expected, shape.shape(), cls.wire() + ": today's shape");
            }
            assertTrue(CacheShape.links(new SkillStore(dest)).isEmpty(), "and nothing is a link");
            CacheDescription.HomeFile file = CacheDescription.HomeFile.read(new SkillStore(dest));
            assertTrue(file.creation().isEmpty(), "no creation choice was made, so none is recorded");
            assertTrue(file.own().isEmpty(), "and the parent had no own layer to inherit");
        });

        suite.test("shared is shaped exactly as private at clone time", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.Report report = HomeCloner.cloneHome(parent, dest, HomeCloner.Options.defaults()
                    .creation(choice(null, Map.of(CacheClass.SKILL_SCRIPT, Mode.SHARED,
                            CacheClass.PM, Mode.SHARED))));
            assertTrue(report.clean(), "clean: " + report.leaks());
            assertEquals(CacheShape.CloneShape.LEFT_OUT, report.shapeOf(CacheClass.SKILL_SCRIPT).shape(),
                    "skill-script shared: left out, for provisioning to materialize");
            assertEquals(List.of(), classTreesUnderCache(dest), "no cache/ tree");
            assertEquals(CacheShape.CloneShape.CARRIED, report.shapeOf(CacheClass.PM).shape(),
                    "pm shared: carried, as private carries it");
        });

        // ------------------------------------------------------------ DF-01

        suite.test("DF-01: a clone told nothing writes no lazy_artifacts, so the project decides", () -> {
            Path parent = parentHome();
            // The parent is itself a clone made by an older build: it carries
            // the line that build wrote.
            HomePolicy.writeLazyArtifacts(new SkillStore(parent), true);
            Path dest = worktreeHome();
            Files.writeString(dest.getParent().resolve("skill-project.toml"),
                    "[project]\nname = \"wt\"\n\n[cache]\nskill-script = \"shared\"\n");

            HomeCloner.cloneHome(parent, dest);

            SkillStore copy = new SkillStore(dest);
            assertEquals(null, HomePolicy.declaredLazyArtifacts(copy),
                    "the copy declares nothing: not the tier default, not its parent's line");
            assertTrue(HomePolicy.lazyArtifacts(copy),
                    "and what it DOES is unchanged: its tier still defers");
            CacheResolver.Decision d = CacheResolver.forHome(copy).resolve(CacheClass.SKILL_SCRIPT);
            assertEquals(Layer.PROJECT, d.layer(), "the project layer decides in a fresh clone");
            assertEquals(Mode.SHARED, d.mode(), "with what skill-project.toml says");
            assertEquals(Layer.DEFAULT, CacheResolver.forHome(copy).resolve(CacheClass.NPM).layer(),
                    "and a class nothing names is the default's, not the home's");
        });

        suite.test("DF-01: lazy_artifacts given on the command is still written, and still the home layer", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.Report report = HomeCloner.cloneHome(parent, dest, false, true);
            SkillStore copy = new SkillStore(dest);
            assertEquals(Boolean.TRUE, HomePolicy.declaredLazyArtifacts(copy), "a choice is recorded");
            assertEquals(Layer.HOME, CacheResolver.forHome(copy).resolve(CacheClass.NPM).layer(),
                    "and reads as the home's own statement");
            assertTrue(Files.isDirectory(dest.resolve("pm"), LinkOption.NOFOLLOW_LINKS),
                    "it has never decided what a clone carries: pm still travels");
            assertEquals(CacheShape.CloneShape.CARRIED, report.shapeOf(CacheClass.PM).shape(), "as reported");
        });

        suite.test("DF-02: a class the description defers makes a declared, unbuilt artifact normal", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.cloneHome(parent, dest, HomeCloner.Options.defaults().lazyArtifacts(false)
                    .creation(choice(null, Map.of(CacheClass.NPM, Mode.NONE))));
            assertTrue(CacheResolver.defersArtifacts(new SkillStore(dest)),
                    "npm = none defers, whatever lazy_artifacts = false says");
            Path eager = worktreeHome();
            HomeCloner.cloneHome(parent, eager, HomeCloner.Options.defaults().lazyArtifacts(false));
            assertFalse(CacheResolver.defersArtifacts(new SkillStore(eager)),
                    "and a home that declared false and defers no class does not");
            Path undeclared = worktreeHome();
            HomeCloner.cloneHome(parent, undeclared);
            assertTrue(CacheResolver.defersArtifacts(new SkillStore(undeclared)),
                    "a home that declares nothing falls to its tier: a private class is absent "
                            + "until this home installs it");
        });

        // ------------------------------------------------------------ cheap

        suite.test("profile cheap: every class that can be is a link to the parent's tree", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            Map<String, String> before = snapshot(parent);

            HomeCloner.Report report = HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));

            assertTrue(report.clean(), "a declared link is not a leak: " + report.leaks());
            for (String rel : List.of("venvs", "npm", "tools", "pm", "cache/skill-script-alpha-run")) {
                Path link = dest.resolve(rel);
                assertTrue(Files.isSymbolicLink(link), rel + " is a symbolic link");
                assertEquals(parent.resolve(rel), Files.readSymbolicLink(link),
                        rel + " names the parent home's tree");
            }
            assertFalse(Files.exists(dest.resolve("cache/pm-uv-0.1.tar.gz"), LinkOption.NOFOLLOW_LINKS),
                    "what else sits in cache/ is not a class and is not carried");
            assertTrue(Files.isDirectory(dest.resolve("skills/alpha"), LinkOption.NOFOLLOW_LINKS),
                    "the unit store is never a link: cheap does not name it");
            for (CacheClass cls : List.of(CacheClass.SKILL_SCRIPT, CacheClass.UV_TOOLS, CacheClass.NPM,
                    CacheClass.TOOLS, CacheClass.PM)) {
                HomeCloner.ClassShape shape = report.shapeOf(cls);
                assertEquals(Mode.LINK, shape.mode(), cls.wire() + ": link");
                assertEquals(Layer.CREATION, shape.layer(), cls.wire() + ": decided at creation");
                assertEquals(CacheShape.CloneShape.LINKED, shape.shape(), cls.wire() + ": linked");
                assertFalse(shape.links().isEmpty(), cls.wire() + ": and the link is named");
            }
            assertEquals(CacheShape.CloneShape.LINKED, report.shapeOf(CacheClass.REPOS).shape(),
                    "repos is link too, and with no repos/ in the parent");
            assertTrue(report.shapeOf(CacheClass.REPOS).links().isEmpty(), "there is nothing to link");
            assertFalse(Files.exists(dest.resolve("repos"), LinkOption.NOFOLLOW_LINKS),
                    "so no link to nothing is placed");

            CacheDescription.HomeFile file = CacheDescription.HomeFile.read(new SkillStore(dest));
            assertEquals("cheap", file.creation().use(), "the choice is the creation layer");
            assertContains(Files.readString(dest.resolve(HomePolicy.FILENAME)), "[cache.creation]",
                    "written as [cache.creation]");
            assertEquals(before, snapshot(parent), "cloning wrote nothing into the parent");

            // The entry points resolve through the links, so they run and are
            // not replaced by cold shims.
            assertTrue(Files.isExecutable(dest.resolve("bin/cli/tool")), "the uv tool's shim resolves");
            assertFalse(ColdArtifactShim.isCold(dest.resolve("bin/cli/tool")), "and is not cold");
            assertTrue(report.coldShims().isEmpty(), "nothing was made cold: " + report.coldShims());
        });

        suite.test("home verify accepts a declared link and still rejects an undeclared one", () -> {
            Path parent = parentHome();
            Path cheap = worktreeHome();
            HomeCloner.cloneHome(parent, cheap,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));

            HomeCloner.Verification declared = HomeCloner.verify(parent, cheap, false);
            assertTrue(declared.isolated(), "declared links are not isolation failures: "
                    + declared.leaks());
            assertTrue(declared.unresolved().isEmpty(), "and nothing dangles: " + declared.unresolved());
            assertTrue(declared.declaredLinks().stream().anyMatch(l -> l.startsWith("venvs -> ")),
                    "they are reported as declared links: " + declared.declaredLinks());
            assertTrue(HomeCloner.verify(cheap, false).isolated(),
                    "without --against too: " + HomeCloner.verify(cheap, false).leaks());

            // The same link in a home whose description does not declare it.
            Path full = worktreeHome();
            HomeCloner.cloneHome(parent, full);
            Files.deleteIfExists(full.resolve("venvs"));
            Files.createSymbolicLink(full.resolve("venvs"), parent.resolve("venvs"));
            HomeCloner.Verification undeclared = HomeCloner.verify(full, false);
            assertFalse(undeclared.isolated(), "an undeclared share is still a violation");
            HomeCloner.Leak leak = undeclared.leaks().stream()
                    .filter(l -> l.path().equals("venvs")).findFirst().orElseThrow();
            assertEquals("FOREIGN_HOME", leak.kind(), "the rule that always caught it");
            assertContains(leak.detail(), "does not declare", "and it says why this one is not allowed");

            // Declared, then the description changed under it. MRC-11 (closing
            // MRC-8-DF-02): the clone recorded that it shaped the class as a
            // link, so the link stays a declared one until `cache apply` moves
            // the home to the new description. It is a pending change, not a leak.
            SkillStore store = new SkillStore(cheap);
            CacheDescription.HomeFile file = CacheDescription.HomeFile.read(store);
            new CacheDescription.HomeFile(file.creation().withClass(CacheClass.UV_TOOLS, null),
                    file.own().withClass(CacheClass.UV_TOOLS, Mode.PRIVATE)).write(store);
            assertTrue(HomeCloner.verify(cheap, false).leaks().stream()
                            .noneMatch(l -> l.path().equals("venvs")),
                    "a link the home was shaped with stays declared after cache set: "
                            + HomeCloner.verify(cheap, false).leaks());
            // Without the record the description alone decides, as before MRC-11.
            Files.delete(cheap.resolve(dev.skillmanager.policy.CacheShapeRecord.FILE));
            assertTrue(HomeCloner.verify(cheap, false).leaks().stream()
                            .anyMatch(l -> l.path().equals("venvs")),
                    "with no shape record, a link the description does not declare is reported");

            // A link at a class tree that names somewhere other than the parent's tree.
            Path elsewhere = worktreeHome();
            HomeCloner.cloneHome(parent, elsewhere,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
            Path other = parentHome();
            Files.delete(elsewhere.resolve("npm"));
            Files.createSymbolicLink(elsewhere.resolve("npm"), other.resolve("npm"));
            assertTrue(HomeCloner.verify(elsewhere, false).leaks().stream()
                            .anyMatch(l -> l.path().equals("npm") && l.detail().contains("not the parent")),
                    "link mode declares a link to the PARENT, not to any home");
        });

        // ------------------------------------------------------- lazy / none

        suite.test("lazy and none leave the class out, pm included", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.Report report = HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice(null, Map.of(
                            CacheClass.PM, Mode.LAZY, CacheClass.UV_TOOLS, Mode.NONE,
                            CacheClass.SKILL_SCRIPT, Mode.LAZY))));
            assertTrue(report.clean(), "clean: " + report.leaks());
            for (String absent : List.of("pm", "venvs")) {
                assertFalse(Files.exists(dest.resolve(absent), LinkOption.NOFOLLOW_LINKS),
                        absent + " is left out");
            }
            assertEquals(List.of(), classTreesUnderCache(dest), "cache is left out");
            assertEquals(CacheShape.CloneShape.LEFT_OUT, report.shapeOf(CacheClass.PM).shape(), "pm lazy");
            assertEquals(Mode.NONE, report.shapeOf(CacheClass.UV_TOOLS).mode(), "uv-tools none");
            // The entry point of a class left out resolves to nothing here: it
            // is a cold shim where a ledger row claims it (LazyArtifactHomeTest
            // covers that machinery), and reported by the clone either way. It
            // is never a path into the parent.
            assertTrue(report.coldShims().contains("tool")
                            || report.danglingLinks().stream().anyMatch(l -> l.startsWith("bin/cli/tool")),
                    "the uv tool's entry point is cold or reported: " + report.coldShims()
                            + " / " + report.danglingLinks());
            assertTrue(ColdArtifactShim.isCold(dest.resolve("bin/cli/tool"))
                            || !Files.exists(dest.resolve("bin/cli/tool")),
                    "and it does not run the parent's tool");
            CacheResolver r = CacheResolver.forHome(new SkillStore(dest));
            assertEquals(Mode.LAZY, r.resolve(CacheClass.PM).mode(), "and the home says so afterwards");
            assertEquals(Layer.CREATION, r.resolve(CacheClass.PM).layer(), "at the creation layer");
        });

        // ------------------------------------------------------ inheritance

        suite.test("a new home inherits its parent's own layer, and the creation choice wins over it", () -> {
            Path parent = parentHome();
            SkillStore parentStore = new SkillStore(parent);
            new CacheDescription.HomeFile(
                    choice(null, Map.of(CacheClass.TOOLS, Mode.LAZY)),
                    own(Map.of(CacheClass.NPM, Mode.NONE, CacheClass.TOOLS, Mode.PRIVATE)))
                    .write(parentStore);
            Path dest = worktreeHome();

            HomeCloner.Report report = HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice(null,
                            Map.of(CacheClass.UV_TOOLS, Mode.LINK))));

            CacheDescription.HomeFile file = CacheDescription.HomeFile.read(new SkillStore(dest));
            assertEquals(Mode.NONE, file.own().classes().get(CacheClass.NPM),
                    "the parent's own entry is the child's own entry");
            assertEquals(Mode.LAZY, file.own().classes().get(CacheClass.TOOLS),
                    "with the parent's creation choice folded over its own");
            assertEquals(Map.of(CacheClass.UV_TOOLS, Mode.LINK), file.creation().classes(),
                    "and only this clone's choice is the child's creation layer");
            assertEquals(Layer.HOME, report.shapeOf(CacheClass.NPM).layer(), "npm: inherited, home layer");
            assertEquals(Mode.NONE, report.shapeOf(CacheClass.NPM).mode(), "npm: none");
            assertEquals(Layer.CREATION, report.shapeOf(CacheClass.UV_TOOLS).layer(), "uv-tools: creation");
            assertTrue(Files.isSymbolicLink(dest.resolve("venvs")), "and shaped: a link");
            assertFalse(Files.exists(dest.resolve("npm"), LinkOption.NOFOLLOW_LINKS), "npm left out");

            // The creation choice over an inherited entry for the same class.
            Path override = worktreeHome();
            HomeCloner.Report over = HomeCloner.cloneHome(parent, override,
                    HomeCloner.Options.defaults().creation(choice(null,
                            Map.of(CacheClass.NPM, Mode.LINK))));
            assertEquals(Mode.LINK, over.shapeOf(CacheClass.NPM).mode(), "creation outranks the own layer");
            assertTrue(Files.isSymbolicLink(override.resolve("npm")), "and the shape follows");
        });

        suite.test("a link in the parent is never copied: the child links to its own parent or not at all", () -> {
            Path root = parentHome();
            Path project = worktreeHome();
            HomeCloner.cloneHome(root, project,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
            assertTrue(Files.isSymbolicLink(project.resolve("pm")), "precondition: project links pm");

            // Inherited: the worktree is link too, to the PROJECT's tree.
            Path worktree = worktreeHome();
            HomeCloner.Report inherited = HomeCloner.cloneHome(project, worktree);
            assertEquals(Layer.HOME, inherited.shapeOf(CacheClass.PM).layer(),
                    "the parent's creation choice became the child's own layer");
            assertEquals(project.resolve("pm"), Files.readSymbolicLink(worktree.resolve("pm")),
                    "the link names the parent home, one level up, not the root");
            assertTrue(inherited.clean(), "and verifies: " + inherited.leaks());

            // Overridden to private: nothing is copied through the parent's link.
            Path own = worktreeHome();
            HomeCloner.Report privately = HomeCloner.cloneHome(project, own,
                    HomeCloner.Options.defaults().creation(choice("full", Map.of())));
            assertFalse(Files.exists(own.resolve("pm"), LinkOption.NOFOLLOW_LINKS),
                    "a private pm whose parent only links one is absent, to be installed here");
            assertFalse(Files.exists(own.resolve("venvs"), LinkOption.NOFOLLOW_LINKS), "venvs too");
            assertTrue(privately.clean(), "clean: " + privately.leaks());
            assertTrue(CacheShape.links(new SkillStore(own)).isEmpty(), "no link was inherited");
        });

        // pr-485 #2.
        suite.test("MRC-17: an UNDECLARED link at a class tree of the source is reported by the clone, not dropped", () -> {
            Path source = parentHome();
            Path third = parentHome();
            // pm is carried by a default clone. Here it is a link into a third
            // home, and nothing in the source's description declares it.
            try (Stream<Path> walk = Files.walk(source.resolve("pm"))) {
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
            }
            Files.createSymbolicLink(source.resolve("pm"), third.resolve("pm"));
            assertFalse(CacheShape.links(new SkillStore(source)).get(0).declared(),
                    "precondition: the source's own description does not declare the link");
            Path dest = worktreeHome();

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertFalse(report.clean(), "a link into another home that nothing declares fails the clone");
            HomeCloner.Leak leak = report.leaks().stream()
                    .filter(l -> l.path().equals("pm")).findFirst().orElse(null);
            assertTrue(leak != null, "and the leak names the class tree: " + report.leaks());
            assertEquals("FOREIGN_HOME", leak.kind(), "by the rule that always caught it");
            assertContains(leak.detail(), third.toString(), "naming the home it reaches");
        });

        // --------------------------------------------------------- refusals

        suite.test("a write through a link is refused, names the class and the command, and changes nothing", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
            SkillStore store = new SkillStore(dest);
            Map<String, String> parentBefore = snapshot(parent);
            Map<String, String> childBefore = snapshot(dest);

            // uv-tools: the pip backend, forced past its presence check.
            CliDependency pip = new CliDependency("tool", "pip:tool", null, null, "tool", false, Map.of());
            CacheGuard.Refused refused = refusedBy(() -> new PipBackend().install(pip, store, "alpha", true));
            assertEquals(CacheClass.UV_TOOLS, refused.cacheClass(), "the class");
            assertEquals(Mode.LINK, refused.mode(), "refused as a link");
            assertContains(refused.getMessage(), "uv-tools", "names the class");
            assertContains(refused.getMessage(),
                    "skill-manager cache set uv-tools private --home " + dest, "and the command");

            // npm, through the registry: reported as a refusal, not a failure.
            CliDependency npm = new CliDependency("semver", "npm:semver", null, null, "semver", false, Map.of());
            try {
                new InstallerRegistry().installOne(npm, store, "alpha", true);
                throw new AssertionError("an npm install into a linked npm/ was not refused");
            } catch (CliRefusedException expected) {
                assertEquals(CliRefusedException.Kind.CACHE_CLASS_LINKED, expected.kind(), "the kind");
                assertContains(expected.getMessage(), "cache set npm private", "names the command");
            }

            // pm: the bundled package managers.
            CacheGuard.Refused pm = refusedBy(() ->
                    new PackageManagerRuntime(store).install(PackageManager.UV, null));
            assertEquals(CacheClass.PM, pm.cacheClass(), "pm is refused before its already-installed arm");

            // skill-script and tools, by the question the backend asks.
            CacheGuard.Refused script = refusedBy(() -> CacheGuard.requireWritable(
                    store, "skill-script install of run", CacheClass.SKILL_SCRIPT));
            assertContains(script.getMessage(), "cache/skill-script-alpha-run", "names the linked tree");
            CacheGuard.Refused tools = refusedBy(() -> CacheGuard.requireNotLinked(
                    store, "skill-script install of run", CacheClass.TOOLS));
            assertEquals(CacheClass.TOOLS, tools.cacheClass(), "a linked tools/ refuses a script too");

            // prune and removal, by path: under the link, and the link itself.
            for (String rel : List.of("venvs/tool", "venvs", "cache/skill-script-alpha-run/bin/run")) {
                CacheGuard.Refused byPath = CacheGuard.refusalForPath(store, dest.resolve(rel), "prune of " + rel);
                assertTrue(byPath != null, rel + " is refused");
                assertContains(byPath.getMessage(), "cache set", rel + ": names the command");
            }
            assertEquals(null, CacheGuard.refusalForPath(store, dest.resolve("skills/alpha/SKILL.md"), "x"),
                    "a path in no linked tree is not refused");
            assertEquals(null, CacheGuard.refusalForPath(store, dest.resolve("bin/cli/tool"), "x"),
                    "nor is an entry point that only resolves through one");

            assertEquals(parentBefore, snapshot(parent), "nothing changed in the parent home");
            assertEquals(childBefore, snapshot(dest), "and nothing changed in the linking home");
        });

        suite.test("a tool the link already provides is present, not refused", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
            SkillStore store = new SkillStore(dest);
            CliDependency pip = new CliDependency("tool", "pip:tool", null, null, "tool", false, Map.of());
            assertEquals(dev.skillmanager.cli.installer.InstallOutcome.ALREADY_PRESENT,
                    new InstallerRegistry().installOne(pip, store, "alpha"),
                    "a sync that finds the tool through the link attempts no write");
        });

        suite.test("none: a use that needs the class is refused, naming it and `cache set`", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.cloneHome(parent, dest, HomeCloner.Options.defaults().creation(
                    choice(null, Map.of(CacheClass.NPM, Mode.NONE, CacheClass.PM, Mode.NONE))));
            SkillStore store = new SkillStore(dest);
            Map<String, String> before = snapshot(dest);

            CliDependency npm = new CliDependency("semver", "npm:semver", null, null, "semver", false, Map.of());
            CacheGuard.Refused refused = refusedBy(() -> new NpmBackend().install(npm, store, "alpha", true));
            assertEquals(Mode.NONE, refused.mode(), "refused as none");
            assertContains(refused.getMessage(), "leaves npm out", "names the class");
            assertContains(refused.getMessage(), "skill-manager cache set npm private --home " + dest,
                    "and the command that changes it");
            try {
                new InstallerRegistry().installOne(npm, store, "alpha", true);
                throw new AssertionError("not refused through the registry");
            } catch (CliRefusedException expected) {
                assertEquals(CliRefusedException.Kind.CACHE_CLASS_NONE, expected.kind(), "the kind");
            }
            CacheGuard.Refused pm = refusedBy(() ->
                    new PackageManagerRuntime(store).install(PackageManager.NODE, null));
            assertContains(pm.getMessage(), "cache set pm private", "pm none refuses before any download");
            assertEquals(before, snapshot(dest), "and nothing was provisioned");

            // A class the description does not restrict is not refused.
            assertEquals(null, CacheGuard.refusal(store, CacheClass.UV_TOOLS, "pip install"),
                    "uv-tools is private here and may be written");
        });

        suite.test("a bulk pass leaves alone the classes its caller defers", () -> {
            assertEquals(java.util.Set.of("npm", "skill-script", "uv-tools"),
                    CacheGuard.deferred("npm, uv-tools  skill-script"), "space- or comma-separated");
            assertTrue(CacheGuard.deferred(null).isEmpty(), "unset defers nothing");
            assertEquals(CacheClass.UV_TOOLS, CacheGuard.classOfBackend("pip"), "pip writes uv-tools");
            assertEquals(CacheClass.NPM, CacheGuard.classOfBackend("npm"), "npm writes npm");
            assertEquals(CacheClass.SKILL_SCRIPT, CacheGuard.classOfBackend("skill-script"), "scripts");
            assertEquals(null, CacheGuard.classOfBackend("brew"), "brew writes no class tree");
        });

        // ----------------------------------------------- close-out and sync

        suite.test("close-out and sync treat a link as nothing to reconcile and never follow it", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
            SkillStore child = new SkillStore(dest);
            SkillStore into = new SkillStore(parent);
            ChildHomeMaterializer.recordCloneBaselines(child);
            Map<String, String> before = snapshot(parent);

            HomeCloseOut.Verdict verdict = HomeCloseOut.inspect(child, into);
            assertTrue(verdict.safe(), "an untouched cheap clone closes out: " + verdict.blockers());
            assertEquals(1, verdict.units().size(), "only units are reconciled: " + verdict.units());
            assertEquals(before, snapshot(parent), "close-out wrote nothing through a link");

            // An edit in the child's unit store goes back; the linked classes do not move.
            Files.writeString(dest.resolve("skills/alpha/SKILL.md"),
                    "---\nname: alpha\ndescription: fixture\n---\nedited in the worktree\n");
            HomeSync.Report sync = HomeSync.run(child, into, new HomeSync.Options(false, false));
            assertEquals(1, sync.units().size(), "sync reconciles the unit: " + sync.units());
            assertContains(Files.readString(parent.resolve("skills/alpha/SKILL.md")),
                    "edited in the worktree", "the unit edit landed");
            Map<String, String> after = snapshot(parent);
            before.keySet().removeIf(k -> k.startsWith("skills/"));
            after.keySet().removeIf(k -> k.startsWith("skills/"));
            for (String key : before.keySet()) {
                if (CacheShape.classOf(key) == null || CacheShape.classOf(key) == CacheClass.UNITS) continue;
                assertEquals(before.get(key), after.get(key), key + " in the parent is untouched");
            }
            for (String rel : List.of("venvs", "npm", "tools", "pm")) {
                assertTrue(Files.isSymbolicLink(dest.resolve(rel)), rel + " is still the link it was");
            }
        });

        suite.test("home repair finds nothing to do in a cheap clone and follows no link", () -> {
            Path parent = parentHome();
            Path dest = worktreeHome();
            HomeCloner.cloneHome(parent, dest,
                    HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
            Map<String, String> before = snapshot(parent);
            HomeRepair.Report report = HomeRepair.detect(dest);
            assertTrue(report.findings().stream().noneMatch(f ->
                            CacheShape.classOf(f.subject()) != null
                                    && CacheShape.classOf(f.subject()) != CacheClass.UNITS),
                    "no finding is about a linked class tree: " + report.findings());
            assertEquals(before, snapshot(parent), "and detecting wrote nothing into the parent");
        });

        return suite.runAll();
    }

    // ---------------------------------------------------------------- fixture

    private interface Write {
        void run() throws Exception;
    }

    private static CacheGuard.Refused refusedBy(Write write) throws Exception {
        try {
            write.run();
        } catch (CacheGuard.Refused refused) {
            return refused;
        }
        throw new AssertionError("the write was not refused");
    }

    /** A creation-time choice: a profile by name, class entries, or both. */
    /**
     * What a clone's {@code cache/} holds beside its own shape record (MRC-11):
     * the record is the copy's, written by the clone; nothing of the source's
     * {@code cache/} may be there.
     */
    private static List<String> classTreesUnderCache(Path home) throws IOException {
        Path cache = home.resolve("cache");
        if (!Files.exists(cache, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var entries = Files.list(cache)) {
            return entries.map(p -> p.getFileName().toString())
                    .filter(name -> !name.equals("applied-shape.json")).sorted().toList();
        }
    }

    private static CacheDescription choice(String use, Map<CacheClass, Mode> classes) {
        return new CacheDescription(use, classes, Map.of(), List.of(), "test");
    }

    private static CacheDescription own(Map<CacheClass, Mode> classes) {
        return new CacheDescription(null, classes, Map.of(), List.of(), "test");
    }

    /** A destination shaped like a worktree's home: {@code <dir>/.skill-manager}, not yet there. */
    private static Path worktreeHome() throws IOException {
        return Files.createTempDirectory("mrc8-wt-").toRealPath().resolve(".skill-manager");
    }

    /**
     * A home holding one unit and a tree in every provisioned class, with the
     * two kinds of entry point a real home has: a symlink into {@code venvs/}
     * and a wrapper that execs out of {@code cache/skill-script-*}.
     */
    private static Path parentHome() throws IOException {
        Path home = Files.createTempDirectory("mrc8-parent-").toRealPath().resolve(".skill-manager");
        SkillStore store = new SkillStore(home);
        store.init();
        Files.createDirectories(home.resolve("skills/alpha"));
        Files.writeString(home.resolve("skills/alpha/SKILL.md"),
                "---\nname: alpha\ndescription: fixture\n---\nbody\n");
        Files.writeString(home.resolve("units.lock.toml"), "version = 1\n");

        executable(home.resolve("venvs/tool/bin/tool"), "#!/bin/sh\necho tool\n");
        Files.writeString(Files.createDirectories(home.resolve("npm/alpha/lib")).resolve("package.json"), "{}\n");
        Files.writeString(Files.createDirectories(home.resolve("tools/t")).resolve("x"), "tool tree\n");
        executable(home.resolve("pm/uv/0.1/bin/uv"), "#!/bin/sh\necho uv\n");
        executable(home.resolve("cache/skill-script-alpha-run/bin/run"), "#!/bin/sh\necho run\n");
        Files.writeString(home.resolve("cache/pm-uv-0.1.tar.gz"), "not a class\n");

        Files.createSymbolicLink(home.resolve("bin/cli/tool"), Path.of("../../venvs/tool/bin/tool"));
        executable(home.resolve("bin/cli/run"),
                "#!/bin/sh\nexec \"" + home + "/cache/skill-script-alpha-run/bin/run\" \"$@\"\n");
        // What an install records, so the clone can name what it leaves out.
        dev.skillmanager.artifacts.ArtifactLedger.of(
                dev.skillmanager.artifacts.ArtifactIndex.of(store).artifacts()).save(store);
        return home;
    }

    private static void executable(Path file, String body) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
        if (!file.toFile().setExecutable(true)) throw new IOException("could not chmod " + file);
    }

    /**
     * Every entry under {@code home} with what it is: a file's bytes, a link's
     * target, or a directory. Links are never followed, so this is the home's
     * own content and a change behind a link shows only in the home that owns it.
     */
    private static Map<String, String> snapshot(Path home) throws IOException {
        Map<String, String> out = new TreeMap<>();
        List<Path> paths = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(home)) {
            walk.forEach(paths::add);
        }
        for (Path path : paths) {
            String rel = home.relativize(path).toString();
            if (rel.isEmpty() || rel.startsWith("logs") || rel.startsWith("tmp")) continue;
            if (Files.isSymbolicLink(path)) out.put(rel, "-> " + Files.readSymbolicLink(path));
            else if (Files.isDirectory(path)) out.put(rel, "dir");
            else out.put(rel, Integer.toHexString(java.util.Arrays.hashCode(Files.readAllBytes(path))));
        }
        return out;
    }
}
