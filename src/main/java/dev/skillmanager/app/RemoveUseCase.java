package dev.skillmanager.app;

import dev.skillmanager.agent.Agent;
import dev.skillmanager.bindings.Binding;
import dev.skillmanager.bindings.BindingStore;
import dev.skillmanager.bindings.ChildHomeRegistry;
import dev.skillmanager.bindings.Projection;
import dev.skillmanager.bindings.ProjectionLedger;
import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.Program;
import dev.skillmanager.effects.SkillEffect;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.McpDependency;
import dev.skillmanager.model.PluginParser;
import dev.skillmanager.model.PluginUnit;
import dev.skillmanager.model.Skill;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.project.SkillProjectLockStore;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Effect program for {@code remove} and {@code uninstall}: optional
 * gateway preflight, the per-(agent, skill) unlinks, the store delete,
 * and orphan MCP unregisters. The two commands differ only in which
 * agents to unlink and whether to skip the gateway entirely.
 */
public final class RemoveUseCase {

    private RemoveUseCase() {}

    public record Report(
            boolean removed,
            List<String> unlinkedAgents,
            List<String> unregisteredOrphans,
            int errorCount) {

        public static Report empty() { return new Report(false, List.of(), List.of(), 0); }
    }

    /**
     * @param agentsToUnlink  agent ids to unlink from. Empty = none. {@code null} = all known agents.
     * @param unregisterMcp   {@code true} to compute orphans and emit unregister effects.
     */
    public static Program<Report> buildProgram(SkillStore store, GatewayConfig gw,
                                               String skillName,
                                               List<String> agentsToUnlink,
                                               boolean unregisterMcp) throws IOException {
        return buildProgram(store, gw, skillName, agentsToUnlink, unregisterMcp, false);
    }

