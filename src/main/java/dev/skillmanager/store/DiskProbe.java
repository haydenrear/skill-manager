package dev.skillmanager.store;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * How many bytes of a tree are this tree's alone (MRC-11, #474).
 *
 * <p>Apparent size cannot answer that: a copy-on-write clone and a byte copy
 * have the same length, and {@code du} charges a shared block to every file
 * that names it. The only thing that can answer is the filesystem.
 *
 * <h2>The instrument</h2>
 *
 * <p>On macOS the answer is the per-file attribute
 * {@code ATTR_CMNEXT_PRIVATESIZE} of {@code getattrlist(2)}: the bytes that
 * would be freed if this file were deleted. A file whose blocks are all shared
 * with a clone reports 0; a file nobody else shares reports its allocation.
 * It is read here through {@code java.lang.foreign}, reached reflectively so
 * the sources compile on Java 21 (where that API is a preview) and run on any
 * later JDK. Nothing is compiled or spawned at run time.
 *
 * <p>Everywhere else, and on a macOS volume that does not answer (HFS+, a
 * network mount), nothing is measured: {@link Reading#measured} is false,
 * {@link Reading#privateBytes} is null and {@link Reading#reason} says why. A
 * guess is never returned in its place.
 *
 * <h2>What a reading means</h2>
 *
 * <ul>
 *   <li>It is per file. Two files of ONE tree that are clones of each other
 *       each report 0, though the tree as a whole holds the blocks. A tree
 *       built by an installer does not have that shape; a tree copied twice
 *       inside one home would.</li>
 *   <li>A hard-linked file is counted once, and as private only when every
 *       one of its links was met inside the tree being measured.</li>
 *   <li>A symbolic link is counted as a link and never followed, so a class
 *       linked to the parent home contributes none of the parent's bytes.</li>
 *   <li>A file the filesystem would not answer for is counted in
 *       {@link Reading#unmeasuredFiles} and contributes nothing: the total is
 *       then a lower bound and the reading says so.</li>
 * </ul>
 */
public final class DiskProbe {

    /** The name reports carry for the macOS instrument. */
    public static final String INSTRUMENT_PRIVATESIZE =
            "getattrlist(ATTR_CMNEXT_PRIVATESIZE) via java.lang.foreign";

    /** The name reports carry when nothing measures. */
    public static final String INSTRUMENT_NONE = "none";

    private DiskProbe() {}

    /**
     * One tree's reading.
     *
     * @param apparentBytes   sum of regular file lengths
     * @param privateBytes    bytes freed if the tree were deleted; null when not measured
     * @param measured        whether {@code privateBytes} came from the filesystem
     * @param reason          why nothing was measured, or why the figure is a lower bound; else null
     * @param files           regular files
     * @param symlinks        symbolic links met (never followed)
     * @param sharingFiles    files holding at least one block somebody else also holds
     * @param hardLinkedFiles files with more than one link
     * @param unmeasuredFiles files the filesystem did not answer for
     */
    public record Reading(long apparentBytes, Long privateBytes, boolean measured, String reason,
                          long files, long symlinks, long sharingFiles, long hardLinkedFiles,
                          long unmeasuredFiles) {

        public static Reading empty() {
            Instrument instrument = instrument();
            return new Reading(0, instrument.available() ? 0L : null, instrument.available(),
                    instrument.available() ? null : instrument.unavailable(), 0, 0, 0, 0, 0);
        }

        /** The two readings as one. Either unmeasured makes the sum unmeasured. */
        public Reading plus(Reading other) {
            boolean both = measured && other.measured;
            String why = reason != null ? reason : other.reason;
            return new Reading(apparentBytes + other.apparentBytes,
                    both ? Long.valueOf(privateBytes + other.privateBytes) : null, both, why,
                    files + other.files, symlinks + other.symlinks,
                    sharingFiles + other.sharingFiles, hardLinkedFiles + other.hardLinkedFiles,
                    unmeasuredFiles + other.unmeasuredFiles);
        }
    }

    /** Which instrument this process has. */
    public record Instrument(String name, boolean available, String unavailable) {}

    public static Instrument instrument() {
        PrivateSize probe = PrivateSize.get();
        return probe.handle != null
                ? new Instrument(INSTRUMENT_PRIVATESIZE, true, null)
                : new Instrument(INSTRUMENT_NONE, false, probe.unavailable);
    }

    /**
     * Read {@code top}: a file, a directory, a link (counted, not followed),
     * or nothing (an empty reading).
     */
    public static Reading measure(Path top) {
        PrivateSize probe = PrivateSize.get();
        long[] n = new long[7]; // apparent, private, files, symlinks, sharing, hardlinked, unmeasured
        Map<Object, long[]> links = new HashMap<>(); // file key -> {seen, nlink, private, allocated}
        if (Files.exists(top, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.walkFileTree(top, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (attrs.isSymbolicLink()) {
                            n[3]++;
                            return FileVisitResult.CONTINUE;
                        }
                        if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
                        n[0] += attrs.size();
                        n[2]++;
                        if (probe.handle == null) return FileVisitResult.CONTINUE;
                        long own = probe.privateSize(file);
                        if (own < 0) {
                            n[6]++;
                            return FileVisitResult.CONTINUE;
                        }
                        int nlink = linkCount(file);
                        if (nlink > 1) {
                            n[5]++;
                            Object key = attrs.fileKey() == null ? file : attrs.fileKey();
                            long[] seen = links.computeIfAbsent(key, k -> new long[] {0, nlink, own});
                            seen[0]++;
                            return FileVisitResult.CONTINUE;
                        }
                        n[1] += own;
                        // A file of at least one block that owns less than it
                        // spans shares the rest with somebody.
                        if (attrs.size() >= 4096 && own < attrs.size()) n[4]++;
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException failed) {
                        n[6]++;
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException unreadable) {
                n[6]++;
            }
        }
        for (long[] seen : links.values()) {
            // Every link is inside the tree: removing the tree frees the file.
            if (seen[0] >= seen[1]) n[1] += seen[2];
        }
        if (probe.handle == null) {
            return new Reading(n[0], null, false, probe.unavailable, n[2], n[3], 0, 0, 0);
        }
        if (n[6] > 0 && n[6] == n[2]) {
            return new Reading(n[0], null, false, "the filesystem holding " + top + " does not "
                    + "report a private size for any of its " + n[2] + " file(s)", n[2], n[3], 0,
                    n[5], n[6]);
        }
        String reason = n[6] == 0 ? null : n[6] + " file(s) were not answered for; private_bytes "
                + "is a lower bound";
        return new Reading(n[0], n[1], true, reason, n[2], n[3], n[4], n[5], n[6]);
    }

    private static int linkCount(Path file) {
        try {
            Object value = Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
            return value instanceof Number number ? number.intValue() : 1;
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException unknown) {
            return 1;
        }
    }

    /**
     * {@code getattrlist(path, {ATTR_CMN_RETURNED_ATTRS, forkattr = ATTR_CMNEXT_PRIVATESIZE},
     * buf, size, FSOPT_NOFOLLOW | FSOPT_ATTR_CMN_EXTENDED)}, bound once per JVM.
     *
     * <p>The buffer comes back as a 4-byte length, the 20-byte
     * {@code attribute_set_t} of what was returned, then the {@code off_t}.
     * A volume that does not know the attribute leaves its bit clear, which is
     * read here as "no answer" and never as zero.
     */
    private static final class PrivateSize {
        private static final int ATTR_BIT_MAP_COUNT = 5;
        private static final int ATTR_CMN_RETURNED_ATTRS = 0x80000000;
        private static final int ATTR_CMNEXT_PRIVATESIZE = 0x00000008;
        private static final int FSOPT_NOFOLLOW = 0x00000001;
        private static final int FSOPT_ATTR_CMN_EXTENDED = 0x00000020;
        private static final int PATH_BYTES = 4096;

        private static volatile PrivateSize instance;

        final MethodHandle handle;
        final String unavailable;
        /** Segments allocated once and reused: the arena lives as long as the JVM. */
        private final Object attrList;
        private final Object pathSegment;
        private final Object outSegment;
        private final ByteBuffer pathBuffer;
        private final ByteBuffer outBuffer;

        private PrivateSize(MethodHandle handle, String unavailable, Object attrList,
                            Object pathSegment, ByteBuffer pathBuffer,
                            Object outSegment, ByteBuffer outBuffer) {
            this.handle = handle;
            this.unavailable = unavailable;
            this.attrList = attrList;
            this.pathSegment = pathSegment;
            this.pathBuffer = pathBuffer;
            this.outSegment = outSegment;
            this.outBuffer = outBuffer;
        }

        static PrivateSize get() {
            PrivateSize local = instance;
            if (local == null) {
                synchronized (PrivateSize.class) {
                    if (instance == null) instance = bind();
                    local = instance;
                }
            }
            return local;
        }

        private static PrivateSize none(String why) {
            return new PrivateSize(null, why, null, null, null, null, null);
        }

        private static PrivateSize bind() {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (!os.contains("mac")) {
                return none("no private-size instrument on " + System.getProperty("os.name")
                        + ": the per-file private size is read with getattrlist(2), which is "
                        + "macOS only");
            }
            try {
                Class<?> linkerType = Class.forName("java.lang.foreign.Linker");
                Class<?> segment = Class.forName("java.lang.foreign.MemorySegment");
                Class<?> layout = Class.forName("java.lang.foreign.MemoryLayout");
                Class<?> descriptor = Class.forName("java.lang.foreign.FunctionDescriptor");
                Class<?> values = Class.forName("java.lang.foreign.ValueLayout");
                Class<?> lookupType = Class.forName("java.lang.foreign.SymbolLookup");
                Class<?> options = Class.forName("[Ljava.lang.foreign.Linker$Option;");
                Object linker = linkerType.getMethod("nativeLinker").invoke(null);
                Object lookup = linkerType.getMethod("defaultLookup").invoke(linker);
                Optional<?> symbol = (Optional<?>) lookupType.getMethod("find", String.class)
                        .invoke(lookup, "getattrlist");
                if (symbol.isEmpty()) return none("this platform's C library has no getattrlist");
                Object intLayout = values.getField("JAVA_INT").get(null);
                Object longLayout = values.getField("JAVA_LONG").get(null);
                Object address = values.getField("ADDRESS").get(null);
                Object args = Array.newInstance(layout, 5);
                Array.set(args, 0, address);
                Array.set(args, 1, address);
                Array.set(args, 2, address);
                Array.set(args, 3, longLayout);
                Array.set(args, 4, intLayout);
                Object function = descriptor.getMethod("of", layout, args.getClass())
                        .invoke(null, intLayout, args);
                MethodHandle bound = (MethodHandle) linkerType
                        .getMethod("downcallHandle", segment, descriptor, options)
                        .invoke(linker, symbol.get(), function,
                                Array.newInstance(options.getComponentType(), 0));
                Object arena = Class.forName("java.lang.foreign.Arena").getMethod("ofAuto").invoke(null);
                Method allocate = Class.forName("java.lang.foreign.SegmentAllocator")
                        .getMethod("allocate", long.class);
                Method asByteBuffer = segment.getMethod("asByteBuffer");
                Object attrList = allocate.invoke(arena, 24L);
                ByteBuffer list = ((ByteBuffer) asByteBuffer.invoke(attrList)).order(ByteOrder.nativeOrder());
                list.putShort(0, (short) ATTR_BIT_MAP_COUNT);
                list.putInt(4, ATTR_CMN_RETURNED_ATTRS);
                list.putInt(20, ATTR_CMNEXT_PRIVATESIZE);
                Object pathSegment = allocate.invoke(arena, (long) PATH_BYTES);
                Object outSegment = allocate.invoke(arena, 64L);
                return new PrivateSize(bound, null, attrList,
                        pathSegment, (ByteBuffer) asByteBuffer.invoke(pathSegment),
                        outSegment, ((ByteBuffer) asByteBuffer.invoke(outSegment))
                                .order(ByteOrder.nativeOrder()));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Throwable cause = unavailable.getCause() == null ? unavailable : unavailable.getCause();
                return none("java.lang.foreign could not bind getattrlist on this JDK ("
                        + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")");
            }
        }

        /** The file's private bytes, or -1 when the filesystem gave no answer. */
        synchronized long privateSize(Path file) {
            try {
                byte[] name = (file.toAbsolutePath() + "\0").getBytes(StandardCharsets.UTF_8);
                if (name.length > PATH_BYTES) return -1;
                pathBuffer.clear();
                pathBuffer.put(name);
                outBuffer.putInt(4 + 16, 0);
                int rc = (int) handle.invokeWithArguments(pathSegment, attrList, outSegment, 64L,
                        FSOPT_NOFOLLOW | FSOPT_ATTR_CMN_EXTENDED);
                if (rc != 0) return -1;
                // attribute_set_t: commonattr, volattr, dirattr, fileattr, forkattr.
                if ((outBuffer.getInt(4 + 16) & ATTR_CMNEXT_PRIVATESIZE) == 0) return -1;
                return outBuffer.getLong(24);
            } catch (Throwable failed) {
                return -1;
            }
        }
    }
}
