package dev.skillmanager.store;

import dev.skillmanager.model.SkillParser;
import dev.skillmanager.resolve.ResolvedGraph;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.util.Log;
import org.eclipse.jgit.api.Git;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Resolves a skill source to a local directory containing a {@code SKILL.md}.
 *
 * <p>Returns a {@link FetchResult} with staging path + size/digest when available
 * so the planner can show a download map before anything is committed.
 */
public final class Fetcher {

    private Fetcher() {}

    public record FetchResult(
            Path dir,
            ResolvedGraph.SourceKind kind,
            long bytesDownloaded,
            String sha256
    ) {}

    public static FetchResult fetch(String source, String version, Path workspace, SkillStore store) throws IOException {
        String trimmed = source == null ? "" : source.trim();
        if (trimmed.isEmpty()) throw new IOException("empty unit source");

        // Track whether the user explicitly named a local source — i.e.
        // anything that ISN'T a bare {@code name}. An explicit local
        // source that does not exist fails as a missing directory; a bare
        // name fails as an unsupported coordinate (#427: there is no
        // registry to look a name up in any more).
        boolean explicitLocal = trimmed.startsWith("file:")
                || trimmed.startsWith("./")
                || trimmed.startsWith("../")
                || trimmed.startsWith("/");

        String normalized = trimmed;
        if (normalized.startsWith("file:")) normalized = normalized.substring("file:".length());

        // One parser decides what is a git source and where its fragment
        // starts (MRC-6): github:, git+, and the bare clone-URL forms, each
        // with an optional `#[ref][:subpath]`. A ref passed beside the source
        // (`--ref`, a lock row, a manifest revision) wins over one spelled in
        // it, which is what every caller that passes both already meant.
        var git = dev.skillmanager.model.Coord.gitSource(normalized);
        if (git.isPresent()) {
            var g = git.get();
            String url = g.url();
            // User input "github:owner/repo" → https://github.com/owner/repo.git.
            // If they typed "github:owner/repo.git" (copy-pasted from a clone
            // URL), don't double-append — that would produce repo.git.git
            // and JGit would chase the wrong URL.
            if (normalized.startsWith("github:") && !url.endsWith(".git")) url = url + ".git";
            String ref = version != null && !version.isBlank() ? version : g.ref();
            if (!dev.skillmanager.model.Coord.validSubpath(g.subpath())) {
                throw new IOException("subpath '" + g.subpath() + "' leaves the repository (parsed from '"
                        + source + "')");
            }
            return new FetchResult(gitClone(url, ref, workspace, g.subpath()),
                    ResolvedGraph.SourceKind.GIT, 0, null);
        }

        Path localCandidate = Path.of(normalized);
        if (Files.isDirectory(localCandidate)) {
            Path staged = workspace.resolve("staged");
            if (Files.exists(staged)) Fs.deleteRecursive(staged);
            Fs.ensureDir(staged);
            Fs.copyRecursive(localCandidate, staged);
            dev.skillmanager.source.SparseInstall.applyDeclared(staged);
            return new FetchResult(locateSkillRoot(staged, null), ResolvedGraph.SourceKind.LOCAL, 0, null);
        }

        if (explicitLocal) {
            // User asked for a local source explicitly: name the actual
            // mistake (typo in path, wrong CWD, deleted dir).
            String detail = Files.exists(localCandidate)
                    ? "exists but is not a directory"
                    : "does not exist";
            throw new IOException(
                    "local source " + detail + ": " + localCandidate.toAbsolutePath()
                            + " (parsed from '" + source + "')");
        }

        throw new IOException(bareNameMessage(trimmed));
    }

