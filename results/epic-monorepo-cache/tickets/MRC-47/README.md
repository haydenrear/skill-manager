# MRC-47 evidence: the trash judges what it drops; destructive acts are journaled

Issue #550, epic `monorepo-cache` (branch `epic/monorepo-cache`), plan revision 12.

| file | what |
| --- | --- |
| `regression-red.txt` | the new regression file against 4ae9b7ba's engine: 32 failed, 1 passed (commit 40e7477c, tests only) |
| `wta-tests.txt` | `uv run --project wta pytest wta/tests -q` after the fix |
| `local-signal.txt` | the issue's local signal, `-k 'regression or trash'` |
| `runtests.txt` | `jbang RunTests.java` summary (WtaCase.java regenerated) |
| `repros/` | the step-2c review's engine repros (R2C-E1..E6, e3-control), re-pointed at a scratch folder through `env.sh` |
| `repros-before.txt` / `repros-after.txt` | the repros against 4ae9b7ba's wta and against this branch |
| `repros-after-followup.txt` | E6 continued: the older entry restored after the store came back |
| `fast-timing.txt` | `close-out --check --fast` on MRC-43's 60-unit fixture |
| `wta-pbt-run1/` | first 20 x 40 property run: ONE violation (wta-failstep, seed 12), fixed (below) |
| `wta-pbt/` | the property run after that fix, 20 seeds x 40 examples, with the MRC-47 generators |

## Repros, before and after

| repro | 4ae9b7ba | this branch |
| --- | --- | --- |
| E1 close-out --home-id X over a live outside worktree | ok, branch deleted, LOST | refused WTA-WT-BRANCH-CHECKED-OUT |
| E2 trash root inside the home via /tmp symlink | STEP-FAILED half way, LOST | refused WTA-OP-PRECONDITION-FAILED (both spellings) |
| E2b read-only home parent | --check safe, act STEP-FAILED, LOST | --check and act refuse WTA-OP-PRECONDITION-FAILED |
| E3 commit between load and print | ok, commit unreachable, LOST | refused WTA-WORK-DETACHED-COMMITS; the commit is HEAD of the live checkout (the script's final `exit 1` is its fall-through, no LOST line) |
| E4 decoy remote with uploadpack | ok, unpushed commit trashed | refused WTA-WORK-UNPUSHED-BRANCH (as the plain control) |
| E5 symlinked cross-device trash root (real HFS+ disk image, detached after) | STEP-FAILED half way, LOST | refused WTA-TRASH-CROSS-DEVICE |
| E6 restore into a store a later op removed | ok, fabricated store dirs, LOST | refused RESTORE-BLOCKED; the later entry restores the real store. The script's last line still prints its old LOST text because it checks H1/wt, which the (correctly) refused restore did not bring back; `repros-after-followup.txt` shows the follow-up |

Re-running E6 after the fix found one more case: restoring the OLDER remove after the store came back
put back a worktree whose branch a later `release --home-id h1` had taken (a checkout with no HEAD,
reported ok). Restore now refuses it, naming the trash entry that holds the branch; covered in
`test_regression_r2c_e6_restore_into_a_store_a_later_op_removed_refuses_and_fabricates_nothing`.

## --fast

Target under 8 s; measured 3.2-3.4 s (MRC-46 measured 29.4 s for `--check --offline` on the same fixture).
Three changes: `--fast` skips `cache/`; under `--check` the home is walked and located once (nothing is
locked, so a second walk proved nothing); stores are loaded and judged in a thread pool (read-only). Offline
judges commits once instead of twice, and `locate` asks git once per checkout. Same findings as the
sequential run (compared). `--fast --offline` is accepted (MRC-48's skt passes both).

## The property run found one

Run 1 (`wta-pbt-run1/`, 814 examples, 1 h 44 min): `wta-failstep` seed 12. A remove failed at its second
step, after the checkout had already moved into the trash. The engine's remedy said "re-run the same
command", but `remove --checkout C` now answers WTA-NOT-INSTALLED (C is gone), so the act stayed journaled.
The fix is `wta journal --store S --resume`, which finishes an act from its journal without the original
paths. WTA-OP-STEP-FAILED now names it. Regression:
`test_a_failed_step_after_the_checkout_moved_is_finished_by_journal_resume`. The harness follows the
remedy: re-run, then `journal --resume` if the journal is still pending.

## Property run (after the fix): `wta-pbt/`

20 seeds x 40 examples, 814 examples, 1 h 34 min, **0 violations, 0 unmapped refusals**. 26 of 61 catalog
cases reached. `restores_checked` 127, `restores_missed` 0, `items_prune_would_delete` 0 (the oracle counts
work that only the trash holds as LOST if `prune --trash` without --force would delete it).

What the new generators reached:
- `wta-failstep` (367 ops):
  - readonly parent: refused WTA-OP-PRECONDITION-FAILED (often alongside custody cases);
  - xdev symlinked root: refused WTA-TRASH-CROSS-DEVICE;
  - mid-act rename failure: WTA-OP-STEP-FAILED 10 times, followed by 16 abandons and 2 `journal --resume`, all finishing with no journal left.
- `wta-print-race` (307 ops): 302 refused, 0 losses.
- WTA-WT-BRANCH-CHECKED-OUT was reached through `git_checkout_outside`, and override remotes were drawn.
- **Gap:** `wta-restore-later` drew 0 operations. Its targets fall outside the machine's home focus, so restore-after-a-later-op ran only through the regression tests (E6) and the 127 immediate restores. Recorded as DEF-MRC47-005.
