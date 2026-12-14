package dev.skillmanager.cli;

import dev.skillmanager.commands.ArtifactsCommand;
import dev.skillmanager.commands.BindCommand;
import dev.skillmanager.commands.BuildCommand;
import dev.skillmanager.commands.CacheCommand;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.commands.BindingsCommand;
import dev.skillmanager.commands.CliCommand;
import dev.skillmanager.commands.HarnessCommand;
import dev.skillmanager.commands.HomeCommand;
import dev.skillmanager.commands.CreateCommand;
import dev.skillmanager.commands.DepsCommand;
import dev.skillmanager.commands.EnvCommand;
import dev.skillmanager.commands.ExecCommand;
import dev.skillmanager.commands.GatewayCommand;
import dev.skillmanager.commands.InstallCommand;
import dev.skillmanager.commands.ListCommand;
import dev.skillmanager.commands.LockCommand;
import dev.skillmanager.commands.OnboardCommand;
import dev.skillmanager.commands.PmCommand;
import dev.skillmanager.commands.PolicyCommand;
import dev.skillmanager.commands.ProjectCommand;
import dev.skillmanager.commands.RebindCommand;
import dev.skillmanager.commands.RemoveCommand;
import dev.skillmanager.commands.SandboxCommand;
import dev.skillmanager.commands.ShowCommand;
import dev.skillmanager.commands.SyncCommand;
import dev.skillmanager.commands.UnbindCommand;
import dev.skillmanager.commands.UninstallCommand;
import dev.skillmanager.commands.UnitCommand;
import dev.skillmanager.commands.UpgradeCommand;
import dev.skillmanager.commands.WtaCommand;
import dev.skillmanager.observability.CliObservability;
import dev.skillmanager.store.GitCloneAuthException;
import dev.skillmanager.store.GitFetcherException;
import dev.skillmanager.util.Log;
import io.opentelemetry.context.Scope;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
        name = "skill-manager",
        // The release number alone cannot say WHICH build answered — two
        // different builds reported `skill-manager 0.19.2` while only one of
        // them had an `exec` subcommand (issue #61). BuildIdentity keeps that
        // number as its first line and adds the commit (or artifact
        // fingerprint) and the launcher path underneath. release-please still
        // owns the number: it stays in this file, between its markers, in the
        // same `skill-manager <semver>` shape its generic updater matched
        // before — only the annotation attribute that consumes it changed.
        versionProvider = BuildIdentity.class,
        description = "Build tool for agent skills: CLI deps, skill references, MCP servers.",
        subcommands = {
                ListCommand.class,
                ArtifactsCommand.class,
                BuildCommand.class,
                CacheCommand.class,
                RepoCommand.class,
                LockCommand.class,
                InstallCommand.class,
                UninstallCommand.class,
                RemoveCommand.class,
                SyncCommand.class,
                UpgradeCommand.class,
                ShowCommand.class,
                DepsCommand.class,
                GatewayCommand.class,
                PolicyCommand.class,
                PmCommand.class,
                CliCommand.class,
                EnvCommand.class,
                ExecCommand.class,
                CreateCommand.class,
                OnboardCommand.class,
                BindCommand.class,
                UnbindCommand.class,
                RebindCommand.class,
                BindingsCommand.class,
                HarnessCommand.class,
                HomeCommand.class,
                ProjectCommand.class,
                SandboxCommand.class,
                UnitCommand.class,
                UnitCommand.RemovedPublishCmd.class,
                WtaCommand.class
        })
public final class SkillManagerCli implements Runnable {

    /**
     * The released version, owned by release-please (see
     * {@code release-please-config.json}, which lists this file as an
     * extra-file). Read by {@link BuildIdentity}, which prints it as the first
     * line of {@code --version} exactly as the annotation used to.
     */
    // x-release-please-start-version
    public static final String RELEASE = "skill-manager 0.30.0";
    // x-release-please-end

    @Option(names = {"-h", "--help"}, usageHelp = true,
            description = "Show this help message and exit.",
            scope = CommandLine.ScopeType.INHERIT)
    public boolean help;

    @Option(names = {"-V", "--version"}, versionHelp = true,
            description = "Print version information and exit.",
            scope = CommandLine.ScopeType.LOCAL)
    public boolean versionHelp;

    @Option(names = {"-v", "--verbose"}, description = "Verbose output", scope = CommandLine.ScopeType.INHERIT)
    public boolean verbose;

    @Option(names = "--agent-context",
            description = "Emit a bounded agent-facing context block to stderr after the command.",
            scope = CommandLine.ScopeType.INHERIT)
    public boolean agentContext;

    @Override
    public void run() {
        Log.setVerbose(verbose);
        new CommandLine(this).usage(System.out);
    }

    public static int run(String[] args) {
        CliObservability observability = CliObservability.configure();
        int[] exitCode = {1};
        try {
            try (Scope ignored = observability.makeCurrent()) {
                try {
                    exitCode[0] = execute(args);
                    return exitCode[0];
                } finally {
                    // Most paths complete with the parsed command below. This
                    // idempotent fallback also covers picocli startup failures.
                    observability.complete("skill-manager", exitCode[0]);
                }
            }
        } finally {
            observability.flushAndClose(CliObservability.DEFAULT_FLUSH_TIMEOUT_MILLIS);
            // After the footer has been printed (completeExecution), and on
            // every path including the ones that never reached it.
            dev.skillmanager.util.RunLog.close();
        }
    }

