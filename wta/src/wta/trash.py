"""The trash: what a destructive verb deletes, kept recoverable (MRC-45), and judged before it
is emptied (MRC-47).

close-out, release, remove and prune (and adopt, where it replaces a registration) never
rmtree a directory or drop a ref outright:

  a directory is RENAMED into ``<trash-root>/<op-id>/items/<n>-<name>``. A rename is atomic
              and keeps everything (open files, mtimes, nested repositories). When the rename
              would cross devices the verb refuses WTA-TRASH-CROSS-DEVICE before it changes
              anything: a copy-then-delete is not atomic, so it is never done;
  a ref       is moved to ``refs/wta-trash/<op-id>/<ref>`` in its own store, compare-and-swap:
              the trash ref is created first, then ``update-ref -d <ref> <judged-old>`` -- a ref
              that moved since the judgement is not deleted (WTA-CHANGED-DURING-OP). Its reflog
              is copied beside the manifest;
  a file      the engine rewrites or drops (a home record, an abandoned journal) is kept in the
              manifest, with what replaced it.

Every operation writes ``<trash-root>/<op-id>/manifest.json`` before each item moves, so an
interrupted move is still listed. The trash root:

  a bare store the engine made  ``<store-root>/trash`` (beside the store, outside every home)
  any other store               ``<git-dir>/wta/trash`` (MRC-47: a bare store outside a store
                                root keeps its trash under its own git dir)
  close-out                     ``--trash-root``, else the first store outside the home's root,
                                else ``<home's parent>/.wta-trash`` -- never inside what is deleted.

MRC-47 (the step-2c review):

  * ONE INDEX per store root (``<default trash root>/index.json``) lists every other trash root
    an operation on that store used (``--trash-root``, close-out's roots), so ``trash list`` and
    ``prune --trash`` with ``--store S`` see them all -- and touch only S's entries;
  * ``check`` tests what the act needs before anything changes: the trash root RESOLVED is
    outside everything deleted; the device of the resolved root (stat, not lstat on a symlink);
    that every directory moved can be renamed out of its parent and the root can be created.
    A failure is WTA-OP-PRECONDITION-FAILED (or WTA-TRASH-CROSS-DEVICE), also under --check;
  * ``prune --trash`` JUDGES each entry it would delete with the custody judgement release uses
    (judge_entry): commits reachable only from the entry's refs or directories (branches,
    detached HEADs, stashes, reflogs), uncommitted/untracked/ignored files in a trashed
    checkout, operator files in a trashed home -- against the surviving store and the remotes.
    An entry holding the only copy of anything is kept (WTA-TRASH-HOLDS-WORK) unless --force;
  * ``trash restore`` judges its destination: an item whose store is gone, or is not the store
    recorded (device and inode), is blocked; a store's parent directories are never created;
    the current reflog of a re-created ref is kept, the trashed one added before it.

Trash is not custody: ``refs/wta-trash/*`` are not read as roots (store.load skips them), so a
trashed ref never makes a later loss look held, and they are never advertised as published.
"""

from __future__ import annotations

import json
import os
import re
import secrets
import shutil
import time
from contextlib import ExitStack
from pathlib import Path
from typing import Any

from wta import git
from wta.cases import WtaCase
from wta.outcome import Finding, Report, Stop, refuse
from wta.store import norm

from wta.store import TRASH_REFS  # noqa: E402 - one definition, read by store.load too

MANIFEST = "manifest.json"
INDEX = "index.json"
DEFAULT_OLDER_THAN_DAYS = 14.0
#: a home's journal of a close-out in progress (ops.Act); never an operator file
HOME_JOURNAL = ".wta-journal.json"
CREATING = re.compile(r"^\.(?P<name>.+)\.wta-creating-(?P<pid>\d+)-[0-9a-f]+$")


def root_for(common: Path, bare: bool, managed: bool | None = None) -> Path:
    """The trash root of a store: beside a bare store the engine made (its store root), inside
    the git dir of any other (MRC-47: a bare store outside a store root keeps its own)."""
    common = norm(common)
    if managed is None:
        managed = (common / "wta" / "store.json").is_file()
    return common.parent / "trash" if (bare and managed) else common / "wta" / "trash"


def store_id(common: Path | str) -> str | None:
    """Which store this is, beyond its path: the device and inode of its git dir. A rename (the
    trash) keeps both; a store re-created at the same path has another inode."""
    try:
        st = os.stat(common)
    except OSError:
        return None
    return f"{st.st_dev}:{st.st_ino}"


def _existing(p: Path) -> Path:
    p = Path(p)
    while not os.path.lexists(p) and p != p.parent:
        p = p.parent
    return p


def _dev(p: Path) -> int:
    """The device a rename INTO ``p`` lands on: the nearest existing ancestor of the RESOLVED
    path, stat()ed (MRC-47, R2C-E5: lstat on a symlink read the link's own device)."""
    return os.stat(_existing(norm(p))).st_dev


def _src_dev(p: Path) -> int:
    """The device a rename OF ``p`` starts on: ``p`` itself (a symlink moves as a link) in its
    resolved parent."""
    p = Path(os.path.abspath(p))
    return os.lstat(norm(p.parent) / p.name).st_dev


def same_device(a: Path, b: Path) -> bool:
    """Whether a rename from ``a`` into ``b`` stays on one filesystem (b may not exist yet)."""
    return _src_dev(a) == _dev(b)


def new_op_id(verb: str) -> str:
    return f"{time.strftime('%Y%m%dT%H%M%SZ', time.gmtime())}-{verb}-{os.getpid()}-{secrets.token_hex(3)}"


