///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * MRC-22 (#507, MAN2-2): a private clone's custody reads every local name,
 * not only HEAD. The second manual pass ran these commands and lost a stash
 * and a side-branch commit to {@code repo release}.
 *
 * <ol>
 *   <li>{@code home clone --cache repos=private} gives a home its own clone;</li>
 *   <li>an edit stashed there: {@code repo release} is refused, and the stash
 *       is still in the clone;</li>
 *   <li>the stash dropped, a commit on a side branch, HEAD back where it was:
 *       {@code repo release} is refused, naming the branch, and the commit is
 *       still in the clone;</li>
 *   <li>control: the branch deleted by hand, {@code repo release} removes the
 *       clone.</li>
 * </ol>
 *
 * <p>The home is this node's own, under {@code <scratch>/mrc22/}; the root home
 * is only read.
 */
public class MonoRepoPrivateCloneKeepsGitWork {
    static final String ID = "mono.repo.private.clone.keeps.git.work";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            // After the node that installs a second repository into the root,
            // so the root home is not written while it is cloned.
            .dependsOn("mono.repo.installed", "mono.repo.bare.name.ambiguous")
            .tags("mono-repo", "home-clone", "custody", "private")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: the destination of `home clone` must not exist.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String scratch = ctx.get("mono.repo.fixture.published", "scratch").orElse(null);
            if (home == null || scratch == null) return NodeResult.fail(ID, "missing upstream context");
            Path child = Path.of(scratch).resolve("mrc22").resolve("priv").resolve(".skill-manager");
            Path clone = child.resolve("repos").resolve(MonoRepoSupport.REPO);
            Files.createDirectories(child.getParent());
            String childRaw = child.toString();

            ProcessRecord made = MonoRepoSupport.sm(ctx, "home-clone-private", home,
                    "home", "clone", "--from", home, "--to", childRaw, "--cache", "repos=private");
            // The precondition is the clone, not the clone's exit code: on CI the
            // copy's verification refuses the derived data file of a private
            // clone (MRC-22-DF-03, not this node's subject) and exits 1 with the
            // copy, its records and its clone left in place.
            boolean controlOwnClone = Files.isDirectory(clone.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                    && Files.isRegularFile(child.resolve("installed").resolve(MonoRepoSupport.REPO + ".json"));

            // 2. A stash.
            Path edited = clone.resolve("README.md");
            if (controlOwnClone) Files.writeString(edited, Files.readString(edited) + "stashme\n");
            MonoRepoSupport.git(ctx, "stash", clone, "stash");
            ProcessRecord stashRelease = MonoRepoSupport.sm(ctx, "release-with-stash", childRaw,
                    "repo", "release", MonoRepoSupport.REPO, "--home", childRaw);
            MonoRepoSupport.git(ctx, "stash-list", clone, "stash", "list");
            boolean stashRefused = stashRelease.exitCode() != 0
                    && MonoRepoSupport.log(ctx, "release-with-stash").contains("stash@{0}");
            boolean stashKept = Files.isDirectory(clone.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                    && MonoRepoSupport.log(ctx, "stash-list").contains("stash@{0}");

            // 3. A commit on another local branch, HEAD back where it was.
            MonoRepoSupport.git(ctx, "stash-drop", clone, "stash", "drop");
            MonoRepoSupport.git(ctx, "switch-side", clone, "switch", "-c", "side");
            if (Files.isDirectory(clone.resolve("cli"))) {
                Files.writeString(clone.resolve("cli").resolve("side.txt"), "side work\n");
            }
            MonoRepoSupport.git(ctx, "add-side", clone, "add", "cli/side.txt");
            MonoRepoSupport.git(ctx, "commit-side", clone, "-c", "user.email=graph@example.com",
                    "-c", "user.name=graph", "commit", "-m", "side work");
            MonoRepoSupport.git(ctx, "side-head", clone, "rev-parse", "HEAD");
            String side = MonoRepoSupport.log(ctx, "side-head").strip();
            MonoRepoSupport.git(ctx, "switch-back", clone, "switch", "-");
            ProcessRecord sideRelease = MonoRepoSupport.sm(ctx, "release-with-side-branch", childRaw,
                    "repo", "release", MonoRepoSupport.REPO, "--home", childRaw);
            ProcessRecord sideThere = MonoRepoSupport.git(ctx, "side-commit-there", clone,
                    "cat-file", "-e", side + "^{commit}");
            boolean sideRefused = sideRelease.exitCode() != 0
                    && MonoRepoSupport.log(ctx, "release-with-side-branch").contains("refs/heads/side");
            boolean sideKept = side.matches("[0-9a-f]{40,64}") && sideThere.exitCode() == 0;

            // 4. Control: nothing of its own left, the clone goes.
            MonoRepoSupport.git(ctx, "delete-side", clone, "branch", "-D", "side");
            MonoRepoSupport.git(ctx, "expire-reflog", clone, "reflog", "expire", "--expire=now", "--all");
            ProcessRecord released = MonoRepoSupport.sm(ctx, "release-clean", childRaw,
                    "repo", "release", MonoRepoSupport.REPO, "--home", childRaw);
            boolean cleanReleased = released.exitCode() == 0 && !Files.exists(clone, LinkOption.NOFOLLOW_LINKS);

            boolean pass = controlOwnClone && stashRefused && stashKept && sideRefused && sideKept && cleanReleased;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "home clone rc=" + made.exitCode() + " release(stash) rc="
                            + stashRelease.exitCode() + " release(side) rc=" + sideRelease.exitCode()
                            + " release(clean) rc=" + released.exitCode()))
                    .process(made).process(stashRelease).process(sideRelease).process(released)
                    .assertion("control_home_clone_gives_a_private_clone_with_its_records", controlOwnClone)
                    .assertion("release_refused_over_a_stash_and_names_it", stashRefused)
                    .assertion("the_stash_is_still_in_the_clone", stashKept)
                    .assertion("release_refused_over_a_side_branch_commit_and_names_it", sideRefused)
                    .assertion("the_side_branch_commit_is_still_in_the_clone", sideKept)
                    .assertion("control_release_removes_a_clone_with_nothing_of_its_own", cleanReleased);
        });
    }
}
