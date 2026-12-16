package dev.skillmanager.cli.installer;

import dev.skillmanager.lock.Fingerprints;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;
import dev.skillmanager.util.Platform;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A uv tool environment in mode {@code shared} (MRC-9, #472): {@code venvs/<tool>}
 * built once per key into the {@link SharedStore} and copied into each home.
 *
 * <h2>Key</h2>
 *
 * <p>The declared spec verbatim, the version of the distribution it resolves
 * to, the Python implementation and version the environment is built for, and
 * the platform. The resolved version is known before anything is installed: an
 * exact pin ({@code name==1.2.3}) states it, and any other spec is put to uv's
 * resolver ({@code uv pip compile}), which downloads metadata and installs
 * nothing. When neither gives a version the tool is installed privately.
 *
 * <p>The interpreter's path is not in the key. An entry built against one
 * CPython 3.13.1 is used with another CPython 3.13.1, and {@link #repair}
 * points the copy at the one this machine has.
 *
 * <h2>After the copy</h2>
 *
 * <p>The store has already rewritten the build directory to this home in every
 * text file: entry-point shebangs, {@code activate}, {@code uv-receipt.toml},
 * {@code .pth} and {@code direct_url.json}. {@link #repair} then settles what
 * is bound to the machine and not to the home (the interpreter link and
 * {@code pyvenv.cfg}'s {@code home}), any shebang still naming an interpreter
 * outside the environment, and the {@code RECORD} rows of the scripts whose
 * bytes changed. {@link #verify} runs the environment's interpreter. The
 * {@code bin/cli} links are made in the home, as a private install makes them.
 */
final class SharedUvTool {

    private static final CacheClass CLASS = CacheClass.UV_TOOLS;

    /** {@code name==1.2.3} or {@code name[extra]==1.2.3}, and nothing else. */
    private static final Pattern EXACT_PIN = Pattern.compile(
            "^\\s*[A-Za-z0-9][A-Za-z0-9._-]*\\s*(\\[[^\\]]*\\])?\\s*==\\s*([A-Za-z0-9][A-Za-z0-9._+!-]*)\\s*$");

    private SharedUvTool() {}

    /**
     * A Python interpreter on this machine.
     *
     * @param path    the executable
     * @param version implementation and version, e.g. {@code cpython-3.13.1}
     */
    record Interpreter(Path path, String version) {

        /** The interpreter {@code uv tool install} would pick, or null when uv names none. */
        static Interpreter find(String uv, Map<String, String> env) throws IOException {
            String found = Shell.captureQuiet(List.of(uv, "python", "find"), env);
            if (found == null || found.isBlank()) return null;
            Path path = Path.of(found.lines().findFirst().orElse("").trim());
            if (!Files.isExecutable(path)) return null;
            String version = Shell.captureQuiet(List.of(path.toString(), "-c",
                    "import sys;print(sys.implementation.name+'-'"
                            + "+'.'.join(map(str,sys.version_info[:3])))"), Map.of());
            if (version == null || version.isBlank()) return null;
            return new Interpreter(path, version.trim());
        }
    }

    /** The version an exact pin states, or null when the spec is not one. */
    static String pinnedVersion(String packageRef) {
        if (packageRef == null) return null;
        Matcher m = EXACT_PIN.matcher(packageRef);
        if (!m.matches() || m.group(2).contains("*")) return null;
        return m.group(2);
    }

    /**
     * The version uv's resolver gives {@code packageRef} for {@code python},
     * or null: the resolver could not be asked, or the answer is not a version
     * (a URL or path requirement).
     */
    static String resolveVersion(String uv, String packageRef, Interpreter python,
                                 Map<String, String> env) throws IOException {
        Path requirements = Files.createTempFile("skill-manager-uv-resolve-", ".txt");
        try {
            Files.writeString(requirements, packageRef + "\n");
            String out = Shell.captureQuiet(List.of(uv, "pip", "compile", "--no-deps",
                    "--no-header", "--no-annotate", "--python", python.path().toString(),
                    requirements.toString()), env);
            if (out == null) return null;
            String dist = PipBackend.distributionName(packageRef);
            for (String line : out.lines().toList()) {
                int eq = line.indexOf("==");
                if (eq <= 0) continue;
                if (!dist.equals(PipBackend.distributionName(line.substring(0, eq)))) continue;
                String version = line.substring(eq + 2).trim();
                int end = 0;
                while (end < version.length() && " ;\\".indexOf(version.charAt(end)) < 0) end++;
                version = version.substring(0, end);
                return version.isEmpty() ? null : version;
            }
            return null;
        } finally {
            Files.deleteIfExists(requirements);
        }
    }

    static String storeFingerprint(String packageRef, String resolvedVersion, String pythonVersion) {
        return Fingerprints.scheme("shared-store-uv-tools-v1")
                .field("package", packageRef)
                .field("resolved", resolvedVersion)
                .field("python", pythonVersion)
                .field("platform", Platform.currentKey())
                .hex();
    }

    /**
     * Take {@code venvs/<tool>} from the shared store, building the entry first
     * when the store does not hold it.
     *
     * @return the outcome, or null when the tool should be installed privately
     *         in this home; the reason has been said
     */
    static InstallOutcome install(CliDependency dep, SkillStore store, String pkg, String uv,
                                  Map<String, String> env) throws IOException {
        String dist = PipBackend.distributionName(pkg);
        Interpreter python = dist.isEmpty() ? null : Interpreter.find(uv, env);
        if (python == null) {
            return stayPrivate(dep, "uv names no Python interpreter to key the environment by");
        }
        String version = pinnedVersion(pkg);
        if (version == null) version = resolveVersion(uv, pkg, python, env);
        if (version == null) {
            return stayPrivate(dep, "the version '" + pkg + "' resolves to could not be "
                    + "determined without installing it, and the shared entry is keyed by it");
        }
        SharedStore.Key key = new SharedStore.Key(CLASS.wire(),
                storeFingerprint(pkg, version, python.version()));
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("package", pkg);
        facts.put("distribution", dist);
        facts.put("resolved_version", version);
        facts.put("python", python.version());
        facts.put("platform", Platform.currentKey());
        facts.put("install_fingerprint", PipBackend.digest(pkg, version));

        Path venv = store.venvsDir().resolve(dist);
        String resolved = version;
        SharedStore.Materialization made;
        try {
            made = SharedStore.open().obtain(key, dist, store.root(), store.root(), facts,
                    staging -> build(staging, store, pkg, dist, resolved, python, uv, env));
        } catch (SharedStore.NotRelocatableException | SharedToolTree.Refused cannot) {
            return stayPrivate(dep, cannot.getMessage());
        }

        List<Path> placed = new ArrayList<>(List.of(venv));
        try {
            repair(venv, python);
            for (String name : entryPoints(venv, dep)) {
                Path link = store.cliBinDir().resolve(name);
                ForeignBinLinks.placeLink(link, venv.resolve("bin").resolve(name));
                placed.add(link);
            }
            verify(venv, dist, version);
            if (CliPresence.providedByThisHome(dep, store) == null) {
                throw new IOException("the copy does not provide " + dep.name() + " in bin/cli");
            }
        } catch (IOException | RuntimeException broken) {
            SharedToolTree.discard(store, CLASS, dist, placed);
            return stayPrivate(dep, "the copy of shared store entry " + SharedToolTree.shortKey(key)
                    + " does not run in this home (" + broken.getMessage() + "); it was removed");
        }
        Log.ok(made.built()
                        ? "cli: %s: built shared store entry %s (%s %s) and materialized it into "
                                + "this home"
                        : "cli: %s: materialized from shared store entry %s (%s %s); no install run",
                dep.name(), SharedToolTree.shortKey(key), dist, version);
        return InstallOutcome.INSTALLED;
    }

    private static InstallOutcome stayPrivate(CliDependency dep, String reason) {
        Log.warn("cli: %s: uv-tools is shared for this home, but %s. Installing it privately "
                + "in this home instead.", dep.name(), reason);
        return null;
    }

    /** Run {@code uv tool install} into the staging view of the home; the entry is the venv. */
    private static List<String> build(Path staging, SkillStore store, String pkg, String dist,
                                      String version, Interpreter python, String uv,
                                      Map<String, String> env) throws IOException {
        Path venvs = staging.resolve(SharedToolTree.homeRelative(store, store.venvsDir()));
        Path bin = staging.resolve(SharedToolTree.homeRelative(store, store.cliBinDir()));
        Files.createDirectories(venvs);
        Files.createDirectories(bin);
        Map<String, String> buildEnv = new LinkedHashMap<>(env);
        buildEnv.put("UV_TOOL_DIR", venvs.toString());
        buildEnv.put("UV_TOOL_BIN_DIR", bin.toString());
        // An entry is sealed read-only. A hard link would seal the package
        // cache's own file with it.
        if ("hardlink".equals(buildEnv.get("UV_LINK_MODE"))) buildEnv.put("UV_LINK_MODE", "copy");
        Log.step("cli: building shared store entry for %s (%s)", pkg, python.version());
        try {
            Shell.mustWithEnv(List.of(uv, "tool", "install", "--force", "--python",
                    python.path().toString(), pkg), buildEnv);
        } catch (IOException failed) {
            // The shared build names its interpreter; a private install lets
            // uv choose one. So a failure here is not yet a failed install.
            throw new SharedToolTree.Refused("building the shared entry with "
                    + python.version() + " failed (" + failed.getMessage() + ")");
        }

        Path venv = venvs.resolve(dist);
        if (!Files.isDirectory(venv)) {
            throw new SharedToolTree.Refused("uv did not write venvs/" + dist + " for '" + pkg + "'");
        }
        String built = PipBackend.versionIn(venv, dist);
        if (!version.equals(built)) {
            throw new SharedToolTree.Refused("'" + pkg + "' installed version " + built
                    + " where " + version + " was resolved, so the tree is not the one the "
                    + "entry is keyed by");
        }
        SharedToolTree.requireRelocatable(venv, staging, p -> p.toString().endsWith(".pyc"));
        // bin/cli is made in each home; it is not part of the entry.
        SharedToolTree.pruneTo(staging, venv);
        return List.of(staging.relativize(venv).toString().replace('\\', '/'));
    }

    // ----------------------------------------------------------------- repair

    /**
     * Make a copied environment this machine's and this home's. Returns how
     * many things were changed.
     *
     * <ul>
     *   <li>{@code bin/python} that no longer leads to an executable is linked
     *       to {@code python}, and {@code pyvenv.cfg}'s {@code home} is set to
     *       that interpreter's directory.</li>
     *   <li>A script in {@code bin/} whose {@code #!} names a Python outside
     *       this environment is pointed at {@code bin/python}.</li>
     *   <li>A {@code RECORD} row for a file under {@code bin/} whose bytes no
     *       longer match is given the file's hash and size.</li>
     * </ul>
     */
    static int repair(Path venv, Interpreter python) throws IOException {
        int changed = 0;
        Path bin = venv.resolve("bin");
        Path link = bin.resolve("python");
        if (!Files.isExecutable(link)) {
            if (python == null) {
                throw new IOException("its interpreter (" + linkTarget(link) + ") is not on this "
                        + "machine and no other is known");
            }
            Path real = python.path().toRealPath();
            Files.deleteIfExists(link);
            Files.createSymbolicLink(link, real);
            changed++;
            Path cfg = venv.resolve("pyvenv.cfg");
            if (Files.isRegularFile(cfg)) {
                List<String> lines = new ArrayList<>();
                for (String line : Files.readAllLines(cfg)) {
                    lines.add(line.replaceAll("\\s", "").startsWith("home=")
                            ? "home = " + real.getParent() : line);
                }
                Files.write(cfg, lines);
                changed++;
            }
        }
        changed += repairShebangs(bin);
        changed += repairRecords(venv);
        return changed;
    }

    private static String linkTarget(Path link) {
        try {
            return Files.isSymbolicLink(link) ? Files.readSymbolicLink(link).toString() : link.toString();
        } catch (IOException unreadable) {
            return link.toString();
        }
    }

    private static int repairShebangs(Path bin) throws IOException {
        if (!Files.isDirectory(bin)) return 0;
        String own = bin.resolve("python").toString();
        int changed = 0;
        try (var entries = Files.list(bin)) {
            for (Path script : entries.sorted().toList()) {
                if (!Files.isRegularFile(script, LinkOption.NOFOLLOW_LINKS)) continue;
                byte[] content = Files.readAllBytes(script);
                if (content.length < 2 || content[0] != '#' || content[1] != '!') continue;
                int end = 2;
                while (end < content.length && content[end] != '\n' && content[end] != '\r') end++;
                String interpreter = new String(content, 2, end - 2, StandardCharsets.UTF_8).trim();
                if (interpreter.contains(" ") || !interpreter.startsWith("/")) continue;
                Path named = Path.of(interpreter);
                if (!named.getFileName().toString().startsWith("python")) continue;
                if (named.getParent().equals(bin)) continue;
                byte[] line = ("#!" + own).getBytes(StandardCharsets.UTF_8);
                byte[] fixed = new byte[line.length + content.length - end];
                System.arraycopy(line, 0, fixed, 0, line.length);
                System.arraycopy(content, end, fixed, line.length, content.length - end);
                java.nio.file.attribute.FileTime stamp = Files.getLastModifiedTime(script);
                Files.write(script, fixed);
                Files.setLastModifiedTime(script, stamp);
                changed++;
            }
        }
        return changed;
    }

    /** Bring each {@code RECORD} row for a file under {@code bin/} back to the file's bytes. */
    private static int repairRecords(Path venv) throws IOException {
        Path lib = venv.resolve("lib");
        if (!Files.isDirectory(lib)) return 0;
        Path bin = venv.resolve("bin").normalize();
        List<Path> records;
        try (var walk = Files.walk(lib, 4)) {
            records = walk.filter(p -> p.getFileName().toString().equals("RECORD")
                    && p.getParent().getFileName().toString().endsWith(".dist-info")).toList();
        }
        int changed = 0;
        for (Path record : records) {
            Path sitePackages = record.getParent().getParent();
            List<String> lines = Files.readAllLines(record);
            boolean edited = false;
            for (int i = 0; i < lines.size(); i++) {
                String[] cells = lines.get(i).split(",");
                if (cells.length != 3 || cells[0].startsWith("\"")
                        || !cells[1].startsWith("sha256=")) {
                    continue;
                }
                Path file = sitePackages.resolve(cells[0]).normalize();
                if (!file.startsWith(bin) || !Files.isRegularFile(file)) continue;
                byte[] content = Files.readAllBytes(file);
                String row = cells[0] + ",sha256=" + recordHash(content) + "," + content.length;
                if (row.equals(lines.get(i))) continue;
                lines.set(i, row);
                edited = true;
            }
            if (edited) {
                java.nio.file.attribute.FileTime stamp = Files.getLastModifiedTime(record);
                Files.write(record, lines);
                Files.setLastModifiedTime(record, stamp);
                changed++;
            }
        }
        return changed;
    }

    /** PEP 376: urlsafe base64 of the SHA-256, without padding. */
    static String recordHash(byte[] content) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * The names {@code uv tool install} linked into {@code bin/cli}: the
     * receipt's entry points, or the declared name when the environment holds
     * no readable receipt.
     */
    static List<String> entryPoints(Path venv, CliDependency dep) throws IOException {
        List<String> names = new ArrayList<>();
        Path receipt = venv.resolve("uv-receipt.toml");
        if (Files.isRegularFile(receipt)) {
            TomlParseResult toml = Toml.parse(receipt);
            TomlArray entries = toml.getArray("tool.entrypoints");
            for (int i = 0; entries != null && i < entries.size(); i++) {
                if (!(entries.get(i) instanceof TomlTable entry)) continue;
                String name = entry.getString("name");
                if (name != null && !name.isBlank() && !name.contains("/")) names.add(name);
            }
        }
        if (names.isEmpty()) {
            for (String candidate : new String[] {dep.onPath(), dep.name()}) {
                if (candidate != null && !candidate.isBlank() && !names.contains(candidate)
                        && Files.isRegularFile(venv.resolve("bin").resolve(candidate))) {
                    names.add(candidate);
                }
            }
        }
        if (names.isEmpty()) throw new IOException("it names no entry point to link into bin/cli");
        for (String name : names) Fs.makeExecutable(venv.resolve("bin").resolve(name));
        return names;
    }

    /**
     * Run the environment's interpreter: it must start, see this environment as
     * its prefix, and import the distribution's metadata at the keyed version.
     */
    static void verify(Path venv, String dist, String version) throws IOException {
        Path python = venv.resolve("bin").resolve("python");
        // MRC-17 (#496): -B and PYTHONDONTWRITEBYTECODE. Without them this
        // one check left 8-20 KB of .pyc in every home that took the entry,
        // bytes the store does not back.
        String out = Shell.captureQuiet(List.of(python.toString(), "-B", "-c",
                "import sys, importlib.metadata as m\n"
                        + "print(sys.prefix)\nprint(m.version(sys.argv[1]))", dist),
                Map.of("PYTHONDONTWRITEBYTECODE", "1"));
        if (out == null) throw new IOException("its interpreter does not start");
        List<String> lines = out.lines().toList();
        if (lines.size() < 2) throw new IOException("its interpreter printed " + out);
        if (!Path.of(lines.get(0)).toRealPath().equals(venv.toRealPath())) {
            throw new IOException("its interpreter runs with prefix " + lines.get(0));
        }
        if (!version.equals(lines.get(1).trim())) {
            throw new IOException("it holds " + dist + " " + lines.get(1).trim() + ", not "
                    + version);
        }
    }
}
