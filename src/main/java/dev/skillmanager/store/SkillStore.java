package dev.skillmanager.store;

import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.DocRepoParser;
import dev.skillmanager.model.DocUnit;
import dev.skillmanager.model.HarnessParser;
import dev.skillmanager.model.HarnessUnit;
import dev.skillmanager.model.PluginParser;
import dev.skillmanager.model.PluginUnit;
import dev.skillmanager.model.Skill;
import dev.skillmanager.model.SkillParser;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.shared.util.Fs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public final class SkillStore {

    private final Path root;
    private final Path skillsDir;
    private final Path pluginsDir;
    private final Path docsDir;
    private final Path harnessesDir;
    private final Path projectsDir;
    private final Path binDir;
    private final Path cliBinDir;
    private final Path mcpBinDir;
    private final Path venvsDir;
    private final Path npmDir;
    private final Path cacheDir;
    private final Path installedDir;

    public SkillStore(Path root) {
        this.root = root;
        this.skillsDir = root.resolve("skills");
        this.pluginsDir = root.resolve("plugins");
        // Doc-repos (#48) land under docs/<name>/; sub-elements
        // (individual markdown files under claude-md/) are addressed
        // via the coord `doc:<name>/<source>` and projected into
        // target roots through tracked-copy bindings.
        this.docsDir = root.resolve("docs");
        // Harness templates (#47) land under harnesses/<name>/. Templates
        // are metadata only (a harness.toml + an optional README); the
        // instantiator turns them into Bindings on demand.
        this.harnessesDir = root.resolve("harnesses");
        // Registered project manifests live under projects/<name>/ as
        // portable intent snapshots. Resolution/materialization happens in
        // later project-specific flows.
        this.projectsDir = root.resolve("projects");
        this.binDir = root.resolve("bin");
        this.cliBinDir = binDir.resolve("cli");
        this.mcpBinDir = binDir.resolve("mcp");
        this.venvsDir = root.resolve("venvs");
        this.npmDir = root.resolve("npm");
        this.cacheDir = root.resolve("cache");
        // Per-unit metadata JSON: storage kind (git / local), origin, git
        // hash, version, and now unitKind (skill / plugin). Renamed from
        // sources/ to installed/ in ticket 03; legacy files are migrated
        // by UnitStore.migrateFromLegacy on next reconcile.
        this.installedDir = root.resolve("installed");
    }

    /**
     * The env var naming the home root. Aliased from
     * {@link dev.skillmanager.agent.AgentHomes#SKILL_MANAGER_HOME}, which is
     * where it has to be declared now that the agent roots are derived from
     * this variable (issue #145) — otherwise the name that decides where a
     * unit is stored and the name that decides where it is projected would be
     * two independently maintained string literals.
     */
    public static final String HOME_ENV = dev.skillmanager.agent.AgentHomes.SKILL_MANAGER_HOME;

    /**
     * The ambient home: {@code $SKILL_MANAGER_HOME}, else
     * {@code <userHome>/.skill-manager}.
     *
     * <p>Resolved through {@link dev.skillmanager.agent.AgentHomes#resolve}
     * rather than {@code System.getenv} directly, so the home root has the
     * same single interception point every other home-shaped variable has.
     * A JVM cannot mutate its own environment, and without an override an
     * in-process test of "what does this command write" has no choice but to
     * aim at whatever home the developer's shell exported — which is the
     * operator's real home, which is the thing being tested. Behaviour with
     * no override set is unchanged: env var when non-blank, else user home.
     */
    public static SkillStore defaultStore() {
        Path root = dev.skillmanager.agent.AgentHomes.resolve(HOME_ENV);
        if (root == null) {
            root = dev.skillmanager.agent.AgentHomes.userHome().resolve(".skill-manager");
        }
        return new SkillStore(root);
    }

    public Path root() { return root; }
    public Path skillsDir() { return skillsDir; }
    public Path pluginsDir() { return pluginsDir; }
    public Path docsDir() { return docsDir; }
    public Path harnessesDir() { return harnessesDir; }
    public Path projectsDir() { return projectsDir; }
    public Path binDir() { return binDir; }
    public Path cliBinDir() { return cliBinDir; }
    public Path mcpBinDir() { return mcpBinDir; }
    public Path venvsDir() { return venvsDir; }
    public Path npmDir() { return npmDir; }
    public Path cacheDir() { return cacheDir; }
    public Path installedDir() { return installedDir; }

    /**
     * Deprecated alias for {@link #installedDir()}. Kept for one
     * release so any out-of-tree caller still using the old name
     * resolves to the same path. Internal callers should migrate to
     * {@link #installedDir()}.
     */
    @Deprecated
    public Path sourcesDir() { return installedDir; }

    /**
     * True when this root is already a Skill Manager home — somebody ran
     * {@link #init()} against it, or cloned one here, before now.
     *
     * <p>Deliberately not "the root directory exists": the reproduction for
     * the eager-scaffold defect creates an empty decoy directory first, and
     * an empty directory is not a home. Callers that only have work to do
     * when a home is already present — reconciliation, outstanding-error
     * reporting — ask this instead of creating one to find out.
     *
     * <h2>Why this delegates rather than deciding for itself</h2>
     *
     * <p>It shipped (in {@code 7d87a06}, as {@code isMaterialized()}) as
     * {@code installed/ || skills/} while
     * {@link dev.skillmanager.launch.LaunchEnv#looksLikeStoreRoot} — the
     * predicate {@link NotAHomeException#require} and the PATH sanitizer use —
     * reads {@code descriptor || (installed/ && skills/)}. Two spellings, and
     * they disagreed in both directions: a descriptor-only home was "not
     * materialized" (so a read command skipped reconcile) yet "is a home" (so
     * {@code exec} launched against it), and an {@code installed/}-only
     * directory was the reverse. Neither disagreement was ever demonstrated to
     * lose data, and that is the point — this epic has already paid four times
     * for one question asked in two spellings, each time in the gap nobody had
     * demonstrated yet. There is one predicate; this asks it.
     *
     * <p>The consequence worth naming: a <em>partial</em> home — one that
     * carries {@code installed/} but no {@code skills/} and no descriptor —
     * no longer self-heals on a read-only command, because a read-only command
     * no longer calls {@code init()} at all (that is {@link HomeScaffold}) and
     * reconcile is now skipped for it as well. The first writing command
     * completes the layout, exactly as it does for a home that does not exist.
     */
    public boolean isHome() {
        return dev.skillmanager.launch.LaunchEnv.looksLikeStoreRoot(root);
    }

    /**
     * Create the home layout, unless the running command was declared
     * {@link HomeScaffold.Access#READ_ONLY}.
     *
     * <p>This is the single point at which a skill-manager home comes into
     * being, and therefore the single point at which laziness can be
     * enforced. See {@link HomeScaffold} for the defect
     * ({@code --version} materializing twelve directories in whatever
     * {@code SKILL_MANAGER_HOME} named) and for why the mode is declared once
     * per invocation instead of threaded through every call site.
     *
     * <p>Skipping is safe for readers because every listing below already
     * treats a missing directory as an empty one.
     */
    public void init() throws IOException {
        if (!HomeScaffold.mayScaffold()) return;
        Fs.ensureDir(root);
        Fs.ensureDir(skillsDir);
        Fs.ensureDir(pluginsDir);
        Fs.ensureDir(docsDir);
        Fs.ensureDir(harnessesDir);
        Fs.ensureDir(projectsDir);
        Fs.ensureDir(binDir);
        Fs.ensureDir(cliBinDir);
        Fs.ensureDir(mcpBinDir);
        Fs.ensureDir(venvsDir);
        Fs.ensureDir(npmDir);
        Fs.ensureDir(cacheDir);
        Fs.ensureDir(installedDir);
    }

    public Path skillDir(String name) {
        return skillsDir.resolve(name);
    }

    /**
     * Per-unit on-disk directory keyed on {@link UnitKind}. Plugins land
     * under {@code plugins/<name>}; skills under {@code skills/<name>}.
     * Effects that do not yet know the kind continue to call
     * {@link #skillDir(String)}.
     */
    public Path unitDir(String name, UnitKind kind) {
        // A mono-repo member (MRC-10) has no directory of its own in the
        // home: `<repo>/<unit>` is its path inside the repository's ONE
        // checkout, and UnitLocator is who knows where that is. Asked here so
        // every caller of unitDir reaches a member without knowing it is one.
        if (UnitLocator.isMemberName(name)) {
            return new UnitLocator(this).memberDir(name)
                    .orElseGet(() -> MonoRepos.homeCheckout(this, UnitLocator.repoOf(name))
                            .resolve(".not-a-member").resolve(UnitLocator.leaf(name)));
        }
        return switch (kind) {
            case REPO -> MonoRepos.checkout(this, name).orElseGet(() -> MonoRepos.homeCheckout(this, name));
            case PLUGIN -> pluginsDir.resolve(name);
            case SKILL -> skillsDir.resolve(name);
            case DOC -> docsDir.resolve(name);
            case HARNESS -> harnessesDir.resolve(name);
        };
    }

    /**
     * Is {@code dir} one of this store's own unit directories, or its root?
     *
     * <h2>Why anything needs to ask (#311)</h2>
     *
     * <p>Several write targets are derived from agent-home environment
     * variables — {@code CodexAgent.pluginsDir()} is {@code $CODEX_HOME/plugins}
     * and {@code CodexAgent.skillsDir()} is {@code $CODEX_HOME/skills}.
     * {@code CODEX_HOME} and {@code GEMINI_HOME} name the config directory
     * ITSELF rather than its parent, unlike {@code CLAUDE_HOME}, so pointing
     * either at a Skill Manager home makes those expressions THIS store's own
     * {@code plugins/} and {@code skills/}.
     *
     * <p>Measured 2026-09-05, one ordinary install under
     * {@code CODEX_HOME=<home>}: the legacy plugin cleanup deleted every
     * installed plugin out of {@code <home>/plugins}, and the agent projection
     * replaced each freshly installed unit at {@code <home>/skills/<name>}
     * with a symlink pointing at itself. Exit 0 both times.
     *
     * <p>Deliberately NOT "is it anywhere under the home". A home legitimately
     * contains agent directories — {@code <home>/.codex/skills} is the DEFAULT
     * when {@code CODEX_HOME} is unset — and a guard written that broadly
     * would disable agent projection in every ordinary home. What must never
     * be a write target is the store's own unit storage.
     */
    public boolean ownsUnitDirectory(Path dir) {
        if (dir == null) return false;
        Path candidate = Fs.realOrNormalized(dir);
        for (Path owned : List.of(root, pluginsDir, skillsDir, docsDir, harnessesDir)) {
            if (candidate.equals(Fs.realOrNormalized(owned))) return true;
        }
        return false;
    }

    public boolean contains(String name) {
        return Files.isDirectory(skillDir(name)) && Files.isRegularFile(skillDir(name).resolve(SkillParser.SKILL_FILENAME));
    }

    /** True iff {@code plugins/<name>/.claude-plugin/plugin.json} exists. */
    public boolean containsPlugin(String name) {
        Path pd = pluginsDir.resolve(name);
        return Files.isDirectory(pd)
                && Files.isRegularFile(pd.resolve(PluginParser.PLUGIN_JSON_PATH));
    }

    /** True iff {@code docs/<name>/skill-manager.toml} exists (#48). */
    public boolean containsDocRepo(String name) {
        Path dd = docsDir.resolve(name);
        return Files.isDirectory(dd)
                && Files.isRegularFile(dd.resolve(dev.skillmanager.model.DocRepoParser.TOML_FILENAME));
    }

    /** True iff {@code harnesses/<name>/harness.toml} exists (#47). */
    public boolean containsHarness(String name) {
        Path hd = harnessesDir.resolve(name);
        return Files.isDirectory(hd)
                && Files.isRegularFile(hd.resolve(dev.skillmanager.model.HarnessParser.TOML_FILENAME));
    }

    /**
     * Every {@code plugins/<plugin>/skills/<name>} directory carrying a
     * {@code SKILL.md}, in plugin-name order.
     *
     * <h2>Why a LIST and not an Optional</h2>
     *
     * <p>Two installed plugins may each contain a skill of the same name.
     * That is an ambiguity, not a preference, and a predicate that returned
     * the first match would resolve it silently by directory order — the
     * exact failure mode the one-name-one-copy rule exists to prevent. The
     * caller gets both roots and decides; {@code installedRoot} picks the
     * first deterministically and the collision gate refuses the install
     * outright.
     *
     * <p>A contained skill whose name equals its carrying plugin's is
     * returned here too, and is harmless: {@code installedRoot} checks
     * {@code plugins/} first, so that name resolves to the plugin. The
     * plugin and its entry skill are one unit under one name, which is the
     * shape {@code skt} — carrying {@code plugins/skt/skills/skt} — is
     * already in, in every home it is installed into.
     */
    public List<Path> containedSkillDirs(String name) {
        // MRC-10: one locator. A plugin that is a mono-repo member contains
        // skills too, and this list is where a caller learns of them.
        return new UnitLocator(this).containedSkills(name).stream()
                .map(UnitLocator.Found::dir).toList();
    }

    /** True iff some installed plugin contains a skill named {@code name}. */
    public boolean containsContainedSkill(String name) {
        return !containedSkillDirs(name).isEmpty();
    }

    /**
     * The skill a {@code plugin:skill} name addresses, or empty.
     *
     * <p>THE QUALIFIED FORM EXISTS BECAUSE THE BARE ONE CANNOT ALWAYS BE
     * UNAMBIGUOUS. {@link #containedSkillDirs} returns every plugin carrying
     * the name and its caller took the first in plugin-name order —
     * deterministic, and still a tiebreak between two equally valid answers.
     * {@code a:x} and {@code b:x} are simply different names, so there is
     * nothing to break the tie between.
     *
     * <p>It also separates a plugin from its own entry skill: {@code skt}
     * is the plugin and {@code skt:skt} is the skill inside it, which is the
     * shape every home carrying skt is already in.
     *
     * <p>One colon, both halves non-blank, neither half a path. A name with
     * two colons is not a deeper nesting — a plugin contains no plugins —
     * so it is rejected rather than interpreted.
     */
    public Optional<Path> qualifiedSkillDir(String qualifiedName) {
        // `<repo>/<plugin>:<skill>` (MRC-10): a skill inside a member plugin.
        if (UnitLocator.isMemberName(qualifiedName)) {
            return qualifiedName.contains(":")
                    ? new UnitLocator(this).locate(qualifiedName).found().map(UnitLocator.Found::dir)
                    : Optional.empty();
        }
        String[] parts = splitQualified(qualifiedName);
        if (parts == null) return Optional.empty();
        Path candidate = pluginsDir.resolve(parts[0]).resolve("skills").resolve(parts[1]);
        if (Files.isDirectory(candidate)
                && Files.isRegularFile(candidate.resolve(SkillParser.SKILL_FILENAME))) {
            return Optional.of(candidate);
        }
        return Optional.empty();
    }

    /** True iff {@code name} is syntactically a {@code plugin:skill} name. */
    public static boolean isQualifiedName(String name) {
        return splitQualified(name) != null;
    }

    /** The plugin half of a {@code plugin:skill} name, or empty. */
    public static Optional<String> pluginOf(String qualifiedName) {
        String[] parts = splitQualified(qualifiedName);
        return parts == null ? Optional.empty() : Optional.of(parts[0]);
    }

    private static String[] splitQualified(String name) {
        if (name == null) return null;
        int colon = name.indexOf(':');
        if (colon <= 0 || colon != name.lastIndexOf(':') || colon == name.length() - 1) {
            return null;
        }
        String plugin = name.substring(0, colon);
        String skill = name.substring(colon + 1);
        if (plugin.isBlank() || skill.isBlank()) return null;
        // A path separator in either half would escape the plugin's skills
        // directory, which is the one thing this name must never do.
        if (plugin.contains("/") || skill.contains("/")
                || plugin.contains("\\") || skill.contains("\\")
                || plugin.contains("..") || skill.contains("..")) {
            return null;
        }
        return new String[] {plugin, skill};
    }

    /**
     * Kind-agnostic install check: true if the unit's directory exists
     * with the appropriate manifest under any of {@code skills/},
     * {@code plugins/}, {@code docs/}, or {@code harnesses/}.
     */
    public boolean containsUnit(String name) {
        // A member name is `<repo>/<unit>` (MRC-10); it is installed when its
        // record and its directory in the checkout are both there.
        if (UnitLocator.isMemberName(name)) {
            return !name.contains(":") && new UnitLocator(this).locate(name).found().isPresent();
        }
        return contains(name) || containsPlugin(name)
                || containsDocRepo(name) || containsHarness(name);
    }

    public Optional<Skill> load(String name) throws IOException {
        Path d = skillDir(name);
        if (!Files.isDirectory(d)) return Optional.empty();
        return Optional.of(SkillParser.load(d));
    }

    public InstalledSkillsResult listInstalled() throws IOException {
        List<Skill> out = new ArrayList<>();
        List<UnitReadProblem> problems = new ArrayList<>();
        if (!Files.isDirectory(skillsDir)) return new InstalledSkillsResult(out, problems);
        try (Stream<Path> s = Files.list(skillsDir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (!Files.isDirectory(p)) continue;
                if (!Files.isRegularFile(p.resolve(SkillParser.SKILL_FILENAME))) continue;
                try {
                    out.add(SkillParser.load(p));
                } catch (Exception e) {
                    problems.add(readProblem(p, UnitKind.SKILL, e));
                }
            }
        }
        out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        problems.sort(SkillStore::compareProblem);
        return new InstalledSkillsResult(out, problems);
    }

    /**
     * Kind-aware install listing. Returns every {@link AgentUnit} the
     * store knows about: skills, plugins, doc-repos, and harness
     * templates. Sorted alphabetically by name across all kinds.
     *
     * <p>Used by the {@code list} / {@code search} surface from ticket 14
     * (where non-skill units need their own row) and by code that wants the full
     * "what's installed" view without down-casting (orphan checks,
     * lock-vs-live drift, the reconciler in future).
     */
    public InstalledUnitsResult listInstalledUnits() throws IOException {
        List<AgentUnit> out = new ArrayList<>();
        List<UnitReadProblem> problems = new ArrayList<>();
        InstalledSkillsResult skills = listInstalled();
        for (Skill s : skills.skills()) out.add(s.asUnit());
        problems.addAll(skills.problems());
        if (Files.isDirectory(pluginsDir)) {
            try (Stream<Path> s = Files.list(pluginsDir)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    if (!Files.isDirectory(p)) continue;
                    if (!Files.isRegularFile(p.resolve(PluginParser.PLUGIN_JSON_PATH))) continue;
                    try {
                        PluginUnit plugin = PluginParser.load(p);
                        out.add(plugin);
                    } catch (Exception e) {
                        problems.add(readProblem(p, UnitKind.PLUGIN, e));
                    }
                }
            }
        }
        if (Files.isDirectory(docsDir)) {
            try (Stream<Path> s = Files.list(docsDir)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    if (!Files.isDirectory(p)) continue;
                    if (!Files.isRegularFile(p.resolve(DocRepoParser.TOML_FILENAME))) continue;
                    try {
                        DocUnit doc = DocRepoParser.load(p);
                        out.add(doc);
                    } catch (Exception e) {
                        problems.add(readProblem(p, UnitKind.DOC, e));
                    }
                }
            }
        }
        if (Files.isDirectory(harnessesDir)) {
            try (Stream<Path> s = Files.list(harnessesDir)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    if (!Files.isDirectory(p)) continue;
                    if (!Files.isRegularFile(p.resolve(HarnessParser.TOML_FILENAME))) continue;
                    try {
                        HarnessUnit harness = HarnessParser.load(p);
                        out.add(harness);
                    } catch (Exception e) {
                        problems.add(readProblem(p, UnitKind.HARNESS, e));
                    }
                }
            }
        }
        // Mono-repo members (MRC-10): installed units like any other, found
        // inside their repository's checkout and named `<repo>/<unit>`.
        for (UnitLocator.Found member : new UnitLocator(this).members()) {
            try {
                out.add(UnitLocator.load(member));
            } catch (Exception e) {
                String msg = e.getMessage();
                problems.add(new UnitReadProblem(member.name(), member.kind(),
                        member.dir().toAbsolutePath(),
                        msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg));
            }
        }
        out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        problems.sort(SkillStore::compareProblem);
        return new InstalledUnitsResult(out, problems);
    }

    /** Load one installed unit by name from whichever kind-specific store dir owns it. */
    public Optional<AgentUnit> loadUnit(String name) throws IOException {
        if (UnitLocator.isMemberName(name)) {
            if (name.contains(":")) return Optional.empty();
            Optional<UnitLocator.Found> member = new UnitLocator(this).locate(name).found();
            return member.isEmpty() ? Optional.empty() : Optional.of(UnitLocator.load(member.get()));
        }
        if (containsPlugin(name)) {
            return Optional.of(PluginParser.load(unitDir(name, UnitKind.PLUGIN)));
        }
        if (containsHarness(name)) {
            return Optional.of(HarnessParser.load(unitDir(name, UnitKind.HARNESS)));
        }
        if (containsDocRepo(name)) {
            return Optional.of(DocRepoParser.load(unitDir(name, UnitKind.DOC)));
        }
        Optional<Skill> s = load(name);
        return s.map(Skill::asUnit);
    }

    public void remove(String name) throws IOException {
        Path d = skillDir(name);
        if (Files.exists(d)) Fs.deleteRecursive(d);
    }

    private static UnitReadProblem readProblem(Path dir, UnitKind kind, Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) msg = e.getClass().getSimpleName();
        return new UnitReadProblem(
                dir.getFileName().toString(),
                kind,
                dir.toAbsolutePath(),
                msg);
    }

    private static int compareProblem(UnitReadProblem a, UnitReadProblem b) {
        int byName = a.name().compareToIgnoreCase(b.name());
        if (byName != 0) return byName;
        return a.kind().name().compareToIgnoreCase(b.kind().name());
    }
}
