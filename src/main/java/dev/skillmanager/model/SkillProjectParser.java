package dev.skillmanager.model;

import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SkillProjectParser {

    public static final String PRIMARY_TOML_FILENAME = "skill-project.toml";
    public static final String LEGACY_TOML_FILENAME = "skill-manager-project.toml";

    private SkillProjectParser() {}

    public static boolean looksLikeProject(Path dir) {
        Path manifest = findManifest(dir);
        if (manifest == null) return false;
        try {
            TomlParseResult toml = Toml.parse(manifest);
            return !toml.hasErrors() && toml.contains("project");
        } catch (IOException e) {
            return false;
        }
    }

    public static Path requireManifest(Path projectDir) throws IOException {
        Path manifest = findManifest(projectDir);
        if (manifest == null) {
            throw new IOException("Missing " + PRIMARY_TOML_FILENAME + " or "
                    + LEGACY_TOML_FILENAME + " in " + projectDir);
        }
        return manifest;
    }

    public static Path findManifest(Path projectDir) {
        Path primary = projectDir.resolve(PRIMARY_TOML_FILENAME);
        if (Files.isRegularFile(primary)) return primary;
        Path legacy = projectDir.resolve(LEGACY_TOML_FILENAME);
        if (Files.isRegularFile(legacy)) return legacy;
        return null;
    }

    /**
     * The {@code [cache]} table of {@code projectDir}'s project manifest
     * (MRC-5, #468); empty when there is no manifest or no table. Read apart
     * from {@link #load}, so a project without the table loads exactly as it did.
     */
    public static dev.skillmanager.policy.CacheDescription cacheDescription(Path projectDir)
            throws IOException {
        Path manifest = findManifest(projectDir);
        return manifest == null
                ? dev.skillmanager.policy.CacheDescription.EMPTY
                : dev.skillmanager.policy.CacheDescription.read(manifest);
    }

    /**
     * A mono-repo a project declares (MRC-12, #475; DEF-MRC10-002).
     *
     * @param alias    the table key, or the coordinate itself for the array form
     * @param source   the coordinate {@code install} would be given
     * @param revision the commit or ref the WHOLE repository is held at, or
     *                 null to follow its trunk. A member is never pinned
     *                 apart from its repository, so there is no per-member
     *                 revision to declare.
     * @param install  false to declare it without installing it
     */
    public record ProjectRepoRef(String alias, String source, String revision, boolean install) {}

    /**
     * The mono-repos {@code projectDir}'s manifest declares, in the two
     * shapes every unit section takes:
     *
     * <pre>
     * repos = ["github:owner/mono"]            # coordinates
     *
     * [repos.mono]                             # or a keyed table
     * source = "github:owner/mono"
     * revision = "&lt;sha, tag or branch&gt;"        # optional: pins the whole repository
     * install = true                           # optional
     * </pre>
     *
     * <p>Read apart from {@link #load}, as {@link #cacheDescription} is, so a
     * project without the section loads exactly as it did. A project whose
     * own checkout holds {@code skill-manager-repo.toml} does not declare
     * itself here: {@code project resolve} sees that without being told.
     */
    public static List<ProjectRepoRef> repos(Path projectDir) throws IOException {
        Path manifest = findManifest(projectDir);
        return manifest == null ? List.of() : reposOf(manifest);
    }

    /** {@link #repos} for a manifest named directly. */
    public static List<ProjectRepoRef> reposOf(Path manifestPath) throws IOException {
        if (manifestPath == null || !Files.isRegularFile(manifestPath)) return List.of();
        TomlParseResult toml = Toml.parse(manifestPath);
        if (toml.hasErrors()) return List.of();   // load() reports a manifest that does not parse
        Object raw = toml.get("repos");
        if (raw == null) {
            TomlTable project = toml.getTable("project");
            if (project != null) raw = project.get("repos");
        }
        List<ProjectRepoRef> out = new ArrayList<>();
        if (raw instanceof TomlArray array) {
            for (int i = 0; i < array.size(); i++) {
                String source;
                try {
                    source = array.getString(i);
                } catch (org.tomlj.TomlInvalidTypeException wrongShape) {
                    throw new IOException("Unsupported `repos` shape in " + manifestPath + ": repos["
                            + i + "] is a table, and a `repos` array holds coordinate strings. "
                            + "Write either `repos = [\"github:owner/repo\"]` or a keyed table "
                            + "`[repos.<alias>]` with `source = \"...\"`.", wrongShape);
                }
                if (source == null || source.isBlank()) continue;
                out.add(new ProjectRepoRef(source.strip(), source.strip(), null, true));
            }
        } else if (raw instanceof TomlTable table) {
            for (String alias : table.keySet()) {
                TomlTable dep = table.getTable(alias);
                if (dep == null) continue;
                String source = firstNonBlank(dep.getString("source"), dep.getString("coord"));
                if (source == null || source.isBlank()) {
                    throw new IOException("Missing source for project repos." + alias + " in "
                            + manifestPath);
                }
                String revision = dep.getString("revision");
                out.add(new ProjectRepoRef(alias, source.strip(),
                        revision == null || revision.isBlank() ? null : revision.strip(),
                        !Boolean.FALSE.equals(dep.getBoolean("install"))));
            }
        }
        return out;
    }

    public static SkillProject load(Path projectDir) throws IOException {
        return loadManifest(requireManifest(projectDir), projectDir);
    }

    public static SkillProject loadManifest(Path manifestPath) throws IOException {
        return loadManifest(manifestPath, manifestPath.toAbsolutePath().normalize().getParent());
    }

    public static SkillProject loadManifest(Path manifestPath, Path projectRoot) throws IOException {
        if (!Files.isRegularFile(manifestPath)) {
            throw new IOException("Missing project manifest " + manifestPath);
        }
        TomlParseResult toml = Toml.parse(manifestPath);
        if (toml.hasErrors()) {
            StringBuilder sb = new StringBuilder("Failed to parse ").append(manifestPath).append(":\n");
            toml.errors().forEach(err -> sb.append("  ").append(err).append('\n'));
            throw new IOException(sb.toString());
        }
        TomlTable project = toml.getTable("project");
        if (project == null) {
            throw new IOException("Not a skill project: missing [project] table in " + manifestPath);
        }
        String name = firstNonBlank(project.getString("name"), projectRoot.getFileName().toString());
        return new SkillProject(
                name,
                project.getString("version"),
                firstNonBlank(project.getString("description"), ""),
                projectRoot,
                manifestPath,
                parseUnitSection(toml, "skills", UnitKind.SKILL, manifestPath),
                parseUnitSection(toml, "plugins", UnitKind.PLUGIN, manifestPath),
                parseUnitSection(toml, "harnesses", UnitKind.HARNESS, manifestPath),
                parseUnitSection(toml, "docs", UnitKind.DOC, manifestPath),
                SkillParser.parseCliDependencies(toml, "project"),
                SkillParser.parseMcpDependencies(toml, "project"),
                parseEnvs(toml),
                parseLibs(toml, manifestPath),
                parseVendored(toml, manifestPath),
                parseProfiles(toml),
                null
        );
    }

    private static List<SkillProject.ProjectUnitRef> parseUnitSection(
            TomlParseResult toml,
            String section,
            UnitKind kind,
            Path manifestPath) throws IOException {
        List<SkillProject.ProjectUnitRef> out = new ArrayList<>();

        Object rawSection = toml.get(section);
        if (rawSection == null) {
            TomlTable project = toml.getTable("project");
            if (project != null) rawSection = project.get(section);
        }
        if (rawSection instanceof TomlArray array) {
            for (int i = 0; i < array.size(); i++) {
                String raw;
                try {
                    raw = array.getString(i);
                } catch (org.tomlj.TomlInvalidTypeException wrongShape) {
                    // `[[skills]]` — an array OF TABLES — is the shape a
                    // hand-written manifest reaches for first, and tomlj used
                    // to throw `TomlInvalidTypeException` clean out of the CLI:
                    // 18 frames of library and picocli internals, and not one
                    // mention of the file it was reading. The two shapes that
                    // ARE supported are named here, because this refusal is
                    // the only thing the author of the manifest is looking at.
                    throw new IOException("Unsupported `" + section + "` shape in " + manifestPath
                            + ": " + section + "[" + i + "] is a table, and a `" + section
                            + "` array holds coordinate strings. Write either `" + section
                            + " = [\"github:owner/repo\"]` or a keyed table `[" + section
                            + ".<alias>]` with `source = \"...\"` — not `[[" + section + "]]`.",
                            wrongShape);
                }
                if (raw == null || raw.isBlank()) continue;
                UnitReference ref = parseReference(raw, section + "[" + i + "]", manifestPath);
                String alias = firstNonBlank(ref.name(), kind.name().toLowerCase() + "-" + i);
                out.add(new SkillProject.ProjectUnitRef(alias, kind, ref, null, true));
            }
        }

        if (!(rawSection instanceof TomlTable table)) return out;
        for (String alias : table.keySet()) {
            TomlTable dep = table.getTable(alias);
            if (dep == null) continue;
            String source = firstNonBlank(dep.getString("source"), dep.getString("coord"));
            if (source == null || source.isBlank()) {
                throw new IOException("Missing source for project " + section + "." + alias
                        + " in " + manifestPath);
            }
            UnitReference ref = parseReference(source, section + "." + alias + ".source", manifestPath);
            out.add(new SkillProject.ProjectUnitRef(
                    alias,
                    kind,
                    ref,
                    dep.getString("revision"),
                    !Boolean.FALSE.equals(dep.getBoolean("install"))));
        }
        return out;
    }

    private static UnitReference parseReference(String raw, String key, Path manifestPath) throws IOException {
        try {
            return UnitReference.parse(raw);
        } catch (IllegalArgumentException e) {
            throw new IOException("Malformed coord in project " + key + " of "
                    + manifestPath + ": " + e.getMessage(), e);
        }
    }

    private static List<SkillProject.ProjectEnv> parseEnvs(TomlParseResult toml) {
        TomlTable envs = toml.getTable("envs");
        if (envs == null) return List.of();
        List<SkillProject.ProjectEnv> out = new ArrayList<>();
        for (String name : envs.keySet()) {
            TomlTable env = envs.getTable(name);
            if (env == null) continue;
            out.add(new SkillProject.ProjectEnv(
                    name,
                    env.getString("python"),
                    strings(env.getArray("dependencies")),
                    strings(env.getArray("skill_packages")),
                    strings(env.getArray("tools"))));
        }
        return out;
    }

    private static List<SkillProject.ProjectLib> parseLibs(TomlParseResult toml, Path manifestPath) throws IOException {
        TomlArray libs = toml.getArray("libs");
        if (libs == null) return List.of();
        List<SkillProject.ProjectLib> out = new ArrayList<>();
        for (int i = 0; i < libs.size(); i++) {
            TomlTable lib = libs.getTable(i);
            if (lib == null) continue;
            String name = lib.getString("name");
            String source = lib.getString("source");
            try {
                out.add(new SkillProject.ProjectLib(
                        name,
                        source,
                        lib.getString("ref"),
                        lib.getString("sha")));
            } catch (IllegalArgumentException e) {
                throw new IOException("Malformed project libs[" + i + "] in "
                        + manifestPath + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    /**
     * {@code [[vendored]]} — an array of tables, read with the same
     * {@code getArray}/{@code getTable(i)} pair as {@link #parseLibs}. Both
     * blocks are "a list of named things with a source", so they are spelled the
     * same way on purpose; a second idiom for the same shape is the cost this
     * codebase has already decided not to pay again.
     */
    private static List<ProjectVendored> parseVendored(TomlParseResult toml, Path manifestPath)
            throws IOException {
        TomlArray vendored = toml.getArray("vendored");
        if (vendored == null) return List.of();
        List<ProjectVendored> out = new ArrayList<>();
        for (int i = 0; i < vendored.size(); i++) {
            TomlTable entry = vendored.getTable(i);
            if (entry == null) continue;
            try {
                out.add(new ProjectVendored(
                        entry.getString("name"),
                        strings(entry.getArray("paths")),
                        entry.getString("from_unit"),
                        entry.getString("from_subpath"),
                        ProjectVendored.OnInvalid.parse(entry.getString("on_invalid"))));
            } catch (IllegalArgumentException e) {
                throw new IOException("Malformed project vendored[" + i + "] in "
                        + manifestPath + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    private static List<SkillProject.ProjectProfile> parseProfiles(TomlParseResult toml) {
        TomlTable profiles = toml.getTable("profiles");
        if (profiles == null) return List.of();
        List<SkillProject.ProjectProfile> out = new ArrayList<>();
        for (String name : profiles.keySet()) {
            TomlTable profile = profiles.getTable(name);
            if (profile == null) continue;
            out.add(new SkillProject.ProjectProfile(
                    name,
                    strings(profile.getArray("extends")),
                    strings(profile.getArray("skills")),
                    strings(profile.getArray("plugins")),
                    strings(profile.getArray("harnesses")),
                    strings(profile.getArray("docs")),
                    strings(profile.getArray("envs")),
                    strings(profile.getArray("libs"))));
        }
        return out;
    }

    private static List<String> strings(TomlArray arr) {
        if (arr == null) return List.of();
        List<String> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            if (s != null && !s.isBlank()) out.add(s);
        }
        return out;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }
}
