"""The trash: what a destructive verb deletes, kept recoverable (MRC-45).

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

  a bare store        ``<store-root>/trash`` (beside the store, outside every home)
  a non-bare store    ``<git-dir>/wta/trash``
  close-out           ``--trash-root``, else the first store outside the home's root, else
                      ``<home's parent>/.wta-trash`` -- never inside what is deleted.

Trash is not custody: ``refs/wta-trash/*`` are not read as roots (store.load skips them), so a
trashed ref never makes a later loss look held, and they are never advertised as published.
``wta trash list``, ``wta trash restore <op-id>`` and ``wta prune --trash --older-than <days>``
(default 14) manage it; only the last deletes.
"""

from __future__ import annotations

import json
import os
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
DEFAULT_OLDER_THAN_DAYS = 14.0


def root_for(common: Path, bare: bool) -> Path:
    """The trash root of a store: beside a bare store, inside a non-bare one's git dir."""
    common = norm(common)
    return common.parent / "trash" if bare else common / "wta" / "trash"


def same_device(a: Path, b: Path) -> bool:
    """Whether a rename from ``a`` into ``b`` stays on one filesystem (b may not exist yet)."""
    def dev(p: Path) -> int:
        p = Path(p)
        while not os.path.lexists(p):
            p = p.parent
        return os.lstat(p).st_dev
    return dev(a) == dev(b)


def new_op_id(verb: str) -> str:
    return f"{time.strftime('%Y%m%dT%H%M%SZ', time.gmtime())}-{verb}-{os.getpid()}-{secrets.token_hex(3)}"


class Trash:
    """One operation's trash entry. Nothing is written until the first item moves."""

    def __init__(self, root: Path, verb: str, argv: list[str] | None = None) -> None:
        self.root = norm(root) if Path(root).exists() else Path(os.path.abspath(root))
        self.verb = verb
        self.op_id = new_op_id(verb)
        self.dir = self.root / self.op_id
        self.items: list[dict[str, Any]] = []
        self.argv = list(argv or [])
        self.created = time.time()

    # ------------------------------------------------------------------ judge phase

    def check(self, paths: list[Path], subject: str = "") -> list[Finding]:
        """Refusals for every directory that could not be renamed into this trash root, and
        for a trash root inside one of them. Run in the judge phase: nothing has changed yet."""
        out = []
        for p in paths:
            if not os.path.lexists(p):
                continue
            if self.root == norm(p) or self.root.is_relative_to(norm(p)):
                out.append(Finding(WtaCase.TRASH_CROSS_DEVICE, str(p), f"the trash root {self.root} lies inside "
                                   f"{p}, which this operation deletes", {"checkout": str(p)}))
            elif not same_device(Path(p), self.root):
                out.append(Finding(WtaCase.TRASH_CROSS_DEVICE, str(p), f"{p} and the trash root {self.root} are on "
                                   "different filesystems; the engine never copies into the trash",
                                   {"checkout": str(p)}))
        return out

    # ------------------------------------------------------------------ act phase

    def _write(self) -> None:
        self.dir.mkdir(parents=True, exist_ok=True)
        doc = {"wta_trash": 1, "op_id": self.op_id, "verb": self.verb, "argv": self.argv, "created": self.created,
               "root": str(self.root), "items": self.items}
        tmp = self.dir / f".{MANIFEST}.tmp"
        tmp.write_text(json.dumps(doc, indent=1) + "\n")
        os.replace(tmp, self.dir / MANIFEST)

    def move_dir(self, src: Path, what: str) -> Path:
        """Rename ``src`` into the trash. The manifest names it before it moves."""
        src = Path(os.path.abspath(src))
        dest_rel = f"items/{len(self.items)}-{src.name or 'dir'}"
        dest = self.dir / dest_rel
        self.items.append({"kind": "dir", "what": what, "from": str(src), "to": dest_rel})
        self._write()
        dest.parent.mkdir(parents=True, exist_ok=True)
        try:
            os.rename(src, dest)
        except OSError as exc:
            self.items.pop()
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
        self.items.append({"kind": "ref", "store": str(common), "ref": ref, "sha": old, "trash_ref": trash_ref,
                           "reflog": saved})
        self._write()
        r = git.effect(["--git-dir", str(common), "update-ref", "-m", f"wta trash {self.op_id}", trash_ref, old, ""])
        if r.code != 0:
            self.items.pop()
            self._write()
            raise refuse(WtaCase.OP_STEP_FAILED, f"move {ref} into the trash", f"`{' '.join(r.argv)}` exited "
                         f"{r.code}: {r.err.strip()[:300]}")
        d = git.effect(["--git-dir", str(common), "update-ref", "-d", ref, old])
        if d.code != 0:
            git.effect(["--git-dir", str(common), "update-ref", "-d", trash_ref, old])
            self.items.pop()
            self._write()
            raise refuse(WtaCase.CHANGED_DURING_OP, ref, f"{ref} no longer holds the judged {old[:12]}: "
                         f"{d.err.strip()[:300]}", store=str(common), ref=ref)

    def keep_file(self, path: Path, replaced_by: str | None) -> None:
        """Keep a file's content before the operation rewrites (``replaced_by``) or drops it (None)."""
        try:
            content = path.read_text()
        except OSError:
            return
        self.items.append({"kind": "file", "path": str(path), "content": content, "replaced_by": replaced_by})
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
        self.items.append({"kind": "file", "path": str(path), "content": old, "replaced_by": new})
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
    if getattr(args, "root", None):
        return norm(args.root) if Path(args.root).exists() else Path(os.path.abspath(args.root))
    if not getattr(args, "store", None):
        raise refuse(WtaCase.USAGE_INVALID, "--store/--root", "name the store whose trash this is, or a trash root")
    from wta.ops import store_common
    from wta.store import load
    st = load(store_common(args.store))
    return root_for(st.common, st.bare)


