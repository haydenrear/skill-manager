# Accepted Program Model

This directory is the durable whole-program semantic model for Skill Manager.
Feature-ticket workflows should start from this baseline, create temporary
`specs/current` and `specs/desired_program_model` directories, then promote the
converged model back here when the workflow closes.

## CLI Progressive Disclosure

The accepted model includes the progressive-disclosure CLI workflow promoted on
2026-06-28:

- `MC.cfg` is the bounded TLC and case-generation config for the CLI disclosure
  contract. It is intentionally small enough for the ticket/spec unit loop.
- `MC_program_promotion.cfg` preserves the broader whole-program TLC config for
  promotion-level checks.
- `SkillManager.tla` models the CLI command catalog, aliases, workflow links,
  root-help scope, command-help coverage, bundled skill documentation coverage,
  and opt-in agent-context coverage.
- `production_adapters.py`, `case_adapters.toml`, and `tests/` validate the
  accepted model against production CLI metadata, help hooks, bundled skill
  docs, and agent-context hooks.

## Home verdicts (one-home-one-verdict, #337)

`HomeVerdictsInternal.tla` is a bounded policy slice added after the epic
closed (2026-09-14). Beside `HomeIntegrityInternal.tla` it holds six disjoint
groups, one per corrected behaviour: `home verify` fails iff `home repair`
counts a finding; shims are detected on content and re-anchored on every
line; a prune stays pruned and removals reap only what they prove gone;
installed record versions follow the checkout; one marketplace identity per
home; and no install writes through a `bin/cli` link into another home.

- `HomeVerdictsInternal.cfg`: healthy; no error.
- `HomeVerdictsInternal_regression_*.cfg`: each flips one policy constant back
  to a shipped pre-fix behaviour (origin commit in its header) and MUST FAIL.
- `HomeVerdictsInternal_finding_*.cfg`: the healthy model against a stronger
  reading it does not satisfy; MUST FAIL, and the counterexample is the finding.
- `HomeVerdictsInternal_probe_reach.cfg`: run with `tlc2 -continue`; MUST report
  6 violations.

Like `HomeIntegrityInternal`, it has no case adapters. Its TLC results and the
epic's bug attribution are in
`results/epic-one-home-one-verdict/attribution/`.

## Git history (#390, #370)

