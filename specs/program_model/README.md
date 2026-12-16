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

## Announce then delete (step 2e, #463)

`AnnounceThenDelete.tla` is the design that replaces `WorktreeEngine`'s
"prove nothing is lost" (design:
`results/epic-monorepo-cache/design/announce-then-delete.md`). wta judges no
work. A destructive verb announces the exact set it would delete (worktrees,
namespace branches at their tips, stores) and returns at once. The agent
confirms with `--yes --plan <digest>`, and wta deletes that set or nothing
(`WTA-PLAN-CHANGED`). File contents are not modelled: what the agent left
unsaved is the agent's. Users of every home commit, switch branches and add
worktrees at any moment, and an act can be killed between steps.

| Invariant | Guarantee | Mechanism (switch) | Regression |
| --- | --- | --- | --- |
| `DeletedWasAnnounced` | G1: everything deleted, at the tip it was deleted at, was announced | `PlanDigest`, `BranchCAS` (`update-ref -d <ref> <sha>`) | `_regression_baredyes`, `_regression_nocas` |
| `OtherHomesUntouched` | G2: no other home's worktree or branch, and no branch another home has checked out | `BranchInUseRecheck` | `_regression_inuse` |
| `StoreDeletedOnlyEmpty` | G3: a store goes only when no other home holds anything in it | `AddTakesLock` and `StoreRechecksRefs`: either alone keeps G3 | `_regression_addnolock` (both off) |
| `DeletedWasAnnounced` (nested) | G1 through nesting: everything inside a deleted directory (a nested home, its worktrees at their tips) is itemised in the announcement, and the act re-walks the directory and stops unless its contents are what was announced (step-2g Q1, which supersedes step-2f's refusal; R2F-E1/E4/E5, R2G-E1/E8) | `ListNested`, `ActRewalks` | `_regression_nestedsilent`, `_regression_norewalk` |
| `OtherHomesUntouched` (identity) | G2 through a reused path: a worktree step removes the directory only if it is still that worktree; the announcement names each worktree's state (present, missing, foreign) (R2E-E1) | `ActVerifiesIdentity` | `_regression_pathreuse` |
| `DeletedWasAnnounced` (store step) | G1 through a store: every ref deleted with the store is logged at its tip, and the step keeps the store unless each ref left was announced at that tip (DEF-MRC49-001) | `StoreRechecksRefs` | `_regression_storeskipscas` |
| `OneActAtATime` | G4: the store lock | | |

G5 (a killed act re-runs to completion) and G6 (creating a store never deletes
one) are property-test obligations. `_probe_reach` shows that PLAN-CHANGED, a
kill, a branch kept because it moved or is in use, a store deleted and a
finished act are all reachable. `_probe_storegone`, `_probe_keepstore` and
`_probe_keptforeign` each reach one event in a small configuration of their
own: `-continue` over the probes prints millions of traces, and TLC 2.x then
throws an internal ArrayIndexOutOfBounds before it reaches the rarer events.
Worktree identity (R2E-E1, step 2e): `dir[h][s]` is what sits at a
registration's path (present, missing, or a foreign directory another home
added there); the announcement names it, and `ActVerifiesIdentity` keeps a
foreign directory.
Nested homes (step 2g): `nest[h]` is the other homes inside h's directory, `hd`
is the home's own directory (removed last). With `ListNested` the plan names
each nested home (`nh`) and each of its worktrees at its tip (`nw`); the digest
covers them, and the `hd` step (with `ActRewalks`) removes the directory only if
what is inside is still exactly what was announced. The re-walk is what keeps G1;
listing is what lets the deletion proceed (with the re-walk alone, a nested home
stops the act: the step-2f refusal). wta judges no ownership: a nested home is
deleted on confirm, named. `_probe_deletesnested` and `_probe_rewalkstops`
reach both outcomes.
What one item's state is (step 2h, owner): the model's work is a branch tip per
home and store, and `ActRewalks` means "unchanged since the announcement". The
code refines both through git alone: an item names every commit that exists only
in it (any branch, stash, reflog, per-worktree ref or submodule, not reachable
from a remote-tracking ref), and its state is `git status` with untracked files
plus a hash of `git diff HEAD`. Ignored files are outside the model and the
code. These refinements are checked by the property harness (MRC-58), not TLC.
**A known weakness of this signal:** it has no liveness. When the `hd` item
first shared the store step's ordering guard, an act holding a store could
never finish, and nothing failed, because `Kill` always ends a stuck act;
only `_probe_keepstore` and `_regression_storeskipscas` going unreached showed
it. Any change to step ordering must re-read every probe and regression as
declared, not just the main configuration's pass.

## Worktree engine (MRC-27, #516): retired

`WorktreeEngine.tla` modelled the engine that proved no work was lost before
deleting (custody, remote trust, trash, journal, adopt; fifteen design
switches, `NoSilentLoss`). MRC-49 (#557) deleted that code for the
announce-then-delete design above, and the module, its configurations and its
manifest rows moved to `../.history/worktree-engine/retired-by-MRC-49/`.
