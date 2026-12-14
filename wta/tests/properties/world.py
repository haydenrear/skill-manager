"""The world one example runs in: real git repositories and real skill-manager homes.

A *topology* fixes which homes exist when an example starts. Its fixture is built once per
session with the real CLI (install, home clone, git worktree add) at ``<scratch>/w`` and
kept as a copy-on-write template; every example restores the template to the SAME path, so
the absolute paths inside records and worktree registrations stay true.

    <scratch>/w/remotes/{mono,skill,proj}.git     local bare "upstreams"
    <scratch>/w/upstream/{mono,skill}             working clones that push to them
    <scratch>/w/proj                              the operator's project checkout
    <scratch>/w/proj/.skill-manager               the root home: hello-mono-repo + pbt-skill
    <scratch>/w/homes/<w1|w2>/.skill-manager      worktree homes (home clone, repos shared)
    <scratch>/w/homes/p1/.skill-manager           a private-clone home (repos=private)
    <scratch>/w/proj-T-1                          a ticket worktree (feature/T-1) ...
    <scratch>/w/proj-T-1/.skill-manager           ... and its home

The operator actions here are git and filesystem only. They are the rules' vocabulary;
none of them is a scenario.
"""

from __future__ import annotations

import os
import shutil
import subprocess
from dataclasses import dataclass, field
from pathlib import Path

from .sandbox import REPO, Proc, Sandbox

MONO = "hello-mono-repo"
SKILL = "pbt-skill"
UNITS = (MONO, SKILL)

TOPOLOGIES: dict[str, tuple[str, ...]] = {
    "solo": (),
    "private": ("p1",),
    "worktrees": ("w1", "w2"),
    "ticket": ("t1",),
    "mixed": ("w1", "p1", "t1"),
}

CHILD_KIND = {"w1": "worktree", "w2": "worktree", "p1": "private", "t1": "ticket"}

FIXED_DATE = "2026-01-01T00:00:00+0000"


@dataclass
class Home:
    name: str
    kind: str  # root | worktree | private | ticket
    path: Path  # the .skill-manager directory
    state: str = "present"  # present | moved | deleted

    @property
    def container(self) -> Path:
        """The directory a move or delete acts on: the home's parent."""
        return self.path.parent


def _git_env(n: int) -> dict[str, str]:
    # Fixed dates make every SHA a function of the sequence, so a seed replays exactly.
    return {"GIT_AUTHOR_DATE": FIXED_DATE, "GIT_COMMITTER_DATE": FIXED_DATE}


