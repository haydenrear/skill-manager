//SOURCES ../lib/SmEnv.java
//SOURCES ../lib/StorageSharing.java
//SOURCES ../artifact-dag/ArtifactDagSupport.java

import com.hayden.testgraphsdk.sdk.JsonMapper;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.ProcessRecord;
import com.hayden.testgraphsdk.sdk.Procs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared fixture, probes and report fragments for the {@code agentic-cache}
 * graph: the instrument for GOAL-worktree-home-costs-less (epic monorepo-cache,
 * #463; built by MRC-3, #466).
 *
 * <h2>What the graph is</h2>
 *
 * <p>A RECORDER. It stands up a project home holding four fixture units, then
 * stands up two worktree homes from it the way {@code skt ticket new} does, and
 * writes down what each step cost in wall time and in real disk. No cost is
 * compared with a threshold at this ticket: the first reading IS the baseline,
 * and the target is set with the owner after it exists. What the nodes do
 * assert is that the reading is a reading — the commands ran, the fixture holds
 * what the report says it holds, the probe answered, and the report carries
 * every field later tickets are told they may rely on.
 *
 * <h2>Two instruments, because neither is enough alone</h2>
 *
 * <ul>
 *   <li><b>Free space</b> ({@code sync}, then {@code df -kP}), before and after
 *       each step. It is the only number that is the goal's own metric — what
 *       the volume actually lost — and it sees everything, including blocks no
 *       per-file probe attributes (directories, inline files, metadata, the
 *       package cache outside the home). It is also a volume-wide number on a
 *       host other processes write to: {@code StorageSharing}'s javadoc records
 *       a NEGATIVE consumption for work that certainly consumed something. So
 *       every reading carries the idle spread observed just before it, and
 *       {@code agentic.cache.instrument.checked} records a longer idle window
 *       and a known write.</li>
 *   <li><b>The extent probe</b> ({@code sources/lib/extentprobe.py}, through
 *       {@code classprobe.py}), which attributes a home's bytes per cache class
 *       and says which of them are backed by the project home, by the package
 *       cache, or by a sibling worktree home. No other process can move it, but
 *       it answers only for files of at least 4096 bytes.</li>
 * </ul>
 *
 * <p>Never {@code du}: it attributes shared blocks to both files and cannot see
 * a clone at all (197.1 MB reported for 7.14 MB consumed, measured on this host
 * for {@code home-clone}).
 *
 * <h2>The cache classes</h2>
 *
 * <p>Named as {@code definitions.cache_description} in the epic plan names
 * them, so a later ticket's {@code [cache]} table and this report use one
 * vocabulary. See {@link #classOf}.
 *
 * <h2>The package cache is the run's own</h2>
 *
 * <p>{@code UV_CACHE_DIR}, {@code npm_config_cache} and {@code PIP_CACHE_DIR}
 * are pointed at {@code <run>/agentic-cache/package-cache}. Left alone they
 * resolve to the operator's {@code ~/.cache/uv} and {@code ~/.npm}, which
 * would make the first run on a machine a different measurement from the
 * second, and would write to a directory this graph does not own. With a
 * per-run cache the project home's build is always cold and each worktree
 * home's build is always warm — which is the state {@code skt ticket new}
 * actually meets, since the project home was built first.
 */
final class AgenticCacheSupport {

    static final String GRAPH = "agentic-cache";
    /** Bump when a field is renamed or removed; adding one does not bump it. */
    static final String SCHEMA = "agentic-cache-reading/v1";

    /** Two units that each declare a skill-script environment. */
    static final String ENV_ONE = "ac-env-one";
    static final String ENV_ONE_TOOL = "ac-env-one-tool";
    static final String ENV_TWO = "ac-env-two";
    static final String ENV_TWO_TOOL = "ac-env-two-tool";
    /** One unit with a uv tool. Tiny, pure Python, no dependencies. */
    static final String UV_UNIT = "ac-uv-tool";
    static final String UV_PACKAGE = "cowsay==6.1";
    static final String UV_DIST = "cowsay";
    /** One unit with an npm CLI dependency. Tiny, no dependencies. */
    static final String NPM_UNIT = "ac-npm-cli";
    static final String NPM_PACKAGE = "semver@7.6.3";
    static final String NPM_BIN = "semver";

    /**
     * What each skill-script environment writes into its cache tree.
     * Incompressible and of a KNOWN size, so the free-space delta of building
     * two of them has an expected value to be read against: a real environment
     * (deploy-helm's is 630 MB) would make the run slow and the reading
     * dependent on a package index, and would say nothing more about where the
     * bytes land.
     */
    static final long ENV_PAYLOAD_BYTES = 32L * 1024 * 1024;

    static final String CLASS_SKILL_SCRIPT = "skill-script";
    static final String CLASS_UV_TOOLS = "uv-tools";
    static final String CLASS_NPM = "npm";
    static final String CLASS_TOOLS = "tools";
    static final String CLASS_PM = "pm";
    static final String CLASS_UNITS = "units";
    /** Everything else in the home, so the classes sum to the home. */
    static final String CLASS_OTHER = "other";

    static final List<String> CLASSES = List.of(CLASS_SKILL_SCRIPT, CLASS_UV_TOOLS, CLASS_NPM,
            CLASS_TOOLS, CLASS_PM, CLASS_UNITS, CLASS_OTHER);

    /**
     * The cache description's layers, most specific first, as {@code cache
     * describe} names them (MRC-5, #468). The reading carries one entry per
     * layer under {@code description.layers}.
     */
    static final List<String> DESCRIPTION_LAYERS =
            List.of("creation", "home", "project", "monorepo", "unit", "default");

    /** Reference names the probe is asked about. */
    static final String REF_PROJECT = "project";
    static final String REF_PACKAGE_CACHE = "package_cache";
    static final String REF_SIBLING = "sibling";

    private AgenticCacheSupport() {}

    /**
     * The cache class a top-level entry of a home belongs to.
     *
     * <p>{@code cache/} is the skill-script class because skill-script
     * environments are the only thing a home provisions there
     * ({@code cache/skill-script-*}); {@code units} is the unit store, all four
     * kinds.
     */
    static String classOf(String top) {
        return switch (top) {
            case "cache" -> CLASS_SKILL_SCRIPT;
            case "venvs" -> CLASS_UV_TOOLS;
            case "npm" -> CLASS_NPM;
            case "tools" -> CLASS_TOOLS;
            case "pm" -> CLASS_PM;
            case "skills", "plugins", "docs", "harnesses" -> CLASS_UNITS;
            default -> CLASS_OTHER;
        };
    }

    // ------------------------------------------------------------- layout

    /**
     * Everything the run writes: {@code <env.prepared home>/agentic-cache}, or
     * {@code $AGENTIC_CACHE_VOLUME/<env.prepared home's name>} when the run was
     * handed a volume of its own ({@link #describeVolume}). Keyed by
     * {@code env.prepared} either way, so every node of a run agrees.
     */
    static Path root(NodeContext ctx) throws IOException {
        String envHome = ctx.get("env.prepared", "home").orElse(null);
        if (envHome == null || envHome.isBlank()) {
            throw new IOException("env.prepared published no home");
        }
        String volume = System.getenv(VOLUME_ENV);
        if (volume != null && !volume.isBlank()) {
            return Path.of(volume).toAbsolutePath().resolve(Path.of(envHome).getFileName());
        }
        return Path.of(envHome).resolve(GRAPH);
    }

    static Path projectWorkspace(NodeContext ctx) throws IOException {
        return root(ctx).resolve("project");
    }

    /** {@code key} is {@code a} or {@code b}. */
    static Path worktreeWorkspace(NodeContext ctx, String key) throws IOException {
        return root(ctx).resolve("wt-" + key);
    }

    static Path packageCache(NodeContext ctx) throws IOException {
        return root(ctx).resolve("package-cache");
    }

    static Path storeOf(Path workspace) {
        return workspace.resolve(".skill-manager");
    }

    /**
     * The shared store every command of this graph is pointed at (MRC-7, #470):
     * the run's own, on the measuring volume, so the user's store is never
     * opened and a clone out of it can share blocks with a home. Nothing
     * creates it until a home in mode {@code shared} builds an entry.
     */
    static final String SHARED_STORE_ENV = "SKILL_MANAGER_SHARED_STORE";

    /** Give the owner write permission on every directory and file under {@code dir}. */
    static void makeWritable(Path dir) throws IOException {
        if (!Files.isDirectory(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (var walk = Files.walk(dir)) {
            for (Path each : (Iterable<Path>) walk::iterator) {
                if (!Files.isSymbolicLink(each)) each.toFile().setWritable(true, true);
            }
        }
    }

    static Path sharedStore(NodeContext ctx) throws IOException {
        return root(ctx).resolve("shared-store");
    }

    /** {@code <class>/<fingerprint>} of every entry directory in the store at {@code store}. */
    static List<String> storeEntries(Path store) {
        List<String> out = new ArrayList<>();
        Path entries = store.resolve("v1").resolve("entries");
        for (String cls : ArtifactDagSupport.names(entries)) {
            for (String fingerprint : ArtifactDagSupport.names(entries.resolve(cls))) {
                out.add(cls + "/" + fingerprint);
            }
        }
        return out;
    }

    /**
     * The JSON document a CLI command printed, or an empty map. The log holds
     * stderr too (the launcher's build line); the document is the block from
     * the first line that is <code>{</code> to the last that is <code>}</code>.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> jsonOf(NodeContext ctx, ProcessRecord record) {
        String log = ArtifactDagSupport.log(ctx, record);
        int start = log.startsWith("{") ? 0 : log.indexOf("\n{");
        int end = log.lastIndexOf("\n}");
        if (record.exitCode() != 0 || start < 0 || end < start) return new LinkedHashMap<>();
        try {
            return JsonMapper.MAPPER.readValue(log.substring(start, end + 2), Map.class);
        } catch (IOException | RuntimeException unparseable) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * A workspace with the agent roots BESIDE the store — the layout a real
     * per-checkout home has, so each home's projections are its own. The store
     * itself is not created: {@code home clone} requires an absent or empty
     * destination.
     */
    static Path workspace(Path ws) throws IOException {
        ArtifactDagSupport.deleteTree(ws);
        Files.createDirectories(ws.resolve(".claude"));
        Files.createDirectories(ws.resolve(".codex"));
        Files.createDirectories(ws.resolve(".gemini"));
        return ws;
    }

    /** The permissive test policy, the way {@code EnvPrepared} writes it. */
    static void writePermissivePolicy(Path store) throws IOException {
        Files.createDirectories(store);
        Files.writeString(store.resolve("policy.toml"), """
                # agentic-cache graph policy: unattended installs, like EnvPrepared's.
                require_confirmation = false
                [install]
                require_confirmation_for_hooks = false
                require_confirmation_for_mcp = false
                require_confirmation_for_cli_deps = false
                require_confirmation_for_executable_commands = false
                """);
    }

    // ------------------------------------------------------------ fixture

    /**
     * A unit declaring a skill-script environment: {@code ArtifactDagSupport}'s
     * shim-and-tree unit, with {@link #ENV_PAYLOAD_BYTES} of incompressible
     * payload added to the tree its installer writes.
     */
    static Path scaffoldEnvUnit(Path parent, String unit, String tool) throws IOException {
        Path dir = ArtifactDagSupport.scaffoldUnit(parent, unit, tool);
        Path script = dir.resolve("skill-scripts").resolve("install-" + tool + ".sh");
        String body = Files.readString(script);
        String anchor = "mkdir -p \"$tree/bin\"";
        if (!body.contains(anchor)) {
            throw new IOException("ArtifactDagSupport's installer no longer creates $tree/bin "
                    + "the way this fixture extends it: " + script);
        }
        String payload = "mkdir -p \"$tree/env\"\n"
                + "head -c " + ENV_PAYLOAD_BYTES + " /dev/urandom > \"$tree/env/payload.bin\"\n";
        ArtifactDagSupport.writeExecutable(script, body.replace(anchor, payload + anchor));
        return dir;
    }

    /** A unit whose one CLI dependency goes through a package-manager backend. */
    static Path scaffoldPackageUnit(Path parent, String unit, String spec, String onPath)
            throws IOException {
        Path dir = parent.resolve(unit);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: agentic-cache graph fixture declaring the CLI dependency %s.
                ---

                # %s

                A fixture. Its one CLI dependency is provisioned by a package manager
                the home bundles.
                """.formatted(unit, spec, unit));
        Files.writeString(dir.resolve("skill-manager.toml"), """
                [skill]
                name = "%s"
                version = "0.1.0"
                description = "agentic-cache graph fixture declaring the CLI dependency %s."

                [[cli_dependencies]]
                spec = "%s"
                on_path = "%s"
                """.formatted(unit, spec, spec, onPath));
        return dir;
    }

    // ------------------------------------------------------------ process

    /**
     * Run the real CLI — the checkout's raw build, never a home's pinned shim —
     * with {@code envStore} as {@code SKILL_MANAGER_HOME}, the agent roots
     * beside it, and the run's own package cache.
     */
    static ProcessRecord sm(NodeContext ctx, String label, Path envStore, String... args)
            throws IOException {
        return smWith(ctx, label, envStore, Map.of(), args);
    }

    /** {@link #sm} with {@code extraEnv} added to the process environment. */
    static ProcessRecord smWith(NodeContext ctx, String label, Path envStore,
                                Map<String, String> extraEnv, String... args)
            throws IOException {
        List<String> command = new ArrayList<>();
        command.add(SmEnv.cli().toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        SmEnv.apply(pb, envStore.toString(), SmEnv.repoRoot().toString(),
                SmEnv.sandboxUnder(ArtifactDagSupport.workspaceOf(envStore)));
        Path cache = packageCache(ctx);
        pb.environment().put("UV_CACHE_DIR", cache.resolve("uv").toString());
        pb.environment().put("npm_config_cache", cache.resolve("npm").toString());
        pb.environment().put("PIP_CACHE_DIR", cache.resolve("pip").toString());
        pb.environment().put(SHARED_STORE_ENV, sharedStore(ctx).toString());
        pb.environment().putAll(extraEnv);
        return Procs.run(ctx, label, pb);
    }

    /** One timed CLI step with the free space on either side of it. */
    record Step(String name, ProcessRecord record, long wallMs, long freeBeforeKib,
                long freeAfterKib) {

        long dfDeltaKib() {
            return freeBeforeKib - freeAfterKib;
        }

        Map<String, Object> json() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("exit", record.exitCode());
            out.put("wall_ms", wallMs);
            out.put("df_delta_kib", dfDeltaKib());
            return out;
        }
    }

    /**
     * Run one step. {@code freeBeforeKib} is passed in so consecutive steps
     * share a reading instead of each taking two; the {@code sync}/{@code df}
     * pair is outside the timed interval.
     */
    static Step step(NodeContext ctx, String name, long freeBeforeKib, Path volume,
                     Path envStore, String... args) throws IOException {
        return stepWith(ctx, name, freeBeforeKib, volume, envStore, Map.of(), args);
    }

    /** {@link #step} with {@code extraEnv} added to the process environment. */
    static Step stepWith(NodeContext ctx, String name, long freeBeforeKib, Path volume,
                         Path envStore, Map<String, String> extraEnv, String... args)
            throws IOException {
        long started = System.nanoTime();
        ProcessRecord record = smWith(ctx, name, envStore, extraEnv, args);
        long wallMs = (System.nanoTime() - started) / 1_000_000L;
        return new Step(name, record, wallMs, freeBeforeKib, freeKib(volume));
    }

    static String capture(List<String> command) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        try {
            Process process = pb.start();
            String out = new String(process.getInputStream().readAllBytes());
            int exit = process.waitFor();
            if (exit != 0) throw new IOException(command + " exited " + exit + ": " + out);
            return out;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(command + " interrupted", interrupted);
        }
    }

    // -------------------------------------------------------------- volume

    /**
     * Names an already-mounted volume for the run to be measured on. Unset,
     * the run is measured on the host volume {@code env.prepared}'s temp home
     * is on.
     */
    static final String VOLUME_ENV = "AGENTIC_CACHE_VOLUME";
    static final String VOLUME_DEDICATED = "dedicated";
    static final String VOLUME_SHARED = "shared";

    /**
     * Which volume the run is measured on, and whether it is the run's own.
     *
     * <h2>Why a dedicated volume exists at all</h2>
     *
     * <p>Measured at the epic base on the shared host volume, with other
     * agents' graphs running: free space moved 48 MiB in an idle 11 s window,
     * and creating two identical worktree homes read 250 MiB and 645 MiB where
     * the extent probe put 64 MiB in each. On a fixed-size APFS image the same
     * idle window reads 0 KiB and a 32 MiB write reads exactly 32768 KiB.
     * Fixed-size, not sparse: {@code StorageSharing}'s javadoc records that a
     * sparse image's free space is bounded by the disk backing it and so
     * reports the host after all.
     *
     * <h2>The graph does not mount it</h2>
     *
     * <p>A mounted image is held by a helper process that outlives whatever
     * attached it, and the test-graph executor rightly treats a process that
     * outlives its node as a leak and reaps it. So the volume belongs to
     * whoever runs the graph: {@code sources/agentic-cache/volume.sh create}
     * before, {@code release} after, and {@value #VOLUME_ENV} in between. The
     * graph only verifies what it was handed.
     *
     * <h2>Never a silent fallback</h2>
     *
     * <p>A run that was asked for a dedicated volume and is not on one FAILS
     * ({@code dedicated_requested} with {@code kind = shared}); a run that was
     * not asked says {@code shared}. Readings of different kinds are never
     * comparable, and {@code volume.kind} is in the report for that reason.
     */
    static Map<String, Object> describeVolume(NodeContext ctx) throws IOException {
        Path root = root(ctx);
        Files.createDirectories(root);
        String requested = System.getenv(VOLUME_ENV);
        boolean asked = requested != null && !requested.isBlank();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", root.toString());
        out.put("filesystem", Files.getFileStore(root).type());
        out.put("total_kib", Files.getFileStore(root).getTotalSpace() / 1024);
        out.put("dedicated_requested", asked);
        boolean isOwnMount = false;
        if (asked) {
            Path volume = Path.of(requested).toAbsolutePath();
            // A mountpoint is a directory on a different filesystem from its
            // parent. Anything else is a plain directory on the host volume.
            isOwnMount = Files.isDirectory(volume) && volume.getParent() != null
                    && !Files.getFileStore(volume).equals(Files.getFileStore(volume.getParent()));
        }
        out.put("kind", isOwnMount ? VOLUME_DEDICATED : VOLUME_SHARED);
        return out;
    }

    /**
     * Why a measuring node may not run now, or null when it may.
     *
     * <p>A measuring node resumed into a run whose instrument node never ran
     * would write a reading that says nothing about which volume it was taken
     * on. It refuses instead.
     */
    static String whyNotMeasurable(NodeContext ctx) throws IOException {
        if (readFragment(ctx, "instrument") == null) {
            return "agentic.cache.instrument.checked wrote nothing into this run's report: "
                    + "run the graph from the beginning";
        }
        if (!Files.isDirectory(root(ctx))) {
            return "the run's root " + root(ctx) + " is gone (torn down, or its volume "
                    + "released): run the graph from the beginning";
        }
        return null;
    }

    /**
     * Delete the run's root when it is on a dedicated volume, which is reused
     * by the next run and would otherwise fill. On the shared volume the root
     * is inside {@code env.prepared}'s temp home and is left, as every other
     * graph leaves its own.
     *
     * <p>Which volume the run was on is the one {@code agentic.cache.instrument.checked}
     * MEASURED ({@code volume.kind} in its fragment, from {@link #describeVolume}),
     * not whether {@value #VOLUME_ENV} happens to be set: a run asked for a
     * dedicated volume and handed a plain directory is a shared-volume run, and
     * its root is not this node's to delete (#482 review, finding 2). The kind
     * is measured again here, so a volume released since is not trusted either.
     *
     * <p>Deletes only a path this run can prove is its own: the root the
     * instrument recorded, absolute, a direct child of a mount of its own, and
     * named after {@code env.prepared}'s temp home.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> releaseRoot(NodeContext ctx) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        Path root = root(ctx).toAbsolutePath().normalize();
        Map<String, Object> instrument = readFragment(ctx, "instrument");
        Object recorded = instrument == null ? null : instrument.get("volume");
        Map<String, Object> volume = recorded instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
        out.put("root", root.toString());
        if (volume == null) {
            out.put("owned", false);
            out.put("deleted", false);
            out.put("reason", "refused: the instrument recorded no volume kind for this run");
            return out;
        }
        out.put("measured_kind", volume.get("kind"));
        if (!VOLUME_DEDICATED.equals(volume.get("kind"))) {
            out.put("deleted", false);
            out.put("reason", "shared volume (measured): the root stays in env.prepared's temp home");
            return out;
        }
        Path parent = root.getParent();
        boolean parentIsOwnMount = parent != null && parent.getParent() != null
                && Files.isDirectory(parent)
                && !Files.getFileStore(parent).equals(Files.getFileStore(parent.getParent()));
        boolean owned = root.isAbsolute()
                && volume.get("root") != null
                && root.equals(Path.of(String.valueOf(volume.get("root"))).toAbsolutePath().normalize())
                && parentIsOwnMount
                && root.getFileName().toString().startsWith("sm-testgraph-");
        out.put("parent_is_own_mount_now", parentIsOwnMount);
        out.put("owned", owned);
        if (!owned) {
            out.put("deleted", false);
            out.put("reason", "refused: not provably this run's root on a dedicated volume");
            return out;
        }
        // MRC-7 (#470): store entries are sealed read-only, directories
        // included, and a directory without its write bit cannot be emptied.
        makeWritable(root.resolve("shared-store"));
        ArtifactDagSupport.deleteTree(root);
        out.put("deleted", !Files.exists(root));
        return out;
    }

    // ---------------------------------------------------------------- host

    /** One-minute load average, or -1 where the platform does not report it. */
    static double loadAverage() {
        double load = java.lang.management.ManagementFactory.getOperatingSystemMXBean()
                .getSystemLoadAverage();
        return Math.round(load * 100.0) / 100.0;
    }

    /**
     * Wall time of the CLI doing nothing ({@code --version}): the jbang and
     * JVM start every timed step also pays, on this host, under this load.
     */
    static long cliFloorMs(NodeContext ctx, String label, Path envStore) throws IOException {
        long started = System.nanoTime();
        sm(ctx, label, envStore, "--version");
        return (System.nanoTime() - started) / 1_000_000L;
    }

    // --------------------------------------------------------- free space

    /**
     * Available KiB on the volume holding {@code path}, after a {@code sync}.
     *
     * <p>{@code df -kP}: the POSIX single-line format, so the available column
     * is the fourth on macOS and Linux alike.
     */
    static long freeKib(Path path) throws IOException {
        capture(List.of("sync"));
        String out = capture(List.of("df", "-kP", path.toString()));
        String last = "";
        for (String line : out.split("\n")) {
            if (!line.isBlank()) last = line;
        }
        String[] columns = last.trim().split("\\s+");
        if (columns.length < 4) throw new IOException("unreadable df output: " + out);
        try {
            return Long.parseLong(columns[3]);
        } catch (NumberFormatException e) {
            throw new IOException("unreadable df output: " + out);
        }
    }

    /**
     * Free space sampled with nothing of this graph's running: what the rest of
     * the host does to the number in that window.
     */
    static Map<String, Object> idle(Path volume, int samples, long intervalMs)
            throws IOException {
        List<Long> readings = new ArrayList<>();
        long started = System.nanoTime();
        for (int i = 0; i < samples; i++) {
            if (i > 0) {
                try {
                    Thread.sleep(intervalMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("idle sampling interrupted", interrupted);
                }
            }
            readings.add(freeKib(volume));
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (long reading : readings) {
            min = Math.min(min, reading);
            max = Math.max(max, reading);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("window_ms", (System.nanoTime() - started) / 1_000_000L);
        out.put("samples_kib", readings);
        // max - min over the window: how far the number moved by itself.
        out.put("spread_kib", max - min);
        // first - last: positive when the host CONSUMED space while idle.
        out.put("drift_kib", readings.get(0) - readings.get(readings.size() - 1));
        return out;
    }

    /** Stop the gateway {@code install} started for the project home. */
    static ProcessRecord gatewayDown(NodeContext ctx, String label) throws IOException {
        return sm(ctx, label, storeOf(projectWorkspace(ctx)), "gateway", "down");
    }

    // -------------------------------------------------------------- census

    static Path classProbe() {
        return Path.of(System.getProperty("user.dir"))
                .resolve("sources/agentic-cache/classprobe.py");
    }

    /**
     * Run {@code classprobe.py}: each target directory against each reference
     * tree and against their union. Throws rather than answering a quiet zero
     * when the probe could not be run.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> classProbe(Map<String, Path> references,
                                          Map<String, Path> targets) throws IOException {
        String python = StorageSharing.python();
        if (python == null) throw new IOException("no python3 on PATH to run the extent probe");
        List<String> command = new ArrayList<>(
                List.of(python, "-W", "ignore", classProbe().toString()));
        for (Map.Entry<String, Path> ref : references.entrySet()) {
            command.add("--ref");
            command.add(ref.getKey() + "=" + ref.getValue());
        }
        for (Map.Entry<String, Path> target : targets.entrySet()) {
            command.add("--target");
            command.add(target.getKey() + "=" + target.getValue());
        }
        return JsonMapper.MAPPER.readValue(capture(command), Map.class);
    }

    /**
     * Per-class bytes of the home at {@code store}, and how many of them are
     * backed by each reference tree.
     *
     * <p>Every class carries every field, with {@code null} for a reference
     * this census was not given — a project home has no project to be shared
     * with — so a reader never has to ask whether a key is present.
     *
     * @return {@code {"classes": {<class>: {...}}, "total": {...},
     *         "probe_errors": n}}
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> census(Path store, Map<String, Path> references)
            throws IOException {
        Map<String, Path> targetDirs = new LinkedHashMap<>();
        long looseFiles = 0;
        long looseBytes = 0;
        for (String top : ArtifactDagSupport.names(store)) {
            Path entry = store.resolve(top);
            if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                targetDirs.put(top, entry);
            } else if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                looseFiles++;
                looseBytes += Files.size(entry);
            }
        }
        if (targetDirs.isEmpty()) throw new IOException("no directory to measure under " + store);

        Map<String, Object> probe = classProbe(references, targetDirs);
        Map<String, Object> probed = (Map<String, Object>) probe.get("targets");

        Map<String, long[]> sums = new LinkedHashMap<>();
        // files, apparent, measurable, sharedAny, probeErrors, project, package, sibling
        for (String name : CLASSES) sums.put(name, new long[8]);
        for (Map.Entry<String, Object> target : probed.entrySet()) {
            Map<String, Object> stats = (Map<String, Object>) target.getValue();
            Map<String, Object> sharedWith = (Map<String, Object>) stats.get("sharedWith");
            long[] sum = sums.get(classOf(target.getKey()));
            sum[0] += number(stats.get("files"));
            sum[1] += number(stats.get("bytes"));
            sum[2] += number(stats.get("measurableBytes"));
            sum[3] += number(stats.get("sharedWithAny"));
            sum[4] += number(stats.get("probeErrors"));
            sum[5] += number(sharedWith.get(REF_PROJECT));
            sum[6] += number(sharedWith.get(REF_PACKAGE_CACHE));
            sum[7] += number(sharedWith.get(REF_SIBLING));
        }
        sums.get(CLASS_OTHER)[0] += looseFiles;
        sums.get(CLASS_OTHER)[1] += looseBytes;

        Map<String, Object> classes = new LinkedHashMap<>();
        long[] total = new long[8];
        for (String name : CLASSES) {
            long[] sum = sums.get(name);
            for (int i = 0; i < total.length; i++) total[i] += sum[i];
            classes.put(name, classJson(sum, references));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("classes", classes);
        out.put("total", classJson(total, references));
        out.put("probe_errors", total[4]);
        out.put("probe_error_samples", probe.get("errors"));
        return out;
    }

    private static Map<String, Object> classJson(long[] sum, Map<String, Path> references) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("files", sum[0]);
        out.put("apparent_bytes", sum[1]);
        // Files of at least 4096 bytes: the only ones the probe answers for.
        out.put("measurable_bytes", sum[2]);
        out.put("shared_with_project_bytes",
                references.containsKey(REF_PROJECT) ? (Object) sum[5] : null);
        out.put("shared_with_package_cache_bytes",
                references.containsKey(REF_PACKAGE_CACHE) ? (Object) sum[6] : null);
        out.put("shared_with_sibling_bytes",
                references.containsKey(REF_SIBLING) ? (Object) sum[7] : null);
        // Measurable bytes backed by NONE of the references: this home's own.
        out.put("private_bytes", sum[2] - sum[3]);
        out.put("probe_errors", sum[4]);
        return out;
    }

    static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    /** {@code after - before}, per class, for the three additive fields. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> growth(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> classesBefore = (Map<String, Object>) before.get("classes");
        Map<String, Object> classesAfter = (Map<String, Object>) after.get("classes");
        Map<String, Object> out = new LinkedHashMap<>();
        for (String name : CLASSES) {
            out.put(name, growthOf((Map<String, Object>) classesBefore.get(name),
                    (Map<String, Object>) classesAfter.get(name)));
        }
        out.put("total", growthOf((Map<String, Object>) before.get("total"),
                (Map<String, Object>) after.get("total")));
        return out;
    }

    private static Map<String, Object> growthOf(Map<String, Object> before,
                                                Map<String, Object> after) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String field : List.of("files", "apparent_bytes", "private_bytes")) {
            out.put(field, number(after.get(field)) - number(before.get(field)));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static long classField(Map<String, Object> census, String name, String field) {
        Map<String, Object> classes = (Map<String, Object>) census.get("classes");
        return number(((Map<String, Object>) classes.get(name)).get(field));
    }

    /**
     * Whether a home holds every artifact the four fixture units declare:
     * both skill-script trees with their payload, the uv tool's environment and
     * the npm prefix. Read from the filesystem, not from a command's report.
     */
    static boolean everyDeclaredArtifactIsBuilt(Path store) throws IOException {
        Path envOne = store.resolve("cache").resolve(
                ArtifactDagSupport.treeDirName(ENV_ONE, ENV_ONE_TOOL)).resolve("env/payload.bin");
        Path envTwo = store.resolve("cache").resolve(
                ArtifactDagSupport.treeDirName(ENV_TWO, ENV_TWO_TOOL)).resolve("env/payload.bin");
        return Files.isRegularFile(envOne) && Files.size(envOne) == ENV_PAYLOAD_BYTES
                && Files.isRegularFile(envTwo) && Files.size(envTwo) == ENV_PAYLOAD_BYTES
                && Files.isDirectory(store.resolve("venvs").resolve(UV_DIST))
                && Files.isDirectory(store.resolve("npm").resolve(NPM_UNIT))
                && Files.exists(store.resolve("bin/cli").resolve(UV_DIST))
                && Files.exists(store.resolve("bin/cli").resolve(NPM_BIN));
    }

    /** Which of the provisioned class directories exist and hold something. */
    static List<String> populated(Path store) {
        List<String> out = new ArrayList<>();
        for (String top : List.of("cache", "venvs", "npm", "tools", "pm")) {
            List<String> names = ArtifactDagSupport.names(store.resolve(top));
            // Under cache/ only the skill-script trees are a class. The rest is
            // the home's own bookkeeping: since MRC-11 every clone writes its
            // shape record there (cache/applied-shape.json).
            if (top.equals("cache")) {
                names = names.stream().filter(n -> n.startsWith("skill-script-")).toList();
            }
            if (!names.isEmpty()) out.add(top);
        }
        return out;
    }

    // ----------------------------------------------------------- fragments

    static Path readingDir(NodeContext ctx) throws IOException {
        Path dir = ctx.reportDir().resolve(GRAPH);
        Files.createDirectories(dir.resolve("fragments"));
        return dir;
    }

    /** Each measuring node writes its part of the reading; the last node joins them. */
    static void writeFragment(NodeContext ctx, String name, Map<String, Object> fragment)
            throws IOException {
        Files.writeString(readingDir(ctx).resolve("fragments").resolve(name + ".json"),
                JsonMapper.MAPPER.writeValueAsString(fragment) + "\n");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> readFragment(NodeContext ctx, String name) throws IOException {
        Path file = readingDir(ctx).resolve("fragments").resolve(name + ".json");
        if (!Files.isRegularFile(file)) return null;
        return JsonMapper.MAPPER.readValue(Files.readString(file), Map.class);
    }

    // ----------------------------------------------- the two worktree steps

    /**
     * Stand up one worktree home the way {@code skt ticket new} does, and
     * record what it cost.
     *
     * <p>The steps are {@code bootstrap-home.sh}'s, in its order, each driven
     * with the checkout's raw build: {@code home clone}, {@code home policy
     * live}, {@code home describe --write}, {@code home drift --record},
     * {@code sync --skip-mcp}, {@code home refresh-plugins}, and the
     * {@code exec --print-env} probe it ends on. What {@code skt ticket new}
     * also does and this does not: {@code git worktree add} (the checkout is
     * not the home's cost) and the project's {@code [worktree] provision} hook
     * (the fixture project declares none).
     *
     * <p>{@code home drift --record} and {@code sync --skip-mcp} are
     * {@code || true} in the script, so their exit codes are recorded and not
     * asserted.
     */
    static NodeResult createWorktree(NodeContext ctx, String nodeId, String key)
            throws IOException {
        String refusal = whyNotMeasurable(ctx);
        if (refusal != null) return NodeResult.fail(nodeId, refusal);
        Path project = storeOf(projectWorkspace(ctx));
        Path ws = workspace(worktreeWorkspace(ctx, key));
        Path store = storeOf(ws);
        Path volume = root(ctx);

        Map<String, Object> idleBefore = idle(volume, 4, 500);
        List<Step> steps = new ArrayList<>();
        steps.add(step(ctx, "home-clone", freeKib(volume), volume, project,
                "home", "clone", "--from", project.toString(), "--to", store.toString()));
        // What the copy itself carried, read before any later step can
        // provision into it. The probe only reads, and the free space is
        // re-read after it so the next step's delta is that step's.
        Map<String, Object> censusAfterClone = census(store, references(ctx, key));
        List<String> populatedAfterClone = populated(store);
        steps.add(step(ctx, "home-policy-live", freeKib(volume), volume, store,
                "home", "policy", "live", "--home", store.toString()));
        steps.add(step(ctx, "home-describe-write", last(steps).freeAfterKib(), volume, store,
                "home", "describe", "--home", store.toString(),
                "--home-root", ws.toString(), "--write"));
        steps.add(step(ctx, "home-drift-record", last(steps).freeAfterKib(), volume, store,
                "home", "drift", "--home", store.toString(), "--record"));
        steps.add(step(ctx, "sync-skip-mcp", last(steps).freeAfterKib(), volume, store,
                "sync", "--skip-mcp", "--home", store.toString()));
        steps.add(step(ctx, "home-refresh-plugins", last(steps).freeAfterKib(), volume, store,
                "home", "refresh-plugins", "--home", store.toString()));
        steps.add(step(ctx, "exec-print-env", last(steps).freeAfterKib(), volume, store,
                "exec", "--home", store.toString(), "--no-reconcile", "--ack-drift",
                "--print-env"));

        long wallMs = 0;
        List<Map<String, Object>> stepJson = new ArrayList<>();
        Map<String, Integer> exits = new LinkedHashMap<>();
        for (Step s : steps) {
            wallMs += s.wallMs();
            stepJson.add(s.json());
            exits.put(s.name(), s.record().exitCode());
        }
        long dfDeltaKib = 0;
        for (Step s : steps) dfDeltaKib += s.dfDeltaKib();
        double load = loadAverage();
        long cliFloorMs = cliFloorMs(ctx, "cli-floor", store);

        Map<String, Object> census = census(store, references(ctx, key));

        Map<String, Object> fragment = new LinkedHashMap<>();
        fragment.put("home", store.toString());
        fragment.put("wall_ms", wallMs);
        fragment.put("df_delta_kib", dfDeltaKib);
        fragment.put("idle_before", idleBefore);
        fragment.put("load_average_1m", load);
        fragment.put("cli_floor_ms", cliFloorMs);
        fragment.put("steps", stepJson);
        fragment.put("provisioned_class_dirs_after_clone", populatedAfterClone);
        fragment.put("provisioned_class_dirs", populated(store));
        fragment.put("every_declared_artifact_built",
                everyDeclaredArtifactIsBuilt(store));
        fragment.put("census_after_clone", censusAfterClone);
        // What the steps AFTER the clone added, per class: at the epic base
        // this is where `sync --skip-mcp` re-provisions every tree the clone
        // left behind.
        fragment.put("growth_after_clone", growth(censusAfterClone, census));
        fragment.put("census", census);
        writeFragment(ctx, "worktree-" + key + "-create", fragment);

        boolean the_home_was_cloned = exits.get("home-clone") == 0
                && Files.isDirectory(store.resolve("skills").resolve(ENV_ONE));
        boolean the_home_was_declared_live = exits.get("home-policy-live") == 0;
        boolean the_home_descriptor_was_written = exits.get("home-describe-write") == 0
                && Files.isRegularFile(store.resolve("home.runtime.json"));
        boolean the_plugin_refresh_ran = exits.get("home-refresh-plugins") == 0;
        boolean the_launch_environment_resolved = exits.get("exec-print-env") == 0;
        boolean the_probe_answered_for_every_file = number(census.get("probe_errors")) == 0;

        boolean pass = the_home_was_cloned && the_home_was_declared_live
                && the_home_descriptor_was_written && the_plugin_refresh_ran
                && the_launch_environment_resolved && the_probe_answered_for_every_file;
        NodeResult result = pass
                ? NodeResult.pass(nodeId)
                : NodeResult.fail(nodeId, "exits=" + exits + " probeErrors="
                        + census.get("probe_errors") + " samples="
                        + census.get("probe_error_samples"));
        for (Step s : steps) result = result.process(s.record());
        return result
                .assertion("the_home_was_cloned", the_home_was_cloned)
                .assertion("the_home_was_declared_live", the_home_was_declared_live)
                .assertion("the_home_descriptor_was_written", the_home_descriptor_was_written)
                .assertion("the_plugin_refresh_ran", the_plugin_refresh_ran)
                .assertion("the_launch_environment_resolved", the_launch_environment_resolved)
                .assertion("the_probe_answered_for_every_file",
                        the_probe_answered_for_every_file)
                .metric("createWallMs", wallMs)
                .metric("createDfDeltaKib", dfDeltaKib)
                .metric("idleBeforeSpreadKib", number(idleBefore.get("spread_kib")))
                .metric("driftRecordExit", exits.get("home-drift-record"))
                .metric("syncExit", exits.get("sync-skip-mcp"))
                .publish("home", store.toString())
                .publish("workspace", ws.toString());
    }

    /**
     * Build every artifact the fixture units declare in one worktree home, and
     * record the cost again, attributed per class.
     *
     * <p>{@code build --all --yes} is the verb that derives every artifact it
     * has a producer for, which is every CLI dependency the fixture declares.
     * The unit store has no producer and is already present: a clone carries
     * it.
     */
    @SuppressWarnings("unchecked")
    static NodeResult buildWorktree(NodeContext ctx, String nodeId, String key)
            throws IOException {
        String refusal = whyNotMeasurable(ctx);
        if (refusal != null) return NodeResult.fail(nodeId, refusal);
        Path ws = worktreeWorkspace(ctx, key);
        Path store = storeOf(ws);
        Path volume = root(ctx);
        Map<String, Object> created = readFragment(ctx, "worktree-" + key + "-create");
        if (created == null || !Files.isDirectory(store)) {
            return NodeResult.fail(nodeId, "worktree home " + key + " was not created");
        }
        Map<String, Object> censusBefore = (Map<String, Object>) created.get("census");
        boolean builtBefore = everyDeclaredArtifactIsBuilt(store);

        Map<String, Object> idleBefore = idle(volume, 4, 500);
        Step build = step(ctx, "build-all", freeKib(volume), volume, store,
                "build", "--all", "--yes");
        Step verify = step(ctx, "home-verify", build.freeAfterKib(), volume, store,
                "home", "verify", "--home", store.toString());

        Map<String, Object> censusAfter = census(store, references(ctx, key));
        Map<String, Object> growth = growth(censusBefore, censusAfter);
        boolean builtAfter = everyDeclaredArtifactIsBuilt(store);

        Map<String, Object> fragment = new LinkedHashMap<>();
        fragment.put("wall_ms", build.wallMs());
        fragment.put("df_delta_kib", build.dfDeltaKib());
        fragment.put("idle_before", idleBefore);
        fragment.put("load_average_1m", loadAverage());
        fragment.put("command", "build --all --yes");
        fragment.put("exit", build.record().exitCode());
        fragment.put("every_declared_artifact_built_before", builtBefore);
        fragment.put("every_declared_artifact_built", builtAfter);
        fragment.put("provisioned_class_dirs", populated(store));
        fragment.put("home_verify_exit", verify.record().exitCode());
        fragment.put("growth", growth);
        fragment.put("census", censusAfter);
        writeFragment(ctx, "worktree-" + key + "-build", fragment);

        boolean the_build_exited_zero = build.record().exitCode() == 0;
        boolean the_probe_answered_for_every_file =
                number(censusAfter.get("probe_errors")) == 0;

        boolean pass = the_build_exited_zero && builtAfter && the_probe_answered_for_every_file;
        NodeResult result = pass
                ? NodeResult.pass(nodeId)
                : NodeResult.fail(nodeId, "buildExit=" + build.record().exitCode()
                        + " everyDeclaredArtifactBuilt=" + builtAfter
                        + " populated=" + populated(store)
                        + " probeErrors=" + censusAfter.get("probe_errors"));
        result = result.process(build.record()).process(verify.record())
                .assertion("the_build_exited_zero", the_build_exited_zero)
                .assertion("every_declared_artifact_is_on_disk_after_the_build", builtAfter)
                .assertion("the_probe_answered_for_every_file",
                        the_probe_answered_for_every_file)
                .metric("buildWallMs", build.wallMs())
                .metric("buildDfDeltaKib", build.dfDeltaKib())
                .metric("idleBeforeSpreadKib", number(idleBefore.get("spread_kib")))
                .metric("homeVerifyExit", verify.record().exitCode());
        Map<String, Object> grownClasses = growth;
        for (String name : CLASSES) {
            Map<String, Object> g = (Map<String, Object>) grownClasses.get(name);
            result = result.metric("privateGrowthBytes." + name, number(g.get("private_bytes")));
        }
        return result;
    }

    /** What a worktree home's bytes may be backed by. */
    private static Map<String, Path> references(NodeContext ctx, String key) throws IOException {
        Map<String, Path> references = new LinkedHashMap<>();
        references.put(REF_PROJECT, storeOf(projectWorkspace(ctx)));
        references.put(REF_PACKAGE_CACHE, packageCache(ctx));
        // The second worktree home is also asked about the first: a saving
        // that comes from a sibling rather than from the project is the thing
        // a shared store (MRC-7) would produce.
        if (!"a".equals(key)) references.put(REF_SIBLING, storeOf(worktreeWorkspace(ctx, "a")));
        return references;
    }

    private static Step last(List<Step> steps) {
        return steps.get(steps.size() - 1);
    }

    // ------------------------------------------------------------- units row

    /** Where a home keeps unit trees: the four unit kinds, then mono-repo checkouts. */
    static final List<String> UNIT_ROOTS = List.of("skills", "plugins", "docs", "harnesses", "repos");

    /**
     * The units row of one child home (MRC-29, #518; GOAL-child-home-shares-units):
     * how many unit trees the home holds a COPY of, how many hold their own git
     * object store, and what the units class weighs.
     *
     * <p>Per directory {@code <root>/<name>} under {@link #UNIT_ROOTS}:
     * <ul>
     *   <li>a symbolic link is {@code linked}: the tree is somebody else's;</li>
     *   <li>a {@code .git} FILE ({@code gitdir: ...}) is a {@code worktree} of a
     *       repo store elsewhere: its files are a checkout, not a copy;</li>
     *   <li>a {@code .git} DIRECTORY is an {@code own_object_store}, and the tree
     *       is a copy (a clone of a clone is still a copy);</li>
     *   <li>no {@code .git} at all is a plain copied tree.</li>
     * </ul>
     * {@code unit_trees_copied} counts the last two together. Bytes are apparent
     * sizes of regular files (never {@code du}); the units class's PRIVATE
     * bytes come from the extent probe's census and are read beside this row.
     */
    static Map<String, Object> unitsRow(Path store) throws IOException {
        long dirs = 0, copied = 0, ownStores = 0, worktrees = 0, linked = 0;
        long apparent = 0, objectStoreApparent = 0;
        Map<String, Object> perRoot = new LinkedHashMap<>();
        List<Map<String, Object>> units = new ArrayList<>();
        for (String rootName : UNIT_ROOTS) {
            Path dir = store.resolve(rootName);
            long here = 0;
            for (String name : ArtifactDagSupport.names(dir)) {
                Path unit = dir.resolve(name);
                if (!Files.isDirectory(unit)) continue;
                here++;
                dirs++;
                Path git = unit.resolve(".git");
                String shape;
                long bytes = 0, storeBytes = 0;
                if (Files.isSymbolicLink(unit)) {
                    shape = "linked";
                    linked++;
                } else {
                    bytes = apparentBytes(unit);
                    if (Files.isDirectory(git, LinkOption.NOFOLLOW_LINKS)) {
                        shape = "own_object_store";
                        ownStores++;
                        copied++;
                        storeBytes = apparentBytes(git);
                    } else if (Files.isRegularFile(git, LinkOption.NOFOLLOW_LINKS)) {
                        shape = "worktree";
                        worktrees++;
                    } else {
                        shape = "copied";
                        copied++;
                    }
                }
                apparent += bytes;
                objectStoreApparent += storeBytes;
                Map<String, Object> each = new LinkedHashMap<>();
                each.put("path", rootName + "/" + name);
                each.put("shape", shape);
                each.put("apparent_bytes", bytes);
                each.put("object_store_apparent_bytes", storeBytes);
                units.add(each);
            }
            perRoot.put(rootName, here);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("home", store.toString());
        out.put("unit_dirs", dirs);
        out.put("unit_trees_copied", copied);
        out.put("own_object_stores", ownStores);
        out.put("worktrees", worktrees);
        out.put("linked", linked);
        out.put("apparent_bytes", apparent);
        out.put("object_store_apparent_bytes", objectStoreApparent);
        out.put("dirs_per_root", perRoot);
        out.put("units", units);
        return out;
    }

    private static long apparentBytes(Path dir) throws IOException {
        long total = 0;
        try (var walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) total += Files.size(p);
            }
        }
        return total;
    }

    // ------------------------------------------------------------- git

    /** The commit this run measured, and whether the tree was clean. */
    static Map<String, Object> measuredCommit() {
        Map<String, Object> out = new LinkedHashMap<>();
        String repo = SmEnv.repoRoot().toString();
        try {
            out.put("commit", capture(List.of("git", "-C", repo, "rev-parse", "HEAD")).strip());
            out.put("dirty", !capture(
                    List.of("git", "-C", repo, "status", "--porcelain")).isBlank());
        } catch (IOException unreadable) {
            out.put("commit", "unknown");
            out.put("dirty", null);
        }
        return out;
    }
}
