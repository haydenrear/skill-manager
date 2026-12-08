package dev.skillmanager.effects;

import dev.skillmanager.app.RemoveUseCase;
import dev.skillmanager.bindings.ChildHomeRegistry;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.project.SkillProjectLockStore;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.store.MonoRepoCustody;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.UnitLocator;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Takes a mono-repo out of a home, whole: {@code uninstall <repo>},
 * {@code remove <repo>} and {@code repo release <repo>} (MRC-12, #475;
 * {@code UninstallMonoRepo} in {@code MonoRepoInternal}, {@code CloseOutHome}
 * and {@code RemovePrimaryClone} in {@code MonoRepoSyncInternal}).
 *
 * <p>The repository is the unit of removal as it is of sync: every member
 * leaves with it, in one step, and none apart from it.
 *
 * <ol>
 *   <li><b>Refused first, changing nothing</b>, when a skill project or a
 *       child home claims a member, and when removing the checkout would lose
 *       work: for the primary clone while a git worktree of it exists, a home
 *       links to it, or it holds commits the remote lacks; for a worktree or
 *       a private clone while it holds uncommitted edits or commits its
 *       parent's checkout lacks ({@link MonoRepoCustody}).</li>
 *   <li>Each member is unprojected from the agents and leaves the lock.</li>
 *   <li>The checkout goes by what this home holds: a git worktree is removed
 *       with {@code git worktree remove} and pruned, and the primary clone it
 *       belongs to is never touched; and every record is dropped.</li>
 * </ol>
 */
public final class MonoRepoRemover {

    /** Refused: nothing was changed. */
    public static final int REFUSED_EXIT_CODE = 1;

    /** No mono-repo of that name in this home. */
    public static final int NOT_FOUND_EXIT_CODE = 2;

    /** The removal started and did not finish. */
    public static final int FAILED_EXIT_CODE = 4;

    private MonoRepoRemover() {}

    public record Outcome(int exitCode, String repo, Holding held, List<String> members, String detail) {
        public Outcome {
            members = members == null ? List.of() : List.copyOf(members);
        }
    }

    public static Outcome remove(SkillStore store, GatewayConfig gw, String repo, boolean dryRun) {
        return remove(store, gw, repo, dryRun, false);
    }

    /**
     * @param force delete the files git ignores along with the checkout
     *              ({@link MonoRepoCustody#release(SkillStore, String, boolean)});
     *              the outcome names them
     */
    public static Outcome remove(SkillStore store, GatewayConfig gw, String repo, boolean dryRun,
                                 boolean force) {
        if (!MonoRepos.isInstalled(store, repo)) {
            return new Outcome(NOT_FOUND_EXIT_CODE, repo, Holding.NONE, List.of(),
                    "no mono-repo named '" + repo + "' is installed in " + store.root());
        }
        Holding holds = MonoRepos.holding(store, repo);
        List<InstalledUnit> members = MonoRepos.memberRecords(store, repo);
        List<String> names = members.stream().map(InstalledUnit::name).toList();
        try {
            // The checkout's own custody first: it is the refusal that says what
            // would be LOST, and it does not depend on who else names a member.
            Optional<String> refusal = MonoRepoCustody.releaseRefusal(store, repo, force);
            if (refusal.isPresent()) {
                return new Outcome(REFUSED_EXIT_CODE, repo, holds, names, refusal.get());
            }
            List<String> claims = new ArrayList<>();
            for (String member : names) {
                for (String project : new SkillProjectLockStore(store).projectsClaiming(member)) {
                    claims.add(member + " is claimed by skill project " + project);
                }
                for (String child : new ChildHomeRegistry(store).childHomesClaiming(member)) {
                    claims.add(member + " is claimed by child home " + child);
                }
            }
            if (!claims.isEmpty()) {
                return new Outcome(REFUSED_EXIT_CODE, repo, holds, names, "mono-repo '" + repo
                        + "' cannot be removed: " + String.join("; ", claims)
                        + " (remove the project lock or the child home first). Nothing was changed.");
            }
            if (dryRun) {
                return new Outcome(0, repo, holds, names, "dry run: would unproject " + names.size()
                        + " member(s) and remove what this home holds of '" + repo + "' ("
                        + holds.wire() + ")");
            }
            // Which members are the ones projected under their bare name is
            // read while every record is still there.
            UnitLocator locator = new UnitLocator(store);
            Map<InstalledUnit, Boolean> flat = new LinkedHashMap<>();
            for (InstalledUnit member : members) {
                flat.put(member, member.unitKind() != null
                        && locator.holdsFlatName(member.name(), member.unitKind()));
            }
            for (Map.Entry<InstalledUnit, Boolean> entry : flat.entrySet()) {
                InstalledUnit member = entry.getKey();
                try {
                    new LiveInterpreter(store, gw).run(RemoveUseCase.buildMemberLeaveProgram(
                            store, gw, member.name(), member.unitKind(), entry.getValue()));
                } catch (IOException | RuntimeException failed) {
                    Log.warn("%s: its agent projection could not be removed: %s", member.name(),
                            failed.getMessage());
                }
            }
            MonoRepoCustody.Released released = MonoRepoCustody.release(store, repo, force);
            return new Outcome(0, repo, holds, names, released.detail());
        } catch (IOException | RuntimeException failed) {
            return new Outcome(FAILED_EXIT_CODE, repo, holds, names, failed.getMessage());
        }
    }
}
