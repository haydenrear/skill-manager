package dev.skillmanager.effects;

import dev.skillmanager.cli.installer.ProvisionTally;
import dev.skillmanager.mcp.InstallResult;
import dev.skillmanager.mcp.McpWriter;
import dev.skillmanager.source.InstalledUnit;

/**
 * Typed outcome each effect handler emits on its receipt — replaces the
 * stringly-typed {@code Map<String,Object>} that decoders used to grep.
 *
 * <p>Every fact is a sealed record so decoders, summary printers, and the
 * reconciler all match exhaustively. New outcomes get a new record (and a
 * compile error in every consumer), not a new magic key.
 *
 * <p>Facts are emitted at the granularity the user cares about — for
 * example a {@link AgentSkillSynced} per (agent, skill) pair, not one
 * blob per agent. That keeps the "which skill failed for which agent"
 * answer in the receipts themselves.
 */
public sealed interface ContextFact {

    /** DryRunInterpreter emits this on every effect so decoders can detect dry-run. */
    record DryRun() implements ContextFact {}

    /**
     * Carry a specific process exit code out of a {@link EffectStatus#HALTED}
     * effect. Decoders translate this into the command-level exit code so
     * effects like {@link SkillEffect.CheckInstallPolicyGate} (exit 5/6),
     * {@link SkillEffect.BuildResolveGraphFromSource} (auth → 9, generic
     * fetch → 10), and similar can encode a typed failure mode that
     * persists through the report rather than collapsing into the
     * default "halted" exit.
     */
    record HaltWithExitCode(int code, String reason) implements ContextFact {}

    /**
     * MRC-32: one case of the worktree engine's catalog ({@code wta/catalog/cases.yaml}),
     * met by a wta run. Emitted by {@link dev.skillmanager.wta.WtaEffects} for every case
     * wta reports; the renderer prints it as case id, one-line explanation (the catalog
     * title) and remedy, in text and in {@code --json}.
     *
     * <p>Class, severity, title and exit code are NOT fields: they are the catalog's, read
     * from {@link #wtaCase()}, so a new case needs no change here. In {@code --json} the
     * enum itself is replaced by those catalog fields ({@code id}, {@code class},
     * {@code severity}, {@code exitCode}, {@code title}).
     *
     * @param wtaCase the generated catalog case
     * @param verb    the wta verb that met it
     * @param subject what the case is about (a path, a branch, a store)
     * @param detail  the evidence wta gave
     * @param remedy  the remedy, its placeholders filled in by wta for this subject
     */
    record WtaCaseMet(@com.fasterxml.jackson.annotation.JsonIgnore dev.skillmanager.wta.WtaCase wtaCase,
                      String verb, String subject, String detail, String remedy)
            implements ContextFact {
        @com.fasterxml.jackson.annotation.JsonProperty("id")
        public String id() { return wtaCase.id(); }

        @com.fasterxml.jackson.annotation.JsonProperty("class")
        public String caseClass() { return wtaCase.caseClass().label(); }

        @com.fasterxml.jackson.annotation.JsonProperty("severity")
        public String severity() { return wtaCase.severity().label(); }

        @com.fasterxml.jackson.annotation.JsonProperty("exitCode")
        public int exitCode() { return wtaCase.exitCode(); }

        @com.fasterxml.jackson.annotation.JsonProperty("title")
        public String title() { return wtaCase.title(); }
    }

    // ---- Pre-flight ----
    record GatewayAlreadyRunning() implements ContextFact {}
    record GatewayStarted(String host, int port) implements ContextFact {}
    record GatewayUnreachable(String host) implements ContextFact {}

    // ---- Commit / audit / provenance ----
    /**
     * OUN-13. A plugin's contained skill shares a word with a unit already in
     * this home, and that is legal: they are addressed {@code name} and
     * {@code plugin:name}, so neither shadows the other.
     *
     * <p>Reported rather than refused because one case hiding in it IS wrong
     * — the same unit present twice — and nothing here can tell that from two
     * units that merely share a word.
     */
    record ContainedNameAlsoClaimed(String name, String plugin, String claimant)
            implements ContextFact {}

