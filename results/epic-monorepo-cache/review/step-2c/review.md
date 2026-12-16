# Step-2c review: the engine's classes, the trash net and the clients (wave 19, revision 11)

- **Range:** `base=0e3d3355` (the step-2b review) to `tip=b888dc59`. Plugin range: `e574b17a..4e703ff7`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-45 | #549 | 6c4b187f |
  | MRC-46 | plugin #323, then #548 | plugin 4e703ff7, then 4ae9b7ba |

- **Epic-agent commits in this range:**
  - Model debt for R2B-E1/E2/E3: 1dfc40ab, 3e840780, d3d129af and d36b6ca1, merged as ca5aad0a.
  - The model follows MRC-45: ba3942e0.
  - Plan records: c7f5b20d and b888dc59.
- **Worktrees:** mrc-45 and mrc-46 were closed through `skt ticket close` right after their merges, as the owner prefers.
  - Each was checked first: merged, on the remote, clean, and plugin HEAD on its remote.
  - No commit was held only by a reflog.
  - `--force` was used only over the known `plugin:tla-spec-dev` custody skew.
  - Free space went from 39.9 GB to 40.4 GB.
- **Gate:** `review_policy` milestone, gate true. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on b888dc59)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 156 passed, 16 skipped; 58 cases and 6 client cases current | `step-2c/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED | `step-2c/runtests.txt` |
| skt suite, plugin 4e703ff7, `SKT_WTA`=epic wta | 792 passed, 3 skipped | `step-2c/skt-tests.txt` |
| `doc-smoke` graph (the only graph the step touched) | PASSED, 134 s | `step-2c/doc-smoke.txt` |
| `run_tlc.sh WorktreeEngine` (model at ba3942e0; specs unchanged since) | 19/19 as declared (engine 2,039,875 states, 526 s); budget-4 skipped (slow) | `step-2c/tlc.txt` |
| Per-PR CI | All green except the release-signal lint (every ticket PR) and plugin DCO (every plugin PR). MRC-46 merged MRC-45's tip, un-skipped its 5 tests and re-ran before merging. | PR checks |
| MRC-45's property run | 20 seeds × 40: 837 examples, 0 violations, 0 unmapped refusals; 22 of 58 cases reached. `trash restore` after 161 ops returned every item. Run 1 found an adopt fault, now fixed with a regression. | `tickets/MRC-45/wta-pbt/` |
| Step-2b repros re-run | Engine E1-E7 and clients C1-C11 all hold now, with the bypasses below. | §3 |
| Independent review | 2 read-only reviewers. **Engine: 6 confirmed paths, plus E2b (a variant of E2). None is lost outright: each leaves the work in the trash, and `prune --trash` would then delete it. Clients: 7 confirmed, mostly low or medium.** I re-ran R2C-E4 myself. | §3 |

## 1. Hot spots

- `wta/src/wta/ops.py`:
  - the close-out act (`:1126-1195`);
  - the read and fingerprint order in remove, release and prune (`:671/695`, `:768/774`).
- `wta/src/wta/trash.py`: device check, restore, ref logs.
- `wta/src/wta/custody.py:180-191`, `_self_confirming`.
- Plugin `skills/skt/src/skt/wta.py`: the `skt wta <verb>` passthrough and document parsing.
- `WtaClient.java:301-313` and `WtaResult.java:167-218`.

## 2. Decisions made implicitly, and guardrails overridden

- **The trash root's location is decided per operation**, and two of those roots are invisible to `trash list` and `prune --trash` (MRC-45, DEF-MRC45-003):
  - next to a bare store;
  - inside a non-bare store's git dir;
  - for close-out, the first store outside the home, otherwise `<home's parent>/.wta-trash`.
- **`prune --trash` deletes by age alone.** It never asks whether an entry holds the only copy of something. That makes the safety net a timer, not a judge, and every finding below is lost for good the moment it runs.
- **Status gives up at its 8 s budget** (MRC-46, DEF-MRC46-003). Even offline, a real home's close-out check takes about 29 s. Status reports SKM-WTA-TIMEOUT, which is honest, but on a big home it now never answers.
- **MRC-46 kept 4 `UV_*` variables and an override rule.** A release honours `SKILL_MANAGER_WTA` when the catalog version and the `cases.py` bytes match. The override's code is never checked (clients reviewer, "plausible").
- **No guardrail was overridden.** No ticket edited `specs/`. Nothing was denied or done on an agent's behalf.

