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
     * @param stranded MRC-22 (#507): the local names other than HEAD -- a
     *                 branch, a tag, a stash entry, a HEAD reflog entry --
     *                 holding commits neither a remote nor {@code target}
     *                 holds, each as {@code "<name> <commit>"}
     */
    public record Custody(String repo, Holding holding, Path checkout, Path target, String branch,
                          List<String> dirty, List<String> ahead, String remedy,
                          List<String> ignored, String unreadable, List<String> stranded) {
        public Custody {
            dirty = dirty == null ? List.of() : List.copyOf(dirty);
            ahead = ahead == null ? List.of() : List.copyOf(ahead);
            ignored = ignored == null ? List.of() : List.copyOf(ignored);
            stranded = stranded == null ? List.of() : List.copyOf(stranded);
        }

        /** The shape before MRC-22 counted every local name. */
        public Custody(String repo, Holding holding, Path checkout, Path target, String branch,
                       List<String> dirty, List<String> ahead, String remedy,
                       List<String> ignored, String unreadable) {
            this(repo, holding, checkout, target, branch, dirty, ahead, remedy, ignored, unreadable, List.of());
        }

        /** The shape before MRC-17 counted ignored files and unreadable checkouts. */
        public Custody(String repo, Holding holding, Path checkout, Path target, String branch,
                       List<String> dirty, List<String> ahead, String remedy) {
            this(repo, holding, checkout, target, branch, dirty, ahead, remedy, List.of(), null, List.of());
        }

        public boolean blocked() {
            return !dirty.isEmpty() || !ahead.isEmpty() || !ignored.isEmpty() || unreadable != null
                    || !stranded.isEmpty();
        }

        /** Blocked by nothing but ignored files: the one refusal {@code --force} overrides. */
        public boolean blockedOnlyByIgnored() {
            return dirty.isEmpty() && ahead.isEmpty() && unreadable == null && stranded.isEmpty()
                    && !ignored.isEmpty();
        }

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
            if (unreadable != null) parts.add(unreadable);
            if (!dirty.isEmpty()) {
                parts.add(dirty.size() + " uncommitted path(s) (" + preview(dirty) + ")");
            }
            if (!ahead.isEmpty()) {
                parts.add(ahead.size() + (ahead.size() >= LISTED ? "+" : "") + " commit(s)"
                        + (branch == null ? "" : " on " + branch) + " that "
                        + (target == null ? "no remote holds" : target + " lacks")
                        + " (" + preview(ahead) + ")");
            }
            if (!stranded.isEmpty()) {
                parts.add(stranded.size() + (stranded.size() >= LISTED ? "+" : "") + " local name(s) "
                        + "hold commits that no remote" + (target == null ? "" : " and not " + target)
                        + " holds, so they exist only here (" + preview(stranded) + ")");
            }
            if (!ignored.isEmpty()) {
                parts.add(ignored.size() + " path(s) git ignores that are not known generated "
                        + "output, so no commit or remote holds them (" + preview(ignored) + ")");
            }
            return String.join("; ", parts);
        }
    }

    // ------------------------------------------------- what is not in git

    /**
     * Paths under {@code checkout} that git ignores and that removing the
     * checkout would destroy for good (MRC-17, #496): a local {@code .env}, a
     * per-machine config, a hand-written file a {@code .gitignore} excludes.
     * No commit holds them and no remote ever will, so "nothing uncommitted,
     * nothing unpushed" says nothing about them.
     *
     * <p>Left out, by rule, is what a tool writes back: the caches and output
     * roots of {@link dev.skillmanager.shared.util.Rederivable} ({@code
     * __pycache__}, {@code *.pyc}, {@code node_modules}, {@code target},
     * {@code build}, {@code .venv}, ...), the build runner's {@code
     * .moon/cache}, {@code .DS_Store}, and every cache directory the
     * repository's own manifest declares, AT the path it declares (MRC-22: a
     * declared {@code cache} no longer excuses {@code services/cache/.env}).
     *
     * @return the paths, or EMPTY when git cannot say (MRC-22, #507); a failed
     *         {@code git status} used to read as "nothing ignored"
     */
    public static Optional<List<String>> authoredIgnoredIfKnown(SkillStore home, String repo, Path checkout) {
        Set<String> declared = new LinkedHashSet<>();
        declared.add(dev.skillmanager.model.MonoRepoManifest.RUNNER_STORE_PATH);
        try {
            MonoRepos.manifest(home, repo).ifPresent(manifest -> {
                for (var dir : manifest.cacheForHome().dirs()) {
                    if (dir.path() != null && !dir.path().isBlank()) declared.add(trimSlashes(dir.path()));
                }
            });
        } catch (IOException | RuntimeException unreadable) {
            // Without the manifest only the built-in rules apply: more is reported, not less.
        }
        Optional<List<String>> ignored = GitOps.ignoredPaths(checkout);
        if (ignored.isEmpty()) return Optional.empty();
        List<String> out = new ArrayList<>();
        for (String path : ignored.get()) {
            if (!generatedIgnored(path, declared)) out.add(path);
        }
        return Optional.of(out);
    }

    static boolean generatedIgnored(String path, Set<String> declared) {
        String p = trimSlashes(path);
        if (p.isEmpty()) return true;
        if (dev.skillmanager.shared.util.Rederivable.isDerived(p)) return true;
        String name = p.substring(p.lastIndexOf('/') + 1);
        if (name.equals(".DS_Store")) return true;
        // A declared cache directory is a path from the repository root
        // (review #498-1): the same name deeper down is somebody's directory.
        for (String dir : declared) {
            if (p.equals(dir) || p.startsWith(dir + "/")) return true;
        }
        return false;
    }

    private static String trimSlashes(String path) {
        String p = path.trim();
        while (p.startsWith("./")) p = p.substring(2);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    /**
     * Why a directory this home would delete as {@code repo}'s checkout cannot
     * be shown to hold no work, or null. A directory that is not a readable
     * git repository (a damaged or missing {@code .git}, a plain directory
     * left under {@code repos/}) answers none of custody's questions, and "no
     * answer" used to read as "nothing to lose".
     */
    static String unreadableCheckout(Holding holds, Path checkout) {
        if (holds != Holding.WORKTREE && holds != Holding.CLONE && holds != Holding.PRIMARY) return null;
        if (checkout == null || !Files.exists(checkout, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
        if (GitOps.isGitRepo(checkout)) return null;
        return checkout + " is not a readable git repository, so nothing shows whether it holds "
                + "uncommitted or unpublished work, and it is not deleted";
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
        String unreadable = unreadableCheckout(holds, checkout);
        if (unreadable != null) {
            return new Custody(repo, holds, checkout, null, null, List.of(), List.of(),
                    "look at " + checkout + " and move anything worth keeping out of it, then "
                            + "remove the directory by hand; its records are dropped by the "
                            + "next `repo release " + repo + "`",
                    List.of(), unreadable);
        }
        if (!holds.hasCheckout() || checkout == null || !GitOps.isGitRepo(checkout)) {
            return new Custody(repo, holds, checkout, null, null, List.of(), List.of(), null);
        }
        String branch = GitOps.currentBranch(checkout);
        // Only a checkout this home would DELETE: a link reads the parent's,
        // and the project checkout is the developer's own and is never removed.
        boolean deletes = holds == Holding.WORKTREE || holds == Holding.CLONE || holds == Holding.PRIMARY;
        Optional<SkillStore> targetHome = MonoRepos.mergeTarget(home, repo);
        Path target = targetHome.flatMap(t -> MonoRepos.checkout(t, repo)).orElse(null);
        // MRC-22 (#507): every question below is asked so that git failing
        // reads as "cannot say", which refuses, never as "nothing there".
        List<String> unanswered = new ArrayList<>();
        Optional<List<String>> dirtyRead = GitOps.changedPathsIfKnown(checkout);
        if (dirtyRead.isEmpty()) unanswered.add("git status");
        Optional<List<String>> ignoredRead = deletes ? authoredIgnoredIfKnown(home, repo, checkout)
                : Optional.of(List.of());
        if (ignoredRead.isEmpty()) unanswered.add("git status --ignored");
        Optional<List<String>> aheadRead = target == null
                ? GitOps.unpushedCommits(checkout, LISTED)
                : aheadOf(checkout, target);
        if (aheadRead.isEmpty()) unanswered.add("which commits no remote has");
        Optional<List<String>> strandedRead = deletes && target != null
                ? stranded(checkout, holds, target) : Optional.of(List.of());
        if (strandedRead.isEmpty()) unanswered.add("which local refs hold commits found nowhere else");
        if (!unanswered.isEmpty()) {
            String why = "git could not answer " + String.join(", ", unanswered) + " in " + checkout
                    + ", so nothing shows whether it holds uncommitted or unpublished work, and it is "
                    + "not deleted";
            return new Custody(repo, holds, checkout, target, branch, dirtyRead.orElse(List.of()),
                    aheadRead.orElse(List.of()), "repair the repository at " + checkout + " (`git -C "
                            + checkout + " status` says what is wrong) and run this again",
                    ignoredRead.orElse(List.of()), why, strandedRead.orElse(List.of()));
        }
        List<String> dirty = dirtyRead.get();
        List<String> ignored = ignoredRead.get();
        List<String> ahead = aheadRead.get();
        List<String> stranded = strandedRead.get();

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
        } else if (!stranded.isEmpty()) {
            remedy = "push each of them, or merge it into " + target + ", or -- if it is not wanted -- "
                    + "delete it there yourself (`git branch -D`, `git tag -d`, `git stash drop`); "
                    + "skill-manager deletes no commit that exists only in " + checkout;
        } else if (!ignored.isEmpty()) {
            remedy = "move them out of " + checkout + " (or delete them), or `"
                    + (HomeDescriptor.cliInvocation(home.root()) + " repo release "
                    + HomeDescriptor.shellQuote(repo) + " --force "
                    + HomeDescriptor.homeArg(home.root())).strip() + "`, which deletes them";
        }
        return new Custody(repo, holds, checkout, target, branch, dirty, ahead, remedy, ignored, null, stranded);
    }

    /**
     * MRC-22 (#507, MAN2-2): the local names of {@code checkout} other than
     * HEAD itself whose commits removing it would destroy, each as
     * {@code "<name> <commit>"}, at most {@link #LISTED}. HEAD is
     * {@link #aheadOf}'s question, which is stricter: it must be in the
     * parent, not merely on a remote.
     *
     * <ul>
     *   <li>a private clone loses its whole object store: every branch, tag,
     *       stash entry and HEAD reflog entry counts;</li>
     *   <li>a git worktree loses only its HEAD and HEAD's reflog; its branches,
     *       tags and stash live in the shared store and stay.</li>
     * </ul>
     *
     * <p>A commit is held elsewhere when a remote-tracking ref reaches it, or
     * {@code target} -- the parent's checkout -- reaches it from a branch, a
     * tag, a remote-tracking ref or its HEAD. EMPTY when git cannot say.
     */
    static Optional<List<String>> stranded(Path checkout, Holding holds, Path target) {
        boolean wholeStore = holds == Holding.CLONE || holds == Holding.PRIMARY;
        Optional<List<GitOps.Tip>> tips = GitOps.localTips(checkout, wholeStore);
        if (tips.isEmpty()) return Optional.empty();
        String head = null;
        List<GitOps.Tip> asked = new ArrayList<>();
        for (GitOps.Tip tip : tips.get()) {
            if (tip.ref().equals("HEAD")) head = tip.commit();
            else asked.add(tip);
        }
        final String headCommit = head;
        asked.removeIf(tip -> tip.commit().equals(headCommit));
        if (asked.isEmpty()) return Optional.of(List.of());
        List<String> safeHere = wholeStore ? List.of("--remotes")
                : List.of("--branches", "--tags", "--remotes", "--glob=refs/stash*");
        Optional<List<String>> lostHere = GitOps.reachableNotFrom(checkout,
                asked.stream().map(GitOps.Tip::commit).toList(), safeHere);
        if (lostHere.isEmpty()) return Optional.empty();
        Set<String> lost = new LinkedHashSet<>(lostHere.get());
        if (!lost.isEmpty() && target != null && !sameDir(checkout, target)) {
            // A parent that cannot be asked holds nothing: the safe direction.
            GitOps.notHeldBy(target, lost).ifPresent(notInParent -> lost.retainAll(notInParent));
        }
        List<String> out = new ArrayList<>();
        Set<String> named = new LinkedHashSet<>();
        for (GitOps.Tip tip : asked) {
            if (out.size() >= LISTED) break;
            if (lost.contains(tip.commit()) && named.add(tip.commit())) {
                out.add(tip.ref() + " " + tip.shortCommit());
            }
        }
        return Optional.of(out);
    }

    /**
     * Commits {@code checkout}'s HEAD reaches that {@code target}'s HEAD does
     * not. EMPTY when git cannot read the checkout's HEAD (MRC-22 review R1:
     * a failed rev-parse used to read as "nothing ahead"). An unborn HEAD has
     * nothing ahead. A target git cannot answer about reads as lacking.
     */
    private static Optional<List<String>> aheadOf(Path checkout, Path target) {
        String head;
        try {
            head = GitOps.headHashKnown(checkout);
        } catch (GitOps.Unreadable unreadable) {
            return Optional.empty();
        }
        if (head == null) return Optional.of(List.of());
        if (sameDir(checkout, target)) return Optional.of(List.of());
        // Asked of the TARGET: with a private clone the child's commits may
        // not be in the target's object store at all, which reads as "lacks".
        if (GitOps.isAncestor(target, head, "HEAD")) return Optional.of(List.of());
        String targetHead = GitOps.headHash(target);
        List<String> listed = targetHead == null ? List.of() : GitOps.revList(checkout,
                targetHead + ".." + head, LISTED);
        return Optional.of(listed.isEmpty() ? List.of(head.substring(0, Math.min(10, head.length()))) : listed);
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
        String head;
        try {
            head = GitOps.headHashKnown(checkout);
        } catch (GitOps.Unreadable unreadable) {
            // MRC-22 review R1: a HEAD git cannot read is not "up to date".
            return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, List.of(),
                    unreadable.getMessage() + ", so nothing shows which commits this home holds; "
                            + "repair it there, then re-run. Nothing was changed");
        }
        if (head == null || sameDir(checkout, target) || GitOps.isAncestor(target, head, "HEAD")) {
            return new RepoSync(repo, SyncStatus.UP_TO_DATE, checkout, target, branch, List.of(),
                    "the parent's checkout already holds this home's commits");
        }
        List<String> commits = aheadOf(checkout, target).orElse(List.of());
        String heldNote;
        try {
            int held = GitOps.changedPaths(checkout).size();
            heldNote = held == 0 ? "" : "; " + held + " uncommitted path(s) stay in " + checkout
                    + " (a merge carries commits)";
        } catch (GitOps.Unreadable unreadable) {
            heldNote = "; git status failed in " + checkout + ", so it cannot say which uncommitted "
                    + "paths stay there (a merge carries commits only)";
        }
        if (dryRun) {
            return new RepoSync(repo, SyncStatus.PLANNED, checkout, target, branch, commits,
                    "would merge " + (branch == null ? head : branch) + " into " + target + heldNote);
        }
        HomeLinksGuard.requireWritable(targetHome.get(), repo);
        if (GitOps.isMidMerge(target) || !GitOps.unmergedFiles(target).isEmpty()) {
            return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, commits,
                    target + " is mid-merge; finish or abort it there, then re-run. Nothing was changed");
        }
        String targetStatus = GitOps.porcelainStatusNoLock(target);
        if (targetStatus == null) {
            // MRC-22: a failed `git status` is not a clean parent.
            return new RepoSync(repo, SyncStatus.REFUSED, checkout, target, branch, commits,
                    "git status failed in " + target + ", so nothing shows it holds no held-back "
                            + "work; repair it there, then re-run. Nothing was changed");
        }
        if (!targetStatus.isBlank()) {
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
        return primaryRemovalRefusal(store, repo, false);
    }

    /** @param force delete ignored files with the clone instead of refusing over them */
    public static Optional<String> primaryRemovalRefusal(SkillStore store, String repo, boolean force) {
        if (MonoRepos.holding(store, repo) != Holding.PRIMARY) return Optional.empty();
        Path checkout = MonoRepos.homeCheckout(store, repo);
        String unreadable = unreadableCheckout(Holding.PRIMARY, checkout);
        if (unreadable != null) {
            return Optional.of("the primary clone of mono-repo '" + repo + "' cannot be removed: "
                    + unreadable + ". Look at it, move anything worth keeping out, remove the "
                    + "directory by hand, then run this again to drop its records. Nothing was "
                    + "changed.");
        }
        if (!GitOps.isGitRepo(checkout)) return Optional.empty();
        List<String> reasons = new ArrayList<>();

        // MRC-22 (#507, MAN2-3): a registered worktree whose directory is not
        // where git recorded it was skipped, and a home that had MOVED lost
        // its object store. Every registered worktree counts, present or not.
        Optional<List<GitOps.Worktree>> registered = GitOps.worktreeEntries(checkout);
        if (registered.isEmpty()) {
            reasons.add("git could not list the worktrees of it (`git worktree list` failed), so "
                    + "nothing shows that no home still uses it as its object store");
        }
        List<String> worktrees = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (GitOps.Worktree tree : registered.orElse(List.of())) {
            if (tree.main() || sameDir(tree.path(), checkout)) continue;
            if (tree.present()) worktrees.add(tree.path().toString());
            else missing.add(tree.path().toString());
        }
        if (!worktrees.isEmpty()) {
            reasons.add(worktrees.size() + " git worktree(s) of it exist and would lose their object "
                    + "store: " + preview(worktrees)
                    + ". Remove each from its own home first (`skill-manager repo release " + repo
                    + " --home <that home>`)");
        }
        if (!missing.isEmpty()) {
            reasons.add(missing.size() + " registered git worktree(s) of it are not where git recorded "
                    + "them (" + preview(missing) + "): a home that moved still uses this clone as its "
                    + "object store, and its uncommitted work cannot be seen from here. If it moved, run "
                    + "`git -C " + checkout + " worktree repair <its new path>` and release it from its "
                    + "home; only if it is gone for good, `git -C " + checkout + " worktree prune`");
        }
        List<String> borrowing = alternatesUsers(store, repo, checkout);
        if (!borrowing.isEmpty()) {
            reasons.add(borrowing.size() + " clone(s) borrow its objects through git alternates and "
                    + "would break: " + preview(borrowing));
        }
        List<String> linking = new ArrayList<>();
        Set<Path> candidates = new LinkedHashSet<>(descendants(store));
        candidates.addAll(recordedLinkers(checkout));
        for (Path child : candidates) {
            SkillStore childStore = new SkillStore(child);
            if (MonoRepos.holding(childStore, repo) != Holding.LINK) continue;
            Optional<Path> reads = MonoRepos.checkout(childStore, repo);
            if (reads.isPresent() && sameDir(reads.get(), checkout)) linking.add(child.toString());
        }
        if (!linking.isEmpty()) {
            reasons.add(linking.size() + " home(s) link to it and read this checkout: "
                    + preview(linking));
        }
        Optional<List<String>> dirtyRead = GitOps.changedPathsIfKnown(checkout);
        if (dirtyRead.isEmpty()) {
            reasons.add("git status failed in it, so nothing shows that it holds no uncommitted "
                    + "work (`git -C " + checkout + " status` says what is wrong)");
        }
        List<String> dirty = dirtyRead.orElse(List.of());
        if (!dirty.isEmpty()) {
            reasons.add(dirty.size() + " uncommitted path(s) in it (" + preview(dirty) + ")");
        }
        Optional<List<String>> ignoredRead = authoredIgnoredIfKnown(store, repo, checkout);
        if (ignoredRead.isEmpty()) {
            reasons.add("git could not list the files it ignores, so nothing shows which of them "
                    + "exist only here");
        }
        List<String> ignored = force ? List.of() : ignoredRead.orElse(List.of());
        if (!ignored.isEmpty()) {
            reasons.add(ignored.size() + " path(s) in it that git ignores and that are not known "
                    + "generated output, so nothing else holds them (" + preview(ignored)
                    + "); move them out, or pass --force to delete them");
        }
        // The remote-tracking refs can be stale; ask once. A remote that
        // cannot be reached leaves them as they were, which reads as
        // "unpushed": the safe direction.
        GitOps.fetchAllRemotes(checkout);
        Optional<List<String>> unpushedRead = GitOps.unpushedCommits(checkout, LISTED);
        if (unpushedRead.isEmpty()) {
            reasons.add("git could not say which of its commits no remote has");
        }
        List<String> unpushed = unpushedRead.orElse(List.of());
        if (!unpushed.isEmpty()) {
            Optional<List<String>> names = stranded(checkout, Holding.PRIMARY, null);
            reasons.add("it holds " + unpushed.size() + (unpushed.size() >= LISTED ? "+" : "")
                    + " commit(s) no remote has (" + preview(unpushed) + ")"
                    + names.filter(n -> !n.isEmpty()).map(n -> ", held by " + preview(n)).orElse("")
                    + "; push them first (a stash entry counts: apply and commit it, or drop it "
                    + "yourself if it is not wanted)");
        }
        if (reasons.isEmpty()) return Optional.empty();
        return Optional.of("the primary clone of mono-repo '" + repo + "' at " + checkout
                + " cannot be removed: " + String.join("; ", reasons) + ". Nothing was changed.");
    }

    private static final String LINKERS_FILE = "skill-manager-linkers";

    /**
     * Note in {@code checkout}'s own {@code .git} that {@code linker} reads it
     * as a link. MRC-17 (#496): {@link #primaryRemovalRefusal} found linking
     * homes only by walking the child-home registry downward, so a home that
     * linked without being registered there ({@code home clone --cache
     * repos=link}) was not seen, and removing the clone took its checkout
     * away. The note lives with the clone it protects, so whoever removes the
     * clone reads it. An entry is only a candidate: it counts while that home
     * still exists and still links to this checkout.
     *
     * <p>Written only where {@code .git} is a directory (a primary or private
     * clone, or the project checkout). Best effort: a note that cannot be
     * written is reported, not fatal.
     */
    public static void recordLinker(Path checkout, SkillStore linker) {
        rewriteLinkers(checkout, linker, true);
    }

    /** Take {@code linker} out of {@code checkout}'s note: it no longer links. */
    public static void dropLinker(Path checkout, SkillStore linker) {
        rewriteLinkers(checkout, linker, false);
    }

    private static void rewriteLinkers(Path checkout, SkillStore linker, boolean add) {
        if (checkout == null || linker == null) return;
        Path gitDir = checkout.resolve(".git");
        if (!Files.isDirectory(gitDir)) return;
        Path file = gitDir.resolve(LINKERS_FILE);
        String home = linker.root().toAbsolutePath().normalize().toString();
        try {
            Set<String> lines = new LinkedHashSet<>();
            if (Files.isRegularFile(file)) {
                for (String line : Files.readAllLines(file)) if (!line.isBlank()) lines.add(line.strip());
            }
            boolean changed = add ? lines.add(home) : lines.remove(home);
            if (!changed) return;
            if (lines.isEmpty()) Files.deleteIfExists(file);
            else Files.writeString(file, String.join("\n", lines) + "\n");
        } catch (IOException | RuntimeException failed) {
            dev.skillmanager.util.Log.warn("could not note in %s that %s links to this checkout: %s",
                    file, home, failed.getMessage());
        }
    }

    /** The homes {@code checkout}'s note names, that still exist. */
    static List<Path> recordedLinkers(Path checkout) {
        Path file = checkout.resolve(".git").resolve(LINKERS_FILE);
        List<Path> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) return out;
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank()) continue;
                Path home = Path.of(line.strip()).toAbsolutePath().normalize();
                if (Files.isDirectory(home)) out.add(home);
            }
        } catch (IOException | RuntimeException unreadable) {
            // No note that can be read: the registry walk is what is left.
        }
        return out;
    }

    /**
     * The clones among the homes {@code store} knows of (registered below it,
     * or noted as linking) whose {@code objects/info/alternates} names this
     * clone's object store: deleting it breaks them. A clone made by hand
     * with {@code --reference} somewhere else cannot be seen from here.
     */
    private static List<String> alternatesUsers(SkillStore store, String repo, Path checkout) {
        Path objects = checkout.resolve(".git").resolve("objects").toAbsolutePath().normalize();
        Set<Path> homes = new LinkedHashSet<>(descendants(store));
        homes.addAll(recordedLinkers(checkout));
        List<String> out = new ArrayList<>();
        for (Path home : homes) {
            Path theirs = MonoRepos.homeCheckout(new SkillStore(home), repo);
            Path file = theirs.resolve(".git").resolve("objects").resolve("info").resolve("alternates");
            if (!Files.isRegularFile(file)) continue;
            try {
                for (String line : Files.readAllLines(file)) {
                    if (line.isBlank()) continue;
                    Path named = theirs.resolve(".git").resolve("objects").resolve(line.strip()).normalize();
                    if (sameDir(named, objects)) {
                        out.add(theirs.toString());
                        break;
                    }
                }
            } catch (IOException | RuntimeException unreadable) {
                out.add(theirs + " (its alternates file cannot be read)");
            }
        }
        return out;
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
        return release(home, repo, false);
    }

    /**
     * @param force delete the files git ignores along with the checkout; what
     *              is deleted is named in the result. Never overrides
     *              uncommitted edits, unmerged commits or an unreadable checkout.
     */
    public static Released release(SkillStore home, String repo, boolean force) throws IOException {
        Holding holds = MonoRepos.holding(home, repo);
        if (!MonoRepos.isInstalled(home, repo)) {
            throw new IOException("'" + repo + "' is not an installed mono-repo of " + home.root());
        }
        Optional<String> refusal = releaseRefusal(home, repo, force);
        if (refusal.isPresent()) throw new IOException(refusal.get());
        Path own = MonoRepos.homeCheckout(home, repo);
        boolean deletes = holds == Holding.WORKTREE || holds == Holding.CLONE || holds == Holding.PRIMARY;
        boolean present = Files.exists(own, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        List<String> discarded = force && deletes && present && GitOps.isGitRepo(own)
                ? authoredIgnoredIfKnown(home, repo, own).orElse(List.of()) : List.of();
        String detail;
        switch (deletes && !present ? Holding.NONE : holds) {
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
                // Asked again HERE, of the tree as it is now: --force deletes
                // ignored files too, and those are custody (MRC-17) unless the
                // caller said to delete them.
                // MRC-22: each question answered by git, or no --force.
                if (failed != null && Files.isDirectory(own)
                        && GitOps.changedPathsIfKnown(own).map(List::isEmpty).orElse(false)
                        && (force || authoredIgnoredIfKnown(home, repo, own).map(List::isEmpty).orElse(false))) {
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
                // The same decision, at the point of deletion: nothing reaches
                // this delete with a directory custody could not read.
                String unreadable = unreadableCheckout(holds, own);
                if (unreadable != null) throw new IOException(unreadable + ". Nothing was changed.");
                Fs.deleteRecursive(own);
                detail = "removed the " + (holds == Holding.PRIMARY ? "primary" : "private")
                        + " clone at " + own;
            }
            case LINK -> {
                MonoRepos.checkout(home, repo).ifPresent(read -> dropLinker(read, home));
                detail = "dropped the link; the parent's checkout is untouched";
            }
            case PROJECT -> detail = "dropped the records; the project checkout is untouched";
            default -> detail = "dropped the records; this home held no checkout"
                    + (deletes ? " (" + own + " was already gone)" : "");
        }
        if (!discarded.isEmpty()) {
            detail += "; --force deleted " + discarded.size() + " ignored path(s) with it: "
                    + String.join(", ", discarded);
        }
        MonoRepos.forget(home, repo);
        return new Released(repo, holds, own, deletes && present, detail);
    }

    /** Why {@code repo} cannot leave {@code home} now, or empty. */
    public static Optional<String> releaseRefusal(SkillStore home, String repo) {
        return releaseRefusal(home, repo, false);
    }

    /**
     * The ONE decision every removal of a checkout reaches: {@code repo
     * release}, {@code uninstall}, {@code remove}, and the store-removal
     * effect of any program ({@code LiveInterpreter.removeFromStore}, which
     * refuses a mono-repo outright and names this path).
     *
     * @param force ignored files do not block; everything else still does
     */
    public static Optional<String> releaseRefusal(SkillStore home, String repo, boolean force) {
        Holding holds = MonoRepos.holding(home, repo);
        if (holds == Holding.PRIMARY) return primaryRemovalRefusal(home, repo, force);
        if (holds != Holding.WORKTREE && holds != Holding.CLONE) return Optional.empty();
        Custody custody = inspect(home, repo);
        if (!custody.blocked()) return Optional.empty();
        if (force && custody.blockedOnlyByIgnored()) return Optional.empty();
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
