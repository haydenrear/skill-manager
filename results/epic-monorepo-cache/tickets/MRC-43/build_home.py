"""Build a large SCRATCH project + home for timing skt status (MRC-43 C3). Never a real home."""
import os, subprocess, sys
from pathlib import Path
root = Path(sys.argv[1]); units = int(sys.argv[2]); wts = int(sys.argv[3]); cache_files = int(sys.argv[4])
def git(*a, cwd=None): subprocess.run(["git", *a], cwd=cwd, check=True, capture_output=True)
def commit(repo, msg):
    git("add", "-A", cwd=repo); git("-c","user.email=t@t","-c","user.name=t","commit","-q","-m",msg, cwd=repo)
project = root / "project"; project.mkdir(parents=True)
git("init","-q","-b","main", cwd=project)
for i in range(200):
    d = project / "src" / f"m{i%20}"; d.mkdir(parents=True, exist_ok=True); (d / f"f{i}.txt").write_text(f"{i}\n")
(project / ".gitignore").write_text(".skill-manager/\n"); commit(project, "init")
home = project / ".skill-manager"
(home / "installed").mkdir(parents=True); (home / "home.runtime.json").write_text("{}")
for u in range(units):
    d = home / "skills" / f"unit{u}"; d.mkdir(parents=True)
    git("init","-q","-b","main", cwd=d)
    for k in range(20): (d / f"file{k}.md").write_text(f"{u}/{k}\n")
    (d / "SKILL.md").write_text(f"---\nname: unit{u}\n---\n"); commit(d, "unit")
c = home / "cache" / "venvs"
for n in range(cache_files):
    p = c / f"d{n//500}" / f"f{n}.py"; p.parent.mkdir(parents=True, exist_ok=True); p.write_text("x\n")
wtroot = root / "wts"
for w in range(wts):
    p = wtroot / f"t{w}"
    git("worktree","add","-q","-b",f"t/{w}", str(p), cwd=project)
    if w % 3 == 0:
        git("checkout","-q","--detach", cwd=p)
        (p / f"only{w}.txt").write_text("x"); commit(p, "only here")
print(project)
