"""The verbs. Each is the only door to its git operation, and each decides before it acts.

Every mutating verb takes the store's lock FIRST and then runs in three phases under it; the
first two change nothing (MRC-42, E2: a verb that read before it locked judged a store
another process had already changed):

  0. lock   the engine lock of every store the verb may change (close-out: every store a
            checkout in the home belongs to), before anything is read;
  1. read   the whole store (store.load): every registration -- present, moved or missing --
            its HEAD, reflogs and per-worktree refs, every ref, the stash, the records;
  2. judge  what the operation would drop (custody.commit_losses over the owners it drops,
            custody.checkout_custody over every working tree it deletes, the home's files
            for close-out); any refusal stops here, with every case found, nothing changed;
  3. act    under the same lock and a journal, in an order whose every prefix loses
            nothing; a failed step is WTA-OP-STEP-FAILED after its rollback.

MRC-45 (the step-2b review, fixed by class):

  * every destructive act is compare-and-swap (fingerprint.py): a print of what the verb will
    judge is taken before judging and again immediately before acting; any difference refuses
    WTA-CHANGED-DURING-OP and deletes nothing. A ref is deleted only with its judged old value;
  * nothing acts before the lock: a store is created in a private directory under its lock and
    renamed into place (creating_store), so a failed creation removes only its own directory;
  * nothing is deleted outright: directories and refs go to the trash (trash.py);
  * the journal records absolute paths and the directory it was written from.

No verb runs a store-wide ``git worktree prune``, ``--force`` over work, or a reset.
"""

from __future__ import annotations

import fcntl
import json
import os
import secrets
import shutil
import time
from contextlib import ExitStack, contextmanager
from pathlib import Path
from typing import Any, Iterator

from wta import fingerprint, git, trash
from wta.cases import CaseClass, WtaCase
from wta.custody import Manifest, build_manifest, checkout_custody, commit_losses, digest, registration_custody
from wta.outcome import Finding, Report, Stop, refuse
from wta.store import NAMESPACE, Registration, Store, drop_record, load, locate, norm, write_record

_HELD: dict[str, tuple[int, int]] = {}


# ---------------------------------------------------------------------- locking and the journal


@contextmanager
def store_lock(store: Store | Path) -> Iterator[None]:
    """The engine's lock on one store (``<common>/wta.lock``, flock, non-blocking: another
    holder is WTA-STORE-BUSY). Re-entrant within one process. Take it BEFORE store.load."""
    common = store.common if isinstance(store, Store) else norm(store)
    key = str(common)
    if key in _HELD:
        fd, n = _HELD[key]
        _HELD[key] = (fd, n + 1)
        try:
            yield
        finally:
            fd, n = _HELD[key]
            _HELD[key] = (fd, n - 1)
        return
    path = common / "wta.lock"
    try:
        fd = os.open(path, os.O_RDWR | os.O_CREAT, 0o644)
    except OSError as exc:
        raise refuse(WtaCase.STORE_BUSY, str(path), f"cannot open the engine lock: {exc}")
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        os.close(fd)
        raise refuse(WtaCase.STORE_BUSY, str(path), "another wta process holds the store lock")
    os.ftruncate(fd, 0)
    os.write(fd, f"{os.getpid()}\n".encode())
    _HELD[key] = (fd, 1)
    try:
        yield
    finally:
        _HELD.pop(key, None)
        fcntl.flock(fd, fcntl.LOCK_UN)
        os.close(fd)


def _journal_path(store: Store) -> Path:
    return store.common / "wta" / "journal.json"


#: options whose value is always a path, options whose value may be (an id or a URL otherwise),
#: and the other options that take a value (so a positional is told from an option's value)
PATH_OPTS = frozenset({"--checkout", "--store", "--store-root", "--home", "--path", "--manifest", "--record",
                       "--search", "--trash-root", "--root", "--out"})
MAYBE_PATH_OPTS = frozenset({"--worktree", "--gone", "--url"})
VALUE_OPTS = frozenset({"--home-id", "--branch", "--source", "--commit", "--from", "--older-than"})


def _maybe_path(v: str, cwd: str) -> bool:
    if "://" in v or (":" in v.split("/", 1)[0] and not v.startswith(".")):
        return False  # a URL, or scp-like host:path
    return "/" in v or os.path.lexists(os.path.join(cwd, v))


def _argv_paths(argv: list[str]) -> list[tuple[int, str | None, str]]:
    """(index, option, value) of every path-like value in ``argv`` (option None: a positional)."""
    out: list[tuple[int, str | None, str]] = []
    i = 1
    while i < len(argv):
        a = argv[i]
        key = a.split("=", 1)[0] if a.startswith("--") else a
        if a.startswith("--") and "=" in a:
            if key in PATH_OPTS | MAYBE_PATH_OPTS:
                out.append((i, key, a.split("=", 1)[1]))
            i += 1
        elif a in PATH_OPTS | MAYBE_PATH_OPTS and i + 1 < len(argv):
            out.append((i + 1, a, argv[i + 1]))
            i += 2
        elif a in VALUE_OPTS:
            i += 2
        elif not a.startswith("-") and argv[0] in ("adopt", "trash"):
            if argv[0] == "adopt":
                out.append((i, None, a))
            i += 1
        else:
            i += 1
    return out


def absolute_argv(argv: list[str], cwd: str | None = None) -> list[str]:
    """``argv`` with every relative path made absolute against ``cwd`` (MRC-45, R2B-E6)."""
    cwd = cwd or os.getcwd()
    out = list(argv)
    for i, opt, v in _argv_paths(argv):
        if not v or os.path.isabs(v):
            continue
        if opt in MAYBE_PATH_OPTS and not _maybe_path(v, cwd):
            continue
        a = os.path.normpath(os.path.join(cwd, v))
        out[i] = f"{opt}={a}" if out[i].startswith("--") and "=" in out[i] else a
    return out


def _relative_paths(argv: list[str]) -> list[str]:
    return [v for _, opt, v in _argv_paths(argv)
            if v and not os.path.isabs(v) and (opt not in MAYBE_PATH_OPTS or "/" in v or opt == "--worktree")]


@contextmanager
def journal(store: Store, verb: str, argv: list[str]) -> Iterator[None]:
    """The operation's journal: its argv with ABSOLUTE paths and the directory it ran from, so
    a replay from anywhere acts on the same checkout (MRC-45, R2B-E6)."""
    p = _journal_path(store)
    p.parent.mkdir(parents=True, exist_ok=True)
    cwd = os.getcwd()
    p.write_text(json.dumps({"verb": verb, "argv": absolute_argv(argv, cwd), "cwd": cwd, "pid": os.getpid(),
                             "started": time.time()}) + "\n")
    try:
        yield
    except Stop:
        # A failed step was rolled back (or nothing had changed): there is nothing to finish.
        if p.exists():
            p.unlink()
        raise
    # Any other exception, or the process dying here, leaves the journal for the next run.
    if p.exists():
        p.unlink()


