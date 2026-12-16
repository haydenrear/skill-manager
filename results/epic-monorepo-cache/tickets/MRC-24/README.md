# MRC-24 (#509): records tell the truth; remaining refusals and test-harness defects

PR: skill-manager #510 (base `epic/monorepo-cache`); plugin half:
tla-spec-dev-plugin #315 (base `epic/monorepo-cache`).

Each item was reproduced as a failing test before its fix, and seen green after.

| item | test seen red, then green | fix |
| --- | --- | --- |
| MAN2-7 | `MonoRepoCacheClassTest` "MAN2-7: a link whose parent home is gone…" (red: describe `apply_needed` held repos, apply had no step) | `ReposShape.applyNeeded(store, held)` requires a parent home, as `cache apply` does; describe notes why |
| MAN2-10 | `CacheApplyReportTest` "MAN2-10: after the shared store moves…" (red: `entry_present: false`) | `SharedStore.locate`: recorded store, then the configured one; report and apply proofs use it |
| MAN2-6 | `MonoRepoInstallTest` "MAN2-6: …" (red: the offered bare name was itself ambiguous) | `./<unit>` names the unit installed alone; offered by the refusal; accepted by sync, uninstall, remove |
| MAN2-8, 9, 16 | plugin `test_status.py`, `test_monorepo.py` (5 new cases) | plugin #315: seven-class cache line; parent from `home.provenance.json`; runner read from disk, remedy `repo derive` |
| MAN2-13 | `CacheApplyReportTest` lazy case (step text and `home clone --help`, the latter seen red against the old HomeCommand) | wording |
| MAN2-14 | — | deferred (MRC-24-DF-07): the first rewording was untrue against the code (review R2); doc restored |
| #484-2 | `CacheCommandTest` "review #484-2" | `cacheModes` names the class with an `error` |
| #484-3 | `CacheCommandTest` "review #484-3" | `cache set`/`profile` call `HomePolicy.requireLive` |
| #484-5 | `CacheResolverTest` "review #484-5" | an unreachable home link yields to `lazy_artifacts` |
| #484-6 | `CacheDescriptionTest` "directory mistakes" | `[[cache.dir]] path` naming the manifest's own directory refused |
| #483-2 | `SubpathInstallTest` "review #483-2" | root-coordinate fallback refuses when the checkout holds a root unit |
| #503-1..4 | `selftest.sh` (error row per scenario; backup-copy fail row) | see commit 38a3e6fb |
| #497-3 | `model_currency.py --self-test` (3 failures on the old code) | `bounded` marker, `pass_bounded` count |
| #482-2, #482-4 | agentic-cache graph (asserted; not seen red: a failing `gateway down` was not staged) | measured volume kind; `the_gateway_was_stopped` |

Deferred (with reasons): [`../../deferred/MRC-24.yaml`](../../deferred/MRC-24.yaml):
MAN2-5 (in `GitOps.commitPaths`, MRC-22's file), MAN2-11, 12, 15, 17, and the
product half of MAN2-16.

## Review of #510 (three findings, all verified)

| finding | verified by | fix |
| --- | --- | --- |
| R1: `./X` became `X` and uninstall/remove/sync acted on a mono-repo `X` | `MonoRepoInstallTest` "review of #510 R1" red: `uninstall ./acme` exited 0 having removed the mono-repo | `UnitLocator.ownRefusal`: `./X` is refused while a mono-repo `X` is installed (they share `installed/X.json`) |
| R2: the sync doc said unpushed commits merge without `--merge` | code read: `SyncGitHandler` refuses unless the target is strictly ahead | doc restored; MAN2-14 deferred for a reproduction |
| R3: `--check` met its target on a bounded pass | `model_currency.py --self-test` red (2 failures) | new expectation `pass-bounded[:Name]`; `pass` is not met by a bounded run; `MC_program_promotion.cfg` declared `pass-bounded:PromotionBound` (TLC re-run: as declared) |

## Validation

- `jbang RunTests.java`: ALL PASSED (local, `SKILL_MANAGER_SHARED_STORE` at a
  scratch dir). `jbang RunMrc24.java` runs the touched suites.
- Plugin skt pytest: 706 passed, 3 skipped.
- `specs/evals/harness/mono-repo/selftest.sh` (with the epic plugin's skt):
  "every right ending passed and every wrong ending failed", exit 0.
- `scripts/model_currency.py --check`: 0 of 30 command families (0 of 96 paths)
  uncatalogued; 187 of 187 configurations, 1 pass under a bound.
- Graphs (local, one at a time under the host lock):

| graph | result | run id |
| --- | --- | --- |
| mono-repo | PASSED | 20261210-231916 |
| home-clone | PASSED | 20261210-232242 |
| artifact-dag | PASSED | 20261210-232441 |
| agentic-cache (6 GiB dedicated volume) | PASSED; `the_gateway_was_stopped`, root deleted | 20261210-233258 |
| mono-repo (after review fixes) | PASSED | 20261210-234805 |

After the review fixes `jbang RunTests.java` is ALL PASSED again.

- CI on #510: unit tests, agentic-cache, doc-smoke and pytest green.
  "Lint release signal for rebase merge" is red because every commit subject
  carries the `MRC-24:` prefix the ticket requires, as on #505.
- Plugin #315: GitGuardian green; DCO red (no `Signed-off-by`), as on #313.

## Temp homes left

Four graph temp homes, `$TMPDIR/sm-testgraph-{2667966950306810993,
3379077546777470902, 6559980017892113607, 6996146668163910006, 5026659388558237405}`, were left in place.
