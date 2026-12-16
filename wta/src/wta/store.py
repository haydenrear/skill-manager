"""Reading a repo store from its files.

A store is a git repository's common directory: a bare store the engine made (it holds
``wta/store.json``), or any repository whose worktrees the engine is asked to act on. Refs are
read from the files themselves, not from ``git for-each-ref``: for-each-ref skips a ref it cannot
read with a warning and exit 0 (MAN3-1), and the engine must name that ref instead.

What is read:

  refs           packed-refs and loose refs/**; an unreadable or garbage loose ref is BAD
  registrations  the main worktree (a non-bare repository) and every worktrees/<id>: its
                 recorded directory, whether it exists, its lock and its HEAD
  records        wta/homes/<home-id>.json, the engine's own record of each home's checkout
  locks          git's own lock files (index.lock, packed-refs.lock, ...)

MRC-49: nothing here judges work. Reflogs and the stash are not read: the engine names what it
will delete and the agent decides (design announce-then-delete.md).
"""

from __future__ import annotations

import json
import os
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from wta import git
from wta.cases import WtaCase
from wta.outcome import refuse

SHA = re.compile(r"^[0-9a-f]{40}(?:[0-9a-f]{24})?$")
NAMESPACE = "refs/heads/home/"


def norm(p: str | Path) -> Path:
    return Path(os.path.realpath(str(p)))


def ident(p: str | Path) -> tuple[int, int] | None:
    """A path's file identity (st_dev, st_ino), following symlinks; None when nothing is there or
    it cannot be stat'ed. MRC-56 (R2G-E2): paths are compared by identity, never as text -- on a
    case-insensitive or normalising file system (APFS) two spellings name one directory."""
    try:
        st = os.stat(p)
    except (OSError, ValueError):
        return None
    return (st.st_dev, st.st_ino)


def same(a: str | Path | None, b: str | Path | None) -> bool:
    """``a`` and ``b`` name the same file: by identity when both exist, else (neither can be
    stat'ed, e.g. both are gone) by their resolved text."""
    if a is None or b is None:
        return False
    ia, ib = ident(a), ident(b)
    if ia is not None and ib is not None:
        return ia == ib
    if ia is None and ib is None:
        return norm(a) == norm(b)
    return False


@dataclass
class Registration:
    id: str  # admin directory name; "" for the main worktree
    admin: Path  # this worktree's git dir
    path: Path | None  # the recorded working-tree directory
    exists: bool
    locked: str | None
    head: str | None  # "ref: refs/heads/..." or a sha; None when unreadable
    main: bool = False
    relative: bool = False
    #: every branch git itself counts as checked out here (MRC-51, R2E-E3): HEAD's, and the
    #: branch a rebase or bisect in progress will write back, and a rebase's --update-refs
    holds: list[str] = field(default_factory=list)
    #: why git's "checked out" cannot be read for this worktree (HEAD or a rebase/bisect file
    #: unreadable, R2E-E5); None when it can
    unreadable: str | None = None

    @property
    def ident(self) -> str:
        """This registration's identity (MRC-51, R2E-E4): its admin directory and the ``.git`` file
        it names, never its id alone (git reuses a freed id for the next worktree at any path)."""
        return f"{self.admin}\n{self.path / '.git' if self.path is not None else None}"

    @property
    def label(self) -> str:
        return str(self.path) if self.path else f"<registration {self.id}>"

    @property
    def branch(self) -> str | None:
        if self.head and self.head.startswith("ref:"):
            return self.head[4:].strip()
        return None

    @property
    def detached(self) -> str | None:
        return self.head if self.head and SHA.match(self.head) else None


@dataclass
class Record:
    home_id: str
    file: Path
    data: dict[str, Any] | None
    error: str = ""

    @property
    def checkout(self) -> Path | None:
        c = (self.data or {}).get("checkout")
        return norm(c) if c else None

    @property
    def home(self) -> Path | None:
        h = (self.data or {}).get("home")
        return norm(h) if h else None


