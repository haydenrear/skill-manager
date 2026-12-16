///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoSupport.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Installing a mono-repo writes its derived data (MRC-14, #477;
 * {@code MonoRepoInternal}'s {@code DerivedFrom} and
 * {@code DerivedDataIsNeverStale}): one file per mono-repo per home,
 * {@code <home>/cache/mono-repos/<repo>.json}, holding what an agent needs to
 * orient without running anything.
 *
 * <p>Read from DISK, not from a report: the file is opened and its members,
 * source roots and {@code [agent]} lines are compared with what the fixture
 * holds. Then {@code repo show --json}, a separate process, is asked whether
 * that file is current and whether it would say the same thing; the two are
 * produced by one function and must agree on every section.
 *
 * <p>Controls: the file is not inside the checkout, git neither tracks nor
 * sees anything derived in the checkout's tree (it is never committed), and
 * {@code repo list} does not take the directory that holds it for a mono-repo.
 */
public class MonoRepoDerivedDataWritten {
    static final String ID = "mono.repo.derived.data";

    /** The first {@code [agent] status_lines} entry of examples/hello-mono-repo. */
    static final String FIXTURE_STATUS_LINE = "build: skt moon run cli:build   check: skt moon run workflows:smoke";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.installed")
            .tags("mono-repo", "derived-data", "agent-table")
            .sideEffects("fs:tmp")
            .timeout("180s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String checkoutRaw = ctx.get("mono.repo.installed", "checkout").orElse(null);
            String head = ctx.get("mono.repo.fixture.published", "head").orElse(null);
            if (home == null || checkoutRaw == null || head == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path checkout = MonoRepoSupport.real(Path.of(checkoutRaw));
            Path file = Path.of(home).resolve("cache").resolve("mono-repos")
                    .resolve(MonoRepoSupport.REPO + ".json");

            boolean fileWritten = Files.isRegularFile(file);
            JsonNode doc = fileWritten ? MonoRepoSupport.readJson(file) : null;
            if (doc == null) {
                return NodeResult.fail(ID, "no readable derived file at " + file)
                        .assertion("derived_file_written_by_install", false);
            }
            boolean outsideTheCheckout = !MonoRepoSupport.real(file).startsWith(checkout);
            // Nothing derived is tracked by, or left untracked in, the checkout.
            MonoRepoSupport.git(ctx, "checkout-tracked", checkout, "ls-files");
            MonoRepoSupport.git(ctx, "checkout-status", checkout, "status", "--porcelain", "--ignored");
            String inTheTree = MonoRepoSupport.log(ctx, "checkout-tracked") + MonoRepoSupport.log(ctx, "checkout-status");
            boolean checkoutIsClean = inTheTree.contains("skill-manager-repo.toml")
                    && !inTheTree.contains("mono-repos") && !inTheTree.contains(MonoRepoSupport.REPO + ".json");

            JsonNode header = doc.path("derived");
            boolean headerNamesCommitAndFile = head.equals(header.path("commit").asText())
                    && MonoRepoSupport.real(Path.of(header.path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(file))
                    && header.path("schema").asInt(0) >= 1
                    && !header.path("generated_at").asText("").isBlank();

            JsonNode members = doc.path("members");
            JsonNode skill = MonoRepoSupport.byName(members, MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL);
            JsonNode plugin = MonoRepoSupport.byName(members, MonoRepoSupport.REPO + "/" + MonoRepoSupport.PLUGIN);
            boolean namesEveryMember = members.size() == 2
                    && "skill".equals(skill.path("kind").asText())
                    && ("skills/" + MonoRepoSupport.SKILL).equals(skill.path("path").asText())
                    && "plugin".equals(plugin.path("kind").asText())
                    && ("plugins/" + MonoRepoSupport.PLUGIN).equals(plugin.path("path").asText())
                    && skill.path("holds_flat_name").isBoolean() && plugin.path("holds_flat_name").isBoolean();
            boolean namesTheContainedSkill = plugin.path("skills").size() == 1
                    && (MonoRepoSupport.REPO + "/" + MonoRepoSupport.PLUGIN + ":" + MonoRepoSupport.CONTAINED)
                            .equals(plugin.path("skills").get(0).path("name").asText());
            boolean unlistedIsNotNamed = !members.toString().contains(MonoRepoSupport.UNLISTED_NAME);
            boolean namesTheCheckoutAndSource = MonoRepoSupport.real(
                            Path.of(doc.path("checkout").path("path").asText("/nonexistent"))).equals(checkout)
                    && doc.path("checkout").path("writable").asBoolean(false)
                    && "primary".equals(doc.path("holding").asText())
                    && doc.path("source_roots").toString().contains("\"path\":\"cli\"");
            boolean namesTheRunnerAndCache = doc.path("build").path("declared").asBoolean(false)
                    && "moon".equals(doc.path("build").path("runner").asText())
                    && !doc.path("build").path("run_log").asText("").isBlank()
                    && doc.path("build").path("workflows").isArray()
                    && !doc.path("build").path("cache").path("mode").asText("").isBlank()
                    && doc.path("cache").path("classes").toString().contains("\"class\":\"repos\"");

            // The [agent] table of the fixture, as validated.
            JsonNode agent = doc.path("agent");
            boolean agentTable = agent.path("declared").asBoolean(false)
                    && !agent.path("summary").asText("").isBlank()
                    && agent.path("status_lines").size() >= 1
                    && FIXTURE_STATUS_LINE.equals(agent.path("status_lines").get(0).asText())
                    && agent.path("entry_points").size() >= 1
                    && agent.path("notes").path("present").asBoolean(false);
            boolean entryPointsAreInTheCheckout = agent.path("entry_points").size() >= 1;
            for (JsonNode entry : agent.path("entry_points")) {
                entryPointsAreInTheCheckout &= entry.path("present").asBoolean(false)
                        && Files.exists(checkout.resolve(entry.path("path").asText("/nonexistent")));
            }

            // A separate process: is the file current, and does it say the same?
            ProcessRecord show = MonoRepoSupport.sm(ctx, "show", home, "repo", "show", MonoRepoSupport.REPO, "--json");
            JsonNode shown = MonoRepoSupport.json(ctx, "show");
            boolean showSaysCurrent = show.exitCode() == 0 && shown != null
                    && shown.path("derived").path("current").asBoolean(false)
                    && head.equals(shown.path("derived").path("commit").asText())
                    && MonoRepoSupport.real(Path.of(shown.path("derived").path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(file));
            boolean sameAsRepoShow = shown != null;
            // The sections no later node of this graph changes in the shared root
            // home; the unit suite compares the whole document.
            for (String section : List.of("name", "version", "holding", "checkout", "source_roots", "members",
                    "agent", "tables")) {
                sameAsRepoShow &= shown != null && doc.path(section).equals(shown.path(section));
            }
            boolean noStaleProblem = shown != null && !shown.path("problems").toString().contains("derived data");

            ProcessRecord check = MonoRepoSupport.sm(ctx, "derive-check", home,
                    "repo", "derive", MonoRepoSupport.REPO, "--check");
            ProcessRecord list = MonoRepoSupport.sm(ctx, "list", home, "repo", "list", "--json");
            JsonNode listed = MonoRepoSupport.json(ctx, "list");
            boolean derivedDirIsNotAMonoRepo = list.exitCode() == 0 && listed != null
                    && !MonoRepoSupport.byName(listed.path("repos"), MonoRepoSupport.REPO).isMissingNode()
                    && MonoRepoSupport.byName(listed.path("repos"), "mono-repos").isMissingNode()
                    && !Files.exists(Path.of(home).resolve("repos").resolve("mono-repos"));

            boolean pass = outsideTheCheckout && checkoutIsClean && headerNamesCommitAndFile && namesEveryMember
                    && namesTheContainedSkill && unlistedIsNotNamed && namesTheCheckoutAndSource
                    && namesTheRunnerAndCache && agentTable && entryPointsAreInTheCheckout && showSaysCurrent
                    && sameAsRepoShow && noStaleProblem && check.exitCode() == 0 && derivedDirIsNotAMonoRepo;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "derived=" + header + " members=" + members + " agent=" + agent
                            + " show.derived=" + (shown == null ? null : shown.path("derived"))))
                    .process(show).process(check).process(list)
                    .assertion("derived_file_written_by_install", true)
                    .assertion("control_file_is_outside_the_checkout", outsideTheCheckout)
                    .assertion("control_nothing_derived_is_in_the_checkout_tree", checkoutIsClean)
                    .assertion("header_names_the_commit_and_the_file", headerNamesCommitAndFile)
                    .assertion("names_every_member_with_kind_path_and_flat_name", namesEveryMember)
                    .assertion("names_the_contained_skill_below_its_plugin", namesTheContainedSkill)
                    .assertion("unlisted_directory_is_not_named", unlistedIsNotNamed)
                    .assertion("names_the_checkout_and_the_source_root", namesTheCheckoutAndSource)
                    .assertion("names_the_runner_its_store_mode_and_the_run_log", namesTheRunnerAndCache)
                    .assertion("agent_table_of_the_fixture_is_carried", agentTable)
                    .assertion("agent_entry_points_are_in_the_checkout", entryPointsAreInTheCheckout)
                    .assertion("repo_show_reports_the_file_current", showSaysCurrent)
                    .assertion("file_and_repo_show_agree_on_every_section", sameAsRepoShow)
                    .assertion("no_stale_derived_data_problem", noStaleProblem)
                    .assertion("repo_derive_check_exits_zero", check.exitCode() == 0)
                    .assertion("derived_directory_is_not_listed_as_a_mono_repo", derivedDirIsNotAMonoRepo)
                    .publish("file", file.toString());
        });
    }
}