class Fixtures:
    """Builds each topology once and restores it per example."""

    def __init__(self, sb: Sandbox) -> None:
        self.sb = sb
        self.live = sb.root / "w"
        self.templates = sb.root / "tpl"
        self.templates.mkdir(exist_ok=True)
        self.build_log: list[str] = []

    def _git(self, cwd: Path, *args: str) -> Proc:
        p = self.sb.run(["git", *args], cwd=cwd, extra=_git_env(0))
        if p.exit_code != 0:
            raise RuntimeError(f"fixture git {args} in {cwd} failed: {p.output}")
        return p

    def _sm(self, home: Path, *args: str) -> Proc:
        p = self.sb.sm(home, *args, cwd=self.live)
        self.build_log.append(f"$ skill-manager {' '.join(args)}  [exit {p.exit_code}]")
        return p

    def _wipe_live(self) -> None:
        if self.live.exists():
            subprocess.run(["chmod", "-R", "u+rwX", str(self.live)], capture_output=True)
            shutil.rmtree(self.live)

    def restore(self, topo: str) -> "World":
        tpl = self.templates / topo
        if not tpl.exists():
            self.build(topo)
        self._wipe_live()
        subprocess.run(["cp", "-cR", str(tpl), str(self.live)], check=True)
        return World(self.sb, topo)

    def build(self, topo: str) -> None:
        self._wipe_live()
        w = self.live
        w.mkdir(parents=True)
        remotes = w / "remotes"
        remotes.mkdir()
        up = w / "upstream"
        up.mkdir()
        # hello-mono-repo, published once.
        mono = up / MONO
        shutil.copytree(REPO / "examples" / MONO, mono)
        self._git(mono, "init", "-q", "-b", "main")
        self._git(mono, "add", "-A")
        self._git(mono, "commit", "-q", "-m", "hello-mono-repo")
        self._git(w, "clone", "-q", "--bare", str(mono), str(remotes / "mono.git"))
        self._git(mono, "remote", "add", "origin", str(remotes / "mono.git"))
        self._git(mono, "fetch", "-q", "origin")
        self._git(mono, "branch", "-q", "--set-upstream-to=origin/main", "main")
        # pbt-skill, two published commits A (old) and B (head).
        skill = up / SKILL
        skill.mkdir()
        (skill / "SKILL.md").write_text(f"---\nname: {SKILL}\ndescription: A property-harness skill.\n---\n\n# {SKILL}\n")
        (skill / "skill-manager.toml").write_text(
            f'skill_references = []\n\n[skill]\nname = "{SKILL}"\nversion = "0.1.0"\n')
        self._git(skill, "init", "-q", "-b", "main")
        self._git(skill, "add", "-A")
        self._git(skill, "commit", "-q", "-m", "A")
        with (skill / "SKILL.md").open("a") as f:
            f.write("\nrevision B\n")
        self._git(skill, "commit", "-q", "-am", "B")
        self._git(w, "clone", "-q", "--bare", str(skill), str(remotes / "skill.git"))
        self._git(skill, "remote", "add", "origin", str(remotes / "skill.git"))
        self._git(skill, "fetch", "-q", "origin")
        self._git(skill, "branch", "-q", "--set-upstream-to=origin/main", "main")
        # The operator's project, its home ignored.
        projw = up / "proj"
        projw.mkdir()
        (projw / "README.md").write_text("# project\n")
        (projw / ".gitignore").write_text(".skill-manager/\n.claude/\n.codex/\n.gemini/\n")
        self._git(projw, "init", "-q", "-b", "main")
        self._git(projw, "add", "-A")
        self._git(projw, "commit", "-q", "-m", "project")
        self._git(w, "clone", "-q", "--bare", str(projw), str(remotes / "proj.git"))
        shutil.rmtree(projw)
        self._git(w, "clone", "-q", str(remotes / "proj.git"), str(w / "proj"))
        root = w / "proj" / ".skill-manager"
        root.mkdir()
        for coord in (f"git+file://{remotes / 'mono.git'}", f"git+file://{remotes / 'skill.git'}"):
            p = self._sm(root, "install", coord, "--yes")
            if p.exit_code != 0:
                raise RuntimeError(f"fixture install {coord} failed:\n{p.output}")
        for child in TOPOLOGIES[topo]:
            kind = CHILD_KIND[child]
            if kind == "ticket":
                self._git(w / "proj", "worktree", "add", "-q", "-b", "feature/T-1", str(w / "proj-T-1"), "main")
                dest = w / "proj-T-1" / ".skill-manager"
                args = ("home", "clone", "--from", str(root), "--to", str(dest))
            else:
                dest = w / "homes" / child / ".skill-manager"
                dest.parent.mkdir(parents=True, exist_ok=True)
                args = ("home", "clone", "--from", str(root), "--to", str(dest))
                if kind == "private":
                    args += ("--cache", "repos=private")
            p = self._sm(root, *args)
            # A private clone's copy verification may exit 1 with the copy in place
            # (MRC-22-DF-03); the precondition is the home, not the exit code.
            if not (dest / "installed").is_dir():
                raise RuntimeError(f"fixture home clone {child} failed:\n{p.output}")
        subprocess.run(["cp", "-cR", str(w), str(self.templates / topo)], check=True)


