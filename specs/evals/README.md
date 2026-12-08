# specs/evals — eval configs, the env that runs them, and what we ran

The instructions for *how* an eval is written and scored are **not here**. They
are `references/plugin_evals.md` in `spec-double-compiler` (tla-spec-dev), which
is the organizational standard. Read that first. This directory is the
repository-local half: the configs, the scripts that build the environment, and
the evidence.

## Layout

```
specs/evals/
  README.md              this file — how to run, and what belongs where
  harness/
    build-env.sh         builds the wrappers + EVALHOME from a Skill Manager home
    run.sh               the documented run command
    units-template/      the harness's OWN plugins, checked in
      toolchain/         SessionStart hook: reports the tool fallback chains
      fixture/           SessionStart hook: places the workspace a case describes
    evals/<case>/        case.yaml + graders/*.md — the configs
    build/               generated, gitignored: wrappers, EVALHOME, results
  results/               evidence: what was run, when, and what it cost
```

**Nothing machine-specific is checked in.** The unit wrappers are symlinks into
whichever home you point at, so they are built rather than committed:

```bash
cd specs/evals/harness
./build-env.sh "$SKILL_MANAGER_HOME"     # or a path to any home
./run.sh 'epic-*'
```

## Two rules that are not obvious

**Every case loads every unit.** The thing under test is retrieval *among* the
skills, not capability given the right one. Handing a case only the two units
its task needs does the retrieval for the agent and overfits progressive
disclosure; the score then says nothing about a real session. `build-env.sh`
regenerates each case's `plugins:` list from the home, so a newly installed unit
joins the runs instead of being silently missing.

**`--case` is not optional.** Case discovery recurses into the symlinked units,
and `spec-double-compiler` ships its own `examples/agent_integration/eval-plugin`
— whose cases otherwise run as part of this suite. `run.sh` requires the glob.

## What a cost number means, and what it does not

The graders see three things: a path in the workspace, a tool NAME with a count
range, and the final response. **Nothing sees which command ran** — a run whose
only Bash call was `echo hello` scores `Bash` 1x and `Bash(echo:*)` 0x.

So a green cost grader means *few calls*, never *the right call*. The question
"did the agent read the whole script instead of running one command" is answered
by `trace.jsonl` in the kept temp directory, not by a score. Read the trace.

## Calibration warning, from the first suite ever run here

Four runs of one case went 14 → 10 → 9 → 8 Bash calls, and **every reduction was
a defect in this harness, not in a skill**:

| run | Bash | the defect |
|---|---:|---|
| 1 | 14 | no toolchain hook — nine calls hunting for `git` |
| 2 | 10 | the hook reported presence (`command -v`, `-x`), not function |
| 3 | 9 | the hook executed candidates in ITS environment, not the agent's sandbox, where `/usr/bin/git` is an xcrun shim that fails |
| 4 | 8 | the hook stopped deciding and reported every candidate as a fallback chain |
| 5 | — | the workspace had no repo and no home to operate on; fixture hook added |

**A first red is more likely the harness than the skill.** Only the trace tells
them apart, and the run that proves a skill expensive should be the run whose
trace you have read.

## The wide lane: many tiny cases, one build

The cases above are DEEP: one workflow, up to 30 turns, its own ~5 GB branched
home. They find how an agent gets through a flow. They are too expensive to
cover the long tail of small, specific breakages — a status spelling, a flag a
remedy forgets, a skill named by the wrong address — which is where most of the
bugs an agent hits have actually been.

`harness/wide/` covers that tail. Every `w-*` case is one question with a
4–6-turn budget, and all of them share ONE build: one branched home with every
unit wrapped, one fixture workspace with `cases/<case>/` per case.

```bash
cd specs/evals/harness/wide
./setup.sh "$SKILL_MANAGER_HOME"        # $0: builds the shared home + fixtures
./run.sh 'w-harness-smoke'              # prove the lane first (one command)
./run.sh                                # every w-* case, capped at $25, -j 3
EVAL_RUNS=3 ./run.sh 'w-epic-*'         # repeat the ones worth quoting
```

