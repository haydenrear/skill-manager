# Mono-repo slice of the desired model: notes for the epic agent

Three sibling slice modules, in the style of `CliPinInternal` and
`GitHistoryInternal`. No case adapters; no test node or CI step is state.

| Module | Holds | Tickets |
| --- | --- | --- |
| `MonoRepoInternal.tla` | one home's records: membership, names, member commits, derived data, hook count | MRC-6, MRC-10, MRC-12 (record half), MRC-14 |
| `MonoRepoSyncInternal.tla` | where the checkout lives in root > project > worktree, and how edits travel: publish, home sync, close-out, removal | MRC-10 (layout), MRC-12 |
| `MonoRepoBuildInternal.tla` | pinned runner, targets as artifacts, freshness oracle, runner output store across two checkouts | MRC-13 (MRC-14: a workflow is a target) |

The split is by state space, not by ticket: one module with all three was a
product of independent dimensions. `SyncMonoRepo` therefore appears twice, as
the record reconcile (`MonoRepoInternal`) and as the one move of the checkout
(`MonoRepoSyncInternal`).

## What each ticket must make true

**MRC-6.** Action `InstallUnitFromRepoPath`. Invariant
`ASubpathInstallKeepsItsGitIdentity`: the record is GIT with the repository and
the subpath, never LOCAL_DIR.

**MRC-10.** Actions `InstallMonoRepo`, `LoadMemberUnit`, `ResolveBareName`
(`MonoRepoInternal`); `InstallMonoRepo`, `ProvisionHomeCheckout`
(`MonoRepoSyncInternal`). Invariants:
- `MembershipIsExactlyTheListedSet`, `AMemberRecordNamesItsRepositoryAndPath`
- `ABareNameResolvesOnlyWhenUnambiguous`, `AQualifiedNameIsNeverRefused`
- `TheCheckoutLivesWhereTheLayoutSays` (case 1: no home holds a copy; case 2:
  primary clone in the root, worktree / link / clone / none below)
- `OneObjectStoreServesEveryHome`, `AWorktreeIsDetachedUntilEdited`,
  `ALinkAlwaysHasACheckoutToRead`, `NothingIsWrittenThroughALink`

**MRC-12.** Actions `SyncMonoRepo` (both modules), `PublishMonoRepo`,
`SyncHomeToParent`, `CloseOutHome`, `RemovePrimaryClone`. Invariants:
- `NoMemberIsApartFromItsRepository` (reconcile is one step with the checkout move)
- `APublishIsExactlyOneCommit`
- `CloseOutNeverStrandsBranchCommits`, `HeldBackEditsAreNeverDestroyed`
- `ThePrimaryCloneOutlivesItsWorktrees`, `UnpublishedWorkIsNeverDestroyed`

**MRC-13.** Actions `DeclareRepoBuildRunner`, `RunRepoBuildTask`,
`FinishRepoBuildTask`. Invariants: `EachTargetIsOneArtifactOfThePinnedRunner`,
`FreshnessIsTheRunnersAnswer`, `CheckoutsOfOneRepositoryShareTheRunnerStore`,
`TheStoreHoldsOneEntryPerKey`, `ModeNoneHoldsNothing`.

**MRC-14.** Operator `DerivedFrom` (annotated `@command DeriveMonoRepoData`),
applied inside `InstallMonoRepo` and `SyncMonoRepo`. Invariants
`DerivedDataIsNeverStale`, `InstallingAMonoRepoAddsNoHook`. `RunRepoWorkflow`
has no action of its own: a workflow is the target `workflows:<name>` and runs
through `RunRepoBuildTask`.

## Entries to register

`spec_manifest.yaml` does not list slice modules today (`CliPinInternal` and
`GitHistoryInternal` are registered only in `README.md`), so the shape below is
a proposal; the same lines belong in the README's slice section.