def read_journal(store: Store) -> dict[str, Any] | None:
    p = _journal_path(store)
    if not p.exists():
        return None
    try:
        doc = json.loads(p.read_text())
        if not isinstance(doc, dict) or not isinstance(doc.get("argv"), list):
            raise ValueError("no argv")
        return doc
    except (OSError, ValueError) as exc:
        return {"unreadable": f"{type(exc).__name__}: {exc}"}


def pending_journal(store: Store) -> dict[str, Any] | None:
    """MRC-45 (R2B-C4): the interrupted operation `wta list` reports, read-only (no lock, no
    replay): its verb, the home it acted for, and since when."""
    doc = read_journal(store)
    if doc is None or "unreadable" in doc:
        return None if doc is None else {"case": WtaCase.OP_INTERRUPTED.id, "unreadable": doc["unreadable"],
                                         "path": str(_journal_path(store))}
    argv = [str(a) for a in doc.get("argv") or []]

    def opt(name: str) -> str | None:
        return argv[argv.index(name) + 1] if name in argv and argv.index(name) + 1 < len(argv) else None

    started = doc.get("started")
    since = (time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(started)) if isinstance(started, (int, float)) else None)
    return {"case": WtaCase.OP_INTERRUPTED.id, "op": doc.get("verb") or (argv[0] if argv else None),
            "home_id": opt("--home-id"), "home": opt("--home"),
            "checkout": opt("--checkout") or opt("--worktree") or opt("--path"),
            "since": since, "pid": doc.get("pid"), "cwd": doc.get("cwd"), "argv": argv,
            "path": str(_journal_path(store))}


def finish_interrupted(store: Store, report: Report, replay) -> None:
    """An earlier operation on this store was interrupted: re-run it first (it is judged again
    from scratch, so finishing it is safe or it refuses), then report WTA-OP-INTERRUPTED.

    MRC-45: a journal written without its directory whose argv holds a relative path is never
    replayed (R2B-E6: it would be resolved against THIS run's directory); a replay that finds
    nothing left to act on (WTA-NOT-INSTALLED only: a close-out whose home is gone, a remove
    whose checkout is gone) finished before it was killed, so its journal is dropped instead
    of wedging the store (R2B-E9). Anything else is left for `wta journal --abandon`."""
    p = _journal_path(store)
    if not p.exists():
        return
    try:
        doc = json.loads(p.read_text())
        argv = list(doc["argv"])
    except (OSError, ValueError, KeyError, TypeError) as exc:
        raise refuse(WtaCase.REC_UNREADABLE, str(p), f"the engine's journal cannot be read: {exc}",
                     store=str(store.common))
    if "cwd" not in doc:
        rel = _relative_paths(argv)
        if rel:
            raise refuse(WtaCase.REC_UNREADABLE, str(p), f"the journal of an interrupted `wta {' '.join(argv)}` "
                         f"records relative paths ({', '.join(rel)}) and not the directory they were relative to; "
                         "replaying it from here could act on another checkout. Inspect it, then "
                         f"`wta journal --store {store.common} --abandon`", store=str(store.common))
    else:
        argv = absolute_argv(argv, str(doc["cwd"]))
    p.unlink()
    sub = replay(argv)
    if sub.exit_code != 0:
        stops = [f for f in sub.findings if f.case.case_class in (CaseClass.REFUSAL, CaseClass.ERROR)]
        if stops and all(f.case is WtaCase.NOT_INSTALLED for f in stops):
            report.add(WtaCase.OP_INTERRUPTED, str(store.common), f"the interrupted `wta {' '.join(argv)}` had "
                       "nothing left to act on; its journal was dropped")
            return
        p.write_text(json.dumps(doc) + "\n")
        raise Stop([Finding(WtaCase.OP_INTERRUPTED, str(store.common), f"could not finish `wta {' '.join(argv)}`; "
                            f"if it should not be finished: `wta journal --store {store.common} --abandon`"),
                    *sub.findings])
    report.add(WtaCase.OP_INTERRUPTED, str(store.common), f"finished the interrupted `wta {' '.join(argv)}` first")


def do_journal(args: Any, report: Report) -> None:
    """``wta journal --store S [--abandon]``: show an interrupted operation's journal; with
    --abandon, keep it in the trash and remove it, so the store is no longer held behind it.
    Nothing it names is touched: the next verb judges the store from scratch."""
    common = store_common(args.store)
    if not args.abandon:
        st = load(common)
        report.result = {"store": str(st.common), "journal": read_journal(st)}
        return
    with store_lock(common):
        st = load(common)
        doc = read_journal(st)
        if doc is None:
            report.result = {"store": str(st.common), "journal": None, "abandoned": False}
            return
        tr = trash.Trash(_trash_root(args, st), "journal", args.argv)
        tr.keep_file(_journal_path(st), None)
        _journal_path(st).unlink()
        report.result = {"store": str(st.common), "journal": doc, "abandoned": True, "trash": tr.summary()}


def _busy(store: Store, label: str = "") -> None:
    if store.locks:
        raise Stop([Finding(WtaCase.STORE_BUSY, lk, "a git lock file is present", store.remedy_fill(label))
                    for lk in store.locks])


def _stop_if_refused(findings: list[Finding]) -> None:
    from wta.cases import CaseClass
    stops = [f for f in findings if f.case.case_class in (CaseClass.REFUSAL, CaseClass.ERROR)]
    if stops:
        raise Stop(findings)


def _step(args: list[str], cwd: Path | str | None, what: str, rollback=None) -> git.Result:
    r = git.effect(args, cwd)
    if r.code != 0:
        if rollback is not None:
            rollback()
        raise refuse(WtaCase.OP_STEP_FAILED, what, f"`{' '.join(r.argv)}` exited {r.code}: {r.err.strip()[:400]}")
    return r


# ---------------------------------------------------------------------- addressing


def store_common(path: str | Path) -> Path:
    """The common git dir a --store argument names, read without loading the store."""
    p = Path(path)
    if not p.exists():
        raise refuse(WtaCase.NOT_INSTALLED, str(path), "no store at this path", store=str(path))
    return locate(p) if not (p / "HEAD").exists() or (p / ".git").exists() else _bare_common(p)


def open_store(path: str | Path) -> Store:
    return load(store_common(path))


def common_for(args: Any) -> Path:
    """The store a remove/release command acts on, found without loading it (to lock it first)."""
    if getattr(args, "checkout", None):
        return locate(args.checkout)
    if not getattr(args, "store", None):
        raise refuse(WtaCase.USAGE_INVALID, "--checkout/--store", "name a checkout, or a store and a worktree or home id")
    return store_common(args.store)


