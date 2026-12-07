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
 * GOAL-worktree-home-costs-less, MRC-11 (#474): <b>an existing home is moved
 * to another cache description with {@code cache apply}, and {@code cache
 * report} says what that did to the disk</b>, read from the real CLI.
 *
 * <h2>One home, moved four times</h2>
 *
 * <ol>
 *   <li>Created {@code --cache-profile full} from the fixture project home and
 *       built: every class tree is this home's own.</li>
 *   <li>{@code cache profile cheap}, {@code cache apply}: the skill-script
 *       trees are removed on the lock's word (the fixture's payload is random,
 *       so the parent's tree is never equal) and linked to the project
 *       home's.</li>
 *   <li>{@code cache set <class> shared} for skill-script, uv-tools and npm,
 *       {@code cache apply}: links go, each tool is installed by its backend,
 *       which publishes to the store and materializes.</li>
 *   <li>A file is added to one materialized tree; the class goes private and
 *       back to shared. The changed tree differs from its entry and is kept.</li>
 * </ol>
 *
 * <p>Then the home is deleted, and {@code cache store prune} reclaims what it
 * referenced.
 *
 * <h2>What is asserted and what is recorded</h2>
 *
 * <p>Asserted for the skill-script class, whose shape this node controls: the
 * dry run lists the steps the real run reports; a second apply changes
 * nothing; private bytes fall from the full shape to the cheap one; the
 * differing tree is kept, file and all; deleting the home touches nothing in
 * the project home; prune leaves no entry. No class may end {@code failed}.
 *
 * <p>The other provisioned classes are recorded, not asserted: whether
 * {@code cache apply} may remove this home's {@code pm/} or {@code venvs/}
 * under {@code cheap} depends on whether the project home's copy is equal,
 * which is the build's business. A class it refuses is named in the fragment.
 *
 * <p>The report's private bytes are compared with this graph's own extent
 * probe ({@code classprobe.py}) for the skill-script class in the full shape.
 * The two instruments differ in one known way: the probe answers only for
 * files of at least 4096 bytes. So the stated tolerance is the bytes in
 * smaller files plus {@value #AGREEMENT_SLACK_BYTES} for block rounding.
 * Where the CLI cannot measure ({@code measured: false}, any platform but
 * macOS today) the comparison is recorded as not judged.
 *
 * <p>The store is this node's own ({@code <run root>/apply-store}), so what is
 * published and pruned here is not what the shared-store nodes left.
 */
public class AgenticCacheApplyReport {

    static final long AGREEMENT_SLACK_BYTES = 1024 * 1024;

    private static final String SCRIPT = AgenticCacheSupport.CLASS_SKILL_SCRIPT;

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.apply.report")
            .kind(NodeSpec.Kind.ASSERTION)
            // After mono.repo.build too: that node reads free-space deltas, and
            // this one writes to the same volume.
            .dependsOn("agentic.cache.clone.profile", "agentic.cache.shared.uv.npm",
                    "agentic.cache.mono.repo.build")
            .tags("agentic-cache", "apply", "report")
            .timeout("900s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String refusal = AgenticCacheSupport.whyNotMeasurable(ctx);
            if (refusal != null) return NodeResult.fail(SPEC.id(), refusal);
            Path project = AgenticCacheSupport.storeOf(AgenticCacheSupport.projectWorkspace(ctx));
            Path volume = AgenticCacheSupport.root(ctx);
            Path applyStore = volume.resolve("apply-store");
            Map<String, String> env = Map.of(AgenticCacheSupport.SHARED_STORE_ENV, applyStore.toString());
            List<ProcessRecord> processes = new ArrayList<>();
            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("store", applyStore.toString());

            Path ws = AgenticCacheSupport.workspace(volume.resolve("apply"));
            Path home = AgenticCacheSupport.storeOf(ws);
            Map<String, Integer> setup = new LinkedHashMap<>();
            setup.put("home-clone", run(ctx, processes, env, "apply-home-clone", project,
                    "home", "clone", "--from", project.toString(), "--to", home.toString(),
                    "--cache-profile", "full").exitCode());
            setup.put("home-policy-live", run(ctx, processes, env, "apply-home-policy-live", home,
                    "home", "policy", "live", "--home", home.toString()).exitCode());
            setup.put("sync", run(ctx, processes, env, "apply-sync-skip-mcp", home,
                    "sync", "--skip-mcp", "--home", home.toString()).exitCode());
            setup.put("build", run(ctx, processes, env, "apply-build-all", home,
                    "build", "--all", "--yes").exitCode());
            boolean setup_the_full_home_was_built = setup.values().stream().allMatch(rc -> rc == 0)
                    && AgenticCacheSupport.everyDeclaredArtifactIsBuilt(home);
            fragment.put("setup_exits", setup);

            // ------------------------------------------------------- full
            Map<String, Object> full = report(ctx, processes, env, "apply-report-full", home, false);
            Map<String, Object> fullScript = classRow(full, SCRIPT);
            Map<String, Object> probe = probe(home, project, applyStore);
            Map<String, Object> agreement = agreement(fullScript, probe);
            fragment.put("full", reading(full));
            fragment.put("agreement_with_probe", agreement);
            boolean measured = Boolean.TRUE.equals(fullScript.get("measured"));
            boolean report_agrees_with_the_graphs_probe =
                    !measured || Boolean.TRUE.equals(agreement.get("within_tolerance"));
            boolean report_carries_its_schema_and_instrument =
                    "cache-report/v1".equals(full.get("schema"))
                            && full.get("instrument") instanceof Map<?, ?> instrument
                            && instrument.get("name") != null
                            && (measured || instrument.get("reason") != null);

            // ------------------------------------------------------ cheap
            int profileExit = run(ctx, processes, env, "apply-cache-profile-cheap", home,
                    "cache", "profile", "cheap", "--home", home.toString()).exitCode();
            Map<String, String> beforeDryRun = listing(home);
            Map<String, Object> dry = apply(ctx, processes, env, "apply-cheap-dry-run", home, true);
            boolean apply_a_dry_run_changes_nothing = beforeDryRun.equals(listing(home));
            Map<String, String> projectBefore = classTreeListing(project);
            Map<String, Object> cheapApply = apply(ctx, processes, env, "apply-cheap", home, false);
            boolean apply_the_dry_run_lists_the_steps_the_real_run_took =
                    steps(dry, SCRIPT) != null && steps(dry, SCRIPT).equals(steps(cheapApply, SCRIPT))
                            && "planned".equals(classRow(dry, SCRIPT).get("outcome"))
                            && "applied".equals(classRow(cheapApply, SCRIPT).get("outcome"));
            boolean cheapLinked = true;
            for (String tree : scriptTrees(project)) {
                Path link = home.resolve(tree);
                cheapLinked &= Files.isSymbolicLink(link)
                        && Files.readSymbolicLink(link).equals(project.resolve(tree));
            }
            boolean apply_cheap_linked_the_skill_script_trees_to_the_project_home =
                    profileExit == 0 && cheapLinked && !scriptTrees(project).isEmpty();
            Map<String, String> afterCheap = listing(home);
            Map<String, Object> cheapAgain = apply(ctx, processes, env, "apply-cheap-again", home, false);
            boolean apply_twice_changes_nothing = afterCheap.equals(listing(home))
                    && "unchanged".equals(classRow(cheapAgain, SCRIPT).get("outcome"));
            Map<String, Object> cheap = report(ctx, processes, env, "apply-report-cheap", home, false);
            Map<String, Object> cheapScript = classRow(cheap, SCRIPT);
            long fullPrivate = AgenticCacheSupport.number(fullScript.get("private_bytes"));
            long cheapPrivate = AgenticCacheSupport.number(cheapScript.get("private_bytes"));
            boolean report_private_bytes_fall_from_full_to_cheap = !measured
                    || (fullPrivate >= AgenticCacheSupport.ENV_PAYLOAD_BYTES && cheapPrivate == 0
                    && AgenticCacheSupport.number(at(cheapScript, "links", "bytes"))
                            >= AgenticCacheSupport.ENV_PAYLOAD_BYTES);
            boolean apply_left_the_project_home_as_it_was =
                    projectBefore.equals(classTreeListing(project));
            fragment.put("cheap", reading(cheap));
            fragment.put("cheap_apply", outcomes(cheapApply));
            fragment.put("cheap_apply_bytes_freed", cheapApply.get("bytes_freed"));

            // ----------------------------------------------------- shared
            Map<String, Integer> setExits = new LinkedHashMap<>();
            for (String cls : List.of(SCRIPT, AgenticCacheSupport.CLASS_UV_TOOLS,
                    AgenticCacheSupport.CLASS_NPM)) {
                setExits.put(cls, run(ctx, processes, env, "apply-cache-set-" + cls + "-shared", home,
                        "cache", "set", cls, "shared", "--home", home.toString()).exitCode());
            }
            Map<String, Object> sharedApply = apply(ctx, processes, env, "apply-shared", home, false);
            Map<String, Object> shared = report(ctx, processes, env, "apply-report-shared", home, true);
            Map<String, Object> sharedScript = classRow(shared, SCRIPT);
            long sharedPrivate = AgenticCacheSupport.number(sharedScript.get("private_bytes"));
            boolean noScriptLink = true;
            for (String tree : scriptTrees(project)) {
                noScriptLink &= Files.isDirectory(home.resolve(tree), LinkOption.NOFOLLOW_LINKS);
            }
            boolean apply_shared_took_the_skill_script_trees_from_the_store =
                    setExits.values().stream().allMatch(rc -> rc == 0)
                            && "applied".equals(classRow(sharedApply, SCRIPT).get("outcome"))
                            && noScriptLink
                            && AgenticCacheSupport.number(at(sharedScript, "shared_store", "bytes"))
                                    >= AgenticCacheSupport.ENV_PAYLOAD_BYTES
                            && AgenticCacheSupport.everyDeclaredArtifactIsBuilt(home);
            boolean report_private_bytes_stay_below_full_under_shared =
                    !measured || sharedPrivate < fullPrivate / 2;
            long liveReferences = AgenticCacheSupport.number(at(shared, "store", "references"));
            fragment.put("shared", reading(shared));
            fragment.put("shared_apply", outcomes(sharedApply));
            fragment.put("store_after_shared", shared.get("store"));

            // -------------------------------------------- a differing tree
            String changedTree = "cache/skill-script-" + AgenticCacheSupport.ENV_ONE + "-"
                    + AgenticCacheSupport.ENV_ONE_TOOL;
            Path marker = home.resolve(changedTree).resolve("only-in-this-home.txt");
            int toPrivate = run(ctx, processes, env, "apply-cache-set-private", home,
                    "cache", "set", SCRIPT, "private", "--home", home.toString()).exitCode();
            Map<String, Object> privateApply = apply(ctx, processes, env, "apply-private", home, false);
            Files.writeString(marker, "work this home did and no other home has\n");
            int backToShared = run(ctx, processes, env, "apply-cache-set-shared-again", home,
                    "cache", "set", SCRIPT, "shared", "--home", home.toString()).exitCode();
            Map<String, Object> keptApply = apply(ctx, processes, env, "apply-shared-differing", home, false);
            boolean keptStep = false;
            for (Map<String, Object> step : steps(keptApply, SCRIPT) == null
                    ? List.<Map<String, Object>>of() : steps(keptApply, SCRIPT)) {
                keptStep |= "keep-private".equals(step.get("action"))
                        && changedTree.equals(step.get("path"))
                        && String.valueOf(step.get("detail")).contains("only-in-this-home.txt");
            }
            boolean apply_keeps_a_tree_that_differs_from_the_entry = toPrivate == 0
                    && backToShared == 0 && keptStep && Files.isRegularFile(marker);
            fragment.put("private_apply", outcomes(privateApply));
            fragment.put("differing_tree", Map.of("tree", changedTree, "kept", keptStep,
                    "marker_survives", Files.isRegularFile(marker)));

            // No class may fail in any apply; a refusal carries its reason.
            List<String> failed = new ArrayList<>();
            List<String> refusedClasses = new ArrayList<>();
            for (Map.Entry<String, Map<String, Object>> each : Map.of("cheap", cheapApply,
                    "shared", sharedApply, "private", privateApply, "differing", keptApply).entrySet()) {
                for (Map<String, Object> row : classRows(each.getValue())) {
                    if ("failed".equals(row.get("outcome"))) {
                        failed.add(each.getKey() + ":" + row.get("class") + ": " + row.get("error"));
                    }
                    if ("refused".equals(row.get("outcome"))) {
                        refusedClasses.add(each.getKey() + ":" + row.get("class") + ": " + row.get("refusal"));
                    }
                }
            }
            boolean apply_no_class_failed = failed.isEmpty() && !classRows(cheapApply).isEmpty()
                    && !classRows(sharedApply).isEmpty();
            fragment.put("failed_classes", failed);
            fragment.put("refused_classes", refusedClasses);

            // ------------------------------------------- removing the home
            projectBefore = classTreeListing(project);
            Map<String, Object> pruneBefore = AgenticCacheSupport.jsonOf(ctx, run(ctx, processes, env,
                    "apply-prune-dry-run-before-removal", project,
                    "cache", "store", "prune", "--dry-run", "--json"));
            int wouldRemoveWhileReferenced = pruneBefore.get("removed") instanceof List<?> l ? l.size() : -1;
            int entriesBefore = AgenticCacheSupport.storeEntries(applyStore).size();
            ArtifactDagSupport.deleteTree(ws);
            boolean removal_never_followed_a_link_into_the_project_home =
                    !Files.exists(home) && projectBefore.equals(classTreeListing(project));
            Map<String, Object> pruned = AgenticCacheSupport.jsonOf(ctx, run(ctx, processes, env,
                    "apply-prune-after-removal", project, "cache", "store", "prune", "--json"));
            List<String> entriesAfter = AgenticCacheSupport.storeEntries(applyStore);
            boolean removal_releases_the_references_and_prune_reclaims = liveReferences > 0
                    && entriesBefore > 0 && wouldRemoveWhileReferenced < entriesBefore
                    && entriesAfter.isEmpty();
            Map<String, Object> removal = new LinkedHashMap<>();
            removal.put("live_references_before", liveReferences);
            removal.put("entries_before", entriesBefore);
            removal.put("prune_would_remove_while_referenced", wouldRemoveWhileReferenced);
            removal.put("entries_after_prune", entriesAfter.size());
            removal.put("bytes_reclaimed", pruned.get("bytes_removed"));
            removal.put("project_home_untouched", removal_never_followed_a_link_into_the_project_home);
            fragment.put("removal", removal);
            // Whatever is left is sealed read-only; teardown deletes the root.
            AgenticCacheSupport.makeWritable(applyStore);

            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("measured", measured);
            summary.put("instrument", full.get("instrument"));
            summary.put("skill_script_private_bytes_full", fullScript.get("private_bytes"));
            summary.put("skill_script_private_bytes_cheap", cheapScript.get("private_bytes"));
            summary.put("skill_script_private_bytes_shared", sharedScript.get("private_bytes"));
            summary.put("home_would_free_bytes_full", at(full, "home_totals", "would_free_bytes"));
            summary.put("home_would_free_bytes_cheap", at(cheap, "home_totals", "would_free_bytes"));
            summary.put("home_would_free_bytes_shared", at(shared, "home_totals", "would_free_bytes"));
            summary.put("dry_run_equals_real_run", apply_the_dry_run_lists_the_steps_the_real_run_took);
            summary.put("apply_twice_changes_nothing", apply_twice_changes_nothing);
            summary.put("differing_tree_kept", apply_keeps_a_tree_that_differs_from_the_entry);
            summary.put("prune_reclaimed_after_removal", removal_releases_the_references_and_prune_reclaims);
            fragment.put("summary", summary);
            AgenticCacheSupport.writeFragment(ctx, "apply-report", fragment);

            boolean pass = setup_the_full_home_was_built
                    && report_carries_its_schema_and_instrument
                    && report_agrees_with_the_graphs_probe
                    && apply_a_dry_run_changes_nothing
                    && apply_the_dry_run_lists_the_steps_the_real_run_took
                    && apply_cheap_linked_the_skill_script_trees_to_the_project_home
                    && apply_twice_changes_nothing
                    && report_private_bytes_fall_from_full_to_cheap
                    && apply_left_the_project_home_as_it_was
                    && apply_shared_took_the_skill_script_trees_from_the_store
                    && report_private_bytes_stay_below_full_under_shared
                    && apply_keeps_a_tree_that_differs_from_the_entry
                    && apply_no_class_failed
                    && removal_never_followed_a_link_into_the_project_home
                    && removal_releases_the_references_and_prune_reclaims;
            NodeResult result = pass
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "setup=" + setup + " failed=" + failed
                            + " refused=" + refusedClasses + " agreement=" + agreement
                            + " removal=" + removal + "; see fragments/apply-report.json");
            for (ProcessRecord process : processes) result = result.process(process);
            return result
                    .assertion("setup_the_full_home_was_built", setup_the_full_home_was_built)
                    .assertion("report_carries_its_schema_and_instrument",
                            report_carries_its_schema_and_instrument)
                    .assertion("report_agrees_with_the_graphs_probe", report_agrees_with_the_graphs_probe)
                    .assertion("apply_a_dry_run_changes_nothing", apply_a_dry_run_changes_nothing)
                    .assertion("apply_the_dry_run_lists_the_steps_the_real_run_took",
                            apply_the_dry_run_lists_the_steps_the_real_run_took)
                    .assertion("apply_cheap_linked_the_skill_script_trees_to_the_project_home",
                            apply_cheap_linked_the_skill_script_trees_to_the_project_home)
                    .assertion("apply_twice_changes_nothing", apply_twice_changes_nothing)
                    .assertion("report_private_bytes_fall_from_full_to_cheap",
                            report_private_bytes_fall_from_full_to_cheap)
                    .assertion("apply_left_the_project_home_as_it_was",
                            apply_left_the_project_home_as_it_was)
                    .assertion("apply_shared_took_the_skill_script_trees_from_the_store",
                            apply_shared_took_the_skill_script_trees_from_the_store)
                    .assertion("report_private_bytes_stay_below_full_under_shared",
                            report_private_bytes_stay_below_full_under_shared)
                    .assertion("apply_keeps_a_tree_that_differs_from_the_entry",
                            apply_keeps_a_tree_that_differs_from_the_entry)
                    .assertion("apply_no_class_failed", apply_no_class_failed)
                    .assertion("removal_never_followed_a_link_into_the_project_home",
                            removal_never_followed_a_link_into_the_project_home)
                    .assertion("removal_releases_the_references_and_prune_reclaims",
                            removal_releases_the_references_and_prune_reclaims)
                    .metric("skillScriptPrivateBytesFull", fullPrivate)
                    .metric("skillScriptPrivateBytesCheap", cheapPrivate)
                    .metric("skillScriptPrivateBytesShared", sharedPrivate)
                    .metric("refusedClasses", refusedClasses.size());
        });
    }

    // -------------------------------------------------------------- commands

    private static ProcessRecord run(NodeContext ctx, List<ProcessRecord> processes,
                                     Map<String, String> env, String label, Path home,
                                     String... args) throws IOException {
        ProcessRecord record = AgenticCacheSupport.smWith(ctx, label, home, env, args);
        processes.add(record);
        return record;
    }

    /** {@code cache report --json}; an empty map when it did not answer. */
    private static Map<String, Object> report(NodeContext ctx, List<ProcessRecord> processes,
                                              Map<String, String> env, String label, Path home,
                                              boolean withStore) throws IOException {
        List<String> args = new ArrayList<>(List.of("cache", "report", "--home", home.toString(), "--json"));
        if (withStore) args.add("--store");
        return document(ctx, run(ctx, processes, env, label, home, args.toArray(String[]::new)));
    }

    /** {@code cache apply --json}. It exits 1 on a refusal and still prints its document. */
    private static Map<String, Object> apply(NodeContext ctx, List<ProcessRecord> processes,
                                             Map<String, String> env, String label, Path home,
                                             boolean dryRun) throws IOException {
        List<String> args = new ArrayList<>(List.of("cache", "apply", "--home", home.toString(), "--json"));
        if (dryRun) args.add("--dry-run");
        return document(ctx, run(ctx, processes, env, label, home, args.toArray(String[]::new)));
    }

    /** The JSON document in a command's log, whatever it exited with. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> document(NodeContext ctx, ProcessRecord record) {
        String log = ArtifactDagSupport.log(ctx, record);
        int start = log.startsWith("{") ? 0 : log.indexOf("\n{");
        int end = log.lastIndexOf("\n}");
        if (start < 0 || end < start) return new LinkedHashMap<>();
        try {
            return JsonMapper.MAPPER.readValue(log.substring(start, end + 2), Map.class);
        } catch (IOException | RuntimeException unparseable) {
            return new LinkedHashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> classRows(Map<String, Object> document) {
        return document.get("classes") instanceof List<?> rows
                ? (List<Map<String, Object>>) rows : List.of();
    }

    private static Map<String, Object> classRow(Map<String, Object> document, String cls) {
        for (Map<String, Object> row : classRows(document)) {
            if (cls.equals(row.get("class"))) return row;
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> steps(Map<String, Object> document, String cls) {
        return classRow(document, cls).get("steps") instanceof List<?> steps
                ? (List<Map<String, Object>>) steps : null;
    }

    private static Object at(Map<String, Object> map, String... path) {
        Object current = map;
        for (String key : path) {
            if (!(current instanceof Map<?, ?> m)) return null;
            current = m.get(key);
        }
        return current;
    }

    /** {@code class -> outcome} of an apply document. */
    private static Map<String, Object> outcomes(Map<String, Object> document) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> row : classRows(document)) {
            out.put(String.valueOf(row.get("class")), row.get("outcome"));
        }
        return out;
    }

    /** The fields of a report that a reading keeps, per class and for the home. */
    private static Map<String, Object> reading(Map<String, Object> report) {
        Map<String, Object> classes = new LinkedHashMap<>();
        for (Map<String, Object> row : classRows(report)) {
            Map<String, Object> kept = new LinkedHashMap<>();
            for (String field : List.of("mode", "layer", "observed", "in_sync", "apparent_bytes",
                    "private_bytes", "measured", "would_free_bytes")) {
                kept.put(field, row.get(field));
            }
            kept.put("applied_mode", at(row, "applied", "mode"));
            kept.put("shared_store_bytes", at(row, "shared_store", "bytes"));
            kept.put("link_reachable_bytes", at(row, "links", "bytes"));
            classes.put(String.valueOf(row.get("class")), kept);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("classes", classes);
        out.put("home_totals", report.get("home_totals"));
        out.put("apply_needed", report.get("apply_needed"));
        return out;
    }

    // ----------------------------------------------------------------- probe

    /** The graph's extent probe over the home's skill-script trees. */
    private static Map<String, Object> probe(Path home, Path project, Path store) throws IOException {
        Map<String, Path> references = new LinkedHashMap<>();
        references.put("project", project);
        references.put("store", store);
        Map<String, Path> targets = new LinkedHashMap<>();
        for (String tree : scriptTrees(home)) targets.put(tree, home.resolve(tree));
        if (targets.isEmpty()) return new LinkedHashMap<>();
        return AgenticCacheSupport.classProbe(references, targets);
    }

    /**
     * The report's private bytes beside the probe's, and whether they agree
     * within the stated tolerance: the bytes in files under 4096 bytes, which
     * the probe does not answer for, plus {@link #AGREEMENT_SLACK_BYTES}.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> agreement(Map<String, Object> reportRow,
                                                 Map<String, Object> probe) {
        long bytes = 0;
        long measurable = 0;
        long shared = 0;
        long errors = 0;
        if (probe.get("targets") instanceof Map<?, ?> targets) {
            for (Object each : targets.values()) {
                Map<String, Object> stats = (Map<String, Object>) each;
                bytes += AgenticCacheSupport.number(stats.get("bytes"));
                measurable += AgenticCacheSupport.number(stats.get("measurableBytes"));
                shared += AgenticCacheSupport.number(stats.get("sharedWithAny"));
                errors += AgenticCacheSupport.number(stats.get("probeErrors"));
            }
        }
        long probePrivate = measurable - shared;
        long tolerance = (bytes - measurable) + AGREEMENT_SLACK_BYTES;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("class", SCRIPT);
        out.put("report_private_bytes", reportRow.get("private_bytes"));
        out.put("probe_private_bytes", probePrivate);
        out.put("probe_errors", errors);
        out.put("tolerance_bytes", tolerance);
        out.put("tolerance_is", "bytes in files under 4096 bytes, which the probe does not answer "
                + "for, plus " + AGREEMENT_SLACK_BYTES + " for block rounding");
        Object reported = reportRow.get("private_bytes");
        boolean judged = reported instanceof Number && probe.get("targets") != null && errors == 0;
        out.put("judged", judged);
        out.put("within_tolerance", judged
                ? Boolean.valueOf(Math.abs(((Number) reported).longValue() - probePrivate) <= tolerance)
                : null);
        return out;
    }

    // ------------------------------------------------------------------ disk

    /** The home-relative skill-script trees of a home, links included. */
    private static List<String> scriptTrees(Path store) {
        List<String> out = new ArrayList<>();
        for (String name : ArtifactDagSupport.names(store.resolve("cache"))) {
            if (name.startsWith("skill-script-")) out.add("cache/" + name);
        }
        return out;
    }

    /** Every class tree of a home with each entry's size and time; links are not followed. */
    private static Map<String, String> classTreeListing(Path store) throws IOException {
        Map<String, String> out = new TreeMap<>();
        List<String> trees = new ArrayList<>(List.of("venvs", "npm", "tools", "pm"));
        trees.addAll(scriptTrees(store));
        for (String tree : trees) listInto(out, store, store.resolve(tree));
        return out;
    }

    /**
     * What {@code cache apply} may move: the class trees, the entry points,
     * the lock and the shape record. Not the whole home: any command appends
     * to its logs and its gateway state.
     */
    private static Map<String, String> listing(Path store) throws IOException {
        Map<String, String> out = classTreeListing(store);
        for (String rel : List.of("bin", "cli-lock.toml", "cache/applied-shape.json",
                "cache/shared-store.json", "home.policy.toml")) {
            listInto(out, store, store.resolve(rel));
        }
        return out;
    }

    private static void listInto(Map<String, String> out, Path store, Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        List<Path> paths = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.forEach(paths::add);
        }
        for (Path path : paths) {
            String rel = store.relativize(path).toString();
            if (Files.isSymbolicLink(path)) {
                out.put(rel, "-> " + Files.readSymbolicLink(path));
            } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                out.put(rel, "dir");
            } else {
                out.put(rel, Files.size(path) + "@"
                        + Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis());
            }
        }
    }
}
