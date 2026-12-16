# GOAL-one-repo-one-commit: evaluation reading (MRC-15)

Kind `integration`. Decided by the `mono-repo` test graph, run once from a
fresh start on the integrated epic tip.

- Tree: `feature/mrc-15-evaluate-goals` at `c48df673` (`epic/monorepo-cache`
  with MRC-1 to MRC-14 and MRC-16 merged). Plugin checkout `tla-spec-dev` at
  `d84992f8`, the tip of the plugin's `epic/monorepo-cache`.
- Command, from the worktree root with `SKILL_MANAGER_HOME` unset:
  `GRADLE_OPTS="-Dorg.gradle.daemon=false" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true" python3 test_graph/run-graphs.py --only mono-repo`.
  This is the front door of the plan's harness (`run.py mono-repo --continue`);
  it resolves the same installed runner.
- Sweep `20261207-235327`, run `20261207-235343`: selected 1, executed 1,
  passed 1, failed 0, not run 0; 171.7 s. Read from the sweep ledger
  (`sweep.sweep.json`), not from an exit code.
- Load average (1, 5, 15 min): 9.12 6.64 7.45 at the start, 7.98 7.07 7.47 at
  the end (`load-average.txt`).
- One run. It was not repeated.

## Verdict per clause

The plan's metric is one clause (the graph passes end to end with no skipped
node). The target names five observations inside it; each is its own row.

| Clause | Baseline (epic base `15476a04`) | Measured | Target | Verdict |
| --- | --- | --- | --- | --- |
| graph passes end to end, no skipped node | no such graph exists | 18 of 18 nodes passed, 184 of 184 named assertions passed; the five build nodes published `skipped = false` (the npm registry was reachable) | green, no skipped node | met |
| one checkout | an in-tree unit installs as a `LOCAL_DIR` copy | `mono.repo.installed`: `exactly_one_checkout_under_repos`, `no_member_copied_into_skills_or_plugins`, `one_record_per_listed_member_and_no_other` passed; `mono.repo.worktree.home` and `mono.repo.project.is.the.repo` passed (11 of 11 each) | one checkout an agent can find | met |
| members loaded with no error record | the copy carries `NEEDS_GIT_MIGRATION` | `mono.repo.members.loaded`: `no_error_record_on_any_member_after_sync`, `no_needs_git_migration_after_sync`, `still_one_checkout_and_no_copy_after_sync` passed | no error record | met |
| derived data and `skt status` name source paths and targets | no derived data | `mono.repo.derived.data` 16 of 16 (`names_the_checkout_and_the_source_root`, `names_the_runner_its_store_mode_and_the_run_log`, `file_and_repo_show_agree_on_every_section`); `mono.repo.skt.status` 8 of 8 (`skt_status_prints_the_mono_repo_section`, `section_names_commit_holding_and_members`) | both name them | met |
| one publish commit covering source and two units | cannot be synced or published | `mono.repo.publish.one.commit` 12 of 12: `remote_holds_exactly_one_publish_branch`, `remote_branch_is_exactly_one_new_commit`, `commit_holds_source_and_both_member_paths`, `commit_holds_no_other_path_and_no_bytecode` | one commit, source and two units | met |
| a second home syncs it | cannot be synced | `mono.repo.sync.restates.members` 16 of 16: `checkout_moved_to_the_trunk_commit`, `checkout_holds_the_published_edit`, `every_record_names_the_one_commit`, `member_added_upstream_has_a_record`, `member_removed_upstream_has_no_record` | a second home syncs it | met |

## The other observations the goal's tickets name

All from the same run; every assertion name is in `nodes.md`.

| Observation | Node | Reading |
| --- | --- | --- |
| Members are restated together on a sync | `mono.repo.sync.restates.members` | one `sync <repo>` moved the checkout and every member record to one commit; a member added upstream gained a record and a removed one lost it |
| Qualified names | `mono.repo.bare.name.ambiguous` (10 of 10), `mono.repo.members.loaded` | a bare name two units hold is refused with both candidates listed; `qualified_names_resolve_to_their_own_checkouts`; a contained skill of a member plugin is addressed by its qualified name |
| Derived data current after a move | `mono.repo.sync.restates.members`, `mono.repo.derived.data` | `derived_data_rewritten_by_the_same_sync`, `repo_show_reports_derived_data_current_immediately`, `no_stale_derived_data_problem`, `repo_derive_check_exits_zero` |
| Second worktree build is a hit | `mono.repo.build.second.home.hit` (12 of 12) | `build_script_did_not_run_again`, `run_log_says_hit_under_the_first_homes_hash`, `output_restored_into_the_second_checkout`, `shared_store_gained_no_entry`, `second_checkout_holds_no_store_of_its_own` |
| Store modes `link` and `none` | `mono.repo.build.link.read.only` (6 of 6), `mono.repo.build.none.no.cache` (6 of 6) | under `link` a held key is a hit and a new key is built in the checkout with no new store entry; under `none` two builds of one key both really ran |
| Custody between homes | `mono.repo.close.out.custody` (11 of 11) | passed |

## What this reading does not say

- The move that keeps derived data current is one skill-manager makes. A git
  commit made directly in the checkout, or an in-place manifest edit, leaves
  the file reported stale and not rewritten (DEF-MRC14-002); the graph asserts
  the rewrite only for `sync <repo>`.
- A skill project declaring a mono-repo, and `project resolve` installing it,
  is recorded open in DEF-MRC10-002; the PR of MRC-12 says it added the
  declaration. This graph does not exercise that path, so this ticket did not
  measure it.
- The graph's fixture is `examples/hello-mono-repo` and a twin, published as
  local bare repositories. No remote host was involved.

## Files

| File | What |
| --- | --- |
| `sweep.txt` | the run's stdout and stderr |
| `sweep.sweep.json` | the sweep ledger |
| `nodes.md`, `nodes.json` | every node's status, named assertions and metrics, from the run's envelopes |
| `load-average.txt` | `uptime` before and after |

Paths are written `<worktree>`, `<tmp>` and `<home>`.
