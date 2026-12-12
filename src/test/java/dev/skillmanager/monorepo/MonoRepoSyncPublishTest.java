package dev.skillmanager.monorepo;

import dev.skillmanager._lib.fixtures.DepSpec;
import dev.skillmanager._lib.fixtures.UnitFixtures;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.commands.SyncCommand;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.effects.MonoRepoRemover;
import dev.skillmanager.model.SkillProject;
import dev.skillmanager.model.SkillProjectParser;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.project.MonoRepoPublisher;
import dev.skillmanager.project.ProjectMonoRepos;
import dev.skillmanager.project.PullRequestOpener;
import dev.skillmanager.project.UnitPublisher;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.HomeCloseOut;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.MonoRepoCustody;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.ProvisionHomeCheckout;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.lifecycle.UnitSupersession;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-12 (#475): a mono-repo syncs once, publishes as one commit, and moves
 * between homes by git. Every case runs against a local bare repository.
 */
public final class MonoRepoSyncPublishTest {

    private static final String REPO = "acme";

    public static int run() throws Exception {
        return Tests.suite("MonoRepoSyncPublishTest")

                // ------------------------------------------- inside a repository

                .test("GitOps: 'inside a repository' is a different question from 'is the repository root'", () -> {
                    try (Fixture f = Fixture.create()) {
                        Path member = f.work.resolve("skills/alpha");
                        assertTrue(GitOps.isGitRepo(f.work), "the checkout is a root");
                        assertFalse(GitOps.isGitRepo(member), "a member is not a root");
                        assertTrue(GitOps.isInsideRepo(member), "and is inside a repository");
                        assertEquals("skills/alpha", GitOps.pathInRepo(member), "at this path");
                        assertEquals("", GitOps.pathInRepo(f.work), "the root is at the empty path");
                        assertEquals(f.work.toRealPath(), GitOps.repoRoot(member).toRealPath(), "whose root is the checkout");
                        assertFalse(GitOps.isInsideRepo(f.tmp.resolve("nowhere")), "a missing directory is inside none");

                        String tree = GitOps.cleanSubtree(member).orElseThrow();
                        assertEquals(MonoRepoFixture.git(f.work, "rev-parse", "HEAD:skills/alpha").strip(), tree,
                                "a clean member's identity is its git tree");
                        assertTrue(GitOps.cleanSubtree(f.work).isEmpty(), "the root has a commit, not a subtree");
                        Files.writeString(member.resolve("SKILL.md"), "edited\n");
                        assertTrue(GitOps.cleanSubtree(member).isEmpty(), "an edited member has no clean identity");
                        assertTrue(GitOps.cleanSubtree(f.work.resolve("plugins/beta")).isPresent(),
                                "and the edit does not reach its sibling");
                    }
                })

                // ------------------------------------------------------ sync <repo>

                .test("sync <repo>: one checkout move, and members added, removed and changed are restated together", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Instant installedAt = new Instant(MonoRepos.record(f.root, REPO).orElseThrow().installedAt());
                        String upstream = f.upstream(work -> {
                            Files.writeString(work.resolve("cli/main.py"), "print('two')\n");
                            Files.writeString(work.resolve("skills/alpha/SKILL.md"),
                                    Files.readString(work.resolve("skills/alpha/SKILL.md")) + "\nmore\n");
                            MonoRepoFixture.skill(work.resolve("skills/delta"), "delta");
                            MonoRepoFixture.git(work, "rm", "-r", "-q", "plugins/beta");
                        });

                        Captured out = sync(f.root, REPO, "--skip-mcp");
                        assertEquals(0, out.rc, "sync <repo> succeeds: " + out.stderr + out.stdout);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        assertEquals(upstream, MonoRepoFixture.head(checkout), "the one checkout moved to upstream");
                        assertEquals(List.of("acme/alpha", "acme/delta"), names(MonoRepos.memberRecords(f.root, REPO)),
                                "beta is gone and delta appeared, in the same step");
                        for (InstalledUnit member : MonoRepos.memberRecords(f.root, REPO)) {
                            assertEquals(upstream, member.gitHash(), member.name() + " names the repository's commit");
                        }
                        InstalledUnit repo = MonoRepos.record(f.root, REPO).orElseThrow();
                        assertEquals(upstream, repo.gitHash(), "as does the repository's record");
                        assertEquals(installedAt.value, repo.installedAt(), "which keeps when it was installed");
                        assertTrue(new UnitStore(f.root).read("acme/beta").isEmpty(), "no record names the removed member");
                        assertTrue(Files.isDirectory(f.root.unitDir("acme/delta", UnitKind.SKILL)), "the new member loads");

                        // Nothing to do: nothing moves, nothing is restated differently.
                        Captured again = sync(f.root, REPO, "--skip-mcp");
                        assertEquals(0, again.rc, "a second sync is a no-op");
                        assertEquals(upstream, MonoRepoFixture.head(checkout), "and moves nothing");
                    }
                })

                .test("sync <repo> keeps the single-unit rules: held-back edits refuse it, --merge folds them in", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        String upstream = f.upstream(work ->
                                Files.writeString(work.resolve("cli/main.py"), "print('two')\n"));
                        Files.writeString(checkout.resolve("skills/alpha/notes.md"), "held back\n");

                        Captured refused = sync(f.root, REPO, "--skip-mcp");
                        assertTrue(refused.rc != 0, "an edited checkout is not moved without --merge");
                        assertEquals(f.head, MonoRepoFixture.head(checkout), "nothing moved");
                        assertEquals(f.head, new UnitStore(f.root).read("acme/alpha").orElseThrow().gitHash(),
                                "and no member record moved without the checkout");
                        assertEquals("held back\n", Files.readString(checkout.resolve("skills/alpha/notes.md")), "the edit stays");

                        Captured merged = sync(f.root, REPO, "--skip-mcp", "--merge");
                        assertEquals(0, merged.rc, "--merge carries the edit: " + merged.stderr + merged.stdout);
                        assertEquals("print('two')\n", Files.readString(checkout.resolve("cli/main.py")), "upstream arrived");
                        assertEquals("held back\n", Files.readString(checkout.resolve("skills/alpha/notes.md")),
                                "and the held-back edit is still there");
                        assertTrue(GitOps.isAncestor(checkout, upstream, "HEAD"), "on top of upstream");
                        String head = MonoRepoFixture.head(checkout);
                        for (InstalledUnit member : MonoRepos.memberRecords(f.root, REPO)) {
                            assertEquals(head, member.gitHash(), member.name() + " moved with the checkout");
                        }
                    }
                })

                .test("a member is never synced or pinned apart; the repository pins as a whole", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        String upstream = f.upstream(work ->
                                Files.writeString(work.resolve("skills/alpha/SKILL.md"), "two\n"));
                        assertEquals(0, sync(f.root, REPO, "--skip-mcp").rc, "at upstream");

                        Captured member = sync(f.root, "acme/alpha", "--skip-mcp", "--to", f.head);
                        assertTrue(member.rc != 0, "sync <repo>/<unit> --to is refused");
                        assertEquals(upstream, MonoRepoFixture.head(checkout), "and moves nothing");

                        Captured whole = sync(f.root, REPO, "--skip-mcp", "--to", f.head);
                        assertEquals(0, whole.rc, "sync <repo> --to pins the repository: " + whole.stderr + whole.stdout);
                        assertEquals(f.head, MonoRepoFixture.head(checkout), "the one checkout is at the pin");
                        for (InstalledUnit unit : MonoRepos.memberRecords(f.root, REPO)) {
                            assertEquals(f.head, unit.gitHash(), unit.name() + " is at the pin with it");
                        }
                        assertEquals(List.of("acme/alpha", "acme/beta"), names(MonoRepos.memberRecords(f.root, REPO)),
                                "the members are the pinned commit's");
                        assertEquals(null, MonoRepos.record(f.root, REPO).orElseThrow().checkout(),
                                "the repository record still says where its checkout is");
                    }
                })

                // ---------------------------------------------------------- publish

                .test("publish: source and two members go out as exactly ONE commit, staged by path", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-1");
                        Path checkout = MonoRepos.homeCheckout(child, REPO);
                        Files.writeString(checkout.resolve("cli/main.py"), "print('edited')\n");
                        Files.writeString(checkout.resolve("skills/alpha/SKILL.md"), "alpha edited\n");
                        Files.writeString(checkout.resolve("plugins/beta/skills/inner/SKILL.md"), "inner edited\n");
                        Files.writeString(checkout.resolve("scratch.txt"), "not part of the repository's units\n");
                        Files.createDirectories(checkout.resolve("cli/__pycache__"));
                        Files.writeString(checkout.resolve("cli/__pycache__/main.cpython-312.pyc"), "bytecode\n");
                        List<String> expected = List.of("cli/main.py", "plugins/beta/skills/inner/SKILL.md",
                                "skills/alpha/SKILL.md");

                        MonoRepoPublisher publisher = new MonoRepoPublisher(child, PullRequestOpener.none());
                        UnitPublisher.Result planned = quiet(() -> publisher.publish(REPO,
                                new UnitPublisher.Options("T-1", null, null, null, false, true, null), "T-1", List.of()));
                        assertEquals(UnitPublisher.Status.PLANNED, planned.status(), "a dry run plans");
                        assertEquals(expected, sorted(planned.paths()), "and names exactly the paths");
                        assertEquals(f.head, MonoRepoFixture.head(checkout), "committing nothing");
                        assertEquals("", MonoRepoFixture.git(f.bare, "branch", "--list", "skill/*").strip(), "and pushing nothing");

                        UnitPublisher.Result done = quiet(() -> publisher.publish(REPO,
                                new UnitPublisher.Options("T-1", "one change", null, null, false, false, null),
                                "T-1", List.of()));
                        assertTrue(done.ok(), "published: " + done.detail());
                        assertEquals(expected, sorted(done.paths()), "the commit is what the dry run promised");
                        // MRC-18 (#500): the branch is slugged, so ticket T-1 publishes
                        // skill/t-1-acme. These cases asked the remote for skill/T-1-acme,
                        // which a case-insensitive disk answers from the loose ref file and
                        // a case-sensitive one (the ubuntu runner) does not. The full ref
                        // name is asked for, and the name is checked as git lists it.
                        assertEquals(UnitPublisher.branchFor("T-1", REPO), "skill/t-1-acme", "the ticket is slugged");
                        assertEquals("skill/t-1-acme", MonoRepoFixture.git(f.bare, "for-each-ref",
                                "--format=%(refname:short)", "refs/heads/skill").strip(), "one branch, by that name");
                        String pushed = MonoRepoFixture.git(f.bare, "rev-parse", "refs/heads/skill/t-1-acme").strip();
                        assertEquals(done.commit(), pushed, "the branch on the remote is the commit");
                        assertEquals("1", MonoRepoFixture.git(f.bare, "rev-list", "--count", f.head + ".." + pushed).strip(),
                                "exactly one new commit");
                        assertEquals(expected, sorted(List.of(MonoRepoFixture.git(f.bare, "show", "--name-only",
                                "--format=", pushed).strip().split("\n"))), "holding all three paths and nothing else");
                        assertContains(MonoRepoFixture.git(checkout, "status", "--porcelain"), "scratch.txt",
                                "a path outside the source and member roots is left uncommitted");
                        for (InstalledUnit member : MonoRepos.memberRecords(child, REPO)) {
                            assertEquals(pushed, member.gitHash(), member.name() + " names the published commit");
                        }
                        assertEquals(f.head, MonoRepoFixture.head(MonoRepos.homeCheckout(f.root, REPO)),
                                "the parent's checkout did not move");
                    }
                })

                .test("unit publish <repo>/<unit> is the same one-commit publish; nothing to publish says so", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitPublisher publisher = new UnitPublisher(f.root, PullRequestOpener.none());
                        UnitPublisher.Result nothing = quiet(() -> publisher.publish("acme/alpha",
                                new UnitPublisher.Options("T-2", null, null, null, false, false, null)));
                        assertEquals(UnitPublisher.Status.NOTHING_TO_PUBLISH, nothing.status(),
                                "an unedited repository makes no commit");
                        assertEquals("", MonoRepoFixture.git(f.bare, "branch", "--list", "skill/*").strip(), "and pushes none");
                        assertEquals(f.head, MonoRepoFixture.head(MonoRepos.homeCheckout(f.root, REPO)), "and moves nothing");

                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Files.writeString(checkout.resolve("skills/alpha/SKILL.md"), "alpha edited\n");
                        Files.writeString(checkout.resolve("cli/main.py"), "print('with it')\n");
                        UnitPublisher.Result done = quiet(() -> publisher.publish("acme/alpha",
                                new UnitPublisher.Options("T-2", null, null, null, false, false, null)));
                        assertTrue(done.ok(), "published: " + done.detail());
                        assertEquals(UnitKind.REPO, done.unitKind(), "the repository is what was published");
                        assertEquals(List.of("cli/main.py", "skills/alpha/SKILL.md"), sorted(done.paths()),
                                "the member and the source its edit goes with, in one commit");
                        assertEquals("1", MonoRepoFixture.git(f.bare, "rev-list", "--count",
                                f.head + "..refs/heads/skill/t-2-acme").strip(), "one commit on one branch");
                    }
                })

                .test("repo publish: the command, --dry-run and a missing ticket", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Files.writeString(MonoRepos.homeCheckout(f.root, REPO).resolve("cli/main.py"), "print('x')\n");
                        RepoCommand.PublishCmd dry = new RepoCommand.PublishCmd(f.root, PullRequestOpener.none());
                        new picocli.CommandLine(dry).parseArgs(REPO, "--ticket", "T-3", "--dry-run", "--json");
                        Captured out = capture(dry);
                        assertEquals(0, out.rc, "dry run exits 0: " + out.stderr);
                        assertContains(out.stdout, "\"paths\":[\"cli/main.py\"]", "and lists the commit's paths");
                        assertContains(out.stdout, "\"status\":\"planned\"", "as a plan");

                        RepoCommand.PublishCmd unknown = new RepoCommand.PublishCmd(f.root, PullRequestOpener.none());
                        new picocli.CommandLine(unknown).parseArgs("absent", "--ticket", "T-3");
                        assertEquals(RepoCommand.UNKNOWN_NAME_EXIT_CODE, capture(unknown).rc, "an unknown repository exits 2");
                    }
                })

                // ---------------------------------------------------- between homes

                .test("between homes: close-out is refused over unmerged branch commits, home sync merges them, then it is accepted", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-2");
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        assertFalse(MonoRepoCustody.inspect(child, REPO).blocked(), "an untouched worktree loses nothing");

                        // Held-back edits block.
                        Files.writeString(worktree.resolve("skills/alpha/SKILL.md"), "alpha in the ticket\n");
                        MonoRepoCustody.Custody dirty = MonoRepoCustody.inspect(child, REPO);
                        assertTrue(dirty.blocked(), "uncommitted edits would be lost");
                        assertEquals(List.of("skills/alpha/SKILL.md"), dirty.dirty(), "and are named");

                        // Published: the branch is on the remote, and the parent still lacks the commit.
                        UnitPublisher.Result done = quiet(() -> new MonoRepoPublisher(child, PullRequestOpener.none())
                                .publish(REPO, new UnitPublisher.Options("T-4", null, null, null, false, false, null),
                                        "T-4", List.of()));
                        assertTrue(done.ok(), "published: " + done.detail());
                        assertEquals(MonoRepos.homeBranch(child), GitOps.currentBranch(worktree),
                                "an edited child is on the branch named for its home");
                        MonoRepoCustody.Custody ahead = MonoRepoCustody.inspect(child, REPO);
                        assertTrue(ahead.blocked(), "pushed and unmerged still blocks");
                        assertEquals(1, ahead.ahead().size(), "one commit the parent lacks");
                        assertContains(ahead.remedy(), "home sync", "the remedy is the merge");
                        HomeCloseOut.Verdict refused = quiet(() -> HomeCloseOut.inspect(child, f.root));
                        assertFalse(refused.safe(), "home close-out refuses");
                        assertEquals(1, refused.blockedRepos().size(), "over the one checkout");
                        assertContains(String.join("\n", HomeCloseOut.render(refused)), "repo:acme", "and says which");
                        assertTrue(MonoRepoCustody.releaseRefusal(child, REPO).isPresent(), "so the worktree is not removed");

                        // A dry run plans and changes nothing.
                        List<MonoRepoCustody.RepoSync> plan = MonoRepoCustody.syncToParent(child, f.root, true);
                        assertEquals(MonoRepoCustody.SyncStatus.PLANNED, plan.get(0).status(), "planned");
                        assertEquals(f.head, MonoRepoFixture.head(primary), "the parent did not move");

                        List<MonoRepoCustody.RepoSync> merged = MonoRepoCustody.syncToParent(child, f.root, false);
                        assertEquals(MonoRepoCustody.SyncStatus.MERGED, merged.get(0).status(),
                                "merged: " + merged.get(0).detail());
                        assertEquals(done.commit(), MonoRepoFixture.head(primary), "the parent's checkout holds the commit");
                        assertEquals("main", GitOps.currentBranch(primary), "on its own branch");
                        assertEquals(done.commit(), new UnitStore(f.root).read("acme/alpha").orElseThrow().gitHash(),
                                "and its member records moved with it");
                        assertEquals(MonoRepoCustody.SyncStatus.UP_TO_DATE,
                                MonoRepoCustody.syncToParent(child, f.root, false).get(0).status(), "a second sync is a no-op");
                        assertEquals(MonoRepoCustody.SyncStatus.SKIPPED,
                                MonoRepoCustody.syncToParent(f.root, child, false).get(0).status(),
                                "the other direction merges nothing");

                        HomeCloseOut.Verdict accepted = quiet(() -> HomeCloseOut.inspect(child, f.root));
                        assertEquals(List.of(), accepted.blockedRepos(), "nothing of the checkout would be lost now");
                        assertTrue(accepted.safe(), "home close-out accepts: " + HomeCloseOut.render(accepted));
                    }
                })

                .test("home sync: a detached parent that receives a merge goes onto its own branch; conflicts abort", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore project = f.worktreeHome(f.root, "project");
                        SkillStore ticket = f.worktreeHome(project, "ticket-3");
                        Path mid = MonoRepos.homeCheckout(project, REPO);
                        Path leaf = MonoRepos.homeCheckout(ticket, REPO);
                        assertEquals(null, GitOps.currentBranch(mid), "the parent starts detached");
                        f.commitIn(leaf, ticket, "skills/alpha/SKILL.md", "from the ticket\n");

                        MonoRepoCustody.RepoSync merged = MonoRepoCustody.syncToParent(ticket, project, false).get(0);
                        assertEquals(MonoRepoCustody.SyncStatus.MERGED, merged.status(), merged.detail());
                        assertEquals(MonoRepos.homeBranch(project), GitOps.currentBranch(mid),
                                "receiving a merge put the parent on the branch named for its home");
                        assertEquals(MonoRepoFixture.head(leaf), MonoRepoFixture.head(mid), "holding the ticket's commit");
                        assertTrue(MonoRepoCustody.inspect(project, REPO).blocked(),
                                "so the parent's own close-out is now held to the same rule");
                        assertFalse(MonoRepoCustody.inspect(ticket, REPO).blocked(), "and the ticket's is clear");

                        // A conflict: both sides edit one line.
                        f.commitIn(mid, project, "cli/main.py", "print('parent')\n");
                        f.commitIn(leaf, ticket, "cli/main.py", "print('ticket')\n");
                        String before = MonoRepoFixture.head(mid);
                        MonoRepoCustody.RepoSync conflict = MonoRepoCustody.syncToParent(ticket, project, false).get(0);
                        assertEquals(MonoRepoCustody.SyncStatus.CONFLICTED, conflict.status(), conflict.detail());
                        assertTrue(conflict.unresolved(), "a conflict is unresolved");
                        assertEquals(before, MonoRepoFixture.head(mid), "the parent is as it was");
                        assertEquals("", MonoRepoFixture.git(mid, "status", "--porcelain").strip(), "with no merge left open");
                        assertTrue(MonoRepoCustody.inspect(ticket, REPO).blocked(), "and the ticket is still unmerged");
                    }
                })

                // ---------------------------------------------------------- removal

                .test("removing a home's mono-repo removes its git worktree and never the primary; the primary outlives its worktrees", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-4");
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);

                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "the primary is not removed while a worktree of it exists");
                        assertContains(refused.detail(), "git worktree(s) of it exist", "and says why");
                        assertContains(refused.detail(), worktree.toString(), "naming the worktree");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "nothing was changed");
                        assertEquals(2, MonoRepos.memberRecords(f.root, REPO).size(), "its records are intact");

                        // Generated bytecode is not custody, and does not keep the worktree.
                        Files.createDirectories(worktree.resolve("cli/__pycache__"));
                        Files.writeString(worktree.resolve("cli/__pycache__/main.cpython-312.pyc"), "bytecode\n");
                        MonoRepoRemover.Outcome released = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(0, released.exitCode(), "the child lets go: " + released.detail());
                        assertFalse(Files.exists(worktree), "its git worktree is gone");
                        assertFalse(MonoRepoFixture.git(primary, "worktree", "list").contains(worktree.toString()),
                                "and pruned from the primary");
                        assertFalse(MonoRepos.isInstalled(child, REPO), "with every record");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "the primary clone is untouched");
                        assertEquals(f.head, MonoRepoFixture.head(primary), "at its commit");

                        // Commits no remote has: refused, then pushed and accepted.
                        f.commitIn(primary, null, "cli/main.py", "print('local')\n");
                        MonoRepoRemover.Outcome unpushed = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, unpushed.exitCode(), "unpushed commits refuse it");
                        assertContains(unpushed.detail(), "no remote has", "and says so");
                        MonoRepoFixture.git(primary, "push", "-q", "origin", "HEAD:main");

                        MonoRepoRemover.Outcome gone = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(0, gone.exitCode(), "pushed, the primary is removed: " + gone.detail());
                        assertFalse(Files.exists(primary), "the primary clone is gone");
                        assertFalse(MonoRepos.isInstalled(f.root, REPO), "and so is the repository's record");
                        assertEquals(List.of(), MonoRepos.memberRecords(f.root, REPO), "and every member's");
                    }
                })

                // ---------------------------------------------- MRC-17 (#496)

                .test("MRC-17: an ignored file somebody wrote keeps the worktree and the clone; generated output does not; --force deletes and names it", () -> {
                    // pr-489 #2. Custody asked git what was uncommitted and
                    // what was unpushed. An ignored file is neither, and
                    // `git worktree remove` and a recursive delete both take it.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-17");
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        Files.writeString(primary.resolve(".git/info/exclude"),
                                ".env\nlocal/\nnode_modules/\ntarget/\n*.pyc\n__pycache__/\n");
                        Files.writeString(worktree.resolve(".env"), "TOKEN=only-on-this-machine\n");
                        Files.createDirectories(worktree.resolve("local"));
                        Files.writeString(worktree.resolve("local/notes.md"), "hand written\n");
                        Files.createDirectories(worktree.resolve("node_modules/dep"));
                        Files.writeString(worktree.resolve("node_modules/dep/index.js"), "generated\n");
                        Files.createDirectories(worktree.resolve("cli/target"));
                        Files.writeString(worktree.resolve("cli/target/out.jar"), "generated\n");
                        Files.createDirectories(worktree.resolve(".moon/cache"));
                        Files.writeString(worktree.resolve(".moon/cache/blob"), "generated\n");
                        Files.createDirectories(worktree.resolve("cli/__pycache__"));
                        Files.writeString(worktree.resolve("cli/__pycache__/main.cpython-312.pyc"), "bytecode\n");

                        MonoRepoCustody.Custody custody = MonoRepoCustody.inspect(child, REPO);
                        assertEquals(List.of(".env", "local/"), sorted(custody.ignored()),
                                "the authored files are counted; generated output is not");
                        assertTrue(custody.blocked(), "and they block: close-out reads this");
                        assertContains(custody.detail(), ".env", "the detail names them");

                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(), "the worktree is not removed");
                        assertContains(refused.detail(), ".env", "the refusal names the file");
                        assertContains(refused.detail(), "--force", "and the override");
                        assertEquals("TOKEN=only-on-this-machine\n", Files.readString(worktree.resolve(".env")), "the file is there");
                        assertTrue(MonoRepos.isInstalled(child, REPO), "and so is every record");
                        assertEquals(2, MonoRepos.memberRecords(child, REPO).size(), "members included");

                        MonoRepoRemover.Outcome forced = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false, true));
                        assertEquals(0, forced.exitCode(), "--force removes it: " + forced.detail());
                        assertContains(forced.detail(), "--force deleted 2 ignored path(s)", "saying what it deleted");
                        assertContains(forced.detail(), ".env", "by name");
                        assertContains(forced.detail(), "local/", "each of them");
                        assertFalse(Files.exists(worktree), "the worktree is gone");

                        // The primary clone is deleted outright: the same rule.
                        Files.writeString(primary.resolve(".env"), "TOKEN=primary\n");
                        MonoRepoRemover.Outcome kept = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, kept.exitCode(), "the primary is kept");
                        assertContains(kept.detail(), ".env", "for the same file");
                        assertTrue(Files.isRegularFile(primary.resolve(".env")), "which is still there");
                        // --force never overrides work git does know about.
                        Files.writeString(primary.resolve("cli/main.py"), "print('uncommitted')\n");
                        MonoRepoRemover.Outcome dirty = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false, true));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, dirty.exitCode(), "an uncommitted edit still refuses under --force");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "nothing was removed");
                    }
                })

                .test("MRC-17: a checkout that is not a readable git repository is refused, not deleted", () -> {
                    // pr-489 #1. "git cannot answer" used to read as "nothing to lose".
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-18");
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);

                        // The child's worktree loses its link to the clone.
                        Files.writeString(worktree.resolve(".git"), "gitdir: /nowhere/at/all\n");
                        Files.writeString(worktree.resolve("work.txt"), "hours of work\n");
                        MonoRepoCustody.Custody custody = MonoRepoCustody.inspect(child, REPO);
                        assertTrue(custody.blocked(), "an unreadable checkout blocks close-out");
                        assertContains(custody.detail(), "not a readable git repository", "and says why");
                        MonoRepoRemover.Outcome refused = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false, true));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(), "refused, even under --force");
                        assertEquals("hours of work\n", Files.readString(worktree.resolve("work.txt")), "nothing was deleted");
                        assertEquals(2, MonoRepos.memberRecords(child, REPO).size(), "and no member was unprojected first");

                        // The operator looks, removes the directory, and the records then go.
                        dev.skillmanager.shared.util.Fs.deleteRecursive(worktree);
                        MonoRepoFixture.git(primary, "worktree", "prune");
                        MonoRepoRemover.Outcome dropped = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(0, dropped.exitCode(), "with no directory there is nothing to lose: " + dropped.detail());
                        assertFalse(MonoRepos.isInstalled(child, REPO), "the records are dropped");

                        // The primary clone with a damaged .git.
                        dev.skillmanager.shared.util.Fs.deleteRecursive(primary.resolve(".git"));
                        MonoRepoRemover.Outcome kept = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.REFUSED_EXIT_CODE, kept.exitCode(), "the primary is not deleted");
                        assertContains(kept.detail(), "not a readable git repository", "and says why");
                        assertTrue(Files.isRegularFile(primary.resolve("cli/main.py")), "its files are there");
                        assertTrue(MonoRepos.isInstalled(f.root, REPO), "and its records");
                        try {
                            MonoRepoCustody.release(f.root, REPO, true);
                            throw new AssertionError("release deleted a directory custody could not read");
                        } catch (IOException expected) {
                            assertContains(expected.getMessage(), "not a readable git repository", "the same decision");
                        }
                        assertTrue(Files.isRegularFile(primary.resolve("cli/main.py")), "still there");
                    }
                })

                .test("MRC-17: the store-removal effect never deletes a mono-repo's checkout", () -> {
                    // pr-487 #1. Only the commands refused; a program built for
                    // the repository's own name deleted the checkout unasked.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Files.writeString(primary.resolve("cli/main.py"), "print('uncommitted work')\n");

                        quiet(() -> {
                            try {
                                return new dev.skillmanager.effects.LiveInterpreter(f.root, null).run(
                                        dev.skillmanager.app.RemoveUseCase.buildProgram(f.root, null, REPO,
                                                List.of(), false));
                            } catch (Exception refusedAtBuild) {
                                return null;
                            }
                        });

                        assertTrue(Files.isDirectory(primary.resolve(".git")), "the checkout is still a repository");
                        assertEquals("print('uncommitted work')\n", Files.readString(primary.resolve("cli/main.py")),
                                "with the work in it");
                        assertTrue(MonoRepos.isInstalled(f.root, REPO), "and the repository's record");
                        assertEquals(2, MonoRepos.memberRecords(f.root, REPO).size(), "and its members'");
                    }
                })

                .test("MRC-17: a rejected push says the commit is kept and unpublished, and publishing again pushes that one commit", () -> {
                    // pr-489 #7.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-19");
                        Path checkout = MonoRepos.homeCheckout(child, REPO);
                        Files.writeString(checkout.resolve("skills/alpha/SKILL.md"), "alpha edited\n");
                        Path hook = f.bare.resolve("hooks/pre-receive");
                        Files.createDirectories(hook.getParent());
                        Files.writeString(hook, "#!/bin/sh\necho 'policy says no' >&2\nexit 1\n");
                        hook.toFile().setExecutable(true);

                        MonoRepoPublisher publisher = new MonoRepoPublisher(child, PullRequestOpener.none());
                        UnitPublisher.Options opts = new UnitPublisher.Options("T-19", null, null, null, false, false, null);
                        UnitPublisher.Result rejected = quiet(() -> publisher.publish(REPO, opts, "T-19", List.of()));
                        assertEquals(UnitPublisher.Status.PUSH_REJECTED, rejected.status(), "the push is rejected");
                        String commit = MonoRepoFixture.head(checkout);
                        String branch = MonoRepos.homeBranch(child);
                        assertTrue(!f.head.equals(commit), "the commit was made");
                        assertEquals(branch, GitOps.currentBranch(checkout), "and is kept on the home's branch");
                        assertEquals("", MonoRepoFixture.git(f.bare, "branch", "--list", "skill/*").strip(), "the remote has nothing");
                        for (InstalledUnit member : MonoRepos.memberRecords(child, REPO)) {
                            assertEquals(commit, member.gitHash(), member.name() + " names the checkout's commit");
                        }
                        assertContains(rejected.detail(), "is kept on " + branch, "the result says the commit is kept");
                        assertContains(rejected.detail(), "records name it", "that the records name it");
                        assertContains(rejected.detail(), "no remote has it", "that it is on no remote");
                        assertContains(rejected.detail(), "repo publish " + REPO + " --ticket T-19",
                                "and the command that pushes it again");
                        assertContains(rejected.detail(), "policy says no", "with what the remote said");

                        Files.delete(hook);
                        UnitPublisher.Result again = quiet(() -> publisher.publish(REPO, opts, "T-19", List.of()));
                        assertTrue(again.ok(), "the second publish goes out: " + again.detail());
                        assertEquals(commit, MonoRepoFixture.head(checkout), "without making a second commit");
                        assertEquals(commit, MonoRepoFixture.git(f.bare, "rev-parse", "refs/heads/skill/t-19-acme").strip(),
                                "the remote branch is the commit that was kept");
                        assertEquals("1", MonoRepoFixture.git(f.bare, "rev-list", "--count",
                                f.head + "..refs/heads/skill/t-19-acme").strip(), "exactly one commit");
                    }
                })

                .test("MRC-17: a member that cannot leave the lock stops the removal, with every record and lock row kept", () -> {
                    // pr-489 #3. It used to be logged, and its records dropped anyway.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path lock = dev.skillmanager.lock.UnitsLockReader.defaultPath(f.root);
                        assertTrue(dev.skillmanager.lock.UnitsLockReader.read(lock).get("acme/alpha").isPresent(),
                                "the install locked alpha");
                        Path jam = jamLock(lock);

                        MonoRepoRemover.Outcome stopped = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(MonoRepoRemover.FAILED_EXIT_CODE, stopped.exitCode(), "the removal stops: " + stopped.detail());
                        assertContains(stopped.detail(), "acme/alpha", "naming the member");
                        assertContains(stopped.detail(), "is still installed", "what is left");
                        assertContains(stopped.detail(), "repo release " + REPO, "and the command that finishes it");
                        assertTrue(MonoRepos.isInstalled(f.root, REPO), "the repository's record is kept");
                        assertEquals(2, MonoRepos.memberRecords(f.root, REPO).size(), "with every member's");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "and the checkout");
                        for (String member : List.of("acme/alpha", "acme/beta")) {
                            assertTrue(dev.skillmanager.lock.UnitsLockReader.read(lock).get(member).isPresent(),
                                    "the lock still lists " + member + ", as installed/ does");
                        }

                        dev.skillmanager.shared.util.Fs.deleteRecursive(jam);
                        MonoRepoRemover.Outcome gone = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(0, gone.exitCode(), "running it again finishes: " + gone.detail());
                        assertFalse(MonoRepos.isInstalled(f.root, REPO), "no record is left");
                        for (String member : List.of("acme/alpha", "acme/beta")) {
                            assertTrue(dev.skillmanager.lock.UnitsLockReader.read(lock).get(member).isEmpty(),
                                    "and no lock row for " + member);
                        }
                    }
                })

                .test("MRC-17: a checkout that cannot be deleted after its members left leaves the lock agreeing with the records", () -> {
                    // pr-489 #3, second half: release() throwing after the unprojection loop.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path lock = dev.skillmanager.lock.UnitsLockReader.defaultPath(f.root);
                        java.io.File locked = primary.resolve("cli").toFile();
                        assertTrue(locked.setWritable(false, false), "the directory is made read-only");
                        try {
                            MonoRepoRemover.Outcome stopped = quiet(() -> MonoRepoRemover.remove(f.root, null, REPO, false));
                            assertEquals(MonoRepoRemover.FAILED_EXIT_CODE, stopped.exitCode(), "the removal fails: " + stopped.detail());
                            assertContains(stopped.detail(), "could not be removed", "saying the checkout is the cause");
                            assertContains(stopped.detail(), "repo release " + REPO, "and the command that finishes it");
                            assertTrue(MonoRepos.isInstalled(f.root, REPO), "the repository is still recorded");
                            assertEquals(2, MonoRepos.memberRecords(f.root, REPO).size(), "with its members");
                            for (String member : List.of("acme/alpha", "acme/beta")) {
                                assertTrue(dev.skillmanager.lock.UnitsLockReader.read(lock).get(member).isPresent(),
                                        "and the lock lists " + member + " again");
                            }
                        } finally {
                            locked.setWritable(true, false);
                        }
                    }
                })

                .test("MRC-17: sync does not drop the record of a leaving member it could not unproject", () -> {
                    // pr-489 #3, the reconcile half.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Path lock = dev.skillmanager.lock.UnitsLockReader.defaultPath(f.root);
                        String upstream = f.upstream(work -> MonoRepoFixture.git(work, "rm", "-r", "-q", "plugins/beta"));
                        Path jam = jamLock(lock);

                        Captured failed = sync(f.root, REPO, "--skip-mcp");
                        assertTrue(failed.rc != 0, "the sync fails");
                        assertContains(failed.stdout + failed.stderr, "acme/beta", "naming the member");
                        assertTrue(new UnitStore(f.root).read("acme/beta").isPresent(), "its record is kept");
                        assertTrue(dev.skillmanager.lock.UnitsLockReader.read(lock).get("acme/beta").isPresent(),
                                "beside its lock row");
                        assertEquals(f.head, MonoRepoFixture.head(checkout), "and the checkout was put back");
                        assertEquals(f.head, MonoRepos.record(f.root, REPO).orElseThrow().gitHash(),
                                "where the repository's record says it is");

                        dev.skillmanager.shared.util.Fs.deleteRecursive(jam);
                        Captured done = sync(f.root, REPO, "--skip-mcp");
                        assertEquals(0, done.rc, "the next sync finishes: " + done.stderr + done.stdout);
                        assertEquals(upstream, MonoRepoFixture.head(checkout), "at upstream");
                        assertTrue(new UnitStore(f.root).read("acme/beta").isEmpty(), "with the member gone");
                        assertTrue(dev.skillmanager.lock.UnitsLockReader.read(lock).get("acme/beta").isEmpty(),
                                "from the lock too");
                    }
                })

                .test("MRC-17: repo show reports records that name another commit than the checkout, with the command", () -> {
                    // pr-489 #8. The state a refused manifest leaves when the checkout cannot be put back.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        assertFalse(String.join("\n", problems(f.root)).contains("its checkout is at"),
                                "records and checkout agree after an install");
                        f.commitIn(primary, null, "cli/main.py", "print('moved without its records')\n");
                        String at = MonoRepoFixture.head(primary);
                        String shown = String.join("\n", problems(f.root));
                        assertContains(shown, "name commit " + f.head.substring(0, 8), "the commit the records name");
                        assertContains(shown, "its checkout is at " + at.substring(0, 8), "the commit the checkout is at");
                        assertContains(shown, "sync " + REPO, "and the command that restates them");
                        MonoRepos.restateFromCheckout(f.root, REPO);
                        assertFalse(String.join("\n", problems(f.root)).contains("its checkout is at"),
                                "restated, it is no longer a problem");
                    }
                })

                .test("MRC-17 pin: home sync into a PROJECT checkout refuses a dirty tree and merges onto the developer's branch when it is clean", () -> {
                    // pr-489 #4, deferred. Whole-home `sync` does not move a project
                    // checkout; `home sync --to <project>` does, when its tree is clean.
                    // Whether it should is a design decision; this pins what it does.
                    try (Fixture f = Fixture.create()) {
                        Files.writeString(f.work.resolve("skill-project.toml"), "[project]\nname = \"acme-dev\"\n");
                        Files.createDirectories(f.work.resolve(".git/info"));
                        Files.writeString(f.work.resolve(".git/info/exclude"), ".skill-manager/\n");
                        MonoRepoFixture.commit(f.work);
                        SkillStore own = MonoRepoFixture.home(f.work.resolve(".skill-manager"));
                        quiet(() -> ProjectMonoRepos.resolve(own, null, SkillProjectParser.load(f.work), true));
                        assertEquals(Holding.PROJECT, MonoRepos.holding(own, REPO), "the project is the mono-repo");
                        // A ticket home below a project home lives in a git worktree of the project.
                        Path ticketTree = f.tmp.resolve("ticket-p");
                        MonoRepoFixture.git(f.work, "worktree", "add", "-q", "-b", "ticket-p", ticketTree.toString());
                        SkillStore ticket = MonoRepoFixture.home(ticketTree.resolve(".skill-manager"));
                        HomeProvenance.recordDescent(own.root(), ticket.root());
                        ProvisionHomeCheckout.provision(own, ticket, REPO, null);
                        Path leaf = MonoRepos.checkout(ticket, REPO).orElseThrow();
                        f.commitIn(leaf, ticket, "skills/alpha/SKILL.md", "from the ticket\n");

                        String before = MonoRepoFixture.head(f.work);
                        Files.writeString(f.work.resolve("cli/main.py"), "print('the developer is mid-edit')\n");
                        MonoRepoCustody.RepoSync refused = MonoRepoCustody.syncToParent(ticket, own, false).get(0);
                        assertEquals(MonoRepoCustody.SyncStatus.REFUSED, refused.status(), refused.detail());
                        assertContains(refused.detail(), "Nothing was changed", "the refusal says nothing changed");
                        assertEquals(before, MonoRepoFixture.head(f.work), "the developer's branch did not move");
                        assertEquals("print('the developer is mid-edit')\n", Files.readString(f.work.resolve("cli/main.py")),
                                "and the edit is as it was");

                        MonoRepoFixture.git(f.work, "checkout", "-q", "--", "cli/main.py");
                        MonoRepoCustody.RepoSync merged = MonoRepoCustody.syncToParent(ticket, own, false).get(0);
                        assertEquals(MonoRepoCustody.SyncStatus.MERGED, merged.status(), merged.detail());
                        assertEquals("main", GitOps.currentBranch(f.work), "the developer stays on their branch");
                        assertEquals(MonoRepoFixture.head(leaf), MonoRepoFixture.head(f.work), "which now holds the ticket's commit");
                    }
                })

                .test("a home that links to the primary keeps it; repo release --dry-run changes nothing", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-5");
                        RepoCommand.ReleaseCmd dry = new RepoCommand.ReleaseCmd(child);
                        new picocli.CommandLine(dry).parseArgs(REPO, "--dry-run");
                        assertEquals(0, capture(dry).rc, "a clean worktree may be released");
                        assertTrue(MonoRepos.isInstalled(child, REPO), "and the dry run released nothing");
                        assertTrue(Files.isDirectory(MonoRepos.homeCheckout(child, REPO)), "the worktree is there");

                        RepoCommand.ReleaseCmd none = new RepoCommand.ReleaseCmd(child);
                        new picocli.CommandLine(none).parseArgs("absent");
                        assertEquals(MonoRepoRemover.NOT_FOUND_EXIT_CODE, capture(none).rc, "an unknown name exits 2");
                    }
                })

                // ----------------------------------------------- skill-project.toml

                .test("skill-project.toml declares a mono-repo as it declares a unit, and project resolve installs it", () -> {
                    try (Fixture f = Fixture.create()) {
                        Path project = Files.createDirectories(f.tmp.resolve("consumer"));
                        Files.writeString(project.resolve("skill-project.toml"), """
                                [project]
                                name = "consumer"

                                [repos.acme]
                                source = "git+file://%s"
                                revision = "%s"
                                """.formatted(f.bare, f.head));
                        List<SkillProjectParser.ProjectRepoRef> declared = SkillProjectParser.repos(project);
                        assertEquals(1, declared.size(), "one mono-repo declared");
                        assertEquals("acme", declared.get(0).alias(), "by its table key");
                        assertEquals(f.head, declared.get(0).revision(), "with the revision of the whole repository");

                        Path array = Files.createDirectories(f.tmp.resolve("array"));
                        Files.writeString(array.resolve("skill-project.toml"),
                                "repos = [\"github:owner/mono\"]\n\n[project]\nname = \"array\"\n");
                        assertEquals("github:owner/mono", SkillProjectParser.repos(array).get(0).source(),
                                "the coordinate-array form reads too");
                        assertEquals(List.of(), SkillProjectParser.repos(f.tmp), "no manifest declares none");

                        String upstream = f.upstream(work ->
                                Files.writeString(work.resolve("cli/main.py"), "print('newer')\n"));
                        SkillProject loaded = SkillProjectParser.load(project);
                        ProjectMonoRepos.Report first = quiet(() -> ProjectMonoRepos.resolve(f.root, null, loaded, true));
                        assertEquals(List.of(REPO), first.installed(), "resolve installed it");
                        assertEquals(Holding.PRIMARY, MonoRepos.holding(f.root, REPO), "as install would");
                        assertEquals(f.head, MonoRepoFixture.head(MonoRepos.homeCheckout(f.root, REPO)),
                                "at the declared revision, not at " + upstream);
                        for (InstalledUnit member : MonoRepos.memberRecords(f.root, REPO)) {
                            assertEquals(f.head, member.gitHash(), member.name() + " is pinned with it");
                        }
                        ProjectMonoRepos.Report second = quiet(() -> ProjectMonoRepos.resolve(f.root, null, loaded, true));
                        assertEquals(List.of(), second.installed(), "a second resolve installs nothing");
                        assertEquals(List.of(), second.pinned(), "and moves nothing");
                    }
                })

                .test("project resolve records a project that IS a mono-repo as case 1, without being told", () -> {
                    try (Fixture f = Fixture.create()) {
                        Files.writeString(f.work.resolve("skill-project.toml"), "[project]\nname = \"acme-dev\"\n");
                        SkillStore own = MonoRepoFixture.home(f.work.resolve(".skill-manager"));
                        SkillProject project = SkillProjectParser.load(f.work);
                        ProjectMonoRepos.Report done = quiet(() -> ProjectMonoRepos.resolve(own, null, project, true));
                        assertEquals(List.of(REPO), done.recorded(), "the project checkout is the mono-repo");
                        assertEquals(Holding.PROJECT, MonoRepos.holding(own, REPO), "held as the project, with no copy");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(own, REPO)), "nothing under repos/");
                        assertEquals(f.work.resolve("skills/alpha"), own.unitDir("acme/alpha", UnitKind.SKILL),
                                "members load from the project's own tree");
                        assertEquals(List.of(REPO), quiet(() -> ProjectMonoRepos.resolve(own, null, project, true)).recorded(),
                                "a second resolve restates it");

                        // A home that is somewhere else has no checkout to point into.
                        ProjectMonoRepos.Report elsewhere = quiet(() -> ProjectMonoRepos.resolve(f.root, null, project, true));
                        assertEquals(List.of(), elsewhere.recorded(), "nothing is recorded in another home");
                        assertFalse(MonoRepos.isInstalled(f.root, REPO), "and it is not installed there");
                    }
                })

                // MRC-21 (#504), MAN-4. `project resolve --skip-gateway` (gateway null)
                // recorded the members and projected none of them: the projection
                // rode on the gateway's agent-config write, so the member reached the
                // agent only on a later `sync`.
                .test("MAN-4: project resolve with no gateway projects the members of a project that is a mono-repo", () -> {
                    try (Fixture f = Fixture.create()) {
                        Files.writeString(f.work.resolve("skill-project.toml"), "[project]\nname = \"acme-dev\"\n");
                        SkillStore own = MonoRepoFixture.home(f.work.resolve(".skill-manager"));
                        SkillProject project = SkillProjectParser.load(f.work);
                        quiet(() -> ProjectMonoRepos.resolve(own, null, project, true));
                        Path projected = f.harness.claudeHome().resolve(".claude/skills/alpha");
                        assertTrue(Files.isSymbolicLink(projected),
                                "the member is in the agent's skills directory after resolve: " + projected);
                        assertEquals(f.work.resolve("skills/alpha").toRealPath(), projected.toRealPath(),
                                "and it is the project tree's own directory");
                        assertEquals(1, (int) new dev.skillmanager.bindings.BindingStore(own).read("acme/alpha")
                                        .bindings().stream().filter(b -> b.bindingId().contains("claude")).count(),
                                "with the binding that records it");
                        assertFalse(Files.exists(f.harness.claudeHome().resolve(".claude.json")),
                                "no agent MCP entry is written without a gateway");
                    }
                })

                // MRC-21 (#504), MAN-10. In a project that IS the mono-repo the home
                // and its agent directories sit inside the checkout, and every file
                // in them was listed as a changed path outside the members: 4,403
                // lines around the one stray file the list exists to show.
                .test("MAN-10: case-1 publish does not list the project's own home as changed paths outside the members", () -> {
                    try (Fixture f = Fixture.create()) {
                        Files.writeString(f.work.resolve("skill-project.toml"), "[project]\nname = \"acme-dev\"\n");
                        GitOps.commitPaths(f.work, List.of("skill-project.toml"), "project file");
                        SkillStore own = MonoRepoFixture.home(f.work.resolve(".skill-manager"));
                        SkillProject project = SkillProjectParser.load(f.work);
                        quiet(() -> ProjectMonoRepos.resolve(own, null, project, true));
                        Files.createDirectories(f.work.resolve(".claude/skills"));
                        Files.writeString(f.work.resolve(".claude/settings.json"), "{}\n");
                        Files.writeString(f.work.resolve("skills/alpha/SKILL.md"),
                                Files.readString(f.work.resolve("skills/alpha/SKILL.md")) + "\nedited\n");
                        Files.writeString(f.work.resolve("stray.txt"), "not a member\n");

                        MonoRepoPublisher.Plan plan = MonoRepoPublisher.plan(own, REPO, "T-10", List.of());
                        assertEquals(List.of("skills/alpha/SKILL.md"), plan.covered(), "the member edit is the commit");
                        assertEquals(List.of("stray.txt"), plan.leftOut(), "the stray file is the one path named as left out");
                        assertTrue(plan.ofTheHome() > 0, "the home's own files are counted: " + plan.ofTheHome());

                        new ProcessBuilder("git", "-C", f.work.toString(), "remote", "add", "origin", f.bare.toString())
                                .redirectErrorStream(true).start().waitFor();
                        UnitPublisher.Result dry = quiet(() -> new MonoRepoPublisher(own, PullRequestOpener.none())
                                .publish(REPO, new UnitPublisher.Options("T-10", null, "main", "origin", false, true, null),
                                        "T-10", List.of()));
                        assertContains(dry.detail(), "1 changed path(s) outside", "one path outside");
                        assertContains(dry.detail(), "stray.txt", "named");
                        assertFalse(dry.detail().contains(".skill-manager/installed"), "no home file is listed: " + dry.detail());
                        assertContains(dry.detail(), "of this project's own home", "they are counted in one clause");
                        assertFalse(dry.detail().contains("then open a pull request"),
                                "and with no opener the plan does not promise a pull request: " + dry.detail());

                        // A path under the home that is NAMED is still published: the exclusion is of the listing.
                        MonoRepoPublisher.Plan named = MonoRepoPublisher.plan(own, REPO, "T-10", List.of(".claude/settings.json"));
                        assertTrue(named.covered().contains(".claude/settings.json"), "a named path is covered: " + named.covered());
                    }
                })

                // ------------------------------------------------------ regressions

                .test("regression: a unit that is its own repository is untouched by any of this", () -> {
                    try (Fixture f = Fixture.create()) {
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "solo", DepSpec.empty());
                        Path solo = f.root.skillsDir().resolve("solo");
                        MonoRepoFixture.commit(solo);
                        for (String verb : List.of("sync", "upgrade", "uninstall", "remove")) {
                            assertTrue(MonoRepos.apartRefusal(f.root, "solo", verb).isEmpty(), verb + " is not refused");
                        }
                        assertEquals(List.of(), MonoRepoCustody.inspect(f.root), "a home with no mono-repo has no repo custody");
                        assertEquals(List.of(), MonoRepoCustody.syncToParent(f.root, f.root, false), "and nothing to merge");
                        assertEquals(null, UnitSupersession.blockedFrom(f.root, "absent"), "an absent unit blocks nothing");
                        assertEquals(MonoRepoRemover.NOT_FOUND_EXIT_CODE,
                                MonoRepoRemover.remove(f.root, null, "solo", false).exitCode(),
                                "a unit is not a mono-repo to the remover");
                        assertTrue(Files.isDirectory(solo), "and is left where it was");

                        // A single-unit publish result carries no path list.
                        UnitPublisher.Result result = new UnitPublisher.Result("solo", UnitKind.SKILL, solo,
                                "skill/T-solo", "main", "origin", null, UnitPublisher.Status.PLANNED, null, "x");
                        assertEquals(List.of(), result.paths(), "the ten-field shape still reads, with no paths");

                        // The close-out verdict's older shapes still construct, with no repos.
                        HomeCloseOut.Verdict old = new HomeCloseOut.Verdict(f.root.root(), f.root.root(), true,
                                List.of(), List.of());
                        assertEquals(List.of(), old.repos(), "no repos");
                        assertEquals(0, old.blockerCount(), "no blockers");
                        assertEquals(0, old.exitCode(), "safe");
                    }
                })

                .test("a member's unpublished work blocks its retirement, found in the repository's checkout", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        assertEquals(null, UnitSupersession.blockedFrom(f.root, "acme/alpha"), "a clean published checkout blocks nothing");
                        Files.writeString(MonoRepos.homeCheckout(f.root, REPO).resolve("skills/alpha/SKILL.md"), "edited\n");
                        assertEquals("it has uncommitted changes", UnitSupersession.blockedFrom(f.root, "acme/alpha"),
                                "an edit in the checkout is the member's unpublished work");
                        assertEquals("it has uncommitted changes", UnitSupersession.blockedFrom(f.root, REPO),
                                "and the repository's");
                    }
                })

                .runAll();
    }

    // ------------------------------------------------------------------ fixture

    private record Instant(String value) {}

    private interface Edit { void apply(Path work) throws IOException; }

    private interface Quiet<T> { T call() throws Exception; }

    private static final class Fixture implements AutoCloseable {
        final Path tmp;
        final Path work;
        final Path bare;
        final String head;
        final TestHarness harness;
        final SkillStore root;

        private Fixture(Path tmp, Path work, Path bare, String head, TestHarness harness) {
            this.tmp = tmp;
            this.work = work;
            this.bare = bare;
            this.head = head;
            this.harness = harness;
            this.root = harness.store();
        }

        static Fixture create() throws IOException {
            Path tmp = Files.createTempDirectory("mono-sync-").toRealPath();
            Path work = MonoRepoFixture.commit(MonoRepoFixture.write(tmp.resolve("work"), REPO));
            Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
            TestHarness harness = TestHarness.createIn(tmp.resolve("root-home"));
            return new Fixture(tmp, work, bare, MonoRepoFixture.head(work), harness);
        }

        /** Commit {@code edit} upstream and push it to the bare remote's trunk. */
        String upstream(Edit edit) throws IOException {
            edit.apply(work);
            MonoRepoFixture.commit(work);
            MonoRepoFixture.git(work, "push", "-q", bare.toString(), "HEAD:main");
            return MonoRepoFixture.head(work);
        }

        /** A home below {@code parent} holding a git worktree of the repository. */
        SkillStore worktreeHome(SkillStore parent, String name) throws IOException {
            SkillStore child = MonoRepoFixture.home(tmp.resolve(name).resolve(".skill-manager"));
            HomeProvenance.recordDescent(parent.root(), child.root());
            ProvisionHomeCheckout.Outcome done = ProvisionHomeCheckout.provision(parent, child, REPO, null);
            if (done.holding() != Holding.WORKTREE) throw new IOException("expected a worktree, got " + done.holding());
            return child;
        }

        /** Commit one file in {@code checkout}, on the home's branch when it is detached. */
        void commitIn(Path checkout, SkillStore home, String rel, String content) throws IOException {
            if (home != null && GitOps.currentBranch(checkout) == null) {
                MonoRepoFixture.git(checkout, "switch", "-q", "-c", MonoRepos.homeBranch(home));
            }
            Files.writeString(checkout.resolve(rel), content);
            MonoRepoFixture.git(checkout, "add", "--", rel);
            MonoRepoFixture.git(checkout, "-c", "user.email=fixture@example.com", "-c", "user.name=fixture",
                    "commit", "-q", "-m", "edit " + rel);
            if (home != null) MonoRepos.restateFromCheckout(home, REPO);
        }

        MonoRepoInstaller.Outcome install(SkillStore store, String source) {
            try {
                return quiet(() -> MonoRepoInstaller.install(store, null, source, null,
                        new MonoRepoInstaller.Options(true, false, false, false, false, false)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override public void close() { harness.close(); }
    }

    /** Make the lock unwritable: its temp file's name is taken by a non-empty directory. */
    private static Path jamLock(Path lock) throws IOException {
        Path jam = lock.resolveSibling(lock.getFileName().toString() + ".tmp");
        Files.createDirectories(jam.resolve("taken"));
        return jam;
    }

    @SuppressWarnings("unchecked")
    private static List<String> problems(SkillStore store) throws IOException {
        return (List<String>) RepoCommand.describeCheckout(store, REPO).get("problems");
    }

    private static List<String> names(List<InstalledUnit> units) {
        return units.stream().map(InstalledUnit::name).toList();
    }

    private static List<String> sorted(List<String> values) {
        List<String> out = new ArrayList<>(values);
        java.util.Collections.sort(out);
        return out;
    }

    private static Captured sync(SkillStore store, String... args) throws Exception {
        SyncCommand sync = new SyncCommand(store);
        new picocli.CommandLine(sync).parseArgs(args);
        return capture(sync);
    }

    private static <T> T quiet(Quiet<T> body) throws Exception {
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

    private record Captured(int rc, String stdout, String stderr) {}

    private static Captured capture(Callable<Integer> command) throws Exception {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int rc = command.call();
            System.out.flush();
            System.err.flush();
            return new Captured(rc, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }
}
