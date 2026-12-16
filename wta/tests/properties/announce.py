"""MRC-49: the property harness for announce-then-delete (design announce-then-delete.md §2.3, §2.5).

A seeded random machine over real git and the real engine (in-process, or as a subprocess when
it must be a second process: a kill, a second run, a racing add). Each example builds a small
world -- three homes, two source repositories, a store per repository, each home holding a
worktree in some of them -- and runs a sequence of steps drawn from the THREAT MODEL, not from
past findings:

  agent, at any moment (between steps, between announce and act, and between the steps of an
  act through the engine's step hook): edit a file, commit, switch a worktree onto another
  branch (another home's included), make a namespace branch, `wta add` a home to a store
  (a second process during an act); outside an act: move a worktree away, delete one;
  engine: announce a destructive verb (release, remove, close-out --home, close-out --worktree)
  for a home, then confirm it -- at once, later, with a stale digest, or with a bare --yes;
  a second wta run while one acts; kill -9 at a step, or between a directory's rename aside and
  its removal (MRC-51: then, at the end, announce and confirm again until done, by the same
  command -- `release --checkout` included); two adds creating one store at once.
  MRC-53 (step-2f Q1, model Nest): a user makes another home INSIDE a home -- in the home's
  directory, inside one of its checkouts, or behind a directory it then makes unreadable --
  whose worktree is of a store outside or of a store inside the parent; or a skill-manager
  home layout (installed/, skills/); or makes any directory in a home unreadable (and later
  readable again). Each nested home holds a file that exists nowhere else.

The oracle (independent of the engine's own bookkeeping: it reads refs, registrations,
records and directories from disk before and after every engine step):

  G1  every item an act deletes was announced -- each branch at the sha it had right before the
      step that deleted it; a refused act (PLAN-CHANGED, PLAN-REQUIRED, STORE-BUSY) deletes nothing
  G2  nothing of another home is deleted: its worktree directories, namespace branches and
      records survive, and no branch another home's worktree had checked out is deleted
  G3  a store is deleted only when, right before that step, no other home held a worktree,
      a namespace branch or a record in it
  G4  a second run that needs a store an act holds answers WTA-STORE-BUSY
  G5  after a kill, announcing and confirming again finishes: the target is gone or its plan empty,
      and no `.wta-deleting-*` directory a kill left is still on disk (R2E-E6)
  G6  two runs creating one store: every add that answered ok still has its branch; no store
      is removed and no private creating directory is left
  G2  (MRC-53) no announcement plans (``delete``) anything inside a nested home
  G1  (MRC-56, owner step-2g Q1: list and delete; model ListNested, ActRewalks) a nested entry --
      another home's worktree, a home, a store -- is deleted only by an act that NAMED it in its
      confirmed announcement (``result.inside``; a store with the worktree outside that uses it),
      and only inside an announced item (every path deleted is inside a worktree, directory or
      store the announcement names); it is never lost outside an act. An unreadable directory
      refuses (WTA-DIR-UNREADABLE), and at G5's finish the agent makes it readable and announces
      again. The reviewers' layouts (step 2g) are drawn too: another home's checkout inside a
      worktree's own ``.skill-manager``; a case-only spelling of the path (case-insensitive file
      systems); a store inside a home whose worktree is outside; a worktree moved into a home with
      its old path reused; a home with no layout and no marker whose worktree is outside.

  G1  (MRC-58, owner step-2h Q1: a listed repository's state is git's view plus every commit that
      exists only here) a commit that exists in one git dir only -- a submodule's branch that is
      not checked out (its git dir in a worktree's admin dir, or in a nested clone's .git), a
      per-worktree ref (refs/worktree/*), an older stash entry (stash@{1}), a local-only branch,
      in a nested clone or in the store -- is lost only by an act whose confirmed announcement
      names its sha; and a change git REPORTS that was made after an announcement (a new file in
      an untracked directory, a second edit to a modified file, a new top-level file, in a
      worktree or a nested clone) is never deleted by the act confirming it. A change git does
      NOT report (a file git ignores) is outside the rule: it is counted when an act deletes it,
      never judged.

Coverage is counted per guarantee (how often each threat was drawn and each mechanism fired).
"""

from __future__ import annotations

import json
import os
import random
import shutil
import subprocess
import sys
import time
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

from wta import plan as engine_plan
from wta.cli import as_json
from wta.store import NAMESPACE, load, norm

from ..gitworld import case_insensitive

HOMES = ("h0", "h1", "h2")
REPOS = ("a", "b")
GUARANTEES = ("G1", "G2", "G3", "G4", "G5", "G6")


def git(cwd: Path, *args: str, check: bool = True) -> str:
    p = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True)
    if check and p.returncode != 0:
        raise RuntimeError(f"git {args} in {cwd}: {p.stderr.strip()}")
    return p.stdout.strip()


def wta_proc(argv: list[str], env: dict[str, str] | None = None) -> subprocess.CompletedProcess:
    e = dict(os.environ)
    e.update(env or {})
    return subprocess.run([sys.executable, "-m", "wta", *argv], capture_output=True, text=True, env=e, timeout=120)


def wta_doc(p: subprocess.CompletedProcess) -> dict | None:
    try:
        return json.loads(p.stdout)
    except ValueError:
        return None


# ---------------------------------------------------------------------- the world


def build_remotes(at: Path) -> None:
    """One bare remote per source repository (copied into every example: no absolute paths)."""
    at.mkdir(parents=True, exist_ok=True)
    for r in REPOS:
        up = at / f"up-{r}"
        up.mkdir()
        git(up, "init", "-q", "-b", "main")
        (up / "README.md").write_text(f"# {r}\n")
        git(up, "add", "-A")
        git(up, "commit", "-q", "-m", "A")
        git(at, "clone", "-q", "--bare", str(up), str(at / f"{r}.git"))
        shutil.rmtree(up)


class World:
    def __init__(self, root: Path, remotes: Path, rnd: random.Random) -> None:
        self.root = root
        self.rnd = rnd
        shutil.copytree(remotes, root / "remotes")
        self.n = 0
        self.nested = {}
        self.locked = []
        #: MRC-58: commits that exist in one git dir only, and work written after announcements
        self.precious: dict[str, dict[str, Any]] = {}
        self.late: list[dict[str, Any]] = []
        self.cov: Counter = Counter()
        for h in HOMES:
            (root / "homes" / h).mkdir(parents=True)
        for r in REPOS:
            holders = [h for h in HOMES if rnd.random() < 0.4] or [rnd.choice(HOMES)]
            for h in holders:
                self.add(h, r)

    def store(self, r: str) -> Path:
        return self.root / "stores" / f"{r}.git"

    def common(self, r: str) -> str:
        return str(norm(self.store(r)))

    def home(self, h: str) -> Path:
        return self.root / "homes" / h

    def wt(self, h: str, r: str) -> Path:
        return self.home(h) / "repos" / r

    def fresh(self) -> int:
        self.n += 1
        return self.n

    def add_argv(self, h: str, r: str) -> list[str]:
        return ["add", "--store", str(self.store(r)), "--url", str(self.root / "remotes" / f"{r}.git"),
                "--home-id", h, "--path", str(self.wt(h, r)), "--home", str(self.home(h))]

    def add(self, h: str, r: str) -> dict:
        return as_json(self.add_argv(h, r))

    def worktrees(self) -> list[tuple[str, str]]:
        return [(h, r) for h in HOMES for r in REPOS if (self.wt(h, r) / ".git").is_file()]

    # -- MRC-53: nested homes and unreadable directories

    #: nested home name -> {"path", "sentinel", "lock" (a dir made unreadable in front of it, or None)}
    nested: dict[str, dict[str, Any]]
    #: directories the agent made unreadable (mode 000)
    locked: list[Path]

    def holds_nested(self, d: Path) -> bool:
        return any(_under(str(n["path"]), [str(d)]) or _under(str(n["entry"]), [str(d)]) for n in self.nested.values()) \
            or any(_under(str(x), [str(d)]) for x in self.locked) \
            or any(_under(str(v["gitdir"]), [str(norm(d))]) for v in self.precious.values())

    def precious_alive(self, name: str) -> bool:
        """MRC-58: the precious commit is still reachable in its git dir (from a ref, a HEAD, a
        reflog entry or a per-worktree ref of that git dir's context)."""
        v = self.precious[name]
        if not os.path.isdir(v["gitdir"]):
            return False
        r = subprocess.run(["git", "--git-dir", str(v["gitdir"]), "rev-list", "--all", "--reflog"],
                           capture_output=True, text=True)
        return r.returncode != 0 or v["sha"] in r.stdout.split()

    def lock(self, d: Path) -> None:
        os.chmod(d, 0)
        self.locked.append(d)

    def unlock(self, d: Path) -> None:
        try:
            os.chmod(d, 0o755)
        except OSError:
            pass
        if d in self.locked:
            self.locked.remove(d)

    def entry_present(self, name: str) -> bool:
        """The nested entry (the item that must be named when it goes) is on disk. A path behind
        an unreadable directory counts as present: only a proven ENOENT is gone."""
        try:
            os.lstat(self.nested[name]["entry"])
        except (FileNotFoundError, NotADirectoryError):
            return False
        except OSError:
            return True
        return True

    def sentinel_alive(self, name: str) -> bool:
        """The nested entry's only copy is there (looked at through its lock, then locked again):
        a file, or for a store whose only worktree is outside, a commit in that store."""
        n = self.nested[name]
        lk = n["lock"] if n["lock"] in self.locked else None
        if lk is not None:
            try:
                os.chmod(lk, 0o755)
            except FileNotFoundError:  # the lock went, and the home behind it with it
                return False
        try:
            if n.get("commit"):
                return subprocess.run(["git", "--git-dir", str(n["entry"]), "cat-file", "-e", n["commit"]],
                                      capture_output=True).returncode == 0
            return os.path.isfile(n["sentinel"])
        finally:
            if lk is not None:
                os.chmod(lk, 0)


