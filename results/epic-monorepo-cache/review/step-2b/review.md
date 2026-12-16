# Step-2b review: the engine fixes, client faithfulness and the release (wave 18, revision 10)

- **Range:** `base=80c6270e` (the step-2 review) to `tip=5066c2e0`. Plugin range: `4c4fe16d..e574b17a`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-42 | #545 | 00714eac |
  | MRC-43 | plugin #322, then #544 | plugin e574b17a, then 0ef22038 |
  | MRC-44 | #543 | 975e6663 |

- **Epic-agent commits on the epic branch in this range:** 07086a17, 46ff0cd1 and 5066c2e0 record each merge in the plan.
- **Worktrees:** the owner asked for finished worktrees to be cleaned up. All 37 finished ones, and then MRC-42/43/44 after their merges, were closed through `skt ticket close`.
  - Each was checked first: branch merged into the epic and on the remote, tree clean, plugin HEAD on its remote.
  - 12 commits held only by a worktree's HEAD reflog are pinned under `refs/archive/monorepo-cache/`.
  - `--force` was used only over the known `would-update plugin:tla-spec-dev` custody skew, plus one clean `tracking-observability` checkout already on its `main`.
  - Free space went from 79.5 GB to 100.3 GB. `skt ticket sweep --epic` matched no worktree to a plan ticket; that is a plugin bug, DEF-EPIC-2B-001 below.
