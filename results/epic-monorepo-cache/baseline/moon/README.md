# tla-spec-dev build/test cost without moon: baseline (MRC-29, #518)

The baseline for **GOAL-moon-cache-savings**: wall time and free-space delta of
building and testing tla-spec-dev in a fresh worktree home, cold, then warm in
a second fresh home. No moon: at this tip tla-spec-dev is built and tested
with `uv run ... pytest` and the test-graph runner's Gradle, and nothing at the
home level is shared between homes. MRC-40 (#529) reruns the same script on the
integrated tip.

## The instrument

`measure_tla_spec_dev.py` (this directory). From a skill-manager checkout root:

```
python3 results/epic-monorepo-cache/baseline/moon/measure_tla_spec_dev.py --out <dir>
```

Defaults: source home `<checkout>/.skill-manager`, scratch
`<checkout>/build/tla-spec-dev-cost`, a fixed-size 12 GiB APFS image
(`hdiutil`) attached there for the run and detached after (`--volume host`
measures on the host volume instead; `--keep` leaves everything).

Per home, `cold` then `warm`:

1. `./skill-manager home clone --from <source home> --to <volume>/run/home-<label>/.skill-manager`
   with the checkout's raw build. Recorded beside the reading, not in it.
2. In the cloned home's `plugins/tla-spec-dev`, five steps, each timed and
   bracketed by `sync; df -kP` on the volume:

| Step | cwd | Command |
| --- | --- | --- |
| `skt-pytest` | `skills/skt` | `uv run --group dev pytest -q -p no:cacheprovider` |
| `plugin-pytest` | plugin root | `uv run --with pytest --with pyyaml -m pytest tests -q -p no:cacheprovider` |
| `git-epic-workflow-pytest` | plugin root | same, `skills/git-epic-workflow/scripts/tests` |
| `test-graph-scripts-pytest` | plugin root | same, `skills/test-graph/scripts/tests` |
| `graph-describe` | plugin root | `python3 skills/test-graph/scripts/discover.py --test-graph-root test_graph sktHooks` |

The reading is the sum over the five steps. Disk is the free-space delta only,
never `du`.

**Cold vs warm.** Every tool cache (`UV_CACHE_DIR`, `UV_PYTHON_INSTALL_DIR`,
`PIP_CACHE_DIR`, `npm_config_cache`, `GRADLE_USER_HOME`, `JBANG_DIR`,
`JBANG_REPO`, `XDG_CACHE_HOME`, `SKILL_MANAGER_SHARED_STORE`) points at the
run's own directory on the volume, shared by both homes. `cold` meets them
empty; `warm` meets them filled by `cold`, the way a user's `~/.cache/uv` and
`~/.gradle` would be. Nothing else is shared: each home has its own plugin
checkout, `.venv`, Gradle project build dirs and compiled outputs. The
operator's real caches and agent homes are never written (`CLAUDE_HOME`,
`CODEX_HOME`, `GEMINI_HOME` and `SKILL_MANAGER_HOME` point into the scratch
workspace).

## What was measured

- **Checkout**: `0d527c97` (run 1) and `a2a2128b` (run 2) on
  `feature/mrc-29-baselines`; neither differs from the epic tip `99d03634`
  under `src/`. `dirty: true` in both: the script itself (run 1, untracked) and
  the wta README being written (run 2).
- **Plugin**: tla-spec-dev at `9d523995`, the worktree home's copy.
- **Date / host**: 2026-12-12 (UTC), macOS arm64, APFS, dedicated 12 GiB
  volume. 1-minute load average 24.0 (run 1) and 16.1 (run 2) at start: other
  agents were working on the host.
- Two repeats, run back to back: 01:00 to 02:06 and 02:06 to 03:08 UTC.

## The baseline

| Reading | run 1 | run 2 |
| --- | --- | --- |
| **Cold: wall time** | **1,918,687 ms (32.0 min)** | **1,825,881 ms (30.4 min)** |
| **Cold: free-space delta** | **822,708 KiB (803 MiB)** | **827,160 KiB (808 MiB)** |
| **Warm: wall time** | **1,858,035 ms (31.0 min)** | **1,763,206 ms (29.4 min)** |
| **Warm: free-space delta** | **105,788 KiB (103 MiB)** | **106,028 KiB (104 MiB)** |
| Fresh home (`home clone`), cold: wall / delta | 99,719 ms / 602,112 KiB | 61,781 ms / 602,800 KiB |
| Fresh home (`home clone`), warm: wall / delta | 65,712 ms / 578,188 KiB | 57,176 ms / 573,284 KiB |

