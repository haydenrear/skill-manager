# Step-2f review: identity, strict clients (wave 22, revision 14)

- **Range:** `base=e2f6f2b0` (the step-2e review) to `tip=0132354d`. Plugin range: `3a7ba110..ece7d54d`.
- **Merged in promotion order:**

  | Ticket | PR | Merge commit |
  | --- | --- | --- |
  | MRC-51 | #561 | b1aea2d0 |
  | MRC-52 | plugin #326, then #560 | plugin ece7d54d, then a9d01f82 |

  MRC-52 was sent back to its agent to reconcile with MRC-51. I did not merge it by hand.
- **Epic-agent commits in this range:**
  - the identity model anchor and plan revision 14: 32c11d4a;
  - plan records: 481369ea, 0132354d.
- **Worktrees:** mrc-51 and mrc-52 were retired right after their merges, audited first. Nothing was held only by a reflog. `--force` was used only over the `plugin:tla-spec-dev` custody skew.
- **One step not run:** both ticket agents were denied `skill-manager home close-out --home <wt>/.skill-manager --into <project home>`. Neither retried, and I did not run it for them (Q6).
- **CI:** both PR titles were missing a conventional prefix, so I retitled them. Every merge was green, apart from the release-signal lint and plugin DCO, which are expected to fail.
- **Gate:** owner Q4 at step 2e asked for a full review. **MRC-34 is not dispatched until the owner answers §5.**

## Validation at the boundary (on 0132354d)

| Check | Result | Evidence |
| --- | --- | --- |
| `uv run pytest wta/tests` + `gen_catalog --check` | 132 passed, 8 skipped; 37 cases | `step-2f/wta-tests.txt` |
| `jbang RunTests.java` | ALL PASSED | `step-2f/runtests.txt` |
| skt suite, plugin ece7d54d, `SKT_WTA`=epic wta | 922 passed, 3 skipped | `step-2f/skt-tests.txt` |
| `doc-smoke` graph | PASSED, 167 s | `step-2f/doc-smoke.txt` |
| `run_tlc.sh AnnounceThenDelete` | 11/11 as declared; the main config passes at 9,572,420 states. The two-store config is skipped as slow and has never completed. | `step-2f/model/tlc.txt` |
| MRC-51 property run | 20 × 40 = 800 examples, 0 violations. 108 kills, 42 of them after a rename. | `tickets/MRC-51/property-run/` |
| Step-2e repros | **Engine R2E-E1..E6: all closed.** The reviewer also swept kills at every release step through both re-run entries, and every run converged. **Clients R2E-C1..C8: all closed.** | §3 |
| Independent review | 2 read-only reviewers. **Engine: 5 confirmed, 3 of them major. Clients: 5 confirmed.** I re-ran R2F-E1, R2F-E5 (each with its control) and R2F-C1, and saw each bug. | §3 |

## 1. Hot spots

- **`wta/src/wta/plan.py`, the nested-home walk:**
  - `_walk_home` (`:535-540`);
  - the `nested` computation (`:598-613`);
  - worktree steps added before the "kept" return (`:666-677`);
  - `_rmtree`'s onerror (`:756-766`);
  - `_leftover` (`:859-868`).
- **`wta/src/wta/store.py:303`:** `_held` uses `lexists`.
- **Plugin `skt/wta.py`:**
  - status's `_information_block` (`:1606`);
  - `_confirms` (`:473`);
  - `_items_of` (`:1264`).
- **Java:** the `WtaEffects` / `RunWta` path, which has no older-engine guard.

## 2. Decisions made implicitly, and guardrails overridden

- **The nested-home rule:**
  - **Behaviour:** MRC-51 put it in as "kept" — the parent's directory stays, and everything else of the parent goes. It finds a nested home by walking the parent's directory for worktrees of stores *outside* the home.
  - **Choices nobody made:**
    - stopping the walk at each checkout;
    - ignoring walk errors (`onerror=lambda e: None`);
    - excluding stores *inside* the home.
  - **Consequence:** these three choices are R2F-E1, E4 and E5.
- **The checked-out reader:** MRC-51 reads git's files (HEAD, rebase head-name and update-refs, BISECT_START) instead of `%(worktreepath)`, which it found misses a rebase on git 2.54. That is sound; R2F-E2 is the one permission gap left in it.
- **WTA-WT-KEPT** was added as a warning case (37 cases now). MRC-52 maps it.
- **MRC-52 is stricter than asked:** all five delete kinds and `information` are required. Real engine answers are all accepted (reviewer C), but a kind that is `null` still reads as empty (R2F-C5).
- **No guardrail was overridden.** No ticket edited `specs/`. Nothing a ticket agent was denied was done by me.

