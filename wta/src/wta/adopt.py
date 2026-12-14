"""``wta adopt <dir>``: take an existing clone, or a copied unit, into the repo store as a
worktree AT THE SAME PATH, losing nothing (MRC-31).

Three shapes of directory, three paths:

  full clone    ``<dir>/.git`` is a directory with its own object store (WTA-ADOPT-FULL-CLONE).
  copied unit   no ``.git``; a provenance record (``--record`` installed JSON, or ``--source``
                with ``--commit``) names the source and commit (WTA-ADOPT-COPIED-UNIT). An
                orphaned ``.git`` file (its registration was pruned) is recovered this way too.
  worktree      ``<dir>/.git`` is a file pointing into the store: already adopted (finish what
                an interrupted adopt left), or moved (``git worktree repair``: the model's
                WtaAdopt re-registers a moved checkout).

The full clone runs read -> judge -> act like every verb (ops.py), and the act phase is
ordered so that every prefix loses nothing:

  1. read   the clone whole (store.load: every ref, HEAD, reflog, the stash; an unreadable
            ref is WTA-REF-UNREADABLE, an unreadable reflog WTA-GIT-QUERY-FAILED) and the store;
  2. judge  what a worktree cannot hold (linked worktrees of the clone, absorbed submodule
            git dirs, alternates, an in-progress git operation, git locks) and whose the
            store is (WTA-ADOPT-REMOTE-MISMATCH); any refusal stops here, nothing changed;
  3. act    under the store's lock and journal:
            a. copy every object the clone can reach from a ref, HEAD, a reflog entry or its
               index into the store (pack-objects --all --reflog --indexed-objects);
            b. name every carried commit in the store: refs/heads/<b> -> the home's
               refs/heads/home/<home-id>/<b>; tags as tags; any other ref, and the tips of
               commits only a reflog holds, under refs/heads/home/<home-id>/wta-adopted/;
               the stash entries appended to the store's one stash; reflogs copied beside them;
            c. VERIFY: every root of the clone is present and named in the store;
            d. build the worktree registration (HEAD, index, HEAD reflog, per-worktree refs,
               sparse-checkout and config.worktree) and swap ``<dir>/.git`` for a ``.git``
               file, after re-reading the clone to prove nothing changed under us;
            e. verify the worktree answers (same HEAD, git status runs), write the record;
            f. keep the old git dir aside in the store (config, hooks, info/...), dropping only
               its objects and only after proving every one of its roots is named in the store.

An interrupted adopt leaves the journal; re-running (the next mutating verb on the store does)
picks up from whatever step was reached: every step is create-or-equal.
"""

from __future__ import annotations

import json
import os
import re
import shutil
import time
from contextlib import ExitStack
from pathlib import Path
from typing import Any

from wta import git
from wta.cases import CaseClass, WtaCase
from wta.custody import _present, commit_losses, registration_custody
from wta.outcome import Finding, Report, Stop, refuse
from wta import trash
from wta.ops import _busy, creating_store, discard_created, finish_interrupted, journal, store_lock, store_path_for
from wta.store import NAMESPACE, OP_IN_PROGRESS, SHA, ZERO, Store, load, norm, write_record

ADOPTING = ".wta-adopting.git"  # the clone's git dir during the swap (inside <dir>, same filesystem)
KEPT = "adopted"  # <store>/wta/adopted/<home-id>-<stamp>: the clone's git dir, minus proven objects
PIN = "wta-adopted"  # refs/heads/home/<home-id>/wta-adopted/...: carried names that are not branches
PER_WORKTREE = ("refs/bisect/", "refs/worktree/", "refs/rewritten/")


# ---------------------------------------------------------------------- urls and stores


def norm_url(url: str | None) -> str:
    if not url:
        return ""
    u = url.strip()
    if u.startswith("git+"):
        u = u[4:]
    if u.startswith("file://"):
        u = u[len("file://"):]
    u = u.rstrip("/")
    if u.endswith(".git"):
        u = u[:-4]
    if u.startswith("/"):
        u = os.path.realpath(u)
        if u.endswith(".git"):
            u = u[:-4]
    return u


def _config(gitdir: Path, key: str) -> str | None:
    r = git.run(["config", "--file", str(gitdir / "config"), "--get", key])
    return r.out.strip() or None if r.code == 0 else None


def clone_url(gitdir: Path) -> str | None:
    url = _config(gitdir, "remote.origin.url")
    if url:
        return url
    r = git.run(["config", "--file", str(gitdir / "config"), "--get-regexp", r"^remote\..*\.url$"])
    urls = [ln.split(" ", 1)[1] for ln in r.out.splitlines() if " " in ln]
    return urls[0] if len(urls) == 1 else None


def store_url(st: Store) -> str | None:
    meta = st.wta_dir / "store.json"
    if meta.is_file():
        try:
            u = json.loads(meta.read_text()).get("url")
            if u:
                return str(u)
        except (OSError, ValueError):
            pass
    return _config(st.common, "remote.origin.url")


def _held(args: Any) -> ExitStack:
    held = getattr(args, "_held", None)
    if held is None:
        raise RuntimeError("adopt: no lock stack (do_adopt opens it)")
    return held


