package dev.skillmanager.effects;

import dev.skillmanager.agent.Agent;
import dev.skillmanager.artifacts.ArtifactIndex;
import dev.skillmanager.artifacts.ArtifactLedger;
import dev.skillmanager.artifacts.ArtifactPrune;
import dev.skillmanager.bindings.Binding;
import dev.skillmanager.bindings.BindingStore;
import dev.skillmanager.bindings.ConflictPolicy;
import dev.skillmanager.bindings.Projection;
import dev.skillmanager.bindings.ProjectionKind;
import dev.skillmanager.bindings.ProjectionLedger;
import dev.skillmanager.lock.CliDependencyCleaner;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.mcp.GatewayClient;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.mcp.InstallResult;
import dev.skillmanager.mcp.McpWriter;
import dev.skillmanager.model.McpDependency;
import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.Skill;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.plan.InstallPlan;
import dev.skillmanager.plan.PlanBuilder;
import dev.skillmanager.pm.PackageManagerRuntime;
import dev.skillmanager.policy.Policy;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.lifecycle.UnitSupersession;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.sync.SkillSync;
import dev.skillmanager.tools.ToolDependency;
import dev.skillmanager.tools.ToolInstallRecorder;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Stream;
import java.util.Map;

/**
 * Routes effects to real services. Each handler emits a typed
 * {@link ContextFact} list on its receipt — no stringly-typed maps. The
 * {@link EffectContext} threads source-record reads/writes through the
 * program so error mutations invalidate the cache exactly once per write.
 */
public final class LiveInterpreter implements ProgramInterpreter {

    private final SkillStore store;
    private final GatewayConfig gateway;
    private final boolean json;

    public LiveInterpreter(SkillStore store) { this(store, null); }

    public LiveInterpreter(SkillStore store, GatewayConfig gateway) {
        this(store, gateway, false);
    }

    public LiveInterpreter(SkillStore store, GatewayConfig gateway, boolean json) {
        this.store = store;
        this.gateway = gateway;
        this.json = json;
    }

    @Override
    public <R> R run(Program<R> program) {
        ConsoleProgramRenderer renderer = new ConsoleProgramRenderer(store, gateway, json);
        EffectContext ctx = new EffectContext(store, gateway, renderer);
        R result = runWithContext(program, ctx);
        renderer.onComplete();
        return result;
    }

    @Override
    public <R> R runStaged(StagedProgram<R> staged) {
        ConsoleProgramRenderer renderer = new ConsoleProgramRenderer(store, gateway, json);
        EffectContext ctx = new EffectContext(store, gateway, renderer);
        List<EffectReceipt> all = new ArrayList<>();
        List<EffectReceipt> s1 = runEffects(staged.stage1(), ctx);
        all.addAll(s1);
        // Halt is meant to terminate the WHOLE multi-stage program — not
        // just the stage that raised it. If any stage-1 receipt signals
        // {@link Continuation#HALT} (resolve-failed, policy gate
        // rejected, "remove first" precondition fired) running stage 2
        // on top of the half-built state would let the post-update tail
        // fire on nothing.
        boolean halted = s1.stream().anyMatch(r -> r.continuation() == Continuation.HALT);
        if (!halted) {
            Program<?> stage2 = staged.stage2().apply(ctx);
            all.addAll(runEffects(stage2, ctx));
        }
        renderer.onComplete();
        return staged.decoder().decode(all);
    }

    /**
     * Run a (sub-)program against an existing {@link EffectContext} —
     * source-record cache stays warm, error writes from the parent
     * program are visible, and any error writes by the sub-program are
     * visible to subsequent effects in the parent. The renderer is
     * shared with the parent so accumulated state survives the
     * boundary; only the top-level {@link #run} calls
     * {@link ProgramRenderer#onComplete}.
     */
    public <R> R runWithContext(Program<R> program, EffectContext ctx) {
        return program.decoder().decode(runEffects(program, ctx));
    }

    /**
     * Run one effect against {@code ctx}, with the same exception-to-receipt
     * trapping the main loop applies. Used by {@link Executor} so it can
     * interleave compensation tracking between effects without rebuilding
     * the dispatch machinery.
     */
    public EffectReceipt runOne(SkillEffect effect, EffectContext ctx) {
        EffectReceipt r;
        try {
            r = execute(effect, ctx);
        } catch (Exception ex) {
            r = EffectReceipt.failed(effect, ex.getMessage());
        }
        ctx.renderer().onReceipt(r);
        return r;
    }

    /**
     * Drive a program's main effects + alwaysAfter cleanup against the
     * supplied context, returning the flat receipt list. Decoder
     * application is left to the caller so {@link #runStaged} can
     * concatenate two stages' receipts before decoding once.
     */
    private List<EffectReceipt> runEffects(Program<?> program, EffectContext ctx) {
        ProgramRenderer renderer = ctx.renderer();
        List<EffectReceipt> receipts = new ArrayList<>();
        boolean halted = false;
        for (SkillEffect effect : program.effects()) {
            if (halted) {
                EffectReceipt r = EffectReceipt.skipped(effect, "halted");
                receipts.add(r);
                renderer.onReceipt(r);
                continue;
            }
            EffectReceipt r;
            try {
                r = execute(effect, ctx);
            } catch (Exception ex) {
                r = EffectReceipt.failed(effect, ex.getMessage());
            }
            receipts.add(r);
            renderer.onReceipt(r);
            // Halt decision is now exclusively the receipt's continuation.
            // Status FAILED no longer implicitly halts — each effect's
            // continuationOnFail() opts in via its receipt's HALT
            // continuation if downstream effects can't tolerate the
            // failure.
            if (r.continuation() == Continuation.HALT) halted = true;
        }
        // alwaysAfter runs unconditionally — for cleanup that must happen
        // even when the main effect chain halted (e.g. CleanupResolvedGraph).
        for (SkillEffect effect : program.alwaysAfter()) {
            EffectReceipt r;
            try {
                r = execute(effect, ctx);
            } catch (Exception ex) {
                r = EffectReceipt.failed(effect, ex.getMessage());
            }
            receipts.add(r);
            renderer.onReceipt(r);
        }
        return receipts;
    }

    private EffectReceipt execute(SkillEffect effect, EffectContext ctx) throws IOException {
        return switch (effect) {
            case SkillEffect.EnsureGateway e -> ensureGateway(e);
            case SkillEffect.StopGateway e -> stopGateway(e);
            case SkillEffect.ConfigureGateway e -> configureGateway(e, ctx);
            case SkillEffect.SetupPackageManagerRuntime e -> setupPmRuntime(e);
            case SkillEffect.InstallPackageManager e -> installPackageManager(e);
            case SkillEffect.SnapshotMcpDeps e -> snapshotMcpDeps(e, ctx);
            case SkillEffect.RejectIfAlreadyInstalled e -> rejectIfInstalled(e, ctx);
            case SkillEffect.RejectIfTopLevelInstalled e -> rejectIfTopLevelInstalled(e, ctx);
            case SkillEffect.RejectContainedNameCollision e -> rejectContainedNameCollision(e, ctx);
            case SkillEffect.RetireSupersededUnits e -> retireSupersededUnits(e, ctx);
            case SkillEffect.CheckInstallPolicyGate e -> checkInstallPolicyGate(e, ctx);
            case SkillEffect.BuildResolveGraphFromSource e -> ResolveGraphHandlers.buildFromSource(e, ctx);
            case SkillEffect.BuildResolveGraphFromBundledSkills e -> ResolveGraphHandlers.buildFromBundledSkills(e, ctx);
            case SkillEffect.BuildResolveGraphFromUnmetReferences e -> ResolveGraphHandlers.buildFromUnmetReferences(e, ctx);
            case SkillEffect.ReportUnitReadProblems e -> reportUnitReadProblems(e, ctx);
            case SkillEffect.ValidateMarkdownImports e -> validateMarkdownImports(e, ctx);
            case SkillEffect.BuildInstallPlan e -> buildInstallPlan(e, ctx);
            case SkillEffect.RunInstallPlan e -> runInstallPlan(e, ctx);
            case SkillEffect.CleanupResolvedGraph e -> cleanupGraph(e, ctx);
            case SkillEffect.PrintInstalledSummary e -> printInstalledSummary(e, ctx);
            case SkillEffect.SyncFromLocalDir e -> syncFromLocalDir(e, ctx);
            case SkillEffect.CommitUnitsToStore e -> commitUnits(e, ctx);
            case SkillEffect.RecordAuditPlan e -> recordAudit(e, ctx);
            case SkillEffect.RecordSourceProvenance e -> recordProvenance(e, ctx);
            case SkillEffect.OnboardUnit e -> onboardUnit(e, ctx);
            case SkillEffect.EnsureTool e -> ensureTool(e);
            case SkillEffect.RunCliInstall e -> runCliInstall(e, ctx);
            case SkillEffect.RegisterMcpServer e -> registerMcpServer(e, ctx);
            case SkillEffect.UnregisterMcpOrphan e -> unregisterOrphan(e, ctx);
            case SkillEffect.UnregisterMcpOrphans e -> unregisterOrphans(e, ctx);
            case SkillEffect.SyncAgents e -> syncAgents(e, ctx);
            case SkillEffect.RefreshHarnessPlugins e -> refreshHarnessPlugins(e, ctx);
            case SkillEffect.SyncGit e -> SyncGitHandler.run(e, ctx);
            case SkillEffect.RemoveUnitFromStore e -> removeFromStore(e, ctx);
            case SkillEffect.PruneCliIfOrphan e -> pruneCliIfOrphan(e, ctx);
            case SkillEffect.RecordArtifactLedger e -> recordArtifactLedger(e, ctx);
            case SkillEffect.PruneOrphanArtifacts e -> pruneOrphanArtifacts(e, ctx);
            case SkillEffect.UnlinkAgentUnit e -> unlinkAgentUnit(e);
            case SkillEffect.UnlinkAgentMcpEntry e -> unlinkAgentMcpEntry(e);
            case SkillEffect.ScaffoldSkill e -> scaffoldSkill(e);
            case SkillEffect.ScaffoldPlugin e -> scaffoldPlugin(e);
            case SkillEffect.InitializePolicy e -> initializePolicy(e, ctx);
            case SkillEffect.LoadOutstandingErrors e -> loadOutstandingErrors(e, ctx);
            case SkillEffect.AddUnitError e -> addError(e, ctx);
            case SkillEffect.ClearUnitError e -> clearError(e, ctx);
            case SkillEffect.ValidateAndClearError e -> validateAndClear(e, ctx);
            case SkillEffect.InstallTools e -> installTools(e);
            case SkillEffect.InstallCli e -> installCli(e);
            case SkillEffect.RegisterMcp e -> registerMcp(e, ctx);
            case SkillEffect.UpdateUnitsLock e -> updateUnitsLock(e);
            case SkillEffect.SyncClaimingProjects e -> syncClaimingProjects(e, ctx);
            case SkillEffect.CreateBinding e -> createBinding(e, ctx);
            case SkillEffect.RemoveBinding e -> removeBinding(e, ctx);
            case SkillEffect.MaterializeProjection e -> materializeProjection(e);
            case SkillEffect.UnmaterializeProjection e -> unmaterializeProjection(e);
            case SkillEffect.SyncDocRepo e -> syncDocRepo(e, ctx);
            case SkillEffect.SyncHarness e -> syncHarness(e, ctx);
            case SkillEffect.RunWta e -> dev.skillmanager.wta.WtaEffects.run(e, ctx);
            case SkillEffect.CheckBuildPolicyGate e -> checkBuildPolicyGate(e, ctx);
            case SkillEffect.RebuildCliArtifact e -> rebuildCliArtifact(e);
        };
    }

    private EffectReceipt reportUnitReadProblems(SkillEffect.ReportUnitReadProblems e, EffectContext ctx) {
        List<ContextFact> facts = ctx.unitReadProblemFacts(e.problems());
        if (facts.isEmpty()) return EffectReceipt.ok(e);
        return EffectReceipt.ok(e, facts);
    }

    private EffectReceipt updateUnitsLock(SkillEffect.UpdateUnitsLock e) {
        try {
            dev.skillmanager.lock.UnitsLockWriter.atomicWrite(e.target(), e.path());
            return EffectReceipt.ok(e, new ContextFact.UnitsLockUpdated(
                    e.path().toString(), e.target().units().size()));
        } catch (IOException io) {
            return EffectReceipt.failed(e, "could not write " + e.path() + ": " + io.getMessage());
        }
    }

    private EffectReceipt syncClaimingProjects(SkillEffect.SyncClaimingProjects e, EffectContext ctx) {
        List<String> unitNames = e.unitNames();
        if (unitNames.isEmpty()) return EffectReceipt.skipped(e, "no synced units");

        dev.skillmanager.project.SkillProjectLockStore locks =
                new dev.skillmanager.project.SkillProjectLockStore(ctx.store());
        Map<String, LinkedHashSet<String>> projectClaimers = new LinkedHashMap<>();
        Map<String, List<String>> unitFailures = new LinkedHashMap<>();
        LinkedHashSet<String> unitsToClear = new LinkedHashSet<>(unitNames);
        List<ContextFact> facts = new ArrayList<>();
        for (String unitName : unitNames) {
            try {
                for (String projectName : locks.projectsClaiming(unitName)) {
                    projectClaimers.computeIfAbsent(projectName, ignored -> new LinkedHashSet<>()).add(unitName);
                }
            } catch (IOException io) {
                String message = "could not discover claiming projects: " + io.getMessage();
                addUnitProjectSyncFailure(unitFailures, unitName, message);
                facts.add(new ContextFact.ProjectSyncFailed("<lookup>", message));
            }
        }
        if (projectClaimers.isEmpty() && unitFailures.isEmpty()) {
            clearProjectSyncErrors(ctx, unitNames);
            return EffectReceipt.skipped(e, "no claiming projects");
        }

        dev.skillmanager.project.SkillProjectRegistry registry =
                new dev.skillmanager.project.SkillProjectRegistry(ctx.store());
        List<String> failures = new ArrayList<>();
        // The LAST gate, not the first: every iteration measures the same home,
        // and the last one measured it after every project had finished moving
        // bytes in it. Reporting the first would name a state that no longer
        // exists by the time the command returns.
        dev.skillmanager.store.DriftGate lastGate = null;
        for (String projectName : projectClaimers.keySet()) {
            try {
                dev.skillmanager.project.SkillProjectLock lock =
                        locks.read(projectName).orElse(null);
                LinkedHashSet<String> refreshedClaimers = projectLockUnitNames(lock);
                // #394: judged against the REPOSITORY's manifest, never the
                // registry's cached copy under projects/<name>/. The reconcile
                // below prunes undeclared units from the child home, and a
                // copy that silently aged deleted a plugin the repository
                // declared. An unreadable manifest throws
                // ProjectManifestUnreadableException, handled below as a skip.
                dev.skillmanager.model.SkillProject project = registry.loadCurrent(projectName)
                        .orElseThrow(() -> new IOException(
                                "project is not registered"));
                if (lock != null && lock.profile() != null && !lock.profile().isBlank()) {
                    project = project.withProfile(lock.profile());
                }
                if (!projectName.equals(project.registryName())) {
                    throw new dev.skillmanager.project.ProjectManifestUnreadableException(
                            projectName,
                            project.manifestPath(),
                            "the repository's manifest now names project '" + project.registryName()
                                    + "', not the registered '" + projectName + "'");
                }
                dev.skillmanager.project.ProjectSyncUseCase.Result result =
                        new dev.skillmanager.project.ProjectSyncUseCase(ctx.store(), e.gateway())
                                .sync(project, new dev.skillmanager.project.ProjectDependencyResolver.Options(
                                                true, e.withGateway()).withoutPinReconcile(),
                                        // QUIETLY: the drift this measures is
                                        // THIS home's, not the project's, so
                                        // reporting it here prints the same
                                        // block once per project. Emitted once,
                                        // as a fact, after the loop.
                                        dev.skillmanager.project.ProjectSyncUseCase.Options.reconcileQuietly());
                if (result.drift() != null) lastGate = result.drift();
                refreshedClaimers.addAll(projectLockUnitNames(result.resolved().lock()));
                unitsToClear.addAll(refreshedClaimers);
                facts.add(new ContextFact.ProjectSynced(
                        result.resolved().registration().name(),
                        project.activeProfile(),
                        result.bindingsRemoved(),
                        result.resolved().lock().resolvedUnits().size()));
            } catch (dev.skillmanager.project.ProjectVendoredDurabilityException durability) {
                // DEF-103. THE BLAST RADIUS, not the check.
                //
                // This handler is documented on SyncClaimingProjects as a
                // "best-effort project child-home refresh", and it is: the
                // operator asked to sync a UNIT at THIS home, and refreshing
                // the child homes of projects that happen to claim that unit is
                // a courtesy performed afterwards. A durability finding about
                // one of those projects' own [[vendored]] declarations is not
                // attributable to the unit whose bytes just moved — it was true
                // before the sync and it will be true after — so recording
                // PROJECT_SYNC_FAILED on the unit and failing the sync makes
                // the promotion direction the owner asked to enforce
                // (project home -> root home) unusable for every unit that any
                // broken project claims. Measured: six projects registered at
                // the root home, ONE non-durable, and 4 of 4 unit syncs
                // refused.
                //
                // NOT WEAKENED, and this is the part a reviewer should check:
                // `project resolve` and `project sync` -- the two commands
                // whose subject IS this project -- still refuse on exactly this
                // condition with exactly this message, because
                // ProjectDependencyResolver.checkVendored still throws before
                // materializing a single binding. What changes is only who is
                // allowed to be failed by it. The project is named here, with
                // the count and the repair command, so nothing is swallowed;
                // what it does not do is stamp an error on a unit that is fine.
                // Rendered by ConsoleProgramRenderer from the fact, not printed
                // twice from here: the import-violation branch above sets that
                // precedent, and a handler that logs AND emits produces the
                // same sentence on two lines of one run.
                String message = durability.advisory();
                facts.add(new ContextFact.ProjectSyncSkippedNonDurable(
                        projectName, durability.fatalCount(), message));
            } catch (dev.skillmanager.project.ProjectManifestUnreadableException unreadable) {
                // #394, "cannot tell" leaves it in place. Same blast-radius
                // reasoning as DEF-103 above: the unit whose bytes moved is
                // fine, and a project whose checkout moved or was deleted must
                // not fail every unit sync it happens to claim. Named, with
                // the repair, never swallowed -- and never reconciled against
                // the cached snapshot instead.
                facts.add(new ContextFact.ProjectSyncSkippedManifestUnreadable(
                        projectName, String.valueOf(unreadable.manifest()), unreadable.getMessage()));
            } catch (dev.skillmanager.project.ProjectImportViolationException imports) {
                // M7 of #229's review: the THIRD caller of ProjectSyncUseCase.sync,
                // and the one no CLI is standing in front of. The generic branch
                // below would record this as "project sync failed: <text>",
                // indistinguishable from an install failure — and this ticket
                // closes #187, whose subject is exactly that loss of type.
                //
                // There is no exit code to give here: this is an effect handler
                // emitting facts, not a command. What it owes is the CONDITION,
                // named, with the same per-violation attribution
                // `project resolve` and `project sync` print — so a reader of
                // the fact stream can tell "your markdown names a unit that is
                // not there" from "the install broke", which is the whole
                // distinction the typed exception exists to carry.
                String message = projectName + ": closure import violations ("
                        + imports.violations().size() + ") — nothing was installed; "
                        + "declare the missing unit in skill-project.toml or fix the import:\n"
                        + dev.skillmanager.validation.MarkdownImportValidator
                                .format(imports.violations());
                failures.add(message);
                for (String unitName : projectClaimers.getOrDefault(projectName, new LinkedHashSet<>())) {
                    addUnitProjectSyncFailure(unitFailures, unitName, message);
                }
                facts.add(new ContextFact.ProjectSyncFailed(projectName, message));
            } catch (Exception ex) {
                String message = projectName + ": " + ex.getMessage();
                failures.add(message);
                for (String unitName : projectClaimers.getOrDefault(projectName, new LinkedHashSet<>())) {
                    addUnitProjectSyncFailure(unitFailures, unitName, message);
                }
                facts.add(new ContextFact.ProjectSyncFailed(projectName, ex.getMessage()));
            }
        }

        // ONE report for the home, after every project has finished moving
        // bytes in it. See ContextFact.HomeDriftPending for what this replaces.
        if (lastGate != null) {
            dev.skillmanager.store.HomeDescriptor.CliSpelling spelling =
                    dev.skillmanager.store.HomeDescriptor.cliSpelling(ctx.store().root());
            int files = lastGate.report().units().stream()
                    .mapToInt(dev.skillmanager.store.DriftReport.UnitDrift::fileCount).sum();
            facts.add(new ContextFact.HomeDriftPending(
                    ctx.store().root().toString(),
                    lastGate.report().units().size(),
                    files,
                    spelling.binary() + " home drift --ack " + spelling.homeArg(),
                    lastGate.report().render()));
        }

        unitsToClear.addAll(unitFailures.keySet());
        applyProjectSyncErrorState(ctx, unitsToClear, unitFailures);
        if (unitFailures.isEmpty()) {
            return EffectReceipt.ok(e, facts);
        }
        String summary = failures.isEmpty()
                ? unitFailures.values().stream()
                        .flatMap(List::stream)
                        .findFirst()
                        .orElse("project sync failed")
                : failures.size() + " project sync(s) failed";
        return EffectReceipt.partial(e, facts, summary);
    }

