# Step-2h review: list and delete, close-out hardening (wave 25, revision 16)

- **Range:** `base=6be0b1a6` (the list-and-delete model and plan revision 16) to `tip=1efad561`. Plugin range: `d0d42e91..17c16f74`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-56 | #571 | b2f6f84a |
  | MRC-57 | plugin #329, then #570 | plugin 17c16f74, then 72544b28 |

- **Returns to an agent, none merged by hand:**
  - MRC-56's CI was red twice: invalid YAML in its deferred file, the new tests missing the scratch git identity, and a case-only test that assumed a case-insensitive file system. Each went back to its agent.
  - One unit-test job failed on a Maven Central resolution error and was re-run.
  - MRC-57 was sent back to reconcile with MRC-56 and render `result.inside`.
- **Epic-agent commits in this range:** plan records 9a735ed0 and 1efad561.
- **Worktrees:** mrc-56 and mrc-57 were retired right after their merges, audited first.
  - mrc-57 had 2 commits held only by its reflog; they were pinned.
  - Before retiring mrc-56 I looked at the `.codex/plugins/cache/.../tla-spec-dev/0.1.0` repository its rehearsal flagged with "3 uncommitted". It is Codex's copy of the plugin at e5755a8d, which is on origin/main; the three changes are deleted test-graph symlinks. Nothing was lost.
