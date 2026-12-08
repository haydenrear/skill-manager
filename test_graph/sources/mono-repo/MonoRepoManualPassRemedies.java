///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoSupport.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * MRC-21 (#504): what the manual acceptance pass ran and no node did. Each
 * part follows a printed remedy, or reads a line an operator reads, through
 * the CLI.
 *
 * <ol>
 *   <li><b>MAN-5, MAN-3.</b> A home made with {@code home clone --cache
 *       repos=link} holds the repository as a link. The two commands its
 *       write refusal prints ({@code cache set repos shared}, then {@code
 *       cache apply}) are run, and the home then holds a git worktree.
 *       {@code repo show}, {@code cache describe} and
 *       {@code cache/applied-shape.json} say the same mode before and after.
 *   </li>
 *   <li><b>MAN-4.</b> A project that is the mono-repo, resolved with
 *       {@code project resolve --skip-gateway}: the member skill is in the
 *       project's agent directory when resolve returns.</li>
 *   <li><b>MAN-10.</b> In that project, {@code repo publish --dry-run
 *       --no-pr} with one member edit and one stray file names the stray
 *       file, lists no file of the project's own home, and promises no pull
 *       request.</li>
 * </ol>
 *
 * <p>Every home here is made by this node under the fixture's scratch
 * directory; none is the {@code env.prepared} home.
 */
public class MonoRepoManualPassRemedies {
    static final String ID = "mono.repo.manual.pass.remedies";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.fixture.published")
            .tags("mono-repo", "cache", "project", "publish")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: the homes and the project are made here.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String bare = ctx.get("mono.repo.fixture.published", "bare").orElse(null);
            if (scratch == null || bare == null) return NodeResult.fail(ID, "missing upstream context");
            Path base = Path.of(scratch).resolve("mrc21");
            String repo = MonoRepoSupport.REPO;

            // ---- MAN-5 / MAN-3: link -> a checkout of its own, by the printed remedy
            Path parent = base.resolve("parent").resolve(".skill-manager");
            Path linked = base.resolve("linked").resolve(".skill-manager");
            Files.createDirectories(parent);
            ProcessRecord install = MonoRepoSupport.sm(ctx, "install", parent.toString(),
                    "install", "git+file://" + bare, "--yes");
            ProcessRecord clone = MonoRepoSupport.sm(ctx, "clone-link", parent.toString(),
                    "home", "clone", "--from", parent.toString(), "--to", linked.toString(),
                    "--cache", "repos=link");
            MonoRepoSupport.sm(ctx, "show-linked", linked.toString(), "repo", "show", repo, "--json");
            JsonNode showLinked = MonoRepoSupport.json(ctx, "show-linked");
            MonoRepoSupport.sm(ctx, "describe-linked", linked.toString(), "cache", "describe", "--json");
            JsonNode describedLinked = reposRow(MonoRepoSupport.json(ctx, "describe-linked"));
            boolean linkAgreesEverywhere = showLinked != null
                    && "link".equals(showLinked.path("holding").asText())
                    && "link".equals(describedLinked.path("mode").asText())
                    && "link".equals(describedLinked.path("observed").asText())
                    && describedLinked.path("in_sync").asBoolean(false)
                    && "link".equals(appliedRepos(linked));

            // A write is refused, and the refusal prints both commands.
            ProcessRecord refused = MonoRepoSupport.sm(ctx, "publish-refused", linked.toString(),
                    "repo", "publish", repo, "--ticket", "MRC-21", "--dry-run", "--no-pr");
            String refusal = MonoRepoSupport.log(ctx, "publish-refused");
            boolean refusalPrintsTheRemedy = refused.exitCode() != 0
                    && refusal.contains("cache set repos shared --home " + linked)
                    && refusal.contains("cache apply --home " + linked);

