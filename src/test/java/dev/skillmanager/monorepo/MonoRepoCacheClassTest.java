package dev.skillmanager.monorepo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.CacheCommand;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheReshaper;
import dev.skillmanager.policy.CacheReshaper.Action;
import dev.skillmanager.policy.CacheReshaper.Outcome;
import dev.skillmanager.policy.CacheShape;
import dev.skillmanager.policy.CacheShapeRecord;
import dev.skillmanager.store.HomeCloner;
import dev.skillmanager.store.MonoRepoCustody;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.SkillStore;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-21 (#504): the {@code repos} cache class said one thing in the cache
 * commands and another in {@code repo show} (MAN-3), the clone's summary line
 * for it contradicted itself (MAN-9), and the remedy a link-held repository's
 * refusal prints changed nothing (MAN-5).
 */
public final class MonoRepoCacheClassTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REPO = "acme";
    private static final String SECOND = "zeta";

    public static int run() throws Exception {
        return Tests.suite("MonoRepoCacheClassTest")

                .test("MAN-3: a cloned home holding a worktree says repos shared in describe, report, the record and repo show", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.tmp.resolve("wt-def").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()));
                        SkillStore copy = new SkillStore(dest);
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(copy, REPO), "precondition: a worktree");

                        JsonNode shown = JSON.valueToTree(RepoCommand.describe(copy, REPO));
                        String byRepoShow = reposRow(shown.get("cache")).get("mode").asText();
                        assertEquals("shared", byRepoShow, "repo show: the repository's own resolution");

                        JsonNode described = reposRow(json(new CacheCommand.DescribeCmd(), copy));
                        assertEquals(byRepoShow, described.get("mode").asText(), "cache describe agrees");
                        assertEquals("monorepo", described.get("layer").asText(), "and says which layer decided");
                        assertEquals("shared", described.get("observed").asText(), "what the disk shows");
                        assertEquals("shared", described.get("applied").get("mode").asText(), "what was applied");
                        assertTrue(described.get("in_sync").asBoolean(), "and they are in sync");
                        assertEquals("worktree", described.get("repos").get(0).get("holding").asText(),
                                "the row names each repository's holding");

                        JsonNode reported = reposRow(json(new CacheCommand.ReportCmd(), copy));
                        assertEquals(byRepoShow, reported.get("mode").asText(), "cache report agrees");
                        assertEquals("shared", reported.get("applied").get("mode").asText(), "in its applied column too");

                        assertEquals(Mode.SHARED, CacheShapeRecord.read(copy).get(CacheClass.REPOS).mode(),
                                "cache/applied-shape.json records the shape the clone made (what skt status prints)");
                        String human = text(new CacheCommand.DescribeCmd(), copy);
                        assertContains(human, "acme: held as worktree (shared)", "the human form says it per repository");
                        assertFalse(human.lines().anyMatch(l -> l.startsWith("repos") && l.contains("private")),
                                "and no line says repos private: " + human);
                    }
                })

                .test("MAN-3: link, private and the root's primary clone each read the same in every surface", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        JsonNode root = reposRow(json(new CacheCommand.DescribeCmd(), f.root));
                        assertEquals("primary", root.get("repos").get(0).get("holding").asText(), "the root holds the primary");
                        assertEquals(root.get("mode").asText(), root.get("observed").asText(),
                                "the primary clone is what the mode means in the home that holds it");
                        assertTrue(root.get("in_sync").asBoolean(), "in sync");

                        for (Mode mode : List.of(Mode.LINK, Mode.PRIVATE)) {
                            Path dest = f.tmp.resolve("c-" + mode.wire()).resolve(".skill-manager");
                            quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()
                                    .creation(choice(null, Map.of(CacheClass.REPOS, mode)))));
                            SkillStore copy = new SkillStore(dest);
                            JsonNode row = reposRow(json(new CacheCommand.DescribeCmd(), copy));
                            assertEquals(mode.wire(), row.get("mode").asText(), mode.wire() + ": described");
                            assertEquals(mode.wire(), row.get("observed").asText(), mode.wire() + ": observed");
                            assertEquals(mode.wire(), row.get("applied").get("mode").asText(), mode.wire() + ": applied");
                            assertEquals(mode.wire(), reposRow(JSON.valueToTree(RepoCommand.describe(copy, REPO))
                                    .get("cache")).get("mode").asText(), mode.wire() + ": repo show");
                            assertTrue(row.get("in_sync").asBoolean(), mode.wire() + ": in sync");
                        }
                    }
                })

                .test("MAN-9: the clone's repos line is one statement, and a creation source is named once", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        HomeCloner.Report plain = quiet(() -> HomeCloner.cloneHome(f.root.root(),
                                f.tmp.resolve("wt-def").resolve(".skill-manager"), HomeCloner.Options.defaults()));
                        HomeCloner.ClassShape shape = plain.shapeOf(CacheClass.REPOS);
                        assertEquals(Mode.SHARED, shape.mode(), "default: the mode each repository was given");
                        assertEquals(CacheShape.CloneShape.PROVISIONED, shape.shape(), "one checkout per mono-repo");
                        assertContains(shape.note(), "acme: worktree (shared)", "and the per-repository line agrees with it");

                        Path cheapDest = f.tmp.resolve("c-link").resolve(".skill-manager");
                        HomeCloner.Report cheap = quiet(() -> HomeCloner.cloneHome(f.root.root(), cheapDest,
                                HomeCloner.Options.defaults().creation(choice("cheap", Map.of()))));
                        HomeCloner.ClassShape linked = cheap.shapeOf(CacheClass.REPOS);
                        assertEquals(Mode.LINK, linked.mode(), "cheap: link");
                        assertEquals(CacheShape.CloneShape.LINKED, linked.shape(), "reported as linked");
                        assertContains(linked.note(), "acme: link (link)", "naming the repository");
                        assertFalse(linked.note().contains("nothing to link"),
                                "and not also 'nothing to link': " + linked.note());

                        String source = reposRow(json(new CacheCommand.DescribeCmd(), new SkillStore(cheapDest)))
                                .get("source").asText();
                        assertEquals(1, source.split("\\[cache\\.creation\\]", -1).length - 1,
                                "[cache.creation] is named once in: " + source);
                    }
                })

                .test("MAN-5: the remedy a link-held repository's refusal prints gives the home its own checkout", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path dest = f.tmp.resolve("c-link").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest,
                                HomeCloner.Options.defaults().creation(choice("cheap", Map.of()))));
                        SkillStore child = new SkillStore(dest);
                        String refusal = MonoRepos.writeRefusal(child, REPO, "repo build").orElseThrow();
                        assertContains(refusal, "skill-manager cache set repos shared --home " + dest, "the first command");
                        assertContains(refusal, "skill-manager cache apply --home " + dest, "and the second, which moves it");
                        assertContains(Files.readString(primary.resolve(".git/skill-manager-linkers")), dest.toString(),
                                "precondition: the primary notes this home as a linker");

                        // Run what it prints.
                        assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", "shared"),
                                "cache set repos shared");
                        JsonNode pending = json(new CacheCommand.DescribeCmd(), child);
                        assertContains(pending.get("apply_needed").toString(), "repos", "describe: an apply is needed");
                        List<String> planned = stepLines(quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), true)));
                        assertEquals(Holding.LINK, MonoRepos.holding(child, REPO), "the dry run moved nothing");

                        CacheReshaper.Result applied = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        CacheReshaper.ClassResult repos = of(applied);
                        assertEquals(Outcome.APPLIED, repos.outcome(), "repos applied: " + repos.error());
                        assertEquals(List.of(Action.PROVISION_CHECKOUT),
                                repos.plan().steps().stream().map(CacheReshaper.Step::action).toList(), "one step");
                        assertEquals(planned, stepLines(applied), "the dry run listed the real run");

                        assertEquals(Holding.WORKTREE, MonoRepos.holding(child, REPO), "the home holds a git worktree now");
                        assertEquals(f.head, MonoRepoFixture.head(MonoRepos.homeCheckout(child, REPO)), "at the parent's commit");
                        assertTrue(MonoRepos.writeRefusal(child, REPO, "repo build").isEmpty(), "and may write it");
                        Path note = primary.resolve(".git/skill-manager-linkers");
                        assertFalse(Files.exists(note) && Files.readString(note).contains(dest.toString()),
                                "it is no longer noted as a linker of the primary");
                        assertEquals(List.of("acme/alpha", "acme/beta"), MonoRepos.memberRecords(child, REPO).stream()
                                .map(r -> r.name()).toList(), "its member records stand");
                        assertEquals(MonoRepos.homeCheckout(child, REPO).resolve("skills/alpha"),
                                child.unitDir("acme/alpha", dev.skillmanager.model.UnitKind.SKILL),
                                "and its members load from its own checkout");
                        JsonNode row = reposRow(json(new CacheCommand.DescribeCmd(), child));
                        assertEquals("shared", row.get("observed").asText(), "describe: shared");
                        assertEquals("shared", row.get("applied").get("mode").asText(), "recorded as applied");
                        assertTrue(row.get("in_sync").asBoolean(), "in sync");
                        assertEquals(List.of(), HomeCloner.verify(f.root.root(), dest, false).leaks(), "home verify is clean");
                        assertTrue(MonoRepoCustody.releaseRefusal(child, REPO).isEmpty(), "a clean worktree may be released");

                        CacheReshaper.Result again = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        assertFalse(again.plan().changes(), "a second apply has nothing to do");
                    }
                })

                .test("MAN-5: nothing at repos/<name> is replaced; the apply fails and the home still links", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.tmp.resolve("c-link").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest,
                                HomeCloner.Options.defaults().creation(choice("cheap", Map.of()))));
                        SkillStore child = new SkillStore(dest);
                        Path mine = MonoRepos.homeCheckout(child, REPO).resolve("notes.txt");
                        Files.createDirectories(mine.getParent());
                        Files.writeString(mine, "the operator's\n");
                        assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", "private"), "set");

                        CacheReshaper.Result result = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        assertEquals(Outcome.FAILED, of(result).outcome(), "the class failed");
                        assertContains(of(result).error(), "already holds something", "saying why");
                        assertEquals("the operator's\n", Files.readString(mine), "the file is untouched");
                        assertEquals(Holding.LINK, MonoRepos.holding(child, REPO), "and the home still links");
                        assertTrue(Files.isDirectory(MonoRepos.homeCheckout(f.root, REPO).resolve(".git")),
                                "the parent's checkout was never touched");
                    }
                })

                .test("MAN-5: a checkout that is not a link is never moved by cache apply; the note names the verbs", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.tmp.resolve("wt").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()));
                        SkillStore child = new SkillStore(dest);
                        assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", "private"), "set");
                        CacheReshaper.Result whole = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        assertEquals(Outcome.SKIPPED, of(whole).outcome(), "skipped in a whole-home apply");
                        assertContains(of(whole).plan().skipped(), "repo release acme", "naming the verbs that do it");
                        CacheReshaper.Result named = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults().only(Set.of(CacheClass.REPOS)), false));
                        assertEquals(Outcome.REFUSED, of(named).outcome(), "refused by name");
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(child, REPO), "the worktree stands");
                        JsonNode described = json(new CacheCommand.DescribeCmd(), child);
                        assertFalse(reposRow(described).get("in_sync").asBoolean(), "describe: not in sync, truthfully");
                        assertFalse(described.get("apply_needed").toString().contains("repos"),
                                "and it does not point at an apply that would do nothing");
                    }
                })

                .test("MAN2-7: a link whose parent home is gone: describe and apply give one answer", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path parentDest = f.tmp.resolve("p8").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), parentDest, HomeCloner.Options.defaults()));
                        Path dest = f.tmp.resolve("c8").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(parentDest, dest,
                                HomeCloner.Options.defaults().creation(choice("cheap", Map.of()))));
                        SkillStore child = new SkillStore(dest);
                        assertEquals(Holding.LINK, MonoRepos.holding(child, REPO), "precondition: the child links");
                        Files.move(f.tmp.resolve("p8"), f.tmp.resolve("p8-moved"));
                        for (String mode : new String[] {null, "shared", "private"}) {
                            if (mode != null) {
                                assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", mode),
                                        "cache set repos " + mode);
                            }
                            JsonNode described = json(new CacheCommand.DescribeCmd(), child);
                            boolean saysApply = described.get("apply_needed").toString().contains("repos");
                            CacheReshaper.Result applied = quiet(() -> CacheReshaper.apply(child,
                                    CacheReshaper.Options.defaults(), false));
                            boolean applyMoves = !of(applied).plan().steps().isEmpty();
                            assertEquals(applyMoves, saysApply, "repos " + mode + ": describe says apply is needed ("
                                    + saysApply + ") exactly when apply has a move to make (" + applyMoves + "); "
                                    + described.get("apply_needed"));
                            if (!saysApply && !reposRow(described).get("in_sync").asBoolean()) {
                                assertContains(reposRow(described).get("notes").toString(), "no parent home",
                                        "repos " + mode + ": describe says why it is not moved");
                            }
                        }
                    }
                })

                .test("MAN-6: a clone that fails verification is not left noted as a linker of the source's clone", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        // An undeclared link into a third home: the copy carries it and fails its verification.
                        SkillStore third = MonoRepoFixture.home(f.tmp.resolve("third").resolve(".skill-manager"));
                        Files.createDirectories(third.root().resolve("pm/uv"));
                        Files.writeString(third.root().resolve("pm/uv/marker"), "x\n");
                        Path pm = f.root.root().resolve("pm");
                        if (Files.isDirectory(pm, LinkOption.NOFOLLOW_LINKS)) {
                            try (var walk = Files.walk(pm)) {
                                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
                            }
                        }
                        Files.createSymbolicLink(pm, third.root().resolve("pm"));
                        Path dest = f.tmp.resolve("c-link").resolve(".skill-manager");
                        HomeCloner.Report report = quiet(() -> HomeCloner.cloneHome(f.root.root(), dest,
                                HomeCloner.Options.defaults().creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK)))));
                        assertFalse(report.clean(), "precondition: the clone failed its verification");
                        assertTrue(Files.isDirectory(dest), "the copy is left in place, as before");
                        Path note = primary.resolve(".git/skill-manager-linkers");
                        assertFalse(Files.exists(note) && Files.readString(note).contains(dest.toString()),
                                "the source's clone does not list the failed copy as a linker");
                        assertEquals(Holding.NONE, MonoRepos.holding(new SkillStore(dest), REPO),
                                "and the copy does not claim to read it");
                        assertTrue(MonoRepoCustody.releaseRefusal(f.root, REPO).isEmpty(),
                                "so the failed copy does not refuse the repository's removal from the source");
                        // R2 (review of #505): releasing the link deletes nothing of the copy's.
                        SkillStore failed = new SkillStore(dest);
                        assertEquals(MonoRepos.PLACE_RELEASED, MonoRepos.record(failed, REPO).orElseThrow().checkout(),
                                "R2: the copy keeps the repository's record, marked released");
                        assertEquals(List.of("acme/alpha", "acme/beta"), MonoRepos.memberRecords(failed, REPO).stream()
                                .map(r -> r.name()).toList(), "R2: and its member records");
                        assertTrue(Files.isDirectory(failed.installedDir().resolve(REPO)), "R2: installed/<repo> stands");
                        assertTrue(MonoRepos.checkout(failed, REPO).isEmpty(), "R2: a released record reads no checkout");
                        assertFalse(dev.skillmanager.policy.ReposShape.of(failed).stream().anyMatch(h -> h.repo().equals(REPO)),
                                "R2: and the repos class does not count it as held");
                        // F1 (second review of #505): the record and the report say what the copy holds.
                        CacheShapeRecord.Applied recorded = CacheShapeRecord.read(failed).get(CacheClass.REPOS);
                        assertEquals(Mode.NONE, recorded == null ? null : recorded.mode(),
                                "F1: applied-shape.json's repos row says none, not link");
                        JsonNode described = reposRow(json(new CacheCommand.DescribeCmd(), failed));
                        assertEquals("none", described.get("applied").get("mode").asText(), "F1: cache describe's applied column");
                        HomeCloner.ClassShape reported = report.shapeOf(CacheClass.REPOS);
                        assertFalse(reported.note().contains("acme: link"), "F1: the report does not say link: " + reported.note());
                        assertContains(reported.note(), "acme: none", "F1: it says none: " + reported.note());
                        assertContains(reported.note(), "released", "F1: and that the link was released: " + reported.note());
                        assertEquals(Mode.NONE, reported.mode(), "F1: the row's mode is none");
                        // The remedy the warning prints drops the records, by the operator's command.
                        MonoRepoCustody.Released released = MonoRepoCustody.release(failed, REPO);
                        assertEquals(Holding.NONE, released.held(), "R2: repo release sees nothing held");
                        assertTrue(MonoRepos.record(failed, REPO).isEmpty() && MonoRepos.memberRecords(failed, REPO).isEmpty(),
                                "R2: and repo release drops the records");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "R2: the source's clone is untouched");

                        // Only a LINK is released. A failed copy that was given a checkout keeps it,
                        // and its records: removing a checkout is `repo release`'s decision.
                        Path withWorktree = f.tmp.resolve("c-wt").resolve(".skill-manager");
                        HomeCloner.Report second = quiet(() -> HomeCloner.cloneHome(f.root.root(), withWorktree,
                                HomeCloner.Options.defaults()));
                        assertFalse(second.clean(), "precondition: this clone failed its verification too");
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(new SkillStore(withWorktree), REPO),
                                "a failed copy keeps the worktree it was given, and the record of it");
                        assertTrue(Files.isRegularFile(withWorktree.resolve("repos").resolve(REPO)
                                .resolve("skill-manager-repo.toml")), "the checkout is untouched");
                    }
                })

                // ---- review of #505 ----

                .test("R3: a clone whose repositories are held in different modes records repos as mixed, not one mode", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        f.install(f.root, "git+file://" + f.secondRepo("private"));
                        Path dest = f.tmp.resolve("wt-mixed").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()));
                        SkillStore copy = new SkillStore(dest);
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(copy, REPO), "precondition: acme shared");
                        assertEquals(Holding.CLONE, MonoRepos.holding(copy, SECOND), "precondition: zeta private");
                        CacheShapeRecord.Applied applied = CacheShapeRecord.read(copy).get(CacheClass.REPOS);
                        assertTrue(applied != null && applied.perRepository(),
                                "the record claims no single mode: " + (applied == null ? null : applied.mode()));
                        assertContains(Files.readString(dest.resolve(CacheShapeRecord.FILE)), "\"mode\" : \"mixed\"",
                                "applied-shape.json (what skt status prints) says mixed");
                        JsonNode row = reposRow(json(new CacheCommand.DescribeCmd(), copy));
                        assertEquals("mixed", row.get("applied").get("mode").asText(), "cache describe's applied column");
                        assertEquals("mixed", row.get("observed").asText(), "as the holdings are");
                    }
                })

                .test("R3: cache apply that leaves repositories in different modes records repos as mixed", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        f.install(f.root, "git+file://" + f.secondRepo("private"));
                        Path dest = f.tmp.resolve("c-link2").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()
                                .creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK)))));
                        SkillStore child = new SkillStore(dest);
                        // Each repository's manifest decides again: acme shared, zeta private.
                        CacheDescription.HomeFile file = CacheDescription.HomeFile.read(child);
                        new CacheDescription.HomeFile(file.creation().withClass(CacheClass.REPOS, null), file.own()).write(child);
                        CacheReshaper.Result result = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        assertEquals(Outcome.APPLIED, of(result).outcome(), "applied: " + of(result).error());
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(child, REPO), "acme: a worktree");
                        assertEquals(Holding.CLONE, MonoRepos.holding(child, SECOND), "zeta: a clone");
                        CacheShapeRecord.Applied applied = CacheShapeRecord.read(child).get(CacheClass.REPOS);
                        assertTrue(applied != null && applied.perRepository(),
                                "the record claims no single mode: " + (applied == null ? null : applied.mode()));
                    }
                })

                .test("R4: a second repository that cannot be given a checkout leaves every repository linking", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        f.install(f.root, "git+file://" + f.secondRepo(null));
                        Path dest = f.tmp.resolve("c-link2").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()
                                .creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK)))));
                        SkillStore child = new SkillStore(dest);
                        Path mine = MonoRepos.homeCheckout(child, SECOND).resolve("notes.txt");
                        Files.createDirectories(mine.getParent());
                        Files.writeString(mine, "the operator's\n");
                        assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", "shared"), "set");
                        CacheReshaper.Result result = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        assertEquals(Outcome.FAILED, of(result).outcome(), "the class failed");
                        assertContains(of(result).error(), "already holds something", "saying why");
                        assertEquals(Holding.LINK, MonoRepos.holding(child, REPO),
                                "acme, ahead of zeta, was not given a checkout: the home still links it");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(child, REPO)), "no repos/acme was made");
                        assertEquals(Holding.LINK, MonoRepos.holding(child, SECOND), "nor zeta");
                        assertEquals("the operator's\n", Files.readString(mine), "the file is untouched");
                    }
                })

                .test("R4: a failure after one repository was given its checkout says what is left per repository", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        f.install(f.root, "git+file://" + f.secondRepo(null));
                        Path dest = f.tmp.resolve("c-link2").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()
                                .creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK)))));
                        SkillStore child = new SkillStore(dest);
                        assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", "shared"), "set");
                        CacheReshaper.Result result;
                        setBeforeStep(step -> {
                            if (step.path().equals(MonoRepos.DIR + "/" + SECOND)) throw new IOException("injected");
                        });
                        try {
                            result = quiet(() -> CacheReshaper.apply(child, CacheReshaper.Options.defaults(), false));
                        } finally {
                            setBeforeStep(step -> { });
                        }
                        assertEquals(Outcome.FAILED, of(result).outcome(), "the class failed");
                        String error = of(result).error();
                        assertContains(error, "repos was applied in part", "and says it was applied in part: " + error);
                        assertContains(error, "acme (now worktree)", "naming the repository given a checkout");
                        assertContains(error, "zeta (link) still links", "and the one still linking");
                        assertFalse(error.contains("put back as it was"), "not claiming it was put back: " + error);
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(child, REPO), "acme keeps its worktree");
                        assertEquals(Holding.LINK, MonoRepos.holding(child, SECOND), "zeta still links");
                        CacheShapeRecord.Applied applied = CacheShapeRecord.read(child).get(CacheClass.REPOS);
                        assertTrue(applied != null && applied.perRepository(),
                                "the record is restated from the holdings: " + (applied == null ? null : applied.mode()));
                    }
                })

                .test("F2: a repository the parent no longer holds is refused before any repository moves", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        f.install(f.root, "git+file://" + f.secondRepo(null));
                        Path dest = f.tmp.resolve("c-link2").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()
                                .creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK)))));
                        SkillStore child = new SkillStore(dest);
                        assertEquals(0, run(new CacheCommand.SetCmd(), "--home", dest.toString(), "repos", "shared"), "set");
                        // The parent lets go of zeta's checkout; the child still links both.
                        dev.skillmanager.shared.util.Fs.deleteRecursive(MonoRepos.homeCheckout(f.root, SECOND));
                        CacheReshaper.Result result = quiet(() -> CacheReshaper.apply(child,
                                CacheReshaper.Options.defaults(), false));
                        assertEquals(Outcome.FAILED, of(result).outcome(), "the class failed");
                        assertContains(of(result).error(), SECOND, "naming zeta: " + of(result).error());
                        assertFalse(of(result).error().contains("applied in part"), "nothing moved: " + of(result).error());
                        assertEquals(Holding.LINK, MonoRepos.holding(child, REPO), "acme still links");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(child, REPO)), "no repos/acme was made");
                    }
                })

                .test("R5: the clone's repos row keeps its own note beside the per-repository lines", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        // The source records acme and holds no checkout of it.
                        dev.skillmanager.shared.util.Fs.deleteRecursive(MonoRepos.homeCheckout(f.root, REPO));
                        HomeCloner.Report report = quiet(() -> HomeCloner.cloneHome(f.root.root(),
                                f.tmp.resolve("c-none").resolve(".skill-manager"), HomeCloner.Options.defaults()
                                        .creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK)))));
                        HomeCloner.ClassShape shape = report.shapeOf(CacheClass.REPOS);
                        assertContains(shape.note(), "so there is nothing to link", "the row's own note: " + shape.note());
                        assertContains(shape.note(), "acme: none", "beside the per-repository line: " + shape.note());
                    }
                })

                .runAll();
    }

    // ------------------------------------------------------------- fixture

    private static final class Fixture implements AutoCloseable {
        final Path tmp;
        final Path bare;
        final String head;
        final TestHarness harness;
        final SkillStore root;

        private Fixture(Path tmp, Path bare, String head, TestHarness harness) {
            this.tmp = tmp;
            this.bare = bare;
            this.head = head;
            this.harness = harness;
            this.root = harness.store();
        }

        static Fixture create() throws IOException {
            Path tmp = Files.createTempDirectory("mono-cache-").toRealPath();
            Path work = MonoRepoFixture.commit(MonoRepoFixture.write(tmp.resolve("work"), REPO));
            Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
            TestHarness harness = TestHarness.createIn(tmp.resolve("root-home"));
            return new Fixture(tmp, bare, MonoRepoFixture.head(work), harness);
        }

        void install(SkillStore store, String source) throws Exception {
            MonoRepoInstaller.Outcome done = quiet(() -> MonoRepoInstaller.install(store, null, source, null,
                    new MonoRepoInstaller.Options(true, false, false, false, false, false)));
            assertEquals(0, done.exitCode(), "installed");
        }

        /** A second mono-repo, {@value #SECOND}, whose manifest says {@code repos = <mode>} (none when null). */
        Path secondRepo(String mode) throws IOException {
            Path work = MonoRepoFixture.write(tmp.resolve("work-" + SECOND), SECOND);
            if (mode != null) {
                Path manifest = work.resolve("skill-manager-repo.toml");
                Files.writeString(manifest, Files.readString(manifest) + "\n[cache]\nrepos = \"" + mode + "\"\n");
            }
            return MonoRepoFixture.bare(MonoRepoFixture.commit(work), tmp.resolve(SECOND + ".git"));
        }

        @Override public void close() { harness.close(); }
    }

    private static CacheDescription choice(String use, Map<CacheClass, Mode> classes) {
        return new CacheDescription(use, classes, Map.of(), List.of(), "test");
    }

    private static CacheReshaper.ClassResult of(CacheReshaper.Result result) {
        return result.classes().stream().filter(c -> c.plan().cls() == CacheClass.REPOS).findFirst().orElseThrow();
    }

    private static List<String> stepLines(CacheReshaper.Result result) {
        return of(result).plan().steps().stream().map(CacheReshaper.Step::line).toList();
    }

    private static JsonNode reposRow(JsonNode doc) {
        for (JsonNode row : doc.get("classes")) {
            if ("repos".equals(row.get("class").asText())) return row;
        }
        throw new AssertionError("no repos row in " + doc);
    }

    private static JsonNode json(Object command, SkillStore home) throws Exception {
        return JSON.readTree(text(command, home, "--json"));
    }

    private static String text(Object command, SkillStore home, String... more) throws Exception {
        String[] argv = new String[more.length + 2];
        argv[0] = "--home";
        argv[1] = home.root().toString();
        System.arraycopy(more, 0, argv, 2, more.length);
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            int rc = new CommandLine(command).execute(argv);
            System.out.flush();
            if (rc != 0) throw new AssertionError("exit " + rc + ": " + out.toString(StandardCharsets.UTF_8));
            return out.toString(StandardCharsets.UTF_8);
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }

    /** {@code CacheReshaper.beforeStep} is package-private test seam; reached by reflection from here. */
    private static void setBeforeStep(StepFailure hook) throws Exception {
        Class<?> type = Class.forName("dev.skillmanager.policy.CacheReshaper$StepHook");
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) return method.invoke(hook, args);
                    hook.before((CacheReshaper.Step) args[0]);
                    return null;
                });
        java.lang.reflect.Field field = CacheReshaper.class.getDeclaredField("beforeStep");
        field.setAccessible(true);
        field.set(null, proxy);
    }

    private interface StepFailure {
        void before(CacheReshaper.Step step) throws IOException;
    }

    private static int run(Object command, String... argv) throws Exception {
        return quiet(() -> new CommandLine(command).execute(argv));
    }

    private static <T> T quiet(Callable<T> body) throws Exception {
        PrintStream out = System.out;
        PrintStream err = System.err;
        try {
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            return body.call();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }
}
