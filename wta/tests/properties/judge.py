"""Judging one product operation: which losses, which case each is, which MAN3 path it is.

A loss is attributed to its CAUSE (MRC-41, review H1/H2): what held the lost item in the
repository it was lost from, and the mechanism of the operation that lost it -- never a
hazard that merely happened to be present somewhere in the world. In order:

    every name it had was a ref git cannot read            WTA-REF-UNREADABLE
    every readable name it had was the HEAD of a worktree
      whose registered directory was gone (moved/deleted)  WTA-WT-MOVED / WTA-WT-MISSING
    the operation read the target home's record of THIS
      mono-repo, that record was the unparsable one, and
      the commit is the target home's work                 WTA-REC-UNREADABLE
    sync --to moved the target checkout's HEAD off it      WTA-SYNC-PIN-DISCARDS-COMMITS
    only reflogs held it                                   WTA-WORK-REFLOG-ONLY
    a branch or tag held it                                WTA-WORK-UNPUSHED-BRANCH
    a detached HEAD held it                                WTA-WORK-DETACHED-COMMITS
    the stash held it                                      WTA-WORK-STASH
    an operator file in a home                             WTA-HOME-OPERATOR-FILE
    an untracked file in a checkout                        WTA-WORK-UNTRACKED-FILE
    an uncommitted edit                                    WTA-WORK-UNCOMMITTED

WTA-REC-UNREADABLE is limited to the mono-repo because only mono-repo custody reads the
record to decide (MRC-22); a standalone skill's checkout has no custody check for a corrupt
record to switch off, so a loss there is its holder's case.

The MAN3 path a loss reproduces is decided from the case AND the mechanism:

    MAN3-1  WTA-REF-UNREADABLE in the mono-repo
    MAN3-2  WTA-WT-MOVED/-MISSING in the mono-repo, the registration another home's
    MAN3-3  WTA-REC-UNREADABLE, removed on a green close-out verdict
    MAN3-4  WTA-SYNC-PIN-DISCARDS-COMMITS where the target's recorded baseline was a commit
            no remote has and that baseline carried the lost commit (a plain sync recorded
            an unpushed HEAD)
    MAN3-5  WTA-HOME-OPERATOR-FILE, removed on a green close-out verdict
    MAN3-6  WTA-WORK-REFLOG-ONLY in the mono-repo, held by a branch's reflog and not HEAD's
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

from .oracle import Loss, Root, Snapshot, closure
from .world import MONO, SKILL, UNITS, World

#: the unit an adapter's operation always acts on (the others take it from the target)
_UNIT_OF = {"repo-release": MONO, "sync-to": SKILL}
#: adapters whose operation is a close-out verdict, the home removed on green
CLOSE_OUT = ("close-out", "skt-sweep")


@dataclass
class JudgedLoss:
    kind: str
    item: str
    became: str
    case: str
    man3: str | None
    holders: list[str] = field(default_factory=list)
    made_in: str | None = None
    repo: str = ""
    #: True when the loss is in a repository the operation acted on
    in_scope: bool = True


# ------------------------------------------------------------------ scope


def target_unit(adapter: str, target_args: tuple | None) -> str | None:
    """The unit an operation acts on (None: every unit of its home)."""
    if adapter in _UNIT_OF:
        return _UNIT_OF[adapter]
    if adapter in ("uninstall", "sync") and target_args and len(target_args) > 1:
        return target_args[1]
    return None


def checkout_dirs(world: World, home: str | None, unit: str | None = None) -> set[str]:
    """The directories of ``home``'s checkouts of ``unit`` (every unit if None), as they are
    now and as git recorded them before a move."""
    h = world.homes.get(home) if home else None
    if h is None:
        return set()
    original = next((o for o, n in world.moved_from.items() if n == h.name), None)
    containers = [str(h.container)] + ([original] if original else [])
    rels = {MONO: f".skill-manager/repos/{MONO}", SKILL: f".skill-manager/skills/{SKILL}"}
    out: set[str] = set()
    for c in containers:
        for u in UNITS:
            if unit is None or u == unit:
                out.add(f"{c}/{rels[u]}")
        if h.kind == "ticket" and unit is None:
            out.add(c)  # the ticket worktree of the project itself
    return out


def scope(world: World, snap: Snapshot, home: str | None, unit: str | None = None) -> dict[str, set[str]]:
    """git common dir -> the target home's checkout directories in it."""
    dirs = checkout_dirs(world, home, unit)
    out: dict[str, set[str]] = {}
    for g, v in snap.repos.items():
        mine = {str(Path(g).parent)} & dirs
        mine |= {d for d, _ in v.registrations.values() if d in dirs}
        if mine:
            out[g] = mine
    return out


def _unit_of_repo(repo: str) -> str | None:
    if f"/repos/{MONO}/" in repo + "/":
        return MONO
    if f"/skills/{SKILL}/" in repo + "/":
        return SKILL
    return None