def _open_or_create(args: Any, url: str | None, *, need_fetch: bool, subject: str) -> tuple[Store, bool]:
    """The store a command names (--store, or --store-root with the clone's/--url's URL),
    created when missing. Refuses WTA-ADOPT-REMOTE-MISMATCH when its URL is another repository's."""
    from wta.ops import open_store
    want = args.url or url
    if args.url and url and norm_url(args.url) != norm_url(url):
        raise refuse(WtaCase.ADOPT_REMOTE_MISMATCH, subject, f"--url {args.url} but the directory's source is {url}",
                     checkout=subject)
    if args.store:
        spath = Path(args.store)
    elif args.store_root:
        if not want:
            raise refuse(WtaCase.USAGE_INVALID, "--url", "the directory names no remote; pass --url or --store")
        spath = store_path_for(args.store_root, want)
    else:
        raise refuse(WtaCase.USAGE_INVALID, "--store", "name --store, or --store-root (with --url when the clone has no remote)")
    created = False
    if not spath.exists():
        if not want:
            raise refuse(WtaCase.NOT_INSTALLED, str(spath), "no store here and no URL to create it from", store=str(spath))
        # MRC-45 (R2B-E4): created under its lock, which stays held until the adopt ends.
        created = _held(args).enter_context(creating_store(spath, want, need_fetch=need_fetch))
    st = open_store(str(spath))
    have = store_url(st)
    if want and have and norm_url(want) != norm_url(have):
        if created:
            discard_created(st.common)
        raise refuse(WtaCase.ADOPT_REMOTE_MISMATCH, subject, f"the directory's source is {want}; the store {st.common} "
                     f"holds {have}", checkout=subject, store=str(st.common))
    return st, created


# ---------------------------------------------------------------------- small file helpers


def _write(p: Path, text: str) -> None:
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_name(f".{p.name}.wta-tmp")
    tmp.write_text(text)
    os.replace(tmp, p)


def _read(p: Path) -> str | None:
    try:
        return p.read_text()
    except OSError:
        return None


def _log_shas(text: str | None) -> list[str]:
    out = []
    for line in (text or "").splitlines():
        parts = line.split(" ", 2)
        if len(parts) >= 2 and SHA.match(parts[1]) and not ZERO.match(parts[1]):
            out.append(parts[1])
    return out


def _peel_commit(st: Store, sha: str) -> str | None:
    r = git.run(["--git-dir", str(st.common), "rev-parse", "--verify", "-q", f"{sha}^{{commit}}"])
    return r.out.strip() if r.code == 0 and r.out.strip() else None


def _named_after(st: Store) -> list[str]:
    """Every sha the store names right now (refs, stash, HEADs), re-read from its files."""
    fresh = load(st.common)
    return sorted({r.sha for r in fresh.roots if r.named})


def _unnamed(st: Store, shas: list[str]) -> list[str]:
    """Those of ``shas`` (present in the store) that no name in the store reaches."""
    if not shas:
        return []
    named = _named_after(st)
    neg = [f"^{n}" for n in named]
    r = git.query(["--git-dir", str(st.common), "rev-list", "-n", "1", "--stdin"],
                  stdin="\n".join([*sorted(set(shas)), *neg]) + "\n", subject=str(st.common))
    if not r.out.strip():
        return []  # one query first: almost always everything is named
    out = []
    for s in sorted(set(shas)):
        r = git.query(["--git-dir", str(st.common), "rev-list", "-n", "1", "--stdin"],
                      stdin="\n".join([s, *(f"^{n}" for n in named)]) + "\n", subject=str(st.common))
        if r.out.strip():
            out.append(s)
    return out


# ---------------------------------------------------------------------- the verb


def do_adopt(args: Any, report: Report) -> None:
    outer = getattr(args, "_held", None)
    with ExitStack() as held:
        args._held = held
        try:
            _do_adopt(args, report)
        finally:
            args._held = outer


def _do_adopt(args: Any, report: Report) -> None:
    d = Path(args.dir)
    if not git.valid_ref_component(args.home_id):
        raise refuse(WtaCase.USAGE_INVALID, args.home_id, "a home id must be one valid ref component (no '/')")
    if not git.valid_ref_component(args.branch):
        raise refuse(WtaCase.USAGE_INVALID, args.branch, "a branch name must be one valid ref component")
    if not d.exists() or not d.is_dir():
        raise refuse(WtaCase.NOT_INSTALLED, str(d), "no directory at this path", checkout=str(d))
    d = norm(d)
    dotgit = d / ".git"
    aside = d / ADOPTING
    if aside.is_dir() and not (dotgit.exists() and dotgit.is_dir()):
        # An interrupted swap: the clone's git dir was set aside; finish (or undo) it.
        _resume_swap(args, report, d)
        return
    if os.path.lexists(aside):
        # MRC-45: a clone with a directory of the swap's name beside its .git (an operator's, or
        # a leftover): the swap cannot set .git aside there, and nothing in it is moved for it.
        raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"{aside} already exists beside .git; adopt sets the "
                     "clone's git dir aside under that name. Move it out of the way yourself, then re-run",
                     checkout=str(d))
    if dotgit.is_dir():
        _adopt_clone(args, report, d)
    elif dotgit.is_file():
        _adopt_worktree(args, report, d)
    else:
        _adopt_copied(args, report, d)


# ---------------------------------------------------------------------- a .git file


def _gitfile_target(dotgit: Path) -> Path | None:
    text = _read(dotgit) or ""
    first = text.splitlines()[0].strip() if text.strip() else ""
    if not first.startswith("gitdir:"):
        return None
    p = Path(first[len("gitdir:"):].strip())
    if not p.is_absolute():
        p = dotgit.parent / p
    return norm(p)


