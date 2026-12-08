package dev.skillmanager.commands;

import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.McpDependency;
import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoManifest.Member;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.model.PluginUnit;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.repo.BuildRunner;
import dev.skillmanager.repo.MonoRepoDataGenerator;
import dev.skillmanager.repo.RepoAgent;
import dev.skillmanager.repo.RepoBuild;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.NotAHomeException;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.UnitLocator;
import dev.skillmanager.util.Log;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * {@code skill-manager repo}: the mono-repos a home has installed, and where
 * everything in one is (MRC-10, #473; {@code definitions.source_location}).
 *
 * <p>Both subcommands read. {@code repo show <name> --json} is the stable,
 * versioned description an agent and an indexer read: the checkout, its
 * commit, the built-source roots, every member with its path and kind, the
 * effective cache description, and where each declared dependency was
 * provisioned. Since MRC-13 (#476) it also holds the {@code build} section:
 * the pinned runner, its store, its targets and what the runner last said
 * about each.
 *
 * <p>{@code repo provision} installs the pinned runner and places its store;
 * {@code repo env} is the one call {@code skt moon} makes. Nothing here runs
 * a target: the agent's door is {@code skt moon}.
 */
@Command(name = "repo",
        description = "List the mono-repos this home has installed and show where one's "
                + "checkout, source roots and member units are.",
        subcommands = {
                RepoCommand.ListCmd.class,
                RepoCommand.ShowCmd.class,
                RepoCommand.ProvisionCmd.class,
                RepoCommand.EnvCmd.class,
                RepoCommand.DeriveCmd.class,
                RepoCommand.PublishCmd.class,
                RepoCommand.ReleaseCmd.class
        })
public final class RepoCommand implements Callable<Integer> {

    /** Version of the {@code --json} documents. Bumped on a breaking change. */
    public static final int SCHEMA = 1;

    /** The runner project whose targets are the repository's workflows, by convention. */
    public static final String WORKFLOWS_PROJECT = "workflows";

    /** The manifest or the checkout could not be read. */
    public static final int UNREADABLE_EXIT_CODE = 1;

    /** No mono-repo of that name is installed in this home. */
    public static final int UNKNOWN_NAME_EXIT_CODE = 2;

    @Spec CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(System.out);
        return 0;
    }

    // ------------------------------------------------------------------- list

    @Command(name = "list",
            description = "List the installed mono-repos: name, version, what this home holds "
                    + "for each (primary clone, git worktree, link, private clone or the project "
                    + "itself), the commit and the checkout path. Reads only.")
    public static final class ListCmd implements Callable<Integer> {

        @Option(names = "--home",
                description = "Skill Manager home to read. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        private final SkillStore injectedStore;

        public ListCmd() { this(null); }

        public ListCmd(SkillStore injectedStore) { this.injectedStore = injectedStore; }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "repo list");
            if (store == null) {
                if (json) JsonOutput.print(error("not_a_home", "not a Skill Manager home"));
                return NotAHomeException.EXIT_CODE;
            }
            List<Map<String, Object>> repos = new ArrayList<>();
            for (String name : MonoRepos.names(store)) repos.add(summary(store, name));
            if (json) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("schema", SCHEMA);
                out.put("home", store.root().toString());
                out.put("repos", repos);
                return JsonOutput.print(out) ? 0 : 2;
            }
            if (repos.isEmpty()) {
                System.out.println("(no mono-repos installed — a source whose root holds "
                        + MonoRepoParser.FILENAME + " installs as one)");
                return 0;
            }
            System.out.printf("%-24s %-10s %-9s %-8s %-9s %s%n",
                    "NAME", "VERSION", "HOLDS", "MEMBERS", "SHA", "CHECKOUT");
            for (Map<String, Object> r : repos) {
                String sha = (String) r.get("commit");
                System.out.printf("%-24s %-10s %-9s %-8s %-9s %s%n",
                        r.get("name"), dash(r.get("version")), r.get("holding"), r.get("members"),
                        sha == null ? "-" : sha.substring(0, Math.min(7, sha.length())),
                        dash(r.get("checkout")));
            }
            return 0;
        }
    }

    // ------------------------------------------------------------------- show

    /**
     * {@code repo publish <name>}: the built source and every edited member
     * as ONE commit on one branch, pushed (MRC-12, #475). {@code unit publish
     * <repo>/<unit>} is the same publish; this is its name for the
     * repository.
     */
    @Command(name = "publish",
            description = "Commit this home's edits to a mono-repo, built source and every "
                    + "edited member, as ONE commit staged by path; push it to "
                    + "skill/<ticket>-<repo> and open a pull request. --dry-run lists exactly "
                    + "the paths the commit would hold.")
    public static final class PublishCmd implements Callable<Integer> {

        @Parameters(index = "0", description = "Installed mono-repo name.")
        String name;

        @Option(names = "--ticket",
                description = "Ticket this work belongs to; becomes part of the branch name. "
                        + "Defaults to $" + dev.skillmanager.project.UnitPublisher.TICKET_ENV + ".")
        String ticket;

        @Option(names = "--message", description = "Commit message. Defaults to a generated one.")
        String message;

        @Option(names = "--base", description = "Branch to propose against. Defaults to main.")
        String base;

        @Option(names = "--remote", description = "Remote to push to. Defaults to origin.")
        String remote;

        @Option(names = "--path",
                description = "Also commit changes under this repository-relative path. By "
                        + "default the commit holds the manifest, the built-source paths and "
                        + "the member paths; anything else is left uncommitted and listed.")
        List<String> paths;

        @Option(names = "--child-home",
                description = "Publish from this child home's checkout instead of this home's.")
        Path childHome;

        @Option(names = "--direct",
                description = "Push straight to the base branch instead of opening a pull request.")
        boolean direct;

        @Option(names = "--no-pr", description = "Push the branch but do not open a pull request.")
        boolean noPr;

        @Option(names = "--dry-run",
                description = "Report the branch and the exact paths the one commit would hold; "
                        + "change nothing.")
        boolean dryRun;

        @Option(names = "--home", description = "Skill Manager home. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        private final SkillStore injectedStore;
        private final dev.skillmanager.project.PullRequestOpener injectedOpener;

        public PublishCmd() { this(null, null); }

        public PublishCmd(SkillStore injectedStore,
                          dev.skillmanager.project.PullRequestOpener injectedOpener) {
            this.injectedStore = injectedStore;
            this.injectedOpener = injectedOpener;
        }

        @Override
        public Integer call() throws Exception {
            SkillStore store = injectedStore != null ? injectedStore
                    : home != null ? new SkillStore(home.toAbsolutePath().normalize())
                    : SkillStore.defaultStore();
            if (injectedStore == null) {
                try {
                    NotAHomeException.require(store.root(), "repo publish --home");
                } catch (NotAHomeException notAHome) {
                    if (json) JsonOutput.print(error("not_a_home", notAHome.getMessage()));
                    Log.error("%s", notAHome.getMessage());
                    return NotAHomeException.EXIT_CODE;
                }
            }
            if (!MonoRepos.isInstalled(store, name)
                    && (childHome == null || !MonoRepos.isInstalled(
                            new SkillStore(childHome.toAbsolutePath().normalize()), name))) {
                if (json) JsonOutput.print(error("unknown_repo", "no mono-repo named '" + name
                        + "' is installed in " + store.root()));
                Log.error("no mono-repo named '%s' is installed in %s", name, store.root());
                return UNKNOWN_NAME_EXIT_CODE;
            }
            String forTicket = ticket == null || ticket.isBlank()
                    ? System.getenv(dev.skillmanager.project.UnitPublisher.TICKET_ENV) : ticket;
            if (forTicket == null || forTicket.isBlank()) {
                if (json) JsonOutput.print(error("ticket_required", "pass --ticket <id> or set "
                        + dev.skillmanager.project.UnitPublisher.TICKET_ENV));
                Log.error("a ticket is required to publish a mono-repo: pass --ticket <id> or set %s",
                        dev.skillmanager.project.UnitPublisher.TICKET_ENV);
                return 2;
            }
            dev.skillmanager.project.PullRequestOpener opener = injectedOpener != null ? injectedOpener
                    : noPr ? dev.skillmanager.project.PullRequestOpener.none()
                    : dev.skillmanager.project.PullRequestOpener.gh();
            dev.skillmanager.project.UnitPublisher.Result result;
            try {
                result = new dev.skillmanager.project.MonoRepoPublisher(store, opener).publish(name,
                        new dev.skillmanager.project.UnitPublisher.Options(forTicket, message, base,
                                remote, direct, dryRun, childHome),
                        forTicket, paths == null ? List.of() : paths);
            } catch (IOException refused) {
                if (json) JsonOutput.print(error("refused", String.valueOf(refused.getMessage())));
                Log.error("%s", refused.getMessage());
                return 1;
            }
            return UnitCommand.report(result, json);
        }
    }

    /**
     * {@code repo release <name>}: take a mono-repo out of ONE home (MRC-12).
     * What a worktree teardown runs before the home's directory goes, so the
     * primary clone is not left naming a git worktree that no longer exists.
     */
    @Command(name = "release",
            description = "Remove what this home holds of a mono-repo: a git worktree is removed "
                    + "from the primary clone (git worktree remove, then prune) and the primary "
                    + "is never touched. Refused while the checkout holds uncommitted edits or "
                    + "commits its parent lacks; for the primary clone, while any worktree of it "
                    + "exists, a home links to it, or it holds unpushed commits; and in every "
                    + "case while it holds files git ignores that are not known generated "
                    + "output (--force deletes those and names them), or is not a readable git "
                    + "repository. Same as "
                    + "`uninstall <name>` with an explicit home.")
    public static final class ReleaseCmd implements Callable<Integer> {

        @Parameters(index = "0", arity = "0..1", description = "Installed mono-repo name.")
        String name;

        @Option(names = "--all", description = "Every mono-repo this home holds.")
        boolean all;

        @Option(names = "--home", description = "Skill Manager home. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--dry-run", description = "Say what would be removed, or why not; change nothing.")
        boolean dryRun;

        @Option(names = "--force",
                description = "Delete the files git ignores along with the checkout, and name "
                        + "them. Without it a checkout holding ignored files that are not known "
                        + "generated output is refused. Never overrides uncommitted edits, "
                        + "commits the parent lacks, or a checkout that is not a readable git "
                        + "repository.")
        boolean force;

        private final SkillStore injectedStore;

        public ReleaseCmd() { this(null); }

        public ReleaseCmd(SkillStore injectedStore) { this.injectedStore = injectedStore; }

        @Override
        public Integer call() throws Exception {
            SkillStore store = injectedStore != null ? injectedStore
                    : home != null ? new SkillStore(home.toAbsolutePath().normalize())
                    : SkillStore.defaultStore();
            if (injectedStore == null) {
                try {
                    NotAHomeException.require(store.root(), "repo release --home");
                } catch (NotAHomeException notAHome) {
                    Log.error("%s", notAHome.getMessage());
                    return NotAHomeException.EXIT_CODE;
                }
            }
            if (all == (name != null && !name.isBlank())) {
                Log.error("name one mono-repo, or pass --all");
                return 2;
            }
            List<String> repos = all ? MonoRepos.names(store) : List.of(name);
            int worst = 0;
            for (String repo : repos) {
                var removed = dev.skillmanager.effects.MonoRepoRemover.remove(store,
                        dev.skillmanager.mcp.GatewayConfig.resolve(store, null), repo, dryRun, force);
                if (removed.exitCode() == 0) Log.ok("%s: %s", repo, removed.detail());
                else Log.error("%s", removed.detail());
                worst = Math.max(worst, removed.exitCode());
            }
            return worst;
        }
    }

    @Command(name = "show",
            description = "Show one installed mono-repo: its checkout path and commit, the "
                    + "built-source roots, each member unit with its path and kind, the effective "
                    + "cache description and where declared dependencies were provisioned. "
                    + "--json is the stable, versioned form. Reads only.")
    public static final class ShowCmd implements Callable<Integer> {

        @Parameters(index = "0", paramLabel = "<name>", description = "The mono-repo's name.")
        String name;

        @Option(names = "--home",
                description = "Skill Manager home to read. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--json", description = "Emit the stable, versioned JSON description.")
        boolean json;

        private final SkillStore injectedStore;

        public ShowCmd() { this(null, null); }

        public ShowCmd(SkillStore injectedStore, String name) {
            this.injectedStore = injectedStore;
            this.name = name;
        }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "repo show");
            if (store == null) {
                if (json) JsonOutput.print(error("not_a_home", "not a Skill Manager home"));
                return NotAHomeException.EXIT_CODE;
            }
            if (!MonoRepos.isInstalled(store, name)) {
                String known = String.join(", ", MonoRepos.names(store));
                String message = "no mono-repo named '" + name + "' is installed in " + store.root()
                        + (known.isEmpty() ? "" : " (installed: " + known + ")");
                Log.error("%s", message);
                if (json) JsonOutput.print(error("unknown_repo", message));
                return UNKNOWN_NAME_EXIT_CODE;
            }
            Map<String, Object> report;
            try {
                report = describe(store, name);
            } catch (IOException unreadable) {
                Log.error("%s", unreadable.getMessage());
                if (json) JsonOutput.print(error("unreadable_repo", unreadable.getMessage()));
                return UNREADABLE_EXIT_CODE;
            }
            if (json) return JsonOutput.print(report) ? 0 : 2;
            renderHuman(report);
            return 0;
        }
    }

    // -------------------------------------------------------------- provision

    @Command(name = "provision",
            description = "Bring this home to what a mono-repo's [build] table and the cache "
                    + "description say: install the pinned runner (moon, from npm) into this home "
                    + "when it does not hold that version, record its lock row, and place the "
                    + "runner's output store for the resolved mode. --fix also writes the two "
                    + "workspace settings that share the store across git worktrees. Runs no target.")
    public static final class ProvisionCmd implements Callable<Integer> {

        @Parameters(index = "0", paramLabel = "<name>", description = "The mono-repo's name.")
        String name;

        @Option(names = "--home",
                description = "Skill Manager home to write. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--fix",
                description = "Write experiments.casOutputsCache: true and "
                        + "cache.unstable_sharedWorktreeCache: true into the checkout's "
                        + ".moon/workspace.yml when it does not set them. Every other line is kept.")
        boolean fix;

        @Option(names = "--cache", paramLabel = "<mode>",
                description = "State this mode for the runner's store (cache directory moon-store) "
                        + "in this home's own layer first: shared, link, private or none.")
        String cacheMode;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        private final SkillStore injectedStore;

        public ProvisionCmd() { this(null, null); }

        public ProvisionCmd(SkillStore injectedStore, String name) {
            this.injectedStore = injectedStore;
            this.name = name;
        }

        public ProvisionCmd fix(boolean value) { this.fix = value; return this; }

        public ProvisionCmd cache(String mode) { this.cacheMode = mode; return this; }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "repo provision");
            if (store == null) {
                if (json) JsonOutput.print(error("not_a_home", "not a Skill Manager home"));
                return NotAHomeException.EXIT_CODE;
            }
            if (!MonoRepos.isInstalled(store, name)) {
                String message = "no mono-repo named '" + name + "' is installed in " + store.root();
                Log.error("%s", message);
                if (json) JsonOutput.print(error("unknown_repo", message));
                return UNKNOWN_NAME_EXIT_CODE;
            }
            dev.skillmanager.policy.CacheDescription.Mode mode = null;
            if (cacheMode != null) {
                try {
                    mode = dev.skillmanager.policy.CacheDescription.Mode.parse(cacheMode);
                } catch (RuntimeException unknown) {
                    mode = null;
                }
                if (mode == null || mode == dev.skillmanager.policy.CacheDescription.Mode.LAZY) {
                    String message = "--cache " + cacheMode + ": the runner's store is shared, link, "
                            + "private or none";
                    Log.error("%s", message);
                    if (json) JsonOutput.print(error("unknown_mode", message));
                    return UNKNOWN_NAME_EXIT_CODE;
                }
            }
            // MRC-17 (#496): refused before anything is written, as `cache set`
            // refuses it. It used to be written and reported as stated.
            String modeRefusal = BuildRunner.modeRefusal(store, mode);
            if (modeRefusal != null) {
                modeRefusal = modeRefusal.replace("<name>", name);
                Log.error("%s", modeRefusal);
                if (json) JsonOutput.print(error("refused", modeRefusal));
                return UNREADABLE_EXIT_CODE;
            }
            BuildRunner.Provisioned done;
            try {
                dev.skillmanager.policy.HomePolicy.requireLive(store, "repo provision");
                done = BuildRunner.provision(store, name, fix, mode);
            } catch (dev.skillmanager.policy.FrozenHomeException frozen) {
                Log.error("%s", frozen.getMessage());
                if (json) JsonOutput.print(error("frozen_home", frozen.getMessage()));
                return dev.skillmanager.policy.FrozenHomeException.EXIT_CODE;
            } catch (IOException | RuntimeException failed) {
                Log.error("repo provision %s: %s", name, failed.getMessage());
                if (json) JsonOutput.print(error("not_provisioned", String.valueOf(failed.getMessage())));
                return UNREADABLE_EXIT_CODE;
            }
            // MRC-14 (#477): the derived data names the runner and its targets,
            // and provisioning is what makes them readable. Not a checkout move,
            // so nothing else would rewrite the file.
            dev.skillmanager.store.MonoRepoDerivedData.afterCheckoutMove(store, name,
                    MonoRepos.checkout(store, name).orElse(null));
            List<String> problems = new ArrayList<>();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("schema", SCHEMA);
            out.put("name", name);
            out.put("home", store.root().toString());
            out.put("actions", done.actions());
            out.put("build", build(store, name, false, problems));
            out.put("problems", problems);
            if (json) return JsonOutput.print(out) ? 0 : 2;
            BuildRunner.View view = done.view();
            if (done.actions().isEmpty()) Log.ok("nothing to do for %s in %s", name, store.root());
            for (String action : done.actions()) Log.ok("%s", action);
            System.out.println("runner  " + view.build().runner() + "@" + view.installedVersion()
                    + "  " + view.binary());
            System.out.println("store   " + view.mode().wire() + "  " + dash(view.store()));
            for (String p : problems) Log.warn("%s", p);
            for (String n : view.notes()) Log.info("%s", n);
            return 0;
        }
    }

    // -------------------------------------------------------------------- env

    @Command(name = "env",
            description = "Print what a run of a mono-repo's build runner needs, as JSON: the "
                    + "checkout to run in, the pinned runner's executable, the wrap prefix, the "
                    + "environment the cache description gives (the runner's store mode and every "
                    + "[[cache.dir]] env entry), the run log, and a refusal when this home may not "
                    + "run. Names the mono-repo, or finds the one whose checkout holds --dir. This "
                    + "is the call `skt moon` makes. Reads only.")
    public static final class EnvCmd implements Callable<Integer> {

        @Parameters(index = "0", arity = "0..1", paramLabel = "<name>",
                description = "The mono-repo's name. Omitted: the mono-repo whose checkout holds --dir.")
        String name;

        @Option(names = "--dir", paramLabel = "<dir>",
                description = "A directory inside the checkout. Defaults to the working directory.")
        Path dir;

        @Option(names = "--home",
                description = "Skill Manager home to read. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--json", description = "Emit JSON. The only form; accepted for symmetry.")
        boolean json;

        private final SkillStore injectedStore;

        public EnvCmd() { this(null, null, null); }

        public EnvCmd(SkillStore injectedStore, String name, Path dir) {
            this.injectedStore = injectedStore;
            this.name = name;
            this.dir = dir;
        }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "repo env");
            if (store == null) {
                JsonOutput.print(error("not_a_home", "not a Skill Manager home"));
                return NotAHomeException.EXIT_CODE;
            }
            Path at = (dir != null ? dir : Path.of("")).toAbsolutePath().normalize();
            String repo = name;
            if (repo == null) {
                repo = BuildRunner.owning(store, at).orElse(null);
                if (repo == null) {
                    String known = String.join(", ", MonoRepos.names(store));
                    JsonOutput.print(error("no_repo", at + " is not inside the checkout of a mono-repo "
                            + "installed in " + store.root()
                            + (known.isEmpty() ? " (none is installed)" : " (installed: " + known
                                    + "; name one: repo env <name>)")));
                    return UNKNOWN_NAME_EXIT_CODE;
                }
            } else if (!MonoRepos.isInstalled(store, repo)) {
                JsonOutput.print(error("unknown_repo", "no mono-repo named '" + repo
                        + "' is installed in " + store.root()));
                return UNKNOWN_NAME_EXIT_CODE;
            }
            List<String> problems = new ArrayList<>();
            Map<String, Object> build = build(store, repo, false, problems);
            if (!Boolean.TRUE.equals(build.get("declared"))) {
                JsonOutput.print(error("no_build", "mono-repo '" + repo + "' declares no [build] table "
                        + "in " + MonoRepoParser.FILENAME + ": it has no build runner"));
                return UNREADABLE_EXIT_CODE;
            }
            if (build.get("error") != null) {
                JsonOutput.print(error("unreadable_build", String.valueOf(build.get("error"))));
                return UNREADABLE_EXIT_CODE;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("schema", SCHEMA);
            out.put("name", repo);
            out.put("home", store.root().toString());
            out.put("holding", MonoRepos.holding(store, repo).wire());
            Path checkout = MonoRepos.checkout(store, repo).orElse(null);
            out.put("checkout", checkout == null ? null : checkout.toString());
            out.put("commit", checkout != null && GitOps.isGitRepo(checkout)
                    ? GitOps.headHash(checkout) : null);
            out.put("build", build);
            out.put("problems", problems);
            return JsonOutput.print(out) ? 0 : 2;
        }
    }

    // ----------------------------------------------------------------- derive

    /**
     * {@code repo derive <name>}: rewrite the derived data by hand (MRC-14).
     * Every move of a checkout that skill-manager makes rewrites it already;
     * this is for the moves it does not make (a commit made in the checkout
     * with git, a manifest edited in place, a parent's checkout that moved
     * under a home that links to it) and for a file that was deleted.
     */
    @Command(name = "derive",
            description = "Rewrite a mono-repo's derived data, the file skt and the mono-repo "
                    + "skill read (<home>/cache/mono-repos/<name>.json): the `repo show --json` "
                    + "document as of now. Install, sync, publish and a home sync already rewrite "
                    + "it; run this after committing in the checkout with git or editing the "
                    + "manifest in place. --check writes nothing and exits 1 when it is stale.")
    public static final class DeriveCmd implements Callable<Integer> {

        @Parameters(index = "0", arity = "0..1", paramLabel = "<name>", description = "The mono-repo's name.")
        String name;

        @Option(names = "--all", description = "Every mono-repo this home holds.")
        boolean all;

        @Option(names = "--check",
                description = "Write nothing: say whether the file is current. Exit 1 when it is not.")
        boolean check;

        @Option(names = "--home",
                description = "Skill Manager home to write. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        private final SkillStore injectedStore;

        public DeriveCmd() { this(null, null); }

        public DeriveCmd(SkillStore injectedStore, String name) {
            this.injectedStore = injectedStore;
            this.name = name;
        }

        public DeriveCmd check(boolean value) { this.check = value; return this; }

        public DeriveCmd all(boolean value) { this.all = value; return this; }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "repo derive");
            if (store == null) {
                if (json) JsonOutput.print(error("not_a_home", "not a Skill Manager home"));
                return NotAHomeException.EXIT_CODE;
            }
            boolean named = name != null && !name.isBlank();
            if (all == named) {
                String message = "name one mono-repo, or pass --all";
                Log.error("%s", message);
                if (json) JsonOutput.print(error("usage", message));
                return UNKNOWN_NAME_EXIT_CODE;
            }
            if (named && !MonoRepos.isInstalled(store, name)) {
                String message = "no mono-repo named '" + name + "' is installed in " + store.root();
                Log.error("%s", message);
                if (json) JsonOutput.print(error("unknown_repo", message));
                return UNKNOWN_NAME_EXIT_CODE;
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            int worst = 0;
            for (String repo : all ? MonoRepos.names(store) : List.of(name)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", repo);
                try {
                    if (!check) MonoRepoDataGenerator.write(store, repo);
                    MonoRepoDataGenerator.Status status =
                            MonoRepoDataGenerator.status(store, repo, describeCheckout(store, repo));
                    row.put("written", !check);
                    row.put("derived", status.describe());
                    if (!status.current()) {
                        worst = Math.max(worst, UNREADABLE_EXIT_CODE);
                        if (!json) Log.warn("%s: %s", repo, status.problem());
                    } else if (!json) {
                        Log.ok("%s: %s %s", repo, check ? "current" : "wrote", status.path());
                    }
                } catch (IOException | RuntimeException failed) {
                    worst = Math.max(worst, UNREADABLE_EXIT_CODE);
                    row.put("written", false);
                    row.put("error", String.valueOf(failed.getMessage()));
                    if (!json) Log.error("repo derive %s: %s", repo, failed.getMessage());
                }
                rows.add(row);
            }
            if (json) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("schema", SCHEMA);
                out.put("home", store.root().toString());
                out.put("check", check);
                out.put("repos", rows);
                if (!JsonOutput.print(out)) return 2;
            }
            return worst;
        }
    }

    // ---------------------------------------------------------------- reports

    /** One row of {@code repo list}. */
    static Map<String, Object> summary(SkillStore store, String name) {
        InstalledUnit record = MonoRepos.record(store, name).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("version", record == null ? null : record.version());
        out.put("holding", MonoRepos.holding(store, name).wire());
        Path checkout = MonoRepos.checkout(store, name).orElse(null);
        out.put("checkout", checkout == null ? null : checkout.toString());
        out.put("commit", checkout != null && GitOps.isGitRepo(checkout)
                ? GitOps.headHash(checkout) : (record == null ? null : record.gitHash()));
        out.put("origin", record == null ? null : record.origin());
        out.put("members", MonoRepos.memberRecords(store, name).size());
        return out;
    }

    /**
     * The {@code repo show --json} document for {@code name}. Public: it is
     * the description MRC-13 and MRC-14 add their sections to and derive from.
     *
     * @throws IOException when the home has no checkout to read, or the
     *     manifest in it cannot be parsed
     */
    public static Map<String, Object> describe(SkillStore store, String name) throws IOException {
        Map<String, Object> core = describeCheckout(store, name);
        MonoRepoDataGenerator.Status derived = MonoRepoDataGenerator.status(store, name, core);
        if (!derived.current()) {
            @SuppressWarnings("unchecked")
            List<String> problems = (List<String>) core.get("problems");
            problems.add(derived.problem());
        }
        return withDerived(core, derived.describe());
    }

    /**
     * {@code core} with a {@code derived} section, placed before {@code tables}:
     * the one shape both {@code repo show --json} and the derived file have.
     */
    public static Map<String, Object> withDerived(Map<String, Object> core, Map<String, Object> derived) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : core.entrySet()) {
            if (e.getKey().equals("tables")) out.put("derived", derived);
            out.put(e.getKey(), e.getValue());
        }
        out.putIfAbsent("derived", derived);
        return out;
    }

    /**
     * Everything {@code repo show --json} says except the {@code derived}
     * section: the description of the checkout as it is now. The derived
     * data is this document, written when the checkout moves (MRC-14), so the
     * two cannot disagree about anything but when they were computed.
     *
     * @throws IOException when the home has no checkout to read, or the
     *     manifest in it cannot be parsed
     */
    public static Map<String, Object> describeCheckout(SkillStore store, String name) throws IOException {
        InstalledUnit record = MonoRepos.record(store, name).orElseThrow(
                () -> new IOException("no mono-repo named '" + name + "' is installed"));
        Holding holding = MonoRepos.holding(store, name);
        Path checkout = MonoRepos.checkout(store, name).orElseThrow(() -> new IOException(
                "mono-repo '" + name + "' has no checkout this home can read (" + holding.wire() + ")"));
        MonoRepoManifest manifest = MonoRepoParser.load(checkout);
        List<String> problems = new ArrayList<>();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", SCHEMA);
        out.put("name", name);
        out.put("version", manifest.version());
        out.put("description", manifest.description());
        out.put("home", store.root().toString());
        out.put("holding", holding.wire());

        boolean git = GitOps.isGitRepo(checkout);
        Map<String, Object> co = new LinkedHashMap<>();
        co.put("path", checkout.toString());
        co.put("writable", holding != Holding.LINK);
        co.put("commit", git ? GitOps.headHash(checkout) : null);
        co.put("branch", git ? GitOps.currentBranch(checkout) : null);
        co.put("detached", git && GitOps.currentBranch(checkout) == null);
        co.put("recorded_commit", record.gitHash());
        co.put("origin", record.origin());
        co.put("repository", record.repositoryIdentity());
        // The working tree that owns the object store: this checkout for a
        // primary or private clone, the primary clone for a git worktree.
        List<Path> trees = git ? GitOps.worktrees(checkout) : List.of();
        co.put("object_store", trees.isEmpty() ? checkout.toString() : trees.get(0).toString());
        out.put("checkout", co);
        out.put("manifest", manifest.manifestPath().toString());
        // MRC-17 (#496): a sync whose manifest was refused and whose checkout
        // could not be put back leaves the records naming one commit and the
        // checkout at another (so does a commit made by hand). Both commits
        // were printed and nothing said they disagree, or what to run.
        String at = git ? GitOps.headHash(checkout) : null;
        if (at != null && record.gitHash() != null && !record.gitHash().isBlank()
                && !at.equals(record.gitHash())) {
            problems.add("the records of '" + name + "' name commit " + shortHash(record.gitHash())
                    + " and its checkout is at " + shortHash(at) + ": its members are recorded as they "
                    + "were at " + shortHash(record.gitHash()) + ", not as checked out. Run: "
                    + (dev.skillmanager.store.HomeDescriptor.cliInvocation(store.root()) + " sync " + dev.skillmanager.store.HomeDescriptor.shellQuote(name)
                            + " " + dev.skillmanager.store.HomeDescriptor.homeArg(store.root())).strip()
                    + "  (it re-reads the member list and restates every record from the checkout"
                    + (holding == Holding.LINK ? "" : ", after moving the checkout to its upstream") + ")");
        }
        // MRC-17 (#496): what an install or sync kept on a record as an
        // outstanding error was not shown here.
        List<InstalledUnit> withErrors = new ArrayList<>();
        withErrors.add(record);
        withErrors.addAll(MonoRepos.memberRecords(store, name));
        for (InstalledUnit unit : withErrors) {
            if (unit.errors() == null) continue;
            for (InstalledUnit.UnitError error : unit.errors()) {
                problems.add(unit.name() + ": " + error.kind() + ": " + error.message() + ". Run: "
                        + (dev.skillmanager.store.HomeDescriptor.cliInvocation(store.root()) + " sync "
                                + dev.skillmanager.store.HomeDescriptor.shellQuote(name) + " "
                                + dev.skillmanager.store.HomeDescriptor.homeArg(store.root())).strip());
            }
        }

        List<Map<String, Object>> roots = new ArrayList<>();
        for (MonoRepoManifest.SourceRoot root : manifest.sources()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("name", root.name());
            r.put("path", root.path());
            r.put("language", root.language());
            Path abs = root.path().isEmpty() ? checkout : checkout.resolve(root.path());
            r.put("absolute_path", abs.toString());
            r.put("present", Files.isDirectory(abs));
            roots.add(r);
        }
        out.put("source_roots", roots);

        // Members: what the manifest lists at the checked-out commit, beside
        // what this home has recorded. The two agree after an install; a
        // difference is a manifest edited since, which a sync reconciles.
        Map<String, Member> listed = new LinkedHashMap<>();
        try {
            for (Member m : MonoRepoParser.members(manifest, checkout)) listed.put(m.name(), m);
        } catch (IOException unreadable) {
            problems.add(unreadable.getMessage());
        }
        Map<String, InstalledUnit> recorded = new LinkedHashMap<>();
        for (InstalledUnit r : MonoRepos.memberRecords(store, name)) {
            recorded.put(UnitLocator.leaf(r.name()), r);
        }
        List<String> order = new ArrayList<>(listed.keySet());
        for (String unit : recorded.keySet()) if (!listed.containsKey(unit)) order.add(unit);
        order.sort(String::compareToIgnoreCase);

        List<Map<String, Object>> members = new ArrayList<>();
        List<Map<String, Object>> dependencies = new ArrayList<>();
        for (String unit : order) {
            Member m = listed.get(unit);
            InstalledUnit r = recorded.get(unit);
            String path = m != null ? m.path() : r.subpath();
            UnitKind kind = m != null ? m.kind() : r.unitKind();
            String qualified = MonoRepos.qualified(name, unit);
            Path dir = checkout.resolve(path);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", qualified);
            row.put("unit", unit);
            row.put("kind", kind.name().toLowerCase());
            row.put("path", path);
            row.put("absolute_path", dir.toString());
            row.put("listed", m != null);
            row.put("recorded", r != null);
            row.put("present", Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS));
            // Where names are flat (an agent's skills directory, the plugin
            // marketplace) one unit goes by `unit`; false here means another
            // installed unit of that name was installed first and keeps it.
            row.put("holds_flat_name", r == null || new UnitLocator(store).holdsFlatName(qualified, kind));
            List<Map<String, Object>> skills = new ArrayList<>();
            if (Files.isDirectory(dir)) {
                try {
                    AgentUnit loaded = MonoRepoParser.loadUnit(dir, kind);
                    row.put("unit_version", loaded.version());
                    row.put("description", loaded.description());
                    if (loaded instanceof PluginUnit plugin) {
                        for (var contained : plugin.containedSkills()) {
                            Map<String, Object> s = new LinkedHashMap<>();
                            s.put("name", qualified + ":" + contained.name());
                            s.put("path", path + "/skills/" + contained.name());
                            skills.add(s);
                        }
                    }
                    for (CliDependency dep : loaded.cliDependencies()) {
                        dependencies.add(cliDependency(store, qualified, dep));
                    }
                    for (McpDependency dep : loaded.mcpDependencies()) {
                        dependencies.add(mcpDependency(qualified, dep));
                    }
                } catch (IOException | RuntimeException unreadable) {
                    problems.add(qualified + ": " + unreadable.getMessage());
                }
            }
            row.put("skills", skills);
            members.add(row);
            if (m != null && r == null) {
                problems.add(qualified + " is listed by the manifest and has no record in this home");
            } else if (m == null) {
                problems.add(qualified + " is recorded in this home and the manifest no longer lists it");
            }
        }
        out.put("members", members);

        out.put("cache", cache(store, manifest, checkout, problems));
        out.put("build", build(store, name, true, problems));
        // MRC-14 (#477): what the repository says to an agent. Advice, so a
        // malformed key is a problem here and never a refusal.
        RepoAgent agent = RepoAgent.of(manifest);
        out.put("agent", agent.describe(checkout));
        problems.addAll(agent.problemsIn(checkout));
        out.put("dependencies", dependencies);
        // Which top-level tables the manifest holds: [build] and [agent] are
        // read by the tickets that own them (MRC-13, MRC-14), from this parse.
        out.put("tables", new ArrayList<>(manifest.tables().keySet()));
        out.put("problems", problems);
        return out;
    }

    private static Map<String, Object> cache(SkillStore store, MonoRepoManifest manifest, Path checkout,
                                             List<String> problems) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            CacheResolver resolver = CacheResolver.forHome(store, manifest.cacheForHome(), checkout);
            List<Map<String, Object>> classes = new ArrayList<>();
            for (CacheClass cls : CacheClass.values()) {
                CacheResolver.Decision d = resolver.resolve(cls);
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("class", cls.wire());
                c.put("mode", d.mode().wire());
                c.put("layer", d.layer().wire());
                c.put("source", d.source());
                c.put("declared_by_repo", manifest.cache().mode(cls) == null
                        ? null : manifest.cache().mode(cls).wire());
                classes.add(c);
            }
            out.put("classes", classes);
            List<Map<String, Object>> dirs = new ArrayList<>();
            for (CacheResolver.DirDecision dir : resolver.dirs()) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("name", dir.dir().name());
                d.put("path", dir.dir().path());
                d.put("absolute_path", dir.path() == null ? null : dir.path().toString());
                d.put("mode", dir.decision().mode().wire());
                d.put("layer", dir.decision().layer().wire());
                d.put("declared_by", dir.declaredBy().wire());
                d.put("env", dir.dir().env());
                dirs.add(d);
            }
            out.put("dirs", dirs);
            problems.addAll(resolver.problems());
        } catch (IOException | RuntimeException unreadable) {
            problems.add("cache description: " + unreadable.getMessage());
            out.put("classes", List.of());
            out.put("dirs", List.of());
        }
        return out;
    }

    /**
     * The {@code build} section: the pinned runner, where its store is, the
     * environment a run gets, the run log, and (with {@code withTargets}) the
     * runner's targets with what it last said about each.
     *
     * <p>{@code {"declared": false}} for a mono-repo with no {@code [build]}
     * table. Public: {@code repo env} prints it and MRC-14 derives from it.
     */
    public static Map<String, Object> build(SkillStore store, String name, boolean withTargets,
                                            List<String> problems) {
        Map<String, Object> out = new LinkedHashMap<>();
        BuildRunner.View view;
        try {
            view = BuildRunner.view(store, name).orElse(null);
        } catch (IOException | RuntimeException unreadable) {
            out.put("declared", true);
            out.put("error", unreadable.getMessage());
            problems.add("[build]: " + unreadable.getMessage());
            return out;
        }
        if (view == null) {
            out.put("declared", false);
            return out;
        }
        RepoBuild build = view.build();
        out.put("declared", true);
        out.put("runner", build.runner());
        out.put("version", build.version());
        out.put("package", build.spec());
        out.put("wrap", build.wrap());
        out.put("exposes", build.targets().isEmpty() ? List.of("*:*") : build.targets());
        out.put("provisioned", view.provisioned());
        out.put("installed_version", view.installedVersion());
        out.put("pin_matches", view.provisioned() && view.pinMatches());
        out.put("binary", view.binary() == null ? null : view.binary().toString());
        Map<String, Object> lock = null;
        if (view.lock() != null) {
            lock = new LinkedHashMap<>();
            lock.put("backend", view.lock().backend());
            lock.put("tool", view.lock().tool());
            lock.put("version", view.lock().version());
            lock.put("requested_by", view.lock().requestedBy());
        }
        out.put("lock", lock);
        out.put("run_in", view.checkout().toString());
        out.put("runnable", view.refusal() == null);
        out.put("refusal", view.refusal());
        out.put("door", "skt moon");

        Map<String, Object> cache = new LinkedHashMap<>();
        cache.put("dir", BuildRunner.STORE_DIR);
        cache.put("mode", view.mode().wire());
        cache.put("layer", view.decision() == null ? null : view.decision().layer().wire());
        cache.put("source", view.decision() == null ? null : view.decision().source());
        cache.put("store", view.store() == null ? null : view.store().toString());
        cache.put("user_store", view.userStore().toString());
        cache.put("placed", view.placed());
        cache.put("read_only", view.readOnly());
        cache.put("primary_checkout", view.mainCheckout().toString());
        cache.put("linked_worktree", view.linkedWorktree());
        Map<String, Object> ws = new LinkedHashMap<>();
        ws.put("file", view.workspace().file().toString());
        ws.put("present", view.workspace().present());
        ws.put("casOutputsCache", view.workspace().casOutputsCache());
        ws.put("unstable_sharedWorktreeCache", view.workspace().sharedWorktreeCache());
        cache.put("workspace_settings", ws);
        out.put("cache", cache);
        out.put("env", view.env());
        out.put("run_log", view.runLog().toString());
        out.put("run_log_schema", BuildRunner.RUN_LOG_SCHEMA);
        out.put("freshness", BuildRunner.FRESHNESS);
        out.put("notes", view.notes());
        problems.addAll(view.problems());

        if (!withTargets) return out;
        List<Map<String, Object>> targets = new ArrayList<>();
        String targetsError = null;
        boolean targetsKnown = false;
        if (view.holding() == Holding.LINK) {
            targetsError = "not read: this home reads its parent's checkout and does not run the "
                    + "runner in it";
        } else if (!view.provisioned()) {
            targetsError = "not read: the runner is not provisioned in this home";
        } else {
            // MRC-17 (#496): the kept list, never a wait on the runner. A list
            // that could not be read is `targets_known: false` with a problem
            // naming the command; it used to be either a 120 s wait or an
            // empty list.
            BuildRunner.TargetList listed = BuildRunner.targetList(store, view);
            targetsKnown = listed.known();
            if (!listed.known()) {
                targetsError = listed.problem();
                problems.add("build targets: " + listed.problem());
            }
            {
                for (BuildRunner.Target t : listed.targets()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("target", t.target());
                    row.put("project", t.project());
                    row.put("task", t.task());
                    row.put("type", t.type());
                    row.put("command", t.command());
                    row.put("inputs", t.inputs());
                    row.put("outputs", t.outputs());
                    row.put("artifact", dev.skillmanager.artifacts.ArtifactIds.repoBuildTarget(name, t.target()));
                    BuildRunner.LastRun last = BuildRunner.lastRun(view, t).orElse(null);
                    row.put("state", last == null ? "never-run"
                            : last.exitCode() != null && last.exitCode() != 0 ? "failed" : "passed");
                    Map<String, Object> lr = null;
                    if (last != null) {
                        lr = new LinkedHashMap<>();
                        lr.put("hash", last.hash());
                        lr.put("exit_code", last.exitCode());
                        lr.put("at", last.at());
                        lr.put("cache", last.cache());
                        lr.put("commit", last.commit());
                        lr.put("store_holds", last.storeHolds());
                        lr.put("source", last.source());
                    }
                    row.put("last_run", lr);
                    targets.add(row);
                }
            }
        }
        out.put("targets", targets);
        out.put("targets_known", targetsKnown);
        out.put("targets_error", targetsError);
        // A workflow is a target of the project named `workflows` (MRC-14).
        List<String> workflows = new ArrayList<>();
        for (Map<String, Object> t : targets) {
            if (WORKFLOWS_PROJECT.equals(t.get("project"))) workflows.add(String.valueOf(t.get("target")));
        }
        out.put("workflows", workflows);
        return out;
    }

    private static Map<String, Object> cliDependency(SkillStore store, String member, CliDependency dep) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("member", member);
        d.put("kind", "cli");
        d.put("name", dep.name());
        d.put("backend", dep.backend());
        d.put("spec", dep.spec());
        // Where the home provisioned it, when it has. The shared store's own
        // path and fingerprint join this row with the shared store (MRC-7).
        Path shim = store.cliBinDir().resolve(dep.name());
        boolean there = Files.exists(shim, LinkOption.NOFOLLOW_LINKS);
        d.put("provisioned", there);
        d.put("path", there ? shim.toString() : null);
        Path resolved = null;
        if (there) {
            try {
                resolved = shim.toRealPath();
            } catch (IOException dangling) {
                resolved = null;
            }
        }
        d.put("resolved_path", resolved == null ? null : resolved.toString());
        return d;
    }

    private static Map<String, Object> mcpDependency(String member, McpDependency dep) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("member", member);
        d.put("kind", "mcp");
        d.put("name", dep.name());
        d.put("provisioned", null);
        d.put("path", null);
        return d;
    }

    @SuppressWarnings("unchecked")
    private static void renderHuman(Map<String, Object> r) {
        Map<String, Object> co = (Map<String, Object>) r.get("checkout");
        System.out.println("mono-repo " + r.get("name") + "@" + r.get("version"));
        if (r.get("description") != null) System.out.println("  " + r.get("description"));
        System.out.println("  home      " + r.get("home"));
        System.out.println("  holds     " + r.get("holding")
                + (Boolean.TRUE.equals(co.get("writable")) ? "" : " (read-only: the parent's checkout)"));
        System.out.println("  checkout  " + co.get("path"));
        System.out.println("  commit    " + dash(co.get("commit"))
                + (co.get("branch") == null ? " (detached)" : " (branch " + co.get("branch") + ")"));
        System.out.println("  origin    " + dash(co.get("origin")));
        System.out.println("source roots:");
        List<Map<String, Object>> roots = (List<Map<String, Object>>) r.get("source_roots");
        if (roots.isEmpty()) System.out.println("  (none declared)");
        for (Map<String, Object> root : roots) {
            System.out.printf("  %-20s %s%s%n", root.get("path"),
                    root.get("language") == null ? "" : "[" + root.get("language") + "] ",
                    root.get("absolute_path"));
        }
        System.out.println("members:");
        List<Map<String, Object>> members = (List<Map<String, Object>>) r.get("members");
        if (members.isEmpty()) System.out.println("  (none listed)");
        for (Map<String, Object> m : members) {
            System.out.printf("  %-36s %-8s %s%n", m.get("name"), m.get("kind"), m.get("path"));
            for (Map<String, Object> s : (List<Map<String, Object>>) m.get("skills")) {
                System.out.printf("    %-34s %-8s %s%n", s.get("name"), "skill", s.get("path"));
            }
        }
        System.out.println("cache:");
        Map<String, Object> cache = (Map<String, Object>) r.get("cache");
        for (Map<String, Object> c : (List<Map<String, Object>>) cache.get("classes")) {
            System.out.printf("  %-13s %-8s (decided by %s: %s)%n",
                    c.get("class"), c.get("mode"), c.get("layer"), c.get("source"));
        }
        for (Map<String, Object> d : (List<Map<String, Object>>) cache.get("dirs")) {
            System.out.printf("  dir %-9s %-8s %s%n", d.get("name"), d.get("mode"), d.get("absolute_path"));
        }
        Map<String, Object> build = (Map<String, Object>) r.get("build");
        if (build != null && Boolean.TRUE.equals(build.get("declared")) && build.get("runner") != null) {
            Map<String, Object> bc = (Map<String, Object>) build.get("cache");
            System.out.println("build:");
            System.out.printf("  runner    %s@%s (%s)%n", build.get("runner"), build.get("version"),
                    Boolean.TRUE.equals(build.get("provisioned"))
                            ? "installed " + build.get("installed_version") + " at " + build.get("binary")
                            : "not provisioned");
            System.out.printf("  store     %-8s %s%s%n", bc.get("mode"), dash(bc.get("store")),
                    Boolean.TRUE.equals(bc.get("read_only")) ? " (read-only)" : "");
            System.out.println("  run with  skt moon run <target>   (log: " + build.get("run_log") + ")");
            List<Map<String, Object>> targets = (List<Map<String, Object>>) build.get("targets");
            for (String note : (List<String>) build.get("notes")) System.out.println("  note      " + note);
            if (build.get("targets_error") != null) {
                System.out.println("  targets   " + build.get("targets_error"));
            }
            for (Map<String, Object> t : targets == null ? List.<Map<String, Object>>of() : targets) {
                Map<String, Object> last = (Map<String, Object>) t.get("last_run");
                System.out.printf("  %-28s %-9s %s%n", t.get("target"), t.get("state"),
                        last == null ? "" : dash(last.get("at")) + " " + shortHash(last.get("hash"))
                                + (last.get("cache") == null ? "" : " cache " + last.get("cache")));
            }
        }
        Map<String, Object> agent = (Map<String, Object>) r.get("agent");
        if (agent != null && Boolean.TRUE.equals(agent.get("declared"))) {
            System.out.println("agent:");
            if (agent.get("summary") != null) System.out.println("  " + agent.get("summary"));
            for (String line : (List<String>) agent.get("status_lines")) System.out.println("  | " + line);
            for (Map<String, Object> e : (List<Map<String, Object>>) agent.get("entry_points")) {
                System.out.printf("  read  %-18s %s%n", e.get("name"), e.get("absolute_path"));
            }
            Map<String, Object> notes = (Map<String, Object>) agent.get("notes");
            if (notes != null) System.out.println("  notes " + notes.get("absolute_path"));
            Map<String, Object> unknown = (Map<String, Object>) agent.get("unknown");
            if (!unknown.isEmpty()) {
                System.out.println("  kept, not read: " + String.join(", ", unknown.keySet()));
            }
        }
        Map<String, Object> derived = (Map<String, Object>) r.get("derived");
        if (derived != null) {
            System.out.println("derived   " + derived.get("path") + (Boolean.TRUE.equals(derived.get("current"))
                    ? " (current)" : " (NOT current: " + derived.get("reason") + ")"));
        }
        List<Map<String, Object>> deps = (List<Map<String, Object>>) r.get("dependencies");
        if (!deps.isEmpty()) {
            System.out.println("dependencies:");
            for (Map<String, Object> d : deps) {
                System.out.printf("  %-4s %-20s %-36s %s%n", d.get("kind"), d.get("name"),
                        d.get("member"), dash(d.get("path")));
            }
        }
        List<String> problems = (List<String>) r.get("problems");
        if (!problems.isEmpty()) {
            System.out.println("problems:");
            for (String p : problems) System.out.println("  " + p);
        }
    }

    private static String shortHash(Object hash) {
        if (hash == null) return "-";
        String h = hash.toString();
        return h.substring(0, Math.min(8, h.length()));
    }

    private static String dash(Object value) {
        return value == null ? "-" : value.toString();
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("error", code);
        out.put("message", message);
        return out;
    }

    private static SkillStore requireHome(SkillStore injected, Path home, String role) {
        SkillStore store = injected != null ? injected
                : home != null ? new SkillStore(home.toAbsolutePath().normalize())
                : SkillStore.defaultStore();
        if (store.isHome()) return store;
        Log.error("%s: %s is not a Skill Manager home", role, store.root());
        return null;
    }
}
