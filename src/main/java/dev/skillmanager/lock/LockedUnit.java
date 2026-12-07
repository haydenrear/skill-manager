package dev.skillmanager.lock;

import dev.skillmanager.model.UnitKind;
import dev.skillmanager.source.InstalledUnit;

/**
 * One row in {@code units.lock.toml}. Captures the resolved identity of an
 * installed unit so {@code sync --lock} can reproduce a vendored install
 * set byte-for-byte.
 *
 * <p>The shape mirrors {@link InstalledUnit} but trims to just the fields
 * needed to reproduce: name, kind, version, where it came from, and the
 * resolved sha (for git-tracked sources) — no errors list, no install
 * timestamp. Resolution-time facts only; runtime drift lives in
 * {@code installed/<name>.json}.
 *
 * <p>{@code origin} is the git remote URL (or, for a legacy REGISTRY
 * install recorded before #427 removed the registry, the registry URL —
 * empty when the installer didn't capture one). {@code ref} is the install-time branch
 * or tag the user pinned ({@code main}, {@code v1.2.3}, ...); null/empty
 * for sha-detached installs. {@code resolvedSha} is what's actually
 * checked out — for non-git sources (LOCAL_FILE / UNKNOWN) it's null.
 *
 * <p>{@code repository} and {@code subpath} (MRC-6, #469) are present only for
 * a unit installed from a SUBDIRECTORY of a git repository: the repository's
 * identity and the unit's path inside it. A row for any other unit carries
 * neither, so a lock written before they existed reads, and re-renders,
 * unchanged, and compares equal to the row the same install produces now.
 */
public record LockedUnit(
        String name,
        UnitKind kind,
        String version,
        InstalledUnit.InstallSource installSource,
        String origin,
        String ref,
        String resolvedSha,
        String repository,
        String subpath
) {
    /** A row for a unit that is its repository's root: the shape before MRC-6. */
    public LockedUnit(String name, UnitKind kind, String version,
                      InstalledUnit.InstallSource installSource, String origin, String ref,
                      String resolvedSha) {
        this(name, kind, version, installSource, origin, ref, resolvedSha, null, null);
    }

    public LockedUnit {
        subpath = dev.skillmanager.model.Coord.normalizeSubpath(subpath);
        if (repository != null && repository.isBlank()) repository = null;
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("LockedUnit.name must be non-empty");
        }
        if (kind == null) {
            throw new IllegalArgumentException("LockedUnit.kind must be non-null");
        }
        if (installSource == null) {
            installSource = InstalledUnit.InstallSource.UNKNOWN;
        }
    }

    /** Convert an {@link InstalledUnit} record to a lock row. */
    public static LockedUnit fromInstalled(InstalledUnit u) {
        return new LockedUnit(
                u.name(),
                u.unitKind(),
                u.version(),
                u.installSource(),
                u.origin(),
                u.gitRef(),
                u.gitHash(),
                u.repository(),
                u.subpath()
        );
    }
}
