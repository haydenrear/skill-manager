# GOAL-worktree-home-costs-less: evaluation reading (MRC-15)

Kind `perf`. Decided by the `agentic-cache` test graph, run twice from a fresh
start on the integrated epic tip, each run on a dedicated APFS volume of its
own.

**The numeric targets of clauses (a) and (c) are PROPOSED.** The plan records
them as "PROPOSED by the epic agent 2026-12-07, shown to the owner, not yet
answered". Every verdict on those two clauses below is a verdict against a
proposed target and is labelled so. Clause (b)'s target is agreed.

- Tree: `feature/mrc-15-evaluate-goals` at `c48df673`. Plugin checkout
  `tla-spec-dev` at `d84992f8`.
- Command, twice, a fresh 6 GiB volume each time:

  ```
  unset SKILL_MANAGER_HOME
  V=$(AGENTIC_CACHE_VOLUME_SIZE=6g test_graph/sources/agentic-cache/volume.sh create)
  AGENTIC_CACHE_VOLUME="$V" GRADLE_OPTS="-Dorg.gradle.daemon=false" \
    JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true" \
    python3 test_graph/run-graphs.py --only agentic-cache
  test_graph/sources/agentic-cache/volume.sh release
  ```

| | Run 1 | Run 2 |
| --- | --- | --- |
| Sweep / run | `20261207-233912` / `20261207-233943` | `20261207-234542` / `20261207-234558` |
| Ledger | selected 1, executed 1, passed 1 | selected 1, executed 1, passed 1 |
| Graph time | 347.4 s | 344.3 s |
| Nodes | 15 of 15 | 15 of 15 |
| Load average at start / end (`uptime`, 1 min) | 6.27 / 8.69 | 6.62 / 6.02 |
| Load average the graph recorded at its start | 7.63 | 5.72 |
| Volume | dedicated | dedicated |
| Largest idle free-space movement in any window | 0 KiB | 0 KiB |
| A known 32,768 KiB write read as | 32,776 KiB | 32,776 KiB |
| Host volume in the same idle window, spread | 9,756 KiB | 1,616 KiB |
| CLI floor (`--version`) | 1,160 ms | 1,100 ms |
| `dirty` in the reading | false | true: run 1's evidence was in the tree, uncommitted |

Both runs are reported. Neither was discarded and no third run was taken. The
machine had other sessions on it (14 logged-in users, load 5 to 9 on 10 cores);
nothing of this ticket's ran beside either run.

Both readings are schema `agentic-cache-reading/v1`: `run-1/reading.json`,
`run-1/reading.md`, `run-2/reading.json`, `run-2/reading.md`.

## Verdict per clause

Baseline: `results/epic-monorepo-cache/baseline/agentic-cache-baseline.md`
(three runs at `f93faac3`, dedicated volume).

| Clause | Baseline | Measured, run 1 | Measured, run 2 | Target | Verdict |
| --- | --- | --- | --- | --- | --- |
| (a) skill-script: private bytes of a second home under `shared` | 67,108,864 | 0 | 0 | PROPOSED: at least 90% fewer | met (proposed target): 100% fewer |
| (a) npm: private bytes of a second home under `shared` | 68,237 | 0 | 0 | PROPOSED: at least 90% fewer | met (proposed target): 100% fewer |
| (a) uv-tools: private bytes of a second home under `shared` | 8,652 | 25,563 | 25,563 | PROPOSED: at least 90% fewer | **not met** (proposed target): 195% MORE, not fewer. See *uv-tools* |
| (a) the three classes together | 67,185,753 | 25,563 | 25,563 | PROPOSED: at least 90% fewer | 99.96% fewer in sum; the target is written per class, so this row does not replace the three above |
| (b) every layer of the description decides as declared | not applicable: no description existed | 5 exercised, 5 deciding (creation, home, project, unit, default) | 5 exercised, 5 deciding | every layer decides as declared | **not met as written**: 5 of the 6 layers are measured and decide; the mono-repo layer is **not measured** by the layers node (DEF-MRC16-002). See *Clause (b)* |
| (c) create under profile `cheap`: free space | 67,988 to 68,044 KiB | 148 KiB | 148 KiB | PROPOSED: at least 90% less | met (proposed target): 99.8% less |
| (c) create under profile `cheap`: wall time | 18.8 to 28.3 s | 11.925 s | 11.888 s | PROPOSED: at most half | **not met** (proposed target) against the baseline's lower end or the same run's own default create; inside half of the upper end only. See *Wall time* |
| (c) profile `full` reproduces the baseline: free space | 67,988 to 68,044 KiB per home | 68,012 and 67,988 KiB (create); 68,016 and 67,992 KiB (create + build) | 68,016 and 68,036 KiB; 68,020 and 68,040 KiB | PROPOSED: within 1% | met (proposed target): every reading is inside the baseline's own range to 0.04% |
| (c) profile `full` reproduces the baseline: private bytes | 67,185,753 per home | 67,185,754 per home | 67,185,754 per home | PROPOSED: within 1% | met (proposed target): one byte apart |
| (c) profile `full` reproduces the baseline: wall time | 18.8 to 28.3 s | 16.630 and 16.772 s | 16.561 and 16.948 s | PROPOSED: within 1% | **not met** (proposed target) read literally: 10% to 12% FASTER than the baseline's fastest run. The baseline was taken at load 19 to 59; these at 5 to 9 |

