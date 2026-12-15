package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.effects.Continuation;
import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-50 (#555): the Java client's half of the step-2d client findings
 * ({@code results/epic-monorepo-cache/review/step-2d/repros/clients/}) and of the
 * announce-then-delete design ({@code results/epic-monorepo-cache/design/announce-then-delete.md}
 * §2.1, §7). Each step-2d test fails on 7721d887:
 *
 * <ul>
 *   <li>R2D-C4: the TIMEOUT remedy sent a skill-manager user to {@code skt wta <verb>}, the other
 *       client's command.</li>
 *   <li>R2D-C5: a slash-less {@code SKILL_MANAGER_WTA} was checked relative to the working
 *       directory but run from PATH: the file checked was not the file run.</li>
 *   <li>Lower-severity: a timeout of -1 said "did not finish within PT-1S".</li>
 *   <li>Announce: an {@code announced} answer (exit 0) is read, rendered with the deletion set,
 *       the warning, git's status lines as information and the exact confirm command, and ends a
 *       RunWta program at once with exit 0 -- it never prompts or waits.</li>
 * </ul>
 *
 * <p>The announcement is in MRC-49's keys ({@code wta/src/wta/plan.py}, {@code announcement}):
 * {@code plan} is the digest, the deletion set has {@code records} and {@code directories}, and
 * {@code information} is an object carrying its own "not a guarantee" note.
 */
public final class WtaAnnounceTest {

    static final String DIGEST = "7d3c0ffee0123456";
    static final String WARNING = "This will permanently delete everything listed below. Nothing is kept and nothing "
            + "can be restored. Any work you have not committed and pushed, or saved elsewhere, will be lost. wta does "
            + "not check this for you.";

    static final String NOTE = "For information only, not a guarantee: git's own `status --short` and `log --oneline @{u}..` "
            + "for each worktree, printed for you to read. wta does not judge them.";

    /** An announcement in MRC-49's shape (PR #557, wta/src/wta/plan.py announcement). */
    static String announced(String verb) {
        return "{\"wta\":1,\"verb\":\"" + verb + "\",\"outcome\":\"announced\",\"exit_code\":0,\"cases\":[],"
                + "\"result\":{\"verb\":\"" + verb + "\",\"plan\":\"" + DIGEST + "\","
                + "\"delete\":{\"worktrees\":[{\"path\":\"/h/skills/a\",\"store\":\"/h/repos/a.git\",\"id\":\"a\","
                + "\"main\":false,\"state\":\"present\",\"locked\":null,\"branch\":\"refs/heads/home/h1/main\"}],"
                + "\"branches\":[{\"store\":\"/h/repos/a.git\",\"ref\":\"refs/heads/home/h1/main\",\"sha\":\"0123456789abcdef\",\"with_store\":true}],"
                + "\"stores\":[\"/h/repos/a.git\"],"
                + "\"records\":[{\"store\":\"/shared/repos/b.git\",\"home_id\":\"h1\"}],"
                + "\"directories\":[\"/h\"]},"
                + "\"kept\":[{\"store\":\"/shared/repos/b.git\",\"ref\":\"refs/heads/home/h2/main\",\"sha\":\"fedcba9876543210\","
                + "\"why\":\"in use by /other/skills/a\"}],"
                + "\"notes\":[\"a note from the planner\"],"
                + "\"warning\":\"" + WARNING + "\","
                + "\"information\":{\"note\":\"" + NOTE + "\",\"worktrees\":[{\"path\":\"/h/skills/a\","
                + "\"status\":\" M SKILL.md\\n?? notes.txt\",\"unpushed\":\"abc1234 wip\"}]},"
                + "\"confirm\":\"pass `--yes --plan " + DIGEST + "` to confirm you read what will be deleted\","
                + "\"text\":\"(the engine's own text)\"}}";
    }

    public static int run() throws Exception {
        return Tests.suite("WtaAnnounceTest")

                // ------------------------------------------------------------------ R2D-C4

                .test("R2D-C4: no Java client remedy names an skt command (R2D-C4.sh)", () -> {
                    for (WtaClientFailure f : WtaClientFailure.values()) {
                        assertFalse(namesSkt(f.remedy()), f.id() + "'s Java remedy names skt: " + f.remedy());
                    }
                })

                // ------------------------------------------------------------------ R2D-C5

                .test("R2D-C5: a slash-less SKILL_MANAGER_WTA is resolved once; that file is checked and run", () -> {
                    if (WtaClient.groupLeaderPrefix().isEmpty()) {
                        System.out.println("    [SKIP] no group-leader prefix here: the exec that resolved PATH is absent");
                        return;
                    }
                    Path cwd = Path.of("").toAbsolutePath();
                    String name = ".wta-r2d-c5-" + UUID.randomUUID();
                    Path here = cwd.resolve(name);
                    Path pathDir = WtaFixtures.tmp("wta-c5-path-");
                    try {
                        script(here, "echo '{\"wta\":1,\"verb\":\"list\",\"outcome\":\"refused\",\"exit_code\":20,"
                                + "\"cases\":[{\"id\":\"WTA-NOT-INSTALLED\",\"class\":\"refusal\"}],\"result\":{}}'\nexit 20\n");
                        script(pathDir.resolve(name), "echo '{\"wta\":1,\"verb\":\"list\",\"outcome\":\"ok\","
                                + "\"exit_code\":0,\"cases\":[],\"result\":{}}'\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, name), cwd, null)
                                .withInherited(Map.of("PATH", pathDir + ":" + System.getenv("PATH")));
                        assertTrue(Path.of(c.command().get(0)).isAbsolute(),
                                "the override is run by the absolute path checked: " + c.command());
                        assertEquals(here.toString(), c.command().get(0), "the file in the working directory");
                        // A read verb: these scripts sit in no wta project, and a destructive verb is not
                        // started on a wta whose catalog cannot be read (MRC-54, R2F-C4).
                        WtaResult r = c.run("list", "--store", "/h");
                        assertEquals(WtaResult.Outcome.REFUSED, r.outcome(),
                                "the file checked (refuses) is the file run, not PATH's (ok): " + r);
                    } finally {
                        Files.deleteIfExists(here);
                        WtaFixtures.delete(pathDir);
                    }
                })

                // ------------------------------------------------------------------ lower severity

                .test("nit: a timeout of -1 (or 0) says the timeout is not positive, not that wta did not finish", () -> {
                    Path dir = WtaFixtures.tmp("wta-neg-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\","
                                + "\"exit_code\":0,\"cases\":[],\"result\":{}}", 0);
                        for (Duration t : List.of(Duration.ofSeconds(-1), Duration.ZERO)) {
                            WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir, null)
                                    .withTimeout(t);
                            try {
                                c.run("close-out");
                                throw new AssertionError("expected SKM-WTA-TIMEOUT for a timeout of " + t);
                            } catch (WtaProtocolException e) {
                                assertEquals(WtaClientFailure.TIMEOUT, e.failure(), "TIMEOUT for " + t);
                                assertFalse(e.getMessage().contains("did not finish"),
                                        "not 'did not finish within " + t + "': " + e.getMessage());
                                assertContains(e.getMessage(), "greater than zero", "says what a timeout must be");
                            }
                            assertFalse(Files.exists(dir.resolve("argv.log")), "wta was not started for " + t);
                        }
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ announce (design §2.1, §7)

                .test("announce: an announced answer decodes as announced, exit 0 -- not ok, not an error", () -> {
                    WtaResult r = WtaResult.decode(announced("close-out"), 0, "close-out");
                    assertEquals("announced", r.outcome().label(), "the outcome");
                    assertEquals(0, r.exitCode(), "exit 0");
                    assertFalse(r.ok(), "an announcement is not a completed deletion");
                })

                .test("announce: the rendering names the set, the warning, the information and the confirm command", () -> {
                    WtaResult r = WtaResult.decode(announced("close-out"), 0, "close-out");
                    String text = WtaCaseRendering.message(r);
                    for (String s : List.of("/h/skills/a", "refs/heads/home/h1/main", "0123456789abcdef",
                            "/h/repos/a.git", "record", "home h1", "/shared/repos/b.git", "directory", "/h",
                            "refs/heads/home/h2/main at fedcba9876543210", "in use by /other/skills/a",
                            "a note from the planner", WARNING,
                            " M SKILL.md", "?? notes.txt", "abc1234 wip", "information", "not a guarantee",
                            "--yes --plan " + DIGEST)) {
                        assertContains(text, s, "the announcement names " + s);
                    }
                    assertTrue(text.strip().endsWith("--yes --plan " + DIGEST),
                            "it ends with the confirm command: " + text);
                })

                .test("announce: the confirm command is the command run, plus --yes --plan <digest>", () -> {
                    WtaResult r = WtaResult.decode(announced("close-out"), 0, "close-out");
                    String text = String.join("\n", WtaCaseRendering.announcement(r,
                            List.of("skill-manager", "wta", "close-out", "--home", "/h h", "--yes")));
                    assertContains(text, "skill-manager wta close-out --home '/h h' --yes --plan " + DIGEST,
                            "the exact next command, quoted, --yes once");
                })

                .test("announce: an announcement with no plan, no deletion set or no warning is DISAGREES", () -> {
                    String doc = announced("close-out");
                    disagrees(doc.replace("\"plan\":\"" + DIGEST + "\",", ""), "plan");
                    disagrees(doc.replace("\"information\":{", "\"information\":[{").replace("}]},\"confirm", "}]}],\"confirm"),
                            "information");
                    disagrees(doc.replaceFirst("\"delete\":\\{.*?\"directories\":\\[\"/h\"\\]\\},", ""), "delet");
                    disagrees(doc.replace("\"warning\":\"" + WARNING + "\",", ""), "warning");
                })

                .test("announce: an announcement that carries a refusal is DISAGREES", () -> {
                    String doc = announced("close-out").replace("\"cases\":[]",
                            "\"cases\":[{\"id\":\"WTA-NOT-INSTALLED\",\"class\":\"refusal\"}]");
                    disagrees(doc, "announced");
                })

                .test("announce: a RunWta that is announced ends the program at once, exit 0, OK", () -> {
                    WtaResult r = WtaResult.decode(announced("close-out"), 0, "close-out");
                    EffectReceipt rec = WtaEffects.receipt(new SkillEffect.RunWta(List.of("close-out")), r);
                    assertEquals(EffectStatus.OK, rec.status(), "OK: nothing failed");
                    assertEquals(Continuation.HALT, rec.continuation(), "halts: nothing after it may assume a deletion");
                    for (ContextFact f : rec.facts()) {
                        if (f instanceof ContextFact.HaltWithExitCode h) assertEquals(0, h.code(), "exit 0");
                    }
                    assertEquals(0, WtaEffects.exitCode(List.of(rec)), "the program exits 0");
                    assertContains(String.valueOf(rec.errorMessage()), "--yes --plan " + DIGEST,
                            "the receipt carries the confirm key");
                })

                .test("announce: the client returns at once -- it never reads stdin or waits for an answer", () -> {
                    Path dir = WtaFixtures.announces(WtaFixtures.tmp("wta-ann-"));
                    try {
                        // A wta that would block on stdin if the client offered it one.
                        Files.writeString(dir.resolve("answer.json"), announced("close-out"));
                        Path fake = script(dir.resolve("wta"), "read -r answer || true\ncat '" + dir.resolve("answer.json") + "'\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir, null)
                                .withTimeout(Duration.ofSeconds(10));
                        long t0 = System.nanoTime();
                        WtaResult r = c.run("close-out", "--home", "/h");
                        assertEquals("announced", r.outcome().label(), "announced");
                        assertTrue((System.nanoTime() - t0) / 1e9 < 5, "returned at once");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ MRC-49 cases

                .test("WTA-PLAN-CHANGED maps like any case: refused 20, the new announcement rendered", () -> {
                    var changed = java.util.Optional.of(WtaCase.PLAN_CHANGED);
                    String doc = announced("close-out")
                            .replace("\"outcome\":\"announced\",\"exit_code\":0,\"cases\":[]",
                                    "\"outcome\":\"" + outcomeFor(changed.get()) + "\",\"exit_code\":"
                                            + changed.get().exitCode() + ",\"cases\":[{\"id\":\"WTA-PLAN-CHANGED\","
                                            + "\"class\":\"" + changed.get().caseClass().label() + "\"}]");
                    WtaResult r = WtaResult.decode(doc, changed.get().exitCode(), "close-out");
                    assertEquals(changed.get().exitCode(), r.exitCode(), "the catalog's code");
                    assertFalse(r.ok(), "nothing was deleted");
                    assertContains(WtaCaseRendering.message(r), "--yes --plan " + DIGEST, "the NEW key is named");
                })

                .test("WTA-PLAN-REQUIRED maps like any case", () -> {
                    var required = java.util.Optional.of(WtaCase.PLAN_REQUIRED);
                    String doc = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"" + outcomeFor(required.get())
                            + "\",\"exit_code\":" + required.get().exitCode() + ",\"cases\":[{\"id\":\"WTA-PLAN-REQUIRED\","
                            + "\"class\":\"" + required.get().caseClass().label() + "\"}],\"result\":{}}";
                    WtaResult r = WtaResult.decode(doc, required.get().exitCode(), "close-out");
                    assertFalse(r.ok(), "a bare --yes deletes nothing");
                    assertEquals(required.get(), r.stopping().orElseThrow().wtaCase(), "the case");
                })

                .test("WTA-STEP-FAILED (MRC-49): a step of a confirmed deletion failed -- error 21, FAILED, halt", () -> {
                    String doc = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"error\",\"exit_code\":21,"
                            + "\"cases\":[{\"id\":\"WTA-STEP-FAILED\",\"class\":\"error\",\"subject\":\"/h/skills/a\"}],"
                            + "\"result\":{\"verb\":\"close-out\",\"plan\":\"" + DIGEST + "\",\"deleted\":{},\"kept\":[],\"notes\":[]}}";
                    WtaResult r = WtaResult.decode(doc, 21, "close-out");
                    assertFalse(r.ok(), "not ok");
                    assertEquals(WtaCase.STEP_FAILED, r.stopping().orElseThrow().wtaCase(), "the stopping case");
                    EffectReceipt rec = WtaEffects.receipt(new SkillEffect.RunWta(List.of("close-out")), r);
                    assertEquals(EffectStatus.FAILED, rec.status(), "FAILED");
                    assertEquals(21, WtaEffects.exitCode(List.of(rec)), "exit 21");
                    assertContains(String.valueOf(rec.errorMessage()), "WTA-STEP-FAILED", "named");
                    disagrees(doc.replace("\"outcome\":\"error\",\"exit_code\":21", "\"outcome\":\"ok\",\"exit_code\":0"), "");
                })

                .test("WTA-BRANCH-KEPT (MRC-49): a moved branch kept on a confirmed deletion is reported, not a failure", () -> {
                    String doc = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,"
                            + "\"cases\":[{\"id\":\"WTA-BRANCH-KEPT\",\"class\":\"warning\",\"subject\":\"refs/heads/home/h1/main\"}],"
                            + "\"result\":{\"verb\":\"close-out\",\"plan\":\"" + DIGEST + "\",\"deleted\":{\"worktrees\":[\"/h/skills/a\"]},"
                            + "\"kept\":[{\"store\":\"/h/repos/a.git\",\"ref\":\"refs/heads/home/h1/main\",\"sha\":\"1111\",\"why\":\"moved\"}],\"notes\":[]}}";
                    WtaResult r = WtaResult.decode(doc, 0, "close-out");
                    assertTrue(r.ok(), "ok: the deletion completed");
                    assertTrue(r.stopping().isEmpty(), "nothing stopped it");
                    EffectReceipt rec = WtaEffects.receipt(new SkillEffect.RunWta(List.of("close-out")), r);
                    assertEquals(EffectStatus.OK, rec.status(), "OK, not FAILED");
                    assertEquals(0, WtaEffects.exitCode(List.of(rec)), "exit 0");
                    assertTrue(rec.facts().stream().anyMatch(f -> f instanceof ContextFact.WtaCaseMet m
                            && m.wtaCase() == WtaCase.BRANCH_KEPT), "reported as a fact: " + rec.facts());
                })

                .test("the real engine announces close-out of a scratch home, exit 0, through the client", () -> {
                    Path scratch = WtaFixtures.tmp("wta-real-ann-");
                    try {
                        Path home = Files.createDirectories(scratch.resolve("home"));
                        String uv = WtaRealEngineTest.which("uv");
                        assertTrue(uv != null, "uv on PATH");
                        Path repo = WtaFixtures.repoRoot();
                        WtaClient client = WtaClient.locate(
                                n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null, home, uv);
                        WtaResult r = client.run("close-out", "--home", home.toString());
                        assertEquals("announced", r.outcome().label(), "announced: " + r);
                        assertEquals(0, r.exitCode(), "exit 0");
                        assertTrue(Files.isDirectory(home), "nothing was deleted");
                        assertContains(WtaCaseRendering.message(r), "--yes --plan ", "the confirm key");
                        WtaResult bare = client.run("close-out", "--home", home.toString(), "--yes");
                        assertEquals(WtaCase.PLAN_REQUIRED, bare.stopping().orElseThrow().wtaCase(),
                                "a bare --yes is WTA-PLAN-REQUIRED");
                        assertTrue(Files.isDirectory(home), "still nothing deleted");
                    } finally {
                        WtaFixtures.delete(scratch);
                    }
                })

                .runAll();
    }

    static boolean namesSkt(String text) {
        return java.util.regex.Pattern.compile("(?<![\\w-])skt(?![\\w-])").matcher(text).find();
    }

    private static String outcomeFor(WtaCase c) {
        return switch (c.caseClass()) {
            case REFUSAL -> "refused";
            case ERROR -> "error";
            default -> "ok";
        };
    }

    private static void disagrees(String doc, String needle) {
        try {
            WtaResult r = WtaResult.decode(doc, null, "close-out");
            throw new AssertionError("expected DISAGREES (" + needle + "), decoded " + r.outcome() + " for " + doc);
        } catch (WtaProtocolException e) {
            assertEquals(WtaClientFailure.DISAGREES, e.failure(), "DISAGREES: " + e.getMessage());
            assertContains(e.getMessage(), needle, "names " + needle);
        }
    }

    private static Path script(Path p, String body) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, "#!/bin/bash\n" + body);
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    private static java.util.function.Function<String, String> env(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m::get;
    }
}
