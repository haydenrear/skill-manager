package dev.skillmanager.cli.installer;

import dev.skillmanager.lock.CliLock;
import dev.skillmanager.lock.Fingerprint;
import dev.skillmanager.lock.Fingerprints;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.policy.CacheDescription;
import dev.skillmanager.policy.CacheResolver;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import dev.skillmanager.util.Log;
import dev.skillmanager.util.Platform;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Run a script bundled inside the skill itself to install a binary into
 * {@code bin/cli/}. The escape hatch for tools that can't be published to
 * pip / npm / brew / a tarball — e.g. a private CLI built from source.
 *
 * <p>Scripts must live under the skill's {@code skill-scripts/}
 * subdirectory. We pin the location so a casual reader auditing a skill
 * for "what can this thing run" only has to glance at one folder, and so
 * a path like {@code script = "../../etc/passwd"} can't exfiltrate the
 * skill root via {@code ..} traversal.
 *
 * <p>TOML form:
 * <pre>
 * [[cli_dependencies]]
 * spec = "skill-script:my-cli"
 * on_path = "my-cli"
 *
 * [cli_dependencies.install.any]
 * script = "install-my-cli.sh"           # path under &lt;skill&gt;/skill-scripts/
 * binary = "my-cli"                       # optional — verified after the script exits
 * args   = ["--prefix", "$BIN_DIR"]      # optional — passed to the script
 * </pre>
 *
 * <p>The script runs with these env vars set, and is expected to drop a
 * binary into {@code SKILL_MANAGER_BIN_DIR}:
 * <ul>
 *   <li>{@code SKILL_MANAGER_BIN_DIR} — {@link SkillStore#cliBinDir()}</li>
 *   <li>{@code SKILL_DIR}             — {@link SkillStore#skillDir(String)} (the skill's source root)</li>
 *   <li>{@code SKILL_SCRIPTS_DIR}     — {@code <SKILL_DIR>/skill-scripts/}</li>
 *   <li>{@code SKILL_NAME}            — the requesting skill's name</li>
 *   <li>{@code SKILL_MANAGER_HOME}    — the store root</li>
 *   <li>{@code SKILL_MANAGER_CACHE_DIR} — scratch space; safe to clone into</li>
 * </ul>
 *
 * <p>Runs arbitrary code from the skill, so the install plan flags this
 * backend as {@code DANGER}.
 *
 * <h3>What the script owes back: the shim resolution rule</h3>
 *
 * <p>Every one of those variables is an absolute path <em>into the home doing
 * the installing</em>, and that is the whole of skill-manager#262: a script
 * that copies {@code $SKILL_DIR} or {@code $SKILL_MANAGER_CACHE_DIR} into the
 * wrapper it writes has resolved the path ONCE, against whichever home
 * happened to be installing, and frozen the answer. Copy that home, symlink
 * its {@code bin/cli} entry from a child, or clone it into a worktree, and the
 * wrapper goes on running the FIRST home's copy while the home it now lives in
 * holds its own, unused. An agent edits a skill in its own home, runs the CLI
 * to check, and sees the old code.
 *
 * <p>So a wrapper this backend installs must obey
 * {@link dev.skillmanager.store.ShimHomeContract#RULE}: derive the home from
 * the shim's own location and name everything under it home-RELATIVE, exactly
 * as {@code bin/launch/*} does. Use the env vars to find things and to compute
 * paths relative to {@code SKILL_MANAGER_HOME}; do not write them into the
 * generated body.
 *
 * <p>This backend cannot enforce that — it forks the script and reads none of
 * the bytes it writes — but it does READ the shims a run touched and warn when
 * one has this home baked in. See {@link #reportFrozenShims} for why that is a
 * warning rather than a failure, and {@code references/skill-scripts.md} for
 * the wrapper recipe.
 *
 * <h3>Re-run semantics</h3>
 *
 * <p>On every {@code install} / {@code sync} / {@code upgrade} pass the
 * planner emits a {@code RunCliInstall} action for every CLI dep — but
 * we don't want to re-execute a skill-script every time a user touches
 * an unrelated skill. So this backend gates re-execution on a
 * <em>content fingerprint</em>: a SHA-256 hash of every byte under the
 * skill's {@code skill-scripts/} subtree, plus the script-relative path
 * and its declared {@code args}. The fingerprint is persisted in the
 * {@link CliLock} entry as {@code install_fingerprint}.
 *
 * <ul>
 *   <li><b>First install</b> — no prior fingerprint; the script runs.</li>
 *   <li><b>{@code sync} / {@code upgrade} with no upstream changes</b> —
 *       fingerprint matches, declared binary is still present in
 *       {@code bin/cli/} → skip.</li>
 *   <li><b>{@code sync} / {@code upgrade} after upstream advances</b> —
 *       if the merge changed any file under {@code skill-scripts/}, the
 *       fingerprint flips and the script reruns. Files outside
 *       {@code skill-scripts/} (e.g. {@code SKILL.md}) don't trigger a
 *       rerun. Add args to the fingerprint via {@code install.<platform>.args}
 *       so changing a flag re-fires too.</li>
 *   <li><b>Manual {@code rm} of the binary</b> — declared binary missing
 *       → script reruns even if the fingerprint matches (recovery
 *       path).</li>
 *   <li><b>Explicit replay</b> - {@code install --force-scripts} and
 *       {@code sync --force-scripts} bypass the fingerprint/binary-present
 *       skip for {@code skill-script:} deps. Policy gates still run before
 *       the script executes.</li>
 * </ul>
 *
 * <h3>Mode {@code shared} (MRC-7, #470)</h3>
 *
 * <p>When the home's cache description resolves {@code skill-script} to
 * {@code shared} for the unit, a run that is not skipped does not execute the
 * script in the home. It asks the per-user {@link SharedStore} for the entry
 * keyed by the unit, the tool, the platform, the install fingerprint and the
 * unit's bytes, and materializes that entry into the home. Only a miss runs the
 * script, and then into the store's staging directory: see
 * {@link #installShared}. Every other mode takes the path above unchanged.
 */
public final class SkillScriptBackend implements InstallerBackend {

    /**
     * Conventional directory inside a skill where scripts driven by
     * the {@code skill-script:} CLI backend live. Scripts MUST be under
     * this dir — the resolver rejects any path that escapes via
     * {@code ..}.
     */
    public static final String SCRIPTS_DIRNAME = "skill-scripts";

    /** The home directory of the tools class, which only these scripts write. */
    static final String TOOLS_DIRNAME = "tools";

    @Override public String id() { return "skill-script"; }

    /**
     * Always reports available — the script handles its own toolchain
     * (we can't introspect a host shell without running it). Skipping
     * here would silently swallow the install; let the script fail
     * loudly instead so the operator can see what's missing.
     */
    @Override public boolean available() { return true; }

    @Override
    public InstallOutcome install(CliDependency dep, SkillStore store, String skillName)
            throws IOException {
        return install(dep, store, skillName, false);
    }

    @Override
    public InstallOutcome install(CliDependency dep, SkillStore store, String skillName,
                                  boolean force) throws IOException {
        Fs.ensureDir(store.cliBinDir());

        CliDependency.InstallTarget target = pickTarget(dep);
        if (target == null || target.script() == null || target.script().isBlank()) {
            Log.warn("cli: skill-script %s has no install target with a 'script' field "
                    + "(needed under [cli_dependencies.install.<platform>])", dep.name());
            return InstallOutcome.SKIPPED;
        }

        // Resolve the script path under <skillRoot>/skill-scripts/.
        // skillRoot is where the bytes land after CommitUnitsToStore
        // copies the staged source to the store. Plugins fall back to
        // the plugins/ subtree so a plugin can ship CLI deps too.
        ResolvedScript resolved = resolveScript(store, skillName, target.script());
        Path script = resolved.script;
        Path skillRoot = resolved.skillRoot;
        Path scriptsDir = resolved.scriptsDir;

        // Fingerprint-based skip. Compare the current scripts-tree hash
        // against what the lock recorded last successful run. If the
        // bytes haven't changed AND the binary is still where the
        // script left it, skip. The on_path-only check that lived here
        // before would short-circuit forever after the first install
        // (since bin/cli/ is on the user's PATH), so a script edit
        // never rebuilt — see ticket comment in the class javadoc.
        String currentFingerprint = fingerprintScripts(scriptsDir, target.script(), target.args());
        CliLock lock = CliLock.load(store);
        String requestedTool = dev.skillmanager.lock.RequestedVersion.of(dep).tool();
        CliLock.Entry prev = lock.get(id(), requestedTool);
        if (!force
                && prev != null
                && prev.installFingerprint() != null
                && prev.installFingerprint().equals(currentFingerprint)
                && declaredBinaryStillPresent(target, store)) {
            // The fingerprint matched and the declared binary is where the
            // last run left it: nothing ran. A state, not an event.
            Log.detail("✓ cli: skill-script %s — scripts unchanged since last install "
                    + "(skipping)", dep.name());
            return InstallOutcome.ALREADY_PRESENT;
        }
        if (force) {
            Log.step("cli: skill-script %s - force rerun requested", dep.name());
        }
        // MRC-8 (#471): the script is about to run. Its environment under
        // cache/ linked to the parent home, or left out, is not written; and
        // because a script is unbounded and tools/ is where one may write, a
        // linked tools/ refuses it too.
        dev.skillmanager.policy.CacheGuard.requireWritable(store,
                "skill-script install of " + dep.name(),
                dev.skillmanager.policy.CacheDescription.CacheClass.SKILL_SCRIPT);
        dev.skillmanager.policy.CacheGuard.requireNotLinked(store,
                "skill-script install of " + dep.name(),
                dev.skillmanager.policy.CacheDescription.CacheClass.TOOLS);

        String slot = slot(skillName, dep);
        if (resolvesShared(store, skillName, dep)) {
            InstallOutcome shared = installShared(dep, store, skillName, target, resolved,
                    currentFingerprint, slot);
            // Null: the entry cannot stand in this home. Said so already; the
            // home builds its own tree, as mode private would.
            if (shared != null) return shared;
        }

        Fs.makeExecutable(script);

        List<String> cmd = new ArrayList<>();
        cmd.add(script.toString());
        if (target.args() != null) cmd.addAll(target.args());

        Map<String, String> env = scriptEnv(store, skillName, store.root(), store.cliBinDir(),
                store.cacheDir(), skillRoot, scriptsDir);

        Path logPath = skillScriptLogPath(store, skillName, dep.name());
        Log.step("cli: skill-script %s — running %s", dep.name(), script);
        Log.step("cli: skill-script %s — writing output to %s", dep.name(), logPath);
        // OHV-9 (#367, DEF-OHV-011): a bin/cli link into another home is taken
        // out of the script's way before it runs. `cat >"$SKILL_MANAGER_HOME/bin/cli/x"`
        // follows a link, and that is how deploy-helm's installer, run in a
        // project home, rewrote the operator's root shims. With the link gone
        // the script writes this home's own file; links it did not replace are
        // put back in the finally, and a foreign target that changed anyway
        // fails the install below. See ForeignBinLinks.
        ForeignBinLinks foreign = ForeignBinLinks.detach(store, "skill-script " + dep.name());
        Map<String, Long> binBefore = binStamps(store);
        // The script is about to write this home's tree itself, so a tree the
        // home had taken from the shared store stops being that entry's bytes
        // with the script's first write.
        //
        // MRC-17 (#496): the reference used to be released only after the
        // script had SUCCEEDED. A script that wrote into the tree and then
        // failed left the home's record and the store's reference still
        // claiming the entry for bytes that were no longer it. Released before
        // the run, the record is true whether the script succeeds or fails.
        releaseSharedReference(store, slot);
        int rc;
        try {
            rc = Shell.runToLog(cmd, env, logPath);
        } finally {
            foreign.restore();
        }
        // Before the exit code: a script that wrote into another home and then
        // failed has done the worse thing, and that is what must be read first.
        foreign.requireNoForeignWrite();
        reportFrozenShims(dep, store, binBefore);
        if (rc != 0) {
            throw new IOException("skill-script " + dep.name() + " exited " + rc
                    + " (log: " + logPath + ")" + failureTail(logPath, 40));
        }
        // Optional verification: if the user told us which binary the
        // script produces, fail fast when it's missing rather than
        // claiming success and letting a downstream `EnsureTool`
        // surface a confusing "not on PATH" later.
        if (target.binary() != null && !target.binary().isBlank()) {
            Path produced = store.cliBinDir().resolve(target.binary());
            if (!Files.isExecutable(produced)) {
                throw new IOException("skill-script " + dep.name()
                        + " exited 0 but did not produce executable "
                        + produced + " (declared binary='" + target.binary() + "')");
            }
            Log.ok("cli: installed %s -> %s", dep.name(), produced);
        } else {
            Log.ok("cli: skill-script %s completed (no 'binary' declared — "
                    + "skipping post-run verification)", dep.name());
        }
        return InstallOutcome.INSTALLED;
    }

    /**
     * The environment a script runs with. {@code home} is the directory the
     * script is told is the home: the home itself, or the store's staging view
     * of it for a shared build.
     */
    private static Map<String, String> scriptEnv(SkillStore store, String skillName, Path home,
                                                 Path binDir, Path cacheDir,
                                                 Path skillRoot, Path scriptsDir) {
        Map<String, String> env = new LinkedHashMap<>();
        // The shared package stores go in first so the four SKILL_MANAGER_*
        // variables below still win on a collision. A skill-script is the one
        // installer whose body this codebase does not control — it may reach
        // for uv, for `python -m venv` + pip, or for npm — so it gets all
        // three content-addressed stores plus UV_LINK_MODE rather than
        // whichever one we guessed it uses. SKILL_MANAGER_CACHE_DIR below is
        // NOT one of these: it is this home's private staging and
        // skill-script install root, an install target, and stays per-home.
        env.putAll(dev.skillmanager.pm.PackageCaches.sharedEnvEnsured(store.venvsDir()));
        env.put("SKILL_MANAGER_BIN_DIR", binDir.toString());
        env.put("SKILL_MANAGER_HOME", home.toString());
        env.put("SKILL_MANAGER_CACHE_DIR", cacheDir.toString());
        env.put("SKILL_DIR", skillRoot.toString());
        env.put("SKILL_SCRIPTS_DIR", scriptsDir.toString());
        env.put("SKILL_NAME", skillName);
        env.put("SKILL_PLATFORM", Platform.currentKey());
        return env;
    }

    // ------------------------------------------------------------ mode shared

    /** The home's name for one skill-script environment in the shared store. */
    static String slot(String unitName, CliDependency dep) {
        return unitName + "--" + dep.name();
    }

    /**
     * Whether the home's cache description resolves {@code skill-script} to
     * {@code shared} for this unit. A description that cannot be read decides
     * nothing: the home behaves as mode private and says why.
     */
    private static boolean resolvesShared(SkillStore store, String unitName, CliDependency dep) {
        try {
            return CacheResolver.forHome(store)
                    .resolve(CacheDescription.CacheClass.SKILL_SCRIPT, unitName).mode()
                    == CacheDescription.Mode.SHARED;
        } catch (IOException | RuntimeException unreadable) {
            Log.warn("cli: skill-script %s — could not read this home's cache description (%s); "
                    + "installing privately", dep.name(), unreadable.getMessage());
            return false;
        }
    }

    /**
     * What a shared entry is keyed by: the install fingerprint, and what that
     * fingerprint does not cover but the built tree depends on — which unit and
     * tool it is for, the platform it was built on, and the unit's bytes
     * outside {@code skill-scripts/} (a script that installs the unit's own
     * package builds a different tree from different sources).
     */
    static String storeFingerprint(String unitName, CliDependency dep, String installFingerprint,
                                   Path unitRoot) throws IOException {
        return storeFingerprint(unitName, dep, installFingerprint, unitRoot, false);
    }

    /**
     * @param capturesTools whether the entry also holds what the script wrote
     *        under {@code tools/} (MRC-9: the tools class in mode shared). Such
     *        an entry has other outputs than one built without, so it is
     *        another key; an entry built without keeps the key it had.
     */
    static String storeFingerprint(String unitName, CliDependency dep, String installFingerprint,
                                   Path unitRoot, boolean capturesTools) throws IOException {
        Fingerprints fp = Fingerprints.scheme("shared-store-skill-script-v1")
                .field("unit", unitName)
                .field("tool", dep.name())
                .field("platform", Platform.currentKey())
                .field("install", installFingerprint);
        if (capturesTools) fp.field("outputs", "cache,bin/cli,tools");
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(unitRoot, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(
                    Path dir, java.nio.file.attribute.BasicFileAttributes attrs) {
                String name = dir.getFileName().toString();
                // Not inputs: git's own store, bytecode Python writes back, and
                // environments built inside the unit, whose files spell the
                // home they stand in and so differ in every home.
                //
                // MRC-17 (#496): nor what a packaging run leaves in the unit it
                // installs. The script runs with SKILL_DIR naming the live
                // unit, so `pip install -e "$SKILL_DIR"` writes <name>.egg-info
                // (and setuptools .eggs) into it; those were hashed, so the
                // next key over the same unit differed and a forced run
                // published a second entry instead of materializing the first.
                // Only names no author writes by hand: `build` and `dist` are
                // ordinary directory names and stay inputs.
                return name.equals(".git") || name.equals("__pycache__")
                        || name.equals(".venv") || name.equals("node_modules")
                        || name.equals(".eggs") || name.endsWith(".egg-info")
                        ? java.nio.file.FileVisitResult.SKIP_SUBTREE
                        : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(
                    Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                String name = file.getFileName().toString();
                // Bytecode written beside its source (MRC-17), as __pycache__ above.
                if (name.endsWith(".pyc") || name.endsWith(".pyo")) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                if (attrs.isRegularFile()) files.add(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        for (Path file : files) {
            fp.file("unit-file", unitRoot.relativize(file).toString().replace('\\', '/'), file);
        }
        return fp.hex();
    }

    /**
     * The shared store key, and the install fingerprint behind it, that
     * {@link #installShared} would use for {@code dep} in {@code store} now.
     * For {@code cache apply} (MRC-11), which publishes a tree this home
     * already built instead of running the script again.
     *
     * @param capturesTools as {@link #storeFingerprint(String, CliDependency, String, Path, boolean)}
     */
    static StoreIdentity storeIdentity(SkillStore store, String unitName, CliDependency dep,
                                       boolean capturesTools) throws IOException {
        CliDependency.InstallTarget target = pickTarget(dep);
        if (target == null || target.script() == null || target.script().isBlank()) {
            throw new IOException("skill-script " + dep.name() + " declares no install script");
        }
        ResolvedScript resolved = resolveScript(store, unitName, target.script());
        String install = fingerprintScripts(resolved.scriptsDir, target.script(), target.args());
        return new StoreIdentity(new SharedStore.Key(
                CacheDescription.CacheClass.SKILL_SCRIPT.wire(),
                storeFingerprint(unitName, dep, install, resolved.skillRoot, capturesTools)),
                install, target.binary());
    }

    /** @see #storeIdentity */
    record StoreIdentity(SharedStore.Key key, String installFingerprint, String binary) {}

    /**
     * Take this environment from the shared store, building the entry first
     * when the store does not hold it.
     *
     * <h2>A hit runs nothing</h2>
     *
     * <p>The entry's outputs — the {@code cache/} trees and {@code bin/cli}
     * shims the script wrote when the entry was built — are copied into this
     * home copy-on-write and re-anchored to it. No script runs and no log is
     * written under {@code logs/skill-scripts/}.
     *
     * <h2>A miss builds into the store, not into the home</h2>
     *
     * <p>The script is run with {@code SKILL_MANAGER_HOME} naming a staging
     * directory in the store that looks like this home: {@code cache/} and
     * {@code bin/cli/} are empty and the script's to write, and every other
     * entry of the home is a link to the home's own, so the unit, the bundled
     * package managers and anything else the script reads are where it expects
     * them. What the script wrote under {@code cache/} and {@code bin/cli/} is
     * the entry. The links are removed before the entry is published.
     *
     * <p>A script that writes anywhere else — another directory of the home,
     * or outside it — has written something the entry does not hold, and the
     * next home to materialize the entry will not have it. Such a unit should
     * leave the class private; a script that does not write its declared
     * binary into {@code bin/cli} is refused here with that advice.
     *
     * <h2>A forced run does not rebuild the entry</h2>
     *
     * <p>An entry is never modified. {@code --force-scripts} over an unchanged
     * fingerprint materializes the entry again; changed inputs are a new entry.
     *
     * @return the outcome, or null when the entry cannot stand in this home and
     *         the caller should install privately
     */
    private InstallOutcome installShared(CliDependency dep, SkillStore store, String skillName,
                                         CliDependency.InstallTarget target,
                                         ResolvedScript resolved, String installFingerprint,
                                         String slot) throws IOException {
        SharedStore shared = SharedStore.open();
        // MRC-9 (#472): the tools class has no build of its own. Its trees are
        // written by these scripts, so in mode shared they are part of the
        // script's entry.
        boolean capturesTools = SharedToolTree.resolvesShared(store,
                CacheDescription.CacheClass.TOOLS, skillName, "skill-script " + dep.name());
        SharedStore.Key key = new SharedStore.Key(
                CacheDescription.CacheClass.SKILL_SCRIPT.wire(),
                storeFingerprint(skillName, dep, installFingerprint, resolved.skillRoot,
                        capturesTools));
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("unit", skillName);
        facts.put("tool", dep.name());
        facts.put("platform", Platform.currentKey());
        facts.put("install_fingerprint", installFingerprint);
        if (capturesTools) facts.put("captures", "tools");

        Map<String, Long> binBefore = binStamps(store);
        SharedStore.Materialization made;
        try {
            made = shared.obtain(key, slot, store.root(), store.root(), facts,
                    staging -> buildIntoStore(staging, dep, store, skillName, target, resolved,
                            capturesTools));
        } catch (SharedStore.NotRelocatableException cannot) {
            Log.warn("cli: skill-script %s — %s. Installing it privately in this home instead.",
                    dep.name(), cannot.getMessage());
            return null;
        }
        if (made.built()) {
            Log.ok("cli: skill-script %s — built shared store entry %s and materialized it "
                    + "into this home", dep.name(), shortKey(key));
        } else {
            Log.ok("cli: skill-script %s — materialized from shared store entry %s "
                    + "(no install script run)", dep.name(), shortKey(key));
        }
        // The copy names this home by absolute path wherever the build named
        // its own; the same rewrite a private install gets makes a shim derive
        // the home from where it stands. A copied shim keeps the entry's
        // timestamp, so every shim this entry provides is looked at, stamp or not.
        for (String output : made.outputs()) {
            Path placed = store.root().resolve(output);
            if (placed.getParent().equals(store.cliBinDir())) {
                binBefore.remove(placed.getFileName().toString());
            }
        }
        reportFrozenShims(dep, store, binBefore);

        if (target.binary() != null && !target.binary().isBlank()) {
            Path produced = store.cliBinDir().resolve(target.binary());
            if (!Files.isExecutable(produced)) {
                throw new IOException("skill-script " + dep.name() + ": shared store entry "
                        + key + " did not provide executable " + produced
                        + " (declared binary='" + target.binary() + "')");
            }
        }
        return InstallOutcome.INSTALLED;
    }

    private static String shortKey(SharedStore.Key key) {
        return key.cacheClass() + "/" + key.fingerprint().substring(0, 12);
    }

    /**
     * Run the script against a staging view of this home and say what it
     * wrote. See {@link #installShared}.
     */
    private List<String> buildIntoStore(Path staging, CliDependency dep, SkillStore store,
                                        String skillName, CliDependency.InstallTarget target,
                                        ResolvedScript resolved, boolean capturesTools)
            throws IOException {
        Path home = store.root().toAbsolutePath().normalize();
        Path cache = staging.resolve(home.relativize(store.cacheDir().toAbsolutePath().normalize()));
        Path bin = staging.resolve(home.relativize(store.cliBinDir().toAbsolutePath().normalize()));
        Files.createDirectories(cache);
        Files.createDirectories(bin);
        List<Path> view = new ArrayList<>();
        // tools/ in mode shared: a directory of the staging view the script
        // writes into, holding links to the tools the home already has so a
        // script that reads one finds it. What is left when the links are
        // removed is what this script wrote.
        Path tools = staging.resolve(TOOLS_DIRNAME);
        if (capturesTools) {
            Files.createDirectories(tools);
            linkView(home.resolve(TOOLS_DIRNAME), tools, view);
        }
        linkView(home, staging, view);
        linkView(store.cliBinDir().getParent(), bin.getParent(), view);

        try {
            Path script = viewOf(home, staging, resolved.script);
            Fs.makeExecutable(resolved.script);
            List<String> cmd = new ArrayList<>();
            cmd.add(script.toString());
            if (target.args() != null) cmd.addAll(target.args());
            Map<String, String> env = scriptEnv(store, skillName, staging, bin, cache,
                    viewOf(home, staging, resolved.skillRoot),
                    viewOf(home, staging, resolved.scriptsDir));

            Path logPath = skillScriptLogPath(store, skillName, dep.name());
            Log.step("cli: skill-script %s — building shared store entry with %s",
                    dep.name(), resolved.script);
            Log.step("cli: skill-script %s — writing output to %s", dep.name(), logPath);
            int rc = Shell.runToLog(cmd, env, logPath);
            if (rc != 0) {
                throw new IOException("skill-script " + dep.name() + " exited " + rc
                        + " (log: " + logPath + ")" + failureTail(logPath, 40));
            }
        } finally {
            for (Path link : view) {
                if (Files.isSymbolicLink(link)) Files.delete(link);
            }
        }

        if (target.binary() != null && !target.binary().isBlank()
                && !Files.isExecutable(bin.resolve(target.binary()))) {
            throw new IOException("skill-script " + dep.name() + " exited 0 but did not write "
                    + "executable bin/cli/" + target.binary() + " under $SKILL_MANAGER_HOME "
                    + "(or $SKILL_MANAGER_BIN_DIR), so what it built cannot be shared. Set "
                    + "skill-script to private for this unit or home (`skill-manager cache set "
                    + "skill-script private`).");
        }
        List<String> outputs = new ArrayList<>();
        for (Path dir : capturesTools ? List.of(cache, bin, tools) : List.of(cache, bin)) {
            try (var entries = Files.list(dir)) {
                for (Path entry : entries.sorted().toList()) {
                    outputs.add(staging.relativize(entry).toString().replace('\\', '/'));
                }
            }
        }
        return outputs;
    }

    /**
     * Link every entry of {@code real} that {@code view} does not already hold
     * into {@code view}, recording each link made.
     */
    private static void linkView(Path real, Path view, List<Path> made) throws IOException {
        if (!Files.isDirectory(real)) return;
        try (var entries = Files.list(real)) {
            for (Path entry : entries.toList()) {
                Path link = view.resolve(entry.getFileName().toString());
                if (Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                Files.createSymbolicLink(link, entry.toAbsolutePath().normalize());
                made.add(link);
            }
        }
    }

    /** {@code path} as the staging view spells it, when it is inside the home. */
    private static Path viewOf(Path home, Path staging, Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        return absolute.startsWith(home) ? staging.resolve(home.relativize(absolute)) : absolute;
    }

    /** This home rebuilt the slot's tree itself: it no longer references a store entry. */
    private static void releaseSharedReference(SkillStore store, String slot) {
        try {
            SharedStore.release(store.root(),
                    CacheDescription.CacheClass.SKILL_SCRIPT.wire(), slot);
        } catch (IOException | RuntimeException failed) {
            Log.warn("cli: could not release this home's shared store reference for %s: %s",
                    slot, failed.getMessage());
        }
    }

    /**
     * Every entry of {@code bin/cli/} and when it was last written, so the
     * caller can tell what the script it is about to run TOUCHED.
     *
     * <p>Names and stamps rather than a content hash: the question is only
     * "which of these did this run write", the answer has to be cheap enough
     * to take on every install, and a script that rewrites a wrapper with
     * identical bytes has changed nothing worth reporting. Links are stamped
     * without following them — a symlink into another home is the shape whose
     * TARGET must not be read.
     */
    private static Map<String, Long> binStamps(SkillStore store) {
        Map<String, Long> out = new LinkedHashMap<>();
        Path bin = store.cliBinDir();
        if (!Files.isDirectory(bin)) return out;
        try (java.util.stream.Stream<Path> entries = Files.list(bin)) {
            for (Path entry : entries.toList()) {
                try {
                    out.put(entry.getFileName().toString(),
                            Files.getLastModifiedTime(entry, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                    .toMillis());
                } catch (IOException gone) {
                    // Raced or unreadable. Absent from the map reads as "new",
                    // which errs toward looking at it rather than past it.
                }
            }
        } catch (IOException cannotList) {
            Log.detail("cli: could not list %s to check shim conformance: %s",
                    bin, cannotList.getMessage());
        }
        return out;
    }

    /**
     * Say so when a script just wrote a shim that has THIS HOME frozen into it.
     *
     * <h2>Why this is the only enforcement point there can be</h2>
     *
     * <p>The wrapper's bytes are the unit author's, not this codebase's:
     * {@code install} forks the script and its only post-conditions are exit 0
     * and the optional {@code binary} check, so nothing here inspects,
     * rewrites or wraps what it writes. That is deliberate — a backend that
     * rewrote author-supplied shell would be a worse problem than the one it
     * solved. What is left is to READ the result and to say, once, at the
     * moment the author can act on it.
     *
     * <h2>A warning and not a failure</h2>
     *
     * <p>The shim works. It runs the right code in the home it was just
     * written into, and it goes wrong only later, in a home that does not
     * exist yet. Failing the install would break every already-shipped unit
     * that writes an absolute wrapper — including ones whose homes are never
     * copied and for which the freeze is harmless — over a defect that has not
     * happened. So the install proceeds and the reader is told what will
     * happen if this home is ever cloned, symlinked from, or used as a parent.
     *
     * <p>{@link ShimHomeContract#check} is the same rule read from the other
     * end, after the copy; this is the only place it can be read BEFORE.
     */
    private static void reportFrozenShims(CliDependency dep, SkillStore store,
                                          Map<String, Long> before) {
        Path bin = store.cliBinDir();
        for (Map.Entry<String, Long> now : binStamps(store).entrySet()) {
            Long was = before.get(now.getKey());
            if (was != null && was.equals(now.getValue())) continue;
            Path shim = bin.resolve(now.getKey());
            if (Files.isSymbolicLink(shim) || !Files.isRegularFile(shim)) continue;
            // OHV-4 (#341): gated on what the REWRITE can re-anchor (every line
            // after the shebang, comments included), so a shim the installer
            // wrote with the token on one line and this home spelled literally
            // on its exec line is re-anchored HERE, at write time, instead of
            // surviving as the half-rewritten shape DEF-OHV-001 measured on the
            // root home. `frozen` is the DETECTOR's answer (what home repair
            // would report: comment lines excluded) and only it is warned on.
            List<String> frozen = dev.skillmanager.store.ShimHomeContract
                    .frozenHomeLines(store.root(), shim);

            // FIX IT, don't only name it. The installer that wrote this shim
            // is the unit's own and is not ours to change; the FILE is, and
            // rewriting it to derive the home from its own location costs the
            // shim nothing where it stands and makes a copy of the home work.
            // See ShimHomeContract.selfDerivingRewrite for what it refuses.
            String rewritten = dev.skillmanager.store.ShimHomeContract
                    .selfDerivingRewrite(store.root(), shim);
            if (rewritten == null && frozen.isEmpty()) continue;
            if (rewritten != null) {
                try {
                    // Preserve the stamp: binStamps() uses mtime to decide
                    // which shims this install touched, and bumping it would
                    // make the next pass re-examine a file we just settled.
                    java.nio.file.attribute.FileTime stamp =
                            Files.getLastModifiedTime(shim);
                    Files.writeString(shim, rewritten);
                    Files.setLastModifiedTime(shim, stamp);
                    Log.info("cli: rewrote bin/cli/%s to resolve the home it is standing in "
                                    + "(it had this home's absolute path baked in, which a "
                                    + "copy of the home would not have)",
                            now.getKey());
                    continue;
                } catch (IOException io) {
                    Log.warn("cli: could not rewrite bin/cli/%s (%s); reporting the freeze "
                            + "instead", now.getKey(), io.getMessage());
                }
            }
            // Only what `home repair` would report: a comment-only spelling
            // the rewrite could not write is prose, not a freeze.
            if (frozen.isEmpty()) continue;
            Log.warn("cli: skill-script %s wrote bin/cli/%s with this home's absolute path "
                            + "baked in (%s). %s — copy that shim into another home and it "
                            + "will still run THIS one's copy. Derive the home from the shim's "
                            + "own location instead: see the skill-script reference, "
                            + "\"Writing a wrapper that survives being copied\".",
                    dep.name(), now.getKey(), String.join(", ", frozen),
                    dev.skillmanager.store.ShimHomeContract.RULE);
        }
    }

    /**
     * SHA-256 over the entire {@code skill-scripts/} tree of the unit, the
     * script's path-under-scriptsDir, and its arg list — the
     * {@code skill-script-v1} scheme, unchanged byte for byte by ARTI-04.
     *
     * <p>This was a {@code public static fingerprintFor} that
     * {@code CliInstallRecorder} and {@code LiveInterpreter} each reached for
     * from behind their own {@code "skill-script".equals(backend)} branch. It
     * is now the {@link InstallerBackend#fingerprint} implementation, and
     * nothing outside this class names it.
     *
     * <p><b>The digest is deliberately identical to what it was.</b> Every
     * {@code install_fingerprint} already written to every home came from this
     * scheme, and this backend GATES on it — a changed digest re-runs an
     * arbitrary installer script, on every home on the machine, at the next
     * sync. Re-expressing the encoding through {@link Fingerprints} therefore
     * had to be a refactor and not a revision, which is what
     * {@code InstallerFingerprintTest}'s golden vector pins: a hex constant
     * computed independently from the documented encoding rather than read back
     * out of this method. It is also this change's entire answer to "does the
     * ledger need a migration" — no recorded value moves, so it does not.
     */
    @Override
    public Fingerprint fingerprint(CliDependency dep, SkillStore store, String unitName) {
        CliDependency.InstallTarget target = pickTarget(dep);
        if (target == null || target.script() == null || target.script().isBlank()) {
            return Fingerprint.gap("skill-script " + dep.name() + " declares no 'script' under "
                    + "[cli_dependencies.install.<platform>], so there is no scripts tree to hash");
        }
        try {
            ResolvedScript resolved = resolveScript(store, unitName, target.script());
            // RESOLVED: this is the one scheme whose digest is over bytes read
            // off this home's disk, so it moves when the artifact moves even
            // though the declaration did not.
            return Fingerprint.resolved(
                    fingerprintScripts(resolved.scriptsDir, target.script(), target.args()),
                    "skill-scripts/ tree bytes + script path + declared args");
        } catch (IOException e) {
            // The unit's bytes are not in this store (first install, or a home
            // that never committed the unit). Not "current" — unknown, said so.
            return Fingerprint.gap("cannot read " + unitName + "'s " + SCRIPTS_DIRNAME
                    + "/ in this home: " + e.getMessage());
        }
    }

    /**
     * The script path, its args and the git tree of {@code skill-scripts/}, when
     * that subtree is exactly what HEAD holds (#450). Tree rather than commit, so a
     * commit elsewhere in the unit does not send the reader back to the bytes.
     *
     * <p>Never consulted to decide a re-run: {@link #install} gates on the bytes.
     * A file git ignores is not in this answer, the owner's rule for a unit's
     * identity, and a dirty subtree has no answer at all.
     */
    @Override
    public java.util.Optional<String> gitInputs(CliDependency dep, SkillStore store, String unitName) {
        CliDependency.InstallTarget target = pickTarget(dep);
        if (target == null || target.script() == null || target.script().isBlank()) {
            return java.util.Optional.empty();
        }
        ResolvedScript resolved;
        try {
            resolved = resolveScript(store, unitName, target.script());
        } catch (IOException notHere) {
            return java.util.Optional.empty();
        }
        // The checkout is the unit's root; on the contained-skill rung that is
        // the plugin, above the skill root the script resolved to.
        Path unitRoot = resolved.skillRoot.equals(store.unitDir(unitName, dev.skillmanager.model.UnitKind.SKILL))
                ? resolved.skillRoot : store.unitDir(unitName, dev.skillmanager.model.UnitKind.PLUGIN);
        String rel = unitRoot.relativize(resolved.scriptsDir).toString().replace('\\', '/');
        return dev.skillmanager.source.GitOps.cleanTree(unitRoot, rel)
                .map(tree -> Fingerprints.scheme("skill-script-git-v1")
                        .field("script", target.script())
                        .fields("arg", target.args())
                        .field("tree", tree)
                        .hex());
    }

    /**
     * Hash every file under {@code scriptsDir} (recursive, lexical
     * order on relative paths) plus the {@code script} path-spec and
     * the {@code args} list. Lexical sort makes the hash deterministic
     * regardless of filesystem walk order.
     */
    static String fingerprintScripts(Path scriptsDir, String scriptRel, List<String> args)
            throws IOException {
        Fingerprints fp = Fingerprints.scheme("skill-script-v1")
                .field("script", scriptRel)
                .fields("arg", args);
        if (Files.isDirectory(scriptsDir)) {
            List<Path> files;
            try (var s = Files.walk(scriptsDir)) {
                files = s.filter(Files::isRegularFile).sorted().toList();
            }
            for (Path f : files) {
                String rel = scriptsDir.relativize(f).toString().replace('\\', '/');
                fp.file("file", rel, f);
            }
        }
        return fp.hex();
    }

    /**
     * Whether the binary this script declares is still USABLE from this home —
     * not merely still a file.
     *
     * <p>This was {@code Files.isExecutable(bin/cli/<binary>)}, and that is the
     * fifth instance of the proxy-check defect, failing on the artifact's
     * SHAPE. A clone skips {@code cache/}, so:
     *
     * <ul>
     *   <li>{@code skill-dev}, a SYMLINK into {@code cache/uv-tools/…},
     *       dangles; {@code isExecutable} follows and answers false; the script
     *       reran and the tool healed.</li>
     *   <li>{@code computeq}, a generated bash WRAPPER whose body execs
     *       {@code <home>/cache/skill-script-deploy-helm-computeq/venv/bin/computeq},
     *       is itself a perfectly fine executable; {@code isExecutable}
     *       answered true and the script was skipped forever.</li>
     * </ul>
     *
     * <p>Same home, same sync, opposite outcomes, decided by nothing but which
     * shape the installer happened to produce — and seven of ten shims in a
     * real home are wrappers. {@link CliArtifact} is the one predicate now, and
     * it asks the question {@code home verify} already refuses on. See that
     * class for what it does not cover.
     */
    private static boolean declaredBinaryStillPresent(CliDependency.InstallTarget target,
                                                      SkillStore store) {
        if (target.binary() == null || target.binary().isBlank()) {
            // No binary declared = nothing to verify; fingerprint
            // alone decides re-run.
            return true;
        }
        return CliArtifact.usableInHome(store, target.binary());
    }

    private record ResolvedScript(Path script, Path skillRoot, Path scriptsDir) {}

    /**
     * Resolve {@code script} under {@code <unit>/skill-scripts/} for
     * either a skill or a plugin install. The {@code script} value is a
     * path relative to the {@code skill-scripts/} dir — {@code "install.sh"}
     * or {@code "subdir/install.sh"} — and may not contain {@code ..}
     * segments that escape that dir.
     *
     * <h2>SI-11-DF-01: the rung a contained skill's installer lives on</h2>
     *
     * <p>A {@code skill-script:} installer is resolved by the INSTALLED
     * UNIT's name, never by the declaring skill's. {@code PluginUnit.unionCli}
     * flattens every contained skill's {@code cli_dependencies} onto the
     * plugin, and {@code CliDependency} carries no field saying which skill
     * declared it, so by the time this runs {@code spec-double-2} is not a
     * name anybody still has — only {@code tla-spec-dev} is.
     *
     * <p>With two rungs that made a dep on a contained skill UNSPELLABLE.
     * Installing the tla-spec-dev plugin from git reported, on every fresh
     * home:
     *
     * <pre>
     *   ✓ cli: 15 installed, 2 failed
     *   ✗ cli: tlc2 install failed for tla-spec-dev — skill-script not found:
     *         &lt;home&gt;/skills/tla-spec-dev/skill-scripts/install-tlc2.sh
     * </pre>
     *
     * <p>and the error named the STANDALONE rung it probed first, which is why
     * this read as a migration leftover rather than as an unsupported shape.
     * {@code references/dependencies.md} tells authors to declare deps as close
     * as possible to the capability that uses them, with no carve-out saying
     * {@code skill-script:} is the one backend that cannot be.
     *
     * <p>So a third rung: {@code plugins/<unit>/skills/<contained>/skill-scripts/}.
     * It is probed LAST, after both existing rungs, so nothing that resolves
     * today resolves anywhere else — a plugin that keeps its installers at its
     * own root (which is what tla-spec-dev now does, and what the docs
     * prescribe) never reaches this code. Contained skills are probed in sorted
     * order so a plugin carrying the same script name in two skills resolves
     * the same way twice.
     *
     * <p>{@code SKILL_DIR} for a hit here is the CONTAINED SKILL's root, not
     * the plugin's. That is the whole point: the script sits in that skill's
     * {@code skill-scripts/} and its relative content is that skill's. It also
     * means the two shapes are not interchangeable — a script written for the
     * plugin rung spells {@code $SKILL_DIR/skills/<skill>/…} and one written
     * for this rung spells {@code $SKILL_DIR/…}.
     */
    private static ResolvedScript resolveScript(SkillStore store, String unitName, String script)
            throws IOException {
        IOException firstError = null;
        List<Path> roots = new ArrayList<>();
        roots.add(store.unitDir(unitName, dev.skillmanager.model.UnitKind.SKILL));
        Path pluginRoot = store.unitDir(unitName, dev.skillmanager.model.UnitKind.PLUGIN);
        roots.add(pluginRoot);
        roots.addAll(containedSkillRoots(pluginRoot));
        for (Path root : roots) {
            Path scriptsDir = root.resolve(SCRIPTS_DIRNAME);
            // Reject paths that leave the scripts dir via `..` even
            // before checking existence — a malicious manifest with
            // `script = "../../etc/passwd"` should not be able to
            // probe the filesystem.
            Path candidate = scriptsDir.resolve(script).normalize();
            if (!candidate.startsWith(scriptsDir.normalize())) {
                throw new IOException("skill-script path escapes "
                        + SCRIPTS_DIRNAME + "/: " + script);
            }
            if (Files.isRegularFile(candidate)) {
                return new ResolvedScript(candidate, root, scriptsDir);
            }
            if (firstError == null) {
                firstError = new IOException("skill-script not found: " + candidate
                        + " (declared as '" + script + "', expected under "
                        + scriptsDir + ")");
            }
        }
        throw firstError;
    }

    /**
     * Every contained skill root under an installed plugin, sorted. Empty
     * when {@code pluginRoot} is not an installed plugin, which is the common
     * case and not a problem: the caller already has the two unit rungs.
     */
    private static List<Path> containedSkillRoots(Path pluginRoot) {
        Path skillsDir = pluginRoot.resolve("skills");
        if (!Files.isDirectory(skillsDir)) return List.of();
        try (var entries = Files.list(skillsDir)) {
            return entries.filter(Files::isDirectory).sorted().toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    private static Path skillScriptLogPath(SkillStore store, String skillName, String depName) {
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
                .withZone(ZoneOffset.UTC)
                .format(Instant.now());
        String fileName = stamp + "-" + safeFilePart(skillName)
                + "-" + safeFilePart(depName) + ".log";
        return store.root().resolve("logs").resolve("skill-scripts").resolve(fileName);
    }

    private static String safeFilePart(String value) {
        if (value == null || value.isBlank()) return "unknown";
        return value.replaceAll("[^A-Za-z0-9._-]+", "_");
    }

    private static String failureTail(Path logPath, int maxLines) {
        Deque<String> tail = new ArrayDeque<>();
        try (BufferedReader reader = Files.newBufferedReader(logPath, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                tail.addLast(line);
                while (tail.size() > maxLines) tail.removeFirst();
            }
        } catch (IOException ignored) {
            return "";
        }
        if (tail.isEmpty()) return "";
        return System.lineSeparator()
                + "last " + tail.size() + " line(s) of skill-script output:"
                + System.lineSeparator()
                + String.join(System.lineSeparator(), tail);
    }

    private static CliDependency.InstallTarget pickTarget(CliDependency dep) {
        if (dep.install().isEmpty()) return null;
        // Platform-specific entries take precedence over `any`, matching
        // TarBackend's selection rule.
        for (var e : dep.install().entrySet()) {
            if ("any".equals(e.getKey())) continue;
            if (Platform.matches(e.getKey())) return e.getValue();
        }
        return dep.install().get("any");
    }
}
