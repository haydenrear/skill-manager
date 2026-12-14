# MRC-50 evidence (#555)

Clients check what wta's answer means, never hang, and carry the announce-then-confirm flow.

- skill-manager: `feature/mrc-50-clients-announce`, based on 7721d887. The tests-first commit is edcb41fb and the implementation is 29b9b4ba.
- plugin (tla-spec-dev-plugin): `feature/mrc-50-clients-announce`, based on 968a1406. The tests-first commit is 610a5058 and the implementation is ef410c61.

## Status: pre-MRC-49

MRC-49 (the engine) had not merged when these were taken. The tests that need its catalog or engine are skipped in skt (`needs_mrc49`) and print `[PENDING MRC-49]` in Java. There are 5 in skt and 3 in Java; see `pending-mrc49.txt`. After MRC-49 merges, the epic tip is merged in, the retired cases are removed from both clients and from `cases.yaml`, and every gate is re-run. Those results get their own `*-after-mrc49.txt` files.

## Red before (tests only)

| file | what |
| --- | --- |
| `red-before-java.txt` | `jbang RunTests.java` on edcb41fb: 8 of 12 WtaAnnounceTest cases fail. Three [MRC-49] cases pass vacuously, and so does one guard, because the base rejects `announced` outright. The other reds are the expected RealHomeGuardTest/inner and two launcher-shim timing tests that failed under load and passed on the next run. |
| `red-before-plugin.txt` | test_wta_meaning.py on 610a5058: 37 fail. The two R2D-C3 tests are still waiting at 30 s (exit 124). |
| `wta/tests/test_client_remedy_lint.py` | 4 of 5 failed on 7721d887 (R2D-C4 lint). |

## Green after (29b9b4ba / ef410c61)

| file | command | result |
| --- | --- | --- |
| `runtests.txt` | `jbang RunTests.java` | ALL PASSED: 2236 cases, plus the expected inner HOME-GUARD |
| `plugin-pytest.txt` | `SKT_WTA=<worktree>/wta uv run --project skills/skt pytest skills/skt/tests -q` | 881 passed, 12 skipped |
| `local-signal.txt` | `... pytest skills/skt/tests -q -k wta` | 174 passed, 9 skipped |
| `repros-after.txt` | step-2d repros R2D-C1..C6, adapted to a scratch copy | all 6 exit 0 |
| (inline) | `uv run --project wta python wta/tools/gen_catalog.py --check`; `pytest wta/tests/test_catalog.py wta/tests/test_client_remedy_lint.py` | current; 14 passed |
| `close-dry-run.txt` | `skt ticket close mrc-50-clients-announce --dry-run` | refused, exit 4. The one blocker is `plugin:tla-spec-dev (updated)`, a fast-forward of the worktree home's plugin copy, which this ticket did not edit. |

## Local signal against expected_effect

The expected effect has three parts:

- **"every R2D-C repro fixed"**: 6 of 6, moved as expected.
- **"no client exits 0 on a refusal or hangs"**: both clients now check the meaning of every answer. The passthrough has a deadline and a 2 s post-exit grace.
- **"an announcement always ends with the confirm command"**: both renderers put it last, and tests pin this. This is unmeasured against the real engine until MRC-49 lands.
