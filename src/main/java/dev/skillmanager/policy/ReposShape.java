package dev.skillmanager.policy;

import dev.skillmanager.model.MonoRepoManifest;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver.Decision;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the {@code repos} cache class is in a home, read from the one place
 * that knows: each mono-repo's record and checkout (MRC-21 #504, MAN-3).
 *
 * <p>The class is unlike the others in two ways. It has no tree to look at: a
 * home holds each repository as the primary clone, a git worktree, a link, a
 * clone of its own or its project checkout ({@link Holding}). And its mode is
 * resolved <em>per repository</em>, because each repository's manifest is a
 * layer of the description (a manifest that says nothing says {@code shared}).
 *
 * <p>Before this type, {@code cache describe}, {@code cache report} and
 * {@code cache/applied-shape.json} answered for the class from the home's
 * layers alone, and {@code repo show} answered per repository. A home made by
 * {@code home clone} under the default profile then said {@code repos private}
 * in three places while it held a git worktree ({@code shared}) and
 * {@code repo show} said so. Every reader of the class now asks here.
 */
public final class ReposShape {

    private ReposShape() {}

    /**
     * One mono-repo this home holds.
     *
     * @param repo     its name
     * @param holding  what the home holds for it
     * @param decision what {@code repos} resolves to for this repository,
     *                 through its own manifest layer; the home's answer when
     *                 the manifest cannot be read
     * @param held     the mode the holding carries out
     */
    public record Held(String repo, Holding holding, Decision decision, Mode held) {

        /** Whether the holding is what the description asks for. */
        public boolean answers() {
            return held == decision.mode();
        }

        /** Whether {@code cache apply} moves this holding to its mode: a link to a checkout of its own. */
        public boolean applicable() {
            return holding == Holding.LINK
                    && (decision.mode() == Mode.SHARED || decision.mode() == Mode.PRIVATE);
        }
    }

    /** Every mono-repo {@code store} records, in name order. */
    public static List<Held> of(SkillStore store) {
        List<Held> out = new ArrayList<>();
        Decision homeLevel = null;
        for (String repo : MonoRepos.names(store)) {
            Holding holding = MonoRepos.holding(store, repo);
            if (holding == Holding.NONE) continue;
            Decision decision = null;
            try {
                Optional<MonoRepoManifest> manifest = MonoRepos.manifest(store, repo);
                Optional<Path> checkout = MonoRepos.checkout(store, repo);
                if (manifest.isPresent() && checkout.isPresent()) {
                    decision = CacheResolver.forHome(store, manifest.get().cacheForHome(), checkout.get())
                            .resolve(CacheClass.REPOS);
                }
            } catch (IOException | RuntimeException unreadable) {
                decision = null;
            }
            if (decision == null) {
                if (homeLevel == null) homeLevel = homeLevel(store);
                decision = homeLevel;
            }
            out.add(new Held(repo, holding, decision, heldAs(store, repo, holding, decision)));
        }
        return out;
    }

    private static Decision homeLevel(SkillStore store) {
        try {
            return CacheResolver.forHome(store).resolve(CacheClass.REPOS);
        } catch (IOException | RuntimeException unreadable) {
            return new Decision(Mode.PRIVATE, CacheResolver.Layer.DEFAULT, "unreadable description", List.of());
        }
    }

    /**
     * The mode a holding carries out. A git worktree is {@code shared}, a
     * link is {@code link}. A clone of this home's own is {@code private},
     * and is also what {@code shared} is carried out as below a private clone
     * (its commits are not in the primary's object store). The primary clone
     * and the project checkout are what both {@code shared} and
     * {@code private} mean in the home that holds them.
     */
    private static Mode heldAs(SkillStore store, String repo, Holding holding, Decision decision) {
        Mode wanted = decision.mode();
        return switch (holding) {
            case WORKTREE -> Mode.SHARED;
            case LINK -> Mode.LINK;
            case CLONE -> wanted == Mode.SHARED && belowPrivateClone(store, repo) ? Mode.SHARED : Mode.PRIVATE;
            case PRIMARY, PROJECT -> wanted == Mode.SHARED || wanted == Mode.PRIVATE ? wanted : Mode.PRIVATE;
            case NONE -> Mode.NONE;
        };
    }

    private static boolean belowPrivateClone(SkillStore store, String repo) {
        Path parent = CacheResolver.parentHome(store);
        SkillStore at = parent == null ? null : new SkillStore(parent);
        for (int i = 0; i < 16 && at != null; i++) {
            Holding h = MonoRepos.holding(at, repo);
            if (h != Holding.LINK) return h == Holding.CLONE;
            Path up = CacheResolver.parentHome(at);
            at = up == null ? null : new SkillStore(up);
        }
        return false;
    }

    /** What the disk shows for the class, in one word: a mode, {@code mixed}, or {@code absent}. */
    public static String observed(List<Held> held) {
        Set<Mode> modes = new LinkedHashSet<>();
        for (Held each : held) modes.add(each.held());
        if (modes.isEmpty()) return "absent";
        return modes.size() == 1 ? modes.iterator().next().wire() : "mixed";
    }

