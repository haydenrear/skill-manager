# Step-2e review: announce then delete (wave 21, revision 13)

- **Range:** `base=94d257c5` (the step-2d review) to `tip=0853c650`. Plugin range: `968a1406..3a7ba110`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-49 | #557 | ce579a2f |
  | MRC-50 | plugin #325, then #556 | plugin 3a7ba110, then 16e2e4b2 |

- **Epic-agent commits in this range:**
  - **Step-2d review and owner's answers:** cef3df38, 221929c1.
  - **Design:**
    - draft: 6f0676d4;
    - agreed: 7871c275.
  - **Model:**
    - `AnnounceThenDelete` plus plan revision 13: 7721d887;
    - the two-store config recorded as not completed: 9e65b779;
    - the store-step fix (DEF-MRC49-001) and `WorktreeEngine` retired (DEF-MRC49-004): f191e21a.
  - **Plan records:** f191e21a, 0853c650.
- **Worktrees:** mrc-49 and mrc-50 were closed right after their merges with `retire-one.sh`, as before: audited first, nothing held only by a reflog, `--force` used only over the `plugin:tla-spec-dev` custody skew.
- **One CI note:** MRC-50's last push was a README-only commit, which CI's `*.md` paths-ignore skips. The `pull_request` run then arrived late and passed, so I merged on it. I cancelled a redundant `workflow_dispatch` run.
- **Gate:** owner Q3 at step 2d asked for a full review. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 0853c650)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 112 passed, 8 skipped; 36 cases, 0 retired, 6 client cases | `step-2e/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED | `step-2e/runtests.txt` |
| skt suite, plugin 3a7ba110, `SKT_WTA`=epic wta | 882 passed, 3 skipped | `step-2e/skt-tests.txt` |
| `doc-smoke` graph | PASSED, 134 s | `step-2e/doc-smoke.txt` |
| `run_tlc.sh AnnounceThenDelete` | 8/8 as declared. The engine config: 4,959,367 states, 188 s. The two-store config is skipped as slow and has never completed. | `step-2e/model/tlc.txt` |
| Per-PR CI | Green, except the release-signal lint (#556) and plugin DCO. #557's lint passed too. | PR checks |
| MRC-49 guarantee tests | One test per guarantee G1–G6, each confirmed to fail with its mechanism removed (MRC-49's ablation) | `tickets/MRC-49/` |
| MRC-49 property run | 20 seeds × 40: 0 violations. 1,931 deletions checked against announcements; 82 of 82 kills converged. The harness finds the G1 violation within 12 examples when branch CAS is removed. | `tickets/MRC-49/property-run/` |
| Size | wta hand-written source went from 5,214 to 1,987 lines; the catalog from 61 cases to 36 | `tickets/MRC-49/` |
| Step-2d repros | **Engine R2D-E1..E8: all impossible by design** (trash, journal and judgement are gone). **Clients R2D-C1..C6: all fixed.** | §3 |
| Independent review | 2 read-only reviewers, bounded this time by the design's guarantees and threat model. **Engine: 6 confirmed, all in `plan.py`. Clients: 8 confirmed.** I re-ran R2E-E1, E3, C1 and C2 and saw each. | §3 |

## 1. Hot spots

- **`wta/src/wta/plan.py`:**
  - the digest's coverage (`:99-108`);
  - the in-use check (`:143-145`);
  - the store step's re-check (`:166`, `:541-543`);
  - release's step order (`:290-294`);
  - `_remove_dir` (`:528-538`);
  - the act (`:580-602`).
- **Plugin `skills/skt/src/skt/wta.py`:**
  - `announcement_of` (`:579-656`);
  - `confirm_command` (`:668`);
  - the passthrough guard (`:914` vs `:1018`);
  - status's `classify` (`:1207`, `:1490`).
- **Java:** `WtaAnnouncement.read`, `WtaCaseRendering.confirmCommand`, and `WtaClient.runOrThrow:399`.

## 2. Decisions made implicitly, and guardrails overridden

- **MRC-49 added two live cases beyond design §2.4** (DEF-MRC49-002):
  - WTA-STEP-FAILED (error);
  - WTA-BRANCH-KEPT (warning).

  They are reasonable, and MRC-50 maps them: STEP-FAILED gives exit 21, BRANCH-KEPT is reported with exit 0.
- **MRC-49 kept its own `announced` keys** (`plan`, `delete.{worktrees,branches,stores,records,directories}`, `kept`, `notes`, `information`). MRC-50 aligned to them. Both readers read only those five kinds, which is R2E-C2.
- **I allowed MRC-50 one edit outside its conflict keys:** deleting the 29 retired catalog entries after MRC-49 merged, because MRC-49 had marked them `retired` to keep both clients compiling.
- **`skt close-out` now exists beside `skt closeout`**, which closes a ticket's PR. The names are easy to confuse (Q4).
- **`announced` is neither ok nor a failure in Java.** MRC-34's callers must handle it; R2E-C8 shows `runOrThrow` does not.
- **`close-out --home` includes nested child homes' records** found under the home, and announces their namespaces for deletion. The engine reviewer counted it out of scope because it is announced, but it is a G2 definition question (Q3).
- **The model gained a second G3 mechanism.** After DEF-MRC49-001, the store step's ref re-read alone keeps G3, so `_regression_addnolock` now removes both it and the lock. The engine has both.
- **No guardrail was overridden.** No ticket edited `specs/`. Nothing was denied or done on an agent's behalf.

## 3. Where the bugs probably are

**The loop is converging.**
- Every engine finding now names the guarantee it breaks and sits in one 600-line file.
- Every fix is local; none adds a mechanism.
- None of the 8 step-2d loss paths survives.
- What remains are gaps in how the code realises G1, G2, G3 and G5 (identity, git's notion of "checked out", step order) and gaps in how strictly the clients read and render.
- E1 is the one finding where real work is lost: another home's uncommitted file, through a stale registration whose path was reused.

### Engine (reviewer E, `94d257c5..0853c650 -- wta/`)

| id | breaks | in-scope threat | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- | --- |
| R2E-E1 | G1, G2 | a stale worktree, plus another home adding at the freed path between announce and act | **high** | `plan.py:99-108`, `:580-583` | The digest covers a worktree's path, store, id and main flag, but not its state or identity. A registration announced "(missing)" keeps its digest after home B's `wta add` (another store) puts B's worktree at that path. The act removes B's worktree and B's uncommitted file: `ok`. | yes (I re-ran it) |
| R2E-E2 | G5 | kill -9 | med | `plan.py:290-291`, `:179-190` | `release --checkout P` removes the worktree before its branches and record. After a kill there, a re-run answers NOT-INSTALLED, and A's branches and record are never announced again. The G5 test accepts NOT-INSTALLED as finished and drives release only by `--store --home-id`. | yes |
| R2E-E3 | G2 | another home mid-rebase | med | `plan.py:143-145` | `_in_use` reads only HEAD. During a rebase, HEAD is detached, but git holds the branch as checked out there. Release of A deletes `home/A/side` while B is rebasing it. | yes (I re-ran it) |
| R2E-E4 | G3 | a user adding a worktree between two steps | med | `plan.py:166`, `:541-543` | The store re-check ignores registrations whose id is in `planned`. Plain `git worktree add …/repo` between steps reuses the freed id `repo`, and the store is deleted under it. | yes, with a control |
| R2E-E5 | G2 | permission error | low | `store.py:262-271`; `plan.py:143-145` | A registration whose HEAD file is unreadable has `head=None` and is never "in use". Its checked-out branch is deleted. Unreadable namespace refs are refused; unreadable HEADs are not. | yes |
| R2E-E6 | G5 | kill -9 | low | `plan.py:528-538` | `_remove_dir` renames a directory aside, then removes it. A kill between the two leaves `.s.git.wta-deleting-*`, which no re-run announces or removes. | yes |

**Windows seen in the code but not reproduced:**
- between `_in_use` and `update-ref -d` in `_branch` (`:598-602`);
- the `_directory` step deleting a worktree of an unplanned store that someone adds inside the home with plain git after the re-plan.

**Out of scope, logged:**
- deleting a store another repo borrows through `objects/info/alternates`;
- `prune --gone X` matching by basename (it acts only on what the operator names);
- nested child homes in `close-out --home` (Q3);
- edits inside an announced worktree (by design).

**What looked sound:**
- announce never deletes, and a bare `--yes` is PLAN-REQUIRED;
- the act re-plans under every store lock;
- `update-ref -d <ref> <sha>` keeps moved branches;
- the store step compares every ref to the announced tips;
- every mutating verb (`add`, `prune`, `move-detect --repair`, every act) takes the lock;
- store creation goes through a private temp directory and rename;
- `close-out --worktree` keeps another home's branch and refuses the main worktree;
- `remove` converges after a kill.

### Clients (reviewer C: MRC-50, #556 and plugin #325)

| id | class | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- |
| R2E-C2 | silent misreport | **high** | plugin `wta.py:579-656`; Java `WtaAnnouncement.read` | Both readers read only the five known `delete` kinds. An extra kind renders as "(nothing: the set is empty)", exits 0, and the printed confirm command would delete it. | yes (I re-ran it) |
| R2E-C3 | silent misreport | med-high | plugin `wta.py:1490`, `:1207` | Status sends no `--yes` but accepts an `ok` close-out (one that acted, or contradicts the protocol). It prints "no worktree announced"; it prints the same line above "wta could not answer" on a crash. | yes |
| R2E-C1 | bad confirm command | med | plugin `wta.py:668`; Java `WtaCaseRendering.confirmCommand` | An announce run with `--check` yields `… --check --yes --plan D`, which the engine refuses (USAGE-INVALID, 20). Paths with spaces and unicode are quoted correctly. | yes (I re-ran it) |
| R2E-C4 | silent misreport | med | plugin `wta.py:659`; Java `WtaAnnouncement.lines` | Information lines that are missing or have the wrong type become `[]`, which renders as "(clean)" / "nothing unpushed". | yes |
| R2E-C6 | acts without confirm | med | plugin `wta.py:914` vs `:1018` | `skt close-out` refuses a wta without WTA-PLAN-REQUIRED, but `skt wta close-out/release/remove` runs it unguarded, so an older wta deletes on the first run. Java `skill-manager wta` has the same gap (not run). | yes (simulated old engine) |
| R2E-C5 | silent misreport | low-med | plugin `wta.py:~975`; Java `WtaCommand` | A warning case on an `announced` answer (the engine emits WTA-PRUNE-SIBLING-KEPT there) reaches only the JSON, not stderr. | yes |
| R2E-C7 | wrong exit | low | plugin `wta.py:439`; Java `WtaResult.decode` | `announced` is accepted for any verb, e.g. `list`, with a confirm command wta rejects. | yes |
| R2E-C8 | latent | low | Java `WtaClient.java:399` | `runOrThrow` throws on `announced`, then prints an unrunnable confirm command and `"error":"wta_announced"`. There is no production caller yet; MRC-34 will add one. | yes |

**What looked sound:**
- the two clients decode alike;
- PLAN-CHANGED works end to end against the real engine;
- neither client adds `--yes`, prompts or hangs;
- the passthrough deadline kills the process group (3 s timeout → 21 in 3.1 s);
- malformed announcements are rejected;
- status on an older wta says "not checked";
- R2D-C1..C6 hold.

**Common causes:**
- **Engine:** a plan names things by path and id, but not by identity, and not by git's own notion of "checked out".
- **Clients:** they render permissively. An unknown kind, type or verb should be DISAGREES, not empty.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

- **7721d887:** the new slice module `AnnounceThenDelete`.
  - Invariants: G1 `DeletedWasAnnounced`, G2 `OtherHomesUntouched`, G3 `StoreDeletedOnlyEmpty`, G4 `OneActAtATime`.
  - One switch per mechanism, each with a regression that fails.
  - `_probe_reach`.
- **f191e21a:**
  - **DEF-MRC49-001:** the store step logs every ref it deletes, at its tip, and keeps the store unless each ref was announced. Adds `StoreRechecksRefs`, `_regression_storeskipscas` and `_probe_keepstore`.
  - **DEF-MRC49-004:** `WorktreeEngine` and its 21 configurations moved to `specs/.history/worktree-engine/retired-by-MRC-49/`.
- **TLC:** 8/8 as declared.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| DEF-MRC49-001 (store step) | `StoreRechecksRefs` + `_regression_storeskipscas` | **placed**; the code has it |
| R2E-E1 (stale registration, path reused) | the model has no paths and no stale worktrees | **owed:** a worktree identity (the path plus the store and admin dir it points into), a user step that reuses a freed path for another store, and a switch `ActVerifiesIdentity` with `_regression_pathreuse` |
| R2E-E3, E5 (in use beyond HEAD) | `InUseByOther` = head only | refinement gap: the model's "checked out" is git's, including rebase, bisect and unreadable HEAD. No new anchor; the fix is code |
| R2E-E4 (id reuse) | the model identifies worktrees by home and store | refinement gap, the same as E1's identity. Covered by the E1 anchor |
| R2E-E2, E6 (G5) | G5 is a property-test obligation | the property harness's kill points miss the `release --checkout` and rename-aside windows. Owed to the engine ticket's harness, not the model |
| R2E-C1..C8 | their code | not model-level |

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2e | 2 (MRC-49, 50) | 2. One merge-and-retest cycle (49→50). One late CI trigger, waited out. | 6 engine (1 high: another home's file; the rest mechanical), 8 client (1 high: a hidden deletion kind) | 1 (DEF-MRC49-001), plus the retirement | 1 anchor (identity), plus the tickets in §5 | 0 |

**Trend:**
- **Engine escapes** went 7 → 7 → 8 → 6. Total losses went from several at 2b, to 0 at 2c, to 3 at 2d, to 1 at 2e, where the loss is another home's uncommitted file, not a commit.
- **Every engine finding is now a named guarantee's refinement gap** in one file, and none recurs from the old design.
- **Client escapes** went 11 → 7 → 6 → 8. The count rose, but they are now about strictness and rendering, not lost answers.

### Skill changes applied or declined

- **Plugin #325** updated `references/worktree-engine.md` for the announce flow. R2E-C6 makes its "a destructive verb without `--plan` deletes nothing" false against an older wta; the fix belongs in the clients ticket.
- **DEF-EPIC-2B-001** (skt's sweep matcher) is still proposed upstream.
- **Owner preference:** close worktrees per merge. Still carried for the skill.

### Model corrections owed by merged tickets

- **From tickets:** DEF-MRC49-001 and 004 are closed (above).
  - DEF-MRC49-002 (two extra live cases): the model's `Events` don't need them.
  - DEF-MRC49-005 (the MRC-28 baseline harness uses old words) goes to MRC-40.
- **Owed by me:** the identity anchor for R2E-E1/E4, before the engine ticket below promotes. The two-store config still needs to complete or be cut further.

## 5. Suggested next steps: the owner's decisions

**Q1. The engine: six refinement gaps in `plan.py`. One bounded ticket, MRC-51?** Recommended. Each fix is local and adds no mechanism:
- **E1:** the digest covers each worktree's state and identity (its `.git` file points into this store's `worktrees/<id>`). The act verifies identity before it removes anything.
- **E2:** release removes branches and the record before the worktree, as `remove` already does, and a re-run by `--checkout` finds what is left.
- **E3, E5:** "in use" is git's own answer (`for-each-ref --format=%(worktreepath)`, which covers rebase and bisect). An unreadable HEAD is refused, not ignored.
- **E4:** the store re-check matches registrations by admin dir and gitdir, not by id.
- **E6:** leftover `*.wta-deleting-*` directories are this engine's own. They are announced and removed on the next run.
- **Harness:** kill points at `release --checkout` and between rename and remove.
- **The model anchor** (identity) lands from me first.

**Q2. Clients: MRC-52 alongside?** Recommended. Make both clients strict, so that anything unknown is DISAGREES and never empty:
- an unknown `delete` kind (C2);
- wrong-typed information lines (C4);
- `announced` for a non-destructive verb (C7);
- an `ok` close-out where status sent no `--yes` (C3).

Also:
- the confirm command drops `--check` (C1);
- warnings on `announced` reach stderr (C5);
- `skt wta` and `skill-manager wta` refuse a destructive verb on a wta without WTA-PLAN-REQUIRED (C6);
- `runOrThrow` returns `announced` as its own result (C8).

**Q3. `close-out --home` and nested child homes.** Today a home's close-out announces, and with confirmation deletes, the namespaces of child homes nested inside it.
- **(a) Recommended:** a child home is another home. It is listed as "kept: a nested home, close it out first", and never in the set (G2 as written).
- **(b)** It stays in the set, because it is announced, and the parent's close-out takes the children with it.

**Q4. Naming: `skt close-out` beside `skt closeout`.**
- **(a) Recommended:** rename the ticket one to `skt ticket closeout`, keeping `skt closeout` as a deprecated alias. `skt close-out` stays as the worktree verb.
- **(b)** Rename the new one to `skt wta close-out` only.

**Q5. Step size and review after 2f.**
- **Recommended:** step 2f is MRC-51 and MRC-52, followed by a **short** review: the step-2e repros, plus one reviewer on identity and step order. The findings are now bounded and local, so a full review is not needed to judge convergence.
- Then MRC-34 alone, as planned.

**Deferred findings carried:**
- DEF-MRC29-001;
- DEF-MRC30-001 and 002;
- DEF-MRC31-001 and 002;
- DEF-MRC44-001 and 002;
- DEF-MRC46-001 and 003 (003 is moot: `--fast` is gone);
- DEF-MRC47-003 and 005 (moot: the remote trust and restore they concern are gone);
- DEF-MRC48-001, 002 and 003 (003 for MRC-34);
- DEF-MRC49-002 and 005 (005 for MRC-40);
- DEF-MRC50-003;
- DEF-EPIC-2B-001.

## Owner's answers (2026-12-14)

- **Q1:** MRC-51, the six engine gaps, before MRC-34. The model's identity anchor lands first.
- **Q2:** MRC-52, client strictness, alongside MRC-51.
- **Q3:** (a) A nested child home is another home. `close-out --home` lists it as kept ("a nested home, close it out first") and never deletes it. This is MRC-51's.
- **Q4:** Rename the ticket command to `skt ticket closeout`, keeping `skt closeout` as a deprecated alias (MRC-52). After MRC-51/52 comes a **full** review: two reviewers.
