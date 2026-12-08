package dev.skillmanager.monorepo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.artifacts.Artifact;
import dev.skillmanager.artifacts.ArtifactBuild;
import dev.skillmanager.artifacts.ArtifactFreshness;
import dev.skillmanager.artifacts.ArtifactFreshness.Freshness;
import dev.skillmanager.artifacts.ArtifactIds;
import dev.skillmanager.artifacts.ArtifactIndex;
import dev.skillmanager.artifacts.ArtifactKind;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.lock.RequestedVersion;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.repo.BuildRunner;
import dev.skillmanager.repo.RepoBuild;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.ProvisionHomeCheckout;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-13 (#476): a mono-repo's builds go through a pinned runner, which does
 * the caching and the dirty checking.
 *
 * <p>{@code MonoRepoBuildInternal}: {@code DeclareRepoBuildRunner},
 * {@code RunRepoBuildTask}; {@code FreshnessIsTheRunnersAnswer},
 * {@code CheckoutsOfOneRepositoryShareTheRunnerStore}, the four cache modes.
 *
 * <p>No case reaches npm. The runner is a FAKE {@code moon} written into the
 * prefix the npm backend would install into. It keeps the real one's
 * contract as far as these cases read it: it prints the task list as JSON,
 * takes its input hash from a file the case moves (the oracle skill-manager
 * never computes), honours {@code MOON_CACHE} and
 * {@code MOON_CACHE_SHARED_WORKTREE_CACHE}, keeps entries under
 * {@code .moon/cache/manifests}, and writes {@code runReport.json} and
 * {@code lastRun.json} as moon 2.6.8 does.
 */
public final class MonoRepoBuildTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REPO = "acme";
    private static final String HASH_A = "aa11111111111111111111111111111111111111111111111111111111111111";
    private static final String HASH_B = "bb22222222222222222222222222222222222222222222222222222222222222";

    public static int run() throws Exception {
        return Tests.suite("MonoRepoBuildTest")

                // ------------------------------------------------- the manifest

                .test("[build]: runner, exact version, exposed targets and a wrap prefix", () -> {
                    Path repo = fixture(tmp().resolve("r"), """
                            [build]
                            runner = "moon"
                            version = "2.6.8"
                            targets = ["cli:build", "workflows:*"]
                            wrap = "capture --tag 'two words' --"
                            """);
                    RepoBuild build = RepoBuild.of(MonoRepoParser.load(repo)).orElseThrow();
                    assertEquals("moon", build.runner(), "runner");
                    assertEquals("2.6.8", build.version(), "the pin");
                    assertEquals(List.of("capture", "--tag", "two words", "--"), build.wrap(), "wrap, as words");
                    assertTrue(build.exposes("cli:build"), "a named target");
                    assertTrue(build.exposes("workflows:anything"), "a project wildcard");
                    assertFalse(build.exposes("cli:test"), "a target that is not listed");
                    assertEquals("npm:@moonrepo/cli@2.6.8", build.spec(), "the pin as the npm backend installs it");
                })

                .test("[build]: targets default to all, wrap to none; no table means no runner", () -> {
                    Path repo = fixture(tmp().resolve("r"), "[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\n");
                    RepoBuild build = RepoBuild.of(MonoRepoParser.load(repo)).orElseThrow();
                    assertTrue(build.exposes("anything:at-all"), "every target is exposed by default");
                    assertEquals(List.of(), build.wrap(), "no wrap");
                    Path none = fixture(tmp().resolve("n"), null);
                    assertTrue(RepoBuild.of(MonoRepoParser.load(none)).isEmpty(), "a manifest with no [build] has no runner");
                })

                .test("[build]: an unknown runner, an inexact version, a bad target and an open quote are refused", () -> {
                    assertRefused("[build]\nrunner = \"bazel\"\nversion = \"1.0.0\"\n", "only runner is \"moon\"");
                    assertRefused("[build]\nversion = \"2.6.8\"\n", "needs runner");
                    assertRefused("[build]\nrunner = \"moon\"\n", "exact version");
                    assertRefused("[build]\nrunner = \"moon\"\nversion = \"^2.6\"\n", "exact version");
                    assertRefused("[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\ntargets = [\"build\"]\n", "<project>:<task>");
                    assertRefused("[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\nwrap = \"a 'b\"\n", "unterminated quote");
                    // A manifest whose [build] cannot be read still loads: its members install.
                    Path repo = fixture(tmp().resolve("r"), "[build]\nrunner = \"bazel\"\nversion = \"1.0.0\"\n");
                    assertEquals(REPO, MonoRepoParser.load(repo).name(), "the manifest is not refused");
                })

                // ----------------------------------------------- the pinned runner

                .test("the pin is a CLI dependency: npm backend, one lock key, the exact version", () -> {
                    RepoBuild build = new RepoBuild("moon", "2.6.8", List.of(), List.of());
                    CliDependency dep = build.dependency();
                    assertEquals("npm", dep.backend(), "provisioned through the npm backend");
                    assertEquals("@moonrepo/cli@2.6.8", dep.packageRef(), "the package and the pin");
                    assertEquals("moon", dep.onPath(), "the executable it provides");
                    RequestedVersion.Requested requested = RequestedVersion.of(dep);
                    assertEquals("@moonrepo/cli", requested.tool(), "lock key");
                    assertEquals("2.6.8", requested.version(), "locked version");
                })

                .test("a home that has not provisioned the pin: no binary, a refusal naming the command, no problem", () -> {
                    try (Fixture f = Fixture.create("")) {
                        BuildRunner.View view = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertFalse(view.provisioned(), "not provisioned");
                        assertContains(view.refusal(), "skill-manager repo provision acme", "the refusal names the fix");
                        assertEquals(List.of(), view.problems(), "not provisioned is a state, not a disagreement");
                        assertTrue(view.notes().stream().anyMatch(n -> n.contains("not provisioned")), "and is noted");
                        assertEquals(Map.of(REPO, view.build().dependency()), BuildRunner.declared(f.root),
                                "the mono-repo claims its runner");
                    }
                })

                .test("provisioning a home that holds the pin records its lock row; the mono-repo is the requester", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        BuildRunner.Provisioned done = quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        assertTrue(done.view().provisioned() && done.view().pinMatches(), "the pin is held");
                        assertEquals(null, done.view().refusal(), "a run is allowed");
                        // MRC-17 (#496): the row is the repository's own, npm/<repo>/@moonrepo/cli.
                        assertEquals("acme/@moonrepo/cli", BuildRunner.lockTool(REPO), "the row's key");
                        CliLock.Entry row = CliLock.load(f.root).get("npm", BuildRunner.lockTool(REPO));
                        assertTrue(row != null, "a cli-lock.toml row");
                        assertEquals(null, CliLock.load(f.root).get("npm", "@moonrepo/cli"),
                                "and none under the package name every mono-repo would share");
                        assertEquals("2.6.8", row.version(), "at the pinned version");
                        assertEquals(List.of(REPO), row.requestedBy(), "requested by the mono-repo");
                        assertEquals("npm:@moonrepo/cli@2.6.8", row.spec(), "with the declared spec");
                        // The native executable the package carries is used: a run needs no node.
                        assertContains(done.view().binary().toString(), "core-test/moon", "the native binary");
                    }
                })

                .test("a home holding another version than the pin: a problem, and a run is refused", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.5.0");
                        BuildRunner.View view = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertTrue(view.provisioned() && !view.pinMatches(), "held at another version");
                        assertTrue(view.problems().stream().anyMatch(p -> p.contains("pin mismatch")
                                && p.contains("2.6.8") && p.contains("2.5.0")), "reported as a pin mismatch: " + view.problems());
                        assertContains(view.refusal(), "Reinstall the pin", "and a run is refused");
                    }
                })

                // ------------------------------------------ the store, per mode

                .test("shared, primary checkout: the store is placed under the user's shared store, entries kept", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        // An entry built before the store was placed.
                        Path early = checkout.resolve(".moon/cache/manifests/ee/early");
                        Files.createDirectories(early.getParent());
                        Files.writeString(early, "x");
                        BuildRunner.View before = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertEquals(Mode.SHARED, before.mode(), "shared is the default");
                        assertEquals("monorepo", before.decision().layer().wire(), "stated at the mono-repo layer");
                        assertFalse(before.placed(), "not placed yet");
                        assertEquals(checkout.resolve(".moon/cache"), before.store(), "the store is in the checkout until placed");

                        BuildRunner.View view = quietly(() -> BuildRunner.provision(f.root, REPO, false, null)).view();
                        assertTrue(view.placed(), "placed");
                        assertTrue(view.userStore().startsWith(f.sharedStore), "under the shared store: " + view.userStore());
                        assertFalse(view.userStore().startsWith(f.root.root()), "outside the home");
                        for (String part : List.of("blobs", "manifests")) {
                            Path link = checkout.resolve(".moon/cache").resolve(part);
                            assertTrue(Files.isSymbolicLink(link), part + " is a link");
                            assertEquals(view.userStore().resolve(part).toRealPath(), link.toRealPath(), part + " names the store");
                        }
                        assertTrue(Files.isRegularFile(view.userStore().resolve("manifests/ee/early")),
                                "an entry already in the checkout was moved into the store");
                        assertEquals(view.userStore(), view.store(), "entries are read and written there");
                        assertEquals(Map.of("MOON_CACHE", "read-write", "MOON_EXPERIMENT_CAS_OUTPUTS_CACHE", "true",
                                "MOON_CACHE_SHARED_WORKTREE_CACHE", "true"), view.env(), "the environment of a run");
                    }
                })

                .test("the four modes: environment, where entries are, and whether the checkout keeps its links", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));

                        BuildRunner.View priv = quietly(() -> BuildRunner.provision(f.root, REPO, false, Mode.PRIVATE)).view();
                        assertEquals(Mode.PRIVATE, priv.mode(), "the home's own layer decides");
                        assertEquals("home", priv.decision().layer().wire(), "decided by the home");
                        assertEquals("false", priv.env().get("MOON_CACHE_SHARED_WORKTREE_CACHE"), "private: no shared worktree cache");
                        assertEquals(checkout.resolve(".moon/cache"), priv.store(), "private: this checkout's own store");
                        assertFalse(Files.isSymbolicLink(checkout.resolve(".moon/cache/blobs")), "private: the links are removed");

                        BuildRunner.View none = quietly(() -> BuildRunner.provision(f.root, REPO, false, Mode.NONE)).view();
                        assertEquals(Map.of("MOON_CACHE", "off"), none.env(), "none: the runner cache is off");
                        assertEquals(null, none.store(), "none: no store");

                        BuildRunner.View shared = quietly(() -> BuildRunner.provision(f.root, REPO, false, Mode.SHARED)).view();
                        assertTrue(shared.placed(), "shared again: placed again");

                        // link needs a parent home: resolved in a child.
                        SkillStore child = f.child(f.root, "wt");
                        f.fakeRunner(child, "2.6.8");
                        BuildRunner.View link = quietly(() -> BuildRunner.provision(child, REPO, false, Mode.LINK)).view();
                        assertEquals(Mode.LINK, link.mode(), "link");
                        assertTrue(link.readOnly(), "read-only");
                        assertEquals("read", link.env().get("MOON_CACHE"), "link: the store is read and never written");
                        assertEquals("true", link.env().get("MOON_CACHE_SHARED_WORKTREE_CACHE"), "link: the primary's store");
                        assertEquals(shared.userStore(), link.store(), "link: the same store as the primary's");
                    }
                })

                .test("a git worktree of the primary shares the primary's store and places nothing of its own", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        BuildRunner.View primary = quietly(() -> BuildRunner.provision(f.root, REPO, false, null)).view();
                        SkillStore child = f.child(f.root, "wt");
                        f.fakeRunner(child, "2.6.8");
                        BuildRunner.Provisioned done = quietly(() -> BuildRunner.provision(child, REPO, false, null));
                        BuildRunner.View view = done.view();
                        assertEquals(Holding.WORKTREE, view.holding(), "the child holds a git worktree");
                        assertTrue(view.linkedWorktree(), "of the primary clone");
                        assertEquals(primary.checkout().toRealPath(), view.mainCheckout().toRealPath(), "whose store it uses");
                        assertEquals(primary.userStore(), view.store(), "one store for both checkouts");
                        assertFalse(Files.exists(view.checkout().resolve(".moon/cache/blobs"), LinkOption.NOFOLLOW_LINKS),
                                "the worktree keeps no store of its own");
                        assertFalse(done.actions().stream().anyMatch(a -> a.contains("placed")), "and places nothing");
                    }
                })

                .test("workspace settings: missing ones are a problem; --fix writes them and keeps every other line", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Path ws = checkout.resolve(".moon/workspace.yml");
                        Files.writeString(ws, "# kept\nprojects:\n  cli: 'cli'\ncache:\n  lifetime: '7 days'\n");
                        BuildRunner.View view = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertTrue(view.problems().stream().anyMatch(p -> p.contains("experiments.casOutputsCache: true")
                                && p.contains("cache.unstable_sharedWorktreeCache: true") && p.contains("--fix")),
                                "both settings named, with the fix: " + view.problems());
                        assertEquals("# kept\nprojects:\n  cli: 'cli'\ncache:\n  lifetime: '7 days'\n", Files.readString(ws),
                                "a read rewrites nothing");
                        // The environment carries both, so a run through skt shares anyway.
                        assertEquals("true", view.env().get("MOON_EXPERIMENT_CAS_OUTPUTS_CACHE"), "given through the environment");

                        BuildRunner.View fixed = quietly(() -> BuildRunner.provision(f.root, REPO, true, null)).view();
                        assertEquals(List.of(), fixed.problems(), "no problem after --fix");
                        String text = Files.readString(ws);
                        assertContains(text, "# kept\nprojects:\n  cli: 'cli'\n", "other lines kept");
                        assertContains(text, "cache:\n  unstable_sharedWorktreeCache: true\n  lifetime: '7 days'", "added under the existing table");
                        assertContains(text, "experiments:\n  casOutputsCache: true", "a missing table is appended");
                    }
                })

                .test("[[cache.dir]] env entries reach a run's environment, paths made absolute by the directory's mode", () -> {
                    String dirs = """
                            [build]
                            runner = "moon"
                            version = "2.6.8"

                            [[cache.dir]]
                            name = "target"
                            path = "cli/target"
                            mode = "shared"
                            env = { CARGO_TARGET_DIR = "cli/target", CARGO_INCREMENTAL = "0" }

                            [[cache.dir]]
                            name = "venv"
                            path = "cli/.venv"
                            env = { UV_PROJECT_ENVIRONMENT = "cli/.venv" }

                            [[cache.dir]]
                            name = "off"
                            path = "cli/off"
                            mode = "none"
                            env = { NEVER = "cli/off" }
                            """;
                    try (Fixture f = Fixture.create(dirs)) {
                        SkillStore child = f.child(f.root, "wt");
                        BuildRunner.View primary = BuildRunner.view(f.root, REPO).orElseThrow();
                        BuildRunner.View view = BuildRunner.view(child, REPO).orElseThrow();
                        Map<String, String> env = view.env();
                        assertEquals(primary.checkout().toRealPath().resolve("cli/target").toString(),
                                Path.of(env.get("CARGO_TARGET_DIR")).toString().replace(
                                        primary.checkout().toString(), primary.checkout().toRealPath().toString()),
                                "shared: one directory for every worktree, in the primary checkout");
                        assertEquals("0", env.get("CARGO_INCREMENTAL"), "a value that is not a path is passed as written");
                        assertEquals(view.checkout().resolve("cli/.venv").toString(), env.get("UV_PROJECT_ENVIRONMENT"),
                                "private (the default): in this checkout");
                        assertFalse(env.containsKey("NEVER"), "a directory whose mode is none gives no variable");
                    }
                })

                // ------------------------------------- targets, artifacts, freshness

                .test("each exposed target is ONE artifact; none without a provisioned runner", () -> {
                    String only = "[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\ntargets = [\"cli:*\", \"workflows:smoke\"]\n";
                    try (Fixture f = Fixture.create(only)) {
                        assertEquals(List.of(), targetIds(f.root), "no runner provisioned: no target artifacts");
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        BuildRunner.View view = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertEquals(List.of("cli:build", "cli:test", "workflows:smoke"),
                                BuildRunner.targets(view).stream().map(BuildRunner.Target::target).toList(),
                                "the runner's list, filtered by [build] targets (workflows:other is not exposed)");
                        assertEquals(List.of("repo-build-target:acme/cli:build", "repo-build-target:acme/cli:test",
                                        "repo-build-target:acme/workflows:smoke"), targetIds(f.root), "one artifact each");
                        Artifact build = ArtifactIndex.of(f.root)
                                .byId(ArtifactIds.repoBuildTarget(REPO, "cli:build")).orElseThrow();
                        assertEquals(ArtifactKind.REPO_BUILD_TARGET, build.kind(), "kind");
                        assertEquals(REPO, build.owner(), "owned by the mono-repo");
                        assertEquals("sh build.sh", build.recorded().get("command"), "the command, as the runner states it");
                        assertEquals("cli/build", build.recorded().get("outputs"), "declared outputs");
                        assertEquals("runner-on-run", build.recorded().get("freshness"), "freshness is asked of the runner");
                    }
                })

                .test("freshness is the runner's answer: undecided until it ran, its last hash after, stale when it failed", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        String id = ArtifactIds.repoBuildTarget(REPO, "cli:build");

                        ArtifactFreshness.Verdict never = verdict(f.root, id);
                        assertEquals(Freshness.UNVERIFIABLE, never.freshness(), "never run: undecided");
                        assertContains(never.reason(), "has not run it in this checkout", "and says why");
                        assertContains(never.reason(), "skt moon run cli:build", "and how to ask");

                        f.hash(checkout, HASH_A);
                        BuildRunner.RunResult first = f.run(f.root, "run", "cli:build");
                        assertEquals(0, first.exitCode(), "the run");
                        assertEquals("miss", first.targets().get(0).cache(), "a real build");
                        ArtifactFreshness.Verdict ran = verdict(f.root, id);
                        assertEquals(Freshness.UNVERIFIABLE, ran.freshness(), "after a run it is still the runner's to say");
                        assertContains(ran.reason(), "from input hash aa1111", "the runner's hash is reported");
                        assertContains(ran.reason(), "cache miss", "and whether that run was a hit");
                        Artifact after = ArtifactIndex.of(f.root).byId(id).orElseThrow();
                        assertEquals(HASH_A, after.recorded().get("last_run_hash"), "recorded: the runner's hash");
                        assertEquals("true", after.actual().get("store_holds_last_run"), "the store holds that entry");
                        assertEquals(Artifact.Agreement.UNVERIFIABLE, after.agreement(), "skill-manager compares nothing");

                        // An input moves. skill-manager hashes nothing, so NOTHING it reports moves
                        // until the runner runs: the hash recorded is still the last run's.
                        Files.writeString(checkout.resolve("cli/main.py"), "print('edited')\n");
                        assertEquals(HASH_A, ArtifactIndex.of(f.root).byId(id).orElseThrow().recorded().get("last_run_hash"),
                                "an edit moves no hash of skill-manager's: it has none");
                        assertEquals(Freshness.UNVERIFIABLE, verdict(f.root, id).freshness(), "and it does not claim current");

                        f.hash(checkout, HASH_B);
                        f.exit(checkout, 3);
                        BuildRunner.RunResult failed = f.run(f.root, "run", "cli:build");
                        assertEquals(3, failed.exitCode(), "the runner's exit code is the run's");
                        ArtifactFreshness.Verdict stale = verdict(f.root, id);
                        assertEquals(Freshness.STALE, stale.freshness(), "the runner's last run failed: stale");
                        assertContains(stale.reason(), "exit 3", "with the exit code");
                    }
                })

                .test("a second worktree home takes the target from the first one's store without building", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        f.hash(primary, HASH_A);
                        assertEquals("miss", f.run(f.root, "run", "cli:build").targets().get(0).cache(), "built once");
                        assertEquals(1, f.builds(primary), "one real build in the primary");

                        SkillStore child = f.child(f.root, "wt");
                        f.fakeRunner(child, "2.6.8");
                        quietly(() -> BuildRunner.provision(child, REPO, false, null));
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        f.hash(worktree, HASH_A);
                        BuildRunner.RunResult second = f.run(child, "run", "cli:build");
                        assertEquals("hit", second.targets().get(0).cache(), "a cache hit in the second checkout");
                        assertEquals(0, f.builds(worktree), "and no real build there");
                        BuildRunner.View view = BuildRunner.view(child, REPO).orElseThrow();
                        BuildRunner.LastRun last = BuildRunner.lastRun(view, BuildRunner.targets(view).get(0)).orElseThrow();
                        assertEquals("hit", last.cache(), "repo show reports the hit");
                        assertEquals(HASH_A, last.hash(), "under the runner's hash");

                        // private: a store of its own, so the same key is really built.
                        SkillStore own = f.child(f.root, "wt-private");
                        f.fakeRunner(own, "2.6.8");
                        quietly(() -> BuildRunner.provision(own, REPO, false, Mode.PRIVATE));
                        Path ownTree = MonoRepos.homeCheckout(own, REPO);
                        f.hash(ownTree, HASH_A);
                        assertEquals("miss", f.run(own, "run", "cli:build").targets().get(0).cache(), "private: built");

                        // link: a miss builds here and is NOT archived.
                        SkillStore linked = f.child(f.root, "wt-link");
                        f.fakeRunner(linked, "2.6.8");
                        quietly(() -> BuildRunner.provision(linked, REPO, false, Mode.LINK));
                        Path linkTree = MonoRepos.homeCheckout(linked, REPO);
                        f.hash(linkTree, HASH_A);
                        assertEquals("hit", f.run(linked, "run", "cli:build").targets().get(0).cache(), "link: reads the store");
                        f.hash(linkTree, HASH_B);
                        assertEquals("miss", f.run(linked, "run", "cli:build").targets().get(0).cache(), "link: a miss builds here");
                        BuildRunner.View linkView = BuildRunner.view(linked, REPO).orElseThrow();
                        assertFalse(Files.exists(linkView.store().resolve("manifests/bb").resolve(HASH_B.substring(2))),
                                "link: and the store is not written");

                        // none: nothing is cached, so the same key builds every time.
                        SkillStore off = f.child(f.root, "wt-none");
                        f.fakeRunner(off, "2.6.8");
                        quietly(() -> BuildRunner.provision(off, REPO, false, Mode.NONE));
                        Path offTree = MonoRepos.homeCheckout(off, REPO);
                        f.hash(offTree, HASH_A);
                        assertEquals("miss", f.run(off, "run", "cli:build").targets().get(0).cache(), "none: built");
                        assertEquals("miss", f.run(off, "run", "cli:build").targets().get(0).cache(), "none: built again");
                    }
                })

                .test("build on a target artifact delegates to the runner; --all does not run a repository's tasks", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        String id = ArtifactIds.repoBuildTarget(REPO, "cli:build");
                        ArtifactIndex index = ArtifactIndex.of(f.root);
                        ArtifactFreshness freshness = ArtifactFreshness.of(index, f.root);
                        ArtifactBuild.Plan named = ArtifactBuild.of(index, freshness, f.root,
                                ArtifactBuild.Scope.NAMED, List.of(id), false);
                        ArtifactBuild.Step step = named.steps().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
                        assertEquals(ArtifactBuild.Action.REBUILD, step.action(), "a named target is handed to its producer");
                        assertContains(step.producer(), "moon@2.6.8", "the producer is the pinned runner");
                        assertContains(step.reason(), "delegated to the runner", "and the decision is the runner's");
                        assertEquals(null, step.dep(), "no installer backend is involved");
                        ArtifactBuild.Plan all = ArtifactBuild.of(index, freshness, f.root,
                                ArtifactBuild.Scope.ALL, List.of(), false);
                        assertFalse(all.steps().stream().anyMatch(s -> s.kind() == ArtifactKind.REPO_BUILD_TARGET),
                                "--all selects installs, not a repository's tasks");
                    }
                })

                // ------------------------------------------------------ the run log

                .test("a run appends ONE line of the documented shape, under the wrap prefix", () -> {
                    String wrapped = "[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\nwrap = \"/usr/bin/env WRAPPED=yes\"\n";
                    try (Fixture f = Fixture.create(wrapped)) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        f.hash(checkout, HASH_A);
                        BuildRunner.View view = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertEquals(List.of("/usr/bin/env", "WRAPPED=yes", view.binary().toString(), "run", "cli:build"),
                                BuildRunner.command(view, List.of("run", "cli:build")), "wrap, then the pinned runner, then the arguments");
                        f.run(f.root, "run", "cli:build");
                        assertEquals("yes", Files.readString(checkout.resolve(".fake-moon/wrapped")).strip(),
                                "the runner ran under the wrapper");
                        f.run(f.root, "sync");

                        Path log = BuildRunner.runLog(f.root, REPO);
                        assertEquals(f.root.root().resolve("logs/repo-build/acme.jsonl"), log, "the log's path");
                        List<String> lines = Files.readAllLines(log);
                        assertEquals(1, lines.size(), "one line per run of targets; `moon sync` is not one");
                        JsonNode line = JSON.readTree(lines.get(0));
                        List<String> keys = new ArrayList<>();
                        line.fieldNames().forEachRemaining(keys::add);
                        assertEquals(List.of("schema", "at", "door", "repo", "home", "checkout", "commit", "dirty",
                                "runner", "runner_version", "args", "wrap", "cache_mode", "targets", "exit_code",
                                "wall_ms"), keys, "the line's fields, in order");
                        assertEquals(1, line.get("schema").asInt(), "schema");
                        assertEquals("skill-manager build", line.get("door").asText(), "who ran it");
                        assertEquals(checkout.toString(), line.get("checkout").asText(), "the checkout");
                        assertEquals(MonoRepoFixture.head(checkout), line.get("commit").asText(), "its commit");
                        assertEquals("shared", line.get("cache_mode").asText(), "the store's mode");
                        assertEquals("[\"run\",\"cli:build\"]", line.get("args").toString(), "the arguments");
                        JsonNode target = line.get("targets").get(0);
                        List<String> targetKeys = new ArrayList<>();
                        target.fieldNames().forEachRemaining(targetKeys::add);
                        assertEquals(List.of("target", "hash", "hash_origin", "cache", "status", "exit_code", "duration_ms"),
                                targetKeys, "a target's fields, in order");
                        assertEquals("cli:build", target.get("target").asText(), "target");
                        assertEquals(HASH_A, target.get("hash").asText(), "the runner's input hash");
                        assertEquals("runner", target.get("hash_origin").asText(), "whose hash it is");
                        assertEquals("miss", target.get("cache").asText(), "hit or miss");
                    }
                })

                // ------------------------------------------------ repo show, repo env

                .test("repo show --json: the build section, its targets and what the runner last said", () -> {
                    try (Fixture f = Fixture.create("")) {
                        JsonNode bare = show(f.root);
                        assertEquals("false", bare.at("/build/provisioned").toString(), "not provisioned yet");
                        assertEquals(0, bare.at("/problems").size(), "which is not a problem");
                        assertContains(bare.at("/build/targets_error").asText(), "not provisioned", "and the targets are not read");

                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        f.hash(checkout, HASH_A);
                        f.run(f.root, "run", "cli:build");
                        JsonNode doc = show(f.root);
                        JsonNode build = doc.get("build");
                        for (String key : List.of("declared", "runner", "version", "package", "wrap", "exposes",
                                "provisioned", "installed_version", "pin_matches", "binary", "lock", "run_in",
                                "runnable", "refusal", "door", "cache", "env", "run_log", "run_log_schema",
                                "freshness", "notes", "targets", "targets_error")) {
                            assertTrue(build.has(key), "build." + key);
                        }
                        assertEquals("moon", build.get("runner").asText(), "runner");
                        assertEquals("2.6.8", build.get("version").asText(), "pin");
                        assertEquals("true", build.get("pin_matches").toString(), "the pin is held");
                        assertEquals("skt moon", build.get("door").asText(), "the door");
                        assertEquals("runner-on-run", build.get("freshness").asText(), "how freshness is asked");
                        assertEquals("shared", build.at("/cache/mode").asText(), "store mode");
                        assertEquals("true", build.at("/cache/placed").toString(), "placed");
                        assertEquals(BuildRunner.runLog(f.root, REPO).toString(), build.get("run_log").asText(), "the run log");
                        JsonNode target = null;
                        for (JsonNode t : build.get("targets")) if ("cli:build".equals(t.get("target").asText())) target = t;
                        assertTrue(target != null, "cli:build is listed");
                        assertEquals("repo-build-target:acme/cli:build", target.get("artifact").asText(), "its artifact id");
                        assertEquals("passed", target.get("state").asText(), "state");
                        assertEquals(HASH_A, target.at("/last_run/hash").asText(), "the runner's hash");
                        assertEquals("miss", target.at("/last_run/cache").asText(), "hit or miss");
                        assertEquals("true", target.at("/last_run/store_holds").toString(), "the store holds it");
                        JsonNode never = null;
                        for (JsonNode t : build.get("targets")) if ("cli:test".equals(t.get("target").asText())) never = t;
                        assertEquals("never-run", never.get("state").asText(), "a target the runner has not run");
                        assertTrue(never.get("last_run").isNull(), "has no last run");
                        // The runner's store is a declared cache directory of the repository.
                        assertContains(doc.at("/cache/dirs").toString(), "\"name\":\"moon-store\"", "moon-store is in the cache description");
                    }
                })

                .test("repo env: finds the mono-repo that owns a directory; refuses outside one and without [build]", () -> {
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Captured in = capture(new RepoCommand.EnvCmd(f.root, null, checkout.resolve("cli")));
                        assertEquals(0, in.rc, "inside the checkout");
                        JsonNode doc = JSON.readTree(in.stdout);
                        assertEquals(REPO, doc.get("name").asText(), "the owning mono-repo");
                        assertEquals(checkout.toString(), doc.get("checkout").asText(), "its checkout");
                        assertEquals("true", doc.at("/build/runnable").toString(), "a run is allowed");
                        assertEquals("read-write", doc.at("/build/env/MOON_CACHE").asText(), "with the store environment");
                        assertFalse(doc.get("build").has("targets"), "and no target query: one cheap call");

                        Captured out = capture(new RepoCommand.EnvCmd(f.root, null, f.tmp));
                        assertEquals(RepoCommand.UNKNOWN_NAME_EXIT_CODE, out.rc, "outside every checkout");
                        assertEquals("no_repo", JSON.readTree(out.stdout).get("error").asText(), "said as an error document");
                    }
                    try (Fixture f = Fixture.create(null)) {
                        Captured none = capture(new RepoCommand.EnvCmd(f.root, REPO, null));
                        assertEquals(RepoCommand.UNREADABLE_EXIT_CODE, none.rc, "no [build] table");
                        assertEquals("no_build", JSON.readTree(none.stdout).get("error").asText(), "said as an error document");
                        assertEquals("false", show(f.root).at("/build/declared").toString(),
                                "and repo show says the mono-repo declares no build");
                        assertFalse(show(f.root).at("/cache/dirs").toString().contains("moon-store"),
                                "a mono-repo with no [build] table has no runner store");
                    }
                })

                // ------------------------------------------- MRC-17 (#496) review

                .test("MRC-17: two mono-repos pinning different runner versions keep one record each", () -> {
                    // pr-490 #3.
                    try (Fixture f = Fixture.create("")) {
                        f.second("zeta", "2.7.0");
                        f.fakeRunner(f.root, REPO, "2.6.8");
                        f.fakeRunner(f.root, "zeta", "2.7.0");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        quietly(() -> BuildRunner.provision(f.root, "zeta", false, null));
                        BuildRunner.View acme = BuildRunner.view(f.root, REPO).orElseThrow();
                        BuildRunner.View zeta = BuildRunner.view(f.root, "zeta").orElseThrow();
                        assertEquals(List.of(), zeta.problems(), "the second repository has no problem");
                        assertEquals(List.of(), acme.problems(), "and the first one's pin did not move");
                        assertEquals("2.6.8", acme.lock().version(), "acme's record names acme's pin");
                        assertEquals(List.of(REPO), acme.lock().requestedBy(), "requested by acme alone");
                        assertEquals("2.7.0", zeta.lock().version(), "zeta's record names zeta's pin");
                        assertEquals(List.of("zeta"), zeta.lock().requestedBy(), "requested by zeta alone");
                        assertFalse(acme.lock().tool().equals(zeta.lock().tool()), "two rows, not one");
                        // Nothing compares the two pins as one shared CLI.
                        assertEquals(Map.of(), dev.skillmanager.lock.CliClaimants.livePins(
                                f.root, "npm", "@moonrepo/cli", Map.of()), "neither claims the package's shared row");
                        CliLock lock = CliLock.load(f.root);
                        assertEquals(List.of(), dev.skillmanager.lock.CliClaimants.prune(lock, f.root, Map.of()),
                                "and a sync's prune drops neither requester");
                        // Provisioning again changes nothing.
                        assertEquals(List.of(), quietly(() -> BuildRunner.provision(f.root, REPO, false, null)).actions(),
                                "a second provision of acme has nothing to do");

                        // Removing one leaves the other's record.
                        dev.skillmanager.effects.MonoRepoRemover.Outcome gone = quietly(() ->
                                dev.skillmanager.effects.MonoRepoRemover.remove(f.root, null, "zeta", false));
                        assertEquals(0, gone.exitCode(), gone.detail());
                        CliLock after = CliLock.load(f.root);
                        dev.skillmanager.lock.CliClaimants.prune(after, f.root, Map.of());
                        after.save(f.root);
                        BuildRunner.View left = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertEquals("2.6.8", left.lock().version(), "acme's record is as it was");
                        assertEquals(List.of(REPO), left.lock().requestedBy(), "and still acme's");
                        assertEquals(List.of(), left.problems(), "with no problem");
                    }
                })

                .test("MRC-17: a shared row an older version wrote is read, and provisioning moves each repository to its own", () -> {
                    // pr-490 #3: the state a home with two mono-repos was left in.
                    try (Fixture f = Fixture.create("")) {
                        f.second("zeta", "2.7.0");
                        f.fakeRunner(f.root, REPO, "2.6.8");
                        f.fakeRunner(f.root, "zeta", "2.7.0");
                        quietly(() -> BuildRunner.provision(f.root, "zeta", false, null));
                        CliLock lock = CliLock.load(f.root);
                        CliLock.Entry own = lock.get("npm", BuildRunner.lockTool("zeta"));
                        lock.remove("npm", BuildRunner.lockTool("zeta"));
                        lock.put(own.withTool("@moonrepo/cli").withRequester(REPO));
                        lock.save(f.root);

                        BuildRunner.View before = BuildRunner.view(f.root, REPO).orElseThrow();
                        assertTrue(before.problems().stream().anyMatch(p -> p.contains("pin moved")
                                && p.contains("repo provision acme")), "the old row is reported, with the command: " + before.problems());
                        BuildRunner.Provisioned done = quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        assertEquals(List.of(), done.view().problems(), "and that command clears it");
                        assertEquals("2.6.8", done.view().lock().version(), "acme's own row names acme's pin");
                        assertEquals(List.of("zeta"), CliLock.load(f.root).get("npm", "@moonrepo/cli").requestedBy(),
                                "the old row keeps the repository that has not been provisioned since");
                        quietly(() -> BuildRunner.provision(f.root, "zeta", false, null));
                        assertEquals(null, CliLock.load(f.root).get("npm", "@moonrepo/cli"), "and goes with its last one");
                        assertEquals("2.7.0", BuildRunner.view(f.root, "zeta").orElseThrow().lock().version(), "zeta's own row");
                        assertEquals(List.of(), BuildRunner.view(f.root, "zeta").orElseThrow().problems(), "no problem");
                    }
                })

                .test("MRC-17: repo provision --cache link is refused in a home with no parent, and writes nothing", () -> {
                    // pr-490 #1.
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path policy = dev.skillmanager.policy.HomePolicy.file(f.root);
                        String before = Files.exists(policy) ? Files.readString(policy) : null;
                        Captured refused = capture(new RepoCommand.ProvisionCmd(f.root, REPO).cache("link"));
                        assertTrue(refused.rc != 0, "refused: rc " + refused.rc + " " + refused.stdout);
                        assertContains(refused.stdout + refused.stderr, "has no parent home", "with the reason");
                        assertContains(refused.stdout + refused.stderr, "Nothing was changed", "and that nothing changed");
                        assertContains(refused.stdout + refused.stderr, "--cache shared", "and what to run");
                        assertEquals(before, Files.exists(policy) ? Files.readString(policy) : null,
                                "the home's policy file is as it was");
                        assertFalse(dev.skillmanager.policy.CacheDescription.HomeFile.read(f.root).own().dirs()
                                .stream().anyMatch(d -> BuildRunner.STORE_DIR.equals(d.name())),
                                "no moon-store entry was stated");
                        assertEquals(null, CliLock.load(f.root).get("npm", BuildRunner.lockTool(REPO)),
                                "and nothing was provisioned");
                    }
                })

                .test("MRC-17: --fix adds a setting at the indent of the keys beside it", () -> {
                    // pr-490 #2.
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path ws = MonoRepos.homeCheckout(f.root, REPO).resolve(".moon/workspace.yml");
                        Files.writeString(ws, "projects:\n    cli: 'cli'\ncache:\n    # how long\n    lifetime: '7 days'\n");
                        BuildRunner.View fixed = quietly(() -> BuildRunner.provision(f.root, REPO, true, null)).view();
                        String text = Files.readString(ws);
                        assertContains(text, "cache:\n    unstable_sharedWorktreeCache: true\n    # how long\n    lifetime: '7 days'\n",
                                "added at the four spaces the table uses");
                        assertTrue(fixed.workspace().sharesAcrossWorktrees(), "and the file reads back with both settings");
                        assertEquals(List.of(), fixed.problems(), "no problem after --fix");
                    }
                })

                .test("MRC-17: --fix on a file it cannot edit safely changes nothing and says what to add", () -> {
                    // pr-490 #2. A `cache:` table written twice: YAML keeps the last, the edit reaches the first.
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path ws = MonoRepos.homeCheckout(f.root, REPO).resolve(".moon/workspace.yml");
                        String twice = "projects:\n  cli: 'cli'\ncache:\n  lifetime: '1 day'\ncache:\n  lifetime: '7 days'\n";
                        Files.writeString(ws, twice);
                        String said = null;
                        try {
                            quietly(() -> BuildRunner.provision(f.root, REPO, true, null));
                        } catch (IOException refused) {
                            said = refused.getMessage();
                        }
                        assertTrue(said != null, "refused");
                        assertEquals(twice, Files.readString(ws), "the file is as it was");
                        assertContains(said, "was not changed", "the refusal says so");
                        assertContains(said, "unstable_sharedWorktreeCache: true", "and what to add by hand");
                        // An inline table is refused the same way.
                        String inline = "projects:\n  cli: 'cli'\ncache: {lifetime: '7 days'}\n";
                        Files.writeString(ws, inline);
                        try {
                            quietly(() -> BuildRunner.provision(f.root, REPO, true, null));
                            throw new AssertionError("an inline table was edited");
                        } catch (IOException refused) {
                            assertContains(refused.getMessage(), "was not changed", "inline: said");
                        }
                        assertEquals(inline, Files.readString(ws), "inline: the file is as it was");
                    }
                })

                .test("MRC-17: the target list is kept by commit, runner config and pin; an unchanged checkout asks the runner once", () -> {
                    // pr-490 #6, pr-492 #2.
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        JsonNode first = show(f.root).at("/build/targets");
                        assertEquals(4, first.size(), "the runner's targets");
                        assertEquals(1, f.queries(checkout), "asked once");
                        assertEquals(first, show(f.root).at("/build/targets"), "a second repo show lists the same targets");
                        assertEquals(4, targetIds(f.root).size(), "the artifact list holds them");
                        verdict(f.root, ArtifactIds.repoBuildTarget(REPO, "cli:build"));
                        assertEquals(0, capture(new RepoCommand.EnvCmd(f.root, REPO, null)).rc, "repo env");
                        dev.skillmanager.store.MonoRepoDerivedData.afterCheckoutMove(f.root, REPO, checkout);
                        assertEquals(1, f.queries(checkout),
                                "repo show, artifacts, freshness, repo env and a derived-data write spawned nothing more");

                        // A file the runner reads moved: asked again, once.
                        Files.writeString(checkout.resolve("cli/moon.yml"), "tasks: {}\n");
                        show(f.root);
                        show(f.root);
                        assertEquals(2, f.queries(checkout), "a new moon.yml: asked again, once");
                        // The commit moved: asked again, once.
                        MonoRepoFixture.commit(checkout);
                        show(f.root);
                        show(f.root);
                        assertEquals(3, f.queries(checkout), "a new commit: asked again, once");
                    }
                })

                .test("MRC-17: a runner that hangs holds no read and no checkout move: targets unknown, with the command", () -> {
                    // pr-490 #6, pr-492 #2.
                    String earlier = System.getProperty("skill-manager.runner.query.timeout.ms");
                    System.setProperty("skill-manager.runner.query.timeout.ms", "1500");
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Files.createDirectories(checkout.resolve(".fake-moon"));
                        Files.writeString(checkout.resolve(".fake-moon/hang"), "");
                        long t0 = System.nanoTime();
                        JsonNode doc = show(f.root);
                        long ms = (System.nanoTime() - t0) / 1_000_000;
                        assertTrue(ms < 10_000, "repo show came back in " + ms + " ms");
                        assertEquals("false", doc.at("/build/targets_known").toString(), "the targets are unknown, not none");
                        assertContains(doc.at("/build/targets_error").asText(), "did not finish", "and why");
                        assertContains(doc.at("/problems").toString(), "skt moon query tasks", "a problem names the command that lists them");
                        assertEquals(List.of(), targetIds(f.root), "no target artifact is made up");

                        // The step that moves a checkout is not failed, and its file says the same.
                        long t1 = System.nanoTime();
                        quietly(() -> {
                            dev.skillmanager.store.MonoRepoDerivedData.afterCheckoutMove(f.root, REPO, checkout);
                            return null;
                        });
                        assertTrue((System.nanoTime() - t1) / 1_000_000 < 10_000, "the move's hook came back");
                        Map<String, Object> file = dev.skillmanager.repo.MonoRepoDataGenerator.read(f.root, REPO);
                        assertEquals(false, ((Map<?, ?>) file.get("build")).get("targets_known"), "the derived file says unknown");

                        // Once the runner answers, the file is reported as not current, with its command.
                        Files.delete(checkout.resolve(".fake-moon/hang"));
                        JsonNode later = show(f.root);
                        assertEquals("true", later.at("/build/targets_known").toString(), "the targets are read");
                        assertEquals(4, later.at("/build/targets").size(), "all of them");
                        assertEquals("false", later.at("/derived/current").toString(), "the file written without them is not current");
                        assertContains(later.at("/problems").toString(), "repo derive", "and the problem names the command");
                    } finally {
                        if (earlier == null) System.clearProperty("skill-manager.runner.query.timeout.ms");
                        else System.setProperty("skill-manager.runner.query.timeout.ms", earlier);
                    }
                })

                .test("MRC-17: placing the store keeps a checkout entry that differs from the store's copy", () -> {
                    // pr-490 #5.
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Path userStore = BuildRunner.view(f.root, REPO).orElseThrow().userStore();
                        Files.createDirectories(checkout.resolve(".moon/cache/manifests/ee"));
                        Files.writeString(checkout.resolve(".moon/cache/manifests/ee/same"), "one");
                        Files.writeString(checkout.resolve(".moon/cache/manifests/ee/differs"), "mine");
                        Files.createDirectories(userStore.resolve("manifests/ee"));
                        Files.writeString(userStore.resolve("manifests/ee/same"), "one");
                        Files.writeString(userStore.resolve("manifests/ee/differs"), "theirs");

                        BuildRunner.Provisioned done = quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        assertTrue(done.view().placed(), "placed");
                        assertEquals("theirs", Files.readString(userStore.resolve("manifests/ee/differs")),
                                "the store's copy is not overwritten");
                        Path kept = checkout.resolve(".moon/cache/manifests.not-merged/ee/differs");
                        assertTrue(Files.isRegularFile(kept), "the checkout's differing copy is kept");
                        assertEquals("mine", Files.readString(kept), "with its bytes");
                        assertFalse(Files.exists(checkout.resolve(".moon/cache/manifests.not-merged/ee/same")),
                                "an identical copy is not kept twice");
                        assertTrue(done.view().problems().stream().anyMatch(p -> p.contains("manifests.not-merged")
                                && p.contains("rm -r")), "repo show reports it with what to do: " + done.view().problems());
                        dev.skillmanager.shared.util.Fs.deleteRecursive(checkout.resolve(".moon/cache/manifests.not-merged"));
                        assertEquals(List.of(), BuildRunner.view(f.root, REPO).orElseThrow().problems(),
                                "and stops once the directory is removed");
                    }
                })

                .test("MRC-17: a failed or rolled-back build program runs no runner step", () -> {
                    // pr-490 #4.
                    dev.skillmanager.effects.SkillEffect rebuild = new dev.skillmanager.effects.SkillEffect
                            .RebuildCliArtifact("cli-shim:npm/x", "unit", new RepoBuild("moon", "2.6.8", List.of(), List.of()).dependency(), false);
                    var ok = dev.skillmanager.effects.EffectReceipt.ok(rebuild);
                    var failed = dev.skillmanager.effects.EffectReceipt.failed(rebuild, "boom");
                    var skipped = dev.skillmanager.effects.EffectReceipt.skipped(rebuild, "already there");
                    assertFalse(dev.skillmanager.commands.BuildCommand.programFailed(List.of(ok, skipped), 0, 0), "a clean program");
                    assertTrue(dev.skillmanager.commands.BuildCommand.programFailed(List.of(ok, failed), 0, 0), "a failed effect");
                    assertTrue(dev.skillmanager.commands.BuildCommand.programFailed(List.of(ok), 0, 1), "a rollback");
                    assertTrue(dev.skillmanager.commands.BuildCommand.programFailed(List.of(ok), 4, 0), "a halt");
                    try (Fixture f = Fixture.create("")) {
                        f.fakeRunner(f.root, "2.6.8");
                        quietly(() -> BuildRunner.provision(f.root, REPO, false, null));
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        f.hash(checkout, HASH_A);
                        String id = ArtifactIds.repoBuildTarget(REPO, "cli:build");
                        ArtifactIndex index = ArtifactIndex.of(f.root);
                        ArtifactBuild.Step step = ArtifactBuild.of(index, ArtifactFreshness.of(index, f.root), f.root,
                                ArtifactBuild.Scope.NAMED, List.of(id), false).steps().stream()
                                .filter(s -> s.id().equals(id)).findFirst().orElseThrow();
                        Map<String, String> outcomes = dev.skillmanager.artifacts.BuildReport.outcomes();
                        Captured said = capture(() -> dev.skillmanager.commands.BuildCommand.runRunnerSteps(
                                f.root, List.of(step), false, true, outcomes) ? 0 : 1);
                        assertEquals(1, said.rc, "the build is not reported as done");
                        assertEquals(0, f.builds(checkout), "the runner did not run");
                        assertFalse(Files.exists(BuildRunner.runLog(f.root, REPO)), "and logged no run");
                        assertEquals(dev.skillmanager.artifacts.BuildReport.SKIPPED, outcomes.get(id), "the target is reported as skipped");
                        assertContains(said.stdout + said.stderr, "not run", "the output says the targets were not run");
                        assertContains(said.stdout + said.stderr, "cli:build", "and names them");
                        // The same steps after a program that passed do run.
                        Captured ran = capture(() -> dev.skillmanager.commands.BuildCommand.runRunnerSteps(
                                f.root, List.of(step), false, false, outcomes) ? 0 : 1);
                        assertEquals(0, ran.rc, "after a clean program the target runs");
                        assertEquals(1, f.builds(checkout), "once");
                    }
                })

                .runAll();
    }

    // ---------------------------------------------------------------- fixture

    /** The fake runner: see the class comment. Runs in the checkout root. */
    private static final String FAKE_MOON = """
            #!/bin/sh
            root="$PWD"
            state="$root/.fake-moon"
            if [ -n "${WRAPPED:-}" ]; then mkdir -p "$state"; echo "$WRAPPED" > "$state/wrapped"; fi
            case "$1" in
              query)
                mkdir -p "$state"; echo query >> "$state/queries"
                if [ -f "$state/hang" ]; then sleep 20; fi
                cat <<'JSON'
            {"tasks": {
              "cli": {
                "build": {"command": "sh", "args": ["build.sh"], "inputs": [{"glob": "src/**/*"}, {"file": "build.sh"}],
                          "outputs": [{"file": "build"}], "outputFiles": {"cli/build": {}}, "target": "cli:build", "type": "build"},
                "test": {"command": "sh", "args": ["test.sh"], "inputs": [], "outputs": [], "outputFiles": {},
                         "target": "cli:test", "type": "test"}},
              "workflows": {
                "smoke": {"command": "sh", "args": ["smoke.sh"], "inputs": [], "outputs": [], "outputFiles": {},
                          "target": "workflows:smoke", "type": "test"},
                "other": {"command": "sh", "args": ["other.sh"], "inputs": [], "outputs": [], "outputFiles": {},
                          "target": "workflows:other", "type": "test"}}}}
            JSON
                exit 0 ;;
              run) ;;
              *) exit 0 ;;
            esac
            target="$2"
            project="${target%%:*}"
            task="${target##*:}"
            hash="$(cat "$state/hash")"
            code="$(cat "$state/exit" 2>/dev/null || echo 0)"
            main="$(git worktree list --porcelain 2>/dev/null | sed -n '1s/^worktree //p')"
            [ -n "$main" ] || main="$root"
            if [ "${MOON_CACHE_SHARED_WORKTREE_CACHE:-}" = "true" ]; then store="$main/.moon/cache"; else store="$root/.moon/cache"; fi
            entry="$store/manifests/$(printf %s "$hash" | cut -c1-2)/$(printf %s "$hash" | cut -c3-)"
            mkdir -p "$root/.moon/cache"
            status=passed
            ops='{"meta":{"type":"task-execution","exitCode":'"$code"'}}'
            if [ "${MOON_CACHE:-}" != "off" ] && [ -e "$entry" ]; then
              status=cached
              ops='{"meta":{"type":"output-hydration"}}'
              code=0
            else
              echo built >> "$state/builds"
              [ "$code" = "0" ] || status=failed
              if [ "$status" = "passed" ] && [ "${MOON_CACHE:-}" = "read-write" ]; then
                mkdir -p "$(dirname "$entry")"
                : > "$entry"
              fi
            fi
            if [ "${MOON_CACHE:-}" = "read-write" ]; then
              mkdir -p "$root/.moon/cache/states/$project/$task"
              printf '{"exitCode":%s,"hash":"%s","lastRunTime":1700000000000,"target":"%s"}' "$code" "$hash" "$target" \\
                > "$root/.moon/cache/states/$project/$task/lastRun.json"
            fi
            printf '{"actions":[{"label":"SyncWorkspace","node":{"action":"sync-workspace"},"status":"passed"},{"label":"RunTask(%s)","node":{"action":"run-task","params":{"target":"%s"}},"status":"%s","duration":{"secs":0,"nanos":7000000},"operations":[{"meta":{"type":"hash-generation","hash":"%s"}},%s]}],"context":{"targetStates":{"%s":{"state":"%s","hash":"%s"}}}}' \\
              "$target" "$target" "$status" "$hash" "$ops" "$target" "$status" "$hash" > "$root/.moon/cache/runReport.json"
            exit "$code"
            """;

    private static final class Fixture implements AutoCloseable {
        final Path tmp;
        final Path sharedStore;
        final TestHarness harness;
        final SkillStore root;
        private final String earlierStore;

        private Fixture(Path tmp, TestHarness harness, Path sharedStore, String earlierStore) {
            this.tmp = tmp;
            this.harness = harness;
            this.root = harness.store();
            this.sharedStore = sharedStore;
            this.earlierStore = earlierStore;
        }

        /**
         * A root home with mono-repo {@code acme} installed from a bare
         * repository. {@code extra} replaces the fixture's {@code [build]}
         * table (and may add tables); null removes it.
         */
        static Fixture create(String extra) throws IOException {
            Path tmp = Files.createTempDirectory("mono-build-").toRealPath();
            Path work = fixture(tmp.resolve("work"), extra);
            MonoRepoFixture.commit(work);
            Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
            Path sharedStore = tmp.resolve("shared-store");
            String earlier = System.getProperty(SharedStore.PROPERTY);
            System.setProperty(SharedStore.PROPERTY, sharedStore.toString());
            TestHarness harness = TestHarness.createIn(tmp.resolve("root-home"));
            Fixture f = new Fixture(tmp, harness, sharedStore, earlier);
            MonoRepoInstaller.Outcome done = quietly(() -> MonoRepoInstaller.install(f.root, null,
                    "git+file://" + bare, null,
                    new MonoRepoInstaller.Options(true, false, false, false, false, false)));
            assertEquals(0, done.exitCode(), "fixture: the mono-repo installs");
            return f;
        }

        /** A home cloned from {@code parent}, holding a git worktree of its checkout. */
        SkillStore child(SkillStore parent, String name) throws IOException {
            SkillStore child = MonoRepoFixture.home(tmp.resolve(name).resolve(".skill-manager"));
            HomeProvenance.recordDescent(parent.root(), child.root());
            ProvisionHomeCheckout.Outcome done = quietly(() ->
                    ProvisionHomeCheckout.provision(parent, child, REPO, null));
            assertEquals(Holding.WORKTREE, done.holding(), "fixture: the child holds a worktree");
            return child;
        }

        /** What the npm backend would have installed into {@code store} for the mono-repo, as a fake. */
        void fakeRunner(SkillStore store, String version) throws IOException {
            fakeRunner(store, REPO, version);
        }

        void fakeRunner(SkillStore store, String repo, String version) throws IOException {
            Path pkg = BuildRunner.prefix(store, repo).resolve("lib/node_modules/@moonrepo/cli");
            Path exe = pkg.resolve("node_modules/@moonrepo/core-test/moon");
            Files.createDirectories(exe.getParent());
            Files.writeString(pkg.resolve("package.json"),
                    "{\"name\": \"@moonrepo/cli\", \"version\": \"" + version + "\"}\n");
            Files.writeString(exe, FAKE_MOON);
            if (!exe.toFile().setExecutable(true)) throw new IOException("chmod " + exe);
        }

        /**
         * A second mono-repo in the root home, pinning {@code version}: one
         * skill of its own, so no member name meets {@code acme}'s.
         */
        void second(String name, String version) throws IOException {
            Path work = tmp.resolve(name + "-work");
            MonoRepoFixture.write(work, name);
            for (String dir : List.of("skills", "plugins", "fixtures")) {
                dev.skillmanager.shared.util.Fs.deleteRecursive(work.resolve(dir));
            }
            MonoRepoFixture.skill(work.resolve("skills/" + name + "-only"), name + "-only");
            Path manifest = work.resolve("skill-manager-repo.toml");
            String table = "[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\n";
            Files.writeString(manifest, Files.readString(manifest).replace(table,
                    "[build]\nrunner = \"moon\"\nversion = \"" + version + "\"\n"));
            Files.writeString(work.resolve(".gitignore"), ".moon/cache/\n.fake-moon/\n");
            MonoRepoFixture.commit(work);
            Path bare = MonoRepoFixture.bare(work, tmp.resolve(name + "-remote.git"));
            MonoRepoInstaller.Outcome done = quietly(() -> MonoRepoInstaller.install(root, null,
                    "git+file://" + bare, null,
                    new MonoRepoInstaller.Options(true, false, false, false, false, false)));
            assertEquals(0, done.exitCode(), "fixture: the second mono-repo installs");
        }

        /** How many times the fake runner was asked for its task list in {@code checkout}. */
        int queries(Path checkout) throws IOException {
            Path log = checkout.resolve(".fake-moon/queries");
            return Files.isRegularFile(log) ? Files.readAllLines(log).size() : 0;
        }

        /** Move the runner's input hash for {@code checkout}: the oracle. */
        void hash(Path checkout, String hash) throws IOException {
            Files.createDirectories(checkout.resolve(".fake-moon"));
            Files.writeString(checkout.resolve(".fake-moon/hash"), hash);
            Files.deleteIfExists(checkout.resolve(".fake-moon/exit"));
        }

        void exit(Path checkout, int code) throws IOException {
            Files.writeString(checkout.resolve(".fake-moon/exit"), String.valueOf(code));
        }

        int builds(Path checkout) throws IOException {
            Path log = checkout.resolve(".fake-moon/builds");
            return Files.isRegularFile(log) ? Files.readAllLines(log).size() : 0;
        }

        BuildRunner.RunResult run(SkillStore store, String... args) throws IOException {
            BuildRunner.View view = BuildRunner.view(store, REPO).orElseThrow();
            return BuildRunner.run(view, store, List.of(args), "skill-manager build");
        }

        @Override public void close() {
            if (earlierStore == null) System.clearProperty(SharedStore.PROPERTY);
            else System.setProperty(SharedStore.PROPERTY, earlierStore);
            harness.close();
        }
    }

    /** The MRC-10 fixture tree with its {@code [build]} table replaced by {@code build}; null removes it. */
    private static Path fixture(Path dir, String build) throws IOException {
        MonoRepoFixture.write(dir, REPO);
        Path manifest = dir.resolve("skill-manager-repo.toml");
        String text = Files.readString(manifest);
        String table = "[build]\nrunner = \"moon\"\nversion = \"2.6.8\"\n";
        if (!text.contains(table)) throw new IOException("fixture: the [build] table moved");
        String replacement = build == null ? "" : build.isEmpty() ? table : build;
        Files.writeString(manifest, text.replace(table, replacement));
        Files.writeString(dir.resolve(".gitignore"), ".moon/cache/\n.fake-moon/\n");
        return dir;
    }

    private static void assertRefused(String build, String expected) throws IOException {
        Path repo = fixture(tmp().resolve("r"), build);
        try {
            RepoBuild.of(MonoRepoParser.load(repo));
        } catch (IOException refused) {
            assertContains(refused.getMessage(), expected, "refusal");
            assertContains(refused.getMessage(), "skill-manager-repo.toml", "naming the file");
            return;
        }
        throw new AssertionError("expected a refusal holding: " + expected);
    }

    private static List<String> targetIds(SkillStore store) throws IOException {
        return ArtifactIndex.of(store).artifacts().stream()
                .filter(a -> a.kind() == ArtifactKind.REPO_BUILD_TARGET).map(Artifact::id).sorted().toList();
    }

    private static ArtifactFreshness.Verdict verdict(SkillStore store, String id) throws IOException {
        return ArtifactFreshness.of(ArtifactIndex.of(store), store).of(id);
    }

    private static JsonNode show(SkillStore store) throws Exception {
        RepoCommand.ShowCmd show = new RepoCommand.ShowCmd(store, REPO);
        setJson(show);
        Captured out = capture(show);
        assertEquals(0, out.rc, "repo show --json");
        return JSON.readTree(out.stdout);
    }

    private static void setJson(Object command) throws Exception {
        var field = command.getClass().getDeclaredField("json");
        field.setAccessible(true);
        field.setBoolean(command, true);
    }

    private static Path tmp() throws IOException {
        return Files.createTempDirectory("mono-build-manifest-").toRealPath();
    }

    private interface Body<T> { T get() throws Exception; }

    /** Run {@code body} with stdout and stderr discarded: provisioning and installs narrate. */
    private static <T> T quietly(Body<T> body) throws IOException {
        PrintStream out = System.out;
        PrintStream err = System.err;
        try {
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            return body.get();
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    private record Captured(int rc, String stdout, String stderr) {}

    private static Captured capture(Callable<Integer> command) throws Exception {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int rc = command.call();
            return new Captured(rc, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }

    @SuppressWarnings("unused")
    private static long count(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).count();
        }
    }
}
