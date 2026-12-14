"""Custody: what an operation would lose, decided before it changes anything.

Commits (the MRC-27 model's NoSilentLoss, specs/program_model/WorktreeEngine.tla):

  named  reachable from a ref, a stash entry or a worktree HEAD; a remote-tracking ref is a
         ref like any other (MRC-42, E4: it is a file anyone can write);
  published  reachable from a commit a remote advertises when the operation decides
         (``git ls-remote``; confirmed_published) -- held whether or not this store survives;
  held   named, or reachable from a reflog entry (git keeps it until the reflog expires).

An operation is the set of root *owners* it drops (store.Root.owner). It loses a commit when
the commit is named before and not named after, or held before and not held after -- so
moving a named commit to reflog-only is a loss too (MAN3-4's shape). Each dropped root that
carries lost commits names its case: a stash entry WTA-WORK-STASH, a detached HEAD
WTA-WORK-DETACHED-COMMITS, a branch or tag WTA-WORK-UNPUSHED-BRANCH, a reflog entry
WTA-WORK-REFLOG-ONLY (CaseFor in the model).

A ref the operation would drop and cannot read refuses WTA-REF-UNREADABLE; a reflog it cannot
read, or a git query that fails, WTA-GIT-QUERY-FAILED. Absence is never inferred from a
failed read.

Files: a checkout the operation deletes is read with git status (untracked, ignored,
modified, staged), ls-files -v (skip-worktree / assume-unchanged entries compared byte for
byte), its submodules and nested repositories, and its in-progress git operation. A file
the engine may treat as regenerable is one a manifest (``wta manifest``) lists with the same
digest; anything else that would go is an operator file.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
from typing import Any
from dataclasses import dataclass, field
from pathlib import Path

from wta import git
from wta.cases import WtaCase
from wta.outcome import Finding, Stop, refuse
from wta.store import OP_IN_PROGRESS, SHA, Registration, Root, Store, norm

ROOT_CASE = {
    "stash": WtaCase.WORK_STASH,
    "head": WtaCase.WORK_DETACHED_COMMITS,
    "ref": WtaCase.WORK_UNPUSHED_BRANCH,
    "reflog": WtaCase.WORK_REFLOG_ONLY,
}


# ---------------------------------------------------------------------- manifests


@dataclass
class Manifest:
    """Files a declared build or install wrote: absolute path -> digest."""

    files: dict[str, str] = field(default_factory=dict)

    @classmethod
    def load(cls, path: str | None) -> "Manifest":
        if not path:
            return cls()
        try:
            doc = json.loads(Path(path).read_text())
            root = Path(doc["root"])
            files = {str(norm(root / rel)): digest for rel, digest in doc["files"].items()}
        except (OSError, ValueError, KeyError, TypeError) as exc:
            raise refuse(WtaCase.REC_UNREADABLE, str(path), f"manifest cannot be read: {exc}")
        return cls(files)

    def regenerable(self, p: Path) -> bool:
        want = self.files.get(str(norm(p)))
        return want is not None and want == digest(p)

    def listed(self, p: Path) -> bool:
        return str(norm(p)) in self.files


def digest(p: Path) -> str | None:
    try:
        if p.is_symlink():
            return "symlink:" + os.readlink(p)
        h = hashlib.sha256()
        with p.open("rb") as fh:
            for chunk in iter(lambda: fh.read(1 << 16), b""):
                h.update(chunk)
        return "sha256:" + h.hexdigest()
    except OSError:
        return None


def build_manifest(root: Path, skip_git: bool = True) -> dict:
    root = norm(root)
    files: dict[str, str] = {}
    for dirpath, dirnames, filenames in os.walk(root):
        if skip_git:
            dirnames[:] = [d for d in dirnames if d != ".git"]
        for f in filenames:
            p = Path(dirpath) / f
            if skip_git and f == ".git":
                continue
            d = digest(p)
            if d:
                files[str(p.relative_to(root))] = d
        for d in list(dirnames):
            p = Path(dirpath) / d
            if p.is_symlink():
                files[str(p.relative_to(root))] = "symlink:" + os.readlink(p)
    return {"schema": 1, "root": str(root), "files": dict(sorted(files.items()))}


# ---------------------------------------------------------------------- commits


def _present(store: Store, shas: set[str]) -> set[str]:
    if not shas:
        return set()
    r = git.query(["--git-dir", str(store.common), "cat-file", "--batch-check"], stdin="\n".join(sorted(shas)) + "\n",
                  subject=str(store.common))
    present = set()
    for line in r.out.splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[1] != "missing":
            present.add(parts[0])
    return present


def _rev_list(store: Store, include: list[str], exclude: list[str]) -> list[str]:
    if not include:
        return []
    stdin = "\n".join([*include, *(f"^{s}" for s in exclude)]) + "\n"
    r = git.query(["--git-dir", str(store.common), "rev-list", "--stdin"], stdin=stdin, subject=str(store.common))
    return r.out.split()


#: seconds one remote may take to answer ``git ls-remote`` before it counts as not confirming
LS_REMOTE_TIMEOUT = 30.0


def _remotes(store: Store) -> list[str]:
    r = git.run(["config", "--file", str(store.common / "config"), "--get-regexp", r"^remote\..*\.url$"])
    names = []
    for line in r.out.splitlines():
        key = line.split(" ", 1)[0]
        if key.startswith("remote.") and key.endswith(".url"):
            names.append(key[len("remote."):-len(".url")])
    return sorted(set(names))


#: a remote-helper URL, ``<transport>::<address>`` (``ext::<command>`` runs a command)
_HELPER_URL = re.compile(r"^[A-Za-z][A-Za-z0-9+.-]*::")
_SSH_SCHEMES = {"ssh", "git+ssh", "ssh+git"}


def _this_host() -> set[str]:
    """The names a URL can give this machine (MRC-47, R2C-E4): loopback, and its own host name."""
    import socket
    names = {"localhost", "localhost.localdomain", "ip6-localhost", "ip6-loopback", "::1", "0.0.0.0", "[::1]"}
    try:
        h = socket.gethostname().lower()
        names |= {h, h.split(".", 1)[0], f"{h.split('.', 1)[0]}.local"}
    except OSError:
        pass
    return names


def _is_this_host(host: str) -> bool:
    """Whether a URL's authority (``[user@]host[:port]``, ``[v6]``) names this machine."""
    h = host.strip().rsplit("@", 1)[-1]
    if h.startswith("["):
        h = h[1:h.index("]")] if "]" in h else h[1:]
    elif h.count(":") == 1:
        h = h.split(":", 1)[0]
    h = h.lower().rstrip(".")
    return h in _this_host() or h.startswith("127.") or h.endswith(".localhost")


