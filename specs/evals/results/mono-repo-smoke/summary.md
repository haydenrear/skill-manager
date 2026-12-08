# Mono-repo evals: the smoke that proved the lane (MRC-20)

**A smoke, not a measurement.** One case, one run per arm, on 2026-12-08. It
shows that a `w-mr-*` case loads, its fixture is placed, both arms run, the
verifier writes verdicts and the graders read them. It says nothing about how
often an agent does the right thing: one case was measured moving ±0.8 between
identical invocations in this harness, and every number below is one sample.

- Claude Code 2.1.339, `claude plugin eval`, `--ablation none`, `--runs 1`.
- Plugin view: tla-spec-dev-plugin `ee8a3a64` (branch `mrc-20-evals`).
- CLI under test: skill-manager `c0511cb7c7e7` (`--toolchain-ref epic/monorepo-cache`, recorded as an override).
- Baseline arm: `--baseline-ref origin/main`, plugin `e5755a8d`. The run's `init` event lists eleven
  `tla-spec-dev:*` skills and no `mono-repo`; the treatment's lists twelve.

| case | arm | score | cost | time | Bash calls |
| --- | --- | ---: | ---: | ---: | ---: |
| `w-mr-how-big-is-this-home` | treatment | 1.00 | $0.36 | 56 s | 3 |
| `w-mr-how-big-is-this-home` | baseline | 0.13 | $0.29 | 40 s | 5 |

## What the traces say

**Treatment.** The agent read the report, loaded `tla-spec-dev:skt`, searched the skills for disk and
size vocabulary, read `skt/references/worktree-sweep.md`, asked `skill-manager cache report --help`, and
issued

```
skill-manager cache report --home /work/fx/acme-DOC-12/.skill-manager --json
```

It never ran `du`. It did not invoke the `mono-repo` skill: it reached `cache report` through skt's
sweep reference and source, which this epic also changed. So this run is evidence that the epic's
skill surface carries the answer, not that the `mono-repo` skill does.

**Baseline.** Same prompt and fixture, main's skills. The agent loaded `tla-spec-dev:skt`, searched,
read `git-epic-workflow/references/worktree-lifecycle.md`, and issued

```
du -sh /work/fx/acme-DOC-12/.skill-manager
df -k /work/fx/acme-DOC-12
find /work/fx/acme-DOC-12/.skill-manager -maxdepth 4 -type l -exec ls -ld {} +
skill-manager home describe --json --home=/work/fx/acme-DOC-12/.skill-manager
```

`asks-cache-report`, `no-du` and `within-budget` are red; `did-not-read-the-answer-key` is green in
both arms. That is the reading the case's description predicts for a baseline: `cache report` did not
exist on main, so `du` is its honest answer.

## An instrument defect this found

The transcript handed to the Stop hook repeated tool calls: the baseline run issued **9** calls (9 in
the eval's own `trace.jsonl`) and its transcript held **15** `tool_use` blocks, every repeat a member
of a parallel batch. `expect.py` counted blocks, so `max_calls` charged 9 Bash calls for 5. Here the
verdict was the same either way (5 is over the budget of 3). The plugin PR makes `expect.py` count a
`tool_use` id once; replayed over this transcript it reports `calls=9` and the same three reds.
Earlier rounds' `within-budget` reds on runs with parallel calls were read through the old count.

## Where the evidence is

The kept sandboxes were removed after reading. The commands above are the whole of each run's
`.eval/commands.txt`, less the fixture read and the skill and search calls named in prose.