            ProcessRecord set = MonoRepoSupport.sm(ctx, "cache-set", linked.toString(),
                    "cache", "set", "repos", "shared", "--home", linked.toString());
            ProcessRecord apply = MonoRepoSupport.sm(ctx, "cache-apply", linked.toString(),
                    "cache", "apply", "--home", linked.toString());
            MonoRepoSupport.sm(ctx, "show-after", linked.toString(), "repo", "show", repo, "--json");
            JsonNode showAfter = MonoRepoSupport.json(ctx, "show-after");
            MonoRepoSupport.sm(ctx, "describe-after", linked.toString(), "cache", "describe", "--json");
            JsonNode describedAfter = reposRow(MonoRepoSupport.json(ctx, "describe-after"));
            Path own = linked.resolve("repos").resolve(repo);
            boolean remedyGivesACheckout = set.exitCode() == 0 && apply.exitCode() == 0
                    && MonoRepoSupport.isLinkedWorktree(own)
                    && showAfter != null && "worktree".equals(showAfter.path("holding").asText());
            boolean sharedAgreesEverywhere = "shared".equals(describedAfter.path("mode").asText())
                    && "shared".equals(describedAfter.path("observed").asText())
                    && describedAfter.path("in_sync").asBoolean(false)
                    && "shared".equals(appliedRepos(linked));
            ProcessRecord verify = MonoRepoSupport.sm(ctx, "verify-after", linked.toString(),
                    "home", "verify", "--home", linked.toString(), "--against", parent.toString());
            ProcessRecord allowed = MonoRepoSupport.sm(ctx, "publish-allowed", linked.toString(),
                    "repo", "publish", repo, "--ticket", "MRC-21", "--dry-run", "--no-pr");
            boolean writeIsNoLongerRefused = allowed.exitCode() == 0 && verify.exitCode() == 0;

            // ---- MAN-4: project resolve with no gateway projects the members
            Path project = base.resolve("project");
            Path projectHome = project.resolve(".skill-manager");
            ProcessRecord cloneProject = MonoRepoSupport.git(ctx, "clone-project", base,
                    "clone", "-q", "file://" + bare, project.toString());
            Files.writeString(project.resolve("skill-project.toml"), "[project]\nname = \"mrc21-case1\"\n");
            MonoRepoSupport.git(ctx, "commit-project-file", project, "add", "skill-project.toml");
            MonoRepoSupport.git(ctx, "commit-project-file-2", project,
                    "-c", "user.email=graph@example.invalid", "-c", "user.name=graph",
                    "commit", "-q", "-m", "project file");
            Files.createDirectories(projectHome);
            ProcessRecord resolve = MonoRepoSupport.sm(ctx, "project-resolve", projectHome.toString(),
                    "project", "resolve", "--project-dir", project.toString(), "--skip-gateway");
            Path projected = project.resolve(".claude").resolve("skills").resolve(MonoRepoSupport.SKILL);
            boolean memberProjectedByResolve = resolve.exitCode() == 0
                    && Files.exists(projected.resolve("SKILL.md"))
                    && MonoRepoSupport.real(projected).equals(
                            MonoRepoSupport.real(project.resolve("skills").resolve(MonoRepoSupport.SKILL)));

            // ---- MAN-10: the home's own files are not listed as paths outside the members
            Files.writeString(project.resolve("skills").resolve(MonoRepoSupport.SKILL).resolve("SKILL.md"),
                    "\nedited by " + ID + "\n", StandardOpenOption.APPEND);
            Files.writeString(project.resolve("stray-outside-every-member.txt"), "stray\n");
            ProcessRecord dry = MonoRepoSupport.sm(ctx, "publish-dry", projectHome.toString(),
                    "repo", "publish", repo, "--ticket", "MRC-21", "--dry-run", "--no-pr", "--json");
            JsonNode plan = MonoRepoSupport.json(ctx, "publish-dry");
            String detail = plan == null ? "" : plan.path("detail").asText();
            boolean strayFileIsTheOneNamed = dry.exitCode() == 0
                    && detail.contains("1 changed path(s) outside")
                    && detail.contains("stray-outside-every-member.txt");
            boolean homeFilesAreNotListed = !detail.contains(".skill-manager/")
                    && !detail.contains(".claude/")
                    && detail.contains("of this project's own home");
            boolean noPullRequestPromised = !detail.contains("then open a pull request");
            boolean controlHomeIsInsideTheCheckout = Files.isDirectory(projectHome.resolve("installed"),
                    LinkOption.NOFOLLOW_LINKS);

