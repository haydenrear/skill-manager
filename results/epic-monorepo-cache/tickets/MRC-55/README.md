# MRC-55 evidence: `skt ticket closeout` plans the home and worktree close-out

The ticket answers the owner's Q6 at step 2f (`review/step-2f/review.md`, "Owner's answers"; `design/announce-then-delete.md`, step-2f amendment).

- **Base:** skill-manager 59b8da28, the epic tip after MRC-53 and MRC-54. Plugin b6a1cdd2 (`origin/epic/monorepo-cache`).
- **Plugin PR:** haydenrear/tla-spec-dev-plugin#328, head 10c3c294.
- **This repository:** no code change; this is evidence only. Nothing under `wta/` or `src/` was touched.

| Issue item | Change (plugin) | Test (`skills/skt/tests/test_closeout_worktree.py`) |
| --- | --- | --- |
| (1) The plan gains the home close-out, then the worktree close-out (`wta close-out --worktree`, which takes the branch with it) | `closeout.py` `closeout_steps`, `closes_worktree`; the ticket gate becomes a step | `test_a_clean_worktree_plans_then_the_epic_agent_applies` (step order and confirm argv); `test_close_worktree_false_keeps_the_old_plan_and_the_gate` |
| (2) Rehearsal is a dry run. The plan carries the announced set, the digest and any refusal verbatim, and a refusal is a blocker | `rehearse` (closeout phase), `announce_worktree` and `print_plan`, through skt's wta client with no `--yes` | `test_rehearsal_deletes_nothing_and_never_passes_yes`, `test_a_nested_home_makes_the_plan_blocked_and_apply_refuses`, `test_a_home_close_out_refusal_is_a_blocker_recorded_verbatim` |
| (3) Apply re-checks every fingerprint, runs the home close-out, then confirms `--yes --plan <announced>`. PLAN-CHANGED stops it and asks for a new plan | `apply` drift (re-announce and compare), `_confirm_worktree`, the `plan-changed` charge and status | `test_a_commit_between_plan_and_apply_stops_with_plan_changed` (exit 4), `test_a_commit_landing_just_before_the_confirm_is_wtas_plan_changed` (the real wta answers WTA-PLAN-CHANGED: exit 1, nothing deleted, then a new plan applies), `test_a_clean_worktree_plans_then_the_epic_agent_applies` |
| (4) The references are updated: no `home close-out` by ticket agents, the close step is a rehearsal in the hand-back, and the epic agent's retire uses apply | git-epic-workflow `epic-ticket.md`, `worktree-lifecycle.md` (§2, §5a, §7) and `human-review.md`; git-issue-workflow `SKILL.md` and `references/epic-ticket.md`; skt `closeout-agent.md` and `worktree-engine.md`; the brief, with both eval cases regenerated | `regen-check.txt` |

Two more cases are blocked at plan time: `test_a_plan_that_commits_cannot_also_close_the_worktree` and `test_teardown_and_the_worktree_close_out_are_not_both_planned`.

Files:

- `red-before.txt`: the new test file run against plugin b6a1cdd2. 8 of 9 fail; the `close_worktree: false` test passes on base by construction.
- `skt-tests.txt`: the full plugin skt suite with `SKT_WTA=<worktree>/wta`. 966 passed, 3 skipped.
- `local-signal.txt`: `-k closeout`, 50 passed (41 on base, plus the 9 new tests).
- `wta-tests.txt`: `uv run --project wta pytest wta/tests -q`, 161 passed and 8 skipped.
- `regen-check.txt`: `regen_closeout_briefs.py --check`, exit 0.
- `rehearsal-trial.txt`: a rehearsal of this worktree's own close-out plan (`ticket-MRC-55-1`, taken before the evidence commit). This is plan only; nothing was applied. The final rehearsal, at the pushed head, is in the PR body.

`jbang RunTests.java` was not run, because no Java changed.
