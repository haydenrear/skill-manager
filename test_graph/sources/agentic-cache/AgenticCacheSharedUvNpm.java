///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;
import com.hayden.testgraphsdk.sdk.Procs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GOAL-worktree-home-costs-less clause (a), MRC-9 (#472): <b>with the project
 * layer saying {@code uv-tools = "shared"} and {@code npm = "shared"}, the
 * second worktree home takes the uv tool environment and the npm package from
 * the store without an install, and both tools run</b>. Driven through the real
 * CLI, with the real {@code cowsay==6.1} and {@code semver@7.6.3} the fixture
 * declares.
 *
 * <h2>What it does</h2>
 *
 * <p>Two more worktree homes from the same project home, {@code uvnpm-a} and
 * {@code uvnpm-b}, each beside a {@code skill-project.toml} whose
 * {@code [cache]} table says {@code skill-script}, {@code uv-tools} and
 * {@code npm} are {@code shared}, each brought up as
 * {@code agentic.cache.shared.store} brings its homes up: {@code home clone},
 * {@code home policy live}, {@code sync --skip-mcp}, {@code build --all --yes}.
 * {@code skill-script} is shared too so that these homes take the two
 * environments {@code agentic.cache.shared.store} already built, and this node
 * adds only the uv and npm entries to the run's store.
 *
 * <h2>How "without an install" is read</h2>
 *
 * <p>From the store and the homes, not from what a command printed. The first
 * home leaves one {@code uv-tools} entry and one {@code npm} entry. After the
 * second home is built the store holds the same two entries with the same
 * {@code built_at}, and each is referenced, live, by both homes. A home that
 * installs privately releases its reference, so a live reference from the
 * second home to an entry the first home built is a tree that came from the
 * store. The command logs are read as well (a line naming {@code uv tool
 * install} or {@code npm install -g} in the second home's sync or build fails
 * the assertion), and {@code first_home_log_shows_installs} records whether
 * that reading can see an install at all on this run.
 *
 * <h2>What is asserted, and what is only recorded</h2>
 *
 * <p>Asserted: the project layer decided {@code shared} for both classes; the
 * first home built one entry per class; the second built none and holds a live
 * reference to each; the second home's trees name neither the first home nor
 * the store; {@code cowsay} and {@code semver} run from the second home; and
 * the second home's {@code cli-lock.toml} rows carry the install fingerprints
 * the project home's rows carry, which were written by a private install.
 *
 * <p>Recorded, never judged: per class, the second home's measurable bytes and
 * how many are backed by neither the first home nor the store, beside what the
 * same class cost the second profile-{@code full} home; wall time and
 * free-space deltas. Both trees are tens of kilobytes, most of it in files
 * under the 4,096 bytes the extent probe answers for, so no bound is asserted
 * on them.
 */
public class AgenticCacheSharedUvNpm {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.shared.uv.npm")
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("agentic.cache.shared.store")
            .tags("agentic-cache", "shared-store", "uv-tools", "npm")
            .timeout("900s");

    private static final List<String> CLASSES = List.of(
            AgenticCacheSupport.CLASS_UV_TOOLS, AgenticCacheSupport.CLASS_NPM);

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String refusal = AgenticCacheSupport.whyNotMeasurable(ctx);
            if (refusal != null) return NodeResult.fail(SPEC.id(), refusal);
            Path project = AgenticCacheSupport.storeOf(AgenticCacheSupport.projectWorkspace(ctx));
            Path sharedStore = AgenticCacheSupport.sharedStore(ctx);
            Path volume = AgenticCacheSupport.root(ctx);
            List<ProcessRecord> processes = new ArrayList<>();

            // Before this node builds anything: no home so far said uv-tools or
            // npm is shared, so the store holds no entry of either class.
            boolean shape_no_earlier_home_wrote_a_uv_or_npm_entry =
                    entriesOf(AgenticCacheSupport.storeEntries(sharedStore)).isEmpty();

            Map<String, Object> homes = new LinkedHashMap<>();
            Map<String, Path> stores = new LinkedHashMap<>();
            Map<String, Map<String, Map<String, Object>>> listedAfter = new LinkedHashMap<>();
            Map<String, String> buildLogs = new LinkedHashMap<>();
            boolean setup_both_homes_were_cloned = true;
            boolean shape_the_project_layer_decided_shared_for_both_classes = true;
            boolean shape_every_declared_artifact_is_on_disk_in_both_homes = true;
            for (String key : List.of("a", "b")) {
                Path ws = AgenticCacheSupport.workspace(
                        AgenticCacheSupport.root(ctx).resolve("uvnpm-" + key));
                Path store = AgenticCacheSupport.storeOf(ws);
                stores.put(key, store);
                Files.writeString(ws.resolve("skill-project.toml"), """
                        [project]
                        name = "agentic-cache-uvnpm-%s"
                        version = "0.1.0"

                        [cache]
                        skill-script = "shared"
                        uv-tools = "shared"
                        npm = "shared"
                        """.formatted(key));

                List<AgenticCacheSupport.Step> steps = new ArrayList<>();
                steps.add(AgenticCacheSupport.step(ctx, "uvnpm-" + key + "-home-clone",
                        AgenticCacheSupport.freeKib(volume), volume, project,
                        "home", "clone", "--from", project.toString(), "--to", store.toString()));
                steps.add(AgenticCacheSupport.step(ctx, "uvnpm-" + key + "-home-policy-live",
                        last(steps).freeAfterKib(), volume, store,
                        "home", "policy", "live", "--home", store.toString()));

                ProcessRecord describe = AgenticCacheSupport.sm(ctx,
                        "uvnpm-" + key + "-cache-describe", store,
                        "cache", "describe", "--home", store.toString(), "--json");
                processes.add(describe);
                Map<String, Object> described = AgenticCacheSupport.jsonOf(ctx, describe);
                Map<String, Object> modes = new LinkedHashMap<>();
                for (String cls : CLASSES) {
                    Map<String, Object> row = classRow(described, cls);
                    shape_the_project_layer_decided_shared_for_both_classes &=
                            "shared".equals(row.get("mode")) && "project".equals(row.get("layer"));
                    Map<String, Object> mode = new LinkedHashMap<>();
                    mode.put("mode", row.get("mode"));
                    mode.put("decided_by", row.get("layer"));
                    modes.put(cls, mode);
                }

                steps.add(AgenticCacheSupport.step(ctx, "uvnpm-" + key + "-sync-skip-mcp",
                        AgenticCacheSupport.freeKib(volume), volume, store,
                        "sync", "--skip-mcp", "--home", store.toString()));
                steps.add(AgenticCacheSupport.step(ctx, "uvnpm-" + key + "-build-all",
                        last(steps).freeAfterKib(), volume, store,
                        "build", "--all", "--yes"));
                ProcessRecord verify = AgenticCacheSupport.sm(ctx,
                        "uvnpm-" + key + "-home-verify", store,
                        "home", "verify", "--home", store.toString());
                processes.add(verify);

                long wallMs = 0;
                long dfDeltaKib = 0;
                List<Map<String, Object>> stepJson = new ArrayList<>();
                StringBuilder log = new StringBuilder();
                boolean cloned = false;
                for (AgenticCacheSupport.Step s : steps) {
                    processes.add(s.record());
                    wallMs += s.wallMs();
                    dfDeltaKib += s.dfDeltaKib();
                    stepJson.add(s.json());
                    if (s.name().endsWith("-home-clone")) cloned = s.record().exitCode() == 0;
                    if (s.name().endsWith("-sync-skip-mcp") || s.name().endsWith("-build-all")) {
                        log.append(ArtifactDagSupport.log(ctx, s.record())).append('\n');
                    }
                }
                buildLogs.put(key, log.toString());
                setup_both_homes_were_cloned &= cloned && Files.isDirectory(
                        store.resolve("skills").resolve(AgenticCacheSupport.UV_UNIT));
                boolean built = AgenticCacheSupport.everyDeclaredArtifactIsBuilt(store);
                shape_every_declared_artifact_is_on_disk_in_both_homes &= built;

                // The store as it stands once this home is built.
                ProcessRecord list = AgenticCacheSupport.sm(ctx, "uvnpm-" + key + "-store-list",
                        store, "cache", "store", "list", "--json");
                processes.add(list);
                listedAfter.put(key, entriesByKey(AgenticCacheSupport.jsonOf(ctx, list)));

                Map<String, Object> home = new LinkedHashMap<>();
                home.put("home", store.toString());
                home.put("classes", modes);
                home.put("wall_ms", wallMs);
                home.put("df_delta_kib", dfDeltaKib);
                home.put("steps", stepJson);
                home.put("every_declared_artifact_built", built);
                home.put("home_verify_exit", verify.exitCode());
                home.put("log_names_an_install", namesAnInstall(log.toString()));
                homes.put(key, home);
            }
            Path first = stores.get("a");
            Path second = stores.get("b");

            // ---- the store: one entry per class, built once, held by both --
            Map<String, Map<String, Object>> afterFirst = listedAfter.get("a");
            Map<String, Map<String, Object>> afterSecond = listedAfter.get("b");
            Map<String, Object> perClass = new LinkedHashMap<>();
            boolean shape_the_first_home_built_one_entry_per_class = true;
            boolean shape_the_second_home_built_no_entry = true;
            boolean secondHoldsEach = true;
            for (String cls : CLASSES) {
                List<String> builtByFirst = keysOf(afterFirst, cls);
                List<String> standing = keysOf(afterSecond, cls);
                boolean one = builtByFirst.size() == 1
                        && holders(afterFirst.get(builtByFirst.get(0))).contains(first.toString());
                shape_the_first_home_built_one_entry_per_class &= one;
                boolean same = standing.equals(builtByFirst);
                boolean held = false;
                if (one && same) {
                    String entry = builtByFirst.get(0);
                    same = String.valueOf(afterFirst.get(entry).get("built_at"))
                            .equals(String.valueOf(afterSecond.get(entry).get("built_at")));
                    List<String> holding = holders(afterSecond.get(entry));
                    held = holding.contains(first.toString()) && holding.contains(second.toString());
                }
                shape_the_second_home_built_no_entry &= same;
                secondHoldsEach &= held;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("entries_after_first_home", builtByFirst.size());
                row.put("entries_after_second_home", standing.size());
                row.put("second_home_holds_a_live_reference", held);
                perClass.put(cls, row);
            }
            boolean secondLogNamesAnInstall = namesAnInstall(buildLogs.get("b"));
            boolean shape_the_second_home_took_both_without_an_install =
                    secondHoldsEach && !secondLogNamesAnInstall
                            && Files.isRegularFile(second.resolve("cache").resolve("shared-store.json"));

            // ---- the second home's trees are its own ---------------------
            List<String> foreignMentions = new ArrayList<>();
            Path venv = second.resolve("venvs").resolve(AgenticCacheSupport.UV_DIST);
            Path prefix = second.resolve("npm").resolve(AgenticCacheSupport.NPM_UNIT);
            for (Path top : List.of(venv, prefix)) {
                if (Files.isSymbolicLink(top) || !Files.isDirectory(top)) {
                    foreignMentions.add(top + " is not a directory of the home's own");
                    continue;
                }
                foreignMentions.addAll(mentions(top, List.of(first, sharedStore)));
            }
            boolean shape_the_second_homes_trees_name_no_other_home_or_the_store =
                    foreignMentions.isEmpty();

            // ---- the cost probe, BEFORE any tool runs ------------------
            // MRC-17 (#496): this probe used to run after the uv tool had been
            // run below. Running it makes Python write .pyc files into the
            // environment, and the home it is compared with
            // (profile_full_second_home_private_bytes, from worktree-b-build)
            // is probed never having run Python: the shared reading carried
            // bytecode the private one did not and read higher for that
            // alone. Both are now read before any run of the tool.
            Map<String, Path> references = new LinkedHashMap<>();
            references.put("first_home", first);
            references.put("store", sharedStore);
            Map<String, Path> targets = new LinkedHashMap<>();
            targets.put(AgenticCacheSupport.CLASS_UV_TOOLS, second.resolve("venvs"));
            targets.put(AgenticCacheSupport.CLASS_NPM, second.resolve("npm"));
            Map<String, Object> probe = AgenticCacheSupport.classProbe(references, targets);

            // ---- both tools run from the second home ---------------------
            Path bin = second.resolve("bin/cli");
            ProcessRecord cowsay = run(ctx, "uvnpm-b-run-cowsay", second,
                    List.of(bin.resolve(AgenticCacheSupport.UV_DIST).toString(), "-t", "agentic"));
            ProcessRecord semver = run(ctx, "uvnpm-b-run-semver", second,
                    List.of(bin.resolve(AgenticCacheSupport.NPM_BIN).toString(), "1.2.3"));
            processes.add(cowsay);
            processes.add(semver);
            boolean shape_the_uv_tool_runs_from_the_second_home = cowsay.exitCode() == 0
                    && ArtifactDagSupport.log(ctx, cowsay).contains("agentic");
            boolean shape_the_npm_tool_runs_from_the_second_home = semver.exitCode() == 0
                    && ArtifactDagSupport.log(ctx, semver).contains("1.2.3");

            // ---- the lock reads as a private install's -------------------
            // The project home installed both privately; a materialized row
            // must carry the fingerprint that install recorded.
            Map<String, Object> lock = new LinkedHashMap<>();
            boolean shape_lock_rows_read_as_a_private_installs = true;
            for (String table : List.of("[\"pip\".\"" + AgenticCacheSupport.UV_DIST + "\"]",
                    "[\"npm\".\"" + AgenticCacheSupport.NPM_BIN + "\"]")) {
                String privately = lockValue(project, table, "install_fingerprint");
                String materialized = lockValue(second, table, "install_fingerprint");
                String kind = lockValue(second, table, "install_fingerprint_kind");
                boolean same = privately != null && privately.equals(materialized)
                        && "resolved".equals(kind);
                shape_lock_rows_read_as_a_private_installs &= same;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("project_home_install_fingerprint", privately);
                row.put("second_home_install_fingerprint", materialized);
                row.put("second_home_install_fingerprint_kind", kind);
                lock.put(table, row);
            }

            // ---- cost: recorded per class, never judged ------------------
            Map<String, Object> fullBuild = AgenticCacheSupport.readFragment(ctx, "worktree-b-build");
            Map<String, Object> cost = new LinkedHashMap<>();
            long probeErrors = 0;
            for (String cls : CLASSES) {
                Map<String, Object> target = (Map<String, Object>)
                        ((Map<String, Object>) probe.get("targets")).get(cls);
                Map<String, Object> sharedWith = (Map<String, Object>) target.get("sharedWith");
                long measurable = AgenticCacheSupport.number(target.get("measurableBytes"));
                probeErrors += AgenticCacheSupport.number(target.get("probeErrors"));
                Object fullPrivate = fullBuild == null
                        || !(fullBuild.get("census") instanceof Map<?, ?>)
                        ? null : (Object) AgenticCacheSupport.classField(
                        (Map<String, Object>) fullBuild.get("census"), cls, "private_bytes");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("second_home_measurable_bytes", measurable);
                row.put("second_home_shared_with_first_home_bytes",
                        AgenticCacheSupport.number(sharedWith.get("first_home")));
                row.put("second_home_shared_with_store_bytes",
                        AgenticCacheSupport.number(sharedWith.get("store")));
                row.put("second_home_private_bytes",
                        measurable - AgenticCacheSupport.number(target.get("sharedWithAny")));
                row.put("profile_full_second_home_private_bytes", fullPrivate);
                cost.put(cls, row);
            }
            boolean the_probe_answered_for_every_file = probeErrors == 0;

            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("store", sharedStore.toString());
            fragment.put("project_layer",
                    "skill-project.toml [cache] skill-script, uv-tools and npm = \"shared\"");
            fragment.put("homes", homes);
            fragment.put("classes", perClass);
            fragment.put("second_home_took_both_without_an_install",
                    shape_the_second_home_took_both_without_an_install);
            fragment.put("first_home_log_shows_installs", namesAnInstall(buildLogs.get("a")));
            fragment.put("second_home_log_names_an_install", secondLogNamesAnInstall);
            fragment.put("uv_tool_runs_from_second_home", shape_the_uv_tool_runs_from_the_second_home);
            fragment.put("npm_tool_runs_from_second_home", shape_the_npm_tool_runs_from_the_second_home);
            fragment.put("lock", lock);
            fragment.put("lock_rows_read_as_a_private_installs",
                    shape_lock_rows_read_as_a_private_installs);
            fragment.put("cost", cost);
            fragment.put("cost_probed_before_any_tool_run", true);
            fragment.put("probe_errors", probeErrors);
            fragment.put("second_home_foreign_mentions", foreignMentions);
            AgenticCacheSupport.writeFragment(ctx, "shared-uv-npm", fragment);

            Map<String, Boolean> assertions = new LinkedHashMap<>();
            assertions.put("setup_both_homes_were_cloned", setup_both_homes_were_cloned);
            assertions.put("shape_no_earlier_home_wrote_a_uv_or_npm_entry",
                    shape_no_earlier_home_wrote_a_uv_or_npm_entry);
            assertions.put("shape_the_project_layer_decided_shared_for_both_classes",
                    shape_the_project_layer_decided_shared_for_both_classes);
            assertions.put("shape_the_first_home_built_one_entry_per_class",
                    shape_the_first_home_built_one_entry_per_class);
            assertions.put("shape_the_second_home_built_no_entry",
                    shape_the_second_home_built_no_entry);
            assertions.put("shape_the_second_home_took_both_without_an_install",
                    shape_the_second_home_took_both_without_an_install);
            assertions.put("shape_every_declared_artifact_is_on_disk_in_both_homes",
                    shape_every_declared_artifact_is_on_disk_in_both_homes);
            assertions.put("shape_the_second_homes_trees_name_no_other_home_or_the_store",
                    shape_the_second_homes_trees_name_no_other_home_or_the_store);
            assertions.put("shape_the_uv_tool_runs_from_the_second_home",
                    shape_the_uv_tool_runs_from_the_second_home);
            assertions.put("shape_the_npm_tool_runs_from_the_second_home",
                    shape_the_npm_tool_runs_from_the_second_home);
            assertions.put("shape_lock_rows_read_as_a_private_installs",
                    shape_lock_rows_read_as_a_private_installs);
            assertions.put("the_probe_answered_for_every_file", the_probe_answered_for_every_file);

            List<String> failed = new ArrayList<>();
            assertions.forEach((name, held) -> {
                if (!held) failed.add(name);
            });
            NodeResult result = failed.isEmpty()
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "not held: " + failed + "; classes=" + perClass
                            + " lock=" + lock + " foreign=" + foreignMentions
                            + "; see fragments/shared-uv-npm.json");
            for (ProcessRecord process : processes) result = result.process(process);
            for (Map.Entry<String, Boolean> assertion : assertions.entrySet()) {
                result = result.assertion(assertion.getKey(), assertion.getValue());
            }
            for (String cls : CLASSES) {
                Map<String, Object> row = (Map<String, Object>) cost.get(cls);
                String name = cls.equals(AgenticCacheSupport.CLASS_UV_TOOLS) ? "UvTools" : "Npm";
                result = result.metric("secondHome" + name + "PrivateBytes",
                        AgenticCacheSupport.number(row.get("second_home_private_bytes")));
            }
            return result.log("shared uv and npm: " + fragment);
        });
    }

    /** The uv-tools and npm entries among {@code <class>/<fingerprint>} names. */
    private static List<String> entriesOf(List<String> all) {
        List<String> out = new ArrayList<>();
        for (String each : all) {
            for (String cls : CLASSES) {
                if (each.startsWith(cls + "/")) out.add(each);
            }
        }
        return out;
    }

    /** {@code cache store list --json}'s entries, by {@code <class>/<fingerprint>}. */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> entriesByKey(Map<String, Object> listed) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (listed.get("entries") instanceof List<?> entries) {
            for (Object each : entries) {
                Map<String, Object> entry = (Map<String, Object>) each;
                out.put(entry.get("class") + "/" + entry.get("fingerprint"), entry);
            }
        }
        return out;
    }

    private static List<String> keysOf(Map<String, Map<String, Object>> entries, String cls) {
        List<String> out = new ArrayList<>();
        for (String key : entries.keySet()) {
            if (key.startsWith(cls + "/")) out.add(key);
        }
        out.sort(null);
        return out;
    }

    /** The homes holding a live reference to a listed entry. */
    private static List<String> holders(Map<String, Object> entry) {
        List<String> out = new ArrayList<>();
        if (entry != null && entry.get("references") instanceof List<?> references) {
            for (Object each : references) {
                Map<?, ?> reference = (Map<?, ?>) each;
                if (Boolean.TRUE.equals(reference.get("live"))) {
                    out.add(String.valueOf(reference.get("home")));
                }
            }
        }
        return out;
    }

    /** Whether a command log shows the uv or npm installer being run. */
    private static boolean namesAnInstall(String log) {
        return log != null && (log.contains(" tool install ") || log.contains(" install -g "));
    }

    /**
     * Text files and links under {@code top} that spell one of {@code others}.
     * A file with a NUL byte is compiled and is not read: Python bytecode
     * records the path it was compiled at.
     */
    private static List<String> mentions(Path top, List<Path> others) throws IOException {
        List<String> out = new ArrayList<>();
        List<Path> all;
        try (var walk = Files.walk(top)) {
            all = walk.toList();
        }
        for (Path path : all) {
            if (Files.isSymbolicLink(path)) {
                String target = Files.readSymbolicLink(path).toString();
                for (Path other : others) {
                    if (target.startsWith(other.toString())) out.add(path + " links into " + other);
                }
                continue;
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
            byte[] content = Files.readAllBytes(path);
            boolean binary = false;
            for (byte b : content) {
                if (b == 0) {
                    binary = true;
                    break;
                }
            }
            if (binary) continue;
            String text = new String(content, StandardCharsets.ISO_8859_1);
            for (Path other : others) {
                if (text.contains(other.toString())) out.add(path + " names " + other);
            }
        }
        return out;
    }

    /**
     * Run a tool from a home's {@code bin/cli} with the home's bundled Node
     * first on PATH: an npm CLI starts with {@code #!/usr/bin/env node}.
     */
    private static ProcessRecord run(NodeContext ctx, String label, Path store,
                                     List<String> command) {
        ProcessBuilder pb = new ProcessBuilder(command);
        SmEnv.apply(pb, store.toString(), SmEnv.repoRoot().toString(),
                SmEnv.sandboxUnder(ArtifactDagSupport.workspaceOf(store)));
        Path node = store.resolve("pm/node/current/bin");
        String path = pb.environment().getOrDefault("PATH", "");
        pb.environment().put("PATH", node + java.io.File.pathSeparator + path);
        return Procs.run(ctx, label, pb);
    }

    /** The value of {@code key} in {@code table} of a home's {@code cli-lock.toml}, or null. */
    private static String lockValue(Path store, String table, String key) throws IOException {
        Path lock = store.resolve("cli-lock.toml");
        if (!Files.isRegularFile(lock)) return null;
        boolean inside = false;
        for (String line : Files.readAllLines(lock)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[")) {
                inside = trimmed.equals(table);
                continue;
            }
            if (inside && trimmed.startsWith(key + " = ")) {
                String value = trimmed.substring((key + " = ").length()).trim();
                return value.length() >= 2 && value.startsWith("\"")
                        ? value.substring(1, value.length() - 1) : value;
            }
        }
        return null;
    }

    /** The row of {@code cls} in a {@code cache describe --json} document; empty when absent. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> classRow(Map<String, Object> document, String cls) {
        if (document.get("classes") instanceof List<?> rows) {
            for (Object each : rows) {
                Map<String, Object> row = (Map<String, Object>) each;
                if (cls.equals(row.get("class"))) return row;
            }
        }
        return new LinkedHashMap<>();
    }

    private static AgenticCacheSupport.Step last(List<AgenticCacheSupport.Step> steps) {
        return steps.get(steps.size() - 1);
    }
}
