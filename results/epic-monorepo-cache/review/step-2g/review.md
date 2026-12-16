# Step-2g review: refuse nested homes, client rendering, close-out plan (waves 23–24, revision 15)

- **Range:** `base=7aef48d0` (the step-2f answers and the nested model) to `tip=4a788807`. Plugin range: `ece7d54d..d0d42e91`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-53 | #566 | 28d5b199 |
  | MRC-54 | plugin #327, then #565 | plugin b6a1cdd2, then 51e58f1d |
  | MRC-55 | plugin #328, then #567 | plugin d0d42e91, then 4ee22ebb |

- **Two returns to an agent, no merge by hand:**
  - MRC-53's first CI run was red. MRC-51's Java test `WtaStrictTest` still expected a nested home to be "kept", so it went back to its agent, which rewrote the case for the refusal.
  - MRC-54 was sent back to reconcile with MRC-53. It rebased with no conflict and mapped `WTA-HOME-NESTED`.
- **Epic-agent commits in this range:** plan records caf43783, 59b8da28 and 4a788807.
- **Worktrees:** mrc-53, mrc-54 and mrc-55 were each retired right after their merges, audited first. One commit held only by a reflog (mrc-54's ede4882c) was pinned. `--force` was used only over the `plugin:tla-spec-dev` custody skew.
- **The real project repo was touched once, read-only.** As MRC-55's issue and my brief asked, its agent rehearsed its own worktree's close-out (`skt ticket closeout plan`). That wrote plan state under `/Users/hayde/IdeaProjects/skill-manager/.git/skt-closeout/` and ran wta's announcement (no `--yes`) against the real store. Nothing was deleted. This conflicts with the standing rule "never run skt or wta against the real project repo" (Q3).
- **CI:** every merge was green, apart from the release-signal lint and plugin DCO, which are expected to fail.
- **Gate:** owner Q4 at step 2f asked for a full review. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 4a788807)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 161 passed, 8 skipped; 38 cases, generated files current | `step-2g/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED (2,262 PASS lines; the only FAIL is the planted HOME-GUARD inner case) | `step-2g/runtests.txt` |
| skt suite, plugin d0d42e91, `SKT_WTA`=epic wta | 966 passed, 3 skipped | `step-2g/skt-tests.txt` |
| `doc-smoke` graph | PASSED, 139 s | `step-2g/doc-smoke.txt` |
| `run_tlc.sh AnnounceThenDelete` | 13/13 as declared; the main config passes at 21,874,440 states (1,098 s). The two-store config is not in the run set (slow, never completed). | `step-2g/model/tlc.txt` |
| MRC-53 property run | 20 × 40 = 800 examples, 0 violations. 317 nested homes, 164 unreadable directories, 117 kills. The first run found 12 violating examples (one engine gap, fixed by `_aside_of`; one harness bug). | `tickets/MRC-53/` |
| Step-2f repros | **Engine R2F-E1..E5 and the `_rmtree` defect: closed** (MRC-53 reports each repro exits 0; reviewer E re-confirmed the unreadable cases). **Clients R2F-C1..C5: closed** (MRC-54; reviewer C confirmed `--ye --pl D` is USAGE-INVALID through both). | §3 |
| Independent review | 2 read-only reviewers. **Engine: 8 confirmed, 5 of them major. Clients and close-out: 8 confirmed, 2 of them losses.** I re-ran R2G-E1, E2, E3, E6, E8 and R2G-C1, C4, C5, C7, each with its control, and saw each bug. | §3 |

## 1. Hot spots

- **`wta/src/wta/plan.py`, the walk and its exemptions:**
  - the worktree's own `<wt>/.skill-manager` exemption (`:189-190`, `:659`);
  - `_walk` stopping at any home layout (`:595-598`);
  - the "a copy of a worktree still at its own path" rule (`:666-668`, `:766-770`);
  - `_foreign`, which ignores stores inside the target (`:640-692`);
  - records found only through stores already in the cache (`:681-691`);
  - `_aside_of` after a kill (`:626-630`, `:760-764`, `:795-799`);
  - `_rmtree`'s retry chmod of the target's parent (`:917-921`).
- **Plugin `skills/skt/src/skt/closeout.py`:**
  - rehearsal's block conditions (`:690-709`) and `_run_steps` (`:1123-1180`);
  - `_run` (`:88-91`): no `GIT_TERMINAL_PROMPT=0`, no new session, no timeout;
  - apply's charge mapping (`:1091`, `:1215`) and `remaining_commands` (`:1069`, `:1101`);
  - the runnable `--yes` line in rehearsal output (`:519`, `:874-881`).

## 2. Decisions made implicitly, and guardrails overridden

- **MRC-53's walk exempts a worktree's own `.skill-manager`,** so that a ticket worktree's home is not "another home". Nobody chose that the exemption also hides everything *inside* that home, because the walk stops at every home layout. That is R2G-E1 and R2G-C2.
- **MRC-53 kept MRC-51's "copy" inference:** a worktree whose registered path still exists is assumed to be a copy and is skipped. It compares paths as strings and never checks that the registered path is still that worktree (R2G-E2, E6).
- **The guard for a store inside the target that has dependents outside it** exists only in `plan_close_out_home` (STORE-HAS-DEPENDENTS). The other verbs were never given it (R2G-E3).
- **"Another home" is recognised by layout or by a record that is found.** Records are found only through stores already in hand, so a marker-less home whose worktrees and store sit outside is invisible (R2G-E8). MRC-53 chose to write no marker file.
- **MRC-55's apply confirms wta right after the plan's local steps,** with the digest covering only names and tips, so files those steps write are deleted (R2G-C1). Its "nothing waits on a prompt" covers stdin but not git's `/dev/tty` prompt (R2G-C3).
- **MRC-55 prints a runnable `--yes --plan` line in the rehearsal,** which is the ticket agent's output, and after a refusal at apply time (R2G-C5, C7). Under Q6 the agent must never confirm.
- **No guardrail was overridden by a ticket.** No ticket edited `specs/`. Nothing a ticket agent was denied was done by me. The one exception to a standing rule is the rehearsal against the real repo, above (Q3).

## 3. Where the bugs probably are

**The pattern:**
- **Engine:** all five major findings are again the engine deciding *what in a directory is someone else's*. Step 2f changed "keep" to "refuse", which removed half of that obligation (keeping), but the other half (finding) is still open-ended:
  - an exemption (the worktree's own home) that hides what is under it;
  - an inference ("a copy") that skips instead of refusing;
  - a store check that only one verb has;
  - a home that is only found if its record is found.
  Each place the search is wrong is a deletion. Outside the walk, the engine is sound: identity, release, `allow_abbrev`, JSON `--help`, unreadable directories and the rewalk all held.
- **Close-out plan:** MRC-55 is new. Its two losses come from composing steps (local steps, then a confirm that deletes their output) and from its own home being invisible to the engine (C2 = E1). The rest is reporting and docs.
- **Trend:**
  - **Engine escapes:** 7 → 7 → 8 → 6 → 5 → **8 (5 major)**.
  - The findings move from one rule to the next, so the remaining risk is in the *finding* model itself, not in one defect.

### Engine (reviewer E, `7aef48d0..4a788807 -- wta/`)

| id | breaks | in-scope threat | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- | --- |
| R2G-E1 | G2 (a worktree not in the plan must refuse) | another home's checkout inside a ticket worktree's own home: the normal project-home layout | **major** | `plan.py:189-190`, `:595-598`, `:659`, `:687` | `<wt>/.skill-manager` is exempt as the worktree's own home, but `_walk` stops at every home layout, so nothing inside it is seen. Home P's unit worktree at `A/repo/.skill-manager/skills/unit` is deleted, uncommitted work and all, by `close-out --worktree`, `close-out --home`, `remove` and `release`. | yes (I re-ran it with its control) |
| R2G-E2 | G2 | a case-only path difference on APFS | **major** | `plan.py:666-668`, `:766-770` | `realpath` keeps the typed case, so B's registration `.../HOMES/A/sub/B/repo` does not match the walked path, and since that path exists, B's worktree is skipped as "a copy". The act deletes B's uncommitted work. | yes (I re-ran it with its control) |
| R2G-E3 | G3, G2 | a store inside another home's worktree | **major** | `plan.py:640-692` | `_foreign` ignores stores inside the target. `close-out --worktree`, `remove` and `release` delete store T while home B has a worktree of it outside A; B's branch and commit are lost. | yes (I re-ran it with its control) |
| R2G-E6 | G2 | a moved worktree plus a reused path | **major** | `plan.py:666-668`, `:766-770` | B moves its worktree into A and B's old path is reused by a plain directory. The "copy" rule checks only that the registered path exists, so B's real worktree is deleted. | yes (I re-ran it with its control) |
| R2G-E8 | G2 | a marker-less home inside A, with its worktrees and store outside | **major** (announced only as part of A's directory) | `plan.py:681-691` | B's record is never read, because nothing leads to its store. `close-out --home A` deletes B's home directory. | yes (I re-ran it with its control) |
| R2G-E4 | G5 | kill -9 after the rename aside | minor (stuck, no loss) | `plan.py:189-190`, `:659` | The exemption is keyed on `A/repo/.skill-manager`, not the leftover's name, so every re-run refuses WTA-HOME-NESTED forever. | yes |
| R2G-E7 | ownership by record | kill -9 | minor (announced but wrong) | `plan.py:626-630`, `:760-764`, `:795-799` | B's killed `remove` leaves a leftover in A. A's `close-out --home` claims it through `_aside_of` and deletes B's registration as A's own. | yes |
| R2G-E5 | none (a change outside the plan) | a permission state | low | `plan.py:917-921`, `:1050-1051` | The retry makes the target's parent writable: home A at 0555 becomes 0755. Bounded; it removed nothing outside the target. | yes |

**Deferred items, judged:**
- **DEF-MRC53-001 (fixed inline):** holds.
- **DEF-MRC53-002:** confirmed; every probe fails closed (an "internal" STEP-FAILED, no loss). Correctly deferred.
- **DEF-MRC53-003:** a cost, for MRC-34.
- **DEF-MRC53-004:** out of scope (hostile layout). A bare store deleted whole is never walked either; same class.

**What looked sound:**
- `allow_abbrev=False` on every subparser, and one JSON document for every `-h`/`--help`;
- an unreadable directory refuses at announce and at act;
- symlinks are not followed by the walk or by `rmtree`;
- `_rmtree` cannot loop and removed nothing outside its target;
- the five rewalk sites;
- `close-out --home` with an inside store and an outside dependent refuses STORE-HAS-DEPENDENTS;
- case mismatches on a home's *own* records fail closed.

### Clients and close-out plan (reviewer C: MRC-54 #565 / plugin #327; MRC-55 #567 / plugin #328)

Closeout repros stand in for `skill-manager home close-out` with a fake (as MRC-55's own tests do), so they show nothing about what the real home close-out would catch.

| id | class | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- |
| R2G-C1 | loss | **high** | plugin `closeout.py:690-709`, `:1123-1180` | A ticket plan with a local step (a spec or workflow close) and no commit is READY and "(clean)". Apply runs the step in the worktree, then confirms wta's close-out of the same worktree; the digest covers only names and tips, so the confirm succeeds and deletes the close record the plan just wrote, never committed. | yes (I re-ran it with its control) |
| R2G-C2 | loss (engine) | **high** | `plan.py:595-597`, `:190` | R2G-E1 through `closeout apply`: another repository's worktree with uncommitted work, and another home, placed under the worktree's own home after the plan, are both deleted with no refusal. The fingerprint does not change, since `.skill-manager` is gitignored. | yes |
| R2G-C3 | hang | med | plugin `closeout.py:88-91`, `:573`, `:657` | git asks for credentials on `/dev/tty`. `_run` sets no `GIT_TERMINAL_PROMPT=0`, starts no new session and has no timeout, so `closeout plan` against an origin that needs credentials waits forever under a terminal. | yes |
| R2G-C4 | silent misreport | med | plugin `closeout.py:1091`, `:1215` | Any confirm answer other than `ok` or PLAN-CHANGED is charged "refused, nothing was deleted", including WTA-STEP-FAILED, after which wta had deleted the branch and renamed the worktree aside (its own `result.deleted` says so). | yes (I re-ran it with its control) |
| R2G-C5 | confirm printed after a refusal | med | plugin `closeout.py:1069`, `:1101` | After a refusal, an error, or a failed home close-out at apply, apply prints the old `wta close-out ... --yes --plan <old digest>` as "left to run". Run by hand after removing the cause, it deleted the worktree with no re-plan and no home close-out. | yes (I re-ran it with its control) |
| R2G-C7 | protocol | low-med | plugin `closeout.py:519`, `:874-881` | The rehearsal (the ticket agent's output) prints the step as a runnable `--yes --plan` line and wta's "To delete exactly this set, run: …". Running it bypasses the epic agent, the fingerprints and the home close-out. | yes (I re-ran it with its control) |
| R2G-C6 | doc | med | plugin `git-issue/references/epic-assignment.md:143`, `git-issue-workflow/references/complete.md:339`, `git-issue/references/regression-close.md:284`, `skt/references/worktree-engine.md:124-125` | Three references still tell a ticket agent to run `home close-out`; `worktree-engine.md` tells "the agent" to run the `--yes` line. | yes |
| R2G-C8 | silent misreport | low | plugin `closeout.py:351`, `:435` | Only JSON `false` turns the close-out off; `"false"`, `0` and `"no"` pass validation and plan the deletion. | yes |

**Deferred items, judged:**
- **DEF-MRC54-001:** valid, low: the repro needs `exit 0`.
- **DEF-MRC54-002:** valid, low; it matters only for pinned engines before MRC-53.
- **DEF-MRC55-001:** valid and wider (R2G-C6).
- **DEF-MRC55-002:** valid and worse: the engine sees nothing at all under `<wt>/.skill-manager` (R2G-C2 = R2G-E1).
- **DEF-MRC55-003:** valid, low.
- **DEF-MRC55-004:** valid as a design limit; R2G-C1 is the no-commit case it misses.

**What looked sound:**
- fingerprints at apply catch an untracked file; wta's PLAN-CHANGED catches a branch switch; a new branch and a stash survive;
- apply re-checks the plan digest and `--accept`, will not run twice, never re-announces and acts after PLAN-CHANGED, and a killed apply re-run fails closed;
- the home close-out step only reads, and nothing is deleted before wta's confirm;
- the 6000-character cap cannot clear a blocker;
- teardown plus close is blocked; `close_worktree` is a no-op on the main working tree;
- older engines are refused by both clients on every path;
- all 38 cases decode in skt and Java with no DISAGREES, and no refusal render contains `--yes`;
- wta runs with stdin closed and in its own session in both clients.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

- **None in this range.** The nested-home model (`RefuseNested`, `_regression_nestedkeep`, `_probe_refusednested`) landed before it, in 7aef48d0.
- **TLC:** 13/13 as declared on the tip.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| R2F-E1, E4, E5 (nested homes) | `RefuseNested` + `_regression_nestedkeep` | **placed** (7aef48d0); the code has it, and the step-2f repros are closed |
| R2G-E1, E2, E3, E6, E8, C2 (the walk's blind spots) | the model's `nest[h]` is an oracle: the engine always knows what is inside a directory | **refinement gap.** The model cannot see a search that misses. Under Q1 (a), the model's rule becomes "refuse unless every git entry inside is in the plan", which is a property the adapter and the property harness can check exhaustively, and the harness gains the five layouts the reviewers used |
| R2G-E4, E7 (kills) | `Kill` + G5 | refinement gap: exemptions and `_aside_of` do not follow the leftover name |
| R2G-C1 (close-out deletes its own output) | none: the model has no ticket plan | **owed if Q2 keeps plans that both act locally and close the worktree**; recommended (a) blocks them instead |
| R2G-C3..C8 | their code | not model-level |

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2g | 3 (MRC-53, 54, 55) | 3. One red CI returned to its agent (53), one reconcile cycle (54 after 53). | 8 engine (5 major: the walk's blind spots; R2F all closed), 8 client/close-out (2 losses, one of them E1 again) | 0 (the nested anchor landed before the range) | the "accounted for" anchor (per Q1), plus the tickets in §5 | 1 (MRC-53 CI) |

**Trend:**
- **Engine escapes** went 7 → 7 → 8 → 6 → 5 → 8.
- Two rule changes in a row (keep → refuse) each closed their own findings and the next search found new ones in the same place: deciding what is someone else's by looking for it.
- **This is the step-sizing trigger for a deeper change, not a third patch** (`references/validation-review.md`): repairs keep reopening the same class.

### Skill changes applied or declined

- **Plugin #327 (MRC-54):** `skt status` reads the delete set; refusal rendering; strict readers.
- **Plugin #328 (MRC-55):** `skt ticket closeout` plans the home and worktree close-out; rehearse vs apply; git-epic-workflow, git-issue-workflow and skt references updated so ticket agents no longer run `home close-out`.
- **Owed (R2G-C6 / DEF-MRC55-001):** three more references still say the old thing. They go to the close-out ticket in §5.
- **DEF-EPIC-2B-001** is still proposed upstream.

### Model corrections owed by merged tickets

- **None owed by MRC-53/54/55 to the current model.**
- **The two-store config** still needs to complete or be cut further.
- **Owed by me, before the engine ticket:** the anchor for whichever Q1 rule the owner picks.

## 5. Suggested next steps: the owner's decisions

**Q1. The engine's walk: patch the blind spots, or change what it looks for?**
- **(a) Recommended: refuse anything not accounted for.** Instead of looking for *another home*, the engine refuses a deletion when the directory holds anything it cannot account for in this plan:
  - **What counts:** any git entry (a `.git` file or directory, a bare repository, a store) and any home, anywhere inside, with no early stop and no exemption.
  - **No "copy" rule:** a registered worktree whose path exists elsewhere refuses ("moved or copied, decide first"). Paths compare by file identity (device and inode), never as strings, so case and Unicode forms cannot split them.
  - **A worktree's own home is in the plan, not exempt:** `close-out --worktree` also plans the units of `<wt>/.skill-manager` that are that home's own by record. Anything else inside it refuses.
  - **Stores inside the target** with registrations outside refuse in every verb (today only `close-out --home`).
  - **Homes carry a marker file** written by skill-manager at creation, so a home is found without its record (R2G-E8).
  - **Kills:** exemptions and `_aside_of` follow the leftover's name and the record's owner (R2G-E4, E7). `_rmtree` never chmods the target's parent (E5).
  - **Why it converges:** the check is closed: "is every git entry in here one of mine and in the plan?" It does not need to know whose a thing is, only that it is not this plan's. A miss now refuses instead of deleting.
  - **The cost:** more refusals. A ticket worktree's home holding an unplanned checkout refuses until it is closed out or planned.
- **(b)** Patch the eight findings one by one under the current rule.
- **(c)** Stop the engine deleting directories that hold anything but the worktree's own files: close-out removes the git worktree and branch, and leaves any other directory for a person. Smallest code, and it loses the "delete the whole home" close-out.

**Q2. Tickets for step 2h.** Recommended, two alongside each other:
- **MRC-56, engine,** implementing Q1, with each R2G-E repro and R2G-C2 as a test, and the property harness gaining the reviewers' layouts (own-home contents, case-only differences, inside stores with outside dependents, a move plus a reused path, a marker-less home). The model anchor lands from me first.
- **MRC-57, close-out plan and docs:**
  - **C1:** refuse a worktree close-out in any plan with local steps (they run in an earlier plan);
  - **C3:** `GIT_TERMINAL_PROMPT=0`, a new session and a timeout in `_run`;
  - **C4:** charge `error` separately and quote wta's `result.deleted`;
  - **C5, C7:** never print a runnable `--yes` line outside apply; after a refusal, ask for a new plan;
  - **C6:** the three references, plus `worktree-engine.md`;
  - **C8:** `close_worktree` must be null or a bool;
  - DEF-MRC55-003 (the home's pinned CLI) and DEF-MRC54-001.

**Q3. Ticket agents rehearsing against the real project repo.** Under your Q6 answer, a ticket agent's close step is rehearsing its own worktree's close-out. That necessarily runs `skt ticket closeout plan` and wta's announcement against the real repo, and writes plan state under its `.git/skt-closeout/`. It deletes nothing. The standing rule says no agent runs skt or wta against the real project repo.
- **(a) Recommended:** allow the rehearsal only (plan, never apply), from the agent's own worktree. Apply stays mine.
- **(b)** Keep the rule. Rehearsals run on a scratch clone, and I rehearse the real one at retire.

**Q4. The review after step 2h.** Recommended: full again, since Q1 changes the rule. Then MRC-34 alone.

**Q5. Step size.** Keep two tickets per step until a review finds no major engine escape. Recommended.

**Deferred findings carried:**
- DEF-MRC29-001;
- DEF-MRC30-001 and 002;
- DEF-MRC31-001 and 002;
- DEF-MRC44-001 and 002;
- DEF-MRC46-001;
- DEF-MRC48-001, 002 and 003 (003 for MRC-34);
- DEF-MRC49-002 and 005 (005 for MRC-40);
- DEF-MRC50-003;
- DEF-MRC51-001 and 003 (not losses);
- DEF-MRC53-002 and 004; 003 for MRC-34;
- DEF-MRC54-002;
- DEF-MRC55-004;
- DEF-EPIC-2B-001.

## Owner's answers (2026-12-15)

- **Q1: list and delete, not refuse.**
  - **The owner's question, in their words:** "Isn't that the whole point of skt close-out? Why can't we just include that in the report of things that will be removed? And then when we confirm, we say, ok those are also going to be deleted. When we said, simplify with an apply, I thought this would take care of all these weird edge cases."
  - **My answer:** the losses happened because the announcement named a directory without naming what was inside it. The engine tried to decide whose each thing was, and every miss (an exemption, the "copy" guess, a record it never found) was deleted unnamed. Most of the layouts are contrived. Two are real:
    - the plugin checkout inside every ticket worktree's `.skill-manager`;
    - R2G-C1.
  - **The rule:**
    - every directory to be deleted is itemised: each git entry and each home inside it, with its state;
    - the digest covers the list, and apply deletes exactly that;
    - there is no ownership judgement, no exemption, no "copy" rule and no nested refusal;
    - an unreadable directory still refuses.
  - **Supersedes:** the step-2f "refuse" answer. Design amended; model `ListNested` / `ActRewalks` replaces `RefuseNested`.
- **Q2:** yes. MRC-56 (engine, list and delete) runs alongside MRC-57 (close-out plan and docs).
- **Q3: allow rehearsal only.** A ticket agent may run its own worktree's close-out plan against the real project repo. It never applies.
- **Defaults kept:** a full review after step 2h (Q4), and steps of two tickets (Q5).
