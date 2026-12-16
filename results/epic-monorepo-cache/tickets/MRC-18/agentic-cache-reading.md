# agentic-cache reading

- schema: `agentic-cache-reading/v1`
- run: `20261208-180649`, recorded 2026-12-08T18:12:19.254834Z
- commit: `767a869c4e68b8a87b877e83a993bdbe8290d342`
- platform: Mac OS X aarch64, apfs

## Instrument

| Reading | Value |
| --- | --- |
| Measuring volume | dedicated |
| Load average (1 m) at start | 21.47 |
| Host volume idle noise, same window: spread | 33,212 KiB (32.4 MiB) |
| Idle noise, 10 samples 1 s apart: spread | 0 KiB (0.0 MiB) |
| Idle noise: drift (positive = host consumed) | 0 KiB (0.0 MiB) |
| Largest idle spread in any window of the run | 0 KiB (0.0 MiB) |
| Known write | 32,768 KiB (32.0 MiB) |
| Free-space delta for the known write | 32,776 KiB (32.0 MiB) |
| Given back on deleting it | 32,776 KiB (32.0 MiB) |
| Probe controls (hard link shared / byte copy unshared) | true / true |

## Project home (the fixture; cold package cache)

Built in 17,796 ms, free-space delta 277,496 KiB (271.0 MiB).