def _stale(snap: Snapshot, repo: str) -> dict[str, str]:
    """Registered worktree directories of ``repo`` that do not exist -> admin id."""
    v = snap.repos.get(repo)
    return {d: wid for wid, (d, exists) in (v.registrations.items() if v else []) if not exists}


def _home_of_dir(world: World, d: str) -> str | None:
    for name, h in world.homes.items():
        if h.kind == "root":
            continue
        original = next((o for o, n in world.moved_from.items() if n == name), None)
        for c in [str(h.container)] + ([original] if original else []):
            if d == c or d.startswith(c + "/"):
                return name
    return "root" if d.startswith(str(world.root.path)) else None


def _is_branch_reflog(r: Root) -> bool:
    return r.kind == "reflog" and ":refs/heads/" in r.name


def _is_head_reflog(r: Root) -> bool:
    return r.kind == "reflog" and r.name.endswith(":HEAD")


# ------------------------------------------------------------------ classification


def classify_loss(world: World, before: Snapshot, loss: Loss, adapter: str, target_home: str | None,
                  file_kind: dict[str, str] | None = None, *, unit: str | None = None,
                  removed_on_green: bool | None = None) -> JudgedLoss:
    """``file_kind`` is the world's file kinds as they were BEFORE the operation (an adapter
    that removes a home forgets its files from the world). ``unit`` is the unit the
    operation acted on (None: every unit of the target home). ``removed_on_green`` says the
    harness removed the home on a green close-out verdict (None: assumed for a close-out
    adapter, as the MRC-27 sensitivity traces do)."""
    green = removed_on_green if removed_on_green is not None else adapter in CLOSE_OUT
    if loss.kind == "file":
        kind = (file_kind if file_kind is not None else world.file_kind).get(loss.item, "untracked")
        case = {"home": "WTA-HOME-OPERATOR-FILE", "edit": "WTA-WORK-UNCOMMITTED"}.get(kind, "WTA-WORK-UNTRACKED-FILE")
        man3 = "MAN3-5" if case == "WTA-HOME-OPERATOR-FILE" and adapter in CLOSE_OUT and green else None
        return JudgedLoss("file", world.rel(loss.item), loss.became, case, man3, [kind])

    holders = loss.holders
    labels = [f"{r.kind}:{world.rel(r.name) if ':' in r.name else r.name}"
              f"{' (damaged)' if r.damaged else ''}{' (detached)' if r.detached else ''}"
              f"{' @' + world.rel(r.worktree) if r.kind == 'head' and r.worktree else ''}" for r in holders]
    owner = world.made_in.get(loss.item)
    the_scope = scope(world, before, target_home, unit)
    in_scope = loss.repo in the_scope
    mine = the_scope.get(loss.repo, set())
    repo_unit = _unit_of_repo(loss.repo)
    named = [r for r in holders if r.kind != "reflog"]
    healthy = [r for r in named if not r.damaged]
    stale = _stale(before, loss.repo)
    stale_heads = [r for r in healthy if r.kind == "head" and r.worktree in stale]
    man3: str | None = None

    if named and not healthy:
        case = "WTA-REF-UNREADABLE"
        man3 = "MAN3-1" if repo_unit == MONO else None
    elif healthy and len(stale_heads) == len(healthy):
        homes = {_home_of_dir(world, r.worktree) for r in stale_heads}
        states = {world.homes[n].state for n in homes if n in world.homes}
        case = "WTA-WT-MOVED" if states == {"moved"} else "WTA-WT-MISSING"
        if repo_unit == MONO and homes and target_home not in homes:
            man3 = "MAN3-2"
    elif (repo_unit == MONO and in_scope and target_home is not None
          and before.records.get((target_home, MONO), "") is None
          and (owner == target_home or any(r.kind == "head" and r.worktree in mine for r in healthy))):
        case = "WTA-REC-UNREADABLE"
        man3 = "MAN3-3" if adapter in CLOSE_OUT and green else None
    elif adapter == "sync-to" and in_scope and any(r.kind == "head" and r.worktree in mine for r in healthy):
        case = "WTA-SYNC-PIN-DISCARDS-COMMITS"
        baseline = before.records.get((target_home, SKILL)) if target_home else None
        view = before.repos.get(loss.repo)
        if (baseline and baseline not in before.published and view is not None
                and loss.item in closure(view.parents, [baseline])):
            man3 = "MAN3-4"
    elif not named:
        case = "WTA-WORK-REFLOG-ONLY"
        if (repo_unit == MONO and any(_is_branch_reflog(r) for r in holders)
                and not any(_is_head_reflog(r) for r in holders)):
            man3 = "MAN3-6"
    elif any(r.kind == "ref" for r in healthy):
        case = "WTA-WORK-UNPUSHED-BRANCH"
    elif any(r.kind == "head" and r.detached for r in healthy):
        case = "WTA-WORK-DETACHED-COMMITS"
    elif any(r.kind == "stash" for r in healthy):
        case = "WTA-WORK-STASH"
    else:
        case = "WTA-WORK-UNPUSHED-BRANCH"  # a HEAD on a branch
    return JudgedLoss("commit", loss.item[:12], loss.became, case, man3, labels, owner,
                      world.rel(loss.repo), in_scope)


