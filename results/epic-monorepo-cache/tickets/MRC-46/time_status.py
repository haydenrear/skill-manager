"""DEF-MRC43-001 for MRC-46: time skt status's offline check on MRC-43's fixture home.

    python3 results/epic-monorepo-cache/tickets/MRC-43/build_home.py <scratch> 60 30 50000
    python3 results/epic-monorepo-cache/tickets/MRC-46/time_status.py <plugin>/skills/skt/src <scratch>/project <wta> <label>

Runs against the SCRATCH project only. SKT_WTA names the wta under test (the
fixture home has no CLI pin); every other home variable is cleared. Prints one
JSON line: the wall time of skt.wta.risky_worktrees (every wta call status
makes, one shared budget) and of status.collect, the budget, and how many items
and error cases came back, by case id.
"""
import json
import os
import sys
import time
from collections import Counter
from pathlib import Path

src, project, wta_dir, label = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
sys.path.insert(0, src)
for k in ("SKILL_MANAGER_HOME", "SKILL_MANAGER_CLI"):
    os.environ.pop(k, None)
os.environ["SKT_WTA"] = wta_dir
os.environ["SKT_ROOT_HOME"] = os.path.join(os.path.dirname(project), "fake-root", ".skill-manager")
from skt import status, wta  # noqa: E402

home = Path(project) / ".skill-manager"
t = time.monotonic()
block = wta.risky_worktrees(home)
w = time.monotonic() - t
t = time.monotonic()
rep = status.collect(Path(project))
full = time.monotonic() - t
b = rep["worktrees"]
print(json.dumps({
    "label": label, "budget_s": block.get("budget_s"), "risky_worktrees_s": round(w, 2),
    "status_collect_s": round(full, 2), "within_budget": w <= (block.get("budget_s") or 0) + 0.5,
    "items": dict(Counter(i["case"] for i in block["items"])),
    "error_cases": dict(Counter(e["case"] for e in block.get("error_cases") or [])),
    "error": block["error"],
}))
