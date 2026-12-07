package dev.skillmanager.commands;

import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.policy.CacheResolver.Decision;
import dev.skillmanager.policy.CacheResolver.DirDecision;
import dev.skillmanager.policy.CacheResolver.Layer;
import dev.skillmanager.policy.HomePolicy;
import dev.skillmanager.store.NotAHomeException;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * {@code skill-manager cache} — a home's cache description: what each cache
 * class resolves to, which layer decided it, and the two verbs that write the
 * home's own layer.
 *
 * <p><b>Nothing here moves a byte of a class's tree.</b> {@code describe}
 * reads; {@code set} and {@code profile} write the {@code [cache]} table of
 * {@code home.policy.toml} and nothing else. Changing the description changes
 * what a class resolves to; making the home match is {@code home clone}
 * (MRC-8) and {@code cache apply} (MRC-11).
 *
 * <p>{@code cache store} (MRC-7) is about the per-user {@link SharedStore}, not
 * a home: {@code list} reads it and {@code prune} removes the entries no home
 * references.
 *
 * @see CacheDescription
 * @see CacheResolver
 */
@Command(name = "cache",
        description = "Describe and set this home's cache description: the mode of each cache "
                + "class and the layer that decided it.",
        subcommands = {
                CacheCommand.DescribeCmd.class,
                CacheCommand.SetCmd.class,
                CacheCommand.ProfileCmd.class,
                CacheCommand.StoreCmd.class
        })
public final class CacheCommand implements Callable<Integer> {

    /** {@code cache describe --json}'s {@code schema}. Adding a field keeps it; renaming one bumps it. */
    public static final int SCHEMA = 1;

    /** A refusal: the request was understood and is not allowed here. */
    public static final int REFUSED_EXIT_CODE = 1;

    /** A name that is not a class, a mode or a profile. */
    public static final int UNKNOWN_NAME_EXIT_CODE = 2;

