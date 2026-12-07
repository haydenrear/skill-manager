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
\*   creation[h][c] -- the mode chosen on the command that created h
\*                     (--cache-profile / --cache c=m), or Unset
\*   own[h][c]      -- the [cache] table in h's home.policy.toml, or Unset
\*   manifest[l][c] -- the [cache] table of the project / mono-repo / owning
\*                     unit manifest, or Unset
\*   current[c]     -- the install fingerprint the class's inputs hash to NOW
\*   shaped[h][c]   -- the mode h's tree for c was last made to match (by the
\*                     clone that created h, or by a later `cache apply`)
\*   tree[h][c]     -- what is on disk: kind, the home that owns the bytes, and
\*                     for a materialized tree the store key it came from and
\*                     the fingerprint of the bytes it received
\*   store[c][f]    -- the per-user store entry keyed (c, f): the fingerprint
\*                     of the bytes it holds, or NoEntry
\*   event          -- what the LAST action did when it was a write attempt on
\*                     an existing class tree: the write (by whom, into whose
\*                     tree) or the refusal. Every other action clears it.
\*   edits          -- how many description edits have happened (bound only)
\*
\* DESCRIPTION AND SHAPE ARE TWO THINGS. `cache set` and a manifest edit change
\* what a class RESOLVES to; nothing on disk moves until `cache apply` (MRC-5
\* "describes and reports; nothing acts on the description", MRC-11). So the
\* shape invariants are stated over shaped[h][c] -- the mode the tree was last
\* made to match -- and ShapeIsAlwaysAModeTheResolverGave ties shaped back to
\* the resolver through the two actions that set it.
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
\*
\* NO CASE ADAPTERS. The @command annotations name the production path each
\* ticket ships; the executable pins are the ticket's unit tests and the
\* agentic-cache graph. No graph node, pytest job or CI step is state here.
\*
\* SCOPE. One chain root <- project <- worktree, one project, one mono-repo,
\* one owning unit per class. Not modelled: [[cache.dir]] declared directories
\* (a class like any other), the classes' different store KEYS (MRC-9: each is
\* "a fingerprint" here), path repair after materialization, `cache report`
\* (read-only), `cache apply --dry-run`, the refusal of a reshape that would
\* lose unpublished work, and the repos class's git-worktree form (MRC-10).
\*
\* HOW TO RUN (from specs/desired_program_model):
\*   run_tlc.sh CacheInternal.tla CacheInternal.cfg                            -> No error
\*   run_tlc.sh CacheInternal.tla CacheInternal_chain.cfg                      -> No error
\*   run_tlc.sh CacheInternal.tla CacheInternal_layers.cfg                     -> No error
\*   run_tlc.sh CacheInternal.tla CacheInternal_full.cfg                       -> No error
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_undeclaredshare.cfg -> MUST FAIL
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_writethroughlink.cfg -> MUST FAIL
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_writethroughlink_reach.cfg -> MUST FAIL
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_inplacestore.cfg    -> MUST FAIL
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_prunereferenced.cfg -> MUST FAIL
\*   run_tlc.sh CacheInternal.tla CacheInternal_regression_ignorehomelayer.cfg -> MUST FAIL

EXTENDS Naturals, FiniteSets

CONSTANTS
  Homes,                \* a parent-closed subset of {"root","project","worktree"}
  Classes,              \* cache classes, e.g. {"skill-script", "uv-tools"}
  Fingerprints,         \* install fingerprints a class's inputs can hash to
  HomeModes,            \* modes `cache set` may write in this configuration
  ManifestModes,        \* modes a project/mono-repo/unit manifest may declare
  CreationChoices,      \* subset of {"none","full","cheap","override"}
  CheapLinkClasses,     \* classes the built-in `cheap` profile links (rest: lazy)
  MaxDescriptionEdits,  \* bound on description edits (state-space bound only)
  Unset, NoEntry, NoFp, NoEvent,
  ResolverPolicy,
  CloneToolchainPolicy,
  LinkWritePolicy,
  StoreWritePolicy,
  PrunePolicy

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

VARIABLES exists, creation, own, manifest, current, shaped, tree, store,
          event, edits

