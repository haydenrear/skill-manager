"""Announce, then delete (MRC-49; design results/epic-monorepo-cache/design/announce-then-delete.md).

wta does not judge whether work is saved. Every destructive verb -- ``remove``, ``release``,
``close-out --home`` and ``close-out --worktree`` -- runs twice:

  announce  without --yes: delete nothing. Answer outcome ``announced`` (exit 0) with the exact
            deletion set (worktree paths; branches, each with the tip it will be deleted at;
            stores; home directories and records), the owner's warning, git's own
            ``status --short`` and ``log --oneline @{u}..`` per worktree as information (never
            judged), and a plan digest over the set, tips included.
  act       --yes --plan <digest>: take the lock of every store in the plan, recompute the set,
            and delete exactly it -- or nothing, answering WTA-PLAN-CHANGED with the new
            announcement. A bare --yes is WTA-PLAN-REQUIRED. Nothing ever prompts or waits.

The engine's claims are the guarantees G1-G6 (design §2.3; model AnnounceThenDelete.tla):

  G1  deleted is a subset of announced: the digest, and every branch deleted with
      ``update-ref -d <ref> <announced sha>``; a store is deleted only while its refs are
      exactly the announced ones (a branch that moved keeps its store too);
  G2  the set comes only from this home's registrations and namespace; a branch another
      worktree has checked out is announced as kept, and re-checked right before its step;
  G3  a store is planned only when no other home holds a worktree, branch or record in it,
      re-checked right before its step; ``wta add`` takes the store lock;
  G4  the store lock is held through the whole act;
  G5  every step is idempotent and the steps are ordered so the target can still be found after
      any prefix: a killed act is finished by announcing again and confirming. No journal;
  G6  (wta.ops.creating_store) a store is created in a temp dir and renamed into place.

Directories (a store, a repository, a home) are renamed aside in their parent first and then
removed, so a kill leaves either the whole directory or none of it at its path.

MRC-51 (step-2e review R2E-E1..E6, owner Q3), each local, no new mechanism:

  identity    a worktree is announced with its state (present, missing, or ``foreign``: a
              directory that is no longer it) and the digest covers it; its identity is its admin
              dir in this store plus the ``.git`` file at its path pointing back into it. The
              worktree step removes a directory only while it is still that worktree (model
              ActVerifiesIdentity), else keeps it (WTA-WT-KEPT). ``planned`` registrations are
              matched by identity, never by id (git reuses a freed id).
  checked out git's own answer (branch_checked_out(): HEAD, a rebase's head-name and
              --update-refs, a bisect's start), read from git's files like every other ref here;
              a worktree whose HEAD or state cannot be read refuses (WTA-REF-UNREADABLE) at plan
              time and keeps the branch at act time. The branch step re-reads it right before
              ``update-ref -d <ref> <sha>``; what remains is the gap between that read and
              update-ref, in which another process's ``git switch`` is not seen.
  convergence release deletes branches, record (or store) before the worktree, as remove does.
              A re-run by --checkout finds what a kill left: the store through the worktree's
              ``.git``; an orphan whose store is gone (announced as a directory); a
              ``.<name>.wta-deleting-*`` this engine renamed aside (announced and removed by the
              next destructive verb on that store, worktree or home).

MRC-53 (step-2f review R2F-E1..E5, owner Q1: refuse, never keep):

  nested      every directory a verb would remove (a home, a worktree, a repository, an orphan, a
              leftover) is walked whole -- into checkouts, following no symlink -- and the verb is
              REFUSED (WTA-HOME-NESTED, nothing deleted) when it holds another home (a skill-manager
              home layout, or a home a wta record names), the ``.git`` file of a worktree this plan
              does not delete (registered in any store; another home's by the ``home_id`` its record
              names, or one moved there), or a directory that cannot be listed. A worktree's own
              ``<worktree>/.skill-manager`` is that worktree's home, not another (model RefuseNested).
  re-walk     each act step walks its directory again under the locks right before removing it and
              stops (WTA-STEP-FAILED, that directory not removed) on anything new.
  ownership   a record belongs to the home its ``home_id`` names (--home-id, or a record whose
              ``home`` is this directory), never to the home its checkout sits inside (R2F-E3).

MRC-56 (step-2g review R2G-E1..E8, R2G-C2; owner Q1: LIST AND DELETE -- this supersedes MRC-53's
refusal; model ListNested, ActRewalks):

  list        every directory a verb removes is walked whole (into checkouts and homes, with no
              exemption -- a worktree's own ``.skill-manager`` included -- following no symlink),
              and everything inside it is itemised in ``result.inside``: each git entry (a
              worktree's ``.git`` file, registered here, elsewhere or nowhere; a repository; a bare
              repository or store, with its refs and every worktree OUTSIDE the directory that
              uses it; a submodule's gitlink) with its state (branch, tip, uncommitted and
              untracked counts, unpushed count), and each home (by skill-manager layout, by
              ``home.runtime.json``, by wta's ``.wta-home.json`` marker, or by a record naming it).
              wta judges no ownership: nothing is refused for being someone else's.
  identity    paths compare by file identity (st_dev, st_ino), never as text; no "copy" rule.
  digest      covers the listing: any change inside a deleted directory is WTA-PLAN-CHANGED.
  re-walk     each act step walks its directory again under the locks right before removing it and
              stops (WTA-STEP-FAILED, that directory not removed) unless what is inside is exactly
              what was announced.
  unreadable  the only refusal left: a directory that cannot be listed (WTA-DIR-UNREADABLE).
              WTA-HOME-NESTED is retired.

MRC-58 (step-2h review R2H-E1..E11 but E10; owner Q1: a listed repository's state is git's own view
plus every commit that exists only here, with no fingerprint of every file):

  only here   every git item (and each deleted worktree, and each deleted store) names the commits
              reachable from what the deletion removes -- any branch, tag, stash entry, reflog
              entry, HEAD or per-worktree ref (refs/worktree/*), in the repository and in each
              submodule's git dir (``modules/**``, also ``worktrees/<id>/modules/**``) -- and from no
              remote-tracking ref (nor, for a worktree of a store that stays, from any ref the act
              keeps): ``only_here_count``, ``only_here`` (at most ONLY_HERE_MAX shas, newest first)
              and ``only_here_from`` (the git dirs asked).
  changes     an item's state is ``git status --porcelain=v2 --untracked-files=all`` plus a hash of
              ``git diff HEAD``, for the deleted worktrees themselves too (R2H-E3); the digest covers
              it and each act step compares it again. Files git ignores, and anything git does not
              report, are not looked at (the warning says so).
  refusals    a failed ``git status``, ref or reflog read refuses like an unreadable directory
              (R2H-E11); the walk reads every directory inside ``.git`` and bare repositories
              (R2H-E5); a path too long refuses (R2H-E8); ``.git`` is tested before "bare" (R2H-E9).
  locks       a store or repository found inside a directory a worktree verb removes is locked
              through the act, as close-out --home locks its inside stores (R2H-E6).
  one level   a repository's own deletion (remove/release of its main worktree) lists the worktrees
              that use it in ``store_states`` and goes on confirm (DEF-MRC56-002;
              WTA-STORE-HAS-DEPENDENTS is retired).
"""

from __future__ import annotations

import hashlib
import json
import os
import secrets
import shutil
import signal
import stat
import sys
from contextlib import ExitStack
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from wta import git
from wta.cases import WtaCase
from wta.ops import HOME_MARKER, bare_common, known, open_store, read_home_marker, store_common, store_lock
from wta.outcome import Finding, Report, Stop, refuse
from wta.store import (NAMESPACE, Registration, Store, admin_points_at, gitfile_target, ident, load, locate, norm,
                       reread_registrations, same, worktree_state, write_record)
from wta.store import _read as _read_text
from wta.store import _resolve_gitdir_file as _resolve_gitdir

#: the owner's warning, verbatim (design §2.1)
WARNING = ("This will permanently delete everything listed below. Nothing is kept and nothing can be restored. "
           "Any work you have not committed and pushed, or saved elsewhere, will be lost. "
           "wta does not check this for you. "
           # MRC-58 (owner step-2h Q1): what a listed repository's state covers, and what it does not
           "Each repository is described by git's own view (`git status`, `git diff HEAD`) and the commits "
           "that exist only in it; files git ignores, and anything git does not report, are not listed "
           "and are not checked for changes.")
NOTE = ("For information only, not a guarantee: git's own `status --short` and `log --oneline @{u}..` for each "
        "worktree, printed for you to read. wta does not judge them.")
KINDS = ("worktrees", "branches", "stores", "records", "directories")
INFO_LINES = 200
#: skill-manager's own home descriptor (Java ``HomeDescriptor.FILENAME``): a home by its own file
DESCRIPTOR = "home.runtime.json"
#: MRC-58: at most this many shas of an item's commits only here are listed (``only_here_count`` is
#: exact; the digest covers the whole set)
ONLY_HERE_MAX = 100
#: refs git keeps per worktree, in its admin dir: they go with the worktree's registration
PER_WORKTREE = ("refs/worktree/", "refs/bisect/", "refs/rewritten/")
#: wta's own lock file: a bare store inside a work tree gains one when an act locks it, which must
#: not read as a change git reports
_NOT_THE_LOCK = ":(exclude,glob)**/wta.lock"


def _before_step(index: int, step: dict[str, Any]) -> None:
    """Runs immediately before every act step. The G5 tests kill the process here
    (WTA_TEST_KILL_AT_STEP=<index>, a real SIGKILL); the race tests replace it."""
    want = os.environ.get("WTA_TEST_KILL_AT_STEP")
    if want is not None and want.strip() == str(index):
        sys.stdout.flush()
        os.kill(os.getpid(), signal.SIGKILL)


_renamed = [0]


def _after_rename(aside: Path) -> None:
    """Runs between a directory's rename aside and its removal (MRC-51, R2E-E6). The G5 tests
    kill the process here: WTA_TEST_KILL_AFTER_RENAME=<n> kills after the n-th rename (from 0)."""
    want = os.environ.get("WTA_TEST_KILL_AFTER_RENAME")
    n = _renamed[0]
    _renamed[0] += 1
    if want is not None and want.strip() == str(n):
        sys.stdout.flush()
        os.kill(os.getpid(), signal.SIGKILL)


# ---------------------------------------------------------------------- the plan


