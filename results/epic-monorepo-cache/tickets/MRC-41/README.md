# MRC-41 evidence: the property harness attributes each loss to its cause

| path | what |
| --- | --- |
| `../../baseline/wta-pbt/mrc-41/README.md` | the re-baseline of today's commands with the fixed harness (seeds 1..20, 40 examples, 10 rules) |
| `../../baseline/wta-pbt/mrc-41/baseline.json`, `examples.jsonl`, `reproductions/` | the same, machine-readable; every example with each operation's losses, holders and repository |
| `../../baseline/wta-pbt/mrc-41/COMPARISON.md` | MRC-28's baseline (kept unchanged at `../../baseline/wta-pbt/`) against this one |
| `../../deferred/MRC-41.yaml` | findings (1 fixed inline, 3 recorded) |

## Commands run

```
uv run --project wta pytest wta/tests -q                                   # repository_unit: 32 passed, 7 skipped
uv run --project wta python wta/tools/gen_catalog.py --check               # 50 cases; 3 generated files current
WTA_PBT=baseline uv run --project wta pytest wta/tests/properties -q -s -m baseline
                                                                            # local_signal: 7 passed in 10418.85 s (2:53:38)
skill-manager home close-out --home <worktree>/.skill-manager --into <project>/.skill-manager
```

## Local signal against expected_effect

expected_effect: "per-case attribution MRC-40 can compare; MAN3-1..6 found by generation".

- Per-case attribution: every loss is now tagged by its holder in the repository it was lost
  from and the operation's mechanism; `examples.jsonl` carries holders and repository for each.
- MAN3 found by generation: 1, 3, 4, 5 (MRC-28: 3, 4, 5, the first two by co-presence).
  MAN3-2 and MAN3-6: not found at this budget. Partial movement.

## Weight tuning before the run (3 seeds x 40 examples each, scratch only, not committed)

| run | change | MAN3 found |
| --- | --- | --- |
| t1 | one weighted rule, product targets weighted by all triggers | 5 |
| t2 | weight = (1 + 4 silent) / (1 + visible) | 5, 6 |
| t3 | weight = 0.2 + 4 silent + [visible] | 5 |
| t4 | each target its own entry; Phase.target on silent triggers | 5 |
| t6 | offer only units a home still has; gain 6 (seeds 4..6) | none |

The committed weighting is t6's. The tuning stopped there: the instruction is to measure, not to
tune until a number moves.
