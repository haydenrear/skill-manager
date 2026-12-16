package dev.skillmanager.project;

import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Per-harness CLI driver for the
 * {@link dev.skillmanager.effects.SkillEffect.RefreshHarnessPlugins} effect.
 *
 * <p>Each harness ({@code claude}, {@code codex}) gets one
 * {@link Driver} that:
 * <ol>
 *   <li>Detects whether its CLI is on PATH ({@link Driver#available()}).</li>
 *   <li>Adds the skill-manager marketplace if not already added
 *       ({@link Driver#ensureMarketplaceAdded(Path)}).</li>
 *   <li>Refreshes the marketplace catalog
 *       ({@link Driver#refreshMarketplace()}).</li>
 *   <li>Uninstalls + reinstalls plugins so hooks/commands picked from a
 *       new bytes set ({@link Driver#reinstallPlugin(String)}); or
 *       cleanly uninstalls a plugin no longer in the catalog
 *       ({@link Driver#uninstallPlugin(String)}).</li>
 * </ol>
 *
 * <p>{@link Claude} fully drives the lifecycle. Codex's CLI exposes
 * {@code plugin add <name>@<marketplace>} for enabling plugins after
 * marketplace registration, so {@link Codex#reinstallPlugin} drives
 * that path. Codex uninstall still falls through as a no-op until the
 * CLI exposes a matching non-interactive removal verb.
 *
 * <p>Subprocess invocations route through a {@link Runner}, which
 * defaults to {@link #liveRunner()} (real {@link ProcessBuilder}). Tests
 * inject a fake to capture commands and script outputs without spawning
 * processes.
 */
public final class HarnessPluginCli {

    private HarnessPluginCli() {}

    /** Outcome of a single CLI subprocess run. */
    public record Result(int exitCode, String stdout, String stderr) {
        public boolean ok() { return exitCode == 0; }
    }

    /** Strategy for invoking subprocesses. */
    @FunctionalInterface
    public interface Runner {
        Result run(List<String> command, Map<String, String> envOverrides) throws IOException;
    }

    public static Runner liveRunner() {
        return (cmd, env) -> {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            if (env != null) pb.environment().putAll(env);
            Process p;
            try {
                p = pb.start();
            } catch (IOException io) {
                // Treat ENOENT (binary missing) as a non-zero exit so
                // callers don't have to wrap every invocation — the
                // available()-gate above is the primary defense, but a
                // race between probe and call could land us here.
                return new Result(127, "", io.getMessage() == null ? "" : io.getMessage());
            }
            String out = drain(p.getInputStream());
            String err = drain(p.getErrorStream());
            try {
                if (!p.waitFor(60, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return new Result(124, out, err + "\n[timeout]");
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
                return new Result(130, out, err + "\n[interrupted]");
            }
            return new Result(p.exitValue(), out, err);
        };
    }

    private static String drain(java.io.InputStream is) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    /** Per-harness CLI driver. */
    public interface Driver {
        /** Stable id matching the {@code Agent.id()} of the corresponding harness. */
        String agentId();

        /** Binary name probed on PATH. */
        String binary();

        /** Suggested install command surfaced when {@link #available} is false. */
        String installHint();

        /** Whether the binary is currently reachable on PATH. */
        boolean available();

        /**
         * Add the skill-manager marketplace at {@code marketplaceRoot} to
         * the harness's configured marketplaces if it isn't already.
         * Idempotent: a second call after success is a no-op or a
         * harness-side warning that callers ignore.
         */
        Result ensureMarketplaceAdded(Path marketplaceRoot, String marketplaceName) throws IOException;

        /**
         * Tell the harness to re-read the marketplace catalog. Run after
         * the on-disk {@code marketplace.json} changes.
         *
         * @param marketplaceRoot supplied so drivers backed by a CLI verb
         *     that only operates on git sources (Codex) can re-issue
         *     {@code marketplace add <root>} — which is idempotent for
         *     local paths and serves the same "harness, re-read your
         *     copy of this catalog" purpose.
         * @param marketplaceName the per-home identity from
         *     {@link PluginMarketplace#name()}; harness CLIs key
         *     marketplaces globally by name, so two homes must never
         *     present the same one.
         */
        Result refreshMarketplace(Path marketplaceRoot, String marketplaceName) throws IOException;

        /**
         * Uninstall + reinstall the plugin so newly-bundled hooks /
         * commands / agents pick up. The user explicitly asked for this
         * over update-in-place — local-path sources don't always rebuild
         * cleanly through {@code update}. Codex maps this to its
         * idempotent {@code plugin add <name>@<marketplace>} path.
         */
        Result reinstallPlugin(String pluginName, String marketplaceName) throws IOException;

        /**
         * Drop the plugin from the harness's installed set. Codex's
         * driver no-ops as above.
         */
        Result uninstallPlugin(String pluginName, String marketplaceName) throws IOException;

        /**
         * MRC-4 (#467, #460): drop a plugin the marketplace NO LONGER LISTS from
         * the harness — its install record and cache, where the CLI can. The
         * enablement entry itself is removed by {@link PluginEnablements#reconcile}
         * whatever this returns, so a failure here is not a failed prune.
         */
        default Result pruneStale(String pluginName, String marketplaceName) throws IOException {
            return uninstallPlugin(pluginName, marketplaceName);
        }
    }

    /** Drivers shipped with skill-manager (Claude + Codex). */
    public static List<Driver> defaultDrivers(Runner runner) {
        return List.of(new Claude(runner), new Codex(runner));
    }

    /**
     * Convenience: live drivers using the real runner.
     *
     * <p>Tests set {@code skill-manager.harness-cli.disabled=true}
     * (system property) to short-circuit every driver to the
     * "unavailable" branch — this prevents accidental
     * {@code claude}/{@code codex} subprocess invocations that would
     * mutate the developer's real harness config when the CLIs are
     * installed locally. The handler treats unavailable drivers as
     * "record HARNESS_CLI_UNAVAILABLE", which is the contract the
     * unit-test sandbox wants to exercise.
     *
     * <p>Tests that need a specific driver set (e.g. one available, one
     * missing — to assert the handler's mixed-availability behavior) can
     * call {@link #overrideDriversForTesting(List)} with the list to use,
     * and {@link #clearDriverOverrideForTesting()} when done. The
     * override takes precedence over the system property.
     */
    public static List<Driver> defaultDrivers() {
        List<Driver> override = TEST_OVERRIDE.get();
        if (override != null) return override;
        if (Boolean.getBoolean("skill-manager.harness-cli.disabled")) {
            return List.of(new ForcedMissing("claude", "brew install claude"),
                    new ForcedMissing("codex", "brew install codex"));
        }
        return defaultDrivers(liveRunner());
    }

    /**
     * Test hook: substitute the driver list returned by
     * {@link #defaultDrivers()}. Thread-local so concurrent test runs
     * don't bleed.
     */
    public static void overrideDriversForTesting(List<Driver> drivers) {
        TEST_OVERRIDE.set(drivers);
    }

    /** Test hook: drop the override set by {@link #overrideDriversForTesting}. */
    public static void clearDriverOverrideForTesting() {
        TEST_OVERRIDE.remove();
    }

    private static final ThreadLocal<List<Driver>> TEST_OVERRIDE = new ThreadLocal<>();

    /**
     * Driver that always reports unavailable + throws on any subprocess
     * verb. Used when the system property
     * {@code skill-manager.harness-cli.disabled=true} is set so unit
     * tests never spawn real harness CLIs even when the binaries are
     * on PATH.
     */
    private static final class ForcedMissing implements Driver {
        private final String agentId;
        private final String hint;
        ForcedMissing(String agentId, String hint) {
            this.agentId = agentId;
            this.hint = hint;
        }
        @Override public String agentId() { return agentId; }
        @Override public String binary() { return agentId; }
        @Override public String installHint() { return hint; }
        @Override public boolean available() { return false; }
        @Override public Result ensureMarketplaceAdded(Path root, String marketplaceName) throws IOException {
            throw new IOException(agentId + " disabled (test sandbox)");
        }
        @Override public Result refreshMarketplace(Path root, String marketplaceName) throws IOException {
            throw new IOException(agentId + " disabled (test sandbox)");
        }
        @Override public Result reinstallPlugin(String name, String marketplaceName) throws IOException {
            throw new IOException(agentId + " disabled (test sandbox)");
        }
        @Override public Result uninstallPlugin(String name, String marketplaceName) throws IOException {
            throw new IOException(agentId + " disabled (test sandbox)");
        }
    }

    /** Probe PATH for {@code bin} (no environment lookups beyond {@code PATH}). */
    public static boolean onPath(String bin) {
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) return false;
        for (String part : path.split(java.io.File.pathSeparator)) {
            if (part.isBlank()) continue;
            Path candidate = Path.of(part, bin);
            if (Files.isExecutable(candidate)) return true;
        }
        return false;
    }

    // ----------------------------------------------------------- Claude

    /**
     * Drives {@code claude plugin marketplace add}, {@code update},
     * {@code install}, and {@code uninstall} against the
     * {@code skill-manager} marketplace.
     *
     * <p>Subprocess env: forwards the parent {@code PATH}; sets
     * {@code CLAUDE_CONFIG_DIR=$CLAUDE_HOME/.claude} so installs land
     * inside the harness home the rest of skill-manager is writing to
     * (vital for test runs that override {@code CLAUDE_HOME}).
     */
    public static final class Claude implements Driver {

        private final Runner runner;

        public Claude(Runner runner) { this.runner = runner; }

        @Override public String agentId() { return "claude"; }
        @Override public String binary() { return "claude"; }
        @Override public String installHint() { return "brew install claude"; }
        @Override public boolean available() { return onPath(binary()); }

        /**
         * Is THIS marketplace registered under THIS identity at THIS path — and
         * if not, make it so. OHV-6 (#352).
         *
         * <p>It used to ask {@code list.stdout().contains(name)}. The root's
         * {@code skill-manager} is a substring of every {@code skill-manager-<hash>}
         * (and of any listed path containing one), so the root skipped its own
         * {@code add} whenever a per-home marketplace was listed (shape 2); and a
         * path registered under a stale name was never noticed (shape 1). Adding
         * does not heal shape 1 either: measured on Claude Code 2.1,
         * {@code marketplace add <path>} on a path registered as {@code skill-manager}
         * answers "already on disk" and keeps the old name. So:
         *
         * <ol>
         *   <li>{@code list --json}, matched by exact name AND path;</li>
         *   <li>a registration of this path under another name is removed (Claude
         *       drops that name's enabled plugins with it), as is this identity
         *       registered at another path;</li>
         *   <li>{@code add}, then {@code list --json} again: the result is judged
         *       by what Claude now registers, not by add's exit code;</li>
         *   <li>plugins that were enabled under the removed name are installed
         *       under the identity — {@code sync <plugin>} reinstalls only what it
         *       names, so without this they would silently drop out.</li>
         * </ol>
         *
         * <p>Every outcome names the identity and path it expected and what it found.
         */
        @Override
        public Result ensureMarketplaceAdded(Path marketplaceRoot, String marketplaceName)
                throws IOException {
            Result list = runner.run(
                    List.of(binary(), "plugin", "marketplace", "list", "--json"),
                    claudeEnv());
            List<Registered> found = list.ok() ? parseMarketplaceList(list.stdout()) : List.of();
            if (registeredAt(found, marketplaceName, marketplaceRoot)) {
                return new Result(0, "already registered: " + marketplaceName + " at "
                        + marketplaceRoot, "");
            }
            List<String> notes = new ArrayList<>();
            List<String[]> migrate = new ArrayList<>();
            for (Registered r : found) {
                boolean here = MarketplaceRegistrations.samePath(r.path(), marketplaceRoot);
                if (here == r.name().equals(marketplaceName)) continue;
                if (here) {
                    for (String plugin : pluginsFrom(r.name())) migrate.add(new String[]{plugin, r.name()});
                }
                Result rm = runner.run(
                        List.of(binary(), "plugin", "marketplace", "remove", r.name()), claudeEnv());
                notes.add("expected " + marketplaceName + " at " + marketplaceRoot + ", found "
                        + r.name() + " at " + r.path() + ": removed"
                        + (rm.ok() ? "" : " (remove rc=" + rm.exitCode() + ")"));
            }
            Result add = runner.run(
                    List.of(binary(), "plugin", "marketplace", "add",
                            marketplaceRoot.toString(), "--scope", "user"),
                    claudeEnv());
            if (!add.ok()) {
                return new Result(add.exitCode(), String.join("; ", notes),
                        (add.stderr().isBlank() ? add.stdout() : add.stderr()).strip()
                                + " (expected marketplace " + marketplaceName + " at " + marketplaceRoot + ")");
            }
            Result again = runner.run(
                    List.of(binary(), "plugin", "marketplace", "list", "--json"), claudeEnv());
            if (again.ok()) {
                List<Registered> after = parseMarketplaceList(again.stdout());
                if (!registeredAt(after, marketplaceName, marketplaceRoot)) {
                    return new Result(1, String.join("; ", notes),
                            "expected marketplace " + marketplaceName + " at " + marketplaceRoot
                                    + " after `claude plugin marketplace add`, found "
                                    + describe(after));
                }
            } else {
                notes.add("could not re-list to confirm (rc=" + again.exitCode() + ")");
            }
            for (String[] m : migrate) {
                Result r = runner.run(
                        List.of(binary(), "plugin", "install", m[0] + "@" + marketplaceName,
                                "--scope", "user"),
                        claudeEnv());
                notes.add("migrated " + m[0] + "@" + m[1] + " -> " + m[0] + "@" + marketplaceName
                        + (r.ok() ? "" : " FAILED: " + r.stderr().strip()));
            }
            return new Result(0, "registered " + marketplaceName + " at " + marketplaceRoot
                    + (notes.isEmpty() ? "" : " — " + String.join("; ", notes)), "");
        }

        /** Plugin names Claude has installed or enabled from {@code marketplace}. */
        private List<String> pluginsFrom(String marketplace) throws IOException {
            Result r = runner.run(List.of(binary(), "plugin", "list", "--json"), claudeEnv());
            List<String> out = new ArrayList<>();
            if (!r.ok()) return out;
            try {
                var tree = new com.fasterxml.jackson.databind.ObjectMapper().readTree(r.stdout());
                if (tree != null && tree.isArray()) {
                    for (var p : tree) {
                        String id = p.path("id").asText("");
                        int at = id.lastIndexOf('@');
                        if (at > 0 && id.substring(at + 1).equals(marketplace)) {
                            String name = id.substring(0, at);
                            if (!out.contains(name)) out.add(name);
                        }
                    }
                }
            } catch (IOException | RuntimeException unparseable) {
                // nothing to migrate that we can name
            }
            return out;
        }

        @Override
        public Result refreshMarketplace(Path marketplaceRoot, String marketplaceName)
                throws IOException {
            return runner.run(
                    List.of(binary(), "plugin", "marketplace", "update", marketplaceName),
                    claudeEnv());
        }

        @Override
        public Result reinstallPlugin(String pluginName, String marketplaceName) throws IOException {
            // Uninstall first so the harness drops cached hook /
            // command / agent state from the previous bytes; ignore
            // failure (the plugin may not be installed yet — that's
            // the install-from-fresh case). Then install.
            runner.run(
                    List.of(binary(), "plugin", "uninstall",
                            pluginName + "@" + marketplaceName),
                    claudeEnv());
            return runner.run(
                    List.of(binary(), "plugin", "install",
                            pluginName + "@" + marketplaceName,
                            "--scope", "user"),
                    claudeEnv());
        }

        @Override
        public Result uninstallPlugin(String pluginName, String marketplaceName) throws IOException {
            return runner.run(
                    List.of(binary(), "plugin", "uninstall",
                            pluginName + "@" + marketplaceName),
                    claudeEnv());
        }

        /**
         * {@code CLAUDE_CONFIG_DIR} is what the Claude CLI honors, so it
         * is the variable this driver passes down. The value comes from
         * {@link dev.skillmanager.agent.AgentHomes#claude()} — the same
         * single lookup {@link dev.skillmanager.agent.ClaudeAgent} uses
         * for the skill-symlink target — so the CLI's writes and
         * skill-manager's projections can never land in different
         * directories. Resolving it here independently is what previously
         * let those two diverge.
         */
        private static Map<String, String> claudeEnv() {
            return Map.of(dev.skillmanager.agent.AgentHomes.CLAUDE_CONFIG_DIR,
                    dev.skillmanager.agent.AgentHomes.claude().configDir().toString());
        }
    }

    // ----------------------------------------------------------- Codex

    /**
     * Codex's CLI exposes {@code plugin marketplace add} plus
     * {@code plugin add <name>@<marketplace>} non-interactively. This
     * driver therefore manages marketplace registration / refresh and
     * enables each installed plugin after the regenerated marketplace is
     * visible. Uninstall remains a no-op until Codex exposes a matching
     * non-interactive removal verb.
     *
     * <p>{@code CODEX_HOME} is honored by both skill-manager's
     * {@code CodexAgent} and the Codex CLI itself, so no extra env
     * plumbing is needed.
     */
    public static final class Codex implements Driver {

        private final Runner runner;
        private final Path configPathOverride;

        public Codex(Runner runner) { this(runner, null); }

        /**
         * Constructor used by tests to point at a fixture
         * {@code config.toml} instead of {@code $CODEX_HOME/config.toml}
         * — so per-driver behavior can be exercised without depending
         * on whatever's in the developer's real codex state.
         */
        public Codex(Runner runner, Path configPathOverride) {
            this.runner = runner;
            this.configPathOverride = configPathOverride;
        }

        @Override public String agentId() { return "codex"; }
        @Override public String binary() { return "codex"; }
        @Override public String installHint() { return "brew install codex"; }
        @Override public boolean available() { return onPath(binary()); }

        @Override
        public Result ensureMarketplaceAdded(Path marketplaceRoot, String marketplaceName)
                throws IOException {
            return ensureRegisteredAt(marketplaceRoot, marketplaceName);
        }

        @Override
        public Result refreshMarketplace(Path marketplaceRoot, String marketplaceName)
                throws IOException {
            // codex's `marketplace upgrade <name>` only works for
            // git-backed sources — local-path marketplaces error with
            // "not configured as a Git marketplace". Re-running
            // `marketplace add` is idempotent for the same source path
            // (codex prints "already added" and exits 0), but it errors
            // with "already added from a different source" if the path
            // changed (e.g. a moved home, or a stale registration left
            // behind by a prior install). We resolve both shapes via the
            // shared {@link #ensureRegisteredAt} path: same path → no-op,
            // mismatched path → remove + re-add (the name is per-home —
            // see PluginMarketplace#name() — so a mismatch is THIS home's
            // stale record, never another home's live one), absent → add.
            Result registered = ensureRegisteredAt(marketplaceRoot, marketplaceName);
            if (!registered.ok()) return registered;
            // MRC-59 (#573): Codex's copy of each plugin is only as new as the last `plugin add`.
            // Every agent sync comes through here, so a copy whose HEAD or symlinks no longer
            // match its source (a checkout moved outside a sync) is re-added and repaired.
            List<String> notes = new ArrayList<>();
            if (!registered.stdout().isBlank()) notes.add(registered.stdout().strip());
            Path plugins = marketplaceRoot.resolve("plugins");
            if (Files.isDirectory(plugins)) {
                try (var entries = Files.list(plugins)) {
                    for (Path source : entries.sorted().toList()) {
                        String plugin = source.getFileName().toString();
                        var copy = dev.skillmanager.agent.CodexPluginCopy.copyOf(codexHome(), marketplaceName, plugin);
                        if (copy.isEmpty()) continue;
                        var why = dev.skillmanager.agent.CodexPluginCopy.stale(source, copy.get());
                        if (why.isEmpty()) continue;
                        Result again = reinstallPlugin(plugin, marketplaceName);
                        notes.add("refreshed " + plugin + "@" + marketplaceName + " (" + why.get() + ")"
                                + (again.ok() ? "" : ": FAILED " + again.stderr().strip()));
                    }
                }
            }
            return new Result(0, String.join("; ", notes), registered.stderr());
        }

        private Path codexHome() {
            return (configPathOverride != null ? configPathOverride : codexConfigPath()).getParent();
        }

        /**
         * MRC-59 (#573): Codex copies the plugin's directory into its cache without its symlinks,
         * so {@code git status} in the copy (it holds the source's {@code .git}) lists each one
         * deleted. Recreate them so the copy matches its source; see
         * {@link dev.skillmanager.agent.CodexPluginCopy}.
         */
        private String keepCopyCurrent(String pluginName, String marketplaceName) {
            Optional<String> root = readMarketplaceSource(
                    configPathOverride != null ? configPathOverride : codexConfigPath(), marketplaceName);
            var copy = dev.skillmanager.agent.CodexPluginCopy.copyOf(codexHome(), marketplaceName, pluginName);
            if (root.isEmpty() || copy.isEmpty()) return "";
            try {
                var restored = dev.skillmanager.agent.CodexPluginCopy.keepSymlinks(
                        Path.of(root.get()).resolve("plugins").resolve(pluginName), copy.get());
                return restored.isEmpty() ? "" : "restored " + restored.size() + " symlink(s) in " + copy.get();
            } catch (IOException e) {
                return "could not restore the symlinks of " + copy.get() + ": " + e.getMessage();
            }
        }

        /**
         * Reconcile codex's recorded source for the {@code skill-manager}
         * marketplace with {@code marketplaceRoot}:
         *
         * <ul>
         *   <li>Already registered with the same source path → no-op.</li>
         *   <li>Registered with a different source path → run
         *       {@code marketplace remove skill-manager} (skill-manager
         *       owns the marketplace name; a different path here means
         *       a stale registration we should fix) followed by
         *       {@code add}. Both subprocess outcomes flow into the
         *       returned {@link Result}.</li>
         *   <li>Not registered → run {@code add}.</li>
         * </ul>
         */
        /**
         * OHV-6 (#352): also reconcile THIS PATH registered under another name.
         * Measured on codex-cli 0.154: {@code marketplace add <path>} on a path
         * registered as {@code skill-manager} ADDS a second table under the new
         * name, and {@code marketplace remove <old>} leaves
         * {@code [plugins."<p>@<old>"]} enabled — so the old name's plugins are
         * removed with {@code plugin remove} and re-added under the identity, and
         * the outcome is judged by re-reading the config, not by add's exit code.
         */
        private Result ensureRegisteredAt(Path marketplaceRoot, String marketplaceName)
                throws IOException {
            String desired = marketplaceRoot.toAbsolutePath().toString();
            Path config = configPathOverride != null ? configPathOverride : codexConfigPath();
            List<MarketplaceRegistrations.Entry> entries = MarketplaceRegistrations.readCodexFile(config);
            Optional<String> existing = readMarketplaceSource(config, marketplaceName);
            boolean identityHere = existing.isPresent() && sameSource(existing.get(), desired);
            List<String> notes = new ArrayList<>();
            List<String[]> migrate = new ArrayList<>();
            for (MarketplaceRegistrations.Entry e : entries) {
                if (e.section() != MarketplaceRegistrations.Section.CODEX_MARKETPLACES) continue;
                if (e.key().equals(marketplaceName) || e.source() == null || !sameSource(e.source(), desired)) {
                    continue;
                }
                for (MarketplaceRegistrations.Entry p : entries) {
                    if (p.section() != MarketplaceRegistrations.Section.CODEX_PLUGINS
                            || !p.marketplace().equals(e.key())) continue;
                    String plugin = p.key().substring(0, p.key().lastIndexOf('@'));
                    runner.run(List.of(binary(), "plugin", "remove", p.key()), codexEnv());
                    migrate.add(new String[]{plugin, e.key()});
                }
                Result rm = runner.run(
                        List.of(binary(), "plugin", "marketplace", "remove", e.key()), codexEnv());
                notes.add("expected " + marketplaceName + " at " + desired + ", found " + e.key()
                        + " at " + e.source() + ": removed" + (rm.ok() ? "" : " (remove rc=" + rm.exitCode() + ")"));
            }
            if (identityHere && migrate.isEmpty() && notes.isEmpty()) {
                return new Result(0, "already added at " + existing.get(), "");
            }
            Result added = new Result(0, "", "");
            if (!identityHere) {
                if (existing.isPresent()) {
                    // This identity at another path. With per-home names that is
                    // THIS home's own stale record (a moved store), never a
                    // sibling home's live registration. Remove; then re-add.
                    Result removed = runner.run(
                            List.of(binary(), "plugin", "marketplace", "remove", marketplaceName),
                            codexEnv());
                    notes.add("stale registration at " + existing.get() + " replaced with " + desired
                            + (removed.ok() ? "" : " (remove rc=" + removed.exitCode() + ")"));
                }
                added = runner.run(
                        List.of(binary(), "plugin", "marketplace", "add", desired), codexEnv());
                if (!added.ok()) {
                    return new Result(added.exitCode(), String.join("; ", notes),
                            (added.stderr().isBlank() ? added.stdout() : added.stderr()).strip()
                                    + " (expected marketplace " + marketplaceName + " at " + desired + ")");
                }
                Optional<String> now = readMarketplaceSource(config, marketplaceName);
                if (Files.isRegularFile(config) && (now.isEmpty() || !sameSource(now.get(), desired))) {
                    return new Result(1, String.join("; ", notes),
                            "expected marketplace " + marketplaceName + " at " + desired + " in " + config
                                    + " after `codex plugin marketplace add`, found "
                                    + now.map(s -> marketplaceName + " at " + s).orElse("no " + marketplaceName));
                }
            }
            for (String[] m : migrate) {
                Result r = runner.run(
                        List.of(binary(), "plugin", "add", m[0] + "@" + marketplaceName), codexEnv());
                notes.add("migrated " + m[0] + "@" + m[1] + " -> " + m[0] + "@" + marketplaceName
                        + (r.ok() || alreadyAdded(r) ? "" : " FAILED: " + r.stderr().strip()));
            }
            return new Result(added.exitCode(), String.join("; ", notes), added.stderr());
        }

        @Override
        public Result reinstallPlugin(String pluginName, String marketplaceName) throws IOException {
            Result added = runner.run(
                    List.of(binary(), "plugin", "add",
                            pluginName + "@" + marketplaceName),
                    codexEnv());
            if (added.ok() || alreadyAdded(added)) {
                String kept = keepCopyCurrent(pluginName, marketplaceName);
                return new Result(0, kept.isEmpty() ? added.stdout() : (added.stdout().strip() + "\n" + kept).strip(),
                        added.stderr());
            }
            return added;
        }

        @Override
        public Result uninstallPlugin(String pluginName, String marketplaceName) {
            return new Result(0, "[codex: uninstall via /plugins UI]", "");
        }

        /**
         * {@code codex plugin remove <plugin>@<marketplace>} removes the
         * {@code [plugins."..."]} table and the cached copy, and works for a plugin
         * the marketplace has stopped listing (measured on codex-cli 0.169.0) —
         * the cached copy is what Codex kept running in #460.
         */
        @Override
        public Result pruneStale(String pluginName, String marketplaceName) throws IOException {
            return runner.run(
                    List.of(binary(), "plugin", "remove", pluginName + "@" + marketplaceName),
                    codexEnv());
        }

        /**
         * Export {@code CODEX_HOME} explicitly so the codex CLI writes the
         * same {@code config.toml} that {@link #readMarketplaceSource}
         * reads. Passing no env (the previous behavior) let the CLI follow
         * whatever the inherited environment pointed at while our read
         * side resolved through {@link
         * dev.skillmanager.agent.AgentHomes#resolveOrDefault} — two
         * different answers whenever the launch contract redirected one
         * but not the other.
         */
        private Map<String, String> codexEnv() {
            Path configDir = (configPathOverride != null
                    ? configPathOverride
                    : codexConfigPath()).getParent();
            return Map.of(dev.skillmanager.agent.AgentHomes.CODEX_HOME, configDir.toString());
        }

        private static boolean alreadyAdded(Result result) {
            String combined = (result.stdout() + "\n" + result.stderr()).toLowerCase();
            return combined.contains("already") && combined.contains("add");
        }

        /**
         * Resolve {@code $CODEX_HOME/config.toml} (or, when the env var isn't
         * set, {@code .codex/config.toml} under the active home's root — see
         * {@link dev.skillmanager.agent.AgentHomes#agentHomeRoot}, which is
         * {@code ~} for the global home) — the file codex's CLI reads/writes
         * when managing marketplaces. Routed through {@link
         * dev.skillmanager.agent.AgentHomes} so a test-harness override
         * pins this to a sandbox dir instead of the real {@code ~/.codex}.
         *
         * <p>Public so {@code AgentHomesTest} can assert the override
         * plumbing without driving an entire subprocess scenario — the
         * resolution rule is the contract, not an internal detail.
         */
        public static Path codexConfigPath() {
            Path root = dev.skillmanager.agent.AgentHomes.resolveOrDefault(
                    dev.skillmanager.agent.AgentHomes.CODEX_HOME,
                    dev.skillmanager.agent.AgentHomes.agentHomeRoot().resolve(".codex"));
            return root.resolve("config.toml");
        }

        /**
         * Read the {@code [marketplaces.&lt;name&gt;].source} value out of
         * codex's {@code config.toml}, or {@link Optional#empty()} when
         * the file doesn't exist, isn't parseable, or doesn't list this
         * marketplace. Package-private so tests can supply a fixture
         * config without involving the CLI.
         */
        static Optional<String> readMarketplaceSource(Path configPath, String marketplaceName) {
            if (!Files.isRegularFile(configPath)) return Optional.empty();
            try {
                TomlParseResult parsed = Toml.parse(Files.readString(configPath));
                String key = "marketplaces." + marketplaceName + ".source";
                String value = parsed.getString(key);
                return Optional.ofNullable(value);
            } catch (IOException io) {
                return Optional.empty();
            }
        }

        /**
         * True if {@code a} and {@code b} resolve to the same on-disk
         * location. Handles symlink + relative-vs-absolute differences
         * codex's recorded path may have ({@code /private/tmp/...} vs
         * {@code /tmp/...} on macOS, etc.). Falls back to string equality
         * when either path doesn't exist (e.g. a stale registration
         * pointing at a deleted dir).
         */
        private static boolean sameSource(String a, String b) {
            if (a.equals(b)) return true;
            try {
                Path pa = Path.of(a).toAbsolutePath().normalize();
                Path pb = Path.of(b).toAbsolutePath().normalize();
                if (pa.equals(pb)) return true;
                if (Files.exists(pa) && Files.exists(pb)) {
                    return pa.toRealPath().equals(pb.toRealPath());
                }
                return false;
            } catch (IOException io) {
                return false;
            }
        }
    }

    /** One marketplace an agent CLI lists: its name and the directory it reads. */
    public record Registered(String name, String path) {}

    /**
     * {@code claude plugin marketplace list --json} ({@code [{name, source, path}]}),
     * or its text form when the output is not JSON ({@code ❯ <name>} followed by
     * {@code Source: Directory (<path>)}). Parsed into records so a check can ask
     * about a NAME and a PATH, never about a substring of the listing.
     */
    static List<Registered> parseMarketplaceList(String stdout) {
        List<Registered> out = new ArrayList<>();
        if (stdout == null) return out;
        try {
            var tree = new com.fasterxml.jackson.databind.ObjectMapper().readTree(stdout);
            if (tree != null && tree.isArray()) {
                for (var m : tree) {
                    String name = m.path("name").asText(null);
                    if (name == null) continue;
                    String path = m.path("path").isTextual() ? m.path("path").asText()
                            : m.path("installLocation").asText(null);
                    out.add(new Registered(name, path));
                }
                return out;
            }
        } catch (IOException | RuntimeException notJson) {
            // text form below
        }
        String name = null;
        for (String raw : stdout.split("\n")) {
            String line = raw.strip();
            if (line.startsWith("❯ ")) {
                if (name != null) out.add(new Registered(name, null));
                name = line.substring(2).strip();
            } else if (name != null && line.startsWith("Source:")) {
                int open = line.indexOf('(');
                int close = line.lastIndexOf(')');
                out.add(new Registered(name, open >= 0 && close > open ? line.substring(open + 1, close) : null));
                name = null;
            }
        }
        if (name != null) out.add(new Registered(name, null));
        return out;
    }

    static boolean registeredAt(List<Registered> found, String name, Path root) {
        return found.stream().anyMatch(r -> r.name().equals(name)
                && MarketplaceRegistrations.samePath(r.path(), root));
    }

    static String describe(List<Registered> found) {
        if (found.isEmpty()) return "no marketplace registered";
        List<String> parts = new ArrayList<>();
        for (Registered r : found) parts.add(r.name() + " at " + r.path());
        return String.join(", ", parts);
    }

    /**
     * The enablements in the files the drivers' CLIs write: the same directories
     * {@link Claude} and {@link Codex} point them at. Read from disk so that
     * reporting costs no agent CLI start (#442).
     */
    public static List<MarketplaceRegistrations.Entry> readEnablements() {
        return MarketplaceRegistrations.read(
                dev.skillmanager.agent.AgentHomes.claude().configDir(),
                Codex.codexConfigPath().getParent());
    }

    /**
     * #442: warn about each out-of-scope plugin an available agent has not
     * enabled from this marketplace. Such a plugin is listed in the catalog but
     * the agent does not load it, which is the normal state in a fresh
     * {@code home clone} whose agent config is new. A scoped sync does not
     * install it, because that would put back the per-plugin cost for exactly
     * that home.
     *
     * @return the {@code plugin (agent)} entries warned about
     */
    public static List<String> reportNotEnabled(List<Driver> drivers, List<String> outOfScope,
                                                String marketplaceName,
                                                List<MarketplaceRegistrations.Entry> entries) {
        List<String> absent = new ArrayList<>();
        for (Driver d : drivers) {
            for (String plugin : outOfScope) {
                String key = plugin + "@" + marketplaceName;
                boolean enabled = entries.stream().anyMatch(en -> !en.registration()
                        && en.agent().name().equalsIgnoreCase(d.agentId())
                        && en.key().equals(key));
                if (!enabled) absent.add(plugin + " (" + d.agentId() + ")");
            }
        }
        if (!absent.isEmpty()) {
            dev.skillmanager.util.Log.warn("agents: %d plugin install(s) are absent from this home's "
                            + "agents, and this sync did not install them: %s. "
                            + "`skill-manager sync <plugin>` installs one; `skill-manager sync` "
                            + "installs them all.",
                    absent.size(), String.join(", ", absent));
        }
        return List.copyOf(absent);
    }

    /**
     * Build the {@code HARNESS_CLI_UNAVAILABLE} message body listing
     * which harness CLIs the user is missing and how to install each.
     * Returns {@code null} when every driver has its CLI on PATH —
     * callers treat that as "clear the error".
     */
    public static String missingHint(List<Driver> drivers) {
        List<String> missing = new ArrayList<>();
        for (Driver d : drivers) if (!d.available()) missing.add(d.binary() + " (try: " + d.installHint() + ")");
        if (missing.isEmpty()) return null;
        return "missing harness CLI on PATH: " + String.join(", ", missing);
    }

}