@dataclass
class Store:
    common: Path
    bare: bool
    managed: bool
    refs: dict[str, str] = field(default_factory=dict)
    symrefs: dict[str, str] = field(default_factory=dict)
    bad_refs: dict[str, str] = field(default_factory=dict)
    registrations: list[Registration] = field(default_factory=list)
    records: dict[str, Record] = field(default_factory=dict)
    locks: list[str] = field(default_factory=list)

    @property
    def wta_dir(self) -> Path:
        return self.common / "wta"

    def registration_at(self, path: Path) -> Registration | None:
        for r in self.registrations:
            if r.path is not None and same(r.path, path):
                return r
        return None

    def registration_id(self, rid: str) -> Registration | None:
        return next((r for r in self.registrations if r.id == rid), None)

    def record_for(self, reg: Registration) -> Record | None:
        if reg.path is None:
            return None
        for rec in self.records.values():
            if rec.data is not None and rec.checkout is not None and same(rec.checkout, reg.path):
                return rec
        return None

    def namespace_refs(self, home_id: str) -> list[str]:
        pre = f"{NAMESPACE}{home_id}/"
        return sorted(n for n in [*self.refs, *self.bad_refs] if n.startswith(pre))

    def namespaces(self) -> list[str]:
        out = set()
        for n in [*self.refs, *self.bad_refs]:
            if n.startswith(NAMESPACE):
                rest = n[len(NAMESPACE):]
                if "/" in rest:
                    out.add(rest.split("/", 1)[0])
        return sorted(out)

    def stale(self) -> list[Registration]:
        return [r for r in self.registrations if not r.main and not r.exists]

    def remedy_fill(self, checkout: str = "") -> dict[str, str]:
        return {"store": str(self.common), "checkout": checkout}


# ---------------------------------------------------------------------- reading


def present(p: Path) -> bool:
    """Whether something is at ``p``, raising OSError when that cannot be said (MRC-53: an
    unsearchable parent directory; ``os.path.lexists`` answers False there, and pathlib raises)."""
    try:
        os.lstat(p)
    except (FileNotFoundError, NotADirectoryError):
        return False
    return True


def _read(p: Path) -> tuple[str | None, str]:
    try:
        return p.read_text(errors="replace"), ""
    except OSError as exc:
        return None, f"{type(exc).__name__}: {exc.strerror or exc}"


def _walk_files(top: Path) -> tuple[list[Path], list[tuple[Path, str]]]:
    files: list[Path] = []
    errors: list[tuple[Path, str]] = []

    def onerror(exc: OSError) -> None:
        errors.append((Path(exc.filename or top), f"{type(exc).__name__}: {exc.strerror}"))

    if not top.is_dir():
        return files, errors
    for dirpath, _, filenames in os.walk(top, onerror=onerror):
        for f in filenames:
            files.append(Path(dirpath) / f)
    return sorted(files), errors


def _resolve_gitdir_file(holder: Path, value: str) -> tuple[Path, bool]:
    value = value.strip()
    if value.startswith("gitdir:"):
        value = value[len("gitdir:"):].strip()
    p = Path(value)
    relative = not p.is_absolute()
    if relative:
        p = holder.parent / p
    return norm(p), relative


