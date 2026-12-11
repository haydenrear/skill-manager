package dev.skillmanager._lib.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Minimal test runner. Each test class exposes a {@code static int run()}
 * that calls {@link #suite(String)} to build a {@link Suite}, registers
 * cases via {@link Suite#test}, and returns {@link Suite#runAll()}.
 *
 * <p>This is the project's Layer-2 test substrate. JBang-style: no
 * external test framework, no Gradle, runs via the {@code RunTests}
 * script at the repo root. Parameterized sweeps are explicit Java
 * loops that call {@code suite.test(...)} per cell.
 *
 * <p>Failing tests print a stack trace and contribute to the
 * suite's failure count; passing tests print one line each. Run
 * status is reported per suite and aggregated by the runner.
 */
public final class Tests {

    private Tests() {}

    // Every runner that runs a suite runs it with the real-home guard armed:
    // a resolver that lands in the operator's user home throws, and the case
    // that reached it fails even if the throw was caught (MRC-25).
    static {
        if (System.getProperty(dev.skillmanager.agent.RealHomeGuard.PROPERTY) == null) {
            System.setProperty(dev.skillmanager.agent.RealHomeGuard.PROPERTY, "on");
        }
    }

    public static Suite suite(String name) { return new Suite(name); }

    @FunctionalInterface
    public interface Body {
        void run() throws Exception;
    }

    public static final class Suite {
        private final String name;
        private final List<Case> cases = new ArrayList<>();

        private Suite(String name) { this.name = name; }

        public Suite test(String label, Body body) {
            cases.add(new Case(label, body));
            return this;
        }

        public int runAll() {
            System.out.println("== " + name + " (" + cases.size() + " cases)");
            int pass = 0, fail = 0;
            for (Case c : cases) {
                dev.skillmanager.agent.RealHomeGuard.drainTrips();
                Scratch scratch = Scratch.enter(name);
                try {
                    c.body.run();
                    java.util.List<String> trips = dev.skillmanager.agent.RealHomeGuard.drainTrips();
                    if (!trips.isEmpty()) {
                        throw new AssertionError("[HOME-GUARD] " + name + " / " + c.label
                                + ": " + trips.size() + " resolution(s) reached a real home (caught"
                                + " by the code under test, so the case would have passed): "
                                + trips.get(0));
                    }
                    System.out.println("  [PASS] " + c.label);
                    pass++;
                } catch (Throwable t) {
                    if (t instanceof dev.skillmanager.agent.RealHomeGuard.RealHomeReached
                            || !dev.skillmanager.agent.RealHomeGuard.drainTrips().isEmpty()) {
                        System.out.println("  [HOME-GUARD] " + name + " / " + c.label);
                    }
                    System.out.println("  [FAIL] " + c.label + ": " + describe(t));
                    t.printStackTrace(System.out);
                    fail++;
                } finally {
                    scratch.leave();
                }
            }
            System.out.println("   → " + pass + " passed, " + fail + " failed");
            return fail;
        }

        private static String describe(Throwable t) {
            String msg = t.getMessage();
            return (msg == null ? t.getClass().getSimpleName() : msg);
        }
    }

    private record Case(String label, Body body) {}

    /**
     * MRC-25 (#513): every case starts in a clean shell of its own. {@code HOME}
     * is a fresh scratch directory (so {@code ~/.skill-manager}, {@code ~/.claude},
     * {@code ~/.codex} and {@code ~/.gemini} all derive from it) and the shared
     * store is another. The home is a baseline below the overrides, so a case
     * that sets its own (TestHarness, AgentHomes.setOverride) wins, and one
     * that clears them falls back to this, never to the operator's home. On the way out the overrides and
     * the shared-store property are put back as they were before the case, so
     * nothing a case set reaches the next one.
     */
    private record Scratch(java.util.Map<String, java.nio.file.Path> overrides, String sharedStore,
                           java.nio.file.Path home) {
        static Scratch enter(String suite) {
            Scratch before = new Scratch(dev.skillmanager.agent.AgentHomes.snapshotOverrides(),
                    System.getProperty(dev.skillmanager.store.SharedStore.PROPERTY),
                    dev.skillmanager.agent.AgentHomes.baseline(dev.skillmanager.agent.AgentHomes.HOME));
            try {
                java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("sm-case-");
                java.nio.file.Path home = java.nio.file.Files.createDirectories(dir.resolve("home"));
                dev.skillmanager.agent.AgentHomes.setBaseline(dev.skillmanager.agent.AgentHomes.HOME, home);
                System.setProperty(dev.skillmanager.store.SharedStore.PROPERTY,
                        dir.resolve("shared-store").toString());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException("could not make a scratch home for " + suite, e);
            }
            return before;
        }

        void leave() {
            dev.skillmanager.agent.AgentHomes.restoreOverrides(overrides);
            dev.skillmanager.agent.AgentHomes.setBaseline(dev.skillmanager.agent.AgentHomes.HOME, home);
            if (sharedStore == null) System.clearProperty(dev.skillmanager.store.SharedStore.PROPERTY);
            else System.setProperty(dev.skillmanager.store.SharedStore.PROPERTY, sharedStore);
        }
    }

    // --------------------------------------------------------- assertion helpers

    public static void assertEquals(Object expected, Object actual, String what) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void assertTrue(boolean condition, String what) {
        if (!condition) throw new AssertionError("not true: " + what);
    }

    public static void assertFalse(boolean condition, String what) {
        if (condition) throw new AssertionError("expected false: " + what);
    }

    public static void assertNotNull(Object o, String what) {
        if (o == null) throw new AssertionError("expected non-null: " + what);
    }

    public static void assertContains(String haystack, String needle, String what) {
        if (haystack == null || !haystack.contains(needle)) {
            throw new AssertionError(what + ": expected <" + haystack + "> to contain <" + needle + ">");
        }
    }

    public static <T> void assertSize(int expected, java.util.Collection<T> coll, String what) {
        if (coll == null || coll.size() != expected) {
            throw new AssertionError(what + ": expected size " + expected
                    + " but was " + (coll == null ? "null" : coll.size()));
        }
    }
}
