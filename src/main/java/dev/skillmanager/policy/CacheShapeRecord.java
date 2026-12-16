package dev.skillmanager.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The shape each cache class of a home was last MADE to match: the model's
 * {@code shaped[h][c]} ({@code CacheInternal}), written down (MRC-11, #474).
 *
 * <p>A description says what a class resolves to. This says what the disk was
 * last made to be, by the two commands that shape a home: {@code home clone}
 * and {@code cache apply}. The two differ between a {@code cache set} and the
 * {@code cache apply} that follows it, and that gap is what
 * {@code cache describe} shows and {@code skt status} points at.
 *
 * <p>It is also how a declared link is told from a leak without resolving the
 * description again: a class tree that is a symbolic link is declared when this
 * record lists it among the links placed for a class shaped {@code link}, and
 * it names that path in the home's parent ({@link CacheShape#links}). So a link stays declared after
 * {@code cache set <class> private}, until {@code cache apply} removes it
 * (MRC-8-DF-02).
 *
 * <p>The record holds no absolute path: the parent is the one
 * {@code home.provenance.json} names, so the record never makes a home name
 * another, and {@code home verify} has nothing to find in it.
 *
 * <p>The file is {@value #FILE} under the home. {@code home clone} does not
 * carry {@code cache/} content that belongs to no class, so a copy never
 * inherits its parent's record; the clone writes the copy's own. A home with no
 * record (one made before this file existed, or the operator root) is not
 * wrong: readers fall back to what the disk and the description say.
 */
public final class CacheShapeRecord {

    /** Home-relative path of the record. */
    public static final String FILE = "cache/applied-shape.json";

    public static final int SCHEMA = 1;

    /**
     * The {@code mode} written for a class whose holdings are not one mode:
     * the {@code repos} class of a home whose repositories are held
     * differently, each by its own manifest (review of #505, R3). The record
     * then claims no single mode; each repository's holding is what
     * {@code cache describe} and {@code cache report} list.
     */
    public static final String MIXED = "mixed";

    private static final ObjectMapper JSON =
            new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /**
     * One class's applied shape.
     *
     * @param mode        the mode the class was shaped to; null when it was
     *                    shaped per repository and the holdings differ ({@link #MIXED})
     * @param layer       the layer that decided it then (wire name), or null
     * @param by          {@code home clone} or {@code cache apply}
     * @param at          when
     * @param links       for {@code link}: the trees that are links, home-relative
     * @param absentLinks for {@code link}: trees declared a link that the parent does not hold
     * @param keptPrivate for {@code shared}: trees left private, each {@code path: reason}
     */
    public record Applied(Mode mode, String layer, String by, String at,
                          List<String> links, List<String> absentLinks, List<String> keptPrivate) {
        public Applied {
            links = links == null ? List.of() : List.copyOf(links);
            absentLinks = absentLinks == null ? List.of() : List.copyOf(absentLinks);
            keptPrivate = keptPrivate == null ? List.of() : List.copyOf(keptPrivate);
        }

        public static Applied of(Mode mode, String layer, String by) {
            return new Applied(mode, layer, by, Instant.now().toString(),
                    List.of(), List.of(), List.of());
        }

        /** The class was shaped per repository, and the repositories are held in different modes. */
        public static Applied perRepository(String by) {
            return new Applied(null, null, by, Instant.now().toString(), List.of(), List.of(), List.of());
        }

        /** True when the record claims no single mode ({@link #MIXED}). */
        public boolean perRepository() {
            return mode == null;
        }

        /** The mode's wire name, or {@link #MIXED}. */
        public String modeWire() {
            return mode == null ? MIXED : mode.wire();
        }

        public Applied withLinks(List<String> placed, List<String> absent) {
            return new Applied(mode, layer, by, at, placed, absent, keptPrivate);
        }

        public Applied withKeptPrivate(List<String> kept) {
            return new Applied(mode, layer, by, at, links, absentLinks, kept);
        }

        /** Whether this says the same thing as {@code other}, the timestamp aside. */
        public boolean sameShape(Applied other) {
            return other != null && mode == other.mode
                    && java.util.Objects.equals(layer, other.layer)
                    && links.equals(other.links) && absentLinks.equals(other.absentLinks)
                    && keptPrivate.equals(other.keptPrivate);
        }
    }

    private final Map<CacheClass, Applied> classes;

    private CacheShapeRecord(Map<CacheClass, Applied> classes) {
        this.classes = classes;
    }

    public static CacheShapeRecord empty() {
        return new CacheShapeRecord(new EnumMap<>(CacheClass.class));
    }

    /** The home's record; empty when the home has none or it cannot be read. */
    @SuppressWarnings("unchecked")
    public static CacheShapeRecord read(SkillStore store) {
        CacheShapeRecord out = empty();
        Path file = store.root().resolve(FILE);
        if (!Files.isRegularFile(file)) return out;
        Map<String, Object> doc;
        try {
            doc = JSON.readValue(file.toFile(), Map.class);
        } catch (IOException | RuntimeException unreadable) {
            return out;
        }
        if (!(doc.get("classes") instanceof Map<?, ?> rows)) return out;
        for (Map.Entry<?, ?> row : rows.entrySet()) {
            CacheClass cls = CacheClass.parse(String.valueOf(row.getKey()));
            if (cls == null || !(row.getValue() instanceof Map<?, ?> raw)) continue;
            Map<String, Object> value = (Map<String, Object>) raw;
            String wire = String.valueOf(value.get("mode"));
            Mode mode = Mode.parse(wire);
            if (mode == null && !MIXED.equals(wire)) continue;
            out.classes.put(cls, new Applied(mode, (String) value.get("layer"),
                    (String) value.get("by"), (String) value.get("applied_at"),
                    strings(value.get("links")),
                    strings(value.get("absent_links")), strings(value.get("kept_private"))));
        }
        return out;
    }

    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) for (Object each : list) out.add(String.valueOf(each));
        return out;
    }

    /** What the class was last shaped to, or null when nothing recorded it. */
    public Applied get(CacheClass cls) {
        return classes.get(cls);
    }

    public boolean isEmpty() {
        return classes.isEmpty();
    }

    public CacheShapeRecord with(CacheClass cls, Applied applied) {
        classes.put(cls, applied);
        return this;
    }

    /** Write the record, atomically. */
    public void write(SkillStore store) throws IOException {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        Map<String, Object> rows = new LinkedHashMap<>();
        for (CacheClass cls : CacheClass.values()) {
            Applied applied = classes.get(cls);
            if (applied == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mode", applied.modeWire());
            row.put("layer", applied.layer());
            row.put("by", applied.by());
            row.put("applied_at", applied.at());
            row.put("links", applied.links());
            row.put("absent_links", applied.absentLinks());
            row.put("kept_private", applied.keptPrivate());
            rows.put(cls.wire(), row);
        }
        doc.put("classes", rows);
        Path file = store.root().resolve(FILE);
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + System.nanoTime());
        JSON.writeValue(temp.toFile(), doc);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException plain) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
