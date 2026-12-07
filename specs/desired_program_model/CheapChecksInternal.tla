--------------------------- MODULE CheapChecksInternal ---------------------------
\* cheap-checks (#414) policy slice. Written after that epic closed (MRC-2,
\* #465), because the epic ran with no TLA+ workflow: every behaviour below
\* shipped as a merged PR and a graph node, and none of it was in the model.
\* Nothing here was used to decide any cheap-checks ticket.
\*
\* WHAT THE EPIC CHANGED, in one sentence each, and the group that holds it:
\*   identity   -- a clean git checkout's identity is its COMMIT, read without
\*                 opening a file; anything the commit cannot vouch for falls
\*                 back to the byte walk (CC-1 #445, sparse margin CC-5 #449).
\*   pair       -- `home close-out` / `home sync` call a pair that is clean at
\*                 one commit on the same refs UNCHANGED before reading either
\*                 tree (CC-3 #447).
\*   scope      -- `sync <unit>` runs CLI installers and re-projects plugins for
\*                 the units it NAMES, and says what it left (CC-2 #446, CC-4 #448).
\*   exclusion  -- a path a unit declares `excluded_from_install` is absent on
\*                 disk while every git operation still works (CC-5 #449).
\*   index      -- `home clone` refreshes the git index of each checkout it
\*                 copied, so the first check does not re-hash the tree (CC-7 #451).
\*   scripts    -- `artifacts stale` answers for an install script from a git
\*                 stamp when git can confirm it, and from the bytes otherwise
\*                 (CC-7 #451).
\*
\* WHY A NEW SIBLING AND NOT MORE STATE IN AN EXISTING MODULE. Each behaviour
\* needs facts no existing module carries (which paths git status can see, which
\* units a sync named, whether an index entry's stat data is current), and the
\* modules that could host them are at or near their budget: External's sync
\* slice is budget-limited, and HomeVerdictsInternal already sums six groups
\* across twenty-two configurations. This module uses HomeVerdictsInternal's
\* construction: Init picks ONE group per behaviour (cc_group) and every action
\* is guarded on it, so the state space is the SUM of the groups. The groups
\* write DISJOINT variables and every invariant reads only its own group's. That
\* has to keep holding: an invariant that read two groups would only ever be
\* checked over states in which one of them sits at Init.
\*
\* WHAT THIS MODULE DOES NOT RESTATE.
\*   GitHistoryInternal.Verdict -- which of two DIFFERING homes is ahead. The
\*     pair group stops where that begins: a pair that is not clean-and-equal
\*     "takes the existing comparison", which is that module's and External's.
\*   CliPinInternal -- what a CLI install pass does once it runs. The scope
\*     group is only about WHICH units' installers a sync runs at all.
\*   HomeVerdictsInternal's marketplace group -- under which identity a sync
\*     registers a marketplace. The scope group is about which plugins it
\*     reinstalls through the agents' CLIs.
\*   Internal's clone slice -- that a clone is complete and re-anchored. The
\*     index group is about one file the copy carries, .git/index.
\*
\* "READ" IS PRODUCT BEHAVIOUR HERE, NOT A TEST. The epic's goal was that a
\* check costs what changed. `*_read` records whether the command opened file
\* contents; the graph assertion shape_clean_checkout_reads_no_file_contents
\* observes the same fact from outside. No graph node, pytest job or CI step is
\* state in this module (planning_rules.semantic_model_rule).
\*
\* NO CASE ADAPTERS. The @command annotations name the production path an action
\* stands for. The executable pins are the cheap-checks graph nodes
\* (cheap.stale-time, cheap.edit-detection, cheap.close-out,
\* cheap.foreign-installers, cheap.foreign-projection, cheap.install-exclusion)
\* and the unit tests named beside each group.
\*
\* THE REGRESSION CONFIGURATIONS ARE EXPECTED TO FAIL. Each flips ONE policy
\* constant back to the behaviour shipped before the named PR and must keep
\* producing a counterexample to its target invariant.
\*
\* HOW TO RUN:
\*   run_tlc.sh CheapChecksInternal.tla CheapChecksInternal.cfg              -> No error
\*   run_tlc.sh CheapChecksInternal.tla CheapChecksInternal_regression_*.cfg -> MUST FAIL
\*   tlc2 -continue -config CheapChecksInternal_probe_reach.cfg CheapChecksInternal.tla
\*                                                       -> all 7 probes violated

EXTENDS Naturals, FiniteSets

CONSTANTS
  \* identity group
  IdentitySource,    \* "BYTE_WALK" (pre-#445) | "CLEAN_COMMIT"
  SparseIdentity,    \* "NEVER_CLEAN" (#445 as merged, before #449) | "MANAGED_EXCLUSION"
  \* pair group
  PairIdentity,      \* "ALWAYS_COMPARE_BYTES" (pre-#447) | "CLEAN_COMMIT_FIRST"
  \* scope group
  CliScope,          \* "WHOLE_HOME" (pre-#446) | "NAMED_UNITS"
  ProjectionScope,   \* "WHOLE_HOME" (pre-#448) | "NAMED_UNITS"
  \* exclusion group
  InstallExclusion,  \* "IGNORED" (pre-#449) | "SPARSE_CHECKOUT"
  \* index group
  CloneIndex,        \* "AS_COPIED" (pre-#451) | "REFRESHED"
  \* scripts group
  ScriptFreshness    \* "BYTES_ONLY" (pre-#451) | "GIT_CONFIRMS"

ASSUME IdentitySource \in {"BYTE_WALK", "CLEAN_COMMIT"}
ASSUME SparseIdentity \in {"NEVER_CLEAN", "MANAGED_EXCLUSION"}
ASSUME PairIdentity \in {"ALWAYS_COMPARE_BYTES", "CLEAN_COMMIT_FIRST"}
ASSUME CliScope \in {"WHOLE_HOME", "NAMED_UNITS"}
ASSUME ProjectionScope \in {"WHOLE_HOME", "NAMED_UNITS"}
ASSUME InstallExclusion \in {"IGNORED", "SPARSE_CHECKOUT"}
ASSUME CloneIndex \in {"AS_COPIED", "REFRESHED"}
ASSUME ScriptFreshness \in {"BYTES_ONLY", "GIT_CONFIRMS"}

VARIABLES
  cc_group,

  \* identity: one unit directory, recorded when it was a clean install at c1
  i_own,        \* BOOLEAN, fixed: the directory is its own git repository
  i_sparse,     \* BOOLEAN, fixed: installed as a sparse checkout with a declared exclusion
  i_head,       \* the commit checked out
  i_facts,      \* SUBSET Facts: what is on disk beside the committed tree
  i_judged,     \* the identity has been asked for since the directory last changed
  i_changed,    \* ... and it differed from the recorded one
  i_read,       \* ... and file contents were read to answer

  \* pair: one unit in a worktree home (src) and the home it closes into (dst)
  q_commit,     \* [Sides -> Commits]
  q_edit,       \* [Sides -> Edits]   uncommitted content, "none" when clean
  q_refs,       \* [Sides -> RefSets] the gitHistoryDigest of that side
  q_verdict,    \* "none" | "unchanged" | "compared"
  q_read,       \* either tree's bytes were read to reach the verdict

  \* scope: two installed units, the one a sync names and one it does not
  sc_built,       \* [ScUnits -> BOOLEAN] its CLI artifact runs from this home
  sc_edited,      \* [ScUnits -> BOOLEAN] its install script changed since it last ran
  sc_enabled,     \* [ScUnits -> BOOLEAN] its plugin is installed in the agent
  sc_target,      \* "none" | "one" | "all" | "harness": what the last sync named
  sc_ran,         \* SUBSET ScUnits: installers the last sync ran
  sc_reprojected, \* SUBSET ScUnits: plugins it reinstalled through the agent's CLI
  sc_warned_cli,  \* SUBSET ScUnits: units whose unbuilt tool it named
  sc_warned_agent,\* SUBSET ScUnits: plugins it named as not in the agent

  \* exclusion: one unit and one path it may declare excluded_from_install
  x_declares,   \* BOOLEAN, fixed: the root manifest declares the path
  x_source,     \* fixed: "git_partial" | "git_full" | "plain_dir"
  x_installed,
  x_on_disk,    \* files exist at the excluded path in the working tree
  x_in_head,    \* the path is in the tree HEAD names
  x_blobs_local,\* its blobs are in this repository's .git
  x_status,     \* "clean" | "dirty": what `git status` says of the fresh install
  x_committed,  \* an agent has committed in the checkout
  x_kept,       \* ... and that commit's tree still holds the excluded path
  x_planted,    \* something wrote a file at the excluded path after install
  x_said,       \* what the install reported about the exclusion

  \* index: one unit checkout that a `home clone` copies
  n_gitdir,     \* fixed: "inside" | "outside" (a .git file naming another checkout)
  n_cloned,
  n_index,      \* "fresh" | "stat_stale": the copy's .git/index against the copy's files
  n_warned,     \* the clone said it left this index as copied
  n_checked,    \* a gate has asked `git status` of the copy
  n_rehashed,   \* ... and git re-hashed the tree to answer

  \* scripts: one skill-script CLI row and the skill-scripts/ subtree behind it
  t_disk,       \* the version of the script bytes on disk
  t_head,       \* the version HEAD:skill-scripts holds
  t_rec,        \* the version the row's byte digest was taken from
  t_stamp,      \* the tree version in install_git_inputs, 0 = no stamp
  t_fresh,      \* this build synced or cloned since the scripts or HEAD last moved
  t_answer,     \* "none" | "current" | "stale": `artifacts stale` for the row
  t_read        \* the script bytes were read to answer

identity_vars == << i_own, i_sparse, i_head, i_facts, i_judged, i_changed, i_read >>
pair_vars == << q_commit, q_edit, q_refs, q_verdict, q_read >>
scope_vars == << sc_built, sc_edited, sc_enabled, sc_target, sc_ran, sc_reprojected,
                 sc_warned_cli, sc_warned_agent >>
exclusion_vars == << x_declares, x_source, x_installed, x_on_disk, x_in_head,
                     x_blobs_local, x_status, x_committed, x_kept, x_planted, x_said >>
index_vars == << n_gitdir, n_cloned, n_index, n_warned, n_checked, n_rehashed >>
script_vars == << t_disk, t_head, t_rec, t_stamp, t_fresh, t_answer, t_read >>

vars == << cc_group, identity_vars, pair_vars, scope_vars, exclusion_vars,
           index_vars, script_vars >>

Groups == {"identity", "pair", "scope", "exclusion", "index", "scripts"}

Commits == {"c1", "c2"}

\* What can be on disk beside the committed tree, by what git status makes of it.
\*   tracked_edit     -- an edited tracked file: status reports it
\*   untracked_file   -- a new file: status reports it
\*   generated        -- untracked bytecode (__pycache__): status reports it and
\*                       the caller's notContent predicate discounts it
\*   ignored          -- a file the unit's own committed .gitignore ignores:
\*                       status never names it. Owner policy (#445): an ignored
\*                       file is not part of a unit's identity.
\*   hidden_edit      -- content behind an assume-unchanged or hand-set
\*                       skip-worktree entry, or a file .git/info/exclude hides:
\*                       status is blind to it BY CONSTRUCTION
\*   planted_excluded -- a file at a path the install excluded (sparse only):
\*                       also invisible to status
Facts == {"tracked_edit", "untracked_file", "generated", "ignored", "hidden_edit",
          "planted_excluded"}
Content == {"tracked_edit", "untracked_file", "hidden_edit", "planted_excluded"}

Sides == {"src", "dst"}
Edits == {"none", "e1", "e2"}
RefSets == {"r1", "r2"}

ScUnits == {"named", "other"}

\* A group's fixed facts vary only in behaviours OF that group. Everywhere else
\* they sit at one value, so the initial states are the sum over the groups and
\* not the product of every group's fixed facts.
FixedFor(group, values, idle) == IF cc_group = group THEN values ELSE {idle}

Init ==
  /\ cc_group \in Groups
  \* identity
  /\ i_own \in FixedFor("identity", BOOLEAN, TRUE)
  /\ i_sparse \in FixedFor("identity", BOOLEAN, FALSE)
  /\ i_head = "c1"
  /\ i_facts = {}
  /\ i_judged = FALSE
  /\ i_changed = FALSE
  /\ i_read = FALSE
  \* pair
  /\ q_commit = [s \in Sides |-> "c1"]
  /\ q_edit = [s \in Sides |-> "none"]
  /\ q_refs = [s \in Sides |-> "r1"]
  /\ q_verdict = "none"
  /\ q_read = FALSE
  \* scope
  /\ sc_built = [u \in ScUnits |-> TRUE]
  /\ sc_edited = [u \in ScUnits |-> FALSE]
  /\ sc_enabled = [u \in ScUnits |-> TRUE]
  /\ sc_target = "none"
  /\ sc_ran = {}
  /\ sc_reprojected = {}
  /\ sc_warned_cli = {}
  /\ sc_warned_agent = {}
  \* exclusion
  /\ x_declares \in FixedFor("exclusion", BOOLEAN, FALSE)
  /\ x_source \in FixedFor("exclusion", {"git_partial", "git_full", "plain_dir"}, "git_partial")
  /\ x_installed = FALSE
  /\ x_on_disk = FALSE
  /\ x_in_head = FALSE
  /\ x_blobs_local = FALSE
  /\ x_status = "clean"
  /\ x_committed = FALSE
  /\ x_kept = FALSE
  /\ x_planted = FALSE
  /\ x_said = "nothing"
  \* index
  /\ n_gitdir \in FixedFor("index", {"inside", "outside"}, "inside")
  /\ n_cloned = FALSE
  /\ n_index = "fresh"
  /\ n_warned = FALSE
  /\ n_checked = FALSE
  /\ n_rehashed = FALSE
  \* scripts: a row an older build recorded from the committed scripts, unstamped
  /\ t_disk = 1
  /\ t_head = 1
  /\ t_rec = 1
  /\ t_stamp = 0
  /\ t_fresh = FALSE
  /\ t_answer = "none"
  /\ t_read = FALSE

\* @invariant TypeOK
TypeOK ==
  /\ cc_group \in Groups
  /\ i_own \in BOOLEAN /\ i_sparse \in BOOLEAN
  /\ i_head \in Commits
  /\ i_facts \subseteq Facts
  /\ i_judged \in BOOLEAN /\ i_changed \in BOOLEAN /\ i_read \in BOOLEAN
  /\ q_commit \in [Sides -> Commits]
  /\ q_edit \in [Sides -> Edits]
  /\ q_refs \in [Sides -> RefSets]
  /\ q_verdict \in {"none", "unchanged", "compared"}
  /\ q_read \in BOOLEAN
  /\ sc_built \in [ScUnits -> BOOLEAN]
  /\ sc_edited \in [ScUnits -> BOOLEAN]
  /\ sc_enabled \in [ScUnits -> BOOLEAN]
  /\ sc_target \in {"none", "one", "all", "harness"}
  /\ sc_ran \subseteq ScUnits /\ sc_reprojected \subseteq ScUnits
  /\ sc_warned_cli \subseteq ScUnits /\ sc_warned_agent \subseteq ScUnits
  /\ x_declares \in BOOLEAN
  /\ x_source \in {"git_partial", "git_full", "plain_dir"}
  /\ x_installed \in BOOLEAN /\ x_on_disk \in BOOLEAN /\ x_in_head \in BOOLEAN
  /\ x_blobs_local \in BOOLEAN
  /\ x_status \in {"clean", "dirty"}
  /\ x_committed \in BOOLEAN /\ x_kept \in BOOLEAN /\ x_planted \in BOOLEAN
  /\ x_said \in {"nothing", "fetched_on_demand", "working_tree_only", "deleted"}
  /\ n_gitdir \in {"inside", "outside"}
  /\ n_cloned \in BOOLEAN
  /\ n_index \in {"fresh", "stat_stale"}
  /\ n_warned \in BOOLEAN /\ n_checked \in BOOLEAN /\ n_rehashed \in BOOLEAN
  /\ t_disk \in {1, 2} /\ t_head \in {1, 2} /\ t_rec \in {1, 2}
  /\ t_stamp \in {0, 1, 2}
  /\ t_fresh \in BOOLEAN
  /\ t_answer \in {"none", "current", "stale"}
  /\ t_read \in BOOLEAN

KeepAllBut_identity == UNCHANGED << cc_group, pair_vars, scope_vars, exclusion_vars, index_vars, script_vars >>
KeepAllBut_pair == UNCHANGED << cc_group, identity_vars, scope_vars, exclusion_vars, index_vars, script_vars >>
KeepAllBut_scope == UNCHANGED << cc_group, identity_vars, pair_vars, exclusion_vars, index_vars, script_vars >>
KeepAllBut_exclusion == UNCHANGED << cc_group, identity_vars, pair_vars, scope_vars, index_vars, script_vars >>
KeepAllBut_index == UNCHANGED << cc_group, identity_vars, pair_vars, scope_vars, exclusion_vars, script_vars >>
KeepAllBut_scripts == UNCHANGED << cc_group, identity_vars, pair_vars, scope_vars, exclusion_vars, index_vars >>

-----------------------------------------------------------------------------
\* IDENTITY (CC-1 #445; the sparse margin CC-5 #449)
\* Pins: GitOpsCleanCommitTest, cheap.stale-time, cheap.edit-detection.

\* Something changes the directory: an agent, a test run, a `git update-index`.
PutOnDisk(f) ==
  /\ cc_group = "identity"
  /\ f \notin i_facts
  /\ f = "planted_excluded" => i_sparse
  /\ i_facts' = i_facts \cup {f}
  /\ i_judged' = FALSE /\ i_changed' = FALSE /\ i_read' = FALSE
  /\ UNCHANGED << i_own, i_sparse, i_head >>
  /\ KeepAllBut_identity

\* An agent commits (in a repository) -- a new commit is a new identity, even
\* one whose tree is byte-identical to the last.
CommitInCheckout ==
  /\ cc_group = "identity"
  /\ i_own
  /\ i_head = "c1"
  /\ i_head' = "c2"
  /\ i_judged' = FALSE /\ i_changed' = FALSE /\ i_read' = FALSE
  /\ UNCHANGED << i_own, i_sparse, i_facts >>
  /\ KeepAllBut_identity

\* GitOps.statusIsClean with the caller's notContent: what status reports AND
\* counts.
StatusShowsContent == i_facts \cap {"tracked_edit", "untracked_file"} # {}

\* GitOps.hidesPaths / carriesLocalExcludes: the index or the local exclude
\* list can hide a path from status. A managed sparse install's own
\* skip-worktree entries do not count -- under a declared exclusion and absent
\* from disk -- which is the #449 margin; before it, any skip-worktree entry did.
StatusCouldBeBlind ==
  \/ "hidden_edit" \in i_facts
  \/ "planted_excluded" \in i_facts
  \/ (i_sparse /\ SparseIdentity = "NEVER_CLEAN")

\* GitOps.cleanCommit returned a commit.
CommitVouches == i_own /\ ~StatusShowsContent /\ ~StatusCouldBeBlind

\* The truth the recorded identity is compared with.
TrulyChanged == i_head # "c1" \/ i_facts \cap Content # {}

\* @command ArtifactIdentityFromCommit
\* @result marketplace-entry-v2 fingerprint: the commit, or the byte digest
\* @port MarketplaceInputs.fingerprintOf -> GitOps.cleanCommit, else entryDigests
ArtifactIdentityFromCommit ==
  /\ cc_group = "identity"
  /\ ~i_judged
  /\ i_judged' = TRUE
  /\ IF IdentitySource = "CLEAN_COMMIT" /\ CommitVouches
       THEN \* rev-parse, status and ls-files only: no file is opened
            /\ i_read' = FALSE
            /\ i_changed' = (i_head # "c1")
       ELSE \* the byte walk, which prunes ignored and generated paths itself
            /\ i_read' = TRUE
            /\ i_changed' = TrulyChanged
  /\ UNCHANGED << i_own, i_sparse, i_head, i_facts >>
  /\ KeepAllBut_identity

\* @invariant AnEditIsNeverHiddenBehindACommit
\* The whole risk of #445: anything cleanCommit wrongly calls clean is an edit
\* nobody detects.
AnEditIsNeverHiddenBehindACommit ==
  (i_judged /\ TrulyChanged) => i_changed

\* @invariant AnIgnoredOrGeneratedFileNeverMovesIdentity
AnIgnoredOrGeneratedFileNeverMovesIdentity ==
  (i_judged /\ ~TrulyChanged) => ~i_changed

\* @invariant ACleanCheckoutIsIdentifiedWithoutReadingItsFiles
\* #445's measured effect: 26,170 files read -> 0 on a clean checkout.
ACleanCheckoutIsIdentifiedWithoutReadingItsFiles ==
  (i_judged /\ i_own /\ i_facts \subseteq {"generated", "ignored"}) => ~i_read

\* @invariant WhatACommitCannotVouchForIsRead
\* The fallback is the byte walk, never a guess.
WhatACommitCannotVouchForIsRead ==
  (i_judged /\ (~i_own \/ "hidden_edit" \in i_facts \/ "planted_excluded" \in i_facts))
    => i_read

-----------------------------------------------------------------------------
\* PAIR (CC-3 #447)
\* Pins: HomeCloseOutCleanCommitTest, cheap.close-out.

MovePair(s) ==
  /\ cc_group = "pair"
  /\ \/ \E c \in Commits \ {q_commit[s]} :
          q_commit' = [q_commit EXCEPT ![s] = c] /\ UNCHANGED << q_edit, q_refs >>
     \/ \E e \in Edits \ {q_edit[s]} :
          q_edit' = [q_edit EXCEPT ![s] = e] /\ UNCHANGED << q_commit, q_refs >>
     \/ \E r \in RefSets \ {q_refs[s]} :
          q_refs' = [q_refs EXCEPT ![s] = r] /\ UNCHANGED << q_commit, q_edit >>
  /\ q_verdict' = "none"
  /\ q_read' = FALSE
  /\ KeepAllBut_pair

SameBytes == q_commit["src"] = q_commit["dst"] /\ q_edit["src"] = q_edit["dst"]
SameRefs == q_refs["src"] = q_refs["dst"]
BothClean == q_edit["src"] = "none" /\ q_edit["dst"] = "none"

\* @command CloseOutDecidesACleanPairFromIdentity
\* @result ReconcileResult.UNCHANGED, or the existing comparison
\* @port ChildHomeMaterializer.reconcile (cleanCommit on both sides + gitHistoryDigest)
CloseOutDecidesACleanPairFromIdentity ==
  /\ cc_group = "pair"
  /\ q_verdict = "none"
  /\ IF /\ PairIdentity = "CLEAN_COMMIT_FIRST"
        /\ BothClean
        /\ q_commit["src"] = q_commit["dst"]
        /\ SameRefs
       THEN /\ q_verdict' = "unchanged"
            /\ q_read' = FALSE
       ELSE \* a pair that differs in any way takes the existing comparison,
            \* which fingerprints both trees (GitHistoryInternal, External)
            /\ q_read' = TRUE
            /\ q_verdict' = IF SameBytes /\ SameRefs THEN "unchanged" ELSE "compared"
  /\ UNCHANGED << q_commit, q_edit, q_refs >>
  /\ KeepAllBut_pair

\* @invariant APairCalledUnchangedHoldsTheSameBytesAndRefs
APairCalledUnchangedHoldsTheSameBytesAndRefs ==
  q_verdict = "unchanged" => SameBytes /\ SameRefs

\* @invariant ACleanPairAtOneCommitIsDecidedWithoutReadingEitherTree
\* #447's measured effect: 46 s and 1.5 GB -> under 5 s and 300 MB.
ACleanPairAtOneCommitIsDecidedWithoutReadingEitherTree ==
  (q_verdict # "none" /\ BothClean /\ q_commit["src"] = q_commit["dst"] /\ SameRefs)
    => ~q_read

-----------------------------------------------------------------------------
\* SCOPE (CC-2 #446, CC-4 #448)
\* Pins: cheap.foreign-installers, cheap.foreign-projection, the #402 and #442
\* unit tests of SyncUseCase.

ResetSyncResult ==
  /\ sc_target' = "none"
  /\ sc_ran' = {} /\ sc_reprojected' = {}
  /\ sc_warned_cli' = {} /\ sc_warned_agent' = {}

\* The home changes under a unit without a sync: a `home clone` skipped cache/
\* so its tool is unbuilt, its install script was edited, or its plugin is not
\* (or no longer) installed in the agent.
DisturbUnit(u) ==
  /\ cc_group = "scope"
  /\ \/ sc_built[u] /\ sc_built' = [sc_built EXCEPT ![u] = FALSE]
        /\ UNCHANGED << sc_edited, sc_enabled >>
     \/ ~sc_edited[u] /\ sc_edited' = [sc_edited EXCEPT ![u] = TRUE]
        /\ UNCHANGED << sc_built, sc_enabled >>
     \/ sc_enabled[u] /\ sc_enabled' = [sc_enabled EXCEPT ![u] = FALSE]
        /\ UNCHANGED << sc_built, sc_edited >>
  /\ ResetSyncResult
  /\ KeepAllBut_scope

\* SyncUseCase.syncScope: one scope for both passes. A no-argument sync names
\* every unit; a harness reconcile names a template, not units, so it cannot be
\* scoped from its name and stays whole-home.
CliUnits(target) ==
  IF target = "one" /\ CliScope = "NAMED_UNITS" THEN {"named"} ELSE ScUnits
ProjectedUnits(target) ==
  IF target = "one" /\ ProjectionScope = "NAMED_UNITS" THEN {"named"} ELSE ScUnits

\* @command SyncNamedUnitOnly
\* @port SkillEffect.InstallCli(scope.reconciled, ..., scope.left) +
\*       CliReconcileScope.shimsToKeep / reportUnbuilt
\* The CLI half of one sync. An installer runs for an in-scope unit whose tool
\* is unusable or whose script moved. For a unit left alone nothing is
\* installed and NOTHING IS RECORDED: its shim stays, and an unbuilt tool is
\* named in a warning.
SyncNamedUnitOnly(target) ==
  LET scope == CliUnits(target)
      runs == {u \in scope : ~sc_built[u] \/ sc_edited[u]}
  IN
  /\ sc_ran' = runs
  /\ sc_built' = [u \in ScUnits |-> IF u \in scope THEN TRUE ELSE sc_built[u]]
  /\ sc_edited' = [u \in ScUnits |-> IF u \in scope THEN FALSE ELSE sc_edited[u]]
  /\ sc_warned_cli' = {u \in ScUnits \ scope : ~sc_built[u]}

\* @command ProjectNamedUnitOnly
\* @port SkillEffect.RefreshHarnessPlugins.reinstallScoped +
\*       HarnessPluginCli.reportNotEnabled
\* The agent half. The marketplace file is regenerated from the whole store
\* either way; what is scoped is which plugins are uninstalled and reinstalled
\* through the agent's own CLI. A plugin left alone that the agent does not
\* have is named, not installed.
ProjectNamedUnitOnly(target) ==
  LET scope == ProjectedUnits(target) IN
  /\ sc_reprojected' = scope
  /\ sc_enabled' = [u \in ScUnits |-> IF u \in scope THEN TRUE ELSE sc_enabled[u]]
  /\ sc_warned_agent' = {u \in ScUnits \ scope : ~sc_enabled[u]}

\* `skill-manager sync <unit>` ("one"), `skill-manager sync` ("all"), or a
\* harness reconcile ("harness"): both halves, from one scope.
Sync(target) ==
  /\ cc_group = "scope"
  /\ sc_target = "none"
  /\ sc_target' = target
  /\ SyncNamedUnitOnly(target)
  /\ ProjectNamedUnitOnly(target)
  /\ KeepAllBut_scope

\* @invariant ASyncOfOneUnitRunsNoOtherUnitsInstaller
\* #402: one unit's sync ran every other unit's installer in a cloned home
\* (about 85 s on a real one).
ASyncOfOneUnitRunsNoOtherUnitsInstaller ==
  sc_target = "one" => sc_ran \subseteq {"named"}

\* @invariant ASyncOfOneUnitReprojectsNoOtherPlugin
\* #442: every plugin was reinstalled through the agents' CLIs (15-33 s).
ASyncOfOneUnitReprojectsNoOtherPlugin ==
  sc_target = "one" => sc_reprojected \subseteq {"named"}

\* @invariant TheNamedUnitIsAlwaysReconciled
\* The control: scoping never skips the unit the sync is about.
TheNamedUnitIsAlwaysReconciled ==
  sc_target # "none"
    => sc_built["named"] /\ ~sc_edited["named"] /\ sc_enabled["named"]

\* @invariant AWholeHomeSyncLeavesNoUnitBehind
AWholeHomeSyncLeavesNoUnitBehind ==
  sc_target \in {"all", "harness"}
    => \A u \in ScUnits : sc_built[u] /\ ~sc_edited[u] /\ sc_enabled[u]

\* @invariant WhatASyncLeftUnusableItNamed
\* Skipping another unit's tool is fine; saying nothing about it is not. And a
\* warning is never about something that works.
WhatASyncLeftUnusableItNamed ==
  sc_target # "none"
    => /\ sc_warned_cli = {u \in ScUnits : ~sc_built[u]}
       /\ sc_warned_agent = {u \in ScUnits : ~sc_enabled[u]}

-----------------------------------------------------------------------------
\* EXCLUSION (CC-5 #449, issue #261)
\* Pins: cheap.install-exclusion, SparseInstallTest.

IsGit == x_source # "plain_dir"

\* @command InstallExcludesPath
\* @port Fetcher (the manifest look-ahead) -> GitOps.clone --filter=blob:none
\*       --no-checkout + SparseInstall.apply; SparseInstall.applyDeclared for a
\*       tree copied whole
InstallExcludesPath ==
  /\ cc_group = "exclusion"
  /\ ~x_installed
  /\ x_installed' = TRUE
  /\ x_status' = "clean"
  /\ IF ~x_declares \/ InstallExclusion = "IGNORED"
       THEN \* the same plain clone or copy as before
            /\ x_on_disk' = TRUE
            /\ x_in_head' = IsGit
            /\ x_blobs_local' = IsGit
            /\ x_said' = "nothing"
       ELSE /\ x_on_disk' = FALSE
            /\ CASE x_source = "git_partial" ->
                      \* a blobless clone and a non-cone sparse checkout
                      /\ x_in_head' = TRUE
                      /\ x_blobs_local' = FALSE
                      /\ x_said' = "fetched_on_demand"
                 [] x_source = "git_full" ->
                      \* the source ignored --filter, or was copied whole: the
                      \* path is sparse, and its blobs stay in .git
                      /\ x_in_head' = TRUE
                      /\ x_blobs_local' = TRUE
                      /\ x_said' = "working_tree_only"
                 [] x_source = "plain_dir" ->
                      \* no repository, so no history to keep: plain deletion
                      /\ x_in_head' = FALSE
                      /\ x_blobs_local' = FALSE
                      /\ x_said' = "deleted"
  /\ UNCHANGED << x_declares, x_source, x_committed, x_kept, x_planted >>
  /\ KeepAllBut_exclusion

\* An agent commits in the installed checkout. A skip-worktree entry stays in
\* the index, so it is in every tree git writes.
CommitInExcludedCheckout ==
  /\ cc_group = "exclusion"
  /\ x_installed /\ IsGit /\ ~x_committed
  /\ x_committed' = TRUE
  /\ x_kept' = x_in_head
  /\ UNCHANGED << x_declares, x_source, x_installed, x_on_disk, x_in_head,
                  x_blobs_local, x_status, x_planted, x_said >>
  /\ KeepAllBut_exclusion

\* Something writes a file at the excluded path after the install.
PlantAtExcludedPath ==
  /\ cc_group = "exclusion"
  /\ x_installed /\ ~x_on_disk
  /\ x_on_disk' = TRUE
  /\ x_planted' = TRUE
  /\ UNCHANGED << x_declares, x_source, x_installed, x_in_head, x_blobs_local,
                  x_status, x_committed, x_kept, x_said >>
  /\ KeepAllBut_exclusion

\* @invariant AnExcludedPathIsAbsentAfterInstall
\* GOAL-excluded-paths-keep-git (a): 0 files at the excluded path.
AnExcludedPathIsAbsentAfterInstall ==
  (x_installed /\ x_declares /\ ~x_planted) => ~x_on_disk

\* @invariant AnExclusionNeverRewritesHistory
\* (b), (c): the path stays in HEAD, status is clean, and a commit made in the
\* checkout keeps the tree.
AnExclusionNeverRewritesHistory ==
  (x_installed /\ IsGit)
    => /\ x_in_head
       /\ x_status = "clean"
       /\ (x_committed => x_kept)

\* @invariant AnUndeclaredUnitIsInstalledWhole
AnUndeclaredUnitIsInstalledWhole ==
  (x_installed /\ ~x_declares) => (x_on_disk /\ x_said = "nothing")

\* @invariant AnInstallSaysWhereTheExcludedBlobsAre
\* SparseInstall.report: "fetched on demand" is said only when the blobs are
\* really absent; a source that served them whole is reported as such.
AnInstallSaysWhereTheExcludedBlobsAre ==
  /\ x_said = "fetched_on_demand" => ~x_blobs_local
  /\ (x_installed /\ x_declares /\ ~x_on_disk /\ x_blobs_local)
       => x_said = "working_tree_only"

-----------------------------------------------------------------------------
\* INDEX (CC-7 #451, DEF-CC3-001)
\* Pins: cheap.close-out, HomeClonerIndexRefreshTest.

\* @command CloneRefreshesGitIndex
\* @port HomeCloner (the unit loop) -> GitOps.refreshIndex
\* A copy keeps every mtime and gets a new inode and ctime, so every index
\* entry mismatches. The clone runs `git update-index -q --refresh` in the COPY
\* only, and refuses when the git directory is outside the checkout: that would
\* write another checkout's index. A refusal is one log line and a slower clone.
CloneRefreshesGitIndex ==
  /\ cc_group = "index"
  /\ ~n_cloned
  /\ n_cloned' = TRUE
  /\ IF CloneIndex = "REFRESHED" /\ n_gitdir = "inside"
       THEN n_index' = "fresh" /\ n_warned' = FALSE
       ELSE /\ n_index' = "stat_stale"
            /\ n_warned' = (CloneIndex = "REFRESHED")
  /\ UNCHANGED << n_gitdir, n_checked, n_rehashed >>
  /\ KeepAllBut_index

\* A gate asks `git --no-optional-locks status` of the copy (close-out,
\* artifacts stale). It never writes the index back, so a stale index is
\* re-hashed by every check, not only the first.
GateChecksTheCopy ==
  /\ cc_group = "index"
  /\ n_cloned /\ ~n_checked
  /\ n_checked' = TRUE
  /\ n_rehashed' = (n_index = "stat_stale")
  /\ UNCHANGED << n_gitdir, n_cloned, n_index, n_warned >>
  /\ KeepAllBut_index

\* @invariant AClonedCheckoutIsNotRehashedByACheck
\* DEF-CC3-001: about 5.8 s per side on tla-spec-dev, on every close-out.
AClonedCheckoutIsNotRehashedByACheck ==
  (n_checked /\ n_gitdir = "inside") => ~n_rehashed

\* @invariant AnIndexTheCloneCouldNotRefreshIsLeftAndNamed
\* Never another checkout's index: the copy's is left as copied, and since the
\* refresh exists the clone says so.
AnIndexTheCloneCouldNotRefreshIsLeftAndNamed ==
  (n_cloned /\ n_gitdir = "outside")
    => /\ n_index = "stat_stale"
       /\ (CloneIndex = "REFRESHED" => n_warned)

-----------------------------------------------------------------------------
\* SCRIPTS (CC-7 #451, DEF-CC1-001)
\* Pins: cheap.stale-time, control_edited_script_reruns, ArtifactFreshnessTest.
\* A version number stands for content: bytes at version v hash to digest v and
\* a clean skill-scripts/ subtree at version v has tree id v.

ScriptsClean == t_disk = t_head
Other(v) == IF v = 1 THEN 2 ELSE 1

ResetAnswer == t_answer' = "none" /\ t_read' = FALSE

\* An agent edits an install script without committing.
EditScript ==
  /\ cc_group = "scripts"
  /\ t_disk' = Other(t_disk)
  /\ t_fresh' = FALSE
  /\ ResetAnswer
  /\ UNCHANGED << t_head, t_rec, t_stamp >>
  /\ KeepAllBut_scripts

\* ... or commits what is on disk.
CommitScripts ==
  /\ cc_group = "scripts"
  /\ t_head # t_disk
  /\ t_head' = t_disk
  /\ t_fresh' = FALSE
  /\ ResetAnswer
  /\ UNCHANGED << t_disk, t_rec, t_stamp >>
  /\ KeepAllBut_scripts

\* A sync runs the installer and records the row (CliInstallRecorder.record):
\* the byte digest, and a stamp written from the same state the digest just
\* described, cleared when git cannot name it.
SyncRecordsTheRow ==
  /\ cc_group = "scripts"
  /\ t_rec' = t_disk
  /\ t_stamp' = IF ScriptFreshness = "GIT_CONFIRMS" /\ ScriptsClean THEN t_head ELSE 0
  /\ t_fresh' = TRUE
  /\ ResetAnswer
  /\ UNCHANGED << t_disk, t_head >>
  /\ KeepAllBut_scripts

\* `home clone` stamps a copy's rows (CliInstallRecorder.stampGitInputs), but
\* only after verifying the bytes still hash to the recorded digest. A row whose
\* bytes moved stays unstamped and reads stale.
CloneStampsTheRow ==
  /\ cc_group = "scripts"
  /\ t_stamp' = IF ScriptFreshness = "GIT_CONFIRMS" /\ t_stamp = 0
                   /\ t_rec = t_disk /\ ScriptsClean
                  THEN t_head ELSE t_stamp
  /\ t_fresh' = TRUE
  /\ ResetAnswer
  /\ UNCHANGED << t_disk, t_head, t_rec >>
  /\ KeepAllBut_scripts

\* @command ArtifactsStaleJudgesAnInstallScript
\* @result CURRENT | STALE
\* @port ArtifactFreshness.byInstallFingerprint -> GitOps.cleanTree, else bytes
\* Git can only CONFIRM: any answer but "the stamp is the clean subtree HEAD
\* holds" falls through to the byte comparison.
ArtifactsStaleJudgesAnInstallScript ==
  /\ cc_group = "scripts"
  /\ t_answer = "none"
  /\ IF ScriptFreshness = "GIT_CONFIRMS" /\ t_stamp # 0 /\ ScriptsClean /\ t_stamp = t_head
       THEN t_answer' = "current" /\ t_read' = FALSE
       ELSE /\ t_read' = TRUE
            /\ t_answer' = IF t_rec = t_disk THEN "current" ELSE "stale"
  /\ UNCHANGED << t_disk, t_head, t_rec, t_stamp, t_fresh >>
  /\ KeepAllBut_scripts

\* @invariant AStampNeverCallsMovedScriptsCurrent
\* control_edited_script_reruns: an edited script is stale whatever the stamp says.
AStampNeverCallsMovedScriptsCurrent ==
  /\ t_answer = "current" => t_rec = t_disk
  /\ t_answer = "stale" => t_rec # t_disk

\* @invariant AStampNamesTheStateItsDigestDescribed
AStampNamesTheStateItsDigestDescribed ==
  t_stamp # 0 => t_stamp = t_rec

\* @invariant CommittedUnchangedScriptsAreJudgedWithoutReadingThem
\* DEF-CC1-001: 3 install scripts read on every `artifacts stale` -> 0, once
\* this build has synced or cloned the home. A home it has done neither to
\* keeps reading (DEF-CC7-001: correct, just not zero).
CommittedUnchangedScriptsAreJudgedWithoutReadingThem ==
  (t_answer # "none" /\ t_fresh /\ ScriptsClean /\ t_rec = t_disk) => ~t_read

-----------------------------------------------------------------------------

Next ==
  \/ \E f \in Facts : PutOnDisk(f)
  \/ CommitInCheckout
  \/ ArtifactIdentityFromCommit
  \/ \E s \in Sides : MovePair(s)
  \/ CloseOutDecidesACleanPairFromIdentity
  \/ \E u \in ScUnits : DisturbUnit(u)
  \/ \E target \in {"one", "all", "harness"} : Sync(target)
  \/ InstallExcludesPath
  \/ CommitInExcludedCheckout
  \/ PlantAtExcludedPath
  \/ CloneRefreshesGitIndex
  \/ GateChecksTheCopy
  \/ EditScript
  \/ CommitScripts
  \/ SyncRecordsTheRow
  \/ CloneStampsTheRow
  \/ ArtifactsStaleJudgesAnInstallScript

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* REACH PROBES. Healthy constants, `tlc2 -continue`: each MUST be violated,
\* which shows the invariants above were checked over the states that matter
\* and did not pass because the model never got there. One per group (two for
\* identity), and the groups are disjoint, so no probe masks another.

\* @invariant ProbeIdentityFallback -- a hidden edit, judged, and detected.
ProbeIdentityFallback ==
  ~(cc_group = "identity" /\ i_judged /\ "hidden_edit" \in i_facts
      /\ ~StatusShowsContent /\ i_changed)

\* @invariant ProbeIdentitySparse -- a clean sparse install answered by commit.
ProbeIdentitySparse ==
  ~(cc_group = "identity" /\ i_judged /\ i_sparse /\ i_facts = {} /\ ~i_read)

\* @invariant ProbePair -- a clean pair at one commit whose refs differ: compared.
ProbePair ==
  ~(cc_group = "pair" /\ q_verdict = "compared" /\ BothClean
      /\ q_commit["src"] = q_commit["dst"])

\* @invariant ProbeScope -- a scoped sync that left another unit's tool unbuilt.
ProbeScope ==
  ~(cc_group = "scope" /\ sc_target = "one" /\ "other" \in sc_warned_cli
      /\ "named" \in sc_ran)

\* @invariant ProbeExclusion -- a sparse install an agent then committed in.
ProbeExclusion ==
  ~(cc_group = "exclusion" /\ x_committed /\ x_declares /\ ~x_on_disk /\ x_kept)

\* @invariant ProbeIndex -- a copy the clone could not refresh, then checked.
ProbeIndex ==
  ~(cc_group = "index" /\ n_checked /\ n_gitdir = "outside" /\ n_rehashed)

\* @invariant ProbeScripts -- a stamped row, an edited script, answered stale.
ProbeScripts ==
  ~(cc_group = "scripts" /\ t_stamp # 0 /\ t_answer = "stale")

=============================================================================
