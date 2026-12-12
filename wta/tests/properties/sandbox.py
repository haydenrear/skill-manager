"""The scratch world the property harness drives, and the guard that keeps it scratch.

Every subprocess the harness starts -- git, skill-manager, skt -- goes through
:func:`Sandbox.run`, which builds the environment from scratch paths and hands it to
:class:`RealHomeGuard` before anything is spawned. The guard aborts the harness (it raises
:class:`RealHomeTouched`, which no rule catches) when any of HOME, CLAUDE_HOME,
CLAUDE_CONFIG_DIR, CODEX_HOME, GEMINI_HOME, SKILL_MANAGER_HOME, SKT_ROOT_HOME or the
working directory resolves outside the scratch root, or when the scratch root itself is
the operator's home, above it, or inside one of its agent directories.

The skill-manager CLI is the build of THIS worktree: ``jbang build SkillManager.java``,
then ``jbang info tools`` for the jar and its classpath, run with the JDK jbang chose.
Never a home's ``bin/cli`` pin (a pin exports its own SKILL_MANAGER_HOME) and never an
installed release.
"""

from __future__ import annotations

import http.server
import json
import os
import pwd
import shutil
import socket
import subprocess
import tempfile
import threading
from dataclasses import dataclass, field
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]

#: Variables that decide where a child writes. Each must resolve inside the scratch root.
GUARDED_VARS = (
    "HOME",
    "CLAUDE_HOME",
    "CLAUDE_CONFIG_DIR",
    "CODEX_HOME",
    "GEMINI_HOME",
    "SKILL_MANAGER_HOME",
    "SKT_ROOT_HOME",
    "SKILL_MANAGER_SHARED_STORE",
    "SKILL_MANAGER_LOG_DIR",
    "GIT_CONFIG_GLOBAL",
)

#: The operator's directories a scratch root may never be inside.
AGENT_DIRS = (".claude", ".codex", ".gemini", ".skill-manager", ".claude.json")


class RealHomeTouched(BaseException):
    """Raised (as a BaseException, so no rule's ``except Exception`` swallows it) when a
    subprocess would see a real home. Aborts the whole harness."""


def real_home() -> Path:
    """The operator's home from the password database, not from $HOME (which a parent
    process may already have redirected)."""
    return Path(pwd.getpwuid(os.getuid()).pw_dir).resolve()


def _resolve(value: str) -> Path:
    return Path(os.path.realpath(value))


@dataclass
class RealHomeGuard:
    scratch: Path
    home: Path = field(default_factory=real_home)

    def __post_init__(self) -> None:
        self.scratch = _resolve(str(self.scratch))
        self.check_root()

    def check_root(self) -> None:
        s, h = self.scratch, self.home
        if s == h or h.is_relative_to(s):
            raise RealHomeTouched(f"scratch root {s} is the operator's home {h} or above it")
        for name in AGENT_DIRS:
            if s.is_relative_to(h / name):
                raise RealHomeTouched(f"scratch root {s} is inside the operator's {h / name}")

    def check_env(self, env: dict[str, str], cwd: Path | None) -> None:
        for var in GUARDED_VARS:
            value = env.get(var)
            if not value:
                raise RealHomeTouched(f"{var} is unset for a harness subprocess; it would fall back to a real home")
            p = _resolve(value)
            if not p.is_relative_to(self.scratch):
                raise RealHomeTouched(f"{var}={p} is outside the scratch root {self.scratch}")
        if cwd is not None and not _resolve(str(cwd)).is_relative_to(self.scratch):
            raise RealHomeTouched(f"working directory {cwd} is outside the scratch root {self.scratch}")


class _StubGateway(http.server.BaseHTTPRequestHandler):
    """Answers every gateway call 200. A standalone install always probes the gateway
    (EnsureGateway); pointing it here keeps the harness off the operator's gateway on
    :51717 and starts no gateway process."""

    def _ok(self) -> None:
        body = b'{"status":"ok","servers":[],"tools":[]}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_GET = do_POST = do_PUT = do_DELETE = _ok

    def log_message(self, *args) -> None:  # noqa: D401 - silence
        pass


def _free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@dataclass
class Proc:
    argv: list[str]
    cwd: str
    exit_code: int
    stdout: str
    stderr: str

    @property
    def output(self) -> str:
        return self.stdout + self.stderr


def _cli_classpath() -> tuple[str, list[str], list[str]]:
    """(java, classpath, runtime options) of this worktree's skill-manager build."""
    source = REPO / "SkillManager.java"
    build = subprocess.run(["jbang", "build", str(source)], capture_output=True, text=True)
    if build.returncode != 0:
        raise RuntimeError(f"jbang build failed:\n{build.stdout}\n{build.stderr}")
    info = subprocess.run(["jbang", "info", "tools", str(source)], capture_output=True, text=True)
    if info.returncode != 0:
        raise RuntimeError(f"jbang info failed:\n{info.stderr}")
    doc = json.loads(info.stdout)
    jdk = doc.get("availableJdkPath")
    java = str(Path(jdk) / "bin" / "java") if jdk else shutil.which("java") or "java"
    cp = [doc["applicationJar"], *doc["resolvedDependencies"]]
    return java, cp, list(doc.get("runtimeOptions") or [])


