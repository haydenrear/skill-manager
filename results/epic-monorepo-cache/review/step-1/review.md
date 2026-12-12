# Step-1 review: name the cases (wave 14-15, revision 8)

- Range: `base=99d03634` (plan at schedule revision 8) to `tip=4861d3e2`, plus
  this review's own commit (model reconciliation, plan statuses).
- Merged in promotion order:
  - MRC-26 #530 → 46196586
  - MRC-27 #531 → 17e0aa3b
  - MRC-28 #533 → 3365bea1
  - MRC-29 #532 → 4861d3e2
- 95 files, +20,855 / -1. `src/main` changed only by generated code: `WtaCase.java`.
- Gate: `review_policy` milestone, gate true. **Step 2 (MRC-30..33) is not
  dispatched until the owner answers §5.**

## Validation at the boundary (on 4861d3e2 + this commit)

| check | result | evidence |
| --- | --- | --- |
| `agentic-cache` graph, via the lock wrapper | PASSED, 414 s; sweep `20261212-063642`: selected=executed=passed=1 | `test_graph/build/validation-sweeps/20261212-063642/sweep.json` (local) |
| `run_tlc.sh WorktreeEngine`, before reconciliation | 9/9 as declared | scratch log |
| `run_tlc.sh WorktreeEngine`, after reconciliation | 9/9 as declared; engine passes with 552,997 distinct states in 197 s; 7 regressions violate `NoSilentLoss`; probe 8/8 | `step-1/tlc.txt`, `step-1/tlc/` |
| `uv run pytest wta/tests` | green | — |
| `gen_catalog.py --check` | 50 cases; 3 generated files current | — |
| ticket CI, per PR | unit tests green on all four; #532 `agentic-cache` green on rerun (first attempt hit a Maven Central 429 before running) | PR checks |
| independent review | 2 reviewers, distinct focus, read-only (the `skt agent run review` runner could not start: `meta-harness` is not on PATH) | §3 |

## 1. Hot spots

- **`wta/tests/properties/judge.py`** (MRC-28). Every per-case number in the
  baseline passes through its precedence ladder; reviewer A's main finding is
  here.
- **`specs/program_model/WorktreeEngine.tla`** (MRC-27, then this review). The
  case-id reconciliation and the MAN3-2 isolation are epic-agent edits.
- **The `agentic-cache` graph** (MRC-29 `unitsRow`). It is the instrument of
  GOAL-child-home-shares-units, and its fixture cannot yet show the goal (§3 B1).
- Not contended: the four tickets' conflict keys were disjoint, and every merge
  was clean (`git merge-tree`).

## 2. Decisions made implicitly, and guardrails overridden

- **MAN3-1, -2 and -6 are not found by random generation** (MRC-28). The ticket
  recorded this as a harness gap and checked expressibility by replaying
  MRC-27's traces (6/6). This is a measurement shortfall, not a pass. It is
  carried to §5 Q2.
- **The units baseline was taken on a fixture whose units are not git
  repositories** (MRC-29). The ticket says so and chose not to change the
  fixture. The result is that the goal's metric reads "0 own stores" today for
  the wrong reason (§5 Q3).
- **The moon arm measured without moon only.** wta was not measured, because
  `wta/` was not at its base. This was expected.
- **Every home close-out was refused** with `would-update plugin:tla-spec-dev`:
  the worktree home has 9d523995 and the project home has e5755a8d. This is not
  custody-only, so no `--force`. These homes are reconciled at the epic's end,
  per the existing note.
- **Guardrail:** no evals were run and nothing billed was spent (owner deferral
  stands).
- **Goal targets:** none were edited.
  `git log -p 99d03634..HEAD -- specs/desired_program_model/ticket_plan.yaml`
  shows status lines only.

## 3. Where the bugs probably are

Two read-only reviewers looked at `99d03634..4861d3e2`. I checked the cited
lines for the three findings that change a decision (A1, B1 and H3); the rest
are the reviewers' readings.

