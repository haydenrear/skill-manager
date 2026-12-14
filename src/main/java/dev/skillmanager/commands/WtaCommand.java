package dev.skillmanager.commands;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.wta.WtaCaseRendering;
import dev.skillmanager.wta.WtaClient;
import dev.skillmanager.wta.WtaResult;
import dev.skillmanager.wta.WtaUnavailableException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Unmatched;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * {@code skill-manager wta <args...>}: run this home's bundled wta through {@link WtaClient}
 * and print the document it answered. Hidden: it is the release smoke's way to prove that an
 * installed skill-manager finds {@code $SKILL_MANAGER_INSTALL_DIR/wta} (MRC-44, #542) before
 * any command reaches wta through {@code RunWta}, and an operator's way to ask the same
 * question of a broken install.
 *
 * <p>stdout is wta's JSON document, re-encoded from the decoded {@link WtaResult}; stderr
 * names which probe answered, the venv the home uses, and any override a release ignored
 * (R2B-C7). The exit code is wta's. An announcement (MRC-50) is also rendered on stderr --
 * the deletion set, the warning, git's status lines as information -- ending with the exact
 * {@code skill-manager wta ... --yes --plan <digest>} that confirms it; nothing prompts.
 *
 * <p>MRC-46 (R2B-C8, C10): it <b>scaffolds no home</b> -- it is classified READ, and the
 * bundled engine's venv goes only into a path that is already a home ({@link SkillStore#isHome});
 * anything else is SKM-WTA-UNAVAILABLE with the remedy to name or create one. wta runs in the caller's working directory. A wta that
 * cannot be located or run, or whose answer cannot be read, is not caught here: it reaches
 * the CLI's handler, which prints its SKM-WTA client case (and, under {@code --json}, one
 * document carrying that id) and exits 21.
 *
 * <p>MRC-52 (step-2e review): a destructive verb ({@code close-out}, {@code release},
 * {@code remove}) runs only on a wta that announces before it deletes -- its catalog has
 * {@code WTA-PLAN-REQUIRED} ({@link WtaClient#announces}). An older wta deletes on the first
 * run, so it is not started: SKM-WTA-UNAVAILABLE, exit 21 (R2E-C6; skt refuses the same). Every
 * case of an ok or announced answer is printed, a warning on an announcement included (R2E-C5).
 */
@Command(name = "wta", hidden = true,
        description = "Run this home's bundled wta through skill-manager's client (diagnostic).")
public final class WtaCommand implements Callable<Integer> {

    /** Every argument goes to wta verbatim, options and --help included. */
    @Unmatched
    List<String> args = new ArrayList<>();

    @Override
    public Integer call() throws Exception {
        SkillStore store = SkillStore.defaultStore();
        WtaClient client = WtaClient.forStore(store);
        if (client.isBundled() && !store.isHome()) {
            throw new WtaUnavailableException("no skill-manager home at " + store.root()
                    + " for the bundled wta's venv (cache/wta/" + WtaClient.version() + "/venv)",
                    "Point SKILL_MANAGER_HOME at an existing home, or create this one "
                            + "(`skill-manager home describe --init`); `skill-manager wta` creates none. Then re-run.");
        }
        System.err.println("wta: " + client.describedAs() + " (venv " + WtaClient.venvFor(store.root()) + ")");
        refuseOlderEngine(client, args);
        WtaResult r = client.run(args);
        return render(r, args);
    }

    /**
     * Print {@code r} as {@code skill-manager wta <args>} answers: wta's document on stdout; on
     * stderr the announcement (ending with the exact confirm command) and every case of an ok or
     * announced answer. Returns wta's exit code. Nothing prompts.
     */
    public static int render(WtaResult r, List<String> args) throws java.io.IOException {
        System.out.println(new ObjectMapper().writeValueAsString(r.toJson()));
        // MRC-50: an announcement (or a WTA-PLAN-CHANGED carrying a new one) is rendered on stderr,
        // ending with the exact command that confirms it. Nothing prompts; exit is wta's (0 announced).
        List<String> self = new ArrayList<>(List.of("skill-manager", "wta"));
        self.addAll(args);
        for (String line : WtaCaseRendering.announcement(r, self)) System.err.println(line);
        // A warning on a completed deletion (WTA-BRANCH-KEPT: a moved branch was kept) is reported, not a
        // failure; on an announcement too (WTA-PRUNE-SIBLING-KEPT, R2E-C5).
        if (r.ok() || r.announced()) for (dev.skillmanager.wta.WtaFinding f : r.cases()) {
            for (String line : WtaCaseRendering.lines(f)) System.err.println(line);
        }
        return r.exitCode();
    }

    /**
     * R2E-C6: a destructive verb is not run on a wta that does not announce before it deletes
     * ({@link WtaClient#announces}): SKM-WTA-UNAVAILABLE, and wta is never started.
     */
    public static void refuseOlderEngine(WtaClient client, List<String> args) throws WtaUnavailableException {
        String destructive = WtaClient.destructiveVerb(args);
        if (destructive != null && !client.announces()) {
            throw new WtaUnavailableException("skill-manager wta " + destructive + ": the wta it would run ("
                    + client.describedAs() + ") predates announce-then-confirm (its catalog has no "
                    + WtaResult.ANNOUNCE_MARK + ", or cannot be read); it would delete on the first run, so it is "
                    + "not run",
                    "Run a wta that announces: unset " + WtaClient.ENV_WTA + " so the bundled one runs, or point it "
                            + "into a wta project whose catalog has " + WtaResult.ANNOUNCE_MARK + ". Then re-run.");
        }
    }
}
