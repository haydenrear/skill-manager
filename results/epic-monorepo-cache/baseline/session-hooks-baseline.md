# session-hooks baseline (GOAL-one-hook-per-session)

Measured by MRC-4 (#467) on 2026-12-07, before changing any behaviour.

- Tree: `epic/monorepo-cache` at `fd7d5ef4`, plus the new read-only report
  (`home refresh-plugins --report`) and the new `session-hooks` graph. `home
  refresh-plugins` itself and the registration path are unmodified.
- Plugin: `tla-spec-dev` at `e5755a8d` (`origin/main`), hook scripts unmodified.
- Run: `run.py session-hooks --continue` with
  `TESTGRAPH_CONTINUE_AFTER_FAILURE=1`, `GRADLE_OPTS=-Dorg.gradle.daemon=false`,
  `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`, `SKILL_MANAGER_HOME`
  unset. Sweep `20261207-171634`, run `20261207-171649`: 1 graph selected, 1
  executed, 0 passed, 1 failed. Red by design: every node asserts the target.
- Machine-readable copy: `session-hooks-baseline.json` (assertions and metrics
  of the three nodes).

## Readings

The fixture is a scratch root, project and worktree home under one scratch user
home, with scratch `.claude` and `.codex` directories written in the shape the
agents' CLIs write them. Readings are taken after `home refresh-plugins` ran in
all three homes; at the baseline that command changes none of them, so the
"before refresh" control reading is identical.

| Metric | Field | root | project | worktree | Target |
| --- | --- | --- | --- | --- | --- |
| (a) SessionStart skt hook registrations, Claude | `session_start_skt_hook_registrations.<tier>.claude` | 1 | 2 | 2 | 1 |
| (a) SessionStart skt hook registrations, Codex | `session_start_skt_hook_registrations.<tier>.codex` | 1 | 2 | 2 | 1 |
| (b) enablements naming an unlisted plugin | `stale_enablements.<tier>` | 2 | 4 | 4 | 0 |
| (b) Codex hook trust state of an unlisted plugin | `stale_hook_states.<tier>` | 1 | 1 | 1 | 0 |
| (c) the status names the owning home | `hook_status_names_owning_home.<tier>` | 1 | 1 | 1 | 1 |
| (c) the skt that ran is the owning home's | `hook_skt_from_owning_home.<tier>` | 1 | 0 | 0 | 1 |
| second load in one session, bytes printed | `duplicate_hook_load_stdout_bytes.<tier>` | 1190 | 1571 | 1697 | 0 |

Notes on the readings:

- (a) counts enabled plugin copies that carry the hook, read from the merged
  settings. In the project and worktree tiers the two are the root home's copy
  (user scope) and the checkout's own (project scope).
- (b) in the project and worktree tiers is 2 from the user scope
  (`skt@skill-manager`, Claude and Codex) plus 2 from the checkout
  (`skt@skill-manager-<hash>`, Claude and Codex).
- (c) The plan's baseline says "the hook runs the root home's skt from PATH".
  That is what `hook_skt_from_owning_home` reads: 0 in the project and worktree
  tiers. The status text still names the right home, because `skt status` walks
  up from the working directory when `SKILL_MANAGER_HOME` is unset. So the
  defect at the baseline is which copy of skt answers, not which home it names.
- The hook's log line carries `session=unknown` in every run: the scripts read
  `$CLAUDE_SESSION_ID`, which the agent does not set. The session id arrives in
  the hook input on stdin.

## The same report on this machine's real homes

`home refresh-plugins --report --dir <dir> --json`, read-only, on 2026-12-07:

| Directory | (a) Claude | (a) Codex | (b) stale enablements | stale hook states |
| --- | --- | --- | --- | --- |
| the operator's home directory (root tier) | 1 | 1 | 1 (`skt@skill-manager`, Claude) | 1 |
| the main checkout (project tier) | 2 | 2 | 3 (`skt@skill-manager` Claude; `skt@skill-manager-fd6e57d4` Claude and Codex) | 1 |
| this ticket's worktree (worktree tier) | 2 | 2 | 1 (`skt@skill-manager`, Claude) | 1 |

This agrees with the revision 2 readings in `README.md`, which were read from
the settings files by hand.

## What the agents do with two copies

Measured with scratch config directories; nothing under the real `~/.claude` or
`~/.codex` was written.

Claude Code 2.1.337:

- A plugin enabled at user scope from `skill-manager` and at project scope from
  `skill-manager-<hash>` is loaded twice. Its hooks are registered once per
  plugin name: the debug log says `Skipping duplicate hook registration for
  plugin "demo" from demo@skill-manager-<hash> - already registered from another
  source`, and the hook that fires is the user-scope (root home's) copy. So a
  Claude session in a project checkout fires the hook once today, from the wrong
  copy.
- `"demo@skill-manager": false` in the checkout's `.claude/settings.json`
  overrides the user-scope `true`: `claude plugin list --json` reports that
  plugin `enabled: false` in that directory and `true` elsewhere, and only the
  project copy's hook fires.
- Project scope is the `.claude/settings.json` of the directory the session
  starts in. A session started in a subdirectory of the checkout does not get
  it: there the user-scope copy's hook fires.
- `claude plugin uninstall <plugin>@<marketplace>` on a plugin that is enabled
  but not installed answers "not found in installed plugins" and leaves the
  `enabledPlugins` key.

codex-cli 0.169.0:

- In a trusted project, `[plugins."demo@skill-manager"] enabled = false` in the
  project's `.codex/config.toml` overrides the user-scope `enabled = true`:
  `codex plugin list --json` reports `enabled: false` in the project (and in a
  subdirectory of it) and `true` elsewhere.
- `codex plugin remove <plugin>@<marketplace>` works for a plugin the
  marketplace no longer lists.
- Whether Codex itself de-duplicates hooks of two enabled copies was not
  measured: that needs a model session.