    /**
     * @param agentsToUnlink  agent ids to unlink from. Empty = none. {@code null} = all known agents.
     * @param unregisterMcp   {@code true} to compute orphans and emit unregister effects.
     * @param pruneCliOrphans {@code true} to prune orphaned managed CLI deps after the unit is removed.
     */
    public static Program<Report> buildProgram(SkillStore store, GatewayConfig gw,
                                               String skillName,
                                               List<String> agentsToUnlink,
                                               boolean unregisterMcp,
                                               boolean pruneCliOrphans) throws IOException {
        List<String> projectClaimers = new SkillProjectLockStore(store).projectsClaiming(skillName);
        if (!projectClaimers.isEmpty()) {
            throw new IOException("unit " + skillName + " is claimed by skill project(s): "
                    + String.join(", ", projectClaimers)
                    + " (remove the project lock/binding first)");
        }
        List<String> childHomeClaimers = new ChildHomeRegistry(store).childHomesClaiming(skillName);
        if (!childHomeClaimers.isEmpty()) {
            throw new IOException("unit " + skillName + " is claimed by child skill-manager home(s): "
                    + String.join(", ", childHomeClaimers)
                    + " (remove the child home first)");
        }
        List<SkillEffect> effects = new ArrayList<>();

        // Recover the unit's kind from its installed-record. Defaults to
        // SKILL when unknown — for legacy records that predate ticket 03's
        // unitKind field, that's what they were anyway.
        UnitKind kind = new UnitStore(store)
                .read(skillName)
                .map(InstalledUnit::unitKind)
                .orElse(UnitKind.SKILL);

        // Snapshot MCP deps BEFORE the remove so we can compute orphans
        // against the post-remove store list. Plugin uninstall has to
        // re-walk the on-disk plugin (plugin.json + skill-manager-plugin.toml +
        // every contained skill's skill-manager.toml) to recover the
        // effective dep set — without this, MCP servers declared by a
        // contained skill leak on uninstall (the surface store.load(name)
        // exposes for plugins is just the plugin manifest, not the unioned
        // contents). PluginUnit#mcpDependencies is already unioned at parse
        // time, so once we reload via PluginParser the dep set is complete.
        List<McpDependency> removedDeps = recoverEffectiveMcpDeps(store, skillName, kind);
        List<CliDependency> removedCliDeps = pruneCliOrphans
                ? recoverEffectiveCliDeps(store, skillName, kind)
                : List.of();

        if (unregisterMcp) effects.addAll(ResolveContextUseCase.preflight(gw, true));

        // ARTI-08. FIRST, while the unit is still there to be described.
        //
        // The reverse walk at the end deletes only what the ledger recorded,
        // and most of what it has to reach is knowable only from records this
        // program is about to delete: `cache/skill-script-<unit>-<tool>/` is
        // credited to its unit by containment from the shim that runs out of
        // it, and `PruneCliIfOrphan` below removes that shim. Recording after
        // the removal would produce a ledger that has forgotten exactly the
        // rows the prune needs, and a prune with no row deletes nothing.
        if (pruneCliOrphans) effects.add(new SkillEffect.RecordArtifactLedger());

        // Walk the projection ledger — tear down every binding the unit
        // owns (DEFAULT_AGENT projections AND any user-created EXPLICIT
        // bindings to custom roots). When the ledger is empty (legacy
        // installs that predate ticket 49, or pre-migration state), fall
        // back to the per-agent UnlinkAgentUnit sweep so the existing
        // contract still holds.
        ProjectionLedger ledger = new BindingStore(store).read(skillName);
        if (!ledger.bindings().isEmpty()) {
            for (Binding b : ledger.bindings()) {
                // Reverse projections in LIFO order — SYMLINK first,
                // RENAMED_ORIGINAL_BACKUP last so the original
                // destination contents land back where they started.
                List<Projection> reversed = new ArrayList<>(b.projections());
                java.util.Collections.reverse(reversed);
                for (Projection p : reversed) {
                    effects.add(new SkillEffect.UnmaterializeProjection(p));
                }
                effects.add(new SkillEffect.RemoveBinding(skillName, b.bindingId()));
            }
        } else if (kind != UnitKind.DOC && kind != UnitKind.HARNESS) {
            // Legacy unlink path only applies to skills and plugins —
            // doc-repos and harness templates don't project into agent
            // dirs and have nothing for UnlinkAgentUnit to remove. A
            // doc-repo / harness with an empty ledger is just an
            // installed-but-unbound unit; uninstall removes the store
            // entry below and we're done.
            List<String> agents = agentsToUnlink == null
                    ? Agent.all().stream().map(Agent::id).toList()
                    : agentsToUnlink;
            for (String agentId : agents) {
                effects.add(new SkillEffect.UnlinkAgentUnit(agentId, skillName, kind));
            }
        }

        effects.add(new SkillEffect.RemoveUnitFromStore(skillName, kind));

        for (CliDependency dep : removedCliDeps) {
            effects.add(new SkillEffect.PruneCliIfOrphan(skillName, dep));
        }

        // And AFTER, because "orphan" is a statement about what is still
        // installed and the answer changes on the line above. This is the half
        // PruneCliIfOrphan cannot reach: it removes the lock claim and the
        // DECLARED BINARY, and there is no skill-script branch in
        // CliDependencyCleaner.removeArtifacts at all, so the tree the install
        // actually wrote — and the venv under it — has outlived every uninstall
        // this program has ever run (skill-manager#104).
        // Gated on the same flag PruneCliIfOrphan is, and for the same reason:
        // `remove` is the lower-level verb that deliberately leaves CLI
        // artifacts and lock rows alone, and `uninstall` is the one that tears
        // them down. A prune that ran under both would make the two verbs
        // differ only in which artifacts they forgot to remove.
        //
        // OHV-3 (b): the outputs are captured NOW, at program build, while the
        // unit is still installed and every projection's destination is still
        // derivable. The ledger keeps no external path, so after the removal
        // this snapshot is the only thing that can prove an agent-side link is
        // gone — and a row is reaped only when it proves exactly that.
        //
        // OHV-3 (d), the owner's decision on #292: whether the home HAD a
        // ledger is read here, at program build — before RecordArtifactLedger
        // above can write one. Absent now means the ledger present after the
        // prune is this removal's own, and it goes again if it adds nothing.
        // Decided from the file's presence, never from a timestamp.
        if (pruneCliOrphans) {
            boolean hadLedger = java.nio.file.Files.isRegularFile(
                    dev.skillmanager.artifacts.ArtifactLedger.file(store));
            effects.add(new SkillEffect.PruneOrphanArtifacts(skillName,
                    dev.skillmanager.artifacts.ArtifactPrune.outputsOf(store, skillName),
                    !hadLedger));
        }

        // Plugin marketplace + harness CLI cleanup. Skip for skills —
        // the marketplace only catalogs plugins. For plugins, regenerate
        // the marketplace.json (skill is already gone from the store
        // listing by this effect's execution time) and tell each
        // available harness CLI to drop its record.
        if (kind == UnitKind.PLUGIN) {
            effects.add(SkillEffect.RefreshHarnessPlugins.removing(skillName));
        }

        // Lock flip — drop the row for this unit. Last main effect so
        // any earlier failure leaves the lock untouched.
        java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
        dev.skillmanager.lock.UnitsLock current = dev.skillmanager.lock.UnitsLockReader.read(lockPath);
        dev.skillmanager.lock.UnitsLock target = current.withoutUnit(skillName);
        if (unregisterMcp && !removedDeps.isEmpty()) {
            // Compute orphans against the projected post-remove state by
            // pretending {@code skillName} is gone. Walk every installed
            // unit (skills + plugins) so a surviving plugin claiming the
            // same MCP server keeps it registered — matches the
            // skill-claim path. PluginUnit.mcpDependencies() is already
            // unioned across the plugin-level toml + every contained
            // skill at parse time, so a single read covers all claims.
            Set<String> stillReferenced = new HashSet<>();
            try {
                var listed = store.listInstalledUnits();
                effects.add(new SkillEffect.ReportUnitReadProblems(listed.problems()));
                for (var u : listed.units()) {
                    if (u.name().equals(skillName)) continue;
                    for (McpDependency d : u.mcpDependencies()) stillReferenced.add(d.name());
                }
            } catch (IOException io) {
                // Fall back to skills-only on listing failure — better to
                // miss a plugin claim and emit a wrongly-orphan unregister
                // (which the gateway will reject if still in use) than to
                // skip the orphan sweep entirely and leak a dead server.
                var listed = store.listInstalled();
                effects.add(new SkillEffect.ReportUnitReadProblems(listed.problems()));
                for (Skill s : listed.skills()) {
                    if (s.name().equals(skillName)) continue;
                    for (McpDependency d : s.mcpDependencies()) stillReferenced.add(d.name());
                }
            }
            for (McpDependency d : removedDeps) {
                if (!stillReferenced.contains(d.name())) {
                    effects.add(new SkillEffect.UnregisterMcpOrphan(d.name(), gw));
                }
            }
        }

        // Lock flip lands last — orphan-unregister is the only thing
        // post-commit that could fail (gateway unreachable), and a failed
        // orphan-unregister shouldn't leave the lock claiming the unit
        // is still installed. Executor's RestoreUnitsLock walks back the
        // disk write if anything trailing fails; for now nothing does.
        effects.add(new SkillEffect.UpdateUnitsLock(target, lockPath));

        return new Program<>("remove-" + UUID.randomUUID(), effects, RemoveUseCase::decode);
    }