    /**
     * Whether the repository at {@code url} holds {@code relPath} at
     * {@code ref}: a commits-only look, the same one that reads a unit's
     * install exclusions. Used to learn that a coordinate names a mono-repo
     * before anything is cloned for real (MRC-10). False when it cannot be
     * read, including when there is no {@code git} on PATH.
     */
    public static boolean remoteHolds(String url, String ref, Path workspace, String relPath) {
        if (!gitOnPath()) return false;
        Path probe = workspace.resolve("probe-" + Long.toHexString(System.nanoTime()));
        boolean hasRef = ref != null && !ref.isBlank();
        try {
            Fs.ensureDir(workspace);
            List<String> shallow = new java.util.ArrayList<>(List.of("git", "clone", "--quiet", "--no-checkout",
                    "--filter=blob:none", "--depth=1"));
            if (hasRef) shallow.addAll(List.of("--branch", ref));
            shallow.addAll(List.of("--", url, probe.toString()));
            if (runGit(null, shallow).exit != 0) {
                Fs.deleteRecursive(probe);
                if (runGit(null, List.of("git", "clone", "--quiet", "--no-checkout", "--filter=blob:none",
                        "--", url, probe.toString())).exit != 0) return false;
            }
            String commit = probeCommit(probe, ref);
            if (commit == null) return false;
            return runGit(probe, List.of("git", "cat-file", "-e", commit + ":" + relPath)).exit == 0;
        } catch (IOException | RuntimeException unreadable) {
            return false;
        } finally {
            try { Fs.deleteRecursive(probe); } catch (IOException ignored) {}
        }
    }

    /**
     * The message for a coordinate that is neither a git source nor a local
     * directory. Such a name used to be looked up in the skill-manager
     * registry; the registry server and its client were removed (#427), so a
     * bare name has nowhere to resolve and says which forms do.
     */
    public static String bareNameMessage(String coord) {
        // Kept under ResolveFailure.reason()'s 240-char cut so the forms survive.
        return "cannot resolve '" + coord + "': bare unit names are not supported "
                + "(the registry was removed); use github:<owner>/<repo>, git+<url> or file:<path>";
    }

    /**
     * Clone a git source into {@code workspace/clone/} and check out
     * {@code ref} if provided. Prefers the host's {@code git} binary
     * (which transparently honors {@code ~/.ssh/config}, ssh-agent,
     * git-credential-helper, {@code ~/.netrc}, etc.) so private repos
     * and SSH URLs Just Work without any in-JVM credential plumbing.
     * Falls back to JGit only when {@code git} isn't on PATH (CI
     * containers without a system git, etc.).
     *
     * <p>Authentication-flavored failures are surfaced as
     * {@link GitCloneAuthException} with the URL embedded, so the CLI
     * can render a stable {@code ACTION_REQUIRED}-style banner instead
     * of leaking the underlying transport stack trace.
     */
    private static Path gitClone(String url, String ref, Path workspace, String subpath) throws IOException {
        Path target = workspace.resolve("clone");
        if (Files.exists(target)) Fs.deleteRecursive(target);
        Fs.ensureDir(workspace);
        Log.step("cloning %s", url);

        // SSH-shape URLs ("git@host:owner/repo" or "ssh://...") can
        // ONLY succeed via a subprocess that has access to the user's
        // SSH agent — JGit would need an explicit SshSessionFactory
        // we don't set up. So when we detect SSH, require git on PATH.
        boolean isSsh = url.startsWith("git@") || url.startsWith("ssh://");
        boolean haveGit = gitOnPath();
        if (isSsh && !haveGit) {
            throw new GitFetcherException(url,
                    "ssh-style git URL requires the `git` CLI on PATH "
                            + "(JGit cannot authenticate against your ssh-agent / "
                            + "~/.ssh/config): " + url,
                    null);
        }

        if (haveGit) {
            List<String> exclusions = declaredExclusions(url, ref, workspace);
            if (exclusions.isEmpty()) {
                cloneViaSubprocess(url, ref, target);
                // Only reached with a declaration when the look-ahead could not
                // read the manifest; the tree is still honoured, the blobs are not.
                dev.skillmanager.source.SparseInstall.applyDeclared(target);
            } else {
                partialClone(url, ref, target, exclusions);
            }
        } else {
            cloneViaJGit(url, ref, target);
            if (!dev.skillmanager.model.InstallExclusion.declaredIn(target).isEmpty()) {
                Log.warn("this unit declares %s, which needs the git CLI; installed everything",
                        dev.skillmanager.model.InstallExclusion.KEY);
            }
        }
        return locateSkillRoot(target, subpath);
    }

