# MRC-50 evidence (#555)

Clients check what wta's answer means, never hang, and carry the announce-then-confirm flow.

- skill-manager: `feature/mrc-50-clients-announce`, based on 7721d887. The tests-first commit is edcb41fb and the implementation is 29b9b4ba.
- plugin (tla-spec-dev-plugin): `feature/mrc-50-clients-announce`, based on 968a1406. The tests-first commit is 610a5058 and the implementation is ef410c61.

## Status: after MRC-49 (ce579a2f, PR #557)

MRC-49 merged, and `origin/epic/monorepo-cache` was merged into the skill-manager branch with a merge commit (824c80f3). There was no conflict, and the C4 lint (`CLIENT_COMMAND`) sits beside MRC-49's retired-case support in gen_catalog.py. The plugin's epic branch was still at 968a1406, so its merge was a no-op.

Post-merge commits:

| repo | commit | what |
| --- | --- | --- |
| skill-manager | ed5a33df | the Java client stops naming retired cases; the TIMEOUT remedy no longer points at the journal |
| skill-manager | 47829d0d | **the 29 `retired: true` entries are deleted in one commit**; regenerated with 36 cases, 0 retired; coverage.md and MRC-49's retired-case tests updated |
| skill-manager | b08a554f | the Java announce reader uses MRC-49's keys; STEP-FAILED and BRANCH-KEPT are mapped |
| skill-manager | c3f8f00a | the property harness refusal table names no deleted case; deferred file |
| plugin | 2e5e679c | skt: status announces and drops `--check --fast --offline`, the advisory and the journal; reader on MRC-49's keys; STEP-FAILED and BRANCH-KEPT; tests un-skipped |

How the clients treat MRC-49's two extra cases:

- **WTA-STEP-FAILED** (error) means a step of a confirmed deletion failed. It is handled like any error case. In Java it gives a FAILED receipt, a halt and exit 21. In skt it gives exit 21, and status lists it under "wta could not answer". An ok answer that carries it is SKM-WTA-DISAGREES.
- **WTA-BRANCH-KEPT** (warning) means a branch moved after the announcement and was kept. It is **reported, not failed**, and the exit stays 0:
  - Java: the receipt is OK, carries the case as a WtaCaseMet fact, and `skill-manager wta` prints it on stderr.
  - skt: it prints `wta <verb> reported WTA-BRANCH-KEPT <ref>` on stderr, and status shows it as a named case.

The status probe on a wta older than announce-then-confirm reports `not_checked` and runs nothing. That engine's close-out without `--check` would act.

### Gates after MRC-49

| file | command | result |
| --- | --- | --- |
| `runtests-after-mrc49.txt` | `jbang RunTests.java` | ALL PASSED: 2241 cases, plus the expected inner HOME-GUARD |
| `java-mrc49-cases-after.txt` | Wta suites | the formerly pending cases run: PLAN-CHANGED, PLAN-REQUIRED, the real engine announcing close-out with exit 0, a bare `--yes` giving PLAN-REQUIRED, STEP-FAILED, BRANCH-KEPT |
| `plugin-pytest-after-mrc49.txt` | `SKT_WTA=<worktree>/wta uv run --project skills/skt pytest skills/skt/tests -q` | 882 passed, 3 skipped (12 were skipped before; no `needs_mrc49` remains) |
| `local-signal-after-mrc49.txt` | the same with `-k wta` | 175 passed, 0 skipped |
| `wta-pytest-after-mrc49.txt` | `uv run --project wta pytest wta/tests -q` (CI's command) | 112 passed, 8 skipped |
| (inline) | `gen_catalog.py --check` | 36 cases (0 retired), 6 client cases; 3 generated files current |
| `repros-after-mrc49.txt` | step-2d repros R2D-C1..C6 | all 6 exit 0. The C2 repro's case (CACHE-NOT-JUDGED) is now deleted, so it reads as SKM-WTA-UNKNOWN-CASE, still "not a clean bill". The C6 real-engine run shows information, not "at risk". |

## Red before (tests only)

| file | what |
| --- | --- |
| `red-before-java.txt` | `jbang RunTests.java` on edcb41fb: 8 of 12 WtaAnnounceTest cases fail. Three [MRC-49] cases pass vacuously, and so does one guard, because the base rejects `announced` outright. The other reds are the expected RealHomeGuardTest/inner and two launcher-shim timing tests that failed under load and passed on the next run. |
| `red-before-plugin.txt` | test_wta_meaning.py on 610a5058: 37 fail. The two R2D-C3 tests are still waiting at 30 s (exit 124). |
| `wta/tests/test_client_remedy_lint.py` | 4 of 5 failed on 7721d887 (R2D-C4 lint). |

## Green before MRC-49 (29b9b4ba / ef410c61; superseded by the table above)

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
- **"an announcement always ends with the confirm command"**: both renderers put it last, and tests pin this. It is now measured against the real engine as well: Java WtaAnnounceTest and skt `test_mrc49_real_engine_announces_and_deletes_nothing` both check that the last line carries `--yes --plan`.
