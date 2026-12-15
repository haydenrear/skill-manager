# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs)

20 seeds x 40 examples = 800 examples, up to 12 steps each, 1470.4 s. **0 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 720 |
| G1 | `items-deleted-checked` | 1707 |
| G1 | `mechanism.branch-kept` | 31 |
| G1 | `mechanism.kept-moved` | 29 |
| G1 | `mechanism.plan-changed` | 341 |
| G1 | `mechanism.plan-required` | 165 |
| G1 | `threat.agent-between-announce-and-act` | 231 |
| G2 | `mechanism.act-refused-nested` | 22 |
| G2 | `mechanism.announce-refused-nested` | 75 |
| G2 | `mechanism.announced-kept-in-use` | 4 |
| G2 | `mechanism.kept-in-use-mid-act` | 2 |
| G2 | `mechanism.rewalk-stopped-act` | 18 |
| G2 | `threat.nested-home-checkout` | 63 |
| G2 | `threat.nested-home-home` | 141 |
| G2 | `threat.nested-home-inside` | 93 |
| G2 | `threat.nested-home-layout` | 119 |
| G2 | `threat.nested-home-locked` | 113 |
| G2 | `threat.nested-home-outside` | 105 |
| G2 | `threat.switch-onto-another-homes-branch` | 117 |
| G2 | `threat.unreadable-dir` | 164 |
| G3 | `mechanism.add-refused-store-busy` | 12 |
| G3 | `mechanism.store-deleted` | 90 |
| G3 | `mechanism.store-planned` | 237 |
| G3 | `threat.add-during-act` | 29 |
| G4 | `mechanism.second-run-refused-store-busy` | 156 |
| G4 | `threat.second-run` | 229 |
| G5 | `mechanism.finished-after-kill` | 133 |
| G5 | `mechanism.leftover-removed-by-next-verb` | 1 |
| G5 | `mechanism.remedy-closed-nested-first` | 10 |
| G5 | `mechanism.remedy-made-readable` | 13 |
| G5 | `threat.kill` | 117 |
| G5 | `threat.kill-close-out-home` | 53 |
| G5 | `threat.kill-close-out-worktree` | 18 |
| G5 | `threat.kill-release` | 18 |
| G5 | `threat.kill-release-checkout` | 18 |
| G5 | `threat.kill-remove` | 10 |
| G5 | `threat.kill-rename` | 50 |
| G5 | `threat.kill-step` | 67 |
| G6 | `adds-ok` | 151 |
| G6 | `threat.create-race` | 151 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 33 |
| `act-step-failed` | 18 |
| `announced` | 1285 |
| `threat.agent-between-act-steps` | 536 |
| `threat.moved-worktree` | 204 |
