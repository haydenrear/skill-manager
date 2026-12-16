# MRC-15 evidence

Ticket MRC-15 (#478) of epic `monorepo-cache` (#463), branch
`feature/mrc-15-evaluate-goals`: the evaluation ticket. Its results are under
`results/epic-monorepo-cache/goals/` (one directory per goal, and a summary
with the deferred census in `goals/README.md`). This directory holds the
validation matrix's whole-tree checks.

Tree `c48df673`; plugin checkout `tla-spec-dev` at `d84992f8`. Every command
ran from the worktree root with `SKILL_MANAGER_HOME` unset, one at a time.

| Entry | Command | Result | File |
| --- | --- | --- | --- |
| `graphs`: mono-repo | `run-graphs.py --only mono-repo` | sweep `20261207-235327`: passed 1 of 1 | `../../goals/GOAL-one-repo-one-commit/` |
| `graphs`: agentic-cache, twice, a dedicated volume each | `AGENTIC_CACHE_VOLUME=<mnt> run-graphs.py --only agentic-cache` | sweeps `20261207-233912` and `20261207-234542`: passed 1 of 1 each | `../../goals/GOAL-worktree-home-costs-less/run-1/`, `run-2/` |
| `graphs`: session-hooks | `run-graphs.py --only session-hooks` | sweep `20261207-235623`: passed 1 of 1 | `../../goals/GOAL-one-hook-per-session/` |
| whole-tree sweep | `python3 test_graph/run-graphs.py` | sweep `20261207-235737`: selected 29, executed 29, passed 28, failed 1 (`onboard`, DEF-MRC16-001), not run 0 | `default-sweep.txt`, `default-sweep.sweep.json`, `default-sweep.load-average.txt` |
| `repository_unit` | `SKILL_MANAGER_SHARED_STORE=<scratch> jbang RunTests.java`, with none of `SKILL_MANAGER_HOME`, `CLAUDE_HOME`, `CLAUDE_CONFIG_DIR`, `GEMINI_HOME`, `CODEX_HOME` exported | ALL PASSED: 190 suites, 2,005 cases | `repository-unit.txt` (suite headers and counts) |
| `tlc` | `python3 scripts/model_currency.py --model-dir specs/desired_program_model --check --jobs 4 --timeout 1800` | exit 1: 153 of 154 configurations as declared, 1 timeout; tests 1 failed, 10 passed | `../../goals/GOAL-model-is-current/` |
| `spec_unit` | `uv run --with pytest pytest specs/program_model/tests -q` | 1 failed, 10 passed (DEF-MRC15-004) | `../../goals/GOAL-model-is-current/accepted-tests.txt` |

Graph environment: `GRADLE_OPTS=-Dorg.gradle.daemon=false`,
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`. Verdicts are read
from each invocation's sweep ledger, never from an exit code or an earlier
report.

The one red graph: `onboard.completed` asserts `onboard_exit_zero`; the
deploy-helm `computeq` install inside it fails with `ImportError: cannot
import name 'LoggingHandler' from 'opentelemetry.sdk._logs'`. Nothing in this
repository changed to cause it (DEF-MRC16-001).

Deferred: `results/epic-monorepo-cache/deferred/MRC-15.yaml`, four findings.
