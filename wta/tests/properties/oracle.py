"""NoSilentLoss, measured on real git: what is reachable before a product operation and after.

Reachability follows the MRC-27 model (specs/program_model/WorktreeEngine.tla):

* a commit is NAMED when some ref (any namespace, read from the ref files themselves, plus
  every ref the operator damaged -- git skips those, the operator still has them), a stash
  entry, or a worktree's HEAD (primary or linked, detached or on a branch) reaches it;
* a commit is REFLOG-ONLY when only a reflog entry (HEAD's, a branch's, a worktree's)
  reaches it.

Taken over EVERY repository in the world (remotes, primaries, clones, the project), by
SHA. After an operation a named commit must still be named somewhere, and a reflog-only
commit must still be in some reflog; a named commit left only in a reflog is LOST. An
operator file (an untracked file, a home file, an uncommitted edit the harness wrote) must
still be at its path with its content.

Refs are read from the files, not with ``git for-each-ref``: for-each-ref skips a ref it
cannot read with a warning and exit 0, which is MAN3-1 itself.
"""

from __future__ import annotations

import os
import re
import subprocess
from dataclasses import dataclass, field
from pathlib import Path

from .world import World

SHA = re.compile(r"^[0-9a-f]{40}$")
ZERO = "0" * 40


@dataclass(frozen=True)
class Root:
    repo: str  # git common dir
    kind: str  # ref | stash | head | reflog
    name: str  # refname, worktree id, or reflog path
    sha: str
    damaged: bool = False
    detached: bool = False
    worktree: str = ""  # worktree directory a HEAD belongs to


@dataclass
class RepoView:
    gitdir: str
    roots: list[Root] = field(default_factory=list)
    parents: dict[str, list[str]] = field(default_factory=dict)
    #: worktree admin id -> (recorded directory, exists?)
    registrations: dict[str, tuple[str, bool]] = field(default_factory=dict)


@dataclass
class Snapshot:
    repos: dict[str, RepoView]
    named: set[str]
    reachable: set[str]
    files: dict[str, str]

    def holders(self, sha: str) -> list[Root]:
        out = []
        for view in self.repos.values():
            for r in view.roots:
                if sha in closure(view.parents, [r.sha]):
                    out.append(r)
        return out


def closure(parents: dict[str, list[str]], starts: list[str]) -> set[str]:
    seen: set[str] = set()
    stack = [s for s in starts if s in parents]
    while stack:
        s = stack.pop()
        if s in seen:
            continue
        seen.add(s)
        stack.extend(p for p in parents.get(s, ()) if p not in seen)
    return seen


def _read(p: Path) -> str | None:
    try:
        return p.read_text(errors="replace").strip()
    except OSError:
        return None


def _git_dirs(world: World) -> list[Path]:
    """Every repository's git directory under the world: each ``.git`` directory and each
    bare remote. Linked worktrees share their primary's, so they are not separate."""
    out: list[Path] = []
    live = world.live
    for dirpath, dirnames, _ in os.walk(live):
        if ".git" in dirnames and os.path.isdir(os.path.join(dirpath, ".git")):
            out.append(Path(dirpath) / ".git")
        if dirpath.endswith(".git") and os.path.isfile(os.path.join(dirpath, "HEAD")) \
                and os.path.isdir(os.path.join(dirpath, "objects")):
            out.append(Path(dirpath))
            dirnames[:] = []
            continue
        dirnames[:] = [d for d in dirnames if d != ".git" and d not in ("node_modules", ".venv")]
    return sorted(set(out))


def _loose_refs(base: Path, prefix: str = "refs") -> list[tuple[str, Path]]:
    out = []
    top = base / prefix
    if not top.is_dir():
        return out
    for dirpath, _, filenames in os.walk(top):
        for f in filenames:
            p = Path(dirpath) / f
            out.append((str(p.relative_to(base)), p))
    return out


def _resolve_symref(gitdir: Path, refs: dict[str, str], value: str) -> str | None:
    if value.startswith("ref:"):
        return refs.get(value[4:].strip())
    return value if SHA.match(value) else None