def _store_of(path: str | Path) -> str | None:
    """The store a path inside one belongs to, from its shape: ``<store>/worktrees/<id>`` or
    ``<store>/wta/homes/<h>.json`` (for manifests written before MRC-47 recorded it)."""
    p = Path(path)
    if p.parent.name == "worktrees":
        return str(p.parent.parent)
    if p.parent.name == "homes" and p.parent.parent.name == "wta":
        return str(p.parent.parent.parent)
    return None


# ---------------------------------------------------------------------- the index


def index_path(common: Path, bare: bool, managed: bool | None = None) -> Path:
    return root_for(common, bare, managed) / INDEX


def _read_index(p: Path) -> list[str]:
    try:
        doc = json.loads(p.read_text())
        return [str(r) for r in doc.get("roots") or [] if isinstance(r, str)]
    except (OSError, ValueError, AttributeError):
        return []


def register_root(common: Path, root: Path) -> None:
    """Name ``root`` in the index of ``common``'s store root, when it is not that store's own."""
    common = norm(common)
    if not common.is_dir():
        return
    bare = git.run(["config", "--file", str(common / "config"), "--get", "core.bare"]).out.strip() == "true"
    default = root_for(common, bare)
    root = norm(root)
    if root == norm(default):
        return
    p = default / INDEX
    roots = _read_index(p)
    if str(root) in roots:
        return
    try:
        p.parent.mkdir(parents=True, exist_ok=True)
        tmp = p.parent / f".{INDEX}.{os.getpid()}.tmp"
        tmp.write_text(json.dumps({"wta_trash_index": 1, "roots": sorted({*roots, str(root)})}, indent=1) + "\n")
        os.replace(tmp, p)
    except OSError:
        pass  # the entry is still listed with --root; the index is a convenience, never custody


