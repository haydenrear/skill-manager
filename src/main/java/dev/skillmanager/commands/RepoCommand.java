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
 * provisioned. Build targets and their state are MRC-13's and are not in it.
 */
@Command(name = "repo",
        description = "List the mono-repos this home has installed and show where one's "
                + "checkout, source roots and member units are.",
        subcommands = {
                RepoCommand.ListCmd.class,
                RepoCommand.ShowCmd.class,
                RepoCommand.PublishCmd.class,
                RepoCommand.ReleaseCmd.class
        })
public final class RepoCommand implements Callable<Integer> {

    /** Version of the {@code --json} documents. Bumped on a breaking change. */
    public static final int SCHEMA = 1;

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
                    + "exists, a home links to it, or it holds unpushed commits. Same as "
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
                        dev.skillmanager.mcp.GatewayConfig.resolve(store, null), repo, dryRun);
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
