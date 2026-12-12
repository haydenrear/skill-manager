# Step size after monorepo-cache: the decision for the next epic's plan

From `README.md` beside this file (section numbers below are its) and
`attribution.yaml`. Form: git-epic-workflow `references/step-sizing.md`
sections 3, 5 and 6. One epic, one data point: section "Limits" at the end.

## What was run

`step=epic`: 14 feature tickets written with the unit suite only, 24 graph
nodes written and not run, the review gate waived, one boundary. Then 5
merges the plan did not have, 4 repair laps, 26 h 28 min from dispatch to a
green epic PR, of which 4 h 32 min was writing.

## skill-manager: DECREASE

**Trigger** (`step-sizing.md` section 6, second bullet: a deep-review trigger
on product repairs). Repairs reopened other product failures four times:
MRC-17's tier-1 fix (MRC17-G1); one `home verify` seam fixed three times
(DEF-MRC14-004, REVIEW-ua6s9qh9-1, MRC17-G2); the member-ledger defect fixed
in three bites across MRC-16 and MRC-17; a regression-agent fix that weakened
the check it repaired. Four laps where section 6 allows two.

**Not the trigger.** The 12 first-run graph reds: 10 were node defects, fixed
once in 2 h 16 min. That is the step working, and instrument faults never
shrink a batch.

**Binding constraint: review capacity, not verification.** Review found 34 of
51 product defects and 9 of 10 data-loss paths; all graph runs together found
4. One review point for 14 tickets could not take the diff at all.

**Provisional batch: three steps of 7, 2 and 5 tickets** (half of 14, with
the two coupled foundations alone, as section 6 prescribes), for work shaped
like this epic:

