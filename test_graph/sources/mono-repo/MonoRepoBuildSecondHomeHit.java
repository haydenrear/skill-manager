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
 * MRC-13 (#476), {@code CheckoutsOfOneRepositoryShareTheRunnerStore}: <b>a
 * second worktree home takes the target's outputs from the first one's store
 * without rebuilding</b>.
 *
 * <p>The second home is the one {@code mono.repo.worktree.home} cloned: its
 * checkout is a git worktree of the root's primary clone, at the same commit,
 * and nothing was ever built in it. After it provisions the runner and builds
 * the same target:
 *
 * <ul>
 *   <li>the build script did not run again (the count of real builds across
 *       every home is still one);</li>
 *   <li>the output is in this checkout anyway;</li>
 *   <li>this home's run log says {@code hit}, under the hash the first home's
 *       build was stored under;</li>
 *   <li>this checkout holds no store of its own, and the shared store gained
 *       no entry.</li>
 * </ul>
 *
 * <p>Left in mode {@code shared}, with the output restored, for the two mode
 * nodes after it.
 */
public class MonoRepoBuildSecondHomeHit {
    static final String ID = "mono.repo.build.second.home.hit";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn(MonoRepoBuildSupport.FIRST)
            .tags("mono-repo", "build", "runner", "worktree")
            .sideEffects("fs:tmp", "net:external")
            .timeout("600s")
            // Not replayable: its control is a second checkout nothing was built in.
            .rerun(false)
            .output("skipped", "string")
            .output("skipReason", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String skip = MonoRepoBuildSupport.upstreamSkip(ctx);
            if (skip != null) return MonoRepoBuildSupport.skipped(ID, skip);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String firstHash = ctx.get(MonoRepoBuildSupport.FIRST, "hash").orElse(null);
            String storeRaw = ctx.get(MonoRepoBuildSupport.PROVISIONED, "store").orElse(null);
            if (scratch == null || firstHash == null || storeRaw == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path store = Path.of(storeRaw);
            String child = MonoRepoBuildSupport.childHome(scratch).toString();
            Path worktree = Path.of(child).resolve("repos").resolve(MonoRepoSupport.REPO);
            Path realBuilds = MonoRepoBuildSupport.realBuilds(scratch);

            boolean controlNeverBuiltHere = MonoRepoSupport.isLinkedWorktree(worktree)
                    && !Files.exists(worktree.resolve(MonoRepoBuildSupport.OUTPUT))
                    && MonoRepoBuildSupport.lines(realBuilds) == 1;
            int entriesBefore = MonoRepoBuildSupport.storeEntries(store);

            ProcessRecord provision = MonoRepoBuildSupport.sm(ctx, "provision", child, scratch,
                    "repo", "provision", MonoRepoSupport.REPO);
            if (provision.exitCode() != 0) {
                String why = MonoRepoBuildSupport.whyUnreachable(MonoRepoSupport.log(ctx, "provision"));
                if (why != null) return MonoRepoBuildSupport.skipped(ID, why).process(provision);
            }
            JsonNode show = MonoRepoBuildSupport.show(ctx, "show-before", child, scratch);
            JsonNode cache = show == null ? MonoRepoSupport.JSON.missingNode() : show.path("build").path("cache");
            boolean sharesThePrimarysStore = "shared".equals(cache.path("mode").asText())
                    && cache.path("linked_worktree").asBoolean(false)
                    && store.equals(Path.of(cache.path("store").asText("/nonexistent")));
            Path runLog = Path.of(show == null ? "/nonexistent" : show.path("build").path("run_log").asText("/nonexistent"));
            boolean ownRunLog = runLog.startsWith(Path.of(child));

            ProcessRecord build = MonoRepoBuildSupport.sm(ctx, "build", child, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");

            boolean noRealBuild = MonoRepoBuildSupport.lines(realBuilds) == 1;
            boolean outputRestored = Files.isExecutable(worktree.resolve(MonoRepoBuildSupport.OUTPUT));
            JsonNode line = MonoRepoBuildSupport.lastRun(runLog);
            boolean logSaysHit = "hit".equals(MonoRepoBuildSupport.cacheOf(line, MonoRepoBuildSupport.TARGET))
                    && firstHash.equals(MonoRepoBuildSupport.hashOf(line, MonoRepoBuildSupport.TARGET))
                    && line.path("exit_code").asInt(-1) == 0;
            boolean noStoreOfItsOwn = MonoRepoBuildSupport.holdsNoStore(worktree);
            boolean storeGainedNothing = MonoRepoBuildSupport.storeEntries(store) == entriesBefore;

            JsonNode after = MonoRepoBuildSupport.show(ctx, "show-after", child, scratch);
            JsonNode target = MonoRepoBuildSupport.target(after, MonoRepoBuildSupport.TARGET);
            boolean showReportsTheHit = "passed".equals(target.path("state").asText())
                    && "hit".equals(target.path("last_run").path("cache").asText())
                    && firstHash.equals(target.path("last_run").path("hash").asText());

            MonoRepoSupport.git(ctx, "status", worktree, "status", "--porcelain");
            boolean checkoutStillClean = MonoRepoSupport.log(ctx, "status").isBlank();

            boolean pass = controlNeverBuiltHere && provision.exitCode() == 0 && sharesThePrimarysStore
                    && ownRunLog && build.exitCode() == 0 && noRealBuild && outputRestored && logSaysHit
                    && noStoreOfItsOwn && storeGainedNothing && showReportsTheHit && checkoutStillClean;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "provision rc=" + provision.exitCode() + " build rc=" + build.exitCode()
                            + " real builds=" + MonoRepoBuildSupport.lines(realBuilds) + " line=" + line))
                    .process(provision).process(build)
                    .assertion("control_never_built_in_the_second_checkout", controlNeverBuiltHere)
                    .assertion("repo_provision_exits_zero", provision.exitCode() == 0)
                    .assertion("second_home_reads_the_primary_checkouts_store", sharesThePrimarysStore)
                    .assertion("second_home_has_its_own_run_log", ownRunLog)
                    .assertion("build_exits_zero", build.exitCode() == 0)
                    .assertion("build_script_did_not_run_again", noRealBuild)
                    .assertion("output_restored_into_the_second_checkout", outputRestored)
                    .assertion("run_log_says_hit_under_the_first_homes_hash", logSaysHit)
                    .assertion("second_checkout_holds_no_store_of_its_own", noStoreOfItsOwn)
                    .assertion("shared_store_gained_no_entry", storeGainedNothing)
                    .assertion("repo_show_reports_the_hit", showReportsTheHit)
                    .assertion("second_checkout_has_no_uncommitted_change", checkoutStillClean)
                    .publish("skipped", "false")
                    .publish("skipReason", "");
        });
    }
}
