# MRC-51 evidence: plan identity, git's "checked out", convergence, nested homes (#558)

Epic `monorepo-cache`, branch `feature/mrc-51-plan-identity` (base 32c11d4a, whose `wta/` is
identical to 0853c650), plan revision 14.

## Findings to fixes to tests

| finding | fix (wta/src/wta) | test (wta/tests/test_identity.py) |
| --- | --- | --- |
| R2E-E1 identity | `Plan.worktree` announces `state` (present/missing/foreign) and the digest covers it; `_Act._worktree` removes a directory only while `store.worktree_state` says present, else keeps it (WTA-WT-KEPT, new catalog case) | `test_identity_e1_a_stale_path_another_store_reused_is_plan_changed_and_then_kept`, `test_identity_e1_the_act_verifies_identity_between_its_steps[close-out-worktree,release]` |
| R2E-E2 release order | `plan_release`: branches, record (or the store) before the worktree; `_remnant` lets `--checkout` find an orphan of a deleted store and leftovers; `_resolve` finds a record-less worktree on the home's namespace | `test_guarantee_g5_release_by_checkout_killed_at_every_step_is_finished_by_checkout[store-shared,store-whole]`, `test_release_orders_branches_and_record_before_the_worktree` |
| R2E-E3 rebase/bisect | `store._held`: git's `branch_checked_out()` from git's files (HEAD, rebase head-name, update-refs, BISECT_START); `_in_use` reads it; `_branch` re-reads registrations right before `update-ref -d <ref> <sha>` | `test_identity_e3_a_branch_another_worktree_is_rebasing_is_kept`, `..._a_rebase_started_mid_act_keeps_the_branch`, `..._is_bisecting_from_is_kept` |
| R2E-E4 id reuse | `Registration.ident` (admin dir + `.git` file); `planned` holds identities in `_others_hold`, `_in_use` | `test_identity_e4_a_worktree_added_between_steps_at_a_reused_id_keeps_the_store`, `test_identity_e4_the_store_recheck_matches_by_identity_not_id` |
| R2E-E5 unreadable HEAD | `_refuse_blind` (plan: WTA-REF-UNREADABLE); `_blind` (act: branch kept) | `test_identity_e5_a_worktree_whose_head_cannot_be_read_refuses`, `..._a_head_unreadable_mid_act_keeps_the_branch` |
| R2E-E6 leftovers | `Plan.leftovers`: `.<name>.wta-deleting-*` beside every locked store, worktree path and home is announced (kind `directories`) and removed by a `leftover` step; `_after_rename` kill hook | `test_guarantee_g5_a_kill_between_rename_and_removal_is_announced_and_removed[0,1,2]`, `test_guarantee_g5_a_worktree_killed_after_its_rename_is_finished_by_checkout` |
| Q3 nested homes | `plan_close_out_home`: a record whose home lies inside (or another home's worktree inside) is kept, never in the set; the directory is kept with it | `test_nested_a_child_home_is_kept_by_its_parents_close_out` |
| `_directory` window | `_Act._directory` re-walks the home right before it goes; a worktree of an outside store registered there stops it (STEP-FAILED) | `test_identity_the_directory_step_keeps_a_worktree_of_an_unplanned_store_added_inside` |
| DEF-MRC51-002 (inline) | `ops._add_locked` reads `holds` | `test_identity_add_sees_a_branch_being_rebased_as_checked_out` |

All 20 tests fail on 32c11d4a (`identity-tests-on-base.txt`: 20 failed) and pass after.
The six step-2e repro scripts exit 1 on 32c11d4a and 0 after (`repros-engine.txt`).

## Validation (`repository_unit`)

| command | result | file |
| --- | --- | --- |
| `uv run --project wta pytest wta/tests -q` | 132 passed, 8 skipped | `pytest-full.txt` |
| `uv run --project wta python wta/tools/gen_catalog.py --check` | current; 37 cases (0 retired), 6 client cases | `gen-catalog-check.txt` |
| `bash specs/program_model/run_tlc.sh AnnounceThenDelete` | 11 configurations AS DECLARED (incl. `_regression_pathreuse`, `_probe_keptforeign`); twostore skipped as slow, as declared | `tlc-announce-then-delete.txt` |
| local signal `-k 'guarantee or identity or nested'` | 44 passed | `local-signal.txt` |

## Property run (G5 kill points added)

`WTA_PBT=announce WTA_PBT_OUT=... uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

- **Final run** (`property-run/`): 20 seeds x 40 = 800 examples, **0 violations**, 1,420 s.
  108 kills (66 before a step, 42 between a rename aside and its removal; 20 of
  `release --checkout`), 112 killed or failed acts finished, 1,813 deletions checked against
  announcements, 2 leftovers announced and removed by the next verb.
- **First run** (`property-run-first/`), before the harness's sweep and DEF-MRC51-003: 2
  violating examples. Seed 11/30: a leftover beside a worktree after a whole-store
  `release --store` was killed was reachable only by `release --checkout` (design: "the next
  destructive verb on that store or home"); the harness now sweeps with those verbs. Seed 3/26:
  a store re-created at the same path after a kill makes the re-run refuse WTA-WT-MOVED
  (nothing deleted; DEF-MRC51-003).

## Not run

`skill-manager home close-out --home <worktree home> --into <project home>`: the permission
system denied it in this session; not retried.
