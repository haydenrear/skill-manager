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
 * Case 1 of the two layouts (MRC-10, #473): the project IS the mono-repo.
 * The project's own checkout is the checkout, and NO home holds a copy.
 *
 * <ol>
 *   <li>Clone the fixture repository to a project directory and give it a
 *       home at {@code <project>/.skill-manager}; install {@code file:<project>}
 *       into that home.</li>
 *   <li>The home holds no {@code repos/<name>} and no git repository at all;
 *       {@code repo show --json} says {@code project} and names the project
 *       directory; a member is loaded from the project's own tree.</li>
 *   <li>A ticket worktree of the project ({@code git worktree add}) gets its
 *       home by {@code home clone}. That home's checkout is the ticket
 *       worktree: it holds no copy either, and its members load from the
 *       ticket worktree, not from the project it was cloned from.</li>
 * </ol>
 *
 * <p>The control for the last point is a file that exists only in the ticket
 * worktree: it is found through the ticket home's member directory and is
 * absent from the project's, so a ticket home that still pointed at the
 * project would fail the assertion.
 *
 * <p>This node has its own homes and shares none with the root-home nodes.
 */
public class MonoRepoProjectIsTheRepo {
    static final String ID = "mono.repo.project.is.the.repo";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.fixture.published")
            .tags("mono-repo", "project", "worktree")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: the clone, the worktree and both homes are made here.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            String bare = ctx.get("mono.repo.fixture.published", "bare").orElse(null);
            if (scratch == null || bare == null) return NodeResult.fail(ID, "missing upstream context");
            Path project = Path.of(scratch).resolve("project-is-the-repo");
            Path projectHome = project.resolve(".skill-manager");
            Path ticket = Path.of(scratch).resolve("ticket-of-the-project");
            Path ticketHome = ticket.resolve(".skill-manager");
            String member = MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL;

            ProcessRecord clone = MonoRepoSupport.git(ctx, "clone-project", Path.of(scratch),
                    "clone", "-q", "file://" + bare, project.toString());
            Files.createDirectories(projectHome);
            ProcessRecord install = MonoRepoSupport.sm(ctx, "install", projectHome.toString(),
                    "install", "file:" + project, "--yes");

            boolean homeHoldsNoCopy = !Files.exists(projectHome.resolve("repos").resolve(MonoRepoSupport.REPO))
                    && MonoRepoSupport.gitEntries(projectHome).isEmpty()
                    && !Files.exists(projectHome.resolve("skills").resolve(MonoRepoSupport.SKILL));
            JsonNode record = MonoRepoSupport.readJson(
                    projectHome.resolve("installed").resolve(MonoRepoSupport.REPO + ".json"));
            boolean recordedAsTheProject = record != null && "project".equals(record.path("checkout").asText());

            ProcessRecord show = MonoRepoSupport.sm(ctx, "repo-show", projectHome.toString(),
                    "repo", "show", MonoRepoSupport.REPO, "--json");
            JsonNode doc = MonoRepoSupport.json(ctx, "repo-show");
            boolean showSaysProject = show.exitCode() == 0 && doc != null
                    && "project".equals(doc.path("holding").asText())
                    && MonoRepoSupport.real(Path.of(doc.path("checkout").path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(project))
                    && doc.path("members").size() == 2;
            ProcessRecord showMember = MonoRepoSupport.sm(ctx, "show-member", projectHome.toString(),
                    "show", member, "--json");
            JsonNode memberDoc = MonoRepoSupport.json(ctx, "show-member");
            boolean memberLoadedFromTheProject = showMember.exitCode() == 0 && memberDoc != null
                    && MonoRepoSupport.real(Path.of(memberDoc.path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(project).resolve("skills").resolve(MonoRepoSupport.SKILL));

            // A ticket worktree of the project, and its home.
            ProcessRecord addWorktree = MonoRepoSupport.git(ctx, "ticket-worktree", project,
                    "worktree", "add", "-q", "--detach", ticket.toString());
            Path onlyInTicket = ticket.resolve("skills").resolve(MonoRepoSupport.SKILL).resolve("only-in-the-ticket.md");
            if (addWorktree.exitCode() == 0) Files.writeString(onlyInTicket, "written in the ticket worktree\n");
            ProcessRecord homeClone = MonoRepoSupport.sm(ctx, "ticket-home-clone", projectHome.toString(),
                    "home", "clone", "--from", projectHome.toString(), "--to", ticketHome.toString());

            boolean ticketHomeHoldsNoCopy = Files.isDirectory(ticketHome)
                    && !Files.exists(ticketHome.resolve("repos").resolve(MonoRepoSupport.REPO))
                    && MonoRepoSupport.gitEntries(ticketHome).isEmpty();
            ProcessRecord ticketShow = MonoRepoSupport.sm(ctx, "ticket-repo-show", ticketHome.toString(),
                    "repo", "show", MonoRepoSupport.REPO, "--json");
            JsonNode ticketDoc = MonoRepoSupport.json(ctx, "ticket-repo-show");
            boolean ticketCheckoutIsTheTicketWorktree = ticketShow.exitCode() == 0 && ticketDoc != null
                    && "project".equals(ticketDoc.path("holding").asText())
                    && MonoRepoSupport.real(Path.of(ticketDoc.path("checkout").path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(ticket));
            ProcessRecord ticketMember = MonoRepoSupport.sm(ctx, "ticket-show-member", ticketHome.toString(),
                    "show", member, "--json");
            JsonNode ticketMemberDoc = MonoRepoSupport.json(ctx, "ticket-show-member");
            Path ticketMemberDir = ticketMemberDoc == null ? Path.of("/nonexistent")
                    : Path.of(ticketMemberDoc.path("path").asText("/nonexistent"));
            boolean ticketMembersLoadFromTheTicketWorktree = ticketMember.exitCode() == 0
                    && Files.isRegularFile(ticketMemberDir.resolve("only-in-the-ticket.md"))
                    && !Files.exists(project.resolve("skills").resolve(MonoRepoSupport.SKILL)
                            .resolve("only-in-the-ticket.md"));

            boolean pass = clone.exitCode() == 0 && install.exitCode() == 0 && homeHoldsNoCopy
                    && recordedAsTheProject && showSaysProject && memberLoadedFromTheProject
                    && addWorktree.exitCode() == 0 && homeClone.exitCode() == 0 && ticketHomeHoldsNoCopy
                    && ticketCheckoutIsTheTicketWorktree && ticketMembersLoadFromTheTicketWorktree;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "install rc=" + install.exitCode() + " home clone rc=" + homeClone.exitCode()
                            + " holding=" + (doc == null ? null : doc.path("holding"))
                            + " ticket holding=" + (ticketDoc == null ? null : ticketDoc.path("holding"))
                            + " ticket checkout=" + (ticketDoc == null ? null : ticketDoc.path("checkout").path("path"))))
                    .process(clone).process(install).process(show).process(showMember)
                    .process(addWorktree).process(homeClone).process(ticketShow).process(ticketMember)
                    .assertion("setup_project_cloned", clone.exitCode() == 0)
                    .assertion("install_exits_zero", install.exitCode() == 0)
                    .assertion("project_home_holds_no_copy_of_the_repository", homeHoldsNoCopy)
                    .assertion("repository_recorded_as_the_project_checkout", recordedAsTheProject)
                    .assertion("repo_show_says_project_and_names_the_project_directory", showSaysProject)
                    .assertion("member_loaded_from_the_project_tree", memberLoadedFromTheProject)
                    .assertion("setup_ticket_worktree_added", addWorktree.exitCode() == 0)
                    .assertion("ticket_home_clone_exits_zero", homeClone.exitCode() == 0)
                    .assertion("ticket_home_holds_no_copy_of_the_repository", ticketHomeHoldsNoCopy)
                    .assertion("ticket_home_checkout_is_the_ticket_worktree", ticketCheckoutIsTheTicketWorktree)
                    .assertion("ticket_members_load_from_the_ticket_worktree", ticketMembersLoadFromTheTicketWorktree);
        });
    }
}
