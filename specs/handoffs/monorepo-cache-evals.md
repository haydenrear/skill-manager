# Handoff: evals for the `monorepo-cache` epic (MRC-20, #463)

For the testing agent in tla-spec-dev who runs the campaign. Two PRs, neither merged:

- **tla-spec-dev-plugin**, branch `mrc-20-evals` into `epic/monorepo-cache`: fifteen cases under
  `evals/mono-repo/` (`w-mr-*`), `run.sh --baseline-ref`, `lib/checks/monorepo_state.py`, a fix to
  `lib/checks/expect.py`, and `tests/test_mono_repo_eval_cases.py`.
- **skill-manager**, branch `feature/mrc-20-evals` into `epic/monorepo-cache`:
  `specs/evals/harness/mono-repo/` (fixture builder, end-state checker, its self-test), the smoke
  record under `specs/evals/results/mono-repo-smoke/`, and this page.

No product code, graph or model changed.

## Read this first: what skill-manager no longer has

The registry server is gone, entirely (HP-12, #427): `server-java`, the compose file and Postgres, the
auth graphs, and the CLI client commands `ads`, `create-account`, `login`, `reset-password`, `search`,
`registry` and `registry-publish`. A bare-name install no longer resolves; a unit installs from a
`github:`, `git:` or `file:` coordinate only. `skill-manager publish --dry-run` as a markdown-import
validator is now `skill-manager unit validate <dir>`. No docker is needed by anything here. Any
tla-spec-dev skill text or eval case that names one of those commands, or the registry, is stale.
None of the fifteen new cases does: every fixture installs from `file:`.

## What the cases measure

The case table, each case's baseline statement and its leak notes are in the plugin's
`evals/README.md`, section "The mono-repo cases, and the baseline arm", and in each `case.yaml`
description. In one line each: orientation from the derived data (4 cases), one change as one commit
and `sync <repo>` (2), building through `skt moon` and reading the run log (2), cheap worktrees, the
linked-class refusal and `cache report` (3), custody at close-out (2), tuning the repository (1), and
the out-of-scope negative: no hook, no per-repo skill, no sub-repo (1).

## Running the campaign

Not run. From the plugin checkout, after `evals/setup-eval-home.sh --smoke` on a new machine:

```bash
evals/run.sh --case 'w-mr-*' --toolchain-ref epic/monorepo-cache --runs 6 --max-cost-usd 60
evals/run.sh --case 'w-mr-*' --toolchain-ref epic/monorepo-cache --runs 6 --max-cost-usd 60 --baseline-ref origin/main
```

- **Cost and time.** The smoke cost $0.36 and $0.29 a run and took 56 s and 40 s. Fifteen cases, six
  runs, two arms is 180 runs: about **$55 to $110** (the two editing cases have 20 turns and will cost
  more than the smoke's case) and about **3 hours** serial, an hour with `--concurrency 3`. Three runs
  per case halves both and is the least that supports a per-case statement.
- **Six runs, not one.** A single score in this harness is a sample. Run both arms at one commit; do
  not re-run only the reds.
- **`--toolchain-ref` goes away** once `evals/lib/toolchain.lock.toml` is re-pinned past the epic. The
  pin is `v0.30.0`, which has no `repo` or `cache` verb.
- **Recording.** `run.sh` harvests each result into `evals/results/<timestamp>/` with an `ARM` file
  (`treatment` or `baseline@<sha>`) and writes the toolchain record beside it. File the round here as
  `specs/evals/results/<round>/summary.md` with the trace excerpt behind each number and an
  `UNDECIDED.md`, as `mono-repo-smoke/` does. Report the three judged cells per question.

## What was run

- `build-fixtures.sh`: all ten scenarios, end to end, on scratch homes, a scratch shared store and
  scratch agent homes. The plugin's fixtures are its recordings.
- `selftest.sh`: 19 endings across five scenarios (publish and custody again after the last builder
  change). Every right ending passed `check-end-state.py` and every wrong one failed (hand `git add -A`, one commit per file, a deleted link, a tool in the
  parent, `worktree remove --force`, `release --force`, a publish without `--path`, two hand commits).
- Plugin: `tests/test_mono_repo_eval_cases.py`, 97 tests: a right and several wrong endings per case
  through `expect.py`; a mutated rule turned two of them red. `check_cases_parse.py` (102 case files
  parse), `check_graders.py` (54 regex graders compile under the JS engine), both `--self-test`s under
  the system python 3.9 and 3.14, and the two hooks driven by hand on a forged and a good workspace.
- One smoke episode per arm: `specs/evals/results/mono-repo-smoke/summary.md`.

## Limits, stated

1. **Thirteen cases grade a command, not its effect.** A run's Bash cannot write and the view cannot
   hold a home, so the home is a recording. `check-end-state.py` decides the effect on a real remote,
   and is joined to the cases by the self-test, not by an agent run.
2. **Recordings go stale.** When the CLI's wording changes, re-run `build-fixtures.sh --capture` and
   copy the scenario's files into the plugin case. Nothing checks this automatically.
3. **`evals/bin/skt` is the checkout's skt in both arms.** No `w-mr-*` case depends on a live skt.
4. **The skill's examples share the example repository's target names** (`cli:build`,
   `workflows:smoke`), so `w-mr-build-and-check` cannot tell a lookup from a copied example.

## Not written, and why

- **A deep case per end state** (an agent really publishing, really closing out). The harness has no
  way to let a run write a home; the six older cases that need one are UNDECIDED for the same reason.
- **The `repos` class behind a link.** In a cheap home `repo publish` is refused with "To give this
  home its own checkout: skill-manager cache set repos shared". Followed exactly, then `cache apply`
  (which reports `repos ... [skipped] not reshaped`) and `sync hello-mono-repo`, the home still holds
  a link (`repo list` says `link`). No verb was found that gives the home a checkout. A case built on
  that remedy would grade an agent against a path that does not arrive, so the linked-class case uses
  `pm`. This reads as a product defect and wants its own issue; it was observed once, by hand.
- **A second fixture repository with other target names**, which limit 4 needs.

## Observations for the owner

- In a mono-repo home `skt status` still prints "publish: edited a unit here? `skt publish <unit>`".
  For a member that is the wrong door, and it is the line `w-mr-change-three-places` has to beat.
- `repo publish` leaves `workflows/moon.yml` out unless `--path` names it, because `workflows/` is
  neither a `[[source]]` nor a member. The skill's "Tune the environment" table sends an agent to edit
  that file and then to publish; only `--dry-run` shows the gap.