`GitHistoryInternal.tla` models how `home close-out` and `home sync` judge the
`.git` half of a git-backed unit, which `External.tla` decides by record
baselines and cannot see: which side is AHEAD (trunk ancestry), and which refs
are already PUBLISHED (reachable from the home's own remote-tracking refs).

- `GitHistoryInternal.cfg`: healthy; no error.
- `GitHistoryInternal_regression_allrefs.cfg`: containment over every ref (#390
  bug 1, #370); MUST FAIL `AnAncestorCopyWithNothingUnpublishedIsNeverBlocked`.
- `GitHistoryInternal_regression_anysourceref.cfg`: fast-forward by any source
  ref (#390 bug 2, reconcile); MUST FAIL `ASyncNeverMovesTheDestinationBackwards`.
- `GitHistoryInternal_regression_syncremedy.cfg`: sync remedy toward a newer
  destination (#390 bug 2, remedy); MUST FAIL `NoRemedySyncsTowardANewerDestination`.
- `GitHistoryInternal_regression_recorddigest.cfg`: the record route reads a
  `git fetch` as local work (SM-390B); MUST FAIL `AFetchAloneNeverHoldsACopyBack`.
- `GitHistoryInternal_regression_recordrewind.cfg`: an untouched record licenses
  replacing a checkout that is ahead of its source (SM-390B); MUST FAIL
  `ASyncNeverMovesTheDestinationBackwards`.
- `GitHistoryInternal_probe_reach.cfg`: run with `tlc2 -continue`; MUST report
  4 violated invariants.

No case adapters. The executable pins are `HomeCloseOutPublishedRefsTest` and
`HomeSyncGitUnitTest`. Closed as spec tickets SM-390 and SM-390B
(`../.history/desired-ticket-workflow/closed-snapshot-SM-390{,B}/`).

## CLI pins (#404)

`CliPinInternal.tla` models what `install` / `sync` do with a CLI dep whose
declaring unit bumped its own pin. `SkillManager.tla` records CLI lock rows as
set membership and cannot see the version a row records against the version of
the bytes in `bin/cli`, which is where #404 lived.

- `CliPinInternal.cfg`: healthy; no error.
- `CliPinInternal_regression_presence.cfg`: presence decides (pre-#404 — an
  executable binary is ALREADY_PRESENT whatever was declared); MUST FAIL
  `NoSilentlyKeptPin`.
- `CliPinInternal_regression_skiprecord.cfg`: a forced reinstall the backend
  SKIPPED still records the new pin over the old binary; MUST FAIL
  `NoSilentlyKeptPin`.

No case adapters. The executable pins are `CliPinTest` and the `cli-pin`
graph. The model is one unit in one home; a row several units claim is
handled by `CliPin.sharedConflict` (a moved pin another claimant does not
share is a reported conflict, not a reinstall), pinned by `CliPinTest`'s
shared-CLI cases rather than by TLC. Closed as spec ticket 404-cli-version-pin
(`../.history/desired-ticket-workflow/closed-snapshot-404-cli-version-pin/`).

## Worktree engine (MRC-27, #516)

`WorktreeEngine.tla` models `wta`, the one engine that adds, removes, moves,
prunes, adopts and releases checkouts (epic monorepo-cache, #463). It is
independent of `SkillManager.tla`: one repository's store, the homes holding a
worktree of it, each home's ref namespace `refs/heads/home/<h>/{main,side}`,
branch reflogs, per-worktree HEAD (possibly detached) and HEAD reflog, stashes,
locks, install records (readable or corrupt), unreadable refs, and operator
files inside the checkout or elsewhere in the home. Engine operations: `WtaAdd`,
`WtaRemove`, `WtaPrune`, `WtaAdopt`, `WtaSyncPlain`, `WtaSyncPin`, `WtaPublish`,
`WtaRelease`, `WtaCloseOut`. `WtaMove` is a user's `mv`, outside the engine, like
the other bounded environment steps (commit, detach, stash, reset, reflog
expiry, corrupting a ref or a record, dropping a file, deleting a checkout,
locking).

`NoSilentLoss`: a successful engine step leaves every commit reachable that was
(from a ref, stash, worktree HEAD, published commit, or a reflog) and every
operator file on disk, and moves no named commit to reflog-only; otherwise it
refuses, changes nothing, and names a case (`EveryRefusalNamesACase`). Case ids
are `wta/catalog/cases.yaml` ids (`CatalogCases`, reconciled at the step-1
review); the one exception, `WTA-NOT-INSTALLED` (`UncatalogedCases`), is reached
only under the shipped `RecordRead = "ABSENT"` reading. A lost commit names
`WTA-WORK-STASH`, `-DETACHED-COMMITS` or `-UNPUSHED-BRANCH` by what held it; a
lost file names `WTA-WORK-UNTRACKED-FILE` inside a checkout and
`WTA-HOME-OPERATOR-FILE` elsewhere. The engine's own `WtaPrune` is always
checked, so `_regression_siblingprune` fails only through a sibling remove's
prune (`WithSiblingPrune`), which is MAN3-2.

Six switches select the design; the first value is the engine, the second what
shipped and lost work in the third manual pass:

| switch | engine | shipped | MAN3 path | configuration |
| --- | --- | --- | --- | --- |
| `RefRead` | `STRICT` | `SKIP` | MAN3-1 unreadable ref skipped | `_regression_skipref` |
| `PruneGuard` | `CHECKED` | `BLIND` | MAN3-2 prune forgets a moved worktree | `_regression_siblingprune` |
| `RecordRead` | `STRICT` | `ABSENT` | MAN3-3 corrupt record read as absent | `_regression_absentrecord` |
| `SyncBaseline` | `PUBLISHED` | `HEAD` | MAN3-4 plain sync records unpushed HEAD | `_regression_headbaseline` |
| `CloseOutScope` | `HOME` | `UNITS` | MAN3-5 operator files outside close-out | `_regression_unitsscope` |
| `ReflogScope` | `ALL` | `HEAD` | MAN3-6 non-HEAD reflog ignored | `_regression_headreflog` |

- `WorktreeEngine.cfg`: the engine; no error. Two homes (symmetric), at most
  three user steps and three fresh commits per behaviour, engine steps
  unbounded.
- `WorktreeEngine_regression.cfg`: all six switches as shipped; MUST FAIL
  `NoSilentLoss`.
- `WorktreeEngine_regression_<path>.cfg`: one switch as shipped; MUST FAIL
  `NoSilentLoss`, and the counterexample is that MAN3 path.
- `WorktreeEngine_probe_reach.cfg`: run with `-continue`; MUST report 8
  violations. The engine reaches each refusal and removes a store, so it is not
  safe by refusing everything.

`bash run_tlc.sh WorktreeEngine` runs all nine and judges each against its row
in `spec_manifest.yaml`. Counterexamples, state counts and times:
`results/epic-monorepo-cache/tickets/MRC-27/`. No case adapters yet: the
property harness over real git is MRC-28.

Workflow history is append-only under `../.history/desired-ticket-workflow/`.
The closed progressive-disclosure workflow snapshot is recorded at
`../.history/desired-ticket-workflow/closed-snapshot/`.
