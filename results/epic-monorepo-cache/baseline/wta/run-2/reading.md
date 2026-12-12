# agentic-cache reading

- schema: `agentic-cache-reading/v1`
- run: `20261212-004444`, recorded 2026-12-12T00:52:04.030702Z
- commit: `0d527c971f5be71f787b0268293b9d6ecae46f2d` (working tree dirty)
- platform: Mac OS X aarch64, apfs

## Instrument

| Reading | Value |
| --- | --- |
| Measuring volume | dedicated |
| Load average (1 m) at start | 36.66 |
| Host volume idle noise, same window: spread | 64,760 KiB (63.2 MiB) |
| Idle noise, 10 samples 1 s apart: spread | 0 KiB (0.0 MiB) |
| Idle noise: drift (positive = host consumed) | 0 KiB (0.0 MiB) |
| Largest idle spread in any window of the run | 200 KiB (0.2 MiB) |
| Known write | 32,768 KiB (32.0 MiB) |
| Free-space delta for the known write | 32,768 KiB (32.0 MiB) |
| Given back on deleting it | 32,768 KiB (32.0 MiB) |
| Probe controls (hard link shared / byte copy unshared) | true / true |

## Project home (the fixture; cold package cache)

Built in 25,767 ms, free-space delta 277,564 KiB (271.1 MiB).

