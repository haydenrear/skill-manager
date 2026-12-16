package dev.skillmanager.store;

import dev.skillmanager.util.Log;

import java.nio.file.Path;

/**
 * THE HOOK POINT for whatever is derived from a mono-repo's checkout
 * (MRC-12, #475; filled in by MRC-14).
 *
 * <p>{@code MonoRepoInternal}'s {@code DerivedDataIsNeverStale} holds only if
 * the derived data is rewritten in the SAME step that moves the checkout or
 * restates the member records, and dropped in the same step that removes the
 * repository. There is one place every such step goes through:
 * {@link MonoRepos#restate} (install, provisioning a child home, {@code sync
 * <repo>}, a publish, a merge received from a child home) and
 * {@link MonoRepos#forget} (uninstall, release). Both call here, last, after
 * the records are on disk. Nothing else needs to remember to.
 *
 * <p>The generator is {@link dev.skillmanager.repo.MonoRepoDataGenerator}
 * (MRC-14, #477): one file per mono-repo per home,
 * {@code <home>/cache/mono-repos/<repo>.json}, the {@code repo show --json}
 * document as of this move. It reads the records and the checkout and writes
 * that file; it moves no checkout and writes no record. A failure here does
 * not undo the step that called it: it is logged as a warning, the old file
 * (if any) is left, and {@code repo show} reports {@code derived.current:
 * false} with the command that regenerates it. Nothing is thrown.
 */
public final class MonoRepoDerivedData {

    private MonoRepoDerivedData() {}

    /**
     * {@code repo}'s checkout moved, or its member records were restated, in
     * {@code store}. Called with the records already written.
     *
     * @param checkout the directory {@code store} reads for {@code repo}
     *                 (an ancestor's, for a link)
     */
    public static void afterCheckoutMove(SkillStore store, String repo, Path checkout) {
        try {
            dev.skillmanager.repo.MonoRepoDataGenerator.write(store, repo);
        } catch (java.io.IOException | RuntimeException failed) {
            Log.warn("mono-repo %s: its derived data was not regenerated (%s). The step that moved "
                    + "the checkout is unaffected; rewrite it with `%s`", repo, failed.getMessage(),
                    dev.skillmanager.repo.MonoRepoDataGenerator.command(store, repo));
        }
    }

    /** {@code repo} was dropped from {@code store}: its derived data goes with it. */
    public static void afterRemoval(SkillStore store, String repo) {
        try {
            dev.skillmanager.repo.MonoRepoDataGenerator.delete(store, repo);
        } catch (java.io.IOException | RuntimeException failed) {
            Log.warn("mono-repo %s: its derived data %s was not deleted (%s)", repo,
                    dev.skillmanager.repo.MonoRepoDataGenerator.file(store, repo), failed.getMessage());
        }
    }
}
