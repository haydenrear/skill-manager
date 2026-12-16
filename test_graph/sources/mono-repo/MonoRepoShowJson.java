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
 * {@code repo show <name> --json} is what an agent, and a code indexer, read
 * to find a mono-repo (MRC-10, #473): the checkout path, the commit, the
 * source roots, the members with their paths and kinds, and the effective
 * cache description.
 *
 * <p>Membership is the listed set ({@code MembershipIsExactlyTheListedSet}).
 * The fixture holds {@code fixtures/not-a-member/SKILL.md}; the control
 * assertion reads that file from the CHECKOUT, so "it is not a member" cannot
 * pass because the directory never arrived. A contained skill of the member
 * plugin is reported below its plugin, not as a member.
 *
 * <p>An unknown name exits non-zero and prints one JSON error document.
 */
public class MonoRepoShowJson {
    static final String ID = "mono.repo.show.json";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.installed")
            .tags("mono-repo", "repo-show", "json")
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

            ProcessRecord show = MonoRepoSupport.sm(ctx, "show", home, "repo", "show", MonoRepoSupport.REPO, "--json");
            JsonNode doc = MonoRepoSupport.json(ctx, "show");
            if (doc == null) {
                return NodeResult.fail(ID, "repo show --json printed no JSON document (rc=" + show.exitCode() + ")")
                        .process(show)
                        .assertion("show_prints_one_json_document", false);
            }
            boolean versionedShape = doc.path("schema").isInt() && doc.path("schema").asInt() >= 1;
            boolean identity = MonoRepoSupport.REPO.equals(doc.path("name").asText())
                    && "0.1.0".equals(doc.path("version").asText())
                    && "primary".equals(doc.path("holding").asText());
            boolean checkoutPath = MonoRepoSupport.real(Path.of(doc.path("checkout").path("path").asText("/nonexistent")))
                    .equals(checkout);
            boolean commit = head.equals(doc.path("checkout").path("commit").asText());

            JsonNode cli = MonoRepoSupport.JSON.missingNode();
            for (JsonNode source : doc.path("source_roots")) {
                if ("cli".equals(source.path("path").asText())) cli = source;
            }
            boolean sourceRoot = "python".equals(cli.path("language").asText())
                    && cli.path("present").asBoolean(false)
                    && MonoRepoSupport.real(Path.of(cli.path("absolute_path").asText("/nonexistent")))
                            .equals(checkout.resolve("cli"))
                    && Files.isRegularFile(checkout.resolve("cli").resolve("pyproject.toml"));

            JsonNode members = doc.path("members");
            JsonNode skill = MonoRepoSupport.byName(members, MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL);
            JsonNode plugin = MonoRepoSupport.byName(members, MonoRepoSupport.REPO + "/" + MonoRepoSupport.PLUGIN);
            boolean membersWithPathsAndKinds = members.size() == 2
                    && "skill".equals(skill.path("kind").asText())
                    && ("skills/" + MonoRepoSupport.SKILL).equals(skill.path("path").asText())
                    && "plugin".equals(plugin.path("kind").asText())
                    && ("plugins/" + MonoRepoSupport.PLUGIN).equals(plugin.path("path").asText());
            boolean containedBelowItsPlugin = plugin.path("skills").size() == 1
                    && (MonoRepoSupport.REPO + "/" + MonoRepoSupport.PLUGIN + ":" + MonoRepoSupport.CONTAINED)
                            .equals(plugin.path("skills").get(0).path("name").asText());

            // Control first: the unlisted directory DID arrive with the checkout.
            boolean controlUnlistedManifestIsInTheCheckout =
                    Files.isRegularFile(checkout.resolve(MonoRepoSupport.UNLISTED_DIR).resolve("SKILL.md"));
            boolean unlistedIsNotAMember = members.size() > 0;
            for (JsonNode member : members) {
                if (member.toString().contains(MonoRepoSupport.UNLISTED_NAME)) unlistedIsNotAMember = false;
            }
            boolean unlistedHasNoRecord = !Files.exists(Path.of(home).resolve("installed")
                    .resolve(MonoRepoSupport.REPO).resolve(MonoRepoSupport.UNLISTED_NAME + ".json"));

            JsonNode repos = MonoRepoSupport.JSON.missingNode();
            for (JsonNode row : doc.path("cache").path("classes")) {
                if ("repos".equals(row.path("class").asText())) repos = row;
            }
            boolean cacheDescription = doc.path("cache").path("classes").size() >= 7
                    && "shared".equals(repos.path("mode").asText())
                    && "monorepo".equals(repos.path("layer").asText());
            boolean declaredCacheDir = doc.path("cache").path("dirs").toString().contains("cli-build");
            boolean noProblems = doc.path("problems").isArray() && doc.path("problems").size() == 0;

            ProcessRecord unknown = MonoRepoSupport.sm(ctx, "show-unknown", home,
                    "repo", "show", "no-such-mono-repo", "--json");
            JsonNode unknownDoc = MonoRepoSupport.json(ctx, "show-unknown");
            boolean unknownRefused = unknown.exitCode() != 0 && unknownDoc != null
                    && unknownDoc.toString().contains("no-such-mono-repo");

            boolean pass = show.exitCode() == 0 && versionedShape && identity && checkoutPath && commit && sourceRoot
                    && membersWithPathsAndKinds && containedBelowItsPlugin && controlUnlistedManifestIsInTheCheckout
                    && unlistedIsNotAMember && unlistedHasNoRecord && cacheDescription && declaredCacheDir
                    && noProblems && unknownRefused;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "repo show rc=" + show.exitCode() + " members=" + members
                            + " checkout=" + doc.path("checkout") + " problems=" + doc.path("problems")))
                    .process(show).process(unknown)
                    .assertion("show_prints_one_json_document", true)
                    .assertion("show_exits_zero", show.exitCode() == 0)
                    .assertion("shape_is_versioned", versionedShape)
                    .assertion("names_repository_version_and_holding", identity)
                    .assertion("checkout_path_is_the_one_checkout", checkoutPath)
                    .assertion("commit_is_the_installed_commit", commit)
                    .assertion("source_root_reported_and_present", sourceRoot)
                    .assertion("members_with_paths_and_kinds", membersWithPathsAndKinds)
                    .assertion("contained_skill_reported_below_its_plugin", containedBelowItsPlugin)
                    .assertion("control_unlisted_manifest_is_in_the_checkout", controlUnlistedManifestIsInTheCheckout)
                    .assertion("unlisted_manifest_directory_is_not_a_member", unlistedIsNotAMember)
                    .assertion("unlisted_manifest_directory_has_no_record", unlistedHasNoRecord)
                    .assertion("effective_cache_description_says_repos_shared_by_monorepo_layer", cacheDescription)
                    .assertion("declared_cache_directory_reported", declaredCacheDir)
                    .assertion("no_problems_reported", noProblems)
                    .assertion("unknown_name_refused_with_one_json_document", unknownRefused);
        });
    }
}