            boolean pass = install.exitCode() == 0 && clone.exitCode() == 0 && linkAgreesEverywhere
                    && refusalPrintsTheRemedy && remedyGivesACheckout && sharedAgreesEverywhere
                    && writeIsNoLongerRefused && cloneProject.exitCode() == 0 && memberProjectedByResolve
                    && strayFileIsTheOneNamed && homeFilesAreNotListed && noPullRequestPromised
                    && controlHomeIsInsideTheCheckout;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "install rc=" + install.exitCode() + " clone rc=" + clone.exitCode()
                            + " set rc=" + set.exitCode() + " apply rc=" + apply.exitCode()
                            + " verify rc=" + verify.exitCode() + " resolve rc=" + resolve.exitCode()
                            + " holding after=" + (showAfter == null ? null : showAfter.path("holding"))
                            + " described after=" + describedAfter
                            + " publish detail=" + (detail.length() > 400 ? detail.substring(0, 400) + "..." : detail)))
                    .process(install).process(clone).process(refused).process(set).process(apply)
                    .process(verify).process(allowed).process(cloneProject).process(resolve).process(dry)
                    .assertion("setup_parent_home_installs_the_repository", install.exitCode() == 0)
                    .assertion("setup_clone_with_repos_link_exits_zero", clone.exitCode() == 0)
                    .assertion("link_reads_the_same_in_repo_show_describe_and_the_record", linkAgreesEverywhere)
                    .assertion("write_refusal_prints_cache_set_then_cache_apply", refusalPrintsTheRemedy)
                    .assertion("the_printed_remedy_gives_the_home_a_git_worktree", remedyGivesACheckout)
                    .assertion("shared_reads_the_same_in_repo_show_describe_and_the_record", sharedAgreesEverywhere)
                    .assertion("the_write_is_allowed_and_home_verify_passes_afterwards", writeIsNoLongerRefused)
                    .assertion("setup_project_cloned", cloneProject.exitCode() == 0)
                    .assertion("project_resolve_without_a_gateway_projects_the_member", memberProjectedByResolve)
                    .assertion("control_the_project_home_is_inside_the_checkout", controlHomeIsInsideTheCheckout)
                    .assertion("publish_dry_run_names_the_one_stray_file", strayFileIsTheOneNamed)
                    .assertion("publish_dry_run_lists_no_file_of_the_projects_own_home", homeFilesAreNotListed)
                    .assertion("publish_dry_run_with_no_pr_promises_no_pull_request", noPullRequestPromised);
        });
    }

    private static JsonNode reposRow(JsonNode doc) {
        if (doc != null) {
            for (JsonNode row : doc.path("classes")) {
                if ("repos".equals(row.path("class").asText())) return row;
            }
        }
        return MonoRepoSupport.JSON.missingNode();
    }

    /** The mode {@code cache/applied-shape.json} records for {@code repos}: what skt status prints. */
    private static String appliedRepos(Path home) {
        JsonNode record = MonoRepoSupport.readJson(home.resolve("cache").resolve("applied-shape.json"));
        if (record == null) return null;
        JsonNode direct = record.path("classes").path("repos").path("mode");
        if (!direct.isMissingNode()) return direct.asText();
        for (JsonNode row : record.path("classes")) {
            if ("repos".equals(row.path("class").asText())) return row.path("mode").asText();
        }
        return null;
    }
}