**A wide case is graded on what the agent ISSUED, not on what it said.** The
`wide-verify` Stop hook reads the transcript's tool_use inputs and writes one
verdict file per rule in the case's `expect.json` (`require`, `forbid`,
`max_calls`); graders are `file_exists` on those files. It matches text and
executes nothing — see `wide/units/wide-verify/lib/expect.py`, whose
`--self-test` setup runs under every python a hook might use. Each prompt ends
with `EVAL-CASE: <case>`, because hooks never see the case name and the build is
shared.

**Branch code, on purpose.** A case about a change that is not installed yet
ships `units-override.txt` (`unit=/path/to/checkout`). Setup copies the checkout
into the build and points the unit's wrapper at it. The build is shared, so the
override holds for every wide case in that round; setup prints each one and
writes `overrides.txt` beside the build — record it with the result.

## The mono-repo cases live in the plugin; their fixtures and end states live here

The `monorepo-cache` epic's evals (MRC-20) are fifteen `w-mr-*` cases in the
tla-spec-dev plugin, under `evals/mono-repo/`, because that is where every case
has lived since SI-15 and where `claude plugin eval` can run them. Two things
they depend on can only be made by this repository's CLI, so they are here:

```
specs/evals/harness/mono-repo/
  build-fixtures.sh     builds ten scenarios on real scratch homes and bare remotes
                        from examples/hello-mono-repo, and records what the CLI printed
  check-end-state.py    reads a scenario's remote and homes afterwards: verdicts
  selftest.sh           ends each scenario right and wrong by hand; the checker must tell
```

```bash
cd specs/evals/harness/mono-repo
SKT_SRC=<plugin checkout>/skills/skt/src ./build-fixtures.sh /private/tmp/mr-fx --capture /private/tmp/mr-cap
./selftest.sh /private/tmp/mr-st           # about 10 minutes; exit 0 = every ending told apart
python3 check-end-state.py publish /private/tmp/mr-fx/publish
```

**The fixtures are recordings, and this is what makes them.** A plugin eval
cannot carry a home (the view's ceiling is 20,000 entries) and its Bash cannot
write, so a `w-mr-*` case hands the agent what the CLI printed: a `skt status`
report, a refusal, a run log. `build-fixtures.sh --capture <dir>` writes those,
with every path rewritten to `/work/fx/...`; copy a scenario's files into the
case's `fixture/` in the plugin when the CLI's wording changes. Nothing it
writes is under a real home: each scenario sets `SKILL_MANAGER_HOME`,
`CLAUDE_HOME`, `CODEX_HOME`, `GEMINI_HOME` and `SKILL_MANAGER_SHARED_STORE`
into its own scratch root, and drives the raw build, never a home's pin.

**The end states are what a command stands in for.** Thirteen of the fifteen
cases grade the command an agent issued. Whether that command leaves ONE commit
of three paths, an owned directory in place of a link, or a commit that
survived a cleanup is decided here, on a real remote, by `check-end-state.py`.
It is not wired to an agent run: nothing in `claude plugin eval` lets a run
write a home, and the replay verifier of the older deep lane re-issued only
one case's front-door command. Until one of those changes, the join
between "the agent typed `repo publish`" and "the remote got one commit" is the
self-test plus the `mono-repo` test graph, and a `w-mr-*` score should be
quoted with that bound.

**Leak design is in the builder.** The example's `[agent] status_lines` name
`skt moon run cli:build` and `repo publish`, which are the answers to four
cases. `build-fixtures.sh` removes them from the scenarios behind those cases
and says so in a comment at each one.

## Adding a case

1. `evals/<name>/case.yaml` — `schema_version`, `name`, `plugins:` (regenerated),
   and `execution:` holding `prompt`, `allowed_tools`, `max_turns`.
2. `evals/<name>/graders/*.md` — one file per grader, YAML frontmatter with
   `type` and `weight`, body explaining what it can and cannot see.
3. Record the run under `results/`, with the trace excerpt that justifies the
   number.
