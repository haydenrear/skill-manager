package dev.skillmanager.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager.artifacts.Artifact;
import dev.skillmanager.artifacts.ArtifactIds;
import dev.skillmanager.artifacts.ArtifactIndex;
import dev.skillmanager.artifacts.ColdArtifactShim;
import dev.skillmanager.cli.installer.ClassTools;
import dev.skillmanager.cli.installer.ClassTools.Tool;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver.Decision;
import dev.skillmanager.policy.CacheResolver.Layer;
import dev.skillmanager.policy.CacheShapeRecord.Applied;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.DiskProbe;
import dev.skillmanager.store.HomeLock;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.TreeRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * {@code cache apply}: make an existing home's cache classes match the shape
 * its effective description asks for (MRC-11, #474; model
 * {@code CacheInternal.ApplyCacheDescription} and
 * {@code LinkClassToParentHome}).
 *
 * <h2>Plan, then run the plan</h2>
 *
 * <p>{@link #plan} reads the home and answers, per class, with the steps that
 * move it from the shape it has to the mode it resolves to. {@link #apply}
 * runs those steps and nothing else, so {@code --dry-run} prints what a real
 * run does. The plan is made from the disk every time, not from what was
 * recorded: after a successful apply the same plan has no step that changes
 * anything, which is why applying twice changes nothing.
 *
 * <h2>The transitions</h2>
 *
 * <table>
 *   <caption>what each move does</caption>
 *   <tr><th>to</th><th>from a tree this home built</th><th>from a link</th><th>from nothing</th></tr>
 *   <tr><td>private</td><td>stays; a shared-store reference is released</td>
 *       <td>link removed; tools installed by their backend, {@code tools/} and
 *       {@code pm/} copied from the parent</td><td>tools installed by their backend</td></tr>
 *   <tr><td>shared</td><td>published into the store when no entry exists, or
 *       dropped for the entry when the contents match, then materialized; a
 *       tree that differs from the entry stays private</td>
 *       <td>link removed; tools installed by their backend, which takes the
 *       store</td><td>same</td></tr>
 *   <tr><td>link</td><td>removed once proven, then linked to the parent's</td>
 *       <td>kept, or re-pointed at the parent</td><td>linked where the parent
 *       holds the tree; declared-but-absent where it does not</td></tr>
 *   <tr><td>lazy</td><td>removed once proven; entry points become cold shims</td>
 *       <td>link removed; cold shims</td><td>nothing</td></tr>
 *   <tr><td>none</td><td>removed once proven, with its entry points</td>
 *       <td>link and entry points removed</td><td>nothing</td></tr>
 * </table>
 *
 * <h2>Proof before delete</h2>
 *
 * <p>A tree this home built is removed only when one of these holds, and the
 * step says which:
 *
 * <ol>
 *   <li>the parent home holds the same tree: every file equal once each
 *       home's own path is read as "the home", bytecode caches aside;</li>
 *   <li>every tool in the tree has a {@code cli-lock.toml} row whose install
 *       fingerprint is the one its inputs hash to now, so
 *       {@code skill-manager build} reproduces it, and nothing in the tree is
 *       unaccounted for;</li>
 *   <li>the tree is a copy of a shared store entry that is still in the store
 *       and still equal to it.</li>
 * </ol>
 *
 * <p>Otherwise the class is refused, whole, with the path and the reason.
 *
 * <h2>One class at a time, and all of it or none</h2>
 *
 * <p>Nothing is deleted while a class is being moved: a tree is renamed to a
 * sibling first and only removed when every step of the class has succeeded.
 * A failure puts the siblings back. The renames are written to
 * {@value #JOURNAL} before they happen, so a run that was killed is undone by
 * the next {@code cache apply} before it plans anything.
 *
 * <p>Not reshaped here: {@code units} (always this home's own) and
 * directories a manifest declares with {@code [[cache.dir]]}. For
 * {@code repos} one move is made (MRC-21, #504): a repository this home
 * holds as a link is given a checkout of its own when its description says
 * {@code shared} or {@code private} ({@link Action#PROVISION_CHECKOUT}).
 * Nothing is removed by that. A checkout the home already holds is moved by
 * the repository verbs, never by removing a tree.
 */
public final class CacheReshaper {

    /** Home-relative path of the write-ahead journal of a class being moved. */
    public static final String JOURNAL = "cache/reshape-journal.json";

    private static final String ASIDE = ".reshape-aside-";
    private static final int TEXT_LIMIT = 8 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicLong NONCE = new AtomicLong();

    /**
     * The order classes are planned, listed and reshaped in: a class after
     * the classes its provisioning needs (MRC-21 #504, MAN-8).
     *
     * <p>A backend of {@code uv-tools} or {@code npm} runs the bundled
     * package managers out of {@code pm/}, and a skill-script installer may
     * write {@code tools/}; each is refused while that class is still a link
     * ({@link CacheGuard}). In declaration order {@code pm} came after them,
     * so a home whose links had to go (its parent moved) failed on its first
     * apply with a remedy naming the apply itself, and succeeded on the
     * second. The plan is in this order too, so a dry run lists what runs.
     */
    static final List<CacheClass> APPLY_ORDER = List.of(CacheClass.PM, CacheClass.TOOLS,
            CacheClass.SKILL_SCRIPT, CacheClass.UV_TOOLS, CacheClass.NPM, CacheClass.UNITS,
            CacheClass.REPOS);

    static {
        if (!new java.util.HashSet<>(APPLY_ORDER).equals(java.util.EnumSet.allOf(CacheClass.class))
                || APPLY_ORDER.size() != CacheClass.values().length) {
            throw new IllegalStateException("APPLY_ORDER must name every cache class once");
        }
    }

    /** Removes a tree that was set aside. Replaced by tests that make it fail. */
    @FunctionalInterface
    interface AsideDeleter {
        void delete(Path aside) throws IOException;
    }

    static volatile AsideDeleter asideDeleter = CacheReshaper::deleteTree;

    /** Called before each step runs. Replaced by tests that make one fail. */
    @FunctionalInterface
    interface StepHook {
        void before(Step step) throws IOException;
    }

    static volatile StepHook beforeStep = step -> { };

    private CacheReshaper() {}

    /** What one step does. */
    public enum Action {
        /** Remove a symbolic link at a class tree. Never follows it. */
        REMOVE_LINK(true),
        /** Remove a tree this home holds; the detail says what proved it removable. */
        REMOVE_TREE(true),
        /** Place a symbolic link to the parent home's tree. */
        PLACE_LINK(true),
        /** The class is a link and the parent holds no such tree: nothing is placed. */
        DECLARED_ABSENT(false),
        /** Copy the parent home's tree into this home (copy-on-write where the volume can). */
        COPY_FROM_PARENT(true),
        /** Publish this home's tree as the shared store entry for its key. */
        PUBLISH(true),
        /** Replace this home's tree with a copy of the shared store entry. */
        MATERIALIZE(true),
        /** Leave a tree private under mode shared; the detail says why. */
        KEEP_PRIVATE(false),
        /** Drop this home's reference to a shared store entry; the tree stays. */
        RELEASE(true),
        /** Install a tool with its backend and write its lock row. */
        PROVISION(true),
        /** Replace an entry point whose tree is gone with a cold shim naming the build. */
        COLD_SHIM(true),
        /** Remove an entry point whose tree is gone. */
        REMOVE_BIN(true),
        /**
         * Give this home its own checkout of a mono-repo it held as a link:
         * a git worktree of the primary clone ({@code shared}) or a clone
         * ({@code private}); the target says which (MRC-21 #504, MAN-5).
         */
        PROVISION_CHECKOUT(true),
        /**
         * Keep a copy of an entry point beside it, before a later step removes
         * or replaces it: nothing proves it is the file an install wrote
         * (MRC-21 #504, MAN-2). The target is the copy's home-relative path.
         */
        KEEP_ASIDE(true);

        private final boolean changes;

        Action(boolean changes) {
            this.changes = changes;
        }

        public boolean changes() {
            return changes;
        }

        public String wire() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /**
     * One step of a class's move.
     *
     * @param path        home-relative path the step is about
     * @param detail      why, or what with
     * @param bytesFreed  private bytes the step gives back; null when not measured
     * @param bytesNeeded bytes the step may write, an upper bound (a copy-on-write
     *                    volume needs less); null when unknown (a backend install)
     */
    public record Step(Action action, String path, String detail, Long bytesFreed,
                       Long bytesNeeded, Tool tool, ClassTools.ShareKey share, String target) {
        static Step of(Action action, String path, String detail) {
            return new Step(action, path, detail, null, null, null, null, null);
        }

        Step freed(Long bytes) {
            return new Step(action, path, detail, bytes, bytesNeeded, tool, share, target);
        }

        Step needed(Long bytes) {
            return new Step(action, path, detail, bytesFreed, bytes, tool, share, target);
        }

        Step tool(Tool t) {
            return new Step(action, path, detail, bytesFreed, bytesNeeded, t, share, target);
        }

        Step share(ClassTools.ShareKey key) {
            return new Step(action, path, detail, bytesFreed, bytesNeeded, tool, key, target);
        }

        Step target(String to) {
            return new Step(action, path, detail, bytesFreed, bytesNeeded, tool, share, to);
        }

        /** What a plan prints for the step, and what two plans are compared by. */
        public String line() {
            return action.wire() + " " + path + (target == null ? "" : " -> " + target)
                    + (detail == null ? "" : " (" + detail + ")");
        }
    }

    /**
     * One class's plan.
     *
     * @param from    the shape the home has: the recorded mode, else what the disk shows
     * @param to      the effective mode
     * @param applied what was recorded as applied before this plan, or null
     * @param refusal why the class cannot be moved, or null; a refused class has no steps
     * @param skipped why the class is not reshaped by this command, or null
     * @param record  what a successful apply records for the class
     */
    public record ClassPlan(CacheClass cls, String from, Mode to, Decision decision, Applied applied,
                            List<Step> steps, String refusal, String skipped, List<String> notes,
                            Applied record) {
        /** Whether running this plan would change anything on disk. */
        public boolean changes() {
            return refusal == null && steps.stream().anyMatch(s -> s.action().changes());
        }

        /** Private bytes the plan gives back, over the steps that could be measured. */
        public long bytesFreed() {
            return steps.stream().map(Step::bytesFreed).filter(java.util.Objects::nonNull)
                    .mapToLong(Long::longValue).sum();
        }

        /** False when a step removes or replaces a tree whose private bytes could not be measured. */
        public boolean bytesFreedMeasured() {
            return steps.stream().noneMatch(s -> s.bytesFreed() == null
                    && (s.action() == Action.REMOVE_TREE || s.action() == Action.MATERIALIZE));
        }

        /** Upper bound of the bytes the plan writes, over the steps whose size is known. */
        public long bytesNeeded() {
            return steps.stream().map(Step::bytesNeeded).filter(java.util.Objects::nonNull)
                    .mapToLong(Long::longValue).sum();
        }

        /** False when a step installs with a backend: what that writes is not known beforehand. */
        public boolean bytesNeededKnown() {
            return steps.stream().noneMatch(s -> s.action() == Action.PROVISION);
        }
    }

    public record Plan(Path home, Path parentHome, List<ClassPlan> classes, List<String> problems) {
        public boolean changes() {
            return classes.stream().anyMatch(ClassPlan::changes);
        }

        public boolean refused() {
            return classes.stream().anyMatch(c -> c.refusal() != null);
        }
    }

    /** What happened to one class. */
    public enum Outcome { APPLIED, UNCHANGED, REFUSED, SKIPPED, FAILED, PLANNED;
        public String wire() { return name().toLowerCase(Locale.ROOT); }
    }

    public record ClassResult(ClassPlan plan, Outcome outcome, String error) {}

    /**
     * @param recovered classes an earlier, interrupted apply left half moved,
     *                  put back to their old shape before this run planned
     */
    public record Result(Plan plan, List<ClassResult> classes, boolean dryRun,
                         List<String> recovered) {
        public boolean failed() {
            return classes.stream().anyMatch(c -> c.outcome() == Outcome.FAILED);
        }

        public boolean refused() {
            return classes.stream().anyMatch(c -> c.outcome() == Outcome.REFUSED);
        }
    }

    /**
     * What an apply runs with. Tests replace the provisioner and name a store.
     *
     * @param only        the classes to move; empty means every class
     * @param provisioner installs one tool; the real one is {@link ClassTools#provision}
     * @param shared      the shared store, or null for {@link SharedStore#open()}
     */
    public record Options(Set<CacheClass> only, ClassTools.Provisioner provisioner, SharedStore shared) {
        public static Options defaults() {
            return new Options(Set.of(), ClassTools::provision, null);
        }

        public Options only(Set<CacheClass> classes) {
            return new Options(classes == null ? Set.of() : classes, provisioner, shared);
        }

        public Options provisioner(ClassTools.Provisioner with) {
            return new Options(only, with, shared);
        }

        SharedStore store() {
            return shared != null ? shared : SharedStore.open();
        }
    }

    // ------------------------------------------------------------------ plan

    /** The plan for {@code store} under {@code options}. Reads only. */
    public static Plan plan(SkillStore store, Options options) throws IOException {
        Path home = store.root().toAbsolutePath().normalize();
        CacheResolver resolver = CacheResolver.forHome(store);
        CacheShapeRecord record = CacheShapeRecord.read(store);
        boolean defers = CacheResolver.defersArtifacts(store);
        List<ClassPlan> classes = new ArrayList<>();
        for (CacheClass cls : APPLY_ORDER) {
            boolean named = options.only().contains(cls);
            if (!options.only().isEmpty() && !named) continue;
            classes.add(new Planner(store, home, resolver, record, defers, options, cls, named).plan());
        }
        return new Plan(home, resolver.parentHome(), classes, resolver.problems());
    }

    /**
     * One tree, or entry point, of a home that nothing proves holds only what
     * an install wrote (MRC-23, #508, MAN2-4).
     *
     * @param cls    the class it belongs to
     * @param path   home-relative path of the tree, file or entry point
     * @param reason why it cannot be shown to be what an install produced
     */
    public record Unproven(CacheClass cls, String path, String reason) {}

    /** The classes whose trees an install records ({@link TreeRecord}); the ones {@link #unprovenTrees} reads. */
    public static final List<CacheClass> RECORDED_CLASSES =
            List.of(CacheClass.SKILL_SCRIPT, CacheClass.UV_TOOLS, CacheClass.NPM);

    /**
     * Every tree of a recorded class this home holds as its own (not a link),
     * and every entry point that runs out of one, that removing the home would
     * destroy work in: the same proof {@code cache apply} asks before it
     * removes a tree, without the half that asks whether the lock can rebuild
     * it (a home that is going away is not rebuilt).
     *
     * <p>A tree is proven when the parent home holds the same tree, when it
     * is an unchanged copy of a shared store entry, or when it is file for
     * file what its install recorded. Anything else is listed, naming the
     * first path that differs. Reads only.
     *
     * <p>{@code home close-out} refuses on a non-empty answer, so a teardown
     * ({@code skt ticket close}, {@code skt ticket sweep}) does not delete a
     * hand edit in a cache tree that {@code cache apply} would have refused to
     * delete.
     */
    public static List<Unproven> unprovenTrees(SkillStore store) {
        Path home = store.root().toAbsolutePath().normalize();
        CacheResolver resolver;
        try {
            resolver = CacheResolver.forHome(store);
        } catch (IOException | RuntimeException unreadable) {
            // The record proof needs no description; only the parent's copy does.
            resolver = CacheResolver.builder().build();
        }
        CacheShapeRecord record;
        try {
            record = CacheShapeRecord.read(store);
        } catch (RuntimeException unreadable) {
            record = null;
        }
        List<Unproven> out = new ArrayList<>();
        for (CacheClass cls : RECORDED_CLASSES) {
            try {
                Planner planner = new Planner(store, home, resolver, record, false,
                        Options.defaults(), cls, false);
                out.addAll(planner.unproven());
            } catch (IOException | RuntimeException unreadable) {
                for (String rel : CacheShape.trees(home, cls)) {
                    if (Files.isSymbolicLink(home.resolve(rel))) continue;
                    out.add(new Unproven(cls, rel, "it could not be read ("
                            + unreadable.getMessage() + "), so nothing shows it holds only what an "
                            + "install wrote"));
                }
            }
        }
        return out;
    }

    /** What the disk shows for a class, in one word. */
    public static String observed(SkillStore store, CacheClass cls) {
        Path home = store.root().toAbsolutePath().normalize();
        // MAN-3: repos has no tree to read; what a home holds of each
        // repository is the shape (ReposShape).
        if (cls == CacheClass.REPOS) return ReposShape.observed(ReposShape.of(store));
        List<String> trees = CacheShape.trees(home, cls);
        if (trees.isEmpty()) return "absent";
        long links = trees.stream().filter(rel -> Files.isSymbolicLink(home.resolve(rel))).count();
        if (links == trees.size()) return "link";
        if (links > 0) return "mixed";
        boolean materialized = SharedStore.materialized(home).stream()
                .anyMatch(slot -> slot.key().cacheClass().equals(cls.wire())
                        && slot.outputs().stream().anyMatch(o ->
                                Files.exists(home.resolve(o), LinkOption.NOFOLLOW_LINKS)));
        return materialized ? "shared" : "private";
    }

    /**
     * Whether the home's shape for {@code cls} already answers to {@code mode},
     * decided without planning: from the record when there is one, else from
     * what the disk shows. {@code cache describe} and {@code skt status} ask
     * this; {@code cache apply} always plans.
     */
    public static boolean inSync(SkillStore store, CacheClass cls, Mode mode, Applied applied) {
        if (cls == CacheClass.UNITS) return true;
        // MAN-3: each repository against its own resolution, not the home's
        // layers against a record that named the home's.
        if (cls == CacheClass.REPOS) return ReposShape.inSync(ReposShape.of(store));
        String seen = observed(store, cls);
        if (applied != null) {
            if (applied.mode() != mode) return false;
            // A link the record does not know about is a shape nobody applied.
            return !(mode != Mode.LINK && ("link".equals(seen) || "mixed".equals(seen)));
        }
        return switch (seen) {
            case "absent" -> true;
            case "link", "mixed" -> mode == Mode.LINK;
            case "shared" -> mode == Mode.SHARED;
            default -> mode == Mode.PRIVATE || mode == Mode.LAZY
                    || (mode == Mode.SHARED && !ClassTools.hasBackend(cls));
        };
    }

    private static final class Planner {
        private final SkillStore store;
        private final Path home;
        private final CacheResolver resolver;
        private final Applied applied;
        private final boolean defers;
        private final Options options;
        private final CacheClass cls;
        private final boolean named;
        private final Decision decision;
        private final Path parent;
        private final List<Step> steps = new ArrayList<>();
        private final List<String> notes = new ArrayList<>();
        private List<Tool> tools = List.of();
        private List<SharedStore.HomeSlot> slots = List.of();

        Planner(SkillStore store, Path home, CacheResolver resolver, CacheShapeRecord record,
                boolean defers, Options options, CacheClass cls, boolean named) {
            this.store = store;
            this.home = home;
            this.resolver = resolver;
            this.applied = record == null ? null : record.get(cls);
            this.defers = defers;
            this.options = options;
            this.cls = cls;
            this.named = named;
            this.decision = resolver.resolve(cls);
            this.parent = resolver.parentHome() == null ? null
                    : resolver.parentHome().toAbsolutePath().normalize();
        }

        ClassPlan plan() throws IOException {
            String from = applied != null ? applied.modeWire() : observed(store, cls);
            Mode to = decision.mode();
            if (cls == CacheClass.UNITS) {
                return done(from, to, null, "the unit store is always this home's own; it has no "
                        + "other shape", null);
            }
            if (cls == CacheClass.REPOS) return planRepos();
            if (to == Mode.LINK && parent == null) {
                return done(from, to, "link names the parent home's copy and this home has no "
                        + "parent home", null, null);
            }
            tools = ClassTools.of(store, cls);
            slots = SharedStore.materialized(home).stream()
                    .filter(slot -> slot.key().cacheClass().equals(cls.wire())).toList();
            String refusal;
            Applied record = Applied.of(to, decision.layer().wire(), "cache apply");
            switch (to) {
                case LINK -> {
                    List<String> placed = new ArrayList<>();
                    List<String> absent = new ArrayList<>();
                    refusal = toLink(placed, absent);
                    record = record.withLinks(placed.stream().sorted().toList(),
                            absent.stream().sorted().toList());
                }
                case NONE -> refusal = toAbsent(false);
                case LAZY -> refusal = toAbsent(true);
                case SHARED -> {
                    if (ClassTools.hasBackend(cls)) {
                        List<String> kept = new ArrayList<>();
                        refusal = toShared(kept);
                        record = record.withKeptPrivate(kept.stream().sorted().toList());
                    } else {
                        notes.add(cls == CacheClass.PM
                                ? "shared does nothing for pm: it stays this home's own"
                                : "tools has no build of its own: what a skill-script installer "
                                        + "writes there is shared with that script's entry");
                        refusal = toPrivate();
                    }
                }
                default -> refusal = toPrivate();
            }
            if (refusal != null) return done(from, to, refusal, null, null);
            return done(from, to, null, null, record);
        }

        /**
         * The {@code repos} class (MRC-21 #504, MAN-3 and MAN-5).
         *
         * <p>One move is made here: a repository this home holds as a LINK,
         * whose description now says {@code shared} or {@code private}, is
         * given a checkout of its own, exactly as {@code home clone} would
         * have given it one ({@link ProvisionHomeCheckout}). A link holds no
         * bytes, so nothing is removed and there is nothing to prove.
         *
         * <p>Every other difference would remove or replace a checkout, and a
         * checkout is a git repository with branches and unpushed commits:
         * that stays with the repository verbs, which check them
         * ({@code repo release}). Such a repository is named in a note with
         * the commands that do it.
         */
        private ClassPlan planRepos() {
            List<ReposShape.Held> held = ReposShape.of(store);
            Decision classDecision = ReposShape.decision(decision, held);
            String from = ReposShape.observed(held);
            Mode to = classDecision.mode();
            // What each repository will be held as once the steps below ran:
            // the record states that, never a mode one of them is not in (R3).
            List<ReposShape.Held> after = new ArrayList<>();
            for (ReposShape.Held each : held) {
                boolean moves = !each.answers() && each.applicable() && parent != null;
                after.add(moves ? new ReposShape.Held(each.repo(), each.holding(), each.decision(),
                        each.decision().mode()) : each);
            }
            for (ReposShape.Held each : held) {
                if (each.answers()) continue;
                if (!each.applicable()) {
                    notes.add(ReposShape.unmovedNote(store, each));
                    continue;
                }
                if (parent == null) {
                    notes.add(ReposShape.noParentNote(each.repo()));
                    continue;
                }
                steps.add(Step.of(Action.PROVISION_CHECKOUT, MonoRepos.DIR + "/" + each.repo(),
                        "this home reads its parent's checkout through a link; it is given "
                                + (each.decision().mode() == Mode.SHARED
                                        ? "a git worktree of the primary clone"
                                        : "a clone of its own")
                                + " (" + each.decision().layer().wire() + ": " + each.decision().source() + ")")
                        .target(each.decision().mode().wire()));
            }
            if (steps.isEmpty()) {
                String why = "a mono-repo checkout is a git repository: cache apply gives a home "
                        + "that links to its parent's checkout one of its own, and moves no other "
                        + "checkout. Removing or replacing one is done by the repository and home "
                        + "sync verbs, which check its branches and unpushed commits"
                        + (notes.isEmpty() ? "" : ". " + String.join(". ", notes));
                // Asked for by name, it is a refusal; in a whole-home apply it
                // is simply not this command's class.
                return new ClassPlan(cls, from, to, classDecision, applied, List.of(),
                        named ? why : null, named ? null : why, List.copyOf(notes), null);
            }
            return new ClassPlan(cls, from, to, classDecision, applied, List.copyOf(steps), null, null,
                    List.copyOf(notes), ReposShape.applied(after, "cache apply"));
        }

        private ClassPlan done(String from, Mode to, String refusal, String skipped, Applied record) {
            return new ClassPlan(cls, from, to, decision, applied,
                    refusal != null || skipped != null ? List.of() : List.copyOf(steps),
                    refusal, skipped, List.copyOf(notes), record);
        }

        private List<String> trees() {
            return CacheShape.trees(home, cls);
        }

        private boolean isLink(String rel) {
            return Files.isSymbolicLink(home.resolve(rel));
        }

        private Long privateBytes(String rel) {
            return DiskProbe.measure(home.resolve(rel)).privateBytes();
        }

        private long apparentBytes(Path path) {
            return DiskProbe.measure(path).apparentBytes();
        }

        // ---------------------------------------------------------- to link

        private String toLink(List<String> placed, List<String> absent) throws IOException {
            Set<String> wanted = new TreeSet<>(CacheShape.trees(parent, cls));
            Set<String> seen = new LinkedHashSet<>();
            List<Step> removals = new ArrayList<>();
            for (String rel : trees()) {
                seen.add(rel);
                Path target = parent.resolve(rel);
                boolean parentHolds = wanted.contains(rel);
                if (isLink(rel)) {
                    if (linkNames(home.resolve(rel), target) && parentHolds) {
                        placed.add(rel);
                        continue;
                    }
                    removals.add(Step.of(Action.REMOVE_LINK, rel,
                            parentHolds ? "it does not name the parent home's " + rel
                                    : "the parent home holds no " + rel));
                } else {
                    Proof proof = proveRemovable(rel);
                    if (proof.reason() != null) {
                        return rel + " would be lost: " + proof.reason() + ". Nothing was changed. "
                                + "To keep this home's copy: " + CacheGuard.setCommand(store, cls, Mode.PRIVATE);
                    }
                    removals.add(Step.of(Action.REMOVE_TREE, rel, proof.proved()).freed(privateBytes(rel)));
                    releases(rel);
                }
                if (parentHolds) {
                    removals.add(Step.of(Action.PLACE_LINK, rel, null).target(target.toString()));
                    placed.add(rel);
                } else {
                    removals.add(Step.of(Action.DECLARED_ABSENT, rel, "declared a link; the parent "
                            + "home holds no such tree, so nothing is linked"));
                    absent.add(rel);
                    coldShims(rel, "it runs out of $SKILL_MANAGER_HOME/" + rel + ", which this "
                            + "home links to its parent and the parent does not hold", removals);
                }
            }
            steps.addAll(0, removals);
            for (String rel : wanted) {
                if (seen.contains(rel)) continue;
                steps.add(Step.of(Action.PLACE_LINK, rel, null).target(parent.resolve(rel).toString()));
                placed.add(rel);
            }
            if (wanted.isEmpty() && seen.isEmpty()) {
                for (String pattern : cls.paths()) {
                    steps.add(Step.of(Action.DECLARED_ABSENT, pattern, "declared a link; the parent "
                            + "home holds no such tree, so nothing is linked"));
                    absent.add(pattern);
                }
            }
            return null;
        }

        private static boolean linkNames(Path link, Path expected) {
            try {
                Path target = Files.readSymbolicLink(link);
                if (!target.isAbsolute()) target = link.getParent().resolve(target);
                target = target.normalize();
                return target.equals(expected) || real(target).equals(real(expected));
            } catch (IOException unreadable) {
                return false;
            }
        }

        // ------------------------------------------------- to lazy and none

        private String toAbsent(boolean lazy) throws IOException {
            // A lazy class that holds a tree was provisioned by its first use
            // (or carried by the clone that made the home): that is the lazy
            // shape, not a difference. Only a class that was last shaped to
            // another mode is emptied.
            boolean keepBuilt = lazy && (applied == null || applied.mode() == Mode.LAZY);
            for (String rel : trees()) {
                if (isLink(rel)) {
                    steps.add(Step.of(Action.REMOVE_LINK, rel, "the class is "
                            + (lazy ? "lazy" : "none") + " in this home, not a link"));
                } else if (keepBuilt) {
                    notes.add(rel + " is present: a lazy class keeps what its first use built");
                    continue;
                } else {
                    Proof proof = proveRemovable(rel);
                    if (proof.reason() != null) {
                        return rel + " would be lost: " + proof.reason() + ". Nothing was changed. "
                                + "To keep this home's copy: " + CacheGuard.setCommand(store, cls, Mode.PRIVATE);
                    }
                    steps.add(Step.of(Action.REMOVE_TREE, rel, proof.proved()).freed(privateBytes(rel)));
                    releases(rel);
                }
                if (lazy) {
                    coldShims(rel, "it runs out of $SKILL_MANAGER_HOME/" + rel + ", which stays "
                            + "unbuilt until `skill-manager build` is run for it", steps);
                } else {
                    for (String bin : ClassTools.binsInto(store, rel)) {
                        keepUnproven("bin/cli/" + bin, steps);
                        steps.add(Step.of(Action.REMOVE_BIN, "bin/cli/" + bin, "it runs out of " + rel));
                    }
                }
            }
            return null;
        }

        /** Cold shims for the entry points that run out of {@code rel}, where the DAG can name one. */
        private void coldShims(String rel, String why, List<Step> into) {
            List<String> bins = ClassTools.binsInto(store, rel);
            if (bins.isEmpty()) return;
            Map<String, String> ids = artifactIdsByOutput();
            for (String bin : bins) {
                String id = ids.get("bin/cli/" + bin);
                if (id == null) {
                    for (Tool tool : tools) {
                        if (bin.equals(tool.binary())) id = ArtifactIds.cliShim(tool.backend(), tool.tool());
                    }
                }
                if (id == null) {
                    notes.add("bin/cli/" + bin + " runs out of " + rel + " and no artifact names "
                            + "it, so it is left as it is");
                    continue;
                }
                keepUnproven("bin/cli/" + bin, into);
                into.add(Step.of(Action.COLD_SHIM, "bin/cli/" + bin, why).target(id));
            }
        }

        /**
         * MRC-21 (#504), MAN-2: proof before delete, for an entry point. The
         * step that follows removes or replaces {@code binRel}. When nothing
         * shows the file is one that can be had again, a copy is kept beside
         * it first, as {@code .<name>.kept-<digest>}: the same place and the
         * same reason as a materialization's kept copy ({@link SharedStore}).
         * The digest makes the name the plan prints the name the run writes,
         * and makes keeping the same bytes twice one copy.
         */
        private void keepUnproven(String binRel, List<Step> into) {
            Path entry = home.resolve(binRel);
            // A link holds no bytes of its own; a cold shim is generated.
            if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) return;
            if (ColdArtifactShim.isCold(entry)) return;
            String unproven = whyEntryPointUnproven(binRel);
            if (unproven == null) return;
            String kept;
            try {
                kept = keptPath(entry, binRel);
            } catch (IOException unreadable) {
                // Unreadable is unprovable and uncopyable: the run fails on it and changes nothing.
                kept = binRel.substring(0, binRel.lastIndexOf('/') + 1) + "."
                        + entry.getFileName() + ".kept-unreadable";
            }
            into.add(Step.of(Action.KEEP_ASIDE, binRel, unproven + "; a copy is kept before it "
                    + "is removed or replaced").target(kept));
        }

        /** Null when {@code binRel} is provably a file that can be had again; else why not. */
        private String whyEntryPointUnproven(String binRel) {
            try {
                // 1. It is what its install (or materialization) recorded.
                String recorded = TreeRecord.whyNot(home, binRel);
                if (recorded == null) return null;
                // 2. The parent home holds the same file, each home's path read as "the home".
                if (parent != null && Files.isRegularFile(parent.resolve(binRel), LinkOption.NOFOLLOW_LINKS)
                        && firstDifference(home.resolve(binRel), spellings(home),
                                parent.resolve(binRel), spellings(parent)) == null) {
                    return null;
                }
                // 3. It is an unchanged copy of the entry point a store entry provides.
                for (SharedStore.HomeSlot slot : slots) {
                    if (slot.store() == null || !slot.outputs().contains(binRel)) continue;
                    Optional<SharedStore.Entry> entry = SharedStore.locate(slot, options.store())
                            .map(SharedStore.Located::entry);
                    if (entry.isEmpty()) continue;
                    Path provided = entry.get().payload().resolve(binRel);
                    if (!Files.isRegularFile(provided, LinkOption.NOFOLLOW_LINKS)) continue;
                    List<String> anchors = new ArrayList<>(entry.get().stagingAnchors());
                    anchors.addAll(entry.get().homeAnchors());
                    if (firstDifference(home.resolve(binRel), spellings(home), provided, anchors) == null) {
                        return null;
                    }
                }
                return TreeRecord.exists(home, binRel) ? recorded
                        : "nothing recorded what " + binRel + " held when it was installed";
            } catch (IOException | RuntimeException unreadable) {
                return binRel + " could not be compared (" + unreadable.getMessage() + ")";
            }
        }

        private Map<String, String> artifactIdsByOutput() {
            Map<String, String> out = new LinkedHashMap<>();
            try {
                for (Artifact artifact : ArtifactIndex.of(store).artifacts()) {
                    for (Artifact.Output output : artifact.outputs()) {
                        if (output.scope() == Artifact.Scope.HOME) out.putIfAbsent(output.path(), artifact.id());
                    }
                }
            } catch (IOException | RuntimeException unreadable) {
                // The lock rows below still name the tools.
            }
            return out;
        }

        /** Release the store references of the slots whose outputs lie under {@code rel}. */
        private void releases(String rel) {
            for (SharedStore.HomeSlot slot : slots) {
                boolean under = slot.outputs().stream()
                        .anyMatch(o -> o.equals(rel) || o.startsWith(rel + "/"));
                if (under) {
                    steps.add(Step.of(Action.RELEASE, slot.key().cacheClass() + "/" + slot.slot(),
                            "the tree is removed; entry " + shortKey(slot.key()) + " is no longer "
                                    + "referenced by this home"));
                }
            }
        }

        // ------------------------------------------------------- to private

        private String toPrivate() throws IOException {
            boolean removedLink = false;
            for (String rel : trees()) {
                if (!isLink(rel)) continue;
                removedLink = true;
                steps.add(Step.of(Action.REMOVE_LINK, rel, "the class is " + decision.mode().wire()
                        + " in this home, not a link"));
                if (!ClassTools.hasBackend(cls)) {
                    Path target = linkTarget(home.resolve(rel));
                    if (target != null && Files.exists(target)) {
                        steps.add(Step.of(Action.COPY_FROM_PARENT, rel, "a copy this home owns")
                                .target(target.toString()).needed(apparentBytes(target)));
                    } else {
                        notes.add(rel + " linked to nothing; " + (cls == CacheClass.PM
                                ? "the bundled package managers are downloaded on first use"
                                : "it is written by the installers that use it"));
                    }
                }
            }
            if (!ClassTools.hasBackend(cls)) return null;
            for (SharedStore.HomeSlot slot : slots) {
                boolean stands = slot.outputs().stream().anyMatch(o -> realIn(o));
                if (!stands) continue;
                steps.add(Step.of(Action.RELEASE, slot.key().cacheClass() + "/" + slot.slot(),
                        "the tree stays and is this home's own; entry " + shortKey(slot.key())
                                + " is no longer referenced by this home"));
            }
            provisionMissing(removedLink);
            return null;
        }

        /** {@code PROVISION} for each declared tool this home will not hold once links are gone. */
        private void provisionMissing(boolean removedLink) {
            boolean deferred = decision.layer() == Layer.DEFAULT && defers;
            for (Tool tool : tools) {
                if (holds(tool)) continue;
                if (tool.dep() == null) {
                    notes.add(tool.id() + " is in cli-lock.toml and no installed unit declares it; "
                            + "it is not provisioned");
                    continue;
                }
                boolean wasLinked = tool.trees().stream().anyMatch(this::underLink);
                if (!wasLinked && deferred) {
                    notes.add(tool.id() + " is not built; this home defers unbuilt artifacts (no "
                            + "layer names " + cls.wire() + " and the home's tier builds on "
                            + "demand), so it is left for `skill-manager build`");
                    continue;
                }
                steps.add(Step.of(Action.PROVISION, tool.trees().get(0),
                        "install " + tool.id() + " with the " + tool.backend() + " backend"
                                + (decision.mode() == Mode.SHARED ? ", which takes the shared store" : ""))
                        .tool(tool));
            }
        }

        /**
         * Whether this home holds the tool itself. A skill-script installer
         * need not build a tree under {@code cache/}: one that wrote only its
         * entry point is held when that entry point is a real one.
         */
        private boolean holds(Tool tool) {
            if (tool.trees().stream().allMatch(this::realIn)) return true;
            boolean anyTree = tool.trees().stream()
                    .anyMatch(t -> Files.exists(home.resolve(t), LinkOption.NOFOLLOW_LINKS));
            if (cls != CacheClass.SKILL_SCRIPT || anyTree || tool.binary() == null) return false;
            Path shim = store.cliBinDir().resolve(tool.binary());
            return Files.isRegularFile(shim, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(shim)
                    && !ColdArtifactShim.isCold(shim);
        }

        /** Whether {@code rel} exists and is not reached through a class tree that is a link. */
        private boolean realIn(String rel) {
            return Files.exists(home.resolve(rel), LinkOption.NOFOLLOW_LINKS) && !underLink(rel);
        }

        private boolean underLink(String rel) {
            String tree = CacheShape.treeOf(rel);
            return tree != null && Files.isSymbolicLink(home.resolve(tree));
        }

        // -------------------------------------------------------- to shared

        private String toShared(List<String> kept) throws IOException {
            SharedStore shared = options.store();
            boolean removedLink = false;
            for (String rel : trees()) {
                if (!isLink(rel)) continue;
                removedLink = true;
                steps.add(Step.of(Action.REMOVE_LINK, rel, "the class is shared in this home, not a link"));
            }
            Set<String> claimed = new LinkedHashSet<>();
            for (Tool tool : tools) {
                claimed.addAll(tool.trees());
                List<String> present = tool.trees().stream().filter(this::realIn).toList();
                if (present.isEmpty()) continue;
                String where = present.get(0);
                Optional<SharedStore.HomeSlot> held = slots.stream()
                        .filter(slot -> slot.slot().equals(tool.slot())).findFirst();
                if (held.isPresent() && held.get().outputs().stream().anyMatch(this::realIn)) {
                    // Already a copy of a store entry. MRC-17 (#496): of the
                    // entry its inputs name NOW, or the plan says which it is
                    // a copy of. Matching the slot by name alone reported a
                    // copy of an older entry as the class being in sync.
                    SharedStore.Key now = ClassTools.keyNow(store, tool);
                    if (now != null && !now.equals(held.get().key())) {
                        keep(kept, where, "it is a copy of shared store entry "
                                + shortKey(held.get().key()) + ", and this home's inputs for "
                                + tool.id() + " now name entry " + shortKey(now) + "; the copy "
                                + "is stale and is left as it is. `skill-manager build` rebuilds it");
                    }
                    continue;
                }
                ClassTools.ShareKey key;
                try {
                    key = ClassTools.shareKey(store, tool);
                } catch (ClassTools.Unshareable cannot) {
                    keep(kept, where, cannot.getMessage());
                    continue;
                }
                List<String> outputs = outputsOf(tool, present);
                Optional<SharedStore.Entry> entry = shared.find(key.key());
                if (entry.isEmpty()) {
                    // MRC-17 (#496): the key is derived from the inputs alone,
                    // and every home with those inputs takes the entry without
                    // running an install. So only a tree that is what the
                    // install wrote may become it.
                    String changed = whyNotAsInstalled(tool);
                    if (changed != null) {
                        keep(kept, where, changed + "; it is not published as shared store entry "
                                + shortKey(key.key()) + " and stays this home's own. To share "
                                + "it, rebuild it (`skill-manager build`) and run cache apply again");
                        continue;
                    }
                    long apparent = 0;
                    for (String output : outputs) apparent += apparentBytes(home.resolve(output));
                    steps.add(Step.of(Action.PUBLISH, where, "no entry " + shortKey(key.key())
                            + " exists; this home's tree becomes it").tool(tool).share(key)
                            .target(String.join(",", outputs)).needed(apparent));
                    // The entry is published from this home's own entry point,
                    // and the copy placed back is that file: nothing is lost.
                    steps.add(materializeStep(where, key, tool, outputs,
                            "the entry just published; this home's blocks are shared with it"));
                    continue;
                }
                String differs = differsFromEntry(entry.get(), outputs);
                if (differs != null) {
                    keep(kept, where, "it differs from shared store entry " + shortKey(key.key())
                            + " at " + differs + "; the tree is kept as it is. To take the "
                            + "store's copy, remove " + where + " and run cache apply again");
                    continue;
                }
                // MAN-2: the entry's own entry point replaces this home's, which
                // the comparison above did not read (it differs by construction).
                for (String output : entry.get().outputs()) {
                    if (CacheShape.treeOf(output) == null) keepUnproven(output, steps);
                }
                steps.add(materializeStep(where, key, tool, entry.get().outputs(),
                        "its contents match entry " + shortKey(key.key())));
            }
            for (String rel : trees()) {
                if (isLink(rel)) continue;
                for (String stray : ClassTools.unattributed(store, cls, rel, tools)) {
                    keep(kept, stray, "no cli-lock.toml row names it, so it has no store key");
                }
            }
            provisionMissing(removedLink);
            return null;
        }

        private void keep(List<String> kept, String path, String reason) {
            steps.add(Step.of(Action.KEEP_PRIVATE, path, reason));
            kept.add(path + ": " + reason);
        }

        private Step materializeStep(String where, ClassTools.ShareKey key, Tool tool,
                                     List<String> outputs, String detail) {
            Long freed = null;
            boolean any = false;
            for (String output : outputs) {
                Long own = DiskProbe.measure(home.resolve(output)).privateBytes();
                if (own == null) {
                    freed = null;
                    any = false;
                    break;
                }
                freed = (freed == null ? 0 : freed) + own;
                any = true;
            }
            return Step.of(Action.MATERIALIZE, where, detail).tool(tool).share(key)
                    .target(String.join(",", outputs)).freed(any ? freed : null);
        }

        /** The home-relative outputs an entry published from this tool's tree provides. */
        private List<String> outputsOf(Tool tool, List<String> present) {
            List<String> outputs = new ArrayList<>(present);
            if (cls == CacheClass.SKILL_SCRIPT && tool.binary() != null) {
                Path shim = store.cliBinDir().resolve(tool.binary());
                // The script's own shim is part of what it built. A link is
                // made per home and is not.
                if (Files.isRegularFile(shim, LinkOption.NOFOLLOW_LINKS)) {
                    outputs.add(home.relativize(shim.toAbsolutePath().normalize()).toString()
                            .replace('\\', '/'));
                }
            }
            outputs.sort(null);
            return outputs;
        }

        private String differsFromEntry(SharedStore.Entry entry, List<String> outputs) throws IOException {
            if (!new TreeSet<>(entry.outputs()).equals(new TreeSet<>(outputs))) {
                return "its outputs (" + entry.outputs() + " in the entry, " + outputs + " here)";
            }
            List<String> entryAnchors = new ArrayList<>(entry.stagingAnchors());
            entryAnchors.addAll(entry.homeAnchors());
            for (String output : outputs) {
                // An entry point under bin/cli is written again by every
                // materialization, for the home it lands in, so this home's
                // differs from the entry's by construction. What may not be
                // lost is the tree.
                if (CacheShape.treeOf(output) == null) continue;
                String difference = firstDifference(home.resolve(output), spellings(home),
                        entry.payload().resolve(output), entryAnchors);
                if (difference != null) return output + (difference.isEmpty() ? "" : "/" + difference);
            }
            return null;
        }

        // ------------------------------------------------------------ proof

        private record Proof(String proved, String reason) {}

        /** {@link CacheReshaper#unprovenTrees} for this class. */
        List<Unproven> unproven() throws IOException {
            tools = ClassTools.of(store, cls);
            slots = SharedStore.materialized(home).stream()
                    .filter(slot -> slot.key().cacheClass().equals(cls.wire())).toList();
            List<Unproven> out = new ArrayList<>();
            for (String rel : trees()) {
                if (isLink(rel)) continue;
                // A directory a home scaffolds and nothing wrote into (no file,
                // no link anywhere under it) holds nothing to lose.
                if (holdsNoFile(home.resolve(rel))) continue;
                Proof proof = proveRemovable(rel, false);
                if (proof.reason() != null) out.add(new Unproven(cls, rel, proof.reason()));
                for (String bin : ClassTools.binsInto(store, rel)) {
                    String binRel = "bin/cli/" + bin;
                    Path entry = home.resolve(binRel);
                    if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) continue;
                    if (ColdArtifactShim.isCold(entry)) continue;
                    String why = whyEntryPointUnproven(binRel);
                    if (why != null) out.add(new Unproven(cls, binRel, why));
                }
            }
            return out;
        }

        private Proof proveRemovable(String rel) throws IOException {
            return proveRemovable(rel, true);
        }

        private static boolean holdsNoFile(Path tree) throws IOException {
            if (!Files.isDirectory(tree, LinkOption.NOFOLLOW_LINKS)) return false;
            try (Stream<Path> walk = Files.walk(tree)) {
                return walk.allMatch(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS));
            }
        }

        /**
         * @param rebuildable also ask that the lock can rebuild the tree: a
         *     reshape that removes it may need it again; a home being removed
         *     does not
         */
        private Proof proveRemovable(String rel, boolean rebuildable) throws IOException {
            List<String> why = new ArrayList<>();
            if (parent == null) {
                why.add("this home has no parent home to hold a copy");
            } else if (!Files.exists(parent.resolve(rel))) {
                why.add("the parent home holds no " + rel);
            } else {
                String difference = firstDifference(home.resolve(rel), spellings(home),
                        parent.resolve(rel), spellings(parent));
                if (difference == null) {
                    return new Proof("the parent home holds the same tree", null);
                }
                why.add("the parent home's " + rel + " differs at "
                        + (difference.isEmpty() ? "the tree itself" : difference));
            }
            if (!ClassTools.hasBackend(cls)) {
                return new Proof(null, String.join("; ", why) + "; and nothing records how to "
                        + "rebuild " + cls.wire());
            }
            List<String> stray = ClassTools.unattributed(store, cls, rel, tools);
            if (!stray.isEmpty()) {
                why.add("no cli-lock.toml row accounts for " + String.join(", ", stray));
                return new Proof(null, String.join("; ", why));
            }
            boolean any = false;
            boolean allFromStore = true;
            for (Tool tool : tools) {
                boolean under = tool.trees().stream().anyMatch(t -> t.equals(rel) || t.startsWith(rel + "/"));
                if (!under || tool.trees().stream().noneMatch(this::realIn)) continue;
                any = true;
                String notFromStore = whyNotAStoreCopy(tool);
                if (notFromStore == null) continue;
                allFromStore = false;
                String notReproducible = rebuildable ? ClassTools.whyNotReproducible(store, tool) : null;
                if (notReproducible != null) {
                    why.add(notReproducible);
                    return new Proof(null, String.join("; ", why));
                }
                // MRC-17 (#496): the lock's fingerprint is over the install's
                // inputs. That they are unchanged does not say the tree is:
                // only the record of what the install wrote does.
                String changed = whyNotAsInstalled(tool);
                if (changed != null) {
                    why.add(changed);
                    return new Proof(null, String.join("; ", why));
                }
            }
            if (!any) {
                why.add("no cli-lock.toml row accounts for " + rel);
                return new Proof(null, String.join("; ", why));
            }
            return new Proof(allFromStore ? "it is an unchanged copy of a shared store entry"
                    : "it is file for file what its install recorded, and cli-lock.toml "
                            + "reproduces it (`skill-manager build`)", null);
        }

        /** Null when every recorded tree of {@code tool} holds exactly what its install wrote. */
        private String whyNotAsInstalled(Tool tool) throws IOException {
            for (String root : ClassTools.recordRoots(tool)) {
                if (!Files.exists(home.resolve(root), LinkOption.NOFOLLOW_LINKS)) continue;
                String why = TreeRecord.whyNot(home, root);
                if (why != null) return why;
            }
            return null;
        }

        /** Null when the tool's tree is an unchanged copy of an entry the store still holds. */
        private String whyNotAStoreCopy(Tool tool) throws IOException {
            Optional<SharedStore.HomeSlot> held = slots.stream()
                    .filter(slot -> slot.slot().equals(tool.slot())).findFirst();
            if (held.isEmpty() || held.get().store() == null) return "not taken from the store";
            Optional<SharedStore.Entry> entry = SharedStore.locate(held.get(), options.store())
                    .map(SharedStore.Located::entry);
            if (entry.isEmpty()) return "its store entry is gone";
            List<String> anchors = new ArrayList<>(entry.get().stagingAnchors());
            anchors.addAll(entry.get().homeAnchors());
            for (String output : held.get().outputs()) {
                if (CacheShape.treeOf(output) == null) continue; // a bin/cli shim, re-anchored per home
                if (firstDifference(home.resolve(output), spellings(home),
                        entry.get().payload().resolve(output), anchors) != null) {
                    return "it was changed since it was copied from the store";
                }
            }
            return null;
        }
    }

    // ----------------------------------------------------------------- apply

    /**
     * Plan, then run the plan class by class. With {@code dryRun} nothing is
     * run and every class that would change is {@link Outcome#PLANNED}.
     */
    public static Result apply(SkillStore store, Options options, boolean dryRun) throws IOException {
        // One writer per home, as every command that moves a home's trees is.
        try (HomeLock ignored = dryRun
                ? HomeLock.acquireWithoutCreating(store.root(), "cache apply --dry-run")
                : HomeLock.acquire(store.root(), "cache apply")) {
            return applyLocked(store, options, dryRun);
        }
    }

    private static Result applyLocked(SkillStore store, Options options, boolean dryRun)
            throws IOException {
        List<String> recovered = dryRun ? pendingRecovery(store) : recover(store);
        Plan plan = plan(store, options);
        List<ClassResult> results = new ArrayList<>();
        CacheShapeRecord record = CacheShapeRecord.read(store);
        for (ClassPlan each : plan.classes()) {
            if (each.skipped() != null) {
                results.add(new ClassResult(each, Outcome.SKIPPED, null));
                continue;
            }
            if (each.refusal() != null) {
                results.add(new ClassResult(each, Outcome.REFUSED, null));
                continue;
            }
            boolean recordMoves = !each.record().sameShape(each.applied());
            if (dryRun) {
                results.add(new ClassResult(each,
                        each.changes() ? Outcome.PLANNED : Outcome.UNCHANGED, null));
                continue;
            }
            if (!each.changes()) {
                if (recordMoves) record.with(each.cls(), each.record()).write(store);
                results.add(new ClassResult(each, Outcome.UNCHANGED, null));
                continue;
            }
            try {
                run(store, each, options);
                record.with(each.cls(), recorded(store, each)).write(store);
                results.add(new ClassResult(each, Outcome.APPLIED, null));
            } catch (IOException | RuntimeException failed) {
                if (failed instanceof PartialApply) restateRepos(store, record);
                results.add(new ClassResult(each, Outcome.FAILED, failed.getMessage()));
            }
        }
        return new Result(plan, results, dryRun, recovered);
    }

    /**
     * The record to write for a class that applied. For {@code repos}, read
     * back from what the home holds (R3): each repository is moved by its own
     * resolution, so only the holdings say what the class now is.
     */
    private static Applied recorded(SkillStore store, ClassPlan plan) {
        if (plan.cls() != CacheClass.REPOS) return plan.record();
        Applied held = ReposShape.applied(ReposShape.of(store), "cache apply");
        return held != null ? held : plan.record();
    }

    /**
     * After a {@code repos} apply that failed part-way (R4): a repository
     * given its checkout before the failure keeps it, so the record is
     * restated from the holdings rather than left naming the old shape.
     */
    private static void restateRepos(SkillStore store, CacheShapeRecord record) {
        try {
            Applied held = ReposShape.applied(ReposShape.of(store), "cache apply");
            if (held != null && !held.sameShape(record.get(CacheClass.REPOS))) {
                record.with(CacheClass.REPOS, held).write(store);
            }
        } catch (IOException | RuntimeException unrecorded) {
            // cache describe reads the holdings; the record is restated by the next apply.
        }
    }

    /**
     * Before any {@code provision-checkout} step runs: every repository the
     * class moves is still a link, the parent home holds it with a readable
     * checkout (or as its project), and nothing is at its {@code repos/<name>}. A refusal here changes nothing, so the
     * common failure (something already at one of the directories) leaves
     * every repository linking, not the first ones moved (R4).
     */
    private static void preflightCheckouts(SkillStore store, List<Step> steps) throws IOException {
        for (Step step : steps) {
            if (step.action() != Action.PROVISION_CHECKOUT) continue;
            String repo = step.path().substring(step.path().lastIndexOf('/') + 1);
            Path parentRoot = CacheResolver.parentHome(store);
            if (parentRoot == null) {
                throw new IOException("this home has no parent home to provision " + repo + " from");
            }
            if (MonoRepos.holding(store, repo) != MonoRepos.Holding.LINK) {
                throw new IOException(repo + " is no longer held as a link");
            }
            // What ProvisionHomeCheckout.provision reads (second review, F2):
            // the parent holds the repository, and a checkout of it with its
            // manifest is there to read (the project checkout aside, which
            // provision states without reading a checkout).
            SkillStore parent = new SkillStore(parentRoot);
            MonoRepos.Holding parentHolds = MonoRepos.holding(parent, repo);
            if (parentHolds == MonoRepos.Holding.NONE || MonoRepos.record(parent, repo).isEmpty()) {
                throw new IOException("the parent home " + parentRoot + " does not hold mono-repo '" + repo
                        + "'; there is nothing to provision from. Nothing was moved");
            }
            if (parentHolds != MonoRepos.Holding.PROJECT) {
                Path source = MonoRepos.checkout(parent, repo).orElse(null);
                if (source == null || !Files.isReadable(source.resolve(
                        dev.skillmanager.model.MonoRepoParser.FILENAME))) {
                    throw new IOException("the parent home " + parentRoot + " has no readable checkout of '"
                            + repo + "' to provision from. Nothing was moved");
                }
            }
            dev.skillmanager.store.ProvisionHomeCheckout.requireAbsentOrEmpty(
                    MonoRepos.homeCheckout(store, repo), repo);
        }
    }

    /** Run one class's steps; on any failure the class is put back as it was. */
    private static void run(SkillStore store, ClassPlan plan, Options options) throws IOException {
        Path home = store.root().toAbsolutePath().normalize();
        Transaction txn = new Transaction(home, plan.cls());
        List<Step> releases = new ArrayList<>();
        List<String> keptAside = new ArrayList<>();
        List<String> removedBins = new ArrayList<>();
        List<String> removedTrees = new ArrayList<>();
        List<Tool> materializedTools = new ArrayList<>();
        List<String> checkoutsGiven = new ArrayList<>();
        try {
            preflightCheckouts(store, plan.steps());
            boolean provisioning = false;
            for (Step step : plan.steps()) {
                Path path = home.resolve(step.path());
                beforeStep.before(step);
                switch (step.action()) {
                    case KEEP_ASIDE -> {
                        // The proof failed at plan time, so the bytes are kept
                        // BEFORE the step that removes or replaces them. A copy,
                        // not a move: the entry point stays until that step, and
                        // a rollback only has to delete the copy.
                        Path kept = home.resolve(step.target());
                        String now = keptPath(path, step.path());
                        if (!now.equals(step.target())) {
                            throw new IOException(step.path() + " changed since the plan was made");
                        }
                        if (!Files.exists(kept, LinkOption.NOFOLLOW_LINKS)) {
                            txn.creating(kept);
                            Files.copy(path, kept, StandardCopyOption.COPY_ATTRIBUTES,
                                    LinkOption.NOFOLLOW_LINKS);
                        }
                        keptAside.add(step.target());
                    }
                    case REMOVE_LINK -> {
                        if (!Files.isSymbolicLink(path)) {
                            throw new IOException(step.path() + " is no longer a link");
                        }
                        txn.aside(path);
                    }
                    case REMOVE_TREE -> {
                        txn.aside(path);
                        removedTrees.add(step.path());
                    }
                    case REMOVE_BIN -> {
                        txn.aside(path);
                        removedBins.add(step.path());
                    }
                    case PLACE_LINK -> {
                        Files.createDirectories(path.getParent());
                        txn.creating(path);
                        Files.createSymbolicLink(path, Path.of(step.target()));
                    }
                    case COPY_FROM_PARENT -> {
                        Path source = Path.of(step.target());
                        Files.createDirectories(path.getParent());
                        txn.creating(path);
                        Fs.copyRecursive(real(source), path);
                        reanchor(path, spellings(parentOf(source, step.path())), home.toString());
                    }
                    case COLD_SHIM -> {
                        txn.snapshot(path);
                        ColdArtifactShim.write(path, step.target(), step.detail());
                        removedBins.add(step.path());
                    }
                    case PUBLISH -> {
                        List<String> outputs = List.of(step.target().split(","));
                        options.store().publish(step.share().key(), home, step.share().facts(),
                                staging -> copyInto(home, staging, outputs));
                    }
                    case MATERIALIZE -> {
                        SharedStore shared = options.store();
                        SharedStore.Entry entry = shared.find(step.share().key()).orElseThrow(() ->
                                new IOException("shared store entry " + step.share().key()
                                        + " is no longer in the store"));
                        for (String output : entry.outputs()) txn.aside(home.resolve(output));
                        txn.materializing(step.tool().cls().wire(), step.tool().slot());
                        shared.materialize(step.share().key(), step.tool().slot(), home);
                        materializedTools.add(step.tool());
                    }
                    case PROVISION -> {
                        if (!provisioning) {
                            // A backend writes bin/cli and the lock as it goes.
                            txn.snapshot(store.cliBinDir());
                            txn.snapshot(home.resolve(CliLock.FILENAME));
                            for (String pattern : plan.cls().paths()) {
                                if (!pattern.endsWith("*")) txn.creating(home.resolve(pattern));
                            }
                            provisioning = true;
                        }
                        for (String tree : step.tool().trees()) txn.creating(home.resolve(tree));
                        options.provisioner().provision(store, step.tool());
                    }
                    case PROVISION_CHECKOUT -> {
                        provisionCheckout(store, step);
                        checkoutsGiven.add(step.path().substring(step.path().lastIndexOf('/') + 1));
                    }
                    case RELEASE -> releases.add(step);
                    case KEEP_PRIVATE, DECLARED_ABSENT -> { }
                }
            }
        } catch (IOException | RuntimeException failed) {
            txn.rollback();
            if (!checkoutsGiven.isEmpty()) throw partialRepos(store, plan, checkoutsGiven, failed);
            throw new IOException(failed.getMessage() + ". " + plan.cls().wire() + " was put back "
                    + "as it was; run cache apply again once that is fixed", failed);
        }
        // MRC-17 (#496): saying "committed" is the last thing that can still
        // be undone, so it is inside the rollback. Before this the journal
        // write sat after the catch: a failure there left the class in its new
        // shape under a journal that said "not committed", the caller reported
        // "put back as it was", and the next apply rolled the new shape back.
        try {
            txn.markCommitted();
        } catch (IOException | RuntimeException failed) {
            txn.rollback();
            if (!checkoutsGiven.isEmpty()) throw partialRepos(store, plan, checkoutsGiven, failed);
            throw new IOException(failed.getMessage() + ". " + plan.cls().wire() + " was put back "
                    + "as it was; run cache apply again once that is fixed", failed);
        }
        // Past here the class is in its new shape, and nothing below may
        // report otherwise. A reference that could not be dropped is a dead
        // one, which `cache store prune` removes.
        for (Step release : releases) {
            int slash = release.path().indexOf('/');
            try {
                SharedStore.release(home, release.path().substring(0, slash),
                        release.path().substring(slash + 1));
            } catch (IOException | RuntimeException leftover) {
                // Not live once the tree is gone or rebuilt; prune drops it.
            }
        }
        for (String removed : removedTrees) {
            try {
                TreeRecord.forgetUnder(home, removed);
            } catch (IOException | RuntimeException leftover) {
                // A record of a tree that is gone vouches for nothing.
            }
        }
        for (String bin : removedBins) {
            try {
                TreeRecord.forget(home, bin);
            } catch (IOException | RuntimeException leftover) {
                // A record of an entry point that is gone vouches for nothing.
            }
        }
        for (String kept : keptAside) {
            dev.skillmanager.util.Log.warn("cache apply: %s held content nothing shows an install "
                    + "can reproduce. It was not deleted: it is at %s. Remove the kept copy once "
                    + "you have what you need from it",
                    kept.replaceFirst("/\\.([^/]+)\\.kept-[^/]*$", "/$1"), home.resolve(kept));
        }
        for (Tool tool : materializedTools) {
            // The entry point the materialization wrote for this home.
            ClassTools.recordEntryPoint(store, tool.binary(), "materialize");
            for (String root : ClassTools.recordRoots(tool)) {
                try {
                    TreeRecord.record(home, root, "materialize");
                } catch (IOException | RuntimeException unrecorded) {
                    dev.skillmanager.util.Log.warn("cache apply: could not record what %s holds "
                            + "(%s); it will not be removed or published until it is rebuilt",
                            root, unrecorded.getMessage());
                }
            }
        }
        List<String> leftover = txn.discardAsides();
        if (!leftover.isEmpty()) {
            dev.skillmanager.util.Log.warn("cache apply: %s is in its new shape, and the old "
                    + "copies set aside could not be removed: %s. The next cache apply removes "
                    + "them, or remove them by hand", plan.cls().wire(), String.join(", ", leftover));
        }
    }

    /**
     * What a {@code repos} apply that failed after giving some repositories
     * their checkout leaves, per repository (R4). A checkout is a git
     * repository, and once the home reads it (its records restated, the
     * primary's linkers note dropped) {@code cache apply} does not take it
     * away: the ones given stay, every other repository still links.
     */
    /** A class failed after part of it took effect, and that part stands (R4). */
    private static final class PartialApply extends IOException {
        PartialApply(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static IOException partialRepos(SkillStore store, ClassPlan plan, List<String> given,
                                            Throwable failed) {
        List<String> kept = new ArrayList<>();
        List<String> linking = new ArrayList<>();
        for (Step step : plan.steps()) {
            if (step.action() != Action.PROVISION_CHECKOUT) continue;
            String repo = step.path().substring(step.path().lastIndexOf('/') + 1);
            MonoRepos.Holding now = MonoRepos.holding(store, repo);
            if (given.contains(repo)) kept.add(repo + " (now " + now.wire() + ")");
            else linking.add(repo + " (" + now.wire() + ")");
        }
        return new PartialApply(failed.getMessage() + ". repos was applied in part: "
                + String.join(", ", kept) + " " + (kept.size() == 1 ? "was" : "were")
                + " given a checkout of its own and keeps it; "
                + (linking.isEmpty() ? "no other repository was to move"
                        : String.join(", ", linking) + " still " + (linking.size() == 1 ? "links" : "link"))
                + ". Run cache apply again once that is fixed", failed);
    }

    /**
     * Give {@code store} its own checkout of the mono-repo {@code step} names,
     * in place of the link it holds.
     *
     * <p>Nothing of the operator's is removed: a link is a record, and the
     * checkout is placed only where {@code repos/<name>} is absent or empty
     * ({@link ProvisionHomeCheckout} refuses otherwise, before it writes).
     * The one thing this deletes is a checkout it has itself just placed,
     * when stating the records afterwards fails, so the home is not left
     * holding a checkout its records do not name.
     */
    private static void provisionCheckout(SkillStore store, Step step) throws IOException {
        String repo = step.path().substring(step.path().lastIndexOf('/') + 1);
        Mode mode = Mode.parse(step.target());
        Path parent = CacheResolver.parentHome(store);
        if (parent == null) throw new IOException("this home has no parent home to provision " + repo + " from");
        if (MonoRepos.holding(store, repo) != MonoRepos.Holding.LINK) {
            throw new IOException(repo + " is no longer held as a link");
        }
        Path read = MonoRepos.checkout(store, repo).orElse(null);
        Path dest = MonoRepos.homeCheckout(store, repo);
        boolean stoodBefore = Files.exists(dest, LinkOption.NOFOLLOW_LINKS);
        dev.skillmanager.store.ProvisionHomeCheckout.Outcome done;
        try {
            done = dev.skillmanager.store.ProvisionHomeCheckout.provision(
                    new SkillStore(parent), store, repo, mode);
        } catch (IOException | RuntimeException failed) {
            // Only what this step placed, and only while the records still say link.
            if (!stoodBefore && Files.exists(dest, LinkOption.NOFOLLOW_LINKS)
                    && MonoRepos.recordSaysLink(store, repo)) {
                try {
                    if (Files.isRegularFile(dest.resolve(".git"), LinkOption.NOFOLLOW_LINKS) && read != null) {
                        dev.skillmanager.source.GitOps.worktreeRemove(read, dest, true);
                    }
                    if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) Fs.deleteRecursive(dest);
                } catch (IOException | RuntimeException leftover) {
                    failed.addSuppressed(leftover);
                }
            }
            throw failed;
        }
        for (String note : done.notes()) dev.skillmanager.util.Log.warn("%s", note);
        // The home no longer reads the parent's checkout: it is no longer a linker of it.
        if (read != null) dev.skillmanager.store.MonoRepoCustody.dropLinker(read, store);
        dev.skillmanager.store.MonoRepoDerivedData.afterCheckoutMove(store, repo, done.checkout());
    }

    /** Where a copy of the entry point {@code entry} is kept: beside it, named by its bytes. */
    private static String keptPath(Path entry, String binRel) throws IOException {
        String digest;
        try {
            digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("SHA-256").digest(Files.readAllBytes(entry))).substring(0, 12);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return binRel.substring(0, binRel.lastIndexOf('/') + 1) + "." + entry.getFileName()
                + ".kept-" + digest;
    }

    /** The home a class tree's link target belongs to: the target with {@code rel} taken off. */
    private static Path parentOf(Path target, String rel) {
        Path out = target.toAbsolutePath().normalize();
        for (int i = Path.of(rel).getNameCount(); i > 0 && out.getParent() != null; i--) out = out.getParent();
        return out;
    }

    private static List<String> copyInto(Path home, Path staging, List<String> outputs) throws IOException {
        for (String output : outputs) {
            Path source = home.resolve(output);
            Path dest = staging.resolve(output);
            Files.createDirectories(dest.getParent());
            if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                copyWithoutBytecode(source, dest);
            } else {
                Files.copy(source, dest, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
            }
        }
        return outputs;
    }

    /**
     * Copy a tree for publishing, leaving out {@code __pycache__}: bytecode
     * records the path of its source, so a cache written in this home would
     * make the entry unusable from any other, and Python writes it again.
     */
    private static void copyWithoutBytecode(Path source, Path dest) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (dir.getFileName() != null && dir.getFileName().toString().equals("__pycache__")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Files.createDirectories(dest.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path target = dest.resolve(source.relativize(file));
                if (attrs.isSymbolicLink()) {
                    Files.createSymbolicLink(target, Files.readSymbolicLink(file));
                } else {
                    Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Rewrite every spelling in {@code from} to {@code to}: in text files and absolute links. */
    private static void reanchor(Path top, List<String> from, String to) throws IOException {
        List<String> needles = from.stream().filter(s -> !s.equals(to))
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
        if (needles.isEmpty()) return;
        Files.walkFileTree(top, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink()) {
                    String target = Files.readSymbolicLink(file).toString();
                    for (String needle : needles) {
                        if (target.equals(needle) || target.startsWith(needle + "/")) {
                            Files.delete(file);
                            Files.createSymbolicLink(file, Path.of(to + target.substring(needle.length())));
                            break;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
                if (!attrs.isRegularFile() || attrs.size() > TEXT_LIMIT) return FileVisitResult.CONTINUE;
                byte[] content = Files.readAllBytes(file);
                if (isBinary(content)) return FileVisitResult.CONTINUE;
                // MRC-17 (#496): as that path, not as a prefix of another
                // directory's name (SharedStore.replaceAnchor).
                byte[] replaced = content;
                for (String needle : needles) {
                    replaced = SharedStore.replaceAnchor(replaced,
                            needle.getBytes(StandardCharsets.UTF_8), to.getBytes(StandardCharsets.UTF_8));
                }
                if (replaced != content) {
                    FileTime stamp = attrs.lastModifiedTime();
                    Files.write(file, replaced);
                    Files.setLastModifiedTime(file, stamp);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    // ----------------------------------------------------------- transaction

    /**
     * The moves of one class, undoable until {@link #commit}. Every move is in
     * the journal before it is made.
     */
    private static final class Transaction {
        private final Path home;
        private final CacheClass cls;
        private final List<Path[]> asides = new ArrayList<>();
        private final List<Path> created = new ArrayList<>();
        private final List<String[]> materialized = new ArrayList<>();
        private boolean committed;

        Transaction(Path home, CacheClass cls) {
            this.home = home;
            this.cls = cls;
        }

        /** Move {@code path} out of the way; a no-op when nothing is there. */
        void aside(Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                creating(path);
                return;
            }
            Path aside = path.resolveSibling("." + path.getFileName() + ASIDE + nonce());
            asides.add(new Path[] {path, aside});
            journal();
            Files.move(path, aside, StandardCopyOption.ATOMIC_MOVE);
        }

        /** Keep a copy of {@code path} to put back, and leave the original in place. */
        void snapshot(Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                creating(path);
                return;
            }
            Path aside = path.resolveSibling("." + path.getFileName() + ASIDE + nonce());
            asides.add(new Path[] {path, aside});
            journal();
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                Fs.copyRecursive(path, aside);
            } else if (Files.isSymbolicLink(path)) {
                Files.createSymbolicLink(aside, Files.readSymbolicLink(path));
            } else {
                Files.copy(path, aside, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }

        /** {@code path} is about to be written where nothing was. */
        void creating(Path path) throws IOException {
            for (Path[] pair : asides) if (pair[0].equals(path)) return;
            if (created.contains(path)) return;
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
            created.add(path);
            journal();
        }

        void materializing(String cacheClass, String slot) throws IOException {
            materialized.add(new String[] {cacheClass, slot});
            journal();
        }

        /**
         * The class is in its new shape. Said in the journal first: a run
         * killed while the old trees are being deleted must not be "undone"
         * by removing the new ones. Throws with nothing deleted, so the
         * caller can still roll back.
         */
        void markCommitted() throws IOException {
            committed = true;
            try {
                journal();
            } catch (IOException | RuntimeException failed) {
                committed = false;
                throw failed;
            }
        }

        /**
         * Delete the trees set aside. Returns the ones that could not be
         * deleted; the journal is kept for them (it says committed, so the
         * next apply deletes them and undoes nothing).
         */
        List<String> discardAsides() {
            List<String> leftover = new ArrayList<>();
            for (Path[] pair : asides) {
                try {
                    asideDeleter.delete(pair[1]);
                } catch (IOException | RuntimeException failed) {
                    leftover.add(pair[1] + " (" + failed.getMessage() + ")");
                }
            }
            if (leftover.isEmpty()) {
                try {
                    Files.deleteIfExists(home.resolve(JOURNAL));
                } catch (IOException kept) {
                    // It says committed; the next apply reads that and removes it.
                }
            }
            return leftover;
        }

        void rollback() {
            undo(home, asides, created, materialized);
            try {
                Files.deleteIfExists(home.resolve(JOURNAL));
            } catch (IOException leftover) {
                // The next apply reads it and finds nothing left to undo.
            }
        }

        private void journal() throws IOException {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("schema", 1);
            doc.put("class", cls.wire());
            doc.put("committed", committed);
            List<Map<String, String>> moved = new ArrayList<>();
            for (Path[] pair : asides) {
                moved.add(Map.of("path", pair[0].toString(), "aside", pair[1].toString()));
            }
            doc.put("asides", moved);
            doc.put("created", created.stream().map(Path::toString).toList());
            List<Map<String, String>> slots = new ArrayList<>();
            for (String[] slot : materialized) slots.add(Map.of("class", slot[0], "slot", slot[1]));
            doc.put("materialized", slots);
            Path file = home.resolve(JOURNAL);
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + nonce());
            JSON.writeValue(temp.toFile(), doc);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
    }

    /** Put back what a transaction moved: created paths go, set-aside paths return. */
    private static void undo(Path home, List<Path[]> asides, List<Path> created,
                             List<String[]> materialized) {
        for (String[] slot : materialized) {
            try {
                SharedStore.release(home, slot[0], slot[1]);
            } catch (IOException | RuntimeException leftover) {
                // A reference with no tree behind it is not live.
            }
        }
        for (int i = created.size() - 1; i >= 0; i--) {
            try {
                deleteTree(created.get(i));
            } catch (IOException leftover) {
                // Reported by whoever reads the home next; the old shape below still returns.
            }
        }
        for (int i = asides.size() - 1; i >= 0; i--) {
            Path original = asides.get(i)[0];
            Path aside = asides.get(i)[1];
            if (!Files.exists(aside, LinkOption.NOFOLLOW_LINKS)) continue;
            try {
                deleteTree(original);
                Files.move(aside, original, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException leftover) {
                // The aside is still there and still in the journal's words.
            }
        }
    }

    /** The class an interrupted apply left half moved, without touching it. */
    @SuppressWarnings("unchecked")
    private static List<String> pendingRecovery(SkillStore store) {
        Path file = store.root().resolve(JOURNAL);
        if (!Files.isRegularFile(file)) return List.of();
        try {
            Map<String, Object> doc = JSON.readValue(file.toFile(), Map.class);
            return Boolean.TRUE.equals(doc.get("committed")) ? List.of()
                    : List.of(String.valueOf(doc.get("class")));
        } catch (IOException | RuntimeException unreadable) {
            return List.of("unknown");
        }
    }

    /**
     * Undo what an interrupted apply left behind. The class it was moving goes
     * back to the shape it had; nothing else is touched.
     *
     * @return the classes put back
     */
    @SuppressWarnings("unchecked")
    public static List<String> recover(SkillStore store) throws IOException {
        Path home = store.root().toAbsolutePath().normalize();
        Path file = home.resolve(JOURNAL);
        if (!Files.isRegularFile(file)) return List.of();
        Map<String, Object> doc;
        try {
            doc = JSON.readValue(file.toFile(), Map.class);
        } catch (IOException | RuntimeException unreadable) {
            throw new IOException("an earlier cache apply did not finish and its journal " + file
                    + " cannot be read (" + unreadable.getMessage() + "); look for *" + ASIDE
                    + "* siblings under " + home + " before removing it");
        }
        List<Path[]> asides = new ArrayList<>();
        if (doc.get("asides") instanceof List<?> rows) {
            for (Object row : rows) {
                if (!(row instanceof Map<?, ?> pair)) continue;
                Path path = Path.of(String.valueOf(pair.get("path")));
                Path aside = Path.of(String.valueOf(pair.get("aside")));
                // Only paths of this home: the journal is a file anyone can edit.
                if (path.startsWith(home) && aside.startsWith(home)) asides.add(new Path[] {path, aside});
            }
        }
        List<Path> created = new ArrayList<>();
        if (doc.get("created") instanceof List<?> rows) {
            for (Object row : rows) {
                Path path = Path.of(String.valueOf(row));
                if (path.startsWith(home) && !path.equals(home)) created.add(path);
            }
        }
        List<String[]> materialized = new ArrayList<>();
        if (doc.get("materialized") instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> slot) {
                    materialized.add(new String[] {String.valueOf(slot.get("class")),
                            String.valueOf(slot.get("slot"))});
                }
            }
        }
        if (Boolean.TRUE.equals(doc.get("committed"))) {
            // The move had finished; only the old trees were left to delete.
            for (Path[] pair : asides) deleteTree(pair[1]);
            Files.deleteIfExists(file);
            return List.of();
        }
        undo(home, asides, created, materialized);
        Files.deleteIfExists(file);
        return List.of(String.valueOf(doc.get("class")));
    }

    // -------------------------------------------------------------- compare

    /**
     * The first path at which two trees differ, relative to their tops, or
     * null when they hold the same content. Empty when the tops themselves
     * differ in kind.
     *
     * <p>"Same" reads each tree's own anchors as one token, so a file that
     * spells the home it stands in equals the other tree's file spelling its
     * own. {@code __pycache__} directories are not compared: Python writes them
     * back, and they record the path of their source.
     */
    static String firstDifference(Path a, List<String> aAnchors, Path b, List<String> bAnchors)
            throws IOException {
        a = real(a);
        b = real(b);
        if (!Files.isDirectory(a) || !Files.isDirectory(b)) {
            if (Files.isDirectory(a) != Files.isDirectory(b)) return "";
            return sameFile(a, aAnchors, b, bAnchors) ? null : "";
        }
        Map<String, Path> left = listing(a);
        Map<String, Path> right = listing(b);
        for (Map.Entry<String, Path> each : left.entrySet()) {
            Path other = right.get(each.getKey());
            if (other == null) return each.getKey() + " (only in the first tree)";
            Path mine = each.getValue();
            boolean dir = Files.isDirectory(mine, LinkOption.NOFOLLOW_LINKS);
            if (dir != Files.isDirectory(other, LinkOption.NOFOLLOW_LINKS)) return each.getKey();
            if (dir) continue;
            if (!sameFile(mine, aAnchors, other, bAnchors)) return each.getKey();
        }
        for (String name : right.keySet()) {
            if (!left.containsKey(name)) return name + " (only in the second tree)";
        }
        return null;
    }

    private static Map<String, Path> listing(Path top) throws IOException {
        Map<String, Path> out = new java.util.TreeMap<>();
        Files.walkFileTree(top, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(top)) return FileVisitResult.CONTINUE;
                if (dir.getFileName().toString().equals("__pycache__")) return FileVisitResult.SKIP_SUBTREE;
                out.put(top.relativize(dir).toString(), dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                out.put(top.relativize(file).toString(), file);
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    private static boolean sameFile(Path a, List<String> aAnchors, Path b, List<String> bAnchors)
            throws IOException {
        boolean aLink = Files.isSymbolicLink(a);
        if (aLink != Files.isSymbolicLink(b)) return false;
        if (aLink) {
            return normalize(Files.readSymbolicLink(a).toString(), aAnchors)
                    .equals(normalize(Files.readSymbolicLink(b).toString(), bAnchors));
        }
        if (!Files.isRegularFile(a) || !Files.isRegularFile(b)) return Files.isRegularFile(a) == Files.isRegularFile(b);
        if (Files.isExecutable(a) != Files.isExecutable(b)) return false;
        if (Files.mismatch(a, b) < 0) return true;
        if (Files.size(a) > TEXT_LIMIT || Files.size(b) > TEXT_LIMIT) return false;
        String left = new String(Files.readAllBytes(a), StandardCharsets.ISO_8859_1);
        String right = new String(Files.readAllBytes(b), StandardCharsets.ISO_8859_1);
        return normalize(left, aAnchors).equals(normalize(right, bAnchors));
    }

    private static String normalize(String text, List<String> anchors) {
        String out = text;
        List<String> longestFirst = anchors.stream()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (String anchor : longestFirst) {
            if (!anchor.isEmpty()) out = out.replace(latin(anchor), "\u0001HOME\u0001");
        }
        return out;
    }

    /** {@code text}'s UTF-8 bytes read as ISO-8859-1, the way file content is read here. */
    private static String latin(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    private static boolean isBinary(byte[] content) {
        for (byte b : content) if (b == 0) return true;
        return false;
    }

    // --------------------------------------------------------------- helpers

    private static List<String> spellings(Path path) {
        Set<String> out = new LinkedHashSet<>();
        Path absolute = path.toAbsolutePath().normalize();
        out.add(absolute.toString());
        out.add(real(absolute).toString());
        return new ArrayList<>(out);
    }

    private static Path real(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static Path linkTarget(Path link) {
        try {
            Path target = Files.readSymbolicLink(link);
            return (target.isAbsolute() ? target : link.getParent().resolve(target)).normalize();
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static String shortKey(SharedStore.Key key) {
        return key.cacheClass() + "/" + key.fingerprint().substring(0, 12);
    }

    private static String nonce() {
        return Long.toHexString(System.nanoTime()) + "-" + NONCE.incrementAndGet();
    }

    /** Remove a tree, owner-writable or not; a link is removed, never followed. */
    private static void deleteTree(Path top) throws IOException {
        if (!Files.exists(top, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(top) || !Files.isDirectory(top, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(top);
            return;
        }
        try (Stream<Path> walk = Files.walk(top)) {
            for (Path dir : walk.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                dir.toFile().setWritable(true, true);
            }
        }
        Fs.deleteRecursive(top);
    }
}
