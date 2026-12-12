# agentic-cache reading

- schema: `agentic-cache-reading/v1`
- run: `20261207-174105`, recorded 2026-12-07T17:43:10.010042Z
- commit: `f93faac3e3d6eeee3b161c600483352659d774bb`
- platform: Mac OS X aarch64, apfs

## Instrument

| Reading | Value |
| --- | --- |
| Measuring volume | shared |
| Load average (1 m) at start | 26.51 |
| Host volume idle noise, same window: spread | 6,496 KiB (6.3 MiB) |
| Idle noise, 10 samples 1 s apart: spread | 7,584 KiB (7.4 MiB) |
| Idle noise: drift (positive = host consumed) | 5,200 KiB (5.1 MiB) |
| Largest idle spread in any window of the run | 10,348 KiB (10.1 MiB) |
| Known write | 32,768 KiB (32.0 MiB) |
| Free-space delta for the known write | 32,844 KiB (32.1 MiB) |
| Given back on deleting it | 32,708 KiB (31.9 MiB) |
| Probe controls (hard link shared / byte copy unshared) | true / true |

## Project home (the fixture; cold package cache)

Built in 21,633 ms, free-space delta 262,620 KiB (256.5 MiB).

| Class | Files | Apparent | Measurable | Shared with package cache | Private |
| --- | --- | --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) | 0 (0.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,213 (0.1 MiB) | 99,675 (0.1 MiB) | 91,054 (0.1 MiB) | 8,621 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 20 | 16,875 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4455 | 270,672,876 (258.1 MiB) | 267,340,052 (255.0 MiB) | 91,054 (0.1 MiB) | 267,248,998 (254.9 MiB) |

## Worktree home A

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 19,221 ms | 88,968 KiB (86.9 MiB) | 984 KiB (1.0 MiB) |
| build every declared artifact | 2,110 ms | -11,256 KiB (-11.0 MiB) | 1,356 KiB (1.3 MiB) |
| total | 21,331 ms | 77,712 KiB (75.9 MiB) | |

CLI floor (`--version`) 1,309 ms; load average (1 m) 21.78.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 6,205 ms | 8,504 KiB (8.3 MiB) |
| home-policy-live | 0 | 1,543 ms | 2,964 KiB (2.9 MiB) |
| home-describe-write | 0 | 1,569 ms | 2,612 KiB (2.6 MiB) |
| home-drift-record | 0 | 1,520 ms | 960 KiB (0.9 MiB) |
| sync-skip-mcp | 0 | 4,975 ms | 72,660 KiB (71.0 MiB) |
| home-refresh-plugins | 0 | 1,926 ms | 820 KiB (0.8 MiB) |
| exec-print-env | 0 | 1,483 ms | 448 KiB (0.4 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,192 (0.1 MiB) | 8,618 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,983 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 91 | 67,330,989 (64.2 MiB) | 67,185,719 (64.1 MiB) |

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
| uv-tools | 34 | 128,192 (0.1 MiB) | 99,672 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | n/a | 8,618 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| other | 29 | 28,769 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| total | 4464 | 270,684,749 (258.1 MiB) | 267,340,049 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | n/a | 67,185,719 (64.1 MiB) |

`home verify` after the build exited 0.

## Worktree home B

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 18,445 ms | 74,648 KiB (72.9 MiB) | 588 KiB (0.6 MiB) |
| build every declared artifact | 2,388 ms | 4,540 KiB (4.4 MiB) | 10,348 KiB (10.1 MiB) |
| total | 20,833 ms | 79,188 KiB (77.3 MiB) | |

CLI floor (`--version`) 1,701 ms; load average (1 m) 18.69.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 5,938 ms | 2,256 KiB (2.2 MiB) |
| home-policy-live | 0 | 1,416 ms | 520 KiB (0.5 MiB) |
| home-describe-write | 0 | 1,397 ms | 704 KiB (0.7 MiB) |
| home-drift-record | 0 | 1,487 ms | 300 KiB (0.3 MiB) |
| sync-skip-mcp | 0 | 4,943 ms | 66,884 KiB (65.3 MiB) |
| home-refresh-plugins | 0 | 1,911 ms | 2,820 KiB (2.8 MiB) |
| exec-print-env | 0 | 1,353 ms | 1,164 KiB (1.1 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 4 | 67,108,956 (64.0 MiB) | 67,108,864 (64.0 MiB) |
| uv-tools | 34 | 128,192 (0.1 MiB) | 8,618 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,983 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 91 | 67,330,989 (64.2 MiB) | 67,185,719 (64.1 MiB) |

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
| uv-tools | 34 | 128,192 (0.1 MiB) | 99,672 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 8,618 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 29 | 28,769 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4464 | 270,684,749 (258.1 MiB) | 267,340,049 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | 200,154,330 (190.9 MiB) | 67,185,719 (64.1 MiB) |

`home verify` after the build exited 0.

## Method

- **cli**: the checkout's raw build (./skill-manager), never skt and never a home's pinned shim; wall times include its jbang/JVM start per command
- **free_space**: sync, then df -kP on the volume holding the run's root, before and after each step. instrument.volume.kind says whether that volume is the run's own (dedicated: handed in through AGENTIC_CACHE_VOLUME, see sources/agentic-cache/volume.sh) or the host's (shared); on a shared volume read every delta against idle_before.spread_kib and summary.max_idle_spread_kib, and never compare readings of different kinds
- **wall_time**: per CLI command, System.nanoTime around the process; read against cli_floor_ms (the same CLI running --version) and load_average_1m recorded beside it
- **attribution**: sources/lib/extentprobe.py through classprobe.py: bytes per cache class and how many are backed by the project home, the package cache or the sibling worktree home; answers only for files of at least 4096 bytes (measurable_bytes), never du
- **create_steps**: home clone, home policy live, home describe --write, home drift --record, sync --skip-mcp, home refresh-plugins, exec --print-env
- **not_measured**: git worktree add and the project's [worktree] provision hook, which skt ticket new also runs
- **thresholds**: none: this graph records