```yaml
slice_models:
  - {module: MonoRepoInternal, cfg: MonoRepoInternal.cfg, expectation: pass}
  - {module: MonoRepoInternal, cfg: MonoRepoInternal_regression_localdir.cfg,    expectation: "regression-fails:ASubpathInstallKeepsItsGitIdentity"}
  - {module: MonoRepoInternal, cfg: MonoRepoInternal_regression_recursive.cfg,   expectation: "regression-fails:MembershipIsExactlyTheListedSet"}
  - {module: MonoRepoInternal, cfg: MonoRepoInternal_regression_memberpin.cfg,   expectation: "regression-fails:NoMemberIsApartFromItsRepository"}
  - {module: MonoRepoInternal, cfg: MonoRepoInternal_regression_firstmatch.cfg,  expectation: "regression-fails:ABareNameResolvesOnlyWhenUnambiguous"}
  - {module: MonoRepoInternal, cfg: MonoRepoInternal_regression_derivedonce.cfg, expectation: "regression-fails:DerivedDataIsNeverStale"}
  - {module: MonoRepoInternal, cfg: MonoRepoInternal_regression_addshook.cfg,    expectation: "regression-fails:InstallingAMonoRepoAddsNoHook"}
  - {module: MonoRepoSyncInternal, cfg: MonoRepoSyncInternal.cfg,               expectation: pass}
  - {module: MonoRepoSyncInternal, cfg: MonoRepoSyncInternal_projectisrepo.cfg, expectation: pass}
  - {module: MonoRepoSyncInternal, cfg: MonoRepoSyncInternal_regression_percommit.cfg,        expectation: "regression-fails:APublishIsExactlyOneCommit"}
  - {module: MonoRepoSyncInternal, cfg: MonoRepoSyncInternal_regression_unmergedcloseout.cfg, expectation: "regression-fails:CloseOutNeverStrandsBranchCommits"}
  - {module: MonoRepoSyncInternal, cfg: MonoRepoSyncInternal_regression_removeprimary.cfg,    expectation: "regression-fails:ThePrimaryCloneOutlivesItsWorktrees"}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal.cfg,         expectation: pass}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal_link.cfg,    expectation: pass}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal_private.cfg, expectation: pass}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal_none.cfg,    expectation: pass}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal_regression_ownhash.cfg,          expectation: "regression-fails:FreshnessIsTheRunnersAnswer"}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal_regression_percheckoutstore.cfg, expectation: "regression-fails:CheckoutsOfOneRepositoryShareTheRunnerStore"}
  - {module: MonoRepoBuildInternal, cfg: MonoRepoBuildInternal_probe_concurrent.cfg,            expectation: "regression-fails:ProbeTwoCheckoutsNeverBuildOneKeyAtOnce"}  # reach probe
```

Checked 2026-12-07 with the home's `tlc2`. Largest passing runs:
`MonoRepoInternal.cfg` 45,316 distinct states, `MonoRepoSyncInternal.cfg`
86,523 (about 5 s; over the advisory `max_distinct_states: 50000`), every other
config under 5,000. Both modules also exceed the advisory 6-variable heuristic
(7 and 9), mostly ghost and outcome variables.

## Where the plan was ambiguous, and what the model chose

1. **MRC-10 `desired_actions` still names `RefuseMemberNameCollision`,** but the
   REVISED text makes `<repo>/<unit>` the identity and drops `--adopt`. The
   model has no install-time refusal: two repositories (or a repository and a
   standalone unit) may hold the same bare name, and the refusal is at lookup,
   `ResolveBareName` returning REFUSED. The action name in the plan should
   change to match.
2. **MRC-14 `desired_actions` (`DeriveMonoRepoSkill`, `RunRepoWorkflow`) predate
   the revision.** Modelled as derived data (`DeriveMonoRepoData`) and as a
   runner target; no skill and no `repo run`.
3. **When the derived data is regenerated.** "Regenerated when the manifest
   changes" could be lazy (stale until someone asks). The model takes the
   strong reading: it is rewritten in the same step that moves the checkout, so
   it is never observably stale. A lazy implementation needs a "stale" marker
   and a weaker invariant.
4. **A merge into a detached parent worktree.** `definitions.worktrees` says a
   worktree is detached "until something is edited". TLC found that a child's
   `home sync` into a still-detached parent moves the parent's HEAD with no
   edit there. The model puts the parent on its own branch when it receives a
   merge, so its close-out is then held to the same rule.
