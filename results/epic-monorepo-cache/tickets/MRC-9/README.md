# MRC-9 evidence

Ticket MRC-9 (#472) of epic `monorepo-cache` (#463), branch
`feature/mrc-9-shared-store-uv-npm`, read after merging
`origin/epic/monorepo-cache` at `fb3379e4` (merge commit `f3b7940a`, which
brought MRC-10). MRC-5, MRC-6, MRC-7, MRC-8 and MRC-10 are in the tree.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported; SKILL_MANAGER_SHARED_STORE set to a scratch directory) | ALL PASSED: 186 suites, 1929 cases, 0 failed, exit 0. New: `SharedUvNpmStoreTest` 22 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 0 of 30 families, 0 of 89 command paths; exit 0 |
| `live-check.txt` | a scratch jbang runner calling `PipBackend` and `NpmBackend` in three scratch homes against a scratch store, with the machine's uv 0.4.18 and Node 22.9.0, PyPI and the npm registry | four tools built once, materialized in a second home with no install, each ran; lock rows equal to a private install's. Read before the merge, on `c2cdb8ce` |

Paths in `unit-suite.txt` that held the operator's home directory are written
`$HOME`. `live-check.txt` was written with scratch paths shortened. Nothing
else was changed.

## Local signal against the expected effect

- **GOAL-worktree-home-costs-less, `jbang RunTests.java`**: moved as expected,
  as far as a unit suite reads it. `SharedUvNpmStoreTest` pins that a second
  home runs no installer for a uv tool or an npm package the store holds, that
  the lock row is the one a private install writes, and that each fallback
  ends in a private install with a warning. Bytes on disk were not measured:
  the `agentic-cache` graph was not run, so the goal's metric has no reading
  from this ticket.

## Not run here

No test graph, no TLC and no spec-unit command (`validation.when: step`). The
new node `agentic.cache.shared.uv.npm` and the changed
`agentic.cache.reading.recorded` were compiled with `jbang build` after the
merge and have not been executed. `live-check.txt` was not repeated after the
merge. The merge changed no file under `cli/installer/` or `artifacts/` and
not `SharedStore.java`, but it did change `Fetcher`, `SkillStore` and
`HomeCloner`, so the live reading is a reading of the pre-merge tree.