    record SkillCommitted(String name) implements ContextFact {}
    record CommitRolledBack(String name) implements ContextFact {}
    record AuditRecorded(String verb) implements ContextFact {}
    record ProvenanceRecorded(int count) implements ContextFact {}

    // ---- Onboard (reconciler) ----
    record SkillOnboarded(String skillName, InstalledUnit.Kind kind) implements ContextFact {}

    // ---- Transitives ----
    record TransitiveInstalled(String name) implements ContextFact {}
    /**
     * One transitive resolve in a batch failed. Emitted once per
     * failure so {@link ConsoleProgramRenderer} can list every
     * problem in one run (vs. fail-fast on the first one, which
     * masks the rest).
     *
     * @param coord       the source string we tried to resolve
     *                    (registry name, github:owner/repo, file:..., etc.)
     * @param requestedBy unit that declared this transitive ref —
     *                    null for top-level coords the user passed
     *                    directly on the CLI
     * @param reason      one-line summary of the failure (auth refused,
     *                    not found, network, etc.); the full message
     *                    is on the underlying exception
     */
    record TransitiveFailed(String coord, String requestedBy, String reason) implements ContextFact {}

    /**
     * Summary fact emitted by every {@code BuildResolveGraphFrom*}
     * effect once the resolver has run, so the renderer can show
     * "resolved N skills, M failures" without summing facts itself.
     */
    record GraphResolved(int resolved, int failures) implements ContextFact {}

    /**
     * Onboard's discovery facts. Emitted per bundled-skill decision
     * so the user sees which ones the effect picked up vs skipped.
     */
    record BundledSkillFound(String publishedName, String sourcePath) implements ContextFact {}
    record BundledSkillAlreadyInstalled(String publishedName, String storePath) implements ContextFact {}
    record BundledSkillMissing(String publishedName, String expectedPath) implements ContextFact {}
    record BundledSkillFromGithub(String publishedName, String coord) implements ContextFact {}

    // ---- Tools / CLI deps ----
    //
    // The tally field is ADDITIVE — `skillCount` keeps its name, its position
    // and its meaning, so a --json consumer reading it is unaffected. It
    // exists because these two facts are the only thing the bulk provisioning
    // path (sync / upgrade, through ToolInstallRecorder and
    // CliInstallRecorder) reports to the renderer: until they carried counts
    // the renderer had nothing to say about provisioning, so the backends
    // printed one line per dep themselves and 18 of 26 said "already on PATH".
    record ToolsInstalledFor(int skillCount, ProvisionTally tally) implements ContextFact {
        public ToolsInstalledFor(int skillCount) { this(skillCount, ProvisionTally.EMPTY); }
    }

    record CliInstalledFor(int skillCount, ProvisionTally tally) implements ContextFact {
        public CliInstalledFor(int skillCount) { this(skillCount, ProvisionTally.EMPTY); }
    }

    // ---- MCP gateway ----
    record McpRegistered(String skillName, String serverId) implements ContextFact {}
    record McpRegistrationFailed(String skillName, String serverId, String message) implements ContextFact {}
    record OrphanUnregistered(String serverId) implements ContextFact {}

    // ---- Agents — per-(agent, skill) ----
    record AgentSkillSynced(String agentId, String skillName) implements ContextFact {}
    record AgentSkillSyncFailed(String agentId, String skillName, String message) implements ContextFact {}
    record AgentMcpConfigChanged(String agentId, McpWriter.ConfigChange change, String configPath)
            implements ContextFact {}
    record AgentMcpConfigFailed(String agentId, String message) implements ContextFact {}
    record ProjectSynced(String projectName, String profile, int bindingsRemoved, int resolvedUnits)
            implements ContextFact {}
    record ProjectSyncFailed(String projectName, String message) implements ContextFact {}