def _adopt_worktree(args: Any, report: Report, d: Path) -> None:
    dotgit = d / ".git"
    admin = _gitfile_target(dotgit)
    if admin is None:
        raise refuse(WtaCase.REPO_UNREADABLE, str(d), ".git is a file that names no git dir", checkout=str(d))
    if not admin.exists():
        if _has_provenance(args):
            _adopt_copied(args, report, d, orphan=_read(dotgit) or "")
            return
        raise refuse(WtaCase.WT_ORPHANED, str(d), f".git points at {admin}, which does not exist; pass the unit's "
                     "provenance (--record, or --source and --commit) to adopt its files afresh", checkout=str(d))
    if admin.parent.name != "worktrees":
        raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f".git points at {admin}, which is not a worktree "
                     "registration", checkout=str(d))
    common = norm(admin.parent.parent)
    if args.store or args.store_root:
        st, _ = _open_or_create(args, store_url(load(common)), need_fetch=False, subject=str(d))
    else:
        st = load(common)
    if st.common != common:
        raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"a worktree of {common}, not of the store {st.common}: adopt "
                     "or remove it through its own repository first", checkout=str(d), store=str(st.common))
    with store_lock(common):  # MRC-42 (E2): lock, then read
        finish_interrupted(st, report, args.replay)
        st = load(st.common)
        reg = st.registration_id(admin.name)
        if reg is None:
            raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"{admin} is not a registration git can read",
                         checkout=str(d), store=str(st.common))
        _busy(st, str(d))
        rec = st.records.get(args.home_id)
        if rec is not None and rec.data is None:
            raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
        moved_from = None
        if reg.path is None or norm(reg.path) != d:
            if reg.exists and reg.path is not None:
                raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"its registration {admin.name} belongs to "
                             f"{reg.path}, which still exists: this directory is a copy", checkout=str(d),
                             store=str(st.common))
            if reg.locked is not None:
                # MRC-45 (R2B-E7): a locked registration is not re-linked.
                raise refuse(WtaCase.WT_LOCKED, reg.label, f"locked: {reg.locked}; found at {d}",
                             store=str(st.common), checkout=str(d))
            moved_from = str(reg.path) if reg.path else None
            from wta.ops import relink
            with journal(st, "adopt", args.argv, undone_on_stop=True):
                relink(admin, d, f"re-register the worktree at {d}")
        with journal(st, "adopt", args.argv, undone_on_stop=True):
            _finish_worktree(st, args, d, admin, report)
    report.result.update({"store": str(st.common), "home_id": args.home_id, "checkout": str(d),
                          "adopted_from": "worktree", "re_registered_from": moved_from})


def _finish_worktree(st: Store, args: Any, d: Path, admin: Path, report: Report, *, copied: bool = False) -> None:
    """The last steps of any adopt, each create-or-equal: the index (a copied unit's is read
    from its commit), the record."""
    marker = admin / "wta-copied-unit"
    copied = copied or marker.exists()
    if copied and not (admin / "index").exists():
        git.query(["read-tree", "HEAD"], cwd=d, subject=str(d))
        git.run(["update-index", "-q", "--refresh"], cwd=d)
    marker.unlink(missing_ok=True)
    st = load(st.common)
    head = git.run(["rev-parse", "-q", "--verify", "HEAD"], cwd=d).out.strip() or None
    branch = (_read(admin / "HEAD") or "").strip()
    branch = branch[4:].strip() if branch.startswith("ref:") else None
    rec = st.records.get(args.home_id)
    if rec is None or rec.data is None or rec.checkout != d:
        others = [r for r in st.records.values() if r.data is not None and r.checkout == d and r.home_id != args.home_id]
        if not others:
            write_record(st, args.home_id, {"checkout": str(d), "branch": branch, "home": args.home or None,
                                            "base": head, "adopted": time.time(),
                                            "adopted_from": "copied-unit" if copied else "clone"})
    report.result.update({"branch": branch, "head": head})


# ---------------------------------------------------------------------- a full clone


def _judge_clone(c: Store, d: Path) -> list[Finding]:
    fill = {"checkout": str(d), "store": str(c.common)}
    out: list[Finding] = []
    for n, e in sorted(c.bad_refs.items()):
        out.append(Finding(WtaCase.REF_UNREADABLE, n, e, {**fill, "ref": n}))
    for f, e in sorted(c.bad_logs.items()):
        out.append(Finding(WtaCase.GIT_QUERY_FAILED, f, f"reflog unreadable: {e}", fill))
    deps = [r for r in c.registrations if not r.main]
    if deps:
        out.append(Finding(WtaCase.STORE_HAS_DEPENDENTS, str(c.common),
                           "worktrees of this clone: " + ", ".join(r.label for r in deps), fill))
    for lk in c.locks:
        out.append(Finding(WtaCase.STORE_BUSY, lk, "a git lock file is present", fill))
    for marker in OP_IN_PROGRESS:
        if (c.common / marker).exists():
            out.append(Finding(WtaCase.GIT_OP_IN_PROGRESS, str(d), f"{marker} is present", fill))
    modules = c.common / "modules"
    if modules.is_dir() and any(modules.iterdir()):
        out.append(Finding(WtaCase.ADOPT_CANNOT_CARRY, str(d), "absorbed submodule git dirs in .git/modules: "
                           + ", ".join(sorted(p.name for p in modules.iterdir())[:6]), fill))
    if (c.common / "objects" / "info" / "alternates").is_file():
        out.append(Finding(WtaCase.ADOPT_CANNOT_CARRY, str(d), "objects/info/alternates: the clone borrows objects "
                           "from another repository", fill))
    if (c.common / "commondir").exists():
        out.append(Finding(WtaCase.ADOPT_CANNOT_CARRY, str(d), ".git is itself a linked worktree's git dir", fill))
    return out


def _plan_names(c: Store, hid: str) -> tuple[dict[str, str], list[tuple[str, str]], dict[str, str]]:
    """(store ref -> sha) for branches; (store tag, sha) tags; (clone ref -> store ref) others,
    per-worktree refs excluded."""
    heads: dict[str, str] = {}
    tags: list[tuple[str, str]] = []
    others: dict[str, str] = {}
    pre = f"{NAMESPACE}{hid}/"
    for name, sha in sorted(c.refs.items()):
        if name == "refs/stash" or name.startswith(PER_WORKTREE):
            continue
        if name.startswith("refs/heads/"):
            heads[pre + name[len("refs/heads/"):]] = sha
        elif name.startswith("refs/tags/"):
            tags.append((name, sha))
        else:
            others[name] = pre + PIN + "/" + name[len("refs/"):]
    return heads, tags, others


