package dev.skillmanager.pm;

import dev.skillmanager.store.SkillStore;
import dev.skillmanager.shared.util.Archives;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Manages bundled, version-pinned copies of third-party package managers.
 *
 * <p>Layout under {@link SkillStore#root()}:
 * <pre>
 *   pm/
 *     uv/
 *       0.4.18/bin/uv
 *       current -> 0.4.18
 *     node/
 *       22.9.0/bin/{node,npm,npx}
 *       current -> 22.9.0
 * </pre>
 *
 * <p>Callers that need {@code uv} / {@code npm} call {@link #executablePath(String)}
 * and get back the bundled binary if installed, else fall back to system PATH.
 */
public final class PackageManagerRuntime {

    private final SkillStore store;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();

    public PackageManagerRuntime(SkillStore store) { this.store = store; }

    public Path pmDir() { return store.root().resolve("pm"); }

    public Path toolDir(PackageManager pm) { return pmDir().resolve(pm.id); }

    public Path versionDir(PackageManager pm, String version) { return toolDir(pm).resolve(version); }

    public Path currentLink(PackageManager pm) { return toolDir(pm).resolve("current"); }

    /** Path to the bundled {@code tool} (if any), else system PATH, else null. */
    public String executablePath(String tool) {
        String bundled = bundledPath(tool);
        if (bundled != null) return bundled;
        return onPath(tool) ? tool : null;
    }

    /** Path to the bundled {@code tool} only. Returns null if not installed under {@code pm/}. */
    public String bundledPath(String tool) {
        for (PackageManager pm : PackageManager.values()) {
            if (!pm.providedTools().contains(tool)) continue;
            Path bundled = resolveCurrentBinary(pm, tool);
            if (bundled != null) return bundled.toString();
        }
        return null;
    }

    /** Return the bundled {@code tool} path, installing the pinned default version if missing.
     *  Throws if the providing PM is external — use {@link #ensureAvailable} when the
     *  caller doesn't know up front whether the tool is bundleable. */
    public String ensureBundled(String tool) throws IOException {
        String existing = bundledPath(tool);
        if (existing != null) return existing;
        for (PackageManager pm : PackageManager.values()) {
            if (!pm.providedTools().contains(tool)) continue;
            if (!pm.bundleable()) {
                throw new IOException("tool '" + tool + "' is provided by external "
                        + pm.id + "; use ensureAvailable() instead. " + pm.installHint());
            }
            install(pm, null);
            String after = bundledPath(tool);
            if (after != null) return after;
        }
        throw new IOException("no bundled package manager provides tool: " + tool);
    }

    /**
     * Unified entry point: ensure {@code tool} is callable, regardless of
     * whether the providing {@link PackageManager} is bundleable or external.
     *
     * <ul>
     *   <li>Bundleable provider — {@link #ensureBundled} (downloads if missing).</li>
     *   <li>External provider — checks the gateway / CLI process PATH; throws
     *       {@link IOException} with the install hint if missing.</li>
     * </ul>
     *
     * <p>Returns the absolute path to the executable. The unified
     * {@code ToolDependency} planning step uses this so a single call
     * site handles every kind of MCP load and CLI backend.
     */
    public String ensureAvailable(String tool) throws IOException {
        PackageManager pm = PackageManager.providerOf(tool);
        if (pm == null) {
            throw new IOException("no known package manager provides tool: " + tool);
        }
        if (pm.bundleable()) return ensureBundled(tool);
        // External: presence-check on PATH.
        String onPath = systemPath(tool);
        if (onPath != null) return onPath;
        throw new IOException(
                "external tool '" + tool + "' is required but not on PATH. "
                        + (pm.installHint() == null ? "" : pm.installHint()));
    }

    /** Bundled path if installed, else system PATH, else null. Never installs. */
    public String availablePath(String tool) {
        String bundled = bundledPath(tool);
        if (bundled != null) return bundled;
        return systemPath(tool);
    }

    /** Locate {@code tool} on the gateway/CLI process PATH. Returns null if missing. */
    public String systemPath(String tool) {
        if (tool == null) return null;
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String part : path.split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(part, tool);
            if (Files.isExecutable(candidate)) return candidate.toString();
        }
        return null;
    }

    public Path resolveCurrentBinary(PackageManager pm, String tool) {
        Path current = currentLink(pm);
        if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) return null;
        Path vdir;
        if (Files.isSymbolicLink(current)) {
            try {
                Path target = Files.readSymbolicLink(current);
                vdir = target.isAbsolute() ? target : currentLink(pm).getParent().resolve(target);
            } catch (IOException e) {
                return null;
            }
        } else {
            // Fallback pointer file (filesystems without symlinks).
            try {
                vdir = toolDir(pm).resolve(Files.readString(current).trim());
            } catch (IOException e) {
                return null;
            }
        }
        Path bin = vdir.resolve("bin").resolve(tool);
        if (!Files.isExecutable(bin)) return null;
        // Executable by permission bits is not the same as runnable on this
        // machine, and `pm/` is the one directory a home copy carries whose
        // bytes are machine-specific. A macOS home copied into a Linux image
        // holds a Mach-O `node` the kernel answers ENOEXEC for; without this
        // check the home reports it as installed and something else fails
        // later with "Exec format error". Reporting it as ABSENT is what makes
        // the caller re-provision it — see PmPlatform.
        String foreign = PmPlatform.foreignReason(vdir, bin);
        if (foreign != null) {
            Log.warn("pm: %s/%s is not runnable here (%s) — treating it as not installed",
                    pm.id, tool, foreign);
            return null;
        }
        return bin;
    }

    /**
     * The version {@code pm/<id>/current} points at, or null when this home
     * holds none.
     *
     * <p>Reads BOTH spellings {@link #setCurrent} can write — the symlink and
     * the pointer file it falls back to on a filesystem without symlinks —
     * because a reader that knows only the first reports "no current version"
     * on exactly the homes the fallback exists for. {@link #resolveCurrentBinary}
     * already handled both and {@link #list} did not; this is the one place
     * that answers it, and both now go through it.
     */
    public String currentVersion(PackageManager pm) {
        Path link = currentLink(pm);
        if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            if (Files.isSymbolicLink(link)) {
                Path target = Files.readSymbolicLink(link);
                Path name = target.getFileName();
                return name == null ? null : name.toString();
            }
            String pointer = Files.readString(link).trim();
            return pointer.isEmpty() ? null : pointer;
        } catch (IOException unreadable) {
            return null;
        }
    }

    public List<Installed> list() throws IOException {
        List<Installed> out = new ArrayList<>();
        if (!Files.isDirectory(pmDir())) return out;
        for (PackageManager pm : PackageManager.values()) {
            Path td = toolDir(pm);
            if (!Files.isDirectory(td)) continue;
            String current = currentVersion(pm);
            List<String> versions = new ArrayList<>();
            try (Stream<Path> s = Files.list(td)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    if (Files.isSymbolicLink(p)) continue; // skip the `current` pointer
                    if (!Files.isDirectory(p)) continue;
                    versions.add(p.getFileName().toString());
                }
            }
            versions.sort(String::compareTo);
            out.add(new Installed(pm, versions, current));
        }
        return out;
    }

    public Path install(PackageManager pm, String version) throws IOException {
        // External PMs (docker, brew, …) carry no defaultVersion / downloadUrl
        // / installFromExtracted — they're system-managed. Calling this
        // method on one is a programmer error from the caller's side; turn
        // the resulting UnsupportedOperationException stack trace into a
        // clean, actionable message.
        if (!pm.bundleable()) {
            throw new IOException(
                    "package manager '" + pm.id + "' is external (system-managed); "
                            + "skill-manager cannot install it. "
                            + (pm.installHint() == null ? "" : pm.installHint())
                            + "  (Use ensureAvailable(\"" + pm.binaryName()
                            + "\") for a presence-check that works for both kinds.)");
        }
        if (version == null || version.isBlank()) version = pm.defaultVersion;
        // MRC-9 (#472): mode shared is accepted for pm and changes nothing
        // here. `home clone` carries pm/ and shares its blocks with the parent
        // home, so the store would save no disk; `cache describe` says so
        // (CacheCommand.sharedEffect).
        // MRC-8 (#471): pm/ linked to the parent home, or left out, is not
        // written. Before the "already installed" arm, which stamps the tree
        // and moves `current` and would do both through a link.
        dev.skillmanager.policy.CacheGuard.requireWritable(store,
                "installing the bundled " + pm.id,
                dev.skillmanager.policy.CacheDescription.CacheClass.PM);

        Path vdir = versionDir(pm, version);
        Path installedBinary = vdir.resolve("bin").resolve(pm.binaryName());
        if (Files.isDirectory(vdir) && Files.isExecutable(installedBinary)) {
            String foreign = PmPlatform.foreignReason(vdir, installedBinary);
            if (foreign == null) {
                Log.ok("pm: %s@%s already installed", pm.id, version);
                PmPlatform.stamp(vdir);
                setCurrent(pm, version);
                return vdir;
            }
            // The bytes are there and they are for another machine. Saying
            // "already installed" here is how a copied home reports success
            // and then fails at exec; re-provisioning is the whole point of
            // pm/ being downloadable rather than sacred.
            Log.warn("pm: %s@%s came from another platform (%s) — re-provisioning",
                    pm.id, version, foreign);
            Fs.deleteRecursive(vdir);
        }

        Path cache = store.cacheDir().resolve("pm-" + pm.id + "-" + version + ".tar.gz");
        Fs.ensureDir(cache.getParent());

        String url = pm.downloadUrl(version);
        Log.step("pm: downloading %s@%s from %s", pm.id, version, url);
        download(url, cache);

        Path workdir = store.cacheDir().resolve("pm-extract-" + pm.id);
        if (Files.exists(workdir)) Fs.deleteRecursive(workdir);
        Fs.ensureDir(workdir);
        Archives.extractTarGz(cache, workdir);

        pm.installFromExtracted(workdir, vdir, version);

        // Stamped at the moment the bytes land, with the platform they were
        // downloaded for. This file is what a copy of this home carries to
        // the other machine.
        PmPlatform.stamp(vdir);
        setCurrent(pm, version);
        Log.ok("pm: installed %s@%s → %s", pm.id, version, vdir);
        Files.deleteIfExists(cache);
        Fs.deleteRecursive(workdir);
        return vdir;
    }

    private void setCurrent(PackageManager pm, String version) throws IOException {
        Path link = currentLink(pm);
        if (Files.exists(link, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(link)) {
            Files.delete(link);
        }
        Path target = Path.of(version); // relative so pm/ is relocatable
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            // Filesystem without symlinks: write a small pointer file.
            Files.writeString(link, version);
        }
    }

    private void download(String url, Path dst) throws IOException {
        try {
            HttpResponse<InputStream> resp = http.send(
                    HttpRequest.newBuilder(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() / 100 != 2) {
                throw new IOException("HTTP " + resp.statusCode() + " for " + url);
            }
            try (InputStream in = resp.body()) {
                Files.copy(in, dst, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("download interrupted", e);
        }
    }

    private static boolean onPath(String tool) {
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String part : path.split(java.io.File.pathSeparator)) {
            if (Files.isExecutable(Path.of(part, tool))) return true;
        }
        return false;
    }

    public record Installed(PackageManager pm, List<String> versions, String current) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tool", pm.id);
            m.put("default_version", pm.defaultVersion);
            m.put("installed_versions", versions);
            m.put("current", current);
            return m;
        }
    }
}
