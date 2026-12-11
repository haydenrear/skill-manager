package dev.skillmanager.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * The per-user shared store: a cache class in mode {@code shared} is built once
 * per fingerprint into an entry here, and each home that needs it takes a
 * copy-on-write copy it owns (MRC-7, #470; model
 * {@code CacheInternal.BuildIntoSharedStore}, {@code MaterializeFromSharedStore},
 * {@code PruneSharedStore}).
 *
 * <p>The store knows nothing about any cache class. An entry is a set of
 * home-relative output paths and the bytes under them; what builds those bytes
 * is the caller's {@link Builder}. {@code docs/shared-store.md} is the API
 * summary for the tickets that add classes.
 *
 * <h2>Layout</h2>
 *
 * <pre>
 * &lt;root&gt;/v1/
 *   .lock                                     serializes publish, materialize and prune
 *   entries/&lt;class&gt;/&lt;fingerprint&gt;/
 *     entry.json                              class, fingerprint, outputs, anchors, facts
 *     payload/&lt;home-relative output&gt;...        the bytes, laid out as a home lays them out
 *   refs/&lt;class&gt;/&lt;fingerprint&gt;/&lt;home id&gt;-&lt;slot&gt;.json   one per materialization
 *   staging/&lt;class&gt;-&lt;fingerprint&gt;-&lt;nonce&gt;/     a build in progress; renamed into entries/
 * </pre>
 *
 * <h2>The four rules</h2>
 *
 * <ul>
 *   <li><b>An entry is written once.</b> It is built in {@code staging/}, made
 *       read-only, and renamed into place. A key that is already there is never
 *       rebuilt: changed inputs are another fingerprint, so another entry. Two
 *       homes building one key at once both build; one rename wins and the
 *       other build is discarded.</li>
 *   <li><b>A materialized tree is the home's own.</b> It is a copy (a clone
 *       where the filesystem can, a byte copy where it cannot), made writable,
 *       with every spelling of the place it was built re-anchored to the home
 *       it now stands in. Nothing in the home points into the store.</li>
 *   <li><b>A materialization is a reference</b> for as long as its tree stands.
 *       The home records it in {@value #HOME_RECORD}; the store records the
 *       home under {@code refs/}. A reference is live while the home's record
 *       still names the entry and at least one of its outputs exists.</li>
 *   <li><b>Prune removes only entries with no live reference.</b> It reads
 *       {@code refs/} and the homes those name; it never searches the disk for
 *       homes.</li>
 * </ul>
 */
public final class SharedStore {

    /** Overrides the store's location. */
    public static final String ENV = "SKILL_MANAGER_SHARED_STORE";

    /** Overrides the store's location for one JVM; wins over {@link #ENV}. For tests. */
    public static final String PROPERTY = "skillmanager.sharedStore";

    /** Home-relative path of a home's record of what it materialized. */
    public static final String HOME_RECORD = "cache/shared-store.json";

    /** {@code entry.json}, reference records and the home record. Adding a field keeps it. */
    public static final int SCHEMA = 1;

    private static final String LAYOUT = "v1";

    /**
     * A file larger than this is never rewritten. It is still read: one that
     * names an anchor the copy must not keep refuses the materialization
     * ({@link #scanLarge}).
     */
    private static final int REANCHOR_FILE_LIMIT = 8 * 1024 * 1024;

    private static final ObjectMapper JSON =
            new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private static final Map<Path, ReentrantLock> JVM_LOCKS = new ConcurrentHashMap<>();
    private static final AtomicLong NONCE = new AtomicLong();

    private final Path root;

    private SharedStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    // ------------------------------------------------------------ location

    /** The store at {@link #PROPERTY}, else {@link #ENV}, else {@link #defaultRoot()}. */
    public static SharedStore open() {
        String configured = System.getProperty(PROPERTY);
        if (configured == null || configured.isBlank()) configured = System.getenv(ENV);
        return at(configured == null || configured.isBlank() ? defaultRoot() : Path.of(configured));
    }

    public static SharedStore at(Path root) {
        return new SharedStore(root);
    }

    /**
     * The user's cache directory, never inside a home:
     * {@code ~/Library/Caches/skill-manager/shared-store} on macOS, otherwise
     * {@code $XDG_CACHE_HOME/skill-manager/shared-store} or
     * {@code ~/.cache/skill-manager/shared-store}.
     *
     * <p>A copy-on-write clone needs the store and the home on one volume. A
     * home on another volume still works and pays for a byte copy.
     */
    public static Path defaultRoot() {
        Path home = dev.skillmanager.agent.AgentHomes.operatorHome();
        String os = System.getProperty("os.name", "").toLowerCase();
        Path caches;
        if (os.contains("mac") || os.contains("darwin")) {
            caches = home.resolve("Library").resolve("Caches");
        } else {
            String xdg = System.getenv("XDG_CACHE_HOME");
            caches = xdg == null || xdg.isBlank() ? home.resolve(".cache") : Path.of(xdg);
        }
        return caches.resolve("skill-manager").resolve("shared-store");
    }

    public Path root() {
        return root;
    }

    // --------------------------------------------------------------- types

    /** What an entry is keyed by. Both parts are directory names. */
    public record Key(String cacheClass, String fingerprint) {
        public Key {
            if (cacheClass == null || !cacheClass.matches("[a-z0-9][a-z0-9-]*")) {
                throw new IllegalArgumentException("not a cache class name: " + cacheClass);
            }
            if (fingerprint == null || !fingerprint.matches("[0-9a-f]{16,128}")) {
                throw new IllegalArgumentException("not a hex fingerprint: " + fingerprint);
            }
        }

        @Override
        public String toString() {
            return cacheClass + "/" + fingerprint;
        }
    }

    /**
     * A published entry.
     *
     * @param outputs home-relative paths the entry provides, e.g.
     *                {@code cache/skill-script-x-y} and {@code bin/cli/y}
     * @param stagingAnchors spellings of the directory the payload was built in
     * @param homeAnchors spellings of the home that ran the build
     * @param facts what the builder said about the entry; shown by {@code cache store list}
     */
    public record Entry(Key key, Path dir, List<String> outputs, List<String> stagingAnchors,
                        List<String> homeAnchors, Map<String, String> facts, String builtAt,
                        long files, long bytes) {
        public Path payload() {
            return dir.resolve("payload");
        }
    }

    /** One home's materialization of one entry. */
    public record Reference(Key key, Path home, String slot, List<String> outputs,
                            String materializedAt, boolean live, Path record) {}

    /** What a home's {@value #HOME_RECORD} says about one slot. */
    public record HomeSlot(Key key, String slot, Path store, List<String> outputs,
                           Map<String, String> facts, String materializedAt) {}

    /**
     * Where the entry a home slot was materialized from is now: the store the
     * home recorded, else {@code configured} (MAN2-10: a store that was moved
     * and re-configured still holds the entry; the home record pins the old
     * absolute path). Empty when neither holds it.
     */
    public static Optional<Located> locate(HomeSlot slot, SharedStore configured) {
        if (slot.store() != null) {
            Optional<Entry> recorded = at(slot.store()).find(slot.key());
            if (recorded.isPresent()) return Optional.of(new Located(slot.store(), recorded.get()));
        }
        if (configured != null) {
            Optional<Entry> found = configured.find(slot.key());
            if (found.isPresent()) return Optional.of(new Located(configured.root(), found.get()));
        }
        return Optional.empty();
    }

    /** An entry and the store root it was found in. */
    public record Located(Path store, Entry entry) {}

    /**
     * @param built whether this call built the entry (false: it was already
     *              there, or another builder published it first)
     * @param reanchored files and links rewritten to name this home
     */
    public record Materialization(Entry entry, boolean built, Path home, String slot,
                                  List<String> outputs, int reanchored) {}

    public record PruneReport(List<Entry> removed, List<Entry> kept, List<Reference> staleReferences,
                              long bytesRemoved, boolean dryRun) {}

    /**
     * Fills {@code staging} with the entry's bytes, laid out as a home lays
     * them out, and returns the home-relative paths it provides.
     */
    @FunctionalInterface
    public interface Builder {
        List<String> build(Path staging) throws IOException;
    }

    /**
     * The entry cannot stand in this home: a rewritten {@code #!} line would
     * be longer than the kernel reads, or a binary file names the home that
     * built it. Nothing was placed in the home.
     */
    public static final class NotRelocatableException extends IOException {
        public NotRelocatableException(String message) {
            super(message);
        }
    }

    // ---------------------------------------------------------------- read

    public Optional<Entry> find(Key key) {
        return readEntry(entryDir(key));
    }

    /** Every entry, by class then fingerprint. */
    public List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        for (Path cls : children(entriesDir())) {
            for (Path dir : children(cls)) readEntry(dir).ifPresent(out::add);
        }
        return out;
    }

    /** Every recorded reference to {@code key}, live or not. */
    public List<Reference> references(Key key) {
        List<Reference> out = new ArrayList<>();
        for (Path file : children(refsDir(key))) {
            if (!file.getFileName().toString().endsWith(".json")) continue;
            Map<String, Object> doc = readJson(file);
            if (doc == null || !(doc.get("home") instanceof String home)) continue;
            String slot = String.valueOf(doc.get("slot"));
            Path homeRoot = Path.of(home);
            out.add(new Reference(key, homeRoot, slot, strings(doc.get("outputs")),
                    (String) doc.get("materialized_at"), isLive(key, homeRoot, slot), file));
        }
        return out;
    }

    /** What {@code homeRoot} recorded for {@code slot} of {@code cacheClass}, if anything. */
    public static Optional<HomeSlot> materialized(Path homeRoot, String cacheClass, String slot) {
        return materialized(homeRoot).stream()
                .filter(s -> s.key().cacheClass().equals(cacheClass) && s.slot().equals(slot))
                .findFirst();
    }

    /** Everything {@code homeRoot} recorded as materialized. Reads the home only. */
    @SuppressWarnings("unchecked")
    public static List<HomeSlot> materialized(Path homeRoot) {
        Map<String, Object> doc = readJson(homeRoot.resolve(HOME_RECORD));
        List<HomeSlot> out = new ArrayList<>();
        if (doc == null || !(doc.get("slots") instanceof Map<?, ?> slots)) return out;
        for (Object value : slots.values()) {
            if (!(value instanceof Map<?, ?> raw)) continue;
            Map<String, Object> slot = (Map<String, Object>) raw;
            try {
                out.add(new HomeSlot(
                        new Key((String) slot.get("class"), (String) slot.get("fingerprint")),
                        (String) slot.get("slot"),
                        slot.get("store") instanceof String s ? Path.of(s) : null,
                        strings(slot.get("outputs")),
                        stringMap(slot.get("facts")),
                        (String) slot.get("materialized_at")));
            } catch (IllegalArgumentException unreadable) {
                // A slot that names no valid key references nothing.
            }
        }
        return out;
    }

    // --------------------------------------------------------------- write

    /**
     * The one call a backend needs: make sure the entry for {@code key} exists
     * (building it with {@code builder} on a miss), then materialize it into
     * {@code homeRoot}.
     *
     * @param slot the home's name for this use of the class, e.g.
     *             {@code <unit>--<tool>}; a home holds one entry per slot
     * @param buildingHome the home the builder runs for; its spellings are
     *                     re-anchored in every home that materializes the entry
     */
    public Materialization obtain(Key key, String slot, Path homeRoot, Path buildingHome,
                                  Map<String, String> facts, Builder builder) throws IOException {
        IOException gone = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            Publication publication = publish(key, buildingHome, facts, builder);
            try {
                Materialization m = materialize(key, slot, homeRoot);
                return new Materialization(m.entry(), publication.built(), m.home(), m.slot(),
                        m.outputs(), m.reanchored());
            } catch (EntryGoneException pruned) {
                // A prune ran between the publish and the copy. Build again.
                gone = pruned;
            }
        }
        throw gone;
    }

    /** @param built false when the entry was already there or another builder won. */
    public record Publication(Entry entry, boolean built) {}

    /**
     * Build the entry for {@code key} unless it exists. The build runs outside
     * the store lock; only the rename into place is serialized.
     */
    public Publication publish(Key key, Path buildingHome, Map<String, String> facts,
                               Builder builder) throws IOException {
        Optional<Entry> existing = find(key);
        if (existing.isPresent()) return new Publication(existing.get(), false);

        Path staging = stagingDir().resolve(key.cacheClass() + "-"
                + key.fingerprint().substring(0, 16) + "-" + nonce());
        Path payload = staging.resolve("payload");
        Files.createDirectories(payload);
        try {
            List<String> outputs = checkedOutputs(builder.build(payload), payload, key);
            long[] size = new long[2];
            try (Stream<Path> walk = Files.walk(payload)) {
                for (Path p : (Iterable<Path>) walk::iterator) {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        size[0]++;
                        size[1] += Files.size(p);
                    }
                }
            }
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("schema", SCHEMA);
            doc.put("class", key.cacheClass());
            doc.put("fingerprint", key.fingerprint());
            doc.put("built_at", Instant.now().toString());
            doc.put("outputs", outputs);
            doc.put("staging_anchors", spellings(payload));
            doc.put("home_anchors", buildingHome == null ? List.of() : spellings(buildingHome));
            doc.put("facts", facts == null ? Map.of() : new LinkedHashMap<>(facts));
            doc.put("files", size[0]);
            doc.put("bytes", size[1]);
            JSON.writeValue(staging.resolve("entry.json").toFile(), doc);
            // Everything below the entry directory is sealed before the rename;
            // the directory itself must stay writable to be moved.
            seal(payload);
            seal(staging.resolve("entry.json"));

            Path dir = entryDir(key);
            boolean won;
            try (Held ignored = lock()) {
                if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                    won = false;
                } else {
                    Files.createDirectories(dir.getParent());
                    move(staging, dir);
                    seal(dir);
                    won = true;
                }
            }
            if (!won) deleteTree(staging);
            Entry entry = find(key).orElseThrow(() -> new IOException(
                    "shared store: entry " + key + " is unreadable at " + dir));
            return new Publication(entry, won);
        } catch (IOException | RuntimeException failed) {
            deleteTree(staging);
            throw failed;
        }
    }

    /** The entry for a key was removed between being found and being copied. */
    public static final class EntryGoneException extends IOException {
        EntryGoneException(Key key) {
            super("shared store: entry " + key + " is no longer in the store");
        }
    }

    /**
     * Copy the entry for {@code key} into {@code homeRoot}, re-anchored, and
     * record the reference on both sides. Whatever stood at an output path is
     * replaced; a link there is removed, never followed. A slot that held
     * another entry releases it.
     *
     * @throws NotRelocatableException and places nothing, when the entry cannot stand here
     */
    public Materialization materialize(Key key, String slot, Path homeRoot) throws IOException {
        Path home = homeRoot.toAbsolutePath().normalize();
        try (Held ignored = lock()) {
            Entry entry = find(key).orElseThrow(() -> new EntryGoneException(key));
            Optional<HomeSlot> previous = materialized(home, key.cacheClass(), slot);

            // The reference first: a crash after this leaves a dead reference,
            // which prune drops, and never a tree the store does not know about.
            Path ref = refFile(key, home, slot);
            Files.createDirectories(ref.getParent());
            String now = Instant.now().toString();
            Map<String, Object> refDoc = new LinkedHashMap<>();
            refDoc.put("schema", SCHEMA);
            refDoc.put("class", key.cacheClass());
            refDoc.put("fingerprint", key.fingerprint());
            refDoc.put("home", home.toString());
            refDoc.put("slot", slot);
            refDoc.put("outputs", entry.outputs());
            refDoc.put("materialized_at", now);
            JSON.writeValue(ref.toFile(), refDoc);

            List<Path[]> prepared = new ArrayList<>();
            int reanchored = 0;
            try {
                for (String output : entry.outputs()) {
                    Path source = entry.payload().resolve(output);
                    Path dest = home.resolve(output);
                    Files.createDirectories(dest.getParent());
                    Path temp = dest.resolveSibling(
                            "." + dest.getFileName() + ".materializing-" + nonce());
                    prepared.add(new Path[] {temp, dest});
                    copy(source, temp);
                    reanchored += ownAndReanchor(temp, entry, home, output);
                }
                swap(home, entry, prepared, previous);
            } catch (IOException | RuntimeException failed) {
                for (Path[] pair : prepared) deleteTree(pair[0]);
                // The home keeps whatever it held, so keep what it recorded too.
                if (previous.isEmpty() || !previous.get().key().equals(key)) Files.deleteIfExists(ref);
                throw failed;
            }

            writeHomeSlot(home, entry, slot, now);
            if (previous.isPresent() && !previous.get().key().equals(key)) {
                Files.deleteIfExists(refFile(previous.get().key(), home, slot));
            }
            return new Materialization(entry, false, home, slot, entry.outputs(), reanchored);
        }
    }

    /** Replaced by tests to make the move of one output fail. */
    @FunctionalInterface
    interface Mover {
        void move(Path from, Path to) throws IOException;
    }

    static volatile Mover mover = SharedStore::move;

    /**
     * Put every prepared copy in its place, all of them or none (MRC-17,
     * #496).
     *
     * <p>What stands at an output path is moved aside first, never deleted
     * first. If any move fails, the copies already placed are removed and
     * everything set aside goes back, so the home holds exactly what it held
     * and its record still describes it. Before this each old output was
     * deleted and then replaced, one at a time: a failure on the second left
     * the first holding the new entry's bytes, the second gone, and the home
     * record naming the previous entry.
     *
     * <p>Once every output is in place, what was set aside is deleted only
     * when nothing is lost by it ({@link #disposable}). Anything else is kept
     * beside the output, under a name that says so, and reported.
     */
    private static void swap(Path home, Entry entry, List<Path[]> prepared,
                             Optional<HomeSlot> previous) throws IOException {
        Set<String> owned = previous.map(p -> (Set<String>) new LinkedHashSet<>(p.outputs()))
                .orElse(Set.of());
        // dest, aside, "true" when the aside may be deleted
        List<Object[]> asides = new ArrayList<>();
        List<Path> placed = new ArrayList<>();
        try {
            for (Path[] pair : prepared) {
                Path temp = pair[0];
                Path dest = pair[1];
                if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                    String output = home.relativize(dest).toString().replace('\\', '/');
                    boolean disposable = disposable(home, output, dest, temp, owned);
                    Path aside = dest.resolveSibling("." + dest.getFileName() + ".replaced-" + nonce());
                    mover.move(dest, aside);
                    asides.add(new Object[] {dest, aside, disposable});
                }
                mover.move(temp, dest);
                placed.add(dest);
            }
        } catch (IOException | RuntimeException failed) {
            for (int i = placed.size() - 1; i >= 0; i--) {
                try {
                    deleteTree(placed.get(i));
                } catch (IOException leftover) {
                    failed.addSuppressed(leftover);
                }
            }
            for (int i = asides.size() - 1; i >= 0; i--) {
                Path dest = (Path) asides.get(i)[0];
                Path aside = (Path) asides.get(i)[1];
                try {
                    if (!Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) move(aside, dest);
                } catch (IOException stranded) {
                    failed.addSuppressed(new IOException("what stood at " + dest + " is at "
                            + aside + " and could not be put back", stranded));
                }
            }
            throw failed;
        }
        for (Object[] each : asides) {
            Path dest = (Path) each[0];
            Path aside = (Path) each[1];
            if ((Boolean) each[2]) {
                try {
                    deleteTree(aside);
                } catch (IOException leftover) {
                    Log.warn("shared store: %s was replaced by entry %s; the old copy at %s could "
                            + "not be removed (%s)", dest, entry.key(), aside, leftover.getMessage());
                }
                continue;
            }
            Path kept = dest.resolveSibling("." + dest.getFileName() + ".kept-"
                    + Instant.now().toString().replaceAll("[^0-9TZ]", ""));
            try {
                if (Files.exists(kept, LinkOption.NOFOLLOW_LINKS)) {
                    kept = dest.resolveSibling(kept.getFileName() + "-" + nonce());
                }
                move(aside, kept);
            } catch (IOException unmoved) {
                kept = aside;
            }
            Log.warn("shared store: %s held content this home did not take from the store and "
                    + "that nothing shows an install can reproduce. It was not deleted: it is at "
                    + "%s. Entry %s now stands at %s; remove the kept copy once you have what you "
                    + "need from it", dest, kept, entry.key(), dest);
        }
    }

    /**
     * Whether what stands at an output path may be deleted once the entry's
     * copy has replaced it: a materialization this home recorded for the slot;
     * a symbolic link (it holds no bytes of its own); a cold shim; a file
     * equal to the one replacing it; or a tree that is file for file what an
     * install recorded ({@link TreeRecord}), which an install reproduces.
     */
    private static boolean disposable(Path home, String output, Path dest, Path temp,
                                      Set<String> owned) {
        if (owned.contains(output)) return true;
        if (Files.isSymbolicLink(dest)) return true;
        try {
            if (Files.isRegularFile(dest, LinkOption.NOFOLLOW_LINKS)) {
                if (dev.skillmanager.artifacts.ColdArtifactShim.isCold(dest)) return true;
                return Files.isRegularFile(temp, LinkOption.NOFOLLOW_LINKS)
                        && Files.mismatch(dest, temp) < 0;
            }
            if (Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> any = Files.list(dest)) {
                    if (any.findAny().isEmpty()) return true;
                }
                return TreeRecord.whyNot(home, output) == null;
            }
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
        return false;
    }

    /**
     * Drop {@code homeRoot}'s reference for a slot: the home no longer holds a
     * materialized tree there (it rebuilt the tree privately, or removed it).
     * Touches no tree.
     */
    public static void release(Path homeRoot, String cacheClass, String slot) throws IOException {
        Path home = homeRoot.toAbsolutePath().normalize();
        Optional<HomeSlot> held = materialized(home, cacheClass, slot);
        if (held.isEmpty()) return;
        removeHomeSlot(home, cacheClass, slot);
        if (held.get().store() != null) {
            SharedStore store = at(held.get().store());
            Files.deleteIfExists(store.refFile(held.get().key(), home, slot));
        }
    }

    /**
     * Remove every entry no live reference names, and every reference record
     * that is no longer live. With {@code dryRun} nothing is removed and the
     * report says what would be.
     */
    public PruneReport prune(boolean dryRun) throws IOException {
        List<Entry> removed = new ArrayList<>();
        List<Entry> kept = new ArrayList<>();
        List<Reference> stale = new ArrayList<>();
        long bytes = 0;
        if (!Files.isDirectory(root.resolve(LAYOUT))) {
            return new PruneReport(removed, kept, stale, 0, dryRun);
        }
        try (Held ignored = lock()) {
            for (Entry entry : list()) {
                boolean referenced = false;
                for (Reference reference : references(entry.key())) {
                    if (reference.live()) {
                        referenced = true;
                    } else {
                        stale.add(reference);
                        if (!dryRun) Files.deleteIfExists(reference.record());
                    }
                }
                if (referenced) {
                    kept.add(entry);
                    continue;
                }
                removed.add(entry);
                bytes += entry.bytes();
                if (!dryRun) {
                    deleteTree(entry.dir());
                    deleteTree(refsDir(entry.key()));
                }
            }
            if (!dryRun) {
                // A build that died left its staging directory behind.
                Instant cutoff = Instant.now().minusSeconds(24 * 60 * 60);
                for (Path abandoned : children(stagingDir())) {
                    if (Files.getLastModifiedTime(abandoned).toInstant().isBefore(cutoff)) {
                        deleteTree(abandoned);
                    }
                }
            }
        }
        return new PruneReport(removed, kept, stale, bytes, dryRun);
    }

    // ------------------------------------------------------------ liveness

    private boolean isLive(Key key, Path home, String slot) {
        Optional<HomeSlot> held = materialized(home, key.cacheClass(), slot);
        if (held.isEmpty() || !held.get().key().equals(key)) return false;
        for (String output : held.get().outputs()) {
            if (Files.exists(home.resolve(output), LinkOption.NOFOLLOW_LINKS)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------- home record

    private void writeHomeSlot(Path home, Entry from, String slot, String now)
            throws IOException {
        Key key = from.key();
        Map<String, Object> doc = homeDocument(home);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("class", key.cacheClass());
        entry.put("slot", slot);
        entry.put("fingerprint", key.fingerprint());
        entry.put("store", root.toString());
        entry.put("outputs", from.outputs());
        entry.put("facts", from.facts());
        entry.put("materialized_at", now);
        slots(doc).put(key.cacheClass() + "/" + slot, entry);
        saveHomeDocument(home, doc);
    }

    private static void removeHomeSlot(Path home, String cacheClass, String slot) throws IOException {
        Map<String, Object> doc = homeDocument(home);
        if (slots(doc).remove(cacheClass + "/" + slot) != null) saveHomeDocument(home, doc);
    }

    private static Map<String, Object> homeDocument(Path home) {
        Map<String, Object> doc = readJson(home.resolve(HOME_RECORD));
        if (doc == null) doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        if (!(doc.get("slots") instanceof Map<?, ?>)) doc.put("slots", new LinkedHashMap<>());
        return doc;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> slots(Map<String, Object> doc) {
        return (Map<String, Object>) doc.get("slots");
    }

    private static void saveHomeDocument(Path home, Map<String, Object> doc) throws IOException {
        Path file = home.resolve(HOME_RECORD);
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + nonce());
        JSON.writeValue(temp.toFile(), doc);
        move(temp, file);
    }

    // --------------------------------------------------- copy and re-anchor

    private static void copy(Path source, Path dest) throws IOException {
        if (Files.isSymbolicLink(source)) {
            Files.createSymbolicLink(dest, Files.readSymbolicLink(source));
        } else if (Files.isDirectory(source)) {
            // The clone path HomeCloner takes: COPY_ATTRIBUTES is clonefile(2)
            // on APFS and a reflink where the JDK supports one; elsewhere the
            // same call is a byte copy.
            Fs.copyRecursive(source, dest);
        } else {
            Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    /**
     * Make the copy at {@code top} the home's own: writable by its owner, and
     * with every anchor replaced by {@code home}. Returns how many files and
     * links were rewritten.
     */
    private static int ownAndReanchor(Path top, Entry entry, Path home, String output)
            throws IOException {
        String replacement = home.toString();
        Set<String> homeSpellings = new LinkedHashSet<>(spellings(home));
        // An anchor that already spells this home needs no rewriting: the home
        // that built the entry materializes it too.
        List<String> stagingNeedles = longestFirst(entry.stagingAnchors(), homeSpellings);
        List<String> homeNeedles = longestFirst(entry.homeAnchors(), homeSpellings);
        List<String> all = new ArrayList<>(stagingNeedles);
        all.addAll(homeNeedles);
        all.sort(Comparator.comparingInt(String::length).reversed());
        List<byte[]> needles = all.stream().map(s -> s.getBytes(StandardCharsets.UTF_8)).toList();
        List<byte[]> foreign = homeNeedles.stream()
                .map(s -> s.getBytes(StandardCharsets.UTF_8)).toList();
        byte[] with = replacement.getBytes(StandardCharsets.UTF_8);
        int limit = shebangLimit();
        int[] rewritten = {0};

        Files.walkFileTree(top, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                    throws IOException {
                makeWritable(dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                if (attrs.isSymbolicLink()) {
                    String target = Files.readSymbolicLink(file).toString();
                    for (String needle : all) {
                        if (target.equals(needle) || target.startsWith(needle + "/")) {
                            Files.delete(file);
                            Files.createSymbolicLink(file,
                                    Path.of(replacement + target.substring(needle.length())));
                            rewritten[0]++;
                            break;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
                if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
                makeWritable(file);
                if (needles.isEmpty()) return FileVisitResult.CONTINUE;
                if (attrs.size() > REANCHOR_FILE_LIMIT) {
                    // MRC-9-DF-03: a file too large to rewrite used to be
                    // copied unread, anchors and all. It is read now, and one
                    // that names a place the copy must not name is refused.
                    String large = output + (file.equals(top) ? "" : "/" + top.relativize(file));
                    LargeScan scan = scanLarge(file, needles, foreign);
                    if (scan.binary()) {
                        if (scan.foreign() != null) {
                            throw new NotRelocatableException("shared store: " + large
                                    + " is a binary file naming the home that built entry "
                                    + entry.key() + " (" + scan.foreign()
                                    + "), so the entry cannot be used from " + home);
                        }
                    } else if (scan.mentions()) {
                        throw new NotRelocatableException("shared store: " + large + " is a "
                                + attrs.size() + "-byte text file naming the directory entry "
                                + entry.key() + " was built in, and the store rewrites files of "
                                + "at most " + REANCHOR_FILE_LIMIT / (1024 * 1024) + " MiB, so the "
                                + "copy would still name that directory");
                    }
                    return FileVisitResult.CONTINUE;
                }
                byte[] content = Files.readAllBytes(file);
                boolean mentions = false;
                for (byte[] needle : needles) mentions |= indexOf(content, needle) >= 0;
                if (!mentions) return FileVisitResult.CONTINUE;
                String shown = output + (file.equals(top) ? "" : "/" + top.relativize(file));
                if (looksBinary(content)) {
                    // Substituting inside a compiled file would shift its
                    // offsets. A staging path left in one names a directory
                    // that no longer exists; the building home's path names
                    // another home, and that is refused.
                    for (byte[] needle : foreign) {
                        if (indexOf(content, needle) >= 0) {
                            throw new NotRelocatableException("shared store: " + shown
                                    + " is a binary file naming the home that built entry "
                                    + entry.key() + " (" + new String(needle, StandardCharsets.UTF_8)
                                    + "), so the entry cannot be used from " + home);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
                byte[] replaced = content;
                for (byte[] needle : needles) replaced = replaceAll(replaced, needle, with);
                int shebang = shebangLength(replaced);
                if (shebang > limit) {
                    throw new NotRelocatableException("shared store: " + shown + " would start "
                            + "with a " + shebang + "-byte #! line in " + home + "; the kernel "
                            + "reads " + limit + ", so entry " + entry.key()
                            + " cannot be used from a home this deep");
                }
                java.nio.file.attribute.FileTime stamp = attrs.lastModifiedTime();
                Files.write(file, replaced);
                Files.setLastModifiedTime(file, stamp);
                rewritten[0]++;
                return FileVisitResult.CONTINUE;
            }
        });
        return rewritten[0];
    }

    /**
     * What a file too large to rewrite says about the anchors.
     *
     * @param mentions whether any anchor occurs in it
     * @param foreign  the spelling of the building home it holds, or null
     * @param binary   whether it holds a NUL byte
     */
    private record LargeScan(boolean mentions, String foreign, boolean binary) {}

    /** Read {@code file} in pieces, looking for every needle across piece boundaries. */
    private static LargeScan scanLarge(Path file, List<byte[]> needles, List<byte[]> foreign)
            throws IOException {
        int longest = 1;
        for (byte[] needle : needles) longest = Math.max(longest, needle.length);
        byte[] buffer = new byte[(1 << 20) + longest];
        boolean mentions = false;
        boolean binary = false;
        String foreignSpelling = null;
        int kept = 0;
        try (java.io.InputStream in = Files.newInputStream(file)) {
            while (true) {
                int read = in.read(buffer, kept, buffer.length - kept);
                if (read < 0) break;
                int filled = kept + read;
                for (int i = kept; i < filled && !binary; i++) binary = buffer[i] == 0;
                byte[] window = java.util.Arrays.copyOf(buffer, filled);
                for (byte[] needle : needles) mentions |= indexOf(window, needle) >= 0;
                for (byte[] needle : foreign) {
                    if (foreignSpelling == null && indexOf(window, needle) >= 0) {
                        foreignSpelling = new String(needle, StandardCharsets.UTF_8);
                    }
                }
                // Keep the tail a needle could straddle.
                kept = Math.min(longest - 1, filled);
                System.arraycopy(buffer, filled - kept, buffer, 0, kept);
            }
        }
        return new LargeScan(mentions, foreignSpelling, binary);
    }

    private static List<String> longestFirst(List<String> anchors, Set<String> skip) {
        return anchors.stream().filter(a -> a != null && !a.isBlank() && !skip.contains(a))
                .distinct().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    /** The spellings a path is written with: as given, and with links resolved. */
    private static List<String> spellings(Path path) {
        Set<String> out = new LinkedHashSet<>();
        Path absolute = path.toAbsolutePath().normalize();
        out.add(absolute.toString());
        try {
            out.add(absolute.toRealPath().toString());
        } catch (IOException unresolvable) {
            // The spelling given is the only one there is.
        }
        return new ArrayList<>(out);
    }

    private static int shebangLimit() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return os.contains("mac") || os.contains("darwin") || os.contains("bsd") ? 512 : 256;
    }

    private static int shebangLength(byte[] content) {
        if (content.length < 2 || content[0] != '#' || content[1] != '!') return 0;
        int end = 0;
        while (end < content.length && content[end] != '\n' && content[end] != '\r') end++;
        return end;
    }

    private static boolean looksBinary(byte[] content) {
        for (byte b : content) {
            if (b == 0) return true;
        }
        return false;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        return indexOf(haystack, needle, 0);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = from; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static byte[] replaceAll(byte[] content, byte[] needle, byte[] with) {
        return replaceAnchor(content, needle, with);
    }

    /**
     * Replace {@code needle}, a directory path, with {@code with} wherever it
     * occurs AS THAT PATH: followed by the end, a {@code /}, or a byte that
     * cannot continue a file name (MRC-17, #496).
     *
     * <p>A raw substring replace also rewrote {@code /x/.skill-manager-other}
     * and {@code /x/.skill-manager.bak}: a reference to a different directory
     * silently became a path that means something else. The symbolic-link
     * branch already asked for a boundary; text did not.
     */
    public static byte[] replaceAnchor(byte[] content, byte[] needle, byte[] with) {
        int at = indexOfAnchor(content, needle, 0);
        if (at < 0) return content;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(content.length);
        int from = 0;
        while (at >= 0) {
            out.write(content, from, at - from);
            out.write(with, 0, with.length);
            from = at + needle.length;
            at = indexOfAnchor(content, needle, from);
        }
        out.write(content, from, content.length - from);
        return out.toByteArray();
    }

    private static int indexOfAnchor(byte[] content, byte[] needle, int from) {
        int at = indexOf(content, needle, from);
        while (at >= 0 && continuesName(content, at + needle.length)) {
            at = indexOf(content, needle, at + 1);
        }
        return at;
    }

    /** Whether the byte at {@code i} carries on the file name that ended just before it. */
    private static boolean continuesName(byte[] content, int i) {
        if (i >= content.length) return false;
        int b = content[i] & 0xff;
        if (isNameByte(b)) return true;
        // "/x/home." ends a sentence; "/x/home.bak" names another directory.
        return b == '.' && i + 1 < content.length && isNameByte(content[i + 1] & 0xff);
    }

    private static boolean isNameByte(int b) {
        return (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                || b == '_' || b == '-' || b == '+' || b == '~' || b == '@' || b >= 0x80;
    }

    // ------------------------------------------------------- permissions

    private static final Set<PosixFilePermission> WRITE_BITS = EnumSet.of(
            PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.OTHERS_WRITE);

    /** Remove every write bit under {@code top}, links excepted. */
    private static void seal(Path top) throws IOException {
        try (Stream<Path> walk = Files.walk(top)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                if (Files.isSymbolicLink(p)) continue;
                try {
                    Set<PosixFilePermission> perms = Files.getPosixFilePermissions(p);
                    if (perms.removeAll(WRITE_BITS)) Files.setPosixFilePermissions(p, perms);
                } catch (UnsupportedOperationException notPosix) {
                    p.toFile().setWritable(false, false);
                }
            }
        }
    }

    private static void makeWritable(Path p) throws IOException {
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS);
            if (perms.add(PosixFilePermission.OWNER_WRITE)) Files.setPosixFilePermissions(p, perms);
        } catch (UnsupportedOperationException notPosix) {
            p.toFile().setWritable(true, true);
        }
    }

    /** Delete a tree that may be sealed, never following a link. */
    private static void deleteTree(Path top) throws IOException {
        if (!Files.exists(top, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(top) || !Files.isDirectory(top, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(top);
            return;
        }
        Files.walkFileTree(top, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                    throws IOException {
                makeWritable(dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failed)
                    throws IOException {
                if (failed != null) throw failed;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    // ------------------------------------------------------------- plumbing

    private static List<String> checkedOutputs(List<String> declared, Path payload, Key key)
            throws IOException {
        if (declared == null || declared.isEmpty()) {
            throw new IOException("shared store: the build of " + key + " produced no output");
        }
        List<String> out = new ArrayList<>();
        for (String each : new LinkedHashSet<>(declared)) {
            Path rel = Path.of(each).normalize();
            if (each.isBlank() || rel.isAbsolute() || rel.startsWith("..")
                    || rel.toString().isEmpty()) {
                throw new IOException("shared store: output \"" + each + "\" of " + key
                        + " is not a path inside a home");
            }
            if (!Files.exists(payload.resolve(rel), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("shared store: the build of " + key
                        + " declared output " + each + " and did not write it");
            }
            out.add(rel.toString().replace('\\', '/'));
        }
        out.sort(String::compareTo);
        return out;
    }

    private Optional<Entry> readEntry(Path dir) {
        Map<String, Object> doc = readJson(dir.resolve("entry.json"));
        if (doc == null) return Optional.empty();
        try {
            Key key = new Key((String) doc.get("class"), (String) doc.get("fingerprint"));
            return Optional.of(new Entry(key, dir, strings(doc.get("outputs")),
                    strings(doc.get("staging_anchors")), strings(doc.get("home_anchors")),
                    stringMap(doc.get("facts")),
                    (String) doc.get("built_at"),
                    doc.get("files") instanceof Number n ? n.longValue() : 0,
                    doc.get("bytes") instanceof Number n ? n.longValue() : 0));
        } catch (IllegalArgumentException | ClassCastException unreadable) {
            Log.warn("shared store: ignoring unreadable entry %s: %s", dir, unreadable.getMessage());
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readJson(Path file) {
        if (!Files.isRegularFile(file)) return null;
        try {
            return JSON.readValue(file.toFile(), LinkedHashMap.class);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object each : list) out.add(String.valueOf(each));
        }
        return out;
    }

    private static Map<String, String> stringMap(Object value) {
        Map<String, String> out = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> raw) {
            raw.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
        }
        return out;
    }

    private static List<Path> children(Path dir) {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.sorted().toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException sameDirectoryOnly) {
            Files.move(from, to);
        }
    }

    private static String nonce() {
        return ProcessHandle.current().pid() + "-" + Long.toHexString(System.nanoTime())
                + "-" + NONCE.incrementAndGet();
    }

    private Path entriesDir() {
        return root.resolve(LAYOUT).resolve("entries");
    }

    private Path stagingDir() {
        return root.resolve(LAYOUT).resolve("staging");
    }

    private Path entryDir(Key key) {
        return entriesDir().resolve(key.cacheClass()).resolve(key.fingerprint());
    }

    private Path refsDir(Key key) {
        return root.resolve(LAYOUT).resolve("refs").resolve(key.cacheClass())
                .resolve(key.fingerprint());
    }

    private Path refFile(Key key, Path home, String slot) {
        return refsDir(key).resolve(homeId(home) + "-"
                + slot.replaceAll("[^A-Za-z0-9._-]+", "_") + ".json");
    }

    private static String homeId(Path home) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(home.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** The store lock: one holder per JVM, and one JVM per store. */
    private Held lock() throws IOException {
        Path file = root.resolve(LAYOUT).resolve(".lock");
        Files.createDirectories(file.getParent());
        ReentrantLock jvm = JVM_LOCKS.computeIfAbsent(file, f -> new ReentrantLock());
        jvm.lock();
        try {
            if (jvm.getHoldCount() > 1) return new Held(jvm, null, null);
            FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
            try {
                return new Held(jvm, channel, channel.lock());
            } catch (IOException | RuntimeException failed) {
                channel.close();
                throw failed;
            }
        } catch (IOException | RuntimeException failed) {
            jvm.unlock();
            throw failed;
        }
    }

    private record Held(ReentrantLock jvm, FileChannel channel, FileLock lock)
            implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                if (lock != null) lock.release();
                if (channel != null) channel.close();
            } finally {
                jvm.unlock();
            }
        }
    }
}
