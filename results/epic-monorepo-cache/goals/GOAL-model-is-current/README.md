# GOAL-model-is-current: evaluation reading (MRC-15)

Kind `quality`. Decided by `scripts/model_currency.py` (MRC-1).

**The goal is stated about the ACCEPTED model (`specs/program_model`).** The
epic's model work is in `specs/desired_program_model` and has not been
promoted: the epic agent promotes at the step boundary, after this ticket.
Both are read here and each clause carries two measured columns. The verdict
column is the goal as stated, on the accepted model today; the desired column
is what promotion would make the accepted model read, if nothing else changes.

- Tree: `feature/mrc-15-evaluate-goals` at `c48df673`.
- Desired model, all four clauses, TLC over every configuration on disk:
  `python3 scripts/model_currency.py --model-dir specs/desired_program_model --check --jobs 4 --timeout 1800 --json <out>`
  exited 1 (a clause missed). 154 TLC runs, 2,035 s of TLC time summed, about
  31 minutes of wall time. `desired-reading.json`, `desired-reading.txt`.
- Accepted model, counts:
  `python3 scripts/model_currency.py --model-dir specs/program_model --counts --json <out>`
  (`accepted-counts.json`, `accepted-counts.txt`), and its tests:
  `uv run --with pytest pytest specs/program_model/tests -q`
  (`accepted-tests.txt`). TLC was not rerun over the accepted model's 99
  configurations: none carries an expectation, so none can read "as declared"
  whatever TLC says; MRC-1's baseline run is the record of what they do.
- Load average (1, 5, 15 min): 9.22 8.18 7.75 at the start, 34.04 15.10 12.12
  at the end (`load-average.txt`). Four TLC runs at once is this ticket's own
  load; other sessions were on the host throughout.
- One run of each. Nothing was repeated.

## Verdict per clause

Baseline: MRC-1's harness reading at the epic base
(`results/epic-monorepo-cache/tickets/MRC-1/README.md`), which supersedes the
plan's hand-read figures where they differ.

| Clause | Baseline (accepted model, epic base) | Measured: accepted model today | Measured: desired model | Target | Verdict (accepted model, as the goal is stated) | Desired model against the target |
| --- | --- | --- | --- | --- | --- | --- |
| (a) modules named by the manifest | 1 of 10 | 1 of 10 | 16 of 16 | 10 of 10 plus any module this epic adds | **not met**: unchanged, not promoted | met |
| (b) removed behaviour still modelled | 4 actions, 5 variables (the plan's hand count: 3 variables) | 4 actions, 5 variables | 0 actions, 0 variables | 0 | **not met**: unchanged, not promoted | met |
| (c) command families with no catalog entry | 6 of 28 (23 of 79 command paths) | 8 of 30 (40 of 96 paths): `artifacts`, `build`, `cache`, `exec`, `gateway` (attach, detach), `home`, `repo`, `sandbox` | 0 of 30 (0 of 96 paths) | 0, counting the cache and repo families this epic adds | **not met**: worse than the baseline by the two families the epic added to `src/` (`cache`, `repo`) | met |
| (d) configurations declared with an expectation | 0 of 99 | 0 of 99 | 154 of 154 | every configuration as declared | **not met** | met |
| (d) TLC behaves as declared | 0 of 99 could (none declared); observed 22 pass, 76 violation, 1 timeout | not rerun; nothing is declared | 153 of 154. Observed: 37 pass, 116 violation (103 regression, 9 probe, 4 finding configurations, each as declared), 0 error, **1 timeout** | every configuration as declared | **not met** | **not met**: `MC_program_promotion.cfg` is declared `pass` and gave no verdict in 1,800 s |
| (d) the model's tests | 11 passed | **1 failed, 10 passed** | **1 failed, 10 passed** (`specs/desired_program_model/tests`) | tests green | **not met** | **not met** |

In one line: on the accepted model no clause is met, because the model has
not been promoted. On the desired model (a), (b), (c) and the declaration half
of (d) are met, and (d) misses on two things: one configuration with no TLC
verdict, and one red test.

### The configuration with no verdict

`MC_program_promotion.cfg` (module `SkillManager.tla`), declared `pass`:
timeout at 1,800.0 s with 1,626,416 distinct states found and no violation
reported. A timeout is not a pass. It gave no verdict at the epic base either
(1,560,646 states in 1,800 s) or in MRC-1's run of the desired model (1,243,848
in 1,500 s). This is DEF-MRC1-001 and DEF-EPIC-002, both open; it is restated
as DEF-MRC15-003 with this run's figures. The other 153 configurations each
finished in under 17 s.

### The red test

`test_spec_manifests_parse.py::test_every_hand_authored_yaml_parses_and_the_manifests_are_shaped_right`
fails in both test directories with the same two files:

