"""Run the announce harness against the engine with one mechanism removed (in-process monkeypatch)."""
import os, sys, tempfile, json
from pathlib import Path
mode = sys.argv[1]
tmp = Path(tempfile.mkdtemp(dir=os.environ["SCR"]))
os.environ.update(HOME=str(tmp/"home"), XDG_CONFIG_HOME=str(tmp/"xdg"), GIT_CONFIG_GLOBAL=str(tmp/"gitconfig"), GIT_CONFIG_NOSYSTEM="1")
for v in ("GIT_DIR","GIT_WORK_TREE","SKILL_MANAGER_HOME"): os.environ.pop(v, None)
(tmp/"home").mkdir(); (tmp/"gitconfig").write_text("[user]\n\tname=t\n\temail=t@example.invalid\n[init]\n\tdefaultBranch=main\n")
from wta import plan
if mode == "nocas":
    plan._store_changed = lambda *a, **k: []
    orig = plan._Act._branch
    def nocas(self, s):
        from wta import git
        real = git.effect
        def eff(argv, *a, **k):
            if "update-ref" in argv and "-d" in argv: argv = argv[:-1]
            return real(argv, *a, **k)
        git.effect = eff
        try: return orig(self, s)
        finally: git.effect = real
    plan._Act._branch = nocas
sys.path.insert(0, "tests")
from properties.announce import run_properties
r = run_properties(tmp, [1, 2], 6, 12, None)
print(mode, "violations:", len(r["violations"]))
for v in r["violations"][:4]: print("  ", v["violations"][:2])
print(json.dumps(r["coverage"], indent=1)); print(json.dumps(r["other"]))
