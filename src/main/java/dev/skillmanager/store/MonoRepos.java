package dev.skillmanager.store;

import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.model.MonoRepoManifest.Member;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitRepo;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.shared.util.Fs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The mono-repos a home has installed: where each one's ONE checkout is, and
 * the records that say so (MRC-10, #473; {@code MonoRepoSyncInternal}'s
 * {@code TheCheckoutLivesWhereTheLayoutSays}).
 *
 * <h2>What a home holds for a mono-repo</h2>
 *
 * <pre>
 *   installed/&lt;repo&gt;.json           the repository's own record (unitKind REPO)
 *   installed/&lt;repo&gt;/&lt;unit&gt;.json    one record per member: repository + path
 *   repos/&lt;repo&gt;/                   the checkout, when this home holds one
 * </pre>
 *
 * <p>Members are NOT copied or linked into {@code skills/} or
 * {@code plugins/}. A member's directory is its path inside the checkout, and
 * {@link UnitLocator} is how it is found.
 *
 * <h2>Where the checkout is ({@link Holding})</h2>
 *
 * <ul>
 *   <li>{@code PROJECT} — case 1, the project IS the mono-repo: the checkout
 *       is the directory holding the home, and no home holds a copy.</li>
 *   <li>{@code PRIMARY} — case 2, the root home: the one primary clone at
 *       {@code repos/<repo>}.</li>
 *   <li>{@code WORKTREE} — case 2, mode {@code shared}: a git worktree of the
 *       primary clone at {@code repos/<repo>}.</li>
 *   <li>{@code CLONE} — case 2, mode {@code private}: a full clone.</li>
 *   <li>{@code LINK} — case 2, mode {@code link}: nothing here; the nearest
 *       ancestor's checkout is read.</li>
 *   <li>{@code NONE} — not installed in this home.</li>
 * </ul>
 */
public final class MonoRepos {

    /** The directory of a home that holds mono-repo checkouts: the {@code repos} cache class. */
    public static final String DIR = "repos";

    /** {@link InstalledUnit#checkout()}: the project holding the home is the checkout. */
    public static final String PLACE_PROJECT = "project";

    /** {@link InstalledUnit#checkout()}: no checkout here; an ancestor's is read. */
    public static final String PLACE_LINK = "link";

    /**
     * {@link InstalledUnit#checkout()}: the home held a link and released it,
     * keeping its records. It holds nothing ({@link Holding#NONE}) and reads
     * nothing; {@code repo release} drops the records. MRC-21 (#504), R2: a
     * clone that failed its verification lets go of its links this way.
     */
    public static final String PLACE_RELEASED = "released";

    private static final int MAX_ANCESTORS = 16;

    private MonoRepos() {}

    /** What a home holds for one mono-repo. The model's {@code Kinds}. */
    public enum Holding {
        NONE, PRIMARY, WORKTREE, LINK, CLONE, PROJECT;

        public String wire() { return name().toLowerCase(java.util.Locale.ROOT); }

        /** This home has a working tree of its own to read. */
        public boolean hasCheckout() { return this != NONE && this != LINK; }

        /** A checkout of the primary clone's object store. */
        public boolean sharesStore() { return this == PRIMARY || this == WORKTREE || this == PROJECT; }
    }

    /** {@code <home>/repos/<repo>}: where a home's own checkout goes. */
    public static Path homeCheckout(SkillStore store, String repo) {
        return store.root().resolve(DIR).resolve(repo);
    }

    /** {@code <repo>/<unit>}. */
    public static String qualified(String repo, String unit) {
        return repo + "/" + unit;
    }

    /** The repository's own record, or empty when {@code repo} is not an installed mono-repo. */
    public static Optional<InstalledUnit> record(SkillStore store, String repo) {
        if (!MonoRepoParser.validName(repo)) return Optional.empty();
        return new UnitStore(store).read(repo).filter(r -> r.unitKind() == UnitKind.REPO);
    }

    /** True iff {@code repo} is an installed mono-repo of this home. */
    public static boolean isInstalled(SkillStore store, String repo) {
        return record(store, repo).isPresent();
    }

