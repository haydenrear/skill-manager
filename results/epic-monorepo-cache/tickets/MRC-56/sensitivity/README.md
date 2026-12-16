# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs; MRC-56 list and delete, the step-2g layouts)

5 seeds x 8 examples = 40 examples, up to 12 steps each, 96.1 s. **6 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 24 |
| G1 | `items-deleted-checked` | 66 |
| G1 | `mechanism.branch-kept` | 0 |
| G1 | `mechanism.markerless-home-deleted-as-content` | 1 |
| G1 | `mechanism.plan-changed` | 18 |
| G1 | `mechanism.plan-required` | 7 |
| G1 | `threat.agent-between-announce-and-act` | 12 |
| G1 | `threat.case-only-spelling` | 2 |
| G2 | `mechanism.announced-kept-in-use` | 0 |
| G2 | `threat.nested-home-checkout` | 7 |
| G2 | `threat.nested-home-home` | 9 |
| G2 | `threat.nested-home-inside` | 5 |
| G2 | `threat.nested-home-layout` | 5 |
| G2 | `threat.nested-home-locked` | 12 |
| G2 | `threat.nested-home-markerless` | 6 |
| G2 | `threat.nested-home-moved-reused` | 6 |
| G2 | `threat.nested-home-outside` | 7 |
| G2 | `threat.nested-home-own-home` | 5 |
| G2 | `threat.nested-home-store-only` | 10 |
| G2 | `threat.switch-onto-another-homes-branch` | 7 |
| G2 | `threat.unreadable-dir` | 6 |
| G3 | `mechanism.store-deleted` | 4 |
| G3 | `mechanism.store-planned` | 12 |
| G3 | `threat.add-during-act` | 1 |
| G4 | `mechanism.second-run-refused-store-busy` | 6 |
| G4 | `threat.second-run` | 14 |
| G5 | `mechanism.finished-after-kill` | 1 |
| G5 | `threat.kill` | 1 |
| G5 | `threat.kill-release` | 1 |
| G5 | `threat.kill-step` | 1 |
| G6 | `adds-ok` | 7 |
| G6 | `threat.create-race` | 7 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 1 |
| `act-step-failed` | 40 |
| `announced` | 58 |
| `threat.agent-between-act-steps` | 30 |
| `threat.moved-worktree` | 8 |

## Violations

- seed 1 example 7: G1 deleted nested n4's home /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-473/test_announce_sensitivity_list0/s1-e7/homes/h1/sub/n4 without naming it (listed: []) [close-out-home h1]
- seed 2 example 2: G1 deleted nested n3's worktree /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-473/test_announce_sensitivity_list0/s2-e2/homes/h0/repos/a/sub/n3/repo without naming it (listed: []) [close-out-home h0]; G1 deleted nested n2's store /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-473/test_announce_sensitivity_list0/s2-e2/homes/h2/locked-n2/n2.git without naming it (listed: []) [close-out-home h2]; G5 killed close-out-home h2 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/.h2.wta-deleting-36158-246ae8
- seed 2 example 4: G5 killed remove h2 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/h2/repos/.a.wta-deleting-36158-68a270
- seed 3 example 3: G5 killed release-checkout h0 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/h0/repos/.b.wta-deleting-36158-65b21e
- seed 4 example 3: G5 killed close-out-worktree h0 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/h0/repos/.a.wta-deleting-36158-4e9e64
- seed 5 example 0: G1 deleted nested n1's store /private/var/folders/b7/rsz3g6wn4hg8zl2bwmdx61q00000gn/T/pytest-of-hayde/pytest-473/test_announce_sensitivity_list0/s5-e0/homes/h0/locked-n1/n1.git without naming it (listed: []) [close-out-home h0]; G5 killed close-out-home h0 did not finish in six runs; G5 left aside by a kill, announced by no next verb: homes/.h0.wta-deleting-36158-15d5cd
