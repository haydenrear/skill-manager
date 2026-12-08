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
            // MRC-17 (#496): a member whose unprojection failed used to be
            // logged and its records dropped with the rest, so units.lock kept
            // a row no record described; and a checkout that could not be
            // removed left the repository installed with its lock rows gone.
            // Now the removal stops at the first failure, with every record
            // kept and the lock rows of the members put back beside them.
            java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
            dev.skillmanager.lock.UnitsLock lockBefore = dev.skillmanager.lock.UnitsLockReader.read(lockPath);
            List<String> unprojected = new ArrayList<>();
            for (Map.Entry<InstalledUnit, Boolean> entry : flat.entrySet()) {
                InstalledUnit member = entry.getKey();
                String why = leave(store, gw, member, entry.getValue());
                if (why != null) {
                    boolean restored = restoreLockRows(lockPath, lockBefore, names);
                    return new Outcome(FAILED_EXIT_CODE, repo, holds, names, stopped(store, repo,
                            member.name() + " could not be taken out of the agents and the lock: " + why,
                            unprojected, restored));
                }
                unprojected.add(member.name());
            }
            MonoRepoCustody.Released released;
            try {
                released = MonoRepoCustody.release(store, repo, force);
            } catch (IOException | RuntimeException failed) {
                if (!MonoRepos.isInstalled(store, repo)) throw failed;
                boolean restored = restoreLockRows(lockPath, lockBefore, names);
                return new Outcome(FAILED_EXIT_CODE, repo, holds, names, stopped(store, repo,
                        "its checkout could not be removed: " + failed.getMessage(), unprojected, restored));
            }
            return new Outcome(0, repo, holds, names, released.detail());
        } catch (IOException | RuntimeException failed) {
            return new Outcome(FAILED_EXIT_CODE, repo, holds, names, failed.getMessage());
        }
    }

    /**
     * Unproject one member and take its lock row. Null when it is done, else
     * why not. "Done" is read from what is left, not from the program's
     * word: the member has no binding recorded and no row in the lock.
     */
    static String leave(SkillStore store, GatewayConfig gw, InstalledUnit member, boolean holdsFlatName) {
        try {
            new LiveInterpreter(store, gw).run(RemoveUseCase.buildMemberLeaveProgram(
                    store, gw, member.name(), member.unitKind(), holdsFlatName));
            if (!new dev.skillmanager.bindings.BindingStore(store).read(member.name()).bindings().isEmpty()) {
                return "a binding of it is still recorded (its projection into an agent was not removed)";
            }
            java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
            if (dev.skillmanager.lock.UnitsLockReader.read(lockPath).get(member.name()).isPresent()) {
                return lockPath + " still holds its row (the file could not be written)";
            }
            return null;
        } catch (IOException | RuntimeException failed) {
            return failed.getMessage() == null ? failed.toString() : failed.getMessage();
        }
    }

    /** Put back the lock rows {@code before} held for {@code members}; false when that failed too. */
    static boolean restoreLockRows(java.nio.file.Path lockPath, dev.skillmanager.lock.UnitsLock before,
                                   List<String> members) {
        try {
            dev.skillmanager.lock.UnitsLock now = dev.skillmanager.lock.UnitsLockReader.read(lockPath);
            dev.skillmanager.lock.UnitsLock restored = now;
            for (String member : members) {
                Optional<dev.skillmanager.lock.LockedUnit> row = before.get(member);
                if (row.isPresent() && now.get(member).isEmpty()) restored = restored.withUnit(row.get());
            }
            if (restored != now) dev.skillmanager.lock.UnitsLockWriter.atomicWrite(restored, lockPath);
            return true;
        } catch (IOException | RuntimeException failed) {
            Log.warn("could not put the lock rows back in %s: %s", lockPath, failed.getMessage());
            return false;
        }
    }

    private static String stopped(SkillStore store, String repo, String why, List<String> unprojected,
                                  boolean lockRestored) {
        String again = (dev.skillmanager.store.HomeDescriptor.cliInvocation(store.root()) + " repo release "
                + dev.skillmanager.store.HomeDescriptor.shellQuote(repo) + " "
                + dev.skillmanager.store.HomeDescriptor.homeArg(store.root())).strip();
        return "the removal of mono-repo '" + repo + "' stopped part way: " + why + ". The repository "
                + "is still installed: its record and every member's record are kept"
                + (lockRestored ? ", and the lock lists every member again" : "; the lock could NOT be "
                        + "put back and may lack rows for its members")
                + ". " + (unprojected.isEmpty() ? "No member was taken out of the agents"
                        : unprojected.size() + " member(s) were already taken out of the agents and are "
                                + "not loaded by them now: " + String.join(", ", unprojected))
                + ". Fix the cause, then finish the removal with: " + again;
    }
}
