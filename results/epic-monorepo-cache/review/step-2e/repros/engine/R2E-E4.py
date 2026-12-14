"""Run by R2E-E4.sh inside the engine's venv. Drives `wta release` in-process and, at the step
boundary between its worktree step and its store step (the engine's own hook, as the G-tests do),
lets a user add a worktree of the store with plain git."""
import json, subprocess, sys
from pathlib import Path
from wta import plan
from wta.cli import as_json

store, other_wt, argv = sys.argv[1], sys.argv[2], sys.argv[3:]
real = plan._before_step
def before(i, step):
    if step["op"] == "store":
        subprocess.run(["git", "--git-dir", store, "worktree", "add", "-q", "--detach", other_wt, "refs/remotes/origin/main"], check=True)
        print("between steps: added", other_wt, "as worktrees/" + Path(other_wt).name, file=sys.stderr)
    real(i, step)
plan._before_step = before
doc = as_json(argv)
print(json.dumps({"outcome": doc["outcome"], "cases": [c["id"] for c in doc["cases"]],
                  "deleted_stores": doc["result"].get("deleted", {}).get("stores")}))
