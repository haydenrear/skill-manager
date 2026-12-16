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
 * GOAL-one-hook-per-session, metric (b): plugin enablements that name a plugin
 * its marketplace does not list (#460).
 *
 * <p>Plant: every home's Claude and Codex config still enables {@code skt}
 * from that home's marketplace, which lists only tla-spec-dev; the root's Codex
 * config also keeps the hook trust state of the plugin that left.
 *
 * <p>CONTROL: before the refresh the report counts those entries in every tier.
 *
 * <p>TARGET: 0 in every tier after {@code home refresh-plugins} ran in every
 * home, and the prune removed nothing else: the operator's own setting and
 * comment, an unrelated plugin, the root's enablement of the listed plugin, its
 * hook trust state and the project trust entries are all still there.
 */
public class NoStaleEnablement {
    static final String ID = "session.hooks.no.stale.enablement";
    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("env.prepared")
            .tags("session-hooks", "plugins", "enablement", "codex", "mrc-4", "467", "460")
            .timeout("600s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            SessionHooksKit.Measured m;
            try {
                m = SessionHooksKit.measure(ctx, "no-stale-enablement");
            } catch (Exception e) {
                return NodeResult.fail(ID, "fixture: " + e.getMessage())
                        .assertion("setup_three_tiers_laid_out", false);
            }
            List<String> failures = new ArrayList<>();
            NodeResult result = NodeResult.pass(ID);
            boolean control = true;
            boolean none = true;
            boolean noHookState = true;
            for (SessionHooksKit.Tier t : m.fixture().tiers()) {
                JsonNode before = m.before().get(t.name());
                JsonNode after = m.after().get(t.name());
                int was = SessionHooksKit.stale(before);
                int now = SessionHooksKit.stale(after);
                int hookStates = after.path("metrics").path("stale_hook_states").asInt(-1);
                result = result
                        .metric("stale_enablements." + t.name(), now)
                        .metric("stale_enablements_before_refresh." + t.name(), was)
                        .metric("stale_hook_states." + t.name(), hookStates);
                if (was < 2) {
                    control = false;
                    failures.add("control: " + t.name() + " read " + was + " stale enablement(s) before "
                            + "the refresh; the fixture plants at least 2 (Claude and Codex)");
                }
                if (now != 0) {
                    none = false;
                    failures.add(t.name() + " still has " + now + " stale enablement(s): "
                            + after.path("staleEnablements"));
                }
                if (hookStates != 0) {
                    noHookState = false;
                    failures.add(t.name() + " still has " + hookStates + " stale Codex hook state(s): "
                            + after.path("staleHookStates"));
                }
            }
            SessionHooksKit.Fixture f = m.fixture();
            String codex = SessionHooksKit.read(f.userCodex().resolve("config.toml"));
            JsonNode settings = SessionHooksKit.readJson(f.userClaude().resolve("settings.json"));
            String listed = SessionHooksKit.PLUGIN + "@skill-manager";
            boolean operatorKept = codex.startsWith("model = \"gpt-5\"   # the operator's own setting\n")
                    && codex.contains("[plugins.\"github@openai-curated\"]")
                    && codex.contains("[plugins.\"" + listed + "\"]\nenabled = true")
                    && codex.contains("[hooks.state.\"" + listed + ":hooks/hooks.json:session_start:0:0\"]")
                    && codex.contains("trust_level = \"trusted\"")
                    && settings.path("enabledPlugins").path(listed).asBoolean(false)
                    && settings.path("extraKnownMarketplaces").has("skill-manager");
            if (!operatorKept) failures.add("the prune touched more than the stale entries. config.toml:\n"
                    + codex + "\nsettings.json: " + settings);
            boolean setup = m.refreshed() && m.readable();
            if (!setup) failures.add("setup: a refresh exited non-zero or a report was not JSON: "
                    + m.refreshes().stream().map(r -> r.proc().label() + "=" + r.exit()).toList());
            for (SessionHooksKit.Run r : m.refreshes()) result = result.process(r.proc());
            result = result
                    .assertion("setup_refresh_plugins_exits_0_in_every_tier_and_reports_parse", setup)
                    .assertion("control_before_the_refresh_every_tier_has_stale_enablements", control)
                    .assertion("shape_no_enablement_names_an_unlisted_plugin", none)
                    .assertion("shape_no_codex_hook_state_names_an_unlisted_plugin", noHookState)
                    .assertion("shape_the_operator_s_own_user_scope_entries_survive", operatorKept);
            if (!failures.isEmpty()) {
                result = result.log("FAILED: " + String.join(" | ", failures));
            }
            return result;
        });
    }
}
