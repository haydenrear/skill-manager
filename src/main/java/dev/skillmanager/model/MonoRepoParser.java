package dev.skillmanager.model;

import dev.skillmanager.model.MonoRepoManifest.Member;
import dev.skillmanager.model.MonoRepoManifest.SourceRoot;
import dev.skillmanager.policy.CacheDescription;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads {@code skill-manager-repo.toml} and answers the one question it
 * exists for: <b>which directories of this repository are its member units</b>
 * (MRC-10, #473; {@code MonoRepoInternal}'s
 * {@code MembershipIsExactlyTheListedSet}).
 *
 * <h2>Membership is listed, never searched for</h2>
 *
 * <p>{@code members} holds paths and ONE-LEVEL globs. {@code "plugins/hello"}
 * names one directory; {@code "skills/*"} names every directory directly
 * inside {@code skills/} that holds a unit manifest. Nothing walks the tree
 * looking for manifests: a fixture, an example or a vendored copy that holds a
 * {@code SKILL.md} is not a member unless a pattern lists it. A {@code **}, a
 * {@code *} anywhere but as a whole last segment, an absolute path and a path
 * that leaves the repository are refused when the manifest is read.
 *
 * <p>A listed PATH that holds no unit manifest is an error: the manifest names
 * a member that is not there. A directory matched by a GLOB that holds no unit
 * manifest is simply not a member, which is what makes {@code "skills/*"}
 * usable in a directory that also holds a README.
 */
public final class MonoRepoParser {

    public static final String FILENAME = "skill-manager-repo.toml";

    /** The table that makes the file a mono-repo manifest. */
    public static final String TABLE = "repo";

    private MonoRepoParser() {}