    /**
     * Package-private rather than private: {@code JsonContractTest} drives
     * every {@code --json} command through this exact entry point, so the
     * guard exercises the real execution strategy — the json latch, the
     * envelope, the exception handler — and not a reconstruction of it.
     */
    static int execute(String[] args) {
        dev.skillmanager.effects.UnitReadProblemReporter.reset();
        CommandLine cmd = new CommandLine(new SkillManagerCli());
        // The mode this invocation displaced, so the finally below can put it
        // back. Captured through a holder because the declaration happens
        // inside picocli's execution strategy and the restore has to outlive
        // it. Null until the strategy actually ran: a picocli parse failure
        // never declares anything, and restoring a mode nobody displaced
        // would itself be a write to the global.
        dev.skillmanager.store.HomeScaffold.Access[] displaced = {null};
        boolean[] declared = {false};
        // The agent-home overrides this invocation displaced, same shape and
        // same reason as `displaced` above: scoped to the invocation, not to
        // the JVM. Null until a --home was actually seen.
        @SuppressWarnings("unchecked")
        java.util.Map<String, java.nio.file.Path>[] displacedBinding = new java.util.Map[]{null};
        cmd.setExecutionStrategy(pr -> {
            SkillManagerCli root = rootCommand(pr);
            if (root != null) Log.setVerbose(root.verbose);
            // Before anything can print: declare whether stdout belongs to a
            // machine-readable document. Everything under this command --
            // handlers, the store, HomeLock's contention notice -- routes its
            // human lines to stderr from here on. #235.
            Log.setJsonMode(jsonRequested(pr));
            Log.clearLastError();
            if (Log.isJsonMode()) JsonExitEnvelope.arm();
            // Armed as early as the parse allows, so the log holds everything
            // from here on. Lazy: no file exists until something is written.
            dev.skillmanager.util.RunLog.open(CliAgentContext.commandPath(pr));
            // Before anything can touch a store: state whether THIS
            // invocation is allowed to bring a home into existence. Nothing
            // below re-derives it. See CommandHomeAccess for the
            // classification and HomeScaffold for the defect.
            displaced[0] = dev.skillmanager.store.HomeScaffold
                    .declare(CommandHomeAccess.of(pr));
            declared[0] = true;
            // And before anything can RESOLVE one: if this command named a
            // home, bind BOTH of that home's axes. Ahead of tryReconcile
            // deliberately — see bindNamedHome.
            Integer refused = bindNamedHome(pr, displacedBinding);
            // THROUGH completeExecution, not around it. HIS-14 returned this
            // refusal straight out of the strategy, which is the one exit path
            // in the CLI that skips the --json envelope, the outstanding-error
            // report, the observability close and the log naming. Under
            // `--json` it therefore exited 13 with an empty stdout — the exact
            // shape #235 is about, on a path that did not exist when #235 was
            // filed. Asserted by JsonContractTest's exit-13 case.
            if (refused != null) return completeExecution(root, pr, refused);
            // THE CONFINEMENT, ENFORCED. Computed in one place and consulted in
            // one place: a process that declared a confinement and whose store
            // or agent roots resolve outside it is refused BEFORE anything
            // reads or writes a home -- ahead of tryReconcile, which projects
            // the ambient home's units into the ambient agent directories and
            // is therefore itself one of the writes being confined.
            //
            // AFTER bindNamedHome deliberately: `--home X` rebinds every axis,
            // so the state checked here is the state the command will actually
            // run under rather than the one it was launched with.
            //
            // Review of #241, H2: `confined()` and `escapes()` were computed
            // and never enforced. With every home axis unset under a declared
            // confinement, `project resolve` exited 0 and scaffolded
            // $HOME/.skill-manager -- the operator's real home.
            Integer escaped = refuseIfConfinementEscapes(pr);
            if (escaped != null) return completeExecution(root, pr, escaped);
            tryReconcile();
            int rc = new CommandLine.RunLast().execute(pr);
            return completeExecution(root, pr, rc);
        });
        // Surface git-auth + git-fetch failures as stable,
        // agent-parseable banners so the skill-manager-skill wrapper can
        // relay them verbatim to the user. Anything that carries a message
        // of its own is printed AS that message — see
        // {@link #printFailure}; only a failure with nothing to say still
        // prints a trace.
        cmd.setExecutionExceptionHandler(SkillManagerCli::handleExecutionException);
        // A PARSE failure never reaches the execution strategy, so the --json
        // latch above never runs and the envelope is never armed: `bind
        // no-such-unit --json` exited 2 with an empty stdout. The flag is still
        // in the raw argv whether or not the parse succeeded, so that is what
        // this consults. Found by JsonContractTest while driving the commands
        // whose working directory cannot be sandboxed in-process.
        CommandLine.IParameterExceptionHandler defaultParams = cmd.getParameterExceptionHandler();
        cmd.setParameterExceptionHandler((ex, params) -> {
            int rc = defaultParams.handleParseException(ex, params);
            if (declaresJson(params)) {
                JsonExitEnvelope.emit(rc, "usage", String.valueOf(ex.getMessage()));
            }
            return rc;
        });
        try {
            return cmd.execute(args);
        } finally {
            // The access mode is scoped to this invocation, not to the JVM.
            // Without this, an embedded caller (the server, a test harness, an
            // out-of-tree library user) that ran one READ_ONLY command left
            // every later SkillStore.init() in the process a silent no-op.
            JsonExitEnvelope.disarm();
            if (declared[0]) dev.skillmanager.store.HomeScaffold.restore(displaced[0]);
            if (displacedBinding[0] != null) {
                dev.skillmanager.agent.AgentHomes.restoreOverrides(displacedBinding[0]);
            }
            // Scoped to the invocation, not the JVM -- same reason the access
            // mode above is restored. An embedded caller that ran one --json
            // command must not have every later command's output silently
            // moved to stderr.
            Log.setJsonMode(false);
        }
    }

