package dev.skillmanager.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.artifacts.Artifact;
import dev.skillmanager.artifacts.ArtifactFreshness;
import dev.skillmanager.artifacts.ArtifactIndex;
import dev.skillmanager.artifacts.ColdArtifactShim;
import dev.skillmanager.cli.installer.ClassTools;
import dev.skillmanager.cli.installer.InstallerRegistry;
import dev.skillmanager.commands.CacheCommand;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheReshaper.Action;
import dev.skillmanager.policy.CacheReshaper.Outcome;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.DiskProbe;
import dev.skillmanager.store.HomeCloner;
import dev.skillmanager.store.HomeProvenance;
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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-11 (#474): {@code cache apply} and {@code cache report}.
 *
 * <p>Every transition is driven through the real reshaper against a real
 * skill-script unit, a real (temporary) shared store and, where a tool has to
 * be provisioned, the real backend. The claims: each move does what the plan
 * said and nothing else; a tree is removed only once something proves it can
 * be had again; a dry run changes nothing and lists exactly what the real run
 * does; applying twice changes nothing; a failure leaves the class as it was;
 * and the report's numbers are the filesystem's, not an estimate.
 */
public final class CacheApplyReportTest {

    private static final String UNIT = "alpha";
    private static final String TOOL = "alpha-tool";
    private static final String TREE = "cache/skill-script-" + UNIT + "-" + TOOL;
    private static final ObjectMapper JSON = new ObjectMapper();

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("CacheApplyReportTest");

        suite.test("private -> shared: the home's own tree becomes the entry, and the home shares it", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "");
            installAndRecord(home);
            long privateBefore = privateBytes(home, "skill-script");
            set(home, "skill-script", "shared");

            CacheReshaper.Result result = apply(home, false);

            CacheReshaper.ClassResult script = of(result, CacheClass.SKILL_SCRIPT);
            assertEquals(Outcome.APPLIED, script.outcome(), "the class was moved");
            assertEquals(List.of(Action.PUBLISH, Action.MATERIALIZE),
                    script.plan().steps().stream().map(CacheReshaper.Step::action).toList(),
                    "publish this home's tree, then take the entry");
            assertEquals(1, scene.runs(), "no install script ran again");
            List<SharedStore.Entry> entries = scene.store().list();
            assertEquals(1, entries.size(), "one entry");
            assertEquals(List.of("bin/cli/" + TOOL, TREE), entries.get(0).outputs(),
                    "holding the tree and the script's own shim");
            assertEquals(1L, scene.store().references(entries.get(0).key()).stream()
                    .filter(SharedStore.Reference::live).count(), "this home references it");
            assertContains(runTool(home), home.root() + "/" + TREE, "the tool still runs from this home");
            assertEquals("shared", CacheShapeRecord.read(home).get(CacheClass.SKILL_SCRIPT).mode().wire(),
                    "the applied shape is recorded");

            // The DAG stays truthful: the shim names the entry and is not stale.
            Artifact shim = ArtifactIndex.of(home).byId("cli-shim:skill-script/" + TOOL).orElseThrow();
            assertTrue(shim.inputs().stream().anyMatch(i -> i.startsWith("shared-store:skill-script/")),
                    "the shim's inputs name the store entry: " + shim.inputs());
            assertEquals(ArtifactFreshness.Freshness.CURRENT,
                    ArtifactFreshness.of(ArtifactIndex.of(home), home).of(shim.id()).freshness(),
                    "a materialized tool is not stale");

            if (DiskProbe.instrument().available()) {
                long privateAfter = privateBytes(home, "skill-script");
                assertTrue(privateBefore >= Scene.PAYLOAD_BYTES,
                        "before: the tree was this home's alone (" + privateBefore + ")");
                assertTrue(privateAfter < Scene.PAYLOAD_BYTES / 4,
                        "after: its blocks are shared with the store (" + privateAfter + ")");
            }

            // Applying twice changes nothing.
            Map<String, String> before = listing(home.root());
            CacheReshaper.Result again = apply(home, false);
            assertEquals(Outcome.UNCHANGED, of(again, CacheClass.SKILL_SCRIPT).outcome(), "second apply");
            assertFalse(again.plan().changes(), "the second plan has no step that changes anything");
            assertEquals(before, listing(home.root()), "not a byte of the home moved, the record included");
            assertEquals(1, scene.store().list().size(), "and no second entry");
        });

        suite.test("private -> shared: a tree equal to the entry is dropped for it; one that differs is kept", () -> {
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", null, "");
            SkillStore same = scene.home("same", null, "");
            SkillStore differs = scene.home("differs", null, "");
            for (SkillStore home : List.of(first, same, differs)) {
                installAndRecord(home);
                set(home, "skill-script", "shared");
            }
            apply(first, false);
            Files.writeString(differs.root().resolve(TREE).resolve("local-notes.txt"), "only here\n");

            CacheReshaper.Result matched = apply(same, false);
            assertEquals(List.of(Action.MATERIALIZE),
                    of(matched, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                            .map(CacheReshaper.Step::action).toList(),
                    "equal once each home's path is read as the home: taken from the entry");
            assertContains(runTool(same), same.root() + "/" + TREE, "and it runs from its own home");
            assertEquals(1, scene.store().list().size(), "no second entry was published");

            Map<String, String> before = listing(differs.root().resolve(TREE));
            CacheReshaper.Result kept = apply(differs, false);
            CacheReshaper.ClassResult row = of(kept, CacheClass.SKILL_SCRIPT);
            assertEquals(Outcome.UNCHANGED, row.outcome(), "nothing was moved");
            assertEquals(Action.KEEP_PRIVATE, row.plan().steps().get(0).action(), "the tree is kept");
            assertContains(row.plan().steps().get(0).detail(), "local-notes.txt", "naming where it differs");
            assertEquals(before, listing(differs.root().resolve(TREE)), "the differing tree is untouched");
            assertEquals(1, CacheShapeRecord.read(differs).get(CacheClass.SKILL_SCRIPT).keptPrivate().size(),
                    "and the record says it was kept private, and why");
            assertEquals(2L, scene.store().references(scene.store().list().get(0).key()).stream()
                    .filter(SharedStore.Reference::live).count(), "two homes reference the entry, not three");
        });

        suite.test("shared -> private: the tree stays, the reference is released, prune reclaims", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "");
            installAndRecord(home);
            set(home, "skill-script", "shared");
            apply(home, false);
            Map<String, String> tree = listing(home.root().resolve(TREE));
            set(home, "skill-script", "private");

            CacheReshaper.Result result = apply(home, false);

            assertEquals(List.of(Action.RELEASE), of(result, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                    .map(CacheReshaper.Step::action).toList(), "only the reference moves");
            assertEquals(tree, listing(home.root().resolve(TREE)), "the tree stays");
            assertTrue(SharedStore.materialized(home.root()).isEmpty(), "the home records no store copy");
            SharedStore.PruneReport pruned = scene.store().prune(false);
            assertEquals(1, pruned.removed().size(), "the entry nobody references is reclaimed");
            assertContains(runTool(home), home.root().toString(), "and the home's tool still runs");
            assertFalse(apply(home, false).plan().changes(), "applying again changes nothing");
        });

        suite.test("an entry the backend published: private and back to shared takes it again, changed tree kept", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "skill-script = \"shared\"\n");
            SkillStore other = scene.home("other", null, "skill-script = \"shared\"\n");
            installAndRecord(home);
            installAndRecord(other);
            assertEquals(1, scene.store().list().size(), "the backend published one entry");
            assertEquals(1, scene.runs(), "and the second home took it");
            for (SkillStore each : List.of(home, other)) {
                set(each, "skill-script", "private");
                assertEquals(List.of(Action.RELEASE), of(apply(each, false), CacheClass.SKILL_SCRIPT)
                        .plan().steps().stream().map(CacheReshaper.Step::action).toList(), "released");
                set(each, "skill-script", "shared");
            }
            Files.writeString(other.root().resolve(TREE).resolve("only-here.txt"), "work\n");

            CacheReshaper.ClassPlan taken = of(apply(home, false), CacheClass.SKILL_SCRIPT).plan();
            assertEquals(List.of(Action.MATERIALIZE),
                    taken.steps().stream().map(CacheReshaper.Step::action).toList(),
                    "an unchanged copy equals the backend's entry and is taken from it again: "
                            + taken.steps().stream().map(CacheReshaper.Step::line).toList());
            CacheReshaper.Step kept = of(apply(other, false), CacheClass.SKILL_SCRIPT).plan().steps().get(0);
            assertEquals(Action.KEEP_PRIVATE, kept.action(), "the changed one is kept");
            assertEquals(TREE, kept.path(), "named by its tree");
            assertContains(kept.detail(), "only-here.txt", "and by the file that differs");
            assertEquals(1, scene.runs(), "no script ran again");
        });

        suite.test("private -> link: removed only because the parent holds the same tree; then linked", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(parent);
            installAndRecord(child);
            set(child, "skill-script", "link");

            CacheReshaper.Result result = apply(child, false);

            CacheReshaper.ClassPlan plan = of(result, CacheClass.SKILL_SCRIPT).plan();
            assertEquals(List.of(Action.REMOVE_TREE, Action.PLACE_LINK),
                    plan.steps().stream().map(CacheReshaper.Step::action).toList(), "remove, then link");
            assertContains(plan.steps().get(0).detail(), "the parent home holds the same tree", "the proof");
            assertTrue(Files.isSymbolicLink(child.root().resolve(TREE)), "the tree is a link now");
            assertEquals(parent.root().resolve(TREE), Files.readSymbolicLink(child.root().resolve(TREE)),
                    "to the parent's tree");
            assertTrue(Files.isDirectory(parent.root().resolve(TREE)), "the parent's tree is untouched");
            assertTrue(CacheShape.links(child).get(0).declared(), "the link is declared");
            assertFalse(apply(child, false).plan().changes(), "applying again changes nothing");
        });

        suite.test("-> link refused: a tree the parent does not hold and the lock cannot rebuild is not lost", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(parent);
            installAndRecord(child);
            // Differs from the parent's, and its inputs are no longer the lock's.
            Files.writeString(child.root().resolve(TREE).resolve("work.txt"), "hours of work\n");
            Files.writeString(child.skillDir(UNIT).resolve("skill-scripts/install.sh"),
                    Files.readString(child.skillDir(UNIT).resolve("skill-scripts/install.sh")) + "# edited\n");
            set(child, "skill-script", "link");
            Map<String, String> before = listing(child.root());

            Result out = command(child, "--json");

            assertEquals(CacheCommand.REFUSED_EXIT_CODE, out.rc, "a refusal is exit 1");
            JsonNode row = classRow(JSON.readTree(out.out), "skill-script");
            assertEquals("refused", row.get("outcome").asText(), "the class is refused");
            assertContains(row.get("refusal").asText(), TREE, "naming the tree");
            assertContains(row.get("refusal").asText(), "work.txt", "where it differs from the parent's");
            assertContains(row.get("refusal").asText(), "cli-lock.toml", "and why the lock cannot rebuild it");
            Map<String, String> after = listing(child.root());
            // The other classes were applied and recorded; the refused one was not.
            after.remove(CacheShapeRecord.FILE);
            assertEquals(before, after, "nothing was changed");
            assertTrue(CacheShapeRecord.read(child).get(CacheClass.SKILL_SCRIPT) == null,
                    "and no shape is recorded for a class that was refused");
        });

        suite.test("-> link where the parent holds no tree: removed on the lock's word, declared-but-absent", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(child);
            set(child, "skill-script", "link");

            CacheReshaper.Result result = apply(child, false);

            CacheReshaper.ClassPlan plan = of(result, CacheClass.SKILL_SCRIPT).plan();
            assertEquals(List.of(Action.REMOVE_TREE, Action.DECLARED_ABSENT, Action.COLD_SHIM),
                    plan.steps().stream().map(CacheReshaper.Step::action).toList(),
                    "removed, nothing to link, entry point made cold");
            assertContains(plan.steps().get(0).detail(), "cli-lock.toml reproduces it", "the proof");
            assertFalse(Files.exists(child.root().resolve(TREE), LinkOption.NOFOLLOW_LINKS), "no tree, no link");
            assertEquals(Outcome.APPLIED, of(result, CacheClass.SKILL_SCRIPT).outcome(), "not an error");
            assertTrue(ColdArtifactShim.isCold(child.cliBinDir().resolve(TOOL)), "the entry point says so");
            assertEquals(List.of(TREE), CacheShapeRecord.read(child).get(CacheClass.SKILL_SCRIPT).absentLinks(),
                    "the record lists the link as declared and absent");
            JsonNode report = JSON.readTree(report(child, "--json").out);
            assertEquals(TREE, classRow(report, "skill-script").get("links").get("declared_absent").get(0).asText(),
                    "and so does the report");
            assertFalse(apply(child, false).plan().changes(), "applying again changes nothing");
        });

        suite.test("link -> private: the link goes, the backend provisions; a link stays declared until then", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            installAndRecord(parent);
            Path dest = scene.tmp.resolve("wt/.skill-manager");
            HomeCloner.cloneHome(parent.root(), dest, HomeCloner.Options.defaults().creation(
                    new CacheDescription("cheap", Map.of(), Map.of(), List.of(), "test")));
            SkillStore child = new SkillStore(dest);
            assertTrue(Files.isSymbolicLink(dest.resolve(TREE)), "the clone linked the class");
            assertEquals(Mode.LINK, CacheShapeRecord.read(child).get(CacheClass.SKILL_SCRIPT).mode(),
                    "and recorded the shape it made");

            // MRC-8-DF-02: after `cache set`, the link is still a declared one.
            set(child, "skill-script", "private");
            assertTrue(CacheShape.links(child).stream().filter(l -> l.cls() == CacheClass.SKILL_SCRIPT)
                    .allMatch(CacheShape.Link::declared), "the record still declares the link");
            JsonNode described = JSON.readTree(describe(child, "--json").out);
            assertFalse(classRow(described, "skill-script").get("in_sync").asBoolean(),
                    "describe: description and applied shape differ");
            assertEquals("link", classRow(described, "skill-script").get("applied").get("mode").asText(),
                    "describe: the applied shape");
            assertContains(described.get("apply_command").asText(), "skill-manager cache apply",
                    "describe: the pointer");

            CacheReshaper.Result result = CacheReshaper.apply(child, CacheReshaper.Options.defaults()
                    .only(Set.of(CacheClass.SKILL_SCRIPT)), false);

            CacheReshaper.ClassPlan plan = of(result, CacheClass.SKILL_SCRIPT).plan();
            assertEquals(List.of(Action.REMOVE_LINK, Action.PROVISION),
                    plan.steps().stream().map(CacheReshaper.Step::action).toList(), "unlink, then install");
            assertEquals(Outcome.APPLIED, of(result, CacheClass.SKILL_SCRIPT).outcome(),
                    "applied: " + of(result, CacheClass.SKILL_SCRIPT).error());
            assertTrue(Files.isDirectory(dest.resolve(TREE), LinkOption.NOFOLLOW_LINKS), "a real tree");
            assertContains(runTool(child), dest + "/" + TREE, "the tool runs from the child");
            assertTrue(Files.isDirectory(parent.root().resolve(TREE)), "the parent's tree was never touched");
            assertEquals(2, scene.runs(), "the script ran once more, in the child");
            assertTrue(JSON.readTree(describe(child, "--json").out).get("apply_needed").toString()
                    .indexOf("skill-script") < 0, "describe: skill-script is in sync now");
        });

        suite.test("-> none removes the tree and its entry point; -> lazy leaves a cold one", () -> {
            Scene scene = Scene.create();
            SkillStore none = scene.home("none", null, "");
            SkillStore lazy = scene.home("lazy", null, "");
            installAndRecord(none);
            installAndRecord(lazy);
            // A home with no record is taken as it is; these two were shaped private.
            apply(none, false);
            apply(lazy, false);
            set(none, "skill-script", "none");
            set(lazy, "skill-script", "lazy");

            CacheReshaper.Result gone = apply(none, false);
            assertEquals(List.of(Action.REMOVE_TREE, Action.REMOVE_BIN),
                    of(gone, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                            .map(CacheReshaper.Step::action).toList(), "none: tree and entry point");
            assertFalse(Files.exists(none.root().resolve(TREE)), "none: no tree");
            assertFalse(Files.exists(none.cliBinDir().resolve(TOOL), LinkOption.NOFOLLOW_LINKS),
                    "none: no entry point");
            Artifact shim = ArtifactIndex.of(none).byId("cli-shim:skill-script/" + TOOL).orElseThrow();
            assertEquals(Artifact.Presence.MISSING, shim.outputs().get(0).presence(),
                    "none: the DAG does not call a removed tool present");
            assertTrue(CliLock.load(none).get("skill-script", TOOL) != null, "none: the lock row still declares it");

            CacheReshaper.Result deferred = apply(lazy, false);
            assertEquals(List.of(Action.REMOVE_TREE, Action.COLD_SHIM),
                    of(deferred, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                            .map(CacheReshaper.Step::action).toList(), "lazy: tree, then a cold entry point");
            assertTrue(ColdArtifactShim.isCold(lazy.cliBinDir().resolve(TOOL)), "lazy: buildable on demand");
            // MAN2-13: nothing builds a tree when its tool is run; the step must not say it does.
            for (CacheReshaper.Step step : of(deferred, CacheClass.SKILL_SCRIPT).plan().steps()) {
                assertFalse(step.line().contains("on demand"), "MAN2-13: the step says what happens: " + step.line());
            }
            for (Class<?> cmd : List.of(dev.skillmanager.commands.HomeCommand.class)) {
                java.io.StringWriter help = new java.io.StringWriter();
                picocli.CommandLine line = new picocli.CommandLine(new dev.skillmanager.commands.HomeCommand());
                for (String sub : List.of("clone", "policy")) {
                    if (line.getSubcommands().get(sub) == null) continue;
                    String usage = line.getSubcommands().get(sub).getUsageMessage();
                    assertFalse(usage.replaceAll("\\s+", " ").contains("on demand"),
                            "MAN2-13: home " + sub + " --help does not say artifacts build on demand: " + usage);
                }
            }

            // First use builds it; a lazy class keeps what its first use built.
            installAndRecord(lazy, true);
            CacheReshaper.Result kept = apply(lazy, false);
            assertFalse(kept.plan().changes(), "lazy: a built tree is the lazy shape, not a difference");
            assertTrue(Files.isDirectory(lazy.root().resolve(TREE)), "lazy: the tree its first use built stays");
        });

        // MRC-21 (#504), MAN-2. The entry point is outside the tree's record, so
        // the proof that guarded the tree said nothing about it: -> none deleted
        // and -> lazy overwrote a wrapper the operator had edited.
        suite.test("MAN-2: -> none and -> lazy keep a copy of an entry point nothing proves is the install's", () -> {
            Scene scene = Scene.create();
            SkillStore none = scene.home("none", null, "");
            SkillStore lazy = scene.home("lazy", null, "");
            SkillStore clean = scene.home("clean", null, "");
            for (SkillStore each : List.of(none, lazy, clean)) {
                installAndRecord(each);
                apply(each, false);
            }
            String edit = "# the operator's line\n";
            for (SkillStore each : List.of(none, lazy)) {
                Path entry = each.cliBinDir().resolve(TOOL);
                Files.writeString(entry, Files.readString(entry) + edit);
            }
            String edited = Files.readString(none.cliBinDir().resolve(TOOL));
            set(none, "skill-script", "none");
            set(lazy, "skill-script", "lazy");
            set(clean, "skill-script", "none");

            List<String> planned = of(apply(none, true), CacheClass.SKILL_SCRIPT).plan().steps().stream()
                    .map(CacheReshaper.Step::line).toList();
            assertEquals(edited, Files.readString(none.cliBinDir().resolve(TOOL)), "the dry run changed nothing");
            CacheReshaper.Result gone = apply(none, false);
            assertEquals(Outcome.APPLIED, of(gone, CacheClass.SKILL_SCRIPT).outcome(),
                    "none: applied: " + of(gone, CacheClass.SKILL_SCRIPT).error());
            assertEquals(planned, of(gone, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                    .map(CacheReshaper.Step::line).toList(), "none: the dry run listed the real run");
            assertEquals(List.of(Action.REMOVE_TREE, Action.KEEP_ASIDE, Action.REMOVE_BIN),
                    of(gone, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                            .map(CacheReshaper.Step::action).toList(), "none: the copy is kept before the removal");
            assertFalse(Files.exists(none.cliBinDir().resolve(TOOL), LinkOption.NOFOLLOW_LINKS),
                    "none: the entry point is gone from its name");
            assertEquals(List.of(edited), keptCopies(none), "none: and the operator's file is kept beside it");

            CacheReshaper.Result deferred = apply(lazy, false);
            assertEquals(List.of(Action.REMOVE_TREE, Action.KEEP_ASIDE, Action.COLD_SHIM),
                    of(deferred, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                            .map(CacheReshaper.Step::action).toList(), "lazy: kept, then a cold entry point");
            assertTrue(ColdArtifactShim.isCold(lazy.cliBinDir().resolve(TOOL)), "lazy: a cold shim stands there");
            assertEquals(List.of(edited.replace(none.root().toString(), lazy.root().toString())),
                    keptCopies(lazy), "lazy: and the operator's file is kept beside it");

            // The proof: an entry point that is what its install recorded is removed, no copy.
            CacheReshaper.Result plain = apply(clean, false);
            assertEquals(List.of(Action.REMOVE_TREE, Action.REMOVE_BIN),
                    of(plain, CacheClass.SKILL_SCRIPT).plan().steps().stream()
                            .map(CacheReshaper.Step::action).toList(), "unedited: nothing to keep");
            assertEquals(List.of(), keptCopies(clean), "unedited: no copy");

            // A kept copy is not an entry point: the next move of the class leaves it alone.
            set(none, "skill-script", "private");
            apply(none, false);
            set(none, "skill-script", "none");
            apply(none, false);
            assertEquals(List.of(edited), keptCopies(none), "the kept copy is still the one copy");
            assertTrue(HomeCloner.verify(none.root(), false).leaks().isEmpty(),
                    "home verify: " + HomeCloner.verify(none.root(), false).leaks());
        });

        suite.test("MAN-2: a failure after the copy was kept puts the entry point back and leaves no copy", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("solo", null, "");
            installAndRecord(home);
            apply(home, false);
            Path entry = home.cliBinDir().resolve(TOOL);
            Files.writeString(entry, Files.readString(entry) + "# the operator's line\n");
            String edited = Files.readString(entry);
            set(home, "skill-script", "none");
            // The step after the copy fails.
            CacheReshaper.beforeStep = step -> {
                if (step.action() == Action.REMOVE_BIN) throw new IOException("injected: the removal failed");
            };
            try {
                CacheReshaper.Result failed = apply(home, false);
                assertEquals(Outcome.FAILED, of(failed, CacheClass.SKILL_SCRIPT).outcome(), "the class failed");
            } finally {
                CacheReshaper.beforeStep = step -> { };
            }
            assertEquals(edited, Files.readString(entry), "the entry point is as the operator left it");
            assertTrue(Files.isDirectory(home.root().resolve(TREE)), "the tree is back");
            assertEquals(List.of(), keptCopies(home), "and no copy was left behind");
        });

        suite.test("-> none refused when nothing proves the tree can be had again", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("solo", null, "");
            installAndRecord(home);
            apply(home, false);
            Path stray = home.root().resolve("cache/skill-script-somebody-else");
            Files.createDirectories(stray);
            Files.writeString(stray.resolve("data"), "nobody recorded this\n");
            set(home, "skill-script", "none");
            Map<String, String> before = listing(home.root());

            CacheReshaper.Result result = apply(home, false);

            CacheReshaper.ClassResult row = of(result, CacheClass.SKILL_SCRIPT);
            assertEquals(Outcome.REFUSED, row.outcome(), "refused");
            assertContains(row.plan().refusal(), "cache/skill-script-somebody-else", "naming the tree");
            assertContains(row.plan().refusal(), "no parent home", "no parent to hold a copy");
            assertContains(row.plan().refusal(), "no cli-lock.toml row accounts for", "and no lock row");
            assertEquals(before, listing(home.root()), "per class all or nothing: the tool's tree stayed too");
        });

        suite.test("--dry-run changes nothing and lists exactly what the real run does", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(parent);
            installAndRecord(child);
            set(child, "skill-script", "link");
            Map<String, String> before = listing(child.root());

            Result dry = command(child, "--dry-run", "--json");
            assertEquals(0, dry.rc, "a dry run reports");
            assertEquals(before, listing(child.root()), "a dry run moves nothing");
            Result real = command(child, "--json");
            assertEquals(0, real.rc, "the real run");

            JsonNode planned = classRow(JSON.readTree(dry.out), "skill-script");
            JsonNode done = classRow(JSON.readTree(real.out), "skill-script");
            assertEquals("planned", planned.get("outcome").asText(), "dry run: planned");
            assertEquals("applied", done.get("outcome").asText(), "real run: applied");
            assertEquals(planned.get("steps"), done.get("steps"), "the same steps, byte for byte");
            assertEquals("cache-apply/v1", JSON.readTree(dry.out).get("schema").asText(), "schema id");
            assertTrue(planned.get("bytes_freed_measured").asBoolean() == DiskProbe.instrument().available(),
                    "bytes freed are measured where the platform can");
            assertContains(command(child, "--dry-run").out, "already matches its description",
                    "after it, a dry run says there is nothing to do");
        });

        suite.test("a failure midway puts the class back; an interrupted apply is undone by the next", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            installAndRecord(parent);
            Path dest = scene.tmp.resolve("wt/.skill-manager");
            HomeCloner.cloneHome(parent.root(), dest, HomeCloner.Options.defaults().creation(
                    new CacheDescription("cheap", Map.of(), Map.of(), List.of(), "test")));
            SkillStore child = new SkillStore(dest);
            set(child, "skill-script", "private");
            Map<String, String> before = listing(dest);

            CacheReshaper.Result failed = CacheReshaper.apply(child, CacheReshaper.Options.defaults()
                    .only(Set.of(CacheClass.SKILL_SCRIPT))
                    .provisioner((store, tool) -> {
                        Files.createDirectories(store.root().resolve(TREE).resolve("half"));
                        Files.writeString(store.cliBinDir().resolve(TOOL), "half written\n");
                        throw new IOException("the network went away");
                    }), false);

            CacheReshaper.ClassResult row = of(failed, CacheClass.SKILL_SCRIPT);
            assertEquals(Outcome.FAILED, row.outcome(), "the class failed");
            assertContains(row.error(), "the network went away", "with the cause");
            assertContains(row.error(), "was put back as it was", "and what state it is in");
            assertEquals(before, listing(dest), "link, entry point and lock are as they were");
            assertEquals(Mode.LINK, CacheShapeRecord.read(child).get(CacheClass.SKILL_SCRIPT).mode(),
                    "the record still says link");

            // A run killed between the rename and the end: the tree is aside, the journal says so.
            SkillStore solo = scene.home("solo", null, "");
            installAndRecord(solo);
            Map<String, String> whole = listing(solo.root());
            Path tree = solo.root().resolve(TREE);
            Path aside = tree.resolveSibling(".skill-script-alpha-alpha-tool.reshape-aside-dead");
            Files.move(tree, aside, StandardCopyOption.ATOMIC_MOVE);
            Files.writeString(solo.root().resolve(CacheReshaper.JOURNAL), JSON.writeValueAsString(Map.of(
                    "schema", 1, "class", "skill-script",
                    "asides", List.of(Map.of("path", tree.toString(), "aside", aside.toString())),
                    "created", List.of(), "materialized", List.of())));

            CacheReshaper.Result resumed = apply(solo, false);

            assertEquals(List.of("skill-script"), resumed.recovered(), "the next apply says what it put back");
            assertTrue(Files.isDirectory(tree), "the tree is back");
            assertFalse(Files.exists(solo.root().resolve(CacheReshaper.JOURNAL)), "the journal is gone");
            Map<String, String> after = listing(solo.root());
            after.remove(CacheShapeRecord.FILE);
            assertEquals(whole, after, "and the home is what it was, plus its shape record");

            // Killed after the move had finished, while the old tree was being
            // deleted: the journal says committed, so the NEW shape stays.
            Files.createDirectories(aside);
            Files.writeString(aside.resolve("old"), "the tree that was replaced\n");
            Files.writeString(solo.root().resolve(CacheReshaper.JOURNAL), JSON.writeValueAsString(Map.of(
                    "schema", 1, "class", "skill-script", "committed", true,
                    "asides", List.of(Map.of("path", tree.toString(), "aside", aside.toString())),
                    "created", List.of(tree.toString()), "materialized", List.of())));
            CacheReshaper.Result finished = apply(solo, false);
            assertEquals(List.of(), finished.recovered(), "nothing was put back");
            assertTrue(Files.isDirectory(tree) && !Files.exists(tree.resolve("old")), "the new tree stays");
            assertFalse(Files.exists(aside), "the leftover old tree is removed");
            assertFalse(Files.exists(solo.root().resolve(CacheReshaper.JOURNAL)), "and so is the journal");
        });

        suite.test("pm: link -> private is a copy this home owns; private -> link needs the parent's copy", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            Path uv = parent.root().resolve("pm/uv/0.1/bin/uv");
            Files.createDirectories(uv.getParent());
            Files.writeString(uv, "#!/bin/sh\n# installed at " + parent.root() + "/pm/uv/0.1\necho uv\n");
            Fs.makeExecutable(uv);
            Files.deleteIfExists(child.root().resolve("pm"));
            Files.createSymbolicLink(child.root().resolve("pm"), parent.root().resolve("pm"));
            set(child, "pm", "private");

            CacheReshaper.Result copied = apply(child, false, CacheClass.PM);
            assertEquals(List.of(Action.REMOVE_LINK, Action.COPY_FROM_PARENT),
                    of(copied, CacheClass.PM).plan().steps().stream().map(CacheReshaper.Step::action).toList(),
                    "unlink, then copy");
            Path mine = child.root().resolve("pm/uv/0.1/bin/uv");
            assertFalse(Files.isSymbolicLink(child.root().resolve("pm")), "pm is a real directory");
            assertContains(Files.readString(mine), child.root() + "/pm/uv/0.1", "re-anchored to this home");
            assertFalse(Files.readString(mine).contains(parent.root().toString()), "and names the parent nowhere");
            assertTrue(HomeCloner.verify(child.root(), false).leaks().isEmpty(),
                    "home verify finds no path into the parent: " + HomeCloner.verify(child.root(), false).leaks());

            set(child, "pm", "link");
            CacheReshaper.Result linked = apply(child, false, CacheClass.PM);
            assertEquals(List.of(Action.REMOVE_TREE, Action.PLACE_LINK),
                    of(linked, CacheClass.PM).plan().steps().stream().map(CacheReshaper.Step::action).toList(),
                    "the copy equals the parent's once paths are read as the home, so it may go");

            set(child, "pm", "private");
            apply(child, false, CacheClass.PM);
            Files.writeString(child.root().resolve("pm/uv/0.1/bin/extra"), "only here\n");
            set(child, "pm", "link");
            CacheReshaper.Result refused = apply(child, false, CacheClass.PM);
            assertEquals(Outcome.REFUSED, of(refused, CacheClass.PM).outcome(), "a pm that differs is not removed");
            assertContains(of(refused, CacheClass.PM).plan().refusal(), "uv/0.1/bin/extra", "naming the file");
            assertTrue(Files.isRegularFile(child.root().resolve("pm/uv/0.1/bin/extra")), "and it is still there");
        });

        // MRC-21 (#504), MAN-8. Classes were reshaped in declaration order, with
        // pm after the classes whose backends need it. After the parent home
        // moved, the first apply failed on those classes (pm was still a link)
        // and printed the remedy the operator had just run; the second succeeded.
        suite.test("MAN-8: pm is reshaped before the classes whose backends need it, so one apply is enough", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            installAndRecord(parent);
            Path uv = parent.root().resolve("pm/uv/0.1/bin/uv");
            Files.createDirectories(uv.getParent());
            Files.writeString(uv, "#!/bin/sh\necho uv\n");
            Fs.makeExecutable(uv);
            Path dest = scene.tmp.resolve("wt/.skill-manager");
            HomeCloner.cloneHome(parent.root(), dest, HomeCloner.Options.defaults().creation(
                    new CacheDescription("cheap", Map.of(), Map.of(), List.of(), "test")));
            SkillStore child = new SkillStore(dest);
            assertTrue(Files.isSymbolicLink(dest.resolve("pm")) && Files.isSymbolicLink(dest.resolve(TREE)),
                    "precondition: pm and the tool's tree are links to the parent");
            // The parent home moves: link cannot be honoured here any more.
            Files.move(parent.root().getParent(), scene.tmp.resolve("parent-moved"));

            // A backend that needs the bundled package managers, as uv-tools and npm do.
            CacheReshaper.Options needsPm = CacheReshaper.Options.defaults().provisioner((store, tool) -> {
                CacheGuard.requireWritable(store, "provisioning " + tool.id(), CacheClass.PM);
                ClassTools.provision(store, tool);
            });
            CacheReshaper.Result dry = CacheReshaper.apply(child, needsPm, true);
            List<CacheClass> order = dry.plan().classes().stream().map(CacheReshaper.ClassPlan::cls).toList();
            assertTrue(order.indexOf(CacheClass.PM) < order.indexOf(CacheClass.SKILL_SCRIPT)
                            && order.indexOf(CacheClass.PM) < order.indexOf(CacheClass.UV_TOOLS)
                            && order.indexOf(CacheClass.PM) < order.indexOf(CacheClass.NPM),
                    "the plan (and so the dry run) lists pm before the classes that need it: " + order);
            CacheReshaper.Result first = CacheReshaper.apply(child, needsPm, false);
            assertFalse(first.failed(), "the first apply does not fail: " + first.classes().stream()
                    .filter(c -> c.outcome() == Outcome.FAILED).map(c -> c.plan().cls().wire() + ": " + c.error()).toList());
            assertEquals(order, first.plan().classes().stream().map(CacheReshaper.ClassPlan::cls).toList(),
                    "and runs in the order the dry run listed");
            assertEquals(Outcome.APPLIED, of(first, CacheClass.SKILL_SCRIPT).outcome(), "the tool was provisioned");
            assertFalse(Files.isSymbolicLink(dest.resolve("pm")), "pm is this home's own");
            assertContains(runTool(child), dest + "/" + TREE, "and the tool runs from this home");
            assertFalse(CacheReshaper.apply(child, needsPm, false).plan().changes(), "a second apply has nothing to do");
        });

        suite.test("units is never reshaped; repos is refused by name and left alone otherwise", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "");
            CacheReshaper.Result whole = apply(home, false);
            assertEquals(Outcome.SKIPPED, of(whole, CacheClass.UNITS).outcome(), "units");
            assertEquals(Outcome.SKIPPED, of(whole, CacheClass.REPOS).outcome(), "repos, in a whole-home apply");
            assertFalse(whole.refused(), "and that is not a refusal");

            Result named = command(home, "--class", "repos");
            assertEquals(CacheCommand.REFUSED_EXIT_CODE, named.rc, "asked for by name, it is refused");
            assertContains(named.out, "a mono-repo checkout is a git repository", "saying whose job it is");
            assertEquals(CacheCommand.UNKNOWN_NAME_EXIT_CODE, command(home, "--class", "nope").rc,
                    "an unknown class is exit 2");
        });

        suite.test("report --json: schema, instrument, and the four kinds of bytes per class", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(parent);
            installAndRecord(child);
            Files.createDirectories(parent.root().resolve("tools/t"));
            Files.writeString(parent.root().resolve("tools/t/x"), "0123456789");
            Files.deleteIfExists(child.root().resolve("tools"));
            Files.createSymbolicLink(child.root().resolve("tools"), parent.root().resolve("tools"));
            set(child, "skill-script", "shared");
            apply(child, false, CacheClass.SKILL_SCRIPT);

            Result out = report(child, "--json", "--store");
            assertEquals(0, out.rc, "report reports");
            JsonNode doc = JSON.readTree(out.out);
            assertEquals("cache-report/v1", doc.get("schema").asText(), "schema id");
            assertEquals(child.root().toString(), doc.get("home").asText(), "home");
            assertEquals(parent.root().toString(), doc.get("parent_home").asText(), "parent home");
            JsonNode instrument = doc.get("instrument");
            assertEquals(DiskProbe.instrument().available(), instrument.get("measured").asBoolean(),
                    "the instrument says whether it measures");
            assertEquals(DiskProbe.instrument().name(), instrument.get("name").asText(), "and which it is");

            List<String> names = new ArrayList<>();
            doc.get("classes").forEach(row -> names.add(row.get("class").asText()));
            assertEquals(List.of("skill-script", "uv-tools", "npm", "tools", "pm", "units", "repos"), names,
                    "one row per class, in a fixed order");
            JsonNode script = classRow(doc, "skill-script");
            for (String field : List.of("mode", "layer", "source", "applied", "observed", "in_sync",
                    "apparent_bytes", "private_bytes", "measured", "files", "symlinks",
                    "files_sharing_blocks", "shared_store", "links", "would_free_bytes",
                    "kept_private", "cheaper_modes", "trees")) {
                assertTrue(script.has(field), "classes[].%s".formatted(field));
            }
            assertEquals("shared", script.get("mode").asText(), "mode");
            assertEquals("home", script.get("layer").asText(), "deciding layer");
            assertEquals("shared", script.get("applied").get("mode").asText(), "applied shape");
            assertTrue(script.get("apparent_bytes").asLong() >= Scene.PAYLOAD_BYTES, "apparent bytes");
            assertTrue(script.get("shared_store").get("bytes").asLong() >= Scene.PAYLOAD_BYTES,
                    "bytes held through the store");
            JsonNode entry = script.get("shared_store").get("entries").get(0);
            assertContains(entry.get("key").asText(), "skill-script/", "the entry's key");
            assertEquals(UNIT + "--" + TOOL, entry.get("slot").asText(), "its slot");
            assertTrue(entry.get("entry_present").asBoolean(), "and that the store still holds it");

            JsonNode tools = classRow(doc, "tools");
            assertEquals(10L, tools.get("links").get("bytes").asLong(), "bytes reachable through the link");
            assertEquals(0L, tools.get("apparent_bytes").asLong(), "none of which is this home's");
            assertEquals(1L, tools.get("symlinks").asLong(), "the link is counted, not followed");
            assertFalse(tools.get("in_sync").asBoolean(), "an undeclared link is a shape nobody applied");

            if (DiskProbe.instrument().available()) {
                assertTrue(script.get("measured").asBoolean(), "measured");
                assertTrue(script.get("private_bytes").asLong() < Scene.PAYLOAD_BYTES / 4,
                        "a tree taken from the store is not this home's alone: "
                                + script.get("private_bytes").asLong());
                assertEquals(script.get("private_bytes").asLong(), script.get("would_free_bytes").asLong(),
                        "what removing it frees is what is private");
                JsonNode parentScript = classRow(JSON.readTree(report(parent, "--json").out), "skill-script");
                assertTrue(parentScript.get("private_bytes").asLong() >= Scene.PAYLOAD_BYTES,
                        "the parent's own build is all its own");
                assertTrue(parentScript.get("cheaper_modes").toString().contains("shared"),
                        "and the report names the modes that would cost less");
            } else {
                assertTrue(script.get("private_bytes").isNull(), "not measured: null, never a guess");
                assertFalse(script.get("measured").asBoolean(), "and it says so");
                assertTrue(instrument.get("reason").asText().length() > 10, "with the reason");
            }
            JsonNode whole = doc.get("home_totals");
            assertTrue(whole.get("apparent_bytes").asLong() >= script.get("apparent_bytes").asLong(),
                    "the whole home holds at least its classes");
            JsonNode store = doc.get("store");
            assertEquals(1, store.get("entries").asInt(), "store: entries");
            assertEquals(1, store.get("references").asInt(), "store: live references");
            assertEquals(0L, store.get("unreferenced_bytes").asLong(), "store: nothing to reclaim");
            assertTrue(JSON.readTree(report(child, "--json").out).get("store").isNull(),
                    "without --store the store is not walked");
            assertContains(report(child).out, "VIA STORE", "the human report has the columns");
        });

        suite.test("MAN2-10: after the shared store moves, the report finds each entry where the store section does", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "");
            installAndRecord(home);
            set(home, "skill-script", "shared");
            apply(home, false, CacheClass.SKILL_SCRIPT);
            Path moved = scene.tmp().resolve("store-moved");
            Files.move(scene.storeRoot(), moved);
            System.setProperty(SharedStore.PROPERTY, moved.toString());
            try {
                Result out = report(home, "--json", "--store");
                assertEquals(0, out.rc, "report reports");
                JsonNode doc = JSON.readTree(out.out);
                assertEquals(1, doc.get("store").get("entries").asInt(), "precondition: the store section lists it");
                JsonNode entry = classRow(doc, "skill-script").get("shared_store").get("entries").get(0);
                assertTrue(entry.get("entry_present").asBoolean(),
                        "the class row finds the entry in the configured store: " + entry);
                assertEquals(moved.toString(), entry.get("store").asText(), "and names the store it is in");
                String text = report(home, "--store").out;
                assertFalse(text.contains("the entry is gone"), "the human report agrees: " + text);
            } finally {
                System.setProperty(SharedStore.PROPERTY, scene.storeRoot().toString());
            }
        });

        suite.test("a declared cache directory is reported, links unfollowed, and cache apply leaves it alone", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "");
            Path workspace = home.root().getParent();
            Files.writeString(workspace.resolve("skill-project.toml"), """
                    [project]
                    name = "declares-dirs"
                    version = "0.1.0"

                    [[cache.dir]]
                    name = "runner-store"
                    path = "build/cache"
                    mode = "shared"

                    [[cache.dir]]
                    name = "whole-link"
                    path = "build/linked"
                    mode = "link"
                    """);
            // The shape MRC-13's runner store has when shared: a real directory
            // whose children are links to a place outside the checkout.
            Path outside = Files.createDirectories(scene.tmp.resolve("outside/blobs"));
            Files.writeString(outside.resolve("blob"), "x".repeat(4096));
            Path dir = Files.createDirectories(workspace.resolve("build/cache"));
            Files.createSymbolicLink(dir.resolve("blobs"), outside);
            Files.writeString(dir.resolve("own.json"), "{}\n");
            Files.createSymbolicLink(workspace.resolve("build/linked"), outside);
            Map<String, String> before = listing(workspace.resolve("build"));

            JsonNode doc = JSON.readTree(report(home, "--json").out);
            JsonNode store = null;
            JsonNode linked = null;
            for (JsonNode row : doc.get("dirs")) {
                if ("runner-store".equals(row.get("name").asText())) store = row;
                if ("whole-link".equals(row.get("name").asText())) linked = row;
            }
            assertTrue(store != null && linked != null, "both declared directories are listed: " + doc.get("dirs"));
            assertEquals("directory", store.get("kind").asText(), "a directory holding links is a directory");
            assertEquals(3L, store.get("apparent_bytes").asLong(), "only its own file is counted");
            assertEquals(1L, store.get("symlinks").asLong(), "the link is counted and not followed");
            assertEquals("shared", store.get("mode").asText(), "with the mode it resolves to");
            assertEquals("link", linked.get("kind").asText(), "a directory that is a link is reported as one");
            assertEquals(0L, linked.get("apparent_bytes").asLong(), "and nothing behind it is this home's");

            CacheReshaper.Result applied = apply(home, false);
            assertFalse(applied.failed() || applied.refused(), "cache apply has nothing to say about them");
            assertEquals(before, listing(workspace.resolve("build")), "and moves nothing in them");
            assertTrue(Files.isRegularFile(outside.resolve("blob")), "nor behind their links");
        });

        suite.test("removing a home releases its references and never follows a link into the parent", () -> {
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(parent);
            installAndRecord(child);
            Files.createDirectories(parent.root().resolve("venvs/tool/bin"));
            Files.writeString(parent.root().resolve("venvs/tool/bin/tool"), "#!/bin/sh\n");
            Files.deleteIfExists(child.root().resolve("venvs"));
            Files.createSymbolicLink(child.root().resolve("venvs"), parent.root().resolve("venvs"));
            set(child, "skill-script", "shared");
            apply(child, false, CacheClass.SKILL_SCRIPT);
            SharedStore.Key key = scene.store().list().get(0).key();
            assertTrue(scene.store().references(key).get(0).live(), "the child references the entry");
            assertEquals(0, scene.store().prune(true).removed().size(), "prune would keep it");

            Fs.deleteRecursive(child.root());

            assertTrue(Files.isRegularFile(parent.root().resolve("venvs/tool/bin/tool")),
                    "the parent's linked tree is untouched");
            assertTrue(Files.isDirectory(parent.root().resolve(TREE)), "and so is the rest of it");
            assertFalse(scene.store().references(key).get(0).live(), "the reference died with the home");
            Map<String, Object> totals = CacheReport.storeTotals(scene.store());
            assertEquals(1, totals.get("unreferenced_entries"), "the report says what prune would reclaim");
            SharedStore.PruneReport pruned = scene.store().prune(false);
            assertEquals(1, pruned.removed().size(), "and prune reclaims it");
            assertTrue(scene.store().list().isEmpty(), "nothing is left in the store");
        });

        suite.test("the probe: a clone is not private, a copy is, a link is counted and not followed", () -> {
            Path tmp = Files.createTempDirectory("probe-").toRealPath();
            Path original = tmp.resolve("a/original.bin");
            Files.createDirectories(original.getParent());
            byte[] block = new byte[1 << 20];
            new java.util.Random(7).nextBytes(block);
            Files.write(original, block);
            Path cloned = tmp.resolve("b");
            Fs.copyRecursive(tmp.resolve("a"), cloned);
            Path copied = tmp.resolve("c/copy.bin");
            Files.createDirectories(copied.getParent());
            Files.write(copied, block);
            Files.createSymbolicLink(tmp.resolve("c/link"), tmp.resolve("a"));

            DiskProbe.Reading clone = DiskProbe.measure(cloned);
            DiskProbe.Reading copy = DiskProbe.measure(tmp.resolve("c"));
            assertEquals((long) block.length, clone.apparentBytes(), "apparent: the file's length");
            assertEquals(1L, copy.symlinks(), "the link is counted");
            assertEquals((long) block.length, copy.apparentBytes(), "and what is behind it is not");
            assertEquals(0L, DiskProbe.measure(tmp.resolve("nowhere")).apparentBytes(), "nothing is nothing");
            if (DiskProbe.instrument().available()) {
                assertEquals(0L, clone.privateBytes(), "a copy-on-write clone holds no block of its own");
                assertEquals(1L, clone.sharingFiles(), "and is counted as sharing");
                assertTrue(copy.privateBytes() >= block.length, "a byte copy holds all of its own: "
                        + copy.privateBytes());
                assertTrue(copy.measured() && clone.measured(), "both are measured");
            } else {
                assertTrue(clone.privateBytes() == null && !clone.measured(), "not measured: null");
                assertTrue(clone.reason() != null, "with a reason");
            }
        });

        suite.test("store: a text file too large to rewrite that names the build directory is refused", () -> {
            Scene scene = Scene.create();
            SkillStore builder = scene.home("builder", null, "");
            SkillStore other = scene.home("other", null, "");
            SharedStore.Key key = new SharedStore.Key("skill-script", "ab".repeat(16));
            scene.store().publish(key, builder.root(), Map.of(), staging -> {
                Path big = staging.resolve("cache/skill-script-big/generated.txt");
                Files.createDirectories(big.getParent());
                StringBuilder text = new StringBuilder(9 * 1024 * 1024 + 256);
                String line = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde\n";
                while (text.length() < 9 * 1024 * 1024) text.append(line);
                text.append("built at ").append(staging).append("/cache/skill-script-big\n");
                Files.writeString(big, text);
                return List.of("cache/skill-script-big");
            });
            try {
                scene.store().materialize(key, "big", other.root());
                throw new AssertionError("a copy that still names the build directory was placed");
            } catch (SharedStore.NotRelocatableException refused) {
                assertContains(refused.getMessage(), "generated.txt", "names the file");
                assertContains(refused.getMessage(), "8 MiB", "and the limit");
            }
            assertFalse(Files.exists(other.root().resolve("cache/skill-script-big")), "nothing was placed");
        });

        // ------------------------------------------ MRC-17 (#496): proof is of the TREE

        suite.test("MRC-17 -> link refused: the parent's tree differs and the lock's inputs are unchanged", () -> {
            // pr-491 #1. The lock fingerprint hashes the install's inputs; a
            // tree changed in place moves none of them.
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", null, "");
            SkillStore child = scene.home("child", parent, "");
            installAndRecord(parent);
            installAndRecord(child);
            Files.writeString(child.root().resolve(TREE).resolve("where.txt"), "edited by hand\n");
            set(child, "skill-script", "link");
            Map<String, String> before = listing(child.root());

            CacheReshaper.ClassResult row = of(apply(child, false, CacheClass.SKILL_SCRIPT),
                    CacheClass.SKILL_SCRIPT);

            assertEquals(Outcome.REFUSED, row.outcome(), "a tree that differs from the parent's and "
                    + "from what its install wrote is not removed: " + row.plan().steps());
            assertContains(row.plan().refusal(), "where.txt", "naming the file");
            assertContains(row.plan().refusal(), "changed after the install", "and what is wrong with it");
            assertEquals(before, listing(child.root()), "nothing was changed");
            assertEquals("edited by hand\n", Files.readString(child.root().resolve(TREE).resolve("where.txt")),
                    "the edit is still there");
        });

        suite.test("MRC-17 -> none, lazy and link refused: a file added inside a claimed tree", () -> {
            // pr-491 #2. The tree's own path is claimed by a lock row; what is
            // inside it was never looked at.
            for (String mode : List.of("none", "link")) {
                Scene scene = Scene.create();
                SkillStore parent = scene.home("parent", null, "");
                SkillStore home = scene.home("home", parent, "");
                installAndRecord(home);
                Files.writeString(home.root().resolve(TREE).resolve("notes.txt"), "written by hand\n");
                set(home, "skill-script", mode);
                Map<String, String> before = listing(home.root());

                CacheReshaper.ClassResult row = of(apply(home, false, CacheClass.SKILL_SCRIPT),
                        CacheClass.SKILL_SCRIPT);

                assertEquals(Outcome.REFUSED, row.outcome(), mode + ": refused: " + row.plan().steps());
                assertContains(row.plan().refusal(), TREE + "/notes.txt", mode + ": naming the file");
                assertContains(row.plan().refusal(), "added after the install", mode + ": and why");
                assertEquals(before, listing(home.root()), mode + ": nothing was changed");
            }
        });

        suite.test("MRC-17 private -> shared: a locally modified tree is kept private, never published", () -> {
            // pr-491 #3. The key is derived from the inputs alone, so every
            // home with those inputs would have taken the modified tree.
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "");
            installAndRecord(home);
            Files.writeString(home.root().resolve(TREE).resolve("local-only.txt"), "not for other homes\n");
            set(home, "skill-script", "shared");

            CacheReshaper.Result result = apply(home, false, CacheClass.SKILL_SCRIPT);

            CacheReshaper.ClassPlan plan = of(result, CacheClass.SKILL_SCRIPT).plan();
            assertEquals(List.of(Action.KEEP_PRIVATE),
                    plan.steps().stream().map(CacheReshaper.Step::action).toList(),
                    "kept, not published: " + plan.steps());
            assertContains(plan.steps().get(0).detail(), "local-only.txt", "the step names the file");
            assertEquals(0, scene.store().list().size(), "the store holds no entry made from it");
            assertTrue(Files.isRegularFile(home.root().resolve(TREE).resolve("local-only.txt")),
                    "the tree is as it was");
            assertEquals(1, CacheShapeRecord.read(home).get(CacheClass.SKILL_SCRIPT).keptPrivate().size(),
                    "and the record says it was kept private, with the reason");
        });

        suite.test("MRC-17: a tree nothing recorded at install is not provably reproducible", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("solo", null, "");
            installAndRecord(home);
            assertTrue(dev.skillmanager.store.TreeRecord.exists(home.root(), TREE),
                    "an install records what it wrote");
            Files.delete(dev.skillmanager.store.TreeRecord.file(home.root(), TREE));
            set(home, "skill-script", "none");

            CacheReshaper.ClassResult row = of(apply(home, false, CacheClass.SKILL_SCRIPT),
                    CacheClass.SKILL_SCRIPT);

            assertEquals(Outcome.REFUSED, row.outcome(), "refused");
            assertContains(row.plan().refusal(), "nothing recorded what " + TREE + " held", "the reason");
            assertTrue(Files.isDirectory(home.root().resolve(TREE)), "the tree stayed");

            // Shared: the same proof is asked before publishing.
            set(home, "skill-script", "shared");
            CacheReshaper.ClassPlan shared = of(apply(home, false, CacheClass.SKILL_SCRIPT),
                    CacheClass.SKILL_SCRIPT).plan();
            assertEquals(List.of(Action.KEEP_PRIVATE),
                    shared.steps().stream().map(CacheReshaper.Step::action).toList(), "not published either");
            assertEquals(0, scene.store().list().size(), "no entry");
        });

        suite.test("MRC-17: bytecode written since the install is not a change, and the tree is still removed", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("solo", null, "");
            installAndRecord(home);
            Path tree = home.root().resolve(TREE);
            Files.createDirectories(tree.resolve("bin/__pycache__"));
            Files.writeString(tree.resolve("bin/__pycache__/tool.cpython-313.pyc"), "bytecode");
            Files.writeString(tree.resolve("loose.pyc"), "bytecode");
            set(home, "skill-script", "none");

            CacheReshaper.ClassResult row = of(apply(home, false, CacheClass.SKILL_SCRIPT),
                    CacheClass.SKILL_SCRIPT);

            assertEquals(Outcome.APPLIED, row.outcome(), "generated noise is excluded by rule: "
                    + row.plan().refusal());
            assertContains(row.plan().steps().get(0).detail(), "file for file what its install recorded",
                    "the proof names the record");
            assertFalse(Files.exists(tree, LinkOption.NOFOLLOW_LINKS), "removed");
            assertFalse(dev.skillmanager.store.TreeRecord.exists(home.root(), TREE),
                    "and the record of a tree that is gone goes with it");
        });

        suite.test("MRC-17: a materialized copy of an older entry is reported, not called in sync", () -> {
            // pr-491 #4. The slot was matched by name; the key it holds was not compared.
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", null, "skill-script = \"shared\"\n");
            installAndRecord(home);
            assertEquals(Outcome.UNCHANGED, of(apply(home, false, CacheClass.SKILL_SCRIPT),
                    CacheClass.SKILL_SCRIPT).outcome(), "a fresh copy of the entry: nothing to do");
            assertEquals(0, CacheShapeRecord.read(home).get(CacheClass.SKILL_SCRIPT).keptPrivate().size(),
                    "and nothing to report");
            Path script = home.skillDir(UNIT).resolve("skill-scripts/install.sh");
            Files.writeString(script, Files.readString(script) + "# a new version of the installer\n");

            CacheReshaper.ClassPlan plan = of(apply(home, false, CacheClass.SKILL_SCRIPT),
                    CacheClass.SKILL_SCRIPT).plan();

            assertEquals(List.of(Action.KEEP_PRIVATE),
                    plan.steps().stream().map(CacheReshaper.Step::action).toList(),
                    "the stale copy is a step of the plan: " + plan.steps());
            assertContains(plan.steps().get(0).detail(), "stale", "said to be stale");
            assertContains(plan.steps().get(0).detail(), "skill-manager build", "with what rebuilds it");
            List<String> kept = CacheShapeRecord.read(home).get(CacheClass.SKILL_SCRIPT).keptPrivate();
            assertEquals(1, kept.size(), "and the record, which describe and report print, lists it");
            assertContains(kept.get(0), TREE, "by its tree");
        });

        suite.test("MRC-17: old trees that cannot be discarded do not undo or misreport an applied class", () -> {
            // pr-491 #5. Deleting the set-aside trees sat outside the rollback
            // and inside the failure report: the class was in its new shape,
            // was reported FAILED "put back as it was", and had no record.
            Scene scene = Scene.create();
            SkillStore home = scene.home("solo", null, "");
            installAndRecord(home);
            set(home, "skill-script", "none");
            CacheReshaper.AsideDeleter real = CacheReshaper.asideDeleter;
            CacheReshaper.asideDeleter = aside -> {
                throw new IOException("Operation not permitted");
            };
            CacheReshaper.ClassResult row;
            try {
                row = of(apply(home, false, CacheClass.SKILL_SCRIPT), CacheClass.SKILL_SCRIPT);
            } finally {
                CacheReshaper.asideDeleter = real;
            }
            assertEquals(Outcome.APPLIED, row.outcome(), "the class IS in its new shape: " + row.error());
            assertFalse(Files.exists(home.root().resolve(TREE), LinkOption.NOFOLLOW_LINKS), "the tree is gone");
            assertEquals("none", CacheShapeRecord.read(home).get(CacheClass.SKILL_SCRIPT).mode().wire(),
                    "and the record says the shape the disk has");
            assertTrue(Files.isRegularFile(home.root().resolve(CacheReshaper.JOURNAL)),
                    "the journal stays, saying committed, for the copies still set aside");

            CacheReshaper.Result next = apply(home, false, CacheClass.SKILL_SCRIPT);

            assertEquals(List.of(), next.recovered(), "the next apply undoes nothing");
            assertFalse(Files.exists(home.root().resolve(TREE), LinkOption.NOFOLLOW_LINKS), "still none");
            assertFalse(Files.exists(home.root().resolve(CacheReshaper.JOURNAL)), "the journal is done");
            try (Stream<Path> cache = Files.list(home.root().resolve("cache"))) {
                assertEquals(List.of(), cache.map(p -> p.getFileName().toString())
                        .filter(n -> n.contains(".reshape-aside-")).toList(), "and the old copies are removed");
            }
        });

        suite.test("MRC-17: cache apply is no scaffolder; it refuses a non-home and a frozen home, writing nothing", () -> {
            // pr-491 #6. CommandHomeAccess's READ row says "does not lay out a
            // home", which is what cache apply needs. Its writes are guarded
            // here: an existing home, a live one, and the home lock.
            Path nowhere = Files.createTempDirectory("cache-apply-nohome-").toRealPath().resolve("not-a-home");
            Result none = capture(() -> new CommandLine(new CacheCommand.ApplyCmd())
                    .execute("--home", nowhere.toString()));
            assertEquals(dev.skillmanager.store.NotAHomeException.EXIT_CODE, none.rc, "not a home: " + none.out);
            assertFalse(Files.exists(nowhere), "and nothing was created there");

            Scene scene = Scene.create();
            SkillStore home = scene.home("frozen", null, "");
            installAndRecord(home);
            set(home, "skill-script", "none");
            Path policy = home.root().resolve("home.policy.toml");
            Files.writeString(policy, Files.readString(policy).replace("policy = \"live\"", "policy = \"frozen\""));
            Map<String, String> before = listing(home.root());
            Result frozen = command(home);
            assertTrue(frozen.rc != 0, "a frozen home is refused: " + frozen.out);
            assertEquals(before, listing(home.root()), "and not a byte of it moved");
        });

        return suite.runAll();
    }

    // ------------------------------------------------------------- fixture

    /** One temporary store and any number of homes holding the same unit. */
    private record Scene(Path tmp, Path storeRoot, Path counter) {

        static final long PAYLOAD_BYTES = 512 * 1024;

        static Scene create() throws IOException {
            Path tmp = Files.createTempDirectory("cache-apply-").toRealPath();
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

        /**
         * A home holding the unit, recording {@code parent} as the home it
         * was cloned from when one is given. The installer is deterministic
         * but for the home's own path, which it bakes into two files as real
         * installers do.
         */
        SkillStore home(String name, SkillStore parent, String cacheTable) throws Exception {
            SkillStore store = new SkillStore(tmp.resolve(name).resolve(".skill-manager"));
            store.init();
            Path unit = store.skillDir(UNIT);
            Files.createDirectories(unit.resolve("skill-scripts"));
            Files.writeString(unit.resolve("SKILL.md"),
                    "---\nname: " + UNIT + "\ndescription: fixture\n---\nbody\n");
            Files.writeString(unit.resolve("skill-manager.toml"), """
                    [skill]
                    name = "%s"
                    version = "0.1.0"
                    description = "cache apply fixture"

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
                    echo run >> "%s"
                    tree="$SKILL_MANAGER_CACHE_DIR/skill-script-$SKILL_NAME-%s"
                    mkdir -p "$tree/bin" "$SKILL_MANAGER_HOME/bin/cli"
                    printf '#!/bin/sh\\necho "tool from $(cd "$(dirname "$0")" && pwd)"\\n' > "$tree/bin/%s"
                    chmod +x "$tree/bin/%s"
                    echo "$SKILL_MANAGER_HOME/skills/%s" > "$tree/where.txt"
                    awk 'BEGIN { srand(11); for (i = 0; i < %d; i++) printf "%%c", 33 + int(rand() * 90) }' > "$tree/payload.bin"
                    printf '#!/bin/sh\\nexec "%%s/bin/%s" "$@"\\n' "$tree" > "$SKILL_MANAGER_HOME/bin/cli/%s"
                    chmod +x "$SKILL_MANAGER_HOME/bin/cli/%s"
                    """.formatted(counter, TOOL, TOOL, TOOL, UNIT, PAYLOAD_BYTES, TOOL, TOOL, TOOL));
            new UnitStore(store).write(new InstalledUnit(UNIT, "0.1.0",
                    InstalledUnit.Kind.LOCAL_DIR, InstalledUnit.InstallSource.LOCAL_FILE,
                    null, null, null, "2026-01-01T00:00:00Z", List.of(), UnitKind.SKILL));
            Files.writeString(store.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n" + (cacheTable.isEmpty() ? "" : "\n[cache]\n" + cacheTable));
            if (parent != null) HomeProvenance.recordDescent(parent.root(), store.root());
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

    private static void installAndRecord(SkillStore store) throws IOException {
        installAndRecord(store, false);
    }

    /** Install, then write the lock row the way a sync does. */
    private static void installAndRecord(SkillStore store, boolean force) throws IOException {
        InstallerRegistry registry = new InstallerRegistry();
        CliDependency dep = dep(store);
        registry.installOne(dep, store, UNIT, force);
        CliLock lock = CliLock.load(store);
        CliInstallRecorder.record(lock, registry, dep, store, UNIT);
        lock.save(store);
    }

    private static CacheReshaper.Result apply(SkillStore store, boolean dryRun, CacheClass... only)
            throws IOException {
        return CacheReshaper.apply(store, CacheReshaper.Options.defaults().only(Set.of(only)), dryRun);
    }

    private static CacheReshaper.ClassResult of(CacheReshaper.Result result, CacheClass cls) {
        return result.classes().stream().filter(c -> c.plan().cls() == cls).findFirst().orElseThrow();
    }

    private static long privateBytes(SkillStore store, String cls) throws IOException {
        JsonNode value = classRow(JSON.readTree(report(store, "--json").out), cls).get("private_bytes");
        return value.isNull() ? -1 : value.asLong();
    }

    private static JsonNode classRow(JsonNode doc, String cls) {
        for (JsonNode row : doc.get("classes")) {
            if (cls.equals(row.get("class").asText())) return row;
        }
        throw new AssertionError("no row for " + cls);
    }

    private static void set(SkillStore home, String cls, String mode) {
        Result r = capture(() -> new CommandLine(new CacheCommand.SetCmd())
                .execute("--home", home.root().toString(), cls, mode));
        assertEquals(0, r.rc, "cache set " + cls + " " + mode + ": " + r.out);
    }

    private static Result command(SkillStore home, String... more) {
        return capture(() -> new CommandLine(new CacheCommand.ApplyCmd()).execute(argv(home, more)));
    }

    private static Result report(SkillStore home, String... more) {
        return capture(() -> new CommandLine(new CacheCommand.ReportCmd()).execute(argv(home, more)));
    }

    private static Result describe(SkillStore home, String... more) {
        return capture(() -> new CommandLine(new CacheCommand.DescribeCmd()).execute(argv(home, more)));
    }

    private static String[] argv(SkillStore home, String... more) {
        return Stream.concat(Stream.of("--home", home.root().toString()), Stream.of(more))
                .toArray(String[]::new);
    }

    private static String runTool(SkillStore store) throws Exception {
        Process process = new ProcessBuilder(store.cliBinDir().resolve(TOOL).toString())
                .redirectErrorStream(true).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "the tool ran: " + out);
        return out;
    }

    /** Every path under {@code root} with its content or link target, so any move shows. */
    private static Map<String, String> listing(Path root) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (p.equals(root)) continue;
                String rel = root.relativize(p).toString();
                // Logs, and the home's lock file: a lock is not content.
                if (rel.startsWith("logs") || rel.startsWith(".materialization")) continue;
                out.put(rel, Files.isSymbolicLink(p) ? "-> " + Files.readSymbolicLink(p)
                        : Files.isRegularFile(p) ? Files.size(p) + ":" + Files.getLastModifiedTime(p)
                                + ":" + java.util.Arrays.hashCode(Files.readAllBytes(p))
                        : "<dir>");
            }
        }
        return out;
    }

    /** The contents of every copy kept beside an entry point in {@code store}'s bin/cli. */
    private static List<String> keptCopies(SkillStore store) throws IOException {
        List<String> out = new ArrayList<>();
        try (Stream<Path> entries = Files.list(store.cliBinDir())) {
            for (Path each : entries.sorted().toList()) {
                if (each.getFileName().toString().contains(".kept-")) out.add(Files.readString(each));
            }
        }
        return out;
    }

    private interface Body { int run(); }

    private static Result capture(Body body) {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int rc = body.run();
            System.out.flush();
            System.err.flush();
            // stdout alone when it is a JSON document, so a log line cannot break the parse.
            String stdout = out.toString(StandardCharsets.UTF_8);
            return new Result(rc, stdout.stripLeading().startsWith("{") ? stdout
                    : stdout + err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }

    private record Result(int rc, String out) {}
}
