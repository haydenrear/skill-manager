package dev.skillmanager.project;

import dev.skillmanager.app.InstallUseCase;
import dev.skillmanager.bindings.Binding;
import dev.skillmanager.bindings.BindingStore;
import dev.skillmanager.bindings.BindingSource;
import dev.skillmanager.bindings.ConflictPolicy;
import dev.skillmanager.bindings.DocRepoBinder;
import dev.skillmanager.bindings.HarnessInstantiator;
import dev.skillmanager.bindings.ProjectionKind;
import dev.skillmanager.effects.Executor;
import dev.skillmanager.effects.Program;
import dev.skillmanager.effects.SkillEffect;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.Coord;
import dev.skillmanager.model.DocRepoParser;
import dev.skillmanager.model.DocUnit;
import dev.skillmanager.model.HarnessParser;
import dev.skillmanager.model.HarnessUnit;
import dev.skillmanager.model.SkillProject;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.model.UnitReference;
import dev.skillmanager.resolve.Resolver;
import dev.skillmanager.resolve.TransitiveFailures;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Realizes one project manifest into store-installed units, project-scoped
 * doc/harness bindings, and a project lock.
 */
public final class ProjectDependencyResolver {

    private final SkillStore store;
    private final GatewayConfig gateway;

    public ProjectDependencyResolver(SkillStore store, GatewayConfig gateway) {
        this.store = store;
        this.gateway = gateway;
    }

    /**
     * @param checkoutUnits units to materialize into the child home as their own
     *        git checkouts rather than copies, named individually. Per-unit rather
     *        than a project-wide switch because it is a per-unit decision: an
     *        agent asks for a checkout of the one skill it intends to improve and
     *        push back, and every other unit stays a cheap copy.
     * @param repairVendored re-point declared {@code [[vendored]]} paths at the
     *        project's own home. Opt-in, never the default: a vendored path is a
     *        <em>tracked</em> symlink, so repairing one edits the user's working
     *        tree and shows up in {@code git status}. Validation always runs;
     *        only the writing is asked for.
     */
    /**
     * @param allowSameHome proceed when the project's home resolves to the
     *        parent home itself, instead of refusing. See
     *        parent home itself. Accepted and no longer consulted: that
     *        condition is reported, not refused. See
     *        {@link ProjectChildHomeScaffolder#reportSameHome}.
     */
    public record Options(boolean yes, boolean withGateway, Set<String> checkoutUnits,
                          boolean repairVendored, boolean allowSameHome,
                          /**
                           * HP-2 (#407): put declared units back on their sha
                           * revision. On for {@code project resolve} / {@code project
                           * sync}; OFF for the best-effort refresh a unit sync runs
                           * for its claiming projects, so {@code sync <unit>
                           * --git-latest} is not silently undone by the same command.
                           */
                          boolean reconcilePins) {
        public Options {
            checkoutUnits = checkoutUnits == null ? Set.of() : Set.copyOf(checkoutUnits);
        }

        public Options(boolean yes, boolean withGateway, Set<String> checkoutUnits,
                       boolean repairVendored, boolean allowSameHome) {
            this(yes, withGateway, checkoutUnits, repairVendored, allowSameHome, true);
        }

        /** The same options with the pin reconcile switched off. */
        public Options withoutPinReconcile() {
            return new Options(yes, withGateway, checkoutUnits, repairVendored, allowSameHome, false);
        }

        public Options(boolean yes, boolean withGateway, Set<String> checkoutUnits,
                       boolean repairVendored) {
            this(yes, withGateway, checkoutUnits, repairVendored, false);
        }

        public Options(boolean yes, boolean withGateway, Set<String> checkoutUnits) {
            this(yes, withGateway, checkoutUnits, false, false);
        }

        public Options(boolean yes, boolean withGateway) {
            this(yes, withGateway, Set.of(), false, false);
        }

        public static Options defaults() {
            return new Options(true, true, Set.of(), false, false);
        }
    }

    public record Result(
            SkillProjectRegistration registration,
            SkillProjectLock lock,
            List<String> installed,
            List<String> bindingIds,
            ProjectChildHomeScaffolder.Result childHome,
            ProjectVendoredResolver.Report vendored
    ) {
        public Result {
            vendored = vendored == null ? ProjectVendoredResolver.Report.empty() : vendored;
        }
    }

    public Result resolve(SkillProject project, Options options) throws IOException {
        Options opts = options == null ? Options.defaults() : options;
        SkillProjectRegistration registration = new SkillProjectRegistry(store).register(project);
        SkillProjectLockStore lockStore = new SkillProjectLockStore(store);
        SkillProjectLock previousLock = lockStore.read(project.registryName()).orElse(null);
        // MRC-12 (#475, DEF-MRC10-002): a project's mono-repos come first,
        // so a unit section that names one of their members finds it there.
        // The project's own checkout is recorded when it IS a mono-repo, and
        // each declared `repos` entry is installed or put on its revision.
        ProjectMonoRepos.resolve(store, gateway, project, opts.reconcilePins());
        InstalledProjectUnits installed = installMissing(project, opts);
        if (opts.reconcilePins()) reconcilePins(installed.pins());
        List<SkillProjectLock.ResolvedUnit> resolvedUnits =
                collectResolvedUnits(project, installed.directNames());
        ProjectChildHomeScaffolder.Result childHome = new ProjectChildHomeScaffolder(store)
                .scaffold(project, resolvedUnits,
                        ProjectChildHomeScaffolder.DEFAULT_MODE, opts.checkoutUnits(),
                        opts.allowSameHome());
        ProjectVendoredResolver.Report vendored = checkVendored(project, opts,
                new ProjectVendoredDurabilityException.PartialWork(
                        installed.installed().size(), childHome != null));
        List<SkillProjectLock.ProjectBinding> projectBindings =
                materializeProjectBindings(project, childHome.layout(), childHome.childStore(),
                        resolvedUnits, previousLock);
        SkillProjectLock lock = new SkillProjectLock(
                project.registryName(),
                project.activeProfile(),
                registration.manifestFile(),
                Instant.now().toString(),
                resolvedUnits,
                projectBindings,
                previousLock == null ? List.of() : previousLock.envs(),
                previousLock == null ? List.of() : previousLock.libs());
        lockStore.write(lock);
        return new Result(
                registration,
                lock,
                installed.installed(),
                projectBindings.stream().map(SkillProjectLock.ProjectBinding::bindingId).toList(),
                childHome,
                vendored);
    }

