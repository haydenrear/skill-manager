package dev.skillmanager.cli.installer;

import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * What the uv-tools and npm classes share when their mode is {@code shared}
 * (MRC-9, #472): asking the home's cache description, refusing a tree that
 * cannot be relocated, and taking a materialized copy back out of a home.
 *
 * <p>The store itself ({@link SharedStore}) re-anchors text files and absolute
 * links when it materializes. Two things it leaves alone are checked here, when
 * the entry is built, so that an entry no home could use is never published: a
 * compiled file that spells the directory it was built in, and a text file too
 * large for the store to rewrite.
 */
final class SharedToolTree {

    /** The store rewrites text files up to this size ({@code SharedStore.REANCHOR_FILE_LIMIT}). */
    static final long REANCHOR_FILE_LIMIT = 8L * 1024 * 1024;

    /** A refusal names at most this many files, then counts the rest. */
    static final int REFUSAL_REASONS_SHOWN = 5;

    private SharedToolTree() {}

    /**
     * The tree cannot be shared. The message is the reason; the caller says it
     * and installs privately.
     */
    static final class Refused extends IOException {
        Refused(String message) {
            super(message);
        }
    }

    /**
     * Whether the home's cache description resolves {@code cls} to
     * {@code shared} for {@code unit}. A description that cannot be read
     * decides nothing: the home installs privately and says why.
     */
    static boolean resolvesShared(SkillStore store, CacheDescription.CacheClass cls, String unit,
                                  String what) {
        try {
            return CacheResolver.forHome(store).resolve(cls, unit).mode()
                    == CacheDescription.Mode.SHARED;
        } catch (IOException | RuntimeException unreadable) {
            Log.warn("cli: %s: could not read this home's cache description (%s); "
                    + "installing privately", what, unreadable.getMessage());
            return false;
        }
    }

    /** A slot name the store can use as a file name. */
    static String slotName(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]+", "_");
    }

    static String shortKey(SharedStore.Key key) {
        return key.cacheClass() + "/" + key.fingerprint().substring(0, 12);
    }

    /**
     * Refuse {@code tree}, just built under {@code staging}, when a file in it
     * spells {@code staging} in a way materializing cannot rewrite: a binary
     * file (a native library with the build directory in it), or a text file
     * over the store's rewrite limit.
     *
     * <p>MRC-18 (#500): every such file is found before refusing, and the
     * refusal names them in path order. It used to throw at the first one the
     * directory walk reached, so a tree with two reasons gave one reason on
     * APFS and the other on ext4.
     *
     * @param harmless binary files whose staging path is not read at run time
     *                 (Python bytecode records its source path)
     */
    static void requireRelocatable(Path tree, Path staging, Predicate<Path> harmless)
            throws IOException {
        Set<String> spellings = new LinkedHashSet<>();
        Path absolute = staging.toAbsolutePath().normalize();
        spellings.add(absolute.toString());
        try {
            spellings.add(absolute.toRealPath().toString());
        } catch (IOException unresolvable) {
            // One spelling, then.
        }
        List<byte[]> needles = spellings.stream()
                .map(s -> s.getBytes(StandardCharsets.UTF_8)).toList();
        Map<String, String> reasons = new TreeMap<>();
        Files.walkFileTree(tree, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                if (!attrs.isRegularFile() || harmless.test(file)) return FileVisitResult.CONTINUE;
                byte[] content = Files.readAllBytes(file);
                boolean names = false;
                for (byte[] needle : needles) names |= indexOf(content, needle) >= 0;
                if (!names) return FileVisitResult.CONTINUE;
                String shown = tree.getFileName() + "/"
                        + tree.relativize(file).toString().replace('\\', '/');
                if (isBinary(content)) {
                    reasons.put(shown, shown + " is a compiled file that records the directory "
                            + "it was built in, so a copy of this tree in another home would "
                            + "still name the build directory");
                } else if (attrs.size() > REANCHOR_FILE_LIMIT) {
                    reasons.put(shown, shown + " names the directory it was built in and is "
                            + "larger than the shared store rewrites ("
                            + REANCHOR_FILE_LIMIT / (1024 * 1024) + " MiB)");
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (reasons.isEmpty()) return;
        List<String> said = reasons.values().stream().limit(REFUSAL_REASONS_SHOWN).toList();
        int unsaid = reasons.size() - said.size();
        throw new Refused(String.join("; ", said)
                + (unsaid > 0 ? "; and " + unsaid + " more file(s) like these" : ""));
    }

    /**
     * Take a materialized copy back out of the home: remove what was placed and
     * drop the home's reference to the store entry. The caller installs
     * privately next.
     */
    static void discard(SkillStore store, CacheDescription.CacheClass cls, String slot,
                        List<Path> placed) {
        for (Path path : placed) {
            try {
                deleteTree(path);
            } catch (IOException failed) {
                Log.warn("cli: could not remove %s: %s", path, failed.getMessage());
            }
        }
        release(store, cls, slot);
    }

    /** This home no longer holds the store entry's tree in {@code slot}. Reads the home only. */
    static void release(SkillStore store, CacheDescription.CacheClass cls, String slot) {
        try {
            SharedStore.release(store.root(), cls.wire(), slot);
        } catch (IOException | RuntimeException failed) {
            Log.warn("cli: could not release this home's shared store reference for %s/%s: %s",
                    cls.wire(), slot, failed.getMessage());
        }
    }

    /**
     * Remove from {@code staging} everything that is not {@code keep} or one of
     * its ancestors, so the entry holds its output and nothing the build left
     * beside it.
     */
    static void pruneTo(Path staging, Path keep) throws IOException {
        Path top = staging.toAbsolutePath().normalize();
        for (Path at = keep.toAbsolutePath().normalize(); !at.equals(top); at = at.getParent()) {
            List<Path> siblings;
            try (var entries = Files.list(at.getParent())) {
                siblings = entries.toList();
            }
            for (Path sibling : siblings) {
                if (!sibling.equals(at)) deleteTree(sibling);
            }
        }
    }

    /** {@code path} relative to the home, with forward slashes. */
    static String homeRelative(SkillStore store, Path path) {
        Path home = store.root().toAbsolutePath().normalize();
        return home.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    static void deleteTree(Path top) throws IOException {
        if (!Files.exists(top, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(top) || !Files.isDirectory(top, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(top);
            return;
        }
        List<Path> all = new ArrayList<>();
        try (var walk = Files.walk(top)) {
            walk.forEach(all::add);
        }
        all.sort(Comparator.reverseOrder());
        for (Path p : all) Files.delete(p);
    }

    static boolean isBinary(byte[] content) {
        for (byte b : content) {
            if (b == 0) return true;
        }
        return false;
    }

    static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
