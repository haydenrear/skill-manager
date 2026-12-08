package dev.skillmanager.cli.installer;

import dev.skillmanager.lock.CliClaimants;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.lock.CliPin;
import dev.skillmanager.lock.Fingerprint;
import dev.skillmanager.lock.RequestedVersion;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.Skill;
import dev.skillmanager.store.HomeLinks;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.store.WriteConfinement;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class InstallerRegistry {

    private final Map<String, InstallerBackend> backends = new LinkedHashMap<>();

    public InstallerRegistry() {
        register(new TarBackend());
        register(new PipBackend());
        register(new NpmBackend());
        register(new BrewBackend());
        register(new SkillScriptBackend());
    }

    public void register(InstallerBackend backend) {
        backends.put(backend.id(), backend);
    }

    public InstallerBackend get(String id) {
        return backends.get(id);
    }

    /**
     * Every registered backend id, in registration order. The set of backends
     * is decided here and nowhere else, so a test that must cover "all of them"
     * asks rather than repeating the list — a repeated list is what let one
     * backend keep a fingerprint scheme the other four did not have.
     */
    public java.util.Set<String> registeredIds() {
        return java.util.Collections.unmodifiableSet(backends.keySet());
    }

    /**
     * Ask {@code dep}'s backend to fingerprint its declared inputs.
     *
     * <p>This exists so that no caller has to hold a backend id in order to get
     * a fingerprint. It replaces
     * {@code "skill-script".equals(dep.backend()) ? SkillScriptBackend.fingerprintFor(…) : null},
     * which lived in {@link dev.skillmanager.lock.CliInstallRecorder} and — as a
     * second, separately maintained copy of the same branch — in
     * {@code LiveInterpreter.runCliInstall}. Both are now this one call, and the
     * set of backends that produce a fingerprint is exactly the set that
     * implements {@link InstallerBackend}, which is the set this registry
     * already decides.
     *
     * <p>Never returns null and never throws: an unknown backend and a backend
     * that threw are both {@link Fingerprint#gap}s that name themselves. A
     * failure to describe an install must not fail an install that succeeded.
     */
    public Fingerprint fingerprintFor(CliDependency dep, SkillStore store, String unitName) {
        InstallerBackend backend = backends.get(dep.backend());
        if (backend == null) {
            return Fingerprint.gap("no installer backend registered for '" + dep.backend()
                    + "' (supported: " + backends.keySet() + ")");
        }
        try {
            Fingerprint fingerprint = backend.fingerprint(dep, store, unitName);
            return fingerprint != null ? fingerprint
                    : Fingerprint.gap("backend " + backend.id() + " returned no fingerprint for "
                            + dep.name());
        } catch (RuntimeException e) {
            return Fingerprint.gap("backend " + backend.id() + " could not fingerprint "
                    + dep.name() + ": " + e);
        }
    }

    /** {@code dep}'s backend's {@link InstallerBackend#gitInputs}; empty on any failure. */
    public java.util.Optional<String> gitInputsFor(CliDependency dep, SkillStore store, String unitName) {
        InstallerBackend backend = backends.get(dep.backend());
        if (backend == null) return java.util.Optional.empty();
        try {
            return backend.gitInputs(dep, store, unitName);
        } catch (RuntimeException e) {
            Log.detail("cli: could not name %s's inputs by git: %s", dep.name(), e.getMessage());
            return java.util.Optional.empty();
        }
    }

    /** Install every CLI dep declared by every skill, preserving skill-name context for per-skill isolation. */
    public void installFor(List<Skill> skills, SkillStore store) throws IOException {
        Fs.ensureDir(store.cliBinDir());
        for (Skill s : skills) {
            for (CliDependency dep : s.cliDependencies()) {
                installOne(dep, store, s.name());
            }
        }
    }

    public InstallOutcome installOne(CliDependency dep, SkillStore store, String skillName)
            throws IOException {
        return installOne(dep, store, skillName, false);
    }

    /**
     * Install one dep, with the producer boundary confined to this home.
     *
     * <h2>Why the confinement is HERE and not inside the producer</h2>
     *
     * <p>{@code backend.install} forks. A {@code skill-script} is an arbitrary
     * script this codebase did not write, handed {@code $SKILL_MANAGER_BIN_DIR}
     * and {@code $SKILL_MANAGER_HOME}, and no in-JVM hook can see a single byte
     * it writes. So confinement is expressed as the only two things this side of
     * the fork can actually assert:
     *
     * <ol>
     *   <li><b>Before.</b> The destination handed to the producer must resolve
     *       inside this home. {@code $SKILL_MANAGER_BIN_DIR} pointing at another
     *       home's {@code bin/cli} is DEF-007's shape on the write path, and a
     *       producer given it will write there faithfully and successfully.</li>
     *   <li><b>After.</b> The artifact the producer claims to have made must
     *       resolve inside this home. This is the HIS-7 escape stated as a
     *       postcondition rather than as one call site's fix: the producer's
     *       {@code cat > "$SKILL_MANAGER_BIN_DIR/<n>"} FOLLOWS an inherited
     *       symlink and lands in the parent store, and the install then reports
     *       success about a file this home does not hold. Measured twice on the
     *       operator's real root home.</li>
     * </ol>
     *
     * <p>The after-check cannot un-write bytes that are already written, and
     * this file does not pretend otherwise. What it does is refuse the install
     * that escaped, name the path and the home, and keep the lock from recording
     * an artifact that lives somewhere else — instead of the previous behaviour,
     * which was to report the install green.
     *
     * <h2>Which checks an outer declaration can reach, stated exactly</h2>
     *
     * <p>Two of the checks below are <b>unconditional</b> and no declaration
     * moves them: {@code bin/cli} must resolve inside this home, and the entry
     * {@code takeOwnershipOfShim} deletes must belong to it. Those are facts
     * about a home whoever is running, and making them depend on a caller
     * having declared something is how the measured defects come back.
     *
     * <p>The two artifact checks — {@link #refuseAForeignDestination} and
     * {@link #requireProducedInThisHome} — go through
     * {@link dev.skillmanager.store.WriteConfinement#checkWrite}, so they
     * consult the scope this method declares.
     *
     * <p><b>This method is the only declarer.</b> A per-effect
     * {@code SkillEffect.writeConfinement} once wrapped every dispatch in
     * {@code LiveInterpreter.execute}; a vacuity check measured that removing
     * it reddened nothing, because every enforcement site already re-derived
     * the home for itself, and it was deleted rather than kept as
     * enforcing-looking API.
     */
    public InstallOutcome installOne(CliDependency dep, SkillStore store, String skillName,
                                     boolean force) throws IOException {
        return installOne(dep, store, skillName, force, null);
    }

    /**
     * {@link #installOne(CliDependency, SkillStore, String, boolean)} comparing
     * the declared pin against {@code lock} — the in-memory lock a bulk pass is
     * writing to — instead of re-reading {@code cli-lock.toml} from disk. A bulk
     * pass saves once at the end, so a disk read made mid-pass sees a row an
     * earlier dep in the same pass has already replaced (#405 review). Null
     * reads the file, for the single-dep callers.
     */
    public InstallOutcome installOne(CliDependency dep, SkillStore store, String skillName,
                                     boolean force, CliLock lock) throws IOException {
        return installOne(dep, store, skillName, force, lock, Map.of());
    }

    /**
     * The one install entry every path takes: the bulk sync pass, the
     * per-dependency install effect, and {@code build}'s rebuild.
     *
     * <p>#428 R3: the shared-pin guard ({@link CliPin#sharedConflict}) lives
     * HERE, before any backend runs, so no path can bump a CLI another unit
     * still claims at the old pin. It used to run in
     * {@code CliInstallRecorder.run} only, and {@code build} and the
     * per-dependency install could still bump the row and drop the other unit
     * from {@code requested_by}.
     *
     * @param declaredThisPass {@code unit -> CliPin.claim(dep)} for every unit
     *        declaring this row in the caller's pass. The caller's own unit is
     *        added if missing. Units outside the pass are read from their
     *        installed manifests ({@link CliClaimants#livePins}).
     * @throws CliRefusedException when the guard refuses, or when a moved pin
     *         was not reinstalled
     */
    public InstallOutcome installOne(CliDependency dep, SkillStore store, String skillName,
                                     boolean force, CliLock lock,
                                     Map<String, CliPin.Claim> declaredThisPass) throws IOException {
        String id = dep.backend();
        if (CliPin.governs(dep)) {
            CliLock.Entry row = currentRow(dep, store, lock);
            if (row != null) {
                Map<String, CliPin.Claim> pass = new java.util.LinkedHashMap<>(
                        declaredThisPass == null ? Map.of() : declaredThisPass);
                if (skillName != null) pass.putIfAbsent(skillName, CliPin.claim(dep));
                String shared = CliPin.sharedConflict(row, dep, skillName,
                        CliClaimants.livePins(store, dep.backend(),
                                RequestedVersion.of(dep).tool(), pass));
                if (shared != null) {
                    throw new CliRefusedException(CliRefusedException.Kind.SHARED_PIN_CONFLICT,
                            skillName, dep.name(), "cli: " + shared);
                }
            }
        }
        InstallerBackend backend = backends.get(id);
        if (backend == null) {
            Log.warn("cli: unknown backend '%s' for %s (supported: %s)", id, dep.name(), backends.keySet());
            return InstallOutcome.SKIPPED;
        }
        if (!backend.available()) {
            Log.warn("cli: backend %s not available on this host; skipping %s", id, dep.name());
            return InstallOutcome.SKIPPED;
        }
        // MRC-8 (#471): a caller standing a home up may ask bulk provisioning
        // to leave whole classes alone (bootstrap-home.sh, for the classes the
        // description resolves to link, lazy or none). An install somebody
        // forced is not bulk provisioning and ignores it.
        dev.skillmanager.policy.CacheDescription.CacheClass cacheClass =
                dev.skillmanager.policy.CacheGuard.classOfBackend(id);
        if (!force && dev.skillmanager.policy.CacheGuard.deferredByCaller(cacheClass)) {
            // MRC-17 (#496): the deferral used to return before the pin was
            // compared. Every caller writes the lock row when this returns
            // normally, so a pin that moved was recorded as installed over a
            // binary this pass had just declined to touch. Refused instead,
            // as a moved pin the backend did not reinstall always is: the row
            // keeps the pin whose artifact the home holds, and the next pass
            // that is not deferred reinstalls it.
            String movedWhileDeferred = pinMovedSince(dep, store, lock);
            if (movedWhileDeferred != null) {
                throw new CliRefusedException(CliRefusedException.Kind.PIN_MOVED_NOT_REINSTALLED,
                        skillName, dep.name(),
                        "cli: " + dep.name() + "'s declared pin moved (" + movedWhileDeferred
                        + ") and " + cacheClass.wire() + " is deferred for this pass ("
                        + dev.skillmanager.policy.CacheGuard.DEFER_ENV + "), so it was not "
                        + "reinstalled; cli-lock.toml still names the old install. Run "
                        + "`skill-manager build` or a sync that does not defer it");
            }
            Log.detail("cli: %s left alone — %s is deferred for this pass (%s)", dep.name(),
                    cacheClass.wire(), dev.skillmanager.policy.CacheGuard.DEFER_ENV);
            return InstallOutcome.SKIPPED;
        }
        // #404: a pin this home installed from an OLDER declaration is not
        // "already present", whatever bin/cli holds. Folded into `force`, which
        // already means "this home has a reason to (re)produce the artifact":
        // it takes ownership of an inherited mirror rather than writing through
        // it, and pip/npm/tar skip their presence check under it.
        // Computed under a caller's force too: force decides HOW to install, and
        // the refusal below must still fire when a moved pin did not land.
        String pinMoved = pinMovedSince(dep, store, lock);
        if (pinMoved != null) {
            Log.step("cli: %s pin moved (%s) — reinstalling", dep.name(), pinMoved);
            force = true;
        }
        WriteConfinement.Scope outer = WriteConfinement.declared();
        WriteConfinement.Scope scope = outer.unconfined()
                ? WriteConfinement.forHome(store.root(), "cli install of " + dep.name())
                : outer;
        WriteConfinement.Scope previous = WriteConfinement.declare(scope);
        InstallOutcome outcome;
        Path inherited = null;
        try {
            // The destination, before the fork. Unconditional, because this is
            // the check that keeps bytes from EVER reaching the wrong home
            // rather than noticing afterwards that they did.
            WriteConfinement.requireContainerInside(store.cliBinDir(), store.root(),
                    "the bin/cli handed to the " + id + " backend");
            refuseAForeignDestination(dep, store, id);
            inherited = force ? takeOwnershipOfShim(dep, store) : null;
            try {
                outcome = backend.install(dep, store, skillName, force);
            } catch (dev.skillmanager.policy.CacheGuard.Refused refused) {
                // MRC-8 (#471): a refusal, not a failed download. Same type as
                // the pin refusals so every caller reports it the same way.
                throw new CliRefusedException(
                        refused.mode() == dev.skillmanager.policy.CacheDescription.Mode.NONE
                                ? CliRefusedException.Kind.CACHE_CLASS_NONE
                                : CliRefusedException.Kind.CACHE_CLASS_LINKED,
                        skillName, dep.name(), "cli: " + refused.getMessage());
            } finally {
                if (inherited != null) restoreForeignShim(dep, store, inherited);
            }
            // Backends we do not control write absolute symlinks into bin/cli:
            // `uv tool install` and `npm -g` both do, and neither has a flag for
            // it. An absolute link into the home is the one thing a copy of the
            // home cannot survive, so normalize after every install rather than
            // patching each backend and hoping the next one remembers.
            HomeLinks.relativizeShims(store);
            requireProducedInThisHome(dep, store, id);
        } finally {
            WriteConfinement.restore(previous);
        }
        if (pinMoved != null && outcome != InstallOutcome.INSTALLED && outcome != null) {
            // Refused, not recorded. Returning normally would let the caller
            // write the NEW pin into cli-lock.toml over the OLD binary — the
            // exact silent state this check exists to end.
            throw new CliRefusedException(CliRefusedException.Kind.PIN_MOVED_NOT_REINSTALLED,
                    skillName, dep.name(),
                    "cli: " + dep.name() + "'s declared pin moved (" + pinMoved
                    + ") and the " + id + " backend did not reinstall it (" + outcome
                    + "); bin/cli/" + dep.name() + " still holds the old install");
        }
        if (outcome == null || outcome == InstallOutcome.INSTALLED) {
            // MRC-17 (#496): what the backend just wrote, file by file. A lock
            // row's fingerprint says the INPUTS are unchanged; this is what
            // lets `cache apply` tell that the TREE is.
            ClassTools.recordInstalled(store, dep, skillName);
        }
        return outcome == null ? InstallOutcome.INSTALLED : outcome;
    }

    /**
     * Why {@code dep}'s declaration differs from the one this home's
     * {@code cli-lock.toml} row was installed from, or null. See {@link CliPin}.
     *
     * <p>An unreadable lock is null with a warning, not a failure: it is the
     * same state as a first install, and presence decides it as it always did.
     */
    /** {@code dep}'s row in {@code lock}, or in the file when null; null if unreadable. */
    private static CliLock.Entry currentRow(CliDependency dep, SkillStore store, CliLock lock) {
        try {
            return (lock != null ? lock : CliLock.load(store))
                    .get(dep.backend(), RequestedVersion.of(dep).tool());
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    private static String pinMovedSince(CliDependency dep, SkillStore store, CliLock lock) {
        if (!CliPin.governs(dep)) return null;
        try {
            CliLock.Entry row = (lock != null ? lock : CliLock.load(store))
                    .get(dep.backend(), RequestedVersion.of(dep).tool());
            return CliPin.moved(row, dep);
        } catch (IOException | RuntimeException unreadable) {
            Log.warn("cli: could not read %s to compare %s's pin (%s); presence decides",
                    CliLock.FILENAME, dep.name(), unreadable.getMessage());
            return null;
        }
    }

    /**
     * Refuse before the fork when the slot a producer is about to write is a
     * link into a home this one has no sanction to share with.
     *
     * <h2>Refused, not repaired, and the asymmetry is deliberate</h2>
     *
     * <p>Two different shapes end up in the same slot, and treating them alike
     * is how either the damage or the sharing comes back:
     *
     * <ul>
     *   <li>A <b>sanctioned mirror</b> — a child home's link at its parent's
     *       {@code bin/cli/<name>}, which {@code HomeCloner} recognises through
     *       a live claim or a descent record. That is not a leak, it is the
     *       point of a child home. It is left exactly alone here; on a routine
     *       pass the backend reports it already present and writes nothing.</li>
     *   <li>An <b>unsanctioned</b> link into some other home. A producer handed
     *       that slot writes the OTHER home's bytes, because {@code cat >} and
     *       {@code Files.writeString} both follow the link. That is the HIS-7
     *       escape, measured twice on the operator's real root home. This is a
     *       corrupt home, and the thing that repairs it is {@code sync}'s prune
     *       — not an install quietly rewriting somebody else's file first. So
     *       it is refused with the path and the home named.</li>
     * </ul>
     *
     * <p>Under {@code force} the caller has said this home has a reason to own
     * the artifact, which is the same signal a rebuild carries, so the slot is
     * taken ownership of instead (and restored if the producer fails) — HIS-7's
     * mechanism, reused rather than copied. That covers the one case this method
     * deliberately walks past: a FORCED run over a sanctioned mirror, which
     * would otherwise write through into the parent store.
     */
    private static void refuseAForeignDestination(CliDependency dep, SkillStore store, String id) {
        for (String spelling : producedSpellings(dep)) {
            Path slot = store.cliBinDir().resolve(spelling);
            if (!Files.isSymbolicLink(slot)) continue;
            if (dev.skillmanager.store.HomeCloner.unsanctionedForeignHome(
                    "bin/cli/" + spelling, slot, store.root()) == null) continue;
            WriteConfinement.checkWrite(slot,
                    "the destination handed to the " + id + " backend for " + dep.name());
        }
    }

    /**
     * Refuse when the artifact this install claims to have produced resolves
     * outside the declared roots.
     *
     * <p>Every spelling the dep could have landed as is checked — the declared
     * {@code on_path}, and each backend's declared {@code binary} — because a
     * dep's manifest name and the file it lands as differ often enough that
     * reading only one of them would check the wrong path and pass. That is the
     * same four-spelling problem {@code CliShimPruner.declaredArtifactNames} and
     * {@code CliDependencyCleaner} both solve, and it is solved the same way
     * here on purpose.
     *
     * <p>Uses the WRITE rule ({@link WriteConfinement#checkWrite}), which
     * follows the final component, because that is what the producer's
     * redirection did.
     */
    private static void requireProducedInThisHome(CliDependency dep, SkillStore store, String id) {
        for (String spelling : producedSpellings(dep)) {
            Path produced = store.cliBinDir().resolve(spelling);
            if (!Files.exists(produced, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
            // THE TWO EXEMPTIONS, AND THEY ARE NOT NEW ONES. Asking
            // HomeCloner.unsanctionedForeignHome rather than spelling a second
            // rule means this refuses exactly what `home verify` refuses:
            //
            //   * a SANCTIONED MIRROR is exempt. It still points into the parent
            //     store after this pass because nothing wrote it -- the backend
            //     found it present and declined. Refusing here would refuse the
            //     sharing arrangement itself, on every sync of every child home.
            //   * a path OUTSIDE EVERY HOME is exempt: brew links its cellar
            //     into bin/cli, and CliPresence.providedOutsideEveryHome already
            //     owns the "this is a system tool" case. A guard that refused
            //     those would break every brew-backed dep in every home.
            //
            // What is left is the one thing this ticket is about: an artifact
            // that reaches into ANOTHER Skill Manager home with nothing
            // sanctioning it.
            if (dev.skillmanager.store.HomeCloner.unsanctionedForeignHome(
                    "bin/cli/" + spelling, produced, store.root()) == null) continue;
            WriteConfinement.checkWrite(produced,
                    "the " + id + " backend's artifact for " + dep.name());
        }
    }

    /** The bin/cli basenames one dep could legitimately have landed as. */
    private static java.util.Set<String> producedSpellings(CliDependency dep) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        addSpelling(out, dep.onPath());
        for (CliDependency.InstallTarget target : dep.install().values()) {
            addSpelling(out, target.binary());
        }
        return out;
    }

    private static void addSpelling(java.util.Set<String> out, String value) {
        if (value == null || value.isBlank() || value.contains("/")) return;
        out.add(value);
    }

    /**
     * Take ownership of {@code dep}'s bin/cli slot when THIS home is rebuilding
     * the artifact, so the producer writes a real file here instead of through
     * an inherited symlink into another home.
     *
     * <h2>Called from the REBUILD path only, and that is the whole design</h2>
     *
     * <p>A cloned home inherits {@code bin/cli/<name>} as an absolute symlink
     * into its parent. That is deliberate: they are the parent's artifacts, the
     * agent needs them on PATH, and building artifacts nobody changed is waste.
     * A routine {@code sync} must therefore leave them exactly alone.
     *
     * <p>A REBUILD is the opposite signal. It happens because the agent changed
     * the unit, so this home now has a reason to own the artifact, and
     * replacing the inherited link is the point rather than a side effect.
     * {@link dev.skillmanager.effects.LiveInterpreter#rebuildCliArtifact} is
     * the one caller.
     *
     * <p>An earlier version of this ran from {@code installOne}, which every
     * sync reaches: {@code PlanBuilder.addCli} emits a {@code RunCliInstall}
     * for every declared dep on every pass, so one {@code sync} in a child home
     * would have deleted all five inherited shims and re-provisioned five local
     * venvs — defeating {@code ChildHomeMaterializer.mirrorExistingShim}, whose
     * documented purpose is that the child SHARES the toolchain its parent
     * provisioned. It would also have disagreed with {@code CliShimPruner},
     * which asks {@code HomeCloner.unsanctionedForeignHome} precisely so it does
     * not touch this shape. Two readers of one rule, again.
     *
     * <h2>Restored if the producer fails</h2>
     *
     * <p>Deleting and then failing leaves the home strictly worse than before —
     * the tool is gone where a working parent-owned one stood, and the failure
     * is swallowed by the bulk install path. So the link is recreated when the
     * producer does not replace it.
     *
     * @return what was removed, for {@link #restoreForeignShim} to put back
     */
    public static Path takeOwnershipOfShim(CliDependency dep, SkillStore store) {
        if (dep == null || store == null) return null;
        // dep.onPath() only, and NOT dep.name(): CliPresence.providedByThisHome
        // consults the name for `tar` alone, and CliPresence's own javadoc
        // spends 25 lines on the measurement showing why widening that fallback
        // to the other backends was harmful. Producers write on_path.
        String spelling = "tar".equals(dep.backend()) && dep.onPath() == null
                ? dep.name() : dep.onPath();
        if (spelling == null || spelling.isBlank() || spelling.contains("/")) return null;
        Path at = store.cliBinDir().resolve(spelling);
        // DEF-007's SECOND CALL SITE, and HIS-10 is what made it reachable.
        //
        // `Files.delete(at)` below removes the LINK rather than its target, so
        // this method looks safe — and is, as long as `at` is spelled through
        // directories that are really this home's. Where bin/cli is ITSELF a
        // link at another home's bin/cli, `cliBinDir().resolve(spelling)`
        // resolves into that home and this deletes the other home's entry.
        //
        // Before HIS-10 an inherited link was pruned on a clone's first sync, so
        // it never survived long enough to reach a rebuild. It now survives
        // every sync — which is the point of that ticket — and therefore reaches
        // here. The confinement is asked BEFORE the isSymbolicLink probe because
        // that probe follows bin/cli too, and a question asked through the wrong
        // home is answered about the wrong home.
        WriteConfinement.requireInside(at, store.root(),
                "taking ownership of bin/cli/" + spelling);
        if (!Files.isSymbolicLink(at)) return null;
        Path foreign = CliArtifact.foreignHomeReachedBy(at, store.root());
        if (foreign == null) return null;
        Path target;
        try {
            target = Files.readSymbolicLink(at);
            Files.delete(at);
        } catch (IOException notOurs) {
            Log.warn("cli: could not take ownership of the shim at %s, which resolves into the "
                    + "home at %s; the producer may write through it into that home (%s)",
                    at, foreign, notOurs.getMessage());
            return null;
        }
        // Log.info, not Log.detail: CliShimPruner logs its equivalent deletion
        // at info, and a deletion nobody sees at default verbosity is how this
        // becomes invisible damage.
        Log.info("cli: %s was this home's link into %s; rebuilding it here, so this home owns it",
                spelling, foreign);
        return target;
    }

    /** Put back what {@link #takeOwnershipOfShim} removed, if nothing replaced it. */
    public static void restoreForeignShim(CliDependency dep, SkillStore store, Path removed) {
        if (removed == null || dep == null || store == null) return;
        String spelling = "tar".equals(dep.backend()) && dep.onPath() == null
                ? dep.name() : dep.onPath();
        if (spelling == null || spelling.isBlank() || spelling.contains("/")) return;
        Path at = store.cliBinDir().resolve(spelling);
        if (Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;   // producer wrote
        try {
            Files.createSymbolicLink(at, removed);
            Log.warn("cli: the rebuild of %s produced nothing, so its link into the parent store "
                    + "was put back — this home still does not own that artifact", spelling);
        } catch (IOException cannot) {
            Log.warn("cli: the rebuild of %s produced nothing and its link could not be restored "
                    + "(%s); the tool is missing from this home", spelling, cannot.getMessage());
        }
    }
}
