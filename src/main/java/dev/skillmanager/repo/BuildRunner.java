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
            row = CliLock.load(store).get("npm", RepoBuild.MOON_PACKAGE);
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
     * name: the claims {@code cli-lock.toml} rows are kept for. A manifest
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

    /**
     * Put the primary checkout's store under the user's shared store: each of
     * {@code .moon/cache/blobs} and {@code manifests} becomes a symbolic link
     * to {@code userStore/<part>}. Entries already in the checkout are moved
     * into the store first; an entry the store already holds is kept as the
     * store has it (the store is content-addressed).
     */
    static void place(Path main, Path userStore) throws IOException {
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
                merge(at, target);
                Fs.deleteRecursive(at);
            }
            Files.createSymbolicLink(at, target);
        }
    }

    /** Undo {@link #place}: the checkout keeps a store of its own again. Entries stay in the user store. */
    static void unplace(Path main, Path userStore) throws IOException {
        for (String part : STORE_PARTS) {
            Path at = main.resolve(STORE_PATH).resolve(part);
            if (Files.isSymbolicLink(at)) Files.delete(at);
        }
    }

    private static void merge(Path from, Path into) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path dest = into.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                    Fs.ensureDir(dest);
                } else if (!Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.move(p, dest);
                    } catch (IOException acrossVolumes) {
                        Files.copy(p, dest, StandardCopyOption.COPY_ATTRIBUTES);
                    }
                }
            }
        }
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
     * line. Refused when a parent key is written inline
     * ({@code cache: {...}}): that file is edited by hand.
     */
    static void fixWorkspace(Path file) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(file));
        ensureSetting(lines, "experiments", "casOutputsCache", file);
        ensureSetting(lines, "cache", "unstable_sharedWorktreeCache", file);
        Files.writeString(file, String.join("\n", lines) + "\n");
        Workspace after = workspace(file.getParent().getParent());
        if (!after.sharesAcrossWorktrees()) {
            throw new IOException(file + " still does not set both settings after the edit; set "
                    + "experiments.casOutputsCache: true and cache.unstable_sharedWorktreeCache: true by hand");
        }
    }

    private static void ensureSetting(List<String> lines, String parent, String key, Path file)
            throws IOException {
        int at = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith(parent + ":")) {
                String rest = line.substring(parent.length() + 1).strip();
                if (!rest.isEmpty() && !rest.startsWith("#")) {
                    throw new IOException(file + ": `" + parent + ":` is written inline; add `" + key
                            + ": true` under it by hand");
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
        for (int i = at + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            if (!Character.isWhitespace(line.charAt(0))) break;
            if (line.strip().startsWith(key + ":")) {
                String indent = line.substring(0, line.length() - line.stripLeading().length());
                lines.set(i, indent + key + ": true");
                return;
            }
        }
        lines.add(at + 1, "  " + key + ": true");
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
        if (setMode != null) {
            setMode(store, setMode);
            actions.add("stated " + STORE_DIR + " = " + setMode.wire() + " in " + store.root()
                    + "/home.policy.toml");
        }
        View view = view(store, repo).orElseThrow(() -> new IOException("mono-repo '" + repo
                + "' declares no [build] table; there is no runner to provision"));
        RepoBuild build = view.build();
        if (!view.provisioned() || !view.pinMatches()) {
            CliDependency dep = build.dependency();
            CliLock lock = CliLock.load(store);
            InstallerRegistry registry = new InstallerRegistry();
            // Forced: the pin is exact and the per-repository prefix does not
            // hold it. A `moon` elsewhere on PATH is not this repository's pin.
            registry.installOne(dep, store, repo, true, lock);
            if (!build.version().equals(installedVersion(prefix(store, repo)))) {
                throw new IOException("the npm backend did not install " + build.spec() + " into "
                        + prefix(store, repo));
            }
            CliInstallRecorder.record(lock, registry, dep, store, repo);
            lock.save(store);
            actions.add("installed " + build.spec() + " into " + prefix(store, repo));
        } else if (view.lock() == null) {
            CliLock lock = CliLock.load(store);
            CliInstallRecorder.record(lock, new InstallerRegistry(), build.dependency(), store, repo);
            lock.save(store);
            actions.add("recorded " + build.spec() + " in " + CliLock.FILENAME);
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
            place(view.mainCheckout(), view.userStore());
            actions.add("placed the runner's store at " + view.userStore() + " (linked from "
                    + view.mainCheckout().resolve(STORE_PATH) + ")");
        } else if (ownsMain && (view.mode() == Mode.PRIVATE || view.mode() == Mode.NONE) && view.placed()) {
            unplace(view.mainCheckout(), view.userStore());
            actions.add("removed the links into " + view.userStore() + ": " + STORE_DIR + " is "
                    + view.mode().wire() + " in this home");
        }
        return new Provisioned(view(store, repo).orElseThrow(), actions);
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

    /**
     * The targets the runner lists in this checkout that the manifest
     * exposes, in name order. Asked of the runner every time; nothing is kept.
     *
     * @throws IOException when the runner is not provisioned, or its answer cannot be read
     */
    public static List<Target> targets(View view) throws IOException {
        if (view.binary() == null) throw new IOException("the runner is not provisioned");
        ProcessBuilder pb = new ProcessBuilder(view.binary().toString(), "query", "tasks")
                .directory(view.checkout().toFile());
        pb.environment().putAll(view.env());
        pb.environment().put("MOON_COLOR", "false");
        pb.environment().putIfAbsent("MOON_TELEMETRY", "false");
        Path err = Files.createTempFile("sm-moon-query", ".err");
        pb.redirectError(err.toFile());
        Process p = pb.start();
        String out;
        try {
            out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException("`moon query tasks` did not finish in 120 s");
            }
            if (p.exitValue() != 0) {
                throw new IOException("`moon query tasks` exited " + p.exitValue() + ": "
                        + Files.readString(err).strip());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            Files.deleteIfExists(err);
        }
        return parseTargets(out, view.build());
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
        line.put("dirty", git ? GitOps.hasWorktreeChanges(view.checkout()) : null);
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
