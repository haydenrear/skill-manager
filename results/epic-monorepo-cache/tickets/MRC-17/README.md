# MRC-17: the review's findings, confirmed and fixed (#496)

The independent review of the epic's nine pull requests
(`results/epic-monorepo-cache/review/pr-<n>.review.json`) made 43 findings by
reading diffs. Each was treated as a hypothesis: read the code on the current
tree, write a unit test that fails if the finding is true, then fix the product
and keep the test, or keep the test as a pin and say why the finding does not
hold.

| verdict | count |
| --- | --- |
| confirmed-fixed | 37 |
| refuted (pin kept) | 2 |
| already-fixed (by MRC-11) | 1 |
| deferred | 3 |

Deferred findings and what the fixes left open:
`results/epic-monorepo-cache/deferred/MRC-17.yaml`.

## Commits

| commit | what |
| --- | --- |
| `9206e9fe` | tier 1: cache apply, shared-store materialize, mono-repo removal, npm sharing |
| `5a919320` | pr-485 #1 |
| `943ebe1a` | tier 3 graph nodes; the uv-tools measurement additions |
| `afbf379f` | clone, repair, skill-script (pr-485 #2/#3, pr-486 #4/#5, pr-492 #1, pr-494 #1/#3) |
| `db7c2dae` | build runner and derived data (pr-490 #1-#6, pr-492 #2/#4) |
| `1c38677c` | a pruned tree takes its install record with it (found by `artifact-dag`) |
| `666b92cd` | mono-repo records (pr-487 #2/#3, pr-489 #3/#5/#7/#8) |
| `ae1f7f9e` | the derived-data excuse also covers the shared store (found by `mono-repo`) |
| `6495cd37`, `f6903ab1` | docs |

## The 43 findings

Test classes are under `src/test/java/dev/skillmanager/`. Every test title
starts `MRC-17`; the table gives the rest. "red before" means the test was run
against the tree without the fix and failed; "seam" means the test needs an
API the fix adds, so it could not be run before.

| review | # | verdict | pinning test | commit |
| --- | --- | --- | --- | --- |
| pr-485 | 1 | confirmed-fixed, red before | `cli/installer/CliPinTest`: a deferred class does not let a moved pin be recorded over the old install | `5a919320` |
| pr-485 | 2 | confirmed-fixed, red before | `store/CloneCacheProfileTest`: an UNDECLARED link at a class tree of the source is reported by the clone, not dropped | `afbf379f` |
| pr-485 | 3 | confirmed-fixed, red before | `commands/CacheCommandTest`: home clone --cache-profile cheap is refused for a copy at the operator root | `afbf379f` |
| pr-486 | 1 | confirmed-fixed, seam | `store/SharedStoreTest`: a swap that fails on the second output puts the first back | `9206e9fe` |
| pr-486 | 2 | confirmed-fixed, red before | `store/SharedStoreTest`: re-anchoring rewrites the building home's path, not a sibling directory that starts with it | `9206e9fe` |
| pr-486 | 3 | already-fixed: MRC-11's `scanLarge` refuses a text file over the limit that names an anchor | existing `SharedStoreTest`: "a text file too large to rewrite that names the build directory is refused" | (MRC-11) |
| pr-486 | 4 | confirmed-fixed, red before | `cli/installer/SkillScriptSharedStoreTest`: a private re-run that FAILS over a materialized tree leaves no claim on the store entry | `afbf379f` |
| pr-486 | 5 | confirmed-fixed, red before | `cli/installer/SkillScriptSharedStoreTest`: a script that leaves *.egg-info in the unit does not change the entry's key | `afbf379f` |
| pr-486 | 6 | confirmed-fixed, red before | `store/SharedStoreTest`: content at an output path that this home did not materialize is kept aside, not destroyed; a tree an install recorded, a link, and an equal file are replaced without a kept copy | `9206e9fe` |
| pr-487 | 1 | confirmed-fixed, red before | `monorepo/MonoRepoSyncPublishTest`: the store-removal effect never deletes a mono-repo's checkout | `9206e9fe` |
| pr-487 | 2 | confirmed-fixed, red before | `monorepo/MonoRepoInstallTest`: a member plugin that does not hold its flat name is not registered with a harness under it | `666b92cd` |
| pr-487 | 3 | confirmed-fixed for a rolled-back install, red before; the kept partial result is DEF-MRC17-004 | `monorepo/MonoRepoInstallTest`: a member install that fails and is rolled back leaves no record, no checkout and no git worktree | `666b92cd` |
| pr-488 | 1 | refuted, live: npm nests dependencies under the package and a second home ran both tools with no install (`live-npm.txt`). Hardened: an install that does place a sibling is not shared | `cli/installer/SharedUvNpmStoreTest`: three `MRC-17 npm shared` / `MRC-17 cache apply` cases | `9206e9fe` |
| pr-488 | 2 | deferred (DEF-MRC17-001): what a shared build may read is a design decision | existing `SharedUvNpmStoreTest` "tools shared: ..." reproduces it | - |
| pr-489 | 1 | confirmed-fixed, red before | `monorepo/MonoRepoSyncPublishTest`: a checkout that is not a readable git repository is refused, not deleted | `9206e9fe` |
| pr-489 | 2 | confirmed-fixed, red before | `monorepo/MonoRepoSyncPublishTest`: an ignored file somebody wrote keeps the worktree and the clone; generated output does not; --force deletes and names it | `9206e9fe` |
| pr-489 | 3 | confirmed-fixed, red before | `monorepo/MonoRepoSyncPublishTest`: a member that cannot leave the lock stops the removal; a checkout that cannot be deleted after its members left leaves the lock agreeing with the records; sync does not drop the record of a leaving member it could not unproject | `666b92cd` |
| pr-489 | 4 | deferred (DEF-MRC17-002), today's behaviour pinned | `monorepo/MonoRepoSyncPublishTest`: pin: home sync into a PROJECT checkout refuses a dirty tree and merges onto the developer's branch when it is clean | `666b92cd` |
| pr-489 | 5 | confirmed-fixed, red before | `monorepo/MonoRepoInstallTest`: the primary clone is not removed while a home that is in no registry links to it | `666b92cd` |
| pr-489 | 6 | deferred (DEF-MRC17-003): needs a new sync target kind | - | - |
| pr-489 | 7 | confirmed-fixed, red before | `monorepo/MonoRepoSyncPublishTest`: a rejected push says the commit is kept and unpublished, and publishing again pushes that one commit | `666b92cd` |
| pr-489 | 8 | confirmed-fixed, red before | `monorepo/MonoRepoSyncPublishTest`: repo show reports records that name another commit than the checkout, with the command | `666b92cd` |
| pr-490 | 1 | confirmed-fixed, red before | `monorepo/MonoRepoBuildTest`: repo provision --cache link is refused in a home with no parent, and writes nothing | `db7c2dae` |
| pr-490 | 2 | confirmed-fixed, red before | `monorepo/MonoRepoBuildTest`: --fix adds a setting at the indent of the keys beside it; --fix on a file it cannot edit safely changes nothing and says what to add | `db7c2dae` |
| pr-490 | 3 | confirmed-fixed, red before | `monorepo/MonoRepoBuildTest`: two mono-repos pinning different runner versions keep one record each; a shared row an older version wrote is read | `db7c2dae` |
| pr-490 | 4 | confirmed-fixed, seam | `monorepo/MonoRepoBuildTest`: a failed or rolled-back build program runs no runner step | `db7c2dae` |
| pr-490 | 5 | confirmed-fixed, red before | `monorepo/MonoRepoBuildTest`: placing the store keeps a checkout entry that differs from the store's copy | `db7c2dae` |
| pr-490 | 6 | confirmed-fixed, red before (5 spawns where 1; `repo show` back in 20 s) | `monorepo/MonoRepoBuildTest`: the target list is kept by commit, runner config and pin; a runner that hangs holds no read and no checkout move | `db7c2dae` |
| pr-490 | 7 | confirmed-fixed (graph node) | `mono.repo.build.*` and `agentic.cache.mono.repo.build` fail as NOT RUN unless `MONO_REPO_BUILD_OFFLINE_OK=1` | `943ebe1a` |
| pr-491 | 1 | confirmed-fixed, red before | `policy/CacheApplyReportTest`: -> link refused: the parent's tree differs and the lock's inputs are unchanged; a tree nothing recorded at install is not provably reproducible; bytecode written since the install is not a change | `9206e9fe` |
| pr-491 | 2 | confirmed-fixed, red before | `policy/CacheApplyReportTest`: -> none, lazy and link refused: a file added inside a claimed tree | `9206e9fe` |
| pr-491 | 3 | confirmed-fixed, red before | `policy/CacheApplyReportTest`: private -> shared: a locally modified tree is kept private, never published | `9206e9fe` |
| pr-491 | 4 | confirmed-fixed, red before | `policy/CacheApplyReportTest`: a materialized copy of an older entry is reported, not called in sync | `9206e9fe` |
| pr-491 | 5 | confirmed-fixed, seam | `policy/CacheApplyReportTest`: old trees that cannot be discarded do not undo or misreport an applied class | `9206e9fe` |
| pr-491 | 6 | refuted: the READ row means "does not scaffold"; apply itself requires a home, a live policy and the home lock | `policy/CacheApplyReportTest`: cache apply is no scaffolder; it refuses a non-home and a frozen home, writing nothing | `9206e9fe` |
| pr-492 | 1 | confirmed-fixed, red before | `monorepo/MonoRepoDerivedDataTest`: home verify excuses only the mention of the parent's clone | `afbf379f` |
| pr-492 | 2 | confirmed-fixed, red before (with pr-490 #6) | `monorepo/MonoRepoBuildTest`: the two target-list tests above | `db7c2dae` |
| pr-492 | 3 | confirmed-fixed (graph node) | `mono.repo.skt.status`: checks start false; new assertion `skt_status_was_run_against_this_home` | `943ebe1a` |
| pr-492 | 4 | confirmed-fixed, red before | `monorepo/MonoRepoDerivedDataTest`: [agent] paths that are links out of the checkout are a problem and are not shown | `db7c2dae` |
| pr-494 | 1 | confirmed-fixed, red before | `store/DamagedHomeIsRepairableTest`: a mono-repo member's projection record that outlived the member is reported, and --fix removes only it | `afbf379f` |
| pr-494 | 2 | confirmed-fixed (graph support) | `MonoRepoSupport.guardedAgentRoot` refuses a home under the operator's home directory itself | `943ebe1a` |
| pr-494 | 3 | confirmed-fixed, seam | `store/HomeCloneTest`: a ledger directory that cannot be listed is named, never skipped in silence | `afbf379f` |
| pr-494 | 4 | confirmed-fixed (graph node) | `mono.repo.installed`: the not_a_home control also requires that the home holds no `installed/`, `repos/` or `units.lock.toml` | `943ebe1a` |

Red-before evidence for tier 1 is in `tier1-red-on-base.txt`. pr-485 #1 before
the fix: `[FAIL] MRC-17: a deferred class does not let a moved pin be recorded
over the old install: a moved pin in a deferred class returned normally`.

## The data-loss findings, and what each fix does

- **pr-491 #1/#2/#3, `cache apply`.** A matching lock fingerprint proves the
  install's inputs are unchanged, not the tree. Every install and
  materialization now records the tree file by file
  (`cache/tree-records/`). A tree is removed, or published to the shared
  store, only when it is identical to the parent's, an unchanged copy of a
  store entry, or file for file what its install recorded. No record: refused
  with the reason. `__pycache__`, `*.pyc`, `*.pyo` are excluded.
- **pr-488 #1, shared npm.** Refuted by a live run (below). An install that
  does place a package beside the declared one is now installed privately
  rather than shared without it, and `cache apply` treats a sibling the
  recorded install placed as that install's (the MRC-11 caveat).
- **pr-487 #1, pr-489 #1/#2, mono-repo removal.** One custody decision for
  every removal path. The store-removal effect refuses a mono-repo. A checkout
  git cannot read is never deleted. Ignored files that are not generated
  output refuse the removal; `repo release --force` deletes them and names
  each one.
- **pr-486 #1/#6/#2, materialize.** Outputs are moved aside, the new ones
  moved in, and everything restored if any move fails. Content no record owns
  is kept as `.<name>.kept-<time>`. Text re-anchoring requires a path
  boundary. (#3 was already fixed.)
- **pr-489 #5.** A linking home is noted in the clone's `.git`, so the primary
  is not removed under it.
- **pr-490 #5.** A checkout store entry that differs from the shared store's
  copy is kept, not discarded on a name match.

## Live: an npm package with dependencies, shared

`live-npm.txt`. Real npm, scratch homes, scratch shared store,
`@moonrepo/cli@2.6.8` and `rimraf@5.0.5` (41 dependencies). `npm install -g`
nests dependencies under `lib/node_modules/<pkg>/node_modules`, so the entry
holds them. The second home materialized both entries with no install:
`moon --version` printed `moon 2.6.8`, exit 0; `rimraf --help` printed
`rimraf version 5.0.5`, exit 0. A `cache apply` dry run from `npm = shared` to
`none` planned `remove-tree` for both as unchanged copies of store entries,
with nothing unattributed.

## Additions from the uv-tools measurement

- `agentic.cache.shared.uv.npm` probes the second home's bytes before any run
  of the tool, as the home it is compared with is probed
  (`cost_probed_before_any_tool_run: true`; schema unchanged).
- `SharedUvTool.verify` runs `python -B` with `PYTHONDONTWRITEBYTECODE=1`.
- `repairRecords` already wrote a `RECORD` only when one of its rows changed.
  The rows that change are the entry scripts' (their `#!` line is rewritten),
  so those files are rewritten by necessity. Pinned in
  `SharedUvNpmStoreTest`, and `docs/shared-store.md` says a rewritten file is
  the home's own.

## Validation

All of it on head `ae1f7f9e`, with `SKILL_MANAGER_HOME` unset,
`GRADLE_OPTS=-Dorg.gradle.daemon=false` and
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`.

**Unit tests.** `jbang RunTests.java`: 2050 passed, 0 failed, 190 test
classes, `ALL PASSED`.

**Graphs.** One at a time through `python3 test_graph/run-graphs.py --only
<graph>`; each verdict is read from that invocation's sweep ledger.

| graph | verdict | seconds | sweep | report |
| --- | --- | --- | --- | --- |
| `home-clone` | PASSED | 351.9 | `20261208-153137` | `20261208-153154` |
| `mono-repo` | PASSED | 420.1 | `20261208-153744` | `20261208-153759` |
| `agentic-cache` | PASSED | 536.1 | `20261208-154504` | `20261208-154518` |
| `artifact-dag` | PASSED | 211.9 | `20261208-155951` | `20261208-160003` |
| `cli-pin` | PASSED | 12.8 | `20261208-031445` | `20261208-031452` |
| `honest-pins` | PASSED | 125.9 | `20261208-031503` | `20261208-031518` |
| `home-sync` | PASSED | 254.1 | `20261208-031715` | `20261208-031739` |
| `source-tracking` | PASSED | 78.8 | `20261208-032137` | `20261208-032152` |

`agentic-cache` ran on a dedicated 6 GiB volume
(`AGENTIC_CACHE_VOLUME_SIZE=6g test_graph/sources/agentic-cache/volume.sh
create`, released afterwards); its reading says `Measuring volume: dedicated`.

Two reds on the way, both fixed on the side that was wrong:

- `artifact-dag` failed first because a pruned tree kept its install record.
  Product fix, `1c38677c`.
- `mono-repo` failed at `mono.repo.worktree.home` (sweep `20261208-030934`):
  where the shared store stands inside the source home's directory, the
  runner store that the derived file names there was read as a leak of the
  source home, and `home clone` refused. Product fix, `ae1f7f9e`: the store
  belongs to no home, so a mention of it is not that home's state.

A later `mono-repo` attempt (sweep `20261208-033423`) is no verdict on the
code: the host volume filled (`No space left on device`) after fifteen nodes
had passed, and the sweep ledger could not be written.

**uv-tools, like for like.** From `agentic.cache.shared.uv.npm` in the
`agentic-cache` run above, both homes probed before any run of the tool
(`cost_probed_before_any_tool_run: true`):

| class | entries after first / second home | measurable bytes | backed by the store | private, shared | private, profile full |
| --- | --- | --- | --- | --- | --- |
| uv-tools | 1 / 1 | 99,710 | 95,396 | 4,314 | 8,653 |
| npm | 1 / 1 | 68,237 | 68,237 | 0 | 68,237 |

The second home took both entries with no install, and both tools ran from
it. For uv-tools, sharing leaves 4,314 private bytes where a private install
leaves 8,653. Files a home rewrites are its own (see "Additions from the
uv-tools measurement"). The defaults are unchanged: a class is shared only
where the project says so.
