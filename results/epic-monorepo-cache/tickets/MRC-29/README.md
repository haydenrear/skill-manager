# MRC-29 evidence

- `sweeps.txt`: the three `agentic-cache` sweeps (all `graphs_executed=1 graphs_passed=1`) on a dedicated volume.
- `close-out.txt`: `skill-manager home close-out --home <worktree>/.skill-manager --into <project>/.skill-manager`.
- Local signal (`python3 test_graph/run-graphs.py --only agentic-cache`, both goals' expected_effect "none — baseline"):
  green x3; `summary.worktree_{a,b}_units` = 4 copied / 0 own object stores / 3,141 apparent bytes / 0 private bytes.
  Readings: `results/epic-monorepo-cache/baseline/wta/run-{1,2,3}/`.
- tla-spec-dev build-cost readings: `results/epic-monorepo-cache/baseline/moon/run-{1,2}/`.
