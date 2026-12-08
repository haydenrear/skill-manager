-------------------------- MODULE MonoRepoSyncInternal --------------------------
\* monorepo-cache epic, DESIRED slice: where ONE mono-repo's checkout lives in a
\* chain of homes (root > project > worktree), and how edits travel between
\* those homes and out to the remote. Tickets MRC-10 (definitions.worktrees)
\* and MRC-12 (definitions.sync: publish, home sync, close-out, removal).
\*
\* WHY A SIBLING OF GitHistoryInternal AND NOT A DIMENSION INSIDE IT.
\* GitHistoryInternal judges two COPIES of one unit's .git (Src, Dst) by
\* ancestry and publication. A mono-repo has no second copy: every home holds a
\* git worktree of one clone, so "sync between homes" is a merge inside one
\* object store and the destroyable thing is the clone itself. That is a
\* different state space (who holds what kind of checkout), not another policy
\* constant on the copy model. The vocabulary is kept: a commit is PUBLISHED
\* when the remote has it, and unpublished work is never destroyed.
\*
\* SIBLING. MonoRepoInternal holds the RECORD half of SyncMonoRepo (members
\* reconciled together, none apart from the repository). Here SyncMonoRepo is
\* only the one move of the checkout.
\*
\* THE ABSTRACTION. Homes Root > Proj > Wt. What a home holds for the repo:
\*   "NONE"     -- nothing (not installed, or repos-class mode none)
\*   "PRIMARY"  -- case 2: the one primary clone, <root>/repos/<name>
\*   "WORKTREE" -- case 2, mode shared: a git worktree of the primary clone
\*   "LINK"     -- case 2, mode link: no checkout; reads the parent's, read-only.
\*                 A RECORD on the repository (`checkout: "link"`), never a
\*                 symbolic link and never a repos/ directory
\*   "CLONE"    -- case 2, mode private: a full clone with its own object store
\*   "PROJECT"  -- case 1: the project checkout (Proj) or a ticket worktree of
\*                 it (Wt) IS the checkout; no home holds a copy
\* Commits are "up" (the one commit the remote's trunk can add) and one commit
\* per child home, named for the home whose branch it is made on. hist[h] is
\* what the home's HEAD reaches beyond the installed commit; a merge is a union.
\*   objects      -- what the shared object store holds (the primary clone's in
\*                   case 2, the project repository's in case 1)
\*   remote       -- the child-home commits pushed to the remote
\*   dirty[h]     -- the parts (built source, members) edited and uncommitted
\*   branch[h]    -- the home is on a branch named for it (FALSE: detached)
\*   lastPublish  -- the parts the last publish covered and the commits it made
\*   lost         -- ghost: commits a removal destroyed. `stranded`: on a
\*                   branch close-out removed while the parent lacked them;
\*                   `unpublished`: deleted with the clone, never pushed
\*   refused      -- the last refusal, or "NONE"
\*   rootWrittenFromBelow -- ghost: an install run in a child home put the
\*                   primary clone into the root home
\*   movedByBareSync -- ghost: a bare `sync` moved the project's own checkout
\*
\* THE POLICY CONSTANTS:
\*   Layout         -- "INSTALLED" (case 2) | "PROJECT_IS_REPO" (case 1). Both
\*                     are healthy; each has its own passing configuration.
\*   PublishShape   -- "PER_PART" (one commit per edited unit, the per-unit
\*                     publish of today) | "ONE_COMMIT" (MRC-12).
\*   CloseOutGuard  -- "CLEAN_ONLY" (refuses held-back edits but not commits the
\*                     parent lacks) | "MERGED_AND_CLEAN" (MRC-12).
\*   PrimaryRemoval -- "UNGUARDED" | "NO_DEPENDENT_HOME" (MRC-12: not while a
\*                     git worktree of it exists, a home links to it, or it
\*                     holds commits no remote has).
\*   ChildInstall   -- "INSTALL_INTO_ROOT" (the plan: an install run below
\*                     puts the primary clone in the root) |
\*                     "REFUSE_WITHOUT_ANCESTOR" (MRC-10: a child home never
\*                     writes the root home).
\*   BareSync       -- "MOVES_EVERY_CHECKOUT" | "RESTATES_PROJECT_CHECKOUT"
\*                     (MRC-12: the project's own working tree is the
\*                     author's; bare `sync` re-reads it and does not move it).
\*
\* BOUND. A child home is given the repository only below a home that holds
\* it; a worktree home whose project home holds nothing while the root does
\* is not modelled.
\*
\* NO CASE ADAPTERS. Test graphs and CI steps are not state here.
\*
\* HOW TO RUN (from this directory):
\*   run_tlc.sh MonoRepoSyncInternal.tla MonoRepoSyncInternal.cfg              -> No error
\*   run_tlc.sh MonoRepoSyncInternal.tla MonoRepoSyncInternal_projectisrepo.cfg -> No error
\*   run_tlc.sh MonoRepoSyncInternal.tla MonoRepoSyncInternal_regression_*.cfg -> MUST FAIL

EXTENDS Naturals, FiniteSets

CONSTANTS
  Parts,           \* what an edit can touch: the built source and each member
  Layout,
  PublishShape,
  CloseOutGuard,
  PrimaryRemoval,
  ChildInstall,
  BareSync

ASSUME Layout \in {"INSTALLED", "PROJECT_IS_REPO"}
ASSUME PublishShape \in {"PER_PART", "ONE_COMMIT"}
ASSUME CloseOutGuard \in {"CLEAN_ONLY", "MERGED_AND_CLEAN"}
ASSUME PrimaryRemoval \in {"UNGUARDED", "NO_DEPENDENT_HOME"}
ASSUME ChildInstall \in {"INSTALL_INTO_ROOT", "REFUSE_WITHOUT_ANCESTOR"}
ASSUME BareSync \in {"MOVES_EVERY_CHECKOUT", "RESTATES_PROJECT_CHECKOUT"}

Homes == {"Root", "Proj", "Wt"}
Children == {"Proj", "Wt"}
Parent(h) == IF h = "Wt" THEN "Proj" ELSE "Root"
Child(h) == IF h = "Root" THEN "Proj" ELSE "Wt"
Commits == {"up"} \cup Children
Kinds == {"NONE", "PRIMARY", "WORKTREE", "LINK", "CLONE", "PROJECT"}

VARIABLES holds, hist, branch, dirty, objects, remote, lastPublish, lost, refused,
          rootWrittenFromBelow, movedByBareSync

ghosts == << rootWrittenFromBelow, movedByBareSync >>

vars == << holds, hist, branch, dirty, objects, remote, lastPublish, lost, refused,
           rootWrittenFromBelow, movedByBareSync >>

TypeOK ==
  /\ holds \in [Homes -> Kinds]
  /\ hist \in [Homes -> SUBSET Commits]
  /\ branch \in [Homes -> BOOLEAN]
  /\ dirty \in [Homes -> SUBSET Parts]
  /\ objects \subseteq Commits
  /\ remote \subseteq Children
  /\ lastPublish \in [edited: SUBSET Parts, commits: SUBSET (SUBSET Parts)]
  /\ lost \in [stranded: SUBSET Commits, unpublished: SUBSET Commits]
  /\ refused \in {"NONE", "INSTALL", "SYNC", "CLOSE_OUT", "RELEASE", "REMOVE_PRIMARY"}
  /\ rootWrittenFromBelow \in BOOLEAN
  /\ movedByBareSync \in BOOLEAN

\* Both cases start with no record. In case 1 the project checkout is there
\* (the project IS the mono-repo) and no home knows of it until `project
\* resolve` records it; skill-manager installs nothing. Case 2 starts empty.
Init ==
  /\ holds = [h \in Homes |-> "NONE"]
  /\ hist = [h \in Homes |-> {}]
  /\ branch = [h \in Homes |-> FALSE]
  /\ dirty = [h \in Homes |-> {}]
  /\ objects = {}
  /\ remote = {}
  /\ lastPublish = [edited |-> {}, commits |-> {}]
  /\ lost = [stranded |-> {}, unpublished |-> {}]
  /\ refused = "NONE"
  /\ rootWrittenFromBelow = FALSE
  /\ movedByBareSync = FALSE

-----------------------------------------------------------------------------
\* DERIVED VIEWS

HasCheckout(h) == holds[h] \in {"PRIMARY", "WORKTREE", "CLONE", "PROJECT"}

\* The home is a checkout of the shared object store.
SharesStore(h) == holds[h] \in {"PRIMARY", "WORKTREE", "PROJECT"}

Editable(h) == holds[h] \in {"WORKTREE", "CLONE", "PROJECT"}

\* The home whose checkout h reads: itself, or through links the nearest
\* ancestor that is not a link. Root is never a link.
Source(h) ==
  IF holds[h] # "LINK" THEN h
  ELSE IF holds[Parent(h)] # "LINK" THEN Parent(h)
  ELSE "Root"

\* The checkout a child home's branch merges into.
MergeTarget(h) == Source(Parent(h))

Published(c) == c = "up" \/ c \in remote

\* Commits on this home's branch that its parent's checkout lacks.
AheadOfParent(h) == hist[h] \ hist[MergeTarget(h)]

StoreAfter(h, cs) == IF SharesStore(h) THEN objects \cup cs ELSE objects

-----------------------------------------------------------------------------
\* ACTIONS

\* @command InstallMonoRepo                    (MRC-10, case 2; also
\*                                              `project resolve` of a declared
\*                                              `repos` entry in a root home)
\* @port LiveInterpreter(install) -> <root>/repos/<name>
InstallMonoRepo ==
  /\ Layout = "INSTALLED"
  /\ holds["Root"] = "NONE"
  /\ holds' = [holds EXCEPT !["Root"] = "PRIMARY"]
  /\ refused' = "NONE"
  /\ UNCHANGED << hist, branch, dirty, objects, remote, lastPublish, lost, ghosts >>

\* @command RecordProjectAsMonoRepo            (MRC-12: `project resolve`, case 1)
\* @port ProjectResolver -> MonoRepos.restate(place = project)
\* The project checkout holds skill-manager-repo.toml and the home being
\* resolved is that checkout's own .skill-manager: it is recorded as the
\* project-is-the-mono-repo layout. No copy is made and nothing is declared.
RecordProjectAsMonoRepo ==
  /\ Layout = "PROJECT_IS_REPO"
  /\ holds["Proj"] = "NONE"
  /\ holds' = [holds EXCEPT !["Proj"] = "PROJECT"]
  /\ refused' = "NONE"
  /\ UNCHANGED << hist, branch, dirty, objects, remote, lastPublish, lost, ghosts >>

\* @command ProvisionHomeCheckout              (MRC-10: project resolve, home
\*                                              clone, skt ticket new)
\* @port ChildHomeMaterializer + HomeCloner(repos class)
\* A child home is made by applying the repos-class mode to its parent. In
\* case 2: shared -> a git worktree of the primary clone, DETACHED at the
\* commit its parent is at; link -> nothing of its own; private -> a full
\* clone; none -> nothing (no step). In case 1 the worktree home's checkout is
\* the ticket worktree skt made, and the home holds no copy. Below a PRIVATE
\* clone a home may link or clone but not take a git worktree of the primary:
\* its parent's commits are not in the primary's object store.
ProvisionHomeCheckout(h, kind) ==
  /\ h \in Children
  /\ holds[h] = "NONE"
  /\ holds[Parent(h)] # "NONE"
  /\ IF Layout = "PROJECT_IS_REPO"
       THEN h = "Wt" /\ kind = "PROJECT"
       ELSE /\ kind \in {"WORKTREE", "LINK", "CLONE"}
            /\ kind = "WORKTREE" => SharesStore(MergeTarget(h))
  /\ holds' = [holds EXCEPT ![h] = kind]
  /\ hist' = [hist EXCEPT ![h] = IF kind = "LINK" THEN {} ELSE hist[MergeTarget(h)]]
  /\ refused' = "NONE"
  /\ UNCHANGED << branch, dirty, objects, remote, lastPublish, lost, ghosts >>

\* @command InstallMonoRepoInChildHome         (MRC-10: `install` run in a child
\*                                              home; MRC-12: `project resolve`
\*                                              of a `repos` entry declared in
\*                                              skill-project.toml)
\* @port LiveInterpreter(install) + ProjectResolver
\* Below a home that holds the repository this IS ProvisionHomeCheckout. Where
\* no home above holds it, the install is REFUSED, naming the root home and
\* the command: the primary clone belongs in the root, and a child home never
\* writes the root home. INSTALL_INTO_ROOT installs it there from below.
InstallMonoRepoInChildHome(h) ==
  /\ Layout = "INSTALLED"
  /\ h \in Children
  /\ holds[h] = "NONE"
  /\ holds[Parent(h)] = "NONE"
  /\ holds["Root"] = "NONE"
  /\ IF ChildInstall = "REFUSE_WITHOUT_ANCESTOR"
       THEN /\ refused' = "INSTALL"
            /\ UNCHANGED << holds, rootWrittenFromBelow >>
       ELSE /\ holds' = [holds EXCEPT !["Root"] = "PRIMARY"]
            /\ rootWrittenFromBelow' = TRUE
            /\ refused' = "NONE"
  /\ UNCHANGED << hist, branch, dirty, objects, remote, lastPublish, lost,
                  movedByBareSync >>

\* An agent edits the built source and/or members in a home's checkout. The
\* first edit puts a detached worktree on a branch named for the home. A link
\* is read-only; the primary clone is not edited in place in this model.
EditInHome(h) ==
  /\ h \in Children
  /\ Editable(h)
  /\ h \notin hist[h]
  /\ dirty[h] = {}
  /\ \E d \in (SUBSET Parts) \ {{}}: dirty' = [dirty EXCEPT ![h] = d]
  /\ branch' = [branch EXCEPT ![h] = TRUE]
  /\ refused' = "NONE"
  /\ UNCHANGED << holds, hist, objects, remote, lastPublish, lost, ghosts >>

\* A plain local commit on the home's branch: unpushed.
CommitInHome(h) ==
  /\ dirty[h] # {}
  /\ hist' = [hist EXCEPT ![h] = @ \cup {h}]
  /\ objects' = StoreAfter(h, {h})
  /\ dirty' = [dirty EXCEPT ![h] = {}]
  /\ refused' = "NONE"
  /\ UNCHANGED << holds, branch, remote, lastPublish, lost, ghosts >>

\* @command PublishMonoRepo                    (MRC-12: `repo publish`, or
\*                                              `unit publish` on a member)
\* @port UnitPublisher (staged by path)
\* One branch, ONE commit covering the built source and every edited member,
\* pushed. "PER_PART" is the per-unit publish: a commit for each.
PublishMonoRepo(h) ==
  /\ dirty[h] # {}
  /\ hist' = [hist EXCEPT ![h] = @ \cup {h}]
  /\ objects' = StoreAfter(h, {h})
  /\ remote' = remote \cup {h}
  /\ lastPublish' =
       [edited |-> dirty[h],
        commits |-> IF PublishShape = "ONE_COMMIT"
                      THEN {dirty[h]}
                      ELSE {{p}: p \in dirty[h]}]
  /\ dirty' = [dirty EXCEPT ![h] = {}]
  /\ refused' = "NONE"
  /\ UNCHANGED << holds, branch, lost, ghosts >>

\* A push of commits already made (a merged branch pushed from any home).
PushBranch(h) ==
  /\ HasCheckout(h)
  /\ (hist[h] \cap Children) \ remote # {}
  /\ remote' = remote \cup (hist[h] \cap Children)
  /\ refused' = "NONE"
  /\ UNCHANGED << holds, hist, branch, dirty, objects, lastPublish, lost, ghosts >>

\* @command SyncMonoRepo                       (MRC-12, the checkout half:
\*                                              `sync <repo>`, and bare `sync`)
\* @port SyncGitHandler + UnitTrunkPull
\* One move of the checkout: fetch, then merge the remote's trunk. Refused
\* over held-back edits, as a single-repo unit's sync is. A merge never drops
\* a commit, so there is nothing here for a reset guard to protect.
\*
\* A BARE `sync` moves each mono-repo once -- except a repository that is the
\* project's own checkout. That working tree is the author's: bare `sync`
\* re-reads its member list (MonoRepoInternal's restate) and does not move it;
\* `sync <repo>` moves it when asked by name. A home that holds a LINK has no
\* checkout to move.
SyncMonoRepo(h, byName) ==
  /\ HasCheckout(h)
  /\ "up" \notin hist[h]
  /\ IF holds[h] = "PROJECT" /\ ~byName /\ BareSync = "RESTATES_PROJECT_CHECKOUT"
       THEN /\ refused' = "NONE"
            /\ UNCHANGED << holds, hist, branch, dirty, objects, remote, lastPublish, lost, ghosts >>
     ELSE IF dirty[h] # {}
       THEN /\ refused' = "SYNC"
            /\ UNCHANGED << holds, hist, branch, dirty, objects, remote, lastPublish, lost, ghosts >>
       ELSE /\ hist' = [hist EXCEPT ![h] = @ \cup {"up"}]
            /\ objects' = StoreAfter(h, {"up"})
            /\ refused' = "NONE"
            /\ movedByBareSync' = (movedByBareSync \/ (holds[h] = "PROJECT" /\ ~byName))
            /\ UNCHANGED << holds, branch, dirty, remote, lastPublish, lost, rootWrittenFromBelow >>

\* @command SyncHomeToParent                   (MRC-12: `home sync`)
\* @port HomeCommand(sync)
\* Nothing is copied between homes: the child's branch is merged into the
\* checkout its parent reads -- the nearest ancestor that HOLDS a checkout,
\* whatever kind: a worktree, a clone, the primary, or (case 1) the project's
\* own checkout. Receiving a merge is an edit of the parent's history: a
\* parent worktree that was still detached goes onto its own branch (so ITS
\* close-out is then held to the same rule).
SyncHomeToParent(h) ==
  /\ h \in Children
  /\ HasCheckout(h)
  /\ HasCheckout(MergeTarget(h))
  /\ AheadOfParent(h) # {}
  /\ hist' = [hist EXCEPT ![MergeTarget(h)] = @ \cup hist[h]]
  /\ objects' = StoreAfter(MergeTarget(h), hist[h])
  /\ branch' = IF MergeTarget(h) \in Children
                 THEN [branch EXCEPT ![MergeTarget(h)] = TRUE]
                 ELSE branch
  /\ refused' = "NONE"
  /\ UNCHANGED << holds, dirty, remote, lastPublish, lost, ghosts >>

\* Taking the repository out of a child home: its git worktree and its branch
\* go (the primary clone is never touched), a private clone is deleted, a
\* link or the project's own checkout loses only its records. Refused over
\* held-back edits, and (MRC-12) while the checkout holds commits its
\* parent's checkout lacks. "AHEAD" IS LITERAL: a commit the child pulled
\* from the trunk that its parent does not have blocks exactly as the child's
\* own does, and a PUSHED branch does not clear it -- pushed is not merged,
\* and the parent's checkout is what the next home is cloned from. The remedy
\* is SyncHomeToParent.
LeaveChildHome(h, why) ==
  /\ h \in Children
  /\ holds[h] \in {"WORKTREE", "LINK", "CLONE"} \/ (holds[h] = "PROJECT" /\ h = "Wt")
  /\ h = "Proj" => holds["Wt"] = "NONE"
  /\ LET blocked == \/ dirty[h] # {}
                    \/ CloseOutGuard = "MERGED_AND_CLEAN" /\ AheadOfParent(h) # {}
     IN IF blocked
          THEN /\ refused' = why
               /\ UNCHANGED << holds, hist, branch, dirty, objects, remote, lastPublish, lost >>
          ELSE /\ lost' = [lost EXCEPT !.stranded = @ \cup AheadOfParent(h)]
               /\ holds' = [holds EXCEPT ![h] = "NONE"]
               /\ hist' = [hist EXCEPT ![h] = {}]
               /\ branch' = [branch EXCEPT ![h] = FALSE]
               /\ refused' = "NONE"
               /\ UNCHANGED << dirty, objects, remote, lastPublish >>
  /\ UNCHANGED ghosts

\* @command CloseOutHome                       (MRC-12: `home close-out`,
\*                                              skt ticket close)
\* @port HomeCommand(close-out) + MonoRepoCustody.inspect
\* Removing a home treats each mono-repo as one unit of custody.
CloseOutHome(h) == LeaveChildHome(h, "CLOSE_OUT")

\* @command ReleaseMonoRepo                    (MRC-12: `uninstall <repo>` /
\*                                              `remove <repo>` in a child home,
\*                                              `repo release <repo> --home`,
\*                                              `repo release --all` before a
\*                                              home's directory is deleted)
\* @port MonoRepoRemover.remove
\* The same removal asked for by name, under the same rule.
ReleaseMonoRepo(h) == LeaveChildHome(h, "RELEASE")

\* @command RemovePrimaryClone                 (MRC-12: `uninstall <repo>`,
\*                                              `remove <repo>` or `repo release`
\*                                              in the root home)
\* @port MonoRepoRemover.remove
\* Removing the clone removes the object store every git worktree of it uses.
\* Refused while any git worktree of it exists, while any home links to it,
\* and while it holds commits no remote has (the single-repo unpushed-commits
\* refusal). Refused means exit 1 and nothing changed.
RemovePrimaryClone ==
  /\ holds["Root"] = "PRIMARY"
  /\ LET dependents == {h \in Children: \/ holds[h] = "WORKTREE"
                                        \/ holds[h] = "LINK" /\ Source(h) = "Root"}
         unpushed == {c \in objects: ~Published(c)}
         blocked == /\ PrimaryRemoval = "NO_DEPENDENT_HOME"
                    /\ (dependents # {} \/ unpushed # {})
     IN IF blocked
          THEN /\ refused' = "REMOVE_PRIMARY"
               /\ UNCHANGED << holds, hist, branch, dirty, objects, remote, lastPublish, lost >>
          ELSE /\ holds' = [holds EXCEPT !["Root"] = "NONE"]
               /\ hist' = [hist EXCEPT !["Root"] = {}]
               /\ objects' = {}
               /\ lost' = [lost EXCEPT !.unpublished = @ \cup unpushed]
               /\ refused' = "NONE"
               /\ UNCHANGED << branch, dirty, remote, lastPublish >>
  /\ UNCHANGED ghosts

Next ==
  \/ InstallMonoRepo
  \/ RecordProjectAsMonoRepo
  \/ RemovePrimaryClone
  \/ \E h \in Homes:
       \/ \E k \in Kinds: ProvisionHomeCheckout(h, k)
       \/ InstallMonoRepoInChildHome(h)
       \/ ReleaseMonoRepo(h)
       \/ EditInHome(h)
       \/ CommitInHome(h)
       \/ PublishMonoRepo(h)
       \/ PushBranch(h)
       \/ \E byName \in BOOLEAN: SyncMonoRepo(h, byName)
       \/ SyncHomeToParent(h)
       \/ CloseOutHome(h)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* MRC-10, definitions.worktrees. Case 1: no home holds a copy -- the root
\* holds nothing and a project or worktree home only points at the project's
\* own checkout. Case 2: the root holds the one primary clone and nothing below
\* it is one.
TheCheckoutLivesWhereTheLayoutSays ==
  IF Layout = "PROJECT_IS_REPO"
    THEN /\ holds["Root"] = "NONE"
         /\ \A h \in Children: holds[h] \in {"NONE", "PROJECT"}
    ELSE /\ holds["Root"] \in {"NONE", "PRIMARY"}
         /\ \A h \in Children: holds[h] \in {"NONE", "WORKTREE", "LINK", "CLONE"}

\* MRC-12. The primary clone outlives every git worktree of it.
ThePrimaryCloneOutlivesItsWorktrees ==
  (\E h \in Children: holds[h] = "WORKTREE") => holds["Root"] = "PRIMARY"

\* MRC-10. A link always has a checkout to read.
ALinkAlwaysHasACheckoutToRead ==
  \A h \in Children: holds[h] = "LINK" => HasCheckout(Source(h))

\* MRC-10. One object store serves every home that shares it: whatever such a
\* home's HEAD reaches is in that one store.
OneObjectStoreServesEveryHome ==
  \A h \in Homes: SharesStore(h) => hist[h] \subseteq objects

\* MRC-10. A git worktree is detached at the recorded commit until something
\* is edited in it; only then is it on a branch named for its home. Detached,
\* it holds no edit and no commit of its own: everything it reaches is its
\* parent's or the remote trunk's.
AWorktreeIsDetachedUntilEdited ==
  \A h \in Children:
    (holds[h] = "WORKTREE" /\ ~branch[h]) =>
      (dirty[h] = {} /\ AheadOfParent(h) \subseteq {"up"})

\* MRC-10. Nothing is written through a link.
NothingIsWrittenThroughALink ==
  \A h \in Children:
    holds[h] = "LINK" => (dirty[h] = {} /\ hist[h] = {} /\ ~branch[h])

\* MRC-12. A publish is exactly one commit, and it covers the built source and
\* every member that was edited.
APublishIsExactlyOneCommit ==
  lastPublish.edited # {} => lastPublish.commits = {lastPublish.edited}

\* MRC-12. Close-out never removes a branch holding commits the parent lacks.
CloseOutNeverStrandsBranchCommits ==
  lost.stranded = {}

\* MRC-12, the single-repo refusal kept: held-back edits exist only in a
\* checkout that is still there -- a home holding them is never closed out.
HeldBackEditsAreNeverDestroyed ==
  \A h \in Homes: dirty[h] # {} => Editable(h)

\* MRC-12, the single-repo refusal kept (GitHistoryInternal's vocabulary): no
\* removal of the clone deletes a commit the remote lacks.
UnpublishedWorkIsNeverDestroyed ==
  lost.unpublished = {}

\* MRC-10. An install run in a child home never writes the root home: with no
\* home above holding the repository it is refused.
AChildHomeInstallNeverWritesTheRootHome ==
  ~rootWrittenFromBelow

\* MRC-12. A bare `sync` never moves a checkout that is the project's own
\* working tree; only `sync <repo>`, by name, does.
ABareSyncNeverMovesTheProjectsOwnCheckout ==
  ~movedByBareSync

\* REACH PROBE, expected to FAIL under the healthy constants: a child home's
\* close-out IS refused while its branch is pushed -- published and unmerged.
ProbeAPushedBranchNeverBlocksCloseOut ==
  ~(refused = "CLOSE_OUT" /\ \E h \in Children:
       /\ dirty[h] = {} /\ AheadOfParent(h) # {} /\ AheadOfParent(h) \subseteq remote)

=============================================================================