def do_trash(args: Any, report: Report) -> None:
    root = resolve_root(args)
    if args.action == "list":
        _list(root, report)
    else:
        if not args.op_id:
            raise refuse(WtaCase.USAGE_INVALID, "trash restore", "name the op id to restore (`wta trash list`)")
        _restore(root, args.op_id, report)


def _list(root: Path, report: Report) -> None:
    now = time.time()
    ops = []
    for d, doc, err in _ops(root):
        if doc is None:
            ops.append({"op_id": d.name, "readable": False, "error": err})
            continue
        items = doc.get("items") or []
        ops.append({"op_id": doc.get("op_id", d.name), "verb": doc.get("verb"), "argv": doc.get("argv"),
                    "created": doc.get("created"), "age_days": round((now - float(doc.get("created") or now)) / 86400, 3),
                    "items": [{k: v for k, v in it.items() if k != "content"} for it in items]})
    ops.sort(key=lambda o: (o.get("created") or 0, o["op_id"]))
    report.result = {"root": str(root), "ops": ops}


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


def _restore(root: Path, op_id: str, report: Report) -> None:
    from wta.ops import store_lock
    d, doc = _find(root, op_id)
    items = doc.get("items") or []
    dirs = [it for it in items if it.get("kind") == "dir"]
    refs = [it for it in items if it.get("kind") == "ref"]
    files = [it for it in items if it.get("kind") == "file"]
    coming_back = {str(Path(it["from"])) for it in dirs if (d / it["to"]).exists() or os.path.islink(d / it["to"])}
    blocked: list[Finding] = []
    for it in dirs:
        src, dst = d / it["to"], Path(it["from"])
        if not os.path.lexists(src):
            continue  # never moved (the operation stopped before it), or already restored
        if os.path.lexists(dst):
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, str(dst), f"{dst} exists again; the trashed "
                                   f"{it.get('what', 'directory')} is at {src}", {"checkout": str(dst)}))
    for it in refs:
        common = Path(it["store"])
        if not common.is_dir() and str(common) not in coming_back \
                and not any(common.is_relative_to(Path(c)) for c in coming_back):
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, it["ref"], f"its store {common} is gone",
                                   {"store": str(common), "ref": it["ref"]}))
        elif common.is_dir():
            cur = _ref_value(common, it["ref"])
            if cur is not None and cur != it["sha"]:
                blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, it["ref"], f"{it['ref']} now holds {cur[:12]}, "
                                       f"not the trashed {it['sha'][:12]}", {"store": str(common), "ref": it["ref"]}))
    for it in files:
        p = Path(it["path"])
        now = p.read_text() if p.is_file() else None
        if now is not None and now != it.get("replaced_by") and now != it.get("content"):
            blocked.append(Finding(WtaCase.TRASH_RESTORE_BLOCKED, str(p), "the file was changed after the operation",
                                   {"checkout": str(p)}))
    if blocked:
        raise Stop(blocked)
    restored: list[str] = []
    for it in reversed(dirs):
        src, dst = d / it["to"], Path(it["from"])
        if not os.path.lexists(src):
            continue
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
                shutil.copy2(d / it["reflog"], log)
            if _ref_value(common, it["trash_ref"]) is not None:
                git.effect(["--git-dir", str(common), "update-ref", "-d", it["trash_ref"], it["sha"]])
            restored.append(f"{common}:{it['ref']}")
        for it in files:
            p = Path(it["path"])
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(it["content"])
            restored.append(str(p))
    shutil.rmtree(d)
    report.result = {"root": str(root), "op_id": op_id, "restored": restored}


# ---------------------------------------------------------------------- emptying the trash


def prune_trash(args: Any, report: Report) -> None:
    """``wta prune --trash [--older-than DAYS]``: the only verb that deletes trash."""
    from wta.ops import store_lock
    root = resolve_root(args)
    days = DEFAULT_OLDER_THAN_DAYS if args.older_than is None else float(args.older_than)
    if days < 0:
        raise refuse(WtaCase.USAGE_INVALID, "--older-than", "a number of days, 0 or more")
    cutoff = time.time() - days * 86400
    deleted, kept, unreadable = [], [], []
    for d, doc, err in _ops(root):
        if doc is None:
            unreadable.append({"op_id": d.name, "error": err})
            continue
        if float(doc.get("created") or 0) > cutoff:
            kept.append(d.name)
            continue
        refs = [it for it in doc.get("items") or [] if it.get("kind") == "ref"]
        with ExitStack() as locks:
            for common in sorted({it["store"] for it in refs if Path(it["store"]).is_dir()}):
                locks.enter_context(store_lock(Path(common)))
            for it in refs:
                common = Path(it["store"])
                if common.is_dir() and _ref_value(common, it["trash_ref"]) is not None:
                    git.effect(["--git-dir", str(common), "update-ref", "-d", it["trash_ref"]])
        _rmtree(d)
        deleted.append(d.name)
    for u in unreadable:
        report.add(WtaCase.REC_UNREADABLE, u["op_id"], f"a trash entry with no readable manifest was kept: {u['error']}")
    report.result = {"root": str(root), "older_than_days": days, "deleted": deleted, "kept": kept}


def _rmtree(p: Path) -> None:
    for dirpath, dirnames, _ in os.walk(p):
        for x in dirnames:
            try:
                os.chmod(Path(dirpath) / x, 0o755)
            except OSError:
                pass
    shutil.rmtree(p)
