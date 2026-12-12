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
(* Seven design switches. The first value is the engine; the second is the *)
(* design that shipped and lost work (MAN3, see                            *)
(* results/epic-monorepo-cache/manual-acceptance-3/; for BranchScope,      *)
(* MRC-28's results/epic-monorepo-cache/baseline/wta-pbt/):                *)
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
(*                                                                         *)
(* Case names are ids from wta/catalog/cases.yaml (MRC-26, #515), except  *)
(* the one id in UncatalogedCases below; see README.md.                    *)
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
  TrackOp         \* BOOLEAN: record the operation's name in `last` (probes
                  \* only; FALSE keeps it out of the state space)

ASSUME PruneGuard \in {"CHECKED", "BLIND"}
ASSUME RefRead \in {"STRICT", "SKIP"}
ASSUME RecordRead \in {"STRICT", "ABSENT"}
ASSUME SyncBaseline \in {"PUBLISHED", "HEAD"}
ASSUME CloseOutScope \in {"HOME", "UNITS"}
ASSUME ReflogScope \in {"ALL", "HEAD"}
ASSUME BranchScope \in {"ALL", "NAMESPACE"}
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
           "WTA-OP-INTERRUPTED" }           \* (warning) an interrupted operation was resumed
\* Reached only under RecordRead = "ABSENT" (the shipped MAN3-3 reading):
\* today's code refusing "not installed" over a corrupt record. The catalog
\* has no "unknown unit" refusal yet; MRC-30 adds one or this id goes.
UncatalogedCases == { "WTA-NOT-INSTALLED" }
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
    hfiles: SUBSET Files ]               \* elsewhere in the home

NoLoss == [commits |-> {}, files |-> {}, work |-> {}]

VARIABLES
  hs,       \* [Homes -> HomeState]
  store,    \* the repo store exists
  fix,      \* refs/heads/fix: a branch outside every home namespace
  stash,    \* refs/stash and its reflog: one per store, shared by worktrees
  journal,  \* NoHome, or the home whose release was interrupted after step 1
  remote,   \* commits published (tips; their ancestors are published too)
  parent,   \* commit graph
  next,     \* next fresh commit id
  budget,   \* user steps left
  last      \* outcome of the last step: [outcome, case, lost, op]

vars == <<hs, store, fix, stash, journal, remote, parent, next, budget, last>>

-----------------------------------------------------------------------------
(* Reachability: the truth, which no check sees whole.                     *)

RECURSIVE Anc(_)
Anc(c) == IF c = NoCommit THEN {} ELSE {c} \cup Anc(parent[c])
AncOf(S) == UNION {Anc(c) : c \in S}
Published == AncOf(remote)

\* A state the operations are judged in: the per-home part and the store.
Now == [hs |-> hs, store |-> store, fix |-> fix, stash |-> stash]
\* The same store, homes changed.
InStore(H) == [hs |-> H, store |-> store, fix |-> fix, stash |-> stash]

NamedTips(x) == {x.ref[r] : r \in Refs}
                \cup (IF x.reg THEN {x.detached} ELSE {})
LogTips(x)   == x.rlog \cup (IF x.reg THEN x.hlog ELSE {})
TreeFiles(x) == IF x.wt \in {"here", "moved"} THEN x.tfiles ELSE {}
HomeFiles(x) == IF x.live THEN x.hfiles ELSE {}

NamedIn(S) == Published \cup
  (IF S.store THEN AncOf(UNION {NamedTips(S.hs[g]) : g \in Homes}
                         \cup S.stash \cup {S.fix})
   ELSE {})
HeldIn(S)  == NamedIn(S) \cup
  (IF S.store THEN AncOf(UNION {LogTips(S.hs[g]) : g \in Homes}) ELSE {})
FilesIn(S) == UNION {TreeFiles(S.hs[g]) \cup HomeFiles(S.hs[g]) : g \in Homes}
\* Homes whose checkout holds uncommitted edits.
DirtyIn(S) == {g \in Homes : S.hs[g].dirty /\ S.hs[g].wt \in {"here", "moved"}}

\* What a successful step from Now to T actually lost.
TrueLoss(T) ==
  [commits |-> (HeldIn(Now) \ HeldIn(T)) \cup (NamedIn(Now) \ NamedIn(T)),
   files   |-> FilesIn(Now) \ FilesIn(T),
   work    |-> DirtyIn(Now) \ DirtyIn(T)]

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
\* The store's own tips: the stash always; other branches under ALL.
PStoreTips == stash \cup (IF BranchScope = "ALL" THEN {fix} ELSE {})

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
  [commits |-> (PHeld \ HeldIn(T)) \cup (PNamed \ NamedIn(T)),
   files   |-> PFilesNow \ FilesIn(T),
   work    |-> PDirtyNow \ DirtyIn(T)]

IsEmpty(l) == l.commits = {} /\ l.files = {} /\ l.work = {}

PTreeFilesNow == UNION {PTree(hs[g]) : g \in Homes}
PStashHeld    == IF store THEN AncOf(stash) ELSE {}
PDetachedHeld == AncOf(UNION {IF Sees(hs[g]) /\ hs[g].reg THEN {hs[g].detached} ELSE {}
                              : g \in Homes})

\* The catalog case a perceived loss names. A commit held several ways names
\* the first that applies: stash, then detached HEAD, then a branch.
CaseFor(l) ==
  IF l.files \cap PTreeFilesNow # {} THEN "WTA-WORK-UNTRACKED-FILE"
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

Refuse(c, op) ==
  /\ last' = Outcome("refused", c, NoLoss, op)
  /\ UNCHANGED <<hs, store, fix, stash, journal, remote, parent, next, budget>>

\* Move to T, leaving journal j; c is "" or a warning case.
Goto(T, j, c, op) ==
  /\ hs' = T.hs /\ store' = T.store /\ fix' = T.fix /\ stash' = T.stash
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

\* No interrupted operation is pending: an engine run with one pending
\* resumes it first (WtaResume) and only then does what it was asked.
Idle == journal = NoHome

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

\* The store removed: every namespace, registration, branch and the stash.
StoreGone(H) == [hs |-> [g \in Homes |-> Wiped(H[g])], store |-> FALSE,
                 fix |-> NoCommit, stash |-> {}]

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
  /\ Idle
  /\ x.live /\ SeenFromHome(x) \in {"none", "missing"} /\ ~x.reg
  /\ IF x.rec = "corrupt" THEN Refuse("WTA-REC-UNREADABLE", "add")   \* MRC-25 R2
     ELSE LET y == [x EXCEPT !.wt = "here", !.reg = TRUE, !.locked = FALSE,
                     !.ref = [x.ref EXCEPT !["main"] =
                                IF @ = NoCommit \/ ~store THEN TipB ELSE @],
                     !.detached = NoCommit, !.hlog = {}, !.tfiles = {},
                     !.dirty = FALSE, !.rec = "ok",
                     !.base = IF x.rec = "none" THEN TipB ELSE x.base]
              T == [hs |-> [hs EXCEPT ![h] = y], store |-> TRUE,
                    fix |-> fix, stash |-> stash]
          IN Gated(T, T, "add")

\* @command wta remove  (the checkout only; the namespace stays)
WtaRemove(h) ==
  LET x == hs[h] IN
  /\ Idle /\ store /\ x.live /\ x.reg /\ x.wt # "none"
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
  /\ Idle /\ store /\ Stale(hs) # {}
  /\ Refuse("WTA-WT-MISSING", "prune")

\* @command wta prune <home>  (the agent decided it is gone for good, the
\* remedy WTA-WT-MISSING prints). Still checked: the registration's HEAD and
\* HEAD reflog are read from the store. If the checkout had in fact moved,
\* its directory and files survive and it is orphaned (WTA-WT-ORPHANED,
\* stranded-work, recoverable with WtaAdopt), not lost.
WtaPrune(h) ==
  LET x == hs[h] IN
  /\ Idle /\ store /\ x.reg /\ SeenFromStore(x) = "missing"
  /\ IF x.locked THEN Refuse("WTA-WT-LOCKED", "prune")
     ELSE LET T == InStore([hs EXCEPT ![h] = [x EXCEPT !.reg = FALSE,
                                     !.detached = NoCommit, !.hlog = {}]])
          IN Gated(T, T, "prune")

\* @command wta adopt  (git worktree repair, run from the moved home)
WtaAdopt(h) ==
  LET x == hs[h] IN
  /\ Idle /\ store /\ x.live /\ SeenFromHome(x) = "moved" /\ x.ref["main"] # NoCommit
  /\ Apply(InStore([hs EXCEPT ![h].wt = "here", ![h].reg = TRUE]), "adopt")

\* @command wta sync  (plain: nothing new upstream, "already current")
WtaSyncPlain(h) ==
  LET x == hs[h] IN
  /\ Idle /\ store /\ x.live /\ x.wt = "here" /\ x.reg /\ x.rec # "none"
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
  /\ Idle /\ store /\ x.live /\ x.wt = "here" /\ x.reg /\ x.rec # "none"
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
  /\ Idle /\ store /\ x.live /\ x.ref["main"] # NoCommit /\ "main" \notin x.bad
  /\ x.ref["main"] \notin Published
  /\ remote' = remote \cup {x.ref["main"]}
  /\ hs' = IF x.rec = "ok" THEN [hs EXCEPT ![h].base = x.ref["main"]] ELSE hs
  /\ last' = Outcome("ok", "", NoLoss, "publish")
  /\ UNCHANGED <<store, fix, stash, journal, parent, next, budget>>

\* @command wta release  (uninstall / repo release)
\* Judged whole; applied whole, or (WtaReleaseInterrupted) step 1 only.
WtaRelease(h) ==
  LET x == hs[h] IN
  /\ Idle /\ store /\ x.live /\ x.rec # "none"
  /\ IF ReleaseRefusal(x) # "" THEN Refuse(ReleaseRefusal(x), "release")
     ELSE LET G == ReleasePost(h) IN Gated(G, WithSiblingPrune(G), "release")

\* The same release, killed after step 1 when there is a step 2: worktree,
\* namespace and record gone, store kept, journal written.
WtaReleaseInterrupted(h) ==
  LET x == hs[h] IN
  /\ Idle /\ store /\ x.live /\ x.rec # "none"
  /\ ReleaseRefusal(x) = "" /\ ~KeepsStore(h)
  /\ GatedTo(ReleasePost(h), WithSiblingPrune(InStore(ReleaseStep1(h))), h,
             "release")

\* The next engine run, whatever it was asked, first resumes the journal:
\* step 2 is finished only if it is still safe in the state found now
\* (no home uses the store, nothing cannot-say, no perceived loss); else it
\* is rolled back (the store is kept). Either way it warns. Whether the
\* re-judgement is needed: in this model no user step between the two can
\* put work in a store no home is registered in, so finishing blindly
\* would pass too; the engine re-judges anyway, as the catalog says.
WtaResume ==
  /\ journal # NoHome
  /\ LET G      == StoreGone(hs)
         finish == /\ ~\E g \in Homes : Uses(hs[g])
                   /\ CannotSay(G) = ""
                   /\ IsEmpty(PerceivedLoss(G))
     IN Goto(IF finish THEN G ELSE Now, NoHome, "WTA-OP-INTERRUPTED", "resume")

\* @command wta close-out  (prove the home holds nothing unique, delete it)
WtaCloseOut(h) ==
  LET x == hs[h] IN
  /\ Idle /\ x.live
  /\ IF WtRefusal(x) # "" THEN Refuse(WtRefusal(x), "close-out")
     ELSE IF x.rec = "none" \/ (x.rec = "corrupt" /\ RecordRead = "ABSENT")
     THEN \* No repository is seen in this home: delete the directory only.
          LET y == [x EXCEPT !.live = FALSE, !.hfiles = {}, !.tfiles = {},
                             !.rec = "none", !.dirty = FALSE,
                             !.wt = IF x.wt = "none" THEN "none" ELSE "gone"]
              T == InStore([hs EXCEPT ![h] = y])
          IN Gated(T, T, "close-out")
     ELSE LET R == ReleasePost(h)
              G == [R EXCEPT !.hs[h].live = FALSE, !.hs[h].hfiles = {}]
          IN Gated(G, WithSiblingPrune(G), "close-out")

-----------------------------------------------------------------------------
(* Environment: what users and git do outside the engine. Bounded by       *)
(* UserBudget. None of these is judged by NoSilentLoss.                    *)

UserStep(H) ==
  /\ budget > 0
  /\ budget' = budget - 1
  /\ hs' = H
  /\ last' = Outcome("user", "", NoLoss, "user")
  /\ UNCHANGED journal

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
  /\ UNCHANGED <<store, fix, stash, remote>>

\* git checkout --detach && git commit
UserCommitDetached(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ x.detached = NoCommit
  /\ NewCommit(Head(x))
  /\ UserStep([hs EXCEPT ![h].detached = Fresh, ![h].hlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, fix, stash, remote>>

\* a commit onto the side branch without touching HEAD (plumbing, or
\* another worktree): only side's reflog records it
UserCommitSide(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ "side" \notin x.bad
  /\ NewCommit(x.ref["main"])
  /\ UserStep([hs EXCEPT ![h].ref = [x.ref EXCEPT !["side"] = Fresh],
                         ![h].rlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, fix, stash, remote>>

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
  /\ UNCHANGED <<store, stash, remote>>

\* git branch -f side side~1
UserResetSide(h) ==
  LET x == hs[h] IN
  /\ store /\ x.ref["side"] # NoCommit /\ "side" \notin x.bad
  /\ UserStep([hs EXCEPT ![h].ref = [x.ref EXCEPT !["side"] = parent[x.ref["side"]]]])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* edit a tracked file and leave it uncommitted
UserEdit(h) ==
  LET x == hs[h] IN
  /\ x.wt \in {"here", "moved"} /\ ~x.dirty
  /\ UserStep([hs EXCEPT ![h].dirty = TRUE])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* git stash: the edits become a stash commit on the store's one refs/stash
UserStash(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ x.dirty
  /\ NewCommit(Head(x))
  /\ stash' = stash \cup {Fresh}
  /\ UserStep([hs EXCEPT ![h].dirty = FALSE])
  /\ UNCHANGED <<store, fix, remote>>

\* reflogs expire (gc.reflogExpire)
UserExpireReflogs(h) ==
  LET x == hs[h] IN
  /\ store /\ (x.rlog # {} \/ x.hlog # {})
  /\ UserStep([hs EXCEPT ![h].rlog = {}, ![h].hlog = {}])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* chmod 000 .git/refs/heads/home/<h>/<r>, or garbage in the file
UserCorruptRef(h, r) ==
  LET x == hs[h] IN
  /\ store /\ x.ref[r] # NoCommit /\ r \notin x.bad
  /\ UserStep([hs EXCEPT ![h].bad = @ \cup {r}])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* truncate installed/<repo>.json
UserCorruptRecord(h) ==
  /\ hs[h].rec = "ok"
  /\ UserStep([hs EXCEPT ![h].rec = "corrupt"])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

UserDropFile(h, f, where) ==
  LET x == hs[h] IN
  /\ \A g \in Homes : f \notin hs[g].tfiles \cup hs[g].hfiles
  /\ IF where = "tree"
     THEN /\ x.wt \in {"here", "moved"}
          /\ UserStep([hs EXCEPT ![h].tfiles = @ \cup {f}])
     ELSE /\ x.live
          /\ UserStep([hs EXCEPT ![h].hfiles = @ \cup {f}])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* @command (user) mv <home> <elsewhere> -- outside the engine
WtaMove(h) ==
  /\ hs[h].wt = "here"
  /\ UserStep([hs EXCEPT ![h].wt = "moved"])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* rm -rf <checkout>
UserDeleteCheckout(h) ==
  /\ hs[h].wt \in {"here", "moved"}
  /\ UserStep([hs EXCEPT ![h].wt = "gone", ![h].tfiles = {}, ![h].dirty = FALSE])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

\* git worktree lock
UserLock(h) ==
  /\ hs[h].reg /\ ~hs[h].locked
  /\ UserStep([hs EXCEPT ![h].locked = TRUE])
  /\ UNCHANGED <<store, fix, stash, remote, parent, next>>

-----------------------------------------------------------------------------

Init ==
  /\ hs = [h \in Homes |->
             [live |-> TRUE, rec |-> "none", base |-> NoCommit, wt |-> "none",
              reg |-> FALSE, locked |-> FALSE,
              ref |-> [r \in Refs |-> NoCommit], bad |-> {}, rlog |-> {},
              detached |-> NoCommit, hlog |-> {}, dirty |-> FALSE,
              tfiles |-> {}, hfiles |-> {}]]
  /\ store = TRUE
  /\ fix = NoCommit
  /\ stash = {}
  /\ journal = NoHome
  /\ remote = {TipB}
  /\ parent = [c \in Commits |-> IF c = TipB THEN PinA ELSE NoCommit]
  /\ next = 3
  /\ budget = UserBudget
  /\ last = Outcome("init", "", NoLoss, "init")

EngineNext ==
  \/ \E h \in Homes :
       \/ WtaAdd(h) \/ WtaRemove(h) \/ WtaPrune(h) \/ WtaAdopt(h)
       \/ WtaSyncPlain(h) \/ WtaSyncPin(h) \/ WtaPublish(h)
       \/ WtaRelease(h) \/ WtaReleaseInterrupted(h) \/ WtaCloseOut(h)
  \/ WtaPruneAll
  \/ WtaResume

UserNext ==
  \E h \in Homes :
    \/ UserCommit(h) \/ UserCommitDetached(h) \/ UserCommitSide(h)
    \/ UserCommitOwnBranch(h)
    \/ UserResetSide(h) \/ UserEdit(h) \/ UserStash(h) \/ UserExpireReflogs(h)
    \/ \E r \in Refs : UserCorruptRef(h, r)
    \/ UserCorruptRecord(h)
    \/ \E f \in Files, w \in {"tree", "home"} : UserDropFile(h, f, w)
    \/ WtaMove(h) \/ UserDeleteCheckout(h) \/ UserLock(h)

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
  /\ remote \subseteq Commits
  /\ parent \in [Commits -> CommitOrNone]
  /\ next \in 3..(MaxCommit + 1)
  /\ budget \in 0..UserBudget
  /\ last.outcome \in {"init", "ok", "refused", "user"}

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

=============================================================================
