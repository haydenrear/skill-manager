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
 * MRC-13 (#476), {@code MonoRepoBuildInternal}'s {@code DeclareRepoBuildRunner}:
 * the mono-repo's {@code [build]} table pins a runner, the home provisions
 * that version, and <b>each exposed target is listed in
 * {@code repo show --json}</b> and is one artifact.
 *
 * <p>Before provisioning, the same document says the runner is declared and
 * not held, and that is a state and not a problem: an installed mono-repo is
 * not broken because nobody has built in it.
 *
 * <p>Provisioning is {@code skill-manager repo provision}, the product's own
 * path. If it cannot reach the npm registry this node passes as SKIPPED with
 * the reason, and the build nodes after it skip too
 * ({@link MonoRepoBuildSupport}).
 */
public class MonoRepoBuildProvisioned {
    static final String ID = MonoRepoBuildSupport.PROVISIONED;

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            // After every MRC-10 node: none of them reads a home whose runner is provisioned.
            .dependsOn("mono.repo.members.loaded", "mono.repo.show.json", "mono.repo.worktree.home",
                    "mono.repo.project.is.the.repo", "mono.repo.bare.name.ambiguous")
            .tags("mono-repo", "build", "runner")
            .sideEffects("fs:tmp", "net:external")
            .timeout("600s")
            // Not replayable: its control is a home that does not hold the runner yet.
            .rerun(false)
            .output("skipped", "string")
            .output("skipReason", "string")
            .output("runLog", "string")
            .output("store", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            if (home == null || scratch == null) return NodeResult.fail(ID, "missing upstream context");

            JsonNode before = MonoRepoBuildSupport.show(ctx, "show-before", home, scratch);
            JsonNode declared = before == null ? MonoRepoSupport.JSON.missingNode() : before.path("build");
            boolean declaredAndNotHeld = declared.path("declared").asBoolean(false)
                    && "moon".equals(declared.path("runner").asText())
                    && MonoRepoBuildSupport.RUNNER_VERSION.equals(declared.path("version").asText())
                    && !declared.path("provisioned").asBoolean(true)
                    && !declared.path("runnable").asBoolean(true)
                    && declared.path("refusal").asText("").contains("repo provision " + MonoRepoSupport.REPO);
            boolean notHeldIsNotAProblem = before != null && before.path("problems").isArray()
                    && before.path("problems").size() == 0;
            boolean storeIsADeclaredCacheDir = false;
            if (before != null) {
                for (JsonNode dir : before.path("cache").path("dirs")) {
                    storeIsADeclaredCacheDir |= "moon-store".equals(dir.path("name").asText());
                }
            }

            ProcessRecord provision = MonoRepoBuildSupport.sm(ctx, "provision", home, scratch,
                    "repo", "provision", MonoRepoSupport.REPO);
            if (provision.exitCode() != 0) {
                String why = MonoRepoBuildSupport.whyUnreachable(MonoRepoSupport.log(ctx, "provision"));
                if (why != null) {
                    return MonoRepoBuildSupport.skipped(ID, why).process(provision)
                            .assertion("runner_declared_and_not_provisioned_before", declaredAndNotHeld)
                            .assertion("not_provisioned_is_not_a_problem", notHeldIsNotAProblem);
                }
            }

            JsonNode after = MonoRepoBuildSupport.show(ctx, "show-after", home, scratch);
            JsonNode build = after == null ? MonoRepoSupport.JSON.missingNode() : after.path("build");
            boolean pinHeld = build.path("provisioned").asBoolean(false)
                    && build.path("pin_matches").asBoolean(false)
                    && MonoRepoBuildSupport.RUNNER_VERSION.equals(build.path("installed_version").asText())
                    && build.path("runnable").asBoolean(false)
                    && Files.isExecutable(Path.of(build.path("binary").asText("/nonexistent")));
            boolean lockRow = MonoRepoBuildSupport.RUNNER_VERSION.equals(build.path("lock").path("version").asText())
                    && build.path("lock").path("requested_by").toString().contains(MonoRepoSupport.REPO);
            Path store = Path.of(build.path("cache").path("store").asText("/nonexistent"));
            boolean storeShared = "shared".equals(build.path("cache").path("mode").asText())
                    && build.path("cache").path("placed").asBoolean(false)
                    && store.startsWith(MonoRepoBuildSupport.sharedStore(scratch))
                    && !store.startsWith(Path.of(home));
            JsonNode target = MonoRepoBuildSupport.target(after, MonoRepoBuildSupport.TARGET);
            boolean targetListed = MonoRepoBuildSupport.ARTIFACT.equals(target.path("artifact").asText())
                    && "never-run".equals(target.path("state").asText())
                    && target.path("outputs").toString().contains("build");
            boolean workflowListed = !MonoRepoBuildSupport.target(after, MonoRepoBuildSupport.WORKFLOW).isMissingNode();
            boolean freshnessIsTheRunners = "runner-on-run".equals(build.path("freshness").asText());
            boolean stillNoProblem = after != null && after.path("problems").size() == 0;

            ProcessRecord artifacts = MonoRepoBuildSupport.sm(ctx, "artifacts-list", home, scratch,
                    "artifacts", "list", "--json");
            boolean targetIsAnArtifact = artifacts.exitCode() == 0
                    && MonoRepoSupport.log(ctx, "artifacts-list").contains("\"" + MonoRepoBuildSupport.ARTIFACT + "\"");

            boolean pass = declaredAndNotHeld && notHeldIsNotAProblem && storeIsADeclaredCacheDir
                    && provision.exitCode() == 0 && pinHeld && lockRow && storeShared && targetListed
                    && workflowListed && freshnessIsTheRunners && stillNoProblem && targetIsAnArtifact;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "provision rc=" + provision.exitCode() + " build=" + build))
                    .process(provision).process(artifacts)
                    .assertion("runner_declared_and_not_provisioned_before", declaredAndNotHeld)
                    .assertion("not_provisioned_is_not_a_problem", notHeldIsNotAProblem)
                    .assertion("runner_store_is_a_declared_cache_directory", storeIsADeclaredCacheDir)
                    .assertion("repo_provision_exits_zero", provision.exitCode() == 0)
                    .assertion("home_holds_the_pinned_runner", pinHeld)
                    .assertion("cli_lock_row_at_the_pin_requested_by_the_mono_repo", lockRow)
                    .assertion("store_is_shared_and_outside_the_home", storeShared)
                    .assertion("target_listed_in_repo_show_json", targetListed)
                    .assertion("workflow_listed_as_a_target", workflowListed)
                    .assertion("freshness_is_asked_of_the_runner", freshnessIsTheRunners)
                    .assertion("no_problem_after_provisioning", stillNoProblem)
                    .assertion("target_is_one_artifact", targetIsAnArtifact)
                    .publish("skipped", "false")
                    .publish("skipReason", "")
                    .publish("runLog", build.path("run_log").asText(""))
                    .publish("store", store.toString());
        });
    }
}
