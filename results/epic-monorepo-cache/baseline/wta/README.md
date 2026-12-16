# Units per child home: baseline (MRC-29, #518)

The baseline for **GOAL-child-home-shares-units**: per child home, unit trees
copied, unit directories holding their own git object store, and units-class
bytes. MRC-40 (#529) reads the same fields on the integrated tip.

## What was measured

- **Commit**: `0d527c97` on `feature/mrc-29-baselines`, which is the epic tip
  `99d03634` plus the units row this ticket adds to the `agentic-cache`
  reading. `git diff 99d03634 0d527c97 -- src/` is empty: the product measured
  is the epic tip's. Every reading says `dirty: true`: the only uncommitted
  file at the time was this ticket's untracked measurement script under
  `results/epic-monorepo-cache/baseline/moon/`, which no graph node reads.
- **Date / host**: 2026-12-12 (UTC), macOS arm64, APFS, one dedicated 6 GiB
  volume (`volume.sh create`) for all three runs; `instrument.volume.kind =
  dedicated` in each.
- **Harness**: the `agentic-cache` graph. Its reading (schema
  `agentic-cache-reading/v1`, unchanged: fields were only added) now carries:
  - `units.homes.<home>.{unit_dirs, unit_trees_copied, own_object_stores,
    worktrees, linked, apparent_bytes, object_store_apparent_bytes,
    private_bytes}` plus a per-unit list `units.homes.<home>.units[]` with
    each directory's `shape`;
  - `summary.worktree_<a|b>_units.{unit_trees_copied, own_object_stores,
    apparent_bytes, private_bytes}`;
  - `units.method`, the rule each directory is classified by.
  `<home>` is `project`, `a`, `b` (the two child homes `skt ticket new` would
  make), and `mono_root`, `mono_wt_shared`, `mono_wt_private` (the mono-repo
  build node's root home and its two clones). All are in
  `AgenticCacheReadingRecorded.STABLE_FIELDS`.
- **Classification** (`AgenticCacheSupport.unitsRow`), for each directory
  under `skills/`, `plugins/`, `docs/`, `harnesses/`, `repos/`: a symlink is
  `linked`; a `.git` FILE is a `worktree` of a repo store elsewhere; a `.git`
  DIRECTORY is its `own_object_store` and a copied tree; no `.git` is a plain
  copied tree. `unit_trees_copied` = own object stores + plain copies.
  `apparent_bytes` sums regular-file sizes (not `du`, not blocks);
  `private_bytes` is the extent probe's units class (files of 4096 bytes or
  more only).

## Command

```
export GRADLE_OPTS="-Dorg.gradle.daemon=false" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"
unset SKILL_MANAGER_HOME
V=$(AGENTIC_CACHE_VOLUME_SIZE=6g test_graph/sources/agentic-cache/volume.sh create)
AGENTIC_CACHE_VOLUME="$V" python3 test_graph/run-graphs.py --only agentic-cache   # x3, serialized by a host lock
test_graph/sources/agentic-cache/volume.sh release
```

All three sweeps: `graphs_selected=1 graphs_executed=1 graphs_passed=1`
(`results/epic-monorepo-cache/tickets/MRC-29/sweeps.txt`). Readings:
`run-{1,2,3}/reading.{json,md}` beside this file (validation-report runIds
`20261212-003635`, `20261212-004444`, `20261212-005231`).

## The baseline

Per child home (`a` and `b` identical in every run):

| Reading | run 1 | run 2 | run 3 |
| --- | --- | --- | --- |
| Unit directories | 4 | 4 | 4 |
| **Unit trees copied** | **4** | **4** | **4** |
| **Unit directories with their own object store** | **0** | **0** | **0** |
| Worktrees of a parent repo store | 0 | 0 | 0 |
| Units-class apparent bytes | 3,141 | 3,141 | 3,141 |
| Units-class private bytes (extent probe) | 0 | 0 | 0 |

- **Every unit in a child home is a copy.** All four fixture units
  (`skills/ac-env-one`, `ac-env-two`, `ac-npm-cli`, `ac-uv-tool`) are plain
  copied trees in the project home and in both child homes; none is linked
  and none is a worktree. This is the "by construction" baseline the plan
  names (`LiveInterpreter.commitUnits` copies, `HomeCloner.copyTree` copies
  again).
- **Zero own object stores is NOT the target already met.** The fixture's
  units are installed from local directories with no `.git`, so a copied tree
  here carries no object store. A unit installed from a git coordinate is a
  clone with its own `.git/` (see `mono_root` below, and the
  `plugins/tla-spec-dev` checkout in any real home, which has its own `.git`
  directory); a child home cloned from such a home copies that store. The
  fixture does not exercise that case for skills/plugins, so the
  own-object-store count for unit kinds other than mono-repos is 0 by
  fixture, not by product behaviour. A fixture git unit was not added: it
  would change every other reading of this graph, and this ticket's slice is
  the row.
- **Units-class bytes are below the probe.** The ten unit files total 3,141
  apparent bytes, all under 4,096 bytes, so the probe reports 0 private bytes;
  their real cost shows only inside `home clone`'s free-space delta (1,980 to
  2,012 KiB for the whole clone step, units and everything else small).

