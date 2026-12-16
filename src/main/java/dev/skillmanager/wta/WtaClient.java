package dev.skillmanager.wta;

import dev.skillmanager.cli.SkillManagerCli;
import dev.skillmanager.pm.PackageManagerRuntime;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * The one way skill-manager reaches the worktree engine: run the bundled {@code wta},
 * decode its JSON ({@link WtaResult}), and hand back either the result or a typed failure.
 * Nothing else in skill-manager starts a wta process.
 *
 * <h2>Which wta, from a home</h2>
 *
 * <p>wta ships inside skill-manager, pinned to its version ({@code wta/} is a uv project
 * next to {@code virtual-mcp-gateway/}), so a home needs no plugin to use it.
 * {@link #locate} probes, in order, and refuses rather than guessing when none answers:
 *
 * <ol>
 *   <li>{@code SKILL_MANAGER_WTA} (or the {@code skill-manager.wta} system property): an
 *       explicit wta executable, resolved once against the working directory to an absolute path that is both checked and run (MRC-50, R2D-C5). Tests point this at a fake script; a harness at its own
 *       build. <b>A release ignores it</b> (MRC-46, R2B-C7) unless the override's catalog is
 *       the bundled one -- same {@code pyproject.toml} version and byte-identical generated
 *       {@code src/wta/cases.py}, found in the wta project the executable sits in -- and says
 *       so ({@link #notes}). A release is an install dir with a bundled {@code wta/} and no
 *       {@code SkillManager.java} (a source checkout has one); there an override would replace
 *       the engine the release was tested with by one nobody can name.</li>
 *   <li>The bundled project at {@code $SKILL_MANAGER_INSTALL_DIR/wta} -- every launcher
 *       exports the install dir (see {@link dev.skillmanager.launch.RunningCli}): a source
 *       checkout's {@code ./skill-manager} exports the checkout, a release's
 *       {@code bin/skill-manager} exports {@code <stage>/share}.</li>
 * </ol>
 *
 * <p>There is deliberately <b>no working-directory fallback</b> (MRC-43, C7): a checkout
 * that happens to be the cwd may be another skill-manager version, and its wta would judge
 * this home with another catalog. No launcher, no wta -- said, not guessed.
 *
 * <p>A run that does not finish within its timeout is killed with <b>every process it
 * started</b> (uv, the python under it, anything wta spawned), so no wta outlives the answer
 * nobody is waiting for while it still holds the store lock. <b>One deadline</b> covers the
 * process's exit AND reading both of its pipes (MRC-48, R2C-C7): a child left holding stdout
 * does not keep {@link #run} waiting. wta is started as the leader of its own process group
 * ({@link #groupLeaderPrefix}), and at the deadline the whole group is killed -- including a
 * child whose parent already exited, which is no longer anyone's descendant -- and the run is
 * {@link WtaClientFailure#TIMEOUT}. Stdout past {@link #DEFAULT_OUTPUT_CAP} is
 * {@link WtaClientFailure#NOT_JSON}; stderr past it is truncated.
 *
 * <p>A bundled project runs as {@code uv run --frozen --no-dev --quiet --project <wta> wta ...}
 * with the home's uv (bundled under {@code pm/}, else PATH). Its virtual environment lives in
 * the home, at {@code <home>/cache/wta/<version>/venv} ({@code UV_PROJECT_ENVIRONMENT}), so a
 * read-only install directory is never written and two homes never share a venv.
 *
 * <p><b>Only the bundled engine answers</b> (MRC-46, R2B-C6): the child of a bundled project
 * inherits no {@code PYTHON*}, no {@code UV_*} and no {@code VIRTUAL_ENV} from the caller --
 * a {@code PYTHONPATH} entry is searched before the venv's editable {@code .pth}, so any other
 * {@code wta} package on it would answer instead, exit 0. Kept: {@link #KEPT_UV}, which say
 * where uv caches and finds interpreters and whether it may download, not which code runs.
 *
 * <p>The child runs in the <b>caller's working directory</b> (R2B-C8), so a relative path an
 * agent passes ({@code --store ./x}) means what it means in the agent's shell.
 */
public final class WtaClient {

    public static final String ENV_WTA = "SKILL_MANAGER_WTA";
    public static final String PROP_WTA = "skill-manager.wta";
    public static final String ENV_INSTALL_DIR = "SKILL_MANAGER_INSTALL_DIR";
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);
    /** The most stdout (and kept stderr) one run reads: no wta document comes near it (R2C-C7). */
    public static final long DEFAULT_OUTPUT_CAP = 16L * 1024 * 1024;
    /**
     * {@code UV_*} the bundled engine keeps: where uv caches and finds managed Pythons, and
     * whether it may download (an operator's {@code UV_PYTHON_DOWNLOADS=never} or
     * {@code UV_OFFLINE} stays honoured). None of them chooses which wta code runs.
     */
    public static final Set<String> KEPT_UV =
            Set.of("UV_CACHE_DIR", "UV_PYTHON_INSTALL_DIR", "UV_PYTHON_DOWNLOADS", "UV_OFFLINE");

    private final List<String> command;
    private Path bundledProject;
    private final Map<String, String> env;
    private final boolean bundled;
    private final String describedAs;
    private Duration timeout = DEFAULT_TIMEOUT;
    private long outputCap = DEFAULT_OUTPUT_CAP;
    private Map<String, String> inheritedExtra = Map.of();
    private final List<String> notes = new ArrayList<>();

    private WtaClient(List<String> command, Map<String, String> env, boolean bundled, String describedAs) {
        this.command = List.copyOf(command);
        this.env = Map.copyOf(env);
        this.bundled = bundled;
        this.describedAs = describedAs;
    }

    /** A client for this home, located from the real process environment. */
    public static WtaClient forStore(SkillStore store) throws WtaUnavailableException {
        WtaClient c = locate(WtaClient::processEnv, store.root(), new PackageManagerRuntime(store).availablePath("uv"));
        for (String note : c.notes()) dev.skillmanager.util.Log.warn("wta: %s", note);
        return c;
    }

    /**
     * The testable form: every ambient input is a parameter.
     *
     * @param env  environment lookup ({@link #ENV_WTA}, {@link #ENV_INSTALL_DIR})
     * @param home the skill-manager home wta runs for (its venv lives there)
     * @param uv   the uv executable to run a bundled project with, or null if none
     */
    public static WtaClient locate(Function<String, String> env, Path home, String uv)
            throws WtaUnavailableException {
        List<String> probes = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String install = blankToNull(env.apply(ENV_INSTALL_DIR));
        Path bundledProject = install == null ? null : Path.of(install).resolve("wta");
        boolean release = install != null
                && Files.isRegularFile(bundledProject.resolve("pyproject.toml"))
                && !Files.isRegularFile(Path.of(install).resolve("SkillManager.java"));

        String explicit = blankToNull(env.apply(ENV_WTA));
        if (explicit != null) {
            // R2D-C5: resolved ONCE, against the working directory, to an absolute path -- the file
            // checked here is the file run. A bare name used to be checked in the cwd but exec'd
            // through PATH.
            Path p = Path.of(explicit).toAbsolutePath().normalize();
            if (!(Files.isRegularFile(p) && Files.isExecutable(p))) {
                // An explicit pin that does not work is refused, never skipped: falling through to
                // another wta would run something other than what the caller named.
                throw new WtaUnavailableException(ENV_WTA + "=" + explicit + " is not an executable file");
            }
            String mismatch = release ? catalogMismatch(p, bundledProject) : null;
            if (mismatch == null) {
                return new WtaClient(List.of(p.toString()), Map.of(), false, ENV_WTA + "=" + p);
            }
            // R2B-C7: a release runs the engine it shipped. Said, never silent.
            notes.add(ENV_WTA + " (or -D" + PROP_WTA + ")=" + p + " ignored: this release runs its bundled wta at "
                    + bundledProject + "; " + mismatch);
            probes.add(ENV_WTA + ": ignored by a release (" + mismatch + ")");
        } else {
            probes.add(ENV_WTA + ": unset");
        }

        if (install == null) {
            probes.add(ENV_INSTALL_DIR + ": unset");
        } else if (!Files.isRegularFile(bundledProject.resolve("pyproject.toml"))) {
            probes.add(bundledProject + ": no pyproject.toml");
        } else if (uv == null) {
            probes.add(bundledProject + ": found, but no uv (bundled under <home>/pm or on PATH) to run it");
            throw new WtaUnavailableException("no wta for home " + home + " -- tried: " + String.join("; ", probes),
                    "Install uv (`skill-manager pm install uv`, or https://docs.astral.sh/uv/ so it is on PATH) "
                            + "-- the bundled wta runs under it. Then re-run.");
        } else {
            WtaClient c = bundled(bundledProject, home, uv);
            c.notes.addAll(notes);
            return c;
        }
        throw new WtaUnavailableException("no wta for home " + home + " -- tried: " + String.join("; ", probes)
                + ". Run skill-manager from its launcher (it exports " + ENV_INSTALL_DIR + "), or set "
                + ENV_WTA + " to a wta executable.");
    }

    /**
     * Why the override {@code exe} is not the release's bundled engine, or null when its catalog
     * is the bundled one: the wta project it sits in (the nearest ancestor, up to four levels,
     * holding {@code pyproject.toml} and {@code src/wta/cases.py}) has the bundled version and a
     * byte-identical generated case module.
     */
    static String catalogMismatch(Path exe, Path bundledProject) {
        Path real;
        try {
            real = exe.toRealPath();
        } catch (IOException e) {
            real = exe.toAbsolutePath();
        }
        Path project = null;
        Path p = real.getParent();
        for (int i = 0; p != null && i < 4; i++, p = p.getParent()) {
            if (Files.isRegularFile(p.resolve("pyproject.toml")) && Files.isRegularFile(p.resolve("src/wta/cases.py"))) {
                project = p;
                break;
            }
        }
        if (project == null) return "its catalog cannot be read (no wta project with src/wta/cases.py above it)";
        String theirs = projectVersion(project);
        String ours = projectVersion(bundledProject);
        if (theirs == null || !theirs.equals(ours)) {
            return "its version is " + theirs + ", the bundled wta's is " + ours;
        }
        try {
            if (!java.util.Arrays.equals(Files.readAllBytes(project.resolve("src/wta/cases.py")),
                    Files.readAllBytes(bundledProject.resolve("src/wta/cases.py")))) {
                return "its catalog (src/wta/cases.py) differs from the bundled one at the same version " + ours;
            }
        } catch (IOException e) {
            return "its catalog cannot be compared: " + e.getMessage();
        }
        return null;
    }

    private static final java.util.regex.Pattern VERSION =
            java.util.regex.Pattern.compile("(?m)^version\\s*=\\s*\"([^\"]+)\"");

    private static String projectVersion(Path project) {
        try {
            var m = VERSION.matcher(Files.readString(project.resolve("pyproject.toml")));
            return m.find() ? m.group(1) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** A client over a bundled wta uv project, its venv in {@code home}. */
    public static WtaClient bundled(Path project, Path home, String uv) {
        Path venv = venvFor(home);
        Map<String, String> e = new LinkedHashMap<>();
        e.put("UV_PROJECT_ENVIRONMENT", venv.toString());
        e.put("PYTHONDONTWRITEBYTECODE", "1");
        List<String> cmd = List.of(uv, "run", "--frozen", "--no-dev", "--quiet",
                "--project", project.toString(), "wta");
        WtaClient c = new WtaClient(cmd, e, true, "uv project " + project);
        c.bundledProject = project;
        return c;
    }

    /** Where a home keeps the venv of the bundled wta for this skill-manager version. */
    public static Path venvFor(Path home) {
        return home.resolve("cache").resolve("wta").resolve(version()).resolve("venv");
    }

    /** This skill-manager's version: the bundled wta is pinned to it. */
    public static String version() {
        String r = SkillManagerCli.RELEASE;
        int sp = r.lastIndexOf(' ');
        return sp < 0 ? r : r.substring(sp + 1);
    }

    public WtaClient withTimeout(Duration t) {
        this.timeout = t;
        return this;
    }

    /** Tests: a smaller stdout cap than {@link #DEFAULT_OUTPUT_CAP}. */
    WtaClient withOutputCap(long bytes) {
        this.outputCap = bytes;
        return this;
    }

    /** The argv prefix every run starts with (the wta executable, or uv run ... wta). */
    public List<String> command() { return command; }

    /** Environment added for the child. */
    public Map<String, String> environment() { return env; }

    /** Which probe answered, for diagnostics. */
    public String describedAs() { return describedAs; }

    /** What {@link #locate} decided that the caller should be told (an override it ignored, ...). */
    public List<String> notes() { return List.copyOf(notes); }

    /** Whether this client runs the bundled uv project (and so scrubs the caller's Python environment). */
    public boolean isBundled() { return bundled; }

    /**
     * The environment the child runs with, given the one it would inherit. For the bundled
     * project every inherited {@code PYTHON*}, {@code UV_*} (but {@link #KEPT_UV}) and
     * {@code VIRTUAL_ENV} is dropped before this client's own are added (R2B-C6).
     */
    public Map<String, String> childEnvironment(Map<String, String> inherited) {
        Map<String, String> out = new LinkedHashMap<>(inherited);
        if (bundled) {
            out.keySet().removeIf(k -> k.startsWith("PYTHON") || k.equals("VIRTUAL_ENV")
                    || (k.startsWith("UV_") && !KEPT_UV.contains(k)));
        }
        out.putAll(env);
        return out;
    }

    /** Tests: run as if the caller's environment also held {@code extra}. */
    WtaClient withInherited(Map<String, String> extra) {
        this.inheritedExtra = Map.copyOf(extra);
        return this;
    }

    /**
     * Run one wta command and decode it. Refused and error outcomes are RESULTS here, not
     * exceptions; only "wta could not be run" or "its answer cannot be read" throw.
     *
     * <p>The document must answer the verb run -- the first argument that is not an option
     * (R2C-C5) -- and be complete ({@link WtaResult#decode(String, Integer, java.util.Set)}).
     */
    public WtaResult run(List<String> args) throws IOException {
        if (timeout.isNegative() || timeout.isZero()) {
            // Not "did not finish within PT-1S": wta was never given any time (step-2d nit).
            throw new WtaProtocolException(WtaClientFailure.TIMEOUT, "wta " + String.join(" ", args)
                    + " was not run: its timeout " + timeout + " leaves no time (a timeout must be greater than zero)");
        }
        // R2F-C4: the older-engine guard is here, so every path -- the passthrough and RunWta
        // (WtaEffects.run) alike -- refuses before starting a wta that would delete on the first run.
        refuseOlderEngine(args, "wta");
        List<String> prefix = groupLeaderPrefix();
        List<String> argv = new ArrayList<>(prefix);
        argv.addAll(command);
        argv.addAll(args);
        Path exe = Path.of(command.get(0));
        if (!prefix.isEmpty() && exe.isAbsolute() && !Files.isExecutable(exe)) {
            // Without the wrapper, start() would have said this; the wrapper's exec would not.
            throw new WtaUnavailableException("could not start wta (" + describedAs + "): " + exe
                    + " is not an executable file");
        }
        ProcessBuilder pb = new ProcessBuilder(argv);
        // No pb.directory(...): the child runs in the caller's working directory (R2B-C8).
        Map<String, String> inherited = new LinkedHashMap<>(pb.environment());
        inherited.putAll(inheritedExtra);
        Map<String, String> child = childEnvironment(inherited);
        pb.environment().clear();
        pb.environment().putAll(child);
        Process proc;
        try {
            proc = pb.start();
        } catch (IOException e) {
            throw new WtaUnavailableException("could not start wta (" + describedAs + "): " + e.getMessage(), e);
        }
        boolean grouped = !prefix.isEmpty();
        long deadline = System.nanoTime() + timeout.toNanos();
        proc.getOutputStream().close();
        Capture out = Capture.start(proc.getInputStream(), outputCap, () -> killGroup(proc, grouped), "wta-stdout");
        Capture err = Capture.start(proc.getErrorStream(), outputCap, null, "wta-stderr");
        int code;
        try {
            if (!proc.waitFor(left(deadline), TimeUnit.NANOSECONDS)) {
                killGroup(proc, grouped);
                throw new WtaProtocolException(WtaClientFailure.TIMEOUT, "wta " + String.join(" ", args)
                        + " did not finish within " + timeout + " (" + describedAs + ")");
            }
            code = proc.exitValue();
            if (!out.await(left(deadline)) || !err.await(left(deadline))) {
                // wta exited, but something it started still holds its output (R2C-C7).
                killGroup(proc, grouped);
                throw new WtaProtocolException(WtaClientFailure.TIMEOUT, "wta " + String.join(" ", args)
                        + " exited " + code + " but a process it started still held its output at the deadline of "
                        + timeout + " (" + describedAs + ")");
            }
        } catch (InterruptedException ie) {
            killGroup(proc, grouped);
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for wta", ie);
        }
        String stderr = err.text();
        if (out.overflowed()) {
            throw new WtaProtocolException(WtaClientFailure.NOT_JSON, "wta " + String.join(" ", args)
                    + " wrote more than the cap of " + outputCap + " bytes on stdout; it was stopped ("
                    + describedAs + ")");
        }
        String stdout = out.text();
        WtaResult r;
        try {
            r = WtaResult.decode(stdout, code, expectedVerbs(args));
        } catch (WtaProtocolException e) {
            String tail = stderr.isBlank() ? "" : " -- stderr: " + WtaResult.clip(stderr);
            throw new WtaProtocolException(e.failure(),
                    e.getMessage() + " (" + describedAs + ", exit " + code + ")" + tail, e);
        }
        String problem = protocolProblem(r, args);
        if (problem != null) {
            throw new WtaProtocolException(WtaClientFailure.DISAGREES, problem + " (" + describedAs + ", exit " + code + ")");
        }
        return r;
    }

    /**
     * Why a decoded, meaningful answer breaks announce-then-confirm for {@code wta <args>}, or
     * null (MRC-52, R2E-C3; skt's {@code protocol_problem}). Run without {@code --yes} (and not
     * for {@code --help}), a destructive verb deletes nothing and answers {@code announced} or a
     * case: an {@code ok} there means it acted -- an older wta -- or contradicts the protocol.
     */
    static String protocolProblem(WtaResult r, List<String> args) {
        // R2F-C2: "--yes" is any prefix wta's parser accepts for it (--ye), not only the literal token.
        if (r.outcome() == WtaResult.Outcome.OK && WtaResult.ANNOUNCING_VERBS.contains(r.verb())
                && !WtaArgs.confirms(args)) {
            return "wta answered 'ok' to " + r.verb() + " run without --yes, which must announce and delete nothing "
                    + "(a wta that acts here predates announce-then-confirm)";
        }
        return null;
    }

    /**
     * R2E-C6, R2F-C4: a destructive verb is never started on a wta that does not announce before
     * it deletes ({@link #announces}): SKM-WTA-UNAVAILABLE, naming {@code command} (what the
     * caller ran, e.g. {@code skill-manager wta}). {@link #run} calls it for every caller.
     */
    public void refuseOlderEngine(List<String> args, String command) throws WtaUnavailableException {
        String destructive = destructiveVerb(args);
        if (destructive == null || announces()) return;
        throw new WtaUnavailableException(command + " " + destructive + ": the wta it would run ("
                + describedAs + ") predates announce-then-confirm (its catalog has no "
                + WtaResult.ANNOUNCE_MARK + ", or cannot be read); it would delete on the first run, so it is "
                + "not run",
                "Run a wta that announces: unset " + ENV_WTA + " so the bundled one runs, or point it "
                        + "into a wta project whose catalog has " + WtaResult.ANNOUNCE_MARK + ". Then re-run.");
    }

    /** The announcing verb {@code wta <args>} runs (its first word that is not an option), or null. */
    public static String destructiveVerb(List<String> args) {
        for (String a : args) {
            if (a.startsWith("-")) continue;
            return WtaResult.ANNOUNCING_VERBS.contains(a) ? a : null;
        }
        return null;
    }

    /**
     * Whether the wta this client runs announces before it deletes: its catalog
     * ({@code src/wta/cases.py} of the wta project it runs -- the bundled one, or the project an
     * explicit executable sits in) has {@link WtaResult#ANNOUNCE_MARK}. False when that catalog
     * cannot be found or read: a wta nobody can name is not trusted to announce (R2E-C6).
     */
    public boolean announces() {
        Path project = bundled ? bundledProject : projectAbove(Path.of(command.get(0)));
        if (project == null) return false;
        try {
            String cases = Files.readString(project.resolve("src/wta/cases.py"));
            return cases.contains("'" + WtaResult.ANNOUNCE_MARK + "'") || cases.contains("\"" + WtaResult.ANNOUNCE_MARK + "\"");
        } catch (IOException e) {
            return false;
        }
    }

    /** The wta project (pyproject.toml + src/wta/cases.py) an executable sits in, up to four levels up; or null. */
    static Path projectAbove(Path exe) {
        Path real;
        try {
            real = exe.toRealPath();
        } catch (IOException e) {
            real = exe.toAbsolutePath();
        }
        Path p = real.getParent();
        for (int i = 0; p != null && i < 4; i++, p = p.getParent()) {
            if (Files.isRegularFile(p.resolve("pyproject.toml")) && Files.isRegularFile(p.resolve("src/wta/cases.py"))) {
                return p;
            }
        }
        return null;
    }

    /**
     * The verb a document answering {@code wta <args>} may name: the first argument when it is
     * not an option; before its verb is parsed wta names itself {@code wta}.
     */
    static java.util.Set<String> expectedVerbs(List<String> args) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (!args.isEmpty() && !args.get(0).startsWith("-")) {
            out.add(args.get(0));
            return out;
        }
        out.add("wta");
        for (String a : args) {
            if (!a.startsWith("-")) {
                out.add(a);
                break;
            }
        }
        return out;
    }

    private static long left(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    public WtaResult run(String... args) throws IOException {
        return run(List.of(args));
    }

    /**
     * {@link #run}, raising {@link WtaCaseException} unless the outcome is ok -- or
     * {@code announced}, which is its own outcome, never a failure (MRC-52, R2E-C8): the caller
     * checks {@link WtaResult#announced()}, renders the announcement with its own command
     * ({@link WtaCaseRendering#announcement}) and returns, exit 0.
     */
    public WtaResult runOrThrow(List<String> args) throws IOException {
        WtaResult r = run(args);
        if (!r.ok() && !r.announced()) throw new WtaCaseException(r);
        return r;
    }

    /**
     * Kill {@code proc} and every process under it. The descendants are read BEFORE the
     * parent dies -- once it is gone they are re-parented and no longer its descendants --
     * and killed right after it; a second pass catches any it started meanwhile that are
     * still attached.
     */
    static void destroyTree(Process proc) {
        List<ProcessHandle> tree = proc.descendants().toList();
        proc.destroyForcibly();
        for (ProcessHandle h : tree) h.destroyForcibly();
        for (ProcessHandle h : proc.descendants().toList()) h.destroyForcibly();
    }

    /**
     * Kill wta's whole process group (R2C-C7) -- every process that has not left it, including
     * one whose parent already exited -- and then its remaining descendants
     * ({@link #destroyTree}). The group is wta's pid: {@link #groupLeaderPrefix} made it the
     * leader.
     */
    static void killGroup(Process proc, boolean grouped) {
        if (grouped) {
            for (String kill : List.of("/bin/kill", "/usr/bin/kill")) {
                if (!Files.isExecutable(Path.of(kill))) continue;
                try {
                    Process k = new ProcessBuilder(kill, "-KILL", "--", "-" + proc.pid())
                            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                    k.waitFor(2, TimeUnit.SECONDS);
                } catch (IOException e) {
                    // fall through to the descendant kill below
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                break;
            }
        }
        destroyTree(proc);
    }

    private static volatile List<String> groupLeader;

    /**
     * The argv prefix that starts wta as the leader of a new process group (its pgid is its
     * pid, which {@code exec} keeps), so {@link #killGroup} can kill everything it started.
     * Java cannot set a child's process group itself. {@code perl} ({@code setpgrp}) is on every
     * macOS and every Debian/Ubuntu; else util-linux {@code setsid}; else none, and a timeout
     * kills the descendants it can still see.
     */
    static List<String> groupLeaderPrefix() {
        List<String> g = groupLeader;
        if (g != null) return g;
        if (Files.isExecutable(Path.of("/usr/bin/perl"))) {
            g = List.of("/usr/bin/perl", "-e",
                    "setpgrp(0,0); exec { $ARGV[0] } @ARGV or die \"wta: cannot exec $ARGV[0]: $!\\n\";", "--");
        } else if (Files.isExecutable(Path.of("/usr/bin/setsid"))) {
            g = List.of("/usr/bin/setsid");
        } else if (Files.isExecutable(Path.of("/bin/setsid"))) {
            g = List.of("/bin/setsid");
        } else {
            g = List.of();
        }
        groupLeader = g;
        return g;
    }

    /**
     * One pipe, read on its own daemon thread up to {@code cap} bytes. Past the cap, stdout
     * ({@code onOverflow} given) stops reading and stops wta; stderr keeps the first
     * {@code cap} bytes and discards the rest, so wta never blocks writing it.
     */
    static final class Capture {
        private final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        private final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        private volatile boolean overflow;

        static Capture start(InputStream in, long cap, Runnable onOverflow, String name) {
            Capture c = new Capture();
            Thread t = new Thread(() -> c.read(in, cap, onOverflow), name);
            t.setDaemon(true);
            t.start();
            return c;
        }

        private void read(InputStream in, long cap, Runnable onOverflow) {
            byte[] b = new byte[8192];
            try (in) {
                int n;
                while ((n = in.read(b)) >= 0) {
                    synchronized (buf) {
                        long room = cap - buf.size();
                        if (n <= room) {
                            buf.write(b, 0, n);
                            continue;
                        }
                        if (room > 0) buf.write(b, 0, (int) room);
                    }
                    overflow = true;
                    if (onOverflow != null) {
                        onOverflow.run();
                        return;
                    }
                }
            } catch (IOException e) {
                // the pipe closed under us (wta killed): what was read is kept
            } finally {
                done.countDown();
            }
        }

        boolean await(long nanos) throws InterruptedException {
            return done.await(nanos, TimeUnit.NANOSECONDS);
        }

        boolean overflowed() { return overflow; }

        String text() {
            synchronized (buf) {
                return buf.toString(StandardCharsets.UTF_8);
            }
        }
    }

    private static String processEnv(String name) {
        if (ENV_WTA.equals(name)) {
            String prop = System.getProperty(PROP_WTA);
            if (prop != null && !prop.isBlank()) return prop;
        }
        return System.getenv(name);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
