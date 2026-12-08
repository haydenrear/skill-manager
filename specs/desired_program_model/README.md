# Desired Program Model (monorepo-cache, #463)

This directory is the desired whole-program semantic model for the
`monorepo-cache` epic: the successor of the accepted model in
`../program_model`, promoted back there when the workflow closes.

`spec_manifest.yaml` is the full manifest, not the stub `scaffold workflow`
writes. It declares every module in `model.module_files` and every `.cfg` as
one row of `catalog_model` or `slice_models` with its expectation: `pass`,
`regression-fails:<Invariant>`, `finding-fails:<Invariant>` or
`probe-N-violations`. A module or configuration added here needs its row in
the same change.

```
python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model   # about a second
python3 scripts/model_currency.py --model-dir specs/desired_program_model            # every .cfg through TLC
```

The harness discovers the `.tla` and `.cfg` files on disk and compares them
with the manifest, so an undeclared file is counted, not skipped. Probe
configurations are run with `-continue`.

## The catalog module

`SkillManager.tla` models the CLI command catalog, aliases, workflow links,
root-help scope, command-help coverage, bundled skill documentation coverage,
and opt-in agent-context coverage, beside the whole-program install, sync,
project, child-home and gateway state.

- `MC.cfg` is the bounded TLC and case-generation config for the CLI disclosure
  contract (`CliDisclosureSpec`). It is small enough for the ticket loop.
- `MC_program_promotion.cfg` is the whole-program config (`Spec`, 54
  invariants), under the state constraint `PromotionBound`: 98,315 distinct
  states, about two minutes on one worker. Unbounded it has more than 1.6
  million states and gave no verdict in thirty minutes. The comment on
  `PromotionBound` in `SkillManager.tla` says what the bound does not explore.
- `production_adapters.py`, `case_adapters.toml` and `../program_model/tests`
  validate the model against production CLI metadata, help hooks, bundled
  skill docs, and agent-context hooks.