Mono-repo homes from the same runs (the MRC-10/MRC-13 path, already a
worktree at this tip):

| Home | Unit dirs | Trees copied | Own object stores | Worktrees | Apparent bytes | Object-store bytes |
| --- | --- | --- | --- | --- | --- | --- |
| `mono_root` (installs the repo) | 1 | 1 | 1 | 0 | 33,794,976 to 33,794,982 | 33,653 to 33,658 |
| `mono_wt_shared` (clone) | 1 | 0 | 0 | 1 | 33,562,362 to 33,562,366 | 0 |
| `mono_wt_private` (clone, private runner store) | 1 | 0 | 0 | 1 | 67,317,442 to 67,317,446 | 0 |

`repos/ac-mono` in each cloned home is a git worktree of the root home's
primary clone: the shape the goal's target asks of every unit. Its apparent
bytes are the checked-out files plus build output (the 32 MiB payload; twice
that under `private`, where the checkout also holds its own runner store), not
an object store.

## Noise across the three runs

| Reading | run 1 | run 2 | run 3 |
| --- | --- | --- | --- |
| Units row (copies / stores / apparent / private), homes a and b | 4 / 0 / 3,141 / 0 | same | same |
| Create, free-space delta a / b | 68,088 / 68,040 KiB | 68,092 / 68,024 KiB | 68,084 / 67,984 KiB |
| Create, wall time a / b | 20,485 / 20,927 ms | 24,679 / 29,266 ms | 21,545 / 20,629 ms |
| `home clone` step, home a: wall / free-space delta | 6,111 ms / 2,008 KiB | 7,679 ms / 1,980 KiB | 6,085 ms / 2,012 KiB |
| Private bytes of the finished home a (probe) | 67,191,815 | 67,191,814 | 67,191,815 |
| Largest idle spread in any window | 12 KiB | 200 KiB | 12 KiB |

The units row is a count of directories and file sizes and did not move by a
byte. Free-space deltas agree to about 100 KiB; wall times vary by up to 40%
(other agents' work on the host). The create delta is about 50 KiB above the
MRC-3 baseline (67,988 to 68,044 KiB), measured at an earlier epic commit;
the difference was not attributed.

## What this reading is not

- Not a real home's unit set: four tiny local-directory skills. A real home's
  units (plugins with their own `.git`, e.g. `plugins/tla-spec-dev`) are the
  case MRC-40's target is about; the census row will count them the moment the
  fixture or a real-home reading holds one.
- Not `du`: apparent bytes are file sizes; real disk is the free-space delta
  and the probe's private bytes.
