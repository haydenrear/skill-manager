///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeSpec;

/**
 * Stands up the second worktree home the way {@code skt ticket new} does and
 * records what it cost: wall time per step, the free-space delta, and the
 * per-class census of what the new home holds before anything is built.
 *
 * <p>The steps, what is left out of them and what is asserted are
 * {@link AgenticCacheSupport#createWorktree}'s. Nothing here is compared with a
 * threshold.
 */
public class AgenticCacheWorktreeBCreated {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.worktree.b.created")
            .kind(NodeSpec.Kind.ACTION)
            .dependsOn("agentic.cache.worktree.a.built")
            .tags("agentic-cache", "worktree", "create")
            .timeout("600s")
            .output("home", "string")
            .output("workspace", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> AgenticCacheSupport.createWorktree(ctx, SPEC.id(), "b"));
    }
}
