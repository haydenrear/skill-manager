"""The Hypothesis state machine: operator actions on real git, and product operations.

Rules are the operator's git and filesystem actions (``world.py``) and one rule per
product adapter (``wta/tests/adapters``). Around every product operation the oracle takes a
snapshot, runs the operation, takes another, and judges: every loss is a violation tagged
with a catalog case, every refusal is tagged through the refusal table, and the trigger
states present are counted for coverage.

Two modes:

  explore  violations are recorded, never raised, so one run counts every violation at the
           example budget;
  shrink   a violation of one (adapter, case) class raises, so Hypothesis shrinks it; the
           last raising execution is the minimal example, and its step log is the
           committed reproduction.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from hypothesis import strategies as st
from hypothesis import target as htarget
from hypothesis.stateful import RuleBasedStateMachine, initialize, precondition, rule

from ..adapters.base import Adapter
from ..adapters.refusals import classify
from .judge import classify_loss, triggers
from .oracle import lost, snapshot
from .world import MONO, SKILL, TOPOLOGIES, UNITS, World


class Violation(AssertionError):
    pass


@dataclass
class OpRecord:
    adapter: str
    target: str
    exit_code: int
    refused: bool
    tags: list[tuple[str, str | None, str]]
    unmapped: str | None
    losses: list[dict]
    triggered: list[str]
    followed_by: str = ""
    sample: str = ""


@dataclass
class ExampleRecord:
    topology: str
    steps: list[str] = field(default_factory=list)
    ops: list[OpRecord] = field(default_factory=list)


def _target_home(adapter: str, target: Any) -> str | None:
    if adapter == "skt-sweep":
        return "t1"
    return target.args[0] if target.args else None


def _recorded_checkout(world: World, name: str) -> str | None:
    """Where git recorded home ``name``'s worktree when it was made (before any move)."""
    h = world.homes[name]
    original = next((o for o, n in world.moved_from.items() if n == name), str(h.container))
    if h.kind == "worktree":
        return f"{original}/.skill-manager/repos/{MONO}"
    if h.kind == "ticket":
        return original
    return None


