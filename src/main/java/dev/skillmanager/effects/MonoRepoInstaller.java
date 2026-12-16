package dev.skillmanager.effects;

import dev.skillmanager.app.InstallUseCase;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.Coord;
import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoManifest.Member;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitRepo;
import dev.skillmanager.store.Fetcher;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.ProvisionHomeCheckout;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.UnitLocator;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Installs a mono-repo: ONE checkout, and one installed record per member
 * (MRC-10, #473; {@code InstallMonoRepo} in {@code MonoRepoInternal} and
 * {@code MonoRepoSyncInternal}).
 *
 * <h2>Where the checkout goes</h2>
 *
 * <ol>
 *   <li><b>The project is the mono-repo.</b> The coordinate names the
 *       directory that holds this home (or the repository that directory is a
 *       checkout of). Nothing is cloned: the records point into the project.</li>
 *   <li><b>This home has no parent.</b> It takes the primary clone, at
 *       {@code <home>/repos/<name>}.</li>
 *   <li><b>This home has a parent that holds the repository.</b> It is
 *       provisioned from the parent ({@link ProvisionHomeCheckout}): a detached
 *       git worktree of the primary clone by default.</li>
 *   <li><b>This home has a parent that does not hold it.</b> Refused, naming
 *       the root home. The primary clone belongs in the root, and a command
 *       run in a child home does not install into another home.</li>
 * </ol>
 *
 * <h2>What is not refused</h2>
 *
 * <p>A member whose bare name another installed unit already has. The
 * identity of a member is {@code <repo>/<unit>}; the bare name is refused at
 * LOOKUP when it is ambiguous ({@link UnitLocator}), never here.
 *
 * <h2>What is not added</h2>
 *
 * <p>No hook, and no agent registration beyond what every unit gets
 * ({@code InstallingAMonoRepoAddsNoHook}). After the checkout and the records
 * are in place the members go through the same dependency plan, policy gate,
 * agent projection, marketplace and lock as any unit
 * ({@link InstallUseCase#buildProgramForPlacedUnits}).
 */
public final class MonoRepoInstaller {

    /** Nothing was installed: a refusal, or a clone that failed. */
    public static final int NOT_INSTALLED_EXIT_CODE = 4;

    private MonoRepoInstaller() {}

    /** How the caller wants the install carried out: {@code install}'s own flags. */
    public record Options(boolean yes, boolean dryRun, boolean withGateway, boolean bindDefault,
                          boolean forceScripts, boolean json) {}

    /**
     * What an install did.
     *
     * @param exitCode 0, or why not
     * @param repo     the repository's name, when it was read
     * @param holding  what this home holds for it now
     * @param checkout the directory this home reads
     * @param members  the qualified names of the members recorded
     */
    public record Outcome(int exitCode, String repo, Holding holding, Path checkout, List<String> members) {
        static Outcome refused() {
            return new Outcome(NOT_INSTALLED_EXIT_CODE, null, Holding.NONE, null, List.of());
        }
    }

    /**
     * True iff {@code source} names a mono-repo: a local directory whose root
     * holds the manifest, or a git repository whose root holds it at
     * {@code version}. A coordinate that names a SUBDIRECTORY ({@code #:path})
     * names one unit, installed alone, and is never a mono-repo install.
     */
    public static boolean names(SkillStore store, String source, String version) {
        if (source == null || source.isBlank()) return false;
        String trimmed = source.trim();
        String local = trimmed.startsWith("file:") ? trimmed.substring("file:".length()) : trimmed;
        Optional<Coord.DirectGit> git = Coord.gitSource(local);
        if (git.isPresent()) {
            if (git.get().subpath() != null) return false;
            String ref = version != null && !version.isBlank() ? version : git.get().ref();
            return Fetcher.remoteHolds(cloneUrl(local, git.get()), ref, store.cacheDir(),
                    MonoRepoParser.FILENAME);
        }
        try {
            return MonoRepoParser.looksLikeMonoRepo(Path.of(local));
        } catch (RuntimeException notAPath) {
            return false;
        }
    }

    /** Install the mono-repo {@code source} names into {@code store}. */
    public static Outcome install(SkillStore store, GatewayConfig gw, String source, String version,
                                  Options opts) {
        Path staging = null;
        try {
            String trimmed = source.trim();
            String local = trimmed.startsWith("file:") ? trimmed.substring("file:".length()) : trimmed;
            Optional<Coord.DirectGit> git = Coord.gitSource(local);
            boolean remote = git.isPresent();
            String origin = remote ? cloneUrl(local, git.get())
                    : Path.of(local).toAbsolutePath().normalize().toString();
            String ref = version != null && !version.isBlank() ? version : (remote ? git.get().ref() : null);
            InstalledUnit.InstallSource installSource = remote
                    ? InstalledUnit.InstallSource.GIT : InstalledUnit.InstallSource.LOCAL_FILE;

            // Read the manifest before anything is placed.
            Path readFrom;
            if (remote) {
                staging = Files.createTempDirectory(store.cacheDir(), "stage-repo-");
                readFrom = Fetcher.fetch(source, version, staging, store).dir();
            } else {
                readFrom = Path.of(origin);
            }
            if (!MonoRepoParser.looksLikeMonoRepo(readFrom)) {
                Log.error("%s holds no %s at its root", source, MonoRepoParser.FILENAME);
                return Outcome.refused();
            }
            MonoRepoManifest manifest = MonoRepoParser.load(readFrom);
            String repo = manifest.name();
            // Read the member list now, so a manifest that lists a directory
            // holding no unit is refused before anything is placed.
            MonoRepoParser.members(manifest, readFrom);

            if (MonoRepos.isInstalled(store, repo)) {
                Log.error("mono-repo '%s' is already installed in %s (%s). Syncing a mono-repo is "
                                + "`skill-manager sync %s`.",
                        repo, store.root(), MonoRepos.holding(store, repo).wire(), repo);
                return Outcome.refused();
            }
            if (store.containsUnit(repo)) {
                Log.error("'%s' is already the name of an installed unit; a mono-repo and a unit "
                        + "cannot share a name, since <repo>/<unit> would not say which", repo);
                return Outcome.refused();
            }

            Path project = projectOf(store);
            boolean projectIsRepo = project != null && MonoRepoParser.looksLikeMonoRepo(project)
                    && (!remote ? sameDirectory(project, readFrom)
                            : repo.equals(MonoRepoParser.load(project).name())
                                    && sameRepository(origin, GitOps.originUrl(project)));

            if (opts.dryRun()) {
                Log.info("dry run: would install mono-repo %s@%s (%s)", repo, manifest.version(),
                        projectIsRepo ? "the project is the mono-repo: no checkout is made"
                                : "one checkout at " + MonoRepos.homeCheckout(store, repo));
                for (Member m : MonoRepoParser.members(manifest, readFrom)) {
                    Log.info("dry run:   member %s (%s) at %s",
                            MonoRepos.qualified(repo, m.name()), m.kind().name().toLowerCase(), m.path());
                }
                return new Outcome(0, repo, Holding.NONE, null, List.of());
            }

            Path checkout;
            boolean placedHere = false;
            if (projectIsRepo) {
                if (!GitOps.isGitRepo(project)) {
                    Log.error("%s is not a git repository; a mono-repo is a git repository", project);
                    return Outcome.refused();
                }
                String projectOrigin = GitOps.originUrl(project);
                MonoRepos.restate(store, MonoRepoParser.load(project), project, MonoRepos.PLACE_PROJECT,
                        projectOrigin == null || projectOrigin.isBlank() ? null : projectOrigin,
                        installSource);
                checkout = project;
            } else {
                Optional<SkillStore> ancestor = MonoRepos.ancestorHolding(store, repo);
                SkillStore root = MonoRepos.rootOf(store);
                if (ancestor.isPresent()) {
                    ProvisionHomeCheckout.Outcome provisioned =
                            ProvisionHomeCheckout.provision(nearestParent(store), store, repo, null);
                    for (String note : provisioned.notes()) Log.warn("%s", note);
                    if (provisioned.holding() == Holding.NONE) {
                        Log.error("the repos cache class resolves to none in this home (%s); "
                                + "mono-repo '%s' is not provisioned here", provisioned.decision(), repo);
                        return Outcome.refused();
                    }
                    checkout = provisioned.checkout();
                } else if (!sameDirectory(root.root(), store.root())) {
                    Log.error("mono-repo '%s' is not installed in the root home %s. The primary "
                                    + "clone belongs there, and this home takes a git worktree of "
                                    + "it. Install it in the root first: "
                                    + "SKILL_MANAGER_HOME=%s skill-manager install %s",
                            repo, root.root(), root.root(), source);
                    return Outcome.refused();
                } else {
                    if (!remote && !GitOps.isGitRepo(readFrom)) {
                        Log.error("%s is not a git repository; a mono-repo is installed from one "
                                + "(its checkout is a clone, and its members are recorded as "
                                + "git-tracked)", readFrom);
                        return Outcome.refused();
                    }
                    checkout = MonoRepos.homeCheckout(store, repo);
                    if (Files.exists(checkout, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        Log.error("%s already exists and no record says what it is; move it "
                                + "aside to install '%s'", checkout, repo);
                        return Outcome.refused();
                    }
                    Fs.ensureDir(checkout.getParent());
                    if (remote) {
                        moveInto(readFrom, checkout);
                        GitOps.refreshIndex(checkout);
                    } else if (!GitOps.clone(checkout, origin, ref)) {
                        Fs.deleteRecursive(checkout);
                        Log.error("could not clone %s", origin);
                        return Outcome.refused();
                    }
                    GitOps.setOrigin(checkout, origin);
                    placedHere = true;
                    MonoRepos.restate(store, MonoRepoParser.load(checkout), checkout, null, origin,
                            installSource);
                }
            }

            UnitLocator locator = new UnitLocator(store);
            List<UnitLocator.Found> members = locator.members(repo);
            List<String> names = members.stream().map(UnitLocator.Found::name).toList();
            Log.ok("mono-repo %s@%s: %s at %s, %d member(s)", repo, manifest.version(),
                    MonoRepos.holding(store, repo).wire(), checkout, members.size());

            for (UnitLocator.Found member : members) {
                if (member.kind() != dev.skillmanager.model.UnitKind.SKILL
                        && member.kind() != dev.skillmanager.model.UnitKind.PLUGIN) continue;
                Optional<UnitLocator.Found> holder = locator.flatNameHolder(member.leaf(), member.kind());
                if (holder.isPresent() && !holder.get().name().equals(member.name())) {
                    Log.warn("%s is installed and addressable by that name, but an agent's skills and "
                                    + "plugins are flat and %s already goes by '%s' there: %s is not "
                                    + "projected into any agent", member.name(), holder.get().name(),
                            member.leaf(), member.name());
                }
            }

            boolean[] rolledBack = {false};
            int exit = runMemberProgram(store, gw, members, source, remote, opts, rolledBack);
            if (exit == GATE_REFUSED) {
                // The plan was refused before anything ran for the members:
                // leave the home as it was.
                undoPlacement(store, repo, checkout, placedHere);
                return Outcome.refused();
            }
            if (rolledBack[0]) {
                // MRC-17 (#496): a member program that failed and was rolled
                // back used to return with the repository's record, every
                // member's record and the checkout in place, so the home said
                // "installed" while the install said "failed". A single-unit
                // install that rolls back keeps nothing; neither does this.
                boolean undone = undoPlacement(store, repo, checkout, placedHere);
                int code = exit != 0 ? exit : NOT_INSTALLED_EXIT_CODE;
                if (undone) {
                    Log.error("mono-repo '%s' was not installed: the install of its members failed "
                            + "and was rolled back, and its records and the checkout this install "
                            + "made were removed. Nothing of it is left in %s.", repo, store.root());
                    return new Outcome(code, repo, Holding.NONE, null, List.of());
                }
                return new Outcome(code, repo, MonoRepos.holding(store, repo), checkout, names);
            }
            if (exit != 0) {
                // MRC-17 (#496): kept on purpose, as a single-unit install
                // keeps a unit whose CLI was refused or whose markdown imports
                // were reported. It used to be kept without a word.
                Log.warn("mono-repo '%s' IS installed (its records and checkout are kept), and the "
                                + "install reported a problem above (exit %d). Fix it, then run: %s",
                        repo, exit, (dev.skillmanager.store.HomeDescriptor.cliInvocation(store.root())
                                + " sync " + dev.skillmanager.store.HomeDescriptor.shellQuote(repo) + " "
                                + dev.skillmanager.store.HomeDescriptor.homeArg(store.root())).strip());
            }
            return new Outcome(exit, repo, MonoRepos.holding(store, repo), checkout, names);
        } catch (IOException | RuntimeException failed) {
            Log.error("could not install mono-repo %s: %s", source, failed.getMessage());
            return Outcome.refused();
        } finally {
            if (staging != null) {
                try { Fs.deleteRecursive(staging); } catch (IOException ignored) {}
            }
        }
    }

    private static final int GATE_REFUSED = -1;

    /**
     * Take back what this install placed for {@code repo}: its records, and
     * the checkout by what the home holds. MRC-17 (#496): a git worktree this
     * install provisioned used to be left registered in the primary clone
     * with a warning; it now goes the way {@code repo release} removes one
     * ({@link dev.skillmanager.store.MonoRepoCustody#release}), never by a
     * recursive delete. The project checkout is never removed.
     *
     * @return false when something of it is still in the home (said on stderr)
     */
    private static boolean undoPlacement(SkillStore store, String repo, Path checkout, boolean placedHere) {
        try {
            if (placedHere) {
                // The primary clone this install made moments ago.
                MonoRepos.forget(store, repo);
                Fs.deleteRecursive(checkout);
            } else {
                dev.skillmanager.store.MonoRepoCustody.release(store, repo);
            }
            return true;
        } catch (IOException | RuntimeException failed) {
            Log.error("mono-repo '%s' could not be taken back out of %s: %s. Run: %s", repo, store.root(),
                    failed.getMessage(), (dev.skillmanager.store.HomeDescriptor.cliInvocation(store.root())
                            + " repo release " + dev.skillmanager.store.HomeDescriptor.shellQuote(repo) + " "
                            + dev.skillmanager.store.HomeDescriptor.homeArg(store.root())).strip());
            return false;
        }
    }

    /** Dependencies, projections and the lock for the members, as for any unit. */
    private static int runMemberProgram(SkillStore store, GatewayConfig gw,
                                        List<UnitLocator.Found> members, String source, boolean remote,
                                        Options opts, boolean[] rolledBack) throws IOException {
        if (members.isEmpty()) return 0;
        ResolvedGraph graph = new ResolvedGraph();
        for (UnitLocator.Found member : members) {
            AgentUnit unit = UnitLocator.load(member);
            graph.add(new ResolvedGraph.Resolved(unit.name(), unit.version(), source,
                    remote ? ResolvedGraph.SourceKind.GIT : ResolvedGraph.SourceKind.LOCAL,
                    null, 0, null, unit, false, List.of()));
        }
        StagedProgram<InstallUseCase.Report> program = InstallUseCase.buildProgramForPlacedUnits(
                store, gw, graph, opts.yes(), opts.withGateway(), opts.bindDefault(), opts.forceScripts());
        Executor.Outcome<InstallUseCase.Report> outcome =
                new Executor(store, gw, opts.json()).runStaged(program);
        InstallUseCase.Report report = outcome.result();
        if (outcome.rolledBack()) {
            rolledBack[0] = true;
            Log.warn("install rolled back %d effect(s) for the members", outcome.applied().size());
        }
        // A typed halt (the policy gate) stopped the program before anything
        // was installed for a member.
        if (report.exitCode() == 5 || report.exitCode() == 6) return GATE_REFUSED;
        if (report.exitCode() != 0) return report.exitCode();
        if (!report.cliRefusals().isEmpty()) return InstallUseCase.Report.CLI_REFUSED_EXIT_CODE;
        if (report.markdownImportViolations() > 0) {
            return dev.skillmanager.validation.MarkdownImportValidator.EXIT_CODE;
        }
        return 0;
    }

    /** The directory that holds {@code store}'s home, or null. */
    private static Path projectOf(SkillStore store) {
        Path root = store.root().toAbsolutePath().normalize();
        return root.getParent();
    }

    private static SkillStore nearestParent(SkillStore store) throws IOException {
        Path parent = dev.skillmanager.policy.CacheResolver.parentHome(store);
        if (parent == null) throw new IOException(store.root() + " has no parent home");
        return new SkillStore(parent);
    }

    private static boolean sameDirectory(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    private static boolean sameRepository(String a, String b) {
        String ia = UnitRepo.identity(a);
        String ib = UnitRepo.identity(b);
        return ia != null && ia.equals(ib);
    }

    /** The URL git clones for a parsed git coordinate, as the fetcher spells it. */
    private static String cloneUrl(String source, Coord.DirectGit git) {
        String url = git.url();
        return source.startsWith("github:") && !url.endsWith(".git") ? url + ".git" : url;
    }

    private static void moveInto(Path staged, Path dest) throws IOException {
        try {
            Files.move(staged, dest);
        } catch (IOException acrossFilesystems) {
            Fs.copyRecursive(staged, dest);
            Fs.deleteRecursive(staged);
        }
    }
}
