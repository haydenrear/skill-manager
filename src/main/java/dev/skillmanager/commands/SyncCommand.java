package dev.skillmanager.commands;

import dev.skillmanager.app.SyncUseCase;
import dev.skillmanager.effects.DryRunInterpreter;
import dev.skillmanager.effects.LiveInterpreter;
import dev.skillmanager.effects.Program;
import dev.skillmanager.effects.ProgramInterpreter;
import dev.skillmanager.effects.UnitReadProblemReporter;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.model.Skill;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.UnitReadProblem;
import dev.skillmanager.util.Log;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * {@code sync [name] [--from <dir>] [--git-latest] [--merge]} — pull
 * upstream changes for git-tracked installs and re-run the install
 * side-effects pipeline (tools, CLI deps, MCP register, agent symlinks).
 *
 * <p>Every side effect (the merge, the prompt + diff for {@code --from},
 * the post-update tail, orphan-detection) lives in the {@link SyncUseCase}
 * program — the command just resolves targets and hands off.
 */
@Command(name = "sync",
        description = "Refresh installed units and re-run install side effects.",
        footer = """

                Sync modes:
                  - skill-manager sync <name> - refresh one installed unit.
                  - skill-manager sync <name> --to <sha> - move one unit to an exact revision.
                  - skill-manager sync - refresh every installed unit.
                  - skill-manager sync <name> --from <dir> --yes - refresh from a local working tree.
                  - skill-manager sync --lock <units.lock.toml> - reconcile a vendored lock file.
                  - skill-manager sync --refresh - rewrite units.lock.toml from live installs.

                For plugins, sync regenerates the plugin marketplace under
                $SKILL_MANAGER_HOME/plugin-marketplace/ and re-registers each
                plugin with Claude/Codex via their CLIs so hooks reload.
                """)
public final class SyncCommand implements Callable<Integer> {

    private final SkillStore injectedStore;

    public SyncCommand() {
        this(null);
    }

    public SyncCommand(SkillStore injectedStore) {
        this.injectedStore = injectedStore;
    }

    @Parameters(index = "0", arity = "0..1",
            description = "Unit name to sync — skill or plugin (default: all installed)")
    public String name;

    @Option(names = "--from",
            description = "Local directory to pull unit content from (shape must match the installed unit kind). "
                    + "Without --merge: shows diff and prompts before overwriting. "
                    + "With --merge and a git-backed source: 3-way merge against the source's HEAD. "
                    + "Requires <name>.")
    public Path fromDir;

    /**
     * HIS-9. The one verb this was missing, and the omission was load-bearing.
     *
     * <p>{@code --home} was declared on {@code home}, {@code exec} and
     * {@code unit} only, so {@code sync --home <x>} answered
     * {@code Unknown option: '--home'} — and {@code sync} is what
     * {@code bootstrap-home.sh} runs and what a pinned shim's home-mismatch
     * refusal has to be able to recommend. A refusal whose remedy the product
     * rejects is worse than no remedy.
     *
     * <p>Additive: it changes nothing about what a sync does, and an unset value
     * still means {@code $SKILL_MANAGER_HOME} exactly as before. It also gives
     * the pinned shim's refusal something to name, which is why the guard
     * exempts a command line carrying this flag — intent is stated by the
     * caller rather than guessed by the shim.
     */
    @Option(names = "--home",
            description = "Skill Manager home. Defaults to $SKILL_MANAGER_HOME.")
    java.nio.file.Path home;

    @Option(names = {"-y", "--yes"},
            description = "Skip the approval prompt for --from.")
    public boolean yes;

    @Option(names = "--merge",
            description = "Allow a 3-way merge against the resolved upstream when local edits exist. "
                    + "Conflicts leave the working tree in conflicted state and set MERGE_CONFLICT until resolved.")
    public boolean merge;

    @Option(names = "--git-latest",
            description = "Fetch the install-time gitRef (branch / tag), or HEAD when none was "
                    + "recorded, instead of falling back to the remote's default branch.")
    public boolean gitLatest;

    @Option(names = "--skip-agents",
            description = "Don't refresh agent symlinks or MCP-config entries.")
    public boolean skipAgents;

