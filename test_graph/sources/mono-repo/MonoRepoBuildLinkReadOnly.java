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
import java.nio.file.StandardOpenOption;

/**
 * MRC-13 (#476), cache mode {@code link}: <b>the home reads the shared store
 * and never writes it</b>.
 *
 * <p>In the second worktree home, {@code repo provision --cache link} states
 * the mode at the home layer. Two builds follow, and the store's entries are
 * counted on either side of each:
 *
 * <ol>
 *   <li>the key the store already holds is a {@code hit}: a link reads;</li>
 *   <li>after an edit to a declared input the key is new, so the build really
 *       runs here ({@code miss}, one more real build) and the store gains NO
 *       entry: a link does not write.</li>
 * </ol>
 *
 * <p>The edit is reverted with git before the node returns, so the checkout
 * is back at the stored key for the node after this one.
 */
public class MonoRepoBuildLinkReadOnly {
    static final String ID = "mono.repo.build.link.read.only";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.build.second.home.hit")
            .tags("mono-repo", "build", "runner", "cache-mode")
            .sideEffects("fs:tmp")
            .timeout("300s")
            .output("skipped", "string")
            .output("skipReason", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String skip = MonoRepoBuildSupport.upstreamSkip(ctx);
            if (skip == null && "true".equals(ctx.get("mono.repo.build.second.home.hit", "skipped").orElse("false"))) {
                skip = ctx.get("mono.repo.build.second.home.hit", "skipReason").orElse("an upstream node skipped");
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
            Path worktree = Path.of(child).resolve("repos").resolve(MonoRepoSupport.REPO);
            Path realBuilds = MonoRepoBuildSupport.realBuilds(scratch);

            ProcessRecord provision = MonoRepoBuildSupport.sm(ctx, "provision-link", child, scratch,
                    "repo", "provision", MonoRepoSupport.REPO, "--cache", "link");
            JsonNode show = MonoRepoBuildSupport.show(ctx, "show", child, scratch);
            JsonNode build = show == null ? MonoRepoSupport.JSON.missingNode() : show.path("build");
            boolean modeIsLinkDecidedByTheHome = "link".equals(build.path("cache").path("mode").asText())
                    && "home".equals(build.path("cache").path("layer").asText())
                    && build.path("cache").path("read_only").asBoolean(false)
                    && "read".equals(build.path("env").path("MOON_CACHE").asText())
                    && store.equals(Path.of(build.path("cache").path("store").asText("/nonexistent")));
            Path runLog = Path.of(build.path("run_log").asText("/nonexistent"));

            int buildsBefore = MonoRepoBuildSupport.lines(realBuilds);
            int entriesBefore = MonoRepoBuildSupport.storeEntries(store);

            ProcessRecord known = MonoRepoBuildSupport.sm(ctx, "build-known-key", child, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");
            JsonNode knownLine = MonoRepoBuildSupport.lastRun(runLog);
            boolean aLinkReads = known.exitCode() == 0
                    && "hit".equals(MonoRepoBuildSupport.cacheOf(knownLine, MonoRepoBuildSupport.TARGET))
                    && firstHash.equals(MonoRepoBuildSupport.hashOf(knownLine, MonoRepoBuildSupport.TARGET))
                    && "link".equals(knownLine.path("cache_mode").asText())
                    && MonoRepoBuildSupport.lines(realBuilds) == buildsBefore;

            Path input = worktree.resolve(MonoRepoBuildSupport.INPUT);
            Files.writeString(input, "\n# edited by " + ID + "\n", StandardOpenOption.APPEND);
            ProcessRecord fresh = MonoRepoBuildSupport.sm(ctx, "build-new-key", child, scratch,
                    "build", MonoRepoBuildSupport.ARTIFACT, "--yes");
            JsonNode freshLine = MonoRepoBuildSupport.lastRun(runLog);
            String newHash = MonoRepoBuildSupport.hashOf(freshLine, MonoRepoBuildSupport.TARGET);
            boolean aNewKeyBuildsHere = fresh.exitCode() == 0
                    && "miss".equals(MonoRepoBuildSupport.cacheOf(freshLine, MonoRepoBuildSupport.TARGET))
                    && newHash.matches("[0-9a-f]{64}") && !newHash.equals(firstHash)
                    && MonoRepoBuildSupport.lines(realBuilds) == buildsBefore + 1;
            boolean aLinkDoesNotWrite = MonoRepoBuildSupport.storeEntries(store) == entriesBefore
                    && MonoRepoBuildSupport.holdsNoStore(worktree);

            ProcessRecord revert = MonoRepoSupport.git(ctx, "revert-edit", worktree,
                    "checkout", "--", MonoRepoBuildSupport.INPUT);
            MonoRepoSupport.git(ctx, "status", worktree, "status", "--porcelain");
            boolean editReverted = revert.exitCode() == 0 && MonoRepoSupport.log(ctx, "status").isBlank();

            boolean pass = provision.exitCode() == 0 && modeIsLinkDecidedByTheHome && aLinkReads
                    && aNewKeyBuildsHere && aLinkDoesNotWrite && editReverted;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "provision rc=" + provision.exitCode() + " known=" + knownLine
                            + " fresh=" + freshLine + " entries " + entriesBefore + " -> "
                            + MonoRepoBuildSupport.storeEntries(store)))
                    .process(provision).process(known).process(fresh)
                    .assertion("repo_provision_cache_link_exits_zero", provision.exitCode() == 0)
                    .assertion("mode_is_link_decided_by_the_home_layer", modeIsLinkDecidedByTheHome)
                    .assertion("a_key_the_store_holds_is_a_hit", aLinkReads)
                    .assertion("a_new_key_is_built_in_this_checkout", aNewKeyBuildsHere)
                    .assertion("the_store_gained_no_entry", aLinkDoesNotWrite)
                    .assertion("setup_edit_reverted", editReverted)
                    .publish("skipped", "false")
                    .publish("skipReason", "");
        });
    }
}