class Trash:
    """One operation's trash entry. Nothing is written until the first item moves (or an act
    writes its plan, ops.Act)."""

    def __init__(self, root: Path, verb: str, argv: list[str] | None = None,
                 stores: list[Path] | None = None) -> None:
        # MRC-47 (R2C-E2): resolved even when it does not exist yet (realpath resolves the
        # existing prefix), so a root spelled through a symlink compares with resolved victims.
        self.root = norm(root)
        self.verb = verb
        self.op_id = new_op_id(verb)
        self.dir = self.root / self.op_id
        self.items: list[dict[str, Any]] = []
        self.argv = list(argv or [])
        self.created = time.time()
        self.stores = [str(norm(s)) for s in (stores or [])]
        self.act: dict[str, Any] | None = None
        self._registered = False

    @classmethod
    def load(cls, root: Path, op_id: str) -> "Trash":
        """The entry ``op_id`` under ``root``, to go on adding to it (an act being resumed)."""
        d, doc = _find(norm(root), op_id)
        t = cls(norm(root), doc.get("verb") or "?", doc.get("argv") or [])
        t.op_id, t.dir = op_id, d
        t.items = list(doc.get("items") or [])
        t.created = float(doc.get("created") or time.time())
        t.stores = list(doc.get("stores") or [])
        t.act = doc.get("act")
        return t

    # ------------------------------------------------------------------ judge phase

    def check(self, paths: list[Path], subject: str = "") -> list[Finding]:
        """What every move into this trash root needs, tested before anything changes (and under
        --check): the root, RESOLVED, is not inside a directory the act deletes; the rename
        stays on one device; each directory can be renamed out of its parent; the root can be
        created. MRC-47 (R2C-E2, E2b, E5)."""
        out: list[Finding] = []
        root = self.root
        anc = _existing(root)
        for p in paths:
            if not os.path.lexists(p):
                continue
            rp = norm(p)
            if root == rp or root.is_relative_to(rp):
                out.append(Finding(WtaCase.OP_PRECONDITION_FAILED, str(p), f"the trash root {root} lies inside "
                                   f"{rp}, which this operation deletes", {"checkout": str(p)}))
                continue
            try:
                xdev = not same_device(Path(p), root)
            except OSError as exc:
                out.append(Finding(WtaCase.OP_PRECONDITION_FAILED, str(p), f"cannot stat {p} or {anc}: {exc}",
                                   {"checkout": str(p)}))
                continue
            if xdev:
                out.append(Finding(WtaCase.TRASH_CROSS_DEVICE, str(p), f"{p} and the trash root {root} (resolved; "
                                   f"its nearest existing directory {anc}) are on different filesystems; the "
                                   "engine never copies into the trash", {"checkout": str(p)}))
                continue
            parent = norm(Path(os.path.abspath(p)).parent)
            if not os.access(parent, os.W_OK | os.X_OK):
                out.append(Finding(WtaCase.OP_PRECONDITION_FAILED, str(p), f"{parent} is not writable, so {p} "
                                   "cannot be renamed out of it", {"checkout": str(p)}))
            elif os.path.isdir(p) and not os.path.islink(p) and not os.access(p, os.W_OK):
                out.append(Finding(WtaCase.OP_PRECONDITION_FAILED, str(p), f"{p} is not writable, so it cannot "
                                   "be renamed into another directory", {"checkout": str(p)}))
        if paths and not (os.path.isdir(anc) and os.access(anc, os.W_OK | os.X_OK)):
            out.append(Finding(WtaCase.OP_PRECONDITION_FAILED, str(root), f"the trash root {root} cannot be "
                               f"created or written: {anc} is not a writable directory", {"checkout": str(root)}))
        return out

    # ------------------------------------------------------------------ act phase

    def _write(self) -> None:
        if not self._registered:
            for s in self.stores:
                register_root(Path(s), self.root)
            self._registered = True
        self.dir.mkdir(parents=True, exist_ok=True)
        doc = {"wta_trash": 1, "op_id": self.op_id, "verb": self.verb, "argv": self.argv, "created": self.created,
               "root": str(self.root), "stores": self.stores,
               "store_ids": {s: store_id(s) for s in self.stores if Path(s).is_dir()} or None,
               "items": self.items}
        if self.act is not None:
            doc["act"] = self.act
        tmp = self.dir / f".{MANIFEST}.tmp"
        tmp.write_text(json.dumps(doc, indent=1) + "\n")
        os.replace(tmp, self.dir / MANIFEST)

    def move_dir(self, src: Path, what: str, *, dest_rel: str | None = None, store: str | Path | None = None) -> Path:
        """Rename ``src`` into the trash. The manifest names it before it moves. ``store``: the
        store a directory inside one belongs to (restore judges it); ``dest_rel``: where an act's
        plan put it (so a resumed act finds it)."""
        src = Path(os.path.abspath(src))
        dest_rel = dest_rel or f"items/{len(self.items)}-{src.name or 'dir'}"
        dest = self.dir / dest_rel
        item = next((it for it in self.items if it.get("to") == dest_rel), None)
        appended = item is None
        if item is None:
            item = {"kind": "dir", "what": what, "from": str(src), "to": dest_rel}
            st = str(norm(store)) if store else _store_of(src)
            if st:
                item["store"] = st
                item["store_id"] = store_id(st)
            self.items.append(item)
            self._write()
        dest.parent.mkdir(parents=True, exist_ok=True)
        try:
            os.rename(src, dest)
        except OSError as exc:
            if appended:
                self.items.remove(item)
                self._write()
            raise refuse(WtaCase.OP_STEP_FAILED, f"move {src} into the trash", f"rename to {dest}: {exc}")
        return dest

    def move_ref(self, common: Path, ref: str, old: str) -> None:
        """Move ``ref`` (judged at ``old``) to refs/wta-trash/<op-id>/<ref>: compare-and-swap.

        Refuses WTA-CHANGED-DURING-OP, leaving the ref where it is, when it no longer holds
        ``old``."""
        common = norm(common)
        trash_ref = f"{TRASH_REFS}{self.op_id}/{ref}"
        log = common / "logs" / ref
        saved = None
        if log.is_file():
            saved = f"reflogs/{len(self.items)}"
            (self.dir / "reflogs").mkdir(parents=True, exist_ok=True)
            shutil.copy2(log, self.dir / saved)
        item = {"kind": "ref", "store": str(common), "store_id": store_id(common), "ref": ref, "sha": old,
                "trash_ref": trash_ref, "reflog": saved}
        self.items.append(item)
        self._write()
        r = git.effect(["--git-dir", str(common), "update-ref", "-m", f"wta trash {self.op_id}", trash_ref, old, ""])
        if r.code != 0:
            self.items.remove(item)
            self._write()
            raise refuse(WtaCase.OP_STEP_FAILED, f"move {ref} into the trash", f"`{' '.join(r.argv)}` exited "
                         f"{r.code}: {r.err.strip()[:300]}")
        d = git.effect(["--git-dir", str(common), "update-ref", "-d", ref, old])
        if d.code != 0:
            git.effect(["--git-dir", str(common), "update-ref", "-d", trash_ref, old])
            self.items.remove(item)
            self._write()
            raise refuse(WtaCase.CHANGED_DURING_OP, ref, f"{ref} no longer holds the judged {old[:12]}: "
                         f"{d.err.strip()[:300]}", store=str(common), ref=ref)

    def keep_file(self, path: Path, replaced_by: str | None) -> None:
        """Keep a file's content before the operation rewrites (``replaced_by``) or drops it (None)."""
        try:
            content = path.read_text()
        except OSError:
            return
        item = {"kind": "file", "path": str(path), "content": content, "replaced_by": replaced_by}
        st = _store_of(path)
        if st:
            item["store"], item["store_id"] = st, store_id(st)
        self.items.append(item)
        self._write()

    def rewrite_file(self, path: Path, write) -> None:
        """Run ``write`` (which rewrites ``path``) keeping the content it replaced."""
        try:
            old = path.read_text()
        except OSError:
            old = None
        write()
        if old is None:
            return
        try:
            new = path.read_text()
        except OSError:
            new = None
        item = {"kind": "file", "path": str(path), "content": old, "replaced_by": new}
        st = _store_of(path)
        if st:
            item["store"], item["store_id"] = st, store_id(st)
        self.items.append(item)
        self._write()

    def summary(self) -> dict[str, Any] | None:
        if not self.items:
            return None
        return {"op_id": self.op_id, "root": str(self.root), "items": len(self.items)}


# ---------------------------------------------------------------------- reading the trash


def _ops(root: Path) -> list[tuple[Path, dict | None, str]]:
    out = []
    if not root.is_dir():
        return out
    for d in sorted(root.iterdir()):
        m = d / MANIFEST
        if not d.is_dir() or not m.is_file():
            continue
        try:
            doc = json.loads(m.read_text())
            if not isinstance(doc, dict) or doc.get("wta_trash") != 1:
                raise ValueError("not a wta trash manifest")
            out.append((d, doc, ""))
        except (OSError, ValueError) as exc:
            out.append((d, None, str(exc)))
    return out


def resolve_root(args: Any) -> Path:
    """The ONE root a command names: --root, else the store's own trash root."""
    roots, _ = resolve_roots(args)
    return roots[0]


