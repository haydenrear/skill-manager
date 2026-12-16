# MRC-2: anchors for the UNMODELED rows of the honest-pins attribution

Source record: `results/epic-honest-pins/attribution/2026-11-08-epic-attribution.yaml` (53 rows, 10 anchored to a model action, 43 `UNMODELED`). That file is not edited here. This page is the carry-through entry for the model change MRC-2 makes, in the form `bug_attribution.md` section 7b asks for.

A row moves only when its **origin** is one of the actions this ticket adds. No action was widened to take a row.

## Carry-through

```
model: specs/desired_program_model at 9fdbec97 -> this branch (MRC-2)
  absorb  UNMODELED/cli-shared-row         -> CliPinInternal.ClaimSharedCliRow   R3, F4
  absorb  UNMODELED/cli-lock-requested-by  -> CliPinInternal.ClaimSharedCliRow   R4, F5
  absorb  UNMODELED/refusal-exit-code      -> CliPinInternal.ClaimSharedCliRow   R5 (partial, see below)
  absorb  UNMODELED/unit-publish-content   -> GitHistoryInternal.PublishUnit     GH-400, DEF-HP6-001, DEF-HP6-002
findings before: 53    findings after: 53
anchored before: 10    anchored after: 18
UNMODELED before: 43   UNMODELED after: 35
```

The anchors are in the desired model. They become anchors in the accepted model when the epic agent promotes it.

## Rows now anchored (8)

| id | was | anchor now | invariant | configuration that fails on the pre-fix behaviour |
| --- | --- | --- | --- | --- |
| R3 | `UNMODELED/cli-shared-row` | `CliPinInternal.ClaimSharedCliRow` | `ABumpNeverStrandsALiveClaimant` | `CliPinInternal_regression_sharedsinglepath.cfg` |
| F4 | `UNMODELED/cli-shared-row` | `CliPinInternal.ClaimSharedCliRow` | `AUnitThatDidNotMoveItsPinIsNeverRefused` | `CliPinInternal_regression_sharedfloor.cfg` |
| R4 | `UNMODELED/cli-lock-requested-by` | `CliPinInternal.ClaimSharedCliRow` (its prune step, `Pruned`) | `AStaleRequesterNeverBlocksABump` | `CliPinInternal_regression_sharedstalerequester.cfg` |
| F5 | `UNMODELED/cli-lock-requested-by` | `CliPinInternal.ClaimSharedCliRow` (its prune step, `Known`) | `AnUnreadableManifestIsNotAStaleRequester` | `CliPinInternal_regression_sharedunreadable.cfg` |
| R5 | `UNMODELED/refusal-exit-code` | `CliPinInternal.ClaimSharedCliRow` | `ARefusalExitsNonZero` | `CliPinInternal_regression_sharedexitzero.cfg` |
| GH-400 | `UNMODELED/unit-publish-content` | `GitHistoryInternal.PublishUnit` | `GeneratedBytecodeIsNeverPublished` | `GitHistoryInternal_regression_publishaddall.cfg` |
| DEF-HP6-001 | `UNMODELED/unit-publish-content` | `GitHistoryInternal.PublishUnit` | `APublishLeavesNoTrackedFileDiverged` (open finding) | `GitHistoryInternal_finding_publishtrackedbytecode.cfg` fails on the shipped behaviour |
| DEF-HP6-002 | `UNMODELED/unit-publish-content` | `GitHistoryInternal.PublishUnit` | `ADryRunPromisesOnlyWhatAPublishWouldCommit` (open finding) | `GitHistoryInternal_finding_publishdryrun.cfg` fails on the shipped behaviour |

Three of these need a caveat.

- **R5 is anchored in part.** The finding is that both new CLI refusals exited 0: the shared-pin conflict, and a moved pin that was not reinstalled. The model carries an exit code for the first only. `InstallCliDep` (the second) has a `refused` flag and no exit code. The REACH row "a CLI refusal reaches a non-zero exit" in the source record stays `unenforced_on: UNDECIDED`; this ticket did not enumerate the refusals.
- **DEF-HP6-001 and DEF-HP6-002 are open, not fixed.** Their configurations run the healthy constants and are expected to fail. DEF-HP6-001 is a policy choice the owner has not made (re-stage tracked bytecode, or remove it). The anchor says where the defect lives, not that it is closed.

## Rows that stay unmodelled (35)

"Modelable" means an action could hold the row and none of this ticket's seven does. "Validation bin" means the origin is an instrument, a process or the record, which section 7d keeps out of the product model.

