# Step-2 review: build the engine and wire it in (waves 16-17, revision 9)

- **Range:** `base=60f483bb` (plan at revision 9) to `tip=9db5bbe4`. Plugin range: `9d523995..4c4fe16d`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-41 | #536 | 358f3108 |
  | MRC-30 | #535 | 753c1088 |
  | MRC-31 | #539 | af2a0d13 |
  | MRC-32 | #538 | b1bbae45 |
  | MRC-33 | plugin #321, then #537 | plugin 4c4fe16d, then 9db5bbe4 |

- **Epic-agent commits on the epic branch in this range:**
  - 1b7a22dc: step-1 model debt.
  - c8802ff7: NOT-INSTALLED catalogued; plan statuses.
- **Gate:** `review_policy` milestone, gate true. **Step 3 (MRC-34..37) is not dispatched until the owner answers §5.**

## Validation at the boundary (on 9db5bbe4)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 103 passed, 14 skipped; 54 cases current | `step-2/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED | `step-2/runtests.txt` |
| skt suite, plugin 4c4fe16d, `SKT_WTA`=epic wta | 725 passed, 6 skipped | `step-2/skt-tests.txt` |
| `doc-smoke` graph (the only graph step 2 touched) | PASSED, 157 s, sweep selected=executed=passed=1 | `step-2/doc-smoke.txt` |
| `run_tlc.sh WorktreeEngine` | 11/11 as declared; budget-4 skipped (slow) | `step-2/tlc.txt` |
| Per-PR CI | All green. #539 was first red on invalid YAML in its deferred ledger, fixed by 9d4678b9. Plugin DCO fails on every plugin PR in this epic (no sign-off lines; we do not invent emails). | PR checks |
| Independent review | 2 read-only reviewers with distinct focus. **Found 4 silent-loss engine defects that every check above passed.** | §3 |

## 1. Hot spots

**`wta/src/wta/ops.py`.** Load-then-lock in every mutating verb, and the `close-out` walk.

**`wta/src/wta/adopt.py`.**
- `_make_admin` removes any existing admin directory for the same path.
- A query failure skips the rollback.

**`wta/src/wta/custody.py`.** Treats `refs/remotes/*` as published.

**Plugin `skills/skt/src/skt/wta.py`.**
- Unguarded document access.
- Risky-case filtering hides errors.
- Discovery does not match the release layout.

**The release workflow.** `wta/` is not shipped. Deferred as DEF-MRC32-001 and confirmed by reviewer C.

## 2. Decisions made implicitly, and guardrails overridden

- **The property harness found 0 violations on the engine, at 5 seeds × 40 per ticket.** That is a small budget, and the world it generates has blind spots:
  - no checkout moved *into* a home;
  - no `--separate-git-dir` clone;
  - no second process during a verb;
  - no re-clone at a registered path;
  - no locally written `refs/remotes`;
  - no copied units (DEF-MRC31-002).

  So "0 violations" did not mean safe.
- **The model abstracts the same things.**
  - Every action is atomic, so it has no other process between read and lock.
  - `remote` is a set of published commits, so a locally written tracking ref cannot be expressed.
  - `close-out` judges registered checkouts only.

  Reviewer E's #4 matches the model as written.
- **`skt status` now starts wta processes.** Before this it was read-only.
  - MRC-33 declared this and added a 15 s per-call limit and `SKT_STATUS_WTA=off`.
  - Measured on the operator's root home, `close-out --check` takes 14-16 s.
- **Ticket agents shared one scratch folder.** MRC-31's agent overwrote MRC-32's `pr.md`, and #538 briefly carried #539's body. MRC-32's agent restored it, and I verified both bodies. From now on, each brief names a per-agent scratch subfolder.
- **Real-home access.** Reviewer C timed `wta close-out --check` and `skt.wta.risky_worktrees` against `~/.skill-manager` and the project home.
  - Afterwards there was no `wta.lock`, no `wta*` file in the project `.git`, and no wta cache under either home.
  - From now on, review briefs forbid running against real homes.
- **Home close-out** refused on every ticket with `would-update plugin:tla-spec-dev`. This is the known skew, and no `--force` was used.
- **No goal target was edited, and no evals were run.**

## 3. Where the bugs probably are

### Engine (reviewer E, `60f483bb..9db5bbe4 -- wta/`)

