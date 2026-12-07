# MRC-1 evidence

## Baseline: `scripts/model_currency.py` at the epic base

Read on 2026-12-07 at `fd7d5ef4` (epic tip). `specs/program_model` and `src/`
are byte-identical to the epic base `15476a04`
(`git diff --quiet 15476a04 HEAD -- specs/program_model src`), and the model
had not been changed. This supersedes the hand-read table in
`../../baseline/README.md`.

| Clause | Reading | Hand reading at kickoff |
| --- | --- | --- |
| (a) modules declared | 1 of 10 | 1 of 10 |
| (b) removed behaviour | 4 actions, 5 variables | 4 actions, 3 variables |
| (c) families with no catalog entry | 6 of 28 (23 of 79 command paths) | 6 |
| (d) configurations declared | 0 of 99 | not measured |
| (d) TLC, observed | 22 pass, 76 violation, 0 error, 1 timeout | not run |
| (d) `specs/program_model/tests` | 11 passed | 11 passed |

- (b) counts five variables, not three: `cli_registry_url_configured` and the
  four `server_*`. `server_registry_units` is also read by install and sync.
- (d) no configuration carried an expectation, so none could be "as
  declared". The 76 violations are 69 `_regression` configurations, 2
  `_finding_` and 5 reach probes (run without `-continue`, so each shows one
  violation). The 22 passes are 14 healthy configurations and 8 guard or
  negative-result ones.
- The timeout is `MC_program_promotion.cfg`: no verdict in 1800 s, 1,560,646
  distinct states found and the queue still growing.

Files: `baseline-reading.json` is the reading. It is assembled from two runs
at the same commit, named in its `provenance` key: `baseline-first-run.*` (all
99, 30 minutes) and `baseline-rerun.*` (98, fixed harness). The first run
reported one `error`, `External_regression_blindadoption.cfg`, which was the
harness: TLC runs sharing `java.io.tmpdir` race on the unpacked standard
modules. It also missed `sandbox status` (brace-less `subcommands =`), which
is why it shows 22 of 78 paths.

Commands:

```
python3 scripts/model_currency.py --timeout 1800 --jobs 4 --json results/epic-monorepo-cache/tickets/MRC-1/baseline-reading.json
python3 scripts/model_currency.py --only '^(?!MC_program_promotion)' --jobs 4 --json results/epic-monorepo-cache/tickets/MRC-1/baseline-rerun.json
```

## After: the desired model

`specs/desired_program_model` on this branch (13 modules: the ten plus the
three mono-repo slices that arrived on the epic branch).

| Clause | Baseline (`specs/program_model`) | After (`specs/desired_program_model`) |
| --- | --- | --- |
| (a) modules declared | 1 of 10 | 13 of 13 |
| (b) removed behaviour | 4 actions, 5 variables | 0 actions, 0 variables |
| (c) families with no catalog entry | 6 of 28 (23 of 79 paths) | 0 of 28 (0 of 79 paths) |
| (d) configurations declared | 0 of 99 | 118 of 118 |
| (d) TLC as declared | 0 of 99 | 117 of 118 |
| (d) tests | 11 passed | 11 passed (see below) |

The one configuration not as declared is `MC_program_promotion.cfg`: declared
`pass`, no verdict in 1500 s (1,243,848 distinct states, no violation found).
It gave no verdict at the base either. DEF-MRC1-001.

`after-reading.json` is assembled from two runs, named in its `provenance` key.

```
python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check     # exit 0
python3 scripts/model_currency.py --model-dir specs/desired_program_model --only '^(?!MC_program_promotion)' --jobs 4   # 117 of 117, three times
python3 scripts/model_currency.py --model-dir specs/desired_program_model --only '^MC_program_promotion' --timeout 1500 # timeout
bash specs/desired_program_model/run_tlc.sh SkillManager.tla MC.cfg    # 16 states generated, 1 distinct, no error
uv run --with pytest pytest specs/program_model/tests specs/current/tests -q    # 23 passed
uv run .github/scripts/check_yaml.py --quiet                                    # 0 findings
```

The desired directory has no `tests/`. `specs/program_model/tests` was run
against it from a scratch copy with `ROOT` and `MODEL` rewritten to this
worktree and `specs/desired_program_model`: 11 passed. `jbang RunTests.java`
was not run: no Java changed.
