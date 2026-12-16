// Declared here as well as on every node that includes this file, because
// `sandbox.env.contract` walks each file's OWN //SOURCES closure: this class
// resolves the CLI (SmEnv.cli()), so it has to reach the helper on its own terms.
//SOURCES ../lib/SmEnv.java

import com.hayden.testgraphsdk.sdk.JsonMapper;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.ProcessRecord;
import com.hayden.testgraphsdk.sdk.Procs;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Shared machinery of the {@code session-hooks} graph (MRC-4, #467): the
 * instrument of GOAL-one-hook-per-session.
 *
 * <h2>The fixture</h2>
 *
 * <p>Three homes laid out from nothing under one scratch user home, each holding
 * the tla-spec-dev plugin's REAL hook scripts and skt source (copied from this
 * checkout's project home, where {@code project resolve} put them):
 *
 * <pre>
 *   &lt;scratch&gt;/user/                       HOME of the session
 *     .skill-manager/                       ROOT home       marketplace skill-manager
 *     .claude/ .codex/                      user scope
 *     work/proj/                            a git checkout
 *       .skill-manager/                     PROJECT home    marketplace skill-manager-&lt;hash&gt;
 *       .claude/ .codex/                    project scope
 *     work/proj-wt/                         a linked git worktree of proj
 *       .skill-manager/                     WORKTREE home   marketplace skill-manager-&lt;hash&gt;
 *       .claude/ .codex/
 * </pre>
 *
 * <p>The agent config files are written in the shape the agents' own CLIs write
 * them (measured on Claude Code 2.1.337 and codex-cli 0.169.0), in the state
 * the epic baseline found on a real machine: every home enables tla-spec-dev
 * from its own marketplace, and every home still enables {@code skt}, a plugin
 * no marketplace lists any more (#460). No agent CLI is started: the product
 * runs with {@code skill-manager.harness-cli.disabled}, so the graph reads the
 * same on a machine with neither CLI installed.
 *
 * <h2>Why the marketplace is laid out by hand</h2>
 *
 * <p>The only product command that generates a marketplace is the one under
 * test. Laying the manifest out here keeps the BEFORE reading (the control arm:
 * the instrument can see the defect) independent of the code that removes it.
 *
 * <h2>The three metrics</h2>
 *
 * <p>Stable names, read by MRC-15 (#478):
 * {@code session_start_skt_hook_registrations.<tier>.<agent>},
 * {@code stale_enablements.<tier>}, {@code hook_status_names_owning_home.<tier>}.
 */
final class SessionHooksKit {

    private SessionHooksKit() {}

    static final String PLUGIN = "tla-spec-dev";
    /** The plugin no marketplace lists any more; its enablements are the stale ones. */
    static final String STALE_PLUGIN = "skt";

    static final List<String> STORE_DIRS = List.of(
            "skills", "plugins", "docs", "harnesses", "projects",
            "bin", "bin/cli", "bin/mcp", "venvs", "npm", "cache", "installed");

    /** One tier: where a session starts, and the home that owns that directory. */
    record Tier(String name, Path dir, Path home) {}

    record Fixture(Path scratch, Path userHome, Path pluginSource, String python, List<Tier> tiers) {
        Tier tier(String name) {
            return tiers.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
        }
        Path userClaude() { return userHome.resolve(".claude"); }
        Path userCodex() { return userHome.resolve(".codex"); }
    }

    // --------------------------------------------------------------- build

    /** The tla-spec-dev plugin this checkout's project home holds: the scripts under test. */
    static Path pluginSource() throws IOException {
        Path plugin = SmEnv.repoRoot().resolve(".skill-manager/plugins").resolve(PLUGIN);
        if (!Files.isRegularFile(plugin.resolve("hooks/skt-session-start.sh"))
                || !Files.isRegularFile(plugin.resolve("skills/skt/src/skt/cli.py"))) {
            throw new IOException("no tla-spec-dev plugin at " + plugin + " — this graph runs the "
                    + "plugin's real hook scripts; resolve the project home first (CLAUDE.md, "
                    + "\"Before any of this: resolve the project home\")");
        }
        return plugin;
    }

    /** A python the skt source runs on (3.11+), the way the hook's own probe finds one. */
    static String python() throws IOException {
        List<String> names = List.of("python3.14", "python3.13", "python3.12", "python3.11", "python3");
        String path = System.getenv("PATH");
        for (String name : names) {
            for (String dir : (path == null ? "" : path).split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                Path candidate = Path.of(dir, name);
                if (!Files.isExecutable(candidate)) continue;
                try {
                    Process p = new ProcessBuilder(candidate.toString(), "-c",
                            "import sys; raise SystemExit(0 if sys.version_info >= (3, 11) else 1)")
                            .redirectErrorStream(true).start();
                    p.getInputStream().readAllBytes();
                    if (p.waitFor() == 0) return candidate.toString();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                } catch (IOException notRunnable) {
                    // next candidate
                }
            }
        }
        throw new IOException("no python >= 3.11 on PATH: the skt source the hook runs needs one");
    }

    static Fixture build(NodeContext ctx, String clause) throws IOException, InterruptedException {
        String envHome = ctx.get("env.prepared", "home").orElse(null);
        if (envHome == null) throw new IOException("missing env.prepared context");
        Path scratch = Path.of(envHome).resolve("session-hooks").resolve(clause).toAbsolutePath().normalize();
        deleteTree(scratch);
        Path source = pluginSource();
        String python = python();

        Path userHome = Files.createDirectories(scratch.resolve("user"));
        Path proj = Files.createDirectories(userHome.resolve("work/proj"));
        Path wt = userHome.resolve("work/proj-wt");
        git(proj, "init", "--quiet");
        Files.writeString(proj.resolve(".gitignore"), ".skill-manager\n.claude\n.codex\n");
        git(proj, "add", ".gitignore");
        git(proj, "-c", "user.email=session-hooks@skillmanager.local", "-c", "user.name=session-hooks",
                "commit", "--quiet", "-m", "fixture");
        git(proj, "worktree", "add", "--quiet", "-b", "session-hooks-ticket", wt.toString());
        Path elsewhere = Files.createDirectories(userHome.resolve("elsewhere"));

        List<Tier> tiers = List.of(
                new Tier("root", elsewhere, layOutHome(userHome, source, python)),
                new Tier("project", proj, layOutHome(proj, source, python)),
                new Tier("worktree", wt, layOutHome(wt, source, python)));

        // ROOT: the operator's user scope.
        Path rootStore = tiers.get(0).home();
        writeClaude(userHome, "skill-manager", rootStore);
        Files.createDirectories(userHome.resolve(".claude/plugins"));
        Files.writeString(userHome.resolve(".claude/plugins/known_marketplaces.json"), """
                {
                  "skill-manager": {
                    "source": {
                      "source": "directory",
                      "path": %1$s
                    },
                    "installLocation": %1$s,
                    "lastUpdated": "2026-12-07T00:00:00.000Z"
                  }
                }""".formatted(json(marketplaceRoot(rootStore))));
        Files.createDirectories(userHome.resolve(".codex"));
        Files.writeString(userHome.resolve(".codex/config.toml"), """
                model = "gpt-5"   # the operator's own setting

                [marketplaces.skill-manager]
                source_type = "local"
                source = %1$s

                [plugins."github@openai-curated"]
                enabled = true

                [plugins."%2$s@skill-manager"]
                enabled = true

                [plugins."%3$s@skill-manager"]
                enabled = true

                [projects.%4$s]
                trust_level = "trusted"

                [projects.%5$s]
                trust_level = "trusted"

                [hooks.state."%3$s@skill-manager:hooks/hooks.json:session_start:0:0"]
                trusted_hash = "sha256:801b1072593383d1643a327e9aafbd1a7f55111b9560036d2bf535eedbbecd92"
                enabled = false

                [hooks.state."%2$s@skill-manager:hooks/hooks.json:session_start:0:0"]
                trusted_hash = "sha256:801b1072593383d1643a327e9aafbd1a7f55111b9560036d2bf535eedbbecd92"
                """.formatted(json(marketplaceRoot(rootStore)), PLUGIN, STALE_PLUGIN,
                json(proj.toString()), json(wt.toString())));

        // PROJECT and WORKTREE: each checkout's own scope.
        for (Tier t : tiers.subList(1, 3)) {
            String id = identityOf(t.home());
            writeClaude(t.dir(), id, t.home());
            Files.createDirectories(t.dir().resolve(".codex"));
            Files.writeString(t.dir().resolve(".codex/config.toml"), """
                    [marketplaces.%1$s]
                    source_type = "local"
                    source = %2$s

                    [plugins."%3$s@%1$s"]
                    enabled = true

                    [plugins."%4$s@%1$s"]
                    enabled = true
                    """.formatted(id, json(marketplaceRoot(t.home())), PLUGIN, STALE_PLUGIN));
        }
        return new Fixture(scratch, userHome, source, python, tiers);
    }

    /** {@code <root>/.claude/settings.json} as {@code claude plugin marketplace add} + {@code install} leave it. */
    private static void writeClaude(Path root, String marketplace, Path store) throws IOException {
        Files.createDirectories(root.resolve(".claude"));
        Files.writeString(root.resolve(".claude/settings.json"), """
                {
                  "extraKnownMarketplaces": {
                    %1$s: {
                      "source": {
                        "source": "directory",
                        "path": %2$s
                      }
                    }
                  },
                  "enabledPlugins": {
                    %3$s: true,
                    %4$s: true
                  }
                }""".formatted(json(marketplace), json(marketplaceRoot(store)),
                json(STALE_PLUGIN + "@" + marketplace), json(PLUGIN + "@" + marketplace)));
    }

    /**
     * A home at {@code <root>/.skill-manager} holding the plugin (its real hooks
     * and skt source), a marketplace that lists it, and a {@code bin/cli/skt}
     * that runs THIS home's skt source and records that it was the one run.
     */
    private static Path layOutHome(Path root, Path source, String python) throws IOException {
        Path store = root.resolve(".skill-manager");
        for (String dir : STORE_DIRS) Files.createDirectories(store.resolve(dir));
        Path plugin = store.resolve("plugins").resolve(PLUGIN);
        Files.createDirectories(plugin.resolve(".claude-plugin"));
        Files.writeString(plugin.resolve(".claude-plugin/plugin.json"),
                "{ \"name\": \"" + PLUGIN + "\", \"version\": \"0.1.0\", \"description\": \"session-hooks fixture\" }\n");
        copyTree(source.resolve("hooks"), plugin.resolve("hooks"));
        copyTree(source.resolve("skills/skt/src"), plugin.resolve("skills/skt/src"));
        Files.writeString(store.resolve("installed").resolve(PLUGIN + ".json"), """
                {
                  "name" : "%s",
                  "version" : "0.1.0",
                  "kind" : "UNKNOWN",
                  "installSource" : "UNKNOWN",
                  "installedAt" : "2026-12-07T00:00:00Z",
                  "errors" : [ ],
                  "unitKind" : "PLUGIN"
                }
                """.formatted(PLUGIN));

        Path manifest = store.resolve("plugin-marketplace/.claude-plugin/marketplace.json");
        Files.createDirectories(manifest.getParent());
        Path links = Files.createDirectories(store.resolve("plugin-marketplace/plugins"));
        Files.createSymbolicLink(links.resolve(PLUGIN), Path.of("../../plugins").resolve(PLUGIN));
        Files.writeString(manifest, """
                {
                  "name" : %s,
                  "owner" : { "name" : "skill-manager" },
                  "plugins" : [ { "name" : "%s", "source" : "./plugins/%s" } ]
                }
                """.formatted(json(marketplaceName(store)), PLUGIN, PLUGIN));

        Path skt = store.resolve("bin/cli/skt");
        Files.writeString(skt, """
                #!/usr/bin/env bash
                # session-hooks fixture: THIS home's skt, and a trace of which home's ran.
                shim="${BASH_SOURCE[0]}"
                home="$(cd -- "${shim%%/*}/../.." && pwd -P)"
                [ -n "${SESSION_HOOKS_SKT_TRACE:-}" ] && printf '%%s\\n' "$home" >> "$SESSION_HOOKS_SKT_TRACE"
                exec "%s" "$home/plugins/%s/skills/skt/src/skt/cli.py" "$@"
                """.formatted(python, PLUGIN));
        skt.toFile().setExecutable(true);
        return store;
    }

    /** {@code skill-manager} for the store under the scratch user home, else the per-home identity. */
    static String marketplaceName(Path store) {
        Path parent = store.getParent();
        return parent != null && parent.getFileName().toString().equals("user")
                ? "skill-manager" : identityOf(store);
    }

    /**
     * The identity {@code PluginMarketplace.name()} derives for a non-root store,
     * spelled out here rather than read from the product: an independent oracle.
     */
    static String identityOf(Path store) {
        String canonical;
        try {
            canonical = store.toRealPath().toString();
        } catch (IOException notThere) {
            canonical = store.toAbsolutePath().normalize().toString();
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("skill-manager-");
            for (int i = 0; i < 4; i++) hex.append(String.format("%02x", digest[i]));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String marketplaceRoot(Path store) {
        return store.toAbsolutePath().normalize().resolve("plugin-marketplace").toString();
    }

    static String json(String s) {
        try {
            return JsonMapper.MAPPER.writeValueAsString(s);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------- the CLI

    record Run(ProcessRecord proc, int exit, String stdout, String stderr) {}

    /** One process, stdout and stderr kept apart, bounded by {@code seconds}. */
    static Run run(NodeContext ctx, String label, ProcessBuilder pb, String stdin, int seconds) {
        List<String> argv = new ArrayList<>(pb.command());
        Instant started = Instant.now();
        Path out;
        Path err;
        try {
            out = Procs.logFile(ctx, label + ".stdout");
            err = Procs.logFile(ctx, label + ".stderr");
        } catch (IOException e) {
            return new Run(new ProcessRecord(label, argv, started, Instant.now(), -1, null, null,
                    "could not allocate log files: " + e.getMessage()), -1, "", "");
        }
        pb.redirectOutput(out.toFile());
        pb.redirectError(err.toFile());
        try {
            Process p = pb.start();
            try (var in = p.getOutputStream()) {
                if (stdin != null) in.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Run(new ProcessRecord(label, argv, started, Instant.now(), -1, p.pid(),
                        Procs.relativeToReport(ctx, err), "timed out after " + seconds + "s"),
                        -1, read(out), read(err));
            }
            return new Run(new ProcessRecord(label, argv, started, Instant.now(), p.exitValue(), p.pid(),
                    Procs.relativeToReport(ctx, out), null), p.exitValue(), read(out), read(err));
        } catch (IOException e) {
            return new Run(new ProcessRecord(label, argv, started, Instant.now(), -1, null,
                    Procs.relativeToReport(ctx, err), "spawn failed: " + e.getMessage()), -1, "", "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Run(new ProcessRecord(label, argv, started, Instant.now(), -1, null,
                    Procs.relativeToReport(ctx, err), "interrupted"), -1, "", "");
        }
    }

    /**
     * This repository's skill-manager, sandboxed through {@link SmEnv}, with the
     * scratch user home as {@code HOME} and no agent CLI started.
     */
    private static Run sm(NodeContext ctx, String label, Fixture f, Path home, String... args) {
        List<String> argv = new ArrayList<>();
        argv.add(SmEnv.cli().toString());
        argv.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(argv).directory(SmEnv.repoRoot().toFile());
        SmEnv.apply(ctx, pb, home);
        SmEnv.alsoRedirectPosixHome(pb, f.userHome());
        // After the redirect, which sets this variable: the scratch user home and
        // no `claude`/`codex` process, whether or not either is installed here.
        pb.environment().merge("JAVA_TOOL_OPTIONS", "-Dskill-manager.harness-cli.disabled=true",
                (redirect, flag) -> redirect + " " + flag);
        return run(ctx, label, pb, null, 300);
    }

    /** {@code home refresh-plugins --home <tier home>}: the command under test. */
    static Run refresh(NodeContext ctx, Fixture f, Tier tier) {
        return sm(ctx, "refresh-" + tier.name(), f, tier.home(),
                "home", "refresh-plugins", "--home", tier.home().toString(), "--json");
    }

    /** The read-only report for a session started in {@code tier.dir()}; an empty object when unreadable. */
    static JsonNode report(NodeContext ctx, String label, Fixture f, Tier tier) {
        Run r = sm(ctx, label + "-" + tier.name(), f, tier.home(),
                "home", "refresh-plugins", "--report", "--json",
                "--dir", tier.dir().toString(),
                "--claude-config-dir", f.userClaude().toString(),
                "--codex-home", f.userCodex().toString());
        try {
            JsonNode tree = JsonMapper.MAPPER.readTree(r.stdout());
            return tree == null || !tree.isObject() ? JsonMapper.MAPPER.createObjectNode() : tree;
        } catch (IOException | RuntimeException notJson) {
            return JsonMapper.MAPPER.createObjectNode();
        }
    }

    /** Metric (a) for one agent in one report; -1 when the report did not carry it. */
    static int registrations(JsonNode report, String agent) {
        return report.path("metrics").path("session_start_skt_hook_registrations").path(agent).asInt(-1);
    }

    /** Metric (b) in one report; -1 when the report did not carry it. */
    static int stale(JsonNode report) {
        return report.path("metrics").path("stale_enablements").asInt(-1);
    }

    /** The plugin roots of the SessionStart skt hooks {@code agent} would load, in report order. */
    static List<Path> sessionStartRoots(JsonNode report, String agent) {
        List<Path> out = new ArrayList<>();
        for (JsonNode h : report.path("hooks")) {
            if (h.path("skt").asBoolean() && "SessionStart".equals(h.path("event").asText())
                    && agent.equals(h.path("agent").asText()) && h.path("pluginRoot").isTextual()) {
                out.add(Path.of(h.path("pluginRoot").asText()));
            }
        }
        return out;
    }

    // ------------------------------------------------------------ the hook

    /** What one run of {@code skt-session-start.sh} printed, and which homes' skt it ran. */
    record HookRun(Run run, List<String> sktHomes) {
        /** The home the status report names on its {@code home} line, or null. */
        String namedHome() {
            for (String line : run.stdout().split("\n")) {
                if (line.startsWith("home ")) {
                    String rest = line.substring(4).strip();
                    int end = rest.indexOf(" — ");
                    return end < 0 ? rest : rest.substring(0, end);
                }
            }
            return null;
        }
    }

    /**
     * Run {@code <pluginRoot>/hooks/skt-session-start.sh} the way an agent does at
     * session start: cwd is the session's directory, the hook input is JSON on
     * stdin, {@code SKILL_MANAGER_HOME} is NOT set, and {@code PATH} leads with
     * the ROOT home's {@code bin/cli} — where a real machine's {@code skt} is.
     */
    static HookRun sessionStart(NodeContext ctx, String label, Fixture f, Tier tier, Path pluginRoot,
                                String sessionId) throws IOException {
        Path trace = f.scratch().resolve("trace").resolve(label + ".skt-homes");
        Files.createDirectories(trace.getParent());
        Files.deleteIfExists(trace);
        Path tmp = Files.createDirectories(f.scratch().resolve("tmp"));
        ProcessBuilder pb = new ProcessBuilder("bash",
                pluginRoot.resolve("hooks/skt-session-start.sh").toString()).directory(tier.dir().toFile());
        Map<String, String> env = pb.environment();
        env.clear();
        SmEnv.alsoRedirectPosixHome(pb, f.userHome());
        env.put("PATH", f.tier("root").home().resolve("bin/cli") + ":"
                + Path.of(f.python()).getParent() + ":/usr/bin:/bin");
        env.put("SKT_PYTHON", f.python());
        env.put("CLAUDE_PLUGIN_ROOT", pluginRoot.toString());
        env.put("TMPDIR", tmp.toString());
        env.put("SESSION_HOOKS_SKT_TRACE", trace.toString());
        String input = "{\"session_id\":" + json(sessionId) + ",\"transcript_path\":"
                + json(tmp.resolve(sessionId + ".jsonl").toString()) + ",\"cwd\":" + json(tier.dir().toString())
                + ",\"hook_event_name\":\"SessionStart\",\"source\":\"startup\"}";
        Run run = run(ctx, label, pb, input, 90);
        List<String> homes = Files.isRegularFile(trace)
                ? Files.readAllLines(trace).stream().distinct().toList() : List.of();
        return new HookRun(run, homes);
    }

    static boolean samePath(String a, Path b) {
        if (a == null) return false;
        try {
            return Path.of(a).toRealPath().equals(b.toRealPath());
        } catch (IOException e) {
            return Path.of(a).toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    // ------------------------------------------------------------------ fs

    static String read(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    static JsonNode readJson(Path p) {
        try {
            JsonNode node = JsonMapper.MAPPER.readTree(read(p));
            return node == null ? JsonMapper.MAPPER.createObjectNode() : node;
        } catch (IOException | RuntimeException e) {
            return JsonMapper.MAPPER.createObjectNode();
        }
    }

    static String head(String s) {
        String t = s == null ? "" : s.strip();
        return t.length() > 400 ? t.substring(0, 400) + "…" : t;
    }

    private static void git(Path dir, String... args) throws IOException, InterruptedException {
        List<String> argv = new ArrayList<>();
        argv.add("git");
        argv.addAll(List.of(args));
        Process p = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        if (rc != 0) throw new IOException("git " + String.join(" ", args) + " (rc=" + rc + "): " + out);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (var walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                String rel = from.relativize(p).toString();
                if (rel.contains("__pycache__")) continue;
                Path dest = to.resolve(rel);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    /** One fixture, read before and after {@code home refresh-plugins} ran in every tier. */
    record Measured(Fixture fixture, Map<String, JsonNode> before, List<Run> refreshes,
                    Map<String, JsonNode> after) {
        boolean refreshed() {
            return refreshes.stream().allMatch(r -> r.exit() == 0);
        }
        boolean readable() {
            return before.values().stream().allMatch(r -> stale(r) >= 0)
                    && after.values().stream().allMatch(r -> stale(r) >= 0);
        }
    }

    /**
     * Build the fixture, read it (the control arm), run the command under test in
     * the root, project and worktree home, and read it again.
     */
    static Measured measure(NodeContext ctx, String clause) throws IOException, InterruptedException {
        Fixture f = build(ctx, clause);
        Map<String, JsonNode> before = reports(ctx, "before", f);
        List<Run> refreshes = new ArrayList<>();
        for (Tier t : f.tiers()) refreshes.add(refresh(ctx, f, t));
        return new Measured(f, before, refreshes, reports(ctx, "after", f));
    }

    /** Readings for the three tiers, in tier order. */
    static Map<String, JsonNode> reports(NodeContext ctx, String label, Fixture f) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (Tier t : f.tiers()) out.put(t.name(), report(ctx, label, f, t));
        return out;
    }
}
