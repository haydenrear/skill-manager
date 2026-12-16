# Model pass for the monorepo-cache epic (MRC-0)

The desired model (`specs/desired_program_model`) brought to what the merged
code of the sixteen tickets does. Only the model was edited: no file under
`src/`, `test_graph/` or the plugin, and nothing under `specs/program_model`,
`specs/current` or `specs/.history`. Nothing was promoted.

Input: the 100 rows of
`results/epic-monorepo-cache/goals/GOAL-model-is-current/README.md`. Rows
acted on were read against `docs/cache-description.md`,
`docs/shared-store.md`, `docs/mono-repo.md` and the classes they name.

## Result

```
model currency: specs/desired_program_model at 85b6f3bf6ef7
(a) modules declared by the manifest: 16 of 16
(b) removed behaviour still modelled: 0 actions, 0 variables
(c) command families with no catalog entry: 0 of 30 (0 of 96 command paths)
(d) configurations declared: 187 of 187
    TLC ran 187: as declared 187; observed pass 43, violation 144, error 0, timeout 0
    tests: 11 passed in 1.88s
```

Command, from the repository root, on the committed tree:

```
python3 scripts/model_currency.py --model-dir specs/desired_program_model \
    --check --jobs 4 --timeout 600 --json results/epic-monorepo-cache/model-pass/final-check.json
```

Exit 0. The full output is `final-check.txt` and the machine reading is
`final-check.json`, both beside this file. Before the pass clause (d) read 153
of 154 as declared (the promotion configuration timed out) and the tests read
1 failed, 10 passed. The failing test was
`test_spec_manifests_parse.py::test_every_hand_authored_yaml_parses_and_the_manifests_are_shaped_right`,
on invalid YAML in `results/epic-monorepo-cache/deferred/MRC-14.yaml` and
`MRC-16.yaml`; both files were repaired on the epic branch before this pass,
and `uv run --with pytest pytest specs/desired_program_model/tests -q` reads
11 passed.

The host's load average was above 50 during the final run. Every slice
configuration finished in under a minute; the promotion configuration took
292.9 s there and 143.3 s when run with one other configuration.

## The promotion configuration (DEF-EPIC-002)

| | before | after |
| --- | --- | --- |
| constants | 23 constants; `ServerB = ServerA`, `ToolB = ToolA`, `SessionB = SessionA` | the same, unchanged |
| invariants | 54 | the same 54 |
| state constraint | none | `CONSTRAINT PromotionBound` |
| distinct states | 1,626,416 found when TLC was stopped; not exhausted | 98,315, exhausted |
| states generated | not recorded at the stop | 3,292,643 |
| verdict | none in 1800 s | no error; 131 s alone, 143 s beside one other configuration, 293 s under the final run's load |
| manifest expectation | `pass`, commented as not measured | `pass`, measured |

`PromotionBound` is defined at the end of `SkillManager.tla`:

- the gateway moves only while the project model is as `Init` left it, and
  the project model moves only while the gateway is quiet (no disclosure,
  deployment, error or init record);
- at most one CLI error is on record, and none once the project model has
  moved.

