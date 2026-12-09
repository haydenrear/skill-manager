# Cache and plugin-enablement slices: notes for the epic agent

Two new slice modules in `specs/desired_program_model/`, each with its own
configurations. Neither edits `External.tla`, and neither holds a test-graph
node, pytest job or CI step as state (`semantic_model_rule`).

- `CacheInternal.tla`: MRC-5, MRC-7, MRC-8, MRC-9, MRC-11.
- `PluginEnablementInternal.tla`: MRC-4.

## How to run

`run_tlc.sh` changes into the module's directory, so the existing script works
unchanged:

```
bash specs/program_model/run_tlc.sh specs/desired_program_model/CacheInternal.tla specs/desired_program_model/CacheInternal.cfg
```

TLC writes `states/` beside the module (gitignored). The outcomes below were
taken with the same jar and arguments plus `-metadir` pointing outside the
worktree; `run_tlc.sh` itself was not run, to avoid creating `states/` under a
directory another agent was working in.

## What each ticket must make true

### MRC-4 (`PluginEnablementInternal`)

| Must hold | Action | Invariant |
| --- | --- | --- |
| The most specific home's enablement is the only one in force for a checkout | `RegisterHomePlugins` | `OneHookRegistrationPerRefreshedSession` |
| No enablement names a plugin no marketplace lists | `PruneStaleEnablements` | `NoEnablementNamesAnUnlistedPluginAfterPrune` |
| The hook reports the home owning the working directory | `SessionStart` | `HookReportsTheHomeOwningTheWorkingDirectory` |
| A duplicate load prints nothing | `SessionStart` | `ASessionPrintsAtMostOneStatus` |

### MRC-5 (`CacheInternal`)

- Actions: `SetHomeCacheDescription`, `ResolveEffectiveCacheMode` (an operator
  returning `[mode, layer]`, which is what `cache describe` prints per class).
- Invariant: `EffectiveModeIsTheMostSpecificLayerSet`.
- A mode a home cannot honour is refused where it is written
  (`SetHomeCacheDescription` is disabled for `link` on the root home).
- MRC-5 changes no shape: `SetHomeCacheDescription` leaves `shaped`, `tree` and
  `store` unchanged.

### MRC-7 (`CacheInternal`, class skill-script)

- Actions: `BuildIntoSharedStore`, `MaterializeFromSharedStore`,
  `PruneSharedStore`.
- Invariants: `StoreEntryIsNeverModifiedInPlace`,
  `MaterializedTreeMatchesItsStoreEntryAndIsOwned`,
  `PruneRemovesOnlyUnreferencedEntries`, and
  `NoTreeNamesAnotherHomeUnlessDeclaredLink` (a materialized tree is owned by
  its home, so it satisfies the rule without an exception).

### MRC-8 (`CacheInternal`)

- Actions: `CloneHomeWithCacheProfile`, `LinkClassToParentHome`,
  `RefuseWriteThroughLink`; also `InstallPrivately` and `FirstUseOfLazyClass`
  for the private and lazy modes.
