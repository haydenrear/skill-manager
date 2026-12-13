# MRC-46 evidence: wta clients report every risk and run only the engine they ship

Ticket #547, epic `monorepo-cache`, plan revision 11, wave 19. Base: skill-manager
`0e3d3355` (epic tip), plugin `e574b17a`. Step-2b review §3 R2B-C1..C11.

## Reproductions -> tests (red before, green after)

| Finding | Test | Red on base |
| --- | --- | --- |
| C1 refusal that means "never ran" read "none at risk" | plugin `test_wta_risks.py::test_c1_*` (3) | yes (`red-before-plugin.txt`) |
| C2 allow-list dropped UNPUSHED-BRANCH, STASH, ... | `test_c2_*` (12), `test_filter_*` (3 of 6), `test_more_cases_*` | yes |
| C3 status not offline | `test_c3_*` (2, argv carries `--offline`); `test_real_c2_c3_reviewer_repro1_*` (real engine, nothing fetched) | yes / runs after merging MRC-45 (6c4b187f) |
| C4 pending journal | `test_c4_a_pending_journal_named_by_list_is_shown` (guard: passes on base, the filter keeps it); `test_real_c4_*` | guard / runs after MRC-45; `test_c4_a_pending_journal_in_list_result_is_shown` (list's `result.journal`) added post-merge |
| C5 detached worktree kept only DETACHED-COMMITS; dedup by empty subject | `test_c5_*` (2) | yes |
| C11 skt exit 22, untyped strings | `test_c11_*` (9) | yes; `test_c11_skts_client_cases_are_the_catalogs` runs after MRC-45 |
| C6 PYTHONPATH decoy answers | Java `WtaClientRisksTest` C6 (2, one against the real engine + uv) | yes (`red-before-java.txt`: decoy answered `verb=DECOY`) |
| C7 release honours any SKILL_MANAGER_WTA | C7 (4; 2 are guards) | yes (2) |
| C8 child cwd is the home; hidden command scaffolds a home | C8 (2) | yes |
| C9 trailing data accepted | C9 | yes |
| C10 `--json` loses the id; uv-missing remedy wrong | C10 (2) | yes |
| C11 Java ids = catalog `client:` | C11 | runs after MRC-45; `WtaClientFailure` delegates to `WtaCase.ClientCase` |

Plugin: 33 of the 40 new tests fail on e574b17a; 4 are guards that pass on both; 3 skip
until MRC-45. Java: 9 of 12 fail on 5066c2e0-behaviour seams; 2 guards; 1 skip.

## Gates

- `jbang RunTests.java` (worktree): `runtests.txt`.
- Plugin suite, `SKT_WTA`=`SKT_REAL_WTA`=this worktree's `wta/`: `plugin-pytest.txt` --
  792 passed, 3 skipped after merging MRC-45 (the 3 skips are the baseline's own; none pending). Baseline on e574b17a: 751 passed,
  3 skipped (`baseline-plugin-e574b17a.txt`).
- Release tarball smoke (`.github/scripts/release-tarball-smoke.sh`, macOS):
  `release-smoke.txt` -- PASS, including the new decoy step.
- Local signal (`uv run --project skills/skt pytest skills/skt/tests -q -k status`):
  `local-signal.txt`.

## DEF-MRC43-001 (status timing on the 60-unit fixture)

`time_status.py` over `../MRC-43/build_home.py <scratch> 60 30 50000`, on the engine merged
from 6c4b187f (`status-timing.txt`). Status stays in its 8 s budget (8.01 s, 3/3 runs) and
names the home's close-out as SKM-WTA-TIMEOUT, never "none at risk". The home's
`close-out --check --offline` alone takes 29.4 s (29.5 s online), so it cannot fit the
default budget: DEF-MRC46-003. With `SKT_STATUS_WTA_BUDGET=90` status answers in 30.9 s
with 60 WORK-UNPUSHED-BRANCH, 1 HOME-OPERATOR-FILE and 10 WORK-DETACHED-COMMITS.

## After merging MRC-45 (epic 6c4b187f)

- wta: 156 passed, 16 skipped; `gen_catalog --check`: 58 cases, 6 client cases, current.
- `jbang RunTests.java`: ALL PASSED (WtaClientRisksTest 12/12, C11 unskipped).
- plugin with SKT_WTA = this worktree's wta: 792 passed, 3 skipped (baseline skips).
