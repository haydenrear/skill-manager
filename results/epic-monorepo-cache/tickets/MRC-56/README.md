# MRC-56 evidence: wta lists and deletes (#568)

This is epic `monorepo-cache`, branch `feature/mrc-56-list-and-delete`, based on the epic tip
6be0b1a6 (plan revision 16). The rule is owner Q1 at step 2g, "list and delete". It supersedes
MRC-53's refusal.

## Findings, fixes and tests

The tests are in `wta/tests/test_list_inside.py`. All 24 fail on 6be0b1a6 and pass on this
branch (`base-6be0b1a6-repro-tests.txt`).

| finding | fix | test |
| --- | --- | --- |
| R2G-E1 (the worktree's own `.skill-manager` was exempt and unwalked) | No exemption. `inventory` walks every directory a verb removes, into checkouts and homes, and lists each git entry and home inside it (`result.inside`). | `test_inside_e1_...[close-out-worktree, close-out-home, remove, release]` |
| R2G-E2 (a case-only path difference was read as "a copy") | Paths compare by file identity: `store.ident` / `store.same`, used in `admin_points_at`, `worktree_state`, `registration_at`, `record_for` and `_within`. The "copy" rule is gone. | `test_inside_e2_...`, `test_inside_identity_same_compares_by_inode` |
| R2G-E3 (a store inside the target, used by a worktree outside) | The store is listed with its refs, and with each worktree outside that uses it ("home B's worktree at X uses it and loses its store"). `close-out --home` no longer refuses STORE-HAS-DEPENDENTS for an inside store. | `test_inside_e3_...[4 verbs]` |
| R2G-E4 (a killed act could never be re-run) | Without the exemption, a leftover and the home inside it are listed, and the re-run finishes. | `test_inside_e4_...` |
| R2G-E5 (`_rmtree` made the target's parent writable) | `onexc` changes the mode only of the target and what is inside it. | `test_inside_e5_rmtree_never_chmods_the_targets_parent`, `..._unit_keeps_the_parent_mode` |
| R2G-E6 (a moved worktree on a reused path) | No copy rule. The worktree is listed with `registration: elsewhere`, `registered_at` set, and the home its record names. | `test_inside_e6_...` |
| R2G-E7 (`_aside_of` claimed another home's leftover by its location) | `plan_close_out_home` plans a registration only if `_owner` (the record, else the namespace) is one of this home's ids. The home's own ids also come from its `.wta-home.json`. Anything else is listed, not planned. | `test_inside_e7_...` |
| R2G-E8 (a home without a layout, found only through an unreached record) | `wta add --home H` writes `H/.wta-home.json` (home id to stores), but only if H exists. The walk finds homes by layout, by `home.runtime.json`, by that marker, or by a record in any store it reaches, marker stores included. | `test_inside_e8_..._marker_and_record`, `test_inside_e8_a_record_alone_names_a_home` |
| R2G-C2 (something placed under the worktree's home after the plan) | The digest covers the listing, so the confirm answers WTA-PLAN-CHANGED. The act re-walks each directory under the locks and stops with WTA-STEP-FAILED (nothing removed) on any difference. | `test_inside_c2_...`, `test_inside_c2_the_act_rewalks...[new-checkout, commit, new-home]`, `test_inside_the_digest_covers_the_state_of_each_listed_item` |
| An unreadable directory | The only refusal left is the new case `WTA-DIR-UNREADABLE`. `WTA-HOME-NESTED` is retired: `retired: true`, kept so the clients compile. | `test_unreadable_inside_refuses_dir_unreadable[2]` |

Existing tests were rewritten to the new rule:
- `test_nested.py`: E1, E3, E5, the layout test, "appearing between announce and act" (now PLAN-CHANGED), the re-walk test, and the two unreadable tests (now DIR-UNREADABLE);
- `test_engine.py`: the inside store and the moved-in worktree;
- `test_identity.py`: the child home;
- `test_catalog.py`: the retired list.

The step-2g repro scripts still check the step-2f expectation ("B's thing survives"). Five of them still exit 1, because B's thing is now deleted, as a named item (`repros-engine.txt`). The tests above carry the new expectation.

## Validation

| command | result | file |
| --- | --- | --- |
| `uv run --project wta pytest wta/tests -q` | 185 passed, 9 skipped | `pytest-full.txt` |
| `uv run --project wta python wta/tools/gen_catalog.py --check` | 39 cases (1 retired), 6 client cases; current | `gen-catalog-check.txt` |
| `bash specs/program_model/run_tlc.sh AnnounceThenDelete` | 15 of 15 configurations behaved as declared; the main config passed at 53,020,324 states in 3,098 s; `twostore` was skipped as slow, as declared | `tlc.txt` |
| `jbang RunTests.java` | exit 0, 2,261 PASS. The only FAIL line is the planted HOME-GUARD inner case. The first run failed one adjusted assertion (`runtests-first.txt`), which was fixed. | `runtests.txt` |
| local signal `-k 'nested or inside or guarantee or unreadable'` | 92 passed. On 6be0b1a6 with the new test file: 24 failed, 69 passed. | `local-signal.txt` |

## Property run

See `property-run/README.md` for the counters. The harness gained the reviewers' layouts:
- another home's checkout inside a worktree's own `.skill-manager`;
- a case-only spelling of a path;
- a store inside a home whose only worktree is outside (its only copy is a commit in that store);
- a worktree moved into a home with its old path reused;
- a home with no layout and no marker whose worktree is outside.

The new oracle: a nested entry is deleted only by an act whose confirmed announcement names it in `result.inside` (a store must also name the outside worktree that uses it), and only inside an announced item. It is never lost outside an act.

- **First run** (`property-run-first/`): 800 examples, 1 violating example. Seed 9, example 29 was a harness gap, not an engine one. A "second run" `release` (another process) deleted a nested store inside h1's worktree, and the harness never judged that act against its own announcement. `_second_run` now judges it. Seed 9 × 40 on its own then gave 0.
- **Final run** (`property-run/`): 20 seeds × 40 = 800 examples in 1,793 s. **0 examples with violations.** 1,795 deletions were checked against the announcement, and 727 acts completed. Nested entries were deleted as named items in every layout: inside 25, layout 14, moved-reused 7, outside 7, store-only 11, plus 12 markerless homes deleted as content. Other counts: 22 acts stopped by the re-walk, 350 PLAN-CHANGED, 64 case-only spellings, 34 announcements refused with DIR-UNREADABLE, and 133 killed acts finished.

## Sensitivity

`sensitivity/run.txt` (`WTA_PBT=sensitivity`, 5 seeds × 8 examples): `list_inside` and `_Act.rewalk` are switched off.
- 6 of 40 examples violate. Several report "G1 deleted nested ... without naming it (listed: [])".
- With both switched off, the unreadable refusal is gone too. That is why some kills cannot finish (G5): `_rmtree` cannot remove a directory set to 000.

## Not run

- `skill-manager home close-out` was not run by hand, per the epic agent's brief.
- The close-out rehearsal (`skt ticket closeout plan`) is in the PR body and the hand-back.