    /**
     * The home's own drift after a sync, reported ONCE however many projects
     * the sync fanned out to.
     *
     * <h2>The defect this replaces</h2>
     *
     * <p>{@code ProjectSyncUseCase} measured drift on the home it ran in and
     * printed it, and the fan-out calls it once per claiming project. Measured
     * on a root home with four projects: the same block — headline plus sixteen
     * rows naming the same 15 units and 622 files — printed FOUR times in one
     * command, each asking for the same acknowledgement about the same home.
     *
     * @param home       the home whose units changed
     * @param units      how many units changed
     * @param files      how many files across them
     * @param ackCommand the command that reads and acknowledges the change
     * @param rows       the per-unit lines, for the log rather than the console
     */
    record HomeDriftPending(String home, int units, int files, String ackCommand,
                            java.util.List<String> rows) implements ContextFact {}

    /**
     * A claiming project was NOT refreshed after a parent-home unit sync,
     * because that project's own declared vendored paths are not durable.
     * Distinct from {@link ProjectSyncFailed} on purpose (DEF-103): the unit
     * whose bytes moved is fine, no {@code PROJECT_SYNC_FAILED} is stamped on
     * it, and the sync's exit code does not move — but the project is named,
     * with the remedy, so the shortfall is stated rather than swallowed.
     *
     * @param projectName the project whose realization was skipped
     * @param findings    how many declared paths are fatally non-durable
     * @param message     the full advisory, including the repair command
     */
    record ProjectSyncSkippedNonDurable(String projectName, int findings, String message)
            implements ContextFact {}

    /**
     * A claiming project was NOT refreshed after a parent-home unit sync,
     * because its repository's own manifest could not be read (#394). The
     * registry's cached copy is deliberately not used in its place: a copy
     * that cannot show it is current must not decide what the child home
     * prunes. Like {@link ProjectSyncSkippedNonDurable}, the unit sync's exit
     * code does not move.
     *
     * @param projectName the project whose child home was left untouched
     * @param manifest    the manifest path that was tried
     * @param message     the full advisory, including the repair command
     */
    record ProjectSyncSkippedManifestUnreadable(String projectName, String manifest, String message)
            implements ContextFact {}

    // ---- Sync git ----
    record SyncGitUpToDate(String skillName, String label) implements ContextFact {}
    record SyncGitMerged(String skillName, String fetchedHash) implements ContextFact {}
    /**
     * The store has extra local changes, so sync refused rather than
     * overwrite them.
     *
     * @param upstream the source this sync would have merged — the recorded
     *                 origin for an implicit sync, the {@code --from}
     *                 directory for an explicit one. It is carried on the
     *                 fact because the refusal has to NAME it: the remedy the
     *                 renderer prints is meant to be run as printed, and
     *                 which source it pulls from is the one part of it a
     *                 reader cannot derive from the unit's name.
     * @param fromDir  whether {@code upstream} arrived via {@code --from}.
     *                 Without it the renderer cannot tell the two apart, and
     *                 it printed {@code sync <name> --merge} for both — which
     *                 for a {@code --from} sync merges the RECORDED ORIGIN
     *                 instead of the directory the caller asked for. For a
     *                 unit installed from github and synced from a
     *                 {@code skill-dev} worktree those are different trees,
     *                 so the printed remedy did something other than the
     *                 command it was offered as a fix for.
     */
    /**
     * A sync refused rather than move the store, because moving it could lose
     * something local.
     *
     * <p>{@code worktreeEdits} names WHICH of the two halves of "dirty" fired,
     * because the remedy is the same either way but the diagnosis is not, and
     * the reader cannot see the store. {@code true} is uncommitted work in the
     * tree; {@code false} is a HEAD carrying commits the installed record does
     * not name, with a clean tree. The handler has just computed this — before
     * it was discarded, and every reader paid to rediscover it by hand.
     */
    record SyncGitRefused(String skillName, String upstream, boolean gitLatest, boolean fromDir,
                          boolean worktreeEdits)
            implements ContextFact {}
    record SyncGitConflicted(String skillName, java.util.List<String> conflictedFiles) implements ContextFact {}
    record SyncGitFailed(String skillName, String reason) implements ContextFact {}
    record SyncGitNotGitTracked(String skillName) implements ContextFact {}
    /**
     * The unit was deliberately installed from a local path, so there is
     * nothing upstream to sync.
     *
     * <p>Distinct from {@link SyncGitNotGitTracked}, which is the same
     * on-disk shape arrived at by accident — a REGISTRY or GIT install whose
     * {@code .git} is gone, or a directory found in the store with no
     * provenance. The two used to share a fact AND a persisted error record,
     * which is how a supported install mode came to append an outstanding
     * error to every subsequent command, forever, with a remedy that undid
     * the operator's own choice.
     */
    record SyncGitLocalInstall(String skillName, String origin) implements ContextFact {}
    record SyncGitNoOrigin(String skillName) implements ContextFact {}