def resolve_roots(args: Any) -> tuple[list[Path], Path | None]:
    """Every trash root a command reads, and the store whose entries it is limited to (None:
    all entries under --root). MRC-47: --store reads the store's own root and every root its
    index names."""
    if getattr(args, "root", None):
        return [norm(args.root)], None
    if not getattr(args, "store", None):
        raise refuse(WtaCase.USAGE_INVALID, "--store/--root", "name the store whose trash this is, or a trash root")
    from wta.ops import store_common
    from wta.store import load
    st = load(store_common(args.store))
    own = root_for(st.common, st.bare, st.managed)
    roots = [own] + [norm(r) for r in _read_index(own / INDEX) if norm(r) != own]
    return roots, st.common


def _belongs(doc: dict, common: Path) -> bool:
    """Whether trash entry ``doc`` holds anything of the store ``common``."""
    c = str(norm(common))
    if c in (doc.get("stores") or []):
        return True
    for it in doc.get("items") or []:
        st = it.get("store") or (_store_of(it["from"]) if it.get("kind") == "dir" else
                                 _store_of(it["path"]) if it.get("kind") == "file" else None)
        if st and str(norm(st)) == c:
            return True
        if it.get("kind") == "dir" and Path(it.get("from", "")) == Path(c):
            return True
    return False


def _entries(roots: list[Path], common: Path | None) -> list[tuple[Path, Path, dict | None, str]]:
    out = []
    seen: set[Path] = set()
    for root in roots:
        for d, doc, err in _ops(root):
            if d in seen:
                continue
            seen.add(d)
            if common is not None and doc is not None and not _belongs(doc, common):
                continue
            if common is not None and doc is None and root != roots[0]:
                continue  # an unreadable entry in a shared root may be anyone's: listed under its own --root
            out.append((root, d, doc, err))
    return out


def do_trash(args: Any, report: Report) -> None:
    if args.action == "list":
        roots, common = resolve_roots(args)
        _list(roots, common, report)
    else:
        if not args.op_id:
            raise refuse(WtaCase.USAGE_INVALID, "trash restore", "name the op id to restore (`wta trash list`)")
        roots, common = resolve_roots(args)
        for root in roots:
            if (root / args.op_id / MANIFEST).is_file():
                _restore(root, args.op_id, report)
                return
        _restore(roots[0], args.op_id, report)


def _bytes(p: Path) -> int:
    total = 0
    for dirpath, dirnames, filenames in os.walk(p, onerror=lambda e: None):
        for f in [*filenames, *dirnames]:
            try:
                total += os.lstat(os.path.join(dirpath, f)).st_size
            except OSError:
                pass
    return total


def _list(roots: list[Path], common: Path | None, report: Report) -> None:
    now = time.time()
    ops = []
    cache: dict[str, Any] = {}
    for root, d, doc, err in _entries(roots, common):
        if doc is None:
            ops.append({"op_id": d.name, "root": str(root), "readable": False, "error": err, "bytes": _bytes(d),
                        "holds_work": None})
            continue
        items = doc.get("items") or []
        work = judge_entry(root, d, doc, cache)
        ops.append({"op_id": doc.get("op_id", d.name), "root": str(root), "verb": doc.get("verb"),
                    "argv": doc.get("argv"), "created": doc.get("created"),
                    "age_days": round((now - float(doc.get("created") or now)) / 86400, 3),
                    "bytes": _bytes(d), "holds_work": bool(work), "work": work,
                    "act": (doc.get("act") or {}).get("status"),
                    "items": [{k: v for k, v in it.items() if k != "content"} for it in items]})
    ops.sort(key=lambda o: (o.get("created") or 0, o["op_id"]))
    report.result = {"root": str(roots[0]), "roots": [str(r) for r in roots],
                     "store": str(common) if common else None, "ops": ops,
                     "bytes": sum(o["bytes"] for o in ops)}


def _find(root: Path, op_id: str) -> tuple[Path, dict]:
    if "/" in op_id or op_id in ("", ".", ".."):
        raise refuse(WtaCase.USAGE_INVALID, op_id, "an op id is one directory name under the trash root")
    d = root / op_id
    if not (d / MANIFEST).is_file():
        known = ", ".join(x.name for x, _, _ in _ops(root)) or "none"
        raise refuse(WtaCase.NOT_INSTALLED, op_id, f"no trash entry {op_id} under {root}; entries: {known}")
    for x, doc, err in _ops(root):
        if x == d:
            if doc is None:
                raise refuse(WtaCase.REC_UNREADABLE, str(d / MANIFEST), f"the trash manifest cannot be read: {err}")
            return d, doc
    raise refuse(WtaCase.NOT_INSTALLED, op_id, f"no trash entry {op_id} under {root}")


def _ref_value(common: Path, ref: str) -> str | None:
    r = git.run(["--git-dir", str(common), "rev-parse", "-q", "--verify", f"{ref}^{{object}}"])
    return r.out.strip() if r.code == 0 and r.out.strip() else None


def _item_store(it: dict) -> str | None:
    if it.get("store"):
        return it["store"]
    if it.get("kind") == "dir":
        return _store_of(it["from"])
    if it.get("kind") == "file":
        return _store_of(it["path"])
    return None


def _restore(root: Path, op_id: str, report: Report) -> None:
    from wta.ops import store_lock
    d, doc = _find(root, op_id)
    restored = restore_entry(d, doc, op_id, store_lock)
    report.result = {"root": str(root), "op_id": op_id, "restored": restored}


def _holds_ref(entry: Path, ref: str, common: Path) -> bool:
    try:
        doc = json.loads((entry / "manifest.json").read_text())
    except (OSError, ValueError):
        return False
    return any(it.get("kind") == "ref" and it.get("ref") == ref and Path(it.get("store", "")) == common
               for it in doc.get("items") or [])