    /**
     * Validate (and, with {@code --repair-vendored}, re-point) the project's
     * declared vendored paths.
     *
     * <h2>Why this seam</h2>
     *
     * <p>Placed in {@code resolve}, after the child home is scaffolded and before
     * any binding is materialized. Three reasons, in order:
     *
     * <ol>
     *   <li><b>One call site covers both commands.</b> {@code project sync}
     *       reaches {@code resolve} on both of its paths — {@code reconcile} calls
     *       it directly and {@code rebuild} calls it after the teardown — so
     *       wiring here means the check cannot be true of one command and not the
     *       other. Adding it separately to {@code ProjectSyncUseCase} would be a
     *       second copy of one rule, which is the shape this epic has already
     *       paid for twice.</li>
     *   <li><b>The home has to exist first.</b> The declared source lives at
     *       {@code <project>/.skill-manager/skills/<unit>/...}, which the
     *       scaffolder above creates. Checking before it would report every path
     *       as dangling on a fresh checkout and be useless exactly when it is
     *       most needed.</li>
     *   <li><b>Failing before binding materialization.</b> Bindings write
     *       projections into agent homes; a resolve that is going to fail should
     *       not leave those behind first.</li>
     * </ol>
     */
    private ProjectVendoredResolver.Report checkVendored(
            SkillProject project,
            Options opts,
            ProjectVendoredDurabilityException.PartialWork partial) throws IOException {
        ProjectVendoredResolver.Report report =
                ProjectVendoredResolver.check(project, opts.repairVendored());
        for (var repaired : report.repairs()) {
            Log.ok("repaired vendored %s: %s -> %s",
                    repaired.declaration(), repaired.declaredPath(), repaired.expectedText());
        }
        if (report.clean()) return report;
        if (!report.fatalProblems().isEmpty()) {
            // DEF-103: TYPED, not bare. Everything a `project resolve` /
            // `project sync` operator sees is unchanged — this exception's
            // message IS report.failureMessage(), and it still aborts the
            // resolve before any binding is materialized. What the type buys is
            // that the ONE caller for whom this project is not the subject —
            // the best-effort post-sync child-home refresh in
            // LiveInterpreter.syncClaimingProjects — can tell a durability
            // finding ABOUT A PROJECT from a failure of the unit sync it was
            // tacked onto, and stop failing the second for the first.
            throw new ProjectVendoredDurabilityException(
                    project.registryName(), project.projectRoot(), report, partial);
        }
        Log.warn("%d declared vendored path(s) do not point at this project's own home "
                + "(on_invalid = \"warn\"):", report.problems().size());
        for (String line : report.render()) Log.warn("  %s", line);
        return report;
    }

    private record InstalledProjectUnits(List<String> installed, List<String> directNames,
                                         List<DeclaredPin> pins) {}

    /** A declared unit whose {@code skill-project.toml} revision is an immutable git sha. */
    record DeclaredPin(String unitName, String revision) {}

    /**
     * HP-2 (#407): put every declared unit back on its {@code skill-project.toml}
     * revision. {@code installMissing} only ever installed what was ABSENT, so a
     * unit installed ahead of (or behind) its pin was reported "resolved" and left
     * there — "✓ resolved project … installed: 0" with deploy-helm off-pin for
     * weeks, and {@code skt check}'s remedy pointed back at this command.
     *
     * <p>Each off-pin unit becomes a pinned {@link dev.skillmanager.app.SyncUseCase}
     * target, so the move is the same primitive as {@code sync <unit> --to}: HEAD
     * goes to the pin, older or newer; worktree edits are carried onto the PIN by
     * three-way apply (never onto trunk); a conflict or an unpushed local commit
     * refuses by name and changes nothing. The sync program's own lock update
     * then restates {@code units.lock.toml}. A refusal fails the resolve before
     * the child home or the project lock is written from an off-pin store.
     *
     * <p>Only sha revisions (7-40 hex) are reconciled. A branch "revision" is a
     * moving target and reconciling it on every resolve would be {@code sync}.
     */
    private void reconcilePins(List<DeclaredPin> pins) throws IOException {
        List<dev.skillmanager.app.SyncUseCase.Target> targets = new ArrayList<>();
        List<String> names = new ArrayList<>();
        UnitStore records = new UnitStore(store);
        for (DeclaredPin p : pins) {
            if (!store.containsUnit(p.unitName())) continue;
            UnitKind kind = records.read(p.unitName())
                    .map(dev.skillmanager.source.InstalledUnit::unitKind).orElse(UnitKind.SKILL);
            // The unit's repository, which is not its directory for a unit
            // installed from a repository subdirectory (MRC-6).
            Path dir = dev.skillmanager.source.UnitRepo.gitRoot(store, p.unitName(), kind);
            String head = dev.skillmanager.source.GitOps.isGitRepo(dir)
                    ? dev.skillmanager.source.GitOps.headHash(dir) : null;
            if (head != null && head.startsWith(p.revision().toLowerCase())) continue;
            targets.add(new dev.skillmanager.app.SyncUseCase.Target.Git(p.unitName(),
                    new SkillEffect.SyncGit.Pin(null, null, p.revision().toLowerCase())));
            names.add(p.unitName());
        }
        if (targets.isEmpty()) {
            Log.info("pins: every declared sha revision is already checked out (moved 0 units)");
            return;
        }
        var opts = new dev.skillmanager.app.SyncUseCase.Options(
                false, false, /*withMcp=*/false, /*withAgents=*/true, true, false,
                /*startGateway=*/false, /*refreshClaimingProjects=*/false);
        var program = dev.skillmanager.app.SyncUseCase.buildProgram(store, gateway, opts, targets, List.of());
        Executor.Outcome<dev.skillmanager.app.SyncUseCase.Report> outcome =
                new Executor(store, gateway).runStaged(program);
        var report = outcome.result();
        List<String> off = new ArrayList<>();
        for (DeclaredPin p : pins) {
            if (!names.contains(p.unitName())) continue;
            // #428 R2: HEAD alone is not the pin. The installed record and the
            // units lock are what every later reader trusts, and either write
            // can fail after HEAD moved; read all three back from disk.
            List<String> why = dev.skillmanager.effects.SyncGitPin.offPin(store, p.unitName(), p.revision());
            if (!why.isEmpty()) off.add(p.unitName() + " (pin " + p.revision() + ": " + String.join("; ", why) + ")");
        }
        if (!off.isEmpty() || outcome.rolledBack() || report.worstRc() != 0) {
            throw new IOException("project resolve could not put declared unit(s) on their pin: "
                    + (off.isEmpty() ? String.join(", ", names) : String.join(", ", off))
                    + (outcome.rolledBack() ? " (rolled back)" : "")
                    + " — see the refusal above; nothing else was resolved");
        }
        Log.ok("pins: moved %d unit(s) to their skill-project.toml revision: %s",
                names.size(), String.join(", ", names));
    }

