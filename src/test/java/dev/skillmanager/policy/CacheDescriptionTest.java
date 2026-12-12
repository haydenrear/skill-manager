package dev.skillmanager.policy;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.model.PluginParser;
import dev.skillmanager.model.SkillParser;
import dev.skillmanager.model.SkillProjectParser;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-5 (#468): the {@code [cache]} table as one parsed layer. Parsing, the
 * four files that carry it, the built-in profiles, and the refusals a table
 * meets where it is written. Precedence between layers is
 * {@link CacheResolverTest}.
 */
public final class CacheDescriptionTest {

    public static int run() throws Exception {
        return Tests.suite("CacheDescriptionTest")

                .test("every form of the table parses: use, class = mode, profile, dir", () -> {
                    CacheDescription d = parse("""
                            [cache]
                            use = "ci"
                            skill-script = "shared"
                            uv-tools = "link"

                            [cache.profile.ci]
                            npm = "none"
                            tools = "lazy"

                            [[cache.dir]]
                            path = "target"
                            mode = "link"
                            env = { CARGO_TARGET_DIR = "target" }

                            [[cache.dir]]
                            name = "modules"
                            path = "web/node_modules"
                            """);
                    assertEquals("ci", d.use(), "the selected profile");
                    assertEquals(Mode.SHARED, d.mode(CacheClass.SKILL_SCRIPT), "an explicit class");
                    assertEquals(Mode.LINK, d.mode(CacheClass.UV_TOOLS), "a second explicit class");
                    assertEquals(Mode.NONE, d.mode(CacheClass.NPM),
                            "a class only the selected profile names comes from the profile");
                    assertEquals(null, d.mode(CacheClass.PM), "a class nothing names is unset");
                    assertEquals(2, d.dirs().size(), "both directories");
                    assertEquals("target", d.dirs().get(0).name(), "a dir's name defaults to its path");
                    assertEquals(Mode.LINK, d.dirs().get(0).mode(), "its mode");
                    assertEquals(Map.of("CARGO_TARGET_DIR", "target"), d.dirs().get(0).env(), "its env");
                    assertEquals("modules", d.dirs().get(1).name(), "an explicit name");
                    assertEquals(null, d.dirs().get(1).mode(), "a dir may leave its mode to the layers");
                })

                .test("an explicit class wins over the selected profile in the same table", () -> {
                    CacheDescription d = parse("""
                            [cache]
                            use = "cheap"
                            npm = "none"
                            """);
                    assertEquals(Mode.NONE, d.mode(CacheClass.NPM), "explicit");
                    assertEquals(Mode.LINK, d.mode(CacheClass.TOOLS), "from cheap");
                })

                .test("a file with no [cache] table, and no file at all, read as empty", () -> {
                    Path dir = Files.createTempDirectory("cache-desc-none-");
                    Files.writeString(dir.resolve("skill-manager.toml"), "[skill]\nname = \"x\"\n");
                    assertTrue(CacheDescription.read(dir.resolve("skill-manager.toml")).isEmpty(),
                            "no table");
                    assertTrue(CacheDescription.read(dir.resolve("absent.toml")).isEmpty(), "no file");
                })

                .test("the four manifests are read by their own parsers", () -> {
                    Path dir = Files.createTempDirectory("cache-desc-files-");
                    String table = "[cache]\nnpm = \"shared\"\n";
                    Files.writeString(dir.resolve(SkillParser.TOML_FILENAME), table);
                    Files.writeString(dir.resolve(PluginParser.TOML_FILENAME), "[cache]\nnpm = \"lazy\"\n");
                    Files.writeString(dir.resolve(SkillProjectParser.PRIMARY_TOML_FILENAME),
                            "[project]\nname = \"p\"\n\n[cache]\nnpm = \"none\"\n");
                    assertEquals(Mode.SHARED, SkillParser.cacheDescription(dir).mode(CacheClass.NPM),
                            "skill-manager.toml");
                    assertEquals(Mode.LAZY, PluginParser.cacheDescription(dir).mode(CacheClass.NPM),
                            "skill-manager-plugin.toml");
                    assertEquals(Mode.NONE, SkillProjectParser.cacheDescription(dir).mode(CacheClass.NPM),
                            "skill-project.toml");

                    SkillStore home = new SkillStore(Files.createTempDirectory("cache-desc-home-"));
                    Files.writeString(HomePolicy.file(home), """
                            policy = "live"

                            [cache]
                            npm = "private"

                            [cache.creation]
                            use = "full"
                            tools = "lazy"
                            """);
                    CacheDescription.HomeFile file = CacheDescription.HomeFile.read(home);
                    assertEquals(Mode.PRIVATE, file.own().mode(CacheClass.NPM), "home.policy.toml [cache]");
                    assertEquals(null, file.own().mode(CacheClass.TOOLS),
                            "the creation table is not part of the own layer");
                    assertEquals(Mode.LAZY, file.creation().mode(CacheClass.TOOLS), "[cache.creation]");
                    assertEquals(Mode.PRIVATE, file.creation().mode(CacheClass.PM),
                            "and its `use` is a profile like any other");
                })

                .test("a project with no [cache] table still loads as a project", () -> {
                    Path dir = Files.createTempDirectory("cache-desc-project-");
                    Files.writeString(dir.resolve(SkillProjectParser.PRIMARY_TOML_FILENAME),
                            "[project]\nname = \"p\"\n\n[cache]\nnpm = \"none\"\n");
                    assertEquals("p", SkillProjectParser.load(dir).name(),
                            "the project parser is not disturbed by the table");
                })

                .test("built in: full is every class private, cheap links what can be linked", () -> {
                    Map<CacheClass, Mode> full = CacheDescription.builtinProfile("full");
                    for (CacheClass c : CacheClass.values()) {
                        assertEquals(Mode.PRIVATE, full.get(c), "full: " + c.wire());
                    }
                    Map<CacheClass, Mode> cheap = CacheDescription.builtinProfile("cheap");
                    for (CacheClass c : List.of(CacheClass.SKILL_SCRIPT, CacheClass.UV_TOOLS,
                            CacheClass.NPM, CacheClass.TOOLS, CacheClass.PM, CacheClass.REPOS)) {
                        assertEquals(Mode.LINK, cheap.get(c), "cheap: " + c.wire());
                    }
                    assertFalse(cheap.containsKey(CacheClass.UNITS),
                            "cheap says nothing about units, which cannot be a link");
                    assertEquals(null, CacheDescription.builtinProfile("nope"), "no such profile");
                })

                .test("refused where written: an unknown class, an unknown mode", () -> {
                    assertContains(refusal("[cache]\nvenv = \"private\"\n"),
                            "unknown cache class \"venv\"", "the class is named");
                    assertContains(refusal("[cache]\nnpm = \"copy\"\n"),
                            "\"copy\" is not a cache mode", "the mode is named");
                    assertContains(refusal("[cache]\nnpm = true\n"), "must be a string", "the type");
                })

                .test("refused where written: a mode the class cannot honour, with the reason", () -> {
                    assertContains(refusal("[cache]\nunits = \"link\"\n"),
                            "units = \"link\" is refused: the unit store is content this home edits",
                            "link on units, and why");
                    assertContains(refusal("[cache]\nunits = \"none\"\n"), "is refused", "none on units");
                    assertContains(refusal("[cache]\nrepos = \"lazy\"\n"),
                            "no first use to defer to", "lazy on repos, and why");
                    assertContains(refusal("[cache.profile.p]\nunits = \"shared\"\n"),
                            "[cache.profile.p] units", "a profile body is held to the same rule");
                })

                .test("refused where written: profile mistakes", () -> {
                    assertContains(refusal("[cache]\nprofile = \"cheap\"\n"),
                            "to select a profile write use = \"<name>\"",
                            "`profile = \"x\"` is the likely typo and the message says what to write");
                    assertContains(refusal("[cache]\nuse = \"missing\"\n"),
                            "names no profile", "an undefined profile");
                    assertContains(refusal("[cache.profile.full]\nnpm = \"none\"\n"),
                            "redefines a built-in profile", "full cannot be redefined");
                })

                .test("refused where written: directory mistakes", () -> {
                    assertContains(refusal("[[cache.dir]]\nmode = \"link\"\n"), "needs a path", "no path");
                    assertContains(refusal("[[cache.dir]]\npath = \"../out\"\n"),
                            "must stay inside", "a path that leaves the manifest's directory");
                    // Review of #484 (n 6): the manifest's own directory is not a cache directory.
                    for (String whole : new String[] {".", "./", "a/..", "./a/.."}) {
                        assertContains(refusal("[[cache.dir]]\npath = \"" + whole + "\"\n"),
                                "names the directory holding the manifest itself",
                                "path \"" + whole + "\" is the manifest's own directory");
                    }
                    assertContains(refusal("[[cache.dir]]\npath = \"a\"\n\n[[cache.dir]]\npath = \"a\"\n"),
                            "declared twice", "one name, two entries");
                    assertContains(refusal("[[cache.dir]]\npath = \"a\"\nkind = \"x\"\n"),
                            "unknown key \"kind\"", "an unknown key");
                })

                .test("[cache.creation] belongs to the home's file only", () -> {
                    assertContains(refusal("[cache.creation]\nnpm = \"none\"\n"),
                            "belongs to home.policy.toml only", "a manifest may not carry it");
                })

                .test("a table survives being written and read back", () -> {
                    CacheDescription d = parse("""
                            [cache]
                            use = "ci"
                            skill-script = "shared"

                            [cache.profile.ci]
                            npm = "none"

                            [[cache.dir]]
                            name = "t"
                            path = "target"
                            mode = "link"
                            env = { CARGO_TARGET_DIR = "target" }
                            """);
                    CacheDescription back = parse(d.toToml("cache"));
                    assertEquals(d.use(), back.use(), "use");
                    assertEquals(d.classes(), back.classes(), "classes");
                    assertEquals(d.profiles(), back.profiles(), "profiles");
                    assertEquals(d.dirs(), back.dirs(), "dirs");
                })

                .test("writing the home's layers keeps policy and lazy_artifacts, and the reverse", () -> {
                    SkillStore home = new SkillStore(Files.createTempDirectory("cache-desc-write-"));
                    HomePolicy.write(home, HomePolicy.FROZEN);
                    HomePolicy.writeLazyArtifacts(home, true);

                    new CacheDescription.HomeFile(
                            CacheDescription.EMPTY.withClass(CacheClass.TOOLS, Mode.LAZY),
                            CacheDescription.EMPTY.withClass(CacheClass.NPM, Mode.NONE)).write(home);
                    assertEquals(HomePolicy.FROZEN, HomePolicy.load(home), "the policy is kept");
                    assertEquals(Boolean.TRUE, HomePolicy.declaredLazyArtifacts(home),
                            "lazy_artifacts is kept");

                    // bootstrap-home.sh runs `home policy live` after every clone.
                    HomePolicy.write(home, HomePolicy.LIVE);
                    HomePolicy.writeLazyArtifacts(home, false);
                    CacheDescription.HomeFile file = CacheDescription.HomeFile.read(home);
                    assertEquals(Mode.NONE, file.own().mode(CacheClass.NPM),
                            "a policy rewrite does not drop the own layer");
                    assertEquals(Mode.LAZY, file.creation().mode(CacheClass.TOOLS),
                            "nor the creation-time choice");
                })

                .test("a home with no policy file gets one declaring live, and nothing else", () -> {
                    Path root = Files.createTempDirectory("cache-desc-fresh-");
                    SkillStore home = new SkillStore(root);
                    new CacheDescription.HomeFile(CacheDescription.EMPTY,
                            CacheDescription.EMPTY.withClass(CacheClass.NPM, Mode.NONE)).write(home);
                    assertEquals(HomePolicy.LIVE, HomePolicy.load(home), "live, as its absence meant");
                    assertEquals(null, HomePolicy.declaredLazyArtifacts(home),
                            "lazy_artifacts is not declared on the home's behalf");
                    try (var entries = Files.list(root)) {
                        assertEquals(List.of(HomePolicy.FILENAME),
                                entries.map(p -> p.getFileName().toString()).toList(),
                                "the policy file is the only thing written");
                    }
                })

                .test("a new home inherits its parent's own layer with the creation choice folded in", () -> {
                    CacheDescription own = parse("[cache]\nnpm = \"none\"\ntools = \"lazy\"\n");
                    CacheDescription creation = parse("[cache]\ntools = \"shared\"\n");
                    CacheDescription child = CacheDescription.inherited(own, creation);
                    assertEquals(Mode.NONE, child.mode(CacheClass.NPM), "the parent's own entry");
                    assertEquals(Mode.SHARED, child.mode(CacheClass.TOOLS),
                            "the parent's creation choice wins over its own entry");
                })

                .runAll();
    }

    private static CacheDescription parse(String toml) throws IOException {
        Path file = Files.createTempDirectory("cache-desc-").resolve("manifest.toml");
        Files.writeString(file, toml);
        return CacheDescription.read(file);
    }

    private static String refusal(String toml) {
        try {
            parse(toml);
        } catch (IOException refused) {
            return refused.getMessage();
        }
        throw new AssertionError("the table was accepted:\n" + toml);
    }
}