**Harness and catalog (reviewer H):**

- **H1. Attribution follows state, not cause.** `judge.py:69-93` tags a loss by
  whatever hazard is present, in a fixed order:
  - home moved/missing, then REC-UNREADABLE (substring match on the unit
    name), then the commit's holder;
  - for example, `reproductions/uninstall__WTA-WT-MOVED.txt` is an unpushed
    branch lost by uninstall, tagged WT-MOVED because t1 had been moved.
  - **Consequence:** the per-case table and "MAN3-3 found" are not attributions
    MRC-40 can compare against. MAN3-3 was found by co-presence. The per-adapter
    loss *counts* stand; the reviewer recounted `examples.jsonl`.
- **H2. MAN3-4 is credited by adapter.** `judge.py:84,112` tags any sync-to
  loss held by a ref or HEAD as SYNC-PIN, and nothing checks the
  unpushed-baseline mechanism.
- **H3. The scratch guard has a JVM hole** (confirmed). `sandbox.py:200` passes
  no `-Duser.home`, and on macOS the JVM ignores `$HOME`, so
  `AgentHomes.operatorHome()` is the real `~`.
  - **Confirmed (by reading the call sites):** the only real-home access is two
    read-only calls. `PluginMarketplace.java:91` does `exists`/`isSameFile`; the
    `SharedStore.java:143` path is masked by `SKILL_MANAGER_SHARED_STORE`.
  - **Not confirmed:** whether anything was written. The only file changed
    under `~/.skill-manager` since the run started is `cache/skt-check.json`,
    which this session's own `skt check` writes.
  - **Also missing:** the product's `RealHomeGuard` is never armed in the
    harness, and `jbang build/info` inherit the full environment
    (`sandbox.py:136`).
- **H4. The oracle pools "named" by SHA across every repo under `w/`**
  (`oracle.py:213`). A copy surviving in another clone hides a loss, so this is
  a suspected false negative. Close-out "green" is read from the exit code only
  (`today.py:85`).
- **H5. Coverage is padded by trigger-only rows.** Four of the 18 "reached"
  cases are reached only by over-broad triggers: REF-UNREADABLE,
  WORK-REFLOG-ONLY, WT-ORPHANED and REC-BASELINE-UNPUBLISHED.
- **H6. Half the budget did nothing.** 468 of the 934 examples ran no product
  operation. Reproductions are not minimal, and `examples.jsonl` stores no
  holders, so no attribution can be audited.
- **H7. Generator and catalog.**
  - `--check` does catch drift (verified), but CI runs neither `wta` tests nor
    `--check`.
  - Some catalog cases overlap: REF-UNREADABLE with GIT-QUERY-FAILED;
    WT-MISSING (refusal) with PRUNE-SIBLING-KEPT (warning); SYNC-PIN with
    WORK-DETACHED and WORK-UNPUSHED.

**Model and baselines (reviewer M):**

- **A1. The MAN3-2 regression failed through the wrong path** (confirmed,
  **fixed here**).
  - Under `PruneGuard=BLIND`, the engine's own `WtaPrune` was ungated, so the
    shortest counterexample was the engine's prune, not a sibling remove's.
  - Now `WtaPrune` is always checked. The `_siblingprune` counterexample is
    WtaAdd, WtaAdd, UserCommitDetached, WtaMove, WtaRemove, losing commit 3
    (`step-1/tlc/WorktreeEngine_regression_siblingprune.out`).
- **A2. No branches or tags outside `refs/heads/home/<h>/*`.** `Refs` is
  `{main, side}` (l.77). The model cannot express `git checkout -b fix` + commit
  + the last release removing the store, so it cannot say anything about
  WORK-UNPUSHED-BRANCH or WT-BRANCH-CHECKED-OUT.
