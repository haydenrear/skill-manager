# MRC-14 evidence

Ticket MRC-14 (#477) of epic `monorepo-cache` (#463), branch
`feature/mrc-14-mono-repo-skill-skt`. Every file here was read on commit
`a670034d`, which holds `origin/epic/monorepo-cache` at `de49a704` (MRC-11
and MRC-13 in the tree). The plugin half is
haydenrear/tla-spec-dev-plugin#309, head `c39e9530`.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME, CODEX_HOME and SKILL_MANAGER_HOME not exported; SKILL_MANAGER_SHARED_STORE a scratch directory) | ALL PASSED: 190 suites, 2004 cases, exit 0. New: `MonoRepoDerivedDataTest` 11 |
| `skt-pytest.txt` | in the plugin checkout: `uv run --with pytest --with pyyaml python -m pytest skills/skt/tests` | 699 passed, 3 skipped. New: `test_monorepo.py` 24 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 0 of 30 families, 0 of 96 command paths; exit 0 |
| `live-walk-skill-manager.txt` | the one live walk: raw build, `examples/hello-mono-repo` pushed to a local bare repository, scratch homes | see below |
| `live-walk-skt.txt` | the plugin's `skt status`, `skt repo hello-mono-repo` and `skt repo --json` in the child home of that walk | see below |
| `session-start-timing.txt` | `skt status` in that child home, 20 runs each, interleaved: plugin at `2f376172` (before) and at `c39e9530` (after) | median 288.4 ms before, 278.0 ms after |

The operator's home directory is written `$HOME` in `unit-suite.txt`, the
scratch root `<S>` and the worktree `<W>` in the transcripts, and the owner
and group columns of `ls -la` are replaced. Nothing else was changed.

No graph was run. The three nodes compile (`jbang build <node>.java`).

## The live walk

`live-walk-skill-manager.txt`, in order:

1. `install git+file://<S>/hello.git --yes` into a root home. The derived file
   `<S>/root/.skill-manager/cache/mono-repos/hello-mono-repo.json` exists.
2. `repo provision hello-mono-repo` in the root home.
3. `home clone --from <root> --to <S>/project-a/.skill-manager`. The clone
   verifies, and the child holds its own derived file. On the first attempt
   this step FAILED its own verification (`FILE_CONTENT
   cache/mono-repos/hello-mono-repo.json (state)`): the child's file names
   the parent's clone. That is DEF-MRC14-004, fixed in this ticket.
4. `repo provision` in the child, then `repo show --json` there:
   `derived.current: true`, `problems: []`, and the two `[agent]
   status_lines` of the example. On the first attempt the file still said
   the runner was not provisioned; `repo provision` now rewrites it.

`live-walk-skt.txt`: the plugin's `skt status`, started in `<S>/project-a`
with no `SKILL_MANAGER_HOME`, prints

```
mono-repos 1 — how-to: the `mono-repo` skill; one in full: skt repo <name>; build: skt moon run <project>:<task>
  hello-mono-repo@bc08c89 worktree, writable — 2 members; moon 2.6.8 provisioned, 2 targets (1 workflow); cache repos=shared, moon-store=shared
    | build: skt moon run cli:build   check: skt moon run workflows:smoke
    | publish source + units as ONE commit: skill-manager repo publish hello-mono-repo --ticket <id>
```

## Session-start cost

The session-start hook runs `skt status`. Timed directly, because the scratch
home has no `bin/cli/skt` for the hook to find: 288.4 ms median before, 278.0
ms after, minimum 253.1 and 255.2. The unit suite was running on the same
machine, so the spread is wide; the two are not distinguishable. The section
costs one JSON read, one `.git` read and one SHA-256 of the manifest per
mono-repo, and starts no process.

## No hook was added

- The plugin diff touches no file under `hooks/`.
- `skills/skt/tests/test_monorepo.py` asserts `hooks/hooks.json` registers one
  SessionStart command and one PostToolUse command and that `hooks/` holds
  `hooks.json` and two scripts.
- The graph node `mono.repo.skt.status` asserts the same counts against the
  plugin the graph reads.

## Local signals against the expected effect

- **GOAL-one-repo-one-commit, `jbang RunTests.java`**: moved as expected as far
  as a unit suite reads it. `MonoRepoDerivedDataTest` pins the file's content
  against `repo show`, its rewrite by install, sync, pin, publish, the home
  sync merge and child provisioning, its removal, the write-failure path,
  staleness, home verify, and the `[agent]` shape. The goal's metric is the
  mono-repo graph green; the two new nodes exist and none has been executed.
- **GOAL-one-hook-per-session (guard)**: held by the hook-count test above. The
  session-hooks graph was not run.