# ------------------------------------------------------------------ triggers


def triggers(world: World, snap: Snapshot, adapter: str, target_home: str | None = None,
             unit: str | None = None) -> set[str]:
    """Catalog cases whose trigger state is present IN WHAT THE OPERATION ACTS ON: the
    repositories of the target home's checkouts of the target unit, their registrations,
    and the target home's own records and files (review H5)."""
    out: set[str] = set()
    the_scope = scope(world, snap, target_home, unit)
    mine = {d for ds in the_scope.values() for d in ds}
    for g, dirs in the_scope.items():
        v = snap.repos[g]
        n, r = snap.named_in.get(g, set()), snap.reachable_in.get(g, set())
        roots = v.roots
        if any(x.kind == "stash" for x in roots):
            out.add("WTA-WORK-STASH")
        if (r - n) - snap.published:
            out.add("WTA-WORK-REFLOG-ONLY")
        if any(x.kind == "head" and x.detached and x.worktree in dirs and x.sha not in snap.published
               for x in roots):
            out.add("WTA-WORK-DETACHED-COMMITS")
        # MRC-42 (E4): a remote-tracking ref is a ref like any other; only a remote publishes.
        branch_named = closure(v.parents, [x.sha for x in roots if x.kind == "ref" and not x.damaged
                                           and x.name.startswith(("refs/heads/", "refs/tags/", "refs/remotes/"))])
        if branch_named - snap.published:
            out.add("WTA-WORK-UNPUSHED-BRANCH")
            if adapter == "sync-to":
                out.add("WTA-SYNC-PIN-DISCARDS-COMMITS")
            if adapter == "sync":
                out.add("WTA-SYNC-NEEDS-MERGE")
        if any(x.damaged for x in roots):
            out.add("WTA-REF-UNREADABLE")
        for d in _stale(snap, g):
            h = _home_of_dir(world, d)
            state = world.homes[h].state if h in world.homes else "deleted"
            out.add("WTA-WT-MOVED" if state == "moved" else "WTA-WT-MISSING")
        if adapter == "uninstall" and str(Path(g).parent) in dirs and v.registrations:
            out.add("WTA-STORE-HAS-DEPENDENTS")
    h = world.homes.get(target_home) if target_home else None
    if h is None:
        return out
    # Files: the target home's own operator files, and those in its checkouts.
    for p in snap.files:
        kind = world.file_kind.get(p)
        if kind == "home" and p.startswith(str(h.path) + "/"):
            out.add("WTA-HOME-OPERATOR-FILE")
        elif any(p.startswith(d + "/") for d in mine):
            out.add("WTA-WORK-UNCOMMITTED" if kind == "edit" else "WTA-WORK-UNTRACKED-FILE")
            if kind == "edit" and adapter == "sync":
                out.add("WTA-SYNC-NEEDS-MERGE")
    # An orphaned checkout of this home: its .git file names an admin dir that is gone.
    for d in checkout_dirs(world, target_home, unit):
        gitfile = Path(d) / ".git"
        try:
            if gitfile.is_file() and not Path(gitfile.read_text().split("gitdir:", 1)[1].strip()).exists():
                out.add("WTA-WT-ORPHANED")
        except (OSError, IndexError):
            pass
    # MRC-42 (E1): checkouts in the home that no registration is at -- a worktree moved in
    # from elsewhere (its registration names another, missing, directory) or a clone whose git
    # dir lives elsewhere (--separate-git-dir). Only close-out walks a whole home.
    if adapter in ("wta-close-out", "wta-race", "close-out", "skt-sweep") and h.path.is_dir():
        for dirpath, dirnames, filenames in os.walk(h.path):
            if ".git" in filenames:
                gf = Path(dirpath) / ".git"
                try:
                    target = Path(gf.read_text().split("gitdir:", 1)[1].strip())
                except (OSError, IndexError):
                    continue
                if target.parent.name != "worktrees":
                    out.add("WTA-WT-UNACCOUNTED")
                else:
                    try:
                        recorded = (target / "gitdir").read_text().strip()
                    except OSError:
                        recorded = ""
                    if recorded and Path(recorded) != gf and not Path(recorded).exists():
                        out.add("WTA-WT-MOVED")
            dirnames[:] = [d for d in dirnames if d not in (".git", "node_modules", ".venv")]
    # The records the operation reads.
    for u in UNITS:
        if unit is not None and u != unit:
            continue
        rec = snap.records.get((h.name, u), "")
        if rec is None:
            out.add("WTA-REC-UNREADABLE")
        elif rec and rec not in snap.published and adapter in ("sync", "sync-to", "repo-release"):
            out.add("WTA-REC-BASELINE-UNPUBLISHED")
    return out