MRC-1 (#464) made the module describe what is on main:

- The registry server was removed by #427. `ServerAuthenticate`,
  `ServerPublishTarball`, `ServerSearch` and `ConfigureRegistry` are gone with
  the four variables only they used and the two invariants over them.
  `server_registry_units` is now `source_resolvable_units`, written by one
  environment action, `ExposeUnitSource`: a unit resolves from its own git or
  directory source, and install and sync still fail when it cannot be reached.
- The catalog holds every visible command path of the picocli tree. It gained
  the `artifacts`, `build`, `exec`, `home` and `sandbox` families and
  `gateway attach` / `gateway detach`, each with a `Render...Help` action and a
  `CliHelpAdapter` row. MRC-5 (#468) added the `cache` family (`describe`,
  `set`, `profile`) the same way, and MRC-10 (#473) the `repo` family (`list`,
  `show`).

## Child-home materialization, claimant refresh and home integrity

Slice modules beside the catalog module. Each is declared in
`spec_manifest.yaml` `slice_models` with its healthy, regression, guard and
probe configurations; the header of every `.cfg` says why it exists.

- `Core.tla`, `Internal.tla`, `External.tla`: child-home materialization.
  `Core` holds the shared constants and operators, `Internal` the per-unit
  program state of a `project resolve` pass, `External` the publicly
  observable behaviour of a child home and of home sync. A `_guard_` or
  negative-result config MUST keep returning "No error has been found" while
  modelling a defect: it records what its invariants cannot see.
  `External_sync_roundtrip.cfg` is a reach probe and MUST FAIL.
- `ClaimantRefreshInternal.tla`, `ClaimantRefreshExternal.tla`: the automatic
  claimant-project refresh after a named sync (ISSUE-166).
- `HomeIntegrityInternal.tla`: what makes a home healthy (ARTI-22, #124).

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

## Slice modules added by the monorepo-cache epic (#463)

Six modules, one line each; the sections below say what their configurations
are. The epic agent's model pass (MRC-0) brought the five the tickets built
against to what the merged code does: `CACHE_MODEL_NOTES.md` and
`MONOREPO_MODEL_NOTES.md` say what changed, and
`results/epic-monorepo-cache/model-pass/README.md` maps every reported
difference to a model element.

- `CacheInternal.tla`: what a home's cache description resolves to, the shape
  each cache slot then has, the per-user shared store, and `cache apply`.
- `PluginEnablementInternal.tla`: which enablements of the hooks plugin a
  session loads in a checkout, and which home the hook reports.
- `MonoRepoInternal.tla`: one home's records of a mono-repo: membership,
  names (qualified, bare and flat), member commits, derived data, hook count.
- `MonoRepoSyncInternal.tla`: where the checkout lives in root > project >
  worktree, and how edits travel: publish, home sync, close-out, removal.
- `MonoRepoBuildInternal.tla`: the pinned build runner, its explicit
  provisioning, targets as artifacts, and the runner's output store.
- `CheapChecksInternal.tla`: the cheap-checks epic's (#414) six behaviours,
  written after it closed (MRC-2): identity from the commit, the clean pair,
  named-unit scope, exclusions, the clone's index refresh, script stamps.

## Cache description and shared store (MRC-5, 7, 8, 9, 11)

`CacheInternal.tla`. A member of `Classes` is one SLOT (a tool, a unit and
package, a class tree): the description is per class and the store is keyed
per slot. `shaped` is the persisted shape record, distinct from the
description.

- `CacheInternal.cfg` (two slots, one of them `pm`), `_chain.cfg` (three
  homes), `_layers.cfg` (every mode at every layer), `_full.cfg` (profile
  `full` only), `_store.cfg` (two store keys, an unrelocatable tree, a removed
  home), `_proof.cfg` (proof before delete), `_apply.cfg` (`cache apply` with a
  slot it refuses, the journal, dry runs): healthy; no error.
- `CacheInternal_regression_*.cfg`: sixteen; each flips one policy constant
  (or, for `_fullwithcheap`, lifts the bound `_full` rests on) and MUST FAIL
  the invariant `spec_manifest.yaml` names.
- `CacheInternal_probe_reach.cfg` (MUST report 2 violations) and
  `_probe_mixedclass.cfg` (1): run with `tlc2 -continue`. A removed home's
  entry is reclaimed; a declared link is absent; one class is part
  materialized and part owned.

No case adapters. The executable pins are the tickets' unit tests and the
`agentic-cache` graph.

## Plugin enablement (MRC-4)

`PluginEnablementInternal.tla`.

- `PluginEnablementInternal.cfg`: healthy; no error.
- `PluginEnablementInternal_regression_*.cfg`: six; MUST FAIL.
- `PluginEnablementInternal_finding_subdirectory.cfg`: the healthy constants
  against the reading the code does not satisfy (MRC-4-DF-01: a Claude session
  started in a subdirectory of a checkout loads the root's copy); MUST FAIL.

No case adapters. The executable pins are the unit tests and the
`session-hooks` graph.

## Cheap checks (#414, MRC-2)

`CheapChecksInternal.tla`, with the shared-row slice of `CliPinInternal.tla`
and the publish slice of `GitHistoryInternal.tla` MRC-2 added.

- `CheapChecksInternal.cfg`: healthy; no error.
- `CheapChecksInternal_regression_*.cfg`: eight; MUST FAIL.
- `CheapChecksInternal_probe_reach.cfg`: run with `tlc2 -continue`; MUST
  report 7 violations.

No case adapters. The executable pins are the `cheap-checks` graph and the
unit tests each cfg header names.

## Mono-repo units (MRC-6, 10, 12, 13, 14, 16)

Three sibling slices, split by state space rather than by ticket. Their
invariants, the tickets that made each true, and the points where the plan was
ambiguous are in `MONOREPO_MODEL_NOTES.md`.

- `MonoRepoInternal.tla`: `MonoRepoInternal.cfg` and `_outside.cfg` (a
  checkout moved by a step skill-manager did not make) pass; eight
  `_regression_*.cfg` MUST FAIL the invariant the manifest names;
  `_probe_reach.cfg` MUST report 2 violations.
- `MonoRepoSyncInternal.tla`: `MonoRepoSyncInternal.cfg` and
  `_projectisrepo.cfg` pass; five `_regression_*.cfg` MUST FAIL;
  `_probe_reach.cfg` MUST report 1 violation.
- `MonoRepoBuildInternal.tla`: the healthy config, the `_link`, `_private` and
  `_none` modes and `_clone` (the second checkout is a separate clone) pass;
  six `_regression_*.cfg` MUST FAIL; `_probe_concurrent.cfg`,
  `_probe_none.cfg` and `_probe_freshness.cfg` are reach probes and MUST
  report 1 violation each.

No case adapters.

Workflow history is append-only under `../.history/desired-ticket-workflow/`.
The closed progressive-disclosure workflow snapshot is recorded at
`../.history/desired-ticket-workflow/closed-snapshot/`.
