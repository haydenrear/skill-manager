package dev.skillmanager.cli.installer;

import com.sun.net.httpserver.HttpServer;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.lock.CliPin;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.plan.InstallPlan;
import dev.skillmanager.plan.PlanAction;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertNotNull;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * #404: a unit bumping ITS OWN declared CLI pin changes the installed binary on
 * the next install, or the install refuses — it never silently keeps the old
 * one.
 *
 * <p>Baseline these cases reddened before the fix: the second
 * {@code installOne} returned {@code ALREADY_PRESENT} because
 * {@code bin/cli/tool} was executable, and {@code bin/cli/tool} still printed
 * {@code 1.0} while {@code cli-lock.toml} recorded {@code 2.0}.
 *
 * <p>The first cases drive {@code installOne} with a reload and save around
 * each call. The shared-CLI cases drive {@code CliInstallRecorder.run}, the
 * path a sync takes, where one lock is loaded once and saved once — the path
 * the #405 review found the first version of this fix broken on.
 */
public final class CliPinTest {

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("CliPinTest");

        suite.test("tar: bumping the unit's own pin reinstalls the binary", () -> {
            SkillStore store = newStore("pin-tar-bump-");
            try (Served served = new Served()) {
                install(store, served.tarDep("1.0"));
                assertEquals("1.0", installedVersion(store), "precondition: v1 installed");

                InstallOutcome bumped = install(store, served.tarDep("2.0"));
                assertEquals(InstallOutcome.INSTALLED, bumped,
                        "a moved pin is not 'already present'");
                assertEquals("2.0", installedVersion(store),
                        "bin/cli/tool is the newly declared version");
                assertEquals("2.0", CliLock.load(store).get("tar", "tool").version(),
                        "and the lock agrees with the binary");
                assertEquals(2, served.hits.get(), "exactly one download per version");
            }
        });

        suite.test("tar: an unchanged pin is not reinstalled", () -> {
            SkillStore store = newStore("pin-tar-same-");
            try (Served served = new Served()) {
                install(store, served.tarDep("1.0"));
                assertEquals(InstallOutcome.ALREADY_PRESENT, install(store, served.tarDep("1.0")),
                        "same declaration, binary present: nothing to do");
                assertEquals(1, served.hits.get(), "no second download");
            }
        });

        suite.test("tar: a url change at the same min_version reinstalls", () -> {
            // The case recordInstall's keep-the-row-when-version-matches branch
            // used to hide: same version, so the old spec and no pin survived.
            SkillStore store = newStore("pin-tar-url-");
            try (Served served = new Served()) {
                install(store, served.tarDep("1.0"));
                CliDependency sameVersionNewUrl = served.tarDep("1.0", "/v2");
                assertEquals(InstallOutcome.INSTALLED, install(store, sameVersionNewUrl),
                        "a different download is a different pin");
                assertEquals("2.0", installedVersion(store), "the new url's bytes landed");
            }
        });

        suite.test("the lock row records the declaration it was installed from", () -> {
            SkillStore store = newStore("pin-row-");
            try (Served served = new Served()) {
                CliDependency dep = served.tarDep("1.0");
                install(store, dep);
                CliLock.Entry row = CliLock.load(store).get("tar", "tool");
                assertEquals(CliPin.of(dep), row.declaredPin(), "declared_pin round-trips");
                String text = Files.readString(store.root().resolve(CliLock.FILENAME));
                assertContains(text, "declared_pin = ", "and is written to cli-lock.toml");
            }
        });

        suite.test("a moved pin the backend cannot reinstall is refused, not recorded", () -> {
            SkillStore store = newStore("pin-refuse-");
            try (Served served = new Served()) {
                install(store, served.tarDep("1.0"));
                // Same tool, a bumped pin, and no install target this platform
                // can use: TarBackend returns SKIPPED under force.
                CliDependency unreinstallable = new CliDependency(
                        "tool", "tar:tool", "2.0", null, null, false,
                        Map.of("no-such-os-arch", new CliDependency.InstallTarget(
                                served.url("/v2"), null, "tool", List.of(), null)));
                try {
                    new InstallerRegistry().installOne(unreinstallable, store, "unit-a");
                    throw new AssertionError("expected a refusal naming the moved pin");
                } catch (IOException refused) {
                    assertContains(refused.getMessage(), "pin moved", "says why");
                    assertContains(refused.getMessage(), "old install", "says what it kept");
                }
                assertEquals("1.0", CliLock.load(store).get("tar", "tool").version(),
                        "the lock still describes the binary that is actually there");
            }
        });

