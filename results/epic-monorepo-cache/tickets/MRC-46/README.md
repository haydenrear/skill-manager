# MRC-46 evidence: wta clients report every risk and run only the engine they ship

Ticket #547, epic `monorepo-cache`, plan revision 11, wave 19. Base: skill-manager
`0e3d3355` (epic tip), plugin `e574b17a`. Step-2b review §3 R2B-C1..C11.

## Reproductions -> tests (red before, green after)

| Finding | Test | Red on base |
| --- | --- | --- |
| C1 refusal that means "never ran" read "none at risk" | plugin `test_wta_risks.py::test_c1_*` (3) | yes (`red-before-plugin.txt`) |
| C2 allow-list dropped UNPUSHED-BRANCH, STASH, ... | `test_c2_*` (12), `test_filter_*` (3 of 6), `test_more_cases_*` | yes |
| C3 status not offline | `test_c3_*` (2, argv carries `--offline`); `test_real_c2_c3_reviewer_repro1_*` (real engine, nothing fetched) | yes / skipped pending MRC-45 |
| C4 pending journal | `test_c4_a_pending_journal_named_by_list_is_shown` (guard: passes on base, the filter keeps it); `test_real_c4_*` | guard / skipped pending MRC-45 engine |
| C5 detached worktree kept only DETACHED-COMMITS; dedup by empty subject | `test_c5_*` (2) | yes |
| C11 skt exit 22, untyped strings | `test_c11_*` (9) | yes; `test_c11_skts_client_cases_are_the_catalogs` skipped pending MRC-45 |
| C6 PYTHONPATH decoy answers | Java `WtaClientRisksTest` C6 (2, one against the real engine + uv) | yes (`red-before-java.txt`: decoy answered `verb=DECOY`) |
| C7 release honours any SKILL_MANAGER_WTA | C7 (4; 2 are guards) | yes (2) |
| C8 child cwd is the home; hidden command scaffolds a home | C8 (2) | yes |
| C9 trailing data accepted | C9 | yes |
| C10 `--json` loses the id; uv-missing remedy wrong | C10 (2) | yes |
| C11 Java ids = catalog `client:` | C11 | skipped pending MRC-45 |

Plugin: 33 of the 40 new tests fail on e574b17a; 4 are guards that pass on both; 3 skip
until MRC-45. Java: 9 of 12 fail on 5066c2e0-behaviour seams; 2 guards; 1 skip.

## Gates

- `jbang RunTests.java` (worktree): `runtests.txt`.
- Plugin suite, `SKT_WTA`=`SKT_REAL_WTA`=this worktree's `wta/`: `plugin-pytest.txt` --
  787 passed, 7 skipped (4 skips pending MRC-45). Baseline on e574b17a: 751 passed,
  3 skipped (`baseline-plugin-e574b17a.txt`).
- Release tarball smoke (`.github/scripts/release-tarball-smoke.sh`, macOS):
  `release-smoke.txt` -- PASS, including the new decoy step.
- Local signal (`uv run --project skills/skt pytest skills/skt/tests -q -k status`):
  `local-signal.txt`.

## DEF-MRC43-001 (status timing on the 60-unit fixture)

`time_status.py` over `../MRC-43/build_home.py <scratch> 60 30 50000`. Needs MRC-45's
`--offline`; recorded in `status-timing.txt` once the epic tip carrying it is merged.
