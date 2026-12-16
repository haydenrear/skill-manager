# MRC-25 (#513): unit tests cannot reach a real home; one name per record; codex release keeps the operator's lines; a refused subpath sync keeps the edits

Six items (5 and 6 added after MRC-22, #511, merged; this branch merges
`epic/monorepo-cache` at that point). Each was reproduced as a failing test before its fix and seen green
after it. Runner for the touched suites: `jbang RunMrc25.java`;
`jbang RunTests.java` is the full suite.

| item | reproduced | fix | test |
| --- | --- | --- | --- |
| 1. test-harness isolation | yes: 565 of 2112 cases reached the real home (below) | `RealHomeGuard` + per-case scratch home + `TestHarness` overrides | `agent/RealHomeGuardTest` (5 cases) and the whole suite |
| 2. MRC-24-DF-08 | yes: installing a unit named after an installed mono-repo succeeded and replaced the mono-repo's record | refuse that install up front, and refuse the record write as a floor | `MonoRepoInstallTest` "MRC-24-DF-08: ..." (3 cases) |
| 3. MRC-23-DF-10 | yes: both cases red on the old `cutTable` release | `removeCodexDisabled` takes the `enabled` line only; the table header goes only when nothing is left under it | `MarketplaceRegistrationsTest` "MRC-23-DF-10 ..." (2 cases) |
| 4a. MRC-23-DF-11 | yes: the old-record key was gone from `.enablement-overrides.json` after the release | the key stays in the record (still this home's), so the next run reports it again and a re-listing reclaims it | `PluginEnablementsTest` "MRC-23-DF-11 ..." |
| 4b. MRC-23-DF-12 | yes: `.settings-9.json.tmp-*` left beside the target | `Fs.newTempBeside` deletes its file when anything after the create throws | `HomePolicyTest` "MRC-23-DF-12 ..." |
| 5. MRC-22-DF-04 (data loss) | yes: a `SyncGitRefused` receipt fell through to `mirrorOut`, which deleted the unit's new `work.md` | `SubpathSync` copies the checkout over the unit directory only on an OK receipt; any other receipt puts the checkout back and is returned as the git half wrote it (its `--merge` remedy intact) | `SubpathSyncStrandedWorkTest` "MRC-22-DF-04 ..." |
| 6. MRC-22-DF-05 | yes, both tests red with the deciding lines switched off (the old null write; no null-baseline check) | `refreshSourceRecord` reads HEAD with `headHashKnown`; on `Unreadable` (or an unborn HEAD) the record keeps its hash and the reason is returned and logged. `SyncGitPin` refuses a non-fast-forward move when the record has no baseline | `SyncGitPinTest` "MRC-22-DF-05 ..." (2 cases) |

Deferred: [`../../deferred/MRC-25.yaml`](../../deferred/MRC-25.yaml): MRC-25-DF-01
(child processes a test starts are outside the in-JVM guard), MRC-25-DF-02
(`isAuthoredDirty` still reads a null baseline as clean; no git failure writes
one any more, and the destructive consumer refuses it).

Red-before-fix: items 1 to 5 by writing the test first; item 6 by running the
new tests with the fix's deciding lines switched back to the old behaviour.

## 1. No unit test can resolve a real home

**The guard.** `dev.skillmanager.agent.RealHomeGuard` is armed by the system
property `skill-manager.test.home-guard` (set in `RunTests.java`'s and
`RunMrc25.java`'s `JAVA_OPTIONS`, and by `Tests`' static initializer for every
other runner). While armed, every home resolver judges what it produced:
`AgentHomes.userHome()` (both forms), `AgentHomes.resolve` for `HOME`,
`SKILL_MANAGER_HOME`, `CLAUDE_HOME`, `CLAUDE_CONFIG_DIR`, `CODEX_HOME`,
`GEMINI_HOME`, the new `AgentHomes.operatorHome()` (which
`PluginMarketplace.name()` and `SharedStore.defaultRoot()` now use instead of
reading `user.home` themselves). A path under the real user home (`user.home`
or the inherited `HOME`) and outside the scratch root (`java.io.tmpdir`)
throws `RealHomeReached` and is recorded. `Tests.Suite.runAll` fails any case
that recorded a trip, even when the code under test caught the exception. With
the property unset (production) the resolvers are unchanged.

**The harness.** Every case now starts in its own scratch shell
(`Tests.Suite`): `HOME` is a fresh temp directory, installed as a test-only
baseline below the overrides (`AgentHomes.setBaseline`, so a case that calls
`clearOverrides()` falls back to it, never to the operator's home), and
`skillmanager.sharedStore` points at a fresh temp store. Both are put back
after the case. `TestHarness` additionally sets `HOME`, `SKILL_MANAGER_HOME`
(its own root: this is the MRC-24 defect) and a shared store beside its home,
keeps a store a fixture placed first, and restores the overrides it found on
close instead of clearing them.

**How many tests reached a real home.** Full suite with the guard armed and
nothing else changed: **565 of 2112 cases in 77 suites** tripped it (every
one of the 565 failures was a guard trip; 982 resolutions in all, each to the
real user home itself: 902 through `$HOME`, 80 through `user.home` for the
marketplace identity and the shared store). Largest: HomeCloneTest 32,
DamagedHomeIsRepairableTest 30, CacheApplyReportTest 29, MonoRepoInstallTest 25,
MonoRepoBuildTest 24, MonoRepoSyncPublishTest 24, SharedUvNpmStoreTest 22,
CloneCacheProfileTest 16, LazyArtifactHomeTest 15, MigrationSatisfiesTheGateTest 14,
CacheCommandTest 14, SkillScriptSharedStoreTest 14, MonoRepoCacheClassTest 14,
LauncherShimsTest 14, PluginMarketplaceTest 13, MonoRepoDerivedDataTest 13,
CliArtifactMatrixTest 12, HomeCloseOutCleanCommitTest 11, HarnessPluginCliTest 10,
HomeSyncTest 10; 57 further suites with 1 to 9 each. With only the
`TestHarness` change 383 cases still tripped (tests that build their own
`SkillStore`, and harness tests that cleared the overrides mid-case); with the
per-case scratch home 29; the last 28 were the `clearOverrides()` callers and
the launch-env lookups (`AgentHomes.claude(Map)` with no `HOME` in the map),
fixed by the baseline layer. The one remaining guard failure in the log is
the deliberate inner case of `RealHomeGuardTest` ("this inner FAIL is the
expected result").

Tests changed to pass: none outside the four items' own suites; the fixes are
in the harness, the runner and the resolvers.

## 2. MRC-24-DF-08: one name, one record

Decided from the code: a home unit `X` and a mono-repo `X` cannot coexist. Both
are recorded at `installed/X.json` (`UnitStore.file(name)`; the mono-repo's
members are under `installed/X/`), so whichever is recorded second replaces the
other's record. Offering two names cannot help: the second unit has no record
for any name to reach. Reproduced: with mono-repo `acme` installed, installing a
skill `acme` exited 0 and rewrote `installed/acme.json` as a SKILL record,
leaving the checkout and members with no repository record. The other order was
already refused (`MonoRepoInstaller`: "already the name of an installed unit").

Fix: `RejectIfTopLevelInstalled` refuses (exit 1) any unit of the resolved
graph whose name is an installed mono-repo, naming the record and the remedy;
`UnitStore.write` refuses a non-REPO record over a REPO record, under every
installer. Tests: unit-over-repo refused, record bytes, checkout HEAD, members
unchanged, and the writer refusal; repo-over-unit refused, unit record and
directory unchanged, no checkout placed; a hand-placed `skills/acme` beside an
installed mono-repo: `uninstall acme` removes the mono-repo and leaves the
directory byte for byte (`./acme` stays refused, MRC-24 R1's test). Found on
the way: in that hand-placed state `sync` writes a `kind = "repo"` row into
`units.lock.toml` (it reads the mono-repo's record for the listed directory),
which the lock reader refuses: another reason the state is refused at install.

## Data-loss check

| path | removed or overwritten | proof before it | test where it fails and nothing changes |
| --- | --- | --- | --- |
| codex release (`removeCodexDisabled`) | the `enabled` line; the table header only when nothing else is under it | the key is this home's (record) and its prior was absent; other lines and sub-tables are counted | DF-10 cases: operator's comment, key and sub-table kept |
| `UnitStore.write` | `installed/<name>.json` | the existing record is not a mono-repo's | DF-08 "a unit is never installed..." (record bytes unchanged) |
| install of a unit | `skills/<name>`, its record | no installed mono-repo of that name | same case: no directory placed |
| `Fs.newTempBeside` failure | its own temp file | it created that file in this call | DF-12 case |
| DF-11 release | nothing new is deleted; a key is kept in the record | — | DF-11 case |
| `SubpathSync` `mirrorOut` | the unit directory (rewritten from the checkout) | the git half answered OK: the checkout holds the unit's content | DF-04 case: refused sync, new and edited files intact |
| `SubpathSync` refusal path | the checkout's working tree (`resetHard` to the HEAD before the sync) | the unit directory still holds the edits (mirrored in from it); the stash is not dropped | same case |
| `SyncGitPin` `resetHard` | local commits past the baseline | a recorded baseline equal to HEAD, or the pin containing HEAD; a null baseline now refuses | DF-05 null-baseline case: HEAD and file intact |
| `refreshSourceRecord` | the record's `gitHash` | HEAD read with `headHashKnown`; unreadable keeps the old hash | DF-05 unreadable case |

## Review of #514 (attempt ix7mmmdi: R1-R3)

| finding | red test | fix |
| --- | --- | --- |
| R1: each case's `sm-case-*` scratch (about 2,100 per full run) was never deleted | `RealHomeGuardTest` "a passing case's scratch is deleted, read-only entries included; a link out of it is not followed" (red with the delete switched off) | `Tests.deleteScratch`: only an `sm-case-*` directory directly under `java.io.tmpdir`, resolved; each directory made writable first; links removed as links, never followed; nothing outside it touched. A failed case keeps its scratch and prints `[SCRATCH KEPT] <path>` (pinned by "a failing case's scratch is kept, and its path printed") |
| R2: an `installed/<name>.json` that cannot be parsed read as absent, so the DF-08 guard let a unit replace a mono-repo's record | `MonoRepoInstallTest` "review R2: ..." (red: the install exited 0 over a record cut short) | `UnitStore.readKnown` (an existing, unreadable record is an `IOException`, "cannot be read"); used by the record writer's guard and by the install check. `read()` is unchanged for every other caller |
| R3: the no-baseline pin refusal said "re-run with --merge", which a pinned sync never reads | `SyncGitPinTest` "review R3: ..." (red on the old wording) | the refusal names `skill-manager sync <unit>` without a pin (after pushing or dropping any local commits); the test runs that remedy, sees a baseline recorded, and the pinned sync then lands on the pin |

Data loss: R1 deletes only a directory the case created, checked by its real
path and prefix, and never follows a link out of it; R2 refuses where it used
to overwrite.

## Validation

- Unit: `jbang RunTests.java` ALL PASSED with the guard armed, after the merge
  of MRC-22 and items 5 and 6 (2145 cases passed; the one printed `[FAIL]` is
  `RealHomeGuardTest`'s deliberate inner case). No `CLAUDE_HOME`,
  `CLAUDE_CONFIG_DIR`, `GEMINI_HOME` or `SKILL_MANAGER_HOME` exported.
- `scripts/model_currency.py --check`: 0 of 30 command families (0 of 96
  command paths) uncatalogued; 187 of 187 configurations as declared.
- Graphs, local, one at a time under the host lock, on the merged tree:

| graph | result | run id |
| --- | --- | --- |
| mono-repo | PASSED | 20261211-015033 |
| session-hooks | PASSED | 20261211-015406 |
| home-integrity | PASSED | 20261211-015533 |
| smoke | PASSED | 20261211-015822 |
| home-clone (CI-touched; its node's `//SOURCES` lacked `RealHomeGuard.java`, fixed) | PASSED | 20261211-020239 |

- CI on the PR: see the PR's checks. "Lint release signal for rebase merge" is
  red because every commit subject carries the `MRC-25:` prefix, as on #505,
  #510 and #512.

## Temp homes left

Graph temp homes under `$TMPDIR/sm-testgraph-*` (and `sm-testgraph-mono-*`)
from these runs were left in place, not deleted.
