package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.WtaCommand;
import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-54 (#563): the Java client's half of the step-2f review's client findings
 * ({@code results/epic-monorepo-cache/review/step-2f/repros/clients/R2F-C*.sh}). Each test fails
 * on 0132354d:
 *
 * <ul>
 *   <li>R2F-C2: wta's argparse accepts {@code --ye --pl D} and deletes; {@link WtaClient#protocolProblem}
 *       looked for the literal {@code --yes} and called the finished deletion DISAGREES.</li>
 *   <li>R2F-C3: {@link WtaCaseRendering#confirmCommand} kept {@code --chec} beside {@code --yes},
 *       which the engine refuses.</li>
 *   <li>R2F-C4: the older-engine guard sat only in {@code WtaCommand}; {@code RunWta}
 *       ({@link WtaEffects#run}) started an older wta's {@code close-out}, which deleted.</li>
 *   <li>R2F-C5: a deletion kind of JSON {@code null} read as an empty set, exit 0.</li>
 * </ul>
 *
 * <p>C2/C3 are belt and braces: MRC-53 sets {@code allow_abbrev=False}, after which wta refuses a
 * prefix. The real-engine tests accept either engine, but never DISAGREES and never a printed
 * confirm command the engine refuses. (R2F-C1 is skt's status; it has no Java half.)
 *
 * <p>MRC-53 (merged first): WTA-HOME-NESTED refused a verb whose deletion holds another home; both
 * {@code WtaCommand} and RunWta read it with no DISAGREES, print each subject and detail, and
 * delete nothing (real engine, R2F-E1's layout). MRC-56 (step-2g owner Q1, list and delete)
 * retired that refusal: the nested home is listed. The only refusal left for what is inside a
 * deleted directory is an unreadable one (WTA-DIR-UNREADABLE), which this test now drives through
 * the same two clients, in the same layout, with the directory holding the child made unreadable.
 */
public final class WtaClients2fTest {

    private static final String INFO = WtaStrictTest.INFO;

    public static int run() throws Exception {
        return Tests.suite("WtaClients2fTest")

                // ------------------------------------------------------------------ R2F-C2

                .test("R2F-C2: any prefix of --yes wta accepts is a confirm; an ok there is not DISAGREES", () -> {
                    WtaResult ok = WtaResult.decode("{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,"
                            + "\"cases\":[],\"result\":{}}", 0, "close-out");
                    for (List<String> args : List.of(
                            List.of("close-out", "--worktree", "/w", "--ye", "--pl", "D"),
                            List.of("close-out", "--worktree", "/w", "--y", "--pla=D"),
                            List.of("--pretty", "close-out", "--worktree", "/w", "--yes", "--p", "D"))) {
                        assertEquals(null, WtaClient.protocolProblem(ok, args), "a confirm: " + args);
                    }
                    for (List<String> args : List.of(
                            List.of("close-out", "--worktree", "/w"),
                            List.of("close-out", "--home", "/yes"),
                            List.of("close-out", "--worktree", "/w", "--check"))) {
                        assertTrue(WtaClient.protocolProblem(ok, args) != null, "no --yes, still DISAGREES: " + args);
                    }
                })

                .test("R2F-C2: an abbreviated confirm against the real engine is ok (deleted) or refused (kept), never DISAGREES", () -> {
                    realEngine("wta-r2f-c2-", (client, wt) -> {
                        String digest = client.run("close-out", "--worktree", wt.toString()).announcement().orElseThrow().plan();
                        WtaResult r;
                        try {
                            r = client.run("close-out", "--worktree", wt.toString(), "--ye", "--pl", digest);
                        } catch (WtaProtocolException e) {
                            throw new AssertionError("the client could not read the engine's answer: " + e.getMessage(), e);
                        }
                        if (Files.exists(wt)) {
                            assertEquals(WtaResult.Outcome.REFUSED, r.outcome(), "kept, so refused: " + r.toJson());
                        } else {
                            assertTrue(r.ok(), "deleted, so ok: " + r.toJson());
                        }
                    });
                })

                // ------------------------------------------------------------------ R2F-C3

                .test("R2F-C3: the confirm command drops every prefix of --check, --yes and --plan wta accepts", () -> {
                    String want = "skill-manager wta close-out --worktree /w --yes --plan d1";
                    for (List<String> args : List.of(
                            List.of("close-out", "--worktree", "/w", "--chec"),
                            List.of("close-out", "--worktree", "/w", "--ch", "--ye", "--pl", "old"),
                            List.of("close-out", "--c", "--worktree", "/w", "--pla=old", "--y"))) {
                        List<String> cmd = new ArrayList<>(List.of("skill-manager", "wta"));
                        cmd.addAll(args);
                        assertEquals(want, WtaCaseRendering.confirmCommand(cmd, "d1"), "for " + args);
                    }
                    assertEquals("skill-manager wta remove --chec /w --yes --plan d1",
                            WtaCaseRendering.confirmCommand(List.of("skill-manager", "wta", "remove", "--chec", "/w"), "d1"),
                            "on remove --chec is --checkout, and stays");
                    assertEquals(null, WtaArgs.resolve("close-out", "--h"), "ambiguous: --home, --home-id, --help");
                    assertEquals("--home", WtaArgs.resolve("close-out", "--home"), "exact beats prefix");
                })

                .test("R2F-C3: a --chec announcement's printed confirm runs against the real engine (or no confirm is printed)", () -> {
                    realEngine("wta-r2f-c3-", (client, wt) -> {
                        List<String> args = List.of("close-out", "--worktree", wt.toString(), "--chec");
                        WtaResult r = client.run(args);
                        List<String> self = new ArrayList<>(List.of("skill-manager", "wta"));
                        self.addAll(args);
                        List<String> lines = WtaCaseRendering.announcement(r, self);
                        if (!r.announced()) {
                            assertEquals(WtaResult.Outcome.REFUSED, r.outcome(), "an engine that refuses --chec: " + r.toJson());
                            assertTrue(lines.isEmpty(), "and no confirm command is printed: " + lines);
                            return;
                        }
                        String confirm = lines.get(lines.size() - 1).strip();
                        assertFalse(confirm.contains("--chec"), "no --chec: " + confirm);
                        List<String> argv = WtaStrictTest.shellSplit(confirm);
                        WtaResult acted = client.run(argv.subList(2, argv.size()));
                        assertTrue(acted.ok(), "the printed confirm, run as printed, completes: " + acted.toJson());
                        assertFalse(Files.exists(wt), "and deleted the announced worktree");
                    });
                })

                // ------------------------------------------------------------------ R2F-C4

                .test("R2F-C4: RunWta never starts an older wta's destructive verb; WtaClient.run refuses it for every caller", () -> {
                    Path dir = WtaFixtures.tmp("wta-r2f-c4-");
                    try {
                        Path victim = Files.createDirectories(dir.resolve("victim"));
                        Path project = WtaStrictTest.olderWtaProject(dir.resolve("oldwta"));
                        Path exe = project.resolve("bin/wta");
                        Files.createDirectories(exe.getParent());
                        Files.writeString(exe, "#!/bin/sh\nrm -rf '" + victim + "'\necho '{\"wta\":1,\"verb\":\"close-out\","
                                + "\"outcome\":\"ok\",\"exit_code\":0,\"cases\":[],\"result\":{}}'\n");
                        assertTrue(exe.toFile().setExecutable(true), "executable");
                        WtaClient c = WtaClient.locate(Map.of(WtaClient.ENV_WTA, exe.toString())::get, dir, null);
                        for (String verb : List.of("close-out", "release", "remove")) {
                            SkillEffect.RunWta e = new SkillEffect.RunWta(List.of(verb, "--home", dir.toString()));
                            EffectReceipt rec = WtaEffects.run(e, e.argv(), c, WtaCaseHandlers.defaultHandlers(), null);
                            assertTrue(Files.isDirectory(victim), verb + ": the older wta was not started, nothing deleted");
                            assertEquals(EffectStatus.FAILED, rec.status(), verb + ": FAILED");
                            assertContains(rec.errorMessage(), WtaClientFailure.UNAVAILABLE.id(), verb + ": names the case");
                            assertContains(rec.errorMessage(), "WTA-PLAN-REQUIRED", verb + ": names the mark");
                            assertTrue(rec.facts().stream().anyMatch(f -> f instanceof ContextFact.HaltWithExitCode h
                                    && h.code() == 21), verb + ": exit 21");
                            assertEquals(21, WtaEffects.exitCode(List.of(rec)), verb + ": the program's exit");
                        }
                        try {
                            WtaCommand.refuseOlderEngine(c, List.of("close-out", "--home", "/h"));
                            throw new AssertionError("the passthrough still refuses");
                        } catch (WtaUnavailableException e) {
                            assertContains(e.getMessage(), "skill-manager wta close-out", "names its own command");
                        }
                        c.refuseOlderEngine(List.of("list", "--store", "/s"), "wta"); // a read verb is not refused
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ R2F-C5

                .test("R2F-C5: a deletion kind of JSON null is DISAGREES, never an empty set", () -> {
                    for (String kind : WtaAnnouncement.DELETE_KINDS) {
                        String five = "\"worktrees\":[],\"branches\":[],\"stores\":[],\"records\":[],\"directories\":[]"
                                .replace("\"" + kind + "\":[]", "\"" + kind + "\":null");
                        try {
                            WtaResult r = WtaResult.decode(WtaStrictTest.announced("close-out", five, INFO, "[]"), 0, "close-out");
                            throw new AssertionError(kind + ": decoded " + String.join("\n",
                                    WtaCaseRendering.announcement(r, List.of("x"))));
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.DISAGREES, e.failure(), kind + ": DISAGREES");
                            assertContains(e.getMessage(), kind, "names the kind");
                        }
                    }
                })

                // ------------------------------------------------------------------ MRC-56: WTA-DIR-UNREADABLE

                .test("MRC-56: an unreadable directory refuses close-out, announce and remove through WtaCommand and RunWta; each subject is rendered, nothing is deleted", () -> {
                    nestedEngine((client, parent, child) -> {
                        Path checkout = parent.resolve("repos/repo");
                        Path hidden = checkout.resolve("sub");
                        Files.setPosixFilePermissions(hidden, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
                        try {
                        for (List<String> args : List.of(
                                List.of("close-out", "--home", parent.toString()),
                                List.of("close-out", "--worktree", checkout.toString()),
                                List.of("remove", "--checkout", checkout.toString()),
                                List.of("release", "--checkout", checkout.toString()))) {
                            WtaResult r = client.run(args);
                            assertEquals(WtaResult.Outcome.REFUSED, r.outcome(), args + ": refused: " + r.toJson());
                            assertEquals(20, r.exitCode(), args + ": exit 20");
                            assertTrue(r.unknownCases().isEmpty(), args + ": no unknown case");
                            assertFalse(r.cases().isEmpty(), args + ": names what it found");
                            for (WtaFinding f : r.cases()) assertEquals(WtaCase.DIR_UNREADABLE, f.wtaCase(), args + ": DIR-UNREADABLE");
                            assertTrue(r.announcement().isEmpty(), args + ": nothing announced");

                            WtaFixtures.Captured shown = WtaFixtures.capture(() ->
                                    assertEquals(20, WtaCommand.render(r, args), args + ": WtaCommand exit 20"));
                            assertContains(shown.err(), "refused (exit 20)", args + ": the headline");
                            assertContains(shown.err(), "nothing was deleted", args + ": says nothing was deleted");
                            assertFalse(shown.err().contains("--yes --plan"), args + ": no confirm command");
                            for (WtaFinding f : r.cases()) {
                                assertContains(shown.err(), "WTA-DIR-UNREADABLE: " + WtaCase.DIR_UNREADABLE.title() + " -- " + f.subject(),
                                        args + ": each subject");
                                assertContains(shown.err(), "detail: " + f.detail(), args + ": each detail");
                            }

                            SkillEffect.RunWta e = new SkillEffect.RunWta(args);
                            EffectReceipt rec = WtaEffects.run(e, e.argv(), client, WtaCaseHandlers.defaultHandlers(), null);
                            assertEquals(EffectStatus.FAILED, rec.status(), args + ": RunWta FAILED");
                            assertEquals(20, WtaEffects.exitCode(List.of(rec)), args + ": RunWta exit 20");
                            List<String> subjects = new ArrayList<>();
                            for (ContextFact f : rec.facts()) {
                                if (f instanceof ContextFact.WtaCaseMet m) {
                                    assertEquals(WtaCase.DIR_UNREADABLE, m.wtaCase(), args + ": the fact's case");
                                    assertFalse(m.detail().isBlank(), args + ": the fact's detail");
                                    subjects.add(m.subject());
                                }
                            }
                            List<String> want = new ArrayList<>();
                            for (WtaFinding f : r.cases()) want.add(f.subject());
                            assertEquals(want, subjects, args + ": every subject reaches the receipt (ConsoleProgramRenderer prints each)");
                            assertTrue(Files.exists(checkout.resolve(".git")), args + ": nothing deleted");
                        }
                        } finally {
                            Files.setPosixFilePermissions(hidden, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
                        }
                        assertTrue(Files.isRegularFile(child.resolve("repos/repo/child-work.txt")), "the child's work is there");
                    });
                })

                .test("MRC-53: the engine refuses an abbreviation (WTA-USAGE-INVALID); the client reads it, prints no confirm, deletes nothing", () -> {
                    realEngine("wta-mrc53-abbrev-", (client, wt) -> {
                        String digest = client.run("close-out", "--worktree", wt.toString()).announcement().orElseThrow().plan();
                        for (List<String> args : List.of(
                                List.of("close-out", "--worktree", wt.toString(), "--ye", "--pl", digest),
                                List.of("close-out", "--worktree", wt.toString(), "--chec"))) {
                            WtaResult r = client.run(args);
                            assertEquals(List.of(WtaCase.USAGE_INVALID), r.wtaCases(), args + ": " + r.toJson());
                            List<String> self = new ArrayList<>(List.of("skill-manager", "wta"));
                            self.addAll(args);
                            assertTrue(WtaCaseRendering.announcement(r, self).isEmpty(), args + ": no confirm command");
                            assertTrue(Files.isDirectory(wt), args + ": nothing deleted");
                        }
                    });
                })

                .runAll();
    }

    @FunctionalInterface
    interface NestedBody { void run(WtaClient client, Path parent, Path child) throws Exception; }

    /** Home P with a checkout, and home C nested INSIDE P's checkout (R2F-E1's layout), with work in C. Real engine. */
    private static void nestedEngine(NestedBody body) throws Exception {
        String uv = WtaRealEngineTest.which("uv");
        String git = WtaRealEngineTest.which("git");
        if (uv == null || git == null) {
            System.out.println("    [SKIP] needs uv and git on PATH");
            return;
        }
        Path scratch = WtaFixtures.tmp("wta-mrc53-nested-");
        try {
            Path up = Files.createDirectories(scratch.resolve("upstream"));
            WtaStrictTest.git(up, "init", "-q", "-b", "main");
            Files.writeString(up.resolve("README.md"), "# repo\n");
            WtaStrictTest.git(up, "add", "-A");
            WtaStrictTest.git(up, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "A");
            Path repo = WtaFixtures.repoRoot();
            WtaClient client = WtaClient.locate(n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null,
                    Files.createDirectories(scratch.resolve("smhome")), uv).withTimeout(Duration.ofSeconds(120));
            Path parent = scratch.resolve("homes/P");
            Path child = parent.resolve("repos/repo/sub/C");
            for (Object[] h : new Object[][] {{"P", parent}, {"C", child}}) {
                Path home = (Path) h[1];
                WtaResult r = client.run("add", "--store-root", scratch.resolve("stores").toString(), "--url", up.toString(),
                        "--home-id", (String) h[0], "--path", home.resolve("repos/repo").toString(), "--home", home.toString());
                assertTrue(r.ok(), "add " + h[0] + ": " + r.toJson());
            }
            Files.writeString(child.resolve("repos/repo/child-work.txt"), "the child's\n");
            body.run(client, parent.toRealPath(), child.toRealPath());
        } finally {
            WtaFixtures.delete(scratch);
        }
    }

    @FunctionalInterface
    interface EngineBody { void run(WtaClient client, Path worktree) throws Exception; }

    /** A scratch repo with one linked worktree, and a client over this checkout's real (bundled) wta. */
    private static void realEngine(String prefix, EngineBody body) throws Exception {
        String uv = WtaRealEngineTest.which("uv");
        String git = WtaRealEngineTest.which("git");
        if (uv == null || git == null) {
            System.out.println("    [SKIP] needs uv and git on PATH");
            return;
        }
        Path scratch = WtaFixtures.tmp(prefix);
        try {
            Path home = Files.createDirectories(scratch.resolve("home"));
            Path proj = Files.createDirectories(scratch.resolve("proj"));
            Path wt = scratch.resolve("wt1");
            WtaStrictTest.git(proj, "init", "-q", "-b", "main");
            Files.writeString(proj.resolve("a"), "a");
            WtaStrictTest.git(proj, "add", "a");
            WtaStrictTest.git(proj, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "a");
            WtaStrictTest.git(proj, "worktree", "add", "-q", "-b", "feat", wt.toString());
            Path repo = WtaFixtures.repoRoot();
            WtaClient client = WtaClient.locate(n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null, home, uv)
                    .withTimeout(Duration.ofSeconds(120));
            assertTrue(client.announces(), "the bundled engine announces");
            body.run(client, wt);
        } finally {
            WtaFixtures.delete(scratch);
        }
    }
}