def _split_url(url: str) -> tuple[str, str, str]:
    """(kind, host, path) of a remote URL as git reads it: kind is "helper" (``x::addr``),
    a scheme (``ssh``, ``file``, ``https``...), "scp" (``[user@]host:path``) or "path"."""
    u = url.strip()
    if _HELPER_URL.match(u):
        return "helper", "", u
    if "://" in u:
        scheme, rest = u.split("://", 1)
        host, _, path = rest.partition("/")
        if path.startswith("~"):
            return scheme.lower(), host, "/" + path
        return scheme.lower(), host, "/" + path.lstrip("/")
    m = re.match(r"^((?:[^@/]+@)?(?:\[[^\]]+\]|[^:/]+)):(.*)$", u)
    if m and not u.startswith("./") and not u.startswith("../"):
        return "scp", m.group(1), m.group(2)
    return "path", "", u


def _local_paths(url: str, common: Path) -> list[Path]:
    """The local filesystem paths a remote URL can name, or [] for a URL that names no local
    path. git takes a URL as local when it is file://, or has no scheme and no ``host:`` before
    its first slash. MRC-47 (R2C-E4): an ssh, scp-like or file URL naming THIS host (localhost,
    127.x, ::1, its own host name) names a local path too."""
    kind, host, path = _split_url(url)
    if kind == "helper":
        return []
    if kind == "file":
        if host and not _is_this_host(host):
            return []
        u = path
    elif kind in _SSH_SCHEMES or kind == "scp":
        if not _is_this_host(host):
            return []
        u = path
        if kind in _SSH_SCHEMES and u.startswith("/~"):
            u = u[1:]
        if u.startswith("~"):
            u = os.path.expanduser(u)
    elif kind != "path":
        return []
    else:
        u = path
    p = Path(u)
    if p.is_absolute():
        return [norm(p)]
    # git resolves a relative local URL against the process's directory; the engine runs git
    # from its own cwd. Both readings are judged (an ssh path relative to the login directory:
    # that directory too).
    out = [norm(Path.cwd() / p), norm(common / p)]
    if kind != "path":
        out.append(norm(Path.home() / p))
    return out


