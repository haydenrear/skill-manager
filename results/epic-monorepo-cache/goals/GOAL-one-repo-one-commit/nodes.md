# Node results, run `20261207-235343`

## `env.prepared`: passed (5/5 assertions passed)

- passed: `home_created`
- passed: `agent_home_created`
- passed: `codex_home_created`
- passed: `gemini_home_created`
- passed: `ports_allocated`

Metrics: `gatewayPort`=60521, `durationMs`=25

## `mono.repo.fixture.published`: passed (4/4 assertions passed)

- passed: `setup_example_is_a_mono_repo`
- passed: `setup_example_holds_an_unlisted_unit_manifest`
- passed: `setup_fixture_published_to_a_bare_repository`
- passed: `setup_twin_published_to_a_bare_repository`

Metrics: `durationMs`=373

## `mono.repo.installed`: passed (10/10 assertions passed)

- passed: `control_no_mono_repo_listed_before_install`
- passed: `control_no_checkout_before_install`
- passed: `install_exits_zero`
- passed: `exactly_one_checkout_under_repos`
- passed: `no_member_copied_into_skills_or_plugins`
- passed: `repository_recorded_at_installed_commit`
- passed: `one_record_per_listed_member_and_no_other`
- passed: `skill_record_names_repository_and_path`
- passed: `plugin_record_names_repository_and_path`
- passed: `members_recorded_at_the_repository_commit`

Metrics: `durationMs`=12605

## `mono.repo.members.loaded`: passed (11/11 assertions passed)

- passed: `both_members_listed_like_any_unit`
- passed: `list_says_which_repository_and_path`
- passed: `unlisted_manifest_directory_is_not_listed`
- passed: `skill_member_loaded_from_inside_the_checkout`
- passed: `contained_skill_of_member_plugin_addressed_by_qualified_name`
- passed: `skill_member_projected_into_agent_from_the_checkout`
- passed: `sync_all_exits_zero`
- passed: `no_error_record_on_any_member_after_sync`
- passed: `no_needs_git_migration_after_sync`
- passed: `sync_all_left_the_checkout_at_the_installed_commit`
- passed: `still_one_checkout_and_no_copy_after_sync`

Metrics: `durationMs`=7548

## `mono.repo.show.json`: passed (16/16 assertions passed)

- passed: `show_prints_one_json_document`
- passed: `show_exits_zero`
- passed: `shape_is_versioned`
- passed: `names_repository_version_and_holding`
- passed: `checkout_path_is_the_one_checkout`
- passed: `commit_is_the_installed_commit`
- passed: `source_root_reported_and_present`
- passed: `members_with_paths_and_kinds`
- passed: `contained_skill_reported_below_its_plugin`
- passed: `control_unlisted_manifest_is_in_the_checkout`
- passed: `unlisted_manifest_directory_is_not_a_member`
- passed: `unlisted_manifest_directory_has_no_record`
- passed: `effective_cache_description_says_repos_shared_by_monorepo_layer`
- passed: `declared_cache_directory_reported`
- passed: `no_problems_reported`
- passed: `unknown_name_refused_with_one_json_document`

Metrics: `durationMs`=2999

## `mono.repo.worktree.home`: passed (11/11 assertions passed)

- passed: `control_root_holds_the_primary_clone`
- passed: `home_clone_exits_zero`
- passed: `child_checkout_is_a_linked_git_worktree`
- passed: `child_home_holds_no_second_object_store`
- passed: `primary_clone_lists_the_child_worktree`
- passed: `child_is_at_the_commit_its_parent_is_at`
- passed: `child_head_is_detached`
- passed: `a_write_in_the_child_checkout_does_not_reach_the_root`
- passed: `repo_show_in_child_says_worktree_and_its_own_checkout`
- passed: `member_loaded_from_the_child_worktree`
- passed: `no_error_record_on_member_in_child`

Metrics: `durationMs`=5625

## `mono.repo.project.is.the.repo`: passed (11/11 assertions passed)

