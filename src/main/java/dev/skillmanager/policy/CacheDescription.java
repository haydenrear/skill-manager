package dev.skillmanager.policy;

import dev.skillmanager.store.SkillStore;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One layer's {@code [cache]} table: which cache CLASS has which MODE.
 *
 * <p>The same table is read from a unit manifest ({@code skill-manager.toml},
 * {@code skill-manager-plugin.toml}), {@code skill-project.toml}, a home's
 * {@code home.policy.toml} and, from MRC-10, a mono-repo manifest. This type is
 * one such table and nothing more; {@link CacheResolver} puts the layers in
 * order and says which one decides. Nothing here touches a home's directories.
 *
 * <pre>
 * [cache]
 * use = "cheap"              # a profile: built in (full, cheap) or defined below
 * skill-script = "shared"    # class = mode; wins over the profile
 *
 * [cache.profile.ci]         # a named set of class = mode
 * npm = "none"
 *
 * [[cache.dir]]              # a directory this manifest declares
 * name = "target"            # defaults to path
 * path = "target"            # relative to the manifest's directory
 * mode = "link"              # optional; unset resolves through the layers
 * env = { CARGO_TARGET_DIR = "target" }
 * </pre>
 *
 * <p>{@code home.policy.toml} alone may also carry {@code [cache.creation]}:
 * the choice made on the command that created the home. See {@link HomeFile}.
 *
 * <p>A table that names an unknown class or mode, or a mode the class cannot
 * honour ({@link CacheClass#whyNot}), is refused when it is read, naming the
 * file. A file with no {@code [cache]} table reads as {@link #EMPTY}.
 *
 * @param use      the profile this layer selects, or null
 * @param classes  explicit {@code class = mode} entries
 * @param profiles the profiles this table defines, by name
 * @param dirs     the {@code [[cache.dir]]} entries, in file order
 * @param origin   where the table was read from, for messages
 */
public record CacheDescription(
        String use,
        Map<CacheClass, Mode> classes,
        Map<String, Map<CacheClass, Mode>> profiles,
        List<Dir> dirs,
        String origin) {

    /** A layer that says nothing. */
    public static final CacheDescription EMPTY =
            new CacheDescription(null, Map.of(), Map.of(), List.of(), "(none)");

    /** The built-in default: every class private, which is today's behaviour. */
    public static final String PROFILE_FULL = "full";

    /** The built-in cheap profile: every class that can be a link is one. */
    public static final String PROFILE_CHEAP = "cheap";

    private static final String KEY_USE = "use";
    private static final String KEY_PROFILE = "profile";
    private static final String KEY_DIR = "dir";
    private static final String KEY_CREATION = "creation";

    public CacheDescription {
        classes = unmodifiable(classes);
        Map<String, Map<CacheClass, Mode>> copy = new LinkedHashMap<>();
        if (profiles != null) profiles.forEach((name, body) -> copy.put(name, unmodifiable(body)));
        profiles = Collections.unmodifiableMap(copy);
        dirs = dirs == null ? List.of() : List.copyOf(dirs);
        origin = origin == null ? "(unknown)" : origin;
    }

    // ------------------------------------------------------------- vocabulary

    /** A cache class, and the home-relative paths it occupies. */
    public enum CacheClass {
        /** Skill-script environments: {@code cache/skill-script-<unit>-<tool>/}. */
        SKILL_SCRIPT("skill-script", List.of("cache/skill-script-*")),
        /** uv tool environments: {@code venvs/}. */
        UV_TOOLS("uv-tools", List.of("venvs")),
        /** npm CLI dependencies: {@code npm/}. */
        NPM("npm", List.of("npm")),
        /** Downloaded tool trees: {@code tools/}. */
        TOOLS("tools", List.of("tools")),
        /** The bundled uv and node: {@code pm/}. */
        PM("pm", List.of("pm")),
        /** The unit store: {@code skills/}, {@code plugins/}, {@code docs/}, {@code harnesses/}. */
        UNITS("units", List.of("skills", "plugins", "docs", "harnesses")),
        /** Mono-repo checkouts: {@code repos/}. */
        REPOS("repos", List.of("repos"));

        private final String wire;
        private final List<String> paths;

        CacheClass(String wire, List<String> paths) {
            this.wire = wire;
            this.paths = paths;
        }

        /** The spelling in TOML and on the command line. */
        public String wire() { return wire; }

        /**
         * Home-relative paths. An entry ending in {@code *} matches every
         * sibling whose name starts with what precedes it.
         */
        public List<String> paths() { return paths; }

        /** Why this class cannot have {@code mode}, or null when it can. */
        public String whyNot(Mode mode) {
            if (this == UNITS && mode != Mode.PRIVATE) {
                return "the unit store is content this home edits, syncs and publishes, so it "
                        + "is always this home's own (private)";
            }
            if (this == REPOS && mode == Mode.LAZY) {
                return "a mono-repo checkout has no first use to defer to; say none to leave it out";
            }
            return null;
        }

        public static CacheClass parse(String raw) {
            for (CacheClass c : values()) if (c.wire.equals(raw)) return c;
            return null;
        }

        public static String wireNames() { return joinWire(values()); }
    }

    /** How a class is held in a home. */
    public enum Mode {
        /** Built in this home. Today's behaviour. */
        PRIVATE,
        /** Built once per fingerprint in the per-user store, materialized copy-on-write. */
        SHARED,
        /** A symbolic reference to the parent home's copy; never written through. */
        LINK,
        /** Absent until first use. */
        LAZY,
        /** Never provisioned in this home. */
        NONE;

        public String wire() { return name().toLowerCase(Locale.ROOT); }

        public static Mode parse(String raw) {
            for (Mode m : values()) if (m.wire().equals(raw)) return m;
            return null;
        }

        public static String wireNames() { return joinWire(values()); }
    }

    /**
     * A {@code [[cache.dir]]} entry: a directory a manifest declares as cache.
     *
     * @param name identity across layers; a more specific layer re-declares the
     *             name to change the mode. Defaults to {@code path}
     * @param path relative to the directory holding the manifest
     * @param mode what this entry says, or null to leave it to other layers
     * @param env  variables a task needs to use a linked or shared copy
     */
    public record Dir(String name, String path, Mode mode, Map<String, String> env) {
        public Dir {
            env = env == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(env));
        }
    }

    // --------------------------------------------------------------- profiles

    /** The names of the built-in profiles. */
    public static List<String> builtinProfiles() { return List.of(PROFILE_FULL, PROFILE_CHEAP); }

    /**
     * A built-in profile, or null. {@code full} names every class;
     * {@code cheap} leaves out the classes that cannot be a link.
     */
    public static Map<CacheClass, Mode> builtinProfile(String name) {
        if (PROFILE_FULL.equals(name)) {
            Map<CacheClass, Mode> full = new EnumMap<>(CacheClass.class);
            for (CacheClass c : CacheClass.values()) full.put(c, Mode.PRIVATE);
            return Collections.unmodifiableMap(full);
        }
        if (PROFILE_CHEAP.equals(name)) {
            Map<CacheClass, Mode> cheap = new EnumMap<>(CacheClass.class);
            for (CacheClass c : CacheClass.values()) {
                if (c.whyNot(Mode.LINK) == null) cheap.put(c, Mode.LINK);
            }
            return Collections.unmodifiableMap(cheap);
        }
        return null;
    }

    /** The profile {@code name} as this table sees it: its own definition, else a built-in, else null. */
    public Map<CacheClass, Mode> profile(String name) {
        Map<CacheClass, Mode> own = profiles.get(name);
        return own != null ? own : builtinProfile(name);
    }

    // ---------------------------------------------------------------- reading

    public boolean isEmpty() {
        return use == null && classes.isEmpty() && profiles.isEmpty() && dirs.isEmpty();
    }

    /** What this layer says about {@code cls}: the explicit entry, else the selected profile's, else null. */
    public Mode mode(CacheClass cls) {
        Mode explicit = classes.get(cls);
        if (explicit != null) return explicit;
        if (use == null) return null;
        Map<CacheClass, Mode> selected = profile(use);
        return selected == null ? null : selected.get(cls);
    }

    /** Every class this layer says something about, with the selected profile folded in. */
    public Map<CacheClass, Mode> effectiveClasses() {
        Map<CacheClass, Mode> out = new EnumMap<>(CacheClass.class);
        for (CacheClass c : CacheClass.values()) {
            Mode m = mode(c);
            if (m != null) out.put(c, m);
        }
        return out;
    }

    /** The entry named {@code name}, or null. */
    public Dir dir(String name) {
        for (Dir d : dirs) if (d.name().equals(name)) return d;
        return null;
    }

    // ---------------------------------------------------------------- editing

    /** This layer with {@code cls} set to {@code mode}; null clears the class, profile included. */
    public CacheDescription withClass(CacheClass cls, Mode mode) {
        if (mode == null) {
            // Clearing must also clear what the selected profile says, so the
            // profile is folded into explicit entries first.
            Map<CacheClass, Mode> folded = effectiveClasses();
            folded.remove(cls);
            return new CacheDescription(null, folded, profiles, dirs, origin);
        }
        Map<CacheClass, Mode> next = new EnumMap<>(CacheClass.class);
        next.putAll(classes);
        next.put(cls, mode);
        return new CacheDescription(use, next, profiles, dirs, origin);
    }

    /** This layer selecting {@code profile} and nothing else per class. Definitions and dirs stay. */
    public CacheDescription withProfile(String profile, Map<CacheClass, Mode> definitionToCarry) {
        Map<String, Map<CacheClass, Mode>> defs = new LinkedHashMap<>(profiles);
        if (definitionToCarry != null) defs.put(profile, definitionToCarry);
        return new CacheDescription(profile, Map.of(), defs, dirs, origin);
    }

    /**
     * What a new home's own layer starts as: the parent's own layer with the
     * parent's creation-time choice folded over it (CacheInternal's
     * {@code inherited} in {@code CloneHomeWithCacheProfile}).
     */
    public static CacheDescription inherited(CacheDescription parentOwn,
                                             CacheDescription parentCreation) {
        Map<CacheClass, Mode> folded = parentOwn.effectiveClasses();
        folded.putAll(parentCreation.effectiveClasses());
        return new CacheDescription(null, folded, parentOwn.profiles(), parentOwn.dirs(),
                parentOwn.origin());
    }

    // ---------------------------------------------------------------- parsing

    /**
     * The {@code [cache]} table of {@code tomlFile}; {@link #EMPTY} when the
     * file or the table is absent.
     *
     * @throws IOException when the file does not parse or the table is refused
     */
    public static CacheDescription read(Path tomlFile) throws IOException {
        TomlParseResult toml = parseFile(tomlFile);
        if (toml == null) return EMPTY;
        return parse(tableAt(toml, "cache", tomlFile.toString()), tomlFile.toString());
    }

    /**
     * Parse an already-read {@code [cache]} table. This is the hook for a
     * manifest this class does not know the name of: MRC-10 hands in the
     * mono-repo manifest's table. Null reads as {@link #EMPTY}.
     *
     * @throws IOException when the table is refused, naming {@code origin}
     */
    public static CacheDescription parse(TomlTable cache, String origin) throws IOException {
        return parse(cache, origin, false);
    }

    private static CacheDescription parse(TomlTable cache, String origin, boolean home)
            throws IOException {
        if (cache == null) return EMPTY;
        String use = null;
        Map<CacheClass, Mode> classes = new EnumMap<>(CacheClass.class);
        Map<String, Map<CacheClass, Mode>> profiles = new LinkedHashMap<>();
        List<Dir> dirs = new ArrayList<>();
        for (String key : cache.keySet()) {
            Object value = cache.get(List.of(key));
            switch (key) {
                case KEY_USE -> use = string(value, origin, "[cache] use");
                case KEY_PROFILE -> {
                    if (!(value instanceof TomlTable table)) {
                        throw new IOException(origin + ": [cache] profile must be a table of "
                                + "[cache.profile.<name>] definitions; to select a profile write "
                                + "use = \"<name>\"");
                    }
                    for (String name : table.keySet()) {
                        if (builtinProfile(name) != null) {
                            throw new IOException(origin + ": [cache.profile." + name
                                    + "] redefines a built-in profile; pick another name");
                        }
                        Object body = table.get(List.of(name));
                        if (!(body instanceof TomlTable bodyTable)) {
                            throw new IOException(origin + ": [cache.profile." + name
                                    + "] must be a table of class = mode");
                        }
                        Map<CacheClass, Mode> parsed = new EnumMap<>(CacheClass.class);
                        for (String cls : bodyTable.keySet()) {
                            putClass(parsed, cls, bodyTable.get(List.of(cls)), origin,
                                    "[cache.profile." + name + "]");
                        }
                        profiles.put(name, parsed);
                    }
                }
                case KEY_DIR -> {
                    if (!(value instanceof TomlArray array)) {
                        throw new IOException(origin + ": cache.dir must be [[cache.dir]] entries");
                    }
                    for (int i = 0; i < array.size(); i++) {
                        if (!(array.get(i) instanceof TomlTable entry)) {
                            throw new IOException(origin + ": cache.dir must be [[cache.dir]] entries");
                        }
                        Dir dir = parseDir(entry, origin);
                        for (Dir earlier : dirs) {
                            if (earlier.name().equals(dir.name())) {
                                throw new IOException(origin + ": [[cache.dir]] \"" + dir.name()
                                        + "\" is declared twice");
                            }
                        }
                        dirs.add(dir);
                    }
                }
                case KEY_CREATION -> {
                    if (!home) {
                        throw new IOException(origin + ": [cache.creation] belongs to "
                                + HomePolicy.FILENAME + " only; it records the choice made when "
                                + "a home was created");
                    }
                    // Read by HomeFile.read; nothing to do for the own layer.
                }
                default -> putClass(classes, key, value, origin, "[cache]");
            }
        }
        CacheDescription parsed = new CacheDescription(use, classes, profiles, dirs, origin);
        if (use != null && parsed.profile(use) == null) {
            throw new IOException(origin + ": [cache] use = \"" + use + "\" names no profile; "
                    + "built in: " + String.join(", ", builtinProfiles())
                    + (profiles.isEmpty() ? "" : "; defined here: " + String.join(", ", profiles.keySet())));
        }
        return parsed;
    }

    private static void putClass(Map<CacheClass, Mode> into, String key, Object value,
                                 String origin, String table) throws IOException {
        CacheClass cls = CacheClass.parse(key);
        if (cls == null) {
            throw new IOException(origin + ": " + table + " names unknown cache class \"" + key
                    + "\"; expected one of " + CacheClass.wireNames());
        }
        Mode mode = parseMode(string(value, origin, table + " " + key), origin, table + " " + key);
        String refusal = cls.whyNot(mode);
        if (refusal != null) {
            throw new IOException(origin + ": " + table + " " + key + " = \"" + mode.wire()
                    + "\" is refused: " + refusal);
        }
        into.put(cls, mode);
    }

    private static Dir parseDir(TomlTable entry, String origin) throws IOException {
        String path = null;
        String name = null;
        Mode mode = null;
        Map<String, String> env = new LinkedHashMap<>();
        for (String key : entry.keySet()) {
            Object value = entry.get(List.of(key));
            switch (key) {
                case "path" -> path = string(value, origin, "[[cache.dir]] path");
                case "name" -> name = string(value, origin, "[[cache.dir]] name");
                case "mode" -> mode = parseMode(string(value, origin, "[[cache.dir]] mode"),
                        origin, "[[cache.dir]] mode");
                case "env" -> {
                    if (!(value instanceof TomlTable table)) {
                        throw new IOException(origin + ": [[cache.dir]] env must be a table of strings");
                    }
                    for (String var : table.keySet()) {
                        env.put(var, string(table.get(List.of(var)), origin, "[[cache.dir]] env." + var));
                    }
                }
                default -> throw new IOException(origin + ": [[cache.dir]] has unknown key \"" + key
                        + "\"; expected path, name, mode, env");
            }
        }
        if (path == null || path.isBlank()) {
            throw new IOException(origin + ": [[cache.dir]] needs a path");
        }
        if (Path.of(path).isAbsolute() || Path.of(path).normalize().startsWith("..")) {
            throw new IOException(origin + ": [[cache.dir]] path \"" + path
                    + "\" must stay inside the directory holding the manifest");
        }
        // Review of #484 (n 6): "." would make the project (or home) root a
        // cache directory that reports and builds then treat as disposable.
        if (Path.of(path).normalize().toString().isEmpty()) {
            throw new IOException(origin + ": [[cache.dir]] path \"" + path
                    + "\" names the directory holding the manifest itself; name a directory inside it");
        }
        return new Dir(name == null || name.isBlank() ? path : name, path, mode, env);
    }

    private static Mode parseMode(String raw, String origin, String where) throws IOException {
        Mode mode = Mode.parse(raw);
        if (mode == null) {
            throw new IOException(origin + ": " + where + " = \"" + raw
                    + "\" is not a cache mode; expected one of " + Mode.wireNames());
        }
        return mode;
    }

    private static String string(Object value, String origin, String where) throws IOException {
        if (value instanceof String s) return s.trim();
        throw new IOException(origin + ": " + where + " must be a string");
    }

    private static TomlParseResult parseFile(Path tomlFile) throws IOException {
        if (tomlFile == null || !Files.isRegularFile(tomlFile)) return null;
        TomlParseResult toml = Toml.parse(tomlFile);
        if (toml.hasErrors()) {
            throw new IOException(tomlFile + " has errors: " + toml.errors());
        }
        return toml;
    }

    private static TomlTable tableAt(TomlTable root, String key, String origin) throws IOException {
        if (!root.contains(key)) return null;
        Object value = root.get(List.of(key));
        if (value instanceof TomlTable table) return table;
        throw new IOException(origin + ": " + key + " must be a table");
    }

    // -------------------------------------------------------------- rendering

    /** This layer as TOML under {@code [<table>]}; empty when it says nothing. */
    public String toToml(String table) {
        StringBuilder sb = new StringBuilder();
        if (use != null || !classes.isEmpty()) {
            sb.append('[').append(table).append("]\n");
            if (use != null) sb.append(KEY_USE).append(" = ").append(quote(use)).append('\n');
            classes.forEach((c, m) ->
                    sb.append(c.wire()).append(" = ").append(quote(m.wire())).append('\n'));
        }
        profiles.forEach((name, body) -> {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(table).append('.').append(KEY_PROFILE).append('.')
                    .append(quoteKey(name)).append("]\n");
            body.forEach((c, m) ->
                    sb.append(c.wire()).append(" = ").append(quote(m.wire())).append('\n'));
        });
        for (Dir dir : dirs) {
            if (sb.length() > 0) sb.append('\n');
            sb.append("[[").append(table).append('.').append(KEY_DIR).append("]]\n");
            sb.append("name = ").append(quote(dir.name())).append('\n');
            sb.append("path = ").append(quote(dir.path())).append('\n');
            if (dir.mode() != null) sb.append("mode = ").append(quote(dir.mode().wire())).append('\n');
            if (!dir.env().isEmpty()) {
                StringBuilder env = new StringBuilder();
                dir.env().forEach((k, v) -> {
                    if (env.length() > 0) env.append(", ");
                    env.append(quoteKey(k)).append(" = ").append(quote(v));
                });
                sb.append("env = { ").append(env).append(" }\n");
            }
        }
        return sb.toString();
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String quoteKey(String s) {
        return s.matches("[A-Za-z0-9_-]+") ? s : quote(s);
    }

    // --------------------------------------------------------- the home's file

    /**
     * The two layers a home's {@code home.policy.toml} holds.
     *
     * <pre>
     * [cache]             # the home's own layer; `cache set` and `cache profile` write it
     * npm = "none"
     *
     * [cache.creation]    # the creation-time choice; class = mode and use only
     * use = "cheap"
     * </pre>
     *
     * <p>The creation-time choice outranks the own layer until {@code cache
     * set} names the class, which clears that class from it. No command writes
     * {@code [cache.creation]} yet: MRC-8's {@code home clone --cache-profile}
     * does, through {@link #write}.
     *
     * @param creation the choice made on the command that created the home
     * @param own      the home's own layer
     */
    public record HomeFile(CacheDescription creation, CacheDescription own) {

        public static final HomeFile EMPTY = new HomeFile(CacheDescription.EMPTY, CacheDescription.EMPTY);

        /**
         * Both layers of {@code store}'s {@code home.policy.toml}.
         *
         * @throws IOException when the file does not parse or a table is refused
         */
        public static HomeFile read(SkillStore store) throws IOException {
            Path file = HomePolicy.file(store);
            TomlParseResult toml = parseFile(file);
            if (toml == null) return EMPTY;
            String origin = file.toString();
            TomlTable cache = tableAt(toml, "cache", origin);
            if (cache == null) return EMPTY;
            CacheDescription own = parse(cache, origin, true);
            CacheDescription creation = CacheDescription.EMPTY;
            TomlTable created = tableAt(cache, KEY_CREATION, origin);
            if (created != null) {
                String where = origin + " [cache.creation]";
                for (String key : List.of(KEY_PROFILE, KEY_DIR, KEY_CREATION)) {
                    if (created.contains(key)) {
                        throw new IOException(where + " holds class = mode and use only, not " + key);
                    }
                }
                creation = parse(created, where, false);
            }
            return new HomeFile(creation, own);
        }

        /**
         * Write both layers into {@code store}'s {@code home.policy.toml},
         * keeping its {@code policy} and {@code lazy_artifacts} lines. Moves
         * nothing else in the home.
         */
        public void write(SkillStore store) throws IOException {
            StringBuilder sb = new StringBuilder(own.toToml("cache"));
            String created = new CacheDescription(creation.use(), creation.classes(), Map.of(),
                    List.of(), creation.origin()).toToml("cache." + KEY_CREATION);
            if (!created.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(created);
            }
            HomePolicy.writeTables(store, sb.toString());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Map<CacheClass, Mode> unmodifiable(Map<CacheClass, Mode> in) {
        Map<CacheClass, Mode> copy = new EnumMap<>(CacheClass.class);
        if (in != null) copy.putAll(in);
        return Collections.unmodifiableMap(copy);
    }

    private static <E extends Enum<E>> String joinWire(E[] values) {
        StringBuilder sb = new StringBuilder();
        for (E value : values) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(value instanceof CacheClass c ? c.wire() : ((Mode) value).wire());
        }
        return sb.toString();
    }
}
