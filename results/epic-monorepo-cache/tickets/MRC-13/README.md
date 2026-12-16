# MRC-13 evidence

Ticket MRC-13 (#476) of epic `monorepo-cache` (#463), branch
`feature/mrc-13-mono-repo-moon-build`. Every file here was read on merge
commit `1ada5dda`, which merged `origin/epic/monorepo-cache` at `c731534c`
(MRC-9 and MRC-12 in the tree). The plugin half is
haydenrear/tla-spec-dev-plugin#307, head `c19af70e`.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported; SKILL_MANAGER_SHARED_STORE a scratch directory) | ALL PASSED: 188 suites, 1967 cases, exit 0. New: `MonoRepoBuildTest` 19 |
| `skt-pytest.txt` | in the plugin checkout: `uv run --with pytest --with pyyaml python -m pytest skills/skt/tests` | 665 passed, 3 skipped. New: `test_moon.py` 20 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 0 of 30 families, 0 of 93 command paths; exit 0 |
| `acceptance-skill-manager-build.txt` | the sequence the five `mono.repo.build.*` nodes run, by hand, moon 2.6.8 from npm, scratch homes | see below |
| `acceptance-skt-moon.txt` | `skt moon` in the second worktree home of the same run | see below |
| `agentic-cache-rehearsal.txt` | the sequence `agentic.cache.mono.repo.build` runs, by hand, host volume | see below |

The operator's home directory is written `$HOME` in `unit-suite.txt` and the
scratch root `<S>` in the transcripts. Nothing else was changed.

No graph was run. The nodes compile (`jbang build <node>.java`).

## The first acceptance item

A second worktree takes a target's outputs from the first worktree's store
without rebuilding, through this ticket's code path. Passed.

`acceptance-skill-manager-build.txt`, in order:

1. `install git+file://<S>/hello.git --yes` into a root home; `home clone` to
   a second home, whose checkout is a git worktree of the root's.
2. `repo show --json` before provisioning: `provisioned: false`, no problem,
   `moon-store` in the cache description.
3. `repo provision hello-mono-repo`: exit 0, lock row `npm / @moonrepo/cli /
   2.6.8`, store placed under `<S>/shared-store/moon-store/`, both targets
   listed `never-run`, the target in `artifacts list --json`.
4. `build repo-build-target:hello-mono-repo/cli:build --yes` in the root home:
   log line `miss`, hash `24cd6de4…`, `real=1` (the build script appended one
   line to `HELLO_MONO_BUILD_LOG`), one store entry.
5. `repo provision` then the same `build` in the second home: log line `hit`
   under the same hash, `real=1` still, the second checkout's `.moon/cache`
   holds no `blobs` or `manifests`, `git status` clean.
6. `--cache link`: the stored key is a `hit`; after an edit to a declared
   input the new key is a `miss`, `real=2`, store entries still 1.
7. `--cache none`: the stored key is built twice, `real=3` then `4`, entries
   still 1. Back to `--cache shared`: `hit`, `real=4`.

`acceptance-skt-moon.txt`: from `cli/` in the second checkout,
`skt moon run ~:build` printed `1 completed (1 cached)` and logged
`"door":"skt moon"`, `hit`; outside the checkout it refused with exit 2;
`skt moon --repo hello-mono-repo run workflows:smoke` ran both targets.

`agentic-cache-rehearsal.txt`: one target with a 32 MiB output. Second
worktree's build, free-space delta: 3,688 KiB and no real build with the
store shared; 27,040 KiB and one real build with it private. Provisioning the
runner into each second home: 57,592 and 53,040 KiB. Host volume, other work
running: read the sizes, not the digits.

## Local signals against the expected effect

- **GOAL-one-repo-one-commit, `jbang RunTests.java`**: moved as expected as
  far as a unit suite reads it. `MonoRepoBuildTest` pins the `[build]` table,
  the pin and its lock row, the store per mode, target artifacts, delegated
  freshness, the second-worktree hit against a fake runner, and the run-log
  line. The goal's metric is the mono-repo graph green; the build nodes exist
  and none has been executed.
- **GOAL-worktree-home-costs-less (guard)**: no reading from this ticket. The
  agentic-cache graph gained the mono-repo build reading and was not run. The
  by-hand rehearsal above is a size, not a reading.