| Class | Files | Apparent | Measurable | Shared with package cache | Private |
| --- | --- | --- | --- | --- | --- |
| skill-script | 8 | 67,119,373 (64.0 MiB) | 67,114,924 (64.0 MiB) | 0 (0.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,465 (0.1 MiB) | 99,711 (0.1 MiB) | 91,054 (0.1 MiB) | 8,657 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 20 | 18,103 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4459 | 270,684,773 (258.1 MiB) | 267,346,148 (255.0 MiB) | 91,054 (0.1 MiB) | 267,255,094 (254.9 MiB) |

## Worktree home A

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 16,893 ms | 68,040 KiB (66.4 MiB) | 0 KiB (0.0 MiB) |
| build every declared artifact | 2,016 ms | 4 KiB (0.0 MiB) | 0 KiB (0.0 MiB) |
| total | 18,909 ms | 68,044 KiB (66.4 MiB) | |

CLI floor (`--version`) 1,154 ms; load average (1 m) 26.09.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 4,963 ms | 2,008 KiB (2.0 MiB) |
| home-policy-live | 0 | 1,358 ms | 0 KiB (0.0 MiB) |
| home-describe-write | 0 | 1,383 ms | 0 KiB (0.0 MiB) |
| home-drift-record | 0 | 1,390 ms | 0 KiB (0.0 MiB) |
| sync-skip-mcp | 0 | 4,709 ms | 66,032 KiB (64.5 MiB) |
| home-refresh-plugins | 0 | 1,680 ms | 0 KiB (0.0 MiB) |
| exec-print-env | 0 | 1,410 ms | 0 KiB (0.0 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 8 | 67,119,373 (64.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,444 (0.1 MiB) | 8,654 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,770 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 95 | 67,341,871 (64.2 MiB) | 67,191,815 (64.1 MiB) |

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
| skill-script | 9 | 67,121,033 (64.0 MiB) | 67,114,924 (64.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,444 (0.1 MiB) | 99,708 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | n/a | 8,654 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| other | 29 | 29,625 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| total | 4469 | 270,697,934 (258.2 MiB) | 267,346,145 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | n/a | 67,191,815 (64.1 MiB) |

`home verify` after the build exited 0.

## Worktree home B

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 16,851 ms | 67,968 KiB (66.4 MiB) | 0 KiB (0.0 MiB) |
| build every declared artifact | 2,046 ms | 4 KiB (0.0 MiB) | 0 KiB (0.0 MiB) |
| total | 18,897 ms | 67,972 KiB (66.4 MiB) | |

CLI floor (`--version`) 1,211 ms; load average (1 m) 29.01.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 4,990 ms | 1,928 KiB (1.9 MiB) |
| home-policy-live | 0 | 1,399 ms | 4 KiB (0.0 MiB) |
| home-describe-write | 0 | 1,409 ms | 0 KiB (0.0 MiB) |
| home-drift-record | 0 | 1,402 ms | 0 KiB (0.0 MiB) |
| sync-skip-mcp | 0 | 4,490 ms | 66,036 KiB (64.5 MiB) |
| home-refresh-plugins | 0 | 1,713 ms | 0 KiB (0.0 MiB) |
| exec-print-env | 0 | 1,448 ms | 0 KiB (0.0 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 8 | 67,119,373 (64.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,444 (0.1 MiB) | 8,654 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,770 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 95 | 67,341,871 (64.2 MiB) | 67,191,815 (64.1 MiB) |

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
| skill-script | 9 | 67,121,033 (64.0 MiB) | 67,114,924 (64.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,444 (0.1 MiB) | 99,708 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 8,654 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 29 | 29,625 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4469 | 270,697,934 (258.2 MiB) | 267,346,145 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | 200,154,330 (190.9 MiB) | 67,191,815 (64.1 MiB) |

`home verify` after the build exited 0.

## Clone under a cache profile (MRC-8)

| Reading | Value |
| --- | --- |
| Create a `cheap` worktree home, wall time (ms) | `12029` |
| Create a `cheap` worktree home, free-space delta (KiB) | `184` |
| The full home of this run, wall time (ms) | `16893` |
| The full home of this run, free-space delta (KiB) | `68040` |
| Classes the create's sync left alone | `skill-script,uv-tools,npm,tools,pm` |
| Per-class shape under `cheap` | `{cache/skill-script-ac-env-one-ac-env-one-tool=link, cache/skill-script-ac-env-two-ac-env-two-tool=link, npm=link, pm=link, tools=absent, venvs=link}` |
| Every declared artifact resolves, nothing built | `true` |
| A write through a link is refused | `true` |
| The refused write changed neither home | `true` |
| `home verify` exit under `cheap` | `0` |
| Per-class shape under `full` | `{cache/skill-script-ac-env-one-ac-env-one-tool=absent, cache/skill-script-ac-env-two-ac-env-two-tool=absent, npm=absent, pm=directory, tools=absent, venvs=absent}` |
| `full` reproduces the plain clone's shape | `true` |
| The project layer decides in a fresh clone | `true` |
| `lazy_artifacts` a fresh clone declares | `null` |

## An existing home moved with `cache apply` (MRC-11)

| Reading | Value |
| --- | --- |
| `cache report` measures private bytes | `true` |
| skill-script private bytes, `full` and built | `67117056` |
| skill-script private bytes, after `cache apply` to `cheap` | `0` |
| skill-script private bytes, after `cache apply` to shared | `0` |
| Removing the home would free (bytes), `full` | `67592192` |
| Removing the home would free (bytes), `cheap` | `102400` |
| Removing the home would free (bytes), shared | `180224` |
| Report agrees with the extent probe | `true` |
| Tolerance of that comparison (bytes) | `1048668` |
| Dry run lists the real run's steps | `true` |
| A second apply changes nothing | `true` |
| A tree that differs from its entry is kept | `true` |
| Classes `cache apply` refused, with the reason | `[]` |
| Store entries left after the home was deleted and the store pruned | `0` |

## Cache description: which layer decided (clause b)

Probe class `skill-script`. Layers exercised: 5; deciding as declared: 5.

| Layer set (most specific) | Exercised | Expected mode | Mode | Decided by | Decides |
| --- | --- | --- | --- | --- | --- |
| creation | true | link | link | creation | true |
| home | true | lazy | lazy | home | true |
| project | true | shared | shared | project | true |
| monorepo | false | null | null | null | null |
| unit | true | none | none | unit | true |
| default | true | private | private | default | true |

`cache set` replaces the creation-time choice: true; a mode the class cannot honour is refused: true; profile `full` is every class private: true; changing the description moved nothing: true.

An untouched clone (lazy_artifacts declared: null) resolves to: {skill-script={mode=private, decided_by=default}, uv-tools={mode=private, decided_by=default}, npm={mode=private, decided_by=default}, tools={mode=private, decided_by=default}, pm={mode=private, decided_by=default}, units={mode=private, decided_by=default}, repos={mode=private, decided_by=default}}

## Shared store: skill-script in mode shared (clause a)

Two more worktree homes from the same project home, the project layer saying `skill-script = "shared"`; store `<worktree>/test_graph/build/agentic-cache-volume/mnt/sm-testgraph-14075410412268152359/shared-store`, 2 entries.

| Home | Mode | Decided by | Install scripts run | Wall ms | Free-space delta KiB | Every artifact built |
| --- | --- | --- | --- | --- | --- | --- |
| shared-a | shared | project | 2 | 12919 | 68092 | true |
| shared-b | shared | project | 0 | 12808 | 2428 | true |

Second home, `cache/`: 67114924 measurable bytes, 67108864 backed by the first home, 67108864 by the store, 6060 by neither. The same class under profile full: 67114924 private bytes. The near-zero bound was asserted: true (it applies where a JDK copy shares blocks on this volume). The profile-full homes wrote nothing to the store: true.

## Shared store: uv-tools and npm in mode shared (clause a)

Two more worktree homes, the project layer saying `skill-script`, `uv-tools` and `npm` are `shared`. The second home took both without an install: true (the first home's log shows the installs: true; the second home's names one: false). The uv tool runs from the second home: true; the npm tool: true. Its lock rows carry the project home's install fingerprints: true.

| Class | Entries after first / second home | Second home holds a live reference | Measurable bytes | Backed by first home | Backed by store | Private | Private under profile full |
| --- | --- | --- | --- | --- | --- | --- | --- |
| uv-tools | 1 / 1 | true | 99711 | 95396 | 95396 | 4315 | 8654 |
| npm | 1 / 1 | true | 68237 | 68237 | 68237 | 0 | 68237 |

## Mono-repo build: the second worktree, store shared against private

One target with a 33,554,432 (32.0 MiB) output, runner moon 2.6.8.

| Build | Store mode | Runner said | Real builds | Wall ms | Free-space delta KiB | Store bytes in the checkout |
| --- | --- | --- | --- | --- | --- | --- |
| first | shared | miss | 1 | 2587 | 33016 | 0 |
| second_shared | shared | hit | 0 | 2494 | 24 | 0 |
| second_private | private | miss | 1 | 2710 | 33016 | 33555905 |

Shared minus private, free-space delta of the second worktree's build: -32992 KiB. Provisioning the runner into each second home is separate: 46136 KiB (shared), 46136 KiB (private).

## Method

- **cli**: the checkout's raw build (./skill-manager), never skt and never a home's pinned shim; wall times include its jbang/JVM start per command
- **free_space**: sync, then df -kP on the volume holding the run's root, before and after each step. instrument.volume.kind says whether that volume is the run's own (dedicated: handed in through AGENTIC_CACHE_VOLUME, see sources/agentic-cache/volume.sh) or the host's (shared); on a shared volume read every delta against idle_before.spread_kib and summary.max_idle_spread_kib, and never compare readings of different kinds
- **wall_time**: per CLI command, System.nanoTime around the process; read against cli_floor_ms (the same CLI running --version) and load_average_1m recorded beside it
- **attribution**: sources/lib/extentprobe.py through classprobe.py: bytes per cache class and how many are backed by the project home, the package cache or the sibling worktree home; answers only for files of at least 4096 bytes (measurable_bytes), never du
- **create_steps**: home clone, home policy live, home describe --write, home drift --record, sync --skip-mcp, home refresh-plugins, exec --print-env
- **not_measured**: git worktree add and the project's [worktree] provision hook, which skt ticket new also runs
- **shared_store**: two worktree homes of their own (shared-a, shared-b) cloned from the project home, each beside a skill-project.toml whose [cache] says skill-script = "shared"; home clone, home policy live, sync --skip-mcp, build --all --yes. The store is the run's own (SKILL_MANAGER_SHARED_STORE = <run root>/shared-store). No policy file is edited: the project layer decides; asserted by agentic.cache.shared.store
- **shared_uv_npm**: two worktree homes of their own (uvnpm-a, uvnpm-b) cloned from the project home, each beside a skill-project.toml whose [cache] says skill-script, uv-tools and npm = "shared"; the same four commands as shared_store, on the same store. "Without an install" is read from the store (the entries the first home built stand unchanged and the second home holds a live reference to each) and from the second home's command logs; per-class private bytes are recorded and not judged, both trees being mostly files under the probe's 4096 bytes; asserted by agentic.cache.shared.uv.npm
- **description_layers**: a probe home cloned from the project home; one layer set at a time from least to most specific, each to a different mode, and `cache describe --json` asked which layer decided skill-script. The clone's lazy_artifacts key is removed for the probe (description.clone is the untouched clone); [cache.creation] is written by the node; the mono-repo layer is not exercised until MRC-10
- **mono_repo_build**: a mono-repo of its own (ac-mono) with one moon target whose output is 32 MiB, installed into a root home of its own; the pinned runner provisioned with `repo provision`; the target built once there, then once in each of two homes cloned from it (a git worktree each), one with the runner store shared and one with `repo provision --cache private`. The reading is the free-space delta and wall time of that one `build <artifact>`; the clone and the provisioning are recorded beside it. Real builds are counted by the build script, not taken from the runner. Skipped, with every value null, when the npm registry is unreachable
- **thresholds**: none on cost: this graph records. Clause (b) is asserted by agentic.cache.description.layers
