package dev.skillmanager.source;

import dev.skillmanager.model.UnitKind;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/**
 * The one question: <b>which git repository does this installed unit belong
 * to, where is that repository on disk, and where inside it is the unit?</b>
 * (MRC-6, #469.)
 *
 * <h2>Why anything needs to ask</h2>
 *
 * <p>Until MRC-6 every git-tracked unit WAS its repository: {@code
 * skills/<name>} carried the {@code .git}, and some thirty-five call sites ask
 * {@link GitOps#isGitRepo} of the unit directory and then run git there. A unit
 * installed from a subdirectory of a repository breaks that identity. Its unit
 * directory is a plain copy of the subdirectory, with no {@code .git}, exactly
 * as the store, the agent projections, home clone and child-home
 * materialization have always expected a unit directory to be; the repository
 * it came from is kept beside the store as a checkout of its own. A call site
 * that means "the unit's repository" asks here instead of asking the unit
 * directory.
 *
 * <h2>The API</h2>
 *
 * <pre>
 *   Optional&lt;Location&gt; loc = UnitRepo.of(store, record);
 *   loc.root()      // repository root on disk (may not exist yet: see ensure)
 *   loc.identity()  // repository identity, {@link #identity} of the origin
 *   loc.subpath()   // '/'-separated path of the unit in it; "" at the root
 * </pre>
 *
 * <p>Empty for a record that is not git-tracked. For a record written before
 * MRC-6, and for any unit that is its repository's root, {@code root} is the
 * unit directory and {@code subpath} is {@code ""}: the old shape, read
 * unchanged.
 *
 * <h2>The subpath checkout is a cache, and the unit directory is the truth</h2>
 *
 * <p>The checkout lives at {@code cache/unit-repos/<kind dir>/<name>}, one per
 * unit (a checkout shared by several units is MRC-10's). It never holds
 * content the unit directory lacks: every git operation on it is bracketed by
 * {@link #mirrorIn} (unit directory to checkout, so local edits are what git
 * sees as the working tree) and {@link #mirrorOut} (checkout back to the unit
 * directory). So a home whose {@code cache/} was not copied, or was pruned,
 * loses nothing: {@link #ensure} clones it again at the recorded commit.
 */
public final class UnitRepo {

    private UnitRepo() {}

    /**
     * @param root     repository root on disk. For a subpath install this is
     *                 the checkout under {@code cache/unit-repos}, which
     *                 {@link #ensure} creates when it is missing.
     * @param identity which repository: {@link #identity} of its origin
     * @param subpath  the unit's directory inside the repository,
     *                 {@code '/'}-separated; {@code ""} when the unit is the
     *                 repository root
     */
    public record Location(Path root, String identity, String subpath) {

        /** True when the unit lives below the repository root. */
        public boolean below() { return !subpath.isEmpty(); }

        /** The unit's directory inside {@link #root}. */
        public Path unitDir() { return below() ? root.resolve(subpath) : root; }
    }

    /**
     * The repository {@code record} belongs to, or empty when it is not
     * git-tracked. Reads the record only: nothing is cloned or checked.
     */
    public static Optional<Location> of(SkillStore store, InstalledUnit record) {
        if (store == null || record == null || record.name() == null) return Optional.empty();
        if (record.kind() != InstalledUnit.Kind.GIT) return Optional.empty();
        // A mono-repo MEMBER (MRC-10): its repository is the mono-repo's ONE
        // checkout, shared with every other member, and its unit directory IS
        // its path inside that checkout. There is no per-unit checkout and
        // nothing to mirror. Empty when this home has no checkout to read.
        String repo = dev.skillmanager.store.UnitLocator.repoOf(record.name());
        if (repo != null) {
            return dev.skillmanager.store.MonoRepos.checkout(store, repo)
                    .map(root -> new Location(root, record.repositoryIdentity(),
                            record.subpath() == null ? "" : record.subpath()));
        }
        // The mono-repo itself: its checkout, at the root.
        if (record.unitKind() == UnitKind.REPO) {
            return dev.skillmanager.store.MonoRepos.checkout(store, record.name())
                    .map(root -> new Location(root, record.repositoryIdentity(), ""));
        }
        if (record.isSubpathInstall()) {
            return Optional.of(new Location(checkoutDir(store, record.name(), record.unitKind()),
                    record.repositoryIdentity(), record.subpath()));
        }
        return Optional.of(new Location(store.unitDir(record.name(), record.unitKind()),
                record.repositoryIdentity(), ""));
    }

    /**
     * The directory git commands about {@code name} run in: the subpath
     * checkout when its record says it lives below a repository root, the unit
     * directory otherwise (including when there is no record at all).
     */
    public static Path gitRoot(SkillStore store, String name, UnitKind kind) {
        Optional<InstalledUnit> record = new UnitStore(store).read(name);
        if (record.isPresent() && (dev.skillmanager.store.UnitLocator.isMemberName(name)
                || record.get().unitKind() == UnitKind.REPO)) {
            Optional<Location> shared = of(store, record.get());
            if (shared.isPresent()) return shared.get().root();
        }
        if (record.isPresent() && record.get().isSubpathInstall()) {
            return checkoutDir(store, name, record.get().unitKind());
        }
        return store.unitDir(name, kind);
    }

    /**
     * A repository's identity: its origin with the spelling noise removed, so
     * {@code git+https://host/x.git}, {@code https://host/x/} and
     * {@code https://host/x} are one repository. Null for a blank origin.
     */
    public static String identity(String origin) {
        if (origin == null || origin.isBlank()) return null;
        String out = origin.trim();
        if (out.startsWith("git+")) out = out.substring("git+".length());
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        if (out.endsWith(".git")) out = out.substring(0, out.length() - ".git".length());
        return out;
    }

