package dev.skillmanager.effects;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.McpDependency;
import dev.skillmanager.model.Skill;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prints what would happen without touching the filesystem, gateway, or
 * registry. Returns OK receipts so the decoder produces a normal report
 * but no facts (the decoder can detect dry-run by checking
 * {@code receipt.facts().get("dryRun")}).
 *
 * <p>For {@link #runStaged}, callers supply a {@link SkillStore} so the
 * stage-2 builder can read pre-merge live state. The dry-run still does
 * not mutate anything; reads through the store are read-only.
 */
public final class DryRunInterpreter implements ProgramInterpreter {

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private final dev.skillmanager.store.SkillStore store;
    private final boolean json;

    public DryRunInterpreter() { this(null); }

    public DryRunInterpreter(dev.skillmanager.store.SkillStore store) {
        this(store, false);
    }

    public DryRunInterpreter(dev.skillmanager.store.SkillStore store, boolean json) {
        this.store = store;
        this.json = json;
    }

    @Override
    public <R> R run(Program<R> program) {
        if (json) {
            List<EffectReceipt> receipts = dryRunReceipts(program);
            printJson(program.operationId(), receipts);
            return program.decoder().decode(receipts);
        }
        System.out.println();
        System.out.println("DRY RUN — no changes will be made");
        System.out.println("operation: " + program.operationId());
        List<EffectReceipt> receipts = describeProgram(program, 0);
        System.out.println();
        return program.decoder().decode(receipts);
    }

    @Override
    public <R> R runStaged(StagedProgram<R> staged) {
        if (json) {
            List<EffectReceipt> all = new ArrayList<>();
            all.addAll(dryRunReceipts(staged.stage1()));
            Program<?> stage2 = dryRunStage2(staged);
            if (stage2 != null) all.addAll(dryRunReceipts(stage2));
            printJson(staged.operationId(), all);
            return staged.decoder().decode(all);
        }
        System.out.println();
        System.out.println("DRY RUN — no changes will be made");
        System.out.println("operation: " + staged.operationId());
        // Stage 2 is built from a live EffectContext; in dry-run we still
        // build it so the user sees the shape, but it sees the *pre*-stage-1
        // store (stage 1's effects haven't actually run). For sync this
        // means stage 2 enumerates references known before the merge
        // would have landed — same blind spot dry-run already had.
        List<EffectReceipt> all = new ArrayList<>();
        all.addAll(describeProgram(staged.stage1(), 0));
        Program<?> stage2;
        if (store == null) {
            Log.warn("dry-run: no store supplied — stage 2 hidden in --dry-run; pass a store to DryRunInterpreter to enable");
            stage2 = null;
        } else {
            EffectContext bridgeCtx = new EffectContext(store, null);
            try {
                stage2 = staged.stage2().apply(bridgeCtx);
            } catch (Exception ex) {
                Log.warn("dry-run: stage 2 builder failed (%s) — printing stage 1 only", ex.getMessage());
                stage2 = null;
            }
        }
        if (stage2 != null) {
            all.addAll(describeProgram(stage2, all.size()));
        }
        System.out.println();
        return staged.decoder().decode(all);
    }

    private Program<?> dryRunStage2(StagedProgram<?> staged) {
        if (store == null) return null;
        try {
            return staged.stage2().apply(new EffectContext(store, null));
        } catch (Exception ignored) {
            return null;
        }
    }

    private List<EffectReceipt> dryRunReceipts(Program<?> program) {
        List<EffectReceipt> receipts = new ArrayList<>();
        for (SkillEffect effect : program.effects()) {
            receipts.add(EffectReceipt.ok(effect, new ContextFact.DryRun()));
        }
        for (SkillEffect effect : program.alwaysAfter()) {
            if (effect instanceof SkillEffect.CleanupResolvedGraph c && c.graph() != null) {
                try { c.graph().cleanup(); } catch (Exception ignored) {}
            }
            receipts.add(EffectReceipt.ok(effect, new ContextFact.DryRun()));
        }
        return receipts;
    }

    private void printJson(String operationId, List<EffectReceipt> receipts) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("dryRun", true);
        root.put("operation", operationId);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (EffectReceipt receipt : receipts) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("effect", receipt.effect().getClass().getSimpleName());
            row.put("status", receipt.status().name());
            row.put("continuation", receipt.continuation().name());
            row.put("errorMessage", receipt.errorMessage());
            List<Map<String, Object>> facts = new ArrayList<>();
            for (ContextFact fact : receipt.facts()) {
                Map<String, Object> factRow = new LinkedHashMap<>();
                factRow.put("type", fact.getClass().getSimpleName());
                facts.add(factRow);
            }
            row.put("facts", facts);
            rows.add(row);
        }
        root.put("receipts", rows);
        try {
            System.out.println(JSON.writeValueAsString(root));
        } catch (IOException io) {
            Log.warn("failed to emit dry-run JSON: %s", io.getMessage());
        }
    }

    private List<EffectReceipt> describeProgram(Program<?> program, int startIdx) {
        System.out.println("effects (" + program.effects().size() + "):");
        List<EffectReceipt> receipts = new ArrayList<>();
        int i = startIdx;
        for (SkillEffect effect : program.effects()) {
            describe(++i, effect);
            receipts.add(EffectReceipt.ok(effect, new ContextFact.DryRun()));
        }
        if (!program.alwaysAfter().isEmpty()) {
            System.out.println("alwaysAfter (" + program.alwaysAfter().size() + "):");
            for (SkillEffect effect : program.alwaysAfter()) {
                describe(++i, effect);
                // CleanupResolvedGraph removes the resolver's staged temp
                // dirs. The resolver ran before the dry-run gate (it has
                // to — the program is built from the graph), so without
                // actually executing the cleanup we'd leak temp dirs on
                // every dry-run.
                if (effect instanceof SkillEffect.CleanupResolvedGraph c && c.graph() != null) {
                    try { c.graph().cleanup(); } catch (Exception ignored) {}
                }
                receipts.add(EffectReceipt.ok(effect, new ContextFact.DryRun()));
            }
        }
        return receipts;
    }

    private static void describe(int n, SkillEffect effect) {
        switch (effect) {
            case SkillEffect.EnsureGateway e ->
                    Log.step("[%d] ensure gateway running at %s", n,
                            e.gateway() == null ? "<none>" : e.gateway().baseUrl());
            case SkillEffect.CommitUnitsToStore e ->
                    Log.step("[%d] commit %s unit(s) to store", n,
                            e.graph() == null ? "resolved" : Integer.toString(e.graph().resolved().size()));
            case SkillEffect.RecordAuditPlan e ->
                    Log.step("[%d] append audit entry (verb=%s, targets=%d)", n, e.verb(),
                            e.targets().size());
            case SkillEffect.RecordSourceProvenance e ->
                    Log.step("[%d] write installed/<name>.json for %s unit(s)", n,
                            e.graph() == null ? "resolved" : Integer.toString(e.graph().resolved().size()));
            case SkillEffect.OnboardUnit e ->
                    Log.step("[%d] onboard missing installed-record for %s (%s)",
                            n, e.unit().name(), e.unit().kind());
            case SkillEffect.InstallTools e ->
                    Log.step("[%d] install runtime tools (uv/npm/docker/brew) for %d unit(s)",
                            n, e.units().size());
            case SkillEffect.InstallCli e ->
                    Log.step("[%d] install CLI deps for %d unit(s)%s%s", n, e.units().size(),
                            e.forceScripts()
                                    ? " (force-scripts: " + forceScope(e.forceScriptUnitNames()) + ")"
                                    : "",
                            e.outOfScopeUnits().isEmpty()
                                    ? ""
                                    : " (" + e.outOfScopeUnits().size() + " other unit(s) left alone)");
            case SkillEffect.RegisterMcp e -> {
                Log.step("[%d] register MCP deps with %s", n,
                        e.gateway() == null ? "<none>" : e.gateway().baseUrl());
                for (AgentUnit u : e.units()) {
                    for (McpDependency d : u.mcpDependencies()) {
                        System.out.println("       - " + u.name() + " → " + d.name() + " (" + d.defaultScope() + ")");
                    }
                }
            }
            case SkillEffect.UnregisterMcpOrphan e ->
                    Log.step("[%d] unregister orphan MCP server %s", n, e.serverId());
            case SkillEffect.UnregisterMcpOrphans e ->
                    Log.step("[%d] diff snapshot vs live and unregister orphans", n);
            case SkillEffect.SyncAgents e ->
                    Log.step("[%d] sync agents over %d unit(s)", n, e.units().size());
            case SkillEffect.RefreshHarnessPlugins e ->
                    Log.step("[%d] refresh harness plugin marketplace (reinstall=%d, uninstall=%d, left alone=%d)",
                            n, e.reinstall().size(), e.uninstall().size(), e.outOfScope().size());
            case SkillEffect.SyncGit e ->
                    Log.step("[%d] git-sync %s (kind=%s, installSource=%s, gitLatest=%s, merge=%s%s)",
                            n, e.unitName(), e.kind(), e.installSource(), e.gitLatest(), e.merge(),
                            e.pin() == null ? "" : ", pin=" + (e.pin().sha() != null ? e.pin().sha() : e.pin().ref())
                                    + (e.pin().ref() != null ? " ref=" + e.pin().ref() : "")
                                    + (e.pin().origin() != null ? " origin=" + e.pin().origin() : ""));
            case SkillEffect.AddUnitError e ->
                    Log.step("[%d] add error %s on %s: %s", n, e.kind(), e.unitName(), e.message());
            case SkillEffect.ClearUnitError e ->
                    Log.step("[%d] clear error %s on %s", n, e.kind(), e.unitName());
            case SkillEffect.ValidateAndClearError e ->
                    Log.step("[%d] validate-and-clear error %s on %s", n, e.kind(), e.unitName());
            case SkillEffect.StopGateway e ->
                    Log.step("[%d] stop gateway at %s", n,
                            e.gateway() == null ? "<none>" : e.gateway().baseUrl());
            case SkillEffect.ConfigureGateway e ->
                    Log.step("[%d] persist gateway URL = %s", n, e.url());
            case SkillEffect.SetupPackageManagerRuntime e ->
                    Log.step("[%d] setup PM runtime: %d tool(s)", n, e.tools().size());
            case SkillEffect.InstallPackageManager e ->
                    Log.step("[%d] install package manager %s@%s", n, e.pm().id,
                            e.version() == null ? e.pm().defaultVersion : e.version());
            case SkillEffect.EnsureTool e ->
                    Log.step("[%d] ensure tool %s (missingOnPath=%s)", n,
                            e.tool().id(), e.missingOnPath());
            case SkillEffect.RunCliInstall e ->
                    Log.step("[%d] cli-install %s [%s] %s%s", n,
                            e.unitName(), e.dep().backend(), e.dep().name(),
                            e.forceScripts() ? " (force-scripts)" : "");
            case SkillEffect.RegisterMcpServer e ->
                    Log.step("[%d] register mcp server %s for %s",
                            n, e.dep().name(), e.unitName());
            case SkillEffect.RemoveUnitFromStore e ->
                    Log.step("[%d] remove %s (%s) from store", n, e.unitName(), e.kind());
            case SkillEffect.PruneCliIfOrphan e ->
                    Log.step("[%d] prune CLI dep for %s if orphan [%s] %s", n,
                            e.unitName(), e.dep().backend(), e.dep().name());
            case SkillEffect.RecordArtifactLedger e ->
                    Log.step("[%d] record the artifact ledger before removing", n);
            case SkillEffect.PruneOrphanArtifacts e ->
                    Log.step("[%d] prune %s's artifacts that nothing else claims", n, e.unitName());
            case SkillEffect.UnlinkAgentUnit e ->
                    Log.step("[%d] unlink %s (%s) from agent %s", n, e.unitName(), e.kind(), e.agentId());
            case SkillEffect.UnlinkAgentMcpEntry e ->
                    Log.step("[%d] remove virtual-mcp-gateway entry from agent %s", n, e.agentId());
            case SkillEffect.ScaffoldPlugin e ->
                    Log.step("[%d] scaffold plugin %s into %s (%d file(s))",
                            n, e.pluginName(), e.dir(), e.files().size());
            case SkillEffect.ScaffoldSkill e ->
                    Log.step("[%d] scaffold skill %s into %s", n, e.skillName(), e.dir());
            case SkillEffect.InitializePolicy e ->
                    Log.step("[%d] initialize policy.toml if missing", n);
            case SkillEffect.UpdateUnitsLock e ->
                    Log.step("[%d] write units.lock.toml (%d unit(s)) → %s",
                            n, e.target().units().size(), e.path());
            case SkillEffect.LoadOutstandingErrors e ->
                    Log.step("[%d] load outstanding errors", n);
            case SkillEffect.SnapshotMcpDeps e ->
                    Log.step("[%d] snapshot pre-mutation MCP deps", n);
            case SkillEffect.RejectIfAlreadyInstalled e ->
                    Log.step("[%d] reject if %s already installed", n, e.unitName());
            case SkillEffect.RejectIfTopLevelInstalled e ->
                    Log.step("[%d] reject if top-level resolved unit already installed", n);
            case SkillEffect.RejectContainedNameCollision e ->
                    Log.step("[%d] reject if a contained skill name is already claimed", n);
            case SkillEffect.RetireSupersededUnits e ->
                    Log.step("[%d] retire the units this upgrade supersedes", n);
            case SkillEffect.CheckInstallPolicyGate e ->
                    Log.step("[%d] check install policy gate (yes=%s)", n, e.yes());
            case SkillEffect.CheckBuildPolicyGate e ->
                    Log.step("[%d] check build policy gate over %d dep(s) (yes=%s)",
                            n, e.deps().size(), e.yes());
            // Names the ARTIFACT first: a dry run of `build` is read by somebody
            // deciding whether the plan covers the thing they asked about, and
            // "[pip] pytest" does not say `cli-shim:pip/pytest` to that reader.
            case SkillEffect.RebuildCliArtifact e ->
                    Log.step("[%d] rebuild %s via [%s] %s declared by %s%s", n,
                            e.artifactId(), e.dep().backend(), e.dep().name(), e.unitName(),
                            e.force() ? " (force)" : "");
            case SkillEffect.BuildInstallPlan e ->
                    Log.step("[%d] build install plan over %s skill(s)%s", n,
                            e.graph() == null ? "resolved" : Integer.toString(e.graph().resolved().size()),
                            e.forceScripts()
                                    ? " (force-scripts: " + forceScope(e.forceScriptUnitNames()) + ")"
                                    : "");
            case SkillEffect.RunInstallPlan e ->
                    Log.step("[%d] expand + run install plan (gateway=%s)",
                            n, e.gateway() == null ? "<none>" : e.gateway().baseUrl());
            case SkillEffect.CleanupResolvedGraph e ->
                    Log.step("[%d] cleanup staged graph (%s skill(s))", n,
                            e.graph() == null ? "resolved" : Integer.toString(e.graph().resolved().size()));
            case SkillEffect.PrintInstalledSummary e ->
                    Log.step("[%d] print INSTALLED summary for %s skill(s)", n,
                            e.graph() == null ? "resolved" : Integer.toString(e.graph().resolved().size()));
            case SkillEffect.SyncFromLocalDir e ->
                    Log.step("[%d] sync %s from %s (merge=%s, yes=%s)",
                            n, e.skillName(), e.fromDir(), e.merge(), e.yes());
            case SkillEffect.BuildResolveGraphFromSource e ->
                    Log.step("[%d] resolve graph from source %s%s", n,
                            e.source(),
                            e.version() == null || e.version().isBlank() ? "" : "@" + e.version());
            case SkillEffect.BuildResolveGraphFromBundledSkills e ->
                    Log.step("[%d] resolve graph from %d bundled skill spec(s) (installRoot=%s)",
                            n, e.bundledSkills().size(),
                            e.installRoot() == null ? "<github>" : e.installRoot().toString());
            case SkillEffect.BuildResolveGraphFromUnmetReferences e ->
                    Log.step("[%d] resolve graph from unmet references in %d live skill(s)",
                            n, e.liveSkills().size());
            case SkillEffect.ReportUnitReadProblems e ->
                    Log.step("[%d] report %d installed unit read problem(s)", n, e.problems().size());
            case SkillEffect.ValidateMarkdownImports e ->
                    Log.step("[%d] validate markdown skill-imports for %s unit(s)", n,
                            e.unitNames() == null ? "resolved" : Integer.toString(e.unitNames().size()));
            case SkillEffect.CreateBinding e ->
                    Log.step("[%d] create binding %s for %s → %s%s",
                            n, e.binding().bindingId(), e.binding().unitName(),
                            e.binding().targetRoot(),
                            e.binding().subElement() == null ? "" : " (" + e.binding().subElement() + ")");
            case SkillEffect.RemoveBinding e ->
                    Log.step("[%d] remove binding %s from %s", n, e.bindingId(), e.unitName());
            case SkillEffect.MaterializeProjection e ->
                    Log.step("[%d] materialize %s projection → %s (policy=%s)",
                            n, e.projection().kind(), e.projection().destPath(), e.conflictPolicy());
            case SkillEffect.UnmaterializeProjection e ->
                    Log.step("[%d] unmaterialize %s projection at %s",
                            n, e.projection().kind(), e.projection().destPath());
            case SkillEffect.SyncDocRepo e ->
                    Log.step("[%d] doc-repo sync %s (force=%s)", n, e.unitName(), e.force());
            case SkillEffect.SyncHarness e ->
                    Log.step("[%d] harness sync %s instance=%s", n,
                            e.harnessName(), e.instanceId());
            case SkillEffect.RunWta e ->
                    Log.step("[%d] wta %s", n, String.join(" ", e.argv()));
            case SkillEffect.SyncClaimingProjects e ->
                    Log.step("[%d] sync %d unit(s)' claiming project(s)",
                            n, e.unitNames().size());
        }
    }

    private static String forceScope(java.util.List<String> unitNames) {
        if (unitNames == null || unitNames.isEmpty()) return "all";
        return String.join(", ", unitNames);
    }
}
