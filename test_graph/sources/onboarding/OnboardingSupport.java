//SOURCES ../lib/SmEnv.java
//SOURCES ../home-sync/HomeSyncSupport.java
//SOURCES ../ticket-lifecycle/TicketLifecycleSupport.java

import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.ProcessRecord;
import com.hayden.testgraphsdk.sdk.Procs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared machinery for the {@code onboarding} graph — the walk a fresh
 * repository takes from "no home" to "a launchable agent with the skills it
 * declared", transcribed from a hand-run enumeration of that path.
 *
 * <h2>Every assertion here carries a companion that can make it fail</h2>
 *
 * <p>That is not a style preference, it is the specific defect this graph was
 * commissioned against. Four instruments in this project reported clean while
 * measuring nothing: a free-space check the host decided, a zsh
 * word-splitting bug that made every result vacuous, a fixture that froze a
 * path which was never a home, and four exit codes read off the wrong process
 * because {@code cmd | head; echo $?} reports {@code head}'s status. The
 * onboarding walk itself then found three MORE of them inside the product:
 * {@code bootstrap-home.sh}'s {@code verified: N skill(s) servable} counts the
 * store rather than the agent-visible links, {@code install} exits 0 over
 * printed violations, and {@code ADDED claude (<path>)} names a file the agent
 * does not read.
 *
 * <p>So the rule for this graph, stated once: <b>an assertion that could pass
 * by not looking must be accompanied, in the same run, by a check that proves
 * it can fail.</b> Each node names its companion in its own javadoc.
 *
 * <h2>Exit codes are captured, never piped</h2>
 *
 * <p>{@link ProcessRecord#exitCode()} is the child's status, taken from
 * {@code Process.waitFor}. Nothing in this graph reads an exit code through a
 * pipeline, because the shell transcription this graph replaces produced five
 * false readings that way.
 *
 * <h2>The source home is small ON PURPOSE, and that is a liability</h2>
 *
 * <p>The hand run used the operator's real {@code ~/.skill-manager}: 18 skills,
 * <b>855 MB</b> copied per clone. A graph that makes four homes would need
 * ~3.5 GB and several minutes. This fixture builds a source home from local
 * unit sources instead — but shrinking it is exactly how half these nodes
 * would go vacuous, because the properties under test are properties of a
 * REALISTIC home:
 *
 * <ul>
 *   <li>a unit resolved <em>transitively</em> ({@code ob-umbrella} →
 *       {@code ob-transitive} via {@code skill_references}),</li>
 *   <li>a CLI dep on the {@code skill-script} backend, which lands a
 *       <em>regular file</em> at {@code bin/cli/<dep>} — the shape that used to
 *       throw on re-projection,</li>
 *   <li>a shim dangling into a clone-skipped directory ({@code venvs/}),</li>
 *   <li>binding-ledger and {@code child-homes/} records naming checkouts
 *       OUTSIDE the home.</li>
 * </ul>
 *
 * <p>{@link #assertSourceHomeIsRealistic} states all four as preconditions, and
 * {@code onboarding.fixture.built} FAILS rather than skips when one is missing.
 * A fixture that is clean by construction is why the inherited-claims defect
 * survived four evals.
 */
final class OnboardingSupport {

    private OnboardingSupport() {}

    // ------------------------------------------------------------- the units

    /** Plain units, installed into the source home. */
    static final String ALPHA = "ob-alpha";
    static final String BETA = "ob-beta";
    static final String GAMMA = "ob-gamma";
    /** Declares {@code skill_references} — proves transitive resolution. */
    static final String UMBRELLA = "ob-umbrella";
    /** Reached only through {@link #UMBRELLA}. */
    static final String TRANSITIVE = "ob-transitive";
    /** Carries a {@code skill-script} CLI dep → a regular file in {@code bin/cli}. */
    static final String SCRIPT_UNIT = "ob-script";
    /** The shim that dep lands. */
    static final String SCRIPT_SHIM = "ob-script-shim";

    /**
     * The two units whose provenance record is REMOVED after install, so the
     * reconciler re-onboards them with {@code installSource: UNKNOWN}.
     *
     * <h2>Why the fixture has to plant this</h2>
     *
     * <p>The dedup-and-clear guard needs at least two units sharing one error
     * cause, and until the {@code file:} contract was fixed it got them for
     * free: EVERY unit here is installed from a local path, and every local
     * install carried a permanent {@code NEEDS_GIT_MIGRATION} record. That is
     * the fourth assertion in this graph's history that only held while
     * something was broken — fixing the defect the SAME node measures would
     * have taken the guard's subject away with it and left
     * {@code unitsAffected: 0} reading as a pass.
     *
     * <p>So the cause is now planted deliberately, and planted as the shape it
     * was WRITTEN for: a unit sitting in the store with no provenance record,
     * which is what {@code InstallSource.UNKNOWN} means ("pre-tracking install
     * — onboarded by the reconciler") and what a hand-copied skill looks like.
     * That unit genuinely cannot sync and nobody chose it, so the error is
     * correct — unlike the {@code file:} case, where it was a complaint about
     * the operator's own decision.
     *
     * <p>The record is deleted rather than edited, so the reconciler in the
     * PRODUCT writes the state under test. Both are units the project does not
     * declare, so removing one in the clear half cannot collide with a project
     * lock.
     */
    static final List<String> PROVENANCELESS = List.of(GAMMA, UMBRELLA);

    /** A unit whose two markdown skill-imports are both VALID. */
    static final String LINT = "acme-lint";
    /** A unit with exactly two INVALID imports: one missing unit, one missing path. */
    static final String BROKEN = "acme-broken";

    /**
     * The four {@code .gitignore} rules {@code references/skill-homes.md}
     * prescribes under "Ignoring the homes". Exactly these, and no fifth: the
     * omission of {@code /.claude.json} is the subject of the work-tree
     * cleanliness assertion, so the fixture must not pre-fix it.
     */
    static final List<String> DOCUMENTED_IGNORES =
            List.of("/.skill-manager/", "/.claude/", "/.codex/", "/.gemini/");

    /**
     * A build under test must be compiled from source, not a release.
     *
     * <p>{@code 0.20.0} alone means the launcher resolved a released jar and the
     * run measured the wrong binary; {@code +g<sha>} is the marker that it came
     * from this checkout. The fixture FAILS on a mismatch rather than skipping.
     */
    static final Pattern SOURCE_BUILD =
            Pattern.compile("^skill-manager \\d+\\.\\d+\\.\\d+\\+g[0-9a-f]+", Pattern.MULTILINE);

    // --------------------------------------------------------------- process

    /**
     * Run the pinned CLI against {@code home}, with the agent roots derived
     * from {@code agentRoot} rather than from {@code env.prepared}.
     *
     * <p>The derivation is the point for half this graph. {@code bootstrap-home.sh}
     * gives a checkout at {@code <root>} the agent roots {@code <root>/.claude},
     * {@code <root>/.codex}, {@code <root>/.gemini}, and the assertions about
     * where a projection landed, where the MCP entry landed and where the
     * launch env points are all assertions about THOSE paths. A node that ran
     * with {@code env.prepared}'s sandbox roots instead would be measuring a
     * directory the workflow never addresses.
     *
     * <p>The variables themselves come from {@link SmEnv} — this file must never
     * spell them, and {@code sandbox.env.contract} fails the build if it does.
     */
    static ProcessRecord sm(NodeContext ctx, String label, Path home, Path agentRoot,
                            String... args) {
        return smWith(ctx, label, home, agentRoot, pb -> {}, args);
    }

    /**
     * {@link #sm} with a hook that mutates the child environment last — for the
     * PATH-sanitizer node, which must plant entries on the INHERITED PATH, and
     * for the agent-root-derivation node, which must UNSET the agent variables
     * to prove the derivation is the CLI's rather than the harness's.
     */
    static ProcessRecord smWith(NodeContext ctx, String label, Path home, Path agentRoot,
                                Consumer<ProcessBuilder> tweak, String... args) {
        ProcessBuilder pb = cliProcess(home, agentRoot, args);
        applySandbox(ctx, pb, home, agentRoot);
        tweak.accept(pb);
        return Procs.run(ctx, label, pb);
    }

    /**
     * Run the home's OWN pinned shim ({@code <home>/bin/cli/skill-manager}).
     *
     * <p>{@code SKILL_MANAGER_CLI} is scrubbed rather than set, and that is not
     * hygiene. Since skill-manager #61 the pin resolves its own target as
     * {@code cli="${SKILL_MANAGER_CLI:-<absolute path>}"}, so naming the pin in
     * that variable makes it exec ITSELF forever — 7:03 of CPU over 13:06 of
     * wall clock in one measured teardown, silent throughout. On a graph run a
     * hang is indistinguishable from slow work, so it is prevented rather than
     * detected.
     */
    static ProcessRecord pinned(NodeContext ctx, String label, Path home, Path agentRoot,
                                String... args) {
        return pinnedWith(ctx, label, home, agentRoot, pb -> {}, args);
    }

    /** {@link #pinned} with an environment hook. */
    static ProcessRecord pinnedWith(NodeContext ctx, String label, Path home, Path agentRoot,
                                    Consumer<ProcessBuilder> tweak, String... args) {
        List<String> command = new ArrayList<>();
        command.add(home.resolve("bin/cli/skill-manager").toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        applySandbox(ctx, pb, home, agentRoot);
        pb.environment().remove("SKILL_MANAGER_CLI");
        tweak.accept(pb);
        return Procs.run(ctx, label, pb);
    }

    /** Run one of the {@code git-integration-repo} scripts under test. */
    static ProcessRecord script(NodeContext ctx, String label, Path cwd, Path script,
                                Path ambientHome, String... args) {
        List<String> command = new ArrayList<>();
        command.add("bash");
        command.add(script.toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).directory(cwd.toFile());
        applySandbox(ctx, pb, ambientHome, ambientHome.getParent() == null
                ? ambientHome : ambientHome.resolveSibling("ambient-agents"));
        return Procs.run(ctx, label, pb);
    }

    /**
     * {@link #script} with a hook — used for the two refusal cases, which need
     * {@code HOME} pointed at a fixture directory that has no home in it at all.
     */
    static ProcessRecord scriptWith(NodeContext ctx, String label, Path cwd, Path script,
                                    Path ambientHome, Consumer<ProcessBuilder> tweak,
                                    String... args) {
        List<String> command = new ArrayList<>();
        command.add("bash");
        command.add(script.toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).directory(cwd.toFile());
        applySandbox(ctx, pb, ambientHome, ambientHome.resolveSibling("ambient-agents"));
        tweak.accept(pb);
        return Procs.run(ctx, label, pb);
    }

    /** A plain (non-skill-manager) command with the same sandboxed environment. */
    static ProcessRecord plain(NodeContext ctx, String label, Path cwd, Path home, Path agentRoot,
                               List<String> command) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (cwd != null) pb.directory(cwd.toFile());
        applySandbox(ctx, pb, home, agentRoot);
        return Procs.run(ctx, label, pb);
    }

    /**
     * {@link #plain} with the four agent variables stripped — the probe that
     * makes "they were unset" a measurement rather than a claim.
     */
    static ProcessRecord plainWithUnsetAgentVars(NodeContext ctx, String label, Path cwd,
                                                 Path home, Path agentRoot,
                                                 List<String> command) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (cwd != null) pb.directory(cwd.toFile());
        applySandbox(ctx, pb, home, agentRoot);
        unsetAgentVars(pb);
        return Procs.run(ctx, label, pb);
    }

    private static ProcessBuilder cliProcess(Path home, Path agentRoot, String... args) {
        List<String> command = new ArrayList<>();
        command.add(SmEnv.cli().toString());
        command.addAll(List.of(args));
        return new ProcessBuilder(command);
    }

    /**
     * The whole environment contract, in one place: {@link SmEnv}'s six managed
     * variables derived from {@code agentRoot}, a redirected POSIX {@code HOME}
     * so {@code bootstrap-home.sh}'s {@code GLOBAL_HOME=$HOME/.skill-manager}
     * lands inside the sandbox, and the CLI pin so the scripts do not resolve a
     * released build off PATH.
     */
    private static void applySandbox(NodeContext ctx, ProcessBuilder pb, Path home,
                                     Path agentRoot) {
        SmEnv.apply(pb, home.toString(), SmEnv.repoRoot().toString(),
                SmEnv.sandboxUnder(agentRoot));
        sandboxRoot(ctx).ifPresent(root -> SmEnv.alsoRedirectPosixHome(pb, root));
        pb.environment().put("SKILL_MANAGER_CLI", SmEnv.cli().toString());
    }

    /** The run's sandbox root — the {@code $HOME} every child in this graph gets. */
    static java.util.Optional<String> sandboxRoot(NodeContext ctx) {
        return ctx == null ? java.util.Optional.empty() : ctx.get("env.prepared", "home");
    }

    /**
     * {@code SKILL_MANAGER_HOME}, in a list so it can be removed without a
     * statement that both names it and touches {@code environment()} — which
     * {@code sandbox.env.contract} reads, correctly, as a second writer of the
     * env contract.
     */
    private static final List<String> STORE_HOME_VAR = List.of(SmEnv.SKILL_MANAGER_HOME);

    /**
     * Strip {@code SKILL_MANAGER_HOME} from a child environment.
     *
     * <p>For the one case that needs it: the refusal a genuinely fresh machine
     * hits, where no home has been named anywhere and the script must fall back
     * to {@code $HOME/.skill-manager} and find nothing. With the variable set,
     * the script resolves THAT home instead and takes a different refusal path
     * entirely — measured: exit 5 (an empty home) rather than exit 1 (no home),
     * which is a true statement about a state the fixture accidentally created.
     */
    static void unsetStoreHomeVar(ProcessBuilder pb) {
        for (String v : STORE_HOME_VAR) pb.environment().remove(v);
    }

    /**
     * Strip the four agent variables from a child environment.
     *
     * <p>Spelled through {@link SmEnv#AGENT_VARS} rather than by name because
     * {@code sandbox.env.contract} reads any statement that names a managed
     * variable alongside {@code environment()} as a second writer of the
     * contract — correctly, since a by-name spelling here IS a fourth copy.
     */
    static void unsetAgentVars(ProcessBuilder pb) {
        for (String v : SmEnv.AGENT_VARS) pb.environment().remove(v);
    }

    // ------------------------------------------------------------------ logs

    /** The merged stdout+stderr of a recorded process. Never piped. */
    static String log(NodeContext ctx, ProcessRecord proc) {
        if (proc == null || proc.logPath() == null) return "";
        try {
            return Files.readString(ctx.reportDir().resolve(proc.logPath()));
        } catch (IOException e) {
            return "";
        }
    }

    /** Lines of {@code text}, stripped, with blanks kept — order preserved. */
    static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        for (String raw : text.split("\n", -1)) out.add(raw.strip());
        return out;
    }

    /**
     * The value of one {@code KEY=value} line of {@code exec --print-env}.
     *
     * <p>Anchored at line start. The ambient PATH and the computed PATH differ,
     * and a substring search over the whole log would happily find the wrong
     * one — that is vacuous-pass risk 3 of the PATH-sanitizer assertion.
     */
    static String envValue(String printEnvLog, String key) {
        for (String line : lines(printEnvLog)) {
            if (line.startsWith(key + "=")) return line.substring(key.length() + 1);
        }
        return null;
    }

    /** How many times {@code needle} occurs as a whole line-substring. */
    static int count(String text, String needle) {
        int n = 0;
        int i = text.indexOf(needle);
        while (i >= 0) {
            n++;
            i = text.indexOf(needle, i + needle.length());
        }
        return n;
    }

    /**
     * Lines that look like a Java stack frame.
     *
     * <p>{@code at dev.skillmanager.app.RemoveUseCase.buildProgram(RemoveUseCase.java:77)}.
     * Deliberately structural rather than a search for the word "Exception",
     * because the useful half of a refusal — the message — legitimately names
     * exception types.
     */
    static final Pattern STACK_FRAME =
            Pattern.compile("^\\s*at [\\w.$]+\\(.*\\.java:\\d+\\)\\s*$");

    static List<String> stackFrames(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            if (STACK_FRAME.matcher(line).matches()) out.add(line.strip());
        }
        return out;
    }

    /**
     * Lines of {@code wt} contract output keyed by an anchored {@code ^KEY\s}.
     *
     * <p>Anchored because {@code CLOSE} is a substring of {@code CLOSED} and a
     * contains-check cannot tell the success contract from the failure one —
     * which is the whole assertion.
     */
    static boolean hasContractKey(String text, String key) {
        Pattern p = Pattern.compile("^" + Pattern.quote(key) + "\\s", Pattern.MULTILINE);
        return p.matcher(text).find();
    }

    // ------------------------------------------------------------ filesystem

    /** Entries of {@code dir}, sorted; empty when it does not exist. */
    static List<String> names(Path dir) {
        return HomeSyncSupport.names(dir);
    }

    /** The three agent directories a home at {@code <root>/.skill-manager} serves. */
    static List<String> AGENTS = List.of(".claude", ".codex", ".gemini");

    static Path agentSkills(Path agentRoot, String agent) {
        return agentRoot.resolve(agent).resolve("skills");
    }

    /**
     * Whether {@code <agentRoot>/<agent>/skills/<unit>} exists, is a link or a
     * directory, RESOLVES (i.e. is not dangling) and resolves INSIDE
     * {@code agentRoot}.
     *
     * <p>All four clauses matter and each one is a companion for the others. A
     * dangling symlink is still a directory entry, so a count of entries passes
     * on a home no agent can read; and a link that resolves OUTSIDE the root is
     * the cross-checkout leak this whole layout exists to prevent.
     */
    static boolean servable(Path agentRoot, String agent, String unit) {
        Path link = agentSkills(agentRoot, agent).resolve(unit);
        if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.exists(link)) return false;
        try {
            Path real = link.toRealPath();
            return real.startsWith(agentRoot.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }

    /** Units the home's STORE holds — {@code <home>/skills/<u>/SKILL.md}. */
    static List<String> storeUnits(Path home) {
        List<String> out = new ArrayList<>();
        for (String name : names(home.resolve("skills"))) {
            if (Files.isRegularFile(home.resolve("skills").resolve(name).resolve("SKILL.md"))) {
                out.add(name);
            }
        }
        return out;
    }

    /** Units servable on ALL THREE agents, i.e. what an agent launched here sees. */
    static List<String> servableUnits(Path home, Path agentRoot) {
        List<String> out = new ArrayList<>();
        for (String unit : storeUnits(home)) {
            boolean all = true;
            for (String agent : AGENTS) all &= servable(agentRoot, agent, unit);
            if (all) out.add(unit);
        }
        return out;
    }

    /**
     * Every symlink under the three agent directories whose target escapes {@code root}.
     *
     * <p>Decided on the PHYSICAL location, with a lexical fallback for a link
     * that does not resolve. The checkout is under the system temp directory,
     * which on macOS has two spellings ({@code /var/folders/…} and
     * {@code /private/var/folders/…}); a link the bootstrap wrote from the
     * resolved spelling points inside the checkout and used to be reported as
     * escaping because the node held the other spelling (MRC-16, #493).
     */
    static List<String> escapingLinks(Path agentRoot) {
        List<String> out = new ArrayList<>();
        Path realRoot = realOrNormalized(agentRoot);
        for (String agent : AGENTS) {
            Path dir = agentRoot.resolve(agent);
            if (!Files.isDirectory(dir)) continue;
            try (var walk = Files.walk(dir, 4)) {
                walk.filter(p -> Files.isSymbolicLink(p)).forEach(p -> {
                    try {
                        Path target = Files.readSymbolicLink(p);
                        Path resolved = target.isAbsolute()
                                ? target : p.getParent().resolve(target);
                        boolean inside = resolved.normalize().startsWith(agentRoot.normalize())
                                || realOrNormalized(resolved).startsWith(realRoot);
                        if (!inside) out.add(p + " -> " + target);
                    } catch (IOException ignored) {
                        // an unreadable link is reported by servable(), not here
                    }
                });
            } catch (IOException ignored) {
                // a directory that vanished mid-walk is not a finding
            }
        }
        return out;
    }

    /** The real path of {@code p}, links followed; its normalized form when it does not resolve. */
    private static Path realOrNormalized(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException doesNotResolve) {
            return p.toAbsolutePath().normalize();
        }
    }

    // --------------------------------------------------- the polluted source

    /**
     * Plant the inherited-state pollution a realistic source home carries, and
     * that a purpose-built fixture home never does.
     *
     * <p>Two {@code installed/<unit>.projections.json} bindings and two
     * {@code child-homes/project_<name>} records naming checkouts OUTSIDE the
     * home. Synthetic paths under {@code foreign/} rather than real repository
     * paths: the property under test is "outside the home being created", not
     * "in {@code /Users/…/IdeaProjects}", and a literal-prefix predicate would
     * pass trivially in CI where every path is a temp dir.
     *
     * <p>Returns the foreign roots it planted, so the assertion can name them.
     */
    static List<Path> plantForeignClaims(Path srcHome, Path foreignBase, List<String> units)
            throws IOException {
        List<Path> planted = new ArrayList<>();
        Path childHomes = srcHome.resolve("child-homes");
        Files.createDirectories(childHomes);
        int i = 0;
        for (String unit : units) {
            String other = "foreign-checkout-" + (++i);
            Path checkout = foreignBase.resolve(other);
            Files.createDirectories(checkout.resolve(".skill-manager"));
            planted.add(checkout);

            // The ledger half — the half with projection TARGETS, i.e. the half
            // that says where an unbind or a rebind would write.
            Path ledger = srcHome.resolve("installed").resolve(unit + ".projections.json");
            String bindingId = "project:" + other + ":unit:" + unit;
            String block = """
                    , {
                      "bindingId" : "%s",
                      "unitName" : "%s",
                      "unitKind" : "SKILL",
                      "targetRoot" : "%s/.claude/skills",
                      "conflictPolicy" : "OVERWRITE",
                      "createdAt" : "2026-01-01T00:00:00Z",
                      "source" : "PROJECT",
                      "projections" : [ {
                        "bindingId" : "%s",
                        "sourcePath" : "$SKILL_MANAGER_HOME/skills/%s",
                        "destPath" : "%s/.claude/skills/%s",
                        "kind" : "SYMLINK"
                      } ]
                    } ]
                    }
                    """.formatted(bindingId, unit, checkout, bindingId, unit, checkout, unit);
            String existing = Files.readString(ledger);
            int close = existing.lastIndexOf("} ]");
            if (close < 0) throw new IOException("unexpected ledger shape: " + ledger);
            Files.writeString(ledger, existing.substring(0, close) + "}" + block);

            // The child-home half — the half whose "remove the child home
            // first" remedy, followed literally, points at someone else's repo.
            //
            // The SHAPE is load-bearing and it is not obvious:
            // ChildHomeRegistry stores child-homes/<id>/child-home.json — a
            // DIRECTORY per child, holding a record file — with fields id /
            // parentHome / childHome / harnessName / units / createdAt.
            // Planted as a flat file with invented field names, the clone's
            // re-anchor pass skips it (`child.resolve(FILENAME)` is not a
            // regular file), it survives verbatim, and the node reports a
            // product defect that is really the fixture being unreadable.
            // Measured: it did exactly that, and the binding half beside it —
            // which WAS in the right shape — correctly reported the fix.
            Path record = childHomes.resolve("project_" + other);
            Files.createDirectories(record);
            Files.writeString(record.resolve(CHILD_HOME_FILENAME),
                    """
                    {
                      "id" : "project_%s",
                      "parentHome" : "%s",
                      "childHome" : "%s/.skill-manager",
                      "units" : [ "%s" ],
                      "createdAt" : "2026-01-01T00:00:00Z"
                    }
                    """.formatted(other, srcHome, checkout, unit));
        }
        return planted;
    }

    /** Directories {@code home clone} deliberately does not copy. */
    static final List<String> CLONE_SKIPPED =
            List.of("cache", "logs", "npm", "tmp", "tools", "venvs");

    /**
     * Plant a shim that will dangle AFTER the clone, the way a real home's do.
     *
     * <p>{@code home clone} deliberately does not copy {@code venvs/},
     * {@code cache/}, {@code tools/} or {@code npm/}, so a link into one of them
     * arrives broken. That is a known-open item rather than a defect, and the
     * fixture must carry one or the "verify tolerates historical dangling
     * links" guard has nothing to tolerate.
     *
     * <p><b>Relative, not absolute — and that distinction cost a run.</b> An
     * ABSOLUTE link into the source home's {@code venvs/} is not a dangling
     * shim, it is a path that reaches back into another home, and the clone
     * correctly refuses it: {@code ✗ FOREIGN_HOME bin/cli/ob-dangling …
     * resolves into the home at <src>}, {@code error: home clone failed}. A real
     * home's shims are relative and are re-anchored by the clone; they dangle
     * only because the directory they point INTO was skipped. The fixture has to
     * reproduce that shape rather than a superficially similar one, or it tests
     * the refusal instead of the tolerance.
     */
    static Path plantDanglingShim(Path srcHome) throws IOException {
        Path venv = srcHome.resolve("venvs").resolve("ob-tool").resolve("bin").resolve("ob-tool");
        Files.createDirectories(venv.getParent());
        Files.writeString(venv, "#!/bin/sh\nexit 0\n");
        Path shim = srcHome.resolve("bin").resolve("cli").resolve("ob-dangling");
        Files.createDirectories(shim.getParent());
        Files.deleteIfExists(shim);
        Files.createSymbolicLink(shim, Path.of("../../venvs/ob-tool/bin/ob-tool"));
        return shim;
    }

    /**
     * A shim in {@code home} that resolves to nothing, so {@code home verify}
     * refuses that home and prints its re-provision remedy.
     *
     * <p>Distinct from {@link #plantDanglingShim}, which plants into the SOURCE
     * home a shim that dangles only once the clone has skipped {@code venvs/}.
     * This one is planted directly into the home under test, by the node that
     * needs the refusal, immediately before it asks for it — see
     * {@code OnboardingRemediesAreRunnable} for why a node must not borrow its
     * precondition from an orphan the product now repairs.
     */
    static Path plantUnresolvedShim(Path home, String name) throws IOException {
        Path shim = home.resolve("bin").resolve("cli").resolve(name);
        Files.createDirectories(shim.getParent());
        Files.deleteIfExists(shim);
        Files.createSymbolicLink(shim, Path.of("../../venvs/" + name + "/bin/" + name));
        return shim;
    }

    // ------------------------------------------- the authored content mention

    /**
     * The unit whose authored content names the source home.
     *
     * <p>{@link #SCRIPT_UNIT} on purpose: it is neither declared by the project
     * manifest (so {@code onboard} never re-installs over it) nor a member of
     * {@link #PROVENANCELESS} (so the {@code uninstall} that
     * {@code onboarding.error.records.coherent} performs, which picks its
     * victim from that list, cannot take the plant with it). A plant that a
     * later node deletes is a fixture that stops planting halfway through the
     * walk, which is the same vacuity as never planting at all — only harder to
     * see.
     */
    static final String MENTION_UNIT = SCRIPT_UNIT;

    /** Where {@link #mentionSourcePage} lands inside a home. */
    static final String MENTION_REL =
            "skills/" + SCRIPT_UNIT + "/references/source-home-history.md";

    /**
     * An authored references page that names {@code srcHome}'s absolute path.
     *
     * <h2>What this is for</h2>
     *
     * <p>{@code home verify --against <src>} splits everything in a copy that
     * still spells the source home into surfaces, and reports the
     * {@code skills/ plugins/ docs/ harnesses/} ones — {@code Surface.CONTENT}
     * in {@code HomeCloner} — as "{@code N unit-content file(s) mention <src>}
     * — historical records, tolerated". That tolerance is the property
     * {@code onboarding.remedies.are.runnable} asserts, and it is worth
     * nothing over a home with no mentions.
     *
     * <p>Nothing in this fixture produced one. The units are authored here and
     * none of them had any reason to name the home they would later be
     * installed into, so the mention count was zero and the tolerance assertion
     * was true of an empty set. It was never planted; issues #144 and #145 did
     * not take it away. #144 narrowed the DIAGNOSTIC half (a path inside a
     * persisted {@code errors[].message} in {@code installed/<unit>.json}) and
     * #145 re-anchors more STATE — neither surface has ever been counted as a
     * content mention, so neither could have supplied one.
     *
     * <p>So it is planted as the exact shape the assertion is about: authored
     * unit content, written into the unit SOURCE before install, so the real
     * {@code install} places it and the drift baseline covers it. Written
     * afterwards, straight into the store, it would be content the home's own
     * baseline does not know about — a second, invented failure mode.
     *
     * <h2>Both spellings, and why that is not belt-and-braces</h2>
     *
     * <p>The check is a byte scan for the needle {@code --against} was given,
     * and on macOS the sandbox lives at {@code /var/folders/…}, a symlink to
     * {@code /private/var/folders/…}. {@code bootstrap-home.sh} resolves its
     * source and clones from the {@code /private} spelling; this graph's nodes
     * pass the fixture's unresolved one. A page holding only one of them
     * measures which caller happened to spell it that way, and would report
     * zero mentions on a home that plainly has one.
     */
    static String mentionSourcePage(Path srcHome) {
        List<String> spellings = new ArrayList<>();
        spellings.add(srcHome.toAbsolutePath().normalize().toString());
        // {@link #canonical}, not {@code toRealPath}: this page is written
        // BEFORE the first install, so the source home does not exist yet and
        // toRealPath throws — which silently left the page holding one spelling
        // and the clone's own report counting zero mentions while `home verify`
        // counted one. canonical resolves the deepest ancestor that does exist.
        String real = canonical(srcHome).toString();
        if (!spellings.contains(real)) spellings.add(real);
        StringBuilder page = new StringBuilder("# where this unit came from\n\n"
                + "A historical record, left as written — the kind of authored line a\n"
                + "`home verify` must report as tolerated rather than as an isolation leak.\n"
                + "It is prose: nothing resolves through it and deleting that home breaks\n"
                + "nothing here.\n\n");
        for (String spelling : spellings) {
            page.append("- first installed from ").append(spelling).append('\n');
        }
        return page.toString();
    }

    /** Is the planted mention present in {@code home}, naming {@code needle}? */
    static boolean mentionLanded(Path home, String needle) {
        return read(home.resolve(MENTION_REL)).contains(needle);
    }

    /**
     * The five §6.2 realism preconditions, each answered separately so a
     * failing fixture names WHICH one it failed.
     *
     * <p>These exist because the hand run used an 855 MB source home and this
     * graph uses a small one. Shrinking a fixture is the cheapest way to make
     * half a graph vacuous, so the shrink is compensated by stating what the
     * big home supplied and checking that the small one supplies it too.
     */
    record Realism(boolean transitivelyResolvedUnit, boolean regularFileCliShim,
                   boolean danglingShim, boolean foreignClaims, int foreignBindingRecords,
                   int foreignChildHomes, int provenancelessUnits, boolean contentMention) {
        boolean ok() {
            return transitivelyResolvedUnit && regularFileCliShim && danglingShim && foreignClaims
                    && provenancelessUnits >= 2 && contentMention;
        }
    }

    static Realism assertSourceHomeIsRealistic(Path srcHome) throws IOException {
        boolean transitive = Files.isRegularFile(
                srcHome.resolve("skills").resolve(TRANSITIVE).resolve("SKILL.md"));
        boolean regularShim = false;
        Path binCli = srcHome.resolve("bin").resolve("cli");
        for (String name : names(binCli)) {
            if (Files.isRegularFile(binCli.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                regularShim = true;
                break;
            }
        }
        // A shim whose target lies under a directory the clone skips. It
        // RESOLVES in the source (so the source is a coherent home) and will
        // dangle in the copy — which is the state the tolerance guard is about.
        boolean dangling = false;
        for (String name : names(binCli)) {
            Path p = binCli.resolve(name);
            if (!Files.isSymbolicLink(p)) continue;
            String target = Files.readSymbolicLink(p).toString();
            for (String skipped : CLONE_SKIPPED) {
                if (target.contains("/" + skipped + "/")) { dangling = true; break; }
            }
            if (dangling) break;
        }
        int bindings = 0;
        Path installed = srcHome.resolve("installed");
        for (String name : names(installed)) {
            if (!name.endsWith(".projections.json")) continue;
            String text = Files.readString(installed.resolve(name));
            bindings += count(text, "\"source\" : \"PROJECT\"");
        }
        int children = names(srcHome.resolve("child-homes")).size();
        // The dedup-and-clear guard's subject: units the reconciler onboarded
        // with no provenance, which is the shape NEEDS_GIT_MIGRATION was
        // written for. Counted here rather than assumed, because until the
        // `file:` contract was fixed this cause arrived for free and the guard
        // rode on the defect it shared a node with.
        int provenanceless = 0;
        for (String unit : PROVENANCELESS) {
            if (unitRecordSays(srcHome, unit, "\"installSource\" : \"UNKNOWN\"")
                    && unitRecordSays(srcHome, unit, "NEEDS_GIT_MIGRATION")) {
                provenanceless++;
            }
        }
        // The authored mention the tolerance guard is about. Checked against the
        // home's OWN path so the check cannot be satisfied by the fixture merely
        // having written a file — the bytes that matter are the ones the byte
        // scan will look for.
        boolean mention = mentionLanded(srcHome, srcHome.toAbsolutePath().normalize().toString());
        return new Realism(transitive, regularShim, dangling,
                bindings >= 2 && children >= 2, bindings, children, provenanceless, mention);
    }

    /** Does {@code installed/<unit>.json} in {@code home} contain {@code needle}? */
    static boolean unitRecordSays(Path home, String unit, String needle) {
        Path record = home.resolve("installed").resolve(unit + ".json");
        if (!Files.isRegularFile(record)) return false;
        try {
            return Files.readString(record).contains(needle);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Delete {@code installed/<unit>.json} so the reconciler re-onboards the
     * unit from what is on disk.
     *
     * <p>Only the provenance record: {@code installed/<unit>.projections.json}
     * stays, so the unit keeps its bindings and its agent links and nothing
     * downstream sees a unit count change.
     */
    static void stripProvenanceRecord(Path home, String unit) throws IOException {
        Files.deleteIfExists(home.resolve("installed").resolve(unit + ".json"));
    }

    // ------------------------------------------------- the ledger, on disk

    /** {@code "destPath" : "…"} / {@code "targetRoot" : "…"} in a ledger file. */
    private static final Pattern LEDGER_TARGET =
            Pattern.compile("\"(?:destPath|targetRoot)\"\\s*:\\s*\"([^\"]+)\"");

    /**
     * Binding records read from {@code installed/*.projections.json} whose
     * target lies outside {@code root}.
     *
     * <h2>Why the files and not {@code bindings list}</h2>
     *
     * <p>Every skill-manager command reconciles against
     * {@code $SKILL_MANAGER_HOME} before doing anything else, and that pass
     * <b>writes</b>: it rewrites the projection ledger from live state. So a
     * node that asked the CLI "what bindings does this home hold?" would first
     * destroy the inherited records it was about to ask about. Measured — the
     * planted records were present when the fixture finished, gone by the time
     * the first {@code bindings list} returned, and the assertion read zero
     * foreign rows from a home that had two. That is the vacuous pass this node
     * exists to prevent, arrived at from inside the instrument.
     *
     * <p>The ledger is therefore read as bytes, at the one moment it holds the
     * state under test: immediately after the clone, before any command has run
     * against either home.
     */
    /**
     * Is {@code candidate} under {@code root}, comparing paths the FILESYSTEM
     * agrees about rather than the strings two processes happened to hold?
     *
     * <p>On macOS the sandbox lives under {@code /var/folders/…}, a symlink to
     * {@code /private/var/folders/…}. The CLI writes the resolved form into the
     * ledger; the fixture holds the unresolved one. A {@code startsWith} of the
     * two strings is FALSE for a record that is in fact inside the home — and
     * once the clone started re-anchoring records correctly, that produced a
     * node reporting every one of the copy's own bindings as a foreign claim.
     * Green-looking code measuring the wrong thing in the other direction.
     *
     * <p>Neither path may be assumed to exist: a ledger names destinations that
     * have not been created yet. So the deepest EXISTING ancestor is resolved
     * and the remainder appended, which canonicalises the prefix without
     * requiring the leaf.
     */
    static boolean underRoot(String candidate, Path root) {
        return canonical(Path.of(candidate)).startsWith(canonical(root));
    }

    /** {@link #underRoot}'s normalisation: real path of the deepest existing ancestor. */
    static Path canonical(Path path) {
        Path abs = path.toAbsolutePath().normalize();
        Path existing = abs;
        while (existing != null && !Files.exists(existing)) existing = existing.getParent();
        if (existing == null) return abs;
        try {
            Path real = existing.toRealPath();
            Path rest = existing.relativize(abs);
            return rest.toString().isEmpty() ? real : real.resolve(rest);
        } catch (IOException e) {
            return abs;
        }
    }

    static List<String> ledgerTargetsOutside(Path home, Path root) {
        List<String> out = new ArrayList<>();
        Path installed = home.resolve("installed");
        for (String name : names(installed)) {
            if (!name.endsWith(".projections.json")) continue;
            Matcher m = LEDGER_TARGET.matcher(read(installed.resolve(name)));
            while (m.find()) {
                String target = m.group(1);
                if (!target.startsWith("/")) continue;
                if (!underRoot(target, root)) out.add(name + " -> " + target);
            }
        }
        return out;
    }

    /** {@code child-homes/} records naming an absolute path outside {@code root}. */
    /** {@code ChildHomeRegistry.FILENAME} — the record inside each child's directory. */
    static final String CHILD_HOME_FILENAME = "child-home.json";

    /** {@code "childHome" : "…"} — the field that carries the claim. */
    private static final Pattern CHILD_HOME_FIELD =
            Pattern.compile("\"childHome\"\\s*:\\s*\"([^\"]+)\"");

    /**
     * {@code child-homes/} records whose {@code childHome} lies outside
     * {@code root}.
     *
     * <p>Keyed on that ONE field, not on every absolute path in the record.
     * {@code parentHome} legitimately names the home the record was made
     * under, and a scan of all tokens flagged it — so the node fired on a
     * record whose claim was domestic, for a reason that is not the defect,
     * and stopped firing when an unrelated re-anchor happened to rewrite that
     * other field. {@code childHome} is the field the product's own drop
     * predicate reads and the field whose "remove the child home first" remedy
     * points somewhere.
     */
    static List<String> childHomesOutside(Path home, Path root) {
        List<String> out = new ArrayList<>();
        Path dir = home.resolve("child-homes");
        for (String name : names(dir)) {
            Path entry = dir.resolve(name);
            Path body = Files.isDirectory(entry) ? entry.resolve(CHILD_HOME_FILENAME) : entry;
            Matcher m = CHILD_HOME_FIELD.matcher(read(body));
            while (m.find()) {
                String claim = m.group(1);
                if (claim.startsWith("/") && !underRoot(claim, root)) {
                    out.add(name + " -> " + claim);
                    break;
                }
            }
        }
        return out;
    }

    // --------------------------------------------------------- bindings list

    /** One row of {@code skill-manager bindings list}. */
    record Binding(String id, String unit, String target) {}

    /**
     * Parse {@code bindings list}'s table.
     *
     * <p>The output is wide and it APPENDS the persisted-error banner, so the
     * parser stops at the first blank line after the header rather than trying
     * to classify every trailing line. The caller asserts the row count is at
     * least {@code installed units × 3} before filtering, so a truncated or
     * mis-parsed listing cannot read as "no foreign rows".
     */
    static List<Binding> bindings(String listOutput) {
        List<Binding> out = new ArrayList<>();
        boolean started = false;
        for (String raw : listOutput.split("\n", -1)) {
            String line = raw.strip();
            if (line.startsWith("ID") && line.contains("TARGET")) {
                started = true;
                continue;
            }
            if (!started) continue;
            if (line.isEmpty()) break;
            String[] parts = line.split("\\s{2,}");
            if (parts.length < 3) continue;
            // id unit [sub-element] target policy managed-by — the target is the
            // first field that looks like an absolute path.
            String target = null;
            for (String part : parts) {
                if (part.startsWith("/")) { target = part; break; }
            }
            if (target == null) continue;
            out.add(new Binding(parts[0], parts[1], target));
        }
        return out;
    }

    /** Rows whose TARGET is not under {@code root}, by real path, not by prefix string. */
    static List<Binding> foreignBindings(List<Binding> rows, Path root) {
        List<Binding> out = new ArrayList<>();
        for (Binding b : rows) {
            if (!underRoot(b.target(), root)) out.add(b);
        }
        return out;
    }

    // ------------------------------------------------------------- fixtures

    /** A skill unit source directory, optionally with markdown skill-imports. */
    static Path mkUnit(Path parent, String name, String description, String imports)
            throws IOException {
        Path dir = parent.resolve(name);
        Files.createDirectories(dir.resolve("references"));
        Files.writeString(dir.resolve("SKILL.md"),
                "---\nname: " + name + "\ndescription: " + description + "\n"
                        + (imports == null ? "" : imports) + "---\n\n# " + name + "\n");
        Files.writeString(dir.resolve("skill-manager.toml"),
                "[skill]\nname = \"" + name + "\"\nversion = \"0.1.0\"\n"
                        + "description = \"" + description + "\"\n");
        Files.writeString(dir.resolve("references").resolve("page.md"),
                "# " + name + " reference\n");
        return dir;
    }

    /** A {@code skill-imports:} frontmatter block. */
    static String imports(String... entries) {
        return "skill-imports:\n" + String.join("", entries);
    }

    static String entry(String unit, String path, String reason) {
        return "  - unit: " + unit + "\n"
                + "    path: " + path + "\n"
                + "    reason: " + reason + "\n";
    }

    /** Run git, recording the command when it fails so setup cannot fail silently. */
    static void git(List<String> failures, Path dir, String... args) {
        HomeSyncSupport.Capture capture = HomeSyncSupport.git(dir, args);
        if (!capture.ok()) failures.add(String.join(" ", args) + " -> " + capture.trimmed());
    }

    // ----------------------------------------------------------- the scripts

    /**
     * {@code git-integration-repo}'s scripts — {@code bootstrap-home.sh},
     * {@code new-change.sh}, {@code close-change.sh}, {@code wt}.
     *
     * <p>Delegated to {@code ticket-lifecycle}'s locator rather than restated:
     * it already resolves the four routes correctly, including the awkward one
     * where this repository is worked on from a linked worktree placed OUTSIDE
     * the integration repo so no ancestor of the working tree holds
     * {@code integration.toml}.
     */
    static TicketLifecycleSupport.Scripts scripts(NodeContext ctx) {
        return TicketLifecycleSupport.scripts(ctx);
    }

    /** The skill root the scripts live in — {@code constituents/git-integration-repo}. */
    static Path skillRoot(TicketLifecycleSupport.Scripts scripts) {
        return scripts.dir().getParent();
    }

    // --------------------------------------------------- a tiny path helper

    /**
     * The path a script's {@code log:} line names, or {@code ""}.
     *
     * <p>The scripts now print a short contract plus {@code log: <path>} and put
     * the detail in that file. A node that asserts on text the CLI emits must
     * follow it, or it silently asserts against a string the text was moved out
     * of — which reads as "the clause is missing" when the clause is fine, and
     * would read as "everything passes" for any assertion phrased as an absence.
     */
    static String namedLogPath(String text) {
        String p = firstGroup(text, Pattern.compile("(?m)^\\s*log:\\s+(\\S+)"));
        return p == null ? "" : p;
    }

    /**
     * A captured console log, plus whatever file its {@code log:} line names.
     *
     * <p>Both the CLI and the scripts now print a short contract and demote the
     * detail to a run log. Any node asserting on detail must read both, or it
     * asserts against the half the detail was moved out of. Returns {@code ""}
     * for an empty path so callers can join unconditionally.
     */
    static String withNamedLog(String consoleLogPath) {
        if (consoleLogPath == null || consoleLogPath.isEmpty()) return "";
        return plusNamedLog(read(Path.of(consoleLogPath)));
    }

    /**
     * Console output, plus whatever file its own {@code log:} line names.
     *
     * <p>The content-level twin of {@link #withNamedLog(String)}, for callers
     * that already hold the console text rather than a path to it.
     *
     * <p><b>A named log that is not there is a THROWN failure, never a silent
     * "".</b> The whole point of following the footer is that the detail moved;
     * if the file it moved to cannot be read, every assertion phrased as "the
     * text is present" reports the clause missing when it is not, and — far
     * worse — every assertion phrased as an absence passes over an empty
     * string. Both readings are wrong in the direction that does not get
     * noticed, so this is the one place that decides, and it decides loudly:
     * {@code Node.run} turns the throw into an errored node naming the path.
     */
    static String plusNamedLog(String console) {
        if (console == null || console.isEmpty()) return "";
        String named = namedLogPath(console);
        if (named.isEmpty()) return console;
        String detail = read(Path.of(named));
        if (detail.isEmpty()) {
            throw new IllegalStateException(
                    "output named a run log at " + named + " and it is empty or unreadable — "
                            + "the demoted detail is gone, so nothing below this may be "
                            + "believed either way");
        }
        return console + "\n" + detail;
    }

    /** Read a file, or "" — a missing file is a finding for the caller, not here. */
    static String read(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.readString(path) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** The first regex group of the first match, or null. */
    static String firstGroup(String text, Pattern pattern) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** A shallow ordered map of a file tree's entry → digest, for change detection. */
    static Map<String, String> snapshot(Path root) throws IOException {
        if (!Files.exists(root)) return new LinkedHashMap<>();
        return HomeSyncSupport.entryDigests(root);
    }
}