## 3. Where the bugs probably are

**The pattern:**
- **Engine:** four of the five engine findings are in the nested-home rule, which is one week old.
  - **What it adds:** deciding which things inside a directory are *someone else's*, in order to keep them. That is the same open-ended "held elsewhere" obligation the redesign removed: every place the walk cannot see (inside a checkout, an unreadable directory, a store inside the home) becomes a deletion.
  - **The rest converges:**
    - identity, git's "checked out" and release order closed all of step 2e;
    - the remaining engine finding outside it, R2F-E2, is a permission edge of the reader.
- **Clients:** the client findings are strictness edges. Two come from wta's argparse accepting abbreviations, which one engine line removes.

### Engine (reviewer E, `32c11d4a..0132354d -- wta/`)

| id | breaks | in-scope threat | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- | --- |
| R2F-E1 | G2 (nested home kept) | a child home inside the parent's checkout: the normal project-home layout | **major** | `plan.py:537-540`, `:666-677`, `:829` | The walk stops at each checkout, so home B at `A/repo/sub/B` is listed "kept", then A's worktree step removes `A/repo` with B inside. `close-out --worktree A/repo` and `remove` delete B with no keep at all. | yes (I re-ran it with its control) |
| R2F-E5 | G2 (nested home) | the child's worktree is of a store *inside* the parent | **major** | `plan.py:598-601` | `nested` counts only stores outside the home, so B is never seen as a home. The parent's directory and the store with `home/B/main` are announced as A's and deleted. | yes (I re-ran it with its control) |
| R2F-E4 | G2, and the leftover sweep | a permission error, then kill and re-run | **major** | `plan.py:535`, `:756-766`, `:859-868` | An unreadable `A/sub` hides nested home B from the walk. The act's `_rmtree` onerror retries `os.open` wrongly (TypeError on Python 3.13), so the act dies after the rename. The re-run announces the leftover as one directory and deletes B's uncommitted work. | yes |
| R2F-E3 | G2 (set only from this home's records) | a record with `home: null` inside A | minor: announced, G1 holds | `plan.py:602-613`, `:642-643` | `close-out --home A` claims B's record (`home_id: B`) because its checkout is inside A, and deletes B's worktree, branch and store. This predates MRC-51. | yes |
| R2F-E2 | G2 (checked out elsewhere) | a permission error | minor | `store.py:303` | With `rebase-merge/` at mode 000, `lexists` returns False (EACCES), so B's rebase holds nothing and release of A deletes `home/A/side`. | yes |
| (defect) | none | an unsearchable directory | low | `plan.py:757-764` | The `_rmtree` onerror retry raises TypeError whenever the failing call is `os.open`, so the act dies `internal` after the rename. The re-run removes the leftover. This is also how R2F-E4 is reached. | yes |

**Deferred items, judged:**
- **DEF-MRC51-001 is not a loss.** The orphan is intact and announced through the other entry.
- **DEF-MRC51-003 is not an engine loss,** with one hazard recorded: A's orphan `.git` resolves to B's admin dir, so a commit there would land on B's branch. That is git acting, not the engine deleting.

**What looked sound:**
- the identity check and foreign → WT-KEPT;
- identity-based matching of planned registrations;
- the checked-out reader across rebase-merge, rebase-apply, update-refs and bisect, in linked and main worktrees;
- the act-time re-read in `_branch`;
- release order and convergence through both entries;
- leftover sweeping in the normal case (it only takes `.wta-deleting-` names, and they are announced).

### Clients (reviewer C: MRC-52, #560 and plugin #326)

| id | class | sev | where | mechanism | confirmed |
| --- | --- | --- | --- | --- | --- |
| R2F-C1 | silent misreport | med | plugin `wta.py:1606-1617`, `:1351` | `skt status` reads only `information`, which lists present worktrees. A home with no present checkout is reported as "nothing a close-out would delete", while the announcement deletes the home directory and its files. | yes (I re-ran it) |
| R2F-C4 | acts without confirm (latent) | med | `WtaCommand.java:61` vs `WtaEffects.java:89-111` | The older-engine guard is only in the passthrough. The `RunWta` effect path, which MRC-34 will use, runs an older wta's `close-out`, which deletes. There is no production caller yet. | yes |
| R2F-C2 | wrong exit | low-med | plugin `wta.py:473`; Java `WtaClient.java:385-391` | wta's argparse accepts `--ye --pl D`, which deletes. Both clients look for the literal `--yes` and report the finished deletion as DISAGREES, exit 21. | yes |
| R2F-C3 | bad confirm command | low | plugin `wta.py:168`, `:764`; Java `WtaCaseRendering.java:148,159` | `--chec` survives into the confirm command, which the engine then refuses. This is R2E-C1 through an abbreviation. | yes |
| R2F-C5 | silent misreport | low | plugin `wta.py:1264`; Java `WtaAnnouncement.java:182` | A delete kind of JSON `null` reads as `[]`: "nothing to delete", exit 0, and a confirm command is printed. | yes |

**Deferred items:**
- **DEF-MRC52-001** (`wta <verb> --help` prints text before its JSON) is still open in the engine.
- **DEF-MRC52-002** (the old `skt closeout` spelling) is still open, and now `evals/skt/regen_closeout_briefs.py --check` exits 1. That check is not in CI.

**What looked sound:**
- every real-engine answer after MRC-51 is accepted by both clients, and every printed confirm command ran;
- the rename and its alias, including the test_graph `skt_closeout` node;
- the argv guard cannot be bypassed (no valued global option, no abbreviated subcommands);
- nothing prompts or hangs.

## 4. What the epic agent applied, and what it still owes

### Model delta applied

- **32c11d4a:** worktree identity. `dir[h][s]` is present, missing or foreign; the announcement carries it; and `ActVerifiesIdentity` keeps a foreign directory (`_regression_pathreuse` fails without it). The rare probes got their own small configurations.
- **TLC:** 11/11 as declared.

### Anchors placed

| Finding | Anchor | State |
| --- | --- | --- |
| R2E-E1/E4 (identity) | `ActVerifiesIdentity` + `_regression_pathreuse` | **placed**; the code has it, and the repros are closed |
| R2F-E1, E4, E5 (nested homes) | the model has no nesting: a home's directory is not a state | **owed, and it depends on Q1.** Under the recommended refuse rule, the model gains `nested[h]` (another home inside h), Plan(h) is empty, and the answer is refused while it is non-empty, with a switch `RefuseNested` and `_regression_nestedkeep` |
| R2F-E2 (unreadable rebase state) | `InUseByOther` | refinement gap, no anchor: an unreadable state is "in use", as for E5 |
| R2F-E3 (`home: null` record) | Plan(h) is built from h's records | refinement gap: ownership comes from `home_id`, never from location |
| R2F-C1..C5 | their code | not model-level |

### Improvement-card row

| Step | Tickets | Merged | Boundary escapes | Fixed by epic (model) | Owed | Reruns |
| --- | --- | --- | --- | --- | --- | --- |
| 2f | 2 (MRC-51, 52) | 2. One reconcile cycle (52 after 51), returned to its agent. Two PR retitles. | 5 engine (3 major, all in the nested-home rule; R2E all closed), 5 client (all strictness edges; R2E all closed) | 1 (the identity anchor) | the nested anchor (per Q1), plus the tickets in §5 | 0 |

**Trend:**
- **Engine escapes** went 7 → 7 → 8 → 6 → 5.
- **Outside the nested-home rule,** the engine is down to one permission edge.
- **Inside it,** a new open-ended obligation brought losses back. This is the same lesson as step 2d, at a smaller scale: keeping something requires knowing that it is someone else's, and that cannot be known completely.

### Skill changes applied or declined

- **Plugin #326:**
  - `skt ticket closeout`, with `skt closeout` as a deprecated alias;
  - `references/worktree-engine.md` and `closeout-agent.md` updated.
- **DEF-MRC52-002:** the proposed `git-issue-workflow/SKILL.md:148` change and the two eval briefs are owed. This is a plugin edit outside `skills/skt`, which I'll take into the clients ticket.
- **DEF-EPIC-2B-001** is still proposed upstream.
- **Owner preference:** close worktrees per merge. Still carried for the skill.

### Model corrections owed by merged tickets

- **DEF-MRC51-002** was fixed inline: `wta add`'s check now reads git's full answer. The model already said "checked out", so nothing is owed.
- **The nested-home anchor** is owed by me before the engine ticket below.
- **The two-store config** still needs to complete or be cut further.

## 5. Suggested next steps: the owner's decisions

**Q1. Nested homes: keep, or refuse?** The "kept" rule needs the engine to find every other home inside a directory before deleting it, and each blind spot of that search is a loss (R2F-E1, E4, E5).
- **(a) Recommended: refuse, never keep.** If anything inside the announced set is another home, or a worktree not in the plan, the whole answer is *refused*, naming it ("close out <child> first"), and nothing is deleted.
  - **Finding a nested home:**
    - it is recognised by a marker and by the `.git` file of any worktree registered anywhere — not by store location — and the walk does not stop at checkouts;
    - an unreadable directory refuses instead of being skipped;
    - the act re-walks before each directory removal and stops on anything new.
  - **Why it is bounded:** a refusal cannot delete. A miss in the walk still deletes, but only what is unreadable or hidden is at stake, and unreadable now refuses.
  - **The cost:** the parent's close-out needs the child closed first. For ticket worktrees, their own `.skill-manager` is the worktree's own home and is in the plan, so it is not "another".
- **(b)** Keep the "kept" rule, and fix the three walk gaps.
- **(c)** Drop the rule: a nested home is deleted with its parent, and the announcement lists it by name. This is step-2e option (b).

**Q2. MRC-53, engine.** Recommended; it implements Q1 and is bounded:
- R2F-E1, E4, E5 under the Q1 rule;
- **E2:** any EACCES while reading rebase or bisect state counts as unreadable, so the branch is kept;
- **E3:** a record belongs to the home named in it (`home_id`), never to the home it sits inside;
- the `_rmtree` onerror defect;
- `allow_abbrev=False` on every parser, which makes R2F-C2 and C3 impossible;
- `--help` emits JSON only (DEF-MRC52-001);
- each R2F-E repro becomes a test, and the property harness gains nested homes and unreadable directories.

The model anchor lands from me first.

**Q3. MRC-54, clients, alongside MRC-53.** Recommended:
- **R2F-C1:** status reads the delete set, not just the information block.
- **R2F-C4:** the older-engine guard moves into `WtaClient`, so every path, including `RunWta`, has it.
- **R2F-C5:** a `null` kind is DISAGREES.
- **R2F-C2, C3:** belt and braces, matching any prefix of `--yes` and `--check` until MRC-53's `allow_abbrev` lands.
- **DEF-MRC52-002:** the `git-issue-workflow` SKILL.md line and the two eval briefs.

**Q4. The review after MRC-53/54.**
- **Recommended: full again.** Step 2f showed a new rule can reopen losses, and Q1 changes the rule.
- Then MRC-34 alone.

**Q5. Step size.** Keep two tickets per step until a review finds no major engine escape. Recommended.

**Q6. The denied `home close-out` in ticket worktrees.**
- **The facts:**
  - Both ticket agents were refused folding their worktree home into the project home.
  - I retired the worktrees through `skt ticket close`, which reported the home work as synced to the project home "as far as `home sync` moves it".
- **The choice:**
  - **(a) Recommended:** leave ticket agents without it. I handle it at retire, as now, and the assignment drops the step.
  - **(b)** Allow it for ticket agents (your permission setting, not mine).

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
- DEF-MRC52-001 and 002 (to MRC-53 and 54);
- DEF-EPIC-2B-001.

## Owner's answers (2026-12-14)

- **Q1: (a) refuse, never keep.** If anything inside the set to be deleted is another home or an unplanned worktree, the whole answer is refused, naming it, and nothing is deleted. An unreadable directory refuses too. This goes to MRC-53, and the model anchor `RefuseNested` / `_regression_nestedkeep` lands first.
- **Q2/Q3:** MRC-53 (engine) runs alongside MRC-54 (clients).
- **Q6:**
  - **The answer, in the owner's words:** "skt close-out provides a manifest / plan that can be applied. I think we need to build on that for the close-out - skt close-out - the agent produces it. We'll want to build on that and integrate that as well. The dry-run for that that the close-out agent can run (they can't actually apply it) will also show the info, such as deny nested, then they can include it in the plan. The epic agent, however, applies it."
  - **What it means:** the ticket close-out plan (`skt ticket closeout`) gains the home close-out and the worktree close-out as steps.
  - **Who does what:**
    - the close-out or ticket agent rehearses them, which is a dry run that shows wta's announcement, including a nested-home refusal, and carries them in the plan;
    - only the epic agent applies;
    - ticket agents no longer attempt `home close-out` themselves.
  - **Ticket:** this is MRC-55, after MRC-53 and 54.
- **Defaults kept:** the review after this step is full (Q4), and steps stay at two or three tickets until a review finds no major engine escape (Q5).