**E1. `close-out` deletes checkouts it never judged.** Confirmed by running, and **re-run by the epic agent**.
- Location: `ops.py:653-655,723`.
- When `registration_at` returns None, the checkout is skipped, then `rmtree(home)`.
- Repro: `wta add --path outside/wt`, add an untracked file, `mv outside/wt home/wt`, then `wta close-out --home home`. The result is `verdict: safe, removed: true` and the file is gone.
- The same happens for a `--separate-git-dir` clone.

**E2. Verbs read the store before taking the lock.** Confirmed by running, with the timing forced.
- Locations: `ops.py:431→434, 496→497, 304→306`; `adopt.py:420→422`.
- `close-out` takes no lock while it judges.
- Repro: a second process does `wta add` and commits in the gap. `release` still removes the store, and h2's commit is lost.

**E3. `adopt` deletes an existing registration for the same path with no custody check.** Confirmed by running.
- Location: `adopt.py:668-670,838-840`.
- Repro: commit on a detached HEAD in a worktree, delete the directory, re-clone it there, then `wta adopt`. The commit is unreachable.

**E4. Every `refs/remotes/*` counts as published.** Confirmed by running.
- Location: `custody.py:132,141-143`.
- Repro: `git update-ref refs/remotes/origin/wip HEAD` on an unpushed commit, then `wta release`. The store is removed and the commit exists nowhere.

**E5. `rev-list` runs without `GIT_NO_REPLACE_OBJECTS`.** Read only. A replace ref can hide a loss.

**E6. Smaller defects.** Read only.
- `move-detect --repair` mutates with no journal, busy check or custody check, and the first of two copies wins.
- The environment scrub misses `GIT_OBJECT_DIRECTORY`, `GIT_ALTERNATE_OBJECT_DIRECTORIES` and `GIT_NAMESPACE`.
- A query failure in adopt skips `undo.run()`.

### Clients (reviewer C, MRC-32 and MRC-33)

**C1. `skt status` crashes** with `KeyError` on a partial wta document. Confirmed by running.
- Location: `wta.py:389,339,413,429`; `status.py:521` has no guard.

**C2. A wta internal error shows as "none at risk".** Confirmed by running.
- Location: `wta.py:337-343` drops non-risky case ids.
- Affected cases: OP-STEP-FAILED, GIT-TOO-OLD, and any case from a newer wta.

**C3. `skt status` is slow at session start.**
- About 15 s on this machine, against a 15 s limit per call.
- There is no total budget across calls.

**C4. `skt status` is not read-only.** Read only.
- move-detect takes the store lock non-blocking and writes `wta.lock`.
- A concurrent `wta remove` in another session then gets STORE-BUSY.

**C5. skt can never find a released wta.** Read only.
- It probes `<pinned cli>/../wta`, but the tarball layout is `<stage>/share/wta`.

**C6. The Java client loses exit codes and case details.** Read only, latent: no command uses RunWta yet.
- `WtaEffects.exitCode` returns 0 on timeout, crash or non-JSON output.
- A protocol failure has no HaltWithExitCode.
- An unknown case id drops the whole document, including other cases' remedies.

**C7. The Java client can run the wrong wta.** Read only.
- `WtaClient.locate` falls back to the `user.dir` checkout, which could be another version.
- On timeout it kills `uv` but likely orphans wta, which may still hold the lock.

**C8. `WtaRefusalLint` gaps.**
- It misses messages built in variables, text blocks, factories, `System.err`, and picocli `ParameterException`.
- Any `WtaCase.X` in a statement exempts every literal in it.

**C9. Release packaging** (DEF-MRC32-001, **confirmed**).
- `release.yml:150-151` ships only `virtual-mcp-gateway`.
- The `cli_changed` filter (l.86) omits `wta/`.
- release-please does not bump `wta/pyproject.toml` (DEF-MRC32-002).

## 4. What the epic agent applied, and what it still owes

### Model delta applied

1b7a22dc, the step-1 debt:
- A2: own branches outside the namespace, plus the `_regression_ownbranch` config.
- A4: moved and gone are now indistinguishable to the engine.
- A3: interrupted release with resume, and uncommitted work.
- A7: the stash is store-wide.
- A6: a two-home probe and a slow budget-4 config.

