///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeSpec;

/**
 * Builds every artifact the fixture units declare in the first worktree home
 * and records the cost again: wall time, the free-space delta, and the growth
 * of each cache class with how much of it is backed by the project home, the
 * package cache rather than by blocks of this home's own.
 *
 * <p>See {@link AgenticCacheSupport#buildWorktree}. Nothing here is compared
 * with a threshold.
 */
public class AgenticCacheWorktreeABuilt {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.worktree.a.built")
            .kind(NodeSpec.Kind.ACTION)
            .dependsOn("agentic.cache.worktree.a.created")
            .tags("agentic-cache", "worktree", "build")
            .timeout("600s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> AgenticCacheSupport.buildWorktree(ctx, SPEC.id(), "a"));
    }
}