- **A3. Catalog data-loss classes with no model counterpart:**
  - WORK-UNCOMMITTED, IGNORED-FILE, HIDDEN-BY-INDEX-FLAG, NESTED-REPO and
    SUBMODULE;
  - STORE-BUSY and GIT-OP-IN-PROGRESS;
  - interrupted operations: every action is atomic, so `OperationsAreAtomic` is
    unexplored;
  - WT-ORPHANED and ADOPT-FULL-CLONE.
- **A4. The model is told whether a missing checkout was moved or deleted**
  (`WtStates`). The catalog's WT-MISSING exists because the engine cannot tell,
  so the pass assumes a perfect detector.
- **A5. `EveryRefusalNamesACase` was tautological** (fixed here). It checked
  the model's private set, 6 of whose 9 ids were not in the catalog.
- **A6. The bound has no headroom.** UserBudget is 3, and skipref already needs
  all 3 steps. The probe uses one home, and no probe shows WtaRemove or
  WtaPrune returning ok.
- **A7. `refs/stash` is modelled per home, but git's is store-wide**
  (suspicion).
- **B1. The units baseline cannot measure GOAL-child-home-shares-units.** The
  fixture's units have no `.git`.
- **B2. `unitsRow` counts any `.git` *file* as a worktree without checking
  whose store it points into** (`AgenticCacheSupport.java:1098`). A home with
  its own store elsewhere would score as sharing.
- **B3. `private_bytes` is blind on this fixture.** It counts files ≥ 4096
  bytes only, and every fixture file is smaller.
- **B4. The moon script cannot be rerun unchanged for the moon arm.**
  - Its steps are hard-coded `uv run pytest`.
  - `~/.moon` and `~/.proto` are not isolated, and `HOME` is not overridden.
  - moon's cache is per workspace.
  - It has no wta step.
- **B5. The workload is not pinned.** The plugin commit is recorded, not
  enforced, and test time is 95% of wall time, so a newer tla-spec-dev moves
  the number regardless of moon.
- **B6. Wall-time noise is ~5% at load 16-24.** That is larger than the
  cold-to-warm gain of 3%. Disk (free-space delta) is the clean signal.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

`specs/program_model/WorktreeEngine.tla` and `README.md`, this commit:

- **`Cases` = `CatalogCases ∪ UncatalogedCases`**, using catalog ids:
  - RECORD-CORRUPT → REC-UNREADABLE;
  - OPERATOR-FILE → HOME-OPERATOR-FILE, or WORK-UNTRACKED-FILE inside a
    checkout;
  - REFLOG-ONLY → WORK-REFLOG-ONLY;
  - SYNC-AHEAD → SYNC-PIN-DISCARDS-COMMITS;
  - UNIQUE-COMMIT → WORK-STASH, WORK-DETACHED-COMMITS or WORK-UNPUSHED-BRANCH,
    by what held the commit.
- **WTA-NOT-INSTALLED is the one uncatalogued id.** It is reachable only under
  the shipped `RecordRead=ABSENT` switch.
- **`WtaPrune` is always checked** (A1).
- **TLC 9/9 as declared, after the change.**
- No `UNMODELED/<bin>` reached MODELABLE.

### Anchors placed

- **A1 and A5** are anchored to `WorktreeEngine.WtaPrune` and
  `WorktreeEngine.EveryRefusalNamesACase`, and fixed.
- **A2, A3, A4, A6 and A7** are anchored to
  `WorktreeEngine.{Refs, HomeState, WtStates, Spec bounds}` and owed (block 5).
- **H1-H7 and B1-B6** are anchored to their tickets' artifacts, not to the
  model. They are routed in §5.
- Moved: 2 anchors fixed, 5 owed.

### Improvement-card row

| step | tickets | merged | escapes found at boundary | fixed by epic (model) | owed | reruns needed |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 4 | 4, all first CI pass except one 429 rerun | 2 model, 7 harness, 6 baseline | 2 | 5 model + harness/baseline routing | 0 |