Per step, wall ms / free-space delta KiB:

| Step | cold, run 1 | cold, run 2 | warm, run 1 | warm, run 2 |
| --- | --- | --- | --- | --- |
| `skt-pytest` | 448,888 / 16,144 | 432,349 / 15,436 | 476,766 / 5,696 | 429,125 / 5,704 |
| `plugin-pytest` | 1,211,209 / 20,224 | 1,151,013 / 20,200 | 1,194,325 / 6,200 | 1,146,302 / 6,212 |
| `git-epic-workflow-pytest` | 19,457 / 408 | 18,797 / 412 | 18,886 / 412 | 18,837 / 412 |
| `test-graph-scripts-pytest` | 188,126 / 723,496 | 177,788 / 722,100 | 126,727 / 26,412 | 127,358 / 26,448 |
| `graph-describe` | 51,007 / 62,436 | 45,934 / 69,012 | 41,331 / 67,068 | 41,584 / 67,252 |

What the numbers say:

- **Time is the tests, and a warm tool cache barely moves it.** Warm is 3%
  faster than cold (60 to 63 s of ~31 min). `plugin-pytest` alone is 19 to 20
  min and `skt-pytest` 7 to 8 min in every home, cold or warm: the time is test
  execution, which no tool cache and no output store shortens; only skipping
  tests whose inputs did not change would.
- **Disk is the toolchain once, then the per-home build outputs.** Cold's
  ~805 MiB is mostly `test-graph-scripts-pytest` (~706 MiB, almost none of
  which recurs warm (26 MiB): by its size and the cold/warm difference, the
  Gradle distribution and dependency caches filling the empty tool caches;
  not broken down file by file). Warm still costs **~104 MiB per home**: 67 MiB of
  Gradle project build output from `graph-describe`, 26 MiB from the
  test-graph scripts' Gradle fixtures, 6 MiB each of `.venv`/bytecode for
  `skt` and the plugin suite. That 104 MiB is what a second worktree home pays
  today and the figure a shared output store would have to reduce.
- **Standing up the fresh home costs ~575 to 600 MiB and 1 to 1.7 min** before
  any of this. It is a cross-volume copy here (the source home is on the host
  volume, so `clonefile` cannot share blocks), so it overstates what
  `skt ticket new` costs on one volume; recorded, not part of the reading.

## Noise

| Reading | Spread across the two repeats |
| --- | --- |
| Cold wall time | 92.8 s (5%) |
| Warm wall time | 94.8 s (5%) |
| Cold free-space delta | 4,452 KiB (0.5%), nearly all in `graph-describe` (6.6 MiB) |
| Warm free-space delta | 240 KiB (0.2%) |
| Idle spread on the volume before each home's steps | 0 to 128 KiB |

Wall time moves with host load (24 against 16 at the two starts); free space on
the dedicated volume is good to a few MiB cold and a few hundred KiB warm.

## Red tests (recorded, not chased)

The same 10 tests failed in all four homes; the measurement records exit codes
and does not depend on them being green. They are in tla-spec-dev, outside
this ticket's conflict keys, and are recorded in
`results/epic-monorepo-cache/deferred/MRC-29.yaml`:

- `skills/skt`: `tests/test_check_build_stamp.py::test_one_home_two_builds_two_verdicts`
- plugin `tests/` (8): `test_agent_integration_harness.py` (2),
  `test_architecture_tags.py::test_the_same_tag_control_holds`,
  `test_example_drivers_write_inside_spec_tree.py` (1),
  `test_infer_action_params.py::test_every_action_label_is_audited`,
  `test_reference_adapters_carry_the_bootstrap.py::test_the_checkout_outranks_an_installed_skill`,
  `test_source_citations.py` (1, `spec_manifest.yaml`),
  `test_spec_manifest_records.py` (1, `program_model`)
- `skills/test-graph/scripts/tests/test_errored_vs_failed.py::GradleFixtureTest::test_red_node_and_dead_runner_are_told_apart`

## Evidence

`run-{1,2}/reading.json` (schema `tla-spec-dev-build-cost/v1`) and
`run-{1,2}/logs/<cold|warm>/<step>.log` with each step's full output.

## What this reading is not

- Not wta (the issue's GOAL names wta too): `wta/` does not exist at this tip,
  so there is nothing to build or test for it yet. MRC-40 can add a step.
- Not `skt ticket new`'s home: the fresh homes are `home clone`s, no
  `git worktree add`, no `sync`, no `[worktree] provision` hook.
- Not the operator's warm state: the tool caches are the run's own, so `cold`
  is colder than any real second home.