    /**
     * <b>{@code --home <X>} means "this command is about X", on both of a
     * home's axes.</b>
     *
     * <p>It used to mean it on one. {@code SKILL_MANAGER_HOME} says where the
     * UNITS live and {@code CLAUDE_CONFIG_DIR} / {@code CODEX_HOME} /
     * {@code GEMINI_HOME} say where the AGENT CONFIGS live; the flag set the
     * first and left the second resolving against whatever the shell exported.
     * So the store half went where it was told and the agent half went
     * somewhere nobody named. Measured (DEF-029, this repository, 2026-08-21):
     *
     * <pre>{@code
     * $ <build> sync probe-unit --merge --home <scratch>/project/.skill-manager
     *   ✓ units.lock.toml: wrote 1 unit(s) → <scratch>/project/…
     *   ✓ agents: 1 unit(s) linked into claude, codex, gemini
     * }</pre>
     *
     * <p>…where "claude" was the operator's real {@code ~/.claude}. Three
     * dangling symlinks and three edited config files later, the scratch unit
     * was showing up in an unrelated agent session. That is how it was found —
     * not by a check.
     *
     * <h2>Why here, and not in the seven verbs that take the flag</h2>
     *
     * <p>Because "N call sites, one rule" is the shape this epic keeps paying
     * for, and the reason {@code HomeCommand.homeEnvPrefix} was right while
     * every other remedy was wrong: the correct binding existed in ONE place
     * and the flag was a second spelling of the same decision. There is now one
     * applier, reading {@link dev.skillmanager.agent.AgentHomes#binding} — the
     * same map that prefix renders — so a verb cannot be added to the tree with
     * a {@code --home} that binds half. {@code sync}, {@code project sync},
     * {@code home drift}, {@code home shims}, {@code home close-out},
     * {@code unit publish} and {@code exec} are covered because they declare
     * the option, not because they were listed.
     *
     * <h2>Why ahead of {@code tryReconcile}</h2>
     *
     * <p>{@link #tryReconcile()} projects the AMBIENT home's units into the
     * AMBIENT agent directories, before the parsed command runs. Left after the
     * binding it is unchanged in meaning — the ambient home IS the named home
     * now, because {@code SkillStore.defaultStore()} resolves through the same
     * override — so a {@code --home} invocation reconciles the home it named
     * and touches no other. Left BEFORE it, a command carrying {@code --home}
     * would still write into a home the operator never mentioned, which is
     * most of what the flag is for.
     *
     * <h2>The refusal</h2>
     *
     * <p>Binding a variable is not the same as confining a write: an agent
     * directory that symlinks OUT of the home writes wherever the link points.
     * {@link dev.skillmanager.agent.AgentHomes#unbindable} finds those, and
     * this refuses with {@link #UNBINDABLE_HOME_EXIT_CODE} naming each variable
     * and where it actually lands, rather than running with a binding that is
     * true of the environment and false of the filesystem.
     *
     * @param displaced one-element holder for the overrides displaced, so the
     *                  caller's {@code finally} can put them back
     * @return an exit code when the invocation must not proceed, else null
     */
    private static Integer bindNamedHome(CommandLine.ParseResult pr,
                                         java.util.Map<String, java.nio.file.Path>[] displaced) {
        java.nio.file.Path store = null;
        java.nio.file.Path root = null;
        for (CommandLine.ParseResult p = pr; p != null; p = p.subcommand()) {
            try {
                if (p.hasMatchedOption("--home")) {
                    java.nio.file.Path v = p.matchedOptionValue("--home", (java.nio.file.Path) null);
                    if (v != null) store = v;
                }
                if (p.hasMatchedOption("--home-root")) {
                    java.nio.file.Path v =
                            p.matchedOptionValue("--home-root", (java.nio.file.Path) null);
                    if (v != null) root = v;
                }
            } catch (RuntimeException noSuchOption) {
                // This level of the parse declares no such option. Not an
                // error: most commands do not take a home.
            }
        }
        if (store == null && root == null) return null;
        // --home-root names the directory holding the agent config dirs when
        // that is not the store's parent (the profile layout). It decides the
        // AGENT axis and says nothing about where the units live.
        //
        // The first version derived a store from it -- <root>/.skill-manager --
        // and bound that too, so `home describe --home-root <r>` silently moved
        // the store to a home the operator had not named. A command about a
        // directory layout is not a command about a different home. Found in
        // review of #234 (MED-3).
        java.nio.file.Path agentRoot = root != null
                ? root
                : dev.skillmanager.agent.AgentHomes.homeRootFor(store);
        java.nio.file.Path named = store != null ? store : agentRoot;
        java.util.Map<String, String> unbindable =
                dev.skillmanager.agent.AgentHomes.unbindable(named, agentRoot);
        if (!unbindable.isEmpty()) {
            Log.error("refusing: this command names the home at %s, but %d of its agent "
                            + "config director%s cannot be bound to it.",
                    named, unbindable.size(), unbindable.size() == 1 ? "y" : "ies");
            unbindable.forEach((var, why) -> Log.error("  %s: %s", var, why));
            Log.error("  A home has two axes: SKILL_MANAGER_HOME says where the units live and "
                    + "CLAUDE_CONFIG_DIR / CODEX_HOME / GEMINI_HOME say where the agent configs "
                    + "live. Binding a variable that resolves outside the home would name one "
                    + "home and edit another (#145). Replace the link with a real directory "
                    + "inside the home, or run the command against the home the link points at.");
            return UNBINDABLE_HOME_EXIT_CODE;
        }
        displaced[0] = store == null
                // --home-root alone: the agent axis only. See above.
                ? dev.skillmanager.agent.AgentHomes.bindAgents(agentRoot)
                : dev.skillmanager.agent.AgentHomes.bind(store, agentRoot);
        return null;
    }

    /**
     * A command named a home whose agent config directories resolve outside
     * it, so {@code --home} could not be honoured on both axes. Its own status
     * because "the flag was refused" and "the command failed" are different
     * things to an operator and to a script — the same reason
     * {@code LauncherShims.HOME_MISMATCH_EXIT_CODE} is not 1.
     */
    public static final int UNBINDABLE_HOME_EXIT_CODE = 13;

