# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs)

20 seeds x 40 examples = 800 examples, up to 12 steps each, 1460.1 s. **12 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 717 |
| G1 | `items-deleted-checked` | 1689 |
| G1 | `mechanism.branch-kept` | 31 |
| G1 | `mechanism.kept-moved` | 29 |
| G1 | `mechanism.plan-changed` | 340 |
| G1 | `mechanism.plan-required` | 165 |
| G1 | `threat.agent-between-announce-and-act` | 231 |
| G2 | `mechanism.act-refused-nested` | 23 |
| G2 | `mechanism.announce-refused-nested` | 75 |
| G2 | `mechanism.announced-kept-in-use` | 4 |
| G2 | `mechanism.kept-in-use-mid-act` | 2 |
| G2 | `mechanism.rewalk-stopped-act` | 17 |
| G2 | `threat.nested-home-checkout` | 63 |
| G2 | `threat.nested-home-home` | 140 |
| G2 | `threat.nested-home-inside` | 93 |
| G2 | `threat.nested-home-layout` | 117 |
| G2 | `threat.nested-home-locked` | 112 |
| G2 | `threat.nested-home-outside` | 105 |
| G2 | `threat.switch-onto-another-homes-branch` | 116 |
| G2 | `threat.unreadable-dir` | 164 |
| G3 | `mechanism.add-refused-store-busy` | 12 |
| G3 | `mechanism.store-deleted` | 90 |
| G3 | `mechanism.store-planned` | 237 |
| G3 | `threat.add-during-act` | 29 |
| G4 | `mechanism.second-run-refused-store-busy` | 156 |
| G4 | `threat.second-run` | 228 |
| G5 | `mechanism.finished-after-kill` | 133 |
| G5 | `mechanism.leftover-removed-by-next-verb` | 8 |
| G5 | `mechanism.remedy-closed-nested-first` | 9 |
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
| `act-step-failed` | 17 |
| `announced` | 1285 |
| `threat.agent-between-act-steps` | 532 |
| `threat.moved-worktree` | 204 |

## Violations

- seed 4 example 22: G5 re-announce of killed close-out-home h1 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s4-e22/homes/h1/repos/.b.wta-deleting-70795-ec662b']
- seed 5 example 7: G5 re-announce of killed close-out-home h0 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s5-e7/homes/h0/repos/.b.wta-deleting-73679-893964']
- seed 5 example 36: G5 re-announce of killed close-out-home h2 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s5-e36/homes/h2/repos/.b.wta-deleting-77521-5cd755']
- seed 6 example 32: G5 re-announce of killed close-out-home h1 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s6-e32/homes/h1/sub/n3/repo', '/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s6-e32/homes/h1/sub/n3']
- seed 6 example 33: G5 re-announce of killed close-out-home h0 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s6-e33/homes/h0/repos/.b.wta-deleting-82417-29ec02', '/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s6-e33/homes/h0/sub/n1/repo', '/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s6-e33/homes/h0/sub/n1']
- seed 9 example 4: G5 re-announce of killed close-out-home h1 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s9-e4/homes/h1/repos/.a.wta-deleting-94787-47b7d3']
- seed 9 example 7: G5 re-announce of killed close-out-home h1 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s9-e7/homes/h1/sub/n4/repo', '/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s9-e7/homes/h1/sub/n4']
- seed 11 example 37: G5 re-announce of killed close-out-home h2 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s11-e37/homes/h2/repos/.a.wta-deleting-9804-2e2475']
- seed 12 example 22: G5 re-announce of killed close-out-home h2 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s12-e22/homes/h2/repos/.b.wta-deleting-13324-3e6b39']
- seed 13 example 11: G5 re-announce of killed close-out-home h1 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s13-e11/homes/h1/repos/.b.wta-deleting-17387-022ec4']
- seed 13 example 23: G5 re-announce of killed release-checkout h1 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s13-e23/homes/h1/repos/a/sub/n3/repo', '/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s13-e23/homes/h1/repos/a/sub/n3']
- seed 14 example 26: G5 re-announce of killed close-out-home h2 names a nested subject the agent cannot act on: ['/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s14-e26/homes/h2/locked-n7/n7/repo', '/private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-403/test_announce_properties0/s14-e26/homes/h2/locked-n7/n7']
