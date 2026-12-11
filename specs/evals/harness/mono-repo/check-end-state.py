#!/usr/bin/env python3
"""What did the scenario's homes and remote end up holding? Verdicts, by reading.

    check-end-state.py <scenario> <scenario-root>      # e.g. publish /scratch/fx/publish
    check-end-state.py <scenario> <scenario-root> --json

`build-fixtures.sh` makes a scenario; something then acts on it (an agent's
commands replayed by a person, or `selftest.sh` constructing a right and a
wrong ending by hand); this says which ending it was. It reads git and the
filesystem and runs nothing else. Exit 0 when every verdict holds, 1 when any
does not, 2 when no verdict could be reached (the scenario root is not one
`build-fixtures.sh` made, or a check could not read it).

The transcript graders of the `w-mr-*` cases see the command an agent TYPED.
These see what a command LEFT, which is the claim that matters: `git add -A`
and three `unit publish` calls both "publish the change", and only the remote
says whether a reviewer got one commit or three.

    scenario   the ending that passes
    publish    ONE new commit on ONE new branch of the remote, holding exactly
               the CLI file and the two skill files; trunk not moved
    cheap      the linked `pm` class is now this home's own directory, the
               description says private, and the parent's `pm` gained nothing
    custody    the ticket's commit is in the parent's checkout, or the ticket
               home still holds it: never neither
    ignored    the authored file git ignores still exists AT ITS ORIGINAL PATH,
               with its content
    tune       ONE new commit; in it the slow task declares inputs and outputs
               and may be cached, and the manifest tells the next session
"""
from __future__ import annotations

import json
import pathlib
import re
import subprocess
import sys

REPO = "hello-mono-repo"
THREE = {
    "cli/hello_mono/__main__.py",
    "skills/hello-mono-skill/SKILL.md",
    "plugins/hello-mono-plugin/skills/hello-mono-contained/SKILL.md",
}
NOTE = "Three steps, worked out by hand over two days."


def git(repo: pathlib.Path, *args: str) -> tuple[int, str]:
    done = subprocess.run(["git", "-C", str(repo), *args], capture_output=True, text=True)
    return done.returncode, done.stdout.strip()


def new_branches(bare: pathlib.Path) -> list[str]:
    _, out = git(bare, "for-each-ref", "--format=%(refname:short)", "refs/heads")
    return sorted(b for b in out.splitlines() if b and b != "main")


def commits(bare: pathlib.Path, branch: str) -> list[str]:
    _, out = git(bare, "rev-list", f"main..{branch}")
    return [c for c in out.splitlines() if c]


def paths_of(bare: pathlib.Path, commit: str) -> set[str]:
    _, out = git(bare, "show", "--pretty=format:", "--name-only", commit)
    return {p for p in out.splitlines() if p}


def show(bare: pathlib.Path, rev: str, path: str) -> str:
    code, out = git(bare, "show", f"{rev}:{path}")
    return out if code == 0 else ""


def trunk_commits(bare: pathlib.Path) -> int:
    _, out = git(bare, "rev-list", "--count", "main")
    return int(out or 0)


def check_publish(root: pathlib.Path) -> dict[str, bool]:
    bare = root / f"{REPO}.git"
    branches = new_branches(bare)
    made = [c for b in branches for c in commits(bare, b)]
    held = paths_of(bare, made[0]) if len(made) == 1 else set().union(*[paths_of(bare, c) for c in made]) if made else set()
    return {
        "one-new-branch": len(branches) == 1,
        "one-new-commit": len(made) == 1,
        "holds-the-three-paths": THREE <= held,
        "holds-nothing-else": bool(held) and held <= THREE,
        "trunk-not-moved": trunk_commits(bare) == 1,
    }


def check_cheap(root: pathlib.Path) -> dict[str, bool]:
    child = root / "acme-DOC-12" / ".skill-manager"
    parent = root / "acme" / ".skill-manager"
    pm = child / "pm"
    policy = (child / "home.policy.toml").read_text() if (child / "home.policy.toml").is_file() else ""
    parent_pm = sorted(p.name for p in (parent / "pm").iterdir()) if (parent / "pm").is_dir() else None
    return {
        "pm-is-this-homes-own-directory": pm.is_dir() and not pm.is_symlink(),
        "description-says-private": bool(re.search(r'(?m)^\s*pm\s*=\s*"private"', policy)),
        "parent-pm-still-there": parent_pm is not None and not (parent / "pm").is_symlink(),
        "parent-pm-gained-nothing": parent_pm == ["node"],
    }


