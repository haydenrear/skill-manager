# MRC-57 evidence (items 1-8; item 9 follows MRC-56)

Plugin PR: haydenrear/tla-spec-dev-plugin#329, head b0f8e3e8 (base d0d42e91).

| File | What |
| --- | --- |
| `repros-before/` | step-2g R2G-C repros (`run-all.sh`, copied to a scratch dir with S rewritten) against plugin d0d42e91: every one exits 1, every control 0 |
| `repros-after/` | the same against b0f8e3e8: C1, C3..C8 exit 0. C2 still 1 (engine, MRC-56) |
| `new-tests-on-base-d0d42e91.txt` | `test_closeout_hardening.py` + `test_closeout_worktree.py` on d0d42e91: 25 failed (every finding's test), 9 passed (2 controls + unchanged tests) |
| `skt-tests.txt` | full skt suite, `SKT_WTA=<worktree>/wta` |
| `local-signal.txt` | `pytest -k 'closeout or wta'`: 322 passed (297 before: +25 new) |
| `regen-check.txt` | `regen_closeout_briefs.py --check`: exit 0 |
| `DEF-MRC54-001.txt` | step-2f DEF-MRC52-002 repro before/after `exit 0`: 1 -> 0 |
| `closeout-rehearsal.txt` | this worktree's close-out plan, rehearsed (plan only) |

No Java change in items 1-8 (`jbang RunTests.java` not run: nothing under `src/` changed).

## Reconciled with MRC-56 (item 9)

Rebased onto epic 9a735ed0 (MRC-56 merge b2f6f84a + plan record): no conflicts.
MRC-56's `result.inside` is rendered in both clients, read strictly (unknown
kind, missing path or kind, null or wrongly typed field = DISAGREES; only an
absent key means "not listed"). WTA-HOME-NESTED tests became listing tests;
WTA-DIR-UNREADABLE is mapped as a refusal.

- skt (plugin): `wta.inside_of` / `inside_lines` / `inside_alarms`, `skt status`
  rows `inside:<kind>`, close-out plan records `inside` verbatim and counts alarms.
  New `tests/test_closeout_inside.py` (real engine).
- Java: `WtaAnnouncement.inside()` (+ `Inside`, `Item`, `User`),
  `WtaCaseRendering.inside(..)` used by `WtaCommand.render` and the RunWta
  receipt. New `WtaInsideTest` (real engine, 4 tests) in `RunTests.java`.

| file (`reconcile-mrc56/`) | reading |
| --- | --- |
| `runtests.txt` | `jbang RunTests.java`: ALL PASSED, exit 0; only [FAIL] is the planted HOME-GUARD inner case |
| `skt-tests.txt` | full skt suite, `SKT_WTA`: 1006 passed, 3 skipped (no flake this run) |
| `local-signal.txt` | `-k 'closeout or wta'`: 337 passed |
| `regen-check.txt` | `regen_closeout_briefs.py --check`: exit 0 |
| `wta-tests.txt` | `wta/tests`: 185 passed, 9 skipped; `wta/` and `specs/` untouched (empty diff vs epic) |
| `closeout-rehearsal.txt` | re-rehearsal (plan only): BLOCKED by the home-close-out sync blocker; worktree step announced with its inside listing |
