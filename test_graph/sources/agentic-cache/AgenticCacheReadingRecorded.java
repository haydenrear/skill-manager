///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.JsonMapper;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Joins what the measuring nodes wrote into ONE reading per run:
 * {@code <report dir>/agentic-cache/reading.json} and {@code reading.md}.
 *
 * <h2>The field names are the contract</h2>
 *
 * <p>Later tickets of the epic assert on this file — MRC-5 the description
 * layers, MRC-7 the shared store, MRC-8 the clone profile, MRC-9 uv and npm,
 * MRC-11 apply, MRC-13 a mono-repo build — so {@link #STABLE_FIELDS} names
 * every path they are told they may rely on, and this node fails when one is
 * missing. Adding a field is free; renaming or removing one bumps
 * {@code AgenticCacheSupport.SCHEMA} and is a change to every reader.
 *
 * <h2>No cost is judged here</h2>
 *
 * <p>The reading at the epic base is the baseline (committed under
 * {@code results/epic-monorepo-cache/baseline/}); the target is set with the
 * owner once it exists. A threshold added to this node before then would be a
 * number nobody agreed to.
 */
public class AgenticCacheReadingRecorded {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.reading.recorded")
            .kind(NodeSpec.Kind.REPORT)
            .dependsOn("agentic.cache.worktree.b.built", "agentic.cache.description.layers",
                    "agentic.cache.shared.store", "agentic.cache.shared.uv.npm",
                    "agentic.cache.clone.profile", "agentic.cache.apply.report",
                    "agentic.cache.mono.repo.build")
            .tags("agentic-cache", "report")
            .timeout("120s")
            .output("reading", "string");

    /**
     * The homes the units row is read for (MRC-29). {@code project} is the
     * parent every worktree home is cloned from, read for reference; {@code a}
     * and {@code b} are the two child homes {@code skt ticket new} would make;
     * {@code mono_root}, {@code mono_wt_shared} and {@code mono_wt_private} are
     * the mono-repo build's root home and its two clones (null when that node
     * was skipped).
     */
    static final List<String> UNIT_ROW_HOMES =
            List.of("project", "a", "b", "mono_root", "mono_wt_shared", "mono_wt_private");
    static final List<String> UNIT_ROW_FIELDS = List.of("unit_dirs", "unit_trees_copied",
            "own_object_stores", "worktrees", "linked", "apparent_bytes",
            "object_store_apparent_bytes", "private_bytes");
    static final List<String> UNIT_SUMMARY_FIELDS = List.of("unit_trees_copied",
            "own_object_stores", "apparent_bytes", "private_bytes");

    /** Dotted paths into {@code reading.json} that later tickets may assert on. */
    static final List<String> STABLE_FIELDS = stableFields();

    private static List<String> stableFields() {
        List<String> out = new ArrayList<>(List.of(
                "schema", "graph", "run_id", "commit", "dirty",
                "instrument.platform.filesystem",
                "instrument.volume.kind",
                "instrument.volume.dedicated_requested",
                "instrument.host_idle_noise.spread_kib",
                "summary.volume_kind",
                "instrument.idle_noise.spread_kib",
                "instrument.idle_noise.drift_kib",
                "instrument.calibration.written_kib",
                "instrument.calibration.df_delta_kib",
                "instrument.controls.hardlink_seen_shared",
                "instrument.controls.bytecopy_seen_unshared",
                "fixture.units",
                "fixture.skill_script_payload_bytes",
                "fixture.project_home.wall_ms",
                "fixture.project_home.df_delta_kib",
                "summary.max_idle_spread_kib"));
        for (String name : AgenticCacheSupport.CLASSES) {
            out.add("fixture.project_home.census.classes." + name + ".apparent_bytes");
        }
        for (String key : List.of("a", "b")) {
            String wt = "worktrees." + key;
            out.addAll(List.of(
                    wt + ".create.wall_ms",
                    wt + ".create.df_delta_kib",
                    wt + ".create.idle_before.spread_kib",
                    wt + ".create.steps",
                    wt + ".create.cli_floor_ms",
                    wt + ".create.load_average_1m",
                    wt + ".create.provisioned_class_dirs_after_clone",
                    wt + ".create.every_declared_artifact_built",
                    "summary.worktree_" + key + "_private_bytes",
                    wt + ".build.wall_ms",
                    wt + ".build.df_delta_kib",
                    wt + ".build.idle_before.spread_kib",
                    wt + ".build.every_declared_artifact_built",
                    wt + ".total.wall_ms",
                    wt + ".total.df_delta_kib",
                    "summary.worktree_" + key + "_create_wall_ms",
                    "summary.worktree_" + key + "_create_df_delta_kib",
                    "summary.worktree_" + key + "_build_wall_ms",
                    "summary.worktree_" + key + "_build_df_delta_kib",
                    "summary.worktree_" + key + "_total_wall_ms",
                    "summary.worktree_" + key + "_total_df_delta_kib"));
            for (String name : AgenticCacheSupport.CLASSES) {
                String census = wt + ".build.census.classes." + name;
                out.addAll(List.of(
                        census + ".files",
                        census + ".apparent_bytes",
                        census + ".measurable_bytes",
                        census + ".shared_with_project_bytes",
                        census + ".shared_with_package_cache_bytes",
                        census + ".private_bytes",
                        wt + ".create.census_after_clone.classes." + name + ".private_bytes",
                        wt + ".create.growth_after_clone." + name + ".apparent_bytes",
                        wt + ".create.growth_after_clone." + name + ".private_bytes",
                        "summary.worktree_" + key + "_private_bytes_by_class." + name,
                        wt + ".build.growth." + name + ".apparent_bytes",
                        wt + ".build.growth." + name + ".private_bytes"));
            }
        }
        // GOAL-worktree-home-costs-less clause (b), MRC-5 (#468): which layer of
        // the cache description decided, per layer. `decides` is null for a
        // layer that was not exercised (monorepo, until MRC-10).
        out.addAll(List.of(
                "description.probe_class",
                "description.layers_exercised",
                "description.layers_deciding",
                "description.every_exercised_layer_decides",
                "description.cache_set_replaces_the_creation_choice",
                "description.unhonourable_mode_refused",
                "description.profile_full_every_class_private",
                "description.description_change_moved_nothing",
                "description.clone.lazy_artifacts_declared",
                "description.clone.classes",
                "summary.description_layers_exercised",
                "summary.description_layers_deciding"));
        for (String layer : AgenticCacheSupport.DESCRIPTION_LAYERS) {
            String base = "description.layers." + layer;
            out.addAll(List.of(base + ".exercised", base + ".expected_mode", base + ".mode",
                    base + ".decided_by", base + ".decides"));
        }
        // GOAL-worktree-home-costs-less clause (a), MRC-7 (#470): two homes
        // whose project layer says skill-script = "shared".
        out.addAll(List.of(
                "shared_store.store",
                "shared_store.entries",
                "shared_store.first_home_installs_run",
                "shared_store.second_home_installs_run",
                "shared_store.profile_full_wrote_nothing_to_the_store",
                "shared_store.cost.second_home_cache_measurable_bytes",
                "shared_store.cost.second_home_cache_private_bytes",
                "shared_store.cost.second_home_cache_shared_with_first_home_bytes",
                "shared_store.cost.second_home_cache_shared_with_store_bytes",
                "shared_store.cost.cost_assertion_applies",
                "summary.shared_store_second_home_installs_run",
                "summary.shared_store_second_home_skill_script_private_bytes"));
        for (String key : List.of("a", "b")) {
            String home = "shared_store.homes." + key;
            out.addAll(List.of(home + ".skill_script_mode", home + ".skill_script_decided_by",
                    home + ".wall_ms", home + ".df_delta_kib", home + ".steps",
                    home + ".skill_script_installs_run", home + ".every_declared_artifact_built"));
        }
        // MRC-9 (#472): two homes whose project layer says uv-tools and npm
        // are shared.
        out.addAll(List.of(
                "shared_uv_npm.store",
                "shared_uv_npm.second_home_took_both_without_an_install",
                "shared_uv_npm.first_home_log_shows_installs",
                "shared_uv_npm.second_home_log_names_an_install",
                "shared_uv_npm.uv_tool_runs_from_second_home",
                "shared_uv_npm.npm_tool_runs_from_second_home",
                "shared_uv_npm.lock_rows_read_as_a_private_installs",
                "summary.shared_uv_npm_second_home_took_both_without_an_install",
                "summary.shared_uv_npm_second_home_uv_tools_private_bytes",
                "summary.shared_uv_npm_second_home_npm_private_bytes"));
        for (String cls : List.of(AgenticCacheSupport.CLASS_UV_TOOLS, AgenticCacheSupport.CLASS_NPM)) {
            String entries = "shared_uv_npm.classes." + cls;
            String cost = "shared_uv_npm.cost." + cls;
            out.addAll(List.of(entries + ".entries_after_first_home",
                    entries + ".entries_after_second_home",
                    entries + ".second_home_holds_a_live_reference",
                    cost + ".second_home_measurable_bytes",
                    cost + ".second_home_private_bytes",
                    cost + ".second_home_shared_with_first_home_bytes",
                    cost + ".second_home_shared_with_store_bytes"));
            for (String key : List.of("a", "b")) {
                String home = "shared_uv_npm.homes." + key;
                out.addAll(List.of(home + ".classes." + cls + ".mode",
                        home + ".classes." + cls + ".decided_by"));
            }
        }
        for (String key : List.of("a", "b")) {
            String home = "shared_uv_npm.homes." + key;
            out.addAll(List.of(home + ".wall_ms", home + ".df_delta_kib", home + ".steps",
                    home + ".every_declared_artifact_built"));
        }
        // MRC-8 (#471): a worktree home created under a cache profile.
        out.addAll(List.of(
                "clone_profiles.cheap.create.wall_ms",
                "clone_profiles.cheap.create.df_delta_kib",
                "clone_profiles.cheap.create.steps",
                "clone_profiles.cheap.create.deferred_classes",
                "clone_profiles.cheap.class_shape",
                "clone_profiles.cheap.every_declared_artifact_resolves",
                "clone_profiles.cheap.write_through_link_refused",
                "clone_profiles.cheap.refused_write_changed_neither_home",
                "clone_profiles.cheap.home_verify_exit",
                "clone_profiles.cheap.takes_less_disk_than_full",
                "clone_profiles.full.class_shape",
                "clone_profiles.full.shape_matches_baseline",
                "clone_profiles.project_decides.project_layer_decides",
                "clone_profiles.project_decides.lazy_artifacts_declared",
                "summary.cheap_create_wall_ms",
                "summary.cheap_create_df_delta_kib"));
        // MRC-11 (#474): an existing home moved with `cache apply`, read with `cache report`.
        out.addAll(List.of(
                "apply_report.summary.measured",
                "apply_report.summary.instrument",
                "apply_report.summary.skill_script_private_bytes_full",
                "apply_report.summary.skill_script_private_bytes_cheap",
                "apply_report.summary.skill_script_private_bytes_shared",
                "apply_report.summary.home_would_free_bytes_full",
                "apply_report.summary.home_would_free_bytes_cheap",
                "apply_report.summary.home_would_free_bytes_shared",
                "apply_report.summary.dry_run_equals_real_run",
                "apply_report.summary.apply_twice_changes_nothing",
                "apply_report.summary.differing_tree_kept",
                "apply_report.summary.prune_reclaimed_after_removal",
                "apply_report.agreement_with_probe.judged",
                "apply_report.agreement_with_probe.within_tolerance",
                "apply_report.agreement_with_probe.tolerance_bytes",
                "apply_report.full.classes",
                "apply_report.cheap.classes",
                "apply_report.shared.classes",
                "apply_report.cheap_apply",
                "apply_report.shared_apply",
                "apply_report.refused_classes",
                "apply_report.removal.entries_after_prune",
                "apply_report.removal.project_home_untouched"));
        // MRC-13 (#476): the second mono-repo worktree's build of one target,
        // with the runner's store shared and with it private. Every value is
        // null when the node skipped (mono_repo_build.skipped says so).
        out.addAll(List.of(
                "mono_repo_build.skipped",
                "mono_repo_build.skip_reason",
                "mono_repo_build.runner_version",
                "mono_repo_build.payload_bytes",
                "mono_repo_build.second_worktree_build_df_delta_kib_shared_minus_private",
                "summary.mono_repo_second_worktree_build_df_delta_kib_shared",
                "summary.mono_repo_second_worktree_build_df_delta_kib_private",
                "summary.mono_repo_second_worktree_build_wall_ms_shared",
                "summary.mono_repo_second_worktree_build_wall_ms_private",
                "summary.mono_repo_second_worktree_real_builds_shared"));
        for (String key : List.of("first", "second_shared", "second_private")) {
            String base = "mono_repo_build." + key;
            out.addAll(List.of(base + ".cache_mode", base + ".cache", base + ".real_builds",
                    base + ".output_bytes", base + ".store_in_checkout_bytes",
                    base + ".build.wall_ms", base + ".build.df_delta_kib"));
        }
        for (String key : List.of("second_shared", "second_private")) {
            String base = "mono_repo_build." + key;
            out.addAll(List.of(base + ".provision.wall_ms", base + ".provision.df_delta_kib"));
        }
        // Only the second home has a sibling to be shared with.
        for (String name : AgenticCacheSupport.CLASSES) {
            out.add("worktrees.b.build.census.classes." + name + ".shared_with_sibling_bytes");
        }
        // GOAL-child-home-shares-units, the units row (MRC-29, #518): per child
        // home, unit trees copied, unit directories with their own object store,
        // and the units class's bytes.
        out.add("units.method");
        for (String home : UNIT_ROW_HOMES) {
            for (String field : UNIT_ROW_FIELDS) out.add("units.homes." + home + "." + field);
        }
        for (String key : List.of("a", "b")) {
            for (String field : UNIT_SUMMARY_FIELDS) {
                out.add("summary.worktree_" + key + "_units." + field);
            }
        }
        return List.copyOf(out);
    }

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            Map<String, Object> instrument = AgenticCacheSupport.readFragment(ctx, "instrument");
            Map<String, Object> fixture = AgenticCacheSupport.readFragment(ctx, "fixture");
            Map<String, Object> worktrees = new LinkedHashMap<>();
            Map<String, Object> summary = new LinkedHashMap<>();
            Map<String, Object> description =
                    AgenticCacheSupport.readFragment(ctx, "description-layers");
            Map<String, Object> cloneProfiles =
                    AgenticCacheSupport.readFragment(ctx, "clone-profiles");
            List<String> missingFragments = new ArrayList<>();
            if (description == null) missingFragments.add("description-layers");
            Map<String, Object> sharedStore =
                    AgenticCacheSupport.readFragment(ctx, "shared-store");
            if (sharedStore == null) missingFragments.add("shared-store");
            Map<String, Object> sharedUvNpm =
                    AgenticCacheSupport.readFragment(ctx, "shared-uv-npm");
            if (sharedUvNpm == null) missingFragments.add("shared-uv-npm");
            if (cloneProfiles == null) missingFragments.add("clone-profiles");
            Map<String, Object> applyReport = AgenticCacheSupport.readFragment(ctx, "apply-report");
            if (applyReport == null) missingFragments.add("apply-report");
            Map<String, Object> monoRepoBuild =
                    AgenticCacheSupport.readFragment(ctx, "mono-repo-build");
            if (monoRepoBuild == null) missingFragments.add("mono-repo-build");
            if (instrument == null) missingFragments.add("instrument");
            if (fixture == null) missingFragments.add("fixture");

            long maxIdleSpread = instrument == null ? 0 : num(at(instrument, "idle_noise.spread_kib"));
            for (String key : List.of("a", "b")) {
                Map<String, Object> create =
                        AgenticCacheSupport.readFragment(ctx, "worktree-" + key + "-create");
                Map<String, Object> build =
                        AgenticCacheSupport.readFragment(ctx, "worktree-" + key + "-build");
                if (create == null) missingFragments.add("worktree-" + key + "-create");
                if (build == null) missingFragments.add("worktree-" + key + "-build");
                if (create == null || build == null) continue;

                Map<String, Object> total = new LinkedHashMap<>();
                total.put("wall_ms", num(create.get("wall_ms")) + num(build.get("wall_ms")));
                total.put("df_delta_kib",
                        num(create.get("df_delta_kib")) + num(build.get("df_delta_kib")));
                Map<String, Object> worktree = new LinkedHashMap<>();
                worktree.put("create", create);
                worktree.put("build", build);
                worktree.put("total", total);
                worktrees.put(key, worktree);

                String prefix = "worktree_" + key + "_";
                summary.put(prefix + "create_wall_ms", create.get("wall_ms"));
                summary.put(prefix + "create_df_delta_kib", create.get("df_delta_kib"));
                summary.put(prefix + "build_wall_ms", build.get("wall_ms"));
                summary.put(prefix + "build_df_delta_kib", build.get("df_delta_kib"));
                summary.put(prefix + "total_wall_ms", total.get("wall_ms"));
                summary.put(prefix + "total_df_delta_kib", total.get("df_delta_kib"));
                // Bytes of the finished home backed by no reference: what it
                // cost in blocks of its own, whichever step provisioned them.
                summary.put(prefix + "private_bytes", at(build, "census.total.private_bytes"));
                Map<String, Object> byClass = new LinkedHashMap<>();
                for (String name : AgenticCacheSupport.CLASSES) {
                    byClass.put(name, at(build, "census.classes." + name + ".private_bytes"));
                }
                summary.put(prefix + "private_bytes_by_class", byClass);
                maxIdleSpread = Math.max(maxIdleSpread, num(at(create, "idle_before.spread_kib")));
                maxIdleSpread = Math.max(maxIdleSpread, num(at(build, "idle_before.spread_kib")));
            }
            // The largest movement free space made with this graph idle, across
            // every window sampled in the run: what a delta must exceed to be
            // read as the workload's.
            summary.put("max_idle_spread_kib", maxIdleSpread);
            summary.put("volume_kind", instrument == null ? null : at(instrument, "volume.kind"));
            summary.put("description_layers_exercised",
                    description == null ? null : description.get("layers_exercised"));
            summary.put("description_layers_deciding",
                    description == null ? null : description.get("layers_deciding"));
            summary.put("shared_store_second_home_installs_run",
                    sharedStore == null ? null : sharedStore.get("second_home_installs_run"));
            summary.put("shared_store_second_home_skill_script_private_bytes",
                    sharedStore == null ? null
                            : at(sharedStore, "cost.second_home_cache_private_bytes"));
            summary.put("shared_uv_npm_second_home_took_both_without_an_install",
                    sharedUvNpm == null ? null
                            : sharedUvNpm.get("second_home_took_both_without_an_install"));
            summary.put("shared_uv_npm_second_home_uv_tools_private_bytes",
                    sharedUvNpm == null ? null : at(sharedUvNpm, "cost."
                            + AgenticCacheSupport.CLASS_UV_TOOLS + ".second_home_private_bytes"));
            summary.put("shared_uv_npm_second_home_npm_private_bytes",
                    sharedUvNpm == null ? null : at(sharedUvNpm, "cost."
                            + AgenticCacheSupport.CLASS_NPM + ".second_home_private_bytes"));
            for (String mode : List.of("shared", "private")) {
                String base = "second_" + mode;
                summary.put("mono_repo_second_worktree_build_df_delta_kib_" + mode,
                        monoRepoBuild == null ? null : at(monoRepoBuild, base + ".build.df_delta_kib"));
                summary.put("mono_repo_second_worktree_build_wall_ms_" + mode,
                        monoRepoBuild == null ? null : at(monoRepoBuild, base + ".build.wall_ms"));
            }
            summary.put("mono_repo_second_worktree_real_builds_shared",
                    monoRepoBuild == null ? null : at(monoRepoBuild, "second_shared.real_builds"));
            Map<String, Object> full = new LinkedHashMap<>();
            if (cloneProfiles != null) full.put("clone_profiles", cloneProfiles);
            summary.put("cheap_create_wall_ms", at(full, "clone_profiles.cheap.create.wall_ms"));
            summary.put("cheap_create_df_delta_kib",
                    at(full, "clone_profiles.cheap.create.df_delta_kib"));

            Map<String, Object> units = unitsSection(ctx, worktrees);
            for (String key : List.of("a", "b")) {
                Map<String, Object> row = (Map<String, Object>) at(units, "homes." + key);
                Map<String, Object> brief = new LinkedHashMap<>();
                for (String field : UNIT_SUMMARY_FIELDS) {
                    brief.put(field, row == null ? null : row.get(field));
                }
                summary.put("worktree_" + key + "_units", brief);
            }

            Map<String, Object> method = new LinkedHashMap<>();
            method.put("units", units.get("method"));
            method.put("cli", "the checkout's raw build (./skill-manager), never skt and never "
                    + "a home's pinned shim; wall times include its jbang/JVM start per command");
            method.put("free_space", "sync, then df -kP on the volume holding the run's root, "
                    + "before and after each step. instrument.volume.kind says whether that "
                    + "volume is the run's own (dedicated: handed in through "
                    + "AGENTIC_CACHE_VOLUME, see sources/agentic-cache/volume.sh) or the "
                    + "host's (shared); on a shared volume read every delta against "
                    + "idle_before.spread_kib and summary.max_idle_spread_kib, and never "
                    + "compare readings of different kinds");
            method.put("wall_time", "per CLI command, System.nanoTime around the process; "
                    + "read against cli_floor_ms (the same CLI running --version) and "
                    + "load_average_1m recorded beside it");
            method.put("attribution", "sources/lib/extentprobe.py through classprobe.py: bytes "
                    + "per cache class and how many are backed by the project home, the "
                    + "package cache or the sibling worktree home; answers only for files of "
                    + "at least 4096 bytes (measurable_bytes), never du");
            method.put("create_steps", "home clone, home policy live, home describe --write, "
                    + "home drift --record, sync --skip-mcp, home refresh-plugins, "
                    + "exec --print-env");
            method.put("not_measured", "git worktree add and the project's [worktree] "
                    + "provision hook, which skt ticket new also runs");
            method.put("shared_store", "two worktree homes of their own (shared-a, shared-b) "
                    + "cloned from the project home, each beside a skill-project.toml whose "
                    + "[cache] says skill-script = \"shared\"; home clone, home policy live, "
                    + "sync --skip-mcp, build --all --yes. The store is the run's own "
                    + "(SKILL_MANAGER_SHARED_STORE = <run root>/shared-store). No policy file "
                    + "is edited: the project layer decides; asserted by "
                    + "agentic.cache.shared.store");
            method.put("shared_uv_npm", "two worktree homes of their own (uvnpm-a, uvnpm-b) "
                    + "cloned from the project home, each beside a skill-project.toml whose "
                    + "[cache] says skill-script, uv-tools and npm = \"shared\"; the same four "
                    + "commands as shared_store, on the same store. \"Without an install\" is "
                    + "read from the store (the entries the first home built stand unchanged "
                    + "and the second home holds a live reference to each) and from the second "
                    + "home's command logs; per-class private bytes are recorded and not "
                    + "judged, both trees being mostly files under the probe's 4096 bytes; "
                    + "asserted by agentic.cache.shared.uv.npm");
            method.put("description_layers", "a probe home cloned from the project home; one "
                    + "layer set at a time from least to most specific, each to a different "
                    + "mode, and `cache describe --json` asked which layer decided "
                    + "skill-script. The clone's lazy_artifacts key is removed for the probe "
                    + "(description.clone is the untouched clone); [cache.creation] is written "
                    + "by the node; the mono-repo layer is not exercised until MRC-10");
            method.put("mono_repo_build", "a mono-repo of its own (ac-mono) with one moon "
                    + "target whose output is 32 MiB, installed into a root home of its own; "
                    + "the pinned runner provisioned with `repo provision`; the target built "
                    + "once there, then once in each of two homes cloned from it (a git "
                    + "worktree each), one with the runner store shared and one with "
                    + "`repo provision --cache private`. The reading is the free-space delta "
                    + "and wall time of that one `build <artifact>`; the clone and the "
                    + "provisioning are recorded beside it. Real builds are counted by the "
                    + "build script, not taken from the runner. Skipped, with every value "
                    + "null, when the npm registry is unreachable");
            method.put("thresholds", "none on cost: this graph records. Clause (b) is "
                    + "asserted by agentic.cache.description.layers");

            Map<String, Object> reading = new LinkedHashMap<>();
            reading.put("schema", AgenticCacheSupport.SCHEMA);
            reading.put("graph", AgenticCacheSupport.GRAPH);
            reading.put("run_id", ctx.runId());
            reading.put("recorded_at", Instant.now().toString());
            reading.putAll(AgenticCacheSupport.measuredCommit());
            reading.put("method", method);
            reading.put("summary", summary);
            reading.put("instrument", instrument);
            reading.put("fixture", fixture);
            reading.put("worktrees", worktrees);
            reading.put("description", description);
            reading.put("shared_store", sharedStore);
            reading.put("shared_uv_npm", sharedUvNpm);
            reading.put("clone_profiles", cloneProfiles);
            reading.put("apply_report", applyReport);
            reading.put("mono_repo_build", monoRepoBuild);
            reading.put("units", units);

            List<String> missingFields = new ArrayList<>();
            for (String path : STABLE_FIELDS) {
                if (!present(reading, path)) missingFields.add(path);
            }

            Path dir = AgenticCacheSupport.readingDir(ctx);
            Path json = dir.resolve("reading.json");
            Path markdown = dir.resolve("reading.md");
            Files.writeString(json, JsonMapper.MAPPER.writeValueAsString(reading) + "\n");
            Files.writeString(markdown, missingFragments.isEmpty()
                    ? render(reading)
                    : "# agentic-cache reading\n\nIncomplete: no fragment from "
                            + missingFragments + "\n");

            boolean every_measuring_node_wrote_its_part = missingFragments.isEmpty();
            boolean the_reading_carries_every_stable_field = missingFields.isEmpty();
            boolean pass = every_measuring_node_wrote_its_part
                    && the_reading_carries_every_stable_field;
            NodeResult result = pass
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "missingFragments=" + missingFragments
                            + " missingFields=" + missingFields);
            for (Map.Entry<String, Object> entry : summary.entrySet()) {
                if (entry.getValue() instanceof Number n) result = result.metric(entry.getKey(), n);
            }
            return result
                    .assertion("every_measuring_node_wrote_its_part",
                            every_measuring_node_wrote_its_part)
                    .assertion("the_reading_carries_every_stable_field",
                            the_reading_carries_every_stable_field)
                    .artifact("agentic-cache-reading", json.toString())
                    .artifact("agentic-cache-reading-markdown", markdown.toString())
                    .metric("stableFields", STABLE_FIELDS.size())
                    .publish("reading", json.toString())
                    .log("reading: " + json);
        });
    }

    // ---------------------------------------------------------------- units

    /**
     * The units row for every home of the run that still stands (the
     * tear-down node runs after this one). Private bytes of the units class
     * are the extent probe's, from the build census, for the two worktree
     * homes; the probe was not run over the other homes, so theirs are null.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> unitsSection(com.hayden.testgraphsdk.sdk.NodeContext ctx,
                                                    Map<String, Object> worktrees)
            throws java.io.IOException {
        Path root = AgenticCacheSupport.root(ctx);
        Map<String, Path> stores = new LinkedHashMap<>();
        stores.put("project", AgenticCacheSupport.storeOf(AgenticCacheSupport.projectWorkspace(ctx)));
        stores.put("a", AgenticCacheSupport.storeOf(AgenticCacheSupport.worktreeWorkspace(ctx, "a")));
        stores.put("b", AgenticCacheSupport.storeOf(AgenticCacheSupport.worktreeWorkspace(ctx, "b")));
        Path mono = root.resolve("mono");
        stores.put("mono_root", AgenticCacheSupport.storeOf(mono.resolve("root")));
        stores.put("mono_wt_shared", AgenticCacheSupport.storeOf(mono.resolve("wt-shared")));
        stores.put("mono_wt_private", AgenticCacheSupport.storeOf(mono.resolve("wt-private")));
        Map<String, Object> homes = new LinkedHashMap<>();
        for (Map.Entry<String, Path> entry : stores.entrySet()) {
            Map<String, Object> row;
            if (Files.isDirectory(entry.getValue())) {
                row = AgenticCacheSupport.unitsRow(entry.getValue());
            } else {
                row = new LinkedHashMap<>();
                for (String field : UNIT_ROW_FIELDS) row.put(field, null);
                row.put("home", entry.getValue().toString());
                row.put("absent", true);
            }
            Object privateBytes = worktrees.containsKey(entry.getKey())
                    ? at((Map<String, Object>) worktrees.get(entry.getKey()),
                            "build.census.classes." + AgenticCacheSupport.CLASS_UNITS + ".private_bytes")
                    : null;
            row.put("private_bytes", privateBytes);
            homes.put(entry.getKey(), row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("method", "per home, each directory under skills/, plugins/, docs/, harnesses/ "
                + "and repos/: a symlink is linked; a .git FILE is a worktree of a repo store "
                + "elsewhere; a .git DIRECTORY is its own object store and a copied tree; no "
                + ".git is a copied tree. unit_trees_copied = own_object_stores + plain copies. "
                + "apparent_bytes sums regular-file sizes (never du); private_bytes is the "
                + "extent probe's units class from the build census (files >= 4096 bytes "
                + "only), null where the probe was not run. Read after every measuring node, "
                + "before tear-down; the homes are as the graph left them");
        out.put("homes", homes);
        return out;
    }

    // ---------------------------------------------------------------- paths

    /** The value at a dotted path, or null when any segment is absent. */
    @SuppressWarnings("unchecked")
    private static Object at(Map<String, Object> root, String path) {
        Object current = root;
        for (String segment : path.split("\\.")) {
            if (!(current instanceof Map)) return null;
            current = ((Map<String, Object>) current).get(segment);
        }
        return current;
    }

    /**
     * Whether the KEY at a dotted path exists. A null value is a present field
     * — {@code shared_with_sibling_bytes} is null for a home with no sibling —
     * so this asks about the key, not the value.
     */
    @SuppressWarnings("unchecked")
    private static boolean present(Map<String, Object> root, String path) {
        Object current = root;
        String[] segments = path.split("\\.");
        for (int i = 0; i < segments.length; i++) {
            if (!(current instanceof Map)) return false;
            Map<String, Object> map = (Map<String, Object>) current;
            if (!map.containsKey(segments[i])) return false;
            current = map.get(segments[i]);
        }
        return true;
    }

    private static long num(Object value) {
        return AgenticCacheSupport.number(value);
    }

    // ------------------------------------------------------------- markdown

    @SuppressWarnings("unchecked")
    private static String render(Map<String, Object> reading) {
        StringBuilder md = new StringBuilder();
        md.append("# agentic-cache reading\n\n");
        md.append("- schema: `").append(reading.get("schema")).append("`\n");
        md.append("- run: `").append(reading.get("run_id")).append("`, recorded ")
                .append(reading.get("recorded_at")).append("\n");
        md.append("- commit: `").append(reading.get("commit")).append("`")
                .append(Boolean.TRUE.equals(reading.get("dirty")) ? " (working tree dirty)" : "")
                .append("\n");
        md.append("- platform: ").append(at(reading, "instrument.platform.os")).append(" ")
                .append(at(reading, "instrument.platform.arch")).append(", ")
                .append(at(reading, "instrument.platform.filesystem")).append("\n\n");

        md.append("## Instrument\n\n");
        md.append("| Reading | Value |\n| --- | --- |\n");
        md.append("| Measuring volume | ").append(at(reading, "instrument.volume.kind"))
                .append(" |\n");
        md.append("| Load average (1 m) at start | ")
                .append(at(reading, "instrument.load_average_1m")).append(" |\n");
        md.append("| Host volume idle noise, same window: spread | ")
                .append(kib(at(reading, "instrument.host_idle_noise.spread_kib")))
                .append(" |\n");
        md.append("| Idle noise, 10 samples 1 s apart: spread | ")
                .append(kib(at(reading, "instrument.idle_noise.spread_kib"))).append(" |\n");
        md.append("| Idle noise: drift (positive = host consumed) | ")
                .append(kib(at(reading, "instrument.idle_noise.drift_kib"))).append(" |\n");
        md.append("| Largest idle spread in any window of the run | ")
                .append(kib(at(reading, "summary.max_idle_spread_kib"))).append(" |\n");
        md.append("| Known write | ")
                .append(kib(at(reading, "instrument.calibration.written_kib"))).append(" |\n");
        md.append("| Free-space delta for the known write | ")
                .append(kib(at(reading, "instrument.calibration.df_delta_kib"))).append(" |\n");
        md.append("| Given back on deleting it | ")
                .append(kib(at(reading, "instrument.calibration.reclaimed_on_delete_kib")))
                .append(" |\n");
        md.append("| Probe controls (hard link shared / byte copy unshared) | ")
                .append(at(reading, "instrument.controls.hardlink_seen_shared")).append(" / ")
                .append(at(reading, "instrument.controls.bytecopy_seen_unshared")).append(" |\n\n");

        md.append("## Project home (the fixture; cold package cache)\n\n");
        md.append("Built in ").append(ms(at(reading, "fixture.project_home.wall_ms")))
                .append(", free-space delta ")
                .append(kib(at(reading, "fixture.project_home.df_delta_kib"))).append(".\n\n");
        md.append(censusTable((Map<String, Object>) at(reading, "fixture.project_home.census"),
                false));

        for (String key : List.of("a", "b")) {
            String wt = "worktrees." + key;
            md.append("\n## Worktree home ").append(key.toUpperCase(Locale.ROOT)).append("\n\n");
            md.append("| Phase | Wall time | Free-space delta | Idle spread just before |\n");
            md.append("| --- | --- | --- | --- |\n");
            md.append("| create | ").append(ms(at(reading, wt + ".create.wall_ms"))).append(" | ")
                    .append(kib(at(reading, wt + ".create.df_delta_kib"))).append(" | ")
                    .append(kib(at(reading, wt + ".create.idle_before.spread_kib")))
                    .append(" |\n");
            md.append("| build every declared artifact | ")
                    .append(ms(at(reading, wt + ".build.wall_ms"))).append(" | ")
                    .append(kib(at(reading, wt + ".build.df_delta_kib"))).append(" | ")
                    .append(kib(at(reading, wt + ".build.idle_before.spread_kib")))
                    .append(" |\n");
            md.append("| total | ").append(ms(at(reading, wt + ".total.wall_ms"))).append(" | ")
                    .append(kib(at(reading, wt + ".total.df_delta_kib"))).append(" | |\n\n");

            md.append("CLI floor (`--version`) ")
                    .append(ms(at(reading, wt + ".create.cli_floor_ms")))
                    .append("; load average (1 m) ")
                    .append(at(reading, wt + ".create.load_average_1m")).append(".\n\n");
            md.append("Create, per step:\n\n| Step | Exit | Wall time | Free-space delta |\n");
            md.append("| --- | --- | --- | --- |\n");
            Object steps = at(reading, wt + ".create.steps");
            if (steps instanceof List<?> list) {
                for (Object each : list) {
                    Map<String, Object> step = (Map<String, Object>) each;
                    md.append("| ").append(step.get("name")).append(" | ")
                            .append(step.get("exit")).append(" | ")
                            .append(ms(step.get("wall_ms"))).append(" | ")
                            .append(kib(step.get("df_delta_kib"))).append(" |\n");
                }
            }
            md.append("\nProvisioned class directories right after `home clone`: ")
                    .append(at(reading, wt + ".create.provisioned_class_dirs_after_clone"))
                    .append("; after every create step: ")
                    .append(at(reading, wt + ".create.provisioned_class_dirs"))
                    .append("; every declared artifact already built by create: ")
                    .append(at(reading, wt + ".create.every_declared_artifact_built"))
                    .append(".\n\n");

            md.append("Create, growth per class after the clone (the later create steps):\n\n");
            md.append(growthTable(
                    (Map<String, Object>) at(reading, wt + ".create.growth_after_clone")));
            md.append("\nBuild, growth per class (after `build --all` minus after create):\n\n");
            md.append(growthTable((Map<String, Object>) at(reading, wt + ".build.growth")));
            md.append("\nThe home after the build:\n\n");
            md.append(censusTable((Map<String, Object>) at(reading, wt + ".build.census"), true));
            md.append("\n`home verify` after the build exited ")
                    .append(at(reading, wt + ".build.home_verify_exit")).append(".\n");
        }

        md.append("\n## Clone under a cache profile (MRC-8)\n\n");
        md.append("| Reading | Value |\n| --- | --- |\n");
        for (String[] row : new String[][] {
                {"Create a `cheap` worktree home, wall time (ms)", "clone_profiles.cheap.create.wall_ms"},
                {"Create a `cheap` worktree home, free-space delta (KiB)",
                        "clone_profiles.cheap.create.df_delta_kib"},
                {"The full home of this run, wall time (ms)",
                        "clone_profiles.cheap.create.full_home_wall_ms"},
                {"The full home of this run, free-space delta (KiB)",
                        "clone_profiles.cheap.create.full_home_df_delta_kib"},
                {"Classes the create's sync left alone", "clone_profiles.cheap.create.deferred_classes"},
                {"Per-class shape under `cheap`", "clone_profiles.cheap.class_shape"},
                {"Every declared artifact resolves, nothing built",
                        "clone_profiles.cheap.every_declared_artifact_resolves"},
                {"A write through a link is refused", "clone_profiles.cheap.write_through_link_refused"},
                {"The refused write changed neither home",
                        "clone_profiles.cheap.refused_write_changed_neither_home"},
                {"`home verify` exit under `cheap`", "clone_profiles.cheap.home_verify_exit"},
                {"Per-class shape under `full`", "clone_profiles.full.class_shape"},
                {"`full` reproduces the plain clone's shape", "clone_profiles.full.shape_matches_baseline"},
                {"The project layer decides in a fresh clone",
                        "clone_profiles.project_decides.project_layer_decides"},
                {"`lazy_artifacts` a fresh clone declares",
                        "clone_profiles.project_decides.lazy_artifacts_declared"}}) {
            md.append("| ").append(row[0]).append(" | `").append(at(reading, row[1])).append("` |\n");
        }

        md.append("\n## An existing home moved with `cache apply` (MRC-11)\n\n");
        md.append("| Reading | Value |\n| --- | --- |\n");
        for (String[] row : new String[][] {
                {"`cache report` measures private bytes", "apply_report.summary.measured"},
                {"skill-script private bytes, `full` and built",
                        "apply_report.summary.skill_script_private_bytes_full"},
                {"skill-script private bytes, after `cache apply` to `cheap`",
                        "apply_report.summary.skill_script_private_bytes_cheap"},
                {"skill-script private bytes, after `cache apply` to shared",
                        "apply_report.summary.skill_script_private_bytes_shared"},
                {"Removing the home would free (bytes), `full`",
                        "apply_report.summary.home_would_free_bytes_full"},
                {"Removing the home would free (bytes), `cheap`",
                        "apply_report.summary.home_would_free_bytes_cheap"},
                {"Removing the home would free (bytes), shared",
                        "apply_report.summary.home_would_free_bytes_shared"},
                {"Report agrees with the extent probe", "apply_report.agreement_with_probe.within_tolerance"},
                {"Tolerance of that comparison (bytes)", "apply_report.agreement_with_probe.tolerance_bytes"},
                {"Dry run lists the real run's steps", "apply_report.summary.dry_run_equals_real_run"},
                {"A second apply changes nothing", "apply_report.summary.apply_twice_changes_nothing"},
                {"A tree that differs from its entry is kept", "apply_report.summary.differing_tree_kept"},
                {"Classes `cache apply` refused, with the reason", "apply_report.refused_classes"},
                {"Store entries left after the home was deleted and the store pruned",
                        "apply_report.removal.entries_after_prune"}}) {
            md.append("| ").append(row[0]).append(" | `").append(at(reading, row[1])).append("` |\n");
        }

        md.append("\n## Cache description: which layer decided (clause b)\n\n");
        md.append("Probe class `").append(at(reading, "description.probe_class"))
                .append("`. Layers exercised: ").append(at(reading, "description.layers_exercised"))
                .append("; deciding as declared: ").append(at(reading, "description.layers_deciding"))
                .append(".\n\n");
        md.append("| Layer set (most specific) | Exercised | Expected mode | Mode | Decided by | Decides |\n");
        md.append("| --- | --- | --- | --- | --- | --- |\n");
        for (String layer : AgenticCacheSupport.DESCRIPTION_LAYERS) {
            String base = "description.layers." + layer;
            md.append("| ").append(layer).append(" | ").append(at(reading, base + ".exercised"))
                    .append(" | ").append(at(reading, base + ".expected_mode"))
                    .append(" | ").append(at(reading, base + ".mode"))
                    .append(" | ").append(at(reading, base + ".decided_by"))
                    .append(" | ").append(at(reading, base + ".decides")).append(" |\n");
        }
        md.append("\n`cache set` replaces the creation-time choice: ")
                .append(at(reading, "description.cache_set_replaces_the_creation_choice"))
                .append("; a mode the class cannot honour is refused: ")
                .append(at(reading, "description.unhonourable_mode_refused"))
                .append("; profile `full` is every class private: ")
                .append(at(reading, "description.profile_full_every_class_private"))
                .append("; changing the description moved nothing: ")
                .append(at(reading, "description.description_change_moved_nothing"))
                .append(".\n\nAn untouched clone (lazy_artifacts declared: ")
                .append(at(reading, "description.clone.lazy_artifacts_declared"))
                .append(") resolves to: ").append(at(reading, "description.clone.classes"))
                .append("\n");

        md.append("\n## Shared store: skill-script in mode shared (clause a)\n\n");
        md.append("Two more worktree homes from the same project home, the project layer saying ")
                .append("`skill-script = \"shared\"`; store `")
                .append(at(reading, "shared_store.store")).append("`, ")
                .append(at(reading, "shared_store.entries")).append(" entries.\n\n");
        md.append("| Home | Mode | Decided by | Install scripts run | Wall ms | Free-space delta KiB | Every artifact built |\n");
        md.append("| --- | --- | --- | --- | --- | --- | --- |\n");
        for (String key : List.of("a", "b")) {
            String home = "shared_store.homes." + key;
            md.append("| shared-").append(key)
                    .append(" | ").append(at(reading, home + ".skill_script_mode"))
                    .append(" | ").append(at(reading, home + ".skill_script_decided_by"))
                    .append(" | ").append(at(reading, home + ".skill_script_installs_run"))
                    .append(" | ").append(at(reading, home + ".wall_ms"))
                    .append(" | ").append(at(reading, home + ".df_delta_kib"))
                    .append(" | ").append(at(reading, home + ".every_declared_artifact_built"))
                    .append(" |\n");
        }
        md.append("\nSecond home, `cache/`: ")
                .append(at(reading, "shared_store.cost.second_home_cache_measurable_bytes"))
                .append(" measurable bytes, ")
                .append(at(reading, "shared_store.cost.second_home_cache_shared_with_first_home_bytes"))
                .append(" backed by the first home, ")
                .append(at(reading, "shared_store.cost.second_home_cache_shared_with_store_bytes"))
                .append(" by the store, ")
                .append(at(reading, "shared_store.cost.second_home_cache_private_bytes"))
                .append(" by neither. The same class under profile full: ")
                .append(at(reading, "shared_store.cost.profile_full_second_home_skill_script_private_bytes"))
                .append(" private bytes. The near-zero bound was asserted: ")
                .append(at(reading, "shared_store.cost.cost_assertion_applies"))
                .append(" (it applies where a JDK copy shares blocks on this volume). ")
                .append("The profile-full homes wrote nothing to the store: ")
                .append(at(reading, "shared_store.profile_full_wrote_nothing_to_the_store"))
                .append(".\n");

        md.append("\n## Shared store: uv-tools and npm in mode shared (clause a)\n\n");
        md.append("Two more worktree homes, the project layer saying `skill-script`, `uv-tools` ")
                .append("and `npm` are `shared`. The second home took both without an install: ")
                .append(at(reading, "shared_uv_npm.second_home_took_both_without_an_install"))
                .append(" (the first home's log shows the installs: ")
                .append(at(reading, "shared_uv_npm.first_home_log_shows_installs"))
                .append("; the second home's names one: ")
                .append(at(reading, "shared_uv_npm.second_home_log_names_an_install"))
                .append("). The uv tool runs from the second home: ")
                .append(at(reading, "shared_uv_npm.uv_tool_runs_from_second_home"))
                .append("; the npm tool: ")
                .append(at(reading, "shared_uv_npm.npm_tool_runs_from_second_home"))
                .append(". Its lock rows carry the project home's install fingerprints: ")
                .append(at(reading, "shared_uv_npm.lock_rows_read_as_a_private_installs"))
                .append(".\n\n");
        md.append("| Class | Entries after first / second home | Second home holds a live reference | Measurable bytes | Backed by first home | Backed by store | Private | Private under profile full |\n");
        md.append("| --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (String cls : List.of(AgenticCacheSupport.CLASS_UV_TOOLS, AgenticCacheSupport.CLASS_NPM)) {
            String entries = "shared_uv_npm.classes." + cls;
            String cost = "shared_uv_npm.cost." + cls;
            md.append("| ").append(cls)
                    .append(" | ").append(at(reading, entries + ".entries_after_first_home"))
                    .append(" / ").append(at(reading, entries + ".entries_after_second_home"))
                    .append(" | ").append(at(reading, entries + ".second_home_holds_a_live_reference"))
                    .append(" | ").append(at(reading, cost + ".second_home_measurable_bytes"))
                    .append(" | ").append(at(reading, cost + ".second_home_shared_with_first_home_bytes"))
                    .append(" | ").append(at(reading, cost + ".second_home_shared_with_store_bytes"))
                    .append(" | ").append(at(reading, cost + ".second_home_private_bytes"))
                    .append(" | ").append(at(reading, cost + ".profile_full_second_home_private_bytes"))
                    .append(" |\n");
        }

        md.append("\n## Mono-repo build: the second worktree, store shared against private\n\n");
        if (Boolean.TRUE.equals(at(reading, "mono_repo_build.skipped"))) {
            md.append("Skipped: ").append(at(reading, "mono_repo_build.skip_reason")).append("\n");
        } else {
            md.append("One target with a ").append(bytes(at(reading, "mono_repo_build.payload_bytes")))
                    .append(" output, runner moon ")
                    .append(at(reading, "mono_repo_build.runner_version")).append(".\n\n");
            md.append("| Build | Store mode | Runner said | Real builds | Wall ms | Free-space delta KiB | Store bytes in the checkout |\n");
            md.append("| --- | --- | --- | --- | --- | --- | --- |\n");
            for (String key : List.of("first", "second_shared", "second_private")) {
                String base = "mono_repo_build." + key;
                md.append("| ").append(key).append(" | ").append(at(reading, base + ".cache_mode"))
                        .append(" | ").append(at(reading, base + ".cache"))
                        .append(" | ").append(at(reading, base + ".real_builds"))
                        .append(" | ").append(at(reading, base + ".build.wall_ms"))
                        .append(" | ").append(at(reading, base + ".build.df_delta_kib"))
                        .append(" | ").append(at(reading, base + ".store_in_checkout_bytes")).append(" |\n");
            }
            md.append("\nShared minus private, free-space delta of the second worktree's build: ")
                    .append(at(reading, "mono_repo_build.second_worktree_build_df_delta_kib_shared_minus_private"))
                    .append(" KiB. Provisioning the runner into each second home is separate: ")
                    .append(at(reading, "mono_repo_build.second_shared.provision.df_delta_kib"))
                    .append(" KiB (shared), ")
                    .append(at(reading, "mono_repo_build.second_private.provision.df_delta_kib"))
                    .append(" KiB (private).\n");
        }

        md.append("\n## Units per home (MRC-29)\n\n");
        md.append("| Home | Unit dirs | Trees copied | Own object stores | Worktrees | Linked "
                + "| Apparent bytes | Object-store bytes | Private bytes (probe) |\n");
        md.append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (String home : UNIT_ROW_HOMES) {
            String base = "units.homes." + home + ".";
            md.append("| ").append(home);
            for (String field : UNIT_ROW_FIELDS) md.append(" | ").append(at(reading, base + field));
            md.append(" |\n");
        }

        md.append("\n## Method\n\n");
        Map<String, Object> method = (Map<String, Object>) reading.get("method");
        for (Map.Entry<String, Object> entry : method.entrySet()) {
            md.append("- **").append(entry.getKey()).append("**: ").append(entry.getValue())
                    .append("\n");
        }
        return md.toString();
    }

    @SuppressWarnings("unchecked")
    private static String growthTable(Map<String, Object> growth) {
        StringBuilder md = new StringBuilder();
        md.append("| Class | Files | Apparent | Private (backed by no reference) |\n");
        md.append("| --- | --- | --- | --- |\n");
        List<String> rows = new ArrayList<>(AgenticCacheSupport.CLASSES);
        rows.add("total");
        for (String name : rows) {
            Map<String, Object> g = (Map<String, Object>) growth.get(name);
            md.append("| ").append(name).append(" | ").append(g.get("files")).append(" | ")
                    .append(bytes(g.get("apparent_bytes"))).append(" | ")
                    .append(bytes(g.get("private_bytes"))).append(" |\n");
        }
        return md.toString();
    }

    @SuppressWarnings("unchecked")
    private static String censusTable(Map<String, Object> census, boolean worktree) {
        StringBuilder md = new StringBuilder();
        md.append("| Class | Files | Apparent | Measurable | ");
        if (worktree) md.append("Shared with project | ");
        md.append("Shared with package cache | ");
        if (worktree) md.append("Shared with sibling | ");
        md.append("Private |\n| --- | --- | --- | --- | --- | ");
        if (worktree) md.append("--- | --- | ");
        md.append("--- |\n");
        Map<String, Object> classes = (Map<String, Object>) census.get("classes");
        List<String> rows = new ArrayList<>(AgenticCacheSupport.CLASSES);
        rows.add("total");
        for (String name : rows) {
            Map<String, Object> c = (Map<String, Object>) ("total".equals(name)
                    ? census.get("total") : classes.get(name));
            md.append("| ").append(name).append(" | ").append(c.get("files")).append(" | ")
                    .append(bytes(c.get("apparent_bytes"))).append(" | ")
                    .append(bytes(c.get("measurable_bytes"))).append(" | ");
            if (worktree) md.append(bytes(c.get("shared_with_project_bytes"))).append(" | ");
            md.append(bytes(c.get("shared_with_package_cache_bytes"))).append(" | ");
            if (worktree) md.append(bytes(c.get("shared_with_sibling_bytes"))).append(" | ");
            md.append(bytes(c.get("private_bytes"))).append(" |\n");
        }
        return md.toString();
    }

    private static String kib(Object value) {
        if (!(value instanceof Number n)) return "n/a";
        return String.format(Locale.ROOT, "%,d KiB (%.1f MiB)", n.longValue(),
                n.longValue() / 1024.0);
    }

    private static String bytes(Object value) {
        if (!(value instanceof Number n)) return "n/a";
        return String.format(Locale.ROOT, "%,d (%.1f MiB)", n.longValue(),
                n.longValue() / (1024.0 * 1024.0));
    }

    private static String ms(Object value) {
        if (!(value instanceof Number n)) return "n/a";
        return String.format(Locale.ROOT, "%,d ms", n.longValue());
    }
}
