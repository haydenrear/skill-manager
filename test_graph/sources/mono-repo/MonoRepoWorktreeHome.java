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

/**
 * Case 2 of the two layouts (MRC-10, #473; {@code MonoRepoSyncInternal}'s
 * {@code ProvisionHomeCheckout}): the root home holds the ONE primary clone,
 * and a home cloned from it holds a detached git WORKTREE of that clone, not
 * a copy and not a second clone.
 *
 * <p>{@code home clone} is the command that makes the child home. What is
 * asserted about the result is what git says, not what skill-manager says:
 *
 * <ul>
 *   <li>the child's {@code repos/<name>/.git} is a FILE (a linked worktree),
 *       and the root's is still a directory;</li>
 *   <li>{@code git worktree list}, run in the root's primary clone, names the
 *       child's checkout;</li>
 *   <li>the child's HEAD is detached, at the commit the root is at;</li>
 *   <li>a file written in the child's checkout does not appear in the root's.
 *       This is what tells a worktree from a link, and it is read back from
 *       the root's tree, not from a report.</li>
 * </ul>
 *
 * <p>Then the CLI's view from the child home: {@code repo show --json} says
 * {@code worktree} and names the child's own checkout, and a member is loaded
 * from it.
 */
public class MonoRepoWorktreeHome {
    static final String ID = "mono.repo.worktree.home";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.installed")
            .tags("mono-repo", "home-clone", "worktree")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: the destination of `home clone` must not exist,
            // and the worktree it adds is registered in the root's clone.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String head = ctx.get("mono.repo.fixture.published", "head").orElse(null);
            String primaryRaw = ctx.get("mono.repo.installed", "checkout").orElse(null);
            if (home == null || scratch == null || head == null || primaryRaw == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path primary = Path.of(primaryRaw);
            Path child = Path.of(scratch).resolve("project-a").resolve(".skill-manager");
            Path worktree = child.resolve("repos").resolve(MonoRepoSupport.REPO);
            Files.createDirectories(child.getParent());

            boolean controlPrimaryIsARepository = Files.isDirectory(primary.resolve(".git"), LinkOption.NOFOLLOW_LINKS);

            ProcessRecord clone = MonoRepoSupport.sm(ctx, "home-clone", home,
                    "home", "clone", "--from", home, "--to", child.toString());

            boolean childHoldsAWorktree = MonoRepoSupport.isLinkedWorktree(worktree)
                    && Files.isRegularFile(worktree.resolve("skill-manager-repo.toml"));
            boolean primaryIsStillTheOneRepository =
                    Files.isDirectory(primary.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                            && MonoRepoSupport.gitEntries(child).stream()
                                    .noneMatch(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS));

            MonoRepoSupport.git(ctx, "worktree-list", primary, "worktree", "list", "--porcelain");
            boolean primaryKnowsTheWorktree = MonoRepoSupport.log(ctx, "worktree-list")
                    .contains("worktree " + MonoRepoSupport.real(worktree));
            MonoRepoSupport.git(ctx, "child-head", worktree, "rev-parse", "HEAD");
            boolean atTheParentCommit = head.equals(MonoRepoSupport.log(ctx, "child-head").strip());
            ProcessRecord symbolic = MonoRepoSupport.git(ctx, "child-symbolic-ref", worktree,
                    "symbolic-ref", "-q", "HEAD");
            boolean detached = childHoldsAWorktree && symbolic.exitCode() != 0;

            // A write in the child's checkout stays in the child's checkout.
            boolean editStaysInTheChild = false;
            if (childHoldsAWorktree) {
                Path probe = worktree.resolve("cli").resolve("written-in-the-child.txt");
                Files.writeString(probe, "written by mono.repo.worktree.home\n");
                editStaysInTheChild = Files.isRegularFile(probe)
                        && !Files.exists(primary.resolve("cli").resolve("written-in-the-child.txt"));
                Files.deleteIfExists(probe);
            }

            ProcessRecord show = MonoRepoSupport.sm(ctx, "child-repo-show", child.toString(),
                    "repo", "show", MonoRepoSupport.REPO, "--json");
            JsonNode doc = MonoRepoSupport.json(ctx, "child-repo-show");
            boolean showSaysWorktree = show.exitCode() == 0 && doc != null
                    && "worktree".equals(doc.path("holding").asText())
                    && MonoRepoSupport.real(Path.of(doc.path("checkout").path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(worktree))
                    && doc.path("checkout").path("detached").asBoolean(false)
                    && doc.path("members").size() == 2;

            String member = MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL;
            ProcessRecord showMember = MonoRepoSupport.sm(ctx, "child-show-member", child.toString(),
                    "show", member, "--json");
            JsonNode memberDoc = MonoRepoSupport.json(ctx, "child-show-member");
            boolean memberLoadedFromTheWorktree = showMember.exitCode() == 0 && memberDoc != null
                    && MonoRepoSupport.real(Path.of(memberDoc.path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(worktree).resolve("skills").resolve(MonoRepoSupport.SKILL));
            JsonNode childRecord = MonoRepoSupport.readJson(child.resolve("installed")
                    .resolve(MonoRepoSupport.REPO).resolve(MonoRepoSupport.SKILL + ".json"));
            boolean noErrorRecordInTheChild = MonoRepoSupport.errorCount(childRecord) == 0;

            boolean pass = controlPrimaryIsARepository && clone.exitCode() == 0 && childHoldsAWorktree
                    && primaryIsStillTheOneRepository && primaryKnowsTheWorktree && atTheParentCommit && detached
                    && editStaysInTheChild && showSaysWorktree && memberLoadedFromTheWorktree
                    && noErrorRecordInTheChild;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "home clone rc=" + clone.exitCode()
                            + " child .git is a file=" + MonoRepoSupport.isLinkedWorktree(worktree)
                            + " child .git entries=" + MonoRepoSupport.gitEntries(child)
                            + " holding=" + (doc == null ? null : doc.path("holding"))))
                    .process(clone).process(show).process(showMember)
                    .assertion("control_root_holds_the_primary_clone", controlPrimaryIsARepository)
                    .assertion("home_clone_exits_zero", clone.exitCode() == 0)
                    .assertion("child_checkout_is_a_linked_git_worktree", childHoldsAWorktree)
                    .assertion("child_home_holds_no_second_object_store", primaryIsStillTheOneRepository)
                    .assertion("primary_clone_lists_the_child_worktree", primaryKnowsTheWorktree)
                    .assertion("child_is_at_the_commit_its_parent_is_at", atTheParentCommit)
                    .assertion("child_head_is_detached", detached)
                    .assertion("a_write_in_the_child_checkout_does_not_reach_the_root", editStaysInTheChild)
                    .assertion("repo_show_in_child_says_worktree_and_its_own_checkout", showSaysWorktree)
                    .assertion("member_loaded_from_the_child_worktree", memberLoadedFromTheWorktree)
                    .assertion("no_error_record_on_member_in_child", noErrorRecordInTheChild);
        });
    }
}
