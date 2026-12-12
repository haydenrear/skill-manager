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
(* holds branch reflogs and stashes. A home also holds an install record   *)
(* (readable or corrupt) and untracked operator files, inside the          *)
(* checkout ("tree") or elsewhere in the home ("home", e.g. bin/cli/mytool,*)
(* NOTES.md).                                                              *)
(*                                                                         *)
(* NoSilentLoss: an engine operation that succeeds leaves every commit     *)
(* that was reachable reachable and every operator file that existed on    *)
(* disk; one that cannot promise that refuses, changes nothing, and names  *)
(* a case. Reachable has two strengths and both are kept:                  *)
(*   Named  - an ancestor of a ref, a stash, a worktree HEAD or a commit    *)
(*            already published;                                           *)
(*   Held   - Named, or an ancestor of a reflog entry (git keeps it until   *)
(*            the reflog expires).                                         *)
(* Losing a Held commit destroys it; moving a Named commit to Held-only is *)
(* also a loss (it now expires silently). That second clause is MAN3-4.    *)
(*                                                                         *)
(* Six design switches. The first value is the engine; the second is the   *)
(* design that shipped and lost work in the third manual pass (MAN3, see   *)
(* results/epic-monorepo-cache/manual-acceptance-3/):                      *)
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
  ReflogScope     \* "ALL"     | "HEAD"

ASSUME PruneGuard \in {"CHECKED", "BLIND"}
ASSUME RefRead \in {"STRICT", "SKIP"}
ASSUME RecordRead \in {"STRICT", "ABSENT"}
ASSUME SyncBaseline \in {"PUBLISHED", "HEAD"}
ASSUME CloseOutScope \in {"HOME", "UNITS"}
ASSUME ReflogScope \in {"ALL", "HEAD"}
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
  \* moved: a user moved the directory (it exists, elsewhere)
  \* gone : a user deleted the directory
NoHome   == "-"

\* Every refusal an engine operation can give: ids from wta/catalog/cases.yaml
\* (reconciled at the step-1 review, 2026-12-12), plus UncatalogedCases.
CatalogCases ==
         { "WTA-WT-LOCKED",                 \* the worktree is locked
           "WTA-WT-MOVED",                  \* a registered checkout is not where git says
           "WTA-REF-UNREADABLE",            \* a ref the operation would drop cannot be read
           "WTA-REC-UNREADABLE",            \* an install record cannot be parsed
           "WTA-WORK-STASH",                \* a stash entry only this would drop
           "WTA-WORK-DETACHED-COMMITS",     \* a detached HEAD's commits only this would drop
           "WTA-WORK-UNPUSHED-BRANCH",      \* a branch's commits only this would drop
           "WTA-WORK-REFLOG-ONLY",          \* a commit held only by a reflog
           "WTA-WORK-UNTRACKED-FILE",       \* an untracked file inside a checkout
           "WTA-HOME-OPERATOR-FILE",        \* a file elsewhere in the home
           "WTA-SYNC-PIN-DISCARDS-COMMITS" }  \* HEAD carries commits past the baseline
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
    stash: SUBSET Commits,
    tfiles: SUBSET Files,                \* untracked, inside the checkout
    hfiles: SUBSET Files ]               \* elsewhere in the home

NoLoss == [commits |-> {}, files |-> {}]

VARIABLES
  hs,       \* [Homes -> HomeState]
  store,    \* the repo store exists
  remote,   \* commits published (tips; their ancestors are published too)
  parent,   \* commit graph
  next,     \* next fresh commit id
  budget,   \* user steps left
  last      \* outcome of the last step: [outcome, case, lost]

vars == <<hs, store, remote, parent, next, budget, last>>

-----------------------------------------------------------------------------
(* Reachability: the truth, which no check sees whole.                     *)

RECURSIVE Anc(_)
Anc(c) == IF c = NoCommit THEN {} ELSE {c} \cup Anc(parent[c])
AncOf(S) == UNION {Anc(c) : c \in S}
Published == AncOf(remote)

\* A state the operations are judged in: the per-home part and the store.
Now == [hs |-> hs, store |-> store]

NamedTips(x) == {x.ref[r] : r \in Refs} \cup x.stash
                \cup (IF x.reg THEN {x.detached} ELSE {})
