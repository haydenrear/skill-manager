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
        p = norm(path)
        for r in self.registrations:
            if r.path is not None and norm(r.path) == p:
                return r
        return None

    def registration_id(self, rid: str) -> Registration | None:
        return next((r for r in self.registrations if r.id == rid), None)

    def record_for(self, reg: Registration) -> Record | None:
        if reg.path is None:
            return None
        for rec in self.records.values():
            if rec.data is not None and rec.checkout == norm(reg.path):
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
    if not p.exists():
        raise refuse(WtaCase.NOT_INSTALLED, str(p), "no file or directory at this path",
                     checkout=str(p), store=str(p))
    dotgit = p / ".git"
    if dotgit.is_file():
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


def _read_registrations(st: Store) -> None:
    if not st.bare and st.common.name == ".git":
        main = Registration("", st.common, norm(st.common.parent), st.common.parent.is_dir(), None,
                            _head(st.common, st, str(st.common.parent)), main=True)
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
            exists = gitfile.exists()
        locked_text, _ = _read(d / "locked")
        locked = None if not (d / "locked").exists() else (locked_text or "").strip() or "(no reason given)"
        reg = Registration(d.name, norm(d), path, exists, locked, None, relative=relative)
        reg.head = _head(d, st, reg.label)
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