- **Gate:** `review_policy` milestone, gate true. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 5066c2e0)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 122 passed, 15 skipped; 55 cases current | `step-2b/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED | `step-2b/runtests.txt` |
| skt suite, plugin e574b17a, `SKT_WTA`=epic wta | 747 passed, 7 skipped | `step-2b/skt-tests.txt` |
| `doc-smoke` graph (the only graph the step touched) | PASSED, 153 s, sweep selected=executed=passed=1 | `step-2b/doc-smoke.txt` |
| `run_tlc.sh WorktreeEngine` on the tip | 16/16 as declared (engine 1,667,262 states, 431 s); budget-4 skipped (slow) | `step-2b/tlc.txt` |
| Per-PR CI | All green except the release-signal lint, which fails on every ticket PR because subjects start `MRC-n:`. Plugin DCO fails on every plugin PR (no sign-off lines; we do not invent emails). Each later ticket merged the earlier ones' tip and re-ran before merging. | PR checks |
| MRC-42's property run | 20 seeds × 40: 836 examples, 3,708 operations, 0 violations. The same rules on 7bc786fe found 5 (all E4). | `tickets/MRC-42/` |
| Independent review | 2 read-only reviewers. **Engine: 5 more confirmed silent-loss paths, plus 1 pre-existing. Clients: status still reports "none at risk" over real risk.** All of the above passed. | §3 |

## 1. Hot spots

- **`wta/src/wta/custody.py` `confirmed_published`.** It trusts any remote's answer, including a remote that is the store itself.
- **`wta/src/wta/ops.py`, the judge-then-act gap in close-out and release.** The lock excludes other wta runs but not git or an editor. The act does not judge again after the network round-trip.
- **The close-out walk.** Gitlink paths, meaning nested repos without an initialised submodule, are not judged.
- **Store creation and adopt's `_resume_swap`.** Both act before taking the lock.
- **Plugin `skills/skt/src/skt/wta.py` `RISKY_CASES` and `classify`.** An allow-list of risky ids: anything not on it is dropped.

## 2. Decisions made implicitly, and guardrails overridden

- **"0 violations at 20 × 40" again did not mean safe.** The harness gained the six worlds the step-2 review named, and every repro this time is outside them:
  - a non-wta writer between judge and act;
  - a remote at a local path;
  - a gitlink;
  - a concurrent store creation;
  - a stray adopt swap directory;
  - a relative path replayed from a journal.

  The pattern of two reviews is that each finds a new class the generator lacks. More seeds would not have found any of these.
- **The model claims a property the code lacks.** Under `LockScope = "READ_AND_ACT"`, `ActPlan` says the act "judges again under the lock, because a user's git does not take wta's lock". The merged engine holds the lock across both but does not judge again (R2B-E2). The engine config passes because the model's act re-judges.
- **"Published" now means a network call.** MRC-42 decides publication with `git ls-remote` and fetches advertised tips the store lacks, as objects only. Two consequences nobody chose explicitly:
  - `skt status` → `close-out --check` now does network I/O and writes objects into the store, without a lock and inside an 8 s budget against a 30 s or 120 s timeout (R2B-C3);
  - the reach of a "remote" now decides safety (R2B-E1).
- **MRC-43 changed plugin #322 after review**, adding the WT-UNACCOUNTED status fix (edb5ad4e). It was in scope and tested, and noted here because it landed after my re-check request rather than in the first PR.
- **`--force` on ticket closes:** see the header. Each verdict line is in `scratchpad/close-finished/*.dry` for this session; the custody reason is recorded here.
- **No goal target was edited, and no evals were run.**

## 3. Where the bugs probably are

Repro scripts are copied under `step-2b/repros/`. They run only in scratch, with HOME redirected.

### Engine (reviewer E, `80c6270e..5066c2e0 -- wta/`)

| id | Severity | State | Where | What |
| --- | --- | --- | --- | --- |
| R2B-E1 | silent-loss | **CONFIRMED, re-run by the epic agent** | `custody.py:146-170` | A remote whose URL is the store, or anything inside what is being deleted, "confirms" every commit. `release` removes the store with an unpushed commit: ok, exit 0, no cases. Control without that remote: refused `WORK-UNPUSHED-BRANCH`. `r1-selfremote.sh` |
| R2B-E2 | silent-loss | CONFIRMED | `ops.py:829-871`, `ops.py:497-504` | Judge-then-act gap. With a 5 s remote, a file and a commit made in the worktree after custody was read are deleted by close-out, reported ok. Release deletes a namespace ref holding a new commit; `update-ref -d` runs without the judged old value. `r2-…`, `r3-…` |
| R2B-E3 | silent-loss | **CONFIRMED, re-run by the epic agent** | `custody.py:278-283`, `ops.py:722-726` | A nested repo at a gitlink path, with no `.gitmodules` or with an uninitialised submodule, is never judged. Status is clean. close-out returns ok and deletes the home, including the nested repo's private branch. `r4-…`, `r4b-…` |
| R2B-E4 | silent-loss | CONFIRMED | `ops.py:274-321`, `adopt.py:121-132, 868-870` | A store is created and fetched before its lock. A failed slow fetch rmtrees the store after a concurrent adopt put the only copy of a clone's commit into it. `r5-create-race.sh` |
| R2B-E5 | silent-loss | CONFIRMED | `adopt.py:756-761` `_resume_swap` | Faced with a stray `.wta-adopting.git` and an unreadable admin HEAD, adopt rmtrees the admin directory with no lock and no custody check, then reports refused. A reflog-only detached commit is lost. `r6-resume-swap.sh` |
| R2B-E6 | loses a clean checkout | CONFIRMED, pre-existing | `ops.py:85, 111-115` | The journal stores raw argv. Replay resolves relative paths against the new cwd, so it released another home's checkout. Custody held, so no commits were lost. `r7-journal-relative.sh` |
| R2B-E7 | missing refusal | CONFIRMED | `ops.py:651-675` | `move-detect --repair` re-links a *locked* registration. The catalog says WT-LOCKED refuses move. |
| R2B-E8 | nit | PLAUSIBLE | `ops.py:568-588` `relink` | The post-check is circular: it never checks `admin/gitdir` → `new/.git`. |
| R2B-E9 | nit | PLAUSIBLE | `custody.py:149` and others | `ls-remote` without `--`. pushurl is ignored, which errs toward refusal. A killed close-out wedges the store behind OP-INTERRUPTED. |

Sound, per the reviewer:
- E1 for separate-git-dir clones, symlinked `.git`, copies, bare repos, `core.worktree` and ignored nested repos;
- E2 lock-first in every verb except the creation and resume paths above;
- E3 for clone and copied-unit adopt;
- E4 for local tracking refs, timeouts, unfetchable tips and peeled tags;
- the env allowlist;
- the JSON contract.

### Clients and release (reviewer C, MRC-43 and MRC-44)

| id | Severity | State | Where | What |
| --- | --- | --- | --- | --- |
| R2B-C1 | misreport (advisory) | **CONFIRMED; the epic agent read the code** | plugin `wta.py:425-440` | `classify(tolerate_refusals=True)` drops every catalog refusal that is not in `RISKY_CASES`, including USAGE-INVALID, NOT-INSTALLED and NAME-AMBIGUOUS, which mean the check never ran. Status prints "none at risk". |
| R2B-C2 | misreport (advisory) | **CONFIRMED; the epic agent read the code** | plugin `wta.py:59-72` | `RISKY_CASES` omits UNPUSHED-BRANCH, REFLOG-ONLY, STASH, NESTED-REPO, WT-SUBMODULE, HIDDEN-BY-INDEX-FLAG and PATH-ESCAPES-CHECKOUT. A home with an unpushed clone shows "none at risk". |
| R2B-C3 | contract | CONFIRMED | engine `custody.py:164-177` via status | Status is not read-only: `close-out --check` runs ls-remote and fetches objects into the store with no lock. Its timeouts exceed status's 8 s budget, so a kill can leave temporary packs. |
| R2B-C4 | misreport | CONFIRMED | plugin `wta.py:70`, engine `ops.py:100` | OP-INTERRUPTED is "risky", but neither verb status runs reads the journal, so status cannot report it. |
| R2B-C5 | misreport | PLAUSIBLE | plugin `wta.py:603` | For detached project worktrees status keeps only DETACHED-COMMITS. Dedup merges empty-subject entries. |
| R2B-C6 | stale-engine | CONFIRMED | `WtaClient.java:126-133` | `bundled()` keeps PYTHONPATH, which beats the editable `.pth`. Another `wta` package runs, exit 0. |
| R2B-C7 | stale-engine | CONFIRMED | `WtaClient.java:90-97` | A release honours an inherited `SKILL_MANAGER_WTA` with no version or catalog check. The smoke runs under `env -i`, so it cannot see C6 or C7. skt's `SKT_WTA` and Java's variable are independent. |
| R2B-C8 | contract | CONFIRMED | `WtaClient.java:170` | The child's cwd is the home, so `skill-manager wta … --store ./x` resolves against the home. The hidden command scaffolds `~/.skill-manager` if unset. |
| R2B-C9 | misreport | CONFIRMED | `WtaResult.java:152` | Trailing junk after the JSON document is accepted as ok. |
| R2B-C10 | nit | PLAUSIBLE | `SkillManagerCli.java:440`, `WtaCommand.java` | Rendering paths reachable only in tests. `--json` loses the SKM-WTA id. The uv-missing remedy is wrong. |
| R2B-C11 | contract | PLAUSIBLE | both | The two clients name the same failures differently: Java SKM-WTA-* exit 21; skt exit 22 or an untyped string. This is DEF-MRC43-002: put the client cases in a shared section of `cases.yaml`. |

**On the severity of C1/C2.** Status is advisory. The gate that deletes, `close-out` without `--check`, still refuses these states. The failure is that a session or agent told "none at risk" stops looking. It is not a loss by itself.

Sound, per the reviewer:
- Java decode: a refusal is never shown as ok, unknown cases are kept, timeouts kill the process tree;
- `WtaCase.java` is current;
- every id in `RISKY_CASES` exists;
- neither client locks or acts;
- the tarball ships `share/wta` and the smoke diffs it against the checkout;
- no uv gives a clean exit 21.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

Branch `model/step-2b-debt` (DEF-MRC42-002), on the epic tip:
- `CatalogCases` gains `WTA-WT-UNACCOUNTED`. The alien checkout now names it.
- `WTA-WORK-NESTED-REPO` stays, for a repo nested inside a checkout, which is not modelled.
- `ProbeNeverRefusesUnaccounted` replaces the NESTED-REPO probe in `_probe_debt`.
- The header and README say that since MRC-42 the merged engine takes the engine value of all eleven switches. The step-2 catalog note is closed.

TLC result: 16/16 configs as declared; engine 1,667,262 states, 430 s; `_probe_debt` reaches `ProbeNeverRefusesUnaccounted` (`step-2b/model-debt/tlc.txt`). Merged as 1dfc40ab.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| step-2 E1-E4 | `CloseOutJudges`, `LockScope`, `PublishedBy`, `AdoptReplaces` + one `_regression_*` each | **placed** (80c6270e); the code now matches the engine value |
| R2B-E2 | `WorktreeEngine.ActPlan` ("judges again under the lock"): the model holds a property the code lacks | owed: a switch `ActRejudges` = `YES` (model) or `NO` (shipped), and a regression |
| R2B-E1 | `WorktreeEngine.Published` (the remote is abstract, so it cannot be the store) | owed: a remote that resolves into the deleted set |
| R2B-E3 | `alien` (unregistered checkout) | owed: a gitlink-nested repo inside a registered checkout |
| R2B-E4, E5 | `Spec`: store creation and the adopt swap are not modelled steps | owed |
| R2B-E6..E9, C1-C11 | their code | not model-level |

Moved: 4 step-2 anchors placed and satisfied; 4 new anchors owed.

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2b | 3 (MRC-42, 43, 44) | 3. Two merge-and-retest cycles (42→43, 43→44). No CI reruns. | 5 engine silent-loss + 1 pre-existing (confirmed; 2 re-run by me); 4 client misreports, 2 stale-engine paths, 3 contract | 1 (DEF-MRC42-002) | 4 model anchors + the tickets in §5 | 0 |

### Skill changes applied or declined

- **Plugin #322:** `references/worktree-engine.md` lists WT-UNACCOUNTED. Applied, in the ticket.
- **DEF-EPIC-2B-001, new:** `skt ticket sweep --epic <slug>` excluded all 43 worktrees as "not declared in ticket_plan.yaml by spec id or github_issue". It does not map a `mrc-N-slug` branch to plan id `MRC-N`. Proposed for the plugin as a fix to skt's sweep matcher. I closed worktrees one at a time instead.
- **Owner preference recorded:** retire each worktree right after its merge, not in one sweep at epic end. This differs from the skill's rule 14, so the skill should say the owner can choose.

### Model corrections owed by merged tickets

- **From tickets:** none. No ticket edited `specs/`.
- **Owed by the epic agent:** the four anchors above. **Proposed timing:** before the engine-fix ticket below promotes. That is the same order as step 2, which worked: each step-2 finding became expressible with a failing regression before MRC-42 fixed it.

## 5. Suggested next steps: the owner's decisions

**Q1. The engine still loses work. How should it be fixed?** Two reviews running, the fixes closed what was reported and the next review found a new class. That is the non-convergence trigger in rule 15, so the options are not only "patch the repros".

- **(a) Recommended: a structural engine ticket, MRC-45, before MRC-34.** Fix classes, not repros:
  1. **Every destructive act is compare-and-swap.** The act re-judges under the lock and compares a fingerprint of HEAD, refs, index/status and a tree hash with what was judged. On a mismatch it refuses with a new case, e.g. WTA-CHANGED-DURING-OP. `update-ref -d` passes the judged old value. This closes R2B-E2 and the whole class of non-wta writers.
  2. **Publication is never proven by a remote inside what is being deleted.** Any remote URL that resolves to a local path inside the store, a home or a checkout being removed confirms nothing. (R2B-E1)
  3. **The walk judges every gitlink** (index mode 160000) and every directory holding `.git`. (R2B-E3)
  4. **Nothing acts before the lock**, including store creation, fetch rollback and `_resume_swap`. (R2B-E4, E5)
  5. **Small items:**
     - journal stores absolute paths (R2B-E6);
     - locked registrations refuse move (R2B-E7);
     - real relink verification (R2B-E8);
     - `--` and an un-wedge path (R2B-E9).
  6. **The harness gains a generator for each of these classes**, not seeds.
- **(b) Add a safety net on top of (a): never `rmtree`; move to a trash directory instead.** close-out and release would move what they delete into `<store-root>/trash/<op-id>/` with a manifest. A separate `wta prune --trash --older-than` would empty it. Every remaining silent loss becomes recoverable for a while, at the cost of disk until the trash is emptied, and the moon goal measures disk. **This is a product decision, so it is yours.** I would take it. Two reviews in a row have found a new class, and I can't promise the next won't.
- **(c) Not recommended: proceed to MRC-34 and file these as deferred.** R2B-E2 is not exotic. An agent editing a worktree during a close-out that is waiting on a remote is the normal multi-agent case.

**Q2. Clients: one ticket, MRC-46, in parallel with MRC-45?** Recommended, because the conflict keys are disjoint: plugin skt plus Java `wta/` client, not `wta/src`.
- `skt status` inverts its filter: anything that is not ok, and every work-loss case, is shown. (C1, C2, C5)
- status uses an offline check: a new engine flag under which an unconfirmed commit counts as at risk, with no ls-remote and no fetch. (C3) MRC-45 owns that engine flag.
- `list` reports a pending journal. (C4)
- Java scrubs `PYTHON*` and `UV_*` (C6). A release ignores `SKILL_MANAGER_WTA` unless its catalog version matches (C7). The child runs in the caller's cwd (C8). Trailing data is rejected (C9).
- The six SKM-WTA cases move into a client section of `cases.yaml`, so both clients use the same ids and exit codes. (C11, DEF-MRC43-002)
- Also carried:
  - DEF-MRC43-001: close-out `--check` takes 23-30 s on a real home;
  - DEF-MRC44-001 and 002: docs;
  - the hidden `skill-manager wta` command, which should stay hidden until C8 is fixed.

**Q3. Step size.** Recommended: **hold at decreased.** Step 2c is MRC-45 and MRC-46 with a review after it, then MRC-34 alone. Review capacity is still what finds these. Each review so far has paid for itself.

**Deferred findings carried:**
- DEF-MRC30-001 and 002;
- DEF-MRC31-001 and 002;
- DEF-MRC29-001;
- DEF-MRC42-001 (fixed) and 002 (fixed here);
- DEF-MRC43-001 and 002;
- DEF-MRC44-001 and 002;
- DEF-EPIC-2B-001 (new).

## Owner's answers (2026-12-13)

- **Q1:** MRC-45 **plus the trash net**.
- **Q2:** MRC-46 alongside MRC-45.
- **Q3:** hold at decreased: step 2c (MRC-45, MRC-46), review, then MRC-34 alone.

Recorded as plan revision 11.
