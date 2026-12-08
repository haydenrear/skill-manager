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
 * {@code skill-manager install git+file://<bare>} of a mono-repo gives the
 * home ONE checkout and one record per member (MRC-10, #473;
 * {@code MonoRepoInternal}'s {@code InstallMonoRepo}).
 *
 * <p>The control arm is read first: before the install, {@code repo list}
 * reports no mono-repo and the home holds no git repository under
 * {@code repos/}. Without it, a home that already held the checkout would
 * turn the assertions green with the install having done nothing.
 *
 * <p>What "one checkout" means here: exactly one {@code .git} below
 * {@code <home>/repos}, none below {@code skills/} or {@code plugins/}, and
 * no member directory under either. A member is a path inside the checkout.
 */
public class MonoRepoInstalled {
    static final String ID = "mono.repo.installed";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ACTION)
            .dependsOn("mono.repo.fixture.published")
            .tags("mono-repo", "install", "git")
            .sideEffects("fs:tmp")
            .timeout("240s")
            // Not replayable: a second install of an installed mono-repo is
            // refused, and the control arm needs the home as it was before.
            .rerun(false)
            .output("checkout", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String bare = ctx.get("mono.repo.fixture.published", "bare").orElse(null);
            String head = ctx.get("mono.repo.fixture.published", "head").orElse(null);
            if (home == null || bare == null || head == null) return NodeResult.fail(ID, "missing upstream context");
            Path root = Path.of(home);
            Path repos = root.resolve("repos");
            Path checkout = repos.resolve(MonoRepoSupport.REPO);

            // Control: nothing is installed yet.
            ProcessRecord before = MonoRepoSupport.sm(ctx, "list-before", home, "repo", "list", "--json");
            JsonNode beforeDoc = MonoRepoSupport.json(ctx, "list-before");
            boolean listedNothing = before.exitCode() == 0 && beforeDoc != null
                    && beforeDoc.path("repos").isArray() && beforeDoc.path("repos").size() == 0;
            // A directory that is not yet a home refuses 'repo list' with
            // not_a_home: that is no mono-repo listed. MRC-17 (#496): only when
            // the directory this node is about to install into really holds
            // nothing a mono-repo could be recorded in. The refusal alone used
            // to satisfy the control, so a home the command could not see (a
            // wrong path, a damaged home) read as "nothing installed".
            boolean holdsNoRecords = !Files.exists(root.resolve("installed"))
                    && !Files.exists(repos) && !Files.exists(root.resolve("units.lock.toml"));
            boolean refusedNotAHome = before.exitCode() != 0 && beforeDoc != null
                    && "not_a_home".equals(beforeDoc.path("error").asText()) && holdsNoRecords;
            boolean controlNoRepoListed = listedNothing || refusedNotAHome;
            boolean controlNoCheckout = MonoRepoSupport.gitEntries(repos).isEmpty();

            ProcessRecord install = MonoRepoSupport.sm(ctx, "install", home,
                    "install", "git+file://" + bare, "--yes");

            List<Path> gitUnderRepos = MonoRepoSupport.gitEntries(repos);
            boolean oneCheckout = gitUnderRepos.size() == 1
                    && gitUnderRepos.get(0).equals(checkout.resolve(".git"))
                    && Files.isDirectory(checkout.resolve(".git"));
            boolean noCopyApart = MonoRepoSupport.gitEntries(root.resolve("skills")).isEmpty()
                    && MonoRepoSupport.gitEntries(root.resolve("plugins")).isEmpty()
                    && !Files.exists(root.resolve("skills").resolve(MonoRepoSupport.SKILL))
                    && !Files.exists(root.resolve("plugins").resolve(MonoRepoSupport.PLUGIN));

            Path installed = root.resolve("installed");
            JsonNode repoRecord = MonoRepoSupport.readJson(installed.resolve(MonoRepoSupport.REPO + ".json"));
            JsonNode skillRecord = MonoRepoSupport.readJson(
                    installed.resolve(MonoRepoSupport.REPO).resolve(MonoRepoSupport.SKILL + ".json"));
            JsonNode pluginRecord = MonoRepoSupport.readJson(
                    installed.resolve(MonoRepoSupport.REPO).resolve(MonoRepoSupport.PLUGIN + ".json"));
            boolean repoRecorded = repoRecord != null && "REPO".equals(repoRecord.path("unitKind").asText())
                    && head.equals(repoRecord.path("gitHash").asText());
            // *.projections.json is the projection record (OHV-2), not a member record.
            boolean memberRecordsOnly = MonoRepoSupport.children(installed.resolve(MonoRepoSupport.REPO)).stream()
                    .filter(name -> !name.endsWith(".projections.json"))
                    .toList()
                    .equals(List.of(MonoRepoSupport.PLUGIN + ".json", MonoRepoSupport.SKILL + ".json"));
            boolean skillNamesRepositoryAndPath = skillRecord != null && repoRecord != null
                    && (MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL).equals(skillRecord.path("name").asText())
                    && ("skills/" + MonoRepoSupport.SKILL).equals(skillRecord.path("subpath").asText())
                    && !skillRecord.path("repository").asText().isBlank()
                    && skillRecord.path("repository").asText().equals(repoRecord.path("repository").asText());
            boolean pluginNamesRepositoryAndPath = pluginRecord != null && repoRecord != null
                    && ("plugins/" + MonoRepoSupport.PLUGIN).equals(pluginRecord.path("subpath").asText())
                    && pluginRecord.path("repository").asText().equals(repoRecord.path("repository").asText());
            boolean membersAtTheRepositoryCommit = skillRecord != null && pluginRecord != null
                    && head.equals(skillRecord.path("gitHash").asText())
                    && head.equals(pluginRecord.path("gitHash").asText());

            boolean pass = controlNoRepoListed && controlNoCheckout && install.exitCode() == 0 && oneCheckout
                    && noCopyApart && repoRecorded && memberRecordsOnly && skillNamesRepositoryAndPath
                    && pluginNamesRepositoryAndPath && membersAtTheRepositoryCommit;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "install rc=" + install.exitCode() + " .git under repos/=" + gitUnderRepos
                            + " records=" + MonoRepoSupport.children(installed.resolve(MonoRepoSupport.REPO))))
                    .process(before).process(install)
                    .assertion("control_no_mono_repo_listed_before_install", controlNoRepoListed)
                    .assertion("control_no_checkout_before_install", controlNoCheckout)
                    .assertion("install_exits_zero", install.exitCode() == 0)
                    .assertion("exactly_one_checkout_under_repos", oneCheckout)
                    .assertion("no_member_copied_into_skills_or_plugins", noCopyApart)
                    .assertion("repository_recorded_at_installed_commit", repoRecorded)
                    .assertion("one_record_per_listed_member_and_no_other", memberRecordsOnly)
                    .assertion("skill_record_names_repository_and_path", skillNamesRepositoryAndPath)
                    .assertion("plugin_record_names_repository_and_path", pluginNamesRepositoryAndPath)
                    .assertion("members_recorded_at_the_repository_commit", membersAtTheRepositoryCommit)
                    .publish("checkout", checkout.toString());
        });
    }
}
