# MRC-33 evidence

Product work is in the tla-spec-dev plugin: haydenrear/tla-spec-dev-plugin#321,
branch `feature/mrc-33-skt-wta` (commit 24de53b7) from plugin `origin/epic/monorepo-cache` (9d523995).

- `repository-unit.txt`: `uv run --project skills/skt pytest skills/skt/tests -q` in the plugin checkout.
  728 passed, 3 skipped. Clean baseline (same command on a `git archive` of 9d523995): 707 passed, 3 skipped,
  0 failed. The +21 are `skills/skt/tests/test_wta.py`. No pre-existing skt failure appeared: the one skt test in
  DEF-MRC29-001 (`test_check_build_stamp.py::test_one_home_two_builds_two_verdicts`) passed in all three runs here.
- `local-signal.txt`: `uv run --project skills/skt pytest skills/skt/tests -q -k wta` (the plan's
  `uv run pytest skills/skt/tests -q -k wta` needs `--project skills/skt`: the plugin root has no pyproject).
  21 passed. Expected effect "agent sees case id + remedy in skt": moved as expected (skt status and
  `skt wta explain` print case id and remedy; before this ticket skt printed no wta case anywhere).
- `explain-example.txt`: `skt wta explain WTA-WT-LOCKED` against the real wta of this worktree.
- `status-example.txt`: the `worktrees` lines of `skt status` for a scratch project with a locked and a moved
  worktree, against the real wta.
- `close-out.txt`: `skill-manager home close-out --home <worktree>/.skill-manager --into <project>/.skill-manager`
  (read-only). Exit 1: `would-update plugin:tla-spec-dev`, which is the plugin branch this ticket carries.
  Not forced and not synced.
