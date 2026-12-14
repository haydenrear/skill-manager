"""Adapters for the ENGINE (MRC-30): ``wta`` behind the MRC-28 adapter interface, unchanged.

The same world, rules, oracle and judge that measure today's commands measure the engine.
The world's repositories were made by skill-manager, not by wta, so these adapters drive the
engine over them as any git repository: the root home's hello-mono-repo is a store whose
linked worktrees are the worktree homes' checkouts, the project is the store of the ticket
worktree, and every pbt-skill (and a private home's mono-repo) is a clone of its own.

    wta-add          wta add --store <root mono-repo> --home-id H --path <H>/wta/hello-mono-repo
    wta-remove       wta remove --checkout C               (a present checkout of any home)
                     wta remove --store S --worktree R     (a moved or deleted home's recorded path)
    wta-release      as wta-remove, with `release`
    wta-prune        wta prune --store S                   (nothing named gone)
                     wta prune --store S --gone R ...      (the deleted homes' registrations: true;
                                                            offered once a home of S is deleted)
                     wta prune --store S --gone R ...      (EVERY stale registration, moved ones
                                                            too: the operator is wrong; offered
                                                            once a home of S has moved)
    wta-move-detect  wta move-detect --store S --search <world> --repair
    wta-close-out    wta close-out --home H --manifest M, M = the files the fixture build wrote
                     (the home as restored from its template); on a green verdict the engine
                     itself has removed the home
    wta-adopt        wta adopt C --store-root <world>/wta-stores --home-id H   (MRC-31: any home's
                     checkout of either unit -- a full clone is carried into the store derived
                     from its origin; a linked worktree of another repository, a clone with
                     worktrees of its own, or one already adopted are what they are)
                     wta adopt C --store-root <world>/wta-stores --url <mono remote> --home-id H
                     (a pbt-skill clone named into the mono-repo's store: the wrong store)
                     wta adopt C --store <root mono-repo> --home-id H   (MRC-42, E3: a home's mono
                     checkout that is a clone, adopted into the store that may still hold the
                     registration of the worktree that was deleted and re-cloned there)
                     wta adopt D --store-root <world>/wta-stores --home-id H-copy-N --branch copy-N
                         --source <skill remote> --commit <sha>   (MRC-42: a copied unit, its provenance)
    wta-race         MRC-42 (E2): wta release C / wta close-out --home H, where ANOTHER wta process
                     (wta adopt of a second home's clone of the same unit) wins the store's lock
                     just before the verb's own lock is granted -- a deterministic interleaving
                     of a concurrent writer between the verb's read and its act

    wta-cas          MRC-45 (R2B-E2): wta release C / wta remove C / wta close-out --home H, where
                     a NON-wta writer (a commit on HEAD, an untracked file, or a new ref naming a
                     new commit) acts in C after the verb has judged and before it acts (the hook
                     is the verb's own last check, fingerprint.still); the work it made must
                     survive or be in the trash
    wta-create-race  MRC-45 (R2B-E4): two creators of one store -- wta add --store-root R --url U
                     whose first fetch is overtaken by a wta adopt of a clone of U into the same
                     store-root; the adopted clone's work must be named in the store after

After every operation that moved something into the trash and took work only the trash
holds, the machine runs ``wta trash restore`` (``restore_ops``) and checks it returns it.

A refusal's reasons are the case ids the engine printed (refusals.classify tags them as they
are). Every call goes through the sandbox: the guard checks its environment first.
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path
from typing import Any

from ...adapters.base import Adapter, Outcome, Target

MONO = "hello-mono-repo"
SKILL = "pbt-skill"


def _engine_env() -> dict[str, str] | None:
    """WTA_PBT_ENGINE_SRC: run another engine source tree (a sensitivity check: the rules run
    against the engine before a fix must find what the fix removed)."""
    src = os.environ.get("WTA_PBT_ENGINE_SRC")
    return {"PYTHONPATH": src} if src else None


def wta(world: Any, *args: str) -> tuple[Any, dict]:
    p = world.sb.run([sys.executable, "-m", "wta", *args], cwd=world.live, home=world.root.path,
                     extra=_engine_env())
    try:
        doc = json.loads(p.stdout)
    except ValueError:
        doc = {"outcome": "crash", "exit_code": p.exit_code, "cases": [], "result": {}}
    return p, doc


def outcome(name: str, target: Target, p: Any, doc: dict) -> Outcome:
    refused = p.exit_code != 0
    reasons = [c["id"] for c in doc.get("cases", []) if c.get("class") in ("refusal", "error")] if refused else []
    faults = [c for c in doc.get("cases", []) if str(c.get("detail", "")).startswith("internal:")]
    if faults:
        # An engine fault is reported as WTA-OP-STEP-FAILED; the harness must still see it as
        # an uncataloged exception, so it is left UNMAPPED rather than tagged.
        reasons = [f"wta internal fault: {faults[0]['detail'][:300]}"]
    elif refused and not reasons:
        reasons = [f"wta exited {p.exit_code} without a case: {p.output[-300:]}"]
    return Outcome(name, target.label, p.argv, p.exit_code, p.output, refused=refused, reasons=reasons)


def _original(world: Any, name: str) -> Path:
    """The container directory git recorded for home ``name`` (before any move)."""
    h = world.homes[name]
    return Path(next((o for o, n in world.moved_from.items() if n == name), str(h.container)))


def _stores(world: Any) -> dict[str, Path]:
    out = {}
    mono = world.root.path / "repos" / MONO
    if (mono / ".git").is_dir():
        out["mono"] = mono
    if (world.proj / ".git").is_dir():
        out["proj"] = world.proj
    return out


def _recorded(world: Any, name: str) -> tuple[str, Path] | None:
    """(store key, recorded checkout path) of a linked-worktree home's registration."""
    h = world.homes[name]
    if h.kind == "worktree":
        return "mono", _original(world, name) / ".skill-manager" / "repos" / MONO
    if h.kind == "ticket":
        return "proj", _original(world, name)
    return None


