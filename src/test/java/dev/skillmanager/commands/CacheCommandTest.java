package dev.skillmanager.commands;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.artifacts.Artifact;
import dev.skillmanager.artifacts.ArtifactKind;
import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.policy.HomePolicy;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.SkillStore;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-5 (#468): the {@code cache} command family, and the two reports that
 * gained the effective mode. {@code CacheInternal}'s
 * {@code SetHomeCacheDescription}: the home's own layer is written, the
 * class's creation-time choice is cleared, a mode the home cannot honour is
 * refused, and no tree in the home moves.
 */
public final class CacheCommandTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static int run() throws Exception {
        return Tests.suite("CacheCommandTest")

                .test("describe --json: every class, its mode, the deciding layer and what it occupies", () -> {
                    Fixture f = Fixture.create();
                    Files.createDirectories(f.home.cacheDir().resolve("skill-script-alpha-tool/venv"));
                    Files.deleteIfExists(f.home.npmDir());
                    Files.createSymbolicLink(f.home.npmDir(), f.parent.resolve("npm"));
                    Files.writeString(f.project.resolve("skill-project.toml"), """
                            [project]
                            name = "p"

                            [cache]
                            npm = "link"

                            [[cache.dir]]
                            path = "target"
                            mode = "shared"
                            """);

                    Result r = describe(f.home, "--json");
                    assertEquals(0, r.rc, "describe reports");
                    JsonNode doc = JSON.readTree(r.out);
                    assertEquals(CacheCommand.SCHEMA, doc.get("schema").asInt(), "schema");
                    assertEquals(f.parent.toString(), doc.get("parent_home").asText(), "the parent home");
                    assertFalse(doc.get("root_home").asBoolean(), "not the operator root");
                    for (String layer : List.of("creation", "home", "project", "monorepo", "unit", "default")) {
                        assertTrue(doc.get("layers").has(layer), "layers." + layer);
                    }
                    assertTrue(doc.get("layers").get("project").get("present").asBoolean(),
                            "the project layer is present");
                    assertTrue(doc.get("lazy_artifacts").get("declared").isNull(),
                            "lazy_artifacts is reported as not declared");

                    List<String> names = new ArrayList<>();
                    doc.get("classes").forEach(row -> names.add(row.get("class").asText()));
                    assertEquals(List.of("skill-script", "uv-tools", "npm", "tools", "pm", "units", "repos"),
                            names, "one row per class, in a fixed order");

                    JsonNode npm = row(doc, "npm");
                    assertEquals("link", npm.get("mode").asText(), "npm: mode");
                    assertEquals("project", npm.get("layer").asText(), "npm: deciding layer");
                    assertContains(npm.get("source").asText(), "skill-project.toml", "npm: source");
                    assertEquals("link", npm.get("declared").get("project").asText(), "npm: what the project says");
                    assertEquals("private", npm.get("declared").get("default").asText(), "npm: the default");
                    assertEquals("link", npm.get("occupies").get(0).get("kind").asText(),
                            "npm: the home holds a link there");

                    JsonNode script = row(doc, "skill-script");
                    assertEquals("default", script.get("layer").asText(), "skill-script: default");
                    assertEquals("cache/skill-script-alpha-tool",
                            script.get("occupies").get(0).get("path").asText(),
                            "skill-script: each environment tree is listed");
                    assertEquals("directory", script.get("occupies").get(0).get("kind").asText(), "as a directory");
                    assertEquals(1, script.get("occupies").get(0).get("entries").asInt(), "with its entry count");
                    assertEquals("absent", row(doc, "tools").get("occupies").get(0).get("kind").asText(),
                            "a class with no tree is reported absent, not left out");

                    JsonNode dir = doc.get("dirs").get(0);
                    assertEquals("target", dir.get("name").asText(), "the declared directory");
                    assertEquals("shared", dir.get("mode").asText(), "its mode");
                    assertEquals("project", dir.get("layer").asText(), "its deciding layer");
                    assertEquals("project", dir.get("declared_by").asText(), "who declared it");
                    assertTrue(doc.get("profiles").has("full") && doc.get("profiles").has("cheap"),
                            "the built-in profiles are listed");
                    assertEquals(0, doc.get("problems").size(), "no refused table");
                })

                .test("describe: the human report names mode and layer per class", () -> {
                    Fixture f = Fixture.create();
                    HomePolicy.writeLazyArtifacts(f.home, true);
                    Result r = describe(f.home);
                    assertEquals(0, r.rc, "describe reports");
                    assertContains(r.out, "DECIDED BY", "the column is there");
                    assertContains(r.out, "skill-script  lazy     home", "lazy_artifacts reads as lazy, at the home layer");
                    assertContains(r.out, "units         private  default", "and the unit store is the default");
                    assertContains(r.out, "occupies skills (directory", "with what each class occupies");
                })

                .test("set writes the home's own layer and moves nothing else in the home", () -> {
                    Fixture f = Fixture.create();
                    Files.createDirectories(f.home.npmDir().resolve("node_modules/pkg"));
                    Files.writeString(f.home.npmDir().resolve("node_modules/pkg/index.js"), "x");
                    Map<String, String> before = listing(f.home.root());

                    Result r = set(f.home, "npm", "none");
                    assertEquals(0, r.rc, "set succeeds: " + r.out);
                    assertContains(r.out, "nothing in", "and says it moved nothing");

                    assertEquals(Mode.NONE, CacheResolver.forHome(f.home).resolve(CacheClass.NPM).mode(),
                            "the class resolves to what was set");
                    assertEquals(CacheResolver.Layer.HOME,
                            CacheResolver.forHome(f.home).resolve(CacheClass.NPM).layer(), "decided by the home");
                    Map<String, String> after = listing(f.home.root());
                    after.remove(HomePolicy.FILENAME);
                    assertEquals(before, after,
                            "THE CLAIM: npm is now `none` and its tree is still there, byte for byte; "
                                    + "the policy file is the only path that changed");
                })

                .test("set on a class clears that class's creation-time choice, and only that class's", () -> {
                    Fixture f = Fixture.create();
                    new CacheDescription.HomeFile(
                            CacheDescription.EMPTY.withProfile("cheap", null),
                            CacheDescription.EMPTY).write(f.home);
                    assertEquals(CacheResolver.Layer.CREATION,
                            CacheResolver.forHome(f.home).resolve(CacheClass.NPM).layer(),
                            "precondition: the creation choice decides npm");

                    assertEquals(0, set(f.home, "npm", "lazy").rc, "set succeeds");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    assertEquals(CacheResolver.Layer.HOME, r.resolve(CacheClass.NPM).layer(),
                            "the home's own layer now decides npm");
                    assertEquals(Mode.LAZY, r.resolve(CacheClass.NPM).mode(), "with the mode set");
                    assertEquals(null, r.creation().mode(CacheClass.NPM), "npm's creation choice is gone");
                    assertEquals(CacheResolver.Layer.CREATION, r.resolve(CacheClass.TOOLS).layer(),
                            "and every other class keeps its creation choice");
                    assertEquals(Mode.LINK, r.resolve(CacheClass.TOOLS).mode(), "unchanged");
                })

                .test("set unset clears the home's entry and the layer below decides again", () -> {
                    Fixture f = Fixture.create();
                    set(f.home, "npm", "none");
                    assertEquals(0, set(f.home, "npm", "unset").rc, "unset succeeds");
                    assertEquals(CacheResolver.Layer.DEFAULT,
                            CacheResolver.forHome(f.home).resolve(CacheClass.NPM).layer(), "back to the default");
                })

                .test("set refuses a mode the class cannot honour, with the reason, and writes nothing", () -> {
                    Fixture f = Fixture.create();
                    Result r = set(f.home, "units", "link");
                    assertEquals(CacheCommand.REFUSED_EXIT_CODE, r.rc, "refused");
                    assertContains(r.out, "cache set units link refused", "the refusal names the request");
                    assertContains(r.out, "the unit store is content this home edits", "and the reason");
                    assertFalse(Files.exists(HomePolicy.file(f.home)), "nothing was written");
                })

                .test("set refuses link in a home with no parent, and accepts it in one that has one", () -> {
                    SkillStore orphan = new SkillStore(
                            Files.createTempDirectory("cache-cmd-orphan-").resolve(".skill-manager"));
                    orphan.init();
                    Result refused = set(orphan, "tools", "link");
                    assertEquals(CacheCommand.REFUSED_EXIT_CODE, refused.rc, "refused in a parentless home");
                    assertContains(refused.out, "has no parent home", "with the reason");
                    assertFalse(Files.exists(HomePolicy.file(orphan)), "and nothing written");

                    Fixture f = Fixture.create();
                    assertEquals(0, set(f.home, "tools", "link").rc, "accepted where a parent is recorded");
                    assertEquals(Mode.LINK, CacheResolver.forHome(f.home).resolve(CacheClass.TOOLS).mode(),
                            "and it resolves to link");
                })

                .test("set rejects a name that is not a class or a mode", () -> {
                    Fixture f = Fixture.create();
                    Result cls = set(f.home, "venv", "none");
                    assertEquals(CacheCommand.UNKNOWN_NAME_EXIT_CODE, cls.rc, "unknown class");
                    assertContains(cls.out, "skill-script, uv-tools, npm, tools, pm, units, repos", "the classes are listed");
                    Result mode = set(f.home, "npm", "copy");
                    assertEquals(CacheCommand.UNKNOWN_NAME_EXIT_CODE, mode.rc, "unknown mode");
                    assertContains(mode.out, "private, shared, link, lazy, none", "the modes are listed");
                })

                .test("profile full makes every class private at the home layer", () -> {
                    Fixture f = Fixture.create();
                    set(f.home, "npm", "none");
                    assertEquals(0, profile(f.home, "full").rc, "profile succeeds");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    for (CacheClass cls : CacheClass.values()) {
                        assertEquals(Mode.PRIVATE, r.resolve(cls).mode(), cls.wire() + ": private");
                        assertEquals(CacheResolver.Layer.HOME, r.resolve(cls).layer(), cls.wire() + ": by the home");
                    }
                    assertEquals("full", r.home().use(), "recorded as the profile, not as seven entries");
                })

                .test("profile cheap links what can be linked and leaves the unit store private", () -> {
                    Fixture f = Fixture.create();
                    assertEquals(0, profile(f.home, "cheap").rc, "profile succeeds where a parent exists");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    assertEquals(Mode.LINK, r.resolve(CacheClass.SKILL_SCRIPT).mode(), "skill-script");
                    assertEquals(Mode.LINK, r.resolve(CacheClass.PM).mode(), "pm");
                    assertEquals(Mode.PRIVATE, r.resolve(CacheClass.UNITS).mode(), "units");
                    assertEquals(CacheResolver.Layer.DEFAULT, r.resolve(CacheClass.UNITS).layer(),
                            "which cheap does not name");
                })

                .test("profile cheap is refused in a home with no parent, once, naming the classes", () -> {
                    SkillStore orphan = new SkillStore(
                            Files.createTempDirectory("cache-cmd-orphan-").resolve(".skill-manager"));
                    orphan.init();
                    Result r = profile(orphan, "cheap");
                    assertEquals(CacheCommand.REFUSED_EXIT_CODE, r.rc, "refused");
                    assertContains(r.out, "skill-script = link, uv-tools = link", "the classes, on one line");
                    assertContains(r.out, "has no parent home", "and the reason");
                    assertFalse(Files.exists(HomePolicy.file(orphan)), "nothing written");
                })

                // pr-485 #3.
                .test("MRC-17: home clone --cache-profile cheap is refused for a copy at the operator root, as cache profile cheap is", () -> {
                    Fixture f = Fixture.create();
                    Path userHome = Files.createTempDirectory("cache-cmd-userhome-").toRealPath();
                    Path operatorRoot = userHome.resolve(".skill-manager");
                    dev.skillmanager.agent.AgentHomes.setOverride(dev.skillmanager.agent.AgentHomes.HOME, userHome);
                    try {
                        HomeCommand.CacheChoiceRefused refused = null;
                        try {
                            HomeCommand.creationChoice(f.home, operatorRoot, "cheap", List.of());
                        } catch (HomeCommand.CacheChoiceRefused e) {
                            refused = e;
                        }
                        assertTrue(refused != null, "cheap is every class as a link, and the operator "
                                + "root has no parent home: the choice must not be recorded");
                        assertEquals(CacheCommand.REFUSED_EXIT_CODE, refused.exitCode, "refused, as --cache <class>=link is");
                        assertContains(refused.getMessage(), "--cache-profile cheap", "names the request");
                        assertContains(refused.getMessage(), "skill-script = link", "names the classes");
                        assertContains(refused.getMessage(), "no parent home", "and the reason");
                        assertContains(refused.getMessage(), "Nothing was copied", "and that nothing was done");
                        assertFalse(Files.exists(operatorRoot), "nothing was written");
                        // full names no link, so it is still accepted there.
                        assertEquals("full", HomeCommand.creationChoice(f.home, operatorRoot, "full", List.of()).use(),
                                "a profile with no link is recorded as before");
                    } finally {
                        dev.skillmanager.agent.AgentHomes.setOverride(dev.skillmanager.agent.AgentHomes.HOME, null);
                    }
                    // And anywhere else it is recorded by name, as before.
                    Path elsewhere = Files.createTempDirectory("cache-cmd-dest-").resolve(".skill-manager");
                    assertEquals("cheap", HomeCommand.creationChoice(f.home, elsewhere, "cheap", List.of()).use(),
                            "a copy that has a parent may be cheap");
                })

                .test("profile takes one a manifest defines, and carries the definition into the home", () -> {
                    Fixture f = Fixture.create();
                    Files.writeString(f.project.resolve("skill-project.toml"), """
                            [project]
                            name = "p"

                            [cache.profile.ci]
                            npm = "none"
                            tools = "lazy"
                            """);
                    assertEquals(0, profile(f.home, "ci").rc, "a project-defined profile is selectable");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    assertEquals(Mode.NONE, r.resolve(CacheClass.NPM).mode(), "npm from ci");
                    assertEquals(CacheResolver.Layer.HOME, r.resolve(CacheClass.NPM).layer(), "at the home layer");
                    assertTrue(r.home().profiles().containsKey("ci"),
                            "the home's file holds the definition, so it reads without the project");

                    Result unknown = profile(f.home, "nope");
                    assertEquals(CacheCommand.UNKNOWN_NAME_EXIT_CODE, unknown.rc, "an unknown profile");
                    assertContains(unknown.out, "full, cheap, ci", "lists the ones known here");
                })

                .test("profile clears the creation-time choice for the classes it names", () -> {
                    Fixture f = Fixture.create();
                    new CacheDescription.HomeFile(
                            CacheDescription.EMPTY.withClass(CacheClass.NPM, Mode.NONE),
                            CacheDescription.EMPTY).write(f.home);
                    assertEquals(0, profile(f.home, "full").rc, "profile succeeds");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    assertEquals(Mode.PRIVATE, r.resolve(CacheClass.NPM).mode(), "full now decides npm");
                    assertEquals(CacheResolver.Layer.HOME, r.resolve(CacheClass.NPM).layer(), "at the home layer");
                })

                .test("a path that is not a home is refused and nothing is created", () -> {
                    Path decoy = Files.createTempDirectory("cache-cmd-decoy-").resolve("nothing-here");
                    Result r = capture(() -> new CommandLine(new CacheCommand.SetCmd())
                            .execute("--home", decoy.toString(), "npm", "none"));
                    assertEquals(2, r.rc, "NotAHomeException.EXIT_CODE");
                    assertContains(r.out, "is not a Skill Manager home", "the refusal");
                    assertFalse(Files.exists(decoy), "and the path was not created");
                })

                .test("`home describe` reports the effective mode of each class", () -> {
                    Fixture f = Fixture.create();
                    set(f.home, "npm", "none");
                    Result r = capture(() -> new CommandLine(new HomeCommand.DescribeCmd())
                            .execute("--home", f.home.root().toString()));
                    assertEquals(0, r.rc, "describe still describes");
                    assertContains(r.out, "cache:", "the section is there");
                    assertContains(r.out, "npm           none     (decided by home:", "with the mode and the layer");
                    assertContains(r.out, "skill-script  private  (decided by default:", "for every class");
                })

                .test("`artifacts show` reports the cache class of an artifact's outputs and its mode", () -> {
                    Fixture f = Fixture.create();
                    set(f.home, "skill-script", "shared");
                    Files.writeString(f.home.skillsDir().resolve("alpha/skill-manager.toml"),
                            "[cache]\nuv-tools = \"lazy\"\n");
                    Artifact artifact = new Artifact("skill-script-tree:alpha/tool",
                            ArtifactKind.values()[0], "alpha", List.of(),
                            List.of(Artifact.Output.inHome("cache/skill-script-alpha-tool", Artifact.Presence.MISSING),
                                    Artifact.Output.inHome("venvs/cowsay", Artifact.Presence.MISSING),
                                    Artifact.Output.inHome("bin/cli/tool", Artifact.Presence.MISSING),
                                    Artifact.Output.external("/usr/local/bin/x", Artifact.Presence.UNKNOWN)),
                            null, Map.of(), Map.of(), null, null);
                    List<Map<String, Object>> rows = ArtifactsCommand.cacheModes(f.home, artifact);
                    assertEquals(2, rows.size(), "one row per class its in-home outputs fall under");
                    assertEquals("skill-script", rows.get(0).get("class"), "the environment tree's class");
                    assertEquals("shared", rows.get(0).get("mode"), "its effective mode");
                    assertEquals("home", rows.get(0).get("layer"), "and the layer that decided it");
                    assertEquals("uv-tools", rows.get(1).get("class"), "the tool environment's class");
                    assertEquals("lazy", rows.get(1).get("mode"), "asked through the owning unit's own table");
                    assertEquals("unit", rows.get(1).get("layer"), "which decides it");
                })

                .test("review #484-3: a frozen home refuses cache set and cache profile, writing nothing", () -> {
                    Fixture f = Fixture.create();
                    Path policy = f.home.root().resolve("home.policy.toml");
                    Files.writeString(policy, "policy = \"frozen\"\n");
                    Map<String, String> before = listing(f.home.root());
                    Result setOut = set(f.home, "npm", "none");
                    assertTrue(setOut.rc != 0, "cache set is refused in a frozen home: " + setOut.out);
                    assertContains(setOut.out, "frozen", "saying why");
                    Result profileOut = profile(f.home, "full");
                    assertTrue(profileOut.rc != 0, "cache profile is refused in a frozen home: " + profileOut.out);
                    assertContains(profileOut.out, "frozen", "saying why");
                    assertEquals(before, listing(f.home.root()), "and not a byte of the home changed");
                })

                .test("review #484-2: an unreadable description is said, not shown as 'no output under a cache class'", () -> {
                    Fixture f = Fixture.create();
                    Path policy = f.home.root().resolve("home.policy.toml");
                    Files.writeString(policy, (Files.exists(policy) ? Files.readString(policy) : "")
                            + "\n[cache]\nskill-script = \"sideways\"\n");
                    Artifact artifact = new Artifact("skill-script-tree:alpha/tool",
                            ArtifactKind.values()[0], "alpha", List.of(),
                            List.of(Artifact.Output.inHome("cache/skill-script-alpha-tool", Artifact.Presence.MISSING)),
                            null, Map.of(), Map.of(), null, null);
                    List<Map<String, Object>> rows = ArtifactsCommand.cacheModes(f.home, artifact);
                    assertEquals(1, rows.size(), "the output's class is still named: " + rows);
                    assertEquals("skill-script", rows.get(0).get("class"), "which class");
                    assertEquals(null, rows.get(0).get("mode"), "no mode is invented");
                    assertContains(String.valueOf(rows.get(0).get("error")), "could not be read",
                            "and the row says the description could not be read");
                })

                .test("a path maps to the class whose tree holds it", () -> {
                    assertEquals(CacheClass.SKILL_SCRIPT, CacheCommand.classOf("cache/skill-script-a-b/venv/bin/x"), "skill-script");
                    assertEquals(null, CacheCommand.classOf("cache/other"), "the rest of cache/ is no class");
                    assertEquals(CacheClass.UV_TOOLS, CacheCommand.classOf("venvs/x"), "uv-tools");
                    assertEquals(CacheClass.NPM, CacheCommand.classOf("npm"), "npm");
                    assertEquals(null, CacheCommand.classOf("npmrc"), "a sibling with the same prefix is not npm");
                    assertEquals(CacheClass.UNITS, CacheCommand.classOf("plugins/p/skills/s"), "units");
                    assertEquals(null, CacheCommand.classOf("bin/cli/x"), "bin/ is no class");
                    assertEquals(CacheClass.SKILL_SCRIPT, CacheCommand.classOfShim("cli-shim:skill-script/computeq"),
                            "a shim is asked about by the tree it runs out of");
                    assertEquals(CacheClass.UV_TOOLS, CacheCommand.classOfShim("cli-shim:pip/cowsay"), "pip is uv-tools");
                    assertEquals(CacheClass.NPM, CacheCommand.classOfShim("cli-shim:npm/semver"), "npm");
                    assertEquals(null, CacheCommand.classOfShim("cli-shim:brew/kubectl"), "brew provisions nothing here");
                    assertEquals(null, CacheCommand.classOfShim("unit-store:alpha"), "another kind of artifact");
                })

                .runAll();
    }

    // ---------------------------------------------------------------- drivers

    private static JsonNode row(JsonNode doc, String cls) {
        for (JsonNode row : doc.get("classes")) {
            if (cls.equals(row.get("class").asText())) return row;
        }
        throw new AssertionError("no row for " + cls);
    }

    private static Result describe(SkillStore home, String... more) {
        String[] argv = Stream.concat(Stream.of("--home", home.root().toString()), Stream.of(more))
                .toArray(String[]::new);
        return capture(() -> new CommandLine(new CacheCommand.DescribeCmd()).execute(argv));
    }

    private static Result set(SkillStore home, String cls, String mode) {
        return capture(() -> new CommandLine(new CacheCommand.SetCmd())
                .execute("--home", home.root().toString(), cls, mode));
    }

    private static Result profile(SkillStore home, String name) {
        return capture(() -> new CommandLine(new CacheCommand.ProfileCmd())
                .execute("--home", home.root().toString(), name));
    }

    /** Every path under {@code root}, with a file's content, so a moved or rewritten tree shows. */
    private static Map<String, String> listing(Path root) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (p.equals(root)) continue;
                out.put(root.relativize(p).toString(),
                        Files.isRegularFile(p) ? Files.readString(p) : "<dir>");
            }
        }
        return out;
    }

    /** A project directory holding a laid-out home that records a parent home, with one skill. */
    private record Fixture(Path parent, Path project, SkillStore home) {
        static Fixture create() throws IOException {
            Path tmp = Files.createTempDirectory("cache-cmd-").toRealPath();
            Path parent = tmp.resolve("parent/.skill-manager");
            Files.createDirectories(parent.resolve("npm"));
            Path project = tmp.resolve("project");
            SkillStore home = new SkillStore(project.resolve(".skill-manager"));
            home.init();
            Files.createDirectories(home.skillsDir().resolve("alpha"));
            HomeProvenance.recordDescent(parent, home.root());
            return new Fixture(parent, project, home);
        }
    }

    private interface Body { int run(); }

    private static Result capture(Body body) {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int rc = body.run();
            System.out.flush();
            System.err.flush();
            return new Result(rc,
                    out.toString(StandardCharsets.UTF_8) + err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }

    private record Result(int rc, String out) {}
}
