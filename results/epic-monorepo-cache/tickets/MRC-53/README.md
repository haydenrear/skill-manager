# MRC-53 evidence: refuse, never keep, a directory holding another home (#562)

This is epic `monorepo-cache`, on branch `feature/mrc-53-refuse-nested`, based on 7aef48d0 at plan revision 15. The `wta/` at 7aef48d0 is identical to 0132354d's, the commit the step-2f review read.

## Findings, fixes and tests

The tests are in `wta/tests/test_nested.py`.

| finding | fix | test |
| --- | --- | --- |
| R2F-E1 (a home inside a checkout) | `plan._walk` descends into checkouts. `guard`/`_foreign` refuse with `WTA-HOME-NESTED` when a directory the plan removes holds a `.git` file of a worktree not in the plan, another home, or an unreadable directory. MRC-51's "kept: a nested home" is gone. | `test_nested_e1_a_home_inside_the_parents_checkout_refuses[close-out-home, close-out-worktree, remove, release]`, `test_nested_e1_the_parent_goes_once_the_child_is_closed_out` |
| R2F-E2 (an unsearchable rebase-merge/) | `store._held`: only a proven ENOENT/ENOTDIR counts as absent. Any other error makes the state unreadable: the plan refuses with `WTA-REF-UNREADABLE`, and the act keeps the branch. | `test_unreadable_e2_an_unsearchable_rebase_dir_refuses_release`, `test_unreadable_e2_the_act_keeps_the_branch_when_the_rebase_dir_turns_unsearchable` |
| R2F-E3 (ownership) | `plan_close_out_home`: this home's own record ids are `--home-id` plus the records whose `home` is this directory, never "its checkout lies here". Another home's worktree inside the directory is refused. | `test_nested_e3_a_record_belongs_to_the_home_it_names`, `test_nested_e3_a_record_outside_naming_another_home_is_never_claimed` |
| R2F-E4 (an unreadable directory) | The walk reports every directory it cannot list, and the answer refuses. | `test_unreadable_e4_an_unreadable_directory_refuses_close_out` |
| R2F-E5 (a store inside the parent) | A worktree of a store inside the directory belongs to this directory only when its record is this home's (or absent). A record naming another home whose `home` lies inside also refuses. | `test_nested_e5_a_home_on_a_store_inside_the_parent_refuses[True, False]` |
| `_rmtree` defect | `_rmtree` never calls the failing function by hand (under Python 3.13 it was `os.open`, which raised TypeError). It only makes listable directories writable and retries the whole removal. Whatever is still left raises OSError, so the act ends `WTA-STEP-FAILED` and the leftover is announced by the next run. | `test_unreadable_rmtree_never_calls_the_failing_fd_function`, `test_unreadable_a_failed_removal_is_step_failed_and_the_leftover_is_announced_next` |
| Re-walk at act time | `_Act.rewalk` runs before every directory removal (worktree, orphan, leftover, repository, home directory). Anything not in the plan gives `WTA-STEP-FAILED`, and that directory is kept. | `test_nested_the_act_walks_again_right_before_each_directory[directory, worktree]`, `test_nested_a_home_appearing_between_announce_and_act_refuses_the_act` |
| Home marker | A skill-manager home is recognised by its layout (`installed/` and `skills/`). A worktree's own `<worktree>/.skill-manager` is exempt. | `test_nested_a_skill_manager_home_layout_inside_refuses_but_the_worktrees_own_does_not` |
| allow_abbrev | `cli._Parser` sets `allow_abbrev=False` on every parser and subparser. | `test_nested_argv_no_abbreviation_is_accepted[...]`, `test_nested_argv_close_out_check_abbreviation_is_refused` |
| `--help` (DEF-MRC52-001) | `print_help` and `print_usage` raise into the JSON document (`result.help`, `result.prog`). Nothing else is printed. | `test_nested_help_is_one_json_document_on_stdout[...]`, `test_nested_help_as_a_process_prints_only_json` |
| DEF-MRC53-001 (found here, fixed inline) | `store.present()`. A store holding a worktree behind an unsearchable directory now loads. `locate` answers `REPO-UNREADABLE`. `worktree_state` raises instead of answering "missing". | covered by the property run's "locked" nested homes, and by `deferred/MRC-53.yaml` repro |
| Property run: this home's own worktree left aside by a kill | `_aside_of`: a `.<name>.wta-deleting-*` whose registration's path is gone is that registration's own. The home's close-out plans it instead of refusing it. | `test_nested_this_homes_own_worktree_left_aside_by_a_kill_is_not_another` |