def _clone_signature(c: Store) -> str:
    """What could change under us: every ref, HEAD and log, read again from the files."""
    import hashlib
    h = hashlib.sha256()
    for name, sha in sorted(c.refs.items()):
        h.update(f"{name} {sha}\n".encode())
    for name, target in sorted(c.symrefs.items()):
        h.update(f"{name} -> {target}\n".encode())
    h.update((_read(c.common / "HEAD") or "").encode())
    for top in (c.common / "logs",):
        for dirpath, _, files in sorted(os.walk(top)):
            for f in sorted(files):
                h.update(f.encode())
                h.update((_read(Path(dirpath) / f) or "").encode())
    try:
        h.update(str((c.common / "index").stat().st_mtime_ns).encode())
    except OSError:
        pass
    return h.hexdigest()


def _adopt_clone(args: Any, report: Report, d: Path) -> None:
    gitdir = d / ".git"
    c = load(gitdir)
    findings = _judge_clone(c, d)
    url = clone_url(gitdir)
    st, created = _open_or_create(args, url, need_fetch=False, subject=str(d))
    if st.common == c.common:
        findings.append(Finding(WtaCase.ADOPT_CANNOT_CARRY, str(d), "this directory is the store's own checkout",
                                {"checkout": str(d), "store": str(st.common)}))
    try:
        _stop_findings(findings)
    except Stop:
        if created:
            discard_created(st.common)
        raise
    hid = args.home_id
    with store_lock(st.common):  # MRC-42 (E2): lock, then read
        if _finished_by_replay(st, report, args, d):
            return
        st = load(st.common)
        _busy(st, str(d))
        rec = st.records.get(hid)
        if rec is not None and rec.data is None:
            raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
        if rec is not None and rec.checkout is not None and rec.checkout != d:
            raise refuse(WtaCase.WT_BRANCH_CHECKED_OUT, str(rec.checkout), f"home {hid} already holds this repository "
                         f"at {rec.checkout}", store=str(st.common), checkout=str(rec.checkout))
        _judge_existing_registration(st, d)
        heads, tags, others = _plan_names(c, hid)
        existing = {n: s for n, s in st.refs.items() if n.startswith(f"{NAMESPACE}{hid}/")}
        clash = sorted(n for n in existing if not n.startswith(f"{NAMESPACE}{hid}/{PIN}/")
                       and heads.get(n) != existing[n])
        if clash:
            raise refuse(WtaCase.WT_BRANCH_CHECKED_OUT, hid, f"home {hid} already has refs in this store: "
                         + ", ".join(clash[:5]), store=str(st.common), checkout=str(d))
        with journal(st, "adopt", args.argv, undone_on_stop=True):
            _carry_clone(st, c, d, args, report, heads, tags, others)
    report.add(WtaCase.ADOPT_FULL_CLONE, str(d), f"carried {len(heads)} branch(es), {len(tags)} tag(s) into "
               f"{st.common}", checkout=str(d), store=str(st.common))


def _finished_by_replay(st: Store, report: Report, args: Any, d: Path) -> bool:
    """Finish an interrupted operation on the store first; when that was (or touched) this very
    adopt, the directory is no longer what was read: decide again from scratch."""
    shape = ((d / ".git").is_dir(), (d / ".git").is_file(), (d / ADOPTING).exists())
    finish_interrupted(st, report, args.replay)
    if ((d / ".git").is_dir(), (d / ".git").is_file(), (d / ADOPTING).exists()) != shape:
        do_adopt(args, report)
        return True
    return False


def _stop_findings(findings: list[Finding]) -> None:
    if any(f.case.case_class in (CaseClass.REFUSAL, CaseClass.ERROR) for f in findings):
        raise Stop(findings)


def _judge_existing_registration(st: Store, d: Path) -> None:
    """MRC-42 (E3): a registration already recorded for this directory (an earlier worktree
    whose directory was deleted and re-cloned, or an interrupted adopt's half-built one) is
    removed by the act phase, so it is judged first exactly as `remove` judges a registration
    it drops: its lock, and every commit only its HEAD, HEAD reflog or per-worktree refs hold."""
    stale = _existing_admin(st, d)
    if stale is None:
        return
    reg = st.registration_id(stale.name)
    if reg is None:
        raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"{stale} claims this directory but is not a registration "
                     "git can read", checkout=str(d), store=str(st.common))
    findings = registration_custody(st, reg) + commit_losses(st, {reg.owner}, label=str(d))
    _stop_findings(findings)


class _Undo:
    """The rollback of an adopt's act phase: run in reverse on a failed step."""

    def __init__(self) -> None:
        self.steps: list[tuple[str, Any]] = []

    def add(self, what: str, fn: Any) -> None:
        self.steps.append((what, fn))

    def run(self) -> None:
        for _, fn in reversed(self.steps):
            try:
                fn()
            except Exception:  # noqa: BLE001 - a rollback runs every step it can
                pass
        self.steps.clear()


def _fail(undo: _Undo, what: str, detail: str) -> Stop:
    undo.run()
    return refuse(WtaCase.OP_STEP_FAILED, what, detail)


def _carry_clone(st: Store, c: Store, d: Path, args: Any, report: Report, heads: dict[str, str],
                 tags: list[tuple[str, str]], others: dict[str, str]) -> None:
    undo = _Undo()
    try:
        _carry_clone_steps(st, c, d, args, report, heads, tags, others, undo)
    except Stop:
        # MRC-42 (E6): a query that fails mid-act refuses -- after the rollback, like a failed step.
        undo.run()
        raise


