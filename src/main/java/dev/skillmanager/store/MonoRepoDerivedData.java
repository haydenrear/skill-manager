package dev.skillmanager.store;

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
 * <p>Today both methods do nothing: the generator is MRC-14's. It reads the
 * records and the checkout it is handed and writes its data; it must not move
 * the checkout or write a record, and a failure here must not undo the step
 * that called it (the callers do not catch on its behalf, so throw nothing).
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
        // MRC-14: regenerate the per-repository derived data here.
    }

    /** {@code repo} was dropped from {@code store}: its derived data goes with it. */
    public static void afterRemoval(SkillStore store, String repo) {
        // MRC-14: delete the per-repository derived data here.
    }
}
