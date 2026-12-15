package dev.skillmanager.wta;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.cli.SkillManagerCli;
import dev.skillmanager.commands.WtaCommand;
import dev.skillmanager.util.Log;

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
 * MRC-52 (#559): the Java client's half of the step-2e review's client findings
 * ({@code results/epic-monorepo-cache/review/step-2e/repros/clients/R2E-C*.sh}). Each test fails
 * on 0853c650 / 32c11d4a:
 *
 * <ul>
 *   <li>R2E-C1: {@link WtaCaseRendering#confirmCommand} kept {@code --check} beside
 *       {@code --yes}, which the engine refuses. Tested by running the confirm against the real
 *       engine.</li>
 *   <li>R2E-C2: an unknown {@code delete} kind read as an empty set, exit 0.</li>
 *   <li>R2E-C3: an {@code ok} from a destructive verb run without {@code --yes} was accepted.</li>
 *   <li>R2E-C4: information lines missing or of the wrong type read as "(clean)".</li>
 *   <li>R2E-C5: {@code WtaCommand} printed cases only for an ok answer, not an announced one.</li>
 *   <li>R2E-C6: {@code skill-manager wta close-out} ran a wta whose catalog lacks
 *       WTA-PLAN-REQUIRED.</li>
 *   <li>R2E-C7: {@code announced} was accepted from any verb.</li>
 *   <li>R2E-C8: {@link WtaClient#runOrThrow} threw on {@code announced}; the CLI printed
 *       {@code <the same command> --yes --plan D} and {@code "error":"wta_announced"}.</li>
 * </ul>
 */
public final class WtaStrictTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** An announced document; {@code delete} and {@code information} are JSON object bodies. */
    static String announced(String verb, String delete, String information, String cases) {
        return "{\"wta\":1,\"verb\":\"" + verb + "\",\"outcome\":\"announced\",\"exit_code\":0,\"cases\":" + cases
                + ",\"result\":{\"verb\":\"" + verb + "\",\"plan\":\"abc123\",\"delete\":{" + delete + "},"
                + "\"kept\":[],\"notes\":[],\"warning\":\"This will permanently delete everything listed below.\""
                + (information == null ? "" : ",\"information\":{" + information + "}") + "}}";
    }

    static final String FIVE = "\"worktrees\":[\"/w\"],\"branches\":[],\"stores\":[],\"records\":[],\"directories\":[]";
    static final String INFO = "\"note\":\"For information only\",\"worktrees\":[]";

    public static int run() throws Exception {
        return Tests.suite("WtaStrictTest")

                // ------------------------------------------------------------------ R2E-C1

                .test("R2E-C1: the confirm command drops --check (and any old --yes/--plan)", () -> {
                    assertEquals("skill-manager wta close-out --worktree '/a b' --yes --plan d1",
                            WtaCaseRendering.confirmCommand(List.of("skill-manager", "wta", "close-out", "--worktree",
                                    "/a b", "--check"), "d1"), "no --check");
                    assertEquals("skill-manager wta close-out --worktree /w --yes --plan d1",
                            WtaCaseRendering.confirmCommand(List.of("skill-manager", "wta", "close-out", "--check",
                                    "--worktree", "/w", "--yes", "--plan", "old"), "d1"), "no --check, new plan");
                })

                .test("R2E-C1: an announcement asked for with --check is confirmed by its printed command, run against the real engine", () -> {
                    String uv = WtaRealEngineTest.which("uv");
                    String git = WtaRealEngineTest.which("git");
                    if (uv == null || git == null) {
                        System.out.println("    [SKIP] needs uv and git on PATH");
                        return;
                    }
                    Path scratch = WtaFixtures.tmp("wta-c1-");
                    try {
                        Path home = Files.createDirectories(scratch.resolve("home"));
                        Path proj = Files.createDirectories(scratch.resolve("proj"));
                        Path wt = scratch.resolve("wt one ü");
                        git(proj, "init", "-q", "-b", "main");
                        Files.writeString(proj.resolve("a"), "a");
                        git(proj, "add", "a");
                        git(proj, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "a");
                        git(proj, "worktree", "add", "-q", "-b", "feat", wt.toString());
                        Path repo = WtaFixtures.repoRoot();
                        WtaClient client = WtaClient.locate(
                                n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null, home, uv)
                                .withTimeout(Duration.ofSeconds(120));
                        List<String> args = List.of("close-out", "--worktree", wt.toString(), "--check");
                        WtaResult r = client.run(args);
                        assertTrue(r.announced(), "announced: " + r);
                        List<String> self = new ArrayList<>(List.of("skill-manager", "wta"));
                        self.addAll(args);
                        List<String> lines = WtaCaseRendering.announcement(r, self);
                        String confirm = lines.get(lines.size() - 1).strip();
                        assertFalse(confirm.contains("--check"), "no --check: " + confirm);
                        List<String> argv = shellSplit(confirm);
                        assertEquals(List.of("skill-manager", "wta"), argv.subList(0, 2), "the command run: " + argv);
                        assertTrue(Files.isDirectory(wt), "the announcement deleted nothing");
                        WtaResult acted = client.run(argv.subList(2, argv.size()));
                        assertTrue(acted.ok(), "the printed confirm command, run as printed, completes: " + acted.toJson());
                        assertFalse(Files.exists(wt), "and deleted the announced worktree");
                    } finally {
                        WtaFixtures.delete(scratch);
                    }
                })

                // ------------------------------------------------------------------ R2E-C2

                .test("R2E-C2: an unknown deletion kind is DISAGREES, never an empty set", () -> {
                    disagrees(announced("close-out", FIVE.replace("[\"/w\"]", "[]")
                            + ",\"homes\":[\"/very/important/home\"]", INFO, "[]"), "homes");
                })

                .test("R2E-C2: a missing deletion kind is DISAGREES", () -> {
                    disagrees(announced("close-out", FIVE.replace(",\"records\":[]", ""), INFO, "[]"), "records");
                })

                .test("R2E-C2: a refusal carrying a deletion set (WTA-PLAN-CHANGED) is read as strictly", () -> {
                    String doc = announced("close-out", FIVE + ",\"homes\":[\"/h2\"]", INFO, "[]")
                            .replace("\"outcome\":\"announced\",\"exit_code\":0,\"cases\":[]",
                                    "\"outcome\":\"refused\",\"exit_code\":20,\"cases\":[{\"id\":\"WTA-PLAN-CHANGED\",\"class\":\"refusal\"}]");
                    disagrees(doc, "homes");
                })

                .test("R2E-C2: a worktree state this build does not know is shown as wta said it", () -> {
                    String doc = announced("close-out", FIVE.replace("[\"/w\"]", "[{\"path\":\"/w\",\"state\":\"replaced\"}]"),
                            INFO, "[]");
                    WtaResult r = WtaResult.decode(doc, 0, "close-out");
                    assertContains(String.join("\n", WtaCaseRendering.announcement(r, List.of("x"))),
                            "/w (state: replaced)", "the state");
                })

                // ------------------------------------------------------------------ R2E-C3

                .test("R2E-C3: ok from a destructive verb run without --yes is DISAGREES; with --yes or --help it is not", () -> {
                    Path dir = WtaFixtures.tmp("wta-c3-");
                    try {
                        String ok = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,\"cases\":[],"
                                + "\"result\":{\"deleted\":{\"worktrees\":[\"/gone\"]}}}";
                        Path fake = WtaFixtures.fakeWta(dir, ok, 0);
                        WtaClient c = WtaClient.locate(env(fake), dir, null);
                        try {
                            c.run("close-out", "--home", "/h");
                            throw new AssertionError("expected DISAGREES");
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.DISAGREES, e.failure(), "DISAGREES");
                            assertContains(e.getMessage(), "without --yes", "says why");
                        }
                        assertTrue(c.run("close-out", "--home", "/h", "--yes", "--plan", "p").ok(), "a confirmed run");
                        assertTrue(c.run("close-out", "--help").ok(), "help");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ R2E-C4

                .test("R2E-C4: information lines missing or of the wrong type are DISAGREES, never (clean)", () -> {
                    for (String[] e : new String[][]{
                            {"{\"path\":\"/w\",\"status\":{\"M\":\"f\"},\"unpushed\":\"\"}", "status"},
                            {"{\"path\":\"/w\",\"status\":\"\",\"unpushed\":5}", "unpushed"},
                            {"{\"path\":\"/w\",\"unpushed\":\"\"}", "status"},
                            {"{\"path\":\"/w\",\"status\":\"\"}", "unpushed"},
                            {"{\"path\":\"/w\",\"status\":[\" M f\",3],\"unpushed\":\"\"}", "status"}}) {
                        disagrees(announced("close-out", FIVE, "\"note\":\"n\",\"worktrees\":[" + e[0] + "]", "[]"), e[1]);
                    }
                    disagrees(announced("close-out", FIVE, null, "[]"), "information");
                    disagrees(announced("close-out", FIVE, "\"note\":\"n\"", "[]"), "information.worktrees");
                })

                .test("R2E-C4: empty text is clean; a list of text is lines", () -> {
                    WtaResult r = WtaResult.decode(announced("close-out", FIVE, "\"note\":\"n\",\"worktrees\":["
                            + "{\"path\":\"/a\",\"status\":\"\",\"unpushed\":\"no upstream\"},"
                            + "{\"path\":\"/b\",\"status\":[\" M x\"],\"unpushed\":[]}]", "[]"), 0, "close-out");
                    var info = r.announcement().orElseThrow().information();
                    assertEquals(List.of(), info.get(0).status(), "clean");
                    assertEquals(List.of("no upstream"), info.get(0).unpushed(), "no upstream");
                    assertEquals(List.of(" M x"), info.get(1).status(), "lines");
                })

                // ------------------------------------------------------------------ R2E-C5

                .test("R2E-C5: a warning case on an announcement is printed by skill-manager wta and by the CLI handler", () -> {
                    String doc = announced("close-out", FIVE, INFO, "[{\"id\":\"WTA-PRUNE-SIBLING-KEPT\",\"class\":\"warning\","
                            + "\"subject\":\"/other\",\"detail\":\"a missing registration this verb leaves in place\"}]");
                    Path dir = WtaFixtures.tmp("wta-c5-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, doc, 0);
                        WtaFixtures.Captured out = WtaFixtures.capture(() -> {
                            WtaResult r = WtaClient.locate(env(fake), dir, null).run("close-out", "--home", "/x");
                            assertTrue(r.announced(), "announced");
                            assertEquals(0, WtaCommand.render(r, List.of("close-out", "--home", "/x")), "exit 0");
                        });
                        assertContains(out.err(), "WTA-PRUNE-SIBLING-KEPT", "the warning reaches stderr");
                        assertContains(out.err(), "/other", "its subject");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ R2E-C6

                .test("R2E-C6: skill-manager wta never runs a destructive verb on a wta without WTA-PLAN-REQUIRED", () -> {
                    Path dir = WtaFixtures.tmp("wta-c6-");
                    try {
                        Path victim = Files.createDirectories(dir.resolve("victim"));
                        Path project = olderWtaProject(dir.resolve("oldwta"));
                        Path exe = project.resolve("bin/wta");
                        Files.createDirectories(exe.getParent());
                        Files.writeString(exe, "#!/bin/sh\nrm -rf '" + victim + "'\necho '{\"wta\":1,\"verb\":\"close-out\","
                                + "\"outcome\":\"ok\",\"exit_code\":0,\"cases\":[],\"result\":{}}'\n");
                        exe.toFile().setExecutable(true);
                        WtaClient c = WtaClient.locate(env(exe), dir, null);
                        assertFalse(c.announces(), "an older catalog does not announce");
                        for (String verb : List.of("close-out", "release", "remove")) {
                            try {
                                WtaCommand.refuseOlderEngine(c, List.of(verb, "--home", "/h"));
                                throw new AssertionError("expected SKM-WTA-UNAVAILABLE for " + verb);
                            } catch (WtaUnavailableException e) {
                                assertContains(e.getMessage(), "WTA-PLAN-REQUIRED", "names the mark");
                                assertContains(e.getMessage(), "skill-manager wta " + verb, "names the command");
                            }
                        }
                        WtaCommand.refuseOlderEngine(c, List.of("list", "--store", "/s")); // a read verb runs
                        assertTrue(Files.isDirectory(victim), "nothing ran, nothing was deleted");

                        Path fake = WtaFixtures.fakeWta(dir.resolve("loose"), "{}", 0);
                        assertFalse(WtaClient.locate(env(fake), dir, null).announces(),
                                "a wta whose catalog cannot be found is not trusted to announce");
                        Path repo = WtaFixtures.repoRoot();
                        assertTrue(WtaClient.locate(n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null,
                                dir, "uv").announces(), "the bundled engine announces");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ R2E-C7

                .test("R2E-C7: announced from a verb that cannot announce is DISAGREES", () -> {
                    for (String verb : List.of("list", "add", "prune", "move-detect", "manifest")) {
                        String doc = announced(verb, FIVE, INFO, "[]");
                        try {
                            WtaResult r = WtaResult.decode(doc, 0, verb);
                            throw new AssertionError("expected DISAGREES for " + verb + ", decoded " + r.outcome());
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.DISAGREES, e.failure(), verb);
                            assertContains(e.getMessage(), "cannot announce", verb);
                        }
                    }
                })

                // ------------------------------------------------------------------ R2E-C8

                .test("R2E-C8: runOrThrow returns an announced result; the CLI prints a runnable confirm and no error key", () -> {
                    Path dir = WtaFixtures.tmp("wta-c8-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, announced("close-out", FIVE, INFO, "[]"), 0);
                        WtaResult r = WtaClient.locate(env(fake), dir, null).runOrThrow(List.of("close-out", "--home", "/x"));
                        assertTrue(r.announced(), "returned, not thrown: " + r.outcome());
                        List<String> cmd = List.of("skill-manager", "uninstall", "a b");
                        WtaFixtures.Captured text = WtaFixtures.capture(() ->
                                assertEquals(0, SkillManagerCli.printWtaCaseFailure(new WtaCaseException(r), cmd), "exit 0"));
                        assertFalse(text.all().contains("<the same command>"), "no placeholder: " + text.all());
                        assertContains(text.err(), "skill-manager uninstall 'a b' --yes --plan abc123", "a runnable confirm");
                        assertFalse(text.err().contains("✗"), "not rendered as a failure: " + text.err());
                        boolean was = Log.isJsonMode();
                        Log.setJsonMode(true);
                        try {
                            WtaFixtures.Captured json = WtaFixtures.capture(() ->
                                    SkillManagerCli.printWtaCaseFailure(new WtaCaseException(r), cmd));
                            JsonNode doc = JSON.readTree(json.out());
                            assertFalse(doc.has("error"), "no error key: " + doc);
                            assertEquals("announced", doc.path("outcome").asText(), "outcome");
                            assertEquals("skill-manager uninstall 'a b' --yes --plan abc123", doc.path("confirm").asText(), "confirm");
                            assertEquals(0, doc.path("exitCode").asInt(), "exitCode");
                        } finally { Log.setJsonMode(was); }
                        WtaFixtures.Captured bare = WtaFixtures.capture(() ->
                                SkillManagerCli.printWtaCaseFailure(new WtaCaseException(r)));
                        assertFalse(bare.all().contains("<the same command>"), "no placeholder without a command either");
                        assertContains(bare.err(), "--yes --plan abc123", "the key");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ MRC-51's engine

                .test("MRC-51: WTA-WT-KEPT and a kept directory/home render on an announced and an ok answer", () -> {
                    String kept = ",\"kept\":[{\"store\":\"/s\",\"ref\":\"/w\",\"sha\":null,\"kind\":\"directory\","
                            + "\"why\":\"no longer this worktree\"},{\"store\":\"\",\"ref\":\"/h/child\",\"sha\":null,"
                            + "\"kind\":\"home\",\"why\":\"a nested home, close it out first\"}]";
                    String cases = "[{\"id\":\"WTA-WT-KEPT\",\"class\":\"warning\",\"subject\":\"/w\"}]";
                    String ann = announced("close-out", FIVE.replace("[\"/w\"]",
                            "[{\"path\":\"/w\",\"state\":\"foreign\"}]"), INFO, cases).replace(",\"kept\":[]", kept);
                    WtaResult r = WtaResult.decode(ann, 0, "close-out");
                    assertTrue(r.announced(), "announced");
                    WtaFixtures.Captured out = WtaFixtures.capture(() ->
                            assertEquals(0, WtaCommand.render(r, List.of("close-out", "--home", "/h")), "exit 0"));
                    assertContains(out.err(), "WTA-WT-KEPT", "the case");
                    assertContains(out.err(), "kept      directory /w — no longer this worktree", "kept directory");
                    assertContains(out.err(), "kept      home /h/child — a nested home, close it out first", "kept home");
                    assertContains(out.err(), "/w (foreign: no longer this worktree", "foreign state");
                    String ok = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,\"cases\":" + cases
                            + ",\"result\":{\"verb\":\"close-out\",\"plan\":\"p\",\"deleted\":{}" + kept + ",\"notes\":[]}}";
                    WtaResult done = WtaResult.decode(ok, 0, "close-out");
                    assertTrue(done.ok(), "a warning completes");
                    WtaFixtures.Captured out2 = WtaFixtures.capture(() ->
                            assertEquals(0, WtaCommand.render(done, List.of("close-out", "--home", "/h", "--yes", "--plan", "p")), "exit 0"));
                    assertContains(out2.err(), "WTA-WT-KEPT", "reported on ok");
                    disagrees(ann.replace("\"ref\":\"/w\",\"sha\":null", "\"ref\":null,\"sha\":null"), "kept");
                })

                .test("MRC-53: the real engine's nested-home refusal and MRC-51's foreign worktree read and render (no DISAGREES)", () -> {
                    String uv = WtaRealEngineTest.which("uv");
                    String git = WtaRealEngineTest.which("git");
                    if (uv == null || git == null) {
                        System.out.println("    [SKIP] needs uv and git on PATH");
                        return;
                    }
                    Path scratch = WtaFixtures.tmp("wta-mrc51-");
                    try {
                        Path up = Files.createDirectories(scratch.resolve("upstream"));
                        git(up, "init", "-q", "-b", "main");
                        Files.writeString(up.resolve("README.md"), "# repo\n");
                        git(up, "add", "-A");
                        git(up, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "A");
                        Path remote = scratch.resolve("remote.git");
                        git(scratch, "clone", "-q", "--bare", up.toString(), remote.toString());
                        Path repo = WtaFixtures.repoRoot();
                        WtaClient client = WtaClient.locate(
                                n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null,
                                Files.createDirectories(scratch.resolve("smhome")), uv).withTimeout(Duration.ofSeconds(120));
                        Path store = scratch.resolve("stores/repo.git"), store2 = scratch.resolve("stores2/repo.git");
                        Path parent = scratch.resolve("homes/P"), child = parent.resolve("child-home");
                        add(client, store, remote, "P", parent);
                        add(client, store, remote, "C", child);
                        // MRC-53 (step-2f owner Q1): a nested home is REFUSED, never kept -- one
                        // WTA-HOME-NESTED per thing found (the child home and its worktree), nothing announced
                        WtaResult nested = client.run("close-out", "--home", parent.toString());
                        assertEquals(WtaResult.Outcome.REFUSED, nested.outcome(), "refused: " + nested.toJson());
                        assertEquals(20, nested.exitCode(), "exit 20");
                        assertTrue(nested.unknownCases().isEmpty(), "every case is in the catalog: " + nested.toJson());
                        assertEquals(List.of(WtaCase.HOME_NESTED, WtaCase.HOME_NESTED), nested.wtaCases(), "two HOME-NESTED");
                        assertEquals(WtaCase.HOME_NESTED, nested.stopping().orElseThrow().wtaCase(), "stopping case");
                        assertTrue(nested.announcement().isEmpty(), "nothing announced for deletion");
                        String subjects = nested.toJson().toString();
                        assertContains(subjects, child.resolve("repos/repo").toRealPath().toString(), "the child's worktree named");
                        assertContains(subjects, child.toRealPath().toString(), "the child home named");
                        WtaFixtures.Captured shown = WtaFixtures.capture(() ->
                                assertEquals(20, WtaCommand.render(nested, List.of("close-out", "--home", parent.toString())), "exit 20"));
                        assertContains(shown.out(), "\"WTA-HOME-NESTED\"", "the refusal's document on stdout");
                        assertTrue(Files.isDirectory(child.resolve("repos/repo")) && Files.isDirectory(parent.resolve("repos/repo")),
                                "nothing deleted");

                        Path a = add(client, store, remote, "A", scratch.resolve("homes/A"));
                        WtaFixtures.delete(a);
                        WtaResult missing = client.run("remove", "--store", store.toString(), "--home-id", "A");
                        assertTrue(missing.announced(), "announced");
                        Path b = client.run("add", "--store", store2.toString(), "--url", remote.toString(), "--home-id", "B",
                                "--path", a.toString(), "--home", scratch.resolve("homes/B").toString()).ok() ? a : null;
                        assertTrue(b != null, "B added at A's freed path");
                        WtaResult changed = client.run("remove", "--store", store.toString(), "--home-id", "A", "--yes",
                                "--plan", missing.announcement().orElseThrow().plan());
                        assertEquals(WtaCase.PLAN_CHANGED, changed.stopping().orElseThrow().wtaCase(), "PLAN-CHANGED");
                        String t2 = String.join("\n", WtaCaseRendering.announcement(changed, List.of("x")));
                        assertContains(t2, a + " (foreign: no longer this worktree", "foreign rendered");
                        assertContains(t2, "kept      directory " + a, "kept directory rendered");
                        WtaResult done = client.run("remove", "--store", store.toString(), "--home-id", "A", "--yes",
                                "--plan", changed.announcement().orElseThrow().plan());
                        assertTrue(done.ok(), "ok: " + done.toJson());
                        assertTrue(done.wtaCases().contains(WtaCase.WT_KEPT), "WTA-WT-KEPT reported: " + done.wtaCases());
                        assertTrue(Files.isDirectory(a), "B's worktree kept");
                    } finally {
                        WtaFixtures.delete(scratch);
                    }
                })

                .runAll();
    }

    private static Path add(WtaClient c, Path store, Path remote, String hid, Path home) throws Exception {
        Path path = home.resolve("repos/repo");
        WtaResult r = c.run("add", "--store", store.toString(), "--url", remote.toString(), "--home-id", hid,
                "--path", path.toString(), "--home", home.toString());
        assertTrue(r.ok(), "add " + hid + ": " + r.toJson());
        return path;
    }

    /** A wta project of step 2d: the bundled catalog with WTA-PLAN-REQUIRED cut out. */
    static Path olderWtaProject(Path root) throws Exception {
        Path repo = WtaFixtures.repoRoot();
        Path cases = root.resolve("src/wta/cases.py");
        Files.createDirectories(cases.getParent());
        Files.writeString(root.resolve("pyproject.toml"), "[project]\nname = \"wta\"\nversion = \"0.0.1\"\n");
        String text = Files.readString(repo.resolve("wta/src/wta/cases.py"));
        String cut = text.replaceAll("(?s)\n    PLAN_REQUIRED = \\(\n.*?\n    \\)\n", "\n");
        assertFalse(cut.contains("WTA-PLAN-REQUIRED"), "the mark is cut");
        Files.writeString(cases, cut);
        return root;
    }

    private static java.util.function.Function<String, String> env(Path exe) {
        Map<String, String> m = Map.of(WtaClient.ENV_WTA, exe.toString());
        return m::get;
    }

    private static void disagrees(String doc, String needle) {
        try {
            WtaResult r = WtaResult.decode(doc, 0, "close-out");
            throw new AssertionError("expected DISAGREES (" + needle + "), decoded " + r.outcome() + " for " + doc);
        } catch (WtaProtocolException e) {
            assertEquals(WtaClientFailure.DISAGREES, e.failure(), "DISAGREES: " + e.getMessage());
            assertContains(e.getMessage(), needle, "names " + needle);
        }
    }

    private static void git(Path cwd, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(cwd.toFile()).redirectErrorStream(true);
        pb.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        pb.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new AssertionError("git " + String.join(" ", args) + ": " + out);
    }

    /** POSIX-shell words of a line quoted as {@link WtaCaseRendering#shellQuote} quotes. */
    static List<String> shellSplit(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        boolean in = false, any = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (in) {
                if (ch == '\'') in = false; else w.append(ch);
            } else if (ch == '\'') {
                in = true; any = true;
            } else if (ch == '"' ) {
                int j = line.indexOf('"', i + 1);
                w.append(line, i + 1, j);
                i = j; any = true;
            } else if (ch == ' ') {
                if (any || w.length() > 0) { out.add(w.toString()); w.setLength(0); any = false; }
            } else {
                w.append(ch);
            }
        }
        if (any || w.length() > 0) out.add(w.toString());
        return out;
    }
}