Not measured, as the plan's metric (c) names it: `skt ticket new` itself. The
graph drives the same seven CLI steps with the checkout's raw build
(`home clone`, `home policy live`, `home describe --write`,
`home drift --record`, `sync --skip-mcp`, `home refresh-plugins`,
`exec --print-env`); `git worktree add` and the project's `[worktree]
provision` hook are not timed. The baseline has the same limit, so the two are
comparable with each other and neither is the command a person types.

"Profile `full`" in the rows above is the undescribed default home (worktree
homes A and B): the graph asserts that profile `full` is every class private
and that a `--cache-profile full` clone has the baseline's shape
(`clone_profiles.full.shape_matches_baseline = true`), and it times the
default homes, not a separately created `full` one.

## Private bytes per class, second home

Bytes backed by no other tree, by the graph's extent probe (files of 4,096
bytes and over). Identical in both runs.

| Class | Baseline | Default home (profile `full`) | Second home under `shared` | Change against the baseline |
| --- | --- | --- | --- | --- |
| skill-script | 67,108,864 | 67,108,864 | 0 | -100% |
| uv-tools | 8,652 | 8,653 | 25,563 | +195% |
| npm | 68,237 | 68,237 | 0 | -100% |
| tools | 0 | 0 | not recorded for this home | |
| pm | 0 | 0 | not recorded for this home | |
| total | 67,185,753 | 67,185,754 | 25,563 over the three classes | -99.96% |

Free space, which is what the goal's metric (a) names:

| Home | Run 1 | Run 2 | Baseline |
| --- | --- | --- | --- |
| Default clone, every artifact built: home A | 68,016 KiB, 18.6 s | 68,020 KiB, 18.5 s | 67,988 to 68,048 KiB, 22.0 to 30.7 s (create + build) |
| Default clone, every artifact built: home B | 67,992 KiB, 18.8 s | 68,040 KiB, 18.9 s | same |
| First home, project layer `skill-script = "shared"` (fills the store) | 68,032 KiB, 13.2 s | 68,096 KiB, 12.9 s | |
| Second home under that description | 2,440 KiB, 12.8 s | 2,388 KiB, 12.7 s | 67,988 to 68,044 KiB |
| First home, `skill-script`, `uv-tools`, `npm` all `shared` (store already holds the environments) | 2,588 KiB, 13.0 s | 2,528 KiB, 12.8 s | |
| Second home under that description | 2,236 KiB, 12.6 s | 2,196 KiB, 12.4 s | 67,988 to 68,044 KiB |
| Create under profile `cheap` | 148 KiB, 11.9 s | 148 KiB, 11.9 s | 67,988 to 68,044 KiB, 18.8 to 28.3 s |

A second home under `shared` costs 96.4% to 96.8% less free space than the
baseline. The first home under `shared` costs what a private one costs: it
fills the store. The second home ran 0 install scripts
(`shared_store_second_home_installs_run = 0`) and took the uv tool and the npm
tool without an install; both tools ran from it.

### uv-tools

The uv-tools class reads **higher** in a second home under `shared` (25,563
private bytes) than in a default home (8,653) or at the baseline (8,652), in
both runs and in MRC-16's reading. The measurable bytes are 120,959, of which
95,396 are backed by the store and by the first home. The graph records the
figure and does not judge it, with the stated reason that the tree is mostly
files under the probe's 4,096-byte floor.

This ticket reports it as it read and does not explain it away: against the
proposed per-class target the class misses. What can be said from the reading:
the absolute figure is 25.0 KiB, 0.04% of the 67 MiB the description saves;
the free-space delta of the whole second home is 2,196 to 2,236 KiB under
`shared` against about 68,000 KiB, and that delta does not separate the uv
class from the 2 MiB `home clone` itself. Why a store-built uv tool holds
about 17 KiB more unshared bytes than a private one was not investigated here;
MRC-9-DF-02 (a uv tool built into the store gets uv's long-path entry script) is an
open finding on the same
class and may or may not be the cause. Recorded as DEF-MRC15-001.

### Wall time

| | Run 1 | Run 2 | MRC-16's run |
| --- | --- | --- | --- |
| Create, default home A / B | 16.630 / 16.772 s | 16.561 / 16.948 s | 18.304 / 17.670 s |
| Create under `cheap` | 11.925 s | 11.888 s | 14.167 s |
| `cheap` as a share of the same run's default create | 71% to 72% | 70% to 72% | 77% to 80% |
| Half of the baseline's range (18.8 to 28.3 s) | 9.4 to 14.2 s | | |
| Seven CLI starts at the run's `--version` floor | 8.1 s | 7.7 s | 8.4 s |
| Load average (1 min) at the `cheap` create | 7.5 | 5.47 | 11.25 |

`cheap` saves about 4.7 s of a 16.6 s create: `home clone` 4.9 s to 2.0 s and
`sync --skip-mcp` 4.4 s to 2.6 s. The other five steps are a CLI start each
and do not change. 11.9 s is under half of the baseline's slowest run (14.2 s)
and over half of its fastest (9.4 s), and it is 70% to 72% of what the same
run's own default create took, on the same machine in the same minutes. The
baseline's range is wide because it was taken at a load average of 19 to 59.
The same-run comparison is the controlled one, and by it the target is missed.

One observation for whoever answers the proposed target, offered as a reading
and not as a reason to move it: the seven commands cost 7.7 to 8.1 s in CLI
starts alone in these runs, and half of this tree's default create is 8.3 to
8.5 s. Recorded as DEF-MRC15-002.

### Clause (b)

`agentic.cache.description.layers` sets one layer at a time and asks
`cache describe --json` which layer decided `skill-script`:

| Layer | Exercised | Expected mode | Resolved mode | Decided by | Decides |
| --- | --- | --- | --- | --- | --- |
| creation | yes | link | link | creation | yes |
| home | yes | lazy | lazy | home | yes |
| project | yes | shared | shared | project | yes |
| monorepo | **no** | | | | not measured by this node |
| unit | yes | none | none | unit | yes |
| default | yes | private | private | default | yes |

Also asserted and passed in both runs: `cache set` replaces the creation-time
choice; a mode a class cannot honour is refused; changing the description
moves nothing.

The mono-repo layer is not exercised by that node (its reading says "no
command reads a mono-repo manifest until MRC-10", which is stale: MRC-10 has
merged; DEF-MRC16-002). It is observed deciding elsewhere in the same runs,
for one cache directory rather than for the probe class:
`mono_repo_build.second_shared.cache_decided_by = "monorepo"` with mode
`shared`, and the `mono-repo` graph's `mode_is_link_decided_by_the_home_layer`
shows the home layer overriding it. That is evidence the layer decides; it is
not the layers node's one-layer-at-a-time measurement, so the clause is
reported 5 of 6 measured and the sixth not measured.

## Mono-repo build: the second worktree, store shared against private

One target with a 33,554,432-byte output, moon 2.6.8.

| Build | Runner said | Real builds | Free space, run 1 / run 2 | Wall time, run 1 / run 2 | Store bytes in the checkout |
| --- | --- | --- | --- | --- | --- |
| first home, store shared | miss | 1 | 33,020 / 33,020 KiB | 2.77 / 2.84 s | 0 |
| second worktree, store shared | hit | 0 | 24 / 28 KiB | 2.64 / 2.63 s | 0 |
| second worktree, store private | miss | 1 | 33,020 / 33,024 KiB | 2.84 / 2.91 s | 33,555,904 / 33,555,901 |

Shared minus private, free-space delta of the second worktree's build:
**-32,996 KiB** in both runs (MRC-16: -33,008 KiB). Wall time differs by 0.2
to 0.3 s and does not separate the two at this target size. No target is set
on this figure in the plan.

### Runner provisioning, and whether `npm = "shared"` removes it

In the graph, provisioning the runner into each second home costs the same in
both store modes: 46,108 / 46,116 KiB (store shared) and 46,132 / 46,116 KiB
(store private), 4.1 to 4.3 s. The graph leaves the `npm` class at its default
there, so it does not say whether sharing that class helps.

This ticket measured it beside the graph
(`runner-provisioning-npm-shared/`): the same fixture shape, the checkout's
raw build, scratch homes and a scratch `SKILL_MANAGER_SHARED_STORE` on a 2 GiB
APFS volume of its own (idle movement 0 KiB), one run, load average 4.6 to 5.7.

| Second home's `repo provision` | Free space | Wall time | `cache report --json`, npm class private bytes |
| --- | --- | --- | --- |
| `npm` private (default) | 46,128 KiB | 4.24 s | 47,177,728 |
| `npm = "shared"` in the root home, carried to the clone by `home clone` | 36 KiB | 3.42 s | 0 |

**Yes: with the npm class `shared`, a second home's runner costs 36 KiB
instead of 46,128 KiB.** The log line is `materialized from shared store
entry npm/c828a2ad38c8 (@moonrepo/cli 2.6.8); no install run`. The clone
carried the root home's `[cache] npm = "shared"` (it is applied "by home
clone" in the clone's `cache describe`); the script's `cache set` in the
clone restated it. The first home under `shared` still pays for the install.
This is one run of a side measurement, not a graph node, and nothing asserts
it. DEF-MRC13-001 (every home that builds installs its own copy of the runner)
is open in the census; this reading bears on it.

## Does the product's report agree with the graph's probe?

`skill-manager cache report --json` measures private bytes with
`getattrlist(ATTR_CMNEXT_PRIVATESIZE)`; the graph's probe compares extents.

| Reading | Product report | Graph probe | Free-space delta | Agree |
| --- | --- | --- | --- | --- |
| skill-script, a built home as `full` | 67,117,056 | 67,108,864 | | yes: 8,192 bytes apart (0.012%), inside the node's tolerance of 1,048,668 (the probe does not answer for files under 4,096 bytes) |
| skill-script after `cache apply` to `cheap` | 0 | | | |
| skill-script after `cache apply` to shared | 0 | 0 (second home, shared-store node) | | yes |
| removing the home would free, as `full` | 67,571,712 | | 68,012 to 68,036 KiB to create it (69.6 MB) | consistent: the report is 3% under the free-space delta, which also holds the clone's small files |
| removing the home would free, as `cheap` / shared | 102,400 / 159,744 | | 148 KiB (151,552 bytes) to create under `cheap` | same order |
| npm class holding the runner, private / shared (side measurement) | 47,177,728 / 0 | | 46,128 KiB (47,235,072 bytes) / 36 KiB | yes, to 0.12% |

Identical in both runs. The graph judges only the first row
(`apply_report.agreement_with_probe.within_tolerance = true`). `cache report`
measures private bytes on macOS only (MRC-11-DF-03): on Linux this agreement
is not measured.

`cache apply` on an existing built home, both runs: dry run equals the real
run, applying twice changes nothing, a differing tree is kept, and prune
reclaims after the home is removed (all `true`). MRC-11-DF-05 said the
`agentic.cache.apply.report` node had not been run on a volume of its own; it
ran in both runs here and passed.

## Compared with MRC-16's reading

`results/epic-monorepo-cache/tickets/MRC-16/agentic-cache-reading.json`, one
run at `5e7c89f8`, load average 10.7 to 13.3. Every byte count is identical to
these two runs (private bytes per class, the report's figures, the uv-tools
25,563). Free-space deltas agree to within 100 KiB. Wall times here are 8% to
16% shorter (create 16.6 s against 18.3 s; `cheap` 11.9 s against 14.2 s) at
roughly half the load.

## Files

| Path | What |
| --- | --- |
| `run-1/`, `run-2/` | `reading.json`, `reading.md`, `sweep.txt` (stdout), `sweep.sweep.json` (ledger), `load-average.txt` |
| `runner-provisioning-npm-shared/` | `measure.sh`, `steps.txt` (every step's exit, wall time, free-space delta, load), and the provision, `cache describe` and `cache report` outputs |

Paths are written `<worktree>`, `<vol>` and `<home>`.
