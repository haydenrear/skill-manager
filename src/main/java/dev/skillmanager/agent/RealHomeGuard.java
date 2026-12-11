package dev.skillmanager.agent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Refuses, while a test suite runs, every home-shaped path that lands in the
 * operator's real user home.
 *
 * <h2>Why</h2>
 *
 * <p>MRC-24 found a unit test that ran {@code UninstallCommand} against the
 * operator's real {@code ~/.skill-manager}: the harness overrode the agent
 * roots and never the store root, so {@code SkillStore.defaultStore()} fell
 * through to {@code $HOME}. Nothing failed; the test simply read (and could
 * have written) the developer's live home. A sandbox that is leaky by default
 * leaks, so the rule is enforced where the paths are made, not remembered by
 * each test.
 *
 * <h2>The rule</h2>
 *
 * <p>Off unless the system property {@link #PROPERTY} is set. The test
 * runner sets it (see {@code Tests.Suite}); production never does, and then
 * {@link #check} returns its argument untouched. When it is set, a path
 * produced by a home resolver ({@link AgentHomes#userHome()}, the agent and
 * store roots {@link AgentHomes#resolve} returns, the shared store's default
 * root) is refused when it lies under the real user home — {@code user.home}
 * as the JVM started, or the {@code HOME} it inherited — and not under the
 * scratch root (the property's value, else {@code java.io.tmpdir}).
 *
 * <p>A refusal throws {@link RealHomeReached} and is also recorded, so a
 * caller that swallows the exception does not hide it: the suite runner
 * fails the case that tripped it ({@link #drainTrips}).
 */
public final class RealHomeGuard {

    /** Set (to a scratch root, or {@code "on"} for {@code java.io.tmpdir}) to arm the guard. */
    public static final String PROPERTY = "skill-manager.test.home-guard";

    /** Thrown when an armed guard sees a resolver produce a path in the real home. */
    public static final class RealHomeReached extends IllegalStateException {
        public RealHomeReached(String message) { super(message); }
    }

    // Captured once: a test that sets -Duser.home later must not move the
    // boundary it is being judged against.
    private static final String REAL_USER_HOME = System.getProperty("user.home");
    private static final String REAL_HOME_ENV = System.getenv("HOME");

    private static final List<String> TRIPS = new ArrayList<>();

    private RealHomeGuard() {}

    /** True while a test runner has armed the guard. */
    public static boolean armed() {
        String v = System.getProperty(PROPERTY);
        return v != null && !v.isBlank() && !"off".equals(v);
    }

    /**
     * {@code path}, unless the guard is armed and {@code path} is in the real
     * user home outside the scratch root; then the trip is recorded and
     * {@link RealHomeReached} is thrown. {@code what} names the resolver.
     * A null path passes (the caller has nothing resolved yet).
     */
    public static Path check(Path path, String what) {
        if (path == null || !armed()) return path;
        if (!inRealHome(path)) return path;
        String message = "test reached a real home: " + what + " resolved to " + path
                + " (under the operator's user home, outside the test scratch root "
                + scratchRoot() + "). Point it at a scratch directory: TestHarness sets"
                + " HOME, SKILL_MANAGER_HOME, the agent roots and the shared store;"
                + " AgentHomes.setOverride does it by hand.";
        synchronized (TRIPS) {
            TRIPS.add(message);
        }
        throw new RealHomeReached(message);
    }

    /** True when {@code path} is under the real user home and not under the scratch root. */
    public static boolean inRealHome(Path path) {
        Set<Path> forms = forms(path);
        for (Path scratch : forms(scratchRoot())) {
            for (Path p : forms) {
                if (p.startsWith(scratch)) return false;
            }
        }
        for (String home : new String[] {REAL_USER_HOME, REAL_HOME_ENV}) {
            if (home == null || home.isBlank()) continue;
            for (Path h : forms(Path.of(home))) {
                if (h.getNameCount() == 0) continue; // a home of "/" would refuse everything
                for (Path p : forms) {
                    if (p.startsWith(h)) return true;
                }
            }
        }
        return false;
    }

    /** The trips recorded since the last drain, oldest first; clears them. */
    public static List<String> drainTrips() {
        synchronized (TRIPS) {
            List<String> out = new ArrayList<>(TRIPS);
            TRIPS.clear();
            return out;
        }
    }

    /** The scratch root: the property's value when it names a path, else {@code java.io.tmpdir}. */
    public static Path scratchRoot() {
        String v = System.getProperty(PROPERTY);
        if (v != null && (v.startsWith("/") || v.matches("^[A-Za-z]:[\\\\/].*"))) return Path.of(v);
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    // The path as written and as the file system resolves it (macOS has
    // /var -> /private/var; the deepest existing ancestor is resolved and the
    // rest appended, so a path that does not exist yet still compares).
    private static Set<Path> forms(Path path) {
        Set<Path> out = new LinkedHashSet<>();
        Path abs = path.toAbsolutePath().normalize();
        out.add(abs);
        Path existing = abs;
        while (existing != null && !Files.exists(existing)) existing = existing.getParent();
        if (existing != null) {
            try {
                out.add(existing.toRealPath().resolve(existing.relativize(abs)).normalize());
            } catch (Exception ignored) {
                // the written form stands alone
            }
        }
        return out;
    }
}
