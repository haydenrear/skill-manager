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
import java.util.concurrent.CompletableFuture;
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
 *       explicit wta executable. Tests point this at a fake script; a harness at its own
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
 * nobody is waiting for while it still holds the store lock.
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
    /**
     * {@code UV_*} the bundled engine keeps: where uv caches and finds managed Pythons, and
     * whether it may download (an operator's {@code UV_PYTHON_DOWNLOADS=never} or
     * {@code UV_OFFLINE} stays honoured). None of them chooses which wta code runs.
     */
    public static final Set<String> KEPT_UV =
            Set.of("UV_CACHE_DIR", "UV_PYTHON_INSTALL_DIR", "UV_PYTHON_DOWNLOADS", "UV_OFFLINE");

    private final List<String> command;
    private final Map<String, String> env;
    private final boolean bundled;
    private final String describedAs;
    private Duration timeout = DEFAULT_TIMEOUT;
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
            Path p = Path.of(explicit);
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
        return new WtaClient(cmd, e, true, "uv project " + project);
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
     */
    public WtaResult run(List<String> args) throws IOException {
        List<String> argv = new ArrayList<>(command);
        argv.addAll(args);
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
        proc.getOutputStream().close();
        CompletableFuture<String> out = drain(proc.getInputStream());
        CompletableFuture<String> err = drain(proc.getErrorStream());
        int code;
        try {
            if (!proc.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                destroyTree(proc);
                throw new WtaProtocolException(WtaClientFailure.TIMEOUT, "wta " + String.join(" ", args)
                        + " did not finish within " + timeout + " (" + describedAs + ")");
            }
            code = proc.exitValue();
        } catch (InterruptedException ie) {
            destroyTree(proc);
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for wta", ie);
        }
        String stdout = out.join();
        String stderr = err.join();
        try {
            return WtaResult.decode(stdout, code);
        } catch (WtaProtocolException e) {
            String tail = stderr.isBlank() ? "" : " -- stderr: " + WtaResult.clip(stderr);
            throw new WtaProtocolException(e.failure(),
                    e.getMessage() + " (" + describedAs + ", exit " + code + ")" + tail, e);
        }
    }

    public WtaResult run(String... args) throws IOException {
        return run(List.of(args));
    }

    /** {@link #run}, raising {@link WtaCaseException} unless the outcome is ok. */
    public WtaResult runOrThrow(List<String> args) throws IOException {
        WtaResult r = run(args);
        if (!r.ok()) throw new WtaCaseException(r);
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

    private static CompletableFuture<String> drain(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (in) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "";
            }
        });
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