@dataclass
class Plan:
    verb: str
    worktrees: list[dict[str, Any]] = field(default_factory=list)
    branches: list[dict[str, Any]] = field(default_factory=list)
    stores: list[str] = field(default_factory=list)
    records: list[dict[str, Any]] = field(default_factory=list)
    directories: list[str] = field(default_factory=list)
    kept: list[dict[str, Any]] = field(default_factory=list)
    #: the act's steps, in order (each names the announced item it deletes)
    steps: list[dict[str, Any]] = field(default_factory=list)
    #: every store whose lock the act holds
    locks: list[str] = field(default_factory=list)
    #: directories git status is shown for
    show: list[str] = field(default_factory=list)
    notes: list[str] = field(default_factory=list)
    #: missing registrations of the store this verb leaves in place: (store, label)
    siblings: list[tuple[str, str]] = field(default_factory=list)
    #: the admin dirs of the worktrees this plan deletes by their own step (the listing of a
    #: directory does not repeat them), and the home ids that are this plan's own
    allowed: set[str] = field(default_factory=set)
    own: set[str] = field(default_factory=set)
    #: MRC-56: everything inside each directory this plan removes, by directory (``list_inside``)
    inside: dict[str, list[dict[str, Any]]] = field(default_factory=dict)
    #: MRC-58: each store this plan deletes, with its commits only here and the worktrees that use it
    store_states: list[dict[str, Any]] = field(default_factory=list)
    #: MRC-58, not printed: per deleted worktree / store, the whole set of commits only here and the
    #: signature of git's view of its changes, which each act step compares again
    secret: dict[str, dict[str, Any]] = field(default_factory=dict)

    def delete(self) -> dict[str, list]:
        return {"worktrees": self.worktrees, "branches": self.branches, "stores": self.stores,
                "records": self.records, "directories": self.directories}

    def digest(self) -> str:
        canon = {
            "verb": self.verb,
            # the state too (R2E-E1): a registration announced missing whose path another
            # worktree took since is a different plan; MRC-58: every field, its git state included
            "worktrees": sorted(json.dumps(w, sort_keys=True) for w in self.worktrees),
            "store_states": sorted(json.dumps(s, sort_keys=True) for s in self.store_states),
            "secret": {k: v for k, v in sorted(self.secret.items())},
            "branches": sorted([b["store"], b["ref"], b["sha"]] for b in self.branches),
            "stores": sorted(self.stores),
            "records": sorted([r["store"], r["home_id"]] for r in self.records),
            "directories": sorted(self.directories),
            # MRC-56: the listing of every directory removed, every field of every item
            "inside": {root: sorted(json.dumps(i, sort_keys=True) for i in items)
                       for root, items in sorted(self.inside.items())},
        }
        return hashlib.sha256(json.dumps(canon, sort_keys=True).encode()).hexdigest()[:16]

    def worktree(self, st: Store, reg: Registration) -> dict[str, Any]:
        """A registration to delete, with the state of its path (MRC-51, R2E-E1): ``present``
        (its directory goes), ``missing`` (only the registration goes) or ``foreign`` (a directory
        that is no longer this worktree: it is kept, only the registration goes)."""
        if reg.main:
            state = "present" if reg.exists else "missing"
        elif reg.path is None:
            state = "missing"
        else:
            try:
                state = worktree_state(st.common, reg.id, reg.path)
            except OSError as exc:  # MRC-53: an unreadable directory refuses, never reads as missing
                raise refuse(WtaCase.DIR_UNREADABLE, str(reg.path), f"cannot be read ({type(exc).__name__}: "
                             f"{exc.strerror or exc}): what is at this worktree's path cannot be said",
                             repo=str(reg.path))
        item = {"path": str(reg.path), "store": str(st.common), "id": reg.id, "main": reg.main,
                "state": state, "locked": reg.locked, "branch": reg.branch}
        self.worktrees.append(item)
        self.allowed.add(str(norm(reg.admin)))
        if reg.path is not None:
            self.leftovers(reg.path)
        if state == "present" and reg.path is not None:
            self.show.append(str(reg.path))
        if state == "foreign":
            self.kept.append({"store": str(st.common), "ref": str(reg.path), "sha": None, "kind": "directory",
                              "why": "not this worktree any more (its .git does not point at this registration): "
                                     "the directory is kept; only the registration goes"})
        return item

    def leftovers(self, path: Path) -> None:
        """``.<name>.wta-deleting-*`` beside ``path``: a directory this engine renamed aside and was
        killed before removing (R2E-E6). They are announced and removed by the next act."""
        parent = Path(path).parent
        if not parent.is_dir():
            return
        for p in sorted(parent.glob(f".{glob_escape(Path(path).name)}.wta-deleting-*")):
            if str(p) not in self.directories:
                self.directories.append(str(p))
                self.steps.insert(sum(1 for x in self.steps if x["op"] == "leftover"),
                                  {"op": "leftover", "path": str(p)})

    def branch(self, st: Store, ref: str, *, with_store: bool = False) -> dict[str, Any]:
        item = {"store": str(st.common), "ref": ref, "sha": st.refs[ref], "with_store": with_store}
        self.branches.append(item)
        return item

    def keep(self, st: Store, ref: str, why: str) -> None:
        self.kept.append({"store": str(st.common), "ref": ref, "sha": st.refs.get(ref), "why": why})

    def lock(self, common: Path) -> None:
        if str(common) not in self.locks:
            self.locks.append(str(common))
            self.leftovers(Path(common))


def glob_escape(name: str) -> str:
    return "".join(f"[{c}]" if c in "*?[" else c for c in name)


def _deletable_refs(st: Store) -> list[str]:
    """Every ref a store's deletion drops that is not a copy of a remote's: branches, tags, the stash."""
    return sorted(n for n in st.refs if not n.startswith("refs/remotes/"))


def _unreadable(st: Store, refs: list[str]) -> None:
    bad = [n for n in refs if n in st.bad_refs]
    if bad:
        raise Stop([Finding(WtaCase.REF_UNREADABLE, n, f"{st.bad_refs[n]}: its tip cannot be announced",
                            {"store": str(st.common), "ref": n}) for n in bad])


def _in_use(regs: list[Registration], ref: str, planned: set[str]) -> Registration | None:
    """A registration the act does not delete that git counts ``ref`` as checked out in: its HEAD,
    or a rebase or bisect in progress (R2E-E3). ``planned`` holds identities (admin dir and
    ``.git`` file, R2E-E4), never ids."""
    return next((r for r in regs if ref in r.holds and r.ident not in planned), None)


def _blind(regs: list[Registration], planned: set[str]) -> Registration | None:
    """A registration the act does not delete whose "checked out" cannot be read (R2E-E5)."""
    return next((r for r in regs if r.unreadable and r.ident not in planned), None)


def _refuse_blind(st: Store, planned: set[str]) -> None:
    """Planning a branch deletion while a worktree's HEAD cannot be read: refuse, never guess."""
    bad = [r for r in st.registrations if r.unreadable and r.ident not in planned]
    if bad:
        raise Stop([Finding(WtaCase.REF_UNREADABLE, f"HEAD of {r.label}",
                            f"{r.unreadable}: whether it has a branch of this plan checked out cannot be said",
                            {"store": str(st.common), "ref": f"HEAD of {r.label}"}) for r in bad])


def _plan_store(plan: Plan, st: Store) -> None:
    """The whole store goes: every branch with it, at its tip (G1: the store step re-reads them)."""
    _unreadable(st, sorted(n for n in st.bad_refs if n.startswith("refs/")))
    plan.stores.append(str(st.common))
    for ref in _deletable_refs(st):
        plan.branch(st, ref, with_store=True)


def _store_step(plan: Plan, st: Store, planned_ids: set[str], homes: set[str], directory: Path) -> None:
    plan.steps.append({"op": "store", "store": str(st.common), "dir": str(directory),
                       "planned": sorted(planned_ids), "homes": sorted(homes),
                       "refs": {b["ref"]: b["sha"] for b in plan.branches
                                if b["store"] == str(st.common) and b["with_store"]}})


def _others_hold(st: Store, planned_ids: set[str], homes: set[str]) -> list[str]:
    """Who else holds something in ``st`` (G3): a registration the plan does not delete, a record
    of another home (or one that cannot be read), another home's namespace."""
    out = [f"worktree {r.label}" for r in st.registrations if not r.main and r.ident not in planned_ids]
    out += [f"record of home {h}" + ("" if rec.data is not None else " (unreadable)")
            for h, rec in st.records.items() if h not in homes or rec.data is None]
    out += [f"branches of home {h}" for h in st.namespaces() if h not in homes]
    return out


# ---------------------------------------------------------------------- resolving a target


def _resolve(args: Any) -> tuple[Store, Registration | None, str | None]:
    """The store, registration and home id a remove/release command names."""
    home_id = getattr(args, "home_id", None)
    if getattr(args, "checkout", None):
        st = load(locate(args.checkout))
        reg = st.registration_at(Path(args.checkout))
        if reg is None:
            gd = git.run(["rev-parse", "--path-format=absolute", "--git-dir"], cwd=args.checkout)
            moved = next((r for r in st.registrations if not r.main and gd.code == 0
                          and r.admin == norm(gd.out.strip())), None)
            if moved is not None:
                raise refuse(WtaCase.WT_MOVED, args.checkout, f"registered at {moved.label}",
                             checkout=args.checkout, store=str(st.common))
            raise refuse(WtaCase.NOT_INSTALLED, args.checkout, "a store, not a checkout; " + known(st),
                         store=str(st.common))
    else:
        if not getattr(args, "store", None):
            raise refuse(WtaCase.USAGE_INVALID, "--checkout/--store", "name a checkout, or a store and a worktree or home id")
        st = open_store(args.store)
        reg = None
        if getattr(args, "worktree", None):
            reg = st.registration_at(Path(args.worktree)) or st.registration_id(args.worktree)
            if reg is None:
                raise refuse(WtaCase.NOT_INSTALLED, args.worktree, known(st), store=str(st.common))
        elif home_id:
            rec = st.records.get(home_id)
            if rec is not None and rec.data is None:
                raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
            if rec is not None and rec.checkout is not None:
                reg = st.registration_at(rec.checkout)
            elif rec is None:
                # G5 (R2E-E2): a release killed after its record step and before its worktree step.
                # The home's worktree is then the one registration no record names whose HEAD is
                # on this home's namespace (where `wta add` put it).
                pre = f"{NAMESPACE}{home_id}/"
                cands = [r for r in st.registrations if not r.main and r.branch and r.branch.startswith(pre)
                         and st.record_for(r) is None]
                reg = cands[0] if len(cands) == 1 else None
        else:
            raise refuse(WtaCase.USAGE_INVALID, "--worktree/--home-id", "with --store, name a worktree or a home id")
    if reg is not None and home_id is None:
        rec = st.record_for(reg)
        if rec is not None:
            home_id = rec.home_id
        else:
            corrupt = [r for r in st.records.values() if r.data is None]
            if corrupt:  # a record we cannot read may be this checkout's: we cannot say whose it is
                raise Stop([Finding(WtaCase.REC_UNREADABLE, str(r.file), r.error, {"store": str(st.common)})
                            for r in corrupt])
    if home_id is not None:
        rec = st.records.get(home_id)
        if rec is not None and rec.data is None:
            raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
    return st, reg, home_id


def _locks_for_store_target(args: Any) -> list[Path]:
    if getattr(args, "checkout", None):
        try:
            return [locate(args.checkout)]
        except Stop as stop:  # an orphan or a leftover (_remnant): no store, or the one a leftover names
            return _remnant_locks("release", args.checkout, args, stop)
    if not getattr(args, "store", None):
        raise refuse(WtaCase.USAGE_INVALID, "--checkout/--store", "name a checkout, or a store and a worktree or home id")
    try:
        return [store_common(args.store)]
    except Stop:
        return []  # no store: only its leftovers can be in the plan, and the planner says so


def _remnant_locks(verb: str, checkout: str | None, args: Any, stop: Stop) -> list[Path]:
    try:
        return [Path(s) for s in _remnant(verb, args, stop, checkout).locks]
    except Stop:
        return []


def _orphan_store(checkout: Path) -> Path | None:
    """The store a worktree's ``.git`` file names (``<store>/worktrees/<id>``), or None."""
    target = gitfile_target(checkout)
    return target.parent.parent if target is not None and target.parent.name == "worktrees" else None


