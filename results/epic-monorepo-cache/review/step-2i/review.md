# Step-2i review: commits only here, clients render them (wave 26, revision 17)

- **Range:** `base=db312e60` (owner's step-2h answers, plan revision 17) to `tip=6feb141e`. Plugin range: `17c16f74..7aaeea31`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-58 | #575 | c4105ba3 |
  | MRC-59 | plugin #330, then #574 | plugin 7aaeea31, then a294e92b |

- **Returns to an agent, none merged by hand:** MRC-59 was sent back once, to rebase onto MRC-58 and render its fields. Both PRs were green on their first CI run.
- **Epic-agent commits in this range:** plan records 00f70288 and 6feb141e.
- **Worktrees:** mrc-58 and mrc-59 were retired right after their merges, audited first.
  - mrc-59 had 2 pre-rebase commits held only by its reflog. Their content is in the rebased commits; they were pinned anyway.
  - mrc-58's rehearsal flagged Codex's plugin copy at e5755a8d (on origin), 3 deleted symlinks. That worktree predates MRC-59's fix.
- **The agents ran skill-manager against a real home once.** MRC-59's agent ran `skill-manager home refresh-plugins` against its own worktree home, to repair Codex's copy there. Nothing outside the worktree was touched. It was told not to repeat this, and did not.
- **Rehearsals:** both ticket agents rehearsed their own close-out, plan only. Both were blocked only by plugin custody.
- **Gate:** the owner keeps a full review after each step. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 6feb141e, plugin 7aaeea31)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 210 passed, 10 skipped; 39 cases (2 retired), generated files current | `step-2i/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED (the only FAIL is the planted HOME-GUARD inner case) | `step-2i/runtests.txt` |
| skt suite, `SKT_WTA`=epic wta | 1046 passed, 3 skipped | `step-2i/skt-tests.txt` |
| `doc-smoke` graph | PASSED, 126 s | `step-2i/doc-smoke.txt` |
| `run_tlc.sh AnnounceThenDelete` | 15/15 as declared; main config passes at 53,020,324 states (2,821 s) | `step-2i/model/tlc.txt` |
| MRC-58 property run | 20 × 40 = 800 examples, 0 violations. With "commits only here" and the git-state digest off: 4 violating examples; with only "commits only here" off: 1 (a submodule commit lost unnamed). | `tickets/MRC-58/` |
| Step-2h findings | **Engine:** every R2H-E repro passes except E4's marker-removed variant (DEF-MRC58-001); E10 and E2 `MODE=ignored` are out of scope by rule. **Clients:** all 8 R2H-C repros pass. C7 and C8 pass partly through wording, so the reviewer checked behaviour directly: apply refuses from inside the worktree it closes by case spelling, firmlink path, symlink and the worktree's home. C8's contradiction survives wherever an `epic/*` ref exists (R2I-C4). | §3 |
| Independent review | 2 read-only reviewers. **Engine: 10 confirmed, 2 major, 1 major only by the rubric (needs a permission error), 1 G5 regression. Clients and close-out: 8 confirmed, no loss, 2 medium.** I re-ran R2I-E5, E9, E7 and R2I-C4, C5, each with its control, and saw each bug. | §3 |

## 1. Hot spots

- **`wta/src/wta/plan.py`, which steps compute a state:**
  - only a deleted worktree or store computes "commits only here" (`:927-950`); a branch step names only the branch tip (`:559-566`);
  - a store's users in `store_states` carry no git state (`:1226-1233`, `:1057-1064`), yet removing the store deletes their admin dirs, index included;
  - readability is checked on directories only (`:839-848`, `:957-964`);
  - an inside item carries 100 shas plus a count, and the digest has no more (`:953-954`, `:1607-1618`);
  - the act's target check compares untracked files and `git diff <tip>`, not the full status hash the digest used (`:783-789`, `:1639`);
  - since MRC-58, a nested `.git` that git cannot read refuses, including the leftover of the act's own killed `rmtree` (`:1106-1114`).
- **`dev.skillmanager.agent.CodexPluginCopy` (new):** picks the newest version directory by string order (`:47`), creates symlinks guarding only the last path component (`:85-90`), and judges staleness by HEAD (`:102`).
- **plugin `skt/closeout.py:550-557`:** "epic ticket" means "some `epic/*` ref exists".

## 2. Behaviour changes

- Every listed repository, and the target worktree, now carries git's view (`status`, a `git diff HEAD` hash) and every commit that exists only there (`only_here_count`, up to 100 `only_here` shas, `only_here_from`), counting all refs, stashes, reflogs, per-worktree refs and submodules.
- `result.store_states` lists a store's users. WTA-STORE-HAS-DEPENDENTS is retired (2 retired cases now).
- WTA-DIR-UNREADABLE also covers a failed `git status`, unreadable `.git` internals and a too-deep tree.
- Worktree verbs lock stores found inside the directory.
- Both clients alarm on any commit only here (the engine's count first, a client `rev-list` only for an older engine), name each store user that loses its store, and show the target worktree's own state. No "clean, nothing unpushed" line remains.
- `skt ticket closeout apply` refuses from inside the worktree it closes. An epic ticket's rehearsal prints no apply line. An ordinary ticket has a documented two-plan flow.
- skill-manager restores the symlinks Codex drops from its plugin copy, and re-adds a stale copy on every agent sync.

## 3. Independent review findings

Repros: `step-2i/repros/engine/` (`env.sh`, `runall.sh`, hook drivers) and `step-2i/repros/clients/` (`run-all.sh`, `lib/`). Each exits 1 while the bug is present, and `CONTROL=1` exits 0.

### Engine (wta at 6feb141e)

| id | breaks | severity | where | mechanism |
| --- | --- | --- | --- | --- |
| R2I-E5 | G1 (commits only here) | **major** | `plan.py:559-566`, `:927-950` | `wta remove` then `release --store/--home-id`: the release deletes no worktree, so no only-here set is computed; deleting the branch drops its reflog, and a commit only that reflog kept is lost, never named. |
| R2I-E9 | G1 at its state (store users) | **major** (narrow) | `plan.py:1226-1233`, `:1057-1064` | Removing a store deletes `.git/worktrees/<id>`, each user's index. `store_states` names the user without its state, so content staged in a user that differs from its files is lost, undescribed. Also under `close-out --home` for outside users of an inside store. |
| R2I-E10 | G1; "only refusal" | major by rubric (needs a permission error) | `plan.py:839-848`, `:957-964`, `:753` | git silently skips an unreadable reflog file (exit 0). `_readable` checks directories only, so a commit kept only by that reflog is deleted uncounted. |
| R2I-E7 | G5 | minor (stuck, no loss); **regression from MRC-58** | `plan.py:1048-1049`, `:1106-1114`, `:1569-1571` | A kill inside `_rmtree` leaves a half-deleted nested `.git` or a gitlink without its `modules/` dir; every re-run refuses DIR-UNREADABLE. Both variants finish on db312e60. |
| R2I-E1 | G1 at its state | minor | `plan.py:953-954`, `:1607-1618` | Only 100 shas are in the item and the digest; swapping a reflog-only commit beyond the 100th (same count, same tips) is not PLAN-CHANGED. |
| R2I-E4 | G1 at its state (target, act window) | minor | `plan.py:783-789`, `:1639` | The act's target check skips the index; an index-only version staged after the re-plan is deleted unseen. Inside repositories are compared in full and are fine. |
| R2I-E6 | "only refusal"; cannot finish | minor | `plan.py:1106-1114`, `:766` | A dangling `.git` file not pointing into `worktrees/<id>` (a copied submodule checkout) refuses forever. |
| R2I-E3 | misreported "commits only here" | minor/low; **rule question (§5 Q2)** | `plan.py:917` | Any `refs/remotes/*` tip counts as pushed, including a stale tracking ref (branch deleted on the server) or one with no configured remote. The commit is still named as a branch tip; only the alarm is missing. |
| R2I-E8 | G1 at its state | low | `plan.py:155` | The pathspec excluding `**/wta.lock` hides every user file of that name. |
| R2I-E2 | G1 | low (deprecated grafts) | `git.py:48-50`, `plan.py:877-892` | `GIT_NO_REPLACE_OBJECTS` does not disable `info/grafts`; a commit below a grafted parent is not counted. |

- **Performance (measured, load ~6):** a worktree holding 100 nested clones took 19 s to announce and 57 s to confirm. The act walks about three times, at about 8 git calls per repository. Usable; linear.
- **Looked sound:** replace refs; notes, tags, stash@{n}, `refs/worktree`, `refs/bisect`, per-worktree HEAD reflogs, nested submodule `modules/**`; unreadable loose objects and failed status refuse; G5 at all 24 step-boundary kill points across `close-out --home`, `release`, `close-out --worktree`; non-blocking locks (no deadlock); inside items compared in full; `store_states` users in other homes and missing ones.
- **Deferred:** DEF-MRC58-001 (label only) agreed; DEF-MRC58-002 agreed by the rule, but R2I-E4 is distinct (git does report the index); DEF-MRC58-003 confirmed, and the lock file holds the pid, which is why R2I-E8's exclusion exists.

### Clients and close-out (skill-manager 6feb141e, plugin 7aaeea31)

| id | class | severity | where | mechanism |
| --- | --- | --- | --- | --- |
| R2I-C4 | doc / role (DEF-MRC59-002) | **med** | plugin `closeout.py:550-557`; `git-issue-workflow/SKILL.md` | Any `epic/*` ref makes an ordinary ticket "epic": the plan says only the epic agent applies, SKILL.md says the ticket applies. Both real repos keep 5 `epic/*` branches on origin, so the ordinary path is never reached there. |
| R2I-C5 | Codex copy stays dirty, re-added every sync | **med** | `CodexPluginCopy.java:47` | The newest version directory is picked by string order (0.9.0 > 0.10.0). Precondition: Codex keeps old version directories (not measured). |
| R2I-C1 | misreported work | low | plugin `wta.py:1085-1091` | skt prints "its branch is on its upstream" for a branch with no upstream, above a correct "!! 1 commit(s) exist only here". Java does not; the clients disagree. |
| R2I-C2 | strict-reader disagreement | low | `WtaAnnouncement.java:470` | Java truncates an `only_here_count` of 2^32 to 0 (no alarm); skt alarms. Synthetic document. |
| R2I-C3 | misreported work | low | plugin `wta.py:837-845`; `WtaAnnouncement.java:68` | Over 100 commits only here, the text says "+N more (--json)", but `--json` carries 100. |
| R2I-C6 | writes outside the copy | low (conditional) | `CodexPluginCopy.java:85-90` | Symlink repair guards only the last path component; through a symlinked directory it writes outside the copy. Precondition not measured. |
| R2I-C7 | Codex copy stale, undetected | low (conditional) | `CodexPluginCopy.java:102` | A plugin source that is a linked worktree: the copy reads the source's HEAD through the shared admin dir, so staleness by HEAD never fires. |
| R2I-C8 | wording | low | plugin `wta.py:1197-1209`; `WtaCaseRendering.java:162` | The target's information block prints "(clean)" and "(none)" under a row alarmed with commits only here; `skt status` qualifies it, the close-out plan and the Java receipt do not. |

- **Looked sound:** no runnable `--yes` outside apply; PLAN-CHANGED stops apply with nothing run; `store_states` renders identically in skt, `skt status` and Java; both strict readers agree on 22 other mutations; the engine count takes precedence over the client fallback in both clients; no "clean, nothing unpushed" left in code, references or eval briefs.
- **DEF-MRC59-002:** no loss either way, but not merely conservative: in both real repos the ordinary path is never reached. Reviewer recommends deciding epic-ness from the assignment block.

## 4. Five named blocks

- **Model divergence:** none in kind. The model's "work = branch tip, deleted only when announced" covers every finding; each is a place where the code's refinement (MRC-58's git view) is not applied to a step that deletes git data. The property harness, not TLC, carries this.
- **Deferred findings carried:** DEF-MRC58-001, 002, 003; DEF-MRC59-002 (decided by §5 Q3 if answered); the epic list in `deferred/`.
- **Goal movement:** GOAL-no-silent-loss: majors in this boundary 2 (+1 by rubric), down from 3 at step 2h; both are narrower (a branch deleted on its own; staged-only content in another worktree).
- **Step-size verdict:** hold at two tickets.
- **Convergence:** engine findings per review 7 → 7 → 8 → 6 → 5 → 8 → 11 → 10. The count is not falling, but the class is: step 2f/2g findings were ownership judgement, step 2h was listing completeness, step 2i is "a deletion step that does not compute the state a worktree deletion computes". The recommendation below closes that class by rule rather than by place.

## 5. Questions for the owner

1. **One rule for every deletion step.** Should every step that deletes git data describe it exactly the way a worktree deletion does: commits only here (including the reflog of a deleted branch), git's view (index included), readability of files as well as directories, and the full only-here set in the digest? This closes R2I-E5, E9, E10, E1, E4, plus the small E2, E6, E8 and the E7 regression. (Recommended.) Alternative: patch the two majors and the regression only, defer the rest.
2. **What counts as "pushed"?** Today any remote-tracking ref counts, even one for a branch deleted on the server or for a remote no longer configured (R2I-E3). (a, recommended) count only tracking refs of a configured remote, with no network call; a branch deleted on the server is still missed, and the warning text says the check is local. (b) ask each remote (`git ls-remote`): exact, but needs the network and can hang or prompt. (c) keep as is.
3. **Step 2j:** MRC-60 (engine: Q1 and Q2) alongside MRC-61 (clients: R2I-C1..C8; epic-ness from the ticket's assignment block, not from refs; Codex copy version order, symlink containment and staleness by content). Then a full review, then MRC-34.
