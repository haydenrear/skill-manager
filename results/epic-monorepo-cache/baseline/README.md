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
