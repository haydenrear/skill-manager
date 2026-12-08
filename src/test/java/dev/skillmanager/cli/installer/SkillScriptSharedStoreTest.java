package dev.skillmanager.cli.installer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.artifacts.Artifact;
import dev.skillmanager.artifacts.ArtifactBuild;
import dev.skillmanager.artifacts.ArtifactFreshness;
import dev.skillmanager.artifacts.ArtifactIds;
import dev.skillmanager.artifacts.ArtifactIndex;
import dev.skillmanager.commands.CacheCommand;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-7 (#470): a skill-script environment in mode {@code shared}, through the
 * real backend, a real script and a real (temporary) store.
 *
 * <p>The claims: the script runs once for any number of homes; each home's copy
 * is its own and names no other home; a changed input is a new entry and never
 * an edit; the artifact DAG names the entry; and mode {@code private} does
 * exactly what it did, without the store ever being opened.
 */
public final class SkillScriptSharedStoreTest {

    private static final String UNIT = "alpha";
    private static final String TOOL = "alpha-tool";
    private static final String TREE = "cache/skill-script-" + UNIT + "-" + TOOL;
    private static final ObjectMapper JSON = new ObjectMapper();

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("SkillScriptSharedStoreTest");

        suite.test("shared: the script runs once, and the second home materializes without running it", () -> {
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", true);
            SkillStore second = scene.home("second", true);

            InstallOutcome a = install(first, false);
            InstallOutcome b = install(second, false);

            assertEquals(InstallOutcome.INSTALLED, a, "first home");
            assertEquals(InstallOutcome.INSTALLED, b, "second home");
            assertEquals(1, scene.runs(), "the install script ran once for two homes");
            assertEquals(1, logs(first), "the home that built the entry holds the script's log");
            assertEquals(0, logs(second), "no skill-script run is logged in the second home");

            List<SharedStore.Entry> entries = scene.store().list();
            assertEquals(1, entries.size(), "one store entry");
            assertEquals(List.of("bin/cli/" + TOOL, TREE), entries.get(0).outputs(),
                    "the entry is what the script wrote under bin/cli and cache");
            assertEquals(UNIT, entries.get(0).facts().get("unit"), "facts: unit");
            assertEquals(2L, scene.store().references(entries.get(0).key()).stream()
                    .filter(SharedStore.Reference::live).count(), "both homes reference it");

            for (SkillStore home : List.of(first, second)) {
                assertContains(runTool(home), home.root() + "/" + TREE + "/bin",
                        "the tool runs out of the home it is in");
                assertEquals(home.root() + "/skills/" + UNIT + "/src\n",
                        Files.readString(home.root().resolve(TREE + "/editable.pth")),
                        "a path into the unit names this home's unit");
            }
            assertNamesNeither(second, first.root().toString(), "the building home");
            assertNamesNeither(second, scene.storeRoot.toString(), "the store");
            assertNamesNeither(first, scene.storeRoot.toString(), "the store");
            assertFalse(Files.isSymbolicLink(second.root().resolve(TREE)),
                    "the tree is a directory of the home's own, not a link");
        });

        suite.test("shared: the entry holds no link into the home that built it", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("only", true);
            install(home, false);
            SharedStore.Entry entry = scene.store().list().get(0);
            try (var walk = Files.walk(entry.payload())) {
                for (Path p : walk.toList()) {
                    assertFalse(Files.isSymbolicLink(p), "a link was left in the entry: " + p);
                }
            }
            try (var top = Files.list(entry.payload())) {
                assertEquals(List.of("bin", "cache"),
                        top.map(p -> p.getFileName().toString()).sorted().toList(),
                        "the staging view of the home was removed before publishing");
            }
        });

        suite.test("private: the script runs in the home with the home's own paths, and no store is opened", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("private", false);

            InstallOutcome outcome = install(home, false);
            CliLock lock = CliLock.load(home);
            CliInstallRecorder.record(lock, new InstallerRegistry(), dep(home), home, UNIT);
            lock.save(home);

            assertEquals(InstallOutcome.INSTALLED, outcome, "installed");
            assertEquals(1, scene.runs(), "the script ran");
            String env = Files.readString(home.root().resolve(TREE + "/env.txt"));
            assertContains(env, "SKILL_MANAGER_HOME=" + home.root() + "\n", "HOME is the home");
            assertContains(env, "SKILL_MANAGER_BIN_DIR=" + home.cliBinDir() + "\n", "BIN_DIR");
            assertContains(env, "SKILL_MANAGER_CACHE_DIR=" + home.cacheDir() + "\n", "CACHE_DIR");
            assertContains(env, "SKILL_DIR=" + home.skillDir(UNIT) + "\n", "SKILL_DIR");
            assertFalse(Files.exists(scene.storeRoot), "the shared store was never created");
            assertFalse(Files.exists(home.root().resolve(SharedStore.HOME_RECORD)),
                    "the home records no materialization");
            Artifact shim = ArtifactIndex.of(home).byId(ArtifactIds.cliShim("skill-script", TOOL))
                    .orElseThrow();
            assertTrue(shim.inputs().stream().noneMatch(i -> i.startsWith("shared-store:")),
                    "and its artifact names no store entry: " + shim.inputs());
        });

        suite.test("shared: an unchanged fingerprint with the tool in place is skipped, as in private", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("skip", true);
            installAndRecord(home);
            String recorded = Files.readString(home.root().resolve(SharedStore.HOME_RECORD));

            InstallOutcome again = install(home, false);

            assertEquals(InstallOutcome.ALREADY_PRESENT, again, "nothing to do");
            assertEquals(1, scene.runs(), "no script run");
            assertEquals(recorded, Files.readString(home.root().resolve(SharedStore.HOME_RECORD)),
                    "and nothing re-materialized");
        });

        suite.test("shared: a changed script is a new entry; the old entry is not touched", () -> {
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", true);
            SkillStore second = scene.home("second", true);
            install(first, false);
            install(second, false);
            SharedStore.Entry old = scene.store().list().get(0);
            String before = digest(old.dir());

            Path script = first.skillDir(UNIT).resolve("skill-scripts/install.sh");
            Files.writeString(script, Files.readString(script) + "\n# edited\n");
            InstallOutcome outcome = install(first, false);

            assertEquals(InstallOutcome.INSTALLED, outcome, "the first home rebuilt");
            assertEquals(2, scene.runs(), "its changed inputs were built once");
            assertEquals(2, scene.store().list().size(), "into a second entry");
            assertEquals(before, digest(old.dir()), "the first entry is byte for byte what it was");
            SharedStore.Key now = SharedStore.materialized(first.root(), "skill-script",
                    SkillScriptBackend.slot(UNIT, dep(first))).orElseThrow().key();
            assertFalse(now.equals(old.key()), "the first home holds the new entry");
            assertEquals(List.of(second.root()), scene.store().references(old.key()).stream()
                            .filter(SharedStore.Reference::live).map(SharedStore.Reference::home).toList(),
                    "the old entry is still the second home's, and only its");
            assertEquals(List.of(old.key()), scene.store().prune(false).kept().stream()
                            .map(SharedStore.Entry::key).filter(k -> k.equals(old.key())).toList(),
                    "so a prune keeps it");
        });

        suite.test("shared: a home whose unit bytes differ outside skill-scripts builds its own entry", () -> {
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", true);
            SkillStore edited = scene.home("edited", true);
            Files.writeString(edited.skillDir(UNIT).resolve("src/module.py"), "VALUE = 2\n");

            install(first, false);
            install(edited, false);

            assertEquals(2, scene.runs(), "different sources are not served one build");
            assertEquals(2, scene.store().list().size(), "two entries");
        });

        suite.test("shared: a forced run over unchanged inputs re-materializes and runs no script", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("force", true);
            install(home, false);
            Files.delete(home.root().resolve(TREE + "/editable.pth"));
            String before = digest(scene.store().list().get(0).dir());

            InstallOutcome outcome = install(home, true);

            assertEquals(InstallOutcome.INSTALLED, outcome, "installed");
            assertEquals(1, scene.runs(), "the entry was not rebuilt");
            assertTrue(Files.exists(home.root().resolve(TREE + "/editable.pth")),
                    "the home's tree is the entry's again");
            assertEquals(before, digest(scene.store().list().get(0).dir()), "the entry is untouched");
        });

        suite.test("shared: a script that writes its binary outside the home it is given is refused, and nothing is published", () -> {
            Scene scene = Scene.create();
            Path elsewhere = scene.tmp.resolve("elsewhere");
            Files.createDirectories(elsewhere);
            SkillStore home = scene.home("stray", true, """
                    #!/bin/sh
                    set -eu
                    printf '#!/bin/sh\\necho stray\\n' > "%s/%s"
                    chmod +x "%s/%s"
                    """.formatted(elsewhere, TOOL, elsewhere, TOOL));
            try {
                install(home, false);
                throw new AssertionError("expected a refusal");
            } catch (IOException expected) {
                assertContains(expected.getMessage(), "cannot be shared", "says why");
                assertContains(expected.getMessage(), "cache set skill-script private", "and what to do");
            }
            assertEquals(0, scene.store().list().size(), "no entry");
            assertFalse(Files.exists(home.cliBinDir().resolve(TOOL)), "no shim in the home");
        });

        suite.test("a home set back to private and rebuilt releases its reference", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("back", true);
            installAndRecord(home);
            SharedStore.Key key = scene.store().list().get(0).key();

            Files.writeString(home.root().resolve("home.policy.toml"), "policy = \"live\"\n");
            assertEquals(InstallOutcome.ALREADY_PRESENT, install(home, false),
                    "changing the description alone moves nothing");
            assertEquals(1, scene.store().references(key).size(), "still referenced");

            install(home, true);

            assertEquals(2, scene.runs(), "the script ran in the home");
            assertTrue(SharedStore.materialized(home.root()).isEmpty(), "the home records nothing");
            assertEquals(0, scene.store().references(key).size(), "the reference is gone");
            assertContains(runTool(home), home.root().toString(), "and the tool is the home's own build");
        });

        // pr-486 #4.
        suite.test("MRC-17: a private re-run that FAILS over a materialized tree leaves no claim on the store entry", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("fails", true);
            installAndRecord(home);
            SharedStore.Key key = scene.store().list().get(0).key();
            assertEquals(1, scene.store().references(key).size(), "precondition: the home references the entry");

            // Back to private, and a script that writes into the tree and then fails.
            Files.writeString(home.root().resolve("home.policy.toml"), "policy = \"live\"\n");
            Files.writeString(home.skillDir(UNIT).resolve("skill-scripts/install.sh"), """
                    #!/bin/sh
                    echo "half written" > "$SKILL_MANAGER_CACHE_DIR/skill-script-$SKILL_NAME-%s/editable.pth"
                    exit 3
                    """.formatted(TOOL));
            try {
                install(home, false);
                throw new AssertionError("expected the failing script to fail the install");
            } catch (IOException expected) {
                assertContains(expected.getMessage(), "exited 3", "the script's failure is reported");
            }
            assertEquals("half written\n", Files.readString(home.root().resolve(TREE + "/editable.pth")),
                    "precondition: the failed script wrote into the tree the home took from the store");
            assertTrue(SharedStore.materialized(home.root()).isEmpty(),
                    "the home no longer records the tree as the entry's: "
                            + SharedStore.materialized(home.root()));
            assertEquals(0, scene.store().references(key).size(),
                    "and the store holds no reference from this home");
        });

        // pr-486 #5.
        suite.test("MRC-17: a script that leaves *.egg-info in the unit does not change the entry's key", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("egg", true);
            // What `pip install -e "$SKILL_DIR"` leaves behind in the unit it installs.
            Path script = home.skillDir(UNIT).resolve("skill-scripts/install.sh");
            Files.writeString(script, Files.readString(script) + """
                    mkdir -p "$SKILL_DIR/alpha.egg-info" "$SKILL_DIR/src/__pycache__" "$SKILL_DIR/.eggs"
                    echo "Name: alpha" > "$SKILL_DIR/alpha.egg-info/PKG-INFO"
                    echo bytecode > "$SKILL_DIR/src/__pycache__/module.cpython-312.pyc"
                    echo bytecode > "$SKILL_DIR/src/module.pyc"
                    echo egg > "$SKILL_DIR/.eggs/README.txt"
                    """);
            install(home, false);
            assertTrue(Files.isRegularFile(home.skillDir(UNIT).resolve("alpha.egg-info/PKG-INFO")),
                    "precondition: the build wrote into the unit it was given");
            assertEquals(1, scene.store().list().size(), "one entry");

            InstallOutcome again = install(home, true);

            assertEquals(InstallOutcome.INSTALLED, again, "installed");
            assertEquals(1, scene.runs(), "the forced run materialized the entry; the script did not run again");
            assertEquals(1, scene.store().list().size(), "and no second entry was published");

            // An authored file is still an input: the key is not weakened for those.
            Files.writeString(home.skillDir(UNIT).resolve("src/module.py"), "VALUE = 3\n");
            install(home, true);
            assertEquals(2, scene.runs(), "an edited source is another build");
            assertEquals(2, scene.store().list().size(), "and another entry");
        });

        suite.test("the artifact DAG names the store entry as the shim's and the tree's input", () -> {
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", true);
            SkillStore second = scene.home("second", true);
            installAndRecord(first);
            installAndRecord(second);
            SharedStore.Key key = scene.store().list().get(0).key();
            String input = ArtifactIds.sharedStoreInput("skill-script", key.fingerprint());
            String shimId = ArtifactIds.cliShim("skill-script", TOOL);
            String treeId = ArtifactIds.provisionedTree("cache", "skill-script-" + UNIT + "-" + TOOL);

            ArtifactIndex index = ArtifactIndex.of(second);
            Artifact shim = index.byId(shimId).orElseThrow();
            Artifact tree = index.byId(treeId).orElseThrow();
            assertTrue(shim.inputs().contains(input), "shim inputs: " + shim.inputs());
            assertTrue(tree.inputs().contains(input), "tree inputs: " + tree.inputs());
            assertEquals(key.toString(), shim.recorded().get("store_entry"), "recorded on the shim");
            ArtifactFreshness fresh = ArtifactFreshness.of(index, second);
            assertEquals(ArtifactFreshness.Freshness.CURRENT, fresh.of(shimId).freshness(),
                    "current: " + fresh.of(shimId).reason());
            assertTrue(fresh.graph().unresolvedInputs(shimId).stream()
                            .noneMatch(i -> i.startsWith("shared-store:")),
                    "the entry is outside the home, not a dangling edge");

            // A moved input: stale, the plan says what the rebuild does, and
            // the rebuild lands on a NEW entry that the DAG then names.
            Path script = second.skillDir(UNIT).resolve("skill-scripts/install.sh");
            Files.writeString(script, Files.readString(script) + "\n# edited\n");
            ArtifactIndex moved = ArtifactIndex.of(second);
            ArtifactFreshness stale = ArtifactFreshness.of(moved, second);
            assertEquals(ArtifactFreshness.Freshness.STALE, stale.of(shimId).freshness(),
                    "stale after the edit: " + stale.of(shimId).reason());
            ArtifactBuild.Step step = ArtifactBuild.of(moved, stale, second,
                            ArtifactBuild.Scope.STALE, List.of(), false).rebuilds().stream()
                    .filter(s -> s.id().equals(shimId)).findFirst().orElseThrow();
            assertContains(step.reason(), "shared store entry " + key, "the plan names the entry");
            assertContains(step.reason(), "never rewrites an entry in place", "and the rule");

            installAndRecord(second);
            ArtifactIndex rebuilt = ArtifactIndex.of(second);
            Artifact after = rebuilt.byId(shimId).orElseThrow();
            assertFalse(after.inputs().contains(input), "the old entry is no longer its input");
            assertTrue(after.inputs().stream().anyMatch(i -> i.startsWith("shared-store:skill-script/")),
                    "a new entry is: " + after.inputs());
            assertEquals(ArtifactFreshness.Freshness.CURRENT,
                    ArtifactFreshness.of(rebuilt, second).of(shimId).freshness(), "current again");
            assertTrue(ArtifactIndex.of(first).byId(shimId).orElseThrow().inputs().contains(input),
                    "the first home still names the entry it holds");
        });

        suite.test("a lock row recording other inputs than the entry the tree came from is stale", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("mismatch", true);
            installAndRecord(home);
            CliLock lock = CliLock.load(home);
            CliLock.Entry row = lock.get("skill-script", TOOL);
            lock.recordInstall("skill-script", TOOL, "9.9.9", row.spec(), null, UNIT,
                    dev.skillmanager.lock.Fingerprint.resolved("f".repeat(64), "test"), TOOL);
            lock.save(home);

            ArtifactFreshness.Verdict verdict = ArtifactFreshness.of(ArtifactIndex.of(home), home)
                    .of(ArtifactIds.cliShim("skill-script", TOOL));

            assertEquals(ArtifactFreshness.Freshness.STALE, verdict.freshness(), "stale");
            assertContains(verdict.reason(), "materialized from shared store entry", "and says why");
        });

        suite.test("cache store list and prune: entries, the homes holding each, and only unreferenced removed", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("listed", true);
            install(home, false);
            scene.store().publish(new SharedStore.Key("skill-script", "9".repeat(64)), null,
                    java.util.Map.of("unit", "loose"), staging -> {
                        Files.createDirectories(staging.resolve("cache/loose"));
                        Files.writeString(staging.resolve("cache/loose/file"), "x");
                        return List.of("cache/loose");
                    });

            JsonNode listed = JSON.readTree(capture(new CacheCommand.StoreListCmd(),
                    "--store", scene.storeRoot.toString(), "--json"));
            assertEquals(scene.storeRoot.toString(), listed.get("store").asText(), "store");
            assertEquals(2, listed.get("entries").size(), "two entries");
            JsonNode held = null;
            JsonNode loose = null;
            for (JsonNode entry : listed.get("entries")) {
                if ("loose".equals(entry.get("facts").get("unit").asText())) loose = entry;
                else held = entry;
            }
            assertTrue(held.get("referenced").asBoolean(), "the home's entry is referenced");
            assertEquals(home.root().toString(),
                    held.get("references").get(0).get("home").asText(), "by that home");
            assertEquals(SkillScriptBackend.slot(UNIT, dep(home)),
                    held.get("references").get(0).get("slot").asText(), "for that slot");
            assertFalse(loose.get("referenced").asBoolean(), "the other is not");

            String human = capture(new CacheCommand.StoreListCmd(), "--store", scene.storeRoot.toString());
            assertContains(human, "referenced: " + home.root(), "human: the home");
            assertContains(human, "by no home", "human: the unreferenced entry");

            JsonNode rehearsal = JSON.readTree(capture(new CacheCommand.StorePruneCmd(),
                    "--store", scene.storeRoot.toString(), "--dry-run", "--json"));
            assertTrue(rehearsal.get("dry_run").asBoolean(), "dry run");
            assertEquals(1, rehearsal.get("removed").size(), "would remove one");
            assertEquals(2, scene.store().list().size(), "and removed none");

            JsonNode pruned = JSON.readTree(capture(new CacheCommand.StorePruneCmd(),
                    "--store", scene.storeRoot.toString(), "--json"));
            assertEquals("9".repeat(64), pruned.get("removed").get(0).get("fingerprint").asText(),
                    "removed the unreferenced entry");
            assertEquals(1, pruned.get("kept").size(), "kept the referenced one");
            assertEquals(1, scene.store().list().size(), "on disk too");
            assertContains(runTool(home), home.root().toString(), "the home's tool still runs");
        });

        return suite.runAll();
    }

    // ------------------------------------------------------------- fixture

    /** One temporary store and any number of homes holding the same unit. */
    private record Scene(Path tmp, Path storeRoot, Path counter) {

        static Scene create() throws IOException {
            Path tmp = Files.createTempDirectory("ss-shared-").toRealPath();
            // The store directory is NOT created: a test that expects mode
            // private never to open it asserts that it still does not exist.
            Scene scene = new Scene(tmp, tmp.resolve("store"), tmp.resolve("runs.log"));
            System.setProperty(SharedStore.PROPERTY, scene.storeRoot.toString());
            return scene;
        }

        SharedStore store() {
            return SharedStore.at(storeRoot);
        }

        int runs() throws IOException {
            return Files.isRegularFile(counter) ? Files.readAllLines(counter).size() : 0;
        }

        SkillStore home(String name, boolean shared) throws Exception {
            // Writes through SKILL_MANAGER_HOME for the shim and through
            // SKILL_MANAGER_CACHE_DIR for the tree, as real installers do, and
            // bakes absolute paths into both, as real installers do.
            return home(name, shared, """
                    #!/bin/sh
                    set -eu
                    echo run >> "%s"
                    tree="$SKILL_MANAGER_CACHE_DIR/skill-script-$SKILL_NAME-%s"
                    mkdir -p "$tree/bin" "$SKILL_MANAGER_HOME/bin/cli"
                    printf '#!/bin/sh\\necho "tool from $(cd "$(dirname "$0")" && pwd)"\\n' > "$tree/bin/%s"
                    chmod +x "$tree/bin/%s"
                    echo "$SKILL_DIR/src" > "$tree/editable.pth"
                    env | grep '^SKILL_' | sort > "$tree/env.txt"
                    printf '#!/bin/sh\\nexec "%%s/bin/%s" "$@"\\n' "$tree" > "$SKILL_MANAGER_HOME/bin/cli/%s"
                    chmod +x "$SKILL_MANAGER_HOME/bin/cli/%s"
                    """.formatted(counter, TOOL, TOOL, TOOL, TOOL, TOOL, TOOL));
        }

        SkillStore home(String name, boolean shared, String script) throws Exception {
            SkillStore store = new SkillStore(tmp.resolve(name).resolve(".skill-manager"));
            store.init();
            Path unit = store.skillDir(UNIT);
            Files.createDirectories(unit.resolve("skill-scripts"));
            Files.createDirectories(unit.resolve("src"));
            Files.writeString(unit.resolve("src/module.py"), "VALUE = 1\n");
            Files.writeString(unit.resolve("SKILL.md"),
                    "---\nname: " + UNIT + "\ndescription: fixture\n---\nbody\n");
            Files.writeString(unit.resolve("skill-manager.toml"), """
                    [skill]
                    name = "%s"
                    version = "0.1.0"
                    description = "shared store fixture"

                    [[cli_dependencies]]
                    spec = "skill-script:%s"
                    on_path = "%s"

                    [cli_dependencies.install.any]
                    script = "install.sh"
                    binary = "%s"
                    """.formatted(UNIT, TOOL, TOOL, TOOL));
            Files.writeString(unit.resolve("skill-scripts/install.sh"), script);
            new UnitStore(store).write(new InstalledUnit(UNIT, "0.1.0",
                    InstalledUnit.Kind.LOCAL_DIR, InstalledUnit.InstallSource.LOCAL_FILE,
                    null, null, null, "2026-01-01T00:00:00Z", List.of(), UnitKind.SKILL));
            Files.writeString(store.root().resolve("home.policy.toml"), shared
                    ? "policy = \"live\"\n\n[cache]\nskill-script = \"shared\"\n"
                    : "policy = \"live\"\n");
            return store;
        }
    }

    private static CliDependency dep(SkillStore store) throws IOException {
        for (var unit : store.listInstalledUnits().units()) {
            for (CliDependency dep : unit.cliDependencies()) {
                if ("skill-script".equals(dep.backend())) return dep;
            }
        }
        throw new IllegalStateException("the fixture declares a skill-script dep");
    }

    private static InstallOutcome install(SkillStore store, boolean force) throws IOException {
        return new InstallerRegistry().installOne(dep(store), store, UNIT, force);
    }

    /** Install, then write the lock row the way a sync does. */
    private static void installAndRecord(SkillStore store) throws IOException {
        InstallerRegistry registry = new InstallerRegistry();
        CliDependency dep = dep(store);
        registry.installOne(dep, store, UNIT, false);
        CliLock lock = CliLock.load(store);
        CliInstallRecorder.record(lock, registry, dep, store, UNIT);
        lock.save(store);
    }

    private static String runTool(SkillStore store) throws Exception {
        Process process = new ProcessBuilder(store.cliBinDir().resolve(TOOL).toString())
                .redirectErrorStream(true).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "the tool ran: " + out);
        return out;
    }

    private static int logs(SkillStore store) throws IOException {
        Path dir = store.root().resolve("logs/skill-scripts");
        if (!Files.isDirectory(dir)) return 0;
        try (var entries = Files.list(dir)) {
            return (int) entries.count();
        }
    }

    /** No file of the home's shim directory or cache tree spells {@code path}. */
    private static void assertNamesNeither(SkillStore store, String path, String what)
            throws IOException {
        List<Path> files = new ArrayList<>();
        for (Path top : List.of(store.cliBinDir(), store.root().resolve(TREE))) {
            try (var walk = Files.walk(top)) {
                walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).forEach(files::add);
            }
        }
        assertFalse(files.isEmpty(), "there are files to read");
        for (Path file : files) {
            assertFalse(Files.readString(file).contains(path),
                    file + " in " + store.root() + " names " + what + " (" + path + ")");
        }
    }

    private static String digest(Path dir) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted().toList()) {
                md.update(dir.relativize(p).toString().getBytes(StandardCharsets.UTF_8));
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) md.update(Files.readAllBytes(p));
            }
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    private static String capture(Object command, String... argv) {
        PrintStream realOut = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            int rc = new CommandLine(command).execute(argv);
            System.out.flush();
            assertEquals(0, rc, "exit code of " + command.getClass().getSimpleName());
        } finally {
            System.setOut(realOut);
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
