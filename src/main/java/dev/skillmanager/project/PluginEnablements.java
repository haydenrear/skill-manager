package dev.skillmanager.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.skillmanager.agent.AgentHomes;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <b>Which copy of a plugin a session loads, and making that one copy.</b>
 * MRC-4 (#467, #460).
 *
 * <p>Every home registers its own marketplace ({@link PluginMarketplace#name()})
 * and enables its plugins in its own agent config. An agent session merges those
 * configs by scope, so a session in a project or worktree checkout sees the
 * root home's enablement (user scope) AND the checkout's (project scope): two
 * copies of one plugin, each with its own {@code hooks/hooks.json}.
 *
 * <h2>What the agents do with two copies (measured, not assumed)</h2>
 *
 * <table>
 *   <caption>Claude Code 2.1.337 and codex-cli 0.169.0, scratch config dirs</caption>
 *   <tr><th>question</th><th>Claude Code</th><th>Codex</th></tr>
 *   <tr><td>project scope</td><td>{@code <cwd>/.claude/settings.json} of the
 *       directory the session starts in; a subdirectory does not inherit it</td>
 *       <td>{@code .codex/config.toml} from the project root down to the cwd, in
 *       a trusted project</td></tr>
 *   <tr><td>a plugin enabled at both scopes</td><td>both copies load; hooks are
 *       registered ONCE per plugin name, from the user-scope copy ("Skipping
 *       duplicate hook registration ... already registered from another
 *       source"), so the root home's copy wins</td><td>both are enabled</td></tr>
 *   <tr><td>{@code "<plugin>@<marketplace>": false} / {@code enabled = false} at
 *       project scope</td><td>overrides user scope: {@code plugin list} reports
 *       the user-scope plugin {@code enabled: false} in that directory and only
 *       the project copy's hook fires</td><td>overrides user scope the same
 *       way</td></tr>
 * </table>
 *
 * <p>So the mechanism is the agents' own: {@link #reconcile} writes, into the
 * config of a project or worktree home, a disabling entry for each less specific
 * home's copy of a plugin this home enables. The operator's user-scope files are
 * read and never written.
 *
 * <h2>Three things, one of them read-only</h2>
 *
 * <ul>
 *   <li>{@link #reconcile} — prune enablements (and Codex hook trust state) that
 *       name this home's marketplace and a plugin it no longer lists; write the
 *       disabling entries; release the ones that are no longer needed.</li>
 *   <li>{@link #session} — every plugin copy and hook registration a session
 *       started in a directory would load, and every enablement that names a
 *       plugin its marketplace does not list. Reads only.</li>
 * </ul>
 */
public final class PluginEnablements {

    private PluginEnablements() {}

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The record of the disabling entries {@link #reconcile} wrote, beside the marketplace it wrote them for. */
    public static final String OVERRIDES_FILENAME = ".enablement-overrides.json";

    // ============================================================ reconcile

    /**
     * What one reconciliation did.
     *
     * @param pruned   {@code <agent>:<key>} of each removed stale enablement or hook state
     * @param disabled {@code <agent>:<key>} of each less specific copy switched off
     * @param released {@code <agent>:<key>} of each disabling entry removed again
     */
    public record Reconciled(List<String> pruned, List<String> disabled, List<String> released,
                             List<String> notes) {
        public boolean changed() {
            return !pruned.isEmpty() || !disabled.isEmpty() || !released.isEmpty();
        }
    }

    /**
     * Make this home's enablement of each plugin in {@code listed} the only one in
     * force for a session in its checkout, and remove enablements of plugins its
     * marketplace no longer lists.
     *
     * <p>The files are the ones the harness drivers write: the same
     * {@link AgentHomes} resolution {@link HarnessPluginCli} uses. Works with no
     * agent CLI on PATH; a driver that is available is asked first so the agent's
     * own install record and cache go too.
     *
     * <p>Writes nothing outside this home's own config: a disabling entry is
     * written only for a non-root home, and never into the operator's user-scope
     * file, where it would switch the root home's plugin off everywhere.
     */
    public static Reconciled reconcile(SkillStore store, List<String> listed,
                                       List<HarnessPluginCli.Driver> drivers) {
        PluginMarketplace mp = new PluginMarketplace(store);
        String identity = mp.name();
        Path claudeDir = AgentHomes.claude().configDir();
        Path codexConfig = HarnessPluginCli.Codex.codexConfigPath();
        Path userHome = AgentHomes.userHome();
        Path userClaudeSettings = MarketplaceRegistrations.claudeSettings(
                userHome.resolve(AgentHomes.CLAUDE_DIR_NAME));
        Path userCodexConfig = MarketplaceRegistrations.codexConfig(userHome.resolve(".codex"));

        List<String> pruned = new ArrayList<>();
        List<String> disabled = new ArrayList<>();
        List<String> released = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        // ---- 1. prune: this identity, a plugin the marketplace does not list
        for (MarketplaceRegistrations.Entry e
                : MarketplaceRegistrations.readWithDisabled(claudeDir, codexConfig.getParent())) {
            if (e.registration() || !e.marketplace().equals(identity)) continue;
            String plugin = e.key().substring(0, e.key().lastIndexOf('@'));
            if (listed.contains(plugin)) continue;
            String agent = e.agent().name().toLowerCase(java.util.Locale.ROOT);
            for (HarnessPluginCli.Driver d : drivers) {
                if (!d.agentId().equals(agent) || !d.available()) continue;
                try {
                    d.pruneStale(plugin, identity);
                } catch (IOException | RuntimeException cliFailed) {
                    notes.add(agent + ": could not uninstall " + e.key() + " — " + cliFailed.getMessage());
                }
            }
            try {
                // The CLI removes what it installed. An enablement of a plugin it
                // never installed (measured: `claude plugin uninstall` answers "not
                // found in installed plugins" and leaves the key) goes here.
                MarketplaceRegistrations.remove(e);
                pruned.add(agent + ":" + e.key());
            } catch (IOException io) {
                notes.add(agent + ": could not remove " + e.key() + " from " + e.file() + " — " + io.getMessage());
            }
        }
        for (String pluginKey : MarketplaceRegistrations.codexHookStatePlugins(codexConfig)) {
            int at = pluginKey.lastIndexOf('@');
            if (!pluginKey.substring(at + 1).equals(identity)) continue;
            if (listed.contains(pluginKey.substring(0, at))) continue;
            try {
                int cut = MarketplaceRegistrations.removeCodexHookState(codexConfig, pluginKey);
                if (cut > 0) pruned.add("codex:hooks.state." + pluginKey + " (" + cut + ")");
            } catch (IOException io) {
                notes.add("codex: could not remove hook state of " + pluginKey + " — " + io.getMessage());
            }
        }

        // ---- 2. one enablement in force
        if (identity.equals(PluginMarketplace.NAME)) {
            // The root home is the least specific tier: nothing is below it to
            // switch off, and its config is the operator's user scope.
            return new Reconciled(pruned, disabled, released, notes);
        }
        Overrides before = Overrides.read(mp.root());
        Set<String> lessSpecific = lessSpecificMarketplaces(store, identity);

        Path claudeSettings = MarketplaceRegistrations.claudeSettings(claudeDir);
        Set<String> claudeWanted = new LinkedHashSet<>();
        if (sameFile(claudeSettings, userClaudeSettings)) {
            notes.add("claude: this home's config is the user-scope " + userClaudeSettings
                    + " — no disabling entry written there");
            claudeWanted.addAll(before.claude());
        } else {
            claudeWanted.addAll(wanted(listed, identity, lessSpecific,
                    MarketplaceRegistrations.claudeEnabledPlugins(claudeSettings),
                    MarketplaceRegistrations.claudeEnabledPlugins(userClaudeSettings)));
            for (String key : claudeWanted) {
                try {
                    if (MarketplaceRegistrations.setClaudeEnabled(claudeSettings, key, false)) {
                        disabled.add("claude:" + key);
                    }
                } catch (IOException io) {
                    notes.add("claude: could not disable " + key + " in " + claudeSettings + " — " + io.getMessage());
                }
            }
            for (String key : before.claude()) {
                if (claudeWanted.contains(key)) continue;
                try {
                    if (MarketplaceRegistrations.removeClaudeDisabled(claudeSettings, key)) {
                        released.add("claude:" + key);
                    }
                } catch (IOException io) {
                    notes.add("claude: could not release " + key + " — " + io.getMessage());
                }
            }
        }

        Set<String> codexWanted = new LinkedHashSet<>();
        if (sameFile(codexConfig, userCodexConfig)) {
            notes.add("codex: this home's config is the user-scope " + userCodexConfig
                    + " — no disabling entry written there");
            codexWanted.addAll(before.codex());
        } else {
            codexWanted.addAll(wanted(listed, identity, lessSpecific,
                    MarketplaceRegistrations.codexPlugins(codexConfig),
                    MarketplaceRegistrations.codexPlugins(userCodexConfig)));
            for (String key : codexWanted) {
                try {
                    if (MarketplaceRegistrations.setCodexEnabled(codexConfig, key, false)) {
                        disabled.add("codex:" + key);
                    }
                } catch (IOException io) {
                    notes.add("codex: could not disable " + key + " in " + codexConfig + " — " + io.getMessage());
                }
            }
            for (String key : before.codex()) {
                if (codexWanted.contains(key)) continue;
                try {
                    if (MarketplaceRegistrations.removeCodexDisabled(codexConfig, key)) {
                        released.add("codex:" + key);
                    }
                } catch (IOException io) {
                    notes.add("codex: could not release " + key + " — " + io.getMessage());
                }
            }
        }

        Overrides after = new Overrides(List.copyOf(claudeWanted), List.copyOf(codexWanted));
        if (!after.equals(before)) {
            try {
                after.write(mp.root());
            } catch (IOException io) {
                // Evidence about what was written, never an input to writing it.
                notes.add("could not record disabling entries in " + OVERRIDES_FILENAME + " — " + io.getMessage());
            }
        }
        return new Reconciled(pruned, disabled, released, notes);
    }

    // ========================================================== misdirected

    /**
     * An agent whose config this process would write for {@code store} is the
     * operator's user scope, and the home is not the root home.
     *
     * @param agent    {@code claude} or {@code codex}
     * @param variable the environment variable that decided it
     * @param pointsAt the user-scope directory it names
     * @param own      this home's own directory for that agent
     */
    public record Misdirected(String agent, String variable, Path pointsAt, Path own) {

        /** One line for the operator: what was not done, why, and the command form that works. */
        public String message(Path storeRoot) {
            return agent + ": $" + variable + " is " + pointsAt + ", the user-scope directory, and "
                    + "this home (" + storeRoot + ") is not the root home. Enabling this home's "
                    + "plugin copies there would load them in every session beside the root "
                    + "home's, and nothing would remove them: not registered. This home's own "
                    + "directory is " + own + " — rerun with " + variable + "=" + own
                    + " (or with " + variable + " unset and " + SkillStore.HOME_ENV + "=" + storeRoot
                    + ")";
        }
    }

    /**
     * MRC-21 (#504), MAN-11: the agents whose registration must not be made.
     *
     * <p>MRC-4 keeps one copy of a plugin in force by writing a disabling entry
     * into the config of the more specific home. That needs the home to HAVE a
     * config of its own. A shell that exports {@code CLAUDE_CONFIG_DIR} or
     * {@code CODEX_HOME} for the operator's user scope hands every home that
     * one file: each {@code refresh-plugins} then enabled its own copy at user
     * scope, no disabling entry could be written there (correctly — it would
     * switch the root home's plugin off everywhere), and three homes left
     * three enabled copies that no later refresh removed or reported.
     *
     * <p>So the registration is refused for that agent, with the variable and
     * the directory that is this home's. Nothing is weakened: a home whose
     * agent directory is its own, and the root home, are untouched.
     */
    public static List<Misdirected> misdirected(SkillStore store) {
        if (new PluginMarketplace(store).name().equals(PluginMarketplace.NAME)) return List.of();
        Path userHome = AgentHomes.userHome();
        Path homeRoot = AgentHomes.homeRootFor(store.root());
        List<Misdirected> out = new ArrayList<>();
        Path userClaude = userHome.resolve(AgentHomes.CLAUDE_DIR_NAME);
        Path ownClaude = homeRoot.resolve(AgentHomes.CLAUDE_DIR_NAME);
        Path claudeDir = AgentHomes.claude().configDir();
        if (!sameFile(ownClaude, userClaude) && sameFile(claudeDir, userClaude)) {
            out.add(new Misdirected("claude",
                    AgentHomes.resolve(AgentHomes.CLAUDE_CONFIG_DIR) != null
                            ? AgentHomes.CLAUDE_CONFIG_DIR : AgentHomes.CLAUDE_HOME,
                    claudeDir, AgentHomes.resolve(AgentHomes.CLAUDE_CONFIG_DIR) != null
                            ? ownClaude : homeRoot));
        }
        Path userCodex = userHome.resolve(".codex");
        Path ownCodex = homeRoot.resolve(".codex");
        Path codexDir = HarnessPluginCli.Codex.codexConfigPath().getParent();
        if (!sameFile(ownCodex, userCodex) && sameFile(codexDir, userCodex)) {
            out.add(new Misdirected("codex", AgentHomes.CODEX_HOME, codexDir, ownCodex));
        }
        return out;
    }

    /** {@link #misdirected} for one agent id, or null. */
    public static Misdirected misdirected(SkillStore store, String agentId) {
        for (Misdirected m : misdirected(store)) if (m.agent().equals(agentId)) return m;
        return null;
    }

    /**
     * The keys to switch off: for each plugin this config ENABLES from
     * {@code identity}, its copy in every less specific marketplace, and every
     * other skill-manager marketplace the user scope enables it from. A plugin
     * this config does not enable keeps the less specific copy: switching that
     * off would leave the session with none.
     */
    private static Set<String> wanted(List<String> listed, String identity, Set<String> lessSpecific,
                                      Map<String, Boolean> own, Map<String, Boolean> userScope) {
        Set<String> out = new LinkedHashSet<>();
        for (String plugin : listed) {
            if (!Boolean.TRUE.equals(own.get(plugin + "@" + identity))) continue;
            for (String name : lessSpecific) out.add(plugin + "@" + name);
            for (Map.Entry<String, Boolean> e : userScope.entrySet()) {
                if (!e.getValue() || !e.getKey().startsWith(plugin + "@")) continue;
                String marketplace = e.getKey().substring(plugin.length() + 1);
                if (marketplace.equals(identity)) continue;
                if (MarketplaceRegistrations.skillManagerMarketplace(marketplace, null)) out.add(e.getKey());
            }
        }
        return out;
    }

    /**
     * The marketplaces of the homes less specific than this one: the root home's
     * ({@link PluginMarketplace#NAME}), and that of every home in a directory
     * enclosing this home's checkout (a worktree nested inside its project).
     */
    private static Set<String> lessSpecificMarketplaces(SkillStore store, String identity) {
        Set<String> out = new LinkedHashSet<>();
        out.add(PluginMarketplace.NAME);
        Path dir = AgentHomes.homeRootFor(store.root()).getParent();
        while (dir != null) {
            Path manifest = dir.resolve(AgentHomes.STORE_DIR_NAME).resolve("plugin-marketplace")
                    .resolve(".claude-plugin").resolve("marketplace.json");
            PluginMarketplace.manifestName(manifest).ifPresent(out::add);
            dir = dir.getParent();
        }
        out.remove(identity);
        return out;
    }

    private static boolean sameFile(Path a, Path b) {
        if (a == null || b == null) return false;
        return MarketplaceRegistrations.samePath(a.toString(), b);
    }

    /** The disabling entries this home wrote, so only those are ever released. */
    record Overrides(List<String> claude, List<String> codex) {

        static Overrides read(Path marketplaceRoot) {
            Path file = marketplaceRoot.resolve(OVERRIDES_FILENAME);
            if (!Files.isRegularFile(file)) return new Overrides(List.of(), List.of());
            try {
                JsonNode root = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
                return new Overrides(strings(root.path("claude")), strings(root.path("codex")));
            } catch (IOException | RuntimeException unreadable) {
                return new Overrides(List.of(), List.of());
            }
        }

        void write(Path marketplaceRoot) throws IOException {
            ObjectNode root = JSON.createObjectNode();
            ArrayNode c = root.putArray("claude");
            claude.forEach(c::add);
            ArrayNode x = root.putArray("codex");
            codex.forEach(x::add);
            Files.createDirectories(marketplaceRoot);
            Files.writeString(marketplaceRoot.resolve(OVERRIDES_FILENAME),
                    JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n",
                    StandardCharsets.UTF_8);
        }

        private static List<String> strings(JsonNode array) {
            List<String> out = new ArrayList<>();
            if (array.isArray()) for (JsonNode n : array) if (n.isTextual()) out.add(n.asText());
            return List.copyOf(out);
        }
    }

    // ============================================================== session

    /**
     * One plugin a session's merged config names.
     *
     * @param scope       the scope whose value decides: {@code user}, {@code project} or {@code local}
     * @param inForce     enabled, and its marketplace lists it
     * @param listed      whether its marketplace's manifest lists it (false when the marketplace is unresolvable)
     * @param pluginRoot  the directory the copy is read from, or null
     * @param home        the Skill Manager home that holds the copy, or null when it is not a home's
     */
    public record Copy(String agent, String id, String plugin, String marketplace, String scope,
                       boolean enabled, boolean inForce, boolean listed, String marketplaceRoot,
                       String pluginRoot, String home) {}

    /** One hook a session would register. {@code source} is a plugin id, or {@code settings:<scope>}. */
    public record Hook(String agent, String source, String scope, String event, String command,
                       String pluginRoot, String home, boolean skt) {}

    /** One entry that names a plugin its marketplace does not list. */
    public record Stale(String agent, String file, String key, String reason) {}

    /**
     * What a session started in {@code dir} would load.
     *
     * @param owningHome the nearest home at or above {@code dir}, else the root home
     * @param tier       {@code root}, {@code project} or {@code worktree}
     */
    public record Session(Path dir, Path owningHome, String tier, List<Copy> copies, List<Hook> hooks,
                          List<Stale> staleEnablements, List<Stale> staleHookStates, List<String> notes) {

        public long sktHooks(String agent, String event) {
            return hooks.stream().filter(h -> h.agent().equals(agent) && h.skt()
                    && h.event().equals(event)).count();
        }

        /**
         * MRC-21 (#504), MAN-11: each plugin a session loads more than one
         * copy of from skill-manager marketplaces at USER scope, as one line
         * naming the copies. One home's copy belongs at user scope (the root
         * home's); the report used to list the copies and say nothing.
         */
        public List<String> severalAtUserScope() {
            Map<String, List<String>> byPlugin = new LinkedHashMap<>();
            for (Copy c : copies) {
                if (!c.inForce() || !"user".equals(c.scope())) continue;
                if (!MarketplaceRegistrations.skillManagerMarketplace(c.marketplace(), null)) continue;
                byPlugin.computeIfAbsent(c.agent() + ": " + c.plugin(), k -> new ArrayList<>()).add(c.id());
            }
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : byPlugin.entrySet()) {
                if (e.getValue().size() < 2) continue;
                out.add(e.getKey() + " is enabled at user scope from " + e.getValue().size()
                        + " skill-manager marketplaces (" + String.join(", ", e.getValue())
                        + "): a session loads every one. Only the root home's ("
                        + e.getKey().substring(e.getKey().indexOf(": ") + 2) + "@" + PluginMarketplace.NAME
                        + ") belongs there; the others were enabled by a home run with the "
                        + "user-scope agent directory exported. Remove each from the user-scope "
                        + "config's enabled plugins.");
            }
            return out;
        }

        /** The report as JSON. The three metric names are stable: the session-hooks graph reads them. */
        public String toJson() {
            ObjectNode root = JSON.createObjectNode();
            root.put("dir", dir.toString());
            root.put("owningHome", owningHome == null ? null : owningHome.toString());
            root.put("tier", tier);
            ObjectNode metrics = root.putObject("metrics");
            ObjectNode start = metrics.putObject("session_start_skt_hook_registrations");
            start.put("claude", sktHooks("claude", "SessionStart"));
            start.put("codex", sktHooks("codex", "SessionStart"));
            ObjectNode post = metrics.putObject("post_tool_use_skt_hook_registrations");
            post.put("claude", sktHooks("claude", "PostToolUse"));
            post.put("codex", sktHooks("codex", "PostToolUse"));
            metrics.put("stale_enablements", staleEnablements.size());
            metrics.put("stale_hook_states", staleHookStates.size());
            metrics.put("plugin_copies_in_force", copies.stream().filter(Copy::inForce).count());
            metrics.put("plugins_with_several_user_scope_copies", severalAtUserScope().size());
            root.set("severalAtUserScope", JSON.valueToTree(severalAtUserScope()));
            root.set("copies", JSON.valueToTree(copies));
            root.set("hooks", JSON.valueToTree(hooks));
            root.set("staleEnablements", JSON.valueToTree(staleEnablements));
            root.set("staleHookStates", JSON.valueToTree(staleHookStates));
            root.set("notes", JSON.valueToTree(notes));
            try {
                return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Read what a session started in {@code dir} would load. Nothing is written
     * and no agent CLI is started.
     *
     * @param claudeUserDir the Claude user-scope config directory ({@code ~/.claude}, or what
     *                      {@code CLAUDE_CONFIG_DIR} names)
     * @param codexUserDir  the Codex user-scope directory ({@code ~/.codex}, or {@code CODEX_HOME})
     */
    public static Session session(Path dir, Path userHome, Path claudeUserDir, Path codexUserDir) {
        Path cwd = dir.toAbsolutePath().normalize();
        List<Copy> copies = new ArrayList<>();
        List<Hook> hooks = new ArrayList<>();
        List<Stale> stale = new ArrayList<>();
        List<Stale> staleHookStates = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        readClaude(cwd, claudeUserDir, copies, hooks, stale);
        readCodex(cwd, codexUserDir, copies, hooks, stale, staleHookStates, notes);
        notes.add("claude: project scope is " + cwd.resolve(".claude") + " only — Claude Code does not "
                + "apply a parent directory's .claude/settings.json to a session started below it");
        Path owning = owningHome(cwd, userHome);
        return new Session(cwd, owning, tierOf(owning, userHome), List.copyOf(copies), List.copyOf(hooks),
                List.copyOf(stale), List.copyOf(staleHookStates), List.copyOf(notes));
    }

    /** The nearest {@code .skill-manager} home at or above {@code dir}; else the root home. */
    public static Path owningHome(Path dir, Path userHome) {
        for (Path p = dir.toAbsolutePath().normalize(); p != null; p = p.getParent()) {
            Path home = p.resolve(AgentHomes.STORE_DIR_NAME);
            if (Files.isDirectory(home.resolve("installed"))
                    || Files.isRegularFile(home.resolve("home.runtime.json"))) {
                return home;
            }
        }
        Path root = userHome.resolve(AgentHomes.STORE_DIR_NAME);
        return Files.isDirectory(root) ? root : null;
    }

    private static String tierOf(Path home, Path userHome) {
        if (home == null) return "none";
        if (MarketplaceRegistrations.samePath(home.toString(), userHome.resolve(AgentHomes.STORE_DIR_NAME))) {
            return "root";
        }
        // A linked git worktree's .git is a file; a primary checkout's is a directory.
        return Files.isRegularFile(home.resolveSibling(".git")) ? "worktree" : "project";
    }

    // --------------------------------------------------------------- Claude

    private record Scoped(String scope, Path file) {}

    private record Value(boolean enabled, String scope, Path file) {}

    private static void readClaude(Path cwd, Path userDir, List<Copy> copies, List<Hook> hooks,
                                   List<Stale> stale) {
        List<Scoped> layers = new ArrayList<>();
        if (userDir != null) layers.add(new Scoped("user", MarketplaceRegistrations.claudeSettings(userDir)));
        layers.add(new Scoped("project", cwd.resolve(".claude").resolve("settings.json")));
        layers.add(new Scoped("local", cwd.resolve(".claude").resolve("settings.local.json")));
        layers = distinct(layers);

        Map<String, Value> merged = new LinkedHashMap<>();
        Map<String, String> marketplaces = new LinkedHashMap<>();
        if (userDir != null) {
            readObject(MarketplaceRegistrations.knownMarketplaces(userDir)).ifPresent(known ->
                    known.fields().forEachRemaining(f -> putPath(marketplaces, f.getKey(), f.getValue())));
        }
        for (Scoped layer : layers) {
            JsonNode root = readObject(layer.file()).orElse(null);
            if (root == null) continue;
            root.path("extraKnownMarketplaces").fields().forEachRemaining(f ->
                    putPath(marketplaces, f.getKey(), f.getValue()));
            MarketplaceRegistrations.claudeEnabledPlugins(layer.file()).forEach((key, enabled) ->
                    merged.put(key, new Value(enabled, layer.scope(), layer.file())));
            settingsHooks(root.path("hooks"), "claude", layer.scope(), hooks);
        }
        Map<String, String> installed = userDir == null ? Map.of() : claudeInstallPaths(userDir, cwd);
        merged.forEach((key, value) -> resolve("claude", key, value, marketplaces, installed,
                copies, hooks, stale));
    }

    private static void putPath(Map<String, String> into, String name, JsonNode registration) {
        JsonNode path = registration.path("source").path("path");
        if (path.isTextual()) into.put(name, path.asText());
        else if (registration.path("installLocation").isTextual()) {
            into.putIfAbsent(name, registration.path("installLocation").asText());
        }
    }

    /** {@code installed_plugins.json}: plugin id to the install path that applies in {@code cwd}. */
    private static Map<String, String> claudeInstallPaths(Path userDir, Path cwd) {
        Map<String, String> out = new LinkedHashMap<>();
        readObject(userDir.resolve("plugins").resolve("installed_plugins.json")).ifPresent(root ->
                root.path("plugins").fields().forEachRemaining(f -> {
                    for (JsonNode install : f.getValue()) {
                        String projectPath = install.path("projectPath").asText(null);
                        if (projectPath != null && !MarketplaceRegistrations.samePath(projectPath, cwd)) continue;
                        if (install.path("installPath").isTextual()) {
                            out.put(f.getKey(), install.path("installPath").asText());
                        }
                    }
                }));
        return out;
    }

    // ---------------------------------------------------------------- Codex

    private static void readCodex(Path cwd, Path userDir, List<Copy> copies, List<Hook> hooks,
                                  List<Stale> stale, List<Stale> staleHookStates, List<String> notes) {
        List<Scoped> layers = new ArrayList<>();
        if (userDir != null) layers.add(new Scoped("user", MarketplaceRegistrations.codexConfig(userDir)));
        // Project layers: every .codex/config.toml from the project root (the
        // nearest directory holding .git) down to the cwd; the closest wins.
        Path projectRoot = cwd;
        for (Path p = cwd; p != null; p = p.getParent()) {
            if (Files.exists(p.resolve(".git"))) {
                projectRoot = p;
                break;
            }
        }
        List<Path> chain = new ArrayList<>();
        for (Path p = cwd; p != null; p = p.getParent()) {
            chain.add(0, p);
            if (p.equals(projectRoot)) break;
        }
        for (Path p : chain) {
            layers.add(new Scoped("project", p.resolve(".codex").resolve("config.toml")));
        }
        layers = distinct(layers);
        if (layers.stream().anyMatch(l -> l.scope().equals("project") && Files.isRegularFile(l.file()))) {
            notes.add("codex: project-scope .codex/config.toml applies only in a project Codex trusts");
        }

        Map<String, Value> merged = new LinkedHashMap<>();
        Map<String, String> marketplaces = new LinkedHashMap<>();
        for (Scoped layer : layers) {
            MarketplaceRegistrations.codexMarketplaces(layer.file()).forEach((name, source) -> {
                if (source != null) marketplaces.put(name, source);
            });
            MarketplaceRegistrations.codexPlugins(layer.file()).forEach((key, enabled) ->
                    merged.put(key, new Value(enabled, layer.scope(), layer.file())));
        }
        Map<String, String> installed = new LinkedHashMap<>();
        if (userDir != null) {
            for (String key : merged.keySet()) {
                int at = key.lastIndexOf('@');
                Path cache = userDir.resolve("plugins").resolve("cache")
                        .resolve(key.substring(at + 1)).resolve(key.substring(0, at));
                newestChild(cache).ifPresent(p -> installed.put(key, p.toString()));
            }
        }
        merged.forEach((key, value) -> resolve("codex", key, value, marketplaces, installed,
                copies, hooks, stale));

        for (Scoped layer : layers) {
            for (String pluginKey : MarketplaceRegistrations.codexHookStatePlugins(layer.file())) {
                int at = pluginKey.lastIndexOf('@');
                String marketplace = pluginKey.substring(at + 1);
                String root = marketplaces.get(marketplace);
                // Judged only where the marketplace resolves: trust state for a
                // marketplace another checkout registers is that checkout's.
                if (root == null) continue;
                if (PluginMarketplace.manifestPluginNames(manifestOf(Path.of(root)))
                        .contains(pluginKey.substring(0, at))) {
                    continue;
                }
                staleHookStates.add(new Stale("codex", layer.file().toString(), "hooks.state." + pluginKey,
                        marketplace + " does not list " + pluginKey.substring(0, at)));
            }
        }
    }

    private static java.util.Optional<Path> newestChild(Path dir) {
        if (!Files.isDirectory(dir)) return java.util.Optional.empty();
        try (var s = Files.list(dir)) {
            return s.filter(Files::isDirectory).max(java.util.Comparator.comparing(Path::toString));
        } catch (IOException unreadable) {
            return java.util.Optional.empty();
        }
    }

    // --------------------------------------------------------------- shared

    private static void resolve(String agent, String key, Value value, Map<String, String> marketplaces,
                                Map<String, String> installed, List<Copy> copies, List<Hook> hooks,
                                List<Stale> stale) {
        int at = key.lastIndexOf('@');
        String plugin = key.substring(0, at);
        String marketplace = key.substring(at + 1);
        String source = marketplaces.get(marketplace);
        boolean ours = MarketplaceRegistrations.skillManagerMarketplace(marketplace, source);
        Path pluginRoot = null;
        String home = null;
        boolean listed;
        if (ours) {
            Path root = source == null ? null : Path.of(source);
            listed = root != null
                    && PluginMarketplace.manifestPluginNames(manifestOf(root)).contains(plugin);
            if (listed) pluginRoot = real(root.resolve("plugins").resolve(plugin));
            if (root != null && root.getParent() != null) home = root.getParent().toString();
            if (value.enabled() && !listed) {
                stale.add(new Stale(agent, value.file().toString(), key, root == null
                        ? "no registered marketplace is named " + marketplace
                        : marketplace + " at " + root + " does not list " + plugin));
            }
        } else {
            // Another publisher's marketplace: its catalog is not a directory this
            // can judge, so the copy is whatever the agent installed.
            String path = installed.get(key);
            listed = path != null;
            if (path != null) pluginRoot = real(Path.of(path));
        }
        boolean inForce = value.enabled() && listed;
        copies.add(new Copy(agent, key, plugin, marketplace, value.scope(), value.enabled(), inForce,
                listed, source, pluginRoot == null ? null : pluginRoot.toString(), home));
        if (!inForce || pluginRoot == null) return;
        JsonNode declared = readObject(pluginRoot.resolve("hooks").resolve("hooks.json"))
                .map(n -> n.path("hooks")).orElse(null);
        if (declared == null) return;
        String root = pluginRoot.toString();
        String owner = home;
        declared.fields().forEachRemaining(event -> {
            for (JsonNode matcher : event.getValue()) {
                for (JsonNode hook : matcher.path("hooks")) {
                    String command = hook.path("command").asText("");
                    hooks.add(new Hook(agent, key, value.scope(), event.getKey(), command, root, owner,
                            isSkt(command)));
                }
            }
        });
    }

    private static void settingsHooks(JsonNode declared, String agent, String scope, List<Hook> hooks) {
        if (!declared.isObject()) return;
        declared.fields().forEachRemaining(event -> {
            for (JsonNode matcher : event.getValue()) {
                for (JsonNode hook : matcher.path("hooks")) {
                    String command = hook.path("command").asText("");
                    hooks.add(new Hook(agent, "settings:" + scope, scope, event.getKey(), command,
                            null, null, isSkt(command)));
                }
            }
        });
    }

    /** The two hook scripts the tla-spec-dev plugin registers for skt. */
    private static boolean isSkt(String command) {
        return command.contains("skt-session-start") || command.contains("skt-post-tool");
    }

    private static Path manifestOf(Path marketplaceRoot) {
        return marketplaceRoot.resolve(".claude-plugin").resolve("marketplace.json");
    }

    private static Path real(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException notThere) {
            return p.toAbsolutePath().normalize();
        }
    }

    /**
     * One layer per file. A session started in the home directory has
     * {@code ~/.claude/settings.json} as both its user and its project file; it
     * is read once, as user scope.
     */
    private static List<Scoped> distinct(List<Scoped> layers) {
        List<Scoped> out = new ArrayList<>();
        for (Scoped layer : layers) {
            if (out.stream().noneMatch(seen ->
                    MarketplaceRegistrations.samePath(seen.file().toString(), layer.file()))) {
                out.add(layer);
            }
        }
        return out;
    }

    private static java.util.Optional<JsonNode> readObject(Path file) {
        if (file == null || !Files.isRegularFile(file)) return java.util.Optional.empty();
        try {
            JsonNode node = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
            return node != null && node.isObject() ? java.util.Optional.of(node) : java.util.Optional.empty();
        } catch (IOException | RuntimeException unreadable) {
            return java.util.Optional.empty();
        }
    }
}
