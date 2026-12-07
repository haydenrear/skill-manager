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
  declared". The 76 violations are the 71 `_regression` configurations that
  fail, 2 `_finding_`, and 3 reach probes run without `-continue`. The 22
  passes include 7 guard and negative-result configurations.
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
