# MRC-23: close-out, sweep and plugin enablement keep what the operator made (#508)

Nine findings: MAN2-4 and MAN2-18 of the second manual pass
(`results/epic-monorepo-cache/manual-acceptance-2/`), and seven review
findings on #481, #483 and #484 (`results/epic-monorepo-cache/review/unreviewed-merges/verdicts.yaml`).
Each was reproduced as a failing test before its fix, by the in-ticket rules of
`results/epic-monorepo-cache/attribution/step-size.md`. Where the test needs an
API the fix adds, "red" means the fix's deciding line was switched off (marked
in the table) and the test run against that tree.

| outcome | findings |
| --- | --- |
| fixed | MAN2-4, MAN2-18, #481-1, #481-2, #481-3, #481-4, #481-5, #484-4, #483-1, #483-3 |
| fixed in part, rest deferred | MAN2-4 (`pm`, `tools`: MRC-23-DF-01), MAN2-18 (removal side and entries already written: MRC-23-DF-02) |

Deferred: `results/epic-monorepo-cache/deferred/MRC-23.yaml`.

Two repositories: the product (this one) and the `tla-spec-dev` plugin, whose
pull request against the plugin's `epic/monorepo-cache` makes `skt ticket
sweep` and `close-change.sh` print the trees the gate now refuses on.

Runner: `jbang RunMrc23.java` (the suites below); `jbang RunTests.java` is the
full suite.

## Per finding

Test classes are under `src/test/java/dev/skillmanager/`.

| id | reproduced | fix | pinning test |
| --- | --- | --- | --- |
| MAN2-4 | yes. `store/HomeCloseOutCacheTreeTest` with `HomeCloseOut.inspect` reading no trees: 4 of 5 red, the command printing "✓ … holds nothing that removing it would destroy" with `where.txt` edited | `CacheReshaper.unprovenTrees`: each tree of `skill-script`, `uv-tools`, `npm` the home holds as its own (not a link), and each `bin/cli` entry point that runs out of one, is put to `cache apply`'s proof (parent holds the same tree; unchanged store copy; file for file what its install recorded), without the "can the lock rebuild it" half. `home close-out` adds them to the verdict (`trees`), is unsafe while any is listed, exits 1, names path, first differing file and a remedy; `--json` carries `trees` | `HomeCloseOutCacheTreeTest` (5 cases: untouched tree safe; changed file; added file and edited entry point; unrecorded tree refused unless the parent holds the same; command exit 1 text and JSON); plugin `test_a_gate_refusal_over_an_edited_cache_tree_names_it_and_keeps_the_worktree` |
| MAN2-18 | yes. `project/PluginEnablementsTest` "MAN2-18 …" with the guard list emptied: SyncAgents OK, links and MCP entries under the scratch user scope | `PluginEnablements.misdirectedAgentConfig` (MAN-11's rule for claude and codex, plus gemini/`GEMINI_HOME`). `SyncAgents` skips projection and the MCP entry for each such agent, logs the MAN-11 message, and returns PARTIAL, which `sync` counts as an error | `PluginEnablementsTest` "MAN2-18: sync projects nothing and writes no MCP entry at the user scope from a non-root home" (nothing under the user scope; same home with its own directories projects) |
| #481-1 | yes. Verifier's `Verify481ReproTest` F1; here "#481-1 …" with `stillInstalled` returning false: beta pruned and uninstalled | a plugin left out of the marketplace whose directory is still in the store is unknown: no prune, no `pruneStale`, no hook-state cut, its disabling entries kept, a note names its `plugin.json` | "#481-1: a plugin whose plugin.json cannot be read is unknown, not gone"; "#481-1 COMPANION: a plugin that is no longer installed is still pruned" |
| #481-2 | yes. F2; here with "already false" recorded: the operator's key in `.enablement-overrides.json` | the record names only keys this run wrote, or that an earlier run recorded. A key already `false` and not recorded is the operator's: never recorded, never released | "#481-2: an operator's own false entry is not recorded as this home's, and is never deleted" |
| #481-3 | yes, with the rollback off: entries reported disabled and left with no record | order: write entries; record (owned + about-to-release); on a record failure take out every entry written in this run and stop; then release; then record the final set. Any such failure is a `failures` entry; `refresh-plugins` exits 1; the sync step is PARTIAL | "#481-3: a record that cannot be written takes the entries written in that run out again"; "#481-3: refresh-plugins exits 1 when the reconciliation failed" |
| #481-4 | yes. F4; here with the link resolution off: the link replaced by a file | `Fs.writeAtomically` (new, the repo's one atomic write): temp sibling of the TARGET and rename; a symlink is written through, never replaced. `MarketplaceRegistrations.writeAtomically` delegates to it | "#481-4: a settings.json that is a link is written through; the link stays" |
| #481-5 | yes, with the result ignored: reported pruned while the harness kept its copy | a non-zero `pruneStale` that is not "not found / not installed" keeps the enablement (so the next refresh retries) and is a failure (exit 1) | "#481-5: a harness that fails to uninstall keeps the enablement, and the failure is reported" (and a "not found" answer still prunes) |
| #484-4 | yes, with `Files.writeString` back: the hard link made before the write changed too | `HomePolicy.writeFile` uses `Fs.writeAtomically` | `policy/HomePolicyTest` "#484-4: home.policy.toml is replaced whole, never rewritten in place" |
| #483-1 | yes. Verifier's `VerifyStoreReproTest` "#483 F1"; here 3 cases red with the subpath branch off (`blockedFrom` = null) | for a non-git unit dir whose record is a subpath install: blocked unless the dir is file for file the checkout's copy (`cache/unit-repos`), and the checkout is clean and published; a missing checkout blocks. Other plain units unchanged | `source/SubpathInstallTest` "#483-1: …" (local edit, added and changed file; checkout gone; commit on no remote) |
| #483-3 | yes. `effects/SubpathSyncStrandedWorkTest` with the stop off: `work.md` gone from the unit dir | `SubpathSync`: a receipt carrying `SyncGitFailed` stops before `mirrorOut`; the checkout is reset to where it was, its stash left; the reason says the edits are in the unit directory (and the stash) | `SubpathSyncStrandedWorkTest` (2 cases, the companion: a good sync still mirrors) |

Changed existing test: `PluginEnablementsTest` "a disabling entry is released
when the plugin leaves this home" now removes `plugins/alpha` before the second
reconcile. It simulated "leaving" with the directory still there, which is
now #481-1's unknown case, not a departure.

## Data-loss check

Every place this ticket deletes or overwrites, the proof before it, and the
test in which the proof fails and nothing is changed.

| path | removed or overwritten | proof before it | test where it fails and nothing changes |
| --- | --- | --- | --- |
| `skt ticket close` / `sweep` deleting a worktree home | its cache trees and entry points | `home close-out` safe, now including `trees` empty | `HomeCloseOutCacheTreeTest` "a file changed …" (edit intact, exit 1); plugin sweep test (worktree kept) |
| `PluginEnablements` prune (`MarketplaceRegistrations.remove`, `pruneStale`, hook state) | an enablement, the harness copy | the plugin is not listed AND its directory is gone from the store; the harness answered ok or "not installed" | "#481-1 …" (both enablements and codex table intact, harness not asked); "#481-5 …" (enablement kept) |
| release (`removeClaudeDisabled`, `removeCodexDisabled`) | a `false` entry | the key is in this home's record, which holds only keys this home wrote | "#481-2 …" (operator's false survives) |
| rollback after a failed record write | entries written in this same run | they were written in this run (`wroteNow`) | "#481-3 …" (settings and codex as before) |
| settings/config writes | the file | written through a link to its target, by rename | "#481-4 …" (link stays, no stray file) |
| `home.policy.toml` | the file | replaced by rename | "#484-4 …" |
| retirement of a subpath unit (`Fs.deleteRecursive` via remove) | the unit directory | `blockedFrom` null: same files as the checkout's copy, checkout clean and published | `SubpathInstallTest` "#483-1 …" (blocked; SKILL.md edit intact) |
| `SubpathSync` after a failed git half | the unit directory (by `mirrorOut`) | not reached on `SyncGitFailed`; the checkout is reset, its stash kept | `SubpathSyncStrandedWorkTest` (edit intact, reason names where) |
| `SyncAgents` | links and MCP entries at user scope | not written for a misdirected agent | "MAN2-18 …" (user scope empty) |

## Review of #512 (R1-R3, R5-R6)

Each finding was reproduced as a red test first (run with the fix absent),
then fixed.

| finding | red test | fix |
| --- | --- | --- |
| R1: rollback removed an operator's `true` | PluginEnablementsTest "R1: a failed record write puts back the value each entry had, an operator's true included" | `Side` keeps each written key's prior value; rollback sets `true` back, removes only what was absent |
| R2: atomic write dropped the file's mode | PluginEnablementsTest "R2: a 0600 settings file stays 0600, also behind a link", HomePolicyTest "R2: a 0600 home.policy.toml stays 0600 when it is replaced" | `Fs.writeAtomically` copies the target's POSIX permissions onto the temp file before the rename; the link stays a link |
| R3: any "not found" counted as already gone | PluginEnablementsTest "R3: only the CLI's own not-installed answer for this plugin counts as already gone" | `alreadyGone(result, key)` matches only claude's `Plugin "<key>" not found in installed plugins` (measured: claude-code exits 1 with that line; `codex plugin remove` exits 0 for a plugin it lacks); anything else is a failure and keeps the enablement |
| R5: a successful release deleted an operator's `true` | PluginEnablementsTest "R5: a release puts back the value the entry had before this home wrote it", "R5: a record from before prior values were kept leaves its entries as they are, and says so" | `.enablement-overrides.json` gains `prior` (`true` / `absent` per key, written at the first disable); release restores it; a key with no recorded prior is left as it is and named in the notes |
| R6: the temp file was readable before its mode was copied | HomePolicyTest "R6: the replacement of a 0600 file is never readable by others, not even before its first byte" | `Fs.newTempBeside` creates the temp file with the target's mode as a file attribute, then sets it exactly |

Data loss: R1 and R5 close a loss (the operator's `true`, on the failed and the ordinary path); an older record's entry is never deleted; R2 writes the same
bytes as before with the old mode; R3 prunes less, never more.

## Validation

Results below were taken on eb7b835a (code head: the R5/R6 fixes on top of
the merge of origin/epic/monorepo-cache, da4f51a2). The commit after it
changes only this README.

- Unit: `jbang RunTests.java` ALL PASSED. The first full
  run of the original change found 11 close-out tests red: an empty scaffolded `venvs/` was read as an
  unproven tree; a class directory with no file in it now holds nothing to
  lose (pinned in "MAN2-4: an untouched tree …").
- Red-before-fix: each row above, the deciding line switched off (or, for
  R1-R3, the test written before the fix), run with
  `jbang RunMrc23.java <suite>`.
- Graphs, through the host lock, on eb7b835a: session-hooks PASSED
  (20261211-001346), home-integrity PASSED (20261211-001513). On 5d2b14df:
  session-hooks PASSED (20261210-235144), home-integrity PASSED
  (20261210-235317). Earlier, on
  980ccbcd (before the review fixes): home-clone PASSED (20261210-231258),
  ticket-lifecycle PASSED (20261210-231500), agentic-cache PASSED on a 6g
  volume (20261210-232643). No graph node added.
- Model: `scripts/model_currency.py --check`: 0 of 96 command paths uncatalogued; no spec changed.
- Plugin: `tests/test_ticket_sweep.py` + `tests/test_ticket_lifecycle.py`, 69
  passed.