- Invariants: `NoTreeNamesAnotherHomeUnlessDeclaredLink` (the restatement of
  External's `NoOwnedSurfaceNamesAnotherHome` for declared links),
  `ALinkIsPresentIffDeclared`, `AWriteAttemptOnALinkIsRefused`,
  `NoHomeWritesAnotherHomesTree`, `NoneAndLazyAreAbsentUntilFirstUse`,
  `ProfileFullIsTodaysBehaviour`, and `NothingBeyondTodaysBehaviour` (checked
  in `CacheInternal_full.cfg` only).

### MRC-9 (`CacheInternal`, classes uv-tools, npm, tools, pm)

- The same three store actions and invariants as MRC-7, for more members of
  `Classes`. The model adds nothing class-specific: each class's store key is
  "a fingerprint". The ticket's own obligation is that a tree it cannot
  relocate safely stays private, which the model expresses only as "a class
  need not be set to shared".

### MRC-11 (`CacheInternal`)

- Actions: `ApplyCacheDescription`, plus `LinkClassToParentHome` for the
  to-link move.
- Invariants: every shape invariant above must survive a reshape, and
  `ShapeIsAlwaysAModeTheResolverGave`.
- Moving to shared requires the store entry to exist first ("reclaims the
  private copy once the store entry is verified").
- `ReportCacheCost` is read-only and not modelled.

## Manifest entries to add to `spec_manifest.yaml`

All outcomes below are from TLC 2.19 on this machine.

| module | cfg | expectation | observed |
| --- | --- | --- | --- |
| CacheInternal | CacheInternal.cfg | pass | No error, 52,520 distinct states, 8-13s |
| CacheInternal | CacheInternal_chain.cfg | pass | No error, 93,270 distinct states, 9-13s |
| CacheInternal | CacheInternal_layers.cfg | pass | No error, 111,172 distinct states, 8-20s |
| CacheInternal | CacheInternal_full.cfg | pass | No error, 4,512 distinct states, 1-2s |
| CacheInternal | CacheInternal_regression_undeclaredshare.cfg | regression-fails:NoTreeNamesAnotherHomeUnlessDeclaredLink | violated |
| CacheInternal | CacheInternal_regression_writethroughlink.cfg | regression-fails:AWriteAttemptOnALinkIsRefused | violated |
| CacheInternal | CacheInternal_regression_writethroughlink_reach.cfg | regression-fails:NoHomeWritesAnotherHomesTree | violated |
| CacheInternal | CacheInternal_regression_inplacestore.cfg | regression-fails:StoreEntryIsNeverModifiedInPlace | violated |
| CacheInternal | CacheInternal_regression_prunereferenced.cfg | regression-fails:PruneRemovesOnlyUnreferencedEntries | violated |
| CacheInternal | CacheInternal_regression_ignorehomelayer.cfg | regression-fails:EffectiveModeIsTheMostSpecificLayerSet | violated |
| PluginEnablementInternal | PluginEnablementInternal.cfg | pass | No error, 10,446 distinct states, 2-4s |
| PluginEnablementInternal | PluginEnablementInternal_regression_additive.cfg | regression-fails:OneHookRegistrationPerRefreshedSession | violated |
| PluginEnablementInternal | PluginEnablementInternal_regression_stalekept.cfg | regression-fails:NoEnablementNamesAnUnlistedPluginAfterPrune | violated |
| PluginEnablementInternal | PluginEnablementInternal_regression_rootskt.cfg | regression-fails:HookReportsTheHomeOwningTheWorkingDirectory | violated |

Each regression configuration lists `TypeOK` and the one named invariant, so
the named invariant is the one TLC reports. Each differs from the healthy
constants in exactly one policy constant.

The three passing `CacheInternal` configurations are bounded differently on
purpose; no single one covers everything:

- `CacheInternal.cfg`: two classes, root and project, one description edit.
- `CacheInternal_chain.cfg`: one class, root, project and worktree, every
  creation choice, one description edit.
- `CacheInternal_layers.cfg`: one class, root and project, every mode at every
  layer, two description edits.

Two classes over the three-home chain with two edits did not finish in three
minutes, so it is not a configuration.

## Consistency with `External.tla`

- External's `CloneToolchainPolicy = "SHARE_WITH_SOURCE"` is the same constant
  value here, and it fails the restated invariant the same way.
  `External_regression_sharedtoolchain.cfg` stays an expected violation.
- External's `ToolchainRootsAreNeverShared` and
  `NoOwnedSurfaceNamesAnotherHome` are absolute. `CacheInternal` narrows them
  for one case only: a link the description declares and the linking home
  cannot write through. When MRC-8 edits External, its `home[h].toolchain`
  needs a value for a declared link that those two invariants exempt, and no
  other change.
- The plan's `conflict_keys.tla` for these tickets name `External.tla/...` and
  `CliPinInternal.tla/provisioned-from-store`. If the slices live in these new
  modules instead, those keys and each ticket's `validation.tlc` line need
  updating.

## Ambiguities in the plan and what was chosen

1. **Creation-time choice against the home's own layer.** The definition lists
   them as two layers; MRC-8 says the choice is recorded "as the new home's own
   layer"; MRC-11 says the description stays refinable. Chosen: `creation` and
   `own` are two layers and creation wins, but `cache set` for a class clears
   that class's creation choice. Otherwise a creation choice could never be
   changed.
2. **Does a new home inherit its parent's own layer?** Not stated. Chosen: yes.
   `home clone` copies the parent's home file (with its creation choices folded
   in), and the creation choice is applied over it. Without this, the two
   layers in item 1 could never both be set. If the clone should start with an
   empty own layer, drop `inherited` in `CloneHomeWithCacheProfile`.
3. **Description and shape lag.** `cache set` changes what a class resolves
   to; nothing moves until `cache apply`. So "a link is present iff the
   effective mode is link" cannot hold between the two. Chosen: shape
   invariants are stated over `shaped[h][c]`, the mode the tree was last made
   to match, which only clone and apply set from the resolver.
4. **A layer saying `link` for a home with no parent.** A project, mono-repo or
   unit manifest can say `link`, and the root home has no parent. Chosen: a
   mode a home cannot honour does not reach it; the resolver falls through to
   the next layer. Writing `link` into the root's own layer is refused.
5. **Which homes the project layer governs.** Chosen: the project home and the
   worktree homes below it, not the root home.
6. **What the built-in `cheap` profile contains.** The plan says "heavy
   classes are links or absent". Chosen: `cheap` links the classes in the
   constant `CheapLinkClasses` and makes the rest lazy.
7. **What a private class looks like right after a clone.** MRC-8 says
   "private copies as today"; today the clone skips the toolchain roots and
   re-provisions. Chosen: absent after the clone, then `InstallPrivately`.
8. **What counts as a reference for prune.** Chosen: a home's materialized
   tree references the entry it came from for as long as the tree stands, even
   though the copy is copy-on-write. This follows MRC-7's "the artifact DAG
   records the store entry as the tree's input". A home releases an old entry
   by re-materializing or reshaping.
9. **Rebuilding a materialized tree in place.** Not stated. Chosen: not
   possible; a changed input is a new store entry.
10. **Stale enablements still load hooks (MRC-4).** The plan says they name a
    plugin no marketplace lists and that old copies sit in the plugin cache.
    Chosen: such an enablement still counts as a hook registration a session
    loads, which is why pruning matters to the one-hook invariant.
11. **Prune ordering (MRC-4).** Chosen: `PruneStaleEnablements` runs only after
    the home has registered its marketplace, as one `refresh-plugins` would.

## Not modelled

`[[cache.dir]]` declared directories, per-class store keys, path repair after
materialization, `cache report`, `cache apply --dry-run`, the refusal of a
reshape that would lose unpublished work, the `repos` class's git-worktree
form (MRC-10), removing a home, and the `home doctor`-style report.

## What the epic agent's model pass changed (MRC-0, 2026-12-07)

The slices above were written before the tickets; this pass brought them to
the merged code. `results/epic-monorepo-cache/model-pass/README.md` maps each
reported difference to the element named here.

### `CacheInternal`

- A member of `Classes` is one SLOT, not a whole class: the store is keyed
  per slot. `StoreClasses` are the classes the store may hold; `repos` and the
  package-manager bundle are never shared through it
  (`OnlyStoreClassesAreSharedThroughTheStore`).
- Store entries carry a fingerprint and `refs`, the references homes hold.
  `PruneSharedStore` reclaims an entry only when no live home references it
  (`AStoreEntryIsNotReclaimedWhileReferenced`); a removed home's reference is
  dead and its entry is reclaimed.
- A tree that cannot be relocated is installed privately and never placed in
  the store (`UnrelocatableFallback`).
- `ALinkIsPresentIffDeclared` became `ALinkIsPresentOnlyIfDeclared`: a
  declared link can be absent (deferred artifacts, a class not yet built).
- `cache apply` is modelled: `PlanApply`, `StartApply`, `CommitApply`,
  `RecoverInterruptedApply`, `DryRunApply`. It deletes a tree only when the
  content is proven to exist elsewhere (`ApplyNeverDeletesUniqueContent`),
  is idempotent (`ApplyingTwiceChangesNothing`), never moves or removes a
  tree of a class it does not own (`ApplyNeverReshapesAnUnmovableClass`; since
  MRC-21 the one apply such a slot takes is `ProvisionsFromLink`, which gives
  a link-held slot a tree of its own and removes nothing), plans a dry run with the real
  run's planner (`ADryRunIsTheRealRunsPlan`), and journals
  (`AnInterruptedApplyLeavesTheOldShapeOrTheNew`).
- The shape record is written by clone AND by apply (`ShapeRecordPolicy`).
- New configurations: `_store`, `_apply`, `_proof` (healthy), ten regressions,
  two reach probes. The healthy configurations use one fingerprint; two-key
  coverage is in `_store` and `_proof`.

### `PluginEnablementInternal`

- Enablement is read per PLACE (the checkout root or a subdirectory) and the
  most specific enablement REPLACES a less specific one; it is overridden, not
  removed (`ALessSpecificEnablementIsOverriddenNotRemoved`).
- A prune removes only its own marketplace's enablements
  (`APruneRemovesOnlyItsOwnMarketplacesEnablements`).
- The hook reports the home owning the working directory unless the
  environment names one; a session prints at most one status.
- `OneHookRegistrationInASubdirectoryToo` is a FINDING the code does not
  satisfy (MRC-4-DF-01), declared `finding-fails`.
