package dev.skillmanager.project;

import dev.skillmanager.app.SyncUseCase;
import dev.skillmanager.effects.Executor;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.effects.SkillEffect;
import dev.skillmanager.effects.SyncGitPin;
import dev.skillmanager.mcp.GatewayConfig;
import dev.skillmanager.model.Coord;
import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.model.SkillProject;
import dev.skillmanager.model.SkillProjectParser;
import dev.skillmanager.model.SkillProjectParser.ProjectRepoRef;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitRepo;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The mono-repo half of {@code project resolve} (MRC-12, #475; MRC-10's
 * deferred finding DEF-MRC10-002).
 *
 * <h2>The project IS the mono-repo (case 1), without being told</h2>
 *
 * <p>When the project checkout holds {@code skill-manager-repo.toml} and the
 * home being resolved is that checkout's own {@code .skill-manager}, resolve
 * records the repository with holding {@code PROJECT}: no home holds a copy
 * and every member's record points into the project checkout
 * ({@code TheCheckoutLivesWhereTheLayoutSays}). Already recorded, its records
 * are restated from wherever the checkout is now. A project resolved into a
 * home that is somewhere else is left alone, with a note: that home's records
 * would have no checkout to point into.
 *
 * <h2>A project USES a mono-repo (case 2): {@code repos}</h2>
 *
 * <p>Each entry of the manifest's {@code repos} section
 * ({@link SkillProjectParser#repos}) is installed when this home does not
 * hold it, by the same installer {@code install} uses, so a home with no
 * parent takes the primary clone and a home below one that holds it takes its
 * git worktree. An entry with a sha {@code revision} is then held at that
 * commit, as a WHOLE: the pin moves the repository's one checkout and every
 * member's record with it.
 */
public final class ProjectMonoRepos {

    private static final java.util.regex.Pattern SHA = java.util.regex.Pattern.compile("[0-9a-fA-F]{7,40}");

    private ProjectMonoRepos() {}

    /**
     * @param recorded  mono-repos recorded as this project's own checkout
     * @param installed mono-repos installed from the {@code repos} section
     * @param pinned    mono-repos moved to their declared revision
     */
    public record Report(List<String> recorded, List<String> installed, List<String> pinned) {
        public Report {
            recorded = List.copyOf(recorded);
            installed = List.copyOf(installed);
            pinned = List.copyOf(pinned);
        }
    }

    public static Report resolve(SkillStore store, GatewayConfig gw, SkillProject project,
                                 boolean reconcilePins) throws IOException {
        List<String> recorded = new ArrayList<>();
        List<String> installed = new ArrayList<>();
        List<String> pinned = new ArrayList<>();
        Path root = project.projectRoot();
        if (root != null) recordProjectCheckout(store, gw, root).ifPresent(recorded::add);

        List<ProjectRepoRef> declared = project.manifestPath() == null ? List.of()
                : SkillProjectParser.reposOf(project.manifestPath());
        for (ProjectRepoRef ref : declared) {
            if (!ref.install()) continue;
            Optional<String> held = heldAs(store, ref);
            String sha = ref.revision() != null && SHA.matcher(ref.revision()).matches()
                    ? ref.revision().toLowerCase(java.util.Locale.ROOT) : null;
            if (held.isEmpty()) {
                MonoRepoInstaller.Outcome done = MonoRepoInstaller.install(store, gw, ref.source(),
                        ref.revision(), new MonoRepoInstaller.Options(true, false, gw != null, true,
                                false, false));
                if (done.exitCode() != 0 || done.repo() == null) {
                    throw new IOException("project resolve could not install the mono-repo declared "
                            + "as repos." + ref.alias() + " (" + ref.source() + "); see the refusal "
                            + "above. Nothing else was resolved.");
                }
                installed.add(done.repo());
                held = Optional.of(done.repo());
            }
            if (sha != null && reconcilePins && pin(store, gw, held.get(), sha)) pinned.add(held.get());
        }
        return new Report(recorded, installed, pinned);
    }

    /** Record the project checkout as case 1 when it is a mono-repo and this home sits in it. */
    private static Optional<String> recordProjectCheckout(SkillStore store, GatewayConfig gw, Path root)
            throws IOException {
        if (!MonoRepoParser.looksLikeMonoRepo(root)) return Optional.empty();
        MonoRepoManifest manifest = MonoRepoParser.load(root);
        String repo = manifest.name();
        Path holder = store.root().toAbsolutePath().normalize().getParent();
        if (holder == null || !sameDir(holder, root)) {
            Log.info("%s is mono-repo '%s', and this home (%s) is not its own .skill-manager: a "
                            + "project that is a mono-repo is recorded in the home its checkout holds, "
                            + "so nothing is recorded here", root, repo, store.root());
            return Optional.empty();
        }
        if (MonoRepos.isInstalled(store, repo)) {
            if (MonoRepos.holding(store, repo) == Holding.PROJECT) {
                MonoRepos.restateFromCheckout(store, repo);
                return Optional.of(repo);
            }
            Log.warn("the project checkout is mono-repo '%s', and this home already holds '%s' as %s; "
                            + "left as it is", repo, repo, MonoRepos.holding(store, repo).wire());
            return Optional.empty();
        }
        if (store.containsUnit(repo)) {
            Log.warn("the project checkout is mono-repo '%s', and '%s' is already the name of an "
                    + "installed unit; not recorded", repo, repo);
            return Optional.empty();
        }
        if (!GitOps.isGitRepo(root)) {
            Log.warn("%s holds %s and is not the top level of a git checkout; a mono-repo is a git "
                    + "repository, so it is not recorded", root, MonoRepoParser.FILENAME);
            return Optional.empty();
        }
        MonoRepoInstaller.Outcome done = MonoRepoInstaller.install(store, gw, "file:" + root, null,
                new MonoRepoInstaller.Options(true, false, gw != null, true, false, false));
        if (done.exitCode() != 0 || done.holding() != Holding.PROJECT) {
            throw new IOException("project resolve could not record the project checkout as mono-repo '"
                    + repo + "'; see the refusal above");
        }
        Log.ok("the project is mono-repo %s: recorded with no copy (%d member(s) read from %s)",
                repo, done.members().size(), root);
        return Optional.of(repo);
    }

    /** The installed mono-repo {@code ref} names, by alias or by where it came from. */
    private static Optional<String> heldAs(SkillStore store, ProjectRepoRef ref) {
        if (MonoRepos.isInstalled(store, ref.alias())) return Optional.of(ref.alias());
        String wanted = identityOf(ref.source());
        if (wanted == null) return Optional.empty();
        for (String repo : MonoRepos.names(store)) {
            String origin = MonoRepos.record(store, repo).map(InstalledUnit::origin).orElse(null);
            if (wanted.equals(identityOf(origin))) return Optional.of(repo);
        }
        return Optional.empty();
    }

    /** One spelling for a coordinate and for a recorded origin: a URL without noise, or a real path. */
    private static String identityOf(String source) {
        if (source == null || source.isBlank()) return null;
        String trimmed = source.trim();
        String local = trimmed.startsWith("file:") ? trimmed.substring("file:".length()) : trimmed;
        Optional<Coord.DirectGit> git = Coord.gitSource(local);
        String url = git.isPresent() ? git.get().url() : local;
        if (url.startsWith("file://")) url = url.substring("file://".length());
        try {
            Path path = Path.of(url);
            if (path.isAbsolute() && Files.exists(path)) return UnitRepo.identity(path.toRealPath().toString());
        } catch (IOException | RuntimeException notAPath) {
            // a URL
        }
        return UnitRepo.identity(url);
    }

    /** Move {@code repo}'s one checkout to {@code sha}. True when it moved. */
    private static boolean pin(SkillStore store, GatewayConfig gw, String repo, String sha)
            throws IOException {
        Path checkout = MonoRepos.checkout(store, repo).orElse(null);
        String head = checkout == null ? null : GitOps.headHash(checkout);
        if (head != null && head.startsWith(sha)) return false;
        var opts = new SyncUseCase.Options(false, false, false, true, true, false, false, false);
        var program = SyncUseCase.buildProgram(store, gw, opts,
                List.of(new SyncUseCase.Target.Git(repo, new SkillEffect.SyncGit.Pin(null, null, sha))),
                List.of());
        Executor.Outcome<SyncUseCase.Report> outcome = new Executor(store, gw).runStaged(program);
        List<String> off = SyncGitPin.offPin(store, repo, sha);
        if (!off.isEmpty() || outcome.rolledBack() || outcome.result().worstRc() != 0) {
            throw new IOException("project resolve could not put mono-repo " + repo + " on its declared "
                    + "revision " + sha + ": " + (off.isEmpty() ? "see the refusal above"
                            : String.join("; ", off)) + (outcome.rolledBack() ? " (rolled back)" : ""));
        }
        Log.ok("pins: moved mono-repo %s to its skill-project.toml revision %s", repo, sha);
        return true;
    }

    private static boolean sameDir(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }
}
