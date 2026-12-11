package dev.skillmanager.repo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager.cli.installer.InstallerRegistry;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.lock.CliPin;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * A mono-repo's build runner as one home sees it (MRC-13, #476;
 * {@code MonoRepoBuildInternal}).
 *
 * <p>skill-manager wraps an existing task runner, moon, and builds none of
 * its own. It does four things, all here:
 *
 * <ol>
 *   <li><b>Pins and provisions</b> the runner. The version in the manifest's
 *       {@code [build]} table is installed through the npm backend as
 *       {@code @moonrepo/cli@<version>} into {@code npm/<repo>} of the home,
 *       with a {@code cli-lock.toml} row, like any pinned CLI.</li>
 *   <li><b>Places the runner's output store</b> by the cache description. The
 *       store is the built-in cache directory {@value #STORE_DIR} of a
 *       mono-repo with a {@code [build]} table; its mode decides
 *       {@link #env the environment} a run gets and where the entries are.</li>
 *   <li><b>Reads the target list</b> from the runner
 *       ({@code moon query tasks}). Nothing is translated.</li>
 *   <li><b>Runs</b> the pinned runner in the checkout with that environment
 *       and the {@code wrap} prefix, and appends one line per run to a log.</li>
 * </ol>
 *
 * <h2>Freshness is the runner's answer</h2>
 *
 * <p>skill-manager computes no hash of a target's inputs
 * ({@code FreshnessIsTheRunnersAnswer}). moon 2.6.8 has no command that says
 * whether a target would be a cache hit without running it, so what is
 * reported is what the runner last said: the input hash, exit code and time of
 * the last run in this checkout (moon's own {@code lastRun.json}), whether
 * that run was a cache hit (this log), and whether the store still holds an
 * entry under that hash. Whether the inputs moved since is asked by running
 * the target, which on a hit restores the outputs in milliseconds.
 *
 * <h2>The store, per mode</h2>
 *
 * <table>
 *   <caption>Runner store by mode of the {@value #STORE_DIR} directory</caption>
 *   <tr><th>mode</th><th>where entries are</th><th>environment</th></tr>
 *   <tr><td>{@code shared} (default)</td><td>one directory per repository under
 *       the user's shared store, reached through symbolic links at the primary
 *       checkout's {@code .moon/cache/blobs} and {@code manifests}; a git
 *       worktree of that checkout uses it through moon's shared-worktree
 *       setting</td><td>content-addressed outputs on, shared worktree cache on</td></tr>
 *   <tr><td>{@code link}</td><td>the same store, read and never written: a miss
 *       builds here and is not archived</td><td>as shared, with {@code MOON_CACHE=read}</td></tr>
 *   <tr><td>{@code private}</td><td>this checkout's own {@code .moon/cache}</td>
 *       <td>shared worktree cache off</td></tr>
 *   <tr><td>{@code none}</td><td>nowhere</td><td>{@code MOON_CACHE=off}</td></tr>
 * </table>
 *
 * <p>The two workspace settings ({@code experiments.casOutputsCache} and
 * {@code cache.unstable_sharedWorktreeCache}) are also given through the
 * environment, so a run through this class shares whatever the workspace file
 * says. A workspace file that does not set them is reported as a problem,
 * because a bare {@code moon} in that checkout would not share; it is never
 * rewritten unless asked ({@link #provision} with {@code fixWorkspace}).
 */
public final class BuildRunner {

    /** Name of the built-in cache directory that is the runner's output store. */
    public static final String STORE_DIR = MonoRepoManifest.RUNNER_STORE_DIR;

    /** Its path in a checkout. */
    public static final String STORE_PATH = MonoRepoManifest.RUNNER_STORE_PATH;

    /** Version of the run-log line and of the {@code build} section of {@code repo show --json}. */
    public static final int RUN_LOG_SCHEMA = 1;

    /** How a target's freshness is asked: by running it; the runner has no dry query. */
    public static final String FRESHNESS = "runner-on-run";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> STORE_PARTS = List.of("blobs", "manifests");
    private static final List<String> PIPELINE_COMMANDS = List.of("run", "exec", "check", "ci");

    private BuildRunner() {}

    // ------------------------------------------------------------------ view

    /**
     * Everything about one mono-repo's runner in one home.
     *
     * @param checkout       the directory a run happens in
     * @param mainCheckout   the main working tree of the checkout's repository:
     *                       where moon keeps a store shared by its worktrees
     * @param linkedWorktree whether {@code checkout} is a git worktree of {@code mainCheckout}
     * @param mode           the resolved mode of the {@value #STORE_DIR} directory
     * @param binary         the pinned runner's executable, or null when not provisioned
     * @param installedVersion the version in {@code npm/<repo>}, or null
     * @param userStore      the directory under the user's shared store that {@code shared} places
     * @param store          where entries are read and written in this mode, or null for {@code none}
     * @param placed         whether the primary checkout's store parts are links into {@code userStore}
     * @param env            the environment a run is given, on top of the caller's
     * @param problems       what disagrees with the manifest: a pin this home holds at another
     *                       version, workspace settings that are not set
     * @param notes          states that are not disagreements: the runner is not provisioned
     *                       here yet, the store is still inside the checkout
     * @param refusal        why a run is refused in this home, or null
     */
    public record View(String repo, RepoBuild build, Holding holding, Path checkout, Path mainCheckout,
                       boolean linkedWorktree, Mode mode, CacheResolver.Decision decision,
                       Path binary, String installedVersion, CliLock.Entry lock,
                       Path userStore, Path store, boolean placed,
                       Workspace workspace, Map<String, String> env, Path runLog,
                       List<String> problems, List<String> notes, String refusal) {

        public boolean provisioned() { return binary != null; }

        public boolean pinMatches() { return build.version().equals(installedVersion); }

        public boolean readOnly() { return mode == Mode.LINK; }
    }

    /** What {@code .moon/workspace.yml} says about the two settings. */
    public record Workspace(Path file, boolean present, boolean casOutputsCache, boolean sharedWorktreeCache) {
        public boolean sharesAcrossWorktrees() { return casOutputsCache && sharedWorktreeCache; }
    }

    /** One target the runner lists: moon's {@code <project>:<task>}. */
    public record Target(String project, String task, String command, List<String> inputs,
                         List<String> outputs, List<String> outputFiles, String type) {
        public String target() { return project + ":" + task; }
    }

    /**
     * What the runner last said about a target in one checkout.
     *
     * @param hash       the runner's input hash for that run, or null
     * @param exitCode   the run's exit code, or null when unknown
     * @param at         when, ISO-8601 UTC, or null
     * @param cache      {@code "hit"}, {@code "miss"} or null when no log line says
     * @param commit     the checkout's commit at that run, from the log, or null
     * @param storeHolds whether the store this home reads holds an entry under {@code hash}
     * @param source     {@code "runner-state"} (moon's lastRun.json) or {@code "run-log"}
     */
    public record LastRun(String hash, Integer exitCode, String at, String cache, String commit,
                          boolean storeHolds, String source) {}

    /** One target of one run. */
    public record TargetRun(String target, String hash, String cache, String status, Integer exitCode,
                            long durationMs) {}

    public record RunResult(int exitCode, long wallMs, List<TargetRun> targets) {}

    public record Provisioned(View view, List<String> actions) {}

    /**
     * The runner of {@code repo} as this home sees it, or empty when the
     * mono-repo's manifest has no {@code [build]} table.
     *
     * @throws IOException when the home has no checkout to read, or the
     *     {@code [build]} table cannot be read
     */
    public static Optional<View> view(SkillStore store, String repo) throws IOException {
        Holding holding = MonoRepos.holding(store, repo);
        Path checkout = MonoRepos.checkout(store, repo).orElseThrow(() -> new IOException(
                "mono-repo '" + repo + "' has no checkout this home can read (" + holding.wire() + ")"));
        MonoRepoManifest manifest = MonoRepoParser.load(checkout);
        Optional<RepoBuild> declared = RepoBuild.of(manifest);
        if (declared.isEmpty()) return Optional.empty();
        RepoBuild build = declared.get();
        List<String> problems = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        boolean git = GitOps.isGitRepo(checkout);
        List<Path> trees = git ? GitOps.worktrees(checkout) : List.of();
        Path main = trees.isEmpty() ? checkout : trees.get(0);
        boolean linked = GitOps.isLinkedWorktree(checkout);

        CacheResolver resolver = CacheResolver.forHome(store, manifest.cacheForHome(), checkout);
        CacheResolver.Decision decision = null;
        for (CacheResolver.DirDecision dir : resolver.dirs()) {
            if (STORE_DIR.equals(dir.dir().name())) decision = dir.decision();
        }
        Mode mode = decision == null ? Mode.SHARED : decision.mode();
        if (mode == Mode.LAZY) {
            notes.add("cache directory " + STORE_DIR + " resolves to lazy (" + decision.source()
                    + "); the runner's store is filled on use in every mode, so it is held as shared");
            mode = Mode.SHARED;
        }

        Path userStore = userStore(store, repo, main);
        boolean placed = placed(main, userStore);
        Path storeDir = switch (mode) {
            case SHARED, LINK, LAZY -> placed ? userStore : main.resolve(STORE_PATH);
            case PRIVATE -> checkout.resolve(STORE_PATH);
            case NONE -> null;
        };

        Path prefix = prefix(store, repo);
        String installed = installedVersion(prefix);
        Path binary = installed == null ? null : executable(prefix);
        CliLock.Entry row = null;
        try {
            row = runnerRow(CliLock.load(store), repo);
        } catch (IOException | RuntimeException unreadable) {
            problems.add("cli-lock.toml could not be read: " + unreadable.getMessage());
        }
        String fix = "skill-manager repo provision " + repo + " --home " + store.root();
        if (binary == null) {
            notes.add("runner " + build.runner() + "@" + build.version() + " is not provisioned in this "
                    + "home (" + prefix + " holds no " + RepoBuild.MOON_PACKAGE + "): " + fix);
        } else if (!build.version().equals(installed)) {
            problems.add("runner pin mismatch: the manifest pins " + build.runner() + "@" + build.version()
                    + " and this home holds " + installed + " in " + prefix + ": " + fix);
        } else if (row != null) {
            String moved = CliPin.moved(row, build.dependency());
            if (moved != null) problems.add("runner pin moved (" + moved + "): " + fix);
        }

        Workspace workspace = workspace(checkout);
        if (!workspace.present()) {
            problems.add(checkout + " holds no .moon/workspace.yml: it is not a moon workspace, and "
                    + "the runner has no targets to list");
        } else if ((mode == Mode.SHARED || mode == Mode.LINK) && !workspace.sharesAcrossWorktrees()) {
            problems.add(workspace.file() + " does not set "
                    + (workspace.casOutputsCache() ? "" : "experiments.casOutputsCache: true")
                    + (workspace.casOutputsCache() || workspace.sharedWorktreeCache() ? "" : " and ")
                    + (workspace.sharedWorktreeCache() ? "" : "cache.unstable_sharedWorktreeCache: true")
                    + ". `skt moon` gives both through the environment; a bare `moon` in this "
                    + "checkout keeps a store of its own. To write them: " + fix + " --fix");
        }
        if (mode == Mode.SHARED && !placed && !linked && holding != Holding.LINK) {
            notes.add("the runner's store is inside the checkout (" + main.resolve(STORE_PATH)
                    + "), not under the shared store (" + userStore + "): " + fix);
        }

        if (holding != Holding.LINK && !linked) problems.addAll(notMergedIn(main, userStore));

        String refusal = null;
        if (holding == Holding.LINK) {
            refusal = MonoRepos.writeRefusal(store, repo, "a build").orElse(null);
        } else if (binary == null) {
            refusal = "runner " + build.runner() + "@" + build.version() + " is pinned by mono-repo '"
                    + repo + "' and not provisioned in " + store.root() + ". Provision it: " + fix;
        } else if (!build.version().equals(installed)) {
            refusal = "mono-repo '" + repo + "' pins " + build.runner() + "@" + build.version() + " and "
                    + store.root() + " holds " + installed + ". Reinstall the pin: " + fix;
        }

        Map<String, String> env = env(mode, resolver, store, repo, checkout, main);
        return Optional.of(new View(repo, build, holding, checkout, main, linked, mode, decision,
                binary, installed, row, userStore, storeDir, placed, workspace, env,
                runLog(store, repo), problems, notes, refusal));
    }

    /**
     * The mono-repo installed in {@code store} whose checkout holds
     * {@code dir}, or empty. The deepest checkout wins.
     */
    public static Optional<String> owning(SkillStore store, Path dir) {
        Path real = Fs.realOrNormalized(dir.toAbsolutePath().normalize());
        String best = null;
        int depth = -1;
        for (String repo : MonoRepos.names(store)) {
            Optional<Path> checkout = MonoRepos.checkout(store, repo);
            if (checkout.isEmpty()) continue;
            Path root = Fs.realOrNormalized(checkout.get().toAbsolutePath().normalize());
            if (real.startsWith(root) && root.getNameCount() > depth) {
                best = repo;
                depth = root.getNameCount();
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * The runner each installed mono-repo of {@code store} pins, by repository
     * name: the claims {@code cli-lock.toml} rows are kept for. Each claims
     * its own row, {@code npm/}{@link #lockTool}. A manifest
     * that cannot be read claims nothing.
     */
    public static Map<String, CliDependency> declared(SkillStore store) {
        Map<String, CliDependency> out = new LinkedHashMap<>();
        for (String repo : MonoRepos.names(store)) {
            try {
                Optional<MonoRepoManifest> manifest = MonoRepos.manifest(store, repo);
                if (manifest.isEmpty()) continue;
                RepoBuild.of(manifest.get()).ifPresent(build -> out.put(repo, build.dependency()));
            } catch (IOException | RuntimeException unreadable) {
                // reported by `repo show`; it claims nothing here
            }
        }
        return out;
    }

    /**
     * The {@code cli-lock.toml} tool key of {@code repo}'s pinned runner:
     * {@code <repo>/@moonrepo/cli}, under the {@code npm} backend.
     *
     * <p>MRC-17 (#496): every mono-repo's runner used to be recorded in the one
     * row {@code npm/@moonrepo/cli}, although each is installed into its own
     * prefix ({@code npm/<repo>}) at its own pin. A second mono-repo pinning
     * another version overwrote the row, the first one's view said
     * {@code pin moved}, and the two pins were compared as one shared CLI.
     * The row is now one per repository, named like the prefix it describes.
     */
    public static String lockTool(String repo) {
        return repo + "/" + RepoBuild.MOON_PACKAGE;
    }

    /**
     * {@code repo}'s runner row in {@code lock}, or null. A row written before
     * MRC-17 under the shared key is read while it still names {@code repo};
     * the next {@code repo provision} moves it to the repository's own key.
     */
    static CliLock.Entry runnerRow(CliLock lock, String repo) {
        CliLock.Entry own = lock.get("npm", lockTool(repo));
        if (own != null) return own;
        CliLock.Entry shared = lock.get("npm", RepoBuild.MOON_PACKAGE);
        return shared != null && shared.requestedBy().contains(repo) ? shared : null;
    }

    /** Whether {@code dep}, declared by {@code name}, is the runner mono-repo {@code name} pins. */
    public static boolean isRunnerOf(SkillStore store, String name, CliDependency dep) {
        return name != null && dep != null && dep.equals(declared(store).get(name));
    }

    /**
     * Install (when {@code install}) and record {@code repo}'s pinned runner
     * under the repository's own lock key.
     *
     * <p>MRC-17 (#496): the install and the recorder key a row by backend and
     * package, which is the key two mono-repos share. They are handed a lock
     * that holds this repository's row alone, and the row they leave is
     * written back under {@link #lockTool}; a row another repository or a
     * unit holds is neither compared against nor rewritten.
     */
    public static void installRunner(SkillStore store, String repo, RepoBuild build, boolean install)
            throws IOException {
        CliDependency dep = build.dependency();
        CliLock lock = CliLock.load(store);
        CliLock.Entry shared = lock.get(dep.backend(), RepoBuild.MOON_PACKAGE);
        boolean legacy = shared != null && shared.requestedBy().contains(repo);
        CliLock.Entry own = lock.get(dep.backend(), lockTool(repo));
        if (own == null && legacy) {
            own = shared;
            for (String other : shared.requestedBy()) {
                if (!other.equals(repo)) own = own.withoutRequester(other);
            }
        }
        CliLock mine = CliLock.empty();
        if (own != null) mine.put(own.withTool(RepoBuild.MOON_PACKAGE));
        InstallerRegistry registry = new InstallerRegistry();
        if (install) {
            // Forced: the pin is exact and the per-repository prefix does not
            // hold it. A `moon` elsewhere on PATH is not this repository's pin.
            registry.installOne(dep, store, repo, true, mine);
            if (!build.version().equals(installedVersion(prefix(store, repo)))) {
                throw new IOException("the npm backend did not install " + build.spec() + " into "
                        + prefix(store, repo));
            }
        }
        CliInstallRecorder.record(mine, registry, dep, store, repo);
        lock.put(mine.get(dep.backend(), RepoBuild.MOON_PACKAGE).withTool(lockTool(repo)));
        if (legacy) {
            CliLock.Entry rest = shared.withoutRequester(repo);
            if (rest.requestedBy().isEmpty()) lock.remove(shared.backend(), shared.tool());
            else lock.put(rest);
        }
        lock.save(store);
    }

    // ----------------------------------------------------------- environment

    /**
     * The environment a run is given: the runner's cache settings for
     * {@code mode}, and the {@code env} entries of every other declared cache
     * directory.
     *
     * <p>A directory's value that is its own {@code path}, or starts with
     * {@code ./} or with {@code path/}, is a path and is made absolute: in
     * this checkout for {@code private} and {@code lazy}, in the repository's
     * main checkout for {@code shared} and {@code link} (one directory for
     * every worktree of the repository). Any other value is passed as
     * written. A directory whose mode is {@code none} gives no variables.
     */
    static Map<String, String> env(Mode mode, CacheResolver resolver, SkillStore store, String repo,
                                   Path checkout, Path main) {
        Map<String, String> env = new LinkedHashMap<>();
        switch (mode) {
            case SHARED, LAZY -> {
                env.put("MOON_CACHE", "read-write");
                env.put("MOON_EXPERIMENT_CAS_OUTPUTS_CACHE", "true");
                env.put("MOON_CACHE_SHARED_WORKTREE_CACHE", "true");
            }
            case LINK -> {
                env.put("MOON_CACHE", "read");
                env.put("MOON_EXPERIMENT_CAS_OUTPUTS_CACHE", "true");
                env.put("MOON_CACHE_SHARED_WORKTREE_CACHE", "true");
            }
            case PRIVATE -> {
                env.put("MOON_CACHE", "read-write");
                env.put("MOON_EXPERIMENT_CAS_OUTPUTS_CACHE", "true");
                env.put("MOON_CACHE_SHARED_WORKTREE_CACHE", "false");
            }
            case NONE -> env.put("MOON_CACHE", "off");
        }
        for (CacheResolver.DirDecision dir : resolver.dirs()) {
            if (STORE_DIR.equals(dir.dir().name()) || dir.dir().env().isEmpty()) continue;
            Mode dirMode = dir.decision().mode();
            if (dirMode == Mode.NONE) continue;
            Path base = dir.base();
            if ((dirMode == Mode.SHARED || dirMode == Mode.LINK) && base != null
                    && base.toAbsolutePath().normalize().equals(checkout.toAbsolutePath().normalize())) {
                base = main;
            }
            String path = dir.dir().path();
            for (Map.Entry<String, String> e : dir.dir().env().entrySet()) {
                String value = e.getValue();
                boolean isPath = value.equals(path) || value.startsWith("./") || value.startsWith(path + "/");
                env.put(e.getKey(), isPath && base != null
                        ? base.resolve(value).normalize().toString() : value);
            }
        }
        return env;
    }

    // ------------------------------------------------------------- the store

    /** {@code <shared store>/moon-store/<repo>-<key>}: one directory per repository, outside every checkout. */
    static Path userStore(SkillStore store, String repo, Path main) {
        String identity = MonoRepos.record(store, repo).map(InstalledUnit::repositoryIdentity).orElse(null);
        if (identity == null || identity.isBlank()) {
            identity = Fs.realOrNormalized(main.toAbsolutePath().normalize()).toString();
        }
        return sharedStoreRoot().resolve(STORE_DIR).resolve(repo + "-" + sha256(identity).substring(0, 12));
    }

    private static Path sharedStoreRoot() {
        String configured = System.getProperty(SharedStore.PROPERTY);
        if (configured == null || configured.isBlank()) configured = System.getenv(SharedStore.ENV);
        Path root = configured == null || configured.isBlank()
                ? SharedStore.defaultRoot() : Path.of(configured);
        return root.toAbsolutePath().normalize();
    }

    private static boolean placed(Path main, Path userStore) {
        for (String part : STORE_PARTS) {
            Path at = main.resolve(STORE_PATH).resolve(part);
            if (!Files.isSymbolicLink(at)) return false;
            try {
                if (!Files.isSameFile(at, userStore.resolve(part))) return false;
            } catch (IOException dangling) {
                return false;
            }
        }
        return true;
    }

    /** Suffix of the directory beside a store part that holds entries {@link #place} did not merge. */
    static final String KEPT_SUFFIX = ".not-merged";

    /**
     * Put the primary checkout's store under the user's shared store: each of
     * {@code .moon/cache/blobs} and {@code manifests} becomes a symbolic link
     * to {@code userStore/<part>}. Entries already in the checkout are moved
     * into the store first. An entry the store already holds is dropped from
     * the checkout only when the two copies are the same bytes.
     *
     * <p>MRC-17 (#496): an entry in both places used to be deleted from the
     * checkout after its NAME alone was compared, on the assumption that the
     * runner names every entry by its content. A copy that differs is now
     * kept, in {@code .moon/cache/<part>}{@value #KEPT_SUFFIX}, and
     * {@link #view} reports it until that directory is removed.
     *
     * @return one line per store part that held entries differing from the store's
     */
    static List<String> place(Path main, Path userStore) throws IOException {
        List<String> kept = new ArrayList<>();
        Path cache = main.resolve(STORE_PATH);
        Fs.ensureDir(cache);
        for (String part : STORE_PARTS) {
            Path target = userStore.resolve(part);
            Fs.ensureDir(target);
            Path at = cache.resolve(part);
            if (Files.isSymbolicLink(at)) {
                if (Files.exists(at) && Files.isSameFile(at, target)) continue;
                Files.delete(at);
            } else if (Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) {
                Path aside = cache.resolve(part + KEPT_SUFFIX);
                int differing = merge(at, target, aside);
                if (differing > 0) kept.add(notMerged(aside, target));
                Fs.deleteRecursive(at);
            }
            Files.createSymbolicLink(at, target);
        }
        return kept;
    }

    private static String notMerged(Path aside, Path target) {
        return aside + " holds entries of this checkout's runner store that differ from the entries "
                + "of the same name in " + target + ". They were kept and not merged; the shared "
                + "store's copies are the ones a run reads. Compare them, then remove the directory: "
                + "rm -r " + aside;
    }

    /** The lines {@link #view} reports for entries {@link #place} kept aside in {@code main}. */
    private static List<String> notMergedIn(Path main, Path userStore) {
        List<String> out = new ArrayList<>();
        for (String part : STORE_PARTS) {
            Path aside = main.resolve(STORE_PATH).resolve(part + KEPT_SUFFIX);
            if (Files.isDirectory(aside, LinkOption.NOFOLLOW_LINKS)) {
                out.add(notMerged(aside, userStore.resolve(part)));
            }
        }
        return out;
    }

    /** Undo {@link #place}: the checkout keeps a store of its own again. Entries stay in the user store. */
    static void unplace(Path main, Path userStore) throws IOException {
        for (String part : STORE_PARTS) {
            Path at = main.resolve(STORE_PATH).resolve(part);
            if (Files.isSymbolicLink(at)) Files.delete(at);
        }
    }

    /**
     * Move every entry of {@code from} that {@code into} does not hold. An
     * entry {@code into} holds with other bytes is moved under {@code aside}.
     *
     * @return how many entries were moved aside
     */
    private static int merge(Path from, Path into, Path aside) throws IOException {
        int differing = 0;
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                    Fs.ensureDir(into.resolve(from.relativize(p).toString()));
                } else {
                    files.add(p);
                }
            }
        }
        for (Path p : files) {
            String rel = from.relativize(p).toString();
            Path dest = into.resolve(rel);
            if (!Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                moveOrCopy(p, dest);
            } else if (!sameBytes(p, dest)) {
                Path keep = aside.resolve(rel);
                Fs.ensureDir(keep.getParent());
                Files.deleteIfExists(keep);
                moveOrCopy(p, keep);
                differing++;
            }
        }
        return differing;
    }

    private static void moveOrCopy(Path from, Path to) throws IOException {
        try {
            Files.move(from, to);
        } catch (IOException acrossVolumes) {
            Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
        }
    }

    private static boolean sameBytes(Path a, Path b) throws IOException {
        if (!Files.isRegularFile(a, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(b, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        return Files.size(a) == Files.size(b) && Files.mismatch(a, b) < 0;
    }

    // ---------------------------------------------------- workspace settings

    static Workspace workspace(Path checkout) {
        Path file = null;
        for (String name : List.of("workspace.yml", "workspace.yaml")) {
            Path candidate = checkout.resolve(".moon").resolve(name);
            if (Files.isRegularFile(candidate)) file = candidate;
        }
        if (file == null) return new Workspace(checkout.resolve(".moon/workspace.yml"), false, false, false);
        try {
            Object doc = new org.yaml.snakeyaml.Yaml().load(Files.readString(file));
            return new Workspace(file, true,
                    isTrue(doc, "experiments", "casOutputsCache"),
                    isTrue(doc, "cache", "unstable_sharedWorktreeCache"));
        } catch (IOException | RuntimeException unreadable) {
            return new Workspace(file, true, false, false);
        }
    }

    private static boolean isTrue(Object doc, String table, String key) {
        if (!(doc instanceof Map<?, ?> top) || !(top.get(table) instanceof Map<?, ?> inner)) return false;
        return Boolean.TRUE.equals(inner.get(key));
    }

    /**
     * Write the two settings into the workspace file, keeping every other
     * line. Refused, with the file left as it was, when a parent key is
     * written inline ({@code cache: {...}}) or the edited text would not read
     * back as YAML that holds both settings: that file is edited by hand.
     *
     * <p>MRC-17 (#496): the file used to be written first and checked after,
     * so a refusal left the edit on disk; and a new line went in at two
     * spaces whatever the table's other keys used, which made a table
     * indented otherwise unreadable. The new text is now built and checked in
     * memory, a line is added at the indent of the keys beside it, and the
     * file is written only when the check passes.
     */
    static void fixWorkspace(Path file) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(file));
        String byHand = file + " was not changed. Add these by hand:\n"
                + "experiments:\n  casOutputsCache: true\ncache:\n  unstable_sharedWorktreeCache: true";
        try {
            ensureSetting(lines, "experiments", "casOutputsCache", file);
            ensureSetting(lines, "cache", "unstable_sharedWorktreeCache", file);
        } catch (IOException inline) {
            throw new IOException(inline.getMessage() + ". " + byHand);
        }
        String text = String.join("\n", lines) + "\n";
        boolean holds;
        String why = "the edited file would still not set both settings";
        try {
            Object doc = new org.yaml.snakeyaml.Yaml().load(text);
            holds = isTrue(doc, "experiments", "casOutputsCache")
                    && isTrue(doc, "cache", "unstable_sharedWorktreeCache");
        } catch (RuntimeException notYaml) {
            holds = false;
            why = "the edited file would not be readable YAML";
        }
        if (!holds) {
            throw new IOException(file + " cannot be edited safely (" + why + "). " + byHand);
        }
        Files.writeString(file, text);
    }

    private static void ensureSetting(List<String> lines, String parent, String key, Path file)
            throws IOException {
        int at = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith(parent + ":")) {
                String rest = line.substring(parent.length() + 1).strip();
                if (!rest.isEmpty() && !rest.startsWith("#")) {
                    throw new IOException(file + ": `" + parent + ":` is written inline, so `" + key
                            + ": true` cannot be added under it");
                }
                at = i;
                break;
            }
        }
        if (at < 0) {
            if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) lines.add("");
            lines.add(parent + ":");
            lines.add("  " + key + ": true");
            return;
        }
        // The indent of the keys already under the parent; two spaces when it has none.
        String siblings = null;
        for (int i = at + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            if (!Character.isWhitespace(line.charAt(0))) break;
            String indent = line.substring(0, line.length() - line.stripLeading().length());
            if (siblings == null) siblings = indent;
            if (indent.equals(siblings) && line.strip().startsWith(key + ":")) {
                lines.set(i, indent + key + ": true");
                return;
            }
        }
        lines.add(at + 1, (siblings == null ? "  " : siblings) + key + ": true");
    }

    // ----------------------------------------------------------- provisioning

    /** {@code <home>/npm/<repo>}: the prefix this mono-repo's pinned runner is installed into. */
    public static Path prefix(SkillStore store, String repo) {
        return store.npmDir().resolve(repo);
    }

    static String installedVersion(Path prefix) {
        Path manifest = packageDir(prefix).resolve("package.json");
        if (!Files.isRegularFile(manifest)) return null;
        try {
            JsonNode version = JSON.readTree(manifest.toFile()).get("version");
            return version == null || !version.isTextual() ? null : version.asText();
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static Path packageDir(Path prefix) {
        return prefix.resolve("lib").resolve("node_modules").resolve("@moonrepo").resolve("cli");
    }

    /**
     * The runner's executable under {@code prefix}: the native binary the npm
     * package carries for this platform (so a run needs no node), else the
     * package's {@code bin/moon} launcher. Null when neither is there.
     */
    static Path executable(Path prefix) {
        Path scoped = packageDir(prefix).resolve("node_modules").resolve("@moonrepo");
        if (Files.isDirectory(scoped)) {
            try (Stream<Path> s = Files.list(scoped)) {
                List<Path> natives = s.filter(p -> p.getFileName().toString().startsWith("core-"))
                        .map(p -> p.resolve("moon")).filter(Files::isExecutable).sorted().toList();
                if (!natives.isEmpty()) return natives.get(0);
            } catch (IOException unreadable) {
                // fall through to the launcher
            }
        }
        Path launcher = prefix.resolve("bin").resolve("moon");
        return Files.isExecutable(launcher) ? launcher : null;
    }

    /**
     * Bring this home to what the manifest and the cache description say:
     * install the pinned runner when the home does not hold that version,
     * record its lock row, and place the store for the resolved mode.
     *
     * @param fixWorkspace write the two settings into {@code .moon/workspace.yml}
     * @param setMode      when not null, first state this mode for the
     *                     {@value #STORE_DIR} directory in the home's own layer
     * @throws IOException when the mono-repo has no {@code [build]} table, the
     *     install fails or is refused, or the home may not write the checkout
     */
    public static Provisioned provision(SkillStore store, String repo, boolean fixWorkspace, Mode setMode)
            throws IOException {
        List<String> actions = new ArrayList<>();
        String modeRefusal = modeRefusal(store, setMode);
        if (modeRefusal != null) throw new IOException(modeRefusal);
        if (setMode != null) {
            setMode(store, setMode);
            actions.add("stated " + STORE_DIR + " = " + setMode.wire() + " in " + store.root()
                    + "/home.policy.toml");
        }
        View view = view(store, repo).orElseThrow(() -> new IOException("mono-repo '" + repo
                + "' declares no [build] table; there is no runner to provision"));
        RepoBuild build = view.build();
        if (!view.provisioned() || !view.pinMatches()) {
            installRunner(store, repo, build, true);
            actions.add("installed " + build.spec() + " into " + prefix(store, repo));
        } else if (view.lock() == null || !lockTool(repo).equals(view.lock().tool())
                || CliPin.moved(view.lock(), build.dependency()) != null) {
            // MRC-17 (#496): also when the row is the shared one an older
            // version wrote, or names another pin than the one the prefix
            // holds. Provisioning used to do nothing then, so the `pin moved`
            // problem named a command that could not clear it.
            installRunner(store, repo, build, false);
            actions.add("recorded " + build.spec() + " in " + CliLock.FILENAME + " as npm/"
                    + lockTool(repo));
        }
        boolean ownsMain = view.holding() != Holding.LINK && !view.linkedWorktree();
        if (fixWorkspace) {
            if (view.holding() == Holding.LINK) {
                throw new IOException(MonoRepos.writeRefusal(store, repo, "repo provision --fix").orElse(""));
            }
            if (!view.workspace().present()) {
                throw new IOException(view.workspace().file() + " does not exist; --fix edits a moon "
                        + "workspace and does not create one");
            }
            if (!view.workspace().sharesAcrossWorktrees()) {
                fixWorkspace(view.workspace().file());
                actions.add("set experiments.casOutputsCache and cache.unstable_sharedWorktreeCache in "
                        + view.workspace().file());
            }
        }
        if (ownsMain && view.mode() == Mode.SHARED && !view.placed()) {
            List<String> kept = place(view.mainCheckout(), view.userStore());
            actions.addAll(kept);
            actions.add("placed the runner's store at " + view.userStore() + " (linked from "
                    + view.mainCheckout().resolve(STORE_PATH) + ")");
        } else if (ownsMain && (view.mode() == Mode.PRIVATE || view.mode() == Mode.NONE) && view.placed()) {
            unplace(view.mainCheckout(), view.userStore());
            actions.add("removed the links into " + view.userStore() + ": " + STORE_DIR + " is "
                    + view.mode().wire() + " in this home");
        }
        return new Provisioned(view(store, repo).orElseThrow(), actions);
    }

    /**
     * Why {@code store}'s own layer may not state {@code mode} for the
     * {@value #STORE_DIR} directory, or null when it may (or {@code mode} is null).
     *
     * <p>MRC-17 (#496): {@code repo provision --cache link} in a home with no
     * parent used to write {@code link} and print that it had, while the
     * resolver skipped the entry and the store stayed {@code shared}.
     * {@code cache set} refused the same statement; now both do.
     */
    public static String modeRefusal(SkillStore store, Mode mode) {
        if (mode != Mode.LINK || CacheResolver.parentHome(store) != null) return null;
        return "--cache link: link reads the parent home's runner store, and " + store.root()
                + " has no parent home (it is the operator root, or no existing home is recorded "
                + "as the one it was cloned from). Nothing was changed. State shared, private or "
                + "none instead: skill-manager repo provision <name> --cache shared --home "
                + store.root();
    }

    /** State {@code mode} for the {@value #STORE_DIR} directory in the home's own layer. */
    static void setMode(SkillStore store, Mode mode) throws IOException {
        CacheDescription.HomeFile file = CacheDescription.HomeFile.read(store);
        CacheDescription own = file.own();
        List<CacheDescription.Dir> dirs = new ArrayList<>();
        for (CacheDescription.Dir dir : own.dirs()) if (!STORE_DIR.equals(dir.name())) dirs.add(dir);
        dirs.add(new CacheDescription.Dir(STORE_DIR, STORE_PATH, mode, Map.of()));
        new CacheDescription.HomeFile(file.creation(),
                new CacheDescription(own.use(), own.classes(), own.profiles(), dirs, own.origin()))
                .write(store);
    }

    // ---------------------------------------------------------------- targets

    /** System property: how long a target query may take, in milliseconds. */
    public static final String QUERY_TIMEOUT_PROPERTY = "skill-manager.runner.query.timeout.ms";

    /** How long a target query may take when {@value #QUERY_TIMEOUT_PROPERTY} is not set. */
    public static final long QUERY_TIMEOUT_MS = 10_000;

    /** Version of the kept target list's file. */
    public static final int TARGETS_SCHEMA = 1;

    /**
     * The exposed targets of a checkout, or why they are not known.
     *
     * @param known   whether {@code targets} is the runner's answer. False
     *                means the list could not be read, never that it is empty
     * @param problem when not known: what happened, and the command that
     *                lists the targets
     * @param kept    whether the answer came from the kept list (no runner was started)
     */
    public record TargetList(boolean known, List<Target> targets, String problem, boolean kept) {
        public TargetList {
            targets = targets == null ? List.of() : List.copyOf(targets);
        }
    }

    /** {@code <home>/cache/mono-repos/targets/<repo>.json}: the runner's last answer for {@code repo}. */
    public static Path targetsFile(SkillStore store, String repo) {
        return store.cacheDir().resolve(MonoRepoDataGenerator.DIR).resolve("targets").resolve(repo + ".json");
    }

    /**
     * The targets the runner lists in this checkout that the manifest
     * exposes, in name order, without waiting on the runner.
     *
     * <p>MRC-17 (#496): this used to start {@code moon query tasks} and wait
     * up to 120 s on every call, and it is called by read commands
     * ({@code repo show}, {@code repo env}, {@code artifacts list}) and by
     * the derived-data write every checkout move makes. A slow or hung runner
     * therefore held an install, a sync or a publish. Now:
     *
     * <ul>
     *   <li>the runner's answer is kept in the home ({@link #targetsFile}),
     *       keyed by the checkout's commit, the bytes of the files the runner
     *       reads its projects and tasks from ({@code .moon/**&#47;*.yml} and
     *       every {@code moon.yml}) and the runner version this home holds.
     *       While none of those move, nothing is started;</li>
     *   <li>when the key moved, the runner is asked once, for at most
     *       {@value #QUERY_TIMEOUT_MS} ms ({@value #QUERY_TIMEOUT_PROPERTY}),
     *       and is stopped when it takes longer;</li>
     *   <li>a runner that fails or is stopped gives {@code known = false}
     *       and a problem naming the command that lists the targets. It is
     *       never an empty list, and nothing is thrown.</li>
     * </ul>
     */
    public static TargetList targetList(SkillStore store, View view) {
        if (view.binary() == null) {
            return new TargetList(false, List.of(), "the runner is not provisioned", false);
        }
        Path file = targetsFile(store, view.repo());
        String key = null;
        try {
            key = targetsKey(view);
            if (Files.isRegularFile(file)) {
                JsonNode kept = JSON.readTree(file.toFile());
                if (kept.path("schema").asInt() == TARGETS_SCHEMA && key.equals(text(kept, "key"))
                        && kept.hasNonNull("answer")) {
                    return new TargetList(true, parseTargets(kept.get("answer").asText(), view.build()),
                            null, true);
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // A kept list that cannot be read is a miss: the runner is asked.
        }
        String answer;
        List<Target> targets;
        try {
            answer = queryTasks(view);
            targets = parseTargets(answer, view.build());
        } catch (IOException | RuntimeException failed) {
            return new TargetList(false, List.of(), failed.getMessage() + ", so the targets of mono-repo '"
                    + view.repo() + "' are not known (this is not an empty list). Nothing was changed. "
                    + "List them with the runner: cd " + view.checkout() + " && skt moon query tasks ; "
                    + "then read them again: skill-manager repo show " + view.repo() + " --home "
                    + store.root(), false);
        }
        if (key != null) {
            try {
                Map<String, Object> doc = new LinkedHashMap<>();
                doc.put("schema", TARGETS_SCHEMA);
                doc.put("repo", view.repo());
                doc.put("key", key);
                doc.put("checkout", view.checkout().toString());
                doc.put("runner_version", view.installedVersion());
                doc.put("asked_at", Instant.now().toString());
                doc.put("answer", answer);
                Fs.ensureDir(file.getParent());
                Path tmp = Files.createTempFile(file.getParent(), "." + view.repo() + ".", ".tmp");
                try {
                    Files.write(tmp, JSON.writeValueAsBytes(doc));
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            } catch (IOException | RuntimeException notKept) {
                // The answer is still the runner's; the next read asks again.
            }
        }
        return new TargetList(true, targets, null, false);
    }

    /** Forget the kept target list of {@code repo}: it left the home. */
    public static void forgetTargets(SkillStore store, String repo) throws IOException {
        Files.deleteIfExists(targetsFile(store, repo));
    }

    /**
     * What the kept target list is valid for: the checkout, its commit, the
     * runner version held, and the bytes of every file the runner reads its
     * projects and tasks from.
     */
    static String targetsKey(View view) throws IOException {
        Path checkout = view.checkout();
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        List<String> head = List.of(
                Fs.realOrNormalized(checkout.toAbsolutePath().normalize()).toString(),
                String.valueOf(GitOps.isGitRepo(checkout) ? GitOps.headHash(checkout) : null),
                String.valueOf(view.installedVersion()), view.build().version());
        for (String part : head) {
            digest.update(part.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }
        List<Path> files = new ArrayList<>();
        Path moon = checkout.resolve(".moon");
        Path runnerCache = checkout.resolve(STORE_PATH);
        Files.walkFileTree(checkout, new java.nio.file.SimpleFileVisitor<>() {
            @Override public java.nio.file.FileVisitResult preVisitDirectory(
                    Path dir, java.nio.file.attribute.BasicFileAttributes attrs) {
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                boolean skip = dir.equals(runnerCache) || name.equals(".git") || name.equals("node_modules");
                return skip ? java.nio.file.FileVisitResult.SKIP_SUBTREE : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFile(
                    Path f, java.nio.file.attribute.BasicFileAttributes attrs) {
                String name = f.getFileName().toString();
                boolean yaml = name.endsWith(".yml") || name.endsWith(".yaml");
                if (yaml && (f.startsWith(moon) || name.equals("moon.yml") || name.equals("moon.yaml"))) {
                    files.add(f);
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException unreadable) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        files.sort(java.util.Comparator.comparing(Path::toString));
        for (Path f : files) {
            digest.update(checkout.relativize(f).toString().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            if (Files.isRegularFile(f)) digest.update(Files.readAllBytes(f));
            digest.update((byte) 0);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * The targets the runner lists in this checkout that the manifest
     * exposes, in name order, asked of the runner now. Nothing is kept and
     * nothing kept is read; {@link #targetList} is the call that does not
     * start the runner for an unchanged checkout.
     *
     * @throws IOException when the runner is not provisioned, does not answer
     *     in time, or its answer cannot be read
     */
    public static List<Target> targets(View view) throws IOException {
        if (view.binary() == null) throw new IOException("the runner is not provisioned");
        return parseTargets(queryTasks(view), view.build());
    }

    /**
     * {@code moon query tasks} in the checkout: its standard output.
     *
     * <p>MRC-17 (#496): the wait was 120 s and began only after the output
     * had been read to its end, so a runner that hung with its output open
     * was never stopped. The error file was made before the {@code try}, and
     * the process started outside it, so a runner that could not start left
     * the file behind. Both streams now go to files that are removed whatever
     * happens, and the process and its children are stopped at the limit.
     */
    private static String queryTasks(View view) throws IOException {
        long limit = Long.getLong(QUERY_TIMEOUT_PROPERTY, QUERY_TIMEOUT_MS);
        Path out = null;
        Path err = null;
        Process p = null;
        try {
            out = Files.createTempFile("sm-moon-query", ".out");
            err = Files.createTempFile("sm-moon-query", ".err");
            ProcessBuilder pb = new ProcessBuilder(view.binary().toString(), "query", "tasks")
                    .directory(view.checkout().toFile());
            pb.environment().putAll(view.env());
            pb.environment().put("MOON_COLOR", "false");
            pb.environment().putIfAbsent("MOON_TELEMETRY", "false");
            pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            pb.redirectOutput(out.toFile());
            pb.redirectError(err.toFile());
            p = pb.start();
            if (!p.waitFor(limit, TimeUnit.MILLISECONDS)) {
                throw new IOException("`moon query tasks` did not finish in " + limit + " ms in "
                        + view.checkout() + " and was stopped");
            }
            if (p.exitValue() != 0) {
                throw new IOException("`moon query tasks` exited " + p.exitValue() + " in "
                        + view.checkout() + ": " + Files.readString(err).strip());
            }
            return Files.readString(out, StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("`moon query tasks` was interrupted in " + view.checkout());
        } finally {
            if (p != null && p.isAlive()) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
            if (out != null) Files.deleteIfExists(out);
            if (err != null) Files.deleteIfExists(err);
        }
    }

    static List<Target> parseTargets(String json, RepoBuild build) throws IOException {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (IOException notJson) {
            throw new IOException("`moon query tasks` did not print JSON: " + notJson.getMessage());
        }
        List<Target> out = new ArrayList<>();
        JsonNode projects = root.path("tasks");
        for (Map.Entry<String, JsonNode> project : (Iterable<Map.Entry<String, JsonNode>>) projects::fields) {
            for (Map.Entry<String, JsonNode> task : (Iterable<Map.Entry<String, JsonNode>>)
                    project.getValue()::fields) {
                String target = project.getKey() + ":" + task.getKey();
                if (!build.exposes(target)) continue;
                JsonNode t = task.getValue();
                StringBuilder command = new StringBuilder(t.path("command").asText(""));
                for (JsonNode arg : t.path("args")) command.append(' ').append(arg.asText());
                out.add(new Target(project.getKey(), task.getKey(), command.toString().strip(),
                        declaredPaths(t.path("inputs")), declaredPaths(t.path("outputs")),
                        fieldNames(t.path("outputFiles")), t.path("type").asText(null)));
            }
        }
        out.sort(java.util.Comparator.comparing(Target::target));
        return out;
    }

    private static List<String> declaredPaths(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode entry : array) {
            if (entry.isTextual()) out.add(entry.asText());
            else for (String key : List.of("glob", "file", "group", "env", "project")) {
                if (entry.has(key)) {
                    out.add(entry.get(key).asText());
                    break;
                }
            }
        }
        return out;
    }

    private static List<String> fieldNames(JsonNode object) {
        List<String> out = new ArrayList<>();
        object.fieldNames().forEachRemaining(out::add);
        return out;
    }

    /** What the runner last said about {@code target} in this checkout, or empty when it never ran here. */
    public static Optional<LastRun> lastRun(View view, Target target) {
        Logged logged = lastLogged(view, target.target());
        Path state = view.checkout().resolve(STORE_PATH).resolve("states").resolve(target.project())
                .resolve(target.task()).resolve("lastRun.json");
        String hash = null;
        Integer exit = null;
        String at = null;
        String source = null;
        if (Files.isRegularFile(state)) {
            try {
                JsonNode last = JSON.readTree(state.toFile());
                hash = text(last, "hash");
                exit = last.has("exitCode") ? last.get("exitCode").asInt() : null;
                at = last.has("lastRunTime")
                        ? Instant.ofEpochMilli(last.get("lastRunTime").asLong()).toString() : null;
                source = "runner-state";
            } catch (IOException unreadable) {
                source = null;
            }
        }
        String cache = null;
        String commit = null;
        if (logged != null) {
            JsonNode row = logged.row();
            String loggedHash = text(row, "hash");
            if (source == null) {
                hash = loggedHash;
                exit = row.hasNonNull("exit_code") ? row.get("exit_code").asInt()
                        : logged.line().path("exit_code").asInt();
                at = text(logged.line(), "at");
                source = "run-log";
            }
            // The log line describes the same run only when it names the same hash.
            if (hash == null || hash.equals(loggedHash)) {
                cache = text(row, "cache");
                commit = text(logged.line(), "commit");
            }
        }
        if (source == null) return Optional.empty();
        return Optional.of(new LastRun(hash, exit, at, cache, commit, storeHolds(view, hash), source));
    }

    private static boolean storeHolds(View view, String hash) {
        if (view.store() == null || hash == null || hash.length() < 3) return false;
        return Files.exists(view.store().resolve("manifests").resolve(hash.substring(0, 2))
                .resolve(hash.substring(2)));
    }

    private record Logged(JsonNode line, JsonNode row) {}

    private static Logged lastLogged(View view, String target) {
        if (!Files.isRegularFile(view.runLog())) return null;
        Logged found = null;
        String here = view.checkout().toAbsolutePath().normalize().toString();
        try {
            for (String line : Files.readAllLines(view.runLog())) {
                if (line.isBlank()) continue;
                JsonNode entry;
                try {
                    entry = JSON.readTree(line);
                } catch (IOException torn) {
                    continue;
                }
                if (!here.equals(text(entry, "checkout"))) continue;
                for (JsonNode row : entry.path("targets")) {
                    if (target.equals(text(row, "target"))) found = new Logged(entry, row);
                }
            }
        } catch (IOException unreadable) {
            return null;
        }
        return found;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    // -------------------------------------------------------------------- run

    /** {@code <home>/logs/repo-build/<repo>.jsonl}: one line per run through this home. */
    public static Path runLog(SkillStore store, String repo) {
        return store.root().resolve("logs").resolve("repo-build").resolve(repo + ".jsonl");
    }

    /** The argument vector of a run: the {@code wrap} prefix, the pinned runner, then {@code args}. */
    public static List<String> command(View view, List<String> args) {
        List<String> argv = new ArrayList<>(view.build().wrap());
        argv.add(String.valueOf(view.binary()));
        argv.addAll(args);
        return argv;
    }

    /**
     * Run the pinned runner in the checkout with the store environment and
     * the {@code wrap} prefix, its output going to this process's, and append
     * the run's line to the log.
     *
     * @param door who ran it, for the log ({@code "skill-manager build"})
     * @throws IOException when a run is refused in this home, or cannot start
     */
    public static RunResult run(View view, SkillStore store, List<String> args, String door)
            throws IOException {
        if (view.refusal() != null) throw new IOException(view.refusal());
        ProcessBuilder pb = new ProcessBuilder(command(view, args)).directory(view.checkout().toFile())
                .redirectInput(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        pb.environment().putAll(view.env());
        pb.environment().putIfAbsent("MOON_TELEMETRY", "false");
        long started = System.currentTimeMillis();
        long t0 = System.nanoTime();
        int exit;
        try {
            exit = pb.start().waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        long wallMs = (System.nanoTime() - t0) / 1_000_000;
        List<TargetRun> targets = isPipeline(args) ? reportedTargets(view.checkout(), started) : List.of();
        if (isPipeline(args)) appendLog(view, store, args, door, exit, wallMs, targets);
        return new RunResult(exit, wallMs, targets);
    }

    /** Whether {@code args} name a moon command that runs tasks, which is what the log records. */
    public static boolean isPipeline(List<String> args) {
        for (String arg : args) {
            if (arg.startsWith("-")) continue;
            return PIPELINE_COMMANDS.contains(arg);
        }
        return false;
    }

    /**
     * The targets of the run moon just reported in
     * {@code .moon/cache/runReport.json}, when that report was written at or
     * after {@code startedMs}. The hash is moon's; a status of {@code cached}
     * is a cache hit.
     */
    static List<TargetRun> reportedTargets(Path checkout, long startedMs) {
        Path report = checkout.resolve(STORE_PATH).resolve("runReport.json");
        try {
            if (!Files.isRegularFile(report)
                    || Files.getLastModifiedTime(report).toMillis() + 1000 < startedMs) return List.of();
            return parseRunReport(Files.readString(report));
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    static List<TargetRun> parseRunReport(String json) throws IOException {
        JsonNode root = JSON.readTree(json);
        JsonNode states = root.path("context").path("targetStates");
        List<TargetRun> out = new ArrayList<>();
        for (JsonNode action : root.path("actions")) {
            JsonNode node = action.path("node");
            if (!"run-task".equals(node.path("action").asText())) continue;
            String target = node.path("params").path("target").asText(null);
            if (target == null) continue;
            String status = action.path("status").asText(null);
            String hash = text(states.path(target), "hash");
            Integer exit = null;
            for (JsonNode op : action.path("operations")) {
                JsonNode meta = op.path("meta");
                if (hash == null && "hash-generation".equals(meta.path("type").asText())) {
                    hash = text(meta, "hash");
                }
                if ("task-execution".equals(meta.path("type").asText()) && meta.hasNonNull("exitCode")) {
                    exit = meta.get("exitCode").asInt();
                }
            }
            String cache = status == null ? null
                    : status.startsWith("cached") ? "hit"
                    : status.equals("passed") || status.equals("failed") ? "miss" : null;
            JsonNode d = action.path("duration");
            long ms = d.path("secs").asLong(0) * 1000 + d.path("nanos").asLong(0) / 1_000_000;
            out.add(new TargetRun(target, hash, cache, status, exit, ms));
        }
        return out;
    }

    /** One run as its log line: see {@code docs/mono-repo.md}, "The run log". */
    public static Map<String, Object> logLine(View view, SkillStore store, List<String> args, String door,
                                              int exit, long wallMs, List<TargetRun> targets) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("schema", RUN_LOG_SCHEMA);
        line.put("at", Instant.now().toString());
        line.put("door", door);
        line.put("repo", view.repo());
        line.put("home", store.root().toString());
        line.put("checkout", view.checkout().toAbsolutePath().normalize().toString());
        boolean git = GitOps.isGitRepo(view.checkout());
        line.put("commit", git ? GitOps.headHash(view.checkout()) : null);
        Object dirty = null;
        if (git) {
            try {
                dirty = GitOps.hasWorktreeChanges(view.checkout());
            } catch (GitOps.Unreadable unreadable) {
                // A report: it says it cannot say (MRC-22 review R1).
                dirty = "unknown: " + unreadable.getMessage();
            }
        }
        line.put("dirty", dirty);
        line.put("runner", view.build().runner());
        line.put("runner_version", view.installedVersion());
        line.put("args", args);
        line.put("wrap", view.build().wrap());
        line.put("cache_mode", view.mode().wire());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (TargetRun t : targets) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("target", t.target());
            row.put("hash", t.hash());
            row.put("hash_origin", t.hash() == null ? null : "runner");
            row.put("cache", t.cache());
            row.put("status", t.status());
            row.put("exit_code", t.exitCode());
            row.put("duration_ms", t.durationMs());
            rows.add(row);
        }
        line.put("targets", rows);
        line.put("exit_code", exit);
        line.put("wall_ms", wallMs);
        return line;
    }

    private static void appendLog(View view, SkillStore store, List<String> args, String door, int exit,
                                  long wallMs, List<TargetRun> targets) throws IOException {
        Fs.ensureDir(view.runLog().getParent());
        String line = JSON.writeValueAsString(logLine(view, store, args, door, exit, wallMs, targets));
        Files.writeString(view.runLog(), line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