def _carry_clone_steps(st: Store, c: Store, d: Path, args: Any, report: Report, heads: dict[str, str],
                       tags: list[tuple[str, str]], others: dict[str, str], undo: "_Undo") -> None:
    hid = args.home_id
    common = str(st.common)
    # a. objects: everything the clone reaches from a ref, HEAD, a reflog entry or its index.
    _import_objects(c, st, d)
    roots = sorted({r.sha for r in c.roots})
    missing = sorted(set(roots) - _present(st, set(roots)))
    if missing:
        raise refuse(WtaCase.OP_STEP_FAILED, f"copy objects into {common}",
                     f"{len(missing)} object(s) did not arrive, first {missing[0][:12]}")
    if (c.common / "shallow").is_file():
        r = git.run(["--git-dir", common, "rev-list", "--objects", "--stdin"], stdin="\n".join(roots) + "\n")
        if r.code != 0:
            raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), "a shallow clone whose history the store cannot "
                         f"complete: {r.err.strip()[:200]}", checkout=str(d), store=common)
    # b. names.
    created: list[tuple[str, str]] = []

    def create(ref: str, sha: str) -> None:
        cur = load(st.common).refs.get(ref)
        if cur == sha:
            return
        if cur is not None:
            raise _fail(undo, f"create {ref}", f"{ref} already holds {cur[:12]}")
        r = git.effect(["--git-dir", common, "update-ref", "-m", f"wta adopt: {d}", ref, sha, ""])
        if r.code != 0:
            raise _fail(undo, f"create {ref}", r.err.strip()[:400])
        created.append((ref, sha))
        undo.add(f"delete {ref}", lambda ref=ref, sha=sha: git.effect(["--git-dir", common, "update-ref", "-d", ref, sha]))

    for ref, sha in heads.items():
        create(ref, sha)
    tag_names: dict[str, str] = {}
    for name, sha in tags:
        cur = st.refs.get(name)
        target = name if cur in (None, sha) else f"refs/tags/home/{hid}/{name[len('refs/tags/'):]}"
        create(target, sha)
        tag_names[name] = target
    other_names: dict[str, str] = {}
    for name, target in others.items():
        sha = c.refs[name]
        if not _unnamed(st, [sha]):
            continue  # the store already names it (a remote-tracking ref the store has too)
        peeled = _peel_commit(st, sha)
        if peeled != sha:
            target = f"refs/tags/home/{hid}/{PIN}/{name[len('refs/'):]}"
        create(target, sha)
        other_names[name] = target
    # the HEAD: detached commits are named by the worktree HEAD; pinned too, until it exists.
    head_text = (_read(c.common / "HEAD") or "").strip()
    head_ref = head_text[4:].strip() if head_text.startswith("ref:") else None
    if head_ref is None and SHA.match(head_text) and _unnamed(st, [head_text]):
        create(f"{NAMESPACE}{hid}/{PIN}/HEAD", head_text)
    # the stash: appended to the store's one stash, its reflog with it.
    _carry_stash(st, c, undo)
    # reflogs: copied beside the names they belong to; commits only a reflog holds get a name.
    for src, dst in [*[(f"refs/heads/{n[len(NAMESPACE) + len(hid) + 1:]}", n) for n in heads],
                     *tag_names.items(), *other_names.items()]:
        log = _read(c.common / "logs" / src)
        dst_log = st.common / "logs" / dst
        if log is not None and _read(dst_log) != log:
            prev = _read(dst_log)
            _write(dst_log, log)
            undo.add(f"restore log {dst}", lambda p=dst_log, t=prev: (_write(p, t) if t is not None else p.unlink(missing_ok=True)))
    reflog_only = sorted({r.sha for r in c.roots if r.kind == "reflog"})
    pins = _unnamed(st, reflog_only)
    if pins:
        r = git.query(["--git-dir", common, "merge-base", "--independent", *pins], subject=common)
        for sha in r.out.split():
            create(f"{NAMESPACE}{hid}/{PIN}/reflog/{sha[:12]}", sha)
    # c. verify: every root of the clone is present and named in the store.
    lost = _unnamed(st, roots)
    if lost:
        raise _fail(undo, f"name the clone's commits in {common}", f"{len(lost)} commit(s) the clone holds are not "
                    f"named in the store, first {lost[0][:12]}")
    # d. the registration, then the swap.
    target_head = (f"ref: {NAMESPACE}{hid}/{head_ref[len('refs/heads/'):]}"
                   if head_ref and head_ref.startswith("refs/heads/") else head_text)
    admin = _make_admin(st, c, d, target_head, undo)
    again = load(c.common)
    if _clone_signature(again) != _clone_signature(c):
        undo.run()
        raise refuse(WtaCase.STORE_BUSY, str(d), "the clone changed while it was being adopted; nothing was moved",
                     checkout=str(d), store=common)
    _swap(st, c, d, admin, undo)
    # e. the worktree answers, with the HEAD the clone had.
    before = git.run(["--git-dir", str(d / ADOPTING), "rev-parse", "-q", "--verify", "HEAD"]).out.strip()
    after = git.run(["rev-parse", "-q", "--verify", "HEAD"], cwd=d)
    status = git.run(["status", "--porcelain", "-z"], cwd=d)
    if after.out.strip() != before or status.code != 0:
        raise _fail(undo, f"verify the worktree at {d}", f"HEAD {after.out.strip()[:12] or 'unborn'} (was "
                    f"{before[:12] or 'unborn'}); git status exited {status.code}: {status.err.strip()[:200]}")
    if (admin / "config.worktree").exists():
        report.add(WtaCase.WT_PER_WORKTREE_CONFIG, str(d), (admin / "config.worktree").read_text()[:300],
                   checkout=str(d))
    if (admin / "info" / "sparse-checkout").exists():
        report.add(WtaCase.WT_SPARSE, str(d), "sparse-checkout patterns carried into the worktree", checkout=str(d))
    _finish_worktree(st, args, d, admin, report)
    kept = _keep_aside(st, d, hid)
    report.result.update({"store": common, "home_id": hid, "checkout": str(d), "adopted_from": "full-clone",
                          "refs": {**heads, **{tag_names[n]: s for n, s in tags}},
                          "other_refs": other_names, "reflog_pins": [r for r, _ in created if f"/{PIN}/reflog/" in r],
                          "stash_entries": len(_log_shas(_read(c.common / "logs" / "refs" / "stash"))),
                          "kept_gitdir": str(kept) if kept else None})