5. **A worktree below a private clone.** The plan says every home below the
   root holds a git worktree of the primary clone, and also allows mode
   `private`. A child of a private clone cannot be a worktree of the primary
   (its parent's commits are not in that object store); the model allows it
   only `link` or `private`.
6. **Home sync through a link.** A link home has no checkout or branch. A child
   below it merges into the nearest ancestor that holds a checkout.
7. **What blocks removing the primary clone.** The plan names git worktrees.
   The model also blocks on a home that LINKS to the primary, and on commits in
   the clone the remote lacks (the single-repo unpushed-commits refusal).
8. **"Unpushed commits" at close-out.** The plan's rule is "commits the parent
   lacks", which is stricter than "unpublished": a published but unmerged
   branch still blocks close-out. Modelled as written.
9. **Syncing one member.** `sync <repo>/<unit>` is modelled as refused
   (disabled) rather than as a sync of the whole repository. Either satisfies
   `NoMemberIsApartFromItsRepository`.
10. **Runner store under `link`.** Taken from the cache definition: the worktree
    reads the primary's store and never writes it, so a miss there builds
    locally and is not archived. Under `private` the two checkouts do not share,
    by design. Whether re-pinning the runner invalidates the store is not
    measured; the model keeps it.
11. **Concurrent same-key builds** are a measured property of moon 2.6.8, not a
    skill-manager policy; `TheStoreHoldsOneEntryPerKey` is an assumption about
    the runner with a reach probe, not a regression constant.
12. **Bounds.** One standalone unit; one upstream move per repository; each
    child home makes one commit; the primary clone is not edited in place; no
    pull from a parent into a child (a child reaches the trunk through its own
    `SyncMonoRepo`); one target stands for all in the build module.

## What the epic agent's model pass changed (MRC-0, 2026-12-07)

`results/epic-monorepo-cache/model-pass/README.md` maps each reported
difference between these slices and the merged code to the element named here.

### `MonoRepoInternal`

- THE FLAT-NAME RULE, per home: `flat[d]` is who holds bare name `d` where
  names are flat. The unit installed first keeps it; a later unit with the
  same bare name is installed, addressable by its qualified name, and not
  projected. `AFlatNameIsHeldByOneInstalledUnit`,
  `ALaterInstallNeverTakesAFlatName`; constant `FlatName`.
- `DerivedDataIsNeverStale` now holds for the moves skill-manager makes.
  `MoveCheckoutOutside` (a commit made with git, a manifest edited in place)
  leaves the derived file stale; that is legal, and
  `ADerivedFileReportedCurrentIsCurrent` says it is reported.
  `RegenerateDerivedData` (`repo derive`) and the next sync restore it.
  Constants `DerivedReport`, `OutsideMoves`; configuration `_outside`.
- The derived data is one JSON file per mono-repo per home, not a skill and
  not a rendered reference.
- One standalone subpath unit is a stated bound, not the code's limit.

### `MonoRepoSyncInternal`

- Both layouts start with no record. `RecordProjectAsMonoRepo` is `project
  resolve` recording case 1 by itself; `InstallMonoRepo` and
  `InstallMonoRepoInChildHome` also stand for `project resolve` of a `repos`
  entry declared in the project manifest.
- An install run in a child home with no home above holding the repository is
  REFUSED and never writes the root home
  (`AChildHomeInstallNeverWritesTheRootHome`; constant `ChildInstall`).
- A LINK is a record on the repository, not a symbolic link.
- `SyncMonoRepo(h, byName)`: a bare `sync` restates a PROJECT-held checkout
  and does not move it; `sync <repo>` does
  (`ABareSyncNeverMovesTheProjectsOwnCheckout`; constant `BareSync`).
- `ReleaseMonoRepo` (`repo release`, `uninstall`/`remove` in a child home)
  follows the close-out rule. "Ahead" is literal: a pushed, unmerged branch
  still blocks (`ProbeAPushedBranchNeverBlocksCloseOut` is the reach probe).
- `RemovePrimaryClone` is stated as built: refused while a git worktree of it
  exists, a home links to it, or it holds commits no remote has.
- `SyncHomeToParent` merges into the nearest ancestor that holds a checkout,
  the project's own checkout included.

### `MonoRepoBuildInternal`

- Provisioning the runner is explicit (`ProvisioningIsExplicit`); freshness
  is the runner's answer, and skill-manager reports stale only after a failed
  run, otherwise unverifiable (`FreshnessIsTheRunnersAnswer`).
- The second checkout is a worktree or a separate clone (`SecondCheckout`,
  `_clone.cfg`); checkouts of one repository share the runner store by
  repository identity (`CheckoutsOfOneRepositoryShareTheRunnerStore`).
- A linked store is never written by the linking checkout; mode `none` caches
  nothing (`ModeNoneCachesNothing` replaces `ModeNoneHoldsNothing`).
