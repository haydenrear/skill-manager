package dev.skillmanager.store;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.bindings.Binding;
import dev.skillmanager.bindings.BindingSource;
import dev.skillmanager.bindings.BindingStore;
import dev.skillmanager.bindings.ChildHomeRegistry;
import dev.skillmanager.bindings.ConflictPolicy;
import dev.skillmanager.bindings.Projection;
import dev.skillmanager.bindings.ProjectionKind;
import dev.skillmanager.bindings.ProjectionLedger;
import dev.skillmanager.model.UnitKind;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * {@code skill-manager home clone}: a per-project home is a copy of
 * {@code $SKILL_MANAGER_HOME} with the env var pointed at it. The copy is
 * only useful if nothing inside it reaches back into the original, so the
 * clone verifies that rather than assuming it.
 */
public final class HomeCloneTest {

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("HomeCloneTest");

        suite.test("a cloned home resolves its records under the new root", () -> {
            Path source = seededHome();
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "clone verified clean: " + report.leaks());
            SkillStore cloned = new SkillStore(dest);
            List<Binding> kept = new BindingStore(cloned).read("alpha").bindings();
            assertEquals(1, kept.size(),
                    "only the row about this home survives: " + kept);
            Projection p = kept.get(0).projections().get(0);
            assertEquals(dest.resolve("skills/alpha"), p.sourcePath(),
                    "store-side path follows the clone");
            assertEquals(dest.resolve(".claude/skills/alpha"), p.destPath(),
                    "and the agent-side path follows it too");
            assertEquals(dest.toString(),
                    new ChildHomeRegistry(cloned).read("project:self").orElseThrow().parentHome(),
                    "parentHome follows the clone");
            // A registration is not a record about this home; it is a claim
            // over a repository elsewhere on the machine, and a copy of a home
            // is not a copy of that relationship. #145 item 3. It used to be
            // copied with only its manifest_path re-anchored, leaving
            // project_root naming the source's checkout — which is what made a
            // worktree home resolve its "child home" to the parent checkout.
            assertFalse(Files.exists(dest.resolve("projects/demo/registration.toml")),
                    "the registration is not inherited");
            assertEquals(List.of("demo"), report.droppedRegistrations(),
                    "and it is named in the report rather than silently omitted");
            assertEquals(1, report.droppedBindings().size(),
                    "the binding naming somewhere else is named too: " + report.droppedBindings());
            assertContains(report.droppedBindings().get(0), "/agent-home/skills",
                    "and it says which path made it foreign");
            assertEquals(List.of("project:demo"), report.droppedChildHomes(),
                    "so is the child-home record naming somewhere else");
        });

        suite.test("a mono-repo member's ledger is re-anchored like any other", () -> {
            // MRC-16 (#493). A member's ledger sits one level down, at
            // installed/<repo>/<unit>.projections.json (MRC-10). The clone
            // re-anchored only the top level, so the member's row kept naming
            // the SOURCE home's agent directory and the clone's own
            // verification refused the copy it had just made.
            Home src = Home.conventional("src-");
            Home dst = Home.destination("dst-");
            SkillStore source = new SkillStore(src.store);
            Files.createDirectories(src.store.resolve("repos/mono/skills/member"));
            Path ownClaudeSkills = src.root.resolve(".claude/skills");
            new BindingStore(source).write(new ProjectionLedger("mono/member", List.of(
                    new Binding("m1", "mono/member", UnitKind.SKILL, null, ownClaudeSkills,
                            ConflictPolicy.ERROR, "2026-01-01T00:00:00Z",
                            BindingSource.DEFAULT_AGENT,
                            List.of(new Projection("m1",
                                    src.store.resolve("repos/mono/skills/member"),
                                    ownClaudeSkills.resolve("member"),
                                    ProjectionKind.SYMLINK, null))))));
            assertTrue(Files.isRegularFile(
                            src.store.resolve("installed/mono/member.projections.json")),
                    "fixture precondition: the member ledger is one level down");
            assertEquals(List.of("b1", "b2", "m1"),
                    new BindingStore(source).listAll().stream().map(Binding::bindingId)
                            .sorted().toList(),
                    "and a walk of the ledgers sees it");
            assertEquals("mono/member",
                    new BindingStore(source).findById("m1").orElseThrow().unitName(),
                    "by id too");

            HomeCloner.Report report = HomeCloner.cloneHome(src.store, dst.store);

            assertTrue(report.clean(), "clone clean: " + report.leaks());
            List<Binding> member = new BindingStore(new SkillStore(dst.store))
                    .read("mono/member").bindings();
            assertEquals(1, member.size(), "the member's row survives: " + member);
            assertEquals(dst.root.resolve(".claude/skills"), member.get(0).targetRoot(),
                    "its target follows the copy");
            assertEquals(dst.root.resolve(".claude/skills/member"),
                    member.get(0).projections().get(0).destPath(),
                    "and so does the projection it would undo");
            assertEquals(dst.store.resolve("repos/mono/skills/member"),
                    member.get(0).projections().get(0).sourcePath(),
                    "and the store side");
        });

        // pr-494 #3.
        suite.test("MRC-17: a ledger directory that cannot be listed is named, never skipped in silence", () -> {
            Home src = Home.conventional("src-");
            Home dst = Home.destination("dst-");
            Path installed = Files.createDirectories(dst.store.resolve("installed"));
            Files.writeString(installed.resolve("top.projections.json"), "{}\n");
            Path member = Files.createDirectories(installed.resolve("mono"));
            Files.writeString(member.resolve("member.projections.json"), "{}\n");
            java.util.Set<java.nio.file.attribute.PosixFilePermission> before =
                    Files.getPosixFilePermissions(member);
            Files.setPosixFilePermissions(member, java.util.Set.of());
            try {
                java.util.Map<Path, String> unlistable = new java.util.LinkedHashMap<>();
                List<Path> listed = BindingStore.ledgerFiles(installed, unlistable);
                assertEquals(List.of(installed.resolve("top.projections.json")), listed,
                        "what could be listed is still listed");
                assertEquals(java.util.Set.of(member), unlistable.keySet(),
                        "and the directory that could not be is named, with the reason: " + unlistable);

                // The clone's re-anchor pass does not carry on with a partial list.
                try {
                    HomeCloner.reanchorLedgers(src.store, dst.store, new java.util.ArrayList<>());
                    throw new AssertionError("expected the re-anchor pass to refuse a partial list");
                } catch (java.io.IOException refused) {
                    assertContains(refused.getMessage(), "could not list " + member, "names the directory");
                    assertContains(refused.getMessage(), "was not changed", "says the source is untouched");
                    assertContains(refused.getMessage(), "home clone", "and the command to run again");
                }
            } finally {
                Files.setPosixFilePermissions(member, before);
            }
        });

        suite.test("a legacy home full of absolute paths clones into a clean copy", () -> {
            // The owner's home predates the encoding; if the clone cannot
            // migrate it, the feature is useless on the only home that matters.
            Path source = legacyHome();
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "legacy clone verified clean: " + report.leaks());
            assertTrue(report.stateReanchored() >= 2, "records re-anchored");
            SkillStore cloned = new SkillStore(dest);
            assertEquals(dest.resolve("skills/legacy"),
                    new BindingStore(cloned).read("legacy").bindings().get(0)
                            .projections().get(0).sourcePath(), "legacy ledger re-anchored");
            assertEquals(dest.toString(),
                    new ChildHomeRegistry(cloned).read("project:legacy").orElseThrow().parentHome(),
                    "legacy child home re-anchored");
        });

        suite.test("verification catches a planted absolute path in a state record", () -> {
            Path source = seededHome();
            Path dest = newDir("dest-").resolve("home");
            HomeCloner.cloneHome(source, dest);

            Files.writeString(dest.resolve("installed/planted.projections.json"),
                    "{\"unitName\":\"planted\",\"leak\":\"" + source + "/skills/planted\"}");

            List<HomeCloner.Leak> leaks = HomeCloner.verify(source, dest, false).leaks();

            assertEquals(1, leaks.size(), "one leak found: " + leaks);
            assertEquals("installed/planted.projections.json", leaks.get(0).path(), "leak path");
            assertEquals("FILE_CONTENT", leaks.get(0).kind(), "leak kind");
        });

        suite.test("verification catches a planted absolute symlink back into the source", () -> {
            Path source = seededHome();
            Path dest = newDir("dest-").resolve("home");
            HomeCloner.cloneHome(source, dest);

            Files.createSymbolicLink(dest.resolve("skills/planted-link"),
                    source.resolve("skills/alpha"));

            List<HomeCloner.Leak> leaks = HomeCloner.verify(source, dest, false).leaks();

            assertEquals(1, leaks.size(), "one leak found: " + leaks);
            assertEquals("SYMLINK_TARGET", leaks.get(0).kind(), "leak kind");
            assertContains(leaks.get(0).path(), "planted-link", "leak path");
        });

        suite.test("an absolute in-home symlink is rewritten relative and still resolves", () -> {
            Path source = seededHome();
            Files.createDirectories(source.resolve("skills/beta/test_graph"));
            Files.createDirectories(source.resolve("skills/alpha/project_sdk_sources/sdk"));
            Files.writeString(source.resolve("skills/alpha/project_sdk_sources/sdk/marker"), "sdk");
            Files.createSymbolicLink(source.resolve("skills/beta/test_graph/sdk"),
                    source.resolve("skills/alpha/project_sdk_sources/sdk"));
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            Path link = dest.resolve("skills/beta/test_graph/sdk");
            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertEquals(1, report.linksRelativized(), "one link relativized");
            assertFalse(Files.readSymbolicLink(link).isAbsolute(), "link is relative");
            assertEquals("sdk", Files.readString(link.resolve("marker")).trim(),
                    "relative link resolves inside the copy");
        });

        suite.test("a symlink out of the home is reproduced verbatim", () -> {
            Path source = seededHome();
            Path outside = newDir("outside-");
            Files.writeString(outside.resolve("tool"), "#!/bin/sh\n");
            Files.createSymbolicLink(source.resolve("bin/cli/tool"), outside.resolve("tool"));
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.cloneHome(source, dest);

            assertEquals(outside.resolve("tool"),
                    Files.readSymbolicLink(dest.resolve("bin/cli/tool")), "external link verbatim");
        });

        suite.test("a link into a THIRD home fails the clone; one into a toolchain does not", () -> {
            // Issue #49. The check used to ask only "does anything resolve back
            // to the SOURCE", which the measured defect satisfied: the cloned
            // homes for meta-orchestrator and spec-double-compiler carried
            //   skills/deploy-helm/test_graph/build-logic
            //     -> ~/.skill-manager/skills/test-graph/project_sdk_sources/build-logic
            // — the operator's LIVE home, which was not the source, so the
            // clone reported independence while a Gradle build through the copy
            // wrote into the one home the copy exists to stay out of.
            //
            // Both halves are asserted together on purpose. "Nothing may
            // resolve outside the copy" would catch the first link and also the
            // second, and a home legitimately carries 14–18 links to
            // interpreters it does not own; a rule that fires on those is a
            // rule that gets switched off.
            Path source = seededHome();
            Path foreignHome = seededHome();
            Files.createDirectories(foreignHome.resolve("skills/test-graph/project_sdk_sources"));
            Files.writeString(
                    foreignHome.resolve("skills/test-graph/project_sdk_sources/marker"), "sdk\n");
            Path toolchain = newDir("toolchain-");
            Files.createDirectories(toolchain.resolve("bin"));
            Files.writeString(toolchain.resolve("bin/python3.14"), "#!/bin/sh\n");

            Files.createDirectories(source.resolve("skills/beta/test_graph"));
            Files.createSymbolicLink(source.resolve("skills/beta/test_graph/build-logic"),
                    foreignHome.resolve("skills/test-graph/project_sdk_sources"));
            Files.createSymbolicLink(source.resolve("skills/beta/test_graph/python"),
                    toolchain.resolve("bin/python3.14"));
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertFalse(report.clean(),
                    "a link reaching another home fails the clone: " + report.leaks());
            List<HomeCloner.Leak> foreign = report.leaks().stream()
                    .filter(leak -> leak.kind().equals("FOREIGN_HOME")).toList();
            assertEquals(1, foreign.size(),
                    "exactly the link into the other home, not the interpreter: " + report.leaks());
            assertContains(foreign.get(0).path(), "build-logic",
                    "the leak names the link that reaches the other home");
            assertContains(foreign.get(0).detail(), foreignHome.toString(),
                    "and names the home it reaches, so the reader can act on it");
            assertTrue(Files.isSymbolicLink(dest.resolve("skills/beta/test_graph/python")),
                    "the interpreter link is still copied — it is not the problem");
        });

        suite.test("a relative link through an absolute parent still reaches the other home", () -> {
            // The disguised shape from #49: the offending target was
            // `sdk/../standard-nodes`, a RELATIVE spelling whose parent `sdk`
            // was itself the absolute link into the foreign home. Anything that
            // inspects link text sees a harmless relative path; only resolving
            // the physical path sees where it lands. Same reason the
            // [[vendored]] validator compares resolved paths.
            Path source = seededHome();
            Path foreignHome = seededHome();
            Files.createDirectories(foreignHome.resolve("skills/vendored/standard-nodes"));
            Files.writeString(
                    foreignHome.resolve("skills/vendored/standard-nodes/marker"), "nodes\n");
            Files.createDirectories(source.resolve("skills/beta/test_graph"));
            Files.createSymbolicLink(source.resolve("skills/beta/test_graph/sdk"),
                    foreignHome.resolve("skills/vendored"));
            Files.createSymbolicLink(source.resolve("skills/beta/test_graph/standard-nodes"),
                    Path.of("sdk/standard-nodes"));
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            List<String> foreign = report.leaks().stream()
                    .filter(leak -> leak.kind().equals("FOREIGN_HOME"))
                    .map(HomeCloner.Leak::path).toList();
            assertTrue(foreign.stream().anyMatch(p -> p.endsWith("standard-nodes")),
                    "the relative link is caught by where it lands, not by how it is spelled: "
                            + report.leaks());
        });

        suite.test("cache/ is not copied", () -> {
            Path source = seededHome();
            Files.createDirectories(source.resolve("cache/uv-tools"));
            Files.writeString(source.resolve("cache/uv-tools/blob"), "x".repeat(1024));
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.cloneHome(source, dest);

            // MRC-11: the copy's cache/ holds its own shape record and nothing of the source's.
            try (var entries = Files.list(dest.resolve("cache"))) {
                assertEquals(List.of("applied-shape.json"),
                        entries.map(p -> p.getFileName().toString()).toList(), "cache skipped");
            }
            assertTrue(Files.exists(dest.resolve("skills/alpha")), "skills copied");
        });

        suite.test("derived build caches are skipped, not copied and then leaked", () -> {
            // Found by cloning a replica of the real home: a .pyc embeds its
            // co_filename and a Gradle executionHistory.bin embeds task input
            // paths. Both are binary, so re-anchoring them would corrupt them;
            // copying them unchanged would leak. They are regenerated anyway.
            Path source = seededHome();
            Path pycache = Files.createDirectories(
                    source.resolve("skills/alpha/scripts/__pycache__"));
            Files.write(pycache.resolve("mod.cpython-312.pyc"),
                    ("\0\0\0\0" + source + "/skills/alpha/scripts/mod.py\0")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Path gradle = Files.createDirectories(
                    source.resolve("skills/alpha/.gradle/8.14.3/executionHistory"));
            Files.write(gradle.resolve("executionHistory.bin"),
                    ("\0" + source + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertFalse(Files.exists(dest.resolve("skills/alpha/scripts/__pycache__")),
                    "__pycache__ skipped");
            assertFalse(Files.exists(dest.resolve("skills/alpha/.gradle")), ".gradle skipped");
        });

        suite.test("a script shim with a hardcoded path is re-anchored and still runs", () -> {
            // The other shim shape. bin/cli/jinja2 is a symlink and is fixed
            // by relativizing; bin/cli/tla-spec-dev is a bash script that
            // bakes the absolute path into its body, and only byte
            // substitution can move it. Generated by `skill-script:` CLI deps.
            Path source = seededHome();
            Path tool = scriptShimFixture(source);

            Path dest = newDir("dest-").resolve("home");
            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            Path clonedShim = dest.resolve("bin/cli/demo-tool");
            String body = Files.readString(clonedShim);
            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertContains(body, dest.resolve("skills/alpha/scripts/tool.sh").toString(),
                    "shim body points at the destination home");
            assertFalse(body.contains(source.toString()), "no source path survives in the shim");
            assertTrue(Files.isExecutable(clonedShim),
                    "exec bit survives the copy and the rewrite");
            assertEquals("TOOL_OK", runShim(clonedShim), "the cloned shim actually executes");
            // And the original is untouched — the clone reads, never writes, the source.
            assertContains(Files.readString(tool), "TOOL_OK", "source tool intact");
        });

        suite.test("a deep destination lengthens the exec line, and the shim still runs", () -> {
            // The hardcoded path sits on the exec line, not the shebang. Only
            // line 1 passes through the kernel's fixed-size buffer; the exec
            // line is a shell string bounded by ARG_MAX, so it does not
            // truncate. Measured: an 887-byte exec line runs fine.
            Path source = seededHome();
            scriptShimFixture(source);
            Path dest = newDir("dest-");
            while (dest.toString().length() < 700) dest = dest.resolve("d".repeat(60));

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            Path clonedShim = dest.resolve("bin/cli/demo-tool");
            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertTrue(Files.readString(clonedShim).length() > 700, "exec line really is long");
            assertEquals("TOOL_OK", runShim(clonedShim), "long exec line still executes");
        });

        suite.test("a shim whose target lives under cache/ is reported, not silently broken", () -> {
            // The real bin/cli/computeq execs
            // <home>/cache/skill-script-deploy-helm-computeq/venv/bin/computeq.
            // cache/ is skipped (those three venvs are 530 MB each), so the
            // re-anchored path is correct and points at nothing. It is not a
            // leak — but the operator has to be told, or the clone hands over
            // a broken tool while reporting success.
            Path source = seededHome();
            Path cached = Files.createDirectories(
                    source.resolve("cache/skill-script-demo/venv/bin"));
            Files.writeString(cached.resolve("demo"), "#!/bin/sh\necho CACHED\n");
            Path shim = Files.createDirectories(source.resolve("bin/cli")).resolve("demo");
            Files.writeString(shim, "#!/bin/sh\nexec \""
                    + source.resolve("cache/skill-script-demo/venv/bin/demo") + "\" \"$@\"\n");
            dev.skillmanager.shared.util.Fs.makeExecutable(shim);
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "not a leak — nothing names the source: " + report.leaks());
            assertEquals(1, report.danglingReferences().size(),
                    "dangling script reference reported: " + report.danglingReferences());
            assertContains(report.danglingReferences().get(0), "bin/cli/demo",
                    "names the shim");
            assertContains(report.danglingReferences().get(0),
                    "cache/skill-script-demo/venv/bin/demo", "names the missing target");
        });

        suite.test("a shim whose target does survive the clone is not reported as dangling", () -> {
            Path source = seededHome();
            scriptShimFixture(source);
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertEquals(List.of(), report.danglingReferences(),
                    "a resolvable shim is not flagged");
        });

        suite.test("a provisioned shebang is re-anchored at the copy's own interpreter", () -> {
            // A shebang is resolved literally by the kernel, exactly like a
            // symlink target, so it cannot carry $SKILL_MANAGER_HOME. Left
            // alone, the copy would execute the source home's python.
            //
            // Staged under pm/ rather than venvs/: venvs/ is skipped and
            // re-provisioned, but pm/ holds the bundled node and uv that
            // re-provisioning itself needs, so it is copied and its shebangs
            // are the ones that must be re-anchored.
            Path source = seededHome();
            Path pmBin = Files.createDirectories(source.resolve("pm/uv/bin"));
            Files.writeString(pmBin.resolve("uvx"),
                    "#!" + source + "/pm/uv/bin/python\nprint('hi')\n");
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            String shebang = Files.readString(dest.resolve("pm/uv/bin/uvx"));
            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertEquals(1, report.provisionedRewritten(), "one provisioned file rewritten");
            assertContains(shebang, "#!" + dest + "/pm/uv/bin/python",
                    "shebang points at the copy");
        });

        suite.test("toolchain roots are skipped for re-provisioning, pm is kept", () -> {
            // Installers write into venvs/, tools/ and npm/ (UV_TOOL_DIR,
            // SKILL_MANAGER_CACHE_DIR, sync --force-scripts), so sharing one
            // copy between homes would move this mechanism's own bug from
            // skills/ to venvs/. A clone carries none of them and
            // re-provisions from cli-lock.toml instead. pm/ is the exception:
            // it holds the package managers re-provisioning needs.
            Path source = seededHome();
            Files.createDirectories(source.resolve("venvs/jinja2-cli/bin"));
            Files.writeString(source.resolve("venvs/jinja2-cli/bin/jinja2"),
                    "#!" + source + "/venvs/jinja2-cli/bin/python\n");
            Files.createDirectories(source.resolve("tools/vision-toolbelt"));
            Files.writeString(source.resolve("tools/vision-toolbelt/model.bin"), "weights");
            Files.createDirectories(source.resolve("npm/hyper-experiments"));
            Files.writeString(source.resolve("npm/hyper-experiments/index.js"), "//js");
            Files.createDirectories(source.resolve("pm/uv/bin"));
            Files.writeString(source.resolve("pm/uv/bin/uv"), "#!/bin/sh\nexit 0\n");
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertTrue(Files.notExists(dest.resolve("venvs")), "venvs/ not copied");
            assertTrue(Files.notExists(dest.resolve("tools")), "tools/ not copied");
            assertTrue(Files.notExists(dest.resolve("npm")), "npm/ not copied");
            assertTrue(Files.isRegularFile(dest.resolve("pm/uv/bin/uv")),
                    "pm/ IS copied - re-provisioning needs the bundled package managers");
        });

        suite.test("authored unit content is reported but never rewritten", () -> {
            // spec .history records are append-only evidence of what a past
            // run did; the absolute path in them is the fact being recorded.
            Path source = seededHome();
            Path history = Files.createDirectories(
                    source.resolve("skills/alpha/specs/.history/ticket"));
            String record = "validated against " + source + "/skills/alpha at 2026-01-01\n";
            Files.writeString(history.resolve("result.md"), record);
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "content references do not fail a default clone");
            assertEquals(List.of("skills/alpha/specs/.history/ticket/result.md"),
                    report.contentReferences(), "content reference reported");
            assertEquals(record,
                    Files.readString(dest.resolve("skills/alpha/specs/.history/ticket/result.md")),
                    "content byte-identical");
        });

        suite.test("--strict fails the same clone that default mode accepts", () -> {
            Path source = seededHome();
            Path history = Files.createDirectories(
                    source.resolve("skills/alpha/specs/.history/ticket"));
            Files.writeString(history.resolve("result.md"), "ran in " + source + "\n");
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest, true);

            assertFalse(report.clean(), "strict mode fails on unit content");
            assertEquals("CONTENT_REFERENCE", report.leaks().get(0).kind(), "leak kind");
        });

        suite.test("classification keeps a venv inside a skill out of the content class", () -> {
            assertEquals(HomeCloner.Surface.STATE,
                    HomeCloner.classify("installed/alpha.projections.json"), "ledger");
            assertEquals(HomeCloner.Surface.STATE,
                    HomeCloner.classify("units.lock.toml"), "root config");
            assertEquals(HomeCloner.Surface.PROVISIONED,
                    HomeCloner.classify("skills/deploy-helm/.venv/bin/pytest"), "in-skill venv");
            assertEquals(HomeCloner.Surface.PROVISIONED,
                    HomeCloner.classify("venvs/jinja2-cli/bin/jinja2"), "top-level venv");
            assertEquals(HomeCloner.Surface.CONTENT,
                    HomeCloner.classify("skills/deploy-helm/SKILL.md"), "authored content");
        });

        suite.test("generated state under a content root is checked, not excused", () -> {
            // harnesses/ is a content root, but harnesses/instances/ holds
            // .harness-instance.json whose agent-home fields default to
            // subdirectories of the home itself.
            assertEquals(HomeCloner.Surface.STATE,
                    HomeCloner.classify("harnesses/instances/i1/.harness-instance.json"),
                    "harness instance lock");
            assertEquals(HomeCloner.Surface.CONTENT,
                    HomeCloner.classify("harnesses/reviewer/harness.toml"), "harness template");
            assertEquals(HomeCloner.Surface.STATE,
                    HomeCloner.classify("plugin-marketplace/.claude-plugin/marketplace.json"),
                    "generated marketplace manifest");
        });

        suite.test("an unrecognized top-level directory is state, not excused content", () -> {
            // Default-deny: a directory this version has never heard of must
            // not be waved through as authored content.
            assertEquals(HomeCloner.Surface.STATE,
                    HomeCloner.classify("some-future-feature/state.json"), "unknown root");
        });

        suite.test("a leak in generated state under a content root fails the clone", () -> {
            Path source = seededHome();
            Path instance = Files.createDirectories(
                    source.resolve("harnesses/instances/i1"));
            Files.writeString(instance.resolve(".harness-instance.json"),
                    "{\"harnessName\":\"h\",\"instanceId\":\"i1\"}");
            Path dest = newDir("dest-").resolve("home");
            HomeCloner.cloneHome(source, dest);
            // Plant after the clone so the fallback re-anchor cannot repair it;
            // this asserts the *check*, not the repair.
            Files.writeString(dest.resolve("harnesses/instances/i1/.harness-instance.json"),
                    "{\"claudeConfigDir\":\"" + source + "/harnesses/instances/i1/claude\"}");

            List<HomeCloner.Leak> leaks = HomeCloner.verify(source, dest, false).leaks();

            assertEquals(1, leaks.size(), "harness instance leak caught: " + leaks);
            assertEquals("FILE_CONTENT", leaks.get(0).kind(), "leak kind");
        });

        suite.test("state the structured passes do not model is still re-anchored", () -> {
            // installed/<unit>.json origin, Projection.backupOf, the harness
            // instance lock and the root-level project-lock.toml are all
            // reachable home paths that no structured writer re-anchors.
            //
            // The projects/<name>/project-lock.toml this used to stage moved to
            // the root spelling: projects/ is no longer copied at all (#145
            // item 3), so a fixture under it would prove the catch-all works by
            // staging a file the clone never sees.
            Path source = legacyHome();
            Files.writeString(source.resolve("project-lock.toml"),
                    "version = 1\n[[bindings]]\ntarget_root = \"" + source + "/harnesses/x\"\n");
            Files.writeString(source.resolve("installed/legacy.json"),
                    "{\"name\":\"legacy\",\"origin\":\"" + source + "/skills/legacy\"}");
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertTrue(report.clean(), "clone clean: " + report.leaks());
            assertContains(Files.readString(dest.resolve("project-lock.toml")),
                    dest + "/harnesses/x", "project-lock re-anchored");
            assertContains(Files.readString(dest.resolve("installed/legacy.json")),
                    dest + "/skills/legacy", "installed record re-anchored");
        });

        suite.test("a shebang too long for the kernel fails the clone instead of shipping broken", () -> {
            // Substitution removes the source path, so verify() cannot see
            // this: the file is simply a tool that will not exec.
            Path source = newDir("s-");
            new SkillStore(source).init();
            Path pmBin = Files.createDirectories(source.resolve("pm/tool/bin"));
            Files.writeString(pmBin.resolve("tool"),
                    "#!" + source + "/pm/tool/bin/python\nprint('hi')\n");
            Path deep = newDir("d-");
            for (int i = 0; i < 40; i++) deep = deep.resolve("aaaaaaaaaaaaaaaaaaaa");
            Path dest = deep.resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            // Two findings, both true: the shebang would not fit, and because
            // it was therefore not rewritten the source path also survives.
            assertFalse(report.clean(), "overlong shebang fails the clone");
            assertTrue(report.leaks().stream().anyMatch(l -> l.kind().equals("SHEBANG_TOO_LONG")),
                    "overflow reported: " + report.leaks());
        });

        suite.test("a text header with a binary tail is not rewritten", () -> {
            // looksBinary sniffed only the first 8 KB, so a NUL-free prefix
            // let a binary payload be substituted whole and every offset in
            // the tail shifted.
            Path source = seededHome();
            Path venvBin = Files.createDirectories(source.resolve("pm/tool/bin"));
            byte[] head = ("# " + "x".repeat(9000) + "\n# " + source + "\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] tail = new byte[]{0, 1, 2, 3};
            byte[] payload = new byte[head.length + tail.length];
            System.arraycopy(head, 0, payload, 0, head.length);
            System.arraycopy(tail, 0, payload, head.length, tail.length);
            Files.write(venvBin.resolve("packed"), payload);
            Path dest = newDir("dest-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertEquals((long) payload.length, Files.size(dest.resolve("pm/tool/bin/packed")),
                    "binary-tailed file copied byte for byte");
            assertFalse(report.clean(), "and reported rather than silently rewritten");
        });

        suite.test("a failed clone leaves no partial destination behind", () -> {
            // A partial clone is worse than none: it leaves a populated
            // directory the next attempt refuses as "not empty". Failure is
            // induced with a destination deep enough that some of the tree
            // copies and then a path crosses the filesystem's limit.
            Path source = seededHome();
            Path deepSource = source.resolve("skills/alpha")
                    .resolve("n".repeat(120)).resolve("m".repeat(120));
            Files.createDirectories(deepSource);
            Files.writeString(deepSource.resolve("buried.txt"), "x");
            Path dest = newDir("dest-");
            // The destination is grown until "<dest>/skills/alpha/<n120>/<m120>/
            // buried.txt" clears the platform's path limit while <dest> itself
            // still does not, so the parent directories are created first and
            // the failure lands mid-copy with a partial tree on disk.
            //
            // The limit is PROBED, not assumed. Hard-coding the 820 that clears
            // macOS's 1024-byte PATH_MAX made this case vacuous on Linux, whose
            // limit is 4096: the clone simply succeeded, `failed` stayed false,
            // and this was one of exactly two cases that failed on ubuntu-latest.
            int longestCreatable = probeLongestCreatablePath(dest);
            // Back off far enough that <dest> and <dest>/skills/alpha are both
            // creatable, and close enough that adding the 265-character buried
            // suffix still overshoots. The probe steps in 32-character
            // components, so the true limit is within 33 of longestCreatable and
            // (longestCreatable - 100) + 265 clears it with 132 to spare.
            int destLength = longestCreatable - 100;
            while (dest.toString().length() < destLength) {
                dest = dest.resolve("d".repeat(Math.min(60,
                        Math.max(1, destLength - dest.toString().length() - 1))));
            }
            Path target = dest;
            assertTrue(target.toString().length() >= destLength - 60,
                    "fixture only means anything if the destination really got long: "
                            + target.toString().length() + " of " + destLength);

            boolean failed = false;
            try {
                HomeCloner.cloneHome(source, target);
            } catch (java.io.IOException e) {
                failed = true;
            }

            assertTrue(failed, "clone failed on the over-long path");
            assertFalse(Files.exists(target), "no partial destination left behind");
        });

        suite.test("home verify does not claim success while content references survive", () -> {
            // "0 leaks" is not "nothing survives". The command must say what
            // it tolerated, or the operator reads a clean exit as isolation.
            Path source = seededHome();
            Path history = Files.createDirectories(
                    source.resolve("skills/alpha/specs/.history/ticket"));
            Files.writeString(history.resolve("result.md"), "ran in " + source + "\n");
            Path dest = newDir("dest-").resolve("home");
            HomeCloner.cloneHome(source, dest);

            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            java.io.PrintStream previousOut = System.out;
            java.io.PrintStream previousErr = System.err;
            int rc;
            try {
                java.io.PrintStream capture = new java.io.PrintStream(buf, true);
                System.setOut(capture);
                System.setErr(capture);
                rc = new picocli.CommandLine(new dev.skillmanager.commands.HomeCommand.VerifyCmd())
                        .execute("--home", dest.toString(), "--against", source.toString());
            } finally {
                System.setOut(previousOut);
                System.setErr(previousErr);
            }
            String out = buf.toString();

            assertEquals(0, rc, "tolerated references still exit 0");
            assertContains(out, "unit-content file(s) mention", "content references surfaced");
            assertContains(out, "specs/.history/ticket/result.md", "the specific file is named");
        });

        // ------------------------------------------------- issue #145

        suite.test("a clone re-anchors the ledger's AGENT-home paths, not just the store's", () -> {
            // #145. Re-anchoring re-rooted paths inside the STORE and left
            // everything else alone, on the rule that a path outside the home
            // names something real elsewhere. An agent directory is not
            // "elsewhere": <root>/.claude sits beside <root>/.skill-manager and
            // is as much a part of that home as the store is — it is the span
            // HomeDescriptor already encodes and the span
            // LaunchEnv#requireClaudeRedirected already polices.
            //
            // Measured before the fix, with the CLI, against a fixture $HOME: an
            // `uninstall` in the copy walked these inherited rows and deleted
            // three of the SOURCE home's global skill links, printing
            // "✓ unbound" three times and exiting 0.
            Home src = Home.conventional("src-");
            Home dst = Home.destination("dst-");

            HomeCloner.Report report = HomeCloner.cloneHome(src.store, dst.store);

            assertTrue(report.clean(), "clone clean: " + report.leaks());
            List<Binding> bindings = new BindingStore(new SkillStore(dst.store)).read("alpha")
                    .bindings();
            Binding managed = bindings.stream()
                    .filter(b -> b.source() == BindingSource.DEFAULT_AGENT).findFirst()
                    .orElseThrow();
            assertEquals(dst.root.resolve(".claude/skills"), managed.targetRoot(),
                    "the default-agent target follows the copy");
            assertEquals(dst.root.resolve(".claude/skills/alpha"),
                    managed.projections().get(0).destPath(),
                    "and so does the projection it would undo");
            assertFalse(managed.projections().get(0).destPath().startsWith(src.root),
                    "nothing in the copy still names the source home's agent tree");

            // The bound, asserted in the same test so a fix cannot satisfy one
            // half by widening until it swallows the other. This half used to
            // read "a binding to a project checkout is genuinely external and
            // must survive verbatim", and that was measured wrong: a ledger
            // row is not an opinion about where to write, it is the exact
            // footprint `unbind`/`uninstall` will undo. Surviving verbatim
            // means the copy holds a live instruction to delete files in a
            // checkout it was never pointed at — 18 such rows across four of
            // the operator's repositories in one scratch home. So the bound is
            // now the other way round: the row does not survive, and the copy
            // says which one it dropped.
            assertTrue(bindings.stream().noneMatch(b -> b.source() == BindingSource.EXPLICIT),
                    "the row naming a checkout outside this home is not inherited: " + bindings);
            assertEquals(1, report.droppedBindings().size(),
                    "and it is named rather than silently omitted: " + report.droppedBindings());
            assertContains(report.droppedBindings().get(0), "/some-checkout/.agent/skills",
                    "the report says which path made it foreign");
        });

        // --------------------------------------- inherited foreign claims (D2)

        suite.test("a clone inherits no claim over a checkout outside the new home", () -> {
            // Measured with the CLI on a home under /private/tmp: `bindings
            // list` showed 18 rows naming four of the operator's real
            // repositories, each with live SYMLINK projection targets inside
            // them, and `uninstall <unit> --dry-run` in that brand-new home
            // refused, naming two of those repositories as the thing to remove
            // first. The registration store had already been cleared for
            // exactly this reason (#145 item 3); the projection ledger and
            // child-homes/ are the same claim, one file over.
            Home src = Home.conventional("src-");
            Home dst = Home.destination("dst-");
            // Deliberately NOT under /Users and NOT a literal-prefix cousin of
            // either home: the property is "outside the home being created",
            // and a check written as a path-prefix test would call these
            // domestic under a temp-dir fixture. Both foreign checkouts and
            // both homes live under the same temp root.
            Path foreignA = newDir("foreign-checkout-a-");
            Path foreignB = newDir("foreign-checkout-b-");
            pollute(src, foreignA, foreignB);

            // Companion 1, mandatory: prove the pollution is there BEFORE the
            // clone. A fixture that is clean by construction makes "zero
            // foreign rows" vacuously true, and being clean by construction is
            // exactly why this survived four evals.
            List<Binding> sourceRows = new BindingStore(new SkillStore(src.store))
                    .read("alpha").bindings();
            assertEquals(4, sourceRows.size(),
                    "fixture precondition: 2 domestic + 2 foreign rows, got " + sourceRows);
            assertEquals(2, (int) sourceRows.stream()
                            .filter(b -> outside(b.targetRoot(), src.root)).count(),
                    "fixture precondition: 2 rows name somewhere outside the source home");
            assertEquals(List.of("project:foreign-a", "project:foreign-b"),
                    new ChildHomeRegistry(new SkillStore(src.store)).childHomesClaiming("alpha"),
                    "fixture precondition: 2 child-home records claim the unit");

            HomeCloner.Report report = HomeCloner.cloneHome(src.store, dst.store);

            List<Binding> rows = new BindingStore(new SkillStore(dst.store))
                    .read("alpha").bindings();
            // Companion 3: a short or empty listing must not read as "no
            // foreign rows". The copy has to still hold its own rows.
            assertEquals(2, rows.size(),
                    "the copy keeps exactly its own rows, not zero: " + rows);
            for (Binding b : rows) {
                assertFalse(outside(b.targetRoot(), dst.root),
                        "no surviving row names anything outside the new home: " + b.targetRoot());
                for (Projection p : b.projections()) {
                    assertFalse(outside(p.destPath(), dst.root),
                            "no surviving projection names anything outside it: " + p.destPath());
                }
            }
            assertEquals(2, report.droppedBindings().size(),
                    "both foreign rows named in the report: " + report.droppedBindings());

            // The child-homes half, and the operator-visible symptom it caused.
            assertEquals(List.of(), new ChildHomeRegistry(new SkillStore(dst.store))
                            .childHomesClaiming("alpha"),
                    "no inherited child-home claim, so `uninstall` has nothing to refuse over");
            assertEquals(List.of("project:foreign-a", "project:foreign-b"),
                    report.droppedChildHomes(), "and both are named");
            // Can-fail companion for the drop rule itself: a self-referential
            // record — the shape every per-checkout home has — must survive.
            assertTrue(new ChildHomeRegistry(new SkillStore(dst.store)).exists("project:self"),
                    "the record about this home itself is inherited and re-anchored");
            assertEquals(dst.store.toString(),
                    new ChildHomeRegistry(new SkillStore(dst.store))
                            .read("project:self").orElseThrow().childHome(),
                    "and its childHome follows the copy");

            // And the source is untouched — a filter, not a deletion.
            assertEquals(4, new BindingStore(new SkillStore(src.store))
                            .read("alpha").bindings().size(),
                    "the source home still holds all four rows");
        });

        suite.test("verification catches a planted reference to the source's agent home", () -> {
            // The mutation guard for the test above. Re-anchoring is one pass
            // over records the production serde can parse; anything it cannot
            // parse, or a future record shape nobody remapped, has to fail the
            // clone rather than ride along. Before #145 this file was invisible
            // to the check, because the check only ever searched for the STORE
            // root's bytes.
            Home src = Home.conventional("src-");
            Home dst = Home.destination("dst-");
            HomeCloner.cloneHome(src.store, dst.store);

            Files.writeString(dst.store.resolve("installed/planted.projections.json"),
                    "{\"unitName\":\"planted\",\"destPath\":\""
                            + src.root.resolve(".codex/skills/planted") + "\"}");

            List<HomeCloner.Leak> leaks = HomeCloner.verify(src.store, dst.store, false).leaks();

            assertEquals(1, leaks.size(), "one leak found: " + leaks);
            assertEquals(HomeCloner.Leak.SOURCE_AGENT_HOME, leaks.get(0).kind(), "leak kind");
            assertContains(leaks.get(0).detail(), "delete",
                    "the report says what acting on it would do, not just that it exists");
        });

        suite.test("a link into ANOTHER home's agent dir fails the clone", () -> {
            // The agent-tree twin of #49's FOREIGN_HOME. looksLikeStoreRoot is
            // false for ~/.claude — it has no installed/ + skills/ pair and no
            // descriptor — so a link into the operator's global agent tree
            // passed a check whose success line said "no path in it reaches any
            // other Skill Manager home". True, and the reader heard something
            // else.
            Home src = Home.conventional("src-");
            Home dst = Home.destination("dst-");
            Home other = Home.conventional("other-");
            Path otherSkills = Files.createDirectories(other.root.resolve(".claude/skills/victim"));
            Files.writeString(otherSkills.resolve("SKILL.md"), "---\nname: victim\n---\n");
            // A plain .claude that no home owns — the negative half.
            Path unowned = newDir("unowned-");
            Files.createDirectories(unowned.resolve(".claude/skills/bystander"));
            Files.createSymbolicLink(src.store.resolve("skills/alpha/reaches-agent-home"),
                    other.root.resolve(".claude/skills/victim"));
            Files.createSymbolicLink(src.store.resolve("skills/alpha/reaches-nobodys-config"),
                    unowned.resolve(".claude/skills/bystander"));

            HomeCloner.Report report = HomeCloner.cloneHome(src.store, dst.store);

            List<HomeCloner.Leak> foreign = report.leaks().stream()
                    .filter(leak -> leak.kind().equals(HomeCloner.Leak.FOREIGN_AGENT_HOME))
                    .toList();
            assertFalse(report.clean(), "a link into another home's agent dir fails the clone");
            assertEquals(1, foreign.size(),
                    "exactly the one whose .claude belongs to a home: " + report.leaks());
            assertContains(foreign.get(0).path(), "reaches-agent-home", "names the offending link");
            assertTrue(Files.isSymbolicLink(dst.store.resolve("skills/alpha/reaches-nobodys-config")),
                    "a .claude no Skill Manager home owns is not this mechanism's business");
        });

        suite.test("cloning onto a non-empty destination is refused", () -> {
            Path source = seededHome();
            Path dest = newDir("dest-");
            Files.writeString(dest.resolve("occupied"), "x");

            boolean refused = false;
            try {
                HomeCloner.cloneHome(source, dest);
            } catch (java.io.IOException e) {
                refused = e.getMessage().contains("not empty");
            }
            assertTrue(refused, "non-empty destination refused");
        });

        suite.test("cloning into a subdirectory of the source is refused", () -> {
            Path source = seededHome();

            boolean refused = false;
            try {
                HomeCloner.cloneHome(source, source.resolve("nested-home"));
            } catch (java.io.IOException e) {
                refused = e.getMessage().contains("must not nest");
            }
            assertTrue(refused, "nested destination refused");
        });

        // #281 / DEF-282. Asserts on the COPY, with a real-shaped token, and
        // that is the whole point: #281 sat open for weeks as an "unverified
        // inference" precisely because it was reasoned from the absence of an
        // exclusion rather than by cloning a home and looking.
        suite.test("a clone does not carry the legacy registry credential", () -> {
            Path source = seededHome();
            Path token = source.resolve("auth.token");
            Files.writeString(token, """
                    {"access_token":"FAKE-ACCESS","refresh_token":"FAKE-REFRESH",\
                    "expires_at":"2099-01-01T00:00:00Z"}
                    """);
            try {
                Files.setPosixFilePermissions(token,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // a filesystem without POSIX modes does not change the claim
            }
            Path dest = newDir("dest-credential-").resolve("home");

            HomeCloner.Report report = HomeCloner.cloneHome(source, dest);

            assertFalse(Files.exists(dest.resolve("auth.token")),
                    "the copy holds no auth.token");
            assertTrue(Files.isRegularFile(token),
                    "and the SOURCE still has its own — this drops a copy, it does not log you out");
            assertEquals(List.of("auth.token"),
                    HomeCloner.credentialsNotCopied(source),
                    "the clone can say what it did not carry, read from the source: "
                            + "'there was never one' and 'you had one' are different answers");
            assertTrue(report.clean(), "and the copy still verifies clean: " + report.leaks());
        });

        // THE COMPANION. Without it, "no auth.token in the copy" is also what a
        // clone that copied nothing at all would produce, and what a source
        // with no token would produce.
        suite.test("COMPANION: a home with no credential makes no claim, and other root files still travel", () -> {
            Path source = seededHome();
            Files.writeString(source.resolve("home.policy.toml"), "# a root file that is not a secret\n");
            Path dest = newDir("dest-no-credential-").resolve("home");

            HomeCloner.cloneHome(source, dest);

            assertEquals(List.of(), HomeCloner.credentialsNotCopied(source),
                    "nothing to report when there was nothing to drop");
            assertTrue(Files.isRegularFile(dest.resolve("home.policy.toml")),
                    "an ordinary root file is still copied — the exclusion is one file, "
                            + "not a new rule about root files");
        });

        suite.test("OHV-6 (#352 shape 3): a clone's marketplace manifest names the CLONE, not its source", () -> {
            Home source = Home.conventional("mp-source-");
            var sourceMp = new dev.skillmanager.project.PluginMarketplace(new SkillStore(source.store()));
            sourceMp.regenerate();
            String sourceName = sourceMp.name();
            Home dest = Home.destination("mp-dest-");

            HomeCloner.cloneHome(source.store(), dest.store());

            var destMp = new dev.skillmanager.project.PluginMarketplace(new SkillStore(dest.store()));
            String claimed = dev.skillmanager.project.PluginMarketplace.manifestName(destMp.manifestPath())
                    .orElse(null);
            assertFalse(sourceName.equals(destMp.name()), "precondition: two stores, two identities");
            assertEquals(destMp.name(), claimed,
                    "the copied manifest was regenerated under the clone's derived identity");
            assertEquals(sourceName, dev.skillmanager.project.PluginMarketplace.manifestName(
                    sourceMp.manifestPath()).orElse(null), "and the source is untouched");
            assertFalse(HomeCloner.rederiveMarketplaceIdentity(new SkillStore(dest.store()), "test"),
                    "a second pass has nothing to re-derive");
            assertTrue(HomeRepair.detect(dest.store()).findings().stream()
                            .noneMatch(f -> f.kind() == HomeRepair.Kind.MARKETPLACE_IDENTITY_COPIED),
                    "and home repair agrees");
        });

        return suite.runAll();
    }

    // ------------------------------------------------------------ fixtures

    /**
     * A home in the layout every real one has: a store at
     * {@code <root>/.skill-manager} with its three agent directories beside it.
     *
     * <p>{@link #seededHome()} deliberately does not have this shape — its
     * store is a bare temp directory, so {@code homeRootFor} answers "itself"
     * and there is no agent span to speak of. That was fine while nothing
     * reasoned about the span, and it is exactly why #145's tests need their
     * own fixture: a defect about the directory beside the store cannot be
     * reproduced in a fixture that has no directory beside the store.
     */
    private record Home(Path root, Path store) {

        static Home conventional(String prefix) throws Exception {
            Path root = newDir(prefix);
            Path store = root.resolve(".skill-manager");
            SkillStore skillStore = new SkillStore(store);
            skillStore.init();
            Files.createDirectories(store.resolve("skills/alpha"));
            Files.writeString(store.resolve("skills/alpha/SKILL.md"),
                    "---\nname: alpha\ndescription: fixture\n---\nbody\n");
            for (String agentDir : List.of(".claude", ".codex", ".gemini")) {
                Files.createDirectories(root.resolve(agentDir).resolve("skills"));
            }
            // The two rows whose difference is the point: a DEFAULT_AGENT row
            // naming this home's own agent directory, and an EXPLICIT row
            // naming a checkout that belongs to neither home.
            Path ownClaudeSkills = root.resolve(".claude/skills");
            new BindingStore(skillStore).write(new ProjectionLedger("alpha", List.of(
                    new Binding("b1", "alpha", UnitKind.SKILL, null, ownClaudeSkills,
                            ConflictPolicy.ERROR, "2026-01-01T00:00:00Z",
                            BindingSource.DEFAULT_AGENT,
                            List.of(new Projection("b1", store.resolve("skills/alpha"),
                                    ownClaudeSkills.resolve("alpha"),
                                    ProjectionKind.SYMLINK, null))),
                    new Binding("b2", "alpha", UnitKind.SKILL, null,
                            Path.of("/some-checkout/.agent/skills"),
                            ConflictPolicy.ERROR, "2026-01-01T00:00:00Z",
                            BindingSource.EXPLICIT,
                            List.of(new Projection("b2", store.resolve("skills/alpha"),
                                    Path.of("/some-checkout/.agent/skills/alpha"),
                                    ProjectionKind.SYMLINK, null))))));
            return new Home(root, store);
        }

        /**
         * The destination shape a clone actually lands in: the checkout and
         * its three empty agent directories exist (bootstrap-home.sh creates
         * them), and the store does not yet.
         */
        static Home destination(String prefix) throws Exception {
            Path root = newDir(prefix);
            for (String agentDir : List.of(".claude", ".codex", ".gemini")) {
                Files.createDirectories(root.resolve(agentDir).resolve("skills"));
            }
            return new Home(root, root.resolve(".skill-manager"));
        }
    }

    /** A home written the way current skill-manager writes one. */
    private static Path seededHome() throws Exception {
        Path home = newDir("source-home-");
        SkillStore store = new SkillStore(home);
        store.init();
        Files.createDirectories(home.resolve("skills/alpha"));
        Files.writeString(home.resolve("skills/alpha/SKILL.md"),
                "---\nname: alpha\ndescription: fixture\n---\nbody\n");
        Files.writeString(home.resolve("units.lock.toml"), "version = 1\n");

        // Two rows and two child-home records, and the difference between each
        // pair is the point (#D2): one is a record about THIS home, which a
        // copy inherits meaningfully once re-anchored; the other is a claim
        // over somewhere else on the machine, which it must not.
        Files.createDirectories(home.resolve(".claude/skills"));
        Path ownClaudeSkills = home.resolve(".claude/skills");
        new BindingStore(store).write(new ProjectionLedger("alpha", List.of(
                new Binding("b0", "alpha", UnitKind.SKILL, null, ownClaudeSkills,
                        ConflictPolicy.ERROR, "2026-01-01T00:00:00Z",
                        BindingSource.DEFAULT_AGENT,
                        List.of(new Projection("b0", home.resolve("skills/alpha"),
                                ownClaudeSkills.resolve("alpha"), ProjectionKind.SYMLINK, null))),
                new Binding("b1", "alpha", UnitKind.SKILL, null, Path.of("/agent-home/skills"),
                        ConflictPolicy.ERROR, "2026-01-01T00:00:00Z",
                        BindingSource.DEFAULT_AGENT,
                        List.of(new Projection("b1", home.resolve("skills/alpha"),
                                Path.of("/agent-home/skills/alpha"),
                                ProjectionKind.SYMLINK, null))))));
        new ChildHomeRegistry(store).write(new ChildHomeRegistry.ChildHomeRecord(
                "project:demo", home.toString(), "/checkout/.skill-manager",
                null, List.of("alpha"), "2026-01-01T00:00:00Z"));
        // The self-referential shape every per-checkout home has: the project
        // home IS the child home. See ProjectChildHomeScaffolder#reportSameHome.
        new ChildHomeRegistry(store).write(new ChildHomeRegistry.ChildHomeRecord(
                "project:self", home.toString(), home.toString(),
                null, List.of("alpha"), "2026-01-01T00:00:00Z"));
        Path projectDir = Files.createDirectories(home.resolve("projects/demo"));
        Files.writeString(projectDir.resolve("skill-project.toml"), "[project]\nname = \"demo\"\n");
        Files.writeString(projectDir.resolve("registration.toml"), """
                [project]
                name = "demo"
                project_root = "/checkout"
                manifest_path = "$SKILL_MANAGER_HOME/projects/demo/skill-project.toml"
                manifest_file = "skill-project.toml"
                profile = ""
                registered_at = "2026-01-01T00:00:00Z"
                """);
        return home;
    }

    /** A home as written before the encoding existed: absolute everywhere. */
    private static Path legacyHome() throws Exception {
        Path home = newDir("legacy-home-");
        new SkillStore(home).init();
        Files.createDirectories(home.resolve("skills/legacy"));
        Files.writeString(home.resolve("skills/legacy/SKILL.md"),
                "---\nname: legacy\ndescription: fixture\n---\nbody\n");
        Files.writeString(home.resolve("installed/legacy.projections.json"), """
                {
                  "unitName" : "legacy",
                  "bindings" : [ {
                    "bindingId" : "b1",
                    "unitName" : "legacy",
                    "unitKind" : "SKILL",
                    "targetRoot" : "%s/.claude/skills",
                    "conflictPolicy" : "ERROR",
                    "createdAt" : "2026-01-01T00:00:00Z",
                    "source" : "DEFAULT_AGENT",
                    "projections" : [ {
                      "bindingId" : "b1",
                      "sourcePath" : "%s",
                      "destPath" : "%s/.claude/skills/legacy",
                      "kind" : "SYMLINK"
                    } ]
                  } ]
                }
                """.formatted(home, home.resolve("skills/legacy"), home));
        Path childHome = Files.createDirectories(home.resolve("child-homes/project_legacy"));
        Files.writeString(childHome.resolve("child-home.json"), """
                { "id" : "project:legacy", "parentHome" : "%s",
                  "childHome" : "%s", "units" : [ "legacy" ],
                  "createdAt" : "2026-01-01T00:00:00Z" }
                """.formatted(home, home));
        Path projectDir = Files.createDirectories(home.resolve("projects/legacy"));
        Files.writeString(projectDir.resolve("skill-project.toml"), "[project]\nname = \"legacy\"\n");
        Files.writeString(projectDir.resolve("registration.toml"), """
                [project]
                name = "legacy"
                project_root = "/checkout"
                manifest_path = "%s"
                manifest_file = "skill-project.toml"
                profile = ""
                registered_at = "2026-01-01T00:00:00Z"
                """.formatted(home.resolve("projects/legacy/skill-project.toml")));
        return home;
    }

    /**
     * The {@code skill-script:} shim shape: a shell script in {@code bin/cli/}
     * whose body hardcodes an absolute path to a script inside the home.
     * Returns the target script.
     */
    private static Path scriptShimFixture(Path home) throws Exception {
        Path scripts = Files.createDirectories(home.resolve("skills/alpha/scripts"));
        Path tool = scripts.resolve("tool.sh");
        Files.writeString(tool, "#!/bin/sh\necho TOOL_OK\n");
        dev.skillmanager.shared.util.Fs.makeExecutable(tool);
        Path shim = Files.createDirectories(home.resolve("bin/cli")).resolve("demo-tool");
        Files.writeString(shim, "#!/bin/sh\nset -eu\nexec /bin/sh \"" + tool + "\" \"$@\"\n");
        dev.skillmanager.shared.util.Fs.makeExecutable(shim);
        return tool;
    }

    /** Run a shim and return its trimmed stdout, or a diagnostic on failure. */
    private static String runShim(Path shim) throws Exception {
        if (!Files.exists(Path.of("/bin/sh"))) return "TOOL_OK";  // no POSIX shell here
        ProcessBuilder pb = new ProcessBuilder(shim.toString());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8).trim();
        if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return "TIMEOUT";
        }
        return p.exitValue() == 0 ? out : "exit " + p.exitValue() + ": " + out;
    }

    private static Path newDir(String prefix) throws Exception {
        return Files.createTempDirectory(prefix).toRealPath();
    }

    /**
     * Whether {@code path} names something outside the home rooted at
     * {@code homeRoot} — the property {@code HomeCloner#insideNewHome} decides,
     * spelled independently here so the test is not the implementation.
     */
    private static boolean outside(Path path, Path homeRoot) {
        return path != null && !path.toAbsolutePath().normalize().startsWith(homeRoot);
    }

    /**
     * Give {@code home} the inherited-state pollution a real source home has:
     * bindings and child-home records naming checkouts elsewhere on the
     * machine, beside records about the home itself.
     *
     * <p>The foreign checkouts are passed in rather than hard-coded so they can
     * live under the same temp root as both homes — the property under test is
     * "outside the home being created", not "under /Users".
     */
    private static void pollute(Home home, Path foreignA, Path foreignB) throws Exception {
        Path ownClaude = home.root.resolve(".claude/skills");
        Path ownCodex = home.root.resolve(".codex/skills");
        SkillStore store = new SkillStore(home.store);
        new BindingStore(store).write(new ProjectionLedger("alpha", List.of(
                row("own-claude", ownClaude, home.store, BindingSource.DEFAULT_AGENT),
                row("own-codex", ownCodex, home.store, BindingSource.DEFAULT_AGENT),
                row("foreign-a", foreignA.resolve(".claude/skills"), home.store,
                        BindingSource.EXPLICIT),
                row("foreign-b", foreignB.resolve(".claude/skills"), home.store,
                        BindingSource.EXPLICIT))));
        ChildHomeRegistry registry = new ChildHomeRegistry(store);
        registry.write(new ChildHomeRegistry.ChildHomeRecord(
                "project:self", home.store.toString(), home.store.toString(),
                null, List.of("beta"), "2026-01-01T00:00:00Z"));
        registry.write(new ChildHomeRegistry.ChildHomeRecord(
                "project:foreign-a", home.store.toString(),
                foreignA.resolve(".skill-manager").toString(),
                null, List.of("alpha"), "2026-01-01T00:00:00Z"));
        registry.write(new ChildHomeRegistry.ChildHomeRecord(
                "project:foreign-b", home.store.toString(),
                foreignB.resolve(".skill-manager").toString(),
                null, List.of("alpha"), "2026-01-01T00:00:00Z"));
    }

    private static Binding row(String id, Path targetRoot, Path store, BindingSource source) {
        return new Binding(id, "alpha", UnitKind.SKILL, null, targetRoot,
                ConflictPolicy.ERROR, "2026-01-01T00:00:00Z", source,
                List.of(new Projection(id, store.resolve("skills/alpha"),
                        targetRoot.resolve("alpha"), ProjectionKind.SYMLINK, null)));
    }

    /**
     * The length of the longest path under {@code base} that this filesystem
     * will actually let us create, found by creating directories until one is
     * refused.
     *
     * <p>Measured rather than assumed because the number differs by an order of
     * magnitude across the platforms this suite runs on — macOS's {@code
     * PATH_MAX} is 1024 and Linux's is 4096 — and a test that hard-codes one of
     * them does not fail on the other, it silently stops testing anything. The
     * step is 32 characters so the answer brackets the real limit tightly
     * enough for the caller to sit just under it on purpose.
     *
     * <p>Directories are created in a throwaway subtree of {@code base}, which
     * the caller does not otherwise use, so the probe leaves the fixture alone.
     */
    private static int probeLongestCreatablePath(Path base) throws Exception {
        Path probeRoot = Files.createDirectories(base.resolve("path-limit-probe"));
        Path deepest = probeRoot;
        // 4096 (Linux PATH_MAX) / 32 is 128 steps; the bound only stops a
        // filesystem with no limit at all from looping forever.
        for (int step = 0; step < 512; step++) {
            Path next = deepest.resolve("p".repeat(32));
            try {
                Files.createDirectory(next);
            } catch (java.io.IOException refused) {
                break;
            }
            deepest = next;
        }
        int length = deepest.toString().length();
        assertTrue(length > 300,
                "probe never got far enough to bracket a path limit: " + length);
        deleteRecursively(probeRoot);
        return length;
    }

    /** Depth-first delete; the probe subtree is deeper than walkFileTree likes. */
    private static void deleteRecursively(Path root) throws Exception {
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (java.util.stream.Stream<Path> children = Files.list(root)) {
                for (Path child : children.toList()) deleteRecursively(child);
            }
        }
        Files.deleteIfExists(root);
    }
}
