"""Adapters for TODAY's commands -- the baseline MRC-28 measures.

    uninstall      skill-manager uninstall <unit> --yes                 (any home)
    repo-release   skill-manager repo release hello-mono-repo --home H  (a child home)
    close-out      skill-manager home close-out --home H --into ROOT,
                   then, when it exits 0 AND says the home "holds nothing that removing
                   it would destroy", the consumer's removal of that home (what skt ticket close /
                   sweep do on a green verdict)                          (a child home)
    sync           skill-manager sync <unit> --yes                      (any home)
    sync-to        skill-manager sync pbt-skill --to <A|B> --yes        (any home)
    skt-sweep      skt ticket sweep --target main --yes --json           (the project)

Each runs the build of this worktree through the sandbox; skt is this worktree home's
plugin copy. None of them is ever pointed at a real home: the sandbox's guard checks every
environment before the process starts.
"""

from __future__ import annotations

import json
import re
import shutil
import subprocess
from typing import Any

from .base import Adapter, Outcome, Target

MONO = "hello-mono-repo"
SKILL = "pbt-skill"


def _lines(text: str) -> list[str]:
    return [ln.strip() for ln in text.splitlines() if ln.strip()]


#: The close-out verdict a teardown acts on (HomeCommand's Log.ok line). Green is this line
#: AND exit 0 -- never the exit code alone (MRC-41, review H4): an exit 0 that does not say
#: it is not a verdict anyone may remove a home on.
GREEN_VERDICT = re.compile(r"^\s*✓ .+ holds nothing that removing it would destroy\s*$", re.M)


def is_green_verdict(exit_code: int, output: str) -> bool:
    return exit_code == 0 and GREEN_VERDICT.search(output) is not None


def _has(h: Any, unit: str) -> bool:
    """The home still has ``unit``: its record (readable or not) or its checkout. MRC-41: an
    operation on a unit the home no longer has only ever answers "not installed here"; MRC-28
    spent a large share of its repo-release and uninstall budget on that answer."""
    rel = f"repos/{MONO}" if unit == MONO else f"skills/{unit}"
    return (h.path / "installed" / f"{unit}.json").exists() or (h.path / rel).exists()


def _refusal_lines(text: str) -> list[str]:
    return [ln for ln in _lines(text) if ln.startswith(("✗", "!", "error", "Error"))] or _lines(text)[-5:]


class Uninstall(Adapter):
    name = "uninstall"
    operation = "remove"

    def targets(self, world: Any) -> list[Target]:
        out = []
        for h in world.present_homes():
            for unit in (MONO, SKILL):
                if _has(h, unit):
                    out.append(Target(f"uninstall {unit} in {h.name}", (h.name, unit)))
        return out

    def run(self, world: Any, target: Target) -> Outcome:
        hname, unit = target.args
        h = world.homes[hname]
        p = world.sb.sm(h.path, "uninstall", unit, "--yes")
        return Outcome(self.name, target.label, p.argv, p.exit_code, p.output,
                       refused=p.exit_code != 0, reasons=_refusal_lines(p.output) if p.exit_code else [])


class RepoRelease(Adapter):
    name = "repo-release"
    operation = "release"

    def targets(self, world: Any) -> list[Target]:
        return [Target(f"repo release {MONO} in {h.name}", (h.name,)) for h in world.child_homes() if _has(h, MONO)]

    def run(self, world: Any, target: Target) -> Outcome:
        h = world.homes[target.args[0]]
        p = world.sb.sm(h.path, "repo", "release", MONO, "--home", str(h.path))
        return Outcome(self.name, target.label, p.argv, p.exit_code, p.output,
                       refused=p.exit_code != 0, reasons=_refusal_lines(p.output) if p.exit_code else [])


