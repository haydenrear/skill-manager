# MRC-7 evidence

Ticket MRC-7 (#470) of epic `monorepo-cache` (#463), branch
`feature/mrc-7-shared-store-skill-script`.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported) | ALL PASSED on the tree merged with MRC-8: 183 suites, 1874 `[PASS]`, 0 `[FAIL]`, exit 0 (before the merge: 182 suites, 1858). New: `SharedStoreTest` 18, `SkillScriptSharedStoreTest` 12 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 1 of 29 families, 3 of 86 command paths; exit 1 |
| `model-currency-counts-accepted-model.txt` | `python3 scripts/model_currency.py --counts` | clause (c): 7 of 29 families, 30 of 86 paths; exit 0 |
| `cli-walk.txt` | a CLI walk in scratch homes with a scratch store (header of the file) | first shared home built two entries; the second materialized both and ran no install script; both tools ran; prune removed nothing |

## Local signals against the expected effect

- **GOAL-worktree-home-costs-less, `jbang RunTests.java`**: moved as expected
  at unit level. `SkillScriptSharedStoreTest` "shared: the script runs once,
  and the second home materializes without running it" pins clause (a)'s
  behaviour. Bytes on disk were not measured: the graph was not run.
- **GOAL-model-is-current, `python3 scripts/model_currency.py --counts`**:
  moved the wrong way on the desired model. Clause (c) went from 0 to 1 of 29
  families because `cache store`, `cache store list` and `cache store prune`
  have no catalog entry in `specs/desired_program_model/SkillManager.tla`. The
  ticket does not edit the model; filed as MRC-7-DF-01 for the epic agent.

## Not run here

No test graph, no TLC and no spec-unit command (`validation.when: step`). The
node `agentic.cache.shared.store` and the changed
`agentic.cache.reading.recorded` were compiled with `jbang build` and have not
been executed. The CLI walk was repeated on the merged tree, with no edit of
`home.policy.toml`: a plain clone beside a `skill-project.toml` that says
`skill-script = "shared"` resolves `shared` at the project layer.
