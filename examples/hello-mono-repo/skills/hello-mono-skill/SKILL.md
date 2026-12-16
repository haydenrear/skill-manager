---
name: hello-mono-skill
description: Example skill that is a member of the hello-mono-repo mono-repo. Use as a template for a skill that documents code living in the same repository.
---

# hello-mono-skill

A member of the `hello-mono-repo` mono-repo. Its identity in a home is
`hello-mono-repo/hello-mono-skill`, and it is loaded from inside the
repository's one checkout: it is not copied into `skills/`.

The code it is about is in the same repository, at `cli/`. Run
`skill-manager repo show hello-mono-repo` for the checkout path, and read
`cli/hello_mono/__main__.py` there.