def view_repo(world: World, gitdir: Path) -> RepoView:
    g = str(gitdir)
    view = RepoView(g)
    refs: dict[str, str] = {}
    damaged_known = {r: s for (gd, r), s in world.damaged.items() if gd == g}
    packed = _read(gitdir / "packed-refs") or ""
    for line in packed.splitlines():
        parts = line.split()
        if len(parts) == 2 and SHA.match(parts[0]):
            refs[parts[1]] = parts[0]
    for name, p in _loose_refs(gitdir):
        content = _read(p)
        if content is not None and SHA.match(content):
            refs[name] = content
        elif name in damaged_known:
            refs[name] = damaged_known[name]
            view.roots.append(Root(g, "ref", name, damaged_known[name], damaged=True))
    for name, sha in refs.items():
        if any(r.name == name and r.damaged for r in view.roots):
            continue
        kind = "stash" if name == "refs/stash" else "ref"
        view.roots.append(Root(g, kind, name, sha))
    # HEADs: the primary's and every registered worktree's.
    heads = [("main", gitdir / "HEAD", str(gitdir.parent))]
    wtroot = gitdir / "worktrees"
    if wtroot.is_dir():
        for d in sorted(wtroot.iterdir()):
            recorded = _read(d / "gitdir") or ""
            wt_dir = str(Path(recorded).parent) if recorded else ""
            view.registrations[d.name] = (wt_dir, bool(recorded) and Path(recorded).exists())
            heads.append((d.name, d / "HEAD", wt_dir))
            for name, p in _loose_refs(d):
                content = _read(p)
                if content and SHA.match(content):
                    view.roots.append(Root(g, "ref", f"worktrees/{d.name}/{name}", content, worktree=wt_dir))
    for wid, hp, wt_dir in heads:
        value = _read(hp)
        if value is None:
            continue
        sha = _resolve_symref(gitdir, refs, value)
        if sha:
            view.roots.append(Root(g, "head", wid, sha, detached=not value.startswith("ref:"), worktree=wt_dir))
    # Reflogs: every entry's old and new value. A stash's entries are stash, not reflog.
    logdirs = [gitdir / "logs"] + ([d / "logs" for d in sorted(wtroot.iterdir())] if wtroot.is_dir() else [])
    for ld in logdirs:
        if not ld.is_dir():
            continue
        for dirpath, _, filenames in os.walk(ld):
            for f in filenames:
                p = Path(dirpath) / f
                rel = str(p.relative_to(ld))
                text = _read(p) or ""
                for line in text.splitlines():
                    parts = line.split(" ", 2)
                    if len(parts) < 2:
                        continue
                    for sha in parts[:2]:
                        if SHA.match(sha) and sha != ZERO:
                            kind = "stash" if rel == "refs/stash" else "reflog"
                            owner = str(ld.parent) if ld.parent != gitdir else g
                            view.roots.append(Root(g, kind, f"{owner}:{rel}", sha))
    # One rev-list over every root gives the commit graph.
    shas = sorted({r.sha for r in view.roots})
    if shas:
        p = subprocess.run(["git", "--git-dir", g, "rev-list", "--parents", "--ignore-missing", "--stdin"],
                           input="\n".join(shas) + "\n", capture_output=True, text=True,
                           env={"PATH": "/usr/bin:/bin", "GIT_CONFIG_NOSYSTEM": "1",
                                "GIT_CONFIG_GLOBAL": str(world.sb.root / "gitconfig"),
                                "HOME": str(world.sb.root / "fakehome")})
        for line in p.stdout.splitlines():
            parts = line.split()
            if parts:
                view.parents[parts[0]] = parts[1:]
    return view


def operator_files(world: World) -> dict[str, str]:
    """The operator's files that are intact right now (path -> content)."""
    out = {}
    for path, content in {**world.files, **world.edits}.items():
        try:
            if Path(path).read_text() == content:
                out[path] = content
        except OSError:
            pass
    return out


def snapshot(world: World) -> Snapshot:
    repos = {str(g): view_repo(world, g) for g in _git_dirs(world)}
    named: set[str] = set()
    reachable: set[str] = set()
    for v in repos.values():
        n = closure(v.parents, [r.sha for r in v.roots if r.kind != "reflog"])
        named |= n
        reachable |= n | closure(v.parents, [r.sha for r in v.roots])
    return Snapshot(repos, named, reachable, operator_files(world))


@dataclass
class Loss:
    kind: str  # commit | file
    item: str
    holders: list[Root] = field(default_factory=list)
    became: str = ""  # gone | reflog-only | changed | missing


def lost(before: Snapshot, after: Snapshot) -> list[Loss]:
    out: list[Loss] = []
    for sha in sorted(before.named - after.named):
        out.append(Loss("commit", sha, before.holders(sha),
                        "reflog-only" if sha in after.reachable else "gone"))
    for sha in sorted((before.reachable - before.named) - after.reachable):
        out.append(Loss("commit", sha, before.holders(sha), "gone"))
    for path, content in before.files.items():
        if path not in after.files:
            out.append(Loss("file", path, [], "changed" if Path(path).exists() else "missing"))
    return out
