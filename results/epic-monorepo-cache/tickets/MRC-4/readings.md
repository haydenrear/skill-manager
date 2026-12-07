# MRC-4 readings: GOAL-one-hook-per-session

Baseline: `../../baseline/session-hooks-baseline.md` (the one `session-hooks`
graph run this ticket made, sweep `20261207-171634`).

Post-change: NOT a graph run. The ticket's validation allows the baseline run
only, so these were read with the same two commands the nodes use, on the
fixture that run left behind (`post-change-readings.sh <checkout> <fixture>
<out>`): `home refresh-plugins --home <tier home> --json` in the root, project
and worktree home, then `home refresh-plugins --report --json --dir <tier dir>`,
then the plugin's `skt-session-start.sh` (branch `mrc-4-one-hook-per-session`)
twice per tier with the hook input on stdin, `SKILL_MANAGER_HOME` unset and
`PATH` leading with the root home's `bin/cli`. Raw output:
`post-change-report-metrics.jsonl`, `post-change-refresh.jsonl`.

| Metric | Field | Tier | Baseline | Post-change | Target |
| --- | --- | --- | --- | --- | --- |
| (a) | `session_start_skt_hook_registrations.<tier>.claude` | root / project / worktree | 1 / 2 / 2 | 1 / 1 / 1 | 1 |
| (a) | `session_start_skt_hook_registrations.<tier>.codex` | root / project / worktree | 1 / 2 / 2 | 1 / 1 / 1 | 1 |
| (b) | `stale_enablements.<tier>` | root / project / worktree | 2 / 4 / 4 | 0 / 0 / 0 | 0 |
| (b) | `stale_hook_states.<tier>` | root / project / worktree | 1 / 1 / 1 | 0 / 0 / 0 | 0 |
| (c) | `hook_status_names_owning_home.<tier>` | root / project / worktree | 1 / 1 / 1 | 1 / 1 / 1 | 1 |
| (c) | `hook_skt_from_owning_home.<tier>` | root / project / worktree | 1 / 0 / 0 | 1 / 1 / 1 | 1 |
| second load | `duplicate_hook_load_stdout_bytes.<tier>` | root / project / worktree | 1190 / 1571 / 1697 | 0 / 0 / 0 | 0 |

In each tier the one SessionStart registration left is the copy under that
tier's own home. What each refresh did is in `post-change-refresh.jsonl`: the
root pruned `skt@skill-manager` for both agents and its Codex hook state; the
project and the worktree each pruned their own `skt@skill-manager-<hash>` and
wrote `tla-spec-dev@skill-manager` disabled into their own `.claude/settings.json`
and `.codex/config.toml`.

The graph has not been run on the changed tree. The next reader of the goal
(MRC-15) should run `run.py session-hooks` once the plugin PR is in the home
the graph reads the hooks from.

## Unit tests

- `jbang RunTests.java`, agent-home variables not exported: ALL PASSED, 176
  suites, 1745 cases, 0 failed (`unit-suite.txt`). `PluginEnablementsTest` is
  new, 11 cases. The checksums of the operator's Claude settings, Claude
  marketplace list and Codex config were the same before and after the run.
- Plugin, `uv run --with pytest --with pyyaml python -m pytest skills/skt/tests`:
  618 passed, 3 skipped (haydenrear/tla-spec-dev-plugin#305, commit
  `4282c989`). Four of the nine new cases fail on the
  unmodified hooks (owning-home skt for both hooks, second load silent, four
  concurrent loads report once).

## home close-out

`home close-out --home <worktree home> --into <main checkout home>` exits 1:
`plugin:tla-spec-dev would-update`, 1 unit would be lost. Not custody only: the
plugin branch of this ticket (`mrc-4-one-hook-per-session`, pushed, pull request
305) is checked out in the worktree home. The remedy it prints is `home sync`,
which this ticket does not run; the epic agent propagates the plugin.
