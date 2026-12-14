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
from wta.store import NAMESPACE, Registration, Store, load, locate, norm, write_record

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

    def delete(self) -> dict[str, list]:
        return {"worktrees": self.worktrees, "branches": self.branches, "stores": self.stores,
                "records": self.records, "directories": self.directories}

    def digest(self) -> str:
        canon = {
            "verb": self.verb,
            "worktrees": sorted([w["path"], w["store"], w["id"], w["main"]] for w in self.worktrees),
            "branches": sorted([b["store"], b["ref"], b["sha"]] for b in self.branches),
            "stores": sorted(self.stores),
            "records": sorted([r["store"], r["home_id"]] for r in self.records),
            "directories": sorted(self.directories),
        }
        return hashlib.sha256(json.dumps(canon, sort_keys=True).encode()).hexdigest()[:16]

    def worktree(self, st: Store, reg: Registration) -> dict[str, Any]:
        item = {"path": str(reg.path), "store": str(st.common), "id": reg.id, "main": reg.main,
                "state": "present" if reg.exists else "missing", "locked": reg.locked, "branch": reg.branch}
        self.worktrees.append(item)
        if reg.exists and reg.path is not None:
            self.show.append(str(reg.path))
        return item

    def branch(self, st: Store, ref: str, *, with_store: bool = False) -> dict[str, Any]:
        item = {"store": str(st.common), "ref": ref, "sha": st.refs[ref], "with_store": with_store}
        self.branches.append(item)
        return item

    def keep(self, st: Store, ref: str, why: str) -> None:
        self.kept.append({"store": str(st.common), "ref": ref, "sha": st.refs.get(ref), "why": why})

    def lock(self, common: Path) -> None:
        if str(common) not in self.locks:
            self.locks.append(str(common))


def _deletable_refs(st: Store) -> list[str]:
    """Every ref a store's deletion drops that is not a copy of a remote's: branches, tags, the stash."""
    return sorted(n for n in st.refs if not n.startswith("refs/remotes/"))


def _unreadable(st: Store, refs: list[str]) -> None:
    bad = [n for n in refs if n in st.bad_refs]
    if bad:
        raise Stop([Finding(WtaCase.REF_UNREADABLE, n, f"{st.bad_refs[n]}: its tip cannot be announced",
                            {"store": str(st.common), "ref": n}) for n in bad])


def _in_use(st: Store, ref: str, planned: set[str]) -> Registration | None:
    """A registration the act does not delete that has ``ref`` checked out."""
    return next((r for r in st.registrations if r.branch == ref and r.id not in planned), None)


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
    out = [f"worktree {r.label}" for r in st.registrations if not r.main and r.id not in planned_ids]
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
        return [locate(args.checkout)]
    if not getattr(args, "store", None):
        raise refuse(WtaCase.USAGE_INVALID, "--checkout/--store", "name a checkout, or a store and a worktree or home id")
    return [store_common(args.store)]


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
    _store_step(plan, st, {""}, set(), reg.path)


# ---------------------------------------------------------------------- each verb's plan


def plan_remove(args: Any) -> Plan:
    """A home's worktree: its directory and registration. Its branch stays (release deletes it)."""
    st, reg, hid = _resolve(args)
    plan = Plan("remove")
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
    st, reg, hid = _resolve(args)
    plan = Plan("release")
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
    planned = {reg.id} if reg is not None else set()
    homes = {hid} if hid else set()
    wt_item = plan.worktree(st, reg) if reg is not None else None
    whole = st.managed and st.bare and not _others_hold(st, planned, homes)
    if wt_item is not None:
        plan.steps.append({"op": "worktree", "item": wt_item})
    if whole:
        _plan_store(plan, st)
        _store_step(plan, st, planned, homes, st.common)
    else:
        for ref in ns:
            user = _in_use(st, ref, planned)
            if user is not None:
                plan.keep(st, ref, f"in use by {user.label}")
                continue
            plan.steps.append({"op": "branch", "item": plan.branch(st, ref), "planned": sorted(planned)})
        if rec is not None:
            item = {"store": str(st.common), "home_id": hid}
            plan.records.append(item)
            plan.steps.append({"op": "record", "store": str(st.common), "home_id": hid, "item": item})
    _siblings(plan, st, planned)
    return plan


def plan_close_out_worktree(args: Any) -> Plan:
    """One worktree: its directory, plus its branch when this home owns it and no other worktree
    has it checked out (design §2.2)."""
    path = Path(args.worktree)
    st = load(locate(path))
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
    wt_item = plan.worktree(st, reg)
    ref = reg.branch
    if ref and ref in st.refs:
        owner = ref[len(NAMESPACE):].split("/", 1)[0] if ref.startswith(NAMESPACE) else None
        user = _in_use(st, ref, {reg.id})
        if owner is not None and owner != hid:
            plan.keep(st, ref, f"the branch of home {owner}, not this worktree's home ({hid or 'none recorded'})")
        elif user is not None:
            plan.keep(st, ref, f"in use by {user.label}")
        else:
            plan.steps.append({"op": "branch", "item": plan.branch(st, ref), "planned": [reg.id]})
    elif ref and ref in st.bad_refs:
        _unreadable(st, [ref])
    if rec is not None:
        item = {"store": str(st.common), "home_id": rec.home_id}
        plan.records.append(item)
        plan.steps.append({"op": "record", "store": str(st.common), "home_id": rec.home_id, "item": item})
    plan.steps.append({"op": "worktree", "item": wt_item})
    return plan


