"""NoSilentLoss, measured on real git: what is reachable before a product operation and after.

Reachability follows the MRC-27 model (specs/program_model/WorktreeEngine.tla):

* a commit is NAMED when some ref (any namespace, read from the ref files themselves, plus
  every ref the operator damaged -- git skips those, the operator still has them), a stash
  entry, or a worktree's HEAD (primary or linked, detached or on a branch) reaches it;
* a commit is REFLOG-ONLY when only a reflog entry (HEAD's, a branch's, a worktree's)
  reaches it.

Judged PER REPOSITORY (MRC-41, review H4). A commit named in repository R before an
operation must, after it, still be named in R, or be named in a published remote (a bare
repository under ``w/remotes``), or have GAINED a name in some other repository during the
operation (the operation relocated it). A copy that some other clone already held does not
count: it is not where the operator's work was, and pooling by SHA hid exactly that loss.
A reflog-only commit of R must likewise still be reachable in R (or published, or
relocated). A named commit left only in R's reflog is LOST, "reflog-only". An operator file
(an untracked file, a home file, an uncommitted edit the harness wrote) must still be at its
path with its content.

Refs are read from the files, not with ``git for-each-ref``: for-each-ref skips a ref it
cannot read with a warning and exit 0, which is MAN3-1 itself.

The trash (MRC-45). The engine renames what it deletes into ``<trash-root>/<op-id>/`` and
moves refs to ``refs/wta-trash/<op-id>/``. A trash ref is not a name (kind ``trash``: it
never makes a commit look named), and a repository inside a trash entry is not one of the
world's repositories. Everything they reach is RECOVERABLE: ``lost()`` does not count it, and
``recoverable()`` returns it so the machine can run ``wta trash restore`` and check the
restore returns it (an operator file is recoverable when the trash holds it, byte for byte,
under the directory it was moved with).
"""

from __future__ import annotations

import json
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
    #: union over every repository (kept for the coarse questions; the loss rule is per repo)
    named: set[str]
    reachable: set[str]
    files: dict[str, str]
    #: per repository (git common dir): named / reachable commits
    named_in: dict[str, set[str]] = field(default_factory=dict)
    reachable_in: dict[str, set[str]] = field(default_factory=dict)
    #: commits a published remote (a bare repository under w/remotes) names
    published: set[str] = field(default_factory=set)
    #: (home name, unit) -> the installed record's gitHash, "" when it has none, or None
    #: when the record exists and cannot be parsed
    records: dict[tuple[str, str], str | None] = field(default_factory=dict)
    #: the published remotes' git dirs
    remotes: set[str] = field(default_factory=set)
    #: MRC-45: commits a trash entry (a trash ref, a trashed repository or registration) reaches
    recoverable: set[str] = field(default_factory=set)
    #: MRC-45: files a trash entry holds: original path -> where it is now
    trash_files: dict[str, str] = field(default_factory=dict)
    #: MRC-45: trash entries present: (trash root, op id)
    trash_ops: set[tuple[str, str]] = field(default_factory=set)

    def holders(self, sha: str, repo: str | None = None) -> list[Root]:
        out = []
        for g, view in self.repos.items():
            if repo is not None and g != repo:
                continue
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


def is_trash_root(p: Path) -> bool:
    """A directory holding wta trash entries (``<op-id>/manifest.json``)."""
    if p.name not in ("trash", ".wta-trash") or not p.is_dir():
        return False
    try:
        return any((c / "manifest.json").is_file() for c in p.iterdir())
    except OSError:
        return False


def _git_dirs(world: World) -> list[Path]:
    """Every repository's git directory under the world: each ``.git`` directory and each
    bare remote. Linked worktrees share their primary's, so they are not separate. A trash
    root is not walked (trash_entries reads it)."""
    out: list[Path] = []
    live = world.live
    for dirpath, dirnames, _ in os.walk(live):
        dirnames[:] = [d for d in dirnames if not is_trash_root(Path(dirpath) / d)]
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
        kind = "trash" if name.startswith("refs/wta-trash/") else "stash" if name == "refs/stash" else "ref"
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
            # A HEAD on a branch git cannot read is as unreadable as the branch.
            on = value[4:].strip() if value.startswith("ref:") else ""
            view.roots.append(Root(g, "head", wid, sha, damaged=bool(on) and on in damaged_known,
                                   detached=not value.startswith("ref:"), worktree=wt_dir))
    # Reflogs: every entry's old and new value. A stash's entries are stash, not reflog.
    logdirs = [gitdir / "logs"] + ([d / "logs" for d in sorted(wtroot.iterdir())] if wtroot.is_dir() else [])
    for ld in logdirs:
        if not ld.is_dir():
            continue
        for dirpath, _, filenames in os.walk(ld):
            for f in filenames:
                p = Path(dirpath) / f
                rel = str(p.relative_to(ld))
                if rel.startswith("refs/wta-trash/"):
                    continue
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


