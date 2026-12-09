----------------------------- MODULE CacheInternal -----------------------------
\* monorepo-cache epic (MRC-5, MRC-7, MRC-8, MRC-9, MRC-11) policy slice: what a
\* home's CACHE DESCRIPTION resolves to, and what shape each cache class then
\* has in that home -- built here, materialized from the per-user store, a
\* declared link to the parent home, deferred, or left out.
\*
\* WHY A SIBLING OF External AND NOT A DIMENSION INSIDE IT. External models a
\* home's toolchain as ONE value per home ("absent" | "present" | "shared") and
\* forbids "shared" outright (ToolchainRootsAreNeverShared,
\* NoOwnedSurfaceNamesAnotherHome). This epic splits that one value into
\* classes, each with a mode decided by layered descriptions, and adds a store.
\* Carrying classes x modes x layers x store keys inside External multiplies a
\* monolith for one question; this module holds it alone, the way
\* CliPinInternal holds a pin's version and GitHistoryInternal holds ancestry.
\*
\* CONSISTENT WITH External, AND WHAT IT NARROWS. External's rule is: no path
\* skill-manager wrote in a home names another home, and CloneToolchainPolicy =
\* "SHARE_WITH_SOURCE" (External_regression_sharedtoolchain) is the rejected
\* option that breaks it. Here the same rule is
\* NoTreeNamesAnotherHomeUnlessDeclaredLink, and the same constant value fails
\* it (CacheInternal_regression_undeclaredshare). The ONE narrowing (MRC-8): a
\* tree may name the parent home when it is a link the description DECLARES and
\* the linking home cannot write through. The reason External gives for the
\* rule -- installers write into these roots, unboundedly -- is exactly what
\* the link's write refusal removes. A materialized tree is NOT an exception:
\* it is a copy-on-write copy owned by its home, so it names no other home.
\*
\* THE ABSTRACTION.
\*   exists[h]      -- the home has been created (root always; project and
\*                     worktree by CloneHomeWithCacheProfile from their parent)
\*                     and not removed since (RemoveHome)
\*   creation[h][c] -- the mode chosen on the command that created h
\*                     (--cache-profile / --cache c=m), or Unset
\*   own[h][c]      -- the [cache] table in h's home.policy.toml, or Unset
\*   manifest[l][c] -- the [cache] table of the project / mono-repo / owning
\*                     unit manifest, or Unset
\*   current[c]     -- the STORE KEY the slot's inputs hash to NOW. It is wider
\*                     than the install fingerprint cli-lock.toml records (the
\*                     unit's bytes, the platform, the resolved version are in
\*                     it), and it can move with no edit here: a range spec
\*                     resolves against the index at install time
\*   shaped[h][c]   -- the mode h's tree for c was last made to match: the
\*                     PERSISTED shape record (cache/applied-shape.json), written
\*                     by the clone that created h and by `cache apply`. It is
\*                     not the description: `cache set` moves the one and not
\*                     the other
\*   tree[h][c]     -- what is on disk: kind, the home that owns the bytes, the
\*                     key the bytes were built from, and for a materialized
\*                     tree the store key it came from
\*   store[c][f]    -- the per-user store entry keyed (c, f): the fingerprint
\*                     of the bytes it holds, or NoEntry
\*   refs           -- the store's reference records << home, class, key >>. A
\*                     record is LIVE while that home's tree is the copy it
\*                     names; a record whose home or tree is gone is dead and
\*                     waits for prune
\*   journal        -- the reshape journal of a `cache apply` in flight: the
\*                     class, and the shape and tree it had before, or NoJournal
\*   lost           -- ghost: an apply deleted a tree nothing could reproduce
\*   event          -- what the LAST action did when it has an outcome to read:
\*                     a write attempt on a class tree (the write, the refusal,
\*                     or "present"), an apply (done, or refused), a dry run's
\*                     plan, a prune. Every other action clears it.
\*   edits          -- how many description edits have happened (bound only)
\*
\* A MEMBER OF Classes IS ONE SLOT. The description is per class; the store is
\* keyed per tool (uv-tools), per unit and package (npm), per unit and tool
\* (skill-script), and a link is placed per tree. So a class with two tools is
\* two members of Classes: one can be materialized while the other is owned by
\* the home, under one description. CacheInternal_probe_mixedclass shows it.
\*
\* DESCRIPTION AND SHAPE ARE TWO THINGS. `cache set` and a manifest edit change
\* what a class RESOLVES to; nothing on disk moves until `cache apply` (MRC-5
\* "describes and reports; nothing acts on the description", MRC-11). So the
\* shape invariants are stated over shaped[h][c] -- the mode the tree was last
\* made to match -- and ShapeIsAlwaysAModeTheResolverGave ties shaped back to
\* the resolver through the two actions that set it.
\*
\* WHAT A SHAPE DOES NOT PROMISE (MRC-7, MRC-8, MRC-9, MRC-11, as built):
\*   link   -- a link is placed only for a tree the parent holds. A class
\*             shaped link whose parent holds nothing is ABSENT in the child:
\*             declared, absent, and reported so (DeclaredAbsent).
\*   shared -- a store entry that cannot be re-anchored into this home is not
\*             placed; the home installs the tree itself and the record lists
\*             it as kept private (KeptPrivate). The description still says
\*             shared and the tree is the home's own.
\*   shared, for a class with no store entry of its own (StoreClasses) -- pm
\*             and tools -- is carried out as private: pm is cloned with the
\*             home, and a tools/ tree rides in the skill-script entry of the
\*             script that wrote it.
\*
\* THE POLICY CONSTANTS, one per behaviour the epic must not ship:
\*   ResolverPolicy       -- "MOST_SPECIFIC_LAYER" | "IGNORE_HOME_LAYER" (a
\*                           resolver that reads the manifests and skips the
\*                           home's own file and the creation-time choice)
\*   CloneToolchainPolicy -- "PER_DESCRIPTION" | "SHARE_WITH_SOURCE" (External's
\*                           rejected option: a private class of a new home is
\*                           pointed at the parent's tree, undeclared)
\*   LinkWritePolicy      -- "REFUSE" | "WRITE_THROUGH" (build / sync / prune
\*                           follows the link into the parent home)
\*   StoreWritePolicy     -- "NEW_ENTRY_PER_FINGERPRINT" | "EDIT_IN_PLACE" (a
\*                           changed fingerprint rebuilds into the entry that is
\*                           already there, keyed by name as venvs/ is today)
\*   PrunePolicy          -- "UNREFERENCED_ONLY" | "ANY_ENTRY"
\*   SharedScope          -- "STORE_CLASSES" | "EVERY_CLASS" (pm and tools are
\*                           built into and materialized from the store)
\*   UnrelocatableFallback -- "INSTALL_PRIVATELY" | "USE_BUILDERS_TREE" (an
\*                           entry that names the home that built it is placed
\*                           in another home anyway)
\*   ApplyDeletePolicy    -- "PROVEN_ONLY" | "ANY_TREE" (a reshape removes a
\*                           tree nothing can reproduce)
\*   ApplyScope           -- "MOVABLE_CLASSES" | "EVERY_CLASS" (`cache apply`
\*                           moves a checkout, or a declared directory)
\*   ApplyAtomicity       -- "JOURNALLED" | "IN_PLACE" (a killed apply leaves
\*                           the tree moved and the record unwritten)
\*   ShapeRecordPolicy    -- "WRITTEN_BY_CLONE_AND_APPLY" | "NOT_WRITTEN_BY_APPLY"
\*                           (the shape is computed, not stored: MRC-8 as first
\*                           built, before MRC-11)
\*   DryRunPolicy         -- "SAME_PLANNER" | "FROM_DESCRIPTION" (a dry run
\*                           that answers from the description, not the disk)
\*
\* NO CASE ADAPTERS. The @command annotations name the production path each
\* ticket ships; the executable pins are the ticket's unit tests and the
\* agentic-cache graph. No graph node, pytest job or CI step is state here.
\*
\* SCOPE. One chain root <- project <- worktree, one project, one mono-repo,
\* one owning unit per slot. "root" stands for a home with no recorded clone
\* source; a project home made by `project resolve` (parentless, yet governed
\* by the project layer) is not in the chain. NotReshapedByApply stands for
\* everything `cache apply` never moves or removes: the repos class (a checkout
\* is moved by the repository and home-sync verbs -- MonoRepoSyncInternal,
\* where a link is a RECORD and never a symbolic link), units, and
\* [[cache.dir]] declared directories. MRC-21: a slot of that set held as a
\* LINK is given a tree of its own when its mode becomes private or shared
\* (ProvisionsFromLink); that adds a tree and removes none. Not modelled: which modes a class honours (units: private
\* only; repos: not lazy), `lazy_artifacts` as a statement of the home layer
\* (it is folded into own[h]; the clone no longer writes the key, and
\* DefersUnbuiltArtifacts is the tier default that replaced it), path repair
\* after materialization, bytes, two homes building one key at once (one
\* build is discarded), and any command run between a killed apply and the
\* `cache apply` that undoes it.
\*
\* HOW TO RUN (from specs/desired_program_model):
\*   run_tlc.sh CacheInternal.tla CacheInternal.cfg                            -> No error
\*   run_tlc.sh CacheInternal.tla CacheInternal_{chain,layers,full,store,apply}.cfg -> No error
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_*.cfg               -> MUST FAIL
\*   tlc2 -continue ... CacheInternal_probe_*.cfg                              -> MUST FAIL (reach)

EXTENDS Naturals, FiniteSets

CONSTANTS
  Homes,                \* a parent-closed subset of {"root","project","worktree"}
  Classes,              \* cache slots, e.g. {"skill-script", "uv-tools"}
  StoreClasses,         \* slots with a store entry of their own (not pm, tools)
  NotReshapedByApply,   \* slots `cache apply` refuses: repos, units, declared dirs
  Fingerprints,         \* store keys a slot's inputs can hash to
  Unrelocatable,        \* keys whose tree cannot be re-anchored into a home
  RemovableHomes,       \* homes whose directory may be deleted (bound)
  DryRunHomes,          \* homes `cache apply --dry-run` is run in (bound)
  HomeModes,            \* modes `cache set` may write in this configuration
  ManifestModes,        \* modes a project/mono-repo/unit manifest may declare
  CreationChoices,      \* subset of {"none","full","cheap","override"}
  CheapLinkClasses,     \* classes the built-in `cheap` profile links (rest: lazy)
  MaxDescriptionEdits,  \* bound on description edits (state-space bound only)
  Unset, NoEntry, NoFp, NoEvent, NoJournal,
  ResolverPolicy,
  CloneToolchainPolicy,
  LinkWritePolicy,
  StoreWritePolicy,
  PrunePolicy,
  SharedScope,
  UnrelocatableFallback,
  ApplyDeletePolicy,
  ApplyScope,
  ApplyAtomicity,
  ShapeRecordPolicy,
  DryRunPolicy

Modes == {"private", "shared", "link", "lazy", "none"}
ManifestLayers == {"project", "monorepo", "unit"}
AllHomes == {"root", "project", "worktree"}

\* Most specific first. "default" is the built-in profile `full`.
LayerOrder == << "creation", "home", "project", "monorepo", "unit", "default" >>
LayerRank(l) == CHOOSE i \in 1..6: LayerOrder[i] = l

HasParent(h) == h # "root"
Parent(h) == IF h = "worktree" THEN "project" ELSE "root"

ASSUME Homes \subseteq AllHomes /\ "root" \in Homes
ASSUME \A h \in Homes: HasParent(h) => Parent(h) \in Homes
ASSUME StoreClasses \subseteq Classes /\ NotReshapedByApply \subseteq Classes
ASSUME Unrelocatable \subseteq Fingerprints
ASSUME RemovableHomes \subseteq Homes /\ DryRunHomes \subseteq Homes
ASSUME HomeModes \subseteq Modes /\ ManifestModes \subseteq Modes
ASSUME CreationChoices \subseteq {"none", "full", "cheap", "override"}
ASSUME CheapLinkClasses \subseteq Classes
ASSUME MaxDescriptionEdits \in Nat
ASSUME {Unset, NoEntry, NoFp} \cap (Modes \cup Fingerprints) = {}
ASSUME ResolverPolicy \in {"MOST_SPECIFIC_LAYER", "IGNORE_HOME_LAYER"}
ASSUME CloneToolchainPolicy \in {"PER_DESCRIPTION", "SHARE_WITH_SOURCE"}
ASSUME LinkWritePolicy \in {"REFUSE", "WRITE_THROUGH"}
ASSUME StoreWritePolicy \in {"NEW_ENTRY_PER_FINGERPRINT", "EDIT_IN_PLACE"}
ASSUME PrunePolicy \in {"UNREFERENCED_ONLY", "ANY_ENTRY"}
ASSUME SharedScope \in {"STORE_CLASSES", "EVERY_CLASS"}
ASSUME UnrelocatableFallback \in {"INSTALL_PRIVATELY", "USE_BUILDERS_TREE"}
ASSUME ApplyDeletePolicy \in {"PROVEN_ONLY", "ANY_TREE"}
ASSUME ApplyScope \in {"MOVABLE_CLASSES", "EVERY_CLASS"}
ASSUME ApplyAtomicity \in {"JOURNALLED", "IN_PLACE"}
ASSUME ShapeRecordPolicy \in {"WRITTEN_BY_CLONE_AND_APPLY", "NOT_WRITTEN_BY_APPLY"}
ASSUME DryRunPolicy \in {"SAME_PLANNER", "FROM_DESCRIPTION"}

VARIABLES exists, creation, own, manifest, current, shaped, tree, store,
          refs, journal, lost, event, edits

vars == << exists, creation, own, manifest, current, shaped, tree, store,
           refs, journal, lost, event, edits >>

-----------------------------------------------------------------------------
\* Trees

TreeKinds == {"absent", "installed", "firstuse", "materialized", "link"}

\* `fp` is the key the bytes were built from: what a rebuild from the same
\* inputs would give again. `from` is the store key of a materialized copy.
Absent(h)       == [kind |-> "absent",       owner |-> h, from |-> NoFp, fp |-> NoFp]
Installed(o, f) == [kind |-> "installed",    owner |-> o, from |-> NoFp, fp |-> f]
FirstUsed(h, f) == [kind |-> "firstuse",     owner |-> h, from |-> NoFp, fp |-> f]
\* A symbolic reference: the bytes are the PARENT home's.
LinkTo(h)       == [kind |-> "link", owner |-> Parent(h), from |-> NoFp, fp |-> NoFp]
\* Copy-on-write out of entry (c, key): h owns the copy; `bytes` is what the
\* entry held at that instant.
Materialized(h, key, bytes) ==
  [kind |-> "materialized", owner |-> h, from |-> key, fp |-> bytes]

TreeRecords ==
  [kind: TreeKinds, owner: Homes,
   from: Fingerprints \cup {NoFp}, fp: Fingerprints \cup {NoFp}]

\* The home holds bytes of its own for the slot (a link holds none).
OwnTree(t) == t.kind \in {"installed", "firstuse", "materialized"}
\* What those bytes are a build of.
Content(t) == IF t.kind = "materialized" THEN t.from ELSE t.fp

EventTypes ==
  {"write", "refused", "present",            \* a write attempt on a class tree
   "applied", "apply-refused",               \* `cache apply`
   "planned-apply", "planned-refuse", "planned-nothing",   \* `cache apply --dry-run`
   "pruned", "pruned-dead"}                  \* `cache store prune`

TypeOK ==
  /\ exists \in [Homes -> BOOLEAN]
  /\ creation \in [Homes -> [Classes -> Modes \cup {Unset}]]
  /\ own \in [Homes -> [Classes -> Modes \cup {Unset}]]
  /\ manifest \in [ManifestLayers -> [Classes -> Modes \cup {Unset}]]
  /\ current \in [Classes -> Fingerprints]
  /\ shaped \in [Homes -> [Classes -> Modes \cup {Unset}]]
  /\ tree \in [Homes -> [Classes -> TreeRecords]]
  /\ store \in [Classes -> [Fingerprints -> Fingerprints \cup {NoEntry}]]
  /\ refs \subseteq Homes \X Classes \X Fingerprints
  /\ journal \in {NoJournal}
        \cup [home: Homes, class: Classes, shaped: Modes \cup {Unset},
              tree: TreeRecords, loses: BOOLEAN]
  /\ lost \in BOOLEAN
  /\ event \in {NoEvent}
        \cup [type: EventTypes, by: Homes, into: Homes, class: Classes]
  /\ edits \in 0..MaxDescriptionEdits

-----------------------------------------------------------------------------
\* The description layers and the resolver

\* A mode a home cannot honour does not reach it: link names the parent
\* home's copy, and the root home has none.
Honourable(h, m) == m = "link" => HasParent(h)

\* Does layer l say anything about class c in home h, given creation-time
\* choices cr and home files o? The project layer is skill-project.toml: it
\* governs the project home and the worktree homes below it, not the root.
LayerValue(cr, o, l, h, c) ==
  CASE l = "creation" -> cr[h][c]
    [] l = "home"     -> o[h][c]
    [] l = "project"  -> IF HasParent(h) THEN manifest["project"][c] ELSE Unset
    [] l = "monorepo" -> manifest["monorepo"][c]
    [] l = "unit"     -> manifest["unit"][c]
    [] l = "default"  -> "private"

LayerApplies(cr, o, l, h, c) ==
  LET m == LayerValue(cr, o, l, h, c) IN m # Unset /\ Honourable(h, m)

\* @command ResolveEffectiveCacheMode
\* @result [mode, layer] -- what `cache describe` prints per class
\* @port policy/CacheDescription (the one resolver)
\* Written as the cascade the production resolver is; the precedence invariant
\* below states the PROPERTY and does not reuse this text.
ResolveWith(cr, o, h, c) ==
  LET at(l) == [mode |-> LayerValue(cr, o, l, h, c), layer |-> l]
      reads(l) == /\ LayerApplies(cr, o, l, h, c)
                  /\ (ResolverPolicy = "IGNORE_HOME_LAYER"
                        => l \notin {"creation", "home"})
  IN IF reads("creation") THEN at("creation")
     ELSE IF reads("home") THEN at("home")
     ELSE IF reads("project") THEN at("project")
     ELSE IF reads("monorepo") THEN at("monorepo")
     ELSE IF reads("unit") THEN at("unit")
     ELSE at("default")

ResolveEffectiveCacheMode(h, c) == ResolveWith(creation, own, h, c)
Effective(h, c) == ResolveEffectiveCacheMode(h, c).mode

\* The mode a slot is SHAPED to when its class resolves to m (MRC-9): a class
\* with no store entry of its own is shaped private under shared. The
\* description keeps saying shared, and `cache describe` says what that does.
CarriedOut(c, m) ==
  IF m = "shared" /\ c \notin StoreClasses /\ SharedScope = "STORE_CLASSES"
    THEN "private" ELSE m

Target(h, c) == CarriedOut(c, Effective(h, c))

\* The built-in profiles. `full` is today's behaviour; `cheap` links what it
\* is told is heavy and defers the rest.
Profile(name) ==
  IF name = "full" THEN [c \in Classes |-> "private"]
  ELSE [c \in Classes |-> IF c \in CheapLinkClasses THEN "link" ELSE "lazy"]

NoChoice == [c \in Classes |-> Unset]

\* What the creating command may say: nothing, --cache-profile <name>, or one
\* --cache <class>=<mode>.
CreationChoiceSet ==
  (IF "none" \in CreationChoices THEN {NoChoice} ELSE {})
  \cup (IF "full" \in CreationChoices THEN {Profile("full")} ELSE {})
  \cup (IF "cheap" \in CreationChoices THEN {Profile("cheap")} ELSE {})
  \cup (IF "override" \in CreationChoices
          THEN {[NoChoice EXCEPT ![c] = m]: c \in Classes, m \in HomeModes}
          ELSE {})

-----------------------------------------------------------------------------
Init ==
  /\ exists = [h \in Homes |-> h = "root"]
  /\ creation = [h \in Homes |-> NoChoice]
  /\ own = [h \in Homes |-> NoChoice]
  /\ manifest = [l \in ManifestLayers |-> NoChoice]
  /\ current = [c \in Classes |-> CHOOSE f \in Fingerprints: TRUE]
  /\ shaped = [h \in Homes |-> [c \in Classes |->
                 IF h = "root" THEN "private" ELSE Unset]]
  /\ tree = [h \in Homes |-> [c \in Classes |-> Absent(h)]]
  /\ store = [c \in Classes |-> [f \in Fingerprints |-> NoEntry]]
  /\ refs = {}
  /\ journal = NoJournal
  /\ lost = FALSE
  /\ event = NoEvent
  /\ edits = 0

-----------------------------------------------------------------------------
\* Environment: no skill-manager code runs.

\* A project, mono-repo or unit manifest's [cache] table is edited.
EditManifestCacheDescription(l, c, m) ==
  /\ edits < MaxDescriptionEdits
  /\ manifest[l][c] # m
  /\ manifest' = [manifest EXCEPT ![l][c] = m]
  /\ edits' = edits + 1
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, current, shaped, tree, store, refs,
                  journal, lost >>

\* The slot's inputs change (a script tree is edited, a pin moves, the index
\* answers a range with a newer version): the key is a different one.
ChangeFingerprint(c) ==
  /\ \E f \in Fingerprints \ {current[c]}: current' = [current EXCEPT ![c] = f]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, shaped, tree, store, refs,
                  journal, lost, edits >>

\* A home's directory is deleted (a ticket worktree is closed out, a project
\* is removed). Nothing tells the store: the reference records the home left
\* there are dead from this step, and `cache store prune` is what finds them.
RemoveHome(h) ==
  /\ h \in RemovableHomes
  /\ HasParent(h) /\ exists[h]
  /\ \A k \in Homes: (HasParent(k) /\ Parent(k) = h) => ~exists[k]
  /\ exists' = [exists EXCEPT ![h] = FALSE]
  /\ creation' = [creation EXCEPT ![h] = NoChoice]
  /\ own' = [own EXCEPT ![h] = NoChoice]
  /\ shaped' = [shaped EXCEPT ![h] = [c \in Classes |-> Unset]]
  /\ tree' = [tree EXCEPT ![h] = [c \in Classes |-> Absent(h)]]
  /\ event' = NoEvent
  /\ UNCHANGED << manifest, current, store, refs, journal, lost, edits >>

