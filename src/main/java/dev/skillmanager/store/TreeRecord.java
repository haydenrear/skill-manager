package dev.skillmanager.store;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What a tree held, file by file, when a backend finished writing it
 * (MRC-17, #496).
 *
 * <p>{@code cache apply} removes a tree, or publishes it into the shared store,
 * only when it can show the tree is what an install produced. A matching
 * {@code cli-lock.toml} fingerprint does not show that: it hashes the install's
 * <em>inputs</em>, and a file somebody added to the tree afterwards changes no
 * input. This record is the other half: a digest of every file the tree held
 * the moment its install (or its materialization from the store) completed,
 * kept in the home at {@value #DIR}{@code /<tree>.json}.
 *
 * <p>A tree with no record is not provably what an install produced, and is
 * treated as such: {@link #whyNot} says so.
 *
 * <h2>What is compared</h2>
 *
 * <ul>
 *   <li>every regular file: its bytes and whether it is executable;</li>
 *   <li>every symbolic link: its target, never followed;</li>
 *   <li>not {@code __pycache__} directories, {@code *.pyc} or {@code *.pyo}:
 *       an interpreter writes them back when the tool runs, so their presence
 *       or absence says nothing about what was installed.</li>
 * </ul>
 *
 * <p>A text file that spells the home it stands in is digested with that
 * spelling read as "the home", so a record carried into a clone of the home
 * (whose copy re-anchors those files) still describes the clone's tree.
 */
public final class TreeRecord {

    /** Home-relative directory of the records. */
    public static final String DIR = "cache/tree-records";

    public static final int SCHEMA = 1;

    private static final int TEXT_LIMIT = 8 * 1024 * 1024;
    private static final String HOME_TOKEN = "\u0001HOME\u0001";
    private static final ObjectMapper JSON = new ObjectMapper();

    private TreeRecord() {}

    /** Whether {@code name} is something an interpreter generates beside what was installed. */
    public static boolean generated(String name) {
        return name.equals("__pycache__") || name.endsWith(".pyc") || name.endsWith(".pyo");
    }

    /** The record file for the home-relative tree {@code rel}. */
    public static Path file(Path home, String rel) {
        return home.resolve(DIR).resolve(rel.replaceAll("[^A-Za-z0-9._-]+", "__") + ".json");
    }

    /**
     * Record the tree at {@code rel} as it stands. A path that is absent or a
     * symbolic link has no record afterwards: a link is another home's tree.
     *
     * @param by what just wrote the tree, e.g. {@code install} or {@code materialize}
     */
    public static void record(Path homeRoot, String rel, String by) throws IOException {
        Path home = homeRoot.toAbsolutePath().normalize();
        Path tree = home.resolve(rel);
        // MRC-21 (#504), MAN-2: an entry point (bin/cli/<name>) is one regular
        // file an install wrote outside its tree. It is recorded the same way,
        // as a "tree" of one file whose path within it is empty.
        boolean single = Files.isRegularFile(tree, LinkOption.NOFOLLOW_LINKS);
        if (!single && !Files.isDirectory(tree, LinkOption.NOFOLLOW_LINKS)) {
            forget(home, rel);
            return;
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        doc.put("tree", rel);
        doc.put("recorded_at", Instant.now().toString());
        doc.put("by", by);
        doc.put("files", single ? Map.of(FILE_ITSELF, fileEntry(home, tree)) : manifest(home, tree));
        Path file = file(home, rel);
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + System.nanoTime());
        JSON.writeValue(temp.toFile(), doc);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Drop the record of {@code rel}; the tree is gone or no longer this home's. */
    public static void forget(Path homeRoot, String rel) throws IOException {
        Files.deleteIfExists(file(homeRoot.toAbsolutePath().normalize(), rel));
    }

    /** Drop the record of every tree at or under {@code rel}. */
    @SuppressWarnings("unchecked")
    public static void forgetUnder(Path homeRoot, String rel) throws IOException {
        Path dir = homeRoot.toAbsolutePath().normalize().resolve(DIR);
        if (!Files.isDirectory(dir)) return;
        List<Path> files;
        try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
            files = entries.filter(f -> f.getFileName().toString().endsWith(".json")).toList();
        }
        for (Path file : files) {
            try {
                Object tree = JSON.readValue(file.toFile(), LinkedHashMap.class).get("tree");
                if (tree instanceof String t && (t.equals(rel) || t.startsWith(rel + "/"))) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException | RuntimeException unreadable) {
                // An unreadable record vouches for nothing; it is left for whoever reads it.
            }
        }
    }

    public static boolean exists(Path homeRoot, String rel) {
        return Files.isRegularFile(file(homeRoot.toAbsolutePath().normalize(), rel));
    }

    /**
     * Whether the record of {@code root} lists anything at or under
     * {@code sub} (relative to {@code root}): the install that was recorded
     * wrote it.
     */
    public static boolean covers(Path homeRoot, String root, String sub) {
        Map<String, String> recorded = read(homeRoot.toAbsolutePath().normalize(), root);
        if (recorded == null) return false;
        for (String path : recorded.keySet()) {
            if (path.equals(sub) || path.startsWith(sub + "/")) return true;
        }
        return false;
    }

    /**
     * Null when the tree at {@code rel} is, file for file, what was recorded;
     * otherwise why it cannot be shown to be, naming the first path that
     * differs.
     */
    public static String whyNot(Path homeRoot, String rel) throws IOException {
        Path home = homeRoot.toAbsolutePath().normalize();
        // The record of the tree itself, else of the nearest tree it is part
        // of: an npm package directory is recorded with its unit's prefix.
        String root = rel;
        Map<String, String> recorded = read(home, root);
        while (recorded == null && root.contains("/")) {
            root = root.substring(0, root.lastIndexOf('/'));
            recorded = read(home, root);
        }
        if (recorded == null) {
            return "nothing recorded what " + rel + " held when it was installed (it was "
                    + "installed before such records were kept, or not by a backend), so it "
                    + "cannot be shown to be what an install produces";
        }
        Path tree = home.resolve(rel);
        if (root.equals(rel) && recorded.containsKey(FILE_ITSELF)) {
            // The record of a single file (an entry point).
            if (!Files.isRegularFile(tree, LinkOption.NOFOLLOW_LINKS)) {
                return rel + " was recorded as a file and is no longer one";
            }
            return recorded.get(FILE_ITSELF).equals(fileEntry(home, tree)) ? null
                    : rel + " was changed after the install";
        }
        if (!Files.isDirectory(tree, LinkOption.NOFOLLOW_LINKS)) {
            return rel + " is not a directory of this home";
        }
        String prefix = root.equals(rel) ? "" : rel.substring(root.length() + 1) + "/";
        Map<String, String> now = manifest(home, tree);
        for (Map.Entry<String, String> each : now.entrySet()) {
            String was = recorded.get(prefix + each.getKey());
            if (was == null) {
                return rel + "/" + each.getKey() + " was added after the install (it is not in "
                        + "what the install recorded)";
            }
            if (!was.equals(each.getValue())) {
                return rel + "/" + each.getKey() + " was changed after the install";
            }
        }
        for (String path : recorded.keySet()) {
            if (!path.startsWith(prefix)) continue;
            if (!now.containsKey(path.substring(prefix.length()))) {
                return rel + "/" + path.substring(prefix.length())
                        + " was recorded at install and is no longer there";
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> read(Path home, String rel) {
        Path file = file(home, rel);
        if (!Files.isRegularFile(file)) return null;
        try {
            Map<String, Object> doc = JSON.readValue(file.toFile(), LinkedHashMap.class);
            if (!(doc.get("files") instanceof Map<?, ?> files) || !rel.equals(doc.get("tree"))) {
                return null;
            }
            Map<String, String> out = new TreeMap<>();
            files.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
            return out;
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /** The key of a single recorded file within its own record. */
    private static final String FILE_ITSELF = "";

    private static String fileEntry(Path home, Path file) throws IOException {
        return (Files.isExecutable(file) ? "x:" : "f:") + digest(file, Files.size(file), spellings(home));
    }

    private static Map<String, String> manifest(Path home, Path tree) throws IOException {
        List<String> anchors = spellings(home);
        Map<String, String> out = new TreeMap<>();
        Files.walkFileTree(tree, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(tree) && generated(dir.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (generated(file.getFileName().toString())) return FileVisitResult.CONTINUE;
                String rel = tree.relativize(file).toString().replace('\\', '/');
                if (attrs.isSymbolicLink()) {
                    out.put(rel, "l:" + normalize(Files.readSymbolicLink(file).toString(), anchors));
                } else if (attrs.isRegularFile()) {
                    out.put(rel, (Files.isExecutable(file) ? "x:" : "f:") + digest(file, attrs.size(), anchors));
                } else {
                    out.put(rel, "o:");
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    private static String digest(Path file, long size, List<String> anchors) throws IOException {
        MessageDigest sha = sha();
        if (size <= TEXT_LIMIT) {
            byte[] content = Files.readAllBytes(file);
            if (!hasNul(content)) {
                String text = new String(content, StandardCharsets.ISO_8859_1);
                String normalized = normalize(text, anchors);
                if (!normalized.equals(text)) content = normalized.getBytes(StandardCharsets.ISO_8859_1);
            }
            sha.update(content);
        } else {
            byte[] buffer = new byte[1 << 16];
            try (InputStream in = Files.newInputStream(file)) {
                for (int read; (read = in.read(buffer)) >= 0; ) sha.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static String normalize(String text, List<String> anchors) {
        String out = text;
        for (String anchor : anchors) {
            out = out.replace(new String(anchor.getBytes(StandardCharsets.UTF_8),
                    StandardCharsets.ISO_8859_1), HOME_TOKEN);
        }
        return out;
    }

    private static List<String> spellings(Path home) {
        Set<String> out = new LinkedHashSet<>();
        out.add(home.toString());
        try {
            out.add(home.toRealPath().toString());
        } catch (IOException unresolvable) {
            // One spelling, then.
        }
        return out.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    private static boolean hasNul(byte[] content) {
        for (byte b : content) if (b == 0) return true;
        return false;
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