# ---------------------------------------------------------------------- snapshots


@dataclass
class Snap:
    refs: dict[tuple[str, str], str] = field(default_factory=dict)      # (store, ref) -> sha
    regs: list[tuple[str, str, str, str | None]] = field(default_factory=list)  # (store, id, path, branch)
    records: set[tuple[str, str]] = field(default_factory=set)          # (store, home id)
    stores: set[str] = field(default_factory=set)
    dirs: set[str] = field(default_factory=set)                          # homes and worktree dirs present
    nested: set[str] = field(default_factory=set)                        # MRC-56: nested entries present


def snap(w: World) -> Snap:
    s = Snap()
    for r in REPOS:
        p = w.store(r)
        if not p.is_dir():
            continue
        st = load(p)
        c = str(st.common)
        s.stores.add(c)
        s.refs.update({(c, n): sha for n, sha in st.refs.items() if not n.startswith("refs/remotes/")})
        s.regs += [(c, g.id, str(g.path), g.branch) for g in st.registrations if not g.main]
        s.records |= {(c, h) for h in st.records}
    for h in HOMES:
        if w.home(h).is_dir():
            s.dirs.add(str(norm(w.home(h))))
        for r in REPOS:
            if w.wt(h, r).is_dir():
                s.dirs.add(str(norm(w.wt(h, r))))
    s.nested = {n for n in w.nested if w.entry_present(n)}
    return s


def _owner(ref: str) -> str | None:
    return ref[len(NAMESPACE):].split("/", 1)[0] if ref.startswith(NAMESPACE) else None


def _under(path: str, roots: list[str]) -> bool:
    return any(path == r or path.startswith(r.rstrip("/") + "/") for r in roots)


def _fold(p: str | Path) -> str:
    """A path for comparison across spellings: resolved, and case-folded when the file system is
    case-insensitive (the case-only layout spells one directory two ways)."""
    s = str(norm(p)) if os.path.lexists(p) else os.path.normpath(str(p))
    return s.casefold() if _CASE_INSENSITIVE[0] else s


_CASE_INSENSITIVE = [False]


# ---------------------------------------------------------------------- the oracle


@dataclass
class Target:
    verb: str
    home: str
    argv: list[str]


class Oracle:
    """Judges one act from the snapshots around each of its steps."""

    def __init__(self, w: World, target: Target, announced: dict) -> None:
        self.w = w
        self.t = target
        d = announced["result"]["delete"]
        self.wts = {x["path"] for x in d["worktrees"]}
        self.branches = {(b["store"], b["ref"], b["sha"]) for b in d["branches"]}
        self.stores = set(d["stores"])
        self.records = {(x["store"], x["home_id"]) for x in d["records"]}
        self.dirs = list(d["directories"])
        # MRC-56: every path deleted lies inside one of these (an announced item) ...
        self.roots = [x["path"] for x in d["worktrees"] if x["state"] == "present"] + self.dirs + list(d["stores"])
        # ... and a nested entry is deleted only as an item listed inside them
        self.inside = [i for x in announced["result"].get("inside", []) for i in x["items"]]
        self.nested_gone: set[str] = set()
        self.violations: list[str] = []
        self.deleted = 0
        self.acting_home = str(norm(w.home(target.home)))
        for x in d["worktrees"]:  # G2 on the announcement itself
            for h in HOMES:
                if h != target.home and _under(x["path"], [str(norm(w.home(h)))]):
                    self.violations.append(f"G2 announced another home's worktree {x['path']}")
        for (store, ref, _sha) in self.branches:
            o = _owner(ref)
            if o is not None and o != target.home and store not in self.stores:
                self.violations.append(f"G2 announced another home's branch {ref}")

    def step(self, before: Snap, after: Snap) -> None:
        """One engine step ran between ``before`` (taken right before it) and ``after``."""
        gone_stores = before.stores - after.stores
        for c in gone_stores:
            self.deleted += 1
            if c not in self.stores:
                self.violations.append(f"G1 deleted the store {c}, not announced")
            others = [f"worktree {p}" for (s, _i, p, _b) in before.regs if s == c and p not in self.wts
                      and not _under(p, [self.acting_home])]
            others += [f"branch {ref}" for (s, ref) in before.refs if s == c and _owner(ref) not in (None, self.t.home)]
            others += [f"record of {h}" for (s, h) in before.records if s == c and h != self.t.home]
            if others:
                self.violations.append(f"G3 deleted the store {c} while another home held {', '.join(others)}")
        for (c, ref), sha in before.refs.items():
            if (c, ref) in after.refs:
                continue
            self.deleted += 1
            if (c, ref, sha) not in self.branches:
                self.violations.append(f"G1 deleted {ref} at {sha[:12]} in {c}, not announced at that tip")
            users = [p for (s, _i, p, b) in before.regs if s == c and b == ref and p not in self.wts
                     and not (c in gone_stores and _under(p, [self.acting_home]))]
            if users and not _under(users[0], self.dirs):
                self.violations.append(f"G2 deleted {ref} while {users[0]} had it checked out")
            o = _owner(ref)
            if o is not None and o != self.t.home and c not in self.stores:
                self.violations.append(f"G2 deleted another home's branch {ref}")
        for p in before.dirs - after.dirs:
            self.deleted += 1
            if p not in self.wts and not _under(p, self.dirs):
                self.violations.append(f"G1 deleted the directory {p}, not announced")
        for (c, h) in before.records - after.records:
            self.deleted += 1
            if (c, h) not in self.records and c not in self.stores:
                self.violations.append(f"G1 deleted the record of {h} in {c}, not announced")
            if h != self.t.home:
                self.violations.append(f"G2 deleted the record of another home {h}")
        for n in before.nested - after.nested:
            self.deleted += 1
            self.nested_gone.add(n)
            self.named(n)

    def named(self, n: str) -> None:
        """MRC-56: nested entry ``n`` went in this act: it must lie inside an announced item, and be
        listed itself (a marker-less, layout-less home whose record nothing reaches is plain
        directory content: it needs only the first)."""
        v = self.w.nested[n]
        entry = _fold(v["entry"])
        if not _under(entry, [_fold(r) for r in self.roots]):
            self.violations.append(f"G1 deleted nested {n}'s {v['entry_kind']} {v['entry']}, inside no announced item")
        if not v["must_name"]:
            self.w.cov["G1.mechanism.markerless-home-deleted-as-content"] += 1
            return
        item = next((i for i in self.inside if _fold(i["path"]) == entry and i["kind"] == v["entry_kind"]), None)
        if item is None:
            self.violations.append(f"G1 deleted nested {n}'s {v['entry_kind']} {v['entry']} without naming it "
                                   f"(listed: {sorted((i['kind'], i['path']) for i in self.inside)[:6]})")
            return
        if v.get("user") and _fold(v["user"]) not in [_fold(u["path"]) for u in item.get("users", [])]:
            self.violations.append(f"G1 deleted the store {v['entry']} without naming the worktree {v['user']} "
                                   f"that uses it: {item.get('users')}")
            return
        self.w.cov[f"G1.mechanism.nested-deleted-as-named-item-{v['layout']}"] += 1

    def nothing(self, before: Snap, after: Snap, why: str) -> None:
        """A refused act deletes nothing."""
        lost = [f"{ref}" for k, ref in [(k, k[1]) for k in before.refs] if k not in after.refs]
        lost += sorted(before.dirs - after.dirs) + sorted(before.stores - after.stores)
        lost += [f"record {h}" for (_c, h) in before.records - after.records]
        lost += [f"nested {n}" for n in before.nested - after.nested]
        if lost:
            self.violations.append(f"G1 a {why} act deleted {', '.join(lost)}")