def _import_objects(c: Store, st: Store, d: Path) -> None:
    import subprocess
    env = git._env()
    p1 = subprocess.Popen(["git", "--git-dir", str(c.common), "pack-objects", "--revs", "--all", "--reflog",
                           "--indexed-objects", "--stdout", "-q"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, env=env)
    p2 = subprocess.run(["git", "--git-dir", str(st.common), "index-pack", "--stdin", "--fix-thin"],
                        stdin=p1.stdout, capture_output=True, env=env)
    p1.stdout.close()
    err1 = p1.stderr.read().decode(errors="replace")
    p1.wait()
    if p1.returncode != 0:
        raise refuse(WtaCase.GIT_QUERY_FAILED, str(d), f"pack-objects exited {p1.returncode}: {err1.strip()[:400]}",
                     checkout=str(d))
    if p2.returncode != 0:
        raise refuse(WtaCase.OP_STEP_FAILED, f"copy objects into {st.common}",
                     f"index-pack exited {p2.returncode}: {p2.stderr.decode(errors='replace').strip()[:400]}")


def _carry_stash(st: Store, c: Store, undo: _Undo) -> None:
    sha = c.refs.get("refs/stash")
    if not sha:
        return
    clog = _read(c.common / "logs" / "refs" / "stash")
    lines = [ln for ln in (clog or "").splitlines() if ln.strip()]
    if not lines:
        lines = [f"{'0' * 40} {sha} wta <wta@localhost> {int(time.time())} +0000\tWIP (carried by wta adopt)"]
    log_p = st.common / "logs" / "refs" / "stash"
    ref_p = st.common / "refs" / "stash"
    prev_log, prev_ref = _read(log_p), _read(ref_p)
    have = set(_log_shas(prev_log))
    add = [ln for ln in lines if ln.split(" ", 2)[1] not in have]
    if not add:
        return
    current = load(st.common).refs.get("refs/stash")

    def restore() -> None:
        if prev_log is None:
            log_p.unlink(missing_ok=True)
        else:
            _write(log_p, prev_log)
        if prev_ref is None:
            ref_p.unlink(missing_ok=True)
        else:
            _write(ref_p, prev_ref)

    undo.add("restore the store's stash", restore)
    body = (prev_log or "")
    if body and not body.endswith("\n"):
        body += "\n"
    if current and not prev_log:
        body = f"{'0' * 40} {current} wta <wta@localhost> {int(time.time())} +0000\tWIP (the store's stash)\n"
    _write(log_p, body + "\n".join(add) + "\n")
    _write(ref_p, add[-1].split(" ", 2)[1] + "\n")


def _admin_id(st: Store, d: Path) -> str:
    base = re.sub(r"[^A-Za-z0-9._-]", "-", d.name) or "wt"
    wroot = st.common / "worktrees"
    cand, n = base, 1
    while (wroot / cand).exists():
        n += 1
        cand = f"{base}{n}"
    return cand


def _existing_admin(st: Store, d: Path) -> Path | None:
    wroot = st.common / "worktrees"
    if not wroot.is_dir():
        return None
    for a in sorted(wroot.iterdir()):
        g = (_read(a / "gitdir") or "").strip()
        if g and norm(g) == norm(d / ".git"):
            return a
    return None


def _trash_admin(st: Store, admin: Path, undo: "_Undo | None" = None, argv: list[str] | None = None) -> None:
    tr = trash.Trash(trash.root_for(st.common, st.bare, st.managed), "adopt", argv or [], stores=[st.common])
    found = tr.check([admin])
    if found:
        raise Stop(found)
    dest = tr.move_dir(admin, "registration")
    if undo is not None:
        undo.add(f"put {admin} back", lambda: os.rename(dest, admin) if not admin.exists() else None)


def _make_admin(st: Store, c: Store, d: Path, head: str, undo: _Undo) -> Path:
    stale = _existing_admin(st, d)
    if stale is not None:
        # ANY registration already recorded at this directory: an interrupted adopt's half-built
        # one, or an earlier worktree whose directory was deleted and re-cloned. The judge phase
        # (_judge_existing_registration, under the same lock) proved dropping it loses nothing;
        # it goes to the trash all the same (MRC-45).
        _trash_admin(st, stale, undo)
    admin = st.common / "worktrees" / _admin_id(st, d)
    admin.mkdir(parents=True)
    undo.add(f"remove {admin}", lambda: shutil.rmtree(admin, ignore_errors=True))
    _write(admin / "gitdir", str(d / ".git") + "\n")
    _write(admin / "commondir", "../..\n")
    _write(admin / "HEAD", head + "\n")
    for f in ("index", "ORIG_HEAD", "logs/HEAD", "info/sparse-checkout", "config.worktree"):
        src = c.common / f
        if src.is_file():
            (admin / f).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, admin / f)
    for name, sha in c.refs.items():
        if name.startswith(PER_WORKTREE):
            _write(admin / name, sha + "\n")
            log = _read(c.common / "logs" / name)
            if log is not None:
                _write(admin / "logs" / name, log)
    sparse = _config(c.common, "core.sparseCheckout")
    if sparse == "true" or (admin / "config.worktree").exists():
        if _config(st.common, "extensions.worktreeConfig") != "true":
            git.effect(["config", "--file", str(st.common / "config"), "extensions.worktreeConfig", "true"])
            undo.add("unset extensions.worktreeConfig",
                     lambda: git.effect(["config", "--file", str(st.common / "config"), "--unset",
                                         "extensions.worktreeConfig"]))
        if st.bare:
            # With worktreeConfig a store's core.bare=true would reach this worktree too (git
            # worktree add writes the same override).
            git.effect(["config", "--file", str(admin / "config.worktree"), "core.bare", "false"])
        if sparse == "true":
            git.effect(["config", "--file", str(admin / "config.worktree"), "core.sparseCheckout", "true"])
            cone = _config(c.common, "core.sparseCheckoutCone")
            if cone:
                git.effect(["config", "--file", str(admin / "config.worktree"), "core.sparseCheckoutCone", cone])
    return admin