    /**
     * The typed reason for the failure being handled, when there is one.
     *
     * <p>Set by {@link #handleExecutionException} from the exception's TYPE, so
     * a {@code --json} consumer branches on {@code "home_locked"} rather than
     * on a substring of an English sentence. Null for a command that returned
     * a non-zero code without throwing — those get {@code "failed"}, which is
     * honest: the CLI knows the command refused and does not know why.
     */
    private static String jsonErrorCode;

    static int handleExecutionException(Exception ex, CommandLine c, CommandLine.ParseResult pr)
            throws Exception {
        jsonErrorCode = classify(ex);
        // Match the auth subclass FIRST so its specific banner
        // wins; the generic GitFetcherException catch below is
        // the fall-through for every other git-clone failure
        // (subprocess non-zero, missing git on PATH for SSH,
        // checkout failure, JGit transport not in the auth set).
        GitCloneAuthException gitAuth = unwrapCause(ex, GitCloneAuthException.class);
        if (gitAuth != null) {
            return completeExecution(rootCommand(pr), pr, printGitAuthBanner(gitAuth));
        }
        GitFetcherException gitErr = unwrapCause(ex, GitFetcherException.class);
        if (gitErr != null) {
            return completeExecution(rootCommand(pr), pr, printGitFetcherBanner(gitErr));
        }
        // A confined process asked for a target outside its confinement
        // (#237). Handled here rather than at each of the six call sites so
        // that adding a seventh command whose target comes from the working
        // directory gets the typed exit for free -- the alternative is an
        // enumeration that is correct for the cases someone imagined, which
        // this file's own javadoc already calls out as a repeat defect.
        dev.skillmanager.sandbox.ConfinementEscapeException escape =
                unwrapCause(ex, dev.skillmanager.sandbox.ConfinementEscapeException.class);
        if (escape != null) {
            Log.error("%s", escape.getMessage());
            return completeExecution(rootCommand(pr), pr,
                    dev.skillmanager.sandbox.ConfinementEscapeException.EXIT_CODE);
        }
        // A worktree-engine outcome raised outside a program (MRC-32): the
        // cases are printed as the program renderer prints them -- id,
        // one-line explanation, remedy -- and the exit code is the catalog's.
        dev.skillmanager.wta.WtaCaseException wta =
                unwrapCause(ex, dev.skillmanager.wta.WtaCaseException.class);
        if (wta != null) {
            // MRC-52 (R2E-C8): the confirm line names the command that was run, so it can be run.
            java.util.List<String> self = new java.util.ArrayList<>(java.util.List.of("skill-manager"));
            if (pr != null) self.addAll(pr.originalArgs());
            return completeExecution(rootCommand(pr), pr, printWtaCaseFailure(wta, self));
        }
        // MRC-43 (C6): wta gave no outcome (not found, timeout, crash, no JSON, a
        // contradicting document): the named client case, its remedy, exit 21.
        Throwable wtaFault = unwrapCause(ex, dev.skillmanager.wta.WtaProtocolException.class);
        if (wtaFault == null) wtaFault = unwrapCause(ex, dev.skillmanager.wta.WtaUnavailableException.class);
        if (wtaFault != null) {
            return completeExecution(rootCommand(pr), pr, printWtaClientFailure(wtaFault));
        }
        // Everything else, which is where the REFUSALS live. This used to
        // `throw ex` into picocli's default handler.
        return completeExecution(rootCommand(pr), pr, printFailure(ex, c, pr));
    }

    /**
     * The fall-through printer: <b>a refusal is a message, not a crash.</b>
     *
     * <h2>What this replaced, and why it was wrong</h2>
     *
     * <p>Every exception that was not one of the four banner types above used
     * to be rethrown into picocli's default execution-exception handler, which
     * prints the whole stack. Measured on the onboarding walk:
     *
     * <pre>
     * $ skill-manager uninstall ob-alpha --dry-run
     * java.io.IOException: unit ob-alpha is claimed by skill project(s): … (remove the project lock/binding first)
     *     at dev.skillmanager.app.RemoveUseCase.buildProgram(RemoveUseCase.java:77)
     *     at dev.skillmanager.commands.UninstallCommand.call(UninstallCommand.java:62)
     *     … 13 more frames of picocli internals …
     * </pre>
     *
     * <p>33 frames across two refusals in one graph run. The first line is a
     * good refusal — it names the unit, the claimant and the remedy — and the
     * fifteen lines under it are the reason nobody reads it. These are not
     * crashes: the store was consulted, a rule said no, and the command
     * declined. An onboarding agent hits the first of them within its first
     * few commands.
     *
     * <h2>Why the fix is here rather than at the throw sites</h2>
     *
     * <p>A marker exception type would only cover the sites someone remembered
     * to convert, and this project has now shipped four defects of the shape
     * "an enumeration that was correct for the cases it imagined". It would
     * also miss the third instance the walk found, which is not ours to mark:
     * {@code project register} on a wrong-shaped {@code skill-project.toml}
     * surfaces {@code org.tomlj.TomlInvalidTypeException}, 18 frames, thrown
     * from a library. The structural property that separates the two kinds is
     * not who threw — it is <b>whether the failure has anything to say</b>. A
     * refusal carries a message written for a person; a genuine bug (NPE,
     * IndexOutOfBounds, an assertion trip) carries none, and for those the
     * trace is still the only diagnostic and is still printed unconditionally.
     *
     * <p>The trace is never lost either way: {@code --verbose} prints it, and
     * the message says so.
     *
     * @return the subcommand's {@code exitCodeOnExecutionException} — 1 by
     *         default, i.e. the same non-zero the trace path produced. This
     *         changes what a refusal PRINTS, never what it returns.
     */
    /**
     * Refuse when this process declared a confinement its own axes escape.
     *
     * <p>{@code sandbox status} is exempt, and that exemption is the whole
     * design rather than a carve-out: it is the command whose ANSWER is "you
     * are not confined". A diagnostic that refuses to run in the state it
     * exists to diagnose is useless, and an operator who cannot ask the
     * question has no way to find out which axis is wrong. Help and version
     * are exempt for the reason {@code CommandHomeAccess} exempts them.
     *
     * @return the exit code to return, or null to carry on
     */
    private static Integer refuseIfConfinementEscapes(CommandLine.ParseResult pr) {
        String path = CliAgentContext.commandPath(pr);
        // Exact paths, not a prefix: `startsWith("sandbox")` would also exempt
        // a future `sandboxes` or `sandbox-anything`, and an exemption that
        // grows by accident is how a guard stops guarding.
        if ("sandbox".equals(path) || "sandbox status".equals(path)) return null;
        if (CommandHomeAccess.helpOrVersionRequested(pr)) return null;
        dev.skillmanager.sandbox.Confinement confinement =
                dev.skillmanager.sandbox.Confinement.current();
        if (!confinement.declared() || confinement.enforceableEscapes().isEmpty()) return null;
        dev.skillmanager.sandbox.ConfinementEscapeException refusal =
                dev.skillmanager.sandbox.ConfinementEscapeException.forAxes(
                        path == null || path.isBlank() ? "skill-manager" : path, confinement);
        jsonErrorCode = dev.skillmanager.sandbox.ConfinementEscapeException.ERROR_CODE;
        Log.error("%s", refusal.getMessage());
        return dev.skillmanager.sandbox.ConfinementEscapeException.EXIT_CODE;
    }