    private static final java.util.regex.Pattern SHA_REVISION =
            java.util.regex.Pattern.compile("[0-9a-fA-F]{7,40}");

    /** The declared pin for {@code ref}, when it is a git source with a sha revision. */
    private static Optional<DeclaredPin> declaredPin(SkillProject.ProjectUnitRef ref, String unitName) {
        if (unitName == null) return Optional.empty();
        String revision = blankToNull(ref.revision());
        if (revision == null || !SHA_REVISION.matcher(revision).matches()) return Optional.empty();
        Coord c = ref.reference().coord();
        if (c instanceof Coord.SubElement s) c = s.unitCoord();
        if (!(c instanceof Coord.DirectGit)) return Optional.empty();
        return Optional.of(new DeclaredPin(unitName, revision));
    }

    private record MissingRef(SkillProject.ProjectUnitRef ref, String expectedName) {}

    /**
     * HP-5 (#376, DEF-OHV-186): the refusal names what failed.
     *
     * <p>It used to read "failed publishing declared units, exit=0, errors=1":
     * {@code exit} was the program's typed-halt code — 0 whenever no effect
     * halted — printed by a command that then exited 1, and the one error was
     * counted and never named. With the gateway unreachable that error is a
     * PARTIAL {@code EnsureGateway} receipt, which the renderer does not print,
     * so the log held that one line and nothing else. Now each failed effect is
     * named with its own message, and a halt code is shown only when there was
     * one.
     */
    public static String publishFailureMessage(InstallUseCase.Report report, boolean rolledBack) {
        StringBuilder sb = new StringBuilder(
                "project dependency resolve failed publishing declared units");
        if (rolledBack) sb.append(" (rolled back)");
        if (report.exitCode() != 0) sb.append(", halt exit code ").append(report.exitCode());
        List<String> failures = report.failures();
        if (!failures.isEmpty()) {
            sb.append(": ").append(failures.size()).append(" effect(s) failed — ")
                    .append(String.join("; ", failures));
        } else if (report.errorCount() != 0) {
            sb.append(": ").append(report.errorCount()).append(" effect(s) failed");
        }
        return sb.toString();
    }

    /**
     * Install the declared units the store is missing — atomically across the
     * whole declared closure (issue #168).
     *
     * <h2>Stage, validate once, publish together</h2>
     *
     * <p>The old shape ran one complete {@link InstallUseCase} per declared
     * ref, and each install validated markdown imports against only the
     * currently installed store. Units with reciprocal {@code skill-imports}
     * could therefore never resolve into a clean home in one pass — whichever
     * installed first reported the other missing — and in general EVERY clean
     * resolve advanced one unit per invocation, committing it and then
     * aborting on the next declared-but-absent import target (including
     * plugins declared later in the manifest, issue #174).
     *
     * <p>Now: one {@link Resolver#resolveAll} stages every missing declared
     * ref plus transitives into a single candidate graph; markdown imports
     * are validated ONCE against that candidate closure (staged roots first,
     * installed store as fallback); only then does one
     * {@link InstallUseCase#buildProgramForStagedGraph} program publish the
     * commits, plan actions and units-lock together. A genuinely missing
     * import throws {@link ProjectImportViolationException} BEFORE anything
     * is committed — no partial units, and the caller's lock / child-home /
     * projection phases never run. A failure inside the publish program rolls
     * back every commit through the executor's compensation journal.
     */
    private InstalledProjectUnits installMissing(SkillProject project, Options options) throws IOException {
        List<String> installed = new ArrayList<>();
        List<String> directNames = new ArrayList<>();
        List<DeclaredPin> pins = new ArrayList<>();
        List<MissingRef> missing = new ArrayList<>();
        List<Resolver.Coord> coords = new ArrayList<>();
        for (SkillProject.ProjectUnitRef ref : installableRefs(project)) {
            String expectedName = unitName(ref.reference(), project.projectRoot()).orElse(null);
            if (expectedName == null) {
                expectedName = installedNameFromOrigin(ref).orElse(null);
            }
            if (expectedName == null) {
                expectedName = discoverTopLevelName(ref, project.projectRoot());
            }
            if (expectedName != null) {
                directNames.add(expectedName);
            }
            declaredPin(ref, expectedName).ifPresent(pins::add);
            if (expectedName != null && store.containsUnit(expectedName)) {
                validateExpectedKind(ref, expectedName);
                continue;
            }
            missing.add(new MissingRef(ref, expectedName));
            InstallSource source = installSource(ref, project.projectRoot());
            coords.add(new Resolver.Coord(source.source(), source.version()));
        }
        if (missing.isEmpty()) {
            return new InstalledProjectUnits(List.copyOf(installed), List.copyOf(directNames), List.copyOf(pins));
        }

        Resolver.ResolveOutcome outcome = new Resolver(store).resolveAll(coords);
        boolean published = false;
        try {
            if (!outcome.failures().isEmpty()) {
                int code = TransitiveFailures.exitCodeFor(outcome.failures());
                throw new IOException("project dependency resolve failed, exit=" + code
                        + ", errors=" + outcome.failures().size()
                        + ": " + outcome.failures().get(0).reason());
            }
            validateStagedClosureImports(outcome.graph());
            var program = InstallUseCase.buildProgramForStagedGraph(
                    store, gateway, outcome.graph(),
                    options.yes(), options.withGateway(), false);
            // The program's alwaysAfter cleanup owns the staged temp dirs
            // from here, run or rolled back.
            published = true;
            Executor.Outcome<InstallUseCase.Report> result =
                    new Executor(store, gateway).runStaged(program);
            InstallUseCase.Report report = result.result();
            if (report.exitCode() != 0 || report.errorCount() != 0 || result.rolledBack()) {
                throw new IOException(publishFailureMessage(report, result.rolledBack()));
            }
            installed.addAll(report.committed());
        } finally {
            if (!published) outcome.graph().cleanup();
        }

        for (MissingRef m : missing) {
            if (m.expectedName() != null && !store.containsUnit(m.expectedName())) {
                throw new IOException("project dependency " + m.ref().alias()
                        + " did not install expected unit " + m.expectedName());
            }
            validateExpectedKind(m.ref(), m.expectedName());
        }
        return new InstalledProjectUnits(List.copyOf(installed), List.copyOf(directNames), List.copyOf(pins));
    }