def _swap(st: Store, c: Store, d: Path, admin: Path, undo: _Undo) -> None:
    dotgit = d / ".git"
    aside = d / ADOPTING
    os.rename(dotgit, aside)
    undo.add("put the clone's git dir back", lambda: (dotgit.unlink(missing_ok=True) if dotgit.is_file() else None,
                                                      os.rename(aside, dotgit)))
    try:
        _write(dotgit, f"gitdir: {admin}\n")
    except OSError as exc:
        raise _fail(undo, f"write {dotgit}", str(exc))


def _keep_aside(st: Store, d: Path, hid: str) -> Path | None:
    """Move the old git dir out of the working tree into the store, and drop its objects only
    when every root it holds is proven named in the store."""
    aside = d / ADOPTING
    if not aside.is_dir():
        return None
    old = load(aside)
    roots = sorted({r.sha for r in old.roots})
    proven = not old.bad_refs and not old.bad_logs and not (set(roots) - _present(st, set(roots))) \
        and not _unnamed(st, roots)
    dest = st.wta_dir / KEPT / f"{hid}-{time.strftime('%Y%m%dT%H%M%S')}-{os.getpid()}.gitdir"
    dest.parent.mkdir(parents=True, exist_ok=True)
    if proven:
        shutil.rmtree(aside / "objects", ignore_errors=True)
        (aside / "index").unlink(missing_ok=True)
    shutil.move(str(aside), str(dest))
    return dest


def _resume_swap(args: Any, report: Report, d: Path) -> None:
    """``<dir>/.wta-adopting.git`` is there: an adopt stopped mid-swap. If the .git file is in
    place and answers, finish it; otherwise put the clone's git dir back and adopt again."""
    dotgit = d / ".git"
    aside = d / ADOPTING
    # MRC-45 (R2B-E5): a stray directory of that name that is not a git dir is not an
    # interrupted adopt: nothing is finished, moved or dropped for it.
    if not ((aside / "HEAD").is_file() and (aside / "objects").is_dir()):
        raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"{aside} is not a git directory an interrupted adopt set "
                     "aside; move it out of the way yourself, then re-run", checkout=str(d))
    admin = _gitfile_target(dotgit) if dotgit.is_file() else None
    if admin is not None and admin.is_dir() and git.run(["rev-parse", "--git-dir"], cwd=d).code == 0:
        common = norm(admin.parent.parent)
        # MRC-47 (step-2c review): the store is read AFTER its lock is taken, as every verb does.
        with store_lock(common):
            st = load(common)
            _resume_swap_finish(st, args, report, d, aside, admin)
        return
    _resume_swap_undo(args, report, d, aside, dotgit, admin)


def _resume_swap_finish(st: Store, args: Any, report: Report, d: Path, aside: Path, admin: Path) -> None:
    with journal(st, "adopt", args.argv, undone_on_stop=True):
        old = load(aside)
        missing = _unnamed(st, sorted({r.sha for r in old.roots}))
        if missing:
            raise refuse(WtaCase.OP_STEP_FAILED, str(d), f"{len(missing)} commit(s) of the old git dir are not "
                         f"named in the store; it is left at {aside}", checkout=str(d))
        _finish_worktree(st, args, d, admin, report)
        kept = _keep_aside(st, d, args.home_id)
    report.add(WtaCase.OP_INTERRUPTED, str(d), "finished an adopt that stopped mid-swap")
    report.result.update({"store": str(st.common), "home_id": args.home_id, "checkout": str(d),
                          "adopted_from": "full-clone", "kept_gitdir": str(kept) if kept else None})


def _resume_swap_undo(args: Any, report: Report, d: Path, aside: Path, dotgit: Path, admin: Path | None) -> None:
    # MRC-45 (R2B-E5): putting the clone's git dir back drops the registration the .git file
    # names. Nothing is dropped before the store's lock is held and the registration is judged
    # like any `remove` judges one.
    with ExitStack() as held:
        if admin is not None and admin.is_dir() and admin.parent.name == "worktrees":
            common = norm(admin.parent.parent)
            held.enter_context(store_lock(common))
            st = load(common)
            _busy(st, str(d))
            reg = st.registration_id(admin.name)
            if reg is None:
                raise refuse(WtaCase.ADOPT_CANNOT_CARRY, str(d), f"{admin} is not a registration git can read",
                             checkout=str(d), store=str(st.common))
            findings = registration_custody(st, reg) + commit_losses(st, {reg.owner}, label=str(d), doomed=[admin])
            _stop_findings(findings)
            with journal(st, "adopt", args.argv, undone_on_stop=True):
                _trash_admin(st, admin, argv=args.argv)
                if dotgit.is_file():
                    dotgit.unlink()
                os.rename(aside, dotgit)
        else:
            if dotgit.is_file():
                dotgit.unlink()
            os.rename(aside, dotgit)
    report.add(WtaCase.OP_INTERRUPTED, str(d), "put back the clone's git dir an interrupted adopt set aside")
    _adopt_clone(args, report, d)


# ---------------------------------------------------------------------- a copied unit


def _has_provenance(args: Any) -> bool:
    return bool(args.record or (args.source and args.commit))


