package dev.skillmanager.app;

import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectContext;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.Program;
import dev.skillmanager.effects.SkillEffect;
import dev.skillmanager.effects.StagedProgram;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.mcp.McpWriter;
import dev.skillmanager.plan.InstallPlan;
import dev.skillmanager.plan.PlanBuilder;
import dev.skillmanager.pm.PackageManagerRuntime;
import dev.skillmanager.policy.Policy;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Builds the install {@link StagedProgram}. The resolve, the pre-flight,
 * the plan-build, the commit, the post-update tail, the orphan
 * unregister, and the lock flip are ALL effects — the use case just
 * sequences them.
 *
 * <p>Two stages because the post-commit tail (SyncAgents,
 * RefreshHarnessPlugins, UpdateUnitsLock) needs the resolved unit list,
 * which doesn't exist until {@link SkillEffect.BuildResolveGraphFromSource}
 * has run. Stage 1 ends with {@link SkillEffect.RunInstallPlan}; stage 2's
 * builder reads {@link EffectContext#resolvedGraph()} and emits the
 * tail effects with the now-known unit list.
 *
 * <p>Cleanup ({@link SkillEffect.CleanupResolvedGraph}) lives in stage 1's
 * {@code alwaysAfter} so the staged temp dirs always get removed — even
 * when the resolve effect halts (e.g. typed exit code via
 * {@link ContextFact.HaltWithExitCode}) before the commit.
 */
public final class InstallUseCase {

    private InstallUseCase() {}

    public record Report(
            int errorCount,
            int exitCode,
            List<String> committed,
            Map<McpWriter.ConfigChange, List<String>> agentConfigChanges,
            List<String> orphansUnregistered,
            /**
             * Markdown skill-import violations reported by this run. Carried
             * on the report rather than left in the printed output so the
             * command can give them an exit code — see
             * {@link dev.skillmanager.validation.MarkdownImportValidator#EXIT_CODE}.
             */
            int markdownImportViolations,
            /**
             * HP-5 (#376, DEF-OHV-186): one line per FAILED or PARTIAL receipt,
             * {@code <Effect>: <message>}, in program order. {@link #errorCount}
             * said how many and nothing said which, so a caller that refused on
             * it — {@code project resolve} — could only print a count. A PARTIAL
             * receipt is not printed by the renderer, so this was the only place
             * the reason survived.
             */
            List<String> failures,
            /**
             * #428 R5: one line per CLI install the run REFUSED
             * ({@code ContextFact.CliRefused}: a shared-pin conflict, or a moved
             * pin that was not reinstalled). Non-empty makes
             * {@link #commandExitCode} non-zero.
             */
            List<String> cliRefusals) {

        public Report {
            failures = failures == null ? List.of() : List.copyOf(failures);
            cliRefusals = cliRefusals == null ? List.of() : List.copyOf(cliRefusals);
        }

        public Report(int errorCount, int exitCode, List<String> committed,
                      Map<McpWriter.ConfigChange, List<String>> agentConfigChanges,
                      List<String> orphansUnregistered, int markdownImportViolations,
                      List<String> failures) {
            this(errorCount, exitCode, committed, agentConfigChanges, orphansUnregistered,
                    markdownImportViolations, failures, List.of());
        }

        public Report(int errorCount, int exitCode, List<String> committed,
                      Map<McpWriter.ConfigChange, List<String>> agentConfigChanges,
                      List<String> orphansUnregistered, int markdownImportViolations) {
            this(errorCount, exitCode, committed, agentConfigChanges, orphansUnregistered,
                    markdownImportViolations, List.of());
        }

        public static Report empty() {
            return new Report(0, 0, List.of(), Map.of(), List.of(), 0);
        }

        /**
         * The exit code {@code install} reports for this run.
         *
         * <p>Here rather than inline in {@code InstallCommand} so the decision
         * has one spelling and can be asserted without driving picocli. The
         * order is the priority order: a typed halt (resolve failure, policy
         * gate) outranks everything; "nothing committed" (4) outranks a
         * content complaint, because a unit that did not land is a bigger fact
         * than a bad reference inside one that did; and a printed skill-import
         * violation reaches an exit code rather than being a comment under the
         * success banner.
         */
        /** #428 R5: the exit code for a run that refused a CLI install. */
        public static final int CLI_REFUSED_EXIT_CODE = 1;

        public int commandExitCode() {
            if (exitCode != 0) return exitCode;
            if (committed.isEmpty()) return 4;
            // #428 R5: the unit landed, but a CLI it declares was refused.
            // The home is not in the state its manifests declare, so the run
            // does not exit 0.
            if (!cliRefusals.isEmpty()) return CLI_REFUSED_EXIT_CODE;
            if (markdownImportViolations > 0) {
                return dev.skillmanager.validation.MarkdownImportValidator.EXIT_CODE;
            }
            return 0;
        }
    }

    /**
     * Helper still used by the {@link SkillEffect.BuildInstallPlan} handler
     * — owns the {@link Policy} / {@link CliLock} / {@link
     * PackageManagerRuntime} wiring.
     */
    public static InstallPlan buildPlan(SkillStore store, ResolvedGraph graph) throws IOException {
        return buildPlan(store, graph, false);
    }

    public static InstallPlan buildPlan(SkillStore store, ResolvedGraph graph,
                                        boolean forceScripts) throws IOException {
        return buildPlan(store, graph, forceScripts, List.of());
    }

    public static InstallPlan buildPlan(SkillStore store, ResolvedGraph graph,
                                        boolean forceScripts,
                                        List<String> forceScriptUnitNames) throws IOException {
        return buildPlan(store, graph, forceScripts, forceScriptUnitNames, true);
    }

    public static InstallPlan buildPlan(SkillStore store, ResolvedGraph graph,
                                        boolean forceScripts,
                                        List<String> forceScriptUnitNames,
                                        boolean withMcp) throws IOException {
        Policy policy = Policy.load(store);
        CliLock lock = CliLock.load(store);
        PackageManagerRuntime pmRuntime = new PackageManagerRuntime(store);
        return new PlanBuilder(
                        policy,
                        lock,
                        pmRuntime,
                        forceScripts,
                        forceScriptUnitNames == null
                                ? java.util.Set.of()
                                : new java.util.LinkedHashSet<>(forceScriptUnitNames))
                .plan(graph, true, withMcp, store.cliBinDir());
    }

    public static StagedProgram<Report> buildProgram(SkillStore store, GatewayConfig gw,
                                                     String source, String version,
                                                     boolean yes, boolean dryRun) {
        return buildProgram(store, gw, source, version, yes, dryRun, !dryRun, true);
    }

    /**
     * Variant that lets the caller suppress the gateway preflight (used
     * by {@code onboard --skip-gateway} when it routes through this use
     * case so a no-gateway install really stays no-gateway — including
     * the post-update tail's MCP register / agent sync, which are also
     * gated behind {@code withGateway}).
     */
    public static StagedProgram<Report> buildProgram(SkillStore store, GatewayConfig gw,
                                                     String source, String version,
                                                     boolean yes, boolean dryRun,
                                                     boolean withGateway) {
        return buildProgram(store, gw, source, version, yes, dryRun, withGateway, true);
    }

    /**
     * Full variant with {@code bindDefault}. When {@code false}, the
     * install is store-only — the bytes land in the store and a lock
     * entry is written, but no agent projection or default-agent
     * binding is created. Used by harness instantiation and profile
     * sync, which create their own bindings instead of inheriting the
     * implicit one.
     */
    public static StagedProgram<Report> buildProgram(SkillStore store, GatewayConfig gw,
                                                     String source, String version,
                                                     boolean yes, boolean dryRun,
                                                     boolean withGateway,
                                                     boolean bindDefault) {
        return buildProgram(store, gw, source, version, yes, dryRun,
                withGateway, bindDefault, false);
    }

    public static StagedProgram<Report> buildProgram(SkillStore store, GatewayConfig gw,
                                                     String source, String version,
                                                     boolean yes, boolean dryRun,
                                                     boolean withGateway,
                                                     boolean bindDefault,
                                                     boolean forceScripts) {
        String operationId = "install-" + UUID.randomUUID();

        // --- Stage 1: preflight + resolve + plan + policy gate + commit + run ---
        List<SkillEffect> stage1Effects = new ArrayList<>(
                ResolveContextUseCase.preflight(gw, withGateway && !dryRun));

        // The resolver call now lives inside the program. Halts the
        // program (with a HaltWithExitCode fact) on any failure —
        // preserves InstallCommand's old fail-fast + typed-exit-code
        // shape.
        stage1Effects.add(new SkillEffect.BuildResolveGraphFromSource(source, version));

        stage1Effects.add(new SkillEffect.SnapshotMcpDeps());

        // The "remove first" guard — top-level name comes from ctx after
        // resolve. Halts the program if the user-typed source resolves
        // to a unit already in the store.
        stage1Effects.add(new SkillEffect.RejectIfTopLevelInstalled());

        // OUN-5. BEFORE the two gates, and that order is the whole ticket:
        // the standalone skill-manager and skt's contained copy are exactly
        // the collision the gate below refuses, so an old-shape home cannot
        // take the upgrade that fixes it unless the retirement happens first,
        // in this same operation. It retires only what UnitSupersession.TABLE
        // names and only when the carrier is what is being installed — every
        // other collision still reaches the gate untouched.
        stage1Effects.add(new SkillEffect.RetireSupersededUnits());

        // And the same verdict for a claimant the inventory could not see
        // before OUN-1: a plugin whose CONTAINED skill name is already taken.
        // One name, one copy — no flag, because two copies of one name is an
        // ambiguity to be resolved by the operator, not confirmed by them.
        stage1Effects.add(new SkillEffect.RejectContainedNameCollision());

        // Plan-build at exec time so handlers see fresh state.
        boolean planGatewayEffects = withGateway || dryRun;
        stage1Effects.add(new SkillEffect.BuildInstallPlan(forceScripts, planGatewayEffects));

        // Policy gate runs INSIDE the program now — replaces
        // InstallCommand.checkPolicyGate. Halts with HaltWithExitCode
        // 5 (--yes blocked / no TTY) or 6 (user said no) on a gated
        // category.
        if (!dryRun) {
            stage1Effects.add(new SkillEffect.CheckInstallPolicyGate(yes));
        }

        if (!dryRun) {
            stage1Effects.add(new SkillEffect.CommitUnitsToStore());
            stage1Effects.add(SkillEffect.ValidateMarkdownImports.resolvedGraph());
            stage1Effects.add(new SkillEffect.RecordAuditPlan("install"));
            stage1Effects.add(new SkillEffect.RecordSourceProvenance());
            stage1Effects.add(new SkillEffect.PrintInstalledSummary());
        }

        stage1Effects.add(new SkillEffect.RunInstallPlan(gw));

        Program<?> stage1 = new Program<>(operationId + "-stage1", stage1Effects, receipts -> null)
                .withFinally(new SkillEffect.CleanupResolvedGraph());

        // --- Stage 2: tail effects built from ctx.resolvedGraph() ---
        java.util.function.Function<EffectContext, Program<?>> stage2Builder = ctx -> {
            ResolvedGraph graph = ctx.resolvedGraph().orElse(new ResolvedGraph());
            List<dev.skillmanager.model.AgentUnit> tailUnits = graph.units();
            List<SkillEffect> stage2Effects = new ArrayList<>();
            // --bind-default (the install-time default) projects every
            // unit into the configured agent's dirs and records a
            // DEFAULT_AGENT Binding in the ledger. --no-bind-default
            // skips both, leaving the install store-only.
            if (bindDefault && planGatewayEffects) {
                stage2Effects.add(new SkillEffect.SyncAgents(tailUnits, gw));
            }
            if (bindDefault) {
                if (!dryRun) {
                    stage2Effects.add(SkillEffect.RefreshHarnessPlugins.reinstallAll(pluginNames(tailUnits)));
                }
            }
            if (planGatewayEffects) {
                stage2Effects.add(new SkillEffect.UnregisterMcpOrphans(gw));
            }
            if (!dryRun) {
                stage2Effects.add(buildLockUpdate(store, graph));
            }
            return new Program<>(operationId + "-stage2", stage2Effects, receipts -> null);
        };

        return new StagedProgram<>(operationId, stage1, stage2Builder, InstallUseCase::decode);
    }

    /**
     * Publish a PRE-RESOLVED graph: the same commit / plan / policy-gate /
     * post-update shape as {@link #buildProgram}, minus the resolve (the
     * caller already staged the closure) and minus the per-unit
     * post-commit markdown-import validation.
     *
     * <h2>Why validation is the caller's job here</h2>
     *
     * <p>This exists for {@code project resolve} (issue #168): it stages the
     * COMPLETE declared closure with one
     * {@link dev.skillmanager.resolve.Resolver#resolveAll} call, validates
     * cross-unit markdown imports ONCE against that candidate closure via
     * {@link dev.skillmanager.validation.MarkdownImportValidator}, and only
     * then runs this program. Re-validating per-unit after commit is exactly
     * the defect being removed — with mutually importing units it reports the
     * not-yet-committed half as missing and turns every clean resolve into
     * one-unit-per-invocation. The direct {@code install} contract
     * (commit, then validate, exit
     * {@link dev.skillmanager.validation.MarkdownImportValidator#EXIT_CODE}
     * on an undeclared missing import) lives in {@link #buildProgram} and is
     * untouched.
     *
     * <p>All commits ride ONE program, so one journal: a failed effect walks
     * back every unit this publish committed, not just the failing one —
     * the no-partial-state guarantee reuses the executor's compensation
     * machinery instead of a resolver-local transaction layer.
     *
     * <p>{@code CleanupResolvedGraph} runs {@code alwaysAfter}, so the staged
     * temp dirs are removed once the program has run, whatever the outcome;
     * the caller only cleans up when it fails BEFORE running the program.
     */
    public static StagedProgram<Report> buildProgramForStagedGraph(SkillStore store,
                                                                   GatewayConfig gw,
                                                                   ResolvedGraph graph,
                                                                   boolean yes,
                                                                   boolean withGateway,
                                                                   boolean bindDefault) {
        String operationId = "install-staged-" + UUID.randomUUID();

        List<SkillEffect> stage1Effects = new ArrayList<>(
                ResolveContextUseCase.preflight(gw, withGateway));
        stage1Effects.add(new SkillEffect.SnapshotMcpDeps());
        stage1Effects.add(new SkillEffect.BuildInstallPlan(graph, false, List.of(), withGateway));
        stage1Effects.add(new SkillEffect.CheckInstallPolicyGate(yes));
        stage1Effects.add(new SkillEffect.CommitUnitsToStore(graph));
        stage1Effects.add(new SkillEffect.RecordAuditPlan("install"));
        stage1Effects.add(new SkillEffect.RecordSourceProvenance(graph));
        stage1Effects.add(new SkillEffect.PrintInstalledSummary(graph));
        stage1Effects.add(new SkillEffect.RunInstallPlan(gw));

        Program<?> stage1 = new Program<>(operationId + "-stage1", stage1Effects, receipts -> null)
                .withFinally(new SkillEffect.CleanupResolvedGraph(graph));

        java.util.function.Function<EffectContext, Program<?>> stage2Builder = ctx -> {
            List<dev.skillmanager.model.AgentUnit> tailUnits = graph.units();
            List<SkillEffect> stage2Effects = new ArrayList<>();
            if (bindDefault && withGateway) {
                stage2Effects.add(new SkillEffect.SyncAgents(tailUnits, gw));
            }
            if (bindDefault) {
                stage2Effects.add(SkillEffect.RefreshHarnessPlugins.reinstallAll(pluginNames(tailUnits)));
            }
            if (withGateway) {
                stage2Effects.add(new SkillEffect.UnregisterMcpOrphans(gw));
            }
            stage2Effects.add(buildLockUpdate(store, graph));
            return new Program<>(operationId + "-stage2", stage2Effects, receipts -> null);
        };

        return new StagedProgram<>(operationId, stage1, stage2Builder, InstallUseCase::decode);
    }

    /**
     * The install program for units that are ALREADY IN PLACE and already
     * recorded: the members of a mono-repo, which live inside the repository's
     * one checkout (MRC-10, #473).
     *
     * <p>{@link #buildProgramForStagedGraph} minus the two effects that would
     * be wrong here. {@code CommitUnitsToStore} copies a staged tree over the
     * unit directory, and the executor first moves the directory it is about
     * to overwrite aside; a member's unit directory is its path inside the
     * checkout, so either would take a directory out of the repository.
     * {@code RecordSourceProvenance} reads a unit directory's own git state,
     * and a member has none: its record is stated from the repository.
     *
     * <p>What is left is everything a member shares with any other unit: the
     * dependency plan and its policy gate, the tool, CLI and MCP installs, the
     * agent projections, the plugin marketplace and the lock.
     *
     * @param graph the members as resolved units, each with a null staged
     *              directory and a unit whose {@code sourcePath} is its
     *              directory in the checkout
     */
    public static StagedProgram<Report> buildProgramForPlacedUnits(SkillStore store,
                                                                   GatewayConfig gw,
                                                                   ResolvedGraph graph,
                                                                   boolean yes,
                                                                   boolean withGateway,
                                                                   boolean bindDefault,
                                                                   boolean forceScripts) {
        String operationId = "install-placed-" + UUID.randomUUID();

        List<SkillEffect> stage1Effects = new ArrayList<>(
                ResolveContextUseCase.preflight(gw, withGateway));
        stage1Effects.add(new SkillEffect.SnapshotMcpDeps());
        stage1Effects.add(new SkillEffect.BuildInstallPlan(graph, forceScripts, List.of(), withGateway));
        stage1Effects.add(new SkillEffect.CheckInstallPolicyGate(yes));
        stage1Effects.add(new SkillEffect.RecordAuditPlan("install"));
        stage1Effects.add(new SkillEffect.PrintInstalledSummary(graph));
        stage1Effects.add(new SkillEffect.RunInstallPlan(gw));

        Program<?> stage1 = new Program<>(operationId + "-stage1", stage1Effects, receipts -> null);

        java.util.function.Function<EffectContext, Program<?>> stage2Builder = ctx -> {
            List<dev.skillmanager.model.AgentUnit> tailUnits = graph.units();
            List<SkillEffect> stage2Effects = new ArrayList<>();
            if (bindDefault) {
                // MRC-21 (#504), MAN-4. The members of a mono-repo are placed
                // units: nothing else projects them. With no gateway
                // (`project resolve --skip-gateway`) the projection used to be
                // skipped with the gateway's agent-config write, so the
                // repository was recorded and its members reached no agent
                // until a later `sync`. A null gateway projects and writes no
                // MCP entry.
                stage2Effects.add(new SkillEffect.SyncAgents(tailUnits, withGateway ? gw : null));
            }
            if (bindDefault) {
                stage2Effects.add(SkillEffect.RefreshHarnessPlugins.reinstallAll(pluginNames(tailUnits)));
            }
            if (withGateway) {
                stage2Effects.add(new SkillEffect.UnregisterMcpOrphans(gw));
            }
            stage2Effects.add(buildLockUpdate(store, graph));
            return new Program<>(operationId + "-stage2", stage2Effects, receipts -> null);
        };

        return new StagedProgram<>(operationId, stage1, stage2Builder, InstallUseCase::decode);
    }

    /**
     * Compute the post-install lock by upserting one {@link dev.skillmanager.lock.LockedUnit}
     * per resolved unit on top of the current lock. The resolved-sha
     * comes from the resolver's {@code Resolved} record; for non-git
     * sources it's null, which is fine — the lock just records what we
     * know about provenance.
     */
    private static SkillEffect.UpdateUnitsLock buildLockUpdate(SkillStore store, ResolvedGraph graph) {
        java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
        try {
            dev.skillmanager.lock.UnitsLock current = dev.skillmanager.lock.UnitsLockReader.read(lockPath);
            dev.skillmanager.lock.UnitsLock target = current;
            for (var r : graph.resolved()) {
                dev.skillmanager.source.InstalledUnit.InstallSource src = mapSourceKind(r.sourceKind());
                target = target.withUnit(new dev.skillmanager.lock.LockedUnit(
                        r.name(),
                        r.unit().kind(),
                        r.version(),
                        src,
                        null,
                        null,
                        r.sha256()
                ));
            }
            return new SkillEffect.UpdateUnitsLock(target, lockPath);
        } catch (IOException io) {
            // No graceful no-op effect — emit a "no diff" update so the
            // program shape stays consistent. Worst case: lock isn't
            // refreshed; next install/sync retries.
            return new SkillEffect.UpdateUnitsLock(
                    dev.skillmanager.lock.UnitsLock.empty(), lockPath);
        }
    }

    /**
     * Filter the resolved-graph unit list down to plugin names — what
     * {@link SkillEffect.RefreshHarnessPlugins} drives through the
     * harness CLIs. Skills aren't harness-CLI-managed and pass through
     * the existing per-agent symlink path in {@code SyncAgents}.
     */
    private static List<String> pluginNames(List<dev.skillmanager.model.AgentUnit> units) {
        List<String> out = new ArrayList<>();
        for (var u : units) {
            if (u.kind() == dev.skillmanager.model.UnitKind.PLUGIN) out.add(u.name());
        }
        return out;
    }

    private static dev.skillmanager.source.InstalledUnit.InstallSource mapSourceKind(
            ResolvedGraph.SourceKind k) {
        return switch (k) {
            case GIT -> dev.skillmanager.source.InstalledUnit.InstallSource.GIT;
            case LOCAL -> dev.skillmanager.source.InstalledUnit.InstallSource.LOCAL_FILE;
        };
    }

    private static Report decode(List<EffectReceipt> receipts) {
        int errorCount = 0;
        int exitCode = 0;
        List<String> committed = new ArrayList<>();
        Map<McpWriter.ConfigChange, List<String>> agentChanges = new LinkedHashMap<>();
        List<String> orphans = new ArrayList<>();
        int importViolations = 0;
        List<String> failures = new ArrayList<>();
        java.util.LinkedHashSet<String> cliRefusals = new java.util.LinkedHashSet<>();
        for (EffectReceipt r : receipts) {
            if (r.status() == EffectStatus.FAILED || r.status() == EffectStatus.PARTIAL) {
                errorCount++;
                failures.add(describeFailure(r));
            }
            boolean commitFailed = r.status() == EffectStatus.FAILED
                    && r.effect() instanceof SkillEffect.CommitUnitsToStore;
            for (ContextFact f : r.facts()) {
                switch (f) {
                    case ContextFact.SkillCommitted c -> {
                        if (!commitFailed) committed.add(c.name());
                    }
                    case ContextFact.AgentMcpConfigChanged c -> agentChanges
                            .computeIfAbsent(c.change(), k -> new ArrayList<>())
                            .add(c.agentId() + " (" + c.configPath() + ")");
                    case ContextFact.OrphanUnregistered o -> orphans.add(o.serverId());
                    case ContextFact.MarkdownImportViolation ignored -> importViolations++;
                    case ContextFact.CliRefused c -> cliRefusals.add(c.message());
                    case ContextFact.HaltWithExitCode h -> {
                        // The first non-zero exit code wins — typed
                        // halts (resolve failure, policy gate) take
                        // priority over the default "nothing committed"
                        // exit 4.
                        if (exitCode == 0) exitCode = h.code();
                    }
                    default -> {}
                }
            }
        }
        return new Report(errorCount, exitCode, committed, agentChanges, orphans,
                importViolations, failures, new ArrayList<>(cliRefusals));
    }

    /** {@code <Effect>: <message>} — or the status alone when the receipt carried none. */
    static String describeFailure(EffectReceipt r) {
        String effect = r.effect() == null ? "?" : r.effect().getClass().getSimpleName();
        String msg = r.errorMessage();
        return effect + ": " + (msg == null || msg.isBlank()
                ? r.status().name().toLowerCase(java.util.Locale.ROOT) + " (no message)"
                : msg);
    }
}
