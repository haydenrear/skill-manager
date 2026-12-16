package dev.skillmanager.model;

import dev.skillmanager.policy.CacheDescription;
import org.tomlj.TomlTable;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A parsed {@code skill-manager-repo.toml}: what a repository says about
 * itself when it declares itself a mono-repo (MRC-10, #473).
 *
 * <pre>
 * [repo]
 * name = "hello-mono-repo"
 * version = "0.1.0"
 * description = "..."
 * members = ["skills/*", "plugins/*"]   # listed paths or ONE-LEVEL globs
 *
 * [[source]]                            # built source, zero or more
 * path = "cli"
 * language = "python"                   # optional
 *
 * [cache]                               # optional: MRC-5's table, the mono-repo layer
 * [build]                               # MRC-13; kept, not read here
 * [agent]                               # MRC-14; kept, not read here
 * </pre>
 *
 * <p>The repository has ONE version: this manifest's, at the checked-out
 * commit. Members do not version or pin apart from it.
 *
 * <p>Tables this ticket does not read are not refused. They are kept in
 * {@link #tables} so the tickets that own them read the same parse.
 *
 * @param name        the repository's name: the first half of {@code <repo>/<unit>}
 * @param version     the repository's one version
 * @param description free text, may be null
 * @param members     the member patterns exactly as written
 * @param sources     the built-source roots
 * @param cache       the {@code [cache]} table; {@link CacheDescription#EMPTY} when absent
 * @param tables      every top-level table of the file by name, {@code repo},
 *                    {@code cache}, {@code build} and {@code agent} included
 * @param manifestPath the file this was read from
 */
public record MonoRepoManifest(
        String name,
        String version,
        String description,
        List<String> members,
        List<SourceRoot> sources,
        CacheDescription cache,
        Map<String, TomlTable> tables,
        Path manifestPath) {

    public MonoRepoManifest {
        members = members == null ? List.of() : List.copyOf(members);
        sources = sources == null ? List.of() : List.copyOf(sources);
        cache = cache == null ? CacheDescription.EMPTY : cache;
        tables = tables == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(tables));
    }

    /**
     * One built-source root.
     *
     * @param path     {@code '/'}-separated, relative to the repository root
     * @param language what is built there, as the manifest says it; may be null
     * @param name     a label; defaults to {@code path}
     */
    public record SourceRoot(String path, String language, String name) {}

    /**
     * One member: a listed directory holding a unit manifest.
     *
     * @param name the unit's own name, the second half of {@code <repo>/<unit>}
     * @param kind which kind of unit the directory holds
     * @param path {@code '/'}-separated, relative to the repository root
     */
    public record Member(String name, UnitKind kind, String path) {}

    /** A top-level table this ticket does not interpret ({@code build}, {@code agent}, ...). */
    public Optional<TomlTable> table(String tableName) {
        return Optional.ofNullable(tables.get(tableName));
    }

    /** The repository root: the directory holding the manifest. */
    public Path root() {
        return manifestPath == null ? null : manifestPath.getParent();
    }

    /**
     * The mono-repo layer as a home resolves it. The {@code repos} class
     * defaults to {@code shared} for a mono-repo (a child home takes a git
     * worktree of the primary clone), while the built-in profile {@code full}
     * says {@code private}; the default is therefore stated HERE, at the
     * mono-repo layer, so {@code cache describe} names the layer that decided
     * it. A manifest that names {@code repos} itself is left as written.
     */
    public CacheDescription cacheForHome() {
        CacheDescription out = cache.mode(CacheDescription.CacheClass.REPOS) != null ? cache
                : cache.withClass(CacheDescription.CacheClass.REPOS, CacheDescription.Mode.SHARED);
        // MRC-13 (#476): a mono-repo with a [build] table has a build runner,
        // and the runner's output store is a cache directory of the
        // repository whether or not the manifest writes it down. Stated here,
        // at the mono-repo layer, with the default `shared`; a manifest,
        // project or home that declares the same name decides instead.
        if (tables.containsKey("build") && out.dir(RUNNER_STORE_DIR) == null) {
            java.util.List<CacheDescription.Dir> dirs = new java.util.ArrayList<>(out.dirs());
            dirs.add(new CacheDescription.Dir(RUNNER_STORE_DIR, RUNNER_STORE_PATH,
                    CacheDescription.Mode.SHARED, Map.of()));
            out = new CacheDescription(out.use(), out.classes(), out.profiles(), dirs, out.origin());
        }
        return out;
    }

    /** Name of the built-in cache directory that is the build runner's output store. */
    public static final String RUNNER_STORE_DIR = "moon-store";

    /** Where the runner keeps it in a checkout. */
    public static final String RUNNER_STORE_PATH = ".moon/cache";
}