# ---------------------------------------------------------------------- the machine


@dataclass
class Example:
    seed: int
    index: int
    steps: list[str] = field(default_factory=list)
    violations: list[str] = field(default_factory=list)


class Machine:
    AGENT = {"edit": 2, "commit": 4, "switch": 4, "branch": 3, "add": 2, "move": 1, "rmdir": 0.5,
             "nest": 2.2, "movein": 0.6, "lock": 0.8, "unlock": 0.6,
             # MRC-58: commits only here (submodules, per-worktree refs, stash history, local-only
             # branches, nested clones) and work git reports, or ignores, written at any moment
             "precious": 2.5, "late": 3}
    ENGINE = {"announce": 5, "act": 6, "act-later": 3, "bare-yes": 0.5, "stale": 1, "kill": 3, "race-create": 0.4}

    def __init__(self, root: Path, remotes: Path, seed: int, index: int, steps: int, cov: Counter) -> None:
        self.rnd = random.Random(seed * 100_003 + index)
        self.w = World(root, remotes, self.rnd)
        self.ex = Example(seed, index)
        self.cov = cov
        self.w.cov = cov
        _CASE_INSENSITIVE[0] = case_insensitive(root)
        self.nsteps = steps
        self.pending: list[tuple[Target, dict]] = []
        self.killed: list[Target] = []
        self.finishing = False
        #: nested entries an act deleted (each judged by that act's oracle)
        self.gone: set[str] = set()

    # -- agent actions

    def agent(self, during: bool = False) -> str:
        names = [n for n in self.AGENT if not (during and n in ("move", "rmdir", "movein"))]
        name = self.rnd.choices(names, [self.AGENT[n] for n in names])[0]
        return getattr(self, "a_" + name)(during)

    def _pick_wt(self) -> tuple[str, str] | None:
        wts = self.w.worktrees()
        return self.rnd.choice(wts) if wts else None

    def a_edit(self, during: bool) -> str:
        p = self._pick_wt()
        if p is None:
            return "edit: no worktree"
        f = self.w.wt(*p) / f"edit-{self.w.fresh()}.txt"
        f.write_text("work\n")
        self._late(f, self.w.wt(*p), "new-top-level-file")
        return f"edit {p[0]}/{p[1]}"

    # -- MRC-58: commits only here, and work written after an announcement

    def _repos(self) -> list[Path]:
        """Every work tree the agent may write in: each home's worktree and each nested clone."""
        out = [self.w.wt(h, r) for h, r in self.w.worktrees()]
        return out + [Path(v["work"]) for v in self.w.precious.values()
                      if v.get("work") and (Path(v["work"]) / ".git").is_dir()]

    def _late(self, f: Path, work: Path, kind: str) -> None:
        """Record work written now; whether git REPORTS it (asked right after the write)."""
        st = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all", "--", str(f)], cwd=work,
                            capture_output=True, text=True)
        reported = st.returncode == 0 and bool(st.stdout.strip())
        self.w.late.append({"path": str(f), "t": self.w.fresh(), "kind": kind, "reported": reported,
                            "text": f.read_text() if f.is_file() else None})
        self.cov[f"G1.threat.late-{kind}" + ("" if reported else "-not-reported")] += 1

    def a_late(self, during: bool) -> str:
        """A change written at any moment: a new file in an untracked directory, a second edit to a
        tracked file, or a file git ignores (`*.local`, in the repository's info/exclude)."""
        repos = self._repos()
        if not repos:
            return "late: no work tree"
        c = self.rnd.choice(repos)
        kind = self.rnd.choice(["untracked-dir", "reedit", "ignored"])
        n = self.w.fresh()
        if kind == "untracked-dir":
            d = c / "notes"
            d.mkdir(exist_ok=True)
            f = d / f"n{n}.md"
            f.write_text(f"{n}\n")
        elif kind == "reedit":
            f = c / "README.md"
            if not f.is_file():
                return f"late {c.name}: no README"
            with open(f, "a") as fh:
                fh.write(f"edit {n}\n")
        else:
            gd = subprocess.run(["git", "rev-parse", "--git-common-dir"], cwd=c, capture_output=True, text=True)
            if gd.returncode != 0:
                return f"late {c.name}: not a repository now"
            exclude = (c / gd.stdout.strip()) / "info" / "exclude"
            exclude.parent.mkdir(parents=True, exist_ok=True)
            if "*.local" not in (exclude.read_text() if exclude.is_file() else ""):
                with open(exclude, "a") as fh:
                    fh.write("*.local\n")
            f = c / f"secret-{n}.local"
            f.write_text(f"SECRET={n}\n")
        self._late(f, c, kind)
        return f"late {kind} in {c.relative_to(self.w.root)}" + (" during an act" if during else "")

    def a_precious(self, during: bool) -> str:
        """A commit that exists in ONE git dir only (owner step-2h: commits only here)."""
        wts = self.w.worktrees()
        if not wts:
            return "precious: no worktree"
        h, r = self.rnd.choice(wts)
        c = self.w.wt(h, r)
        n = self.w.fresh()
        kind = self.rnd.choice(["submodule", "wtref", "stash", "local-branch", "nested-clone"])
        try:
            if kind == "submodule":
                sub = f"sub{n}"
                git(c, "-c", "protocol.file.allow=always", "submodule", "add", "-q",
                    str(self.w.root / "remotes" / "b.git"), sub)
                sc = c / sub
                git(sc, "switch", "-q", "-c", f"side{n}")
                (sc / f"s{n}.txt").write_text(f"{n}\n")
                git(sc, "add", "-A")
                git(sc, "commit", "-q", "-m", f"sub {n}")
                sha = git(sc, "rev-parse", "HEAD")
                git(sc, "switch", "-q", "--detach", "HEAD~1")
                gitdir, work = git(sc, "rev-parse", "--absolute-git-dir"), None
            elif kind == "wtref":
                tree = git(c, "rev-parse", "HEAD^{tree}")
                sha = git(c, "commit-tree", tree, "-p", "HEAD", "-m", f"wtref {n}")
                git(c, "update-ref", f"refs/worktree/p{n}", sha)
                gitdir, work = git(c, "rev-parse", "--absolute-git-dir"), None
            elif kind == "stash":
                for i in (1, 2):
                    with open(c / "README.md", "a") as fh:
                        fh.write(f"stash {n}.{i}\n")
                    git(c, "stash", "-q")
                    if i == 1:
                        sha = git(c, "rev-parse", "stash@{0}")
                gitdir, work = str(norm(self.w.store(r))), None
            elif kind == "local-branch":
                tree = git(c, "rev-parse", "HEAD^{tree}")
                sha = git(c, "commit-tree", tree, "-p", "HEAD", "-m", f"local {n}")
                git(c, "update-ref", f"refs/heads/local/p{n}", sha)
                gitdir, work = str(norm(self.w.store(r))), None
            else:
                nc = c / "vendor" / f"n{n}"
                nc.parent.mkdir(exist_ok=True)
                git(self.w.root, "clone", "-q", str(self.w.root / "remotes" / "a.git"), str(nc))
                git(nc, "switch", "-q", "-c", f"side{n}")
                (nc / f"w{n}.txt").write_text(f"{n}\n")
                git(nc, "add", "-A")
                git(nc, "commit", "-q", "-m", f"nested {n}")
                sha = git(nc, "rev-parse", "HEAD")
                git(nc, "switch", "-q", "main")
                with open(nc / "README.md", "a") as fh:
                    fh.write("stashed\n")
                git(nc, "stash", "-q")
                gitdir, work = str(norm(nc / ".git")), str(nc)
        except RuntimeError as exc:  # an orphan, a store an act just deleted: git's answer, not the harness's
            return f"precious {kind} in {h}/{r}: {str(exc)[:80]}"
        self.w.precious[f"p{n}"] = {"gitdir": gitdir, "sha": sha, "kind": kind, "work": work, "home": h}
        self.cov[f"G1.threat.only-here-{kind}"] += 1
        return f"precious {kind} p{n} in {h}/{r}" + (" during an act" if during else "")

    def a_commit(self, during: bool) -> str:
        p = self._pick_wt()
        if p is None:
            return "commit: no worktree"
        c = self.w.wt(*p)
        n = self.w.fresh()
        (c / f"c{n}.txt").write_text(f"{n}\n")
        # an orphan (an act stopped after its store or registration went: MRC-53's re-walk, a kill)
        # is not a repository any more: git refuses, and that is the agent's answer, not the harness's
        a = subprocess.run(["git", "add", f"c{n}.txt"], cwd=c, capture_output=True, text=True)
        if a.returncode != 0:
            return f"commit {p[0]}/{p[1]} (git add: {a.stderr.strip()[:60]})"
        r = subprocess.run(["git", "commit", "-q", "-m", f"c{n}"], cwd=c, capture_output=True, text=True)
        return f"commit {p[0]}/{p[1]}" + ("" if r.returncode == 0 else f" (git: {r.stderr.strip()[:60]})")

    def a_switch(self, during: bool) -> str:
        p = self._pick_wt()
        if p is None:
            return "switch: no worktree"
        h, r = p
        st = load(self.w.store(r))
        out = {g.branch for g in st.registrations}
        free = [n for n in st.refs if n.startswith("refs/heads/") and n not in out]
        c = self.w.wt(h, r)
        foreign = sorted(n for n in free if _owner(n) not in (None, h))
        if free and self.rnd.random() < 0.7:
            ref = self.rnd.choice(foreign if foreign and self.rnd.random() < 0.6 else sorted(free))
            if _owner(ref) not in (None, h):
                self.cov["G2.threat.switch-onto-another-homes-branch"] += 1
            res = subprocess.run(["git", "switch", "-q", ref[len("refs/heads/"):]], cwd=c, capture_output=True, text=True)
            return f"switch {h}/{r} -> {ref}" + ("" if res.returncode == 0 else " (refused by git)")
        name = f"home/{h}/s{self.w.fresh()}" if self.rnd.random() < 0.6 else f"feature/f{self.w.fresh()}"
        subprocess.run(["git", "switch", "-q", "-c", name], cwd=c, capture_output=True, text=True)
        return f"switch {h}/{r} -c {name}"

    def a_branch(self, during: bool) -> str:
        r = self.rnd.choice(REPOS)
        if not self.w.store(r).is_dir():
            return "branch: no store"
        h = self.rnd.choice(HOMES)
        st = load(self.w.store(r))
        heads = sorted(n for n in st.refs if n.startswith("refs/heads/"))
        if not heads:
            return "branch: no commit"
        ref = f"refs/heads/home/{h}/b{self.w.fresh()}"
        git(self.w.store(r), "update-ref", ref, st.refs[self.rnd.choice(heads)])
        return f"branch {ref} in {r}"

    def a_add(self, during: bool) -> str:
        h, r = self.rnd.choice(HOMES), self.rnd.choice(REPOS)
        if self.w.wt(h, r).exists():
            return f"add {h}/{r}: already there"
        if during:  # a second process: it must not join a store an act holds (G3, G4)
            p = wta_proc(self.w.add_argv(h, r))
            doc = wta_doc(p) or {}
            ids = [c["id"] for c in doc.get("cases", [])]
            self.cov["G3.threat.add-during-act"] += 1
            if "WTA-STORE-BUSY" in ids:
                self.cov["G3.mechanism.add-refused-store-busy"] += 1
            return f"add {h}/{r} (second process) -> {doc.get('outcome')} {ids}"
        doc = self.w.add(h, r)
        return f"add {h}/{r} -> {doc['outcome']} {[c['id'] for c in doc['cases']]}"

    def a_move(self, during: bool) -> str:
        p = self._pick_wt()
        if p is None:
            return "move: no worktree"
        if self.w.holds_nested(self.w.wt(*p)):
            return f"move {p[0]}/{p[1]}: holds a nested home or a locked dir (not moved)"
        dest = self.w.root / "moved" / f"{p[0]}-{p[1]}-{self.w.fresh()}"
        dest.parent.mkdir(exist_ok=True)
        self.forget_under(self.w.wt(*p))
        os.rename(self.w.wt(*p), dest)
        self.cov["threat.moved-worktree"] += 1
        return f"move {p[0]}/{p[1]} -> {dest.name}"

    def a_rmdir(self, during: bool) -> str:
        p = self._pick_wt()
        if p is None:
            return "rmdir: no worktree"
        if self.w.holds_nested(self.w.wt(*p)):
            return f"rm -rf {p[0]}/{p[1]}: holds a nested home or a locked dir (not removed)"
        self.forget_under(self.w.wt(*p))
        shutil.rmtree(self.w.wt(*p))
        return f"rm -rf {p[0]}/{p[1]}"

    def a_nest(self, during: bool) -> str:
        """MRC-53 (model Nest) and MRC-56 (the step-2g reviewers' layouts): another home made inside
        a home -- in its directory, inside one of its checkouts, inside a checkout's own
        ``.skill-manager``, or behind a directory then made unreadable. Layouts: its worktree on a
        store outside, or on a store inside the parent; a skill-manager layout; a store inside the
        parent whose only worktree is outside (its only copy: a commit in that store); a home with
        no layout and no marker whose worktree is outside. On a case-insensitive file system the
        add may spell the path with a different case. The entry that must be named holds a file
        (or commit) that exists nowhere else."""
        h = self.rnd.choice(HOMES)
        if not self.w.home(h).is_dir():
            return f"nest: home {h} is gone"
        n = f"n{self.w.fresh()}"
        where = self.rnd.choice(["home", "checkout", "own-home", "locked"])
        mine = [r for r in REPOS if (self.w.wt(h, r) / ".git").is_file()]
        if where in ("checkout", "own-home") and not mine:
            where = "home"
        if where == "home":
            base = self.w.home(h) / "sub"
        elif where == "checkout":
            base = self.w.wt(h, self.rnd.choice(mine)) / "sub"
        elif where == "own-home":
            sm = self.w.wt(h, self.rnd.choice(mine)) / ".skill-manager"
            (sm / "installed").mkdir(parents=True, exist_ok=True)
            (sm / "skills").mkdir(parents=True, exist_ok=True)
            base = sm / "skills"
        else:
            base = self.w.home(h) / f"locked-{n}"
        path = base / n
        layout = self.rnd.choice(["outside", "inside", "layout", "store-only", "markerless"])
        spell = path
        if _CASE_INSENSITIVE[0] and layout in ("outside", "inside") and self.rnd.random() < 0.4:
            spell = Path(str(path).replace("/homes/", "/HOMES/"))
            self.cov["G1.threat.case-only-spelling"] += 1
        what = layout
        entry, kind, must, user, commit = norm(path) / "repo", "worktree", True, None, None
        outside = self.w.root / "outside" / n
        if layout != "layout":
            r = self.rnd.choice(REPOS)
            store = {"outside": self.w.store(r), "markerless": self.w.store(r), "inside": self.w.home(h) / "stores" / f"{n}.git",
                     "store-only": base / f"{n}.git"}[layout]
            wt_path = spell / "repo" if layout in ("outside", "inside") else outside / "repo"
            home = outside if layout == "store-only" else spell
            if layout in ("markerless",):
                path.mkdir(parents=True, exist_ok=True)
            argv = ["add", "--store", str(store), "--url", str(self.w.root / "remotes" / f"{r}.git"),
                    "--home-id", n, "--path", str(wt_path), "--home", str(home)]
            doc = (wta_doc(wta_proc(argv)) or {}) if during else as_json(argv)
            if doc.get("outcome") != "ok":  # an act holds the store: the user makes a layout home instead
                what = f"layout (add {doc.get('outcome')} {[c['id'] for c in doc.get('cases', [])]})"
                layout = "layout"
            elif layout == "store-only":
                (outside / "repo" / f"work-{n}.txt").write_text(f"{n}'s only copy\n")
                git(outside / "repo", "add", "-A")
                git(outside / "repo", "commit", "-q", "-m", f"{n}'s work")
                commit = git(outside / "repo", "rev-parse", "HEAD")
                entry, kind, user = norm(store), "store", str(norm(outside / "repo"))
            elif layout == "markerless":
                (path / ".wta-home.json").unlink(missing_ok=True)
                entry, kind, must = norm(path), "home", False
        if layout == "layout":
            (path / "installed").mkdir(parents=True, exist_ok=True)
            (path / "skills").mkdir(exist_ok=True)
            sentinel = path / "installed" / f"work-{n}.txt"
            entry, kind = norm(path), "home"
        elif layout == "markerless":
            sentinel = path / "policy.toml"
        elif layout == "store-only":
            sentinel = outside / "repo" / f"work-{n}.txt"
        else:
            sentinel = path / "repo" / f"work-{n}.txt"
        if commit is None:
            sentinel.write_text(f"{n}'s only copy\n")
        self.w.nested[n] = {"path": norm(path) if path.exists() else path, "sentinel": sentinel, "lock": None,
                            "parent": h, "entry": entry, "entry_kind": kind, "must_name": must, "user": user,
                            "commit": commit, "layout": layout}
        if where == "locked":
            self.w.lock(base)
            self.w.nested[n]["lock"] = base
        self.cov[f"G2.threat.nested-home-{where}"] += 1
        self.cov[f"G2.threat.nested-home-{layout}"] += 1
        return f"nest {n} in {h} ({where}, {what})" + (" during an act" if during else "")

    def a_movein(self, during: bool) -> str:
        """MRC-56 (R2G-E6): a home's worktree moved INTO another home, its old path reused by a plain
        directory. The moved worktree holds that home's only copy of a file."""
        wts = [(g, r) for (g, r) in self.w.worktrees() if not self.w.holds_nested(self.w.wt(g, r))]
        if not wts:
            return "movein: no worktree"
        g, r = self.rnd.choice(wts)
        dests = [h for h in HOMES if h != g and self.w.home(h).is_dir()]
        if not dests:
            return "movein: no other home"
        h = self.rnd.choice(dests)
        n = f"m{self.w.fresh()}"
        src, dest = self.w.wt(g, r), self.w.home(h) / f"moved-{n}"
        sentinel = dest / f"work-{n}.txt"
        self.forget_under(src)
        os.rename(src, dest)
        sentinel.write_text(f"{g}'s only copy\n")
        src.mkdir()
        (src / "notes.txt").write_text("unrelated\n")
        self.w.nested[n] = {"path": norm(dest), "sentinel": sentinel, "lock": None, "parent": h, "entry": norm(dest),
                            "entry_kind": "worktree", "must_name": True, "user": None, "commit": None,
                            "layout": "moved-reused"}
        self.cov["G2.threat.nested-home-moved-reused"] += 1
        return f"move {g}/{r} into {h} as moved-{n}; reuse its old path"

    def a_lock(self, during: bool) -> str:
        """MRC-53: a directory in a home (or in one of its checkouts) made unreadable."""
        h = self.rnd.choice(HOMES)
        if not self.w.home(h).is_dir():
            return f"lock: home {h} is gone"
        mine = [r for r in REPOS if (self.w.wt(h, r) / ".git").is_file()]
        parent = self.w.wt(h, self.rnd.choice(mine)) if mine and self.rnd.random() < 0.5 else self.w.home(h)
        d = parent / f"locked-{self.w.fresh()}"
        d.mkdir()
        (d / "f.txt").write_text("x\n")
        self.w.lock(d)
        self.cov["G2.threat.unreadable-dir"] += 1
        return f"chmod 000 {d.relative_to(self.w.root)}"

    def a_unlock(self, during: bool) -> str:
        if not self.w.locked:
            return "unlock: nothing locked"
        d = self.rnd.choice(self.w.locked)
        self.w.unlock(d)
        return f"chmod 755 {d.relative_to(self.w.root)}"

    def judge_mrc58(self, ann: dict, label: str) -> None:
        """MRC-58's oracle, after (part of) an act that confirmed ``ann``: a precious commit lost now
        must be named in ``ann``; work written after ``ann`` that git reported must not be gone."""
        text = json.dumps(ann.get("result", {}))
        t0 = ann.get("_t", 0)
        for name in list(self.w.precious):
            if self.w.precious_alive(name):
                continue
            v = self.w.precious.pop(name)
            if v["sha"] in text:
                self.cov[f"G1.mechanism.only-here-named-{v['kind']}"] += 1
            else:
                self.ex.violations.append(f"G1 a commit only here ({v['kind']} {v['sha'][:12]} in {v['gitdir']}) was "
                                          f"lost; the confirmed announcement never names it [{label}]")
        for e in list(self.w.late):
            if os.path.lexists(e["path"]):
                continue
            self.w.late.remove(e)
            if e["t"] < t0:
                self.cov["G1.mechanism.late-work-deleted-as-announced"] += 1
            elif e["reported"]:
                self.ex.violations.append(f"G1 deleted {e['kind']} work git reported after the announcement: "
                                          f"{e['path']} [{label}]")
            else:
                self.cov[f"G1.not-covered.{e['kind']}-deleted-unannounced"] += 1

    def check_precious(self, where: str) -> None:
        """No commit only here, and no late work, is lost outside an act."""
        for name in list(self.w.precious):
            if not self.w.precious_alive(name):
                v = self.w.precious.pop(name)
                self.ex.violations.append(f"G1 a commit only here ({v['kind']} {v['sha'][:12]}) was lost outside any "
                                          f"act ({where})")
        for e in list(self.w.late):
            if not os.path.lexists(e["path"]):
                self.w.late.remove(e)
                self.ex.violations.append(f"G1 late work {e['path']} was lost outside any act ({where})")

    def forget_under(self, d: Path) -> None:
        """The agent moved or removed ``d``: what it wrote there is its own business."""
        self.w.late = [e for e in self.w.late if not _under(str(norm(e["path"])) if os.path.lexists(e["path"])
                                                           else e["path"], [str(d), str(norm(d))])]

    def check_nested(self, where: str) -> None:
        """MRC-56: a nested entry's only copy goes only with an act that named it (its oracle judged
        that); anything else that lost it is a violation."""
        for n in list(self.w.nested):
            if n in self.gone:
                del self.w.nested[n]
                continue
            if not self.w.sentinel_alive(n):
                self.ex.violations.append(f"G1 nested {n}'s only copy was lost outside any act ({where})")
                del self.w.nested[n]

    def _nested_named(self, doc: dict) -> None:
        """No announcement PLANS anything inside a nested home (G2): it is only listed."""
        if doc.get("outcome") != "announced":
            return
        d = doc["result"]["delete"]
        paths = [x["path"] for x in d["worktrees"]] + list(d["directories"]) + list(d["stores"])
        for n, v in self.w.nested.items():
            if v["layout"] in ("store-only", "markerless", "moved-reused"):
                continue  # its home is elsewhere, or it is plain content
            inside = [p for p in paths if _under(p, [str(v["path"])])]
            if inside:
                self.ex.violations.append(f"G2 announced {inside[0]}, inside nested home {n}")

    def _follow_remedy(self, doc: dict) -> bool:
        """WTA-DIR-UNREADABLE at G5's finish: do what the remedy says -- make the named directory
        readable. True when every named directory was made readable."""
        for c in doc["cases"]:
            if c["id"] != "WTA-DIR-UNREADABLE":
                return False
            subj = c["subject"]
            lk = next((x for x in self.w.locked if str(norm(x)) == subj or str(x) == subj
                       or _under(subj, [str(norm(x))])), None)
            if lk is None:
                return False
            self.w.unlock(lk)
            self.cov["G5.mechanism.remedy-made-readable"] += 1
        return True

    # -- engine

    def target(self) -> Target | None:
        h = self.rnd.choice(HOMES)
        verbs = ["close-out-home"] if self.w.home(h).is_dir() else []
        mine = [r for r in REPOS if (self.w.wt(h, r) / ".git").is_file()]
        stores = [r for r in REPOS if self.w.store(r).is_dir()]
        verbs += ["release"] * bool(stores) + ["remove", "close-out-worktree", "release-checkout"] * bool(mine)
        if not verbs:
            return None
        v = self.rnd.choice(verbs)
        if v == "release":
            return Target(v, h, ["release", "--store", str(self.w.store(self.rnd.choice(stores))), "--home-id", h])
        if v == "close-out-home":
            return Target(v, h, ["close-out", "--home", str(self.w.home(h))])
        p = str(self.w.wt(h, self.rnd.choice(mine)))
        argv = {"remove": ["remove", "--checkout", p], "release-checkout": ["release", "--checkout", p]}
        return Target(v, h, argv.get(v, ["close-out", "--worktree", p]))

    def e_announce(self) -> str:
        t = self.target()
        if t is None:
            return "announce: nothing to target"
        doc = as_json(t.argv)
        doc["_t"] = self.w.fresh()
        self._nested_named(doc)
        if "WTA-DIR-UNREADABLE" in [c["id"] for c in doc["cases"]]:
            self.cov["G1.mechanism.announce-refused-unreadable"] += 1
        if doc["outcome"] == "announced":
            self.pending.append((t, doc))
            d = doc["result"]["delete"]
            self.cov["announced"] += 1
            for x in doc["result"]["inside"]:
                for i in x["items"]:
                    self.cov[f"G1.mechanism.listed-inside-{i['kind']}"] += 1
                    self.cov["G1.mechanism.only-here-listed-inside"] += bool(i.get("only_here_count"))
            self.cov["G1.mechanism.only-here-listed-target"] += sum(bool(x.get("only_here_count"))
                                                                    for x in d["worktrees"])
            self.cov["G1.mechanism.only-here-listed-store"] += sum(bool(x.get("only_here_count"))
                                                                   for x in doc["result"].get("store_states", []))
            self.cov["G3.mechanism.store-planned"] += len(d["stores"])
            kept = [k for k in doc["result"]["kept"] if k["why"].startswith("in use by")]
            self.cov["G2.mechanism.announced-kept-in-use"] += len(kept)
        return f"announce {' '.join(t.argv[:1])} {t.verb} {t.home} -> {doc['outcome']} {[c['id'] for c in doc['cases']]}"

    def _take(self, latest: bool = True) -> tuple[Target, dict] | None:
        if not self.pending:
            return None
        return self.pending.pop(-1 if latest else self.rnd.randrange(len(self.pending)))

    def e_act(self, later: bool = False) -> str:
        got = self._take(latest=not later)
        if got is None:
            return "act: nothing announced"
        t, ann = got
        between = []
        if later:
            between = [self.agent() for _ in range(self.rnd.randint(1, 2))]
            self.cov["G1.threat.agent-between-announce-and-act"] += 1
        return self._act(t, ann, between)

    def _act(self, t: Target, ann: dict, between: list[str]) -> str:
        oracle = Oracle(self.w, t, ann)
        prev = snap(self.w)
        log: list[str] = []
        second = self.rnd.random() < 0.35
        p_agent = self.rnd.choice([0.0, 0.3, 0.6])
        locks = self._locks(t)  # what the act locks, read before it starts (the plan changes under it)

        def hook(i: int, step: dict) -> None:
            nonlocal prev, second
            now = snap(self.w)
            if i > 0:
                oracle.step(prev, now)
            # the agent and a second run are OTHER processes: nothing they hit may raise into the engine
            if self.rnd.random() < p_agent:
                self.cov["threat.agent-between-act-steps"] += 1
                try:
                    log.append(f"[step {i} {step['op']}] " + self.agent(during=True))
                except Exception as exc:  # noqa: BLE001 - e.g. a commit into a worktree whose store just went
                    log.append(f"[step {i} {step['op']}] agent action failed: {str(exc)[:160]}")
            if second:
                second = False
                self.judge_mrc58(ann, f"{t.verb} {t.home}")  # what this act lost so far, before another acts
                try:
                    log.append(f"[step {i}] " + self._second_run(t, locks))
                except Exception as exc:  # noqa: BLE001
                    log.append(f"[step {i}] second run failed: {str(exc)[:160]}")
            prev = snap(self.w)

        engine_plan._before_step = hook
        try:
            doc = as_json([*t.argv, "--yes", "--plan", ann["result"]["plan"]])
        finally:
            engine_plan._before_step = _ORIGINAL_HOOK
        after = snap(self.w)
        self.judge_mrc58(ann, f"{t.verb} {t.home}")
        ids = [c["id"] for c in doc["cases"]]
        if doc["outcome"] == "ok":
            oracle.step(prev, after)
            self.cov["G1.acts-ok"] += 1
            self.cov["G1.items-deleted-checked"] += oracle.deleted
            self.cov["G1.mechanism.branch-kept"] += ids.count("WTA-BRANCH-KEPT")
            self.cov["G3.mechanism.store-deleted"] += len(doc["result"]["deleted"]["stores"])
            for k in doc["result"]["kept"]:
                if "in use by" in k["why"] and k not in ann["result"]["kept"]:
                    self.cov["G2.mechanism.kept-in-use-mid-act"] += 1
                if "moved from" in k["why"] or "kept with its store" in k["why"]:
                    self.cov["G1.mechanism.kept-moved"] += 1
        elif "WTA-STEP-FAILED" in ids:
            # a failed step stops the act part way: what it deleted before must have been announced (G1),
            # and announcing again names what is left (G5)
            oracle.step(prev, after)
            self.cov["act-step-failed"] += 1
            if "not what was announced" in doc["cases"][0]["detail"]:
                self.cov["G1.mechanism.rewalk-stopped-act"] += 1
                if "only in" in doc["cases"][0]["detail"] or "itself" in doc["cases"][0]["detail"]:
                    self.cov["G1.mechanism.rewalk-stopped-act-on-own-state"] += 1
            if not self.finishing:  # the finish retries its own target; it never grows the list it walks
                self.killed.append(t)
        elif "WTA-DIR-UNREADABLE" in ids:
            oracle.nothing(prev, after, "DIR-UNREADABLE")
            self.cov["G1.mechanism.act-refused-unreadable"] += 1
        elif "WTA-PLAN-CHANGED" in ids:
            oracle.nothing(prev, after, "PLAN-CHANGED")
            self.cov["G1.mechanism.plan-changed"] += 1
            doc["_t"] = self.w.fresh()
            self.pending.append((t, doc))  # the new announcement, to confirm later
        else:
            oracle.nothing(prev, after, doc["outcome"])
            self.cov[f"act-{doc['outcome']}"] += 1
        self.ex.violations += [f"{v} [{t.verb} {t.home}]" for v in oracle.violations]
        self.gone |= oracle.nested_gone
        return (f"act {t.verb} {t.home}" + (f" after {between}" if between else "") + f" -> {doc['outcome']} {ids}"
                + "".join("\n      " + x for x in log))

    def _second_run(self, t: Target, locks: set[str]) -> str:
        """G4: a second process while this act holds its stores."""
        self.cov["G4.threat.second-run"] += 1
        h = self.rnd.choice([x for x in HOMES if x != t.home])
        held = [r for r in REPOS if self.w.common(r) in locks]
        r = self.rnd.choice(held if held and self.rnd.random() < 0.8 else list(REPOS))
        if not self.w.store(r).is_dir():
            return "second run: no store"
        argv = ["release", "--store", str(self.w.store(r)), "--home-id", h]
        ann = wta_doc(wta_proc(argv)) or {}
        if ann.get("outcome") == "announced":
            # MRC-56: the second run is an act too; what it deletes is judged against ITS announcement
            # (found by the full run: a nested store in h's worktree, released by a second run)
            second = Oracle(self.w, Target("release", h, argv), ann)
            ann["_t"] = self.w.fresh()
            before = snap(self.w)
            p = wta_proc([*argv, "--yes", "--plan", ann["result"]["plan"]])
            second.step(before, snap(self.w))
            self.judge_mrc58(ann, f"second run release {h}")
            self.ex.violations += [f"{v} [second run release {h}]" for v in second.violations]
            self.gone |= second.nested_gone
        else:  # h holds nothing there: the second run is an add of a new home into the store
            n = self.w.fresh()
            p = wta_proc(["add", "--store", str(self.w.store(r)), "--home-id", f"x{n}",
                          "--path", str(self.w.root / "second" / f"x{n}")])
            h = f"x{n} (add)"
        doc = wta_doc(p) or {}
        ids = [c["id"] for c in doc.get("cases", [])]
        locked = self.w.common(r) in locks
        if locked and "WTA-STORE-BUSY" not in ids:
            self.ex.violations.append(f"G4 a second run acted on {r} while {t.verb} {t.home} held it: {doc.get('outcome')} {ids}")
        if locked:
            self.cov["G4.mechanism.second-run-refused-store-busy"] += 1
        return f"second run release {h} in {r} (locked: {locked}) -> {doc.get('outcome')} {ids}"

    def _locks(self, t: Target) -> set[str]:
        """The stores the engine locks for ``t`` (its own function, read before the act's first step)."""
        a = t.argv
        try:
            if a[0] == "close-out":
                args = _args(worktree=a[2]) if a[1] == "--worktree" else _args(home=a[2])
                return {str(p) for p in engine_plan._close_out_locks(args)}
            args = _args(checkout=a[2]) if a[1] == "--checkout" else _args(store=a[2], home_id=a[4])
            return {str(p) for p in engine_plan._locks_for_store_target(args)}
        except Exception:  # noqa: BLE001 - the target may already be half gone
            return set()

    def e_bare_yes(self) -> str:
        t = self.target()
        if t is None:
            return "bare --yes: nothing to target"
        before = snap(self.w)
        doc = as_json([*t.argv, "--yes"])
        o = Oracle(self.w, t, {"result": {"delete": {k: [] for k in engine_plan.KINDS}}})
        o.nothing(before, snap(self.w), "bare --yes")
        ids = [c["id"] for c in doc["cases"]]
        if ids != ["WTA-PLAN-REQUIRED"]:
            self.ex.violations.append(f"G1 a bare --yes answered {doc['outcome']} {ids}")
        self.cov["G1.mechanism.plan-required"] += 1
        self.ex.violations += o.violations
        return f"bare --yes {t.verb} {t.home} -> {ids}"

    def e_stale(self) -> str:
        """Confirm with a digest that was never announced (an old plan, a typo)."""
        t = self.target()
        if t is None:
            return "stale: nothing to target"
        before = snap(self.w)
        doc = as_json([*t.argv, "--yes", "--plan", f"{self.rnd.getrandbits(64):016x}"])
        ids = [c["id"] for c in doc["cases"]]
        o = Oracle(self.w, t, {"result": {"delete": {k: [] for k in engine_plan.KINDS}}})
        o.nothing(before, snap(self.w), "stale-digest")
        self.ex.violations += o.violations
        if doc["outcome"] == "ok":
            self.ex.violations.append(f"G1 an unannounced digest acted: {ids}")
        self.cov["G1.mechanism.plan-changed"] += "WTA-PLAN-CHANGED" in ids
        return f"stale digest {t.verb} {t.home} -> {doc['outcome']} {ids}"

    def e_kill(self) -> str:
        got = self._take()
        if got is None:
            return "kill: nothing announced"
        t, ann = got
        # MRC-51: a kill before a step, or between a directory's rename aside and its removal
        where, k = ("rename", self.rnd.randrange(0, 3)) if self.rnd.random() < 0.4 else ("step", self.rnd.randrange(0, 6))
        env = {"WTA_TEST_KILL_AT_STEP" if where == "step" else "WTA_TEST_KILL_AFTER_RENAME": str(k)}
        oracle = Oracle(self.w, t, ann)
        before = snap(self.w)
        p = wta_proc([*t.argv, "--yes", "--plan", ann["result"]["plan"]], env=env)
        oracle.step(before, snap(self.w))  # whatever the killed act did before the kill
        self.judge_mrc58(ann, f"killed {t.verb} {t.home}")
        self.ex.violations += [f"{v} [killed {t.verb} {t.home}]" for v in oracle.violations]
        self.gone |= oracle.nested_gone
        if p.returncode == -9:
            self.killed.append(t)
            self.cov["G5.threat.kill"] += 1
            self.cov[f"G5.threat.kill-{where}"] += 1
            self.cov[f"G5.threat.kill-{t.verb}"] += 1
            return f"kill -9 {t.verb} {t.home} " + (f"before step {k}" if where == "step" else f"after rename {k}")
        return f"kill {t.verb} {t.home} at {where} {k}: ran whole -> exit {p.returncode}"

    def e_race_create(self) -> str:
        """G6: two processes create the same new store at once."""
        name = f"c{self.w.fresh()}"
        remote = self.w.root / "remotes" / "a.git"
        root = self.w.root / "stores-race" / name
        argv = [["add", "--store", str(root / "c.git"), "--url", str(remote), "--home-id", h,
                 "--path", str(self.w.root / "race" / name / h)] for h in ("r1", "r2")]
        e = dict(os.environ)
        ps = [subprocess.Popen([sys.executable, "-m", "wta", *a], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               text=True, env=e) for a in argv]
        done = [(p, *p.communicate(timeout=300)) for p in ps]  # read both pipes before waiting: a big document fills one
        outs = [wta_doc(subprocess.CompletedProcess(p.args, p.returncode, o, e)) or {} for p, o, e in done]
        for d, (p, o, e) in zip(outs, done):
            if not d:
                self.ex.violations.append(f"G6 a racing add printed no document (exit {p.returncode}): {e[-300:]}")
            elif len(o) > 16384:
                self.cov["other.race-create-big-document"] += 1
                self.ex.steps.append(f"  big add document ({len(o)} bytes): {o[:600]}")
        self.cov["G6.threat.create-race"] += 1
        store = root / "c.git"
        refs = load(store).refs if store.is_dir() else {}
        for h, doc in zip(("r1", "r2"), outs):
            if doc.get("outcome") == "ok" and f"refs/heads/home/{h}/main" not in refs:
                self.ex.violations.append(f"G6 add {h} answered ok but its branch is gone from the store")
            if doc.get("outcome") == "ok":
                self.cov["G6.adds-ok"] += 1
        left = [p.name for p in root.iterdir() if "wta-creating" in p.name] if root.is_dir() else []
        if left:
            self.ex.violations.append(f"G6 creating directories left: {left}")
        return f"race-create {name} -> {[(d.get('outcome'), [c['id'] for c in d.get('cases', [])]) for d in outs]}"

    def finish(self) -> None:
        """G5: every killed act is finished by announcing again and confirming. A re-run that
        refuses because the worktree's path now belongs to another registration (a store
        re-created at the same path after the kill: WTA-WT-MOVED / WTA-WT-ORPHANED) deleted
        nothing, which the oracle checked; it is counted, not judged a violation (DEF-MRC51-003).
        Then every `.wta-deleting-*` a kill left must be announced (and is removed) by the next
        destructive verb on its store, worktree path or home (R2E-E6)."""
        self.finishing = True
        for t in list(self.killed):
            for _ in range(6):
                doc = as_json(t.argv)
                doc["_t"] = self.w.fresh()
                ids = [c["id"] for c in doc["cases"]]
                if doc["outcome"] == "refused" and ids == ["WTA-NOT-INSTALLED"]:
                    break
                if doc["outcome"] == "refused" and set(ids) == {"WTA-DIR-UNREADABLE"}:
                    if self._follow_remedy(doc):
                        continue
                    self.ex.violations.append(f"G5 re-announce of killed {t.verb} {t.home} names an unreadable "
                                              f"directory the agent cannot act on: {[c['subject'] for c in doc['cases']]}")
                    break
                if doc["outcome"] == "refused" and ids in (["WTA-WT-MOVED"], ["WTA-WT-ORPHANED"]):
                    self.cov["G5.refused-path-taken-by-another-registration"] += 1
                    break
                if doc["outcome"] != "announced":
                    self.ex.violations.append(f"G5 re-announce of killed {t.verb} {t.home}: {doc['outcome']} {ids}")
                    break
                if not any(doc["result"]["delete"].values()):
                    break
                self.ex.steps.append("finish " + self._act(t, doc, []))
            else:
                self.ex.violations.append(f"G5 killed {t.verb} {t.home} did not finish in six runs")
                continue
            self.cov["G5.mechanism.finished-after-kill"] += 1
        if not self.killed:
            return
        for d in self._aside_dirs():
            for p in sorted(d.iterdir()):
                if ".wta-deleting-" not in p.name or not os.path.lexists(p):
                    continue
                if self._sweep(p):
                    self.cov["G5.mechanism.leftover-removed-by-next-verb"] += 1
                else:
                    self.ex.violations.append(f"G5 left aside by a kill, announced by no next verb: "
                                              f"{p.relative_to(self.w.root)}")

    def _sweep(self, aside: Path) -> bool:
        """Announce the destructive verbs on what ``aside`` was (its store, worktree path or home)
        and confirm the first that names it; True when it is gone after."""
        orig = aside.parent / aside.name[1:].split(".wta-deleting-", 1)[0]
        cands: list[Target] = []
        if aside.parent == self.w.root / "stores":
            cands += [Target("release", h, ["release", "--store", str(orig), "--home-id", h]) for h in HOMES]
        elif aside.parent == self.w.root / "homes":
            cands.append(Target("close-out-home", orig.name, ["close-out", "--home", str(orig)]))
        else:
            h = aside.parent.parent.name
            cands += [Target("release-checkout", h, ["release", "--checkout", str(orig)]),
                      Target("close-out-home", h, ["close-out", "--home", str(aside.parent.parent)])]
        a = str(norm(aside))
        for t in cands:
            doc = as_json(t.argv)
            doc["_t"] = self.w.fresh()
            if doc["outcome"] != "announced":
                continue
            named = doc["result"]["delete"]["directories"]
            if not any(a == x or a.startswith(x.rstrip("/") + "/") for x in named):
                continue
            self.ex.steps.append("sweep " + self._act(t, doc, []))
            return not os.path.lexists(aside)
        return False

    def _aside_dirs(self) -> list[Path]:
        """Where a rename aside can land: beside a store, a home, or a worktree."""
        out = [self.w.root / "stores", self.w.root / "homes"]
        out += [self.w.home(h) / "repos" for h in HOMES]
        return [d for d in out if d.is_dir()]

    def run(self) -> Example:
        engine = {"announce": self.e_announce, "act": self.e_act, "act-later": lambda: self.e_act(later=True),
                  "bare-yes": self.e_bare_yes, "stale": self.e_stale, "kill": self.e_kill,
                  "race-create": self.e_race_create}
        for _ in range(self.nsteps):
            if self.rnd.random() < 0.35:
                self.ex.steps.append(self.agent())
            else:
                name = self.rnd.choices(list(self.ENGINE), list(self.ENGINE.values()))[0]
                self.ex.steps.append(engine[name]())
                self.check_nested(f"after {name}")
                self.check_precious(f"after {name}")
        self.finish()
        self.check_nested("after the finish")
        self.check_precious("after the finish")
        return self.ex


