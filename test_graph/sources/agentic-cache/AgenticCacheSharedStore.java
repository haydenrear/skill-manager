///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GOAL-worktree-home-costs-less clause (a), MRC-7 (#470): <b>with the project
 * layer saying {@code skill-script = "shared"}, the second worktree home's
 * skill-script environments are copies of a store entry, and no install script
 * runs for it</b>. Driven through the real CLI.
 *
 * <h2>What it does</h2>
 *
 * <p>The two measured worktree homes ({@code wt-a}, {@code wt-b}) are profile
 * {@code full} and are not touched: they are the baseline, reproduced by the
 * nodes before this one. This node stands up two more from the same project
 * home, {@code shared-a} and {@code shared-b}, each with a
 * {@code skill-project.toml} beside it whose {@code [cache]} table says
 * {@code skill-script = "shared"}, and brings each to the state a worktree home
 * is used in: {@code home clone}, {@code home policy live}, {@code sync
 * --skip-mcp}, {@code build --all --yes}.
 *
 * <p>The shared store is the run's own: {@code SKILL_MANAGER_SHARED_STORE}
 * names {@code <run root>/shared-store} for every command of this graph
 * ({@code AgenticCacheSupport.sm}), on the measuring volume, so a clone from
 * the store into a home can share blocks. The user's store is never opened.
 *
 * <h2>One thing done by hand: the legacy key is removed</h2>
 *
 * <p>{@code home clone} writes {@code lazy_artifacts} into every copy, and that
 * key is the home's own layer for {@code skill-script}; with it in place the
 * project layer below never decides (MRC-5-DF-01, MRC-8's to fix in the
 * cloner). So after {@code home policy live} this node rewrites the clone's
 * {@code home.policy.toml} to the policy line alone, as
 * {@code agentic.cache.description.layers} does, and asserts from
 * {@code cache describe --json} that the PROJECT layer is the one that decided
 * {@code shared}. When MRC-8 lands, the rewrite becomes a no-op and should be
 * deleted.
 *
 * <h2>What is asserted, and what is only recorded</h2>
 *
 * <p>Asserted, because each is the behaviour and not a cost: the first home ran
 * each environment's install script once; the second ran none; both hold every
 * declared artifact; the store holds one entry per environment, each referenced
 * by both homes; the second home's shim and tree name neither the first home
 * nor the store; its tools run; {@code cache store prune} removes nothing while
 * both homes stand; and the two profile-{@code full} homes wrote nothing to the
 * store.
 *
 * <p>The cost assertion — the second home's {@code cache/} bytes backed by no
 * block of the first home or the store are under 1% of what the two
 * environments weigh — is made only where the instrument node measured that a
 * JDK attribute-preserving copy shares blocks on this filesystem
 * ({@code instrument.controls.jdk_copy_shares_blocks}). Where it does not, a
 * materialization is a byte copy by design, the figure is recorded, and
 * {@code cost_assertion_applies} is false. Wall time and free-space deltas are
 * recorded and never judged.
 */
public class AgenticCacheSharedStore {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.shared.store")
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("agentic.cache.description.layers")
            .tags("agentic-cache", "shared-store")
            .timeout("900s");

    /** Of the two environments' payload: what "near zero" is read against. */
    static final long NEAR_ZERO_DIVISOR = 100;

    private static final List<String[]> ENVIRONMENTS = List.of(
            new String[] {AgenticCacheSupport.ENV_ONE, AgenticCacheSupport.ENV_ONE_TOOL},
            new String[] {AgenticCacheSupport.ENV_TWO, AgenticCacheSupport.ENV_TWO_TOOL});

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String refusal = AgenticCacheSupport.whyNotMeasurable(ctx);
            if (refusal != null) return NodeResult.fail(SPEC.id(), refusal);
            Path project = AgenticCacheSupport.storeOf(AgenticCacheSupport.projectWorkspace(ctx));
            Path sharedStore = AgenticCacheSupport.sharedStore(ctx);
            Path volume = AgenticCacheSupport.root(ctx);
            List<ProcessRecord> processes = new ArrayList<>();

            // Read before this node builds anything: the fixture and the two
            // profile-full worktree homes have all been built by now.
            boolean shape_profile_full_wrote_nothing_to_the_store =
                    AgenticCacheSupport.storeEntries(sharedStore).isEmpty();

