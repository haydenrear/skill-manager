package dev.skillmanager.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * Reads and writes per-unit metadata under {@code installed/<name>.json}.
 * Replaces {@code SkillSourceStore}; the on-disk JSON shape is unchanged
 * for legacy fields and gains an optional {@code unitKind} field that
 * defaults to {@code "SKILL"} when absent.
 *
 * <p>The directory move from {@code sources/} → {@code installed/} is
 * handled by {@link #migrateFromLegacy(SkillStore)}, called from
 * {@link dev.skillmanager.lifecycle.SkillReconciler} on startup. It is
 * idempotent: subsequent runs find no legacy files and exit cleanly.
 */
public final class UnitStore {

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private final SkillStore store;

    public UnitStore(SkillStore store) {
        this.store = store;
    }

    public Path file(String unitName) {
        return store.installedDir().resolve(unitName + ".json");
    }

    public void write(InstalledUnit unit) throws IOException {
        // A mono-repo member is recorded at installed/<repo>/<unit>.json
        // (MRC-10): its name is `<repo>/<unit>`, so the file is one level down.
        // MRC-25 (MRC-24-DF-08): a mono-repo's record and a unit's of the same
        // name are one file. Never let a unit's record replace the repository's:
        // that leaves its checkout and members with nothing that says they exist.
        if (unit.unitKind() != dev.skillmanager.model.UnitKind.REPO) {
            // Review R2: a record that exists but cannot be read cannot say it
            // is not the mono-repo's; read() would call it absent.
            Optional<InstalledUnit> existing = readKnown(unit.name());
            if (existing.isPresent() && existing.get().unitKind() == dev.skillmanager.model.UnitKind.REPO) {
                throw new IOException("refusing to record " + unit.unitKind() + " '" + unit.name()
                        + "': " + file(unit.name()) + " is the record of the installed mono-repo '"
                        + unit.name() + "', and a unit and a mono-repo cannot share a name");
            }
        }
        Fs.ensureDir(file(unit.name()).getParent());
        JSON.writerWithDefaultPrettyPrinter().writeValue(file(unit.name()).toFile(), unit);
    }

    /**
     * As {@link #read}, except that a record file that exists and cannot be
     * read is an {@link IOException} ("cannot be read"), not absence. For a
     * caller that would overwrite or replace what the file holds (MRC-25,
     * review R2).
     */
    public Optional<InstalledUnit> readKnown(String unitName) throws IOException {
        Path f = file(unitName);
        if (!Files.exists(f, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        try {
            return Optional.of(JSON.readValue(f.toFile(), InstalledUnit.class));
        } catch (IOException e) {
            throw new IOException(f + " exists and cannot be read (" + e.getMessage().lines().findFirst()
                    .orElse("") + "), so whether it is an installed mono-repo's record cannot be told; "
                    + "nothing was written. Repair or move the file, then retry", e);
        }
    }

    public Optional<InstalledUnit> read(String unitName) {
        Path f = file(unitName);
        if (!Files.isRegularFile(f)) return Optional.empty();
        try {
            return Optional.of(JSON.readValue(f.toFile(), InstalledUnit.class));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /**
     * Find the live installed unit whose persisted source provenance matches
     * {@code expectedOrigin}. Direct-git coordinates name repositories rather
     * than units, so their repository basename cannot be used as the installed
     * unit name.
     *
     * <p>An ambiguous origin is rejected instead of selecting whichever unit
     * happens to sort first. A repository-root coordinate is expected to
     * resolve to one installable root unit.
     */
    public Optional<String> findInstalledNameByOrigin(String expectedOrigin) throws IOException {
        return findInstalledNameByOrigin(expectedOrigin, null);
    }

    /**
     * {@link #findInstalledNameByOrigin(String)} for a coordinate that may name
     * a directory inside the repository (MRC-6).
     *
     * <p>A repository is no longer one unit, so the origin alone stopped being
     * a key: the unit installed from {@code <origin>#:a} and the one from
     * {@code <origin>#:b} share it. The record's subpath has to match the
     * coordinate's, a root coordinate ({@code subpath} null) matching a unit
     * recorded at the root.
     *
     * <p>One fallback, for a coordinate that names the repository and a unit
     * the fetcher FOUND below its root by walking: the coordinate carries no
     * subpath and the record does. When no unit is recorded at the root and
     * exactly one is recorded below it, that one is the answer. Several below
     * it is no answer rather than an error: the coordinate does not say which.
     */
    public Optional<String> findInstalledNameByOrigin(String expectedOrigin, String subpath)
            throws IOException {
        if (expectedOrigin == null || expectedOrigin.isBlank()) return Optional.empty();
        String wanted = dev.skillmanager.model.Coord.normalizeSubpath(subpath);
        String match = null;
        java.util.Set<String> below = new java.util.LinkedHashSet<>();
        for (var unit : store.listInstalledUnits().units()) {
            Optional<InstalledUnit> record = read(unit.name());
            if (record.isEmpty() || !sameOrigin(expectedOrigin, record.get().origin())) continue;
            if (!java.util.Objects.equals(wanted, record.get().subpath())) {
                below.add(unit.name());
                continue;
            }
            if (match != null && !match.equals(unit.name())) {
                throw new IOException("multiple installed units share origin "
                        + expectedOrigin + (wanted == null ? "" : "#:" + wanted)
                        + ": " + match + ", " + unit.name());
            }
            match = unit.name();
        }
        if (match == null && wanted == null && below.size() == 1) {
            String only = below.iterator().next();
            // Review of #483 (n 2): the fallback is for a unit the fetcher
            // found by walking, which it does only when the repository's root
            // holds no unit. When the repository on disk shows a unit (or a
            // mono-repo) at its root, the root coordinate names THAT unit,
            // which is not installed.
            if (rootHoldsAUnit(only)) return Optional.empty();
            return Optional.of(only);
        }
        return Optional.ofNullable(match);
    }

    private boolean rootHoldsAUnit(String name) {
        Optional<InstalledUnit> record = read(name);
        if (record.isEmpty()) return false;
        Optional<UnitRepo.Location> loc = UnitRepo.of(store, record.get());
        if (loc.isEmpty() || !loc.get().below()) return false;
        Path root = loc.get().root();
        if (!Files.isDirectory(root)) return false;
        return dev.skillmanager.store.Fetcher.holdsUnit(root)
                || dev.skillmanager.model.MonoRepoParser.looksLikeMonoRepo(root);
    }

    public static boolean sameOrigin(String expected, String actual) {
        if (expected == null || expected.isBlank() || actual == null || actual.isBlank()) return false;
        return normalizeOrigin(expected).equals(normalizeOrigin(actual));
    }

    private static String normalizeOrigin(String origin) {
        return UnitRepo.identity(origin);
    }

    public void delete(String unitName) throws IOException {
        Path f = file(unitName);
        if (Files.exists(f)) Files.delete(f);
    }

    public void addError(String unitName, InstalledUnit.ErrorKind kind, String message) throws IOException {
        Optional<InstalledUnit> cur = read(unitName);
        if (cur.isEmpty()) return;
        write(cur.get().withErrorAdded(new InstalledUnit.UnitError(kind, message, nowIso())));
    }

    public void clearError(String unitName, InstalledUnit.ErrorKind kind) throws IOException {
        Optional<InstalledUnit> cur = read(unitName);
        if (cur.isEmpty() || !cur.get().hasError(kind)) return;
        write(cur.get().withErrorRemoved(kind));
    }

    public static String nowIso() {
        return OffsetDateTime.now(ZoneOffset.UTC).toString();
    }

    // ----------------------------------------------------------- migration

    /**
     * One-time migration: copy every {@code <root>/sources/<name>.json}
     * into {@code <root>/installed/<name>.json} (preserving content
     * verbatim — Jackson re-parses each record and writes it back, so
     * any legacy field absent from {@link InstalledUnit} is dropped and
     * the new {@code unitKind} field is added with default {@link
     * dev.skillmanager.model.UnitKind#SKILL}). Source files are deleted
     * after a successful copy. If the legacy directory doesn't exist or
     * is empty, the call is a no-op. Idempotent.
     *
     * @return number of files migrated this call (0 on subsequent runs).
     */
    public static int migrateFromLegacy(SkillStore store) {
        Path legacy = store.root().resolve("sources");
        if (!Files.isDirectory(legacy)) return 0;
        int moved = 0;
        try {
            Fs.ensureDir(store.installedDir());
        } catch (IOException e) {
            Log.warn("could not create installed/ for migration: %s", e.getMessage());
            return 0;
        }
        try (DirectoryStream<Path> dir = Files.newDirectoryStream(legacy, "*.json")) {
            for (Path src : dir) {
                Path target = store.installedDir().resolve(src.getFileName());
                if (Files.exists(target)) {
                    // Already migrated for this unit; drop the legacy file
                    // so we don't keep finding it.
                    try { Files.delete(src); } catch (IOException ignored) {}
                    continue;
                }
                try {
                    InstalledUnit unit = JSON.readValue(src.toFile(), InstalledUnit.class);
                    JSON.writerWithDefaultPrettyPrinter().writeValue(target.toFile(), unit);
                    Files.delete(src);
                    moved++;
                    Log.info("migrated installed-unit record: %s", src.getFileName());
                } catch (IOException e) {
                    Log.warn("failed to migrate %s: %s", src.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            Log.warn("could not list legacy sources/ directory: %s", e.getMessage());
        }
        // Best-effort cleanup of an empty legacy dir.
        try {
            if (Files.isDirectory(legacy) && !Files.list(legacy).findAny().isPresent()) {
                Files.delete(legacy);
            }
        } catch (IOException ignored) {}
        return moved;
    }
}
