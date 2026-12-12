# monorepo-cache: where every defect came in, what found it, and the step size that follows

Epic #463, branch `epic/monorepo-cache`, base `15476a04`, head `7d8a01dc`
(PRs #479 to #502). Written 2026-12-08. Evidence only: no product, test, graph
or model file was changed, and no ledger disposition was recorded.

- `attribution.yaml` has one row per defect (105 rows; 98 counted, 7 kept and
  not counted: 2 refuted review findings, 4 duplicates of another row, 1
  uninvestigated aside), a `model_drift` list and 10 BLIND rows.
- `step-size.md` is section 5 of this page alone, for the next epic's plan.
- Every count below is computed from `attribution.yaml`.

**How the epic was run.** One step for the whole epic
(`review_policy.cadence: finalization-only`, `validation.when: step`). Ticket
agents ran the unit suite only and wrote graph nodes without running them; the
between-waves review gate was waived by the owner. Graphs, review and
evaluation ran once, at the end. Then five merges the plan did not have:
MRC-16 (first-run graph fixes), the model pass (#497), MRC-17 (review fixes),
MRC-18 (Linux and CI) and a CI fix (#502).

**How rows were traced.** `introduced_by` is this record's own trace, not the
small-model rows' field (null on 11 of the regression agent's 14 rows, and the
origin wrong on one). The evidence is in each row's `introduced_evidence`:
`git log -S` for the line, the PR that added the file, or a CI job log. Every
independent-review finding names a hunk of one PR's own diff, so its ticket is
that PR's, with four exceptions that were traced by hand (pr-494 #1 to #4).

## 1. Counts

98 counted defects in two repositories, plus 100 model-drift rows counted
apart (section 1e).

### 1a. By class, severity and repository

| Class | Count | | Severity | Count | | Repository | Count |
| --- | --- | --- | --- | --- | --- | --- | --- |
| product defect | 55 | | wrong result | 30 | | skill-manager | 91 |
| test or graph-node defect | 22 | | false red | 25 | | tla-spec-dev-plugin | 7 |
| instrument or environment | 13 | | untrue record | 24 | | | |
| process | 8 | | data loss | 10 | | | |
| | | | vacuous green | 7 | | | |
| | | | cosmetic | 2 | | | |

Product defects in skill-manager: 51 (data loss 10, untrue record 15, wrong
result 25, vacuous green 1). 14 counted rows are still open.

### 1b. By the stage that found it

| Stage | Count | Of which product |
| --- | --- | --- |
| independent review (9 per-merge reviews, run after MRC-15) | 38 | 34 |
| the ticket's own unit tests, live walk or reading | 17 | 12 |
| regression agent (early-w3, w6) | 12 | 1 |
| CI on Linux, read on the epic PR | 8 | 1 |
| close-out rehearsal | 7 | 2 (both in `skt`) |
| first graph run (MRC-16) | 4 | 0 |
| graphs MRC-17 ran on its own fixes | 3 | 2 |
| evaluation (MRC-15) | 3 | 0 |
| a later ticket | 2 | 2 |
| epic agent (reading CI, running the tools) | 2 | 0 |
| final sweep (MRC-18) | 1 | 1 |
| follow-up investigation | 1 | 0 |
| manual pass | not landed (section 9) | |

Of the 51 skill-manager product defects, review found 34 (67%), the tickets
themselves 10 (20%), every graph run together 4 (8%), a later ticket 2 and CI 1.

### 1c. Introduced by x found by

Rows are in merge order. Columns: **self** the ticket's own tests or walk;
**later** a later ticket; **regr** the regression agent; **G1** first graph run
(MRC-16); **G17** graphs MRC-17 ran on its own fixes; **sweep** MRC-18's final
sweep; **eval** MRC-15; **f-up** follow-up investigation; **review**; **close**
close-out rehearsal; **epic** the epic agent; **CI** on Linux.

| Introduced by | self | later | regr | G1 | G17 | sweep | eval | f-up | review | close | epic | CI | total |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| MRC-5 (#484) | 2 | | | | | | | | | | | | 2 |
| MRC-8 (#485) | 2 | | | | | | | | 3 | | | | 5 |
| MRC-7 (#486) | | 1 | | | | | | | 5 | | | | 6 |
| MRC-10 (#487) | 1 | 1 | 4 | | | | | | 3 | | | | 9 |
| MRC-9 (#488) | 1 | | | | | | | 1 | 1 | | | 1 | 4 |
| MRC-12 (#489) | 1 | | | | | | | | 7 | | | 2 | 10 |
| MRC-13 (#490) | 1 | | | | | | | | 7 | | | 1 | 9 |
| MRC-11 (#491) | | | 2 | | | | | | 5 | | | | 7 |
| MRC-14 (#492) | 2 | | | | | | 1 | | 4 | | | 1 | 8 |
| MRC-16 (#494) | | | | 1 | | | 1 | | 2 | | | | 4 |
| MRC-17 (#498) | | | | | 2 | | | | | | | 2 | 4 |
| regression agent's own fix | | | 1 | | | | | | 1 | | | | 2 |
| MRC-0 (epic agent, plan) | 1 | | | | | | 1 | | | 4 | | | 6 |
| pre-existing on main | 5 | | 5 | 2 | | 1 | | | | 3 | 1 | 1 | 18 |
| external | 1 | | | 1 | 1 | | | | | | 1 | | 4 |
| total | 17 | 2 | 12 | 4 | 3 | 1 | 3 | 1 | 38 | 7 | 2 | 8 | 98 |

MRC-1, MRC-2, MRC-3, MRC-4, MRC-6 and MRC-15 introduced no counted defect.
None of the first six was given to the reviewer (section 3c), so that zero is
partly "not looked at".

### 1d. Severity by introducing ticket

| Introduced by | data loss | untrue record | wrong result | vacuous green | false red | cosmetic |
| --- | --- | --- | --- | --- | --- | --- |
| MRC-5 | | | 2 | | | |
| MRC-8 | | 3 | 2 | | | |
| MRC-7 | 2 | 1 | 3 | | | |
| MRC-10 | 1 | 2 | 3 | | 3 | |
| MRC-9 | | 1 | 3 | | | |
| MRC-12 | 3 | 4 | 1 | | 2 | |
| MRC-13 | 1 | 1 | 5 | 1 | 1 | |
| MRC-11 | 3 | 2 | | | 2 | |
| MRC-14 | | 2 | 3 | 2 | 1 | |
| MRC-16 | | 1 | 2 | | 1 | |
| MRC-17 | | 1 | 1 | | 2 | |
| regression agent's fix | | 1 | | 1 | | |
| MRC-0 | | 4 | | 1 | | 1 |
| pre-existing on main | | 1 | 5 | 2 | 9 | 1 |
| external | | | | | 4 | |

**The three tickets that introduced the most severe escapes:**

1. **MRC-12 (#489), mono-repo sync, publish and custody**: 3 data-loss paths
   (a checkout git cannot read is deleted; an ignored file somebody wrote goes
   with the worktree; the primary clone is removed under a home that links to
   it) and 4 untrue-record paths.
2. **MRC-11 (#491), `cache apply`**: 3 data-loss paths (a tree removed on a
   matching lock fingerprint although the parent's differs; a file added inside
   a claimed tree goes with it; a locally modified tree published into the
   shared store) and 2 untrue-record paths.
3. **MRC-7 (#486), the shared store**: 2 data-loss paths in `materialize`
   (non-atomic swap; it removes whatever stands at an output path), both then
   called by MRC-9 and MRC-11 before anything found them.

All 10 data-loss defects came from five tickets (MRC-7, 10, 11, 12, 13), every
one a ticket that deletes or moves a tree. Nine were found by the review and
one was recorded by its own ticket and left (DEF-MRC12-002). No unit test, no
graph and no CI job found any of them.

### 1e. Model drift (a separate class)

100 places where a ticket's PR said its code differs from the desired model,
from 13 PRs: MRC-2 16, MRC-1 10, MRC-7 10, MRC-10 10, MRC-11 10, MRC-5 9,
MRC-8 6, MRC-13 6, MRC-9 5, MRC-12 5, MRC-14 5, MRC-4 4, MRC-6 4. Each was
found by its own ticket and written in the PR body; MRC-15 collected them
(`../goals/GOAL-model-is-current/README.md`); the model pass (#497) disposed
them: modelled 44, already true 26, superseded by a later PR 8, not modelled 22
(`../model-pass/README.md`). Detection distance is 0 for all of them. Repair
distance is the whole epic: the model was brought to the code once, 3 to 16
merges after each difference was written down.

### 1f. Detection distance

Distance is the number of merges into the epic branch between the merge that
introduced a defect and the stage that found it. It is defined for the 68
counted rows introduced by a ticket of this epic.

| Population | n | median | max | mean |
| --- | --- | --- | --- | --- |
| all rows introduced in the epic | 68 | 4 | 9 | 3.7 |
| those that got past their ticket | 58 | 4 | 9 | 4.3 |
| skill-manager product defects that got past their ticket | 40 | 5 | 9 | |

The maximum, 9, is MRC-8's three review findings: merged 7th, reviewed after
the 16th merge. 17 counted rows were built on before they were found or
fixed (a later ticket called the defective code, copied the defective pattern,
wrote more nodes on the defective fixture, or merged under the red check);
`built_on` in each row says which. For most of the rest it is `not established`.

## 2. The joined table

One row per defect. `d` is the detection distance; `-` where the defect was
not introduced by a ticket of this epic. Rows marked *(nc)* are kept and not
counted. Rows marked *[plugin]* are in tla-spec-dev-plugin. The YAML has the
evidence for each `introduced by`, the pin, and the full `built_on` text.

| Id | Defect | Class | Severity | Introduced by | Found by | Fixed by | Earliest stage that could have caught it | d | Built on |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| REVIEW-5af03vkn-1 | a deferred cache class returns SKIPPED before the moved-pin check, so a moved pin is recorded over the old install | product | untrue record | MRC-8 (#485) | independent review | 5a919320 | an integration graph across both tickets; earliest at the first boundary after the second merged (the guard is honest-pins' pinMovedSince, epic #411) | 9 | no later ticket changed it; 9 merges on top |
| REVIEW-5af03vkn-2 | home clone drops any link at a class-tree path of the source, declared or not, without a word | product | wrong result | MRC-8 (#485) | independent review | afbf379f | independent review of the ticket's merge, run at the merge | 9 | not established |
| REVIEW-5af03vkn-3 | home clone --cache-profile cheap is recorded for a copy that has no parent | product | wrong result | MRC-8 (#485) | independent review | afbf379f | independent review of the ticket's merge, run at the merge | 9 | not established |
| REVIEW-vuyxxvcc-1 | shared-store materialize deletes each old output before moving the new one in; a failure part way leaves a half-swapped home | product | data loss | MRC-7 (#486) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 8 | yes: MRC-9 (uv/npm) and MRC-11 (cache apply) call the same materialize |
| REVIEW-vuyxxvcc-2 | text re-anchoring is a raw substring replace with no path boundary, so a sibling directory's path is rewritten | product | wrong result | MRC-7 (#486) | independent review | 9206e9fe | independent review of the ticket's merge, run at the merge | 8 | yes: every later shared class re-anchors through it |
| REVIEW-vuyxxvcc-3 *(nc)* | text files over 8 MiB are copied without re-anchoring and without a check | product | wrong result | MRC-7 (#486) | independent review | MRC-11 (already fixed when reviewed) | independent review of the ticket's merge, run at the merge | 8 | not established |
| REVIEW-vuyxxvcc-4 | a private re-run that fails over a materialized tree leaves a claim on the store entry | product | untrue record | MRC-7 (#486) | independent review | afbf379f | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 8 | not established |
| REVIEW-vuyxxvcc-5 | the store key is computed over the live unit root, which the build then writes into (*.egg-info), so the key moves | product | wrong result | MRC-7 (#486) | independent review | afbf379f | independent review of the ticket's merge, run at the merge | 8 | not established |
| REVIEW-vuyxxvcc-6 | materialize removes whatever stands at an output path, including content this home did not materialize | product | data loss | MRC-7 (#486) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 8 | yes: MRC-9 and MRC-11 call the same materialize |
| REVIEW-8iw2_xqs-1 | the store-removal effect can delete a mono-repo's whole checkout; the guard is only in the commands | product | data loss | MRC-10 (#487) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 7 | yes: MRC-12 built the custody rules beside it without closing this path |
| REVIEW-8iw2_xqs-2 | a member plugin that does not hold its flat name is registered with a harness under that name | product | wrong result | MRC-10 (#487) | independent review | 666b92cd | independent review of the ticket's merge, run at the merge | 7 | not established |
| REVIEW-8iw2_xqs-3 | a member install that fails is rolled back only in part: records, checkout and git worktree stay | product | untrue record | MRC-10 (#487) | independent review | 666b92cd; the kept partial result is DEF-MRC17-004 (open) | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 7 | not established |
| REVIEW-xbkjpfvl-1 *(nc)* | REFUTED: shared npm prunes a package's dependencies | product | none (not a defect) | MRC-9 (#488) | independent review | 9206e9fe (hardening only) | independent review of the ticket's merge, run at the merge | 6 | not established |
| REVIEW-xbkjpfvl-2 | a shared skill-script build reads the building home's tools/, and the entry's key does not cover what it read | product | wrong result | MRC-9 (#488) | independent review | open: DEF-MRC17-001 (design decision) | independent review of the ticket's merge, run at the merge | 6 | not established |
| REVIEW-be7kuo4r-1 | a checkout that is not a readable git repository passes every custody check and is deleted | product | data loss | MRC-12 (#489) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 5 | not established |
| REVIEW-be7kuo4r-2 | custody counts tracked and untracked files only; an ignored file somebody wrote is deleted with the worktree | product | data loss | MRC-12 (#489) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 5 | not established |
| REVIEW-be7kuo4r-3 | a member that cannot be unprojected is skipped and the repository's records are dropped anyway | product | untrue record | MRC-12 (#489) | independent review | 666b92cd | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 5 | not established |
| REVIEW-be7kuo4r-4 | home sync --to <project> merges into the developer's own PROJECT checkout | product | wrong result | MRC-12 (#489) | independent review | open: DEF-MRC17-002 (design decision; today's behaviour pinned in 666b92cd) | independent review of the ticket's merge, run at the merge | 5 | not established |
| REVIEW-be7kuo4r-5 *(nc)* | a home that links a mono-repo leaves no record, so the primary clone can be removed under it | product | data loss | MRC-12 (#489) | independent review | 666b92cd | independent review of the ticket's merge, run at the merge | 5 | not established |
| REVIEW-be7kuo4r-6 | a PROJECT-held repository is restated while sync resolves its targets, outside the program and its rollback | product | untrue record | MRC-12 (#489) | independent review | open: DEF-MRC17-003 (needs a new sync target kind) | independent review of the ticket's merge, run at the merge | 5 | not established |
| REVIEW-be7kuo4r-7 | publish commits and restates every member record before the push; a rejected push leaves records naming an unpublished commit | product | untrue record | MRC-12 (#489) | independent review | 666b92cd | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 5 | not established |
| REVIEW-be7kuo4r-8 | after a manifest refusal the record is rewritten to the old commit while the checkout stays at the new one | product | untrue record | MRC-12 (#489) | independent review | 666b92cd | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 5 | not established |
| REVIEW-hkhc5v67-1 | repo provision --cache link writes link into a home that has no parent | product | wrong result | MRC-13 (#490) | independent review | db7c2dae | independent review of the ticket's merge, run at the merge | 4 | not established |
| REVIEW-hkhc5v67-2 | --fix writes the workspace file before it checks the result, and inserts at the wrong indent | product | wrong result | MRC-13 (#490) | independent review | db7c2dae | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 4 | not established |
| REVIEW-hkhc5v67-3 | one cli-lock row for the runner although each mono-repo pins its own version | product | untrue record | MRC-13 (#490) | independent review | db7c2dae | independent review of the ticket's merge, run at the merge | 4 | not established |
| REVIEW-hkhc5v67-4 | runner steps run after a failed or rolled-back build program | product | wrong result | MRC-13 (#490) | independent review | db7c2dae | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 4 | not established |
| REVIEW-hkhc5v67-5 | placing the runner store discards a checkout entry that differs from the store's copy, on a name match | product | data loss | MRC-13 (#490) | independent review | db7c2dae | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 4 | not established |
| REVIEW-hkhc5v67-6 | every artifact list, repo show and repo env spawns the runner (5 spawns where 1); a hanging runner hangs a read | product | wrong result | MRC-13 (#490) | independent review | db7c2dae | independent review of the ticket's merge, run at the merge | 4 | yes: MRC-14 added a call on every checkout move (REVIEW-ua6s9qh9-2) |
| REVIEW-hkhc5v67-7 | the build nodes pass when provisioning fails with any of about 17 network-looking strings | test or graph-node | vacuous green | MRC-13 (#490) | independent review | 943ebe1a | independent review of the ticket's merge, run at the merge (a first run would have been green: the skip branch is the defect) | 4 | not established |
| REVIEW-lrn0efki-1 | cache apply removes a tree when the parent's differs, on a matching lock fingerprint alone | product | data loss | MRC-11 (#491) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 3 | not established |
| REVIEW-lrn0efki-2 | a file added inside a claimed skill-script tree is not seen as unattributed, and goes with the tree | product | data loss | MRC-11 (#491) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 3 | not established |
| REVIEW-lrn0efki-3 | private -> shared publishes a locally modified tree into the shared store under the install's key | product | data loss | MRC-11 (#491) | independent review | 9206e9fe | a data-loss checklist at the ticket (every delete or move path names what proves the tree is not unique), else review at the merge | 3 | not established |
| REVIEW-lrn0efki-4 | a materialized copy of an older store entry is called in sync on a slot-name match | product | untrue record | MRC-11 (#491) | independent review | 9206e9fe | independent review of the ticket's merge, run at the merge | 3 | not established |
| REVIEW-lrn0efki-5 | the transaction commit runs outside the rollback, so a failed discard undoes or misreports an applied class | product | untrue record | MRC-11 (#491) | independent review | 9206e9fe | a failure-path unit test at the ticket (the step after the one that fails), else review at the merge | 3 | not established |
| REVIEW-lrn0efki-6 *(nc)* | REFUTED: cache apply is classed READ although it writes | product | none (not a defect) | MRC-11 (#491) | independent review | 9206e9fe (pin only) | independent review of the ticket's merge, run at the merge | 3 | not established |
| REVIEW-ua6s9qh9-1 | home verify excuses the whole derived file once it names the parent's clone, so any other leak in it passes | product | vacuous green | MRC-14 (#492) | independent review | afbf379f; residue DEF-MRC17-009 (open) | independent review of the ticket's merge, run at the merge | 2 | yes: it is the over-broad half of DEF-MRC14-004's in-ticket fix; narrowing it broke mono.repo.worktree.home (MRC17-G2) |
| REVIEW-ua6s9qh9-2 | every checkout move now spawns the pinned runner to rewrite the derived file | product | wrong result | MRC-14 (#492) | independent review | db7c2dae | an integration graph across both tickets; earliest at the first boundary after the second merged | 2 | it is itself MRC-14 building on MRC-13's unbounded target read (REVIEW-hkhc5v67-6) |
| REVIEW-ua6s9qh9-3 | mono.repo.skt.status passes without running skt status when the plugin is absent | test or graph-node | vacuous green | MRC-14 (#492) | independent review | 943ebe1a | independent review of the ticket's merge, run at the merge (a first run on this host was green; on a host without the plugin it was green and blind) | 2 | yes: the fix turned it red on CI and hid a second node defect behind it (CI-SKT-STATUS-NOT-RUN) |
| REVIEW-ua6s9qh9-4 | [agent] paths are checked lexically; a link out of the checkout passes and is shown | product | wrong result | MRC-14 (#492) | independent review | db7c2dae | independent review of the ticket's merge, run at the merge | 2 | not established |
| REVIEW-gxejvsc8-1 *(nc)* | home repair's orphaned-record check lists only installed/*.projections.json, not a mono-repo member's ledger | product | untrue record | MRC-10 (#487) | independent review | afbf379f | independent review of the ticket's merge, run at the merge | 7 | not established |
| REVIEW-gxejvsc8-2 | the graph fixture derives agent directories from the store's parent, so a home directly under the operator's home would write there | test or graph-node | wrong result | MRC-16 (#494) | independent review | 943ebe1a | independent review of the ticket's merge, run at the merge | 1 | not established |
| REVIEW-gxejvsc8-3 | BindingStore.ledgerFiles swallows every IOException; the clone's 'could not list' warning is gone | product | wrong result | MRC-16 (#494) | independent review | afbf379f | independent review of the ticket's merge, run at the merge | 1 | not established |
| REVIEW-gxejvsc8-4 | the mono.repo.installed control now passes on any not_a_home refusal, including a misconfigured home | test or graph-node | vacuous green | regress-w6 (small-model fix) | independent review | 943ebe1a | independent review of the ticket's merge, run at the merge | - | not established |
| REGRESS-w6-1-1 | mono.repo.installed control read `repo list` on a directory that was not yet a home | test or graph-node | false red | MRC-10 (#487) | regression agent | 71b6bea9 (then tightened in 943ebe1a) | running the ticket's own new graph node once | 4 | not established |
| REGRESS-w6-1-2 | mono.repo.installed counted the projection ledger as a member record | test or graph-node | false red | MRC-10 (#487) | regression agent | 71b6bea9 | running the ticket's own new graph node once | 4 | not established |
| REGRESS-w6-2-2 | every home the mono-repo graph drives wrote one shared agent directory, so another home's install re-pointed the link the node read | test or graph-node | false red | MRC-10 (#487) | regression agent | 5918a291 (MRC-16) | running the ticket's own new graph node once | 4 | yes: MRC-12, MRC-13 and MRC-14 added ten nodes on the same fixture |
| REGRESS-w6-2-3 | home clone did not re-anchor a mono-repo member's projection ledger, then refused its own copy (SOURCE_AGENT_HOME) | product | wrong result | MRC-10 (#487) | regression agent | cf4a1681 (MRC-16); siblings in afbf379f (MRC-17) | a graph for the touched area, run at the ticket (home-clone over a mono-repo home), or running the ticket's own new graph node once | 4 | yes: MRC-12, MRC-13, MRC-14 each drive mono-repo homes; fixed in three bites (cf4a1681, 8d9019a5, afbf379f) |
| REGRESS-early-w3-1-2 | onboarding.bootstrapped required the clone to hold exactly the source's units; bootstrap-home.sh now installs the manifest-declared one too | test or graph-node | false red | pre-existing on main | regression agent | 540f94ed (regress/w6) | not catchable at the ticket (external or environment): the node went stale on plugin #290 (1ff6a32e, 2026-12-05), two days before dispatch; a main-branch sweep would have shown it | - | not established |
| REGRESS-early-w3-1-3 | sync.settles.scaffold.tree.does.not.strand.baseline returned a bare pass, which the SDK now refuses | test or graph-node | false red | pre-existing on main | regression agent | dd70748e (regress/w6) | not catchable at the ticket (external or environment): the SDK rule is plugin 3cb94ec4 (2026-11-11); identical on main | - | not established |
| MRC16-HOME-INTEGRITY-BARE-PASS | home.integrity.parent.survives.child.build returned a bare pass (same family as the row above) | test or graph-node | false red | pre-existing on main | first graph run (MRC-16) | 5e7c89f8 | not catchable at the ticket (external or environment): same plugin SDK rule; second occurrence of the family | - | not established |
| REGRESS-w6-2-8 | home.clone.toolchains.reprovisionable counted cache/applied-shape.json as toolchain content | test or graph-node | false red | MRC-11 (#491) | regression agent | a1a89925 (regress/w6) | a graph for the touched area, run at the ticket (home-clone is the graph for what MRC-11 changed) | 0 | the record is MRC-11's fix for MRC-8-DF-02 |
| REGRESS-w6-2-9 | lazy.clone.declares.without.building counted cache/applied-shape.json as a built cache tree | test or graph-node | false red | MRC-11 (#491) | regression agent | b37b4c5b (MRC-16) | a graph for the touched area, run at the ticket (artifact-dag) | 0 | not established |
| REGRESS-w6-2-5 | onboarding.projections.materialized compared a link target under /private/var with a root under /var | test or graph-node | false red | pre-existing on main | regression agent | a330d2e2 (MRC-16) | not established: the node is 1dbfcc64 (2026-08-01) and sat skipped behind onboarding.bootstrapped in every run this epic kept | - | not established |
| MRC16-BINDINGS-ORDER | home.clone.works.with.source.renamed read the first row of `bindings list`, which was directory order | test or graph-node | false red | MRC-16 (#494) | first graph run (MRC-16) | 8d9019a5 | caught at the ticket (MRC-16's own sweep, after its fix cf4a1681 sorted the listing) | 0 | not established |
| MRC16-WT-SLOW-NOTICE | onboarding.wt.contract.lines counted wt's stderr slow-run notice as a second answer line | test or graph-node | false red | pre-existing on main | first graph run (MRC-16) | f6371084 | not catchable at the ticket (external or environment): exposed by host load (one-minute load 10 to 43, DEF-MRC16-004) | - | not established |
| DEF-MRC16-001 | onboard graph red: deploy-helm's computeq install imports a name opentelemetry-sdk 1.46 removed | instrument or environment | false red | external | first graph run (MRC-16) | open | not catchable at the ticket (external or environment) | - | not established |
| DEF-EPIC-005 | *.global.home.untouched reads the operator's real ~/.claude, which a live agent session moves | instrument or environment | false red | pre-existing on main | regression agent | open (rerun) | not catchable at the ticket (external or environment) | - | not established |
| DEF-MRC16-004 *(nc)* | several graph nodes are sensitive to host load | instrument or environment | false red | pre-existing on main | first graph run (MRC-16) | open | not catchable at the ticket (external or environment) | - | not established |
| MRC17-G1 | a pruned tree kept its install record (the tree-records MRC-17 added for cache apply) | product | untrue record | MRC-17 (#498) | graphs run by MRC-17 on its own fixes | 1c38677c | caught at the ticket (artifact-dag, run by the ticket) | 0 | not established |
| MRC17-G2 | home clone refused a copy when the shared store stands inside the source home: the derived file's mention of the runner store read as a leak | product | wrong result | MRC-17 (#498) | graphs run by MRC-17 on its own fixes | ae1f7f9e | caught at the ticket (mono-repo, run by the ticket) | 0 | third fix on one seam: DEF-MRC14-004 -> REVIEW-ua6s9qh9-1 -> this |
| DEF-MRC18-001 | a toolchain download has no timeout; a stalled connection held `repo provision` for the node's 900 s, twice | product | wrong result | pre-existing on main | final sweep (MRC-18) | open | not catchable at the ticket (external or environment) (intermittent network; no fixture) | - | not established |
| MRC17-VOLUME-FULL | a mono-repo run in MRC-17 lost its verdict: the host volume filled after fifteen nodes had passed | instrument or environment | false red | external | graphs run by MRC-17 on its own fixes | none (rerun) | not catchable at the ticket (external or environment) | - | not established |
| REGRESS-w6-2-E1 | the regression agent claimed sync-settles passed; its reports say needs_full_run | process | untrue record | regress-w6 (small model) | regression agent | none (skt printed it; the caller read the reports) | caught at the ticket (skt's own check of the agent's claim) | - | not established |
| CI-UNIT-REFUSAL-ORDER | shared-store refusal named the first offending file the directory walk reached; APFS and ext4 walk in different orders | product | wrong result | MRC-9 (#488) | CI on Linux (epic PR); first signal: CI unit job on PR #488 itself: 1 failed (this case). The PR was merged 43 s after it was opened | 290c7a0 (MRC-18) | the CI unit job on the ticket's own PR, read before merge (it was red there) | 8 | no; 8 merges on top, each with the job red |
| CI-UNIT-T1 | MonoRepoSyncPublishTest asked the bare remote for skill/T-1-acme; the branch pushed is skill/t-1-acme | test or graph-node | false red | MRC-12 (#489) | CI on Linux (epic PR); first signal: CI unit job on PR #489 itself: 3 failed (this, the next row, and the MRC-9 case). Merged 36 s after it was opened | 290c7a0 (MRC-18) | the CI unit job on the ticket's own PR, read before merge (it was red there) | 7 | not established |
| CI-UNIT-T2 | the same, skill/T-2-acme | test or graph-node | false red | MRC-12 (#489) | CI on Linux (epic PR); first signal: CI unit job on PR #489 | 290c7a0 (MRC-18) | the CI unit job on the ticket's own PR, read before merge (it was red there) | 7 | not established |
| CI-UNIT-T19 | the same pattern copied into a new MRC-17 case, skill/T-19-acme | test or graph-node | false red | MRC-17 (#498) | CI on Linux (epic PR); first signal: CI unit job on PR #498: 4 failed | 290c7a0 (MRC-18) | the CI unit job on the ticket's own PR, read before merge (it was red there) | 0 | yes: MRC-17 copied the pattern from the two cases above, whose red on CI nobody had read |
| DEF-EPIC-001 | every graph job of every PR failed at :validationPlanGraph: the pinned public test-graph SDK has no upper bound on opentelemetry | instrument or environment | false red | external | epic agent (reading CI, running the tools) | 767a869c (MRC-18, bound added at provisioning); upstream open: DEF-MRC18-002 | reading CI on the first ticket PR and fixing the instrument before the second (it was recorded on PR #483 and fixed in the 19th merge) | - | yes: 18 merges landed with every graph job red |
| CI-MAVEN-THROTTLE | unit job died resolving org.slf4j:slf4j-api from Maven Central before any test ran | instrument or environment | false red | pre-existing on main | CI on Linux (epic PR); first signal: unit job on PR #479 (53 s) and PR #481 (1m6s) | none (later runs resolved) | not catchable at the ticket (external or environment) (#461 class; the cache was cold on a new branch) | - | not established |
| CI-SKT-STATUS-NOT-RUN | mono.repo.skt.status failed NOT RUN on the runner: a runner has no project home, so no plugin to run skt from | instrument or environment | false red | MRC-17 (#498) | CI on Linux (epic PR) | 78b6ef53 (#502) | running the node once under the runner's environment (CI=true, a base branch the fixture lacks) | 1 | not established |
| CI-MOON-BASE | mono.repo.build.first.home built nothing under CI=true: moon diffs against the PR's base branch, which the fixture repository does not hold | test or graph-node | false red | MRC-13 (#490) | CI on Linux (epic PR) | 04cd4b49 (#502): MOON_BASE=HEAD | running the node once under the runner's environment (CI=true, a base branch the fixture lacks) | 7 | not established |
| CI-NODE-ORDER | mono.repo.skt.status was registered ahead of the build nodes, so its failure hid theirs | test or graph-node | false red | MRC-14 (#492) | CI on Linux (epic PR) | 04cd4b49 (#502): registered last | running the node once under the runner's environment (CI=true, a base branch the fixture lacks) | 5 | not established |
| CI-LINT-TITLE | Lint PR title fails on every ticket PR: an 'MRC-n:' title has no release type | process | cosmetic | MRC-0 (epic agent) | close-out rehearsal | not changed for ticket PRs; #499 retitled | the first ticket PR | - | not established |
| GOAL-UV-TOOLS-PROBE-ORDER | agentic.cache.shared.uv.npm probed the second home's bytes after running the tool, and the first home's before: the reading compared unlike things | test or graph-node | untrue record | MRC-9 (#488) | follow-up investigation | 943ebe1a (MRC-17) | running the ticket's own new graph node once, read against a private install as a control | 6 | yes: MRC-16's reading, MRC-15's goal verdict, DEF-MRC15-001 and the PR body all carried the figure |
| DEF-MRC15-004a | deferred/MRC-14.yaml was not valid YAML (a summary starting with a backtick) | process | untrue record | MRC-14 (#492) | evaluation (MRC-15); first signal: CI unit job on PR #492 itself: FAIL results/epic-monorepo-cache/deferred/MRC-14.yaml, exit in 11 s, so no Java test ran on that PR | 112c2aa8, 8b85ef5a | the CI unit job on the ticket's own PR, read before merge (it was red there) | 2 | yes: #494 and #495 merged with the same job red in 13 s, so three PRs had no CI unit run at all |
| DEF-MRC15-004b | deferred/MRC-16.yaml was not valid YAML (same cause) | process | untrue record | MRC-16 (#494) | evaluation (MRC-15); first signal: CI unit job on PR #494 itself: 2 findings | 112c2aa8, 8b85ef5a | the CI unit job on the ticket's own PR, read before merge (it was red there) | 1 | yes: MRC-16 repeated MRC-14's mistake one merge later; the check that names it was red and unread |
| BACKLOG-AS-COMMENTS | backlog.yaml says findings: [] and carries its five epic findings as comments | process | untrue record | MRC-0 (epic agent) | evaluation (MRC-15) | open | validating the ledger when it is written | - | not established |
| PR-BODY-CLAIMS | the epic PR's body said 2,050 cases 0 failed (a local run) while CI read 4 failed, and 'disk met' while uv-tools missed its proposed target; its goal table predated the model pass | process | untrue record | MRC-0 (epic agent) | close-out rehearsal | MRC-18 (290c7a0) and the body's later edits | reading the PR's own checks before writing its validation section | - | not established |
| NO-CLOSE-RECEIPTS | no specs/tickets/MRC-n workspace was scaffolded, so close_tickets.py finds 0 close receipts for 17 tickets | process | untrue record | MRC-0 (epic agent) | close-out rehearsal; first signal: MRC-5-DF-03 (deferred, owner epic agent) | open (owner decision) | the first ticket: MRC-5-DF-03 said so on 2026-12-07 | - | yes: 16 more tickets were dispatched the same way |
| LEDGER-NOT-WHERE-GATE-READS | deferred ledgers live under results/, the disposition gate reads specs/desired_program_model/deferred_findings.yaml | process | vacuous green | MRC-0 (epic agent) | close-out rehearsal | open | plan scaffolding | - | not established |
| DEF-MRC1-001 | MC_program_promotion.cfg gives TLC no verdict in 1,800 s | instrument or environment | vacuous green | pre-existing on main | ticket's own tests or live walk | model pass (#497): PromotionBound | caught at the ticket (MRC-1's own TLC run); acted on 16 merges later | - | not established |
| DEF-MRC2-001 | TLC throws ArrayIndexOutOfBoundsException on GitHistoryInternal_probe_reach.cfg under -continue | instrument or environment | false red | external | ticket's own tests or live walk | open | caught at the ticket | - | not established |
| MRC-5-DF-01 | home clone wrote lazy_artifacts into every copy, so the home layer always decided five classes and the project layer never did | product | wrong result | MRC-5 (#484) | ticket's own tests or live walk; fixed by a later ticket, 2 merges on | MRC-8 (#485) | caught at the ticket (MRC-5's own reading of a cloned home) | 0 | yes: MRC-7 wrote a graph node that removed the key by hand (MRC-7-DF-04); the workaround was deleted when MRC-8 merged first |
| MRC-5-DF-02 | the tier default of lazy_artifacts was not a description layer; two readers ignored the description | product | wrong result | MRC-5 (#484) | ticket's own tests or live walk; fixed across two later tickets | MRC-8 (#485), residue MRC-11 (#491) | caught at the ticket | 0 | not established |
| MRC-8-DF-01 | cache describe reported pm lazy beside a populated pm/ | product | untrue record | MRC-8 (#485) | ticket's own tests or live walk; fixed 6 merges on | MRC-11 (#491) | caught at the ticket | 0 | not established |
| MRC-8-DF-02 | nothing recorded that a class was shaped as a link, so a link stayed 'declared' by coincidence | product | untrue record | MRC-8 (#485) | ticket's own tests or live walk | MRC-11 (#491): cache/applied-shape.json | caught at the ticket | 0 | its fix is the file that turned two existing nodes red (REGRESS-w6-2-8, -2-9) |
| MRC-9-DF-03 | the shared store copied a text file over 8 MiB without reading it | product | wrong result | MRC-7 (#486) | a later ticket; found by MRC-9, 2 merges on; fixed by MRC-11; found again by the review of #486 | MRC-11 (#491) | independent review of the ticket's merge, run at the merge | 2 | not established |
| MRC-9-DF-02 | a uv tool built into the store gets uv's long-path entry script | product | wrong result | MRC-9 (#488) | ticket's own tests or live walk | open | caught at the ticket | 0 | not established |
| DEF-MRC12-002 | the primary clone's 'a home links to it' refusal sees only homes the child-home registry can reach | product | data loss | MRC-12 (#489) | ticket's own tests or live walk; recorded at the ticket, fixed 7 merges on | 666b92cd (MRC-17), after the review found it again as REVIEW-be7kuo4r-5 | caught at the ticket: the ticket recorded it and left it | 0 | not established |
| DEF-MRC16-003 | home repair does not examine a mono-repo member's projection ledger | product | untrue record | MRC-10 (#487) | a later ticket; found by MRC-16, 6 merges on, while fixing its siblings | afbf379f (MRC-17), after the review found it again as REVIEW-gxejvsc8-1 | a graph for the touched area, run at the ticket | 6 | not established |
| DEF-MRC10-001 | two members with one bare name projected to one agent directory; the later install replaced the earlier link silently | product | wrong result | MRC-10 (#487) | ticket's own tests or live walk | fixed in the ticket | caught at the ticket | 0 | not established |
| DEF-MRC6-001 | install github:owner/repo#ref put the fragment into the clone URL | product | wrong result | pre-existing on main | ticket's own tests or live walk | fixed in the ticket (MRC-6) | caught at the ticket | - | not established |
| DEF-MRC14-004 | home verify walks cache/, so a child's derived file naming its parent's clone failed the clone | product | wrong result | MRC-14 (#492) | ticket's own tests or live walk | fixed in the ticket (a670034d); the fix was too broad (REVIEW-ua6s9qh9-1) | caught at the ticket (the ticket's one live walk) | 0 | yes: two more fixes followed on the same seam |
| MRC14-WALK-2 | after `repo provision` the derived file still said the runner was not provisioned | product | untrue record | MRC-14 (#492) | ticket's own tests or live walk | fixed in the ticket | caught at the ticket (the same live walk) | 0 | not established |
| DEF-MRC3-002 | `skill-manager install` into a scratch home starts a gateway nothing stops; it outlives the graph run | instrument or environment | wrong result | pre-existing on main | ticket's own tests or live walk | fixed for agentic-cache; open for other graphs | caught at the ticket (MRC-3 ran its graph) | - | not established |
| DEF-MRC3-003 | the goal's metric, a df -k delta, cannot be read on the host volume while other graphs run | instrument or environment | untrue record | MRC-0 (epic agent) | ticket's own tests or live walk | mitigated: dedicated volume | caught at the ticket (MRC-3 ran its graph three times) | - | not established |
| DEF-MRC3-001 | build.gradle.kts opened with a stale graph count | test or graph-node | cosmetic | pre-existing on main | ticket's own tests or live walk | fixed in the ticket | caught at the ticket | - | not established |
| DEF-EPIC-003-ASIDE *(nc)* | home clone logged 'could not re-anchor ... BindingSource PROJECT: not one of [...]' for two ledgers | product | wrong result | pre-existing on main | regression agent | open, uninvestigated | not established | - | not established |
| MRC-4-DF-04 *[plugin]* | both hook scripts read the session id from $CLAUDE_SESSION_ID, which the agent does not set; every log line said session=unknown and the dedup was keyed on it | product | wrong result | pre-existing on main | ticket's own tests or live walk | plugin PR #305 (4282c989) | caught at the ticket (MRC-4 read the hook log) | - | not established |
| PLUGIN-SKT-MOON-CWD *[plugin]* | skt moon did not keep the working directory for moon's ~ scope | product | wrong result | MRC-13 (#490) | ticket's own tests or live walk | plugin c19af70e, inside PR #307 | caught at the ticket | 0 | not established |
| SKT-TICKET-LIST-EPIC *[plugin]* | `skt ticket list --epic monorepo-cache` excludes all 20 worktrees as not part of the epic | product | wrong result | pre-existing on main | close-out rehearsal | open | not catchable at the ticket (external or environment) (first met at finalization) | - | not established |
| SKT-CLOSEOUT-DRAFT-ISSUE *[plugin]* | a new close-out draft starts with issue set while the plan does not merge, so the first rehearsal is BLOCKED | product | false red | pre-existing on main | close-out rehearsal | open | not catchable at the ticket (external or environment) | - | not established |
| SKT-REVIEW-LARGE-DIFF *[plugin]* | `skt agent run review` on the whole-epic diff (9.4 MB by the epic agent's account) failed before a session opened | instrument or environment | false red | pre-existing on main | epic agent (reading CI, running the tools) | worked around: nine per-merge reviews | not catchable at the ticket (external or environment) | - | not established |
| SKT-REGRESS-STOPS *[plugin]* | the regression agent stops every graph at its first escalation | instrument or environment | vacuous green | pre-existing on main | regression agent | worked around by an instruction on attempt 2 | not catchable at the ticket (external or environment) | - | not established |
| SKT-REGRESS-INTRODUCED-BY *[plugin]* | the regression agent's introduced_by was null on 11 of its 14 rows and its origin wrong on one | instrument or environment | untrue record | pre-existing on main | close-out rehearsal | open | not catchable at the ticket (external or environment) | - | not established |

## 3. What the large step made cheap, and what it made expensive

### 3a. Cheap because the step was large

- **First-run graph reds were fixed once.** The first graph runs on the
  integrated tree met 12 distinct reds (MRC-16's table): 10 in a node, 1 in the
  product, 1 in the environment. They were fixed in one ticket, 288 added and 64
  removed lines, merged 2 h 16 min after the last feature ticket. With a step
  of 1, the six reds that were not about any ticket of this epic (one node
  stale on a plugin change made before the epic, two bare-pass nodes, the
  `/private/var` comparison, the load-sensitive `wt` line, `onboard`) would
  have been met and diagnosed by whichever ticket ran that graph first, and
  `onboard` by every ticket that ran it.
- **Fixes that later tickets made free.** MRC-5-DF-01 was found by MRC-5 and
  fixed by MRC-8 two merges later with no ticket of its own. MRC-8-DF-01,
  MRC-8-DF-02, MRC-5-DF-02 and MRC-9-DF-03 were absorbed by MRC-11 the same
  way. None of those five needed a second fix.
- **One model pass.** 100 reported differences were disposed in one PR instead
  of 13 model closes.
- **One evaluation**, one set of goal readings (with the cost in 3b).
- **Graph runs.** The record holds three full default sweeps (MRC-16, MRC-15,
  MRC-18), one 15-graph sweep and two regression runs (18 and 9 graphs). A
  step of 1 would have held at least one touched-graph run per ticket on a
  host whose one-minute load was 10 to 43 while the tickets were being
  written.

### 3b. Expensive because the step was large

- **Review-class defects waited 1 to 9 merges and were built on.** 38 review
  findings arrived at once, after every feature ticket had merged. MRC-7's two
  `materialize` data-loss paths were under MRC-9 and MRC-11 by then; MRC-13's
  unbounded runner read had gained a call on every checkout move from MRC-14;
  MRC-10's member-ledger layout was under MRC-12, MRC-13 and MRC-14.
- **A 43-finding repair ticket.** MRC-17 changed 4,458 added and 268 removed
  lines in 57 files (2,223 added in `src/main`), 14 h 17 min of wall clock
  between the review and its merge (idle time inside that is not separable),
  and it was not itself reviewed.
- **Repairs reopened other failures.** This is the `validation-review.md`
  deep-review pattern, and it fired four times:
  - MRC-17's tier-1 fix left a pruned tree's install record behind (MRC17-G1);
    `artifact-dag` caught it.
  - One seam took three fixes: DEF-MRC14-004 (fixed in MRC-14, too broadly),
    REVIEW-ua6s9qh9-1 (narrowed in MRC-17, too far), MRC17-G2 (`ae1f7f9e`).
  - The member-ledger defect took three bites: `cf4a1681` (MRC-16), which
    changed a listing order and reddened an existing node (`8d9019a5`), and
    `afbf379f` (MRC-17) for the two siblings the first fix missed.
  - The regression agent's fix to `mono.repo.installed` loosened the control
    until it passed on any refusal (REVIEW-gxejvsc8-4); MRC-16's fixture fix
    added an unsafe path (REVIEW-gxejvsc8-2).
- **Four repair laps** to a green epic PR: MRC-16, MRC-17, MRC-18, #502.
  `step-sizing.md` section 6 allows two per layer before it stops calling a
  repair converging.
- **Nodes written blind.** Ticket agents wrote 24 graph nodes they never ran
  (MRC-5, 6, 7, 8, 9, 11: one each; MRC-10: 7; MRC-12: 3; MRC-13: 6; MRC-14: 2).
  **10 of the 24 needed a change (42%), for 8 distinct defects (0.33 per
  node).** By what would have shown them:

  | Defect | Nodes | A first local run would have shown it |
  | --- | --- | --- |
  | `mono.repo.installed`: control before a home exists | 1 | yes, red |
  | `mono.repo.installed`: projection ledger counted as a member record | 1 | yes, red |
  | `mono.repo.bare.name.ambiguous`: one shared agent directory | 1 | yes, red |
  | `agentic.cache.shared.uv.npm`: probe order | 1 | only with a private install as control; the node ran green and wrong |
  | build nodes pass on a network-looking failure | 6 | no: green and blind |
  | `mono.repo.skt.status` passes without running skt | 1 | no: green and blind |
  | build nodes build nothing under `CI=true` | 6 | only on a runner |
  | `mono.repo.skt.status` ahead of the build nodes, NOT RUN on a runner | 1 | only on a runner |

  So running each new node once would have removed 3 of the 8 for certain and
  a fourth with a control. The other four needed a reader or a runner. The
  other 14 nodes were not changed after they were written.
- **An untrue goal reading stood for a day.** The uv-tools figure (25,563
  private bytes, "195% more") came from a node that probed one home before
  running the tool and the other after. MRC-16 recorded it, MRC-15 judged a
  goal clause on it, DEF-MRC15-001 was filed on it, and the epic PR's body
  carried it. Like for like it is 4,314 against 8,653.
- **CI was red for the whole epic and nobody read it** (section 4f).

## 4. What each validation layer caught and missed

### 4a. Unit tests (2,050 cases at the end; 190 suites)

Caught: 3 counted rows at the ticket (DEF-MRC10-001, DEF-MRC6-001, the plugin's
`skt moon` working directory). Every feature PR's own body reports the suite
green on macOS.

Got past them: 49 of the 51 skill-manager product defects. By what would
have had to exist for a unit case to see each:

| Kind | Count | Example |
| --- | --- | --- |
| a delete or move path with no fixture that holds something worth keeping | 10 | pr-491 #1: the "link refused" test edited `install.sh` as well, so the fingerprint moved with the tree and the unsafe branch never ran |
| the step after the one that fails | 8 | pr-489 #7: no test rejected a push |
| cross-ticket and cross-epic interaction | 8 | pr-485 #1 (MRC-8's deferral against honest-pins' moved-pin guard); REGRESS-w6-2-3 (MRC-10's ledger layout against three older readers) |
| platform | 1 (and 3 test cases) | directory-walk order (APFS against ext4); a mixed-case branch name on a case-insensitive disk |
| the rest: a wrong result on a path no case drives | 22 | pr-490 #6: five runner spawns where one; MonoRepoBuildTest uses a fake moon |

The reviewer's own gap rows say the same in 78 lines ("No test exercises
...", "No test covers ..."); none was verified one by one.

### 4b. Graph nodes that had never run

Compiled with `jbang build`, which proves nothing a node asserts. Section 3b
has the rate. What the first runs caught that nothing else had: one product
defect (REGRESS-w6-2-3). What they could not catch: the 7 nodes that were
green and blind until the review read them.

### 4c. The small-model regression agent (`skt regress`, CLAUDE_haiku)

| | early-w3 attempt 1 | w6 attempt 1 | w6 attempt 2 |
| --- | --- | --- | --- |
| mode | report-only | fix | fix |
| graphs asked / run | 18 / 18 | 9 / 1 | 9 / at least 6 |
| verdict | escalated | escalated | escalated |
| wall | 43 min 9 s | 1 min 37 s | 30 min 29 s |
| cost | $0.047 | $0.023 | $0.358 |
| rows | 3 | 2 | 9 |
| fix commits / lines | 0 | 0 | 4 / 60 of a 60-line budget |

Total: $0.43, 75 minutes, 14 rows for 9 distinct reds, 4 fixes.

- Its red/green reading was right every time but one (it claimed sync-settles
  passed where the reports said `needs_full_run`; `skt` printed the
  disagreement).
- It stopped all nine graphs at the first escalation on attempt 1, so a 97 s
  run reported eight graphs `not_run`. An instruction on attempt 2 worked
  around it.
- The 60-line budget was spent after four node fixes. The other five reds
  were escalated: three node defects (one the same kind it had just fixed),
  one product, one environment. MRC-16 did those by hand.
- Its attribution was not usable as written: `introduced_by` null on 11 of 14
  rows; origin `product` on a red whose fix went into the node; origin
  `unknown` on four.
- One of its four fixes weakened a check (REVIEW-gxejvsc8-4). The brief
  forbids that; the review found it.

### 4d. The independent review (`skt agent run review`, CLAUDE_haiku)

| | |
| --- | --- |
| attempted on the whole epic diff | failed in 9 ms before a session opened (attempt `wcaw08_d`); the epic agent's account is that the diff was 9.4 MB |
| run instead | 9 per-merge reviews: #485 to #492 and #494 |
| cost | $4.31; 13 min 8 s of agent time; 15 minutes of wall clock |
| findings | 43, and 78 gap (BLIND) rows |
| confirmed and fixed | 37 of 43 (86%) |
| real | 41 of 43 (95%): 37 fixed, 3 deferred as design decisions, 1 already fixed by MRC-11 |
| refuted | 2 (pr-488 #1 by a live npm run; pr-491 #6 on a misread table) |
| per real finding | about $0.11 and 19 s |

It found 34 of the 51 skill-manager product defects and 9 of the 10 data-loss
paths. What it did not find, inside diffs it was given: the two platform
dependences in #488 and #489, the probe order in #488, the moon base revision
in #490 (`missed_by` in those rows). What it was never given: #479 to #484,
#495, #497, #498, #501, #502 and the plugin's five PRs. The record does not
say why the first six merges were left out.

### 4e. The model

The model stated invariants the code did not have, and TLC was green over
them. The rows that change what the model says is possible are listed in the
evaluation: mode `none` still runs (the model's `MayRun` excludes it); a
declared link may be absent; `MaterializeFromSharedStore` can refuse; `pm` is
never shared; `ApplyCacheDescription` does not move `repos`; four invariants
the MRC-11 assignment names (`ApplyNeverDeletesUniqueContent` among them)
were in no module. That last one matters here: the property whose absence
produced MRC-11's three data-loss paths was named in the assignment and
existed in no checked model while the code was written. No model check found
a code defect in this epic. The model found one instrument defect in itself
(DEF-MRC1-001, a configuration that never terminates), at the first ticket,
fixed 16 merges later.

### 4f. CI

It caught everything it could and nobody read it until the epic PR.

| PR | Ticket | Open to merge | Unit job | What it said |
| --- | --- | --- | --- | --- |
| #479 | MRC-2 | 26 min | fail, 53 s | Maven Central: could not resolve slf4j-api; no test ran |
| #480 | MRC-1 | 37 s | pass | |
| #481 | MRC-4 | 9 min 35 s | fail, 1 min 6 s | Maven Central again; no test ran |
| #482 to #485, #487 | MRC-3, 6, 5, 8, 10 | 45 s to 7 min 33 s | pass | |
| #486 | MRC-7 | 7 min 36 s | not listed by `gh pr checks` | |
| #488 | MRC-9 | 43 s | **fail** | 1 failed: the walk-order refusal case this PR added |
| #489 | MRC-12 | 36 s | **fail** | 3 failed: that one and the two mixed-case branch cases this PR added |
| #490, #491 | MRC-13, 11 | 54 s, 12 min 35 s | fail | the same 3 |
| #492 | MRC-14 | 47 s | fail, 11 s | `deferred/MRC-14.yaml` is not valid YAML; the Java suite never started |
| #494, #495 | MRC-16, 15 | 41 s, 54 s | fail, 13 s | 2 invalid YAML files; the Java suite never started |
| #497 | model pass | 33 s | fail | the same 3 |
| #498 | MRC-17 | 26 s | fail | 4 failed: the 3 and a new case copying the mixed-case pattern |
| #501, #502 | MRC-18 | | pass | |

- Median time from opening a ticket PR to merging it: 51 s (18 PRs). The unit
  job takes over two minutes. 12 of 18 were merged before it could finish.
- The four "Linux failures that reached the epic PR" were red on the PR that
  introduced them: #488 for one, #489 for two, #498 for the fourth. They then
  rode 8, 7 and 0 merges.
- From #488 on, every ticket PR's unit job was red. On #492, #494 and #495 it
  died in 11 to 13 s on a YAML file, so those three PRs had no CI unit run.
- Every graph job on every PR failed at plan time (DEF-EPIC-001), recorded on
  #483 and left. With two standing red checks (that and `Lint PR title`) on
  every PR, a third red check was not a signal.
- After MRC-18 fixed provisioning, CI found three more in two laps: a node
  that needs the plugin on a runner, a build node that builds nothing under
  `CI=true`, and the registration order that hid the second behind the first.

### 4g. Evaluation, close-out rehearsal, manual pass

- **Evaluation (MRC-15)** found the invalid ledgers (already red in CI) and
  that the backlog's findings were comments. It reported the uv-tools figure
  as read and did not question it.
- **Close-out rehearsal** (`skt closeout`, CLAUDE_sonnet, $1.25, 8 min 9 s)
  was the first reader of the epic PR's checks: it found the four unit
  failures, the missing close receipts, the ledger the disposition gate could
  not see, two `skt` defects, and three claims in the PR body the instruments
  did not support.
- **Manual pass**: not in the record yet (section 9).

## 5. Cost of the run, as far as the record shows it

| | |
| --- | --- |
| dispatch (plan commit `9fdbec97` recording issues, branches, worktrees) | 2026-12-07 16:48 UTC |
| first ticket PR opened (#479) | 17:16 |
| last feature ticket merged (#492, MRC-14) | 21:20, 4 h 32 min after dispatch |
| MRC-16 merged | 23:36 |
| MRC-15 merged | 2026-12-08 01:32 |
| review run | 01:32 to 01:47 |
| model pass merged | 02:25 |
| MRC-17 merged; epic PR #499 opened | 16:04 |
| MRC-18 merged | 18:19 |
| #502 merged | 19:04 |
| epic PR checks green (run 48137761285) | 19:16, **26 h 28 min after dispatch** |

- Writing the 14 feature tickets took 17% of the wall clock; validating and
  repairing them took the other 83% (21 h 56 min, with an unknown amount of
  idle time overnight).
- **Merges the plan did not have: 5 on 15 planned tickets** (MRC-16, MRC-17,
  MRC-18, the model pass, #502).
- **Rework ratio.** The feature tickets MRC-3 to MRC-14 added 37,097 lines
  under `src/`, `test_graph/` and `.github/` (18,628 in `src/main`). MRC-16,
  MRC-17, MRC-18 and #502 then changed 4,616 lines there (4,288 added, 328
  removed): **12.4%**. Counting only files first written in this epic: 3,442
  lines, 9.3%. In `src/main` alone: 2,548 lines against 18,628, **13.7%**.
  About 1,580 of the added lines are tests, nearly all MRC-17's new pins. The model
  pass changed 5,655 added and 408 removed lines against the 8,901 that MRC-1
  and MRC-2 added.
- Subagent spend on record: regression $0.43, review $4.31, close-out $1.25.
  Ticket and epic agents' tokens are not in the record.

## 6. Step size

The recommendation, the rules and the plan fields are in `step-size.md`. In
brief:

- **skill-manager: decrease.** From one step of 14 feature tickets to three
  (7, 2, 5), with review at every merge and CI read on every PR whatever the
  step. Trigger: repairs reopened other product failures four times, and
  there were four repair laps.
- **tla-spec-dev-plugin: hold.** No defect was found after merge in the code
  the epic changed there, and nothing was looking.

### Delivery velocity and step size (the block `human-review.md` 3.5 asks for)

| | |
| --- | --- |
| reviewer / verifier | review and regression: CLAUDE_haiku through meta-harness (version unknown); close-out: CLAUDE_sonnet; ticket and epic agents: Claude Fable 5.2 by the commit trailers |
| step | epic: 14 feature tickets, 1 boundary |
| reds at the boundary, by origin | first graph runs: node 10, product 1, environment 1. Review: product 34 real, node 4. CI: product 1, test 3, node 2, provisioning 1, environment 1 |
| product escapes after the boundary | 2, both regressions in the boundary's own repairs (MRC17-G1, MRC17-G2), both caught by graphs. Manual pass: unknown |
| laps to green | 4 (MRC-16, MRC-17, MRC-18, #502) |
| escalations | regression agent 3 of 3 attempts; close-out 6 |
| repair cost, product | MRC-17: 2,223 added lines in `src/main`; MRC-16: 57; MRC-18: 21 |
| repair cost, validation | nodes and CI: 411 changed lines under `test_graph/`, 69 under `.github/` |
| wall time | 26 h 28 min dispatch to green; 4 h 32 min of it writing |
| tokens | unknown for ticket and epic agents |
| did review coverage support this batch | no: one review point for 14 tickets could not take the diff at all, and 9 of 20 merges were reviewed |
| decision | decrease (skill-manager), hold (plugin) |

## 7. Workflow and tool defects the epic exposed

From the close-out agent's `improvements`, the ledgers and this reading. Each
is a row in `attribution.yaml` unless marked.

| # | Defect | Where the fix belongs | Row |
| --- | --- | --- | --- |
| 1 | No per-ticket spec workspace was scaffolded, so 17 tickets have 0 close receipts; seen by MRC-5 on day one, met at finalization | git-epic-workflow: refuse dispatch of a ticket with no workspace, or declare an epic-held-model close path | NO-CLOSE-RECEIPTS |
| 2 | Deferred ledgers were kept under `results/`, where the disposition gate does not read; 59 findings were never evaluated | spec-double-2 `disposition.py`, or plan scaffolding | LEDGER-NOT-WHERE-GATE-READS |
| 3 | Two ledgers were invalid YAML for 3 merges; `backlog.yaml` holds its findings as comments | validate a ledger when its PR merges (CI already does; read it) | DEF-MRC15-004a, -b; BACKLOG-AS-COMMENTS |
| 4 | `skt ticket list --epic` does not recognise the epic's 20 worktrees | skt | SKT-TICKET-LIST-EPIC |
| 5 | The review cannot take a large diff, and fails without saying so | skt / meta-harness: refuse by name over a size, or chunk per merge | SKT-REVIEW-LARGE-DIFF |
| 6 | The regression agent stops every graph at the first escalation | skt regress brief | SKT-REGRESS-STOPS |
| 7 | The regression agent's `introduced_by` and `origin` are unreliable, and a new node file reads as "no verified change" | skt `regress_cases.md` | SKT-REGRESS-INTRODUCED-BY |
| 8 | A new close-out draft is BLOCKED on its first rehearsal (issue set, plan does not merge) | skt | SKT-CLOSEOUT-DRAFT-ISSUE |
| 9 | Ticket PRs were merged in a median 51 s, before any check could report | git-epic-workflow merge step: read the unit job | not a row: it is how six rows escaped |
| 10 | A recorded instrument defect (DEF-EPIC-001) had no owner and no ticket until the 19th merge | `step-sizing.md` 6a: an instrument fix goes in the next batch | DEF-EPIC-001 |
| 11 | `validation.when: step` tells a ticket not to run even the node it just wrote | `step-sizing.md` section 0 | section 5 rule 1 |
| 12 | The plan and the issue assignment blocks name different TLA conflict keys (three tickets said so) | plan scaffolding | MRC-5-DF-03, MRC-8-DF-03 (ledgers) |
| 13 | The review was run on 9 of 20 merges; the largest repair (MRC-17) and the plugin were not reviewed | epic agent | BLIND row |

## 8. Dispositions this record would propose (none was applied)

No `skt agent dispose` or `skt agent miss` was run and no ledger was edited.

| Rows | Proposal |
| --- | --- |
| REVIEW-* (43) | 37 `confirmed`; REVIEW-xbkjpfvl-1 and REVIEW-lrn0efki-6 `refuted`; REVIEW-vuyxxvcc-3 `duplicate` (MRC-9-DF-03, fixed by MRC-11); REVIEW-xbkjpfvl-2, REVIEW-be7kuo4r-4 and -6 `confirmed` and carried as DEF-MRC17-001, -002, -003. Two more are `confirmed` and also restate a ledger row: REVIEW-be7kuo4r-5 (DEF-MRC12-002), REVIEW-gxejvsc8-1 (DEF-MRC16-003) |
| REVIEW attempt `wcaw08_d` | `instrument`: the whole-epic diff never reached a reviewer |
| REVIEW-*-G* (78 gap rows) | leave pending; none was verified |
| REGRESS-early-w3-1-1, REGRESS-w6-2-6 | `confirmed`, origin environment, one row (DEF-EPIC-005) |
| REGRESS-early-w3-1-2 | `confirmed` with the origin corrected from product to instrument; REGRESS-w6-2-4 `duplicate` |
| REGRESS-early-w3-1-3 | `confirmed`; REGRESS-w6-2-7 `duplicate` |
| REGRESS-w6-1-1, -1-2 | `confirmed`; `introduced_by: MRC-10` is right (the node file is MRC-10's); REGRESS-w6-2-1 `duplicate` |
| REGRESS-w6-2-2 | `confirmed`, origin instrument, introduced by MRC-10 |
| REGRESS-w6-2-3 | `confirmed`, origin product, introduced by MRC-10 |
| REGRESS-w6-2-5 | `confirmed`, origin instrument, pre-existing |
| REGRESS-w6-2-8, -2-9 | `confirmed`, origin instrument, introduced by MRC-11's `applied-shape.json` |
| agent error w6-2-E1 | `confirmed`: the reports do say `needs_full_run` |
| `skt agent miss`, review `xbkjpfvl` (#488) | CI-UNIT-REFUSAL-ORDER and GOAL-UV-TOOLS-PROBE-ORDER were inside the diff it read |
| `skt agent miss`, review `be7kuo4r` (#489) | CI-UNIT-T1, CI-UNIT-T2 |
| `skt agent miss`, review `hkhc5v67` (#490) | CI-MOON-BASE |
| `skt agent miss`, review `ua6s9qh9` (#492) | CI-SKT-STATUS-NOT-RUN, CI-NODE-ORDER |
| `skt agent miss`, regress `w6-2` | REVIEW-gxejvsc8-4: its own fix `71b6bea9` weakened a control |
| DEF-EPIC-003, -004 | close as fixed (`540f94ed`, `dd70748e`); DEF-EPIC-001 fixed in this repository by `767a869c`, carried upstream as DEF-MRC18-002; DEF-EPIC-002 fixed by the model pass |
| DEF-MRC12-002, DEF-MRC16-003 | close as fixed by MRC-17 (`666b92cd`, `afbf379f`) |
| DEF-MRC15-001 | restate: the figure was a measurement defect; like for like the class is 50% lower, against a proposed 90% |
| DEF-MRC15-004 | close as fixed (`112c2aa8`, `8b85ef5a`) |

## 9. Manual acceptance

**PLACEHOLDER.** `results/epic-monorepo-cache/manual-acceptance/` did not
exist on `origin/epic/monorepo-cache` when this was committed; a manual pass
was running. This record therefore has **no manual-pass row**, the *manual
pass* line in 1b is empty, and "product escapes after the boundary" in section
6 is `unknown`. When the record lands, each defect it found that a graph
missed is a CATCH with `channel: operator-doing-the-work` and a BLIND for the
green that could not see it (`finalize.md` 2c), and the step-size decision
should be read again: a blocking or major manual escape in a reviewed area is
a decrease trigger of its own.

## 10. What this record does not establish

- **One epic, one data point.** Batch size was chosen, not varied. The
  comparison with a step of 1 in section 3 is an argument from which check
  would have fired, not a measurement.
- **Agents' own reports are part of the evidence.** Every "green on macOS",
  every MRC-17 verdict ("confirmed-fixed, red before") and every MRC-16 origin
  call is the fixing agent's. This record re-derived the introducing ticket
  and the CI results; it did not re-run a test or re-read each fix.
- **Severity is this record's reading** of each finding's text, on six values.
  The ledgers use two other scales.
- **No denominators per area.** A ticket with many rows may be a ticket that
  was read closely. MRC-1 to MRC-6 were not reviewed at all.
- Not established: why the first six merges were not reviewed; what made
  `onboarding.projections.materialized` newly red; who asked for the uv-tools
  follow-up; the cause of the clone's "could not re-anchor ... BindingSource
  PROJECT" line (DEF-EPIC-003's aside); why MRC-14's live walk cloned a
  mono-repo home without meeting REGRESS-w6-2-3; why `gh pr checks 486` lists
  no unit job; idle against working time overnight; ticket and epic agent
  cost; the 9.4 MB size of the whole-epic diff (the epic agent's figure, not
  in a file).
- No TLA+ anchor was placed (`anchor: UNDECIDED` for every row), and the 78
  review gap rows were not read one by one.
- The plugin count is a floor. See `step-size.md`.
