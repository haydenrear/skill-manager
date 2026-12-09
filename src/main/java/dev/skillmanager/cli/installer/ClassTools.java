package dev.skillmanager.cli.installer;

import dev.skillmanager.artifacts.ArtifactFreshness;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.pm.PackageManager;
import dev.skillmanager.pm.PackageManagerRuntime;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheGuard;
import dev.skillmanager.policy.CacheShape;
import dev.skillmanager.store.HomeCloner;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.TreeRecord;
import dev.skillmanager.util.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The tools a cache class holds in a home, as {@code cache apply} and
 * {@code cache report} need them (MRC-11, #474): which {@code cli-lock.toml}
 * row put which tree there, whether that row still describes the tree, what
 * the tree's shared store key is, and how to provision it again.
 *
 * <p>Each backend already knows these things about its own class
 * ({@link SkillScriptBackend}, {@link SharedUvTool}, {@link SharedNpmTree}).
 * This type asks them and adds no second opinion: the keys are the keys an
 * install in mode {@code shared} would compute, so an entry published from a
 * home's own tree is the entry the next home's install hits.
 */
public final class ClassTools {

    private ClassTools() {}

    /**
     * One tool of a class.
     *
     * @param tool            the lock row's tool name
     * @param unit            the unit that declares it, or the first requester
     * @param dep             the declaration, or null when no installed unit declares the row
     * @param slot            the home's shared-store slot name for it
     * @param trees           home-relative trees the tool occupies or would occupy
     * @param binary          the {@code bin/cli} name the row produces, or null
     * @param lockFingerprint the install fingerprint the row records, or null
     */
    public record Tool(CacheClass cls, String backend, String tool, String unit,
                       CliDependency dep, String slot, List<String> trees, String binary,
                       String lockFingerprint) {
        public String id() {
            return backend + ":" + tool;
        }
    }

    /** A tool's shared store key and the facts an entry published for it carries. */
    public record ShareKey(SharedStore.Key key, Map<String, String> facts) {}

    /** Why a tool's tree cannot be given to the shared store. */
    public static final class Unshareable extends IOException {
        public Unshareable(String message) {
            super(message);
        }
    }

    /** Whether {@code cls} is installed tool by tool, by a backend. */
    public static boolean hasBackend(CacheClass cls) {
        return cls == CacheClass.SKILL_SCRIPT || cls == CacheClass.UV_TOOLS || cls == CacheClass.NPM;
    }

    /** Every lock row of {@code cls} this home is responsible for, in lock order. */
    public static List<Tool> of(SkillStore store, CacheClass cls) throws IOException {
        List<Tool> out = new ArrayList<>();
        if (!hasBackend(cls)) return out;
        Map<String, ArtifactFreshness.CliProducer> producers = ArtifactFreshness.cliProducers(store);
        Path home = store.root().toAbsolutePath().normalize();
        for (CliLock.Entry row : CliLock.load(store).all()) {
            if (CacheGuard.classOfBackend(row.backend()) != cls || row.providedBySystem()) continue;
            ArtifactFreshness.CliProducer producer =
                    producers.get(ArtifactFreshness.lockKey(row.backend(), row.tool()));
            CliDependency dep = producer == null ? null : producer.dep();
            String unit = producer != null ? producer.unitName()
                    : row.requestedBy().isEmpty() ? null : row.requestedBy().get(0);
            String binary = row.binary() != null ? row.binary()
                    : cls == CacheClass.SKILL_SCRIPT ? row.tool() : null;
            Placement placed = placement(store, home, cls, unit, row.tool(), dep, binary);
            String slot = placed.slot();
            List<String> trees = placed.trees();
            out.add(new Tool(cls, row.backend(), row.tool(), unit, dep, slot, List.copyOf(trees),
                    binary, row.installFingerprint()));
        }
        return out;
    }

    /** Where a tool's trees are in a home, and the home's shared-store slot name for it. */
    private record Placement(String slot, List<String> trees) {}

    private static Placement placement(SkillStore store, Path home, CacheClass cls, String unit,
                                       String toolName, CliDependency dep, String binary) {
        List<String> trees = new ArrayList<>();
        String slot;
        switch (cls) {
            case SKILL_SCRIPT -> {
                slot = unit + "--" + (dep == null ? toolName : dep.name());
                Set<String> found = new LinkedHashSet<>();
                String conventional = "cache/skill-script-" + unit + "-" + toolName;
                if (Files.exists(home.resolve(conventional), LinkOption.NOFOLLOW_LINKS)) {
                    found.add(conventional);
                }
                if (binary != null) {
                    for (String rel : classTreesReferencedBy(home, store.cliBinDir().resolve(binary), cls)) {
                        found.add(rel);
                    }
                }
                if (found.isEmpty()) found.add(conventional);
                trees.addAll(found);
            }
            case UV_TOOLS -> {
                String dist = dep == null || dep.packageRef() == null ? toolName
                        : PipBackend.distributionName(dep.packageRef());
                slot = dist;
                trees.add("venvs/" + dist);
            }
            default -> {
                String name = dep == null || dep.packageRef() == null ? toolName
                        : NpmBackend.packageName(dep.packageRef());
                slot = SharedNpmTree.slot(unit, name);
                trees.add("npm/" + unit + "/lib/node_modules/" + name);
            }
        }
        return new Placement(slot, List.copyOf(trees));
    }

    /**
     * The home-relative trees whose contents are recorded when {@code tool}
     * is installed ({@link TreeRecord}). For npm that is the unit's whole
     * prefix: a global install writes the package, whatever it places beside
     * it, and the prefix's own {@code bin/} links, and all of it is what the
     * install produced.
     */
    public static List<String> recordRoots(Tool tool) {
        return tool.cls() == CacheClass.NPM ? List.of("npm/" + tool.unit()) : tool.trees();
    }

    /**
     * Record what the trees of {@code dep} hold, now that its backend has
     * finished writing them (MRC-17, #496). Called once per completed install
     * and never for a tool that was merely found present: a record made then
     * would vouch for whatever had been done to the tree since.
     *
     * <p>A record that cannot be written fails nothing. The tree then has no
     * record, and {@code cache apply} refuses to remove or publish it.
     */
    public static void recordInstalled(SkillStore store, CliDependency dep, String unit) {
        CacheClass cls = CacheGuard.classOfBackend(dep.backend());
        if (cls == null || !hasBackend(cls) || unit == null) return;
        Path home = store.root().toAbsolutePath().normalize();
        try {
            String toolName = dev.skillmanager.lock.RequestedVersion.of(dep).tool();
            String binary = null;
            for (var target : dep.install().values()) {
                if (binary == null && target.binary() != null && !target.binary().isBlank()) {
                    binary = target.binary();
                }
            }
            if (binary == null && dep.onPath() != null && !dep.onPath().isBlank()) binary = dep.onPath();
            if (binary == null && cls == CacheClass.SKILL_SCRIPT) binary = toolName;
            Placement placed = placement(store, home, cls, unit, toolName, dep, binary);
            List<String> roots = cls == CacheClass.NPM ? List.of("npm/" + unit) : placed.trees();
            for (String root : roots) {
                // A class tree that is a link is the parent home's, not this home's to describe.
                String classTree = CacheShape.treeOf(root);
                if (classTree != null && Files.isSymbolicLink(home.resolve(classTree))) continue;
                TreeRecord.record(home, root, "install");
            }
            recordEntryPoint(store, binary, "install");
        } catch (IOException | RuntimeException failed) {
            dev.skillmanager.util.Log.warn("cli: could not record what %s installed (%s); cache "
                    + "apply will not remove or publish its tree until it is installed again",
                    dep.name(), failed.getMessage());
        }
    }

    /**
     * Record the entry point {@code bin/cli/<binary>} as it stands, when it is
     * a regular file (MRC-21 #504, MAN-2). A wrapper an install writes there is
     * outside every tree record, so nothing could show that the file
     * {@code cache apply} was about to remove or replace was the one the
     * install wrote and not one edited since. A link holds no bytes of its own
     * and a cold shim is generated: neither is recorded.
     */
    public static void recordEntryPoint(SkillStore store, String binary, String by) {
        if (binary == null || binary.isBlank()) return;
        Path home = store.root().toAbsolutePath().normalize();
        Path entry = store.cliBinDir().resolve(binary);
        String rel = entryPointRel(binary);
        try {
            if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                    && !dev.skillmanager.artifacts.ColdArtifactShim.isCold(entry)) {
                TreeRecord.record(home, rel, by);
            } else {
                TreeRecord.forget(home, rel);
            }
        } catch (IOException | RuntimeException failed) {
            dev.skillmanager.util.Log.warn("cli: could not record the entry point %s (%s); cache "
                    + "apply keeps a copy of it aside before it removes or replaces it",
                    rel, failed.getMessage());
        }
    }

    /** Home-relative path of the entry point named {@code binary}. */
    public static String entryPointRel(String binary) {
        return "bin/cli/" + binary;
    }

    /** The class trees of {@code cls} that {@code shim} runs out of, home-relative. */
    private static List<String> classTreesReferencedBy(Path home, Path shim, CacheClass cls) {
        List<String> out = new ArrayList<>();
        if (!Files.exists(shim, LinkOption.NOFOLLOW_LINKS)) return out;
        for (String absolute : HomeCloner.referencesIn(shim, home)) {
            Path path = Path.of(absolute).toAbsolutePath().normalize();
            if (!path.startsWith(home) || path.equals(home)) continue;
            String rel = home.relativize(path).toString().replace('\\', '/');
            String tree = CacheShape.treeOf(rel);
            if (tree != null && CacheShape.classOf(tree) == cls && !out.contains(tree)) out.add(tree);
        }
        return out;
    }

    /**
     * The {@code bin/cli} entries that run out of the class tree {@code rel}:
     * a link whose target lies under it, or a wrapper that names a path under
     * it. Read lexically, so a tree that is a link is not followed.
     */
    public static List<String> binsInto(SkillStore store, String rel) {
        Path home = store.root().toAbsolutePath().normalize();
        Path tree = home.resolve(rel);
        List<String> out = new ArrayList<>();
        Path bin = store.cliBinDir();
        if (!Files.isDirectory(bin)) return out;
        try (Stream<Path> entries = Files.list(bin)) {
            for (Path entry : entries.sorted().toList()) {
                // A dot name is a copy kept or set aside beside an entry point
                // (.<name>.kept-*, .<name>.replaced-*), never an entry point.
                if (entry.getFileName().toString().startsWith(".")) continue;
                boolean into = false;
                if (Files.isSymbolicLink(entry)) {
                    Path hop = entry;
                    // bin/cli/x -> npm/<unit>/bin/x -> ../lib/node_modules/...:
                    // every hop is inside the home and none is followed by the OS.
                    for (int i = 0; i < 8 && Files.isSymbolicLink(hop); i++) {
                        Path target = Files.readSymbolicLink(hop);
                        hop = (target.isAbsolute() ? target : hop.getParent().resolve(target)).normalize();
                        if (hop.startsWith(tree)) {
                            into = true;
                            break;
                        }
                        if (!hop.startsWith(home)) break;
                    }
                } else if (Files.isRegularFile(entry)) {
                    for (String absolute : HomeCloner.referencesIn(entry, home)) {
                        if (Path.of(absolute).toAbsolutePath().normalize().startsWith(tree)) into = true;
                    }
                }
                if (into) out.add(entry.getFileName().toString());
            }
        } catch (IOException unreadable) {
            // An unreadable bin/cli names no entry this can vouch for.
        }
        return out;
    }

    /**
     * Content under the class tree {@code rel} that no lock row accounts for,
     * home-relative. Such content cannot be rebuilt from the lock.
     */
    public static List<String> unattributed(SkillStore store, CacheClass cls, String rel,
                                            List<Tool> tools) throws IOException {
        Path home = store.root().toAbsolutePath().normalize();
        Set<String> claimed = new LinkedHashSet<>();
        for (Tool tool : tools) claimed.addAll(tool.trees());
        List<String> out = new ArrayList<>();
        Path tree = home.resolve(rel);
        if (!Files.isDirectory(tree, LinkOption.NOFOLLOW_LINKS)) return out;
        switch (cls) {
            case SKILL_SCRIPT -> {
                if (!claimed.contains(rel)) out.add(rel);
            }
            case UV_TOOLS -> {
                for (Path child : children(tree)) {
                    String name = child.getFileName().toString();
                    if (name.startsWith(".") || !Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) continue;
                    if (!claimed.contains(rel + "/" + name)) out.add(rel + "/" + name);
                }
            }
            case NPM -> {
                for (Path unit : children(tree)) {
                    if (!Files.isDirectory(unit, LinkOption.NOFOLLOW_LINKS)) continue;
                    String unitRel = rel + "/" + unit.getFileName();
                    Path modules = unit.resolve("lib").resolve("node_modules");
                    if (!Files.isDirectory(modules)) {
                        boolean any = claimed.stream().anyMatch(c -> c.startsWith(unitRel + "/"));
                        if (!any && !children(unit).isEmpty()) out.add(unitRel);
                        continue;
                    }
                    for (Path pkg : children(modules)) {
                        String name = pkg.getFileName().toString();
                        if (name.startsWith(".")) continue;
                        List<String> packages = new ArrayList<>();
                        if (name.startsWith("@")) {
                            for (Path scoped : children(pkg)) {
                                packages.add("lib/node_modules/" + name + "/" + scoped.getFileName());
                            }
                        } else {
                            packages.add("lib/node_modules/" + name);
                        }
                        for (String each : packages) {
                            if (claimed.contains(unitRel + "/" + each)) continue;
                            // MRC-17 (#496): a package the unit's recorded
                            // install placed beside the one it declares (a
                            // dependency npm hoisted) is part of that install,
                            // not content nobody accounts for. The record is
                            // then what proves its bytes.
                            if (TreeRecord.covers(home, unitRel, each)) continue;
                            out.add(unitRel + "/" + each);
                        }
                    }
                }
            }
            default -> { }
        }
        return out;
    }

    private static List<Path> children(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.sorted().toList();
        }
    }

    /**
     * Whether the lock row still describes the tree: the install fingerprint
     * it records is the one the backend computes over this home's inputs now.
     * Then {@code skill-manager build} reproduces the tree from the lock.
     *
     * @return null when it does, else why not
     */
    public static String whyNotReproducible(SkillStore store, Tool tool) {
        if (tool.dep() == null) {
            return "no installed unit declares " + tool.id() + ", so nothing can rebuild it";
        }
        if (tool.lockFingerprint() == null) {
            return "cli-lock.toml records no install fingerprint for " + tool.id();
        }
        String now = new InstallerRegistry().fingerprintFor(tool.dep(), store, tool.unit()).value();
        if (!tool.lockFingerprint().equals(now)) {
            return "the inputs of " + tool.id() + " are not the ones cli-lock.toml records (the "
                    + "tree is stale or was changed), so the lock does not reproduce it";
        }
        return null;
    }

    /**
     * The key an install in mode shared would use for this tool's tree as it
     * stands in {@code store}, read from the tree itself.
     */
    public static ShareKey shareKey(SkillStore store, Tool tool) throws IOException {
        if (tool.dep() == null) {
            throw new Unshareable("no installed unit declares " + tool.id());
        }
        Path home = store.root().toAbsolutePath().normalize();
        Map<String, String> facts = new LinkedHashMap<>();
        switch (tool.cls()) {
            case SKILL_SCRIPT -> {
                if (SharedToolTree.resolvesShared(store, CacheClass.TOOLS, tool.unit(),
                        "cache apply of " + tool.id())) {
                    throw new Unshareable("tools is shared for " + tool.unit() + ", so its entry "
                            + "also holds what the script wrote under tools/, and a private "
                            + "install does not record that; `skill-manager build` rebuilds it "
                            + "into the store");
                }
                SkillScriptBackend.StoreIdentity identity;
                try {
                    identity = SkillScriptBackend.storeIdentity(store, tool.unit(), tool.dep(), false);
                } catch (IOException unreadable) {
                    throw new Unshareable(unreadable.getMessage());
                }
                if (!identity.installFingerprint().equals(tool.lockFingerprint())) {
                    throw new Unshareable("its install scripts are not the ones cli-lock.toml "
                            + "records, so the tree is not what the key for today's inputs names");
                }
                facts.put("unit", tool.unit());
                facts.put("tool", tool.dep().name());
                facts.put("platform", Platform.currentKey());
                facts.put("install_fingerprint", identity.installFingerprint());
                facts.put("published_from", "home tree (cache apply)");
                return new ShareKey(identity.key(), facts);
            }
            case UV_TOOLS -> {
                String pkg = tool.dep().packageRef();
                String dist = tool.slot();
                Path venv = home.resolve(tool.trees().get(0));
                String version = PipBackend.versionIn(venv, dist);
                if (version == null) {
                    throw new Unshareable("the version installed in " + tool.trees().get(0)
                            + " cannot be read");
                }
                String python = pythonVersion(venv);
                if (python == null) {
                    throw new Unshareable(tool.trees().get(0) + "/bin/python does not run, so the "
                            + "Python version the entry is keyed by is unknown");
                }
                facts.put("package", pkg);
                facts.put("distribution", dist);
                facts.put("resolved_version", version);
                facts.put("python", python);
                facts.put("platform", Platform.currentKey());
                facts.put("install_fingerprint", PipBackend.digest(pkg, version));
                facts.put("published_from", "home tree (cache apply)");
                return new ShareKey(new SharedStore.Key(CacheClass.UV_TOOLS.wire(),
                        SharedUvTool.storeFingerprint(pkg, version, python)), facts);
            }
            case NPM -> {
                String pkg = tool.dep().packageRef();
                String name = NpmBackend.packageName(pkg);
                String version = SharedNpmTree.installedVersion(home.resolve(tool.trees().get(0)));
                if (version == null) {
                    throw new Unshareable("the version installed in " + tool.trees().get(0)
                            + " cannot be read");
                }
                String node = new PackageManagerRuntime(store).currentVersion(PackageManager.NODE);
                facts.put("unit", tool.unit());
                facts.put("package", pkg);
                facts.put("package_name", name);
                facts.put("resolved_version", version);
                facts.put("platform", Platform.currentKey());
                facts.put("node", node == null ? "" : node);
                facts.put("install_fingerprint", NpmBackend.digest(pkg, version));
                facts.put("published_from", "home tree (cache apply)");
                return new ShareKey(new SharedStore.Key(CacheClass.NPM.wire(),
                        SharedNpmTree.storeFingerprint(tool.unit(), pkg, version, node)), facts);
            }
            default -> throw new Unshareable(tool.cls().wire() + " has no shared store form");
        }
    }

    /**
     * The store key this tool's inputs name in {@code store} now, whatever the
     * lock row or a materialized copy says; null when it cannot be computed.
     * A materialized copy whose recorded key is not this one was taken for
     * inputs the home no longer has (MRC-17, #496).
     */
    public static SharedStore.Key keyNow(SkillStore store, Tool tool) {
        if (tool.dep() == null) return null;
        try {
            if (tool.cls() == CacheClass.SKILL_SCRIPT) {
                boolean tools = SharedToolTree.resolvesShared(store, CacheClass.TOOLS, tool.unit(),
                        "cache apply of " + tool.id());
                return SkillScriptBackend.storeIdentity(store, tool.unit(), tool.dep(), tools).key();
            }
            return shareKey(store, tool).key();
        } catch (IOException | RuntimeException unknown) {
            return null;
        }
    }

    /** {@code cpython-3.13.1}, asked of the environment's own interpreter; null when it does not run. */
    private static String pythonVersion(Path venv) {
        Path python = venv.resolve("bin").resolve("python");
        if (!Files.isExecutable(python)) return null;
        try {
            String version = Shell.captureQuiet(List.of(python.toString(), "-c",
                    "import sys;print(sys.implementation.name+'-'"
                            + "+'.'.join(map(str,sys.version_info[:3])))"), Map.of());
            return version == null || version.isBlank() ? null : version.trim();
        } catch (IOException failed) {
            return null;
        }
    }

    /** Installs one tool again and writes its lock row, as {@code skill-manager build} does. */
    @FunctionalInterface
    public interface Provisioner {
        void provision(SkillStore store, Tool tool) throws IOException;
    }

    /** The real provisioner: the tool's own backend, forced, then the lock row. */
    public static void provision(SkillStore store, Tool tool) throws IOException {
        if (tool.dep() == null) {
            throw new IOException("no installed unit declares " + tool.id()
                    + ", so it cannot be provisioned");
        }
        InstallerRegistry registry = new InstallerRegistry();
        registry.installOne(tool.dep(), store, tool.unit(), true);
        CliLock lock = CliLock.load(store);
        CliInstallRecorder.record(lock, registry, tool.dep(), store, tool.unit());
        lock.save(store);
    }
}
