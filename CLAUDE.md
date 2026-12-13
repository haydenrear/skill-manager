# Working in this repo

## Running test_graph

The integration tests live under `test_graph/`. **The front door is one
command**, which runs the graphs meant to run here and prints the ones it did
not run, each with its reason:

```
python3 test_graph/run-graphs.py           # the 29 graphs meant to run here
python3 test_graph/run-graphs.py --list    # classification only; runs nothing
```

Thirty-two graphs are registered. Twenty-nine run; three are OPT-IN and excluded
by default — `hyper-experiments` reaches github, npm and the live RunPod API
(#143), and installs from a git/file coordinate since HP-12; `cheap-checks` (#414)
is a local verdict graph, because its timing nodes need macOS `/usr/bin/time -l` and a
checkout project home while CI runs ubuntu. Run it with
`python3 test_graph/run-graphs.py --only cheap-checks`. `session-hooks` (#467) is
the instrument of the monorepo-cache epic's GOAL-one-hook-per-session: it runs the
tla-spec-dev plugin's real hook scripts from the checkout project home, which no
CI runner has, and it asserts the target, so it is red until the plugin's hook
change and MRC-4 are both in that home. Run it with
`python3 test_graph/run-graphs.py --only session-hooks`. `honest-pins` (#411) was
opt-in as that epic's red-by-design baseline until its terminal evaluation (HP-9,
#413) read it green and moved it into the run set. `sponsored` was removed at HP-11
(#426), and `browser-auth`, `password-reset` and `refresh-flow` at HP-12 (#427),
with the registry server they tested. `agentic-cache` (#466) is in the run set: it
is the measuring graph of epic monorepo-cache (#463), it records what a worktree
home costs to create and to build and asserts no threshold, and its reading is
`test_graph/build/validation-reports/<runId>/agentic-cache/reading.{json,md}`.
`mono-repo` (#473) is in the run set too: it installs `examples/hello-mono-repo`
from a local bare repository and reads the one checkout, the member records,
`repo show --json` and both home layouts; MRC-10 wrote it and did not run it.
`run-graphs.py` names each opt-in graph and
prints its opt-in command, so "did not run" can be told apart from "is
not run here". It reads its verdicts from the sweep ledger, and it always exits
0: it reports, it does not gate.

## Before any of this: resolve the project home

**SI-18/#40 stopped vendoring the test-graph skill and its SDK.** `test_graph/sdk`,
`test_graph/build-logic` and `test_graph/standard-nodes` are now tracked
SYMLINKS into `.skill-manager/plugins/tla-spec-dev/skills/test-graph/`, and
`.skill-manager` is gitignored. **A fresh clone cannot run graphs until the home
exists:**

```
mkdir -p .skill-manager/skills
SKILL_MANAGER_HOME="$PWD/.skill-manager" ./skill-manager project resolve \
    --project-dir "$PWD" --skip-gateway --repair-vendored
```

That installs the `tla-spec-dev` plugin, whose contained `test-graph` skill
supplies both the SDK and the runner. The point is that the graphs and the evals
now exercise the SAME copy: the vendored one had drifted 381 lines and three
whole files ahead of the skill it copied, and nothing could see it.

The underlying runner is the installed skill's, for a single graph or an
arbitrary set. `run-graphs.py` resolves it (standalone rung first, then
`plugins/*/skills/test-graph`), so prefer the front door; the direct form is:

```
R=.skill-manager/plugins/tla-spec-dev/skills/test-graph/scripts/run.py
python3 $R <graph>                             # one graph (smoke / plugin-smoke / ...)
python3 $R doc-smoke artifact-dag sync-settles # several graphs
python3 $R --all                               # EVERY registered graph, INCLUDING cheap-checks and session-hooks (hyper-experiments also needs HYPER_EXPERIMENTS=1)
```

A full `--all` run is ~7 minutes. Each registered graph runs as a Gradle
task, always in `build.gradle.kts` declaration order (not command-line
order). `--all` and a multi-graph invocation are a **sweep**: they run
Gradle with `--continue`, so a red graph does not stop the graphs after
it (`--fail-fast` restores stopping at the first red). A sweep ends with

```
== test graph sweep <sweepId> ==
graphs_selected=N  graphs_executed=N  graphs_passed=N  graphs_failed=N  graphs_not_run=N
  PASSED / FAILED / NOT RUN  <graph>  <seconds>  build/validation-reports/<runId>
```

and exits non-zero if any selected graph failed or did not run. Those
counts come from a ledger the runner's Gradle init script writes during
that invocation (`test_graph/build/validation-sweeps/<sweepId>/sweep.json`).
**Never count coverage from `build/validation-reports/`** — it keeps
passing reports from earlier runs, so a graph that never executed still
looks green there (DEF-OUN-023). A single `run.py <graph>` prints no
summary; add `--continue` if you want one.

### When a graph fails — debugging workflow

1. **Tail 30+ lines** of the failing run's stdout. Tailing 5–10 lines
   misses the per-task failure marker (`> Task :<graph> FAILED`) and
   the upstream context. Use:

   ```
   python3 test_graph/run-graphs.py 2>&1 | tail -40
   ```

2. **Run the failing graph in isolation** before re-running `--all`.
   Iterating against the full sweep wastes ~7 minutes per attempt:

   ```
   python3 test_graph/run-graphs.py --only plugin-smoke 2>&1 | tail -40
   ```

   Faster iteration loop and the failing node's logs land in the same
   place either way.

3. **Inspect node-level logs** under
   `test_graph/build/validation-reports/<runId>/`:
   - `envelope/<nodeId>.json` — assertion-by-assertion result + the
     command line and exit code.
   - `node-logs/<nodeId>.<label>.log` — captured stdout/stderr from
     the actual subprocess (where the failure usually surfaces).

   The most recent run is `ls -t .../validation-reports/ | head -1`.

4. **Once the failing graph passes in isolation**, re-run `--all` to
   confirm no other graph regressed.

### Common failure modes

- **Policy gate prompts hang in non-interactive contexts**: tests pass
  `--yes`; the test home's `policy.toml` (written by `EnvPrepared`)
  also turns off every install-confirmation gate.
- **Docker is not needed by any graph.** Since HP-11 (#426) `smoke`,
  `onboard` and `plugin-smoke` boot no docker, Postgres or registry server;
  HP-12 (#427) deleted the server itself, the three browser graphs that
  drove it, and hyper-experiments' registry nodes. `examples/hello-skill`
  declares its MCP server as a session-scoped npm load, so installing it
  pulls no image.
- **Concurrent worktrees kill each other's gateways**: `gateway.up`'s stale
  cleanup terminates every `gateway.server` process whose command line holds
  `sm-testgraph-`, including a gateway another worktree's graph is using.
  Two graphs running at once on one host can turn a later MCP node red with a
  `ConnectException`; set `HONEST_PINS_SERIAL=1` on the epic wrapper, or rerun.
- **`hello.installed` resolves to a contained-skill name**: the
  resolver / fetcher's locate-root logic descended into
  `skills/<contained>/SKILL.md` instead of detecting the plugin
  layout. Check `Resolver.resolveAll` and `Fetcher.locateSkillRoot`
  for plugin-aware probes (`PluginParser.looksLikePlugin`).

### What CI runs, and how to know

Do not read the matrix out of `ci.yml` — it is computed, not typed.
`.github/scripts/select-graph-set.py` is the single source:

| event | graph set |
| --- | --- |
| `push` on `main` | **none** — suspended, see below |
| `pull_request` into `main` or `epic/**` | **touched** — the graphs whose node sources the PR edits (#461) |
| `workflow_dispatch` | `graph_set: core\|full` |

**There is no `schedule`.** The 07:00 UTC nightly full sweep was removed at the
owner's request (#461); `full` now runs only on dispatch. (Release tags were not
used instead: release-please pushes them with `GITHUB_TOKEN`, which triggers no
workflow.)

**Push runs no graphs**, at the owner's instruction ("disable the graphs and
just run them locally for now"). **A PR runs only the graphs it touches**: the
selector's `touched` scope follows each graph's node files through jbang
`//SOURCES`, so editing one graph's node runs that graph, editing a shared file
(`EnvPrepared`, `SmEnv`) runs all of them, and a PR that edits no graph source
runs no graph job and emits no `graphs-executed` artifact. A change to
production code under `src/` selects nothing by itself. `unit-tests`, the
`virtual-mcp-gateway` pytest job, `wta-tests` (the wta engine's pytest suite and
`gen_catalog --check`) and `release-tarball-smoke` (builds the release tarball
with `stage-release-tarball.sh`, installs it read-only into a scratch prefix and
runs the bundled wta directly and through `skill-manager wta`, including with a
decoy `PYTHONPATH` and `SKILL_MANAGER_WTA` set) run on both events regardless.

**So run them locally** — for anything a PR does not touch, that is the only
pre-merge graph signal:

```
python3 test_graph/run-graphs.py --only <graph>
python3 .github/scripts/select-graph-set.py --scope core --print   # what the core set is
```

Or on a runner, on demand:

```
gh workflow run ci.yml -R haydenrear/skill-manager --ref <branch> -f graph_set=core
```

**This costs GOAL-validation-floor metric (a)** — graphs executed per CI
run, target ≥ 8: it is now the touched count per PR (often 0) and 0 per push,
with no nightly figure to read it against.

**A cold Maven Central draw used to turn a random graph red** (#461): the graph
jobs did not cache `~/.m2/repository`, so each resolved jbang `//DEPS` cold, and
a runner Central answered 429 failed at `:validationPlanGraph` with `describe
failed for EnvPrepared.java (exit=1)`. The job now caches `~/.m2/repository` and
runs `.github/scripts/jbang-prefetch.sh`, which waits out throttling and, if it
cannot, fails naming the 429. A bare describe failure is no longer expected;
read the `Inspect JBang cache + Maven Central reachability` step first.

There remains deliberately no `push: epic/**` trigger: every ticket lands as
a PR into the epic branch, and promotion is serialized, so ticket N+1's PR
rebases onto N's merge and tests that integrated tree anyway. **A direct push
to an epic branch runs nothing** until the next PR — accepted, because this
epic promotes through PRs.

Print either set without a runner:

```
python3 .github/scripts/select-graph-set.py --scope core --print
python3 .github/scripts/select-graph-set.py --scope full --print
```

The selector fails if a name in `CORE` or `EXCLUDED` no longer exists in
`test_graph/build.gradle.kts`, so renaming a graph breaks the selector
loudly instead of shrinking the matrix silently. **Three graphs are excluded
from every automatic set** — `hyper-experiments` (#143, three third-party
services), `cheap-checks` (#414, local verdict graph: macOS `time -l` and a
checkout project home) and `session-hooks` (#467, runs the tla-spec-dev
plugin's hook scripts from a checkout project home) — and the reasons are
printed into the job summary of every run.

**How many graphs did a run actually execute?** Read it, do not infer it:

```
gh run download <run-id> -R haydenrear/skill-manager -n graphs-executed
jq .graphs_executed graphs-executed.json
```

`graphs_executed` counts graphs whose task ran, red or green;
`graphs_passed` is the separate question. The whole matrix used to sit
behind `vars.ENABLE_TEST_GRAPH`, which was never set — twelve graphs
declared, zero executed, every run green.
