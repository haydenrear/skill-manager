///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoSupport.java
//SOURCES ../session-hooks/SessionHooksKit.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * {@code skt status}, run for the worktree home, prints a mono-repo section
 * from the derived data, and the plugin gained NO hook to do it (MRC-14, #477;
 * GOAL-one-hook-per-session, {@code InstallingAMonoRepoAddsNoHook}).
 *
 * <p>The session is the child home {@code mono.repo.worktree.home} cloned
 * ({@code <scratch>/project-a/.skill-manager}), which holds the mono-repo as a
 * git worktree. skt is the tla-spec-dev plugin's own source, from this
 * checkout's project home, started the way the session-hooks graph starts it:
 * in the session's directory, with no {@code SKILL_MANAGER_HOME}, so skt finds
 * the NEAREST home itself. What is asserted is its stdout:
 *
 * <ul>
 *   <li>a {@code mono-repos} line that points at the {@code mono-repo}
 *       skill;</li>
 *   <li>the repository's line: name, the commit the checkout is at, that this
 *       home holds a worktree and may write it, and the member count;</li>
 *   <li>the fixture's {@code [agent] status_lines}, each verbatim, read for
 *       comparison from the derived FILE and anchored to a literal of the
 *       fixture manifest;</li>
 *   <li>no stale-derived-data line: the file a home clone wrote is current.</li>
 * </ul>
 *
 * <p>The hook count is read from the plugin's {@code hooks/hooks.json} and
 * its {@code hooks/} directory and compared with the count recorded here at
 * MRC-4: one SessionStart command, one PostToolUse command, two scripts.
 *
 * <p>When this checkout's project home holds no tla-spec-dev plugin, or one
 * whose skt predates the mono-repo section, the node FAILS as NOT RUN and
 * publishes {@code sktSection=not-checked: ...} (MRC-17, #496): no skt ran,
 * so there is nothing to pass on. A laptop gets the plugin from
 * {@code project resolve}; a CI runner has no project home, so the workflow
 * lays the plugin source down at the same path, pinned by sha ({@code TSD_SHA}
 * in {@code .github/workflows/ci.yml}, #500).
 *
 * <p>Registered LAST in the graph. No other node reads what this one
 * publishes, and a failed node stops every node planned after it, so placed
 * before the five build nodes a missing plugin kept them from starting.
 */
public class MonoRepoSktStatus {
    static final String ID = "mono.repo.skt.status";

    /** The first {@code [agent] status_lines} entry of examples/hello-mono-repo, as the manifest writes it. */
    static final String FIXTURE_STATUS_LINE = "build: skt moon run cli:build   check: skt moon run workflows:smoke";

    /** Hook registrations the plugin's manifest held before MRC-14, by event. */
    static final Map<String, Integer> HOOKS_RECORDED = Map.of("SessionStart", 1, "PostToolUse", 1);
    /** Files under the plugin's hooks/ before MRC-14. */
    static final List<String> HOOK_FILES_RECORDED = List.of("hooks.json", "skt-post-tool.sh", "skt-session-start.sh");

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.worktree.home", "mono.repo.derived.data")
            .tags("mono-repo", "skt", "session-start", "no-new-hook")
            .sideEffects("fs:tmp")
            .timeout("180s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String sandbox = ctx.get("env.prepared", "home").orElse(null);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String head = ctx.get("mono.repo.fixture.published", "head").orElse(null);
            if (sandbox == null || scratch == null || head == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path project = Path.of(scratch).resolve("project-a");
            Path child = project.resolve(".skill-manager");
            Path file = child.resolve("cache").resolve("mono-repos").resolve(MonoRepoSupport.REPO + ".json");

            // The derived file of the CHILD home: written when its checkout was provisioned.
            JsonNode doc = Files.isRegularFile(file) ? MonoRepoSupport.readJson(file) : null;
            boolean childFile = doc != null
                    && "worktree".equals(doc.path("holding").asText())
                    && MonoRepoSupport.real(Path.of(doc.path("home").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(child))
                    && MonoRepoSupport.real(Path.of(doc.path("checkout").path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(child.resolve("repos").resolve(MonoRepoSupport.REPO)))
                    && head.equals(doc.path("derived").path("commit").asText())
                    && doc.path("members").size() == 2;
            List<String> statusLines = new ArrayList<>();
            if (doc != null) {
                for (JsonNode line : doc.path("agent").path("status_lines")) statusLines.add(line.asText());
            }
            boolean fixtureLines = !statusLines.isEmpty()
                    && FIXTURE_STATUS_LINE.equals(statusLines.get(0));

            // No new hook: the manifest and the directory, against the recorded count.
            Path plugin = null;
            String notChecked = null;
            try {
                plugin = SessionHooksKit.pluginSource();
            } catch (java.io.IOException noPlugin) {
                notChecked = "this checkout's project home holds no tla-spec-dev plugin (" + noPlugin.getMessage() + ")";
            }
            // MRC-17 (#496): every check below starts FALSE and becomes true
            // only by being observed. They used to start true, so a home with
            // no plugin, or with an skt older than the section, gave a green
            // node with no hook read and no skt output.
            boolean hooksUnchanged = false;
            String hooksSeen = "not read";
            if (plugin != null) {
                JsonNode manifest = MonoRepoSupport.readJson(plugin.resolve("hooks/hooks.json"));
                java.util.Map<String, Integer> seen = new java.util.TreeMap<>();
                if (manifest != null) {
                    for (Map.Entry<String, JsonNode> event : manifest.path("hooks").properties()) {
                        int count = 0;
                        for (JsonNode group : event.getValue()) count += group.path("hooks").size();
                        seen.put(event.getKey(), count);
                    }
                }
                List<String> files;
                try (Stream<Path> s = Files.list(plugin.resolve("hooks"))) {
                    files = s.map(p -> p.getFileName().toString()).sorted().toList();
                }
                hooksSeen = seen + " " + files;
                hooksUnchanged = seen.equals(new java.util.TreeMap<>(HOOKS_RECORDED))
                        && files.equals(HOOK_FILES_RECORDED)
                        && !Files.exists(plugin.resolve("skills/mono-repo/hooks"));
                if (!Files.isRegularFile(plugin.resolve("skills/skt/src/skt/monorepo.py"))) {
                    notChecked = "the skt in " + plugin + " predates the mono-repo section (no "
                            + "skills/skt/src/skt/monorepo.py); sync the project home's tla-spec-dev";
                }
            }

            boolean sectionPrinted = false;
            boolean repositoryLine = false;
            boolean linesVerbatim = false;
            boolean noStaleLine = false;
            boolean exitedZero = false;
            NodeResult result;
            SessionHooksKit.Run run = null;
            if (notChecked == null) {
                ProcessBuilder pb = new ProcessBuilder(SessionHooksKit.python(),
                        plugin.resolve("skills/skt/src/skt/cli.py").toString(), "status")
                        .directory(project.toFile());
                Map<String, String> env = pb.environment();
                env.clear();
                SmEnv.alsoRedirectPosixHome(pb, Path.of(sandbox));
                env.put("PATH", Path.of(SessionHooksKit.python()).getParent() + ":/usr/bin:/bin");
                run = SessionHooksKit.run(ctx, "skt-status", pb, null, 90);
                String out = run.stdout();
                exitedZero = run.exit() == 0;
                sectionPrinted = out.contains("\nmono-repos ") && out.contains("the `mono-repo` skill");
                repositoryLine = out.contains("\n  " + MonoRepoSupport.REPO + "@" + head.substring(0, 7)
                        + " worktree, writable") && out.contains("2 members");
                linesVerbatim = !statusLines.isEmpty();
                for (String line : statusLines) linesVerbatim &= out.contains("\n    | " + line + "\n");
                noStaleLine = !out.contains("derived data is stale") && !out.contains("no derived data");
            }

            boolean pass = childFile && fixtureLines && hooksUnchanged && exitedZero && sectionPrinted
                    && repositoryLine && linesVerbatim && noStaleLine;
            result = pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, (notChecked == null ? "" : "NOT RUN: " + notChecked + ". ")
                            + "hooks=" + hooksSeen + " notChecked=" + notChecked + " stdout="
                            + (run == null ? null : SessionHooksKit.head(run.stdout())));
            if (run != null) result = result.process(run.proc());
            return result
                    .assertion("skt_status_was_run_against_this_home", notChecked == null)
                    .assertion("child_home_derived_file_describes_its_worktree", childFile)
                    .assertion("derived_file_carries_the_fixture_status_lines", fixtureLines)
                    .assertion("plugin_hook_registrations_and_scripts_unchanged", hooksUnchanged)
                    .assertion("skt_status_exits_zero", exitedZero)
                    .assertion("skt_status_prints_the_mono_repo_section", sectionPrinted)
                    .assertion("section_names_commit_holding_and_members", repositoryLine)
                    .assertion("agent_status_lines_printed_verbatim", linesVerbatim)
                    .assertion("no_stale_derived_data_line", noStaleLine)
                    .publish("sktSection", notChecked == null ? "checked" : "not-checked: " + notChecked)
                    .publish("hooks", hooksSeen);
        });
    }
}