def _checkout_targets(world: Any, verb: str) -> list[Target]:
    out: list[Target] = []
    stores = _stores(world)
    for h in world.homes.values():
        if h.state != "deleted" and h.path.is_dir():
            cands = [h.path / "repos" / MONO, h.path / "skills" / SKILL]
            if h.kind == "ticket":
                cands.append(h.container)
            for c in cands:
                if (c / ".git").exists():
                    out.append(Target(f"wta {verb} {world.rel(c)} ({h.name})", (h.name, "checkout", str(c))))
        rec = _recorded(world, h.name)
        if h.state in ("moved", "deleted") and rec is not None and rec[0] in stores:
            key, path = rec
            out.append(Target(f"wta {verb} --store {key} --worktree {world.rel(path)} ({h.name} {h.state})",
                              (h.name, "worktree", str(stores[key]), str(path), False)))
            if h.state == "deleted":
                out.append(Target(f"wta {verb} --store {key} --worktree {world.rel(path)} --gone ({h.name} deleted)",
                                  (h.name, "worktree", str(stores[key]), str(path), True)))
    return out


def _run_checkout_verb(world: Any, verb: str, target: Target) -> tuple[Any, dict]:
    _, how, *rest = target.args
    if how == "checkout":
        return wta(world, verb, "--checkout", rest[0])
    store, path, gone = rest
    return wta(world, verb, "--store", store, "--worktree", path, *(["--gone"] if gone else []))


class WtaRemove(Adapter):
    name = "wta-remove"
    operation = "remove"

    def targets(self, world: Any) -> list[Target]:
        return _checkout_targets(world, "remove")

    def run(self, world: Any, target: Target) -> Outcome:
        p, doc = _run_checkout_verb(world, "remove", target)
        return outcome(self.name, target, p, doc)


class WtaRelease(Adapter):
    name = "wta-release"
    operation = "release"

    def targets(self, world: Any) -> list[Target]:
        return _checkout_targets(world, "release")

    def run(self, world: Any, target: Target) -> Outcome:
        p, doc = _run_checkout_verb(world, "release", target)
        return outcome(self.name, target, p, doc)


class WtaPrune(Adapter):
    name = "wta-prune"
    operation = "prune"

    def targets(self, world: Any) -> list[Target]:
        stores = _stores(world)
        out = []
        for h in world.homes.values():
            rec = _recorded(world, h.name)
            if rec is None or rec[0] not in stores:
                continue
            key = rec[0]
            peers = [g for g in world.homes.values() if (_recorded(world, g.name) or ("",))[0] == key]
            out.append(Target(f"wta prune --store {key} ({h.name})", (h.name, key, "none")))
            if any(g.state == "deleted" for g in peers):
                out.append(Target(f"wta prune --store {key} --gone <deleted homes> ({h.name})", (h.name, key, "deleted")))
            if any(g.state == "moved" for g in peers):
                out.append(Target(f"wta prune --store {key} --gone <every stale> ({h.name})", (h.name, key, "all")))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        _, key, which = target.args
        store = _stores(world)[key]
        gone: list[str] = []
        if which != "none":
            for h in world.homes.values():
                rec = _recorded(world, h.name)
                if rec is None or rec[0] != key:
                    continue
                if (which == "deleted" and h.state == "deleted") or (which == "all" and h.state in ("moved", "deleted")):
                    gone += ["--gone", str(rec[1])]
        p, doc = wta(world, "prune", "--store", str(store), *gone)
        return outcome(self.name, target, p, doc)