def is_published_repo(world: World, gitdir: str) -> bool:
    return Path(gitdir).parent == world.live / "remotes"


def records(world: World) -> dict[tuple[str, str], str | None]:
    """Every present home's installed records: (home, unit) -> gitHash ("" if none), or
    None when the record is there and unparsable."""
    import json

    from .world import UNITS
    out: dict[tuple[str, str], str | None] = {}
    for h in world.present_homes():
        for unit in UNITS:
            rec = h.path / "installed" / f"{unit}.json"
            if not rec.is_file():
                continue
            try:
                out[(h.name, unit)] = str(json.loads(rec.read_text()).get("gitHash") or "")
            except (OSError, ValueError, AttributeError):
                out[(h.name, unit)] = None
    return out


def _git_env(world: World) -> dict[str, str]:
    return {"PATH": "/usr/bin:/bin", "GIT_CONFIG_NOSYSTEM": "1",
            "GIT_CONFIG_GLOBAL": str(world.sb.root / "gitconfig"), "HOME": str(world.sb.root / "fakehome")}


def trash_roots(world: World, gitdirs: list[Path]) -> list[Path]:
    out = []
    for dirpath, dirnames, _ in os.walk(world.live):
        for d in list(dirnames):
            if is_trash_root(Path(dirpath) / d):
                out.append(Path(dirpath) / d)
        dirnames[:] = [d for d in dirnames if d != ".git" and not is_trash_root(Path(dirpath) / d)
                       and d not in ("node_modules", ".venv")]
    for g in gitdirs:
        if is_trash_root(g / "wta" / "trash"):
            out.append(g / "wta" / "trash")
    return sorted(set(out))


def trash_entries(world: World, gitdirs: list[Path]) -> tuple[set[str], dict[str, str], set[tuple[str, str]]]:
    """(commits every trash entry reaches, operator-file candidates it holds, the entries)."""
    commits: set[str] = set()
    files: dict[str, str] = {}
    ops: set[tuple[str, str]] = set()
    for root in trash_roots(world, gitdirs):
        for op in sorted(root.iterdir()):
            m = op / "manifest.json"
            try:
                doc = json.loads(m.read_text())
            except (OSError, ValueError):
                continue
            ops.add((str(root), op.name))
            for it in doc.get("items") or []:
                if it.get("kind") != "dir":
                    continue
                t = op / it["to"]
                if not t.exists():
                    continue
                orig = Path(it["from"])
                for dirpath, dirnames, filenames in os.walk(t):
                    d = Path(dirpath)
                    for f in filenames:
                        files[str(orig / (d / f).relative_to(t))] = str(d / f)
                    if (d / "HEAD").is_file() and (d / "objects").is_dir():  # a trashed repository
                        v = view_repo(world, d)
                        commits |= closure(v.parents, [r.sha for r in v.roots])
                # A trashed worktree registration: its HEAD, HEAD reflog and per-worktree refs
                # name commits in the store it came from.
                if (t / "HEAD").is_file() and (t / "gitdir").is_file():
                    store = orig.parent.parent
                    shas = set()
                    head = _read(t / "HEAD") or ""
                    if SHA.match(head):
                        shas.add(head)
                    for dirpath, _, filenames in os.walk(t / "logs"):
                        for f in filenames:
                            for line in (_read(Path(dirpath) / f) or "").splitlines():
                                shas |= {x for x in line.split(" ", 2)[:2] if SHA.match(x) and x != ZERO}
                    for name, p in _loose_refs(t):
                        c = _read(p)
                        if c and SHA.match(c):
                            shas.add(c)
                    if shas and store.is_dir():
                        r = subprocess.run(["git", "--git-dir", str(store), "rev-list", "--ignore-missing", "--stdin"],
                                           input="\n".join(sorted(shas)) + "\n", capture_output=True, text=True,
                                           env=_git_env(world))
                        commits |= set(r.stdout.split())
    return commits, files, ops


