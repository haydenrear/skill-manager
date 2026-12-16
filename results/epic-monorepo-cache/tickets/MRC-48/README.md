# MRC-48 evidence: wta clients trust only a complete answer, and never hang

Ticket: skill-manager#551, plan revision 12. Branches `feature/mrc-48-clients-trust-complete-answers`
in skill-manager (base 8d1193a5) and tla-spec-dev-plugin (base 4e703ff7).

## Gates (before the MRC-47 merge)

| gate | result | file |
| --- | --- | --- |
| `jbang RunTests.java` | ALL PASSED: 2221 cases (the 1 "failed" is RealHomeGuardTest's deliberate inner case) | `runtests.txt` |
| plugin: `SKT_WTA=<worktree>/wta uv run --project skills/skt pytest skills/skt/tests -q` | 833 passed, 10 skipped, 0 failed | `plugin-pytest.txt` |
| local signal: `pytest skills/skt/tests -q -k wta` | 126 passed, 7 skipped | `local-signal.txt` |

The Java gate runs under the suite's own home guard (`-Dskill-manager.test.home-guard=on`) with
`SKILL_MANAGER_HOME`, `CLAUDE_HOME`, `CODEX_HOME` and `SKILL_MANAGER_WTA` unset. A redirected HOME
trips that guard (53 HOME-GUARD failures in a first run), so HOME is not redirected for it. The
plugin gate runs with HOME, XDG_*, GIT_CONFIG_GLOBAL and the uv cache in a scratch directory.

Skipped pending MRC-47 (they run as soon as the catalog has WTA-CACHE-NOT-JUDGED):
- plugin `test_c6_the_real_catalog_gives_skt_its_own_remedies`,
  `test_status_runs_close_out_check_fast`, `test_cache_not_judged_is_an_advisory_line_not_a_risk`;
- Java `WtaTrustTest` "C6: the client remedies are the catalog's Java ones".

## Red before

- plugin: `test_wta_trust.py` on 52352173 (the tests, with 4e703ff7's code): 37 failed, 8 passed,
  3 skipped (`red-before-plugin.txt`). The 8 that pass pin what already held (a string schema, a
  case with no id, a refusal passthrough keeping exit 20, a timeout killing a child still in the
  group), so the fix cannot regress them.
- Java: `WtaTrustTest` at 777ce4bd does not compile against 4ae9b7ba's sources: it calls
  `WtaResult.decode(..., verb)` and `WtaClient.withOutputCap`, which do not exist there. The
  behaviour it pins is shown failing by the reviewer's repros run against 4ae9b7ba's `src/main`
  (`repros-java-before-after.txt`): R2C-C7 took 25.2 s on a 3 s timeout and returned ok;
  R2C-C2-java decoded all three documents as ok.

## After: the reviewer's repros

`results/epic-monorepo-cache/review/step-2c/repros/clients/`, copied to a scratch folder with
`S`/`P` repointed:

| repro | after | note |
| --- | --- | --- |
| R2C-C1 | ok: 21, 21, 21, 21 | |
| R2C-C2 | both documents: "wta could not answer", no "none at risk" | |
| R2C-C3 | DISAGREES (`result is missing`) | the repro's document has no `result`, which is now incomplete; the test sends the complete document and WTA-WORK-STASH is shown |
| R2C-C4 | `not checked: usage error: SKT_STATUS_WTA_BUDGET='inf' ...` | by decision: a usage error, not the default; the repro's "stash shown" expectation predates it |
| R2C-C5 | "wta could not answer" | |
| R2C-C6 | the remedy names SKT_WTA, not SKILL_MANAGER_WTA | |
| R2C-C7 (Java) | SKM-WTA-TIMEOUT after 3.1 s (was ok after 25.2 s) | |
| R2C-C2-java | DISAGREES for all three (was ok) | JProbe's `decode` has no verb; the verb check is `WtaTrustTest` C5 |

## Goal contribution

GOAL-no-silent-loss, enabling. Expected effect: no client reads an incomplete or wrong-verb answer
as safe; no client call outlives its budget. Local signal: 126 passed / 7 skipped (`-k wta`) and
RunTests all passed. Measured movement: on 4e703ff7, 10 of the 14 incomplete-document shapes in
`test_c2_c5_*` (and a duplicated key) read as "none at risk", and all 6 shapes in
`test_c1_passthrough_*` left `skt wta` with exit 0 or 1; now every one is an SKM-WTA case
(exit 21). The Java client's run on a 3 s timeout went from 25.2 s (ok) to 3.1 s (TIMEOUT).

## After merging MRC-47 (epic tip deb886ec, merge commit on this branch)

The plugin's `epic/monorepo-cache` had not moved (still 4e703ff7), so no merge was needed there.
The four tests that waited for MRC-47 now run and pass:
- the plugin tests for the real catalog's `skt` remedies, `close-out --check --fast`, and WTA-CACHE-NOT-JUDGED as an advisory line;
- the Java test for the client remedies being Java's.

Python `ClientCase.remedies["skt"]` is read; the Java `ClientCase.remedy()` is still Java's. Neither client needed a
code change for MRC-47's interface. DEF-MRC47-004: both clients' mapping of WTA-OP-STEP-FAILED
(never ok, exit 21) and WTA-OP-INTERRUPTED (reported) is pinned by new tests. The consumer half
is DEF-MRC48-003, for MRC-34.

| gate | result | file |
| --- | --- | --- |
| `jbang RunTests.java` | ALL PASSED: 2223 cases (the 1 "failed" is RealHomeGuardTest's deliberate inner case) | `runtests-after-mrc47.txt` |
| plugin `pytest skills/skt/tests -q` | 838 passed, 7 skipped (all pre-existing, none MRC-48's) | `plugin-pytest-after-mrc47.txt` |
| local signal `-k wta` | 131 passed, 4 skipped | `local-signal-after-mrc47.txt` |