    /**
     * Validate every staged unit's markdown imports against the candidate
     * closure the publish is about to produce: the staged roots themselves
     * plus whatever is already installed. Runs BEFORE any commit so a
     * violation leaves the store byte-identical.
     */
    private void validateStagedClosureImports(
            dev.skillmanager.resolve.ResolvedGraph graph) throws IOException {
        List<dev.skillmanager.validation.MarkdownImportValidator.UnitRoot> stagedRoots =
                new ArrayList<>();
        Map<String, dev.skillmanager.validation.MarkdownImportValidator.UnitRoot> candidates =
                new LinkedHashMap<>();
        for (var resolved : graph.resolved()) {
            var root = new dev.skillmanager.validation.MarkdownImportValidator.UnitRoot(
                    resolved.name(), resolved.unit().kind(), resolved.unit().sourcePath());
            stagedRoots.add(root);
            candidates.put(resolved.name(), root);
        }
        var violations = dev.skillmanager.validation.MarkdownImportValidator
                .validate(store, stagedRoots, candidates);
        if (!violations.isEmpty()) {
            throw new ProjectImportViolationException(violations);
        }
    }

    private List<SkillProjectLock.ProjectBinding> materializeProjectBindings(
            SkillProject project,
            dev.skillmanager.bindings.ChildHomeHarnessInstaller.Layout layout,
            SkillStore bindingSourceStore,
            List<SkillProjectLock.ResolvedUnit> resolvedUnits,
            SkillProjectLock previousLock
    ) throws IOException {
        List<Binding> bindings = new ArrayList<>();
        Path targetRoot = project.activeProfile() == null ? project.projectRoot() : layout.targetDir();
        bindings.addAll(planProjectAgentBindings(project, layout, bindingSourceStore, targetRoot, resolvedUnits));
        for (SkillProject.ProjectUnitRef ref : project.docs()) {
            String docName = resolvedUnitName(project, ref, resolvedUnits);
            DocUnit doc = DocRepoParser.load(bindingSourceStore.unitDir(docName, UnitKind.DOC));
            String selectedSourceId = selectedSubElement(ref.reference());
            DocRepoBinder.Plan plan = DocRepoBinder.plan(
                    doc,
                    targetRoot,
                    selectedSourceId,
                    ConflictPolicy.OVERWRITE,
                    BindingSource.PROFILE,
                    src -> project.childHomeId() + ":doc:" + doc.name() + ":" + src.id());
            bindings.addAll(plan.bindings());
        }
        for (SkillProject.ProjectUnitRef ref : project.harnesses()) {
            String harnessName = resolvedUnitName(project, ref, resolvedUnits);
            HarnessUnit harness = HarnessParser.load(bindingSourceStore.unitDir(harnessName, UnitKind.HARNESS));
            HarnessInstantiator.Plan plan = HarnessInstantiator.plan(
                    harness,
                    project.childHomeId() + ":" + harness.name(),
                    layout.claudeHome(),
                    layout.codexHome(),
                    layout.geminiHome(),
                    targetRoot,
                    bindingSourceStore);
            bindings.addAll(plan.bindings());
        }
        reconcileMaterializedBindings(bindings, previousLock, layout, bindingSourceStore);
        List<SkillProjectLock.ProjectBinding> rows = new ArrayList<>();
        for (Binding b : bindings) {
            rows.add(new SkillProjectLock.ProjectBinding(
                    b.bindingId(),
                    b.unitName(),
                    b.unitKind(),
                    b.source(),
                    b.targetRoot().toString()));
        }
        return rows;
    }

    private List<Binding> planProjectAgentBindings(
            SkillProject project,
            dev.skillmanager.bindings.ChildHomeHarnessInstaller.Layout layout,
            SkillStore bindingSourceStore,
            Path targetRoot,
            List<SkillProjectLock.ResolvedUnit> resolvedUnits
    ) throws IOException {
        List<Binding> bindings = new ArrayList<>();
        for (SkillProjectLock.ResolvedUnit unit : projectAgentResolvedUnits(
                bindingSourceStore, resolvedUnits)) {
            String bindingId = project.childHomeId() + ":unit:" + unit.name();
            Path source = bindingSourceStore.unitDir(unit.name(), unit.kind()).toAbsolutePath().normalize();
            List<dev.skillmanager.bindings.Projection> projections =
                    projectAgentProjections(bindingId, source, layout, unit);
            if (projections.isEmpty()) continue;
            bindings.add(new Binding(
                    bindingId,
                    unit.name(),
                    unit.kind(),
                    null,
                    targetRoot,
                    ConflictPolicy.OVERWRITE,
                    BindingStore.nowIso(),
                    BindingSource.PROFILE,
                    projections));
        }
        return bindings;
    }

