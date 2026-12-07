# MRC-8 evidence

`validation.when: step`: this ticket ran `repository_unit` and the plugin's
pytest only. No test graph, TLC or spec-unit command was run; those are the
epic agent's at the step boundary.

| What | Result | File |
| --- | --- | --- |
| `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported) | ALL PASSED, exit 0; 181 suites, 1839 `[PASS]`, 0 `[FAIL]` | `unit-suite.txt` |
| of which `CloneCacheProfileTest` (new) | 16 passed, 0 failed | `unit-suite.txt` |
| `python3 scripts/model_currency.py --counts` (accepted model, `specs/program_model`) | (a) 1 of 10, (b) 4 actions and 5 variables, (c) 7 of 29 families (27 of 83 command paths), (d) 0 of 99 | `model-currency.txt` |
| `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | (a) 16 of 16, (b) 0, (c) 0 of 29 (0 of 83), (d) 154 of 154; exit 0 | `model-currency-desired.txt` |
| plugin, in its checkout: `uv run --with pytest --with pyyaml python -m pytest skills/skt/tests` at `1368cbd7` | 645 passed, 3 skipped, 470 s; 27 new in `test_ticket_cache_profile.py` | this row |

`unit-suite.txt` is the run's output with the operator's home directory
replaced by `/Users/<user>`.

Reference at the epic tip before this ticket (MRC-5's reading): 179 suites,
1801 cases, 0 failed.

## Local signals against the expected effect

- **GOAL-worktree-home-costs-less, `jbang RunTests.java`**: moved as expected at
  unit level. Under profile `cheap` every class the parent holds is a symbolic
  link and nothing is copied or built ("profile cheap: every class that can be
  is a link to the parent's tree"); a clone told nothing has the shape it had
  before ("told nothing, a clone is shaped as it always was"). Clause (c) is a
  time and a free-space number, and those are read by the `agentic-cache` graph
  (`clone_profiles.*` in `reading.json`), which this ticket extended and did not
  run.
- **GOAL-model-is-current, `python3 scripts/model_currency.py --counts`**: no
  count changed on either model against MRC-5's reading (accepted model 7 of 29
  families; desired model 0 of 29). This ticket adds options to `home clone`
  and no command path.

## Manual check

One clone with the checkout's raw build in scratch homes (parent and copy under
the session's scratch directory, agent homes pointed there too):
`home clone --cache-profile cheap --cache npm=none` exited 0, wrote
`[cache.creation] use = "cheap"`, `npm = "none"`, placed `venvs`, `pm` and
`cache/skill-script-alpha-run` as links, and `home verify` of the copy exited 0
listing the declared links. `--cache-profile nope` exited 2 naming the known
profiles; `--cache units=link` exited 1 with the class's reason.

## Not run

- The graph nodes `agentic.cache.clone.profile` (new),
  `agentic.cache.description.layers` and `agentic.cache.reading.recorded`
  (changed) were compiled with `jbang build` and not executed.
- `git-issue-workflow`'s `selftest.sh` (real-CLI bootstrap) was not run.
  `bootstrap-home.sh` is tested in pieces by the plugin's pytest.
- `home close-out` was not run: the dispatch brief reserves it to the epic agent.
