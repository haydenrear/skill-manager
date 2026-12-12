# monorepo-cache: kickoff baseline

Read on `epic/monorepo-cache` at its base, `15476a04f8f21a3cb732765665cba4e4b0ed200b`
(main), 2026-12-01, before any ticket landed.

## GOAL-one-repo-one-commit

No `mono-repo` graph is registered in `test_graph/build.gradle.kts`. Read from
source, not run: a coordinate carries a URL and a ref and no path
(`model/Coord.java`); a unit found below a repository root is copied without its
`.git` and recorded `LOCAL_DIR` (`effects/SourceProvenanceRecorder.java`), which
carries `NEEDS_GIT_MIGRATION` and cannot be synced or published (#333).

## GOAL-worktree-home-costs-less

Clause (a) is **unmeasured**: MRC-3 builds the harness and commits its reading
at this base. Kickoff observations, not comparable with that reading:

| Observation | Value | How |
| --- | --- | --- |
| Free space before creating the epic worktree and home | 38,813,700 KiB | `df -k` |
| Free space after (`skt ticket new`, nothing built) | 38,357,480 KiB | `df -k` |
| Delta | 456,220 KiB (about 446 MiB) | one run, includes the checkout |
| `cache/` in the project home | 1.8 G, three 630 M deploy-helm skill-script environments | `du`, overstates shared blocks elsewhere but `cache/` is never cloned |
| `cache/` in the root home | 3.4 G, the same three plus two others | `du` |

## GOAL-model-is-current

| Clause | Reading | How |
| --- | --- | --- |
| (a) modules named by `spec_manifest.yaml` | 1 of 10 | `model.module_files` lists `SkillManager.tla`; `ls specs/program_model/*.tla` is 10 |
| (b) removed behaviour still modelled | 4 actions (`ServerAuthenticate`, `ServerPublishTarball`, `ServerSearch`, `ConfigureRegistry`), 3 variables; 12 matching lines in `SkillManager.tla` | grep |
| (c) command families with no catalog entry | 6: `artifacts`, `build`, `exec`, `home`, `sandbox`, `gateway attach`/`detach` | read by hand against `src/` |
| (d) `specs/program_model/tests` | 11 passed | `uv run --with pytest pytest specs/program_model/tests -q` |
| (d) the 99 TLC configurations | **not run** | MRC-1's `scripts/model_currency.py` measures them at this base |

(a)-(c) were read by hand. MRC-1's harness re-measures all four at this base
before it changes the model, and that reading supersedes this table.

## Revision 2 readings (2026-12-03, read from files, not from a harness)

Session hooks (GOAL-one-hook-per-session; MRC-4 re-measures with the session-hooks graph):

- A session in the main checkout merges two enablements of `tla-spec-dev`: user
  scope (`tla-spec-dev@skill-manager`, the root home's marketplace) and project
  scope (`tla-spec-dev@skill-manager-fd6e57d4`, the project home's). Each copy's
  `hooks/hooks.json` registers SessionStart and PostToolUse, so both fire at
  least twice.
- Stale enablements naming a plugin no marketplace lists: `skt@skill-manager`
  (user scope) and `skt@skill-manager-fd6e57d4` (project scope). Codex carries
  further entries (#460).
- Plugin copies on this machine: 6 of `tla-spec-dev` 0.1.0 (root, a `pr-160`
  worktree of it, project home, two worktree homes, the agent's plugin cache)
  and 4 standalone `skt` cache copies (0.3.1 twice, 0.5.0, 0.6.0).
- The hook resolves `skt` from `$SKILL_MANAGER_HOME/bin/cli`, then PATH, then
  its own plugin root. With the variable unset, PATH gives the root home's.

What `skt ticket new` does (GOAL-worktree-home-costs-less clause (c); unmeasured):
`git worktree add`, then `home clone`, `home policy live`, `home describe
--write`, `home drift --record`, `sync --skip-mcp`, `home refresh-plugins`,
`exec --print-env`, then the project's `[worktree] provision` hook. The clone
copies everything except `cache`, `tmp`, `logs`, `venvs`, `tools`, `npm`
(clonefile on APFS) and the sync re-provisions those from `cli-lock.toml`.
There is no profile mechanism; `--lazy-artifacts` is the only existing knob.

## Revision 8 baselines (MRC-29, #518, 2026-12-12)

- GOAL-child-home-shares-units: `wta/README.md`. Per child home of the
  `agentic-cache` fixture: 4 unit trees copied, 0 own object stores, 3,141
  apparent bytes, 0 probe-private bytes, identical in three runs.
- GOAL-moon-cache-savings: `moon/README.md`. tla-spec-dev build+test in a
  fresh home, no moon: cold ~30 to 32 min and ~805 MiB; warm (second home,
  tool caches filled) ~29 to 31 min and ~104 MiB.
