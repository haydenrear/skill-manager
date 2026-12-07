///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES ../lib/SmEnv.java
//SOURCES SessionHooksKit.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * GOAL-one-hook-per-session, metric (a): the SessionStart skt hook registrations
 * a session loads in a root, a project and a worktree checkout.
 *
 * <p>Plant: three homes, each enabling tla-spec-dev from its own marketplace in
 * its own agent config, the way every install leaves them. A session in the
 * project or worktree checkout merges the user scope (the root home's
 * enablement) with the checkout's own.
 *
 * <p>CONTROL: before {@code home refresh-plugins} runs, the report counts 2
 * registrations in the project and in the worktree, for Claude and for Codex,
 * and 1 in the root. A report that could not see two copies would pass this
 * graph on any tree.
 *
 * <p>TARGET: after {@code home refresh-plugins} ran in every home, each tier
 * loads exactly 1, and it is the copy held by the home that owns the session's
 * directory.
 */
public class SessionLoadsHooksOnce {
    static final String ID = "session.hooks.one.registration";
    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("env.prepared")
            .tags("session-hooks", "plugins", "enablement", "mrc-4", "467")
            .timeout("600s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            SessionHooksKit.Measured m;
            try {
                m = SessionHooksKit.measure(ctx, "one-registration");
            } catch (Exception e) {
                return NodeResult.fail(ID, "fixture: " + e.getMessage())
                        .assertion("setup_three_tiers_laid_out", false);
            }
            List<String> failures = new ArrayList<>();
            NodeResult result = NodeResult.pass(ID);
            boolean control = true;
            boolean one = true;
            boolean own = true;
            for (SessionHooksKit.Tier t : m.fixture().tiers()) {
                JsonNode before = m.before().get(t.name());
                JsonNode after = m.after().get(t.name());
                int expectedBefore = t.name().equals("root") ? 1 : 2;
                for (String agent : List.of("claude", "codex")) {
                    int was = SessionHooksKit.registrations(before, agent);
                    int now = SessionHooksKit.registrations(after, agent);
                    result = result
                            .metric("session_start_skt_hook_registrations." + t.name() + "." + agent, now)
                            .metric("session_start_skt_hook_registrations_before_refresh."
                                    + t.name() + "." + agent, was);
                    if (was != expectedBefore) {
                        control = false;
                        failures.add("control: " + t.name() + "/" + agent + " read " + was
                                + " before the refresh, the planted state is " + expectedBefore);
                    }
                    if (now != 1) {
                        one = false;
                        failures.add(t.name() + "/" + agent + " loads " + now
                                + " SessionStart skt hook registration(s), target 1");
                    }
                    List<java.nio.file.Path> roots = SessionHooksKit.sessionStartRoots(after, agent);
                    java.nio.file.Path mine = t.home().resolve("plugins").resolve(SessionHooksKit.PLUGIN);
                    if (roots.stream().noneMatch(r -> SessionHooksKit.samePath(r.toString(), mine))
                            || roots.size() != 1) {
                        own = false;
                        failures.add(t.name() + "/" + agent + " does not load exactly the owning home's copy "
                                + mine + ": " + roots);
                    }
                }
            }
            boolean setup = m.refreshed() && m.readable();
            if (!setup) failures.add("setup: a refresh exited non-zero or a report was not JSON: "
                    + m.refreshes().stream().map(r -> r.proc().label() + "=" + r.exit()).toList());
            for (SessionHooksKit.Run r : m.refreshes()) result = result.process(r.proc());
            result = result
                    .assertion("setup_refresh_plugins_exits_0_in_every_tier_and_reports_parse", setup)
                    .assertion("control_before_the_refresh_project_and_worktree_load_two", control)
                    .assertion("shape_each_tier_loads_one_session_start_skt_hook", one)
                    .assertion("shape_the_one_loaded_is_the_owning_home_s_copy", own)
                    .log("after: " + m.after().values().stream()
                            .map(r -> r.path("tier").asText() + "=" + r.path("metrics")).toList());
            if (!failures.isEmpty()) result = result.log("FAILED: " + String.join(" | ", failures));
            return result;
        });
    }
}