def restore_entry(d: Path, doc: dict, op_id: str, store_lock) -> list[str]:
    """Put back every item of entry ``d``; refuses (WTA-TRASH-RESTORE-BLOCKED) before restoring
    anything when an item's place is taken or its store is gone or another one (MRC-47, R2C-E6)."""
    items = doc.get("items") or []
    dirs = [it for it in items if it.get("kind") == "dir"]
    refs = [it for it in items if it.get("kind") == "ref"]
    files = [it for it in items if it.get("kind") == "file"]
    present = [it for it in dirs if os.path.lexists(d / it["to"])]
    coming_back = {str(Path(it["from"])) for it in present}

    def returns(common: Path) -> bool:
        return str(common) in coming_back or any(common.is_relative_to(Path(c)) for c in coming_back)

    blocked: list[Finding] = []

    def judge_store(it: dict, subject: str, fill: dict[str, str]) -> bool:
        s = _item_store(it)
        if not s:
            return True
        common = Path(s)
        if returns(common) and not common.is_dir():
            return True
        if not common.is_dir():
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, subject, f"its store {common} is gone; restore "
                                   "the entry that removed it first (`wta trash list`)", {"store": str(common), **fill}))
            return False
        want = it.get("store_id")
        if want and store_id(common) != want:
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, subject, f"{common} is not the store this item was "
                                   f"taken from (it was {want}, it is {store_id(common)}): it was replaced",
                                   {"store": str(common), **fill}))
            return False
        return True

    for it in present:
        src, dst = d / it["to"], Path(it["from"])
        if os.path.lexists(dst):
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, str(dst), f"{dst} exists again; the trashed "
                                   f"{it.get('what', 'directory')} is at {src}", {"checkout": str(dst)}))
            continue
        if not judge_store(it, str(dst), {"checkout": str(dst)}):
            continue
        if it.get("what") in ("store", "repository", "home") and not dst.parent.is_dir() \
                and not returns(dst.parent):
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, str(dst), f"the directory it was in, {dst.parent}, "
                                   "is gone; the engine does not create it", {"checkout": str(dst)}))
        # A worktree registration whose branch a LATER operation took: restored alone, its
        # checkout would have no HEAD. Restore the entry holding the branch first.
        head = src / "HEAD"
        if (src / "gitdir").is_file() and head.is_file():
            text = head.read_text(errors="replace").strip()
            branch = text[len("ref: "):] if text.startswith("ref: ") else None
            common = Path(_item_store(it) or src)
            if branch and common.is_dir() and _ref_value(common, branch) is None \
                    and not any(r.get("ref") == branch for r in refs):
                holder = [e.name for e in sorted(d.parent.iterdir()) if e != d and _holds_ref(e, branch, common)]
                blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, str(dst), f"its branch {branch} is gone"
                                       + (f"; it is in trash entry {', '.join(holder)}: restore that first"
                                          if holder else " and no trash entry holds it"),
                                       {"checkout": str(dst), "ref": branch}))
    for it in refs:
        common = Path(it["store"])
        if not judge_store(it, it["ref"], {"ref": it["ref"]}):
            continue
        if common.is_dir():
            cur = _ref_value(common, it["ref"])
            if cur is not None and cur != it["sha"]:
                blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, it["ref"], f"{it['ref']} now holds {cur[:12]}, "
                                       f"not the trashed {it['sha'][:12]}", {"store": str(common), "ref": it["ref"]}))
    for it in files:
        p = Path(it["path"])
        if not judge_store(it, str(p), {"checkout": str(p)}):
            continue
        now = p.read_text() if p.is_file() else None
        if now is not None and now != it.get("replaced_by") and now != it.get("content"):
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, str(p), "the file was changed after the operation",
                                   {"checkout": str(p)}))
    if blocked:
        raise Stop(blocked)
    restored: list[str] = []
    for it in reversed(present):
        src, dst = d / it["to"], Path(it["from"])
        if not os.path.lexists(src):
            continue
        if not dst.parent.is_dir():
            # Only ever a directory INSIDE a store that is there (worktrees/), or a checkout's
            # parent: never the parents of a store (judged above).
            dst.parent.mkdir(parents=True, exist_ok=True)
        os.rename(src, dst)
        restored.append(str(dst))
    with ExitStack() as locks:
        for common in sorted({it["store"] for it in refs}):
            if Path(common).is_dir():
                locks.enter_context(store_lock(Path(common)))
        for it in refs:
            common = Path(it["store"])
            if _ref_value(common, it["ref"]) != it["sha"]:
                r = git.effect(["--git-dir", str(common), "update-ref", "-m", f"wta trash restore {op_id}", it["ref"],
                                it["sha"], ""])
                if r.code != 0:
                    raise refuse(WtaCase.OP_STEP_FAILED, it["ref"], f"`{' '.join(r.argv)}` exited {r.code}: "
                                 f"{r.err.strip()[:300]}")
            if it.get("reflog") and (d / it["reflog"]).is_file():
                log = common / "logs" / it["ref"]
                log.parent.mkdir(parents=True, exist_ok=True)
                trashed = (d / it["reflog"]).read_text(errors="replace")
                # MRC-47: a re-created ref's current reflog is kept; the trashed (older) entries
                # go before it.
                current = log.read_text(errors="replace") if log.is_file() else ""
                if current and current.startswith(trashed):
                    pass
                else:
                    log.write_text(trashed + ("" if trashed.endswith("\n") or not trashed else "\n") + current)
            if _ref_value(common, it["trash_ref"]) is not None:
                git.effect(["--git-dir", str(common), "update-ref", "-d", it["trash_ref"], it["sha"]])
            restored.append(f"{common}:{it['ref']}")
        for it in files:
            p = Path(it["path"])
            if not p.parent.is_dir():
                p.parent.mkdir(parents=True, exist_ok=True)  # <store>/wta/homes in a store that is there
            p.write_text(it["content"])
            restored.append(str(p))
    _rmtree(d)
    return restored


