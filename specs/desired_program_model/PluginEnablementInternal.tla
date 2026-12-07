------------------------ MODULE PluginEnablementInternal ------------------------
\* monorepo-cache epic, MRC-4 (#460) policy slice: which enablements of the
\* hooks plugin an agent session loads in a checkout, and which home the hook
\* then reports.
\*
\* WHY A SIBLING MODULE. External and HomeVerdictsInternal model a home's
\* marketplace as present-or-not. MRC-4 is about what that leaves out: an
\* agent loads EVERY enablement in force for the working directory, from every
\* scope, so three homes that each registered correctly on their own add up to
\* three hook registrations in one session. That is a property of the set of
\* enablements a checkout sees, and this module holds only that.
\*
\* THE ABSTRACTION. Homes in tiers root <- project <- worktree; each owns one
\* checkout (the working directory its sessions start in).
\*   marketplace[h] -- the plugins home h's registered marketplace lists
\*                     ({} until the home registers one)
\*   inForce[k]     -- the enablements a session started in home k's checkout
\*                     loads, each << home whose marketplace it names, plugin >>,
\*                     whatever scope it was written in (user, project, local)
\*   registered[k]  -- RegisterHomePlugins has run for k
\*   pruned[k]      -- PruneStaleEnablements has run for k
\*   session        -- the last SessionStart: where, what it loaded, how many
\*                     status blocks the hooks printed, the home they reported
\*
\* Init is the state found at schedule revision 2, in every combination: the
\* root's user-scope enablement is in force everywhere; a project or worktree
\* checkout may ALSO carry its own and its ancestors' enablements; and stale
\* enablements of the retired standalone plugin (skt@skill-manager,
\* skt@skill-manager-<hash>) may sit beside them. No marketplace lists the
\* retired plugin, but its copies are still in the agent's plugin cache, so an
\* enablement naming it still loads hooks.
\*
\* THE POLICY CONSTANTS, one per pre-MRC-4 behaviour:
\*   RegistrationPolicy -- "ADDITIVE" (pre-MRC-4: a home adds its enablement
\*                         beside whatever is in force) | "MOST_SPECIFIC_ONLY"
\*   PrunePolicy        -- "KEEP_UNLISTED" (pre-MRC-4: never removed)
\*                         | "REMOVE_UNLISTED"
\*   SktResolution      -- "PATH" (pre-MRC-4: the hook runs the skt on PATH,
\*                         which is the root home's) | "OWNING_HOME"
\*   HookIdempotence    -- "NONE" (pre-MRC-4: every loaded copy prints)
\*                         | "PER_SESSION" (a duplicate load prints nothing)
\*
\* NO CASE ADAPTERS. The executable pins are the unit tests and the
\* session-hooks graph; neither is state here.
\*
\* SCOPE: one hooks plugin, one agent. Claude and Codex are the same slice run
\* twice. The `home doctor`-style report is read-only and not modelled.
\*
\* HOW TO RUN (from specs/desired_program_model):
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal.cfg                       -> No error
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal_regression_additive.cfg   -> MUST FAIL
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal_regression_stalekept.cfg  -> MUST FAIL
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal_regression_rootskt.cfg    -> MUST FAIL

EXTENDS Naturals, FiniteSets

CONSTANTS
  Homes,              \* a parent-closed subset of {"root","project","worktree"}
  HooksPlugin,        \* the plugin that carries the skt hooks today
  RetiredPlugin,      \* the standalone plugin no marketplace lists any more
  NoSession,
  RegistrationPolicy,
  PrunePolicy,
  SktResolution,
  HookIdempotence

ASSUME Homes \subseteq {"root", "project", "worktree"} /\ "root" \in Homes
ASSUME HooksPlugin # RetiredPlugin
ASSUME RegistrationPolicy \in {"ADDITIVE", "MOST_SPECIFIC_ONLY"}
ASSUME PrunePolicy \in {"KEEP_UNLISTED", "REMOVE_UNLISTED"}
ASSUME SktResolution \in {"PATH", "OWNING_HOME"}
ASSUME HookIdempotence \in {"NONE", "PER_SESSION"}

HasParent(h) == h # "root"
Parent(h) == IF h = "worktree" THEN "project" ELSE "root"
ASSUME \A h \in Homes: HasParent(h) => Parent(h) \in Homes

\* The homes whose settings a session in k's checkout can see: k and above.
AtOrAbove(k) ==
  {k} \cup (IF HasParent(k) THEN {Parent(k)} \cup
              (IF HasParent(Parent(k)) THEN {Parent(Parent(k))} ELSE {})
            ELSE {})

Plugins == {HooksPlugin, RetiredPlugin}
Enablements == Homes \X Plugins

VARIABLES marketplace, inForce, registered, pruned, session

vars == << marketplace, inForce, registered, pruned, session >>

TypeOK ==
  /\ marketplace \in [Homes -> SUBSET Plugins]
  /\ inForce \in [Homes -> SUBSET Enablements]
  /\ registered \in [Homes -> BOOLEAN]
  /\ pruned \in [Homes -> BOOLEAN]
  /\ session \in {NoSession}
       \cup [cwd: Homes, loaded: SUBSET Enablements, refreshed: BOOLEAN,
             printed: 0..Cardinality(Enablements), reports: Homes]

\* The user-scope enablement every checkout starts with.
RootEnablement == << "root", HooksPlugin >>

\* What revision 2 found lying around a checkout, any subset of it.
Legacy(k) ==
  {<< a, HooksPlugin >>: a \in AtOrAbove(k)}
    \cup {<< "root", RetiredPlugin >>, << k, RetiredPlugin >>}

Init ==
  /\ marketplace = [h \in Homes |-> IF h = "root" THEN {HooksPlugin} ELSE {}]
  /\ inForce \in [Homes -> SUBSET Enablements]
  /\ \A k \in Homes: RootEnablement \in inForce[k] /\ inForce[k] \subseteq Legacy(k)
  /\ registered = [h \in Homes |-> FALSE]
  /\ pruned = [h \in Homes |-> FALSE]
  /\ session = NoSession

\* An enablement names a plugin its marketplace lists.
Listed(e) == e[2] \in marketplace[e[1]]

\* @command RegisterHomePlugins
\* @port plugins/PluginMarketplace + plugins/MarketplaceRegistrations
\*       (`home refresh-plugins`)
\* Home k registers its marketplace and enables the hooks plugin for its
\* checkout. MOST_SPECIFIC_ONLY: k's enablement REPLACES every other home's
\* enablement of that plugin for this checkout. ADDITIVE leaves them.
RegisterHomePlugins(k) ==
  /\ marketplace' = [marketplace EXCEPT ![k] = {HooksPlugin}]
  /\ inForce' = [inForce EXCEPT ![k] =
       IF RegistrationPolicy = "MOST_SPECIFIC_ONLY"
         THEN {<< k, HooksPlugin >>} \cup {e \in inForce[k]: e[2] # HooksPlugin}
         ELSE inForce[k] \cup {<< k, HooksPlugin >>}]
  /\ registered' = [registered EXCEPT ![k] = TRUE]
  /\ UNCHANGED << pruned, session >>

\* @command PruneStaleEnablements
\* @port plugins/HarnessPluginCli (`home refresh-plugins`, the prune half)
\* Remove from k's checkout every enablement naming a plugin no marketplace
\* lists. Runs after k's marketplace is registered, as refresh-plugins does.
PruneStaleEnablements(k) ==
  /\ registered[k]
  /\ inForce' = [inForce EXCEPT ![k] =
       IF PrunePolicy = "REMOVE_UNLISTED"
         THEN {e \in inForce[k]: Listed(e)}
         ELSE inForce[k]]
  /\ pruned' = [pruned EXCEPT ![k] = TRUE]
  /\ UNCHANGED << marketplace, registered, session >>

\* @command SessionStart
\* @port tla-spec-dev plugin: hooks/hooks.json, hooks/skt-session-start.sh
\* An agent starts in k's checkout. It loads every enablement in force; each
\* is one hook registration and each fires. The hook prints skt's status for
\* the home skt resolves to.
SessionStart(k) ==
  /\ session' =
       [cwd |-> k,
        loaded |-> inForce[k],
        refreshed |-> registered[k] /\ pruned[k],
        printed |-> IF HookIdempotence = "PER_SESSION"
                      THEN (IF inForce[k] = {} THEN 0 ELSE 1)
                      ELSE Cardinality(inForce[k]),
        reports |-> IF SktResolution = "OWNING_HOME" THEN k ELSE "root"]
  /\ UNCHANGED << marketplace, inForce, registered, pruned >>

Next == \E k \in Homes:
  RegisterHomePlugins(k) \/ PruneStaleEnablements(k) \/ SessionStart(k)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* GOAL-one-hook-per-session (a): a session started after its home was
\* refreshed loads exactly one hook registration, and it is the one belonging
\* to the home that owns the working directory.
OneHookRegistrationPerRefreshedSession ==
  (session # NoSession /\ session.refreshed) =>
    /\ Cardinality(session.loaded) = 1
    /\ session.loaded = {<< session.cwd, HooksPlugin >>}

\* GOAL-one-hook-per-session (b): once pruned, a checkout holds no enablement
\* naming a plugin no marketplace lists.
NoEnablementNamesAnUnlistedPluginAfterPrune ==
  \A k \in Homes: pruned[k] => \A e \in inForce[k]: Listed(e)

\* GOAL-one-hook-per-session (c): the status a session is shown is for the
\* home that owns its working directory.
HookReportsTheHomeOwningTheWorkingDirectory ==
  session # NoSession => session.reports = session.cwd

\* The hook scripts are idempotent per session: even a session started BEFORE
\* any refresh, loading several copies, prints one status.
ASessionPrintsAtMostOneStatus ==
  session # NoSession => session.printed <= 1

=============================================================================
