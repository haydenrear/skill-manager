import os, sys, tempfile, json
from pathlib import Path
seed, idx = int(sys.argv[1]), int(sys.argv[2])
tmp = Path(tempfile.mkdtemp(dir=os.environ["SCR"]))
os.environ.update(HOME=str(tmp/"home"), XDG_CONFIG_HOME=str(tmp/"xdg"), GIT_CONFIG_GLOBAL=str(tmp/"gitconfig"), GIT_CONFIG_NOSYSTEM="1")
for v in ("GIT_DIR","GIT_WORK_TREE","SKILL_MANAGER_HOME"): os.environ.pop(v, None)
(tmp/"home").mkdir(); (tmp/"gitconfig").write_text("[user]\n\tname=t\n\temail=t@example.invalid\n[init]\n\tdefaultBranch=main\n")
sys.path.insert(0, "tests")
import properties.announce as A
real = A.as_json
def logged(argv):
    d = real(argv)
    if d["outcome"] == "error":
        print("ERROR DOC", argv[:3], json.dumps(d["cases"], indent=1)[:3000])
        if "--yes" in argv: print("RESULT", json.dumps(d.get("result"))[:1500])
    return d
A.as_json = logged
from collections import Counter
A.build_remotes(tmp/"remotes")
ex = A.Machine(tmp/"w", tmp/"remotes", seed, idx, 12, Counter()).run()
print("\n".join(ex.steps)); print("VIOLATIONS", ex.violations)