## 3. Where the bugs probably are

The step-2b classes are closed. Every new engine path is in code MRC-45 added, or in an act that is not atomic. **This is the third review in a row to find new engine paths, which is still rule 15's trigger.** What changed is that every one of them is now recoverable from the trash until it is pruned. Repros are in `step-2c/repros/{engine,clients}/`. They expect the scratch layout described in their `env.sh` and `lib/`.

### Engine (reviewer E, `5066c2e0..4ae9b7ba -- wta/`)

| id | class | sev | file:line | mechanism | outcome |
| --- | --- | --- | --- | --- | --- |
| R2C-E4 | loss (bypasses R2B-E1) | high | `custody.py:180-191` | `_self_confirming` judges only the URL. A decoy remote whose `remote.<n>.uploadpack` serves the store advertises the store's own heads, so release deletes a store holding an unpushed commit (`ok`, exit 0). `ssh://localhost/<store>` and `core.sshCommand` are probably the same, not run. | the commit is only in the trash; **re-run by me** |
| R2C-E2 | partial act, no journal | med-high | `ops.py:1175-1195`, `trash.py:77,94` | close-out acts on each store, then moves the home last, outside any journal. If that rename fails, the checkout stays but is no longer a repo, the record is gone, and the next close-out refuses ORPHANED. The trigger is a `--trash-root` inside the home spelled through a symlink: the check compares an unresolved path with a resolved one. | broken home, refs in the trash |
| R2C-E2b | same, plus `--check` says safe | med-high | as E2, plus `:1158` | The natural trigger is a home whose parent directory is read-only. `--check` never tests the act, so it says "safe". The real run then fails with OP-STEP-FAILED after part of it has acted. | as E2 |
| R2C-E5 | partial act; a claimed refusal bypassed | med | `trash.py:59-66`, `ops.py:163-166` | `same_device` runs `lstat` on the nearest existing ancestor. If that ancestor is a symlink to another disk, the device check passes, the ref moves, and the checkout fails with EXDEV. `journal()` treats any Stop as rolled back and deletes the journal. | broken worktree, no resume |
| R2C-E3 | loss window | med | `ops.py:671` vs `:695`; prune `:768/774` | remove, release and prune load the store *before* taking the fingerprint, so a commit made between the two is in the print and passes the re-check. close-out has the right order. | commit only in the trashed admin HEAD |
| R2C-E1 | damage + misreport (pre-existing) | med | `ops.py:1126`, `:1183` | `close-out --home-id X` trashes X's namespace branch while a live worktree outside the home has it checked out, then reports safe. That worktree is left with "No commits yet". | the branch is in trash refs |
| R2C-E6 | restore misreport | med | `trash.py:276-282,307-308` | Restoring an older remove after a later release deleted the store makes fake `<store>/worktrees/...` directories and reports ok. The real store's restore is then BLOCKED. | the trash entries survive; restore is wrong |

**Lower-severity issues, no repro:**
- restore overwrites `logs/<ref>`;
- `prune --trash --store S` prunes the shared `<store-root>/trash`;
- close-out's trash roots are invisible to `list` and `prune`;
- `_resume_swap`'s finish loads the store before taking the lock;
- a bare store outside a store root puts its trash in the user's `<parent>/trash`.

**What looked sound:**
- `--offline` is never less conservative than an online check.
- Ref moves are compare-and-swap.
- close-out's order of re-walk then fingerprint.
- restore's occupied-path check.
- prune touches only entries that have a wta manifest.

### Clients (reviewer C, MRC-46: #548 and plugin #323)

| id | class | sev | file:line | mechanism |
| --- | --- | --- | --- | --- |
| R2C-C1 | wrong exit | med | plugin `wta.py:364-378` | `skt wta <verb>`, the agent's front door, passes wta's exit code through without reading the document: non-JSON gives 0, partial JSON gives 0, a `refused` document that exits 0 gives 0. The docs promise SKM-WTA-* and exit 21. |
| R2C-C7 | hang | med | `WtaClient.java:301-313` | The timeout covers only waiting for the process to exit, not reading its pipes. A wta child that keeps the pipe open blocks the call: a 3 s budget returned after 25 s; with `sleep infinity` it never returns. |
| R2C-C2 | silent misreport | med | plugin `wta.py:339-349,538`; `WtaResult.java:177-218` | A document with no `cases` key reads as a clean ok, and status prints "none at risk". skt treats `cases: null` the same way; Java turns a non-object `result` into `{}`. |
| R2C-C5 | silent misreport | low | plugin `wta.py:339`; `WtaResult.java:167` | Neither client checks the document's `verb` against the one it ran. |
| R2C-C3 | misreport / crash | low-med | plugin `wta.py:324-329` | One non-UTF-8 byte on stderr raises UnicodeDecodeError, and a valid refusal (WORK-STASH) is lost behind an untyped error. |
| R2C-C4 | crash on an override | low | plugin `wta.py:565-575` | `SKT_STATUS_WTA_BUDGET=inf` passes validation, then raises OverflowError. |
| R2C-C6 | remedy text | low | `cases.yaml:752,764` | The UNAVAILABLE and NOT-JSON remedies name `SKILL_MANAGER_WTA`, which skt never reads; skt's variable is `SKT_WTA`. |

