package dev.skillmanager.wta;

import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-43 (#541): every wta outcome reaches the agent intact -- the step-2 review's client
 * findings C6, C7 and C8, each as a regression test that fails on 9db5bbe4.
 *
 * <ul>
 *   <li>C6: a protocol failure (timeout, crash, non-JSON, no wta) is exit 21 with a named
 *       case; {@link WtaEffects#exitCode} never returns 0 for a failed RunWta; a document with
 *       an unknown case id keeps every known case and its remedy and names the unknown one.</li>
 *   <li>C7: no {@code user.dir} fallback; a timeout kills the whole process tree.</li>
 *   <li>C8: {@link WtaRefusalLint} catches messages in variables, text blocks, factories,
 *       {@code System.err} and picocli's ParameterException, and a WtaCase reference exempts
 *       only its own literal.</li>
 * </ul>
 */
public final class WtaFaithfulTest {

    public static int run() throws Exception {
        return Tests.suite("WtaFaithfulTest")

                // ------------------------------------------------------------------ C6

                .test("C6: a wta that prints no JSON (exit 0) is exit 21 with a named case, not 0", () ->
                        protocolFailure("not json", 0, "SKM-WTA-NOT-JSON"))

                .test("C6: a wta that crashes (exit 1, nothing on stdout) is exit 21 with a named case", () ->
                        protocolFailure("", 1, "SKM-WTA-CRASHED"))

                .test("C6: a traceback on stdout with exit 1 is a crash, still exit 21", () ->
                        protocolFailure("Traceback (most recent call last):", 1, "SKM-WTA-CRASHED"))

                .test("C6: a document that contradicts the catalog is exit 21 with a named case", () ->
                        protocolFailure(WtaFixtures.doc("remove", WtaCase.WORK_STASH)
                                .replace("\"exit_code\":20", "\"exit_code\":0"), 0, "SKM-WTA-DISAGREES"))

                .test("C6: no wta for the home is exit 21 with a named case, not 0", () -> {
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    try (TestHarness h = TestHarness.create()) {
                        System.setProperty(WtaClient.PROP_WTA, "/no/such/wta");
                        List<EffectReceipt> rs = h.runAll(List.of(new SkillEffect.RunWta(List.of("list"))));
                        assertEquals(EffectStatus.FAILED, rs.get(0).status(), "failed");
                        assertEquals(21, WtaEffects.exitCode(rs), "exit 21, never 0");
                        assertEquals(21, haltCode(rs.get(0)), "HaltWithExitCode 21");
                        assertContains(rs.get(0).errorMessage(), "SKM-WTA-UNAVAILABLE", "named case");
                        assertContains(rs.get(0).errorMessage(), "/no/such/wta", "the reason");
                    } finally {
                        restore(prior);
                    }
                })

                .test("C6: a handler that fails on an ok outcome is exit 21, not 0", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try (TestHarness h = TestHarness.create()) {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("prune", WtaCase.PRUNE_SIBLING_KEPT), 0);
                        WtaClient client = WtaClient.locate(n -> WtaClient.ENV_WTA.equals(n) ? fake.toString() : null,
                                h.store().root(), null, null);
                        WtaCaseHandlers handlers = WtaCaseHandlers.defaultHandlers().with(WtaCase.PRUNE_SIBLING_KEPT,
                                (f, r, ctx) -> { throw new java.io.IOException("disk full"); });
                        EffectReceipt r = WtaEffects.run(new SkillEffect.RunWta(List.of("prune")), List.of("prune"),
                                client, handlers, h.context());
                        assertEquals(EffectStatus.FAILED, r.status(), "failed");
                        assertEquals(21, WtaEffects.exitCode(List.of(r)), "exit 21, never 0");
                        assertEquals(21, haltCode(r), "HaltWithExitCode 21");
                        assertContains(r.errorMessage(), "disk full", "the reason");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C6: an unknown case id keeps every known case and its remedy, and names the unknown", () -> {
                    String known = WtaFixtures.doc("remove", WtaCase.WORK_STASH);
                    String withUnknown = known.replace("\"cases\":[", "\"cases\":[{\"id\":\"WTA-FROM-A-NEWER-WTA\","
                            + "\"class\":\"refusal\",\"severity\":\"data-loss\",\"title\":\"a newer refusal\","
                            + "\"subject\":\"/scratch/newer\",\"detail\":\"newer evidence\","
                            + "\"remedy\":\"run the newer remedy\"},");
                    WtaResult r = WtaResult.decode(withUnknown, 20);
                    assertEquals(List.of(WtaCase.WORK_STASH), r.wtaCases(), "the known case is kept");
                    assertEquals(WtaCase.WORK_STASH.remedy(), r.cases().get(0).remedy(), "with its remedy");
                    assertEquals(20, r.exitCode(), "the document's exit code");
                    assertFalse(r.ok(), "not ok");
                    String all = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(r.toJson());
                    assertContains(all, "WTA-FROM-A-NEWER-WTA", "the unknown id is named in --json");
                    assertContains(all, "run the newer remedy", "with wta's remedy for it");
                    assertContains(WtaCaseRendering.headline(r), "WTA-FROM-A-NEWER-WTA", "and in the headline");

                    EffectReceipt rc = WtaEffects.receipt(new SkillEffect.RunWta(List.of("remove")), r);
                    assertEquals(EffectStatus.FAILED, rc.status(), "failed");
                    assertEquals(List.of(WtaCase.WORK_STASH), rc.wtaCases(), "the known case reaches the receipt");
                    assertEquals(20, WtaEffects.exitCode(List.of(rc)), "exit 20 (a refusal)");
                    assertContains(rc.errorMessage(), "WTA-FROM-A-NEWER-WTA", "the receipt names the unknown");
                    assertContains(rc.errorMessage(), "run the newer remedy", "and its remedy");
                })

                .test("C6: an ok document with an unknown case is not ok: exit 21, the unknown named", () -> {
                    String withUnknown = WtaFixtures.doc("prune", WtaCase.PRUNE_SIBLING_KEPT).replace("\"cases\":[",
                            "\"cases\":[{\"id\":\"WTA-NEWER-WARNING\",\"class\":\"warning\",\"severity\":\"confusing\","
                                    + "\"title\":\"t\",\"subject\":\"s\",\"detail\":\"d\",\"remedy\":\"newer remedy\"},");
                    WtaResult r = WtaResult.decode(withUnknown, 0);
                    assertEquals(List.of(WtaCase.PRUNE_SIBLING_KEPT), r.wtaCases(), "known kept");
                    assertFalse(r.ok(), "an unread case is never a clean ok");
                    EffectReceipt rc = WtaEffects.receipt(new SkillEffect.RunWta(List.of("prune")), r);
                    assertEquals(EffectStatus.FAILED, rc.status(), "failed");
                    assertEquals(21, WtaEffects.exitCode(List.of(rc)), "exit 21");
                    assertContains(rc.errorMessage(), "WTA-NEWER-WARNING", "named");
                })

                .test("C6: the unknown case reaches the agent through the real client too", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try {
                        String bad = "{\"wta\":1,\"verb\":\"remove\",\"outcome\":\"refused\",\"exit_code\":20,"
                                + "\"cases\":[{\"id\":\"WTA-NO-SUCH-CASE\",\"class\":\"refusal\",\"severity\":\"data-loss\","
                                + "\"title\":\"t\",\"subject\":\"\",\"detail\":\"\",\"remedy\":\"r\"}],\"result\":{}}";
                        Path fake = WtaFixtures.fakeWta(dir, bad, 20);
                        WtaResult r = WtaClient.locate(n -> WtaClient.ENV_WTA.equals(n) ? fake.toString() : null,
                                dir, null, null).run("remove");
                        assertEquals(20, r.exitCode(), "20");
                        assertContains(WtaCaseRendering.headline(r), "WTA-NO-SUCH-CASE", "named");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ C7

                .test("C7: a timeout kills wta's whole process tree, and is exit 21 with a named case", () -> {
                    Path dir = WtaFixtures.tmp("wta-tree-");
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    try (TestHarness h = TestHarness.create()) {
                        Path script = dir.resolve("wta");
                        Files.writeString(script, """
                                #!/bin/sh
                                d="$(cd "$(dirname "$0")" && pwd)"
                                sleep 60 &
                                echo $! > "$d/child.pid"
                                wait
                                """);
                        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
                        WtaClient client = WtaClient.locate(n -> WtaClient.ENV_WTA.equals(n) ? script.toString() : null,
                                h.store().root(), null, null).withTimeout(Duration.ofMillis(1500));
                        EffectReceipt r = WtaEffects.run(new SkillEffect.RunWta(List.of("list")), List.of("list"),
                                client, WtaCaseHandlers.defaultHandlers(), h.context());
                        assertEquals(EffectStatus.FAILED, r.status(), "failed");
                        assertEquals(21, WtaEffects.exitCode(List.of(r)), "exit 21, never 0");
                        assertContains(r.errorMessage(), "SKM-WTA-TIMEOUT", "named case");
                        long pid = Long.parseLong(Files.readString(dir.resolve("child.pid")).strip());
                        boolean alive = true;
                        for (int i = 0; i < 40 && alive; i++) {
                            alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
                            if (alive) Thread.sleep(50);
                        }
                        if (alive) ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
                        assertFalse(alive, "wta's child " + pid + " outlived the timeout");
                    } finally {
                        restore(prior);
                        WtaFixtures.delete(dir);
                    }
                })

                .test("C7: the working directory is never a probe, even a skill-manager checkout", () -> {
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    if (System.getenv(WtaClient.ENV_INSTALL_DIR) != null || System.getenv(WtaClient.ENV_WTA) != null) {
                        System.out.println("    (skipped: the environment names a wta; this checks the fallback only)");
                        return;
                    }
                    Path userDir = Path.of(System.getProperty("user.dir"));
                    assertTrue(Files.isRegularFile(userDir.resolve("SkillManager.java"))
                            && Files.isRegularFile(userDir.resolve("wta/pyproject.toml")),
                            "RunTests runs from a skill-manager checkout: " + userDir);
                    try (TestHarness h = TestHarness.create()) {
                        System.clearProperty(WtaClient.PROP_WTA);
                        try {
                            WtaClient c = WtaClient.forStore(h.store());
                            throw new AssertionError("ran the working directory's wta: " + c.describedAs());
                        } catch (WtaUnavailableException e) {
                            assertFalse(e.getMessage().contains("not a skill-manager source checkout"),
                                    "the working directory is not even probed: " + e.getMessage());
                            assertContains(e.getMessage(), WtaClient.ENV_INSTALL_DIR, "names the launcher's variable");
                        }
                    } finally {
                        restore(prior);
                    }
                })

                // ------------------------------------------------------------------ C8

                .test("C8: the lint catches variables, text blocks, factories, System.err, ParameterException", () -> {
                    Path root = WtaFixtures.tmp("wta-lint-");
                    try {
                        Files.createDirectories(root.resolve("src"));
                        Files.writeString(root.resolve("src/Migrated.java"), """
                                class Migrated {
                                    static final String BUSY = "the store is busy, come back later";
                                    void a() throws Exception {
                                        String msg = "checkout has unpushed work";
                                        throw new IOException(msg);
                                    }
                                    void b() throws Exception {
                                        throw new IOException(\"""
                                                a text block refusal;
                                                with a semicolon { and a brace
                                                \""");
                                    }
                                    static IOException refusal(String why) {
                                        return new IOException("refused: " + why);
                                    }
                                    void c() throws Exception { throw refusal("factory-built words"); }
                                    void d() { System.err.println("printed straight to stderr"); }
                                    void e(CommandLine.Model.CommandSpec spec) {
                                        throw new CommandLine.ParameterException(spec.commandLine(), "picocli parameter refusal");
                                    }
                                    void f() throws Exception { throw new IOException(BUSY); }
                                }
                                """);
                        List<WtaRefusalLint.Violation> v = WtaRefusalLint.check(root, List.of("src/Migrated.java"), Set.of());
                        String all = v.toString();
                        for (String want : List.of("checkout has unpushed work", "a text block refusal",
                                "refused: ", "factory-built words", "printed straight to stderr",
                                "picocli parameter refusal", "the store is busy, come back later")) {
                            assertContains(all, want, "caught: " + want);
                        }
                    } finally { WtaFixtures.delete(root); }
                })

                .test("C8: a WtaCase reference exempts only its own literal", () -> {
                    Path root = WtaFixtures.tmp("wta-lint-");
                    try {
                        Files.createDirectories(root.resolve("src"));
                        Files.writeString(root.resolve("src/Migrated.java"), """
                                class Migrated {
                                    void a(SkillEffect e) {
                                        EffectReceipt.failedAndHalt(e, WtaCase.WORK_STASH.id() + " refused",
                                                "an unrelated free-text refusal");
                                    }
                                    void b() { Log.error("%s: %s", WtaCase.WORK_STASH.id(), "a second free-text refusal"); }
                                    void c() { throw new IllegalStateException(WtaCase.WORK_STASH.id() + " refused"); }
                                    void d() { Log.error("WTA-WORK-STASH: the stash holds entries"); }
                                }
                                """);
                        List<WtaRefusalLint.Violation> v = WtaRefusalLint.check(root, List.of("src/Migrated.java"), Set.of());
                        String all = v.toString();
                        assertContains(all, "an unrelated free-text refusal", "a sibling argument is not exempt");
                        assertContains(all, "a second free-text refusal", "a separate argument is not exempt");
                        assertFalse(all.contains("\" refused\""), "the literal joined to the case is exempt: " + all);
                        assertFalse(all.contains("the stash holds entries"), "a literal naming a catalog id is exempt");
                        assertEquals(2, v.size(), all);
                    } finally { WtaFixtures.delete(root); }
                })

                .runAll();
    }

    /** Run RunWta against a fake answering {@code stdout}/{@code exit}; expect exit 21 and {@code caseId}. */
    private static void protocolFailure(String stdout, int exit, String caseId) throws Exception {
        Path dir = WtaFixtures.tmp("wta-fake-");
        String prior = System.getProperty(WtaClient.PROP_WTA);
        try (TestHarness h = TestHarness.create()) {
            Path fake = WtaFixtures.fakeWta(dir, stdout, exit);
            System.setProperty(WtaClient.PROP_WTA, fake.toString());
            List<EffectReceipt> rs = h.runAll(List.of(new SkillEffect.RunWta(List.of("remove", "--checkout", "/x")),
                    new SkillEffect.LoadOutstandingErrors()));
            EffectReceipt r = rs.get(0);
            assertEquals(EffectStatus.FAILED, r.status(), "failed");
            assertTrue(r.wtaCases().isEmpty(), "no catalog case invented");
            assertEquals(EffectStatus.SKIPPED, rs.get(1).status(), "the program halted");
            assertEquals(21, WtaEffects.exitCode(rs), "exit 21, never 0");
            assertEquals(21, haltCode(r), "HaltWithExitCode 21 on the receipt");
            assertContains(r.errorMessage(), caseId, "the receipt names " + caseId);
            assertContains(r.errorMessage(), "remedy:", "and says what to do");
        } finally {
            restore(prior);
            WtaFixtures.delete(dir);
        }
    }

    private static int haltCode(EffectReceipt r) {
        return r.facts().stream().filter(f -> f instanceof ContextFact.HaltWithExitCode)
                .mapToInt(f -> ((ContextFact.HaltWithExitCode) f).code()).findFirst().orElse(0);
    }

    private static void restore(String prior) {
        if (prior == null) System.clearProperty(WtaClient.PROP_WTA);
        else System.setProperty(WtaClient.PROP_WTA, prior);
    }
}