    /** True iff {@code dir} holds a {@code skill-manager-repo.toml} with a {@code [repo]} table. */
    public static boolean looksLikeMonoRepo(Path dir) {
        if (dir == null) return false;
        Path file = dir.resolve(FILENAME);
        if (!Files.isRegularFile(file)) return false;
        try {
            return Toml.parse(file).isTable(TABLE);
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    /** Parse the manifest at the root of {@code repoDir}. */
    public static MonoRepoManifest load(Path repoDir) throws IOException {
        Path file = repoDir.resolve(FILENAME);
        if (!Files.isRegularFile(file)) {
            throw new IOException("Missing " + FILENAME + " in " + repoDir);
        }
        TomlParseResult toml;
        try {
            toml = Toml.parse(file);
        } catch (RuntimeException e) {
            throw new IOException(file + ": " + e.getMessage(), e);
        }
        if (toml.hasErrors()) {
            throw new IOException(file + ": " + toml.errors().get(0));
        }
        TomlTable repo = toml.getTable(TABLE);
        if (repo == null) {
            throw new IOException(file + ": no [" + TABLE + "] table; a mono-repo manifest needs "
                    + "[repo] with name, version and members");
        }
        String name = string(repo, "name", file);
        if (name == null || name.isBlank()) {
            throw new IOException(file + ": [repo] needs a name");
        }
        if (!validName(name)) {
            throw new IOException(file + ": [repo] name \"" + name + "\" may not hold '/', ':', "
                    + "'\\' or '..': it is the first half of <repo>/<unit>");
        }
        String version = string(repo, "version", file);
        if (version == null || version.isBlank()) {
            throw new IOException(file + ": [repo] needs a version; the repository has one "
                    + "version and its members do not version apart from it");
        }
        List<String> members = new ArrayList<>();
        Object rawMembers = repo.get(List.of("members"));
        if (rawMembers != null) {
            if (!(rawMembers instanceof TomlArray array)) {
                throw new IOException(file + ": [repo] members must be an array of paths");
            }
            for (int i = 0; i < array.size(); i++) {
                if (!(array.get(i) instanceof String pattern)) {
                    throw new IOException(file + ": [repo] members must be an array of strings");
                }
                members.add(checkedPattern(pattern, file));
            }
        }

        List<SourceRoot> sources = new ArrayList<>();
        Object rawSources = toml.get(List.of("source"));
        if (rawSources != null) {
            if (!(rawSources instanceof TomlArray array)) {
                throw new IOException(file + ": source must be [[source]] entries");
            }
            for (int i = 0; i < array.size(); i++) {
                if (!(array.get(i) instanceof TomlTable entry)) {
                    throw new IOException(file + ": source must be [[source]] entries");
                }
                String path = string(entry, "path", file);
                if (path == null || path.isBlank()) {
                    throw new IOException(file + ": [[source]] needs a path");
                }
                String normalized = Coord.normalizeSubpath(path);
                if (normalized == null) normalized = "";
                if (!normalized.isEmpty() && !Coord.validSubpath(normalized)) {
                    throw new IOException(file + ": [[source]] path \"" + path
                            + "\" leaves the repository");
                }
                String label = string(entry, "name", file);
                sources.add(new SourceRoot(normalized, string(entry, "language", file),
                        label == null || label.isBlank() ? (normalized.isEmpty() ? "." : normalized) : label));
            }
        }

        CacheDescription cache = CacheDescription.EMPTY;
        TomlTable cacheTable = toml.getTable("cache");
        if (cacheTable != null) cache = CacheDescription.parse(cacheTable, file.toString());

        Map<String, TomlTable> tables = new LinkedHashMap<>();
        for (String key : toml.keySet()) {
            if (toml.isTable(key)) tables.put(key, toml.getTable(key));
        }
        return new MonoRepoManifest(name, version, string(repo, "description", file),
                members, sources, cache, tables, file);
    }

    /**
     * The members of the repository checked out at {@code repoDir}: every
     * directory {@code manifest.members()} lists that holds a unit manifest,
     * in path order.
     *
     * @throws IOException when a listed path is not a unit, or two members
     *     have one name (names are unique WITHIN a mono-repo)
     */
    public static List<Member> members(MonoRepoManifest manifest, Path repoDir) throws IOException {
        Map<String, Member> byPath = new LinkedHashMap<>();
        for (String pattern : manifest.members()) {
            if (pattern.endsWith("/*") || pattern.equals("*")) {
                String parent = pattern.equals("*") ? "" : pattern.substring(0, pattern.length() - 2);
                Path dir = parent.isEmpty() ? repoDir : repoDir.resolve(parent);
                if (!Files.isDirectory(dir)) continue;
                List<Path> children;
                try (Stream<Path> s = Files.list(dir)) {
                    children = s.filter(p -> Files.isDirectory(p))
                            .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                            .toList();
                }
                for (Path child : children) {
                    String leaf = child.getFileName().toString();
                    if (leaf.startsWith(".")) continue;
                    UnitKind kind = unitKindAt(child);
                    if (kind == null) continue;
                    String path = parent.isEmpty() ? leaf : parent + "/" + leaf;
                    byPath.putIfAbsent(path, member(child, kind, path, manifest));
                }
            } else {
                Path dir = repoDir.resolve(pattern);
                UnitKind kind = Files.isDirectory(dir) ? unitKindAt(dir) : null;
                if (kind == null) {
                    throw new IOException(manifest.manifestPath() + ": member \"" + pattern
                            + "\" holds no unit manifest (expected " + SkillParser.SKILL_FILENAME
                            + ", " + PluginParser.PLUGIN_JSON_PATH + ", " + HarnessParser.TOML_FILENAME
                            + " or a doc-repo " + DocRepoParser.TOML_FILENAME + ")");
                }
                byPath.putIfAbsent(pattern, member(dir, kind, pattern, manifest));
            }
        }
        Map<String, Member> byName = new LinkedHashMap<>();
        for (Member m : byPath.values()) {
            Member clash = byName.putIfAbsent(m.name(), m);
            if (clash != null) {
                throw new IOException(manifest.manifestPath() + ": members " + clash.path() + " and "
                        + m.path() + " are both named \"" + m.name()
                        + "\"; names are unique within a mono-repo");
            }
        }
        List<Member> out = new ArrayList<>(byPath.values());
        out.sort(Comparator.comparing(Member::path));
        return out;
    }

    /** {@link #members(MonoRepoManifest, Path)} of the manifest at {@code repoDir}. */
    public static List<Member> members(Path repoDir) throws IOException {
        return members(load(repoDir), repoDir);
    }

    /**
     * Which kind of unit {@code dir} holds, or null when it holds none. The
     * order is the resolver's: the plugin probe comes first, so a plugin is
     * never read as the skill it contains.
     */
    public static UnitKind unitKindAt(Path dir) {
        if (PluginParser.looksLikePlugin(dir)) return UnitKind.PLUGIN;
        if (HarnessParser.looksLikeHarness(dir)) return UnitKind.HARNESS;
        if (DocRepoParser.looksLikeDocRepo(dir)) return UnitKind.DOC;
        if (Files.isRegularFile(dir.resolve(SkillParser.SKILL_FILENAME), LinkOption.NOFOLLOW_LINKS)
                || Files.isRegularFile(dir.resolve(SkillParser.SKILL_FILENAME))) {
            return UnitKind.SKILL;
        }
        return null;
    }

    /** Load the unit at {@code dir} under its own name. */
    public static AgentUnit loadUnit(Path dir, UnitKind kind) throws IOException {
        return switch (kind) {
            case PLUGIN -> PluginParser.load(dir);
            case HARNESS -> HarnessParser.load(dir);
            case DOC -> DocRepoParser.load(dir);
            case SKILL -> SkillParser.load(dir).asUnit();
            case REPO -> throw new IOException(dir + ": a mono-repo is not a member of a mono-repo");
        };
    }

    /**
     * {@code unit} under another name. A member is loaded under its qualified
     * name {@code <repo>/<unit>}: that is its identity in a home, and the name
     * its own manifest gives it is only the second half.
     */
    public static AgentUnit renamed(AgentUnit unit, String name) {
        return switch (unit) {
            case PluginUnit p -> new PluginUnit(name, p.version(), p.description(), p.cliDependencies(),
                    p.mcpDependencies(), p.references(), p.containedSkills(), p.declaredMcpServers(),
                    p.warnings(), p.sourcePath());
            case SkillUnit s -> {
                Skill k = s.skill();
                yield new Skill(name, k.description(), k.version(), k.cliDependencies(),
                        k.skillReferences(), k.mcpDependencies(), k.rawFrontmatter(), k.body(),
                        k.sourcePath()).asUnit();
            }
            case DocUnit d -> new DocUnit(name, d.version(), d.description(), d.sourcePath(), d.sources());
            case HarnessUnit h -> new HarnessUnit(name, h.version(), h.description(), h.sourcePath(),
                    h.units(), h.docs(), h.mcpTools());
        };
    }

    /** A repository or unit name usable as one half of {@code <repo>/<unit>}. */
    public static boolean validName(String name) {
        return name != null && !name.isBlank()
                && !name.contains("/") && !name.contains("\\")
                && !name.contains(":") && !name.contains("..");
    }

    private static Member member(Path dir, UnitKind kind, String path, MonoRepoManifest manifest)
            throws IOException {
        String name;
        try {
            name = loadUnit(dir, kind).name();
        } catch (IOException | RuntimeException unreadable) {
            throw new IOException(manifest.manifestPath() + ": member \"" + path
                    + "\" could not be read: " + unreadable.getMessage(), unreadable);
        }
        if (!validName(name)) {
            throw new IOException(manifest.manifestPath() + ": member \"" + path + "\" is named \""
                    + name + "\", which cannot be the second half of <repo>/<unit>");
        }
        return new Member(name, kind, path);
    }

    private static String checkedPattern(String raw, Path file) throws IOException {
        String pattern = raw == null ? "" : raw.trim().replace('\\', '/');
        while (pattern.startsWith("./")) pattern = pattern.substring(2);
        while (pattern.endsWith("/")) pattern = pattern.substring(0, pattern.length() - 1);
        if (pattern.isEmpty()) {
            throw new IOException(file + ": [repo] members holds an empty path");
        }
        if (pattern.startsWith("/")) {
            throw new IOException(file + ": member \"" + raw + "\" is absolute; members are "
                    + "paths inside the repository");
        }
        String[] segments = pattern.split("/");
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IOException(file + ": member \"" + raw + "\" leaves the repository or "
                        + "holds an empty segment");
            }
            if (segment.contains("*") || segment.contains("?") || segment.contains("[")) {
                boolean wholeLast = segment.equals("*") && i == segments.length - 1;
                if (!wholeLast) {
                    throw new IOException(file + ": member \"" + raw + "\" is not a path or a "
                            + "one-level glob. Only a whole last segment may be '*' "
                            + "(\"skills/*\"); there is no recursive search for members");
                }
            }
        }
        return pattern;
    }

    private static String string(TomlTable table, String key, Path file) throws IOException {
        Object value = table.get(List.of(key));
        if (value == null) return null;
        if (value instanceof String s) return s;
        throw new IOException(file + ": " + key + " must be a string");
    }
}