def _remnant(verb: str, args: Any, stop: Stop, checkout: str | None = None) -> Plan:
    """What a killed act left that its target no longer leads to (G5; R2E-E2, R2E-E6), or ``stop``.

    ``--checkout P`` whose ``.git`` points into a store that is gone: a release deleted the whole
    store and was killed before the worktree's directory. P is announced as a directory, removed
    only while its ``.git`` still points there. (While the store exists, an orphan stays
    WTA-WT-ORPHANED: wta never deletes it on a guess.) ``--checkout P`` or ``--store S`` with
    nothing at the path: the leftovers renamed aside beside it, and the registration a leftover's
    ``.git`` still names (a worktree step killed between the directory and the registration)."""
    plan = Plan(verb)
    case = stop.findings[0].case if stop.findings else None
    checkout = checkout or getattr(args, "checkout", None)
    if checkout:
        p = Path(checkout)
        target = gitfile_target(p) if p.is_dir() else None
        store = _orphan_store(p) if target is not None else None
        if case is WtaCase.WT_ORPHANED and store is not None and not os.path.lexists(store):
            p = norm(p)
            plan.leftovers(store)
            plan.leftovers(p)
            plan.directories.append(str(p))
            plan.show.append(str(p))
            plan.steps.append({"op": "orphan", "path": str(p), "target": str(target)})
            plan.notes.append(f"{p}: its .git points at {target}, which is gone (an act deleted the registration "
                              "or the store and stopped before the directory); the directory is announced on its own")
        elif not os.path.lexists(p) and p.parent.is_dir():
            p = norm(p.parent) / p.name
            plan.leftovers(p)
            for d in list(plan.directories):
                store = _orphan_store(Path(d))
                admin = gitfile_target(Path(d))
                if store is None or not admin.is_dir() or not admin_points_at(admin, p):
                    continue
                st = load(norm(store))
                reg = st.registration_id(admin.name)
                if reg is not None:
                    plan.lock(st.common)
                    plan.steps.append({"op": "worktree", "item": plan.worktree(st, reg)})
    elif getattr(args, "store", None) and case is WtaCase.NOT_INSTALLED:
        p = Path(args.store)
        if not os.path.lexists(p) and p.parent.is_dir():
            plan.leftovers(norm(p.parent) / p.name)
    if plan.directories:
        return plan
    raise stop


def _repository(plan: Plan, st: Store, reg: Registration) -> None:
    """The main worktree of a non-bare repository is the repository: it goes whole, with its store.

    MRC-58 (DEF-MRC56-002, owner step-2h Q1): the worktrees and homes that use it are LISTED
    (``store_states[].users``, "loses its store"), as one level down, never a refusal. The store step
    keeps the repository if anyone else holds something in it by then."""
    plan.lock(st.common)
    plan.worktree(st, reg)
    _plan_store(plan, st)
    _store_step(plan, st, {r.ident for r in st.registrations}, set(st.records) | set(st.namespaces()), reg.path)


# ---------------------------------------------------------------------- each verb's plan


def plan_remove(args: Any) -> Plan:
    """A home's worktree: its directory and registration. Its branch stays (release deletes it)."""
    try:
        st, reg, hid = _resolve(args)
    except Stop as stop:
        return _remnant("remove", args, stop)
    plan = Plan("remove")
    plan.own = {hid} if hid else set()
    if reg is None:
        raise refuse(WtaCase.NOT_INSTALLED, hid or "?", "no checkout for this home; " + known(st),
                     store=str(st.common))
    if reg.main:
        _repository(plan, st, reg)
        return plan
    plan.lock(st.common)
    item = plan.worktree(st, reg)
    if reg.branch and reg.branch in st.refs:
        plan.keep(st, reg.branch, "remove keeps the home's branch; `wta release` deletes it")
    rec = st.record_for(reg)
    if rec is not None and rec.data is not None:
        # an update, not a deletion: the record no longer names a checkout (first, so a re-run finds it)
        plan.steps.append({"op": "record", "store": str(st.common), "home_id": rec.home_id, "clear": True})
    plan.steps.append({"op": "worktree", "item": item})
    _siblings(plan, st, {reg.id})
    return plan


def plan_release(args: Any) -> Plan:
    """A home's whole hold on a store: its worktree, its namespace branches, its record, and the
    store itself when no other home holds anything in it."""
    try:
        st, reg, hid = _resolve(args)
    except Stop as stop:
        return _remnant("release", args, stop)
    plan = Plan("release")
    plan.own = {hid} if hid else set()
    if reg is not None and reg.main:
        _repository(plan, st, reg)
        return plan
    ns = st.namespace_refs(hid) if hid else []
    rec = st.records.get(hid) if hid else None
    if reg is None and not ns and rec is None:
        raise refuse(WtaCase.NOT_INSTALLED, hid or "?", "nothing of this home in the store; " + known(st),
                     store=str(st.common))
    _unreadable(st, ns)
    plan.lock(st.common)
    planned = {reg.ident} if reg is not None else set()
    homes = {hid} if hid else set()
    wt_item = plan.worktree(st, reg) if reg is not None else None
    whole = st.managed and st.bare and not _others_hold(st, planned, homes)
    # G5 (R2E-E2): the branches, the record and the store go BEFORE the worktree, as in remove,
    # so a re-run by --checkout still finds the store (through the worktree's .git file) and
    # what is left in it. After a whole store's step the worktree is an orphan, which a re-run
    # by --checkout announces as a directory (_plan_remnant).
    if whole:
        _plan_store(plan, st)
        _store_step(plan, st, planned, homes, st.common)
    else:
        if ns:
            _refuse_blind(st, planned)
        for ref in ns:
            user = _in_use(st.registrations, ref, planned)
            if user is not None:
                plan.keep(st, ref, f"in use by {user.label}")
                continue
            plan.steps.append({"op": "branch", "item": plan.branch(st, ref), "planned": sorted(planned)})
        if rec is not None:
            item = {"store": str(st.common), "home_id": hid}
            plan.records.append(item)
            plan.steps.append({"op": "record", "store": str(st.common), "home_id": hid, "item": item})
    if wt_item is not None:
        plan.steps.append({"op": "worktree", "item": wt_item})
    _siblings(plan, st, {reg.id} if reg is not None else set())
    return plan


def plan_close_out_worktree(args: Any) -> Plan:
    """One worktree: its directory, plus its branch when this home owns it and no other worktree
    has it checked out (design §2.2)."""
    path = Path(args.worktree)
    try:
        st = load(locate(path))
    except Stop as stop:
        return _remnant("close-out", args, stop, args.worktree)
    reg = st.registration_at(path)
    if reg is None:
        raise refuse(WtaCase.NOT_INSTALLED, str(path), "no registration of its repository is at this path; "
                     + known(st), store=str(st.common), checkout=str(path))
    if reg.main:
        raise refuse(WtaCase.USAGE_INVALID, str(path), "the main worktree is its repository: "
                     f"`wta remove --checkout {path}` announces the repository's deletion", checkout=str(path))
    plan = Plan("close-out")
    plan.lock(st.common)
    rec = st.record_for(reg)
    hid = rec.home_id if rec is not None else None
    plan.own = {hid} if hid else set()
    wt_item = plan.worktree(st, reg)
    ref = reg.branch
    if ref and ref in st.refs:
        owner = ref[len(NAMESPACE):].split("/", 1)[0] if ref.startswith(NAMESPACE) else None
        user = _in_use(st.registrations, ref, {reg.ident})
        if owner is None or owner == hid:
            _refuse_blind(st, {reg.ident})
        if owner is not None and owner != hid:
            plan.keep(st, ref, f"the branch of home {owner}, not this worktree's home ({hid or 'none recorded'})")
        elif user is not None:
            plan.keep(st, ref, f"in use by {user.label}")
        else:
            plan.steps.append({"op": "branch", "item": plan.branch(st, ref), "planned": [reg.ident]})
    elif ref and ref in st.bad_refs:
        _unreadable(st, [ref])
    if rec is not None:
        item = {"store": str(st.common), "home_id": rec.home_id}
        plan.records.append(item)
        plan.steps.append({"op": "record", "store": str(st.common), "home_id": rec.home_id, "item": item})
    plan.steps.append({"op": "worktree", "item": wt_item})
    return plan


@dataclass
class Holdings:
    """What a directory holds, for the close-out planner: the checkouts and repositories it finds
    this home's own registrations through. What the ANNOUNCEMENT lists is ``inventory``'s."""
    #: (checkout, the admin dir its ``.git`` file names): a worktree of some store; the admin exists
    worktrees: list[tuple[Path, Path]] = field(default_factory=list)
    #: a ``.git`` file naming a ``worktrees/<id>`` that does not exist
    orphans: list[Path] = field(default_factory=list)
    #: a directory holding a ``.git`` directory: a repository
    repos: list[Path] = field(default_factory=list)
    bares: list[Path] = field(default_factory=list)
    #: what cannot be read, and why
    unreadable: list[tuple[Path, str]] = field(default_factory=list)


def _why(exc: OSError) -> str:
    return f"{type(exc).__name__}: {exc.strerror or exc}"


def _is_bare(dirnames: list[str], filenames: list[str]) -> bool:
    return "HEAD" in filenames and "objects" in dirnames and "refs" in dirnames


def _walk(root: Path) -> Holdings:
    """Every checkout and repository under ``root``. MRC-56: the walk stops at nothing but a
    ``.git`` directory or a bare repository's own files -- not at a checkout, not at a home -- and
    follows no symlink (a removal never follows one either)."""
    h = Holdings()

    def onerror(exc: OSError) -> None:
        h.unreadable.append((Path(exc.filename or root), _why(exc)))

    for dirpath, dirnames, filenames in os.walk(root, onerror=onerror):
        d = Path(dirpath)
        try:
            # MRC-58 (R2H-E9): `.git` first -- a work tree may hold HEAD, objects/ and refs/
            if ".git" in filenames:
                _gitfile(d, h)
            elif ".git" in dirnames:
                h.repos.append(d)
            elif _is_bare(dirnames, filenames):  # a bare repository
                if d != root:
                    h.bares.append(d)
                dirnames[:] = []
                continue
            dirnames[:] = sorted(x for x in dirnames if x != ".git" and not (d / x).is_symlink())
        except OSError as exc:  # MRC-58 (R2H-E8): a path too long, a race: cannot be listed
            h.unreadable.append((Path(exc.filename or d), _why(exc)))
            dirnames[:] = []
    return h


def _gitfile(d: Path, h: Holdings) -> None:
    text, err = _read_text(d / ".git")
    if text is None:
        h.unreadable.append((d / ".git", err))
        return
    target, _ = _resolve_gitdir(d / ".git", text.splitlines()[0] if text.strip() else "")
    if target.parent.name != "worktrees":
        return  # a submodule's git dir, or another layout: content of its repository
    try:
        os.stat(target)
    except (FileNotFoundError, NotADirectoryError):
        h.orphans.append(d)
        return
    except OSError as exc:
        h.unreadable.append((target, _why(exc)))
        return
    h.worktrees.append((d, norm(target)))


def _aside_of(c: Path, reg: Registration) -> bool:
    """``c`` is ``reg``'s worktree renamed aside by this engine and left by a kill (R2E-E6): a
    ``.<name>.wta-deleting-*`` beside the registered path, which is gone."""
    return (reg.path is not None and ".wta-deleting-" in c.name and norm(_original(c)) == norm(reg.path)
            and not os.path.lexists(reg.path))


def _original(root: Path) -> Path:
    """What a leftover ``.<name>.wta-deleting-*`` was (its own path otherwise)."""
    if root.name.startswith(".") and ".wta-deleting-" in root.name:
        return root.parent / root.name[1:].split(".wta-deleting-", 1)[0]
    return root


