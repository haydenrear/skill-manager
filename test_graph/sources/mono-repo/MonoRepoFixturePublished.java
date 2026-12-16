///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Publishes the two repositories the {@code mono-repo} graph installs, as
 * local BARE git repositories (MRC-10, #473):
 *
 * <ul>
 *   <li>{@code examples/hello-mono-repo}, copied as it is in this checkout: a
 *       built CLI source directory, one skill, one plugin with a contained
 *       skill, and {@code fixtures/not-a-member}, which holds a
 *       {@code SKILL.md} and is listed by no member pattern;</li>
 *   <li>a twin, {@code hello-mono-twin}, whose one member is a skill with the
 *       SAME bare name as the first repository's, for the ambiguity node.</li>
 * </ul>
 *
 * <p>Everything is written under a scratch directory of this node's own,
 * beside the root home and not inside it, so a home placed below it is not
 * nested in another home.
 */
public class MonoRepoFixturePublished {
    static final String ID = "mono.repo.fixture.published";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.FIXTURE)
            .dependsOn("env.prepared")
            .tags("mono-repo", "git", "fixture")
            .sideEffects("fs:tmp")
            .timeout("120s")
            .output("scratch", "string")
            .output("bare", "string")
            .output("twinBare", "string")
            .output("head", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            Path example = MonoRepoSupport.repoRoot().resolve("examples").resolve(MonoRepoSupport.REPO);
            boolean exampleIsAMonoRepo = Files.isRegularFile(example.resolve("skill-manager-repo.toml"));
            boolean exampleHoldsTheUnlistedManifest =
                    Files.isRegularFile(example.resolve(MonoRepoSupport.UNLISTED_DIR).resolve("SKILL.md"));
            if (!exampleIsAMonoRepo) {
                return NodeResult.fail(ID, "examples/" + MonoRepoSupport.REPO + " holds no skill-manager-repo.toml")
                        .assertion("setup_example_is_a_mono_repo", false);
            }

            Path scratch = Files.createTempDirectory("sm-testgraph-mono-").toRealPath();
            Path work = scratch.resolve("work");
            Path bare = scratch.resolve("hello-mono-repo.git");
            MonoRepoSupport.copyTree(example, work);
            ProcessRecord init = MonoRepoSupport.git(ctx, "init", work, "init", "-q", "-b", "main");
            MonoRepoSupport.git(ctx, "add", work, "add", "-A");
            ProcessRecord commit = MonoRepoSupport.git(ctx, "commit", work, "commit", "-q", "-m", "hello-mono-repo");
            ProcessRecord clone = MonoRepoSupport.git(ctx, "bare", scratch, "clone", "-q", "--bare",
                    work.toString(), bare.toString());
            ProcessRecord head = MonoRepoSupport.git(ctx, "head", work, "rev-parse", "HEAD");
            String headSha = MonoRepoSupport.log(ctx, "head").strip();

            // The twin: one member, a skill named like the first repository's.
            Path twinWork = scratch.resolve("twin-work");
            Path twinBare = scratch.resolve("hello-mono-twin.git");
            MonoRepoSupport.write(twinWork.resolve("skill-manager-repo.toml"), """
                    [repo]
                    name = "%s"
                    version = "0.1.0"
                    description = "A second mono-repo with a member named like hello-mono-repo's skill."
                    members = ["skills/*"]
                    """.formatted(MonoRepoSupport.TWIN));
            MonoRepoSupport.write(twinWork.resolve("skills").resolve(MonoRepoSupport.SKILL).resolve("SKILL.md"), """
                    ---
                    name: %s
                    description: The twin's skill. Same bare name as hello-mono-repo's, on purpose.
                    ---

                    # %s (twin)
                    """.formatted(MonoRepoSupport.SKILL, MonoRepoSupport.SKILL));
            MonoRepoSupport.write(
                    twinWork.resolve("skills").resolve(MonoRepoSupport.SKILL).resolve("skill-manager.toml"), """
                    skill_references = []

                    [skill]
                    name = "%s"
                    version = "0.1.0"
                    """.formatted(MonoRepoSupport.SKILL));
            MonoRepoSupport.git(ctx, "twin-init", twinWork, "init", "-q", "-b", "main");
            MonoRepoSupport.git(ctx, "twin-add", twinWork, "add", "-A");
            ProcessRecord twinCommit = MonoRepoSupport.git(ctx, "twin-commit", twinWork,
                    "commit", "-q", "-m", "hello-mono-twin");
            ProcessRecord twinClone = MonoRepoSupport.git(ctx, "twin-bare", scratch, "clone", "-q", "--bare",
                    twinWork.toString(), twinBare.toString());

            boolean published = init.exitCode() == 0 && commit.exitCode() == 0 && clone.exitCode() == 0
                    && head.exitCode() == 0 && headSha.length() == 40 && Files.isDirectory(bare);
            boolean twinPublished = twinCommit.exitCode() == 0 && twinClone.exitCode() == 0
                    && Files.isDirectory(twinBare);
            boolean pass = published && twinPublished && exampleHoldsTheUnlistedManifest;
            return (pass ? NodeResult.pass(ID) : NodeResult.fail(ID, "could not publish the fixture repositories"))
                    .process(commit).process(clone).process(twinCommit).process(twinClone)
                    .assertion("setup_example_is_a_mono_repo", exampleIsAMonoRepo)
                    .assertion("setup_example_holds_an_unlisted_unit_manifest", exampleHoldsTheUnlistedManifest)
                    .assertion("setup_fixture_published_to_a_bare_repository", published)
                    .assertion("setup_twin_published_to_a_bare_repository", twinPublished)
                    .publish("scratch", scratch.toString())
                    .publish("bare", bare.toString())
                    .publish("twinBare", twinBare.toString())
                    .publish("head", headSha);
        });
    }
}
