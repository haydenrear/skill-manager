///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoBuildSupport.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * MRC-13 (#476), {@code RunRepoBuildTask}: <b>a target is built in one
 * worktree home</b>, through {@code skill-manager build <artifact>}, which
 * hands the decision and the work to the pinned runner.
 *
 * <p>The home is the root home, which holds the primary clone. Read back from
 * disk and from the run log, not from the command's own report: the build
 * script really ran once, the output is in the checkout, the run log
 * {@code repo show --json} names has one more line and that line says
 * {@code miss} with the runner's input hash, the store holds an entry, and
 * {@code repo show --json} reports that hash as the target's last run.
 */
public class MonoRepoBuildFirstHome {
    static final String ID = MonoRepoBuildSupport.FIRST;

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn(MonoRepoBuildSupport.PROVISIONED)
            .tags("mono-repo", "build", "runner")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: its control is a store, a run log and a checkout nothing was built in.
            .rerun(false)
            .output("skipped", "string")
            .output("skipReason", "string")
            .output("hash", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String skip = MonoRepoBuildSupport.upstreamSkip(ctx);
            if (skip != null) return MonoRepoBuildSupport.skipped(ID, skip);
            String home = ctx.get("env.prepared", "home").orElse(null);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String primaryRaw = ctx.get("mono.repo.installed", "checkout").orElse(null);
            String runLogRaw = ctx.get(MonoRepoBuildSupport.PROVISIONED, "runLog").orElse(null);
            String storeRaw = ctx.get(MonoRepoBuildSupport.PROVISIONED, "store").orElse(null);
            if (home == null || scratch == null || primaryRaw == null || runLogRaw == null || storeRaw == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path primary = Path.of(primaryRaw);
            Path runLog = Path.of(runLogRaw);
            Path store = Path.of(storeRaw);
            Path realBuilds = MonoRepoBuildSupport.realBuilds(scratch);

            boolean controlNothingBuiltYet = MonoRepoBuildSupport.lines(realBuilds) == 0
                    && !Files.exists(primary.resolve(MonoRepoBuildSupport.OUTPUT))
                    && MonoRepoBuildSupport.lines(runLog) == 0
                    && MonoRepoBuildSupport.storeEntries(store) == 0;

            ProcessRecord build = MonoRepoBuildSupport.sm(ctx, "build", home, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");

            boolean reallyBuiltOnce = MonoRepoBuildSupport.lines(realBuilds) == 1;
            boolean outputInTheCheckout = Files.isExecutable(primary.resolve(MonoRepoBuildSupport.OUTPUT));
            JsonNode line = MonoRepoBuildSupport.lastRun(runLog);
            String hash = MonoRepoBuildSupport.hashOf(line, MonoRepoBuildSupport.TARGET);
            boolean oneLogLineSayingMiss = MonoRepoBuildSupport.lines(runLog) == 1
                    && line.path("schema").asInt(0) == 1
                    && "skill-manager build".equals(line.path("door").asText())
                    && MonoRepoSupport.REPO.equals(line.path("repo").asText())
                    && "shared".equals(line.path("cache_mode").asText())
                    && line.path("exit_code").asInt(-1) == 0
                    && "miss".equals(MonoRepoBuildSupport.cacheOf(line, MonoRepoBuildSupport.TARGET))
                    && hash.matches("[0-9a-f]{64}");
            boolean storeHoldsAnEntry = MonoRepoBuildSupport.storeEntries(store) >= 1;

            JsonNode show = MonoRepoBuildSupport.show(ctx, "show", home, scratch);
            JsonNode target = MonoRepoBuildSupport.target(show, MonoRepoBuildSupport.TARGET);
            boolean showReportsTheRun = "passed".equals(target.path("state").asText())
                    && hash.equals(target.path("last_run").path("hash").asText())
                    && "miss".equals(target.path("last_run").path("cache").asText())
                    && target.path("last_run").path("store_holds").asBoolean(false);

            boolean pass = controlNothingBuiltYet && build.exitCode() == 0 && reallyBuiltOnce
                    && outputInTheCheckout && oneLogLineSayingMiss && storeHoldsAnEntry && showReportsTheRun;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "build rc=" + build.exitCode() + " real builds="
                            + MonoRepoBuildSupport.lines(realBuilds) + " line=" + line + " target=" + target))
                    .process(build)
                    .assertion("control_nothing_built_yet", controlNothingBuiltYet)
                    .assertion("build_exits_zero", build.exitCode() == 0)
                    .assertion("build_script_ran_once", reallyBuiltOnce)
                    .assertion("output_is_in_the_checkout", outputInTheCheckout)
                    .assertion("run_log_has_one_line_saying_miss_with_the_runners_hash", oneLogLineSayingMiss)
                    .assertion("store_holds_an_entry", storeHoldsAnEntry)
                    .assertion("repo_show_reports_the_last_run", showReportsTheRun)
                    .publish("skipped", "false")
                    .publish("skipReason", "")
                    .publish("hash", hash);
        });
    }
}