def _ns_owner(ref: str | None) -> str | None:
    """The home whose namespace ``ref`` is in (``refs/heads/home/<id>/...``), or None."""
    if ref and ref.startswith(NAMESPACE) and "/" in ref[len(NAMESPACE):]:
        return ref[len(NAMESPACE):].split("/", 1)[0]
    return None


def _owner(st: Store, reg: Registration) -> tuple[str | None, str | None]:
    """Whose ``reg`` is, by what the store says -- never by where it sits (R2F-E3, R2G-E7): the
    home its record names, else the home whose namespace its HEAD is on. (home id, how)."""
    rec = st.record_for(reg)
    if rec is not None:
        return rec.home_id, "record"
    o = _ns_owner(reg.branch)
    return (o, "namespace") if o is not None else (None, None)


def _within(path: str | Path, root: str | Path) -> str | None:
    """``path`` relative to ``root`` when it lies inside it (or is it: ``"."``), by file identity
    of the ancestors (R2G-E2: never as text); None otherwise. Paths that no longer exist are
    compared by their resolved text."""
    p = Path(path)
    want = ident(root)
    rel: list[str] = []
    while True:
        here = ident(p)
        if (here is not None and here == want) or (want is None and here is None and norm(p) == norm(root)):
            return "/".join(reversed(rel)) or "."
        if p.parent == p:
            return None
        rel.append(p.name)
        p = p.parent


# ---------------------------------------------------------------------- MRC-56: the listing


class _Unread(Exception):
    """MRC-58 (R2H-E11): git cannot report the state of a repository: it refuses like a directory
    that cannot be read (WTA-DIR-UNREADABLE), never a constant state."""

    def __init__(self, path: Path | str, why: str) -> None:
        super().__init__(f"{path}: {why}")
        self.path = Path(path)
        self.why = why


#: stderr lines that mean git skipped something it should have read
_SKIPPED = ("ignoring broken", "could not open", "permission denied", "unable to read", "unable to access")


def _g(gitdir: Path, args: list[str], *, work: Path | None = None, stdin: str | None = None,
       ok: tuple[int, ...] = (0,)) -> str:
    """One read-only git query against ``gitdir`` (and ``work``), named by the engine. A non-zero
    exit, or a warning that git skipped something, is ``_Unread``. GIT_OPTIONAL_LOCKS=0: nothing
    is written."""
    env = {"GIT_DIR": str(gitdir)}
    if work is not None:
        env["GIT_WORK_TREE"] = str(work)
    r = git.run(args, cwd=work if work is not None else gitdir, stdin=stdin, timeout=120, env=env)
    skipped = [x for x in r.err.splitlines() if any(k in x.lower() for k in _SKIPPED)]
    if r.code not in ok or skipped:
        raise _Unread(work if work is not None else gitdir,
                      f"git cannot report its state: `git {' '.join(args[:2])}` exited {r.code}: "
                      f"{(skipped[0] if skipped else r.err.strip())[:200]}")
    return r.out


def _diff(work: Path, gitdir: Path, tip: str | None) -> str:
    """``git diff HEAD`` (against ``tip``, the HEAD announced): the content of every tracked change,
    staged or not. With no commit yet: the index against nothing, then the work tree."""
    opts = ["--binary", "--no-ext-diff", "--no-textconv", "--ignore-submodules=none"]
    if tip:
        return _g(gitdir, ["diff", *opts, tip, "--", ".", _NOT_THE_LOCK], work=work)
    return (_g(gitdir, ["diff", "--cached", *opts, "--", ".", _NOT_THE_LOCK], work=work) + "\0"
            + _g(gitdir, ["diff", *opts, "--", ".", _NOT_THE_LOCK], work=work))


def _work_sig(work: Path, gitdir: Path, tip: str | None) -> str:
    """git's view of the changes, independent of the branch ref (an act may delete the branch
    before it removes the worktree): the untracked files git reports and ``git diff <tip>``."""
    st = _g(gitdir, ["status", "--porcelain=v2", "--untracked-files=all", "--ignore-submodules=none", "--", ".",
                     _NOT_THE_LOCK], work=work)
    untracked = "\n".join(x for x in st.splitlines() if x.startswith("? "))
    return hashlib.sha256((untracked + "\0" + _diff(work, gitdir, tip)).encode()).hexdigest()[:16]


def _git_state(work: Path, gitdir: Path) -> tuple[dict[str, Any], str]:
    """git's own state of a checkout, for the listing: branch, tip, upstream, unpushed (ahead)
    count, uncommitted and untracked counts, a hash of the whole status, and (MRC-58, R2H-E2) with
    every untracked file reported on its own (-uall, never --ignored) and a hash of ``git diff
    HEAD``, so a second edit to a modified file, or a new file in an untracked directory, changes
    the plan. Also returns the signature ``_work_sig`` computes. Raises ``_Unread`` when git
    cannot say (R2H-E11). Read with GIT_OPTIONAL_LOCKS=0: nothing is written."""
    text = _g(gitdir, ["status", "--porcelain=v2", "--branch", "--untracked-files=all", "--ignore-submodules=none",
                       "--", ".", _NOT_THE_LOCK], work=work)
    out: dict[str, Any] = {"branch": None, "tip": None, "upstream": None, "unpushed": None, "changes": 0,
                           "untracked": 0}
    for line in text.splitlines():
        if line.startswith("# branch.oid "):
            v = line.split(" ", 2)[2]
            out["tip"] = None if v == "(initial)" else v
        elif line.startswith("# branch.head "):
            v = line.split(" ", 2)[2]
            out["branch"] = None if v == "(detached)" else "refs/heads/" + v
        elif line.startswith("# branch.upstream "):
            out["upstream"] = line.split(" ", 2)[2]
        elif line.startswith("# branch.ab "):
            out["unpushed"] = int(line.split()[2].lstrip("+"))
        elif line[:2] in ("1 ", "2 ", "u "):
            out["changes"] += 1
        elif line.startswith("? "):
            out["untracked"] += 1
    out["status"] = hashlib.sha256(text.encode()).hexdigest()[:16]
    diff = _diff(work, gitdir, out["tip"])
    out["diff"] = hashlib.sha256(diff.encode()).hexdigest()[:16]
    untracked = "\n".join(x for x in text.splitlines() if x.startswith("? "))
    return out, hashlib.sha256((untracked + "\0" + diff).encode()).hexdigest()[:16]


# ---------------------------------------------------------------------- MRC-58: commits only here


def _refs_in(ctx: Path) -> list[tuple[str, str]]:
    """(sha, name) of every ref git shows in the git dir ``ctx`` (a worktree's admin dir shows the
    shared refs and its own per-worktree refs)."""
    out = _g(ctx, ["for-each-ref", "--format=%(objectname) %(refname)"])
    return [(a, b) for a, _, b in (x.partition(" ") for x in out.splitlines()) if b]


def _head_of(ctx: Path) -> str | None:
    return _g(ctx, ["rev-parse", "-q", "--verify", "HEAD"], ok=(0, 1)).strip() or None


def _reflogs_in(ctx: Path) -> list[tuple[str, str]]:
    """(ref, sha) of every reflog entry in ``ctx``: HEAD's, each per-worktree ref's, and the
    shared refs' (stash@{n} included)."""
    out = _g(ctx, ["reflog", "show", "--all", "--format=%H %gD"])
    res = []
    for line in out.splitlines():
        sha, _, sel = line.partition(" ")
        if sel:
            res.append((sel.rsplit("@{", 1)[0], sha))
    return res


def _git_dirs_under(d: Path) -> list[Path]:
    """The submodules' git dirs under ``d`` (``<git dir>/modules``): every directory there that is a
    git dir. Its own submodules are found from it in turn."""
    found: list[Path] = []
    if not os.path.isdir(d):
        return found

    def onerror(exc: OSError) -> None:
        raise _Unread(Path(exc.filename or d), _why(exc))

    for dirpath, dirnames, filenames in os.walk(d, onerror=onerror):
        if "HEAD" in filenames and "objects" in dirnames and "refs" in dirnames:
            found.append(Path(dirpath))
            dirnames[:] = []
    return sorted(found)


def _contexts(repo: Path) -> list[Path]:
    """A git dir and the admin dir of each of its worktrees."""
    wroot = repo / "worktrees"
    try:
        return [repo] + (sorted(p for p in wroot.iterdir() if p.is_dir()) if wroot.is_dir() else [])
    except OSError as exc:
        raise _Unread(wroot, _why(exc)) from exc


def _rev_list(repo: Path, pos: set[str], neg: set[str]) -> list[str]:
    """Commits reachable from ``pos`` and from none of ``neg`` (objects that no longer exist are
    dropped first: a reflog may name a pruned commit). Newest first."""
    def commits(shas: set[str]) -> list[str]:
        if not shas:
            return []
        out = _g(repo, ["cat-file", "--batch-check=%(objectname) %(objecttype)"],
                 stdin="".join(f"{s}^{{commit}}\n" for s in sorted(shas)))
        return [x.split()[0] for x in out.splitlines() if x.endswith(" commit")]

    keep = commits(pos)
    if not keep:
        return []
    out = _g(repo, ["rev-list", "--stdin"], stdin="".join(f"{s}\n" for s in keep)
             + "".join(f"^{s}\n" for s in commits(neg)))
    return out.split()


def _merge(into: list[str], more: list[str]) -> None:
    seen = set(into)
    into += [s for s in more if s not in seen and not seen.add(s)]


def only_here_repo(repo: Path) -> tuple[list[str], list[str]]:
    """Every commit a git dir ``repo`` deleted whole takes with it (owner step-2h Q1): reachable
    from any of its refs, HEADs, reflog entries and per-worktree refs (in each worktree's admin
    dir), and from no remote-tracking ref -- and the same for each submodule's git dir below it,
    against that submodule's own remotes. Returns (shas newest first, the git dirs asked)."""
    shas: list[str] = []
    froms: list[str] = []
    todo = [norm(repo)]
    while todo:
        r = todo.pop(0)
        if str(r) in froms:
            continue
        froms.append(str(r))
        pos: set[str] = set()
        neg: set[str] = set()
        for ctx in _contexts(r):
            for sha, name in _refs_in(ctx):
                (neg if name.startswith("refs/remotes/") else pos).add(sha)
            h = _head_of(ctx)
            if h:
                pos.add(h)
            pos |= {sha for name, sha in _reflogs_in(ctx) if not name.startswith("refs/remotes/")}
            todo += _git_dirs_under(ctx / "modules")
        _merge(shas, _rev_list(r, pos, neg))
    return shas, froms


def only_here_worktree(st: Store, admin: Path, deleted: dict[str, str], planned: set[str]) -> tuple[list[str], list[str]]:
    """Every commit a linked worktree's deletion takes with it: reachable from its HEAD, its
    per-worktree refs (refs/worktree/*, refs/bisect/*), their reflogs and HEAD's, and each branch
    the plan deletes in its store (with that branch's reflog) -- and from nothing that stays: no
    remote-tracking ref, no ref of the store the plan keeps, no other worktree's detached HEAD.
    Plus each submodule's git dir in its admin dir (``modules/**``), which goes whole."""
    pos: set[str] = set(deleted.values())
    for sha, name in _refs_in(admin):
        if name.startswith(PER_WORKTREE):
            pos.add(sha)
    h = _head_of(admin)
    if h:
        pos.add(h)
    pos |= {sha for name, sha in _reflogs_in(admin) if name == "HEAD" or name.startswith(PER_WORKTREE)
            or name in deleted}
    neg = {sha for sha, name in _refs_in(st.common) if name not in deleted}
    neg |= {r.detached for r in st.registrations if r.detached and str(norm(r.admin)) not in planned}
    shas = _rev_list(st.common, pos, neg)
    froms = [str(norm(admin))]
    for sub in _git_dirs_under(admin / "modules"):
        more, f2 = only_here_repo(sub)
        _merge(shas, more)
        froms += [f for f in f2 if f not in froms]
    return shas, froms


