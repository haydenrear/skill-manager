package dev.skillmanager.monorepo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.fixtures.DepSpec;
import dev.skillmanager._lib.fixtures.UnitFixtures;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.ListCommand;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheShape;
import dev.skillmanager.store.HomeCloner;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitRepo;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.ProvisionHomeCheckout;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.UnitLocator;
import dev.skillmanager.store.UnitLocator.Place;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-10 (#473): a mono-repo is one checkout an agent can find, and its member
 * units are loaded from inside it.
 *
 * <p>{@code MonoRepoInternal}: {@code InstallMonoRepo}, {@code LoadMemberUnit},
 * {@code ResolveBareName}; {@code MonoRepoSyncInternal}:
 * {@code ProvisionHomeCheckout}. Every case builds its repository and its
 * homes under a temp directory, with the agent homes sandboxed by
 * {@link TestHarness}.
 */
public final class MonoRepoInstallTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REPO = "acme";

    public static int run() throws Exception {
        return Tests.suite("MonoRepoInstallTest")

                .test("install from a bare repository: ONE checkout, and one record per member naming repository and path", () -> {
                    try (Fixture f = Fixture.create()) {
                        MonoRepoInstaller.Outcome done = f.install(f.root, "git+file://" + f.bare);
                        assertEquals(0, done.exitCode(), "installed");
                        assertEquals(REPO, done.repo(), "the repository's name is the manifest's");
                        assertEquals(Holding.PRIMARY, done.holding(), "a home with no parent holds the primary clone");
                        assertEquals(List.of("acme/alpha", "acme/beta"), done.members(), "members, qualified");

                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        assertEquals(f.root.root().resolve("repos/acme"), checkout, "at <home>/repos/<name>");
                        assertTrue(Files.isDirectory(checkout.resolve(".git")), "a git repository of its own");
                        assertEquals(1, gitDirsUnder(f.root.root()), "exactly one checkout in the home");
                        // Not copied apart: nothing under skills/ or plugins/.
                        assertEquals(List.of(), children(f.root.skillsDir()), "skills/ holds no copy");
                        assertEquals(List.of(), children(f.root.pluginsDir()), "plugins/ holds no copy");

                        InstalledUnit repo = MonoRepos.record(f.root, REPO).orElseThrow();
                        assertEquals(UnitKind.REPO, repo.unitKind(), "the repository is recorded as a mono-repo");
                        assertEquals(f.head, repo.gitHash(), "at the commit installed");
                        assertEquals(null, repo.checkout(), "the checkout is this home's");

                        InstalledUnit alpha = new UnitStore(f.root).read("acme/alpha").orElseThrow();
                        assertEquals(UnitKind.SKILL, alpha.unitKind(), "member kind");
                        assertEquals("skills/alpha", alpha.subpath(), "the path inside the repository");
                        assertEquals(repo.repository(), alpha.repository(), "the repository it belongs to");
                        assertEquals(repo.gitHash(), alpha.gitHash(), "at the repository's commit, not its own");
                        assertEquals("1.2.3", alpha.version(), "at the repository's version, not its own");
                        assertEquals(List.of(), alpha.errors(), "no error record");
                        InstalledUnit beta = new UnitStore(f.root).read("acme/beta").orElseThrow();
                        assertEquals("plugins/beta", beta.subpath(), "plugin member path");
                        assertEquals(List.of(), beta.errors(), "no error record");
                        assertTrue(Files.isRegularFile(f.root.installedDir().resolve("acme/alpha.json")),
                                "member records are kept below the repository's name");
                    }
                })

                .test("a member is loaded from inside the checkout, with no NEEDS_GIT_MIGRATION", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        assertEquals(checkout.resolve("skills/alpha"), f.root.unitDir("acme/alpha", UnitKind.SKILL),
                                "unitDir is the path inside the checkout");
                        assertTrue(f.root.containsUnit("acme/alpha"), "the store holds it");
                        AgentUnit alpha = f.root.loadUnit("acme/alpha").orElseThrow();
                        assertEquals("acme/alpha", alpha.name(), "loaded under its qualified name");
                        List<String> listed = f.root.listInstalledUnits().units().stream().map(AgentUnit::name).toList();
                        assertEquals(List.of("acme/alpha", "acme/beta"), listed, "listed like any unit");
                        for (InstalledUnit member : MonoRepos.memberRecords(f.root, REPO)) {
                            for (InstalledUnit.UnitError e : member.errors()) {
                                assertFalse(e.kind() == InstalledUnit.ErrorKind.NEEDS_GIT_MIGRATION,
                                        member.name() + " carries NEEDS_GIT_MIGRATION");
                            }
                        }
                        // The member's repository is the shared checkout (MRC-6's UnitRepo).
                        UnitRepo.Location at = UnitRepo.of(f.root, new UnitStore(f.root).read("acme/alpha").orElseThrow())
                                .orElseThrow();
                        assertEquals(checkout.toRealPath(), at.root().toRealPath(), "UnitRepo names the one checkout");
                        assertEquals("skills/alpha", at.subpath(), "and the member's path in it");
                    }
                })

                .test("list says which repository a member belongs to, and where in it", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "solo", DepSpec.empty());
                        ListCommand list = new ListCommand(f.root);
                        new picocli.CommandLine(list).parseArgs("--json");
                        Captured out = capture(list);
                        assertEquals(0, out.rc, "list --json");
                        JsonNode units = JSON.readTree(out.stdout).get("units");
                        JsonNode alpha = byName(units, "acme/alpha");
                        assertEquals("acme", alpha.get("repository").asText(), "repository");
                        assertEquals("skills/alpha", alpha.get("path").asText(), "path");
                        assertFalse(byName(units, "solo").has("repository"), "a unit of its own names no repository");
                    }
                })

                .test("qualified names: <repo>/<unit> and <repo>/<plugin>:<skill>", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitLocator locator = new UnitLocator(f.root);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        UnitLocator.Found alpha = locator.require("acme/alpha");
                        assertEquals(Place.MEMBER, alpha.place(), "a member");
                        assertEquals(checkout.resolve("skills/alpha"), alpha.dir(), "member directory");
                        assertEquals("acme", alpha.repo(), "its repository");
                        UnitLocator.Found inner = locator.require("acme/beta:inner");
                        assertEquals(Place.MEMBER_PLUGIN_SKILL, inner.place(), "a skill a member plugin contains");
                        assertEquals(checkout.resolve("plugins/beta/skills/inner"), inner.dir(), "contained skill directory");
                        assertEquals("acme/beta", inner.plugin(), "its plugin");
                        assertEquals(checkout.resolve("plugins/beta/skills/inner"),
                                f.root.qualifiedSkillDir("acme/beta:inner").orElseThrow(), "the store agrees");
                        assertTrue(locator.locate("acme/gamma") instanceof UnitLocator.NotFound,
                                "a manifest-bearing directory nothing lists is not a member");
                        assertTrue(locator.locate("acme/alpha:inner") instanceof UnitLocator.NotFound,
                                "a skill member contains nothing");
                        assertTrue(locator.locate("other/alpha") instanceof UnitLocator.NotFound, "an unknown repository");
                    }
                })

                .test("ONE locator, three places: the home, a plugin's contained skill, a mono-repo member", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "solo", DepSpec.empty());
                        MonoRepoFixture.plugin(f.root.pluginsDir().resolve("packed"), "packed", "bundled");
                        UnitLocator locator = new UnitLocator(f.root);
                        assertEquals(Place.HOME, locator.require("solo").place(), "skills/<unit>");
                        assertEquals(Place.HOME, locator.require("packed").place(), "plugins/<unit>");
                        UnitLocator.Found bundled = locator.require("bundled");
                        assertEquals(Place.PLUGIN_SKILL, bundled.place(), "plugins/<plugin>/skills/<unit>, by bare name");
                        assertEquals("packed:bundled", bundled.name(), "named plugin:skill");
                        assertEquals(Place.PLUGIN_SKILL, locator.require("packed:bundled").place(), "and by plugin:skill");
                        UnitLocator.Found alpha = locator.require("alpha");
                        assertEquals(Place.MEMBER, alpha.place(), "a member, by its bare name");
                        assertEquals("acme/alpha", alpha.name(), "resolves to the qualified name");
                        assertEquals(Place.MEMBER_PLUGIN_SKILL, locator.require("inner").place(),
                                "a member plugin's contained skill, by bare name");
                        assertTrue(locator.locate("absent") instanceof UnitLocator.NotFound, "nothing of that name");
                        assertTrue(locator.locate("../solo") instanceof UnitLocator.NotFound, "a path is not a name");
                    }
                })

                .test("a bare name resolves only when exactly one installed unit has it; otherwise it is refused, listing them", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitLocator locator = new UnitLocator(f.root);
                        assertTrue(locator.locate("alpha") instanceof UnitLocator.Resolved, "one unit named alpha: resolves");

                        // A second mono-repo with a member of the same name. Install is not refused.
                        Path other = MonoRepoFixture.commit(MonoRepoFixture.write(f.tmp.resolve("other"), "zeta"));
                        assertEquals(0, f.install(f.root, "file:" + other).exitCode(), "a same-named member installs");
                        UnitLocator.Result bare = locator.locate("alpha");
                        assertTrue(bare instanceof UnitLocator.Ambiguous, "two installed units named alpha: refused");
                        UnitLocator.Ambiguous ambiguous = (UnitLocator.Ambiguous) bare;
                        assertEquals(List.of("acme/alpha", "zeta/alpha"),
                                ambiguous.candidates().stream().map(UnitLocator.Found::name).toList(), "both candidates");
                        assertContains(ambiguous.message(), "acme/alpha", "the refusal lists one");
                        assertContains(ambiguous.message(), "zeta/alpha", "and the other");
                        assertContains(failure(() -> locator.require("alpha")), "ambiguous", "require refuses too");
                        // Qualified names still resolve.
                        assertEquals("zeta/alpha", locator.require("zeta/alpha").name(), "qualified: zeta");
                        assertEquals("acme/alpha", locator.require("acme/alpha").name(), "qualified: acme");

                        // Where names are flat, the one installed first keeps the name.
                        assertEquals("acme/alpha", locator.flatNameHolder("alpha", UnitKind.SKILL).orElseThrow().name(),
                                "the first installed keeps the flat name");
                        assertTrue(locator.holdsFlatName("acme/alpha", UnitKind.SKILL), "acme/alpha is projected");
                        assertFalse(locator.holdsFlatName("zeta/alpha", UnitKind.SKILL), "zeta/alpha is not");
                        assertTrue(locator.holdsFlatName("acme/beta", UnitKind.PLUGIN), "a name nothing shares is held");
                        var claude = new dev.skillmanager.project.ClaudeProjector(
                                f.harness.claudeHome().resolve(".claude/skills"),
                                f.harness.claudeHome().resolve(".claude/plugins"));
                        assertEquals(1, claude.planProjection(f.root.loadUnit("acme/alpha").orElseThrow(), f.root).size(),
                                "the holder is projected under its bare name");
                        assertEquals(0, claude.planProjection(f.root.loadUnit("zeta/alpha").orElseThrow(), f.root).size(),
                                "the other is not projected over it");

                        // A unit of its own with that name makes three.
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "alpha", DepSpec.empty());
                        assertEquals(3, ((UnitLocator.Ambiguous) locator.locate("alpha")).candidates().size(),
                                "the home's own unit is a candidate like the others");
                    }
                })

                .test("MAN2-6: a unit installed alone under a member's name is offered, and addressed, by a name of its own", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "alpha", DepSpec.empty());
                        UnitLocator locator = new UnitLocator(f.root);
                        UnitLocator.Ambiguous ambiguous = (UnitLocator.Ambiguous) locator.locate("alpha");
                        // Every name the refusal offers addresses exactly one candidate.
                        for (UnitLocator.Found candidate : ambiguous.candidates()) {
                            String offered = UnitLocator.addressingName(candidate);
                            assertContains(ambiguous.message(), offered, "the refusal offers " + offered);
                            UnitLocator.Result again = locator.locate(offered);
                            assertTrue(again instanceof UnitLocator.Resolved,
                                    "the offered name '" + offered + "' resolves: " + again);
                            assertEquals(candidate.dir(), again.found().orElseThrow().dir(), "to that candidate");
                        }
                        String own = UnitLocator.addressingName(ambiguous.candidates().stream()
                                .filter(c -> c.place() == Place.HOME).findFirst().orElseThrow());
                        assertEquals("./alpha", own, "the unit of its own is offered as ./alpha");
                        assertTrue(locator.locate("./beta") instanceof UnitLocator.NotFound,
                                "./<name> never reaches a member");
                        for (String verb : List.of("sync", "uninstall", "remove")) {
                            assertTrue(MonoRepos.apartRefusal(f.root, own, verb).isEmpty(),
                                    verb + " " + own + " is not refused");
                        }
                        // The command reads its home from SKILL_MANAGER_HOME: point it at this fixture's
                        // (the harness's close clears the override).
                        dev.skillmanager.agent.AgentHomes.setOverride(SkillStore.HOME_ENV, f.root.root());
                        assertEquals(f.root.root(), SkillStore.defaultStore().root(), "the command's home is the fixture's");
                        dev.skillmanager.commands.UninstallCommand uninstall = new dev.skillmanager.commands.UninstallCommand();
                        new picocli.CommandLine(uninstall).parseArgs(own);
                        Captured out = capture(uninstall);
                        assertEquals(0, out.rc, "uninstall " + own + ": " + out.stdout + out.stderr);
                        assertFalse(Files.exists(f.root.skillsDir().resolve("alpha")), "the unit of its own is gone");
                        assertEquals("acme/alpha", locator.require("alpha").name(), "and the member stands, now the only alpha");
                        assertTrue(Files.isDirectory(locator.require("acme/alpha").dir()), "with its directory");
                    }
                })

                .test("review of #510 R1: ./<name> never acts on a mono-repo of that name (uninstall, remove, sync)", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        // A unit directory placed by hand under the mono-repo's own name. No install
                        // reaches this state since MRC-25 (both directions are refused: they would
                        // share installed/<name>.json), so it has no record of its own.
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), REPO, DepSpec.empty());
                        dev.skillmanager.agent.AgentHomes.setOverride(SkillStore.HOME_ENV, f.root.root());
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        java.util.List<java.util.function.Supplier<Object>> commands = List.of(
                                dev.skillmanager.commands.UninstallCommand::new,
                                dev.skillmanager.commands.RemoveCommand::new,
                                () -> new dev.skillmanager.commands.SyncCommand(f.root));
                        for (java.util.function.Supplier<Object> make : commands) {
                            Object command = make.get();
                            new picocli.CommandLine(command).parseArgs("./" + REPO);
                            Captured out = capture((Callable<Integer>) command);
                            String verb = command.getClass().getSimpleName();
                            assertTrue(out.rc != 0, verb + " ./" + REPO + " is refused: " + out.stdout + out.stderr);
                            assertContains(out.stdout + out.stderr, "mono-repo", verb + " says why");
                            assertTrue(MonoRepos.isInstalled(f.root, REPO), verb + ": the mono-repo is still installed");
                            assertTrue(Files.isDirectory(checkout.resolve(".git")), verb + ": its checkout stands");
                            assertEquals(f.head, MonoRepoFixture.head(checkout), verb + ": unmoved");
                            assertTrue(Files.isDirectory(f.root.skillsDir().resolve(REPO)), verb + ": the home unit stands too");
                        }
                    }
                })

                .test("MRC-24-DF-08: in a home holding a hand-placed skills/<repo>, uninstall by the bare name reaches the one recorded unit, the mono-repo, and leaves the directory as it was", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), REPO, DepSpec.empty());
                        Path skillMd = f.root.skillsDir().resolve(REPO).resolve("SKILL.md");
                        String skillBefore = Files.readString(skillMd);
                        dev.skillmanager.agent.AgentHomes.setOverride(SkillStore.HOME_ENV, f.root.root());
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);

                        // Not `sync`: in this state it lists skills/<repo>, reads the mono-repo's
                        // record for it and writes a kind=repo row into units.lock.toml that the
                        // lock reader then refuses. The shared record corrupts the lock too, which
                        // is why both install orders are refused up front.
                        dev.skillmanager.commands.UninstallCommand uninstall = new dev.skillmanager.commands.UninstallCommand();
                        new picocli.CommandLine(uninstall).parseArgs(REPO);
                        Captured removed = capture(uninstall);
                        assertEquals(0, removed.rc, "uninstall " + REPO + ": " + removed.stdout + removed.stderr);
                        assertFalse(MonoRepos.isInstalled(f.root, REPO), "uninstall: the mono-repo is gone");
                        assertFalse(Files.exists(checkout), "with its checkout");
                        assertEquals(skillBefore, Files.readString(skillMd), "uninstall: the hand-placed directory is as it was");
                    }
                })

                .test("MRC-24-DF-08: a unit is never installed under an installed mono-repo's name (they would share installed/<name>.json)", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path record = f.root.installedDir().resolve(REPO + ".json");
                        String recordBefore = Files.readString(record);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        UnitFixtures.scaffoldSkill(f.tmp.resolve("standalone"), REPO, DepSpec.empty());
                        Path unitDir = f.tmp.resolve("standalone").resolve(REPO);
                        Captured out = capture(() -> new dev.skillmanager.effects.Executor(f.root, null)
                                .runStaged(dev.skillmanager.app.InstallUseCase.buildProgram(
                                        f.root, null, unitDir.toString(), null, true, false, false, true))
                                .result().commandExitCode());
                        assertTrue(out.rc != 0, "the install is refused: " + out.stdout + out.stderr);
                        assertContains(out.stdout + out.stderr, "mono-repo", "and says why");
                        assertEquals(recordBefore, Files.readString(record), "the mono-repo's record is as it was");
                        assertTrue(MonoRepos.isInstalled(f.root, REPO), "the mono-repo is still installed");
                        assertFalse(Files.exists(f.root.skillsDir().resolve(REPO)), "no unit directory was placed");
                        assertEquals(f.head, MonoRepoFixture.head(checkout), "its checkout unmoved");
                        assertEquals("acme/alpha", new UnitLocator(f.root).require("acme/alpha").name(), "its members stand");

                        // The floor under every installer: the record writer itself.
                        dev.skillmanager.source.UnitStore records = new dev.skillmanager.source.UnitStore(f.root);
                        try {
                            records.write(new dev.skillmanager.source.InstalledUnit(
                                    REPO, "0.1.0", dev.skillmanager.source.InstalledUnit.Kind.UNKNOWN,
                                    dev.skillmanager.source.InstalledUnit.InstallSource.UNKNOWN,
                                    null, null, null, dev.skillmanager.source.UnitStore.nowIso(), null,
                                    dev.skillmanager.model.UnitKind.SKILL));
                            throw new AssertionError("a skill record was written over the mono-repo's");
                        } catch (java.io.IOException refused) {
                            assertContains(refused.getMessage(), "mono-repo", "the writer says why");
                        }
                        assertEquals(recordBefore, Files.readString(record), "still as it was");
                    }
                })

                .test("review R2: an installed/<name>.json that cannot be read is not taken for absent (MRC-24-DF-08 fails closed)", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path record = f.root.installedDir().resolve(REPO + ".json");
                        // Cut short mid-write: the file is there, its JSON does not parse.
                        String whole = Files.readString(record);
                        Files.writeString(record, whole.substring(0, whole.length() / 2));
                        String recordBefore = Files.readString(record);
                        UnitFixtures.scaffoldSkill(f.tmp.resolve("standalone"), REPO, DepSpec.empty());
                        Path unitDir = f.tmp.resolve("standalone").resolve(REPO);
                        Captured out = capture(() -> new dev.skillmanager.effects.Executor(f.root, null)
                                .runStaged(dev.skillmanager.app.InstallUseCase.buildProgram(
                                        f.root, null, unitDir.toString(), null, true, false, false, true))
                                .result().commandExitCode());
                        assertTrue(out.rc != 0, "the install is refused: " + out.stdout + out.stderr);
                        assertContains(out.stdout + out.stderr, "cannot be read", "and says why");
                        assertEquals(recordBefore, Files.readString(record), "the record is as it was");
                        assertFalse(Files.exists(f.root.skillsDir().resolve(REPO)), "no unit directory was placed");
                        try {
                            new dev.skillmanager.source.UnitStore(f.root).write(new dev.skillmanager.source.InstalledUnit(
                                    REPO, "0.1.0", dev.skillmanager.source.InstalledUnit.Kind.UNKNOWN,
                                    dev.skillmanager.source.InstalledUnit.InstallSource.UNKNOWN,
                                    null, null, null, dev.skillmanager.source.UnitStore.nowIso(), null,
                                    dev.skillmanager.model.UnitKind.SKILL));
                            throw new AssertionError("a skill record was written over an unreadable one");
                        } catch (java.io.IOException refused) {
                            assertContains(refused.getMessage(), "cannot be read", "the writer says why");
                        }
                        assertEquals(recordBefore, Files.readString(record), "still as it was");
                    }
                })

                .test("MRC-24-DF-08: a mono-repo is never installed under an installed unit's name", () -> {
                    try (Fixture f = Fixture.create()) {
                        UnitFixtures.scaffoldSkill(f.tmp.resolve("standalone"), REPO, DepSpec.empty());
                        Captured installed = capture(() -> new dev.skillmanager.effects.Executor(f.root, null)
                                .runStaged(dev.skillmanager.app.InstallUseCase.buildProgram(f.root, null,
                                        f.tmp.resolve("standalone").resolve(REPO).toString(), null,
                                        true, false, false, true)).result().commandExitCode());
                        assertEquals(0, installed.rc, "the unit installs: " + installed.stdout + installed.stderr);
                        Path record = f.root.installedDir().resolve(REPO + ".json");
                        String recordBefore = Files.readString(record);
                        MonoRepoInstaller.Outcome outcome = f.install(f.root, "git+file://" + f.bare);
                        assertTrue(outcome.exitCode() != 0, "the mono-repo install is refused");
                        assertEquals(recordBefore, Files.readString(record), "the unit's record is as it was");
                        assertFalse(MonoRepos.isInstalled(f.root, REPO), "no mono-repo recorded");
                        assertTrue(Files.isDirectory(f.root.skillsDir().resolve(REPO)), "the unit stands");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(f.root, REPO)), "no checkout placed");
                    }
                })

                .test("a member does not sync, upgrade, uninstall or remove apart from its repository", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        for (String verb : List.of("sync", "upgrade", "uninstall", "remove")) {
                            String qualified = MonoRepos.apartRefusal(f.root, "acme/alpha", verb).orElseThrow();
                            assertContains(qualified, "mono-repo 'acme'", verb + " names the repository");
                            assertContains(qualified, "cannot " + verb + " apart from it", verb + " says why");
                            assertTrue(MonoRepos.apartRefusal(f.root, "alpha", verb).isPresent(),
                                    verb + " is refused by bare name too");
                            assertTrue(MonoRepos.apartRefusal(f.root, "acme/beta:inner", verb).isPresent(),
                                    verb + " is refused for a member plugin's skill");
                            // MRC-12: the repository itself is the unit sync, uninstall
                            // and remove act on. Only `upgrade` has no repository form.
                            if ("upgrade".equals(verb)) {
                                assertContains(MonoRepos.apartRefusal(f.root, "acme", verb).orElseThrow(),
                                        "sync acme --git-latest", "upgrade on the repository names the sync that moves it");
                            } else {
                                assertTrue(MonoRepos.apartRefusal(f.root, "acme", verb).isEmpty(),
                                        verb + " on the repository is not refused");
                            }
                        }
                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "solo", DepSpec.empty());
                        assertTrue(MonoRepos.apartRefusal(f.root, "solo", "sync").isEmpty(), "a unit of its own is not refused");
                        assertTrue(MonoRepos.apartRefusal(f.root, "absent", "sync").isEmpty(), "nor is an unknown name");

                        dev.skillmanager.commands.SyncCommand sync = new dev.skillmanager.commands.SyncCommand(f.root);
                        new picocli.CommandLine(sync).parseArgs("acme/alpha");
                        Captured out = capture(sync);
                        assertTrue(out.rc != 0, "sync <repo>/<unit> exits non-zero");
                        assertEquals(f.head, MonoRepoFixture.head(MonoRepos.homeCheckout(f.root, REPO)), "and moves nothing");
                    }
                })

                .test("installing is refused when nothing can be placed: installed twice, not git, name taken, no manifest", () -> {
                    try (Fixture f = Fixture.create()) {
                        assertFalse(MonoRepoInstaller.names(f.root, "file:" + f.tmp.resolve("absent"), null), "no such directory");
                        Path plain = Files.createDirectories(f.tmp.resolve("plain"));
                        MonoRepoFixture.skill(plain, "plain");
                        assertFalse(MonoRepoInstaller.names(f.root, "file:" + plain, null), "a skill is not a mono-repo");
                        assertTrue(MonoRepoInstaller.names(f.root, "file:" + f.work, null), "a local mono-repo is one");
                        assertTrue(MonoRepoInstaller.names(f.root, "git+file://" + f.bare, null), "a git mono-repo is one");
                        assertFalse(MonoRepoInstaller.names(f.root, "git+file://" + f.bare + "#:skills/alpha", null),
                                "a coordinate naming a subdirectory names one unit");

                        Path notGit = MonoRepoFixture.write(f.tmp.resolve("not-git"), "loose");
                        assertEquals(MonoRepoInstaller.NOT_INSTALLED_EXIT_CODE, f.install(f.root, "file:" + notGit).exitCode(),
                                "a directory that is not a git repository");
                        assertFalse(MonoRepos.isInstalled(f.root, "loose"), "and nothing is recorded");

                        UnitFixtures.scaffoldSkill(f.root.skillsDir(), "taken", DepSpec.empty());
                        Path taken = MonoRepoFixture.commit(MonoRepoFixture.write(f.tmp.resolve("taken"), "taken"));
                        assertEquals(MonoRepoInstaller.NOT_INSTALLED_EXIT_CODE, f.install(f.root, "file:" + taken).exitCode(),
                                "a repository named like an installed unit");

                        assertEquals(0, f.install(f.root, "git+file://" + f.bare).exitCode(), "first install");
                        assertEquals(MonoRepoInstaller.NOT_INSTALLED_EXIT_CODE,
                                f.install(f.root, "git+file://" + f.bare).exitCode(), "already installed");
                        assertEquals(1, gitDirsUnder(f.root.root()), "still one checkout");
                    }
                })

                .test("installing a mono-repo adds no hook to any agent", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        for (Path agent : List.of(f.harness.claudeHome(), f.harness.codexHome(), f.harness.geminiHome())) {
                            try (Stream<Path> s = Files.walk(agent)) {
                                for (Path p : s.filter(Files::isRegularFile).toList()) {
                                    String text = Files.readString(p);
                                    assertFalse(text.contains("\"hooks\"") || text.contains("[hooks"),
                                            "a hook was written into " + p);
                                }
                            }
                        }
                        assertFalse(Files.exists(MonoRepos.homeCheckout(f.root, REPO).resolve(".claude")),
                                "nothing agent-facing is written into the checkout");
                        assertEquals("", MonoRepoFixture.git(MonoRepos.homeCheckout(f.root, REPO), "status", "--porcelain"),
                                "the checkout is as cloned");
                    }
                })

                // ------------------------------------------------ the two layouts

                .test("case 2, shared (the default): a child home holds a DETACHED git worktree of the primary clone", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.child(f.root, "project-a");
                        List<ProvisionHomeCheckout.Outcome> done = ProvisionHomeCheckout.provisionAll(f.root, child);
                        assertEquals(1, done.size(), "one mono-repo provisioned");
                        assertEquals(Mode.SHARED, done.get(0).mode(), "shared is the default for repos");
                        assertContains(done.get(0).decision(), "monorepo", "and the mono-repo layer is what says so");
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(child, REPO), "the child holds a worktree");

                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        assertTrue(Files.isRegularFile(worktree.resolve(".git"), LinkOption.NOFOLLOW_LINKS),
                                "a linked worktree: .git is a file");
                        assertTrue(GitOps.isLinkedWorktree(worktree), "git agrees");
                        assertEquals(f.head, MonoRepoFixture.head(worktree), "at the commit its parent is at");
                        assertEquals("HEAD", MonoRepoFixture.git(worktree, "rev-parse", "--abbrev-ref", "HEAD").strip(),
                                "detached, so it takes no branch from the primary");
                        assertContains(MonoRepoFixture.git(primary, "worktree", "list"), worktree.toString(),
                                "the primary clone knows the worktree");
                        assertEquals(Holding.PRIMARY, MonoRepos.holding(f.root, REPO), "the root still holds the one primary");

                        // Members are loaded from the child's own worktree.
                        assertEquals(worktree.resolve("skills/alpha"), child.unitDir("acme/alpha", UnitKind.SKILL),
                                "the child's member directory is in its worktree");
                        assertEquals(List.of("acme/alpha", "acme/beta"),
                                MonoRepos.memberRecords(child, REPO).stream().map(InstalledUnit::name).toList(),
                                "one record per member in the child");

                        // A worktree home below a worktree home: still a worktree of the ONE primary.
                        SkillStore ticket = f.child(child, "ticket-1");
                        ProvisionHomeCheckout.provision(child, ticket, REPO, null);
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(ticket, REPO), "a ticket home below it: a worktree");
                        assertContains(MonoRepoFixture.git(primary, "worktree", "list"),
                                MonoRepos.homeCheckout(ticket, REPO).toString(), "of the same primary clone");
                    }
                })

                .test("case 2, link / private / none", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);

                        SkillStore linked = f.child(f.root, "linked");
                        ProvisionHomeCheckout.Outcome link = ProvisionHomeCheckout.provision(f.root, linked, REPO, Mode.LINK);
                        assertEquals(Holding.LINK, link.holding(), "link: no checkout of its own");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(linked, REPO)), "nothing under repos/");
                        assertEquals(primary, MonoRepos.checkout(linked, REPO).orElseThrow(), "it reads its parent's");
                        assertEquals(primary.resolve("skills/alpha"), linked.unitDir("acme/alpha", UnitKind.SKILL),
                                "members load from the parent's checkout");
                        assertEquals("link", MonoRepos.record(linked, REPO).orElseThrow().checkout(), "recorded as a link");

                        SkillStore own = f.child(f.root, "own");
                        ProvisionHomeCheckout.Outcome priv = ProvisionHomeCheckout.provision(f.root, own, REPO, Mode.PRIVATE);
                        assertEquals(Holding.CLONE, priv.holding(), "private: a full clone");
                        Path clone = MonoRepos.homeCheckout(own, REPO);
                        assertTrue(Files.isDirectory(clone.resolve(".git")), "with its own object store");
                        assertEquals(f.head, MonoRepoFixture.head(clone), "at the parent's commit");
                        assertEquals("file://" + f.bare, GitOps.originUrl(clone), "its origin is the repository's, not the parent's checkout");

                        SkillStore without = f.child(f.root, "without");
                        ProvisionHomeCheckout.Outcome none = ProvisionHomeCheckout.provision(f.root, without, REPO, Mode.NONE);
                        assertEquals(Holding.NONE, none.holding(), "none: nothing");
                        assertFalse(MonoRepos.isInstalled(without, REPO), "and no record");
                        assertEquals(List.of(), MonoRepos.memberRecords(without, REPO), "nor any member record");
                    }
                })

                .test("a home below a private clone may link or clone; shared is carried out as private and says so", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore own = f.child(f.root, "own");
                        ProvisionHomeCheckout.provision(f.root, own, REPO, Mode.PRIVATE);

                        SkillStore below = f.child(own, "below");
                        ProvisionHomeCheckout.Outcome done = ProvisionHomeCheckout.provision(own, below, REPO, Mode.SHARED);
                        assertEquals(Mode.PRIVATE, done.mode(), "not a git worktree");
                        assertEquals(Holding.CLONE, done.holding(), "a clone");
                        assertFalse(GitOps.isLinkedWorktree(MonoRepos.homeCheckout(below, REPO)), "no worktree was added");
                        assertContains(String.join(" ", done.notes()), "private clone", "and the outcome says why");

                        SkillStore reads = f.child(own, "reads");
                        assertEquals(Holding.LINK, ProvisionHomeCheckout.provision(own, reads, REPO, Mode.LINK).holding(),
                                "link below a private clone is allowed");
                        assertEquals(MonoRepos.homeCheckout(own, REPO), MonoRepos.checkout(reads, REPO).orElseThrow(),
                                "and reads the private clone");
                    }
                })

                .test("a child-home install takes a worktree of its ancestor's primary, and never writes the root home", () -> {
                    try (Fixture f = Fixture.create()) {
                        SkillStore child = f.child(f.root, "project-a");
                        assertEquals(MonoRepoInstaller.NOT_INSTALLED_EXIT_CODE,
                                f.install(child, "git+file://" + f.bare).exitCode(),
                                "the root does not hold it: refused, naming the root");
                        assertFalse(MonoRepos.isInstalled(f.root, REPO), "the root home was not written");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(child, REPO)), "and the child holds no second primary");

                        f.install(f.root, "git+file://" + f.bare);
                        MonoRepoInstaller.Outcome done = f.install(child, "git+file://" + f.bare);
                        assertEquals(0, done.exitCode(), "the root holds it now");
                        assertEquals(Holding.WORKTREE, done.holding(), "the child takes a git worktree");
                    }
                })

                .test("case 1, the project IS the mono-repo: no home holds a copy", () -> {
                    try (Fixture f = Fixture.create()) {
                        // The project home sits inside the repository's working tree.
                        SkillStore project = MonoRepoFixture.home(f.work.resolve(".skill-manager"));
                        MonoRepoInstaller.Outcome done = f.install(project, "file:" + f.work);
                        assertEquals(0, done.exitCode(), "installed");
                        assertEquals(Holding.PROJECT, done.holding(), "the project checkout is the checkout");
                        assertEquals(f.work, done.checkout(), "the directory that holds the home");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(project, REPO)), "no copy under repos/");
                        assertEquals("project", MonoRepos.record(project, REPO).orElseThrow().checkout(), "recorded as the project");
                        assertEquals(f.work.resolve("skills/alpha"), project.unitDir("acme/alpha", UnitKind.SKILL),
                                "members load from the project's own tree");

                        // A ticket worktree of the project, with its own home: its
                        // checkout is the ticket worktree itself.
                        Path ticket = f.tmp.resolve("ticket-7");
                        MonoRepoFixture.git(f.work, "worktree", "add", "-q", "--detach", ticket.toString());
                        SkillStore ticketHome = MonoRepoFixture.home(ticket.resolve(".skill-manager"));
                        HomeProvenance.recordDescent(project.root(), ticketHome.root());
                        ProvisionHomeCheckout.Outcome provisioned =
                                ProvisionHomeCheckout.provision(project, ticketHome, REPO, null);
                        assertEquals(Holding.PROJECT, provisioned.holding(), "still the project checkout");
                        assertEquals(ticket, provisioned.checkout(), "the ticket worktree");
                        assertFalse(Files.exists(MonoRepos.homeCheckout(ticketHome, REPO)), "the ticket home holds no copy");
                        assertEquals(ticket.resolve("plugins/beta"), ticketHome.unitDir("acme/beta", UnitKind.PLUGIN),
                                "its members load from the ticket worktree");
                    }
                })

                // ------------------------------------------------------ home clone

                .test("home clone: the copy holds a detached git worktree, not a copy of the checkout", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.tmp.resolve("cloned").resolve(".skill-manager");
                        HomeCloner.Report report = HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults());
                        SkillStore child = new SkillStore(dest);
                        assertEquals(Holding.WORKTREE, MonoRepos.holding(child, REPO), "a worktree");
                        Path worktree = MonoRepos.homeCheckout(child, REPO);
                        assertTrue(Files.isRegularFile(worktree.resolve(".git"), LinkOption.NOFOLLOW_LINKS),
                                ".git is a file: the checkout was not copied");
                        assertEquals(f.head, MonoRepoFixture.head(worktree), "at the parent's commit");
                        assertEquals(List.of("acme/alpha", "acme/beta"),
                                MonoRepos.memberRecords(child, REPO).stream().map(InstalledUnit::name).toList(),
                                "member records in the copy");
                        assertEquals(MonoRepos.record(f.root, REPO).orElseThrow().installedAt(),
                                MonoRepos.record(child, REPO).orElseThrow().installedAt(),
                                "when it was installed travels with the home");
                        HomeCloner.ClassShape shape = report.shapeOf(CacheClass.REPOS);
                        assertEquals(CacheShape.CloneShape.PROVISIONED, shape.shape(), "repos is provisioned, not carried");
                        assertContains(shape.note(), "acme: worktree (shared)", "and the report says what each repository got");
                        assertEquals(List.of(), report.leaks(), "the clone's own verification finds no leak");
                        HomeCloner.Verification later = HomeCloner.verify(dest, false);
                        assertEquals(List.of(), later.leaks(), "nor does home verify, afterwards");
                        assertContains(String.join("\n", later.declaredLinks()), "repos/acme/.git",
                                "the worktree file is listed with the declared links, not hidden");
                        assertTrue(MonoRepos.writeRefusal(child, REPO, "sync").isEmpty(), "a worktree is this home's to write");
                    }
                })

                .test("home clone: --cache repos=link, private and none; profile cheap links", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);

                        Path linkDest = f.tmp.resolve("c-link").resolve(".skill-manager");
                        HomeCloner.Report linked = HomeCloner.cloneHome(f.root.root(), linkDest,
                                HomeCloner.Options.defaults().creation(choice(null, Map.of(CacheClass.REPOS, Mode.LINK))));
                        SkillStore linkHome = new SkillStore(linkDest);
                        assertEquals(Holding.LINK, MonoRepos.holding(linkHome, REPO), "link");
                        assertFalse(Files.exists(linkDest.resolve("repos"), LinkOption.NOFOLLOW_LINKS),
                                "no repos/ at all: a link is a record, never a symbolic link a write could follow");
                        assertEquals(primary, MonoRepos.checkout(linkHome, REPO).orElseThrow(), "it reads the parent's checkout");
                        assertEquals(CacheShape.CloneShape.LINKED, linked.shapeOf(CacheClass.REPOS).shape(), "reported as linked");
                        assertEquals(List.of(), linked.leaks(), "and the record is not a leak");
                        String refusal = MonoRepos.writeRefusal(linkHome, REPO, "sync").orElseThrow();
                        assertContains(refusal, "does not write through a link", "a linked checkout is not written");
                        assertContains(refusal, "cache set repos", "and the refusal names the way out");

                        Path cheapDest = f.tmp.resolve("c-cheap").resolve(".skill-manager");
                        HomeCloner.cloneHome(f.root.root(), cheapDest,
                                HomeCloner.Options.defaults().creation(choice("cheap", Map.of())));
                        assertEquals(Holding.LINK, MonoRepos.holding(new SkillStore(cheapDest), REPO),
                                "profile cheap says repos = link, and the creation layer wins over the mono-repo's");

                        Path ownDest = f.tmp.resolve("c-own").resolve(".skill-manager");
                        HomeCloner.Report own = HomeCloner.cloneHome(f.root.root(), ownDest,
                                HomeCloner.Options.defaults().creation(choice(null, Map.of(CacheClass.REPOS, Mode.PRIVATE))));
                        assertEquals(Holding.CLONE, MonoRepos.holding(new SkillStore(ownDest), REPO), "private: a full clone");
                        assertTrue(Files.isDirectory(ownDest.resolve("repos/acme/.git"), LinkOption.NOFOLLOW_LINKS),
                                "with its own object store");
                        assertEquals(List.of(), own.leaks(), "a clone of its own leaks nothing");

                        Path noneDest = f.tmp.resolve("c-none").resolve(".skill-manager");
                        HomeCloner.cloneHome(f.root.root(), noneDest,
                                HomeCloner.Options.defaults().creation(choice(null, Map.of(CacheClass.REPOS, Mode.NONE))));
                        SkillStore none = new SkillStore(noneDest);
                        assertFalse(MonoRepos.isInstalled(none, REPO), "none: no record was carried");
                        assertEquals(List.of(), MonoRepos.memberRecords(none, REPO), "nor any member record");
                        assertFalse(Files.exists(noneDest.resolve("repos"), LinkOption.NOFOLLOW_LINKS), "and no checkout");
                        assertEquals(List.of(), none.listInstalledUnits().units().stream().map(AgentUnit::name).toList(),
                                "so the copy lists no member");

                        Path portableDest = f.tmp.resolve("c-portable").resolve(".skill-manager");
                        HomeCloner.cloneHome(f.root.root(), portableDest, HomeCloner.Options.defaults().portable(true));
                        assertEquals(Holding.CLONE, MonoRepos.holding(new SkillStore(portableDest), REPO),
                                "--portable: a full clone, since a worktree reaches back into the source");
                    }
                })

                .test("home clone, case 1: a ticket worktree's home reads the ticket worktree; elsewhere nothing is carried", () -> {
                    try (Fixture f = Fixture.create()) {
                        SkillStore project = MonoRepoFixture.home(f.work.resolve(".skill-manager"));
                        f.install(project, "file:" + f.work);
                        Path ticket = f.tmp.resolve("ticket-9");
                        MonoRepoFixture.git(f.work, "worktree", "add", "-q", "--detach", ticket.toString());
                        Path ticketHome = ticket.resolve(".skill-manager");
                        HomeCloner.cloneHome(project.root(), ticketHome, HomeCloner.Options.defaults());
                        SkillStore cloned = new SkillStore(ticketHome);
                        assertEquals(Holding.PROJECT, MonoRepos.holding(cloned, REPO), "the project checkout");
                        assertEquals(ticket, MonoRepos.checkout(cloned, REPO).orElseThrow(), "which is the ticket worktree");
                        assertFalse(Files.exists(ticketHome.resolve("repos"), LinkOption.NOFOLLOW_LINKS), "no copy");

                        Path elsewhere = f.tmp.resolve("elsewhere").resolve(".skill-manager");
                        HomeCloner.Report report = HomeCloner.cloneHome(project.root(), elsewhere, HomeCloner.Options.defaults());
                        assertFalse(MonoRepos.isInstalled(new SkillStore(elsewhere), REPO),
                                "a copy outside any checkout of the repository carries no record of it");
                        assertContains(report.shapeOf(CacheClass.REPOS).note(), "not carried", "and the report says so");
                    }
                })

                // ------------------------------------------------------ repo show

                .test("repo show --json: checkout, commit, source roots, members and the effective cache description", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        RepoCommand.ShowCmd show = new RepoCommand.ShowCmd(f.root, REPO);
                        new picocli.CommandLine(show).parseArgs(REPO, "--json");
                        Captured out = capture(show);
                        assertEquals(0, out.rc, "repo show --json");
                        JsonNode doc = JSON.readTree(out.stdout);
                        assertEquals(RepoCommand.SCHEMA, doc.get("schema").asInt(), "a versioned shape");
                        assertEquals("acme", doc.get("name").asText(), "name");
                        assertEquals("1.2.3", doc.get("version").asText(), "version");
                        assertEquals("primary", doc.get("holding").asText(), "what this home holds");
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        assertEquals(checkout.toString(), doc.get("checkout").get("path").asText(), "checkout path");
                        assertEquals(f.head, doc.get("checkout").get("commit").asText(), "commit");
                        assertTrue(doc.get("checkout").get("writable").asBoolean(), "a primary is writable");
                        JsonNode source = doc.get("source_roots").get(0);
                        assertEquals("cli", source.get("path").asText(), "source root path");
                        assertEquals("python", source.get("language").asText(), "source root language");
                        assertEquals(checkout.resolve("cli").toString(), source.get("absolute_path").asText(), "where it is");
                        assertTrue(source.get("present").asBoolean(), "and that it is there");

                        JsonNode members = doc.get("members");
                        assertEquals(2, members.size(), "two members: the unlisted directory is not one");
                        JsonNode beta = byName(members, "acme/beta");
                        assertEquals("plugin", beta.get("kind").asText(), "member kind");
                        assertEquals("plugins/beta", beta.get("path").asText(), "member path");
                        assertEquals("beta", beta.get("unit").asText(), "the bare unit name");
                        assertEquals("acme/beta:inner", beta.get("skills").get(0).get("name").asText(), "a contained skill");
                        for (JsonNode member : members) {
                            assertFalse(member.get("name").asText().contains("gamma"), "gamma is not a member");
                            assertTrue(member.get("listed").asBoolean() && member.get("recorded").asBoolean(),
                                    "listed by the manifest and recorded in the home");
                        }
                        JsonNode repos = null;
                        for (JsonNode row : doc.get("cache").get("classes")) {
                            if ("repos".equals(row.get("class").asText())) repos = row;
                        }
                        assertEquals("shared", repos.get("mode").asText(), "repos resolves to shared");
                        assertEquals("monorepo", repos.get("layer").asText(), "decided by the mono-repo layer");
                        assertTrue(doc.get("tables").toString().contains("\"build\""),
                                "tables this ticket does not read are named, so their owners can find them");
                        assertEquals(0, doc.get("problems").size(), "no problems");
                    }
                })

                .test("repo show: a worktree home reports its own checkout; an unknown name exits 2", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.child(f.root, "project-a");
                        ProvisionHomeCheckout.provisionAll(f.root, child);
                        Map<String, Object> doc = RepoCommand.describe(child, REPO);
                        assertEquals("worktree", doc.get("holding"), "holding");
                        @SuppressWarnings("unchecked")
                        Map<String, Object> checkout = (Map<String, Object>) doc.get("checkout");
                        assertEquals(MonoRepos.homeCheckout(child, REPO).toString(), checkout.get("path"), "its own worktree");
                        assertEquals(Boolean.TRUE, checkout.get("detached"), "detached");

                        RepoCommand.ShowCmd unknown = new RepoCommand.ShowCmd(f.root, "nope");
                        new picocli.CommandLine(unknown).parseArgs("nope");
                        Captured out = capture(unknown);
                        assertEquals(RepoCommand.UNKNOWN_NAME_EXIT_CODE, out.rc, "unknown name");
                        assertContains(out.stderr, "nope", "names what was asked for");
                    }
                })

                .test("MRC-17: a member install that fails and is rolled back leaves no record, no checkout and no git worktree", () -> {
                    // pr-487 #3. Only the policy gate used to be taken back.
                    try (Fixture f = Fixture.create()) {
                        Path lock = dev.skillmanager.lock.UnitsLockReader.defaultPath(f.root);
                        Path jam = lock.resolveSibling(lock.getFileName().toString() + ".tmp");
                        Files.createDirectories(jam.resolve("taken"));
                        MonoRepoInstaller.Outcome failed = f.install(f.root, "git+file://" + f.bare);
                        assertTrue(failed.exitCode() != 0, "the install failed");
                        assertFalse(dev.skillmanager.store.MonoRepos.isInstalled(f.root, REPO), "no repository record is left");
                        assertEquals(List.of(), dev.skillmanager.store.MonoRepos.memberRecords(f.root, REPO), "and no member's");
                        assertFalse(Files.exists(dev.skillmanager.store.MonoRepos.homeCheckout(f.root, REPO)),
                                "the clone this install placed is gone");

                        dev.skillmanager.shared.util.Fs.deleteRecursive(jam);
                        assertEquals(0, f.install(f.root, "git+file://" + f.bare).exitCode(), "it installs once the cause is gone");
                        Path primary = dev.skillmanager.store.MonoRepos.homeCheckout(f.root, REPO);

                        // A child home: the git worktree this install provisioned goes too.
                        SkillStore child = f.child(f.root, "ticket-rb");
                        Path childLock = dev.skillmanager.lock.UnitsLockReader.defaultPath(child);
                        Files.createDirectories(childLock.resolveSibling(childLock.getFileName().toString() + ".tmp")
                                .resolve("taken"));
                        Path worktree = dev.skillmanager.store.MonoRepos.homeCheckout(child, REPO);
                        MonoRepoInstaller.Outcome childFailed = f.install(child, "git+file://" + f.bare);
                        assertTrue(childFailed.exitCode() != 0, "the child's install failed");
                        assertFalse(dev.skillmanager.store.MonoRepos.isInstalled(child, REPO), "the child records nothing");
                        assertFalse(Files.exists(worktree), "its worktree directory is gone");
                        assertFalse(MonoRepoFixture.git(primary, "worktree", "list").contains(worktree.toString()),
                                "and is not left registered in the primary clone");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "the primary clone is untouched");
                        assertEquals(2, dev.skillmanager.store.MonoRepos.memberRecords(f.root, REPO).size(),
                                "with the root's records");
                    }
                })

                .test("MRC-17: the primary clone is not removed while a home that is in no registry links to it", () -> {
                    // pr-489 #5. The removal check walked the child-home registry only.
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path primary = MonoRepos.homeCheckout(f.root, REPO);
                        SkillStore linker = f.child(f.root, "linker");
                        assertEquals(Holding.LINK, ProvisionHomeCheckout.provision(f.root, linker, REPO, Mode.LINK).holding(),
                                "the home links");
                        assertTrue(new dev.skillmanager.bindings.ChildHomeRegistry(f.root).list().isEmpty(),
                                "and the root's child-home registry does not know it");

                        dev.skillmanager.effects.MonoRepoRemover.Outcome refused = mrc17Quiet(() ->
                                dev.skillmanager.effects.MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(dev.skillmanager.effects.MonoRepoRemover.REFUSED_EXIT_CODE, refused.exitCode(),
                                "the primary is not removed: " + refused.detail());
                        assertContains(refused.detail(), "link to it", "because a home links to it");
                        assertContains(refused.detail(), linker.root().toString(), "which is named");
                        assertTrue(Files.isDirectory(primary.resolve(".git")), "the clone is there");
                        assertTrue(Files.isRegularFile(MonoRepos.checkout(linker, REPO).orElseThrow().resolve("cli/main.py")),
                                "and the linking home still reads it");

                        mrc17Quiet(() -> dev.skillmanager.store.MonoRepoCustody.release(linker, REPO));
                        dev.skillmanager.effects.MonoRepoRemover.Outcome gone = mrc17Quiet(() ->
                                dev.skillmanager.effects.MonoRepoRemover.remove(f.root, null, REPO, false));
                        assertEquals(0, gone.exitCode(), "once the link is released the primary goes: " + gone.detail());
                    }
                })

                .test("MRC-17: a member plugin that does not hold its flat name is not registered with a harness under it", () -> {
                    // pr-487 #2. zeta/beta mapped to 'beta' and re-registered acme/beta's entry.
                    try (Fixture f = Fixture.create()) {
                        Path zeta = MonoRepoFixture.commit(MonoRepoFixture.write(f.tmp.resolve("work-zeta"), "zeta"));
                        Path zetaBare = MonoRepoFixture.bare(zeta, f.tmp.resolve("zeta.git"));
                        assertEquals(0, f.install(f.root, "git+file://" + f.bare).exitCode(), "acme installs");
                        assertEquals(0, f.install(f.root, "git+file://" + zetaBare).exitCode(), "zeta installs");
                        UnitLocator locator = new UnitLocator(f.root);
                        assertTrue(locator.holdsFlatName("acme/beta", UnitKind.PLUGIN), "acme/beta goes by 'beta'");
                        assertFalse(locator.holdsFlatName("zeta/beta", UnitKind.PLUGIN), "zeta/beta is not projected");

                        List<String> calls = new ArrayList<>();
                        dev.skillmanager.project.HarnessPluginCli.Result ok =
                                new dev.skillmanager.project.HarnessPluginCli.Result(0, "", "");
                        dev.skillmanager.project.HarnessPluginCli.overrideDriversForTesting(List.of(
                                new dev.skillmanager.project.HarnessPluginCli.Driver() {
                                    @Override public String agentId() { return "claude"; }
                                    @Override public String binary() { return "claude"; }
                                    @Override public String installHint() { return "n/a"; }
                                    @Override public boolean available() { return true; }
                                    @Override public dev.skillmanager.project.HarnessPluginCli.Result ensureMarketplaceAdded(Path root, String name) { return ok; }
                                    @Override public dev.skillmanager.project.HarnessPluginCli.Result refreshMarketplace(Path root, String name) { return ok; }
                                    @Override public dev.skillmanager.project.HarnessPluginCli.Result reinstallPlugin(String p, String m) { calls.add("reinstall " + p); return ok; }
                                    @Override public dev.skillmanager.project.HarnessPluginCli.Result uninstallPlugin(String p, String m) { calls.add("uninstall " + p); return ok; }
                                }));
                        try {
                            mrc17Refresh(f.root, dev.skillmanager.effects.SkillEffect.RefreshHarnessPlugins.reinstallAll(List.of("zeta/beta")));
                            assertEquals(List.of(), calls, "installing zeta/beta registers nothing as 'beta'");
                            mrc17Refresh(f.root, dev.skillmanager.effects.SkillEffect.RefreshHarnessPlugins.reinstallAll(
                                    List.of("acme/beta", "zeta/beta")));
                            assertEquals(List.of("reinstall beta"), calls, "the holder is registered, once");
                            calls.clear();
                            mrc17Refresh(f.root, dev.skillmanager.effects.SkillEffect.RefreshHarnessPlugins.removing("zeta/beta"));
                            assertEquals(List.of(), calls, "and removing zeta/beta does not uninstall the holder's entry");
                        } finally {
                            dev.skillmanager.project.HarnessPluginCli.clearDriverOverrideForTesting();
                        }
                    }
                })

                .test("repo list --json: one row per mono-repo", () -> {
                    try (Fixture f = Fixture.create()) {
                        RepoCommand.ListCmd empty = new RepoCommand.ListCmd(f.root);
                        new picocli.CommandLine(empty).parseArgs("--json");
                        assertEquals(0, JSON.readTree(capture(empty).stdout).get("repos").size(), "none installed");
                        f.install(f.root, "git+file://" + f.bare);
                        RepoCommand.ListCmd list = new RepoCommand.ListCmd(f.root);
                        new picocli.CommandLine(list).parseArgs("--json");
                        JsonNode doc = JSON.readTree(capture(list).stdout);
                        assertEquals(RepoCommand.SCHEMA, doc.get("schema").asInt(), "versioned");
                        JsonNode row = doc.get("repos").get(0);
                        assertEquals("acme", row.get("name").asText(), "name");
                        assertEquals("primary", row.get("holding").asText(), "holding");
                        assertEquals(2, row.get("members").asInt(), "member count");
                    }
                })

                .runAll();
    }

    // ------------------------------------------------------------- fixture

    private static <T> T mrc17Quiet(Callable<T> body) throws Exception {
        PrintStream out = System.out;
        PrintStream err = System.err;
        try {
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            return body.call();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    private static void mrc17Refresh(SkillStore store, dev.skillmanager.effects.SkillEffect effect) throws Exception {
        mrc17Quiet(() -> new dev.skillmanager.effects.LiveInterpreter(store, null).run(
                new dev.skillmanager.effects.Program<>("mrc17-refresh", List.of(effect), receipts -> receipts)));
    }

    private static final class Fixture implements AutoCloseable {
        final Path tmp;
        final Path work;
        final Path bare;
        final String head;
        final TestHarness harness;
        final SkillStore root;

        private Fixture(Path tmp, Path work, Path bare, String head, TestHarness harness) {
            this.tmp = tmp;
            this.work = work;
            this.bare = bare;
            this.head = head;
            this.harness = harness;
            this.root = harness.store();
        }

        static Fixture create() throws IOException {
            Path tmp = Files.createTempDirectory("mono-install-").toRealPath();
            Path work = MonoRepoFixture.commit(MonoRepoFixture.write(tmp.resolve("work"), REPO));
            Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
            // The root home: no parent. TestHarness sandboxes the agent homes.
            TestHarness harness = TestHarness.createIn(tmp.resolve("root-home"));
            return new Fixture(tmp, work, bare, MonoRepoFixture.head(work), harness);
        }

        /** A home cloned from {@code parent}, as a project or ticket home is. */
        SkillStore child(SkillStore parent, String name) throws IOException {
            SkillStore child = MonoRepoFixture.home(tmp.resolve(name).resolve(".skill-manager"));
            HomeProvenance.recordDescent(parent.root(), child.root());
            return child;
        }

        MonoRepoInstaller.Outcome install(SkillStore store, String source) {
            PrintStream out = System.out;
            PrintStream err = System.err;
            try {
                // The installer narrates; a suite's output is its cases.
                System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
                System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
                return MonoRepoInstaller.install(store, null, source, null,
                        new MonoRepoInstaller.Options(true, false, false, false, false, false));
            } finally {
                System.setOut(out);
                System.setErr(err);
            }
        }

        @Override public void close() { harness.close(); }
    }

    private static CacheDescription choice(String use, Map<CacheClass, Mode> classes) {
        return new CacheDescription(use, classes, Map.of(), List.of(), "test");
    }

    private record Captured(int rc, String stdout, String stderr) {}

    private static Captured capture(Callable<Integer> command) throws Exception {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int rc = command.call();
            System.out.flush();
            System.err.flush();
            return new Captured(rc, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }

    private static JsonNode byName(JsonNode rows, String name) {
        for (JsonNode row : rows) if (name.equals(row.get("name").asText())) return row;
        throw new AssertionError("no row named " + name + " in " + rows);
    }

    private static List<String> children(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    /** How many git repositories or worktrees sit under {@code dir}. */
    private static int gitDirsUnder(Path dir) throws IOException {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir)) {
            s.filter(p -> p.getFileName() != null && p.getFileName().toString().equals(".git")).forEach(found::add);
        }
        return found.size();
    }

    private interface Throwing { void run() throws Exception; }

    private static String failure(Throwing body) {
        try {
            body.run();
        } catch (Exception expected) {
            return String.valueOf(expected.getMessage());
        }
        throw new AssertionError("expected a refusal, and nothing was refused");
    }
}