c8802ff7: `UncatalogedCases` emptied.

TLC result: 11/11 configs as declared; the budget-4 config passed in the debt run, in 93 min.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| E2 | `WorktreeEngine.Spec` (atomic steps; no concurrent writer between read and act) | owed |
| E4 | `WorktreeEngine.remote` (published = the remote's answer, not a local ref) | owed |
| E1 | `WorktreeEngine.WtaCloseOut` (judges registered checkouts only) | owed |
| E3 | `WorktreeEngine.WtaAdopt` (re-register only); DEF-MRC31-003 | owed |
| E5, E6, C1-C9 | their tickets' code | not model-level |

Moved: 4 anchors owed.

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2 | 5 (MRC-41, 30, 31, 32, 33) | 5. One CI rerun (YAML); 2 merge-and-retest cycles (41→30, 31→32) | 4 engine silent-loss (confirmed), 9 client/release | 0 this step (step-1 debt paid: 5 items) | 4 model anchors + 3 proposed tickets | 0 |

### Skill changes applied or declined

- **#530's proposal** (point the skt and mono-repo references at `docs/wta-cases.md` once `skt wta explain` exists): **applied by MRC-33**, plugin 4c4fe16d, `skills/skt/references/worktree-engine.md`.
- **Plugin #321:** one `SKILL.md` row naming `skt wta`. Applied, in the ticket.
- **#535, #536, #538, #539:** none.

### Model corrections owed by merged tickets

- **From tickets:** none. No ticket edited `specs/tickets/<id>/desired`.
- **Owed by the epic agent:**
  - concurrency between read and act (E2);
  - local versus remote-confirmed tracking refs (E4);
  - close-out over unregistered git dirs found in the home (E1);
  - adopt of a full clone, with a registration already at its path, interrupted (E3, DEF-MRC31-003).
- **Proposed timing:** before the engine-fix ticket promotes.

## 5. Suggested next steps: the owner's decisions

**Q1. Fix the engine before any caller migrates.** Recommended: three new tickets in a new **step 2b**, all promoting before MRC-34, each with disjoint conflict keys.

- **MRC-42, engine correctness** (wta/src). Fixes E1-E6:
  - lock before read in every verb, including close-out;
  - close-out judges every git dir it finds and refuses on an unregistered one;
  - adopt never removes a registration without custody;
  - tracking refs are only "published" when the remote confirms them, otherwise they are held;
  - `GIT_NO_REPLACE_OBJECTS`;
  - full environment scrub;
  - repair under journal and lock;
  - adopt rollback on query failure.

  Each reviewer repro becomes a regression test. The harness gains rules for:
  - a checkout moved into a home;
  - a separate-git-dir clone;
  - a concurrent writer;
  - a re-clone at a registered path;
  - a locally written tracking ref;
  - copied units.

  Engine property budget: 20 seeds × 40.
- **MRC-43, client faithfulness** (Java `src/main/java/dev/skillmanager/wta` + plugin skt). Fixes C1-C8:
  - `skt status` becomes read-only (no move-detect, no lock), crash-proof, and given a total time budget;
  - any non-ok outcome is surfaced;
  - discovery covers the release layout;
  - Java gives protocol failures exit 21, keeps the known cases from a document with unknown ids, has no `user.dir` fallback, and kills the process tree;
  - lint gaps are closed.
- **MRC-44, release packaging** (`.github/workflows/release.yml`, release-please config, `wta/pyproject.toml`). Fixes C9 and DEF-MRC32-002:
  - ship `wta/` to `share/wta`;
  - add `wta/` to `cli_changed`;
  - bump wta's version with skill-manager's;
  - add a smoke test that unpacks the tarball and runs `wta list`.

Alternative: fold all of this into MRC-34. I do not recommend it: MRC-34 would then migrate real units onto an engine it is fixing at the same time.

**Q2. Step size.** Recommended: **decrease.**
- Step 2b is three tickets with a review after it.
- Step 3 then runs MRC-34 alone first, then MRC-35/36/37.

The reason: four confirmed silent-loss defects passed every automated check. Review capacity is the bottleneck, not ticket throughput.

**Deferred findings carried:** DEF-MRC30-001 and 002, DEF-MRC31-001 and 002, DEF-MRC32-002 (folded into MRC-44), DEF-MRC29-001.
