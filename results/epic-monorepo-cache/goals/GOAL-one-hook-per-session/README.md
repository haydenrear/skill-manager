# GOAL-one-hook-per-session: evaluation reading (MRC-15)

Kind `quality`. The plan marks this goal's statement "PROPOSED, not yet
agreed"; its targets are written without that mark. Decided by the
`session-hooks` test graph, run once from a fresh start on the integrated epic
tip.

- Tree: `feature/mrc-15-evaluate-goals` at `c48df673`. Plugin checkout
  `tla-spec-dev` at `d84992f8`, the tip of the plugin's `epic/monorepo-cache`.
- Command, from the worktree root with `SKILL_MANAGER_HOME` unset:
  `GRADLE_OPTS="-Dorg.gradle.daemon=false" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true" python3 test_graph/run-graphs.py --only session-hooks`
  (opt-in graph).
- Sweep `20261207-235623`: selected 1, executed 1, passed 1, failed 0, not run
  0; 68.5 s; 4 of 4 nodes, 21 of 21 named assertions. Read from the sweep
  ledger (`sweep.sweep.json`).
- Load average (1, 5, 15 min): 7.98 7.07 7.47 at the start, 8.05 7.32 7.53 at
  the end.
- One run. It was not repeated.

The fixture is a scratch root, project and worktree home under one scratch
user home, with scratch `.claude` and `.codex` directories written in the
shape the agents' CLIs write them. Every "measured" figure is read after
`home refresh-plugins` ran in all three homes; the same node reads the figure
before the refresh as its control.

## Verdict per clause

Baseline: `results/epic-monorepo-cache/baseline/session-hooks-baseline.md`
(MRC-4, the same graph at `fd7d5ef4`, red by design: 0 of 1 passed).

| Clause | Tier | Baseline | Before the refresh, this run | Measured | Target | Verdict |
| --- | --- | --- | --- | --- | --- | --- |
| (a) SessionStart skt hook registrations a session loads, Claude | root | 1 | 1 | 1 | 1 | met |
| | project | 2 | 2 | 1 | 1 | met |
| | worktree | 2 | 2 | 1 | 1 | met |
| (a) the same, Codex | root | 1 | 1 | 1 | 1 | met |
| | project | 2 | 2 | 1 | 1 | met |
| | worktree | 2 | 2 | 1 | 1 | met |
| (b) enablements naming a plugin its marketplace does not list | root | 2 | 2 | 0 | 0 after `home refresh-plugins` | met |
| | project | 4 | 4 | 0 | 0 | met |
| | worktree | 4 | 4 | 0 | 0 | met |
| (b) Codex hook trust state of an unlisted plugin | each | 1 | not recorded | 0 | 0 | met in the fixture; see the recorded gap MRC-4-DF-02 |
| (c) the hook's status names the home that owns the working directory | each | 1 (yes) | | 1 (yes) | yes in each tier | met |
| (c) the skt that ran is the owning home's | root | 1 | | 1 | yes | met |
| | project | 0 | | 1 | yes | met |
| | worktree | 0 | | 1 | yes | met |

Clause (a) counts enabled plugin copies that carry the hook, read from the
merged settings: what the agent is asked to load. It is not a count of hook
firings in a live agent session (MRC-4-DF-03).

### Firings per session start

The third node runs the hook scripts themselves in each tier:

| Reading | root | project | worktree | Baseline (root / project / worktree) |
| --- | --- | --- | --- | --- |
| `session_start_hook_loads_run`: loads that ran for one session start | 1 | 1 | 1 | not recorded |
| `duplicate_hook_load_stdout_bytes`: bytes a second load in the same session printed | 0 | 0 | 0 | 1,190 / 1,571 / 1,697 |
| the hook never exits non-zero | passed | | | |
| another session gets its own report | passed | | | |

So where an agent does load two copies, the second prints nothing.

### The plugin's hook file

`.skill-manager/plugins/tla-spec-dev/hooks/hooks.json` at `d84992f8`, which is
`origin/epic/monorepo-cache` of the plugin with a clean working tree: exactly
one `SessionStart` command (`hooks/skt-session-start.sh`, timeout 30) and
exactly one `PostToolUse` command (`hooks/skt-post-tool.sh`, matcher `*`,
timeout 5). No other event is registered. The graph's
`plugin_hook_registrations_and_scripts_unchanged` (in the `mono-repo` run)
also passed.

## Not measured

| Gap | State | Why |
| --- | --- | --- |
| A Claude session started in a SUBDIRECTORY of a project or worktree checkout | **not measured** by the graph; still as MRC-4-DF-01 records it | Claude Code applies a checkout's `.claude/settings.json` only to a session started in that directory; from a subdirectory it reads user scope alone, so the root home's copy is loaded and the checkout's disabling entry is not seen. Clause (a)'s "1 in each tier" is therefore measured for sessions started at the checkout root only. The hook half is covered: the loaded copy walks up and runs the owning home's skt (clause (c)). |
| Whether Codex fires the hooks of two enabled copies twice | **not measured** (MRC-4-DF-03) | it needs a model session; the graph is not allowed one. After the refresh one copy is enabled per tier, so the question arises only where a refresh has not run. |
| Stale Codex hook trust state in the USER config for a project home's marketplace | **not measured** as fixed; MRC-4-DF-02 says a non-root refresh reports it and leaves it | the fixture reads 0 in every tier after all three homes refresh |
| Hook firings counted in a live Claude or Codex session | **not measured** | the graph reads merged settings and runs the hook scripts; no agent session is started |
| This machine's real root and project homes | **not measured** | see below |

### The real homes on this machine (read-only, not the harness)

`home refresh-plugins --report --dir <dir> --json` changes nothing. Run for
this ticket's worktree it reads: SessionStart skt registrations Claude 1,
Codex 1; PostToolUse 1 and 1; stale enablements 0; stale hook states 0. The
worktree's `.claude/settings.json` enables its own home's copy and disables
the root marketplace's, which is the mechanism the graph asserts.

The same command was run for the operator's home directory and the main
checkout with `--home` pointing at this worktree's home. That was the wrong
home for those two directories, so the report counted this worktree's
marketplace as in force there; those two readings are discarded as an
instrument error of this ticket and are not reported. They were not rerun
against the real root and project homes: neither has run this epic's
`home refresh-plugins` (the code is not merged to `main`), so the target's
precondition does not hold there yet. One fact read directly from the user
settings file: it still carries `skt@skill-manager` (the root marketplace no
longer lists `skt`), as it did at the baseline.

## Files

| File | What |
| --- | --- |
| `sweep.txt` | the run's stdout and stderr |
| `sweep.sweep.json` | the sweep ledger |
| `nodes.md`, `nodes.json` | every node's status, named assertions and metrics |
| `load-average.txt` | `uptime` before and after |