LogTips(x)   == x.rlog \cup (IF x.reg THEN x.hlog ELSE {})
TreeFiles(x) == IF x.wt \in {"here", "moved"} THEN x.tfiles ELSE {}
HomeFiles(x) == IF x.live THEN x.hfiles ELSE {}

NamedIn(S) == Published \cup
  (IF S.store THEN AncOf(UNION {NamedTips(S.hs[g]) : g \in Homes}) ELSE {})
HeldIn(S)  == NamedIn(S) \cup
  (IF S.store THEN AncOf(UNION {LogTips(S.hs[g]) : g \in Homes}) ELSE {})
FilesIn(S) == UNION {TreeFiles(S.hs[g]) \cup HomeFiles(S.hs[g]) : g \in Homes}

\* What a successful step from Now to T actually lost.
TrueLoss(T) ==
  [commits |-> (HeldIn(Now) \ HeldIn(T)) \cup (NamedIn(Now) \ NamedIn(T)),
   files   |-> FilesIn(Now) \ FilesIn(T)]

-----------------------------------------------------------------------------
(* Perception: what the safety check reads, under the design switches.     *)

\* An unparseable record read as absent hides the home's checkout.
Sees(x) == RecordRead = "STRICT" \/ x.rec # "corrupt"

PNamedTips(x) ==
  IF ~Sees(x) THEN {}
  ELSE {x.ref[r] : r \in Refs \ x.bad} \cup x.stash
       \cup (IF x.reg THEN {x.detached} ELSE {})
PLogTips(x) ==
  IF ~Sees(x) THEN {}
  ELSE (IF ReflogScope = "ALL" THEN x.rlog ELSE {})
       \cup (IF x.reg THEN x.hlog ELSE {})
PFiles(x) ==
  (IF Sees(x) THEN TreeFiles(x) ELSE {})
  \cup (IF CloseOutScope = "HOME" THEN HomeFiles(x) ELSE {})

PNamed == Published \cup
  (IF store THEN AncOf(UNION {PNamedTips(hs[g]) : g \in Homes}) ELSE {})
PHeld  == PNamed \cup
  (IF store THEN AncOf(UNION {PLogTips(hs[g]) : g \in Homes}) ELSE {})
PFilesNow == UNION {PFiles(hs[g]) : g \in Homes}

\* What the check believes a step to T would lose.
PerceivedLoss(T) ==
  [commits |-> (PHeld \ HeldIn(T)) \cup (PNamed \ NamedIn(T)),
   files   |-> PFilesNow \ FilesIn(T)]

IsEmpty(l) == l.commits = {} /\ l.files = {}

PTreeFilesNow == UNION {IF Sees(hs[g]) THEN TreeFiles(hs[g]) ELSE {} : g \in Homes}
PStashHeld    == AncOf(UNION {IF Sees(hs[g]) THEN hs[g].stash ELSE {} : g \in Homes})
PDetachedHeld == AncOf(UNION {IF Sees(hs[g]) /\ hs[g].reg THEN {hs[g].detached} ELSE {}
                              : g \in Homes})

\* The catalog case a perceived loss names. A commit held several ways names
\* the first that applies: stash, then detached HEAD, then a branch.
CaseFor(l) ==
  IF l.files \cap PTreeFilesNow # {} THEN "WTA-WORK-UNTRACKED-FILE"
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

Refuse(c) ==
  /\ last' = [outcome |-> "refused", case |-> c, lost |-> NoLoss]
  /\ UNCHANGED <<hs, store, remote, parent, next, budget>>

Apply(T) ==
  /\ hs' = T.hs
  /\ store' = T.store
  /\ last' = [outcome |-> "ok", case |-> "", lost |-> TrueLoss(T)]
  /\ UNCHANGED <<remote, parent, next, budget>>

\* Judge the step to G (what the check is shown), then apply T. They differ
\* only where the shipped design did something its check never looked at.
Gated(G, T) ==
  LET cs == CannotSay(G)
      pl == PerceivedLoss(G)
  IN IF cs # "" THEN Refuse(cs)
     ELSE IF ~IsEmpty(pl) THEN Refuse(CaseFor(pl))
     ELSE Apply(T)