    /**
     * A stable machine-readable reason for an exception, or {@code null}.
     *
     * <p>By TYPE, never by message. Extend it when a caller has a reason to
     * branch on a failure -- an unclassified failure is reported as
     * {@code "failed"} with the human message, which is correct and merely
     * less useful.
     */
    private static String classify(Exception ex) {
        if (unwrapCause(ex, dev.skillmanager.store.HomeContendedException.class) != null) {
            return dev.skillmanager.store.HomeContendedException.ERROR_CODE;
        }
        if (unwrapCause(ex, dev.skillmanager.policy.FrozenHomeException.class) != null) {
            return "home_frozen";
        }
        if (unwrapCause(ex, dev.skillmanager.store.NotAHomeException.class) != null) {
            return "not_a_home";
        }
        if (unwrapCause(ex, dev.skillmanager.sandbox.ConfinementEscapeException.class) != null) {
            return dev.skillmanager.sandbox.ConfinementEscapeException.ERROR_CODE;
        }
        dev.skillmanager.wta.WtaCaseException wta =
                unwrapCause(ex, dev.skillmanager.wta.WtaCaseException.class);
        if (wta != null) return "wta_" + wta.result().outcome().label();
        if (unwrapCause(ex, dev.skillmanager.wta.WtaProtocolException.class) != null
                || unwrapCause(ex, dev.skillmanager.wta.WtaUnavailableException.class) != null) {
            return "wta_client_failure";
        }
        return null;
    }

    /**
     * MRC-32: a {@link dev.skillmanager.wta.WtaCaseException} reaching the CLI.
     *
     * <p>Text: one block per case, the same lines {@code ConsoleProgramRenderer} prints
     * (case id, one-line explanation, subject, remedy). {@code --json}: one document,
     * {@code {"error":"wta_refused","message":...,"exitCode":20,"wta":{...wta's own document...}}},
     * so the agent reads every case's id, class, title and remedy, not a sentence. The exit
     * code is the catalog's for the case that stopped the operation.
     */
    public static int printWtaCaseFailure(dev.skillmanager.wta.WtaCaseException wta) {
        return printWtaCaseFailure(wta, null);
    }

    /**
     * {@link #printWtaCaseFailure(dev.skillmanager.wta.WtaCaseException)} naming {@code command}
     * (the command line that was run, e.g. {@code skill-manager uninstall x}) in the confirm line
     * of an announcement it carries, so that line is a command that runs (MRC-52, R2E-C8). An
     * {@code announced} result is not a failure: its lines are printed as information, the
     * {@code --json} document carries {@code outcome} and {@code confirm} and no {@code error}
     * key, and the exit is 0.
     */
    public static int printWtaCaseFailure(dev.skillmanager.wta.WtaCaseException wta, java.util.List<String> command) {
        dev.skillmanager.wta.WtaResult r = wta.result();
        if (r.announced()) return printWtaAnnouncement(r, command);
        for (dev.skillmanager.wta.WtaFinding f : r.cases()) {
            java.util.List<String> lines = dev.skillmanager.wta.WtaCaseRendering.lines(f);
            for (int i = 0; i < lines.size(); i++) {
                String line = i == 0 ? "wta " + r.verb() + ": " + lines.get(i) : lines.get(i);
                if (f.stops()) Log.error("%s", line);
                else Log.warn("%s", line);
            }
        }
        // MRC-43 (C6): a case this build's catalog lacks is named with wta's own remedy.
        for (dev.skillmanager.wta.WtaResult.UnknownCase u : r.unknownCases()) {
            java.util.List<String> lines = dev.skillmanager.wta.WtaCaseRendering.lines(u);
            for (int i = 0; i < lines.size(); i++) {
                Log.error("%s", i == 0 ? "wta " + r.verb() + ": " + lines.get(i) : lines.get(i));
            }
        }
        // MRC-50: a refusal that carries a new announcement (WTA-PLAN-CHANGED) shows the new set and key.
        for (String line : dev.skillmanager.wta.WtaCaseRendering.announcement(r, command)) Log.warn("%s", line);
        if (Log.isJsonMode()) {
            java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
            doc.put("error", "wta_" + r.outcome().label());
            doc.put("message", dev.skillmanager.wta.WtaCaseRendering.headline(r));
            doc.put("exitCode", r.exitCode());
            doc.put("wta", r.toJson());
            try {
                System.out.println(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(doc));
                System.out.flush();
            } catch (java.io.IOException io) {
                Log.warn("failed to emit wta JSON: %s", io.getMessage());
            }
        }
        return r.exitCode();
    }