# ---------------------------------------------------------------------- the judge (MRC-47)


def _looks_gitdir(p: Path) -> bool:
    return (p / "HEAD").is_file() and ((p / "objects").is_dir() or (p / "commondir").is_file())


def _translate(path: Path, entries: list[tuple[Path, dict]]) -> Path | None:
    """Where ``path`` is now: itself when it exists, else inside a trashed directory that was
    at (or above) it -- in this entry or another of the same roots."""
    if os.path.lexists(path):
        return path
    for d, doc in entries:
        for it in doc.get("items") or []:
            if it.get("kind") != "dir":
                continue
            frm = Path(it["from"])
            if path == frm or path.is_relative_to(frm):
                cand = d / it["to"] / path.relative_to(frm)
                if os.path.lexists(cand):
                    return cand
    return None


class _Judge:
    """What a trash entry holds that nothing surviving holds. Caches per store and remote."""

    def __init__(self, root: Path, cache: dict[str, Any]) -> None:
        self.root = root
        self.cache = cache

    def _store(self, common: Path):
        from wta.store import load
        key = f"store:{common}"
        if key not in self.cache:
            try:
                self.cache[key] = load(common)
            except Stop:
                self.cache[key] = None
        return self.cache[key]

    def _published(self, st, excluded: list[Path]) -> tuple[set[str], dict[str, str]]:
        from wta import custody
        key = f"pub:{st.common}"
        if key not in self.cache:
            self.cache[key] = custody.confirmed_published(st, sorted({*custody.excluded_paths(st), *excluded}))
        return self.cache[key]

    def commits(self, objects_at: Path, tips: list[tuple[str, str]], held_locally: bool) -> list[dict]:
        """The commits ``tips`` (sha, what) reach that nothing surviving holds. ``objects_at``:
        the repository holding their objects. ``held_locally``: it is a surviving store, whose
        own roots hold; otherwise (a store in the trash) only its remotes can."""
        from wta import custody
        st = self._store(objects_at)
        if st is None:
            return [{"kind": "cannot-judge", "path": str(objects_at), "why": "its repository cannot be read"}]
        shas = sorted({s for s, _ in tips})
        present = custody._present(st, set(shas))
        held = sorted({r.sha for r in st.roots} & custody._present(st, {r.sha for r in st.roots})) if held_locally else []
        lost = custody._rev_list(st, sorted(present), held)
        if not lost:
            return []
        pub, silent = self._published(st, [self.root])
        out = []
        for sha, what in tips:
            if sha not in present:
                continue
            only = custody._rev_list(st, [sha], sorted(set(held) | pub))
            if only:
                out.append({"kind": "commits", "via": what, "repo": str(st.common), "count": len(only),
                            "first": only[-1], "tip": sha,
                            **({"not_confirmed": sorted(silent.values())[:3]} if silent else {})})
        return out

    def worktree(self, wt: Path, gitdir: Path, common: Path, regenerable: dict[str, str],
                 trashed_refs: dict[str, str] | None = None) -> list[dict]:
        """Files in a trashed working tree that its HEAD does not hold."""
        import tempfile
        from wta.custody import digest
        shadow = None
        gd = gitdir
        head = (gitdir / "HEAD").read_text(errors="replace").strip() if (gitdir / "HEAD").is_file() else ""
        sym = head[4:].strip() if head.startswith("ref:") else None
        moved = sym is not None and _ref_value(common, sym) is None and sym in (trashed_refs or {})
        if (gitdir / "commondir").is_file() or moved:
            # A trashed worktree's admin dir names its store relative to where it WAS; git does
            # not follow GIT_COMMON_DIR for refs, so a throwaway admin dir names the store where
            # it is now. Nothing in the trash is written.
            shadow = Path(tempfile.mkdtemp(prefix="wta-judge-"))
            for f in ("HEAD", "index", "config.worktree", "info/sparse-checkout"):
                if (gitdir / f).is_file():
                    (shadow / f).parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(gitdir / f, shadow / f)
            (shadow / "commondir").write_text(str(common) + "\n")
            if moved:
                # Its branch went into the trash with it: judge against the commit it held.
                (shadow / "HEAD").write_text(trashed_refs[sym] + "\n")
            gd = shadow
        try:
            r = git.run(["--git-dir", str(gd), "--work-tree", str(wt), "status", "--porcelain=v1", "-z",
                         "--untracked-files=all", "--ignored=matching", "--ignore-submodules=none"], cwd=wt)
        finally:
            if shadow is not None:
                shutil.rmtree(shadow, ignore_errors=True)
        if r.code != 0:
            return [{"kind": "cannot-judge", "path": str(wt), "why": r.err.strip()[:200]}]
        out = []
        entries = [x for x in r.out.split("\0") if x]
        i = 0
        while i < len(entries):
            e = entries[i]
            xy, rel = e[:2], e[3:]
            i += 1 + (1 if xy[0] in "RC" else 0)
            if rel.rstrip("/") == ".git" or rel.startswith(".git/"):
                continue
            p = wt / rel.rstrip("/")
            state = {"??": "untracked", "!!": "ignored"}.get(xy, "uncommitted")
            if state != "uncommitted":
                if p.is_dir() and not p.is_symlink():
                    files = [Path(dp, f) for dp, _, fs in os.walk(p) for f in fs]
                else:
                    files = [p]
                files = [f for f in files if regenerable.get(str(f.relative_to(wt))) is None
                         or regenerable.get(str(f.relative_to(wt))) != digest(f)]
                if not files:
                    continue
            out.append({"kind": "file", "state": state, "path": str(p)})
        return out