\* `git worktree prune`: drop every unlocked registration whose directory
\* is not where git recorded it. Drops that worktree's HEAD and HEAD reflog.
Stale(H) == {g \in Homes : H[g].reg /\ H[g].wt \in {"moved", "gone"}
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
  ELSE \/ x.rec # "none" \/ x.reg \/ x.stash # {}
       \/ \E r \in Refs : x.ref[r] # NoCommit

Wiped(x) == [x EXCEPT !.reg = FALSE, !.locked = FALSE,
                      !.ref = [r \in Refs |-> NoCommit], !.bad = {},
                      !.rlog = {}, !.detached = NoCommit, !.hlog = {},
                      !.stash = {}]

\* Home h gives up the repository: its worktree, its namespace, its record;
\* the store too when no other home uses it.
ReleasePost(h) ==
  LET x   == hs[h]
      own == [Wiped(x) EXCEPT !.rec = "none", !.base = NoCommit,
                              !.wt = "none", !.tfiles = {}]
      H1  == [hs EXCEPT ![h] = own]
      keep == \E g \in Homes \ {h} : Uses(hs[g])
  IN IF keep THEN [hs |-> H1, store |-> store]
     ELSE [hs |-> [g \in Homes |-> Wiped(H1[g])], store |-> FALSE]

Head(x) == IF x.detached # NoCommit THEN x.detached ELSE x.ref["main"]

-----------------------------------------------------------------------------
(* Engine operations.                                                      *)

\* @command wta add
WtaAdd(h) ==
  LET x == hs[h] IN
  /\ x.live /\ x.wt \in {"none", "gone"} /\ ~x.reg
  /\ IF x.rec = "corrupt" THEN Refuse("WTA-REC-UNREADABLE")   \* MRC-25 R2
     ELSE LET y == [x EXCEPT !.wt = "here", !.reg = TRUE, !.locked = FALSE,
                     !.ref = [x.ref EXCEPT !["main"] =
                                IF @ = NoCommit \/ ~store THEN TipB ELSE @],
                     !.detached = NoCommit, !.hlog = {}, !.tfiles = {},
                     !.rec = "ok",
                     !.base = IF x.rec = "none" THEN TipB ELSE x.base]
              T == [hs |-> [hs EXCEPT ![h] = y], store |-> TRUE]
          IN Gated(T, T)

\* @command wta remove  (the checkout only; the namespace stays)
WtaRemove(h) ==
  LET x == hs[h] IN
  /\ store /\ x.live /\ x.reg /\ x.wt # "none"
  /\ IF x.rec = "corrupt" /\ RecordRead = "ABSENT" THEN Refuse("WTA-NOT-INSTALLED")
     ELSE IF x.wt = "moved" THEN Refuse("WTA-WT-MOVED")
     ELSE IF x.locked THEN Refuse("WTA-WT-LOCKED")
     ELSE LET y == [x EXCEPT !.wt = "none", !.reg = FALSE,
                             !.detached = NoCommit, !.hlog = {}, !.tfiles = {}]
              G == [hs |-> [hs EXCEPT ![h] = y], store |-> store]
          IN Gated(G, WithSiblingPrune(G))

\* @command wta prune
WtaPrune ==
  /\ store /\ Stale(hs) # {}
  /\ LET T == [hs |-> PruneStale(hs), store |-> store] IN
     \* The engine's prune is always checked. MAN3-2 is the BLIND prune a
     \* sibling remove ran (WithSiblingPrune), so _regression_siblingprune
     \* can only fail through that path (step-1 review, 2026-12-12).
     IF \E g \in Stale(hs) : hs[g].wt = "moved"
          THEN Refuse("WTA-WT-MOVED")
          ELSE Gated(T, T)

\* @command wta adopt  (git worktree repair at the checkout's new place)
WtaAdopt(h) ==
  LET x == hs[h] IN
  /\ store /\ x.live /\ x.wt = "moved" /\ x.ref["main"] # NoCommit
  /\ Apply([hs |-> [hs EXCEPT ![h].wt = "here", ![h].reg = TRUE],
            store |-> store])

\* @command wta sync  (plain: nothing new upstream, "already current")
WtaSyncPlain(h) ==
  LET x == hs[h] IN
  /\ store /\ x.live /\ x.wt = "here" /\ x.reg /\ x.rec # "none"
  /\ x.detached = NoCommit /\ "main" \notin x.bad
  /\ IF x.rec = "corrupt"
     THEN Refuse(IF RecordRead = "STRICT" THEN "WTA-REC-UNREADABLE"
                 ELSE "WTA-NOT-INSTALLED")
     ELSE LET hd == x.ref["main"]
              nb == IF SyncBaseline = "HEAD" \/ hd \in Published
                    THEN hd ELSE x.base                          \* MAN3-4
              T  == [hs |-> [hs EXCEPT ![h].base = nb], store |-> store]
          IN Gated(T, T)

\* @command wta sync --to <pin>
\* Both designs decide this from the record's baseline alone: HEAD must
\* carry nothing past it. What differs is what the baseline can be.
WtaSyncPin(h) ==
  LET x == hs[h] IN
  /\ store /\ x.live /\ x.wt = "here" /\ x.reg /\ x.rec # "none"
  /\ x.detached = NoCommit /\ "main" \notin x.bad
  /\ x.ref["main"] # PinA
  /\ IF x.rec = "corrupt"
     THEN Refuse(IF RecordRead = "STRICT" THEN "WTA-REC-UNREADABLE"
                 ELSE "WTA-NOT-INSTALLED")
     ELSE IF x.ref["main"] \notin Anc(x.base) THEN Refuse("WTA-SYNC-PIN-DISCARDS-COMMITS")
     ELSE LET hd == x.ref["main"]
              y  == [x EXCEPT !.ref = [x.ref EXCEPT !["main"] = PinA],
                              !.rlog = @ \cup {hd}, !.hlog = @ \cup {hd},
                              !.base = PinA]
          IN Apply([hs |-> [hs EXCEPT ![h] = y], store |-> store])

\* @command wta publish  (push the home's branch)
WtaPublish(h) ==
  LET x == hs[h] IN
  /\ store /\ x.live /\ x.ref["main"] # NoCommit /\ "main" \notin x.bad
  /\ x.ref["main"] \notin Published
  /\ remote' = remote \cup {x.ref["main"]}
  /\ hs' = IF x.rec = "ok" THEN [hs EXCEPT ![h].base = x.ref["main"]] ELSE hs
  /\ last' = [outcome |-> "ok", case |-> "", lost |-> NoLoss]
  /\ UNCHANGED <<store, parent, next, budget>>

\* @command wta release  (uninstall / repo release)
WtaRelease(h) ==
  LET x == hs[h] IN
  /\ store /\ x.live /\ x.rec # "none"
  /\ IF x.rec = "corrupt" /\ RecordRead = "ABSENT" THEN Refuse("WTA-NOT-INSTALLED")
     ELSE IF x.wt = "moved" THEN Refuse("WTA-WT-MOVED")
     ELSE IF x.locked THEN Refuse("WTA-WT-LOCKED")
     ELSE LET G == ReleasePost(h) IN Gated(G, WithSiblingPrune(G))

\* @command wta close-out  (prove the home holds nothing unique, delete it)
WtaCloseOut(h) ==
  LET x == hs[h] IN
  /\ x.live
  /\ IF x.wt = "moved" THEN Refuse("WTA-WT-MOVED")
     ELSE IF x.locked THEN Refuse("WTA-WT-LOCKED")
     ELSE IF x.rec = "none" \/ (x.rec = "corrupt" /\ RecordRead = "ABSENT")
     THEN \* No repository is seen in this home: delete the directory only.
          LET y == [x EXCEPT !.live = FALSE, !.hfiles = {}, !.tfiles = {},
                             !.rec = "none",
                             !.wt = IF x.wt = "none" THEN "none" ELSE "gone"]
              T == [hs |-> [hs EXCEPT ![h] = y], store |-> store]
          IN Gated(T, T)
     ELSE LET R == ReleasePost(h)
              G == [R EXCEPT !.hs[h].live = FALSE, !.hs[h].hfiles = {}]
          IN Gated(G, WithSiblingPrune(G))

-----------------------------------------------------------------------------
(* Environment: what users and git do outside the engine. Bounded by       *)
(* UserBudget. None of these is judged by NoSilentLoss.                    *)

UserStep(H) ==
  /\ budget > 0
  /\ budget' = budget - 1
  /\ hs' = H
  /\ last' = [outcome |-> "user", case |-> "", lost |-> NoLoss]

Fresh == next
CanCommit(x) == store /\ x.live /\ x.reg /\ x.wt \in {"here", "moved"}
                /\ Head(x) # NoCommit /\ "main" \notin x.bad
                /\ next <= MaxCommit

NewCommit(p) ==
  /\ parent' = [parent EXCEPT ![Fresh] = p]
  /\ next' = next + 1

\* commit on HEAD (the home's branch, or a detached HEAD)
UserCommit(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x)
  /\ NewCommit(Head(x))
  /\ UserStep([hs EXCEPT ![h] =
        IF x.detached # NoCommit
        THEN [x EXCEPT !.detached = Fresh, !.hlog = @ \cup {Fresh}]
        ELSE [x EXCEPT !.ref = [x.ref EXCEPT !["main"] = Fresh],
                       !.rlog = @ \cup {Fresh}, !.hlog = @ \cup {Fresh}]])
  /\ UNCHANGED <<store, remote>>

\* git checkout --detach && git commit
UserCommitDetached(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ x.detached = NoCommit
  /\ NewCommit(Head(x))
  /\ UserStep([hs EXCEPT ![h].detached = Fresh, ![h].hlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, remote>>

\* a commit onto the side branch without touching HEAD (plumbing, or
\* another worktree): only side's reflog records it
UserCommitSide(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x) /\ "side" \notin x.bad
  /\ NewCommit(x.ref["main"])
  /\ UserStep([hs EXCEPT ![h].ref = [x.ref EXCEPT !["side"] = Fresh],
                         ![h].rlog = @ \cup {Fresh}])
  /\ UNCHANGED <<store, remote>>

\* git branch -f side side~1
UserResetSide(h) ==
  LET x == hs[h] IN
  /\ store /\ x.ref["side"] # NoCommit /\ "side" \notin x.bad
  /\ UserStep([hs EXCEPT ![h].ref = [x.ref EXCEPT !["side"] = parent[x.ref["side"]]]])
  /\ UNCHANGED <<store, remote, parent, next>>

\* git stash
UserStash(h) ==
  LET x == hs[h] IN
  /\ CanCommit(x)
  /\ NewCommit(Head(x))
  /\ UserStep([hs EXCEPT ![h].stash = @ \cup {Fresh}])
  /\ UNCHANGED <<store, remote>>

\* reflogs expire (gc.reflogExpire)
UserExpireReflogs(h) ==
  LET x == hs[h] IN
  /\ store /\ (x.rlog # {} \/ x.hlog # {})
  /\ UserStep([hs EXCEPT ![h].rlog = {}, ![h].hlog = {}])
  /\ UNCHANGED <<store, remote, parent, next>>

\* chmod 000 .git/refs/heads/home/<h>/<r>, or garbage in the file
UserCorruptRef(h, r) ==
  LET x == hs[h] IN
  /\ store /\ x.ref[r] # NoCommit /\ r \notin x.bad
  /\ UserStep([hs EXCEPT ![h].bad = @ \cup {r}])
  /\ UNCHANGED <<store, remote, parent, next>>

\* truncate installed/<repo>.json
UserCorruptRecord(h) ==
  /\ hs[h].rec = "ok"
  /\ UserStep([hs EXCEPT ![h].rec = "corrupt"])
  /\ UNCHANGED <<store, remote, parent, next>>

UserDropFile(h, f, where) ==
  LET x == hs[h] IN
  /\ \A g \in Homes : f \notin hs[g].tfiles \cup hs[g].hfiles
  /\ IF where = "tree"
     THEN /\ x.wt \in {"here", "moved"}
          /\ UserStep([hs EXCEPT ![h].tfiles = @ \cup {f}])
     ELSE /\ x.live
          /\ UserStep([hs EXCEPT ![h].hfiles = @ \cup {f}])
  /\ UNCHANGED <<store, remote, parent, next>>

\* @command (user) mv <checkout> <elsewhere> -- outside the engine
WtaMove(h) ==
  /\ hs[h].wt = "here"
  /\ UserStep([hs EXCEPT ![h].wt = "moved"])
  /\ UNCHANGED <<store, remote, parent, next>>

\* rm -rf <checkout>
UserDeleteCheckout(h) ==
  /\ hs[h].wt \in {"here", "moved"}
  /\ UserStep([hs EXCEPT ![h].wt = "gone", ![h].tfiles = {}])
  /\ UNCHANGED <<store, remote, parent, next>>

\* git worktree lock
UserLock(h) ==
  /\ hs[h].reg /\ ~hs[h].locked
  /\ UserStep([hs EXCEPT ![h].locked = TRUE])
  /\ UNCHANGED <<store, remote, parent, next>>

-----------------------------------------------------------------------------

Init ==
  /\ hs = [h \in Homes |->
             [live |-> TRUE, rec |-> "none", base |-> NoCommit, wt |-> "none",
              reg |-> FALSE, locked |-> FALSE,
              ref |-> [r \in Refs |-> NoCommit], bad |-> {}, rlog |-> {},
              detached |-> NoCommit, hlog |-> {}, stash |-> {},
              tfiles |-> {}, hfiles |-> {}]]
  /\ store = TRUE
  /\ remote = {TipB}
  /\ parent = [c \in Commits |-> IF c = TipB THEN PinA ELSE NoCommit]
  /\ next = 3
  /\ budget = UserBudget
  /\ last = [outcome |-> "init", case |-> "", lost |-> NoLoss]

EngineNext ==
  \/ \E h \in Homes :
       \/ WtaAdd(h) \/ WtaRemove(h) \/ WtaAdopt(h)
       \/ WtaSyncPlain(h) \/ WtaSyncPin(h) \/ WtaPublish(h)
       \/ WtaRelease(h) \/ WtaCloseOut(h)
  \/ WtaPrune

UserNext ==
  \E h \in Homes :
    \/ UserCommit(h) \/ UserCommitDetached(h) \/ UserCommitSide(h)
    \/ UserResetSide(h) \/ UserStash(h) \/ UserExpireReflogs(h)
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
  /\ remote \subseteq Commits
  /\ parent \in [Commits -> CommitOrNone]
  /\ next \in 3..(MaxCommit + 1)
  /\ budget \in 0..UserBudget
  /\ last.outcome \in {"init", "ok", "refused", "user"}

\* @invariant -- the property this module exists for.
NoSilentLoss ==
  last.outcome = "ok" => IsEmpty(last.lost)

\* @invariant -- every refusal names a catalog case.
EveryRefusalNamesACase ==
  last.outcome = "refused" => last.case \in Cases

\* @invariant -- the engine's baseline only ever names published work.
TheBaselineIsPublished ==
  \A h \in Homes : hs[h].rec = "ok" /\ hs[h].base # NoCommit
                   => hs[h].base \in Published

\* Reach probes, run with -continue against the engine: each must be
\* violated, so the engine reaches every refusal the six paths need and a
\* release that removes the store, and is not safe by doing nothing.
ProbeNeverRefusesMoved       == ~(last.outcome = "refused" /\ last.case = "WTA-WT-MOVED")
ProbeNeverRefusesUnreadable  == ~(last.outcome = "refused" /\ last.case = "WTA-REF-UNREADABLE")
ProbeNeverRefusesCorrupt     == ~(last.outcome = "refused" /\ last.case = "WTA-REC-UNREADABLE")
ProbeNeverRefusesSyncAhead   == ~(last.outcome = "refused" /\ last.case = "WTA-SYNC-PIN-DISCARDS-COMMITS")
ProbeNeverRefusesFile        == ~(last.outcome = "refused" /\ last.case \in {"WTA-HOME-OPERATOR-FILE", "WTA-WORK-UNTRACKED-FILE"})
ProbeNeverRefusesReflogOnly  == ~(last.outcome = "refused" /\ last.case = "WTA-WORK-REFLOG-ONLY")
ProbeNeverRefusesUnique      == ~(last.outcome = "refused" /\ last.case \in
                                   {"WTA-WORK-STASH", "WTA-WORK-DETACHED-COMMITS", "WTA-WORK-UNPUSHED-BRANCH"})
ProbeTheStoreIsNeverRemoved  == store

=============================================================================