def _inside(p: Path, excluded: list[Path]) -> Path | None:
    for x in excluded:
        if p == x or p.is_relative_to(x):
            return x
    return None


def _config(store: Store, key: str) -> str:
    r = git.run(["--git-dir", str(store.common), "config", "--get", key])
    return r.out.strip() if r.code == 0 else ""


def _transport_override(store: Store, name: str, url: str) -> str:
    """Why remote ``name``'s answer is not the repository its URL names, or "" (MRC-47, R2C-E4).

    git asks a remote through a program: ``remote.<name>.uploadpack`` / ``receivepack`` replace the
    one at the other end, ``remote.<name>.vcs`` and a ``<transport>::`` URL run a remote helper
    (``ext::`` runs any command), and for ssh ``core.sshCommand`` and ``GIT_SSH*`` replace ssh
    itself. Any of them can answer with the store's own heads, so such a remote confirms nothing."""
    for key in ("uploadpack", "receivepack", "vcs"):
        v = _config(store, f"remote.{name}.{key}")
        if v:
            return f"remote {name} sets remote.{name}.{key}={v!r}"
    kind, _, _ = _split_url(url)
    if kind == "helper":
        return f"remote {name} ({url}) runs a remote helper, not a repository"
    if kind in _SSH_SCHEMES or kind == "scp":
        v = _config(store, "core.sshCommand")
        if v:
            return f"remote {name} ({url}) goes through core.sshCommand={v!r}"
        env = sorted(k for k in os.environ if k.startswith("GIT_SSH") and os.environ[k])
        if env:
            return f"remote {name} ({url}) goes through {', '.join(env)} from the environment"
    return ""