    /**
     * ARTI-21 (#123). This flag used to gate MCP REGISTRATION as well, and that
     * was one switch over two concerns — see {@code SyncUseCase.Options} for
     * the split and the evidence behind it. It now gates only the thing that
     * motivated it: STARTING a gateway.
     *
     * <p>The name is kept because it is the flag that shipped, and its meaning
     * is narrowed rather than repurposed: it still means "do the gateway work
     * this sync would otherwise not do". What changed is that registering
     * against a gateway that is ALREADY UP stopped counting as gateway work a
     * sync has to be asked for, because that path has never been able to roll a
     * sync back — it pings and skips.
     */
    @Option(names = {"--include-mcp", "--start-gateway"},
            description = "Ensure the virtual-MCP gateway is running before syncing, "
                    + "starting it if it is not. OPT-IN, because a content refresh at a "
                    + "project or worktree home must not be rolled back by a gateway that "
                    + "isn't there. Registering against a gateway that is ALREADY running "
                    + "needs no flag and happens by default.")
    public boolean includeMcp;

    @Option(names = "--skip-mcp",
            description = "Don't re-register MCP servers with the gateway, and don't start "
                    + "one. Wins over --include-mcp when both are given.")
    public boolean skipMcp;

    @Option(names = "--dry-run",
            description = "Print the effects the program would run without mutating filesystem, "
                    + "or gateway.")
    public boolean dryRun;

    @Option(names = "--force",
            description = "Doc-repo sync only: clobber locally-edited and conflict destinations. "
                    + "Lost edits are surfaced as warnings.")
    public boolean force;

    @Option(names = "--force-scripts",
            description = "Rerun skill-script CLI deps even when the previous fingerprint matches "
                    + "and the declared binary already exists. Does not bypass policy.install gates.")
    public boolean forceScripts;

    /**
     * HP-2 (#407): the primitive that was missing — move ONE installed unit to
     * an exact revision, older or newer than HEAD, carrying worktree edits onto
     * it by three-way apply, or refuse by name. The installed record (and so the
     * units lock) then tracks that revision, so a later plain {@code sync} stays.
     */
    @Option(names = "--to",
            description = "Move <name> to this exact revision (sha, tag or branch), older or newer "
                    + "than HEAD. Local edits are carried onto it by a three-way apply; a conflict "
                    + "or a local commit the revision lacks refuses by name and changes nothing. "
                    + "The installed record and units.lock.toml then track that revision.")
    public String toRevision;

    @Option(names = "--lock",
            description = "Reconcile against a vendored units.lock.toml at <path>. "
                    + "Walks the diff against the live state and runs sync over the listed units; "
                    + "running twice yields the same disk state.")
    public Path lockPath;

    @Option(names = "--refresh",
            description = "Re-write units.lock.toml from the live install set. Useful after "
                    + "out-of-band changes to sources or to bootstrap a lock from an existing install.")
    public boolean refresh;