    /** The installed mono-repos, by name. */
    public static List<String> names(SkillStore store) {
        Path installed = store.installedDir();
        if (!Files.isDirectory(installed)) return List.of();
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(installed)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue;
                String name = p.getFileName().toString();
                if (isInstalled(store, name)) out.add(name);
            }
        } catch (IOException unreadable) {
            return List.of();
        }
        out.sort(String::compareToIgnoreCase);
        return out;
    }

    /** Whether {@code repo}'s record in this home says it is read through a link, whatever is on disk. */
    public static boolean recordSaysLink(SkillStore store, String repo) {
        return record(store, repo).map(r -> PLACE_LINK.equals(r.checkout())).orElse(false);
    }

    /** What this home holds for {@code repo}. */
    public static Holding holding(SkillStore store, String repo) {
        Optional<InstalledUnit> record = record(store, repo);
        if (record.isEmpty()) return Holding.NONE;
        String place = record.get().checkout();
        if (PLACE_PROJECT.equals(place)) return Holding.PROJECT;
        if (PLACE_LINK.equals(place)) return Holding.LINK;
        if (PLACE_RELEASED.equals(place)) return Holding.NONE;
        Path dir = homeCheckout(store, repo);
        if (!Files.isDirectory(dir)) return Holding.NONE;
        if (Files.isRegularFile(dir.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return Holding.WORKTREE;
        return ancestorHolding(store, repo).isPresent() ? Holding.CLONE : Holding.PRIMARY;
    }

    /**
     * The directory {@code repo} is checked out in for this home, or empty
     * when there is none to read. For a link this is an ancestor's checkout,
     * and the caller may not write it.
     */
    public static Optional<Path> checkout(SkillStore store, String repo) {
        return checkout(store, repo, 0);
    }

    private static Optional<Path> checkout(SkillStore store, String repo, int depth) {
        Optional<InstalledUnit> record = record(store, repo);
        if (record.isEmpty() || depth > MAX_ANCESTORS) return Optional.empty();
        String place = record.get().checkout();
        if (PLACE_PROJECT.equals(place)) {
            Path project = store.root().toAbsolutePath().normalize().getParent();
            return project != null && Files.isDirectory(project) ? Optional.of(project) : Optional.empty();
        }
        if (PLACE_RELEASED.equals(place)) return Optional.empty();
        if (PLACE_LINK.equals(place)) {
            Path parent = CacheResolver.parentHome(store);
            if (parent == null) return Optional.empty();
            return checkout(new SkillStore(parent), repo, depth + 1);
        }
        Path dir = homeCheckout(store, repo);
        return Files.isDirectory(dir) ? Optional.of(dir) : Optional.empty();
    }

    /**
     * The nearest ancestor home that holds {@code repo}, walking the homes
     * this one was cloned from. Empty for a home with no parent.
     */
    public static Optional<SkillStore> ancestorHolding(SkillStore store, String repo) {
        SkillStore at = store;
        for (int i = 0; i < MAX_ANCESTORS; i++) {
            Path parent = CacheResolver.parentHome(at);
            if (parent == null) return Optional.empty();
            at = new SkillStore(parent);
            if (holding(at, repo) != Holding.NONE) return Optional.of(at);
        }
        return Optional.empty();
    }

    /** The topmost home of the chain {@code store} was cloned down: itself when it has no parent. */
    public static SkillStore rootOf(SkillStore store) {
        SkillStore at = store;
        for (int i = 0; i < MAX_ANCESTORS; i++) {
            Path parent = CacheResolver.parentHome(at);
            if (parent == null) return at;
            at = new SkillStore(parent);
        }
        return at;
    }

    /** The manifest of {@code repo} as its checkout has it now. */
    public static Optional<MonoRepoManifest> manifest(SkillStore store, String repo) throws IOException {
        Optional<Path> dir = checkout(store, repo);
        if (dir.isEmpty() || !MonoRepoParser.looksLikeMonoRepo(dir.get())) return Optional.empty();
        return Optional.of(MonoRepoParser.load(dir.get()));
    }

    /** The member records of {@code repo}, in name order. */
    public static List<InstalledUnit> memberRecords(SkillStore store, String repo) {
        Path dir = store.installedDir().resolve(repo);
        if (!MonoRepoParser.validName(repo) || !Files.isDirectory(dir)) return List.of();
        UnitStore units = new UnitStore(store);
        List<InstalledUnit> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String file = p.getFileName().toString();
                if (!file.endsWith(".json") || file.endsWith(".projections.json")) continue;
                String unit = file.substring(0, file.length() - ".json".length());
                units.read(qualified(repo, unit)).ifPresent(out::add);
            }
        } catch (IOException unreadable) {
            return List.of();
        }
        out.sort(Comparator.comparing(InstalledUnit::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    /**
     * State the records of {@code repo} from its checkout, in one step: the
     * repository's own record, one record per member the manifest lists at the
     * checked-out commit, and NO record for anything else. A member that is
     * no longer listed loses its record here.
     *
     * <p>Every member record carries the repository's commit and version:
     * members do not pin or version apart from the repository
     * ({@code NoMemberIsApartFromItsRepository}).
     *
     * @param place  {@link InstalledUnit#checkout()} for the repository's record
     * @param origin where the repository came from; may be null for a project
     *               with no remote
     * @return the members recorded
     */
    public static List<Member> restate(SkillStore store, MonoRepoManifest manifest, Path checkout,
                                       String place, String origin,
                                       InstalledUnit.InstallSource installSource) throws IOException {
        List<Member> members = MonoRepoParser.members(manifest, checkout);
        UnitStore units = new UnitStore(store);
        String repo = manifest.name();
        String hash = GitOps.headHash(checkout);
        String ref = GitOps.detectInstallRef(checkout);
        String identity = UnitRepo.identity(origin);

        Optional<InstalledUnit> earlier = units.read(repo);
        // Restating is not reinstalling: when the repository was installed is
        // kept, since it decides which of several same-named units keeps a
        // flat name (UnitLocator.flatNameHolder).
        String now = earlier.map(InstalledUnit::installedAt).filter(at -> at != null && !at.isBlank())
                .orElse(UnitStore.nowIso());
        units.write(new InstalledUnit(repo, manifest.version(), InstalledUnit.Kind.GIT, installSource,
                origin, hash, ref, now, earlier.map(InstalledUnit::errors).orElse(null),
                UnitKind.REPO, identity, null, place));

        Path memberDir = store.installedDir().resolve(repo);
        Fs.ensureDir(memberDir);
        Set<String> listed = new LinkedHashSet<>();
        for (Member m : members) {
            String name = qualified(repo, m.name());
            listed.add(m.name());
            Optional<InstalledUnit> before = units.read(name);
            units.write(new InstalledUnit(name, manifest.version(), InstalledUnit.Kind.GIT,
                    installSource, origin, hash, ref, now,
                    before.map(InstalledUnit::errors).orElse(null),
                    m.kind(), identity, m.path()));
        }
        for (InstalledUnit stale : memberRecords(store, repo)) {
            String unit = UnitLocator.leaf(stale.name());
            if (!listed.contains(unit)) units.delete(stale.name());
        }
        // Whatever is derived from this checkout is rewritten in the step
        // that restated it (DerivedDataIsNeverStale; MRC-14 fills this in).
        MonoRepoDerivedData.afterCheckoutMove(store, repo, checkout);
        return members;
    }

    /**
     * What one {@link #restateFromCheckout} changed.
     *
     * @param before  the commit the records named before
     * @param after   the commit the checkout is at, which they name now
     * @param added   members listed now that had no record, qualified
     * @param removed members that had a record and are no longer listed, qualified
     * @param changed members listed before and now whose content, kind or
     *                path differs between the two commits, qualified
     * @param members every member recorded now, qualified
     */
    public record Reconciled(String repo, String before, String after, List<String> added,
                             List<String> removed, List<String> changed, List<String> members) {
        public Reconciled {
            added = List.copyOf(added);
            removed = List.copyOf(removed);
            changed = List.copyOf(changed);
            members = List.copyOf(members);
        }

        public boolean moved() { return before == null ? after != null : !before.equals(after); }

        /** Members whose installers and projection have work to do: new ones and changed ones. */
        public List<String> touched() {
            List<String> out = new ArrayList<>(added);
            out.addAll(changed);
            return out;
        }
    }

    /**
     * {@code sync <repo>}'s record half (MRC-12, #475; {@code MonoRepoInternal}
     * {@code SyncMonoRepo}): re-read the member list from the checkout as it
     * is NOW and restate every record from it in one step, saying which
     * members were added, removed and changed since the commit the records
     * named. The checkout itself is not moved here; whoever moved it calls
     * this in the same step.
     *
     * <p>The manifest is read before any record is written, so a checkout
     * whose manifest cannot be read (a listed directory holding no unit)
     * throws with every record as it was.
     *
     * @throws IOException when this home records no such repository, has no
     *     checkout to read, or the manifest there is refused
     */
    public static Reconciled restateFromCheckout(SkillStore store, String repo) throws IOException {
        return restateFromCheckout(store, repo, null);
    }

    /**
     * {@link #restateFromCheckout(SkillStore, String)} for a caller that knows
     * which commit the member records described before it moved the checkout
     * (the repository's own record may already have been advanced by the move).
     *
     * @param since the commit the records were stated from, or null to read
     *              it from the repository's record
     */
    public static Reconciled restateFromCheckout(SkillStore store, String repo, String since)
            throws IOException {
        Reconciled plan = planReconcile(store, repo, since);
        InstalledUnit record = record(store, repo).orElseThrow();
        Path checkout = checkout(store, repo).orElseThrow();
        restate(store, MonoRepoParser.load(checkout), checkout, record.checkout(), record.origin(),
                record.installSource());
        return plan;
    }

    /**
     * What {@link #restateFromCheckout} would change, writing nothing: the
     * member list read from the checkout as it is now, against the records.
     * For a caller that has work to do for a member that is leaving while its
     * record is still there to read.
     */
    public static Reconciled planReconcile(SkillStore store, String repo, String since)
            throws IOException {
        InstalledUnit record = record(store, repo).orElseThrow(() -> new IOException(
                "'" + repo + "' is not an installed mono-repo of " + store.root()));
        Path checkout = checkout(store, repo).orElseThrow(() -> new IOException(
                store.root() + " has no checkout of mono-repo '" + repo + "' to read"));
        MonoRepoManifest manifest = MonoRepoParser.load(checkout);
        if (!repo.equals(manifest.name())) {
            throw new IOException(checkout + " is mono-repo '" + manifest.name() + "' now, not '" + repo
                    + "': a repository does not change its name under an installed checkout");
        }
        List<Member> listed = MonoRepoParser.members(manifest, checkout);
        String before = since != null && !since.isBlank() ? since : record.gitHash();
        String after = GitOps.headHash(checkout);
        java.util.Map<String, InstalledUnit> earlier = new java.util.LinkedHashMap<>();
        for (InstalledUnit m : memberRecords(store, repo)) earlier.put(UnitLocator.leaf(m.name()), m);

        List<String> added = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        List<String> all = new ArrayList<>();
        Set<String> now = new LinkedHashSet<>();
        for (Member m : listed) {
            String name = qualified(repo, m.name());
            all.add(name);
            now.add(m.name());
            InstalledUnit was = earlier.get(m.name());
            if (was == null) {
                added.add(name);
            } else if (was.unitKind() != m.kind() || !m.path().equals(was.subpath())
                    || contentDiffers(checkout, before, was.subpath(), after, m.path())) {
                changed.add(name);
            }
        }
        List<String> removed = new ArrayList<>();
        for (String unit : earlier.keySet()) if (!now.contains(unit)) removed.add(qualified(repo, unit));
        return new Reconciled(repo, before, after, added, removed, changed, all);
    }

    /** Whether a member's tree differs between two commits. Unknown reads as differs. */
    private static boolean contentDiffers(Path checkout, String before, String pathBefore,
                                          String after, String pathAfter) {
        if (before == null || after == null) return true;
        if (before.equals(after) && java.util.Objects.equals(pathBefore, pathAfter)) return false;
        String a = GitOps.objectAt(checkout, before, pathBefore);
        String b = GitOps.objectAt(checkout, after, pathAfter);
        return a == null || !a.equals(b);
    }

    /**
     * The branch a home's checkout of a mono-repo goes onto when something is
     * edited in it: named for the home ({@code definitions.worktrees}; {@code
     * MonoRepoSyncInternal}'s {@code branch[h]}). Until then a git worktree
     * is detached at the recorded commit.
     *
     * <p>{@code home/<directory holding the home>-<8 hex of the home's path>}:
     * readable in {@code git branch}, and two homes whose projects share a
     * directory name still get two branches in the one object store.
     */
    public static String homeBranch(SkillStore store) {
        Path root = store.root().toAbsolutePath().normalize();
        Path holder = root.getParent();
        String label = holder == null || holder.getFileName() == null
                ? "root" : holder.getFileName().toString();
        String slug = label.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-+)|(-+$)", "");
        if (slug.isBlank()) slug = "home";
        String hex = Integer.toHexString(root.toString().hashCode());
        hex = "00000000".substring(Math.min(8, hex.length())) + hex;
        return "home/" + slug + "-" + hex;
    }

    /**
     * The nearest ANCESTOR home that holds a checkout of {@code repo} of its
     * own: where a child home's branch is merged ({@code MergeTarget}). A
     * link home has no checkout and is passed over; so is a home that holds
     * nothing. Empty for a home with no such ancestor.
     */
    public static Optional<SkillStore> mergeTarget(SkillStore store, String repo) {
        SkillStore at = store;
        for (int i = 0; i < MAX_ANCESTORS; i++) {
            Path parent = CacheResolver.parentHome(at);
            if (parent == null) return Optional.empty();
            at = new SkillStore(parent);
            if (holding(at, repo).hasCheckout() && checkout(at, repo).isPresent()) return Optional.of(at);
        }
        return Optional.empty();
    }

    /** True iff {@code ancestor} is {@code store} or a home {@code store} was cloned down from. */
    public static boolean isAncestorHome(SkillStore ancestor, SkillStore store) {
        SkillStore at = store;
        for (int i = 0; i <= MAX_ANCESTORS && at != null; i++) {
            if (sameDir(at.root(), ancestor.root())) return true;
            Path parent = CacheResolver.parentHome(at);
            at = parent == null ? null : new SkillStore(parent);
        }
        return false;
    }

    private static boolean sameDir(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    /**
     * Why {@code verb} (sync, upgrade, uninstall, remove) cannot be carried out
     * on {@code name} alone, or empty when {@code name} is an ordinary unit.
     *
     * <p>The repository is the unit of sync and of removal: a member does not
     * move, pin or leave apart from it ({@code NoMemberIsApartFromItsRepository}).
     * Refused for a member however it was named: qualified, or by a bare name
     * that resolves to it. A bare name several installed units have is refused
     * as ambiguous, listing them. A mono-repo's own name is not refused: it
     * is the unit these verbs act on (MRC-12), except {@code upgrade}, which
     * names the sync that moves it.
     */
    public static Optional<String> apartRefusal(SkillStore store, String name, String verb) {
        if (name == null || name.isBlank()) return Optional.empty();
        if (isInstalled(store, name)) {
            // The repository itself is the unit: sync, uninstall and remove
            // act on it whole (MRC-12). Only `upgrade` has no repository form.
            if (!"upgrade".equals(verb)) return Optional.empty();
            return Optional.of("'" + name + "' is a mono-repo, and `upgrade` moves one unit to a "
                    + "newer version. A mono-repo moves whole: `skill-manager sync " + name
                    + " --git-latest`.");
        }
        UnitLocator.Result located = new UnitLocator(store).locate(name);
        if (located instanceof UnitLocator.Ambiguous ambiguous) return Optional.of(ambiguous.message());
        Optional<UnitLocator.Found> found = located.found();
        if (found.isEmpty() || found.get().repo() == null) return Optional.empty();
        String repo = found.get().repo();
        return Optional.of("'" + found.get().name() + "' is a member of mono-repo '" + repo
                + "' and cannot " + verb + " apart from it: the repository is the unit, and its "
                + "members share its one checkout and commit. Use `skill-manager "
                + ("upgrade".equals(verb) ? "sync" : verb) + " " + repo
                + "`, or see `skill-manager repo show " + repo + "`.");
    }

    /**
     * Why {@code operation} may not write {@code repo}'s checkout through
     * this home, or empty when it may.
     *
     * <p>A home that holds a mono-repo as a LINK reads its parent's checkout
     * and never writes it ({@code CacheInternal}: a home does not write
     * through a link). The refusal names the command that gives this home a
     * checkout of its own, as {@link dev.skillmanager.policy.CacheGuard} does
     * for a linked class tree. Every writer of a checkout asks this first.
     */
    public static Optional<String> writeRefusal(SkillStore store, String repo, String operation) {
        Holding holds = holding(store, repo);
        if (holds == Holding.NONE) {
            return Optional.of(operation + " refused: " + store.root() + " holds no checkout of mono-repo '"
                    + repo + "'");
        }
        if (holds != Holding.LINK) return Optional.empty();
        return Optional.of(operation + " refused: " + store.root() + " holds mono-repo '" + repo
                + "' as a link to its parent home's checkout ("
                + checkout(store, repo).map(Path::toString).orElse("unreadable") + "), and a home does "
                + "not write through a link. To give this home its own checkout: "
                + dev.skillmanager.policy.CacheGuard.setCommand(store,
                        dev.skillmanager.policy.CacheDescription.CacheClass.REPOS,
                        dev.skillmanager.policy.CacheDescription.Mode.SHARED)
                // MRC-21 (#504), MAN-5: `cache set` writes the description and
                // moves nothing; the apply is what places the checkout.
                + ", then " + dev.skillmanager.policy.CacheGuard.applyCommand(store));
    }

    /**
     * The git directory a declared worktree file names, or empty when
     * {@code rel} is not one.
     *
     * <p>{@code rel} is declared when it is {@code repos/<name>/.git}, a
     * regular file; this home's record says it holds {@code <name>} as a git
     * worktree; and the file's {@code gitdir:} line names a worktree entry of
     * an ANCESTOR home's clone of the same repository. That is the one path a
     * {@code repos = shared} home keeps into its parent, and the caller
     * reports it rather than refusing it.
     */
    public static Optional<Path> declaredWorktreeGitDir(SkillStore store, String rel) {
        if (rel == null) return Optional.empty();
        String[] parts = rel.replace(java.io.File.separatorChar, '/').split("/");
        if (parts.length != 3 || !DIR.equals(parts[0]) || !".git".equals(parts[2])) return Optional.empty();
        String repo = parts[1];
        if (!MonoRepoParser.validName(repo) || holding(store, repo) != Holding.WORKTREE) return Optional.empty();
        Path file = homeCheckout(store, repo).resolve(".git");
        Path gitDir;
        try {
            String text = Files.readString(file).strip();
            if (!text.startsWith("gitdir:") || text.contains("\n")) return Optional.empty();
            gitDir = Path.of(text.substring("gitdir:".length()).strip()).toAbsolutePath().normalize();
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
        SkillStore at = store;
        for (int i = 0; i < MAX_ANCESTORS; i++) {
            Path parent = CacheResolver.parentHome(at);
            if (parent == null) return Optional.empty();
            at = new SkillStore(parent);
            Path worktrees = homeCheckout(at, repo).resolve(".git").resolve("worktrees")
                    .toAbsolutePath().normalize();
            if (gitDir.startsWith(worktrees) && !gitDir.equals(worktrees)) return Optional.of(gitDir);
            try {
                if (gitDir.startsWith(worktrees.toRealPath())) return Optional.of(gitDir);
            } catch (IOException noSuchClone) {
                // this ancestor holds no clone of it; keep walking
            }
        }
        return Optional.empty();
    }

    /**
     * Mark {@code repo}'s record in this home released ({@link #PLACE_RELEASED}):
     * the home holds and reads nothing of it from now on. Only the repository's
     * own record is rewritten; its member records, {@code installed/<repo>/} and
     * its derived data are kept for {@code repo release} to drop.
     *
     * @return false when this home has no record of {@code repo}
     */
    public static boolean markReleased(SkillStore store, String repo) throws IOException {
        Optional<InstalledUnit> record = record(store, repo);
        if (record.isEmpty()) return false;
        InstalledUnit r = record.get();
        new UnitStore(store).write(new InstalledUnit(r.name(), r.version(), r.kind(), r.installSource(),
                r.origin(), r.gitHash(), r.gitRef(), r.installedAt(), r.errors(), r.unitKind(),
                r.repository(), r.subpath(), PLACE_RELEASED));
        return true;
    }

    /** Drop every record of {@code repo} from this home. The checkout is not touched. */
    public static void forget(SkillStore store, String repo) throws IOException {
        UnitStore units = new UnitStore(store);
        for (InstalledUnit member : memberRecords(store, repo)) units.delete(member.name());
        Path memberDir = store.installedDir().resolve(repo);
        if (Files.isDirectory(memberDir)) Fs.deleteRecursive(memberDir);
        units.delete(repo);
        MonoRepoDerivedData.afterRemoval(store, repo);
    }
}
