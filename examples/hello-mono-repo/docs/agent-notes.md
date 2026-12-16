# Notes for an agent working in hello-mono-repo

This file is named by `[agent] notes` in `skill-manager-repo.toml`. `skt status`
does not print it; it prints the path, and you read it when you need more than
the status lines.

- **What is here.** `cli/` is the built source (a small Python CLI). `skills/`
  and `plugins/` hold the member units. `workflows/` is a moon project whose
  tasks are this repository's workflows. `fixtures/not-a-member/` holds a
  `SKILL.md` and is NOT a member: nothing in `members` lists it.
- **Build.** `skt moon run cli:build`. moon skips the task when its inputs have
  not changed and restores the output from the shared store.
- **Add a workflow.** Add a task to `workflows/moon.yml` and run it with
  `skt moon run workflows:<task>`. There is no other registry of workflows.
- **Cache.** `cli/build` is declared as a cache directory (`[[cache.dir]]`), so
  it is never copied into a worktree home.
- **Publish.** An edit across `cli/` and the units goes out as one commit:
  `skill-manager repo publish hello-mono-repo --ticket <id> --dry-run` first.