    @Override
    public Integer call() throws Exception {
        // One tally per invocation, and the CLI is one invocation per process --
        // but tests share a JVM, so a stale count from a previous case would
        // otherwise be attributed to this one.
        dev.skillmanager.bindings.ChildHomeTally.reset();
        SkillStore store = injectedStore != null
                ? injectedStore
                : home != null
                    ? new SkillStore(home.toAbsolutePath().normalize())
                    : SkillStore.defaultStore();
        store.init();

        // A frozen home refuses every mutation below, including --refresh:
        // rewriting units.lock.toml from live state is how a frozen home
        // would quietly adopt drift that happened out of band.
        try {
            dev.skillmanager.policy.HomePolicy.requireLive(store, "sync");
        } catch (dev.skillmanager.policy.FrozenHomeException frozen) {
            Log.error("%s", frozen.getMessage());
            return dev.skillmanager.policy.FrozenHomeException.EXIT_CODE;
        }

        // --refresh is a one-shot lockfile rewrite; it doesn't run the
        // sync pipeline at all.
        if (refresh) {
            return runRefresh(store);
        }

        // --lock <path> swaps the implicit "all installed" target list
        // for the units listed in the lock at <path>. Acts as the
        // primary reconciliation entry point per ticket 10.
        if (lockPath != null) {
            return runFromLock(store, lockPath);
        }

        if (toRevision != null && (name == null || name.isBlank() || fromDir != null || gitLatest)) {
            Log.error("--to requires a unit name and cannot be combined with --from or --git-latest");
            return 2;
        }

        if (fromDir != null && (name == null || name.isBlank())) {
            Log.error("--from requires a skill name");
            return 2;
        }

        GatewayConfig gw = GatewayConfig.resolve(store, null);

        // A user-named unit that isn't installed is an error (exit 3),
        // distinct from the empty-store case (no targets, exit 0 with a
        // warning). Kind-agnostic check — sync handles both skills and
        // plugins.
        // MRC-10 (#473), MRC-12 (#475): the repository is the unit of sync.
        // A member is never synced apart from its mono-repo and is refused
        // here, naming the repository; the repository's own name is the
        // whole-repository sync and goes on.
        boolean monoRepo = name != null && !name.isBlank()
                && dev.skillmanager.store.MonoRepos.isInstalled(store, name);
        if (name != null && !name.isBlank()) {
            var apart = dev.skillmanager.store.MonoRepos.apartRefusal(store, name, "sync");
            if (apart.isPresent()) {
                Log.error("%s", apart.get());
                return 1;
            }
            // MAN2-6: `./<unit>` names the unit installed alone in this home
            // when a member shares its bare name. From here on it is that unit.
            dev.skillmanager.store.UnitLocator locator = new dev.skillmanager.store.UnitLocator(store);
            var ownRefusal = locator.ownRefusal(name);
            if (ownRefusal.isPresent()) {
                Log.error("%s", ownRefusal.get());
                return 1;
            }
            name = locator.ownNameOrNull(name);
        }
        if (monoRepo && fromDir != null) {
            Log.error("--from applies a directory to one unit; a mono-repo syncs from its remote: "
                    + "skill-manager sync %s", name);
            return 2;
        }

        if (name != null && !name.isBlank() && !monoRepo && !store.containsUnit(name)) {
            // A retired unit is not "not installed" to the operator who was
            // told to sync it: its carrier serves the name now. Saying "not
            // installed: skill-manager" sent agents off to reinstall it.
            var retired = dev.skillmanager.lifecycle.UnitSupersession.retirementFor(name);
            // Whichever serving carrier this home actually holds. SI-18 renamed
            // the carrier to tla-spec-dev, and a home that migrated under the
            // old rows holds `skt` and nothing else; reading only the current
            // name would answer "not installed: skill-manager" for a home where
            // the name resolves perfectly well, which is the exact message this
            // branch was added to stop printing.
            String installedCarrier = retired
                    .map(dev.skillmanager.lifecycle.UnitSupersession::servingCarriers)
                    .orElse(java.util.Set.of())
                    .stream().filter(store::containsPlugin).findFirst().orElse(null);
            if (installedCarrier != null) {
                Log.info("%s ships inside the %s plugin now — syncing %s", name,
                        installedCarrier, installedCarrier);
                name = installedCarrier;
            } else {
                Log.error("not installed: %s", name);
                // A carrier named before it has ever been installed: the one
                // thing an operator told "sync skt" needs is how to get it.
                // Former carrier names count — "sync skt" is still the command
                // somebody types, and it should route to the bundle that
                // carries skt rather than dead-end.
                final String named = name;
                var rowsForName = dev.skillmanager.lifecycle.UnitSupersession.TABLE.stream()
                        .filter(r -> dev.skillmanager.lifecycle.UnitSupersession
                                .servingCarriers(r).contains(named))
                        .toList();
                if (!rowsForName.isEmpty()) {
                    String carrier = rowsForName.get(0).carrier();
                    var standalone = rowsForName.stream()
                            .filter(r -> store.containsUnit(r.unit()))
                            .map(dev.skillmanager.lifecycle.UnitSupersession.Retirement::unit).toList();
                    Log.info("%s is not in this home yet — install it: skill-manager install %s%s",
                            named,
                            dev.skillmanager.lifecycle.UnitSupersession.installCoordFor(carrier),
                            standalone.isEmpty() ? ""
                                    : " (that retires the standalone " + String.join(", ", standalone)
                                            + " automatically)");
                }
                return 3;
            }
        }

        if (toRevision != null && kindOf(store, name) == dev.skillmanager.model.UnitKind.HARNESS) {
            Log.error("--to does not apply to a harness template: %s", name);
            return 2;
        }

        ResolvedTargets resolved = resolveTargets(store);
        if (resolved.targets().isEmpty()) {
            Log.warn("no units installed");
            return 0;
        }

        // Two arguments, two concerns (#123). Registration is on by default
        // again — it pings and skips when no gateway answers — while STARTING
        // one stays opt-in, which is the half 7fce8ed was right about.
        SyncUseCase.Options opts = new SyncUseCase.Options(
                gitLatest, merge, !skipMcp, !skipAgents, yes, forceScripts,
                includeMcp && !skipMcp);
        dev.skillmanager.effects.StagedProgram<SyncUseCase.Report> program =
                SyncUseCase.buildProgram(store, gw, opts, resolved.targets(), resolved.readProblems());
        SyncUseCase.Report report;
        if (dryRun) {
            report = new DryRunInterpreter(store).runStaged(program);
        } else {
            dev.skillmanager.effects.Executor.Outcome<SyncUseCase.Report> outcome =
                    new dev.skillmanager.effects.Executor(store, gw).runStaged(program);
            report = outcome.result();
            if (outcome.rolledBack()) {
                Log.warn("sync rolled back %d effect(s) — store + gateway state restored",
                        outcome.applied().size());
            }
        }
        // worstRc reflects the SyncGit fact severity (refused=7, conflicted=8,
        // sync-failed=1). errorCount picks up the post-update tail's failures
        // (gateway unreachable, MCP register errors, agent sync errors) — these
        // wouldn't otherwise surface as a non-zero exit.
        int worst = report.worstRc();
        if (worst != 0) return worst;
        // #428 R2: `--to` is a promise about HEAD, the installed record AND the
        // units lock. Read all three back and name the unit if any disagrees —
        // a swallowed record write or a failed lock write used to exit 0 here.
        if (!dryRun && toRevision != null) {
            List<String> off = dev.skillmanager.effects.SyncGitPin.offPin(store, name,
                    toRevision.matches("[0-9a-fA-F]{7,40}") ? toRevision : null);
            if (!off.isEmpty()) {
                Log.error("%s: did not reach %s — %s", name, toRevision, String.join("; ", off));
                return 1;
            }
        }
        if (report.errorCount() > 0) return 1;
        // Typed rather than folded into the generic 1, so a caller can tell
        // this apart from a post-update tail failure. `sync` already exits
        // non-zero for several unrelated reasons, which is exactly why the
        // violations need their own code to be evidence of anything.
        if (report.markdownImportViolations() > 0) {
            return dev.skillmanager.validation.MarkdownImportValidator.EXIT_CODE;
        }
        return 0;
    }

