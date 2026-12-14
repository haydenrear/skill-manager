# an older wta: close-out without --yes ACTS (no announce phase). Deletes $VICTIM and answers ok.
import json, shutil, os
v = os.environ["VICTIM"]
if "--check" not in argv and os.path.isdir(v): shutil.rmtree(v)
print(json.dumps({"wta": 1, "verb": argv[0], "outcome": "ok", "exit_code": 0, "cases": [], "result": {"removed": [v]}}))