What the bound does not explore: a gateway deployment or disclosure beside a
changed project model, and two recorded CLI errors together. None of the 54
invariants reads `cli_errors`, and none reads both a gateway variable and
`project_model` (checked by following each invariant's definitions).
Collapsing constants alone was tried first and was not enough: one agent and
one unit still gave more than 900,000 distinct states after eight minutes on
two workers. The accepted model's copy (`specs/program_model`) was read and
not edited; it has no constraint and is unbounded still.

## What changed in the model

| module | change |
| --- | --- |
| `CacheInternal` | rewritten: slots, store classes, references and home removal, unrelocatable trees, `cache apply` with proof, journal and dry run, the persisted shape. 3 healthy, 10 regression and 2 probe configurations added. |
| `PluginEnablementInternal` | rewritten: enablement per place, most-specific-replaces, prune by own marketplace, environment carve-out, session id. 1 finding and 3 regression configurations added. |
| `MonoRepoBuildInternal` | rewritten: explicit provisioning, the runner's freshness answer, store by repository identity, a linked store is read-only, mode `none` caches nothing. 1 healthy, 4 regression and 2 probe configurations added. |
| `MonoRepoInternal` | the flat-name rule; derived data after an outside move, its report, and `RegenerateDerivedData`. 1 healthy, 2 regression and 1 probe configuration added. |
| `MonoRepoSyncInternal` | child-home install refusal; `project resolve` recording and declared `repos`; bare sync and a project-held checkout; `ReleaseMonoRepo`; the primary-clone refusal as built. 2 regression and 1 probe configuration added. |
| `SkillManager` | `GatewayQuiet`, `PromotionBound`. The CLI catalog line was already current (0 of 96). |
| `spec_manifest.yaml` | a row for every new configuration: 187 declared, was 154. |
| `README.md`, `CACHE_MODEL_NOTES.md`, `MONOREPO_MODEL_NOTES.md` | the six slice modules the epic added, one line each; what this pass changed. |

Every new invariant has a regression configuration that flips one constant and
fails it, and each is declared `regression-fails:<Invariant>` in the manifest.

## Disposition of the 100 rows

| disposition | rows |
| --- | --- |
| modelled | 44 |
| already true | 26 |
| superseded by later PR | 8 |
| not modelled | 22 |

No row is left "not modelled" where an invariant of the model asserts the
opposite of what the code does. The 22 are file syntax, wording, report
content, on-disk layout, stated bounds of a slice, coverage notes about the
cheap-checks slice, and two findings this pass could not act on (row 25,
comment text in two modules the epic did not change; row 26, tests under
`specs/program_model`).

One reading the code does not satisfy stays in the model as a declared
finding, not as a healthy invariant: `OneHookRegistrationInASubdirectoryToo`
(MRC-4-DF-01), `finding-fails` in
`PluginEnablementInternal_finding_subdirectory.cfg`.

| # | ticket | disposition | where, or why not |
| --- | --- | --- | --- |
| 1 | MRC-2 | already true | `CheapChecksInternal` and the two added slices are in the model as the ticket wrote them; now listed in the README. |
| 2 | MRC-2 | already true | Structure note: five actions live in `CheapChecksInternal`; nothing to change. |
| 3 | MRC-2 | already true | `CliPinInternal.ARefusalExitsNonZero` covers the shared-pin refusal; the moved-pin exit code stays unanchored (attribution note, no contrary statement). |
| 4 | MRC-2 | not modelled | Attribution bins, not behaviour: no model element asserts anything about them. |
| 5 | MRC-2 | already true | `GitHistoryInternal_finding_publishdryrun.cfg` declared `finding-fails`. |
| 6 | MRC-2 | already true | `GitHistoryInternal_finding_publishtrackedbytecode.cfg` declared `finding-fails`. |
| 7 | MRC-2 | not modelled | The publish slice has no rejected push or failed PR open: a bound of that slice (cheap-checks, #414), outside this epic's behaviour. |
| 8 | MRC-2 | not modelled | `CliShimPruner` keeping out-of-scope shims is a comment: the alternative never shipped, so no constant could flip. |
| 9 | MRC-2 | already true | `ClaimSharedCliRow`: floors are ones the installed version meets. |
| 10 | MRC-2 | already true | Pair group stops at clean-and-equal; value `compared`. |
| 11 | MRC-2 | already true | `sh_stale_block` is the shipped conservative reading. |
| 12 | MRC-2 | already true | Both cfg headers say they are not shipped defects. |
| 13 | MRC-2 | already true | `i_read`, `q_read`, `t_read`, `n_rehashed` are product state. |
| 14 | MRC-2 | not modelled | Coverage gap, not a code difference: `AnEditIsNeverHiddenBehindACommit` has no regression cfg. Left as reported. |
| 15 | MRC-2 | not modelled | Coverage gap, not a code difference: two invariants hold by construction. Left as reported. |
| 16 | MRC-2 | already true | DEF-MRC2-001: TLC exception after the probes report; the harness reads the violations, and the cfg runs as declared. |
| 17 | MRC-1 | already true | Registry server removed from `SkillManager.tla`; clause (b) reads 0. |
| 18 | MRC-1 | already true | `source_resolvable_units` and `ExposeUnitSource`. |
| 19 | MRC-1 | already true | Manifest expectation vocabulary as stated. |
| 20 | MRC-1 | already true | `MonoRepoBuildInternal_probe_concurrent.cfg` declared a probe; still as declared after the rewrite. |
| 21 | MRC-1 | already true | `tla_line` keys dropped. |
| 22 | MRC-1 | not modelled | `ExposeUnitSource` only grows the set: a stated bound of the catalog module; no invariant says a source cannot become unreachable. |
| 23 | MRC-1 | not modelled | The hidden `publish` tombstone: clause (c) skips hidden commands by design. |
| 24 | MRC-1 | modelled | `SkillManager.PromotionBound` + `CONSTRAINT` in `MC_program_promotion.cfg`: TLC now gives a verdict (see below). |
| 25 | MRC-1 | not modelled | DEF-MRC1-004 comment text ("byte-for-byte", `SkillManager.RecordHomeDrift`) in `ClaimantRefreshInternal` and `HomeIntegrityInternal`: comments in modules this epic did not change; left, still open. |
| 26 | MRC-1 | not modelled | DEF-MRC1-003 is about `specs/program_model/tests`, which this pass must not touch; it resolves at promotion. |
| 27 | MRC-4 | modelled | `PluginEnablementInternal`: `RegisterHomePlugins` under `RegistrationPolicy = "MOST_SPECIFIC_REPLACES"`, `InForce(k, place)`; `ALessSpecificEnablementIsOverriddenNotRemoved`; the subdirectory case is `OneHookRegistrationInASubdirectoryToo`, declared `finding-fails` (MRC-4-DF-01). |
| 28 | MRC-4 | modelled | `PluginEnablementInternal`: `PruneStaleEnablements`; `APruneRemovesOnlyItsOwnMarketplacesEnablements`; `NoEnablementNamesAnUnlistedPluginAfterPrune` in its own-marketplace and all-ancestors-refreshed forms. |
| 29 | MRC-4 | modelled | `PluginEnablementInternal`: `HookReportsTheHomeOwningTheWorkingDirectory` with the environment carve-out (`NoEnv`). |
| 30 | MRC-4 | modelled | `PluginEnablementInternal`: `SessionStart(k, place, env, id)`; `ASessionPrintsAtMostOneStatus` holds for a session that carries an id. |
| 31 | MRC-6 | already true | `MonoRepoInternal`: `ASubpathInstallKeepsItsGitIdentity`; the `file:` subdirectory case is named in SCOPE as LOCAL_DIR and outside the slice. |
| 32 | MRC-6 | modelled | `MonoRepoInternal`: one `standalone` unit is now a stated BOUND in SCOPE, not a claim about the code. |
| 33 | MRC-6 | not modelled | Where a subpath unit's checkout lives on disk: layout below the model's altitude. |
| 34 | MRC-6 | modelled | `MonoRepoInternal` SCOPE: a merge conflict in a subpath unit's sync changes nothing and has no state. |
| 35 | MRC-5 | not modelled | `CacheInternal` SCOPE: a parentless project home made by `project resolve` is not in the chain. No invariant says every project home has a parent; `Honourable(h, m)` refuses `link` in a home with no parent, as the code does. |
| 36 | MRC-5 | superseded by later PR | `lazy_artifacts` as a home-layer statement: the clone no longer writes the key; `CacheInternal` `DefersUnbuiltArtifacts` is the tier default that replaced it. |
| 37 | MRC-5 | not modelled | `CacheInternal` SCOPE: one owning unit per slot (a bound); home-wide resolution across disagreeing units is not explored. |
| 38 | MRC-5 | not modelled | `CacheInternal` SCOPE: which modes a class honours (`units` private only, `repos` not lazy) is validation of the description file. |
| 39 | MRC-5 | superseded by later PR | The mono-repo layer became reachable from the CLI at MRC-10. |
| 40 | MRC-5 | superseded by later PR | PR #487 states `repos = shared` at the mono-repo layer; `ProfileFullIsTodaysBehaviour` holds. |
| 41 | MRC-5 | not modelled | Spelling of profile selection (`use = "<name>"`): file syntax. |
| 42 | MRC-5 | not modelled | A refused table is skipped and listed under `problems`: diagnostics. |
| 43 | MRC-5 | already true | `cache` family in the catalog. |
| 44 | MRC-8 | modelled | `CacheInternal`: `ALinkIsPresentIffDeclared` replaced by `ALinkIsPresentOnlyIfDeclared`; `DeclaredAbsent`; probe `ProbeADeclaredLinkIsNeverAbsent`. |
| 45 | MRC-8 | superseded by later PR | PR #491 persists the shape; `CacheInternal` `ShapeRecordPolicy`, regressions `_shapenotstored`, `_shapenotstored_link`. |
| 46 | MRC-8 | modelled | `CacheInternal`: `RefuseWriteThroughLink` records "present" when the link end is current; the refusal is at the write. |
| 47 | MRC-8 | not modelled | Which message a cold shim prints under `none`: wording. |
| 48 | MRC-8 | modelled | `CacheInternal`: `ClonedTree` places only links at clone time; a `shared` slot starts absent and is filled by `MaterializeFromSharedStore` or the private fallback. |
| 49 | MRC-8 | modelled | `CacheInternal`: a member of `Classes` is one SLOT, so links are per slot. |
| 50 | MRC-7 | modelled | `CacheInternal`: the key is the abstract fingerprint `current[c]`, which stands for every keyed input; `BuildIntoSharedStore`. |
| 51 | MRC-7 | superseded by later PR | As row 45: the shape is recorded since #491; `ShapeRecordPolicy = "WRITTEN_BY_CLONE_AND_APPLY"`. |
| 52 | MRC-7 | modelled | `CacheInternal`: `MaterializeFromSharedStore` refusal branch for `Unrelocatable`; regression `_unrelocatableplaced`. |
| 53 | MRC-7 | modelled | `CacheInternal`: a forced rebuild re-materializes; `StoreEntryIsNeverModifiedInPlace`. |
| 54 | MRC-7 | modelled | `CacheInternal`: `refs`, `RemoveHome`, `PruneSharedStore`; `AStoreEntryIsNotReclaimedWhileReferenced`. (Staging directories are not modelled.) |
| 55 | MRC-7 | not modelled | File modes of materialized trees. |
| 56 | MRC-7 | not modelled | Which directories a build's capture covers (MRC-7-DF-02). |
| 57 | MRC-7 | modelled | `CacheInternal`: `Unrelocatable` trees are refused in any other home; path repair itself is named out of scope. |
| 58 | MRC-7 | already true | Closed by measurement: clause (c) reads 0 of 30 families, 0 of 96 command paths. |
| 59 | MRC-7 | not modelled | `CacheInternal` SCOPE: two homes building one key at once (one build is discarded). |
| 60 | MRC-10 | modelled | `MonoRepoInternal`: `flat`, `FlatAfter`; `AFlatNameIsHeldByOneInstalledUnit`, `ALaterInstallNeverTakesAFlatName`; regression `_lastinstalled`; probe `ProbeNoInstalledUnitIsLeftUnprojected`. |
| 61 | MRC-10 | modelled | `MonoRepoSyncInternal`: `InstallMonoRepoInChildHome`; `AChildHomeInstallNeverWritesTheRootHome`; regression `_installintoroot`. |
| 62 | MRC-10 | modelled | `MonoRepoInternal` SCOPE: install refusals that are not about names are disabled actions. |
| 63 | MRC-10 | superseded by later PR | PR #489 added the `repos` declaration: `MonoRepoSyncInternal` `InstallMonoRepo` / `InstallMonoRepoInChildHome` stand for `project resolve` of a declared entry, and `RecordProjectAsMonoRepo` for the case-1 recording. |
| 64 | MRC-10 | modelled | `MonoRepoSyncInternal` (LINK is a record, never a symbolic link) and `CacheInternal` SCOPE (`repos` is in `NotReshapedByApply`). |
| 65 | MRC-10 | not modelled | What `repo show` prints for provisioned dependencies: report content. |
| 66 | MRC-10 | superseded by later PR | PR #489 built removal: `MonoRepoSyncInternal` `RemovePrimaryClone` (worktree exists, a home links, unpushed commits), `ReleaseMonoRepo`; `ThePrimaryCloneOutlivesItsWorktrees`. |
| 67 | MRC-10 | superseded by later PR | PR #489: `ProvisionHomeCheckout` is how a child home gets a member; member publish works. |
| 68 | MRC-10 | not modelled | Which layer states the `repos` default is the content of a description; `CacheInternal` lets the mono-repo layer state any mode. |
| 69 | MRC-10 | already true | `repo` family in the catalog. |
| 70 | MRC-9 | modelled | `CacheInternal`: `StoreClasses`, `SharedScope`; `OnlyStoreClassesAreSharedThroughTheStore`; regression `_sharepm`. |
| 71 | MRC-9 | modelled | `CacheInternal`: `ASharedClassHoldsItsEntryOrATreeOfItsOwn`. |
| 72 | MRC-9 | modelled | `CacheInternal`: `tools` is not in `StoreClasses`; it has no entry of its own. |
| 73 | MRC-9 | modelled | `CacheInternal`: slots; probe `ProbeNoClassIsPartMaterializedPartOwned` (`_probe_mixedclass`). |
| 74 | MRC-9 | modelled | `CacheInternal`: `current[c]` moves with no edit to the description (the index answers a range). |
| 75 | MRC-12 | modelled | `MonoRepoSyncInternal`: `SyncMonoRepo(h, byName)`, `BareSync`; `ABareSyncNeverMovesTheProjectsOwnCheckout`; regression `_baresyncmoves`. |
| 76 | MRC-12 | already true | `MonoRepoSyncInternal`: `CloseOutNeverStrandsBranchCommits`; the pass adds probe `ProbeAPushedBranchNeverBlocksCloseOut` to show the literal reading is reached. |
| 77 | MRC-12 | modelled | `MonoRepoSyncInternal`: `SyncHomeToParent` states it merges into the nearest ancestor holding a checkout, a PROJECT holding included. |
| 78 | MRC-12 | modelled | `MonoRepoSyncInternal`: `ReleaseMonoRepo` (the catalog entry was already there). |
| 79 | MRC-12 | already true | `repo publish`, `repo release` in the catalog. |
| 80 | MRC-13 | modelled | `MonoRepoBuildInternal`: `DagReport` (stale only after a failed run, otherwise unverifiable); `FreshnessIsTheRunnersAnswer`; probe `ProbeAPassedTargetIsAlwaysFresh`. |
| 81 | MRC-13 | modelled | `MonoRepoBuildInternal`: `ModeNoneCachesNothing` replaces `ModeNoneHoldsNothing`; probe `ProbeACheckoutUnderNoneNeverBuilds`; regression `_nonecaches`. |
| 82 | MRC-13 | modelled | `MonoRepoBuildInternal`: `ProvisionRepoBuildRunner`, `ProvisionOn`; `ProvisioningIsExplicit`; regression `_provisiononinstall`. |
| 83 | MRC-13 | modelled | `MonoRepoBuildInternal`: `SecondCheckout`, `StorePlacement`; `CheckoutsOfOneRepositoryShareTheRunnerStore`; `_clone.cfg`; regression `_worktreesonly`. |
| 84 | MRC-13 | already true | Nothing changed in `External.tla`; nothing to change. |
| 85 | MRC-13 | already true | `repo env`, `repo provision` in the catalog. |
| 86 | MRC-11 | modelled | `CacheInternal`: `ApplyNeverDeletesUniqueContent`, `ApplyingTwiceChangesNothing`, `AStoreEntryIsNotReclaimedWhileReferenced`, `CacheReport` / `ReportCacheCost`. |
| 87 | MRC-11 | modelled | `CacheInternal`: `DryRunApply`; `ADryRunIsTheRealRunsPlan`; regression `_dryrunfromdescription`. |
| 88 | MRC-11 | modelled | `CacheInternal`: `Proven`, `PlanApply`; `ApplyNeverReshapesAnUnmovableClass`; regressions `_unproventree`, `_applyrepos`. |
| 89 | MRC-11 | modelled | `CacheInternal`: `RemoveHome`; probe `ProbeNoEntryADeadReferenceNamesIsReclaimed`. |
| 90 | MRC-11 | modelled | `CacheInternal`: `journal`, `StartApply`, `CommitApply`, `RecoverInterruptedApply`; `AnInterruptedApplyLeavesTheOldShapeOrTheNew`; regression `_inplaceapply`. |
| 91 | MRC-11 | modelled | `CacheInternal`: `ASharedClassHoldsItsEntryOrATreeOfItsOwn`. |
| 92 | MRC-11 | modelled | `CacheInternal`: `NotReshapedByApply`, `ApplyScope`; regression `_applyrepos`. |
| 93 | MRC-11 | modelled | `CacheInternal`: `SharedScope = "STORE_CLASSES"`: `tools` and `pm` under `shared` are shaped private. |
| 94 | MRC-11 | already true | `cache apply`, `cache report` in the catalog. |
| 95 | MRC-11 | modelled | `CacheInternal`: `shaped` is the persisted record, written by clone and apply (`ShapeRecordPolicy`). |
| 96 | MRC-14 | modelled | `MonoRepoInternal`: `MoveCheckoutOutside`, `outside`; `DerivedDataIsNeverStale` restated for skill-manager's moves; `ADerivedFileReportedCurrentIsCurrent`; `_outside.cfg`; regression `_trustsfile`; probe `ProbeDerivedDataIsCurrentEvenAfterAnOutsideMove`. |
| 97 | MRC-14 | not modelled | A target's last-run state inside the derived file: the model's derived record carries the commit and the members only. |
| 98 | MRC-14 | modelled | `MonoRepoInternal`: the `DeriveMonoRepoData` annotation now says one JSON file, not a skill and not a rendered reference. |
| 99 | MRC-14 | modelled | `MonoRepoInternal`: `RegenerateDerivedData`. |
| 100 | MRC-14 | already true | `MonoRepoDataGenerator` is named as the port of `DeriveMonoRepoData`. |

## Files

- `final-check.txt`: the final check's output, one line per configuration.
- `final-check.json`: the same reading as data.