    /**
     * Re-walk the unit on disk to recover its effective MCP dep set. For
     * SKILL units this is just {@code Skill#mcpDependencies}. For PLUGIN
     * units it's {@link PluginUnit#mcpDependencies} — pre-unioned at parse
     * time across the plugin-level toml + every contained skill's toml.
     *
     * <p>Re-parsing on disk (vs. consulting the installed-record) matters
     * because the record only carries identity + provenance, not the
     * declared deps. The contract for uninstall is "unregister whatever
     * the unit claimed at the moment of uninstall" — that's whatever its
     * on-disk manifests say, after any sync that may have changed them.
     */
    /**
     * What is undone for a mono-repo MEMBER that is leaving its repository's
     * member list, or leaving with the repository (MRC-12, #475): its
     * bindings and agent projection, its plugin registration and its lock
     * row. Deliberately NOT {@link SkillEffect.RemoveUnitFromStore}: a
     * member's directory is a path inside a checkout other members share, and
     * its record is dropped by the reconcile ({@code MonoRepos.restate} or
     * {@code forget}) in one step with the others.
     *
     * @param holdsFlatName whether the member is the unit projected under its
     *                      bare name. When another unit holds that name, the
     *                      agents' entry is that unit's and is left alone.
     */
    public static Program<Report> buildMemberLeaveProgram(SkillStore store, GatewayConfig gw,
                                                          String member, UnitKind kind,
                                                          boolean holdsFlatName) throws IOException {
        List<SkillEffect> effects = new ArrayList<>();
        ProjectionLedger ledger = new BindingStore(store).read(member);
        if (!ledger.bindings().isEmpty()) {
            for (Binding b : ledger.bindings()) {
                List<Projection> reversed = new ArrayList<>(b.projections());
                java.util.Collections.reverse(reversed);
                for (Projection p : reversed) effects.add(new SkillEffect.UnmaterializeProjection(p));
                effects.add(new SkillEffect.RemoveBinding(member, b.bindingId()));
            }
        } else if (holdsFlatName && (kind == UnitKind.SKILL || kind == UnitKind.PLUGIN)) {
            for (Agent agent : Agent.all()) {
                effects.add(new SkillEffect.UnlinkAgentUnit(agent.id(), member, kind));
            }
        }
        if (kind == UnitKind.PLUGIN && holdsFlatName) {
            effects.add(SkillEffect.RefreshHarnessPlugins.removing(member));
        }
        java.nio.file.Path lockPath = dev.skillmanager.lock.UnitsLockReader.defaultPath(store);
        dev.skillmanager.lock.UnitsLock current = dev.skillmanager.lock.UnitsLockReader.read(lockPath);
        effects.add(new SkillEffect.UpdateUnitsLock(current.withoutUnit(member), lockPath));
        return new Program<>("member-leave-" + UUID.randomUUID(), effects, RemoveUseCase::decode);
    }

