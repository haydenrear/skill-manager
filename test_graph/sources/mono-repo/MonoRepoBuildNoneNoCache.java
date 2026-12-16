///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoBuildSupport.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Path;

/**
 * MRC-13 (#476), cache mode {@code none}: <b>the runner caches nothing</b>.
 *
 * <p>In the second worktree home, at the key the shared store HOLDS (the
 * node before this one reverted its edit), {@code repo provision --cache
 * none} states the mode. The same target is then built twice. Both are real
 * builds ({@code miss}, two more lines in the real-build count) although a
 * stored entry for that very key exists, and the store gains nothing.
 *
 * <p>The control is the last step: the mode goes back to {@code shared}, and
 * the same build of the same key is a {@code hit} with no real build. So what
 * made the two builds real was the mode and nothing about the key.
 */
public class MonoRepoBuildNoneNoCache {
    static final String ID = "mono.repo.build.none.no.cache";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.build.link.read.only")
            .tags("mono-repo", "build", "runner", "cache-mode")
            .sideEffects("fs:tmp")
            .timeout("300s")
            .output("skipped", "string")
            .output("skipReason", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String skip = MonoRepoBuildSupport.upstreamSkip(ctx);
            if (skip == null && "true".equals(ctx.get("mono.repo.build.link.read.only", "skipped").orElse("false"))) {
                skip = ctx.get("mono.repo.build.link.read.only", "skipReason").orElse("an upstream node skipped");
            }
            if (skip != null) return MonoRepoBuildSupport.skipped(ID, skip);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String firstHash = ctx.get(MonoRepoBuildSupport.FIRST, "hash").orElse(null);
            String storeRaw = ctx.get(MonoRepoBuildSupport.PROVISIONED, "store").orElse(null);
            if (scratch == null || firstHash == null || storeRaw == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path store = Path.of(storeRaw);
            String child = MonoRepoBuildSupport.childHome(scratch).toString();
            Path realBuilds = MonoRepoBuildSupport.realBuilds(scratch);

            ProcessRecord provision = MonoRepoBuildSupport.sm(ctx, "provision-none", child, scratch,
                    "repo", "provision", MonoRepoSupport.REPO, "--cache", "none");
            JsonNode show = MonoRepoBuildSupport.show(ctx, "show", child, scratch);
            JsonNode build = show == null ? MonoRepoSupport.JSON.missingNode() : show.path("build");
            boolean modeIsNone = "none".equals(build.path("cache").path("mode").asText())
                    && "off".equals(build.path("env").path("MOON_CACHE").asText())
                    && build.path("cache").path("store").isNull();
            Path runLog = Path.of(build.path("run_log").asText("/nonexistent"));

            int buildsBefore = MonoRepoBuildSupport.lines(realBuilds);
            int entriesBefore = MonoRepoBuildSupport.storeEntries(store);
            boolean controlTheStoreHoldsThisKey = entriesBefore >= 1;

            ProcessRecord first = MonoRepoBuildSupport.sm(ctx, "build-1", child, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");
            JsonNode firstLine = MonoRepoBuildSupport.lastRun(runLog);
            ProcessRecord second = MonoRepoBuildSupport.sm(ctx, "build-2", child, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");
            JsonNode secondLine = MonoRepoBuildSupport.lastRun(runLog);
            boolean bothAreRealBuilds = first.exitCode() == 0 && second.exitCode() == 0
                    && "miss".equals(MonoRepoBuildSupport.cacheOf(firstLine, MonoRepoBuildSupport.TARGET))
                    && "miss".equals(MonoRepoBuildSupport.cacheOf(secondLine, MonoRepoBuildSupport.TARGET))
                    && "none".equals(secondLine.path("cache_mode").asText())
                    && MonoRepoBuildSupport.lines(realBuilds) == buildsBefore + 2;
            boolean theStoreGainedNothing = MonoRepoBuildSupport.storeEntries(store) == entriesBefore;

            ProcessRecord back = MonoRepoBuildSupport.sm(ctx, "provision-shared", child, scratch,
                    "repo", "provision", MonoRepoSupport.REPO, "--cache", "shared");
            ProcessRecord third = MonoRepoBuildSupport.sm(ctx, "build-shared", child, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");
            JsonNode thirdLine = MonoRepoBuildSupport.lastRun(runLog);
            boolean controlSharedIsAHitAgain = back.exitCode() == 0 && third.exitCode() == 0
                    && "hit".equals(MonoRepoBuildSupport.cacheOf(thirdLine, MonoRepoBuildSupport.TARGET))
                    && firstHash.equals(MonoRepoBuildSupport.hashOf(thirdLine, MonoRepoBuildSupport.TARGET))
                    && MonoRepoBuildSupport.lines(realBuilds) == buildsBefore + 2;

            boolean pass = provision.exitCode() == 0 && modeIsNone && controlTheStoreHoldsThisKey
                    && bothAreRealBuilds && theStoreGainedNothing && controlSharedIsAHitAgain;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "provision rc=" + provision.exitCode() + " first=" + firstLine
                            + " second=" + secondLine + " shared=" + thirdLine + " real builds "
                            + buildsBefore + " -> " + MonoRepoBuildSupport.lines(realBuilds)))
                    .process(provision).process(first).process(second).process(back).process(third)
                    .assertion("repo_provision_cache_none_exits_zero", provision.exitCode() == 0)
                    .assertion("mode_is_none_and_the_runner_cache_is_off", modeIsNone)
                    .assertion("control_the_store_holds_this_key", controlTheStoreHoldsThisKey)
                    .assertion("two_builds_of_one_key_both_really_ran", bothAreRealBuilds)
                    .assertion("the_store_gained_no_entry", theStoreGainedNothing)
                    .assertion("control_back_in_shared_the_same_key_is_a_hit", controlSharedIsAHitAgain)
                    .publish("skipped", "false")
                    .publish("skipReason", "");
        });
    }
}