def _self_confirming(store: Store, name: str, excluded: list[Path]) -> str:
    """Why remote ``name`` cannot confirm anything for this operation, or "" (MRC-45, R2B-E1;
    MRC-47, R2C-E4).

    A remote confirms only when BOTH hold: the URL git would use (``git ls-remote --get-url``,
    after insteadOf) names no local path, or a local path outside the store, every home and
    checkout the operation judges or removes; AND nothing replaces the program that answers for
    it (_transport_override). A local remote's git dir, and any repository its objects borrow
    from, are checked too (a ``.git`` file or a symlink can name the store from anywhere). A URL
    naming this host whose path cannot be resolved confirms nothing."""
    r = git.run(["--git-dir", str(store.common), "ls-remote", "--get-url", "--", name])
    url = r.out.strip() if r.code == 0 and r.out.strip() else ""
    if not url:
        return f"remote {name} has no URL git can expand"
    why = _transport_override(store, name, url)
    if why:
        return why
    kind, host, _ = _split_url(url)
    paths = _local_paths(url, store.common)
    if not paths and host and kind not in ("path", "helper") and _is_this_host(host):
        return f"remote {name} ({url}) names this host through {kind}, at a path the engine cannot resolve"
    for p in paths:
        hit = _inside(p, excluded)
        if hit is not None:
            return f"remote {name} ({url}) resolves to {p}, inside {hit}, which this operation judges or removes"
        if not p.exists():
            continue
        gd = git.run(["rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=p if p.is_dir() else p.parent)
        if gd.code != 0 or not gd.out.strip():
            continue
        common = norm(gd.out.strip())
        hit = _inside(common, excluded)
        if hit is not None:
            return f"remote {name} ({url}) is the repository {common}, inside {hit}"
        alt = common / "objects" / "info" / "alternates"
        for line in (alt.read_text(errors="replace").splitlines() if alt.is_file() else []):
            if line.strip() and not line.startswith("#"):
                ap = Path(line.strip())
                ap = norm(ap if ap.is_absolute() else common / "objects" / ap)
                hit = _inside(ap, excluded)
                if hit is not None:
                    return f"remote {name} ({url}) borrows its objects from {ap}, inside {hit}"
    return ""


def excluded_paths(store: Store, doomed: tuple[Path, ...] | list[Path] = ()) -> list[Path]:
    """What no remote may resolve into: the store, every checkout registered in it, and
    everything the operation removes."""
    out = [norm(store.common)]
    out += [norm(r.path) for r in store.registrations if r.path is not None]
    out += [norm(d) for d in doomed]
    return sorted(set(out))


def confirmed_published(store: Store, excluded: list[Path] | None = None) -> tuple[set[str], dict[str, str]]:
    """What the store's remotes confirm they hold, asked at decision time (MRC-42, E4).

    A ``refs/remotes/*`` ref is the store's own file: anyone can write one (``git update-ref``)
    and a fetch can be arbitrarily old. So "published" is not read from those refs. Each
    configured remote is asked with ``git ls-remote`` now; every commit it advertises (a branch
    or tag tip, peeled) is a published root. A tip the store does not have yet is fetched as
    OBJECTS ONLY (no ref, no FETCH_HEAD, no gc), so ancestry can be computed locally; a tip
    that still cannot be read confirms nothing. Returns (advertised commits present in the
    store, remote -> why it confirmed nothing). A remote that does not answer confirms nothing:
    its commits are held, and removing the store refuses with the holder's case.

    MRC-45 (R2B-E1): a remote that resolves to a local path inside the store, a checkout of it,
    or anything the operation removes (``excluded``) confirms nothing. Every remote name is
    passed after ``--`` (R2B-E9: a remote named ``--upload-pack=<cmd>`` is a name, not an
    option)."""
    excluded = excluded if excluded is not None else excluded_paths(store)
    advertised: dict[str, set[str]] = {}
    silent: dict[str, str] = {}
    for name in _remotes(store):
        why = _self_confirming(store, name, excluded)
        if why:
            silent[name] = why
            continue
        r = git.run(["--git-dir", str(store.common), "ls-remote", "--heads", "--tags", "--", name],
                    timeout=LS_REMOTE_TIMEOUT)
        if r.code != 0:
            silent[name] = f"`git ls-remote {name}` exited {r.code}: {r.err.strip()[:200]}"
            continue
        shas = {ln.split()[0] for ln in r.out.splitlines() if ln.split() and SHA.match(ln.split()[0])}
        advertised[name] = shas
    out: set[str] = set()
    for name, shas in advertised.items():
        missing = sorted(shas - _present(store, shas))
        if missing:
            git.run(["--git-dir", str(store.common), "-c", "gc.auto=0", "-c", "maintenance.auto=false", "fetch",
                     "-q", "--no-tags", "--no-write-fetch-head", "--no-recurse-submodules", "--", name, *missing],
                    timeout=LS_REMOTE_TIMEOUT * 4)
        out |= _present(store, shas)
    return out, silent


def commit_losses(store: Store, dropped: set[str], *, label: str = "", doomed: tuple[Path, ...] | list[Path] = (),
                  offline: bool = False) -> list[Finding]:
    """The findings for every commit dropping ``dropped`` owners would lose. Refuses when a
    dropped ref, or any reflog, cannot be read.

    Published commits are the ones a remote confirms at decision time (confirmed_published):
    a ``refs/remotes/*`` ref is judged like any other ref the operation drops. The remotes are
    asked only when something would be lost without them, so an operation that keeps the
    store never reaches the network. ``doomed``: the directories the operation removes (no
    remote inside them confirms anything). ``offline`` (``close-out --check --offline``, MRC-45):
    no remote is asked and nothing is fetched; every commit local data does not prove held is
    at risk."""
    bad_dropped = [n for n in store.bad_refs if _owner_of_bad(n, store) in dropped or "(all)" in dropped]
    if bad_dropped:
        raise Stop([Finding(WtaCase.REF_UNREADABLE, n, store.bad_refs[n], store.remedy_fill(label)) for n in bad_dropped])
    if store.bad_logs:
        raise Stop([Finding(WtaCase.GIT_QUERY_FAILED, f, f"reflog unreadable: {e}", store.remedy_fill(label))
                    for f, e in store.bad_logs.items()])
    if offline:
        # MRC-47 (--fast): judged once -- no remote can change the answer, only its wording.
        return _losses(store, dropped, set(), label, {"(offline)": "--offline: no remote was asked"})
    findings = _losses(store, dropped, set(), label, {})
    if not findings:
        return []
    published, silent = confirmed_published(store, excluded_paths(store, doomed))
    return _losses(store, dropped, published, label, silent)


def _losses(store: Store, dropped: set[str], published: set[str], label: str,
            silent: dict[str, str]) -> list[Finding]:
    everything = "(all)" in dropped
    gone = [r for r in store.roots if everything or r.owner in dropped]
    kept = [r for r in store.roots if not (everything or r.owner in dropped)]
    present = _present(store, {r.sha for r in store.roots})
    missing_named = [r for r in gone if r.named and r.sha not in present and r.kind != "remote"]
    if missing_named:
        raise Stop([Finding(WtaCase.GIT_QUERY_FAILED, r.name, f"names {r.sha}, an object the store does not have",
                            store.remedy_fill(label)) for r in missing_named])
    named_after = sorted({r.sha for r in kept if r.named and r.sha in present} | published)
    held_after = sorted(set(named_after) | {r.sha for r in kept if r.sha in present})
    gone = [r for r in gone if r.sha in present]
    if not gone:
        return []
    # One query first: most operations lose nothing.
    if not (_rev_list(store, sorted({r.sha for r in gone if r.named}), named_after)
            or _rev_list(store, sorted({r.sha for r in gone}), held_after)):
        return []
    findings: list[Finding] = []
    seen: set[tuple[str, str]] = set()
    # A commit some ref, stash or HEAD named before is a named loss, attributed to that holder;
    # a reflog root is charged only with commits nothing named (CaseFor in the model).
    named_before = sorted({r.sha for r in store.roots if r.named and r.sha in present} | published)
    unconfirmed = ""
    if silent:
        unconfirmed = "; not confirmed: " + "; ".join(silent.values())
    for r in gone:
        base = named_after if r.named else sorted(set(held_after) | set(named_before))
        lost = _rev_list(store, [r.sha], base)
        if not lost:
            continue
        case = ROOT_CASE.get(r.kind, WtaCase.WORK_UNPUSHED_BRANCH)
        key = (case.id, r.name)
        if key in seen:
            continue
        seen.add(key)
        detail = f"{len(lost)} commit(s) held nowhere else, first {lost[-1][:12]}"
        if r.kind == "reflog":
            detail = f"commit {lost[-1][:12]} is held only by this reflog"
        elif r.kind == "remote":
            detail = (f"a remote-tracking ref no remote confirms: {len(lost)} commit(s) no remote advertises, "
                      f"first {lost[-1][:12]}")
        # MRC-45 (DEF-MRC46-002): with no checkout given (close-out, prune), name the checkout
        # -- or the git dir -- that holds the ref, in the subject and the remedy.
        where = label or _holder(store, r)
        fill = store.remedy_fill(where)
        if r.kind in ("ref", "remote"):
            fill["ref"] = r.name
        subject = r.name if label or r.name.endswith(where) else f"{r.name} in {where}"
        findings.append(Finding(case, subject, detail + unconfirmed, fill))
    return findings


def _holder(store: Store, r: Any) -> str:
    """The directory an operator runs `git -C` in for root ``r``: the worktree it belongs to,
    else a present worktree on that branch, else the main checkout, else the git dir."""
    regs = store.registrations
    if r.owner.startswith("wt:"):
        for reg in regs:
            if reg.owner == r.owner and reg.path is not None:
                return str(reg.path)
    name = r.name.removeprefix("logs/")
    on = [g for g in regs if g.branch == name and g.path is not None]
    for reg in sorted(on, key=lambda g: (not g.exists, not g.main)):
        return str(reg.path)
    main = next((g for g in regs if g.main and g.path is not None and g.exists), None)
    if main is not None and not store.bare:
        return str(main.path)
    return str(store.common)


def _owner_of_bad(name: str, store: Store) -> str:
    if name.startswith("HEAD of "):
        label = name[len("HEAD of "):]
        for reg in store.registrations:
            if reg.label == label or (reg.main and str(reg.path) == label):
                return reg.owner
        return "store-head"
    if name.startswith("worktrees/"):
        return f"wt:{name.split('/')[1]}"
    for reg in store.registrations:
        if name.startswith(f"{reg.label}: "):
            return reg.owner
    return f"ref:{name}"


# ---------------------------------------------------------------------- files in a checkout


def _split_z(out: str) -> list[str]:
    return [x for x in out.split("\0") if x != ""]


def checkout_custody(path: Path, manifest: Manifest, *, store_label: str = "") -> list[Finding]:
    """Everything deleting the working tree at ``path`` would destroy, as findings."""
    fill = {"checkout": str(path), "store": store_label}
    out: list[Finding] = []
    gd = git.query(["rev-parse", "--path-format=absolute", "--git-dir"], cwd=path, subject=str(path))
    gitdir = Path(gd.out.strip())
    for marker in OP_IN_PROGRESS:
        if (gitdir / marker).exists():
            out.append(Finding(WtaCase.GIT_OP_IN_PROGRESS, str(path), f"{marker} is present", fill))
    st = git.query(["status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching",
                    "--ignore-submodules=none"], cwd=path, subject=str(path))
    entries = _split_z(st.out)
    i = 0
    uncommitted: list[str] = []
    untracked: list[str] = []
    ignored: list[str] = []
    nested: list[str] = []
    while i < len(entries):
        e = entries[i]
        xy, rel = e[:2], e[3:]
        if xy[0] in "RC":
            i += 1  # the rename/copy source follows
        i += 1
        if xy == "??":
            p = path / rel
            if rel.endswith("/") and (p / ".git").exists():
                nested.append(rel)
            else:
                untracked.append(rel)
        elif xy == "!!":
            p = path / rel.rstrip("/")
            if not _all_regenerable(p, manifest):
                ignored.append(rel)
        else:
            uncommitted.append(rel)
    for rels, case in ((uncommitted, WtaCase.WORK_UNCOMMITTED), (untracked, WtaCase.WORK_UNTRACKED_FILE),
                       (ignored, WtaCase.WORK_IGNORED_FILE), (nested, WtaCase.WORK_NESTED_REPO)):
        if rels:
            more = f" (+{len(rels) - 5} more)" if len(rels) > 5 else ""
            out.append(Finding(case, str(path), ", ".join(rels[:5]) + more, fill))
    out += _hidden_by_flags(path, fill)
    out += _nested_git_dirs(path, set(nested), fill)
    if (path / ".gitmodules").exists():
        sm = git.query(["submodule", "status", "--recursive"], cwd=path, subject=str(path))
        live = [ln.split()[1] for ln in sm.out.splitlines() if ln.strip() and not ln.startswith("-") and len(ln.split()) > 1]
        if live:
            out.append(Finding(WtaCase.WT_SUBMODULE, str(path), "initialized submodule(s): " + ", ".join(live), fill))
    return out


def _gitlinks(path: Path) -> set[str]:
    r = git.query(["ls-files", "-s", "-z"], cwd=path, subject=str(path))
    out = set()
    for e in _split_z(r.out):
        meta, _, rel = e.partition("\t")
        if meta.startswith("160000 "):
            out.add(rel)
    return out


def _nested_git_dirs(path: Path, reported: set[str], fill: dict[str, str]) -> list[Finding]:
    """MRC-45 (R2B-E3): every directory under the checkout that holds a ``.git`` -- a gitlink
    path (index mode 160000) whether or not .gitmodules names it or it is initialised, or any
    other nested repository, ignored or not -- is a repository deleting the checkout would
    destroy. `git status` never looks inside one, so the tree itself is walked."""
    gitlinks = _gitlinks(path)
    at_gitlink: list[str] = []
    other: list[str] = []
    seen = {r.rstrip("/") for r in reported}
    for dirpath, dirnames, filenames in os.walk(path, onerror=lambda e: None):
        d = Path(dirpath)
        if d == path:
            dirnames[:] = [x for x in dirnames if x != ".git"]
            continue
        if ".git" in dirnames or ".git" in filenames:
            rel = str(d.relative_to(path))
            (at_gitlink if rel in gitlinks else other).append(rel)
            dirnames[:] = []
    out = []
    if at_gitlink:
        out.append(Finding(WtaCase.WT_SUBMODULE, str(path), "a repository at gitlink path(s), not judged by git "
                           "status: " + ", ".join(sorted(at_gitlink)[:5]), fill))
    other = [o for o in other if o not in seen]
    if other:
        out.append(Finding(WtaCase.WORK_NESTED_REPO, str(path), "nested repositories: " + ", ".join(sorted(other)[:5]),
                           fill))
    return out


def _all_regenerable(p: Path, manifest: Manifest) -> bool:
    if p.is_dir() and not p.is_symlink():
        for dirpath, _, filenames in os.walk(p):
            for f in filenames:
                if not manifest.regenerable(Path(dirpath) / f):
                    return False
        return True
    return manifest.regenerable(p)


def _hidden_by_flags(path: Path, fill: dict[str, str]) -> list[Finding]:
    r = git.query(["ls-files", "-v", "-z"], cwd=path, subject=str(path))
    flagged = []
    for e in _split_z(r.out):
        tag, rel = e[:1], e[2:]
        if tag == "S" or (tag.islower() and tag):
            flagged.append(rel)
    changed = []
    for rel in flagged:
        p = path / rel
        if not p.exists() and not p.is_symlink():
            continue  # absent by design (sparse), not deleted work
        idx = git.query(["ls-files", "-s", "--", rel], cwd=path, subject=str(path)).out.split()
        ho = git.query(["hash-object", "--", rel], cwd=path, subject=str(path)).out.strip()
        if len(idx) >= 2 and idx[1] != ho:
            changed.append(rel)
    if changed:
        return [Finding(WtaCase.WORK_HIDDEN_BY_INDEX_FLAG, str(path), ", ".join(changed[:5]), fill)]
    return []


def registration_custody(store: Store, reg: Registration) -> list[Finding]:
    """Refusals about the registration itself (lock, git locks) before anything is read from its tree."""
    out = []
    fill = store.remedy_fill(str(reg.path or ""))
    if reg.locked is not None:
        out.append(Finding(WtaCase.WT_LOCKED, reg.label, f"locked: {reg.locked}", fill))
    return out