vars == << exists, creation, own, manifest, current, shaped, tree, store,
           event, edits >>

-----------------------------------------------------------------------------
\* Trees

TreeKinds == {"absent", "installed", "firstuse", "materialized", "link"}

Absent(h)       == [kind |-> "absent",       owner |-> h, from |-> NoFp, fp |-> NoFp]
Installed(o)    == [kind |-> "installed",    owner |-> o, from |-> NoFp, fp |-> NoFp]
FirstUsed(h)    == [kind |-> "firstuse",     owner |-> h, from |-> NoFp, fp |-> NoFp]
\* A symbolic reference: the bytes are the PARENT home's.
LinkTo(h)       == [kind |-> "link", owner |-> Parent(h), from |-> NoFp, fp |-> NoFp]
\* Copy-on-write out of entry (c, key): h owns the copy; `bytes` is what the
\* entry held at that instant.
Materialized(h, key, bytes) ==
  [kind |-> "materialized", owner |-> h, from |-> key, fp |-> bytes]

TypeOK ==
  /\ exists \in [Homes -> BOOLEAN]
  /\ creation \in [Homes -> [Classes -> Modes \cup {Unset}]]
  /\ own \in [Homes -> [Classes -> Modes \cup {Unset}]]
  /\ manifest \in [ManifestLayers -> [Classes -> Modes \cup {Unset}]]
  /\ current \in [Classes -> Fingerprints]
  /\ shaped \in [Homes -> [Classes -> Modes \cup {Unset}]]
  /\ tree \in [Homes -> [Classes ->
        [kind: TreeKinds, owner: Homes,
         from: Fingerprints \cup {NoFp}, fp: Fingerprints \cup {NoFp}]]]
  /\ store \in [Classes -> [Fingerprints -> Fingerprints \cup {NoEntry}]]
  /\ event \in {NoEvent}
        \cup [type: {"write"}, by: Homes, into: Homes, class: Classes]
        \cup [type: {"refused"}, by: Homes, into: Homes, class: Classes]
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
  /\ UNCHANGED << exists, creation, own, current, shaped, tree, store >>

\* The class's inputs change (a script tree is edited, a pin moves): the
\* fingerprint is a different one.
ChangeFingerprint(c) ==
  /\ \E f \in Fingerprints \ {current[c]}: current' = [current EXCEPT ![c] = f]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, shaped, tree, store, edits >>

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
  /\ UNCHANGED << exists, manifest, current, shaped, tree, store >>

-----------------------------------------------------------------------------
\* MRC-8

\* The tree a class has the instant its home is shaped to mode m. Only a link
\* is placed by the shaping itself; every other mode starts absent and is
\* filled by the action that owns that mode (install, materialize, first use).
\* SHARE_WITH_SOURCE is External's rejected option, for the private mode.
ClonedTree(h, m) ==
  IF m = "link" THEN LinkTo(h)
  ELSE IF m = "private" /\ CloneToolchainPolicy = "SHARE_WITH_SOURCE"
    THEN Installed(Parent(h))
  ELSE Absent(h)

\* @command CloneHomeWithCacheProfile
\* @port store/HomeCloner + commands/HomeCommand (clone); skt ticket new
\* The new home's own file is its parent's, copied with the rest of the home;
\* the creation-time choice is recorded over it and wins. Each class is then
\* shaped as its effective mode says -- HomeCloner.SKIPPED_DIRS becomes the
\* description's answer.
CloneHomeWithCacheProfile(h, choice) ==
  LET p == Parent(h)
      inherited == [c \in Classes |->
                      IF creation[p][c] # Unset THEN creation[p][c] ELSE own[p][c]]
      cr == [creation EXCEPT ![h] = choice]
      o  == [own EXCEPT ![h] = inherited]
  IN
  /\ HasParent(h) /\ exists[p] /\ ~exists[h]
  /\ choice \in CreationChoiceSet
  /\ exists' = [exists EXCEPT ![h] = TRUE]
  /\ creation' = cr
  /\ own' = o
  /\ shaped' = [shaped EXCEPT ![h] = [c \in Classes |-> ResolveWith(cr, o, h, c).mode]]
  /\ tree' = [tree EXCEPT ![h] =
                [c \in Classes |-> ClonedTree(h, ResolveWith(cr, o, h, c).mode)]]
  /\ event' = NoEvent
  /\ UNCHANGED << manifest, current, store, edits >>