- passed: `setup_project_cloned`
- passed: `install_exits_zero`
- passed: `project_home_holds_no_copy_of_the_repository`
- passed: `repository_recorded_as_the_project_checkout`
- passed: `repo_show_says_project_and_names_the_project_directory`
- passed: `member_loaded_from_the_project_tree`
- passed: `setup_ticket_worktree_added`
- passed: `ticket_home_clone_exits_zero`
- passed: `ticket_home_holds_no_copy_of_the_repository`
- passed: `ticket_home_checkout_is_the_ticket_worktree`
- passed: `ticket_members_load_from_the_ticket_worktree`

Metrics: `durationMs`=11695

## `mono.repo.bare.name.ambiguous`: passed (10/10 assertions passed)

- passed: `control_bare_name_resolves_when_one_unit_has_it`
- passed: `second_mono_repo_with_same_member_name_installs`
- passed: `bare_name_refused_when_two_units_have_it`
- passed: `refusal_lists_both_candidates`
- passed: `qualified_names_resolve_to_their_own_checkouts`
- passed: `sync_of_a_member_is_refused`
- passed: `sync_refusal_names_the_repository`
- passed: `refused_sync_left_the_checkout_at_its_commit`
- passed: `sync_by_ambiguous_bare_name_is_refused_listing_candidates`
- passed: `agent_flat_name_still_resolves_to_the_first_installed`

Metrics: `durationMs`=11031

## `mono.repo.publish.one.commit`: passed (12/12 assertions passed)

- passed: `setup_root_home_and_worktree_home`
- passed: `dry_run_names_exactly_the_three_paths`
- passed: `dry_run_pushes_nothing`
- passed: `dry_run_commits_nothing`
- passed: `publish_reports_one_branch_named_for_the_ticket`
- passed: `remote_holds_exactly_one_publish_branch`
- passed: `remote_branch_is_exactly_one_new_commit`
- passed: `commit_holds_source_and_both_member_paths`
- passed: `commit_holds_no_other_path_and_no_bytecode`
- passed: `report_names_the_pushed_commit_and_its_paths`
- passed: `parent_checkout_did_not_move`
- passed: `member_record_names_the_published_commit`

Metrics: `durationMs`=9921

## `mono.repo.sync.restates.members`: passed (16/16 assertions passed)

- passed: `control_second_home_at_the_installed_commit`
- passed: `control_members_before_the_sync`
- passed: `setup_trunk_moved_with_a_member_added_and_one_removed`
- passed: `sync_repo_exits_zero`
- passed: `checkout_moved_to_the_trunk_commit`
- passed: `checkout_holds_the_published_edit`
- passed: `member_added_upstream_has_a_record`
- passed: `member_removed_upstream_has_no_record`
- passed: `every_record_names_the_one_commit`
- passed: `home_still_holds_one_checkout`
- passed: `added_member_is_shown`
- passed: `removed_member_is_not_shown`
- passed: `repo_show_lists_the_members_of_the_new_commit`
- passed: `control_derived_data_named_the_installed_members`
- passed: `derived_data_rewritten_by_the_same_sync`
- passed: `repo_show_reports_derived_data_current_immediately`

Metrics: `durationMs`=11434

## `mono.repo.close.out.custody`: passed (11/11 assertions passed)

- passed: `control_parent_checkout_lacks_the_branch_commit`
- passed: `close_out_refused_with_unmerged_branch_commits`
- passed: `refusal_names_the_repository_and_the_home_sync_remedy`
- passed: `primary_clone_removal_refused_while_a_worktree_exists`
- passed: `primary_clone_and_worktree_intact_after_the_refusal`
- passed: `home_sync_merges_the_child_branch`
- passed: `parent_checkout_holds_the_commit`
- passed: `parent_member_records_moved_with_the_checkout`
- passed: `close_out_accepted_after_home_sync`
- passed: `release_removes_and_prunes_the_git_worktree`
- passed: `primary_clone_untouched_by_the_release`

Metrics: `durationMs`=8826

## `mono.repo.derived.data`: passed (16/16 assertions passed)

