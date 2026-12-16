# wta property harness (MRC-28; attribution and isolation fixed by MRC-41)

A Hypothesis `RuleBasedStateMachine` over real git and real skill-manager homes in a
scratch directory. It measures **NoSilentLoss** for any product behind the adapter
interface (`wta/tests/adapters/base.py`); MRC-28 measures today's commands
(`adapters/today.py`).

**The engine has its own harness since MRC-49** (`announce.py`): wta no longer judges whether
work is saved, so NoSilentLoss is not its property. Its oracle is announce-then-delete's
G1-G6 (deleted within announced, tips included; other homes untouched; a store deleted only
when empty; a second run is STORE-BUSY; a killed act finishes on a re-run; store creation
never removes a store). MRC-49 retired the engine adapter and its property tests (see the
ticket's evidence, `results/epic-monorepo-cache/tickets/MRC-49/README.md`).

| file | what |
| --- | --- |
| `sandbox.py` | the scratch root, `RealHomeGuard`, the CLI build of this worktree, a stub gateway |
| `world.py` | topologies (fixtures built once, restored per example) and the operator's git/filesystem actions |
| `oracle.py` | reachability before/after an operation (MRC-27's definition: named -> reflog-only is LOST), judged per repository |
| `judge.py` | each loss -> a catalog case by its cause (holder in the repo it was lost from, and the operation's mechanism) and, where it is one, the MAN3 path; trigger states in what the operation acts on |
| `machine.py` | one rule, `act`: each step draws an operator action or a product operation from an explicit weight table with its own uniform `Random`; examples that ran no product operation are rejected |
| `harness.py` | explore at the budget, shrink each (adapter, case) class, write the report |
| `test_baseline.py` | the baseline run (marked `baseline`, skipped unless `WTA_PBT` is set); ~2 h at the defaults |
| `announce.py` | MRC-49: the engine's harness -- a seeded random machine over real git and the real engine, agent actions between announce and act and between act steps (the engine's step hook), second runs, kills, a create race; the G1-G6 oracle from disk snapshots; coverage per guarantee. MRC-53: nested homes (in a home, inside a checkout, behind an unreadable directory; on a store outside, a store inside the parent, or a skill-manager layout) and unreadable directories, each nested home's only file checked after every engine step |
| `test_announce_properties.py` | MRC-49: a 2-example smoke always; the full run with `WTA_PBT=announce` (20 seeds x 40 examples, writes `results/epic-monorepo-cache/tickets/MRC-49/property-run/`) |
| `test_mrc27_traces.py` | sensitivity check: MRC-27's six traces spelled in the machine's vocabulary must be judged as their MAN3 path (not counted as found) |
| `../adapters/refusals.py` | THE table from today's refusal text to case ids |

## Commands

Default suite (fast; the baseline is skipped):

```
uv run --project wta pytest wta/tests -q
```

The full baseline (slow; writes `results/epic-monorepo-cache/baseline/wta-pbt/mrc-41/`; MRC-28's
baseline, measured with the harness before these fixes, stays at `.../wta-pbt/` beside it):

```
WTA_PBT=baseline uv run --project wta pytest wta/tests/properties -q -s -m baseline
```

Knobs (defaults are the committed baseline's):

| variable | default | meaning |
| --- | --- | --- |
| `WTA_PBT_EXAMPLES` | 40 | examples per seed (explore phase) |
| `WTA_PBT_SEEDS` | `1,...,20` | Hypothesis seeds |
| `WTA_PBT_STEPS` | 10 | rules per example at most |
| `WTA_PBT_SHRINK` | 1 | 0 skips shrinking |
| `WTA_PBT_OUT` | `results/epic-monorepo-cache/baseline/wta-pbt/mrc-41` | report directory |
| `WTA_PBT_KEEP` | unset | keep the scratch root |

Needs `jbang` (it builds `SkillManager.java` from this worktree) and the worktree home's
plugin copy of skt (`.skill-manager/plugins/tla-spec-dev/skills/skt`, copied into scratch).

## Isolation

Every subprocess goes through `Sandbox.run`, whose environment is built from scratch paths
only (HOME, CLAUDE_HOME, CLAUDE_CONFIG_DIR, CODEX_HOME, GEMINI_HOME, SKILL_MANAGER_HOME,
SKT_ROOT_HOME, the shared store, the log dir, GIT_CONFIG_GLOBAL; PATH is the scratch `bin`
plus the system directories, so no `claude`/`codex` CLI is reachable). `RealHomeGuard`
aborts the harness when any of them, or the working directory, resolves outside the
scratch root, or when the scratch root is the operator's home, above it, or inside any home
(an agent directory or a `.skill-manager` anywhere, or a directory that is a skill-manager
home). The gateway is a stub on an ephemeral port. The scratch root is a system temp
directory, removed at the end.

The JVM. On macOS the JVM ignores `$HOME` and takes `user.home` from the directory service,
so a scratch `HOME` alone left `AgentHomes.operatorHome()` at the real home (review H3).
Every skill-manager JVM now starts with `-Duser.home=<scratch>/fakehome`,
`-Djava.io.tmpdir=<scratch>/tmp` and the product's `RealHomeGuard` armed
(`-Dskill-manager.test.home-guard=<scratch>`); `RealHomeGuard.check_argv` refuses to start
one without them, and `Sandbox.verify_jvm` asks the JVM what it resolved before the first
run. Note: with `user.home` and `HOME` both redirected, the product guard's own notion of
"the real home" is the scratch home, so it cannot trip; the enforcing checks are the
harness's (`check_argv`, `verify_jvm`). `jbang build`/`jbang info` run in the scratch
environment with only `JBANG_DIR`, `JBANG_REPO` and `JAVA_HOME` passed through, and those
are refused inside any home.

## Attribution (MRC-41)

A loss is judged per repository: a commit named in repository R must stay named in R, be in
a published remote, or have gained a name elsewhere during the operation; a copy another
clone already had does not count. It is tagged by cause, in this order: every name a
damaged ref -> REF-UNREADABLE; every readable name a stale worktree registration's HEAD ->
WT-MOVED/WT-MISSING; the operation read the target home's corrupt record of this mono-repo
-> REC-UNREADABLE; sync --to moved the target checkout's HEAD -> SYNC-PIN; then by holder
(reflog only, branch, detached HEAD, stash). A MAN3 path needs its mechanism too (MAN3-3 and
-5: removed on a green verdict; MAN3-4: the recorded baseline was unpublished and carried
the commit; MAN3-2: another home's registration). `examples.jsonl` stores every operation's
losses with their holders and repository, so each attribution can be audited.

Coverage counts a case as reached only when an operation refused with it or lost work under
it; a trigger state present in what an operation acted on is reported separately.
