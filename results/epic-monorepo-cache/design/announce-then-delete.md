# Design: wta announces what it deletes, and the agent decides (step 2e)

Status: **agreed by the owner** (2026-12-14; answers in §7).
Supersedes the "engine proves nothing is lost" design that MRC-30..47 built.

## 1. Why we keep failing

Four boundary reviews in a row (steps 2, 2b, 2c, 2d) found about 30 new engine paths that lose work. Our own instruments, the TLA+ model and the 20×40 property runs, found almost none of them first. The reasons:

1. **The engine took on an unbounded job.** To delete a store or a branch safely it had to prove "every commit here exists safely somewhere else". The truth of that depends on all of git: remotes, `insteadOf`, `uploadpack`, `gitProxy`, alternates chains, submodule git dirs, reflogs, other worktrees, and our own trash. Every git feature is one more path.
2. **Every repair added a mechanism, and the next review broke it.** Fingerprints (MRC-45), then the trash (MRC-45), then journaled acts and a trash judge (MRC-47). `trash.py` alone grew to 1045 lines.
3. **No threat model.** Reviewers were told to "try to break it", with no bound. We fixed exotic configurations at the same priority as real ones.
4. **The instruments trail review.**
   - The model takes "published elsewhere" and "where work lives" as abstract values. It found ordering bugs, but it cannot see git mechanics, which is where the bugs were.
   - The property tests' oracle is sound: it recomputes reachability independently. But their generators were added one finding at a time (`wta-failstep`, `wta-print-race`, `wta-restore-later`), so they encode past reviews and never get ahead of them.

The flaw is the obligation itself, not any one repair: **no system can trace every place work might live.** So the engine stops trying.

## 2. The design

**wta does not track or judge work. It names exactly what a destructive verb will delete, an agent confirms, and wta deletes exactly that.** The agent that did the work is responsible for having saved it: committed, pushed, or opened a PR. The engine tells it plainly that nothing is kept.

### 2.1 Announce, then act

Every destructive verb (`close-out`, `release`, `remove`, `uninstall`) runs in two phases.

1. **Announce.** Run without `--yes`, the verb deletes nothing. It prints, as JSON plus a human block:
   - the exact deletion set:
     - worktree directories (absolute paths);
     - branches, each with the tip SHA it will be deleted at;
     - stores (only when no other worktree is registered in them);
     - home files and directories;
   - the warning text, verbatim:
     > This will permanently delete everything listed below. Nothing is kept and nothing can be restored. Any work you have not committed and pushed, or saved elsewhere, will be lost. wta does not check this for you.
   - **for information only, labelled as not a guarantee:** git's own `status --short`, and `log --oneline @{u}..` (or "no upstream") for each worktree. This is printed and never judged.
   - a **plan digest**: a hash of the deletion set, including the branch tips.
2. **Act.** `--yes --plan <digest>` recomputes the deletion set. If it differs from the announced one in any way (a new worktree, a branch that moved, a new store user), wta deletes nothing and answers `WTA-PLAN-CHANGED` with the new announcement. Otherwise it deletes exactly that set:
   - branches with `update-ref -d <ref> <announced-sha>`, so a branch that moved is never deleted;
   - worktrees with `git worktree remove --force` and then the directory;
   - the store last, only if it is still empty.

The digest covers names and tips, not file contents. Edits made inside an announced worktree between the two phases are the agent's to have saved: the warning says so, and that is the point.

### 2.2 Close-out takes one worktree

`skt close-out --worktree <path>` (and `wta close-out --worktree`) closes out a single worktree: its directory, plus its branch if no other worktree uses it. `--home` closes out the whole home as today. Both follow 2.1.

### 2.3 What the engine still guarantees (mechanical, not about work)

These protect other homes and the store's integrity. None needs tracing.