    /**
     * MRC-52 (R2E-C8): an {@code announced} result reaching the CLI. Nothing was deleted and
     * nothing failed: the announcement is printed with a runnable confirm line ({@code command}
     * with {@code --yes --plan <digest>}; the key alone when the command is unknown), any warning
     * case with it, and under {@code --json} one document
     * {@code {"outcome":"announced","plan","confirm","exitCode":0,"wta":{...}}} -- no
     * {@code error} key. Exit 0.
     */
    public static int printWtaAnnouncement(dev.skillmanager.wta.WtaResult r, java.util.List<String> command) {
        for (dev.skillmanager.wta.WtaFinding f : r.cases()) {
            java.util.List<String> lines = dev.skillmanager.wta.WtaCaseRendering.lines(f);
            for (int i = 0; i < lines.size(); i++) {
                Log.warn("%s", i == 0 ? "wta " + r.verb() + ": " + lines.get(i) : lines.get(i));
            }
        }
        // stderr, as `skill-manager wta` prints it: stdout stays one JSON document under --json.
        for (String line : dev.skillmanager.wta.WtaCaseRendering.announcement(r, command)) System.err.println(line);
        if (Log.isJsonMode()) {
            java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
            doc.put("outcome", r.outcome().label());
            String plan = r.announcement().map(dev.skillmanager.wta.WtaAnnouncement::plan).orElse(null);
            doc.put("plan", plan);
            doc.put("confirm", plan == null ? null : command == null ? "--yes --plan " + plan
                    : dev.skillmanager.wta.WtaCaseRendering.confirmCommand(command, plan));
            doc.put("exitCode", r.exitCode());
            doc.put("wta", r.toJson());
            try {
                System.out.println(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(doc));
                System.out.flush();
            } catch (java.io.IOException io) {
                Log.warn("failed to emit wta JSON: %s", io.getMessage());
            }
        }
        return r.exitCode();
    }

    /**
     * MRC-43 (C6) / MRC-46 (R2B-C10): wta gave no outcome. Text: the client case's id and
     * title, the detail, the remedy (a specific one, e.g. "install uv", when the failure has
     * it). {@code --json}: one document that keeps the id --
     * {@code {"error":"wta_client_failure","case":"SKM-WTA-...","message","detail","remedy","exitCode":21}}.
     */
    public static int printWtaClientFailure(Throwable fault) {
        dev.skillmanager.wta.WtaClientFailure f = dev.skillmanager.wta.WtaClientFailure.of(fault);
        String remedy = fault instanceof dev.skillmanager.wta.WtaUnavailableException u ? u.remedy() : f.remedy();
        for (String line : f.lines(fault.getMessage(), remedy)) Log.error("%s", line);
        if (Log.isJsonMode()) {
            java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
            doc.put("error", "wta_client_failure");
            doc.put("case", f.id());
            doc.put("message", f.id() + ": " + f.title());
            doc.put("detail", fault.getMessage());
            doc.put("remedy", remedy);
            doc.put("exitCode", f.exitCode());
            try {
                System.out.println(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(doc));
                System.out.flush();
            } catch (java.io.IOException io) {
                Log.warn("failed to emit wta JSON: %s", io.getMessage());
            }
        }
        return f.exitCode();
    }

    static int printFailure(Exception ex, CommandLine c, CommandLine.ParseResult pr) {
        int rc = c == null ? 1 : c.getCommandSpec().exitCodeOnExecutionException();
        String message = describe(ex);
        if (message == null) {
            // Nothing to say: this is the shape where the trace IS the
            // message. Printed whether or not --verbose was passed, because
            // an operator who cannot see it has nothing at all.
            Log.error("%s failed: %s", CliAgentContext.commandPath(pr), ex.getClass().getName());
            ex.printStackTrace(System.err);
            return rc;
        }
        Log.error("%s", message);
        if (Log.isVerbose()) {
            ex.printStackTrace(System.err);
        } else {
            System.err.println("  (re-run with --verbose for the stack trace)");
        }
        return rc;
    }