def _oh_fields(shas: list[str], froms: list[str]) -> dict[str, Any]:
    return {"only_here_count": len(shas), "only_here": shas[:ONLY_HERE_MAX], "only_here_from": froms}


def _readable(top: Path, bad: list[tuple[Path, str]]) -> None:
    """MRC-58 (R2H-E5): every directory inside a git dir the walk does not list (a ``.git``, a bare
    repository) is read too, so one that cannot be read refuses before anything is deleted."""
    def onerror(exc: OSError) -> None:
        bad.append((Path(exc.filename or top), _why(exc)))

    for _dirpath, dirnames, _filenames in os.walk(top, onerror=onerror):
        dirnames.sort()


def _get(cache: dict[str, Store], common: Path) -> Store:
    key = str(norm(common))
    if key not in cache:
        cache[key] = load(Path(key))
    return cache[key]


def inventory(plan: Plan, root: Path, cache: dict[str, Store]) -> tuple[list[dict[str, Any]], list[tuple[Path, str]]]:
    """Everything inside ``root`` (model ListNested; owner step-2g Q1): every git entry and every
    home, each with its state. The walk stops at nothing but a ``.git`` directory and a bare
    repository's own files, and follows no symlink. ``root`` itself is not an item (it is the
    announced worktree, home or directory), nor is a worktree this plan deletes by its own step.
    Returns the items and what could not be read (which refuses: it cannot be listed)."""
    root = Path(root)
    items: list[dict[str, Any]] = []
    bad: list[tuple[Path, str]] = []
    seen: dict[tuple[int, int], Path] = {}
    homes: dict[tuple[int, int], dict[str, Any]] = {}
    repos: list[tuple[str, Path, Path]] = []
    reach: set[str] = set(plan.locks)

    def onerror(exc: OSError) -> None:
        bad.append((Path(exc.filename or root), _why(exc)))

    def home(d: Path, how: str, hid: str | None = None) -> None:
        key = ident(d)
        if key is None:
            return
        it = homes.get(key)
        if it is None:
            it = homes[key] = {"kind": "home", "path": str(d), "found_by": [], "home_ids": []}
            items.append(it)
        if how not in it["found_by"]:
            it["found_by"].append(how)
        if hid is not None and hid not in it["home_ids"]:
            it["home_ids"].append(hid)

    root_id = ident(root)
    for dirpath, dirnames, filenames in os.walk(root, onerror=onerror):
        d = Path(dirpath)
        try:
            key = ident(d)
            if key is not None:
                seen[key] = d
            if d == root:
                if ".git" in dirnames:  # the root's own git dir (a repository's main worktree): R2H-E5
                    _readable(d / ".git", bad)
                dirnames[:] = sorted(x for x in dirnames if x != ".git" and not (d / x).is_symlink())
                continue
            # MRC-58 (R2H-E9): `.git` before "bare" -- a work tree may hold HEAD, objects/ and refs/
            if ".git" not in filenames and ".git" not in dirnames and _is_bare(dirnames, filenames):
                repos.append(("store", d, norm(d)))
                _readable(d, bad)  # R2H-E5: the walk lists nothing inside a store, but reads it all
                dirnames[:] = []
                continue
            if "installed" in dirnames and "skills" in dirnames:
                home(d, "layout")
            if DESCRIPTOR in filenames:
                home(d, "descriptor")
            if HOME_MARKER in filenames:
                home(d, "marker")
                for hid, stores in sorted((read_home_marker(d) or {}).items()):
                    home(d, "marker", hid)
                    reach.update(stores)
            if ".git" in filenames:
                _gitfile_item(plan, root, d, cache, items, bad, reach)
            elif ".git" in dirnames:
                repos.append(("repository", d, norm(d / ".git")))
                _readable(d / ".git", bad)
            dirnames[:] = sorted(x for x in dirnames if x != ".git" and not (d / x).is_symlink())
        except OSError as exc:  # MRC-58 (R2H-E8): a path too long cannot be listed: refuse, never `internal`
            bad.append((Path(exc.filename or d), _why(exc)))
            dirnames[:] = []
    for kind, d, common in repos:
        try:
            st = _get(cache, common)
        except OSError as exc:
            bad.append((Path(exc.filename or d), _why(exc)))
            continue
        reach.add(str(st.common))
        # R2H-E11: a ref git cannot read refuses like an unreadable directory (it cannot be listed)
        bad += [(st.common if n.startswith("HEAD of") else st.common / n, f"a ref git cannot read: {why}")
                for n, why in sorted(st.bad_refs.items())]
        # E6 (DEF-MRC56-001): a store found inside is locked through the act, as close-out --home does
        if str(st.common) not in plan.locks:
            plan.locks.append(str(st.common))
        item: dict[str, Any] = {"kind": kind, "path": str(d), "store": str(st.common),
                                "refs": {n: st.refs[n] for n in _deletable_refs(st)},
                                "unreadable_refs": dict(sorted(st.bad_refs.items())),
                                "homes": sorted(set(st.records) | set(st.namespaces()))}
        users = []
        for r in st.registrations:
            if r.main or (r.path is not None and ident(r.path) in seen):
                continue  # deleted with the directory, and listed there
            hid, by = _owner(st, r)
            users.append({"path": r.label, "id": r.id, "state": "present" if r.exists else "missing",
                          "home_id": hid, "home_by": by, "branch": r.branch,
                          "tip": st.refs.get(r.branch) if r.branch else r.detached})
        item["users"] = users
        try:
            if kind == "repository":
                item.update(_git_state(d, d / ".git")[0])
            item.update(_oh_fields(*only_here_repo(st.common)))
        except _Unread as u:
            bad.append((u.path, u.why))
            continue
        items.append(item)
    for common in sorted(reach):  # a home a record names (R2G-E8), in any store the walk reached
        if not os.path.isdir(common):
            continue
        st = _get(cache, Path(common))
        for rec in st.records.values():
            hd = rec.home
            k = ident(hd) if hd is not None else None
            if rec.data is not None and k is not None and k in seen and k != root_id:
                home(seen[k], f"record in {st.common}", rec.home_id)
    for it in items:
        if it["kind"] == "home":
            it["found_by"].sort()
            it["home_ids"].sort()
    items.sort(key=lambda i: (i["path"], i["kind"]))
    return items, bad


def _gitfile_item(plan: Plan, root: Path, d: Path, cache: dict[str, Store], items: list[dict[str, Any]],
                  bad: list[tuple[Path, str]], reach: set[str]) -> None:
    """A ``.git`` file inside a deleted directory: a worktree of some store (registered here, at
    another path, or not at all), an orphan whose registration or store is gone, or a gitlink.

    MRC-58: a gitlink whose git dir lies inside ``root`` (it goes with it) names that git dir's
    commits only here; a worktree's git data (its admin dir, its store) lies outside and stays, so
    it names none here -- its store, if deleted too, is an item (or a ``store_states`` entry) of its
    own."""
    text, err = _read_text(d / ".git")
    if text is None:
        bad.append((d / ".git", err))
        return
    target, _ = _resolve_gitdir(d / ".git", text.splitlines()[0] if text.strip() else "")
    item: dict[str, Any] = {"kind": "worktree", "path": str(d), "gitdir": str(target)}
    if target.parent.name != "worktrees":
        item["kind"] = "gitlink"  # a submodule's checkout, or another layout
        try:
            item.update(_git_state(d, target)[0])
            inner = os.path.isdir(target) and _within(target, root) is not None
            item.update(_oh_fields(*only_here_repo(target)) if inner else _oh_fields([], []))
        except _Unread as u:
            bad.append((u.path, u.why))
            return
        items.append(item)
        return
    try:
        os.stat(target)
    except (FileNotFoundError, NotADirectoryError):
        item.update({"store": str(target.parent.parent), "id": target.name, "registration": "gone",
                     "registered_at": None, "home_id": None, "home_by": None})
        item.update(_oh_fields([], []))
        items.append(item)
        return
    except OSError as exc:
        bad.append((target, _why(exc)))
        return
    here = admin_points_at(target, d)
    if here and str(norm(target)) in plan.allowed:
        return  # a worktree this plan deletes by its own step: announced in delete.worktrees
    st = _get(cache, target.parent.parent)
    reach.add(str(st.common))
    reg = st.registration_id(target.name)
    hid, by = _owner(st, reg) if reg is not None else (None, None)
    item.update({"store": str(st.common), "id": target.name,
                 "registration": "here" if here else ("elsewhere" if reg is not None else "none"),
                 "registered_at": None if here or reg is None else reg.label, "home_id": hid, "home_by": by})
    try:
        item.update(_git_state(d, target)[0])
    except _Unread as u:
        bad.append((u.path, u.why))
        return
    item.update(_oh_fields([], []))
    items.append(item)


def _roots(plan: Plan) -> list[Path]:
    """The directories ``plan`` removes, outermost only (a walk of one covers what is inside it)."""
    cands = sorted({norm(w["path"]) for w in plan.worktrees if w["state"] == "present" and w["path"] != "None"}
                   | {norm(d) for d in plan.directories if os.path.lexists(d)})
    out: list[Path] = []
    for c in cands:
        if not any(c == o or c.is_relative_to(o) for o in out):
            out.append(c)
    return out


def list_inside(plan: Plan) -> None:
    """MRC-56 (model ListNested): list everything inside each directory ``plan`` removes into
    ``plan.inside`` (the digest covers it). The only refusal left: a directory that cannot be
    read cannot be listed (WTA-DIR-UNREADABLE). Runs at announce and again under the locks."""
    cache: dict[str, Store] = {}
    found: list[tuple[Path, str, str]] = []
    plan.inside = {}
    for r in _roots(plan):
        items, bad = inventory(plan, r, cache)
        plan.inside[str(r)] = items
        found += [(p, why, f"what {r} holds cannot be listed") for p, why in bad]
    found += [(p, why, "what this verb deletes cannot be described") for p, why in describe_targets(plan, cache)]
    # a repository whose git status failed because of an unreadable directory inside it is explained
    # by that directory's own finding: name the directory once, not the repository too
    paths = [p for p, _, _ in found]
    found = [(p, why, what) for p, why, what in found
             if not (why.startswith("git cannot report") and any(q != p and _under_path(q, p) for q in paths))]
    if found:
        raise Stop([Finding(WtaCase.DIR_UNREADABLE, str(p), f"cannot be read ({why}): {what}, so it cannot be "
                            "announced or deleted", {"repo": str(p)}) for p, why, what in found])


def _under_path(q: Path, p: Path) -> bool:
    try:
        return Path(os.path.abspath(q)).is_relative_to(os.path.abspath(p))
    except (OSError, ValueError):
        return False


def _admin_of(w: dict[str, Any]) -> Path:
    return Path(w["store"]) if w["main"] else Path(w["store"]) / "worktrees" / w["id"]


def _deleted_refs(plan: Plan, store: str) -> dict[str, str]:
    return {b["ref"]: b["sha"] for b in plan.branches if b["store"] == store}


