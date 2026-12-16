package dev.skillmanager.effects;

import dev.skillmanager.lifecycle.BundledSkills;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitRepo;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.util.Log;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Walks a freshly-committed {@link ResolvedGraph} and writes
 * {@code sources/<name>.json} for every skill, capturing the git remote
 * (if any), HEAD hash, install ref, and the {@link
 * InstalledUnit.InstallSource} routing the user used. Per-skill failures
 * are logged but never propagate — provenance is best-effort.
 *
 * <h2>A unit found below a repository root (MRC-6, #469)</h2>
 *
 * <p>The unit directory is a copy of the unit's own files, so a unit that
 * lives in a subdirectory of the repository it was fetched from arrives in
 * the store without that repository's {@code .git}. It used to be recorded
 * {@code LOCAL_DIR} for that reason alone, and a {@code LOCAL_DIR} unit with
 * a git install source reads as {@code NEEDS_GIT_MIGRATION} on the next sync
 * and can be neither synced nor published (#333).
 *
 * <p>It is recorded {@code GIT} now, with the repository's identity and the
 * unit's path inside it, and the clone it was read out of is kept as its
 * checkout ({@link UnitRepo}). Whether the path was stated by the coordinate
 * ({@code #ref:path}) or found by the fetcher's walk makes no difference here:
 * both leave a staged repository with the unit below its root.
 */
public final class SourceProvenanceRecorder {

    private SourceProvenanceRecorder() {}

    public static void run(ResolvedGraph graph, EffectContext ctx) {
        UnitStore sources = ctx.sourceStore();
        String now = UnitStore.nowIso();
        for (ResolvedGraph.Resolved r : graph.resolved()) {
            try {
                // Kind-aware dir lookup — plugins live under plugins/<name>,
                // skills under skills/<name>. The pre-ticket-11 path always
                // hit skillDir, which left every plugin's installed-record
                // both inspecting the wrong dir for git/hash/ref AND
                // hard-coding {@code unitKind=SKILL}. The latter made the
                // RemoveUseCase (which reads {@code unitKind} from the
                // record) treat every plugin as a skill at uninstall time —
                // RemoveUnitFromStore then no-oped silently because
                // {@code skills/<plugin-name>} didn't exist.
                dev.skillmanager.model.UnitKind unitKind = r.unit().kind();
                Path unitDir = ctx.store().unitDir(r.name(), unitKind);
                InstalledUnit.Kind kind;
                String origin;
                String hash = null;
                String gitRef = null;
                String subpath = null;
                Optional<String> bundledUrl = bundledGithubUrl(r, ctx);
                Optional<StagedRepo> below = stagedRepoAbove(r);
                if (below.isPresent()) {
                    // From here on "the unit's repository" is the kept
                    // checkout, not the unit directory.
                    unitDir = UnitRepo.adopt(ctx.store(), r.name(), unitKind, below.get().root());
                    subpath = below.get().subpath();
                } else {
                    // Reinstalled from a repository root, or from no
                    // repository: an earlier subpath checkout describes nothing.
                    UnitRepo.discard(ctx.store(), r.name(), unitKind);
                }
                if (below.isEmpty() && !GitOps.isGitRepo(unitDir) && bundledUrl.isPresent()) {
                    GitOps.initLocalSnapshot(unitDir, bundledUrl.get());
                }
                if (GitOps.isGitRepo(unitDir)) {
                    kind = InstalledUnit.Kind.GIT;
                    String resolvedUrl = bundledUrl.orElse(gitUrlFromSource(r.source()));
                    if (resolvedUrl != null) {
                        GitOps.setOrigin(unitDir, resolvedUrl);
                        origin = resolvedUrl;
                    } else {
                        String filePath = filePathFromSource(r.source());
                        if (filePath != null && GitOps.isGitRepo(Path.of(filePath))) {
                            GitOps.setOrigin(unitDir, filePath);
                            origin = filePath;
                        } else {
                            origin = GitOps.originUrl(unitDir);
                        }
                    }
                    hash = GitOps.headHash(unitDir);
                    gitRef = GitOps.detectInstallRef(unitDir);
                } else {
                    kind = InstalledUnit.Kind.LOCAL_DIR;
                    origin = r.source();
                }
                InstalledUnit.InstallSource installSource = mapInstallSource(r.sourceKind());
                boolean recordedBelow = kind == InstalledUnit.Kind.GIT && subpath != null;
                sources.write(new InstalledUnit(
                        r.name(), r.version(), kind, installSource,
                        origin, hash, gitRef, now, null,
                        unitKind,
                        recordedBelow ? UnitRepo.identity(origin) : null,
                        recordedBelow ? subpath : null));
            } catch (Exception ex) {
                Log.warn("could not record source provenance for %s: %s", r.name(), ex.getMessage());
            }
        }
    }

    private static Optional<String> bundledGithubUrl(ResolvedGraph.Resolved r, EffectContext ctx) {
        if (r.sourceKind() != ResolvedGraph.SourceKind.LOCAL) {
            return Optional.empty();
        }
        String sourcePath = filePathFromSource(r.source());
        if (sourcePath == null
                || !ctx.isRegisteredBundledLocalSource(r.name(), Path.of(sourcePath))) {
            return Optional.empty();
        }
        return BundledSkills.githubUrl(r.name());
    }

    private static InstalledUnit.InstallSource mapInstallSource(ResolvedGraph.SourceKind sk) {
        if (sk == null) return InstalledUnit.InstallSource.UNKNOWN;
        return switch (sk) {
            case GIT -> InstalledUnit.InstallSource.GIT;
            case LOCAL -> InstalledUnit.InstallSource.LOCAL_FILE;
        };
    }

    /** The repository a staged unit sits below the root of, and where in it. */
    record StagedRepo(Path root, String subpath) {}

    /**
     * The staged git repository {@code r}'s unit was read out of a
     * SUBDIRECTORY of, or empty when the unit is the staged root (it then
     * carries its own {@code .git} into the store, as always) or the staged
     * tree is not a repository.
     *
     * <p>Derived from the two paths the graph already holds rather than
     * carried as a new field: the fetcher stages into {@code <workspace>/clone}
     * or {@code <workspace>/staged}, and the unit's {@code sourcePath} is the
     * root it located inside that.
     */
    static Optional<StagedRepo> stagedRepoAbove(ResolvedGraph.Resolved r) {
        if (r.stagedDir() == null || r.unit() == null || r.unit().sourcePath() == null) {
            return Optional.empty();
        }
        Path unitRoot = r.unit().sourcePath().toAbsolutePath().normalize();
        for (String staged : new String[] {"clone", "staged"}) {
            Path root = r.stagedDir().resolve(staged).toAbsolutePath().normalize();
            if (unitRoot.equals(root) || !unitRoot.startsWith(root)) continue;
            if (!GitOps.isGitRepo(root)) continue;
            String subpath = dev.skillmanager.model.Coord.normalizeSubpath(
                    root.relativize(unitRoot).toString());
            if (subpath != null) return Optional.of(new StagedRepo(root, subpath));
        }
        return Optional.empty();
    }

    private static String gitUrlFromSource(String source) {
        if (source == null) return null;
        // One parser for where the `#[ref][:subpath]` fragment starts (MRC-6):
        // the recorded origin is the repository, never the fragment.
        var git = dev.skillmanager.model.Coord.gitSource(source);
        if (git.isEmpty()) return null;
        String url = git.get().url();
        if (source.trim().startsWith("github:") && !url.endsWith(".git")) url = url + ".git";
        return url;
    }

    private static String filePathFromSource(String source) {
        if (source == null) return null;
        String s = source.trim();
        if (s.startsWith("file:")) s = s.substring("file:".length());
        else if (!s.startsWith("/") && !s.startsWith("./") && !s.startsWith("../")) return null;
        try {
            return Path.of(s).toAbsolutePath().normalize().toString();
        } catch (Exception e) {
            return null;
        }
    }
}
