------------------------- MODULE AnnounceThenDelete -------------------------
(***************************************************************************)
(* wta, announce-then-delete (epic monorepo-cache #463, step 2e; design:  *)
(* results/epic-monorepo-cache/design/announce-then-delete.md).           *)
(*                                                                         *)
(* wta does not judge whether work is saved. A destructive verb first     *)
(* ANNOUNCES the exact set it would delete (worktrees, namespace branches *)
(* at their tips, stores) and returns; the agent confirms with the plan   *)
(* digest, and wta deletes exactly that set or nothing. What the agent    *)
(* left unsaved is the agent's: nothing here models file contents.        *)
(*                                                                         *)
(* The engine's claims are mechanical and are the invariants:             *)
(*   G1 DeletedWasAnnounced  every deletion (with the branch tip it was   *)
(*                           deleted at) was in an announcement by that   *)
(*                           home;                                        *)
(*   G2 OtherHomesUntouched  no run deletes another home's worktree or    *)
(*                           branch, or a branch another home's worktree  *)
(*                           has checked out;                             *)
(*   G3 StoreDeletedOnlyEmpty a store goes only when no other home holds  *)
(*                           a worktree or a branch in it;                *)
(*   G4 the store lock: two engine runs never act at once (Act/Add).      *)
(* G5 (an interrupted act re-runs to completion) and G6 (store creation   *)
(* never deletes) are property-test obligations, not modelled here.       *)
(*                                                                         *)
(* Users and agents of every home commit, switch branches and add         *)
(* worktrees at ANY moment, including between announce and act and        *)
(* between the steps of an act; an act can be killed between any two      *)
(* steps. Each switch below names one mechanism; its second value is the  *)
(* mechanism removed, and a _regression_<x> configuration shows the       *)
(* guarantee it carries.                                                  *)
(***************************************************************************)
EXTENDS Naturals, FiniteSets

CONSTANTS Homes, Stores, MaxCommits, MaxUser,
          PlanDigest,          \* YES: act only on the announced plan; NO: a bare --yes acts on whatever the plan is now
          BranchCAS,           \* YES: update-ref -d <ref> <announced sha>; NO: delete at whatever the tip is
          BranchInUseRecheck,  \* YES: a branch step re-checks no other home's worktree has it out; NO: trusts the plan
          AddTakesLock,        \* YES: wta add takes the store lock; NO: it does not
          StoreRechecksRefs,   \* YES: the store step deletes only if every ref left in it was announced at its tip; NO: it trusts the plan
          ListNested,          \* YES: everything inside a deleted directory (another home, its worktrees at their tips) is announced; NO: deleted unnamed
          ActRewalks,          \* YES: right before removing a directory the act walks it again and stops unless what is inside is what was announced; NO: trusts the plan
          ActVerifiesIdentity  \* YES: a worktree step removes the directory only if it is still that worktree; NO: whatever is at the path

ASSUME PlanDigest \in {"YES", "NO"} /\ BranchCAS \in {"YES", "NO"}
ASSUME BranchInUseRecheck \in {"YES", "NO"} /\ AddTakesLock \in {"YES", "NO"}
ASSUME StoreRechecksRefs \in {"YES", "NO"} /\ ActVerifiesIdentity \in {"YES", "NO"}
ASSUME ListNested \in {"YES", "NO"} /\ ActRewalks \in {"YES", "NO"}

NoHome == "none"
Branches == Homes \X Stores           \* refs/heads/home/<h>/main in store s
Commits == 1..MaxCommits              \* 0 = the branch does not exist
Kinds == {"wt", "br", "st", "hd", "nh", "nw"}   \* hd: the home's own directory; nh/nw: a home nested in it, and that home's worktree at its tip
AnyStore == CHOOSE s \in Stores : TRUE
Items == [k : Kinds, h : Homes, s : Stores, sha : 0..MaxCommits]
Events == {"planchanged", "kill", "kept-moved", "kept-inuse", "store", "kept-store", "kept-foreign", "deleted-nested", "rewalk-stopped", "finish"}
\* What is at a registered worktree's path (R2E-E1): the worktree itself, nothing
\* (a stale registration), or a directory that is not this worktree (another
\* home's worktree added at the freed path). The announcement names the state.
DirCode == [present |-> 1, missing |-> 0, foreign |-> 2]

VARIABLES
  wt,      \* wt[h][s]: home h has a worktree registered in store s
  nest,    \* nest[h]: the other homes whose directory sits inside h's (step-2f Q1)
  gone,    \* gone[h]: h's directory has been deleted
  dir,     \* dir[h][s]: what is at that registration's path: "present" | "missing" | "foreign"
  head,    \* head[h][s]: the branch that worktree has checked out (a branch of store s)
  tip,     \* tip[b]: the commit branch b points at, 0 when it does not exist
  store,   \* store[s]: the store exists
  lock,    \* the home whose engine run holds the store lock, or NoHome
  ann,     \* ann[h]: the plan home h's agent last saw announced ({} after a finished act)
  hasAnn,  \* hasAnn[h]: home h's agent holds an announcement it may confirm
  run,     \* run[h]: the items h's act has still to delete
  acting,  \* acting[h]: h's act is in progress (holds the lock)
  next,    \* the next fresh commit
  budget,  \* user steps left
  annLog,  \* ghost: <<announcing home, item>> ever announced
  delLog,  \* ghost: <<acting home, item at the sha actually deleted>>
  bad,     \* ghost: {"inuse", "store"} breaches of G2 and G3
  seen     \* ghost: events reached, for the probes

vars == <<nest, gone, wt, dir, head, tip, store, lock, ann, hasAnn, run, acting, next, budget,
          annLog, delLog, bad, seen>>

Item(k, h, s, sha) == [k |-> k, h |-> h, s |-> s, sha |-> sha]

InUseByOther(h, b) == \E g \in Homes \ {h} : wt[g][b[2]] /\ head[g][b[2]] = b
OthersEmpty(h, s)  == \A g \in Homes \ {h} : ~wt[g][s] /\ tip[<<g, s>>] = 0

\* What `close-out --home h` announces: h's worktrees, h's namespace branches
\* at their tips unless another home has one checked out ("kept: in use"),
\* and each store no other home holds anything in.
\* Step 2g, owner Q1: wta does not judge whose anything is. What lies inside
\* the home's directory is deleted with it, so it is named: each nested home,
\* and each of its worktrees at the tip it holds (its work). With ListNested
\* the announcement carries them; the digest covers them.
Inside(h) == {Item("nh", g, AnyStore, 0) : g \in nest[h]}
        \cup {Item("nw", g, s, tip[<<g, s>>]) : g \in nest[h], s \in Stores}
NestedItems(h) == {j \in Inside(h) : j.k = "nh" \/ wt[j.h][j.s]}
Plan(h) ==
     {Item("wt", h, s, DirCode[dir[h][s]]) : s \in {s \in Stores : wt[h][s]}}
  \cup {Item("br", h, s, tip[<<h, s>>]) :
          s \in {s \in Stores : tip[<<h, s>>] # 0 /\ ~InUseByOther(h, <<h, s>>)}}
  \cup {Item("st", h, s, 0) : s \in {s \in Stores : store[s] /\ OthersEmpty(h, s)}}
  \cup (IF gone[h] THEN {} ELSE {Item("hd", h, AnyStore, 0)})
  \cup (IF gone[h] \/ ListNested = "NO" THEN {} ELSE NestedItems(h))
Listed(S) == {j \in S : j.k \in {"nh", "nw"}}

TypeOK ==
  /\ wt \in [Homes -> [Stores -> BOOLEAN]]
  /\ nest \in [Homes -> SUBSET Homes] /\ gone \in [Homes -> BOOLEAN]
  /\ dir \in [Homes -> [Stores -> {"present", "missing", "foreign"}]]
  /\ \A h \in Homes, s \in Stores : head[h][s] \in Homes \X {s}
  /\ tip \in [Branches -> 0..MaxCommits]
  /\ store \in [Stores -> BOOLEAN]
  /\ lock \in Homes \cup {NoHome}
  /\ ann \in [Homes -> SUBSET Items] /\ hasAnn \in [Homes -> BOOLEAN]
  /\ run \in [Homes -> SUBSET Items] /\ acting \in [Homes -> BOOLEAN]
  /\ next \in 1..(MaxCommits + 1) /\ budget \in 0..MaxUser
  /\ bad \subseteq {"inuse", "store", "foreign"} /\ seen \subseteq Events

Init ==
  \* every home has a worktree on its own branch in every store
  LET B == CHOOSE f \in [Branches -> Commits] :
             \A x, y \in Branches : x # y => f[x] # f[y]
  IN /\ wt = [h \in Homes |-> [s \in Stores |-> TRUE]]
     /\ nest = [h \in Homes |-> {}] /\ gone = [h \in Homes |-> FALSE]
     /\ dir = [h \in Homes |-> [s \in Stores |-> "present"]]
     /\ head = [h \in Homes |-> [s \in Stores |-> <<h, s>>]]
     /\ tip = B
     /\ store = [s \in Stores |-> TRUE]
     /\ lock = NoHome
     /\ ann = [h \in Homes |-> {}] /\ hasAnn = [h \in Homes |-> FALSE]
     /\ run = [h \in Homes |-> {}] /\ acting = [h \in Homes |-> FALSE]
     /\ next = Cardinality(Branches) + 1
     /\ budget = MaxUser
     /\ annLog = {} /\ delLog = {} /\ bad = {} /\ seen = {}

-----------------------------------------------------------------------------
(* The engine.                                                             *)

\* @command wta close-out --home h   (no --yes: announce and return)
Announce(h) ==
  /\ ~acting[h]
  /\ ann' = [ann EXCEPT ![h] = Plan(h)] /\ hasAnn' = [hasAnn EXCEPT ![h] = TRUE]
  /\ annLog' = annLog \cup {<<h, i>> : i \in Plan(h)}
  /\ UNCHANGED <<nest, gone, dir, wt, head, tip, store, lock, run, acting, next, budget, delLog, bad, seen>>

\* @command wta close-out --home h --yes --plan <digest>
Act(h) ==
  /\ ~acting[h] /\ hasAnn[h] /\ lock = NoHome
  /\ IF PlanDigest = "NO" \/ Plan(h) = ann[h]
     THEN /\ lock' = h /\ acting' = [acting EXCEPT ![h] = TRUE]
          /\ run' = [run EXCEPT ![h] = Plan(h) \ Listed(Plan(h))]
          /\ UNCHANGED <<nest, gone, dir, ann, hasAnn, annLog, seen>>
     ELSE \* WTA-PLAN-CHANGED: delete nothing, announce the new plan
          /\ ann' = [ann EXCEPT ![h] = Plan(h)]
          /\ annLog' = annLog \cup {<<h, i>> : i \in Plan(h)}
          /\ seen' = seen \cup {"planchanged"}
          /\ UNCHANGED <<nest, gone, dir, lock, acting, run, hasAnn>>
  /\ UNCHANGED <<nest, gone, dir, wt, head, tip, store, next, budget, delLog, bad>>

\* One step of an act: one item, worktrees and branches before their store.
Step(h, i) ==
  /\ acting[h] /\ i \in run[h]
  /\ i.k = "st" => ~\E j \in run[h] : j.k \notin {"st", "hd"} /\ j.s = i.s
  /\ i.k = "hd" => run[h] = {i}
  /\ run' = [run EXCEPT ![h] = @ \ {i}]
  /\ CASE i.k = "wt" ->
            \* Unregister; remove the directory unless it is no longer this
            \* worktree (kept, reported). Logged at the state actually found.
            LET found == dir[h][i.s] IN
            IF ActVerifiesIdentity = "YES" /\ found = "foreign"
            THEN /\ wt' = [wt EXCEPT ![h][i.s] = FALSE]
                 /\ seen' = seen \cup {"kept-foreign"}
                 /\ UNCHANGED <<nest, gone, dir, tip, store, delLog, bad>>
            ELSE /\ wt' = [wt EXCEPT ![h][i.s] = FALSE]
                 \* a directory already gone deletes nothing, so logs nothing
                 /\ delLog' = delLog \cup (IF found = "missing" THEN {}
                                           ELSE {<<h, [i EXCEPT !.sha = DirCode[found]]>>})
                 /\ bad' = bad \cup (IF found = "foreign" THEN {"foreign"} ELSE {})
                 /\ UNCHANGED <<nest, gone, dir, tip, store, seen>>
       [] i.k = "br" ->
            LET b     == <<i.h, i.s>>
                moved == BranchCAS = "YES" /\ tip[b] # i.sha
                inuse == BranchInUseRecheck = "YES" /\ InUseByOther(h, b)
            IN IF moved \/ inuse \/ tip[b] = 0
               THEN /\ seen' = seen \cup (IF moved THEN {"kept-moved"} ELSE {})
                                        \cup (IF inuse THEN {"kept-inuse"} ELSE {})
                    /\ UNCHANGED <<nest, gone, dir, wt, tip, store, delLog, bad>>
               ELSE /\ tip' = [tip EXCEPT ![b] = 0]
                    /\ delLog' = delLog \cup {<<h, [i EXCEPT !.sha = tip[b]]>>}
                    /\ bad' = bad \cup (IF InUseByOther(h, b) THEN {"inuse"} ELSE {})
                    /\ UNCHANGED <<nest, gone, dir, wt, store, seen>>
       [] i.k = "st" ->
            \* Deleting a store deletes every ref left in it: each is logged at
            \* the tip it had (DEF-MRC49-001). Under the lock the engine re-reads
            \* the store and keeps it (WTA-BRANCH-KEPT) unless every ref left is
            \* one this act announced, at its announced tip.
            LET left == {b \in Branches : b[2] = i.s /\ tip[b] # 0}
                ok   == StoreRechecksRefs = "NO"
                          \/ \A b \in left : Item("br", b[1], i.s, tip[b]) \in ann[h]
            IN IF ok
               THEN /\ store' = [store EXCEPT ![i.s] = FALSE]
                    /\ tip' = [b \in Branches |-> IF b[2] = i.s THEN 0 ELSE tip[b]]
                    /\ wt' = [g \in Homes |-> [s \in Stores |-> IF s = i.s THEN FALSE ELSE wt[g][s]]]
                    /\ delLog' = delLog \cup {<<h, i>>}
                                 \cup {<<h, Item("br", b[1], i.s, tip[b])>> : b \in left}
                    /\ bad' = bad \cup (IF OthersEmpty(h, i.s) THEN {} ELSE {"store"})
                    /\ seen' = seen \cup {"store"}
                    /\ UNCHANGED <<nest, gone, dir>>
               ELSE /\ seen' = seen \cup {"kept-store"}
                    /\ UNCHANGED <<nest, gone, dir, wt, tip, store, delLog, bad>>
       [] i.k = "hd" ->
            \* Removing the home's directory removes everything inside it: each
            \* nested home and its worktrees, logged at the state found. With
            \* ActRewalks the engine walks the directory again, under the lock,
            \* and stops (WTA-STEP-FAILED, nothing removed) unless what is inside
            \* is exactly what was announced. Users keep committing meanwhile.
            IF ActRewalks = "YES" /\ NestedItems(h) # Listed(ann[h])
            THEN /\ seen' = seen \cup {"rewalk-stopped"}
                 /\ UNCHANGED <<nest, gone, dir, wt, tip, store, delLog, bad>>
            ELSE /\ gone' = [g \in Homes |-> gone[g] \/ g = h \/ g \in nest[h]]
                 /\ dir' = [g \in Homes |-> [s \in Stores |->
                              IF g \in nest[h] /\ wt[g][s] THEN "missing" ELSE dir[g][s]]]
                 /\ nest' = [nest EXCEPT ![h] = {}]
                 /\ delLog' = delLog \cup {<<h, i>>} \cup {<<h, j>> : j \in NestedItems(h)}
                 /\ seen' = seen \cup (IF nest[h] # {} THEN {"deleted-nested"} ELSE {})
                 /\ UNCHANGED <<wt, tip, store, bad>>
  /\ UNCHANGED <<head, lock, ann, hasAnn, acting, next, budget, annLog>>

Finish(h) ==
  /\ acting[h] /\ run[h] = {}
  /\ lock' = NoHome /\ acting' = [acting EXCEPT ![h] = FALSE]
  /\ hasAnn' = [hasAnn EXCEPT ![h] = FALSE] /\ ann' = [ann EXCEPT ![h] = {}]
  /\ seen' = seen \cup {"finish"}
  /\ UNCHANGED <<nest, gone, dir, wt, head, tip, store, run, next, budget, annLog, delLog, bad>>

\* kill -9 between steps: the lock file is stale and broken; the agent still
\* holds the old digest, which no longer matches (re-announce, then act).
Kill(h) ==
  /\ acting[h]
  /\ lock' = NoHome /\ acting' = [acting EXCEPT ![h] = FALSE]
  /\ run' = [run EXCEPT ![h] = {}]
  /\ seen' = seen \cup {"kill"}
  /\ UNCHANGED <<nest, gone, dir, wt, head, tip, store, ann, hasAnn, next, budget, annLog, delLog, bad>>

\* @command wta add --home-id h (creates the store when missing)
Add(h, s) ==
  /\ budget > 0 /\ ~wt[h][s] /\ ~acting[h] /\ ~gone[h]
  /\ AddTakesLock = "NO" \/ lock = NoHome
  /\ ~\E g \in Homes : wt[g][s] /\ head[g][s] = <<h, s>>
  /\ next <= MaxCommits \/ tip[<<h, s>>] # 0
  /\ wt' = [wt EXCEPT ![h][s] = TRUE] /\ store' = [store EXCEPT ![s] = TRUE]
  /\ dir' = [dir EXCEPT ![h][s] = "present"]
  /\ head' = [head EXCEPT ![h][s] = <<h, s>>]
  /\ IF tip[<<h, s>>] = 0
     THEN tip' = [tip EXCEPT ![<<h, s>>] = next] /\ next' = next + 1
     ELSE UNCHANGED <<nest, gone, tip, next>>
  /\ budget' = budget - 1
  /\ UNCHANGED <<nest, gone, lock, ann, hasAnn, run, acting, annLog, delLog, bad, seen>>

-----------------------------------------------------------------------------
(* Users and agents, at any moment.                                        *)

Commit(h, s) ==
  /\ budget > 0 /\ wt[h][s] /\ next <= MaxCommits
  /\ tip' = [tip EXCEPT ![head[h][s]] = next]
  /\ next' = next + 1 /\ budget' = budget - 1
  /\ UNCHANGED <<nest, gone, dir, wt, head, store, lock, ann, hasAnn, run, acting, annLog, delLog, bad, seen>>

\* git switch <branch>: any existing branch of the store not checked out elsewhere
Switch(h, s, g) ==
  /\ budget > 0 /\ wt[h][s] /\ tip[<<g, s>>] # 0 /\ head[h][s] # <<g, s>>
  /\ ~\E k \in Homes : wt[k][s] /\ head[k][s] = <<g, s>>
  /\ head' = [head EXCEPT ![h][s] = <<g, s>>]
  /\ budget' = budget - 1
  /\ UNCHANGED <<nest, gone, dir, wt, tip, store, lock, ann, hasAnn, run, acting, next, annLog, delLog, bad, seen>>

\* A user deletes the worktree's directory by hand (the registration goes stale).
Vanish(h, s) ==
  /\ budget > 0 /\ wt[h][s] /\ dir[h][s] = "present"
  /\ dir' = [dir EXCEPT ![h][s] = "missing"] /\ budget' = budget - 1
  /\ UNCHANGED <<nest, gone, wt, head, tip, store, lock, ann, hasAnn, run, acting, next, annLog, delLog, bad, seen>>

\* Another home adds a worktree (of any store) at that freed path (R2E-E1).
Occupy(h, s) ==
  /\ budget > 0 /\ wt[h][s] /\ dir[h][s] = "missing"
  /\ dir' = [dir EXCEPT ![h][s] = "foreign"] /\ budget' = budget - 1
  /\ UNCHANGED <<nest, gone, wt, head, tip, store, lock, ann, hasAnn, run, acting, next, annLog, delLog, bad, seen>>

\* A user creates (or moves) home g inside home h's directory: a project home
\* inside a checkout, a child home, a store inside the home (R2F-E1, E4, E5).
Nest(g, h) ==
  /\ budget > 0 /\ g # h /\ ~gone[g] /\ ~gone[h]
  /\ g \notin nest[h] /\ nest[g] = {} /\ \A k \in Homes : h \notin nest[k]
  /\ nest' = [nest EXCEPT ![h] = @ \cup {g}] /\ budget' = budget - 1
  /\ UNCHANGED <<gone, dir, wt, head, tip, store, lock, ann, hasAnn, run, acting, next, annLog, delLog, bad, seen>>

Next ==
  \/ \E h \in Homes : Announce(h) \/ Act(h) \/ Finish(h) \/ Kill(h)
  \/ \E h \in Homes, i \in Items : Step(h, i)
  \/ \E h \in Homes, s \in Stores : Add(h, s) \/ Commit(h, s) \/ Vanish(h, s) \/ Occupy(h, s)
  \/ \E h, g \in Homes, s \in Stores : Switch(h, s, g)
  \/ \E h, g \in Homes : Nest(g, h)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
(* The guarantees.                                                         *)

DeletedWasAnnounced   == \A d \in delLog : d \in annLog                       \* G1
OtherHomesUntouched   == /\ "inuse" \notin bad                                \* G2
                         /\ "foreign" \notin bad
                         \* another home's things go only as named items (G1 says announced)
                         /\ \A d \in delLog : d[2].k \notin {"st", "nh", "nw"} => d[2].h = d[1]
StoreDeletedOnlyEmpty == "store" \notin bad                                   \* G3
OneActAtATime         == \A h, g \in Homes : acting[h] /\ acting[g] => h = g  \* G4

\* Probes: each event is reachable (expected to be violated).
ProbeNeverPlanChanged == "planchanged" \notin seen
ProbeNeverKilled      == "kill" \notin seen
ProbeNeverKeptMoved   == "kept-moved" \notin seen
ProbeNeverKeptInUse   == "kept-inuse" \notin seen
ProbeNeverStoreGone   == "store" \notin seen
ProbeNeverKeepsStore  == "kept-store" \notin seen
ProbeNeverKeptForeign == "kept-foreign" \notin seen
ProbeNeverDeletesNested == "deleted-nested" \notin seen
ProbeNeverRewalkStops   == "rewalk-stopped" \notin seen
ProbeNeverFinishes    == "finish" \notin seen
=============================================================================
