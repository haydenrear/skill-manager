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
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * GOAL-worktree-home-costs-less, the mono-repo build reading (MRC-13, #476):
 * <b>what the second worktree's build of a target costs when the runner's
 * output store is {@code shared}, against what it costs when it is
 * {@code private}</b>.
 *
 * <h2>What it does</h2>
 *
 * <p>A mono-repo of its own, {@code ac-mono}, is scaffolded under the run's
 * root: one member skill, and one build target, {@code payload:build}, whose
 * script writes {@value #PAYLOAD_BYTES} incompressible bytes into its declared
 * output. It is installed into a root home of its own ({@code mono/root}),
 * which holds the primary clone, and the runner its {@code [build]} table pins
 * is provisioned there with {@code repo provision} and the target built once.
 * That is the first worktree.
 *
 * <p>Two more homes are then cloned from that root, each holding a git
 * worktree of the primary clone at the same commit:
 *
 * <ul>
 *   <li>{@code mono/wt-shared}: the store stays in the mode the mono-repo
 *       layer states, {@code shared};</li>
 *   <li>{@code mono/wt-private}: {@code repo provision --cache private}
 *       states {@code private} at the home layer.</li>
 * </ul>
 *
 * <p>Each provisions the runner and builds the same target through
 * {@code skill-manager build <artifact>}. The free-space delta and the wall
 * time of that ONE command are the reading; the clone and the provisioning
 * are recorded beside it and are not part of it.
 *
 * <h2>What is asserted, and what is only recorded</h2>
 *
 * <p>Asserted, because each is the behaviour and not a cost: the first build
 * really ran; under {@code shared} the second worktree's build ran the script
 * zero times, the run log says {@code hit}, the output is there in full and
 * the checkout keeps no store of its own; under {@code private} the script
 * ran once, the log says {@code miss} and the checkout holds its own store.
 * The script counts its real runs in a file that is neither an input nor an
 * output of the target.
 *
 * <p>Recorded and never judged: every wall time and every free-space delta.
 * The difference between the two modes is written as a field and read by
 * whoever sets a target.
 *
 * <h2>When the npm registry cannot be reached</h2>
 *
 * <p>The runner is installed by the product ({@code repo provision}, the npm
 * backend). If that fails for a reason that looks like the network's, this
 * node writes its fragment with every field present and null, so the reading
 * still carries its stable fields and says why they are empty, and FAILS as
 * NOT RUN (MRC-17, #496: it used to pass, so a reading with no measurement in
 * it was a green node). {@code MONO_REPO_BUILD_OFFLINE_OK=1} is the explicit
 * opt-out under which it passes with {@code skipped = true}.
 */
public class AgenticCacheMonoRepoBuild {

    static final String REPO = "ac-mono";
    static final String TARGET = "payload:build";
    static final String ARTIFACT = "repo-build-target:" + REPO + "/" + TARGET;
    static final String RUNNER_VERSION = "2.6.8";
    static final long PAYLOAD_BYTES = 32L * 1024 * 1024;
    static final String FRAGMENT = "mono-repo-build";

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.mono.repo.build")
            .kind(NodeSpec.Kind.ASSERTION)
            // After both: free space is read around one command at a time.
            .dependsOn("agentic.cache.shared.store", "agentic.cache.shared.uv.npm",
                    "agentic.cache.clone.profile")
            .tags("agentic-cache", "mono-repo", "build")
            .sideEffects("fs:tmp", "net:external")
            .timeout("900s")
            .output("skipped", "string")
            .output("skipReason", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String refusal = AgenticCacheSupport.whyNotMeasurable(ctx);
            if (refusal != null) return NodeResult.fail(SPEC.id(), refusal);
            Path volume = AgenticCacheSupport.root(ctx);
            Path mono = volume.resolve("mono");
            ArtifactDagSupport.deleteTree(mono);
            Path realBuilds = mono.resolve("real-builds.log");
            // MOON_BASE (#500): on a CI runner moon diffs the checkout against
            // the pull request's base branch, which this fixture repository
            // (one branch, main) holds only when the PR targets main. HEAD
            // always exists. See MonoRepoBuildSupport.CI_BASE.
            Map<String, String> env = Map.of("AC_MONO_BUILD_LOG", realBuilds.toString(),
                    "MOON_TELEMETRY", "false", "MOON_BASE", "HEAD");
            List<ProcessRecord> processes = new ArrayList<>();

            // ---- the mono-repo, and the root home that holds its primary clone
            Path work = scaffold(mono.resolve("work"));
            boolean committed = git(work, "init", "-q", "-b", "main") && git(work, "add", "-A")
                    && git(work, "-c", "user.email=fixture@skillmanager.local", "-c", "user.name=fixture",
                            "commit", "-q", "-m", REPO);
            Path rootStore = AgenticCacheSupport.storeOf(AgenticCacheSupport.workspace(mono.resolve("root")));
            AgenticCacheSupport.writePermissivePolicy(rootStore);
            ProcessRecord install = AgenticCacheSupport.smWith(ctx, "mono-install", rootStore, env,
                    "install", "file:" + work, "--yes");
            processes.add(install);
            // `install` may start a gateway for the home; nothing here uses it.
            processes.add(AgenticCacheSupport.sm(ctx, "mono-gateway-down", rootStore, "gateway", "down"));
            Path primary = rootStore.resolve("repos").resolve(REPO);
            boolean setup_the_mono_repo_was_installed = committed && install.exitCode() == 0
                    && Files.isRegularFile(primary.resolve("skill-manager-repo.toml"));

            ProcessRecord provision = AgenticCacheSupport.smWith(ctx, "mono-root-provision", rootStore, env,
                    "repo", "provision", REPO);
            processes.add(provision);
            if (setup_the_mono_repo_was_installed && provision.exitCode() != 0) {
                String why = whyUnreachable(ArtifactDagSupport.log(ctx, provision));
                if (why != null) return skipped(ctx, why, processes);
            }

            Map<String, Object> first = build(ctx, "mono-first", rootStore, primary, volume, realBuilds, env,
                    processes);
            first.put("home", rootStore.toString());

            // ---- the second worktree, once per mode
            Map<String, Map<String, Object>> seconds = new LinkedHashMap<>();
            boolean setup_both_second_homes_hold_a_git_worktree = true;
            boolean setup_the_runner_was_provisioned = provision.exitCode() == 0;
            for (String mode : List.of("shared", "private")) {
                Path ws = AgenticCacheSupport.workspace(mono.resolve("wt-" + mode));
                Path store = AgenticCacheSupport.storeOf(ws);
                Path checkout = store.resolve("repos").resolve(REPO);
                AgenticCacheSupport.Step clone = AgenticCacheSupport.stepWith(ctx, "mono-" + mode + "-home-clone",
                        AgenticCacheSupport.freeKib(volume), volume, rootStore, env,
                        "home", "clone", "--from", rootStore.toString(), "--to", store.toString());
                processes.add(clone.record());
                setup_both_second_homes_hold_a_git_worktree &= clone.record().exitCode() == 0
                        && Files.isRegularFile(checkout.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                        && !Files.exists(checkout.resolve("payload/out"));
                List<String> provisionArgs = new ArrayList<>(List.of("repo", "provision", REPO));
                if ("private".equals(mode)) provisionArgs.addAll(List.of("--cache", "private"));
                AgenticCacheSupport.Step provisioned = AgenticCacheSupport.stepWith(ctx,
                        "mono-" + mode + "-provision", clone.freeAfterKib(), volume, store, env,
                        provisionArgs.toArray(String[]::new));
                processes.add(provisioned.record());
                if (provisioned.record().exitCode() != 0) {
                    String why = whyUnreachable(ArtifactDagSupport.log(ctx, provisioned.record()));
                    if (why != null) return skipped(ctx, why, processes);
                    setup_the_runner_was_provisioned = false;
                }
                Map<String, Object> second = build(ctx, "mono-" + mode, store, checkout, volume, realBuilds, env,
                        processes);
                second.put("home", store.toString());
                second.put("clone", clone.json());
                second.put("provision", provisioned.json());
                seconds.put(mode, second);
            }
            Map<String, Object> shared = seconds.get("shared");
            Map<String, Object> own = seconds.get("private");

            boolean shape_the_first_build_really_ran = "miss".equals(first.get("cache"))
                    && AgenticCacheSupport.number(first.get("real_builds")) == 1
                    && AgenticCacheSupport.number(first.get("output_bytes")) == PAYLOAD_BYTES;
            boolean shape_shared_second_worktree_did_not_rebuild = "shared".equals(shared.get("cache_mode"))
                    && "hit".equals(shared.get("cache"))
                    && AgenticCacheSupport.number(shared.get("real_builds")) == 0
                    && AgenticCacheSupport.number(shared.get("output_bytes")) == PAYLOAD_BYTES
                    && AgenticCacheSupport.number(shared.get("store_in_checkout_bytes")) == 0;
            boolean shape_private_second_worktree_built_for_itself = "private".equals(own.get("cache_mode"))
                    && "miss".equals(own.get("cache"))
                    && AgenticCacheSupport.number(own.get("real_builds")) == 1
                    && AgenticCacheSupport.number(own.get("output_bytes")) == PAYLOAD_BYTES
                    && AgenticCacheSupport.number(own.get("store_in_checkout_bytes")) > 0;

            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("skipped", false);
            fragment.put("skip_reason", null);
            fragment.put("repo", REPO);
            fragment.put("target", TARGET);
            fragment.put("runner", "moon");
            fragment.put("runner_version", RUNNER_VERSION);
            fragment.put("payload_bytes", PAYLOAD_BYTES);
            fragment.put("first", first);
            fragment.put("second_shared", shared);
            fragment.put("second_private", own);
            fragment.put("second_worktree_build_df_delta_kib_shared_minus_private",
                    AgenticCacheSupport.number(at(shared, "build", "df_delta_kib"))
                            - AgenticCacheSupport.number(at(own, "build", "df_delta_kib")));
            AgenticCacheSupport.writeFragment(ctx, FRAGMENT, fragment);

            boolean pass = setup_the_mono_repo_was_installed && setup_the_runner_was_provisioned
                    && setup_both_second_homes_hold_a_git_worktree && shape_the_first_build_really_ran
                    && shape_shared_second_worktree_did_not_rebuild
                    && shape_private_second_worktree_built_for_itself;
            NodeResult result = pass ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "install rc=" + install.exitCode() + " provision rc="
                            + provision.exitCode() + " first=" + first + " shared=" + shared + " private=" + own);
            for (ProcessRecord each : processes) result = result.process(each);
            return result
                    .assertion("setup_the_mono_repo_was_installed", setup_the_mono_repo_was_installed)
                    .assertion("setup_the_runner_was_provisioned", setup_the_runner_was_provisioned)
                    .assertion("setup_both_second_homes_hold_a_git_worktree",
                            setup_both_second_homes_hold_a_git_worktree)
                    .assertion("shape_the_first_build_really_ran", shape_the_first_build_really_ran)
                    .assertion("shape_shared_second_worktree_did_not_rebuild",
                            shape_shared_second_worktree_did_not_rebuild)
                    .assertion("shape_private_second_worktree_built_for_itself",
                            shape_private_second_worktree_built_for_itself)
                    .metric("sharedSecondBuildDfDeltaKib",
                            AgenticCacheSupport.number(at(shared, "build", "df_delta_kib")))
                    .metric("privateSecondBuildDfDeltaKib",
                            AgenticCacheSupport.number(at(own, "build", "df_delta_kib")))
                    .publish("skipped", "false")
                    .publish("skipReason", "");
        });
    }

    /** One build of the target in {@code store}'s checkout, with what it cost and what the runner said. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> build(NodeContext ctx, String label, Path store, Path checkout,
                                             Path volume, Path realBuilds, Map<String, String> env,
                                             List<ProcessRecord> processes) throws IOException {
        ProcessRecord show = AgenticCacheSupport.smWith(ctx, label + "-repo-show", store, env,
                "repo", "show", REPO, "--json");
        processes.add(show);
        Map<String, Object> doc = AgenticCacheSupport.jsonOf(ctx, show);
        Map<String, Object> section = doc.get("build") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : new LinkedHashMap<>();
        int before = lines(realBuilds);
        AgenticCacheSupport.Step step = AgenticCacheSupport.stepWith(ctx, label + "-build",
                AgenticCacheSupport.freeKib(volume), volume, store, env, "build", ARTIFACT, "--yes");
        processes.add(step.record());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cache_mode", at(section, "cache", "mode"));
        out.put("cache_decided_by", at(section, "cache", "layer"));
        out.put("store", at(section, "cache", "store"));
        out.put("build", step.json());
        out.put("cache", lastCache(section.get("run_log")));
        out.put("real_builds", lines(realBuilds) - before);
        Path payload = checkout.resolve("payload/out/payload.bin");
        out.put("output_bytes", Files.isRegularFile(payload) ? Files.size(payload) : 0L);
        Path cache = checkout.resolve(".moon/cache");
        out.put("store_in_checkout_bytes", ownBytes(cache.resolve("blobs")) + ownBytes(cache.resolve("manifests")));
        return out;
    }

    private static NodeResult skipped(NodeContext ctx, String reason, List<ProcessRecord> processes)
            throws IOException {
        Map<String, Object> fragment = new LinkedHashMap<>();
        fragment.put("skipped", true);
        fragment.put("skip_reason", reason);
        fragment.put("repo", REPO);
        fragment.put("target", TARGET);
        fragment.put("runner", "moon");
        fragment.put("runner_version", RUNNER_VERSION);
        fragment.put("payload_bytes", PAYLOAD_BYTES);
        for (String key : List.of("first", "second_shared", "second_private")) {
            Map<String, Object> empty = new LinkedHashMap<>();
            for (String field : List.of("cache_mode", "cache_decided_by", "cache", "real_builds", "output_bytes",
                    "store_in_checkout_bytes")) {
                empty.put(field, null);
            }
            for (String step : List.of("build", "provision", "clone")) {
                Map<String, Object> none = new LinkedHashMap<>();
                none.put("wall_ms", null);
                none.put("df_delta_kib", null);
                empty.put(step, none);
            }
            fragment.put(key, empty);
        }
        fragment.put("second_worktree_build_df_delta_kib_shared_minus_private", null);
        AgenticCacheSupport.writeFragment(ctx, FRAGMENT, fragment);
        boolean offlineOk = "1".equals(System.getenv("MONO_REPO_BUILD_OFFLINE_OK"));
        NodeResult result = (offlineOk
                ? NodeResult.pass(SPEC.id()).log("SKIPPED (MONO_REPO_BUILD_OFFLINE_OK=1): " + reason)
                : NodeResult.fail(SPEC.id(), "NOT RUN: " + reason + ". Nothing was measured. Rerun with "
                        + "the npm registry reachable, or set MONO_REPO_BUILD_OFFLINE_OK=1 to accept "
                        + "a reading with no build in it")
                        .log("NOT RUN: " + reason)
                        .assertion("runner_provisioned_so_the_build_was_measured", false))
                .metric("skipped", 1)
                .publish("skipped", "true")
                .publish("skipReason", reason);
        for (ProcessRecord each : processes) result = result.process(each);
        return result;
    }

    /** Why a failed provisioning is the network's, or null when it is not. */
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

    /** The mono-repo: one member skill, one moon project with one payload-writing task. */
    private static Path scaffold(Path dir) throws IOException {
        write(dir.resolve("skill-manager-repo.toml"), """
                [repo]
                name = "%s"
                version = "0.1.0"
                description = "agentic-cache fixture: one build target with a %d-byte output."
                members = ["skills/*"]

                [build]
                runner = "moon"
                version = "%s"
                """.formatted(REPO, PAYLOAD_BYTES, RUNNER_VERSION));
        write(dir.resolve(".gitignore"), ".moon/cache/\npayload/out/\n");
        write(dir.resolve(".moon/workspace.yml"), """
                projects:
                  payload: 'payload'
                experiments:
                  casOutputsCache: true
                cache:
                  unstable_sharedWorktreeCache: true
                """);
        write(dir.resolve("payload/moon.yml"), """
                language: 'bash'
                tasks:
                  build:
                    command: 'sh build.sh'
                    inputs:
                      - 'build.sh'
                      - 'src/**/*'
                    outputs:
                      - 'out'
                """);
        write(dir.resolve("payload/src/input.txt"), "the one declared input\n");
        // AC_MONO_BUILD_LOG is neither an input nor an output: one line per REAL run.
        write(dir.resolve("payload/build.sh"), """
                #!/bin/sh
                set -eu
                rm -rf out
                mkdir -p out
                head -c %d /dev/urandom > out/payload.bin
                if [ -n "${AC_MONO_BUILD_LOG:-}" ]; then echo built >> "$AC_MONO_BUILD_LOG"; fi
                """.formatted(PAYLOAD_BYTES));
        write(dir.resolve("skills/ac-mono-skill/SKILL.md"), """
                ---
                name: ac-mono-skill
                description: agentic-cache fixture member. Holds nothing.
                ---

                # ac-mono-skill
                """);
        write(dir.resolve("skills/ac-mono-skill/skill-manager.toml"), """
                skill_references = []

                [skill]
                name = "ac-mono-skill"
                version = "0.1.0"
                """);
        return dir;
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static boolean git(Path dir, String... args) throws IOException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            return p.waitFor() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static int lines(Path file) throws IOException {
        return Files.isRegularFile(file) ? Files.readAllLines(file).size() : 0;
    }

    /** {@code hit} or {@code miss} for the target in the last line of the run log, or null. */
    @SuppressWarnings("unchecked")
    private static String lastCache(Object runLog) throws IOException {
        if (!(runLog instanceof String raw) || !Files.isRegularFile(Path.of(raw))) return null;
        List<String> all = Files.readAllLines(Path.of(raw));
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).isBlank()) continue;
            Map<String, Object> line = JsonMapper.MAPPER.readValue(all.get(i), Map.class);
            if (line.get("targets") instanceof List<?> targets) {
                for (Object each : targets) {
                    Map<String, Object> row = (Map<String, Object>) each;
                    if (TARGET.equals(row.get("target"))) return (String) row.get("cache");
                }
            }
            return null;
        }
        return null;
    }

    /** Apparent bytes of the regular files under {@code dir}, 0 when it is absent or a link. */
    private static long ownBytes(Path dir) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return 0;
        long total = 0;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) total += Files.size(p);
            }
        }
        return total;
    }

    @SuppressWarnings("unchecked")
    private static Object at(Map<String, Object> root, String... path) {
        Object current = root;
        for (String segment : path) {
            if (!(current instanceof Map)) return null;
            current = ((Map<String, Object>) current).get(segment);
        }
        return current;
    }
}