    /** The git target for the named unit: pinned under {@code --to}, ordinary otherwise. */
    private SyncUseCase.Target namedGitTarget() {
        if (toRevision == null) return new SyncUseCase.Target.Git(name);
        boolean fullSha = toRevision.matches("[0-9a-fA-F]{40}");
        return new SyncUseCase.Target.Git(name, new dev.skillmanager.effects.SkillEffect.SyncGit.Pin(
                null, toRevision, fullSha ? toRevision.toLowerCase() : null));
    }

    private record ResolvedTargets(List<SyncUseCase.Target> targets, List<UnitReadProblem> readProblems) {}

    private ResolvedTargets resolveTargets(SkillStore store) throws IOException {
        if (name != null && !name.isBlank()) {
            // Kind-aware dispatch:
            //   SKILL / PLUGIN  → git pull or --from dir
            //   DOC             → SyncDocRepo (four-state matrix)
            //   HARNESS         → fan out one SyncHarness per known
            //                     instance of that template
            if (dev.skillmanager.store.MonoRepos.isInstalled(store, name)) {
                return new ResolvedTargets(List.of(namedGitTarget()), List.of());
            }
            dev.skillmanager.model.UnitKind kind = kindOf(store, name);
            if (fromDir != null) {
                List<SyncUseCase.Target> targets = new ArrayList<>();
                targets.add(new SyncUseCase.Target.FromDir(name, fromDir));
                if (kind == dev.skillmanager.model.UnitKind.DOC) {
                    targets.add(new SyncUseCase.Target.DocRepo(name, force));
                } else if (kind == dev.skillmanager.model.UnitKind.HARNESS) {
                    targets.addAll(harnessInstanceTargets(store, name));
                }
                return new ResolvedTargets(targets, List.of());
            }
            if (kind == dev.skillmanager.model.UnitKind.DOC) {
                // Git pull FIRST, then the four-state binding matrix — a
                // doc unit that only re-applied bindings never moved its
                // checkout or its installed record, so `--git-latest`
                // reported success while the record kept the stale sha
                // and every version check nagged forever (#173).
                // SyncGitHandler no-ops gracefully for non-git installs.
                return new ResolvedTargets(List.of(
                        namedGitTarget(),
                        new SyncUseCase.Target.DocRepo(name, force)), List.of());
            }
            if (kind == dev.skillmanager.model.UnitKind.HARNESS) {
                return new ResolvedTargets(harnessInstanceTargets(store, name), List.of());
            }
            return new ResolvedTargets(List.of(namedGitTarget()), List.of());
        }
        // Walk every installed unit so a no-arg sync re-runs the
        // post-update tail (or doc-repo drift sweep, or harness
        // reconcile) over the full set rather than missing kinds.
        List<SyncUseCase.Target> out = new ArrayList<>();
        // MRC-12: each mono-repo moves once, BEFORE its members are visited,
        // so the tail below sees the member list the move left. A repository
        // that is the project itself is not moved by a whole-home sync: that
        // checkout is the project's own working tree, and pulling it is its
        // owner's (`sync <repo>` by name does it). Its records are restated
        // from wherever the checkout already is.
        for (String repo : dev.skillmanager.store.MonoRepos.names(store)) {
            if (dev.skillmanager.store.MonoRepos.holding(store, repo)
                    == dev.skillmanager.store.MonoRepos.Holding.PROJECT) {
                if (!dryRun) {
                    try {
                        dev.skillmanager.store.MonoRepos.restateFromCheckout(store, repo);
                    } catch (IOException unreadable) {
                        Log.warn("%s: could not restate its member records from the project "
                                + "checkout: %s", repo, unreadable.getMessage());
                    }
                }
                continue;
            }
            out.add(new SyncUseCase.Target.Git(repo));
        }
        var listed = store.listInstalledUnits();
        for (var u : listed.units()) {
            switch (u.kind()) {
                case DOC -> {
                    // Same order as the named-DOC case: pull, then matrix.
                    out.add(new SyncUseCase.Target.Git(u.name()));
                    out.add(new SyncUseCase.Target.DocRepo(u.name(), force));
                }
                case HARNESS -> out.addAll(harnessInstanceTargets(store, u.name()));
                // A mono-repo member (MRC-10) is a target like any unit, so the
                // tail still installs its dependencies and projects it. Its
                // git step is skipped by SyncGitHandler: it moves with its
                // repository, which is MRC-12's.
                case SKILL, PLUGIN -> out.add(new SyncUseCase.Target.Git(u.name()));
                case REPO -> { }  // a container, never listed as a unit (MRC-10)
            }
        }
        return new ResolvedTargets(out, listed.problems());
    }

