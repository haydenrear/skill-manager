# MRC-45 evidence

| file | what |
| --- | --- |
| `regression-red.txt` | the failing-tests-first commit (7fbc7508) run against the unfixed engine |
| `regression-red-green.txt` | `test_regression_step2b.py` + `test_trash.py` against `git archive 5066c2e0 wta/src` (30 failed, 1 passed) and against this branch (31 passed); plus the later `clone_beside_a_stray_swap_dir` regression (red on 5066c2e0, green here) |
| `repros-after.txt` | the step-2b reviewer's `repros/engine/r*.sh` re-run against this engine, HOME redirected to scratch; each refuses with a named case and deletes nothing |
| `runtests-java.txt` | `jbang RunTests.java`: ALL PASSED, 2193 `[PASS]` lines (WtaCase.java regenerated with `ClientCase`) |
| `wta-pbt-run1/` | first 20 seeds x 40 run: 0 violations, 0 missed restores, 3 UNMAPPED internal faults (adopt: rename onto an occupied `.wta-adopting.git`, ENOTEMPTY), found by the new `fs_stray_swap_dir` generator; fixed in 218f23e5 |
| `wta-pbt/` | the run after the fix: green |

## Numbers

- `uv run --project wta pytest wta/tests -q`: **156 passed, 16 skipped**
- local signal `-k 'regression or trash'`: **50 passed, 1 skipped**
- `gen_catalog.py --check`: 58 cases, 6 client cases; 3 generated files current
- property run (`WTA_PBT=engine ... -k mrc45`, 20 seeds x 40, 10 rules): 837 examples (6 discarded), 5594 s;
  **0 violations** across 10 adapters, **0 unmapped refusals**; trash restore ran after 161 operations
  and returned every manifest item each time (0 missed); 0 operations took work only the trash held
  (every destructive act on work refused first). Catalog coverage **22 of 58** reached (MRC-42: 19 of 55),
  new: WTA-CHANGED-DURING-OP (201 refusals, all from wta-cas), WTA-WT-SUBMODULE, WTA-WORK-NESTED-REPO
  (the gitlink generator). wta-cas: 656 ops, all refused; wta-create-race: 228 ops, 0 refusals, 0 losses.
