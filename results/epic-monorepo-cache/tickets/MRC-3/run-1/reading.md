# agentic-cache reading

- schema: `agentic-cache-reading/v1`
- run: `20261207-173158`, recorded 2026-12-07T17:34:38.544928Z
- commit: `f93faac3e3d6eeee3b161c600483352659d774bb`
- platform: Mac OS X aarch64, apfs

## Instrument

| Reading | Value |
| --- | --- |
| Measuring volume | dedicated |
| Load average (1 m) at start | 42.93 |
| Host volume idle noise, same window: spread | 61,156 KiB (59.7 MiB) |
| Idle noise, 10 samples 1 s apart: spread | 4 KiB (0.0 MiB) |
| Idle noise: drift (positive = host consumed) | 4 KiB (0.0 MiB) |
| Largest idle spread in any window of the run | 4 KiB (0.0 MiB) |
| Known write | 32,768 KiB (32.0 MiB) |
| Free-space delta for the known write | 32,764 KiB (32.0 MiB) |
| Given back on deleting it | 32,768 KiB (32.0 MiB) |
| Probe controls (hard link shared / byte copy unshared) | true / true |

## Project home (the fixture; cold package cache)

Built in 22,216 ms, free-space delta 277,504 KiB (271.0 MiB).

| Class | Files | Apparent | Measurable | Shared with package cache | Private |
| --- | --- | --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) | 0 (0.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,451 (0.1 MiB) | 99,709 (0.1 MiB) | 91,054 (0.1 MiB) | 8,655 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 20 | 18,034 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4455 | 270,674,273 (258.1 MiB) | 267,340,086 (255.0 MiB) | 91,054 (0.1 MiB) | 267,249,032 (254.9 MiB) |

## Worktree home A

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 20,631 ms | 68,040 KiB (66.4 MiB) | 0 KiB (0.0 MiB) |
| build every declared artifact | 2,626 ms | 4 KiB (0.0 MiB) | 0 KiB (0.0 MiB) |
| total | 23,257 ms | 68,044 KiB (66.4 MiB) | |

CLI floor (`--version`) 1,397 ms; load average (1 m) 26.66.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 6,157 ms | 2,036 KiB (2.0 MiB) |
| home-policy-live | 0 | 1,618 ms | 0 KiB (0.0 MiB) |
| home-describe-write | 0 | 1,719 ms | 0 KiB (0.0 MiB) |
| home-drift-record | 0 | 1,598 ms | 0 KiB (0.0 MiB) |
| sync-skip-mcp | 0 | 5,481 ms | 66,004 KiB (64.5 MiB) |
| home-refresh-plugins | 0 | 2,338 ms | 0 KiB (0.0 MiB) |
| exec-print-env | 0 | 1,720 ms | 0 KiB (0.0 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,430 (0.1 MiB) | 8,652 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,782 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 91 | 67,331,428 (64.2 MiB) | 67,185,753 (64.1 MiB) |

Build, growth per class (after `build --all` minus after create):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| uv-tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| npm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 0 | 500 (0.0 MiB) | 0 (0.0 MiB) |
| total | 0 | 500 (0.0 MiB) | 0 (0.0 MiB) |

The home after the build:

| Class | Files | Apparent | Measurable | Shared with project | Shared with package cache | Shared with sibling | Private |
| --- | --- | --- | --- | --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,430 (0.1 MiB) | 99,706 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | n/a | 8,652 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| other | 29 | 29,959 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| total | 4464 | 270,686,177 (258.1 MiB) | 267,340,083 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | n/a | 67,185,753 (64.1 MiB) |

`home verify` after the build exited 0.

## Worktree home B

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 22,702 ms | 68,016 KiB (66.4 MiB) | 0 KiB (0.0 MiB) |
| build every declared artifact | 5,215 ms | 8 KiB (0.0 MiB) | 0 KiB (0.0 MiB) |
| total | 27,917 ms | 68,024 KiB (66.4 MiB) | |

CLI floor (`--version`) 2,369 ms; load average (1 m) 22.14.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 6,713 ms | 2,012 KiB (2.0 MiB) |
| home-policy-live | 0 | 1,704 ms | 4 KiB (0.0 MiB) |
| home-describe-write | 0 | 1,820 ms | 0 KiB (0.0 MiB) |
| home-drift-record | 0 | 1,709 ms | 0 KiB (0.0 MiB) |
| sync-skip-mcp | 0 | 5,655 ms | 66,000 KiB (64.5 MiB) |
| home-refresh-plugins | 0 | 2,326 ms | 0 KiB (0.0 MiB) |
| exec-print-env | 0 | 2,775 ms | 0 KiB (0.0 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,430 (0.1 MiB) | 8,652 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,782 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 91 | 67,331,428 (64.2 MiB) | 67,185,753 (64.1 MiB) |

Build, growth per class (after `build --all` minus after create):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| uv-tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| npm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 0 | 500 (0.0 MiB) | 0 (0.0 MiB) |
| total | 0 | 500 (0.0 MiB) | 0 (0.0 MiB) |

The home after the build:

| Class | Files | Apparent | Measurable | Shared with project | Shared with package cache | Shared with sibling | Private |
| --- | --- | --- | --- | --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,430 (0.1 MiB) | 99,706 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 8,652 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 29 | 29,959 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4464 | 270,686,177 (258.1 MiB) | 267,340,083 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | 200,154,330 (190.9 MiB) | 67,185,753 (64.1 MiB) |

`home verify` after the build exited 0.

## Method

- **cli**: the checkout's raw build (./skill-manager), never skt and never a home's pinned shim; wall times include its jbang/JVM start per command
- **free_space**: sync, then df -kP on the volume holding the run's root, before and after each step. instrument.volume.kind says whether that volume is the run's own (dedicated: handed in through AGENTIC_CACHE_VOLUME, see sources/agentic-cache/volume.sh) or the host's (shared); on a shared volume read every delta against idle_before.spread_kib and summary.max_idle_spread_kib, and never compare readings of different kinds
- **wall_time**: per CLI command, System.nanoTime around the process; read against cli_floor_ms (the same CLI running --version) and load_average_1m recorded beside it
- **attribution**: sources/lib/extentprobe.py through classprobe.py: bytes per cache class and how many are backed by the project home, the package cache or the sibling worktree home; answers only for files of at least 4096 bytes (measurable_bytes), never du
- **create_steps**: home clone, home policy live, home describe --write, home drift --record, sync --skip-mcp, home refresh-plugins, exec --print-env
- **not_measured**: git worktree add and the project's [worktree] provision hook, which skt ticket new also runs
- **thresholds**: none: this graph records
