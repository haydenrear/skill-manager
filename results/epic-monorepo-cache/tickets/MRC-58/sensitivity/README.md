# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs; MRC-56 list and delete, the step-2g layouts; MRC-58 commits only here and git's view of changes)

5 seeds x 8 examples = 40 examples, up to 12 steps each, 99.8 s. **4 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 27 |
| G1 | `items-deleted-checked` | 60 |
| G1 | `mechanism.announce-refused-unreadable` | 1 |
| G1 | `mechanism.branch-kept` | 0 |
| G1 | `mechanism.late-work-deleted-as-announced` | 4 |
| G1 | `mechanism.listed-inside-home` | 4 |
| G1 | `mechanism.listed-inside-repository` | 1 |
| G1 | `mechanism.nested-deleted-as-named-item-layout` | 1 |
| G1 | `mechanism.only-here-listed-inside` | 0 |
| G1 | `mechanism.only-here-listed-store` | 0 |
| G1 | `mechanism.only-here-listed-target` | 0 |
| G1 | `mechanism.only-here-named-nested-clone` | 1 |
| G1 | `mechanism.plan-changed` | 21 |
| G1 | `mechanism.plan-required` | 10 |
| G1 | `not-covered.ignored-deleted-unannounced` | 1 |
| G1 | `threat.agent-between-announce-and-act` | 13 |
| G1 | `threat.case-only-spelling` | 2 |
| G1 | `threat.late-ignored-not-reported` | 6 |
| G1 | `threat.late-new-top-level-file` | 10 |
| G1 | `threat.late-reedit` | 7 |
| G1 | `threat.late-untracked-dir` | 7 |
| G1 | `threat.only-here-local-branch` | 3 |
| G1 | `threat.only-here-nested-clone` | 4 |
| G1 | `threat.only-here-stash` | 4 |
| G1 | `threat.only-here-submodule` | 2 |
| G1 | `threat.only-here-wtref` | 2 |
| G2 | `mechanism.announced-kept-in-use` | 0 |
| G2 | `threat.nested-home-home` | 8 |
| G2 | `threat.nested-home-layout` | 5 |
| G2 | `threat.nested-home-locked` | 3 |
| G2 | `threat.nested-home-markerless` | 3 |
| G2 | `threat.nested-home-moved-reused` | 4 |
| G2 | `threat.nested-home-outside` | 5 |
| G2 | `threat.nested-home-own-home` | 3 |
| G2 | `threat.nested-home-store-only` | 1 |
| G2 | `threat.switch-onto-another-homes-branch` | 1 |
| G2 | `threat.unreadable-dir` | 6 |
| G3 | `mechanism.store-deleted` | 5 |
| G3 | `mechanism.store-planned` | 12 |
| G3 | `threat.add-during-act` | 1 |
| G4 | `mechanism.second-run-refused-store-busy` | 7 |
| G4 | `threat.second-run` | 8 |
| G5 | `mechanism.finished-after-kill` | 1 |
| G5 | `threat.kill` | 1 |
| G5 | `threat.kill-close-out-home` | 1 |
| G5 | `threat.kill-rename` | 1 |
| G6 | `adds-ok` | 7 |
| G6 | `threat.create-race` | 7 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 1 |
| `announced` | 54 |
| `threat.agent-between-act-steps` | 7 |
| `threat.moved-worktree` | 8 |

## Violations

- seed 1 example 5: G1 deleted untracked-dir work git reported after the announcement: /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-510/test_announce_sensitivity_only0/s1-e5/homes/h2/repos/b/notes/n5.md [close-out-worktree h2]
- seed 1 example 6: G1 deleted new-top-level-file work git reported after the announcement: /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-510/test_announce_sensitivity_only0/s1-e6/homes/h0/repos/b/edit-4.txt [remove h0]
- seed 3 example 3: G1 deleted reedit work git reported after the announcement: /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-510/test_announce_sensitivity_only0/s3-e3/homes/h0/repos/b/README.md [release-checkout h0]
- seed 5 example 4: G1 deleted new-top-level-file work git reported after the announcement: /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-510/test_announce_sensitivity_only0/s5-e4/homes/h2/repos/b/edit-7.txt [remove h2]
