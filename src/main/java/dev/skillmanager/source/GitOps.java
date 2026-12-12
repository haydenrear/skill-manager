package dev.skillmanager.source;

import dev.skillmanager.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Shell-out wrapper around {@code git} for the source-tracking flow.
 * ProcessBuilder rather than JGit because we already shell out for
 * {@code git diff --no-index} elsewhere and JGit has quirks around
 * filesystem-path remotes and stash semantics.
 */
public final class GitOps {

    private GitOps() {}

    public static boolean isAvailable() {
        return run(null, List.of("git", "--version")).exit == 0;
    }

    /**
     * Whether {@code dir} is ITSELF a git repository — not whether it happens to
     * sit inside somebody else's checkout.
     *
     * <p><b>This is the boundary that keeps skill-manager out of repositories it
     * does not own.</b> It used to ask {@code rev-parse --is-inside-work-tree},
     * which WALKS UP: a Skill Manager home resolved inside a git working tree
     * (a run-scoped store under a repository's {@code build/} dir, a per-agent
     * home under a run directory) made every unit dir in it answer "yes" for the
     * ENCLOSING repository. Every git command downstream of that answer then ran
     * against the enclosing repository too. The measured consequence was
     * {@link #setOrigin} rewriting a real repository's {@code remote.origin.url}
     * to a vendored source directory — silently, once per curated unit, with the
     * last unit installed left behind as the value. Worktrees share
     * {@code .git/config}, so the primary checkout went with it.
     *
     * <p>Every caller in this codebase means "is this directory its own
     * repository": a unit checkout, a store dir, a clone source. None of them
     * wants an answer about an enclosing tree, and
     * {@code ChildHomeMaterializer.carriesGitDirectory} had already worked
     * around the walk-up locally before this was fixed at the source.
     *
     * <p>{@code rev-parse --show-toplevel} compared against {@code dir} rather
     * than a {@code .git} probe: a LINKED WORKTREE is its own repository root but
     * carries {@code .git} as a FILE, and a {@code Files.isDirectory(.git)} test
     * would wrongly reject it.
     */
    public static boolean isGitRepo(Path dir) {
        return isRepoRoot(dir);
    }

    /**
     * {@code dir} is the top level of a working tree.
     *
     * <p>Deliberately NOT {@code git config --local --get ...}, which reads like
     * a scoping mechanism and is not one: git DISCOVERS the repository by
     * walking up, and {@code --local} then names THAT repository's config file.
     * Measured on git 2.50.1 — from a plain directory nested inside a checkout,
     * {@code git -C <nested> --no-optional-locks config --local --get
     * remote.origin.url} prints the enclosing repository's URL, exactly as
     * {@code git remote get-url origin} does. The scope has to come from asking
     * where the top level IS.
     */
    private static boolean isRepoRoot(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return false;
        Result r = run(dir, List.of("git", "rev-parse", "--show-toplevel"));
        if (r.exit != 0) return false;
        String top = r.stdout.trim();
        if (top.isBlank()) return false;
        Path toplevel = Path.of(top);
        try {
            // isSameFile, not equals: /tmp vs /private/tmp and any other
            // symlinked path would otherwise read as a different directory and
            // turn every root into a non-root.
            return Files.isSameFile(toplevel, dir);
        } catch (IOException e) {
            return toplevel.toAbsolutePath().normalize()
                    .equals(dir.toAbsolutePath().normalize());
        }
    }

    /**
     * Whether {@code dir} is INSIDE a git working tree: at its top level or
     * anywhere below it (MRC-12, #475).
     *
     * <p>This is the other question, and it is asked on purpose.
     * {@link #isGitRepo} answers "is this directory its own repository", which
     * is what keeps skill-manager out of a checkout it merely sits in. A
     * mono-repo MEMBER is the case where the walk-up is the right answer: its
     * unit directory is a path inside the repository's one checkout, so it is
     * git-tracked without being a repository root.
     *
     * <p><b>Ask this only of a directory a record says belongs to a
     * repository</b> (a member's directory, a built-source path). Asked of an
     * arbitrary directory it is the #412 mistake again. {@link #repoRoot} is
     * where the git commands for such a directory run.
     */
    public static boolean isInsideRepo(Path dir) {
        return repoRoot(dir) != null;
    }

    /**
     * The top level of the working tree {@code dir} is inside, or null when it
     * is inside none. For a repository root this is {@code dir} itself.
     */
    public static Path repoRoot(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        Result r = run(dir, List.of("git", "rev-parse", "--show-toplevel"));
        String top = r.stdout.trim();
        if (r.exit != 0 || top.isBlank() || top.contains("\n")) return null;
        Path toplevel = Path.of(top);
        return Files.isDirectory(toplevel) ? toplevel : null;
    }

