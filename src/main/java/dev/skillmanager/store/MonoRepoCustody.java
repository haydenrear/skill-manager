package dev.skillmanager.store;

import dev.skillmanager.bindings.ChildHomeRegistry;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.store.MonoRepos.Holding;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A mono-repo's checkout as ONE unit of custody between homes (MRC-12, #475;
 * {@code MonoRepoSyncInternal}'s {@code SyncHomeToParent}, {@code CloseOutHome}
 * and {@code RemovePrimaryClone}).
 *
 * <h2>Nothing is copied between homes</h2>
 *
 * <p>Every home below the root holds a git worktree of the one primary
 * clone, so a child home's work is commits on its branch in a shared object
 * store. Three things follow, and this class is the three of them:
 *
 * <ul>
 *   <li><b>{@code home sync} to a parent is a git merge</b>
 *       ({@link #syncToParent}): the child's branch into the nearest ancestor
 *       that HOLDS a checkout. A home that links has none and is passed over.
 *       A parent that was still detached goes onto its own branch when it
 *       receives the merge, so its close-out is then held to the same
 *       rule.</li>
 *   <li><b>{@code home close-out} refuses while the child would strand
 *       work</b> ({@link #inspect}): uncommitted edits in the checkout, or
 *       commits the parent's checkout lacks. "Lacks" is about the PARENT,
 *       not the remote: a branch that was pushed and never merged still
 *       blocks ({@code CloseOutNeverStrandsBranchCommits}).</li>
 *   <li><b>Removing a home removes its git worktree, never the primary</b>
 *       ({@link #release}), and the primary clone cannot be removed while a
 *       git worktree of it exists, a home links to it, or it holds commits
 *       the remote lacks ({@link #primaryRemovalRefusal};
 *       {@code ThePrimaryCloneOutlivesItsWorktrees},
 *       {@code UnpublishedWorkIsNeverDestroyed}).</li>
 * </ul>
 */
public final class MonoRepoCustody {

    private static final int LISTED = 20;

    private MonoRepoCustody() {}

    // ------------------------------------------------------------ close-out

    /**
     * What removing {@code home} would do to one mono-repo.
     *
     * @param target the checkout this home's branch merges into, or null
     * @param dirty  repository-relative paths edited and not committed
     * @param ahead  commits this checkout's HEAD reaches that {@code target}'s
     *               does not (with no target: that no remote holds)
     * @param remedy what to run, or null when nothing is blocked
     */
    public record Custody(String repo, Holding holding, Path checkout, Path target, String branch,
                          List<String> dirty, List<String> ahead, String remedy) {
        public Custody {
            dirty = dirty == null ? List.of() : List.copyOf(dirty);
            ahead = ahead == null ? List.of() : List.copyOf(ahead);
        }

        public boolean blocked() { return !dirty.isEmpty() || !ahead.isEmpty(); }

        public String label() { return "repo:" + repo; }

        public String detail() {
            if (!blocked()) {
                return switch (holding) {
                    case LINK -> "a link to its parent's checkout; nothing of its own";
                    case PROJECT -> "the project checkout; its commits are in the parent's";
                    default -> "its commits are in the parent's checkout";
                };
            }
            List<String> parts = new ArrayList<>();
            if (!dirty.isEmpty()) {
                parts.add(dirty.size() + " uncommitted path(s) (" + preview(dirty) + ")");
            }
            if (!ahead.isEmpty()) {
                parts.add(ahead.size() + (ahead.size() >= LISTED ? "+" : "") + " commit(s)"
                        + (branch == null ? "" : " on " + branch) + " that "
                        + (target == null ? "no remote holds" : target + " lacks")
                        + " (" + preview(ahead) + ")");
            }
            return String.join("; ", parts);
        }
    }

    /**
     * Each mono-repo {@code home} holds, and whether removing the home would
     * lose anything of it. Reads only.
     */
    public static List<Custody> inspect(SkillStore home) {
        List<Custody> out = new ArrayList<>();
        for (String repo : MonoRepos.names(home)) out.add(inspect(home, repo));
        return out;
    }

    public static Custody inspect(SkillStore home, String repo) {
        Holding holds = MonoRepos.holding(home, repo);
        Path checkout = MonoRepos.checkout(home, repo).orElse(null);
        if (!holds.hasCheckout() || checkout == null || !GitOps.isGitRepo(checkout)) {
            return new Custody(repo, holds, checkout, null, null, List.of(), List.of(), null);
        }
        String branch = GitOps.currentBranch(checkout);
        List<String> dirty = GitOps.changedPaths(checkout);
        Optional<SkillStore> targetHome = MonoRepos.mergeTarget(home, repo);
        Path target = targetHome.flatMap(t -> MonoRepos.checkout(t, repo)).orElse(null);
        List<String> ahead = target == null
                ? GitOps.unpushedCommits(checkout, LISTED)
                : aheadOf(checkout, target);

        String remedy = null;
        if (!dirty.isEmpty()) {
            remedy = (HomeDescriptor.cliInvocation(home.root()) + " repo publish "
                    + HomeDescriptor.shellQuote(repo) + " --ticket <ticket> "
                    + HomeDescriptor.homeArg(home.root())).strip()
                    + "  (or commit the edits in " + checkout + "), then home sync";
        } else if (!ahead.isEmpty() && targetHome.isPresent()) {
            remedy = (HomeDescriptor.cliInvocation(home.root()) + " home sync --from "
                    + HomeDescriptor.shellQuote(home.root().toString()) + " --to "
                    + HomeDescriptor.shellQuote(targetHome.get().root().toString())).strip()
                    + "  (merges " + (branch == null ? "its commits" : branch) + " into the parent's "
                    + "checkout; pushing the branch does not clear this)";
        } else if (!ahead.isEmpty()) {
            remedy = "push the commits in " + checkout + " (no ancestor home holds a checkout to "
                    + "merge them into)";
        }
        return new Custody(repo, holds, checkout, target, branch, dirty, ahead, remedy);
    }

    /** Commits {@code checkout}'s HEAD reaches that {@code target}'s HEAD does not. */
    private static List<String> aheadOf(Path checkout, Path target) {
        String head = GitOps.headHash(checkout);
        if (head == null) return List.of();
        if (sameDir(checkout, target)) return List.of();
        // Asked of the TARGET: with a private clone the child's commits may
        // not be in the target's object store at all, which reads as "lacks".
        if (GitOps.isAncestor(target, head, "HEAD")) return List.of();
        String targetHead = GitOps.headHash(target);
        List<String> listed = targetHead == null ? List.of() : GitOps.revList(checkout,
                targetHead + ".." + head, LISTED);
        return listed.isEmpty() ? List.of(head.substring(0, Math.min(10, head.length()))) : listed;
    }

    // ------------------------------------------------------------ home sync

    public enum SyncStatus { MERGED, UP_TO_DATE, PLANNED, SKIPPED, REFUSED, CONFLICTED }

    /** What {@code home sync} did, or would do, for one mono-repo. */
    public record RepoSync(String repo, SyncStatus status, Path from, Path target, String branch,
                           List<String> commits, String detail) {
        public RepoSync {
            commits = commits == null ? List.of() : List.copyOf(commits);
        }

        public boolean unresolved() {
            return status == SyncStatus.REFUSED || status == SyncStatus.CONFLICTED;
        }

        public String label() { return "repo:" + repo; }
    }

    /**
     * {@code home sync --from <child> --to <parent>} for the mono-repos the
     * child holds: merge the child's branch into the nearest ancestor that
     * holds a checkout. The other direction does nothing here: a child home
     * reaches the trunk through its own {@code sync <repo>}.
     */
    public static List<RepoSync> syncToParent(SkillStore from, SkillStore to, boolean dryRun) {
        List<RepoSync> out = new ArrayList<>();
        boolean upward = !sameDir(from.root(), to.root()) && MonoRepos.isAncestorHome(to, from);
        for (String repo : MonoRepos.names(from)) {
            try {
                out.add(syncOne(from, to, repo, upward, dryRun));
            } catch (IOException | RuntimeException failed) {
                out.add(new RepoSync(repo, SyncStatus.REFUSED, MonoRepos.checkout(from, repo).orElse(null),
                        null, null, List.of(), failed.getMessage()));
            }
        }
        return out;
    }

    private static RepoSync syncOne(SkillStore from, SkillStore to, String repo, boolean upward,
                                    boolean dryRun) throws IOException {
        Holding holds = MonoRepos.holding(from, repo);
        Path checkout = MonoRepos.checkout(from, repo).orElse(null);
        if (!upward) {
            return new RepoSync(repo, SyncStatus.SKIPPED, checkout, null, null, List.of(),
                    to.root() + " is not a home " + from.root() + " descends from: a mono-repo's "
                            + "commits travel from a child home to its parent, and a child reaches "
                            + "the trunk with `sync " + repo + "`");
        }
        if (!holds.hasCheckout() || checkout == null || !GitOps.isGitRepo(checkout)) {
            return new RepoSync(repo, SyncStatus.SKIPPED, checkout, null, null, List.of(),
                    "this home holds it as " + holds.wire() + ": no checkout or branch of its own");
        }
        Optional<SkillStore> targetHome = MonoRepos.mergeTarget(from, repo);
        Path target = targetHome.flatMap(t -> MonoRepos.checkout(t, repo)).orElse(null);
        if (targetHome.isEmpty() || target == null || !GitOps.isGitRepo(target)) {
            return new RepoSync(repo, SyncStatus.SKIPPED, checkout, null, null, List.of(),
                    "no ancestor home holds a checkout to merge into");
        }
        String branch = GitOps.currentBranch(checkout);
        String head = GitOps.headHash(checkout);
        if (head == null || sameDir(checkout, target) || GitOps.isAncestor(target, head, "HEAD")) {
            return new RepoSync(repo, SyncStatus.UP_TO_DATE, checkout, target, branch, List.of(),
                    "the parent's checkout already holds this home's commits");
        }
        List<String> commits = aheadOf(checkout, target);
        int held = GitOps.changedPaths(checkout).size();
        String heldNote = held == 0 ? "" : "; " + held + " uncommitted path(s) stay in " + checkout
                + " (a merge carries commits)";
        if (dryRun) {
            return new RepoSync(repo, SyncStatus.PLANNED, checkout, target, branch, commits,
                    "would merge " + (branch == null ? head : branch) + " into " + target + heldNote);
        }
        HomeLinksGuard.requireWritable(targetHome.get(), repo);
        if (GitOps.isMidMerge(target) || !GitOps.unmergedFiles(target).isEmpty()) {
            return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, commits,
                    target + " is mid-merge; finish or abort it there, then re-run. Nothing was changed");
        }
        if (!GitOps.porcelainStatus(target).isBlank()) {
            return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, commits,
                    target + " has uncommitted edits; a merge is not made over held-back work. "
                            + "Commit or publish them there, then re-run. Nothing was changed");
        }
        // Not one object store (a private clone on either side): bring the
        // commits over first. Between worktrees of one clone this is a no-op.
        if (!GitOps.hasCommit(target, head)) {
            String fetched = GitOps.fetchRef(target, checkout.toString(), branch == null ? head : branch);
            if (fetched == null || !GitOps.hasCommit(target, head)) {
                return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, commits,
                        "could not bring " + head + " from " + checkout + " into " + target);
            }
        }
        // Receiving a merge is an edit of the parent's history: a parent
        // that is itself a child home and still detached goes onto its own
        // branch first, so its close-out is then held to the same rule.
        Holding targetHolds = MonoRepos.holding(targetHome.get(), repo);
        if (GitOps.currentBranch(target) == null && targetHolds != Holding.PRIMARY) {
            if (!GitOps.switchToBranch(target, MonoRepos.homeBranch(targetHome.get()))) {
                return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, commits,
                        "could not put " + target + " onto " + MonoRepos.homeBranch(targetHome.get()));
            }
        }
        String before = GitOps.headHash(target);
        GitOps.MergeOutcome merged = GitOps.mergeRef(target, head);
        if (!merged.ok()) {
            if (!merged.conflictedFiles().isEmpty()) GitOps.mergeAbort(target);
            if (before != null && !before.equals(GitOps.headHash(target))) GitOps.resetHard(target, before);
            return new RepoSync(repo, merged.conflictedFiles().isEmpty()
                    ? SyncStatus.REFUSED : SyncStatus.CONFLICTED, checkout, target, branch, commits,
                    merged.conflictedFiles().isEmpty()
                            ? "git refused the merge: " + merged.log().strip()
                            : "conflicts in " + merged.conflictedFiles().size() + " file(s) ("
                                    + preview(merged.conflictedFiles()) + "); the merge was aborted and "
                                    + target + " is as it was. Merge " + (branch == null ? head : branch)
                                    + " there by hand, or sync " + repo + " in the child first");
        }
        // The parent's checkout moved: its records, and those of every home
        // between that only LINKS to it, are restated in this step.
        MonoRepos.restateFromCheckout(targetHome.get(), repo);
        SkillStore at = from;
        for (int i = 0; i < 16; i++) {
            Path parent = dev.skillmanager.policy.CacheResolver.parentHome(at);
            if (parent == null) break;
            at = new SkillStore(parent);
            if (sameDir(at.root(), targetHome.get().root())) break;
            if (MonoRepos.holding(at, repo) == Holding.LINK) MonoRepos.restateFromCheckout(at, repo);
        }
        return new RepoSync(repo, SyncStatus.MERGED, checkout, target, branch, commits,
                "merged " + commits.size() + " commit(s) from " + (branch == null ? head : branch)
                        + " into " + target + heldNote);
    }

    /** A merge target is never a link (it holds a checkout), but say why if a caller gets it wrong. */
    private static final class HomeLinksGuard {
        static void requireWritable(SkillStore home, String repo) throws IOException {
            Optional<String> refusal = MonoRepos.writeRefusal(home, repo, "home sync");
            if (refusal.isPresent()) throw new IOException(refusal.get());
        }
    }

    // -------------------------------------------------------------- removal

    /**
     * Why the primary clone of {@code repo} in {@code store} cannot be
     * removed now, or empty when it can. Empty too when {@code store} does
     * not hold the primary.
     */
    public static Optional<String> primaryRemovalRefusal(SkillStore store, String repo) {
        if (MonoRepos.holding(store, repo) != Holding.PRIMARY) return Optional.empty();
        Path checkout = MonoRepos.homeCheckout(store, repo);
        if (!GitOps.isGitRepo(checkout)) return Optional.empty();
        List<String> reasons = new ArrayList<>();

        List<Path> worktrees = new ArrayList<>();
        for (Path worktree : GitOps.worktrees(checkout)) {
            if (sameDir(worktree, checkout) || !Files.isDirectory(worktree)) continue;
            worktrees.add(worktree);
        }
        if (!worktrees.isEmpty()) {
            reasons.add(worktrees.size() + " git worktree(s) of it exist and would lose their object "
                    + "store: " + preview(worktrees.stream().map(Path::toString).toList())
                    + ". Remove each from its own home first (`skill-manager repo release " + repo
                    + " --home <that home>`)");
        }
        List<String> linking = new ArrayList<>();
        for (Path child : descendants(store)) {
            SkillStore childStore = new SkillStore(child);
            if (MonoRepos.holding(childStore, repo) != Holding.LINK) continue;
            Optional<Path> reads = MonoRepos.checkout(childStore, repo);
            if (reads.isPresent() && sameDir(reads.get(), checkout)) linking.add(child.toString());
        }
        if (!linking.isEmpty()) {
            reasons.add(linking.size() + " home(s) link to it and read this checkout: "
                    + preview(linking));
        }
        List<String> dirty = GitOps.changedPaths(checkout);
        if (!dirty.isEmpty()) {
            reasons.add(dirty.size() + " uncommitted path(s) in it (" + preview(dirty) + ")");
        }
        // The remote-tracking refs can be stale; ask once. A remote that
        // cannot be reached leaves them as they were, which reads as
        // "unpushed": the safe direction.
        GitOps.fetchAllRemotes(checkout);
        List<String> unpushed = GitOps.unpushedCommits(checkout, LISTED);
        if (!unpushed.isEmpty()) {
            reasons.add("it holds " + unpushed.size() + (unpushed.size() >= LISTED ? "+" : "")
                    + " commit(s) no remote has (" + preview(unpushed) + "); push them first");
        }
        if (reasons.isEmpty()) return Optional.empty();
        return Optional.of("the primary clone of mono-repo '" + repo + "' at " + checkout
                + " cannot be removed: " + String.join("; ", reasons) + ". Nothing was changed.");
    }

    /** Homes registered below {@code store}, at any depth. */
    private static List<Path> descendants(SkillStore store) {
        Set<Path> seen = new LinkedHashSet<>();
        List<Path> frontier = new ArrayList<>(List.of(store.root().toAbsolutePath().normalize()));
        for (int depth = 0; depth < 8 && !frontier.isEmpty(); depth++) {
            List<Path> next = new ArrayList<>();
            for (Path home : frontier) {
                for (ChildHomeRegistry.ChildHomeRecord record : new ChildHomeRegistry(new SkillStore(home)).list()) {
                    if (record.childHome() == null || record.childHome().isBlank()) continue;
                    Path child = Path.of(record.childHome()).toAbsolutePath().normalize();
                    if (Files.isDirectory(child) && seen.add(child)) next.add(child);
                }
            }
            frontier = next;
        }
        return new ArrayList<>(seen);
    }

    /** What {@link #release} did. */
    public record Released(String repo, Holding held, Path checkout, boolean removed, String detail) {}

    /**
     * Take {@code repo} out of {@code home}: its checkout, by what the home
     * holds, and every record. Refused, changing nothing, when that would
     * lose work.
     *
     * <ul>
     *   <li>a git worktree: {@code git worktree remove}, then
     *       {@code prune}, run in the primary clone; the home's branch is
     *       deleted when it is merged. The primary is untouched.</li>
     *   <li>a link: only the records.</li>
     *   <li>a private clone: the clone.</li>
     *   <li>the project checkout: only the records. No home holds a copy, and
     *       the project's own working tree is never removed.</li>
     *   <li>the primary clone: the clone, unless
     *       {@link #primaryRemovalRefusal}.</li>
     * </ul>
     *
     * <p>The caller unprojects the members first; this drops their records.
     */
    public static Released release(SkillStore home, String repo) throws IOException {
        Holding holds = MonoRepos.holding(home, repo);
        if (!MonoRepos.isInstalled(home, repo)) {
            throw new IOException("'" + repo + "' is not an installed mono-repo of " + home.root());
        }
        Optional<String> refusal = releaseRefusal(home, repo);
        if (refusal.isPresent()) throw new IOException(refusal.get());
        Path own = MonoRepos.homeCheckout(home, repo);
        String detail;
        switch (holds) {
            case WORKTREE -> {
                List<Path> all = GitOps.worktrees(own);
                Path primary = all.isEmpty() ? null : all.get(0);
                String branch = GitOps.currentBranch(own);
                if (primary == null || sameDir(primary, own)) {
                    throw new IOException(own + " does not name the clone it is a git worktree of; "
                            + "nothing was removed");
                }
                String failed = GitOps.worktreeRemove(primary, own);
                // git refuses over ANY untracked file. The custody check above
                // already established there is no authored change, so what is
                // left is generated content (bytecode, build output), which is
                // never custody: read again, then discard it with the worktree.
                if (failed != null && Files.isDirectory(own) && GitOps.changedPaths(own).isEmpty()) {
                    failed = GitOps.worktreeRemove(primary, own, true);
                }
                if (failed != null) {
                    throw new IOException("git worktree remove " + own + " failed: " + failed);
                }
                if (branch != null) GitOps.deleteMergedBranch(primary, branch);
                detail = "removed the git worktree at " + own + " (the primary clone at " + primary
                        + " is untouched)";
            }
            case CLONE, PRIMARY -> {
                Fs.deleteRecursive(own);
                detail = "removed the " + (holds == Holding.PRIMARY ? "primary" : "private")
                        + " clone at " + own;
            }
            case LINK -> detail = "dropped the link; the parent's checkout is untouched";
            case PROJECT -> detail = "dropped the records; the project checkout is untouched";
            default -> detail = "dropped the records; this home held no checkout";
        }
        MonoRepos.forget(home, repo);
        return new Released(repo, holds, own, holds == Holding.WORKTREE || holds == Holding.CLONE
                || holds == Holding.PRIMARY, detail);
    }

    /** Why {@code repo} cannot leave {@code home} now, or empty. */
    public static Optional<String> releaseRefusal(SkillStore home, String repo) {
        Holding holds = MonoRepos.holding(home, repo);
        if (holds == Holding.PRIMARY) return primaryRemovalRefusal(home, repo);
        if (holds != Holding.WORKTREE && holds != Holding.CLONE) return Optional.empty();
        Custody custody = inspect(home, repo);
        if (!custody.blocked()) return Optional.empty();
        return Optional.of("mono-repo '" + repo + "' cannot leave " + home.root() + ": its checkout "
                + "holds " + custody.detail() + ". " + (custody.remedy() == null ? ""
                        : "Run: " + custody.remedy() + ". ") + "Nothing was changed.");
    }

    private static String preview(List<String> items) {
        int shown = Math.min(3, items.size());
        String head = String.join(", ", items.subList(0, shown));
        return items.size() > shown ? head + ", …" : head;
    }

    private static boolean sameDir(Path a, Path b) {
        if (a == null || b == null) return false;
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }
}
