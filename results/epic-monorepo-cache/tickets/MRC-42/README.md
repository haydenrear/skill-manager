# MRC-42 evidence: the step-2 engine reproductions (E1-E6)

| file | what |
| --- | --- |
| `regression-red.txt` | `uv run --project wta pytest wta/tests -q -k regression` on 7bc786fe (commit 5d600b6d, tests only): 16 failed, 1 passed (the passing one is a keeps-working check, not a reproduction). Addendum: the regression the property run found, run against the 7bc786fe engine source: red. |
| `regression-green.txt` | the same tests after the fix: 18 passed |
| `wta-pbt/` | the engine with the MRC-42 rules, 20 seeds x 40 examples, 10 rules (`WTA_PBT=engine uv run --project wta pytest wta/tests/properties -q -k mrc42 -s`) on 19c405a0 |
| `sensitivity-7bc786fe/` | the same rules against the 7bc786fe engine (`WTA_PBT_ENGINE_SRC=<git archive 7bc786fe wta/src>`), 5 seeds x 20: 5 violations, all WTA-WORK-UNPUSHED-BRANCH from a locally written tracking ref (E4) |
| `home-close-out.txt` | `skill-manager home close-out` of this worktree's home into the project home |

## Property run (wta-pbt/)

836 examples (28 that ran no product operation were rejected and not counted), 3,708 operations,
**0 violations, 0 unmapped refusals**. 19 of 55 catalog cases reached (refused with or lost
under), counting no trigger-only case; WTA-REC-UNREADABLE is trigger only. The new
WTA-WT-UNACCOUNTED is reached. wta-race ran 17 times (3 refused).

An earlier 20x40 run on 294758c4 found the move-detect defect fixed in 19c405a0
(`git worktree repair` exits 1 beside a broken sibling registration after repairing the target;
regression `test_regression_mrc42_pbt_move_detect_repairs_beside_a_broken_sibling`). The run
before that, on f237dff3, had a broken wta-race wrapper (every race op an unmapped exit 1);
that is what the unmapped-refusal assertion is for.

## How "published" is decided (E4)

`git ls-remote --heads --tags <remote>` for every configured remote, at decision time. A commit
is published when it is reachable from an advertised tip; a tip the store lacks is fetched as
objects only (`fetch --no-write-fetch-head --no-tags`, gc off: no ref changes). `refs/remotes/*`
is judged like any other ref the operation drops. Remotes are asked only when something would
otherwise be lost, so an operation that keeps the store never reaches the network; a remote
that does not answer (non-zero, or 30 s) confirms nothing.

## Local signal (goal GOAL-no-silent-loss)

`uv run --project wta pytest wta/tests -q -k regression`: 16 of 16 reproductions red before,
18 of 18 regression tests green after. Expected effect "E1-E4 repros refuse; 0 violations at
20x40 with the new rules": met on both counts.
