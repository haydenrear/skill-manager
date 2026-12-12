# MRC-26 (#515): every worktree and checkout edge case has a name

One catalog, `wta/catalog/cases.yaml`, generated into the Python enum
(`wta/src/wta/cases.py`), the Java enum (`src/main/java/dev/skillmanager/wta/WtaCase.java`)
and the agent reference (`docs/wta-cases.md`) by `wta/tools/gen_catalog.py`. No engine code.

## What the catalog holds

50 cases: 32 refusal (exit 20), 6 error (exit 21), 7 warning (exit 0), 5 adopted (exit 0).
By severity: 34 data-loss, 5 untrue-record, 5 refuses-valid-use, 4 confusing, 2 stranded-work.
Each case has an id, class, severity, title, trigger (a git/filesystem state), invariant (one of
seven named in the catalog), effect, remedy, operations and `seeded_by`.

## Seeding (wta/catalog/coverage.md)

| source | findings read | to a case | not a worktree case |
| --- | --- | --- | --- |
| manual-acceptance (MAN-1..14) | 14 | 5 | 9 |
| manual-acceptance-2 (MAN2-1..18) | 18 | 8 | 10 |
| manual-acceptance-3 (MAN3-1..17) | 17 | 11 | 6 |
| attribution.yaml (105 rows) | 105 | 13 | 92 |
| **total** | **154** | **37** | **117** |

Plus the 17 git worktree rough edges of the slice, each seeding at least one case. Four cases
(the adopt family) are seeded by the engine's design (`design:worktree_engine`). All six MAN3
data-loss findings (MAN3-1..6) map to cases.

`wta/tests/test_catalog.py` enforces the map: every finding in the four sources has exactly one
row, every case id named exists, and coverage.md and each case's `seeded_by` agree in both
directions.

## Commands and results

| command | result |
| --- | --- |
| `uv run --project wta python wta/tools/gen_catalog.py --check` (local signal) | exit 0, `50 cases; 3 generated files current` ([local-signal-gen-catalog-check.txt](local-signal-gen-catalog-check.txt)) |
| `uv run --project wta pytest wta/tests -q` | 7 passed |
| `jbang RunTests.java` | ALL PASSED, exit 0 (2154 PASS lines; WtaCaseTest 4/4) — [repository-unit.txt](repository-unit.txt) |

## Goal contribution

GOAL-errors-are-cataloged-effects, expected effect "catalog exists; (b)/(c) instrument possible":
the catalog exists, `--check` reads 0 stale files, and the add-a-case path is one YAML entry
plus a regeneration (`test_adding_a_case_is_one_yaml_entry` shows a new entry reaching all three
generated files). (a), (b) and (d) are not measurable yet: no engine, no WtaClient, no harness.

GOAL-no-silent-loss: enabling only; the catalog is the coverage list MRC-28 counts against.