```
FAIL  results/epic-monorepo-cache/deferred/MRC-14.yaml: is not valid YAML ... found character '`' that cannot start any token ... line 56, column 14
FAIL  results/epic-monorepo-cache/deferred/MRC-16.yaml: is not valid YAML ... found character '`' that cannot start any token ... line 47, column 14
```

Each has a `summary:` whose plain scalar begins with a backtick. Neither file
is a model file: the test covers every hand-authored YAML in the repository.
This ticket did not edit them (they are other tickets' backlogs, and fixing a
file so that a measured clause passes is not this ticket's to do). Recorded as
DEF-MRC15-004. The fix is to quote or fold the two scalars.

At the baseline the directory `specs/desired_program_model/tests` did not
exist (DEF-MRC1-003); it does now, and the harness ran it.

## Model differences the ticket agents reported

**Required reading before promotion.** The table below collects, from the
merged PR bodies of #479 to #492 and #494, every place a ticket agent said the
code it shipped differs from the desired model, or handed a model change back
to the epic agent. 100 rows from 13 PRs; #482 (MRC-3) and #494 (MRC-16) state
no model difference. The verbatim extracts are in `model-differences-raw.md`.

Twelve PRs carry a section headed "Differences from the model" (#480 calls it
"Corrections to `desired/`"). #479 (MRC-2) has no such section: it is itself a
model change, and its 16 rows come from sibling sections. Rows 1 to 16 are
therefore returned model structure and stated model limits, not differences
between code and model.

The clause readings above do not see these: the harness counts modules,
removed names, catalog strings and TLC outcomes, and a model can pass all four
while describing a behaviour the code does not have. So "met" on the desired
model means the four counted clauses, and this table is the list of what the
counts cannot show.

How the table was made: each PR body was read with
`gh pr view <n> --json body`; each row paraphrases one bullet and is tagged
`[Dn]` (item n of the PR's own differences section) or `[S: section]` (stated
elsewhere in the same body). The last column greps the literal names the PR
gives in `specs/desired_program_model/*.tla` at `c48df673`. The code was not
re-read to confirm any row; a row says what the PR says. A sentence beginning
"Superseded later" or "PR #nnn later" is a cross-reference to a later PR of
the same epic, also unverified.

### The rows that change what the model says is possible

| Row | Ticket | What |
| --- | --- | --- |
| 81 | MRC-13 | Mode `none` still runs. The model's `MayRun` excludes it; in the code `none` means the runner caches nothing and the target builds every time. The model forbids what the code does. |
| 44 | MRC-8 | A declared link may be absent: a class resolving to `link` whose parent holds no such tree is absent in the copy. `ALinkIsPresentIffDeclared` has no such case. |
| 52, 71, 91 | MRC-7, MRC-9, MRC-11 | `MaterializeFromSharedStore` can refuse: an entry that cannot be re-anchored is not placed and the home installs privately. A class described `shared` can then hold an owned tree, which `MaterializedTreeMatchesItsStoreEntryAndIsOwned` does not describe. |
| 70, 93 | MRC-9, MRC-11 | pm is never shared. The model lets `MaterializeFromSharedStore(h, pm)` happen; the code never builds or materializes a pm entry, and `tools` and `pm` under `shared` are shaped as `private`. |
| 89 | MRC-11 | `ApplyCacheDescription` moves any class in the model; the code does not move `repos`. |
| 86 to 90 | MRC-11 | Four names the assignment cites are in no `.tla` (`ApplyNeverDeletesUniqueContent`, `ApplyingTwiceChangesNothing`, `AStoreEntryIsNotReclaimedWhileReferenced`, `ReportCacheUse`); dry run, refusal, home removal and the journal were built unmodelled. |
| 27, 28 | MRC-4 | `PruneStaleEnablements(k)` removes every unlisted enablement in the model; the code removes only those naming k's own marketplace, so `NoEnablementNamesAnUnlistedPluginAfterPrune` holds for a child home only after its ancestors refresh. `RegisterHomePlugins(k)` replaces in the model; the code overrides and leaves the others written. |
| 96 | MRC-14 | `DerivedDataIsNeverStale` holds only for moves skill-manager makes. |
| 46 | MRC-8 | `RefuseWriteThroughLink` models every attempt as refused; the code refuses at the write. |
| 32 | MRC-6 | The model bounds `standalone` to one; the code allows any number. |
| 82, 80 | MRC-13 | Provisioning is an explicit step where `DeclareRepoBuildRunner` reads as one; freshness is three-valued and never "current". |
| 75 | MRC-12 | Bare `sync` does not move a PROJECT checkout; `MonoRepoSyncInternal` does not distinguish. |
| 60 | MRC-10 | The flat-name rule for same-named members is not stated in the model. MRC-16's PR (no row) adds that the rule is per home. |
| 73, 50 | MRC-9, MRC-7 | The model has one tree per home per class where the code has one entry per tool, package or unit; the store key is wider than the install fingerprint in `BuildIntoSharedStore`. |
| 7 | MRC-2 | `PUSH_REJECTED`, `PUSHED_NO_PR`, `NO_REMOTE`, `NOT_GIT_TRACKED` are absent from the publish slice. |

Rows a later PR says the code has since changed, so the difference may be
gone: 45 and 51 (`shaped` not stored; #491 persists it), 63 (no project
manifest declaration; #489 adds it), 66 and 67 (#489), 36 (#485, in part), 40
(#487). Row 58 (the three `cache store` paths missing from the catalog) is
closed by measurement: clause (c) reads 0 of 96 paths on the desired model.
Rows 76 and 100 record no difference and are kept because they are bullets in
the PR's section.

Not rowed: three PRs (#483, #484, #485) report that the issue's assignment
block and the plan name different TLA conflict keys. Those are planning
discrepancies, in the raw file.

### The full table

| # | Ticket | PR | Difference (what the code does vs what the model says) | Model element affected (module / action / variable / invariant / cfg / catalog entry, as named in the PR) | Ticket agent's proposed model change (if stated) | Present in desired model today? |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | MRC-2 | #479 | [S: What changed; Manifest entries the epic agent must add] Returned model change. The ticket authored the model directly in `specs/desired_program_model/`: 7 desired actions, 9 written. New module `CheapChecksInternal` (807 lines, six groups) with seven actions; `CliPinInternal.tla` and `GitHistoryInternal.tla` each gain a slice with its own variables and its own `SPECIFICATION` (the existing `Spec` pins the new variables); their 3 and 7 existing configurations gain the new policy constants at healthy values. `spec_manifest.yaml` was NOT edited by this PR. | module `CheapChecksInternal` (actions `ArtifactIdentityFromCommit`, `CloseOutDecidesACleanPairFromIdentity`, `SyncNamedUnitOnly`, `ProjectNamedUnitOnly`, `InstallExcludesPath`, `CloneRefreshesGitIndex`, `ArtifactsStaleJudgesAnInstallScript`); `CliPinInternal.ClaimSharedCliRow`; `GitHistoryInternal.PublishUnit`; 22 new cfgs listed in the PR | Epic agent must add one new module (`CheapChecksInternal`) and twenty-two new configurations to the manifest, with the expectations in the PR's table. | yes (module, all nine action names, and the `CheapChecksInternal` manifest rows are present) |
| 2 | MRC-2 | #479 | [S: Decisions and overrides] Five of the seven actions are in a new module, not in `HomeVerdictsInternal.tla` or `External.tla` (the behaviours need facts neither carries; `HomeVerdictsInternal` has 22 configurations that would each need the new constants). `HomeVerdictsInternal.tla` and `External.tla` are not edited; `specs/current` was not moved. | `CheapChecksInternal`; `HomeVerdictsInternal.tla`; `External.tla` | not stated | yes (all three modules exist) |
| 3 | MRC-2 | #479 | [S: Attribution] R5 is anchored only in part: the model carries an exit code for the shared-pin refusal, not for the moved-pin refusal in `InstallCliDep`. | `CliPinInternal.ClaimSharedCliRow`; `InstallCliDep`; invariant `ARefusalExitsNonZero` | not stated | yes (all three names) |
| 4 | MRC-2 | #479 | [S: Attribution] Of the 43 `UNMODELED` attribution rows, 8 are anchored and 35 stay: 13 in validation or process bins, 4 console rendering, 18 product rows no action of this slice covers; the two largest are `gateway-binary-provisioning` (6) and `sync-git-pin` (5). The five cheap-checks actions anchor no honest-pins row. | not named (attribution bins `gateway-binary-provisioning`, `sync-git-pin`) | not stated | not checked |
| 5 | MRC-2 | #479 | [S: What changed] `GitHistoryInternal_finding_publishdryrun.cfg` runs the healthy constants against a property the shipped code does not have, and fails; it keeps open finding DEF-HP6-002 executable. | cfg `GitHistoryInternal_finding_publishdryrun.cfg`; invariant `ADryRunPromisesOnlyWhatAPublishWouldCommit` | Manifest expectation `regression-fails:ADryRunPromisesOnlyWhatAPublishWouldCommit (open finding, healthy constants)`. | yes (cfg and invariant) |
| 6 | MRC-2 | #479 | [S: What changed] `GitHistoryInternal_finding_publishtrackedbytecode.cfg` runs the healthy constants against a property the shipped code does not have, and fails; it keeps open finding DEF-HP6-001 executable. | cfg `GitHistoryInternal_finding_publishtrackedbytecode.cfg`; invariant `APublishLeavesNoTrackedFileDiverged` | Manifest expectation `regression-fails:APublishLeavesNoTrackedFileDiverged (open finding, healthy constants)`. | yes (cfg and invariant) |
| 7 | MRC-2 | #479 | [S: Where I'd look for bugs] The publish slice has no rejected push and no failed PR open: `PUSH_REJECTED`, `PUSHED_NO_PR`, `NO_REMOTE`, `NOT_GIT_TRACKED` are absent from the model. | `GitHistoryInternal` publish slice (`PublishUnit`); outcomes `PUSH_REJECTED`, `PUSHED_NO_PR`, `NO_REMOTE`, `NOT_GIT_TRACKED` | not stated | no (none of the four outcome names occurs in any `.tla`) |
| 8 | MRC-2 | #479 | [S: Decisions and overrides] `CliShimPruner` keeping out-of-scope shims is described in a comment and has no variable: the alternative never shipped, so no configuration could fail on it. | `CliShimPruner` (comment only, no variable) | not stated | no (the string `CliShimPruner` occurs in no `.tla`) |
| 9 | MRC-2 | #479 | [S: Decisions and overrides] Floors in the shared-row slice are always ones the installed version meets. A floor that is not met is a genuine move and is modelled as a different selection. | `CliPinInternal` shared-row slice (`ClaimSharedCliRow`) | not stated | yes (`ClaimSharedCliRow`) |
| 10 | MRC-2 | #479 | [S: Decisions and overrides] The pair group stops at "clean and equal". A differing pair is `compared`; which side wins stays in `GitHistoryInternal` and `External`. | `CheapChecksInternal` pair group (`CloseOutDecidesACleanPairFromIdentity`); value `compared` | not stated | yes |
| 11 | MRC-2 | #479 | [S: Where I'd look for bugs] `sh_stale_block` counts a holdout as stale only when every record is readable. A stale requester that blocks while another unit's manifest is unreadable is the shipped conservative reading and is not flagged by the model. | `sh_stale_block` (`CliPinInternal`) | not stated | yes |
| 12 | MRC-2 | #479 | [S: Decisions and overrides] `_regression_sparseneverclean` and `_regression_exclusionignored` are not shipped defects: the first is `cleanCommit` as #445 merged it (on the epic branch before #449), the second is the absence of a feature. Both cfg headers say so. | cfgs `CheapChecksInternal_regression_sparseneverclean.cfg`, `CheapChecksInternal_regression_exclusionignored.cfg` | not stated | yes (both cfg files) |
| 13 | MRC-2 | #479 | [S: Decisions and overrides] "Reads no file contents" is modelled as product state, because the cheap-checks goal was a cost and the pre-fix behaviour is only distinguishable by it. No graph node or test is state. | variables `i_read`, `q_read`, `t_read`, `n_rehashed` | not stated | yes (all four) |
| 14 | MRC-2 | #479 | [S: Where I'd look for bugs] Model coverage gap, not a code difference: `AnEditIsNeverHiddenBehindACommit` has no configuration that fails on it; only `ProbeIdentityFallback` shows it was checked on a hidden edit. A wrong `cleanCommit` model (`StatusCouldBeBlind`, `CommitVouches`) would pass. | invariant `AnEditIsNeverHiddenBehindACommit`; `ProbeIdentityFallback`; `StatusCouldBeBlind`; `CommitVouches` | not stated | yes (all four) |
| 15 | MRC-2 | #479 | [S: Where I'd look for bugs] Model coverage gap, not a code difference: `AnExclusionNeverRewritesHistory` and `AnIndexTheCloneCouldNotRefreshIsLeftAndNamed` hold by construction of their actions (no configuration fails on them). | invariants `AnExclusionNeverRewritesHistory`, `AnIndexTheCloneCouldNotRefreshIsLeftAndNamed` | not stated | yes (both) |
| 16 | MRC-2 | #479 | [S: Deferred findings, DEF-MRC2-001] `GitHistoryInternal_probe_reach.cfg` under `-continue` exits 255 with a TLC `ArrayIndexOutOfBoundsException` after reporting all four probes (same on the unmodified module at 9fdbec97). A harness that reads exit codes will not see a clean probe. | cfg `GitHistoryInternal_probe_reach.cfg` | not stated (recorded and left) | yes (cfg file) |
| 17 | MRC-1 | #480 | [S: What changed] Returned model change, authored directly in `specs/desired_program_model`. `SkillManager.tla`: the registry server is gone (four actions, four variables, two invariants, constants `UserA` and `VersionA`). The catalog gained `artifacts`, `build`, `exec`, `home`, `sandbox` and their subcommands plus `gateway attach` / `gateway detach`, with six `Render...Help` actions. `spec_manifest.yaml`: all 13 modules and all 118 configurations, one row each under `catalog_model:` or `slice_models:`. `case_adapters.toml`, `production_adapters.py`: six help rows. `specs/program_model`, `specs/current`, `specs/.history` untouched. | `SkillManager.tla`: removed `ServerAuthenticate`, `ServerPublishTarball`, `ServerSearch`, `ConfigureRegistry`, `UserA`, `VersionA`; catalog families `artifacts`, `build`, `exec`, `home`, `sandbox`, `gateway attach`, `gateway detach`; `spec_manifest.yaml`; `MC.cfg`, `MC_program_promotion.cfg` | This is the model change itself (delegated). | removed names: no (none of the six occurs in any `.tla`); catalog strings `gateway attach`, `gateway detach`, `sandbox`, `artifacts`: yes |
| 18 | MRC-1 | #480 | [D1] `server_registry_units` was renamed to `source_resolvable_units` instead of removed, and one new action `ExposeUnitSource(unit)` writes it. Install and sync read that set to decide `RESOLVE_FAILED`; with `ServerPublishTarball` gone and nothing writing it, every install in `Spec` would fail and the 54 promotion invariants would hold vacuously. | variable `server_registry_units` -> `source_resolvable_units`; action `ExposeUnitSource(unit)`; `RESOLVE_FAILED` | Done in the PR (rename plus the new action). | `source_resolvable_units`, `ExposeUnitSource`, `RESOLVE_FAILED`: yes; `server_registry_units`: no |
| 19 | MRC-1 | #480 | [D2] Manifest expectation vocabulary: `pass`, `regression-fails:<Inv>`, `probe-N-violations[:<Inv>]` as the slice names, plus `finding-fails:<Inv>` for the two `HomeVerdictsInternal_finding_*` configs. | `spec_manifest.yaml` expectations; `HomeVerdictsInternal_finding_*` cfgs | Done in the PR. | yes (`finding-fails:` rows are in `spec_manifest.yaml`); not a `.tla` name |
| 20 | MRC-1 | #480 | [D3] `MonoRepoBuildInternal_probe_concurrent.cfg` is declared `probe-1-violations:ProbeTwoCheckoutsNeverBuildOneKeyAtOnce`; `MONOREPO_MODEL_NOTES.md` proposed `regression-fails:` with a "reach probe" comment. The other 18 mono-repo rows are as proposed. | cfg `MonoRepoBuildInternal_probe_concurrent.cfg`; `ProbeTwoCheckoutsNeverBuildOneKeyAtOnce` | Done in the PR. | yes (cfg, invariant, and the manifest row with that expectation) |
| 21 | MRC-1 | #480 | [D4] `tla_line` keys were dropped from `catalogs:`; every one in the accepted manifest had drifted. | `spec_manifest.yaml` `catalogs:` / `tla_line` | Done in the PR. | dropped as stated (`tla_line` occurs 0 times in `spec_manifest.yaml`) |
| 22 | MRC-1 | #480 | [S: Where I'd look for bugs] `ExposeUnitSource` only ever grows the set. A source that becomes unreachable is not modelled; the registry model had the same shape. | action `ExposeUnitSource` | not stated | yes |
| 23 | MRC-1 | #480 | [S: Where I'd look for bugs] Clause (c) of the currency check skips `hidden = true` commands. `CliMetadata.java` still lists the `publish` tombstone, which the model does not. | catalog entry `publish` (absent from the model's catalog) | not stated | no (the catalog string `"publish"` is not in `SkillManager.tla`) |
| 24 | MRC-1 | #480 | [S: Goal contribution; Deferred findings, DEF-MRC1-001] `MC_program_promotion.cfg` is declared `pass` and gave no verdict in 1500 s (1,243,848 distinct states, no violation among them); none in 1800 s at the base either. Clause (d) cannot be met for it as things stand. | cfg `MC_program_promotion.cfg` | not stated (recorded, medium) | yes (cfg file) |
| 25 | MRC-1 | #480 | [S: Deferred findings, DEF-MRC1-004] Stale "byte-for-byte" and `SkillManager.RecordHomeDrift` comments in two slice modules. | two slice modules, not named; comment text "byte-for-byte", `SkillManager.RecordHomeDrift` | not stated (recorded) | still present: "byte-for-byte" is in the headers of `ClaimantRefreshInternal.tla` and `HomeIntegrityInternal.tla`; `RecordHomeDrift` occurs in `HomeIntegrityInternal.tla` |
| 26 | MRC-1 | #480 | [S: Deferred findings, DEF-MRC1-003] `specs/program_model/tests` hardcode the accepted directory; nothing asserts the six new help actions until promotion. | six `Render...Help` actions (not named individually) | not stated (recorded) | not checked |
| 27 | MRC-4 | #481 | [D1] Model: `RegisterHomePlugins(k)` replaces the other homes' enablements for the checkout. Code: leaves them written and overrides them from the checkout's own config. The set in force is the same for a session started in the checkout directory; for a Claude session started in a subdirectory it is not (the override is not read there and the root's copy loads; MRC-4-DF-01). | `PluginEnablementInternal.tla`, action `RegisterHomePlugins(k)` | not stated (the module was not edited) | yes |
| 28 | MRC-4 | #481 | [D2] Model: `PruneStaleEnablements(k)` removes every unlisted enablement the checkout sees. Code: removes only those naming k's own marketplace. A stale `skt@skill-manager` at user scope goes when the root home refreshes, so `NoEnablementNamesAnUnlistedPluginAfterPrune` holds for a project or worktree only once its ancestors have refreshed too. | action `PruneStaleEnablements(k)`; invariant `NoEnablementNamesAnUnlistedPluginAfterPrune` | not stated | yes (both) |
| 29 | MRC-4 | #481 | [D3] `HookReportsTheHomeOwningTheWorkingDirectory`: the hook runs the owning home's skt and, with `SKILL_MANAGER_HOME` unset, its status names that home. If the session's environment sets `SKILL_MANAGER_HOME` to another home, skt still reports the home the variable names. | invariant `HookReportsTheHomeOwningTheWorkingDirectory` | not stated | yes |
| 30 | MRC-4 | #481 | [D4] `ASessionPrintsAtMostOneStatus` holds only for loads of one session start within 60 seconds of each other when the hook input carries a session id. Without a session id the hook reports every time (fail open). | invariant `ASessionPrintsAtMostOneStatus` | not stated | yes |
| 31 | MRC-6 | #483 | [D1] `file:` pointing into a subdirectory stays LOCAL_DIR (`install file:/repo/sub/unit` copies that directory, recorded LOCAL_DIR / LOCAL_FILE, never carries NEEDS_GIT_MIGRATION). GIT-with-subpath is recorded when the staged tree is a repository and the unit is below its root: a git coordinate with a stated path, a git coordinate whose unit the walk finds below the root, or `file:/repo` whose unit the walk finds below the root (that last case was LOCAL_DIR / LOCAL_FILE before; read from the code, not unit-tested). `InstallUnitFromRepoPath` and `ASubpathInstallKeepsItsGitIdentity` are stated to hold. | `InstallUnitFromRepoPath`; `ASubpathInstallKeepsItsGitIdentity`; kinds `GIT`, `LOCAL_DIR`; `NEEDS_GIT_MIGRATION` | not stated (no edit to `specs/`) | yes (`InstallUnitFromRepoPath`, `ASubpathInstallKeepsItsGitIdentity`, `NEEDS_GIT_MIGRATION` in `MonoRepoInternal.tla`) |
| 32 | MRC-6 | #483 | [D2] Several standalone subpath units. The model bounds `standalone` to one. The code allows any number, including two from one repository, each with its own checkout. | variable `standalone` | not stated | yes (`MonoRepoInternal.tla`: `standalone \in Record \cup {None}`) |
| 33 | MRC-6 | #483 | [D3] The model does not say where the checkout is. The code keeps one checkout per unit under `cache/` and the unit directory as a copy. (The PR says MRC-10's one shared checkout replaces this layout; `UnitRepo.of` is the seam.) | not named | not stated | not checked |
| 34 | MRC-6 | #483 | [D4] A merge conflict changes nothing for a subpath unit: the checkout is put back, the unit directory is untouched, no MERGE_CONFLICT is recorded, and the receipt names the files and says to publish or revert the edits. (An ordinary unit is left mid-merge for its author.) Not modelled. | `MERGE_CONFLICT` (not recorded for subpath units); no model action named | not stated | `MERGE_CONFLICT` occurs only in `HomeIntegrityInternal.tla` |
| 35 | MRC-5 | #484 | [D1] What "has a parent" means. Model: every project and worktree home has a parent. Code: the parent is the directory `home.provenance.json` records as the clone source, while it still exists. A project home made by `project resolve` (not cloned) has none, so `link` is refused there and a lower layer's `link` does not reach it. | `CacheInternal.tla` (parent of a home; no operator named) | not stated (`CacheInternal.tla` was not edited) | module yes; today it has `HasParent(h) == h # "root"` (name not given in the PR) |
| 36 | MRC-5 | #484 | [D2] `lazy_artifacts` is a statement of the home layer. The model has no such key. Declared `true` reads as `lazy` and `false` as `private` for `skill-script`, `uv-tools`, `npm`, `tools` and `pm`; a `[cache]` entry for the class in the same file wins. The tier default of the key (undeclared) is not a layer; `describe` reports it as `lazy_artifacts.effective` (MRC-5-DF-01, -02). Later PR #485 states the legacy key does not shape a clone and fixes DF-01 inline. | key `lazy_artifacts` (absent from the model); home layer | not stated | no (`lazy_artifacts` occurs in no `.tla`) |
| 37 | MRC-5 | #484 | [D3] The unit layer is per unit. The model has one unit layer per home. `resolve(cls, unit)` uses that unit's table; home-wide `resolve(cls)` uses the unit layer only when every installed unit that names the class names the same mode, otherwise it falls through to the default and says so in `notes`. | `CacheInternal.tla` unit layer (no operator named) | not stated | module yes; element not named literally |
| 38 | MRC-5 | #484 | [D4] Class limits are wider than the model's refusal. Model: refuses `link` in a parentless home. Code: also refuses any mode but `private` for `units` and `lazy` for `repos`, when a table is read from any file and in `cache set` / `cache profile`. | `CacheInternal.tla` refusal of `link` in a parentless home; classes `units`, `repos` | not stated | class names `"units"` and `"repos"` occur in no `.tla` (classes are a CONSTANT) |
| 39 | MRC-5 | #484 | [D5] The mono-repo layer cannot be reached from the CLI yet (at this ticket): no command reads a mono-repo manifest until MRC-10. Its precedence is covered by unit tests through the hook only. | mono-repo layer of the cache description | not stated | not checked |
| 40 | MRC-5 | #484 | [D6] `repos` is `private` under `full`, as `ProfileFullIsTodaysBehaviour` requires. `definitions.worktrees` says `shared` is the default for `repos`; MRC-10 has to state that at a layer. (PR #487 then states it at the mono-repo layer.) | invariant `ProfileFullIsTodaysBehaviour`; `definitions.worktrees`; class `repos` | MRC-10 has to state `shared` for `repos` at a layer. | `ProfileFullIsTodaysBehaviour`: yes; `definitions.worktrees`: not a `.tla` name, not checked |
| 41 | MRC-5 | #484 | [D7] Profile selection is spelled `use = "<name>"`. `[cache.profile.<name>]` holds definitions, so the key `profile` cannot also select one; `profile = "x"` is refused with that explanation. Built-in names cannot be redefined. | not named | not stated | not checked |
| 42 | MRC-5 | #484 | [D8] A refused table in a project or unit manifest is skipped and listed under `problems`; the home's own file must read cleanly or the command fails. A refused table does not break an install. | not named | not stated | not checked |
| 43 | MRC-5 | #484 | [S: What changed] The only model edit: the `cache` family enters the CLI help catalog (`SkillManager.tla`, `case_adapters.toml`, `production_adapters.py`, `spec_manifest.yaml`, README). | catalog entry: `cache` family in `SkillManager.tla` | Done in the PR (delegated catalog addition). | yes (`"cache describe"`, `"cache set"`, `"cache profile"`, `RenderCacheCommandHelp`) |
| 44 | MRC-8 | #485 | [D1] A declared link may be absent. A link is placed only for a tree the parent holds; a class resolving to `link` whose parent has no such tree is absent in the copy. The model's `ALinkIsPresentIffDeclared` has no such case. | invariant `ALinkIsPresentIffDeclared` | not stated (`CacheInternal.tla` is not edited) | yes |
| 45 | MRC-8 | #485 | [D2] `shaped` is not stored. "Declared" is computed (the description resolves the class to `link`, the home has a parent, the link names the same path in it). After `cache set <class> private` the link is still on disk, `home verify` reports it, and writes are still refused until the link is removed (MRC-8-DF-02). Superseded later: PR #491 says `home clone` and `cache apply` write `cache/applied-shape.json`, "the model's `shaped`", and closes MRC-8-DF-02. | variable `shaped` | not stated | yes |
| 46 | MRC-8 | #485 | [D3] A refusal happens at the write, not at the attempt. Each backend asks after its own presence check, so a `sync` that finds the tool through the link reports it present. `RefuseWriteThroughLink` models every attempt as refused. | action `RefuseWriteThroughLink` | not stated | yes |
| 47 | MRC-8 | #485 | [D4] `none` at an entry point: running the shim of a class left out gives the existing cold-shim message naming `skill-manager build <id>`; that build is what refuses, naming the class and `cache set`. | not named (mode `none`) | not stated | not checked |
| 48 | MRC-8 | #485 | [D5] `shared` at clone time is `private` (MRC-7 owns the store). | not named (mode `shared` at clone) | not stated | not checked |
| 49 | MRC-8 | #485 | [D6] `skill-script` links are per environment (`cache/skill-script-<unit>-<tool>`), not one per class, because `cache/` also holds what belongs to no class. | not named (class `skill-script`) | not stated | not checked |
| 50 | MRC-7 | #486 | [D1] Key. Model: `BuildIntoSharedStore` keys an entry by the install fingerprint. Code: the skill-script key is a hash of the install fingerprint plus the unit name, tool, platform and every file of the unit root (the install fingerprint covers only `skill-scripts/`, the script path and its args; MRC-7-DF-03). | action `BuildIntoSharedStore` | not stated (the model was not edited) | yes |
| 51 | MRC-7 | #486 | [D2] No recorded shape. Model: a `shaped` record per home and class. Code (this ticket): acts on the effective mode at install time and records only the materialization (`cache/shared-store.json`); a home already built privately is not reshaped when its description changes. Reshaping is `cache apply` (MRC-11); PR #491 later persists the applied shape. | variable `shaped` | not stated | yes |
| 52 | MRC-7 | #486 | [D3] `MaterializeFromSharedStore` can refuse. An entry that cannot be re-anchored into a home is not placed, and that home installs privately. The model has no such branch. | action `MaterializeFromSharedStore` | not stated | yes |
| 53 | MRC-7 | #486 | [D4] A forced rebuild (`--force-scripts`, `build --force`) over unchanged inputs materializes the entry again; it never rebuilds an entry, which is what `StoreEntryIsNeverModifiedInPlace` requires. The model does not say what force means in shared mode. | invariant `StoreEntryIsNeverModifiedInPlace` | not stated | yes |
| 54 | MRC-7 | #486 | [D5] Reference liveness is "the home's record names the entry and one output exists", so deleting a tree or a home ends the reference without a command. `PruneRemovesOnlyUnreferencedEntries` holds on that definition. Prune also deletes staging directories older than 24 hours. | invariant `PruneRemovesOnlyUnreferencedEntries` | not stated | yes |
| 55 | MRC-7 | #486 | [D6] Materialized modes are the entry's plus owner-write, so the home can rebuild and remove its copy. A file the build left read-only becomes owner-writable. | not named | not stated | not checked |
| 56 | MRC-7 | #486 | [D7] What an entry holds is what the script left under `cache/` and `bin/cli` of the staging home. A write elsewhere is not captured (MRC-7-DF-02). | not named | not stated | not checked |
| 57 | MRC-7 | #486 | [D8] `NoTreeNamesAnotherHomeUnlessDeclaredLink` and `NoHomeWritesAnotherHomesTree`: text files and absolute links are re-anchored; a staging path left in a binary file (a `.pyc`) is left, since it names a directory that no longer exists; a binary naming the building home is refused in any other home. The home's `cache/shared-store.json` names the store's path, which is not a home. | invariants `NoTreeNamesAnotherHomeUnlessDeclaredLink`, `NoHomeWritesAnotherHomesTree` | not stated | yes (both) |
| 58 | MRC-7 | #486 | [D9] Command catalog. `cache store`, `cache store list` and `cache store prune` are not in `CliSubcommands` of the desired model (MRC-7-DF-01, major); `model_currency.py --check` exits 1, clause (c) 0 to 1 of 29 families. | `CliSubcommands` in `SkillManager.tla`; catalog entries `cache store`, `cache store list`, `cache store prune` | Validation repair: one line in `SkillManager.tla`. | `CliSubcommands`: yes. The three catalog strings are present today (added after this PR) |
| 59 | MRC-7 | #486 | [S: Decisions and overrides] A build runs outside the store lock, so two homes may build one key at once and one build is discarded (the alternative holds a lock across a script that may run for minutes). The PR does not relate this to the model. | not named | not stated | not checked |
| 60 | MRC-10 | #487 | [D1] Flat names. `definitions.collisions` and `MonoRepoInternal` say a same-named member in a second mono-repo installs; they do not say what an agent's flat skills directory does with two of them. Code: the unit installed first keeps the bare name there and in the marketplace, the other is installed and not projected, `install` warns, and `repo show` reports `holds_flat_name`. A rule the model does not state (DEF-MRC10-001). | `definitions.collisions`; module `MonoRepoInternal` | not stated | module yes; `holds_flat_name` occurs in no `.tla`; `definitions.collisions` not a `.tla` name, not checked |
| 61 | MRC-10 | #487 | [D2] A child-home install does not write the root home. The plan puts the primary clone in the root home. `install` run in a child home whose ancestors do not hold the repository is refused, naming the root home and the command, instead of installing into the root from below. | not named (difference stated against the plan) | not stated | not checked |
| 62 | MRC-10 | #487 | [D3] Install refusals the model does not have: already installed; the repository's name is an installed unit's name; a local directory that is not a git repository. | not named (mono-repo install) | not stated | not checked |
| 63 | MRC-10 | #487 | [D4] No project-manifest declaration: `skill-project.toml` cannot name a mono-repo and `project resolve` installs none (DEF-MRC10-002). Superseded later: PR #489 adds `repos` to `skill-project.toml` and `project resolve` installs them. | not named | not stated | not checked |
| 64 | MRC-10 | #487 | [D5] A LINK is a record. The cache model's link is a symbolic link at a class tree; for `repos` it is `checkout: "link"` on the repository's record and no `repos/` directory. | the cache model's link (class `repos`) | not stated | not checked (no element named literally) |
| 65 | MRC-10 | #487 | [D6] `repo show` has no shared-store paths for provisioned dependencies beyond each dependency's resolved path in this home (MRC-7's shared store merged after this was written). Targets and build state are MRC-13's. | not named | not stated | not checked |
| 66 | MRC-10 | #487 | [D7] `ThePrimaryCloneOutlivesItsWorktrees` holds because nothing removes a mono-repo: `uninstall <repo>` and `remove <repo>` are refused (left to MRC-12). Superseded later: PR #489 builds removal and refuses the primary clone while a worktree of it exists, a home links to it, or it holds commits no remote has. | invariant `ThePrimaryCloneOutlivesItsWorktrees` | not stated | yes (`MonoRepoSyncInternal.tla`) |
| 67 | MRC-10 | #487 | [D8] DEF-MRC6-002 for members: `ChildHomeMaterializer.materializeUnit` gives a child home the repository (through `ProvisionHomeCheckout`) when asked to materialize a member, whatever unit mode was requested. `unit publish --child-home` for a member is not built (PR #489 later says it works for a member). | `ProvisionHomeCheckout` | not stated | yes (`MonoRepoSyncInternal.tla`) |
| 68 | MRC-10 | #487 | [S: Layouts; Decisions and overrides] `shared` is the default for `repos` only, and is stated at the mono-repo layer (`MonoRepoManifest.cacheForHome()` adds `repos = shared` when the manifest does not name the class), because the built-in profile `full` says `private`; it is not done by changing the built-in profile. Creation, home and project layers still win. Below a private clone `shared` is carried out as `private`, with a note. | mono-repo layer; built-in profile `full`; class `repos` | not stated | not checked |
| 69 | MRC-10 | #487 | [S: Header; What changed] The only model edit: the `repo` family (`repo list` / `repo show`) in the desired model's CLI help catalog, as MRC-5 did for `cache`. | catalog entry: `repo` family in `SkillManager.tla` | Done in the PR. | yes (`"repo list"`, `"repo show"`, `RenderRepoCommandHelp`) |
| 70 | MRC-9 | #488 | [D1] pm. Model: `MaterializeFromSharedStore(h, pm)` can happen when pm resolves to `shared`. Code: never builds or materializes a pm entry; with `shared`, `pm/` stays the home's own tree (`pm = "shared"` is accepted and behaves as `private`; MRC-9-DF-01). | action `MaterializeFromSharedStore(h, pm)` | not stated (the model was not edited) | yes (`MaterializeFromSharedStore`) |
| 71 | MRC-9 | #488 | [D2] Shared with a private tree. A class that resolves to `shared` can hold a tree the home built itself (the fallback cases, and a tool whose version cannot be resolved before installing). The model says only that "a class need not be set to shared". Here the description still says `shared` and the tree is owned. | `CacheInternal.tla` (quoted phrase "a class need not be set to shared") | not stated | module yes; the quoted phrase is in `CACHE_MODEL_NOTES.md`, not found in a `.tla` |
| 72 | MRC-9 | #488 | [D3] tools has no key of its own. A `tools/` tree is an output of a `skill-script` entry and is referenced under class `skill-script`. `tools = "shared"` does nothing for a unit whose `skill-script` is not shared. | not named (class `tools`) | not stated | not checked |
| 73 | MRC-9 | #488 | [D4] Granularity. Model: one tree per home per class. Code: one entry per tool (uv-tools), per unit and package (npm) and per unit and tool (skill-script), so a home's class can be part materialized and part owned. | `CacheInternal.tla` (tree per home per class; no variable named) | not stated | module yes; today's variable is `tree` (name not given in the PR) |
| 74 | MRC-9 | #488 | [D5] The key is not only declared inputs. For a range spec the resolved version comes from the index at install time, so `current[c]` can move without the description or the unit changing. Transitive dependencies are not in the key. | `current[c]` | not stated | yes (`current` is a variable of `CacheInternal.tla`) |
| 75 | MRC-12 | #489 | [D1] Bare `sync` does not move a PROJECT checkout: it restates its member records only; `sync <repo>` by name moves it. `MonoRepoSyncInternal` does not distinguish (DEF-MRC12-003). | module `MonoRepoSyncInternal`; kind `PROJECT` | not stated | yes |
| 76 | MRC-12 | #489 | [D2] No difference, noted because it can surprise: close-out "ahead" is literal. A child that pulled trunk commits its parent does not have is blocked until `home sync`, the same as for its own commits. This is what `CloseOutNeverStrandsBranchCommits` says. | invariant `CloseOutNeverStrandsBranchCommits` | none (conforms) | yes |
| 77 | MRC-12 | #489 | [D3] `home sync` merges for a PROJECT holding too, when an ancestor home holds a checkout. The model's action does not exclude it. | "the model's action" for `home sync` (not named in the PR) | not stated | not checked for the PR's wording; today `SyncHomeToParent` is the action annotated `home sync` in `MonoRepoSyncInternal.tla` |
| 78 | MRC-12 | #489 | [D4] `repo release` is a new command path, not in the plan: a home's directory is deleted by tooling outside this repository, and it needs a way to drop the worktree first. | catalog entry `repo release` (no action named) | not stated | catalog string yes |
| 79 | MRC-12 | #489 | [D5; S: What changed] No edit to `desired/` or `current/` beyond the catalog line: `repo publish` and `repo release` are in the catalog line of `specs/desired_program_model/SkillManager.tla`. | catalog entries `repo publish`, `repo release` in `SkillManager.tla` | Done in the PR. | yes (both strings) |
| 80 | MRC-13 | #490 | [D1] Freshness is three-valued and never current. Model: the runner answers fresh or not. Code: has that answer only as of the last run (`artifacts stale` says unverifiable or stale, never current; moon has no "would this hit" query; DEF-MRC13-002). | not named in the PR (runner freshness) | not stated | not checked for the PR's wording; today `MonoRepoBuildInternal.tla` has `RunnerSaysFresh` and `FreshnessIsTheRunnersAnswer` (names not given in the PR) |
| 81 | MRC-13 | #490 | [D2] Mode `none` still runs. The model's `MayRun` excludes it. In the code `none` means the runner caches nothing (`MOON_CACHE=off`) and the target builds every time. | `MayRun` | not stated | yes (`MayRun(w) == w = "main" \/ RunnerCache # "none"`) |
| 82 | MRC-13 | #490 | [D3] Provisioning is explicit, not part of install: installing a mono-repo does not reach npm (`repo provision` does it). `DeclareRepoBuildRunner` reads as one step in the model. | action `DeclareRepoBuildRunner` | not stated | yes |
| 83 | MRC-13 | #490 | [D4] Separate clones of one repository share a store too, not only git worktrees: the store directory is named by the repository's identity. Measured as a hit across two clones. | not named | not stated | not checked |
| 84 | MRC-13 | #490 | [D5] `External.tla/artifact-dag-repo-build` is in this ticket's conflict keys and nothing was changed there. | `External.tla/artifact-dag-repo-build` (conflict key) | not stated | `External.tla` exists; the key string was not found by grep for `repo-build` |
| 85 | MRC-13 | #490 | [D, lead sentence] The only model edit is the catalog line: `"repo env"`, `"repo provision"` beside `"repo show"` in `specs/desired_program_model/SkillManager.tla`. | catalog entries `repo env`, `repo provision` | Done in the PR. | yes (both strings) |
| 86 | MRC-11 | #491 | [D1] The assignment names `ApplyNeverDeletesUniqueContent`, `ApplyingTwiceChangesNothing`, `AStoreEntryIsNotReclaimedWhileReferenced` and `ReportCacheUse`; `CacheInternal.tla` has none of them. It has `ApplyCacheDescription`, `LinkClassToParentHome`, `PruneRemovesOnlyUnreferencedEntries`, and `ReportCacheCost` as an unmodelled action. Built against those (MRC-11-DF-02: the model lacks the invariants the assignment names). | absent: `ApplyNeverDeletesUniqueContent`, `ApplyingTwiceChangesNothing`, `AStoreEntryIsNotReclaimedWhileReferenced`, `ReportCacheUse`; present per PR: `ApplyCacheDescription`, `LinkClassToParentHome`, `PruneRemovesOnlyUnreferencedEntries`, `ReportCacheCost` (unmodelled) | not stated (MRC-11-DF-02 handed to the epic agent) | the four assignment names: no (in no `.tla`); `ApplyCacheDescription`, `LinkClassToParentHome`, `PruneRemovesOnlyUnreferencedEntries`: yes; `ReportCacheCost`: not in any `.tla` (only in `CACHE_MODEL_NOTES.md`, as "read-only and not modelled") |
| 87 | MRC-11 | #491 | [D2a] Not modelled, built: a dry run (`cache apply --dry-run` plans from disk and prints what a real run does). | not named | not stated | not checked |
| 88 | MRC-11 | #491 | [D2b] Not modelled, built: a refusal (whole class, exit 1, nothing changed: a tree no proof covers; `link` in a home with no parent; `--class repos`). | not named | not stated | not checked |
| 89 | MRC-11 | #491 | [D2c] Not modelled, built: a home's removal (a reference is live only while the home's record names the entry and an output stands, so deleting a home leaves its references dead and `cache store prune` reclaims). | not named | not stated | not checked |
| 90 | MRC-11 | #491 | [D2d] Not modelled, built: the journal (`cache/reshape-journal.json`; a killed run is undone by the next `cache apply` before it plans). | not named | not stated | not checked |
| 91 | MRC-11 | #491 | [D3] `shaped = shared` with a tree kept private has no counterpart in the model (`MaterializedTreeMatchesItsStoreEntryAndIsOwned` does not describe it). The record lists such trees under `kept_private`. | variable `shaped`; invariant `MaterializedTreeMatchesItsStoreEntryAndIsOwned` | not stated | yes (both); `kept_private` occurs in no `.tla` |
| 92 | MRC-11 | #491 | [D4] The model's `ApplyCacheDescription` moves any class. `repos` is not moved in the code (refused by name; skipped with a note in a whole-home apply; MRC-11-DF-01). | action `ApplyCacheDescription` | not stated | yes |
| 93 | MRC-11 | #491 | [D5] `tools` and `pm` under `shared` are shaped as `private`: neither has a store entry of its own (MRC-9's decision). | not named (classes `tools`, `pm`; mode `shared`) | not stated | not checked |
| 94 | MRC-11 | #491 | [D6] The model was not edited, except that two command paths were added to the catalog line of `SkillManager.tla` (`cache apply`, `cache report`), as the assignment says. | catalog entries `cache apply`, `cache report` | Done in the PR. | yes (both strings) |
| 95 | MRC-11 | #491 | [S: What it does] The applied shape is persisted: `home clone` and `cache apply` write `cache/applied-shape.json`, "the model's `shaped`". A link is declared when the record lists it and it names that path in the home's parent, and a link stays declared after `cache set` until `cache apply` removes it. (This reverses the code side of the `shaped` differences reported in PR #485 D2 and PR #486 D2.) | variable `shaped` | not stated | yes |
| 96 | MRC-14 | #492 | [D1] `DerivedDataIsNeverStale` holds only for moves skill-manager makes. A commit made with git, a manifest edited in place, a link home's parent moving, or `cache apply` provisioning the runner leave the file stale; `repo show` reports each with the fix (DEF-MRC14-002). | invariant `DerivedDataIsNeverStale` | not stated | yes (`MonoRepoInternal.tla`) |
| 97 | MRC-14 | #492 | [D2] A target's last-run state in the derived file is as of generation. A build does not rewrite it (DEF-MRC14-003). | not named | not stated | not checked |
| 98 | MRC-14 | #492 | [D3] The model's "rendered reference" was not built, and there is no `ArtifactKind` entry: the derived data is one JSON file, and `skt repo` renders it. | the model's "rendered reference"; `ArtifactKind` | not stated | the exact phrase "rendered reference" and `ArtifactKind` occur in no `.tla` |
| 99 | MRC-14 | #492 | [D4] `repo derive` is a command the model did not have. It is in the desired catalog; no action was added. | catalog entry `repo derive` (no action) | Catalog entry done in the PR; no action added. | catalog string yes |
| 100 | MRC-14 | #492 | [D5] Mapping, not a difference: `MonoRepoDataGenerator` is the class behind the model's `DeriveMonoRepoData`. | `DeriveMonoRepoData` | none | yes (`DeriveMonoRepoData` and `MonoRepoDataGenerator` both occur in `MonoRepoInternal.tla`) |


### Rows per PR

| Ticket | PR | Rows |
| --- | --- | --- |
| MRC-2 | #479 | 16 |
| MRC-1 | #480 | 10 |
| MRC-4 | #481 | 4 |
| MRC-3 | #482 | 0 |
| MRC-6 | #483 | 4 |
| MRC-5 | #484 | 9 |
| MRC-8 | #485 | 6 |
| MRC-7 | #486 | 10 |
| MRC-10 | #487 | 10 |
| MRC-9 | #488 | 5 |
| MRC-12 | #489 | 5 |
| MRC-13 | #490 | 6 |
| MRC-11 | #491 | 10 |
| MRC-14 | #492 | 5 |
| MRC-16 | #494 | 0 |
| total | | 100 |

## Files

| File | What |
| --- | --- |
| `desired-reading.json`, `desired-reading.txt` | the full reading of the desired model: every configuration's declared expectation, outcome, seconds and violated names |
| `accepted-counts.json`, `accepted-counts.txt` | clauses (a) to (c) and the declarations of (d) on the accepted model |
| `accepted-tests.txt` | `pytest specs/program_model/tests -q` |
| `model-differences-raw.md` | the verbatim PR extracts behind the table |
| `load-average.txt` | `uptime` before and after |