    /**
     * Discover every live instance of {@code templateName} from the
     * binding ledger and emit one {@link SyncUseCase.Target.Harness}
     * per instance. Instances are identified by the
     * {@code harness:<instanceId>:} prefix on harness-source bindings.
     */
    private static List<SyncUseCase.Target> harnessInstanceTargets(SkillStore store, String templateName) {
        dev.skillmanager.bindings.BindingStore bs = new dev.skillmanager.bindings.BindingStore(store);
        java.util.Set<String> instanceIds = new java.util.LinkedHashSet<>();
        for (var b : bs.listAll()) {
            if (b.source() != dev.skillmanager.bindings.BindingSource.HARNESS) continue;
            String id = b.bindingId();
            if (!id.startsWith("harness:")) continue;
            String rest = id.substring("harness:".length());
            int colon = rest.indexOf(':');
            if (colon < 0) continue;
            instanceIds.add(rest.substring(0, colon));
        }
        if (instanceIds.isEmpty()) {
            Log.warn("harness template %s has no live instances — `skill-manager harness instantiate %s`",
                    templateName, templateName);
            return List.of();
        }
        List<SyncUseCase.Target> out = new ArrayList<>(instanceIds.size());
        for (String iid : instanceIds) {
            out.add(new SyncUseCase.Target.Harness(templateName, iid));
        }
        return out;
    }