class CloseOut(Adapter):
    name = "close-out"
    operation = "close-out"

    def targets(self, world: Any) -> list[Target]:
        if world.root.state == "deleted":
            return []
        return [Target(f"close-out {h.name} into root, remove it if safe", (h.name,)) for h in world.child_homes()]

    def run(self, world: Any, target: Target) -> Outcome:
        h = world.homes[target.args[0]]
        p = world.sb.sm(h.path, "home", "close-out", "--home", str(h.path), "--into", str(world.root.path))
        followed = ""
        green = is_green_verdict(p.exit_code, p.output)
        if green:
            # The verdict says removing the home destroys nothing: act on it, as
            # `skt ticket close` and `skt ticket sweep` do.
            subprocess.run(["chmod", "-R", "u+rwX", str(h.path)], capture_output=True)
            shutil.rmtree(h.path, ignore_errors=True)
            world._forget_under(h.path)
            h.state = "deleted"
            followed = f"removed {world.rel(h.path)} on the green verdict"
        reasons = [] if green else (_refusal_lines(p.output) if p.exit_code
                                    else ["exit 0 without the green verdict line: " + " | ".join(_lines(p.output)[-3:])])
        return Outcome(self.name, target.label, p.argv, p.exit_code, p.output,
                       refused=not green, reasons=reasons, followed_by=followed)


class Sync(Adapter):
    name = "sync"
    operation = "sync"

    def targets(self, world: Any) -> list[Target]:
        return [Target(f"sync {unit} in {h.name}", (h.name, unit))
                for h in world.present_homes() for unit in (SKILL, MONO) if _has(h, unit)]

    def run(self, world: Any, target: Target) -> Outcome:
        hname, unit = target.args
        h = world.homes[hname]
        p = world.sb.sm(h.path, "sync", unit, "--yes")
        return Outcome(self.name, target.label, p.argv, p.exit_code, p.output,
                       refused=p.exit_code != 0, reasons=_refusal_lines(p.output) if p.exit_code else [])


class SyncTo(Adapter):
    name = "sync-to"
    operation = "sync"

    def targets(self, world: Any) -> list[Target]:
        return [Target(f"sync {SKILL} --to {pin} in {h.name}", (h.name, pin))
                for h in world.present_homes() for pin in ("A", "B") if _has(h, SKILL)]

    def run(self, world: Any, target: Target) -> Outcome:
        hname, pin = target.args
        h = world.homes[hname]
        sha = world.skill_shas().get(pin, pin)
        p = world.sb.sm(h.path, "sync", SKILL, "--to", sha, "--yes")
        return Outcome(self.name, target.label, p.argv, p.exit_code, p.output,
                       refused=p.exit_code != 0, reasons=_refusal_lines(p.output) if p.exit_code else [])


class SktSweep(Adapter):
    name = "skt-sweep"
    operation = "remove"

    def targets(self, world: Any) -> list[Target]:
        t1 = world.homes.get("t1")
        if t1 is None or world.root.state == "deleted" or not world.proj.is_dir():
            return []
        return [Target("skt ticket sweep --target main --yes", ())]

    def run(self, world: Any, target: Target) -> Outcome:
        p = world.sb.skt("ticket", "sweep", "--target", "main", "--yes", "--json",
                         cwd=world.proj, home=world.root.path)
        reasons: list[str] = []
        removed = 0
        try:
            doc = json.loads(p.stdout)
            removed = int(doc.get("summary", {}).get("removed", 0))
            if doc.get("error"):
                reasons.append(str(doc["error"]))
            for step in doc.get("steps", []):
                if step.get("action") in ("skipped", "failed"):
                    reasons.extend(str(r) for r in step.get("reasons", []))
                if step.get("action") == "removed":
                    t1 = world.homes.get("t1")
                    if t1 is not None:
                        world._forget_under(t1.container)
                        t1.state = "deleted"
        except (json.JSONDecodeError, ValueError, AttributeError):
            reasons = _refusal_lines(p.output)
        refused = removed == 0
        if refused and not reasons:
            reasons = ["nothing to sweep: no ticket worktree was a candidate"]
        return Outcome(self.name, target.label, p.argv, p.exit_code, p.output,
                       refused=refused, reasons=reasons if refused else [])


TODAY: list[Adapter] = [Uninstall(), RepoRelease(), CloseOut(), Sync(), SyncTo(), SktSweep()]
