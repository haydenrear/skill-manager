# MRC-6 evidence

`validation.when: step`: this ticket ran `repository_unit` only. No graph, TLC
or spec-unit command was run; those are the epic agent's at the step boundary.

| What | Result | File |
| --- | --- | --- |
| `jbang RunTests.java` at `62379df0` | ALL PASSED, exit 0; 177 suites, 1767 `[PASS]`, 0 `[FAIL]`; 305 s | `unit-suite.txt` |
| of which `SubpathInstallTest` (new) | 22 passed, 0 failed | `unit-suite.txt` |

Reference at the epic tip before this ticket (MRC-3's reading, `f93faac3`):
1734 `[PASS]`, 0 `[FAIL]`.

## Goal signal: GOAL-one-repo-one-commit

Local signal `jbang RunTests.java`: green, 1767 passed. Expected effect was
"none: enabling only". Reading: **no measurable movement** of the goal metric,
as expected; the mono-repo graph that measures it does not exist until MRC-10
and is decided by MRC-15.

## Not run

- The new graph node `source.subpath.install_syncs` (`source-tracking`) was
  compiled with `jbang build` and not executed.
- `home close-out` was not run: the dispatch brief reserves it to the epic agent.