-----------------------------------------------------------------------------
\* MRC-5

\* @command SetHomeCacheDescription
\* @port commands/CacheCommand (`cache set <class> <mode>`, `cache profile`)
\* Writes the home's own layer and nothing else. The creation-time choice for
\* the class was recorded in that same file (MRC-8), so writing the class
\* replaces it: the description stays refinable for the life of the home. A
\* mode the home cannot honour is refused where it is written (disabled here).
SetHomeCacheDescription(h, c, m) ==
  /\ exists[h]
  /\ edits < MaxDescriptionEdits
  /\ m \in HomeModes \cup {Unset}
  /\ Honourable(h, m)
  /\ (own[h][c] # m \/ creation[h][c] # Unset)
  /\ own' = [own EXCEPT ![h][c] = m]
  /\ creation' = [creation EXCEPT ![h][c] = Unset]
  /\ edits' = edits + 1
  /\ event' = NoEvent
  /\ UNCHANGED << exists, manifest, current, shaped, tree, store, refs,
                  journal, lost >>

-----------------------------------------------------------------------------
\* MRC-8

\* A link is placed only for a tree the parent holds (which may itself be the
\* parent's link to ITS parent).
ParentHolds(h, c) == HasParent(h) /\ tree[Parent(h)][c].kind # "absent"

\* The tree a slot has the instant its home is shaped to mode m. Only a link
\* is placed by the shaping itself; every other mode starts absent and is
\* filled by the action that owns that mode (install, materialize, first use).
\* SHARE_WITH_SOURCE is External's rejected option, for the private mode.
ClonedTree(h, c, m) ==
  IF m = "link" THEN (IF ParentHolds(h, c) THEN LinkTo(h) ELSE Absent(h))
  ELSE IF m = "private" /\ CloneToolchainPolicy = "SHARE_WITH_SOURCE"
    THEN Installed(Parent(h), current[c])
  ELSE Absent(h)

\* @command CloneHomeWithCacheProfile
\* @port store/HomeCloner + commands/HomeCommand (clone); skt ticket new
\* The new home's own file is its parent's, copied with the rest of the home;
\* the creation-time choice is recorded over it and wins. Each class is then
\* shaped as its effective mode says -- HomeCloner.SKIPPED_DIRS becomes the
\* description's answer -- and the shape is written to the new home's record.
\* The clone writes no lazy_artifacts key: see DefersUnbuiltArtifacts.
CloneHomeWithCacheProfile(h, choice) ==
  LET p == Parent(h)
      inherited == [c \in Classes |->
                      IF creation[p][c] # Unset THEN creation[p][c] ELSE own[p][c]]
      cr == [creation EXCEPT ![h] = choice]
      o  == [own EXCEPT ![h] = inherited]
      to(c) == CarriedOut(c, ResolveWith(cr, o, h, c).mode)
  IN
  /\ HasParent(h) /\ exists[p] /\ ~exists[h]
  /\ choice \in CreationChoiceSet
  /\ exists' = [exists EXCEPT ![h] = TRUE]
  /\ creation' = cr
  /\ own' = o
  /\ shaped' = [shaped EXCEPT ![h] = [c \in Classes |-> to(c)]]
  /\ tree' = [tree EXCEPT ![h] = [c \in Classes |-> ClonedTree(h, c, to(c))]]
  /\ event' = NoEvent
  /\ UNCHANGED << manifest, current, store, refs, journal, lost, edits >>

\* A write attempt on a class tree that is already there: a rebuild
\* (`sync --force-scripts`), a build or a prune run in home h. The tree is
\* then a build of the inputs as they are now. A materialized tree is not
\* rebuilt in place -- a changed input is a new store entry, and a forced
\* rebuild over unchanged inputs materializes the entry again.
WriteOwnClassTree(h, c) ==
  /\ exists[h]
  /\ tree[h][c].kind \in {"installed", "firstuse"}
  /\ tree' = [tree EXCEPT ![h][c].fp = current[c]]
  /\ event' = [type |-> "write", by |-> h, into |-> tree[h][c].owner, class |-> c]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store,
                  refs, journal, lost, edits >>

\* The tree a link ends at, through at most two links.
LinkEnd(h, c) ==
  IF tree[h][c].kind # "link" THEN tree[h][c]
  ELSE IF tree[Parent(h)][c].kind # "link" THEN tree[Parent(h)][c]
  ELSE tree["root"][c]

\* @command RefuseWriteThroughLink
\* @port policy/CacheGuard, asked by the pm backends and by build / sync /
\*       prune when they reach a linked class
\* The same attempt on a linked class. Each backend asks AFTER its own
\* presence check: a tool the link already provides, built from the inputs as
\* they are now, is reported present and nothing is refused or written. A
\* write is what is refused: nothing changes anywhere and the refusal names
\* the home and the class. WRITE_THROUGH follows the link.
RefuseWriteThroughLink(h, c) ==
  LET end == LinkEnd(h, c)
      present == OwnTree(end) /\ Content(end) = current[c]
  IN
  /\ exists[h]
  /\ tree[h][c].kind = "link"
  /\ event' = [type |-> IF present THEN "present"
                        ELSE IF LinkWritePolicy = "REFUSE" THEN "refused"
                        ELSE "write",
               by |-> h, into |-> tree[h][c].owner, class |-> c]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree,
                  store, refs, journal, lost, edits >>

\* Today's behaviour for a private class: the home installs it itself.
InstallPrivately(h, c) ==
  /\ exists[h]
  /\ shaped[h][c] = "private"
  /\ tree[h][c].kind = "absent"
  /\ tree' = [tree EXCEPT ![h][c] = Installed(h, current[c])]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store,
                  refs, journal, lost, edits >>

\* A lazy class is provisioned by the first command that needs it (the cold
\* shim), in the home that used it.
FirstUseOfLazyClass(h, c) ==
  /\ exists[h]
  /\ shaped[h][c] = "lazy"
  /\ tree[h][c].kind = "absent"
  /\ tree' = [tree EXCEPT ![h][c] = FirstUsed(h, current[c])]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store,
                  refs, journal, lost, edits >>

-----------------------------------------------------------------------------
\* MRC-7 (skill-script) and MRC-9 (uv-tools, npm): the same three actions, one
\* slot each. pm and tools have no entry of their own (StoreClasses).

HasStoreEntries(c) == c \in StoreClasses \/ SharedScope = "EVERY_CLASS"

\* A reference record is live while its home's tree is the copy it names.
Live(r) ==
  /\ exists[r[1]]
  /\ tree[r[1]][r[2]].kind = "materialized"
  /\ tree[r[1]][r[2]].from = r[3]

Referenced(c, f) == \E r \in refs: r[2] = c /\ r[3] = f /\ Live(r)

\* The records home h holds for slot c: a home holds one entry per slot.
RefsOf(h, c) == {r \in refs: r[1] = h /\ r[2] = c}

\* @command BuildIntoSharedStore
\* @port store/SharedStore.publish + pm/SkillScriptBackend (PipBackend, NpmBackend)
\* A miss: a home whose class resolves to shared builds the entry for the
\* current key. NEW_ENTRY_PER_FINGERPRINT writes a key that was not there and
\* touches nothing else. EDIT_IN_PLACE is the name-keyed store: when an entry
\* for another fingerprint exists the build lands in IT.
BuildIntoSharedStore(h, c) ==
  LET f == current[c]
      old == {g \in Fingerprints \ {f}: store[c][g] # NoEntry}
  IN
  /\ exists[h]
  /\ HasStoreEntries(c)
  /\ Target(h, c) = "shared"
  /\ store[c][f] = NoEntry
  /\ IF StoreWritePolicy = "EDIT_IN_PLACE" /\ old # {}
       THEN \E g \in old: store' = [store EXCEPT ![c][g] = f]
       ELSE store' = [store EXCEPT ![c][f] = f]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree,
                  refs, journal, lost, edits >>

\* @command MaterializeFromSharedStore
\* @port store/SharedStore.materialize (copy-on-write into the home, paths
\*       re-anchored), SharedUvTool / SharedNpmTree (repair, then verify)
\* A hit: the home takes a copy of the entry for the current key, and both
\* sides record the reference. Also the re-materialization after a key change,
\* which releases the old entry.
\*
\* IT CAN REFUSE. A tree that cannot be re-anchored into this home (a compiled
\* file that names the build directory, a shebang past the kernel's limit, a
\* version that cannot be resolved before installing, a copy that fails its
\* check) is not placed: the home installs the slot itself, releases any
\* reference, and the shape record lists the tree as kept private. The class
\* stays shaped shared. USE_BUILDERS_TREE places the entry anyway.
MaterializeFromSharedStore(h, c) ==
  LET f == current[c]
      builder == IF HasParent(h) THEN Parent(h) ELSE h
  IN
  /\ exists[h]
  /\ HasStoreEntries(c)
  /\ shaped[h][c] = "shared"
  /\ (tree[h][c].kind = "absent" \/ Content(tree[h][c]) # f)
  /\ IF f \in Unrelocatable
       THEN /\ tree' = [tree EXCEPT ![h][c] =
                 Installed(IF UnrelocatableFallback = "INSTALL_PRIVATELY"
                             THEN h ELSE builder, f)]
            /\ refs' = refs \ RefsOf(h, c)
       ELSE /\ store[c][f] # NoEntry
            /\ tree' = [tree EXCEPT ![h][c] = Materialized(h, f, store[c][f])]
            /\ refs' = (refs \ RefsOf(h, c)) \cup {<< h, c, f >>}
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store,
                  journal, lost, edits >>

\* @command PruneSharedStore
\* @port commands/CacheCommand (`cache store prune`)
\* An entry with no live reference goes, with its reference records. A dead
\* record -- its home removed, its tree gone -- holds nothing back.
PruneSharedStore(c, f) ==
  LET dead == \E r \in refs: r[2] = c /\ r[3] = f /\ ~Live(r) IN
  /\ store[c][f] # NoEntry
  /\ (PrunePolicy = "UNREFERENCED_ONLY" => ~Referenced(c, f))
  /\ store' = [store EXCEPT ![c][f] = NoEntry]
  /\ refs' = {r \in refs: ~(r[2] = c /\ r[3] = f)}
  /\ event' = [type |-> IF dead THEN "pruned-dead" ELSE "pruned",
               by |-> "root", into |-> "root", class |-> c]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree,
                  journal, lost, edits >>

-----------------------------------------------------------------------------
\* MRC-11

\* PROOF BEFORE DELETE. A tree may be removed only when it can be had again:
\* it is an unchanged copy of an entry the store still holds, or it is a build
\* of the inputs as they are now (every tool's lock row names the fingerprint
\* its inputs hash to), or the parent home holds the same tree.
Proven(h, c) ==
  LET t == tree[h][c] IN
  \/ ~OwnTree(t)
  \/ t.kind = "materialized" /\ store[c][t.from] # NoEntry
  \/ t.kind # "materialized" /\ t.fp = current[c]
  \/ /\ HasParent(h)
     /\ OwnTree(tree[Parent(h)][c])
     /\ Content(tree[Parent(h)][c]) = Content(t)

\* THE PLAN, read from the disk every time: what `cache apply` would do to one
\* slot. A dry run prints it and a real run carries out exactly it.
\*   to link    -- an own tree is removed once proven; the link is placed where
\*                 the parent holds the tree, and the slot is declared-absent
\*                 where it does not
\*   to shared  -- an own tree that is a build of the current key is published
\*                 as the entry when there is none, and becomes the entry's
\*                 copy; a tree that differs, or cannot be relocated, is KEPT
\*                 PRIVATE; from a link or nothing the slot is left for the
\*                 backend, which takes the store
\*   to private -- an own tree stays and its store reference is released
\*   to lazy, none -- an own tree is removed once proven
\* REFUSED, whole slot, nothing changed: a slot apply does not reshape
\* (NotReshapedByApply) unless it is ProvisionsFromLink, and a tree no proof
\* covers.
\* MRC-21 (#504, MAN-5). The ONE move apply makes in a slot it otherwise
\* leaves alone: a home that holds the slot as a link (for repos, a record
\* that reads the parent's checkout) and whose description now says private or
\* shared is GIVEN a tree of its own. Nothing is removed by it. This is the
\* remedy the refusal of a write through that link prints; before MRC-21 the
\* refusal printed `cache set` alone and apply refused the slot.
ProvisionsFromLink(h, c) ==
  /\ c \in NotReshapedByApply
  /\ tree[h][c].kind = "link"
  /\ Target(h, c) \in {"private", "shared"}

PlanApply(h, c) ==
  LET m == Target(h, c)
      t == tree[h][c]
      f == current[c]
      removes == OwnTree(t) /\ m \in {"link", "lazy", "none"}
      new == IF ProvisionsFromLink(h, c) THEN Installed(h, f) ELSE
             CASE m = "link" ->
                    IF ParentHolds(h, c) THEN LinkTo(h) ELSE Absent(h)
               [] m = "private" ->
                    IF OwnTree(t) THEN Installed(h, Content(t)) ELSE Absent(h)
               [] m = "shared" ->
                    IF ~OwnTree(t) THEN Absent(h)
                    ELSE IF Content(t) = f /\ f \notin Unrelocatable
                      THEN Materialized(h, f, IF store[c][f] # NoEntry
                                               THEN store[c][f] ELSE f)
                    ELSE Installed(h, Content(t))
               [] OTHER -> Absent(h)
  IN [outcome |->
        IF m = shaped[h][c] THEN "nothing"
        ELSE IF c \in NotReshapedByApply /\ ApplyScope = "MOVABLE_CLASSES"
                /\ ~ProvisionsFromLink(h, c)
          THEN "refuse"
        ELSE IF removes /\ ~Proven(h, c) /\ ApplyDeletePolicy = "PROVEN_ONLY"
          THEN "refuse"
        ELSE "apply",
      to |-> m,
      tree |-> new,
      loses |-> removes /\ ~Proven(h, c),
      publishes |-> new.kind = "materialized" /\ store[c][f] = NoEntry]

PlannedEvent(outcome) ==
  CASE outcome = "apply"  -> "planned-apply"
    [] outcome = "refuse" -> "planned-refuse"
    [] OTHER              -> "planned-nothing"

\* The reshape of one slot, PER-CLASS ATOMIC. This step is the apply as far as
\* its last rename: the journal holds the slot as it was, the trees are moved
\* (the old one aside, not deleted) and the record is written. Nothing else
\* runs until CommitApply or RecoverInterruptedApply ends it. A refusal is an
\* outcome: nothing changes.
StartApply(h, c) ==
  LET p == PlanApply(h, c)
      f == current[c]
  IN
  /\ exists[h]
  /\ p.outcome # "nothing"
  /\ IF p.outcome = "refuse"
       THEN /\ event' = [type |-> "apply-refused", by |-> h, into |-> h, class |-> c]
            /\ UNCHANGED << shaped, tree, store, refs, journal >>
       ELSE /\ journal' = [home |-> h, class |-> c, shaped |-> shaped[h][c],
                           tree |-> tree[h][c], loses |-> p.loses]
            /\ shaped' = IF ShapeRecordPolicy = "NOT_WRITTEN_BY_APPLY"
                           THEN shaped
                           ELSE [shaped EXCEPT ![h][c] = p.to]
            /\ tree' = [tree EXCEPT ![h][c] = p.tree]
            /\ store' = IF p.publishes THEN [store EXCEPT ![c][f] = f] ELSE store
            /\ refs' = (refs \ RefsOf(h, c))
                         \cup (IF p.tree.kind = "materialized"
                                 THEN {<< h, c, p.tree.from >>} ELSE {})
            /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, lost, edits >>

\* @command LinkClassToParentHome
\* @port policy/CacheReshaper (`cache apply`, target mode link)
\* An EXISTING home's slot becomes a declared link: a tree the home held is
\* removed once proven, and a symbolic reference to the parent's is placed
\* where the parent holds one.
LinkClassToParentHome(h, c) ==
  /\ Target(h, c) = "link"
  /\ StartApply(h, c)

\* @command ApplyCacheDescription
\* @port commands/CacheCommand (`cache apply`) + policy/CacheReshaper
\* Reshape one slot of an existing home to the mode it resolves to. To link is
\* LinkClassToParentHome above.
ApplyCacheDescription(h, c) ==
  /\ Target(h, c) # "link"
  /\ StartApply(h, c)

\* Every step of the slot succeeded: the tree renamed aside is deleted and the
\* journal is cleared. Only now is anything gone for good.
CommitApply ==
  /\ journal # NoJournal
  /\ lost' = (lost \/ journal.loses)
  /\ journal' = NoJournal
  /\ event' = [type |-> "applied", by |-> journal.home, into |-> journal.home,
               class |-> journal.class]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree,
                  store, refs, edits >>

\* The apply was killed. The next `cache apply` undoes it from the journal
\* BEFORE it plans: the slot is as it was -- tree, record and reference. (A
\* published entry stays: it is immutable and now unreferenced.) IN_PLACE has
\* no journal to undo from: the record was never written and the tree stays
\* where the kill left it.
RecoverInterruptedApply ==
  LET h == journal.home
      c == journal.class
      old == journal.tree
  IN
  /\ journal # NoJournal
  /\ shaped' = [shaped EXCEPT ![h][c] = journal.shaped]
  /\ IF ApplyAtomicity = "JOURNALLED"
       THEN /\ tree' = [tree EXCEPT ![h][c] = old]
            /\ refs' = (refs \ RefsOf(h, c))
                         \cup (IF old.kind = "materialized"
                                 THEN {<< h, c, old.from >>} ELSE {})
       ELSE UNCHANGED << tree, refs >>
  /\ journal' = NoJournal
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, store, lost, edits >>

\* `cache apply --dry-run`: plans and changes nothing. FROM_DESCRIPTION is a
\* dry run that compares the description with the record and never reads the
\* disk, so it promises a reshape the real run refuses.
DryRunApply(h, c) ==
  LET real == PlanApply(h, c).outcome
      said == IF DryRunPolicy = "SAME_PLANNER" THEN real
              ELSE IF Target(h, c) = shaped[h][c] THEN "nothing" ELSE "apply"
  IN
  /\ h \in DryRunHomes
  /\ exists[h]
  /\ event' = [type |-> PlannedEvent(said), by |-> h, into |-> h, class |-> c]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree,
                  store, refs, journal, lost, edits >>

\* A declared artifact that is not built is NORMAL in this home (MRC-8,
\* MRC-11): some class is lazy or left out, or the home is not the operator
\* root. The tier default replaced the `lazy_artifacts` key `home clone` used
\* to write; `home verify`, `home repair` and `cache describe` read this.
DefersUnbuiltArtifacts(h) ==
  \/ \E c \in Classes: Effective(h, c) \in {"lazy", "none"}
  \/ HasParent(h)

\* The remark the shape record and the report carry for a slot.
DeclaredAbsent(h, c) == shaped[h][c] = "link" /\ tree[h][c].kind = "absent"
KeptPrivate(h, c)    == shaped[h][c] = "shared" /\ tree[h][c].kind = "installed"

\* @command ReportCacheCost
\* @result per slot: mode, applied, in_sync, remark, plan
\* @port commands/CacheCommand (`cache report`, and the MRC-11 fields of
\*       `cache describe`) + store/DiskProbe
\* What the home holds against what its description says. READ-ONLY: it
\* measures and prints, and no variable changes.
CacheReport(h) ==
  [c \in Classes |->
     [mode    |-> Effective(h, c),
      applied |-> shaped[h][c],
      in_sync |-> Target(h, c) = shaped[h][c],
      remark  |-> IF DeclaredAbsent(h, c) THEN "declared-absent"
                  ELSE IF KeptPrivate(h, c) THEN "kept-private"
                  ELSE "none",
      plan    |-> PlanApply(h, c).outcome]]

ReportCacheCost(h) ==
  /\ exists[h]
  /\ UNCHANGED vars

-----------------------------------------------------------------------------
Next ==
  \/ /\ journal = NoJournal
     /\ \/ \E l \in ManifestLayers, c \in Classes, m \in ManifestModes \cup {Unset}:
             EditManifestCacheDescription(l, c, m)
        \/ \E c \in Classes: ChangeFingerprint(c)
        \/ \E h \in Homes, c \in Classes, m \in Modes \cup {Unset}:
             SetHomeCacheDescription(h, c, m)
        \/ \E h \in Homes, choice \in CreationChoiceSet:
             CloneHomeWithCacheProfile(h, choice)
        \/ \E h \in Homes: RemoveHome(h) \/ ReportCacheCost(h)
        \/ \E h \in Homes, c \in Classes:
             \/ LinkClassToParentHome(h, c)
             \/ WriteOwnClassTree(h, c)
             \/ RefuseWriteThroughLink(h, c)
             \/ InstallPrivately(h, c)
             \/ FirstUseOfLazyClass(h, c)
             \/ BuildIntoSharedStore(h, c)
             \/ MaterializeFromSharedStore(h, c)
             \/ ApplyCacheDescription(h, c)
             \/ DryRunApply(h, c)
        \/ \E c \in Classes, f \in Fingerprints: PruneSharedStore(c, f)
  \/ CommitApply
  \/ RecoverInterruptedApply

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* (1) PRECEDENCE. What the resolver answers is decided by a layer that says
\* something this home can honour, no MORE specific layer says anything, and
\* the mode is that layer's. Stated as a property of the answer, not as a
\* second copy of the cascade.
EffectiveModeIsTheMostSpecificLayerSet ==
  \A h \in Homes, c \in Classes:
    exists[h] =>
      LET r == ResolveEffectiveCacheMode(h, c) IN
      /\ LayerApplies(creation, own, r.layer, h, c)
      /\ r.mode = LayerValue(creation, own, r.layer, h, c)
      /\ \A i \in 1..6:
           i < LayerRank(r.layer) =>
             ~LayerApplies(creation, own, LayerOrder[i], h, c)

\* (2a) STORE IMMUTABILITY. An entry is written once, under the fingerprint of
\* the bytes it holds, and is never modified: so at every instant the bytes of
\* entry (c, f) hash to f. A changed fingerprint is another key.
StoreEntryIsNeverModifiedInPlace ==
  \A c \in Classes, f \in Fingerprints:
    store[c][f] # NoEntry => store[c][f] = f

\* (2b) NO HOME WRITES ANOTHER HOME'S TREE. Reach is observable only at the
\* instant of the write (External.WritesThroughOneHomeReachNoOtherHome gives
\* the reason), so this reads the witness of the last write.
NoHomeWritesAnotherHomesTree ==
  (event # NoEvent /\ event.type = "write") => event.into = event.by

\* (3) A SHARED TREE IS ITS STORE ENTRY'S BYTES, AND ITS HOME'S OWN. The copy a
\* home received hashes to the key it asked for, and the home owns it.
MaterializedTreeMatchesItsStoreEntryAndIsOwned ==
  \A h \in Homes, c \in Classes:
    tree[h][c].kind = "materialized" =>
      /\ tree[h][c].fp = tree[h][c].from
      /\ tree[h][c].owner = h
      /\ shaped[h][c] = "shared"

\* (3b, MRC-7/9/11) ...OR THE CLASS IS KEPT PRIVATE. A slot shaped shared holds
\* nothing yet, the copy of its entry, or a tree this home built itself
\* because the entry could not be placed here. It never holds a tree that is
\* another home's.
ASharedClassHoldsItsEntryOrATreeOfItsOwn ==
  \A h \in Homes, c \in Classes:
    shaped[h][c] = "shared" =>
      /\ tree[h][c].kind \in {"absent", "materialized", "installed"}
      /\ tree[h][c].owner = h

\* (3c, MRC-9) PM AND TOOLS ARE NEVER SHARED THROUGH THE STORE. A slot with no
\* store entry of its own has none, is never materialized, and is never
\* shaped shared: under a description that says shared it is shaped private.
OnlyStoreClassesAreSharedThroughTheStore ==
  \A c \in Classes \ StoreClasses:
    /\ \A f \in Fingerprints: store[c][f] = NoEntry
    /\ \A h \in Homes: /\ shaped[h][c] # "shared"
                       /\ tree[h][c].kind # "materialized"

\* (4a) A LINK IS ONLY EVER DECLARED: where there is a link, the home was
\* shaped to mode link, and it names the parent home and nothing else. The
\* converse does NOT hold (MRC-8): a slot shaped link whose parent held no
\* such tree is absent, and that is a legal, reported state.
ALinkIsPresentOnlyIfDeclared ==
  \A h \in Homes, c \in Classes:
    tree[h][c].kind = "link" =>
      /\ shaped[h][c] = "link"
      /\ HasParent(h) /\ tree[h][c].owner = Parent(h)

\* (4b) ...AND NEVER WRITTEN THROUGH: a write attempt on a linked class is
\* refused, or finds the tool present and writes nothing. (That neither
\* changes anything is the action's UNCHANGED.)
AWriteAttemptOnALinkIsRefused ==
  (/\ event # NoEvent
   /\ event.type \in {"write", "refused", "present"}
   /\ tree[event.by][event.class].kind = "link")
    => event.type # "write"

\* (5) External.NoOwnedSurfaceNamesAnotherHome, RESTATED FOR DECLARED LINKS.
\* No class tree in a home is another home's tree -- except a declared link.
\* SHARE_WITH_SOURCE fails here exactly as it fails External's invariant.
NoTreeNamesAnotherHomeUnlessDeclaredLink ==
  \A h \in Homes, c \in Classes:
    tree[h][c].owner # h =>
      /\ tree[h][c].kind = "link"
      /\ shaped[h][c] = "link"

\* (6) PRUNE REMOVES ONLY UNREFERENCED ENTRIES: the entry a home's tree was
\* materialized from is still in the store for as long as that tree stands.
PruneRemovesOnlyUnreferencedEntries ==
  \A h \in Homes, c \in Classes:
    tree[h][c].kind = "materialized" => store[c][tree[h][c].from] # NoEntry

\* (6b, MRC-11) THE SAME, READ FROM THE STORE'S SIDE. Every materialized tree
\* has its reference record, no live record names an entry that is gone, and
\* a record does not outlive its entry.
AStoreEntryIsNotReclaimedWhileReferenced ==
  /\ \A h \in Homes, c \in Classes:
       tree[h][c].kind = "materialized" => << h, c, tree[h][c].from >> \in refs
  /\ \A r \in refs: store[r[2]][r[3]] # NoEntry

\* (7) NONE IS ABSENT; LAZY IS ABSENT UNTIL FIRST USE, and first use is the
\* only thing that provisions it.
NoneAndLazyAreAbsentUntilFirstUse ==
  \A h \in Homes, c \in Classes:
    /\ shaped[h][c] = "none" => tree[h][c].kind = "absent"
    /\ shaped[h][c] = "lazy" => tree[h][c].kind \in {"absent", "firstuse"}
    /\ tree[h][c].kind = "firstuse" => shaped[h][c] = "lazy"

\* (8) PROFILE FULL IS TODAY'S BEHAVIOUR, per class: a class no layer speaks
\* for resolves to private, and a private class is absent or installed by its
\* own home -- no link, nothing taken from the store.
ProfileFullIsTodaysBehaviour ==
  \A h \in Homes, c \in Classes:
    exists[h] =>
      /\ ResolveEffectiveCacheMode(h, c).layer = "default" => Effective(h, c) = "private"
      /\ shaped[h][c] = "private" =>
           /\ tree[h][c].kind \in {"absent", "installed"}
           /\ tree[h][c].owner = h

\* (8, whole system) For CacheInternal_full.cfg, where the only creation
\* choice is `full` and no description is ever edited: every class of every
\* home is private and nothing is ever in the store.
NothingBeyondTodaysBehaviour ==
  /\ \A h \in Homes, c \in Classes:
       exists[h] =>
         /\ shaped[h][c] = "private"
         /\ tree[h][c].kind \in {"absent", "installed"}
         /\ tree[h][c].owner = h
  /\ \A c \in Classes, f \in Fingerprints: store[c][f] = NoEntry
  /\ refs = {}

\* The modes a home is shaped to are ones a home can honour, and a home that
\* does not exist has no shape and no tree.
ShapeIsAlwaysAModeTheResolverGave ==
  \A h \in Homes, c \in Classes:
    /\ exists[h] => (shaped[h][c] \in Modes /\ Honourable(h, shaped[h][c]))
    /\ ~exists[h] => (shaped[h][c] = Unset /\ tree[h][c] = Absent(h))

\* (9, MRC-11) PROOF BEFORE DELETE. No apply ever deleted a tree that nothing
\* could give back: a slot holding one is refused whole.
ApplyNeverDeletesUniqueContent ==
  ~lost

\* (10, MRC-11) IDEMPOTENCE. Straight after an apply of a slot, its plan is
\* empty: a second run has nothing to do.
ApplyingTwiceChangesNothing ==
  (event # NoEvent /\ event.type = "applied") =>
    PlanApply(event.by, event.class).outcome = "nothing"

\* (11, MRC-11; restated by MRC-21) `cache apply` NEVER MOVES OR REMOVES WHAT
\* IT DOES NOT OWN: a checkout (the repos class), a unit tree, a declared cache
\* directory. The one apply such a slot takes is ProvisionsFromLink: the slot
\* held a link, so the home held no bytes of its own for it, and it holds a
\* tree of its own afterwards. Read from the journal, which holds the slot as
\* it was for exactly as long as the apply is in flight.
ApplyNeverReshapesAnUnmovableClass ==
  (journal # NoJournal /\ journal.class \in NotReshapedByApply) =>
    /\ journal.tree.kind = "link"
    /\ OwnTree(tree[journal.home][journal.class])

\* (12, MRC-11) A DRY RUN IS THE REAL RUN'S PLAN: what --dry-run said of a
\* slot is what an apply would do to it now.
ADryRunIsTheRealRunsPlan ==
  (event # NoEvent /\ event.type \in {"planned-apply", "planned-refuse", "planned-nothing"}) =>
    event.type = PlannedEvent(PlanApply(event.by, event.class).outcome)

\* (13, MRC-11) ATOMIC PER SLOT. Whether an apply finished, was refused or was
\* killed and undone, every slot is in ONE shape: its tree is one its recorded
\* mode allows. Never the new tree under the old record.
ShapeAllows(m, kind) ==
  CASE m = "private" -> kind \in {"absent", "installed"}
    [] m = "shared"  -> kind \in {"absent", "materialized", "installed"}
    [] m = "link"    -> kind \in {"absent", "link"}
    [] m = "lazy"    -> kind \in {"absent", "firstuse"}
    [] OTHER         -> kind = "absent"

AnInterruptedApplyLeavesTheOldShapeOrTheNew ==
  \A h \in Homes, c \in Classes: ShapeAllows(shaped[h][c], tree[h][c].kind)

\* REACH PROBES, expected to FAIL under the healthy constants.

\* A removed home's reference is dead, and prune does reclaim the entry it
\* named: PruneRemovesOnlyUnreferencedEntries is not "prune never removes".
ProbeNoEntryADeadReferenceNamesIsReclaimed ==
  ~(event # NoEvent /\ event.type = "pruned-dead")

\* One class, two slots, one description: one slot is the store's copy and
\* the other is the home's own tree, kept private.
ProbeNoClassIsPartMaterializedPartOwned ==
  ~(\E h \in Homes: \E c, d \in Classes:
      /\ c # d
      /\ shaped[h][c] = "shared" /\ shaped[h][d] = "shared"
      /\ tree[h][c].kind = "materialized"
      /\ tree[h][d].kind = "installed")

\* A link is declared and absent: the parent held no such tree.
ProbeADeclaredLinkIsNeverAbsent ==
  ~(\E h \in Homes, c \in Classes: DeclaredAbsent(h, c))

=============================================================================
