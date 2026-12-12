package dev.skillmanager.cli.installer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager.lock.Fingerprints;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;
import dev.skillmanager.util.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * An npm package tree in mode {@code shared} (MRC-9, #472):
 * {@code npm/<unit>/lib/node_modules/<package>} built once per key into the
 * {@link SharedStore} and copied into each home.
 *
 * <h2>What the entry is</h2>
 *
 * <p>One package directory, with the dependencies {@code npm install -g} nests
 * under it. Not the whole {@code npm/<unit>} prefix: a unit that declares two
 * npm packages installs both into one prefix, and an entry that owned the
 * prefix would remove the other package when it was placed. An install that
 * places anything beside the package is not shared at all (MRC-17): see
 * {@link #requireNothingBeside}.
 *
 * <h2>Key</h2>
 *
 * <p>The requesting unit (the tree's place in the home is
 * {@code npm/<unit>/...}), the declared spec verbatim, the version it resolves
 * to, the platform, and the bundled Node's version (a native addon is built
 * for one). The resolved version is known before anything is installed: an
 * exact spec ({@code name@1.2.3}) states it, and any other is put to the
 * registry ({@code npm view}), which installs nothing. When neither gives a
 * version the package is installed privately.
 *
 * <h2>After the copy</h2>
 *
 * <p>The store has rewritten the build directory to this home in every text
 * file. {@link #linkBins} then makes the prefix's {@code bin/} links from the
 * package's own {@code bin} declaration, the backend links those into
 * {@code bin/cli}, and {@link #verify} has Node read the installed manifest.
 */
final class SharedNpmTree {

    private static final CacheClass CLASS = CacheClass.NPM;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern EXACT_VERSION = Pattern.compile(
            "^\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?(\\+[0-9A-Za-z.-]+)?$");

    private SharedNpmTree() {}

    /** The version an exact spec states ({@code name@1.2.3}), or null. */
    static String pinnedVersion(String packageRef) {
        if (packageRef == null) return null;
        String spec = packageRef.trim();
        int at = spec.lastIndexOf('@');
        if (at <= 0) return null;
        String version = spec.substring(at + 1);
        return EXACT_VERSION.matcher(version).matches() ? version : null;
    }

    /** The version the registry gives {@code packageRef}, or null when it gives none. */
    static String resolveVersion(String npm, String packageRef, Map<String, String> env)
            throws IOException {
        String out = Shell.captureQuiet(List.of(npm, "view", packageRef, "version", "--json"), env);
        if (out == null || out.isBlank()) return null;
        try {
            JsonNode node = JSON.readTree(out);
            if (node.isArray() && !node.isEmpty()) node = node.get(node.size() - 1);
            String version = node.isTextual() ? node.asText() : null;
            return version != null && EXACT_VERSION.matcher(version).matches() ? version : null;
        } catch (IOException notJson) {
            return null;
        }
    }

    static String storeFingerprint(String unit, String packageRef, String resolvedVersion,
                                   String nodeVersion) {
        return Fingerprints.scheme("shared-store-npm-v1")
                .field("unit", unit)
                .field("package", packageRef)
                .field("resolved", resolvedVersion)
                .field("platform", Platform.currentKey())
                .field("node", nodeVersion)
                .hex();
    }

    static String slot(String unit, String packageName) {
        return SharedToolTree.slotName(unit + "--" + packageName);
    }

    /** {@code npm/<unit>/lib/node_modules/<package>} under {@code prefix}. */
    static Path packageDir(Path prefix, String packageName) {
        return prefix.resolve("lib").resolve("node_modules").resolve(packageName);
    }

    /**
     * Take the package tree from the shared store, building the entry first
     * when the store does not hold it.
     *
     * @return the outcome, or null when the package should be installed
     *         privately in this home; the reason has been said
     */
    static InstallOutcome install(CliDependency dep, SkillStore store, String unit, String pkg,
                                  String node, String npm, String nodeVersion,
                                  Map<String, String> env) throws IOException {
        String name = NpmBackend.packageName(pkg);
        String version = pinnedVersion(pkg);
        if (version == null) version = resolveVersion(npm, pkg, env);
        if (version == null) {
            return stayPrivate(dep, "the version '" + pkg + "' resolves to could not be "
                    + "determined without installing it, and the shared entry is keyed by it");
        }
        SharedStore.Key key = new SharedStore.Key(CLASS.wire(),
                storeFingerprint(unit, pkg, version, nodeVersion));
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("unit", unit);
        facts.put("package", pkg);
        facts.put("package_name", name);
        facts.put("resolved_version", version);
        facts.put("platform", Platform.currentKey());
        facts.put("node", nodeVersion == null ? "" : nodeVersion);
        facts.put("install_fingerprint", NpmBackend.digest(pkg, version));

        Path prefix = store.npmDir().resolve(unit);
        Path packageDir = packageDir(prefix, name);
        String slot = slot(unit, name);
        String resolved = version;
        SharedStore.Materialization made;
        try {
            made = SharedStore.open().obtain(key, slot, store.root(), store.root(), facts,
                    staging -> build(staging, store, unit, pkg, name, resolved, npm, env));
        } catch (SharedStore.NotRelocatableException | SharedToolTree.Refused cannot) {
            return stayPrivate(dep, cannot.getMessage());
        }

        List<Path> placed = new ArrayList<>(List.of(packageDir));
        try {
            List<String> bins = linkBins(prefix, packageDir, name);
            for (String bin : bins) placed.add(prefix.resolve("bin").resolve(bin));
            Fs.ensureDir(store.cliBinDir());
            for (String bin : bins) {
                Path link = store.cliBinDir().resolve(bin);
                ForeignBinLinks.placeLink(link, prefix.resolve("bin").resolve(bin));
                placed.add(link);
            }
            verify(node, packageDir, version);
            for (String bin : bins) {
                if (!Files.isExecutable(store.cliBinDir().resolve(bin))) {
                    throw new IOException("bin/cli/" + bin + " does not lead to an executable");
                }
            }
            if (bins.isEmpty()) {
                Log.warn("cli: npm package %s declares no bin, so nothing was linked into %s",
                        name, store.cliBinDir());
            }
        } catch (IOException | RuntimeException broken) {
            SharedToolTree.discard(store, CLASS, slot, placed);
            return stayPrivate(dep, "the copy of shared store entry " + SharedToolTree.shortKey(key)
                    + " does not run in this home (" + broken.getMessage() + "); it was removed");
        }
        Log.ok(made.built()
                        ? "cli: %s: built shared store entry %s (%s %s) and materialized it into "
                                + "this home"
                        : "cli: %s: materialized from shared store entry %s (%s %s); no install run",
                dep.name(), SharedToolTree.shortKey(key), name, version);
        return InstallOutcome.INSTALLED;
    }

    private static InstallOutcome stayPrivate(CliDependency dep, String reason) {
        Log.warn("cli: %s: npm is shared for this home, but %s. Installing it privately in "
                + "this home instead.", dep.name(), reason);
        return null;
    }

    /** Run {@code npm install -g} into the staging view of the home; the entry is the package. */
    private static List<String> build(Path staging, SkillStore store, String unit, String pkg,
                                      String name, String version, String npm,
                                      Map<String, String> env) throws IOException {
        Path prefix = staging.resolve(SharedToolTree.homeRelative(store, store.npmDir().resolve(unit)));
        Files.createDirectories(prefix);
        Log.step("cli: building shared store entry for npm %s", pkg);
        try {
            Shell.mustWithEnv(List.of(npm, "install", "-g", "--prefix", prefix.toString(), pkg), env);
        } catch (IOException failed) {
            // The private install is still to be tried, and it is what reports
            // a package that cannot be installed at all.
            throw new SharedToolTree.Refused("building the shared entry failed ("
                    + failed.getMessage() + ")");
        }

        Path packageDir = packageDir(prefix, name);
        if (Files.isSymbolicLink(packageDir)) {
            throw new SharedToolTree.Refused("npm installed '" + pkg + "' as a link to "
                    + Files.readSymbolicLink(packageDir) + ", not as a tree");
        }
        if (!Files.isDirectory(packageDir)) {
            throw new SharedToolTree.Refused("npm did not write lib/node_modules/" + name
                    + " for '" + pkg + "'");
        }
        String built = installedVersion(packageDir);
        if (!version.equals(built)) {
            throw new SharedToolTree.Refused("'" + pkg + "' installed version " + built
                    + " where " + version + " was resolved, so the tree is not the one the "
                    + "entry is keyed by");
        }
        requireNothingBeside(prefix, packageDir, name, pkg);
        requireLinksStayInside(packageDir, staging);
        SharedToolTree.requireRelocatable(packageDir, staging, p -> false);
        // The prefix's bin/ links are made in each home; only the package is the entry.
        SharedToolTree.pruneTo(staging, packageDir);
        return List.of(staging.relativize(packageDir).toString().replace('\\', '/'));
    }

    /**
     * The entry is the package directory, and everything else in the staging
     * prefix is pruned. So anything the install placed BESIDE the package under
     * {@code lib/node_modules} would be lost to every home that takes the entry
     * (MRC-17, #496).
     *
     * <p>A global install nests a package's dependencies under the package
     * ({@code lib/node_modules/<pkg>/node_modules}); measured with npm 10 and
     * 11 on {@code rimraf@5.0.5} and {@code @moonrepo/cli@2.6.8}, whose
     * platform binary is a separate package, nothing is placed beside it. This
     * refuses the case that would break that: the package then installs
     * privately, whole, instead of being shared without what it needs.
     */
    private static void requireNothingBeside(Path prefix, Path packageDir, String name, String pkg)
            throws IOException {
        Path modules = prefix.resolve("lib").resolve("node_modules");
        Path own = packageDir.toAbsolutePath().normalize();
        List<String> beside = new ArrayList<>();
        try (var top = Files.list(modules)) {
            for (Path entry : top.sorted().toList()) {
                String entryName = entry.getFileName().toString();
                if (entryName.startsWith(".")) continue;
                if (entryName.startsWith("@") && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    try (var scoped = Files.list(entry)) {
                        for (Path each : scoped.sorted().toList()) {
                            if (!each.toAbsolutePath().normalize().equals(own)) {
                                beside.add(entryName + "/" + each.getFileName());
                            }
                        }
                    }
                } else if (!entry.toAbsolutePath().normalize().equals(own)) {
                    beside.add(entryName);
                }
            }
        }
        if (!beside.isEmpty()) {
            throw new SharedToolTree.Refused("npm placed " + String.join(", ", beside)
                    + " beside lib/node_modules/" + name + " for '" + pkg + "', and a shared "
                    + "entry holds the package directory alone, so it would not hold them");
        }
    }

    /** A relative link that leaves the package would dangle in a copy of the package alone. */
    private static void requireLinksStayInside(Path packageDir, Path staging) throws IOException {
        Path root = packageDir.toAbsolutePath().normalize();
        try (var walk = Files.walk(packageDir)) {
            for (Path link : walk.filter(Files::isSymbolicLink).toList()) {
                Path target = Files.readSymbolicLink(link);
                if (target.isAbsolute()) continue;
                Path resolved = link.toAbsolutePath().getParent().resolve(target).normalize();
                if (!resolved.startsWith(root)) {
                    throw new SharedToolTree.Refused(packageDir.getFileName() + "/"
                            + packageDir.relativize(link) + " links outside the package ("
                            + target + ")");
                }
            }
        }
    }

    /** The {@code version} in the package's own manifest, or null. */
    static String installedVersion(Path packageDir) {
        Path manifest = packageDir.resolve("package.json");
        if (!Files.isRegularFile(manifest)) return null;
        try {
            JsonNode version = JSON.readTree(manifest.toFile()).get("version");
            return version == null || !version.isTextual() ? null : version.asText();
        } catch (IOException unreadable) {
            return null;
        }
    }

    // ----------------------------------------------------------------- repair

    /**
     * Make {@code <prefix>/bin/<name>} for each executable the package
     * declares, as {@code npm install -g} does: a relative link to the file
     * under {@code lib/node_modules}. Returns the names linked.
     */
    static List<String> linkBins(Path prefix, Path packageDir, String packageName)
            throws IOException {
        JsonNode bin = JSON.readTree(packageDir.resolve("package.json").toFile()).get("bin");
        Map<String, String> declared = new LinkedHashMap<>();
        if (bin != null && bin.isTextual()) {
            declared.put(packageName.substring(packageName.lastIndexOf('/') + 1), bin.asText());
        } else if (bin != null && bin.isObject()) {
            bin.fields().forEachRemaining(e -> {
                if (e.getValue().isTextual()) declared.put(e.getKey(), e.getValue().asText());
            });
        }
        List<String> names = new ArrayList<>();
        if (declared.isEmpty()) return names;
        Path binDir = prefix.resolve("bin");
        Files.createDirectories(binDir);
        Path root = packageDir.toAbsolutePath().normalize();
        for (Map.Entry<String, String> entry : declared.entrySet()) {
            String name = entry.getKey();
            if (name.isBlank() || name.contains("/") || name.contains("\\")) {
                throw new IOException("package.json declares a bin named '" + name + "'");
            }
            Path target = root.resolve(entry.getValue()).normalize();
            if (!target.startsWith(root) || !Files.isRegularFile(target)) {
                throw new IOException("package.json's bin '" + name + "' names "
                        + entry.getValue() + ", which is not a file of the package");
            }
            Fs.makeExecutable(target);
            Path link = binDir.resolve(name);
            Files.deleteIfExists(link);
            Files.createSymbolicLink(link,
                    binDir.toAbsolutePath().normalize().relativize(target));
            names.add(name);
        }
        return names;
    }

    /** Have Node read the copied package's manifest: Node starts and the tree is the keyed version. */
    static void verify(String node, Path packageDir, String version) throws IOException {
        if (!Files.isDirectory(packageDir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(packageDir + " is not a directory");
        }
        String out = Shell.captureQuiet(List.of(node, "-e",
                "process.stdout.write(String(require(process.argv[1]).version))",
                packageDir.resolve("package.json").toString()), Map.of());
        if (out == null) throw new IOException("node could not read its package.json");
        if (!version.equals(out.trim())) {
            throw new IOException("it holds version " + out.trim() + ", not " + version);
        }
    }
}
