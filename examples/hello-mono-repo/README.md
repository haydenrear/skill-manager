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

`fixtures/not-a-member/` holds a `SKILL.md` on purpose. No member pattern
lists it, so it is not a member: membership is listed, never searched for.
