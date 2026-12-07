///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.util.Map;

/**
 * Teardown: stop any gateway a step restarted for the project home, and, on a
 * dedicated volume, delete the run's root so the next run starts from the same
 * free space.
 *
 * <p>The reading is already in the report directory by the time this runs, so
 * nothing is lost with the homes. The volume itself is not this graph's to
 * unmount: whoever mounted it releases it
 * ({@code sources/agentic-cache/volume.sh release}).
 *
 * <p>The delete is scoped to a path the run can prove is its own
 * ({@code AgenticCacheSupport.releaseRoot}); a refusal is a red assertion, so
 * the residue is named rather than left quietly.
 */
public class AgenticCacheTornDown {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.torn.down")
            .kind(NodeSpec.Kind.EVIDENCE)
            .dependsOn("agentic.cache.reading.recorded")
            .tags("agentic-cache", "teardown")
            .timeout("180s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            ProcessRecord gatewayDown = AgenticCacheSupport.gatewayDown(ctx, "gateway-down");
            Map<String, Object> released = AgenticCacheSupport.releaseRoot(ctx);
            boolean shared = !released.containsKey("owned");
            boolean the_runs_root_on_a_dedicated_volume_was_deleted =
                    shared || Boolean.TRUE.equals(released.get("deleted"));
            return (the_runs_root_on_a_dedicated_volume_was_deleted
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "the run's root was not deleted: " + released))
                    .process(gatewayDown)
                    .assertion("the_runs_root_on_a_dedicated_volume_was_deleted",
                            the_runs_root_on_a_dedicated_volume_was_deleted)
                    .metric("gatewayDownExit", gatewayDown.exitCode())
                    .log(String.valueOf(released));
        });
    }
}
