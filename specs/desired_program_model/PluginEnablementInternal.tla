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
\*   written[k]     -- the enablements WRITTEN where a session in home k's
\*                     checkout can read them, each << home whose marketplace
\*                     it names, plugin >>, whatever scope it was written in
\*                     (user, project, local). An enablement naming the root's
\*                     marketplace is at user scope, which every checkout reads
\*   disabled[k]    -- the written enablements k's own checkout config turns
\*                     off. An override: the entry it disables stays written
\*   registered[k]  -- RegisterHomePlugins has run for k
\*   pruned[k]      -- PruneStaleEnablements has run for k
\*   overreach      -- ghost: a prune removed an enablement naming a
\*                     marketplace that is not the pruning home's
\*   session        -- the last SessionStart: where, what it loaded, how many
\*                     status blocks the hooks printed, the home they reported
\*
\* IN FORCE IS WRITTEN MINUS OVERRIDDEN, AND ONLY IN THE CHECKOUT DIRECTORY
\* (MRC-4 as built). A home does not rewrite another home's scope: the root's
\* enablement has to stay on for every directory that has no home of its own.
\* So a project or worktree home leaves the less specific copies written and
\* disables them from its checkout's own config. An agent that applies that
\* config only to a session started IN the checkout directory (Claude) reads
\* the user scope alone from a subdirectory: the override is not seen there
\* and the root's copy is the one loaded (MRC-4-DF-01, open;
\* PluginEnablementInternal_finding_subdirectory keeps it executable). An agent
\* that walks up to the checkout (Codex) is the "checkout" case everywhere.
\*
\* Init is the state found at schedule revision 2, in every combination: the
\* root's user-scope enablement is in force everywhere; a project or worktree
\* checkout may ALSO carry its own and its ancestors' enablements; and stale
\* enablements of the retired standalone plugin (skt@skill-manager,
\* skt@skill-manager-<hash>) may sit beside them. No marketplace lists the
\* retired plugin, but its copies are still in the agent's plugin cache, so an
\* enablement naming it still loads hooks.
\*
\* THE POLICY CONSTANTS, one per behaviour MRC-4 must not ship:
\*   RegistrationPolicy -- "ADDITIVE" (pre-MRC-4: a home adds its enablement
\*                         beside whatever is in force) | "MOST_SPECIFIC_ONLY"
\*                         | "MOST_SPECIFIC_REPLACES" (the less specific copies
\*                         are deleted from the scope they were written in)
\*   PrunePolicy        -- "KEEP_UNLISTED" (pre-MRC-4: never removed)
\*                         | "REMOVE_UNLISTED" (those naming the pruning home's
\*                         own marketplace) | "REMOVE_EVERY_UNLISTED" (every
\*                         unlisted enablement the checkout sees)
\*   SktResolution      -- "PATH" (pre-MRC-4: the hook runs the skt on PATH,
\*                         which is the root home's) | "OWNING_HOME"
\*   HookIdempotence    -- "NONE" (pre-MRC-4: every loaded copy prints)
\*                         | "PER_SESSION" (a duplicate load prints nothing)
\*
\* NO CASE ADAPTERS. The executable pins are the unit tests and the
\* session-hooks graph; neither is state here.
\*
\* SCOPE: one hooks plugin, one agent per session. A session's environment
\* either leaves SKILL_MANAGER_HOME unset or names the root home with it. The
\* 60 seconds within which loads of one session start count as duplicates are
\* not modelled: a session start is one step. The `home doctor`-style report
\* is read-only and not modelled.
\*
\* HOW TO RUN (from specs/desired_program_model):
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal.cfg                       -> No error
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal_regression_*.cfg          -> MUST FAIL
\*   run_tlc.sh PluginEnablementInternal.tla PluginEnablementInternal_finding_subdirectory.cfg  -> MUST FAIL

EXTENDS Naturals, FiniteSets

CONSTANTS
  Homes,              \* a parent-closed subset of {"root","project","worktree"}
  HooksPlugin,        \* the plugin that carries the skt hooks today
  RetiredPlugin,      \* the standalone plugin no marketplace lists any more
  NoSession,
  NoEnv,              \* SKILL_MANAGER_HOME is not set in the session
  RegistrationPolicy,
  PrunePolicy,
  SktResolution,
  HookIdempotence

ASSUME Homes \subseteq {"root", "project", "worktree"} /\ "root" \in Homes
ASSUME HooksPlugin # RetiredPlugin
ASSUME RegistrationPolicy \in {"ADDITIVE", "MOST_SPECIFIC_ONLY", "MOST_SPECIFIC_REPLACES"}
ASSUME PrunePolicy \in {"KEEP_UNLISTED", "REMOVE_UNLISTED", "REMOVE_EVERY_UNLISTED"}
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
Places == {"checkout", "subdirectory"}

VARIABLES marketplace, written, disabled, registered, pruned, overreach, session

vars == << marketplace, written, disabled, registered, pruned, overreach, session >>

TypeOK ==
  /\ marketplace \in [Homes -> SUBSET Plugins]
  /\ written \in [Homes -> SUBSET Enablements]
  /\ disabled \in [Homes -> SUBSET Enablements]
  /\ registered \in [Homes -> BOOLEAN]
  /\ pruned \in [Homes -> BOOLEAN]
  /\ overreach \in BOOLEAN
  /\ session \in {NoSession}
       \cup [cwd: Homes, place: Places, env: {NoEnv, "root"}, id: BOOLEAN,
             loaded: SUBSET Enablements, refreshed: BOOLEAN,
             printed: 0..Cardinality(Enablements), reports: Homes]

\* The user-scope enablement every checkout starts with.
RootEnablement == << "root", HooksPlugin >>

\* What revision 2 found lying around a checkout, any subset of it.
Legacy(k) ==
  {<< a, HooksPlugin >>: a \in AtOrAbove(k)}
    \cup {<< "root", RetiredPlugin >>, << k, RetiredPlugin >>}

Init ==
  /\ marketplace = [h \in Homes |-> IF h = "root" THEN {HooksPlugin} ELSE {}]
  /\ written \in [Homes -> SUBSET Enablements]
  /\ \A k \in Homes: RootEnablement \in written[k] /\ written[k] \subseteq Legacy(k)
  /\ disabled = [h \in Homes |-> {}]
  /\ registered = [h \in Homes |-> FALSE]
  /\ pruned = [h \in Homes |-> FALSE]
  /\ overreach = FALSE
  /\ session = NoSession

\* An enablement names a plugin its marketplace lists.
Listed(e) == e[2] \in marketplace[e[1]]

\* What a session loads. In the checkout directory: what is written, less
\* what the checkout's own config disables. In a subdirectory of a project or
\* worktree checkout: the user scope alone, with no override applied.
InForce(k, place) ==
  IF place = "checkout" \/ k = "root"
    THEN written[k] \ disabled[k]
    ELSE {e \in written[k]: e[1] = "root"}

\* @command RegisterHomePlugins
\* @port plugins/PluginMarketplace + plugins/MarketplaceRegistrations
\*       (`home refresh-plugins`)
\* Home k registers its marketplace and enables the hooks plugin for its
\* checkout. MOST_SPECIFIC_ONLY: every other home's enablement of that plugin
\* is OVERRIDDEN from the checkout's own config and stays written.
\* MOST_SPECIFIC_REPLACES deletes them. ADDITIVE leaves them in force.
RegisterHomePlugins(k) ==
  LET others == {e \in written[k]: e[2] = HooksPlugin /\ e[1] # k} IN
  /\ marketplace' = [marketplace EXCEPT ![k] = {HooksPlugin}]
  /\ written' = [written EXCEPT ![k] =
       IF RegistrationPolicy = "MOST_SPECIFIC_REPLACES"
         THEN (written[k] \ others) \cup {<< k, HooksPlugin >>}
         ELSE written[k] \cup {<< k, HooksPlugin >>}]
  /\ disabled' = [disabled EXCEPT ![k] =
       IF RegistrationPolicy = "MOST_SPECIFIC_ONLY" THEN others ELSE disabled[k]]
  /\ registered' = [registered EXCEPT ![k] = TRUE]
  /\ UNCHANGED << pruned, overreach, session >>