| bin | rows | ids | why it stays |
| --- | --- | --- | --- |
| `UNMODELED/gateway-binary-provisioning` | 6 | GH-103, R6, F6, F6b, RV2-MCP-ID-TRAVERSAL, RV2-MCP-ID-ROUTE | Modelable, out of slice. The origin is `virtual-mcp-gateway/gateway/provisioning.py`. No module models how the gateway provisions a binary, and MRC-2's slice names none. |
| `UNMODELED/sync-git-pin` | 5 | GH-406, GH-407, DEF-HP0-002, DEF-HP2-001, LEGACY-REGISTRY-SYNC | Modelable, out of slice. These are about which revision `sync --to` / `--lock` moves a unit to and what the lock row records. `SyncNamedUnitOnly` is about which units' installers a sync runs, a different question. |
| `UNMODELED/test-graph-harness` | 5 | DEF-HP9-001, HP-12-TIMEOUT, DEF-HP11-001, DEF-HP10-002, DEF-HP9-002 | Validation bin. |
| `UNMODELED/console-rendering` | 4 | MAN-CLI-INSTALLED-NOOP, MAN-RECONCILE-NOISE, DEF-HP5-001, DEF-HP8-001 | Not modelled. The model has no state for what a line of output says, and these four are about wording and counts in the summary. |
| `UNMODELED/epic-agent-process` | 3 | PROC-GRAPH-LOCK, PROC-PR-BODY-CLOBBER, PROC-PR-TITLE-415 | Validation bin (process). |
| `UNMODELED/sync-failed-stash` | 2 | R1, F1 | Modelable, out of slice. A failed stash reaching `reset --hard` is on the `sync --to` and `sync --merge` paths. Its REACH row is already closed in the source record (`GitOps.setAside` is the only entry). |
| `UNMODELED/unit-test-fixture` | 2 | GH-408, DEF-HP0-001 | Validation bin. |
| `UNMODELED/skt` | 2 | DEF-HP5-003, HP-7-D1 | Out of this model. `skt` is a unit of the tla-spec-dev plugin, not skill-manager product code. |
| `UNMODELED/pin-annotated-tag` | 1 | F2 | Modelable, out of slice. Same surface as `sync-git-pin`: the sha a pin records. |
| `UNMODELED/install-resolver-bare-reference` | 1 | F3 | Modelable, out of slice. The install resolver's handling of a bare-name transitive reference. |
| `UNMODELED/install-plan-halt-message` | 1 | F4b | Not modelled. It was found beside F4, but its origin is the plan-level `CliVersionConflict` in `PlanBuilder` and the text of its halt message. `ClaimSharedCliRow` is the install-time guard, which is a different check. |
| `UNMODELED/onboarding` | 1 | GH-376 | Modelable, out of slice. |
| `UNMODELED/child-home-prune` | 1 | GH-394 | Modelable, out of slice. A root sync pruning a plugin from a project home on a stale manifest. `HomeVerdictsInternal`'s prune group is about ledger rows after a removal, not about whether the removal should happen. |
| `UNMODELED/record-keeping` | 1 | DEF-HP5-002 | Validation bin (record). |

Total 35. Of these, 13 are validation or process bins that section 7d says never to model, 4 are console rendering, and 18 are product behaviour that an action could hold (17 marked modelable above, plus F4b). The two largest product bins, `gateway-binary-provisioning` and `sync-git-pin`, are 11 of those 18 and belong to no ticket of this epic that I can see in the plan.

## What the cheap-checks actions anchor

Five of the seven actions this ticket adds (`ArtifactIdentityFromCommit`, `SyncNamedUnitOnly`, `ProjectNamedUnitOnly`, `InstallExcludesPath`, `CloneRefreshesGitIndex`) model the cheap-checks epic (#414). They anchor **no row of the honest-pins record**, because that record was written before cheap-checks ran. Cheap-checks has no attribution file under `results/epic-cheap-checks/`; its findings are in `results/epic-cheap-checks/deferred/`. I did not write one. If one is written, these are the anchors its rows would take:

| cheap-checks finding | action | invariant |
| --- | --- | --- |
| #410 (whole-tree hash to name a clean checkout) | `CheapChecksInternal.ArtifactIdentityFromCommit` | `ACleanCheckoutIsIdentifiedWithoutReadingItsFiles` |
| #401 (close-out reads both trees of an identical pair) | `CheapChecksInternal.CloseOutDecidesACleanPairFromIdentity` | `ACleanPairAtOneCommitIsDecidedWithoutReadingEitherTree` |
| #402 (one unit's sync runs every installer) | `CheapChecksInternal.SyncNamedUnitOnly` | `ASyncOfOneUnitRunsNoOtherUnitsInstaller` |
| #442 (one unit's sync re-projects every plugin) | `CheapChecksInternal.ProjectNamedUnitOnly` | `ASyncOfOneUnitReprojectsNoOtherPlugin` |
| #261 (no way to keep a path out of an install) | `CheapChecksInternal.InstallExcludesPath` | `AnExcludedPathIsAbsentAfterInstall` |
| DEF-CC3-001 (clone leaves indexes stat-stale) | `CheapChecksInternal.CloneRefreshesGitIndex` | `AClonedCheckoutIsNotRehashedByACheck` |
| DEF-CC1-001 (stale reads install scripts) | `CheapChecksInternal.ArtifactsStaleJudgesAnInstallScript` | `CommittedUnchangedScriptsAreJudgedWithoutReadingThem` |
| DEF-CC7-001 (a home neither cloned nor synced keeps reading) | `CheapChecksInternal.ArtifactsStaleJudgesAnInstallScript` | none: the model states it as correct (`t_fresh` is false there) |