    private static dev.skillmanager.model.UnitKind kindOf(SkillStore store, String unitName) {
        return new dev.skillmanager.source.UnitStore(store)
                .read(unitName)
                .map(dev.skillmanager.source.InstalledUnit::unitKind)
                .orElse(dev.skillmanager.model.UnitKind.SKILL);
    }

    /**
     * {@code --refresh}: re-write units.lock.toml from the live install
     * set without running the sync pipeline. Useful after out-of-band
     * changes (manual edits to skills/, legacy installs from before
     * UpdateUnitsLock landed) and for bootstrapping a lock the first
     * time.
     */
    private static int runRefresh(SkillStore store) throws IOException {
        var liveState = LockCommand.readLiveState(store);
        UnitReadProblemReporter.render(store, liveState.problems(), false);
        dev.skillmanager.lock.UnitsLock live = liveState.lock();
        java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
        dev.skillmanager.lock.UnitsLockWriter.atomicWrite(live, lockPath);
        Log.ok("units.lock.toml refreshed (%d unit(s)) → %s", live.units().size(), lockPath);
        return 0;
    }

    /**
     * {@code --lock <path>}: reconcile disk toward the supplied lock.
     * Walks the diff between the target lock and the live state, then
     * sync's the units that need attention. Idempotent — a second run
     * against the same lock is a no-op once disk converged.
     *
     * <p>For 10c, the reconciliation strategy is conservative:
     * <ul>
     *   <li>Missing-from-disk units present in the lock: log a warning
     *       and recommend {@code skill-manager install}. Reverse-
     *       engineering an install coord from a {@link
     *       dev.skillmanager.lock.LockedUnit} row's origin/ref is
     *       implementable but adds Resolver-level surface area better
     *       gated behind its own ticket.</li>
     *   <li>In-disk units missing from the lock: log a warning and
     *       recommend {@code skill-manager uninstall} or
     *       {@code skill-manager sync --refresh} (if the user wants
     *       to keep the install but adopt the live state into the
     *       lock).</li>
     *   <li>Bumped (sha drift): emit a regular {@code SyncGit} target
     *       for each, fetching the recorded ref. The git handler will
     *       advance the working tree.</li>
     * </ul>
     *
     * <p>Convergence: after one run, drift is reported but nothing
     * disappears or appears. After a manual install/uninstall + a
     * second {@code --lock}, the bumped paths converge. Idempotence
     * holds in the steady state.
     */
    private int runFromLock(SkillStore store, Path target) throws Exception {
        dev.skillmanager.lock.UnitsLock targetLock;
        try {
            targetLock = dev.skillmanager.lock.UnitsLockReader.read(target);
        } catch (IOException io) {
            Log.error("could not read lock at %s: %s", target, io.getMessage());
            return 2;
        }
        var liveState = LockCommand.readLiveState(store);
        dev.skillmanager.lock.UnitsLock liveLock = liveState.lock();
        dev.skillmanager.lock.LockDiff diff =
                dev.skillmanager.lock.LockDiff.between(liveLock, targetLock);

        if (diff.isEmpty()) {
            UnitReadProblemReporter.render(store, liveState.problems(), false);
            Log.ok("disk state matches %s — no reconciliation needed", target);
            return 0;
        }

        for (var u : diff.added()) {
            Log.warn("not installed: %s — run `skill-manager install %s%s` to converge",
                    u.name(), u.name(),
                    u.version() == null ? "" : "@" + u.version());
        }
        for (var u : diff.removed()) {
            Log.warn("on disk but not in lock: %s — run `skill-manager uninstall %s` "
                    + "or `skill-manager sync --refresh` to adopt the live state",
                    u.name(), u.name());
        }

        if (diff.bumped().isEmpty()) {
            UnitReadProblemReporter.render(store, liveState.problems(), false);
            // Reported drift but nothing actionable from --lock alone.
            return diff.added().isEmpty() && diff.removed().isEmpty() ? 0 : 1;
        }

        // Re-sync the bumped units. SyncGit fetches the recorded ref and
        // the lock will follow via the existing UpdateUnitsLock effect at
        // the end of the sync program.
        GatewayConfig gw = GatewayConfig.resolve(store, null);
        List<SyncUseCase.Target> targets = new ArrayList<>();
        // HP-2 (#406): each bumped row carries the lock's IDENTITY — origin,
        // ref and resolved sha — into the target. It used to be
        // Target.Git(name), which re-read the installed record and followed
        // its old ref: a row pinning B landed on main's tip C and the command
        // still exited 0.
        for (var b : diff.bumped()) targets.add(lockTarget(b.after()));
        SyncUseCase.Options opts = new SyncUseCase.Options(
                /*gitLatest=*/false, merge, !skipMcp, !skipAgents, yes, forceScripts,
                includeMcp && !skipMcp);
        dev.skillmanager.effects.StagedProgram<SyncUseCase.Report> program =
                SyncUseCase.buildProgram(store, gw, opts, targets, liveState.problems());
        SyncUseCase.Report report;
        if (dryRun) {
            report = new DryRunInterpreter(store).runStaged(program);
        } else {
            dev.skillmanager.effects.Executor.Outcome<SyncUseCase.Report> outcome =
                    new dev.skillmanager.effects.Executor(store, gw).runStaged(program);
            report = outcome.result();
            if (outcome.rolledBack()) {
                Log.warn("sync --lock rolled back %d effect(s)", outcome.applied().size());
            }
        }
        int worst = report.worstRc();
        if (worst != 0) return worst;
        if (!dryRun && !reachedLock(store, diff)) return 1;
        if (report.errorCount() > 0) return 1;
        return 0;
    }