Nits:
- duplicate JSON keys take the last value;
- Java accepts `"wta": 1.9`;
- `skt wta explain SKM-WTA-*` exits 2;
- an unreadable journal prints as "`wta ?` was interrupted".

The 8 s budget ran to 10 s when a child left wta's process group.

**Common cause:** neither client checks the document's required fields (`wta`, `verb`, `outcome`, `exit_code`, `cases`, `result`) or their types before trusting it. C2, C5 and part of C1 are one missing check.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

- **ba3942e0** (closes DEF-MRC45-001 for the model):
  - the header and README say that since MRC-45 the merged engine takes the engine value of all 14 switches;
  - `CatalogCases` gains `WTA-CHANGED-DURING-OP`;
  - the release act's re-judgement under the lock (`ActGatedTo`) names it;
  - the `_probe_debt` probe is now `ProbeActNeverRefusesChanged`, and it is reached.
- **Trash cases not modelled:** `WTA-TRASH-*`. The model has no trash, and `NoSilentLoss` demands no loss at all, which is stronger than "recoverable".
- **TLC:** 19/19 as declared.
- **Earlier in this range** (before MRC-45 merged): `ActRejudges`, `RemoteTrust` and `GitlinkJudged`, each with a `_regression_*` that fails on the shipped value.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| R2B-E1, E2, E3 | `RemoteTrust`, `ActRejudges`, `GitlinkJudged` + `_regression_selfremote/actblind/gitlink` | **placed**; the code now takes the engine value |
| R2C-E4 | `RemoteTrust` (`selfrem`) | the class is already modelled. The code's test for "is the store" is incomplete (refinement, not model). No new anchor; the fix is code |
| R2C-E3 | `ActRejudges`: the model reads under the lock atomically | refinement gap: the code's fingerprint starts after its read. No new anchor |
| R2C-E2, E2b, E5 | `WtaReleaseActInterrupted` models a kill with a journal, not a step that fails without one | **owed:** a switch `FailedStepJournaled` (`YES` engine, `NO` shipped) and a regression |
| R2B-E4, E5 (create race, `_resume_swap`) | `Spec` has no create or swap steps | still owed (carried) |
| R2C-E1, E6, C1-C7 | their code | not model-level |

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2c | 2 (MRC-45, 46) | 2. One merge-and-retest cycle (45→46). No CI reruns. | 7 engine paths (all recoverable from trash before prune; 1 pre-existing); 7 client (2 med misreport, 1 hang) | 4 (R2B-E1/E2/E3 switches, DEF-MRC45-001) | 1 new anchor + 2 carried, plus the tickets in §5 | 0 |

### Skill changes applied or declined