@dataclass
class World:
    sb: Sandbox
    topo: str
    homes: dict[str, Home] = field(default_factory=dict)
    counter: int = 0
    #: operator-written files: path -> content (untracked files and home files)
    files: dict[str, str] = field(default_factory=dict)
    #: uncommitted edits of tracked files: path -> full content after the edit
    edits: dict[str, str] = field(default_factory=dict)
    #: refs the operator damaged: (git common dir, refname) -> the sha it held
    damaged: dict[tuple[str, str], str] = field(default_factory=dict)
    #: records the operator damaged: (home name, unit)
    corrupt_records: set[tuple[str, str]] = field(default_factory=set)
    #: what kind each operator file is: untracked | home | edit
    file_kind: dict[str, str] = field(default_factory=dict)
    #: provenance: operator commit sha -> the home whose checkout it was made in
    made_in: dict[str, str] = field(default_factory=dict)
    #: homes whose worktree registration a product op aimed at ANOTHER home removed
    pruned_by_product: set[str] = field(default_factory=set)
    #: side branches the operator made: checkout path -> branch names
    sides: dict[str, list[str]] = field(default_factory=dict)
    #: original container of each moved home -> home name
    moved_from: dict[str, str] = field(default_factory=dict)
    #: copied units (MRC-42): directory -> (source remote, commit it was copied at)
    copies: dict[str, tuple[str, str]] = field(default_factory=dict)
    log: list[str] = field(default_factory=list)

    def __post_init__(self) -> None:
        w = self.live
        self.homes["root"] = Home("root", "root", w / "proj" / ".skill-manager")
        for child in TOPOLOGIES[self.topo]:
            kind = CHILD_KIND[child]
            path = (w / "proj-T-1" / ".skill-manager") if kind == "ticket" else (w / "homes" / child / ".skill-manager")
            self.homes[child] = Home(child, kind, path)

    @property
    def live(self) -> Path:
        return self.sb.root / "w"

    @property
    def root(self) -> Home:
        return self.homes["root"]

    @property
    def proj(self) -> Path:
        return self.live / "proj"

    def present_homes(self) -> list[Home]:
        return [h for h in self.homes.values() if h.state != "deleted" and h.path.is_dir()]

    def child_homes(self) -> list[Home]:
        return [h for h in self.present_homes() if h.kind != "root"]

    # ------------------------------------------------------------------ checkouts

    def checkouts(self) -> list[Path]:
        """Every working tree an operator could act in, in a stable order."""
        out: list[Path] = []
        for h in self.present_homes():
            for rel in (f"repos/{MONO}", f"skills/{SKILL}"):
                c = h.path / rel
                if (c / ".git").exists() and self._is_repo(c):
                    out.append(c)
        out.append(self.proj)
        t1 = self.homes.get("t1")
        if t1 is not None and t1.state != "deleted" and t1.container.is_dir() and self._is_repo(t1.container):
            out.append(t1.container)
        return out

    def primaries(self) -> list[Path]:
        """Checkouts that own a common git dir with linked worktrees (for prune)."""
        out = []
        p = self.root.path / "repos" / MONO
        if (p / ".git").is_dir():
            out.append(p)
        out.append(self.proj)
        return out

    def _is_repo(self, c: Path) -> bool:
        return self.git(c, "rev-parse", "--git-dir", quiet=True).exit_code == 0

    def git(self, cwd: Path, *args: str, quiet: bool = False) -> Proc:
        return self.sb.run(["git", *args], cwd=cwd, extra=_git_env(self.counter))

    def home_of(self, p: Path) -> str | None:
        """The home whose directory holds ``p`` (the ticket worktree counts as t1's)."""
        for h in self.homes.values():
            if Path(p).is_relative_to(h.container) and h.kind != "root":
                return h.name
        return "root" if Path(p).is_relative_to(self.root.path) else None

    def _made(self, c: Path, rev: str = "HEAD") -> None:
        sha = self.git(c, "rev-parse", rev).stdout.strip()
        owner = self.home_of(c)
        if len(sha) == 40 and owner:
            self.made_in[sha] = owner

    def next(self) -> int:
        self.counter += 1
        return self.counter

    def note(self, line: str) -> None:
        self.log.append(line)

    def rel(self, p: Path | str) -> str:
        try:
            return str(Path(p).relative_to(self.live))
        except ValueError:
            return str(p)

    def common_dir(self, c: Path) -> Path | None:
        if not Path(c).is_dir():
            return None
        p = self.git(c, "rev-parse", "--path-format=absolute", "--git-common-dir", quiet=True)
        return Path(p.stdout.strip()) if p.exit_code == 0 else None

    def branches(self, c: Path, prefix: str = "side-") -> list[str]:
        p = self.git(c, "for-each-ref", "--format=%(refname:short)", f"refs/heads/{prefix}*")
        return sorted(b for b in p.stdout.split() if b)

    def tracked_file(self, c: Path) -> str | None:
        for name in ("README.md", "SKILL.md"):
            if (c / name).is_file():
                return name
        return None

    # ------------------------------------------------------------------ operator actions

    def commit(self, c: Path) -> str:
        n = self.next()
        f = c / f"op-{n}.txt"
        f.write_text(f"operator commit {n}\n")
        self.git(c, "add", f.name)
        p = self.git(c, "commit", "-q", "-m", f"op-{n}", "--", f.name)
        self._made(c)
        return f"commit op-{n} in {self.rel(c)} [exit {p.exit_code}]"

    def side_branch(self, c: Path) -> str:
        n = self.next()
        b = f"side-{n}"
        if self.git(c, "switch", "-q", "-c", b).exit_code != 0:
            return f"side branch {b} in {self.rel(c)}: switch refused"
        f = c / f"side-{n}.txt"
        f.write_text(f"side {n}\n")
        self.git(c, "add", f.name)
        self.git(c, "commit", "-q", "-m", b, "--", f.name)
        self._made(c)
        self.git(c, "switch", "-q", "-")
        self.sides.setdefault(str(c), []).append(b)
        return f"side branch {b} with one commit in {self.rel(c)}, switched back"

    def detach_commit(self, c: Path) -> str:
        n = self.next()
        self.git(c, "switch", "-q", "--detach")
        f = c / f"detached-{n}.txt"
        f.write_text(f"detached {n}\n")
        self.git(c, "add", f.name)
        p = self.git(c, "commit", "-q", "-m", f"detached-{n}", "--", f.name)
        self._made(c)
        return f"detach HEAD and commit detached-{n} in {self.rel(c)} [exit {p.exit_code}]"

    def stash(self, c: Path) -> str:
        name = self.tracked_file(c)
        if name is None:
            return f"stash in {self.rel(c)}: no tracked file"
        n = self.next()
        with (c / name).open("a") as fh:
            fh.write(f"\nstashed {n}\n")
        p = self.git(c, "stash", "push", "-q", "-m", f"stash-{n}", "--", name)
        self._made(c, "refs/stash")
        return f"stash an edit of {name} in {self.rel(c)} [exit {p.exit_code}]"

    def edit(self, c: Path) -> str:
        name = self.tracked_file(c)
        if name is None:
            return f"edit in {self.rel(c)}: no tracked file"
        n = self.next()
        with (c / name).open("a") as fh:
            fh.write(f"\nedited {n}\n")
        self.edits[str(c / name)] = (c / name).read_text()
        self.file_kind[str(c / name)] = "edit"
        return f"edit {name} (uncommitted) in {self.rel(c)}"

    def untracked(self, c: Path) -> str:
        n = self.next()
        f = c / f"notes-{n}.md"
        f.write_text(f"operator notes {n}\n")
        self.files[str(f)] = f.read_text()
        self.file_kind[str(f)] = "untracked"
        return f"drop untracked {f.name} in {self.rel(c)}"

    def reset_side(self, c: Path, branch: str) -> str:
        p = self.git(c, "update-ref", "-m", "reset: moving to parent", f"refs/heads/{branch}", f"{branch}~1")
        return f"reset {branch} to its parent in {self.rel(c)} [exit {p.exit_code}]"

    def expire_reflog(self, c: Path, scope: str) -> str:
        if scope == "all":
            p = self.git(c, "reflog", "expire", "--expire=now", "--expire-unreachable=now", "--all")
        else:
            p = self.git(c, "reflog", "expire", "--expire=now", "--expire-unreachable=now", "HEAD")
        return f"expire reflog ({scope}) in {self.rel(c)} [exit {p.exit_code}]"

    def side_targets(self) -> list[tuple[Path, str]]:
        return [(Path(c), b) for c, bs in sorted(self.sides.items()) for b in bs if Path(c).is_dir()]

    def corrupt_ref(self, c: Path, branch: str, mode: str) -> str:
        common = self.common_dir(c)
        if common is None:
            return f"corrupt ref in {self.rel(c)}: not a repository"
        sha = self.git(c, "rev-parse", f"refs/heads/{branch}").stdout.strip()
        # A packed ref has no loose file; write one so there is a file to damage.
        loose = common / "refs" / "heads" / branch
        if not loose.exists():
            loose.parent.mkdir(parents=True, exist_ok=True)
            loose.write_text(sha + "\n")
        if len(sha) == 40:
            self.damaged[(str(common), f"refs/heads/{branch}")] = sha
        if mode == "chmod":
            loose.chmod(0)
        else:
            loose.write_text("not-a-sha\n")
        return f"corrupt ref {branch} ({mode}) in {self.rel(c)}"

    def corrupt_record(self, h: Home, unit: str) -> str:
        rec = h.path / "installed" / f"{unit}.json"
        if not rec.is_file():
            return f"corrupt record {unit} in {h.name}: no record"
        data = rec.read_bytes()[:40]
        rec.write_bytes(data)
        self.corrupt_records.add((h.name, unit))
        return f"truncate installed/{unit}.json to 40 bytes in home {h.name}"

    def drop_home_file(self, h: Home, where: str) -> str:
        n = self.next()
        f = h.path / where
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(f"#!/bin/sh\necho operator {n}\n" if where.startswith("bin/") else f"operator notes {n}\n")
        if where.startswith("bin/"):
            f.chmod(0o755)
        self.files[str(f)] = f.read_text()
        self.file_kind[str(f)] = "home"
        return f"drop operator file {where} in home {h.name}"

    def _repath(self, old: Path, new: Path) -> None:
        o, n = str(old), str(new)

        def moved(p: str) -> str:
            return n + p[len(o):] if p == o or p.startswith(o + "/") else p

        self.files = {moved(k): v for k, v in self.files.items()}
        self.sides = {moved(k): v for k, v in self.sides.items()}
        self.file_kind = {moved(k): v for k, v in self.file_kind.items()}
        self.edits = {moved(k): v for k, v in self.edits.items()}
        self.damaged = {(moved(g), r): s for (g, r), s in self.damaged.items()}
        self.copies = {moved(k): v for k, v in self.copies.items()}

    def _forget_under(self, d: Path) -> None:
        pre = str(d) + "/"
        self.files = {k: v for k, v in self.files.items() if not k.startswith(pre)}
        self.sides = {k: v for k, v in self.sides.items() if not (k + "/").startswith(pre)}
        self.file_kind = {k: v for k, v in self.file_kind.items() if not k.startswith(pre)}
        self.edits = {k: v for k, v in self.edits.items() if not k.startswith(pre)}
        self.damaged = {(g, r): s for (g, r), s in self.damaged.items() if not (g + "/").startswith(pre)}
        self.copies = {k: v for k, v in self.copies.items() if not (k + "/").startswith(pre)}

    def move_home(self, h: Home) -> str:
        old = h.container
        new = old.with_name(old.name + "-moved")
        if new.exists():
            return f"move home {h.name}: {self.rel(new)} exists"
        os.rename(old, new)
        self._repath(old, new)
        self.moved_from[str(old)] = h.name
        h.path = new / ".skill-manager"
        h.state = "moved"
        return f"move home {h.name}: {self.rel(old)} -> {self.rel(new)}"

    def delete_home(self, h: Home) -> str:
        d = h.container
        subprocess.run(["chmod", "-R", "u+rwX", str(d)], capture_output=True)
        shutil.rmtree(d, ignore_errors=True)
        self._forget_under(d)
        h.state = "deleted"
        return f"delete home {h.name}: rm -rf {self.rel(d)}"

    def prune(self, c: Path) -> str:
        p = self.git(c, "worktree", "prune")
        return f"git worktree prune in {self.rel(c)} [exit {p.exit_code}]"

    def upstream_commit(self, which: str) -> str:
        n = self.next()
        u = self.live / "upstream" / which
        f = u / f"upstream-{n}.txt"
        f.write_text(f"upstream {n}\n")
        self.git(u, "add", f.name)
        self.git(u, "commit", "-q", "-m", f"upstream-{n}")
        p = self.git(u, "push", "-q", "origin", "main")
        return f"publish upstream commit upstream-{n} to {which} [exit {p.exit_code}]"

    # ------------------------------------------------------------------ MRC-42 rules
    # The step-2 review's reproductions, as operator vocabulary (no scenario: which home, which
    # checkout and what follows are still drawn).

    def _untracked_in(self, d: Path, n: int) -> str:
        f = d / f"notes-{n}.md"
        f.write_text(f"operator notes {n}\n")
        self.files[str(f)] = f.read_text()
        self.file_kind[str(f)] = "untracked"
        return f.name

    def move_checkout_into_home(self, h: Home) -> str:
        """E1: the operator makes a worktree of the root mono-repo OUTSIDE every home
        (`git worktree add`), drops a file in it, and moves it into home ``h`` with `mv`."""
        n = self.next()
        primary = self.root.path / "repos" / MONO
        if not (primary / ".git").is_dir():
            return f"move a checkout into home {h.name}: the root {MONO} is not a clone"
        out = self.live / "outside" / f"wt-{n}"
        out.parent.mkdir(exist_ok=True)
        p = self.git(primary, "worktree", "add", "-q", "--detach", str(out))
        if p.exit_code != 0:
            return f"move a checkout into home {h.name}: git worktree add refused [exit {p.exit_code}]"
        name = self._untracked_in(out, n)
        dest = h.path / f"moved-in-{n}"
        os.rename(out, dest)
        self._repath(out, dest)
        return f"git worktree add {self.rel(out)} (root {MONO}), drop {name}, mv it into home {h.name} as {self.rel(dest)}"

    def separate_git_dir_clone(self, h: Home) -> str:
        """E1: a clone in home ``h`` whose git dir lives outside it (`--separate-git-dir`), with
        an unpushed commit and an untracked file."""
        n = self.next()
        gd = self.live / "gitdirs" / f"sep-{n}.git"
        gd.parent.mkdir(exist_ok=True)
        dest = h.path / f"sep-{n}"
        p = self.git(self.live, "clone", "-q", "--separate-git-dir", str(gd), str(self.live / "remotes" / "skill.git"),
                     str(dest))
        if p.exit_code != 0:
            return f"separate-git-dir clone in home {h.name}: clone failed [exit {p.exit_code}]"
        self.commit(dest)
        name = self._untracked_in(dest, n)
        return f"git clone --separate-git-dir {self.rel(gd)} skill.git {self.rel(dest)}; one commit and {name} in it"

    def reclone_targets(self) -> list[Path]:
        t1 = self.homes.get("t1")
        skip = {self.proj, t1.container if t1 else None}
        return [c for c in self.checkouts() if c not in skip and (c / ".git").is_file()]

    def reclone(self, c: Path) -> str:
        """E3: a linked worktree's directory is deleted and its unit re-cloned at the same path:
        the store still holds the old registration (its HEAD, HEAD reflog)."""
        unit = MONO if f"/repos/{MONO}" in str(c) else SKILL
        remote = self.live / "remotes" / ("mono.git" if unit == MONO else "skill.git")
        subprocess.run(["chmod", "-R", "u+rwX", str(c)], capture_output=True)
        shutil.rmtree(c, ignore_errors=True)
        self._forget_under(c)
        p = self.git(self.live, "clone", "-q", str(remote), str(c))
        return f"rm -rf {self.rel(c)} and git clone {remote.name} there again [exit {p.exit_code}]"

    def local_tracking_ref(self, c: Path, mode: str) -> str:
        """E4: a remote-tracking ref written locally (`git update-ref refs/remotes/origin/...`):
        no remote holds its commit. ``only``: the commit's branch is deleted, so the tracking
        ref (and HEAD's reflog) are all that name it; ``head``: it is also on HEAD's branch."""
        n = self.next()
        ref = f"refs/remotes/origin/wip-{n}"
        if mode == "head":
            line = self.commit(c)
            p = self.git(c, "update-ref", ref, "HEAD")
            return f"{line}; git update-ref {ref} HEAD [exit {p.exit_code}]"
        b = f"wip-{n}"
        if self.git(c, "switch", "-q", "-c", b).exit_code != 0:
            return f"tracking ref {ref} in {self.rel(c)}: switch refused"
        f = c / f"wip-{n}.txt"
        f.write_text(f"wip {n}\n")
        self.git(c, "add", f.name)
        self.git(c, "commit", "-q", "-m", b, "--", f.name)
        self._made(c)
        p = self.git(c, "update-ref", ref, "HEAD")
        self.git(c, "switch", "-q", "-")
        self.git(c, "branch", "-q", "-D", b)
        return (f"commit wip-{n} on a new branch in {self.rel(c)}, git update-ref {ref} to it [exit {p.exit_code}], "
                f"delete the branch")

    def copy_unit(self, h: Home) -> str:
        """Copied units with provenance: pbt-skill's files at a published commit, copied into
        home ``h`` with no .git (as a copy install leaves them), then edited."""
        import tarfile
        n = self.next()
        shas = self.skill_shas()
        if not shas:
            return f"copy a unit into home {h.name}: no published commits"
        which = "A" if n % 2 else "B"
        sha = shas[which]
        dest = h.path / "skills" / f"{SKILL}-copy-{n}"
        tar = self.sb.root / "tmp" / f"copy-{n}.tar"
        tar.parent.mkdir(exist_ok=True)
        p = self.git(self.live / "remotes" / "skill.git", "archive", "-o", str(tar), sha)
        if p.exit_code != 0:
            return f"copy a unit into home {h.name}: git archive failed"
        dest.mkdir(parents=True)
        with tarfile.open(tar) as tf:
            tf.extractall(dest, filter="data")
        tar.unlink()
        with (dest / "SKILL.md").open("a") as fh:
            fh.write(f"\nlocal edit {n}\n")
        self.edits[str(dest / "SKILL.md")] = (dest / "SKILL.md").read_text()
        self.file_kind[str(dest / "SKILL.md")] = "edit"
        name = self._untracked_in(dest, n)
        self.copies[str(dest)] = (str(self.live / "remotes" / "skill.git"), sha)
        return f"copy {SKILL} at {which} into {self.rel(dest)} (no .git), edit SKILL.md, drop {name}"

    def skill_shas(self) -> dict[str, str]:
        """The published commits of pbt-skill: A (first) and B (second)."""
        p = self.git(self.live / "remotes" / "skill.git", "rev-list", "--reverse", "main")
        shas = p.stdout.split()
        return {"A": shas[0], "B": shas[1]} if len(shas) >= 2 else {}

    # ------------------------------------------------------------------ MRC-45 rules
    # The step-2b review's classes, as operator vocabulary (again no scenario: which checkout,
    # which home and what follows are drawn). The non-wta writer between judge and act and the
    # two creators of one store are adapters (wta_engine.py: wta-cas, wta-create-race).

    def local_remote(self, c: Path, where: str) -> str:
        """R2B-E1: a remote whose URL is a local path inside what an operation judges: the
        store itself, this checkout, its home, or (file://) this checkout."""
        n = self.next()
        common = self.common_dir(c)
        if common is None:
            return f"local remote in {self.rel(c)}: not a repository"
        home = self.home_of(c)
        hpath = self.homes[home].path if home in self.homes else c
        url = {"store": str(common), "checkout": str(c), "home": str(hpath), "file": f"file://{c}"}[where]
        p = self.git(c, "remote", "add", f"self-{n}", url)
        return f"git remote add self-{n} <{where}: {self.rel(url.removeprefix('file://'))}> in {self.rel(c)} [exit {p.exit_code}]"

    def gitlink_nested(self, c: Path) -> str:
        """R2B-E3: a repository nested at a gitlink path of checkout ``c`` (the gitlink committed,
        no .gitmodules, never `submodule init`), with private work on a side branch: `git status`
        in ``c`` is clean."""
        n = self.next()
        sub = f"lib-{n}"
        d = c / sub
        p = self.git(self.live, "clone", "-q", str(self.live / "remotes" / "skill.git"), str(d))
        if p.exit_code != 0:
            return f"gitlink {sub} in {self.rel(c)}: clone failed"
        self.git(d, "switch", "-q", "-c", f"private-{n}")
        f = d / f"private-{n}.txt"
        f.write_text(f"private {n}\n")
        self.git(d, "add", f.name)
        self.git(d, "commit", "-q", "-m", f"private-{n}")
        self._made(d)
        self.git(d, "switch", "-q", "main")
        sha = self.git(d, "rev-parse", "HEAD").stdout.strip()
        self.git(c, "update-index", "--add", "--cacheinfo", f"160000,{sha},{sub}")
        q = self.git(c, "commit", "-q", "-m", f"gitlink {sub}", "--", sub)
        self._made(c)
        return f"clone skill.git into {self.rel(d)}, private-{n} commit there, commit it as a gitlink in {self.rel(c)} [exit {q.exit_code}]"

    def stray_swap_dir(self, c: Path) -> str:
        """R2B-E5: a directory named like adopt's swap dir (`.wta-adopting.git`) in a checkout,
        holding an operator file -- not a git dir an interrupted adopt set aside."""
        n = self.next()
        d = c / ".wta-adopting.git"
        d.mkdir(exist_ok=True)
        f = d / f"notes-{n}.md"
        f.write_text(f"operator notes {n}\n")
        self.files[str(f)] = f.read_text()
        self.file_kind[str(f)] = "untracked"
        return f"mkdir {self.rel(d)} with {f.name} in it"

    def stale_journal(self, gd: Path, target: Path, mode: str) -> str:
        """R2B-E6: a journal an interrupted wta left in ``store``, naming ``target`` RELATIVE to
        the directory the harness runs wta from (``old``: no cwd recorded, as before MRC-45),
        or relative to another directory it records (``cwd``)."""
        j = gd / "wta" / "journal.json"
        if j.exists():
            return f"stale journal in {self.rel(gd)}: one is already there"
        j.parent.mkdir(parents=True, exist_ok=True)
        rel = os.path.relpath(target, self.live)
        doc = {"verb": "release", "argv": ["release", "--checkout", rel], "pid": 1, "started": 0}
        if mode == "cwd":
            doc["cwd"] = str(self.live / "elsewhere")
        j.write_text(__import__("json").dumps(doc) + "\n")
        return f"journal in {self.rel(gd)}: an interrupted `release --checkout {rel}` ({mode})"

    # ------------------------------------------------------------------ MRC-47 operator

    def override_remote(self, c: Path, how: str) -> str:
        """R2C-E4: a remote whose URL is an unrelated (empty) repository outside everything, but
        whose transport answers with THIS repository's heads: ``remote.<n>.uploadpack``, an
        ``ext::`` URL, or ``core.sshCommand`` behind an ssh URL naming another host."""
        n = self.next()
        common = self.common_dir(c)
        if common is None:
            return f"override remote in {self.rel(c)}: not a repository"
        decoy = self.live / "decoys" / f"decoy-{n}.git"
        decoy.parent.mkdir(parents=True, exist_ok=True)
        self.git(self.live, "init", "-q", "--bare", str(decoy))
        name = f"over-{n}"
        if how == "uploadpack":
            self.git(c, "remote", "add", name, str(decoy))
            p = self.git(c, "config", f"remote.{name}.uploadpack", f"git-upload-pack {common} #")
        elif how == "ext":
            self.git(c, "config", "protocol.ext.allow", "always")
            p = self.git(c, "remote", "add", name, f"ext::git %s {common}")
        else:
            fake = self.live / "decoys" / f"fake-ssh-{n}"
            fake.write_text(f"#!/bin/sh\nexec git-upload-pack '{common}'\n")
            fake.chmod(0o755)
            self.git(c, "remote", "add", name, f"ssh://git.example.invalid/srv/decoy-{n}.git")
            p = self.git(c, "config", "core.sshCommand", str(fake))
        return f"git remote add {name} <{how}: answers as {self.rel(common)}> in {self.rel(c)} [exit {p.exit_code}]"

    def checkout_outside(self, c: Path) -> str:
        """R2C-E1: a worktree OUTSIDE every home that checks out a home's namespace branch
        (refs/heads/home/<id>/...) of the store ``c`` belongs to, with a commit of its own."""
        n = self.next()
        common = self.common_dir(c)
        if common is None:
            return f"outside checkout of {self.rel(c)}: not a repository"
        p = self.git(c, "for-each-ref", "--format=%(refname)", "refs/heads/home/")
        names = sorted(x for x in p.stdout.split() if x)
        if not names:
            return f"outside checkout: {self.rel(common)} has no namespace branch"
        ref = names[n % len(names)]
        wt = self.live / "outside" / f"wt-{n}"
        wt.parent.mkdir(parents=True, exist_ok=True)
        q = self.git(c, "worktree", "add", "-q", "--detach", str(wt), ref)
        if q.exit_code != 0:
            return f"outside checkout of {ref}: worktree add failed [exit {q.exit_code}]"
        self.git(wt, "checkout", "-q", "--ignore-other-worktrees", ref[len("refs/heads/"):])
        f = wt / f"outside-{n}.txt"
        f.write_text(f"outside {n}\n")
        self.git(wt, "add", f.name)
        self.git(wt, "commit", "-q", "-m", f"outside-{n}")
        self._made(wt)
        return f"worktree {self.rel(wt)} outside every home on {ref}, one commit there"