#: the state fields a deleted worktree carries (MRC-58), None when its directory is not this worktree
TARGET_STATE = ("tip", "upstream", "unpushed", "changes", "untracked", "status", "diff")


def target_state(plan: Plan, w: dict[str, Any], st: Store) -> tuple[dict[str, Any], dict[str, Any]]:
    """A deleted worktree's own state (MRC-58, R2H-E3, E1, E7): git's view of its changes when its
    directory is this worktree, and the commits only its deletion takes. Returns (the fields the
    announcement prints, the secret the act compares). Raises ``_Unread``."""
    admin = _admin_of(w)
    planned = {str(norm(_admin_of(x))) for x in plan.worktrees}
    if w["main"]:
        shas, froms = only_here_repo(Path(w["store"]))
    elif os.path.isdir(admin):
        shas, froms = only_here_worktree(st, admin, _deleted_refs(plan, w["store"]), planned)
    else:
        shas, froms = [], []
    fields: dict[str, Any] = dict.fromkeys(TARGET_STATE)
    sig = None
    if w["state"] == "present" and os.path.isdir(admin):
        state, sig = _git_state(Path(w["path"]), admin)
        fields.update({k: state[k] for k in TARGET_STATE})
    fields.update(_oh_fields(shas, froms))
    return fields, {"work": sig, "only_here": shas}


def store_state(plan: Plan, st: Store) -> tuple[dict[str, Any], dict[str, Any]]:
    """A store this plan deletes whole (MRC-58): its commits only here, its homes, and every
    worktree that uses it and that the plan does not delete -- it loses its store
    (DEF-MRC56-002: listed one level up as one level down)."""
    planned = {str(norm(_admin_of(x))) for x in plan.worktrees}
    shas, froms = only_here_repo(st.common)
    users = []
    for r in st.registrations:
        if r.main or str(norm(r.admin)) in planned:
            continue
        hid, by = _owner(st, r)
        users.append({"path": r.label, "id": r.id, "state": "present" if r.exists else "missing",
                      "home_id": hid, "home_by": by, "branch": r.branch,
                      "tip": st.refs.get(r.branch) if r.branch else r.detached})
    entry = {"store": str(st.common), "homes": sorted(set(st.records) | set(st.namespaces())), "users": users,
             **_oh_fields(shas, froms)}
    return entry, {"only_here": shas}


def describe_targets(plan: Plan, cache: dict[str, Store]) -> list[tuple[Path, str]]:
    """Fill each deleted worktree's state and ``plan.store_states``; what cannot be read."""
    bad: list[tuple[Path, str]] = []
    plan.secret = {}
    plan.store_states = []
    for w in plan.worktrees:
        admin = _admin_of(w)
        try:
            st = _get(cache, Path(w["store"]))
            if not w["main"] and os.path.isdir(admin):
                _readable(admin, bad)  # R2H-E5: the admin dir goes with the registration
            fields, secret = target_state(plan, w, st)
        except _Unread as u:
            bad.append((u.path, u.why))
            continue
        except OSError as exc:
            bad.append((Path(exc.filename or w["path"]), _why(exc)))
            continue
        w.update(fields)
        plan.secret[f"worktree {w['path']}"] = secret
    listed = {i.get("store") for items in plan.inside.values() for i in items if i["kind"] in ("store", "repository")}
    for s in plan.stores:
        if s in listed:
            continue  # inside a deleted directory: an item of the listing, with the same fields
        try:
            st = _get(cache, Path(s))
            _readable(Path(s), bad)
            entry, secret = store_state(plan, st)
        except _Unread as u:
            bad.append((u.path, u.why))
            continue
        except OSError as exc:
            bad.append((Path(exc.filename or s), _why(exc)))
            continue
        plan.store_states.append(entry)
        plan.secret[f"store {s}"] = secret
    return bad


def describe(item: dict[str, Any]) -> str:
    """One line per listed item, for the announcement's text and notes."""
    k = item["kind"]
    if k == "home":
        ids = f" ({', '.join('home ' + h for h in item['home_ids'])})" if item["home_ids"] else ""
        return f"home {item['path']}{ids}, found by {', '.join(item['found_by'])}"
    state = ""
    if "changes" in item:
        if item.get("changes") is None:
            state = f"; git status: {item.get('status')}"
        else:
            up = ("no upstream" if item.get("upstream") is None else
                  f"{item['unpushed']} unpushed to {item['upstream']}" if item.get("unpushed") is not None
                  else f"upstream {item['upstream']} gone")
            state = (f"; {(item['branch'] or 'detached HEAD').removeprefix('refs/heads/')} at "
                     f"{(item['tip'] or 'no commit')[:12]}; {item['changes']} uncommitted, "
                     f"{item['untracked']} untracked; {up}")
    if "diff" in item and item.get("changes") is not None:
        state += f"; diff {item['diff']}"
    if k == "worktree":
        reg = {"here": f"registered in {item['store']}",
               "elsewhere": f"registered in {item['store']} at {item.get('registered_at')} (moved or copied here)",
               "none": f"its admin dir in {item['store']} is no registration",
               "gone": f"its registration in {item['store']} is gone (orphan)"}[item["registration"]]
        who = f", home {item['home_id']} (by {item['home_by']})" if item.get("home_id") else ", no home recorded"
        return f"worktree {item['path']}: {reg}{who}{state}{only_here_text(item)}"
    if k == "gitlink":
        return f"git checkout {item['path']} (.git -> {item['gitdir']}){state}{only_here_text(item)}"
    users = _users(item["users"])
    return (f"{k} {item['path']}: {len(item['refs'])} refs"
            + (f", {len(item['unreadable_refs'])} unreadable" if item["unreadable_refs"] else "")
            + (f"; homes {', '.join(item['homes'])}" if item["homes"] else "") + state + only_here_text(item)
            + (f"; {users}" if users else ""))


def _users(users: list[dict[str, Any]]) -> str:
    return "; ".join(f"home {u['home_id'] or '(none recorded)'}'s worktree at {u['path']} ({u['state']}) uses it "
                     f"and loses its store ({(u['branch'] or 'detached').removeprefix('refs/heads/')} at "
                     f"{(u['tip'] or '?')[:12]})" for u in users)


def only_here_text(item: dict[str, Any]) -> str:
    """MRC-58: "; N commits only here: <sha12> ..." (every listed sha, then "and M more")."""
    n = item.get("only_here_count")
    if n is None:
        return ""
    if not n:
        return "; no commit only here"
    shown = item["only_here"]
    more = f" and {n - len(shown)} more" if n > len(shown) else ""
    return f"; {n} commit{'' if n == 1 else 's'} only here: {' '.join(x[:12] for x in shown)}{more}"


def plan_close_out_home(args: Any) -> Plan:
    """A whole home: the directory and everything in it; every worktree of a store outside it, the
    namespace branches and records of this home, and each such store no other home holds anything
    in. A store inside the home goes with it.

    This home's own records are those its ``home_id`` names: ``--home-id``, every record whose
    ``home`` is this directory, and the ids in this directory's ``.wta-home.json`` -- never one
    whose checkout merely lies inside it (R2F-E3, R2G-E7). Everything else in the directory --
    another home, another home's worktree, a store others use -- is listed (``list_inside``) and
    deleted with it on confirm (owner, step-2g Q1); only an unreadable directory refuses."""
    plan = Plan("close-out")
    home = Path(args.home)
    if not home.is_dir():
        if not os.path.lexists(home) and home.parent.is_dir():
            plan.leftovers(norm(home.parent) / home.name)  # a close-out killed while removing it (R2E-E6)
            if plan.directories:
                return plan
        raise refuse(WtaCase.NOT_INSTALLED, args.home, "no home directory at this path", home=args.home)
    home = norm(home)
    plan.leftovers(home)
    held = _walk(home)
    stores: dict[str, Store] = {}

    def get(common: Path) -> Store:
        return _get(stores, common)

    outside: dict[str, Store] = {}
    inside: dict[str, Store] = {}
    cands: list[tuple[Path, Registration, str]] = []
    for c, admin in held.worktrees:
        common = norm(admin.parent.parent)
        st = get(common)
        if _within(common, home) is not None:
            inside.setdefault(str(common), st)
            plan.show.append(str(c))
            continue
        reg = st.registration_id(admin.name)
        if reg is None or reg.main:
            continue
        # this engine's own rename aside, killed before the registration went (R2E-E6), or a worktree
        # registered at this very path; anything else (moved or copied here) is only listed
        if admin_points_at(admin, c) or _aside_of(c, reg):
            outside.setdefault(str(common), st)
            cands.append((c, reg, str(common)))
    for c in held.orphans:
        target = gitfile_target(c)
        plan.notes.append(f"{c}: its .git points at {target}, which does not exist; deleted with the home")
        plan.show.append(str(c))
        if target is not None and target.parent.name == "worktrees":
            plan.leftovers(target.parent.parent)  # its store, killed part way through its removal
    for d in [*held.repos, *held.bares]:
        try:
            common = bare_common(d / ".git" if d in held.repos else d)
        except Stop as stop:
            plan.notes.append(f"{d}: {stop.findings[0].case.id} ({stop.findings[0].detail}); deleted with the home")
            continue
        if _within(common, home) is not None:
            inside.setdefault(str(common), get(common))
            if d in held.repos:
                plan.show.append(str(d))
    hid = getattr(args, "home_id", None)
    own = {hid} if hid else set()
    own |= {h for st in stores.values() for h, rec in st.records.items()
            if rec.data is not None and rec.home is not None and same(rec.home, home)}
    own |= set(read_home_marker(home) or {})
    plan.own = own
    regs: dict[str, list[Registration]] = {}
    for c, reg, key in cands:
        owner, _by = _owner(outside[key], reg)
        if owner is not None and owner not in own:
            continue  # another home's worktree in this one: listed, and deleted with the directory (R2G-E7)
        regs.setdefault(key, []).append(reg)
    for key, st in sorted(outside.items()):
        planned = {r.ident for r in regs.get(key, [])}
        homes = {h for h in own if h in st.records or st.namespace_refs(h)}
        ns = sorted({n for h in homes for n in st.namespace_refs(h)})
        _unreadable(st, ns)
        plan.lock(st.common)
        whole = st.managed and st.bare and not _others_hold(st, planned, homes)
        if whole:
            _plan_store(plan, st)
        else:
            if ns:
                _refuse_blind(st, planned)
            for ref in ns:
                user = _in_use(st.registrations, ref, planned)
                if user is not None:
                    plan.keep(st, ref, f"in use by {user.label}")
                    continue
                plan.steps.append({"op": "branch", "item": plan.branch(st, ref), "planned": sorted(planned)})
            for h in sorted(homes):
                if h in st.records:
                    item = {"store": str(st.common), "home_id": h}
                    plan.records.append(item)
                    plan.steps.append({"op": "record", "store": str(st.common), "home_id": h, "item": item})
        items = [plan.worktree(st, r) for r in regs.get(key, [])]
        if whole:
            _store_step(plan, st, planned, homes, st.common)
        # The registrations go after the branches, records and store, so a re-run still finds the
        # store through the worktrees' .git files (G5).
        plan.steps += [{"op": "worktree", "item": it} for it in items]
    for key, st in sorted(inside.items()):
        # MRC-56: a store inside the home goes with it; a worktree outside that uses it is listed
        # with the store ("home B's worktree at X uses it and loses its store"), not refused
        plan.lock(st.common)
        _plan_store(plan, st)
    plan.directories.append(str(home))
    plan.steps.append({"op": "directory", "path": str(home), "inside": sorted(inside)})
    return plan


