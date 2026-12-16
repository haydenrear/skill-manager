package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.WtaCommand;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-59 (#573): the step-2h review's client findings, the Java half
 * ({@code results/epic-monorepo-cache/review/step-2h/repros/clients/R2H-C2.sh}, {@code R2H-C6.sh}).
 *
 * <ul>
 *   <li><b>R2H-C2</b>: a unit repository inside a worktree's home holds a local-only branch and a
 *       stash; wta lists both in {@code refs}, and {@link WtaAnnouncement.Item#alarms()} judged HEAD
 *       only: "clean, nothing unpushed", {@code insideAlarms()==0}. Any local ref no
 *       remote-tracking ref contains is now an alarm, each named.</li>
 *   <li><b>R2H-C6</b>: a state kind without {@code status} lost its alarms. It is DISAGREES now, and
 *       so is every wrong type; the documents are skt's {@code C6_REFUSED}, so both readers agree.</li>
 * </ul>
 * Real engine (this checkout's {@code wta/}), scratch repositories and homes only.
 */
public final class WtaR2hTest {

    public static int run() throws Exception {
        return Tests.suite("WtaR2hTest")

                .test("R2H-C2: a local-only branch and a stash inside are alarmed, never 'clean, nothing unpushed'", () -> {
                    unit(true, (a, unit, shown) -> {
                        WtaAnnouncement.Item item = item(a, unit);
                        // MRC-58: the engine's count is preferred; the client ran no rev-list.
                        assertTrue(item.engineOnlyHere() != null && item.engineOnlyHere().count() >= 3,
                                "the side commit and the stash's commits: " + item.engineOnlyHere());
                        assertTrue(item.onlyHere().isEmpty(), "no client check beside the engine's");
                        assertEquals(1, a.insideAlarms(), "the unit carries an alarm");
                        assertContains(shown, "!! repository " + unit, "marked");
                        assertContains(shown, "commit(s) exist only here (wta's listing)", "the alarm");
                        assertFalse(shown.contains("clean, nothing unpushed"), "never clean from HEAD alone");
                    });
                })

                .test("R2H-C2 control: nothing only here is said as such, without an alarm", () -> {
                    unit(false, (a, unit, shown) -> {
                        WtaAnnouncement.Item item = item(a, unit);
                        assertTrue(item.engineOnlyHere() != null && item.engineOnlyHere().count() == 0, "nothing: " + item);
                        assertEquals(0, a.insideAlarms(), "no alarm");
                        assertContains(shown, "no commit only here (wta's listing)", "said");
                        assertFalse(shown.contains("clean, nothing unpushed"), "never clean from HEAD alone");
                    });
                })

                .test("R2H-C2: a store git cannot read is an alarm, never 'nothing only here'", () -> {
                    String doc = WtaStrictTest.announced("close-out", WtaStrictTest.FIVE, WtaStrictTest.INFO, "[]")
                            .replace(",\"kept\":[]", ",\"inside\":[{\"directory\":\"/x\",\"items\":[{\"kind\":\"store\","
                                    + "\"path\":\"/x/gone.git\",\"store\":\"/x/gone.git\",\"refs\":{\"refs/heads/main\":\""
                                    + "0".repeat(40) + "\"}}]}],\"kept\":[]");
                    WtaAnnouncement a = WtaResult.decode(doc, 0, "close-out").announcement().orElseThrow();
                    assertEquals(1, a.insideAlarms(), "alarmed");
                    assertContains(String.join("\n", WtaCaseRendering.inside(a)),
                            "cannot tell which commits exist only here", "said");
                })

                .test("R2H-C6: a state kind without status, or a value of the wrong type, is DISAGREES (as in skt)", () -> {
                    String base = WtaStrictTest.announced("close-out", WtaStrictTest.FIVE, WtaStrictTest.INFO, "[]");
                    // skt's tests/test_closeout_r2h.py C6_REFUSED, item for item.
                    for (String[] bad : new String[][] {
                            {"{\"kind\":\"repository\",\"path\":\"/x/r\",\"store\":\"/x/r/.git\",\"refs\":{},\"changes\":1}", "no status"},
                            {"{\"kind\":\"gitlink\",\"path\":\"/x/g\",\"changes\":1}", "no status"},
                            {"{\"kind\":\"worktree\",\"path\":\"/x/w\",\"registration\":\"here\",\"changes\":1}", "no status"},
                            {"{\"kind\":\"repository\",\"path\":\"/x/r\",\"store\":\"/x/r/.git\",\"status\":\"s\",\"refs\":[]}", "refs is not an object"},
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\",\"refs\":0}", "refs is not an object"},
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\"}", "no refs"},
                            {"{\"kind\":\"home\",\"path\":\"/x/h\",\"found_by\":\"\"}", "found_by"},
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\",\"refs\":{},\"users\":{}}", "users"}}) {
                        String doc = base.replace(",\"kept\":[]",
                                ",\"inside\":[{\"directory\":\"/x\",\"items\":[" + bad[0] + "]}],\"kept\":[]");
                        try {
                            WtaResult r = WtaResult.decode(doc, 0, "close-out");
                            throw new AssertionError("expected DISAGREES for " + bad[0] + ", decoded " + r.outcome());
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.DISAGREES, e.failure(), bad[0] + ": " + e.getMessage());
                            assertContains(e.getMessage(), bad[1], bad[0]);
                        }
                    }
                    // Absent or null is "none"; a worktree whose registration is gone carries no state.
                    String ok = base.replace(",\"kept\":[]", ",\"inside\":[{\"directory\":\"/x\",\"items\":["
                            + "{\"kind\":\"home\",\"path\":\"/x/h\",\"found_by\":null},"
                            + "{\"kind\":\"worktree\",\"path\":\"/x/w\",\"registration\":\"gone\",\"store\":\"/s\",\"id\":\"w\"}"
                            + "]}],\"kept\":[]");
                    assertTrue(WtaResult.decode(ok, 0, "close-out").announced(), "read");
                })

                .test("MRC-58: a stash@{1}, a refs/worktree commit and a submodule commit are each 'only here'", () -> {
                    for (String kind : List.of("stash@{1}", "refs/worktree", "submodule")) {
                        String[] precious = new String[1];
                        world(kind, (scratch, wt, unit) -> {
                            switch (kind) {
                                case "stash@{1}" -> {
                                    Files.writeString(unit.resolve("x"), "first\n");
                                    git(unit, "stash", "-q");
                                    precious[0] = rev(unit, "stash@{0}");
                                    Files.writeString(unit.resolve("x"), "second\n");
                                    git(unit, "stash", "-q");
                                }
                                case "refs/worktree" -> {
                                    Files.writeString(wt.resolve("saved.txt"), "saved\n");
                                    git(wt, "add", "saved.txt");
                                    git(wt, "commit", "-qm", "saved");
                                    precious[0] = rev(wt, "HEAD");
                                    git(wt, "update-ref", "refs/worktree/saved", precious[0]);
                                    git(wt, "reset", "-q", "--hard", "HEAD~1");
                                }
                                default -> {
                                    Path so = Files.createDirectories(scratch.resolve("sub-origin"));
                                    git(so, "init", "-q", "-b", "main");
                                    Files.writeString(so.resolve("s"), "s\n");
                                    git(so, "add", "s");
                                    git(so, "commit", "-qm", "s");
                                    git(unit, "-c", "protocol.file.allow=always", "submodule", "add", "-q", so.toString(), "sub");
                                    git(unit, "commit", "-qm", "add sub");
                                    Path sub = unit.resolve("sub");
                                    git(sub, "checkout", "-qb", "local");
                                    Files.writeString(sub.resolve("only"), "only\n");
                                    git(sub, "add", "only");
                                    git(sub, "commit", "-qm", "only in the submodule");
                                    precious[0] = rev(sub, "HEAD");
                                    git(sub, "checkout", "-q", "main");
                                }
                            }
                        }, (a, unit, shown) -> {
                            assertTrue(a.alarms() >= 1, kind + ": alarmed");
                            boolean named = shown.lines().anyMatch(l -> l.contains("!!")
                                    && l.contains("commit(s) exist only here (wta's listing)")
                                    && l.contains(precious[0].substring(0, 12)));
                            assertTrue(named, kind + ": " + precious[0] + " named in\n" + shown);
                        });
                    }
                })

                .test("MRC-58: store_states names the worktree outside that loses its store", () -> {
                    String uv = WtaRealEngineTest.which("uv");
                    if (uv == null) { System.out.println("    [SKIP] needs uv"); return; }
                    Path scratch = WtaFixtures.tmp("wta-mrc59-store-");
                    try {
                        Path c = Files.createDirectories(scratch.resolve("C"));
                        git(c, "init", "-q", "-b", "main");
                        Files.writeString(c.resolve("a"), "a\n");
                        git(c, "add", "a");
                        git(c, "commit", "-qm", "a");
                        Path x = scratch.resolve("X");
                        git(c, "worktree", "add", "-q", "-b", "side", x.toString());
                        WtaResult r = client(scratch, uv).run("remove", "--checkout", c.toRealPath().toString());
                        assertTrue(r.announced(), "announced: " + r.toJson());
                        WtaAnnouncement a = r.announcement().orElseThrow();
                        assertTrue(a.storeStates() != null && !a.storeStates().get(0).users().isEmpty(), "users: " + a.storeStates());
                        String text = String.join("\n", WtaCaseRendering.announcement(r, List.of("skill-manager", "wta")));
                        assertContains(text, "USED BY " + x.toRealPath(), "named");
                        assertContains(text, "it loses its store", "said");
                    } finally {
                        WtaFixtures.delete(scratch);
                    }
                })

                .test("MRC-58: its fields are read strictly, the documents skt refuses (MRC58_REFUSED)", () -> {
                    String base = WtaStrictTest.announced("close-out", WtaStrictTest.FIVE, WtaStrictTest.INFO, "[]");
                    for (String[] bad : new String[][] {
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\",\"refs\":{},\"only_here_count\":\"1\",\"only_here\":[],\"only_here_from\":[]}", "only_here_count"},
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\",\"refs\":{},\"only_here_count\":1,\"only_here\":\"abc\",\"only_here_from\":[]}", "only_here is not a list"},
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\",\"refs\":{},\"only_here\":[\"a\"],\"only_here_from\":[]}", "only_here_count"},
                            {"{\"kind\":\"store\",\"path\":\"/x/s\",\"store\":\"/x/s\",\"refs\":{},\"only_here_count\":0,\"only_here\":[\"a\"],\"only_here_from\":[]}", "under a count of 0"},
                            {"{\"kind\":\"gitlink\",\"path\":\"/x/g\",\"status\":\"s\",\"only_here_count\":1,\"only_here\":[\"a\"]}", "only_here_from is not a list"}}) {
                        disagrees(base.replace(",\"kept\":[]",
                                ",\"inside\":[{\"directory\":\"/x\",\"items\":[" + bad[0] + "]}],\"kept\":[]"), bad[1]);
                    }
                    for (String[] bad : new String[][] {
                            {"{}", "not a list"}, {"[{\"homes\":[]}]", "no store"},
                            {"[{\"store\":\"/s\",\"users\":{}}]", "users is not a list"},
                            {"[{\"store\":\"/s\",\"users\":[]}]", "no only_here_count"}}) {
                        disagrees(base.replace(",\"kept\":[]", ",\"store_states\":" + bad[0] + ",\"kept\":[]"), bad[1]);
                    }
                    disagrees(base.replace("\"worktrees\":[\"/w\"]", "\"worktrees\":[{\"path\":\"/w\",\"changes\":\"1\"}]"),
                            "not a number");
                    disagrees(base.replace("\"worktrees\":[\"/w\"]", "\"worktrees\":[{\"path\":\"/w\",\"only_here_count\":2,"
                            + "\"only_here\":[\"a\"],\"only_here_from\":\"x\"}]"), "only_here_from");
                    WtaAnnouncement absent = WtaResult.decode(base, 0, "close-out").announcement().orElseThrow();
                    assertTrue(absent.storeStates() == null && absent.worktrees().get(0).onlyHere() == null, "older engine");
                })
                .runAll();
    }

    private static void disagrees(String doc, String needle) throws Exception {
        try {
            WtaResult r = WtaResult.decode(doc, 0, "close-out");
            throw new AssertionError("expected DISAGREES for " + doc + ", decoded " + r.outcome());
        } catch (WtaProtocolException e) {
            assertEquals(WtaClientFailure.DISAGREES, e.failure(), doc + ": " + e.getMessage());
            assertContains(e.getMessage(), needle, doc);
        }
    }

    private static String rev(Path repo, String what) throws Exception {
        Process p = new ProcessBuilder("git", "rev-parse", what).directory(repo.toFile()).start();
        String out = new String(p.getInputStream().readAllBytes()).strip();
        p.waitFor();
        return out;
    }

    @FunctionalInterface
    interface Setup { void run(Path scratch, Path wt, Path unit) throws Exception; }

    private static WtaClient client(Path scratch, String uv) throws Exception {
        Path repo = WtaFixtures.repoRoot();
        return WtaClient.locate(n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null,
                Files.createDirectories(scratch.resolve("smhome")), uv).withTimeout(Duration.ofSeconds(120));
    }

    @FunctionalInterface
    interface UnitBody { void run(WtaAnnouncement a, Path unit, String shown) throws Exception; }

    private static WtaAnnouncement.Item item(WtaAnnouncement a, Path unit) {
        for (WtaAnnouncement.Inside d : a.inside()) for (WtaAnnouncement.Item i : d.items()) {
            if (i.path().equals(unit.toString())) return i;
        }
        throw new AssertionError("the unit is not listed: " + a.inside());
    }

    private static void git(Path cwd, String... args) throws Exception {
        List<String> argv = new ArrayList<>(List.of("-c", "user.name=t", "-c", "user.email=t@t"));
        argv.addAll(List.of(args));
        WtaStrictTest.git(cwd, argv.toArray(String[]::new));
    }

    /** R2H-C2.sh: a project with a ticket worktree whose home holds a pushed unit clone. */
    private static void unit(boolean onlyHere, UnitBody body) throws Exception {
        world(onlyHere ? "side-and-stash" : "control", (scratch, wt, unit) -> {
            if (onlyHere) {
                git(unit, "checkout", "-qb", "side");
                Files.writeString(unit.resolve("y"), "y\n");
                git(unit, "add", "y");
                git(unit, "commit", "-qm", "only here");
                git(unit, "checkout", "-q", "-");
                Files.writeString(unit.resolve("x"), "x\nz\n");
                git(unit, "stash", "-q");
            }
        }, body);
    }

    private static void world(String label, Setup setup, UnitBody body) throws Exception {
        String uv = WtaRealEngineTest.which("uv");
        if (uv == null || WtaRealEngineTest.which("git") == null) {
            System.out.println("    [SKIP] needs uv and git on PATH");
            return;
        }
        Path scratch = WtaFixtures.tmp("wta-mrc59-r2h-");
        try {
            Path proj = Files.createDirectories(scratch.resolve("proj"));
            git(proj, "init", "-q", "-b", "main");
            Files.writeString(proj.resolve(".gitignore"), ".skill-manager/\n");
            git(proj, "add", "-A");
            git(proj, "commit", "-qm", "a");
            Path wt = scratch.resolve("wt");
            git(proj, "worktree", "add", "-q", "-b", "ticket", wt.toString());
            Path origin = scratch.resolve("uorigin.git");
            git(scratch, "init", "-q", "--bare", "-b", "main", origin.toString());
            Path unit = wt.resolve(".skill-manager/skills/unit");
            Files.createDirectories(unit.getParent());
            Files.createDirectories(wt.resolve(".skill-manager/installed"));
            git(scratch, "clone", "-q", origin.toString(), unit.toString());
            Files.writeString(unit.resolve("x"), "x\n");
            git(unit, "add", "x");
            git(unit, "commit", "-qm", "x");
            git(unit, "push", "-q", "-u", "origin", "HEAD:main");
            setup.run(scratch, wt, unit);
            WtaClient client = client(scratch, uv);
            List<String> args = List.of("close-out", "--worktree", wt.toRealPath().toString());
            WtaResult r = client.run(args);
            assertTrue(r.announced(), "announced: " + r.toJson());
            WtaFixtures.Captured shown = WtaFixtures.capture(() -> WtaCommand.render(r, args));
            body.run(r.announcement().orElseThrow(), unit.toRealPath(), shown.err());
        } finally {
            WtaFixtures.delete(scratch);
        }
    }
}