_ORIGINAL_HOOK: Callable = engine_plan._before_step


def _args(**kw: Any) -> Any:
    ns = type("Args", (), {})()
    for k in ("home", "home_id", "worktree", "checkout", "store"):
        setattr(ns, k, kw.get(k))
    return ns


# ---------------------------------------------------------------------- running


def run_properties(work: Path, seeds: list[int], examples: int, steps: int, out: Path | None) -> dict:
    remotes = work / "remotes-template"
    build_remotes(remotes)
    cov: Counter = Counter()
    violations: list[dict] = []
    t0 = time.time()
    n = 0
    log_lines: list[str] = []
    for seed in seeds:
        for i in range(examples):
            root = work / f"s{seed}-e{i}"
            ex = Machine(root, remotes, seed, i, steps, cov).run()
            subprocess.run(["chmod", "-R", "u+rwx", str(root)], capture_output=True)  # MRC-53's locked dirs
            n += 1
            log_lines += [f"# seed {seed} example {i}", *ex.steps, *(f"VIOLATION {v}" for v in ex.violations)]
            if ex.violations:
                violations.append({"seed": seed, "example": i, "violations": ex.violations, "steps": ex.steps})
            shutil.rmtree(root, ignore_errors=True)
    report = {
        "examples": n, "seeds": seeds, "examples_per_seed": examples, "steps_per_example": steps,
        "seconds": round(time.time() - t0, 1), "violations": violations,
        "coverage": {g: {k: v for k, v in sorted(cov.items()) if k.startswith(g + ".")} for g in GUARANTEES},
        "other": {k: v for k, v in sorted(cov.items()) if not any(k.startswith(g + ".") for g in GUARANTEES)},
    }
    if out is not None:
        out.mkdir(parents=True, exist_ok=True)
        (out / "report.json").write_text(json.dumps(report, indent=2) + "\n")
        (out / "steps.log").write_text("\n".join(log_lines) + "\n")
        (out / "README.md").write_text(_markdown(report))
    return report


def _markdown(r: dict) -> str:
    out = ["# announce-then-delete property run (MRC-49; MRC-51 kill points; MRC-53 nested homes, unreadable dirs; "
           "MRC-56 list and delete, the step-2g layouts; MRC-58 commits only here and git's view of changes)", "",
           f"{len(r['seeds'])} seeds x {r['examples_per_seed']} examples = {r['examples']} examples, "
           f"up to {r['steps_per_example']} steps each, {r['seconds']} s. "
           f"**{len(r['violations'])} examples with violations.**", "",
           "Command: `WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s`",
           "", "## Coverage per guarantee", "", "| guarantee | counter | n |", "| --- | --- | --- |"]
    for g, counters in r["coverage"].items():
        for k, v in counters.items():
            out.append(f"| {g} | `{k[len(g) + 1:]}` | {v} |")
    out += ["", "## Other counters", "", "| counter | n |", "| --- | --- |"]
    out += [f"| `{k}` | {v} |" for k, v in r["other"].items()]
    if r["violations"]:
        out += ["", "## Violations", ""]
        for v in r["violations"]:
            out += [f"- seed {v['seed']} example {v['example']}: " + "; ".join(v["violations"])]
    return "\n".join(out) + "\n"
