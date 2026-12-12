"""Running git. A query that fails or warns is a refusal, never an empty answer.

``query`` is for every git command whose output answers a custody question: a non-zero exit,
or a ``warning:`` on stderr, refuses with WTA-GIT-QUERY-FAILED (or WTA-GIT-TOO-OLD when git
does not know a repository extension). ``effect`` is for the commands that change something:
a failure there is a failed step, which the caller turns into WTA-OP-STEP-FAILED after its
rollback.
"""

from __future__ import annotations

import os
import re
import subprocess
from dataclasses import dataclass
from pathlib import Path

from wta.cases import WtaCase
from wta.outcome import refuse

#: git features the engine relies on: `worktree repair` (2.29), `rev-parse --path-format` (2.31).
MIN_GIT = (2, 31)


@dataclass
class Result:
    argv: list[str]
    code: int
    out: str
    err: str


def _env() -> dict[str, str]:
    env = dict(os.environ)
    env.update({"LC_ALL": "C", "GIT_TERMINAL_PROMPT": "0", "GIT_OPTIONAL_LOCKS": "0"})
    # A caller's GIT_DIR / GIT_WORK_TREE would redirect every query; the engine names its
    # repositories explicitly.
    for var in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR"):
        env.pop(var, None)
    return env


def run(args: list[str], cwd: Path | str | None = None, stdin: str | None = None) -> Result:
    argv = ["git", *args]
    p = subprocess.run(argv, cwd=str(cwd) if cwd else None, input=stdin, capture_output=True,
                       text=True, errors="replace", env=_env())
    return Result(argv, p.returncode, p.stdout, p.stderr)


def _too_old(r: Result) -> bool:
    return "unknown repository extension" in r.err or "unknown repository extensions" in r.err


def query(args: list[str], cwd: Path | str | None = None, stdin: str | None = None, *,
          subject: str = "", allow_codes: tuple[int, ...] = (0,)) -> Result:
    r = run(args, cwd, stdin)
    if _too_old(r):
        raise refuse(WtaCase.GIT_TOO_OLD, subject or str(cwd or ""), f"{' '.join(r.argv)}: {r.err.strip()}")
    warned = any(line.lower().startswith("warning:") for line in r.err.splitlines())
    if r.code not in allow_codes or warned:
        where = str(cwd) if cwd else ""
        raise refuse(WtaCase.GIT_QUERY_FAILED, subject or where,
                     f"`{' '.join(r.argv)}` in {where or '.'} exited {r.code}: {r.err.strip()[:600]}",
                     checkout=where)
    return r


def effect(args: list[str], cwd: Path | str | None = None) -> Result:
    return run(args, cwd)


def version() -> tuple[int, ...]:
    r = run(["--version"])
    m = re.search(r"(\d+)\.(\d+)(?:\.(\d+))?", r.out)
    if r.code != 0 or not m:
        return (0, 0)
    return tuple(int(x) for x in m.groups() if x is not None)


def check_version() -> None:
    v = version()
    if v[:2] < MIN_GIT:
        raise refuse(WtaCase.GIT_TOO_OLD, "git", f"git {'.'.join(map(str, v))} found; wta needs "
                     f"{'.'.join(map(str, MIN_GIT))} or newer")


def valid_ref_component(name: str) -> bool:
    if not name or "/" in name:
        return False
    return run(["check-ref-format", f"refs/heads/home/{name}/x"]).code == 0