| Class | Files | Apparent | Measurable | Shared with package cache | Private |
| --- | --- | --- | --- | --- | --- |
| skill-script | 10 | 67,119,745 (64.0 MiB) | 67,114,924 (64.0 MiB) | 0 (0.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,458 (0.1 MiB) | 99,710 (0.1 MiB) | 91,054 (0.1 MiB) | 8,656 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 20 | 18,066 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4461 | 270,685,101 (258.1 MiB) | 267,346,147 (255.0 MiB) | 91,054 (0.1 MiB) | 267,255,093 (254.9 MiB) |

## Worktree home A

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 24,679 ms | 68,092 KiB (66.5 MiB) | 16 KiB (0.0 MiB) |
| build every declared artifact | 2,613 ms | 0 KiB (0.0 MiB) | 0 KiB (0.0 MiB) |
| total | 27,292 ms | 68,092 KiB (66.5 MiB) | |

CLI floor (`--version`) 1,782 ms; load average (1 m) 34.39.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 7,679 ms | 1,980 KiB (1.9 MiB) |
| home-policy-live | 0 | 1,990 ms | -4 KiB (-0.0 MiB) |
| home-describe-write | 0 | 2,012 ms | 44 KiB (0.0 MiB) |
| home-drift-record | 0 | 2,092 ms | -44 KiB (-0.0 MiB) |
| sync-skip-mcp | 0 | 5,516 ms | 66,632 KiB (65.1 MiB) |
| home-refresh-plugins | 0 | 2,810 ms | -500 KiB (-0.5 MiB) |
| exec-print-env | 0 | 2,580 ms | -16 KiB (-0.0 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 10 | 67,119,745 (64.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,437 (0.1 MiB) | 8,653 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,776 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 97 | 67,342,230 (64.2 MiB) | 67,191,814 (64.1 MiB) |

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
| skill-script | 11 | 67,121,405 (64.0 MiB) | 67,114,924 (64.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,437 (0.1 MiB) | 99,707 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | n/a | 8,653 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| other | 29 | 29,590 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | n/a | 0 (0.0 MiB) |
| total | 4471 | 270,698,264 (258.2 MiB) | 267,346,144 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | n/a | 67,191,814 (64.1 MiB) |

`home verify` after the build exited 0.

## Worktree home B

| Phase | Wall time | Free-space delta | Idle spread just before |
| --- | --- | --- | --- |
| create | 29,266 ms | 68,024 KiB (66.4 MiB) | 0 KiB (0.0 MiB) |
| build every declared artifact | 2,617 ms | 0 KiB (0.0 MiB) | 200 KiB (0.2 MiB) |
| total | 31,883 ms | 68,024 KiB (66.4 MiB) | |

CLI floor (`--version`) 1,959 ms; load average (1 m) 35.33.

Create, per step:

| Step | Exit | Wall time | Free-space delta |
| --- | --- | --- | --- |
| home-clone | 0 | 8,152 ms | 1,980 KiB (1.9 MiB) |
| home-policy-live | 0 | 4,342 ms | 8 KiB (0.0 MiB) |
| home-describe-write | 0 | 2,586 ms | 0 KiB (0.0 MiB) |
| home-drift-record | 0 | 2,610 ms | 0 KiB (0.0 MiB) |
| sync-skip-mcp | 0 | 6,396 ms | 66,024 KiB (64.5 MiB) |
| home-refresh-plugins | 0 | 2,847 ms | 0 KiB (0.0 MiB) |
| exec-print-env | 0 | 2,333 ms | 12 KiB (0.0 MiB) |

Provisioned class directories right after `home clone`: [pm]; after every create step: [cache, venvs, npm, pm]; every declared artifact already built by create: true.

Create, growth per class after the clone (the later create steps):

| Class | Files | Apparent | Private (backed by no reference) |
| --- | --- | --- | --- |
| skill-script | 10 | 67,119,745 (64.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,437 (0.1 MiB) | 8,653 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| units | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 1 | -1,776 (-0.0 MiB) | 0 (0.0 MiB) |
| total | 97 | 67,342,230 (64.2 MiB) | 67,191,814 (64.1 MiB) |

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
| skill-script | 11 | 67,121,405 (64.0 MiB) | 67,114,924 (64.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 67,114,924 (64.0 MiB) |
| uv-tools | 34 | 128,437 (0.1 MiB) | 99,707 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 91,054 (0.1 MiB) | 8,653 (0.0 MiB) |
| npm | 52 | 95,824 (0.1 MiB) | 68,237 (0.1 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 68,237 (0.1 MiB) |
| tools | 0 | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| pm | 4335 | 203,319,867 (193.9 MiB) | 200,063,276 (190.8 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) | 200,063,276 (190.8 MiB) | 0 (0.0 MiB) |
| units | 10 | 3,141 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| other | 29 | 29,590 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) | 0 (0.0 MiB) |
| total | 4471 | 270,698,264 (258.2 MiB) | 267,346,144 (255.0 MiB) | 200,154,330 (190.9 MiB) | 91,054 (0.1 MiB) | 200,154,330 (190.9 MiB) | 67,191,814 (64.1 MiB) |

`home verify` after the build exited 0.

## Clone under a cache profile (MRC-8)

| Reading | Value |
| --- | --- |
| Create a `cheap` worktree home, wall time (ms) | `14088` |
| Create a `cheap` worktree home, free-space delta (KiB) | `200` |
| The full home of this run, wall time (ms) | `24679` |
| The full home of this run, free-space delta (KiB) | `68092` |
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
| Removing the home would free (bytes), `full` | `67600384` |
| Removing the home would free (bytes), `cheap` | `110592` |
| Removing the home would free (bytes), shared | `188416` |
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

Two more worktree homes from the same project home, the project layer saying `skill-script = "shared"`; store `/Users/hayde/IdeaProjects/skill-manager-worktrees/mrc-29/test_graph/build/agentic-cache-volume/mnt/sm-testgraph-5675802871196099174/shared-store`, 2 entries.

| Home | Mode | Decided by | Install scripts run | Wall ms | Free-space delta KiB | Every artifact built |
| --- | --- | --- | --- | --- | --- | --- |
| shared-a | shared | project | 2 | 16416 | 67612 | true |
| shared-b | shared | project | 0 | 15702 | 2232 | true |

Second home, `cache/`: 67114924 measurable bytes, 67108864 backed by the first home, 67108864 by the store, 6060 by neither. The same class under profile full: 67114924 private bytes. The near-zero bound was asserted: true (it applies where a JDK copy shares blocks on this volume). The profile-full homes wrote nothing to the store: true.

## Shared store: uv-tools and npm in mode shared (clause a)

Two more worktree homes, the project layer saying `skill-script`, `uv-tools` and `npm` are `shared`. The second home took both without an install: true (the first home's log shows the installs: true; the second home's names one: false). The uv tool runs from the second home: true; the npm tool: true. Its lock rows carry the project home's install fingerprints: true.

| Class | Entries after first / second home | Second home holds a live reference | Measurable bytes | Backed by first home | Backed by store | Private | Private under profile full |
| --- | --- | --- | --- | --- | --- | --- | --- |
| uv-tools | 1 / 1 | true | 99710 | 95396 | 95396 | 4314 | 8653 |
| npm | 1 / 1 | true | 68237 | 68237 | 68237 | 0 | 68237 |

## Mono-repo build: the second worktree, store shared against private

One target with a 33,554,432 (32.0 MiB) output, runner moon 2.6.8.

| Build | Store mode | Runner said | Real builds | Wall ms | Free-space delta KiB | Store bytes in the checkout |
| --- | --- | --- | --- | --- | --- | --- |
| first | shared | miss | 1 | 3333 | 33016 | 0 |
| second_shared | shared | hit | 0 | 3000 | -280 | 0 |
| second_private | private | miss | 1 | 3204 | 32828 | 33555904 |

Shared minus private, free-space delta of the second worktree's build: -33108 KiB. Provisioning the runner into each second home is separate: 46056 KiB (shared), 46032 KiB (private).

## Units per home (MRC-29)

| Home | Unit dirs | Trees copied | Own object stores | Worktrees | Linked | Apparent bytes | Object-store bytes | Private bytes (probe) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| project | 4 | 4 | 0 | 0 | 0 | 3141 | 0 | null |
| a | 4 | 4 | 0 | 0 | 0 | 3141 | 0 | 0 |
| b | 4 | 4 | 0 | 0 | 0 | 3141 | 0 | 0 |
| mono_root | 1 | 1 | 1 | 0 | 0 | 33794976 | 33653 | null |
| mono_wt_shared | 1 | 0 | 0 | 1 | 0 | 33562362 | 0 | null |
| mono_wt_private | 1 | 0 | 0 | 1 | 0 | 67317442 | 0 | null |

## Method

- **units**: per home, each directory under skills/, plugins/, docs/, harnesses/ and repos/: a symlink is linked; a .git FILE is a worktree of a repo store elsewhere; a .git DIRECTORY is its own object store and a copied tree; no .git is a copied tree. unit_trees_copied = own_object_stores + plain copies. apparent_bytes sums regular-file sizes (never du); private_bytes is the extent probe's units class from the build census (files >= 4096 bytes only), null where the probe was not run. Read after every measuring node, before tear-down; the homes are as the graph left them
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