    /**
     * {@code dir}'s path from the top level of the working tree it is inside,
     * {@code '/'}-separated with no trailing slash; {@code ""} at the top
     * level; null when {@code dir} is inside no working tree.
     */
    public static String pathInRepo(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        Result r = run(dir, List.of("git", "rev-parse", "--show-prefix"));
        if (r.exit != 0) return null;
        String prefix = r.stdout.strip();
        while (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
        return prefix;
    }

    /**
     * {@link #cleanTree} for a directory INSIDE a repository: the git tree id
     * of {@code dir} when its subtree is exactly what HEAD holds, or empty on
     * any doubt, including when {@code dir} is a repository root (ask
     * {@link #cleanCommit}) or inside no repository. The cheap content
     * identity of a mono-repo member, which has no commit of its own.
     */
    public static java.util.Optional<String> cleanSubtree(Path dir) {
        Path root = repoRoot(dir);
        String rel = pathInRepo(dir);
        if (root == null || rel == null || rel.isEmpty()) return java.util.Optional.empty();
        return cleanTree(root, rel);
    }

    /**
     * What a unit directory's own Git metadata says about it -- #412.
     *
     * <ul>
     *   <li>{@link #OWN}: {@code dir} is the top level of a working tree whose
     *       repository git resolved from {@code dir}'s own {@code .git}
     *       (a directory, or the gitfile of a linked worktree).</li>
     *   <li>{@link #ABSENT}: {@code dir} carries no {@code .git} entry at all.
     *       Deliberately not "damaged": a unit installed without Git is #333's
     *       question, and nothing here changes how it is treated.</li>
     *   <li>{@link #DAMAGED}: {@code dir} carries a {@code .git} that git does
     *       not accept as {@code dir}'s repository -- HEAD or config missing,
     *       a gitfile to nowhere, or a toplevel that is not {@code dir}.</li>
     *   <li>{@link #UNVERIFIED}: git is not on PATH, so nothing can be said.</li>
     * </ul>
     */
    public enum UnitGitState { OWN, ABSENT, DAMAGED, UNVERIFIED }

    /**
     * The identity git bound for a unit directory: the expected root, and the
     * absolute toplevel / git-dir / common-dir git actually resolved for it.
     * {@code reason} says why a non-{@link UnitGitState#OWN} answer was given.
     */
    public record UnitGitIdentity(UnitGitState state, Path unitRoot, Path toplevel,
                                  Path gitDir, Path commonDir, String reason) {
        public boolean damaged() { return state == UnitGitState.DAMAGED; }
    }

    /**
     * Bind {@code dir} to the repository git resolves for it, before anything
     * interprets its HEAD or refs -- #412.
     *
     * <h2>What went wrong</h2>
     *
     * <p>In a consumer close-out on 0.28.2, units in a home inside an
     * application checkout had {@code .git} directories missing HEAD and
     * config. Git does not accept such a directory as a repository, so
     * {@code git -C <unit> rev-parse} kept DISCOVERING upward and answered for
     * the application. The gate then read the application's branches as the
     * unit's unpublished history, called the unit diverged, and recommended
     * {@code unit publish}. Nothing was published; the report was false, and
     * following it would have published application commits as a skill.
     *
     * <h2>How it is bound</h2>
     *
     * <p>{@code rev-parse --show-toplevel --absolute-git-dir --git-common-dir}
     * is asked with discovery confined to {@code dir} (see {@link #run}: a
     * directory carrying {@code .git} gets {@code GIT_CEILING_DIRECTORIES} at
     * its parent), and the toplevel must be {@code dir} itself. A
     * {@code .git} directory without {@code HEAD} or {@code config} is
     * DAMAGED even where git would tolerate it: a unit whose config is gone
     * has lost its remotes, and "cannot tell" is never "safe".
     *
     * <p>Reads only: nothing under {@code .git} is created, repaired or
     * deleted, so a partial repository stays exactly as found for recovery.
     */
    public static UnitGitIdentity unitGitIdentity(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return new UnitGitIdentity(UnitGitState.ABSENT, dir, null, null, null, "not a directory");
        }
        Path dotGit = dir.resolve(".git");
        if (!Files.exists(dotGit, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return new UnitGitIdentity(UnitGitState.ABSENT, dir, null, null, null, "no .git");
        }
        if (!isAvailable()) {
            return new UnitGitIdentity(UnitGitState.UNVERIFIED, dir, null, null, null, "git is not on PATH");
        }
        if (Files.isDirectory(dotGit, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            List<String> lost = new java.util.ArrayList<>();
            if (!Files.exists(dotGit.resolve("HEAD"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) lost.add("HEAD");
            if (!Files.exists(dotGit.resolve("config"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) lost.add("config");
            if (!lost.isEmpty()) {
                return new UnitGitIdentity(UnitGitState.DAMAGED, dir, null, null, null,
                        ".git is partial: " + String.join(" and ", lost) + " missing");
            }
        }
        Result r = run(dir, List.of("git", "rev-parse", "--show-toplevel",
                "--absolute-git-dir", "--git-common-dir"));
        String[] lines = r.stdout.trim().split("\\R");
        if (r.exit != 0 || lines.length < 3) {
            String first = r.stdout.trim().isEmpty() ? "rc=" + r.exit : r.stdout.trim().split("\\R")[0];
            return new UnitGitIdentity(UnitGitState.DAMAGED, dir, null, null, null,
                    "git does not accept its .git as a repository (" + first + ")");
        }
        Path toplevel = Path.of(lines[0].trim());
        Path gitDir = Path.of(lines[1].trim());
        Path common = Path.of(lines[2].trim());
        if (!common.isAbsolute()) common = dir.resolve(common).normalize();
        if (!sameDirectory(toplevel, dir)) {
            return new UnitGitIdentity(UnitGitState.DAMAGED, dir, toplevel, gitDir, common,
                    "git resolved a repository whose top level is not this unit");
        }
        return new UnitGitIdentity(UnitGitState.OWN, dir, toplevel, gitDir, common, null);
    }

    private static boolean sameDirectory(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    /**
     * The commit that IS {@code dir}'s content, or empty when the commit alone
     * cannot say so. #410: this is the cheap identity for a directory that is a
     * git checkout, meant to be reused wherever a caller was about to hash a
     * whole tree.
     *
     * <p><b>Local and content-free.</b> Everything here is {@code rev-parse},
     * {@code status} and {@code ls-files}: no network, no file contents read by
     * this process. Git may stat the tree, and may re-hash files whose stat
     * information moved; {@code --no-optional-locks} means it never writes
     * {@code .git/index} back, so asking leaves the checkout untouched.
     *
     * <p>Empty, meaning "fall back to reading the bytes", for each of the cases
     * where a clean status would be a claim the commit cannot back:
     *
     * <ul>
     *   <li>{@code dir} is not its own repository ({@link #unitGitIdentity}), so
     *       an answer would be about an enclosing tree.</li>
     *   <li>the status shows anything that is content. A path
     *       {@code notContent} accepts does not count: an untracked
     *       {@code __pycache__} changes no unit.</li>
     *   <li>the index holds an {@code assume-unchanged} or {@code skip-worktree}
     *       path, which {@code status} is blind to by construction. The one
     *       exception is a path an install excluded (#261): it is under a declared
     *       exclusion of a {@link SparseInstall} checkout AND absent from disk, so
     *       the commit still says everything about what is there. A file at such
     *       a path, or a {@code --skip-worktree} on any other path, is the hole
     *       this case exists to close and still reads as not clean.</li>
     *   <li>{@code .git/info/exclude} carries a rule. It is a machine-local
     *       ignore list git cannot be told to disregard, and
     *       {@code GitIgnoreRules} refuses it for the same reason.</li>
     * </ul>
     *
     * <p>What the status is asked is pinned rather than inherited, since a
     * user's git config is not an input to a unit's identity:
     * {@code status.showUntrackedFiles}, {@code core.fileMode} (a chmod is a
     * content change to the digest this replaces) and {@code core.excludesFile}.
     * A path ignored by the unit's own committed {@code .gitignore} stays
     * invisible: an ignored file is not part of a unit's identity.
     *
     * @param notContent unit-relative {@code '/'}-separated paths that do not
     *                   count as a change
     */
    public static java.util.Optional<String> cleanCommit(Path dir,
                                                         java.util.function.Predicate<String> notContent) {
        UnitGitIdentity identity = unitGitIdentity(dir);
        if (identity.state() != UnitGitState.OWN) return java.util.Optional.empty();
        if (carriesLocalExcludes(identity.commonDir())) return java.util.Optional.empty();
        Result head = run(dir, List.of("git", "rev-parse", "--verify", "--quiet", "HEAD^{commit}"));
        String commit = head.stdout.trim();
        if (head.exit != 0 || !commit.matches("[0-9a-f]{40,64}")) return java.util.Optional.empty();
        Result status = run(dir, List.of("git", "--no-optional-locks",
                "-c", "core.fileMode=true", "-c", "core.excludesFile=/dev/null",
                "status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignore-submodules=none"));
        if (status.exit != 0 || !statusIsClean(status.stdout, notContent)) return java.util.Optional.empty();
        Result index = run(dir, List.of("git", "--no-optional-locks", "ls-files", "-v", "-z"));
        if (index.exit != 0 || hidesPaths(dir, index.stdout)) return java.util.Optional.empty();
        return java.util.Optional.of(commit);
    }

    /**
     * The git tree id of {@code rel} in a checkout whose {@code rel} subtree is
     * exactly what HEAD holds, or empty on any doubt. {@link #cleanCommit} scoped
     * to one subdirectory: a pathspec'd status stats and hashes only that subtree,
     * so it stays cheap however large the unit is and however stale its index.
     *
     * @param rel unit-relative {@code '/'}-separated directory
     */
    public static java.util.Optional<String> cleanTree(Path dir, String rel) {
        if (rel == null || rel.isBlank()) return java.util.Optional.empty();
        UnitGitIdentity identity = unitGitIdentity(dir);
        if (identity.state() != UnitGitState.OWN) return java.util.Optional.empty();
        if (carriesLocalExcludes(identity.commonDir())) return java.util.Optional.empty();
        Result tree = run(dir, List.of("git", "rev-parse", "--verify", "--quiet", "HEAD:" + rel));
        String id = tree.stdout.trim();
        if (tree.exit != 0 || !id.matches("[0-9a-f]{40,64}")) return java.util.Optional.empty();
        Result status = run(dir, List.of("git", "--no-optional-locks",
                "-c", "core.fileMode=true", "-c", "core.excludesFile=/dev/null",
                "status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignore-submodules=none",
                "--", rel));
        if (status.exit != 0 || !statusIsClean(status.stdout, path -> false)) return java.util.Optional.empty();
        Result index = run(dir, List.of("git", "--no-optional-locks", "ls-files", "-v", "-z", "--", rel));
        if (index.exit != 0 || hidesPaths(dir, index.stdout)) return java.util.Optional.empty();
        return java.util.Optional.of(id);
    }

    /**
     * Bring the stat data in {@code dir}'s index up to date, for a checkout that
     * has just been copied: a copy keeps every mtime and gets a new inode and
     * ctime, so every entry mismatches and the next {@code git status} re-hashes
     * the tree. Only the index changes. Skip-worktree entries are left alone, so a
     * sparse checkout's absent paths stay absent and no blob is fetched.
     *
     * <p>Refused unless the repository's git directory lives inside {@code dir}:
     * a {@code .git} file pointing at another checkout would have that checkout's
     * index written.
     *
     * @return null when refreshed, otherwise why it was not
     */
    public static String refreshIndex(Path dir) {
        UnitGitIdentity identity = unitGitIdentity(dir);
        if (identity.state() != UnitGitState.OWN) return identity.reason();
        try {
            Path real = dir.toRealPath();
            if (!identity.gitDir().toRealPath().startsWith(real)
                    || !identity.commonDir().toRealPath().startsWith(real)) {
                return "its git directory is outside the checkout";
            }
        } catch (IOException e) {
            return e.getMessage();
        }
        Result refresh = run(dir, List.of("git", "-c", "core.fsmonitor=false",
                "update-index", "-q", "--ignore-submodules", "--refresh"));
        return refresh.exit == 0 ? null
                : "git update-index exited " + refresh.exit + ": " + refresh.stdout.strip();
    }

    /**
     * Whether every {@code status --porcelain=v1 -z} record names a non-content
     * path. A rename or copy is never clean (its second path follows in the next
     * record), and a record that is not {@code XY path}, such as a warning on the
     * merged stderr, reads as not clean: the fallback is only slower.
     */
    private static boolean statusIsClean(String output,
                                         java.util.function.Predicate<String> notContent) {
        for (String record : output.split("\0")) {
            String trimmed = record.strip();
            if (trimmed.isEmpty()) continue;
            if (record.length() < 4 || record.charAt(2) != ' ') return false;
            if (record.charAt(0) == 'R' || record.charAt(0) == 'C'
                    || record.charAt(1) == 'R' || record.charAt(1) == 'C') return false;
            String rel = record.substring(3).strip();
            if (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
            if (!notContent.test(rel)) return false;
        }
        return true;
    }

    /**
     * {@code H} is an ordinary cached path; anything else is one {@code status}
     * would not report, except an install-excluded path that is really absent.
     */
    private static boolean hidesPaths(Path dir, String lsFilesV) {
        java.util.Optional<java.util.Set<String>> exclusions = null;
        for (String record : lsFilesV.split("\0")) {
            String trimmed = record.strip();
            if (trimmed.isEmpty() || trimmed.charAt(0) == 'H') continue;
            if (trimmed.charAt(0) != 'S' || record.length() < 3) return true;
            if (exclusions == null) exclusions = SparseInstall.managedExclusions(dir);
            String path = record.substring(2);
            if (exclusions.isEmpty() || !SparseInstall.isExcluded(path, exclusions.get())
                    || Files.exists(dir.resolve(path), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return true;
            }
        }
        return false;
    }

    private static boolean carriesLocalExcludes(Path commonDir) {
        if (commonDir == null) return true;
        Path exclude = commonDir.resolve("info/exclude");
        if (!Files.isRegularFile(exclude)) return false;
        try {
            return Files.readAllLines(exclude).stream()
                    .map(String::strip)
                    .anyMatch(line -> !line.isEmpty() && !line.startsWith("#"));
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * Git ran and did not answer a question about a working tree or its
     * history (MRC-22, #507 review R1). CHECKED, and not an IOException, so
     * that no caller can let it fall through as "clean", "no changes" or "no
     * HEAD": each one decides, at the call, what "cannot say" means for it --
     * a caller that deletes, resets or retires refuses; a caller that reports
     * says it cannot say.
     */
    public static final class Unreadable extends Exception {
        public Unreadable(Path dir, String question, String said) {
            super("git could not answer `" + question + "` in " + dir
                    + (said == null || said.isBlank() ? "" : ": " + said.strip().lines().findFirst().orElse("")));
        }
    }

    /**
     * The commit HEAD names, or null. Null means "no answer" as much as "no
     * commit": a reporting caller only. A caller that decides anything from
     * HEAD asks {@link #headHashKnown}.
     */
    public static String headHash(Path dir) {
        Result r = run(dir, List.of("git", "rev-parse", "HEAD"));
        return r.exit == 0 ? r.stdout.trim() : null;
    }

    /**
     * The commit HEAD names; null ONLY for an unborn HEAD (a branch with no
     * commit yet). A HEAD naming an object that is not there, or any other
     * failure, is {@link Unreadable} (MRC-22 review R1).
     */
    public static String headHashKnown(Path dir) throws Unreadable {
        Result r = run(dir, List.of("git", "rev-parse", "--verify", "--quiet", "HEAD" + COMMIT));
        String sha = r.stdout.strip();
        if (r.exit == 0 && sha.matches("[0-9a-f]{40,64}")) return sha;
        Result sym = run(dir, List.of("git", "symbolic-ref", "-q", "HEAD"));
        if (sym.exit == 0 && !sym.stdout.isBlank()) {
            Result ref = run(dir, List.of("git", "show-ref", "--verify", "--quiet", sym.stdout.strip()));
            if (ref.exit == 1) return null;
        }
        throw new Unreadable(dir, "git rev-parse HEAD", r.stdout);
    }

    public static String originUrl(Path dir) {
        return remoteUrl(dir, "origin");
    }

    /**
     * The URL of a named remote of the repository AT {@code dir}, or null when
     * {@code dir} is not itself a repository or has no such remote.
     *
     * <p>The root gate is the point: without it a plain directory inside
     * somebody's checkout reports that checkout's remote, and callers that then
     * WRITE (see {@link #setOrigin}) write to that checkout.
     */
    public static String remoteUrl(Path dir, String remote) {
        if (remote == null || remote.isBlank()) return null;
        if (!isRepoRoot(dir)) return null;
        Result r = run(dir, List.of("git", "remote", "get-url", remote.trim()));
        return r.exit == 0 && !r.stdout.trim().isBlank() ? r.stdout.trim() : null;
    }

    /**
     * Branch name (named branch), tag name (detached HEAD on a tag), or null
     * (detached HEAD on a sha). Drives {@code sync --git-latest}.
     */
    public static String detectInstallRef(Path dir) {
        Result branch = run(dir, List.of("git", "symbolic-ref", "--short", "--quiet", "HEAD"));
        if (branch.exit == 0 && !branch.stdout.trim().isBlank()) return branch.stdout.trim();
        Result tag = run(dir, List.of("git", "describe", "--tags", "--exact-match", "HEAD"));
        if (tag.exit == 0 && !tag.stdout.trim().isBlank()) return tag.stdout.trim();
        return null;
    }

    /**
     * Point {@code dir}'s own {@code origin} at {@code url}.
     *
     * <p>Refuses — loudly, and without writing anything — when {@code dir} is not
     * a repository root. Both branches below are destructive against the wrong
     * repository: {@code set-url} repoints an existing remote, and {@code add}
     * gives a repository that had no origin one pointing at a source directory.
     * A caller that reaches here with a non-root has already made a mistake, so
     * this says so rather than failing silently.
     */
    public static boolean setOrigin(Path dir, String url) {
        if (!isRepoRoot(dir)) {
            Log.warn("refusing to set origin on %s: not a git repository root"
                    + " (a nested directory's git commands would write to the enclosing checkout)",
                    dir);
            return false;
        }
        if (originUrl(dir) != null) {
            return run(dir, List.of("git", "remote", "set-url", "origin", url)).exit == 0;
        }
        return run(dir, List.of("git", "remote", "add", "origin", url)).exit == 0;
    }

    public static boolean initLocalSnapshot(Path dir, String originUrl) {
        if (!Files.isDirectory(dir) || originUrl == null || originUrl.isBlank()) return false;
        Result init = run(dir, List.of("git", "init", "-b", "main", "--quiet"));
        if (init.exit != 0) {
            init = run(dir, List.of("git", "init", "--quiet"));
            if (init.exit != 0) return false;
            run(dir, List.of("git", "symbolic-ref", "HEAD", "refs/heads/main"));
        }
        if (!setOrigin(dir, originUrl)) return false;
        if (run(dir, List.of("git", "add", "-A")).exit != 0) return false;
        Result commit = run(dir, List.of("git",
                "-c", "user.email=skill-manager@localhost",
                "-c", "user.name=skill-manager",
                "commit", "--quiet", "-m", "skill-manager local onboard snapshot"));
        return commit.exit == 0 || headHash(dir) != null;
    }

    /**
     * Every ref in the repository as {@code <objectname> <refname>} lines,
     * sorted by refname — or null when git cannot answer.
     *
     * <p><b>HEAD is not a summary of a git repository.</b> This exists because
     * asking only {@code rev-parse HEAD} treats "I cannot see inside
     * {@code .git}" as "nothing is in there": a commit on a side branch the agent
     * switched away from, a {@code git stash}, a tag, a note and a fetched ref
     * all leave HEAD exactly where it was. Reconciling a home on that answer
     * destroys every one of them — measured, on a real unit: a side-branch commit
     * and a stash both came back {@code cat-file -e} exit 128 after a plain
     * downward sync that reported "the destination held no local work".
     *
     * <p>{@code for-each-ref refs/} rather than {@code show-ref}: it names the
     * scope explicitly, it includes {@code refs/stash} (which is what makes a
     * stash visible at all), and for an ANNOTATED tag {@code %(objectname)} is
     * the tag object, so a tag that adds no commit is still a change. HEAD is
     * appended by the caller, because it is not a ref under {@code refs/}.
     *
     * <p>What it deliberately does NOT do is ask about reachability. A ref
     * DELETION and an annotated tag are both invisible to
     * {@code rev-list --all --not <rev>}, and the whole point here is to stop
     * converting "cannot see" into "nothing there". The cost is named where it is
     * read: a fetched remote-tracking ref and a deleted merged branch both read
     * as "moved on", which is a conflict a human resolves rather than an edit
     * nobody sees again.
     */
    public static String refListing(Path dir) {
        Result r = run(dir, List.of("git", "for-each-ref",
                "--format=%(objectname) %(refname)", "refs/"));
        return r.exit == 0 ? r.stdout : null;
    }

    /**
     * Is this checkout's HEAD reachable from a <b>remote-tracking</b> ref?
     *
     * <h2>Why "unmodified" was not enough — MAJOR 1 of PR #255's review</h2>
     *
     * <p>{@code home close-out}'s DEF-101 exemption cleared a unit on the
     * strength of "the destination declares it" plus "the worktree has not
     * modified it since its materialization record was written". The reviewer
     * built the case that defeats it with the real CLI: a home whose
     * clone-time baseline was stamped OVER commits that were never pushed. The
     * gate printed <em>"nothing in this worktree's copy exists only here"</em>
     * in the same document where the CLI printed
     * {@code NO_GIT_REMOTE: git-tracked but no origin remote configured}. Two
     * readers, one wrong answer, inside a gate whose entire job is to refuse
     * when work would be destroyed.
     *
     * <p>The precondition is ordinary rather than exotic:
     * {@code recordCloneBaselines} stamps {@code gitStateOf(dir)} over whatever
     * is in the tree, and {@code home clone} is how {@code bootstrap-home.sh}
     * makes every ticket worktree home in this epic.
     *
     * <p>So this asks for POSITIVE EVIDENCE OF PUBLICATION instead: is HEAD an
     * ancestor of, or equal to, some {@code refs/remotes/**} ref. That is a
     * local question with a local answer — no fetch, no network, no
     * availability assumption — and it is the strongest thing that can honestly
     * be claimed offline. It deliberately does NOT prove the remote is
     * reachable or that the declared coordinate resolves; a gate cannot promise
     * that without a network call, and the remedy text says only what was
     * checked.
     *
     * @return the remote-tracking ref that contains HEAD, or {@code null} when
     *         nothing does — including when this is not a git checkout at all,
     *         which is "cannot show it is published" and never "it is fine"
     */
    public static String publishedRefContaining(Path dir) {
        if (!isGitRepo(dir)) return null;
        String head = headHash(dir);
        if (head == null || head.isBlank()) return null;
        Result r = run(dir, List.of("git", "for-each-ref",
                "--format=%(objectname) %(refname)", "refs/remotes/"));
        if (r.exit != 0 || r.stdout == null || r.stdout.isBlank()) return null;
        for (String line : r.stdout.split("\n")) {
            String[] parts = line.trim().split("\\s+", 2);
            if (parts.length != 2) continue;
            // isAncestor is reflexive here by design: HEAD == the remote tip is
            // the commonest published case, and `git merge-base --is-ancestor X X`
            // answers true.
            if (isAncestor(dir, head, parts[0])) return parts[1];
        }
        return null;
    }

    /**
     * Whether {@code object} is reachable from some {@code refs/remotes/**} ref
     * of {@code dir} — the same offline evidence of publication
     * {@link #publishedRefContaining} asks for HEAD, asked of any object.
     *
     * <p>{@code for-each-ref --contains} peels an annotated tag to its commit.
     * A stash is a commit that no remote ever contains, so it always reads as
     * unpublished; an object that is not a commit-ish makes git exit non-zero,
     * which reads the same way — the conservative answer.
     */
    public static boolean isPublished(Path dir, String object) {
        if (object == null || object.isBlank()) return false;
        Result r = run(dir, List.of("git", "for-each-ref", "--count=1",
                "--contains", object.trim(), "--format=%(refname)", "refs/remotes/"));
        return r.exit == 0 && r.stdout != null && !r.stdout.isBlank();
    }

    /**
     * Refresh every remote-tracking ref, quietly. False when any remote could
     * not be reached — the caller keeps whatever the refs said before.
     */
    public static boolean fetchAllRemotes(Path dir) {
        if (!isGitRepo(dir)) return false;
        return run(dir, List.of("git", "fetch", "--all", "--no-tags", "--quiet")).exit == 0;
    }

    /**
     * {@code git status --porcelain}. MRC-22 review R1: a failed status used
     * to come back as {@code ""}, "nothing changed", and callers then reset
     * or retired over edits the failure hid.
     */
    public static String porcelainStatus(Path dir) throws Unreadable {
        Result r = run(dir, List.of("git", "status", "--porcelain"));
        if (r.exit != 0) throw new Unreadable(dir, "git status", r.stdout);
        return r.stdout;
    }

    public static boolean hasWorktreeChanges(Path dir) throws Unreadable {
        return !porcelainStatus(dir).isBlank();
    }

    /**
     * {@link #porcelainStatus} without the opportunistic index refresh.
     *
     * <p>A plain {@code git status} rewrites {@code .git/index} whenever stat
     * information is stale, which is nearly always after a copy. Readers that
     * must not change a byte of the tree they are asked about -- a dry-run
     * reconcile, a teardown gate -- ask this instead: {@code --no-optional-locks}
     * makes git skip that write. Same output, same exit code.
     */
    public static String porcelainStatusNoLock(Path dir) {
        Result r = run(dir, List.of("git", "--no-optional-locks", "status", "--porcelain"));
        return r.exit == 0 ? r.stdout : null;
    }

    public static boolean isDirty(Path dir, String baselineHash) throws Unreadable {
        if (hasWorktreeChanges(dir)) return true;
        if (baselineHash == null || baselineHash.isBlank()) return false;
        String head = headHashKnown(dir);
        return head != null && !head.equals(baselineHash);
    }

    public static boolean isAncestor(Path dir, String ancestor, String descendant) {
        if (ancestor == null || ancestor.isBlank() || descendant == null || descendant.isBlank()) {
            return false;
        }
        return run(dir, List.of("git", "merge-base", "--is-ancestor", ancestor, descendant)).exit == 0;
    }

    /**
     * Whether every object in {@code objects} is reachable from some ref of
     * {@code dir} -- {@code refs/*} or HEAD, so a side branch, a remote-tracking
     * ref, a tag or a stash in {@code dir} all count as "holding" it.
     *
     * <p>One {@code rev-list --stdin --not --all} rather than one
     * {@code merge-base --is-ancestor} per object per ref: a real store copy
     * carries a few dozen refs on each side, and asking about ancestry of the
     * HEAD alone was measured false on every one of them (feature branches and
     * remote-tracking refs are not ancestors of {@code main} in either home,
     * while being identical in both). An object {@code dir} does not have at
     * all makes rev-list exit non-zero, which reads as "not contained" -- the
     * conservative answer.
     */
    public static boolean containsAll(Path dir, java.util.Collection<String> objects) {
        if (objects == null || objects.isEmpty()) return true;
        ProcessBuilder pb = new ProcessBuilder(List.of("git", "rev-list", "--stdin", "--not", "--all"))
                .redirectErrorStream(true);
        pb.directory(dir.toFile());
        confineDiscovery(pb, dir);
        try {
            Process p = pb.start();
            try (java.io.Writer w = new java.io.OutputStreamWriter(p.getOutputStream(),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                for (String object : objects) {
                    if (object == null || object.isBlank()) continue;
                    w.write(object.trim());
                    w.write('\n');
                }
            }
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            return p.waitFor() == 0 && out.toString().isBlank();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Files left in unmerged ({@code UU}) state after a failed merge or stash pop. */
    public static List<String> unmergedFiles(Path dir) {
        Result r = run(dir, List.of("git", "diff", "--name-only", "--diff-filter=U"));
        if (r.exit != 0 || r.stdout.isBlank()) return List.of();
        return List.of(r.stdout.trim().split("\\r?\\n"));
    }

    /**
     * {@link #unmergedFiles}, or EMPTY when git cannot say (MRC-22 review R1):
     * for a caller that would CLEAR a recorded conflict on "none left".
     */
    public static java.util.Optional<List<String>> unmergedFilesIfKnown(Path dir) {
        Result r = run(dir, List.of("git", "diff", "--name-only", "--diff-filter=U"));
        if (r.exit != 0) return java.util.Optional.empty();
        return java.util.Optional.of(r.stdout.isBlank() ? List.of() : List.of(r.stdout.trim().split("\\r?\\n")));
    }

    /** One row of {@code git ls-files --stage}: the tracked mode, object and path. */
    public record IndexEntry(String mode, String objectId, String path) {}

    /**
     * Every tracked entry in {@code dir}'s index, with the MODE git records for
     * it.
     *
     * <p>The mode is the point. {@code git status} tells you a path changed; it
     * does not tell you that git holds it at {@code 120000} while the working
     * tree holds a directory, which is the shape a dereferenced store link
     * makes and the one no commit can reconcile. See
     * {@link DereferencedStoreLinks}.
     *
     * <p>Stage-0 rows only. An unmerged path appears at stages 1-3 and is a
     * different question, asked by {@link #unmergedFiles}; folding the two
     * together would let a conflicted index masquerade as a materialization.
     */
    public static List<IndexEntry> indexEntries(Path dir) {
        Result r = run(dir, List.of("git", "ls-files", "--stage"));
        if (r.exit != 0 || r.stdout.isBlank()) return List.of();
        List<IndexEntry> out = new java.util.ArrayList<>();
        for (String line : r.stdout.split("\\r?\\n")) {
            if (line.isBlank()) continue;
            int tab = line.indexOf('\t');
            if (tab < 0) continue;
            String[] meta = line.substring(0, tab).trim().split("\\s+");
            if (meta.length < 3) continue;
            if (!"0".equals(meta[2])) continue;
            out.add(new IndexEntry(meta[0], meta[1], line.substring(tab + 1)));
        }
        return List.copyOf(out);
    }

    /**
     * The contents of a blob as text, or {@code null} when it cannot be read.
     * Used to recover the TARGET of a symlink git still tracks after the
     * working tree stopped holding one.
     */
    public static String blobText(Path dir, String objectId) {
        if (objectId == null || objectId.isBlank()) return null;
        Result r = run(dir, List.of("git", "cat-file", "-p", objectId));
        return r.exit == 0 ? r.stdout : null;
    }

    /**
     * Whether {@code dir} is in the middle of a merge — {@code MERGE_HEAD}
     * exists.
     *
     * <p>Distinct from "are there unmerged paths", and the difference is the
     * whole of HIS-4's link 2. The state measured on the operator's home had
     * unmerged index stages and <b>no {@code MERGE_HEAD}</b>: residue of a
     * failed {@code git stash pop}, not a merge in progress. The remedy printed
     * for it — {@code git add} then {@code git commit} — is the remedy for a
     * merge in progress, and it cannot clear a stash-pop residue.
     */
    public static boolean isMidMerge(Path dir) {
        return Files.isRegularFile(gitDir(dir).resolve("MERGE_HEAD"));
    }

    /**
     * {@code git checkout -- <paths>}: restore these paths in the working tree
     * from the index. Best-effort; a path the index does not hold is simply not
     * restored.
     */
    public static boolean checkoutPaths(Path dir, java.util.Collection<String> paths) {
        if (paths == null || paths.isEmpty()) return true;
        List<String> argv = new java.util.ArrayList<>(List.of("git", "checkout", "--"));
        argv.addAll(paths);
        return run(dir, argv).exit == 0;
    }

    /** Whether {@code dir} carries at least one stash entry. */
    public static boolean hasStash(Path dir) {
        Result r = run(dir, List.of("git", "stash", "list"));
        return r.exit == 0 && !r.stdout.isBlank();
    }

    /**
     * The repository's git directory. Usually {@code dir/.git}, but a store
     * copy that was materialized from a worktree can carry a {@code .git} FILE
     * naming somewhere else, and asking git is the only way to be right.
     */
    private static Path gitDir(Path dir) {
        Result r = run(dir, List.of("git", "rev-parse", "--absolute-git-dir"));
        if (r.exit == 0 && !r.stdout.isBlank()) return Path.of(r.stdout.trim());
        return dir.resolve(".git");
    }

    /**
     * {@code git stash push --include-untracked}. Returns true if anything was
     * stashed (working tree had changes), false if the tree was clean (nothing
     * to do) or the stash failed.
     */
    private static boolean stashAll(Path dir, String message) throws Unreadable {
        if (porcelainStatus(dir).isBlank()) return false;
        Result r = run(dir, List.of("git",
                "-c", "user.email=skill-manager@localhost",
                "-c", "user.name=skill-manager",
                "stash", "push", "--include-untracked", "-m", message));
        return r.exit == 0;
    }

    /**
     * The outcome of {@link #setAside}: {@code failure} null means the tree is
     * clean now, and {@code stashed} says whether a pop is owed.
     */
    public record SetAside(boolean stashed, String failure) {
        public boolean ok() { return failure == null; }
    }

    /**
     * Stash everything, for a caller about to do something that a
     * {@code reset --hard} may have to undo (#428 R1, #434 F1). {@link #stashAll}
     * answers false both for "nothing to stash" and for "the stash FAILED", and
     * only the first may proceed: a reset after the second destroys the edits
     * the stash never took. So ask the tree first, and after a stash ask again
     * that it is really clean.
     *
     * <p>On failure the tree is as it was — nothing is stashed — and
     * {@code failure} says why, for the caller's refusal.
     */
    public static SetAside setAside(Path dir, String message) {
        boolean stashed = false;
        try {
            if (porcelainStatus(dir).isBlank()) return new SetAside(false, null);
            stashed = stashAll(dir, message);
            if (stashed && porcelainStatus(dir).isBlank()) return new SetAside(true, null);
        } catch (Unreadable unreadable) {
            // MRC-22 review R1: "cannot say" is not "clean"; the caller resets next.
            if (stashed) stashPop(dir);
            return new SetAside(false, unreadable.getMessage() + ", so nothing shows the tree holds no "
                    + "local edits; refusing to reset over them — nothing was changed");
        }
        if (stashed) stashPop(dir);
        return new SetAside(false, "could not set the local edits aside (git stash "
                + (stashed ? "left the tree dirty" : "failed")
                + "); refusing to reset over them — nothing was changed");
    }

    /**
     * {@code git stash pop}. Returns true on clean pop, false on conflict (the
     * stash entry is preserved at {@code stash@{0}} so the user can resolve and
     * re-pop manually, which is the expected UX for local-vs-upstream collisions).
     */
    public static boolean stashPop(Path dir) {
        return run(dir, List.of("git", "stash", "pop")).exit == 0;
    }

    public static boolean resetHard(Path dir, String ref) {
        return run(dir, List.of("git", "reset", "--hard", "--quiet", ref)).exit == 0;
    }

    public static boolean mergeAbort(Path dir) {
        return run(dir, List.of("git", "merge", "--abort")).exit == 0;
    }

    /** rev-parse suffix peeling a ref to the commit it ultimately names. */
    private static final String COMMIT = "^{commit}";

    public static String fetchHead(Path dir, String remote) {
        return fetchRef(dir, remote, "HEAD");
    }

    /**
     * Fetches {@code ref} from {@code remote} into FETCH_HEAD. Falls back to a
     * full fetch + rev-parse when the remote rejects fetch-by-sha (older git
     * servers without {@code uploadpack.allowAnySHA1InWant}).
     *
     * <p>The answer is always a COMMIT: an annotated tag's ref names a tag
     * object, and HEAD can only ever be the commit it peels to, so an unpeeled
     * answer disagrees with HEAD on every comparison and every record (#434 F2).
     */
    public static String fetchRef(Path dir, String remote, String ref) {
        Result fetch = run(dir, List.of("git", "fetch", "--no-tags", "--quiet", remote, ref));
        if (fetch.exit != 0) {
            Result fullFetch = run(dir, List.of("git", "fetch", "--no-tags", "--quiet", remote));
            if (fullFetch.exit != 0) return null;
            // Branch refs ("main", "develop") must resolve to the just-fetched
            // remote-tracking branch (refs/remotes/<remote>/<ref>) — falling
            // back to plain "rev-parse <ref>" would resolve the stale local
            // branch and return the wrong sha. Try remote-tracking first;
            // tags and full shas resolve identically either way, so the bare
            // <ref> fallback only fires for those.
            Result remoteRev = run(dir, List.of("git", "rev-parse", remote + "/" + ref + COMMIT));
            if (remoteRev.exit == 0 && !remoteRev.stdout.trim().isBlank()) {
                return remoteRev.stdout.trim();
            }
            Result rev = run(dir, List.of("git", "rev-parse", ref + COMMIT));
            return rev.exit == 0 ? rev.stdout.trim() : null;
        }
        Result rev = run(dir, List.of("git", "rev-parse", "FETCH_HEAD" + COMMIT));
        return rev.exit == 0 ? rev.stdout.trim() : null;
    }

    /**
     * {@code git ls-remote --symref <remote> HEAD} → the remote's default branch
     * name (e.g. {@code "main"}). Used as the implicit ref when an install was
     * sha-detached and didn't record a {@code gitRef}.
     */
    public static String remoteDefaultBranch(Path dir, String remote) {
        Result r = run(dir, List.of("git", "ls-remote", "--symref", remote, "HEAD"));
        if (r.exit != 0 || r.stdout.isBlank()) return null;
        for (String line : r.stdout.split("\\r?\\n")) {
            if (line.startsWith("ref: ")) {
                int tab = line.indexOf('\t');
                String full = (tab > 0 ? line.substring("ref: ".length(), tab) : line.substring("ref: ".length())).trim();
                if (full.startsWith("refs/heads/")) return full.substring("refs/heads/".length());
                return full;
            }
        }
        return null;
    }

    public static MergeOutcome mergeFetchHead(Path dir) {
        return mergeFetchHead(dir, false);
    }

    public static MergeOutcome mergeFetchHead(Path dir, boolean allowUnrelatedHistories) {
        // Identity must be supplied via `-c` overrides — fresh clones under
        // SKILL_MANAGER_HOME inherit no global git identity, and on
        // ephemeral runners (CI, containers) `user.email`/`user.name` are
        // unset globally. Without them a non-fast-forward merge fails to
        // create the merge commit with `fatal: empty ident name not allowed`
        // and rc=1, even though there are no conflicts. Mirrors `stashAll`.
        java.util.ArrayList<String> argv = new java.util.ArrayList<>(List.of("git",
                "-c", "user.email=skill-manager@localhost",
                "-c", "user.name=skill-manager",
                "merge", "--no-edit"));
        if (allowUnrelatedHistories) argv.add("--allow-unrelated-histories");
        argv.add("FETCH_HEAD");
        Result merge = run(dir, argv);
        if (merge.exit == 0) return new MergeOutcome(true, List.of(), merge.stdout);
        List<String> conflicted = unmergedFiles(dir);
        if (conflicted.isEmpty()) mergeAbort(dir);
        return new MergeOutcome(false, conflicted, merge.stdout);
    }

    public record MergeOutcome(boolean ok, List<String> conflictedFiles, String log) {}

    // ------------------------------------------------------------ push-back
    //
    // Everything below supports `unit publish`: taking the edits an agent made
    // to a unit inside a Skill Manager home and getting them back to the unit's
    // own repository. All of it is deliberately additive — nothing here moves,
    // resets, or force-updates a branch, because the whole point is that a
    // push-back must not be able to lose work on either side.

    /** The branch currently checked out, or null on a detached HEAD. */
    public static String currentBranch(Path dir) {
        Result r = run(dir, List.of("git", "symbolic-ref", "--short", "--quiet", "HEAD"));
        return r.exit == 0 && !r.stdout.trim().isBlank() ? r.stdout.trim() : null;
    }

    public static boolean branchExists(Path dir, String branch) {
        if (branch == null || branch.isBlank()) return false;
        return run(dir, List.of("git", "rev-parse", "--verify", "--quiet",
                "refs/heads/" + branch)).exit == 0;
    }

    /**
     * Move onto {@code branch}, creating it at the current HEAD when it does not
     * exist yet.
     *
     * <p>Deliberately {@code switch -c} / {@code switch} rather than
     * {@code checkout -B}: {@code -B} <em>resets</em> an existing branch to
     * HEAD, so re-running a publish after adding a second commit would silently
     * throw away the first one.
     */
    public static boolean switchToBranch(Path dir, String branch) {
        if (branch == null || branch.isBlank()) return false;
        if (branch.equals(currentBranch(dir))) return true;
        if (branchExists(dir, branch)) {
            return run(dir, List.of("git", "switch", "--quiet", branch)).exit == 0;
        }
        return run(dir, List.of("git", "switch", "--quiet", "-c", branch)).exit == 0;
    }

    /**
     * Stage everything and commit. Returns the new commit's hash, or null when
     * there was nothing to commit (which is not an error — an idempotent
     * re-publish reaches this).
     */
    /**
     * Stage every change in the repository except {@linkplain GeneratedContent
     * generated bytecode}, and commit it. Returns the new HEAD, or null when
     * nothing was staged or the commit failed.
     *
     * <p>{@code git add -A} alone staged untracked {@code __pycache__/*.pyc}
     * left by a local test run, and {@code unit publish} pushed it upstream
     * (#400). The exclusion pathspecs are anchored at the repository top, so
     * the add stays repository-wide exactly as before; {@code .gitignore} is
     * still honoured on top of them.
     */
    public static String commitAll(Path dir, String message) {
        List<String> add = new ArrayList<>(List.of("git", "add", "-A", "--", ":/"));
        add.addAll(GeneratedContent.EXCLUDE_PATHSPECS);
        if (run(dir, add).exit != 0) return null;
        if (run(dir, List.of("git", "diff", "--cached", "--quiet")).exit == 0) return null;
        Result commit = run(dir, List.of("git",
                "-c", "user.email=skill-manager@localhost",
                "-c", "user.name=skill-manager",
                "commit", "--quiet", "-m", message));
        return commit.exit == 0 ? headHash(dir) : null;
    }

    /**
     * Stage exactly {@code paths} (repository-relative, {@code '/'}-separated)
     * and commit what that staged, in ONE commit (MRC-12, #475).
     *
     * <p>{@link #commitAll} stages the whole repository, which is right for a
     * unit that IS its repository and wrong for a mono-repo: the checkout
     * also holds trees no publish was asked about. Here nothing outside
     * {@code paths} is staged, and anything already staged outside them is
     * left staged and out of the commit ({@code commit -- <paths>} commits
     * only what the pathspecs name).
     *
     * <p>{@linkplain GeneratedContent Generated bytecode} is excluded by the
     * same pathspecs {@link #commitAll} uses, so it is never published from
     * inside a staged path either.
     *
     * @return the new HEAD, or null when the paths held nothing to commit or
     *     the commit failed
     */
    public static String commitPaths(Path dir, List<String> paths, String message) {
        if (paths == null || paths.isEmpty()) return null;
        List<String> specs = new ArrayList<>();
        for (String p : paths) {
            if (p == null || p.isBlank()) continue;
            specs.add(":(top,literal)" + p);
        }
        if (specs.isEmpty()) return null;
        List<String> add = new ArrayList<>(List.of("git", "add", "-A", "--"));
        add.addAll(specs);
        add.addAll(GeneratedContent.EXCLUDE_PATHSPECS);
        if (run(dir, add).exit != 0) return null;
        List<String> staged = new ArrayList<>(List.of("git", "diff", "--cached", "--quiet", "--"));
        staged.addAll(specs);
        if (run(dir, staged).exit == 0) return null;
        List<String> commit = new ArrayList<>(List.of("git",
                "-c", "user.email=skill-manager@localhost",
                "-c", "user.name=skill-manager",
                "commit", "--quiet", "-m", message, "--"));
        commit.addAll(specs);
        commit.addAll(GeneratedContent.EXCLUDE_PATHSPECS);
        String before = headHash(dir);
        if (run(dir, commit).exit != 0) return null;
        String after = headHash(dir);
        return after != null && !after.equals(before) ? after : null;
    }

    /**
     * The repository-relative paths with uncommitted changes, tracked or
     * untracked, generated bytecode left out: what a publish staged by path
     * has to choose among. {@code '/'}-separated; a rename lists its new path.
     * Reads only ({@code --no-optional-locks}).
     */
    public static List<String> changedPaths(Path dir) throws Unreadable {
        java.util.Optional<List<String>> known = changedPathsIfKnown(dir);
        if (known.isEmpty()) throw new Unreadable(dir, "git status", null);
        return known.get();
    }

    /**
     * {@link #changedPaths}, or EMPTY when git cannot say (MRC-22, #507): a
     * failed {@code git status} (a corrupt index, a broken object store) is
     * not "nothing changed". Every custody decision asks this one.
     */
    public static java.util.Optional<List<String>> changedPathsIfKnown(Path dir) {
        List<String> argv = new ArrayList<>(List.of("git", "--no-optional-locks", "status",
                "--porcelain=v1", "-z", "--untracked-files=all", "--", ":/"));
        argv.addAll(GeneratedContent.EXCLUDE_PATHSPECS);
        Result r = run(dir, argv);
        if (r.exit != 0) return java.util.Optional.empty();
        List<String> out = new ArrayList<>();
        String[] records = r.stdout.split("\0");
        for (int i = 0; i < records.length; i++) {
            String record = records[i];
            if (record.length() < 4 || record.charAt(2) != ' ') continue;
            out.add(record.substring(3));
            // A rename or copy carries its source path as the next record;
            // the source of a rename is a deletion the commit must hold too.
            if ((record.charAt(0) == 'R' || record.charAt(0) == 'C') && i + 1 < records.length) {
                i++;
                if (record.charAt(0) == 'R') out.add(records[i]);
            }
        }
        return java.util.Optional.of(out);
    }

    /**
     * Every path under {@code dir} that git ignores, repository-relative: a
     * file a pattern matches, or a directory a pattern matches whole (with a
     * trailing {@code /}) (MRC-17, #496). EMPTY when git cannot say
     * (MRC-22, #507): it used to be an empty list, which custody read as
     * "nothing ignored to lose".
     *
     * <p>These are the files no commit holds and no push publishes, so the
     * custody questions "is anything uncommitted" and "is anything unpushed"
     * are silent about them, and deleting the checkout destroys them.
     */
    public static java.util.Optional<List<String>> ignoredPaths(Path dir) {
        Result r = run(dir, List.of("git", "--no-optional-locks", "status", "--porcelain=v1", "-z",
                "--ignored=matching", "--untracked-files=all", "--", ":/"));
        if (r.exit != 0) return java.util.Optional.empty();
        List<String> out = new ArrayList<>();
        for (String record : r.stdout.split("\0")) {
            if (record.startsWith("!! ")) out.add(record.substring(3));
        }
        return java.util.Optional.of(out);
    }

    /** {@code git rev-parse <commit>:<path>}: the tree or blob id at a path of a commit, or null. */
    public static String objectAt(Path dir, String commit, String path) {
        if (commit == null || commit.isBlank() || path == null) return null;
        Result r = run(dir, List.of("git", "rev-parse", "--verify", "--quiet",
                commit + ":" + path));
        String id = r.stdout.trim();
        return r.exit == 0 && id.matches("[0-9a-f]{40,64}") ? id : null;
    }

    /** The paths {@code commit} changed against its first parent, repository-relative. */
    public static List<String> pathsOfCommit(Path dir, String commit) {
        Result r = run(dir, List.of("git", "diff-tree", "--no-commit-id", "--name-only", "-r",
                "--root", "-z", commit));
        if (r.exit != 0 || r.stdout.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String p : r.stdout.split("\0")) if (!p.isBlank()) out.add(p.strip());
        return out;
    }

    /** How many commits {@code to} reaches that {@code from} does not; -1 when git cannot say. */
    public static int commitsBetween(Path dir, String from, String to) {
        if (from == null || to == null) return -1;
        Result r = run(dir, List.of("git", "rev-list", "--count", from + ".." + to));
        try {
            return r.exit == 0 ? Integer.parseInt(r.stdout.trim()) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Merge {@code ref} (a branch or a commit already in this object store)
     * into the checkout at {@code dir}. No fetch: between homes of one
     * mono-repo nothing is copied, the commits are already here.
     */
    public static MergeOutcome mergeRef(Path dir, String ref) {
        Result merge = run(dir, List.of("git",
                "-c", "user.email=skill-manager@localhost",
                "-c", "user.name=skill-manager",
                "merge", "--no-edit", ref));
        if (merge.exit == 0) return new MergeOutcome(true, List.of(), merge.stdout);
        List<String> conflicted = unmergedFiles(dir);
        if (conflicted.isEmpty()) mergeAbort(dir);
        return new MergeOutcome(false, conflicted, merge.stdout);
    }

    /** Whether this object store holds {@code commit}. */
    public static boolean hasCommit(Path dir, String commit) {
        if (commit == null || commit.isBlank()) return false;
        return run(dir, List.of("git", "cat-file", "-e", commit + COMMIT)).exit == 0;
    }

    /** {@code git rev-list --abbrev-commit <range>}, newest first, at most {@code limit}. */
    public static List<String> revList(Path dir, String range, int limit) {
        Result r = run(dir, List.of("git", "rev-list", "--abbrev-commit",
                "--max-count=" + Math.max(1, limit), range));
        if (r.exit != 0 || r.stdout.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String line : r.stdout.split("\\R")) if (!line.isBlank()) out.add(line.strip());
        return out;
    }

    /** {@code git worktree remove <path>} then {@code git worktree prune}, run in {@code repo}. Null on success. */
    public static String worktreeRemove(Path repo, Path worktree) {
        return worktreeRemove(repo, worktree, false);
    }

    /**
     * {@link #worktreeRemove(Path, Path)}, with {@code --force} when
     * {@code discardUntracked}: git refuses to remove a worktree that holds
     * any untracked file, and generated content (bytecode, a build
     * directory) is exactly that. Only a caller that has already established
     * the worktree holds no authored change ({@link #changedPaths} is empty)
     * may pass true.
     */
    public static String worktreeRemove(Path repo, Path worktree, boolean discardUntracked) {
        if (repo == null || worktree == null) return "no repository or worktree";
        List<String> argv = new ArrayList<>(List.of("git", "worktree", "remove"));
        if (discardUntracked) argv.add("--force");
        argv.add(worktree.toString());
        Result r = run(repo, argv);
        run(repo, List.of("git", "worktree", "prune"));
        return r.exit == 0 ? null : r.stdout.strip();
    }

    /** {@code git branch -d <branch>}: deletes only a branch that is merged. Null on success. */
    public static String deleteMergedBranch(Path repo, String branch) {
        if (repo == null || branch == null || branch.isBlank()) return "no branch";
        Result r = run(repo, List.of("git", "branch", "-d", branch));
        return r.exit == 0 ? null : r.stdout.strip();
    }

    /**
     * The commits reachable from any local name of {@code dir} -- every
     * branch, tag, the stash and each entry of its reflog, HEAD and HEAD's
     * reflog, and the HEAD of every registered worktree ({@link #localTips})
     * -- that no remote-tracking ref contains: what deleting this object store
     * would destroy. Abbreviated, at most {@code limit}; empty when everything
     * is on a remote. EMPTY OPTIONAL when git cannot say.
     *
     * <p>MRC-22 (#507, MAN2-1): this passed {@code --glob=refs/stash}, and a
     * glob with no wildcard means {@code refs/stash/*}, which matches nothing:
     * a primary clone's stash was destroyed with it.
     */
    public static java.util.Optional<List<String>> unpushedCommits(Path dir, int limit) {
        java.util.Optional<List<Tip>> tips = localTips(dir, true);
        if (tips.isEmpty()) return java.util.Optional.empty();
        java.util.Optional<List<String>> lost = reachableNotFrom(dir,
                tips.get().stream().map(Tip::commit).toList(), List.of("--remotes"));
        if (lost.isEmpty()) return java.util.Optional.empty();
        List<String> out = new ArrayList<>();
        for (String commit : lost.get()) {
            if (out.size() >= Math.max(1, limit)) break;
            out.add(commit.substring(0, Math.min(10, commit.length())));
        }
        return java.util.Optional.of(out);
    }

    /** A local name -- a ref, or a reflog entry -- and the commit it holds. */
    public record Tip(String ref, String commit) {
        public String shortCommit() { return commit.substring(0, Math.min(10, commit.length())); }
    }

    /**
     * Every commit a local name of {@code dir} holds on to (MRC-22, #507):
     * what removing it could lose, before asking where else each is held.
     *
     * <ul>
     *   <li>always: {@code HEAD} (detached or not) and every entry of HEAD's
     *       own reflog, so a commit a reset or a switch left behind counts;</li>
     *   <li>with {@code wholeStore} (a clone, whose object store goes with
     *       it): every local branch and tag (a tag peeled to its commit),
     *       {@code refs/stash} and every stash entry in its reflog, any other
     *       ref outside {@code refs/remotes/}, and the HEAD of every
     *       registered worktree, present or not.</li>
     * </ul>
     *
     * <p>A linked worktree passes {@code wholeStore=false}: its branches,
     * tags and stash live in the shared store and outlive it. Entries whose
     * object is already gone are dropped. EMPTY OPTIONAL when git cannot say.
     */
    public static java.util.Optional<List<Tip>> localTips(Path dir, boolean wholeStore) {
        List<Tip> tips = new ArrayList<>();
        try {
            String head = headHashKnown(dir);
            if (head != null) tips.add(new Tip("HEAD", head));
        } catch (Unreadable unreadable) {
            return java.util.Optional.empty();
        }
        if (!wholeStore) {
            // MRC-22 review R2: refs private to this worktree (refs/worktree/*,
            // refs/bisect/*) live in its admin directory, which `git worktree
            // remove` deletes with it.
            Result own = run(dir, List.of("git", "for-each-ref",
                    "--format=%(refname)%00%(objecttype)%00%(objectname)%00%(*objecttype)%00%(*objectname)",
                    "refs/worktree/", "refs/bisect/"));
            if (own.exit != 0) return java.util.Optional.empty();
            for (String line : own.stdout.split("\n")) {
                if (line.isBlank()) continue;
                String[] f = line.split("\0", -1);
                if (f.length < 5) continue;
                if (f[1].equals("commit")) tips.add(new Tip(f[0], f[2]));
                else if (f[3].equals("commit")) tips.add(new Tip(f[0], f[4]));
            }
        }
        if (wholeStore) {
            Result refs = run(dir, List.of("git", "for-each-ref",
                    "--format=%(refname)%00%(objecttype)%00%(objectname)%00%(*objecttype)%00%(*objectname)"));
            if (refs.exit != 0) return java.util.Optional.empty();
            for (String line : refs.stdout.split("\n")) {
                if (line.isBlank()) continue;
                String[] f = line.split("\0", -1);
                if (f.length < 5 || f[0].startsWith("refs/remotes/")) continue;
                // refs/stash is the stash's newest entry: named as git names it.
                String name = f[0].equals("refs/stash") ? "stash@{0}" : f[0];
                if (f[1].equals("commit")) tips.add(new Tip(name, f[2]));
                else if (f[3].equals("commit")) tips.add(new Tip(name, f[4]));
            }
            if (!reflogTips(dir, "logs/refs/stash", "stash@{%d}", tips)) return java.util.Optional.empty();
            java.util.Optional<List<Worktree>> trees = worktreeEntries(dir);
            if (trees.isEmpty()) return java.util.Optional.empty();
            for (Worktree tree : trees.get()) {
                if (tree.main() || tree.head() == null) continue;
                tips.add(new Tip("HEAD of worktree " + tree.path(), tree.head()));
            }
        }
        // Last, so a commit a branch or the stash also holds is named by that.
        if (!reflogTips(dir, "logs/HEAD", "HEAD@{%d}", tips)) return java.util.Optional.empty();
        // A reflog may name objects gc has already taken: nothing left to lose.
        java.util.Set<String> present = presentCommits(dir, tips.stream().map(Tip::commit).toList());
        if (present == null) return java.util.Optional.empty();
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<Tip> out = new ArrayList<>();
        for (Tip tip : tips) {
            if (present.contains(tip.commit()) && seen.add(tip.ref() + "\0" + tip.commit())) out.add(tip);
        }
        return java.util.Optional.of(out);
    }

    /**
     * Add each commit the reflog at {@code gitPath} names (both sides of each
     * entry). False when git cannot say where the file is or it cannot be
     * read; a missing file is no entries. Labelled newest first, as
     * {@code git reflog} numbers them.
     */
    private static boolean reflogTips(Path dir, String gitPath, String label, List<Tip> into) {
        Result where = run(dir, List.of("git", "rev-parse", "--git-path", gitPath));
        if (where.exit != 0 || where.stdout.isBlank()) return false;
        Path file = Path.of(where.stdout.strip());
        if (!file.isAbsolute()) file = dir.resolve(file);
        if (!Files.exists(file)) return true;
        List<String> lines;
        try {
            lines = Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
        int n = lines.size();
        for (int i = 0; i < n; i++) {
            String[] f = lines.get(i).split(" ", 3);
            if (f.length < 2) continue;
            String entry = label.formatted(n - 1 - i);
            for (String sha : new String[] {f[1], f[0]}) {
                if (sha.matches("[0-9a-f]{40,64}") && !sha.matches("0+")) into.add(new Tip(entry, sha));
            }
        }
        return true;
    }

    /** Of {@code objects}, those this object store holds as commits; null when git cannot say. */
    private static java.util.Set<String> presentCommits(Path dir, java.util.Collection<String> objects) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (objects.isEmpty()) return out;
        StringBuilder in = new StringBuilder();
        for (String o : new java.util.LinkedHashSet<>(objects)) in.append(o).append('\n');
        Result r = runWithInput(dir, List.of("git", "cat-file", "--batch-check=%(objectname) %(objecttype)"),
                in.toString());
        if (r.exit != 0) return null;
        for (String line : r.stdout.split("\n")) {
            String[] f = line.strip().split(" ");
            if (f.length == 2 && f[1].equals("commit")) out.add(f[0]);
        }
        return out;
    }

    /**
     * The commits reachable from {@code tips} and from nothing {@code not}
     * names ({@code --remotes}, {@code --branches}, ...), full hashes, newest
     * first. EMPTY OPTIONAL when git cannot say.
     */
    public static java.util.Optional<List<String>> reachableNotFrom(Path dir, java.util.Collection<String> tips,
                                                                    List<String> not) {
        if (tips == null || tips.isEmpty()) return java.util.Optional.of(List.of());
        List<String> argv = new ArrayList<>(List.of("git", "rev-list", "--stdin", "--not"));
        argv.addAll(not);
        StringBuilder in = new StringBuilder();
        for (String tip : new java.util.LinkedHashSet<>(tips)) in.append(tip).append('\n');
        Result r = runWithInput(dir, argv, in.toString());
        if (r.exit != 0) return java.util.Optional.empty();
        List<String> out = new ArrayList<>();
        for (String line : r.stdout.split("\n")) if (!line.isBlank()) out.add(line.strip());
        return java.util.Optional.of(out);
    }

    /**
     * Of {@code commits}, those the checkout {@code dir} does NOT hold: absent
     * from its object store, or present and reached by none of its branches,
     * tags, remote-tracking refs or its own HEAD. Not {@code --all}: in a
     * shared store that names every OTHER worktree's HEAD and reflog too,
     * including the one being asked about. EMPTY OPTIONAL when git cannot say.
     */
    public static java.util.Optional<java.util.Set<String>> notHeldBy(Path dir, java.util.Collection<String> commits) {
        java.util.Set<String> wanted = new java.util.LinkedHashSet<>(commits);
        if (wanted.isEmpty()) return java.util.Optional.of(java.util.Set.of());
        java.util.Set<String> present = presentCommits(dir, wanted);
        if (present == null) return java.util.Optional.empty();
        java.util.Set<String> out = new java.util.LinkedHashSet<>(wanted);
        out.removeAll(present);
        if (present.isEmpty()) return java.util.Optional.of(out);
        StringBuilder in = new StringBuilder();
        for (String c : present) in.append(c).append('\n');
        Result r = runWithInput(dir, List.of("git", "rev-list", "--stdin", "--not", "--branches", "--tags", "--remotes", "HEAD"),
                in.toString());
        if (r.exit != 0) return java.util.Optional.empty();
        for (String line : r.stdout.split("\n")) {
            String c = line.strip();
            if (present.contains(c)) out.add(c);
        }
        return java.util.Optional.of(out);
    }

    /** One entry of {@code git worktree list}: where git recorded it, its HEAD, and whether it is there. */
    public record Worktree(Path path, String head, boolean main, boolean present) {}

    /**
     * {@code git worktree list --porcelain}, main first, INCLUDING worktrees
     * whose directory is no longer where git recorded it ({@code present}
     * false: moved or deleted). EMPTY OPTIONAL when git cannot say.
     */
    public static java.util.Optional<List<Worktree>> worktreeEntries(Path dir) {
        Result r = run(dir, List.of("git", "worktree", "list", "--porcelain"));
        if (r.exit != 0) return java.util.Optional.empty();
        List<Worktree> out = new ArrayList<>();
        Path path = null;
        String head = null;
        boolean prunable = false;
        for (String line : (r.stdout + "\n").split("\n", -1)) {
            if (line.startsWith("worktree ")) {
                path = Path.of(line.substring("worktree ".length()).strip());
            } else if (line.startsWith("HEAD ")) {
                head = line.substring(5).strip();
            } else if (line.startsWith("prunable")) {
                prunable = true;
            } else if (line.isBlank() && path != null) {
                boolean present = !prunable && Files.isDirectory(path);
                out.add(new Worktree(path, head == null || head.matches("0+") ? null : head,
                        out.isEmpty(), present));
                path = null;
                head = null;
                prunable = false;
            }
        }
        return java.util.Optional.of(out);
    }

    /**
     * {@code git push <remote> <local>:<remote-ref>}. No {@code --force} and no
     * {@code +} refspec anywhere in this class: a rejected non-fast-forward push
     * is information the caller must surface, never something to overrule.
     */
    public static PushOutcome push(Path dir, String remote, String localRef, String remoteBranch) {
        Result r = run(dir, List.of("git", "push", remote,
                localRef + ":refs/heads/" + remoteBranch));
        return new PushOutcome(r.exit == 0, r.stdout);
    }

    public record PushOutcome(boolean ok, String log) {}

    /** The hash {@code remote}'s {@code branch} currently points at, or null. */
    public static String remoteBranchHash(Path dir, String remote, String branch) {
        Result r = run(dir, List.of("git", "ls-remote", "--heads", remote, branch));
        if (r.exit != 0 || r.stdout.isBlank()) return null;
        String first = r.stdout.trim().split("\\r?\\n")[0];
        int tab = first.indexOf('\t');
        return tab > 0 ? first.substring(0, tab).trim() : null;
    }

    /**
     * Clone {@code source} (a path or URL) into {@code dest}, optionally at
     * {@code ref}. Used by {@code CHECKOUT} materialization, where the source is
     * normally the parent store's own checkout — so the clone is local and needs
     * no network.
     */
    public static boolean clone(Path dest, String source, String ref) {
        if (source == null || source.isBlank() || dest == null) return false;
        Path parent = dest.getParent();
        Path local = Path.of(source);
        java.util.Optional<java.util.Set<String>> exclusions = Files.isDirectory(local)
                ? SparseInstall.managedExclusions(local) : java.util.Optional.empty();
        if (exclusions.isPresent()) {
            if (!SparseInstall.cloneKeepingExclusions(local, dest, exclusions.get())) return false;
        } else {
            java.util.ArrayList<String> argv = new java.util.ArrayList<>(List.of(
                    "git", "clone", "--quiet", source, dest.toString()));
            if (run(parent, argv).exit != 0) return false;
        }
        if (ref == null || ref.isBlank()) return true;
        return run(dest, List.of("git", "checkout", "--quiet", ref)).exit == 0
                || headHash(dest) != null;
    }

    /**
     * Add a git worktree of {@code repo} at {@code dest}, DETACHED at
     * {@code commit} (MRC-10, #473). The worktree shares {@code repo}'s
     * object store; it is on no branch until something puts it on one.
     *
     * @return null on success, otherwise what git said
     */
    public static String worktreeAddDetached(Path repo, Path dest, String commit) {
        if (repo == null || dest == null) return "no repository or destination";
        java.util.ArrayList<String> argv = new java.util.ArrayList<>(List.of(
                "git", "worktree", "add", "--quiet", "--detach", dest.toString()));
        if (commit != null && !commit.isBlank()) argv.add(commit);
        Result r = run(repo, argv);
        return r.exit == 0 ? null : (r.stdout.isBlank() ? r.stderr : r.stdout).strip();
    }

    /** True iff {@code dir} is a linked git worktree: its {@code .git} is a file, not a directory. */
    public static boolean isLinkedWorktree(Path dir) {
        return dir != null && Files.isRegularFile(dir.resolve(".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && isGitRepo(dir);
    }

    /** {@code git checkout --detach <commit>} in {@code dir}. */
    public static boolean checkoutDetached(Path dir, String commit) {
        if (dir == null || commit == null || commit.isBlank()) return false;
        return run(dir, List.of("git", "checkout", "--quiet", "--detach", commit)).exit == 0;
    }

    /**
     * The working trees of the repository {@code dir} belongs to, as git lists
     * them: the main one first. Empty when {@code dir} is not a repository.
     */
    public static List<Path> worktrees(Path dir) {
        if (!isGitRepo(dir)) return List.of();
        Result r = run(dir, List.of("git", "worktree", "list", "--porcelain"));
        if (r.exit != 0) return List.of();
        List<Path> out = new java.util.ArrayList<>();
        for (String line : r.stdout.split("\n")) {
            if (line.startsWith("worktree ")) out.add(Path.of(line.substring("worktree ".length()).strip()));
        }
        return out;
    }

    record Result(int exit, String stdout, String stderr) {}

    /** {@link #run} with {@code input} on stdin; stderr is discarded, not mixed into stdout. */
    private static Result runWithInput(Path workdir, List<String> argv, String input) {
        ProcessBuilder pb = new ProcessBuilder(argv).redirectError(ProcessBuilder.Redirect.DISCARD);
        if (workdir != null) pb.directory(workdir.toFile());
        confineDiscovery(pb, workdir);
        try {
            Process p = pb.start();
            Thread writer = new Thread(() -> {
                try (java.io.Writer w = new java.io.OutputStreamWriter(p.getOutputStream(),
                        java.nio.charset.StandardCharsets.UTF_8)) {
                    w.write(input);
                } catch (IOException exitedEarly) {
                    // The exit code says why.
                }
            });
            writer.start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int exit = p.waitFor();
            writer.join();
            return new Result(exit, out, "");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return new Result(-1, "", e.getMessage() == null ? "" : e.getMessage());
        }
    }

    /**
     * Confine git's repository discovery to {@code workdir} when it carries a
     * {@code .git} of its own -- #412.
     *
     * <p>A directory with a {@code .git} entry is claiming to be a repository
     * root. If git rejects that {@code .git} (no HEAD, no config, a gitfile to
     * nowhere) it does not stop: it walks up and answers for whatever encloses
     * the directory, and every query here -- HEAD, refs, ancestry, status --
     * then describes somebody else's repository. No caller wants that, so
     * {@code GIT_CEILING_DIRECTORIES} is set to the directory's parent: git may
     * look at {@code workdir/.git} and nowhere above it. A valid repository and
     * a linked worktree's gitfile are both found at {@code workdir} and are
     * unaffected; a directory with no {@code .git} entry keeps ordinary
     * discovery, so nothing about #333's units changes here.
     */
    private static void confineDiscovery(ProcessBuilder pb, Path workdir) {
        if (workdir == null) return;
        if (!Files.exists(workdir.resolve(".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        Path parent;
        try {
            parent = workdir.toRealPath().getParent();
        } catch (IOException e) {
            parent = workdir.toAbsolutePath().normalize().getParent();
        }
        if (parent != null) pb.environment().put("GIT_CEILING_DIRECTORIES", parent.toString());
    }

    static Result run(Path workdir, List<String> argv) {
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
        if (workdir != null) pb.directory(workdir.toFile());
        confineDiscovery(pb, workdir);
        try {
            Process p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            return new Result(p.waitFor(), out.toString(), "");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return new Result(-1, "", e.getMessage() == null ? "" : e.getMessage());
        }
    }
}