- **Plugin #323** updated `references/worktree-engine.md` for the client cases; applied in the ticket.
- **R2C-C1 makes that page wrong today:** it promises `skt wta <verb>` exits 21 with an SKM-WTA id. The fix belongs in the clients ticket below, not in a doc edit.
- **DEF-EPIC-2B-001** (skt's sweep matcher) is still proposed upstream.
- **Owner preference:** worktrees close per merge, which rule 14 does not allow. Carried; the skill should name it as an owner option.

### Model corrections owed by merged tickets

- **From tickets:** none. MRC-45 and MRC-46 left `specs/` alone and filed DEF-MRC45-001 to me, now closed.
- **Owed by the epic agent:** `FailedStepJournaled`, plus R2B-E4/E5. **Proposed timing:** before the engine ticket below promotes, as in steps 2 and 2b.

## 5. Suggested next steps: the owner's decisions

**Q1. The engine: three reviews, three sets of new paths. What now?** The difference this time is the trash: nothing found is gone until `prune --trash` runs. That points to the fix.

- **(a) Recommended: make the trash a judge, then fix the named classes, in one bounded ticket (MRC-47).** Then go on to MRC-34 without another dedicated engine review; the engine is re-reviewed at the final.
  1. **`prune --trash` refuses to delete an entry that holds the only copy of any commit, file or stash**, unless given `--force`. It runs the same judgement as release. This turns every remaining and future path of these kinds from "lost after 14 days" into "kept until a person says so", at a disk cost the owner sees in `trash list`.
  2. **Non-atomic acts are journaled before they start.** The home move becomes a journaled step, and a failed step keeps its journal (`resume` or `rollback`). `--check` checks the act's preconditions: the trash root resolved and the parent writable. (E2, E2b, E5)
  3. **Publication trust:** a remote counts only when its URL is not local, or local and outside everything deleted, *and* it has no `uploadpack`, `receivepack`, `sshCommand` or `insteadOf` override; resolve via `git ls-remote --get-url`. (E4)
  4. **Fingerprint before load** in remove, release and prune. (E3)
  5. **close-out refuses a namespace branch checked out by a worktree outside the home.** (E1)
  6. **restore judges its destination store**, and refuses if the store is gone. (E6)
  7. **The lower-severity items:**
     - one trash index per store root, visible to `list` and `prune`;
     - restore keeps the current reflog;
     - `prune --store` is scoped to its store;
     - DEF-MRC45-002 (sweep leftover creating dirs).
- **(b)** Only item 1, the judging prune, and file the rest as deferred. This is the cheapest way to make loss impossible without a person deciding, but it leaves broken homes (E2, E5) for users to repair.
- **(c) Not recommended:** proceed and defer everything. The trash would then silently empty itself of lost work after 14 days.

**Q2. Clients: one small ticket, MRC-48, alongside MRC-47?** Recommended. The conflict keys are the same as MRC-46's (`java/wta-client`, `plugin/skt-wta`), so the two are disjoint.
- Both clients validate the document's required fields, types and `verb` before trusting it; a missing or wrong one is SKM-WTA-DISAGREES (C2, C5).
- `skt wta <verb>` parses the document and maps it the same way status does (C1).
- skt decodes stderr with `errors="replace"` (C3); the budget must be finite (C4); each client gets its own remedy text (C6).
- Java's pipe reads are bounded by the same deadline, and the process group is killed (C7).
- DEF-MRC46-001 (docs).

**Q3. `skt status` on a big home (DEF-MRC46-003).** It honestly reports a timeout, but on a 60-unit home it never answers.
- **(a) Recommended, in MRC-47:** an engine flag `close-out --check --fast` that skips judging the cache and reports "cache not judged" as its own line. Status uses it.
- **(b)** Status shows the last full `--check` verdict and its age.
- **(c)** Raise the budget to about 40 s.

**Q4. Step size.** Recommended: **hold at decreased.** Step 2d is MRC-47 and MRC-48, followed by a **short** review, not a full one: re-run all repros from 2b and 2c, plus one targeted reviewer on the new prune judgement and journaling. Then MRC-34 alone.

**Q5. The trash's disk cost against the moon goal.**
- With (a)1, the trash keeps anything holding unique work, but entries without it still age out after 14 days. The cost shows in `trash list`, and I'll measure it at the final.
- **Recommended:** accept, and report trash bytes as their own line in the goal readings.

**Deferred findings carried:**
- DEF-MRC29-001;
- DEF-MRC30-001 and 002;
- DEF-MRC31-001 and 002;
- DEF-MRC43-001 (now DEF-MRC46-003) and 002 (fixed by MRC-46);
- DEF-MRC44-001 and 002;
- DEF-MRC45-001 (closed), 002 and 003;
- DEF-MRC46-001, 002 (fixed by MRC-45) and 003;
- DEF-EPIC-2B-001.

## Owner's answers (2026-12-13)

- **Q1:** MRC-47 (#550), the judging prune plus the class fixes.
- **Q2:** MRC-48 (#551), alongside MRC-47.
- **Q3:** an engine `close-out --check --fast`, delivered in MRC-47.
- **Q4:** step 2d (MRC-47, MRC-48) gets a **full** review, with two independent reviewers, before MRC-34.
- **Q5:** no objection. Trash bytes will be reported as their own line in the goal readings.

Recorded as plan revision 12.