| Guarantee | How |
| --- | --- |
| **G1. Deleted ⊆ announced.** | The plan digest, plus `update-ref -d` at the announced SHA. |
| **G2. Another home is never touched.** | The deletion set is computed only from this home's registrations and namespace (`refs/heads/home/<home-id>/*`). A branch checked out by another home's worktree is not in the set: it is announced as "kept: in use by <path>". |
| **G3. A store is deleted only when no other home holds a worktree or a branch in it.** | Planned under that condition; `wta add` takes the store lock, so nothing can join the store while an act holds it (model: `_regression_addnolock`). |
| **G4. Two wta runs never interleave on one store.** | The store lock (kept from today). |
| **G5. An interrupted act can be re-run.** | Each step is idempotent: a branch already gone is skipped, and so is a directory already gone. A re-run announces what is left. No journal and no trash. |
| **G6. Creating a store never deletes a store that existed or that another run wrote to.** | Create in a temporary directory and `rename` it into place. Today's `rmtree` on a failed create goes. |

### 2.4 What goes

| Removed | Today | Lines (approx.) |
| --- | --- | --- |
| The trash, `trash list/restore`, `prune --trash`, the trash judge | `trash.py` | 1045 |
| Journaled acts, `wta journal` | `ops.py` act plan and resume | ~400 of 1614 |
| Custody: "is this commit held elsewhere", remote trust, gitlink judging | `custody.py` | most of 614 |
| Fingerprint re-check | `fingerprint.py` | 128 |
| `close-out --check --offline/--fast` as a verdict. `--check` becomes the announce phase. `skt status` shows git's own status lines, not "at risk". | `ops.py` | |
| **Refusal cases (~30):** WTA-WORK-*, WTA-TRASH-*, WTA-CHANGED-DURING-OP, WTA-OP-STEP-FAILED, WTA-OP-PRECONDITION-FAILED, WTA-OP-INTERRUPTED, WTA-REC-BASELINE-UNPUBLISHED, WTA-REC-HOLDING-DISAGREES, WTA-CACHE-NOT-JUDGED and the custody-only ones | `cases.yaml` (61 cases) | |

**Kept:**
- `list`, `add`, `prune` (forget registrations whose directories are gone), `move-detect` and `manifest`;
- the store lock;
- the namespace layout `refs/heads/home/<home-id>/*`;
- sync and publish (WTA-SYNC-*, WTA-PUBLISH-*);
- mechanical refusals: STORE-BUSY, NOT-INSTALLED, USAGE-INVALID, NAME-AMBIGUOUS, PATH-ESCAPES-CHECKOUT, CHECKOUT-PATH-OCCUPIED and GIT-TOO-OLD;
- new: `WTA-PLAN-CHANGED`, and `WTA-PLAN-REQUIRED` (`--yes` without `--plan`).

**Open:** `adopt` (turning an existing clone into a worktree). See §6, Q3.

### 2.5 Threat model (for reviewers and instruments)

- **In scope:**
  - an agent or user editing anything at any moment, including between announce and act;
  - two wta runs at once;
  - `kill -9` at any point;
  - disk-full and permission errors;
  - a stale or moved worktree.
- **Out of scope** (recorded, never fixed):
  - hostile git configuration or hooks;
  - processes that hold pipes or files open on purpose;
  - the agent ignoring the announcement.
- **The engine's claims are G1–G6 and parity (§3).** A finding is valid only if it breaks one of them under the in-scope threats.

## 3. Parity with the clone-based homes

**No production path goes through wta today.** The only callers are the hidden `skill-manager wta` passthrough, the `RunWta` effect (built only by tests), `skt status` and `skt wta`. So this redesign changes nothing users run today. MRC-34..37 are the tickets that move these paths onto wta, and each one carries its row's parity test.

"Announce" below means §2.1.

