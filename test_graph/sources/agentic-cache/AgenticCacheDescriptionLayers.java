///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.JsonMapper;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GOAL-worktree-home-costs-less clause (b), MRC-5 (#468): <b>each layer of the
 * cache description decides a class's mode when it is the most specific one
 * set</b>, read from {@code cache describe --json} of the real CLI.
 *
 * <h2>What it does</h2>
 *
 * <p>It clones the fixture project home into a probe home of its own (the two
 * measured worktree homes are not touched), then sets one layer at a time from
 * least to most specific, each to a different mode, and after each asks the CLI
 * which layer decided {@link #PROBE_CLASS}:
 *
 * <pre>
 *   default   nothing set                                    -> private
 *   unit      [cache] in an installed unit's skill-manager.toml -> none
 *   monorepo  NOT EXERCISED: no command reads a mono-repo manifest until MRC-10
 *   project   [cache] in the skill-project.toml beside the home -> shared
 *   home      `cache set skill-script lazy`                  -> lazy
 *   creation  [cache.creation] in home.policy.toml           -> link
 * </pre>
 *
 * <p>Then the three things the description must not do: keep a creation-time
 * choice after {@code cache set} names the class, accept a mode the class
 * cannot honour, and move anything in the home.
 *
 * <h2>What the probe does by hand, and why</h2>
 *
 * <p>It writes {@code [cache.creation]} itself, so the creation layer is set
 * LAST, over a home layer that already names the class: a clone records the
 * table ({@code home clone --cache-profile}, MRC-8), and
 * {@code agentic.cache.clone.profile} reads it from one.
 *
 * <p>It no longer rewrites the clone's {@code home.policy.toml}. Until MRC-8
 * (#471, MRC-5-DF-01) {@code home clone} wrote {@code lazy_artifacts} into
 * every copy, and that key is the home's own layer for the provisioned classes,
 * so no layer below the home could be the most specific one set and the probe
 * removed the line first. A clone told nothing now writes no such line, so the
 * {@code default}, {@code unit} and {@code project} stages below are read from
 * the clone as the command left it. What the untouched clone resolves to is
 * recorded first, as {@code description.clone}.
 *
 * <p>The assertions are the target, not a recording: clause (b) says every
 * layer decides as declared. A layer that is not exercised is reported as such
 * and is not counted as deciding.
 */
public class AgenticCacheDescriptionLayers {

    static final String PROBE_CLASS = "skill-script";

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.description.layers")
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("agentic.cache.worktree.b.built")
            .tags("agentic-cache", "description")
            .timeout("300s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            Path project = AgenticCacheSupport.storeOf(AgenticCacheSupport.projectWorkspace(ctx));
            Path ws = AgenticCacheSupport.workspace(AgenticCacheSupport.root(ctx).resolve("layers"));
            Path store = AgenticCacheSupport.storeOf(ws);
            List<ProcessRecord> processes = new ArrayList<>();

            ProcessRecord clone = AgenticCacheSupport.sm(ctx, "home-clone", project,
                    "home", "clone", "--from", project.toString(), "--to", store.toString());
            processes.add(clone);
            boolean setup_the_probe_home_was_cloned =
                    clone.exitCode() == 0 && Files.isDirectory(store.resolve("skills"));

            // What a clone resolves to before this node changes anything.
            Map<String, Object> untouched = describe(ctx, "describe-clone", store, processes);
            Map<String, Object> cloneReading = new LinkedHashMap<>();
            cloneReading.put("lazy_artifacts_declared", at(untouched, "lazy_artifacts", "declared"));
            cloneReading.put("parent_home_recorded", untouched.get("parent_home") != null);
            cloneReading.put("classes", classes(untouched));

            Map<String, Object> layers = new LinkedHashMap<>();
            layers.put("default", stage(ctx, "default", "private", store, processes));

            Path unitManifest = store.resolve("skills").resolve(AgenticCacheSupport.ENV_ONE)
                    .resolve("skill-manager.toml");
            Files.writeString(unitManifest, "\n[cache]\n" + PROBE_CLASS + " = \"none\"\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            layers.put("unit", stage(ctx, "unit", "none", store, processes));

            Map<String, Object> monorepo = new LinkedHashMap<>();
            monorepo.put("exercised", false);
            monorepo.put("expected_mode", null);
            monorepo.put("mode", null);
            monorepo.put("decided_by", null);
            monorepo.put("decides", null);
            monorepo.put("not_exercised_because",
                    "no command reads a mono-repo manifest until MRC-10; the layer's "
                            + "precedence is pinned by CacheResolverTest");
            layers.put("monorepo", monorepo);

            Files.writeString(ws.resolve("skill-project.toml"), """
                    [project]
                    name = "agentic-cache-layers"
                    version = "0.1.0"

                    [cache]
                    %s = "shared"
                    """.formatted(PROBE_CLASS));
            layers.put("project", stage(ctx, "project", "shared", store, processes));

            // From here the home is only described and set, so this listing is
            // what "the description moved nothing" is read against.
            List<String> topBefore = listing(store);
            List<String> populatedBefore = AgenticCacheSupport.populated(store);

            ProcessRecord setHome = AgenticCacheSupport.sm(ctx, "cache-set-lazy", store,
                    "cache", "set", PROBE_CLASS, "lazy", "--home", store.toString());
            processes.add(setHome);
            layers.put("home", stage(ctx, "home", "lazy", store, processes));

            Files.writeString(store.resolve("home.policy.toml"),
                    "\n[cache.creation]\n" + PROBE_CLASS + " = \"link\"\n",
                    StandardOpenOption.APPEND);
            layers.put("creation", stage(ctx, "creation", "link", store, processes));

            ProcessRecord setAgain = AgenticCacheSupport.sm(ctx, "cache-set-private", store,
                    "cache", "set", PROBE_CLASS, "private", "--home", store.toString());
            processes.add(setAgain);
            Map<String, Object> afterSet = row(
                    describe(ctx, "describe-after-set", store, processes), PROBE_CLASS);
            boolean shape_cache_set_replaces_the_creation_choice = setAgain.exitCode() == 0
                    && "home".equals(afterSet.get("layer"))
                    && "private".equals(afterSet.get("mode"))
                    && at(afterSet, "declared", "creation") == null;

            ProcessRecord refused = AgenticCacheSupport.sm(ctx, "cache-set-units-link", store,
                    "cache", "set", "units", "link", "--home", store.toString());
            processes.add(refused);
            boolean shape_a_mode_the_class_cannot_honour_is_refused = refused.exitCode() != 0
                    && ArtifactDagSupport.log(ctx, refused).contains("refused");

            ProcessRecord full = AgenticCacheSupport.sm(ctx, "cache-profile-full", store,
                    "cache", "profile", "full", "--home", store.toString());
            processes.add(full);
            Map<String, Object> underFull = classes(
                    describe(ctx, "describe-full", store, processes));
            boolean shape_profile_full_is_every_class_private = full.exitCode() == 0
                    && !underFull.isEmpty();
            for (Object each : underFull.values()) {
                shape_profile_full_is_every_class_private &=
                        "private".equals(((Map<?, ?>) each).get("mode"));
            }

            boolean shape_changing_the_description_moved_nothing =
                    topBefore.equals(listing(store))
                            && populatedBefore.equals(AgenticCacheSupport.populated(store));

            int exercised = 0;
            int deciding = 0;
            List<String> notDeciding = new ArrayList<>();
            for (String layer : AgenticCacheSupport.DESCRIPTION_LAYERS) {
                Map<?, ?> reading = (Map<?, ?>) layers.get(layer);
                if (!Boolean.TRUE.equals(reading.get("exercised"))) continue;
                exercised++;
                if (Boolean.TRUE.equals(reading.get("decides"))) deciding++;
                else notDeciding.add(layer + "=" + reading.get("decided_by") + "/" + reading.get("mode"));
            }
            boolean shape_every_exercised_layer_decides = exercised > 0 && deciding == exercised;

            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("probe_class", PROBE_CLASS);
            fragment.put("probe_home", store.toString());
            // False since MRC-8: the clone writes no lazy_artifacts line, so
            // there is nothing for the probe to remove.
            fragment.put("legacy_key_removed_for_the_probe", false);
            fragment.put("clone", cloneReading);
            Map<String, Object> ordered = new LinkedHashMap<>();
            for (String layer : AgenticCacheSupport.DESCRIPTION_LAYERS) ordered.put(layer, layers.get(layer));
            fragment.put("layers", ordered);
            fragment.put("layers_exercised", exercised);
            fragment.put("layers_deciding", deciding);
            fragment.put("every_exercised_layer_decides", shape_every_exercised_layer_decides);
            fragment.put("cache_set_replaces_the_creation_choice",
                    shape_cache_set_replaces_the_creation_choice);
            fragment.put("unhonourable_mode_refused", shape_a_mode_the_class_cannot_honour_is_refused);
            fragment.put("profile_full_every_class_private", shape_profile_full_is_every_class_private);
            fragment.put("description_change_moved_nothing",
                    shape_changing_the_description_moved_nothing);
            AgenticCacheSupport.writeFragment(ctx, "description-layers", fragment);

            boolean pass = setup_the_probe_home_was_cloned
                    && shape_every_exercised_layer_decides
                    && shape_cache_set_replaces_the_creation_choice
                    && shape_a_mode_the_class_cannot_honour_is_refused
                    && shape_profile_full_is_every_class_private
                    && shape_changing_the_description_moved_nothing;
            NodeResult result = pass
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "layers not deciding: " + notDeciding
                            + "; see fragments/description-layers.json");
            for (ProcessRecord process : processes) result = result.process(process);
            return result
                    .assertion("setup_the_probe_home_was_cloned", setup_the_probe_home_was_cloned)
                    .assertion("shape_every_exercised_layer_decides",
                            shape_every_exercised_layer_decides)
                    .assertion("shape_cache_set_replaces_the_creation_choice",
                            shape_cache_set_replaces_the_creation_choice)
                    .assertion("shape_a_mode_the_class_cannot_honour_is_refused",
                            shape_a_mode_the_class_cannot_honour_is_refused)
                    .assertion("shape_profile_full_is_every_class_private",
                            shape_profile_full_is_every_class_private)
                    .assertion("shape_changing_the_description_moved_nothing",
                            shape_changing_the_description_moved_nothing)
                    .metric("layersExercised", exercised)
                    .metric("layersDeciding", deciding)
                    .log("layers: " + ordered);
        });
    }

    /**
     * One layer's reading: with everything less specific already set and this
     * layer just set to {@code expected}, which layer does the CLI say decided
     * the probe class, and to what.
     */
    private static Map<String, Object> stage(NodeContext ctx, String layer, String expected,
                                             Path store, List<ProcessRecord> processes)
            throws IOException {
        Map<String, Object> row = row(describe(ctx, "describe-" + layer, store, processes),
                PROBE_CLASS);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exercised", true);
        out.put("expected_mode", expected);
        out.put("mode", row.get("mode"));
        out.put("decided_by", row.get("layer"));
        out.put("decides", layer.equals(row.get("layer")) && expected.equals(row.get("mode")));
        return out;
    }

    /** {@code cache describe --json} for {@code store}; an empty map when it did not answer. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> describe(NodeContext ctx, String label, Path store,
                                                List<ProcessRecord> processes) throws IOException {
        ProcessRecord record = AgenticCacheSupport.sm(ctx, label, store,
                "cache", "describe", "--home", store.toString(), "--json");
        processes.add(record);
        String log = ArtifactDagSupport.log(ctx, record);
        // The log holds stderr too (the launcher's build line); the document is
        // the block from the first line that is `{` to the last that is `}`.
        int start = log.startsWith("{") ? 0 : log.indexOf("\n{");
        int end = log.lastIndexOf("\n}");
        if (record.exitCode() != 0 || start < 0 || end < start) return new LinkedHashMap<>();
        try {
            return JsonMapper.MAPPER.readValue(log.substring(start, end + 2), Map.class);
        } catch (IOException | RuntimeException unparseable) {
            return new LinkedHashMap<>();
        }
    }

    /** The row of {@code cls} in a describe document; empty when absent. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> document, String cls) {
        if (document.get("classes") instanceof List<?> rows) {
            for (Object each : rows) {
                Map<String, Object> row = (Map<String, Object>) each;
                if (cls.equals(row.get("class"))) return row;
            }
        }
        return new LinkedHashMap<>();
    }

    /** {@code class -> {mode, decided_by}} for every class of a describe document. */
    private static Map<String, Object> classes(Map<String, Object> document) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (document.get("classes") instanceof List<?> rows) {
            for (Object each : rows) {
                Map<?, ?> row = (Map<?, ?>) each;
                Map<String, Object> reading = new LinkedHashMap<>();
                reading.put("mode", row.get("mode"));
                reading.put("decided_by", row.get("layer"));
                out.put(String.valueOf(row.get("class")), reading);
            }
        }
        return out;
    }

    private static Object at(Map<String, Object> map, String first, String second) {
        return map.get(first) instanceof Map<?, ?> inner ? inner.get(second) : null;
    }

    /**
     * Each class directory, whether it is there, and what it holds. Only the
     * class trees: the claim is that no class's tree moved, and the home's own
     * records are not part of it.
     */
    private static List<String> listing(Path store) {
        List<String> out = new ArrayList<>();
        for (String top : List.of("cache", "venvs", "npm", "tools", "pm", "skills", "plugins",
                "docs", "harnesses", "repos")) {
            Path dir = store.resolve(top);
            out.add(top + (Files.isSymbolicLink(dir) ? "@link"
                    : Files.isDirectory(dir) ? "@directory" : "@absent"));
            for (String name : ArtifactDagSupport.names(dir)) out.add(top + "/" + name);
        }
        return out;
    }
}