            Map<String, Object> homes = new LinkedHashMap<>();
            Map<String, Path> stores = new LinkedHashMap<>();
            boolean setup_both_homes_were_cloned = true;
            boolean shape_the_project_layer_decided_shared = true;
            boolean shape_every_declared_artifact_is_on_disk_in_both_homes = true;
            for (String key : List.of("a", "b")) {
                Path ws = AgenticCacheSupport.workspace(
                        AgenticCacheSupport.root(ctx).resolve("shared-" + key));
                Path store = AgenticCacheSupport.storeOf(ws);
                stores.put(key, store);
                Files.writeString(ws.resolve("skill-project.toml"), """
                        [project]
                        name = "agentic-cache-shared-%s"
                        version = "0.1.0"

                        [cache]
                        skill-script = "shared"
                        """.formatted(key));

                List<AgenticCacheSupport.Step> steps = new ArrayList<>();
                steps.add(AgenticCacheSupport.step(ctx, "shared-" + key + "-home-clone",
                        AgenticCacheSupport.freeKib(volume), volume, project,
                        "home", "clone", "--from", project.toString(), "--to", store.toString()));
                steps.add(AgenticCacheSupport.step(ctx, "shared-" + key + "-home-policy-live",
                        last(steps).freeAfterKib(), volume, store,
                        "home", "policy", "live", "--home", store.toString()));
                // MRC-5-DF-01: see the class javadoc.
                Files.writeString(store.resolve("home.policy.toml"), "policy = \"live\"\n");

                ProcessRecord describe = AgenticCacheSupport.sm(ctx,
                        "shared-" + key + "-cache-describe", store,
                        "cache", "describe", "--home", store.toString(), "--json");
                processes.add(describe);
                Map<String, Object> row = classRow(AgenticCacheSupport.jsonOf(ctx, describe),
                        AgenticCacheSupport.CLASS_SKILL_SCRIPT);
                boolean projectDecided = "shared".equals(row.get("mode"))
                        && "project".equals(row.get("layer"));
                shape_the_project_layer_decided_shared &= projectDecided;

                steps.add(AgenticCacheSupport.step(ctx, "shared-" + key + "-sync-skip-mcp",
                        AgenticCacheSupport.freeKib(volume), volume, store,
                        "sync", "--skip-mcp", "--home", store.toString()));
                steps.add(AgenticCacheSupport.step(ctx, "shared-" + key + "-build-all",
                        last(steps).freeAfterKib(), volume, store,
                        "build", "--all", "--yes"));
                ProcessRecord verify = AgenticCacheSupport.sm(ctx,
                        "shared-" + key + "-home-verify", store,
                        "home", "verify", "--home", store.toString());
                processes.add(verify);

                long wallMs = 0;
                long dfDeltaKib = 0;
                List<Map<String, Object>> stepJson = new ArrayList<>();
                Map<String, Integer> exits = new LinkedHashMap<>();
                for (AgenticCacheSupport.Step s : steps) {
                    processes.add(s.record());
                    wallMs += s.wallMs();
                    dfDeltaKib += s.dfDeltaKib();
                    stepJson.add(s.json());
                    exits.put(s.name(), s.record().exitCode());
                }
                setup_both_homes_were_cloned &= exits.get("shared-" + key + "-home-clone") == 0
                        && Files.isDirectory(store.resolve("skills")
                                .resolve(AgenticCacheSupport.ENV_ONE));
                boolean built = AgenticCacheSupport.everyDeclaredArtifactIsBuilt(store);
                shape_every_declared_artifact_is_on_disk_in_both_homes &= built;

                Map<String, Object> home = new LinkedHashMap<>();
                home.put("home", store.toString());
                home.put("skill_script_mode", row.get("mode"));
                home.put("skill_script_decided_by", row.get("layer"));
                home.put("wall_ms", wallMs);
                home.put("df_delta_kib", dfDeltaKib);
                home.put("steps", stepJson);
                home.put("skill_script_installs_run", ArtifactDagSupport.skillScriptRuns(store));
                home.put("every_declared_artifact_built", built);
                home.put("home_verify_exit", verify.exitCode());
                home.put("materialized", Files.isRegularFile(
                        store.resolve("cache").resolve("shared-store.json")));
                homes.put(key, home);
            }
            Path first = stores.get("a");
            Path second = stores.get("b");
            int firstRuns = ArtifactDagSupport.skillScriptRuns(first);
            int secondRuns = ArtifactDagSupport.skillScriptRuns(second);
            boolean shape_the_first_home_ran_each_install_script_once =
                    firstRuns == ENVIRONMENTS.size();
            boolean shape_the_second_home_ran_no_install_script = secondRuns == 0
                    && Files.isRegularFile(second.resolve("cache").resolve("shared-store.json"));

