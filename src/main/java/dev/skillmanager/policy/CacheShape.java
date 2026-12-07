package dev.skillmanager.policy;

import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Where a cache class sits in a home, and which of its trees are links.
 *
 * <p>MRC-8 (#471). {@link CacheDescription.CacheClass#paths} names the
 * home-relative paths a class occupies; this type answers the questions asked
 * of those paths on disk: which class a path belongs to, which trees a class
 * has in a home, and which of them are symbolic links to the parent home.
 *
 * <p>A link is <b>declared</b> when the home's {@link CacheShapeRecord} says
 * the class was shaped {@code link} to the home the link names (MRC-11: the
 * model's {@code shaped}, so a link stays declared between a {@code cache set}
 * and the {@code cache apply} that removes it). For a home with no record it
 * is declared when all three hold ({@code CacheInternal}'s
 * {@code NoTreeNamesAnotherHomeUnlessDeclaredLink}):
 *
 * <ol>
 *   <li>the home's description resolves the class to {@link Mode#LINK};</li>
 *   <li>the home has a parent home (the one it was cloned from);</li>
 *   <li>the link names the same home-relative path in that parent.</li>
 * </ol>
 *
 * <p>Any other symbolic link at a class tree is undeclared, and every check
 * that refuses a path into another home still refuses it.
 *
 * <p>Nothing here writes.
 */
public final class CacheShape {

    private CacheShape() {}

    /**
     * Whether a clone carries {@code cls} when its mode is private (or shared,
     * which a clone treats as private). The four toolchain classes are left
     * out and re-provisioned, which is what a clone has always done; the
     * bundled package managers and the unit store travel.
     *
     * <p>A mono-repo checkout is never carried (MRC-10): a git repository is
     * not copied between homes. See {@link CloneShape#PROVISIONED}.
     */
    public static boolean carriedWhenPrivate(CacheClass cls) {
        return cls == CacheClass.PM || cls == CacheClass.UNITS;
    }

    /** What a clone does with a class in {@code mode}. */
    public enum CloneShape {
        /** Copied from the parent home. */
        CARRIED,
        /** Not copied; provisioned in this home later, or never. */
        LEFT_OUT,
        /** A symbolic link to the parent home's tree. */
        LINKED,
        /**
         * {@code repos} only (MRC-10, #473): neither copied nor linked as a
         * tree. Each mono-repo the parent holds is given to the new home by
         * {@code ProvisionHomeCheckout}, by the mode the class resolves to
         * FOR THAT REPOSITORY (its manifest is a layer of the description):
         * shared is a detached git worktree of the primary clone, private a
         * full clone, link a record that reads the parent's checkout, none
         * nothing.
         */
        PROVISIONED
    }

    /** The shape a clone gives {@code cls} when it resolves to {@code mode}. */
    public static CloneShape cloneShape(CacheClass cls, Mode mode) {
        if (cls == CacheClass.REPOS) {
            // The home-level answer. LINK and NONE are reported as what they
            // are; a link is a RECORD per repository, never a symbolic link at
            // repos/, so no write can go through one by accident.
            return switch (mode) {
                case LINK -> CloneShape.LINKED;
                case LAZY, NONE -> CloneShape.LEFT_OUT;
                case PRIVATE, SHARED -> CloneShape.PROVISIONED;
            };
        }
        return switch (mode) {
            case LINK -> CloneShape.LINKED;
            case LAZY, NONE -> CloneShape.LEFT_OUT;
            case PRIVATE, SHARED -> carriedWhenPrivate(cls) ? CloneShape.CARRIED : CloneShape.LEFT_OUT;
        };
    }

    /** The class whose tree {@code rel} (home-relative) is at or under, or null. */
    public static CacheClass classOf(String rel) {
        return treeOf(rel) == null ? null : classOfTree(treeOf(rel));
    }

    /**
     * The class tree {@code rel} is at or under, home-relative: {@code venvs},
     * or {@code cache/skill-script-<unit>-<tool>}. Null when it is in none.
     */
    public static String treeOf(String rel) {
        if (rel == null) return null;
        String normalized = rel.replace(java.io.File.separatorChar, '/');
        while (normalized.startsWith("/")) normalized = normalized.substring(1);
        if (normalized.isEmpty()) return null;
        for (CacheClass cls : CacheClass.values()) {
            for (String pattern : cls.paths()) {
                if (pattern.endsWith("*")) {
                    String prefix = pattern.substring(0, pattern.length() - 1);
                    if (!normalized.startsWith(prefix)) continue;
                    int end = normalized.indexOf('/', prefix.length());
                    String tree = end < 0 ? normalized : normalized.substring(0, end);
                    if (tree.length() > prefix.length()) return tree;
                } else if (normalized.equals(pattern) || normalized.startsWith(pattern + "/")) {
                    return pattern;
                }
            }
        }
        return null;
    }

    private static CacheClass classOfTree(String tree) {
        for (CacheClass cls : CacheClass.values()) {
            for (String pattern : cls.paths()) {
                if (pattern.endsWith("*")
                        ? tree.startsWith(pattern.substring(0, pattern.length() - 1))
                        : tree.equals(pattern)) {
                    return cls;
                }
            }
        }
        return null;
    }

    /**
     * The trees {@code cls} has in {@code home}, home-relative, links
     * included and never followed. A {@code *} pattern lists its directory.
     */
    public static List<String> trees(Path home, CacheClass cls) {
        List<String> out = new ArrayList<>();
        for (String pattern : cls.paths()) {
            if (!pattern.endsWith("*")) {
                if (Files.exists(home.resolve(pattern), LinkOption.NOFOLLOW_LINKS)) out.add(pattern);
                continue;
            }
            int slash = pattern.lastIndexOf('/');
            String dir = slash < 0 ? "" : pattern.substring(0, slash);
            String prefix = pattern.substring(slash + 1, pattern.length() - 1);
            Path parent = dir.isEmpty() ? home : home.resolve(dir);
            // A parent that is itself a link is not listed: what is behind it
            // is another directory's content, not this home's trees.
            if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) continue;
            try (Stream<Path> entries = Files.list(parent)) {
                entries.map(p -> p.getFileName().toString())
                        .filter(name -> name.startsWith(prefix) && name.length() > prefix.length())
                        .sorted()
                        .forEach(name -> out.add(dir.isEmpty() ? name : dir + "/" + name));
            } catch (IOException unreadable) {
                // An unreadable directory holds no tree this type can vouch for.
            }
        }
        return out;
    }

    /**
     * One class tree that is a symbolic link.
     *
     * @param cls        the class
     * @param rel        the tree, home-relative
     * @param path       the link itself
     * @param target     what the link names, absolute
     * @param undeclared why the description does not declare it, or null when it does
     */
    public record Link(CacheClass cls, String rel, Path path, Path target, String undeclared) {
        public boolean declared() { return undeclared == null; }
    }

    /**
     * Every class tree of {@code store} that is a symbolic link, each with
     * whether the description declares it. A home with no such link costs a
     * handful of {@code lstat} calls and reads no description.
     */
    public static List<Link> links(SkillStore store) {
        Path home = store.root().toAbsolutePath().normalize();
        List<Link> found = new ArrayList<>();
        for (CacheClass cls : CacheClass.values()) {
            for (String rel : trees(home, cls)) {
                Path path = home.resolve(rel);
                if (!Files.isSymbolicLink(path)) continue;
                Path target;
                try {
                    target = Files.readSymbolicLink(path);
                } catch (IOException unreadable) {
                    continue;
                }
                if (!target.isAbsolute()) target = path.getParent().resolve(target);
                found.add(new Link(cls, rel, path, target.normalize(), null));
            }
        }
        if (found.isEmpty()) return List.of();
        // MRC-11: the record of what the home was last shaped to answers first.
        // A link placed by `home clone` or `cache apply` stays declared after
        // `cache set` changes the description, until `cache apply` removes it.
        CacheShapeRecord record = CacheShapeRecord.read(store);
        Path recordedParent = null;
        if (!record.isEmpty()) {
            try {
                recordedParent = CacheResolver.parentHome(store);
            } catch (RuntimeException unreadable) {
                // No parent to be a declared link to; the description decides below.
            }
        }
        boolean allRecorded = true;
        for (Link link : found) allRecorded &= recorded(link, record, recordedParent);
        if (allRecorded) return List.copyOf(found);
        CacheResolver resolver = null;
        String unreadable = null;
        try {
            resolver = CacheResolver.forHome(store);
        } catch (IOException | RuntimeException failed) {
            unreadable = "this home's cache description cannot be read (" + failed.getMessage() + ")";
        }
        List<Link> out = new ArrayList<>();
        for (Link link : found) {
            String why = recorded(link, record, recordedParent) ? null
                    : resolver == null ? unreadable : whyUndeclared(link, resolver);
            out.add(new Link(link.cls(), link.rel(), link.path(), link.target(), why));
        }
        return List.copyOf(out);
    }

    /**
     * Whether the home's shape record lists {@code link} among the links
     * placed for its class, and it names that path in {@code parent}.
     */
    private static boolean recorded(Link link, CacheShapeRecord record, Path parent) {
        CacheShapeRecord.Applied applied = record.get(link.cls());
        if (applied == null || applied.mode() != Mode.LINK || parent == null) return false;
        if (!applied.links().contains(link.rel())) return false;
        Path expected = parent.resolve(link.rel()).normalize();
        return link.target().equals(expected) || real(link.target()).equals(real(expected));
    }

    private static String whyUndeclared(Link link, CacheResolver resolver) {
        CacheResolver.Decision decision = resolver.resolve(link.cls());
        if (decision.mode() != Mode.LINK) {
            return "the cache description says " + link.cls().wire() + " = " + decision.mode().wire()
                    + " (" + decision.layer().wire() + "), not link";
        }
        Path parent = resolver.parentHome();
        if (parent == null) return "this home has no parent home to link to";
        Path expected = parent.resolve(link.rel()).normalize();
        if (link.target().equals(expected) || real(link.target()).equals(real(expected))) return null;
        return "it names " + link.target() + ", not the parent home's " + expected;
    }

    /**
     * Whether {@code resolved}, a path with its links already resolved, lies
     * inside the tree a DECLARED link of {@code home} names. Such a path is
     * the parent home's bytes read through a link this home may not write
     * through, and is the one case in which a path of this home may land in
     * another home.
     */
    public static boolean reachedThroughDeclaredLink(Path home, Path resolved) {
        if (home == null || resolved == null) return false;
        for (Link link : links(new SkillStore(home))) {
            if (!link.declared()) continue;
            Path target = real(link.target());
            if (resolved.equals(target) || resolved.startsWith(target)) return true;
        }
        return false;
    }

    /**
     * The link of {@code store} that {@code path} is at or under, read from
     * the path's spelling inside the home; null when it is under none. Declared
     * or not: a write that would pass through either lands in another
     * directory.
     */
    public static Link linkHolding(SkillStore store, Path path) {
        Path home = store.root().toAbsolutePath().normalize();
        Path abs = path.toAbsolutePath().normalize();
        if (!abs.startsWith(home) || abs.equals(home)) return null;
        String tree = treeOf(home.relativize(abs).toString());
        if (tree == null || !Files.isSymbolicLink(home.resolve(tree))) return null;
        for (Link link : links(store)) {
            if (link.rel().equals(tree)) return link;
        }
        return null;
    }

    private static Path real(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }
}