\* @command PruneStaleEnablements
\* @port plugins/HarnessPluginCli (`home refresh-plugins`, the prune half)
\* Remove the enablements that name a plugin k's OWN marketplace does not
\* list. An enablement naming another home's marketplace is that home's to
\* prune. Where k's enablements are written is read by every checkout below
\* k (the root's is the user scope), so they go from all of those. Runs
\* after k's marketplace is registered, as refresh-plugins does.
PruneStaleEnablements(k) ==
  LET mine(e) == e[1] = k /\ ~Listed(e)
      every == {e \in written[k]: ~Listed(e)}
  IN
  /\ registered[k]
  /\ written' = [j \in Homes |->
       CASE PrunePolicy = "KEEP_UNLISTED" -> written[j]
         [] PrunePolicy = "REMOVE_EVERY_UNLISTED" ->
              IF j = k THEN written[j] \ every ELSE written[j]
         [] OTHER ->
              IF k \in AtOrAbove(j) THEN {e \in written[j]: ~mine(e)} ELSE written[j]]
  /\ overreach' = (overreach \/ (PrunePolicy = "REMOVE_EVERY_UNLISTED"
                                   /\ \E e \in every: e[1] # k))
  /\ pruned' = [pruned EXCEPT ![k] = TRUE]
  /\ UNCHANGED << marketplace, disabled, registered, session >>

