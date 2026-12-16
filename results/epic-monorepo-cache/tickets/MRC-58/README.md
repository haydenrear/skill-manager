# MRC-58 evidence: a listed repository's state is git's view plus every commit only here (#572)

Epic `monorepo-cache`, branch `feature/mrc-58-commits-only-here`, based on the epic tip db312e60
(plan revision 17). The rule is owner Q1 at step 2h: commits only here plus git's own view of
changes, no fingerprint of files; owner Q2: `--shared` clones are out of scope.

## Findings, fixes and tests

The tests are in `wta/tests/test_only_here.py`. All 25 fail on db312e60 and pass on this branch
(`base-db312e60-repro-tests.txt`; the ignored-file test fails on the base only because the warning
did not yet say ignored files are not looked at).

| finding | fix | test |
| --- | --- | --- |
| R2H-E1 (submodule git dirs) | `only_here_repo` walks `modules/**` (also `worktrees/<id>/modules/**`); `only_here_worktree` covers the admin dir's submodules | `test_only_here_e1_...[target worktree, nested repository]` |
| R2H-E7 (per-worktree refs, stash history) | refs/HEAD/reflogs read per git-dir context (`for-each-ref`, `reflog show --all`), `refs/worktree/*` included | `test_only_here_e7_...` (wtref, stash) |
| R2H-E2 (status hash blind spots) | status `-uall` plus `diff` (hash of `git diff HEAD`); ignored files NOT looked at (owner rule) | `test_only_here_e2_...[untrackeddir, reedit]`; `..._an_ignored_file_is_not_looked_at_by_the_owners_rule` asserts the documented behaviour |
| R2H-E3 (target's own state) | every deleted worktree carries its state; digest covers it; each act step (`rewalk`, `_store`) compares it again | `test_only_here_e3_...` (+ 3 mid-act variants), `..._a_store_step_stops_...` |
| R2H-E11 (failed git status) | `_g` raises `_Unread` -> WTA-DIR-UNREADABLE | `test_only_here_e11_...` |
| R2H-E5 (unreadable inside .git/bare) | `_readable` walks `.git`, bare stores and deleted admin dirs | `test_only_here_e5_...[nested-git, bare-store]` |
| R2H-E8 (deep tree) | OSError in the walk -> WTA-DIR-UNREADABLE | `test_only_here_e8_...` |
| R2H-E9 (`.git` before bare) | order swapped in `inventory` and `_walk` | `test_only_here_e9_...` |
| R2H-E6 = DEF-MRC56-001 (inside stores unlocked) | `inventory` adds inside stores/repositories to `plan.locks`; `run_verb` takes them (`_inside_locks`) | `test_only_here_e6_...` |
| R2H-E4 (marker skipped) | `write_home_marker` creates the home directory | `test_only_here_e4_...` |
| DEF-MRC56-002 (one level up) | `_repository` lists users in `result.store_states`; WTA-STORE-HAS-DEPENDENTS retired, text corrected (no alternates) | `test_only_here_def_mrc56_002_...`, `test_engine.py::test_remove_of_a_main_worktree_with_linked_worktrees_lists_them` |
| R2H-E10 | out of scope (owner Q2) | none |

The step-2h repro scripts run against this branch: `repros-engine.txt`. All exit 0 except E10 (out
of scope), E2 `MODE=ignored` (by the owner's rule) and E4 (its `rm -f` removes the marker the fix
writes; DEF-MRC58-001).

## Validation

| command | result | file |
| --- | --- | --- |
| `GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 uv run --project wta pytest wta/tests -q` | 210 passed, 10 skipped | `pytest-no-global-git.txt` |
| `uv run --project wta python wta/tools/gen_catalog.py --check` | 39 cases (2 retired), current | `gen-catalog-check.txt` |
| `bash specs/program_model/run_tlc.sh AnnounceThenDelete` | 15 configurations as declared; main 53,020,324 states, 2,924 s; twostore skipped as declared | `tlc.txt` |
| `jbang RunTests.java` | ALL PASSED, 2,265 PASS lines; the only FAIL line is the planted HOME-GUARD inner case | `runtests.txt` |
| local signal `-k 'inside or only_here or guarantee'` | 90 passed, 1 skipped | `local-signal.txt` |

## Property run (`property-run/`)

20 seeds x 40 = 800 examples, 3,227 s, **0 violations**. New threats: submodule 91, per-worktree
ref 66, stash history 88, local-only branch 85, nested clone 91; late work: untracked-dir 143,
re-edit 150, new top-level file 322, ignored 158. Commits only here named when lost: submodule 20,
wtref 13, nested clone 16, local branch 5, stash 4. Acts stopped by a re-check of a deleted
worktree's own state 65; PLAN-CHANGED 439; acts ok 645. Ignored files deleted (by rule, counted,
not judged): 12.

## Sensitivity

- `sensitivity/` (both off: no commits only here, constant git status/diff; 5 x 8): 4 violating
  examples (work git reported, deleted after the announcement).
- `sensitivity-only-here/` (only "commits only here" off; 10 x 8): 1 violating example, a submodule
  commit in `<store>/worktrees/a1/modules/sub1` lost unnamed.

## Not run

`skill-manager home close-out` and any `--yes` were not run. The close-out rehearsal (plan only)
is in the PR body and the hand-back.
