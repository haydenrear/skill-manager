package dev.skillmanager.effects;

import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.MonoRepos.Reconciled;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.UnitLocator;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * {@code sync <repo>}: the whole-repository sync (MRC-12, #475;
 * {@code SyncMonoRepo} in {@code MonoRepoSyncInternal} and
 * {@code MonoRepoInternal}).
 *
 * <h2>One move, then every record</h2>
 *
 * <ol>
 *   <li><b>The checkout moves once</b>, by the rules a single-repo unit's
 *       sync has, because it IS that sync: {@link SyncGitHandler#inRepository}
 *       run in the checkout. Held-back edits and commits the target lacks
 *       refuse without {@code --merge}; with it they are set aside, merged
 *       and put back, and a merge that cannot be completed is rolled back to
 *       where it started (#434, #440). A pin ({@code --to}, {@code sync
 *       --lock}, a project's declared revision) goes through
 *       {@link SyncGitPin} the same way. A mono-repo pins as a whole.</li>
 *   <li><b>The member list is re-read and the records restated together</b>
 *       ({@link MonoRepos#restateFromCheckout}): members added upstream gain
 *       a record, members removed lose theirs, and every record names the
 *       checkout's commit. No member is left at another commit
 *       ({@code NoMemberIsApartFromItsRepository}), and whatever is derived
 *       from the checkout is regenerated inside that restate
 *       ({@link dev.skillmanager.store.MonoRepoDerivedData}).</li>
 *   <li><b>Only the members with work get work</b>: the reconcile is left in
 *       the {@link EffectContext} and the sync program's tail runs installers
 *       and projection for the members added or changed, not for the rest.
 *       A member that left is unprojected here, before its record goes.</li>
 * </ol>
 *
 * <h2>When the move is refused</h2>
 *
 * <p>Nothing is restated: the checkout did not move, so the records still
 * describe it. When the checkout moved and the manifest there cannot be read
 * (it lists a directory that holds no unit), the move is undone when that can
 * lose nothing, and the sync fails naming the manifest.
 *
 * <h2>A home that links</h2>
 *
 * <p>It has no checkout to move and does not write its parent's. Its records
 * are restated from the checkout it reads, which is how it follows a parent
 * that synced.
 */
public final class MonoRepoSync {

    private MonoRepoSync() {}

    static EffectReceipt run(SkillEffect.SyncGit e, EffectContext ctx, InstalledUnit src)
            throws IOException {
        SkillStore store = ctx.store();
        String repo = e.unitName();
        Holding holds = MonoRepos.holding(store, repo);
        Optional<Path> found = MonoRepos.checkout(store, repo);
        if (holds == Holding.NONE || found.isEmpty()) {
            String why = store.root() + " records mono-repo '" + repo + "' and holds no checkout of "
                    + "it to sync";
            return EffectReceipt.failed(e, List.of(new ContextFact.SyncGitFailed(repo, why)), why);
        }
        Path checkout = found.get();
        String since = src.gitHash();

        if (holds == Holding.LINK) {
            if (e.pin() != null) {
                String why = MonoRepos.writeRefusal(store, repo, "sync " + repo + " to a pin")
                        .orElse("a linked checkout is not moved from here");
                return EffectReceipt.partial(e, why, new ContextFact.SyncGitFailed(repo, why));
            }
            Reconciled reconciled = reconcile(ctx, repo, since);
            Log.info("%s: this home links to %s and does not move it; its records now name %s",
                    repo, checkout, shortSha(reconciled.after()));
            return EffectReceipt.ok(e, new ContextFact.SyncGitUpToDate(repo, "link"));
        }

        if (!GitOps.isGitRepo(checkout)) {
            String why = checkout + " is not a git checkout; mono-repo '" + repo + "' cannot be synced";
            return EffectReceipt.failed(e, List.of(new ContextFact.SyncGitFailed(repo, why)), why);
        }

        // MRC-22 review R1: both are read so that a failure is a refusal here,
        // before anything moves, and never a "clean" that a reset trusts later.
        String headBefore;
        boolean cleanBefore;
        try {
            headBefore = GitOps.headHashKnown(checkout);
            cleanBefore = GitOps.porcelainStatus(checkout).isBlank();
        } catch (GitOps.Unreadable unreadable) {
            String why = unreadable.getMessage() + "; mono-repo '" + repo + "' is not synced, so nothing "
                    + "is moved or reset over work git could not show. Nothing was changed";
            return EffectReceipt.failed(e, List.of(new ContextFact.SyncGitFailed(repo, why)), why);
        }
        EffectReceipt moved = SyncGitHandler.inRepository(e, ctx, trackingTrunk(store, repo, src), checkout);
        if (moved.status() != EffectStatus.OK) return moved;
        keepInstalledAt(ctx, repo, src);

        Reconciled reconciled;
        try {
            reconciled = reconcile(ctx, repo, since);
        } catch (IOException refused) {
            String headAfter = GitOps.headHash(checkout);
            boolean undone = false;
            if (headBefore != null && !headBefore.equals(headAfter) && cleanBefore
                    && cleanNow(checkout)) {
                // The move added upstream's commits and nothing else, and the
                // tree is clean on both sides of it: going back loses nothing.
                undone = GitOps.resetHard(checkout, headBefore);
            }
            // The move's own record refresh named the new commit; the member
            // records were never rewritten. Put the repository's record back
            // beside them.
            ctx.writeSource(src);
            String why = (refused instanceof MemberLeaveFailed ? ""
                    : "the manifest of " + repo + " at " + shortSha(headAfter) + " is refused: ")
                    + refused.getMessage() + (undone
                            ? " (the checkout was put back at " + shortSha(headBefore) + ")"
                            : " (the checkout is at " + shortSha(headAfter) + " and the records still "
                                    + "name " + shortSha(since) + ")");
            return EffectReceipt.failed(e, List.of(new ContextFact.SyncGitFailed(repo, why)), why);
        }
        if (reconciled.moved() || !reconciled.added().isEmpty() || !reconciled.removed().isEmpty()) {
            Log.ok("%s: %s -> %s; %d member(s): %d added, %d removed, %d changed", repo,
                    shortSha(reconciled.before()), shortSha(reconciled.after()),
                    reconciled.members().size(), reconciled.added().size(),
                    reconciled.removed().size(), reconciled.changed().size());
            for (String name : reconciled.added()) Log.info("  + %s", name);
            for (String name : reconciled.removed()) Log.info("  - %s", name);
            for (String name : reconciled.changed()) Log.info("  ~ %s", name);
        }
        return moved;
    }

    /** A leaving member could not be unprojected: not a refusal of the manifest. */
    private static final class MemberLeaveFailed extends IOException {
        MemberLeaveFailed(String message) { super(message); }
    }

    /**
     * Re-read the member list and restate the records in one step. A member
     * that is leaving is unprojected first, while its record and its
     * projection ledger are still there to read.
     */
    private static Reconciled reconcile(EffectContext ctx, String repo, String since) throws IOException {
        SkillStore store = ctx.store();
        Reconciled plan = MonoRepos.planReconcile(store, repo, since);
        UnitLocator locator = new UnitLocator(store);
        // MRC-17 (#496): a leaving member whose unprojection failed used to
        // be logged and its record dropped by the restate below, so the lock
        // kept a row (and an agent a projection) no record described. Now the
        // reconcile stops there: no record is dropped, the lock rows of the
        // members that had already left are put back, and the sync fails
        // naming the member.
        java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
        dev.skillmanager.lock.UnitsLock lockBefore = dev.skillmanager.lock.UnitsLock.empty();
        if (!plan.removed().isEmpty()) {
            try {
                lockBefore = dev.skillmanager.lock.UnitsLockReader.read(lockPath);
            } catch (IOException unreadable) {
                // A lock that cannot be read has no rows to put back; the
                // member's own leave fails below and says why.
            }
        }
        List<String> left = new ArrayList<>();
        for (String leaving : plan.removed()) {
            InstalledUnit record = ctx.sourceStore().read(leaving).orElse(null);
            if (record == null) continue;
            boolean flat = record.unitKind() != null && locator.holdsFlatName(leaving, record.unitKind());
            String why = MonoRepoRemover.leave(store, ctx.gateway(), record, flat);
            if (why != null) {
                boolean restored = MonoRepoRemover.restoreLockRows(lockPath, lockBefore, plan.removed());
                throw new MemberLeaveFailed(leaving + " left mono-repo " + repo + " upstream and could "
                        + "not be taken out of the agents and the lock: " + why + ". Its record is kept, "
                        + "and no other record was changed"
                        + (restored ? "" : "; the lock could NOT be put back and may lack rows")
                        + (left.isEmpty() ? "" : "; already taken out of the agents: "
                                + String.join(", ", left))
                        + ". Fix the cause, then run `sync " + repo + "` again");
            }
            left.add(leaving);
        }
        Reconciled done = MonoRepos.restateFromCheckout(store, repo, since);
        ctx.invalidate();
        ctx.recordMonoRepoSync(done);
        return done;
    }

    /**
     * {@code record}, tracking the repository's trunk.
     *
     * <p>A checkout that was edited sits on a branch named for its home, or
     * on a publish branch, and its record names that branch. Neither is what
     * {@code sync} follows: fetched by that name, the "upstream" would be the
     * local branch itself and the trunk would never arrive. So the ref handed
     * to the move is the first trunk-like ref recorded by this home or a home
     * above it, and none when there is none, which the move reads as "the
     * remote's default branch".
     */
    private static InstalledUnit trackingTrunk(SkillStore store, String repo, InstalledUnit record) {
        String ref = trunkLike(record.gitRef());
        SkillStore at = store;
        for (int i = 0; ref == null && i < 16; i++) {
            Path parent = dev.skillmanager.policy.CacheResolver.parentHome(at);
            if (parent == null) break;
            at = new SkillStore(parent);
            ref = MonoRepos.record(at, repo).map(InstalledUnit::gitRef).map(MonoRepoSync::trunkLike)
                    .orElse(null);
        }
        if (java.util.Objects.equals(ref, record.gitRef())) return record;
        return new InstalledUnit(record.name(), record.version(), record.kind(), record.installSource(),
                record.origin(), record.gitHash(), ref, record.installedAt(), record.errors(),
                record.unitKind(), record.repository(), record.subpath(), record.checkout());
    }

    /**
     * A single-unit sync stamps its record with the time of the move. For a
     * mono-repo that stamp is when it was INSTALLED, which decides which of
     * several same-named units holds a flat name, and a sync is not a
     * reinstall: put it back before the members are restated from it.
     */
    private static void keepInstalledAt(EffectContext ctx, String repo, InstalledUnit before)
            throws IOException {
        InstalledUnit now = ctx.sourceStore().read(repo).orElse(null);
        if (now == null || java.util.Objects.equals(now.installedAt(), before.installedAt())) return;
        ctx.writeSource(new InstalledUnit(now.name(), now.version(), now.kind(), now.installSource(),
                now.origin(), now.gitHash(), now.gitRef(), before.installedAt(), now.errors(),
                now.unitKind(), now.repository(), now.subpath(), now.checkout()));
    }

    private static String trunkLike(String ref) {
        if (ref == null || ref.isBlank()) return null;
        if (ref.startsWith("home/") || ref.startsWith(dev.skillmanager.project.UnitPublisher.BRANCH_PREFIX)) {
            return null;
        }
        return ref;
    }

    /**
     * The names stage 2 of a sync does per-unit work for, given the names the
     * sync was asked about: a mono-repo's name stands for the members its
     * reconcile added or changed, and for nothing when it changed none.
     */
    public static List<String> expandTargets(EffectContext ctx, List<String> names) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            if (name != null && MonoRepos.isInstalled(ctx.store(), name)) {
                Reconciled reconciled = ctx.monoRepoSyncs().get(name);
                if (reconciled != null) out.addAll(reconciled.touched());
            } else {
                out.add(name);
            }
        }
        return out;
    }

    private static String shortSha(String sha) {
        if (sha == null) return "<none>";
        return sha.length() > 10 ? sha.substring(0, 10) : sha;
    }

    /** A status that fails is not clean (MRC-22 review R1): no reset follows it. */
    private static boolean cleanNow(Path checkout) {
        try {
            return GitOps.porcelainStatus(checkout).isBlank();
        } catch (GitOps.Unreadable unreadable) {
            return false;
        }
    }
}
