package dev.skillmanager.policy;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver.Decision;
import dev.skillmanager.policy.CacheResolver.DirDecision;
import dev.skillmanager.policy.CacheResolver.Layer;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.SkillStore;
import org.tomlj.Toml;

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
 * MRC-5 (#468): the one resolver. {@code CacheInternal}'s
 * {@code EffectiveModeIsTheMostSpecificLayerSet}, read off the production
 * cascade: every layer decides when it is the most specific one that says
 * something the home can honour, and no layer decides over a more specific one.
 */
public final class CacheResolverTest {

    /** What each layer says about npm in these tests. The layer is what is asserted. */
    private static final Map<Layer, Mode> SAID = Map.of(
            Layer.CREATION, Mode.LINK,
            Layer.HOME, Mode.LAZY,
            Layer.PROJECT, Mode.SHARED,
            Layer.MONOREPO, Mode.NONE,
            Layer.UNIT, Mode.SHARED);

    public static int run() throws Exception {
        return Tests.suite("CacheResolverTest")

                .test("nothing set: the built-in default decides, and it is private", () -> {
                    CacheResolver r = CacheResolver.builder().build();
                    for (CacheClass cls : CacheClass.values()) {
                        Decision d = r.resolve(cls);
                        assertEquals(Layer.DEFAULT, d.layer(), cls.wire() + ": layer");
                        assertEquals(Mode.PRIVATE, d.mode(), cls.wire() + ": full is today's behaviour");
                    }
                })

                .test("each layer decides when it is the most specific one set", () -> {
                    // Layers are added from least to most specific. After each
                    // addition the newest layer must decide: nothing above it
                    // is set, and everything below it is.
                    List<Layer> leastSpecificFirst = List.of(
                            Layer.UNIT, Layer.MONOREPO, Layer.PROJECT, Layer.HOME, Layer.CREATION);
                    for (int top = 0; top < leastSpecificFirst.size(); top++) {
                        CacheResolver.Builder b = CacheResolver.builder().hasParent(true);
                        for (int i = 0; i <= top; i++) set(b, leastSpecificFirst.get(i));
                        Layer expected = leastSpecificFirst.get(top);
                        Decision d = b.build().resolve(CacheClass.NPM);
                        assertEquals(expected, d.layer(), "the most specific layer set decides");
                        assertEquals(SAID.get(expected), d.mode(), "with what that layer says");
                    }
                })

                .test("each layer decides alone, and a class it does not name stays default", () -> {
                    for (Layer layer : SAID.keySet()) {
                        CacheResolver.Builder b = CacheResolver.builder().hasParent(true);
                        set(b, layer);
                        CacheResolver r = b.build();
                        assertEquals(layer, r.resolve(CacheClass.NPM).layer(), layer + " alone decides npm");
                        assertEquals(Layer.DEFAULT, r.resolve(CacheClass.TOOLS).layer(),
                                layer + " says nothing about tools");
                    }
                })

                .test("a less specific layer never decides over a more specific one", () -> {
                    CacheResolver.Builder b = CacheResolver.builder().hasParent(true);
                    for (Layer layer : SAID.keySet()) set(b, layer);
                    CacheResolver r = b.build();
                    assertEquals(Layer.CREATION, r.resolve(CacheClass.NPM).layer(), "all set: creation");
                    for (Layer layer : Layer.values()) {
                        if (layer == Layer.DEFAULT) continue;
                        assertEquals(SAID.get(layer), r.declared(layer, CacheClass.NPM),
                                "and what " + layer + " says is still reported");
                    }
                })

                .test("link does not reach a home with no parent: the next layer is asked", () -> {
                    CacheResolver parentless = CacheResolver.builder()
                            .project(table("[cache]\nnpm = \"link\"\n"))
                            .unit("u", table("[cache]\nnpm = \"lazy\"\n"))
                            .build();
                    Decision d = parentless.resolve(CacheClass.NPM);
                    assertEquals(Layer.UNIT, d.layer(), "the project's link is skipped");
                    assertEquals(Mode.LAZY, d.mode(), "and the unit's entry decides");
                    assertContains(String.join("\n", d.notes()), "no parent home to link to",
                            "the skipped statement is reported with the reason");

                    CacheResolver withParent = CacheResolver.builder().hasParent(true)
                            .project(table("[cache]\nnpm = \"link\"\n"))
                            .unit("u", table("[cache]\nnpm = \"lazy\"\n"))
                            .build();
                    assertEquals(Layer.PROJECT, withParent.resolve(CacheClass.NPM).layer(),
                            "with a parent the same link decides");
                    assertEquals(Mode.LINK, withParent.resolve(CacheClass.NPM).mode(), "as link");
                })

                .test("a link at every layer of a parentless home falls through to private", () -> {
                    CacheResolver r = CacheResolver.builder()
                            .creation(table("[cache]\nnpm = \"link\"\n"))
                            .home(table("[cache]\nnpm = \"link\"\n"))
                            .project(table("[cache]\nuse = \"cheap\"\n"))
                            .build();
                    assertEquals(Layer.DEFAULT, r.resolve(CacheClass.NPM).layer(), "nothing reaches it");
                    assertEquals(Mode.PRIVATE, r.resolve(CacheClass.NPM).mode(), "so it is private");
                })

                .test("lazy_artifacts is the home's own layer: true reads as lazy, false as private", () -> {
                    CacheResolver lazy = CacheResolver.builder().lazyArtifacts(true)
                            .project(table("[cache]\nuse = \"full\"\n")).build();
                    for (CacheClass cls : CacheResolver.LAZY_ARTIFACT_CLASSES) {
                        Decision d = lazy.resolve(cls);
                        assertEquals(Mode.LAZY, d.mode(), cls.wire() + ": lazy");
                        assertEquals(Layer.HOME, d.layer(), cls.wire() + ": decided by the home");
                        assertContains(d.source(), "lazy_artifacts = true", "and the source names the key");
                    }
                    assertEquals(Layer.PROJECT, lazy.resolve(CacheClass.UNITS).layer(),
                            "the key says nothing about the unit store");
                    assertEquals(Layer.PROJECT, lazy.resolve(CacheClass.REPOS).layer(),
                            "nor about mono-repo checkouts");

                    CacheResolver eager = CacheResolver.builder().lazyArtifacts(false)
                            .project(table("[cache]\nnpm = \"shared\"\n")).build();
                    assertEquals(Mode.PRIVATE, eager.resolve(CacheClass.NPM).mode(), "false is private");
                    assertEquals(Layer.HOME, eager.resolve(CacheClass.NPM).layer(), "at the home layer");

                    CacheResolver undeclared = CacheResolver.builder()
                            .project(table("[cache]\nnpm = \"shared\"\n")).build();
                    assertEquals(Layer.PROJECT, undeclared.resolve(CacheClass.NPM).layer(),
                            "undeclared, the key says nothing and the project decides");
                })

                .test("a [cache] entry in the home's file wins over lazy_artifacts in the same file", () -> {
                    CacheResolver r = CacheResolver.builder().lazyArtifacts(true)
                            .home(table("[cache]\nnpm = \"shared\"\n")).build();
                    assertEquals(Mode.SHARED, r.resolve(CacheClass.NPM).mode(), "the class entry");
                    assertEquals(Mode.LAZY, r.resolve(CacheClass.TOOLS).mode(),
                            "and the key still speaks for the classes the table does not name");
                })

                .test("review #484-5: a home's link that cannot reach a parent yields to lazy_artifacts in the same file", () -> {
                    CacheResolver r = CacheResolver.builder().lazyArtifacts(true)
                            .home(table("[cache]\nuse = \"cheap\"\n")).build();
                    for (CacheClass cls : CacheResolver.LAZY_ARTIFACT_CLASSES) {
                        Decision d = r.resolve(cls);
                        if (CacheDescription.builtinProfile("cheap").get(cls) != Mode.LINK) continue;
                        assertEquals(Mode.LAZY, d.mode(), cls.wire() + ": the unhonourable link is skipped for lazy");
                        assertEquals(Layer.HOME, d.layer(), cls.wire() + ": still the home's layer");
                        assertContains(d.source(), "lazy_artifacts = true", cls.wire() + ": named by its key");
                        assertContains(String.join("\n", d.notes()), "no parent home to link to",
                                cls.wire() + ": the skipped link is reported");
                    }
                })

                .test("the unit layer decides for the home only when the units that name a class agree", () -> {
                    CacheResolver agree = CacheResolver.builder()
                            .unit("a", table("[cache]\nskill-script = \"shared\"\n"))
                            .unit("b", table("[cache]\nskill-script = \"shared\"\n"))
                            .unit("c", table("[cache]\nnpm = \"none\"\n"))
                            .build();
                    Decision d = agree.resolve(CacheClass.SKILL_SCRIPT);
                    assertEquals(Layer.UNIT, d.layer(), "two units, one answer");
                    assertEquals(Mode.SHARED, d.mode(), "that answer");
                    assertContains(d.source(), "a, b", "and the source names them");

                    CacheResolver disagree = CacheResolver.builder()
                            .unit("a", table("[cache]\nskill-script = \"shared\"\n"))
                            .unit("b", table("[cache]\nskill-script = \"lazy\"\n"))
                            .build();
                    Decision home = disagree.resolve(CacheClass.SKILL_SCRIPT);
                    assertEquals(Layer.DEFAULT, home.layer(), "no single answer for the home");
                    assertContains(String.join("\n", home.notes()), "units disagree", "and it says why");
                    assertEquals(Mode.SHARED, disagree.resolve(CacheClass.SKILL_SCRIPT, "a").mode(),
                            "each unit's own trees still follow its own entry");
                    assertEquals(Mode.LAZY, disagree.resolve(CacheClass.SKILL_SCRIPT, "b").mode(),
                            "for both of them");
                    assertEquals(Layer.DEFAULT, disagree.resolve(CacheClass.SKILL_SCRIPT, "z").layer(),
                            "and a unit with no table gets the default");
                })

                .test("a per-unit answer still yields to every more specific layer", () -> {
                    CacheResolver r = CacheResolver.builder()
                            .home(table("[cache]\nskill-script = \"none\"\n"))
                            .unit("a", table("[cache]\nskill-script = \"shared\"\n"))
                            .build();
                    assertEquals(Layer.HOME, r.resolve(CacheClass.SKILL_SCRIPT, "a").layer(), "home wins");
                })

                .test("the mono-repo layer takes a table parsed elsewhere", () -> {
                    // MRC-10's hook: it parses its own manifest and hands the
                    // [cache] table in.
                    CacheDescription monorepo = CacheDescription.parse(
                            Toml.parse("[cache]\nrepos = \"shared\"\n").getTable("cache"),
                            "skill-manager-repo.toml");
                    SkillStore home = new SkillStore(
                            Files.createTempDirectory("cache-res-mono-").resolve(".skill-manager"));
                    Files.createDirectories(home.root());
                    Decision d = CacheResolver.forHome(home, monorepo, home.root().getParent())
                            .resolve(CacheClass.REPOS);
                    assertEquals(Layer.MONOREPO, d.layer(), "the mono-repo layer decides");
                    assertEquals(Mode.SHARED, d.mode(), "with its entry");
                    assertContains(d.source(), "skill-manager-repo.toml", "and the origin it was given");
                })

                .test("declared directories resolve through the layers by name", () -> {
                    CacheResolver r = CacheResolver.builder().hasParent(true)
                            .home(table("[[cache.dir]]\nname = \"target\"\npath = \"x\"\nmode = \"none\"\n"))
                            .project(table("""
                                    [[cache.dir]]
                                    path = "target"
                                    mode = "link"

                                    [[cache.dir]]
                                    path = "node_modules"
                                    """))
                            .base(Layer.PROJECT, Path.of("/proj"))
                            .unit("u", table("[[cache.dir]]\npath = \"build\"\nmode = \"shared\"\n"))
                            .unitBase("u", Path.of("/home/skills/u"))
                            .build();
                    List<DirDecision> dirs = r.dirs();
                    assertEquals(List.of("target", "node_modules", "build"),
                            dirs.stream().map(d -> d.dir().name()).toList(),
                            "one row per declaration; the home's entry overrides, it does not add");
                    assertEquals(Mode.NONE, dirs.get(0).decision().mode(), "the home overrides target");
                    assertEquals(Layer.HOME, dirs.get(0).decision().layer(), "and is named as deciding");
                    assertEquals(Layer.PROJECT, dirs.get(0).declaredBy(), "the project declared it");
                    assertEquals(Path.of("/proj/target"), dirs.get(0).path(), "relative to the project");
                    assertEquals(Mode.PRIVATE, dirs.get(1).decision().mode(), "no mode anywhere: private");
                    assertEquals(Layer.DEFAULT, dirs.get(1).decision().layer(), "by default");
                    assertEquals(Mode.SHARED, dirs.get(2).decision().mode(), "a unit's own directory");
                    assertEquals(Path.of("/home/skills/u/build"), dirs.get(2).path(), "under the unit");
                })

                .test("from disk: every file is read, and each decides in turn", () -> {
                    Fixture f = Fixture.create();
                    CacheClass cls = CacheClass.SKILL_SCRIPT;
                    assertEquals(Layer.DEFAULT, f.resolve(cls).layer(), "nothing written yet");

                    Files.writeString(f.home.skillsDir().resolve("alpha/skill-manager.toml"),
                            "[cache]\nskill-script = \"none\"\n");
                    assertEquals(Layer.UNIT, f.resolve(cls).layer(), "skill-manager.toml");

                    Files.writeString(f.project.resolve("skill-project.toml"),
                            "[project]\nname = \"p\"\n\n[cache]\nskill-script = \"shared\"\n");
                    assertEquals(Layer.PROJECT, f.resolve(cls).layer(), "skill-project.toml");
                    assertEquals(Mode.SHARED, f.resolve(cls).mode(), "with its mode");

                    new CacheDescription.HomeFile(CacheDescription.EMPTY,
                            CacheDescription.EMPTY.withClass(cls, Mode.LAZY)).write(f.home);
                    assertEquals(Layer.HOME, f.resolve(cls).layer(), "home.policy.toml [cache]");

                    new CacheDescription.HomeFile(
                            CacheDescription.EMPTY.withClass(cls, Mode.LINK),
                            CacheDescription.EMPTY.withClass(cls, Mode.LAZY)).write(f.home);
                    assertEquals(Layer.CREATION, f.resolve(cls).layer(), "home.policy.toml [cache.creation]");
                    assertEquals(Mode.LINK, f.resolve(cls).mode(),
                            "a link, honoured because the home records a parent that exists");
                })

                .test("from disk: a plugin and its contained skill each carry a table", () -> {
                    Fixture f = Fixture.create();
                    Path plugin = f.home.pluginsDir().resolve("bundle");
                    Files.createDirectories(plugin.resolve(".claude-plugin"));
                    Files.writeString(plugin.resolve(".claude-plugin/plugin.json"), "{\"name\":\"bundle\"}");
                    Files.writeString(plugin.resolve("skill-manager-plugin.toml"),
                            "[cache]\nnpm = \"shared\"\n");
                    Files.createDirectories(plugin.resolve("skills/inner"));
                    Files.writeString(plugin.resolve("skills/inner/skill-manager.toml"),
                            "[cache]\ntools = \"lazy\"\n");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    assertEquals(Mode.SHARED, r.resolve(CacheClass.NPM).mode(), "skill-manager-plugin.toml");
                    assertEquals(Mode.LAZY, r.resolve(CacheClass.TOOLS, "bundle:inner").mode(),
                            "plugins/<plugin>/skills/<skill>/skill-manager.toml, by qualified name");
                })

                .test("from disk: a refused unit table is reported and reads as saying nothing", () -> {
                    Fixture f = Fixture.create();
                    Files.writeString(f.home.skillsDir().resolve("alpha/skill-manager.toml"),
                            "[cache]\nunits = \"link\"\n");
                    CacheResolver r = CacheResolver.forHome(f.home);
                    assertEquals(Layer.DEFAULT, r.resolve(CacheClass.UNITS).layer(), "it decides nothing");
                    assertEquals(1, r.problems().size(), "and it is named");
                    assertContains(r.problems().get(0), "units = \"link\" is refused", "with the reason");
                })

                .test("from disk: a refused table in the home's own file fails the read", () -> {
                    Fixture f = Fixture.create();
                    Files.writeString(HomePolicy.file(f.home),
                            "policy = \"live\"\n\n[cache]\nunits = \"link\"\n");
                    try {
                        CacheResolver.forHome(f.home);
                        throw new AssertionError("the home's own file was read past a refused table");
                    } catch (IOException refused) {
                        assertContains(refused.getMessage(), "units = \"link\" is refused", "the reason");
                    }
                })

                .test("a parent is the recorded clone source while it exists", () -> {
                    Fixture f = Fixture.create();
                    assertEquals(f.parent.toRealPath(), CacheResolver.parentHome(f.home).toRealPath(),
                            "the home it was cloned from");
                    SkillStore orphan = new SkillStore(
                            Files.createTempDirectory("cache-res-orphan-").resolve(".skill-manager"));
                    Files.createDirectories(orphan.root());
                    assertEquals(null, CacheResolver.parentHome(orphan), "no record, no parent");
                    HomeProvenance.recordDescent(orphan.root().resolveSibling("gone"), orphan.root());
                    assertEquals(null, CacheResolver.parentHome(orphan),
                            "a recorded source that is not there is not a parent");
                })

                .test("the operator root has no parent and no project layer", () -> {
                    // Read-only: nothing is written under the user home.
                    SkillStore root = new SkillStore(
                            dev.skillmanager.agent.AgentHomes.userHome().resolve(".skill-manager"));
                    assertTrue(HomePolicy.isRootHome(root), "precondition: this is the root tier");
                    assertEquals(null, CacheResolver.parentHome(root), "no parent");
                    assertEquals(null, CacheResolver.projectDir(root),
                            "a skill-project.toml beside it would not govern it");
                })

                .test("the project layer is the manifest beside a home named .skill-manager", () -> {
                    Fixture f = Fixture.create();
                    assertEquals(null, CacheResolver.projectDir(f.home), "no manifest, no project layer");
                    Files.writeString(f.project.resolve("skill-project.toml"), "[project]\nname = \"p\"\n");
                    assertEquals(f.project.toRealPath(), CacheResolver.projectDir(f.home).toRealPath(),
                            "the directory holding the home");
                    SkillStore bare = new SkillStore(
                            Files.createTempDirectory("cache-res-bare-").resolve("home"));
                    Files.createDirectories(bare.root());
                    Files.writeString(bare.root().resolveSibling("skill-project.toml"),
                            "[project]\nname = \"p\"\n");
                    assertFalse(CacheResolver.projectDir(bare) != null,
                            "a home not named .skill-manager is not a project's home");
                })

                .runAll();
    }

    private static void set(CacheResolver.Builder b, Layer layer) throws IOException {
        CacheDescription d = table("[cache]\nnpm = \"" + SAID.get(layer).wire() + "\"\n");
        switch (layer) {
            case CREATION -> b.creation(d);
            case HOME -> b.home(d);
            case PROJECT -> b.project(d);
            case MONOREPO -> b.monorepo(d);
            case UNIT -> b.unit("owner", d);
            default -> throw new IllegalArgumentException(layer.toString());
        }
    }

    private static CacheDescription table(String toml) throws IOException {
        return CacheDescription.parse(Toml.parse(toml).getTable("cache"), "test");
    }

    /** A project directory holding a home cloned (by record) from a parent home, with one skill. */
    private record Fixture(Path parent, Path project, SkillStore home) {
        static Fixture create() throws IOException {
            Path tmp = Files.createTempDirectory("cache-res-");
            Path parent = tmp.resolve("parent/.skill-manager");
            Files.createDirectories(parent);
            Path project = tmp.resolve("project");
            SkillStore home = new SkillStore(project.resolve(".skill-manager"));
            Files.createDirectories(home.skillsDir().resolve("alpha"));
            Files.createDirectories(home.pluginsDir());
            HomeProvenance.recordDescent(parent, home.root());
            return new Fixture(parent, project, home);
        }

        Decision resolve(CacheClass cls) throws IOException {
            return CacheResolver.forHome(home).resolve(cls);
        }
    }
}
