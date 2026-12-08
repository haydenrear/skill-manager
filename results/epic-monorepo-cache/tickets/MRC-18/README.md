# MRC-18 evidence

Ticket MRC-18 (#500) of epic `monorepo-cache` (#463), branch
`feature/mrc-18-ci-and-final-sweep`, PR #501: the four unit cases that failed
on the ubuntu runner and passed on macOS, the graph jobs' plan-time failure,
and one full reading of the graphs on the final tree.

The tree is `origin/epic/monorepo-cache` at `6d548230` (17 tickets merged)
plus this ticket's two commits; every graph below ran on `767a869c`. The
home's plugin checkout is `tla-spec-dev` at the tip of the plugin's
`epic/monorepo-cache`. The worktree is written `<worktree>` in the files here.

## Part 1: the unit suite on the ubuntu runner

Failing run: epic PR #499, run `48101470529`, 4 failed. Green run, on this
branch: https://github.com/haydenrear/skill-manager/actions/runs/48105488369
(`skill-manager unit tests (RunTests.java + spec models)` pass, 3m7s).
Locally on `767a869c`, with a scratch `SKILL_MANAGER_SHARED_STORE` and no
agent-home variable exported: ALL PASSED, 190 suites, 2,050 cases.

| # | Case | Cause | Side | Fix |
| --- | --- | --- | --- | --- |
| 1 | `SharedUvNpmStoreTest`, "refusal: a compiled file naming the build directory, or a text file too big to rewrite" | `SharedToolTree.requireRelocatable` threw at the first offending file the directory walk reached. The case's last step excuses no file, so its tree has two offenders (`cached.pyc`, compiled; `big.txt`, over the rewrite limit). APFS reached `big.txt` first, ext4 `cached.pyc`, and the case asserted the size reason. | product and test | The walk now finishes, and the refusal names every offender in path order (five, then "and N more file(s) like these"). The case asserts the size reason with `.pyc` excused, then both reasons and their order, then the count. |
| 2 | `MonoRepoSyncPublishTest`, "publish: source and two members go out as exactly ONE commit, staged by path" | The case asked the bare remote for `skill/T-1-acme`. `UnitPublisher.branchFor` slugs the ticket, so the branch pushed is `skill/t-1-acme`. On a case-insensitive disk git resolves the mixed-case name by opening the loose ref file; on a case-sensitive one it does not. The publish was the same on both. | test | Asks for `refs/heads/skill/t-1-acme`, and asserts the branch name as `git for-each-ref` lists it. |
| 3 | same suite, "unit publish <repo>/<unit> is the same one-commit publish; nothing to publish says so" | The same, `skill/T-2-acme`. | test | `refs/heads/skill/t-2-acme`. |
| 4 | same suite, "MRC-17: a rejected push says the commit is kept and unpublished, and publishing again pushes that one commit" | The same, `skill/T-19-acme`. The rejected push in this case reaches the bare remote's hook, which is what ruled out a wrong remote. | test | `refs/heads/skill/t-19-acme`. |

Reproduction of 2 to 4 without a Linux host: the two suites run with
`java.io.tmpdir` and the shared store on a case-sensitive APFS image
(`hdiutil create -fs "Case-sensitive APFS"`). Before the fix: the same three
cases fail with the runner's message (`git rev-parse skill/T-1-acme: fatal:
ambiguous argument`), 21 passed and 3 failed. After: 24 passed. Case 1 does
not reproduce there (APFS walks in the same order either way); it is decided
by the code, which no longer has an order to depend on, and by the runner.

### The graph jobs (DEF-EPIC-001)

Every graph job of every ticket PR in this epic failed at
`:validationPlanGraph` with `describe failed for
monitoring_cluster_assert_ready.py (exit=1)`. Cause: the graph jobs provision
the public `test-graph` repository at a pinned commit (`TG_SHA`,
`b0e35fdf`). Its Python SDK depends on `tracing-skill-observability` with no
upper bound on opentelemetry, and that package imports `LoggingHandler` from
`opentelemetry.sdk._logs`, which opentelemetry 1.46 removed. `uv run`
resolves the newest release, so the first Python node Gradle describes exits
1. The plugin's copy of the SDK has the bound (plugin #300); no branch of the
public repository does. It is the same upstream release as DEF-MRC16-001.

Fix in this repository: the provisioning step in `.github/workflows/ci.yml`
adds the plugin's three bounds (`<1.46`) to the pinned checkout's
`pyproject.toml`, says so, and does nothing once the pin carries them. On the
green run above `test-graph: doc-smoke` passed (6m6s) and `graphs executed`
passed; only `doc-smoke` was selected, so that is the one graph read on a
runner. The lasting fix is upstream: DEF-MRC18-002.

`Lint PR title` fails on this PR as on every ticket PR of the epic: the
`MRC-n:` title has no release type. Not changed here.

## Part 2: the graphs on the final tree

Every graph ran from the worktree root with `SKILL_MANAGER_HOME` unset,
`GRADLE_OPTS=-Dorg.gradle.daemon=false` and
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`, one invocation at a
time. Verdicts are read from each invocation's sweep ledger.

| File | Command | Ledger |
| --- | --- | --- |
| `final-sweep-default.txt` | `python3 test_graph/run-graphs.py` | sweep `20261208-162843`: selected 29, executed 29, passed 26, failed 2, errored 1, not run 0 |
| `rerun-ticket-lifecycle.txt` | `--only ticket-lifecycle` | sweep `20261208-180010`: selected 1, executed 1, passed 1 |
| (not kept) | `--only agentic-cache`, dedicated 6 GiB volume, first attempt | sweep `20261208-173935`: selected 1, executed 1, errored 1 |
| `final-sweep-agentic.txt` | `--only agentic-cache`, a fresh dedicated 6 GiB volume | sweep `20261208-180634`: selected 1, executed 1, passed 1 |
| `final-sweep-session-hooks.txt` | `--only session-hooks` | sweep `20261208-175853`: selected 1, executed 1, passed 1 |

Per graph, default sweep. PASSED (26): smoke, source-tracking,
git-latest-source-tracking, plugin-smoke, harness-smoke, doc-smoke,
project-manifest, project-resolve, project-smoke, spec-conformance,
project-child-home, home-clone, home-tripwire, checkout-home, home-sync,
project-env, project-libs, project-profiles, artifact-dag, onboarding,
home-integrity, home-verdicts, sync-settles, cli-pin, honest-pins, mono-repo.
`hyper-experiments` and `cheap-checks` are opt-in and were not run.

| Graph | Default sweep | After | Cause |
| --- | --- | --- | --- |
| onboard | FAILED | not rerun | environment, DEF-MRC16-001, still the only cause: `onboard.completed` is the one red node (`onboard exited 1`), on deploy-helm's `computeq` install failing `ImportError: cannot import name 'LoggingHandler' from 'opentelemetry.sdk._logs'`. The nodes after it were skipped. |
| ticket-lifecycle | FAILED | PASSED (`20261208-180010`) | environment: `ticket.lifecycle.global.home.untouched` read two files under the real `.claude/skills/synced/<session>/` with a new modification time and the same size. That is this agent session's own skill sync, not a write by the graph. All 11 nodes before it passed, and the rerun is green. |
| agentic-cache | ERRORED (host volume) | ERRORED once (`20261208-173935`), then PASSED (`20261208-180634`), both on a dedicated volume | environment, with a product gap: `agentic.cache.mono.repo.build` timed out at 900 s in `repo provision`, whose log ends at `pm: downloading node@22.9.0 from https://nodejs.org/...`. The same download succeeded earlier in each of those runs, in the mono-repo graph, by hand in a scratch home, and in the third attempt. The download has no timeout, so a stalled connection is held until the node's own limit: DEF-MRC18-001. The 10 nodes before it passed in both errored runs. |

So on the final tree: 28 of the 29 default graphs have a green run, `onboard`
is red for a cause outside this repository, and session-hooks is green. No
node and no product code was changed for Part 2.

Each run's temp homes were deleted after it, and the volume released.

## The agentic-cache reading

`agentic-cache-reading.json` and `agentic-cache-reading.md` are the
`agentic-cache-reading/v1` documents `agentic.cache.reading.recorded` wrote in
run `20261208-180649` (commit `767a869c`). Dedicated volume; largest idle
spread in any window 0 KiB; a known 32,768 KiB write read as 32,776 KiB;
one-minute load average 21 to 29. The graph asserts no cost threshold; these
are readings.

| Cost of standing up a worktree home from the project home | Free space | Wall time |
| --- | --- | --- |
| Default clone, every artifact built: home A | 68,044 KiB | 18.9 s |
| Default clone, every artifact built: home B | 67,972 KiB | 18.9 s |
| First home, project layer `skill-script = "shared"` (shared-a; it fills the store) | 68,092 KiB | 12.9 s |
| Second home under that description (shared-b) | 2,428 KiB | 12.8 s |
| Create under profile `cheap` | 184 KiB | 12.0 s |

- Second home under shared, skill-script: 0 install scripts run; of
  67,114,924 measurable bytes in its `cache/`, 67,108,864 are backed by the
  store and 6,060 by nothing. The same class under profile `full`: 67,114,924
  private bytes.
- Second home under shared, uv-tools: 4,315 private bytes of 99,711
  measurable (8,654 under `full`). npm: 0 private bytes of 68,237 (68,237
  under `full`). It took both without an install.
- Profile `cheap`: 184 KiB and 12.0 s against the full home's 68,040 KiB and
  16.9 s for the create step; every declared artifact resolves with nothing
  built, and a write through a link is refused.
- `cache apply` on an existing built home: skill-script private bytes
  67,117,056 as `full`, 0 after `cheap`, 0 after shared.
- Cache description: 5 layers exercised, 5 deciding as declared.

| Mono-repo build of one 32 MiB target (moon 2.6.8) | Runner said | Real builds | Free space | Wall time | Store bytes in the checkout |
| --- | --- | --- | --- | --- | --- |
| first home, store shared | miss | 1 | 33,016 KiB | 2.6 s | 0 |
| second worktree, store shared | hit | 0 | 24 KiB | 2.5 s | 0 |
| second worktree, store private | miss | 1 | 33,016 KiB | 2.7 s | 33,555,905 |

Shared minus private for the second worktree's build: -32,992 KiB.
Provisioning the runner into each second home is a separate 46,136 KiB either
way.

## session-hooks

Run `20261208-175901`, 4 nodes, all passed.

| Reading | root | project | worktree |
| --- | --- | --- | --- |
| SessionStart `skt` hook registrations, claude (before refresh) | 1 (1) | 1 (2) | 1 (2) |
| SessionStart `skt` hook registrations, codex (before refresh) | 1 (1) | 1 (2) | 1 (2) |
| Stale enablements (before refresh) | 0 (2) | 0 (4) | 0 (4) |
| Stale hook states | 0 | 0 | 0 |
| SessionStart hook loads run | 1 | 1 | 1 |
| Duplicate hook-load stdout bytes | 0 | 0 | 0 |
| Hook status names the owning home | 1 | 1 | 1 |

## Not done

- `onboard` is still red (DEF-MRC16-001); not fixed here, as instructed.
- The download with no timeout is recorded, not fixed (DEF-MRC18-001): no
  stack of the stalled process was captured, since the third run did not stall.
- The opentelemetry bound is not upstream in `test-graph` (DEF-MRC18-002).
- Only `doc-smoke` ran on a runner; the other graph jobs have not been read
  there since the bound was added.
