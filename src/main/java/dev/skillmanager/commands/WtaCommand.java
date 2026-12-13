package dev.skillmanager.commands;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.wta.WtaClient;
import dev.skillmanager.wta.WtaResult;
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
 * names which probe answered and the venv the home uses. The exit code is wta's. A wta that
 * cannot be located or run, or whose answer cannot be read, exits 21 with the reason.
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
        store.init();
        WtaClient client;
        try {
            client = WtaClient.forStore(store);
        } catch (java.io.IOException e) {
            System.err.println("wta: unavailable: " + e.getMessage());
            return 21;
        }
        System.err.println("wta: " + client.describedAs() + " (venv " + WtaClient.venvFor(store.root()) + ")");
        WtaResult r;
        try {
            r = client.run(args);
        } catch (java.io.IOException e) {
            System.err.println("wta: could not run: " + e.getMessage());
            return 21;
        }
        System.out.println(new ObjectMapper().writeValueAsString(r.toJson()));
        return r.exitCode();
    }
}