    private static void addUnitProjectSyncFailure(
            Map<String, List<String>> failures,
            String unitName,
            String message
    ) {
        failures.computeIfAbsent(unitName, ignored -> new ArrayList<>()).add(message);
    }

    private static LinkedHashSet<String> projectLockUnitNames(dev.skillmanager.project.SkillProjectLock lock) {
        LinkedHashSet<String> unitNames = new LinkedHashSet<>();
        if (lock == null) return unitNames;
        for (dev.skillmanager.project.SkillProjectLock.ResolvedUnit unit : lock.resolvedUnits()) {
            unitNames.add(unit.name());
        }
        return unitNames;
    }

    private static void applyProjectSyncErrorState(
            EffectContext ctx,
            Collection<String> unitNames,
            Map<String, List<String>> unitFailures
    ) {
        for (String unitName : unitNames) {
            List<String> messages = unitFailures.get(unitName);
            if (messages == null || messages.isEmpty()) {
                clearProjectSyncError(ctx, unitName);
            } else {
                recordProjectSyncError(ctx, unitName, String.join("; ", messages));
            }
        }
    }

    private static void recordProjectSyncError(
            EffectContext ctx,
            String unitName,
            String message
    ) {
        try {
            ctx.addError(unitName, InstalledUnit.ErrorKind.PROJECT_SYNC_FAILED, message);
        } catch (IOException io) {
            Log.warn("could not record project sync error for %s: %s", unitName, io.getMessage());
        }
    }

    private static void clearProjectSyncErrors(EffectContext ctx, List<String> unitNames) {
        for (String unitName : unitNames) {
            clearProjectSyncError(ctx, unitName);
        }
    }

    private static void clearProjectSyncError(EffectContext ctx, String unitName) {
        try {
            ctx.clearError(unitName, InstalledUnit.ErrorKind.PROJECT_SYNC_FAILED);
        } catch (IOException io) {
            Log.warn("could not clear project sync error for %s: %s", unitName, io.getMessage());
        }
    }

    private EffectReceipt ensureGateway(SkillEffect.EnsureGateway e) {
        if (e.gateway() == null) return EffectReceipt.skipped(e, "no gateway configured");
        GatewayClient ping = new GatewayClient(e.gateway());
        if (ping.ping()) {
            return EffectReceipt.ok(e, new ContextFact.GatewayAlreadyRunning());
        }
        java.net.URI base = e.gateway().baseUrl();
        String host = base.getHost();
        boolean isLocal = "127.0.0.1".equals(host) || "localhost".equals(host) || "0.0.0.0".equals(host);
        if (!isLocal) {
            return EffectReceipt.partial(e, "remote gateway unreachable",
                    new ContextFact.GatewayUnreachable(host));
        }
        int port = base.getPort() > 0 ? base.getPort() : 51717;
        dev.skillmanager.mcp.GatewayRuntime rt = new dev.skillmanager.mcp.GatewayRuntime(store);
        try {
            if (!rt.isRunning()) {
                rt.ensureVenv();
                rt.start(host, port);
            }
            java.time.Duration wait = e.timeout() == null
                    ? java.time.Duration.ofSeconds(20)
                    : e.timeout();
            if (rt.waitForHealthy(base.toString(), wait)) {
                GatewayConfig.persist(store, base.toString());
                return EffectReceipt.ok(e, new ContextFact.GatewayStarted(host, port));
            }
            return EffectReceipt.failed(e,
                    "gateway did not become healthy within " + wait.toSeconds()
                            + "s; see " + rt.logFile());
        } catch (Exception ex) {
            return EffectReceipt.failed(e, "failed to start gateway: " + ex.getMessage());
        }
    }

    private EffectReceipt commitUnits(SkillEffect.CommitUnitsToStore e, EffectContext ctx) {
        var graph = e.graph() != null
                ? e.graph()
                : ctx.resolvedGraph().orElse(null);
        if (graph == null) {
            return EffectReceipt.skipped(e, "no resolved graph in context");
        }
        // Keep ctx in sync so downstream effects that read from ctx see
        // the same graph the handler is operating on.
        ctx.setResolvedGraph(graph);
        List<ContextFact> facts = new ArrayList<>();
        // Track every (name, kind) tuple we may have touched (deleted-old +
        // about-to-copy) so a mid-copy failure rolls back the partially-
        // written destination too — committed.add was previously gated on
        // copy success, leaving a half-written dir behind on failure.
        // Recording the kind alongside the name means rollback resolves the
        // same dst directory the forward path used (skills/ for SKILL,
        // plugins/ for PLUGIN).
        record Touched(String name, dev.skillmanager.model.UnitKind kind) {}
        List<Touched> touched = new ArrayList<>();
        try {
            for (var r : graph.resolved()) {
                dev.skillmanager.model.UnitKind k = r.unit().kind();
                // MRC-10: a member is never committed. Its directory is its
                // path in the mono-repo's checkout, which this copy would
                // first delete (see InstallUseCase.buildProgramForPlacedUnits).
                if (dev.skillmanager.store.UnitLocator.isMemberName(r.name())) {
                    throw new IOException(r.name() + " is a mono-repo member; it is placed with "
                            + "its repository, not committed as a unit");
                }
                Path dst = ctx.store().unitDir(r.name(), k);
                if (java.nio.file.Files.exists(dst)) {
                    dev.skillmanager.shared.util.Fs.deleteRecursive(dst);
                }
                dev.skillmanager.shared.util.Fs.ensureDir(dst.getParent());
                touched.add(new Touched(r.name(), k));
                Path unitRoot = r.unit().sourcePath();
                dev.skillmanager.shared.util.Fs.copyRecursive(unitRoot, dst);
                facts.add(new ContextFact.SkillCommitted(r.name()));
            }
        } catch (Exception ex) {
            for (Touched t : touched) {
                try {
                    dev.skillmanager.shared.util.Fs.deleteRecursive(ctx.store().unitDir(t.name(), t.kind()));
                    facts.add(new ContextFact.CommitRolledBack(t.name()));
                } catch (Exception cleanupErr) {
                    Log.warn("rollback: could not delete %s — %s", t.name(), cleanupErr.getMessage());
                }
            }
            return EffectReceipt.failed(e, facts, "commit failed: " + ex.getMessage());
        }
        return EffectReceipt.ok(e, facts);
    }