    @Spec CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(System.out);
        return 0;
    }

    // --------------------------------------------------------------- describe

    @Command(name = "describe",
            description = "Print, for each cache class and each declared directory, the "
                    + "effective mode, the layer that decided it and what the class occupies "
                    + "in this home. Reads only.")
    public static final class DescribeCmd implements Callable<Integer> {

        @Option(names = "--home",
                description = "Skill Manager home to describe. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        private final SkillStore injectedStore;

        public DescribeCmd() { this(null); }

        public DescribeCmd(SkillStore injectedStore) { this.injectedStore = injectedStore; }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "cache describe");
            if (store == null) {
                if (json) JsonOutput.print(error("not_a_home", "not a Skill Manager home"));
                return NotAHomeException.EXIT_CODE;
            }
            CacheResolver resolver;
            try {
                resolver = CacheResolver.forHome(store);
            } catch (IOException unreadable) {
                Log.error("%s", unreadable.getMessage());
                if (json) JsonOutput.print(error("unreadable_description", unreadable.getMessage()));
                return REFUSED_EXIT_CODE;
            }
            Map<String, Object> report = report(store, resolver);
            if (json) return JsonOutput.print(report) ? 0 : 2;
            renderHuman(report);
            return 0;
        }
    }

    // -------------------------------------------------------------------- set

    @Command(name = "set",
            description = "Set one cache class's mode in this home's own layer (the [cache] "
                    + "table of " + HomePolicy.FILENAME + "). Writes the description only: "
                    + "no tree in the home is moved.")
    public static final class SetCmd implements Callable<Integer> {

        @Parameters(index = "0", paramLabel = "<class>",
                description = "skill-script, uv-tools, npm, tools, pm, units or repos.")
        String cacheClass;

        @Parameters(index = "1", paramLabel = "<mode>",
                description = "private, shared, link, lazy or none; or unset to clear the "
                        + "home's entry for the class.")
        String mode;

        @Option(names = "--home",
                description = "Skill Manager home to write. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        private final SkillStore injectedStore;

        public SetCmd() { this(null); }

        public SetCmd(SkillStore injectedStore) { this.injectedStore = injectedStore; }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "cache set");
            if (store == null) return NotAHomeException.EXIT_CODE;
            CacheClass cls = CacheClass.parse(cacheClass);
            if (cls == null) {
                Log.error("unknown cache class \"%s\"; expected one of %s",
                        cacheClass, CacheClass.wireNames());
                return UNKNOWN_NAME_EXIT_CODE;
            }
            boolean clear = "unset".equals(mode);
            Mode wanted = clear ? null : Mode.parse(mode);
            if (!clear && wanted == null) {
                Log.error("unknown cache mode \"%s\"; expected one of %s, or unset",
                        mode, Mode.wireNames());
                return UNKNOWN_NAME_EXIT_CODE;
            }
            try {
                if (wanted != null) {
                    String refusal = refusal(store, cls, wanted);
                    if (refusal != null) {
                        Log.error("cache set %s %s refused: %s", cls.wire(), wanted.wire(), refusal);
                        return REFUSED_EXIT_CODE;
                    }
                }
                CacheDescription.HomeFile file = CacheDescription.HomeFile.read(store);
                // Writing the class replaces the choice made when the home was
                // created, or that choice could never be changed.
                CacheDescription creation = file.creation().mode(cls) == null
                        ? file.creation() : file.creation().withClass(cls, null);
                new CacheDescription.HomeFile(creation, file.own().withClass(cls, wanted)).write(store);
                Decision now = CacheResolver.forHome(store).resolve(cls);
                Log.ok("%s: %s is %s in this home's own layer; it resolves to %s (decided by %s)",
                        HomePolicy.file(store), cls.wire(), clear ? "unset" : wanted.wire(),
                        now.mode().wire(), now.layer().wire());
                Log.info("  description only: nothing in %s was moved", store.root());
                return 0;
            } catch (IOException failed) {
                Log.error("%s", failed.getMessage());
                return REFUSED_EXIT_CODE;
            }
        }
    }

    // ---------------------------------------------------------------- profile

    @Command(name = "profile",
            description = "Select a cache profile as this home's own layer: full (every class "
                    + "private, the default), cheap, or one a manifest defines under "
                    + "[cache.profile.<name>]. Replaces the home's per-class entries. Writes the "
                    + "description only: no tree in the home is moved.")
    public static final class ProfileCmd implements Callable<Integer> {

        @Parameters(index = "0", paramLabel = "<name>", description = "The profile to select.")
        String name;

        @Option(names = "--home",
                description = "Skill Manager home to write. Defaults to $SKILL_MANAGER_HOME.")
        Path home;

        private final SkillStore injectedStore;

        public ProfileCmd() { this(null); }

        public ProfileCmd(SkillStore injectedStore) { this.injectedStore = injectedStore; }

        @Override
        public Integer call() {
            SkillStore store = requireHome(injectedStore, home, "cache profile");
            if (store == null) return NotAHomeException.EXIT_CODE;
            try {
                CacheResolver resolver = CacheResolver.forHome(store);
                Map<CacheClass, Mode> body = resolver.profile(name);
                if (body == null) {
                    Log.error("unknown cache profile \"%s\"; known here: %s",
                            name, String.join(", ", resolver.profileNames()));
                    return UNKNOWN_NAME_EXIT_CODE;
                }
                // Grouped by reason: `cheap` in a parentless home is one refusal
                // about six classes, not six refusals.
                Map<String, List<String>> refused = new LinkedHashMap<>();
                for (Map.Entry<CacheClass, Mode> entry : body.entrySet()) {
                    String refusal = refusal(store, entry.getKey(), entry.getValue());
                    if (refusal != null) {
                        refused.computeIfAbsent(refusal, r -> new ArrayList<>())
                                .add(entry.getKey().wire() + " = " + entry.getValue().wire());
                    }
                }
                if (!refused.isEmpty()) {
                    Log.error("cache profile %s refused; this home cannot honour:", name);
                    refused.forEach((reason, entries) ->
                            Log.error("  %s: %s", String.join(", ", entries), reason));
                    return REFUSED_EXIT_CODE;
                }
                CacheDescription.HomeFile file = CacheDescription.HomeFile.read(store);
                // The home's file resolves `use` against its own definitions and
                // the built-ins, so a profile another layer defines is carried in.
                boolean carried = CacheDescription.builtinProfile(name) == null
                        && !file.own().profiles().containsKey(name);
                CacheDescription creation = file.creation();
                for (CacheClass cls : body.keySet()) {
                    if (creation.mode(cls) != null) creation = creation.withClass(cls, null);
                }
                new CacheDescription.HomeFile(creation,
                        file.own().withProfile(name, carried ? body : null)).write(store);
                Log.ok("%s: this home's own layer is profile %s", HomePolicy.file(store), name);
                Log.info("  description only: nothing in %s was moved", store.root());
                return 0;
            } catch (IOException failed) {
                Log.error("%s", failed.getMessage());
                return REFUSED_EXIT_CODE;
            }
        }
    }

    // ------------------------------------------------------------------ store

    /** {@code cache store list --json} and {@code cache store prune --json}. */
    public static final int STORE_SCHEMA = 1;

    @Command(name = "store",
            description = "The per-user shared store: entries a cache class in mode shared was "
                    + "built into once, and the homes that hold a copy of each.",
            subcommands = {
                    CacheCommand.StoreListCmd.class,
                    CacheCommand.StorePruneCmd.class
            })
    public static final class StoreCmd implements Callable<Integer> {

        @Spec CommandSpec spec;

        @Override
        public Integer call() {
            spec.commandLine().usage(System.out);
            return 0;
        }
    }

    @Command(name = "list",
            description = "List the shared store's entries: class, fingerprint, size, and the "
                    + "homes that materialized each. Reads only.")
    public static final class StoreListCmd implements Callable<Integer> {

        @Option(names = "--store",
                description = "Shared store directory. Defaults to $" + SharedStore.ENV
                        + ", then the user's cache directory.")
        Path storeDir;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        @Override
        public Integer call() {
            SharedStore shared = storeDir != null ? SharedStore.at(storeDir) : SharedStore.open();
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", STORE_SCHEMA);
            report.put("store", shared.root().toString());
            List<Map<String, Object>> entries = new ArrayList<>();
            for (SharedStore.Entry entry : shared.list()) {
                entries.add(storeEntry(shared, entry));
            }
            report.put("entries", entries);
            if (json) return JsonOutput.print(report) ? 0 : 2;
            System.out.println("store: " + shared.root());
            if (entries.isEmpty()) {
                System.out.println("(no entries)");
                return 0;
            }
            for (Map<String, Object> entry : entries) {
                System.out.printf("%s/%s  %d files  %d bytes  built %s%n",
                        entry.get("class"), entry.get("fingerprint"), entry.get("files"),
                        entry.get("bytes"), entry.get("built_at"));
                System.out.println("  provides:   " + entry.get("outputs"));
                if (!((Map<?, ?>) entry.get("facts")).isEmpty()) {
                    System.out.println("  facts:      " + entry.get("facts"));
                }
                List<?> references = (List<?>) entry.get("references");
                if (references.isEmpty()) {
                    System.out.println("  referenced: by no home (cache store prune removes it)");
                }
                for (Object each : references) {
                    Map<?, ?> reference = (Map<?, ?>) each;
                    System.out.println("  referenced: " + reference.get("home") + " ("
                            + reference.get("slot") + ")"
                            + (Boolean.TRUE.equals(reference.get("live")) ? ""
                                    : " — stale: that home no longer holds the copy"));
                }
            }
            return 0;
        }
    }

    @Command(name = "prune",
            description = "Remove shared store entries no home references. An entry a home "
                    + "materialized stays for as long as that home's copy stands.")
    public static final class StorePruneCmd implements Callable<Integer> {

        @Option(names = "--store",
                description = "Shared store directory. Defaults to $" + SharedStore.ENV
                        + ", then the user's cache directory.")
        Path storeDir;

        @Option(names = "--dry-run", description = "Report what would be removed; remove nothing.")
        boolean dryRun;

        @Option(names = "--json", description = "Emit machine-readable JSON.")
        boolean json;

        @Override
        public Integer call() {
            SharedStore shared = storeDir != null ? SharedStore.at(storeDir) : SharedStore.open();
            SharedStore.PruneReport pruned;
            try {
                pruned = shared.prune(dryRun);
            } catch (IOException failed) {
                Log.error("cache store prune: %s", failed.getMessage());
                if (json) JsonOutput.print(error("prune_failed", failed.getMessage()));
                return REFUSED_EXIT_CODE;
            }
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", STORE_SCHEMA);
            report.put("store", shared.root().toString());
            report.put("dry_run", pruned.dryRun());
            report.put("removed", pruned.removed().stream().map(CacheCommand::storeKey).toList());
            report.put("kept", pruned.kept().stream().map(CacheCommand::storeKey).toList());
            List<Map<String, Object>> stale = new ArrayList<>();
            for (SharedStore.Reference reference : pruned.staleReferences()) {
                Map<String, Object> row = storeReference(reference);
                row.put("class", reference.key().cacheClass());
                row.put("fingerprint", reference.key().fingerprint());
                stale.add(row);
            }
            report.put("stale_references", stale);
            report.put("bytes_removed", pruned.bytesRemoved());
            if (json) return JsonOutput.print(report) ? 0 : 2;
            String verb = pruned.dryRun() ? "would remove" : "removed";
            System.out.println("store: " + shared.root());
            for (SharedStore.Entry entry : pruned.removed()) {
                System.out.println(verb + " " + entry.key() + " (" + entry.bytes() + " bytes)");
            }
            for (SharedStore.Entry entry : pruned.kept()) {
                System.out.println("kept " + entry.key() + " (referenced)");
            }
            System.out.println(verb + " " + pruned.removed().size() + " entr"
                    + (pruned.removed().size() == 1 ? "y" : "ies") + ", " + pruned.bytesRemoved()
                    + " bytes; kept " + pruned.kept().size() + "; "
                    + pruned.staleReferences().size() + " stale reference record(s)");
            return 0;
        }
    }

    private static Map<String, Object> storeKey(SharedStore.Entry entry) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("class", entry.key().cacheClass());
        out.put("fingerprint", entry.key().fingerprint());
        out.put("bytes", entry.bytes());
        return out;
    }

    private static Map<String, Object> storeReference(SharedStore.Reference reference) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("home", reference.home().toString());
        out.put("slot", reference.slot());
        out.put("live", reference.live());
        out.put("materialized_at", reference.materializedAt());
        return out;
    }

    private static Map<String, Object> storeEntry(SharedStore shared, SharedStore.Entry entry) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("class", entry.key().cacheClass());
        out.put("fingerprint", entry.key().fingerprint());
        out.put("built_at", entry.builtAt());
        out.put("files", entry.files());
        out.put("bytes", entry.bytes());
        out.put("outputs", entry.outputs());
        out.put("facts", entry.facts());
        List<Map<String, Object>> references = new ArrayList<>();
        boolean referenced = false;
        for (SharedStore.Reference reference : shared.references(entry.key())) {
            references.add(storeReference(reference));
            referenced |= reference.live();
        }
        out.put("referenced", referenced);
        out.put("references", references);
        return out;
    }

    // ---------------------------------------------------------------- shared

    /**
     * Why {@code store}'s own layer may not say {@code cls = mode}, or null.
     * The class's own limits first, then the home's: a link needs a parent.
     */
    static String refusal(SkillStore store, CacheClass cls, Mode mode) {
        String byClass = cls.whyNot(mode);
        if (byClass != null) return byClass;
        if (mode == Mode.LINK && CacheResolver.parentHome(store) == null) {
            return "link names the parent home's copy, and " + store.root() + " has no parent "
                    + "home (it is the operator root, or no existing home is recorded as the "
                    + "one it was cloned from)";
        }
        return null;
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("error", code);
        out.put("message", message);
        return out;
    }

    private static SkillStore requireHome(SkillStore injected, Path home, String role) {
        SkillStore store = injected != null ? injected
                : home != null ? new SkillStore(home.toAbsolutePath().normalize())
                : SkillStore.defaultStore();
        if (store.isHome()) return store;
        Log.error("%s: %s is not a Skill Manager home", role, store.root());
        return null;
    }

    /**
     * One line per class for another command's report: {@code home describe}
     * prints these under its own heading.
     */
    static List<String> summaryLines(CacheResolver resolver) {
        List<String> lines = new ArrayList<>();
        for (CacheClass cls : CacheClass.values()) {
            Decision d = resolver.resolve(cls);
            lines.add(String.format("%-13s %-8s (decided by %s: %s)",
                    cls.wire(), d.mode().wire(), d.layer().wire(), d.source()));
        }
        return lines;
    }

    /**
     * The class a {@code cli-shim:<backend>/<tool>} artifact runs out of, or
     * null: for another kind of artifact, and for a backend that provisions
     * nothing in the home (brew).
     */
    static CacheClass classOfShim(String artifactId) {
        String prefix = "cli-shim:";
        if (artifactId == null || !artifactId.startsWith(prefix)) return null;
        int slash = artifactId.indexOf('/', prefix.length());
        if (slash < 0) return null;
        return switch (artifactId.substring(prefix.length(), slash)) {
            case "skill-script" -> CacheClass.SKILL_SCRIPT;
            case "pip" -> CacheClass.UV_TOOLS;
            case "npm" -> CacheClass.NPM;
            default -> null;
        };
    }

    /** The class whose tree holds the home-relative {@code path}, or null. */
    static CacheClass classOf(String path) {
        if (path == null) return null;
        String rel = path.startsWith("./") ? path.substring(2) : path;
        for (CacheClass cls : CacheClass.values()) {
            for (String pattern : cls.paths()) {
                if (pattern.endsWith("*")) {
                    if (rel.startsWith(pattern.substring(0, pattern.length() - 1))) return cls;
                } else if (rel.equals(pattern) || rel.startsWith(pattern + "/")) {
                    return cls;
                }
            }
        }
        return null;
    }

    /** The {@code cache describe --json} document. Field names are the contract. */
    static Map<String, Object> report(SkillStore store, CacheResolver resolver) {
        Path root = store.root().toAbsolutePath().normalize();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", SCHEMA);
        report.put("home", root.toString());
        report.put("root_home", HomePolicy.isRootHome(store));
        report.put("parent_home",
                resolver.parentHome() == null ? null : resolver.parentHome().toString());

        Map<String, Object> layers = new LinkedHashMap<>();
        layers.put(Layer.CREATION.wire(), layer(resolver.creation()));
        layers.put(Layer.HOME.wire(), layer(resolver.home()));
        layers.put(Layer.PROJECT.wire(), layer(resolver.project()));
        layers.put(Layer.MONOREPO.wire(), layer(resolver.monorepo()));
        Map<String, Object> units = new LinkedHashMap<>();
        units.put("present", !resolver.units().isEmpty());
        List<String> sources = new ArrayList<>();
        resolver.units().forEach((name, d) -> sources.add(name + " (" + d.origin() + ")"));
        units.put("source", sources.isEmpty() ? null : String.join("; ", sources));
        units.put("use", null);
        layers.put(Layer.UNIT.wire(), units);
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("present", true);
        fallback.put("source", "built-in profile " + CacheDescription.PROFILE_FULL);
        fallback.put("use", CacheDescription.PROFILE_FULL);
        layers.put(Layer.DEFAULT.wire(), fallback);
        report.put("layers", layers);

        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("declared", resolver.lazyArtifacts());
        legacy.put("effective", resolver.lazyArtifacts() != null
                ? resolver.lazyArtifacts() : HomePolicy.lazyArtifactsDefault(store));
        report.put("lazy_artifacts", legacy);

        List<Map<String, Object>> classes = new ArrayList<>();
        for (CacheClass cls : CacheClass.values()) {
            Decision d = resolver.resolve(cls);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", cls.wire());
            row.put("mode", d.mode().wire());
            row.put("layer", d.layer().wire());
            row.put("source", d.source());
            row.put("notes", d.notes());
            Map<String, Object> declared = new LinkedHashMap<>();
            for (Layer layer : Layer.values()) {
                Mode said = resolver.declared(layer, cls);
                declared.put(layer.wire(), said == null ? null : said.wire());
            }
            row.put("declared", declared);
            Map<String, String> byUnit = new LinkedHashMap<>();
            resolver.unitsNaming(cls).forEach((unit, m) -> byUnit.put(unit, m.wire()));
            row.put("units", byUnit);
            // MRC-9: what `shared` does for this class, said wherever the home
            // or one of its units says shared. Null otherwise.
            row.put("shared_effect", d.mode() == Mode.SHARED || byUnit.containsValue("shared")
                    ? sharedEffect(cls) : null);
            row.put("occupies", occupies(root, cls));
            classes.add(row);
        }
        report.put("classes", classes);

        List<Map<String, Object>> dirs = new ArrayList<>();
        for (DirDecision d : resolver.dirs()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", d.dir().name());
            row.put("path", d.dir().path());
            row.put("declared_by", d.declaredBy().wire());
            row.put("declared_in", d.declaredIn());
            row.put("mode", d.decision().mode().wire());
            row.put("layer", d.decision().layer().wire());
            row.put("source", d.decision().source());
            row.put("notes", d.decision().notes());
            row.put("env", d.dir().env());
            row.put("occupies", List.of(entry(d.path(), d.path().toString())));
            dirs.add(row);
        }
        report.put("dirs", dirs);

        Map<String, Object> profiles = new LinkedHashMap<>();
        for (String name : resolver.profileNames()) {
            Map<String, String> body = new LinkedHashMap<>();
            resolver.profile(name).forEach((c, m) -> body.put(c.wire(), m.wire()));
            profiles.put(name, body);
        }
        report.put("profiles", profiles);
        report.put("problems", resolver.problems());
        return report;
    }

    /**
     * What mode {@code shared} does for {@code cls}. For {@code pm} it is
     * accepted and changes nothing, and this is where a reader is told so.
     */
    static String sharedEffect(CacheClass cls) {
        return switch (cls) {
            case SKILL_SCRIPT -> "built once per fingerprint in the per-user shared store and "
                    + "copied into this home";
            case UV_TOOLS -> "venvs/<tool> is built once per spec, resolved version, Python "
                    + "version and platform in the per-user shared store and copied into this "
                    + "home; a tool whose version cannot be resolved before installing, or whose "
                    + "tree cannot be relocated, is installed privately with a warning";
            case NPM -> "npm/<unit>/lib/node_modules/<package> is built once per unit, spec, "
                    + "resolved version, Node version and platform in the per-user shared store "
                    + "and copied into this home; a package whose version cannot be resolved "
                    + "before installing, or whose tree cannot be relocated, is installed "
                    + "privately with a warning";
            case TOOLS -> "what a skill-script installer writes under tools/ is held in that "
                    + "script's shared store entry and copied with it; this takes effect only "
                    + "for a unit whose skill-script class is also shared";
            case PM -> "no effect: pm/ is carried by `home clone`, which already shares its "
                    + "blocks with the parent home on a copy-on-write filesystem (measured: 0 "
                    + "private bytes of 203 MB), so a store entry would add a second copy of the "
                    + "same sharing and a path-repair step for no disk. pm/ stays this home's "
                    + "own, exactly as in mode private";
            case UNITS, REPOS -> null;
        };
    }

    private static Map<String, Object> layer(CacheDescription d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("present", !d.isEmpty());
        out.put("source", d.isEmpty() ? null : d.origin());
        out.put("use", d.use());
        return out;
    }

    /** What {@code cls} holds under {@code root}: one row per path, present or not. */
    private static List<Map<String, Object>> occupies(Path root, CacheClass cls) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String pattern : cls.paths()) {
            if (!pattern.endsWith("*")) {
                out.add(entry(root.resolve(pattern), pattern));
                continue;
            }
            Path parent = root.resolve(pattern).getParent();
            String prefix = pattern.substring(pattern.lastIndexOf('/') + 1, pattern.length() - 1);
            List<Path> matches = new ArrayList<>();
            if (Files.isDirectory(parent)) {
                try (Stream<Path> entries = Files.list(parent)) {
                    entries.filter(p -> p.getFileName().toString().startsWith(prefix))
                            .sorted().forEach(matches::add);
                } catch (IOException unreadable) {
                    // Reported as absent below; a report does not fail on one directory.
                }
            }
            if (matches.isEmpty()) out.add(entry(root.resolve(pattern), pattern));
            for (Path match : matches) out.add(entry(match, root.relativize(match).toString()));
        }
        return out;
    }

    private static Map<String, Object> entry(Path path, String shown) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", shown);
        String kind = Files.isSymbolicLink(path) ? "link"
                : Files.isDirectory(path) ? "directory"
                : Files.exists(path) ? "file" : "absent";
        out.put("kind", kind);
        long entries = 0;
        if (Files.isDirectory(path)) {
            try (Stream<Path> children = Files.list(path)) {
                entries = children.count();
            } catch (IOException unreadable) {
                entries = 0;
            }
        }
        out.put("entries", entries);
        String target = null;
        if ("link".equals(kind)) {
            try {
                target = Files.readSymbolicLink(path).toString();
            } catch (IOException unreadable) {
                target = null;
            }
        }
        out.put("link_target", target);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void renderHuman(Map<String, Object> report) {
        System.out.println("home:           " + report.get("home"));
        Object parent = report.get("parent_home");
        System.out.println("parent home:    " + (parent == null
                ? "(none; link cannot be honoured here)" : parent));
        Map<String, Object> legacy = (Map<String, Object>) report.get("lazy_artifacts");
        System.out.println("lazy_artifacts: " + (legacy.get("declared") == null
                ? "not declared (it says nothing about any class; the tier default is "
                        + legacy.get("effective") + ")"
                : legacy.get("declared") + " (declared; the home's own layer for "
                        + "skill-script, uv-tools, npm, tools and pm unless [cache] names the class)"));
        System.out.println();
        System.out.printf("%-13s %-8s %-10s %s%n", "CLASS", "MODE", "DECIDED BY", "SOURCE");
        for (Map<String, Object> row : (List<Map<String, Object>>) report.get("classes")) {
            System.out.printf("%-13s %-8s %-10s %s%n",
                    row.get("class"), row.get("mode"), row.get("layer"), row.get("source"));
            printOccupies((List<Map<String, Object>>) row.get("occupies"));
            if (row.get("shared_effect") != null) {
                System.out.println("    shared: " + row.get("shared_effect"));
            }
            for (String note : (List<String>) row.get("notes")) System.out.println("    note: " + note);
        }
        List<Map<String, Object>> dirs = (List<Map<String, Object>>) report.get("dirs");
        System.out.println();
        if (dirs.isEmpty()) {
            System.out.println("declared directories: none");
        } else {
            System.out.printf("%-13s %-8s %-10s %s%n", "DIRECTORY", "MODE", "DECIDED BY", "SOURCE");
            for (Map<String, Object> row : dirs) {
                System.out.printf("%-13s %-8s %-10s %s%n",
                        row.get("name"), row.get("mode"), row.get("layer"), row.get("source"));
                System.out.println("    declared by " + row.get("declared_by") + ": "
                        + row.get("declared_in"));
                printOccupies((List<Map<String, Object>>) row.get("occupies"));
                for (String note : (List<String>) row.get("notes")) {
                    System.out.println("    note: " + note);
                }
            }
        }
        List<String> problems = (List<String>) report.get("problems");
        if (!problems.isEmpty()) {
            System.out.println();
            System.out.println("refused tables (read as saying nothing):");
            for (String problem : problems) System.out.println("  " + problem);
        }
    }

    private static void printOccupies(List<Map<String, Object>> occupies) {
        for (Map<String, Object> at : occupies) {
            String detail = switch (String.valueOf(at.get("kind"))) {
                case "directory" -> "directory, " + at.get("entries") + " entries";
                case "link" -> "link to " + at.get("link_target");
                default -> String.valueOf(at.get("kind"));
            };
            System.out.println("    occupies " + at.get("path") + " (" + detail + ")");
        }
    }
}
