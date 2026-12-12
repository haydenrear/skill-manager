# MRC-28 vs MRC-41: today's commands, the same budget, two harnesses

Both measured today's commands (`wta/tests/adapters/today.py`) at 40 examples per seed, seeds 1..20, 10 rules per example at most. MRC-28's report is `../README.md` (harness before the step-1 review); MRC-41's is `README.md` here. The product did not change between them; every difference below is the instrument.

| | MRC-28 | MRC-41 |
| --- | ---: | ---: |
| examples counted | 934 | 829 |
| examples with no product operation | 468 of 934 (counted) | 73 (rejected, not counted) |
| product operations | 1543 | 3525 |
| wall clock (s) | 7150.0 | 10381.9 |

## Violations per adapter

MRC-28 attributed by co-present hazard and pooled "named" by SHA over every repository; MRC-41 attributes by cause and judges per repository, so the case columns are not the same measurement.

| adapter | MRC-28 ops | MRC-28 violations | MRC-41 ops | MRC-41 violations | MRC-41 by case |
| --- | ---: | ---: | ---: | ---: | --- |
| uninstall | 329 | 48 | 795 | 104 | WTA-REF-UNREADABLE x9, WTA-WORK-DETACHED-COMMITS x17, WTA-WORK-REFLOG-ONLY x7, WTA-WORK-STASH x20, WTA-WORK-UNCOMMITTED x1, WTA-WORK-UNPUSHED-BRANCH x50 |
| repo-release | 165 | 0 | 355 | 0 | - |
| close-out | 159 | 7 | 512 | 15 | WTA-HOME-OPERATOR-FILE x7, WTA-REC-UNREADABLE x2, WTA-WORK-REFLOG-ONLY x4, WTA-WORK-UNTRACKED-FILE x2 |
| sync | 327 | 0 | 1168 | 0 | - |
| sync-to | 447 | 1 | 293 | 3 | WTA-SYNC-PIN-DISCARDS-COMMITS x3 |
| skt-sweep | 116 | 3 | 402 | 0 | - |

## MAN3 paths found by generation

| id | MRC-28 | MRC-41 | MRC-41 adapters |
| --- | --- | --- | --- |
| MAN3-1 | no (0) | yes (1) | uninstall |
| MAN3-2 | no (0) | no (0) | - |
| MAN3-3 | yes (1) | yes (2) | close-out |
| MAN3-4 | yes (1) | yes (3) | sync-to |
| MAN3-5 | yes (6) | yes (7) | close-out |
| MAN3-6 | no (0) | no (0) | - |

MRC-28's MAN3-3 and MAN3-4 were credited by co-presence (review H1/H2); MRC-41 credits a path only when its mechanism holds (see `wta/tests/properties/judge.py`).

## Catalog coverage

- MRC-28: 18 of 50 reported reached, of which 13 were refused with or lost under (the other 5 were trigger-only, and its triggers were world-wide).
- MRC-41: 15 of 50 reached (refused with or lost under); 3 more trigger-only, triggers tied to what the operation acted on.

| case | MRC-28 (excl. trigger-only) | MRC-41 |
| --- | --- | --- |
| WTA-GIT-QUERY-FAILED | yes | yes |
| WTA-HOME-OPERATOR-FILE | yes | yes |
| WTA-REC-UNREADABLE | yes | yes |
| WTA-REF-UNREADABLE | no | yes |
| WTA-REPO-UNREADABLE | yes | yes |
| WTA-STORE-HAS-DEPENDENTS | yes | yes |
| WTA-SYNC-PIN-DISCARDS-COMMITS | yes | yes |
| WTA-WORK-DETACHED-COMMITS | yes | yes |
| WTA-WORK-REFLOG-ONLY | no | yes |
| WTA-WORK-STASH | yes | yes |
| WTA-WORK-UNCOMMITTED | yes | yes |
| WTA-WORK-UNPUSHED-BRANCH | yes | yes |
| WTA-WORK-UNTRACKED-FILE | yes | yes |
| WTA-WT-MISSING | yes | yes |
| WTA-WT-MOVED | yes | yes |

Gained: WTA-REF-UNREADABLE, WTA-WORK-REFLOG-ONLY. Lost: none.

## Reading it

- **More operations, not more examples.** MRC-41 counted 829 examples (Hypothesis keeps a few
  replays beyond 800); MRC-28 counted 934, half of which ran no product operation. MRC-41
  rejected 73 empty examples instead of counting them, and its weighted machine ran 3525
  operations against 1543, so per-adapter violation counts are not rates. Compare by case.
- **MAN3-1 by generation**: `examples.jsonl` holds one clean instance (solo topology:
  side branch in the root's mono-repo, `corrupt ref` (garbage), `expire reflog (all)`,
  `uninstall hello-mono-repo` exits 0 and loses the commit, holder
  `ref:refs/heads/side-1 (damaged)`). Its (adapter, case) class, uninstall x
  WTA-REF-UNREADABLE, was shrunk from an earlier, non-MAN3 instance (the standalone skill),
  so `reproductions/` has no MAN3-1 file; find it with
  `jq -c 'select(any(.ops[].losses[]; .man3=="MAN3-1"))' examples.jsonl`.
- **MAN3-2 and MAN3-6 were still not generated.** Both need a four-step chain with nothing
  else visible in the same repository (today's commands refuse on any visible work); the
  MRC-27 sensitivity traces still reach all six (`test_mrc27_traces.py`, 6 passed in this
  run). MAN3-6 appeared once in a 3-seed tuning run (seeds 1-3, an earlier weighting).
- **skt-sweep's 3 MRC-28 violations are 0 here.** In MRC-28 they were operator files in t1's
  home tagged MAN3-5; MRC-41 reached MAN3-5 only through close-out (7). skt-sweep did lose a
  moved ticket worktree's detached commit in a tuning run (WTA-WT-MOVED, its own home, not
  MAN3-2); the full run did not repeat it.
- **Trigger-only cases** (reported, not counted): WTA-WT-ORPHANED, WTA-REC-BASELINE-UNPUBLISHED,
  WTA-SYNC-NEEDS-MERGE.
