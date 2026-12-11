package dev.skillmanager.effects;

import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.RecordVersionRefresh;
import dev.skillmanager.source.UnitRepo;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Sync of a unit that was installed from a SUBDIRECTORY of a git repository
 * (MRC-6, #469).
 *
 * <p>Its unit directory is a plain copy of that subdirectory; the repository
 * is the unit's kept checkout ({@link UnitRepo}). The sync a unit at its
 * repository's root gets is run unchanged in that checkout, bracketed so the
 * unit directory stays the one place the unit's content lives:
 *
 * <ol>
 *   <li><b>mirror in.</b> The checkout's copy of the unit is made exactly the
 *       unit directory, so an edit made in the unit directory is what git sees
 *       as a working-tree change, and every refusal that protects local work
 *       for an ordinary unit protects it here.</li>
 *   <li><b>the sync.</b> Fetch, merge or pin, and the record's new commit, in
 *       the checkout.</li>
 *   <li><b>mirror out.</b> The unit directory is made exactly the checkout's
 *       copy of the unit, and the record's version is restated from the
 *       manifest that just landed.</li>
 * </ol>
 *
 * <p><b>A conflict changes nothing.</b> An ordinary unit is left mid-merge for
 * its author to resolve with git in the unit directory. There is no git in
 * this unit directory to resolve with, and a checkout left mid-merge would
 * hold state the unit directory lacks. So the checkout is put back where it
 * was, the unit directory is not touched, and the receipt says which files
 * conflicted and that publishing or reverting the local edits is the way
 * forward.
 */
final class SubpathSync {

    private SubpathSync() {}

    /** The sync proper, given the directory that is the unit's repository. */
    @FunctionalInterface
    interface InRepository {
        EffectReceipt run(Path repository) throws IOException;
    }

    static EffectReceipt run(SkillEffect.SyncGit e, EffectContext ctx, InstalledUnit src,
                             Path unitDir, InRepository sync) throws IOException {
        String name = e.unitName();
        Path repo;
        try {
            repo = UnitRepo.ensure(ctx.store(), src);
        } catch (IOException ex) {
            // Not NEEDS_GIT_MIGRATION: the unit IS git-tracked, its repository
            // just could not be reached this time.
            return EffectReceipt.partial(e, ex.getMessage(), new ContextFact.SyncGitFailed(name, ex.getMessage()));
        }
        UnitRepo.Location loc = UnitRepo.of(ctx.store(), src).orElseThrow();
        if (!java.nio.file.Files.isDirectory(loc.unitDir())) {
            String why = "its repository holds no directory '" + loc.subpath()
                    + "' at the installed commit — nothing was changed";
            return EffectReceipt.partial(e, why, new ContextFact.SyncGitFailed(name, why));
        }
        String before = GitOps.headHash(repo);
        if (java.nio.file.Files.isDirectory(unitDir)) UnitRepo.mirrorIn(unitDir, loc);

        SyncGitHandler.BaselineWatch watch =
                SyncGitHandler.BaselineWatch.before(ctx.store(), name, e.kind());
        EffectReceipt receipt = sync.run(repo);

        List<String> conflicted = conflictedFiles(receipt);
        if (conflicted != null) {
            putBack(repo, before);
            try {
                ctx.clearError(name, InstalledUnit.ErrorKind.MERGE_CONFLICT);
            } catch (IOException ex) {
                Log.warn("could not clear MERGE_CONFLICT on %s: %s", name, ex.getMessage());
            }
            String why = "local edits conflict with upstream in " + String.join(", ", conflicted)
                    + " — nothing was changed. The unit lives in a subdirectory of its repository, so "
                    + "the conflict cannot be resolved in place: publish the edits (skill-manager unit "
                    + "publish " + name + " --ticket <id>) or revert them, then sync again";
            return EffectReceipt.partial(e, why, new ContextFact.SyncGitFailed(name, why));
        }

        // MRC-23 (#508, review #483-3): a sync that failed (not a conflict:
        // a pin that could not be checked out, edits whose stash would not pop
        // back, a record that could not be written) may have left the
        // checkout anywhere, and the edits mirrored into it only in a stash.
        // The unit directory still holds them: nothing is copied over it.
        // The checkout goes back to where it was; its stash is left alone.
        String failure = failure(receipt);
        if (failure != null) {
            if (GitOps.isMidMerge(repo)) GitOps.mergeAbort(repo);
            if (before != null) GitOps.resetHard(repo, before);
            String why = failure + " — nothing was copied over the unit directory: your edits are "
                    + "still in " + unitDir + (GitOps.hasStash(repo)
                            ? " (a copy is also kept in the stash of " + repo + ")" : "");
            return EffectReceipt.partial(e, why, new ContextFact.SyncGitFailed(name, why));
        }

        // MRC-25 (MRC-22-DF-04): copy the checkout over the unit directory
        // ONLY when the git half says the checkout now holds the unit's
        // content (OK: merged, fast-forwarded, up to date). Any other receipt
        // (a refusal such as "extra local changes — re-run with --merge", a
        // NEEDS_GIT_MIGRATION, anything not named above) leaves the unit
        // directory as it is, and the checkout where it was; the receipt is
        // returned as the git half wrote it, so its remedy is still printed.
        if (receipt.status() != EffectStatus.OK) {
            if (GitOps.isMidMerge(repo)) GitOps.mergeAbort(repo);
            if (before != null) GitOps.resetHard(repo, before);
            Log.warn("%s: sync did not complete (%s) — nothing was copied over %s",
                    name, receipt.errorMessage() == null ? receipt.status() : receipt.errorMessage(), unitDir);
            return receipt;
        }

        if (!UnitRepo.mirrorOut(loc, unitDir)) {
            // Upstream moved or removed the unit's directory. The checkout has
            // moved; the unit directory keeps what it had.
            putBack(repo, before);
            String why = "upstream no longer holds a directory '" + loc.subpath()
                    + "' — the unit was moved or removed; reinstall it from its new path";
            return EffectReceipt.partial(e, why, new ContextFact.SyncGitFailed(name, why));
        }
        // The record was restated inside the sync, before the new manifest
        // reached the unit directory; the version is restated now that it has.
        try {
            var current = ctx.source(name);
            if (current.isPresent()) {
                var refreshed = RecordVersionRefresh.refreshed(ctx.store(), current.get());
                if (refreshed.isPresent()) ctx.writeSource(refreshed.get());
            }
        } catch (IOException | RuntimeException ex) {
            Log.warn("could not refresh the recorded version of %s: %s", name, ex.getMessage());
        }
        if (receipt.status() == EffectStatus.OK) watch.afterUpstreamMove();
        return receipt;
    }

    /** Why the sync failed, when the receipt reports a failure that is not a conflict; else null. */
    private static String failure(EffectReceipt receipt) {
        if (receipt.status() == EffectStatus.OK) return null;
        for (ContextFact fact : receipt.facts()) {
            if (fact instanceof ContextFact.SyncGitFailed f) return f.reason();
        }
        return null;
    }

    /** The conflicted files a receipt reports, or null when it reports no conflict. */
    private static List<String> conflictedFiles(EffectReceipt receipt) {
        for (ContextFact fact : receipt.facts()) {
            if (fact instanceof ContextFact.SyncGitConflicted c) {
                return c.conflictedFiles() == null ? List.of() : new ArrayList<>(c.conflictedFiles());
            }
        }
        return null;
    }

    /**
     * Put the checkout back at {@code commit} with a clean tree. Safe because
     * the checkout holds nothing the unit directory lacks: the edits it is
     * dropping were mirrored in from there a moment ago.
     */
    private static void putBack(Path repo, String commit) {
        if (GitOps.isMidMerge(repo)) GitOps.mergeAbort(repo);
        if (commit != null) GitOps.resetHard(repo, commit);
        while (GitOps.hasStash(repo)) {
            if (!dropStash(repo)) break;
        }
    }

    private static boolean dropStash(Path repo) {
        try {
            Process p = new ProcessBuilder("git", "stash", "drop", "--quiet")
                    .directory(repo.toFile()).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