def provenance(args: Any, d: Path) -> tuple[str, str]:
    if args.source and args.commit:
        return args.source, args.commit
    if args.record:
        p = Path(args.record)
        try:
            doc = json.loads(p.read_text())
        except (OSError, ValueError) as exc:
            raise refuse(WtaCase.ADOPT_NO_PROVENANCE, str(d), f"the record {p} cannot be read: {exc}", checkout=str(d))
        if not isinstance(doc, dict):
            raise refuse(WtaCase.ADOPT_NO_PROVENANCE, str(d), f"the record {p} is not an object", checkout=str(d))
        src = args.source or next((doc.get(k) for k in ("origin", "url", "source", "gitUrl") if doc.get(k)), None)
        commit = args.commit or next((doc.get(k) for k in ("gitHash", "commit", "git_hash", "sha") if doc.get(k)), None)
        if isinstance(src, str) and isinstance(commit, str) and src and commit:
            return src, commit
        raise refuse(WtaCase.ADOPT_NO_PROVENANCE, str(d), f"the record {p} names no source and commit "
                     "(origin/url and gitHash/commit)", checkout=str(d))
    raise refuse(WtaCase.ADOPT_NO_PROVENANCE, str(d), "no .git and no provenance: pass --record <installed json>, "
                 "or --source <url> --commit <sha>", checkout=str(d))


def _adopt_copied(args: Any, report: Report, d: Path, orphan: str | None = None) -> None:
    src, commit = provenance(args, d)
    st, created = _open_or_create(args, src, need_fetch=False, subject=str(d))
    hid = args.home_id
    branch = f"{NAMESPACE}{hid}/{args.branch}"
    with store_lock(st.common):  # MRC-42 (E2): lock, then read
        if _finished_by_replay(st, report, args, d):
            return
        st = load(st.common)
        _busy(st, str(d))
        rec = st.records.get(hid)
        if rec is not None and rec.data is None:
            raise refuse(WtaCase.REC_UNREADABLE, str(rec.file), rec.error, store=str(st.common))
        if rec is not None and rec.checkout is not None and rec.checkout != d:
            raise refuse(WtaCase.WT_BRANCH_CHECKED_OUT, str(rec.checkout), f"home {hid} already holds this repository "
                         f"at {rec.checkout}", store=str(st.common), checkout=str(rec.checkout))
        sha = _peel_commit(st, commit)
        if sha is None:
            git.effect(["--git-dir", str(st.common), "fetch", "-q", "origin"])
            if SHA.match(commit):
                git.effect(["--git-dir", str(st.common), "fetch", "-q", "origin", commit])
            sha = _peel_commit(st, commit)
        if sha is None:
            if created:
                discard_created(st.common)
            raise refuse(WtaCase.ADOPT_COMMIT_UNKNOWN, str(d), f"{commit} is not in the store and `git fetch origin` "
                         f"({src}) did not bring it", checkout=str(d), store=str(st.common))
        cur = st.refs.get(branch)
        if cur is not None and cur != sha:
            raise refuse(WtaCase.WT_BRANCH_CHECKED_OUT, branch, f"{branch} already holds {cur[:12]}, not {sha[:12]}",
                         store=str(st.common), checkout=str(d))
        holder = next((r for r in st.registrations if r.branch == branch and (r.path is None or norm(r.path) != d)), None)
        if holder is not None:
            raise refuse(WtaCase.WT_BRANCH_CHECKED_OUT, holder.label, f"{branch} is checked out at {holder.label}",
                         store=str(st.common), checkout=holder.label)
        if not (d / ".git").is_file():
            _judge_existing_registration(st, d)
        undo = _Undo()
        with journal(st, "adopt", args.argv, undone_on_stop=True):
            try:
                if cur is None:
                    from wta.ops import _step
                    _step(["--git-dir", str(st.common), "update-ref", "-m", f"wta adopt: {d}", branch, sha, ""],
                          None, f"create {branch}")
                    undo.add(f"delete {branch}", lambda: git.effect(["--git-dir", str(st.common), "update-ref", "-d",
                                                                     branch, sha]))
                stale = _existing_admin(st, d)
                if stale is not None and not (d / ".git").is_file():
                    _trash_admin(st, stale, undo)  # judged above (_judge_existing_registration), under this lock
                admin = st.common / "worktrees" / _admin_id(st, d)
                admin.mkdir(parents=True)
                undo.add(f"remove {admin}", lambda: shutil.rmtree(admin, ignore_errors=True))
                _write(admin / "gitdir", str(d / ".git") + "\n")
                _write(admin / "commondir", "../..\n")
                _write(admin / "HEAD", f"ref: {branch}\n")
                _write(admin / "wta-copied-unit", f"{src} {sha}\n")
                dotgit = d / ".git"
                old = _read(dotgit) if dotgit.is_file() else None
                try:
                    _write(dotgit, f"gitdir: {admin}\n")
                except OSError as exc:
                    raise _fail(undo, f"write {dotgit}", str(exc))
                undo.add(f"restore {dotgit}", lambda: (_write(dotgit, old) if old is not None else dotgit.unlink(missing_ok=True)))
                r = git.run(["read-tree", branch], cwd=d)
                if r.code != 0:
                    raise _fail(undo, f"read {branch} into the index", r.err.strip()[:400])
                git.run(["update-index", "-q", "--refresh"], cwd=d)
                _finish_worktree(st, args, d, admin, report, copied=True)
            except Stop:
                undo.run()  # MRC-42 (E6): a failed query rolls back like a failed step
                raise
    report.add(WtaCase.ADOPT_COPIED_UNIT, str(d), f"a worktree at {sha[:12]} ({src}); the directory's files kept as "
               "they were", checkout=str(d), store=str(st.common))
    report.result.update({"store": str(st.common), "home_id": hid, "checkout": str(d), "adopted_from": "copied-unit",
                          "commit": sha, "replaced_orphan_gitfile": orphan})
