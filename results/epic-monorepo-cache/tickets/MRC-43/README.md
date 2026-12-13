# MRC-43 evidence

Step-2 review §3 C1-C8 (`results/epic-monorepo-cache/review/step-2/review.md`).

- **Java client:** this repository, branch `feature/mrc-43-client-faithful`, from `7bc786fe`.
- **skt:** haydenrear/tla-spec-dev-plugin#322, branch `feature/mrc-43-client-faithful`, from plugin
  `origin/epic/monorepo-cache` (4c4fe16d).

In both repositories the tests were committed before the fix:

| repo | tests commit | fix commit |
| --- | --- | --- |
| skill-manager | f52b5710 | a4a0d98f |
| plugin | 443350c7 | e4ad94bc |

## Files

- `red-before-java.txt`: `WtaFaithfulTest` (13 cases) run against the unfixed `src/main` (7bc786fe). All 13 fail.
- `red-before-plugin.txt`: the final `test_wta.py` run against the unfixed `skills/skt/src` (4c4fe16d). 20 fail, 22 pass.
- `repository-unit.txt`: `jbang RunTests.java` (summary) and the plugin's
  `uv run --project skills/skt pytest skills/skt/tests -q`.
- `plugin-pytest.txt`: tail of the plugin run, 749 passed and 3 skipped. The baseline at 4c4fe16d, taken in this
  worktree before any change, was 728 passed and 3 skipped. The +21 are new MRC-43 cases in `test_wta.py`.
- `local-signal.txt`: the goal's local signals.
- `c3-session-start.jsonl`: C3 timings, before and after, on a scratch home (see below).
- `build_home.py`, `time_status.py`: the scripts that build the scratch home and time it.
- `status-example.txt`: the `worktrees` lines of `skt status` on that scratch home, after the fix.
- `close-out.txt`: the output of `skill-manager home close-out --home <worktree>/.skill-manager --into <project>/.skill-manager`.

## C3: session-start cost

`python3 build_home.py <scratch> 60 30 50000` builds a scratch project whose home has 60 git units and 50,000
files under `cache/`. The project has 30 worktrees, and 10 of them are detached with a commit nowhere else. It
was built under the private scratch directory, never `~/.skill-manager` or the project home. The home is pinned
to a fake checkout whose `wta/` links to this worktree's `wta/`.

| run | `status.collect` wall time | detached-with-work found | the home's close-out |
| --- | --- | --- | --- |
| before (4c4fe16d) | 19.53 / 19.41 / 20.13 s | 10 | lost to the 15 s per-call timeout |
| after, default budget 8 s | 8.21 / 8.20 / 8.21 s | 10 | named: not answered within the budget |
| `SKT_STATUS_WTA=off` | 0.19 s | n/a | n/a |

Run alone, the home's `close-out --check` takes 23-30 s, `list` takes 0.5 s, and one detached check takes
0.3-0.7 s. The home's close-out is engine cost; it is recorded in `deferred/MRC-43.yaml` as DEF-MRC43-001.
