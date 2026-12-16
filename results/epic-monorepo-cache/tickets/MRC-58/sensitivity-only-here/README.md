# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs; MRC-56 list and delete, the step-2g layouts; MRC-58 commits only here and git's view of changes)

10 seeds x 8 examples = 80 examples, up to 12 steps each, 220.0 s. **1 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 52 |
| G1 | `items-deleted-checked` | 114 |
| G1 | `mechanism.act-refused-unreadable` | 1 |
| G1 | `mechanism.announce-refused-unreadable` | 2 |
| G1 | `mechanism.branch-kept` | 1 |
| G1 | `mechanism.kept-moved` | 1 |
| G1 | `mechanism.late-work-deleted-as-announced` | 14 |
| G1 | `mechanism.listed-inside-gitlink` | 1 |
| G1 | `mechanism.listed-inside-home` | 5 |
| G1 | `mechanism.listed-inside-repository` | 1 |
| G1 | `mechanism.listed-inside-worktree` | 1 |
| G1 | `mechanism.nested-deleted-as-named-item-layout` | 1 |
| G1 | `mechanism.nested-deleted-as-named-item-moved-reused` | 1 |
| G1 | `mechanism.nested-deleted-as-named-item-store-only` | 1 |
| G1 | `mechanism.only-here-listed-inside` | 0 |
| G1 | `mechanism.only-here-listed-store` | 0 |
| G1 | `mechanism.only-here-listed-target` | 0 |
| G1 | `mechanism.only-here-named-local-branch` | 1 |
| G1 | `mechanism.only-here-named-nested-clone` | 1 |
| G1 | `mechanism.plan-changed` | 53 |
| G1 | `mechanism.plan-required` | 17 |
| G1 | `mechanism.rewalk-stopped-act` | 4 |
| G1 | `mechanism.rewalk-stopped-act-on-own-state` | 3 |
| G1 | `not-covered.ignored-deleted-unannounced` | 1 |
| G1 | `threat.agent-between-announce-and-act` | 29 |
| G1 | `threat.case-only-spelling` | 4 |
| G1 | `threat.late-ignored-not-reported` | 10 |
| G1 | `threat.late-new-top-level-file` | 24 |
| G1 | `threat.late-reedit` | 19 |
| G1 | `threat.late-untracked-dir` | 17 |
| G1 | `threat.only-here-local-branch` | 9 |
| G1 | `threat.only-here-nested-clone` | 7 |
| G1 | `threat.only-here-stash` | 10 |
| G1 | `threat.only-here-submodule` | 6 |
| G1 | `threat.only-here-wtref` | 4 |
| G2 | `mechanism.announced-kept-in-use` | 0 |
| G2 | `threat.nested-home-checkout` | 3 |
| G2 | `threat.nested-home-home` | 14 |
| G2 | `threat.nested-home-inside` | 5 |
| G2 | `threat.nested-home-layout` | 8 |
| G2 | `threat.nested-home-locked` | 5 |
| G2 | `threat.nested-home-markerless` | 9 |
| G2 | `threat.nested-home-moved-reused` | 12 |
| G2 | `threat.nested-home-outside` | 5 |
| G2 | `threat.nested-home-own-home` | 10 |
| G2 | `threat.nested-home-store-only` | 5 |
| G2 | `threat.switch-onto-another-homes-branch` | 6 |
| G2 | `threat.unreadable-dir` | 13 |
| G3 | `mechanism.store-deleted` | 6 |
| G3 | `mechanism.store-planned` | 22 |
| G3 | `threat.add-during-act` | 3 |
| G4 | `mechanism.second-run-refused-store-busy` | 6 |
| G4 | `threat.second-run` | 13 |
| G5 | `mechanism.finished-after-kill` | 6 |
| G5 | `threat.kill` | 2 |
| G5 | `threat.kill-close-out-home` | 2 |
| G5 | `threat.kill-rename` | 1 |
| G5 | `threat.kill-step` | 1 |
| G6 | `adds-ok` | 13 |
| G6 | `threat.create-race` | 13 |

## Other counters

| counter | n |
| --- | --- |
| `act-step-failed` | 4 |
| `announced` | 114 |
| `threat.agent-between-act-steps` | 34 |
| `threat.moved-worktree` | 15 |

## Violations

- seed 9 example 1: G1 a commit only here (submodule 4d051ca791e4 in /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-511/test_announce_sensitivity_only0/s9-e1/stores/a.git/worktrees/a1/modules/sub1) was lost; the confirmed announcement never names it [close-out-worktree h1]
