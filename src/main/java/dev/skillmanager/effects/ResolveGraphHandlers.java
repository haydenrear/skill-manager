package dev.skillmanager.effects;

import dev.skillmanager.model.PluginParser;
import dev.skillmanager.model.Skill;
import dev.skillmanager.model.UnitReference;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.resolve.Resolver;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Handlers for the {@code BuildResolveGraphFrom*} effects. Each
 * scenario-specific effect does its own IO-bearing discovery
 * (parsing CLI args, walking the install root, walking live
 * skill_references) to build a coord list, then funnels through
 * {@link #runResolver} for the actual resolver call + fact emission +
 * ctx-slot write.
 *
 * <p>Per-scenario fact stream:
 * <ul>
 *   <li><b>install</b> — no discovery facts; the one coord is implied
 *       by the source string. Resolver runs, emits one
 *       {@link ContextFact.GraphResolved} + one
 *       {@link ContextFact.TransitiveFailed} per failure.</li>
 *   <li><b>onboard</b> — one {@link ContextFact.BundledSkillFound},
 *       {@link ContextFact.BundledSkillFromGithub},
 *       {@link ContextFact.BundledSkillAlreadyInstalled}, or
 *       {@link ContextFact.BundledSkillMissing} per bundled spec,
 *       then resolver facts.</li>
 *   <li><b>sync</b> — no per-ref discovery facts (the ref set is
 *       already implied by the live unit list); resolver facts + a
 *       {@link EffectContext#addError} on each parent that declared
 *       a failing coord (and {@link EffectContext#clearError} on
 *       parents whose refs all resolved this pass).</li>
 * </ul>
 */
final class ResolveGraphHandlers {

    private ResolveGraphHandlers() {}

    // ----------------------------------------------------------------
    // install: source/version → one Coord → resolve

    static EffectReceipt buildFromSource(
            SkillEffect.BuildResolveGraphFromSource e, EffectContext ctx) throws IOException {
        // Install path's fail-fast semantics: ANY resolve failure
        // (top-level OR transitive) halts the program. The pre-Program
        // InstallCommand code did the same — bail with a typed exit
        // code derived from the FIRST failure's cause.
        Resolver.Coord coord = new Resolver.Coord(e.source(), e.version());
        return runResolverHaltOnFailure(e, ctx, List.of(coord), List.of());
    }

    // ----------------------------------------------------------------
    // onboard: walk bundled-skill specs against installRoot (or fall back
    // to each spec's github coord), emit a per-spec decision fact, skip
    // already-installed, resolve the rest.

    static EffectReceipt buildFromBundledSkills(
            SkillEffect.BuildResolveGraphFromBundledSkills e, EffectContext ctx) throws IOException {
        SkillStore store = ctx.store();
        List<ContextFact> discoveryFacts = new ArrayList<>();
        List<Resolver.Coord> toResolve = new ArrayList<>();
        Map<String, Resolver.Coord> bundledAliases = new LinkedHashMap<>();
        // Accumulate per-spec failures (e.g. local install-root mode but
        // the on-disk dir is missing) instead of bailing on the first
        // one — same shape as the resolver itself, so the user sees
        // EVERY discovery problem in one run rather than fixing them
        // sequentially.
        int missingCount = 0;
        for (var spec : e.bundledSkills()) {
            String publishedName;
            String coord;
            // A github-only spec (dirName == null) has no in-tree copy to
            // probe, so it takes the github branch even in local
            // install-root mode. That is the whole point of the flag: the
            // tla-spec-dev plugin is bundled but lives in its own
            // repository, and probing installRoot for it would report a
            // BundledSkillMissing for a directory that is not supposed to
            // exist.
            if (e.installRoot() != null && !spec.githubOnly()) {
                Path skillDir = e.installRoot().resolve(spec.dirName());
                // A bundled entry is a skill (SKILL.md) or a plugin — the
                // resolver auto-detects the plugin shape from the dir.
                if (!Files.isDirectory(skillDir)
                        || !(Files.isRegularFile(skillDir.resolve("SKILL.md"))
                                || PluginParser.looksLikePlugin(skillDir))) {
                    discoveryFacts.add(new ContextFact.BundledSkillMissing(
                            spec.publishedName(), skillDir.toString()));
                    missingCount++;
                    continue;
                }
                publishedName = readSkillName(skillDir, spec.publishedName());
                coord = skillDir.toString();
                ctx.registerBundledLocalSource(publishedName, skillDir);
                discoveryFacts.add(new ContextFact.BundledSkillFound(publishedName, coord));
            } else {
                publishedName = spec.publishedName();
                coord = spec.githubCoord();
                discoveryFacts.add(new ContextFact.BundledSkillFromGithub(publishedName, coord));
            }
            bundledAliases.put(publishedName, new Resolver.Coord(coord, null));
            bundledAliases.put("skill:" + publishedName, new Resolver.Coord(coord, null));
            if (store.contains(publishedName)) {
                discoveryFacts.add(new ContextFact.BundledSkillAlreadyInstalled(
                        publishedName, store.skillDir(publishedName).toString()));
                continue;
            }
            if (store.containsPlugin(publishedName)) {
                discoveryFacts.add(new ContextFact.BundledSkillAlreadyInstalled(
                        publishedName,
                        store.pluginsDir().resolve(publishedName).toString()));
                continue;
            }
            toResolve.add(new Resolver.Coord(coord, null));
        }
        // Onboard halts on any resolve failure — pre-Program OnboardCommand
        // bailed with a typed exit code from TransitiveFailures.exitCodeFor
        // on any failure. Use the halt-on-failure variant to preserve that.
        EffectReceipt resolverReceipt = runResolverHaltOnFailure(e, ctx, toResolve, discoveryFacts, bundledAliases);
        // Fold missing-spec count into the receipt status. If any
        // bundled spec was missing, downgrade ok→partial; if EVERY
        // spec was missing (no coords got as far as the resolver),
        // mark failed. The discovery facts are already in the receipt
        // (we passed them in as precedingFacts).
        if (missingCount == 0) return resolverReceipt;
        String missingMsg = missingCount + " bundled spec(s) missing on disk";
        if (toResolve.isEmpty() && resolverReceipt.status() == EffectStatus.OK) {
            return EffectReceipt.failed(e, resolverReceipt.facts(), missingMsg);
        }
        if (resolverReceipt.status() == EffectStatus.FAILED) {
            return EffectReceipt.failed(e, resolverReceipt.facts(),
                    resolverReceipt.errorMessage() + "; " + missingMsg);
        }
        return EffectReceipt.partial(e, resolverReceipt.facts(),
                (resolverReceipt.errorMessage() == null || resolverReceipt.errorMessage().isBlank()
                        ? missingMsg
                        : resolverReceipt.errorMessage() + "; " + missingMsg));
    }

    // ----------------------------------------------------------------
    // sync: walk live skills' references, build the unmet-coord set,
    // resolve, attribute failures back to parents in the store.

    static EffectReceipt buildFromUnmetReferences(
            SkillEffect.BuildResolveGraphFromUnmetReferences e, EffectContext ctx) throws IOException {
        SkillStore store = ctx.store();
        // Track which parent unit declared each unmet coord so we can
        // attribute resolver failures back to them (and clear stale
        // TRANSITIVE_RESOLVE_FAILED errors on parents whose refs now
        // all resolve).
        Map<String, Set<String>> resolutionToParents = new LinkedHashMap<>();
        Set<String> seenResolutions = new LinkedHashSet<>();
        // Every live skill is a clear candidate, not just those still
        // declaring refs this pass — a parent whose offending (only)
        // reference was REMOVED has nothing left to resolve, and its
        // persisted TRANSITIVE_RESOLVE_FAILED must clear too.
        Set<String> liveParents = new LinkedHashSet<>();
        List<Resolver.Coord> unmet = new ArrayList<>();
        UnitStore installedUnits = ctx.sourceStore();
        for (Skill s : e.liveSkills()) {
            liveParents.add(s.name());
            for (UnitReference ref : s.skillReferences()) {
                // A reference to a retired unit whose carrier is installed is
                // served. Resolving it as "unmet" cloned the standalone straight
                // back in the sync that had just retired it (0.27.1).
                if (dev.skillmanager.lifecycle.UnitSupersession.servedByInstalledCarrier(store, ref)) {
                    continue;
                }
                String coord = referenceToCoord(ref, store, s.name());
                String installedName = ref.name();
                if (installedName == null && ref.isDirectGit()) {
                    installedName = installedUnits.findInstalledNameByOrigin(ref.gitUrl(), ref.gitSubpath()).orElse(null);
                } else if (installedName == null) {
                    installedName = guessName(coord);
                }
                if (installedName != null && store.containsUnit(installedName)) continue;

                String version = referenceVersion(ref);
                String resolutionKey = coord + "\u0000" + (version == null ? "" : version);
                resolutionToParents
                        .computeIfAbsent(resolutionKey, k -> new LinkedHashSet<>())
                        .add(s.name());
                if (!seenResolutions.add(resolutionKey)) continue;
                unmet.add(new Resolver.Coord(coord, version));
            }
        }
        if (unmet.isEmpty()) {
            // Everything in scope is already in the store (or no refs
            // remain declared) — clear any lingering
            // TRANSITIVE_RESOLVE_FAILED on the parents. Self-clearing
            // matches REGISTRY_UNAVAILABLE etc.
            for (String parent : liveParents) {
                try { ctx.clearError(parent, InstalledUnit.ErrorKind.TRANSITIVE_RESOLVE_FAILED); }
                catch (IOException ignored) {}
            }
            ctx.setResolvedGraph(new ResolvedGraph());
            return EffectReceipt.ok(e, new ContextFact.GraphResolved(0, 0));
        }

        Resolver.ResolveOutcome outcome = new Resolver(store).resolveAll(unmet);
        ctx.setResolvedGraph(outcome.graph());

        List<ContextFact> facts = new ArrayList<>();
        facts.add(new ContextFact.GraphResolved(
                outcome.graph().resolved().size(), outcome.failures().size()));
        Set<String> parentsWithFailures = new LinkedHashSet<>();
        for (Resolver.ResolveFailure f : outcome.failures()) {
            facts.add(new ContextFact.TransitiveFailed(
                    f.coordinate(), f.requestedBy(), f.reason()));
            String failureKey = f.source() + "\u0000"
                    + (f.version() == null ? "" : f.version());
            for (String parent : resolutionToParents.getOrDefault(failureKey, Set.of())) {
                if (!store.contains(parent)) continue;
                try {
                    ctx.addError(parent,
                            InstalledUnit.ErrorKind.TRANSITIVE_RESOLVE_FAILED,
                            "could not resolve " + f.coordinate() + ": " + f.reason());
                    parentsWithFailures.add(parent);
                } catch (IOException ignored) {
                    // addError persistence failure doesn't crash the
                    // sync — the TransitiveFailed fact above is still
                    // the user-visible signal.
                    // Log.error("Found an IO error");
                }
            }
        }
        // Parents with no failing ref this pass — refs all succeeded,
        // or no refs declared anymore: clear any lingering
        // TRANSITIVE_RESOLVE_FAILED error.
        for (String parent : liveParents) {
            if (parentsWithFailures.contains(parent)) continue;
            try { ctx.clearError(parent, InstalledUnit.ErrorKind.TRANSITIVE_RESOLVE_FAILED); }
            catch (IOException ignored) {}
        }
        if (outcome.failures().isEmpty()) return EffectReceipt.ok(e, facts);
        if (outcome.graph().resolved().isEmpty()) {
            return EffectReceipt.failed(e, facts, outcome.failures().size() + " unmet ref(s) failed to resolve");
        }
        return EffectReceipt.partial(e, facts,
                outcome.failures().size() + " of " + unmet.size() + " unmet ref(s) failed to resolve");
    }

    /**
     * Cheap store-membership probe shared with the reconcile path
     * ({@code LiveInterpreter.validateAndClear}): TRUE when every given
     * reference is already met by an installed unit — trivially TRUE
     * for an empty list (zero declared refs ⇒ nothing can be unmet, the
     * ref-removed fix path). Mirrors the met-check at the top of
     * {@link #buildFromUnmetReferences}; never resolves, clones, or
     * touches the network.
     */
    static boolean allReferencesMetInStore(
            String parentName, List<UnitReference> refs, EffectContext ctx) throws IOException {
        SkillStore store = ctx.store();
        UnitStore installedUnits = ctx.sourceStore();
        for (UnitReference ref : refs) {
            String coord = referenceToCoord(ref, store, parentName);
            String installedName = ref.name();
            if (installedName == null && ref.isDirectGit()) {
                installedName = installedUnits.findInstalledNameByOrigin(ref.gitUrl(), ref.gitSubpath()).orElse(null);
            } else if (installedName == null) {
                installedName = guessName(coord);
            }
            if (installedName == null || !store.containsUnit(installedName)) return false;
        }
        return true;
    }

    // ----------------------------------------------------------------
    // Shared resolver runner — used by install + onboard. Sync needs
    // parent attribution so it builds its own list of facts inline.

    /**
     * Halt-on-any-failure variant: install + onboard's pre-Program
     * shape bailed with a typed exit code from the FIRST failure's
     * cause whenever the resolver returned a non-empty failures list
     * (regardless of how much of the graph still resolved). This
     * preserves that — a transitive failure under install means the
     * top-level can't proceed cleanly, so we halt and surface the
     * typed exit code via {@link ContextFact.HaltWithExitCode} for
     * the decoder to pick up.
     */
    private static EffectReceipt runResolverHaltOnFailure(
            SkillEffect effect, EffectContext ctx,
            List<Resolver.Coord> coords, List<ContextFact> precedingFacts) throws IOException {
        return runResolverHaltOnFailure(effect, ctx, coords, precedingFacts, Map.of());
    }

    private static EffectReceipt runResolverHaltOnFailure(
            SkillEffect effect, EffectContext ctx,
            List<Resolver.Coord> coords, List<ContextFact> precedingFacts,
            Map<String, Resolver.Coord> aliases) throws IOException {
        if (coords.isEmpty()) {
            ctx.setResolvedGraph(new ResolvedGraph());
            List<ContextFact> facts = new ArrayList<>(precedingFacts);
            facts.add(new ContextFact.GraphResolved(0, 0));
            return EffectReceipt.ok(effect, facts);
        }
        Resolver.ResolveOutcome outcome = new Resolver(ctx.store()).resolveAll(coords, aliases);
        ctx.setResolvedGraph(outcome.graph());
        List<ContextFact> facts = new ArrayList<>(precedingFacts);
        facts.add(new ContextFact.GraphResolved(
                outcome.graph().resolved().size(), outcome.failures().size()));
        for (Resolver.ResolveFailure f : outcome.failures()) {
            facts.add(new ContextFact.TransitiveFailed(
                    f.coordinate(), f.requestedBy(), f.reason()));
        }
        if (outcome.failures().isEmpty()) return EffectReceipt.ok(effect, facts);
        // The renderer already prints a one-line warn per failure from
        // the TransitiveFailed facts above; the typed exit code via
        // {@code HaltWithExitCode} surfaces the failure kind for shell
        // wrappers and the report decoder. No inline banner here — the
        // CLI top-level handler keeps the verbose actionable banner for
        // exceptions that escape uncaught.
        int code = dev.skillmanager.resolve.TransitiveFailures.exitCodeFor(outcome.failures());
        String msg = outcome.failures().size() + " coord(s) failed to resolve";
        facts.add(new ContextFact.HaltWithExitCode(code, msg));
        // FAILED status + HALT continuation. The status drives the
        // decoder's errorCount + commitFailed checks; the continuation
        // tells the interpreter to skip the rest of the program. The
        // effect's continuationOnFail() / continuationOnPartial() also
        // declare HALT statically, so this is consistent with the
        // declared default.
        return EffectReceipt.failedAndHalt(effect, facts, msg);
    }

    // ----------------------------------------------------------------
    // helpers (private; ported from prior pre-Program implementations)

    private static String readSkillName(Path skillDir, String fallback) {
        Path toml = skillDir.resolve("skill-manager.toml");
        if (!Files.isRegularFile(toml)) return fallback;
        try {
            boolean inSkillTable = false;
            for (String raw : Files.readAllLines(toml)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("[")) {
                    inSkillTable = line.equals("[skill]");
                    continue;
                }
                if (!inSkillTable) continue;
                int eq = line.indexOf('=');
                if (eq < 0) continue;
                String key = line.substring(0, eq).trim();
                if (!"name".equals(key)) continue;
                String value = line.substring(eq + 1).trim();
                if (value.length() >= 2
                        && (value.startsWith("\"") && value.endsWith("\"")
                            || value.startsWith("'") && value.endsWith("'"))) {
                    return value.substring(1, value.length() - 1);
                }
                return value;
            }
        } catch (IOException ignored) {}
        return fallback;
    }

    private static String referenceToCoord(UnitReference ref, SkillStore store, String parentSkillName) {
        if (ref.isLocal()) {
            Path rel = Path.of(ref.path());
            if (rel.isAbsolute()) return rel.toString();
            return store.skillDir(parentSkillName).resolve(rel).normalize().toString();
        }
        if (ref.isDirectGit()) return ref.gitSource();
        return ref.version() != null && !ref.version().isBlank()
                ? ref.name() + "@" + ref.version()
                : ref.name();
    }

    private static String referenceVersion(UnitReference ref) {
        return ref.isDirectGit() ? ref.gitRef() : ref.version();
    }

    private static String guessName(String coord) {
        if (coord == null) return null;
        String normalized = coord;
        int at = normalized.indexOf('@');
        if (at >= 0) normalized = normalized.substring(0, at);
        if (normalized.startsWith("file:")) normalized = normalized.substring(5);
        if (normalized.startsWith("github:")) {
            int slash = normalized.lastIndexOf('/');
            return slash >= 0 ? normalized.substring(slash + 1) : null;
        }
        if (normalized.endsWith(".git")) normalized = normalized.substring(0, normalized.length() - 4);
        int slash = normalized.lastIndexOf('/');
        String tail = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        return tail.isBlank() ? null : tail;
    }
}
