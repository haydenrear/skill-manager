# announce-then-delete property run (MRC-49; MRC-51 kill points)

20 seeds x 40 examples = 800 examples, up to 12 steps each, 1431.1 s. **2 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 701 |
| G1 | `items-deleted-checked` | 1808 |
| G1 | `mechanism.branch-kept` | 30 |
| G1 | `mechanism.kept-moved` | 29 |
| G1 | `mechanism.plan-changed` | 387 |
| G1 | `mechanism.plan-required` | 157 |
| G1 | `threat.agent-between-announce-and-act` | 249 |
| G2 | `mechanism.announced-kept-in-use` | 7 |
| G2 | `mechanism.kept-in-use-mid-act` | 1 |
| G2 | `threat.switch-onto-another-homes-branch` | 135 |
| G3 | `mechanism.add-refused-store-busy` | 12 |
| G3 | `mechanism.store-deleted` | 105 |
| G3 | `mechanism.store-planned` | 280 |
| G3 | `threat.add-during-act` | 33 |
| G4 | `mechanism.second-run-refused-store-busy` | 181 |
| G4 | `threat.second-run` | 253 |
| G5 | `mechanism.finished-after-kill` | 112 |
| G5 | `mechanism.no-leftover-after-finish` | 107 |
| G5 | `threat.kill` | 108 |
| G5 | `threat.kill-close-out-home` | 40 |
| G5 | `threat.kill-close-out-worktree` | 22 |
| G5 | `threat.kill-release` | 17 |
| G5 | `threat.kill-release-checkout` | 20 |
| G5 | `threat.kill-remove` | 9 |
| G5 | `threat.kill-rename` | 42 |
| G5 | `threat.kill-step` | 66 |
| G6 | `adds-ok` | 153 |
| G6 | `threat.create-race` | 153 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 44 |
| `act-step-failed` | 4 |
| `announced` | 1311 |
| `threat.agent-between-act-steps` | 510 |
| `threat.moved-worktree` | 215 |

## Violations

- seed 3 example 26: G5 re-announce of killed release-checkout h1: refused ['WTA-WT-MOVED']; G5 left aside by a kill and never removed: ['stores/.a.git.wta-deleting-82713-10acdf']
- seed 11 example 30: G5 left aside by a kill and never removed: ['homes/h2/repos/.a.wta-deleting-60699-a6086a']
