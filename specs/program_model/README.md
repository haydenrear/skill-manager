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
| `StoreDeletedOnlyEmpty` | G3: a store goes only when no other home holds anything in it | `AddTakesLock` | `_regression_addnolock` |
| `OneActAtATime` | G4: the store lock | | |

G5 (a killed act re-runs to completion) and G6 (creating a store never deletes
one) are property-test obligations. `_probe_reach` shows that PLAN-CHANGED, a
kill, a branch kept because it moved or is in use, a store deleted and a
finished act are all reachable. `WorktreeEngine` stays until MRC-49 removes the
code it describes, and then moves to `specs/.history`.

## Worktree engine (MRC-27, #516)

`WorktreeEngine.tla` models `wta`, the one engine that adds, removes, moves,
prunes, adopts and releases checkouts (epic monorepo-cache, #463). It is
independent of `SkillManager.tla`: one repository's store, the homes holding a
worktree of it, each home's ref namespace `refs/heads/home/<h>/{main,side}`, a
branch outside every namespace (`fix`, an agent's own `git switch -c fix`),
branch reflogs, per-worktree HEAD (possibly detached) and HEAD reflog, ONE
store-wide stash (`refs/stash` is a shared ref), locks, install records
(readable or corrupt), unreadable refs, tracked-but-uncommitted edits in a
checkout, and operator files inside the checkout or elsewhere in the home.
Engine operations: `WtaAdd`, `WtaRemove`, `WtaPruneAll` (store-wide prune),
`WtaPrune(h)` (prune one registration the agent decided is gone), `WtaAdopt`,
`WtaAdoptClone`, `WtaSyncPlain`, `WtaSyncPin`, `WtaPublish`, `WtaReleaseRead`,
`WtaReleaseAct`, `WtaReleaseActInterrupted`, `WtaBusy`, `WtaResume`,
`WtaCloseOut`. `WtaMove` is a user's `mv`
of a home, outside the engine, like the other bounded environment steps
(commit, detach, commit on `fix`, edit, stash, reset, reflog expiry, corrupting
a ref or a record, dropping a file, deleting a checkout, locking, writing a
local `refs/remotes` ref, moving a checkout into a home, re-cloning at a
registered path).

`NoSilentLoss`: a successful engine step leaves every commit reachable that was
(from a ref, the stash, a worktree HEAD, a published commit, or a reflog), every
operator file and every uncommitted edit on disk, and moves no named commit to
reflog-only; otherwise it refuses, changes nothing, and names a case
(`EveryRefusalNamesACase`). Case ids are `wta/catalog/cases.yaml` ids
(`CatalogCases`; `UncatalogedCases` is empty since MRC-30 catalogued
`WTA-NOT-INSTALLED`, which a corrupt record names only under the shipped
`RecordRead = "ABSENT"` reading). A lost commit
names `WTA-WORK-STASH`, `-DETACHED-COMMITS` or `-UNPUSHED-BRANCH` by what held
it; a lost file names `WTA-WORK-UNTRACKED-FILE` inside a checkout and
`WTA-HOME-OPERATOR-FILE` elsewhere; a lost edit `WTA-WORK-UNCOMMITTED`. The
engine's own prune is always checked, so `_regression_siblingprune` fails only
through a sibling remove's prune (`WithSiblingPrune`), which is MAN3-2.

Model debt paid after the step-1 review
(`results/epic-monorepo-cache/review/step-1/review.md` §3 A2-A7):

- **A2, branches outside the namespace.** `UserCommitOwnBranch` commits on
  `fix`. Release and close-out that would remove the store refuse with
  `WTA-WORK-UNPUSHED-BRANCH`; remove and a release that keeps the store leave
  `fix` alone. `BranchScope = "NAMESPACE"` is the shipped reading.
- **A4, no moved-vs-gone oracle.** The engine reads checkouts through
  `SeenFromStore` (moved and deleted are both `missing`) and `SeenFromHome`
  (run in a home moved with `mv`, it finds the checkout whose `.git` points
  back: `WTA-WT-MOVED`; a deleted checkout is still `missing`). Remove, release
  and close-out of a missing registration, and the store-wide prune, refuse
  with `WTA-WT-MISSING`. `WtaPrune(h)` is the catalog's remedy, "decide": it
  forgets that one registration, still checked against its HEAD and HEAD
  reflog. A moved checkout it forgets is orphaned (stranded, not lost).
  The truth `wt` is kept for the loss judgement only.
- **A3, interrupted release.** Release is two steps: worktree, namespace and
  record, then the store. `WtaReleaseInterrupted` stops after step 1 and
  leaves a journal. Every later engine run first resumes it (`WtaResume`,
  warning `WTA-OP-INTERRUPTED`). The resume re-judges step 2 in the state it
  finds and rolls it back (keeps the store) if step 2 is unsafe.
  `OperationsAreAtomic`, the catalog's invariant, is checked in two halves:
  - the invariant: a pending journal names exactly the step-1 state;
  - the action property `ResumeComesFirst`: the next engine step resumes.
  A resumed step is an `ok` step, so `NoSilentLoss` covers it.
- **A3, uncommitted work.** `dirty` per checkout (`UserEdit`; `UserCommit`
  takes it, `UserStash` turns it into a stash commit). Remove, release and
  close-out refuse with `WTA-WORK-UNCOMMITTED`, and so does a pinned sync.
- **A7, store-wide stash.** `stash` is a store variable. A release that keeps
  the store keeps it; removing the store with entries refuses
  `WTA-WORK-STASH`.
- **A6, probes and bounds.** `_probe_twohome` shows remove and the named prune
  succeed with two homes. `_probe_reach` reaches every new case. `_budget4`
  runs the engine at four user steps.

Model debt paid after the step-2 review
(`results/epic-monorepo-cache/review/step-2/review.md` §3 E1-E4, §4 "Model
corrections owed"). Before this the model could express none of the four
losses the reviewer reproduced:

- **E2, read before the lock.** Release is a read step (`WtaReleaseRead`:
  judge, and record in `pend` whether another home uses the store) and an act
  step (`WtaReleaseAct`, or `WtaReleaseActInterrupted` after step 1). Between
  them user steps interleave and, under `ACT_ONLY`, other homes' engine runs.
  `READ_AND_ACT` (engine) holds the lock from read to act, so another run
  stops with `WTA-STORE-BUSY` (`WtaBusy`), and the act judges again under the
  lock, because a user's git does not take wta's lock. `ACT_ONLY` (shipped)
  acts on the read's answers. Only release is split, to keep the state space
  affordable; add, remove, prune, adopt and close-out stay atomic, although
  the shipped code reads before the lock in each of them as well.
- **E4, published.** `remote` is what the remote has; `tracking` is the set of
  commits a local `refs/remotes/*` ref names, a ref in the store
  (`UserWriteTrackingRef`). The engine counts those as store refs, so removing
  the store refuses `WTA-WORK-UNPUSHED-BRANCH`. `TRACKING_REF` (shipped) takes
  them as the remote's word (`PSurvives`).
- **E1, unregistered checkouts in a home.** `alien` per home
  (`UserMoveInCheckout`: a worktree moved in, a `--separate-git-dir` clone,
  with work in it). The loss record gains an `alien` part. Close-out under
  `ALL_GITDIRS` refuses with `WTA-WT-UNACCOUNTED`; `REGISTERED` (shipped)
  deletes it.
- **E3, adopt over a registration.** `clone` per home (`UserReclone`: a full
  clone where a deleted, still registered checkout was). `WtaAdoptClone`
  writes a fresh registration there. `CHECKED` judges the registration it
  replaces like remove (`WTA-WORK-DETACHED-COMMITS`, `-REFLOG-ONLY`,
  `WTA-WT-LOCKED`); `BLIND` (shipped, `adopt.py` `_make_admin`) drops it.
  Not modelled: a clone with commits of its own (DEF-MRC31-003). The clone is
  made from the remote and carries only published commits.
- **Probes.** `_probe_debt` reaches each new refusal in the engine.

Catalog note (closed at the step-2b review). MRC-42 (#545) added
`WTA-WT-UNACCOUNTED` for an unregistered git dir in a home, which is what the
model's `alien` checkout names; the engine names a worktree moved in from
elsewhere `WTA-WT-MOVED` instead, a split the model does not draw because both
refuse. `WTA-WORK-NESTED-REPO` names a repository nested inside a checkout,
which the model reaches since the step-2c debt (`alien = "gitlink"`, R2B-E3). MRC-42 also corrected the
`adopt.py` comment the step-2 review flagged (E3).

Fifteen switches select the design; the first value is the engine, the second what
shipped and lost work. Since MRC-45 (#549, 6c4b187f) the merged engine takes the
first value of every switch but `FailedStepJournaled`, which MRC-47 (#553, deb886ec) paid by keeping the journal, so the merged engine now takes every first value (MRC-42, #545, 00714eac, took all but `ActRejudges`, `RemoteTrust` and
`GitlinkJudged`). Under `ActRejudges = "YES"` the act's refusal is `WTA-CHANGED-DURING-OP`
(MRC-45's fingerprint check). The model has no trash: `NoSilentLoss` demands no loss at all, which
is stronger than "recoverable from the trash", so `WTA-TRASH-*` are not modelled.

| switch | engine | shipped | lost-work path | configuration |
| --- | --- | --- | --- | --- |
| `RefRead` | `STRICT` | `SKIP` | MAN3-1 unreadable ref skipped | `_regression_skipref` |
| `PruneGuard` | `CHECKED` | `BLIND` | MAN3-2 prune forgets a moved worktree | `_regression_siblingprune` |
| `RecordRead` | `STRICT` | `ABSENT` | MAN3-3 corrupt record read as absent | `_regression_absentrecord` |
| `SyncBaseline` | `PUBLISHED` | `HEAD` | MAN3-4 plain sync records unpushed HEAD | `_regression_headbaseline` |
| `CloseOutScope` | `HOME` | `UNITS` | MAN3-5 operator files outside close-out | `_regression_unitsscope` |
| `ReflogScope` | `ALL` | `HEAD` | MAN3-6 non-HEAD reflog ignored | `_regression_headreflog` |
| `BranchScope` | `ALL` | `NAMESPACE` | MRC-28 uninstall loses a non-namespace branch | `_regression_ownbranch` |
| `LockScope` | `READ_AND_ACT` | `ACT_ONLY` | E2 release acts on a snapshot read before the lock | `_regression_lockafterread` |
| `PublishedBy` | `REMOTE` | `TRACKING_REF` | E4 a local `refs/remotes` ref counts as published | `_regression_trackingref` |
| `CloseOutJudges` | `ALL_GITDIRS` | `REGISTERED` | E1 close-out deletes an unregistered checkout | `_regression_unregistered` |
| `AdoptReplaces` | `CHECKED` | `BLIND` | E3 adopt drops an existing registration | `_regression_adoptreplace` |
| `ActRejudges` | `YES` | `NO` | R2B-E2 under the lock, the act deletes what a user's git changed since the read | `_regression_actblind` |
| `RemoteTrust` | `OUTSIDE` | `ANY` | R2B-E1 a remote that is the store itself confirms every commit it names | `_regression_selfremote` |
| `GitlinkJudged` | `YES` | `NO` | R2B-E3 close-out deletes a repo nested at a gitlink path, unjudged (`WTA-WORK-NESTED-REPO` under `YES`) | `_regression_gitlink` |
| `FailedStepJournaled` | `YES` | `NO` | R2C-E2/E5 a release step fails part-way and no journal names the half-released home (`NoUnjournaledPartialAct`; the model rolls back under `YES`, MRC-47 keeps a journal that `wta journal --resume` finishes; both satisfy it); paid by MRC-47 (#553) | `_regression_failedstep` |

`TrackOp` (default `FALSE`) records the operation's name in `last`, for
`_probe_twohome` only.

| configuration | expectation | what it shows |
| --- | --- | --- |
| `WorktreeEngine.cfg` | `pass` | The engine. Two homes (symmetric), at most 3 user steps and 3 fresh commits per behaviour, engine steps unbounded: 1,975,054 states, 508 s after the step-2c model debt (1,766,999 states, 454 s before the gitlink switch; 1,667,262 states, 531 s after the step-2 debt; 663,522 states, 270 s after the step-1 debt; 552,997 states, 197 s before it). Also checks `OperationsAreAtomic` and `ResumeComesFirst`. |
| `WorktreeEngine_budget4.cfg` | `pass`, slow | The same at 4 user steps and 4 fresh commits: 12,088,943 states, 5,574 s (93 min, 1 worker). Measured before the step-2 debt and not re-run since; expect it to be larger now. The row carries `slow:`, so `run_tlc.sh` skips it unless `RUN_TLC_SLOW=1`. |
| `WorktreeEngine_regression.cfg` | `regression-fails:NoSilentLoss` | All fifteen switches as shipped. |
| `WorktreeEngine_regression_<path>.cfg` | `regression-fails:NoSilentLoss` | One switch as shipped; the counterexample is that path. |
| `WorktreeEngine_probe_reach.cfg` | `probe-14-violations` | Run with `-continue`, one home. The engine reaches every refusal, removes a store, refuses missing, uncommitted, stash and `fix` losses, and is interrupted and resumes. |
| `WorktreeEngine_probe_twohome.cfg` | `probe-2-violations` | Run with `-continue`, two homes. `WtaRemove` and `WtaPrune(h)` each return ok. |
| `WorktreeEngine_probe_debt.cfg` | `probe-6-violations` | Run with `-continue`, one home, `TrackOp`. The engine reaches `WTA-STORE-BUSY`, an act that refuses what the read allowed, a refusal for a commit named only by a tracking ref, `WTA-WT-UNACCOUNTED`, `WTA-WORK-NESTED-REPO`, and an adopt refusal. |

`bash run_tlc.sh WorktreeEngine` runs every row and judges each against its
expectation in `spec_manifest.yaml`. Add `RUN_TLC_SLOW=1` to include
`_budget4`. Counterexamples, state counts and times:
- MRC-27: `results/epic-monorepo-cache/tickets/MRC-27/`;
- after the model debt:
  `results/epic-monorepo-cache/review/step-1/model-debt/`;
- after the step-2 model debt:
  `results/epic-monorepo-cache/review/step-2/model-debt/`.

Case adapters over real git are MRC-28's property harness
(`results/epic-monorepo-cache/baseline/wta-pbt/`).

Workflow history is append-only under `../.history/desired-ticket-workflow/`.
The closed progressive-disclosure workflow snapshot is recorded at
`../.history/desired-ticket-workflow/closed-snapshot/`.