\* @command LinkClassToParentHome
\* @port policy/CacheReshaper (`cache apply`, target mode link)
\* An EXISTING home's class becomes a declared link: whatever tree the home
\* had is removed and a symbolic reference to the parent's is placed.
LinkClassToParentHome(h, c) ==
  /\ exists[h]
  /\ Effective(h, c) = "link"
  /\ shaped[h][c] # "link"
  /\ shaped' = [shaped EXCEPT ![h][c] = "link"]
  /\ tree' = [tree EXCEPT ![h][c] = LinkTo(h)]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, store, edits >>

\* A write attempt on a class tree that is already there: a rebuild
\* (`sync --force-scripts`), a build or a prune run in home h. A materialized
\* tree is not rebuilt in place -- a changed input is a new store entry.
WriteOwnClassTree(h, c) ==
  /\ exists[h]
  /\ tree[h][c].kind \in {"installed", "firstuse"}
  /\ event' = [type |-> "write", by |-> h, into |-> tree[h][c].owner, class |-> c]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree, store, edits >>

\* @command RefuseWriteThroughLink
\* @port pm backends + commands (build / sync / prune) reaching a linked class
\* The same attempt on a linked class. REFUSE: nothing changes anywhere and
\* the refusal names the home and the class. WRITE_THROUGH follows the link.
RefuseWriteThroughLink(h, c) ==
  /\ exists[h]
  /\ tree[h][c].kind = "link"
  /\ event' = [type |-> IF LinkWritePolicy = "REFUSE" THEN "refused" ELSE "write",
               by |-> h, into |-> tree[h][c].owner, class |-> c]
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree, store, edits >>

\* Today's behaviour for a private class: the home installs it itself.
InstallPrivately(h, c) ==
  /\ exists[h]
  /\ shaped[h][c] = "private"
  /\ tree[h][c].kind = "absent"
  /\ tree' = [tree EXCEPT ![h][c] = Installed(h)]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store, edits >>

\* A lazy class is provisioned by the first command that needs it (the cold
\* shim), in the home that used it.
FirstUseOfLazyClass(h, c) ==
  /\ exists[h]
  /\ shaped[h][c] = "lazy"
  /\ tree[h][c].kind = "absent"
  /\ tree' = [tree EXCEPT ![h][c] = FirstUsed(h)]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store, edits >>

-----------------------------------------------------------------------------
\* MRC-7 (skill-script) and MRC-9 (uv-tools, npm, tools, pm): the same three
\* actions, one class each.

Referenced(c, f) ==
  \E h \in Homes: tree[h][c].kind = "materialized" /\ tree[h][c].from = f