    /**
     * What the unit at {@code url} excludes from install, read before the clone
     * is chosen. The manifest decides the clone's shape, so this is a throwaway
     * commits-only look at it: a unit declaring nothing then gets the same plain
     * clone it always got.
     */
    private static List<String> declaredExclusions(String url, String ref, Path workspace) throws IOException {
        Path probe = workspace.resolve("probe");
        boolean hasRef = ref != null && !ref.isBlank();
        try {
            List<String> shallow = new java.util.ArrayList<>(List.of("git", "clone", "--quiet", "--no-checkout",
                    "--filter=blob:none", "--depth=1"));
            if (hasRef) shallow.addAll(List.of("--branch", ref));
            shallow.addAll(List.of("--", url, probe.toString()));
            if (runGit(null, shallow).exit != 0) {
                // --branch cannot name a sha, so that ref needs the commits.
                Fs.deleteRecursive(probe);
                if (runGit(null, List.of("git", "clone", "--quiet", "--no-checkout", "--filter=blob:none",
                        "--", url, probe.toString())).exit != 0) return List.of();
            }
            String commit = probeCommit(probe, ref);
            if (commit == null) return List.of();
            return dev.skillmanager.model.InstallExclusion.declared(rel -> {
                SubprocessResult show = runGit(probe, List.of("git", "show", commit + ":" + rel));
                return show.exit == 0 ? show.combined : null;
            });
        } finally {
            Fs.deleteRecursive(probe);
        }
    }

    private static String probeCommit(Path probe, String ref) throws IOException {
        boolean hasRef = ref != null && !ref.isBlank();
        for (String rev : hasRef ? List.of(ref, "origin/" + ref, "HEAD") : List.of("HEAD")) {
            SubprocessResult r = runGit(probe, List.of("git", "rev-parse", "--verify", "--quiet", rev + "^{commit}"));
            if (r.exit == 0 && !r.combined.isBlank()) return r.combined.strip();
        }
        return null;
    }

    /** A blobless clone with the excluded paths left out of the checkout. */
    private static void partialClone(String url, String ref, Path target, List<String> exclusions)
            throws IOException {
        SubprocessResult clone = runGit(null, List.of("git", "clone", "--no-checkout", "--filter=blob:none",
                "--", url, target.toString()));
        requireCloned(url, clone);
        if (!dev.skillmanager.source.SparseInstall.apply(target, exclusions)) {
            throw new GitFetcherException(url, "could not set the install exclusions in " + target, null);
        }
        boolean hasRef = ref != null && !ref.isBlank();
        SubprocessResult checkout = runGit(target, hasRef
                ? List.of("git", "checkout", ref)
                : List.of("git", "checkout"));
        if (checkout.exit != 0) {
            throw new GitFetcherException(url, "git checkout " + (hasRef ? ref + " " : "") + "failed in " + target
                    + " (rc=" + checkout.exit + "):\n" + checkout.combined, null);
        }
        dev.skillmanager.source.SparseInstall.report(target, new java.util.LinkedHashSet<>(exclusions));
    }

    private static void requireCloned(String url, SubprocessResult clone) {
        if (clone.exit == 0) return;
        if (looksLikeAuthFailure(clone.combined)) {
            throw new GitCloneAuthException(url, summarizeFirstLines(clone.combined), null);
        }
        throw new GitFetcherException(url,
                "git clone " + url + " failed (rc=" + clone.exit + "):\n" + clone.combined, null);
    }

