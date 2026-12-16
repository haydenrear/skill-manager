# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs; MRC-56 list and delete, the step-2g layouts; MRC-58 commits only here and git's view of changes)

20 seeds x 40 examples = 800 examples, up to 12 steps each, 3227.0 s. **0 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 645 |
| G1 | `items-deleted-checked` | 1529 |
| G1 | `mechanism.act-refused-unreadable` | 12 |
| G1 | `mechanism.announce-refused-unreadable` | 40 |
| G1 | `mechanism.branch-kept` | 12 |
| G1 | `mechanism.kept-moved` | 12 |
| G1 | `mechanism.late-work-deleted-as-announced` | 142 |
| G1 | `mechanism.listed-inside-gitlink` | 17 |
| G1 | `mechanism.listed-inside-home` | 47 |
| G1 | `mechanism.listed-inside-repository` | 17 |
| G1 | `mechanism.listed-inside-store` | 19 |
| G1 | `mechanism.listed-inside-worktree` | 34 |
| G1 | `mechanism.markerless-home-deleted-as-content` | 9 |
| G1 | `mechanism.nested-deleted-as-named-item-inside` | 7 |
| G1 | `mechanism.nested-deleted-as-named-item-layout` | 9 |
| G1 | `mechanism.nested-deleted-as-named-item-moved-reused` | 8 |
| G1 | `mechanism.nested-deleted-as-named-item-outside` | 6 |
| G1 | `mechanism.nested-deleted-as-named-item-store-only` | 9 |
| G1 | `mechanism.only-here-listed-inside` | 31 |
| G1 | `mechanism.only-here-listed-store` | 46 |
| G1 | `mechanism.only-here-listed-target` | 115 |
| G1 | `mechanism.only-here-named-local-branch` | 5 |
| G1 | `mechanism.only-here-named-nested-clone` | 16 |
| G1 | `mechanism.only-here-named-stash` | 4 |
| G1 | `mechanism.only-here-named-submodule` | 20 |
| G1 | `mechanism.only-here-named-wtref` | 13 |
| G1 | `mechanism.plan-changed` | 439 |
| G1 | `mechanism.plan-required` | 150 |
| G1 | `mechanism.rewalk-stopped-act` | 73 |
| G1 | `mechanism.rewalk-stopped-act-on-own-state` | 65 |
| G1 | `not-covered.ignored-deleted-unannounced` | 12 |
| G1 | `not-covered.new-top-level-file-deleted-unannounced` | 4 |
| G1 | `threat.agent-between-announce-and-act` | 255 |
| G1 | `threat.case-only-spelling` | 44 |
| G1 | `threat.late-ignored-not-reported` | 158 |
| G1 | `threat.late-new-top-level-file` | 322 |
| G1 | `threat.late-new-top-level-file-not-reported` | 7 |
| G1 | `threat.late-reedit` | 150 |
| G1 | `threat.late-reedit-not-reported` | 1 |
| G1 | `threat.late-untracked-dir` | 143 |
| G1 | `threat.only-here-local-branch` | 85 |
| G1 | `threat.only-here-nested-clone` | 91 |
| G1 | `threat.only-here-stash` | 88 |
| G1 | `threat.only-here-submodule` | 91 |
| G1 | `threat.only-here-wtref` | 66 |
| G2 | `mechanism.announced-kept-in-use` | 3 |
| G2 | `threat.nested-home-checkout` | 57 |
| G2 | `threat.nested-home-home` | 131 |
| G2 | `threat.nested-home-inside` | 71 |
| G2 | `threat.nested-home-layout` | 66 |
| G2 | `threat.nested-home-locked` | 86 |
| G2 | `threat.nested-home-markerless` | 71 |
| G2 | `threat.nested-home-moved-reused` | 93 |
| G2 | `threat.nested-home-outside` | 58 |
| G2 | `threat.nested-home-own-home` | 57 |
| G2 | `threat.nested-home-store-only` | 65 |
| G2 | `threat.switch-onto-another-homes-branch` | 55 |
| G2 | `threat.unreadable-dir` | 148 |
| G3 | `mechanism.add-refused-store-busy` | 10 |
| G3 | `mechanism.store-deleted` | 95 |
| G3 | `mechanism.store-planned` | 265 |
| G3 | `threat.add-during-act` | 24 |
| G4 | `mechanism.second-run-refused-store-busy` | 158 |
| G4 | `threat.second-run` | 234 |
| G5 | `mechanism.finished-after-kill` | 169 |
| G5 | `mechanism.leftover-removed-by-next-verb` | 2 |
| G5 | `mechanism.remedy-made-readable` | 5 |
| G5 | `threat.kill` | 107 |
| G5 | `threat.kill-close-out-home` | 47 |
| G5 | `threat.kill-close-out-worktree` | 11 |
| G5 | `threat.kill-release` | 17 |
| G5 | `threat.kill-release-checkout` | 24 |
| G5 | `threat.kill-remove` | 8 |
| G5 | `threat.kill-rename` | 54 |
| G5 | `threat.kill-step` | 53 |
| G6 | `adds-ok` | 153 |
| G6 | `threat.create-race` | 153 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 26 |
| `act-step-failed` | 79 |
| `announced` | 1245 |
| `threat.agent-between-act-steps` | 486 |
| `threat.moved-worktree` | 118 |