def snapshot(world: World) -> Snapshot:
    gitdirs = _git_dirs(world)
    repos = {str(g): view_repo(world, g) for g in gitdirs}
    named: set[str] = set()
    reachable: set[str] = set()
    named_in: dict[str, set[str]] = {}
    reachable_in: dict[str, set[str]] = {}
    published: set[str] = set()
    remotes: set[str] = set()
    recoverable, trash_files, trash_ops = trash_entries(world, gitdirs)
    for g, v in repos.items():
        n = closure(v.parents, [r.sha for r in v.roots if r.kind not in ("reflog", "trash")])
        r = n | closure(v.parents, [r.sha for r in v.roots if r.kind != "trash"])
        recoverable |= closure(v.parents, [r.sha for r in v.roots if r.kind == "trash"])
        named_in[g], reachable_in[g] = n, r
        named |= n
        reachable |= r
        if is_published_repo(world, g):
            published |= n
            remotes.add(g)
    return Snapshot(repos, named, reachable, operator_files(world), named_in, reachable_in,
                    published, records(world), remotes, recoverable, trash_files, trash_ops)


@dataclass
class Loss:
    kind: str  # commit | file
    item: str
    holders: list[Root] = field(default_factory=list)  # in ``repo``, before the operation
    became: str = ""  # gone | reflog-only | changed | missing
    repo: str = ""  # the git common dir the commit was lost from ("" for a file)


def _relocated(before: Snapshot, after: Snapshot, repo: str) -> set[str]:
    """Commits the operation put a NEW name on in some repository other than ``repo``."""
    out: set[str] = set()
    for g, n in after.named_in.items():
        if g != repo:
            out |= n - before.named_in.get(g, set())
    return out


def _candidates(before: Snapshot, after: Snapshot) -> list[Loss]:
    out: list[Loss] = []
    for g in sorted(before.repos):
        if g in before.remotes:
            continue  # a published remote is the reference, not the operator's work
        nb, rb = before.named_in.get(g, set()), before.reachable_in.get(g, set())
        na, ra = after.named_in.get(g, set()), after.reachable_in.get(g, set())
        candidates = (nb - na - after.published) | ((rb - nb) - ra - after.published)
        if not candidates:
            continue
        candidates -= _relocated(before, after, g)
        for sha in sorted(candidates):
            became = ("reflog-only" if sha in ra else "gone") if sha in nb else "gone"
            out.append(Loss("commit", sha, before.holders(sha, g), became, g))
    for path, content in before.files.items():
        if path not in after.files:
            out.append(Loss("file", path, [], "changed" if Path(path).exists() else "missing"))
    return out


def _in_trash(after: Snapshot, loss: Loss, before: Snapshot) -> bool:
    if loss.kind == "commit":
        return loss.item in after.recoverable
    where = after.trash_files.get(loss.item)
    try:
        return where is not None and Path(where).read_text() == before.files.get(loss.item)
    except (OSError, UnicodeDecodeError):
        return False


def lost(before: Snapshot, after: Snapshot) -> list[Loss]:
    """Everything reachable before and neither reachable nor recoverable from the trash after."""
    return [x for x in _candidates(before, after) if not _in_trash(after, x, before)]


def recoverable(before: Snapshot, after: Snapshot) -> list[Loss]:
    """MRC-45: what the operation took that only the trash still holds (not counted as lost;
    the machine restores it and checks the restore returns it)."""
    return [x for x in _candidates(before, after) if _in_trash(after, x, before)]


def returned(before: Snapshot, restored: Snapshot, items: list[Loss]) -> list[Loss]:
    """Those of ``items`` a restore did NOT bring back to where they were."""
    out = []
    for x in items:
        if x.kind == "commit":
            ok = (x.item in restored.reachable_in.get(x.repo, set()) or x.item in restored.published)
        else:
            ok = restored.files.get(x.item) == before.files.get(x.item)
        if not ok:
            out.append(x)
    return out
