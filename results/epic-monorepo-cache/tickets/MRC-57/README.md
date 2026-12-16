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