| Today (entry) | Today's git effect and safety | With worktrees | Ticket |
| --- | --- | --- | --- |
| `install` (`InstallCommand`, `Fetcher`) | clone into `skills/<n>`; subpath units keep a clone in `cache/unit-repos` | `wta add`: a worktree of the shared store on `home/<id>/main`; a subpath unit's store is that cache | MRC-34 |
| `uninstall` / `remove` (`LiveInterpreter:2531`) | `deleteRecursive`, **no check at all** | announce + confirm (it gains the warning) | MRC-34 |
| `sync`, `upgrade`, `sync --to` (`SyncGitHandler`, `SyncGitPin`) | stash, fetch, merge, pop; rollback; dirty without `--merge` is held back | the same git operations inside the worktree; fetch lands in the shared store. Unchanged | MRC-34 |
| `sync --from <dir>`, `home sync` | file copy with a 3-way merge | unchanged | none |
| `project resolve` / `project sync --checkout` (`ChildHomeMaterializer:2441`) | `clone <parent store>`, origin reset to upstream | a worktree of the shared store on the child's namespace branch | MRC-37 |
| `project remove` | `deleteRecursive`; keeps modified units | announce + confirm | MRC-37 |
| `home clone` (`HomeCloner:859`) | copies each unit's `.git` | worktrees of the parent's stores; no `.git` copied | MRC-37 |
| `unit publish`, `repo publish` (`UnitPublisher:155-255`, `PullRequestOpener:67`) | `switch skill/<T>-<u>`, commit, push, `gh pr create` | the same, from the worktree. One change: a branch can be checked out in only one worktree, so publish pushes `home/<id>/<b>:skill/<T>-<u>` by refspec rather than switching | MRC-34 |
| `home close-out` (`HomeCloseOut:179`) | a read-only gate: exit 1 on edits or unpushed work | announce (that is the listing) + `--yes --plan`; new `--worktree <path>` | MRC-34/35 |
| `repo release` (`MonoRepoRemover`, `MonoRepoCustody:793-832`) | refuses on uncommitted or unpushed work | announce + confirm | MRC-36 |
| `cache apply/set` (`CacheReshaper:1581`) | may remove a mono-repo worktree after proof checks | Q5 | MRC-36 |
| `skt ticket new` (`new-change.sh:571`, `bootstrap-home.sh`) | `worktree add -b feature/<T>`, then `home clone` + `project resolve` | unchanged for the project repo; the home inside it is built from worktrees (via `home clone`) | MRC-35/37 |
| `skt ticket close` (`close-change.sh:724`) | gate `home close-out`, `repo release --all`, `worktree remove --force`; the branch is kept | announce + confirm through `wta close-out`; the branch goes in the set (owner's §2.2) | MRC-35 |
| `skt ticket sweep [-y]` (`sweep.py:1734`) | dry run; skips dirty, stashed, unpushed or locked worktrees | announce every worktree; `-y --plan` deletes that set | MRC-35 |
| `skt regress close` (`regress.py:1570`) | `worktree remove --force`, `branch -D`; refuses on uncommitted work | announce + confirm | MRC-35 |
| `skt closeout apply` (`closeout.py`) | commit, push, `gh pr` merge and close, then `ticket close` + `sweep --yes` | unchanged up to teardown, which inherits the rows above | MRC-35 |
| `skt status` | `close-out --check --offline --fast` ("at risk" lines) | git's own `status --short` / `@{u}..` lines per worktree, labelled as information | MRC-50 |

## 4. Every past finding, mapped

| Class | Findings | Under this design |
| --- | --- | --- |
| "Held elsewhere" was wrong (remote trust, self-serving remotes, alternates, proxies) | 2-E4, 2b-E1, 2c-E4, 2d-E6, 2d-E7 | **Gone.** No verb asks the question. The announcement lists what goes. |
| Work in a place the judge didn't look (gitlinks, nested repos, submodule git dirs, index flags) | 2-E1, 2b-E3, 2d-E4 | **Gone.** Nothing is judged. git's own status is printed as information. |
| Trash machinery (trash refs inside trashed stores, cross-device, restore, prune) | 2c-E5, 2c-E6, 2d-E1, 2d-E4, 2d-E5, 2d-E8 | **Gone.** No trash. |
| Multi-step acts, saved plans and resume (failed step, interrupted, wrong verb resumes, journal clobbered) | 2b-E6, 2c-E2, 2c-E2b, 2d-E2, 2d-E3, 2d-E5, 2d-E8 | **Gone,** with the journal. An idempotent re-run (G5) replaces it. |
| Check-then-act windows (TOCTOU, load before fingerprint) | 2-E2, 2b-E2, 2c-E3 | **Becomes G1.** The plan digest plus `update-ref -d <sha>` stop a moved branch from being deleted. File edits between the phases are the agent's, by design. |
| Another home's branch or worktree hit | 2c-E1 | **G2,** tested. |
| Store creation and adoption races | 2b-E4, 2b-E5 | **G6.** adopt depends on Q3. |
| Locked or moved registrations | 2b-E7, 2b-E8 | `move-detect` is kept. A locked worktree is announced as locked, and `--yes` overrides it. |
| Clients (2b-C*, 2c-C*, 2d-C*) | 24 | Mostly still apply: parsing, hang guard, exit codes. The rest shrink with the catalog. MRC-50 handles them. |

## 5. Instruments

- **TLA+.** `WorktreeEngine` is replaced by a small `AnnounceThenDelete` spec. Its state is homes, worktrees, branch tips, stores and the store lock. Its actions are user and agent edits at any time, announce, act (possibly killed between steps), and a second engine run.
  - Invariants: `DeletedWasAnnounced` (G1), `OtherHomesUntouched` (G2), `StoreDeletedOnlyEmpty` (G3), `ReRunCompletes` (G5).
  - Regressions: one shipped-value switch each, e.g. act without the digest, or a `-d` without the SHA.
  - The 15 switches and `NoSilentLoss` retire to `specs/.history`.
- **Property tests.** The oracle becomes "the set deleted ⊆ the set announced; other homes' snapshots unchanged; stores deleted only when empty".
  - The generators come from the threat model, not from findings: edits between announce and act, a second wta run, a kill at each step, and a moved worktree.
  - Coverage is reported per guarantee.
- **Reviews.** Briefs carry §2.3 and §2.5. Every finding must name the guarantee it breaks and the in-scope threat it uses. Anything else is logged as out of scope.

## 6. Questions for the owner

**Q1. Today's safety gates.** Several paths already refuse on local dirty or unpushed work: `home close-out`'s exit 1, sweep's skips, `repo release` and `regress close`.
- **Recommended:** replace them all with announce + confirm, so there is one rule everywhere, and keep git's status lines in the announcement as information.
- **Alternative:** keep them as an extra layer. But that is exactly the tracking we are dropping, and the two would disagree.

**Q2. Must every confirmation be two-phase?** If a bare `--yes` acts in one run, agents will learn to pass `--yes` without reading the list.
- **Recommended:** wta acts only with `--yes --plan <digest>`, so the agent must have run the announcement. (Answered in §7: no front end prompts; each returns the key.)

**Q3. `adopt` (953 lines) and migrating existing homes.**
- **Recommended:** drop `adopt`. Migration becomes:
  1. fetch every branch of the old clone into the store (additive, deletes nothing);
  2. add the worktree beside it;
  3. announce the old clone's deletion for the agent to confirm.

**Q4. Where the work happens.**
- **MRC-49 (engine):** delete the trash, journal, custody and fingerprint code; add announce, the digest, `--worktree`, and G1–G6 with tests; trim the catalog.
- **MRC-50 (clients):** the step-2d client fixes (parsing, hang guard, exit codes); the announce/confirm flow in `skt close-out` / `skt wta`; the status lines.
- **Me, first:** the `AnnounceThenDelete` model and its regressions.
- **Then:** the full review you chose. MRC-34..37 then take their amended rows above.

**Q5. `cache apply`** removes mono-repo worktrees automatically while reshaping the cache.
- **Recommended:** it announces too, and `cache apply --yes --plan` confirms. A reshape never deletes silently.

## 7. Owner's answers (2026-12-14)

- **Q1:** Replace every existing work-tracking gate with announce + confirm. That covers `home close-out`'s exit 1, sweep's skips, `repo release` and `regress close`. git's status lines stay in the announcement as information.
- **Q2:** Always two runs, and **no front end ever waits for an answer.** wta, skt and the `skill-manager` CLI all print the list and return at once (exit 0, outcome `announced`), with the key to pass: "pass `--yes --plan <digest>` to confirm you read what will be deleted". A terminal gets no y/N prompt, so an agent is never stuck waiting. A bare `--yes` without `--plan` is refused (`WTA-PLAN-REQUIRED`, and the same for skill-manager and skt). The digest is the key.
- **Q3:** Drop `adopt`. Migration is: fetch the clone's branches into the store, add the worktree, then announce the old clone's deletion.
- **Q4/Q5:** Go ahead: the model first, then MRC-49 and MRC-50, then a full review. `cache apply` announces too and needs `--yes --plan`.

**Step-2e amendments (owner, 2026-12-14; `review/step-2e/review.md` §5):**
- **G2 covers nested homes.** A child home nested inside a home is another home. `close-out --home` lists it as kept ("a nested home, close it out first") and never deletes it.
- **G1/G2 cover identity.** Each worktree is announced with its state (present, missing, or a directory that is no longer it). A worktree step removes a directory only if it is still that worktree.

**Step-2f amendment (owner, 2026-12-14; `review/step-2f/review.md` §5):**
- **Nested homes are refused, never kept.** This supersedes the step-2e "kept" rule. If a directory to be deleted holds another home, or a worktree not in the plan, the answer is a refusal naming it ("close out <child> first"), and nothing is deleted.
  - An unreadable directory refuses.
  - The act walks the directory again under the lock before removing it, and stops on anything new.
  - A record belongs to the home it names, never to the home it sits inside.
- **Close-out is part of the ticket close-out plan.** `skt ticket closeout` plans the home close-out and the worktree close-out:
  - the close-out agent rehearses them as a dry run of the announcement;
  - only the epic agent applies them, confirming with the announced digest.

**Step-2g amendment (owner, 2026-12-15; `review/step-2g/review.md` §5):**
- **List and delete. wta does not judge whose anything is.** This supersedes the step-2f "refuse" rule and the step-2e "kept" rule.
  - **Why:** each engine loss in steps 2f and 2g was something inside an announced directory that the announcement never named, because the engine tried to decide whose it was and missed it, exempted it, or guessed it was "a copy". The confirm then deleted the whole directory. Nothing in the announce-and-apply design needed that judgement.
  - **What gets listed:** every directory the announcement deletes is itemised. That means every git entry inside it (a `.git` file or directory, a bare repository or store, a worktree) and every home (by layout, by marker, or by a record that names it), each with its state:
    - present, with uncommitted or untracked changes;
    - unpushed commits, at the tip it holds;
    - registered in which store, under which home;
    - "home B's worktree at X uses this store" when deleting a store breaks a worktree outside.
  - **No exemptions and no inference:** a worktree's own `.skill-manager` is walked like anything else. There is no "copy" rule. Paths compare by file identity (device and inode), not by text.
  - **The digest covers the itemised list,** so a change to anything inside changes it (PLAN-CHANGED).
  - **The act re-walks each directory under the lock** right before removing it, and stops with nothing removed unless what is inside is exactly what was announced.
  - **The only refusal left:** a directory wta cannot read refuses, because it cannot be listed.
  - **WTA-HOME-NESTED is no longer a refusal.** A nested home is listed and deleted on confirm. The case either goes or becomes information.
- **Who confirms:** the ticket agent rehearses and puts the listing in its hand-back. The epic agent reads it and applies. Rehearsal from the agent's own worktree against the real project repo is allowed (plan only, never apply).
- **Model:** `ListNested` and `ActRewalks` replace `RefuseNested`. `_regression_nestedsilent` (listing off) and `_regression_norewalk` (no re-walk) each fail G1 (`DeletedWasAnnounced`). G2 now lets another home's things go only as named items, which G1 requires to be announced.

**Step-2h amendment (owner, 2026-12-16; `review/step-2h/review.md` §5):**
- **A listed repository's state is git's own view, plus the commits that exist only here.**
  - **Commits only here:** every commit reachable from any branch, stash entry, reflog or per-worktree ref in the repository or its submodules, and from no remote-tracking ref. They are listed with count and shas, and the clients alarm on any.
  - **Changes:** the digest covers `git status` (tracked changes, and untracked files git reports, including inside untracked directories) and a hash of `git diff HEAD`, for the target worktree as well as every repository inside.
  - **Not covered:** ignored files, and anything git does not report. They are not named and do not cause PLAN-CHANGED.
- **Out of scope:** a clone that borrows a store's objects (`git clone --shared` / `--reference`). wta never makes one.
