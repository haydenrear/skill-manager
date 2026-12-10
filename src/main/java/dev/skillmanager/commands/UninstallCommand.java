package dev.skillmanager.commands;

import dev.skillmanager.app.RemoveUseCase;
import dev.skillmanager.effects.DryRunInterpreter;
import dev.skillmanager.effects.Executor;
import dev.skillmanager.effects.Program;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.concurrent.Callable;

/**
 * {@code skill-manager uninstall <name>} — full removal counterpart to
 * {@link InstallCommand}. Drives a {@link RemoveUseCase} program with
 * {@code agentsToUnlink == null} (= all known agents) and (by default)
 * orphan-MCP unregistration on.
 */
@Command(name = "uninstall", aliases = "un",
        description = "Uninstall a unit and clean up its side effects.",
        footer = """

                Clears:
                  - the store entry under `skills/<name>/` or `plugins/<name>/`,
                  - every agent symlink (skills) or marketplace entry (plugins) +
                    `claude plugin uninstall` (when claude is on PATH),
                  - orphan managed CLI artifacts and stale cli-lock rows,
                  - orphan MCP servers — i.e. servers no surviving installed
                    unit (skill or plugin) still claims. Servers still claimed
                    by another unit stay registered with the gateway.
                Plugin uninstall re-walks the on-disk plugin (plugin.toml +
                every contained skill's skill-manager.toml) so the orphan
                check sees every dep the plugin claimed, not just the
                plugin-level ones.""")
public final class UninstallCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "Unit name (skill or plugin); ./<unit> for the unit installed alone when a mono-repo member shares its name")
    String name;

    @Option(names = "--keep-mcp",
            description = "Don't unregister orphan MCP servers from the gateway.")
    boolean keepMcp;

    @Option(names = "--dry-run",
            description = "Print the effects the program would run without mutating filesystem or gateway.")
    boolean dryRun;

    /**
     * Accepted for symmetry with {@code install -y/--yes}.
     *
     * <p>{@code uninstall} has never prompted, so this changes nothing about
     * what the command does. It exists because the asymmetry cost a round trip
     * on every onboarding walk: an agent that had just run
     * {@code install <x> --yes} ran {@code uninstall <x> --yes} and got exit 2,
     * {@code Unknown option: '--yes'} — a usage error for a flag whose meaning
     * was already satisfied. A flag present on one half of a pair and absent
     * from the other is a fact about the CLI that can only be learned by
     * failing.
     *
     * <p>Declared rather than silently swallowed, so {@code --help} says that
     * it is a no-op here and nobody has to run it to find out.
     */
    @Option(names = {"-y", "--yes"},
            description = "Accepted for symmetry with `install --yes`. Uninstall never prompts, "
                    + "so this is a no-op; it is here so a caller that passes --yes to both "
                    + "halves of an install/uninstall pair does not hit a usage error.")
    boolean yes;

    @Override
    public Integer call() throws Exception {
        SkillStore store = SkillStore.defaultStore();
        store.init();
        // Kind-agnostic existence check — uninstall has to work for plugins
        // too, and plugins live under plugins/<name>, not skills/<name>.
        // MRC-10: a member's directory is a path inside its mono-repo's one
        // checkout. Removing it alone would delete part of a repository.
        var apart = dev.skillmanager.store.MonoRepos.apartRefusal(store, name, "uninstall");
        if (apart.isPresent()) {
            Log.error("%s", apart.get());
            return 1;
        }
        // MAN2-6: `./<unit>` names the unit installed alone in this home
        // when a member shares its bare name. From here on it is that unit.
        dev.skillmanager.store.UnitLocator locator = new dev.skillmanager.store.UnitLocator(store);
        var ownRefusal = locator.ownRefusal(name);
        if (ownRefusal.isPresent()) {
            Log.error("%s", ownRefusal.get());
            return 1;
        }
        name = locator.ownNameOrNull(name);
        // MRC-12 (#475): a mono-repo leaves whole. Its members are
        // unprojected, its checkout goes by what this home holds (a git
        // worktree is removed and pruned, never the primary clone it belongs
        // to), and the primary itself is refused while a worktree of it
        // exists, a home links to it, or it holds commits no remote has.
        if (dev.skillmanager.store.MonoRepos.isInstalled(store, name)) {
            var removed = dev.skillmanager.effects.MonoRepoRemover.remove(
                    store, GatewayConfig.resolve(store, null), name, dryRun);
            if (removed.exitCode() == 0) Log.ok("%s: %s", name, removed.detail());
            else Log.error("%s", removed.detail());
            return removed.exitCode();
        }
        if (!store.containsUnit(name)) {
            Log.warn("unit not found: %s", name);
            return 1;
        }
        GatewayConfig gw = GatewayConfig.resolve(store, null);
        Program<RemoveUseCase.Report> program = RemoveUseCase.buildProgram(
                store, gw, name, /*agentsToUnlink=*/null, /*unregisterMcp=*/!keepMcp,
                /*pruneCliOrphans=*/true);
        RemoveUseCase.Report report;
        if (dryRun) {
            report = new DryRunInterpreter().run(program);
        } else {
            // Uninstall runs through Executor: a mid-program failure (e.g.
            // gateway unreachable when unregistering orphan MCP servers
            // after the store dir was already deleted) walks the journal
            // back. Without rollback the user would be left with the unit
            // gone but the gateway still claiming its MCP server.
            Executor.Outcome<RemoveUseCase.Report> outcome =
                    new Executor(store, gw).run(program);
            report = outcome.result();
            if (outcome.rolledBack()) {
                Log.warn("uninstall rolled back %d effect(s) — store + agent + gateway state restored",
                        outcome.applied().size());
            }
        }
        return report.errorCount() == 0 ? 0 : 4;
    }
}
