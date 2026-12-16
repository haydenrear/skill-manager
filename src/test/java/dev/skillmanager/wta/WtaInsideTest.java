package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.WtaCommand;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;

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
 * MRC-57 item (9), reconciled with MRC-56 (#571): the engine lists everything inside a directory
 * a destructive verb deletes ({@code result.inside}); the Java client reads it strictly
 * ({@link WtaAnnouncement#inside()}) and renders it ({@link WtaCaseRendering#inside}) through
 * {@code skill-manager wta} ({@link WtaCommand#render}) and the RunWta receipt. Real engine
 * (this checkout's {@code wta/}), scratch repositories and homes only.
 */
public final class WtaInsideTest {

    public static int run() throws Exception {
        return Tests.suite("WtaInsideTest")

                .test("MRC-57: a nested home and its uncommitted work are listed by WtaCommand and the RunWta receipt; the printed confirm deletes them", () -> {
                    nested((client, parent, child) -> {
                        List<String> args = List.of("close-out", "--home", parent.toString());
                        WtaResult r = client.run(args);
                        assertTrue(r.announced(), "announced: " + r.toJson());
                        WtaAnnouncement a = r.announcement().orElseThrow();
                        assertTrue(a.inside() != null && !a.inside().isEmpty(), "inside decoded");
                        List<WtaAnnouncement.Item> items = new ArrayList<>();
                        for (WtaAnnouncement.Inside d : a.inside()) items.addAll(d.items());
                        assertTrue(items.stream().anyMatch(i -> i.kind().equals("home") && i.path().equals(child.toString())),
                                "the child home is listed: " + items);
                        WtaFixtures.Captured shown = WtaFixtures.capture(() ->
                                assertEquals(0, WtaCommand.render(r, args), "exit 0"));
                        assertContains(shown.err(), "-- deleted with it, each of these:", "the inside block");
                        assertContains(shown.err(), "home       " + child, "the child home");
                        assertContains(shown.err(), "untracked file(s)", "the child's work stands out");
                        assertFalse(shown.err().contains("note      deleted with"), "said once, not again as notes");
                        assertFalse(shown.err().contains("WTA-HOME-NESTED"), "the retired case is not met");

                        SkillEffect.RunWta e = new SkillEffect.RunWta(args);
                        EffectReceipt rec = WtaEffects.run(e, e.argv(), client, WtaCaseHandlers.defaultHandlers(), null);
                        assertEquals(EffectStatus.OK, rec.status(), "RunWta: announced is OK and halts");
                        assertContains(rec.errorMessage(), "home       " + child, "the receipt carries the listing");

                        List<String> self = new ArrayList<>(List.of("skill-manager", "wta"));
                        self.addAll(args);
                        List<String> lines = WtaCaseRendering.announcement(r, self);
                        List<String> argv = WtaStrictTest.shellSplit(lines.get(lines.size() - 1).strip());
                        WtaResult acted = client.run(argv.subList(2, argv.size()));
                        assertTrue(acted.ok(), "the printed confirm: " + acted.toJson());
                        assertFalse(Files.exists(child), "the listed child went with the confirmed digest");
                    });
                })

                .test("MRC-57: a unit checkout in a worktree's own home shows UNPUSHED and UNCOMMITTED; a change after the announcement is PLAN-CHANGED", () -> {
                    worktree((client, scratch, wt) -> {
                        Path origin = scratch.resolve("unit-origin.git");
                        WtaStrictTest.git(scratch, "init", "-q", "--bare", origin.toString());
                        Path unit = wt.resolve(".skill-manager/plugins/unit");
                        Files.createDirectories(unit.getParent());
                        WtaStrictTest.git(scratch, "clone", "-q", origin.toString(), unit.toString());
                        Files.writeString(unit.resolve("SKILL.md"), "v1\n");
                        WtaStrictTest.git(unit, "add", "SKILL.md");
                        commit(unit, "v1");
                        WtaStrictTest.git(unit, "push", "-q", "-u", "origin", "HEAD");
                        Files.writeString(unit.resolve("SKILL.md"), "v2\n");
                        commit(unit, "v2");
                        Files.writeString(unit.resolve("SKILL.md"), "v3\n");

                        List<String> args = List.of("close-out", "--worktree", wt.toString());
                        WtaResult r = client.run(args);
                        assertTrue(r.announced(), "announced: " + r.toJson());
                        WtaAnnouncement a = r.announcement().orElseThrow();
                        WtaAnnouncement.Item item = null;
                        for (WtaAnnouncement.Inside d : a.inside()) for (WtaAnnouncement.Item i : d.items()) {
                            if (i.path().equals(unit.toRealPath().toString())) item = i;
                        }
                        assertTrue(item != null, "the unit checkout is listed: " + a.inside());
                        assertEquals("repository", item.kind(), "kind");
                        assertEquals(1, item.unpushed(), "unpushed");
                        assertEquals(1, item.changes(), "changes");
                        assertEquals(1, a.insideAlarms(), "one item with alarms");
                        WtaFixtures.Captured shown = WtaFixtures.capture(() -> WtaCommand.render(r, args));
                        assertContains(shown.err(), "!! repository " + unit.toRealPath(), "marked");
                        assertContains(shown.err(), "!! 1 UNCOMMITTED change(s)", "uncommitted");
                        assertContains(shown.err(), "!! 1 UNPUSHED commit(s) (vs origin/", "unpushed");

                        commit(unit, "v3, after the announcement");
                        WtaResult late = client.run("close-out", "--worktree", wt.toString(), "--yes", "--plan", a.plan());
                        assertEquals(WtaResult.Outcome.REFUSED, late.outcome(), "refused: " + late.toJson());
                        assertEquals(WtaCase.PLAN_CHANGED, late.cases().get(0).wtaCase(), "PLAN-CHANGED");
                        assertTrue(Files.isDirectory(unit), "nothing deleted");
                    });
                })

                .test("MRC-57: a store inside with a worktree outside lists that outside user", () -> {
                    worktree((client, scratch, wt) -> {
                        Path store = wt.resolve("build/s.git");
                        Files.createDirectories(store.getParent());
                        WtaStrictTest.git(scratch, "init", "-q", "--bare", "-b", "main", store.toString());
                        Path seed = scratch.resolve("seed");
                        WtaStrictTest.git(scratch, "clone", "-q", store.toString(), seed.toString());
                        Files.writeString(seed.resolve("a"), "a\n");
                        WtaStrictTest.git(seed, "add", "a");
                        commit(seed, "a");
                        WtaStrictTest.git(seed, "push", "-q", "origin", "HEAD:main");
                        Path outside = scratch.resolve("outside");
                        WtaStrictTest.git(store, "worktree", "add", "-q", "-b", "side", outside.toString(), "main");
                        WtaResult r = client.run("close-out", "--worktree", wt.toString());
                        assertTrue(r.announced(), "announced: " + r.toJson());
                        List<String> lines = WtaCaseRendering.announcement(r, List.of("skill-manager", "wta", "close-out"));
                        String text = String.join("\n", lines);
                        assertContains(text, "USED BY 1 worktree(s) OUTSIDE", "the outside user stands out");
                        assertContains(text, "outside user: " + outside.toRealPath(), "and is named");
                    });
                })

                .test("MRC-57: result.inside is read strictly; absent is 'not listed', never 'nothing inside'", () -> {
                    String base = WtaStrictTest.announced("close-out", WtaStrictTest.FIVE, WtaStrictTest.INFO, "[]");
                    for (String[] bad : new String[][] {
                            {"null", "null"},
                            {"{}", "not a list"},
                            {"[{\"items\":[]}]", "no directory"},
                            {"[{\"directory\":\"/x\"}]", "no items list"},
                            {"[{\"directory\":\"/x\",\"items\":[{\"kind\":\"symlink\",\"path\":\"/x/l\"}]}]", "does not know"},
                            {"[{\"directory\":\"/x\",\"items\":[{\"kind\":\"home\"}]}]", "no path"},
                            {"[{\"directory\":\"/x\",\"items\":[{\"kind\":\"repository\",\"path\":\"/x/r\",\"changes\":\"2\"}]}]", "not a number"},
                            {"[{\"directory\":\"/x\",\"items\":[{\"kind\":\"store\",\"path\":\"/x/s\",\"users\":[{\"id\":\"u\"}]}]}]", "no path"}}) {
                        String doc = base.replace(",\"kept\":[]", ",\"inside\":" + bad[0] + ",\"kept\":[]");
                        try {
                            WtaResult r = WtaResult.decode(doc, 0, "close-out");
                            throw new AssertionError("expected DISAGREES for " + bad[0] + ", decoded " + r.outcome());
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.DISAGREES, e.failure(), bad[0] + ": " + e.getMessage());
                            assertContains(e.getMessage(), bad[1], bad[0]);
                        }
                    }
                    WtaResult absent = WtaResult.decode(base, 0, "close-out");
                    assertTrue(absent.announcement().orElseThrow().inside() == null, "absent: not listed");
                    WtaResult empty = WtaResult.decode(base.replace(",\"kept\":[]",
                            ",\"inside\":[{\"directory\":\"/w\",\"items\":[]}],\"kept\":[]"), 0, "close-out");
                    assertContains(String.join("\n", WtaCaseRendering.announcement(empty, null)),
                            "inside    /w: no git entry or home inside", "an empty directory says so");
                })
                .runAll();
    }

    private static void commit(Path repo, String msg) throws Exception {
        WtaStrictTest.git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qam", msg);
    }

    @FunctionalInterface
    interface NestedBody { void run(WtaClient client, Path parent, Path child) throws Exception; }

    @FunctionalInterface
    interface WorktreeBody { void run(WtaClient client, Path scratch, Path worktree) throws Exception; }

    private static WtaClient client(Path scratch, String uv) throws Exception {
        Path repo = WtaFixtures.repoRoot();
        return WtaClient.locate(n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null,
                Files.createDirectories(scratch.resolve("smhome")), uv).withTimeout(Duration.ofSeconds(120));
    }

    /** Home P with a checkout, and home C nested inside P's checkout with untracked work. */
    private static void nested(NestedBody body) throws Exception {
        String uv = WtaRealEngineTest.which("uv");
        if (uv == null || WtaRealEngineTest.which("git") == null) {
            System.out.println("    [SKIP] needs uv and git on PATH");
            return;
        }
        Path scratch = WtaFixtures.tmp("wta-mrc57-nested-");
        try {
            Path up = Files.createDirectories(scratch.resolve("upstream"));
            WtaStrictTest.git(up, "init", "-q", "-b", "main");
            Files.writeString(up.resolve("README.md"), "# repo\n");
            WtaStrictTest.git(up, "add", "-A");
            commit(up, "A");
            WtaClient client = client(scratch, uv);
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

    /** A scratch project repo with one linked worktree (a ticket worktree's layout). */
    private static void worktree(WorktreeBody body) throws Exception {
        String uv = WtaRealEngineTest.which("uv");
        if (uv == null || WtaRealEngineTest.which("git") == null) {
            System.out.println("    [SKIP] needs uv and git on PATH");
            return;
        }
        Path scratch = WtaFixtures.tmp("wta-mrc57-wt-");
        try {
            Path proj = Files.createDirectories(scratch.resolve("proj"));
            WtaStrictTest.git(proj, "init", "-q", "-b", "main");
            Files.writeString(proj.resolve(".gitignore"), ".skill-manager/\nbuild/\n");
            WtaStrictTest.git(proj, "add", "-A");
            commit(proj, "a");
            Path wt = scratch.resolve("wt");
            WtaStrictTest.git(proj, "worktree", "add", "-q", "-b", "ticket", wt.toString());
            body.run(client(scratch, uv), scratch.toRealPath(), wt.toRealPath());
        } finally {
            WtaFixtures.delete(scratch);
        }
    }
}
