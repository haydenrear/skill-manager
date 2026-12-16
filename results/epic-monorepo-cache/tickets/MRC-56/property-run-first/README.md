# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs; MRC-56 list and delete, the step-2g layouts)

20 seeds x 40 examples = 800 examples, up to 12 steps each, 2067.7 s. **1 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 727 |
| G1 | `items-deleted-checked` | 1795 |
| G1 | `mechanism.act-refused-unreadable` | 11 |
| G1 | `mechanism.announce-refused-unreadable` | 34 |
| G1 | `mechanism.branch-kept` | 26 |
| G1 | `mechanism.kept-moved` | 26 |
| G1 | `mechanism.listed-inside-home` | 45 |
| G1 | `mechanism.listed-inside-store` | 24 |
| G1 | `mechanism.listed-inside-worktree` | 27 |
| G1 | `mechanism.markerless-home-deleted-as-content` | 12 |
| G1 | `mechanism.nested-deleted-as-named-item-inside` | 25 |
| G1 | `mechanism.nested-deleted-as-named-item-layout` | 14 |
| G1 | `mechanism.nested-deleted-as-named-item-moved-reused` | 7 |
| G1 | `mechanism.nested-deleted-as-named-item-outside` | 7 |
| G1 | `mechanism.nested-deleted-as-named-item-store-only` | 10 |
| G1 | `mechanism.plan-changed` | 350 |
| G1 | `mechanism.plan-required` | 167 |
| G1 | `mechanism.rewalk-stopped-act` | 22 |
| G1 | `threat.agent-between-announce-and-act` | 262 |
| G1 | `threat.case-only-spelling` | 64 |
| G2 | `mechanism.announced-kept-in-use` | 1 |
| G2 | `threat.nested-home-checkout` | 75 |
| G2 | `threat.nested-home-home` | 186 |
| G2 | `threat.nested-home-inside` | 99 |
| G2 | `threat.nested-home-layout` | 88 |
| G2 | `threat.nested-home-locked` | 99 |
| G2 | `threat.nested-home-markerless` | 72 |
| G2 | `threat.nested-home-moved-reused` | 95 |
| G2 | `threat.nested-home-outside` | 72 |
| G2 | `threat.nested-home-own-home` | 77 |
| G2 | `threat.nested-home-store-only` | 106 |
| G2 | `threat.switch-onto-another-homes-branch` | 94 |
| G2 | `threat.unreadable-dir` | 155 |
| G3 | `mechanism.add-refused-store-busy` | 10 |
| G3 | `mechanism.store-deleted` | 116 |
| G3 | `mechanism.store-planned` | 264 |
| G3 | `threat.add-during-act` | 32 |
| G4 | `mechanism.second-run-refused-store-busy` | 165 |
| G4 | `threat.second-run` | 249 |
| G5 | `mechanism.finished-after-kill` | 133 |
| G5 | `mechanism.leftover-removed-by-next-verb` | 1 |
| G5 | `mechanism.remedy-made-readable` | 7 |
| G5 | `threat.kill` | 111 |
| G5 | `threat.kill-close-out-home` | 42 |
| G5 | `threat.kill-close-out-worktree` | 20 |
| G5 | `threat.kill-release` | 20 |
| G5 | `threat.kill-release-checkout` | 14 |
| G5 | `threat.kill-remove` | 15 |
| G5 | `threat.kill-rename` | 51 |
| G5 | `threat.kill-step` | 60 |
| G6 | `adds-ok` | 133 |
| G6 | `threat.create-race` | 133 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 35 |
| `act-step-failed` | 27 |
| `announced` | 1290 |
| `threat.agent-between-act-steps` | 541 |
| `threat.moved-worktree` | 175 |

## Violations

- seed 9 example 29: G1 nested n4's only copy was lost outside any act (after act-later)