def _siblings(plan: Plan, st: Store, acted: set[str]) -> None:
    plan.siblings += [(str(st.common), r.label) for r in st.stale() if r.id not in acted]


def _warn_siblings(plan: Plan, report: Report) -> None:
    for store, label in plan.siblings:
        report.add(WtaCase.PRUNE_SIBLING_KEPT, label, "a missing registration this verb leaves in place", store=store)


# ---------------------------------------------------------------------- announcing


def _info(path: str) -> dict[str, str]:
    def lines(r: git.Result) -> str:
        if r.code != 0:
            return f"(git exited {r.code}: {r.err.strip()[:200]})"
        out = r.out.rstrip("\n").splitlines()
        more = f"\n... ({len(out) - INFO_LINES} more lines)" if len(out) > INFO_LINES else ""
        return "\n".join(out[:INFO_LINES]) + more

    status = git.run(["status", "--short"], cwd=path, timeout=60)
    up = git.run(["rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{u}"], cwd=path, timeout=30)
    unpushed = lines(git.run(["log", "--oneline", "@{u}.."], cwd=path, timeout=60)) if up.code == 0 else "no upstream"
    return {"path": path, "status": lines(status), "unpushed": unpushed}


def announcement(plan: Plan) -> dict[str, Any]:
    digest = plan.digest()
    confirm = f"pass `--yes --plan {digest}` to confirm you read what will be deleted"
    info = {"note": NOTE, "worktrees": [_info(p) for p in sorted(set(plan.show)) if os.path.isdir(p)]}
    # MRC-56: what is inside each deleted directory, also as notes (a client that does not read
    # `inside` yet still shows every item before the agent confirms)
    inside = [{"directory": root, "items": items} for root, items in sorted(plan.inside.items())]
    notes = plan.notes + [f"deleted with {root}: {describe(i)}" for root, items in sorted(plan.inside.items())
                          for i in items]
    return {"plan": digest, "delete": plan.delete(), "inside": inside, "store_states": plan.store_states,
            "kept": plan.kept, "notes": notes, "warning": WARNING, "information": info, "confirm": confirm,
            "text": _text(plan, digest, info, confirm)}


def _text(plan: Plan, digest: str, info: dict[str, Any], confirm: str) -> str:
    out = [WARNING, ""]
    for w in plan.worktrees:
        extra = ({"missing": " (missing: only its registration goes)",
                  "foreign": " (no longer this worktree: the directory is kept, only its registration goes)"}
                 .get(w["state"], "") + (f" (locked: {w['locked']})" if w["locked"] else ""))
        state = ""
        if w.get("changes") is not None:
            state = (f"; {(w.get('branch') or 'detached HEAD').removeprefix('refs/heads/')} at "
                     f"{(w['tip'] or 'no commit')[:12]}; {w['changes']} uncommitted, {w['untracked']} untracked")
        out.append(f"  worktree   {w['path']}{extra}{state}{only_here_text(w)}")
    for b in plan.branches:
        out.append(f"  branch     {b['ref']} at {b['sha']}" + ("  (with its store)" if b["with_store"] else "")
                   + f"  [{b['store']}]")
    states = {x["store"]: x for x in plan.store_states}
    for s in plan.stores:
        x = states.get(s)
        users = _users(x["users"]) if x else ""
        out.append(f"  store      {s}" + (only_here_text(x) if x else "") + (f"; {users}" if users else ""))
    out += [f"  record     home {r['home_id']}  [{r['store']}]" for r in plan.records]
    out += [f"  directory  {d}" for d in plan.directories]
    if not any(plan.delete().values()):
        out.append("  (nothing)")
    for root, items in sorted(plan.inside.items()):
        if items:
            out.append(f"  inside     {root} (deleted with it):")
            out += [f"    {describe(i)}" for i in items]
    out += [f"  kept       {k['ref']}: {k['why']}" for k in plan.kept]
    out += [f"  note       {n}" for n in plan.notes]
    if info["worktrees"]:
        out += ["", NOTE]
        for i in info["worktrees"]:
            out += [f"  {i['path']}", "    status --short:",
                    *[f"      {x}" for x in (i["status"] or "(clean)").splitlines()],
                    "    log --oneline @{u}..:", *[f"      {x}" for x in (i["unpushed"] or "(none)").splitlines()]]
    out += ["", f"plan {digest}: {confirm}"]
    return "\n".join(out)


# ---------------------------------------------------------------------- acting


def _rmtree(p: Path) -> None:
    """Remove ``p``. A read-only directory (git makes some) is made writable -- only one this run could
    list -- and the removal tried again; the failing function is never called again by hand (on
    Python 3.12+ it can be an fd function such as ``os.open``, which a path cannot satisfy: R2F-E4's
    TypeError). What still cannot be removed raises OSError (WTA-STEP-FAILED); the directory stays
    renamed aside, and the next run of a destructive verb announces it."""
    failed: list[tuple[str, BaseException]] = []
    top = os.path.abspath(p)

    def onexc(fn: Any, path: str, exc: BaseException) -> None:
        failed.append((path, exc))
        for d in {os.path.dirname(path), path}:
            # MRC-56 (R2G-E5): only the target and what is inside it; never its parent
            if not (os.path.abspath(d) == top or os.path.abspath(d).startswith(top.rstrip("/") + "/")):
                continue
            try:
                st = os.lstat(d)
                if stat.S_ISDIR(st.st_mode) and os.access(d, os.R_OK | os.X_OK) and not st.st_mode & stat.S_IWUSR:
                    os.chmod(d, stat.S_IMODE(st.st_mode) | stat.S_IWUSR)
            except OSError:
                pass

    for _ in range(3):
        failed.clear()
        if sys.version_info >= (3, 12):
            shutil.rmtree(p, onexc=onexc)
        else:  # pragma: no cover - 3.11
            shutil.rmtree(p, onerror=lambda fn, path, info: onexc(fn, path, info[1]))
        if not os.path.lexists(p):
            return
        if not failed:
            break
    first = failed[0] if failed else (str(p), OSError("still present"))
    raise OSError(f"{p} could not be removed ({len(failed)} entries failed; first {first[0]}: "
                  f"{type(first[1]).__name__}: {first[1]}); it stays, the next run announces it")


def _remove_dir(p: Path) -> bool:
    """Rename ``p`` aside in its parent, then remove it: a kill leaves all of it at ``p`` or none."""
    if not os.path.lexists(p):
        return False
    if p.is_symlink() or not p.is_dir():
        p.unlink()
        return True
    aside = p.parent / f".{p.name}.wta-deleting-{os.getpid()}-{secrets.token_hex(3)}"
    os.rename(p, aside)
    _after_rename(aside)
    _rmtree(aside)
    return True


def _store_changed(st: Store, planned: set[str], homes: set[str], refs: dict[str, str]) -> list[str]:
    """What makes a planned store no longer deletable right before its step (G1, G3)."""
    out = [f"{who} holds something in it now" for who in _others_hold(st, planned, homes)]
    now = {n: st.refs[n] for n in _deletable_refs(st)}
    for ref in sorted(set(now) | set(refs)):
        if now.get(ref) != refs.get(ref):
            out.append(f"{ref} is {now.get(ref) or 'gone'}, announced {refs.get(ref) or 'absent'}")
    return out


