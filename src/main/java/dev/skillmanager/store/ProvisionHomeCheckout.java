package dev.skillmanager.store;

import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.store.MonoRepos.Holding;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Gives a child home its checkout of a mono-repo its parent home holds
 * (MRC-10, #473; {@code MonoRepoSyncInternal}'s {@code ProvisionHomeCheckout}).
 *
 * <p>A child home is made by applying the {@code repos} cache class's mode to
 * its parent:
 *
 * <table>
 *   <caption>what the child holds</caption>
 *   <tr><th>parent holds</th><th>mode</th><th>child gets</th></tr>
 *   <tr><td>the project checkout (case 1)</td><td>any</td>
 *       <td>nothing of its own: its records point at the directory that holds
 *           it, the ticket worktree</td></tr>
 *   <tr><td>a checkout (case 2)</td><td>{@code shared}</td>
 *       <td>a git worktree of the primary clone, DETACHED at the commit its
 *           parent is at</td></tr>
 *   <tr><td>a checkout (case 2)</td><td>{@code link}</td>
 *       <td>no checkout; it reads its parent's and never writes it</td></tr>
 *   <tr><td>a checkout (case 2)</td><td>{@code private}</td>
 *       <td>a full clone with its own object store</td></tr>
 *   <tr><td>a checkout (case 2)</td><td>{@code none}</td>
 *       <td>nothing, and no record</td></tr>
 * </table>
 *
 * <p>{@code shared} is the default for this class: the mono-repo layer states
 * it ({@link MonoRepoManifest#cacheForHome}), since the built-in profile
 * {@code full} says {@code private}.
 *
 * <p><b>Below a private clone a home may link or clone, never take a git
 * worktree</b>: its parent's commits are not in the primary clone's object
 * store. {@code shared} there is carried out as {@code private}, and the
 * outcome says so.
 *
 * <p>This class adds nothing to an agent: no hook, no projection. It places a
 * checkout and states the records.
 */
public final class ProvisionHomeCheckout {

    private ProvisionHomeCheckout() {}

    /**
     * What one provisioning did.
     *
     * @param repo     the mono-repo
     * @param holding  what the child holds now
     * @param checkout the directory the child reads, or null when it holds nothing
     * @param mode     the mode carried out
     * @param decision where the mode came from
     * @param notes    anything the caller should print
     */
    public record Outcome(String repo, Holding holding, Path checkout, Mode mode, String decision,
                          List<String> notes) {
        public Outcome { notes = notes == null ? List.of() : List.copyOf(notes); }
    }

    /** Provision every mono-repo {@code parent} holds into {@code child}, each by its own mode. */
    public static List<Outcome> provisionAll(SkillStore parent, SkillStore child) throws IOException {
        List<Outcome> out = new ArrayList<>();
        for (String repo : MonoRepos.names(parent)) out.add(provision(parent, child, repo, null));
        return out;
    }

    /**
     * What {@code home clone} does for the {@code repos} class: every
     * mono-repo {@code parent} records is provisioned into {@code child},
     * which the clone has just made and which holds a COPY of the parent's
     * records and no checkout.
     *
     * <p>Unlike {@link #provisionAll}, a repository that cannot be given to
     * this copy does not fail the clone; its copied records are dropped and
     * the outcome says why:
     *
     * <ul>
     *   <li>the parent records it and holds no checkout to read;</li>
     *   <li>it is the parent's PROJECT (case 1) and the copy does not sit in
     *       a checkout of that repository, so there is nothing for it to
     *       read.</li>
     * </ul>
     *
     * <p>A git failure does fail the clone: a home that claims a checkout it
     * does not have is worse than no home.
     *
     * @param portable the copy is leaving this machine: it gets a full clone
     *                 of each repository, since a git worktree and a link both
     *                 reach back into the parent
     */
    public static List<Outcome> provisionForClone(SkillStore parent, SkillStore child, boolean portable)
            throws IOException {
        List<Outcome> out = new ArrayList<>();
        for (String repo : MonoRepos.names(parent)) {
            Holding parentHolds = MonoRepos.holding(parent, repo);
            if (parentHolds == Holding.NONE || MonoRepos.checkout(parent, repo).isEmpty()) {
                MonoRepos.forget(child, repo);
                out.add(new Outcome(repo, Holding.NONE, null, null, "nothing to provision from",
                        List.of("the source home records it and holds no checkout to read; "
                                + "not carried into this home")));
                continue;
            }
            if (parentHolds == Holding.PROJECT) {
                Path project = child.root().toAbsolutePath().normalize().getParent();
                boolean sameRepo = project != null && MonoRepoParser.looksLikeMonoRepo(project)
                        && repo.equals(MonoRepoParser.load(project).name());
                if (!sameRepo) {
                    MonoRepos.forget(child, repo);
                    out.add(new Outcome(repo, Holding.NONE, null, null,
                            "the project is the mono-repo: no home holds a copy",
                            List.of("it is the source home's project, and " + project + " is not a "
                                    + "checkout of it; not carried into this home")));
                    continue;
                }
                out.add(provision(parent, child, repo, null));
                continue;
            }
            Mode forced = null;
            List<String> notes = new ArrayList<>();
            if (portable) {
                Mode planned = plannedMode(parent, child, repo).orElse(Mode.PRIVATE);
                if (planned != Mode.NONE) {
                    forced = Mode.PRIVATE;
                    if (planned != Mode.PRIVATE) {
                        notes.add("--portable: a full clone instead of " + planned.wire()
                                + ", which would reach back into the source home");
                    }
                }
            }
            // The copy holds the parent's records and no checkout. They are
            // restated, not dropped first: when the repository was installed
            // travels with the home (it decides flat names).
            Outcome done = provision(parent, child, repo, forced);
            if (!notes.isEmpty()) {
                notes.addAll(done.notes());
                done = new Outcome(done.repo(), done.holding(), done.checkout(), done.mode(),
                        done.decision(), notes);
            }
            out.add(done);
        }
        return out;
    }

    /**
     * Provision {@code repo} into {@code child} from {@code parent}.
     *
     * @param forced the mode to carry out, or null to resolve the {@code repos}
     *               class through the child's cache description
     * @throws IOException when the parent does not hold the repository, the
     *     child already holds something else there, or git refuses
     */
    public static Outcome provision(SkillStore parent, SkillStore child, String repo, Mode forced)
            throws IOException {
        Holding parentHolds = MonoRepos.holding(parent, repo);
        InstalledUnit parentRecord = MonoRepos.record(parent, repo).orElse(null);
        if (parentHolds == Holding.NONE || parentRecord == null) {
            throw new IOException("the parent home " + parent.root() + " does not hold mono-repo '"
                    + repo + "'; there is nothing to provision from");
        }
        Fs.ensureDir(child.installedDir());

        if (parentHolds == Holding.PROJECT) return provisionProject(child, repo, parentRecord);

        // The home whose checkout the parent reads: itself, or through links
        // the nearest ancestor that holds one.
        Path source = MonoRepos.checkout(parent, repo).orElseThrow(() -> new IOException(
                "the parent home " + parent.root() + " has no checkout of '" + repo + "' to read"));
        MonoRepoManifest manifest = MonoRepoParser.load(source);
        Holding sourceHolds = holdingOfCheckout(parent, repo, source);

        List<String> notes = new ArrayList<>();
        Mode mode;
        String decision;
        if (forced != null) {
            mode = forced;
            decision = "stated by the caller";
        } else {
            CacheResolver.Decision d = CacheResolver.forHome(child, manifest.cacheForHome(), source)
                    .resolve(CacheClass.REPOS);
            mode = d.mode();
            decision = d.layer().wire() + ": " + d.source();
        }
        if (mode == Mode.LAZY) {
            // The class does not honour lazy; a description never resolves to
            // it, and a caller that forces it gets the default.
            mode = Mode.SHARED;
            notes.add("repos does not honour lazy; provisioned shared");
        }
        if (mode == Mode.SHARED && !sourceHolds.sharesStore()) {
            mode = Mode.PRIVATE;
            notes.add("the parent holds a private clone of " + repo + ", whose commits are not in "
                    + "the primary clone's object store: a home below it may link or clone, so "
                    + "shared was carried out as private");
        }

        Path dest = MonoRepos.homeCheckout(child, repo);
        switch (mode) {
            case NONE -> {
                requireAbsentOrEmpty(dest, repo);
                MonoRepos.forget(child, repo);
                return new Outcome(repo, Holding.NONE, null, mode, decision, notes);
            }
            case LINK -> {
                requireAbsentOrEmpty(dest, repo);
                MonoRepos.restate(child, manifest, source, MonoRepos.PLACE_LINK,
                        parentRecord.origin(), parentRecord.installSource());
                // MRC-17 (#496): a linking home left no trace where the removal
                // of the clone it reads could find it.
                MonoRepoCustody.recordLinker(source, child);
                return new Outcome(repo, Holding.LINK, source, mode, decision, notes);
            }
            case SHARED -> {
                requireAbsentOrEmpty(dest, repo);
                Fs.ensureDir(dest.getParent());
                if (Files.isDirectory(dest)) Files.delete(dest);
                String refused = GitOps.worktreeAddDetached(source, dest, GitOps.headHash(source));
                if (refused != null) {
                    throw new IOException("could not add a git worktree of " + source + " at " + dest
                            + ": " + refused);
                }
            }
            case PRIVATE -> {
                requireAbsentOrEmpty(dest, repo);
                Fs.ensureDir(dest.getParent());
                if (Files.isDirectory(dest)) Files.delete(dest);
                if (!GitOps.clone(dest, source.toString(), null)) {
                    throw new IOException("could not clone " + source + " to " + dest);
                }
                // The clone's origin is the repository's, not the parent's
                // checkout, so it fetches what every other checkout fetches.
                if (parentRecord.origin() != null && !parentRecord.origin().isBlank()) {
                    GitOps.setOrigin(dest, parentRecord.origin());
                }
                // `git clone` wrote "clone: from <parent's checkout>" into the
                // new reflogs. A private clone names its repository, not the
                // home it was made beside.
                Fs.deleteRecursive(dest.resolve(".git").resolve("logs"));
                String at = GitOps.headHash(source);
                if (at != null && !at.equals(GitOps.headHash(dest))) GitOps.checkoutDetached(dest, at);
            }
            case LAZY -> throw new IllegalStateException("lazy was replaced above");
        }
        MonoRepos.restate(child, MonoRepoParser.load(dest), dest, null,
                parentRecord.origin(), parentRecord.installSource());
        return new Outcome(repo, MonoRepos.holding(child, repo), dest, mode, decision, notes);
    }

    /**
     * Case 1: the project is the mono-repo. The child home's checkout is the
     * directory that holds it, which is the ticket worktree; the home holds no
     * copy and its records point into that directory.
     */
    private static Outcome provisionProject(SkillStore child, String repo, InstalledUnit parentRecord)
            throws IOException {
        Path project = child.root().toAbsolutePath().normalize().getParent();
        if (project == null || !MonoRepoParser.looksLikeMonoRepo(project)) {
            throw new IOException("'" + repo + "' is the project of the parent home, so this home's "
                    + "checkout is the directory that holds it; " + project + " holds no "
                    + MonoRepoParser.FILENAME);
        }
        MonoRepoManifest manifest = MonoRepoParser.load(project);
        if (!repo.equals(manifest.name())) {
            throw new IOException(project + " is mono-repo '" + manifest.name() + "', not '" + repo + "'");
        }
        MonoRepos.restate(child, manifest, project, MonoRepos.PLACE_PROJECT,
                parentRecord.origin(), parentRecord.installSource());
        return new Outcome(repo, Holding.PROJECT, project, null,
                "the project is the mono-repo: no home holds a copy", List.of());
    }

    /** What the home that actually owns {@code checkout} holds: the parent, or the ancestor it links to. */
    private static Holding holdingOfCheckout(SkillStore parent, String repo, Path checkout) {
        SkillStore at = parent;
        for (int i = 0; i < 16 && at != null; i++) {
            Holding h = MonoRepos.holding(at, repo);
            if (h != Holding.LINK) return h;
            Path up = CacheResolver.parentHome(at);
            at = up == null ? null : new SkillStore(up);
        }
        return GitOps.isLinkedWorktree(checkout) ? Holding.WORKTREE : Holding.PRIMARY;
    }

    /** Refuses unless {@code dest} is absent or an empty directory: a checkout is never placed over anything. */
    public static void requireAbsentOrEmpty(Path dest, String repo) throws IOException {
        if (!Files.exists(dest, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(dest, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> s = Files.list(dest)) {
                if (s.findAny().isEmpty()) return;
            }
        }
        throw new IOException(dest + " already holds something; a checkout of '" + repo
                + "' is not placed over it");
    }

    /** What {@code home} would be given for {@code repo}, without doing it. */
    public static Optional<Mode> plannedMode(SkillStore parent, SkillStore child, String repo)
            throws IOException {
        Optional<Path> source = MonoRepos.checkout(parent, repo);
        if (source.isEmpty() || MonoRepos.holding(parent, repo) == Holding.PROJECT) return Optional.empty();
        return Optional.of(CacheResolver.forHome(child, MonoRepoParser.load(source.get()).cacheForHome(),
                source.get()).resolve(CacheClass.REPOS).mode());
    }
}