    private List<SkillProjectLock.ResolvedUnit> projectAgentResolvedUnits(
            SkillStore bindingSourceStore,
            List<SkillProjectLock.ResolvedUnit> resolvedUnits
    ) throws IOException {
        Map<String, SkillProjectLock.ResolvedUnit> byName = new LinkedHashMap<>();
        for (SkillProjectLock.ResolvedUnit unit : resolvedUnits == null
                ? List.<SkillProjectLock.ResolvedUnit>of()
                : resolvedUnits) {
            byName.put(unit.name(), unit);
        }

        ArrayDeque<String> queue = new ArrayDeque<>();
        for (SkillProjectLock.ResolvedUnit unit : byName.values()) {
            if (unit.direct() && (unit.kind() == UnitKind.SKILL || unit.kind() == UnitKind.PLUGIN)) {
                queue.add(unit.name());
            }
        }

        Map<String, SkillProjectLock.ResolvedUnit> selected = new LinkedHashMap<>();
        Set<String> visited = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            String name = queue.removeFirst();
            if (!visited.add(name)) continue;
            SkillProjectLock.ResolvedUnit row = byName.get(name);
            if (row == null) continue;
            if (row.kind() == UnitKind.SKILL || row.kind() == UnitKind.PLUGIN) {
                selected.put(row.name(), row);
            }
            AgentUnit unit = bindingSourceStore.loadUnit(row.name()).orElseThrow(() ->
                    new IOException("project resolved unit is not installed in child store: " + row.name()));
            for (UnitReference child : unit.references()) {
                Optional<String> childName =
                        installedUnitName(child, unit.sourcePath(), bindingSourceStore);
                if (childName.isEmpty() && dev.skillmanager.lifecycle.UnitSupersession
                        .referenceServedByCarrier(child, byName.keySet())) {
                    continue;
                }
                if (childName.isEmpty()) {
                    throw new IOException("project child-store closure is missing "
                            + child.coord().render() + " declared by " + unit.name());
                }
                if (!byName.containsKey(childName.get())
                        && dev.skillmanager.lifecycle.UnitSupersession.servedByCarrier(
                                childName.get(), byName.keySet())) {
                    // #175: an older unit still names the moved unit; the
                    // carrier this lock resolves serves it.
                    continue;
                }
                if (!byName.containsKey(childName.get())) {
                    throw new IOException("project lock closure is missing "
                            + childName.get() + " declared by " + unit.name());
                }
                if (!visited.contains(childName.get())) {
                    queue.add(childName.get());
                }
            }
        }
        return new ArrayList<>(selected.values());
    }

    private static List<dev.skillmanager.bindings.Projection> projectAgentProjections(
            String bindingId,
            Path source,
            dev.skillmanager.bindings.ChildHomeHarnessInstaller.Layout layout,
            SkillProjectLock.ResolvedUnit unit
    ) {
        return switch (unit.kind()) {
            case SKILL -> List.of(
                    new dev.skillmanager.bindings.Projection(
                            bindingId, source,
                            layout.claudeHome().resolve("skills").resolve(unit.name()),
                            ProjectionKind.SYMLINK, null),
                    new dev.skillmanager.bindings.Projection(
                            bindingId, source,
                            layout.codexHome().resolve("skills").resolve(unit.name()),
                            ProjectionKind.SYMLINK, null),
                    new dev.skillmanager.bindings.Projection(
                            bindingId, source,
                            layout.geminiHome().resolve("skills").resolve(unit.name()),
                            ProjectionKind.SYMLINK, null));
            case PLUGIN -> List.of(
                    new dev.skillmanager.bindings.Projection(
                            bindingId, source,
                            layout.claudeHome().resolve("plugins").resolve(unit.name()),
                            ProjectionKind.SYMLINK, null));
            case DOC, HARNESS, REPO -> List.of();
        };
    }

    private String resolvedUnitName(
            SkillProject project,
            SkillProject.ProjectUnitRef ref,
            List<SkillProjectLock.ResolvedUnit> resolvedUnits
    ) throws IOException {
        Optional<String> fromCoord = unitName(ref.reference(), project.projectRoot());
        if (fromCoord.isPresent()) return fromCoord.get();

        String expectedOrigin = expectedOrigin(ref);
        List<SkillProjectLock.ResolvedUnit> matches = new ArrayList<>();
        for (SkillProjectLock.ResolvedUnit unit : resolvedUnits == null
                ? List.<SkillProjectLock.ResolvedUnit>of()
                : resolvedUnits) {
            if (unit.kind() != ref.kind()) continue;
            if (UnitStore.sameOrigin(expectedOrigin, unit.source())) matches.add(unit);
        }
        if (matches.size() == 1) return matches.get(0).name();
        throw new IOException("could not determine " + ref.kind().name().toLowerCase()
                + " name for " + ref.source());
    }

    private void reconcileMaterializedBindings(
            List<Binding> desiredBindings,
            SkillProjectLock previousLock,
            dev.skillmanager.bindings.ChildHomeHarnessInstaller.Layout layout,
            SkillStore bindingSourceStore
    ) throws IOException {
        List<SkillEffect> effects = new ArrayList<>();
        Set<String> desiredIds = new LinkedHashSet<>();
        for (Binding b : desiredBindings) desiredIds.add(b.bindingId());

        if (previousLock != null && !previousLock.bindings().isEmpty()) {
            BindingStore bindingStore = new BindingStore(store);
            for (SkillProjectLock.ProjectBinding row : previousLock.bindings()) {
                if (desiredIds.contains(row.bindingId())) continue;
                BindingStore.LocatedBinding located =
                        bindingStore.findById(row.bindingId()).orElse(null);
                if (located != null) {
                    List<dev.skillmanager.bindings.Projection> projections =
                            new ArrayList<>(located.binding().projections());
                    Collections.reverse(projections);
                    for (var p : projections) {
                        effects.add(new SkillEffect.UnmaterializeProjection(p));
                    }
                    effects.add(new SkillEffect.RemoveBinding(located.unitName(), located.binding().bindingId()));
                    continue;
                }
                addMissingLedgerProjectAgentRemoval(effects, row, layout, bindingSourceStore);
            }
        }

        for (Binding b : desiredBindings) {
            for (var p : b.projections()) {
                effects.add(new SkillEffect.MaterializeProjection(p, b.conflictPolicy()));
            }
            effects.add(new SkillEffect.CreateBinding(b));
        }
        if (effects.isEmpty()) return;
        Program<Integer> program = new Program<>(
                "project-bind-" + UUID.randomUUID(),
                effects,
                receipts -> {
                    int failures = 0;
                    for (var r : receipts) {
                        if (r.status() == dev.skillmanager.effects.EffectStatus.FAILED
                                || r.status() == dev.skillmanager.effects.EffectStatus.PARTIAL) failures++;
                    }
                    return failures;
                });
        Executor.Outcome<Integer> outcome = new Executor(store, gateway).run(program);
        if (outcome.result() != 0) {
            throw new IOException("project binding materialization failed with "
                    + outcome.result() + " failed effect(s)");
        }
    }

    private void addMissingLedgerProjectAgentRemoval(
            List<SkillEffect> effects,
            SkillProjectLock.ProjectBinding row,
            dev.skillmanager.bindings.ChildHomeHarnessInstaller.Layout layout,
            SkillStore bindingSourceStore
    ) throws IOException {
        if (!row.bindingId().contains(":unit:")) return;
        if (row.unitKind() != UnitKind.SKILL && row.unitKind() != UnitKind.PLUGIN) return;

        Path source = bindingSourceStore.unitDir(row.unitName(), row.unitKind()).toAbsolutePath().normalize();
        List<dev.skillmanager.bindings.Projection> ownedProjections = new ArrayList<>();
        for (dev.skillmanager.bindings.Projection projection : ProjectRemoveUseCase.projectAgentProjections(
                row.bindingId(), source, layout, row.unitName(), row.unitKind())) {
            if (ProjectRemoveUseCase.isProjectOwnedSymlink(projection.destPath(), source)) {
                ownedProjections.add(projection);
            }
        }
        if (ownedProjections.isEmpty()) return;

        Collections.reverse(ownedProjections);
        for (var projection : ownedProjections) {
            effects.add(new SkillEffect.UnmaterializeProjection(projection));
        }
        effects.add(new SkillEffect.RemoveBinding(row.unitName(), row.bindingId()));
    }

    private List<SkillProjectLock.ResolvedUnit> collectResolvedUnits(
            SkillProject project,
            List<String> directResolvedNames
    ) throws IOException {
        Map<String, SkillProjectLock.ResolvedUnit> rows = new LinkedHashMap<>();
        Set<String> directNames = new LinkedHashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (SkillProject.ProjectUnitRef ref : installableRefs(project)) {
            Optional<String> name =
                    installedUnitName(ref.reference(), project.projectRoot(), store);
            if (name.isEmpty()) continue;
            directNames.add(name.get());
            queue.add(name.get());
        }
        for (String name : directResolvedNames == null ? List.<String>of() : directResolvedNames) {
            if (name == null || name.isBlank()) continue;
            directNames.add(name);
            queue.add(name);
        }
        UnitStore unitStore = new UnitStore(store);
        while (!queue.isEmpty()) {
            String name = queue.removeFirst();
            if (rows.containsKey(name)) continue;
            if (!store.containsUnit(name)
                    && dev.skillmanager.lifecycle.UnitSupersession.servedByCarrier(name, directNames)) {
                // #175: named by an older unit, retired into a carrier this
                // project declares — the carrier's row covers it.
                continue;
            }
            AgentUnit unit = store.loadUnit(name).orElseThrow(() ->
                    new IOException("project resolved unit is not installed: " + name));
            String source = unitStore.read(name)
                    .map(u -> u.origin() == null ? null : u.origin())
                    .orElse(null);
            rows.put(name, new SkillProjectLock.ResolvedUnit(
                    unit.name(),
                    unit.kind(),
                    unit.version(),
                    source,
                    directNames.contains(name)));
            for (UnitReference child : unit.references()) {
                Optional<String> childName = installedUnitName(child, unit.sourcePath(), store);
                if (childName.isEmpty() && dev.skillmanager.lifecycle.UnitSupersession
                        .referenceServedByCarrier(child, directNames)) {
                    // #175: an older unit names the moved unit's former repository;
                    // the carrier this project declares serves it.
                    continue;
                }
                if (childName.isEmpty()) {
                    throw new IOException("project dependency closure is missing "
                            + child.coord().render() + " declared by " + unit.name()
                            + "; run skill-manager sync " + unit.name()
                            + " or reinstall the declaring unit");
                }
                if (!rows.containsKey(childName.get())) {
                    queue.add(childName.get());
                }
            }
        }
        return new ArrayList<>(rows.values());
    }

    private final java.util.Set<String> warnedRetiredCarrier = new java.util.HashSet<>();

    private final java.util.Set<String> warnedServedByCarrier = new java.util.HashSet<>();

    private static List<SkillProject.ProjectUnitRef> allInstallRefs(SkillProject project) {
        List<SkillProject.ProjectUnitRef> refs = new ArrayList<>();
        for (var r : project.skills()) if (r.install()) refs.add(r);
        for (var r : project.plugins()) if (r.install()) refs.add(r);
        for (var r : project.docs()) if (r.install()) refs.add(r);
        for (var r : project.harnesses()) if (r.install()) refs.add(r);
        return refs;
    }

    private List<SkillProject.ProjectUnitRef> installableRefs(SkillProject project) {
        List<SkillProject.ProjectUnitRef> refs = new ArrayList<>();
        // #175: a retired unit whose carrier the SAME project declares is served
        // by the carrier. Installing and locking it standalone would undo the
        // migration on every resolve. The carrier counts as declared under ANY
        // entry that installs it — `[skills.skill-publisher]` from the old
        // repository name installs skt just as `[plugins.skt]` does.
        java.util.Set<String> declared = new java.util.HashSet<>();
        for (var r : allInstallRefs(project)) {
            declared.add(r.alias());
            unitName(r.reference(), project.projectRoot()).ifPresent(declared::add);
            Coord c = r.reference().coord();
            if (c instanceof Coord.SubElement sub) c = sub.unitCoord();
            if (c instanceof Coord.DirectGit g) {
                dev.skillmanager.lifecycle.UnitSupersession.carrierForSource(g.url()).ifPresent(declared::add);
            }
        }
        for (var r : project.skills()) {
            if (!r.install()) continue;
            var retired = dev.skillmanager.lifecycle.UnitSupersession.retirementNamedBy(r.reference())
                    .or(() -> dev.skillmanager.lifecycle.UnitSupersession.retirementFor(r.alias()));
            // ANY serving carrier, not just the current one. SI-18 renamed the
            // carrier from `skt` to `tla-spec-dev`, and a manifest written
            // before that rename declares the old name — which is exactly the
            // manifest this branch exists for. Matching only the current name
            // would reinstall the standalone and re-plant the claim that
            // blocked the 0.27.0 migration from retiring it (#175), for every
            // project that had not been edited yet.
            String servedBy = retired.isPresent()
                    ? dev.skillmanager.lifecycle.UnitSupersession.servingCarriers(retired.get())
                            .stream().filter(declared::contains).findFirst().orElse(null)
                    : null;
            if (servedBy != null) {
                // installableRefs runs once for install and once for the lock;
                // the operator is told once. The message names the carrier the
                // MANIFEST declares, not the current one, so it matches what
                // the reader is looking at.
                if (warnedServedByCarrier.add(project.name() + "\u0000" + r.alias())) dev.skillmanager.util.Log.warn(
                        "%s: [skills.%s] is served by the %s plugin now — nothing is installed for it. "
                                + "Delete that block from skill-project.toml; references to %s need no edits.",
                        project.name(), r.alias(), servedBy, retired.get().unit());
                continue;
            }
            refs.add(r);
        }
        for (var r : project.plugins()) {
            if (!r.install()) continue;
            warnIfRetiredCarrier(project, r);
            refs.add(r);
        }
        for (var r : project.docs()) if (r.install()) refs.add(r);
        for (var r : project.harnesses()) if (r.install()) refs.add(r);
        return refs;
    }

    /**
     * Tell the operator when a declared plugin block IS a retired carrier, and
     * name the block that replaces it.
     *
     * <h2>The silence this ends</h2>
     *
     * <p>Measured across 86 skill projects on one machine: 14 declare
     * {@code [plugins.skt]}, the single most common shape, and resolving one
     * INSTALLS THE STANDALONE skt beside {@code tla-spec-dev} — the coordinate
     * still ships skt 0.8.2 — recreating the exact duplicate the migration
     * removes. Nothing refused it, nothing warned, and no retirement fires,
     * because retirement keys on the CARRIER arriving and skt is a passenger
     * now. {@code skt status} is silent too: its migration block detects
     * retired SKILL declarations and a carrier-declared-as-a-skill, and
     * {@code [plugins.skt]} is neither.
     *
     * <p>So the one command an operator runs to migrate a project quietly did
     * the opposite, in the most common case, without saying anything.
     *
     * <h2>Why a warning and not a refusal</h2>
     *
     * <p>The block still resolves — that is the whole problem — and refusing
     * would break every unmigrated project at once rather than migrate it. The
     * operator is told exactly what to write, the resolve proceeds, and
     * installing the carrier retires the standalone on the way past.
     */
    private void warnIfRetiredCarrier(SkillProject project, SkillProject.ProjectUnitRef ref) {
        var retired = dev.skillmanager.lifecycle.UnitSupersession.retirementFor(ref.alias());
        Coord c = ref.reference().coord();
        if (c instanceof Coord.SubElement sub) c = sub.unitCoord();
        String bySource = c instanceof Coord.DirectGit g
                ? dev.skillmanager.lifecycle.UnitSupersession.carrierForSource(g.url()).orElse(null)
                : null;
        // Either the block's NAME is a retired unit (`[plugins.skt]`), or its
        // COORD is a repository the current carrier used to be published from
        // (`github:haydenrear/skill-publisher-skill`). A block already naming
        // the current carrier matches neither and stays silent.
        String carrier = retired.map(dev.skillmanager.lifecycle.UnitSupersession.Retirement::carrier)
                .orElse(bySource);
        if (carrier == null || carrier.equals(ref.alias())) return;
        if (!warnedRetiredCarrier.add(project.name() + "\u0000" + ref.alias())) return;
        dev.skillmanager.util.Log.warn(
                "%s: [plugins.%s] names a unit that is not published any more — it installs a second, "
                        + "separately updatable copy of what %s already carries. Replace that block with "
                        + "[plugins.%s] source = \"%s\". References and imports naming %s need no edits; "
                        + "they resolve to the carrier's copy.",
                project.name(), ref.alias(), carrier, carrier,
                dev.skillmanager.lifecycle.UnitSupersession.installCoordFor(carrier), ref.alias());
    }

    private void validateExpectedKind(SkillProject.ProjectUnitRef ref, String expectedName) throws IOException {
        if (expectedName == null) return;
        Optional<AgentUnit> installed = store.loadUnit(expectedName);
        if (installed.isEmpty()) return;
        if (installed.get().kind() != ref.kind()) {
            throw new IOException("project dependency " + ref.alias()
                    + " expected " + ref.kind() + " but installed " + installed.get().kind());
        }
    }

    private Optional<String> installedNameFromOrigin(SkillProject.ProjectUnitRef ref) throws IOException {
        Coord c = ref.reference().coord();
        if (c instanceof Coord.SubElement s) c = s.unitCoord();
        if (!(c instanceof Coord.DirectGit g)) return Optional.empty();
        return new UnitStore(store).findInstalledNameByOrigin(g.url(), g.subpath());
    }

    /**
     * The installed unit name a declared ref would resolve to, without a
     * network round trip: the coord's own name, else the installed unit whose
     * recorded origin is this coord's git URL.
     *
     * <p>Package-private rather than private since DEF-096:
     * {@link ProjectManifestRealization} answers "does this home hold what its
     * manifest declares" and must ask the question the resolver itself asks. A
     * second spelling of it is how the two would come to disagree about which
     * units a manifest names, which is the shape this epic has paid for
     * repeatedly.
     */
    static Optional<String> installedUnitName(
            UnitReference ref,
            Path baseRoot,
            SkillStore lookupStore
    ) throws IOException {
        Optional<String> named = unitName(ref, baseRoot);
        if (named.isPresent()) return named;
        Coord c = ref.coord();
        if (c instanceof Coord.SubElement s) c = s.unitCoord();
        if (!(c instanceof Coord.DirectGit g)) return Optional.empty();
        return new UnitStore(lookupStore).findInstalledNameByOrigin(g.url(), g.subpath());
    }

    private String discoverTopLevelName(SkillProject.ProjectUnitRef ref, Path baseRoot) throws IOException {
        InstallSource source = installSource(ref, baseRoot);
        var outcome = new Resolver(store).resolveAll(
                List.of(new Resolver.Coord(source.source(), source.version())));
        try {
            if (!outcome.failures().isEmpty()) {
                int code = TransitiveFailures.exitCodeFor(outcome.failures());
                String reason = outcome.failures().get(0).reason();
                throw new IOException("project dependency resolve failed for "
                        + ref.alias() + " (" + ref.source() + "), exit=" + code
                        + ", errors=" + outcome.failures().size()
                        + ": " + reason);
            }
            if (outcome.graph().resolved().isEmpty()) return null;
            var topLevel = outcome.graph().resolved().get(0);
            if (topLevel.unit().kind() != ref.kind()) {
                throw new IOException("project dependency " + ref.alias()
                        + " expected " + ref.kind() + " but resolved " + topLevel.unit().kind());
            }
            return topLevel.name();
        } finally {
            outcome.graph().cleanup();
        }
    }

    private record InstallSource(String source, String version) {}

    private static InstallSource installSource(SkillProject.ProjectUnitRef ref, Path baseRoot) {
        Coord c = ref.reference().coord();
        if (c instanceof Coord.SubElement s) c = s.unitCoord();
        String revision = blankToNull(ref.revision());
        return switch (c) {
            case Coord.Local l -> {
                Path p = Path.of(l.path());
                Path resolved = p.isAbsolute() ? p : baseRoot.resolve(p).normalize();
                yield new InstallSource(resolved.toString(), null);
            }
            case Coord.Kinded k -> new InstallSource(k.name(), firstNonBlank(revision, k.version()));
            case Coord.Bare b -> new InstallSource(b.name(), firstNonBlank(revision, b.version()));
            case Coord.DirectGit g -> new InstallSource(g.source(), firstNonBlank(revision, g.ref()));
            case Coord.SubElement ignored -> throw new IllegalStateException("handled above");
        };
    }

    private static String expectedOrigin(SkillProject.ProjectUnitRef ref) {
        Coord c = ref.reference().coord();
        if (c instanceof Coord.SubElement s) c = s.unitCoord();
        return switch (c) {
            case Coord.DirectGit g -> g.url();
            case Coord.Local l -> {
                Path p = Path.of(l.path());
                yield p.toAbsolutePath().normalize().toString();
            }
            case Coord.Bare b -> b.name();
            case Coord.Kinded k -> k.name();
            case Coord.SubElement ignored -> null;
        };
    }

    private static Optional<String> unitName(UnitReference ref, Path baseRoot) {
        Coord c = ref.coord();
        if (c instanceof Coord.SubElement s) c = s.unitCoord();
        return switch (c) {
            case Coord.Bare b -> Optional.ofNullable(blankToNull(b.name()));
            case Coord.Kinded k -> Optional.ofNullable(blankToNull(k.name()));
            case Coord.Local l -> unitNameFromLocal(l, baseRoot);
            case Coord.DirectGit ignored -> Optional.empty();
            case Coord.SubElement ignored -> Optional.empty();
        };
    }

    private static Optional<String> unitNameFromLocal(Coord.Local local, Path baseRoot) {
        Path p = Path.of(local.path());
        Path dir = p.isAbsolute() ? p : baseRoot.resolve(p).normalize();
        try {
            if (dev.skillmanager.model.PluginParser.looksLikePlugin(dir)) {
                return Optional.of(dev.skillmanager.model.PluginParser.load(dir).name());
            }
            if (dev.skillmanager.model.HarnessParser.looksLikeHarness(dir)) {
                return Optional.of(dev.skillmanager.model.HarnessParser.load(dir).name());
            }
            if (dev.skillmanager.model.DocRepoParser.looksLikeDocRepo(dir)) {
                return Optional.of(dev.skillmanager.model.DocRepoParser.load(dir).name());
            }
            Path skillMd = dir.resolve(dev.skillmanager.model.SkillParser.SKILL_FILENAME);
            if (java.nio.file.Files.isRegularFile(skillMd)) {
                return Optional.of(dev.skillmanager.model.SkillParser.load(dir).name());
            }
        } catch (IOException ignored) {}
        return Optional.empty();
    }

    private static String selectedSubElement(UnitReference ref) {
        return ref.coord() instanceof Coord.SubElement s ? s.elementName() : null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }
}