        suite.test("MRC-17: a deferred class does not let a moved pin be recorded over the old install", () -> {
            // pr-485 #1. The deferral returned SKIPPED before the pin was
            // compared, and a bulk pass records the row whenever installOne
            // returns normally.
            SkillStore store = newStore("pin-deferred-");
            CliDependency pip61 = new CliDependency("cowsay", "pip:cowsay==6.1", null, null,
                    "cowsay", true, Map.of());
            CliDependency pip70 = new CliDependency("cowsay", "pip:cowsay==7.0", null, null,
                    "cowsay", true, Map.of());
            CliLock seeded = CliLock.load(store);
            seeded.put(new CliLock.Entry("pip", "cowsay", "6.1", "pip:cowsay==6.1",
                    null, List.of("unit-a"), "t", "cowsay", null, CliPin.of(pip61)));
            seeded.save(store);
            String before = System.getProperty(dev.skillmanager.policy.CacheGuard.DEFER_PROPERTY);
            System.setProperty(dev.skillmanager.policy.CacheGuard.DEFER_PROPERTY, "uv-tools");
            try {
                assertEquals(InstallOutcome.SKIPPED,
                        new InstallerRegistry().installOne(pip61, store, "unit-a"),
                        "an unchanged pin in a deferred class is left alone, as before");
                try {
                    new InstallerRegistry().installOne(pip70, store, "unit-a");
                    throw new AssertionError("a moved pin in a deferred class returned normally");
                } catch (CliRefusedException refused) {
                    assertEquals(CliRefusedException.Kind.PIN_MOVED_NOT_REINSTALLED, refused.kind(), "the kind");
                    assertContains(refused.getMessage(), "pin moved", "says why");
                    assertContains(refused.getMessage(), "deferred", "and that the class was deferred");
                }
                // The bulk path every sync takes: the refusal is not recorded.
                InstallPlan plan = new InstallPlan();
                plan.add(new PlanAction.RunCliInstall("unit-a", pip70));
                CliInstallRecorder.runWithRefusals(plan, store);
            } finally {
                if (before == null) System.clearProperty(dev.skillmanager.policy.CacheGuard.DEFER_PROPERTY);
                else System.setProperty(dev.skillmanager.policy.CacheGuard.DEFER_PROPERTY, before);
            }
            assertEquals("pip:cowsay==6.1", CliLock.load(store).get("pip", "cowsay").spec(),
                    "the lock still names the install this home holds");
        });

        suite.test("legacy row (no declared_pin): same spec+version keeps, a bump reinstalls", () -> {
            SkillStore store = newStore("pin-legacy-");
            try (Served served = new Served()) {
                CliDependency v1 = served.tarDep("1.0");
                install(store, v1);
                stripPin(store);
                assertEquals(InstallOutcome.ALREADY_PRESENT, install(store, v1),
                        "upgrading skill-manager does not reinstall every unchanged CLI");
                stripPin(store);
                assertEquals(InstallOutcome.INSTALLED, install(store, served.tarDep("2.0")),
                        "a min_version bump is visible from the columns a legacy row has");
                assertEquals("2.0", installedVersion(store), "and lands");
            }
        });

        suite.test("pip/npm: a spec pin bump is a moved pin; brew is not governed", () -> {
            CliDependency pip61 = new CliDependency("cowsay", "pip:cowsay==6.1", null, null,
                    "cowsay", true, Map.of());
            CliDependency pip70 = new CliDependency("cowsay", "pip:cowsay==7.0", null, null,
                    "cowsay", true, Map.of());
            CliLock.Entry row = new CliLock.Entry("pip", "cowsay", "6.1", "pip:cowsay==6.1",
                    null, List.of("unit-a"), "t", "cowsay", null, CliPin.of(pip61));
            assertEquals(null, CliPin.moved(row, pip61), "unchanged");
            String why = CliPin.moved(row, pip70);
            assertNotNull(why, "6.1 -> 7.0 moved");
            assertContains(why, "pip:cowsay==7.0", "names the new pin");
            assertContains(why, "pip:cowsay==6.1", "names the old pin");

            CliDependency npm = new CliDependency("tsc", "npm:typescript@5.5.0", null, null,
                    "tsc", true, Map.of());
            CliLock.Entry npmRow = new CliLock.Entry("npm", "typescript", "5.4.5",
                    "npm:typescript@5.4.5", null, List.of("unit-a"), "t");
            assertNotNull(CliPin.moved(npmRow, npm), "legacy npm row: version moved");

            CliDependency brew = new CliDependency("fd", "brew:fd", null, null, "fd", false,
                    Map.of());
            CliLock.Entry brewRow = new CliLock.Entry("brew", "fd", null, "brew:old-fd",
                    null, List.of("unit-a"), "t");
            assertEquals(null, CliPin.moved(brewRow, brew),
                    "brew tracks its own formula version; not this check's business");
            assertTrue(CliPin.governs(pip61) && CliPin.governs(npm), "pip and npm governed");
        });

