# MRC-49 evidence: wta announces what it deletes (#554)

Epic `monorepo-cache`, branch `feature/mrc-49-announce-then-delete` (base 7721d887), plan
revision 13. Design: `results/epic-monorepo-cache/design/announce-then-delete.md`. Model:
`specs/program_model/AnnounceThenDelete.tla` (unchanged).

## Commits

| commit | what |
| --- | --- |
| 9d51d086 | G1-G6 tests, committed first and failing on the judging engine (`guarantees-red.txt`: 21 failed, 3 passed -- the three G6 tests already held, the old store creator used temp+rename) |
| 3351fe8f | the engine: custody, trash, journal, fingerprint, adopt deleted; announce/act; catalog retirements and new cases |
| 203a15f6 | the property harness; deferred findings |
| (this) | evidence |

## Gates

| gate | result | file |
| --- | --- | --- |
| `uv run --project wta pytest wta/tests -q` | 107 passed, 8 skipped | `pytest-full.txt` |
| `uv run --project wta pytest wta/tests -q -k 'announce or guarantee'` | 34 passed, 1 skipped | `local-signal.txt` |
| `uv run --project wta python wta/tools/gen_catalog.py --check` | current; 65 cases (29 retired), 6 client cases; no retired case named by engine code | `gen-catalog-check.txt` |
| `bash specs/program_model/run_tlc.sh AnnounceThenDelete` | 6 configurations AS DECLARED (twostore skipped as slow, as declared) | `tlc-announce-then-delete.txt` |
| `jbang RunTests.java` | ALL PASSED, exit 0 | `runtests-summary.txt` |
| property run, 20 seeds x 40 | 0 violations in 800 examples | `property-run/` |
| `skt ticket close mrc-49-announce-then-delete --dry-run` | refused: `plugin:tla-spec-dev (updated)` -- not custody only | `ticket-close-dry-run.txt` |

## The guarantees: one test each, and the mechanism it fails without

Each mechanism was removed in turn (`ablation/sitecustomize.py`, `WTA_MUT=<name>`, applied
in-process and in every `python -m wta` subprocess) and the guarantee's tests run
(`ablation/run.sh`, results in `ablation/results.txt`):

| | test | mechanism removed | fails |
| --- | --- | --- | --- |
| G1 | `test_guarantee_g1_a_branch_that_moves_between_steps_is_kept[store-kept,store-planned]` | `update-ref -d` without the announced old value; the store step's ref re-check | 2 of 5 G1 tests (the other 3 are the digest's: bare `--yes`, a commit before act, an unannounced digest) |
| G2 | `test_guarantee_g2_a_branch_another_home_has_checked_out_is_announced_kept`, `..._switching_onto_the_branch_mid_act_keeps_it` | the in-use check (plan and act) | 2 of 3 |
| G3 | `test_guarantee_g3_a_store_is_planned_only_when_no_other_home_holds_anything[worktree,branch-only]`; `test_guarantee_g3_wta_add_takes_the_store_lock` | the other-holder check; add's store lock | 2 of 3; 1 of 1 |
| G4 | `test_guarantee_g4_a_second_run_never_acts_while_one_holds_the_store`, `..._an_act_refuses_while_another_process_holds_the_lock` | the act's store lock | 2 of 2 |
| G5 | `test_guarantee_g5_a_kill_at_every_step_re_announces_and_completes[release-last,close-out-home,close-out-worktree]` | the step order (reversed) | 3 of 4 (`remove` has two steps whose order does not matter) |
| G6 | `test_guarantee_g6_a_store_another_run_created_meanwhile_is_never_touched[create-fails,create-loses-the-race]` | discard only the private creating directory | 2 of 3 |

## Property run

20 seeds x 40 examples = 800 examples, up to 12 steps each: **0 violations**
(`property-run/README.md`, `report.json`, `steps.log.gz`). Per guarantee: G1 743 confirmed acts,
1,931 deletions checked against the announcement, 412 PLAN-CHANGED, 173 PLAN-REQUIRED, 30 branches
kept; G2 151 switches onto another home's branch, 12 kept in use; G3 246 stores planned, 99
deleted, 10 adds refused STORE-BUSY mid-act; G4 175 of 246 second runs hit a held store and were
refused STORE-BUSY; G5 82 kills, 82 finished; G6 154 create races. The first run reported 3
violations, all harness bugs (replayed, fixed, explained in `property-run/README.md`).

