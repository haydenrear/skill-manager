# MRC-10 evidence

Ticket MRC-10 (#473) of epic `monorepo-cache` (#463), branch
`feature/mrc-10-mono-repo-checkout`, read after merging
`origin/epic/monorepo-cache` twice: at `5b69f484` (merge commit `f35c4c00`,
which brought MRC-8) and, after the tip moved, at `e5845e66` (merge commit
`3559ec97`, which brought MRC-7). Every file here was read on `3559ec97`,
with MRC-5, MRC-6, MRC-7 and MRC-8 in the tree.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported) | ALL PASSED: 185 suites, 1907 cases, 0 failed, exit 0. New: `MonoRepoManifestTest` 8, `MonoRepoInstallTest` 20 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 0 of 30 families, 0 of 89 command paths; exit 0 |
| `model-currency-counts-accepted-model.txt` | `python3 scripts/model_currency.py --counts` (the accepted model, `specs/program_model`) | clause (c): 8 of 30; it was 7 of 29 before this ticket |

One path in `unit-suite.txt` that held the operator's home directory is
written `$HOME`. Nothing else in the file was changed.

## Local signals against the expected effect

- **GOAL-one-repo-one-commit, `jbang RunTests.java`**: moved as expected, as
  far as a unit suite reads it. `MonoRepoInstallTest` pins one checkout under
  `repos/`, one record per member naming repository and path, no error record
  and no NEEDS_GIT_MIGRATION, qualified and bare name resolution, the refusal
  of a member's sync, both layouts (project-is-the-mono-repo; root primary and
  child worktree, link, private clone, none), `home clone` for each `repos`
  mode, and `repo show --json`. The mono-repo graph's install, load, repo-show,
  collision and worktree-home nodes exist; none has been executed, so the
  goal's metric (the graph green) has no reading from this ticket.
- **GOAL-model-is-current, `python3 scripts/model_currency.py --counts`**: on
  the desired model clause (c) stays 0 with the `repo` family counted (29 to
  30 families; 89 command paths with MRC-7's three counted). On the accepted model the bare command
  reads 8 of 30, one more than before, because `specs/program_model` does not
  hold the family until the epic agent promotes the desired model.

## Not run here

No test graph, no TLC and no spec-unit command (`validation.when: step`). The
seven nodes of the new `mono-repo` graph were compiled with `jbang build` and
have not been executed. The same command sequence was run by hand through the
CLI against scratch homes while writing them; that was a smoke check and
nothing of it is kept here.