    static List<McpDependency> recoverEffectiveMcpDeps(SkillStore store, String unitName, UnitKind kind) {
        // Doc-repos and harness templates don't carry MCP deps directly
        // — doc-repos are content, and harness templates carry tool
        // selections referenced by name but don't claim them as their
        // own deps. The MCP server lifetime follows the referenced
        // skills/plugins, not the harness template.
        if (kind == UnitKind.DOC || kind == UnitKind.HARNESS || kind == UnitKind.REPO) return List.of();
        return switch (kind) {
            case DOC, HARNESS, REPO -> List.of();   // unreachable (guarded above) but exhaustive
            case SKILL -> {
                try {
                    yield store.load(unitName).map(Skill::mcpDependencies).orElse(List.of());
                } catch (IOException io) {
                    Log.warn("uninstall: could not parse skill %s — %s", unitName, io.getMessage());
                    yield List.of();
                }
            }
            case PLUGIN -> {
                try {
                    PluginUnit p = PluginParser.load(store.unitDir(unitName, UnitKind.PLUGIN));
                    yield p.mcpDependencies();
                } catch (IOException io) {
                    Log.warn("uninstall: could not parse plugin %s — %s", unitName, io.getMessage());
                    yield List.of();
                }
            }
        };
    }

    /**
     * Re-walk the unit on disk to recover its effective CLI dep set before
     * deleting the unit directory. Mirrors {@link #recoverEffectiveMcpDeps}
     * so plugin-level deps and contained-skill deps are both considered.
     */
    static List<CliDependency> recoverEffectiveCliDeps(SkillStore store, String unitName, UnitKind kind) {
        if (kind == UnitKind.DOC || kind == UnitKind.HARNESS || kind == UnitKind.REPO) return List.of();
        return switch (kind) {
            case DOC, HARNESS, REPO -> List.of();
            case SKILL -> {
                try {
                    yield store.load(unitName).map(Skill::cliDependencies).orElse(List.of());
                } catch (IOException io) {
                    Log.warn("uninstall: could not parse skill %s CLI deps — %s", unitName, io.getMessage());
                    yield List.of();
                }
            }
            case PLUGIN -> {
                try {
                    PluginUnit p = PluginParser.load(store.unitDir(unitName, UnitKind.PLUGIN));
                    yield p.cliDependencies();
                } catch (IOException io) {
                    Log.warn("uninstall: could not parse plugin %s CLI deps — %s", unitName, io.getMessage());
                    yield List.of();
                }
            }
        };
    }

    private static Report decode(List<EffectReceipt> receipts) {
        boolean removed = false;
        List<String> unlinked = new ArrayList<>();
        List<String> orphans = new ArrayList<>();
        int errorCount = 0;
        for (EffectReceipt r : receipts) {
            if (r.status() == EffectStatus.FAILED || r.status() == EffectStatus.PARTIAL) errorCount++;
            for (ContextFact f : r.facts()) {
                switch (f) {
                    case ContextFact.SkillRemovedFromStore ignored -> removed = true;
                    case ContextFact.AgentSkillUnlinked u -> unlinked.add(u.agentId());
                    case ContextFact.OrphanUnregistered o -> orphans.add(o.serverId());
                    default -> {}
                }
            }
        }
        return new Report(removed, unlinked, orphans, errorCount);
    }
}