    // ---- Error management (sources/<name>.json mutations) ----
    record ErrorAdded(String skillName, InstalledUnit.ErrorKind kind) implements ContextFact {}
    record ErrorCleared(String skillName, InstalledUnit.ErrorKind kind) implements ContextFact {}
    record ErrorValidated(String skillName, InstalledUnit.ErrorKind kind, boolean cleared)
            implements ContextFact {}

    /**
     * One-per-error fact emitted by the {@link SkillEffect.LoadOutstandingErrors}
     * effect — the closing report walks these to render the "skills with
     * outstanding errors" banner.
     */
    record OutstandingError(String skillName, InstalledUnit.ErrorKind kind, String message)
            implements ContextFact {}

    /**
     * One markdown frontmatter {@code skill-imports} validation problem.
     * The validation effect is advisory: it reports every violation but
     * does not halt install/sync/publish flows.
     */
    record MarkdownImportViolation(String unitName, String unitKind, String file, String message)
            implements ContextFact {}

    /**
     * One installed unit directory existed but could not be parsed. The
     * operation continues with the readable units, but the user should
     * fix the broken unit so future dependency and projection scans see it.
     */
    record CantReadUnit(String unitName, String unitKind, String path, String message)
            implements ContextFact {}

    // ---- Skill-store mutations ----
    record SkillRemovedFromStore(String name) implements ContextFact {}
    record AgentSkillUnlinked(String agentId, String skillName) implements ContextFact {}
    record AgentSkillUnlinkFailed(String agentId, String skillName, String message) implements ContextFact {}
    record AgentMcpEntryRemoved(String agentId) implements ContextFact {}

    // ---- Gateway lifecycle ----
    record GatewayStopped() implements ContextFact {}
    record GatewayConfigured(String url) implements ContextFact {}

    // ---- Scaffolding / config bootstrap ----
    record SkillScaffolded(String name, String path) implements ContextFact {}
    record PolicyInitialized(String path) implements ContextFact {}

    // ---- Package-manager runtime ----
    record PackageManagerReady(String pmId, String version, boolean wasMissing) implements ContextFact {}
    record PackageManagerUnavailable(String pmId, String message) implements ContextFact {}
    record PackageManagerInstalled(String pmId, String version, String installPath) implements ContextFact {}

