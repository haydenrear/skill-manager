# Step-2d review: the judging trash, journaled acts and clients that trust only complete answers (wave 20, revision 12)

- **Range:** `base=8d1193a5` (the step-2c owner's answers) to `tip=94d257c5`. Plugin range: `4e703ff7..968a1406`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-47 | #553 | deb886ec |
  | MRC-48 | plugin #324, then #552 | plugin 968a1406, then 4f17ecb9 |

- **Epic-agent commits in this range:**
  - Model debt `FailedStepJournaled`: c6591fe5.
  - Plan records, plus the model and README saying the switch is paid: 7f52e860 and 94d257c5.
- **Worktrees:** mrc-47 and mrc-48 were closed through `retire-one.sh` right after their merges, as the owner prefers.
  - Each was checked first: merged, on the remote, clean, and plugin HEAD on its remote.
  - No commit was held only by a reflog.
  - `--force` was used only over the known `plugin:tla-spec-dev` custody skew.
  - Free space went from 100.37 GB to 100.87 GB.
- **Gate:** the owner chose "2d with a full review". **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 94d257c5)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 190 passed, 17 skipped; 61 cases and 6 client cases current | `step-2d/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED (2224 PASS lines) | `step-2d/runtests.txt` |
| skt suite, plugin 968a1406, `SKT_WTA`=epic wta | 842 passed, 3 skipped | `step-2d/skt-tests.txt` |
| `doc-smoke` graph (the only graph the step touched) | PASSED, 133 s | `step-2d/doc-smoke.txt` |
| `run_tlc.sh WorktreeEngine` | 20/20 as declared (engine 2,298,842 states, 627 s); budget-4 skipped (slow) | `step-2d/model/tlc.txt` |
| Per-PR CI | All green except the release-signal lint (every ticket PR) and plugin DCO (every plugin PR). MRC-48 merged MRC-47's tip, un-skipped its 4 tests and re-ran before merging. | PR checks |
| MRC-47's property run | 20 seeds × 40: 814 examples, 0 violations, 0 unmapped refusals; 26 of 61 cases reached; 127 restores, 0 missed. Run 1 found an unresumable failed remove, now fixed with `wta journal --resume` and a regression. **Gap:** the restore-after-a-later-op generator was never drawn (DEF-MRC47-005). | `tickets/MRC-47/` |
| `close-out --check --fast` on the 60-unit fixture | 3.2–3.4 s against the 8 s budget (it was 29.4 s for `--offline`) | `tickets/MRC-47/` |
| Step-2b and 2c repros re-run | **Every one holds** in both areas: engine 2b E1–E7 and 2c E1–E6; clients 2b C1–C11 and 2c C1–C7. Two repros print a stale BUG line, explained in §3. | `repros/engine/old-2b-2c-results.txt`, clients review |
| Independent review | 2 read-only reviewers. **Engine: 8 confirmed new paths; 3 end in a commit that exists nowhere (E1, E4, E7). Clients: 6 confirmed; skt's passthrough exits 0 on refusals and can hang.** I re-ran R2D-E2 (with E4), E7, C1 and C3 myself and saw each effect. | §3 |

## 1. Hot spots

- `wta/src/wta/ops.py`: the journal and resume paths (`:165`, `:232`, `:368-376`, `:492-520`, `:854`, `:1073`).
- `wta/src/wta/trash.py`: the trash judge (`:798`, `:825-833`, `:883`) and restore (`:651`, `:1003`). It grew 824 lines in this step.
- `wta/src/wta/custody.py`: remote trust (`:246-267`, `:304-311`).
- Plugin `skills/skt/src/skt/wta.py`: `document_problem` (`:361-405`), `passthrough` (`:548-566`) and `advisory`/`classify` (`:746-776`).
- `WtaClient.java:131-141`, `:303` and `:448`: resolving the override.

## 2. Decisions made implicitly, and guardrails overridden

- **"Any mutating verb finishes the plan"** (MRC-47's design). Any later verb may run a journaled plan without re-judging it, including a verb run on behalf of another home. This is the opposite of the model's `WtaResume`, which re-judges before finishing. The model's own comment says finishing blindly would pass there too, because it lets no user step touch a journaled home. Decided in the ticket and not raised.
- **The trash judge is a second, separate judgement.** It is not the custody check that release and close-out run, and it is weaker: it ignores trash refs, submodule git dirs and objects one entry borrows from another. The owner's Q1 asked prune to run "the same judgement as release".
- **Remote trust is still a list of known overrides** (`uploadpack`, `receivepack`, `sshCommand`, `insteadOf`, one level of alternates). It is not a check that the remote holds the objects it advertises.
- **WTA-CACHE-NOT-JUDGED has class `warning`**, because the catalog has no advisory class (DEF-MRC47-002). A `--fast` check that skipped `cache/` still answers "safe", exit 0.
- **MRC-48 made `result` a required field** and used perl `setpgrp`/`setsid` to kill the process group. Both are sound, but skt's passthrough never got that guard (R2D-C3).
- **No guardrail was overridden.** No ticket edited `specs/`. Nothing was denied or done on an agent's behalf.

## 3. Where the bugs probably are

The step-2b and 2c classes are closed. **This is the fourth review in a row to find new engine paths, and the first since the trash where work is lost outright.** Every new engine path is in code this step added: the journal, the trash judge, or the extended remote-trust list. The pattern is now plain: each repair adds a mechanism, and the next review finds paths through that mechanism. Repros are in `step-2d/repros/{engine,clients}/`. They expect the scratch layout in their `env.sh` and `lib/`.

### Engine (reviewer E, `4ae9b7ba..94d257c5 -- wta/`)

| id | class | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- |
| R2D-E1 | loss from trash, plus misreport | high | `trash.py:883`, `:798` | When a store is itself in the trash, prune judges it only by its roots, and `store.load` skips `refs/wta-trash/*`. A commit held as a trash ref of op1 lives in the store's objects. When a later release trashes the store, prune deletes the store entry and the commit with it, and still reports op1 as "holds work". | yes, LOST |
| R2D-E2 | unjudged act | high | `ops.py:232`, `:503-520`, `:1073` | A close-out fails at its home step and stays journaled. The user keeps working in the home. An unrelated `wta prune --store S` resumes the plan without judging and moves the whole home into the trash: ok, exit 0. | yes (I re-ran it) |
| R2D-E3 | journal lost | med-high | `ops.py:854`, `:165` | `wta add` overwrites and deletes the store's act journal. After that, `--resume` and `--abandon` find nothing, `list` shows nothing, and prune keeps the half-done entry forever. | yes |
| R2D-E4 | loss from trash | high | `trash.py:825-833`, `:883` | The trash judge never looks into `.git/modules/*` or nested repos. A private submodule commit is judged as nothing and pruned. Live custody refuses the same case (WT-SUBMODULE). | yes, LOST (I re-ran it) |
| R2D-E5 | unjudged redo | high | `trash.py:651`; `ops.py:492-500` | `trash restore` of a failed act's entry leaves the act journal behind. The next mutating verb rebuilds the plan, finds every step "not done", and releases the restored checkout again, with the user's new file. | yes |
| R2D-E6 | silent loss (bypasses R2C-E4) | high | `custody.py:246-267` | `core.gitProxy` and `GIT_PROXY_COMMAND` are not distrusted. A `git://` remote whose proxy serves the store itself confirms an unpushed commit, and release removes the store: ok, exit 0. | yes |
| R2D-E7 | silent loss, then total loss | high | `custody.py:304-311` | Only one level of alternates is checked, but git follows them recursively. A `--shared` mirror of a `--shared` clone confirms the commit; release trashes the store; prune judges against the same mirror and deletes it. The mirror's ref dangles. | yes, LOST (I re-ran it) |
| R2D-E8 | residue whose only remedy deletes work | med | `ops.py:368-376`; `trash.py:1003` | The manifest says `acting` before the store journals are written. A kill between the two leaves an entry no journal names. Only `--force` gets past it, and in the same run it deletes another entry that holds work. | yes |

**Plausible, not run:**
- The trash judge's `git status` misses assume-unchanged and skip-worktree files, which live custody catches.
- `close-out --home X` resumes any `.wta-journal.json` in X without checking that `act.home == X`, so a `cp -a` backup of a half-closed home would resume the original's plan.
- Restore looks for a branch's holder only in the same trash root.

**What looked sound:**
- **`--fast`:** parallel judging shares no state, and the only difference from the full check is the declared `cache/` skip.
- **`--abandon`:** over an occupied path it is blocked, and the journal is kept.
- **Racing resumes:** two of them contend on the store lock.
- **Restore:** onto a branch that a later op took, it is blocked.

**Stale lines in old repros:**
- R2B-E5's "no reflog" line is a grep exit-code artifact.
- R2C-E6's final LOST assumes op1 was restored. Restore now blocks op1 and names op2 as the holder, and op2 then op1 restores everything.

### Clients (reviewer C, MRC-48: #552 and plugin #324)

The Java client held against every hostile shape tried:
- BOM, NUL or NBSP after the document, and trailing junk;
- timeouts of 0 and -1;
- a child that ignores SIGTERM, 40 MB of output, and a grandchild holding stdout;
- an unknown case on an ok answer, and a case class that contradicts the catalog.

skt's shape check also held.

| id | class | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- |
| R2D-C1 | wrong exit | med | plugin `wta.py:361-405`, `:560-566` | `skt wta <verb>` checks only the document's shape, never its cases against the catalog or the outcome. An ok answer carrying WTA-OP-STEP-FAILED, an unknown id or WTA-WORK-STASH exits 0, through every verb (15 of 15). Java rejects all three with exit 21. | yes (I re-ran it) |
| R2D-C2 | silent misreport | low-med | plugin `wta.py:746-776` | WTA-CACHE-NOT-JUDGED becomes an advisory by its id before the outcome is read. An error or refused close-out whose only case is that one prints "none at risk". An ok answer whose case class contradicts the catalog is dropped as harmless. | yes |
| R2D-C3 | hang | med | plugin `wta.py:548-559` | The passthrough has no process group and no timeout. A grandchild holding stdout hangs skt after wta has answered. The SKM-WTA-TIMEOUT remedy sends the agent to exactly this command. | yes (I re-ran it: still waiting at 10 s) |
| R2D-C4 | doc | low | `cases.yaml:797`; `gen_catalog.py` | The Java TIMEOUT remedy tells skill-manager users to run `skt wta <verb>`. The lint checks the other client's variable but not its command. | yes |
| R2D-C5 | silent misreport (odd override) | low | `WtaClient.java:131-141`, `:303`, `:448` | A slash-less `SKILL_MANAGER_WTA` is checked relative to the cwd but run from PATH, so the file checked is not the file run. | yes |
| R2D-C6 | silent misreport | low | plugin `wta.py:940` | `result` is checked only to be an object. A `list` answer with `result: {}` examines no worktree, so status says "none at risk". | yes |

**Lower-severity, no repro:**
- Java with timeout -1 gives a misleading TIMEOUT message.
- skt prints wta's remedy for UNKNOWN-CASE instead of the re-pin remedy.
- `SKT_STATUS_WTA=off` drops the worktrees line silently.
- `_read_list` ignores `result.journal` when the outcome is not ok.

**Common cause:** skt validates a document's shape but not its meaning. Java does both, in `WtaResult.decode`. Porting that check into skt's `decode_answer` closes C1, C2's second shape and C6.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

- **c6591fe5:** the switch `FailedStepJournaled` (`YES` engine, `NO` shipped).
  - New invariant `NoUnjournaledPartialAct`, new action `WtaReleaseActFails`, case `WTA-OP-STEP-FAILED`.
  - New row `_regression_failedstep`, which fails on `NO`.
- **7f52e860:** the header and README say MRC-47 paid it by keeping the journal. The merged engine now takes the engine value of all 15 switches.
- **TLC:** 20/20 as declared at 94d257c5.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| R2C-E2, E2b, E5 | `FailedStepJournaled` + `_regression_failedstep` | **placed**; the code takes `YES` (journal kept) |
| R2D-E2, E3, E5, E8 | `WtaResume` re-judges, but the model lets no user step touch a journaled home, so a blind finish passes too | **owed:** a switch `ResumeRejudges` (`YES` engine: only an explicit resume finishes a plan, and it re-judges; `NO` shipped: any verb finishes blindly). The model needs a user step on a journaled live home, plus a `_regression_resumeblind` |
| R2D-E6, E7 | `RemoteTrust` (`selfrem`) | the class is modelled. The code's "is the store" test is incomplete again (refinement). No new anchor |
| R2D-E1, E4 | none: the model has no trash, and `NoSilentLoss` demands no loss at all | not model-level. §5 Q1(a) removes the class instead |
| R2B-E4, E5 (create race, `_resume_swap`) | `Spec` has no create or swap steps | still owed (carried). Both repros hold in code |
| R2D-C1..C6 | their code | not model-level |

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2d | 2 (MRC-47, 48) | 2. One merge-and-retest cycle (47→48). No CI reruns. | 8 engine paths (3 total loss, 5 into the trash or residue); 6 client (1 hang, 1 wrong exit on every verb) | 1 (`FailedStepJournaled`) | 1 new anchor + 2 carried, plus the tickets in §5 | 0 |

**Trend across steps:** engine escapes ran 7 at step 2b, then 7 at 2c, then 8 at 2d. Total losses went from several at 2b, to 0 at 2c (all of them in the trash), to 3 at 2d. Client escapes ran 11, then 7, then 6, with severity falling. **The engine repair loop is not converging; the clients' loop is.**

### Skill changes applied or declined

- **Plugin #324** updated `references/worktree-engine.md` to say that neither client hangs and that STEP-FAILED is never ok. **R2D-C1 and C3 make both statements false for `skt wta <verb>`.** The fix belongs in the clients ticket, not in a doc edit.
- **DEF-EPIC-2B-001** (skt's sweep matcher) is still proposed upstream.
- **Owner preference:** worktrees close per merge, which rule 14 does not allow. Carried; the skill should name it as an owner option.

### Model corrections owed by merged tickets

- **From tickets:** DEF-MRC47-001. The model knows neither the 3 new cases (WTA-TRASH-HOLDS-WORK, WTA-CACHE-NOT-JUDGED, WTA-OP-PRECONDITION-FAILED) nor the per-client remedies. `CatalogCases` gains the two that can arise in the model; the trash case stays unmodelled. **Owed by me**, with the switch below.
- **Owed by the epic agent:** `ResumeRejudges`, plus R2B-E4/E5. **Proposed timing:** before the engine ticket below promotes, as in steps 2 through 2c.

## 5. Suggested next steps: the owner's decisions

**Q1. The engine: four reviews, four sets of new paths, and losses are back. What now?** Rule 15 says to stop repeating repairs and compare scoped repair, simplification, splitting and bounded replacement. Each of the last three repairs added a mechanism (fingerprints, the trash, the journal and the trash judge), and each review found paths through the newest one. My recommendation is to remove mechanisms rather than add them.

- **(a) Recommended: simplify, in one bounded ticket (MRC-49), with a stop rule.**
  1. **The trash never empties itself.** `prune --trash` deletes only entries the owner names by op id (`wta trash drop <op> [--force]`); there is no age-based deletion. The judge's verdict is shown as advice in `trash list`, never acted on. This removes E1, E4 and E7's final step as a class: nothing in the trash is gone until a person says so. Disk cost shows in `trash list`, in status, and in the goal line agreed at Q5 of step 2c.
  2. **Only an explicit `wta journal --resume|--abandon` finishes a plan.** Every other verb, `add` included, refuses WTA-OP-INTERRUPTED while a journal is pending, naming both remedies. Resume re-judges every remaining step and refuses if the state changed. Restore and abandon clear the journal, and the manifest is written last, after the journals (E2, E3, E5, E8, and the plausible `act.home` case).
  3. **Remote trust:** distrust `core.gitProxy` and `GIT_PROXY_COMMAND`, and follow alternates recursively (E6, E7). With item 1, any future gap in this list leaves work in the trash, not lost.
  4. **Stop rule:** after MRC-49, one short targeted review on resume and on `trash drop`. If it finds another path that loses work outright, the next step is bounded replacement, not another repair: MRC-34 migrates only install and uninstall onto wta, and release and close-out keep their current Java paths until a later epic.
- **(b) Scoped repair:** fix the 8 named paths in place and keep auto-prune and "any verb resumes". This is cheapest now, but the trend says the next review finds more.
- **(c) Bounded replacement now:** shrink MRC-34's scope (as in (a)4) without the simplification. That leaves the trash judge and the journal as they are in released code.

**Q2. Clients: one small ticket, MRC-50, alongside MRC-49?** Recommended. The conflict keys `java/wta-client` and `plugin/skt-wta` are disjoint from MRC-49's.
- skt's `decode_answer` gets Java's meaning checks: catalog class, outcome consistent with the cases, and an unknown case means not ok (C1, C2, C6).
- The passthrough gets the same process-group kill and deadline as status (C3).
- The advisory applies only to a safe outcome (C2).
- The Java remedy names no skt command, and the lint checks commands as well as variables (C4).
- A slash-less `SKILL_MANAGER_WTA` is resolved once and that path both checked and run (C5).
- The four lower-severity items.
- If Q1(a) is chosen: map `trash drop` and the new refusal.

**Q3. Step size.** Recommended: **hold at decreased.** Step 2e is MRC-49 and MRC-50, followed by the short targeted review in Q1(a)4, not a full one. Then MRC-34 alone, in whichever scope the stop rule leaves.

**Q4. MRC-47's `--fast` and the cache.** A `--fast` check that skipped `cache/` answers "safe", exit 0, with a warning-class line. An unpushed clone under `cache/` is never judged (DEF-MRC47-002).
- **Recommended:** keep it as is for status, which must answer within 8 s, but have close-out itself (not `--check`) always judge the cache. The cache line already says what was skipped.
- **Alternative:** add an `advisory` class to the catalog. That is a schema change for both clients, and it can wait for the final.

**Deferred findings carried:**
- DEF-MRC29-001;
- DEF-MRC30-001 and 002;
- DEF-MRC31-001 and 002;
- DEF-MRC44-001 and 002;
- DEF-MRC45-003 (partly resolved by MRC-47);
- DEF-MRC46-001 and 003 (003 is answered by `--fast`, closing at the final);
- DEF-MRC47-001 (mine), 002, 003, 004 (client half done; the close-out consumer is DEF-MRC48-003) and 005;
- DEF-MRC48-001, 002 and 003 (for MRC-34);
- DEF-EPIC-2B-001.
- DEF-MRC45-002 was resolved by MRC-47.

## Owner's answers (2026-12-14)

- **Q1:** Not yet decided. The owner wants the worktree engine to stay the foundation for every unit, so it cannot be scoped down. Before any simplification, the owner wants design work: think critically about why review keeps finding loss paths that the property tests and TLA+ miss. Are we spinning on paths that would never happen? Is there a framing with far fewer issues, or one where the loss paths are known up front? **MRC-49 is held until that design is agreed.**
- **Q2:** Yes: MRC-50, the clients ticket, runs alongside.
- **Q3:** Keep the step small, with a **full** review (two reviewers).
- **Q4:** `--fast` is for status only. A real close-out always judges the cache.