    /**
     * The human half of a throwable chain, or {@code null} when it has none.
     *
     * <p>Walks causes because the message that names the actual problem is
     * frequently one or two wraps down — an {@code UncheckedIOException} over
     * the {@code IOException} that carries the refusal, a picocli
     * {@code ExecutionException} over ours. Bounded at three links: past that
     * the chain is describing plumbing rather than the failure, and an
     * unbounded walk over a self-referential cause does not terminate.
     *
     * <p>A link whose message is already quoted by one above it is dropped, so
     * the common wrap-with-the-same-text case reads as one sentence.
     */
    private static String describe(Throwable top) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        Throwable seen = null;
        for (Throwable t = top; t != null && t != seen && parts.size() < 3; t = t.getCause()) {
            seen = t;
            String m = t.getMessage();
            if (m == null || m.isBlank()) continue;
            m = m.strip();
            boolean alreadySaid = false;
            for (String p : parts) {
                if (p.contains(m)) { alreadySaid = true; break; }
            }
            if (!alreadySaid) parts.add(m);
        }
        return parts.isEmpty() ? null : String.join(" — caused by: ", parts);
    }

    private static int completeExecution(SkillManagerCli root, CommandLine.ParseResult pr, int rc) {
        // The --json safety net, before anything else prints: a failing
        // --json invocation that produced no document gets one. See
        // JsonExitEnvelope for why this is here and not at sixteen call sites.
        if (rc != 0 && Log.isJsonMode() && !JsonExitEnvelope.wroteAnything()) {
            String message = Log.lastError();
            JsonExitEnvelope.emit(rc, jsonErrorCode == null ? "failed" : jsonErrorCode,
                    message == null ? "the command failed and said nothing" : message);
        }
        jsonErrorCode = null;
        // DEF-102. HELP IS TEXT, AND TEXT ONLY.
        //
        // `skill-manager sync --help` ran the closing report program: it
        // resolved the AMBIENT home, called `store.init()`, walked every
        // `installed/<unit>.json` and printed the outstanding-error banner
        // under the usage text. Measured on a scratch home carrying one
        // AGENT_SYNC_FAILED record: `--help`, `sync --help`, `install --help`
        // and `home describe --help` each printed
        // `! skills with outstanding errors (1)`.
        //
        // Three things are wrong with that and only the first is cosmetic.
        // Someone reading `--help` did not ask about a home, so the banner is
        // noise on the one output whose whole job is to be quotable. The read
        // is not free -- it is a full walk of the home, on the command an
        // agent runs when it does not yet know what the command does. And
        // `store.init()` in there is a WRITE, held off today only by
        // CommandHomeAccess.of classifying help as READ: a guard one
        // classification away from `--help` creating a home nobody named.
        //
        // Asked of CommandHomeAccess.helpOrVersionRequested rather than
        // re-derived here, for the reason that method exists -- the
        // confinement gate and the scaffold gate already exempt exactly these
        // invocations, and a third spelling of "was this help?" is the shape
        // this epic keeps paying for.
        if (!CommandHomeAccess.helpOrVersionRequested(pr)) tryPrintOutstandingErrors();
        String commandPath = CliAgentContext.commandPath(pr);
        CliObservability.completeCurrent(commandPath, rc);
        if (isAgentContextRequested(root)) {
            CliAgentContext.emit(
                    System.err,
                    commandPath,
                    rc,
                    CliObservability.currentTraceId());
        }
        nameTheLog(pr);
        return rc;
    }

    /**
     * The one line the quiet console spends on the detail it withheld.
     *
     * <p>Printed only when something was actually demoted — a command with
     * nothing behind its verdict advertises no file, because a path to an empty
     * log is a line that costs and says nothing.
     *
     * <p><b>stderr, and never under {@code --json}.</b> This is metadata about
     * the run, not part of its result. Every machine-readable surface this CLI
     * has — {@code --json}, {@code exec --print-env}, the MCP results block —
     * is on stdout, so keeping the footer off stdout means no consumer can be
     * broken by it, including ones nobody re-audited. The {@code --json}
     * suppression is belt and braces on top of that.
     */
    private static void nameTheLog(CommandLine.ParseResult pr) {
        if (dev.skillmanager.util.RunLog.demoted() <= 0) return;
        java.nio.file.Path log = dev.skillmanager.util.RunLog.path();
        if (log == null) return;
        if (jsonRequested(pr)) return;
        System.err.println("  log: " + log);
    }

    /**
     * Whether {@code --json} is present in the raw argv.
     *
     * <p>The parsed-result form below cannot be used on a parse FAILURE —
     * there is no usable parse result, which is the whole reason that path
     * emitted nothing. Reading argv is exact here: {@code --json} is a flag on
     * every command that has it, so its presence as a token is unambiguous,
     * and a value that merely equals the string cannot occur because no option
     * in this CLI takes {@code --json} as an argument.
     */
    private static boolean declaresJson(String[] argv) {
        if (argv == null) return false;
        for (String arg : argv) if ("--json".equals(arg)) return true;
        return false;
    }

    /** Whether {@code --json} was matched anywhere in the parsed command chain. */
    private static boolean jsonRequested(CommandLine.ParseResult pr) {
        try {
            for (CommandLine.ParseResult p = pr; p != null; p = p.subcommand()) {
                if (p.hasMatchedOption("--json")) return true;
            }
        } catch (RuntimeException ignored) {
            // A command with no --json option at all: not a JSON consumer.
        }
        return false;
    }

    private static SkillManagerCli rootCommand(CommandLine.ParseResult pr) {
        if (pr == null) return null;
        Object userObject = pr.commandSpec().root().userObject();
        return userObject instanceof SkillManagerCli c ? c : null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T unwrapCause(Throwable t, Class<T> kind) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (kind.isInstance(c)) return (T) c;
        }
        return null;
    }

    /**
     * Reconcile the ambient home, when there is one.
     *
     * <p>This ran on every invocation and opened with {@code store.init()},
     * which is how {@code --version} came to lay out twelve directories in
     * whatever {@code SKILL_MANAGER_HOME} named — the scaffold was a side
     * effect of starting the process rather than of doing work. There is
     * nothing to reconcile in a home that does not exist yet, so this now
     * asks before it acts; the first writing command still creates the home
     * through its own {@code store.init()} and reconciles from then on.
     *
     * <p>"Is there one" is {@link dev.skillmanager.store.SkillStore#isHome()},
     * which is the same predicate {@code exec} and {@code home describe} refuse
     * on rather than a second spelling of it. A <em>partial</em> home therefore
     * no longer self-heals on a read command: it is not a home by that
     * predicate, so nothing here completes its layout. The first writing
     * command does, through {@code init()}.
     */
    private static void tryReconcile() {
        try {
            // HIS-14, from review of #234 (HIGH-2). TWO GATES THAT WERE NOT
            // HERE, and the second one is written down correctly ten lines
            // away in ExecCommand.refreshHome -- two spellings of one
            // decision, again, in the file that exists to remove one.
            //
            // (1) READ-ONLY. This ran before every parsed command, so a
            //     command CommandHomeAccess classifies READ_ONLY reconciled
            //     anyway. That gate governs SkillStore.init() and the
            //     reconcile's writes are not init: UnitStore.migrateFromLegacy
            //     moves a legacy sources/ tree and DELETES the directory,
            //     BindingBackfill writes the ledger, and ReconcileUseCase
            //     rewrites every projection. `home verify --home <X>` and
            //     `home close-out --home <X>` -- whose own description reads
            //     "Writes nothing; safe to run repeatedly", and which
            //     close-change.sh runs as the `wt close` gate -- therefore
            //     MUTATED the home they were asked to inspect.
            //
            // (2) FROZEN. A frozen home is not reconciled by `exec`, on the
            //     reasoning that reconciliation writes. It is the same
            //     reconciliation.
            //
            // Measured, not assumed: home-integrity is 15/15 with or without
            // this gate, because no fixture plants a home whose reconcile has
            // work to do. 15/15 was evidence that nothing asks.
            //
            // Before HIS-14 this aimed at the AMBIENT home. HIS-14 aims it at
            // the home the operator named, which is what makes an ungated
            // write this ticket's problem rather than an inherited one.
            if (dev.skillmanager.store.HomeScaffold.declared()
                    != dev.skillmanager.store.HomeScaffold.Access.WRITES_HOME) return;
            dev.skillmanager.store.SkillStore store = dev.skillmanager.store.SkillStore.defaultStore();
            if (!store.isHome()) return;
            if (dev.skillmanager.policy.HomePolicy.load(store).frozen()) return;
            store.init();
            dev.skillmanager.mcp.GatewayConfig gw = dev.skillmanager.mcp.GatewayConfig.resolve(store, null);
            dev.skillmanager.lifecycle.SkillReconciler.reconcile(store, gw);
        } catch (Throwable ignored) {}
    }

    private static boolean isAgentContextRequested(SkillManagerCli root) {
        if (root != null && root.agentContext) return true;
        String env = System.getenv("SKILL_MANAGER_AGENT_CONTEXT");
        return env != null && (env.equals("1") || env.equalsIgnoreCase("true")
                || env.equalsIgnoreCase("yes"));
    }

    private static void tryPrintOutstandingErrors() {
        // The closing report-as-program runs through ConsoleProgramRenderer:
        // OutstandingError facts are emitted by LoadOutstandingErrors and
        // the renderer's onComplete prints the banner. No extra printer call
        // needed here.
        try {
            dev.skillmanager.store.SkillStore store = dev.skillmanager.store.SkillStore.defaultStore();
            // Same reason as tryReconcile: a home that does not exist holds
            // no outstanding errors, and asking is not worth creating one.
            if (!store.isHome()) return;
            store.init();
            dev.skillmanager.mcp.GatewayConfig gw =
                    dev.skillmanager.mcp.GatewayConfig.resolve(store, null);
            new dev.skillmanager.effects.LiveInterpreter(store, gw)
                    .run(dev.skillmanager.app.ReportUseCase.buildProgram());
        } catch (Throwable ignored) {}
    }

    /**
     * Banner for a {@code git clone} that the remote refused because we
     * couldn't (or didn't) authenticate. Remediation is focused on git/SSH
     * config: the user fixes this by configuring credentials on their
     * machine.
     */
    public static int printGitAuthBanner(GitCloneAuthException ex) {
        System.err.println();
        System.err.println("ERROR: git clone refused — authentication required");
        System.err.println("URL:    " + ex.url());
        String detail = ex.getMessage();
        if (detail != null && !detail.isBlank()) {
            System.err.println("Detail: " + detail);
        }
        System.err.println();
        System.err.println("Likely fixes:");
        System.err.println("  - The repo is private. Make sure your git client can clone it directly:");
        System.err.println("        git clone " + ex.url());
        System.err.println("    If that fails too, configure credentials first (ssh-agent, gh auth, or a");
        System.err.println("    credential helper) and retry.");
        System.err.println("  - For an SSH URL: confirm `ssh -T git@<host>` succeeds and that your key is");
        System.err.println("    loaded (`ssh-add -l`).");
        System.err.println("  - For an HTTPS URL on github: `gh auth login` configures the credential");
        System.err.println("    helper that git then uses automatically.");
        System.err.println("  - To use SSH for a github source instead of HTTPS, install via:");
        System.err.println("        skill-manager install git@github.com:owner/repo.git");
        System.err.println();
        return GitCloneAuthException.EXIT_CODE;
    }

    /**
     * Banner for a {@code git clone} that failed for a reason other
     * than authentication — subprocess non-zero, missing host git for
     * an SSH URL, JGit transport error, checkout failed. Keeps the
     * full stderr in scope (the operator usually needs it to diagnose)
     * but wraps it in a header that names the URL up front.
     */
    public static int printGitFetcherBanner(GitFetcherException ex) {
        System.err.println();
        System.err.println("ERROR: git clone failed");
        System.err.println("URL:    " + ex.url());
        String detail = ex.getMessage();
        if (detail != null && !detail.isBlank()) {
            System.err.println("Detail:");
            for (String line : detail.split("\\r?\\n")) {
                System.err.println("  " + line);
            }
        }
        System.err.println();
        System.err.println("Likely fixes:");
        System.err.println("  - Reproduce locally with: `git clone " + ex.url() + "` — the same error");
        System.err.println("    should surface, and your normal git config (proxy, certs, network) is");
        System.err.println("    the right place to fix it.");
        System.err.println("  - For a github source, try the SSH form if HTTPS hits a wall (or vice versa):");
        System.err.println("        skill-manager install git@github.com:owner/repo.git");
        System.err.println();
        return GitFetcherException.EXIT_CODE;
    }

}
