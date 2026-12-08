# Node results, run `20261207-235631`

## `env.prepared`: passed (5/5 assertions passed)

- passed: `home_created`
- passed: `agent_home_created`
- passed: `codex_home_created`
- passed: `gemini_home_created`
- passed: `ports_allocated`

Metrics: `gatewayPort`=61102, `durationMs`=25

## `session.hooks.one.registration`: passed (4/4 assertions passed)

- passed: `setup_refresh_plugins_exits_0_in_every_tier_and_reports_parse`
- passed: `control_before_the_refresh_project_and_worktree_load_two`
- passed: `shape_each_tier_loads_one_session_start_skt_hook`
- passed: `shape_the_one_loaded_is_the_owning_home_s_copy`

Metrics: `session_start_skt_hook_registrations.root.claude`=1, `session_start_skt_hook_registrations_before_refresh.root.claude`=1, `session_start_skt_hook_registrations.root.codex`=1, `session_start_skt_hook_registrations_before_refresh.root.codex`=1, `session_start_skt_hook_registrations.project.claude`=1, `session_start_skt_hook_registrations_before_refresh.project.claude`=2, `session_start_skt_hook_registrations.project.codex`=1, `session_start_skt_hook_registrations_before_refresh.project.codex`=2, `session_start_skt_hook_registrations.worktree.claude`=1, `session_start_skt_hook_registrations_before_refresh.worktree.claude`=2, `session_start_skt_hook_registrations.worktree.codex`=1, `session_start_skt_hook_registrations_before_refresh.worktree.codex`=2, `durationMs`=19595

## `session.hooks.no.stale.enablement`: passed (5/5 assertions passed)

- passed: `setup_refresh_plugins_exits_0_in_every_tier_and_reports_parse`
- passed: `control_before_the_refresh_every_tier_has_stale_enablements`
- passed: `shape_no_enablement_names_an_unlisted_plugin`
- passed: `shape_no_codex_hook_state_names_an_unlisted_plugin`
- passed: `shape_the_operator_s_own_user_scope_entries_survive`

Metrics: `stale_enablements.root`=0, `stale_enablements_before_refresh.root`=2, `stale_hook_states.root`=0, `stale_enablements.project`=0, `stale_enablements_before_refresh.project`=4, `stale_hook_states.project`=0, `stale_enablements.worktree`=0, `stale_enablements_before_refresh.worktree`=4, `stale_hook_states.worktree`=0, `durationMs`=20001

## `session.hooks.status.names.owning.home`: passed (7/7 assertions passed)

- passed: `setup_refresh_plugins_exits_0_in_every_tier_and_reports_parse`
- passed: `control_the_hook_prints_a_status_report`
- passed: `control_another_session_gets_its_own_report`
- passed: `shape_the_hook_never_exits_non_zero`
- passed: `shape_the_status_names_the_home_that_owns_the_directory`
- passed: `shape_the_skt_that_ran_is_the_owning_home_s`
- passed: `shape_a_second_load_in_one_session_prints_nothing`

Metrics: `hook_status_names_owning_home.root`=1, `hook_skt_from_owning_home.root`=1, `duplicate_hook_load_stdout_bytes.root`=0, `session_start_hook_loads_run.root`=1, `hook_status_names_owning_home.project`=1, `hook_skt_from_owning_home.project`=1, `duplicate_hook_load_stdout_bytes.project`=0, `session_start_hook_loads_run.project`=1, `hook_status_names_owning_home.worktree`=1, `hook_skt_from_owning_home.worktree`=1, `duplicate_hook_load_stdout_bytes.worktree`=0, `session_start_hook_loads_run.worktree`=1, `durationMs`=22375