            // ---- the store, as the CLI reports it ----------------------
            ProcessRecord list = AgenticCacheSupport.sm(ctx, "cache-store-list", second,
                    "cache", "store", "list", "--json");
            processes.add(list);
            Map<String, Object> listed = AgenticCacheSupport.jsonOf(ctx, list);
            List<Map<String, Object>> entries = listed.get("entries") instanceof List<?> raw
                    ? (List<Map<String, Object>>) raw : List.of();
            boolean everyEntryHeldByBoth = !entries.isEmpty();
            for (Map<String, Object> entry : entries) {
                List<String> holders = new ArrayList<>();
                if (entry.get("references") instanceof List<?> references) {
                    for (Object each : references) {
                        Map<?, ?> reference = (Map<?, ?>) each;
                        if (Boolean.TRUE.equals(reference.get("live"))) {
                            holders.add(String.valueOf(reference.get("home")));
                        }
                    }
                }
                everyEntryHeldByBoth &= holders.size() == 2
                        && holders.contains(first.toString())
                        && holders.contains(second.toString());
            }
            boolean shape_the_store_holds_one_entry_per_environment_held_by_both_homes =
                    sharedStore.toString().equals(listed.get("store"))
                            && entries.size() == ENVIRONMENTS.size() && everyEntryHeldByBoth;

            ProcessRecord prune = AgenticCacheSupport.sm(ctx, "cache-store-prune", second,
                    "cache", "store", "prune", "--json");
            processes.add(prune);
            Map<String, Object> pruned = AgenticCacheSupport.jsonOf(ctx, prune);
            boolean shape_prune_removes_nothing_while_both_homes_stand = prune.exitCode() == 0
                    && pruned.get("removed") instanceof List<?> removed && removed.isEmpty()
                    && AgenticCacheSupport.storeEntries(sharedStore).size() == ENVIRONMENTS.size();

            // ---- the second home's copy is its own ----------------------
            List<String> foreignMentions = new ArrayList<>();
            boolean toolsRan = true;
            for (String[] environment : ENVIRONMENTS) {
                String tool = environment[1];
                Path shim = second.resolve("bin/cli").resolve(tool);
                Path inTree = second.resolve("cache")
                        .resolve(ArtifactDagSupport.treeDirName(environment[0], tool))
                        .resolve("bin").resolve(tool);
                for (Path file : List.of(shim, inTree)) {
                    String text = Files.isRegularFile(file) ? Files.readString(file) : "";
                    if (text.isEmpty()) foreignMentions.add(file + " is absent or empty");
                    if (text.contains(first.toString())) foreignMentions.add(file + " names " + first);
                    if (text.contains(sharedStore.toString())) {
                        foreignMentions.add(file + " names " + sharedStore);
                    }
                    if (Files.isSymbolicLink(file)) foreignMentions.add(file + " is a link");
                }
                ProcessRecord ran = ArtifactDagSupport.exec(ctx, "shared-b-run-" + tool, second,
                        List.of(shim.toString()));
                processes.add(ran);
                toolsRan &= ran.exitCode() == 0
                        && ArtifactDagSupport.log(ctx, ran).contains(tool);
            }
            boolean shape_the_second_homes_copy_names_no_other_home_or_the_store =
                    foreignMentions.isEmpty();
            boolean shape_the_second_homes_tools_run = toolsRan;

            // ---- cost: what of the second home's cache/ is its own ------
            Map<String, Path> references = new LinkedHashMap<>();
            references.put("first_home", first);
            references.put("store", sharedStore);
            Map<String, Object> probe = AgenticCacheSupport.classProbe(references,
                    Map.of("cache", second.resolve("cache")));
            Map<String, Object> cache = (Map<String, Object>)
                    ((Map<String, Object>) probe.get("targets")).get("cache");
            Map<String, Object> sharedWith = (Map<String, Object>) cache.get("sharedWith");
            long measurable = AgenticCacheSupport.number(cache.get("measurableBytes"));
            long privateBytes = measurable - AgenticCacheSupport.number(cache.get("sharedWithAny"));
            long probeErrors = AgenticCacheSupport.number(cache.get("probeErrors"));
            long expected = ENVIRONMENTS.size() * AgenticCacheSupport.ENV_PAYLOAD_BYTES;

            Map<String, Object> instrument = AgenticCacheSupport.readFragment(ctx, "instrument");
            boolean copySharesBlocks = instrument != null
                    && instrument.get("controls") instanceof Map<?, ?> controls
                    && Boolean.TRUE.equals(controls.get("jdk_copy_shares_blocks"));
            boolean the_probe_answered_for_every_file = probeErrors == 0;
            boolean cost_the_second_homes_environments_are_whole = measurable >= expected;
            boolean cost_the_second_homes_skill_script_bytes_are_not_its_own = !copySharesBlocks
                    || privateBytes <= expected / NEAR_ZERO_DIVISOR;

            // What the same class cost the second profile-full home, for the
            // reading; null when that node's fragment is not there.
            Map<String, Object> fullBuild = AgenticCacheSupport.readFragment(ctx, "worktree-b-build");
            Object fullPrivate = fullBuild == null || !(fullBuild.get("census") instanceof Map<?, ?>)
                    ? null : (Object) AgenticCacheSupport.classField(
                    (Map<String, Object>) fullBuild.get("census"),
                    AgenticCacheSupport.CLASS_SKILL_SCRIPT, "private_bytes");
            boolean shape_profile_full_still_builds_each_environment_privately =
                    fullPrivate instanceof Long value && value >= expected;

