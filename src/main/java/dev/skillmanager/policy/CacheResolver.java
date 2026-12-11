package dev.skillmanager.policy;

import dev.skillmanager.model.PluginParser;
import dev.skillmanager.model.SkillParser;
import dev.skillmanager.model.SkillProjectParser;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Dir;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The one resolver: for a home, which mode each cache class has and which
 * layer decided it.
 *
 * <p>Precedence, most specific first ({@link Layer}): the creation-time
 * choice, the home's own file, the project, the mono-repo, the owning unit,
 * the built-in default (profile {@code full}: private). The most specific
 * layer that says something the home can honour decides; that is
 * {@code CacheInternal}'s {@code ResolveEffectiveCacheMode} and its invariant
 * {@code EffectiveModeIsTheMostSpecificLayerSet}.
 *
 * <p>Three rules a reader would otherwise have to guess:
 *
 * <ul>
 *   <li><b>{@code link} does not reach a home with no parent.</b> A link names
 *       the parent home's copy. Where there is none the layer is skipped for
 *       that class and the next one is asked ({@link Decision#notes} says so).
 *       A parent is the home {@code home.provenance.json} records this one was
 *       cloned from, when that directory still exists; the operator root never
 *       has one.</li>
 *   <li><b>The project layer does not govern the operator root.</b> It is the
 *       {@code skill-project.toml} beside a home named {@code .skill-manager}.</li>
 *   <li><b>{@code lazy_artifacts} is the home's own layer.</b> Declared
 *       {@code true} it reads as {@code lazy}, declared {@code false} as
 *       {@code private}, for {@link #LAZY_ARTIFACT_CLASSES}; a {@code [cache]}
 *       entry for the class in the same file wins over it. Undeclared, it says
 *       nothing here.</li>
 * </ul>
 *
 * <p>The unit layer has one description per installed unit.
 * {@link #resolve(CacheClass, String)} asks one unit's. {@link #resolve(CacheClass)}
 * answers for the home: the unit layer decides there only when every unit that
 * names the class names the same mode.
 *
 * <p>Resolving reads; it never moves anything in a home.
 */
public final class CacheResolver {

    /** The description layers, most specific first. */
    public enum Layer {
        CREATION, HOME, PROJECT, MONOREPO, UNIT, DEFAULT;

        public String wire() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    /** The classes the legacy {@code lazy_artifacts} key speaks for: the provisioned roots. */
    public static final Set<CacheClass> LAZY_ARTIFACT_CLASSES = Set.of(
            CacheClass.SKILL_SCRIPT, CacheClass.UV_TOOLS, CacheClass.NPM,
            CacheClass.TOOLS, CacheClass.PM);

    /**
     * What a class resolves to.
     *
     * @param mode   the effective mode
     * @param layer  the layer that decided it
     * @param source the file and entry that said so, for a reader
     * @param notes  more specific statements that did not decide, and why
     */
    public record Decision(Mode mode, Layer layer, String source, List<String> notes) {
        public Decision {
            notes = notes == null ? List.of() : List.copyOf(notes);
        }
    }

    /**
     * What a declared directory resolves to.
     *
     * @param dir        the declaration (name, path, env)
     * @param declaredBy the layer whose manifest declares it
     * @param declaredIn that manifest
     * @param base       the directory {@code dir.path()} is relative to
     * @param decision   the effective mode and the layer that decided it
     */
    public record DirDecision(Dir dir, Layer declaredBy, String declaredIn, Path base,
                              Decision decision) {
        public Path path() { return base.resolve(dir.path()).normalize(); }
    }

    private final boolean hasParent;
    private final CacheDescription creation;
    private final CacheDescription home;
    private final Boolean lazyArtifacts;
    private final CacheDescription project;
    private final CacheDescription monorepo;
    private final Map<String, CacheDescription> units;
    private final Map<Layer, Path> bases;
    private final Map<String, Path> unitBases;
    private final Path parentHome;
    private final List<String> problems;

    private CacheResolver(Builder b) {
        this.hasParent = b.hasParent;
        this.creation = b.creation;
        this.home = b.home;
        this.lazyArtifacts = b.lazyArtifacts;
        this.project = b.project;
        this.monorepo = b.monorepo;
        this.units = java.util.Collections.unmodifiableMap(new TreeMap<>(b.units));
        this.bases = Map.copyOf(b.bases);
        this.unitBases = Map.copyOf(b.unitBases);
        this.parentHome = b.parentHome;
        this.problems = List.copyOf(b.problems);
    }

    // ------------------------------------------------------------ construction

    /** A resolver over layers handed in directly. Every layer starts empty and the home parentless. */
    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private boolean hasParent;
        private Path parentHome;
        private CacheDescription creation = CacheDescription.EMPTY;
        private CacheDescription home = CacheDescription.EMPTY;
        private Boolean lazyArtifacts;
        private CacheDescription project = CacheDescription.EMPTY;
        private CacheDescription monorepo = CacheDescription.EMPTY;
        private final Map<String, CacheDescription> units = new LinkedHashMap<>();
        private final Map<Layer, Path> bases = new LinkedHashMap<>();
        private final Map<String, Path> unitBases = new LinkedHashMap<>();
        private final List<String> problems = new ArrayList<>();

        /** Whether the home has a parent home a {@code link} can name. */
        public Builder hasParent(boolean value) { this.hasParent = value; return this; }
        public Builder parentHome(Path parent) {
            this.parentHome = parent;
            this.hasParent = parent != null;
            return this;
        }
        public Builder creation(CacheDescription d) { this.creation = orEmpty(d); return this; }
        public Builder home(CacheDescription d) { this.home = orEmpty(d); return this; }
        /** The home's declared {@code lazy_artifacts}, or null when it declares none. */
        public Builder lazyArtifacts(Boolean declared) { this.lazyArtifacts = declared; return this; }
        public Builder project(CacheDescription d) { this.project = orEmpty(d); return this; }
        /** The mono-repo manifest's table. MRC-10 supplies it; until then the layer is empty. */
        public Builder monorepo(CacheDescription d) { this.monorepo = orEmpty(d); return this; }
        public Builder unit(String name, CacheDescription d) {
            if (d != null && !d.isEmpty()) units.put(name, d);
            return this;
        }
        /** The directory a layer's {@code [[cache.dir]]} paths are relative to. */
        public Builder base(Layer layer, Path dir) {
            if (dir != null) bases.put(layer, dir);
            return this;
        }
        public Builder unitBase(String unit, Path dir) {
            if (dir != null) unitBases.put(unit, dir);
            return this;
        }
        public Builder problem(String message) { problems.add(message); return this; }
        public CacheResolver build() { return new CacheResolver(this); }

        private static CacheDescription orEmpty(CacheDescription d) {
            return d == null ? CacheDescription.EMPTY : d;
        }
    }

    /** {@link #forHome(SkillStore, CacheDescription, Path)} with no mono-repo layer. */
    public static CacheResolver forHome(SkillStore store) throws IOException {
        return forHome(store, null, null);
    }

    /**
     * Read every layer that applies to {@code store} from disk.
     *
     * <p>The home's own file must read cleanly: it is the file {@code cache
     * set} writes, and guessing at it would describe a home that is not this
     * one. A project or unit manifest whose table is refused is skipped and
     * named in {@link #problems}, so one bad unit does not blind the report.
     *
     * @param monorepo     the mono-repo layer, or null. MRC-10 parses its
     *                     manifest's table with {@link CacheDescription#parse}
     * @param monorepoBase the mono-repo checkout its directories are relative to
     * @throws IOException when {@code home.policy.toml} cannot be read
     */
    public static CacheResolver forHome(SkillStore store, CacheDescription monorepo,
                                        Path monorepoBase) throws IOException {
        Path root = store.root().toAbsolutePath().normalize();
        CacheDescription.HomeFile file = CacheDescription.HomeFile.read(store);
        Builder b = builder()
                .parentHome(parentHome(store))
                .creation(file.creation())
                .home(file.own())
                .lazyArtifacts(HomePolicy.declaredLazyArtifacts(store))
                .monorepo(monorepo)
                .base(Layer.HOME, root)
                .base(Layer.MONOREPO, monorepoBase);

        Path projectDir = projectDir(store);
        if (projectDir != null) {
            try {
                b.project(SkillProjectParser.cacheDescription(projectDir)).base(Layer.PROJECT, projectDir);
            } catch (IOException refused) {
                b.problem(refused.getMessage());
            }
        }
        addUnits(b, store);
        return b.build();
    }

    private static void addUnits(Builder b, SkillStore store) throws IOException {
        for (Map.Entry<String, Path> unit : installedUnits(store).entrySet()) {
            try {
                CacheDescription d = PluginParser.looksLikePlugin(unit.getValue())
                        ? PluginParser.cacheDescription(unit.getValue())
                        : SkillParser.cacheDescription(unit.getValue());
                b.unit(unit.getKey(), d).unitBase(unit.getKey(), unit.getValue());
            } catch (IOException refused) {
                b.problem(refused.getMessage());
            }
        }
    }

    /**
     * The resolver for a home that {@code home clone} is about to create at
     * {@code dest} from {@code parent} (MRC-8, #471;
     * {@code CloneHomeWithCacheProfile}). The copy does not exist yet, so the
     * layers are read from where they will come from: the creation-time
     * choice and the inherited own layer are handed in, the project layer is
     * the manifest beside {@code dest}, and the units are the parent's, which
     * the copy is about to hold.
     *
     * <p>{@code lazy_artifacts} is not a layer here. It says whether a home
     * builds its artifacts on demand; it has never decided what a clone
     * carries, and a clone told nothing does not write it.
     *
     * @param creation the choice made on the creating command, or null
     * @param own      the new home's own layer, normally
     *                 {@link CacheDescription#inherited} of the parent's file
     */
    public static CacheResolver forNewHome(SkillStore parent, Path dest, CacheDescription creation,
                                           CacheDescription own) throws IOException {
        SkillStore copy = new SkillStore(dest);
        Builder b = builder()
                .creation(creation)
                .home(own)
                .base(Layer.HOME, dest.toAbsolutePath().normalize());
        // A copy made AT the operator root has no parent a link could name.
        if (!HomePolicy.isRootHome(copy)) b.parentHome(parent.root().toAbsolutePath().normalize());
        Path projectDir = projectDir(copy);
        if (projectDir != null) {
            try {
                b.project(SkillProjectParser.cacheDescription(projectDir)).base(Layer.PROJECT, projectDir);
            } catch (IOException refused) {
                b.problem(refused.getMessage());
            }
        }
        addUnits(b, parent);
        return b.build();
    }

    /**
     * Whether a declared artifact that is not built is a normal state in
     * {@code store} (MRC-5-DF-02). True when the description defers one of the
     * provisioned classes (lazy or none), which includes a declared
     * {@code lazy_artifacts = true}. Otherwise the declared key decides, and a
     * home that declares nothing falls back to its tier
     * ({@link HomePolicy#lazyArtifactsDefault}): a private class in a project
     * or worktree home is absent until that home installs it, which is
     * {@code CacheInternal}'s {@code InstallPrivately} and why private allows
     * an absent tree.
     *
     * @throws IOException when {@code home.policy.toml} cannot be read
     */
    public static boolean defersArtifacts(SkillStore store) throws IOException {
        CacheResolver resolver = forHome(store);
        for (CacheClass cls : LAZY_ARTIFACT_CLASSES) {
            Mode mode = resolver.resolve(cls).mode();
            if (mode == Mode.LAZY || mode == Mode.NONE) return true;
        }
        Boolean declared = resolver.lazyArtifacts();
        return declared != null ? declared : HomePolicy.lazyArtifactsDefault(store);
    }

    /**
     * The home {@code store} was cloned from, when it is recorded and still
     * there; null for the operator root and for a home nothing was cloned into.
     */
    public static Path parentHome(SkillStore store) {
        if (HomePolicy.isRootHome(store)) return null;
        HomeProvenance.Descent descent = HomeProvenance.read(store.root());
        if (descent == null || descent.clonedFrom() == null || descent.clonedFrom().isBlank()) {
            return null;
        }
        try {
            Path from = Path.of(descent.clonedFrom());
            return from.isAbsolute() && Files.isDirectory(from) ? from.normalize() : null;
        } catch (RuntimeException notAPath) {
            return null;
        }
    }

    /** The project directory whose manifest governs {@code store}, or null. */
    public static Path projectDir(SkillStore store) {
        if (HomePolicy.isRootHome(store)) return null;
        Path root = store.root().toAbsolutePath().normalize();
        Path dir = root.getParent();
        if (dir == null || !".skill-manager".equals(String.valueOf(root.getFileName()))) return null;
        return SkillProjectParser.findManifest(dir) == null ? null : dir;
    }

    /** Installed units that can carry a table, by name: skills, plugins and each plugin's contained skills. */
    private static Map<String, Path> installedUnits(SkillStore store) throws IOException {
        Map<String, Path> out = new TreeMap<>();
        for (Path skill : children(store.skillsDir())) {
            out.put(skill.getFileName().toString(), skill);
        }
        for (Path plugin : children(store.pluginsDir())) {
            String name = plugin.getFileName().toString();
            out.put(name, plugin);
            for (Path contained : children(plugin.resolve(PluginParser.SKILLS_SUBDIR))) {
                out.put(name + ":" + contained.getFileName(), contained);
            }
        }
        return out;
    }

    private static List<Path> children(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.filter(Files::isDirectory).sorted().toList();
        }
    }

    // --------------------------------------------------------------- resolving

    /** The home-wide answer for {@code cls}. */
    public Decision resolve(CacheClass cls) {
        return resolve(cls, null);
    }

    /**
     * The answer for {@code cls} as owned by {@code unit}: the same cascade,
     * with that unit's own description as the unit layer. A null unit is the
     * home-wide answer.
     */
    public Decision resolve(CacheClass cls, String unit) {
        List<String> notes = new ArrayList<>();
        for (Layer layer : Layer.values()) {
            Statement said = statement(layer, cls, unit, notes);
            if (said == null) continue;
            if (!honourable(said.mode)) {
                notes.add(layer.wire() + " says link (" + said.source + "), which does not reach "
                        + "this home: it has no parent home to link to");
                continue;
            }
            return new Decision(said.mode, layer, said.source, notes);
        }
        throw new IllegalStateException("the default layer always decides");
    }

    /** What {@code layer} says about {@code cls} for the home, reached or not; null when nothing. */
    public Mode declared(Layer layer, CacheClass cls) {
        Statement said = statement(layer, cls, null, new ArrayList<>());
        return said == null ? null : said.mode;
    }

    /** Every declared directory, in layer order then file order, with its decision. */
    public List<DirDecision> dirs() {
        List<DirDecision> out = new ArrayList<>();
        addDirs(out, Layer.HOME, home, bases.get(Layer.HOME), null);
        addDirs(out, Layer.PROJECT, project, bases.get(Layer.PROJECT), null);
        addDirs(out, Layer.MONOREPO, monorepo, bases.get(Layer.MONOREPO), null);
        units.forEach((name, d) -> addDirs(out, Layer.UNIT, d, unitBases.get(name), name));
        return out;
    }

    private void addDirs(List<DirDecision> out, Layer layer, CacheDescription d, Path base,
                         String unit) {
        for (Dir dir : d.dirs()) {
            // A home that re-declares a lower layer's directory is overriding
            // its mode, not declaring a second one.
            if (layer == Layer.HOME && declaredBelowHome(dir.name())) continue;
            out.add(new DirDecision(dir, layer, d.origin(), base == null ? Path.of("") : base,
                    resolveDir(dir.name(), unit)));
        }
    }

    private boolean declaredBelowHome(String name) {
        if (project.dir(name) != null || monorepo.dir(name) != null) return true;
        return units.values().stream().anyMatch(d -> d.dir(name) != null);
    }

    private Decision resolveDir(String name, String unit) {
        List<String> notes = new ArrayList<>();
        Map<Layer, CacheDescription> layers = new LinkedHashMap<>();
        layers.put(Layer.HOME, home);
        layers.put(Layer.PROJECT, project);
        layers.put(Layer.MONOREPO, monorepo);
        if (unit != null && units.containsKey(unit)) layers.put(Layer.UNIT, units.get(unit));
        for (Map.Entry<Layer, CacheDescription> layer : layers.entrySet()) {
            Dir said = layer.getValue().dir(name);
            if (said == null || said.mode() == null) continue;
            String source = layer.getValue().origin() + " [[cache.dir]] " + name;
            if (!honourable(said.mode())) {
                notes.add(layer.getKey().wire() + " says link (" + source + "), which does not "
                        + "reach this home: it has no parent home to link to");
                continue;
            }
            return new Decision(said.mode(), layer.getKey(), source, notes);
        }
        return new Decision(Mode.PRIVATE, Layer.DEFAULT, DEFAULT_SOURCE, notes);
    }

    private static final String DEFAULT_SOURCE =
            "built-in profile " + CacheDescription.PROFILE_FULL;

    private record Statement(Mode mode, String source) {}

    private boolean honourable(Mode mode) {
        return mode != Mode.LINK || hasParent;
    }

    private Statement statement(Layer layer, CacheClass cls, String unit, List<String> notes) {
        return switch (layer) {
            case CREATION -> of(creation, cls, "[cache.creation]");
            case HOME -> {
                Statement own = of(home, cls, "[cache]");
                boolean keyApplies = lazyArtifacts != null && LAZY_ARTIFACT_CLASSES.contains(cls);
                if (own != null && (honourable(own.mode) || !keyApplies)) yield own;
                if (own != null) {
                    // Review of #484 (n 5): the home's own link cannot reach a
                    // parent; lazy_artifacts in the same file still speaks.
                    notes.add(Layer.HOME.wire() + " says link (" + own.source + "), which does not reach "
                            + "this home: it has no parent home to link to");
                }
                if (!keyApplies) yield null;
                yield new Statement(lazyArtifacts ? Mode.LAZY : Mode.PRIVATE,
                        HomePolicy.FILENAME + " " + HomePolicy.LAZY_ARTIFACTS_KEY + " = " + lazyArtifacts);
            }
            case PROJECT -> of(project, cls, "[cache]");
            case MONOREPO -> of(monorepo, cls, "[cache]");
            case UNIT -> unitStatement(cls, unit, notes);
            case DEFAULT -> new Statement(
                    CacheDescription.builtinProfile(CacheDescription.PROFILE_FULL).get(cls),
                    DEFAULT_SOURCE);
        };
    }

    private Statement unitStatement(CacheClass cls, String unit, List<String> notes) {
        if (unit != null) {
            CacheDescription d = units.get(unit);
            return d == null ? null : of(d, cls, "[cache]");
        }
        Map<String, Mode> said = unitsNaming(cls);
        if (said.isEmpty()) return null;
        Set<Mode> distinct = new LinkedHashSet<>(said.values());
        if (distinct.size() > 1) {
            notes.add("units disagree (" + said + "), so the unit layer does not decide for the "
                    + "home; each unit's own trees follow its own entry");
            return null;
        }
        return new Statement(distinct.iterator().next(), "unit " + String.join(", ", said.keySet()));
    }

    /** What each installed unit says about {@code cls}; units that say nothing are absent. */
    public Map<String, Mode> unitsNaming(CacheClass cls) {
        Map<String, Mode> out = new TreeMap<>();
        units.forEach((name, d) -> {
            Mode m = d.mode(cls);
            if (m != null) out.put(name, m);
        });
        return out;
    }

    private static Statement of(CacheDescription d, CacheClass cls, String table) {
        // MRC-21 (#504), MAN-9: the creation layer's origin already ends in
        // its table (`…/home.policy.toml [cache.creation]`), and it was
        // printed twice.
        String where = d.origin() != null && d.origin().endsWith(table) ? d.origin()
                : d.origin() + " " + table;
        Mode explicit = d.classes().get(cls);
        if (explicit != null) {
            return new Statement(explicit, where + " " + cls.wire());
        }
        Mode viaProfile = d.mode(cls);
        return viaProfile == null ? null
                : new Statement(viaProfile, where + " use = \"" + d.use() + "\"");
    }

    // ---------------------------------------------------------------- accessors

    public boolean hasParent() { return hasParent; }
    /** The parent home a link would name, or null. */
    public Path parentHome() { return parentHome; }
    public CacheDescription creation() { return creation; }
    public CacheDescription home() { return home; }
    public CacheDescription project() { return project; }
    public CacheDescription monorepo() { return monorepo; }
    /** The installed units that carry a table, by name. */
    public Map<String, CacheDescription> units() { return units; }
    /** The home's declared {@code lazy_artifacts}, or null. */
    public Boolean lazyArtifacts() { return lazyArtifacts; }
    /** Lower-layer manifests whose table was refused, with the reason. */
    public List<String> problems() { return problems; }

    /**
     * The profile {@code name} as any layer defines it, most specific first,
     * then the built-ins; null when nothing defines it.
     */
    public Map<CacheClass, Mode> profile(String name) {
        List<CacheDescription> order = new ArrayList<>(List.of(home, project, monorepo));
        order.addAll(units.values());
        for (CacheDescription d : order) {
            Map<CacheClass, Mode> body = d.profiles().get(name);
            if (body != null) return body;
        }
        return CacheDescription.builtinProfile(name);
    }

    /** Every profile name a layer defines, plus the built-ins. */
    public Set<String> profileNames() {
        Set<String> names = new LinkedHashSet<>(CacheDescription.builtinProfiles());
        names.addAll(home.profiles().keySet());
        names.addAll(project.profiles().keySet());
        names.addAll(monorepo.profiles().keySet());
        units.values().forEach(d -> names.addAll(d.profiles().keySet()));
        return names;
    }
}
