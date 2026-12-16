package dev.skillmanager.store;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.cli.installer.InstallerRegistry;
import dev.skillmanager.commands.HomeCommand;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheReshaper;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-23 (#508), MAN2-4: {@code home close-out} said a worktree home "holds
 * nothing that removing it would destroy" while a cache tree in it held a hand
 * edit, and {@code skt ticket sweep} then deleted the home. {@code cache apply}
 * refuses the same delete. The gate now asks the same proof of every cache
 * tree of a recorded class (skill-script, uv-tools, npm) and every entry point
 * that runs out of one.
 *
 * <p>The fixture is {@code CacheApplyReportTest}'s: a real skill-script unit,
 * installed by the real backend, which records what it wrote.
 */
public final class HomeCloseOutCacheTreeTest {

    private static final String UNIT = "alpha";
    private static final String TOOL = "alpha-tool";
    private static final String TREE = "cache/skill-script-" + UNIT + "-" + TOOL;

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("HomeCloseOutCacheTreeTest");

        suite.test("MAN2-4: an untouched tree its install recorded is safe to remove", () -> {
            Scene s = Scene.create();
            installAndRecord(s.child);
            // Class directories a home scaffolds and nothing wrote into hold nothing to lose.
            Files.createDirectories(s.child.root().resolve("venvs"));
            Files.createDirectories(s.child.root().resolve("npm/empty/lib"));
            HomeCloseOut.Verdict verdict = HomeCloseOut.inspect(s.child, s.parent);
            assertEquals(List.of(), verdict.trees(), "nothing unproven");
            assertTrue(verdict.safe(), "safe: " + HomeCloseOut.render(verdict));
        });

        suite.test("MAN2-4: a file changed in a cache tree refuses close-out, naming it; nothing is changed", () -> {
            Scene s = Scene.create();
            installAndRecord(s.child);
            Path edited = s.child.root().resolve(TREE).resolve("where.txt");
            Files.writeString(edited, "edited by hand\n");

            HomeCloseOut.Verdict verdict = HomeCloseOut.inspect(s.child, s.parent);

            assertFalse(verdict.safe(), "refused: " + HomeCloseOut.render(verdict));
            assertEquals(1, verdict.trees().size(), "one tree: " + verdict.trees());
            assertEquals(TREE, verdict.trees().get(0).path(), "the tree");
            assertContains(verdict.trees().get(0).reason(), "where.txt was changed after the install",
                    "and the file and why");
            assertEquals(1, verdict.exitCode(), "exit 1");
            assertEquals(1, verdict.blockerCount(), "counted as a blocker");
            assertContains(String.join("\n", HomeCloseOut.render(verdict)), "edited cache tree",
                    "the human lines list it");
            assertEquals("edited by hand\n", Files.readString(edited), "the gate wrote nothing");
        });

        suite.test("MAN2-4: a file added to a tree, and an edited entry point, are both listed", () -> {
            Scene s = Scene.create();
            installAndRecord(s.child);
            Files.writeString(s.child.root().resolve(TREE).resolve("notes.txt"), "mine\n");
            Path bin = s.child.root().resolve("bin/cli").resolve(TOOL);
            Files.writeString(bin, Files.readString(bin) + "# tuned by hand\n");

            List<CacheReshaper.Unproven> trees = HomeCloseOut.inspect(s.child, s.parent).trees();

            assertEquals(List.of(TREE, "bin/cli/" + TOOL),
                    trees.stream().map(CacheReshaper.Unproven::path).toList(), "both: " + trees);
            assertContains(trees.get(0).reason(), "notes.txt was added after the install", "the added file");
        });

        suite.test("MAN2-4: a tree nothing recorded, and the parent lacks, refuses; one the parent holds does not", () -> {
            Scene s = Scene.create();
            installAndRecord(s.child);
            Files.delete(TreeRecord.file(s.child.root(), TREE));
            Files.delete(TreeRecord.file(s.child.root(), "bin/cli/" + TOOL));
            List<CacheReshaper.Unproven> trees = HomeCloseOut.inspect(s.child, s.parent).trees();
            assertEquals(TREE, trees.get(0).path(), "unrecorded: " + trees);
            assertContains(trees.get(0).reason(), "nothing recorded what " + TREE + " held", "why");

            // The project home holds the same tree (as a clone carries it): proven by the copy.
            installAndRecord(s.parent);
            assertEquals(List.of(), HomeCloseOut.inspect(s.child, s.parent).trees(),
                    "the parent's identical copy is the proof");
        });

        suite.test("MAN2-4: home close-out exits 1 and lists the tree in text and --json", () -> {
            Scene s = Scene.create();
            installAndRecord(s.child);
            Files.writeString(s.child.root().resolve(TREE).resolve("where.txt"), "edited by hand\n");

            Captured text = run("--home", s.child.root().toString(),
                    "--into", s.parent.root().toString());
            assertEquals(1, text.rc, "exit 1: " + text.out);
            assertFalse(text.out.contains("holds nothing that removing it would destroy"),
                    "the untrue sentence is gone: " + text.out);
            assertContains(text.out, TREE, "the tree is named");
            assertContains(text.out, "1 edited cache tree(s)", "and counted");

            Captured json = run("--home", s.child.root().toString(),
                    "--into", s.parent.root().toString(), "--json");
            assertEquals(1, json.rc, "exit 1 with --json");
            assertContains(json.out, "\"safe\":false", "unsafe");
            assertContains(json.out, "\"trees\":[{\"class\":\"skill-script\",\"path\":\"" + TREE + "\"",
                    "the trees list: " + json.out);
        });

        return suite.runAll();
    }

    // ---------------------------------------------------------------- fixture

    private record Scene(Path tmp, SkillStore parent, SkillStore child) {
        static Scene create() throws Exception {
            Path tmp = Files.createTempDirectory("closeout-trees-").toRealPath();
            System.setProperty(SharedStore.PROPERTY, tmp.resolve("store").toString());
            SkillStore parent = home(tmp, "project", null);
            SkillStore child = home(tmp, "worktree", parent);
            return new Scene(tmp, parent, child);
        }
    }

    private static SkillStore home(Path tmp, String name, SkillStore parent) throws Exception {
        SkillStore store = new SkillStore(tmp.resolve(name).resolve(".skill-manager"));
        store.init();
        Path unit = store.skillDir(UNIT);
        Files.createDirectories(unit.resolve("skill-scripts"));
        Files.writeString(unit.resolve("SKILL.md"), "---\nname: " + UNIT + "\ndescription: fixture\n---\nbody\n");
        Files.writeString(unit.resolve("skill-manager.toml"), """
                [skill]
                name = "%s"
                version = "0.1.0"
                description = "close-out fixture"

                [[cli_dependencies]]
                spec = "skill-script:%s"
                on_path = "%s"

                [cli_dependencies.install.any]
                script = "install.sh"
                binary = "%s"
                """.formatted(UNIT, TOOL, TOOL, TOOL));
        Files.writeString(unit.resolve("skill-scripts/install.sh"), """
                #!/bin/sh
                set -eu
                tree="$SKILL_MANAGER_CACHE_DIR/skill-script-$SKILL_NAME-%s"
                mkdir -p "$tree/bin" "$SKILL_MANAGER_HOME/bin/cli"
                printf '#!/bin/sh\\necho tool\\n' > "$tree/bin/%s"
                chmod +x "$tree/bin/%s"
                echo "$SKILL_MANAGER_HOME/skills/%s" > "$tree/where.txt"
                printf '#!/bin/sh\\nexec "%%s/bin/%s" "$@"\\n' "$tree" > "$SKILL_MANAGER_HOME/bin/cli/%s"
                chmod +x "$SKILL_MANAGER_HOME/bin/cli/%s"
                """.formatted(TOOL, TOOL, TOOL, UNIT, TOOL, TOOL, TOOL));
        // As an install leaves it, so the unit reads the same in both homes.
        unit.resolve("skill-scripts/install.sh").toFile().setExecutable(true);
        new UnitStore(store).write(new InstalledUnit(UNIT, "0.1.0",
                InstalledUnit.Kind.LOCAL_DIR, InstalledUnit.InstallSource.LOCAL_FILE,
                null, null, null, "2026-01-01T00:00:00Z", List.of(), UnitKind.SKILL));
        Files.writeString(store.root().resolve("home.policy.toml"), "policy = \"live\"\n");
        if (parent != null) HomeProvenance.recordDescent(parent.root(), store.root());
        return store;
    }

    private static void installAndRecord(SkillStore store) throws IOException {
        InstallerRegistry registry = new InstallerRegistry();
        CliDependency dep = null;
        for (var unit : store.listInstalledUnits().units()) {
            for (CliDependency d : unit.cliDependencies()) if ("skill-script".equals(d.backend())) dep = d;
        }
        registry.installOne(dep, store, UNIT, false);
        CliLock lock = CliLock.load(store);
        CliInstallRecorder.record(lock, registry, dep, store, UNIT);
        lock.save(store);
    }

    private record Captured(int rc, String out) {}

    private static Captured run(String... argv) {
        PrintStream out = System.out;
        PrintStream err = System.err;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream into = new PrintStream(buf, true, StandardCharsets.UTF_8);
        System.setOut(into);
        System.setErr(into);
        int rc;
        try {
            rc = new CommandLine(new HomeCommand.CloseOutCmd()).execute(argv);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        return new Captured(rc, buf.toString(StandardCharsets.UTF_8));
    }
}