        // ---- the bulk path a sync takes: one lock, loaded once, saved once ----

        suite.test("shared CLI, one unit bumps: a conflict, and the lock still matches bin/cli", () -> {
            // The #405 review's repro: A and B claim tar:tool @ 1.0, A bumps to
            // 2.0. Before the fix bin/cli went to 2.0 while the lock said 1.0
            // for B alone, and later passes skipped A as a version conflict.
            SkillStore store = newStore("pin-shared-one-");
            try (Served served = new Served()) {
                sync(store, plan("A", served.tarDep("1.0"), "B", served.tarDep("1.0")));
                assertEquals(List.of("A", "B"),
                        CliLock.load(store).get("tar", "tool").requestedBy(), "both claim it");

                for (int pass = 1; pass <= 2; pass++) {
                    ProvisionTally t = sync(store,
                            plan("A", served.tarDep("2.0"), "B", served.tarDep("1.0")));
                    assertEquals(1, t.failed(), "pass " + pass + ": A's bump is reported, not absorbed");
                    assertEquals("1.0", installedVersion(store), "pass " + pass + ": bin/cli kept");
                    assertEquals("1.0", CliLock.load(store).get("tar", "tool").version(),
                            "pass " + pass + ": and the lock agrees with it");
                }
                assertEquals(1, served.hits.get(), "no download for a refused bump");
            }
        });

        suite.test("shared CLI, both units bump in one pass: one reinstall, both claims kept", () -> {
            SkillStore store = newStore("pin-shared-both-");
            try (Served served = new Served()) {
                sync(store, plan("A", served.tarDep("1.0"), "B", served.tarDep("1.0")));
                ProvisionTally t = sync(store,
                        plan("A", served.tarDep("2.0"), "B", served.tarDep("2.0")));
                assertEquals(0, t.failed(), "the units agree");
                assertEquals("2.0", installedVersion(store), "bin/cli moved");
                CliLock.Entry row = CliLock.load(store).get("tar", "tool");
                assertEquals("2.0", row.version(), "the lock moved with it");
                assertEquals(List.of("A", "B"), row.requestedBy(), "neither claim was dropped");
                assertEquals(2, served.hits.get(), "one download per version, not per unit");
                assertEquals(0, sync(store, plan("A", served.tarDep("2.0"),
                        "B", served.tarDep("2.0"))).failed(), "settled");
                assertEquals(2, served.hits.get(), "and a settled pass downloads nothing");
            }
        });

        suite.test("same version, different urls: one conflict, no download on every pass", () -> {
            SkillStore store = newStore("pin-shared-url-");
            try (Served served = new Served()) {
                for (int pass = 1; pass <= 3; pass++) {
                    sync(store, plan("A", served.tarDep("1.0"), "B", served.tarDep("1.0", "/v2")));
                }
                assertEquals(1, served.hits.get(), "A's install only — B's url is a conflict");
                assertEquals("1.0", installedVersion(store), "A's bytes");
                assertEquals(CliPin.of(served.tarDep("1.0")),
                        CliLock.load(store).get("tar", "tool").declaredPin(),
                        "and the lock records the declaration those bytes came from");
            }
        });

        suite.test("a caller's force does not skip the moved-pin refusal", () -> {
            SkillStore store = newStore("pin-force-refuse-");
            try (Served served = new Served()) {
                install(store, served.tarDep("1.0"));
                CliDependency unreinstallable = new CliDependency(
                        "tool", "tar:tool", "2.0", null, null, false,
                        Map.of("no-such-os-arch", new CliDependency.InstallTarget(
                                served.url("/v2"), null, "tool", List.of(), null)));
                try {
                    new InstallerRegistry().installOne(unreinstallable, store, "unit-a", true);
                    throw new AssertionError("expected a refusal under force too");
                } catch (IOException refused) {
                    assertContains(refused.getMessage(), "pin moved", "says why");
                }
            }
        });

        // ---- #434 F4: a difference the row already satisfies is not a bump ----

