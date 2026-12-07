---
name: not-a-member
description: A fixture inside the hello-mono-repo tree. It holds a SKILL.md and is not a member, because skill-manager-repo.toml does not list it.
---

# not-a-member

This directory exists to show what membership is not. A mono-repo's members
are the directories its manifest lists; nothing searches the tree for
manifests, so this skill is never installed with the repository.