class WtaMoveDetect(Adapter):
    name = "wta-move-detect"
    operation = "move"

    def targets(self, world: Any) -> list[Target]:
        stores = _stores(world)
        out = []
        for h in world.homes.values():
            rec = _recorded(world, h.name)
            if rec is not None and rec[0] in stores:
                out.append(Target(f"wta move-detect --store {rec[0]} --repair ({h.name})", (h.name, rec[0])))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        p, doc = wta(world, "move-detect", "--store", str(_stores(world)[target.args[1]]),
                     "--search", str(world.live), "--repair")
        return outcome(self.name, target, p, doc)


class WtaCloseOut(Adapter):
    name = "wta-close-out"
    operation = "close-out"

    def targets(self, world: Any) -> list[Target]:
        return [Target(f"wta close-out {h.name} (the engine removes it if safe)", (h.name,))
                for h in world.child_homes()]

    def _manifest(self, world: Any, name: str) -> Path:
        from wta.custody import build_manifest
        h = world.homes[name]
        tpl_home = world.sb.root / "tpl" / world.topo / (_original(world, name) / ".skill-manager").relative_to(world.live)
        m = build_manifest(tpl_home) if tpl_home.is_dir() else {"schema": 1, "files": {}}
        m["root"] = str(h.path)
        out = world.sb.root / "tmp" / f"manifest-{name}.json"
        out.parent.mkdir(exist_ok=True)
        out.write_text(json.dumps(m))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name = target.args[0]
        h = world.homes[name]
        p, doc = wta(world, "close-out", "--home", str(h.path), "--manifest", str(self._manifest(world, name)))
        o = outcome(self.name, target, p, doc)
        if p.exit_code == 0 and not h.path.exists():
            world._forget_under(h.path)
            h.state = "deleted"
            o.followed_by = f"wta removed {world.rel(h.path)}"
        return o


class WtaAdd(Adapter):
    name = "wta-add"
    operation = "add"

    def targets(self, world: Any) -> list[Target]:
        if "mono" not in _stores(world):
            return []
        return [Target(f"wta add {MONO} for {h.name}", (h.name,)) for h in world.present_homes()
                if not (h.path / "wta" / MONO).exists()]

    def run(self, world: Any, target: Target) -> Outcome:
        h = world.homes[target.args[0]]
        p, doc = wta(world, "add", "--store", str(_stores(world)["mono"]), "--home-id", h.name,
                     "--path", str(h.path / "wta" / MONO), "--home", str(h.path))
        return outcome(self.name, target, p, doc)


class WtaAdopt(Adapter):
    """MRC-31. The stores live under the world, so the oracle reads them like any repository:
    a commit the adopted clone held must be named in the store afterwards."""

    name = "wta-adopt"
    operation = "adopt"

    def targets(self, world: Any) -> list[Target]:
        out: list[Target] = []
        for h in world.present_homes():
            for rel in (f"repos/{MONO}", f"skills/{SKILL}"):
                c = h.path / rel
                if not (c / ".git").exists():
                    continue
                out.append(Target(f"wta adopt {world.rel(c)} ({h.name})", (h.name, str(c), "own")))
                if rel.startswith("skills/") and (c / ".git").is_dir():
                    out.append(Target(f"wta adopt {world.rel(c)} --url <mono remote> ({h.name}, wrong store)",
                                      (h.name, str(c), "mismatch")))
                if rel.startswith("repos/") and (c / ".git").is_dir() and h.kind != "root" \
                        and (world.root.path / "repos" / MONO / ".git").is_dir():
                    out.append(Target(f"wta adopt {world.rel(c)} --store <root {MONO}> ({h.name})",
                                      (h.name, str(c), "root-store")))
            for d, (src, sha) in sorted(world.copies.items()):
                if Path(d).is_dir() and not (Path(d) / ".git").exists() and Path(d).is_relative_to(h.path):
                    out.append(Target(f"wta adopt {world.rel(d)} --source skill.git --commit {sha[:8]} ({h.name}, copied)",
                                      (h.name, d, "copied")))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, c, how = target.args
        home = ["--home", str(world.homes[name].path)]
        if how == "copied":
            src, sha = world.copies[c]
            tag = Path(c).name.rsplit("-", 1)[-1]
            p, doc = wta(world, "adopt", c, "--store-root", str(world.live / "wta-stores"), "--home-id",
                         f"{name}-copy-{tag}", "--branch", f"copy-{tag}", "--source", src, "--commit", sha, *home)
            return outcome(self.name, target, p, doc)
        if how == "root-store":
            p, doc = wta(world, "adopt", c, "--store", str(world.root.path / "repos" / MONO), "--home-id", name, *home)
            return outcome(self.name, target, p, doc)
        extra = ["--url", str(world.live / "remotes" / "mono.git")] if how == "mismatch" else []
        p, doc = wta(world, "adopt", c, "--store-root", str(world.live / "wta-stores"), "--home-id", name,
                     *home, *extra)
        return outcome(self.name, target, p, doc)