### Skill changes applied or declined

- **#530:** proposes, after MRC-33 ships `skt wta explain`, that the skt and
  mono-repo references point at `docs/wta-cases.md`. **Declined for now**
  (reason: depends on MRC-33). It carries to the step-3 review.
- **#531, #533, #532:** none.

### Model corrections owed by merged tickets

- **None from tickets.** No step-1 ticket edited `specs/tickets/<id>/desired`.
- **Owed by the epic agent itself (from §3):**
  - A2: branches outside the namespace;
  - A3: uncommitted work and interrupted operations, at minimum;
  - A4: a moved-vs-gone detector the engine does not have;
  - A6: a two-home probe with WtaRemove/WtaPrune `ok`, and budget 4 on a
    nightly-length config;
  - A7: store-wide stash.
- **Proposed timing:** before MRC-30 merges, so the engine's tests are checked
  against a model that can express those losses.

## 5. Suggested next steps — the owner's decisions

**Q1. GOAL-moon-cache-savings target.**

- **Baseline (MRC-29, two repeats):**

  | | wall time | disk per home |
  | --- | --- | --- |
  | cold | ~30.4-32.0 min | ~805 MiB |
  | warm (tool caches filled) | ~29.4-31.0 min | ~104 MiB |

  95% of wall time is test execution, and noise is ~5%.
- **Proposal:** two readings, both on the same pinned plugin commit.
  - (a) Re-running the unchanged suite in a home whose moon cache is filled
    takes ≤ 10% of the no-moon warm wall time (≤ ~3 min). The point of moon is
    to skip unchanged tasks.
  - (b) A second home that shares the first's cache (through wta worktrees or a
    shared moon cache dir) also reads ≤ 10% of wall time and ≤ 50% of the
    no-moon warm disk (≤ ~52 MiB).
- **What MRC-38 must add:**
  - a moon arm in the script;
  - isolated `~/.moon` and `~/.proto`;
  - a pinned plugin commit;
  - a wta step.

**Q2. Fix the instrument before the engine is judged by it.**

- **Recommended: a new ticket MRC-41, in step 2, promoting before MRC-30.** It
  does five things:
  1. attribute losses by cause (H1, H2);
  2. close the JVM home hole (`-Duser.home`, arm `RealHomeGuard`, guard
     `jbang`) (H3);
  3. de-pool the oracle (H4);
  4. tighten triggers and store holders in `examples.jsonl` (H5, H6);
  5. add a CI job for `wta` tests and `--check` (H7).
- **Then re-baseline today's commands with it.** Weighted rules or `target()`
  scoring should reach MAN3-1, -2 and -6.
- **Alternative:** fold all of this into MRC-30. That is a smaller schedule,
  but the same ticket would build the engine and the instrument that judges it.

**Q3. GOAL-child-home-shares-units fixture.**

- **Recommended:** add a git-backed unit to the `agentic-cache` fixture as a
  *separate* home row, so the existing readings stay comparable. Also make
  `unitsRow` resolve each `.git` file's `gitdir:` and count only worktrees of
  the parent's store (B2), and measure private bytes without the 4 KiB floor
  (B3).
- **Where it goes:** MRC-34 (root-home units on wta) owns the graph change,
  with a re-baseline on today's tip recorded before its own change.
- **Alternative:** leave it to MRC-37. That is later, and leaves steps 2-3
  without a reading.

**Q4. Catalog overlaps (H7).** Recommended: give them to MRC-30, which turns
catalog remedies into wta verbs anyway.

**Deferred findings.** DEF-MRC29-001 (10 tla-spec-dev tests red in a fresh
cloned home) stays recorded; it is triaged in tla-spec-dev, not here.

**Then:** dispatch step 2 (MRC-30, -31, -32, -33, plus MRC-41 if Q2 is yes).
MRC-39 and all evals stay held.