| Step | Tickets (this epic's, as the shape) | Why the boundary is here |
| --- | --- | --- |
| A | model and baseline tickets, hooks, subpath install, cache description, clone shaping (MRC-1 to 6, MRC-8) | independent items, plus one coupled pair that the tickets handled themselves (MRC-5-DF-01, found by MRC-5, fixed by MRC-8, no second fix) |
| B | the shared store's core and the mono-repo checkout (MRC-7, MRC-10) | the two foundations. They introduced 15 defects, 3 of them data loss, and five later tickets built on them before anything looked: MRC-9 and MRC-11 call MRC-7's `materialize`; MRC-12, 13 and 14 sit on MRC-10's ledger layout and graph fixture |
| C | everything that builds on B (MRC-9, 11, 12, 13, 14) | 5 items on separate files once B is fixed |

So: a boundary **after the cache-description tickets**, one **after the
shared store's core and before anything else uses it**, and one **after the
mono-repo checkout and before the sync, build and derived-data tickets**.

**Rules that hold inside a ticket whatever the step.** Each has rows behind it.

1. **Run each new graph node once before the PR opens**, and each node that
   reports a measurement once against a control. 24 nodes were written blind;
   10 needed a change, for 8 defects; 3 would have been red on a first run and
   a fourth wrong against a control. This amends `validation.when: step`,
   which today tells a ticket not to run the node it just wrote. It is one
   node, not a graph.
2. **The CI unit job is green on the ticket PR before it merges.** The four
   Linux failures were red on the PRs that introduced them (#488, #489, #498)
   and rode 8, 7 and 0 merges. Ticket PRs were merged a median 51 s after
   opening; the job takes over two minutes. From #488 on, no ticket PR had a
   green unit job, and on three of them an invalid YAML ledger stopped the job
   before a test ran.
3. **CI is green at dispatch, and an instrument red gets an owner at the next
   merge.** DEF-EPIC-001 made every graph job red on every PR; it was recorded
   on the fifth PR (#483) and fixed in the 19th merge.
4. **A data-loss checklist in any ticket that deletes or moves a tree.** For
   each such path the PR names: what proves the tree is not the only copy; the
   unit case in which it is the only copy and survives; what happens when the
   step after the delete fails. All 10 data-loss defects came from the five
   tickets that delete or move trees (MRC-7, 10, 11, 12, 13); no test, graph
   or CI job found one.
5. **Independent review at each merge, on that merge's diff.** Not per epic:
   the whole-epic diff failed before a session opened. Per merge it cost $0.48
   and 88 s on average, and 41 of its 43 findings were real. Run at the merge,
   the 38 findings' distances of 1 to 9 merges become 0. Review the repair
   tickets and the plugin's PRs too: MRC-17 (4,458 lines) was not reviewed.
6. **The graph for an area a ticket changes runs at that ticket** when the
   ticket changes what an existing node asserts on. MRC-11 added
   `cache/applied-shape.json`; two existing nodes asserting an empty `cache/`
   went red at the boundary.
7. **A ledger written by a ticket parses when its PR merges**, and the
   deferred ledger lives where the disposition gate reads it.

**Plan fields** (`step-sizing.md` section 5):

```yaml
review_policy:
  cadence: milestone
  milestones: [<wave closing A>, <wave closing B>, <last wave>]
  gate: false
planning_rules:
  validation_acceleration_rule: >
    step=7,2,5: graphs, TLC, spec closes and one review artifact at each
    milestone. Inside a step a ticket runs repository_unit, runs each graph
    node it adds once, and merges only on a green CI unit job. skt agent run
    review runs on every merge, plugin PRs included.
```

`depends_on` from every step-C ticket to the step-B ticket it builds on.

**Falsified if** step B's boundary finds nothing the per-merge review and the
node runs had not already found. Then merge B into C at the next plan.
**Next review:** the boundary after step A.

**What would have to be true to keep a whole-epic step.** All of:

- per-merge review and rules 1 to 4 run inside it (the step then covers graph
  sweeps, spec closes and evaluation only, which is what it amortized well);
- no ticket in the step builds on a store, record layout or graph fixture
  that another ticket in the same step introduces, or that pair shares a
  boundary of its own;
- CI is green at dispatch and stays read;
- the previous boundary converged in at most two laps with no repair
  reopening another failure.

By `step-sizing.md` section 6, the earliest increase is after one clean review
point at the reduced size.

## tla-spec-dev-plugin: HOLD

**Evidence.** Five plugin PRs (#305 to #309), 3,450 added lines, one per
skill-manager ticket that needed `skt`. Defects found after merge in the code
they changed: 0. Found inside the tickets: 2 (the hook scripts' session id,
which predates the epic; `skt moon`'s working directory).

**Why that is a hold and not an increase** (section 7: low counts with weak
coverage mean "not looked at"):

- no plugin PR was given to the reviewer, which found 67% of the product
  defects in the other repository;
- the plugin PRs' checks are DCO and GitGuardian; no test job is listed;
- the one graph node that reads the epic's new `skt` output passed without
  running it until MRC-17, and first ran against the real plugin on CI in
  #502, against a pinned sha;
- `session-hooks` is opt-in and ran three times at the end, green.

What the epic did find in the plugin was older code met for the first time at
this step size: `skt ticket list --epic`, the close-out draft's default, the
review's diff limit, the regression agent stopping at its first escalation
and its unreliable `introduced_by` (5 rows). And plugin changes made before
the epic reddened three skill-manager nodes that nothing had run since.

**Controls.** Keep one plugin PR per ticket, in the same step as that ticket.
Add: review on each plugin merge; `session-hooks` and `mono.repo.skt.status`
at every boundary whose step holds a plugin change; the `skt` pytest suite as
a check on the plugin PR. **Falsified if** the first reviewed plugin merge
returns findings at skill-manager's rate (4 to 5 real findings per merge);
then the plugin takes the skill-manager decision. **Next review:** the first
boundary that holds a plugin change.

## Limits

- One epic. The step was chosen, not varied; "would have caught" is which
  check would have fired, not a measurement.
- The fixing agents' own verdicts are part of the evidence.
- The manual acceptance pass had not landed when this was written. A blocking
  or major manual escape in a reviewed area is a decrease trigger of its own;
  read this again when it lands.
- Reviewer and verifier were CLAUDE_haiku through meta-harness, version
  unknown. A change of either holds the size and recalibrates.
