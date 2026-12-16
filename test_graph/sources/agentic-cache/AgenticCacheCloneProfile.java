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
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * GOAL-worktree-home-costs-less, MRC-8 (#471): <b>a worktree home created under
 * a cache profile is shaped as the profile says</b>, read from the real CLI.
 *
 * <h2>Three homes, each cloned from the fixture project home</h2>
 *
 * <dl>
 *   <dt>{@code cheap}: {@code home clone --cache-profile cheap}, then the rest
 *       of the create steps</dt>
 *   <dd>Wall time and free-space delta of the whole create, as
 *       {@code agentic.cache.worktree.a.created} measures them for a full home.
 *       Every class tree the project home holds is a symbolic link to it; a
 *       class the project home does not hold is absent. Every declared artifact
 *       resolves with nothing built. A forced build, which is a write into a
 *       linked class, is refused naming the class and {@code cache set}, and
 *       leaves the project home's trees as they were. {@code home verify}
 *       accepts the links.</dd>
 *   <dt>{@code full}: {@code home clone --cache-profile full}</dt>
 *   <dd>The shape of the copy is the one the first measured worktree home had
 *       after its plain clone: the same class directories, no link.</dd>
 *   <dt>{@code project-decides}: a plain {@code home clone} beside a
 *       {@code skill-project.toml} with a {@code [cache]} table</dt>
 *   <dd>The clone writes no {@code lazy_artifacts} line, so the project layer
 *       decides (MRC-5-DF-01).</dd>
 * </dl>
 *
 * <h2>What is asserted and what is recorded</h2>
 *
 * <p>The shapes and the refusal are the target and are asserted. The cheap
 * home's wall time is recorded only: it is read on a host other graphs share.
 * Its free-space delta is asserted against one thing, the full home's delta in
 * this same run, and only on a volume of the run's own
 * ({@code AGENTIC_CACHE_VOLUME}): a home that links its caches and still costs
 * as much disk as one that builds them has not done what the profile is for.
 * On the host volume both deltas are recorded and
 * {@code takes_less_disk_than_full} is null.
 *
 * <p>The create steps are {@code AgenticCacheSupport.createWorktree}'s with two
 * differences, both {@code bootstrap-home.sh}'s since MRC-8: the clone carries
 * the profile, and the {@code sync} runs with
 * {@code SKILL_MANAGER_DEFER_CACHE_CLASSES} set to the classes
 * {@code cache describe} resolves to link, lazy or none.
 */
public class AgenticCacheCloneProfile {

    /** Home-relative class trees whose shape is read, in report order. */
    private static final List<String> CLASS_DIRS = List.of("venvs", "npm", "tools", "pm");

    private static final List<String> PROVISIONED =
            List.of("skill-script", "uv-tools", "npm", "tools", "pm");

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.clone.profile")
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("agentic.cache.description.layers")
            .tags("agentic-cache", "clone", "profile")
            .timeout("600s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String refusal = AgenticCacheSupport.whyNotMeasurable(ctx);
            if (refusal != null) return NodeResult.fail(SPEC.id(), refusal);
            Path project = AgenticCacheSupport.storeOf(AgenticCacheSupport.projectWorkspace(ctx));
            Path volume = AgenticCacheSupport.root(ctx);
            List<ProcessRecord> processes = new ArrayList<>();
            Map<String, Object> fragment = new LinkedHashMap<>();

            // ------------------------------------------------------- cheap
            Path cheapWs = AgenticCacheSupport.workspace(volume.resolve("profile-cheap"));
            Path cheap = AgenticCacheSupport.storeOf(cheapWs);
            Map<String, String> projectBefore = classTreeListing(project);

            Map<String, Object> idleBefore = AgenticCacheSupport.idle(volume, 4, 500);
            List<AgenticCacheSupport.Step> steps = new ArrayList<>();
            steps.add(AgenticCacheSupport.step(ctx, "cheap-home-clone",
                    AgenticCacheSupport.freeKib(volume), volume, project,
                    "home", "clone", "--from", project.toString(), "--to", cheap.toString(),
                    "--cache-profile", "cheap"));
            Map<String, String> shapeAfterClone = shape(cheap, project);
            Map<String, Object> described = describe(ctx, "cheap-describe", cheap, processes);
            String deferred = deferredClasses(described);
            steps.add(AgenticCacheSupport.step(ctx, "cheap-home-policy-live",
                    AgenticCacheSupport.freeKib(volume), volume, cheap,
                    "home", "policy", "live", "--home", cheap.toString()));
            steps.add(AgenticCacheSupport.step(ctx, "cheap-home-describe-write",
                    last(steps).freeAfterKib(), volume, cheap,
                    "home", "describe", "--home", cheap.toString(),
                    "--home-root", cheapWs.toString(), "--write"));
            steps.add(AgenticCacheSupport.step(ctx, "cheap-home-drift-record",
                    last(steps).freeAfterKib(), volume, cheap,
                    "home", "drift", "--home", cheap.toString(), "--record"));
            steps.add(AgenticCacheSupport.stepWith(ctx, "cheap-sync-skip-mcp",
                    last(steps).freeAfterKib(), volume, cheap,
                    Map.of("SKILL_MANAGER_DEFER_CACHE_CLASSES", deferred),
                    "sync", "--skip-mcp", "--home", cheap.toString()));
            steps.add(AgenticCacheSupport.step(ctx, "cheap-home-refresh-plugins",
                    last(steps).freeAfterKib(), volume, cheap,
                    "home", "refresh-plugins", "--home", cheap.toString()));
            steps.add(AgenticCacheSupport.step(ctx, "cheap-exec-print-env",
                    last(steps).freeAfterKib(), volume, cheap,
                    "exec", "--home", cheap.toString(), "--no-reconcile", "--ack-drift",
                    "--print-env"));

            long wallMs = 0;
            long dfDeltaKib = 0;
            List<Map<String, Object>> stepJson = new ArrayList<>();
            Map<String, Integer> exits = new LinkedHashMap<>();
            for (AgenticCacheSupport.Step s : steps) {
                wallMs += s.wallMs();
                dfDeltaKib += s.dfDeltaKib();
                stepJson.add(s.json());
                exits.put(s.name(), s.record().exitCode());
                processes.add(s.record());
            }
            Map<String, String> shapeAfterCreate = shape(cheap, project);
            boolean artifactsResolve = AgenticCacheSupport.everyDeclaredArtifactIsBuilt(cheap);

            // The shape, read against the project home: a tree it holds is a
            // link to that tree, a tree it does not hold is absent.
            List<String> wrongShape = new ArrayList<>();
            for (Map.Entry<String, String> expected : expectedCheapShape(project).entrySet()) {
                String got = shapeAfterCreate.get(expected.getKey());
                if (!expected.getValue().equals(got)) {
                    wrongShape.add(expected.getKey() + ": expected " + expected.getValue()
                            + ", got " + got);
                }
            }
            boolean shape_every_class_the_project_holds_is_a_link_to_it =
                    exits.get("cheap-home-clone") == 0 && wrongShape.isEmpty();
            boolean shape_the_create_steps_changed_no_class_shape =
                    shapeAfterClone.equals(shapeAfterCreate);
            boolean shape_the_description_records_the_choice_at_creation = true;
            Map<String, Object> describedClasses = classes(described);
            for (String cls : PROVISIONED) {
                Map<?, ?> row = (Map<?, ?>) describedClasses.get(cls);
                shape_the_description_records_the_choice_at_creation &= row != null
                        && "link".equals(row.get("mode")) && "creation".equals(row.get("decided_by"));
            }
            boolean shape_the_create_steps_all_ran = exits.get("cheap-home-policy-live") == 0
                    && exits.get("cheap-home-describe-write") == 0
                    && exits.get("cheap-home-refresh-plugins") == 0
                    && exits.get("cheap-exec-print-env") == 0;

            // A write through a link. `build --all --force` reruns every
            // skill-script install; the class is a link, so each is refused.
            // Which class the first refusal names is the build's order, so
            // any provisioned class is accepted; the command must name the
            // same kind of change.
            ProcessRecord forced = AgenticCacheSupport.sm(ctx, "cheap-build-force", cheap,
                    "build", "--all", "--force", "--yes");
            processes.add(forced);
            String forcedLog = ArtifactDagSupport.log(ctx, forced);
            boolean refusedNamingClass = java.util.regex.Pattern
                    .compile("refused: (skill-script|uv-tools|npm|tools|pm) in \\S+ is a link")
                    .matcher(forcedLog).find();
            boolean refusedNamingCommand = java.util.regex.Pattern
                    .compile("skill-manager cache set (skill-script|uv-tools|npm|tools|pm) private --home")
                    .matcher(forcedLog).find();
            Map<String, String> projectAfter = classTreeListing(project);
            boolean shape_a_write_through_a_link_is_refused = forced.exitCode() != 0
                    && refusedNamingClass && refusedNamingCommand;
            boolean shape_the_refused_write_changed_neither_home =
                    projectBefore.equals(projectAfter)
                            && shapeAfterCreate.equals(shape(cheap, project));

            ProcessRecord verify = AgenticCacheSupport.sm(ctx, "cheap-home-verify", cheap,
                    "home", "verify", "--home", cheap.toString());
            processes.add(verify);
            boolean shape_home_verify_accepts_the_declared_links = verify.exitCode() == 0;

            Map<String, Object> full = AgenticCacheSupport.readFragment(ctx, "worktree-a-create");
            long fullDfDeltaKib = full == null ? -1 : AgenticCacheSupport.number(full.get("df_delta_kib"));
            long fullWallMs = full == null ? -1 : AgenticCacheSupport.number(full.get("wall_ms"));
            // Compared only on a volume of the run's own. On the host volume
            // the free space is everybody's (48 MiB of idle movement in 11 s was
            // measured at the baseline), so the two deltas are recorded and the
            // comparison is reported as not judged.
            boolean dedicated = AgenticCacheSupport.VOLUME_DEDICATED.equals(
                    AgenticCacheSupport.describeVolume(ctx).get("kind"));
            Boolean takesLessDisk = dedicated && full != null
                    ? Boolean.valueOf(dfDeltaKib < fullDfDeltaKib) : null;
            boolean shape_the_cheap_home_takes_less_disk_than_the_full_one =
                    takesLessDisk == null || takesLessDisk;

            Map<String, Object> create = new LinkedHashMap<>();
            create.put("wall_ms", wallMs);
            create.put("df_delta_kib", dfDeltaKib);
            create.put("idle_before", idleBefore);
            create.put("load_average_1m", AgenticCacheSupport.loadAverage());
            create.put("steps", stepJson);
            create.put("deferred_classes", deferred);
            create.put("full_home_wall_ms", fullWallMs);
            create.put("full_home_df_delta_kib", fullDfDeltaKib);
            Map<String, Object> cheapReading = new LinkedHashMap<>();
            cheapReading.put("home", cheap.toString());
            cheapReading.put("create", create);
            cheapReading.put("class_shape_after_clone", shapeAfterClone);
            cheapReading.put("class_shape", shapeAfterCreate);
            cheapReading.put("wrong_shape", wrongShape);
            cheapReading.put("description", describedClasses);
            cheapReading.put("every_declared_artifact_resolves", artifactsResolve);
            cheapReading.put("forced_build_exit", forced.exitCode());
            cheapReading.put("write_through_link_refused", shape_a_write_through_a_link_is_refused);
            cheapReading.put("refused_write_changed_neither_home",
                    shape_the_refused_write_changed_neither_home);
            cheapReading.put("home_verify_exit", verify.exitCode());
            cheapReading.put("takes_less_disk_than_full", takesLessDisk);
            cheapReading.put("disk_comparison_judged", takesLessDisk != null);
            fragment.put("cheap", cheapReading);

            // -------------------------------------------------------- full
            Path fullWs = AgenticCacheSupport.workspace(volume.resolve("profile-full"));
            Path fullStore = AgenticCacheSupport.storeOf(fullWs);
            ProcessRecord fullClone = AgenticCacheSupport.sm(ctx, "full-home-clone", project,
                    "home", "clone", "--from", project.toString(), "--to", fullStore.toString(),
                    "--cache-profile", "full");
            processes.add(fullClone);
            List<String> populatedFull = AgenticCacheSupport.populated(fullStore);
            Object baselinePopulated = full == null ? null
                    : full.get("provisioned_class_dirs_after_clone");
            Map<String, String> fullShape = shape(fullStore, project);
            boolean noLinkUnderFull = !fullShape.containsValue("link")
                    && !fullShape.containsValue("link-elsewhere");
            boolean shape_profile_full_reproduces_the_baseline_shape = fullClone.exitCode() == 0
                    && populatedFull.equals(baselinePopulated) && noLinkUnderFull;
            Map<String, Object> fullReading = new LinkedHashMap<>();
            fullReading.put("home", fullStore.toString());
            fullReading.put("provisioned_class_dirs_after_clone", populatedFull);
            fullReading.put("baseline_provisioned_class_dirs_after_clone", baselinePopulated);
            fullReading.put("class_shape", fullShape);
            fullReading.put("shape_matches_baseline", shape_profile_full_reproduces_the_baseline_shape);
            fragment.put("full", fullReading);

            // --------------------------------------------- project decides
            Path decidesWs = AgenticCacheSupport.workspace(volume.resolve("profile-project-decides"));
            Path decides = AgenticCacheSupport.storeOf(decidesWs);
            Files.writeString(decidesWs.resolve("skill-project.toml"), """
                    [project]
                    name = "agentic-cache-project-decides"
                    version = "0.1.0"

                    [cache]
                    skill-script = "shared"
                    """);
            ProcessRecord plainClone = AgenticCacheSupport.sm(ctx, "project-decides-home-clone",
                    project, "home", "clone", "--from", project.toString(),
                    "--to", decides.toString());
            processes.add(plainClone);
            Map<String, Object> fresh = describe(ctx, "project-decides-describe", decides, processes);
            Map<?, ?> row = (Map<?, ?>) classes(fresh).get("skill-script");
            Object lazyDeclared = fresh.get("lazy_artifacts") instanceof Map<?, ?> lazy
                    ? lazy.get("declared") : "unread";
            boolean shape_the_project_layer_decides_in_a_fresh_clone = plainClone.exitCode() == 0
                    && row != null && "project".equals(row.get("decided_by"))
                    && "shared".equals(row.get("mode"));
            boolean shape_a_fresh_clone_declares_no_lazy_artifacts = lazyDeclared == null
                    && !Files.readString(decides.resolve("home.policy.toml"))
                            .contains("lazy_artifacts =");
            Map<String, Object> decidesReading = new LinkedHashMap<>();
            decidesReading.put("home", decides.toString());
            decidesReading.put("skill_script", row);
            decidesReading.put("lazy_artifacts_declared", lazyDeclared);
            decidesReading.put("project_layer_decides", shape_the_project_layer_decides_in_a_fresh_clone);
            fragment.put("project_decides", decidesReading);

            AgenticCacheSupport.writeFragment(ctx, "clone-profiles", fragment);

            boolean pass = shape_every_class_the_project_holds_is_a_link_to_it
                    && shape_the_create_steps_changed_no_class_shape
                    && shape_the_description_records_the_choice_at_creation
                    && shape_the_create_steps_all_ran
                    && artifactsResolve
                    && shape_a_write_through_a_link_is_refused
                    && shape_the_refused_write_changed_neither_home
                    && shape_home_verify_accepts_the_declared_links
                    && shape_the_cheap_home_takes_less_disk_than_the_full_one
                    && shape_profile_full_reproduces_the_baseline_shape
                    && shape_the_project_layer_decides_in_a_fresh_clone
                    && shape_a_fresh_clone_declares_no_lazy_artifacts;
            NodeResult result = pass
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "exits=" + exits + " wrongShape=" + wrongShape
                            + " forcedBuildExit=" + forced.exitCode()
                            + " cheapDfDeltaKib=" + dfDeltaKib + " fullDfDeltaKib=" + fullDfDeltaKib
                            + "; see fragments/clone-profiles.json");
            for (ProcessRecord process : processes) result = result.process(process);
            return result
                    .assertion("shape_every_class_the_project_holds_is_a_link_to_it",
                            shape_every_class_the_project_holds_is_a_link_to_it)
                    .assertion("shape_the_create_steps_changed_no_class_shape",
                            shape_the_create_steps_changed_no_class_shape)
                    .assertion("shape_the_description_records_the_choice_at_creation",
                            shape_the_description_records_the_choice_at_creation)
                    .assertion("shape_the_create_steps_all_ran", shape_the_create_steps_all_ran)
                    .assertion("shape_every_declared_artifact_resolves_with_nothing_built",
                            artifactsResolve)
                    .assertion("shape_a_write_through_a_link_is_refused",
                            shape_a_write_through_a_link_is_refused)
                    .assertion("shape_the_refused_write_changed_neither_home",
                            shape_the_refused_write_changed_neither_home)
                    .assertion("shape_home_verify_accepts_the_declared_links",
                            shape_home_verify_accepts_the_declared_links)
                    .assertion("shape_the_cheap_home_takes_less_disk_than_the_full_one",
                            shape_the_cheap_home_takes_less_disk_than_the_full_one)
                    .assertion("shape_profile_full_reproduces_the_baseline_shape",
                            shape_profile_full_reproduces_the_baseline_shape)
                    .assertion("shape_the_project_layer_decides_in_a_fresh_clone",
                            shape_the_project_layer_decides_in_a_fresh_clone)
                    .assertion("shape_a_fresh_clone_declares_no_lazy_artifacts",
                            shape_a_fresh_clone_declares_no_lazy_artifacts)
                    .metric("cheapCreateWallMs", wallMs)
                    .metric("cheapCreateDfDeltaKib", dfDeltaKib)
                    .metric("fullCreateWallMs", fullWallMs)
                    .metric("fullCreateDfDeltaKib", fullDfDeltaKib)
                    .metric("cheapSyncExit", exits.get("cheap-sync-skip-mcp"))
                    .metric("cheapDriftRecordExit", exits.get("cheap-home-drift-record"));
        });
    }

    private static AgenticCacheSupport.Step last(List<AgenticCacheSupport.Step> steps) {
        return steps.get(steps.size() - 1);
    }

    // ------------------------------------------------------------------ shape

    /** Every class tree of a home: the four class directories and each skill-script tree. */
    private static List<String> classTrees(Path store) {
        List<String> out = new ArrayList<>(CLASS_DIRS);
        for (String name : ArtifactDagSupport.names(store.resolve("cache"))) {
            if (name.startsWith("skill-script-")) out.add("cache/" + name);
        }
        return out;
    }

    /**
     * What each class tree is in {@code store}: {@code link} (a symbolic link
     * naming the same path in {@code parent}), {@code link-elsewhere},
     * {@code directory} or {@code absent}. The trees asked about are the ones
     * either home has. Never follows a link.
     */
    private static Map<String, String> shape(Path store, Path parent) throws IOException {
        Map<String, String> out = new TreeMap<>();
        List<String> trees = new ArrayList<>(classTrees(parent));
        for (String tree : classTrees(store)) if (!trees.contains(tree)) trees.add(tree);
        for (String tree : trees) {
            Path path = store.resolve(tree);
            if (Files.isSymbolicLink(path)) {
                Path target = Files.readSymbolicLink(path);
                if (!target.isAbsolute()) target = path.getParent().resolve(target);
                out.put(tree, target.normalize().equals(parent.resolve(tree).normalize())
                        ? "link" : "link-elsewhere");
            } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                out.put(tree, "directory");
            } else {
                out.put(tree, "absent");
            }
        }
        return out;
    }

    /** Under {@code cheap}: a link for each tree the parent holds, absent for the rest. */
    private static Map<String, String> expectedCheapShape(Path parent) {
        Map<String, String> out = new TreeMap<>();
        for (String tree : classTrees(parent)) {
            out.put(tree, Files.exists(parent.resolve(tree), LinkOption.NOFOLLOW_LINKS)
                    ? "link" : "absent");
        }
        return out;
    }

    /**
     * Every entry under a home's class trees with its size and modification
     * time, so a write into any of them shows. Links are not followed.
     */
    private static Map<String, String> classTreeListing(Path store) throws IOException {
        Map<String, String> out = new TreeMap<>();
        for (String tree : classTrees(store)) {
            Path root = store.resolve(tree);
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) continue;
            List<Path> paths = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(root)) {
                walk.forEach(paths::add);
            }
            for (Path path : paths) {
                String rel = store.relativize(path).toString();
                if (Files.isSymbolicLink(path)) {
                    out.put(rel, "-> " + Files.readSymbolicLink(path));
                } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    // A directory's own mtime moves when an entry is added or
                    // removed, which the entries below already show.
                    out.put(rel, "dir");
                } else {
                    out.put(rel, Files.size(path) + "@"
                            + Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis());
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------ description

    /** {@code cache describe --json} for {@code store}; an empty map when it did not answer. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> describe(NodeContext ctx, String label, Path store,
                                                List<ProcessRecord> processes) throws IOException {
        ProcessRecord record = AgenticCacheSupport.sm(ctx, label, store,
                "cache", "describe", "--home", store.toString(), "--json");
        processes.add(record);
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

    /**
     * The provisioned classes the description resolves to link, lazy or none,
     * comma-separated: what {@code bootstrap-home.sh} hands the projection
     * {@code sync} as the classes to leave alone.
     */
    private static String deferredClasses(Map<String, Object> document) {
        List<String> out = new ArrayList<>();
        Map<String, Object> described = classes(document);
        for (String cls : PROVISIONED) {
            Object mode = described.get(cls) instanceof Map<?, ?> row ? row.get("mode") : null;
            if ("link".equals(mode) || "lazy".equals(mode) || "none".equals(mode)) out.add(cls);
        }
        return String.join(",", out);
    }
}
