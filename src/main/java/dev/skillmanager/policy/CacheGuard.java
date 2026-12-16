package dev.skillmanager.policy;

import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * The refusal a write gets when the cache class it would land in is a link to
 * the parent home, or is left out of this home.
 *
 * <p>MRC-8 (#471), {@code CacheInternal}'s {@code RefuseWriteThroughLink}: a
 * build, sync, install or prune that reaches a linked class changes nothing
 * anywhere and says which class and which command changes it
 * ({@code AWriteAttemptOnALinkIsRefused}, {@code NoHomeWritesAnotherHomesTree}).
 * A class in mode {@code none} refuses the same way.
 *
 * <p>Each writer asks once, at the point where it would otherwise write:
 *
 * <table>
 *   <caption>where each class is guarded</caption>
 *   <tr><th>class</th><th>writer</th></tr>
 *   <tr><td>uv-tools</td><td>{@code PipBackend.install}</td></tr>
 *   <tr><td>npm</td><td>{@code NpmBackend.install}</td></tr>
 *   <tr><td>skill-script, tools</td><td>{@code SkillScriptBackend.install}</td></tr>
 *   <tr><td>pm</td><td>{@code PackageManagerRuntime.install}</td></tr>
 *   <tr><td>any, by path</td><td>{@code ArtifactPrune.whyUndeletable},
 *       {@code CliDependencyCleaner}</td></tr>
 * </table>
 *
 * <p>The question is asked of the disk first and of the description second. A
 * tree that IS a link refuses whatever the description now says, because the
 * bytes behind it are another home's. A class the description resolves to
 * {@code link} or {@code none} refuses even where no tree stands yet.
 */
public final class CacheGuard {

    private CacheGuard() {}

    /**
     * Classes a bulk provisioning pass is asked to leave alone, space- or
     * comma-separated wire names. {@code bootstrap-home.sh} sets it around the
     * {@code sync} that projects a new home, to the classes the home's
     * description resolves to link, lazy or none, so that standing up a home
     * does not provision what its description defers. A forced install and
     * {@code skill-manager build} ignore it.
     */
    public static final String DEFER_ENV = "SKILL_MANAGER_DEFER_CACHE_CLASSES";

    /** A write refused because of the class's mode in this home. */
    public static final class Refused extends IOException {
        private final transient CacheClass cls;
        private final transient Mode mode;

        Refused(CacheClass cls, Mode mode, String message) {
            super(message);
            this.cls = cls;
            this.mode = mode;
        }

        /** The class the write would have landed in. */
        public CacheClass cacheClass() { return cls; }

        /** {@link Mode#LINK} or {@link Mode#NONE}. */
        public Mode mode() { return mode; }
    }

    /**
     * Refuse {@code operation} when it would write into any of {@code classes}
     * in {@code store} and that class is a link or is left out.
     *
     * @throws Refused naming the class and the command that changes its mode
     */
    public static void requireWritable(SkillStore store, String operation, CacheClass... classes)
            throws Refused {
        for (CacheClass cls : classes) {
            Refused refusal = refusal(store, cls, operation);
            if (refusal != null) throw refusal;
        }
    }

    /**
     * Refuse {@code operation} only when a tree of one of {@code classes} is a
     * link on disk. For a writer that may or may not touch the class and
     * cannot know: an unbounded install script and {@code tools/}.
     */
    public static void requireNotLinked(SkillStore store, String operation, CacheClass... classes)
            throws Refused {
        if (store == null) return;
        for (CacheShape.Link link : CacheShape.links(store)) {
            for (CacheClass cls : classes) {
                if (link.cls() == cls) throw linked(store, cls, operation, link);
            }
        }
    }

    /** The refusal {@code operation} gets for {@code cls} in {@code store}, or null when it may write. */
    public static Refused refusal(SkillStore store, CacheClass cls, String operation) {
        if (store == null || cls == null) return null;
        for (CacheShape.Link link : CacheShape.links(store)) {
            if (link.cls() == cls) return linked(store, cls, operation, link);
        }
        CacheResolver.Decision decision;
        try {
            decision = CacheResolver.forHome(store).resolve(cls);
        } catch (IOException | RuntimeException unreadable) {
            // The disk said nothing is a link. A description that cannot be
            // read is reported by the commands that read it; it is not turned
            // into a refusal of an install that would stay inside this home.
            Log.detail("cache: could not read the cache description of %s (%s); %s proceeds on "
                    + "what is on disk", store.root(), unreadable.getMessage(), operation);
            return null;
        }
        if (decision.mode() == Mode.LINK) {
            return new Refused(cls, Mode.LINK, operation + " refused: " + cls.wire() + " in "
                    + store.root() + " is declared a link to the parent home ("
                    + decision.layer().wire() + ": " + decision.source() + "), and a home does "
                    + "not write through a link. To give this home its own copy: "
                    + setCommand(store, cls, Mode.PRIVATE));
        }
        if (decision.mode() == Mode.NONE) {
            return new Refused(cls, Mode.NONE, operation + " refused: the cache description of "
                    + store.root() + " leaves " + cls.wire() + " out (none, decided by "
                    + decision.layer().wire() + ": " + decision.source() + "). To provision it "
                    + "here: " + setCommand(store, cls, Mode.PRIVATE));
        }
        return null;
    }

    /**
     * The refusal a write or delete at {@code target} gets when the path is at
     * or under a class tree that is a link, or null. The link itself counts:
     * removing it changes the shape the description declares.
     */
    public static Refused refusalForPath(SkillStore store, Path target, String operation) {
        if (store == null || target == null) return null;
        CacheShape.Link link = CacheShape.linkHolding(store, target);
        return link == null ? null : linked(store, link.cls(), operation, link);
    }

    private static Refused linked(SkillStore store, CacheClass cls, String operation,
                                  CacheShape.Link link) {
        return new Refused(cls, Mode.LINK, operation + " refused: " + cls.wire() + " in "
                + store.root() + " is a link (" + link.rel() + " -> " + link.target() + "), and a "
                + "home does not write through a link into another home. To give this home its "
                + "own copy: " + setCommand(store, cls, Mode.PRIVATE) + ", then `skill-manager "
                + "cache apply --home " + store.root() + "` (it removes the link "
                + link.path() + " and provisions the class here), and run this again");
    }

    /** The command that sets {@code cls} to {@code mode} in {@code store}. */
    public static String setCommand(SkillStore store, CacheClass cls, Mode mode) {
        return "skill-manager cache set " + cls.wire() + " " + mode.wire() + " --home " + store.root();
    }

    /** The command that makes {@code store} match its description. */
    public static String applyCommand(SkillStore store) {
        return "skill-manager cache apply --home " + store.root();
    }

    /** The class an installer backend writes, or null for one that writes no class tree. */
    public static CacheClass classOfBackend(String backendId) {
        if (backendId == null) return null;
        return switch (backendId) {
            case "pip" -> CacheClass.UV_TOOLS;
            case "npm" -> CacheClass.NPM;
            case "skill-script" -> CacheClass.SKILL_SCRIPT;
            default -> null;
        };
    }

    /** Whether the caller asked bulk provisioning to leave {@code cls} alone ({@link #DEFER_ENV}). */
    public static boolean deferredByCaller(CacheClass cls) {
        String raw = System.getProperty(DEFER_PROPERTY);
        if (raw == null) raw = System.getenv(DEFER_ENV);
        return cls != null && deferred(raw).contains(cls.wire());
    }

    /** {@link #DEFER_ENV} for one JVM; wins over the variable. For tests. */
    public static final String DEFER_PROPERTY = "skillmanager.deferCacheClasses";

    /** The class names in a {@link #DEFER_ENV} value. */
    public static Set<String> deferred(String raw) {
        Set<String> out = new TreeSet<>();
        if (raw == null) return out;
        for (String word : raw.split("[,\\s]+")) {
            if (!word.isBlank()) out.add(word.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }
}