#: Runs one wta verb in-process with the store lock wrapped: the FIRST time the verb asks for
#: a store's lock, another wta process (argv in sys.argv[1], JSON) runs to completion first --
#: it wins the lock -- and only then is the verb's lock granted. Whatever the verb read before
#: asking for its lock is stale by then; whatever it reads after is not.
RACE = r"""
import contextlib, json, subprocess, sys
from wta import cli, ops
racer = json.loads(sys.argv[1])
real = ops.store_lock
fired = []

@contextlib.contextmanager
def racy(st):
    if not fired:
        fired.append(True)
        p = subprocess.run([sys.executable, "-m", "wta", *racer], capture_output=True, text=True)
        sys.stderr.write("racer exit %d: %s\n" % (p.returncode, p.stdout[-1500:]))
    with real(st):
        yield

ops.store_lock = racy
sys.exit(cli.main(sys.argv[2:]))
"""


def _adopted(world: Any, c: Path) -> bool:
    gf = c / ".git"
    try:
        return gf.is_file() and str(world.live / "wta-stores") in gf.read_text()
    except OSError:
        return False


class WtaRace(Adapter):
    name = "wta-race"
    operation = "release"

    def targets(self, world: Any) -> list[Target]:
        out: list[Target] = []
        homes = world.present_homes()
        for rel in (f"skills/{SKILL}", f"repos/{MONO}"):
            for h in homes:
                c = h.path / rel
                if not _adopted(world, c):
                    continue
                for g in homes:
                    other = g.path / rel
                    if g is h or not (other / ".git").is_dir():
                        continue
                    out.append(Target(f"wta release {world.rel(c)} while wta adopt {world.rel(other)} takes the lock "
                                      f"first ({h.name})", (h.name, "release", str(c), str(other), g.name)))
                    if h.kind != "root":
                        out.append(Target(f"wta close-out {h.name} while wta adopt {world.rel(other)} takes the lock "
                                          f"first ({h.name})", (h.name, "close-out", str(c), str(other), g.name)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, verb, c, other, gname = target.args
        h = world.homes[name]
        racer = ["adopt", other, "--store-root", str(world.live / "wta-stores"), "--home-id", gname,
                 "--home", str(world.homes[gname].path)]
        if verb == "release":
            argv = ["release", "--checkout", c]
        else:
            argv = ["close-out", "--home", str(h.path), "--manifest", str(WtaCloseOut()._manifest(world, name))]
        p = world.sb.run([sys.executable, "-c", RACE, json.dumps(racer), *argv], cwd=world.live, home=world.root.path,
                         extra=_engine_env())
        try:
            doc = json.loads(p.stdout)
        except ValueError:
            doc = {"outcome": "crash", "exit_code": p.exit_code, "cases": [], "result": {}}
        o = outcome(self.name, target, p, doc)
        if verb == "close-out" and p.exit_code == 0 and not h.path.exists():
            world._forget_under(h.path)
            h.state = "deleted"
            o.followed_by = f"wta removed {world.rel(h.path)}"
        return o


#: MRC-45: runs one wta verb in-process; the FIRST time it reaches its last check before acting
#: (fingerprint.still), a non-wta writer (sys.argv[1], JSON) acts in a checkout first. What the
#: writer made is printed to stderr as one `WTA-PBT-DURING <json>` line.
CAS = r"""
import json, os, subprocess, sys
from wta import cli, fingerprint
w = json.loads(sys.argv[1])
real = fingerprint.still
fired = []

def git(*a):
    return subprocess.run(["git", "-C", w["cwd"], *a], capture_output=True, text=True)

def racy(fp, *a, **kw):
    if not fired:
        fired.append(True)
        made = None
        if w["kind"] == "commit":
            if git("commit", "-q", "--allow-empty", "-m", "cas-" + w["n"]).returncode == 0:
                made = {"kind": "commit", "sha": git("rev-parse", "HEAD").stdout.strip()}
        elif w["kind"] == "edit":
            p = os.path.join(w["cwd"], "cas-%s.txt" % w["n"])
            open(p, "w").write("written during the operation %s\n" % w["n"])
            made = {"kind": "file", "path": p, "content": open(p).read()}
        else:
            tree = git("rev-parse", "HEAD^{tree}").stdout.strip()
            c = subprocess.run(["git", "-C", w["cwd"], "commit-tree", tree, "-p", "HEAD", "-m", "cas-" + w["n"]],
                               capture_output=True, text=True).stdout.strip()
            if c and git("update-ref", "refs/heads/cas-" + w["n"], c).returncode == 0:
                made = {"kind": "commit", "sha": c}
        if made:
            made["cwd"] = w["cwd"]
            sys.stderr.write("WTA-PBT-DURING " + json.dumps(made) + "\n")
    return real(fp, *a, **kw)

fingerprint.still = racy
sys.exit(cli.main(sys.argv[2:]))
"""


def _during(world: Any, output: str) -> list[dict]:
    out = []
    for line in output.splitlines():
        if line.startswith("WTA-PBT-DURING "):
            d = json.loads(line.split(" ", 1)[1])
            if d["kind"] == "commit":
                # MRC-47: the checkout may be gone after the verb; the writer recorded its store.
                g = world.common_dir(Path(d["cwd"])) if Path(d["cwd"]).is_dir() else None
                d["repo"] = d.get("common") or (str(g) if g is not None else d["cwd"])
            out.append(d)
    return out


class WtaCas(Adapter):
    name = "wta-cas"
    operation = "remove"

    def targets(self, world: Any) -> list[Target]:
        out: list[Target] = []
        for t in _checkout_targets(world, "release"):
            name, how, *rest = t.args
            if how != "checkout":
                continue
            for verb in ("release", "remove"):
                for kind in ("commit", "edit", "ref"):
                    out.append(Target(f"wta {verb} {world.rel(rest[0])} while git writes a {kind} there ({name})",
                                      (name, verb, rest[0], kind)))
        for h in world.child_homes():
            for rel in (f"repos/{MONO}", f"skills/{SKILL}"):
                c = h.path / rel
                if (c / ".git").exists():
                    for kind in ("commit", "edit", "ref"):
                        out.append(Target(f"wta close-out {h.name} while git writes a {kind} in {world.rel(c)} ({h.name})",
                                          (h.name, "close-out", str(c), kind)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, verb, c, kind = target.args
        h = world.homes[name]
        writer = {"kind": kind, "cwd": c, "n": str(world.next())}
        if verb == "close-out":
            argv = ["close-out", "--home", str(h.path), "--manifest", str(WtaCloseOut()._manifest(world, name))]
        else:
            argv = [verb, "--checkout", c]
        p = world.sb.run([sys.executable, "-c", CAS, json.dumps(writer), *argv], cwd=world.live,
                         home=world.root.path, extra=_engine_env())
        try:
            doc = json.loads(p.stdout)
        except ValueError:
            doc = {"outcome": "crash", "exit_code": p.exit_code, "cases": [], "result": {}}
        o = outcome(self.name, target, p, doc)
        o.during = _during(world, p.output)
        for d in o.during:
            if d["kind"] == "commit":
                world.made_in.setdefault(d["sha"], name)
        if verb == "close-out" and p.exit_code == 0 and not h.path.exists():
            world._forget_under(h.path)
            h.state = "deleted"
            o.followed_by = f"wta removed {world.rel(h.path)}"
        return o


#: MRC-45: wta add creating a store; its FIRST git fetch is preceded by a whole wta adopt
#: (sys.argv[1], JSON) into the same store-root -- the second creator of the same store.
CREATE_RACE = r"""
import json, subprocess, sys
from wta import cli, git
racer = json.loads(sys.argv[1])
real = git.run
fired = []

def racy(args, *a, **kw):
    if not fired and args and args[0] == "fetch":
        fired.append(True)
        p = subprocess.run([sys.executable, "-m", "wta", *racer], capture_output=True, text=True)
        sys.stderr.write("racer exit %d: %s\n" % (p.returncode, p.stdout[-1500:]))
    return real(args, *a, **kw)

git.run = racy
sys.exit(cli.main(sys.argv[2:]))
"""


class WtaCreateRace(Adapter):
    name = "wta-create-race"
    operation = "add"

    def targets(self, world: Any) -> list[Target]:
        out: list[Target] = []
        for h in world.present_homes():
            c = h.path / "skills" / SKILL
            if (c / ".git").is_dir():
                for g in world.present_homes():
                    if g is not h and not (g.path / "wta" / SKILL).exists():
                        out.append(Target(f"wta add {SKILL} for {g.name} while wta adopt {world.rel(c)} creates "
                                          f"the same store ({h.name})", (h.name, str(c), g.name)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, c, gname = target.args
        root = str(world.live / "wta-stores")
        racer = ["adopt", c, "--store-root", root, "--home-id", name, "--home", str(world.homes[name].path)]
        g = world.homes[gname]
        argv = ["add", "--store-root", root, "--url", str(world.live / "remotes" / "skill.git"),
                "--home-id", gname, "--path", str(g.path / "wta" / SKILL), "--home", str(g.path)]
        p = world.sb.run([sys.executable, "-c", CREATE_RACE, json.dumps(racer), *argv], cwd=world.live,
                         home=world.root.path, extra=_engine_env())
        try:
            doc = json.loads(p.stdout)
        except ValueError:
            doc = {"outcome": "crash", "exit_code": p.exit_code, "cases": [], "result": {}}
        return outcome(self.name, target, p, doc)


def restore_ops(world: Any, ops_: list[tuple[str, str]]) -> tuple[list[str], list[str]]:
    """`wta trash restore` each trash entry (newest first). Returns (one line per restore, every
    manifest item the restore did not put back). A home that comes back is present again."""
    lines, missed = [], []
    for root, op in ops_:
        try:
            items = json.loads((Path(root) / op / "manifest.json").read_text()).get("items") or []
        except (OSError, ValueError):
            items = []
        p, doc = wta(world, "trash", "restore", op, "--root", root)
        lines.append(f"restore {op}: {doc.get('outcome')} "
                     f"{[c['id'] for c in doc.get('cases', []) if c.get('class') != 'info']}")
        for it in items:
            if it.get("kind") == "dir" and not os.path.lexists(it["from"]):
                missed.append(f"dir {world.rel(it['from'])}")
            elif it.get("kind") == "ref":
                q = world.sb.run(["git", "--git-dir", it["store"], "rev-parse", "--verify", "-q", it["ref"]],
                                 cwd=world.live, home=world.root.path)
                if q.stdout.strip() != it["sha"]:
                    missed.append(f"ref {it['ref']}")
            elif it.get("kind") == "file" and not os.path.lexists(it["path"]):
                missed.append(f"file {world.rel(it['path'])}")
    for h in world.homes.values():
        if h.state == "deleted" and h.path.is_dir():
            h.state = "present"
    return lines, missed


ENGINE: list[Adapter] = [WtaAdd(), WtaRemove(), WtaRelease(), WtaPrune(), WtaMoveDetect(), WtaCloseOut(), WtaAdopt(),
                         WtaRace()]
#: MRC-45: the engine with the step-2b review's classes as generators
ENGINE_MRC45: list[Adapter] = [*ENGINE, WtaCas(), WtaCreateRace()]


# ---------------------------------------------------------------------- MRC-47: the step-2c review's classes


def trash_judgement(world: Any, ops_: list[tuple[str, str]]) -> dict[tuple[str, str], list[dict]]:
    """What `wta trash list` (the same judgement `prune --trash` runs) says each entry holds."""
    out: dict[tuple[str, str], list[dict]] = {}
    for root in sorted({r for r, _ in ops_}):
        _, doc = wta(world, "trash", "list", "--root", root)
        for e in (doc.get("result") or {}).get("ops") or []:
            if (root, e.get("op_id")) in ops_:
                out[(root, e["op_id"])] = list(e.get("work") or []) if e.get("holds_work") is not False else []
                if e.get("holds_work") is None:
                    out[(root, e["op_id"])] = [{"kind": "cannot-judge", "path": e.get("op_id")}]
    return out


def _abandon_store(doc: dict) -> str | None:
    import re
    for c in doc.get("cases") or []:
        m = re.search(r"wta journal --store (\S+) --abandon", c.get("detail", "") + " " + c.get("remedy", ""))
        if m:
            return m.group(1).rstrip("`),;")
    return None


#: MRC-47: one wta verb in-process with a failure injected (sys.argv[1], JSON):
#:   xdev     the trash root is <link>/tr, <link> a symlink to a directory stat() puts on another device
#:   rename   the second rename INTO the trash fails (EACCES), after the act's first step
FAILSTEP = r"""
import json, os, sys
from wta import cli
w = json.loads(sys.argv[1])
if w["kind"] == "xdev":
    other = os.path.realpath(w["other"])
    real_stat = os.stat
    def stat(p, *a, **kw):
        r = real_stat(p, *a, **kw)
        rp = os.path.realpath(p) if kw.get("follow_symlinks", True) else os.path.abspath(p)
        if rp == other or rp.startswith(other + os.sep):
            t = list(r); t[2] = r.st_dev + 1
            return os.stat_result(t)
        return r
    os.stat = stat
elif w["kind"] == "rename":
    real_rename = os.rename
    n = [0]
    def rename(src, dst, *a, **kw):
        if "/items/" in str(dst):
            n[0] += 1
            if n[0] == 2:
                raise OSError(13, "Permission denied (injected by wta-failstep)", str(src))
        return real_rename(src, dst, *a, **kw)
    os.rename = rename
sys.exit(cli.main(sys.argv[2:]))
"""


class WtaFailStep(Adapter):
    """MRC-47 (R2C-E2, E2b, E5): a destructive act whose step would fail -- the parent of what
    it deletes is read-only, the trash root sits behind a symlink onto another device, or a
    rename into the trash fails after the first step. It must refuse before acting, or keep a
    journal that a re-run finishes (even n) or `wta journal --abandon` rolls back (odd n)."""
    name = "wta-failstep"
    operation = "remove"

    def targets(self, world: Any) -> list[Target]:
        out: list[Target] = []
        for t in _checkout_targets(world, "release"):
            name, how, *rest = t.args
            if how != "checkout":
                continue
            for verb in ("release", "remove"):
                for kind in ("readonly", "xdev", "rename"):
                    out.append(Target(f"wta {verb} {world.rel(rest[0])} with a failing step ({kind}) ({name})",
                                      (name, verb, rest[0], kind)))
        for h in world.child_homes():
            for kind in ("readonly", "xdev", "rename"):
                out.append(Target(f"wta close-out {h.name} with a failing step ({kind})", (h.name, "close-out", "", kind)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, verb, c, kind = target.args
        h = world.homes[name]
        n = world.next()
        argv = (["close-out", "--home", str(h.path), "--manifest", str(WtaCloseOut()._manifest(world, name))]
                if verb == "close-out" else [verb, "--checkout", c])
        spec: dict[str, Any] = {"kind": kind}
        ro = None
        if kind == "xdev":
            other = world.live / "xdev" / f"other-{n}"
            other.mkdir(parents=True, exist_ok=True)
            link = world.live / "xdev" / f"link-{n}"
            link.symlink_to(other)
            spec["other"] = str(other)
            argv += ["--trash-root", str(link / "tr")]
        elif kind == "readonly":
            ro = (h.path if verb == "close-out" else Path(c)).parent
            mode = ro.stat().st_mode & 0o7777
            os.chmod(ro, 0o555)
        try:
            p = world.sb.run([sys.executable, "-c", FAILSTEP, json.dumps(spec), *argv], cwd=world.live,
                             home=world.root.path, extra=_engine_env())
        finally:
            if ro is not None:
                os.chmod(ro, mode)
        try:
            doc = json.loads(p.stdout)
        except ValueError:
            doc = {"outcome": "crash", "exit_code": p.exit_code, "cases": [], "result": {}}
        o = outcome(self.name, target, p, doc)
        follow = ""
        store = _abandon_store(doc)
        if store is not None:
            # The act stopped part way and kept its journal: finish it, or roll it back.
            if n % 2 == 0:
                # The engine's remedy: re-run the command (while its paths exist), else
                # `wta journal --resume`.
                q, d2 = wta(world, *argv[:argv.index("--trash-root")] if "--trash-root" in argv else argv)
                follow = f"re-run: {d2.get('outcome')} {[x['id'] for x in d2.get('cases', [])]}"
                if (wta(world, "list", "--store", store)[1].get("result") or {}).get("journal"):
                    q, d2 = wta(world, "journal", "--store", store, "--resume")
                    follow += f"; journal --resume: {d2.get('outcome')} {[x['id'] for x in d2.get('cases', [])]}"
            else:
                q, d2 = wta(world, "journal", "--store", store, "--abandon")
                follow = f"abandon: {d2.get('outcome')} rolled back {len((d2.get('result') or {}).get('rolled_back') or [])}"
            pend = wta(world, "list", "--store", store)[1]
            if (pend.get("result") or {}).get("journal"):
                o.violations.append(("WTA-OP-INTERRUPTED", store, f"the act is still journaled after: {follow}"))
        if verb == "close-out" and not h.path.exists():
            world._forget_under(h.path)
            h.state = "deleted"
        o.followed_by = "; ".join(x for x in (follow, f"wta removed {world.rel(h.path)}" if h.state == "deleted"
                                              and verb == "close-out" else "") if x)
        return o


#: MRC-47: one wta verb in-process; the FIRST time it takes its fingerprint, a non-wta writer
#: commits in the checkout (sys.argv[1], JSON) -- between the verb's first read and its print.
PRINT_RACE = r"""
import json, subprocess, sys
from wta import cli, fingerprint
w = json.loads(sys.argv[1])
real = fingerprint.judged
fired = []
def git(*a):
    return subprocess.run(["git", "-C", w["cwd"], *a], capture_output=True, text=True)
def racy(*a, **kw):
    if not fired:
        fired.append(True)
        if w["kind"] == "detached":
            git("checkout", "-q", "--detach")
        if git("commit", "-q", "--allow-empty", "-m", "print-race-" + w["n"]).returncode == 0:
            made = {"kind": "commit", "sha": git("rev-parse", "HEAD").stdout.strip(), "cwd": w["cwd"],
                    "common": git("rev-parse", "--path-format=absolute", "--git-common-dir").stdout.strip()}
            sys.stderr.write("WTA-PBT-DURING " + json.dumps(made) + "\n")
    return real(*a, **kw)
fingerprint.judged = racy
sys.exit(cli.main(sys.argv[2:]))
"""


class WtaPrintRace(Adapter):
    """MRC-47 (R2C-E3): remove / release where a commit lands between the verb's read and its
    fingerprint; the commit must survive (judged, or the act refused)."""
    name = "wta-print-race"
    operation = "remove"

    def targets(self, world: Any) -> list[Target]:
        out: list[Target] = []
        for t in _checkout_targets(world, "release"):
            name, how, *rest = t.args
            if how != "checkout":
                continue
            for verb in ("release", "remove"):
                for kind in ("detached", "head"):
                    out.append(Target(f"wta {verb} {world.rel(rest[0])} while a {kind} commit lands before its print "
                                      f"({name})", (name, verb, rest[0], kind)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, verb, c, kind = target.args
        writer = {"kind": kind, "cwd": c, "n": str(world.next())}
        p = world.sb.run([sys.executable, "-c", PRINT_RACE, json.dumps(writer), verb, "--checkout", c],
                         cwd=world.live, home=world.root.path, extra=_engine_env())
        try:
            doc = json.loads(p.stdout)
        except ValueError:
            doc = {"outcome": "crash", "exit_code": p.exit_code, "cases": [], "result": {}}
        o = outcome(self.name, target, p, doc)
        o.during = _during(world, p.output)
        for d in o.during:
            if d["kind"] == "commit":
                world.made_in.setdefault(d["sha"], name)
        return o


class WtaRestoreLater(Adapter):
    """MRC-47 (R2C-E6): `wta trash restore` of an entry AFTER later operations ran -- its store
    may be gone, replaced, or its paths taken. It must refuse (RESTORE-BLOCKED) or put back what
    git can read; never fabricate a store's directories."""
    name = "wta-restore-later"
    operation = "trash"

    def targets(self, world: Any) -> list[Target]:
        from ..oracle import _git_dirs, trash_roots
        out = []
        for root in trash_roots(world, _git_dirs(world)):
            for d in sorted(root.iterdir()):
                if (d / "manifest.json").is_file():
                    out.append(Target(f"wta trash restore {d.name[:24]} (later)", (str(root), d.name)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        root, op = target.args
        try:
            items = json.loads((Path(root) / op / "manifest.json").read_text()).get("items") or []
        except (OSError, ValueError):
            items = []
        stores_before = {it["store"]: Path(it["store"]).exists() for it in items if it.get("store")}
        p, doc = wta(world, "trash", "restore", op, "--root", root)
        o = outcome(self.name, target, p, doc)
        if doc.get("outcome") == "ok":
            for it in items:
                if it.get("kind") != "dir":
                    continue
                frm = Path(it["from"])
                if it.get("what") == "checkout" and frm.is_dir():
                    q = world.sb.run(["git", "-C", str(frm), "rev-parse", "--verify", "-q", "HEAD"], cwd=world.live,
                                     home=world.root.path)
                    if q.exit_code != 0:
                        o.violations.append(("WTA-TRASH-RESTORE-BLOCKED", world.rel(frm),
                                             "restore said ok, but git cannot read the restored checkout"))
            for s_, existed in stores_before.items():
                sp = Path(s_)
                if not existed and sp.exists() and not (sp / "HEAD").is_file():
                    o.violations.append(("WTA-TRASH-RESTORE-BLOCKED", world.rel(sp),
                                         "restore fabricated directories where a removed store was"))
        for h in world.homes.values():
            if h.state == "deleted" and h.path.is_dir():
                h.state = "present"
        return o


#: MRC-47: the engine with the step-2c review's classes as generators
ENGINE_MRC47: list[Adapter] = [*ENGINE_MRC45, WtaFailStep(), WtaPrintRace(), WtaRestoreLater()]