    // ---- Decomposed plan-action effects ----
    record ToolEnsured(String toolId, boolean missingOnPath, boolean bundled) implements ContextFact {}
    record CliInstalled(String skillName, String depName, String backend) implements ContextFact {}
    record CliInstallFailed(String skillName, String depName, String message) implements ContextFact {}
    /**
     * #428 R5: an install or rebuild REFUSED by {@code InstallerRegistry.installOne}
     * ({@code kind}: {@code shared-pin-conflict} or {@code pin-moved-not-reinstalled}).
     * A refusal makes the command exit non-zero and shows in its JSON; see
     * {@link dev.skillmanager.cli.installer.CliRefusedException}.
     */
    record CliRefused(String skillName, String depName, String kind, String message)
            implements ContextFact {
        public static CliRefused of(dev.skillmanager.cli.installer.CliRefusedException e) {
            return new CliRefused(e.unitName(), e.depName(), e.kind().token(), e.getMessage());
        }
    }
    /** Carries the full {@link InstallResult} so the renderer can emit the JSON block + summary. */
    record McpServerRegistered(String skillName, InstallResult result) implements ContextFact {}
    record McpServerRegistrationFailed(String skillName, InstallResult result) implements ContextFact {}

    // ---- units.lock.toml ----
    record UnitsLockUpdated(String path, int unitCount) implements ContextFact {}
    record UnitsLockRestored(String path) implements ContextFact {}

    // ---- Harness plugin marketplace + CLI ----
    /**
     * The skill-manager-owned plugin marketplace at {@code path} has
     * been regenerated to list {@code pluginCount} plugins.
     */
    record PluginMarketplaceRegenerated(String path, int pluginCount) implements ContextFact {}
    /**
     * One harness CLI completed a per-plugin operation.
     * {@code op} is one of {@code "install"}, {@code "uninstall"},
     * {@code "marketplace-add"}, {@code "marketplace-update"}.
     */
    record HarnessPluginCli(String agentId, String pluginName, String op, boolean ok, String message)
            implements ContextFact {}
    /**
     * One harness CLI was not on PATH and the plugin couldn't register.
     * {@code installHint} is the {@code brew install <bin>} command the
     * banner surfaces.
     */
    record HarnessCliMissing(String agentId, String binary, String installHint) implements ContextFact {}

    // ---- Bindings + projection ledger (ticket 49) ----
    /** {@code installed/<unit>.projections.json} now lists this binding. */
    record BindingCreated(String unitName, String bindingId, String targetRoot, String subElement)
            implements ContextFact {}
    /** {@code installed/<unit>.projections.json} no longer lists this binding. */
    record BindingRemoved(String unitName, String bindingId) implements ContextFact {}
    /** One filesystem action a binding produced was applied. */
    record ProjectionMaterialized(String bindingId, String destPath, String kind) implements ContextFact {}
    /** One filesystem action was reversed (unbind / uninstall / rollback). */
    record ProjectionUnmaterialized(String bindingId, String destPath, String kind) implements ContextFact {}
    /** {@link dev.skillmanager.bindings.ConflictPolicy#SKIP} fired — destination already occupied. */
    record ProjectionSkippedConflict(String bindingId, String destPath) implements ContextFact {}

    /**
     * One per-binding outcome from {@link SkillEffect.SyncDocRepo}.
     * {@code severity} drives the renderer (INFO = silent or ok line,
     * WARN = warning, ERROR = errored). {@code description} carries
     * the human-readable action ("upgraded", "preserved local edits",
     * "orphan source", etc.).
     */
    record DocBindingSynced(
            String unitName,
            String bindingId,
            String subElement,
            String description,
            Severity severity) implements ContextFact {
        public enum Severity { INFO, WARN, ERROR }
    }

    /**
     * Per-binding outcome from {@link SkillEffect.SyncHarness}.
     * {@code action} is one of: APPLIED (new or replaced binding
     * landed), UPGRADED (existing binding's bytes/symlink refreshed),
     * REMOVED (binding was in the ledger but no longer in the
     * template — torn down), FAILED (couldn't apply / remove).
     */
    record HarnessBindingSynced(
            String harnessName,
            String instanceId,
            String bindingId,
            String unitName,
            Action action,
            String description) implements ContextFact {
        public enum Action { APPLIED, UPGRADED, REMOVED, FAILED }
    }
}