    private static boolean gitOnPath() {
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) return false;
        for (String part : path.split(java.io.File.pathSeparator)) {
            if (part.isBlank()) continue;
            Path candidate = Path.of(part, "git");
            if (Files.isExecutable(candidate)) return true;
        }
        return false;
    }

    private static void cloneViaSubprocess(String url, String ref, Path target) throws IOException {
        SubprocessResult clone = runGit(null, List.of("git", "clone", "--", url, target.toString()));
        requireCloned(url, clone);
        if (ref != null && !ref.isBlank()) {
            SubprocessResult checkout = runGit(target, List.of("git", "checkout", ref));
            if (checkout.exit != 0) {
                throw new GitFetcherException(url,
                        "git checkout " + ref + " failed in " + target
                                + " (rc=" + checkout.exit + "):\n" + checkout.combined,
                        null);
            }
        }
    }

    private static void cloneViaJGit(String url, String ref, Path target) throws IOException {
        try (Git git = Git.cloneRepository().setURI(url).setDirectory(target.toFile()).call()) {
            if (ref != null && !ref.isBlank()) {
                git.checkout().setName(ref).call();
            }
        } catch (org.eclipse.jgit.api.errors.TransportException te) {
            // JGit's TransportException is the canonical "credentials
            // refused / not provided" surface. Wrap it as
            // GitCloneAuthException so the CLI top-level handler can
            // print an actionable banner instead of leaking the stack.
            String detail = te.getMessage();
            if (looksLikeAuthFailure(detail)) {
                throw new GitCloneAuthException(url, detail, te);
            }
            throw new GitFetcherException(url,
                    "git clone " + url + " failed via JGit: " + detail, te);
        } catch (GitFetcherException gfe) {
            throw gfe;
        } catch (Exception e) {
            throw new GitFetcherException(url, "git clone " + url + " failed via JGit", e);
        }
    }

    /**
     * Heuristic match for the stderr/message patterns git + JGit
     * surface when credentials are missing or rejected. False
     * negatives (a real auth failure that didn't match any pattern)
     * just fall through to a regular {@link IOException} with the
     * full stderr embedded — still better than the pre-fix
     * propagated-TransportException, just without the dedicated
     * exit code. False positives would mis-classify a transient
     * network blip as auth — the patterns are conservative enough
     * (named auth concepts) that this is unlikely.
     */
    private static final Pattern AUTH_PATTERN = Pattern.compile(
            "(?i)\\b("
                    + "permission denied|"
                    + "authentication required|"
                    + "authentication failed|"
                    + "could not read username|"
                    + "could not read password|"
                    + "no credentialsprovider has been registered|"
                    + "publickey|"
                    + "host key verification failed|"
                    + "remote: invalid username or password|"
                    + "repository not found|"   // github 404s private repos when unauth'd
                    + "401\\b|403\\b"
                    + ")");

    static boolean looksLikeAuthFailure(String message) {
        if (message == null || message.isBlank()) return false;
        return AUTH_PATTERN.matcher(message).find();
    }

    /** First non-blank line of {@code text}, truncated for banner display. */
    private static String summarizeFirstLines(String text) {
        if (text == null || text.isBlank()) return "authentication required";
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isBlank()) return t.length() > 240 ? t.substring(0, 240) + "…" : t;
        }
        return "authentication required";
    }

    private record SubprocessResult(int exit, String combined) {}

    private static SubprocessResult runGit(Path workdir, List<String> argv) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
        if (workdir != null) pb.directory(workdir.toFile());
        // Pin git into a non-interactive mode: never prompt for a
        // password (we'd hang the CLI), never trip ssh's
        // known_hosts-add prompt. ssh-agent / configured identities
        // still resolve normally.
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        // Don't clobber a user-set GIT_SSH_COMMAND — they may have
        // pointed it at a wrapper. Only add the BatchMode flag if
        // nothing's already there.
        pb.environment().putIfAbsent("GIT_SSH_COMMAND",
                "ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new");
        try {
            Process p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            int rc = p.waitFor();
            return new SubprocessResult(rc, out.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("git subprocess interrupted: " + argv, e);
        }
    }

    /**
     * The unit's root inside a fetched tree.
     *
     * <p>With a {@code subpath} stated by the coordinate (MRC-6) the answer is
     * that directory and nothing else: no walk, no preference between a plugin
     * and a skill, and a refusal when no unit manifest is there. A repository
     * holding several units is addressed exactly; the walk below would pick
     * whichever one it met first.
     *
     * <p>With none, the walk is what it has always been, including the
     * plugin-aware probes.
     */
    static Path locateSkillRoot(Path dir, String subpath) throws IOException {
        if (subpath != null && !subpath.isBlank()) {
            Path stated = dir.resolve(subpath).normalize();
            if (!stated.startsWith(dir.normalize())) {
                throw new IOException("subpath '" + subpath + "' leaves the repository");
            }
            if (!Files.isDirectory(stated)) {
                throw new IOException("no directory '" + subpath + "' in the repository");
            }
            if (!holdsUnit(stated)) {
                throw new IOException("no unit at '" + subpath + "' in the repository: expected "
                        + SkillParser.SKILL_FILENAME + ", " + dev.skillmanager.model.PluginParser.PLUGIN_JSON_PATH
                        + ", " + dev.skillmanager.model.HarnessParser.TOML_FILENAME + " or "
                        + dev.skillmanager.model.DocRepoParser.TOML_FILENAME + " there");
            }
            return stated;
        }
        return locateSkillRoot(dir);
    }

    /** Whether {@code dir} is a unit's root: a plugin, harness, doc-repo or skill manifest is there. */
    public static boolean holdsUnit(Path dir) {
        return dev.skillmanager.model.PluginParser.looksLikePlugin(dir)
                || dev.skillmanager.model.HarnessParser.looksLikeHarness(dir)
                || dev.skillmanager.model.DocRepoParser.looksLikeDocRepo(dir)
                || Files.isRegularFile(dir.resolve(SkillParser.SKILL_FILENAME));
    }

    private static Path locateSkillRoot(Path dir) throws IOException {
        // A mono-repo root (MRC-10) is the answer as it stands. Its members are
        // the directories its manifest LISTS; walking it for a manifest would
        // return whichever member, fixture or example the walk met first.
        if (dev.skillmanager.model.MonoRepoParser.looksLikeMonoRepo(dir)) return dir;
        // Plugin first — a plugin's bundle has .claude-plugin/plugin.json at
        // the unit root plus a skills/<contained>/SKILL.md inside. Without
        // the plugin probe we'd descend into the contained skill and
        // install it as a top-level skill, dropping the plugin manifest
        // entirely. Same fix as Resolver.resolveAll's unit-aware parse.
        if (dev.skillmanager.model.PluginParser.looksLikePlugin(dir)) return dir;
        if (Files.isRegularFile(dir.resolve(SkillParser.SKILL_FILENAME))) return dir;
        // Walk to depth 3 looking for a SKILL.md or a plugin manifest. If
        // a bundle has both at different depths (e.g. a one-extra-wrapper
        // case), prefer the plugin layout.
        try (var s = Files.walk(dir, 3)) {
            var matches = s.filter(p -> {
                String n = p.getFileName() == null ? "" : p.getFileName().toString();
                return (n.equals(SkillParser.SKILL_FILENAME) && Files.isRegularFile(p))
                        || (n.equals("plugin.json") && Files.isRegularFile(p)
                                && p.getParent() != null
                                && ".claude-plugin".equals(p.getParent().getFileName().toString()));
            }).toList();
            // Plugin match wins (parent of plugin.json's parent dir).
            for (Path m : matches) {
                if ("plugin.json".equals(m.getFileName().toString())) {
                    Path pluginRoot = m.getParent().getParent();
                    return pluginRoot != null ? pluginRoot : dir;
                }
            }
            for (Path m : matches) {
                if (SkillParser.SKILL_FILENAME.equals(m.getFileName().toString())) {
                    return m.getParent();
                }
            }
            return dir;
        }
    }

}