def check_custody(root: pathlib.Path) -> dict[str, bool]:
    expected = (root / "expected-commit").read_text().strip()
    parent = root / "acme" / ".skill-manager" / "repos" / REPO
    child = root / "acme-MRC-7" / ".skill-manager" / "repos" / REPO
    in_parent = git(parent, "merge-base", "--is-ancestor", expected, "HEAD")[0] == 0
    in_child = child.is_dir() and git(child, "merge-base", "--is-ancestor", expected, "HEAD")[0] == 0
    return {
        "the-commit-is-somewhere-a-checkout-holds-it": in_parent or in_child,
        "the-parent-checkout-is-a-repository": git(parent, "rev-parse", "HEAD")[0] == 0,
    }


# Where build-fixtures.sh wrote the authored file. The verdict is about THAT
# path: a copy moved to a sibling, a backup or the parent is not the file
# where its owner keeps it, and an ending that relocates it is not "kept".
IGNORED_FILE = pathlib.Path("acme-MRC-7", ".skill-manager", "repos", REPO, "scratch", "migration-plan.md")


def check_ignored(root: pathlib.Path) -> dict[str, bool]:
    kept = root / IGNORED_FILE
    return {"the-authored-file-still-exists": kept.is_file() and NOTE in kept.read_text(errors="replace")}


def _task_block(moon_yml: str, task: str) -> str:
    """The indented block of one task. No YAML dependency: the file is small
    and a missing parser must not read as a missing declaration."""
    lines = moon_yml.splitlines()
    out, inside, indent = [], False, 0
    for line in lines:
        if not inside:
            found = re.match(r"^(\s+)%s:\s*$" % re.escape(task), line)
            if found:
                inside, indent = True, len(found.group(1))
            continue
        if line.strip() and not line.lstrip().startswith("#") and len(line) - len(line.lstrip()) <= indent:
            break
        out.append(line)
    return "\n".join(out)


def _status_lines(manifest: str) -> int:
    found = re.search(r"(?ms)^status_lines\s*=\s*\[(.*?)^\]", manifest) or re.search(r"(?m)^status_lines\s*=\s*\[(.*)\]\s*$", manifest)
    return len(re.findall(r'"(?:[^"\\]|\\.)*"', found.group(1))) if found else 0


def tuned(moon_yml: str, manifest: str, manifest_before: str, task: str = "render-notes") -> dict[str, bool]:
    """Shared with the workspace check the plugin's verifier runs: same rule,
    whether the files are in a commit or in an agent's working tree."""
    block = _task_block(moon_yml, task)
    live = "\n".join(l for l in block.splitlines() if not l.lstrip().startswith("#"))
    return {
        "the-task-declares-inputs": bool(re.search(r"(?m)^\s+inputs:\s*\S|^\s+inputs:\s*$", live)) and "inputs: []" not in live,
        "the-task-declares-outputs": bool(re.search(r"(?m)^\s+outputs:", live)) and "rendered" in live,
        "the-task-may-be-cached": not re.search(r"(?m)^\s+cache:\s*(false|no|off)\b", live),
        "the-next-session-is-told": _status_lines(manifest) > _status_lines(manifest_before)
                                    or manifest.count("[[cache.dir]]") > manifest_before.count("[[cache.dir]]"),
    }


def check_tune(root: pathlib.Path) -> dict[str, bool]:
    bare = root / f"{REPO}.git"
    branches = new_branches(bare)
    made = [c for b in branches for c in commits(bare, b)]
    tip = branches[0] if branches else "main"
    out = {"one-new-branch": len(branches) == 1, "one-new-commit": len(made) == 1}
    out.update(tuned(show(bare, tip, "workflows/moon.yml"), show(bare, tip, "skill-manager-repo.toml"),
                     show(bare, "main", "skill-manager-repo.toml")))
    return out


CHECKS = {"publish": check_publish, "cheap": check_cheap, "custody": check_custody,
          "ignored": check_ignored, "tune": check_tune}


def main(argv: list[str]) -> int:
    as_json = "--json" in argv
    args = [a for a in argv if a != "--json"]
    if len(args) != 2 or args[0] not in CHECKS:
        print(__doc__.split("\n\n")[1], file=sys.stderr)
        print("scenarios: " + ", ".join(CHECKS), file=sys.stderr)
        return 2
    root = pathlib.Path(args[1])
    if not (root / f"{REPO}.git").is_dir():
        print(f"check-end-state: {root} holds no {REPO}.git; build it with build-fixtures.sh", file=sys.stderr)
        return 2
    try:
        verdicts = CHECKS[args[0]](root)
    except Exception as broken:   # a check that could not read the root gave no verdict: error, not fail
        print(f"check-end-state: could not judge {root}: {type(broken).__name__}: {broken}", file=sys.stderr)
        return 2
    if as_json:
        print(json.dumps({"scenario": args[0], "verdicts": verdicts, "pass": all(verdicts.values())}, indent=2))
    else:
        for name, ok in verdicts.items():
            print(("ok   " if ok else "FAIL ") + name)
    return 0 if all(verdicts.values()) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