def judge_entry(root: Path, d: Path, doc: dict, cache: dict[str, Any] | None = None) -> list[dict]:
    """Everything trash entry ``d`` holds the only copy of (MRC-47): the custody judgement
    release uses, run on what is in the trash against what survives. [] means the entry can go."""
    cache = cache if cache is not None else {}
    jd = _Judge(root, cache)
    entries = cache.setdefault(f"entries:{root}", [(x, dc) for x, dc, _ in _ops(root) if dc is not None])
    out: list[dict] = []
    items = doc.get("items") or []
    # Refs moved to refs/wta-trash/<op>/ in a store that survives.
    by_store: dict[str, list[tuple[str, str]]] = {}
    for it in items:
        if it.get("kind") == "ref":
            common = Path(it["store"])
            if common.is_dir() and _ref_value(common, it["trash_ref"]) == it["sha"]:
                by_store.setdefault(str(common), []).append((it["sha"], it["ref"]))
    for common, tips in sorted(by_store.items()):
        out += jd.commits(Path(common), tips, held_locally=True)
    # Directories.
    for it in items:
        if it.get("kind") != "dir":
            continue
        top = d / it["to"]
        if not os.path.lexists(top) or os.path.islink(top):
            continue
        out += _judge_dir(jd, d, it, top, entries)
    return out


def _judge_dir(jd: _Judge, d: Path, it: dict, top: Path, entries: list[tuple[Path, dict]]) -> list[dict]:
    out: list[dict] = []
    regen = it.get("regenerable") or {}
    what = it.get("what")
    frm = Path(it["from"])

    def original(p: Path) -> Path:
        return frm / p.relative_to(top) if p != top else frm

    for dirpath, dirnames, filenames in os.walk(top, onerror=lambda e: None):
        here = Path(dirpath)
        if _looks_gitdir(here):
            dirnames[:] = []
            out += _judge_gitdir(jd, here, original(here), it, entries)
            continue
        dotgit = here / ".git"
        if ".git" in dirnames or ".git" in filenames:
            out += _judge_worktree(jd, here, original(here), regen if here == top else {}, entries)
            if ".git" in dirnames:
                out += _judge_gitdir(jd, dotgit, original(dotgit), it, entries)
            dirnames[:] = []
            continue
        dirnames[:] = [x for x in dirnames if not (here / x).is_symlink()]
        if what == "home":
            for f in filenames:
                p = here / f
                if here == top and f == HOME_JOURNAL:
                    continue
                rel = str(p.relative_to(top))
                from wta.custody import digest
                if regen.get(rel) and regen.get(rel) == digest(p):
                    continue
                out.append({"kind": "file", "state": "operator", "path": str(p)})
    return out


def _judge_gitdir(jd: _Judge, g: Path, orig: Path, it: dict, entries: list[tuple[Path, dict]]) -> list[dict]:
    """A git dir in the trash: a linked worktree's admin dir (commondir) or a whole repository."""
    cd = g / "commondir"
    if cd.is_file():
        try:
            rel = cd.read_text().strip()
        except OSError:
            return [{"kind": "cannot-judge", "path": str(g), "why": "commondir unreadable"}]
        rp = Path(rel)
        orig_common = Path(os.path.normpath(rp if rp.is_absolute() else orig / rp))
        common = _translate(orig_common, entries)
        if common is None:
            return []  # the store and its objects are gone: nothing here holds a commit
        tips: list[tuple[str, str]] = []
        head = (g / "HEAD").read_text(errors="replace").strip() if (g / "HEAD").is_file() else ""
        if re.fullmatch(r"[0-9a-f]{40}([0-9a-f]{24})?", head):
            tips.append((head, f"detached HEAD of {orig}"))
        for top in (g / "logs", g / "refs"):
            for dp, _, fs in os.walk(top):
                for f in fs:
                    try:
                        text = Path(dp, f).read_text(errors="replace")
                    except OSError:
                        continue
                    for line in text.splitlines():
                        for sha in line.split(" ", 2)[:2] if top.name == "logs" else [line.strip()]:
                            if re.fullmatch(r"[0-9a-f]{40}([0-9a-f]{24})?", sha) and not re.fullmatch(r"0+", sha):
                                tips.append((sha, f"{Path(dp, f).relative_to(g)} of {orig}"))
        return jd.commits(common, tips, held_locally=not common.is_relative_to(jd.root))
    # A whole repository in the trash: its own refs, HEADs, reflogs and stash hold nothing for
    # long; only what its remotes confirm survives it.
    st = jd._store(g)
    if st is None:
        return [{"kind": "cannot-judge", "path": str(g), "why": "the repository cannot be read"}]
    tips = [(r.sha, r.name) for r in st.roots if r.kind != "remote"]
    tips += [(r.sha, r.name) for r in st.roots if r.kind == "remote"]
    if not tips:
        return []
    return jd.commits(g, tips, held_locally=False)


def _trashed_refs(entries: list[tuple[Path, dict]]) -> dict[str, str]:
    return {it["ref"]: it["sha"] for _, doc in entries for it in doc.get("items") or [] if it.get("kind") == "ref"}


