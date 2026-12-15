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
from wta.ops import bare_common, known, open_store, store_common, store_lock
from wta.outcome import Finding, Report, Stop, refuse
from wta.store import (NAMESPACE, Registration, Store, admin_points_at, gitfile_target, load, locate, norm,
                       reread_registrations, worktree_state, write_record)
from wta.store import _read as _read_text
from wta.store import _resolve_gitdir_file as _resolve_gitdir

#: the owner's warning, verbatim (design §2.1)
WARNING = ("This will permanently delete everything listed below. Nothing is kept and nothing can be restored. "
           "Any work you have not committed and pushed, or saved elsewhere, will be lost. "
           "wta does not check this for you.")
NOTE = ("For information only, not a guarantee: git's own `status --short` and `log --oneline @{u}..` for each "
        "worktree, printed for you to read. wta does not judge them.")
KINDS = ("worktrees", "branches", "stores", "records", "directories")
INFO_LINES = 200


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
    #: MRC-53: the admin dirs of the worktrees this plan deletes (a ``.git`` file naming one of
    #: them inside a removed directory is this plan's), the home ids and home directories that
    #: are this plan's own, and ``<worktree>/.skill-manager`` of each worktree it removes
    allowed: set[str] = field(default_factory=set)
    own: set[str] = field(default_factory=set)
    own_paths: set[str] = field(default_factory=set)
    exempt: set[str] = field(default_factory=set)

    def delete(self) -> dict[str, list]:
        return {"worktrees": self.worktrees, "branches": self.branches, "stores": self.stores,
                "records": self.records, "directories": self.directories}

    def digest(self) -> str:
        canon = {
            "verb": self.verb,
            # the state too (R2E-E1): a registration announced missing whose path another
            # worktree took since is a different plan
            "worktrees": sorted([w["path"], w["store"], w["id"], w["main"], w["state"]] for w in self.worktrees),
            "branches": sorted([b["store"], b["ref"], b["sha"]] for b in self.branches),
            "stores": sorted(self.stores),
            "records": sorted([r["store"], r["home_id"]] for r in self.records),
            "directories": sorted(self.directories),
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
                raise refuse(WtaCase.HOME_NESTED, str(reg.path), f"cannot be read ({type(exc).__name__}: "
                             f"{exc.strerror or exc}): what is at this worktree's path cannot be said",
                             repo=str(reg.path))
        item = {"path": str(reg.path), "store": str(st.common), "id": reg.id, "main": reg.main,
                "state": state, "locked": reg.locked, "branch": reg.branch}
        self.worktrees.append(item)
        self.allowed.add(str(norm(reg.admin)))
        if reg.path is not None:
            self.exempt.add(str(norm(reg.path) / ".skill-manager"))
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
    """The main worktree of a non-bare repository is the repository: it goes whole, with its store."""
    deps = [r for r in st.registrations if not r.main]
    if deps or st.records:
        raise refuse(WtaCase.STORE_HAS_DEPENDENTS, str(st.common), "worktrees or homes of it: "
                     + ", ".join([r.label for r in deps] + [f"home {h}" for h in st.records]),
                     store=str(st.common), checkout=str(reg.path))
    plan.lock(st.common)
    plan.worktree(st, reg)
    _plan_store(plan, st)
    _store_step(plan, st, {reg.ident}, set(), reg.path)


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
    """What a directory holds (MRC-53): what the walk of it found."""
    #: (checkout, the admin dir its ``.git`` file names): a worktree of some store; the admin exists
    worktrees: list[tuple[Path, Path]] = field(default_factory=list)
    #: a ``.git`` file naming a ``worktrees/<id>`` that does not exist
    orphans: list[Path] = field(default_factory=list)
    #: a directory holding a ``.git`` directory: a repository
    repos: list[Path] = field(default_factory=list)
    bares: list[Path] = field(default_factory=list)
    #: a skill-manager home layout (``installed/`` and ``skills/``)
    homes: list[Path] = field(default_factory=list)
    #: what cannot be read, and why
    unreadable: list[tuple[Path, str]] = field(default_factory=list)


def _why(exc: OSError) -> str:
    return f"{type(exc).__name__}: {exc.strerror or exc}"


def _walk(root: Path) -> Holdings:
    """Every checkout, repository, home and unreadable directory under ``root`` (MRC-53, R2F-E1/E4).

    The walk descends into checkouts (a home inside a checkout is the normal project-home layout),
    never into a ``.git`` directory or a bare repository's own files, and follows no symlink (a
    removal never follows one either). A directory it cannot list is reported, never skipped."""
    h = Holdings()

    def onerror(exc: OSError) -> None:
        h.unreadable.append((Path(exc.filename or root), _why(exc)))

    for dirpath, dirnames, filenames in os.walk(root, onerror=onerror):
        d = Path(dirpath)
        if "HEAD" in filenames and "objects" in dirnames and "refs" in dirnames:  # a bare repository
            if d != root:
                h.bares.append(d)
            dirnames[:] = []
            continue
        if d != root and "installed" in dirnames and "skills" in dirnames:
            h.homes.append(d)
            dirnames[:] = []
            continue
        if ".git" in filenames:
            _gitfile(d, h)
        elif ".git" in dirnames:
            h.repos.append(d)
        dirnames[:] = sorted(x for x in dirnames if x != ".git" and not (d / x).is_symlink())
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


def _foreign(plan: Plan, root: Path, cache: dict[str, Store] | None = None) -> list[Finding]:
    """What in ``root`` is not ``plan``'s to delete (MRC-53; model RefuseNested): another home, a
    worktree this plan does not delete, a directory that cannot be read. Empty: ``root`` may go."""
    cache = {} if cache is None else cache
    root = norm(root)
    own_paths = {str(root), str(norm(_original(root)))} | plan.own_paths

    def get(common: Path) -> Store:
        key = str(norm(common))
        if key not in cache:
            cache[key] = load(Path(key))
        return cache[key]

    h = _walk(root)
    out = [Finding(WtaCase.HOME_NESTED, str(p), f"cannot be read ({why}): whether it holds another home or "
                   f"worktree cannot be said, so {root} is not deleted", {"repo": str(p)})
           for p, why in h.unreadable]
    out += [Finding(WtaCase.HOME_NESTED, str(d), f"another home (a skill-manager home: installed/ and skills/) "
                    f"inside {root}: close it out first", {"home": str(d)})
            for d in h.homes if str(norm(d)) not in plan.exempt and str(norm(d)) not in own_paths]
    for c, admin in h.worktrees:
        common = admin.parent.parent
        st = get(common)
        reg = st.registration_id(admin.name)
        if reg is None:
            continue
        here = reg.path is not None and (norm(reg.path) == norm(c) or _aside_of(c, reg))
        if not here and reg.path is not None and os.path.lexists(reg.path):
            continue  # a copy of a worktree that is still at its own path: this directory's content
        rec = st.record_for(reg)
        inside = norm(common) == root or norm(common).is_relative_to(root)
        if str(admin) in plan.allowed:
            continue
        if inside and (rec is None or rec.home_id in plan.own
                       or (rec.home is not None and str(rec.home) in own_paths)):
            continue  # a worktree of a store this directory holds: it goes with the store
        whose = (f"the worktree of home {rec.home_id}" + (f" ({rec.home})" if rec.home else "")
                 if rec is not None else f"a worktree of {common}")
        where = "" if here else f", registered at {reg.label}, which is gone (moved here)"
        out.append(Finding(WtaCase.HOME_NESTED, str(c), f"{whose}{where}, inside {root} and not in this plan: "
                           "close it out first", {"checkout": str(c)}))
    named: set[str] = set()
    for st in list(cache.values()):
        for rec in st.records.values():
            hd = rec.home
            if rec.data is None or hd is None or str(hd) in own_paths or rec.home_id in plan.own:
                continue
            if hd.is_relative_to(root) and str(hd) not in plan.exempt and str(hd) not in named \
                    and os.path.lexists(hd):
                named.add(str(hd))
                out.append(Finding(WtaCase.HOME_NESTED, str(hd), f"home {rec.home_id} (its record in {st.common}) "
                                   f"lies inside {root}: close it out first", {"home": str(hd)}))
    return out


def _roots(plan: Plan) -> list[Path]:
    """The directories ``plan`` removes, outermost only (a walk of one covers what is inside it)."""
    cands = sorted({norm(w["path"]) for w in plan.worktrees if w["state"] == "present" and w["path"] != "None"}
                   | {norm(d) for d in plan.directories if os.path.lexists(d)})
    out: list[Path] = []
    for c in cands:
        if not any(c == o or c.is_relative_to(o) for o in out):
            out.append(c)
    return out


def guard(plan: Plan) -> None:
    """Refuse the whole answer, naming each, when a directory ``plan`` removes holds anything not
    its own (MRC-53; owner Q1: refuse, never keep). Runs at announce and again under the locks."""
    cache: dict[str, Store] = {}
    for common in plan.locks:
        if Path(common).is_dir():
            cache[str(norm(common))] = load(Path(common))
    found: list[Finding] = []
    for r in _roots(plan):
        found += _foreign(plan, r, cache)
    if found:
        raise Stop(found)


def plan_close_out_home(args: Any) -> Plan:
    """A whole home: the directory and everything in it; every worktree of a store outside it, the
    namespace branches and records of this home, and each such store no other home holds anything
    in. A store inside the home goes with it, and refuses if a worktree outside uses it.

    This home's own records are those its ``home_id`` names: ``--home-id``, and every record whose
    ``home`` is this directory -- never one whose checkout merely lies inside it (R2F-E3). Anything
    else in the directory -- another home, another home's worktree, an unreadable directory --
    refuses the whole answer (guard; owner, step-2f Q1): nothing is kept, nothing is deleted."""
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
    plan.own_paths.add(str(home))
    held = _walk(home)
    stores: dict[str, Store] = {}

    def get(common: Path) -> Store:
        key = str(norm(common))
        if key not in stores:
            stores[key] = load(Path(key))
        return stores[key]

    outside: dict[str, Store] = {}
    inside: dict[str, Store] = {}
    found: list[tuple[Path, Registration, str]] = []
    for c, admin in held.worktrees:
        common = norm(admin.parent.parent)
        st = get(common)
        if common == home or common.is_relative_to(home):
            inside.setdefault(str(common), st)
            plan.show.append(str(c))
            continue
        reg = st.registration_id(admin.name)
        if reg is not None and not reg.main and _aside_of(c, reg):
            # this engine's own rename aside, killed before the registration went (R2E-E6): the
            # registration is planned (announced missing) and the leftover with it
            outside.setdefault(str(common), st)
            found.append((c, reg, str(common)))
            continue
        if reg is None or reg.main or not admin_points_at(admin, c):
            if reg is not None and reg.path is not None and os.path.lexists(reg.path):
                plan.notes.append(f"{c}: a copy of the worktree at {reg.label} (its registration is there); "
                                  "deleted with the home, its store untouched")
                plan.show.append(str(c))
            continue  # else a worktree moved here: the guard refuses it
        outside.setdefault(str(common), st)
        found.append((c, reg, str(common)))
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
        if common == home or common.is_relative_to(home):
            inside.setdefault(str(common), get(common))
            if d in held.repos:
                plan.show.append(str(d))
    hid = getattr(args, "home_id", None)
    own = {hid} if hid else set()
    own |= {h for st in stores.values() for h, rec in st.records.items() if rec.data is not None and rec.home == home}
    plan.own = own
    regs: dict[str, list[Registration]] = {}
    for c, reg, key in found:
        rec = outside[key].record_for(reg)
        if rec is not None and rec.home_id not in own:
            continue  # another home's worktree in this one: the guard refuses it (R2F-E3)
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
        out = [r for r in st.registrations if r.path is None or not norm(r.path).is_relative_to(home)]
        if out:
            raise refuse(WtaCase.STORE_HAS_DEPENDENTS, str(st.common), "worktrees outside the home: "
                         + ", ".join(r.label for r in out), store=str(st.common), home=str(home))
        plan.lock(st.common)
        _plan_store(plan, st)
    plan.directories.append(str(home))
    plan.steps.append({"op": "directory", "path": str(home), "inside": sorted(inside),
                       "refs": {b["store"] + " " + b["ref"]: b["sha"] for b in plan.branches
                                if b["with_store"] and b["store"] in inside}})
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
    return {"plan": digest, "delete": plan.delete(), "kept": plan.kept, "notes": plan.notes, "warning": WARNING,
            "information": info, "confirm": confirm, "text": _text(plan, digest, info, confirm)}


def _text(plan: Plan, digest: str, info: dict[str, Any], confirm: str) -> str:
    out = [WARNING, ""]
    for w in plan.worktrees:
        extra = ({"missing": " (missing: only its registration goes)",
                  "foreign": " (no longer this worktree: the directory is kept, only its registration goes)"}
                 .get(w["state"], "") + (f" (locked: {w['locked']})" if w["locked"] else ""))
        out.append(f"  worktree   {w['path']}{extra}")
    for b in plan.branches:
        out.append(f"  branch     {b['ref']} at {b['sha']}" + ("  (with its store)" if b["with_store"] else "")
                   + f"  [{b['store']}]")
    out += [f"  store      {s}" for s in plan.stores]
    out += [f"  record     home {r['home_id']}  [{r['store']}]" for r in plan.records]
    out += [f"  directory  {d}" for d in plan.directories]
    if not any(plan.delete().values()):
        out.append("  (nothing)")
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

    def onexc(fn: Any, path: str, exc: BaseException) -> None:
        failed.append((path, exc))
        for d in {os.path.dirname(path), path}:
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

    def keep(self, store: str, ref: str, sha: str | None, why: str) -> None:
        self.kept.append({"store": store, "ref": ref, "sha": sha, "why": why})
        self.report.add(WtaCase.BRANCH_KEPT, ref, why, store=store, ref=ref)

    def rewalk(self, p: Path) -> None:
        """MRC-53 (model: Step "hd" under RefuseNested): right before a directory goes, under the
        locks, walk it again; anything not this plan's now stops the act with that directory kept."""
        found = _foreign(self.plan, p)
        if found:
            raise refuse(WtaCase.STEP_FAILED, str(p), "it holds something not in the plan now: "
                         + "; ".join(f"{f.subject}: {f.detail}" for f in found[:5])
                         + (f" (and {len(found) - 5} more)" if len(found) > 5 else "")
                         + f"; {p} was not removed. Close that out first, then announce again.")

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
        home = norm(p)
        for key in s["inside"]:  # a store in the home: still used only from inside, refs as announced
            common = Path(key)
            if not common.is_dir():
                continue
            st = load(common)
            out = [r for r in st.registrations if r.path is None or not norm(r.path).is_relative_to(home)]
            want = {k.split(" ", 1)[1]: v for k, v in s["refs"].items() if k.split(" ", 1)[0] == key}
            now = {n: st.refs[n] for n in _deletable_refs(st)}
            if out or now != want:
                raise refuse(WtaCase.STEP_FAILED, str(p), f"the store {common} inside the home changed after the "
                             "announcement (" + (f"worktrees outside: {', '.join(r.label for r in out)}" if out else
                                                 "its branches moved") + "); the home was not deleted. Announce again.")
        # Every worktree of a store outside the home was removed by its own step before this one.
        # Anything not this plan's in the home now -- a worktree added after the re-plan, another
        # home, an unreadable directory -- stops the act here, the home kept (MRC-53).
        self.rewalk(p)
        _remove_dir(p)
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
        guard(plan)
        _warn_siblings(plan, report)
        report.result = {"verb": verb, **announcement(plan)}
        return
    want = {str(c) for c in (_close_out_locks(args) if verb == "close-out" else _locks_for_store_target(args))}
    with ExitStack() as locks:
        for common in sorted(want):
            locks.enter_context(store_lock(Path(common)))  # G4: held through the whole act
        plan = planner(args)  # recomputed under the locks
        guard(plan)  # MRC-53: a nested home or unplanned worktree refuses here too, before any step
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