    /** The sync target for one lock row: pinned when the row names an identity. */
    public static SyncUseCase.Target lockTarget(dev.skillmanager.lock.LockedUnit row) {
        boolean hasSha = row.resolvedSha() != null && !row.resolvedSha().isBlank();
        boolean hasRef = row.ref() != null && !row.ref().isBlank();
        if (!hasSha && !hasRef) return new SyncUseCase.Target.Git(row.name());
        return new SyncUseCase.Target.Git(row.name(), new dev.skillmanager.effects.SkillEffect.SyncGit.Pin(
                blankToNull(row.origin()), hasRef ? row.ref() : null, hasSha ? row.resolvedSha() : null));
    }

    /**
     * The last word on "converged": re-read the live rows and compare the
     * identity each bumped target row asked for. A sync that exits 0 at a
     * different revision is the defect #406 reports, so a mismatch here is an
     * error naming the unit whatever the pipeline's receipts said.
     */
    private static boolean reachedLock(SkillStore store, dev.skillmanager.lock.LockDiff diff) throws IOException {
        java.util.Map<String, dev.skillmanager.lock.LockedUnit> live = new java.util.HashMap<>();
        for (var u : LockCommand.readLiveState(store).lock().units()) live.put(u.name(), u);
        boolean ok = true;
        for (var b : diff.bumped()) {
            var want = b.after();
            var got = live.get(want.name());
            List<String> off = new ArrayList<>();
            if (got == null) {
                off.add("not installed");
            } else {
                if (want.resolvedSha() != null && !want.resolvedSha().equals(got.resolvedSha()))
                    off.add("resolved_sha " + got.resolvedSha() + " != " + want.resolvedSha());
                if (want.ref() != null && !want.ref().equals(got.ref()))
                    off.add("ref " + got.ref() + " != " + want.ref());
                if (want.origin() != null && !want.origin().isBlank() && !want.origin().equals(got.origin()))
                    off.add("origin " + got.origin() + " != " + want.origin());
                // #428 R2: the live rows above are the RECORDS; the lock file
                // is a separate write that can fail on its own.
                if (want.resolvedSha() != null) {
                    off.addAll(dev.skillmanager.effects.SyncGitPin.offPin(store, want.name(), want.resolvedSha()));
                }
            }
            if (!off.isEmpty()) {
                ok = false;
                Log.error("%s: did not reach the lock — %s", want.name(), String.join("; ", off));
            }
        }
        return ok;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
