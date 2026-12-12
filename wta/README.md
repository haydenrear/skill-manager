# wta — the worktree engine

`wta` is the one piece of code that adds, removes, moves, prunes, adopts and
releases a git checkout or worktree in a skill-manager home (epic
monorepo-cache, `definitions.worktree_engine`). The engine itself lands in
MRC-30; this directory currently holds its **case catalog**.

## The case catalog

`catalog/cases.yaml` is the one source of every case the engine can meet.
Everything else is generated from it:

| generated file | for |
| --- | --- |
| `src/wta/cases.py` | the engine (Python enum `WtaCase`) |
| `../src/main/java/dev/skillmanager/wta/WtaCase.java` | skill-manager (Java enum `WtaCase`) |
| `../docs/wta-cases.md` | agents: id, meaning, remedy |

Adding a case is one YAML entry and a regeneration:

```
uv run --project wta python wta/tools/gen_catalog.py          # rewrite the three files
uv run --project wta python wta/tools/gen_catalog.py --check  # fail when any is stale
```

`catalog/coverage.md` maps every finding the catalog was seeded from to a case,
or says why it is not a worktree case.

## Tests

```
uv run --project wta pytest wta/tests -q
```
