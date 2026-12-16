import os, sys, time, json
src, project, label = sys.argv[1], sys.argv[2], sys.argv[3]
sys.path.insert(0, src)
for k in ("SKILL_MANAGER_HOME", "SKILL_MANAGER_CLI", "SKT_WTA"): os.environ.pop(k, None)
os.environ["SKT_ROOT_HOME"] = os.path.join(os.path.dirname(project), "fake-root", ".skill-manager")
from skt import status, wta
from pathlib import Path
home = Path(project) / ".skill-manager"
t = time.monotonic(); block = wta.risky_worktrees(home); w = time.monotonic() - t
t = time.monotonic(); rep = status.collect(Path(project)); full = time.monotonic() - t
b = rep["worktrees"]
print(json.dumps({"label": label, "risky_worktrees_s": round(w, 2), "status_collect_s": round(full, 2),
                  "items": len(b["items"]), "error_cases": len(b.get("error_cases") or []), "error": b["error"]}))
