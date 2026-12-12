# agentic-cache: baseline reading at the epic base

The reading for GOAL-worktree-home-costs-less clauses (a) and (c), taken by the
`agentic-cache` test graph (MRC-3, #466) before any ticket of epic
`monorepo-cache` (#463) changes behaviour. It records; no threshold is asserted
and none is proposed here.

## What was measured

- **Commit**: `f93faac3e3d6eeee3b161c600483352659d774bb` on
  `feature/mrc-3-agentic-cache-baseline`, working tree clean. It is the epic
  branch at `9fdbec97a861305e44b3a9476e5bfee73965e3a9` plus this ticket's graph;
  `git diff 9fdbec97 f93faac3 -- src/` is empty, so the product measured is the
  epic base's. MRC-1 and MRC-2 merged into the epic branch after the runs
  (`0ffbd7b9`); they change no file under `src/` or `test_graph/`.
- **Date / host**: 2026-12-07, macOS arm64, APFS. Other agents' graphs were
  running throughout (1-minute load average 19 to 59 during the runs).
- **Fixture**: a project home with four units installed by the real CLI:
  `ac-env-one` and `ac-env-two` (a skill-script environment each: a
  `cache/skill-script-*` tree holding 32 MiB of incompressible payload),
  `ac-uv-tool` (`pip:cowsay==6.1`, a uv tool) and `ac-npm-cli`
  (`npm:semver@7.6.3`). The two packages are real installs from PyPI and the npm
  registry, tens of kilobytes each with no dependencies; the bundled uv and node
  are real downloads into `pm/`.
- **Create** is the step list of `skt ticket new`, driven with the checkout's raw
  build (`./skill-manager`), not `skt` and not a home's pinned shim: `home clone`,
  `home policy live`, `home describe --write`, `home drift --record`,
  `sync --skip-mcp`, `home refresh-plugins`, `exec --print-env`.
- **Build** is `build --all --yes` in the new home.
- **Disk** is the free-space delta (`sync`, then `df -kP`) around each step, plus
  the extent probe `home-clone` uses (`test_graph/sources/lib/extentprobe.py`)
  for the per-class attribution. Never `du`.

## Command

Three runs on a volume of the run's own, then one on the host volume:

```
export GRADLE_OPTS="-Dorg.gradle.daemon=false" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"
unset SKILL_MANAGER_HOME
V=$(test_graph/sources/agentic-cache/volume.sh create)
AGENTIC_CACHE_VOLUME="$V" python3 test_graph/run-graphs.py --only agentic-cache   # x3
python3 test_graph/run-graphs.py --only agentic-cache                              # x1, shared volume
test_graph/sources/agentic-cache/volume.sh release
```

All four sweeps read `graphs_selected=1 graphs_executed=1 graphs_passed=1`
(`results/epic-monorepo-cache/tickets/MRC-3/sweeps.txt`). The full reading of
each run is beside it: `tickets/MRC-3/run-{1,2,3}/reading.{json,md}` and
`tickets/MRC-3/shared-volume/reading.{json,md}`.

## The baseline

Dedicated volume, three runs. **This is the number to compare against.**

| Reading | run 1 | run 2 | run 3 |
| --- | --- | --- | --- |
| Create a worktree home, wall time: first home | 20,631 ms | 21,045 ms | 18,815 ms |
| Create a worktree home, wall time: second home | 22,702 ms | 19,761 ms | 28,323 ms |
| Create, free-space delta: first home | 68,040 KiB | 68,004 KiB | 68,016 KiB |
| Create, free-space delta: second home | 68,016 KiB | 68,044 KiB | 67,988 KiB |
| `build --all` after create, wall time: first / second | 2,626 / 5,215 ms | 2,158 / 2,325 ms | 3,184 / 2,363 ms |
| `build --all` after create, free-space delta: first / second | 4 / 8 KiB | 4 / 4 KiB | 0 / 0 KiB |
| Create + build, free-space delta: first home | 68,044 KiB | 68,008 KiB | 68,016 KiB |
| Create + build, free-space delta: second home | 68,024 KiB | 68,048 KiB | 67,988 KiB |
| Bytes of the finished home backed by no other tree (probe): each home | 67,185,753 | 67,185,754 | 67,185,753 |

A worktree home of this fixture costs **about 68,000 KiB (66.4 MiB) of real
disk** and **19 to 28 s** to stand up, and the second one costs the same as the
first: the second home shares with the first exactly what both share with the
project home (`pm/` and part of `venvs/`), and no byte of either skill-script
environment.

### Where the disk goes, per class

Identical in all three runs to within one byte. Bytes; "private" is measurable
bytes backed by neither the project home, the package cache nor the sibling home.

| Class | Directory | Apparent | Shared with the project home | Private |
| --- | --- | --- | --- | --- |
| skill-script | `cache/` | 67,108,956 | 0 | 67,108,864 |
| uv-tools | `venvs/` | 128,430 | 91,054 | 8,652 |
| npm | `npm/` | 95,824 | 0 | 68,237 |
| tools | `tools/` | 0 | 0 | 0 |
| pm | `pm/` | 203,319,867 | 200,063,276 | 0 |
| units | `skills/`, `plugins/`, `docs/`, `harnesses/` | 3,141 | 0 | 0 |
| other | everything else in the home | 29,959 | 0 | 0 |
| total | | 270,686,177 | 200,154,330 | 67,185,753 |

- **skill-script is the whole cost**: 99.9% of the private bytes. Both
  environments are rebuilt in every worktree home, byte for byte the size they
  have in the project home, sharing nothing with it.
- **pm is carried by the clone and costs nothing**: 190.8 MiB of bundled uv and
  node, all of it backed by the project home's blocks.
- **uv-tools** is 71% backed by blocks the project home's own `venvs/` also
  uses (uv materializes both from one package cache by clone). **npm** shares
  nothing: `npm install` copies.
- `units` and `other` are entirely files under 4,096 bytes, which the probe does
  not answer for (they may be stored inline). Their cost is visible only in the
  free-space delta: the roughly 2,000 KiB `home clone` step below.

### Where the disk and the time go, per step

First worktree home; wall ms / free-space delta KiB. The second home's table is
in each `reading.md` and does not differ in shape.

| Step | run 1 | run 2 | run 3 |
| --- | --- | --- | --- |
| `home clone` | 6,157 / 2,036 | 6,430 / 1,984 | 5,543 / 1,968 |
| `home policy live` | 1,618 / 0 | 2,015 / 0 | 1,444 / 44 |
| `home describe --write` | 1,719 / 0 | 1,609 / 0 | 1,668 / -12 |
| `home drift --record` | 1,598 / 0 | 1,645 / 0 | 1,807 / 0 |
| `sync --skip-mcp` | 5,481 / 66,004 | 5,258 / 66,020 | 4,956 / 66,012 |
| `home refresh-plugins` | 2,338 / 0 | 2,345 / 0 | 1,883 / 12 |
| `exec --print-env` | 1,720 / 0 | 1,743 / 0 | 1,514 / -8 |

**At the epic base, creating a worktree home already builds every declared
artifact.** Right after `home clone` the only provisioned class directory in the
copy is `pm`; `sync --skip-mcp` then re-provisions `cache/`, `venvs/` and `npm/`
(97% of the free-space delta), and by the end of create every artifact the
fixture units declare is on disk. `build --all` afterwards has nothing to build:
0 to 8 KiB and 2 to 5 s, which is the CLI starting and deciding so. So at this
base clause (a)'s "clone, then build every artifact" and clause (c)'s "create"
are the same cost, and the graph's build step is where a lazy or cheap profile
will first show a difference.

**Wall time is mostly the CLI starting.** The same CLI running `--version` took
1.2 to 2.4 s in these runs, and create is seven commands, so 9 to 12 s of each
~20 s is jbang and JVM start under this load. `skt ticket new` reaches the CLI
through a home's pinned shim; that path was not timed.

## Noise observed

| Reading | run 1 | run 2 | run 3 | shared volume |
| --- | --- | --- | --- | --- |
| Free space moved in an idle 10 s window, measuring volume | 4 KiB | 4 KiB | 0 KiB | 7,584 KiB |
| Free space moved in the same kind of window, host volume | 61,156 KiB | 11,540 KiB | 112,592 KiB | 6,496 KiB |
| Largest idle movement in any window of the run, measuring volume | 4 KiB | 4 KiB | 0 KiB | 10,348 KiB |
| A known 32,768 KiB write read as | 32,764 KiB | 32,764 KiB | 32,764 KiB | 32,844 KiB |
| Create, free-space delta: first / second home | 68,040 / 68,016 KiB | 68,004 / 68,044 KiB | 68,016 / 67,988 KiB | 88,968 / 74,648 KiB |
| `build --all`, free-space delta: first / second home | 4 / 8 KiB | 4 / 4 KiB | 0 / 0 KiB | -11,256 / 4,540 KiB |
| 1-minute load average at start | 42.93 | 36.44 | 53.65 | 26.51 |

- **On a volume of its own the free-space delta is good to tens of KiB**: the
  six create readings span 67,988 to 68,044 KiB (56 KiB), and the idle windows
  moved 0 to 4 KiB.
- **On the host volume it is not a measurement while anything else runs.** In
  the shared run the same create read 88,968 and 74,648 KiB and a step that
  writes nothing read -11,256 KiB. An earlier shared run, taken while developing
  the graph at the same product commit and under heavier load (not kept as
  evidence: the report schema changed after it), read 256,312 and 660,332 KiB
  for the two creates with 48,424 KiB of idle movement in 11 s.
- The extent probe's figures did not move with either: 67,185,719 private bytes
  per home on the shared volume against 67,185,753 on the dedicated one. The
  34-byte difference is all in `venvs/` (8,618 against 8,652), consistent with
  files there recording the home's own path, which differs in length between
  the two volumes; that cause was not checked file by file.
- **A reading taken on the shared volume is not comparable with this baseline.**
  `reading.json` carries `instrument.volume.kind` (`dedicated` or `shared`) for
  that reason, and a CI runner, which has no `hdiutil`, is always `shared`.

## What this reading is not

- **Not `skt ticket new`.** `git worktree add` and the project's `[worktree]
  provision` hook are not in it, and the CLI is the raw build, not a pinned shim.
  Clause (c)'s "under the cheap profile" has nothing to measure yet: there is no
  profile mechanism at this base.
- **Not a real skill-script environment.** The fixture's is 32 MiB of
  incompressible payload, chosen so the delta has an expected value (two of them
  are 65,536 KiB; `sync --skip-mcp` read 66,004 to 66,020). The 630 MB
  deploy-helm environments in the kickoff observations would scale the
  skill-script row and nothing else.
- **`tools/` is unmeasured**: no fixture unit declares a `tar:` dependency, so
  the class reads zero by construction.
- **The package cache is always warm for a worktree home.** The run points
  `UV_CACHE_DIR`, `npm_config_cache` and `PIP_CACHE_DIR` at a cache of its own,
  which the project home's build fills. A worktree home built against a cold
  cache was not measured.
- **Files under 4,096 bytes** are outside the probe; see `units` and `other`.
- **One platform**: macOS on APFS, where `home clone` shares blocks. On ext4 the
  `pm` row would be private, not shared.

## Field names

`reading.json` (schema `agentic-cache-reading/v1`) is what later tickets assert
on. `agentic.cache.reading.recorded` fails when any of these is missing; the
list in code is `AgenticCacheReadingRecorded.STABLE_FIELDS`. `<k>` is `a` or
`b`; `<class>` is one of `skill-script`, `uv-tools`, `npm`, `tools`, `pm`,
`units`, `other`.

```
schema  graph  run_id  commit  dirty
instrument.platform.filesystem
instrument.volume.kind                      dedicated | shared
instrument.volume.dedicated_requested
instrument.idle_noise.spread_kib            .drift_kib
instrument.host_idle_noise.spread_kib
instrument.calibration.written_kib          .df_delta_kib
instrument.controls.hardlink_seen_shared    .bytecopy_seen_unshared
fixture.units
fixture.skill_script_payload_bytes
fixture.project_home.wall_ms                .df_delta_kib
fixture.project_home.census.classes.<class>.apparent_bytes
worktrees.<k>.create.wall_ms                .df_delta_kib
worktrees.<k>.create.idle_before.spread_kib
worktrees.<k>.create.steps                  [{name, exit, wall_ms, df_delta_kib}]
worktrees.<k>.create.cli_floor_ms           .load_average_1m
worktrees.<k>.create.provisioned_class_dirs_after_clone
worktrees.<k>.create.every_declared_artifact_built
worktrees.<k>.create.census_after_clone.classes.<class>.private_bytes
worktrees.<k>.create.growth_after_clone.<class>.{apparent_bytes, private_bytes}
worktrees.<k>.build.wall_ms                 .df_delta_kib
worktrees.<k>.build.idle_before.spread_kib
worktrees.<k>.build.every_declared_artifact_built
worktrees.<k>.build.growth.<class>.{apparent_bytes, private_bytes}
worktrees.<k>.build.census.classes.<class>.{files, apparent_bytes, measurable_bytes,
        shared_with_project_bytes, shared_with_package_cache_bytes, private_bytes}
worktrees.b.build.census.classes.<class>.shared_with_sibling_bytes
worktrees.<k>.total.wall_ms                 .df_delta_kib
summary.volume_kind
summary.max_idle_spread_kib
summary.worktree_<k>_create_wall_ms         _create_df_delta_kib
summary.worktree_<k>_build_wall_ms          _build_df_delta_kib
summary.worktree_<k>_total_wall_ms          _total_df_delta_kib
summary.worktree_<k>_private_bytes
summary.worktree_<k>_private_bytes_by_class.<class>
description.probe_class                     MRC-5 (#468), clause (b)
description.layers.<layer>.{exercised, expected_mode, mode, decided_by, decides}
description.layers_exercised                .layers_deciding
description.every_exercised_layer_decides
description.cache_set_replaces_the_creation_choice
description.unhonourable_mode_refused
description.profile_full_every_class_private
description.description_change_moved_nothing
description.clone.lazy_artifacts_declared   .clone.classes
summary.description_layers_exercised        .description_layers_deciding
shared_store.store  .entries                MRC-7 (#470), clause (a)
shared_store.homes.<k>.{skill_script_mode, skill_script_decided_by, wall_ms,
        df_delta_kib, steps, skill_script_installs_run, every_declared_artifact_built}
shared_store.first_home_installs_run        .second_home_installs_run
shared_store.profile_full_wrote_nothing_to_the_store
shared_store.cost.second_home_cache_measurable_bytes
shared_store.cost.second_home_cache_private_bytes
shared_store.cost.second_home_cache_shared_with_first_home_bytes
shared_store.cost.second_home_cache_shared_with_store_bytes
shared_store.cost.cost_assertion_applies
summary.shared_store_second_home_installs_run
summary.shared_store_second_home_skill_script_private_bytes
```

`<layer>` is one of `creation`, `home`, `project`, `monorepo`, `unit`,
`default`. The `description.*` fields were added by MRC-5 after the baseline
run above; that run's `reading.json` does not hold them. `decides` is null for a
layer that was not exercised (`monorepo`, until MRC-10).

The `shared_store.*` fields were added by MRC-7 and are likewise absent from the
baseline run. They describe two further worktree homes (`shared-a`, `shared-b`)
whose project layer says `skill-script = "shared"`; `worktrees.a` and
`worktrees.b` stay profile `full` and remain the figures to compare against the
table above. `shared_store.cost.cost_assertion_applies` is false on a volume
where a JDK attribute-preserving copy does not share blocks: there the private
bytes are recorded and not judged.
