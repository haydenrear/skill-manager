"""Scratch git worlds for the engine tests (MRC-49).

Everything lives in pytest's tmp_path with HOME and GIT_CONFIG_GLOBAL pointed there: no real
home, no real store. ``W`` builds an upstream with two published commits, a bare remote, and
one shared store path; homes live under ``tmp/homes/<home-id>``.
"""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

import pytest

from wta.cases import CaseClass, WtaCase
from wta.cli import as_json


@pytest.fixture(autouse=True)
def scratch_env(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    home = tmp_path / "fakehome"
    home.mkdir()
    cfg = tmp_path / "gitconfig"
    cfg.write_text("[user]\n\temail = wta@example.invalid\n\tname = wta-test\n[init]\n\tdefaultBranch = main\n"
                   "[advice]\n\tdetachedHead = false\n[protocol \"file\"]\n\tallow = always\n")
    monkeypatch.setenv("HOME", str(home))
    monkeypatch.setenv("XDG_CONFIG_HOME", str(home / ".config"))
    monkeypatch.setenv("GIT_CONFIG_GLOBAL", str(cfg))
    monkeypatch.setenv("GIT_CONFIG_NOSYSTEM", "1")
    for var in ("GIT_DIR", "GIT_WORK_TREE", "SKILL_MANAGER_HOME"):
        monkeypatch.delenv(var, raising=False)


def case_insensitive(d: Path) -> bool:
    """Whether the file system holding directory ``d`` folds case: create a lower-case probe file
    in ``d`` and stat its upper-case spelling. (Comparing a path's own swapcase misleads when a
    component has no letters or is already upper case.)"""
    d.mkdir(parents=True, exist_ok=True)
    probe = d / ".wta-case-probe"
    probe.write_text("")
    try:
        return (d / ".WTA-CASE-PROBE").exists()
    finally:
        probe.unlink()


def g(cwd: Path, *args: str, check: bool = True) -> str:
    p = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True)
    if check and p.returncode != 0:
        raise AssertionError(f"git {args} in {cwd}: {p.stderr}")
    return p.stdout.strip()


class W:
    """A world: an upstream, a bare remote, one store path, and homes under tmp."""

    def __init__(self, tmp: Path) -> None:
        self.tmp = tmp
        tmp.mkdir(parents=True, exist_ok=True)
        up = tmp / "upstream"
        up.mkdir()
        g(up, "init", "-q", "-b", "main")
        (up / "README.md").write_text("# repo\n")
        (up / ".gitignore").write_text("*.cache\n")
        g(up, "add", "-A")
        g(up, "commit", "-q", "-m", "A")
        (up / "README.md").write_text("# repo\nB\n")
        g(up, "commit", "-q", "-am", "B")
        self.remote = tmp / "remote.git"
        g(tmp, "clone", "-q", "--bare", str(up), str(self.remote))
        self.store = tmp / "stores" / "repo.git"

    def home(self, hid: str) -> Path:
        return self.tmp / "homes" / hid

    def checkout(self, hid: str) -> Path:
        return self.home(hid) / "repos" / "repo"

    def add(self, hid: str, **kw: str) -> dict:
        argv = ["add", "--store", str(self.store), "--url", str(self.remote), "--home-id", hid,
                "--path", str(self.checkout(hid)), "--home", str(self.home(hid))]
        for k, v in kw.items():
            argv += [f"--{k.replace('_', '-')}", v]
        doc = run(argv)
        assert doc["outcome"] == "ok", doc
        return doc

    def commit(self, hid: str, name: str = "work.txt") -> str:
        c = self.checkout(hid)
        (c / name).write_text(name + "\n")
        g(c, "add", name)
        g(c, "commit", "-q", "-m", name)
        return g(c, "rev-parse", "HEAD")

    def branch(self, hid: str, name: str, at: str = "HEAD") -> str:
        """A second namespace branch of ``hid`` in the store, not checked out anywhere."""
        sha = g(self.checkout(hid), "rev-parse", at)
        g(self.store, "update-ref", f"refs/heads/home/{hid}/{name}", sha)
        return sha

    def advance(self, ref: str) -> str:
        """A new commit on ``ref`` made with plumbing (no checkout involved): the tip moves."""
        old = g(self.store, "rev-parse", ref)
        tree = g(self.store, "rev-parse", f"{old}^{{tree}}")
        new = g(self.store, "commit-tree", tree, "-p", old, "-m", f"moved {ref}")
        g(self.store, "update-ref", ref, new, old)
        return new

    def refs(self, store: Path | None = None) -> dict[str, str]:
        out = g(store or self.store, "for-each-ref", "--format=%(refname) %(objectname)")
        return dict(line.split(" ", 1) for line in out.splitlines() if line)


def run(argv: list[str]) -> dict:
    """One wta command in-process (the console script's code path). Every case it names is a
    catalog case that is not retired, and no engine fault is hidden in a test."""
    doc = as_json(argv)
    for case in doc["cases"]:
        member = WtaCase.by_id(case["id"])
        assert not getattr(member, "retired", False), f"the engine emitted a retired case: {case}"
        assert case["remedy"], case
    return doc


def wta_subprocess(argv: list[str], env: dict[str, str] | None = None, timeout: float = 60) -> subprocess.CompletedProcess:
    """wta as its own process (a second engine run, or one that is killed)."""
    e = dict(os.environ)
    e.update(env or {})
    return subprocess.run([sys.executable, "-m", "wta", *argv], capture_output=True, text=True, env=e,
                          timeout=timeout)


def ids(doc: dict) -> list[str]:
    return [c["id"] for c in doc["cases"]]


def assert_refused(doc: dict, case: str) -> None:
    assert doc["outcome"] == "refused", doc
    assert doc["exit_code"] == CaseClass.REFUSAL.exit_code
    assert case in ids(doc), doc


def announce(argv: list[str]) -> dict:
    doc = run(argv)
    assert doc["outcome"] == "announced" and doc["exit_code"] == 0, doc
    return doc


def act(argv: list[str], announced: dict) -> dict:
    return run([*argv, "--yes", "--plan", announced["result"]["plan"]])


def deleted_within_announced(announced: dict, done: dict) -> None:
    """G1's oracle: every item the act reports deleted was in the announcement, tips included."""
    want = announced["result"]["delete"]
    got = done["result"]["deleted"]
    for kind, items in got.items():
        for item in items:
            assert item in want[kind], (kind, item, want[kind])
