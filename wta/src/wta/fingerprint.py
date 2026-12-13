"""Compare-and-swap for destructive acts (MRC-45, R2B-E2).

wta's store lock excludes other wta runs, not git, an editor or an agent. A verb judges (it may
wait on a remote for seconds) and then acts; anything written in between was never judged. So
every destructive act is compare-and-swap: the verb takes a :class:`Print` of everything it will
judge BEFORE judging, and immediately before acting, still under the lock, takes it again. Any
difference refuses WTA-CHANGED-DURING-OP and nothing is deleted.

What a print covers:

  a store    HEAD, config, packed-refs, every file under refs/, logs/, worktrees/ (each
             registration's HEAD, index, reflogs, per-worktree refs, gitdir, locked) and the
             engine's records. Not objects/ (a fetch adds objects and changes no name), not the
             engine's own lock or journal;
  a tree     every entry under a directory the verb deletes (a checkout, a home), its git dirs
             included: path, type, size, mtime, inode, and the bytes of small files.

The git queries custody runs never write (GIT_OPTIONAL_LOCKS=0), so the engine's own judgement
does not change the print. A writer after the second print and before the rename lands in the
trash (trash.py): the rename is atomic, so that window loses nothing either.
"""

from __future__ import annotations

import hashlib
import os
from dataclasses import dataclass, field
from pathlib import Path

from wta.cases import WtaCase
from wta.outcome import Stop, Finding

#: files this small are hashed whole; bigger ones are compared by size, mtime and inode
SMALL = 1 << 16
_STORE_SKIP_TOP = {"objects", "wta.lock", "FETCH_HEAD", "hooks", "info", "description", "trash"}
_STORE_SKIP_WTA = {"journal.json", "trash", "adopted", "store.json"}


def _token(p: Path) -> str:
    try:
        st = os.lstat(p)
    except OSError as exc:
        return f"unreadable:{exc.errno}"
    if os.path.islink(p):
        try:
            return f"link:{os.readlink(p)}"
        except OSError as exc:
            return f"link-unreadable:{exc.errno}"
    if not os.path.isfile(p):
        return "dir" if os.path.isdir(p) else "other"
    tok = f"file:{st.st_size}:{st.st_mtime_ns}:{st.st_ino}"
    if st.st_size <= SMALL:
        try:
            tok += ":" + hashlib.sha256(p.read_bytes()).hexdigest()[:16]
        except OSError as exc:
            tok += f":unreadable:{exc.errno}"
    return tok


def _walk(top: Path, rel_prefix: str, out: dict[str, str], skip=None) -> None:
    if not os.path.lexists(top):
        out[rel_prefix] = "absent"
        return
    if not os.path.isdir(top) or os.path.islink(top):
        out[rel_prefix] = _token(top)
        return

    def onerror(exc: OSError) -> None:
        out[f"{rel_prefix}!{exc.filename}"] = f"unreadable:{exc.errno}"

    for dirpath, dirnames, filenames in os.walk(top, onerror=onerror):
        d = Path(dirpath)
        rel = os.path.relpath(d, top)
        if skip is not None:
            dirnames[:] = [x for x in dirnames if not skip(rel, x)]
        dirnames.sort()
        for name in sorted(filenames) + [x for x in dirnames if os.path.islink(d / x)]:
            if skip is not None and skip(rel, name):
                continue
            out[f"{rel_prefix}/{os.path.normpath(os.path.join(rel, name))}"] = _token(d / name)
        for name in dirnames:
            out[f"{rel_prefix}/{os.path.normpath(os.path.join(rel, name))}/"] = "dir"


def _store_skip(rel: str, name: str) -> bool:
    if rel == ".":
        return name in _STORE_SKIP_TOP or name.endswith(".wta-tmp")
    if rel == "wta":
        return name in _STORE_SKIP_WTA or name.startswith(".")
    return False


@dataclass
class Print:
    """What a verb judged, as path -> token."""

    stores: list[Path] = field(default_factory=list)
    trees: list[Path] = field(default_factory=list)
    marks: dict[str, str] = field(default_factory=dict)

    def take(self) -> "Print":
        marks: dict[str, str] = {}
        for s in self.stores:
            _walk(Path(s), f"store:{s}", marks, _store_skip)
        for t in self.trees:
            _walk(Path(t), f"tree:{t}", marks)
        return Print(list(self.stores), list(self.trees), marks)

    def changed(self) -> list[str]:
        """The paths whose state differs from what this print saw."""
        now = self.take().marks
        return sorted(k for k in set(self.marks) | set(now) if self.marks.get(k) != now.get(k))


def judged(stores: list[Path], trees: list[Path]) -> Print:
    """Take the print BEFORE judging."""
    return Print([Path(s) for s in stores], [Path(t) for t in trees]).take()


def still(fp: Print, subject: str, fill: dict[str, str] | None = None) -> None:
    """Immediately before acting: refuse WTA-CHANGED-DURING-OP when anything judged changed."""
    diff = fp.changed()
    if not diff:
        return
    shown = [d.split(":", 1)[1] if ":" in d else d for d in diff]
    more = f" (+{len(shown) - 6} more)" if len(shown) > 6 else ""
    raise Stop(Finding(WtaCase.CHANGED_DURING_OP, subject,
                       "changed after the engine judged it: " + ", ".join(shown[:6]) + more, dict(fill or {})))