- **Rehearsals against the real repo:** both ticket agents rehearsed their own close-out, plan only, as owner Q3 allows. Both were blocked only by the plugin checkout's custody, with no loss.
- **CI:** every merge was green, apart from the release-signal lint and plugin DCO, which are expected to fail.
- **Gate:** owner Q4 at step 2g asked for a full review. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 1efad561)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 185 passed, 9 skipped; 39 cases (1 retired), generated files current | `step-2h/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED (2,266 PASS lines; the only FAIL is the planted HOME-GUARD inner case) | `step-2h/runtests.txt` |
| skt suite, plugin 17c16f74, `SKT_WTA`=epic wta | 1006 passed, 3 skipped | `step-2h/skt-tests.txt` |
| `doc-smoke` graph | PASSED, 126 s (installed runner; the scratch lock wrapper was gone) | `step-2h/doc-smoke.txt` |
| `run_tlc.sh AnnounceThenDelete` | 15/15 as declared; the main config passes at 53,020,324 states (2,812 s). The two-store config is not in the run set (slow, never completed). | `step-2h/model/tlc.txt` |
| MRC-56 property run | 20 × 40 = 800 examples, 0 violations. 1,795 deletions checked: every deleted path lies inside an announced item. 22 acts stopped by the re-walk, 64 case-only spellings, 133 killed acts finished. With the listing and the re-walk off: 6 violating examples. | `tickets/MRC-56/` |
| Step-2g findings | **Engine R2G-E1..E8: closed under the new rule.** Each is now a test in which the other home's item is deleted only as a named item, and the act stops if it changed. **Clients R2G-C1..C8: closed** (MRC-57). The step-2g repro scripts still encode the old "must survive" expectation, so five of them exit 1 by design. | §3 |
| Independent review | 2 read-only reviewers. **Engine: 11 confirmed, 3 of them major. Clients and close-out: 8 confirmed, 1 of them a loss (in both clients).** I re-ran R2H-E1 (both variants), E7 (wtref), E10, E2 (ignored) and R2H-C1, C4, C7, each with its control, and saw each bug. | §3 |

## 1. Hot spots

- **`wta/src/wta/plan.py`, what one inside item is:**
  - the walk never descends into `.git` or a bare directory (`:764-789`);
  - a submodule is a "gitlink" at its HEAD (`:836-840`);
  - `_read_refs` reads only `<common>/refs` (`store.py:282`);
  - the state hash is `git status --porcelain=v2 -unormal`, without ignored files or content (`:700`), and a failed status is a constant state (`:702-704`);
  - the target worktree's own state is not in the digest (`:183`, `:1198`);
  - a store's users come only from registrations (`:797-805`);
  - `_is_bare` is tested before `.git` (`:598`).
- **Clients:**
  - plugin `wta.py:879-905` and Java `WtaAnnouncement.java:82-122` judge an item by HEAD only;
  - `skt status` cuts rows at 6 (`wta.py:1896`);
  - the close-out rehearsal prints a runnable apply line (`closeout.py:999`), and apply has no location check (`:1080`).

## 2. Decisions made implicitly, and guardrails overridden

- **MRC-56 defined an item's state as HEAD's branch and tip, upstream and unpushed count, change counts, and a hash of `git status`.** Nobody chose that this is all the work a repository can hold. Git keeps work in more places:
  - other local branches;
  - the stash and its history;
  - per-worktree refs;
  - submodules' own git directories;
  - ignored files;
  - the contents of files already counted as modified.
  
  Each place outside that definition is a finding (R2H-E1, E2, E7, E11, C1).
- **The target worktree's own uncommitted state stays information, outside the digest.** This was inherited from MRC-49. A nested repository's state is in the digest, so the two levels disagree (R2H-E3).
- **A store's users are its registrations.** `git clone --shared/--reference` borrowers are not counted, although the engine's own catalog text and the old Java custody check counted them (R2H-E10).
- **MRC-57 summarises each item as one line with alarms,** and `skt status` cuts rows. The summary is where C1 and C3 hide work.
- **The rehearsal still prints `apply with: … --accept <digest>`,** and only prose stops a ticket agent from running it (R2H-C7).
- **No guardrail was overridden by a ticket.** No ticket edited `specs/`. Nothing a ticket agent was denied was done by me.

## 3. Where the bugs probably are

**The pattern:**
- **"Whose is it?" is gone.** The engine no longer judges ownership, and every step-2g finding is closed under the new rule. No finding this step is about an exemption, a "copy" guess or a home missed because of who owns it.
- **The findings moved to "is the listing complete?"** Each engine major is a place where git keeps work that the item's state does not read:
  - a submodule's git directory (E1);
  - per-worktree refs (E7);
  - an outside clone borrowing the store's objects (E10).
  
  Each minor is a change that the state hash does not see: ignored files, a new file in an untracked directory, a second edit to a modified file, the target's own files, a failed `git status` (E2, E3, E11).
- **On the client side, one finding loses work:** the summary reads HEAD only, so a local-only branch and a stash, which the engine *did* name, print as "clean, nothing unpushed" (C1, C2).
- **Two closed questions would replace the enumeration** (Q1):
  - "which commits exist only here", asked of git once per git directory;
  - "is anything in this tree different from what was announced", answered by a fingerprint of every file.
- **Trend:**
  - **Engine escapes:** 7 → 7 → 8 → 6 → 5 → 8 → **11 (3 major)**.
  - **Majors:** 3 → 5 → **3**, and none of them is the step-2f/2g class.

### Engine (reviewer E, `6be0b1a6..1efad561 -- wta/`)

| id | breaks | in-scope threat | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- | --- |
| R2H-E1 | G1 | a submodule; commits by a home | **major** | `plan.py:764-789`, `:836-840`, `:1243-1244` | A submodule's git dir (`<store>/worktrees/<id>/modules/<name>`, or `<repo>/.git/modules/<name>`) is never listed. The submodule is a "gitlink" at its HEAD. A commit on a submodule branch that is not checked out is deleted, its sha named nowhere. | yes (I re-ran both variants with controls) |
| R2H-E7 | G1 | commits; stash | **major** (wtref) / minor (stash) | `plan.py:1243-1244`, `store.py:282`, `plan.py:253` | A per-worktree ref `refs/worktree/*` lives in the admin dir, which `_rmtree(admin)` deletes unnamed. Only `refs/stash` is listed; stash@{1..n} live in the reflog and go unnamed. | yes (I re-ran wtref with its control) |
| R2H-E10 | G3 | an outside clone borrowing the store | **major** | `plan.py:797-805`, `:301-308` | A `git clone --shared/--reference` of store T reads T's objects through `objects/info/alternates`. It is never named. `close-out --home A` deletes T, and the clone can no longer read its HEAD. The catalog's STORE-HAS-DEPENDENTS text and the old Java custody check counted alternates borrowers. Predates MRC-56 for `release` of a store. | yes (I re-ran it with its control) |
| R2H-E2 | G1 at its state | edits | minor | `plan.py:700` | Three changes keep the status hash: a new file in an already-untracked directory, a new ignored file (`.env`; ignored files are never named), and a second edit to a modified file. The act deletes the new work. | yes (I re-ran `ignored` with its control) |
| R2H-E3 | G1 at its state (owner question) | edits | minor | `plan.py:183`, `:769-771`, `:1198` | The target worktree's own uncommitted state is not in the digest; a nested repository's is. A file written in the target after the announcement is deleted. | yes |
| R2H-E11 | G1 at its state | a permission error | minor | `plan.py:702-704` | A failed `git status` in a nested repository gives a constant state, and the verb goes ahead. Later edits are invisible. | yes |
| R2H-E4 | G1 "every home named" | a home made before MRC-56 | minor (the directory is announced) | `plan.py:809-817`, `ops.py:385` | A home with no layout, descriptor or marker, whose record sits in a store the walk does not reach, is deleted without being named as a home. | yes |
| R2H-E6 | G3/G4 (DEF-MRC56-001) | concurrent runs | minor (narrow window) | `plan.py:536-576`, `:1424` | Worktree verbs do not lock an inside store. An `add` between the re-walk and the rename loses its store, unnamed. | yes (hook) |
| R2H-E9 | G1 at its state | work-tree content shaped like a repository | minor | `plan.py:598`, `:772-775` | `_is_bare` is tested before `.git`, so a repository whose top holds `HEAD`, `objects/` and `refs/` is listed as an empty store, and the walk stops there. | yes |
| R2H-E5 | only refusal = unreadable; G5 | a permission error | minor (cannot finish) | `plan.py:772-789`, `:1128` | An unreadable directory inside a nested `.git` is not seen, so there is no DIR-UNREADABLE. The act fails part way, and every re-run fails the same way. | yes |
| R2H-E8 | cannot finish | very deep trees | low | `plan.py:622`, `:770`, `:789` | A tree deeper than PATH_MAX reports `internal: OSError ENAMETOOLONG` instead of a refusal. Nothing is lost. | yes |

**Deferred items, judged:**
- **DEF-MRC56-001:** holds, and is reproduced (E6); the window is wider than recorded. Cheap fix: lock inside stores, as `close-out --home` does.
- **DEF-MRC56-002:** confirmed and inconsistent: one level up refuses STORE-HAS-DEPENDENTS, one level down lists the users. An owner rule (Q1).
- **DEF-MRC56-003:** resolved by MRC-57.

**What looked sound:**
- **G5:** kills at every step and after each rename, for all four verbs, with an inside store that has an outside user and a nested home. Every re-run completed.
- `close-out --home` locks inside stores and names their outside users;
- an unreadable work-tree directory refuses DIR-UNREADABLE, before or after the announcement;
- symlinks are neither walked nor followed;
- a new top-level untracked file in a nested repository gives PLAN-CHANGED;
- identity comparison;
- WTA-HOME-NESTED no longer fires.

### Clients and close-out (reviewer C: MRC-57, #570 / plugin #329)

| id | class | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- |
| R2H-C1 | hidden work, then loss | **high** | plugin `skt/wta.py:879-905` | An inside repository holds a local-only branch `side` and a stash. wta's item lists both in `refs`, but skt cuts `refs` to a count and judges HEAD only: "clean, nothing unpushed; 3 ref(s)", no `!!`. The plan is READY, and apply deletes both commits. A bare store with commits found only here never alarms either. | yes (I re-ran it with its control) |
| R2H-C2 | hidden work | **high** | Java `WtaAnnouncement.java:82-122` | The same in Java: `insideAlarms()==0`. | yes |
| R2H-C3 | hidden work | med | plugin `wta.py:1896`, `:1902-1912` | `skt status` text shows 6 rows then "… +3 more". A cut `!! 1 UNCOMMITTED` row disappears, and the next line says "nothing uncommitted and nothing unpushed". | yes |
| R2H-C4 | hidden work; docs overclaim | med | engine `plan.py:700`; docs `closeout-agent.md:124-125`, `worktree-engine.md:233-234` | The client side of R2H-E2: 40 more files in an untracked directory and 199 more edits to a modified file give no PLAN-CHANGED, contradicting the docs. | yes (I re-ran it with its control) |
| R2H-C7 | acts without the epic agent | med | plugin `closeout.py:999`, `:1080` | The rehearsal prints a runnable `apply … --accept <digest>` line. Run from the ticket worktree, it deleted the worktree. Only prose guards it. | yes (I re-ran it with its control) |
| R2H-C8 | doc / role | med | plugin `closeout.py:540`, `:494`; `git-issue-workflow/SKILL.md:150-155` | An ordinary (non-epic) ticket's documented flow is "apply runs them", but its plan now says "only the epic agent applies", and commit plus close-out is blocked. | yes |
| R2H-C5 | hidden blocker | low | plugin `closeout.py:708`, `:789-791` | The 6000-character cap can cut a second blocker's unit name out of the plan. The wta listing is not capped. | yes |
| R2H-C6 | strict-reader edge | low | plugin `wta.py:843-850`; Java `WtaAnnouncement.java:294` | An item without `status` passes both readers, and both drop its alarms. The two readers disagree on `refs: []`. Today's engine always sends `status`. | yes |

**Deferred items, judged:**
- **DEF-MRC56-003:** resolved.
- **DEF-MRC57-001:** holds for stderr. `apply.json` keeps wta's placeholder remedy and the old argv as a record, which is safe.

**The `.codex` cache:**
- **What it is:** every ticket worktree holds `.codex/plugins/cache/.../tla-spec-dev/0.1.0`, a git clone. On the epic worktree it sits at an old commit, 79095589. Its "3 uncommitted" are three test-graph symlinks the copy does not keep.
- **Why it matters:** every rehearsal therefore carries at least one `!!`, which teaches readers to ignore the alarm. An agent's edits through that path, which is the one Codex loads, would look like "the usual 3".
- **Reviewer's recommendation:** make the copy clean (keep the symlinks) rather than hide it (Q3).

**What looked sound:**
- no `--yes` line anywhere in plan, show, rehearsal, `remaining` or apply's stderr;
- PLAN-CHANGED stops apply with nothing deleted;
- the wta listing is never cut by the cap;
- the strict readers handle absent / null / non-list `inside`, unknown kinds and missing fields;
- spaces and unicode in paths;
- apply refuses old plans with local steps plus a close-out;
- the epic-ticket docs and briefs agree that an epic ticket rehearses and never applies.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

- **6be0b1a6 (before the range):** `ListNested` and `ActRewalks` replace `RefuseNested`; `_regression_nestedsilent` and `_regression_norewalk` fail G1; `_probe_deletesnested` and `_probe_rewalkstops` are reached.
- **TLC:** 15/15 as declared on the tip.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| R2G-E1..E8 (whose is it) | `ListNested` + `ActRewalks` and their regressions | **placed**; the code has it, and MRC-56's tests carry the new expectation |
| R2H-E1, E7, C1/C2 (commits only here, missed) | the model's work is a branch tip per home and store; it has no "other refs" or submodules | **refinement gap.** Under Q1 (a), the anchor is one predicate: an item's state includes the set of commits reachable from any of its refs, reflogs or nested git directories and not from a remote-tracking ref. The property harness gains submodules, per-worktree refs, stash history and local-only branches |
| R2H-E2, E3, E11, C4 (the state hash) | `Commit` changes a tip; file contents are not modelled | **refinement gap.** Under Q1 (a), the digest covers a fingerprint of the tree; the model's `ActRewalks` already says "unchanged since the announcement", and the fingerprint is how the code meets it |
| R2H-E10 (store borrowers) | `OthersEmpty` counts registrations | **owed per Q2:** a borrower is a user (`AddTakesLock` already covers adding one) or out of scope |
| R2H-C7 (apply from the ticket worktree) | none: the model has no roles | code-level guard (Q4) |

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2h | 2 (MRC-56, 57) | 2. Three red CI runs returned to MRC-56's agent; one infra re-run; one reconcile cycle (57 after 56). | 11 engine (3 major: listing completeness; R2G all closed), 8 client/close-out (1 loss in both clients) | 1 (list-and-delete, before the range) | the Q1 anchor, plus the tickets in §5 | 3 (MRC-56 CI) + 1 infra |

**Trend:**
- The ownership class is closed. The step-2h majors are a different and narrower class: places git keeps work.
- Patching each place (submodules, worktree refs, stash history, ignored files, alternates) would be the third open-ended enumeration in a row.
- Q1 (a) replaces it with two closed checks. That is the step-sizing trigger for a simpler rule, not a fourth patch round (`references/validation-review.md`).

### Skill changes applied or declined

- **Plugin #329 (MRC-57):** close-out hardening (R2G-C1, C3..C8), rendering of `result.inside`, and the references and briefs saying "rehearse, never apply" (DEF-MRC55-001).
- **Owed:**
  - R2H-C8 (the ordinary-ticket flow in `git-issue-workflow/SKILL.md`);
  - R2H-C4's doc overclaim;
  - both go to the clients ticket in §5.
- **DEF-EPIC-2B-001** is still proposed upstream.

### Model corrections owed by merged tickets

- None owed by MRC-56/57 to the current model.
- The two-store config still needs to complete or be cut.
- Owed by me before the engine ticket: the Q1 anchor (commits only here, and the fingerprint as the meaning of "unchanged").

## 5. Suggested next steps: the owner's decisions

**Q1. What one listed repository's "state" means.**
- **(a) Recommended: two closed questions instead of a list of places.**
  - **"Commits that exist only here":** for every git directory found (including inside `.git`: submodules' `modules/*`, `worktrees/*`), ask git once for every commit reachable from any ref, reflog, stash entry or per-worktree ref, and not from a remote-tracking ref. The announcement lists them (count and shas), and the clients alarm on any. That covers R2H-E1, E7, C1 and C2 without naming each place git keeps refs.
  - **"Anything different since the announcement":** the digest covers a fingerprint of every file in each deleted directory: path, size, mtime and inode, including ignored files, the target's own files and `.git` internals. The re-walk recomputes it, and any difference is PLAN-CHANGED. That covers R2H-E2, E3, E11 and C4 without git having to describe the change.
  - **The small ones:**
    - test `.git` before "bare" (E9);
    - walk `.git` and bare directories for readability (E5);
    - an unreadable or failed `git status` refuses like an unreadable directory (E11);
    - a deep tree refuses (E8);
    - worktree verbs lock inside stores (E6);
    - write the home marker when a home is created (E4);
    - DEF-MRC56-002: one level up lists users like one level down.
  - **The cost:** the fingerprint stats every file, which matters for large trees (`node_modules`, build output). MRC-34 measures it (DEF-MRC53-003).
- **(b)** Patch each finding as listed.

**Q2. Clones that borrow a store's objects (`git clone --shared`).** wta cannot know every clone on the disk.
- **(a) Recommended:**
  - name borrowers wta can find: registered worktrees and the repositories of known homes whose `objects/info/alternates` point at the store;
  - document that a `--shared` clone made outside wta and outside any home is out of scope, like hostile git config.
- **(b)** Refuse to delete any store at all while it could be borrowed. That means never deleting a store.

**Q3. Tickets for step 2i.** Recommended, two alongside each other:
- **MRC-58, engine:** Q1 (a) and Q2 (a), with each R2H-E repro as a test and the harness gaining submodules, per-worktree refs, stash history, local-only branches, ignored files and re-edits. The model anchor lands from me first.
- **MRC-59, clients and close-out:**
  - **C1, C2:** render "commits only here" and alarm on it; never print "clean" from HEAD alone;
  - **C3:** never cut an alarmed row;
  - **C5:** name every blocker;
  - **C6:** a state kind without `status` is DISAGREES, and both readers agree;
  - **C7:** apply refuses a plan that closes a worktree when run from inside that worktree;
  - **C8:** the role line and the local-steps block apply to epic tickets only, or `SKILL.md` changes;
  - **C4:** the doc overclaim;
  - **the `.codex` cache:** Codex's copy of a plugin keeps its symlinks, so it is clean (skill-manager's agent sync).

**Q4. The review after step 2i.** Recommended: full again. Then MRC-34 alone.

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
- DEF-MRC56-001 and 002 (to MRC-58);
- DEF-MRC57-001 (fixed inline);
- DEF-EPIC-2B-001.

## Owner's answers (2026-12-16)

- **Q1: commits only here, plus git's own view of changes; no fingerprint of every file.**
  - **The owner's words:** "it doesn't need a fingerprint of every file - only git tracked stuff. And if a branch doesn't exist. There's literally no reason to look at every file, maybe dirty files in git history, and if a branch doesn't exist in remote, stuff like that."
  - **The rule:**
    - **Commits that exist only here:** for every repository inside a deleted directory, submodules included, ask git for every commit reachable from any branch, stash entry, reflog or per-worktree ref and from no remote-tracking ref. List them (count and shas). This covers a branch that does not exist on the remote.
    - **What git reports as changed:** the digest covers `git status` (tracked changes, and untracked files git reports, including inside untracked directories) plus a hash of the tracked changes' content (`git diff HEAD`), so a second edit to a modified file is a change. This applies to the target worktree too (R2H-E3).
    - **Not looked at:** files git ignores, and files git does not report. They are not named, and a change to them is not PLAN-CHANGED. This is written into the threat model.
- **Q2: `--shared` clones are out of scope.**
  - **The owner asked:** "Why are we cloning shared? I thought we were using worktrees? Is this a realistic issue?"
  - **My answer:** no.
    - wta only makes worktrees.
    - The only `--shared` clone in the code is skt's throwaway rehearsal clone in a scratch directory, discarded after the dry run.
    - The alternates check is in the old pre-wta Java custody code that MRC-34 replaces.
    - The reviewer made the clone by hand.
  - **Consequence:** R2H-E10 is recorded as out of scope, and the catalog text that mentions alternates borrowers is corrected in MRC-58.
- **Q3: yes.** MRC-58 (engine) runs alongside MRC-59 (clients, close-out, Codex's plugin copy).
- **Defaults kept:** a full review after step 2i (Q4), and steps of two tickets (Q5).