- passed: `derived_file_written_by_install`
- passed: `control_file_is_outside_the_checkout`
- passed: `control_nothing_derived_is_in_the_checkout_tree`
- passed: `header_names_the_commit_and_the_file`
- passed: `names_every_member_with_kind_path_and_flat_name`
- passed: `names_the_contained_skill_below_its_plugin`
- passed: `unlisted_directory_is_not_named`
- passed: `names_the_checkout_and_the_source_root`
- passed: `names_the_runner_its_store_mode_and_the_run_log`
- passed: `agent_table_of_the_fixture_is_carried`
- passed: `agent_entry_points_are_in_the_checkout`
- passed: `repo_show_reports_the_file_current`
- passed: `file_and_repo_show_agree_on_every_section`
- passed: `no_stale_derived_data_problem`
- passed: `repo_derive_check_exits_zero`
- passed: `derived_directory_is_not_listed_as_a_mono_repo`

Metrics: `durationMs`=4572

## `mono.repo.skt.status`: passed (8/8 assertions passed)

- passed: `child_home_derived_file_describes_its_worktree`
- passed: `derived_file_carries_the_fixture_status_lines`
- passed: `plugin_hook_registrations_and_scripts_unchanged`
- passed: `skt_status_exits_zero`
- passed: `skt_status_prints_the_mono_repo_section`
- passed: `section_names_commit_holding_and_members`
- passed: `agent_status_lines_printed_verbatim`
- passed: `no_stale_derived_data_line`

Metrics: `durationMs`=449

## `mono.repo.build.provisioned`: passed (12/12 assertions passed)

- passed: `runner_declared_and_not_provisioned_before`
- passed: `not_provisioned_is_not_a_problem`
- passed: `runner_store_is_a_declared_cache_directory`
- passed: `repo_provision_exits_zero`
- passed: `home_holds_the_pinned_runner`
- passed: `cli_lock_row_at_the_pin_requested_by_the_mono_repo`
- passed: `store_is_shared_and_outside_the_home`
- passed: `target_listed_in_repo_show_json`
- passed: `workflow_listed_as_a_target`
- passed: `freshness_is_asked_of_the_runner`
- passed: `no_problem_after_provisioning`
- passed: `target_is_one_artifact`

Metrics: `durationMs`=14936

## `mono.repo.build.first.home`: passed (7/7 assertions passed)

- passed: `control_nothing_built_yet`
- passed: `build_exits_zero`
- passed: `build_script_ran_once`
- passed: `output_is_in_the_checkout`
- passed: `run_log_has_one_line_saying_miss_with_the_runners_hash`
- passed: `store_holds_an_entry`
- passed: `repo_show_reports_the_last_run`

Metrics: `durationMs`=4630

## `mono.repo.build.second.home.hit`: passed (12/12 assertions passed)

- passed: `control_never_built_in_the_second_checkout`
- passed: `repo_provision_exits_zero`
- passed: `second_home_reads_the_primary_checkouts_store`
- passed: `second_home_has_its_own_run_log`
- passed: `build_exits_zero`
- passed: `build_script_did_not_run_again`
- passed: `output_restored_into_the_second_checkout`
- passed: `run_log_says_hit_under_the_first_homes_hash`
- passed: `second_checkout_holds_no_store_of_its_own`
- passed: `shared_store_gained_no_entry`
- passed: `repo_show_reports_the_hit`
- passed: `second_checkout_has_no_uncommitted_change`

Metrics: `durationMs`=14507

## `mono.repo.build.link.read.only`: passed (6/6 assertions passed)

- passed: `repo_provision_cache_link_exits_zero`
- passed: `mode_is_link_decided_by_the_home_layer`
- passed: `a_key_the_store_holds_is_a_hit`
- passed: `a_new_key_is_built_in_this_checkout`
- passed: `the_store_gained_no_entry`
- passed: `setup_edit_reverted`

Metrics: `durationMs`=9609

## `mono.repo.build.none.no.cache`: passed (6/6 assertions passed)

- passed: `repo_provision_cache_none_exits_zero`
- passed: `mode_is_none_and_the_runner_cache_is_off`
- passed: `control_the_store_holds_this_key`
- passed: `two_builds_of_one_key_both_really_ran`
- passed: `the_store_gained_no_entry`
- passed: `control_back_in_shared_the_same_key_is_a_hit`

Metrics: `durationMs`=14814
