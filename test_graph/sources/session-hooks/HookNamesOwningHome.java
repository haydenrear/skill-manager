///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES ../lib/SmEnv.java
//SOURCES SessionHooksKit.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * GOAL-one-hook-per-session, metric (c): whether the hook's status names the
 * home that owns the session's working directory, and which home's skt said so.
 *
 * <p>After {@code home refresh-plugins} ran in every home, this node runs the
 * plugin's real {@code skt-session-start.sh} for every SessionStart skt hook the
 * report says a Claude session in the tier would load: cwd is the session's
 * directory, the hook input is on stdin, {@code SKILL_MANAGER_HOME} is unset, and
 * {@code PATH} leads with the ROOT home's {@code bin/cli}, as on a real machine.
 * Each home's {@code bin/cli/skt} runs that home's own skt source and records
 * that it ran.
 *
 * <p>CONTROL: the hook prints a status report at all, and a second SESSION gets
 * its own report (the silence below is per session, not a hook that stopped
 * talking).
 *
 * <p>TARGET, in each tier: the report's {@code home} line names the owning
 * home; the only skt that ran is the owning home's; and a second load of the
 * hook in the same session prints nothing and exits 0.
 */
public class HookNamesOwningHome {
    static final String ID = "session.hooks.status.names.owning.home";
    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("env.prepared")
            .tags("session-hooks", "plugins", "hooks", "skt", "mrc-4", "467")
            .timeout("900s");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            SessionHooksKit.Measured m;
            try {
                m = SessionHooksKit.measure(ctx, "status-names-owning-home");
            } catch (Exception e) {
                return NodeResult.fail(ID, "fixture: " + e.getMessage())
                        .assertion("setup_three_tiers_laid_out", false);
            }
            SessionHooksKit.Fixture f = m.fixture();
            List<String> failures = new ArrayList<>();
            NodeResult result = NodeResult.pass(ID);
            boolean reported = true;
            boolean names = true;
            boolean owning = true;
            boolean silent = true;
            boolean exitZero = true;
            Path lastRoot = null;
            try {
                for (SessionHooksKit.Tier t : f.tiers()) {
                    List<Path> roots = SessionHooksKit.sessionStartRoots(m.after().get(t.name()), "claude");
                    if (roots.isEmpty()) {
                        reported = false;
                        failures.add(t.name() + ": the report lists no SessionStart skt hook to run");
                        continue;
                    }
                    // Every copy the session would load, in order; with one copy,
                    // the same hook loaded a second time.
                    List<Path> loads = new ArrayList<>(roots);
                    if (loads.size() == 1) loads.add(roots.get(0));
                    lastRoot = roots.get(0);
                    String session = "session-hooks-" + t.name();
                    SessionHooksKit.HookRun first = SessionHooksKit.sessionStart(
                            ctx, "hook-" + t.name() + "-load-1", f, t, loads.get(0), session);
                    result = result.process(first.run().proc());
                    boolean printed = first.run().stdout().contains("skt status");
                    boolean namesIt = SessionHooksKit.samePath(first.namedHome(), t.home());
                    boolean fromOwner = first.sktHomes().size() == 1
                            && SessionHooksKit.samePath(first.sktHomes().get(0), t.home());
                    if (first.run().exit() != 0) {
                        exitZero = false;
                        failures.add(t.name() + ": the hook exited " + first.run().exit());
                    }
                    if (!printed) {
                        reported = false;
                        failures.add(t.name() + ": the hook printed no status report: "
                                + SessionHooksKit.head(first.run().stdout()));
                    }
                    if (!namesIt) {
                        names = false;
                        failures.add(t.name() + ": the status names " + first.namedHome()
                                + ", the owning home is " + t.home());
                    }
                    if (!fromOwner) {
                        owning = false;
                        failures.add(t.name() + ": skt ran from " + first.sktHomes()
                                + ", the owning home is " + t.home());
                    }
                    long duplicateBytes = 0;
                    for (int i = 1; i < loads.size(); i++) {
                        SessionHooksKit.HookRun again = SessionHooksKit.sessionStart(
                                ctx, "hook-" + t.name() + "-load-" + (i + 1), f, t, loads.get(i), session);
                        result = result.process(again.run().proc());
                        duplicateBytes += again.run().stdout().length();
                        if (again.run().exit() != 0) {
                            exitZero = false;
                            failures.add(t.name() + ": load " + (i + 1) + " exited " + again.run().exit());
                        }
                    }
                    if (duplicateBytes != 0) {
                        silent = false;
                        failures.add(t.name() + ": a second load in the same session printed "
                                + duplicateBytes + " byte(s), target 0");
                    }
                    result = result
                            .metric("hook_status_names_owning_home." + t.name(), namesIt ? 1 : 0)
                            .metric("hook_skt_from_owning_home." + t.name(), fromOwner ? 1 : 0)
                            .metric("duplicate_hook_load_stdout_bytes." + t.name(), duplicateBytes)
                            .metric("session_start_hook_loads_run." + t.name(), roots.size());
                }
                boolean otherSessionReports = false;
                if (lastRoot != null) {
                    SessionHooksKit.Tier wt = f.tier("worktree");
                    SessionHooksKit.HookRun other = SessionHooksKit.sessionStart(
                            ctx, "hook-worktree-other-session", f, wt, lastRoot, "session-hooks-another");
                    result = result.process(other.run().proc());
                    otherSessionReports = other.run().stdout().contains("skt status");
                }
                if (!otherSessionReports) failures.add("control: a second SESSION got no status report");
                boolean setup = m.refreshed() && m.readable();
                if (!setup) failures.add("setup: a refresh exited non-zero or a report was not JSON");
                result = result
                        .assertion("setup_refresh_plugins_exits_0_in_every_tier_and_reports_parse", setup)
                        .assertion("control_the_hook_prints_a_status_report", reported)
                        .assertion("control_another_session_gets_its_own_report", otherSessionReports)
                        .assertion("shape_the_hook_never_exits_non_zero", exitZero)
                        .assertion("shape_the_status_names_the_home_that_owns_the_directory", names)
                        .assertion("shape_the_skt_that_ran_is_the_owning_home_s", owning)
                        .assertion("shape_a_second_load_in_one_session_prints_nothing", silent);
            } catch (Exception e) {
                return NodeResult.error(ID, e);
            }
            if (!failures.isEmpty()) {
                result = result.log("FAILED: " + String.join(" | ", failures));
            }
            return result;
        });
    }
}