    /** Where the checkout of a subpath-installed unit's repository is kept. */
    public static Path checkoutDir(SkillStore store, String name, UnitKind kind) {
        UnitKind k = kind == null ? UnitKind.SKILL : kind;
        String kindDir = store.unitDir(name, k).getParent().getFileName().toString();
        return store.cacheDir().resolve("unit-repos").resolve(kindDir).resolve(name);
    }

    /**
     * Keep {@code stagedRepo}, the clone an install just read the unit out of,
     * as the unit's checkout. Replaces any earlier one.
     */
    public static Path adopt(SkillStore store, String name, UnitKind kind, Path stagedRepo)
            throws IOException {
        Path dest = checkoutDir(store, name, kind);
        Fs.deleteRecursive(dest);
        Fs.ensureDir(dest.getParent());
        Fs.copyRecursive(stagedRepo, dest);
        // A copy keeps every mtime and gets new inodes, so the next status
        // would re-hash the tree; never fatal.
        GitOps.refreshIndex(dest);
        return dest;
    }

    /** Drop the checkout of a unit that was removed, or reinstalled from a repository root. */
    public static void discard(SkillStore store, String name, UnitKind kind) throws IOException {
        Fs.deleteRecursive(checkoutDir(store, name, kind));
    }

    /**
     * The checkout of a subpath-installed unit, cloned again from the recorded
     * origin at the recorded commit when it is not on disk.
     *
     * @throws IOException when the record names no origin, or the clone fails
     */
    public static Path ensure(SkillStore store, InstalledUnit record) throws IOException {
        if (record == null || !record.isSubpathInstall()) {
            throw new IOException("not a unit installed from a repository subdirectory");
        }
        if (dev.skillmanager.store.UnitLocator.isMemberName(record.name())) {
            // A member's checkout is its mono-repo's. It is provisioned with
            // the repository (install, home clone), never per unit.
            return of(store, record).map(Location::root).orElseThrow(() -> new IOException(
                    record.name() + ": this home holds no checkout of its mono-repo"));
        }
        Path dest = checkoutDir(store, record.name(), record.unitKind());
        if (GitOps.isGitRepo(dest)) return dest;
        String origin = record.origin();
        if (origin == null || origin.isBlank()) {
            throw new IOException(record.name() + ": no origin recorded to clone its repository from");
        }
        Fs.deleteRecursive(dest);
        Fs.ensureDir(dest.getParent());
        String ref = record.gitRef() == null || record.gitRef().isBlank() ? null : record.gitRef();
        if (!GitOps.clone(dest, origin, ref) && !(ref != null && GitOps.clone(dest, origin, null))) {
            Fs.deleteRecursive(dest);
            throw new IOException(record.name() + ": could not clone its repository from " + origin);
        }
        GitOps.setOrigin(dest, origin);
        String hash = record.gitHash();
        if (hash != null && !hash.isBlank() && !hash.equals(GitOps.headHash(dest))) {
            // Best effort: a commit the remote no longer serves leaves the
            // checkout at the tip, and the mirror then shows the difference
            // as local edits, which is the conservative reading.
            GitOps.resetHard(dest, hash);
        }
        return dest;
    }

    /**
     * Make the checkout's copy of the unit exactly the unit directory, so git
     * sees whatever was edited there as working-tree changes.
     */
    public static void mirrorIn(Path unitDir, Location loc) throws IOException {
        mirror(unitDir, loc.unitDir());
    }

    /**
     * Make the unit directory exactly the checkout's copy of the unit.
     *
     * @return false, changing nothing, when the repository no longer holds a
     *     directory at the recorded subpath
     */
    public static boolean mirrorOut(Location loc, Path unitDir) throws IOException {
        if (!Files.isDirectory(loc.unitDir(), LinkOption.NOFOLLOW_LINKS)) return false;
        mirror(loc.unitDir(), unitDir);
        return true;
    }

    /** {@code dst} becomes {@code src}: files only in {@code dst} go, the rest is copied. */
    private static void mirror(Path src, Path dst) throws IOException {
        if (!Files.isDirectory(src)) throw new IOException("not a directory: " + src);
        // A mono-repo member's unit directory IS its directory in the
        // checkout (MRC-10): one tree, nothing to bring into step.
        if (Files.isDirectory(dst) && Files.isSameFile(src, dst)) return;
        Fs.ensureDir(dst);
        Files.walkFileTree(dst, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) throws IOException {
                if (d.equals(dst)) return FileVisitResult.CONTINUE;
                if (isGitMetadata(dst, d)) return FileVisitResult.SKIP_SUBTREE;
                Path twin = src.resolve(dst.relativize(d));
                if (!Files.isDirectory(twin, LinkOption.NOFOLLOW_LINKS)) {
                    Fs.deleteRecursive(d);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) throws IOException {
                if (isGitMetadata(dst, f)) return FileVisitResult.CONTINUE;
                Path twin = src.resolve(dst.relativize(f));
                // A link is always dropped and recreated by the copy; a file
                // survives only where the source holds a file too.
                boolean keeps = !Files.isSymbolicLink(f)
                        && Files.isRegularFile(twin, LinkOption.NOFOLLOW_LINKS);
                if (!keeps) Files.delete(f);
                return FileVisitResult.CONTINUE;
            }
        });
        Fs.copyRecursive(src, dst);
    }

    /** A {@code .git} entry at the mirrored root: never copied over, never deleted. */
    private static boolean isGitMetadata(Path root, Path p) {
        Path rel = root.relativize(p);
        return rel.getNameCount() > 0 && rel.getName(0).toString().equals(".git");
    }
}
