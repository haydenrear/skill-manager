# MRC-31 evidence: `wta adopt`

Branch `feature/mrc-31-wta-adopt`, base `c8802ff7` (epic tip; MRC-30 #535 merged).

## REQUIRED validation (`validation.repository_unit`)

```
uv run --project wta pytest wta/tests -q
-> 103 passed, 14 skipped in 82.41s
```

The 14 skipped are the slow harness runs gated on `WTA_PBT` (now including
`test_adopt_properties.py`). `uv run --project wta python wta/tools/gen_catalog.py --check`
-> `54 cases; 3 generated files current`.

`wta/tests/test_adopt.py` (26 tests): full clone carrying branches, an annotated tag, the
stash, a reflog-only commit, branch and HEAD reflogs, a staged change, an edit, untracked,
ignored and nested-repository files, hooks; detached HEAD; store stash merge; conflicting
tag; sparse-checkout; every refusal (remote mismatch, own worktrees, absorbed submodules,
alternates, in-progress merge, unreadable ref, store's own checkout, home already holding a
checkout, missing dir, no provenance, unknown commit, orphan without provenance, copy of a
live worktree); copied unit by record and by flags; orphan recovery; moved worktree
re-registered; rollback on a failed verification; interruption before, during and after
the swap.

## Local signal (GOAL-no-silent-loss)

```
WTA_PBT=engine WTA_PBT_EXAMPLES=40 WTA_PBT_SEEDS=1,2,3,4,5 \
  uv run --project wta pytest wta/tests/properties -q -k adopt -s
-> 1 passed in 899.80s
```

Report: `wta-pbt/` (README.md, baseline.json, examples.jsonl). The report title still says
"today's commands" (DEF-MRC30-001).

- examples 206 (11 rejected: no product op), engine operations 998, **violations 0**,
  **unmapped refusals 0**
- wta-adopt: 187 operations, 111 refused (STORE-HAS-DEPENDENTS 46, ADOPT-REMOTE-MISMATCH 38,
  ADOPT-CANNOT-CARRY 19, REF-UNREADABLE 16), 76 completed, 0 violations
- catalog coverage: 16 of 54 reached (refused with or lost under); 1 more trigger-only, not
  counted. New to this run vs MRC-30: ADOPT-REMOTE-MISMATCH, ADOPT-CANNOT-CARRY.

expected_effect "adopt rules hold NoSilentLoss": met at this budget (0 violations). Modest
budget, not the goal's proposed 2,000 per adapter; MRC-40 decides.

## home close-out

`home-close-out.txt`: exit 1, the known `would-update plugin:tla-spec-dev` refusal (custody only).
