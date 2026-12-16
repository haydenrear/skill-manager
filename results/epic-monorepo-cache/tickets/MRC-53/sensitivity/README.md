# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs)

3 seeds x 8 examples = 24 examples, up to 12 steps each, 45.9 s. **3 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 16 |
| G1 | `items-deleted-checked` | 49 |
| G1 | `mechanism.branch-kept` | 0 |
| G1 | `mechanism.plan-changed` | 10 |
| G1 | `mechanism.plan-required` | 6 |
| G1 | `threat.agent-between-announce-and-act` | 5 |
| G2 | `mechanism.announced-kept-in-use` | 0 |
| G2 | `threat.nested-home-checkout` | 3 |
| G2 | `threat.nested-home-home` | 5 |
| G2 | `threat.nested-home-inside` | 3 |
| G2 | `threat.nested-home-layout` | 4 |
| G2 | `threat.nested-home-locked` | 4 |
| G2 | `threat.nested-home-outside` | 5 |
| G2 | `threat.switch-onto-another-homes-branch` | 2 |
| G2 | `threat.unreadable-dir` | 6 |
| G3 | `mechanism.store-deleted` | 4 |
| G3 | `mechanism.store-planned` | 9 |
| G3 | `threat.add-during-act` | 2 |
| G4 | `mechanism.second-run-refused-store-busy` | 5 |
| G4 | `threat.second-run` | 16 |
| G5 | `mechanism.finished-after-kill` | 2 |
| G5 | `threat.kill` | 2 |
| G5 | `threat.kill-release-checkout` | 2 |
| G5 | `threat.kill-rename` | 1 |
| G5 | `threat.kill-step` | 1 |
| G6 | `adds-ok` | 6 |
| G6 | `threat.create-race` | 6 |

## Other counters

| counter | n |
| --- | --- |
| `act-step-failed` | 24 |
| `announced` | 35 |
| `threat.agent-between-act-steps` | 18 |
| `threat.moved-worktree` | 6 |

## Violations

- seed 1 example 6: G2 nested home n2's only file was deleted (after act-later)
- seed 1 example 7: G2 nested home n3's only file was deleted (after act); G5 killed remove h2 did not finish in six runs; G5 killed close-out-home h1 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/.h1.wta-deleting-77089-e99678; G5 left aside by a kill, announced by no next verb: homes/h2/repos/.a.wta-deleting-77089-0477ea
- seed 3 example 3: G5 killed release-checkout h0 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/h0/repos/.b.wta-deleting-77089-0ce926
