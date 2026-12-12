# MRC-30 evidence: wta, the worktree engine

Branch `feature/mrc-30-wta-core`, base `60f483bb` (epic tip at dispatch). Measured on
`210197c2` (the committed engine and adapter).

## REQUIRED validation (`validation.repository_unit`)

```
uv run --project wta pytest wta/tests -q
-> 67 passed, 13 skipped in 47.07s
```

The 13 skipped are the slow harness runs gated on `WTA_PBT` (today's baseline, the MRC-27
traces, and this ticket's two engine runs below).

`uv run --project wta python wta/tools/gen_catalog.py --check` -> `52 cases; 3 generated files current`.

## Local signals

| goal | local signal | expected effect | reading |
| --- | --- | --- | --- |
| GOAL-no-silent-loss | `uv run --project wta pytest wta/tests/properties -q` (engine run: `WTA_PBT=engine ... test_engine_properties.py`) | 0 violations on the engine adapter | **0 violations** across 6 engine adapters, 250 examples (5 seeds x 40, 10 rules), 454 engine operations, 125 refusals |
| GOAL-errors-are-cataloged-effects | `uv run --project wta pytest wta/tests -q -k catalog` | every engine outcome a catalog case; 0 uncataloged exceptions | `8 passed`; engine run: **0 unmapped refusals**, 0 internal faults (an engine fault is surfaced as UNMAPPED by the adapter, so it would count here) |

This is a modest budget, not the goal's proposed 2,000 examples per adapter. MRC-40 decides the goal.

## Property run (engine adapters)

```
WTA_PBT=engine WTA_PBT_EXAMPLES=40 WTA_PBT_SEEDS=1,2,3,4,5 \
  uv run --project wta pytest wta/tests/properties/test_engine_properties.py -q -s
-> 1 passed in 425.18s
```

Report: `wta-pbt/README.md`, `wta-pbt/baseline.json`, `wta-pbt/examples.jsonl`. The report's
title still says "today's commands (MRC-28)": that is the harness's fixed title
(DEF-MRC30-001).

| adapter | ops | refused | violations |
| --- | ---: | ---: | ---: |
| wta-add | 70 | 0 | 0 |
| wta-remove | 91 | 53 | 0 |
| wta-release | 99 | 41 | 0 |
| wta-prune | 89 | 13 | 0 |
| wta-move-detect | 58 | 0 | 0 |
| wta-close-out | 47 | 18 | 0 |

Catalog coverage: 16 of 52 cases reached (triggered, refused with or lost under). An
earlier run of the same budget, made before the last three commits, also read 0
violations and 0 unmapped.

## The MAN3 end states, met by the engine

```
WTA_PBT=engine uv run --project wta pytest wta/tests/properties/test_engine_traces.py -q
-> 5 passed
```

The operator steps of `test_mrc27_traces.py` (the steps that make today's commands lose
work), ended with the engine's verb. In every case the oracle finds no loss.

| path | engine answer |
| --- | --- |
| MAN3-1 | release refuses `WTA-REF-UNREADABLE` |
| MAN3-2 | the sibling's release succeeds and keeps the moved worktree's registration; a prune with nothing named gone refuses `WTA-WT-MISSING` |
| MAN3-3 | close-out refuses `WTA-WORK-UNPUSHED-BRANCH` (and the edited record `WTA-HOME-TREE-EDITED`) |
| MAN3-5 | close-out refuses `WTA-HOME-OPERATOR-FILE` |
| MAN3-6 | release refuses `WTA-WORK-REFLOG-ONLY` |
| MAN3-4 | no trace: it is a sync path, and sync is not one of this ticket's verbs |

## Home close-out

`skill-manager home close-out --home <worktree>/.skill-manager --into <project>/.skill-manager`
exits 1 with `would-update plugin:tla-spec-dev`. This refusal was known and expected; it is
not custody-only, so no `--force` was used.

## After merging MRC-41 (#536, epic tip 358f3108) — the current reading

Merge commit `58327ac3`. MRC-41's harness attributes losses by cause and per repository,
rejects examples that ran no product operation, and counts a case as reached only when an
operation refused with it or lost work under it (trigger-only cases are listed apart).

- `uv run --project wta pytest wta/tests -q` -> **77 passed, 13 skipped**.
- `WTA_PBT=engine uv run --project wta pytest wta/tests/properties/test_engine_traces.py -q` -> 5 passed
  (the MRC-27 trace steps are unchanged by MRC-41; the new per-repo oracle finds no loss).
- `WTA_PBT=engine WTA_PBT_EXAMPLES=40 WTA_PBT_SEEDS=1,2,3,4,5 uv run --project wta pytest
  wta/tests/properties/test_engine_properties.py -q -s` -> 1 passed in 814.85s (`wta-pbt/`, overwritten).

| adapter | ops | refused | violations |
| --- | ---: | ---: | ---: |
| wta-add | 93 | 0 | 0 |
| wta-remove | 243 | 166 | 0 |
| wta-release | 228 | 177 | 0 |
| wta-prune | 130 | 28 | 0 |
| wta-move-detect | 192 | 0 | 0 |
| wta-close-out | 102 | 81 | 0 |

**209 examples counted (8 rejected because they ran no product operation), 988 engine operations, 452 refusals, 0 violations, 0 unmapped refusals.**
14 of 52 cases are reached, not counting trigger-only ones: REF-UNREADABLE, WORK-UNPUSHED-BRANCH,
WORK-STASH, WORK-REFLOG-ONLY, WORK-DETACHED-COMMITS, WORK-UNCOMMITTED, WORK-UNTRACKED-FILE,
WORK-IGNORED-FILE, WT-MOVED, WT-MISSING, STORE-HAS-DEPENDENTS, HOME-OPERATOR-FILE,
HOME-TREE-EDITED and NOT-INSTALLED. Two more are trigger-only: WT-ORPHANED and REC-UNREADABLE.
The earlier sections above are the pre-merge reading, kept for comparison.
