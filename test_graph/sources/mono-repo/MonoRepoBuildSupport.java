//SOURCES MonoRepoSupport.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.ProcessRecord;
import com.hayden.testgraphsdk.sdk.Procs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Shared by the {@code mono.repo.build.*} nodes (MRC-13, #476): a mono-repo's
 * builds go through the runner its {@code [build]} table pins. Not a node.
 *
 * <p><b>The runner is provisioned by the product</b>, with
 * {@code skill-manager repo provision}: the npm backend installs
 * {@code @moonrepo/cli} at the pinned version into the home. No node installs
 * it another way and none uses a {@code moon} from {@code PATH}.
 *
 * <p><b>Not run is red, unless the operator said offline is expected</b>
 * (MRC-17, #496). Provisioning reaches the npm registry (and, in a home with
 * no bundled node, the node download). When that fails for a reason that
 * looks like the network's, no build assertion can be evaluated. Such a node
 * used to PASS with {@code skipped = true}, and every node after it passed the
 * same way: a sweep with the registry unreachable, or with a provisioning
 * failure whose output merely contained one of the network-looking strings,
 * reported every build node green having observed nothing. Now the node
 * FAILS with {@code NOT RUN} and the false assertion
 * {@code runner_provisioned_so_the_build_was_observed}, and so does every node
 * after it. Setting {@value #OFFLINE_OK}{@code =1} is the explicit opt-out:
 * then, and only then, it passes with {@code skipped = true} and the reason
 * in its log line and its published {@code skipReason}. A provisioning
 * failure that is not the network's is a failure either way.
 *
 * <p><b>What tells a real build from a restored one</b> is not the runner's
 * word alone. {@code examples/hello-mono-repo/cli/build.sh} appends one line
 * to the file {@code HELLO_MONO_BUILD_LOG} names each time it really runs,
 * and that variable is in neither the task's inputs nor its outputs. Every
 * build these nodes run names the same file, so its line count is the number
 * of real builds across every home.
 *
 * <p>The runner's output store is the user-wide shared store. These nodes
 * point {@code SKILL_MANAGER_SHARED_STORE} at a directory under the fixture's
 * scratch root, so the developer's store is never opened.
 */
final class MonoRepoBuildSupport {

    static final String PROVISIONED = "mono.repo.build.provisioned";
    static final String FIRST = "mono.repo.build.first.home";

    static final String TARGET = "cli:build";
    static final String WORKFLOW = "workflows:smoke";
    static final String ARTIFACT = "repo-build-target:" + MonoRepoSupport.REPO + "/" + TARGET;
    static final String RUNNER_VERSION = "2.6.8";
    /** A declared input of {@link #TARGET}, relative to the checkout. */
    static final String INPUT = "cli/hello_mono/__init__.py";
    static final String OUTPUT = "cli/build/hello-mono";

    private MonoRepoBuildSupport() {}

    static Path sharedStore(String scratch) {
        return Path.of(scratch).resolve("shared-store");
    }

    static Path realBuilds(String scratch) {
        return Path.of(scratch).resolve("real-builds.log");
    }

    /** The home {@code mono.repo.worktree.home} cloned: it holds a git worktree of the primary. */
    static Path childHome(String scratch) {
        return Path.of(scratch).resolve("project-a").resolve(".skill-manager");
    }

    /**
     * {@code MOON_BASE} for every command here (#500). Under a CI runner
     * ({@code CI=true}) moon diffs the checkout against a base revision before
     * it runs a task: the pull request's base branch ({@code GITHUB_BASE_REF}),
     * else its own default, {@code master}. Both describe the repository the
     * runner is testing, and the fixture is a different repository with one
     * branch, {@code main}. So a PR into {@code main} passed, and a PR into any
     * other branch failed in git with "unknown revision" and built nothing
     * (run 48133198914). {@code HEAD} always exists; the task still runs and
     * its cache key is still moon's own hash of the inputs.
     */
    static final String CI_BASE = "HEAD";

    /** {@code skill-manager <args>} against {@code home}, with this graph's store and build counter. */
    static ProcessRecord sm(NodeContext ctx, String label, String home, String scratch, String... args) {
        List<String> command = new ArrayList<>();
        command.add(SmEnv.cli().toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        MonoRepoSupport.applyHome(ctx, pb, home);
        pb.environment().put("SKILL_MANAGER_SHARED_STORE", sharedStore(scratch).toString());
        pb.environment().put("HELLO_MONO_BUILD_LOG", realBuilds(scratch).toString());
        pb.environment().put("MOON_TELEMETRY", "false");
        pb.environment().put("MOON_BASE", CI_BASE);
        return Procs.run(ctx, label, pb);
    }

    static JsonNode show(NodeContext ctx, String label, String home, String scratch) {
        ProcessRecord show = sm(ctx, label, home, scratch, "repo", "show", MonoRepoSupport.REPO, "--json");
        return show.exitCode() == 0 ? MonoRepoSupport.json(ctx, label) : null;
    }

    static JsonNode target(JsonNode show, String target) {
        if (show != null) {
            for (JsonNode row : show.path("build").path("targets")) {
                if (target.equals(row.path("target").asText())) return row;
            }
        }
        return MonoRepoSupport.JSON.missingNode();
    }

    /**
     * Why a failed provisioning is the network's, or null when it is not.
     * Read from the command's own output: the npm and node download errors
     * that mean "could not reach the registry".
     */
    static String whyUnreachable(String log) {
        String text = log.toLowerCase(Locale.ROOT);
        for (String sign : List.of("enotfound", "eai_again", "etimedout", "econnrefused", "econnreset",
                "enetunreach", "ehostunreach", "getaddrinfo", "network request", "socket hang up",
                "unknownhostexception", "connectexception", "could not resolve host",
                "connection timed out", "connect timed out", "network is unreachable", "http 429",
                "e429", "too many requests")) {
            if (text.contains(sign)) return "npm registry unreachable (" + sign + ")";
        }
        return null;
    }

    /** The reason an upstream node skipped, or null when it ran. */
    static String upstreamSkip(NodeContext ctx) {
        for (String node : List.of(PROVISIONED, FIRST)) {
            if ("true".equals(ctx.get(node, "skipped").orElse("false"))) {
                return ctx.get(node, "skipReason").orElse("an upstream node skipped");
            }
        }
        return null;
    }

    /** Set to {@code 1} to let a build node pass, as skipped, when the registry cannot be reached. */
    static final String OFFLINE_OK = "MONO_REPO_BUILD_OFFLINE_OK";

    static boolean offlineOk() {
        return "1".equals(System.getenv(OFFLINE_OK));
    }

    /**
     * A node that could not be decided because the runner could not be
     * provisioned: failed as NOT RUN, or passed as skipped under
     * {@link #OFFLINE_OK}.
     */
    static NodeResult skipped(String id, String reason) {
        if (!offlineOk()) {
            return NodeResult.fail(id, "NOT RUN: " + reason + ". No build assertion was evaluated. "
                            + "Rerun with the npm registry reachable, or set " + OFFLINE_OK
                            + "=1 to accept a run that observes no build")
                    .log("NOT RUN: " + reason)
                    .assertion("runner_provisioned_so_the_build_was_observed", false)
                    .metric("skipped", 1)
                    .publish("skipped", "true")
                    .publish("skipReason", reason);
        }
        return NodeResult.pass(id)
                .log("SKIPPED (" + OFFLINE_OK + "=1): " + reason)
                .metric("skipped", 1)
                .publish("skipped", "true")
                .publish("skipReason", reason);
    }

    static int lines(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readAllLines(file).size() : 0;
        } catch (IOException e) {
            return -1;
        }
    }

    /** The last line of a run log, or a missing node. */
    static JsonNode lastRun(Path runLog) {
        try {
            if (!Files.isRegularFile(runLog)) return MonoRepoSupport.JSON.missingNode();
            List<String> all = Files.readAllLines(runLog);
            for (int i = all.size() - 1; i >= 0; i--) {
                if (!all.get(i).isBlank()) return MonoRepoSupport.JSON.readTree(all.get(i));
            }
        } catch (IOException unreadable) {
            // a missing node below
        }
        return MonoRepoSupport.JSON.missingNode();
    }

    /** {@code hit}, {@code miss} or the empty string: what the last logged run says about {@code target}. */
    static String cacheOf(JsonNode line, String target) {
        for (JsonNode row : line.path("targets")) {
            if (target.equals(row.path("target").asText())) return row.path("cache").asText("");
        }
        return "";
    }

    static String hashOf(JsonNode line, String target) {
        for (JsonNode row : line.path("targets")) {
            if (target.equals(row.path("target").asText())) return row.path("hash").asText("");
        }
        return "";
    }

    /** How many entries the store at {@code store} holds: the files under {@code manifests/}. */
    static int storeEntries(Path store) {
        Path manifests = store.resolve("manifests");
        if (!Files.isDirectory(manifests)) return 0;
        try (Stream<Path> s = Files.walk(manifests)) {
            return (int) s.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).count();
        } catch (IOException e) {
            return -1;
        }
    }

    /** True when {@code checkout} keeps no store of its own: no {@code blobs/} or {@code manifests/}. */
    static boolean holdsNoStore(Path checkout) {
        Path cache = checkout.resolve(".moon").resolve("cache");
        return !Files.exists(cache.resolve("blobs"), LinkOption.NOFOLLOW_LINKS)
                && !Files.exists(cache.resolve("manifests"), LinkOption.NOFOLLOW_LINKS);
    }
}
