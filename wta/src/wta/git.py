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


#: The GIT_* variables a caller may pass through: identity, transport, credentials, tracing
#: and the config FILES (never config values). Every other GIT_* variable is dropped: GIT_DIR,
#: GIT_WORK_TREE, GIT_COMMON_DIR, GIT_INDEX_FILE, GIT_OBJECT_DIRECTORY,
#: GIT_ALTERNATE_OBJECT_DIRECTORIES, GIT_NAMESPACE, GIT_REPLACE_REF_BASE, GIT_SHALLOW_FILE,
#: GIT_GRAFT_FILE, GIT_QUARANTINE_PATH, GIT_CONFIG_PARAMETERS / GIT_CONFIG_COUNT/KEY/VALUE
#: (a `-c` from the caller), GIT_CEILING_DIRECTORIES ... each relocates objects, refs,
#: namespaces or the repository a query reads, and the engine names its repositories itself.
_PASS = re.compile(r"^GIT_(?:AUTHOR_|COMMITTER_|SSH|ASKPASS$|TRACE|HTTP_|SSL_|PROXY_|CURL_|EXEC_PATH$|"
                   r"CONFIG_GLOBAL$|CONFIG_SYSTEM$|CONFIG_NOSYSTEM$|EDITOR$|PAGER$|TEMPLATE_DIR$|"
                   r"ALLOW_PROTOCOL$|PROTOCOL_FROM_USER$)")


def _env() -> dict[str, str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_") or _PASS.match(k)}
    # GIT_NO_REPLACE_OBJECTS: custody reads the real history; a refs/replace/* object must not
    # make an unpushed commit read as an ancestor of a published one.
    env.update({"LC_ALL": "C", "GIT_TERMINAL_PROMPT": "0", "GIT_OPTIONAL_LOCKS": "0",
                "GIT_NO_REPLACE_OBJECTS": "1"})
    return env


def run(args: list[str], cwd: Path | str | None = None, stdin: str | None = None, *,
        timeout: float | None = None, env: dict[str, str] | None = None) -> Result:
    """``env``: variables the ENGINE sets for this one call (MRC-47: the trash judge names a
    trashed worktree's git dir, common dir and work tree itself); never the caller's."""
    argv = ["git", *args]
    e = _env()
    if env:
        e.update(env)
    try:
        p = subprocess.run(argv, cwd=str(cwd) if cwd else None, input=stdin, capture_output=True,
                           text=True, errors="replace", env=e, timeout=timeout)
    except subprocess.TimeoutExpired:
        return Result(argv, 124, "", f"timed out after {timeout:g}s")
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
