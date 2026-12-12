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
 *       build.</li>
 *   <li>The bundled project at {@code $SKILL_MANAGER_INSTALL_DIR/wta} -- every launcher
 *       exports the install dir (see {@link dev.skillmanager.launch.RunningCli}).</li>
 *   <li>A skill-manager source checkout as the working directory ({@code SkillManager.java}
 *       and {@code wta/pyproject.toml} both present), as {@code GatewayRuntime} falls back
 *       for the gateway source.</li>
 * </ol>
 *
 * <p>A bundled project runs as {@code uv run --frozen --no-dev --quiet --project <wta> wta ...}
 * with the home's uv (bundled under {@code pm/}, else PATH). Its virtual environment lives in
 * the home, at {@code <home>/cache/wta/<version>/venv} ({@code UV_PROJECT_ENVIRONMENT}), so a
 * read-only install directory is never written and two homes never share a venv.
 */
public final class WtaClient {

    public static final String ENV_WTA = "SKILL_MANAGER_WTA";
    public static final String PROP_WTA = "skill-manager.wta";
    public static final String ENV_INSTALL_DIR = "SKILL_MANAGER_INSTALL_DIR";
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);

    private final List<String> command;
    private final Map<String, String> env;
    private final Path workingDir;
    private final String describedAs;
    private Duration timeout = DEFAULT_TIMEOUT;

    private WtaClient(List<String> command, Map<String, String> env, Path workingDir, String describedAs) {
        this.command = List.copyOf(command);
        this.env = Map.copyOf(env);
        this.workingDir = workingDir;
        this.describedAs = describedAs;
    }

    /** A client for this home, located from the real process environment. */
    public static WtaClient forStore(SkillStore store) throws WtaUnavailableException {
        return locate(WtaClient::processEnv, store.root(),
                Path.of(System.getProperty("user.dir")),
                new PackageManagerRuntime(store).availablePath("uv"));
    }

    /**
     * The testable form: every ambient input is a parameter.
     *
     * @param env     environment lookup ({@link #ENV_WTA}, {@link #ENV_INSTALL_DIR})
     * @param home    the skill-manager home wta runs for (its venv lives there)
     * @param userDir the working directory, for the source-checkout probe
     * @param uv      the uv executable to run a bundled project with, or null if none
     */
    public static WtaClient locate(Function<String, String> env, Path home, Path userDir, String uv)
            throws WtaUnavailableException {
        List<String> probes = new ArrayList<>();
        String explicit = blankToNull(env.apply(ENV_WTA));
        if (explicit != null) {
            Path p = Path.of(explicit);
            if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                return new WtaClient(List.of(p.toString()), Map.of(), home, ENV_WTA + "=" + p);
            }
            // An explicit pin that does not work is refused, never skipped: falling through to
            // another wta would run something other than what the caller named.
            throw new WtaUnavailableException(ENV_WTA + "=" + explicit + " is not an executable file");
        }
        probes.add(ENV_WTA + ": unset");

        List<Path> projects = new ArrayList<>();
        String install = blankToNull(env.apply(ENV_INSTALL_DIR));
        if (install != null) {
            projects.add(Path.of(install).resolve("wta"));
        } else {
            probes.add(ENV_INSTALL_DIR + ": unset");
        }
        if (userDir != null && Files.isRegularFile(userDir.resolve("SkillManager.java"))) {
            projects.add(userDir.resolve("wta"));
        } else if (userDir != null) {
            probes.add(userDir + ": not a skill-manager source checkout");
        }
        for (Path project : projects) {
            if (!Files.isRegularFile(project.resolve("pyproject.toml"))) {
                probes.add(project + ": no pyproject.toml");
                continue;
            }
            if (uv == null) {
                probes.add(project + ": found, but no uv (bundled under <home>/pm or on PATH) to run it");
                continue;
            }
            return bundled(project, home, uv);
        }
        throw new WtaUnavailableException("no wta for home " + home + " -- tried: " + String.join("; ", probes)
                + ". Run skill-manager from its launcher (it exports " + ENV_INSTALL_DIR + "), or set "
                + ENV_WTA + " to a wta executable.");
    }

    /** A client over a bundled wta uv project, its venv in {@code home}. */
    public static WtaClient bundled(Path project, Path home, String uv) {
        Path venv = venvFor(home);
        Map<String, String> e = new LinkedHashMap<>();
        e.put("UV_PROJECT_ENVIRONMENT", venv.toString());
        e.put("PYTHONDONTWRITEBYTECODE", "1");
        List<String> cmd = List.of(uv, "run", "--frozen", "--no-dev", "--quiet",
                "--project", project.toString(), "wta");
        return new WtaClient(cmd, e, home, "uv project " + project);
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

    /**
     * Run one wta command and decode it. Refused and error outcomes are RESULTS here, not
     * exceptions; only "wta could not be run" or "its answer cannot be read" throw.
     */
    public WtaResult run(List<String> args) throws IOException {
        List<String> argv = new ArrayList<>(command);
        argv.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(argv);
        if (workingDir != null && Files.isDirectory(workingDir)) pb.directory(workingDir.toFile());
        pb.environment().putAll(env);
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
                proc.destroyForcibly();
                throw new WtaProtocolException("wta " + String.join(" ", args) + " did not finish within " + timeout);
            }
            code = proc.exitValue();
        } catch (InterruptedException ie) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for wta", ie);
        }
        String stdout = out.join();
        String stderr = err.join();
        try {
            return WtaResult.decode(stdout, code);
        } catch (WtaProtocolException e) {
            String tail = stderr.isBlank() ? "" : " -- stderr: " + WtaResult.clip(stderr);
            throw new WtaProtocolException(e.getMessage() + " (" + describedAs + ", exit " + code + ")" + tail, e);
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
