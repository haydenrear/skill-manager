package dev.skillmanager.agent;

import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;

import java.nio.file.Path;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-25 (#513): no unit test can resolve the operator's real home.
 *
 * <p>The suite runner arms {@link RealHomeGuard}; {@link TestHarness} points
 * {@code HOME}, {@code SKILL_MANAGER_HOME}, every agent root and the shared
 * store at its scratch directory. These cases prove the guard trips on each
 * resolver when nothing points it elsewhere, that a caught trip still fails
 * the case, and that the harness leaves nothing for it to trip on.
 *
 * <p>Each deliberate trip is drained before the case ends, so the suite
 * runner does not fail the case for the trip it set out to cause.
 */
public final class RealHomeGuardTest {

    public static int run() {
        Tests.Suite suite = Tests.suite("RealHomeGuardTest");

        suite.test("the runner arms the guard", () ->
                assertTrue(RealHomeGuard.armed(), "skill-manager.test.home-guard is set for the suite"));

        suite.test("with no override, the user home, the default store and the shared store trip the guard", () -> {
            var saved = AgentHomes.snapshotOverrides();
            Path savedBaseline = AgentHomes.baseline(AgentHomes.HOME);
            String savedStore = System.getProperty(SharedStore.PROPERTY);
            try {
                AgentHomes.clearOverrides();
                AgentHomes.setBaseline(AgentHomes.HOME, null); // no scratch shell either
                // A shell that exports nothing: HOME is unset here, so the
                // fallback is the JVM's user.home, the operator's own.
                AgentHomes.setUnset(AgentHomes.HOME);
                AgentHomes.setUnset(AgentHomes.SKILL_MANAGER_HOME);
                assertTrips(() -> AgentHomes.userHome(), "AgentHomes.userHome()");
                assertTrips(() -> SkillStore.defaultStore(), "SkillStore.defaultStore()");
                assertTrips(() -> AgentHomes.operatorHome(), "AgentHomes.operatorHome()");
                System.clearProperty(SharedStore.PROPERTY);
                assertTrips(() -> SharedStore.defaultRoot(), "SharedStore.defaultRoot()");
                // An agent root exported at the real home (an operator shell's
                // CLAUDE_CONFIG_DIR) trips through the same resolver.
                Path real = Path.of(System.getProperty("user.home"));
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, real.resolve(".claude"));
                assertTrips(() -> AgentHomes.resolve(AgentHomes.CLAUDE_CONFIG_DIR), "$CLAUDE_CONFIG_DIR");
            } finally {
                AgentHomes.restoreOverrides(saved);
                AgentHomes.setBaseline(AgentHomes.HOME, savedBaseline);
                if (savedStore == null) System.clearProperty(SharedStore.PROPERTY);
                else System.setProperty(SharedStore.PROPERTY, savedStore);
                RealHomeGuard.drainTrips();
            }
        });

        suite.test("a trip the code under test catches still fails its case", () -> {
            var saved = AgentHomes.snapshotOverrides();
            Path[] scratch = new Path[1];
            try {
                Tests.Suite inner = Tests.suite("RealHomeGuardTest/inner");
                inner.test("swallows a refusal on purpose (this inner FAIL is the expected result)", () -> {
                    scratch[0] = AgentHomes.baseline(AgentHomes.HOME).getParent();
                    AgentHomes.clearOverrides();
                    AgentHomes.setBaseline(AgentHomes.HOME, null);
                    AgentHomes.setUnset(AgentHomes.HOME);
                    AgentHomes.setUnset(AgentHomes.SKILL_MANAGER_HOME);
                    try {
                        SkillStore.defaultStore();
                    } catch (RuntimeException swallowed) {
                        // what a broad catch in production code would do
                    }
                });
                assertEquals(1, inner.runAll(), "the inner case failed though its body returned");
            } finally {
                if (scratch[0] != null) Tests.deleteScratch(scratch[0]);
                AgentHomes.restoreOverrides(saved);
                RealHomeGuard.drainTrips();
            }
        });

        suite.test("a passing case's scratch is deleted, read-only entries included; a link out of it is not followed", () -> {
            Path outside = java.nio.file.Files.createTempDirectory("scratch-outside-");
            Path sentinel = java.nio.file.Files.writeString(outside.resolve("keep.txt"), "keep\n");
            Path[] seen = new Path[1];
            Tests.Suite inner = Tests.suite("RealHomeGuardTest/scratch");
            inner.test("writes into its scratch", () -> {
                Path home = AgentHomes.baseline(AgentHomes.HOME);
                seen[0] = home.getParent();
                Path ro = java.nio.file.Files.createDirectories(home.resolve("ro/inner"));
                java.nio.file.Files.writeString(ro.resolve("f"), "x");
                java.nio.file.Files.setPosixFilePermissions(ro.resolve("f"),
                        java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"));
                java.nio.file.Files.setPosixFilePermissions(ro,
                        java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
                Path store = Path.of(System.getProperty(SharedStore.PROPERTY));
                java.nio.file.Files.createDirectories(store);
                java.nio.file.Files.createSymbolicLink(store.resolve("out"), outside);
            });
            assertEquals(0, inner.runAll(), "the inner case passed");
            assertTrue(seen[0] != null && !java.nio.file.Files.exists(seen[0]), "its scratch is gone: " + seen[0]);
            assertEquals("keep\n", java.nio.file.Files.readString(sentinel), "the link's target is untouched");
        });

        suite.test("a failing case's scratch is kept, and its path printed", () -> {
            Path[] seen = new Path[1];
            Tests.Suite inner = Tests.suite("RealHomeGuardTest/scratch-kept");
            inner.test("fails on purpose (this inner FAIL is the expected result)", () -> {
                seen[0] = AgentHomes.baseline(AgentHomes.HOME).getParent();
                throw new AssertionError("on purpose");
            });
            java.io.PrintStream real = System.out;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            System.setOut(new java.io.PrintStream(out, true));
            try {
                assertEquals(1, inner.runAll(), "the inner case failed");
            } finally {
                System.setOut(real);
            }
            assertTrue(java.nio.file.Files.isDirectory(seen[0]), "kept: " + seen[0]);
            assertContains(out.toString(), seen[0].toString(), "and printed");
            Tests.deleteScratch(seen[0]);
        });

        suite.test("a path outside the real home, or any path with the guard off, passes", () -> {
            Path scratch = RealHomeGuard.scratchRoot().resolve("x");
            assertEquals(scratch, RealHomeGuard.check(scratch, "scratch"), "scratch passes");
            Path real = Path.of(System.getProperty("user.home")).resolve(".skill-manager");
            String was = System.getProperty(RealHomeGuard.PROPERTY);
            try {
                System.setProperty(RealHomeGuard.PROPERTY, "off");
                assertEquals(real, RealHomeGuard.check(real, "production"), "disarmed: unchanged");
            } finally {
                System.setProperty(RealHomeGuard.PROPERTY, was);
            }
        });

        suite.test("TestHarness points every home, agent and store root at its scratch directory", () -> {
            String caseStore = System.getProperty(SharedStore.PROPERTY);
            System.clearProperty(SharedStore.PROPERTY);
            try (TestHarness h = TestHarness.create()) {
                Path root = h.store().root();
                assertEquals(root, SkillStore.defaultStore().root(), "the default store is the harness's");
                assertTrue(AgentHomes.userHome().startsWith(root), "HOME: " + AgentHomes.userHome());
                assertTrue(AgentHomes.operatorHome().startsWith(root), "operator home: " + AgentHomes.operatorHome());
                assertTrue(AgentHomes.claude().configDir().startsWith(root), "claude: " + AgentHomes.claude().configDir());
                for (String key : new String[] {AgentHomes.CLAUDE_HOME, AgentHomes.CODEX_HOME, AgentHomes.GEMINI_HOME}) {
                    assertTrue(AgentHomes.resolve(key).startsWith(root), key + ": " + AgentHomes.resolve(key));
                }
                Path shared = SharedStore.open().root();
                assertEquals(root.toAbsolutePath().normalize().getParent(), shared.getParent(),
                        "shared store beside the harness home: " + shared);
                assertTrue(!shared.startsWith(root.toAbsolutePath().normalize()), "and not in it: " + shared);
                assertEquals(java.util.List.of(), RealHomeGuard.drainTrips(), "nothing tripped");
            } finally {
                if (caseStore == null) System.clearProperty(SharedStore.PROPERTY);
                else System.setProperty(SharedStore.PROPERTY, caseStore);
            }
        });

        return suite.runAll();
    }

    private interface Resolution { Object get() throws Exception; }

    private static void assertTrips(Resolution r, String what) throws Exception {
        try {
            Object got = r.get();
            throw new AssertionError(what + " resolved to " + got + " with the guard armed");
        } catch (RealHomeGuard.RealHomeReached expected) {
            assertContains(expected.getMessage(), "real home", what + " says why");
        }
    }
}