The harness is sensitive: with BranchCAS and the store re-check removed it finds the G1
violation in 12 examples (`harness-sensitivity.txt`; `mutrun.py`).

## Size

| | before (7721d887) | after |
| --- | --- | --- |
| `wta/src/wta` hand-written (excluding generated `cases.py`) | 5,214 | 1,987 (-3,227) |
| `wta/src/wta` including `cases.py` | 6,126 | 3,027 (-3,099) |
| `wta/tests` | 7,548 | 5,557 (-1,991) |

Per file before: adopt 953, custody 614, fingerprint 128, trash 1,045, ops 1,614, store 448,
cli 187, outcome 106, git 110. After: plan 731 (new), ops 529, store 341, cli 153, outcome 114,
git 110; adopt, custody, fingerprint, trash deleted.

## Retired cases (kept in the catalog with `retired: true`)

29: the nine `WTA-WORK-*`; `WTA-WT-SUBMODULE`, `WTA-WT-UNACCOUNTED`;
`WTA-REC-BASELINE-UNPUBLISHED`, `WTA-REC-HOLDING-DISAGREES`; `WTA-OP-INTERRUPTED`,
`WTA-OP-STEP-FAILED`, `WTA-CHANGED-DURING-OP`, `WTA-OP-PRECONDITION-FAILED`; the three
`WTA-TRASH-*`; `WTA-CACHE-NOT-JUDGED`; `WTA-HOME-OPERATOR-FILE`, `WTA-HOME-TREE-EDITED`; the six
`WTA-ADOPT-*`. New: `WTA-PLAN-CHANGED`, `WTA-PLAN-REQUIRED` (refusals), `WTA-BRANCH-KEPT`
(warning), `WTA-STEP-FAILED` (error), and the `announced` outcome (exit 0).

## Retired tests

| file | lines | reason |
| --- | --- | --- |
| `wta/tests/test_trash.py` | 231 | the trash (`wta trash`, `prune --trash`) is deleted |
| `wta/tests/test_adopt.py` | 449 | `wta adopt` is deleted (migration is the documented fetch/add/announce sequence, `test_engine.py::test_migration_...`) |
| `wta/tests/test_regression_step2.py` | 370 | step-2 reproductions of custody judgements (unpushed, stash, reflog-only, remote trust) the engine no longer makes; the env scrub, move-detect and sibling-kept tests were ported to `test_engine.py` |
| `wta/tests/test_regression_step2b.py` | 398 | step-2b: changed-during-op fingerprints, journals, trash roots -- all deleted; move-detect two copies / busy / locked ported |
| `wta/tests/test_regression_step2c.py` | 598 | step-2c: journal resume/abandon, transport-override trust, trash restore/prune, `--check --fast`; R2C-E1's in-use shape is now G2 (`test_guarantees.py`, `test_engine.py::test_close_out_home_announces_a_branch_checked_out_outside_as_kept`); the client-remedy test moved to `test_catalog.py` |
| `wta/tests/properties/adapters/wta_engine.py` (+ `__init__.py`) | 838 | the NoSilentLoss engine adapter: drives `trash restore`, `journal`, `adopt` and judges custody |
| `wta/tests/properties/test_engine_properties.py` | 44 | NoSilentLoss over the engine: not the engine's property any more (replaced by `test_announce_properties.py`) |
| `wta/tests/properties/test_adopt_properties.py` | 45 | adopt is deleted |
| `wta/tests/properties/test_engine_traces.py` | 92 | MAN3 end states ended by custody refusals |
| `wta/tests/properties/test_mrc42_properties.py`, `test_mrc45_properties.py`, `test_mrc47_properties.py` | 165 | the step-2/2b/2c review classes (remote trust, trash restore, journal) run through the retired adapter |

Also removed from the MRC-28 harness: `machine.py`'s trash restore check and
`test_harness_units.py`'s race-wrapper test (both imported the retired adapter).

## Not done here (deferred, `results/epic-monorepo-cache/deferred/MRC-49.yaml`)

DEF-MRC49-001 model gap (store step), -002 the two new live cases, -003 clients and the
`announced` outcome (MRC-50), -004 WorktreeEngine's retirement in specs/, -005 the MRC-28
baseline's retired vocabulary.
