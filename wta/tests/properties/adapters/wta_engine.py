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

A refusal's reasons are the case ids the engine printed (refusals.classify tags them as they
are). Every call goes through the sandbox: the guard checks its environment first.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

from ...adapters.base import Adapter, Outcome, Target

MONO = "hello-mono-repo"
SKILL = "pbt-skill"


def wta(world: Any, *args: str) -> tuple[Any, dict]:
    p = world.sb.run([sys.executable, "-m", "wta", *args], cwd=world.live, home=world.root.path)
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
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        name, c, how = target.args
        extra = ["--url", str(world.live / "remotes" / "mono.git")] if how == "mismatch" else []
        p, doc = wta(world, "adopt", c, "--store-root", str(world.live / "wta-stores"), "--home-id", name,
                     "--home", str(world.homes[name].path), *extra)
        return outcome(self.name, target, p, doc)


ENGINE: list[Adapter] = [WtaAdd(), WtaRemove(), WtaRelease(), WtaPrune(), WtaMoveDetect(), WtaCloseOut(), WtaAdopt()]