        suite.test("F4: pip, same spec, a min_version the row meets is not a bump", () -> {
            CliDependency a1 = new CliDependency("pycowsay", "pip:pycowsay==0.0.0.2", null, null,
                    "pycowsay", true, Map.of());
            CliDependency b1 = new CliDependency("pycowsay", "pip:pycowsay==0.0.0.2", "0.0.0.1", null,
                    "pycowsay", true, Map.of());
            CliLock.Entry rowOfA = new CliLock.Entry("pip", "pycowsay", "0.0.0.2",
                    "pip:pycowsay==0.0.0.2", null, List.of("a1"), "t", "pycowsay", null, CliPin.of(a1));
            assertEquals(null, CliPin.moved(rowOfA, b1), "b1 adds a floor 0.0.0.2 already clears");
            CliLock.Entry rowOfB = new CliLock.Entry("pip", "pycowsay", "0.0.0.2",
                    "pip:pycowsay==0.0.0.2", null, List.of("b1"), "t", "pycowsay", null, CliPin.of(b1));
            assertEquals(null, CliPin.moved(rowOfB, a1), "and the same with the units swapped");

            CliDependency unmet = new CliDependency("pycowsay", "pip:pycowsay==0.0.0.2", "9.0", null,
                    "pycowsay", true, Map.of());
            String why = CliPin.moved(rowOfA, unmet);
            assertNotNull(why, "a floor the row does not meet is still a difference");
            assertContains(why, "min_version", "and is not misdescribed as an install target");
        });

        suite.test("F4: tar, same target, only a min_version the row meets differs", () -> {
            try (Served served = new Served()) {
                CliDependency one = served.tarDep("1.0");
                CliLock.Entry row = new CliLock.Entry("tar", "tool", "1.0", "tar:tool", null,
                        List.of("A"), "t", "tool", null, CliPin.of(one));
                CliDependency lowerFloor = new CliDependency(one.name(), one.spec(), "0.5", null,
                        one.onPath(), one.platformIndependent(), one.install());
                assertEquals(null, CliPin.moved(row, lowerFloor), "1.0 meets a floor of 0.5");
                CliDependency higherFloor = new CliDependency(one.name(), one.spec(), "1.5", null,
                        one.onPath(), one.platformIndependent(), one.install());
                assertNotNull(CliPin.moved(row, higherFloor), "1.0 does not meet a floor of 1.5");
                assertNotNull(CliPin.moved(row, served.tarDep("1.0", "/v2")),
                        "a different download is still a bump");
            }
        });

        return suite.runAll();
    }

    private static InstallPlan plan(String unitA, CliDependency a, String unitB, CliDependency b) {
        return new InstallPlan()
                .add(new PlanAction.RunCliInstall(unitA, a))
                .add(new PlanAction.RunCliInstall(unitB, b));
    }

    /** The sync path: CliInstallRecorder.run, one lock for the whole plan. */
    private static ProvisionTally sync(SkillStore store, InstallPlan plan) throws Exception {
        return CliInstallRecorder.run(plan, store);
    }

    // ------------------------------------------------------------- fixture

    /** install + record + save: the same three steps CliInstallRecorder.run takes. */
    private static InstallOutcome install(SkillStore store, CliDependency dep) throws Exception {
        InstallerRegistry registry = new InstallerRegistry();
        InstallOutcome outcome = registry.installOne(dep, store, "unit-a");
        CliLock lock = CliLock.load(store);
        CliInstallRecorder.record(lock, registry, dep, store, "unit-a");
        lock.save(store);
        return outcome;
    }

    private static String installedVersion(SkillStore store) throws Exception {
        String body = Files.readString(store.cliBinDir().resolve("tool"));
        return body.contains("echo 2.0") ? "2.0" : body.contains("echo 1.0") ? "1.0" : body;
    }

    /** Rewrite the lock as a pre-#404 skill-manager would have written it. */
    private static void stripPin(SkillStore store) throws Exception {
        Path file = store.root().resolve(CliLock.FILENAME);
        String text = Files.readString(file);
        Files.writeString(file, text.replaceAll("(?m)^declared_pin = .*\\R", ""));
        assertEquals(null, CliLock.load(store).get("tar", "tool").declaredPin(),
                "precondition: the row is legacy");
    }

    private static SkillStore newStore(String prefix) throws Exception {
        SkillStore store = new SkillStore(Files.createTempDirectory(prefix).toRealPath());
        store.init();
        return store;
    }

    /** A loopback server publishing two versions of one raw-binary CLI. */
    private static final class Served implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger hits = new AtomicInteger();

        Served() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            for (String v : List.of("1.0", "2.0")) {
                byte[] bytes = ("#!/bin/sh\necho " + v + "\n").getBytes(StandardCharsets.UTF_8);
                server.createContext("/v" + v.charAt(0), exchange -> {
                    hits.incrementAndGet();
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                });
            }
            server.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        CliDependency tarDep(String version) {
            return tarDep(version, "/v" + version.charAt(0));
        }

        /** No on_path, so presence is decided by bin/cli/&lt;name&gt; — tar's own rule. */
        CliDependency tarDep(String version, String path) {
            return new CliDependency("tool", "tar:tool", version, null, null, true,
                    Map.of("any", new CliDependency.InstallTarget(
                            url(path), null, "tool", List.of(), null)));
        }

        @Override public void close() { server.stop(0); }
    }
}