    private EffectReceipt recordAudit(SkillEffect.RecordAuditPlan e, EffectContext ctx) {
        InstallPlan plan = ctx.plan();
        if (plan == null && e.targets().isEmpty()) {
            return EffectReceipt.skipped(e, "no plan in context (BuildInstallPlan didn't run)");
        }
        try {
            dev.skillmanager.plan.AuditLog log = new dev.skillmanager.plan.AuditLog(ctx.store());
            if (plan != null) log.recordPlan(plan, e.verb());
            // Same three-field shape as a plan action, written through the same
            // AuditLog.record, so the file has one format however a line got
            // there. Issue #45.
            for (String target : e.targets()) log.record(e.verb(), "INFO\t" + target);
            return EffectReceipt.ok(e, new ContextFact.AuditRecorded(e.verb()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt recordProvenance(SkillEffect.RecordSourceProvenance e, EffectContext ctx) {
        var graph = e.graph() != null
                ? e.graph()
                : ctx.resolvedGraph().orElse(null);
        if (graph == null) {
            return EffectReceipt.skipped(e, "no resolved graph in context");
        }
        SourceProvenanceRecorder.run(graph, ctx);
        ctx.invalidate();
        return EffectReceipt.ok(e, new ContextFact.ProvenanceRecorded(graph.resolved().size()));
    }

    private EffectReceipt onboardUnit(SkillEffect.OnboardUnit e, EffectContext ctx) throws IOException {
        AgentUnit unit = e.unit();
        if (ctx.source(unit.name()).isPresent()) {
            return EffectReceipt.skipped(e, "installed-record already present");
        }
        Path unitDir = ctx.store().unitDir(unit.name(), unit.kind());
        InstalledUnit.Kind transport;
        String origin = null, hash = null, gitRef = null;
        if (GitOps.isGitRepo(unitDir)) {
            transport = InstalledUnit.Kind.GIT;
            origin = GitOps.originUrl(unitDir);
            hash = GitOps.headHash(unitDir);
            gitRef = GitOps.detectInstallRef(unitDir);
        } else {
            transport = InstalledUnit.Kind.LOCAL_DIR;
        }
        InstalledUnit source = new InstalledUnit(
                unit.name(), unit.version(), transport, InstalledUnit.InstallSource.UNKNOWN,
                origin, hash, gitRef, UnitStore.nowIso(), null,
                unit.kind());
        if (transport == InstalledUnit.Kind.LOCAL_DIR) {
            source = source.withErrorAdded(new InstalledUnit.UnitError(
                    InstalledUnit.ErrorKind.NEEDS_GIT_MIGRATION,
                    "not git-tracked; file/local installs do not sync — reinstall from github: "
                            + "or git+ source, or add a git remote",
                    UnitStore.nowIso()));
        } else if (transport == InstalledUnit.Kind.GIT && (origin == null || origin.isBlank())) {
            source = source.withErrorAdded(new InstalledUnit.UnitError(
                    InstalledUnit.ErrorKind.NO_GIT_REMOTE,
                    "git-tracked but no origin remote configured",
                    UnitStore.nowIso()));
        }
        ctx.writeSource(source);
        return EffectReceipt.ok(e, new ContextFact.SkillOnboarded(unit.name(), transport));
    }

    private EffectReceipt installTools(SkillEffect.InstallTools e) throws IOException {
        List<AgentUnit> units = freshen(e.units());
        InstallPlan plan = buildPlan(units);
        return EffectReceipt.ok(e, new ContextFact.ToolsInstalledFor(
                units.size(), ToolInstallRecorder.run(plan, store)));
    }

    private EffectReceipt installCli(SkillEffect.InstallCli e) throws IOException {
        List<AgentUnit> units = freshen(e.units());
        // BEFORE the plan is built, because the plan's presence gate reads
        // bin/cli: a shim resolving into another home is executable, so
        // CliPresence calls it provisioned and the install pass walks straight
        // past the thing `home verify` refuses. Pruning first is what makes
        // `sync --force-scripts` a repair for it — and for the orphan shim,
        // which nothing declares and nothing could re-install over. What it
        // will not touch is enumerated on CliShimPruner.
        //
        // #402: a sync naming one unit prunes no shim only an out-of-scope
        // unit declares. Nothing later in this pass would re-provision it.
        List<AgentUnit> outOfScope = freshen(e.outOfScopeUnits());
        dev.skillmanager.cli.installer.CliShimPruner.prune(store,
                dev.skillmanager.cli.installer.CliReconcileScope.shimsToKeep(units, outOfScope));
        InstallPlan plan = buildPlan(units, e.forceScripts(), e.forceScriptUnitNames());
        CliInstallRecorder.Result result = CliInstallRecorder.runWithRefusals(plan, store);
        dev.skillmanager.cli.installer.CliReconcileScope.reportUnbuilt(units, outOfScope, store);
        ContextFact tallied = new ContextFact.CliInstalledFor(units.size(), result.tally());
        if (result.refusals().isEmpty()) return EffectReceipt.ok(e, tallied);
        // #428 R5: a refusal is not absorbed into an ok receipt. PARTIAL, not
        // FAILED, because FAILED rolls the whole program back and the other
        // deps in this pass did install; the CliRefused facts are what the use
        // cases count into a non-zero exit, and what --json shows.
        List<ContextFact> facts = new java.util.ArrayList<>();
        facts.add(tallied);
        for (var refused : result.refusals()) facts.add(ContextFact.CliRefused.of(refused));
        return EffectReceipt.partial(e, facts,
                result.refusals().size() + " cli install(s) refused");
    }

    /**
     * Reload skill-kind units from disk so the handler sees manifest
     * changes from a sync's merge step. Plugin-kind units pass through
     * unchanged (kind-aware reload lands in ticket 11).
     *
     * <h2>#342: a unit the store no longer holds is DROPPED</h2>
     *
     * <p>This used to "keep the supplied stale value" for a unit whose
     * directory had vanished, on the stated assumption that it only happens
     * through a rare concurrent uninstall. OUN-5 made it routine and
     * deliberate: {@code RetireSupersededUnits} removes the standalone
     * {@code skill-manager} DURING a sync, and every list in this program was
     * captured before that ran.
     *
     * <p>So the migration retired the unit, unbound all three of its
     * projections — the log says so — and then {@code SyncAgents} projected it
     * again from the stale list, leaving
     * {@code .claude/skills/skill-manager -> <home>/skills/skill-manager}
     * dangling in every agent directory. Measured on a clone of a real
     * pre-epic home; `home verify` called them "declared and not built" and
     * `home repair` found nothing.
     *
     * <p>All four callers act ON each unit — tools, CLI, MCP, projections —
     * so a unit that is not there is wrong for every one of them, and there is
     * nothing to do for it but skip it.
     *
     * <p>Gone and unreadable are kept apart: a unit whose directory is absent
     * is dropped, and one whose directory is present but fails to load keeps
     * the stale value, which is the conservative direction and the case the
     * old comment was really about.
     */
    private List<AgentUnit> freshen(List<AgentUnit> stale) {
        List<AgentUnit> out = new ArrayList<>(stale.size());
        for (AgentUnit u : stale) {
            if (u.name() != null && !store.containsUnit(u.name())) {
                Log.debug("skipping %s — it is not in this store any more", u.name());
                continue;
            }
            if (u instanceof dev.skillmanager.model.SkillUnit) {
                try {
                    Skill reloaded = store.load(u.name()).orElse(null);
                    out.add(reloaded != null ? reloaded.asUnit() : u);
                } catch (IOException io) {
                    out.add(u);
                }
            } else {
                out.add(u);
            }
        }
        return out;
    }

    private InstallPlan buildPlan(List<AgentUnit> units) throws IOException {
        return buildPlan(units, false);
    }

    private InstallPlan buildPlan(List<AgentUnit> units, boolean forceScripts) throws IOException {
        return buildPlan(units, forceScripts, List.of());
    }

    private InstallPlan buildPlan(List<AgentUnit> units, boolean forceScripts,
                                  List<String> forceScriptUnitNames) throws IOException {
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
                .plan(units, true, true, store.cliBinDir());
    }

    /**
     * Register every live unit's MCP deps with the gateway.
     *
     * <h2>This handler must not be able to FAIL, and it used to be able to</h2>
     *
     * <p>ARTI-21 review. This is the defect the ticket's own thesis exists to
     * prevent, reintroduced by the ticket. The handler runs <b>in stage 2,
     * after {@code CommitUnitsToStore}</b>, and it was declared
     * {@code throws IOException}: {@code ctx.addError}, {@code ctx.clearError}
     * and {@code McpWriter.registerAll} each throw one. An escaping
     * {@code IOException} becomes a {@code FAILED} receipt, and
     * {@link Executor} sets {@code failed = true} on FAILED status <b>alone</b>,
     * then walks the rollback journal — where {@code CommitUnitsToStore} has
     * left one {@code DeleteUnitDir} per committed unit.
     *
     * <p><b>Rollback is decoupled from halt.</b> Asking whether an effect's
     * continuation stops the program answers a different question, and it was
     * the wrong frame in this ticket's first analysis: <em>any</em> FAILED
     * receipt walks the journal back, halting or not. So a gateway hiccup on
     * the DEFAULT sync path could delete the unit directories that same sync
     * had just committed — a content sync destroyed by gateway trouble, which
     * is exactly what {@code 7fce8ed} was written to stop.
     *
     * <p>The sibling handler already knew: {@link #registerMcpServer} wraps the
     * identical {@code ctx.addError} in {@code try/catch (IOException)} and
     * degrades to a warning. This one did not — and the unguarded call sat on
     * the <b>gateway-unreachable</b> branch, the exact path this ticket makes
     * the default.
     *
     * <p>So: no {@code throws}, and every I/O boundary inside is guarded. The
     * worst this handler can now return is {@code partial}, which records what
     * went wrong and leaves the store alone.
     */
    private EffectReceipt registerMcp(SkillEffect.RegisterMcp e, EffectContext ctx) {
        List<AgentUnit> units = freshen(e.units());
        if (!new GatewayClient(e.gateway()).ping()) {
            for (AgentUnit u : units) {
                if (u.mcpDependencies().isEmpty()) continue;
                recordUnitError(ctx, u.name(), InstalledUnit.ErrorKind.GATEWAY_UNAVAILABLE,
                        "gateway at " + e.gateway().baseUrl() + " unreachable");
            }
            return EffectReceipt.skipped(e, "gateway unreachable");
        }

        // McpWriter.registerAll still consumes List<Skill> — wrap each unit
        // in a Skill carrier with just its name + MCP deps so plugin-kind
        // units flow through. Pure-typing wrap; no on-disk lookup. The
        // McpWriter widening lands in ticket 11.
        List<Skill> mcpCarriers = new ArrayList<>(units.size());
        for (AgentUnit u : units) mcpCarriers.add(asMcpCarrier(u));
        // The store form: this writer registers, so it also records what it
        // registered into <home>/mcp-lock.json.
        List<InstallResult> results;
        try {
            McpWriter writer = new McpWriter(e.gateway(), ctx.store());
            results = writer.registerAll(mcpCarriers);
        } catch (IOException | RuntimeException registrationFailed) {
            // PARTIAL, never FAILED. The units are committed and correct; the
            // only thing that did not happen is a gateway-side write. A FAILED
            // receipt here would delete them.
            Log.warn("mcp: registration pass failed: %s", registrationFailed.getMessage());
            return EffectReceipt.partial(e, "MCP registration failed: "
                    + registrationFailed.getMessage());
        }

        for (AgentUnit u : units) {
            if (u.mcpDependencies().isEmpty()) continue;
            clearUnitError(ctx, u.name(), InstalledUnit.ErrorKind.GATEWAY_UNAVAILABLE);
        }
        List<ContextFact> facts = new ArrayList<>();
        int erroredCount = 0;
        for (InstallResult r : results) {
            String owner = ownerOf(units, r.serverId());
            if (owner == null) continue;
            if (InstallResult.Status.ERROR.code.equals(r.status())) {
                recordUnitError(ctx, owner, InstalledUnit.ErrorKind.MCP_REGISTRATION_FAILED,
                        r.serverId() + ": " + r.message());
                facts.add(new ContextFact.McpServerRegistrationFailed(owner, r));
                erroredCount++;
            } else {
                clearUnitError(ctx, owner, InstalledUnit.ErrorKind.MCP_REGISTRATION_FAILED);
                facts.add(new ContextFact.McpServerRegistered(owner, r));
            }
        }
        return erroredCount == 0
                ? EffectReceipt.ok(e, facts)
                : EffectReceipt.partial(e, facts, erroredCount + " unit(s) had MCP errors");
    }

    /**
     * {@code ctx.addError}, degraded to a warning when the record cannot be
     * written. Recording that a unit has a problem must never become a bigger
     * problem than the one being recorded — see {@link #registerMcp}.
     */
    private static void recordUnitError(EffectContext ctx, String unitName,
                                        InstalledUnit.ErrorKind kind, String detail) {
        try {
            ctx.addError(unitName, kind, detail);
        } catch (IOException | RuntimeException unwritable) {
            Log.warn("could not record %s for %s: %s", kind, unitName, unwritable.getMessage());
        }
    }

    /** {@link #recordUnitError}'s inverse, degraded the same way. */
    private static void clearUnitError(EffectContext ctx, String unitName,
                                       InstalledUnit.ErrorKind kind) {
        try {
            ctx.clearError(unitName, kind);
        } catch (IOException | RuntimeException unwritable) {
            Log.warn("could not clear %s for %s: %s", kind, unitName, unwritable.getMessage());
        }
    }

    private static Skill asMcpCarrier(AgentUnit u) {
        return new Skill(u.name(), u.description(), u.version(),
                List.of(), List.of(), u.mcpDependencies(),
                java.util.Map.of(), "", null);
    }

    private EffectReceipt unregisterOrphans(SkillEffect.UnregisterMcpOrphans e, EffectContext ctx) {
        var preMcpDeps = ctx.preMcpDeps();
        if (preMcpDeps.isEmpty()) return EffectReceipt.skipped(e, "no snapshot in context");
        try {
            var listed = ctx.store().listInstalledUnits();
            List<String> orphans = dev.skillmanager.app.PostUpdateUseCase.computeOrphans(
                    preMcpDeps, listed.units());
            List<ContextFact> facts = ctx.unitReadProblemFacts(listed.problems());
            if (orphans.isEmpty()) return EffectReceipt.ok(e, facts);
            // Inline the per-orphan calls so facts land on this single
            // receipt — running them through a sub-program would let the
            // shared renderer print each OrphanUnregistered line, then
            // print them again when this wrapper receipt renders.
            GatewayClient client = new GatewayClient(e.gateway());
            if (!client.ping()) return EffectReceipt.skipped(e, "gateway unreachable");
            int failed = 0;
            for (String id : orphans) {
                try {
                    if (client.unregister(id)) {
                        forgetMcpRecord(ctx.store().root(), id);
                        facts.add(new ContextFact.OrphanUnregistered(id));
                    }
                } catch (Exception ex) {
                    failed++;
                    Log.warn("orphan %s: %s", id, ex.getMessage());
                }
            }
            return failed == 0
                    ? EffectReceipt.ok(e, facts)
                    : EffectReceipt.partial(e, facts, failed + " orphan(s) failed to unregister");
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt unregisterOrphan(SkillEffect.UnregisterMcpOrphan e, EffectContext ctx) {
        GatewayClient client = new GatewayClient(e.gateway());
        if (!client.ping()) return EffectReceipt.skipped(e, "gateway unreachable");
        try {
            if (client.unregister(e.serverId())) {
                forgetMcpRecord(ctx.store().root(), e.serverId());
                return EffectReceipt.ok(e, new ContextFact.OrphanUnregistered(e.serverId()));
            }
            return EffectReceipt.skipped(e, "not registered");
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    /**
     * Drop {@code serverId}'s row from {@code mcp-lock.json} once the gateway
     * has actually let go of it.
     *
     * <p>Paired with the write in {@code McpWriter} on purpose: a row that
     * outlives its registration is a record claiming a registration this home
     * does not have, which is the "a second copy that can disagree with the
     * disk" failure the artifact model exists to avoid. Called only after
     * {@code unregister} returned true, so the row is removed because the
     * registration is gone and not because a call was attempted.
     */
    private void forgetMcpRecord(java.nio.file.Path homeRoot, String serverId) {
        try {
            dev.skillmanager.mcp.McpRegistrationLock lock =
                    dev.skillmanager.mcp.McpRegistrationLock.read(homeRoot);
            if (lock.server(serverId).isEmpty()) return;
            lock.without(serverId).write(homeRoot);
        } catch (IOException io) {
            Log.warn("could not drop %s from %s: %s", serverId,
                    dev.skillmanager.mcp.McpRegistrationLock.FILENAME, io.getMessage());
        }
    }

    /**
     * Per-(agent, skill) sync. Each pair gets its own try/catch and its own
     * {@link ContextFact}. A failure for one (agent, skill) records
     * {@link InstalledUnit.ErrorKind#AGENT_SYNC_FAILED} on the skill so the
     * outstanding-errors banner surfaces it; other (agent, skill) pairs
     * keep going.
     */
    private EffectReceipt syncAgents(SkillEffect.SyncAgents e, EffectContext ctx) {
        List<AgentUnit> units = freshen(e.units());
        // MRC-21 (#504), MAN-4: a null gateway projects the units and writes no
        // agent MCP entry (there is no gateway to name in one).
        McpWriter writer = e.gateway() == null ? null : new McpWriter(e.gateway());
        dev.skillmanager.project.ProjectorRegistry projectors =
                dev.skillmanager.project.ProjectorRegistry.defaultRegistry();
        List<ContextFact> facts = new ArrayList<>();
        int failed = 0;
        // MRC-23 (#508), MAN2-18: the MAN-11 refusal, for every writer of agent
        // config this step has. A non-root home whose agent variable names the
        // operator's user-scope directory projects nothing there and writes no
        // MCP entry there: that agent is skipped, named, and the step fails.
        java.util.Map<String, dev.skillmanager.project.PluginEnablements.Misdirected> misdirected =
                new java.util.LinkedHashMap<>();
        for (var m : dev.skillmanager.project.PluginEnablements.misdirectedAgentConfig(ctx.store())) {
            misdirected.put(m.agent(), m);
            Log.error("agents: %s", m.message(ctx.store().root()));
            facts.add(new ContextFact.AgentMcpConfigFailed(m.agent(), m.message(ctx.store().root())));
            failed++;
        }
        // Per-projector x per-unit fan-out — replaces the ticket-08 split
        // path (SkillSync vs direct plugin symlink) with one strategy
        // call. Each projector's planProjection decides whether the unit
        // even projects into its agent (e.g. CodexProjector returns empty
        // for plugins). Per-(agent, unit) try/catch so one failure doesn't
        // sink the whole sweep.
        for (dev.skillmanager.project.Projector proj : projectors.projectors()) {
            if (misdirected.containsKey(proj.agentId())) continue;
            // #311, the second face. A projector's target directories are
            // derived from agent-home environment variables, and CODEX_HOME /
            // GEMINI_HOME name the config directory ITSELF — so pointing
            // either at a Skill Manager home makes proj.skillsDir() this
            // store's own skills/. Projecting there does not "link the unit
            // into the agent"; it replaces the installed unit with a symlink
            // to its own path. Measured 2026-09-05: every unit installed under
            // CODEX_HOME=<home> became a self-referential link, exit 0.
            //
            // Skipped rather than failed: the install itself succeeded and the
            // store is intact, which is the part worth protecting. What the
            // operator loses is the agent link, and the warning says so.
            if (ctx.store().ownsUnitDirectory(proj.skillsDir())
                    || ctx.store().ownsUnitDirectory(proj.pluginsDir())) {
                Log.warn("skipping %s projection: its target (%s) is this home's own "
                                + "unit directory, not an agent's. Check CODEX_HOME / "
                                + "GEMINI_HOME — those name the config directory itself, "
                                + "so pointing one at a Skill Manager home aims agent "
                                + "projection at the store (#311).",
                        proj.agentId(), proj.skillsDir());
                continue;
            }
            for (AgentUnit u : units) {
                try {
                    List<dev.skillmanager.project.Projection> plan = proj.planProjection(u, ctx.store());
                    List<dev.skillmanager.project.Projection> planned = new java.util.ArrayList<>();
                    for (dev.skillmanager.project.Projection p : plan) {
                        if (proj.apply(p)) planned.add(p);
                    }
                    // A projection the projector held back (the target holds
                    // content that is not ours to destroy) is a failure of this
                    // sync for that unit, not a success with a warning: the
                    // agent will not see the skill, and the outstanding-errors
                    // banner is how anybody finds out.
                    if (!plan.isEmpty() && planned.isEmpty()) {
                        throw new java.io.IOException(plan.get(0).target()
                                + " already holds content that is not a projection of "
                                + plan.get(0).source() + "; nothing was overwritten");
                    }
                    // No projection (e.g. Codex skipping a plugin) is not a
                    // failure — but we also don't emit an "AgentSkillSynced"
                    // fact for it since no work happened. Only fact when we
                    // actually projected.
                    if (!planned.isEmpty()) {
                        facts.add(new ContextFact.AgentSkillSynced(proj.agentId(), u.name()));
                        tryClearError(ctx, u.name(), InstalledUnit.ErrorKind.AGENT_SYNC_FAILED);
                        // Record a DEFAULT_AGENT binding in the projection
                        // ledger so uninstall and `bindings list` see this
                        // implicit projection. Idempotent: re-syncing
                        // overwrites the existing default binding for the
                        // same (agent, unit) pair.
                        recordDefaultAgentBinding(ctx, proj, u, planned);
                    }
                } catch (Exception ex) {
                    facts.add(new ContextFact.AgentSkillSyncFailed(proj.agentId(), u.name(), ex.getMessage()));
                    tryAddError(ctx, u.name(), InstalledUnit.ErrorKind.AGENT_SYNC_FAILED,
                            proj.agentId() + ": " + ex.getMessage());
                    failed++;
                }
            }
        }
        // MCP config write is per-agent (not per-unit) and orthogonal to
        // the projection — every agent that has skills/plugins also wants
        // the virtual-mcp-gateway entry. Iterate Agent.all() directly so
        // adding a Projector-less agent (display-only) wouldn't drop its
        // MCP config write.
        for (Agent agent : writer == null ? List.<Agent>of() : Agent.all()) {
            if (misdirected.containsKey(agent.id())) continue;
            try {
                McpWriter.ConfigChange change = writer.writeAgentEntry(agent);
                facts.add(new ContextFact.AgentMcpConfigChanged(
                        agent.id(), change, agent.mcpConfigPath().toString()));
            } catch (Exception ex) {
                facts.add(new ContextFact.AgentMcpConfigFailed(agent.id(), ex.getMessage()));
                failed++;
            }
        }
        return failed == 0
                ? EffectReceipt.ok(e, facts)
                : EffectReceipt.partial(e, facts, failed + " agent step(s) failed");
    }

    /**
     * Reconcile the skill-manager plugin marketplace + each harness CLI's
     * view of it with the current installed-plugin set. Idempotent across
     * reruns; failures on one harness don't block the other.
     *
     * <h3>Order</h3>
     * <ol>
     *   <li>Regenerate {@code <store>/plugin-marketplace/}.</li>
     *   <li>For each {@link dev.skillmanager.project.HarnessPluginCli.Driver}:
     *       if available, marketplace add → marketplace update → for each
     *       reinstall name run uninstall+install, for each uninstall name
     *       run uninstall. Clear {@code HARNESS_CLI_UNAVAILABLE} on every
     *       plugin once a successful add lands. A plugin in neither list is
     *       untouched: it stays in the catalog, and if an available agent has
     *       not enabled it, a warning names it (#442).</li>
     *   <li>For each missing driver, record {@code HARNESS_CLI_UNAVAILABLE}
     *       on every plugin in the marketplace with the {@code brew
     *       install} hint so the closing report surfaces it.</li>
     *   <li>One-time cleanup of legacy
     *       {@code <agentPluginsDir>/<name>} entries.</li>
     * </ol>
     */
    private static List<String> holdersOfTheirFlatName(dev.skillmanager.store.UnitLocator locator,
                                                       List<String> plugins) {
        List<String> out = new ArrayList<>();
        for (String name : plugins) {
            boolean member = !dev.skillmanager.store.UnitLocator.leaf(name).equals(name);
            if (member && !locator.holdsFlatName(name, dev.skillmanager.model.UnitKind.PLUGIN)) {
                Log.info("agents: %s is not registered with any harness: another installed plugin "
                        + "already goes by '%s' there", name, dev.skillmanager.store.UnitLocator.leaf(name));
                continue;
            }
            out.add(name);
        }
        return out;
    }

    private EffectReceipt refreshHarnessPlugins(SkillEffect.RefreshHarnessPlugins e, EffectContext ctx) {
        List<ContextFact> facts = new ArrayList<>();
        int failed = 0;
        List<String> currentPlugins;
        dev.skillmanager.project.PluginMarketplace mp =
                new dev.skillmanager.project.PluginMarketplace(ctx.store());
        try {
            var regenerated = mp.regenerate();
            currentPlugins = regenerated.pluginNames();
            facts.addAll(ctx.unitReadProblemFacts(regenerated.problems()));
            facts.add(new ContextFact.PluginMarketplaceRegenerated(
                    mp.manifestPath().toString(), currentPlugins.size()));
        } catch (IOException io) {
            return EffectReceipt.failed(e, "marketplace regeneration: " + io.getMessage());
        }

        // Plugins that should end up known to each harness CLI: the
        // current set the user has installed. {@code uninstall} list is
        // for plugins removed in the same program — the marketplace.json
        // already excludes them, so we just need the harness to drop its
        // own record.
        // MRC-17 (#496): two mono-repo members can share a plugin name
        // (acme/x and zeta/x). The marketplace lists one of them, the holder
        // of the flat name, and the other is "not projected". Its name used
        // to be mapped to the same leaf and passed to the harness anyway,
        // which re-registered the HOLDER's entry and reported success under
        // the other member's name. A member that does not hold its flat name
        // is now left out of both lists.
        dev.skillmanager.store.UnitLocator flatNames = new dev.skillmanager.store.UnitLocator(ctx.store());
        List<String> reinstall = holdersOfTheirFlatName(flatNames, e.reinstall());
        List<String> uninstall = holdersOfTheirFlatName(flatNames, e.uninstall());

        // Legacy cleanup: pre-marketplace builds left symlinks under
        // <agentPluginsDir>/<name>. Drop them so the harness doesn't
        // try to load the plugin from the wrong namespace.
        //
        // The store goes in because that directory comes from an agent-home
        // environment variable, and two of those variables name the config
        // directory itself — so `CODEX_HOME=<a skill-manager home>` aims this
        // cleanup at the store's own plugins/ and used to empty it (#311).
        for (dev.skillmanager.agent.Agent agent : dev.skillmanager.agent.Agent.all()) {
            try {
                List<java.nio.file.Path> dropped =
                        dev.skillmanager.project.PluginMarketplace.cleanupLegacyAgentPluginEntries(
                                agent.pluginsDir(), currentPlugins, ctx.store());
                // Deleting a plugin entry silently is half of what made #311
                // hard to see. Say so.
                for (java.nio.file.Path p : dropped) {
                    Log.warn("removed legacy %s plugin entry %s", agent.id(), p);
                }
            } catch (IOException io) {
                Log.warn("legacy plugin cleanup for %s: %s", agent.id(), io.getMessage());
            }
        }

        // Resolve availability up front so HARNESS_CLI_UNAVAILABLE is set
        // ONCE based on the union of missing drivers, not flickered per
        // iteration. Iteration order would otherwise determine whether
        // the error is set or cleared at end-of-loop — a real missing
        // driver could be erased by a later available driver's success.
        List<dev.skillmanager.project.HarnessPluginCli.Driver> drivers =
                dev.skillmanager.project.HarnessPluginCli.defaultDrivers();
        List<dev.skillmanager.project.HarnessPluginCli.Driver> missing = new ArrayList<>();
        List<dev.skillmanager.project.HarnessPluginCli.Driver> available = new ArrayList<>();
        for (var d : drivers) {
            // MRC-21 (#504), MAN-11: not at the operator's user scope from a home
            // that is not the root. See PluginEnablements.misdirected.
            var misdirected = dev.skillmanager.project.PluginEnablements.misdirected(ctx.store(), d.agentId());
            if (misdirected != null) {
                Log.warn("agents: %s", misdirected.message(ctx.store().root()));
                continue;
            }
            if (d.available()) available.add(d); else missing.add(d);
        }
        if (!missing.isEmpty()) {
            StringBuilder msg = new StringBuilder("missing harness CLI on PATH: ");
            for (int i = 0; i < missing.size(); i++) {
                if (i > 0) msg.append(", ");
                var d = missing.get(i);
                msg.append(d.binary()).append(" (try: ").append(d.installHint()).append(")");
                facts.add(new ContextFact.HarnessCliMissing(
                        d.agentId(), d.binary(), d.installHint()));
            }
            for (String pluginName : currentPlugins) {
                tryAddError(ctx, pluginName,
                        InstalledUnit.ErrorKind.HARNESS_CLI_UNAVAILABLE, msg.toString());
            }
        } else {
            // Every required harness CLI is on PATH — drop any stale
            // unavailability error from a prior sync.
            for (String pluginName : currentPlugins) {
                tryClearError(ctx, pluginName, InstalledUnit.ErrorKind.HARNESS_CLI_UNAVAILABLE);
            }
        }

        // Per-plugin failure tracking across drivers. A plugin is "agent
        // sync failed" only when at least one driver actually failed for
        // it in this run; clearing a prior AGENT_SYNC_FAILED waits until
        // every driver has attempted, so a vacuous success on one driver
        // (Codex's reinstallPlugin is a no-op) can't erase the failure
        // recorded by a real driver (Claude) earlier in the same loop.
        java.util.Set<String> reinstallFailures = new java.util.HashSet<>();

        String marketplaceName = mp.name();
        for (var driver : available) {
            try {
                dev.skillmanager.project.HarnessPluginCli.Result added =
                        driver.ensureMarketplaceAdded(mp.root(), marketplaceName);
                // OHV-6 (#352 d): the outcome names the identity it expected and
                // what the agent had, success included.
                facts.add(new ContextFact.HarnessPluginCli(
                        driver.agentId(), null, "marketplace-add", added.ok(),
                        added.ok() ? blankToNull(added.stdout())
                                : truncate(added.stderr().isBlank() ? added.stdout() : added.stderr())));
                if (!added.ok()) failed++;

                if (added.ok()) {
                    dev.skillmanager.project.HarnessPluginCli.Result updated =
                            driver.refreshMarketplace(mp.root(), marketplaceName);
                    facts.add(new ContextFact.HarnessPluginCli(
                            driver.agentId(), null, "marketplace-update", updated.ok(),
                            updated.ok() ? null : truncate(updated.stderr())));
                    if (!updated.ok()) failed++;
                }

                for (String name : reinstall) {
                    dev.skillmanager.project.HarnessPluginCli.Result r =
                            driver.reinstallPlugin(
                                    // The marketplace entry of a mono-repo member is
                                    // its own plugin name (MRC-10); errors below stay
                                    // on the unit, `<repo>/<plugin>`.
                                    dev.skillmanager.store.UnitLocator.leaf(name), marketplaceName);
                    facts.add(new ContextFact.HarnessPluginCli(
                            driver.agentId(), name, "install", r.ok(),
                            r.ok() ? null : truncate(r.stderr())));
                    if (!r.ok()) {
                        reinstallFailures.add(name);
                        tryAddError(ctx, name, InstalledUnit.ErrorKind.AGENT_SYNC_FAILED,
                                driver.agentId() + " plugin install " + name + "@" + marketplaceName
                                        + " (this home's marketplace, at " + mp.root() + "): "
                                        + truncate(r.stderr()));
                        failed++;
                    }
                }
                for (String name : uninstall) {
                    dev.skillmanager.project.HarnessPluginCli.Result r =
                            driver.uninstallPlugin(
                                    dev.skillmanager.store.UnitLocator.leaf(name), marketplaceName);
                    facts.add(new ContextFact.HarnessPluginCli(
                            driver.agentId(), name, "uninstall", r.ok(),
                            r.ok() ? null : truncate(r.stderr())));
                }
            } catch (Exception ex) {
                facts.add(new ContextFact.HarnessPluginCli(
                        driver.agentId(), null, "marketplace-add", false, ex.getMessage()));
                failed++;
            }
        }

        // MRC-4 (#467, #460): after the registrations, so it judges the config the
        // drivers just wrote. Enablements of a plugin this marketplace no longer
        // lists go; in a project or worktree home, each less specific home's copy
        // of a plugin this home enables is switched off in THIS home's config, so
        // a session in the checkout loads one copy. No agent CLI is needed.
        dev.skillmanager.project.PluginEnablements.Reconciled reconciled =
                dev.skillmanager.project.PluginEnablements.reconcile(ctx.store(), currentPlugins, drivers);
        for (String key : reconciled.pruned()) {
            Log.info("agents: pruned %s — %s no longer lists that plugin", key, marketplaceName);
        }
        for (String key : reconciled.disabled()) {
            Log.info("agents: disabled %s in this home's config — its own copy is the one in force here", key);
        }
        for (String key : reconciled.released()) {
            Log.info("agents: released %s — this home no longer enables that plugin", key);
        }
        for (String note : reconciled.notes()) Log.warn("agents: %s", note);
        // MRC-23 (#508, review #481-3, #481-5): a harness copy that could not be
        // pruned, or an entry its record does not match, fails this step.
        for (String failure : reconciled.failures()) {
            Log.error("agents: %s", failure);
            facts.add(new ContextFact.HarnessPluginCli("plugin-enablement", null, "reconcile", false, failure));
            failed++;
        }

        // #442: plugins this sync left alone. Nothing installs them, so nothing
        // may imply they are projected: one an available agent has not enabled
        // is named. An AGENT_SYNC_FAILED on one stays, because the loop below
        // clears only what this pass actually reinstalled.
        dev.skillmanager.project.HarnessPluginCli.reportNotEnabled(
                available, e.outOfScope(), marketplaceName,
                dev.skillmanager.project.HarnessPluginCli.readEnablements());

        // Now that every available driver has attempted its installs,
        // clear AGENT_SYNC_FAILED only on plugins where no driver
        // failed in this run.
        for (String name : reinstall) {
            if (!reinstallFailures.contains(name)) {
                tryClearError(ctx, name, InstalledUnit.ErrorKind.AGENT_SYNC_FAILED);
            }
        }

        return failed == 0
                ? EffectReceipt.ok(e, facts)
                : EffectReceipt.partial(e, facts, failed + " harness CLI step(s) failed");
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String truncate(String s) {
        if (s == null) return null;
        String trimmed = s.strip();
        return trimmed.length() <= 240 ? trimmed : trimmed.substring(0, 240) + "...";
    }

    private static void tryAddError(EffectContext ctx, String skillName,
                                    InstalledUnit.ErrorKind kind, String message) {
        try { ctx.addError(skillName, kind, message); }
        catch (IOException io) { Log.warn("could not record %s for %s: %s", kind, skillName, io.getMessage()); }
    }

    private static void tryClearError(EffectContext ctx, String skillName, InstalledUnit.ErrorKind kind) {
        try { ctx.clearError(skillName, kind); }
        catch (IOException io) { Log.warn("could not clear %s on %s: %s", kind, skillName, io.getMessage()); }
    }

    private EffectReceipt addError(SkillEffect.AddUnitError e, EffectContext ctx) throws IOException {
        ctx.addError(e.unitName(), e.kind(), e.message());
        return EffectReceipt.ok(e, new ContextFact.ErrorAdded(e.unitName(), e.kind()));
    }

    private EffectReceipt clearError(SkillEffect.ClearUnitError e, EffectContext ctx) throws IOException {
        ctx.clearError(e.unitName(), e.kind());
        return EffectReceipt.ok(e, new ContextFact.ErrorCleared(e.unitName(), e.kind()));
    }

    private EffectReceipt validateAndClear(SkillEffect.ValidateAndClearError e, EffectContext ctx) throws IOException {
        UnitKind unitKind = ctx.source(e.unitName())
                .map(InstalledUnit::unitKind)
                .orElse(UnitKind.SKILL);
        // The unit's repository, which for a unit installed from a repository
        // subdirectory (MRC-6) is its kept checkout and not its directory:
        // asked of the directory, every probe below reads "not git-tracked"
        // and NEEDS_GIT_MIGRATION could never clear.
        InstalledUnit recorded = ctx.source(e.unitName()).orElse(null);
        Path dir = ctx.store().unitDir(e.unitName(), unitKind);
        if (recorded != null && recorded.isSubpathInstall()) {
            try {
                dir = dev.skillmanager.source.UnitRepo.ensure(ctx.store(), recorded);
            } catch (IOException unreachable) {
                dir = dev.skillmanager.source.UnitRepo.checkoutDir(ctx.store(), e.unitName(), unitKind);
            }
        }
        boolean below = recorded != null && recorded.isSubpathInstall();
        // MRC-12: a mono-repo and its members answer from the repository's
        // one checkout, which a member is INSIDE and is not the root of.
        if (recorded != null && (recorded.unitKind() == UnitKind.REPO
                || dev.skillmanager.store.UnitLocator.isMemberName(e.unitName()))) {
            dir = dev.skillmanager.source.UnitRepo.gitRoot(ctx.store(), e.unitName(), unitKind);
            below = true;
        }
        // Exhaustive switch EXPRESSION, no default: a newly added
        // ErrorKind fails to compile here until someone decides whether
        // it gets a cheap self-heal probe — a kind can never again be
        // silently left un-reconciled.
        boolean cleared = switch (e.kind()) {
            case MERGE_CONFLICT -> clearIf(ctx, e.unitName(), e.kind(),
                    GitOps.isGitRepo(dir) && GitOps.unmergedFilesIfKnown(dir).map(List::isEmpty).orElse(false));
            case NO_GIT_REMOTE -> clearIf(ctx, e.unitName(), e.kind(),
                    GitOps.isGitRepo(dir) && GitOps.originUrl(dir) != null);
            // Cleared when the unit became git-tracked — OR when the record
            // describes a unit the operator deliberately installed from a
            // local path, which never becomes git-tracked and so could never
            // clear. That second clause is what heals a home that already
            // carries the record: without it every `file:` install made before
            // this change would keep appending an outstanding error to every
            // command until someone uninstalled it.
            case NEEDS_GIT_MIGRATION -> clearIf(ctx, e.unitName(), e.kind(),
                    below || GitOps.isGitRepo(dir)
                            || ctx.source(e.unitName())
                                    .map(InstalledUnit::installSource)
                                    .filter(InstalledUnit.InstallSource.LOCAL_FILE::equals)
                                    .isPresent());
            // #427: the registry server and its client are gone, so nothing
            // records these any more. A home written before that still carries
            // them, and no sync could ever clear them -- they are stale by
            // construction, so the validation pass drops them.
            case REGISTRY_UNAVAILABLE, AUTHENTICATION_NEEDED ->
                    clearIf(ctx, e.unitName(), e.kind(), true);
            case GATEWAY_UNAVAILABLE, AGENT_SYNC_FAILED,
                 MCP_REGISTRATION_FAILED -> {
                // No cheap "is it really fixed" probe — pinging the gateway
                // tells us nothing about whether THIS skill's MCPs are
                // registered, etc. Handlers clear these on actual success
                // (RegisterMcp / SyncAgents).
                yield false;
            }
            case PROJECT_SYNC_FAILED -> {
                // The full probe is a project realization, which is a sync
                // and not a probe, so the error still clears on the next
                // sync that realizes the claiming project successfully.
                //
                // But there is a cheap half that was missing, and it is the
                // half that had operators walled in: an error recorded FOR a
                // project that no longer claims this unit describes nothing
                // that can be fixed, and no sync will ever revisit it —
                // `syncClaimingProjects` only touches units some project
                // claims. Unregister the project, drop the unit from its
                // manifest, or resolve it into a different one, and the
                // record became unfalsifiable and permanent. It is stale by
                // construction, the test is one lock-file read, and it is
                // the only escape hatch that does not require the failing
                // sync to first succeed. Issue #144.
                yield clearIf(ctx, e.unitName(), e.kind(),
                        noProjectClaims(ctx, e.unitName()));
            }
            case HARNESS_CLI_UNAVAILABLE -> {
                // Probe is cheap: are both harness CLIs on PATH? Fully
                // available → drop the error. RefreshHarnessPlugins will
                // also clear it on successful driver runs, but the
                // reconciler runs without forcing the full plugin
                // refresh, so we offer a fast self-clear path here.
                boolean allAvailable = true;
                for (var d : dev.skillmanager.project.HarnessPluginCli.defaultDrivers()) {
                    if (!d.available()) { allAvailable = false; break; }
                }
                yield clearIf(ctx, e.unitName(), e.kind(), allAvailable);
            }
            case TRANSITIVE_RESOLVE_FAILED -> {
                // Contract: "self-clears on the next pass where every ref
                // resolves." Probe is cheap — no clone/network: read the
                // unit's CURRENT references. Zero declared refs means
                // nothing can be unmet (the offending reference was
                // removed) and clears unconditionally; otherwise clear
                // only when every ref is already met by an installed
                // unit. Sync's resolve pass owns the expensive path.
                boolean allMet;
                try {
                    var unit = ctx.store().loadUnit(e.unitName());
                    allMet = unit.isPresent()
                            && ResolveGraphHandlers.allReferencesMetInStore(
                                    e.unitName(), unit.get().references(), ctx);
                } catch (IOException unreadable) {
                    // Can't prove the refs are met/removed — keep the error.
                    allMet = false;
                }
                yield clearIf(ctx, e.unitName(), e.kind(), allMet);
            }
        };
        return EffectReceipt.ok(e, new ContextFact.ErrorValidated(e.unitName(), e.kind(), cleared));
    }

    private static boolean clearIf(EffectContext ctx, String unitName,
                                   InstalledUnit.ErrorKind kind, boolean fixed) throws IOException {
        if (fixed) ctx.clearError(unitName, kind);
        return fixed;
    }

    /**
     * True when no registered project's lock claims {@code unitName}.
     *
     * <p>Read from the same {@link dev.skillmanager.project.SkillProjectLockStore}
     * that decides which units {@code syncClaimingProjects} stamps, so the
     * clear and the record cannot disagree about who claims what.
     *
     * <p>Unreadable lock store → false. An error is only dropped on positive
     * evidence that nothing can produce it again; not being able to tell is
     * not that evidence.
     */
    private static boolean noProjectClaims(EffectContext ctx, String unitName) {
        try {
            return new dev.skillmanager.project.SkillProjectLockStore(ctx.store())
                    .projectsClaiming(unitName).isEmpty();
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static String ownerOf(List<AgentUnit> units, String mcpServerId) {
        for (AgentUnit u : units) {
            for (McpDependency d : u.mcpDependencies()) {
                if (d.name().equals(mcpServerId)) return u.name();
            }
        }
        return null;
    }

    // -------------------------------------------------- pre-flight precondition checks

    private EffectReceipt snapshotMcpDeps(SkillEffect.SnapshotMcpDeps e, EffectContext ctx) {
        try {
            var listed = ctx.store().listInstalledUnits();
            ctx.setPreMcpDeps(dev.skillmanager.app.PostUpdateUseCase.snapshotMcpDeps(listed.units()));
            return EffectReceipt.ok(e, ctx.unitReadProblemFacts(listed.problems()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt rejectIfTopLevelInstalled(SkillEffect.RejectIfTopLevelInstalled e, EffectContext ctx) {
        var graph = ctx.resolvedGraph().orElse(null);
        if (graph == null || graph.resolved().isEmpty()) {
            return EffectReceipt.skipped(e, "no resolved graph in context");
        }
        // The resolver lists top-level coords first (matching the input
        // order); the first resolved unit is the one the user asked for.
        String name = graph.resolved().get(0).name();
        // MRC-25 (MRC-24-DF-08): a unit and a mono-repo of one name would share
        // installed/<name>.json, so the unit's record would replace the
        // repository's (its checkout and members left with no record). The
        // mono-repo installer refuses the other order; this refuses this one,
        // for every unit the install would place, not only the top-level one.
        for (var unit : graph.resolved()) {
            // Review R2: a record that cannot be read cannot say it is not a
            // mono-repo's; refuse rather than read it as absent.
            try {
                new dev.skillmanager.source.UnitStore(ctx.store()).readKnown(unit.name());
            } catch (IOException unreadable) {
                String msg = "'" + unit.name() + "': " + unreadable.getMessage();
                Log.error("%s", msg);
                return EffectReceipt.okAndHalt(e, msg,
                        new ContextFact.HaltWithExitCode(1, "installed record cannot be read"));
            }
            if (dev.skillmanager.store.MonoRepos.isInstalled(ctx.store(), unit.name())) {
                String msg = "'" + unit.name() + "' is the name of an installed mono-repo; a unit and a "
                        + "mono-repo cannot share a name, since both are recorded in installed/"
                        + unit.name() + ".json. Nothing was installed. Release the mono-repo first "
                        + "(skill-manager uninstall " + unit.name() + "), or install the unit under "
                        + "another name";
                Log.error("%s", msg);
                return EffectReceipt.okAndHalt(e, msg,
                        new ContextFact.HaltWithExitCode(1, "unit name is an installed mono-repo"));
            }
        }
        return rejectIfInstalled(new SkillEffect.RejectIfAlreadyInstalled(name), ctx);
    }

    private EffectReceipt checkInstallPolicyGate(SkillEffect.CheckInstallPolicyGate e, EffectContext ctx) {
        var graph = ctx.resolvedGraph().orElse(null);
        InstallPlan plan = ctx.plan();
        if (graph == null || plan == null) {
            return EffectReceipt.skipped(e, "no resolved graph or plan in context");
        }
        try {
            Policy policy = Policy.load(ctx.store());
            List<String> categorization = PlanBuilder.categorize(graph.units(), plan);
            List<dev.skillmanager.policy.PolicyGate.Category> violations =
                    dev.skillmanager.policy.PolicyGate.violations(categorization, policy.install());
            if (violations.isEmpty()) return EffectReceipt.ok(e);

            // --yes auto-accept blocked by policy → cooperative halt
            // (the effect "succeeded" at the gate's job by detecting a
            // violation; the program just shouldn't continue) — exit
            // code 5 is carried through HaltWithExitCode.
            if (e.yes()) {
                String msg = dev.skillmanager.policy.PolicyGate.formatViolationMessage(violations);
                Log.error("%s", msg);
                return EffectReceipt.okAndHalt(e, msg,
                        new ContextFact.HaltWithExitCode(5, "policy.install gate rejected --yes"));
            }
            // No TTY (CI / pipe / test harness) → same exit code as --yes
            // since a prompt would block on EOF. Surface the same
            // remediation so automation gets a clear signal.
            if (System.console() == null) {
                Log.error("install needs interactive confirmation but no TTY is attached");
                String msg = dev.skillmanager.policy.PolicyGate.formatViolationMessage(violations);
                Log.error("%s", msg);
                return EffectReceipt.okAndHalt(e, "no TTY for policy confirmation",
                        new ContextFact.HaltWithExitCode(5, "policy.install gate without TTY"));
            }
            // Interactive confirmation — print the categorization so
            // the user sees what they're approving, prompt once.
            System.out.println();
            System.out.println("install will perform actions in these gated categories:");
            for (var c : violations) System.out.println("  ! " + c.name());
            System.out.println();
            System.out.print("proceed? [y/N] ");
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(System.in));
            String line = r.readLine();
            if (line == null || !line.trim().equalsIgnoreCase("y")) {
                Log.warn("install aborted at policy gate");
                return EffectReceipt.okAndHalt(e, "user rejected at policy gate",
                        new ContextFact.HaltWithExitCode(6, "user said no at prompt"));
            }
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt rejectIfInstalled(SkillEffect.RejectIfAlreadyInstalled e, EffectContext ctx) {
        if (e.unitName() == null || e.unitName().isBlank()) return EffectReceipt.skipped(e, "no name");
        if (!ctx.store().containsUnit(e.unitName())) return EffectReceipt.ok(e);
        // Resolve the halt-message path from the actual on-disk layout —
        // a missing InstalledUnit record (e.g. plugin onboarded before
        // ticket 03's record-write landed) shouldn't make us point at the
        // wrong directory.
        UnitKind existingKind = ctx.source(e.unitName())
                .map(InstalledUnit::unitKind)
                .orElseGet(() -> {
                    if (ctx.store().containsPlugin(e.unitName())) return UnitKind.PLUGIN;
                    if (ctx.store().containsDocRepo(e.unitName())) return UnitKind.DOC;
                    if (ctx.store().containsHarness(e.unitName())) return UnitKind.HARNESS;
                    return UnitKind.SKILL;
                });
        Path at = ctx.store().unitDir(e.unitName(), existingKind);
        // Cooperative halt — the precondition check fired correctly,
        // it just found the unit already present and wants the program
        // to stop rather than overwrite.
        // MRC-21 (#504), MAN-12. This is also what a rerun meets after an
        // install was killed part-way: the unit is in the store, its tools and
        // agent projection are not finished, and "remove it first" was the only
        // advice printed. `sync <unit>` is what completes it, so it is named
        // first; removing is for installing a different copy.
        return EffectReceipt.okAndHalt(e,
                "unit '" + e.unitName() + "' is already installed at " + at
                        + ". If an earlier install of it was interrupted, complete it with: "
                        + "skill-manager sync " + e.unitName()
                        + ". To install it afresh, remove it first: skill-manager remove "
                        + e.unitName());
    }

    /**
     * One name, one copy — and from OUN-13 that is a rule about a home's
     * ROOT, not about plugins.
     *
     * <p>This gate used to refuse a plugin whose contained skill name was
     * already claimed. It no longer does, because the premise stopped being
     * true: a contained skill is addressed {@code plugin:skill}, so a
     * standalone {@code x} and a contained {@code p:x} are two names, not one
     * name with two answers. A plugin install cannot create two STANDALONE
     * units, so it cannot violate the rule that remains.
     *
     * <p>It still walks the same ground and reports what it finds, because one
     * case it cannot distinguish is genuinely wrong: the same unit existing
     * twice, which is the state {@code skill-manager} is in mid-migration.
     * {@link dev.skillmanager.lifecycle.UnitSupersession} retires that.
     *
     * <p>Three things were never collisions even under the old rule:
     *
     * <ul>
     *   <li><b>the plugin's own entry skill.</b> A contained skill whose name
     *       equals its carrying plugin's is that plugin, one unit under one
     *       name — {@code skt} carries {@code plugins/skt/skills/skt} in every
     *       home it is installed into, and refusing that would refuse skt
     *       everywhere.</li>
     *   <li><b>the plugin's own previous installation.</b> Upgrading a plugin
     *       means its contained skills are already on disk under it; counting
     *       those would make the second install of any plugin impossible.</li>
     *   <li><b>a name claimed by a unit being installed in the SAME
     *       operation</b> is still a collision — but it is the resolver's to
     *       report, not this gate's, and it already does.</li>
     * </ul>
     */
    private EffectReceipt rejectContainedNameCollision(
            SkillEffect.RejectContainedNameCollision e, EffectContext ctx) {
        var graph = ctx.resolvedGraph().orElse(null);
        if (graph == null) return EffectReceipt.skipped(e, "no resolved graph in context");
        SkillStore store = ctx.store();
        List<ContextFact> notices = new ArrayList<>();
        for (var r : graph.resolved()) {
            if (!(r.unit() instanceof dev.skillmanager.model.PluginUnit plugin)) continue;
            String pluginName = r.name();
            // OUN-13 — THE REFUSAL THIS GATE KEEPS, AND IT IS THE ONE THAT
            // MAKES EVERYTHING ELSE TRUE.
            //
            // A contained skill is addressed `plugin:skill` and carries NO
            // coordinate of its own, because the plugin is the unit of change
            // management: you update the plugin, as a whole. That is what lets
            // two plugins carry a skill of the same name without a duplication
            // problem — neither is independently updatable, so neither can
            // drift from the other.
            //
            // A nested git repository inside a plugin is that invariant being
            // broken on disk, and this file's own BundledSkills note already
            // warned where it leads: "a contained skill must never carry [a
            // remote] — a later sync would pull plugin-root content into a
            // skill dir". Today no plugin anywhere contains one, so the rule
            // holds by luck. This is the check that makes it hold on purpose.
            Path nested = nestedRepoInside(plugin.sourcePath());
            if (nested != null) {
                return EffectReceipt.okAndHalt(e,
                        "refusing to install plugin '" + pluginName + "': it contains a "
                                + "nested git repository at " + nested + ".\n"
                                + "  a plugin is the unit of change management — its skills "
                                + "are updated by updating the plugin, as a whole,\n"
                                + "  and a contained skill that carries its own remote would "
                                + "pull plugin-root content into a skill directory.\n"
                                + "  remove the nested repository, or ship that skill as a "
                                + "unit of its own.",
                        new ContextFact.HaltWithExitCode(3,
                                "nested git repository inside plugin '" + pluginName + "'"));
            }
            for (var contained : plugin.containedSkills()) {
                String name = contained.name();
                if (name == null || name.isBlank()) continue;
                // The plugin's own entry skill. One unit, one name.
                if (name.equals(pluginName)) continue;
                Path claimant = existingClaimant(store, pluginName, name);
                if (claimant == null) continue;
                // OUN-13: NOT A REFUSAL ANY MORE, AND THE REASON IS THAT THE
                // TWO THINGS NOW HAVE DIFFERENT NAMES.
                //
                // The standalone is `name`; the contained one is
                // `pluginName:name`. Neither shadows the other, so installing
                // this does NOT give one name two answers — which was the
                // entire premise of the refusal.
                //
                // What remains true, and is why this still says something: if
                // those two are THE SAME unit rather than two units that share
                // a word, the home now holds one copy too many. This cannot
                // tell the difference — only a human or the supersession table
                // can — so it reports and names the remedy instead of guessing.
                // `UnitSupersession.TABLE` is what retires the known case.
                notices.add(new ContextFact.ContainedNameAlsoClaimed(
                        name, pluginName, claimant.toString()));
            }
        }
        return EffectReceipt.ok(e, notices);
    }

    /**
     * OUN-5. Retire what this upgrade supersedes, before the gate above is
     * asked about it.
     *
     * <h2>Why this runs a whole nested program</h2>
     *
     * <p>A retirement IS an uninstall, and an uninstall in this codebase is
     * not "delete the directory": it unmaterializes every projection, removes
     * the bindings, unregisters MCP servers, prunes orphaned CLI deps and
     * records the audit entry — thirteen effects with their own
     * compensations. Reimplementing a subset of that inside one handler is how
     * a migration leaves a home with dangling agent symlinks and a registered
     * MCP server for a unit that no longer exists. {@code
     * ProjectDependencyResolver} composes programs the same way, for the same
     * reason.
     *
     * <h2>The window, stated rather than hidden</h2>
     *
     * <p>This runs before the install it is clearing the way for, so there is
     * an interval in which the old unit is gone and the new one has not
     * landed. If the install then fails, the home is short a unit. The
     * interval is small — resolve has already succeeded by the time we get
     * here, so the incoming unit exists and is readable — and the remedy is
     * printed with the origin the home recorded, because an operator who can
     * see the one command that undoes it does not need the interval to be
     * impossible.
     */
    private EffectReceipt retireSupersededUnits(SkillEffect.RetireSupersededUnits e,
                                                EffectContext ctx) {
        SkillStore store = ctx.store();
        // Two readings, and which one applies is decided by whether the
        // caller handed us names. Install passes none and asks the resolved
        // graph "is the carrier arriving?". Sync passes its target names and
        // asks the HOME "are you due?", because a home holding both copies is
        // already broken and did not need anyone to install anything to get
        // that way.
        boolean fromHome = e.carriers() != null && !e.carriers().isEmpty();
        List<UnitSupersession.Retirement> due = fromHome
                ? UnitSupersession.dueInThisHome(store)
                : UnitSupersession.due(store, ctx.resolvedGraph().orElse(null));
        if (due.isEmpty()) return EffectReceipt.ok(e);

        // BEFORE anything is removed, and about every row rather than the
        // one in hand: a migration that retires the first unit and then
        // refuses over the second has already done the destructive half.
        // WHAT IS IN SCOPE, AND WHY IT IS NOT JUST e.carriers().
        //
        // `isMandatory` asks "is the carrier one of the things this operation
        // is bringing in" — if it is, proceeding would create the two-copies
        // state deliberately, so a blocked retirement must HALT rather than be
        // reported and skipped. The sync path passes its carriers explicitly.
        // THE INSTALL PATH PASSES NONE: InstallUseCase builds
        // `new SkillEffect.RetireSupersededUnits()` with no argument, so
        // e.carriers() is empty and every retirement looked optional — the
        // halt could not fire on the one path where the carrier is definitely
        // arriving.
        //
        // It went unnoticed because the collision gate refused those installs
        // for an unrelated reason, so the test asserting the halt was green
        // against a refusal that came from somewhere else. OUN-13 narrowed
        // that gate, the refusal stopped happening, and this surfaced.
        //
        // On the install path the scope IS the resolved graph: those are the
        // units arriving.
        var scopeGraph = ctx.resolvedGraph().orElse(null);
        List<String> namesInScope = fromHome
                ? e.carriers()
                : (scopeGraph == null ? List.<String>of()
                        : scopeGraph.resolved().stream()
                                .map(dev.skillmanager.resolve.ResolvedGraph.Resolved::name)
                                .toList());
        List<UnitSupersession.Retirement> retirable = new ArrayList<>();
        for (UnitSupersession.Retirement retirement : due) {
            String blocked = UnitSupersession.blockedFrom(store, retirement.unit());
            if (blocked == null) {
                retirable.add(retirement);
                continue;
            }
            if (!UnitSupersession.isMandatory(retirement, namesInScope)) {
                // Riding along with an unrelated sync. Reported and skipped:
                // halting here would make `sync deploy-helm` fail because
                // skill-manager has an uncommitted edit, and the home is no
                // worse than it was a second ago.
                Log.warn("migration: '%s' is still due but %s — publish it "
                                + "(skill-manager unit publish %s) and it will be retired on "
                                + "the next sync",
                        retirement.unit(), blocked, retirement.unit());
                continue;
            }
            return EffectReceipt.okAndHalt(e,
                    "refusing to retire '" + retirement.unit() + "': " + blocked + ".\n"
                            + "  " + retirement.reason() + ", but a home is the only place a "
                            + "unit's history lives until it is published — and an uninstall "
                            + "deletes the checkout.\n"
                            + "  publish it first (skill-manager unit publish "
                            + retirement.unit() + "), or remove it yourself if you do not "
                            + "want the work (skill-manager remove " + retirement.unit()
                            + "), then re-run this.",
                    new ContextFact.HaltWithExitCode(3,
                            "the migration would destroy unpublished work in '"
                                    + retirement.unit() + "'"));
        }

        if (retirable.isEmpty()) return EffectReceipt.ok(e);

        List<String> retired = new ArrayList<>();
        for (UnitSupersession.Retirement retirement : retirable) {
            String hint = UnitSupersession.reinstallHint(store, retirement.unit());
            // #175: A PROJECT CLAIM NEVER FAILS THE SYNC. In 0.27.0 the
            // RemoveUseCase refusal below failed the whole operation and rolled
            // back everything else it did, so a real root home whose projects
            // declare [skills.skill-manager] could not migrate at all. A claim
            // the carrier satisfies is released first; any other claim is
            // reported and this retirement is skipped.
            try {
                List<String> unsatisfied =
                        UnitSupersession.releaseClaimsSatisfiedByCarrier(store, retirement);
                if (!unsatisfied.isEmpty()) {
                    Log.warn("migration: '%s' is still due, but project(s) %s claim it and do "
                                    + "not declare %s. In each skill-project.toml, replace "
                                    + "[skills.%s] with [plugins.%s] and re-run "
                                    + "`skill-manager project resolve`; it will be retired on "
                                    + "the next sync",
                            retirement.unit(), String.join(", ", unsatisfied),
                            retirement.carrier(), retirement.unit(), retirement.carrier());
                    continue;
                }
            } catch (IOException ex) {
                Log.warn("migration: skipped retiring '%s' — could not read project claims (%s)",
                        retirement.unit(), ex.getMessage());
                continue;
            }
            try {
                var program = dev.skillmanager.app.RemoveUseCase.buildProgram(
                        store, gateway, retirement.unit(), null, true, true);
                var outcome = new Executor(store, gateway).run(program);
                // rolledBack is the nested program's own verdict: it undid
                // itself, so the unit is still there and the collision below
                // is still real. Failing here is the honest answer — the
                // alternative is an upgrade that reports success and leaves
                // the home in the state the gate refuses.
                if (outcome.rolledBack()) {
                    return EffectReceipt.failed(e,
                            "could not retire '" + retirement.unit() + "', which "
                                    + retirement.carrier() + " supersedes; the removal rolled "
                                    + "itself back.\n  the upgrade cannot continue while both "
                                    + "copies of the name exist. Remove it yourself "
                                    + "(skill-manager remove " + retirement.unit()
                                    + ") and re-run.");
                }
            } catch (IOException | RuntimeException ex) {
                // Reported and skipped, never a failed sync: one unit that
                // cannot be retired must not roll back everything else this
                // operation did (#175). A child-home claim lands here too.
                Log.warn("migration: skipped retiring '%s' — %s", retirement.unit(),
                        ex.getMessage());
                continue;
            }
            retired.add(retirement.unit());
            Log.info("retired %s — %s", retirement.unit(), retirement.reason());
            if (retirement.kind() == UnitSupersession.Kind.OBSOLETE && hint != null) {
                Log.info("  it came from %s; if you need it back, this upgrade is not what "
                        + "removed the reason it went away.", hint);
            } else if (hint != null) {
                Log.info("  if this upgrade does not complete, put it back with "
                        + "`skill-manager install %s`.", hint);
            }
        }
        if (!retired.isEmpty()) {
            Log.ok("migration: retired %s", String.join(", ", retired));
            Log.info("migration: nothing to edit — references and imports naming %s resolve to the "
                            + "carrier's copy. A skill-project.toml declaring [skills.%s] can drop that "
                            + "block; resolve skips it either way.",
                    String.join(", ", retired), retired.get(0));
        }
        return EffectReceipt.ok(e);
    }

    /**
     * Where {@code name} is already installed, ignoring anything belonging to
     * {@code pluginBeingInstalled} — or null when the name is free.
     */
    /**
     * The first nested git repository under a plugin root, or null.
     *
     * <p>The plugin's OWN {@code .git} is not nested — that is the plugin
     * being a repository, which is exactly right. Anything deeper is a unit
     * inside a unit.
     */
    private static Path nestedRepoInside(Path pluginRoot) {
        if (pluginRoot == null || !Files.isDirectory(pluginRoot)) return null;
        Path skills = pluginRoot.resolve("skills");
        if (!Files.isDirectory(skills)) return null;
        try (Stream<Path> walk = Files.walk(skills, 3)) {
            return walk.filter(pth -> pth.getFileName() != null
                            && ".git".equals(pth.getFileName().toString())
                            && Files.exists(pth))
                    .findFirst()
                    .orElse(null);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static Path existingClaimant(SkillStore store, String pluginBeingInstalled,
                                         String name) {
        if (store.contains(name)) return store.skillDir(name);
        if (store.containsPlugin(name)) return store.pluginsDir().resolve(name);
        if (store.containsDocRepo(name)) return store.docsDir().resolve(name);
        if (store.containsHarness(name)) return store.harnessesDir().resolve(name);
        for (Path root : store.containedSkillDirs(name)) {
            // A contained skill under the plugin we are replacing is that
            // plugin's own previous copy, not a competing claim.
            Path carrier = root.getParent() == null ? null : root.getParent().getParent();
            String carrierName = carrier == null || carrier.getFileName() == null
                    ? null : carrier.getFileName().toString();
            if (pluginBeingInstalled.equals(carrierName)) continue;
            return root;
        }
        // MRC-12 (DEF-MRC10-003): a mono-repo member is installed too, and is
        // at none of the rungs above. It is inside its repository's checkout.
        for (String repo : dev.skillmanager.store.MonoRepos.names(store)) {
            for (InstalledUnit member : dev.skillmanager.store.MonoRepos.memberRecords(store, repo)) {
                if (!name.equals(dev.skillmanager.store.UnitLocator.leaf(member.name()))) continue;
                return store.unitDir(member.name(),
                        member.unitKind() == null ? UnitKind.SKILL : member.unitKind());
            }
        }
        return null;
    }

    private EffectReceipt buildInstallPlan(SkillEffect.BuildInstallPlan e, EffectContext ctx) {
        try {
            var graph = e.graph() != null
                    ? e.graph()
                    : ctx.resolvedGraph().orElse(null);
            if (graph == null) {
                // Empty plan — preserves the program shape so downstream
                // effects see ctx.plan() != null. No blocked items
                // because there are no actions to plan.
                ctx.setPlan(new InstallPlan());
                return EffectReceipt.skipped(e, "no resolved graph in context");
            }
            InstallPlan plan = dev.skillmanager.app.InstallUseCase.buildPlan(
                    ctx.store(), graph, e.forceScripts(), e.forceScriptUnitNames(), e.withMcp());
            dev.skillmanager.plan.PlanPrinter.print(plan);
            ctx.setPlan(plan);
            if (plan.blocked()) {
                // Cooperative halt — the plan was built successfully but
                // policy blocks some actions. Same shape as the policy
                // gate: OK status + HALT continuation.
                if (!plan.conflicts().isEmpty()) {
                    return EffectReceipt.okAndHalt(e, plan.conflicts().stream()
                            .map(dev.skillmanager.plan.PlanAction.CliVersionConflict::summary)
                            .collect(java.util.stream.Collectors.joining("; ")));
                }
                return EffectReceipt.okAndHalt(e, "plan has blocked items — see policy at "
                        + ctx.store().root().resolve("policy.toml"));
            }
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt validateMarkdownImports(SkillEffect.ValidateMarkdownImports e,
                                                  EffectContext ctx) {
        List<String> names = e.unitNames();
        if (names == null) {
            var graph = ctx.resolvedGraph().orElse(null);
            if (graph == null || graph.resolved().isEmpty()) {
                return EffectReceipt.skipped(e, "no resolved units to validate");
            }
            names = new ArrayList<>();
            for (var resolved : graph.resolved()) names.add(resolved.name());
        }
        if (names.isEmpty()) return EffectReceipt.skipped(e, "no units to validate");
        try {
            var violations = dev.skillmanager.validation.MarkdownImportValidator
                    .validateInstalled(ctx.store(), names);
            if (violations.isEmpty()) return EffectReceipt.ok(e);
            List<ContextFact> facts = new ArrayList<>();
            for (var v : violations) facts.add(new ContextFact.MarkdownImportViolation(
                    v.unitName(),
                    v.kind() == null ? "" : v.kind().name().toLowerCase(),
                    v.file().toString(),
                    v.message()));
            return EffectReceipt.partial(e, facts,
                    violations.size() + " markdown skill-import violation(s)");
        } catch (IOException io) {
            return EffectReceipt.partial(e,
                    "could not validate markdown skill-imports: " + io.getMessage());
        }
    }

    private EffectReceipt runInstallPlan(SkillEffect.RunInstallPlan e, EffectContext ctx) {
        InstallPlan plan = ctx.plan();
        if (plan == null) return EffectReceipt.skipped(e, "no plan in context");
        List<SkillEffect> sub = dev.skillmanager.app.PlanExpander.expand(plan, e.gateway());
        List<ContextFact.CliRefused> refusedInSub = new java.util.ArrayList<>();
        // Run as a sub-program through the same context so source-cache /
        // error-state / plan slot stay shared. The shared renderer already
        // prints each sub-receipt as it lands, so we only roll up an
        // ok/partial summary — re-emitting sub-facts on the parent receipt
        // would cause every plan-action line to print twice.
        Program<Integer> subProgram = new Program<>(
                "plan-expand-" + java.util.UUID.randomUUID(),
                sub,
                receipts -> {
                    int failed = 0;
                    for (EffectReceipt r : receipts) {
                        if (r.status() == EffectStatus.FAILED || r.status() == EffectStatus.PARTIAL) failed++;
                        // #428 R5: the one sub-fact lifted onto the parent, so
                        // the install use case can count a CLI refusal into its
                        // exit code. The renderer de-duplicates it.
                        for (ContextFact f : r.facts()) {
                            if (f instanceof ContextFact.CliRefused c) refusedInSub.add(c);
                        }
                    }
                    return failed;
                });
        EffectContext.Snapshot snap = ctx.snapshot();
        int failed;
        try { failed = runWithContext(subProgram, ctx); }
        finally { ctx.restore(snap); }
        if (failed == 0) return EffectReceipt.ok(e);
        return EffectReceipt.partial(e, new java.util.ArrayList<ContextFact>(refusedInSub),
                failed + " plan-action effect(s) failed");
    }

    private EffectReceipt cleanupGraph(SkillEffect.CleanupResolvedGraph e, EffectContext ctx) {
        try {
            var graph = e.graph() != null
                    ? e.graph()
                    : ctx.resolvedGraph().orElse(null);
            if (graph == null) return EffectReceipt.skipped(e, "no resolved graph");
            graph.cleanup();
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt printInstalledSummary(SkillEffect.PrintInstalledSummary e, EffectContext ctx) {
        var graph = e.graph() != null
                ? e.graph()
                : ctx.resolvedGraph().orElse(null);
        if (graph == null) return EffectReceipt.skipped(e, "no resolved graph");
        // Demoted, not deleted: this repeats the `✓ installed <name>` verdict
        // the renderer already printed, adding only the store path — which
        // `show` answers on demand and which is the same directory for every
        // unit in a run. Nothing in this repository or its graphs parses the
        // `INSTALLED:` prefix.
        for (var r : graph.resolved()) {
            dev.skillmanager.util.Log.detail("INSTALLED: " + r.name()
                    + (r.version() == null ? "" : "@" + r.version())
                    + " -> " + ctx.store().unitDir(r.name(), r.unit().kind()));
        }
        return EffectReceipt.ok(e);
    }

    private EffectReceipt syncFromLocalDir(SkillEffect.SyncFromLocalDir e, EffectContext ctx) {
        return SyncFromLocalDirHandler.run(e, ctx);
    }

    // -------------------------------------------------- gateway lifecycle

    private EffectReceipt stopGateway(SkillEffect.StopGateway e) {
        if (e.gateway() == null) return EffectReceipt.skipped(e, "no gateway configured");
        dev.skillmanager.mcp.GatewayRuntime rt = new dev.skillmanager.mcp.GatewayRuntime(store);
        try {
            if (!rt.isRunning()) return EffectReceipt.skipped(e, "not running");
            rt.stop(java.time.Duration.ofSeconds(10));
            return EffectReceipt.ok(e, new ContextFact.GatewayStopped());
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt configureGateway(SkillEffect.ConfigureGateway e, EffectContext ctx) {
        if (e.url() == null || e.url().isBlank()) return EffectReceipt.skipped(e, "no URL");
        try {
            GatewayConfig.persist(ctx.store(), e.url());
            return EffectReceipt.ok(e, new ContextFact.GatewayConfigured(e.url()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, "could not persist: " + ex.getMessage());
        }
    }

    // ----------------------------------------------- package-manager runtime

    private EffectReceipt setupPmRuntime(SkillEffect.SetupPackageManagerRuntime e) {
        PackageManagerRuntime rt = new PackageManagerRuntime(store);
        List<ContextFact> facts = new ArrayList<>();
        int failed = 0;
        for (ToolDependency tool : e.tools()) {
            if (tool instanceof ToolDependency.Bundled) {
                try {
                    boolean wasMissing = rt.bundledPath(tool.id()) == null;
                    rt.ensureBundled(tool.id());
                    // The version this home ACTUALLY has, not the one it is
                    // pinned to. Review of #122: this reported
                    // `tool.pm().defaultVersion` unconditionally, while
                    // `ensureBundled` returns the moment ANY bundled copy
                    // exists — so a home holding uv 0.4.18 with the pin at
                    // 0.5.0 printed "uv ready 0.5.0". The one thing that
                    // reports on `pm/` stated a false fact, which is the same
                    // shape as the defect that justified recording `pm/` at
                    // all. `currentVersion` reads the `current` pointer in both
                    // spellings; the pin is the fallback only when this home
                    // has no pointer to read.
                    String installed = rt.currentVersion(tool.pm());
                    facts.add(new ContextFact.PackageManagerReady(tool.id(),
                            installed != null ? installed : tool.pm().defaultVersion,
                            wasMissing));
                } catch (Exception ex) {
                    facts.add(new ContextFact.PackageManagerUnavailable(tool.id(), ex.getMessage()));
                    failed++;
                }
            } else if (tool instanceof ToolDependency.External ext) {
                String onPath = rt.systemPath(tool.id());
                if (onPath != null) {
                    facts.add(new ContextFact.PackageManagerReady(tool.id(), "external", false));
                } else {
                    // ABSENT, REPORTED, AND NOT A FAILURE.
                    //
                    // An EXTERNAL tool is one this program does not install --
                    // `brew` is the example -- so "not on PATH" is a fact about
                    // the host, not an error this run committed. The fact stays
                    // (the console still prints `! pm: <id> unavailable` with
                    // the install hint) but it no longer counts toward the
                    // receipt's failure tally.
                    //
                    // Counting it made the same run contradict itself about one
                    // binary. On a host without brew, the identical absence
                    // produced BOTH `! pm: brew unavailable` -> failed++ ->
                    // PARTIAL -> `onboard` exit 1, AND `ToolEnsured
                    // (missingOnPath=true)` -> `OK tool: brew ready (missing)`
                    // counted as InstallOutcome.INSTALLED. A log that is green
                    // line by line, and an exit code that says the opposite.
                    //
                    // Nothing goes quiet: every CLI dep that needed the missing
                    // backend already warns for itself
                    // (`cli: backend brew not available on this host; skipping
                    // <dep>`, InstallerRegistry), so the consequence is reported
                    // per dependency where it can be acted on, rather than once
                    // as an exit code that names nothing.
                    //
                    // Measured on the onboard graph with `brew` as the only
                    // variable: present -> PASSED, absent -> `onboard exited 1`
                    // with a log identical in every other line. That is the
                    // whole of what this counted.
                    //
                    // A BUNDLED package manager that fails to install is
                    // untouched above and still fails: this home was supposed to
                    // produce that one, and did not.
                    facts.add(new ContextFact.PackageManagerUnavailable(tool.id(),
                            ext.installHint() == null ? "not on PATH" : ext.installHint()));
                }
            }
        }
        return failed == 0 ? EffectReceipt.ok(e, facts)
                : EffectReceipt.partial(e, facts, failed + " package manager(s) unavailable");
    }

    private EffectReceipt installPackageManager(SkillEffect.InstallPackageManager e) {
        try {
            PackageManagerRuntime rt = new PackageManagerRuntime(store);
            Path installed = rt.install(e.pm(), e.version());
            String version = e.version() == null ? e.pm().defaultVersion : e.version();
            return EffectReceipt.ok(e,
                    new ContextFact.PackageManagerInstalled(e.pm().id, version, installed.toString()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt ensureTool(SkillEffect.EnsureTool e) {
        PackageManagerRuntime rt = new PackageManagerRuntime(store);
        boolean bundled = e.tool() instanceof ToolDependency.Bundled;
        try {
            if (bundled) rt.ensureBundled(e.tool().id());
            return EffectReceipt.ok(e,
                    new ContextFact.ToolEnsured(e.tool().id(), e.missingOnPath(), bundled));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt runCliInstall(SkillEffect.RunCliInstall e, EffectContext ctx) {
        // Single-dep, single-unit case — call the installer directly so the
        // failure surfaces. Going through CliInstallRecorder.run swallows
        // per-action exceptions (resilience for the bulk path) and the
        // handler would always report ok regardless of whether the install
        // actually succeeded.
        try {
            dev.skillmanager.cli.installer.InstallerRegistry registry =
                    new dev.skillmanager.cli.installer.InstallerRegistry();
            CliInstallRecorder.pruneStaleRequesters(store, e.unitName(), e.dep());
            registry.installOne(e.dep(), store, e.unitName(), e.forceScripts());
            try {
                CliLock lock = CliLock.load(store);
                // One recorder, one row shape, one place that asks a backend
                // what its artifact was derived from. This used to be a second
                // hand-maintained copy of CliInstallRecorder's row-writing,
                // including its own `"skill-script".equals(backend)` branch, so
                // the four other backends recorded no fingerprint down BOTH
                // install paths.
                dev.skillmanager.lock.CliInstallRecorder.record(
                        lock, registry, e.dep(), store, e.unitName());
                lock.save(store);
            } catch (Exception lockErr) {
                Log.warn("cli: %s installed but lock-record failed: %s",
                        e.dep().name(), lockErr.getMessage());
            }
            return EffectReceipt.ok(e,
                    new ContextFact.CliInstalled(e.unitName(), e.dep().name(), e.dep().backend()));
        } catch (dev.skillmanager.cli.installer.CliRefusedException refused) {
            // #428 R3/R5: refused before anything was written (shared pin) or
            // with nothing recorded (moved pin not reinstalled). PARTIAL, so
            // the unit's install is not rolled back over a CLI conflict; the
            // CliRefused fact carries the non-zero exit and the JSON.
            Log.warn("%s", refused.getMessage());
            return EffectReceipt.partial(e,
                    List.of(ContextFact.CliRefused.of(refused)), refused.getMessage());
        } catch (Exception ex) {
            return EffectReceipt.failed(e,
                    List.of(new ContextFact.CliInstallFailed(e.unitName(), e.dep().name(), ex.getMessage())),
                    ex.getMessage());
        }
    }

    /**
     * ARTI-06: re-derive one artifact through the backend that declared it.
     *
     * <p>The install half is deliberately identical to
     * {@link #runCliInstall} — same {@code InstallerRegistry.installOne}, same
     * {@code CliInstallRecorder.record}, same lock save — because a rebuilt
     * artifact must be indistinguishable from an installed one. If {@code build}
     * wrote a row a different way, {@code artifacts stale} would start reporting
     * on which verb last touched an artifact, which is the class of second
     * source of truth this epic exists to remove.
     *
     * <p>What differs is outside the install itself: no compensation (see the
     * effect's javadoc), the receipt carries the artifact id so the command can
     * join it back without re-deriving the lock key, and the backend's
     * {@link dev.skillmanager.cli.installer.InstallOutcome} is READ rather than
     * discarded.
     *
     * <h2>Why the outcome is read here and is not in {@link #runCliInstall}</h2>
     *
     * <p>{@code runCliInstall} throws the outcome away and emits
     * {@link ContextFact.CliInstalled} unconditionally, so a backend that
     * short-circuited — {@code gh already provided by the system
     * (/opt/homebrew/bin/gh), outside any Skill Manager home}, no {@code brew}
     * invoked, nothing written into this home — still prints
     * {@code ✓ cli: gh [brew] installed for <unit>}. Inheriting that verbatim
     * would put "the command succeeded, therefore the artifact exists" back
     * into the console of the one verb whose whole thesis is that those are
     * different claims. So a non-event is reported as a NO-OP, with no
     * {@code CliInstalled} fact and nothing added to the {@code N installed}
     * rollup, and {@code BuildCommand} names it beside the verdict it measured
     * afterwards. Left alone in {@code runCliInstall} deliberately: that is
     * {@code install}'s path, its console contract is not this ticket's, and
     * changing it here would be a second claim about a line nobody asked me to
     * move.
     */
    /**
     * #409: mark {@code dep}'s lock row {@code provided = "system"} when that is
     * what the disk says now, touching nothing else on the row. Best effort: a
     * row that cannot be rewritten keeps its earlier claim and is reported the
     * way it was before.
     */
    private void recordSystemProvided(dev.skillmanager.model.CliDependency dep) {
        try {
            if (!CliLock.PROVIDED_SYSTEM.equals(
                    dev.skillmanager.lock.CliInstallRecorder.provenance(dep, store))) return;
            CliLock lock = CliLock.load(store);
            CliLock.Entry row = lock.get(dep.backend(),
                    dev.skillmanager.lock.RequestedVersion.of(dep).tool());
            if (row == null || row.providedBySystem()) return;
            lock.put(row.withProvided(CliLock.PROVIDED_SYSTEM));
            lock.save(store);
        } catch (Exception err) {
            Log.warn("cli: %s is provided by the system, but its lock row was not marked: %s",
                    dep.name(), err.getMessage());
        }
    }

    private EffectReceipt rebuildCliArtifact(SkillEffect.RebuildCliArtifact e) {
        try {
            // MRC-17 (#496): a mono-repo's pinned runner is recorded under the
            // repository's own lock key. Rebuilt through the generic path it
            // would be written to the package's shared row, where two
            // mono-repos' pins overwrite each other.
            if (dev.skillmanager.repo.BuildRunner.isRunnerOf(store, e.unitName(), e.dep())) {
                dev.skillmanager.repo.BuildRunner.View runner = dev.skillmanager.repo.BuildRunner
                        .view(store, e.unitName()).orElseThrow();
                dev.skillmanager.repo.BuildRunner.installRunner(store, e.unitName(), runner.build(), true);
                return EffectReceipt.ok(e, new ContextFact.CliInstalled(
                        e.unitName(), e.dep().name(), e.dep().backend()));
            }
            dev.skillmanager.cli.installer.InstallerRegistry registry =
                    new dev.skillmanager.cli.installer.InstallerRegistry();
            // HIS-7. A REBUILD is the one moment this home has a reason to own
            // the artifact — the agent changed the unit — so an inherited link
            // into the parent store is replaced here and nowhere else. On the
            // sync path the same link is left alone, because building what
            // nobody changed is waste and deleting it defeats the sharing
            // `ChildHomeMaterializer.mirrorExistingShim` exists to provide.
            //
            // Without this the producer's `cat > "$SKILL_MANAGER_BIN_DIR/<n>"`
            // FOLLOWS the link and writes the PARENT's file, with this home's
            // absolute paths in it. Measured on the operator's root home twice.
            // #428 R4: stale requesters are dropped first, so they cannot hold
            // this rebuild back as shared-pin holdouts.
            CliInstallRecorder.pruneStaleRequesters(store, e.unitName(), e.dep());
            Path inherited = dev.skillmanager.cli.installer.InstallerRegistry
                    .takeOwnershipOfShim(e.dep(), store);
            dev.skillmanager.cli.installer.InstallOutcome outcome;
            try {
                outcome = registry.installOne(e.dep(), store, e.unitName(), e.force());
            } finally {
                // Deleting and then failing would leave the home with no tool
                // where a working parent-owned one stood.
                dev.skillmanager.cli.installer.InstallerRegistry
                        .restoreForeignShim(e.dep(), store, inherited);
            }
            if (outcome != null && !outcome.isEvent()) {
                // SKIPPED, so BuildCommand can tell a no-op from a rebuild
                // without sniffing a summary string, and no CliInstalled fact,
                // so neither the per-item line nor the `N installed` rollup
                // claims work that did not happen.
                //
                // AND NO LOCK WRITE. Re-recording a fingerprint for an artifact
                // the backend just declined to produce would make the home
                // claim MORE than it holds — which is the mis-recorded-`binary`
                // defect this run is reporting, committed one layer deeper by
                // the command written to report it.
                //
                // #409: the one thing that IS recorded is the narrower claim.
                // When the system satisfied the dep, the row says so, so the
                // shim this verb was asked to rebuild stops being expected in
                // bin/cli -- otherwise `artifacts stale` names it again on the
                // next read and no verb can ever clear it.
                recordSystemProvided(e.dep());
                return EffectReceipt.skipped(e,
                        e.artifactId() + ": the " + e.dep().backend() + " backend reported the "
                                + "dependency already satisfied and wrote nothing into this home");
            }
            try {
                CliLock lock = CliLock.load(store);
                dev.skillmanager.lock.CliInstallRecorder.record(
                        lock, registry, e.dep(), store, e.unitName());
                lock.save(store);
            } catch (Exception lockErr) {
                // Loud, and NOT swallowed into an ok receipt: an artifact whose
                // row did not get rewritten is one this home cannot decide next
                // time, which is the state `build` exists to leave behind.
                return EffectReceipt.partial(e,
                        List.of(new ContextFact.CliInstalled(e.unitName(), e.dep().name(),
                                e.dep().backend())),
                        e.artifactId() + " rebuilt, but its lock row was not rewritten: "
                                + lockErr.getMessage());
            }
            return EffectReceipt.ok(e,
                    new ContextFact.CliInstalled(e.unitName(), e.dep().name(), e.dep().backend()));
        } catch (dev.skillmanager.cli.installer.CliRefusedException refused) {
            // #428 R3/R5: build goes through the same shared-pin guard as
            // sync. FAILED is build's existing "did not rebuild" (exit 1, and
            // FAILED in --json); the CliRefused fact says it was a refusal.
            return EffectReceipt.failed(e,
                    List.of(ContextFact.CliRefused.of(refused)), refused.getMessage());
        } catch (Exception ex) {
            return EffectReceipt.failed(e,
                    List.of(new ContextFact.CliInstallFailed(e.unitName(), e.dep().name(),
                            ex.getMessage())),
                    ex.getMessage());
        }
    }

    /**
     * ARTI-06: {@code build}'s policy gate. Same {@link PolicyGate} decision as
     * {@link #checkInstallPolicyGate}, taken from the selected dependencies
     * because {@code build} has neither a resolved graph nor an install plan —
     * see {@link SkillEffect.CheckBuildPolicyGate} for why reusing that handler
     * would have produced a gate that always reported {@code skipped}.
     */
    private EffectReceipt checkBuildPolicyGate(SkillEffect.CheckBuildPolicyGate e,
                                               EffectContext ctx) {
        if (e.deps().isEmpty()) return EffectReceipt.skipped(e, "nothing to build");
        try {
            Policy policy = Policy.load(ctx.store());
            // The one categorization line a CLI rebuild produces, spelled the
            // way PlanBuilder.categorize spells it so PolicyGate sees the
            // identical input it sees on an install.
            List<String> categorization = List.of("! CLI");
            List<dev.skillmanager.policy.PolicyGate.Category> violations =
                    dev.skillmanager.policy.PolicyGate.violations(categorization,
                            policy.install());
            if (violations.isEmpty()) return EffectReceipt.ok(e);

            String msg = dev.skillmanager.policy.PolicyGate.formatViolationMessage(violations);
            if (e.yes()) {
                Log.error("%s", msg);
                return EffectReceipt.okAndHalt(e, msg,
                        new ContextFact.HaltWithExitCode(5, "policy.install gate rejected --yes"));
            }
            if (System.console() == null) {
                Log.error("build needs interactive confirmation but no TTY is attached");
                Log.error("%s", msg);
                return EffectReceipt.okAndHalt(e, "no TTY for policy confirmation",
                        new ContextFact.HaltWithExitCode(5, "policy.install gate without TTY"));
            }
            System.out.println();
            System.out.println("build will rerun installs in these gated categories:");
            for (var c : violations) System.out.println("  ! " + c.name());
            // Named, because "! CLI" does not say that a skill-script install is
            // arbitrary shell from the unit — which is what the operator is
            // being asked about.
            for (dev.skillmanager.model.CliDependency dep : e.deps()) {
                System.out.println("    [" + dep.backend() + "] " + dep.name()
                        + ("skill-script".equals(dep.backend())
                                ? "  — runs shell shipped by the unit" : ""));
            }
            System.out.println();
            System.out.print("proceed? [y/N] ");
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(System.in));
            String line = r.readLine();
            if (line == null || !line.trim().equalsIgnoreCase("y")) {
                Log.warn("build aborted at policy gate");
                return EffectReceipt.okAndHalt(e, "user rejected at policy gate",
                        new ContextFact.HaltWithExitCode(6, "user said no at prompt"));
            }
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private static Skill singleMcpSkill(String unitName, McpDependency dep) {
        return new Skill(unitName, unitName, null,
                List.of(), List.of(), List.of(dep),
                java.util.Map.of(), "", null);
    }

    private EffectReceipt registerMcpServer(SkillEffect.RegisterMcpServer e, EffectContext ctx) {
        if (e.gateway() == null) {
            return EffectReceipt.skipped(e, "no gateway configured");
        }
        if (!new GatewayClient(e.gateway()).ping()) {
            try {
                ctx.addError(e.unitName(), InstalledUnit.ErrorKind.GATEWAY_UNAVAILABLE,
                        "gateway at " + e.gateway().baseUrl() + " unreachable");
            } catch (IOException io) {
                Log.warn("could not record gateway-unavailable for %s: %s", e.unitName(), io.getMessage());
            }
            return EffectReceipt.skipped(e, "gateway unreachable");
        }
        try {
            McpWriter writer = new McpWriter(e.gateway(), ctx.store());
            // Synthesize a single-dep skill so registerAll has exactly one
            // server to register. No on-disk unit lookup — works the same
            // whether unitName names a skill (skills/<n>) or a plugin
            // (plugins/<n>).
            Skill solo = singleMcpSkill(e.unitName(), e.dep());
            List<InstallResult> results = writer.registerAll(List.of(solo));
            List<ContextFact> facts = new ArrayList<>();
            int errored = 0;
            for (InstallResult r : results) {
                if (InstallResult.Status.ERROR.code.equals(r.status())) {
                    ctx.addError(e.unitName(), InstalledUnit.ErrorKind.MCP_REGISTRATION_FAILED,
                            r.serverId() + ": " + r.message());
                    facts.add(new ContextFact.McpServerRegistrationFailed(e.unitName(), r));
                    errored++;
                } else {
                    facts.add(new ContextFact.McpServerRegistered(e.unitName(), r));
                }
            }
            if (errored == 0) ctx.clearError(e.unitName(), InstalledUnit.ErrorKind.MCP_REGISTRATION_FAILED);
            return errored == 0
                    ? EffectReceipt.ok(e, facts)
                    : EffectReceipt.partial(e, facts, "register failed");
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    // --------------------------------------------------- store / agent removal

    private EffectReceipt removeFromStore(SkillEffect.RemoveUnitFromStore e, EffectContext ctx) {
        // MRC-10: a mono-repo member's unit directory is a path INSIDE its
        // repository's checkout. Deleting it would delete tracked files of a
        // repository other members share; the commands refuse first, and this
        // is the same refusal for any program that did not ask them.
        if (dev.skillmanager.store.UnitLocator.isMemberName(e.unitName())) {
            return EffectReceipt.failed(e, e.unitName() + " is a member of mono-repo "
                    + dev.skillmanager.store.UnitLocator.repoOf(e.unitName())
                    + " and is not removed apart from it");
        }
        // MRC-17 (#496): a mono-repo's "unit directory" is its CHECKOUT, a git
        // repository: for a project placement the developer's own working
        // tree, for a link the parent home's. This effect deletes a directory
        // and knows nothing of branches, worktrees or unpushed commits, so it
        // never removes one. The commands refused first; this is the same
        // refusal for a program built without asking them.
        if (e.kind() == dev.skillmanager.model.UnitKind.REPO
                || dev.skillmanager.store.MonoRepos.isInstalled(ctx.store(), e.unitName())) {
            return EffectReceipt.failed(e, e.unitName() + " is a mono-repo: its checkout is a git "
                    + "repository and is removed only by `skill-manager repo release "
                    + e.unitName() + "` (or uninstall/remove), which checks what would be lost "
                    + "(MonoRepoCustody). Nothing was removed");
        }
        try {
            Path dir = ctx.store().unitDir(e.unitName(), e.kind());
            if (!java.nio.file.Files.exists(dir)) return EffectReceipt.skipped(e, "not in store");
            dev.skillmanager.shared.util.Fs.deleteRecursive(dir);
            // The checkout kept for a unit installed from a repository
            // subdirectory (MRC-6) goes with it. Never fatal: it is a cache.
            try {
                dev.skillmanager.source.UnitRepo.discard(ctx.store(), e.unitName(), e.kind());
            } catch (Exception ignored) {}
            try { ctx.sourceStore().delete(e.unitName()); } catch (Exception ignored) {}
            ctx.invalidate();
            return EffectReceipt.ok(e, new ContextFact.SkillRemovedFromStore(e.unitName()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt pruneCliIfOrphan(SkillEffect.PruneCliIfOrphan e, EffectContext ctx) {
        try {
            CliDependencyCleaner.pruneIfOrphan(ctx.store(), e.unitName(), e.dep());
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    /**
     * Write the ledger while the unit being removed is still describable.
     *
     * <p>Never fatal, and a failure here does not fail the removal — it means
     * the prune below finds no row and refuses to delete, which is the
     * conservative direction. Losing a removal because an index could not be
     * written would be the expensive one.
     */
    private EffectReceipt recordArtifactLedger(SkillEffect.RecordArtifactLedger e,
                                               EffectContext ctx) {
        try {
            ArtifactLedger.of(ArtifactIndex.of(ctx.store()).artifacts()).save(ctx.store());
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            Log.warn("could not record the artifact ledger before removal (%s) — orphaned "
                    + "artifacts will be kept rather than guessed at", ex.getMessage());
            return EffectReceipt.ok(e);
        }
    }

    private EffectReceipt pruneOrphanArtifacts(SkillEffect.PruneOrphanArtifacts e,
                                               EffectContext ctx) {
        try {
            ArtifactPrune.Plan plan = ArtifactPrune.of(ctx.store(), List.of(e.unitName()),
                    e.knownOutputs());
            List<String> pruned = ArtifactPrune.apply(ctx.store(), plan);
            for (ArtifactPrune.Step step : plan.refusals()) {
                Log.warn("kept %s — %s", step.id(), step.reason());
            }
            if (!pruned.isEmpty()) {
                Log.ok("pruned %d orphaned artifact(s) of %s: %s",
                        pruned.size(), e.unitName(), String.join(", ", pruned));
            }
            // OHV-3 (d): a ledger this removal created goes with it, when it
            // adds nothing the home cannot derive.
            if (e.discardLedgerIfCreated()) ArtifactPrune.discardCreatedLedger(ctx.store());
            return EffectReceipt.ok(e);
        } catch (Exception ex) {
            // A removal that succeeded and left an orphan is a smaller failure
            // than a removal reported as failed after it removed the unit.
            Log.warn("could not prune %s's orphaned artifacts (%s) — "
                    + "`skill-manager artifacts prune` catches up", e.unitName(), ex.getMessage());
            return EffectReceipt.ok(e);
        }
    }

    private EffectReceipt unlinkAgentMcpEntry(SkillEffect.UnlinkAgentMcpEntry e) {
        try {
            Agent agent = Agent.byId(e.agentId());
            new McpWriter(e.gateway()).removeAgentEntry(agent);
            return EffectReceipt.ok(e, new ContextFact.AgentMcpEntryRemoved(e.agentId()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    private EffectReceipt unlinkAgentUnit(SkillEffect.UnlinkAgentUnit e) {
        // Routed through the matching Projector — same strategy as
        // SyncAgents.apply, just inverted. Synthesize a transient
        // AgentUnit so planProjection can pick the right target dir.
        AgentUnit u = unitForUnlink(e.unitName(), e.kind());
        for (dev.skillmanager.project.Projector proj :
                dev.skillmanager.project.ProjectorRegistry.defaultRegistry().projectors()) {
            if (!proj.agentId().equalsIgnoreCase(e.agentId())) continue;
            try {
                List<dev.skillmanager.project.Projection> ps = proj.planProjection(u, store);
                if (ps.isEmpty()) {
                    return EffectReceipt.skipped(e, "no projection for kind " + e.kind() + " on " + proj.agentId());
                }
                boolean anyPresent = false;
                for (dev.skillmanager.project.Projection p : ps) {
                    if (java.nio.file.Files.exists(p.target(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            || java.nio.file.Files.isSymbolicLink(p.target())) {
                        anyPresent = true;
                        proj.remove(p);
                    }
                }
                if (!anyPresent) return EffectReceipt.skipped(e, "not present");
                return EffectReceipt.ok(e, new ContextFact.AgentSkillUnlinked(e.agentId(), e.unitName()));
            } catch (Exception ex) {
                return EffectReceipt.partial(e, "unlink failed",
                        new ContextFact.AgentSkillUnlinkFailed(e.agentId(), e.unitName(), ex.getMessage()));
            }
        }
        return EffectReceipt.skipped(e, "no projector for agent " + e.agentId());
    }

    /**
     * Synthesize a transient {@link AgentUnit} carrying just the name +
     * kind needed for {@link dev.skillmanager.project.Projector#planProjection}.
     * Avoids forcing a disk re-parse for a unit we're about to unlink —
     * the projector only reads the kind from the unit interface.
     */
    private static AgentUnit unitForUnlink(String name, dev.skillmanager.model.UnitKind kind) {
        return switch (kind) {
            case SKILL -> new Skill(name, name, null,
                    List.of(), List.of(), List.of(),
                    java.util.Map.of(), "", null).asUnit();
            case PLUGIN -> new dev.skillmanager.model.PluginUnit(
                    name, null, name,
                    List.of(), List.of(), List.of(), List.of(),
                    java.util.Map.of(), List.of(), null);
            case DOC, HARNESS, REPO -> throw new IllegalStateException(
                    "doc-repos and harness templates do not project into agent dirs — "
                            + "no projector unlink path");
        };
    }

    // ---------------------------------------------------------- scaffolding

    private EffectReceipt scaffoldSkill(SkillEffect.ScaffoldSkill e) {
        return writeScaffold(e, e.dir(), e.skillName(), e.files());
    }

    private EffectReceipt scaffoldPlugin(SkillEffect.ScaffoldPlugin e) {
        return writeScaffold(e, e.dir(), e.pluginName(), e.files());
    }

    /**
     * Shared scaffold-writer for {@link SkillEffect.ScaffoldSkill} and
     * {@link SkillEffect.ScaffoldPlugin}. Creates parent dirs for each
     * file in the map (so {@code "skills/.gitkeep"} works), and writes
     * the rendered content as-is.
     */
    private EffectReceipt writeScaffold(SkillEffect effect, Path dir, String name,
                                         java.util.Map<String, String> files) {
        try {
            dev.skillmanager.shared.util.Fs.ensureDir(dir);
            for (var entry : files.entrySet()) {
                Path target = dir.resolve(entry.getKey());
                dev.skillmanager.shared.util.Fs.ensureDir(target.getParent());
                java.nio.file.Files.writeString(target, entry.getValue());
            }
            return EffectReceipt.ok(effect, new ContextFact.SkillScaffolded(name, dir.toString()));
        } catch (Exception ex) {
            return EffectReceipt.failed(effect, ex.getMessage());
        }
    }

    private EffectReceipt initializePolicy(SkillEffect.InitializePolicy e, EffectContext ctx) {
        try {
            Policy.writeDefaultIfMissing(ctx.store());
            Path path = ctx.store().root().resolve("policy.toml");
            return EffectReceipt.ok(e, new ContextFact.PolicyInitialized(path.toString()));
        } catch (Exception ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
    }

    // -------------------------------------------------------- error report

    private EffectReceipt loadOutstandingErrors(SkillEffect.LoadOutstandingErrors e, EffectContext ctx) {
        List<ContextFact> facts = new ArrayList<>();
        try {
            var listed = ctx.store().listInstalledUnits();
            facts.addAll(ctx.unitReadProblemFacts(listed.problems()));
            for (AgentUnit u : listed.units()) {
                ctx.source(u.name()).ifPresent(src -> {
                    if (!src.hasErrors()) return;
                    for (InstalledUnit.UnitError err : src.errors()) {
                        facts.add(new ContextFact.OutstandingError(u.name(), err.kind(), err.message()));
                    }
                });
            }
            return EffectReceipt.ok(e, facts);
        } catch (Exception ex) {
            return EffectReceipt.failed(e, facts, ex.getMessage());
        }
    }

    // ============================================================ bindings (ticket 49)

    private EffectReceipt createBinding(SkillEffect.CreateBinding e, EffectContext ctx) {
        Binding b = e.binding();
        try {
            BindingStore bs = ctx.bindingStore();
            ProjectionLedger cur = bs.read(b.unitName());
            bs.write(cur.withBinding(b));
            return EffectReceipt.ok(e, new ContextFact.BindingCreated(
                    b.unitName(), b.bindingId(),
                    b.targetRoot() == null ? null : b.targetRoot().toString(),
                    b.subElement()));
        } catch (IOException io) {
            return EffectReceipt.failed(e, "could not write binding ledger for "
                    + b.unitName() + ": " + io.getMessage());
        }
    }

    private EffectReceipt removeBinding(SkillEffect.RemoveBinding e, EffectContext ctx) {
        try {
            BindingStore bs = ctx.bindingStore();
            ProjectionLedger cur = bs.read(e.unitName());
            if (cur.findById(e.bindingId()).isEmpty()) {
                return EffectReceipt.skipped(e, "no binding " + e.bindingId() + " for " + e.unitName());
            }
            bs.write(cur.withoutBinding(e.bindingId()));
            return EffectReceipt.ok(e, new ContextFact.BindingRemoved(e.unitName(), e.bindingId()));
        } catch (IOException io) {
            return EffectReceipt.failed(e, "could not update binding ledger for "
                    + e.unitName() + ": " + io.getMessage());
        }
    }

    private EffectReceipt materializeProjection(SkillEffect.MaterializeProjection e) {
        Projection p = e.projection();
        try {
            switch (p.kind()) {
                case SYMLINK -> {
                    var skipped = applyConflictPolicy(p.destPath(), e.conflictPolicy());
                    if (skipped) {
                        return EffectReceipt.ok(e, new ContextFact.ProjectionSkippedConflict(
                                p.bindingId(), p.destPath().toString()));
                    }
                    java.nio.file.Files.createDirectories(p.destPath().getParent());
                    try {
                        java.nio.file.Files.createSymbolicLink(p.destPath(), p.sourcePath());
                    } catch (java.nio.file.FileAlreadyExistsException fae) {
                        // ERROR policy + race; or RENAME_EXISTING but the rename projection
                        // didn't run first (planner shape bug). Surface explicitly.
                        return EffectReceipt.failed(e, "destination exists: " + p.destPath());
                    } catch (UnsupportedOperationException | IOException sym) {
                        // FS refuses symlinks → recursive copy fallback.
                        dev.skillmanager.shared.util.Fs.copyRecursive(p.sourcePath(), p.destPath());
                    }
                }
                case COPY -> {
                    var skipped = applyConflictPolicy(p.destPath(), e.conflictPolicy());
                    if (skipped) {
                        return EffectReceipt.ok(e, new ContextFact.ProjectionSkippedConflict(
                                p.bindingId(), p.destPath().toString()));
                    }
                    java.nio.file.Files.createDirectories(p.destPath().getParent());
                    dev.skillmanager.shared.util.Fs.copyRecursive(p.sourcePath(), p.destPath());
                }
                case RENAMED_ORIGINAL_BACKUP -> {
                    // Move the existing file at backupOf to destPath (the
                    // backup location). The planner emits this BEFORE the
                    // SYMLINK / COPY for the same binding so the SYMLINK
                    // step sees an empty destination.
                    java.nio.file.Path original = java.nio.file.Path.of(p.backupOf());
                    if (!java.nio.file.Files.exists(original)) {
                        // Nothing to back up — the planner saw something at
                        // plan time but it's gone now. Skip the rename;
                        // primary projection will see an empty dest.
                        return EffectReceipt.skipped(e,
                                "no original to back up at " + original);
                    }
                    java.nio.file.Files.createDirectories(p.destPath().getParent());
                    java.nio.file.Files.move(original, p.destPath());
                }
                case MANAGED_COPY -> {
                    var skipped = applyConflictPolicy(p.destPath(), e.conflictPolicy());
                    if (skipped) {
                        return EffectReceipt.ok(e, new ContextFact.ProjectionSkippedConflict(
                                p.bindingId(), p.destPath().toString()));
                    }
                    java.nio.file.Files.createDirectories(p.destPath().getParent());
                    // Bytes-only copy — no recursive walk (managed-copy is
                    // one file). The binder set boundHash at plan time
                    // against the source bytes; we don't recompute here
                    // (the source hasn't moved between plan and apply).
                    java.nio.file.Files.copy(p.sourcePath(), p.destPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                case IMPORT_DIRECTIVE -> {
                    // For IMPORT_DIRECTIVE, sourcePath holds the relative
                    // @-import path (stored as a Path purely for record
                    // homogeneity); destPath is the markdown file to edit.
                    // Conflict policy doesn't apply — the section editor
                    // is idempotent and merges into existing content.
                    String line = "@" + p.sourcePath().toString();
                    java.nio.file.Path md = p.destPath();
                    java.nio.file.Files.createDirectories(md.getParent());
                    String current = java.nio.file.Files.exists(md)
                            ? java.nio.file.Files.readString(md)
                            : "";
                    String next = dev.skillmanager.bindings.ManagedImports.upsertLine(current, line);
                    java.nio.file.Files.writeString(md, next);
                }
            }
            return EffectReceipt.ok(e, new ContextFact.ProjectionMaterialized(
                    p.bindingId(), p.destPath().toString(), p.kind().name()));
        } catch (IOException io) {
            return EffectReceipt.failed(e, "could not materialize projection at "
                    + p.destPath() + ": " + io.getMessage());
        }
    }

    /**
     * Apply the {@link ConflictPolicy} to {@code destPath}. Returns
     * {@code true} if the projection should be skipped entirely
     * ({@link ConflictPolicy#SKIP} when {@code destPath} is occupied).
     */
    private boolean applyConflictPolicy(java.nio.file.Path destPath, ConflictPolicy policy) throws IOException {
        if (!java.nio.file.Files.exists(destPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        switch (policy) {
            case ERROR -> throw new IOException("destination already exists: " + destPath);
            case RENAME_EXISTING -> {
                // The planner should have emitted a RENAMED_ORIGINAL_BACKUP
                // before us, which already moved the dest aside. If we
                // still see something here, fall through to ERROR so the
                // ledger doesn't get out of sync.
                throw new IOException(
                        "destination still occupied after RENAME_EXISTING — "
                        + "planner did not emit a backup projection: " + destPath);
            }
            case SKIP -> { return true; }
            case OVERWRITE -> {
                if (java.nio.file.Files.isDirectory(destPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    dev.skillmanager.shared.util.Fs.deleteRecursive(destPath);
                } else {
                    java.nio.file.Files.delete(destPath);
                }
                return false;
            }
        }
        return false;
    }

    private EffectReceipt unmaterializeProjection(SkillEffect.UnmaterializeProjection e) {
        Projection p = e.projection();
        try {
            reverseProjection(p);
            return EffectReceipt.ok(e, new ContextFact.ProjectionUnmaterialized(
                    p.bindingId(), p.destPath().toString(), p.kind().name()));
        } catch (IOException io) {
            // Failures fail forward — log and move on so a partial rollback
            // doesn't block the rest of the teardown.
            Log.warn("unmaterialize %s at %s: %s", p.kind(), p.destPath(), io.getMessage());
            return EffectReceipt.ok(e, new ContextFact.ProjectionUnmaterialized(
                    p.bindingId(), p.destPath().toString(), p.kind().name()));
        }
    }

    /**
     * Default-agent binding id is deterministic — {@code default:<agentId>:<unitName>}.
     * Re-running install / sync against the same (agent, unit) replaces
     * the existing record instead of accumulating duplicates.
     */
    public static String defaultBindingId(String agentId, String unitName) {
        return DEFAULT_BINDING_PREFIX + agentId + ":" + unitName;
    }

    private static final String DEFAULT_BINDING_PREFIX = "default:";

    /**
     * Whether {@code bindingId} names a {@link BindingSource#DEFAULT_AGENT}
     * row — the implicit projection {@code install} and {@code sync} derive
     * from the ACTIVE home's own agent roots.
     *
     * <p>Read off the id rather than off a {@code Binding} because the undo
     * path ({@code UnmaterializeProjection} → {@link #reverseProjection}) is
     * handed a bare {@link Projection}, and the id is the only provenance a
     * projection already carries. The format is not incidental — it is the
     * deterministic id {@link #defaultBindingId} constructs so a re-run
     * replaces a row rather than accumulating duplicates — but the literal now
     * has one spelling instead of being re-derived by a caller that could
     * drift from it.
     *
     * <p>The distinction is load-bearing: it separates the one row class that
     * may never name another home from the classes that legitimately do. See
     * {@code ProjectionOwnership.foreignAgentTree}.
     */
    public static boolean isDefaultAgentBindingId(String bindingId) {
        return bindingId != null && bindingId.startsWith(DEFAULT_BINDING_PREFIX);
    }

    /**
     * Build a {@link BindingSource#DEFAULT_AGENT} Binding from a
     * projector's planned entries and persist it into the per-unit
     * ledger. Called from the SyncAgents handler after the
     * projector's {@code apply} has succeeded; one binding per
     * (agent, unit) pair, each carrying SYMLINK projections for
     * every entry the projector planned.
     */
    private void recordDefaultAgentBinding(EffectContext ctx,
                                           dev.skillmanager.project.Projector proj,
                                           AgentUnit unit,
                                           List<dev.skillmanager.project.Projection> entries) {
        if (entries.isEmpty()) return;
        String bindingId = defaultBindingId(proj.agentId(), unit.name());
        // Pick a reasonable targetRoot: the projector's containing dir
        // for this unit's kind. Skills land under skillsDir(); plugins
        // under pluginsDir(). Same projector strategy used at materialize.
        java.nio.file.Path targetRoot = switch (unit.kind()) {
            case SKILL -> proj.skillsDir();
            case PLUGIN -> proj.pluginsDir();
            case DOC, HARNESS, REPO -> throw new IllegalStateException(
                    "doc-repos and harness templates never reach SyncAgents — "
                            + "they don't project into agent dirs");
        };
        List<Projection> ledgerProjections = new ArrayList<>(entries.size());
        for (dev.skillmanager.project.Projection e : entries) {
            ledgerProjections.add(new Projection(
                    bindingId, e.source(), e.target(), ProjectionKind.SYMLINK, null));
        }
        Binding b = new Binding(
                bindingId,
                unit.name(),
                unit.kind(),
                null,                                       // subElement: whole-unit binding
                targetRoot,
                ConflictPolicy.ERROR,
                BindingStore.nowIso(),
                dev.skillmanager.bindings.BindingSource.DEFAULT_AGENT,
                ledgerProjections);
        try {
            BindingStore bs = ctx.bindingStore();
            ProjectionLedger cur = bs.read(unit.name());
            bs.write(cur.withBinding(b));
        } catch (IOException io) {
            // Don't fail SyncAgents over a ledger write — the projection
            // already succeeded. Surface as a warning so the reconciler
            // can backfill later.
            Log.warn("could not record default-agent binding for %s on %s: %s",
                    unit.name(), proj.agentId(), io.getMessage());
        }
    }

    private EffectReceipt syncDocRepo(SkillEffect.SyncDocRepo e, EffectContext ctx) {
        // DocSync.run is the pure logic — walks the ledger, applies the
        // four-state matrix, reapplies IMPORT_DIRECTIVE rows. The
        // handler maps each Action into a typed ContextFact so the
        // renderer treats doc-repo sync uniformly with the rest of the
        // post-update tail.
        dev.skillmanager.bindings.DocSync.Outcome out =
                dev.skillmanager.bindings.DocSync.run(ctx.store(), e.unitName(), e.force());
        List<ContextFact> facts = new ArrayList<>(out.actions().size());
        for (var a : out.actions()) {
            ContextFact.DocBindingSynced.Severity sev = switch (a.severity()) {
                case INFO -> ContextFact.DocBindingSynced.Severity.INFO;
                case WARN -> ContextFact.DocBindingSynced.Severity.WARN;
                case ERROR -> ContextFact.DocBindingSynced.Severity.ERROR;
            };
            facts.add(new ContextFact.DocBindingSynced(
                    a.unitName(), a.bindingId(), a.subElement(),
                    a.description(), sev));
        }
        if (out.errors() > 0) {
            return EffectReceipt.partial(e, facts,
                    out.errors() + " binding(s) errored, " + out.warnings() + " warning(s)");
        }
        return EffectReceipt.ok(e, facts);
    }

    private EffectReceipt syncHarness(SkillEffect.SyncHarness e, EffectContext ctx) {
        // Reconcile a harness instance: re-run the planner, replace
        // ledger rows in place (stable ids — withBinding overwrites),
        // re-materialize each projection (OVERWRITE policy on the
        // planned bindings), and tear down any ledger rows that the
        // new plan no longer contains.
        java.util.List<ContextFact> facts = new java.util.ArrayList<>();
        try {
            dev.skillmanager.model.HarnessUnit harness;
            try {
                harness = dev.skillmanager.model.HarnessParser.load(
                        ctx.store().unitDir(e.harnessName(),
                                dev.skillmanager.model.UnitKind.HARNESS));
            } catch (IOException io) {
                return EffectReceipt.failed(e,
                        "could not load harness template " + e.harnessName() + ": " + io.getMessage());
            }
            java.nio.file.Path sandboxRoot = ctx.store().harnessesDir()
                    .resolve(dev.skillmanager.commands.HarnessCommand.INSTANCES_DIR);
            // Read the resolved paths from the per-instance lock file
            // the instantiator wrote. Falls back to the sandbox-subdir
            // defaults when missing (covers instances that predate the
            // lock file or were created with the old API).
            var lock = dev.skillmanager.bindings.HarnessInstanceLock.read(sandboxRoot, e.instanceId(), ctx.store().root());
            java.nio.file.Path instanceDir = sandboxRoot.resolve(e.instanceId());
            java.nio.file.Path claudeConfigDir = lock.map(
                    dev.skillmanager.bindings.HarnessInstanceLock::claudeConfigDir)
                    .orElse(instanceDir.resolve("claude"));
            java.nio.file.Path codexHome = lock.map(
                    dev.skillmanager.bindings.HarnessInstanceLock::codexHome)
                    .orElse(instanceDir.resolve("codex"));
            java.nio.file.Path geminiHome = lock.map(
                    dev.skillmanager.bindings.HarnessInstanceLock::geminiHome)
                    .orElse(instanceDir.resolve("gemini"));
            java.nio.file.Path projectDir = lock.map(
                    dev.skillmanager.bindings.HarnessInstanceLock::projectDir)
                    .orElse(instanceDir);
            dev.skillmanager.bindings.HarnessInstantiator.Plan plan =
                    dev.skillmanager.bindings.HarnessInstantiator.plan(
                            harness, e.instanceId(),
                            claudeConfigDir, codexHome, geminiHome, projectDir,
                            ctx.store());

            java.util.Set<String> plannedIds = new java.util.LinkedHashSet<>();
            for (var b : plan.bindings()) plannedIds.add(b.bindingId());

            // 1) Apply each planned binding (idempotent: same id replaces).
            BindingStore bs = ctx.bindingStore();
            for (var b : plan.bindings()) {
                ProjectionLedger cur = bs.read(b.unitName());
                boolean isNew = cur.findById(b.bindingId()).isEmpty();
                for (Projection p : b.projections()) {
                    try {
                        applyProjectionOverwrite(p);
                    } catch (IOException io) {
                        facts.add(new ContextFact.HarnessBindingSynced(
                                e.harnessName(), e.instanceId(), b.bindingId(),
                                b.unitName(), ContextFact.HarnessBindingSynced.Action.FAILED,
                                "materialize failed at " + p.destPath() + ": " + io.getMessage()));
                    }
                }
                bs.write(cur.withBinding(b));
                facts.add(new ContextFact.HarnessBindingSynced(
                        e.harnessName(), e.instanceId(), b.bindingId(), b.unitName(),
                        isNew ? ContextFact.HarnessBindingSynced.Action.APPLIED
                              : ContextFact.HarnessBindingSynced.Action.UPGRADED,
                        b.bindingId()));
            }

            // 2) Tear down orphan harness:<instanceId>:* bindings.
            String prefix = "harness:" + e.instanceId() + ":";
            for (var existing : bs.listAll()) {
                if (!existing.bindingId().startsWith(prefix)) continue;
                if (plannedIds.contains(existing.bindingId())) continue;
                java.util.List<Projection> projs = new java.util.ArrayList<>(existing.projections());
                java.util.Collections.reverse(projs);
                for (Projection p : projs) {
                    try { reverseProjection(p); } catch (IOException ignored) {}
                }
                ProjectionLedger cur = bs.read(existing.unitName());
                bs.write(cur.withoutBinding(existing.bindingId()));
                facts.add(new ContextFact.HarnessBindingSynced(
                        e.harnessName(), e.instanceId(), existing.bindingId(),
                        existing.unitName(), ContextFact.HarnessBindingSynced.Action.REMOVED,
                        "no longer referenced by template"));
            }

            // 3) Record the template this pass instantiated against.
            //
            // This is the write the whole "re-running is the only way to learn
            // whether the template moved" problem turns on. The projections
            // above were just rewritten with OVERWRITE regardless of whether
            // anything changed; from here on the instance CARRIES the digest of
            // what it was made from, so the question can be asked instead of
            // re-answered by doing the work. An instance that predates the
            // field gets its first real fingerprint here rather than a guessed
            // grade.
            recordHarnessTemplateFingerprint(sandboxRoot, e, lock, plan.templateFingerprint(),
                    claudeConfigDir, codexHome, geminiHome, projectDir, ctx.store().root());

            return EffectReceipt.ok(e, facts);
        } catch (IOException io) {
            return EffectReceipt.failed(e, facts, "sync-harness failed: " + io.getMessage());
        }
    }

    /**
     * Write the instance lock back with the template fingerprint this sync
     * planned against, keeping every path and the original {@code createdAt}.
     *
     * <p>Reconstructing the lock rather than editing one is deliberate for the
     * instances that have none: an instance created before the lock file
     * existed still has a sandbox dir and still gets synced, and it should come
     * out of this pass with the same record a fresh instantiation writes. The
     * paths used are the ones the plan actually ran with — the resolved values
     * above, which fall back to the sandbox defaults exactly as the planner
     * did, so the record and the plan can never describe different layouts.
     *
     * <p>Failure is a warning, never an error: this file is evidence about the
     * instance, not an input to materializing it, and a sync that projected
     * every binding correctly must not report failure because a record could
     * not be updated.
     */
    private void recordHarnessTemplateFingerprint(
            java.nio.file.Path sandboxRoot, SkillEffect.SyncHarness e,
            java.util.Optional<dev.skillmanager.bindings.HarnessInstanceLock> previous,
            dev.skillmanager.lock.Fingerprint fingerprint,
            java.nio.file.Path claudeConfigDir, java.nio.file.Path codexHome,
            java.nio.file.Path geminiHome, java.nio.file.Path projectDir,
            java.nio.file.Path homeRoot) {
        try {
            String createdAt = previous
                    .map(dev.skillmanager.bindings.HarnessInstanceLock::createdAt)
                    .orElseGet(dev.skillmanager.bindings.BindingStore::nowIso);
            new dev.skillmanager.bindings.HarnessInstanceLock(
                    e.harnessName(), e.instanceId(),
                    claudeConfigDir, codexHome, geminiHome, projectDir, createdAt)
                    .withTemplateFingerprint(fingerprint)
                    .write(sandboxRoot, homeRoot);
        } catch (IOException io) {
            Log.warn("could not record the template fingerprint for harness instance %s: %s",
                    e.instanceId(), io.getMessage());
        }
    }

    /**
     * Materialize one projection with {@link
     * dev.skillmanager.bindings.ConflictPolicy#OVERWRITE} semantics —
     * used by SyncHarness to refresh existing instance bindings.
     * Pulled out of {@link #materializeProjection} so the
     * reconcile path doesn't have to construct fake effects.
     */
    private void applyProjectionOverwrite(Projection p) throws IOException {
        switch (p.kind()) {
            case SYMLINK -> {
                if (java.nio.file.Files.exists(p.destPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    if (java.nio.file.Files.isDirectory(p.destPath(),
                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            && !java.nio.file.Files.isSymbolicLink(p.destPath())) {
                        dev.skillmanager.shared.util.Fs.deleteRecursive(p.destPath());
                    } else {
                        java.nio.file.Files.delete(p.destPath());
                    }
                }
                java.nio.file.Files.createDirectories(p.destPath().getParent());
                try {
                    java.nio.file.Files.createSymbolicLink(p.destPath(), p.sourcePath());
                } catch (UnsupportedOperationException | IOException sym) {
                    dev.skillmanager.shared.util.Fs.copyRecursive(p.sourcePath(), p.destPath());
                }
            }
            case COPY -> {
                if (java.nio.file.Files.exists(p.destPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    dev.skillmanager.shared.util.Fs.deleteRecursive(p.destPath());
                }
                java.nio.file.Files.createDirectories(p.destPath().getParent());
                dev.skillmanager.shared.util.Fs.copyRecursive(p.sourcePath(), p.destPath());
            }
            case MANAGED_COPY -> {
                java.nio.file.Files.createDirectories(p.destPath().getParent());
                java.nio.file.Files.copy(p.sourcePath(), p.destPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            case IMPORT_DIRECTIVE -> {
                String line = "@" + p.sourcePath().toString();
                java.nio.file.Path md = p.destPath();
                java.nio.file.Files.createDirectories(md.getParent());
                String current = java.nio.file.Files.exists(md)
                        ? java.nio.file.Files.readString(md)
                        : "";
                String next = dev.skillmanager.bindings.ManagedImports.upsertLine(current, line);
                java.nio.file.Files.writeString(md, next);
            }
            case RENAMED_ORIGINAL_BACKUP -> {
                // Harness rebinds don't produce RENAMED_ORIGINAL_BACKUP
                // projections (instances use OVERWRITE policy) — this
                // arm exists for switch exhaustiveness only.
                throw new IllegalStateException(
                        "RENAMED_ORIGINAL_BACKUP not expected in harness sync flow");
            }
        }
    }

    /**
     * After deleting a {@link ProjectionKind#MANAGED_COPY} file, walk
     * up the {@code docs/agents/} → {@code docs/} chain and delete
     * any segment we own that is now empty. Stops at the first
     * non-owned dir, the first non-empty dir, or the filesystem
     * root — never deletes arbitrary user dirs.
     *
     * <p>"Owned" is identified by the segment basename: {@code agents}
     * (the conventional subdir under {@link DocRepoBinder#DOCS_SUBDIR})
     * and {@code docs} (its parent). A project that put real content
     * in a sibling under {@code <root>/docs/} keeps it — we only
     * delete dirs that are empty.
     */
    private static void pruneOwnedEmptyDocsDirs(java.nio.file.Path dir) {
        try {
            if (dir == null) return;
            // First the docs/agents/ dir itself.
            if ("agents".equals(dir.getFileName().toString())
                    && java.nio.file.Files.isDirectory(dir)
                    && isEmptyDir(dir)) {
                java.nio.file.Files.delete(dir);
                java.nio.file.Path parent = dir.getParent();
                if (parent != null
                        && "docs".equals(parent.getFileName().toString())
                        && java.nio.file.Files.isDirectory(parent)
                        && isEmptyDir(parent)) {
                    java.nio.file.Files.delete(parent);
                }
            }
        } catch (IOException ignored) {
            // Best-effort prune — a failed cleanup is not a failure of
            // the unbind. The next operation in this directory will
            // either succeed against the empty stub or surface its own
            // error.
        }
    }

    private static boolean isEmptyDir(java.nio.file.Path dir) throws IOException {
        try (java.util.stream.Stream<java.nio.file.Path> s = java.nio.file.Files.list(dir)) {
            return s.findFirst().isEmpty();
        }
    }

    /**
     * Package-private so {@link Executor#applyCompensation} can drive
     * the same dispatch.
     */
    static void reverseProjection(Projection p) throws IOException {
        switch (p.kind()) {
            case SYMLINK, COPY -> {
                // Through the shared entitlement check, not a raw delete. A
                // ledger row is a claim that skill-manager put something at
                // destPath, and a claim is not evidence: `BindingBackfill`
                // adopted any existing path at a projection target into the
                // ledger, so this arm deleted hand-authored directories
                // believing it was removing its own symlink. The rule is the
                // same one the projectors apply on the way in — a symlink, or
                // a tree the source still holds, and nothing else.
                // clearRecorded, not clear: this arm is replaying a stored row,
                // which may have been written by another home and copied here.
                // See ProjectionOwnership.foreignAgentTree — an uninstall in a
                // copied home deleted three of the source home's global agent
                // links through exactly this call. Issue #145.
                dev.skillmanager.project.ProjectionOwnership.clearRecorded(
                        "unproject", p.bindingId(), p.destPath(), p.sourcePath());
            }
            case RENAMED_ORIGINAL_BACKUP -> {
                // Move the backup at destPath back to its original location (backupOf).
                java.nio.file.Path original = java.nio.file.Path.of(p.backupOf());
                if (!java.nio.file.Files.exists(p.destPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    // Backup already gone — nothing to restore.
                    return;
                }
                java.nio.file.Files.createDirectories(original.getParent());
                java.nio.file.Files.move(p.destPath(), original,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            case MANAGED_COPY -> {
                // Plain delete — the tracked-copy bytes are skill-manager-
                // owned at the moment of unmaterialize. Callers that want
                // to preserve local edits use `unbind --keep-content`
                // (a higher-level surface that drops the ledger row
                // without emitting this effect).
                if (java.nio.file.Files.exists(p.destPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    java.nio.file.Files.delete(p.destPath());
                }
                // Prune the docs/agents/ dir (and its docs/ parent) if
                // they're now empty — those dirs are owned by the
                // doc-repo binder (see DocRepoBinder.DOCS_SUBDIR), so
                // leaving an empty stub behind would litter the
                // project tree. We only prune the segments we own —
                // never walk past "docs" toward the project root.
                pruneOwnedEmptyDocsDirs(p.destPath().getParent());
            }
            case IMPORT_DIRECTIVE -> {
                String line = "@" + p.sourcePath().toString();
                java.nio.file.Path md = p.destPath();
                if (!java.nio.file.Files.exists(md)) return;
                String current = java.nio.file.Files.readString(md);
                String next = dev.skillmanager.bindings.ManagedImports.removeLine(current, line);
                if (next.isEmpty()) {
                    // Section was the only content; remove the file rather
                    // than leave an empty stub.
                    java.nio.file.Files.delete(md);
                } else {
                    java.nio.file.Files.writeString(md, next);
                }
            }
        }
    }
}
