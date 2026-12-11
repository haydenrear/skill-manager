package dev.skillmanager.effects;

import dev.skillmanager._lib.fixtures.DepSpec;
import dev.skillmanager._lib.fixtures.UnitFixtures;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.resolve.Resolver;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitRepo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-23 (#508), review #483-3: a sync of a subpath unit whose git half FAILED
 * (not a conflict) went on to {@code UnitRepo.mirrorOut}, copying the checkout
 * over the unit directory. When the failure was a stash that would not pop
 * back, the operator's edits were then only in a stash inside
 * {@code cache/unit-repos}. The sync now stops before mirroring and says the
 * edits are still in the unit directory.
 *
 * <p>The double stash-pop failure cannot be arranged with real git on demand,
 * so the git half is replaced by one that does what that failure leaves: the
 * edits stashed away, the checkout clean, a {@code SyncGitFailed} receipt.
 */
public final class SubpathSyncStrandedWorkTest {

    private static final String UNIT = "stranded";
    private static final String SUBPATH = "skills/group/" + UNIT;

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("SubpathSyncStrandedWorkTest");

        suite.test("#483-3: a failed sync copies nothing over the unit directory, and says where the edits are", () -> {
            Path bare = repository();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + bare + "#:" + SUBPATH);
                Path unitDir = h.store().skillDir(UNIT);
                Files.writeString(unitDir.resolve("work.md"), "an afternoon of edits\n");
                SkillEffect.SyncGit e = new SkillEffect.SyncGit(UNIT, UnitKind.SKILL,
                        InstalledUnit.InstallSource.GIT, true, true);

                EffectReceipt r = SubpathSync.run(e, new EffectContext(h.store(), null), rec, unitDir, repo -> {
                    // What SyncGitPin.moveTo leaves when the pop fails twice.
                    try {
                        git(repo, "stash", "push", "--include-untracked", "-q", "-m", "skill-manager-pin");
                    } catch (Exception ex) {
                        throw new java.io.IOException(ex);
                    }
                    String reason = "local edits conflict with pin abc1234 in 1 file(s) [work.md]; left at "
                            + "def5678 — the edits are at stash@{0}";
                    return EffectReceipt.partial(e, reason, new ContextFact.SyncGitFailed(UNIT, reason));
                });

                assertEquals("an afternoon of edits\n", Files.readString(unitDir.resolve("work.md")),
                        "the edits are still in the unit directory");
                String why = r.facts().stream().filter(f -> f instanceof ContextFact.SyncGitFailed)
                        .map(f -> ((ContextFact.SyncGitFailed) f).reason()).findFirst().orElse("");
                assertEquals(EffectStatus.PARTIAL, r.status(), "a failure: " + r);
                assertContains(why, "nothing was copied over the unit directory", "says so: " + why);
                assertContains(why, unitDir.toString(), "and where the edits are");
                Path checkout = UnitRepo.of(h.store(), rec).orElseThrow().root();
                assertContains(why, checkout.toString(), "and the stash that also holds them");
            }
        });

        suite.test("MRC-22-DF-04: a refused sync (extra local changes, no --merge) copies nothing over the unit directory", () -> {
            Path bare = repository();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + bare + "#:" + SUBPATH);
                Path unitDir = h.store().skillDir(UNIT);
                Files.writeString(unitDir.resolve("work.md"), "an afternoon of edits\n");
                Files.writeString(unitDir.resolve("SKILL.md"),
                        Files.readString(unitDir.resolve("SKILL.md")) + "\nan edited line\n");
                String skillMd = Files.readString(unitDir.resolve("SKILL.md"));
                SkillEffect.SyncGit e = new SkillEffect.SyncGit(UNIT, UnitKind.SKILL,
                        InstalledUnit.InstallSource.GIT, false, false);

                EffectReceipt r = SubpathSync.run(e, new EffectContext(h.store(), null), rec, unitDir, repo -> {
                    // The checkout does not hold the unit's edits when the git
                    // half refuses (here: its tree as committed). A copy back
                    // out would write that over the unit directory.
                    try {
                        git(repo, "checkout", "--", ".");
                        git(repo, "clean", "-fdq");
                    } catch (Exception ex) {
                        throw new java.io.IOException(ex);
                    }
                    return EffectReceipt.partial(e, "extra local changes — re-run with --merge",
                            new ContextFact.SyncGitRefused(UNIT, "origin", false, false, true));
                });

                assertEquals("an afternoon of edits\n", Files.readString(unitDir.resolve("work.md")),
                        "the new file survives");
                assertEquals(skillMd, Files.readString(unitDir.resolve("SKILL.md")), "the edited file survives");
                assertEquals(EffectStatus.PARTIAL, r.status(), "still a refusal: " + r);
                assertTrue(r.facts().stream().anyMatch(f -> f instanceof ContextFact.SyncGitRefused),
                        "the refusal (and its --merge remedy) is what the receipt reports: " + r.facts());
            }
        });

        suite.test("#483-3 COMPANION: a sync that succeeds still brings upstream into the unit directory", () -> {
            Path bare = repository();
            try (TestHarness h = TestHarness.create()) {
                InstalledUnit rec = install(h, "git+" + bare + "#:" + SUBPATH);
                Path unitDir = h.store().skillDir(UNIT);
                SkillEffect.SyncGit e = new SkillEffect.SyncGit(UNIT, UnitKind.SKILL,
                        InstalledUnit.InstallSource.GIT, true, true);
                EffectReceipt r = SubpathSync.run(e, new EffectContext(h.store(), null), rec, unitDir, repo -> {
                    Files.writeString(repo.resolve(SUBPATH).resolve("upstream.md"), "new\n");
                    return EffectReceipt.ok(e);
                });
                assertEquals(EffectStatus.OK, r.status(), "ok");
                assertTrue(Files.isRegularFile(unitDir.resolve("upstream.md")), "mirrored out");
                assertFalse(r.facts().stream().anyMatch(f -> f instanceof ContextFact.SyncGitFailed), "no failure");
            }
        });

        return suite.runAll();
    }

    /** A repository holding the unit two levels down, published to a bare remote. */
    private static Path repository() throws Exception {
        Path root = Files.createTempDirectory("subpath-stranded-");
        Path work = root.resolve("work");
        UnitFixtures.scaffoldSkill(work.resolve("skills/group"), UNIT, DepSpec.empty());
        Path bare = root.resolve("work.git");
        git(root, "init", "-q", "--bare", "-b", "main", bare.toString());
        git(work, "init", "-q", "-b", "main");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "initial");
        git(work, "remote", "add", "origin", bare.toString());
        git(work, "push", "-q", "origin", "main");
        return bare;
    }

    private static InstalledUnit install(TestHarness h, String source) throws Exception {
        Resolver.ResolveOutcome outcome = new Resolver(h.store())
                .resolveAll(List.of(new Resolver.Coord(source, null)));
        assertEquals(List.of(), outcome.failures(), "resolves");
        ResolvedGraph graph = outcome.graph();
        String name = graph.resolved().get(0).name();
        try {
            new Executor(h.store(), null).runWithContext(new Program<>("subpath-stranded",
                    List.of(new SkillEffect.CommitUnitsToStore(graph),
                            new SkillEffect.RecordSourceProvenance(graph)),
                    receipts -> null), h.context());
        } finally {
            graph.cleanup();
        }
        return h.sourceOf(name).orElseThrow();
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> argv = new ArrayList<>(List.of("git", "-c", "user.name=test",
                "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false"));
        argv.addAll(List.of(args));
        Process p = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IllegalStateException("git " + String.join(" ", args) + ": " + out);
    }
}
