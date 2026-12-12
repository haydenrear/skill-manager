package dev.skillmanager.source;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import dev.skillmanager.model.UnitKind;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-unit metadata persisted to {@code $SKILL_MANAGER_HOME/installed/<name>.json}.
 * Records where a unit was installed from, what version landed, and any
 * outstanding errors the reconciler has surfaced.
 *
 * <p>Replaces the legacy {@code SkillSource}. Adds a {@link UnitKind}
 * ({@link #unitKind()}) so plugin and skill installs share one record
 * shape; legacy records (no {@code unitKind} field on disk)
 * deserialize as {@link UnitKind#SKILL}.
 *
 * <p>The pre-existing {@link #kind()} accessor — naming the
 * <em>storage transport</em> ({@link Kind#GIT} / {@link Kind#LOCAL_DIR}
 * / {@link Kind#UNKNOWN}) — keeps its meaning unchanged so the
 * dozens of callers reading it don't have to migrate. The new SKILL /
 * PLUGIN distinction lives on {@link #unitKind()}.
 *
 * <p>Migration from {@code sources/<name>.json} → {@code installed/<name>.json}
 * runs automatically on the next {@link dev.skillmanager.lifecycle.SkillReconciler}
 * pass after upgrade — see {@link UnitStore#migrateFromLegacy}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record InstalledUnit(
        String name,
        String version,
        Kind kind,
        /**
         * Where the install came from — drives sync/upgrade routing.
         * {@link InstallSource#REGISTRY} → server is the source of truth for
         * version + git_sha. {@link InstallSource#GIT} / {@link
         * InstallSource#LOCAL_FILE} → git remote (origin) is the source.
         */
        InstallSource installSource,
        String origin,
        String gitHash,
        /** Branch / tag the install tracks for {@code sync --git-latest}; null when sha-detached. */
        String gitRef,
        String installedAt,
        List<UnitError> errors,
        /**
         * Plugin vs. skill. Defaults to {@link UnitKind#SKILL} for legacy
         * records that predate this field. Set to {@link UnitKind#PLUGIN}
         * by plugin installs (ticket 08+).
         */
        UnitKind unitKind,
        /**
         * The identity of the git repository this unit was installed from a
         * SUBDIRECTORY of (MRC-6, #469): its origin with the spelling noise
         * removed, see {@link UnitRepo#identity}. Written only together with
         * {@link #subpath}; absent for a unit that is its repository's root,
         * so a record of such a unit is byte-for-byte what it was before this
         * field existed. Ask {@link #repositoryIdentity()} for the identity of
         * either kind of unit.
         */
        String repository,
        /**
         * Where in {@link #repository} the unit lives: {@code '/'}-separated,
         * relative to the repository root. Absent for a unit that is its
         * repository's root, and for every record written before MRC-6.
         */
        String subpath,
        /**
         * Where the checkout of a MONO-REPO is, on the repository's own record
         * ({@link #unitKind} {@link UnitKind#REPO}; MRC-10, #473). Absent on
         * every other record. A PLACE, never an absolute path, so the record
         * means the same thing in a home that was cloned from this one:
         * <ul>
         *   <li>absent or {@code "home"}: {@code <home>/repos/<name>}, which
         *       is the primary clone, a git worktree of it, or a private
         *       clone;</li>
         *   <li>{@code "project"}: the directory that holds this home. The
         *       project IS the mono-repo and no home holds a copy;</li>
         *   <li>{@code "link"}: no checkout here; the nearest ancestor home's
         *       is read, and never written.</li>
         * </ul>
         * Ask {@code MonoRepos.checkout} for the directory.
         */
        String checkout
) {
    public InstalledUnit {
        errors = errors == null ? new ArrayList<>() : new ArrayList<>(errors);
        if (unitKind == null) unitKind = UnitKind.SKILL;
        subpath = dev.skillmanager.model.Coord.normalizeSubpath(subpath);
        if (repository != null && repository.isBlank()) repository = null;
        if (checkout != null && (checkout.isBlank() || checkout.equals("home"))) checkout = null;
    }

    /** Every record that is not a mono-repo's own: no checkout placement. */
    public InstalledUnit(String name, String version, Kind kind, InstallSource installSource,
                         String origin, String gitHash, String gitRef, String installedAt,
                         List<UnitError> errors, UnitKind unitKind, String repository, String subpath) {
        this(name, version, kind, installSource, origin, gitHash, gitRef, installedAt, errors,
                unitKind, repository, subpath, null);
    }

    /** A unit that is its repository's root, or is not git-tracked: the shape before MRC-6. */
    public InstalledUnit(String name, String version, Kind kind, InstallSource installSource,
                         String origin, String gitHash, String gitRef, String installedAt,
                         List<UnitError> errors, UnitKind unitKind) {
        this(name, version, kind, installSource, origin, gitHash, gitRef, installedAt, errors,
                unitKind, null, null, null);
    }

    /** Storage transport — how the unit's bytes landed on disk. */
    public enum Kind { GIT, LOCAL_DIR, UNKNOWN }

    public enum InstallSource {
        /** {@code install <name>[@version]} via the skill registry. */
        REGISTRY,
        /** {@code install github:user/repo} or git+/ssh git URL. */
        GIT,
        /** {@code install file:<path>} or {@code install ./path}. */
        LOCAL_FILE,
        /** Pre-tracking install — onboarded by the reconciler. */
        UNKNOWN
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UnitError(ErrorKind kind, String message, String firstSeenAt) {}

    public enum ErrorKind {
        /** Gateway didn't respond — MCP register / unregister couldn't run. */
        GATEWAY_UNAVAILABLE,
        /** {@link dev.skillmanager.mcp.McpWriter#registerAll} reported an error for an MCP dep. */
        MCP_REGISTRATION_FAILED,
        /** Sync left UU files in the working tree (3-way merge or stash-pop conflict). */
        MERGE_CONFLICT,
        /** Git-tracked but no origin remote — sync/upgrade has nothing to fetch from. */
        NO_GIT_REMOTE,
        /** Unit has no .git/ in the store — can't sync or upgrade until reinstalled from a git source. */
        NEEDS_GIT_MIGRATION,
        /**
         * LEGACY (#427): recorded when the registry server was unreachable.
         * Nothing records it any more; kept so a record written before the
         * server was removed still parses, and cleared on the next validation.
         */
        REGISTRY_UNAVAILABLE,
        /** A specific agent's symlink/copy of this unit failed — message carries the agent id. */
        AGENT_SYNC_FAILED,
        /**
         * A harness CLI ({@code claude}, {@code codex}) needed to register
         * a plugin with its harness was not on PATH. Plugin lands on disk +
         * in the skill-manager marketplace, but the harness can't see it
         * until the user installs the CLI. Self-clears on next sync once
         * the binary is reachable. Message carries the missing binary
         * name(s) and the suggested install command.
         */
        HARNESS_CLI_UNAVAILABLE,
        /**
         * LEGACY (#427): recorded when the registry refused cached
         * credentials. Nothing records it any more; kept so an older record
         * still parses, and cleared on the next validation.
         */
        AUTHENTICATION_NEEDED,
        /**
         * One of this unit's transitive {@code skill_references} (or
         * {@code references} on a plugin) could not be resolved
         * end-to-end — git clone refused (auth, repo not found,
         * network), a {@code file:} target was missing, or the
         * reference was a bare name with nothing to resolve it. Recorded against the
         * <em>parent</em> unit (the one that declared the ref) so the
         * breadcrumb survives in {@code skill-manager list} and the
         * closing report; the failing transitive itself never makes
         * it into the store, so there's no record there to attach to.
         *
         * <p>Self-clears on the next pass where every ref resolves.
         * Message carries the failing coord + the underlying cause,
         * so the operator can re-run the right fix (configure git
         * credentials, restore a deleted local dep, etc.) without
         * digging through logs.
         */
        TRANSITIVE_RESOLVE_FAILED,
        /**
         * One or more registered skill projects that claim this unit could
         * not be refreshed after a parent-home sync. Sync records this on
         * the parent unit and keeps going so other project realizations still
         * get a chance to rebuild.
         */
        PROJECT_SYNC_FAILED
    }

    @JsonIgnore
    public boolean isGit() {
        return kind == Kind.GIT && gitHash != null && !gitHash.isBlank();
    }

    /**
     * True when the unit lives BELOW the root of the git repository it came
     * from. Its unit directory is then a plain copy of that subdirectory with
     * no {@code .git} of its own, and every git question about it is asked of
     * {@link UnitRepo#of} instead.
     */
    @JsonIgnore
    public boolean isSubpathInstall() {
        return kind == Kind.GIT && subpath != null;
    }

    /**
     * The identity of the repository this unit came from, for a unit at its
     * repository's root as well as one below it; null when the record names no
     * git origin. For a record written before MRC-6 this is derived from
     * {@link #origin}, which is what "reads unchanged" means here.
     */
    @JsonIgnore
    public String repositoryIdentity() {
        if (repository != null) return repository;
        return kind == Kind.GIT ? UnitRepo.identity(origin) : null;
    }

    @JsonIgnore
    public boolean hasErrors() {
        return errors != null && !errors.isEmpty();
    }

    @JsonIgnore
    public boolean hasError(ErrorKind k) {
        if (errors == null) return false;
        for (UnitError e : errors) if (e.kind() == k) return true;
        return false;
    }

    public InstalledUnit withErrorAdded(UnitError e) {
        List<UnitError> next = new ArrayList<>(errors == null ? List.of() : errors);
        next.removeIf(existing -> existing.kind() == e.kind());
        next.add(e);
        return new InstalledUnit(name, version, kind, installSource, origin, gitHash, gitRef, installedAt, next, unitKind, repository, subpath, checkout);
    }

    public InstalledUnit withErrorRemoved(ErrorKind k) {
        List<UnitError> next = new ArrayList<>(errors == null ? List.of() : errors);
        next.removeIf(existing -> existing.kind() == k);
        return new InstalledUnit(name, version, kind, installSource, origin, gitHash, gitRef, installedAt, next, unitKind, repository, subpath, checkout);
    }

    public InstalledUnit withGitMoved(String newHash, String at) {
        return new InstalledUnit(name, version, kind, installSource, origin, newHash, gitRef, at, errors, unitKind, repository, subpath, checkout);
    }

    /** The same record describing a checkout whose manifest says {@code newVersion}. */
    public InstalledUnit withVersion(String newVersion) {
        return new InstalledUnit(name, newVersion, kind, installSource, origin, gitHash, gitRef, installedAt, errors, unitKind, repository, subpath, checkout);
    }
}