class _Act:
    def __init__(self, plan: Plan, report: Report) -> None:
        self.plan = plan
        self.report = report
        self.deleted: dict[str, list] = {k: [] for k in KINDS}
        self.kept: list[dict[str, Any]] = list(plan.kept)
        #: the directories this act removed so far (what was listed inside them is gone with them)
        self.removed: list[str] = []

    def keep(self, store: str, ref: str, sha: str | None, why: str) -> None:
        self.kept.append({"store": store, "ref": ref, "sha": sha, "why": why})
        self.report.add(WtaCase.BRANCH_KEPT, ref, why, store=store, ref=ref)

    def rewalk(self, p: Path) -> None:
        """MRC-56 (model ActRewalks): right before a directory goes, under the locks, walk it again
        and stop -- that directory not removed -- unless what is inside is exactly what the
        announcement listed (less what this act's earlier steps removed)."""
        now, bad = inventory(self.plan, p, {})
        if bad:
            raise refuse(WtaCase.STEP_FAILED, str(p), "what it holds cannot be listed now: "
                         + "; ".join(f"{q}: {why}" for q, why in bad[:5]) + f"; {p} was not removed. "
                         "Make it readable, then announce again.")
        want: dict[str, str] = {}
        for items in self.plan.inside.values():
            for e in items:
                rel = _within(e["path"], p)
                if rel in (None, ".") or any(_within(e["path"], r) is not None for r in self.removed):
                    continue  # outside p, p itself (announced as what this step removes), or gone already
                want[f"{e['kind']} {rel}"] = json.dumps({k: v for k, v in e.items() if k != "path"}, sort_keys=True)
        got = {f"{e['kind']} {_within(e['path'], p)}": json.dumps({k: v for k, v in e.items() if k != "path"},
                                                                    sort_keys=True) for e in now}
        diff = [f"new since the announcement: {k}" for k in sorted(set(got) - set(want))]
        diff += [f"gone since the announcement: {k}" for k in sorted(set(want) - set(got))]
        diff += [f"changed since the announcement: {k}" for k in sorted(set(got) & set(want)) if got[k] != want[k]]
        # MRC-58 (R2H-E3): the directory itself, when it is a worktree this plan deletes
        diff += [x for w in self.plan.worktrees if w["state"] == "present" and _within(w["path"], p) == "."
                 for x in self.target_changed(w, p)]
        if diff:
            raise refuse(WtaCase.STEP_FAILED, str(p), "what it holds is not what was announced: "
                         + "; ".join(diff[:5]) + (f" (and {len(diff) - 5} more)" if len(diff) > 5 else "")
                         + f"; {p} was not removed. Announce again: the new announcement lists what is there now.")

    def target_changed(self, w: dict[str, Any], where: Path | str) -> list[str]:
        """MRC-58: what differs, right now, from a deleted worktree's announced state -- git's view
        of its changes (the untracked files git reports and ``git diff <announced tip>``; not the
        branch ref, which this act may have deleted already) and any commit only here that was
        not announced. Nothing when its git dir is gone: an earlier step of this act deleted the
        store, and that step compared it first (``_store``)."""
        admin = _admin_of(w)
        if not admin.is_dir():
            return []
        secret = self.plan.secret.get(f"worktree {w['path']}") or {}
        out: list[str] = []
        try:
            if secret.get("work") is not None and _work_sig(Path(w["path"]), admin, w["tip"]) != secret["work"]:
                out.append(f"changed since the announcement: the worktree {w['path']} itself (git reports "
                           "other changes)")
            if not w["main"]:
                st = load(Path(w["store"]))
                planned = {str(norm(_admin_of(x))) for x in self.plan.worktrees}
                now, _ = only_here_worktree(st, admin, _deleted_refs(self.plan, w["store"]), planned)
            else:
                now, _ = only_here_repo(Path(w["store"]))
        except _Unread as u:
            raise refuse(WtaCase.STEP_FAILED, str(where), f"what it holds cannot be listed now: {u}; {where} was "
                         "not removed. Make it readable, then announce again.")
        new = [x for x in now if x not in set(secret.get("only_here") or [])]
        if new:
            out.append(f"new since the announcement: {len(new)} commit(s) only in {w['path']} ({new[0][:12]})")
        return out

    def gone(self, p: Path | str) -> None:
        self.removed.append(str(p))

    def run(self) -> None:
        for i, s in enumerate(self.plan.steps):
            _before_step(i, s)
            try:
                getattr(self, "_" + s["op"])(s)
            except OSError as exc:
                raise refuse(WtaCase.STEP_FAILED, s.get("path") or s.get("store") or s["op"],
                             f"step {i} ({s['op']}): {type(exc).__name__}: {exc}")

    # -- the steps: each is idempotent against its own effect

    def _worktree(self, s: dict[str, Any]) -> None:
        """G1/G2 (R2E-E1, model ActVerifiesIdentity): the directory is removed only while it is
        still that worktree -- its ``.git`` points into this store's ``worktrees/<id>``, which
        points back at it. Anything else at the path is kept (WTA-WT-KEPT). The directory goes
        first (renamed aside), then the registration: a kill between leaves the registration and a
        ``.<name>.wta-deleting-*`` whose ``.git`` still names it, which a re-run by --checkout finds."""
        item = s["item"]
        if item["main"]:
            return  # the repository goes with its store step
        common, path = Path(item["store"]), Path(item["path"])
        admin = common / "worktrees" / item["id"]
        state = worktree_state(common, item["id"], path)
        removed = False
        if state == "present":
            self.rewalk(path)
            _remove_dir(path)
            self.gone(path)
            removed = True
        if admin.is_dir() and admin_points_at(admin, path):  # this registration, not a reused id
            _rmtree(admin)
            removed = True
        if state == "foreign":
            why = ("not this worktree any more (its .git does not point at this registration): "
                   "the directory is kept" + ("; only the registration went" if removed else ""))
            if not any(k["ref"] == str(path) and k.get("kind") == "directory" for k in self.kept):
                self.kept.append({"store": str(common), "ref": str(path), "sha": None, "kind": "directory",
                                  "why": why})
            self.report.add(WtaCase.WT_KEPT, str(path), why, store=str(common), checkout=str(path))
            return
        if removed:
            self.deleted["worktrees"].append(item)

    def _orphan(self, s: dict[str, Any]) -> None:
        """A worktree whose registration (or store) a killed act already deleted: removed only while
        its ``.git`` still points where it did."""
        p = Path(s["path"])
        if not os.path.lexists(p):
            return
        if gitfile_target(p) != Path(s["target"]) or Path(s["target"]).exists():
            self.kept.append({"store": "", "ref": str(p), "sha": None, "kind": "directory",
                              "why": "its .git changed after the announcement: the directory is kept"})
            self.report.add(WtaCase.WT_KEPT, str(p), "its .git changed after the announcement", checkout=str(p))
            return
        self.rewalk(p)
        _remove_dir(p)
        self.gone(p)
        self.deleted["directories"].append(str(p))

    def _leftover(self, s: dict[str, Any]) -> None:
        """A directory this engine renamed aside and was killed before removing (R2E-E6)."""
        p = Path(s["path"])
        if not os.path.lexists(p) or ".wta-deleting-" not in p.name:
            return
        if p.is_symlink() or not p.is_dir():
            p.unlink()
        else:
            self.rewalk(p)
            _rmtree(p)
            self.gone(p)
        self.deleted["directories"].append(str(p))

    def _branch(self, s: dict[str, Any]) -> None:
        item = s["item"]
        common, ref, sha = Path(item["store"]), item["ref"], item["sha"]
        if not common.is_dir():
            return
        st = load(common)
        cur = st.refs.get(ref)
        if cur is None and ref not in st.bad_refs:
            return  # already gone
        # G2: git's own "checked out" (HEAD, a rebase or bisect in progress), read again right
        # before update-ref. What remains is the window between this read and update-ref: a
        # `git switch` by another process there is not seen (git takes no lock wta can share).
        regs = reread_registrations(st)
        planned = set(s["planned"])
        blind = _blind(regs, planned)
        if blind is not None:
            self.keep(item["store"], ref, cur, f"the HEAD of {blind.label} cannot be read ({blind.unreadable})")
            return
        user = _in_use(regs, ref, planned)
        if user is not None:  # another worktree switched onto it after the plan matched
            self.keep(item["store"], ref, cur, f"in use by {user.label}")
            return
        r = git.effect(["--git-dir", str(common), "update-ref", "-d", ref, sha])  # G1: only at the announced tip
        if r.code == 0:
            self.deleted["branches"].append(item)
            return
        now = load(common).refs.get(ref)
        if now is None:
            return
        if now != sha:
            self.keep(item["store"], ref, now, f"moved from {sha[:12]} to {now[:12]} after the announcement")
            return
        raise refuse(WtaCase.STEP_FAILED, ref, f"`{' '.join(r.argv)}` exited {r.code}: {r.err.strip()[:400]}")

    def _record(self, s: dict[str, Any]) -> None:
        f = Path(s["store"]) / "wta" / "homes" / f"{s['home_id']}.json"
        if not f.exists():
            return
        if s.get("clear"):
            st = load(Path(s["store"]))
            rec = st.records.get(s["home_id"])
            if rec is not None and rec.data is not None and rec.data.get("checkout"):
                write_record(st, s["home_id"], {**{k: v for k, v in rec.data.items() if k not in ("schema", "home_id")},
                                               "checkout": None})
            return
        f.unlink()
        self.deleted["records"].append(s["item"])

    def _store(self, s: dict[str, Any]) -> None:
        common = Path(s["store"])
        if not common.is_dir():
            return
        st = load(common)
        why = _store_changed(st, set(s["planned"]), set(s["homes"]), s["refs"])
        # MRC-58: the store takes every commit only in it, and the admin dirs of its worktrees: what
        # is only here now, and each of its worktrees this plan deletes, must be as announced
        try:
            now, _ = only_here_repo(common)
        except _Unread as u:
            why.append(f"what it holds cannot be listed now ({u})")
            now = []
        known = set((self.plan.secret.get(f"store {common}") or {}).get("only_here") or []) | {
            x for k, v in self.plan.secret.items() if k.startswith("worktree ") for x in v.get("only_here") or []}
        for items in self.plan.inside.values():
            for i in items:
                if i.get("store") == str(common):
                    known |= set(i.get("only_here") or [])
        new = [x for x in now if x not in known]
        if new:
            why.append(f"{len(new)} commit(s) only in it are new since the announcement ({new[0][:12]})")
        for w in self.plan.worktrees:
            if w["store"] == str(common) and w["state"] == "present" and not w["main"]:
                why += self.target_changed(w, common)
        if why:
            # G1/G3: the store is kept, and with it every branch announced to go with it
            reason = "; ".join(why)
            for b in self.plan.branches:
                if b["store"] == str(common) and b["with_store"]:
                    self.keep(str(common), b["ref"], st.refs.get(b["ref"]), f"kept with its store: {reason}")
            return
        if norm(s["dir"]) != norm(common):  # a repository's main worktree goes with its store
            self.rewalk(Path(s["dir"]))
        _remove_dir(Path(s["dir"]))
        self.gone(s["dir"])
        self.deleted["stores"].append(str(common))
        for b in self.plan.branches:
            if b["store"] == str(common) and b["with_store"]:
                self.deleted["branches"].append(b)
        for w in self.plan.worktrees:
            if w["store"] == str(common) and w["main"]:
                self.deleted["worktrees"].append(w)

    def _directory(self, s: dict[str, Any]) -> None:
        p = Path(s["path"])
        if not os.path.lexists(p):
            return
        # Every worktree of a store outside the home was removed by its own step before this one.
        # MRC-56: the re-walk compares everything inside -- a store inside the home (its refs and
        # the worktrees outside that use it), another home, a worktree added after the re-plan --
        # with the announcement, and stops the act here, the home kept, on any difference.
        self.rewalk(p)
        _remove_dir(p)
        self.gone(p)
        self.deleted["directories"].append(str(p))
        for key in s["inside"]:
            self.deleted["stores"].append(key)
            self.deleted["branches"] += [b for b in self.plan.branches if b["store"] == key and b["with_store"]]


# ---------------------------------------------------------------------- the destructive verbs


def _planner(verb: str, args: Any):
    if verb == "close-out":
        return plan_close_out_worktree if getattr(args, "worktree", None) else plan_close_out_home
    return {"remove": plan_remove, "release": plan_release}[verb]


def _close_out_locks(args: Any) -> list[Path]:
    if getattr(args, "worktree", None):
        try:
            return [locate(args.worktree)]
        except Stop as stop:
            return _remnant_locks("close-out", args.worktree, args, stop)
    try:
        return [Path(s) for s in plan_close_out_home(args).locks]
    except Stop:
        return []  # the planner refuses again, under no lock, before anything acts


def _inside_locks(planner: Any, args: Any) -> set[str]:
    """MRC-58 (R2H-E6, DEF-MRC56-001): every store and repository found inside a directory the verb
    removes (``list_inside`` adds them to ``plan.locks``), read before the act takes its locks.
    One found only under the locks is not locked, and the act answers WTA-PLAN-CHANGED."""
    try:
        plan = planner(args)
        list_inside(plan)
    except Stop:
        return set()
    return set(plan.locks)


def run_verb(verb: str, args: Any, report: Report) -> None:
    """``remove`` / ``release`` / ``close-out``: announce without --yes, act with --yes --plan."""
    if verb == "close-out":
        if bool(args.home) == bool(args.worktree):
            raise refuse(WtaCase.USAGE_INVALID, "--home/--worktree", "close out one: a home (--home) or a worktree "
                         "(--worktree)")
        if args.check and args.yes:
            raise refuse(WtaCase.USAGE_INVALID, "--check", "--check announces; --yes --plan acts: give one")
    if args.yes and not args.plan:
        raise refuse(WtaCase.PLAN_REQUIRED, verb, "--yes confirms an announcement; name it with --plan <digest>")
    if args.plan and not args.yes:
        raise refuse(WtaCase.USAGE_INVALID, "--plan", "--plan <digest> confirms with --yes")
    planner = _planner(verb, args)
    if not args.yes:
        report.announced = True
        plan = planner(args)
        list_inside(plan)
        _warn_siblings(plan, report)
        report.result = {"verb": verb, **announcement(plan)}
        return
    want = {str(c) for c in (_close_out_locks(args) if verb == "close-out" else _locks_for_store_target(args))}
    want |= _inside_locks(planner, args)
    with ExitStack() as locks:
        for common in sorted(want):
            locks.enter_context(store_lock(Path(common)))  # G4: held through the whole act
        plan = planner(args)  # recomputed under the locks
        list_inside(plan)  # MRC-56: the listing again, under the locks; the digest covers it
        digest = plan.digest()
        unlocked = [s for s in plan.locks if s not in want]
        if digest != args.plan or unlocked:
            report.result = {"verb": verb, **announcement(plan)}
            raise Stop(Finding(WtaCase.PLAN_CHANGED, verb, f"announced plan {args.plan}; the set is now plan {digest}"
                               + (f" (and names stores not locked: {', '.join(unlocked)})" if unlocked else "")),
                       result=report.result)
        for common in plan.locks:
            st = load(Path(common))
            if st.locks:
                raise Stop([Finding(WtaCase.STORE_BUSY, lk, "a git lock file is present", st.remedy_fill())
                            for lk in st.locks])
        _warn_siblings(plan, report)
        act = _Act(plan, report)
        report.result = {"verb": verb, "plan": digest, "deleted": act.deleted, "kept": act.kept, "notes": plan.notes}
        act.run()