def _bare_common(p: Path) -> Path:
    r = git.run(["rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=p)
    if r.code != 0:
        raise refuse(WtaCase.REPO_UNREADABLE, str(p), r.err.strip()[:400], store=str(p))
    return norm(r.out.strip())


def _known(store: Store) -> str:
    regs = ", ".join(r.label for r in store.registrations) or "none"
    homes = ", ".join(sorted(set(store.records) | set(store.namespaces()))) or "none"
    return f"registrations: {regs}; homes: {homes}"


def resolve(args: Any) -> tuple[Store, Registration | None, str | None]:
    """The store, the registration and the home id a command names."""
    home_id = getattr(args, "home_id", None)
    if getattr(args, "checkout", None):
        st = load(locate(args.checkout))
        reg = st.registration_at(Path(args.checkout))
        if reg is None:
            gd = git.run(["rev-parse", "--path-format=absolute", "--git-dir"], cwd=args.checkout)
            moved = next((r for r in st.registrations if not r.main and gd.code == 0
                          and r.admin == norm(gd.out.strip())), None)
            if moved is not None:
                # A directory pointing back at a registration recorded elsewhere: it moved.
                raise refuse(WtaCase.WT_MOVED, args.checkout, f"registered at {moved.label}",
                             checkout=args.checkout, store=str(st.common))
            raise refuse(WtaCase.NOT_INSTALLED, args.checkout, "a store, not a checkout; " + _known(st),
                         store=str(st.common))
    else:
        if not getattr(args, "store", None):
            raise refuse(WtaCase.USAGE_INVALID, "--checkout/--store", "name a checkout, or a store and a worktree or home id")
        st = open_store(args.store)
        reg = None
        if getattr(args, "worktree", None):
            reg = st.registration_at(Path(args.worktree)) or st.registration_id(args.worktree)
            if reg is None:
                raise refuse(WtaCase.NOT_INSTALLED, args.worktree, _known(st), store=str(st.common))
        elif home_id:
            rec = st.records.get(home_id)
            if rec is not None and rec.data is None:
                raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
            if rec is not None and rec.checkout is not None:
                reg = st.registration_at(rec.checkout)
        else:
            raise refuse(WtaCase.USAGE_INVALID, "--worktree/--home-id", "with --store, name a worktree or a home id")
    if reg is not None and home_id is None:
        corrupt = [r for r in st.records.values() if r.data is None]
        rec = st.record_for(reg)
        if rec is not None:
            home_id = rec.home_id
        elif corrupt:
            # A record we cannot read may be this checkout's: we cannot say whose it is.
            raise Stop([Finding(WtaCase.REC_UNREADABLE, str(r.file), r.error, {"store": str(st.common)}) for r in corrupt])
    if home_id is not None:
        rec = st.records.get(home_id)
        if rec is not None and rec.data is None:
            raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
    return st, reg, home_id


# ---------------------------------------------------------------------- list / manifest


def do_list(args: Any, report: Report) -> None:
    st = open_store(args.store)
    wts = []
    for r in st.registrations:
        rec = st.record_for(r)
        state = "here" if r.exists else "missing"
        head: dict[str, Any]
        if r.head is None:
            head = {"cannot_say": True}
        elif r.branch:
            head = {"branch": r.branch, "sha": st.refs.get(r.branch)}
        else:
            head = {"detached": r.detached}
        wts.append({"id": r.id or "(main)", "path": str(r.path) if r.path else None, "state": state,
                    "main": r.main, "locked": r.locked, "head": head, "home_id": rec.home_id if rec else None,
                    "case": None if r.exists or r.main else WtaCase.WT_MISSING.id})
        if r.relative:
            report.add(WtaCase.WT_RELATIVE_GITDIR, r.label, "links are relative; resolved against their files")
    report.result = {
        "store": str(st.common), "bare": st.bare, "managed": st.managed, "worktrees": wts,
        "records": [{"home_id": h, "readable": rec.data is not None, "checkout": str(rec.checkout) if rec.checkout else None,
                     "error": rec.error or None} for h, rec in sorted(st.records.items())],
        "namespaces": st.namespaces(),
        "stash_entries": st.stash_entries(),
        # MRC-45 (R2B-C4): an interrupted operation the next mutating verb will finish first.
        "journal": pending_journal(st),
        "trash_refs": len(st.trash_refs),
        "cannot_say": [{"ref": n, "case": WtaCase.REF_UNREADABLE.id, "why": e} for n, e in sorted(st.bad_refs.items())]
        + [{"reflog": n, "case": WtaCase.GIT_QUERY_FAILED.id, "why": e} for n, e in sorted(st.bad_logs.items())],
    }


def do_manifest(args: Any, report: Report) -> None:
    root = Path(args.root)
    if not root.is_dir():
        raise refuse(WtaCase.NOT_INSTALLED, args.root, "no directory at this path")
    m = build_manifest(root)
    if args.out:
        Path(args.out).write_text(json.dumps(m, indent=1) + "\n")
        report.result = {"root": m["root"], "files": len(m["files"]), "written": args.out}
    else:
        report.result = m


# ---------------------------------------------------------------------- add


def store_path_for(root: str, url: str) -> Path:
    import hashlib
    import re
    tail = re.sub(r"\.git$", "", url.rstrip("/").rsplit("/", 1)[-1]) or "repo"
    tail = re.sub(r"[^A-Za-z0-9._-]", "-", tail)
    return Path(root) / f"{tail}-{hashlib.sha256(url.encode()).hexdigest()[:10]}.git"


@contextmanager
def creating_store(spath: Path, url: str, *, need_fetch: bool) -> Iterator[bool]:
    """Create the store at ``spath`` under its lock (MRC-45, R2B-E4). Yields whether this run
    created it; while the context is open the new store's engine lock is held.

    The store is built in a private directory beside ``spath`` whose ``wta.lock`` this run
    holds from the start, fetched there, and renamed into place: no other process can see, lock
    or fill it before it is whole, so a failed fetch removes only this run's own directory. If
    another process created ``spath`` meanwhile, this run's copy is discarded and the existing
    store is used (judged under its own lock by the caller)."""
    spath = Path(os.path.abspath(spath))
    if spath.exists():
        yield False
        return
    spath.parent.mkdir(parents=True, exist_ok=True)
    tmp = spath.parent / f".{spath.name}.wta-creating-{os.getpid()}-{secrets.token_hex(3)}"

    def discard() -> None:
        shutil.rmtree(tmp, ignore_errors=True)

    _step(["init", "-q", "--bare", str(tmp)], None, "create the store", discard)
    fd = os.open(tmp / "wta.lock", os.O_RDWR | os.O_CREAT, 0o644)
    fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)  # nobody else knows this directory
    os.write(fd, f"{os.getpid()}\n".encode())
    key = str(norm(tmp))
    _HELD[key] = (fd, 1)
    created = False
    try:
        _step(["--git-dir", str(tmp), "config", "remote.origin.url", url], None, "configure origin", discard)
        _step(["--git-dir", str(tmp), "config", "remote.origin.fetch", "+refs/heads/*:refs/remotes/origin/*"], None,
              "configure origin", discard)
        r = git.effect(["--git-dir", str(tmp), "fetch", "-q", "origin"])
        if r.code != 0 and need_fetch:
            discard()
            raise refuse(WtaCase.OP_STEP_FAILED, f"fetch {url}", f"`{' '.join(r.argv)}` exited {r.code}: "
                         f"{r.err.strip()[:400]}")
        if r.code == 0:
            git.effect(["--git-dir", str(tmp), "remote", "set-head", "origin", "--auto"])
        (tmp / "wta").mkdir(exist_ok=True)
        (tmp / "wta" / "store.json").write_text(json.dumps({"schema": 1, "url": url, "created": time.time()}) + "\n")
        try:
            os.rename(tmp, spath)
            created = True
        except OSError:
            discard()  # another process created the store meanwhile: use theirs
        _HELD.pop(key, None)
        if created:
            key = str(norm(spath))
            _HELD[key] = (fd, 1)
        yield created
    finally:
        _HELD.pop(key, None)
        fcntl.flock(fd, fcntl.LOCK_UN)
        os.close(fd)


def discard_created(spath: Path) -> bool:
    """Remove a store this run just created (and still holds the lock of), only when nothing but
    its fetch is in it: no ref outside refs/remotes, no registration, no record, no stash."""
    st = load(store_common(spath))
    if st.registrations or st.records or st.trash_refs or st.bad_refs \
            or any(not n.startswith("refs/remotes/") for n in st.refs):
        return False
    shutil.rmtree(st.common, ignore_errors=True)
    return True


def _default_start(st: Store) -> str | None:
    for cand in ("refs/remotes/origin/HEAD", "refs/remotes/origin/main", "refs/remotes/origin/master", "HEAD"):
        r = git.run(["--git-dir", str(st.common), "rev-parse", "--verify", "-q", f"{cand}^{{commit}}"])
        if r.code == 0 and r.out.strip():
            return r.out.strip()
    return None


def do_add(args: Any, report: Report) -> None:
    hid = args.home_id
    if not git.valid_ref_component(hid):
        raise refuse(WtaCase.USAGE_INVALID, hid, "a home id must be one valid ref component (no '/')")
    if not git.valid_ref_component(args.branch):
        raise refuse(WtaCase.USAGE_INVALID, args.branch, "a branch name must be one valid ref component")
    if args.store:
        spath = Path(args.store)
    elif args.store_root and args.url:
        spath = store_path_for(args.store_root, args.url)
    else:
        raise refuse(WtaCase.USAGE_INVALID, "--store", "name --store, or --store-root with --url")
    path = norm(args.path)
    with ExitStack() as held:
        created = False
        if not spath.exists():
            if not args.url:
                raise refuse(WtaCase.NOT_INSTALLED, str(spath), "no store here; pass --url to create it",
                             store=str(spath))
            created = held.enter_context(creating_store(spath, args.url, need_fetch=True))
        st, head, branch = _add_locked(args, report, spath, path, hid)
    report.result = {"store": str(st.common), "created_store": created, "home_id": hid, "checkout": str(path),
                     "branch": branch, "head": head}


def _add_locked(args: Any, report: Report, spath: Path, path: Path, hid: str) -> tuple[Store, str, str]:
    with store_lock(store_common(spath)):
        st = open_store(str(spath))
        _busy(st, str(path))
        rec = st.records.get(hid)
        if rec is not None and rec.data is None:
            raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
        branch = f"{NAMESPACE}{hid}/{args.branch}"
        if branch in st.bad_refs:
            raise refuse(WtaCase.REF_UNREADABLE, branch, st.bad_refs[branch], store=str(st.common), ref=branch)
        holder = next((r for r in st.registrations if r.branch == branch), None)
        if holder is not None:
            if not holder.exists:
                raise refuse(WtaCase.WT_MISSING, holder.label, f"{branch} is checked out there",
                             store=str(st.common), checkout=holder.label)
            raise refuse(WtaCase.WT_BRANCH_CHECKED_OUT, holder.label, f"{branch} is checked out at {holder.label}",
                         store=str(st.common), checkout=holder.label)
        if rec is not None and rec.checkout is not None:
            other = st.registration_at(rec.checkout)
            if other is not None:
                case = WtaCase.WT_BRANCH_CHECKED_OUT if other.exists else WtaCase.WT_MISSING
                raise refuse(case, other.label, f"home {hid} already holds this repository there",
                             store=str(st.common), checkout=other.label)
        kept = None
        if path.exists() and (not path.is_dir() or any(path.iterdir())):
            d = digest(path) if path.is_file() else _tree_digest(path)
            kept = path.with_name(f"{path.name}.kept-{(d or 'x').split(':')[-1][:12]}")
            os.rename(path, kept)
            report.add(WtaCase.CHECKOUT_PATH_OCCUPIED, str(path), f"kept aside at {kept}", checkout=str(path))
        made_branch = False
        if branch not in st.refs:
            start = args.start or _default_start(st)
            if not start:
                raise refuse(WtaCase.GIT_QUERY_FAILED, str(st.common), "the store has no commit to start a branch from")
            sha = git.query(["--git-dir", str(st.common), "rev-parse", "--verify", f"{start}^{{commit}}"],
                            subject=start).out.strip()
            _step(["--git-dir", str(st.common), "update-ref", "-m", f"wta add: home {hid}", branch, sha, ""],
                  None, f"create {branch}")
            made_branch = True

        def undo() -> None:
            if made_branch:
                git.effect(["--git-dir", str(st.common), "update-ref", "-d", branch])
            if kept is not None and not path.exists():
                os.rename(kept, path)

        with journal(st, "add", args.argv):
            path.parent.mkdir(parents=True, exist_ok=True)
            _step(["--git-dir", str(st.common), "worktree", "add", "-q", str(path), branch[len("refs/heads/"):]],
                  None, f"add the worktree at {path}", undo)
            head = git.query(["rev-parse", "HEAD"], cwd=path).out.strip()
            write_record(st, hid, {"checkout": str(path), "branch": branch, "home": args.home or None,
                                   "base": head, "added": time.time()})
    return st, head, branch


def _tree_digest(p: Path) -> str:
    import hashlib
    h = hashlib.sha256()
    for dirpath, dirnames, filenames in sorted(os.walk(p)):
        dirnames.sort()
        for f in sorted(filenames):
            h.update(str(Path(dirpath, f).relative_to(p)).encode())
            h.update((digest(Path(dirpath, f)) or "").encode())
    return "sha256:" + h.hexdigest()


# ---------------------------------------------------------------------- remove / release


def _siblings_kept(st: Store, report: Report, acted: set[str]) -> None:
    for r in st.stale():
        if r.owner not in acted:
            report.add(WtaCase.PRUNE_SIBLING_KEPT, r.label, "left in place: its directory is missing",
                       store=str(st.common))


def _whole_repo_plan(st: Store, reg: Registration, manifest: Manifest) -> list[Finding]:
    """Removing a main worktree removes the repository: every root is dropped."""
    out: list[Finding] = []
    deps = [r for r in st.registrations if not r.main]
    if deps:
        out.append(Finding(WtaCase.STORE_HAS_DEPENDENTS, str(st.common),
                           "worktrees of it: " + ", ".join(r.label for r in deps), st.remedy_fill(str(reg.path))))
        return out
    others = [h for h in st.records]
    if others:
        out.append(Finding(WtaCase.STORE_HAS_DEPENDENTS, str(st.common), "homes recorded in it: " + ", ".join(others),
                           st.remedy_fill(str(reg.path))))
        return out
    if reg.exists and reg.path is not None:
        out += checkout_custody(reg.path, manifest, store_label=str(st.common))
    out += commit_losses(st, {"(all)"}, label=str(reg.path))
    return out


def _target_plan(st: Store, reg: Registration, manifest: Manifest, gone: bool) -> list[Finding]:
    out = registration_custody(st, reg)
    if not reg.exists:
        if not gone:
            out.append(Finding(WtaCase.WT_MISSING, reg.label,
                               f"its directory is missing; HEAD {reg.head or 'unreadable'}",
                               st.remedy_fill(reg.label)))
    elif reg.path is not None:
        out += checkout_custody(reg.path, manifest, store_label=str(st.common))
    return out


def _trash_root(args: Any, st: Store, victims: list[Path] | None = None) -> Path:
    """Where this operation's trash goes: --trash-root, else the store's own trash root, else
    (when that lies inside what is deleted) beside the first victim."""
    given = getattr(args, "trash_root", None)
    if given:
        return Path(os.path.abspath(given))
    root = trash.root_for(st.common, st.bare)
    for v in victims or []:
        v = norm(v)
        if root == v or root.is_relative_to(v):
            return v.parent / ".wta-trash"
    return root


def _remove_repo_paths(st: Store, reg: Registration | None) -> Path:
    return reg.path if (reg is not None and reg.main and reg.path is not None) else st.common


def do_remove(args: Any, report: Report, *, release: bool = False) -> None:
    manifest = Manifest.load(getattr(args, "manifest", None))
    with store_lock(common_for(args)):
        _remove_locked(args, report, manifest, release)


def _remove_locked(args: Any, report: Report, manifest: Manifest, release: bool) -> None:
    st, reg, hid = resolve(args)
    label = reg.label if reg else (hid or "")
    finish_interrupted(st, report, args.replay)
    st = load(st.common)
    if reg is not None:
        reg = st.registration_id(reg.id) if not reg.main else next(r for r in st.registrations if r.main)
    _busy(st, label)
    verb = "release" if release else "remove"
    if reg is not None and reg.main:
        # MRC-45: judged under a print, moved (whole) into the trash.
        fp = fingerprint.judged([st.common], [reg.path] if reg.path else [])
        findings = _whole_repo_plan(st, reg, manifest)
        tr = trash.Trash(_trash_root(args, st, [reg.path]), verb, args.argv)
        findings += tr.check([reg.path])
        _stop_if_refused(findings)
        fingerprint.still(fp, reg.label, st.remedy_fill(reg.label))
        with journal(st, verb, args.argv):
            tr.move_dir(_remove_repo_paths(st, reg), "repository")
        report.findings += findings
        report.result = {"removed_repository": str(reg.path), "store_removed": True, "trash": tr.summary()}
        return
    ns = st.namespace_refs(hid) if (release and hid) else []
    rec = st.records.get(hid) if hid else None
    if reg is None and not (release and (ns or rec is not None)):
        raise refuse(WtaCase.NOT_INSTALLED, hid or "?", "no checkout for this home; " + _known(st),
                     store=str(st.common))
    # MRC-45 (R2B-E2): what this verb judges, printed before it is judged.
    fp = fingerprint.judged([st.common], [reg.path] if (reg is not None and reg.exists and reg.path) else [])
    findings: list[Finding] = []
    dropped: set[str] = set()
    doomed: list[Path] = []
    if reg is not None:
        findings += _target_plan(st, reg, manifest, args.gone)
        dropped.add(reg.owner)
        if reg.path is not None:
            doomed.append(reg.path)
        if reg.relative:
            report.add(WtaCase.WT_RELATIVE_GITDIR, reg.label, "links are relative; resolved against their files")
        if (reg.admin / "config.worktree").exists():
            report.add(WtaCase.WT_PER_WORKTREE_CONFIG, reg.label, (reg.admin / "config.worktree").read_text()[:300])
    dropped |= {f"ref:{n}" for n in ns}
    remove_store = False
    if release:
        others_reg = [r for r in st.registrations if r is not reg and not r.main]
        others_rec = [h for h in st.records if h != hid]
        others_ns = [h for h in st.namespaces() if h != hid]
        remove_store = st.managed and st.bare and not (others_reg or others_rec or others_ns)
        if remove_store:
            dropped = {"(all)"}
            doomed.append(st.common)
    _stop_if_refused(findings)
    findings += commit_losses(st, dropped, label=label, doomed=doomed)
    victims = ([reg.path] if (reg is not None and reg.exists and reg.path) else []) \
        + ([reg.admin] if reg is not None and reg.admin.is_dir() else []) + ([st.common] if remove_store else [])
    tr = trash.Trash(_trash_root(args, st, victims), verb, args.argv)
    findings += tr.check(victims)
    _stop_if_refused(findings)
    fingerprint.still(fp, label, st.remedy_fill(label))
    with journal(st, verb, args.argv):
        if not remove_store:
            for n in ns:
                tr.move_ref(st.common, n, st.refs[n])
        if reg is not None:
            if reg.exists and reg.path is not None:
                tr.move_dir(reg.path, "checkout")
            if reg.admin.is_dir():
                tr.move_dir(reg.admin, "registration")
        if release and hid and not remove_store:  # a removed store keeps its records, in the trash
            rf = st.wta_dir / "homes" / f"{hid}.json"
            if rf.exists():
                tr.keep_file(rf, None)
            drop_record(st, hid)
        elif reg is not None and not remove_store:
            rec = st.record_for(reg)
            if rec is not None and rec.data is not None:
                data = {**{k: v for k, v in rec.data.items() if k not in ("schema", "home_id")}, "checkout": None}
                tr.rewrite_file(rec.file, lambda: write_record(st, rec.home_id, data))
    report.findings += findings
    _siblings_kept(st, report, dropped)
    if remove_store:
        tr.move_dir(st.common, "store")
    report.result = {"store": str(st.common), "home_id": hid, "removed_checkout": reg.label if reg else None,
                     "deleted_refs": ns, "store_removed": remove_store, "trash": tr.summary()}


# ---------------------------------------------------------------------- prune


def do_prune(args: Any, report: Report) -> None:
    if getattr(args, "trash", False):
        trash.prune_trash(args, report)
        return
    if getattr(args, "older_than", None) is not None:
        raise refuse(WtaCase.USAGE_INVALID, "--older-than", "--older-than goes with --trash")
    if not args.store:
        raise refuse(WtaCase.USAGE_INVALID, "--store", "prune needs --store (or --trash with --store or --root)")
    common = store_common(args.store)
    with store_lock(common):
        st = load(common)
        finish_interrupted(st, report, args.replay)
        st = load(st.common)
        _busy(st)
        stale = st.stale()
        gone_named = [norm(g) for g in (args.gone or [])]
        # MRC-45 (R2B-E2): a directory named gone that comes back, or any ref, between the
        # judgement and the act refuses.
        fp = fingerprint.judged([st.common], gone_named)
        targets: list[Registration] = []
        findings: list[Finding] = []
        for g in gone_named:
            reg = st.registration_at(g) or st.registration_id(g.name)
            if reg is None or reg.main:
                findings.append(Finding(WtaCase.NOT_INSTALLED, str(g), "no registration recorded at this path; " + _known(st),
                                        {"store": str(st.common)}))
            elif reg.exists:
                findings.append(Finding(WtaCase.NOT_INSTALLED, str(g),
                                        "its directory exists: a present worktree is removed, not pruned",
                                        {"store": str(st.common)}))
            else:
                targets.append(reg)
        if not gone_named:
            for r in stale:
                if r.locked is None:
                    findings.append(Finding(WtaCase.WT_MISSING, r.label, f"HEAD {r.head or 'unreadable'}",
                                            st.remedy_fill(r.label)))
        for r in targets:
            findings += registration_custody(st, r)
        _stop_if_refused(findings)
        dropped = {r.owner for r in targets}
        findings += commit_losses(st, dropped, doomed=[r.path for r in targets if r.path is not None])
        tr = trash.Trash(_trash_root(args, st), "prune", args.argv)
        findings += tr.check([r.admin for r in targets])
        _stop_if_refused(findings)
        if targets:
            fingerprint.still(fp, str(st.common), st.remedy_fill())
            with journal(st, "prune", args.argv):
                for r in targets:
                    tr.move_dir(r.admin, "registration")
                    rec = st.record_for(r)
                    if rec is not None and rec.data is not None:
                        data = {**{k: v for k, v in rec.data.items() if k not in ("schema", "home_id")},
                                "checkout": None}
                        tr.rewrite_file(rec.file, lambda: write_record(st, rec.home_id, data))
        report.findings += findings
        _siblings_kept(st, report, dropped)
    report.result = {"store": str(st.common), "pruned": [r.label for r in targets],
                     "kept_locked": [r.label for r in stale if r.locked is not None], "trash": tr.summary()}


# ---------------------------------------------------------------------- move-detect


def relink(admin: Path, new: Path, what: str) -> None:
    """Re-link a moved worktree: its ``.git`` file already names ``admin``; point
    ``admin/gitdir`` back at ``new/.git`` (relative when the registration was relative).

    This is the one link `git worktree repair` fixes for a moved worktree, written directly:
    `git worktree repair` also checks every OTHER registration of the store and exits 1 when
    any is broken (a sibling directory re-cloned, its `.git` no longer a file) -- after it has
    already fixed this one, so its exit code says neither yes nor no about the target (found
    by the MRC-42 property run). Verified afterwards; on failure the old link is put back."""
    gitdir_file = admin / "gitdir"
    old = gitdir_file.read_text() if gitdir_file.exists() else None
    target = new / ".git"
    value = os.path.relpath(target, admin) if (old and not Path(old.strip()).is_absolute()) else str(target)
    tmp = admin / ".gitdir.wta-tmp"
    tmp.write_text(value + "\n")
    os.replace(tmp, gitdir_file)
    # MRC-45 (R2B-E8): both directions. Asked from ``new``, git reads new/.git, which already
    # named ``admin`` before the re-link, so that answer alone proves nothing; the registration
    # itself must now name new/.git.
    try:
        written = gitdir_file.read_text().strip()
    except OSError as exc:
        written = f"(unreadable: {exc})"
    back = norm(Path(written) if Path(written).is_absolute() else admin / written) if written else None
    gd = git.run(["rev-parse", "--path-format=absolute", "--git-dir"], cwd=new)
    if back != norm(target) or gd.code != 0 or norm(gd.out.strip()) != norm(admin):
        if old is not None:
            gitdir_file.write_text(old)
        raise refuse(WtaCase.OP_STEP_FAILED, what, f"after re-linking, {gitdir_file} names {written or 'nothing'} "
                     f"(want {target}) and git in {new} answers {gd.out.strip() or gd.err.strip()[:200]} "
                     f"(want {admin})")



def _gitfiles(roots: list[str], max_depth: int = 8) -> Iterator[Path]:
    for root in roots:
        base = norm(root)
        if not base.is_dir():
            continue
        depth0 = len(base.parts)
        for dirpath, dirnames, filenames in os.walk(base, onerror=lambda e: None):
            d = Path(dirpath)
            if ".git" in filenames:
                yield d / ".git"
            dirnames[:] = [x for x in dirnames if x not in (".git", "node_modules", ".venv")
                           and len(d.parts) - depth0 < max_depth]


def do_move_detect(args: Any, report: Report) -> None:
    """Find the directories that point back at stale registrations. Read only without
    --repair (no lock is taken, so a status probe never makes another verb STORE-BUSY).

    --repair (MRC-42, E6) is a mutating verb like the others: the store's lock first, an
    interrupted operation finished, git locks refused (WTA-STORE-BUSY), and then custody --
    a registration two directories claim is refused (WTA-WT-MOVED, both named: the engine
    does not pick one), and a directory is re-linked only when git, asked from it, answers
    with that registration's admin directory. The repairs run under a journal."""
    common = store_common(args.store)
    if not args.repair:
        _move_detect(load(common), args, report)
        return
    with store_lock(common):
        st = load(common)
        finish_interrupted(st, report, args.replay)
        st = load(common)
        _busy(st)
        _move_detect(st, args, report, fingerprint.judged([st.common], []))


def _move_detect(st: Store, args: Any, report: Report, fp: "fingerprint.Print | None" = None) -> None:
    stale = {str(r.admin): r for r in st.stale()}
    found: dict[str, list[Path]] = {}
    orphans: list[str] = []
    wroot = norm(st.common / "worktrees")
    for gf in _gitfiles(args.search or []):
        try:
            text = gf.read_text().strip()
        except OSError:
            continue
        if not text.startswith("gitdir:"):
            continue
        target = Path(text[len("gitdir:"):].strip())
        if not target.is_absolute():
            target = gf.parent / target
        target = norm(target)
        if str(target) in stale:
            if gf.parent not in found.setdefault(str(target), []):
                found[str(target)].append(gf.parent)
        elif target.parent == wroot and not target.exists():
            orphans.append(str(gf.parent))
    entries = []
    repairs: list[tuple[Registration, Path, dict[str, Any]]] = []
    findings: list[Finding] = []
    for admin, reg in sorted(stale.items()):
        cands = sorted(found.get(admin, []))
        e: dict[str, Any] = {"id": reg.id, "recorded": reg.label, "head": reg.head}
        if not cands:
            e.update(state="missing", case=WtaCase.WT_MISSING.id)
        else:
            e.update(state="moved", found_at=str(cands[0]), case=WtaCase.WT_MOVED.id, repaired=False)
            if len(cands) > 1:
                e["also_found_at"] = [str(c) for c in cands[1:]]
                if args.repair:
                    findings.append(Finding(WtaCase.WT_MOVED, reg.label, "two or more directories point back at this "
                                            "registration (copies); the engine does not pick one: "
                                            + ", ".join(str(c) for c in cands),
                                            st.remedy_fill(str(cands[0]))))
            elif args.repair and reg.locked is not None:
                # MRC-45 (R2B-E7): a locked registration is not moved (it may be on media that is
                # only unmounted; what was found may be an old copy).
                findings.append(Finding(WtaCase.WT_LOCKED, reg.label, f"locked: {reg.locked}; found at {cands[0]}",
                                        st.remedy_fill(reg.label)))
            elif args.repair:
                gd = git.run(["rev-parse", "--path-format=absolute", "--git-dir"], cwd=cands[0])
                if gd.code != 0 or norm(gd.out.strip()) != norm(reg.admin):
                    findings.append(Finding(WtaCase.WT_MOVED, reg.label, f"{cands[0]} points back at this registration "
                                            f"but git does not answer from it as that worktree: {gd.err.strip()[:200]}",
                                            st.remedy_fill(str(cands[0]))))
                else:
                    repairs.append((reg, cands[0], e))
        entries.append(e)
    report.result = {"store": str(st.common), "registrations": entries,
                     "orphaned": [{"checkout": o, "case": WtaCase.WT_ORPHANED.id} for o in sorted(set(orphans))]}
    _stop_if_refused(findings)
    if not repairs:
        return
    if fp is not None:
        fingerprint.still(fp, str(st.common), st.remedy_fill())
    with journal(st, "move-detect", args.argv):
        for reg, new, e in repairs:
            relink(reg.admin, new, f"repair the worktree at {new}")
            e["repaired"] = True
            rec = st.record_for(reg)
            if rec is not None and rec.data is not None:
                write_record(st, rec.home_id, {**{k: v for k, v in rec.data.items()
                                                  if k not in ("schema", "home_id")}, "checkout": str(new)})


# ---------------------------------------------------------------------- close-out


def _looks_bare(d: Path) -> bool:
    return (d / "HEAD").is_file() and (d / "objects").is_dir() and (d / "refs").is_dir()


def _walk_home(home: Path, manifest: Manifest) -> tuple[list[Path], list[Path], list[str], list[str]]:
    """Every git checkout (a directory holding ``.git``, file or directory), every bare
    repository, and the operator's and edited files of a home."""
    checkouts: list[Path] = []
    bare: list[Path] = []
    operator: list[str] = []
    edited: list[str] = []

    def onerror(exc: OSError) -> None:
        operator.append(f"{exc.filename} (unreadable: {exc.strerror})")

    for dirpath, dirnames, filenames in os.walk(home, onerror=onerror):
        d = Path(dirpath)
        if ".git" in dirnames or ".git" in filenames:
            checkouts.append(d)
            dirnames[:] = []
            continue
        if d != home and _looks_bare(d):
            bare.append(d)
            dirnames[:] = []
            continue
        links = [x for x in dirnames if (d / x).is_symlink()]
        dirnames[:] = [x for x in dirnames if x not in links]
        for f in [*filenames, *links]:
            p = d / f
            if manifest.regenerable(p):
                continue
            (edited if manifest.listed(p) else operator).append(str(p.relative_to(home)))
    return sorted(checkouts), sorted(bare), operator, edited


def _locate_all(checkouts: list[Path], bare: list[Path], findings: list[Finding]
                ) -> tuple[list[tuple[Path, Path]], list[Path]]:
    located: list[tuple[Path, Path]] = []
    for c in checkouts:
        try:
            located.append((c, locate(c)))
        except Stop as s:
            findings += s.findings
    bare_commons: list[Path] = []
    for b in bare:
        try:
            bare_commons.append(_bare_common(b))
        except Stop as s:
            findings += s.findings
    return located, bare_commons


def do_close_out(args: Any, report: Report) -> None:
    """Prove a home holds nothing unique, then delete it -- into the trash.

    MRC-42 (E1): EVERY git checkout found in the home is judged -- a worktree, a clone, a
    worktree moved in from elsewhere, a clone whose git dir lives elsewhere -- and one the
    engine cannot account for (no registration of its repository is at that directory)
    refuses: a moved worktree WTA-WT-MOVED, anything else WTA-WT-UNACCOUNTED. Nothing is
    ever deleted with the home that was not judged.
    MRC-42 (E2): the lock of every store a checkout belongs to is taken before any store is
    read, and held through the judgement, the act and the home's deletion. --check decides
    only and takes no lock.
    MRC-45: the home is walked again under the locks (a git dir that appeared or vanished since
    the first walk refuses WTA-CHANGED-DURING-OP); the stores and the whole home are printed
    before the judgement and compared immediately before the act (R2B-E2); every directory and
    ref goes to the trash; ``--offline`` (with --check) asks no remote and fetches nothing."""
    home = Path(args.home)
    if args.offline and not args.check:
        raise refuse(WtaCase.USAGE_INVALID, "--offline", "--offline decides only: use it with --check",
                     home=args.home)
    if not home.is_dir():
        raise refuse(WtaCase.NOT_INSTALLED, args.home, "no home directory at this path", home=args.home)
    home = norm(home)
    manifest = Manifest.load(args.manifest)
    findings: list[Finding] = []
    # Which store each checkout and bare store belongs to: found without loading any store.
    checkouts, bare, _, _ = _walk_home(home, manifest)
    located, bare_commons = _locate_all(checkouts, bare, [])
    commons = sorted({str(cm) for _, cm in located} | {str(cm) for cm in bare_commons})
    with ExitStack() as locks:
        fp = None
        if not args.check:
            for cm in commons:
                locks.enter_context(store_lock(Path(cm)))
            fp = fingerprint.judged([Path(cm) for cm in commons], [home])
        checkouts2, bare2, operator, edited = _walk_home(home, manifest)
        if (checkouts2, bare2) != (checkouts, bare):
            raise refuse(WtaCase.CHANGED_DURING_OP, str(home), "the home's git directories changed while the engine "
                         "took its locks: " + _few(sorted({str(x) for x in set(checkouts) ^ set(checkouts2)}
                                                         | {str(x) for x in set(bare) ^ set(bare2)})), home=str(home))
        if operator:
            findings.append(Finding(WtaCase.HOME_OPERATOR_FILE, str(home), _few(operator), {"home": str(home)}))
        if edited:
            findings.append(Finding(WtaCase.HOME_TREE_EDITED, str(home), _few(edited), {"home": str(home)}))
        located, bare_commons = _locate_all(checkouts2, bare2, findings)
        if not args.check and sorted({str(cm) for _, cm in located} | {str(cm) for cm in bare_commons}) != commons:
            raise refuse(WtaCase.CHANGED_DURING_OP, str(home), "a checkout in the home now belongs to another store",
                         home=str(home))
        _close_out_locked(args, report, home, manifest, findings, located, bare_commons, fp)


def _unaccounted(st: Store, c: Path, manifest: Manifest) -> list[Finding]:
    """A checkout in the home that no registration of its repository is at."""
    fill = st.remedy_fill(str(c))
    gd = git.run(["rev-parse", "--path-format=absolute", "--git-dir"], cwd=c)
    gitdir = norm(gd.out.strip()) if gd.code == 0 and gd.out.strip() else None
    holder = next((r for r in st.registrations if not r.main and gitdir is not None and norm(r.admin) == gitdir), None)
    out: list[Finding] = []
    if holder is not None and not holder.exists:
        out.append(Finding(WtaCase.WT_MOVED, str(c), f"a worktree registered at {holder.label} was moved here", fill))
    elif holder is not None:
        out.append(Finding(WtaCase.WT_UNACCOUNTED, str(c), f"a copy of the worktree registered at {holder.label}, "
                           "which still exists", fill))
    else:
        out.append(Finding(WtaCase.WT_UNACCOUNTED, str(c), f"its git dir is {gitdir or gd.err.strip()[:200]}, not "
                           f"{c}/.git, and no registration of {st.common} is at this directory (a "
                           "`--separate-git-dir` clone, or a submodule's git file)", fill))
    try:
        out += checkout_custody(c, manifest, store_label=str(st.common))
    except Stop as s:
        out += s.findings
    return out


def _close_out_trash_root(args: Any, home: Path, stores: dict[str, Store]) -> Path:
    if getattr(args, "trash_root", None):
        return Path(os.path.abspath(args.trash_root))
    for key in sorted(stores):
        st = stores[key]
        if not st.common.is_relative_to(home):
            root = trash.root_for(st.common, st.bare)
            if not (root == home or root.is_relative_to(home)):
                return root
    return home.parent / ".wta-trash"


def _close_out_locked(args: Any, report: Report, home: Path, manifest: Manifest, findings: list[Finding],
                      located: list[tuple[Path, Path]], bare_commons: list[Path],
                      fp: "fingerprint.Print | None" = None) -> None:
    offline = bool(getattr(args, "offline", False))
    # Group every checkout and store in the home by the store it belongs to.
    stores: dict[str, Store] = {}
    regs: dict[str, list[Registration]] = {}
    for c, common in located:
        st = stores.get(str(common)) or load(common)
        stores[str(common)] = st
        reg = st.registration_at(c)
        if reg is None:
            findings += _unaccounted(st, c, manifest)
            continue
        regs.setdefault(str(common), []).append(reg)
    for common in bare_commons:
        st = stores.get(str(common)) or load(common)
        stores[str(st.common)] = st
        regs.setdefault(str(st.common), [])
    plan: list[dict[str, Any]] = []
    for key, st in stores.items():
        if st.locks:
            findings += [Finding(WtaCase.STORE_BUSY, lk, "a git lock file is present", st.remedy_fill()) for lk in st.locks]
            continue
        inside = st.common.is_relative_to(home)
        mine = regs.get(key, [])
        homes_here = [h for h, rec in st.records.items() if rec.data is not None and rec.checkout is not None
                      and rec.checkout.is_relative_to(home)]
        homes_here += [h for h in ([args.home_id] if args.home_id else []) if h not in homes_here]
        bad_recs = [rec for rec in st.records.values() if rec.data is None]
        if bad_recs and (inside or not homes_here):
            findings += [Finding(WtaCase.REC_UNREADABLE, str(r.file), r.error, {"store": str(st.common)}) for r in bad_recs]
        for r in mine:
            findings += registration_custody(st, r)
            if r.exists and r.path is not None:
                findings += checkout_custody(r.path, manifest, store_label=str(st.common))
        if inside:
            outside = [r for r in st.registrations if r.path is None or not norm(r.path).is_relative_to(home)]
            if outside:
                findings.append(Finding(WtaCase.STORE_HAS_DEPENDENTS, str(st.common),
                                        "worktrees outside the home: " + ", ".join(r.label for r in outside),
                                        st.remedy_fill()))
            for r in st.registrations:
                if not r.exists and r not in outside:
                    findings.append(Finding(WtaCase.WT_MISSING, r.label, f"HEAD {r.head or 'unreadable'}",
                                            st.remedy_fill(r.label)))
            findings += commit_losses(st, {"(all)"}, doomed=[home], offline=offline)
            plan.append({"store": str(st.common), "action": "delete with the home"})
            continue
        dropped = {r.owner for r in mine}
        ns = sorted({n for h in homes_here for n in st.namespace_refs(h)})
        dropped |= {f"ref:{n}" for n in ns}
        users = ([r for r in st.registrations if r not in mine and not r.main]
                 or [h for h in st.records if h not in homes_here]
                 or [h for h in st.namespaces() if h not in homes_here])
        remove_store = st.managed and st.bare and not users
        if remove_store:
            dropped = {"(all)"}
        findings += commit_losses(st, dropped, doomed=[home] + ([st.common] if remove_store else []), offline=offline)
        plan.append({"store": str(st.common), "registrations": [r.label for r in mine], "refs": ns,
                     "homes": homes_here, "remove_store": remove_store, "_st": st, "_regs": mine})
    tr = trash.Trash(_close_out_trash_root(args, home, stores), "close-out", args.argv)
    if not args.check:
        victims = [home]
        for p in plan:
            if p.get("_st") is not None:
                victims += [r.admin for r in p["_regs"] if r.admin.is_dir()]
                if p["remove_store"]:
                    victims.append(p["_st"].common)
        findings += tr.check(victims)
    _stop_if_refused(findings)
    report.findings += findings
    public = [{k: v for k, v in p.items() if not k.startswith("_")} for p in plan]
    if args.check:
        report.result = {"home": str(home), "verdict": "safe", "removed": False, "plan": public, "offline": offline}
        return
    if fp is not None:
        fingerprint.still(fp, str(home), {"home": str(home)})
    for p in plan:
        st = p.get("_st")
        if st is None:
            continue
        with journal(st, "close-out", args.argv):
            if not p["remove_store"]:
                for n in p["refs"]:
                    tr.move_ref(st.common, n, st.refs[n])
            for r in p["_regs"]:
                if r.admin.is_dir():
                    tr.move_dir(r.admin, "registration")
            if not p["remove_store"]:
                for h in p["homes"]:
                    rf = st.wta_dir / "homes" / f"{h}.json"
                    if rf.exists():
                        tr.keep_file(rf, None)
                    drop_record(st, h)
        if p["remove_store"]:
            tr.move_dir(st.common, "store")
    tr.move_dir(home, "home")
    report.result = {"home": str(home), "verdict": "safe", "removed": True, "plan": public, "trash": tr.summary()}


def subprocess_chmod(p: Path) -> None:
    for dirpath, dirnames, _ in os.walk(p):
        for d in dirnames:
            try:
                os.chmod(Path(dirpath) / d, 0o755)
            except OSError:
                pass


def _few(items: list[str], n: int = 6) -> str:
    more = f" (+{len(items) - n} more)" if len(items) > n else ""
    return ", ".join(items[:n]) + more
