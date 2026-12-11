package dev.skillmanager.monorepo;

import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.effects.MonoRepoRemover;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.store.HomeCloseOut;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.MonoRepoCustody;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.ProvisionHomeCheckout;
import dev.skillmanager.store.SkillStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-22 (#507): mono-repo custody never deletes git work that exists nowhere
 * else. Each case is a sequence from the second manual pass
 * ({@code results/epic-monorepo-cache/manual-acceptance-2}, MAN2-1 to MAN2-3)
 * or the review of #498, run against a local bare remote, and each asserts
 * that the refused removal deleted nothing.
 */
public final class MonoRepoCustodyKeepsGitWorkTest {

    private static final String REPO = "acme";

    public static int run() throws Exception {
        return Tests.suite("MonoRepoCustodyKeepsGitWorkTest")

                // ---------------------------------------------------- MAN2-1

                .test("MAN2-1: the primary clone is not removed while a stash holds the only copy of an edit", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Files.writeString(primary.resolve("cli/main.py"), "print('stashme')\n");
                        MonoRepoFixture.git(primary, "stash", "-q");
                        String stash = MonoRepoFixture.git(primary, "rev-parse", "refs/stash").strip();

                        MonoRepoRemover.Outcome dry = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, true));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, dry.exitCode(),
                                "the dry run already says it would refuse: " + dry.detail());
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "uninstall refuses: " + refused.detail());
                        assertContains(refused.detail(), "no remote has", "naming the unpublished commits");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "nothing was removed");
                        assertEquals(stash, MonoRepoFixture.git(primary, "rev-parse", "refs/stash").strip(),
                                "and the stash is there");

                        // Control: with the stash gone there is nothing to lose, and it goes.
                        MonoRepoFixture.git(primary, "stash", "clear");
                        MonoRepoRemover.Outcome gone = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(0, gone.exitCode(), "no stash, nothing unpushed: removed: " + gone.detail());
                        assertFalse(Files.exists(primary), "the clone is gone");
                    }
                })

                .test("MAN2-1 at the git layer: every stash entry, not only the newest, is a local name", () -> {
                    Path tmp = Files.createTempDirectory("mono-stash-").toRealPath();
                    try {
                        Path work = MonoRepoFixture.commit(MonoRepoFixture.write(tmp.resolve("work"), REPO));
                        Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
                        MonoRepoFixture.git(tmp, "clone", "-q", bare.toString(), tmp.resolve("c").toString());
                        Path clone = tmp.resolve("c");
                        assertEquals(java.util.Optional.of(List.of()), GitOps.unpushedCommits(clone, 20),
                                "a fresh clone holds nothing of its own");
                        Files.writeString(clone.resolve("cli/main.py"), "print('older')\n");
                        MonoRepoFixture.git(clone, "stash", "-q");
                        String older = MonoRepoFixture.git(clone, "rev-parse", "refs/stash").strip();
                        Files.writeString(clone.resolve("cli/main.py"), "print('newer')\n");
                        MonoRepoFixture.git(clone, "stash", "-q");

                        List<GitOps.Tip> tips = GitOps.localTips(clone, true).orElseThrow();
                        assertTrue(tips.contains(new GitOps.Tip("stash@{1}", older)),
                                "the older entry is named stash@{1}: " + tips);
                        List<String> unpushed = GitOps.unpushedCommits(clone, 50).orElseThrow();
                        assertTrue(unpushed.contains(older.substring(0, 10)), "and counted as unpushed: " + unpushed);
                    } finally {
                        dev.skillmanager.shared.util.Fs.deleteRecursive(tmp);
                    }
                })

                // ---------------------------------------------------- MAN2-2

                .test("MAN2-2: a private clone holding a stash is not released", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore priv = f.childHome(f.root, "priv", Mode.PRIVATE, Holding.CLONE);
                        Path clone = MonoRepos.homeCheckout(priv, REPO);
                        Files.writeString(clone.resolve("cli/main.py"), "print('stashed in the clone')\n");
                        MonoRepoFixture.git(clone, "stash", "-q");

                        assertTrue(MonoRepoCustody.inspect(priv, REPO).blocked(), "custody sees the stash");
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(priv, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "repo release refuses: " + refused.detail());
                        assertContains(refused.detail(), "stash@{0}", "and names the stash");
                        assertTrue(Files.isDirectory(clone.resolve(".git")), "the clone is there");
                        assertTrue(MonoRepoFixture.git(clone, "stash", "list").contains("stash@{0}"), "with its stash");
                    }
                })

                .test("MAN2-2: a private clone holding a commit on another local branch is not released; pushing it releases", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore priv = f.childHome(f.root, "priv", Mode.PRIVATE, Holding.CLONE);
                        Path clone = MonoRepos.homeCheckout(priv, REPO);
                        MonoRepoFixture.git(clone, "switch", "-q", "-c", "side");
                        String side = commit(clone, "cli/side.txt", "side work\n");
                        MonoRepoFixture.git(clone, "switch", "-q", "-");

                        MonoRepoCustody.Custody custody = MonoRepoCustody.inspect(priv, REPO);
                        assertTrue(custody.blocked(), "custody sees the side branch: " + custody.detail());
                        assertContains(custody.detail(), "refs/heads/side", "and names it");
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(priv, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "repo release refuses: " + refused.detail());
                        assertTrue(GitOps.hasCommit(clone, side), "the commit is there");

                        // Control: pushed, the commit is held by the remote, and the clone may go.
                        MonoRepoFixture.git(clone, "push", "-q", "origin", "side");
                        MonoRepoRemover.Outcome released = quiet(() -> MonoRepoRemover.remove(priv, null, REPO, false));
                        assertEquals(0, released.exitCode(), "pushed: released: " + released.detail());
                        assertFalse(Files.exists(clone), "the clone is gone");
                    }
                })

                .test("MAN2-2: home close-out refuses a three-tier home whose side branch holds the only copy of a commit", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore t2 = f.childHome(f.root, "t2", Mode.SHARED, Holding.WORKTREE);
                        SkillStore t3 = f.childHome(t2, "t3", Mode.PRIVATE, Holding.CLONE);
                        Path clone = MonoRepos.homeCheckout(t3, REPO);
                        String before = MonoRepoFixture.head(clone);
                        MonoRepoFixture.git(clone, "switch", "-q", "-c", "side3");
                        String side = commit(clone, "cli/side3.txt", "t3 work\n");
                        MonoRepoFixture.git(clone, "checkout", "-q", "--detach", before);

                        HomeCloseOut.Verdict verdict = quiet(() -> HomeCloseOut.inspect(t3, t2));
                        assertFalse(verdict.safe(), "close-out refuses: " + HomeCloseOut.render(verdict));
                        assertContains(String.join("\n", HomeCloseOut.render(verdict)), "side3",
                                "naming the branch");
                        assertTrue(GitOps.hasCommit(clone, side), "and the commit is where it was");

                        // Control: merged into the parent, nothing exists only here.
                        Path mid = MonoRepos.homeCheckout(t2, REPO);
                        MonoRepoFixture.git(mid, "switch", "-q", "-c", MonoRepos.homeBranch(t2));
                        MonoRepoFixture.git(mid, "fetch", "-q", clone.toString(), "side3");
                        MonoRepoFixture.git(mid, "merge", "-q", "--ff-only", "FETCH_HEAD");
                        HomeCloseOut.Verdict accepted = quiet(() -> HomeCloseOut.inspect(t3, t2));
                        assertEquals(List.of(), accepted.blockedRepos(),
                                "the parent holds the commit now: " + HomeCloseOut.render(accepted));
                    }
                })

                .test("MAN2-2: a commit only HEAD's reflog holds (committed detached, then switched away) blocks a worktree home", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore child = f.childHome(f.root, "ticket", Mode.SHARED, Holding.WORKTREE);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        String before = MonoRepoFixture.head(worktree);
                        String lost = commit(worktree, "cli/detached.txt", "detached work\n");
                        MonoRepoFixture.git(worktree, "checkout", "-q", "--detach", before);

                        MonoRepoCustody.Custody custody = MonoRepoCustody.inspect(child, REPO);
                        assertTrue(custody.blocked(), "the reflog-only commit blocks: " + custody.detail());
                        assertContains(custody.detail(), lost.substring(0, 7), "and is named");
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(), "release refuses");
                        assertTrue(Files.isDirectory(worktree), "the worktree is there");
                    }
                })

                // ---------------------------------------------------- MAN2-3

                .test("MAN2-3: the primary is not removed while a moved child home's worktree still uses it", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore r2c = f.childHome(f.root, "r2c", Mode.SHARED, Holding.WORKTREE);
                        Path worktree = MonoRepos.homeCheckout(r2c, REPO);
                        String work = commit(worktree, "cli/childwork.txt", "child work\n");
                        Path moved = f.tmp.resolve("r2c-deleted");
                        Files.move(f.tmp.resolve("r2c"), moved);
                        Path movedTree = moved.resolve(".skill-manager").resolve(f.tmp.relativize(worktree)
                                .subpath(2, f.tmp.relativize(worktree).getNameCount()));
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);

                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "uninstall refuses: " + refused.detail());
                        assertContains(refused.detail(), worktree.toString(), "naming where git recorded the worktree");
                        assertContains(refused.detail(), "worktree repair", "and how to find it again");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "the primary is there");
                        assertEquals(work, MonoRepoFixture.head(movedTree), "and the moved home still reads its commit");
                    }
                })

                // ---------------------------------------------- review #498-1

                .test("#498-1: a declared cache dir matches at its declared path only; services/cache/.env is custody", () -> {
                    try (Fixture f = Fixture.create(MonoRepoFixture.MANIFEST + """

                            [[cache.dir]]
                            name = "cache"
                            path = "cache"
                            """)) {
                        f.install(f.root);
                        SkillStore child = f.childHome(f.root, "ticket", Mode.SHARED, Holding.WORKTREE);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        Files.writeString(primary.resolve(".git/info/exclude"), "cache/\n.env\n");
                        Files.createDirectories(worktree.resolve("cache"));
                        Files.writeString(worktree.resolve("cache/blob"), "generated\n");
                        Files.createDirectories(worktree.resolve("services/cache"));
                        Files.writeString(worktree.resolve("services/cache/.env"), "TOKEN=hand-written\n");

                        MonoRepoCustody.Custody custody = MonoRepoCustody.inspect(child, REPO);
                        // git reports the deeper directory whole: `cache/` matches it too.
                        assertEquals(List.of("services/cache/"), custody.ignored(),
                                "the declared root cache is generated; the same name deeper is not");
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(), "release refuses");
                        assertTrue(Files.isRegularFile(worktree.resolve("services/cache/.env")), "the file is there");
                    }
                })

                // ---------------------------------------------- review #498-2

                .test("#498-2: a git status that fails (corrupt index) makes custody refuse, never read clean", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore child = f.childHome(f.root, "ticket", Mode.SHARED, Holding.WORKTREE);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        Files.writeString(primary.resolve(".git/info/exclude"), ".env\n");
                        Files.writeString(worktree.resolve(".env"), "TOKEN=only-here\n");
                        Files.writeString(worktree.resolve("cli/main.py"), "print('edited')\n");
                        Path index = Path.of(MonoRepoFixture.git(worktree, "rev-parse", "--path-format=absolute",
                                "--git-path", "index").strip());
                        Files.writeString(index, "corrupt");

                        MonoRepoCustody.Custody custody = MonoRepoCustody.inspect(child, REPO);
                        assertTrue(custody.blocked(), "git cannot say, so custody refuses: " + custody.detail());
                        assertTrue(custody.unreadable() != null, "and says it cannot say");
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false, true));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(), "refused, even under --force");
                        assertEquals("TOKEN=only-here\n", Files.readString(worktree.resolve(".env")), "nothing was deleted");
                        assertEquals("print('edited')\n", Files.readString(worktree.resolve("cli/main.py")),
                                "the tracked edit either");

                        // The primary: the same.
                        Files.writeString(primary.resolve(".git/index"), "corrupt");
                        MonoRepoRemover.Outcome kept = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false, true));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, kept.exitCode(), "the primary is kept");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "and is there");
                    }
                })

                // ------------------------------- review of #511: R1 and R2

                .test("R1: git status that fails is never 'clean' at the source: hasWorktreeChanges throws, setAside refuses", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Files.writeString(primary.resolve("cli/main.py"), "print('uncommitted')\n");
                        poisonStatus(primary);
                        boolean threw = false;
                        try {
                            GitOps.hasWorktreeChanges(primary);
                        } catch (Exception unreadable) {
                            threw = true;
                        }
                        assertTrue(threw, "a failed git status is an exception, not 'no changes'");
                        GitOps.SetAside aside = GitOps.setAside(primary, "test");
                        assertFalse(aside.ok(), "setAside does not report a tree it could not read as clean");
                        assertEquals("print('uncommitted')\n", Files.readString(primary.resolve("cli/main.py")),
                                "the edit is there");
                    }
                })

                .test("R1: sync <repo> does not reset over an edit a failed git status could not show", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        String before = MonoRepoFixture.head(primary);
                        // Upstream moves to a commit whose manifest is refused: the
                        // path that used to `reset --hard` back to before.
                        Path work = f.tmp.resolve("work");
                        Files.writeString(work.resolve("skill-manager-repo.toml"), "[repo\nbroken = \n");
                        MonoRepoFixture.commit(work);
                        MonoRepoFixture.git(work, "push", "-q", f.bare.toString(), "HEAD:main");
                        Files.writeString(primary.resolve("cli/main.py"), "print('uncommitted')\n");
                        poisonStatus(primary);

                        quiet(() -> {
                            dev.skillmanager.commands.SyncCommand sync = new dev.skillmanager.commands.SyncCommand(f.root);
                            new picocli.CommandLine(sync).parseArgs(REPO, "--skip-mcp");
                            return sync.call();
                        });
                        assertEquals("print('uncommitted')\n", Files.readString(primary.resolve("cli/main.py")),
                                "the uncommitted edit survives");
                        assertEquals(before, MonoRepoFixture.head(primary), "and the checkout did not move");
                    }
                })

                .test("R1: a migration does not retire a checkout whose git status fails", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Files.writeString(primary.resolve("cli/main.py"), "print('uncommitted')\n");
                        poisonStatus(primary);
                        String blocked = dev.skillmanager.lifecycle.UnitSupersession.blockedFrom(f.root, REPO);
                        assertTrue(blocked != null, "retirement is blocked: git cannot say the checkout holds no work");
                        assertContains(blocked, "git", "and the reason names git");
                    }
                })

                .test("R1: the materializer reads a checkout whose git status fails as modified", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        // A record whose history is the checkout's own: only the
                        // working tree can answer "modified".
                        java.lang.reflect.Method digest = dev.skillmanager.bindings.ChildHomeMaterializer.class
                                .getDeclaredMethod("gitHistoryDigest", Path.class);
                        digest.setAccessible(true);
                        String history = (String) digest.invoke(null, primary);
                        assertTrue(history != null, "precondition: a history digest");
                        var record = new dev.skillmanager.bindings.ChildHomeMaterializer.MaterializationRecord(
                                1, REPO, "skill", "checkout", null, MonoRepoFixture.head(primary), null, null,
                                null, history, null, java.util.Map.of(), null);
                        Files.writeString(primary.resolve("cli/main.py"), "print('uncommitted')\n");
                        poisonStatus(primary);
                        java.lang.reflect.Method m = dev.skillmanager.bindings.ChildHomeMaterializer.class
                                .getDeclaredMethod("checkoutIsModified", Path.class,
                                        dev.skillmanager.bindings.ChildHomeMaterializer.MaterializationRecord.class);
                        m.setAccessible(true);
                        Object modified;
                        try {
                            modified = m.invoke(null, primary, record);
                        } catch (java.lang.reflect.InvocationTargetException failed) {
                            throw new AssertionError("asked, it threw instead of answering 'modified': "
                                    + failed.getCause(), failed.getCause());
                        }
                        assertEquals(Boolean.TRUE, modified, "unreadable is modified, as its javadoc says");
                    }
                })

                .test("R1: home sync refuses (never 'up to date') when the child's HEAD cannot be read, and says when status failed", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore child = f.childHome(f.root, "ticket", Mode.SHARED, Holding.WORKTREE);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        MonoRepoFixture.git(worktree, "switch", "-q", "-c", MonoRepos.homeBranch(child));
                        commit(worktree, "cli/child.txt", "child work\n");
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);

                        // status fails: the plan must not say "no uncommitted paths".
                        poisonStatus(primary);
                        MonoRepoCustody.RepoSync plan = MonoRepoCustody.syncToParent(child, f.root, true).get(0);
                        assertContains(plan.detail(), "git status failed", "the plan says it cannot count held paths: "
                                + plan.detail());
                        MonoRepoFixture.git(primary, "config", "--unset", "status.showUntrackedFiles");

                        // HEAD names an object that is not there.
                        Path head = Path.of(MonoRepoFixture.git(worktree, "rev-parse", "--path-format=absolute",
                                "--git-path", "HEAD").strip());
                        Files.writeString(head, "1234567890123456789012345678901234567890\n");
                        MonoRepoCustody.RepoSync sync = MonoRepoCustody.syncToParent(child, f.root, false).get(0);
                        assertEquals(MonoRepoCustody.SyncStatus.REFUSED, sync.status(),
                                "refused, not up to date: " + sync.detail());
                        assertTrue(MonoRepoCustody.inspect(child, REPO).blocked(), "and close-out is blocked");
                    }
                })

                .test("R2: a per-worktree ref (refs/worktree/*) holding the only copy of a commit keeps the worktree", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root);
                        SkillStore child = f.childHome(f.root, "ticket", Mode.SHARED, Holding.WORKTREE);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        String before = MonoRepoFixture.head(worktree);
                        String kept = commit(worktree, "cli/kept.txt", "kept only by a worktree ref\n");
                        MonoRepoFixture.git(worktree, "update-ref", "refs/worktree/keep", kept);
                        MonoRepoFixture.git(worktree, "checkout", "-q", "--detach", before);
                        MonoRepoFixture.git(worktree, "reflog", "expire", "--expire=now", "--all");

                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "repo release refuses: " + refused.detail());
                        assertContains(refused.detail(), "refs/worktree/keep", "naming the ref");
                        assertTrue(GitOps.hasCommit(worktree, kept), "the commit is there");
                    }
                })

                .runAll();
    }

    /**
     * Make {@code git status} (and only status) fail in {@code checkout}'s
     * repository while reset, merge and rev-parse still work: the failure
     * that lets a caller that reads "failed" as "clean" go on to destroy.
     * A corrupt index is not used here because git then refuses the reset
     * too, and the destructive half could not be seen.
     */
    private static void poisonStatus(Path checkout) throws IOException {
        MonoRepoFixture.git(checkout, "config", "status.showUntrackedFiles", "bogus");
    }

    /** Commit one file in {@code checkout} as it stands (a branch, or detached). Returns the commit. */
    private static String commit(Path checkout, String rel, String content) throws IOException {
        Files.writeString(checkout.resolve(rel), content);
        MonoRepoFixture.git(checkout, "add", "--", rel);
        MonoRepoFixture.git(checkout, "-c", "user.email=fixture@example.com", "-c", "user.name=fixture",
                "commit", "-q", "-m", "edit " + rel);
        return MonoRepoFixture.head(checkout);
    }

    private static final class Fixture implements AutoCloseable {
        final Path tmp;
        final Path bare;
        final TestHarness harness;
        final SkillStore root;

        private Fixture(Path tmp, Path bare, TestHarness harness) {
            this.tmp = tmp;
            this.bare = bare;
            this.harness = harness;
            this.root = harness.store();
        }

        static Fixture create() throws IOException {
            return create(null);
        }

        static Fixture create(String manifest) throws IOException {
            Path tmp = Files.createTempDirectory("mono-custody-").toRealPath();
            Path work = MonoRepoFixture.write(tmp.resolve("work"), REPO);
            if (manifest != null) Files.writeString(work.resolve("skill-manager-repo.toml"), manifest.formatted(REPO));
            MonoRepoFixture.commit(work);
            Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
            TestHarness harness = TestHarness.createIn(tmp.resolve("root-home"));
            return new Fixture(tmp, bare, harness);
        }

        /** A home below {@code parent} provisioned with {@code mode}. */
        SkillStore childHome(SkillStore parent, String name, Mode mode, Holding expected) throws IOException {
            SkillStore child = MonoRepoFixture.home(tmp.resolve(name).resolve(".skill-manager"));
            HomeProvenance.recordDescent(parent.root(), child.root());
            ProvisionHomeCheckout.Outcome done = ProvisionHomeCheckout.provision(parent, child, REPO, mode);
            if (done.holding() != expected) throw new IOException("expected " + expected + ", got " + done.holding());
            return child;
        }

        void install(SkillStore store) {
            try {
                quiet(() -> MonoRepoInstaller.install(store, null, "git+file://" + bare, null,
                        new MonoRepoInstaller.Options(true, false, false, false, false, false)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override public void close() { harness.close(); }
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
