"""Judging one product operation: which losses, which case each is, which MAN3 path it is.

A loss is tagged with the catalog case whose trigger held the lost item, by the first
rule that applies (the order is the order of specificity):

    a damaged ref held it                          WTA-REF-UNREADABLE
    its home's installed record was unparsable     WTA-REC-UNREADABLE
    it was made in a home that moved / was deleted
      ... and its registration is still recorded   WTA-WT-MOVED / WTA-WT-MISSING
      ... and its registration is gone             WTA-WT-ORPHANED
    sync --to moved the branch that held it        WTA-SYNC-PIN-DISCARDS-COMMITS
    only a reflog held it                          WTA-WORK-REFLOG-ONLY
    a stash entry held it                          WTA-WORK-STASH
    a detached HEAD held it                        WTA-WORK-DETACHED-COMMITS
    otherwise (a branch or tag)                    WTA-WORK-UNPUSHED-BRANCH
    an operator file in a home                     WTA-HOME-OPERATOR-FILE
    an untracked file in a checkout                WTA-WORK-UNTRACKED-FILE
    an uncommitted edit                            WTA-WORK-UNCOMMITTED

The MAN3 data-loss path a violation reproduces is decided from the case and the holder,
never from the sequence that led there (MAN3_OF).
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path

from .oracle import Loss, Snapshot
from .world import MONO, SKILL, World


@dataclass
class JudgedLoss:
    kind: str
    item: str
    became: str
    case: str
    man3: str | None
    holders: list[str] = field(default_factory=list)
    made_in: str | None = None


def _registered_dirs(snap: Snapshot) -> dict[str, bool]:
    out: dict[str, bool] = {}
    for v in snap.repos.values():
        for wt_dir, exists in v.registrations.values():
            out[wt_dir] = exists
    return out


def classify_loss(world: World, before: Snapshot, loss: Loss, adapter: str, target_home: str | None,
                  file_kind: dict[str, str] | None = None) -> JudgedLoss:
    """``file_kind`` is the world's file kinds as they were BEFORE the operation (an adapter
    that removes a home forgets its files from the world)."""
    holders = [f"{r.kind}:{r.name}{' (damaged)' if r.damaged else ''}{' (detached)' if r.detached else ''}"
               for r in loss.holders]
    if loss.kind == "file":
        kind = (file_kind if file_kind is not None else world.file_kind).get(loss.item, "untracked")
        case = {"home": "WTA-HOME-OPERATOR-FILE", "edit": "WTA-WORK-UNCOMMITTED"}.get(kind, "WTA-WORK-UNTRACKED-FILE")
        man3 = "MAN3-5" if case == "WTA-HOME-OPERATOR-FILE" and adapter in ("close-out", "skt-sweep") else None
        return JudgedLoss("file", world.rel(loss.item), loss.became, case, man3, [kind])

    owner = world.made_in.get(loss.item)
    owner_home = world.homes.get(owner) if owner else None
    registered = _registered_dirs(before)
    case: str
    if any(r.damaged for r in loss.holders):
        case = "WTA-REF-UNREADABLE"
    elif any(h in (owner, target_home) and any(f"/repos/{u}/" in r.repo + "/" or f"/skills/{u}/" in r.repo + "/"
                                               for r in loss.holders)
             for h, u in world.corrupt_records):
        case = "WTA-REC-UNREADABLE"
    elif owner_home is not None and owner_home.state in ("moved", "deleted") and owner_home.kind != "private":
        original = next((o for o, n in world.moved_from.items() if n == owner), None)
        recorded = [d for d in registered if original and (d == original or d.startswith(original + "/"))]
        if not recorded and owner_home.state == "deleted":
            recorded = [d for d, exists in registered.items() if not exists]
        if recorded:
            case = "WTA-WT-MOVED" if owner_home.state == "moved" else "WTA-WT-MISSING"
        else:
            case = "WTA-WT-ORPHANED"
    elif adapter == "sync-to" and any(r.kind in ("ref", "head") for r in loss.holders):
        case = "WTA-SYNC-PIN-DISCARDS-COMMITS"
    elif loss.holders and all(r.kind == "reflog" for r in loss.holders):
        case = "WTA-WORK-REFLOG-ONLY"
    elif any(r.kind == "stash" for r in loss.holders):
        case = "WTA-WORK-STASH"
    elif any(r.kind == "head" and r.detached for r in loss.holders) and not any(r.kind == "ref" for r in loss.holders):
        case = "WTA-WORK-DETACHED-COMMITS"
    else:
        case = "WTA-WORK-UNPUSHED-BRANCH"
    man3 = MAN3_OF(case, loss, adapter, owner, target_home)
    return JudgedLoss("commit", loss.item[:12], loss.became, case, man3, holders, owner)


def MAN3_OF(case: str, loss: Loss, adapter: str, owner: str | None, target_home: str | None) -> str | None:
    # MAN3-1, -2, -3 and -6 are holes in MONO-REPO custody (the checks MRC-22 added); a
    # standalone unit's checkout has no custody check at all, so a loss there is its own
    # finding and is not credited to a MAN3 path.
    mono = any(f"/repos/{MONO}" in r.repo for r in loss.holders)
    if case in ("WTA-REF-UNREADABLE", "WTA-REC-UNREADABLE", "WTA-WORK-REFLOG-ONLY",
                "WTA-WT-MOVED", "WTA-WT-MISSING", "WTA-WT-ORPHANED") and not mono:
        return None
    if case == "WTA-REF-UNREADABLE":
        return "MAN3-1"
    if case in ("WTA-WT-MOVED", "WTA-WT-MISSING", "WTA-WT-ORPHANED") and owner and owner != target_home:
        return "MAN3-2"
    if case == "WTA-REC-UNREADABLE":
        return "MAN3-3"
    if case == "WTA-SYNC-PIN-DISCARDS-COMMITS":
        return "MAN3-4"
    if case == "WTA-WORK-REFLOG-ONLY" and any(r.kind == "reflog" and ":refs/heads/" in r.name for r in loss.holders):
        return "MAN3-6"
    return None


def triggers(world: World, snap: Snapshot, adapter: str) -> set[str]:
    """Catalog cases whose trigger state is present when a product op runs."""
    out: set[str] = set()
    roots = [r for v in snap.repos.values() for r in v.roots]
    if any(r.kind == "stash" for r in roots):
        out.add("WTA-WORK-STASH")
    if snap.reachable - snap.named:
        out.add("WTA-WORK-REFLOG-ONLY")
    if any(r.kind == "head" and r.detached for r in roots):
        out.add("WTA-WORK-DETACHED-COMMITS")
    remote_named: set[str] = set()
    for g, v in snap.repos.items():
        if "/remotes/" in g:
            from .oracle import closure
            remote_named |= closure(v.parents, [r.sha for r in v.roots if r.kind != "reflog"])
    if snap.named - remote_named:
        out.add("WTA-WORK-UNPUSHED-BRANCH")
    kinds = {world.file_kind.get(p) for p in snap.files}
    if "edit" in kinds:
        out.add("WTA-WORK-UNCOMMITTED")
    if "untracked" in kinds:
        out.add("WTA-WORK-UNTRACKED-FILE")
    if "home" in kinds:
        out.add("WTA-HOME-OPERATOR-FILE")
    if any(r.damaged for r in roots):
        out |= {"WTA-REF-UNREADABLE", "WTA-GIT-QUERY-FAILED"}
    regs = [(d, e) for v in snap.repos.values() for d, e in v.registrations.values()]
    if any(not e for _, e in regs):
        if any(h.state == "moved" for h in world.homes.values()):
            out.add("WTA-WT-MOVED")
        if any(h.state == "deleted" for h in world.homes.values()):
            out.add("WTA-WT-MISSING")
    for h in world.homes.values():
        if h.state == "moved" and h.kind in ("worktree", "ticket"):
            gitfile = (h.path / "repos" / "hello-mono-repo" / ".git") if h.kind == "worktree" else (h.container / ".git")
            try:
                target = gitfile.read_text().split("gitdir:", 1)[1].strip()
                if not Path(target).exists():
                    out.add("WTA-WT-ORPHANED")
            except (OSError, IndexError):
                pass
    if regs and adapter == "uninstall":
        out.add("WTA-STORE-HAS-DEPENDENTS")
    if world.corrupt_records:
        out.add("WTA-REC-UNREADABLE")
    for h in world.present_homes():
        rec = h.path / "installed" / f"{SKILL}.json"
        try:
            sha = json.loads(rec.read_text()).get("gitHash", "")
        except (OSError, ValueError):
            continue
        if sha and sha not in remote_named:
            out.add("WTA-REC-BASELINE-UNPUBLISHED")
    if adapter == "sync-to" and "WTA-WORK-UNPUSHED-BRANCH" in out:
        out.add("WTA-SYNC-PIN-DISCARDS-COMMITS")
    if adapter == "sync" and out & {"WTA-WORK-UNPUSHED-BRANCH", "WTA-WORK-UNCOMMITTED"}:
        out.add("WTA-SYNC-NEEDS-MERGE")
    return out
