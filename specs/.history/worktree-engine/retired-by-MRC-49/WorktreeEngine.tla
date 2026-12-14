--------------------------- MODULE WorktreeEngine ---------------------------
(***************************************************************************)
(* The worktree engine (`wta`, MRC-27 of epic monorepo-cache, #463/#516).  *)
(*                                                                         *)
(* Independent of SkillManager.tla. One repository's store and the homes   *)
(* that hold a checkout of it. Stores of different source repositories     *)
(* share nothing, and no operation reads or writes two of them, so one     *)
(* store is the whole question.                                            *)
(*                                                                         *)
(* Each home h owns a ref namespace refs/heads/home/<h>/ in the store,     *)
(* here two refs, "main" (checked out) and "side". Its checkout is a       *)
(* worktree whose registration (.git/worktrees/<h>) holds the per-worktree *)
(* HEAD (possibly detached), HEAD's reflog and the lock. The store also     *)
(* holds branch reflogs, ONE stash (refs/stash is a shared ref: every      *)
(* worktree's `git stash` pushes onto it) and a branch outside every home  *)
(* namespace: `fix`, an agent's own `git switch -c fix` in some checkout.  *)
(* A home also holds an install record (readable or corrupt), untracked    *)
(* operator files inside the checkout ("tree") or elsewhere in the home    *)
(* ("home", e.g. bin/cli/mytool, NOTES.md), and tracked-but-uncommitted    *)
(* edits in its checkout ("dirty").                                        *)
(*                                                                         *)
(* NoSilentLoss: an engine operation that succeeds leaves every commit     *)
(* that was reachable reachable, and every operator file and uncommitted  *)
(* edit on disk; one that cannot promise that refuses, changes nothing,    *)
(* and names a case. Reachable has two strengths and both are kept:        *)
(*   Named  - an ancestor of a ref, the stash, a worktree HEAD or a commit *)
(*            already published;                                           *)
(*   Held   - Named, or an ancestor of a reflog entry (git keeps it until   *)
(*            the reflog expires).                                         *)
(* Losing a Held commit destroys it; moving a Named commit to Held-only is *)
(* also a loss (it now expires silently). That second clause is MAN3-4.    *)
(*                                                                         *)
(* The engine cannot tell a moved checkout from a deleted one (step-1     *)
(* review A4). From the store, a registration whose directory is absent   *)
(* is only "missing" (SeenFromStore). Run in a home, the engine finds that *)
(* home's checkout if the user moved the whole home with `mv` -- its .git  *)
(* file points back at a registration that records another path, which is *)
(* WTA-WT-MOVED's trigger -- but a deleted checkout is still only missing  *)
(* (SeenFromHome). The truth (wt) is kept for the loss judgement only.     *)
(*                                                                         *)
(* Release is two steps (A3): (1) worktree, namespace and record; (2) the  *)
(* store, when no other home uses it. A process killed between them leaves *)
(* a journal (journal = h); the next engine run resumes it first          *)
(* (WtaResume, WTA-OP-INTERRUPTED), re-judging step 2 in the state it      *)
(* finds, and rolls it back (keeps the store) if step 2 is no longer safe. *)
(*                                                                         *)
(* Release is also split in time (step-2 review E2): a read step judges   *)
(* the store and takes (or does not take) the store lock, and an act step  *)
(* changes it. Between them other engine runs and user steps may          *)
(* interleave (pend names the release in flight).                         *)
(*                                                                         *)
(* Fifteen design switches.  The first value is the engine; the second is    *)
(* the design that shipped and lost work (MAN3, see                        *)
(* results/epic-monorepo-cache/manual-acceptance-3/; for BranchScope,      *)
(* MRC-28's results/epic-monorepo-cache/baseline/wta-pbt/; for the last    *)
(* four, results/epic-monorepo-cache/review/step-2/review.md §3 E1-E4):    *)
(*   PruneGuard    CHECKED | BLIND    MAN3-2 sibling prune forgets a moved *)
(*                                    worktree's registration               *)
(*   RefRead       STRICT  | SKIP     MAN3-1 for-each-ref skips a ref it   *)
(*                                    cannot read                          *)
(*   RecordRead    STRICT  | ABSENT   MAN3-3 an unparseable record reads as *)
(*                                    "not installed"                      *)
(*   SyncBaseline  PUBLISHED | HEAD   MAN3-4 a plain sync records an        *)
(*                                    unpushed HEAD as the baseline        *)
(*   CloseOutScope HOME    | UNITS    MAN3-5 operator files outside units  *)
(*                                    are not read                         *)
(*   ReflogScope   ALL     | HEAD     MAN3-6 a non-HEAD branch's reflog is *)
(*                                    not read                             *)
(*   BranchScope   ALL     | NAMESPACE  MRC-28 uninstall: a branch outside *)
(*                                    refs/heads/home/ is not read before  *)
(*                                    the last release removes the store   *)
(*   LockScope     READ_AND_ACT | ACT_ONLY   E2 release judges a snapshot  *)
(*                                    read before the lock; another home's *)
(*                                    add + commit in the gap is lost      *)
(*   PublishedBy   REMOTE  | TRACKING_REF    E4 a locally written          *)
(*                                    refs/remotes ref counts as published *)
(*   CloseOutJudges ALL_GITDIRS | REGISTERED E1 close-out deletes a git    *)
(*                                    dir in the home it has no            *)
(*                                    registration for, unjudged           *)
(*   ActRejudges   YES     | NO       R2B-E2 under the lock, the act does *)
(*                                    not judge again what a user's git   *)
(*                                    changed since the read (5066c2e0)   *)
(*   RemoteTrust   OUTSIDE | ANY      R2B-E1 a remote whose URL is the    *)
(*                                    store itself confirms every commit  *)
(*                                    the store names (5066c2e0)          *)
(*   GitlinkJudged YES     | NO       R2B-E3 close-out never judges a repo *)
(*                                    nested at a gitlink path (5066c2e0)  *)
(*   FailedStepJournaled YES | NO     R2C-E2/E5 a release step that fails *)
(*                                    part-way leaves its earlier steps    *)
(*                                    done and no journal (4ae9b7ba)       *)
(*   AdoptReplaces CHECKED | BLIND    E3 adopting a clone at a registered  *)
(*                                    path drops that registration's HEAD  *)
(*                                    and HEAD reflog unjudged             *)
(*                                                                         *)
(* Since MRC-47 (#553, deb886ec) the merged engine takes the first     *)
(* value of every switch; FailedStepJournaled = YES is met by keeping  *)
(* the journal (MRC-45 took all but that one; MRC-42, #545, all but    *)
(* ActRejudges,                                                        *)
(* RemoteTrust and GitlinkJudged); the second value stays as the       *)
(* regression it must not regain.                                      *)
(*                                                                         *)
(* Case names are ids from wta/catalog/cases.yaml (MRC-26, #515; MRC-30   *)
(* added WTA-NOT-INSTALLED; MRC-42 added WTA-WT-UNACCOUNTED, which the    *)
(* model's alien checkout names: the engine names a worktree moved in from *)
(* elsewhere WTA-WT-MOVED instead, a split the model does not draw).      *)
(* UncatalogedCases is empty.                                              *)
(***************************************************************************)
EXTENDS Naturals, FiniteSets, TLC

CONSTANTS
  Homes,          \* homes holding a checkout of this repository
  MaxCommit,      \* commits are 1..MaxCommit; 1 and 2 are published at Init
  Files,          \* operator files
  UserBudget,     \* environment (user) steps allowed in one behaviour
  PruneGuard,     \* "CHECKED" | "BLIND"
  RefRead,        \* "STRICT"  | "SKIP"
  RecordRead,     \* "STRICT"  | "ABSENT"
  SyncBaseline,   \* "PUBLISHED" | "HEAD"
  CloseOutScope,  \* "HOME"    | "UNITS"
  ReflogScope,    \* "ALL"     | "HEAD"
  BranchScope,    \* "ALL"     | "NAMESPACE"
  LockScope,      \* "READ_AND_ACT" | "ACT_ONLY"
  PublishedBy,    \* "REMOTE"  | "TRACKING_REF"
  CloseOutJudges, \* "ALL_GITDIRS" | "REGISTERED"
  AdoptReplaces,  \* "CHECKED" | "BLIND"
  ActRejudges,    \* "YES"     | "NO"
  RemoteTrust,    \* "OUTSIDE" | "ANY"
  GitlinkJudged,  \* "YES"     | "NO"
  FailedStepJournaled, \* "YES" | "NO"
  TrackOp         \* BOOLEAN: record the operation's name in `last` (probes
                  \* only; FALSE keeps it out of the state space)

ASSUME PruneGuard \in {"CHECKED", "BLIND"}
ASSUME RefRead \in {"STRICT", "SKIP"}
ASSUME RecordRead \in {"STRICT", "ABSENT"}
ASSUME SyncBaseline \in {"PUBLISHED", "HEAD"}
ASSUME CloseOutScope \in {"HOME", "UNITS"}
ASSUME ReflogScope \in {"ALL", "HEAD"}
ASSUME BranchScope \in {"ALL", "NAMESPACE"}
ASSUME LockScope \in {"READ_AND_ACT", "ACT_ONLY"}
ASSUME PublishedBy \in {"REMOTE", "TRACKING_REF"}
ASSUME CloseOutJudges \in {"ALL_GITDIRS", "REGISTERED"}
ASSUME AdoptReplaces \in {"CHECKED", "BLIND"}
ASSUME ActRejudges \in {"YES", "NO"}
ASSUME RemoteTrust \in {"OUTSIDE", "ANY"}
ASSUME GitlinkJudged \in {"YES", "NO"}
ASSUME FailedStepJournaled \in {"YES", "NO"}
ASSUME TrackOp \in BOOLEAN
ASSUME MaxCommit \in Nat /\ MaxCommit >= 2
ASSUME UserBudget \in Nat

NoCommit == 0
Commits  == 1..MaxCommit
CommitOrNone == 0..MaxCommit
PinA     == 1                \* an older published commit a sync can be pinned to
TipB     == 2                \* the published tip a home is installed at
Refs     == {"main", "side"}
WtStates == {"none", "here", "moved", "gone"}
  \* none : no checkout directory
  \* here : the checkout is where its registration says
  \* moved: a user moved the home (and its checkout) with `mv`
  \* gone : a user deleted the checkout directory
  \* A checkout moved OUT of its home looks, to every reader the engine
  \* has, exactly like a deleted one, so it is not a separate value. The
  \* engine proceeds on a missing checkout only in WtaPrune(h) and WtaAdd,
  \* and neither deletes a directory, so such a checkout's files survive.
NoHome   == "-"

\* Every case an engine operation can name: ids from wta/catalog/cases.yaml
\* (reconciled at the step-1 review, 2026-12-12), plus UncatalogedCases.
CatalogCases ==
         { "WTA-WT-LOCKED",                 \* the worktree is locked
           "WTA-WT-MOVED",                  \* a registered checkout is not where git says
           "WTA-WT-MISSING",                \* a registered checkout is gone: moved or deleted, unknown
           "WTA-REF-UNREADABLE",            \* a ref the operation would drop cannot be read
           "WTA-REC-UNREADABLE",            \* an install record cannot be parsed
           "WTA-WORK-STASH",                \* a stash entry only this would drop
           "WTA-WORK-DETACHED-COMMITS",     \* a detached HEAD's commits only this would drop
           "WTA-WORK-UNPUSHED-BRANCH",      \* a branch's commits only this would drop
           "WTA-WORK-REFLOG-ONLY",          \* a commit held only by a reflog
           "WTA-WORK-UNCOMMITTED",          \* tracked files modified in a checkout
           "WTA-WORK-UNTRACKED-FILE",       \* an untracked file inside a checkout
           "WTA-HOME-OPERATOR-FILE",        \* a file elsewhere in the home
           "WTA-SYNC-PIN-DISCARDS-COMMITS", \* HEAD carries commits past the baseline
           "WTA-OP-INTERRUPTED",            \* (warning) an interrupted operation was resumed
           "WTA-NOT-INSTALLED",             \* no record; under RecordRead = "ABSENT" also a corrupt one (MAN3-3)
           "WTA-STORE-BUSY",                \* (error) another engine run holds the store lock (E2)
           "WTA-WORK-NESTED-REPO",          \* a repo nested in a checkout (R2B-E3 gitlink)
           "WTA-WT-UNACCOUNTED",            \* a git dir in the home nothing registers (E1, MRC-42)
           "WTA-CHANGED-DURING-OP",         \* the act's re-judgement differs from the read (R2B-E2, MRC-45)
           "WTA-OP-STEP-FAILED" }           \* a step failed; earlier steps rolled back (R2C-E2/E5)
\* Not modelled: WTA-TRASH-CROSS-DEVICE and WTA-TRASH-RESTORE-BLOCKED (MRC-45).
\* The model has no trash; NoSilentLoss demands no loss at all, which is
\* stronger than "recoverable from the trash", so the trash only adds margin.
\* Ids the catalog lacks. Empty since MRC-30 (#535) catalogued WTA-NOT-INSTALLED.
UncatalogedCases == {}
Cases == CatalogCases \cup UncatalogedCases

HomeState ==
  [ live: BOOLEAN,                       \* the home directory exists
    rec: {"none", "ok", "corrupt"},      \* installed/<repo>.json
    base: CommitOrNone,                  \* the record's baseline (gitHash)
    wt: WtStates,
    reg: BOOLEAN,                        \* registration in the store
    locked: BOOLEAN,
    ref: [Refs -> CommitOrNone],         \* refs/heads/home/<h>/{main,side}
    bad: SUBSET Refs,                    \* refs git cannot read
    rlog: SUBSET Commits,                \* branch reflogs (main and side)
    detached: CommitOrNone,              \* detached HEAD (per-worktree)
    hlog: SUBSET Commits,                \* HEAD's reflog (per-worktree)
    dirty: BOOLEAN,                      \* tracked files modified in the checkout
    tfiles: SUBSET Files,                \* untracked, inside the checkout
    hfiles: SUBSET Files,                \* elsewhere in the home
    alien: {"none", "dir", "gitlink"},   \* E1 "dir": the home holds a checkout the store
                                         \* has no registration for (a worktree moved in,
                                         \* a --separate-git-dir clone), with work in it.
                                         \* R2B-E3 "gitlink": a repo nested at a gitlink
                                         \* path inside the checkout, with a private
                                         \* branch, that no .gitmodules entry initialises
    clone: BOOLEAN ]                     \* E3: a full clone (own .git dir, re-cloned from
                                         \* the remote) sits at the checkout's path

NoLoss == [commits |-> {}, files |-> {}, work |-> {}, alien |-> {}]
NoPend == [home |-> NoHome, keep |-> FALSE]

VARIABLES
  hs,       \* [Homes -> HomeState]
  store,    \* the repo store exists
  fix,      \* refs/heads/fix: a branch outside every home namespace
  stash,    \* refs/stash and its reflog: one per store, shared by worktrees
  journal,  \* NoHome, or the home whose release was interrupted after step 1
  pend,     \* NoPend, or the release that has read and not yet acted (E2):
            \* [home, keep]; keep is the read's answer "another home uses
            \* the store". Under READ_AND_ACT it holds the store lock.
  remote,   \* commits published (tips; their ancestors are published too)
  tracking, \* E4: commits named by a local refs/remotes/* ref in the store
  selfrem,  \* R2B-E1: the store has a remote whose URL resolves to itself
  parent,   \* commit graph
  next,     \* next fresh commit id
  budget,   \* user steps left
  last      \* outcome of the last step: [outcome, case, lost, op]

vars == <<hs, store, fix, stash, journal, pend, remote, tracking, selfrem, parent,
          next, budget, last>>

-----------------------------------------------------------------------------
(* Reachability: the truth, which no check sees whole.                     *)

RECURSIVE Anc(_)
Anc(c) == IF c = NoCommit THEN {} ELSE {c} \cup Anc(parent[c])
AncOf(S) == UNION {Anc(c) : c \in S}
Published == AncOf(remote)

\* A state the operations are judged in: the per-home part and the store.
Now == [hs |-> hs, store |-> store, fix |-> fix, stash |-> stash,
        tracking |-> tracking]
\* The same store, homes changed.
InStore(H) == [hs |-> H, store |-> store, fix |-> fix, stash |-> stash,
               tracking |-> tracking]

NamedTips(x) == {x.ref[r] : r \in Refs}
                \cup (IF x.reg THEN {x.detached} ELSE {})
LogTips(x)   == x.rlog \cup (IF x.reg THEN x.hlog ELSE {})
TreeFiles(x) == IF x.wt \in {"here", "moved"} THEN x.tfiles ELSE {}
HomeFiles(x) == IF x.live THEN x.hfiles ELSE {}

NamedIn(S) == Published \cup
  (IF S.store THEN AncOf(UNION {NamedTips(S.hs[g]) : g \in Homes}
                         \cup S.stash \cup {S.fix} \cup S.tracking)
   ELSE {})
HeldIn(S)  == NamedIn(S) \cup
  (IF S.store THEN AncOf(UNION {LogTips(S.hs[g]) : g \in Homes}) ELSE {})
FilesIn(S) == UNION {TreeFiles(S.hs[g]) \cup HomeFiles(S.hs[g]) : g \in Homes}
\* Homes whose checkout holds uncommitted edits.
DirtyIn(S) == {g \in Homes : S.hs[g].dirty /\ S.hs[g].wt \in {"here", "moved"}}
\* Homes holding an unregistered checkout with work in it (E1).
AlienIn(S) == {g \in Homes : S.hs[g].live /\ S.hs[g].alien # "none"}

\* What a successful step from Now to T actually lost.
TrueLoss(T) ==
  [commits |-> (HeldIn(Now) \ HeldIn(T)) \cup (NamedIn(Now) \ NamedIn(T)),
   files   |-> FilesIn(Now) \ FilesIn(T),
   work    |-> DirtyIn(Now) \ DirtyIn(T),
   alien   |-> AlienIn(Now) \ AlienIn(T)]

-----------------------------------------------------------------------------
(* Perception: what the safety check reads, under the design switches.     *)

\* A4: what the engine can see of a checkout. No moved-vs-gone oracle.
SeenFromStore(x) == IF x.wt \in {"moved", "gone"} THEN "missing" ELSE x.wt
SeenFromHome(x)  == IF x.wt = "gone" THEN "missing" ELSE x.wt

\* An unparseable record read as absent hides the home's checkout.
Sees(x) == RecordRead = "STRICT" \/ x.rec # "corrupt"

PNamedTips(x) ==
  IF ~Sees(x) THEN {}
  ELSE {x.ref[r] : r \in Refs \ x.bad}
       \cup (IF x.reg THEN {x.detached} ELSE {})
PLogTips(x) ==
  IF ~Sees(x) THEN {}
  ELSE (IF ReflogScope = "ALL" THEN x.rlog ELSE {})
       \cup (IF x.reg THEN x.hlog ELSE {})
\* Only a checkout that is where it was registered can be read.
PTree(x) == IF Sees(x) /\ SeenFromStore(x) = "here" THEN x.tfiles ELSE {}
PFiles(x) ==
  PTree(x) \cup (IF CloseOutScope = "HOME" THEN HomeFiles(x) ELSE {})
\* The store's own tips: the stash and refs/remotes always (custody.py reads
\* both); other branches under ALL.
PStoreTips == stash \cup tracking \cup (IF BranchScope = "ALL" THEN {fix} ELSE {})
\* E4: commits the check takes to survive the store because a local
\* refs/remotes ref names them. The engine asks the remote (Published, which
\* NamedIn(T) already keeps); the shipped custody.py took every refs/remotes
\* ref as the remote's word.
PSurvives == (IF PublishedBy = "TRACKING_REF" THEN AncOf(tracking) ELSE {})
  \* R2B-E1: ls-remote against a remote that is the store itself advertises
  \* every ref the store holds, so under ANY each named commit "is published".
  \* OUTSIDE: a remote resolving into what the operation removes confirms
  \* nothing.
  \cup (IF RemoteTrust = "ANY" /\ selfrem /\ store THEN NamedIn(Now) ELSE {})
\* E1: unregistered checkouts the close-out walk judges.
PAlienNow == {g \in AlienIn(Now) :
               \/ hs[g].alien = "dir" /\ CloseOutJudges = "ALL_GITDIRS"
               \* R2B-E3: the walk stops at the checkout's .git and custody skips
               \* an uninitialised submodule, so a gitlink repo is unseen under NO.
               \/ hs[g].alien = "gitlink" /\ GitlinkJudged = "YES"}

PNamed == Published \cup
  (IF store THEN AncOf(UNION {PNamedTips(hs[g]) : g \in Homes} \cup PStoreTips)
   ELSE {})
PHeld  == PNamed \cup
  (IF store THEN AncOf(UNION {PLogTips(hs[g]) : g \in Homes}) ELSE {})
PFilesNow == UNION {PFiles(hs[g]) : g \in Homes}
PDirtyNow == {g \in Homes : Sees(hs[g]) /\ SeenFromStore(hs[g]) = "here"
                            /\ hs[g].dirty}

\* What the check believes a step to T would lose.
PerceivedLoss(T) ==
  [commits |-> ((PHeld \ HeldIn(T)) \cup (PNamed \ NamedIn(T))) \ PSurvives,
   files   |-> PFilesNow \ FilesIn(T),
   work    |-> PDirtyNow \ DirtyIn(T),
   alien   |-> PAlienNow \ AlienIn(T)]

IsEmpty(l) == l.commits = {} /\ l.files = {} /\ l.work = {} /\ l.alien = {}

PTreeFilesNow == UNION {PTree(hs[g]) : g \in Homes}
PStashHeld    == IF store THEN AncOf(stash) ELSE {}
PDetachedHeld == AncOf(UNION {IF Sees(hs[g]) /\ hs[g].reg THEN {hs[g].detached} ELSE {}
                              : g \in Homes})

\* The catalog case a perceived loss names. A commit held several ways names
\* the first that applies: stash, then detached HEAD, then a branch.
CaseFor(l) ==
  IF \E g \in l.alien : hs[g].alien = "gitlink" THEN "WTA-WORK-NESTED-REPO"
  ELSE IF l.alien # {} THEN "WTA-WT-UNACCOUNTED"
  ELSE IF l.files \cap PTreeFilesNow # {} THEN "WTA-WORK-UNTRACKED-FILE"
  ELSE IF l.work # {} THEN "WTA-WORK-UNCOMMITTED"
  ELSE IF l.files # {} THEN "WTA-HOME-OPERATOR-FILE"
  ELSE IF l.commits \cap PNamed = {} THEN "WTA-WORK-REFLOG-ONLY"
  ELSE IF l.commits \cap PNamed \cap PStashHeld # {} THEN "WTA-WORK-STASH"
  ELSE IF l.commits \cap PNamed \cap PDetachedHeld # {} THEN "WTA-WORK-DETACHED-COMMITS"
  ELSE "WTA-WORK-UNPUSHED-BRANCH"

\* "Cannot say": a read the step depends on failed. STRICT refuses;
\* SKIP / ABSENT carry on as if the thing were not there.
CannotSay(T) ==
  IF /\ RefRead = "STRICT"
     /\ \E g \in Homes : \E r \in hs[g].bad :
          ~T.store \/ T.hs[g].ref[r] # hs[g].ref[r]
  THEN "WTA-REF-UNREADABLE"
  ELSE IF /\ RecordRead = "STRICT"
          /\ \E g \in Homes : hs[g].rec = "corrupt"
                              /\ (T.hs[g] # hs[g] \/ T.store # store)
  THEN "WTA-REC-UNREADABLE"
  ELSE ""

-----------------------------------------------------------------------------
(* Step machinery.                                                         *)

Outcome(o, c, l, op) ==
  [outcome |-> o, case |-> c, lost |-> l, op |-> IF TrackOp THEN op ELSE ""]

\* The step macros leave pend to their caller: EngineNext keeps it for every
\* operation but release's read and act, which set it themselves.
Refuse(c, op) ==
  /\ last' = Outcome("refused", c, NoLoss, op)
  /\ UNCHANGED <<hs, store, fix, stash, journal, remote, tracking, selfrem, parent, next,
                 budget>>

\* Move to T, leaving journal j; c is "" or a warning case.
Goto(T, j, c, op) ==
  /\ hs' = T.hs /\ store' = T.store /\ fix' = T.fix /\ stash' = T.stash
  /\ tracking' = T.tracking
  /\ selfrem' = (selfrem /\ T.store)
  /\ journal' = j
  /\ last' = Outcome("ok", c, TrueLoss(T), op)
  /\ UNCHANGED <<remote, parent, next, budget>>

Apply(T, op) == Goto(T, NoHome, "", op)

\* Judge the step to G (what the check is shown), then go to T leaving
\* journal j. G and T differ where the shipped design did something its
\* check never looked at, or where the step is interrupted part-way.
GatedTo(G, T, j, op) ==
  LET cs == CannotSay(G)
      pl == PerceivedLoss(G)
  IN IF cs # "" THEN Refuse(cs, op)
     ELSE IF ~IsEmpty(pl) THEN Refuse(CaseFor(pl), op)
     ELSE Goto(T, j, "", op)
Gated(G, T, op) == GatedTo(G, T, NoHome, op)
\* The act's re-judgement under the lock (ActRejudges = "YES"). MRC-45
\* compares a fingerprint of everything the read judged and refuses
\* WTA-CHANGED-DURING-OP on any difference (fingerprint.py); the model
\* refuses it when the re-judgement would see a loss, a subset of those.
ActGatedTo(G, T, j, op) ==
  LET cs == CannotSay(G)
      pl == PerceivedLoss(G)
  IN IF cs # "" THEN Refuse(cs, op)
     ELSE IF ~IsEmpty(pl) THEN Refuse("WTA-CHANGED-DURING-OP", op)
     ELSE Goto(T, j, "", op)

\* No interrupted operation is pending: an engine run with one pending
\* resumes it first (WtaResume) and only then does what it was asked.
Idle == journal = NoHome

\* E2: an engine run in home h may start now. Under READ_AND_ACT a release
\* in flight holds the store lock from its read to its act, so nothing else
\* runs (WtaBusy). Under ACT_ONLY the shipped verbs take the lock only to
\* act, so another home's run interleaves (h's own runs are not modelled
\* in its own gap).
Free(h) == pend = NoPend \/ (LockScope = "ACT_ONLY" /\ pend.home # h)
FreeAll == pend = NoPend \/ LockScope = "ACT_ONLY"

\* `git worktree prune`: drop every unlocked registration whose directory
\* is not where git recorded it. Drops that worktree's HEAD and HEAD reflog.
Stale(H) == {g \in Homes : H[g].reg /\ SeenFromStore(H[g]) = "missing"
                           /\ ~H[g].locked}
PruneStale(H) ==
  [g \in Homes |-> IF g \in Stale(H)
                   THEN [H[g] EXCEPT !.reg = FALSE, !.detached = NoCommit,
                                     !.hlog = {}]
                   ELSE H[g]]

\* MAN3-2: GitOps.worktreeRemove ran `git worktree prune` after every remove.
WithSiblingPrune(T) ==
  IF PruneGuard = "BLIND" THEN [T EXCEPT !.hs = PruneStale(T.hs)] ELSE T

\* Which other homes still use the store, so releasing this one keeps it.
\* The shipped design asked the install records; the engine asks the store.
Uses(x) ==
  IF RecordRead = "ABSENT"
  THEN x.rec = "ok"
  ELSE \/ x.rec # "none" \/ x.reg
       \/ \E r \in Refs : x.ref[r] # NoCommit

Wiped(x) == [x EXCEPT !.reg = FALSE, !.locked = FALSE,
                      !.ref = [r \in Refs |-> NoCommit], !.bad = {},
                      !.rlog = {}, !.detached = NoCommit, !.hlog = {}]

\* The store removed: every namespace, registration, branch, refs/remotes
\* ref and the stash.
StoreGone(H) == [hs |-> [g \in Homes |-> Wiped(H[g])], store |-> FALSE,
                 fix |-> NoCommit, stash |-> {}, tracking |-> {}]

\* Release step 1: home h's worktree, namespace and record.
ReleaseStep1(h) ==
  LET x == hs[h] IN
  [hs EXCEPT ![h] = [Wiped(x) EXCEPT !.rec = "none", !.base = NoCommit,
                                     !.wt = "none", !.tfiles = {},
                                     !.dirty = FALSE]]
KeepsStore(h) == \E g \in Homes \ {h} : Uses(hs[g])

\* Home h gives up the repository: its worktree, its namespace, its record;
\* the store too (step 2) when no other home uses it.
ReleasePost(h) ==
  IF KeepsStore(h) THEN InStore(ReleaseStep1(h))
  ELSE StoreGone(ReleaseStep1(h))

Head(x) == IF x.detached # NoCommit THEN x.detached ELSE x.ref["main"]

\* The worktree checks remove, release and close-out make of their own
\* home before anything is judged ("" when none applies).
WtRefusal(x) ==
  IF SeenFromHome(x) = "moved" THEN "WTA-WT-MOVED"
  ELSE IF SeenFromHome(x) = "missing" /\ x.reg THEN "WTA-WT-MISSING"
  ELSE IF x.locked THEN "WTA-WT-LOCKED"
  ELSE ""

ReleaseRefusal(x) ==
  IF x.rec = "corrupt" /\ RecordRead = "ABSENT" THEN "WTA-NOT-INSTALLED"
  ELSE WtRefusal(x)

-----------------------------------------------------------------------------
(* Engine operations.                                                      *)

\* @command wta add
WtaAdd(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend
  /\ x.live /\ SeenFromHome(x) \in {"none", "missing"} /\ ~x.reg /\ ~x.clone
  /\ IF x.rec = "corrupt" THEN Refuse("WTA-REC-UNREADABLE", "add")   \* MRC-25 R2
     ELSE LET y == [x EXCEPT !.wt = "here", !.reg = TRUE, !.locked = FALSE,
                     !.ref = [x.ref EXCEPT !["main"] =
                                IF @ = NoCommit \/ ~store THEN TipB ELSE @],
                     !.detached = NoCommit, !.hlog = {}, !.tfiles = {},
                     !.dirty = FALSE, !.rec = "ok",
                     !.base = IF x.rec = "none" THEN TipB ELSE x.base]
              T == [hs |-> [hs EXCEPT ![h] = y], store |-> TRUE,
                    fix |-> fix, stash |-> stash, tracking |-> tracking]
          IN Gated(T, T, "add")

\* @command wta remove  (the checkout only; the namespace stays)
WtaRemove(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.live /\ x.reg /\ x.wt # "none"
  /\ IF ReleaseRefusal(x) # "" THEN Refuse(ReleaseRefusal(x), "remove")
     ELSE LET y == [x EXCEPT !.wt = "none", !.reg = FALSE,
                             !.detached = NoCommit, !.hlog = {}, !.tfiles = {},
                             !.dirty = FALSE]
              G == InStore([hs EXCEPT ![h] = y])
          IN Gated(G, WithSiblingPrune(G), "remove")

\* @command wta prune  (store-wide, on the engine's own initiative)
\* A missing registration may be a moved checkout or a deleted one, and its
\* HEAD may be the only name of a commit: refuse (WTA-WT-MISSING).
WtaPruneAll ==
  /\ Idle /\ FreeAll /\ UNCHANGED pend /\ store /\ Stale(hs) # {}
  /\ Refuse("WTA-WT-MISSING", "prune")

\* @command wta prune <home>  (the agent decided it is gone for good, the
\* remedy WTA-WT-MISSING prints). Still checked: the registration's HEAD and
\* HEAD reflog are read from the store. If the checkout had in fact moved,
\* its directory and files survive and it is orphaned (WTA-WT-ORPHANED,
\* stranded-work, recoverable with WtaAdopt), not lost.
WtaPrune(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.reg /\ SeenFromStore(x) = "missing"
  /\ IF x.locked THEN Refuse("WTA-WT-LOCKED", "prune")
     ELSE LET T == InStore([hs EXCEPT ![h] = [x EXCEPT !.reg = FALSE,
                                     !.detached = NoCommit, !.hlog = {}]])
          IN Gated(T, T, "prune")

\* @command wta adopt  (git worktree repair, run from the moved home)
WtaAdopt(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.live /\ SeenFromHome(x) = "moved" /\ x.ref["main"] # NoCommit
  /\ Apply(InStore([hs EXCEPT ![h].wt = "here", ![h].reg = TRUE]), "adopt")

\* @command wta adopt <clone>  (E3) -- a full clone sits at the path of h's
\* registration, whose directory was deleted: the user re-cloned there.
\* Adopt turns the clone into a worktree of the store and writes a fresh
\* registration for that path (adopt.py _make_admin), so the old one's
\* detached HEAD, HEAD reflog and lock go. The clone was made from the
\* remote, so it carries nothing of its own; the namespace refs stay (the
\* clone's HEAD is at or behind them). CHECKED judges the registration it
\* replaces as remove would; BLIND (shipped, adopt.py:668-670) drops it.
WtaAdoptClone(h) ==
  LET x == hs[h]
      y == [x EXCEPT !.wt = "here", !.reg = TRUE, !.clone = FALSE,
                     !.locked = FALSE, !.detached = NoCommit, !.hlog = {},
                     !.ref = [x.ref EXCEPT !["main"] = IF @ = NoCommit THEN TipB ELSE @]]
      T == InStore([hs EXCEPT ![h] = y])
  IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.live /\ x.clone /\ x.wt = "gone"
  /\ IF AdoptReplaces = "BLIND" THEN Apply(T, "adopt")
     ELSE IF x.reg /\ x.locked THEN Refuse("WTA-WT-LOCKED", "adopt")
     ELSE Gated(T, T, "adopt")

\* @command wta sync  (plain: nothing new upstream, "already current")
WtaSyncPlain(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.live /\ x.wt = "here" /\ x.reg /\ x.rec # "none"
  /\ x.detached = NoCommit /\ "main" \notin x.bad
  /\ IF x.rec = "corrupt"
     THEN Refuse(IF RecordRead = "STRICT" THEN "WTA-REC-UNREADABLE"
                 ELSE "WTA-NOT-INSTALLED", "sync")
     ELSE LET hd == x.ref["main"]
              nb == IF SyncBaseline = "HEAD" \/ hd \in Published
                    THEN hd ELSE x.base                          \* MAN3-4
              T  == InStore([hs EXCEPT ![h].base = nb])
          IN Gated(T, T, "sync")

\* @command wta sync --to <pin>
\* Both designs decide this from the record's baseline alone: HEAD must
\* carry nothing past it. What differs is what the baseline can be.
WtaSyncPin(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.live /\ x.wt = "here" /\ x.reg /\ x.rec # "none"
  /\ x.detached = NoCommit /\ "main" \notin x.bad
  /\ x.ref["main"] # PinA
  /\ IF x.rec = "corrupt"
     THEN Refuse(IF RecordRead = "STRICT" THEN "WTA-REC-UNREADABLE"
                 ELSE "WTA-NOT-INSTALLED", "sync")
     ELSE IF x.dirty THEN Refuse("WTA-WORK-UNCOMMITTED", "sync")
     ELSE IF x.ref["main"] \notin Anc(x.base) THEN Refuse("WTA-SYNC-PIN-DISCARDS-COMMITS", "sync")
     ELSE LET hd == x.ref["main"]
              y  == [x EXCEPT !.ref = [x.ref EXCEPT !["main"] = PinA],
                              !.rlog = @ \cup {hd}, !.hlog = @ \cup {hd},
                              !.base = PinA]
          IN Apply(InStore([hs EXCEPT ![h] = y]), "sync")

\* @command wta publish  (push the home's branch)
WtaPublish(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ store /\ x.live /\ x.ref["main"] # NoCommit /\ "main" \notin x.bad
  /\ x.ref["main"] \notin Published
  /\ remote' = remote \cup {x.ref["main"]}
  /\ hs' = IF x.rec = "ok" THEN [hs EXCEPT ![h].base = x.ref["main"]] ELSE hs
  /\ last' = Outcome("ok", "", NoLoss, "publish")
  /\ UNCHANGED <<store, fix, stash, journal, tracking, selfrem, parent, next, budget>>

\* @command wta release  (uninstall / repo release)
\* E2: a read step and an act step. The read judges the whole release in
\* the state it reads (refusing there changes nothing) and records whether
\* another home uses the store. Then the act, applied whole or
\* (WtaReleaseActInterrupted) step 1 only.
WtaReleaseRead(h) ==
  LET x == hs[h]
      G == ReleasePost(h)
  IN
  /\ Idle /\ pend = NoPend /\ store /\ x.live /\ x.rec # "none"
  /\ IF ReleaseRefusal(x) # "" THEN Refuse(ReleaseRefusal(x), "release") /\ UNCHANGED pend
     ELSE IF CannotSay(G) # "" THEN Refuse(CannotSay(G), "release") /\ UNCHANGED pend
     ELSE IF ~IsEmpty(PerceivedLoss(G))
          THEN Refuse(CaseFor(PerceivedLoss(G)), "release") /\ UNCHANGED pend
     ELSE /\ pend' = [home |-> h, keep |-> KeepsStore(h)]
          /\ last' = Outcome("read", "", NoLoss, "release")
          /\ UNCHANGED <<hs, store, fix, stash, journal, remote, tracking, selfrem,
                         parent, next, budget>>

\* What the act does in the state it finds. READ_AND_ACT: the lock was held
\* since the read, and under ActRejudges = "YES" the act judges again under
\* it (user git steps do not take wta's lock). ActRejudges = "NO" (5066c2e0,
\* step-2b review R2B-E2): the lock keeps other wta runs out, but the act
\* applies the read's plan, so a user commit in the gap is lost. ACT_ONLY (shipped, ops.py:431->434): it acts on the
\* read's answers -- the snapshot load() took before store_lock -- without
\* looking again. Either way git's own `worktree remove` still refuses a
\* checkout that moved or vanished meanwhile (ReleaseRefusal).
ActPlan(h) ==
  IF pend.keep THEN InStore(ReleaseStep1(h)) ELSE StoreGone(ReleaseStep1(h))

WtaReleaseAct(h) ==
  LET x == hs[h] IN
  /\ pend.home = h /\ Idle /\ store
  /\ pend' = NoPend
  /\ IF ReleaseRefusal(x) # "" THEN Refuse(ReleaseRefusal(x), "release-act")
     ELSE IF LockScope = "READ_AND_ACT" /\ ActRejudges = "YES"
     THEN LET G == ReleasePost(h) IN ActGatedTo(G, WithSiblingPrune(G), NoHome, "release-act")
     ELSE Apply(WithSiblingPrune(ActPlan(h)), "release-act")

\* The same act, killed after step 1 when there is a step 2: worktree,
\* namespace and record gone, store kept, journal written.
WtaReleaseActInterrupted(h) ==
  LET x == hs[h] IN
  /\ pend.home = h /\ Idle /\ store /\ ReleaseRefusal(x) = ""
  /\ pend' = NoPend
  /\ IF LockScope = "READ_AND_ACT" /\ ActRejudges = "YES"
     THEN /\ ~KeepsStore(h)
          /\ ActGatedTo(ReleasePost(h), WithSiblingPrune(InStore(ReleaseStep1(h))), h,
                     "release-act")
     ELSE /\ ~pend.keep
          /\ Goto(WithSiblingPrune(InStore(ReleaseStep1(h))), h, "", "release-act")

\* The same act, failing part-way (step-2c review R2C-E2, E2b, E5): step 1
\* has moved h's namespace refs out (to the trash, which the model does not
\* keep) when the next sub-step -- moving the checkout -- fails (EXDEV, a
\* read-only parent). FailedStepJournaled = "YES" (MRC-47): the engine
\* journals the act before its first step and the failure rolls the
\* completed steps back, so nothing changed (WTA-OP-STEP-FAILED's effect).
\* "NO" (4ae9b7ba, ops.py:163-166 journal() treats any Stop as rolled
\* back): the refs stay gone, the checkout stays registered and recorded on
\* a branch that no longer exists, and no journal names it.
WtaReleaseActFails(h) ==
  LET x == hs[h]
      P == [hs EXCEPT ![h] = [x EXCEPT !.ref = [r \in Refs |-> NoCommit], !.rlog = {}]]
  IN /\ pend.home = h /\ Idle /\ store /\ ReleaseRefusal(x) = ""
     /\ pend' = NoPend
     /\ IF FailedStepJournaled = "YES"
        THEN Refuse("WTA-OP-STEP-FAILED", "release-act")
        ELSE /\ hs' = P
             /\ last' = Outcome("refused", "WTA-OP-STEP-FAILED", NoLoss, "release-act")
             /\ UNCHANGED <<store, fix, stash, journal, remote, tracking, selfrem, parent,
                            next, budget>>

\* E2, READ_AND_ACT: any engine run while a release holds the lock stops
\* with STORE-BUSY and changes nothing.
WtaBusy ==
  /\ pend # NoPend /\ LockScope = "READ_AND_ACT" /\ UNCHANGED pend
  /\ Refuse("WTA-STORE-BUSY", "busy")

\* The next engine run, whatever it was asked, first resumes the journal:
\* step 2 is finished only if it is still safe in the state found now
\* (no home uses the store, nothing cannot-say, no perceived loss); else it
\* is rolled back (the store is kept). Either way it warns. Whether the
\* re-judgement is needed: in this model no user step between the two can
\* put work in a store no home is registered in, so finishing blindly
\* would pass too; the engine re-judges anyway, as the catalog says.
WtaResume ==
  /\ journal # NoHome /\ UNCHANGED pend
  /\ LET G      == StoreGone(hs)
         finish == /\ ~\E g \in Homes : Uses(hs[g])
                   /\ CannotSay(G) = ""
                   /\ IsEmpty(PerceivedLoss(G))
     IN Goto(IF finish THEN G ELSE Now, NoHome, "WTA-OP-INTERRUPTED", "resume")

\* @command wta close-out  (prove the home holds nothing unique, delete it)
WtaCloseOut(h) ==
  LET x == hs[h] IN
  /\ Idle /\ Free(h) /\ UNCHANGED pend /\ x.live
  /\ IF WtRefusal(x) # "" THEN Refuse(WtRefusal(x), "close-out")
     ELSE IF x.rec = "none" \/ (x.rec = "corrupt" /\ RecordRead = "ABSENT")
     THEN \* No repository is seen in this home: delete the directory only.
          LET y == [x EXCEPT !.live = FALSE, !.hfiles = {}, !.tfiles = {},
                             !.rec = "none", !.dirty = FALSE,
                             !.alien = "none", !.clone = FALSE,
                             !.wt = IF x.wt = "none" THEN "none" ELSE "gone"]
              T == InStore([hs EXCEPT ![h] = y])
          IN Gated(T, T, "close-out")
     ELSE LET R == ReleasePost(h)
              G == [R EXCEPT !.hs[h].live = FALSE, !.hs[h].hfiles = {},
                             !.hs[h].alien = "none", !.hs[h].clone = FALSE]
          IN Gated(G, WithSiblingPrune(G), "close-out")

-----------------------------------------------------------------------------
(* Environment: what users and git do outside the engine. Bounded by       *)
(* UserBudget. None of these is judged by NoSilentLoss.                    *)

UserStep(H) ==
  /\ budget > 0
  /\ budget' = budget - 1
  /\ hs' = H
  /\ last' = Outcome("user", "", NoLoss, "user")
  /\ UNCHANGED <<journal, pend>>

Fresh == next
CanCommit(x) == store /\ x.live /\ x.reg /\ x.wt \in {"here", "moved"}
                /\ Head(x) # NoCommit /\ "main" \notin x.bad
                /\ next <= MaxCommit

NewCommit(p) ==
  /\ parent' = [parent EXCEPT ![Fresh] = p]
  /\ next' = next + 1

\* commit on HEAD (the home's branch, or a detached HEAD); `commit -a`
\* takes the uncommitted edits with it
UserCommit(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x)
  /\ NewCommit(Head(x))
  /\ UserStep([hs EXCEPT ![h] =
        IF x.detached # NoCommit
        THEN [x EXCEPT !.detached = Fresh, !.hlog = @ \cup {Fresh}, !.dirty = FALSE]
        ELSE [x EXCEPT !.ref = [x.ref EXCEPT !["main"] = Fresh],
                       !.rlog = @ \cup {Fresh}, !.hlog = @ \cup {Fresh},
                       !.dirty = FALSE]])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote>>

\* git checkout --detach && git commit
UserCommitDetached(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ x.detached = NoCommit
  /\ NewCommit(Head(x))
  /\ UserStep([hs EXCEPT ![h].detached = Fresh, ![h].hlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote>>

\* a commit onto the side branch without touching HEAD (plumbing, or
\* another worktree): only side's reflog records it
UserCommitSide(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ "side" \notin x.bad
  /\ NewCommit(x.ref["main"])
  /\ UserStep([hs EXCEPT ![h].ref = [x.ref EXCEPT !["side"] = Fresh],
                         ![h].rlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote>>

\* A2: `git switch -c fix && git commit && git switch -` in h's checkout (or
\* `git switch fix` when another checkout made it): a branch outside every
\* home namespace, in the store. HEAD's reflog records the commit too. fix's
\* own reflog is not modelled: nothing moves fix backwards.
UserCommitOwnBranch(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x)
  /\ NewCommit(IF fix # NoCommit THEN fix ELSE Head(x))
  /\ fix' = Fresh
  /\ UserStep([hs EXCEPT ![h].hlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, tracking, selfrem, stash, remote>>

\* git branch -f side side~1
UserResetSide(h) ==
  LET x == hs[h] IN
  /\ store /\ x.ref["side"] # NoCommit /\ "side" \notin x.bad
  /\ UserStep([hs EXCEPT ![h].ref = [x.ref EXCEPT !["side"] = parent[x.ref["side"]]]])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* edit a tracked file and leave it uncommitted
UserEdit(h) ==
  LET x == hs[h] IN
  /\ x.wt \in {"here", "moved"} /\ ~x.dirty
  /\ UserStep([hs EXCEPT ![h].dirty = TRUE])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* git stash: the edits become a stash commit on the store's one refs/stash
UserStash(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ x.dirty
  /\ NewCommit(Head(x))
  /\ stash' = stash \cup {Fresh}
  /\ UserStep([hs EXCEPT ![h].dirty = FALSE])
  /\ UNCHANGED <<store, tracking, selfrem, fix, remote>>

\* reflogs expire (gc.reflogExpire)
UserExpireReflogs(h) ==
  LET x == hs[h] IN
  /\ store /\ (x.rlog # {} \/ x.hlog # {})
  /\ UserStep([hs EXCEPT ![h].rlog = {}, ![h].hlog = {}])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* chmod 000 .git/refs/heads/home/<h>/<r>, or garbage in the file
UserCorruptRef(h, r) ==
  LET x == hs[h] IN
  /\ store /\ x.ref[r] # NoCommit /\ r \notin x.bad
  /\ UserStep([hs EXCEPT ![h].bad = @ \cup {r}])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* truncate installed/<repo>.json
UserCorruptRecord(h) ==
  /\ hs[h].rec = "ok"
  /\ UserStep([hs EXCEPT ![h].rec = "corrupt"])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

UserDropFile(h, f, where) ==
  LET x == hs[h] IN
  /\ \A g \in Homes : f \notin hs[g].tfiles \cup hs[g].hfiles
  /\ IF where = "tree"
     THEN /\ x.wt \in {"here", "moved"}
          /\ UserStep([hs EXCEPT ![h].tfiles = @ \cup {f}])
     ELSE /\ x.live
          /\ UserStep([hs EXCEPT ![h].hfiles = @ \cup {f}])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* @command (user) mv <home> <elsewhere> -- outside the engine
WtaMove(h) ==
  /\ hs[h].wt = "here"
  /\ UserStep([hs EXCEPT ![h].wt = "moved"])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* rm -rf <checkout>
UserDeleteCheckout(h) ==
  /\ hs[h].wt \in {"here", "moved"}
  /\ UserStep([hs EXCEPT ![h].wt = "gone", ![h].tfiles = {}, ![h].dirty = FALSE])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* E4: `git update-ref refs/remotes/origin/wip HEAD` (or any local write of a
\* remote-tracking ref) on a commit the remote does not have.
UserWriteTrackingRef(h) ==
  LET x == hs[h] IN
  /\ store
  /\ \E c \in NamedTips(x) \ ({NoCommit} \cup Published \cup tracking) :
       tracking' = tracking \cup {c}
  /\ UserStep(hs)
  /\ UNCHANGED <<store, fix, stash, remote, selfrem, parent, next>>

\* R2B-E1: `git remote add mirror <store>` -- a remote at a local path that
\* is the store itself (or anything inside what an operation removes).
UserAddSelfRemote ==
  /\ store /\ ~selfrem
  /\ selfrem' = TRUE
  /\ UserStep(hs)
  /\ UNCHANGED <<store, fix, stash, remote, tracking, parent, next>>

\* E1: `mv outside/wt <home>/wt` (a worktree registered at another path), or
\* `git clone --separate-git-dir`, into the home, and work left in it
\* (an untracked file, an edit). The store has no registration for it here.
UserMoveInCheckout(h) ==
  /\ hs[h].live /\ hs[h].alien = "none"
  /\ UserStep([hs EXCEPT ![h].alien = "dir"])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* R2B-E3: a repo cloned at a gitlink path inside the checkout (no
\* .gitmodules, or a submodule never `init`ed), with a private branch.
UserNestGitlink(h) ==
  /\ hs[h].live /\ hs[h].alien = "none" /\ hs[h].wt = "here" /\ hs[h].reg
  /\ UserStep([hs EXCEPT ![h].alien = "gitlink"])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* E3: `git clone <url> <checkout>` where h's deleted checkout was: a full
\* clone at a registered path. (Only at a path still registered: a clone at
\* an unregistered path is plain adopt, which has no registration to drop.)
UserReclone(h) ==
  LET x == hs[h] IN
  /\ x.live /\ x.wt = "gone" /\ x.reg /\ ~x.clone
  /\ UserStep([hs EXCEPT ![h].clone = TRUE])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

\* git worktree lock
UserLock(h) ==
  /\ hs[h].reg /\ ~hs[h].locked
  /\ UserStep([hs EXCEPT ![h].locked = TRUE])
  /\ UNCHANGED <<store, tracking, selfrem, fix, stash, remote, parent, next>>

-----------------------------------------------------------------------------

Init ==
  /\ hs = [h \in Homes |->
             [live |-> TRUE, rec |-> "none", base |-> NoCommit, wt |-> "none",
              reg |-> FALSE, locked |-> FALSE,
              ref |-> [r \in Refs |-> NoCommit], bad |-> {}, rlog |-> {},
              detached |-> NoCommit, hlog |-> {}, dirty |-> FALSE,
              tfiles |-> {}, hfiles |-> {}, alien |-> "none", clone |-> FALSE]]
  /\ store = TRUE
  /\ fix = NoCommit
  /\ stash = {}
  /\ journal = NoHome
  /\ pend = NoPend
  /\ remote = {TipB}
  /\ tracking = {}
  /\ selfrem = FALSE
  /\ parent = [c \in Commits |-> IF c = TipB THEN PinA ELSE NoCommit]
  /\ next = 3
  /\ budget = UserBudget
  /\ last = Outcome("init", "", NoLoss, "init")

EngineNext ==
  \/ \E h \in Homes :
       \/ WtaAdd(h) \/ WtaRemove(h) \/ WtaPrune(h) \/ WtaAdopt(h)
       \/ WtaAdoptClone(h)
       \/ WtaSyncPlain(h) \/ WtaSyncPin(h) \/ WtaPublish(h)
       \/ WtaReleaseRead(h) \/ WtaReleaseAct(h) \/ WtaReleaseActInterrupted(h)
       \/ WtaReleaseActFails(h)
       \/ WtaCloseOut(h)
  \/ WtaPruneAll
  \/ WtaResume
  \/ WtaBusy

UserNext ==
  \E h \in Homes :
    \/ UserCommit(h) \/ UserCommitDetached(h) \/ UserCommitSide(h)
    \/ UserCommitOwnBranch(h)
    \/ UserResetSide(h) \/ UserEdit(h) \/ UserStash(h) \/ UserExpireReflogs(h)
    \/ \E r \in Refs : UserCorruptRef(h, r)
    \/ UserCorruptRecord(h)
    \/ \E f \in Files, w \in {"tree", "home"} : UserDropFile(h, f, w)
    \/ WtaMove(h) \/ UserDeleteCheckout(h) \/ UserLock(h)
    \/ UserWriteTrackingRef(h) \/ UserMoveInCheckout(h) \/ UserReclone(h)
    \/ UserNestGitlink(h)
  \/ UserAddSelfRemote

Next == EngineNext \/ UserNext

Spec == Init /\ [][Next]_vars

\* Homes are interchangeable: every action quantifies over them alike.
HomeSymmetry == Permutations(Homes)

-----------------------------------------------------------------------------
(* Invariants.                                                             *)

TypeOK ==
  /\ hs \in [Homes -> HomeState]
  /\ store \in BOOLEAN
  /\ fix \in CommitOrNone
  /\ stash \subseteq Commits
  /\ journal \in Homes \cup {NoHome}
  /\ pend \in {NoPend} \cup [home: Homes, keep: BOOLEAN]
  /\ remote \subseteq Commits
  /\ tracking \subseteq Commits
  /\ selfrem \in BOOLEAN
  /\ parent \in [Commits -> CommitOrNone]
  /\ next \in 3..(MaxCommit + 1)
  /\ budget \in 0..UserBudget
  /\ last.outcome \in {"init", "ok", "refused", "user", "read"}

\* @invariant -- the property this module exists for. A resumed operation
\* (WtaResume) is an "ok" step too: finishing an interrupted release must
\* lose nothing either.
NoSilentLoss ==
  last.outcome = "ok" => IsEmpty(last.lost)

\* @invariant -- every refusal names a catalog case.
EveryRefusalNamesACase ==
  last.outcome = "refused" => last.case \in Cases

\* @invariant -- the engine's baseline only ever names published work.
TheBaselineIsPublished ==
  \A h \in Homes : hs[h].rec = "ok" /\ hs[h].base # NoCommit
                   => hs[h].base \in Published

\* @invariant -- OperationsAreAtomic (wta/catalog/cases.yaml `invariants:`),
\* the state half: an interrupted release leaves exactly the state its
\* journal names -- step 1 done (no record, registration or namespace for
\* that home), step 2 (the store) not.
OperationsAreAtomic ==
  journal # NoHome =>
    /\ store
    /\ hs[journal].rec = "none" /\ ~hs[journal].reg
    /\ \A r \in Refs : hs[journal].ref[r] = NoCommit

\* @invariant -- OperationsAreAtomic, the failure half (R2C-E2/E5): a home
\* the engine left registered and recorded on a branch it already dropped
\* (no namespace ref, HEAD not detached) exists only while a journal names
\* it. Without one no command can finish or undo the act.
HalfReleased(x) ==
  /\ x.reg /\ x.rec # "none" /\ x.detached = NoCommit
  /\ \A r \in Refs : x.ref[r] = NoCommit
NoUnjournaledPartialAct ==
  \A h \in Homes : HalfReleased(hs[h]) => journal = h

\* @property -- OperationsAreAtomic, the step half: with a journal pending,
\* the next engine step is the resume, and it clears the journal.
ResumeComesFirst ==
  [][journal # NoHome /\ last'.outcome # "user"
       => journal' = NoHome /\ last'.case = "WTA-OP-INTERRUPTED"]_vars

\* Reach probes, run with -continue against the engine: each must be
\* violated, so the engine reaches every refusal the paths need and a
\* release that removes the store, and is not safe by doing nothing.
Refused(c) == last.outcome = "refused" /\ last.case = c
ProbeNeverRefusesMoved       == ~Refused("WTA-WT-MOVED")
ProbeNeverRefusesUnreadable  == ~Refused("WTA-REF-UNREADABLE")
ProbeNeverRefusesCorrupt     == ~Refused("WTA-REC-UNREADABLE")
ProbeNeverRefusesSyncAhead   == ~Refused("WTA-SYNC-PIN-DISCARDS-COMMITS")
ProbeNeverRefusesFile        == ~(last.outcome = "refused" /\ last.case \in {"WTA-HOME-OPERATOR-FILE", "WTA-WORK-UNTRACKED-FILE"})
ProbeNeverRefusesReflogOnly  == ~Refused("WTA-WORK-REFLOG-ONLY")
ProbeNeverRefusesUnique      == ~(last.outcome = "refused" /\ last.case \in
                                   {"WTA-WORK-STASH", "WTA-WORK-DETACHED-COMMITS", "WTA-WORK-UNPUSHED-BRANCH"})
ProbeTheStoreIsNeverRemoved  == store
\* The hazards the model debt added (step-1 review A2, A3, A4, A7).
ProbeNeverRefusesMissing     == ~Refused("WTA-WT-MISSING")
ProbeNeverRefusesUncommitted == ~Refused("WTA-WORK-UNCOMMITTED")
ProbeNeverRefusesStash       == ~Refused("WTA-WORK-STASH")
\* An unpushed-branch refusal while every namespace ref is published: the
\* commit it protects is fix's.
ProbeNeverRefusesOwnBranch   == ~(Refused("WTA-WORK-UNPUSHED-BRANCH") /\ fix # NoCommit
                                  /\ \A g \in Homes : \A r \in Refs :
                                       hs[g].ref[r] \in Published \cup {NoCommit})
ProbeNeverInterrupted        == journal = NoHome
ProbeNeverResumes            == last.case # "WTA-OP-INTERRUPTED"
\* A6: the engine's remove and named prune each succeed somewhere (needs
\* TrackOp = TRUE).
ProbeRemoveNeverSucceeds     == ~(last.outcome = "ok" /\ last.op = "remove")
ProbePruneNeverSucceeds      == ~(last.outcome = "ok" /\ last.op = "prune")
\* The hazards the step-2 model debt added (review E1-E4). Act and adopt
\* need TrackOp = TRUE.
\* E2: another run meets the held lock; the act, judging again under it,
\* refuses what the read let through (a commit made in the gap).
ProbeNeverBusy               == ~Refused("WTA-STORE-BUSY")
ProbeActNeverRefusesChanged  == ~(Refused("WTA-CHANGED-DURING-OP") /\ last.op = "release-act")
\* E4: an unpushed-branch refusal while every namespace ref is published
\* and fix is unset: the commit it protects is named only by a local
\* refs/remotes ref.
ProbeNeverRefusesTracked     == ~(Refused("WTA-WORK-UNPUSHED-BRANCH") /\ fix = NoCommit
                                  /\ tracking \ Published # {}
                                  /\ \A g \in Homes : \A r \in Refs :
                                       hs[g].ref[r] \in Published \cup {NoCommit})
\* E1: close-out refuses an unregistered checkout in the home.
ProbeNeverRefusesUnaccounted == ~Refused("WTA-WT-UNACCOUNTED")
\* R2B-E3: close-out refuses a repo nested at a gitlink path.
ProbeNeverRefusesNestedRepo  == ~Refused("WTA-WORK-NESTED-REPO")
\* E3: adopt of a clone refuses to drop the registration it would replace.
ProbeAdoptNeverRefuses       == ~(last.outcome = "refused" /\ last.op = "adopt")

=============================================================================
