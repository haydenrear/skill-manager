# announce-then-delete property run (MRC-49)

20 seeds x 40 examples = 800 examples, up to 12 steps each, 411.7 s wall (4 parallel shards of 5 seeds; WTA_PBT_SEEDS=1,..,5 / 6,..,10 / 11,..,15 / 16,..,20). **0 examples with violations.**

Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`

## Coverage per guarantee

| guarantee | counter | n |
| --- | --- | --- |
| G1 | `acts-ok` | 743 |
| G1 | `items-deleted-checked` | 1931 |
| G1 | `mechanism.branch-kept` | 30 |
| G1 | `mechanism.kept-moved` | 24 |
| G1 | `mechanism.plan-changed` | 412 |
| G1 | `mechanism.plan-required` | 173 |
| G1 | `threat.agent-between-announce-and-act` | 268 |
| G2 | `mechanism.announced-kept-in-use` | 6 |
| G2 | `mechanism.kept-in-use-mid-act` | 6 |
| G2 | `threat.switch-onto-another-homes-branch` | 151 |
| G3 | `mechanism.add-refused-store-busy` | 10 |
| G3 | `mechanism.store-deleted` | 99 |
| G3 | `mechanism.store-planned` | 246 |
| G3 | `threat.add-during-act` | 38 |
| G4 | `mechanism.second-run-refused-store-busy` | 175 |
| G4 | `threat.second-run` | 246 |
| G5 | `mechanism.finished-after-kill` | 82 |
| G5 | `threat.kill` | 82 |
| G6 | `adds-ok` | 154 |
| G6 | `threat.create-race` | 154 |

## Other counters

| counter | n |
| --- | --- |
| `act-refused` | 42 |
| `announced` | 1351 |
| `threat.agent-between-act-steps` | 581 |
| `threat.moved-worktree` | 215 |

## The first run (before the harness fixes)

The first 20x40 run (same seeds) reported 3 examples with violations. Each was replayed from its
seed (`replay.py <seed> <example>`, in this directory) and every one was a HARNESS bug; the
engine's answer was right each time:

| seed / example | reported | cause | harness fix |
| --- | --- | --- | --- |
| 13 / 17, 9 / 33 | "G1 an error act deleted ..." | the agent's `commit`, run inside the engine's step hook, hit a worktree whose store the act had just deleted; the harness's own `RuntimeError` escaped into the engine, which answered WTA-STEP-FAILED after deleting announced items | agent actions and second runs in the hook never raise; a STEP-FAILED act is judged step by step (deleted within announced) and finished by re-announcing (G5), not as "deleted nothing" |
| 9 / 16 | "G4 a second run acted on b while close-out-home h2 held it" | the harness recomputed the act's lock set mid-act, after an agent `add` put h2 into store b; the act never locked b | the lock set is read once, before the act |

After the fixes the three examples replay clean and the full run is 0 / 800.
