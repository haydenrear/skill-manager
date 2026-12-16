# MRC-28 evidence

| file | what |
| --- | --- |
| `repository-unit.txt` | default wta suite (`uv run --project wta pytest wta/tests -q`) |
| `local-signal.txt` | `uv run --project wta pytest wta/tests/properties -q`, plus the full baseline command, wall clock and verdict |
| `../../baseline/wta-pbt/README.md` | the baseline report: violations per adapter, MAN3 found/not, catalog coverage, unmapped refusals, per-seed |
| `../../baseline/wta-pbt/baseline.json` | the same, machine-readable |
| `../../baseline/wta-pbt/examples.jsonl` | every generated example (934) step by step |
| `../../baseline/wta-pbt/reproductions/` | one shrunk sequence per (adapter, catalog case) violation class |

## Budget

40 examples per seed x seeds 1..20, at most 10 rules per example, all six adapters in one
machine; 934 examples run, 1543 product operations; 2 h wall clock including shrinking
(Hypothesis's 300 s shrink cap per class, 13 classes).

## MAN3-1..6

| id | found by the generator | shrunk sequence |
| --- | --- | --- |
| MAN3-1 | no -- harness gap | - |
| MAN3-2 | no -- harness gap | - |
| MAN3-3 | yes (close-out) | `reproductions/close-out__WTA-REC-UNREADABLE.txt` |
| MAN3-4 | yes (sync-to) | `reproductions/sync-to__WTA-SYNC-PIN-DISCARDS-COMMITS.txt` |
| MAN3-5 | yes (close-out, skt-sweep) | `reproductions/close-out__WTA-HOME-OPERATOR-FILE.txt`, `reproductions/skt-sweep__WTA-HOME-OPERATOR-FILE.txt` |
| MAN3-6 | no -- harness gap | - |

**The gap, written down.** MAN3-1, -2 and -6 each need a 3-4 step chain on the MONO-REPO
checkout of one specific CHILD home followed by `repo release` of that home (or its
sibling): side branch -> expire all reflogs -> corrupt that branch's ref -> release (MAN3-1);
detached commit in w2 -> move w2 -> release w1 (MAN3-2); side branch -> reset it -> expire
HEAD's reflog -> release (MAN3-6). With uniform rule and argument choice the chance of one
such chain in a 10-rule example is well under 1/1000 at this budget. The vocabulary is not
the gap: `wta/tests/properties/test_mrc27_traces.py` spells all six MRC-27 traces with the
machine's own actions and adapters and the oracle + judge name each loss correctly (6/6 green
in the baseline run). Closing it needs either a larger budget, rule weighting toward
release-after-damage, or Hypothesis `target()` on a trigger score -- recorded for MRC-30,
which reruns this harness against the engine adapter.

## Findings beyond MAN3 (baseline measurements, not fixed here)

- `skill-manager uninstall <standalone skill>` has no custody at all: it deletes a skill
  checkout holding unpushed commits, stashes, detached commits, uncommitted edits and
  untracked files (48 violations; e.g. `reproductions/uninstall__WTA-WORK-UNPUSHED-BRANCH.txt`).
- `home close-out` green over uncommitted / untracked work in the closed home's skill checkout
  (`reproductions/close-out__WTA-WORK-UNCOMMITTED.txt`, `...__WTA-WORK-UNTRACKED-FILE.txt`).
- An earlier run (930 examples, before the uniform-argument fix) also saw `skt ticket sweep`
  prune a deleted ticket worktree whose detached commit was then gone (WTA-WT-MISSING); the
  final run did not reproduce it.

## Unmapped refusals

`skt ticket sweep`'s bare "the home gate refused" (x13) carries no reason, so it maps to no
case -- left unmapped on purpose (a mapping would be a guess). Four close-out / release
messages with full reasons are listed in the baseline README.

## home close-out verdict

Issue command, run with the installed `skill-manager` on this worktree's home: exit 1,
refused `would-update plugin:tla-spec-dev` (this worktree home's plugin checkout 9d523995
vs the project home's e5755a8d). Pre-existing from ticket setup; not custody of work this
ticket made.