def locate(path: str | Path) -> Path:
    """The common git dir of the repository at ``path`` (a checkout, a store, or a git dir).

    Refuses WTA-NOT-INSTALLED when nothing is there, WTA-WT-ORPHANED when ``path`` is a
    worktree whose registration is gone, WTA-REPO-UNREADABLE when git cannot read it."""
    p = Path(path)
    try:
        here = present(p) and os.path.exists(p)
        dotgit_file = (p / ".git").is_file() if here else False
    except OSError as exc:
        raise refuse(WtaCase.REPO_UNREADABLE, str(p), f"cannot be read: {type(exc).__name__}: {exc.strerror or exc}",
                     checkout=str(p))
    if not here:
        raise refuse(WtaCase.NOT_INSTALLED, str(p), "no file or directory at this path",
                     checkout=str(p), store=str(p))
    dotgit = p / ".git"
    if dotgit_file:
        text, err = _read(dotgit)
        if text is None:
            raise refuse(WtaCase.REPO_UNREADABLE, str(p), f".git file unreadable: {err}", checkout=str(p))
        target, _ = _resolve_gitdir_file(dotgit, text.splitlines()[0] if text else "")
        if not target.exists():
            raise refuse(WtaCase.WT_ORPHANED, str(p), f".git points at {target}, which does not exist",
                         checkout=str(p), store=str(target.parent.parent) if target.parent.name == "worktrees" else "")
    both = git.run(["rev-parse", "--path-format=absolute", "--git-common-dir", "--show-toplevel"], cwd=p)
    lines = both.out.strip().splitlines() if both.code == 0 else []
    if len(lines) == 2 and lines[0] and lines[1]:
        if norm(lines[1]) != norm(p):
            raise refuse(WtaCase.NOT_INSTALLED, str(p),
                         f"not a checkout: the directory lies inside the repository at {lines[1]}",
                         checkout=str(p))
        return norm(lines[0])
    r = git.run(["rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=p)
    if r.code != 0:
        if dotgit.exists() or (p / "HEAD").exists():
            raise refuse(WtaCase.REPO_UNREADABLE, str(p), r.err.strip()[:400], checkout=str(p))
        has_files = any(p.iterdir()) if p.is_dir() else True
        if has_files:
            raise refuse(WtaCase.REPO_UNREADABLE, str(p), "the directory holds files but no git repository",
                         checkout=str(p))
        raise refuse(WtaCase.NOT_INSTALLED, str(p), "an empty directory, no git repository", checkout=str(p))
    common = norm(r.out.strip())
    top = git.run(["rev-parse", "--path-format=absolute", "--show-toplevel"], cwd=p)
    if top.code == 0 and top.out.strip() and norm(top.out.strip()) != norm(p):
        raise refuse(WtaCase.NOT_INSTALLED, str(p),
                     f"not a checkout: the directory lies inside the repository at {top.out.strip()}",
                     checkout=str(p))
    return common


def load(common: Path) -> Store:
    common = norm(common)
    cfg = git.run(["config", "--file", str(common / "config"), "--get", "core.bare"])
    bare = cfg.out.strip() == "true"
    st = Store(common=common, bare=bare, managed=(common / "wta" / "store.json").is_file())
    _read_refs(st)
    _read_registrations(st)
    _read_records(st)
    _read_locks(st)
    return st


def _read_refs(st: Store) -> None:
    packed, err = _read(st.common / "packed-refs")
    if packed is None and (st.common / "packed-refs").exists():
        st.bad_refs["packed-refs"] = err
    for line in (packed or "").splitlines():
        parts = line.split()
        if len(parts) == 2 and SHA.match(parts[0]):
            st.refs[parts[1]] = parts[0]
    files, errors = _walk_files(st.common / "refs")
    for d, e in errors:
        st.bad_refs[str(d.relative_to(st.common))] = e
    for f in files:
        name = str(f.relative_to(st.common))
        if name.endswith(".lock"):
            st.locks.append(str(f))
            continue
        text, e = _read(f)
        value = (text or "").strip()
        if text is None:
            st.bad_refs[name] = e
            st.refs.pop(name, None)
        elif SHA.match(value):
            st.refs[name] = value
        elif value.startswith("ref:"):
            st.symrefs[name] = value[4:].strip()
            st.refs.pop(name, None)
        else:
            st.bad_refs[name] = f"holds {value[:40]!r}, not an object name"
            st.refs.pop(name, None)


def _head(admin: Path, st: Store, label: str) -> str | None:
    text, e = _read(admin / "HEAD")
    value = (text or "").strip()
    if text is None:
        st.bad_refs[f"HEAD of {label}"] = e
        return None
    if value.startswith("ref:") or SHA.match(value):
        return value
    st.bad_refs[f"HEAD of {label}"] = f"holds {value[:40]!r}"
    return None


#: where git keeps the branch a rebase in progress will write back (wt_status_check_rebase)
REBASE_HEADS = ("rebase-merge/head-name", "rebase-apply/head-name")


def _held(reg: Registration, st: Store) -> None:
    """The branches git itself counts as checked out in ``reg`` (git's branch_checked_out():
    ``git branch -D`` refuses each). ``git for-each-ref --format=%(worktreepath)`` reads HEAD
    only, so a rebase or bisect in progress (HEAD detached) would be missed: these are read from
    the same files git reads. A file that exists but cannot be read makes the worktree
    ``unreadable``: its "checked out" is not known, and the planners refuse rather than guess."""
    bad: list[str] = []
    if reg.head is None:
        bad.append("HEAD")
    elif reg.branch:
        reg.holds.append(reg.branch)
    for rel in (*REBASE_HEADS, "BISECT_START", "rebase-merge/update-refs"):
        f = reg.admin / rel
        # MRC-53 (R2F-E2): lexists() answers False on EACCES (an unsearchable rebase-merge/), which
        # read as "no rebase". Only a path that is proven absent is absent; any other error is unreadable.
        try:
            os.lstat(f)
        except (FileNotFoundError, NotADirectoryError):
            continue
        except OSError as exc:
            bad.append(rel)
            st.bad_refs[f"{rel} of {reg.label}"] = f"{type(exc).__name__}: {exc.strerror or exc}"
            continue
        text, e = _read(f)
        if text is None:
            bad.append(rel)
            st.bad_refs[f"{rel} of {reg.label}"] = e
            continue
        if rel == "BISECT_START":  # the branch name bisect started from (or a sha: nothing held)
            name = text.strip()
            if name and not SHA.match(name):
                reg.holds.append(name if name.startswith("refs/") else "refs/heads/" + name)
        elif rel.endswith("update-refs"):  # <ref>, <before>, <after>, repeated
            reg.holds += [x.strip() for x in text.splitlines()[0::3] if x.strip().startswith("refs/")]
        elif text.strip().startswith("refs/"):
            reg.holds.append(text.strip())
    if bad:
        reg.unreadable = ", ".join(bad) + " cannot be read"


def reread_registrations(st: Store) -> list[Registration]:
    """The registrations as they are on disk now: read again from their files, no subprocess
    (the branch step reads them right before ``update-ref -d``)."""
    fresh = Store(common=st.common, bare=st.bare, managed=st.managed)
    _read_registrations(fresh)
    return fresh.registrations


def gitfile_target(checkout: Path) -> Path | None:
    """Where ``<checkout>/.git`` points when it is a gitdir file; None when it is not one."""
    dotgit = checkout / ".git"
    try:
        if dotgit.is_symlink() or not dotgit.is_file():
            return None
    except OSError:  # cannot be read: not a gitdir file this engine can follow
        return None
    text, _ = _read(dotgit)
    if not text or not text.strip():
        return None
    target, _ = _resolve_gitdir_file(dotgit, text.splitlines()[0])
    return target


def worktree_state(common: Path, rid: str, path: Path) -> str:
    """What is at a registered worktree's path (MRC-51, R2E-E1; the model's ``dir``):

      present  its ``.git`` file points into this store's ``worktrees/<id>``, and that admin
               directory, while it exists, points back at that ``.git`` file;
      missing  nothing is at the path;
      foreign  something else is: another store's worktree, a plain directory, a copy.

    Raises OSError when what is at the path cannot be read (MRC-53): never "missing" on a guess."""
    if not present(path):
        return "missing"
    present(Path(path) / ".git")  # raises when the directory cannot be searched
    admin = norm(common / "worktrees" / rid)
    if not same(gitfile_target(path), admin):
        return "foreign"
    if admin.is_dir():
        back, _ = _read(admin / "gitdir")
        if back is None or not back.strip() or not same(_resolve_gitdir_file(admin / "gitdir", back.strip())[0],
                                                         Path(path) / ".git"):
            return "foreign"
    return "present"


def admin_points_at(admin: Path, path: Path) -> bool:
    """``admin`` is the registration of the worktree at ``path``: its gitdir names ``path/.git``."""
    back, _ = _read(admin / "gitdir")
    if back is None or not back.strip():
        return False
    return same(_resolve_gitdir_file(admin / "gitdir", back.strip())[0], Path(path) / ".git")


def _read_registrations(st: Store) -> None:
    if not st.bare and st.common.name == ".git":
        main = Registration("", st.common, norm(st.common.parent), st.common.parent.is_dir(), None,
                            _head(st.common, st, str(st.common.parent)), main=True)
        _held(main, st)
        st.registrations.append(main)
    wroot = st.common / "worktrees"
    if not wroot.is_dir():
        return
    for d in sorted(wroot.iterdir()):
        if not d.is_dir():
            continue
        gtext, _ = _read(d / "gitdir")
        path = None
        relative = False
        exists = False
        if gtext is not None and gtext.strip():
            gitfile, relative = _resolve_gitdir_file(d / "gitdir", gtext.strip())
            path = gitfile.parent
            try:
                exists = present(gitfile)
            except OSError:  # behind a directory that cannot be searched: not proven gone, so not stale
                exists = True
        locked_text, _ = _read(d / "locked")
        locked = None if not (d / "locked").exists() else (locked_text or "").strip() or "(no reason given)"
        reg = Registration(d.name, norm(d), path, exists, locked, None, relative=relative)
        reg.head = _head(d, st, reg.label)
        _held(reg, st)
        st.registrations.append(reg)


def _read_records(st: Store) -> None:
    d = st.wta_dir / "homes"
    if not d.is_dir():
        return
    for f in sorted(d.glob("*.json")):
        hid = f.stem
        text, e = _read(f)
        if text is None:
            st.records[hid] = Record(hid, f, None, e)
            continue
        try:
            data = json.loads(text)
            if not isinstance(data, dict) or data.get("home_id") != hid:
                raise ValueError("not a wta home record")
            st.records[hid] = Record(hid, f, data)
        except ValueError as exc:
            st.records[hid] = Record(hid, f, None, f"cannot be parsed: {exc}")


def _read_locks(st: Store) -> None:
    for name in ("index.lock", "packed-refs.lock", "HEAD.lock", "config.lock", "shallow.lock"):
        if (st.common / name).exists():
            st.locks.append(str(st.common / name))
    for reg in st.registrations:
        if not reg.main and (reg.admin / "index.lock").exists():
            st.locks.append(str(reg.admin / "index.lock"))
        if not reg.main and (reg.admin / "HEAD.lock").exists():
            st.locks.append(str(reg.admin / "HEAD.lock"))


def write_record(st: Store, home_id: str, data: dict[str, Any]) -> None:
    d = st.wta_dir / "homes"
    d.mkdir(parents=True, exist_ok=True)
    tmp = d / f".{home_id}.json.tmp"
    tmp.write_text(json.dumps({"schema": 1, "home_id": home_id, **data}, indent=2, sort_keys=True) + "\n")
    os.replace(tmp, d / f"{home_id}.json")


def drop_record(st: Store, home_id: str) -> None:
    f = st.wta_dir / "homes" / f"{home_id}.json"
    if f.exists():
        f.unlink()
