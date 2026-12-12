# wta property harness (MRC-28)

A Hypothesis `RuleBasedStateMachine` over real git and real skill-manager homes in a
scratch directory. It measures **NoSilentLoss** for any product behind the adapter
interface (`wta/tests/adapters/base.py`); MRC-28 measures today's commands
(`adapters/today.py`), MRC-30 adds the engine adapter.

| file | what |
| --- | --- |
| `sandbox.py` | the scratch root, `RealHomeGuard`, the CLI build of this worktree, a stub gateway |
| `world.py` | topologies (fixtures built once, restored per example) and the operator's git/filesystem actions |
| `oracle.py` | reachability before/after an operation (MRC-27's definition: named -> reflog-only is LOST) |
| `judge.py` | each loss -> a catalog case and, where it is one, the MAN3 path; trigger states for coverage |
| `machine.py` | the rules: operator actions plus one `product_<adapter>` rule per adapter; arguments drawn from one uniform `Random` per example |
| `harness.py` | explore at the budget, shrink each (adapter, case) class, write the report |
| `test_baseline.py` | the baseline run (marked `baseline`, skipped unless `WTA_PBT` is set); ~2 h at the defaults |
| `test_engine_properties.py` | MRC-30: the same machine over the ENGINE adapters (`adapters/wta_engine.py`); asserts 0 violations and 0 unmapped refusals. Run alone: `WTA_PBT=engine uv run --project wta pytest wta/tests/properties/test_engine_properties.py -q -s` |
| `test_engine_traces.py` | MRC-30: the MAN3 end states of `test_mrc27_traces.py`, ended by the engine's verb: no loss, and the case named |
| `test_mrc27_traces.py` | sensitivity check: MRC-27's six traces spelled in the machine's vocabulary must be judged as their MAN3 path (not counted as found) |
| `../adapters/refusals.py` | THE table from today's refusal text to case ids |

## Commands

Default suite (fast; the baseline is skipped):

```
uv run --project wta pytest wta/tests -q
```

The full baseline (slow; writes `results/epic-monorepo-cache/baseline/wta-pbt/`):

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
| `WTA_PBT_OUT` | `results/epic-monorepo-cache/baseline/wta-pbt` | report directory |
| `WTA_PBT_KEEP` | unset | keep the scratch root |

Needs `jbang` (it builds `SkillManager.java` from this worktree) and the worktree home's
plugin copy of skt (`.skill-manager/plugins/tla-spec-dev/skills/skt`, copied into scratch).

## Isolation

Every subprocess goes through `Sandbox.run`, whose environment is built from scratch paths
only (HOME, CLAUDE_HOME, CLAUDE_CONFIG_DIR, CODEX_HOME, GEMINI_HOME, SKILL_MANAGER_HOME,
SKT_ROOT_HOME, the shared store, the log dir, GIT_CONFIG_GLOBAL; PATH is the scratch `bin`
plus the system directories, so no `claude`/`codex` CLI is reachable). `RealHomeGuard`
aborts the harness when any of them, or the working directory, resolves outside the
scratch root, or when the scratch root is the operator's home, above it or inside an agent
directory. The gateway is a stub on an ephemeral port. The scratch root is a system temp
directory, removed at the end.
