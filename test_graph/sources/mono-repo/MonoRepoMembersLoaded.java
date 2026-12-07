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

/**
 * A mono-repo's members are loaded, listed and projected like any unit, from
 * inside the repository's checkout, with no error record (MRC-10, #473;
 * {@code MonoRepoInternal}'s {@code LoadMemberUnit}).
 *
 * <p>Read from the outside, three ways:
 *
 * <ul>
 *   <li>{@code list --json}: both members, each naming its repository and its
 *       path in it, and the unlisted manifest-bearing directory absent;</li>
 *   <li>{@code show <repo>/<unit> --json} and {@code show
 *       <repo>/<plugin>:<skill> --json}: the directory each reports is a path
 *       inside the ONE checkout;</li>
 *   <li>the agent projection the install made: the skill member's link in the
 *       sandboxed Claude skills directory resolves into the checkout.</li>
 * </ul>
 *
 * <p>"No error record" is read from the member records on disk after a
 * {@code sync} of everything, because NEEDS_GIT_MIGRATION was historically
 * written by the first sync and not by the install (#333). The sync must also
 * leave the checkout at the installed commit: syncing a mono-repo is a later
 * ticket's, and a member must not move apart from it.
 */
public class MonoRepoMembersLoaded {
    static final String ID = "mono.repo.members.loaded";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.installed")
            .tags("mono-repo", "list", "show", "projection")
            .sideEffects("fs:tmp")
            .timeout("300s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String claudeHome = ctx.get("env.prepared", "claudeHome").orElse(null);
            String checkoutRaw = ctx.get("mono.repo.installed", "checkout").orElse(null);
            String head = ctx.get("mono.repo.fixture.published", "head").orElse(null);
            if (home == null || claudeHome == null || checkoutRaw == null || head == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path root = Path.of(home);
            Path checkout = MonoRepoSupport.real(Path.of(checkoutRaw));
            String skill = MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL;
            String plugin = MonoRepoSupport.REPO + "/" + MonoRepoSupport.PLUGIN;
            String contained = plugin + ":" + MonoRepoSupport.CONTAINED;

            ProcessRecord list = MonoRepoSupport.sm(ctx, "list", home, "list", "--json");
            JsonNode units = MonoRepoSupport.json(ctx, "list") == null ? null
                    : MonoRepoSupport.json(ctx, "list").path("units");
            JsonNode skillRow = MonoRepoSupport.byName(units, skill);
            JsonNode pluginRow = MonoRepoSupport.byName(units, plugin);
            boolean listed = list.exitCode() == 0 && units != null && units.size() == 2
                    && "skill".equals(skillRow.path("kind").asText())
                    && "plugin".equals(pluginRow.path("kind").asText());
            boolean listSaysWhichRepository = MonoRepoSupport.REPO.equals(skillRow.path("repository").asText())
                    && ("skills/" + MonoRepoSupport.SKILL).equals(skillRow.path("path").asText())
                    && MonoRepoSupport.REPO.equals(pluginRow.path("repository").asText())
                    && ("plugins/" + MonoRepoSupport.PLUGIN).equals(pluginRow.path("path").asText());
            boolean unlistedIsNotListed = units != null && list.exitCode() == 0;
            if (units != null) {
                for (JsonNode row : units) {
                    if (row.path("name").asText().contains(MonoRepoSupport.UNLISTED_NAME)) unlistedIsNotListed = false;
                }
            }

            ProcessRecord showSkill = MonoRepoSupport.sm(ctx, "show-skill", home, "show", skill, "--json");
            JsonNode skillDoc = MonoRepoSupport.json(ctx, "show-skill");
            boolean skillLoadedFromCheckout = showSkill.exitCode() == 0 && skillDoc != null
                    && MonoRepoSupport.real(Path.of(skillDoc.path("path").asText("/nonexistent")))
                            .equals(checkout.resolve("skills").resolve(MonoRepoSupport.SKILL))
                    && MonoRepoSupport.REPO.equals(skillDoc.path("repository").asText());
            ProcessRecord showContained = MonoRepoSupport.sm(ctx, "show-contained", home, "show", contained, "--json");
            JsonNode containedDoc = MonoRepoSupport.json(ctx, "show-contained");
            boolean containedLoadedFromCheckout = showContained.exitCode() == 0 && containedDoc != null
                    && MonoRepoSupport.real(Path.of(containedDoc.path("path").asText("/nonexistent")))
                            .equals(checkout.resolve("plugins").resolve(MonoRepoSupport.PLUGIN)
                                    .resolve("skills").resolve(MonoRepoSupport.CONTAINED));

            // The projection the install made, in the sandboxed agent home.
            Path projected = Path.of(claudeHome).resolve(".claude").resolve("skills").resolve(MonoRepoSupport.SKILL);
            boolean projectedIntoCheckout = Files.isSymbolicLink(projected)
                    && MonoRepoSupport.real(projected).equals(checkout.resolve("skills").resolve(MonoRepoSupport.SKILL))
                    && Files.isRegularFile(projected.resolve("SKILL.md"));

            // Sync everything, then read the records: no error kind, and the
            // checkout did not move.
            ProcessRecord sync = MonoRepoSupport.sm(ctx, "sync-all", home, "sync");
            Path records = root.resolve("installed").resolve(MonoRepoSupport.REPO);
            JsonNode skillRecord = MonoRepoSupport.readJson(records.resolve(MonoRepoSupport.SKILL + ".json"));
            JsonNode pluginRecord = MonoRepoSupport.readJson(records.resolve(MonoRepoSupport.PLUGIN + ".json"));
            boolean noErrorRecord = MonoRepoSupport.errorCount(skillRecord) == 0
                    && MonoRepoSupport.errorCount(pluginRecord) == 0;
            boolean noGitMigration = skillRecord != null && pluginRecord != null
                    && !skillRecord.toString().contains("NEEDS_GIT_MIGRATION")
                    && !pluginRecord.toString().contains("NEEDS_GIT_MIGRATION");
            MonoRepoSupport.git(ctx, "head-after-sync", checkout, "rev-parse", "HEAD");
            boolean checkoutDidNotMove = head.equals(MonoRepoSupport.log(ctx, "head-after-sync").strip());
            boolean stillOneCheckout = MonoRepoSupport.gitEntries(root.resolve("repos")).size() == 1
                    && !Files.exists(root.resolve("skills").resolve(MonoRepoSupport.SKILL));

            boolean pass = listed && listSaysWhichRepository && unlistedIsNotListed && skillLoadedFromCheckout
                    && containedLoadedFromCheckout && projectedIntoCheckout && sync.exitCode() == 0
                    && noErrorRecord && noGitMigration && checkoutDidNotMove && stillOneCheckout;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "list rc=" + list.exitCode() + " units=" + units
                            + " show rc=" + showSkill.exitCode() + "/" + showContained.exitCode()
                            + " sync rc=" + sync.exitCode()
                            + " skillErrors=" + (skillRecord == null ? null : skillRecord.path("errors"))
                            + " pluginErrors=" + (pluginRecord == null ? null : pluginRecord.path("errors"))))
                    .process(list).process(showSkill).process(showContained).process(sync)
                    .assertion("both_members_listed_like_any_unit", listed)
                    .assertion("list_says_which_repository_and_path", listSaysWhichRepository)
                    .assertion("unlisted_manifest_directory_is_not_listed", unlistedIsNotListed)
                    .assertion("skill_member_loaded_from_inside_the_checkout", skillLoadedFromCheckout)
                    .assertion("contained_skill_of_member_plugin_addressed_by_qualified_name", containedLoadedFromCheckout)
                    .assertion("skill_member_projected_into_agent_from_the_checkout", projectedIntoCheckout)
                    .assertion("sync_all_exits_zero", sync.exitCode() == 0)
                    .assertion("no_error_record_on_any_member_after_sync", noErrorRecord)
                    .assertion("no_needs_git_migration_after_sync", noGitMigration)
                    .assertion("sync_all_left_the_checkout_at_the_installed_commit", checkoutDidNotMove)
                    .assertion("still_one_checkout_and_no_copy_after_sync", stillOneCheckout);
        });
    }
}
