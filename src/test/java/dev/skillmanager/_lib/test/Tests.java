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
                boolean failed = true;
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
                    failed = false;
                } catch (Throwable t) {
                    if (t instanceof dev.skillmanager.agent.RealHomeGuard.RealHomeReached
                            || !dev.skillmanager.agent.RealHomeGuard.drainTrips().isEmpty()) {
                        System.out.println("  [HOME-GUARD] " + name + " / " + c.label);
                    }
                    System.out.println("  [FAIL] " + c.label + ": " + describe(t));
                    t.printStackTrace(System.out);
                    fail++;
                } finally {
                    scratch.leave(failed);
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
                           java.nio.file.Path home, java.nio.file.Path dir) {
        static Scratch enter(String suite) {
            var overrides = dev.skillmanager.agent.AgentHomes.snapshotOverrides();
            String store = System.getProperty(dev.skillmanager.store.SharedStore.PROPERTY);
            var home = dev.skillmanager.agent.AgentHomes.baseline(dev.skillmanager.agent.AgentHomes.HOME);
            try {
                java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("sm-case-").toRealPath();
                java.nio.file.Path caseHome = java.nio.file.Files.createDirectories(dir.resolve("home"));
                dev.skillmanager.agent.AgentHomes.setBaseline(dev.skillmanager.agent.AgentHomes.HOME, caseHome);
                System.setProperty(dev.skillmanager.store.SharedStore.PROPERTY,
                        dir.resolve("shared-store").toString());
                return new Scratch(overrides, store, home, dir);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException("could not make a scratch home for " + suite, e);
            }
        }

        /**
         * Put back what the case found, then delete the case's scratch
         * directory (MRC-25 review R1: every case used to leave one behind).
         * A failed case keeps it, and its path is printed for whoever reads
         * the failure.
         */
        void leave(boolean failed) {
            dev.skillmanager.agent.AgentHomes.restoreOverrides(overrides);
            dev.skillmanager.agent.AgentHomes.setBaseline(dev.skillmanager.agent.AgentHomes.HOME, home);
            if (sharedStore == null) System.clearProperty(dev.skillmanager.store.SharedStore.PROPERTY);
            else System.setProperty(dev.skillmanager.store.SharedStore.PROPERTY, sharedStore);
            if (failed) {
                System.out.println("  [SCRATCH KEPT] " + dir);
                return;
            }
            String left = deleteScratch(dir);
            if (left != null) System.out.println("  [SCRATCH NOT DELETED] " + dir + ": " + left);
        }
    }

    /**
     * Delete a case's scratch directory {@code root} (an {@code sm-case-*}
     * directory under {@code java.io.tmpdir}). Every directory is made
     * writable first (shared-store entries are read-only); a symbolic link is
     * removed as a link, never followed; nothing outside {@code root} is
     * touched. Refuses a root that is not such a directory.
     *
     * @return null when it is gone, else what stopped it
     */
    public static String deleteScratch(java.nio.file.Path root) {
        java.nio.file.Path tmp;
        java.nio.file.Path real;
        try {
            tmp = java.nio.file.Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
            if (!java.nio.file.Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return java.nio.file.Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        ? "not a directory" : null;
            }
            real = root.toRealPath();
        } catch (java.io.IOException e) {
            return e.getMessage();
        }
        if (!real.equals(root.toAbsolutePath().normalize()) || !tmp.equals(real.getParent())
                || !real.getFileName().toString().startsWith("sm-case-")) {
            return "refused: not an sm-case-* directory directly under " + tmp;
        }
        List<String> problems = new ArrayList<>();
        try {
            java.nio.file.Files.walkFileTree(real, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(java.nio.file.Path d,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (!d.startsWith(real)) return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    try {
                        var perms = java.nio.file.Files.getPosixFilePermissions(d,
                                java.nio.file.LinkOption.NOFOLLOW_LINKS);
                        perms.add(java.nio.file.attribute.PosixFilePermission.OWNER_READ);
                        perms.add(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
                        perms.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);
                        java.nio.file.Files.setPosixFilePermissions(d, perms);
                    } catch (java.io.IOException | UnsupportedOperationException ignored) {
                        // try the delete anyway
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(java.nio.file.Path f,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (!f.startsWith(real)) return java.nio.file.FileVisitResult.CONTINUE;
                    try {
                        java.nio.file.Files.delete(f);   // a link goes as a link
                    } catch (java.io.IOException e) {
                        problems.add(f + ": " + e.getMessage());
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path f, java.io.IOException e) {
                    problems.add(f + ": " + e.getMessage());
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path d, java.io.IOException e) {
                    if (!d.startsWith(real)) return java.nio.file.FileVisitResult.CONTINUE;
                    try {
                        java.nio.file.Files.delete(d);
                    } catch (java.io.IOException ex) {
                        problems.add(d + ": " + ex.getMessage());
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (java.io.IOException e) {
            problems.add(e.getMessage());
        }
        return problems.isEmpty() ? null : problems.get(0) + (problems.size() > 1
                ? " (and " + (problems.size() - 1) + " more)" : "");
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