def make_machine(session: Any, adapters: list[Adapter], mode: str = "explore",
                 target_class: tuple[str, str] | None = None) -> type[RuleBasedStateMachine]:
    """A state machine class bound to ``session`` (fixtures, recorder) and ``adapters``."""

    class WtaMachine(RuleBasedStateMachine):
        def __init__(self) -> None:
            super().__init__()
            self.world: World | None = None
            self.example: ExampleRecord | None = None
            self.richest = 0
            self.focus: set[str] = {"root"}

        def teardown(self) -> None:
            # Steer generation toward examples whose product operations meet many trigger
            # states at once (one observation per example, as target() requires).
            htarget(float(self.richest), label="most trigger states at one product operation")

        # ------------------------------------------------------------ setup

        @initialize(rnd=st.randoms(use_true_random=True))
        def setup(self, rnd: Any) -> None:
            # Every argument below -- topology, focus, checkout, home, branch, mode -- is drawn
            # from ONE uniform Random per example. Hypothesis chooses the rules (with its
            # swarm-style rule subsets) and the seed; drawing the arguments through
            # sampled_from instead leaned every example toward the first item of each list
            # (measured: 63 of 80 examples focused the root home), and the deep paths need
            # the other homes.
            self.rnd = rnd
            topo = rnd.choice(sorted(TOPOLOGIES))
            self.world = session.fixtures.restore(topo)
            # Focus: each example works on one or two homes of its topology -- every
            # operator action and every product operation targets them -- so short chains in
            # one place are likely. It restricts WHERE rules act, never which rules run.
            names = list(self.world.homes)
            self.focus = set(rnd.sample(names, k=min(len(names), rnd.choice([1, 2]))))
            self.example = ExampleRecord(topo)
            session.recorder.examples.append(self.example)
            homes = ", ".join(f"{h.name} ({h.kind})" for h in self.world.homes.values())
            self._step(f"start from topology {topo}: homes {homes}; focus {', '.join(sorted(self.focus))}")

        def _step(self, line: str) -> None:
            self.world.note(line)
            self.example.steps.append(line)

        def _scope(self, items: list, home_of, *, strict: bool = False) -> list:
            """The items that belong to a focus home (all of them if none does, unless strict)."""
            scoped = [it for it in items if home_of(it) in self.focus]
            return scoped if scoped or strict else items

        def _targets(self, ad: Adapter) -> list:
            if self.world is None:
                return []
            return self._scope(ad.targets(self.world), lambda t: _target_home(ad.name, t), strict=True)

        def _pick(self, items: list) -> Any:
            return self.rnd.choice(items)

        def _checkout(self) -> Any:
            return self._pick(self._scope(self.world.checkouts(), lambda c: self.world.home_of(c) or "root"))

        def _home(self) -> Any:
            return self._pick(self._scope(self.world.present_homes(), lambda h: h.name))

        def _child(self, *, present_only: bool = True) -> Any:
            hs = [h for h in self.world.child_homes() if not present_only or h.state == "present"]
            return self._pick(self._scope(hs, lambda h: h.name)) if hs else None

        # ------------------------------------------------------------ operator
        # Hypothesis orders rules by (argument count, name) and leans on the first ones;
        # the operator's rules (fs_*, git_*) sort before the product's (product_*), so a
        # simple example builds state before it runs commands on it.

        @rule()
        def git_commit(self) -> None:
            c = self._checkout()
            how = self._pick(["on HEAD", "on a side branch", "on a detached HEAD"])
            if how == "on HEAD":
                self._step(self.world.commit(c))
            elif how == "on a side branch":
                self._step(self.world.side_branch(c))
            else:
                self._step(self.world.detach_commit(c))

        @rule()
        def git_stash(self) -> None:
            self._step(self.world.stash(self._checkout()))

        @rule()
        def fs_operator_file(self) -> None:
            kind = self._pick(["untracked file in a checkout", "uncommitted edit", "file in a home"])
            if kind == "file in a home":
                self._step(self.world.drop_home_file(self._home(), self._pick(["NOTES.md", "bin/cli/mytool"])))
            elif kind == "uncommitted edit":
                self._step(self.world.edit(self._checkout()))
            else:
                self._step(self.world.untracked(self._checkout()))

        @precondition(lambda self: self.world is not None and bool(self.world.side_targets()))
        @rule()
        def git_reset_side_branch(self) -> None:
            c, b = self._pick(self.world.side_targets())
            self._step(self.world.reset_side(c, b))

        @rule()
        def git_worktree_prune(self) -> None:
            self._step(self.world.prune(self._pick(self.world.primaries())))

        @rule()
        def git_upstream_publishes(self) -> None:
            self._step(self.world.upstream_commit(self._pick([SKILL, MONO])))

        @rule()
        def git_expire_reflog(self) -> None:
            self._step(self.world.expire_reflog(self._checkout(), self._pick(["HEAD", "all"])))

        @precondition(lambda self: self.world is not None and bool(self.world.side_targets()))
        @rule()
        def git_corrupt_ref(self) -> None:
            c, b = self._pick(self.world.side_targets())
            self._step(self.world.corrupt_ref(c, b, self._pick(["chmod", "garbage"])))
            self.world.sides[str(c)].remove(b)

        @rule()
        def fs_corrupt_record(self) -> None:
            self._step(self.world.corrupt_record(self._home(), self._pick(list(UNITS))))

        @precondition(lambda self: self.world is not None and bool(self.world.child_homes()))
        @rule()
        def fs_move_or_delete_home(self) -> None:
            if self._pick(["move", "delete"]) == "move":
                h = self._child()
                if h is None:
                    self._step("move home: every child home has already moved")
                    return
                self._step(self.world.move_home(h))
            else:
                self._step(self.world.delete_home(self._child(present_only=False)))

        # ------------------------------------------------------------ product

        def _product(self, adapter: Adapter) -> None:
            w = self.world
            target = self._pick(self._targets(adapter))
            th = _target_home(adapter.name, target)
            before = snapshot(w)
            trig = triggers(w, before, adapter.name)
            self.richest = max(self.richest, len(trig))
            kinds = dict(w.file_kind)
            out = adapter.run(w, target)
            after = snapshot(w)
            # A product op that removed ANOTHER home's worktree registration (MAN3-2's prune).
            before_regs = {d for v in before.repos.values() for d, _ in v.registrations.values()}
            after_regs = {d for v in after.repos.values() for d, _ in v.registrations.values()}
            for name in list(w.homes):
                rec = _recorded_checkout(w, name)
                if rec and name != th and rec in before_regs and rec not in after_regs:
                    w.pruned_by_product.add(name)
            judged = [classify_loss(w, before, loss, adapter.name, th, kinds) for loss in lost(before, after)]
            tags = classify(adapter.name, out.reasons, out.output) if out.refused else []
            unmapped = None
            if out.refused and not tags:
                unmapped = " | ".join(out.reasons)[:400] or out.output[-400:]
            line = f"PRODUCT {target.label} -> exit {out.exit_code}"
            if out.refused:
                line += " REFUSED [" + (", ".join(sorted({t.case or t.label for t in tags})) or "UNMAPPED") + "]"
            if out.followed_by:
                line += f"; {out.followed_by}"
            if judged:
                line += " LOST " + "; ".join(f"{j.kind} {j.item} ({j.became}) as {j.case}"
                                             + (f" = {j.man3}" if j.man3 else "") for j in judged)
            self._step(line)
            rec = OpRecord(adapter.name, target.label, out.exit_code, out.refused,
                           [(t.row, t.case, t.label) for t in tags], unmapped,
                           [j.__dict__ for j in judged], sorted(trig), out.followed_by,
                           " | ".join(out.reasons)[:300])
            self.example.ops.append(rec)
            session.recorder.op(rec, self.example)
            if mode == "shrink" and target_class is not None:
                for j in judged:
                    if (adapter.name, j.case) == target_class:
                        session.last_failure = list(self.example.steps)
                        session.last_failure_topology = self.example.topology
                        raise Violation(f"{adapter.name} lost {j.kind} {j.item} as {j.case}")

        for _ad in adapters:
            def _make(ad: Adapter):
                @precondition(lambda self, ad=ad: bool(self._targets(ad)))
                @rule()
                def op(self) -> None:
                    self._product(ad)
                op.__name__ = "product_" + ad.name.replace("-", "_")
                return op
            locals()["product_" + _ad.name.replace("-", "_")] = _make(_ad)
        del _ad

    return WtaMachine
