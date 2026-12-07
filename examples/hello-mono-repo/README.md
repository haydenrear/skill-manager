# hello-mono-repo

The example mono-repo: one repository holding a small built CLI (`cli/`), one
skill (`skills/hello-mono-skill`) and one plugin with a contained skill
(`plugins/hello-mono-plugin`). `skill-manager-repo.toml` at the root is what
makes it one.

It is a directory of the skill-manager repository, not a repository of its
own, and a mono-repo is installed from a git repository. To try it, copy it
out and commit it:

```
cp -R examples/hello-mono-repo /tmp/hello-mono-repo
git -C /tmp/hello-mono-repo init -q && git -C /tmp/hello-mono-repo add -A
git -C /tmp/hello-mono-repo commit -qm "hello-mono-repo"
skill-manager install file:/tmp/hello-mono-repo --yes
skill-manager repo show hello-mono-repo
skill-manager list
```

## Building

The repository is a moon workspace (`.moon/workspace.yml`) with two projects:
`cli`, whose `build` task copies the package into `cli/build/` and writes a
launcher, and `workflows`, whose `smoke` task runs the built CLI.
`skill-manager-repo.toml` pins the moon version in `[build]`.

```
skill-manager repo provision hello-mono-repo    # installs the pinned moon into this home (npm)
skill-manager repo show hello-mono-repo         # the targets, and what moon last said about each
cd "$SKILL_MANAGER_HOME/repos/hello-mono-repo"
skt moon run cli:build                          # builds; a second run restores from the store
skt moon run workflows:smoke
```

Clone the home (`skill-manager home clone`), provision there, and run
`cli:build` again: the second home's checkout is a git worktree, and moon
restores `cli/build/` from the first one's store without running the script.
Set `HELLO_MONO_BUILD_LOG` to a file to see it: the script appends a line per
real run.

`fixtures/not-a-member/` holds a `SKILL.md` on purpose. No member pattern
lists it, so it is not a member: membership is listed, never searched for.