Run against 7aef48d0's `wta/`, `test_nested.py` gave 26 failed and 2 passed (`nested-tests-on-base.txt`). The two that passed are the "after the child is closed out" and "record outside" regression guards. The last row's test was added after that run; it fails with `_aside_of` disabled.

The five step-2f repro scripts used to exit 1. Each now exits 0, with and without `CONTROL=1` (`repros-engine.txt`).

Two existing tests changed to match the new rule:
- `test_identity.py::test_nested_a_child_home_refuses_its_parents_close_out` was `..._is_kept_...`.
- `test_engine.py::test_close_out_home_with_a_moved_in_worktree_refuses_nested` was `..._deletes_only_the_directory`. Another home's worktree moved into the home is not in the plan, so it now refuses.

## Validation (`repository_unit`)

| command | result | file |
| --- | --- | --- |
| `uv run --project wta pytest wta/tests -q` | 161 passed, 8 skipped | `pytest-full.txt` |
| `uv run --project wta python wta/tools/gen_catalog.py --check` | current: 38 cases (0 retired), 6 client cases | `gen-catalog-check.txt` |
| `bash specs/program_model/run_tlc.sh AnnounceThenDelete` | 13 configurations ran AS DECLARED, including `_regression_nestedkeep` and `_probe_refusednested`. The main config passed at 21,874,440 states. `twostore` was skipped as slow, as declared. | `tlc-announce-then-delete.txt` |
| local signal `-k 'nested or guarantee or unreadable'` | 65 passed (35 on 7aef48d0) | `local-signal.txt` |

## Property run (nested homes and unreadable directories added)

Command: `WTA_PBT=announce WTA_PBT_OUT=... uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

**Final run** (`property-run/`): 20 seeds × 40 = 800 examples, **0 violations**, 1,470 s.

| measure | count |
| --- | --- |
| nested homes made | 317 |
| — in a home | 141 |
| — inside a checkout | 63 |
| — behind an unreadable directory | 113 |
| — on a store outside | 105 |
| — on a store inside the parent | 93 |
| — skill-manager layout | 119 |
| unreadable directories made | 164 |
| announcements refused `WTA-HOME-NESTED` | 75 |
| acts refused `WTA-HOME-NESTED` under the locks | 22 |
| acts stopped by the re-walk | 18 |
| killed acts finished after following the remedy: nested home closed first | 10 |
| killed acts finished after following the remedy: directory made readable | 13 |
| kills | 117 |
| killed or failed acts finished | 133 |
| deletions checked against announcements | 1,707 |

**First run** (`property-run-first/`): 12 violating examples, all G5 "re-announce names a subject the agent cannot act on". Every one was traced to one of two causes, and neither was a deletion:
1. The harness's remedy follower treated a second case about the home it had just closed out as unknown.
2. A real engine gap: a home's own worktree, left aside by a kill (`.repo.wta-deleting-*` inside the home), was refused as "moved here". `_aside_of` fixes it; test above.

A pass that seeds the same runs exposed a harness defect as well: `finish` iterated `killed` while `_act` appended to it. It is fixed.

**Sensitivity** (`sensitivity/`): the same harness was run with `guard` and `_Act.rewalk` disabled, at 3 seeds × 8 examples. It found 3 violating examples, including "G2 nested home n2's only file was deleted" twice. With them enabled, the same seeds give 0. The run predates the two harness fixes above.

## Not run

`skill-manager home close-out` was not run (assignment and epic-agent instruction, step-2f Q6).