    /** The one mode every held repository is held as, or null when there is none or they differ. */
    public static Mode uniformHeld(List<Held> held) {
        Set<Mode> modes = new LinkedHashSet<>();
        for (Held each : held) modes.add(each.held());
        return modes.size() == 1 ? modes.iterator().next() : null;
    }

    /**
     * The applied-shape record of the class, from what the home holds now:
     * the one mode every held repository is held as, or
     * {@link CacheShapeRecord.Applied#perRepository} when they differ (review
     * of #505, R3: the record never names a mode some repository is not held
     * in). Null when the home holds none, where the home's own answer is all
     * there is to record.
     */
    public static CacheShapeRecord.Applied applied(List<Held> held, String by) {
        if (held.isEmpty()) return null;
        Mode uniform = uniformHeld(held);
        if (uniform == null) return CacheShapeRecord.Applied.perRepository(by);
        return CacheShapeRecord.Applied.of(uniform, held.get(0).decision().layer().wire(), by);
    }

    /**
     * The class's answer for the home: what every held repository resolves
     * to when they agree, else {@code homeLevel} (the home's own layers, which
     * is all there is to say for a home that holds none).
     */
    public static Decision decision(Decision homeLevel, List<Held> held) {
        if (held.isEmpty()) return homeLevel;
        Set<Mode> modes = new LinkedHashSet<>();
        for (Held each : held) modes.add(each.decision().mode());
        if (modes.size() != 1) {
            List<String> notes = new ArrayList<>(homeLevel.notes());
            List<String> each = new ArrayList<>();
            for (Held h : held) {
                each.add(h.repo() + ": " + h.decision().mode().wire() + " (" + h.decision().layer().wire() + ")");
            }
            notes.add("the repositories this home holds resolve differently, each through its "
                    + "own manifest: " + String.join(", ", each));
            return new Decision(homeLevel.mode(), homeLevel.layer(), homeLevel.source(), notes);
        }
        return held.get(0).decision();
    }

    /** True when every held repository is held the way its description asks. */
    public static boolean inSync(List<Held> held) {
        return held.stream().allMatch(Held::answers);
    }

    /**
     * True when {@code cache apply} has something to do for the class in
     * {@code store}: a link that should be a checkout, in a home that has a
     * parent home to provision that checkout from (MAN2-7: with the parent
     * gone, apply skips the move, so describe must not ask for it).
     */
    public static boolean applyNeeded(SkillStore store, List<Held> held) {
        return CacheResolver.parentHome(store) != null
                && held.stream().anyMatch(h -> !h.answers() && h.applicable());
    }

    /** What to say about a holding {@code cache apply} does not move, or null. */
    public static String unmovedNote(SkillStore store, Held held) {
        if (held.answers()) return null;
        if (held.applicable()) {
            return CacheResolver.parentHome(store) != null ? null
                    : noParentNote(held.repo());
        }
        return held.repo() + " is held as " + held.holding().wire() + " and the description says "
                + held.decision().mode().wire() + " (" + held.decision().layer().wire() + "). cache "
                + "apply gives a linking home a checkout of its own and moves no other checkout: "
                + "release it and install it again (" + releaseThenInstall(store, held.repo()) + ")";
    }

    /** Why {@code cache apply} leaves a link that should be a checkout: there is no parent home. */
    public static String noParentNote(String repo) {
        return repo + " is a link and this home has no parent home to provision a checkout from "
                + "(the home it was cloned from is gone or was moved); cache apply cannot move it";
    }

    /** The two commands that replace what a home holds of {@code repo} with what its description says. */
    public static String releaseThenInstall(SkillStore store, String repo) {
        String cli = dev.skillmanager.store.HomeDescriptor.cliInvocation(store.root());
        String home = dev.skillmanager.store.HomeDescriptor.homeArg(store.root());
        String origin = MonoRepos.record(store, repo).map(r -> r.origin()).orElse(null);
        return (cli + " repo release " + repo + " " + home).strip() + ", then "
                + "SKILL_MANAGER_HOME=" + dev.skillmanager.store.HomeDescriptor.shellQuote(store.root().toString())
                + " " + cli + " install " + (origin == null ? "<source>"
                        : dev.skillmanager.store.HomeDescriptor.shellQuote(origin));
    }

    /** The per-repository rows of {@code cache describe} and {@code cache report}. */
    public static List<Map<String, Object>> rows(List<Held> held) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Held each : held) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", each.repo());
            row.put("holding", each.holding().wire());
            row.put("held_as", each.held().wire());
            row.put("mode", each.decision().mode().wire());
            row.put("layer", each.decision().layer().wire());
            row.put("source", each.decision().source());
            row.put("in_sync", each.answers());
            out.add(row);
        }
        return out;
    }
}