\* @command BuildIntoSharedStore
\* @port store/SharedStore + pm/SkillScriptBackend (PipBackend, NpmBackend)
\* A miss: a home whose class resolves to shared builds the entry for the
\* current fingerprint. NEW_ENTRY_PER_FINGERPRINT writes a key that was not
\* there and touches nothing else. EDIT_IN_PLACE is the name-keyed store: when
\* an entry for another fingerprint exists the build lands in IT.
BuildIntoSharedStore(h, c) ==
  LET f == current[c]
      old == {g \in Fingerprints \ {f}: store[c][g] # NoEntry}
  IN
  /\ exists[h]
  /\ Effective(h, c) = "shared"
  /\ store[c][f] = NoEntry
  /\ IF StoreWritePolicy = "EDIT_IN_PLACE" /\ old # {}
       THEN \E g \in old: store' = [store EXCEPT ![c][g] = f]
       ELSE store' = [store EXCEPT ![c][f] = f]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree, edits >>

\* @command MaterializeFromSharedStore
\* @port store/SharedStore (copy-on-write into the home, paths re-anchored)
\* A hit: the home takes a copy of the entry for the current fingerprint. Also
\* the re-materialization after a fingerprint change, which is what releases
\* the old entry.
MaterializeFromSharedStore(h, c) ==
  LET f == current[c] IN
  /\ exists[h]
  /\ shaped[h][c] = "shared"
  /\ store[c][f] # NoEntry
  /\ (tree[h][c].kind = "absent" \/ tree[h][c].from # f)
  /\ tree' = [tree EXCEPT ![h][c] = Materialized(h, f, store[c][f])]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, store, edits >>

\* @command PruneSharedStore
\* @port commands/CacheCommand (`cache store prune`)
PruneSharedStore(c, f) ==
  /\ store[c][f] # NoEntry
  /\ (PrunePolicy = "UNREFERENCED_ONLY" => ~Referenced(c, f))
  /\ store' = [store EXCEPT ![c][f] = NoEntry]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, shaped, tree, edits >>

-----------------------------------------------------------------------------
\* MRC-11

\* @command ApplyCacheDescription
\* @port commands/CacheCommand (`cache apply`) + policy/CacheReshaper
\* Reshape one class of an existing home to its effective mode. To link is
\* LinkClassToParentHome above. To shared reclaims the home's copy only once
\* the store entry is there to take its place. To private makes a real copy
\* owned by this home. To lazy or none removes the tree.
ApplyCacheDescription(h, c) ==
  LET m == Effective(h, c)
      f == current[c]
  IN
  /\ exists[h]
  /\ m # shaped[h][c]
  /\ m # "link"
  /\ (m = "shared" => store[c][f] # NoEntry)
  /\ shaped' = [shaped EXCEPT ![h][c] = m]
  /\ tree' = [tree EXCEPT ![h][c] =
       CASE m = "shared"  -> Materialized(h, f, store[c][f])
         [] m = "private" -> Installed(h)
         [] OTHER         -> Absent(h)]
  /\ event' = NoEvent
  /\ UNCHANGED << exists, creation, own, manifest, current, store, edits >>

-----------------------------------------------------------------------------
Next ==
  \/ \E l \in ManifestLayers, c \in Classes, m \in ManifestModes \cup {Unset}:
       EditManifestCacheDescription(l, c, m)
  \/ \E c \in Classes: ChangeFingerprint(c)
  \/ \E h \in Homes, c \in Classes, m \in Modes \cup {Unset}:
       SetHomeCacheDescription(h, c, m)
  \/ \E h \in Homes, choice \in CreationChoiceSet:
       CloneHomeWithCacheProfile(h, choice)
  \/ \E h \in Homes, c \in Classes:
       \/ LinkClassToParentHome(h, c)
       \/ WriteOwnClassTree(h, c)
       \/ RefuseWriteThroughLink(h, c)
       \/ InstallPrivately(h, c)
       \/ FirstUseOfLazyClass(h, c)
       \/ BuildIntoSharedStore(h, c)
       \/ MaterializeFromSharedStore(h, c)
       \/ ApplyCacheDescription(h, c)
  \/ \E c \in Classes, f \in Fingerprints: PruneSharedStore(c, f)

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

\* (4a) A LINK IS ONLY EVER DECLARED: there is a link exactly where the home
\* was shaped to mode link, and it names the parent home and nothing else.
ALinkIsPresentIffDeclared ==
  \A h \in Homes, c \in Classes:
    /\ (tree[h][c].kind = "link") <=> (shaped[h][c] = "link")
    /\ tree[h][c].kind = "link" =>
         /\ HasParent(h) /\ tree[h][c].owner = Parent(h)

\* (4b) ...AND NEVER WRITTEN THROUGH: an attempt on a linked class is a
\* refusal. (That the refusal changes nothing is the action's UNCHANGED.)
AWriteAttemptOnALinkIsRefused ==
  (event # NoEvent /\ tree[event.by][event.class].kind = "link")
    => event.type = "refused"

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

\* The modes a home is shaped to are ones a home can honour, and a home that
\* does not exist has no shape and no tree.
ShapeIsAlwaysAModeTheResolverGave ==
  \A h \in Homes, c \in Classes:
    /\ exists[h] => (shaped[h][c] \in Modes /\ Honourable(h, shaped[h][c]))
    /\ ~exists[h] => (shaped[h][c] = Unset /\ tree[h][c] = Absent(h))

=============================================================================