\* @command SessionStart
\* @port tla-spec-dev plugin: hooks/hooks.json, hooks/skt-session-start.sh
\* An agent starts in k's checkout, or in a subdirectory of it. It loads every
\* enablement in force there; each is one hook registration and each fires.
\* The hook runs the skt of the home that owns the working directory, and skt
\* reports the home SKILL_MANAGER_HOME names when the session sets it. A
\* duplicate load prints nothing when the hook input carries a session id;
\* without one the hook cannot tell, and reports every time (fail open).
SessionStart(k, place, env, id) ==
  LET loaded == InForce(k, place) IN
  /\ session' =
       [cwd |-> k, place |-> place, env |-> env, id |-> id,
        loaded |-> loaded,
        refreshed |-> \A a \in AtOrAbove(k): registered[a] /\ pruned[a],
        printed |-> IF HookIdempotence = "PER_SESSION" /\ id
                      THEN (IF loaded = {} THEN 0 ELSE 1)
                      ELSE Cardinality(loaded),
        reports |-> IF env # NoEnv THEN env
                    ELSE IF SktResolution = "OWNING_HOME" THEN k ELSE "root"]
  /\ UNCHANGED << marketplace, written, disabled, registered, pruned, overreach >>

Next == \E k \in Homes:
  \/ RegisterHomePlugins(k)
  \/ PruneStaleEnablements(k)
  \/ \E place \in Places, env \in {NoEnv, "root"}, id \in BOOLEAN:
       SessionStart(k, place, env, id)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* GOAL-one-hook-per-session (a): a session started in a checkout directory
\* whose home, and every home above it, has been refreshed loads exactly one
\* hook registration, and it is the one belonging to the home that owns the
\* working directory. (Every home above it: a stale enablement at user scope
\* is the root's to prune.)
OneHookRegistrationPerRefreshedSession ==
  (session # NoSession /\ session.refreshed /\ session.place = "checkout") =>
    /\ Cardinality(session.loaded) = 1
    /\ session.loaded = {<< session.cwd, HooksPlugin >>}

\* THE STRONGER READING THE CODE DOES NOT SATISFY (MRC-4-DF-01): the same in a
\* subdirectory. Checked only by PluginEnablementInternal_finding_subdirectory.
OneHookRegistrationInASubdirectoryToo ==
  (session # NoSession /\ session.refreshed) =>
    session.loaded = {<< session.cwd, HooksPlugin >>}

\* GOAL-one-hook-per-session (b): once a home has pruned, no checkout holds an
\* enablement naming a plugin THAT HOME's marketplace does not list; so once
\* a home and every home above it have pruned, its checkout holds no
\* enablement naming an unlisted plugin at all.
NoEnablementNamesAnUnlistedPluginAfterPrune ==
  \A k \in Homes:
    /\ pruned[k] => \A j \in Homes: \A e \in written[j]: e[1] = k => Listed(e)
    /\ (\A a \in AtOrAbove(k): pruned[a]) => \A e \in written[k]: Listed(e)

\* MRC-4: a home prunes only enablements naming its own marketplace.
APruneRemovesOnlyItsOwnMarketplacesEnablements ==
  ~overreach

\* MRC-4: a less specific enablement is overridden, never removed. The root's
\* stays written for every checkout: it is what a directory with no home of
\* its own loads, and the operator's user scope is not a home's to rewrite.
ALessSpecificEnablementIsOverriddenNotRemoved ==
  \A k \in Homes: RootEnablement \in written[k]

\* GOAL-one-hook-per-session (c): the status a session is shown is for the
\* home that owns its working directory -- unless the session's environment
\* names another home with SKILL_MANAGER_HOME, which skt obeys.
HookReportsTheHomeOwningTheWorkingDirectory ==
  session # NoSession =>
    session.reports = (IF session.env = NoEnv THEN session.cwd ELSE session.env)

\* The hook scripts are idempotent per session: even a session started BEFORE
\* any refresh, loading several copies, prints one status -- when the hook
\* input carries the session id that makes a duplicate recognisable.
ASessionPrintsAtMostOneStatus ==
  (session # NoSession /\ session.id) => session.printed <= 1

=============================================================================