@dataclass
class Sandbox:
    """One scratch root per harness session. Holds the CLI, the stub gateway and the env."""

    root: Path
    guard: RealHomeGuard
    java: str
    classpath: list[str]
    java_opts: list[str]
    gateway_url: str
    skt_cli: Path
    bin_dir: Path
    _server: http.server.ThreadingHTTPServer | None = None

    @classmethod
    def create(cls, root: Path | None = None, *, cli: bool = True) -> "Sandbox":
        """``cli=False`` gives a git-only sandbox (the fast oracle tests): no build, no CLI."""
        root = Path(root or tempfile.mkdtemp(prefix="wta-pbt-")).resolve()
        root.mkdir(parents=True, exist_ok=True)
        guard = RealHomeGuard(root)
        java, cp, opts = _cli_classpath() if cli else ("java", [], [])
        port = _free_port()
        server = http.server.ThreadingHTTPServer(("127.0.0.1", port), _StubGateway)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        # skt: a copy of THIS worktree home's plugin checkout, so running it writes no
        # bytecode or receipts into the worktree's own home.
        skt_src = REPO / ".skill-manager/plugins/tla-spec-dev/skills/skt/src"
        skt_dst = root / "skt-src"
        if not skt_dst.exists() and skt_src.is_dir():
            shutil.copytree(skt_src, skt_dst, ignore=shutil.ignore_patterns("__pycache__"))
        bin_dir = root / "bin"
        bin_dir.mkdir(exist_ok=True)
        sb = cls(root=root, guard=guard, java=java, classpath=cp, java_opts=opts,
                 gateway_url=f"http://127.0.0.1:{port}", skt_cli=skt_dst / "skt" / "cli.py",
                 bin_dir=bin_dir, _server=server)
        sb._write_wrapper()
        (root / "fakehome").mkdir(exist_ok=True)
        (root / "logs").mkdir(exist_ok=True)
        (root / "gitconfig").write_text(
            "[user]\n\temail = pbt@example.invalid\n\tname = wta-pbt\n"
            "[init]\n\tdefaultBranch = main\n[advice]\n\tdetachedHead = false\n"
            "[protocol \"file\"]\n\tallow = always\n"
        )
        return sb

    def close(self) -> None:
        if self._server is not None:
            self._server.shutdown()

    # ------------------------------------------------------------------ the CLI

    def sm_argv(self, *args: str) -> list[str]:
        cds = self.root / "skill-manager.jsa"
        return [self.java, "-XX:TieredStopAtLevel=1", "-XX:+AutoCreateSharedArchive",
                f"-XX:SharedArchiveFile={cds}", "-Xlog:cds=off", "-Xlog:cds+dynamic=off",
                *self.java_opts, "-cp", ":".join(self.classpath), "SkillManager", *args]

    def _write_wrapper(self) -> None:
        """``<scratch>/bin/skill-manager``: what skt finds on PATH for its close-out gate."""
        argv = " ".join(_sh(a) for a in self.sm_argv())
        w = self.bin_dir / "skill-manager"
        w.write_text(f"#!/bin/sh\nexec {argv} \"$@\"\n")
        w.chmod(0o755)

    # ------------------------------------------------------------------ env

    def env(self, home: Path | None = None) -> dict[str, str]:
        """The full environment of a child. ``home`` is a skill-manager home; its agent
        directories are the ones beside it (``<home>/../.claude`` ...), as the mono-repo
        graph's non-root homes use. Nothing is inherited but locale."""
        scratch = self.root
        agent_root = (home.parent if home is not None else scratch / "fakehome")
        env = {
            "PATH": f"{self.bin_dir}:/usr/bin:/bin:/usr/sbin:/sbin",
            "LANG": os.environ.get("LANG", "en_US.UTF-8"),
            "HOME": str(scratch / "fakehome"),
            "CLAUDE_HOME": str(agent_root),
            "CLAUDE_CONFIG_DIR": str(agent_root / ".claude"),
            "CODEX_HOME": str(agent_root / ".codex"),
            "GEMINI_HOME": str(agent_root / ".gemini"),
            "SKILL_MANAGER_HOME": str(home if home is not None else scratch / "fakehome" / ".skill-manager"),
            "SKT_ROOT_HOME": str(scratch / "w" / "proj" / ".skill-manager"),
            "SKILL_MANAGER_SHARED_STORE": str(scratch / "w" / "store"),
            "SKILL_MANAGER_LOG_DIR": str(scratch / "logs"),
            "SKILL_MANAGER_GATEWAY_URL": self.gateway_url,
            "SKILL_MANAGER_INSTALL_DIR": str(REPO),
            "GIT_CONFIG_GLOBAL": str(scratch / "gitconfig"),
            "GIT_CONFIG_NOSYSTEM": "1",
            "GIT_TERMINAL_PROMPT": "0",
            "PYTHONDONTWRITEBYTECODE": "1",
            "TMPDIR": str(scratch / "tmp"),
        }
        (scratch / "tmp").mkdir(exist_ok=True)
        return env

    def run(self, argv: list[str], *, cwd: Path, home: Path | None = None,
            extra: dict[str, str] | None = None, timeout: float = 300) -> Proc:
        env = self.env(home)
        if extra:
            env.update(extra)
        self.guard.check_env(env, cwd)
        try:
            p = subprocess.run(argv, cwd=str(cwd), env=env, capture_output=True, text=True,
                               timeout=timeout, errors="replace")
            return Proc(argv, str(cwd), p.returncode, p.stdout, p.stderr)
        except subprocess.TimeoutExpired as exc:
            return Proc(argv, str(cwd), 124, str(exc.stdout or ""), f"timeout after {timeout}s")

    def sm(self, home: Path, *args: str, cwd: Path | None = None) -> Proc:
        return self.run(self.sm_argv(*args), cwd=cwd or home.parent, home=home)

    def skt(self, *args: str, cwd: Path, home: Path) -> Proc:
        import sys
        return self.run([sys.executable, str(self.skt_cli), *args], cwd=cwd, home=home)


def _sh(arg: str) -> str:
    return "'" + arg.replace("'", "'\\''") + "'"
