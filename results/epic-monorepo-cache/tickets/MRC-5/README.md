# MRC-5 evidence

Ticket MRC-5 (#468) of epic `monorepo-cache` (#463), branch
`feature/mrc-5-cache-description`.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported) | ALL PASSED: 179 suites, 1801 cases, 0 failed, exit 0. New: `CacheDescriptionTest` 15, `CacheResolverTest` 19, `CacheCommandTest` 17 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 0 of 29 families, 0 of 83 command paths; exit 0 |
| `model-currency-counts-accepted-model.txt` | `python3 scripts/model_currency.py --counts` (the accepted model, `specs/program_model`) | clause (c): 7 of 29; it was 6 of 28 before this ticket |

## Local signals against the expected effect

- **GOAL-worktree-home-costs-less, `jbang RunTests.java`**: moved as expected.
  Clause (b) is pinned by `CacheResolverTest` ("each layer decides when it is
  the most specific one set", "each layer decides alone", "a less specific
  layer never decides over a more specific one", and the same from files on
  disk) and by `CacheCommandTest`. Clauses (a) and (c): no movement, none
  expected; nothing acts on the description.
- **GOAL-model-is-current, `python3 scripts/model_currency.py --counts`**: on
  the desired model clause (c) stays 0 with the `cache` family counted (28 to
  29 families, 79 to 83 command paths). On the accepted model the bare command
  reads 7 of 29, one more than before, because `specs/program_model` does not
  hold the family until the epic agent promotes the desired model.

## Not run here

No test graph, no TLC and no spec-unit command (`validation.when: step`). The
node `agentic.cache.description.layers` and the changed
`agentic.cache.reading.recorded` were compiled with `jbang build` and have not
been executed.