            Map<String, Object> cost = new LinkedHashMap<>();
            cost.put("second_home_cache_measurable_bytes", measurable);
            cost.put("second_home_cache_shared_with_first_home_bytes",
                    AgenticCacheSupport.number(sharedWith.get("first_home")));
            cost.put("second_home_cache_shared_with_store_bytes",
                    AgenticCacheSupport.number(sharedWith.get("store")));
            cost.put("second_home_cache_private_bytes", privateBytes);
            cost.put("near_zero_bound_bytes", expected / NEAR_ZERO_DIVISOR);
            cost.put("cost_assertion_applies", copySharesBlocks);
            cost.put("profile_full_second_home_skill_script_private_bytes", fullPrivate);
            cost.put("probe_errors", probeErrors);

            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("store", sharedStore.toString());
            fragment.put("project_layer", "skill-project.toml [cache] skill-script = \"shared\"");
            fragment.put("legacy_key_removed_for_the_probe", true);
            fragment.put("homes", homes);
            fragment.put("entries", entries.size());
            fragment.put("first_home_installs_run", firstRuns);
            fragment.put("second_home_installs_run", secondRuns);
            fragment.put("cost", cost);
            fragment.put("profile_full_wrote_nothing_to_the_store",
                    shape_profile_full_wrote_nothing_to_the_store);
            fragment.put("second_home_foreign_mentions", foreignMentions);
            AgenticCacheSupport.writeFragment(ctx, "shared-store", fragment);

            Map<String, Boolean> assertions = new LinkedHashMap<>();
            assertions.put("setup_both_homes_were_cloned", setup_both_homes_were_cloned);
            assertions.put("shape_the_project_layer_decided_shared",
                    shape_the_project_layer_decided_shared);
            assertions.put("shape_the_first_home_ran_each_install_script_once",
                    shape_the_first_home_ran_each_install_script_once);
            assertions.put("shape_the_second_home_ran_no_install_script",
                    shape_the_second_home_ran_no_install_script);
            assertions.put("shape_every_declared_artifact_is_on_disk_in_both_homes",
                    shape_every_declared_artifact_is_on_disk_in_both_homes);
            assertions.put("shape_the_store_holds_one_entry_per_environment_held_by_both_homes",
                    shape_the_store_holds_one_entry_per_environment_held_by_both_homes);
            assertions.put("shape_prune_removes_nothing_while_both_homes_stand",
                    shape_prune_removes_nothing_while_both_homes_stand);
            assertions.put("shape_the_second_homes_copy_names_no_other_home_or_the_store",
                    shape_the_second_homes_copy_names_no_other_home_or_the_store);
            assertions.put("shape_the_second_homes_tools_run", shape_the_second_homes_tools_run);
            assertions.put("shape_profile_full_wrote_nothing_to_the_store",
                    shape_profile_full_wrote_nothing_to_the_store);
            assertions.put("shape_profile_full_still_builds_each_environment_privately",
                    shape_profile_full_still_builds_each_environment_privately);
            assertions.put("the_probe_answered_for_every_file", the_probe_answered_for_every_file);
            assertions.put("cost_the_second_homes_environments_are_whole",
                    cost_the_second_homes_environments_are_whole);
            assertions.put("cost_the_second_homes_skill_script_bytes_are_not_its_own",
                    cost_the_second_homes_skill_script_bytes_are_not_its_own);

            List<String> failed = new ArrayList<>();
            assertions.forEach((name, held) -> {
                if (!held) failed.add(name);
            });
            NodeResult result = failed.isEmpty()
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "not held: " + failed + "; installs first/second="
                            + firstRuns + "/" + secondRuns + " entries=" + entries.size()
                            + " cost=" + cost + " foreign=" + foreignMentions
                            + "; see fragments/shared-store.json");
            for (ProcessRecord process : processes) result = result.process(process);
            for (Map.Entry<String, Boolean> assertion : assertions.entrySet()) {
                result = result.assertion(assertion.getKey(), assertion.getValue());
            }
            return result
                    .metric("firstHomeInstallsRun", firstRuns)
                    .metric("secondHomeInstallsRun", secondRuns)
                    .metric("storeEntries", entries.size())
                    .metric("secondHomeCachePrivateBytes", privateBytes)
                    .metric("secondHomeCacheMeasurableBytes", measurable)
                    .metric("costAssertionApplies", copySharesBlocks ? 1 : 0)
                    .log("shared store: " + fragment);
        });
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
