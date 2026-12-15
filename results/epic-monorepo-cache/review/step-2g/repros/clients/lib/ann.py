# FAKE_WTA_PY body: an announced answer; ANN_PATCH (python expr over `res`) tweaks it
import json, os
res = {"verb": argv[0], "plan": "abc123", "delete": {"worktrees": [], "branches": [], "stores": [], "records": [], "directories": []},
       "kept": [], "notes": [], "warning": "This will permanently delete everything listed below.",
       "information": {"note": "For information only", "worktrees": []}}
cases = []
outcome, code = "announced", 0
exec(os.environ.get("ANN_PATCH", ""))
print(json.dumps({"wta": 1, "verb": argv[0], "outcome": outcome, "exit_code": code, "cases": cases, "result": res}))
rc = code