def _looks_bare(d: Path) -> bool:
    return (d / "HEAD").is_file() and (d / "objects").is_dir() and (d / "refs").is_dir()


def _walk_home(home: Path) -> tuple[list[Path], list[Path]]:
    """Every git checkout (a directory holding ``.git``) and every bare repository in a home."""
    checkouts: list[Path] = []
    bare: list[Path] = []
    for dirpath, dirnames, filenames in os.walk(home, onerror=lambda e: None):
        d = Path(dirpath)
        if ".git" in dirnames or ".git" in filenames:
            checkouts.append(d)
            dirnames[:] = []
            continue
        if d != home and _looks_bare(d):
            bare.append(d)
            dirnames[:] = []
            continue
        dirnames[:] = [x for x in dirnames if not (d / x).is_symlink()]
    return sorted(checkouts), sorted(bare)


def plan_close_out_home(args: Any) -> Plan:
    """A whole home: the directory and everything in it; every worktree of a store outside it, the
    namespace branches and records of the homes it holds, and each such store no other home holds
    anything in. A store inside the home goes with it, and refuses if a worktree outside uses it."""
    home = Path(args.home)
    if not home.is_dir():
        raise refuse(WtaCase.NOT_INSTALLED, args.home, "no home directory at this path", home=args.home)
    home = norm(home)
    plan = Plan("close-out")
    checkouts, bares = _walk_home(home)
    outside: dict[str, Store] = {}
    regs: dict[str, list[Registration]] = {}
    inside: dict[str, Store] = {}
    for c in checkouts:
        try:
            common = locate(c)
        except Stop as stop:
            plan.notes.append(f"{c}: {stop.findings[0].case.id} ({stop.findings[0].detail}); deleted with the home")
            plan.show.append(str(c))
            continue
        if common == home or common.is_relative_to(home):
            inside.setdefault(str(common), load(common))
            plan.show.append(str(c))
            continue
        st = outside.setdefault(str(common), load(common))
        reg = st.registration_at(c)
        if reg is None or reg.main:
            plan.notes.append(f"{c}: a checkout of {common} that no registration is at (a copy, or moved here); "
                              "deleted with the home, its store untouched")
            plan.show.append(str(c))
            continue
        regs.setdefault(str(common), []).append(reg)
    for b in bares:
        try:
            common = bare_common(b)
        except Stop:
            continue
        if common.is_relative_to(home):
            inside.setdefault(str(common), load(common))
    hid = getattr(args, "home_id", None)
    for key, st in sorted(outside.items()):
        planned = {r.id for r in regs.get(key, [])}
        homes = {h for h, rec in st.records.items() if rec.data is not None
                 and ((rec.checkout is not None and rec.checkout.is_relative_to(home)) or rec.home == home)}
        if hid:
            homes.add(hid)
        ns = sorted({n for h in homes for n in st.namespace_refs(h)})
        _unreadable(st, ns)
        plan.lock(st.common)
        whole = st.managed and st.bare and not _others_hold(st, planned, homes)
        if whole:
            _plan_store(plan, st)
        else:
            for ref in ns:
                user = _in_use(st, ref, planned)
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
        extra = (" (missing)" if w["state"] == "missing" else "") + (f" (locked: {w['locked']})" if w["locked"] else "")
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
    def onerror(fn, path, exc_info) -> None:  # a read-only file or directory: make it writable, retry once
        try:
            os.chmod(os.path.dirname(path), stat.S_IRWXU)
            if os.path.isdir(path):
                os.chmod(path, stat.S_IRWXU)
            fn(path)
        except OSError:
            raise exc_info[1]

    shutil.rmtree(p, onerror=onerror)


def _remove_dir(p: Path) -> bool:
    """Rename ``p`` aside in its parent, then remove it: a kill leaves all of it at ``p`` or none."""
    if not os.path.lexists(p):
        return False
    if p.is_symlink() or not p.is_dir():
        p.unlink()
        return True
    aside = p.parent / f".{p.name}.wta-deleting-{os.getpid()}-{secrets.token_hex(3)}"
    os.rename(p, aside)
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
        item = s["item"]
        if item["main"]:
            return  # the repository goes with its store step
        common, path = Path(item["store"]), Path(item["path"])
        admin = common / "worktrees" / item["id"]
        existed = admin.is_dir() or os.path.lexists(path)
        if admin.is_dir() and path.is_dir():
            git.effect(["--git-dir", str(common), "worktree", "remove", "--force", "--force", str(path)])
        if os.path.lexists(path):
            _remove_dir(path)
        if admin.is_dir():
            _rmtree(admin)
        if existed:
            self.deleted["worktrees"].append(item)

    def _branch(self, s: dict[str, Any]) -> None:
        item = s["item"]
        common, ref, sha = Path(item["store"]), item["ref"], item["sha"]
        if not common.is_dir():
            return
        st = load(common)
        cur = st.refs.get(ref)
        if cur is None and ref not in st.bad_refs:
            return  # already gone
        user = _in_use(st, ref, set(s["planned"]))
        if user is not None:  # G2: another worktree switched onto it after the plan matched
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
        return [locate(args.worktree)]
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
        _warn_siblings(plan, report)
        report.result = {"verb": verb, **announcement(plan)}
        return
    want = {str(c) for c in (_close_out_locks(args) if verb == "close-out" else _locks_for_store_target(args))}
    with ExitStack() as locks:
        for common in sorted(want):
            locks.enter_context(store_lock(Path(common)))  # G4: held through the whole act
        plan = planner(args)  # recomputed under the locks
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