def _judge_worktree(jd: _Judge, wt: Path, orig: Path, regen: dict[str, str],
                    entries: list[tuple[Path, dict]]) -> list[dict]:
    dotgit = wt / ".git"
    if dotgit.is_dir():
        return jd.worktree(wt, dotgit, dotgit, regen)
    try:
        text = dotgit.read_text(errors="replace").strip()
    except OSError:
        return [{"kind": "cannot-judge", "path": str(wt), "why": ".git unreadable"}]
    if not text.startswith("gitdir:"):
        return [{"kind": "cannot-judge", "path": str(wt), "why": ".git names no git dir"}]
    gp = Path(text[len("gitdir:"):].strip())
    gp = Path(os.path.normpath(gp if gp.is_absolute() else orig / gp))
    gitdir = _translate(gp, entries)
    if gitdir is None:
        return [{"kind": "cannot-judge", "path": str(wt), "why": f"its git dir {gp} is gone"}]
    cd = gitdir / "commondir"
    common = gitdir
    if cd.is_file():
        rp = Path(cd.read_text().strip())
        oc = Path(os.path.normpath(rp if rp.is_absolute() else gp / rp))
        common = _translate(oc, entries)
        if common is None:
            return [{"kind": "cannot-judge", "path": str(wt), "why": f"its store {oc} is gone"}]
    return jd.worktree(wt, gitdir, common, regen, _trashed_refs(entries))


def _summary(work: list[dict], n: int = 4) -> str:
    parts = []
    for w in work[:n]:
        if w["kind"] == "commits":
            parts.append(f"{w['count']} commit(s) only here via {w['via']} (first {w['first'][:12]}, tip {w['tip'][:12]})")
        elif w["kind"] == "file":
            parts.append(f"{w['state']} file {w['path']}")
        else:
            parts.append(f"cannot judge {w['path']}: {w.get('why', '')}")
    more = f" (+{len(work) - n} more)" if len(work) > n else ""
    return "; ".join(parts) + more


# ---------------------------------------------------------------------- emptying the trash


def _alive(pid: int) -> bool:
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except OSError:
        return True
    return True


def _sweep_creating(where: Path, name: str | None) -> list[str]:
    """DEF-MRC45-002: a store creator killed before its rename leaves
    ``<store-root>/.<name>.wta-creating-<pid>-<hex>`` (fetched objects only, never a home's work).
    Swept when its pid is gone and its lock is free."""
    import fcntl
    swept: list[str] = []
    if not where.is_dir():
        return swept
    for p in sorted(where.iterdir()):
        m = CREATING.match(p.name)
        if not m or not p.is_dir() or (name is not None and m.group("name") != name):
            continue
        if _alive(int(m.group("pid"))):
            continue
        lock = p / "wta.lock"
        if lock.exists():
            try:
                fd = os.open(lock, os.O_RDWR)
            except OSError:
                continue
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                os.close(fd)
                continue
            os.close(fd)
        _rmtree(p)
        swept.append(str(p))
    return swept


def prune_trash(args: Any, report: Report) -> None:
    """``wta prune --trash [--older-than DAYS] [--force]``: the only verb that deletes trash.

    MRC-47: each entry old enough is JUDGED first (judge_entry); one that holds the only copy of
    anything is kept and named (WTA-TRASH-HOLDS-WORK) unless --force, which deletes it and says
    what it dropped. With --store S only S's entries are touched, in every root S's index
    names; stale creating dirs of S (pid gone) are swept."""
    from wta.ops import store_lock
    roots, common = resolve_roots(args)
    days = DEFAULT_OLDER_THAN_DAYS if args.older_than is None else float(args.older_than)
    if days < 0:
        raise refuse(WtaCase.USAGE_INVALID, "--older-than", "a number of days, 0 or more")
    force = bool(getattr(args, "force", False))
    cutoff = time.time() - days * 86400
    deleted, kept, unreadable, held, dropped = [], [], [], [], []
    cache: dict[str, Any] = {}
    for root, d, doc, err in _entries(roots, common):
        if doc is None:
            unreadable.append({"op_id": d.name, "error": err, "root": str(root)})
            continue
        if float(doc.get("created") or 0) > cutoff:
            kept.append(d.name)
            continue
        if (doc.get("act") or {}).get("status") == "acting" and not force:
            report.add(WtaCase.OP_INTERRUPTED, d.name, f"the trash entry of an act still in progress or interrupted "
                       f"(`wta {' '.join(doc.get('argv') or [])}`) is kept; finish or abandon it first")
            kept.append(d.name)
            continue
        work = judge_entry(root, d, doc, cache)
        if work and not force:
            held.append(d.name)
            report.add(WtaCase.TRASH_HOLDS_WORK, f"{d.name} in {root}", _summary(work),
                       **{"trash-root": str(root), "op-id": d.name})
            continue
        refs = [it for it in doc.get("items") or [] if it.get("kind") == "ref"]
        with ExitStack() as locks:
            for c in sorted({it["store"] for it in refs if Path(it["store"]).is_dir()}):
                locks.enter_context(store_lock(Path(c)))
            for it in refs:
                c = Path(it["store"])
                if c.is_dir() and _ref_value(c, it["trash_ref"]) is not None:
                    git.effect(["--git-dir", str(c), "update-ref", "-d", it["trash_ref"]])
        _rmtree(d)
        deleted.append(d.name)
        if work:
            dropped.append({"op_id": d.name, "root": str(root), "work": work})
    for u in unreadable:
        report.add(WtaCase.REC_UNREADABLE, u["op_id"], f"a trash entry with no readable manifest was kept: {u['error']}")
    swept: list[str] = []
    if common is not None:
        swept = _sweep_creating(common.parent, common.name)
    elif roots[0].name == "trash":
        swept = _sweep_creating(roots[0].parent, None)
    report.result = {"root": str(roots[0]), "roots": [str(r) for r in roots], "store": str(common) if common else None,
                     "older_than_days": days, "deleted": deleted, "kept": kept, "held": held,
                     "dropped": dropped, "forced": force, "swept": swept}


def _rmtree(p: Path) -> None:
    for dirpath, dirnames, _ in os.walk(p):
        for x in dirnames:
            try:
                os.chmod(Path(dirpath) / x, 0o755)
            except OSError:
                pass
    shutil.rmtree(p)
