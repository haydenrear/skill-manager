"""The Hypothesis state machine: operator actions on real git, and product operations.

The actions are the operator's git and filesystem actions (``world.py``) and one product
operation per adapter (``wta/tests/adapters``). Around every product operation the oracle
takes a snapshot, runs the operation, takes another, and judges: every loss is a violation
tagged with a catalog case by its cause, every refusal is tagged through the refusal table,
and the trigger states present IN WHAT THE OPERATION ACTS ON are counted for coverage.

Weighting (MRC-41, review H6/H7). MRC-28 gave each action its own Hypothesis rule. Hypothesis
leans on the first rule in its order, so half of the 934 examples ran no product operation
(``fs_corrupt_record`` sorts first; examples were runs of record truncations) and the
four-step paths MAN3-1, -2 and -6 were never generated. Now there is ONE rule, ``act``; each
step draws its action from an explicit weight table (``WEIGHTS``) with its own uniform
``Random`` (one per step, so Hypothesis can still delete steps when it shrinks). The weights
favour the operator's ingredients of the deep paths -- a side branch, a detached commit, a
reflog expiry, a damaged ref, a moved home; the operator keeps working in the checkout it
last touched with probability ``STICKY`` and prefers mono-repo checkouts; and a product
operation's target is drawn weighted by the trigger states in what it acts on
(``HAZARD_GAIN``, ``SILENT``), since an operation over a scope with no operator work cannot
lose any and one whose scope shows visible work mostly refuses.
No sequence is written down: which actions, in which order, on which home is still drawn.
The weights were set with an abstract Monte-Carlo of this policy before the run; the run
itself is the measurement.

An example that ran no product operation measures nothing: it is rejected (``reject()``),
so it is not counted against the example budget, and the recorder does not keep it.

Two modes:

  explore  violations are recorded, never raised, so one run counts every violation at the
           example budget;
  shrink   a violation of one (adapter, case) class raises, so Hypothesis shrinks it; the
           last raising execution is the minimal example, and its step log is the
           committed reproduction.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from hypothesis import reject
from hypothesis.control import current_build_context
from hypothesis import strategies as st
from hypothesis import target as htarget
from hypothesis.stateful import RuleBasedStateMachine, initialize, rule

from ..adapters.base import Adapter
from ..adapters.refusals import classify
from .judge import classify_loss, target_unit, triggers
from .oracle import Loss, lost, recoverable, returned, snapshot
from .world import MONO, SKILL, TOPOLOGIES, UNITS, World


class Violation(AssertionError):
    pass


#: Operator actions: name -> weight. A product operation weighs PRODUCT_WEIGHT per adapter
#: that has a target in the focus. Unavailable actions (no side branch to reset, no child
#: home to move) drop out of the draw.
WEIGHTS: dict[str, float] = {
    "git_commit_head": 1,
    "git_commit_side_branch": 6,
    "git_commit_detached": 3,
    "git_stash": 1,
    "fs_operator_file": 1.5,
    "git_reset_side_branch": 5,
    "git_worktree_prune": 0.5,
    "git_upstream_publishes": 0.5,
    "git_expire_reflog": 5,
    "git_corrupt_ref": 5,
    "fs_corrupt_record": 1,
    "fs_move_or_delete_home": 4,
    # MRC-42: the step-2 review's reproductions as operator ingredients
    "fs_move_checkout_into_home": 1.5,
    "git_separate_git_dir_clone": 1.5,
    "fs_reclone_checkout": 2,
    "git_local_tracking_ref": 3,
    "fs_copy_unit": 1.5,
    # MRC-45: the step-2b review's classes as operator ingredients (the non-wta writer and the
    # two store creators are adapters: wta-cas, wta-create-race)
    "git_local_remote": 2,
    "git_gitlink_nested": 1.5,
    "fs_stray_swap_dir": 1,
    "fs_stale_journal": 0.5,
    # MRC-47: the step-2c review's classes as operator ingredients (a failing step, a write
    # between load and print, and a restore after a later op are adapters: wta-failstep,
    # wta-print-race, wta-restore-later)
    "git_override_remote": 2,
    "git_checkout_outside": 1.5,
}
#: MRC-45: how often a trash entry holding no otherwise-lost work is restored anyway
RESTORE_SOMETIMES = 1 / 3
PRODUCT_WEIGHT = 3.0
#: probability the operator acts again in the checkout it last touched
STICKY = 0.75
#: a mono-repo checkout weighs this much against any other when the operator picks one (the
#: custody checks the MAN3 paths defeat are the mono-repo's)
MONO_CHECKOUT_WEIGHT = 3.0
#: A product target weighs EMPTY_WEIGHT + HAZARD_GAIN x silent + (1 if any visible), counting
#: the trigger states in what it acts on. "Silent" states are the ones the catalog says a reader can
#: miss (a ref git skips, a reflog-only commit, a stale or orphaned registration, an
#: unparsable record, a file in a home, an unpublished baseline); "visible" ones (a branch,
#: a stash, a detached HEAD, an edit) make today's commands refuse. An operation over a scope
#: with no operator work cannot lose any, and one whose scope shows visible work mostly
#: refuses (measured: MRC-41's first tuning run, 3 seeds, piled visible work onto every
#: deep path and found none of MAN3-1, -2, -6), so the budget leans to where work could be
#: lost unseen. (A second tuning run divided by the visible count and so favoured EMPTY
#: scopes: 416 of 562 operations were syncs over nothing.)
HAZARD_GAIN = 6.0
EMPTY_WEIGHT = 0.2
SILENT = frozenset({"WTA-REF-UNREADABLE", "WTA-WORK-REFLOG-ONLY", "WTA-WT-MOVED", "WTA-WT-MISSING",
                    "WTA-WT-ORPHANED", "WTA-REC-UNREADABLE", "WTA-HOME-OPERATOR-FILE",
                    "WTA-REC-BASELINE-UNPUBLISHED"})
#: topology -> weight (the ones with sibling worktree homes carry the shared-store paths)
TOPOLOGY_WEIGHTS = {"solo": 1, "private": 2, "worktrees": 3, "ticket": 1, "mixed": 2}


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
    #: MRC-45: losses only the trash held (not violations), and whether `wta trash restore`
    #: returned every one of them
    recovered: int = 0
    restore_checked: bool = False
    restore_returned: bool = True
    #: MRC-47: trash-held items prune --trash (no --force) would have deleted (violations)
    prunable: int = 0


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
            self.last_checkout: Any = None

        def teardown(self) -> None:
            # Steer generation toward examples whose product operations meet many trigger
            # states at once (one observation per example, as target() requires).
            # target(): the most SILENT trigger states one product operation met (a state the
            # catalog says a reader can miss); Phase.target hill-climbs it within the budget.
            htarget(float(self.richest), label="most silent trigger states at one product operation")
            if self.example is None:
                return
            if not self.example.ops:
                session.recorder.discarded += 1
                # Not while Hypothesis is already stopping this example (an overrun during a
                # targeted mutation freezes it; a second conclusion would raise Frozen).
                if not current_build_context().data.frozen:
                    reject()  # measured nothing: not counted against the budget
                return
            session.recorder.examples.append(self.example)

        # ------------------------------------------------------------ setup

        @initialize(rnd=st.randoms(use_true_random=True))
        def setup(self, rnd: Any) -> None:
            # Topology and focus come from ONE uniform Random per example (sampled_from
            # leaned every example toward the first item of each list: measured, 63 of 80
            # examples focused the root home).
            self.rnd = rnd
            names_ = sorted(TOPOLOGIES)
            topo = rnd.choices(names_, weights=[TOPOLOGY_WEIGHTS.get(t, 1) for t in names_])[0]
            self.world = session.fixtures.restore(topo)
            # Focus: each example works on one or two homes of its topology -- every
            # operator action and every product operation targets them -- so short chains in
            # one place are likely. It restricts WHERE actions act, never which ones run.
            names = list(self.world.homes)
            k = 1 if rnd.random() < 0.4 else 2
            self.focus = set(rnd.sample(names, k=min(len(names), k)))
            self.example = ExampleRecord(topo)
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
            options = self._scope(self.world.checkouts(), lambda c: self.world.home_of(c) or "root")
            if self.last_checkout in options and self.rnd.random() < STICKY:
                return self.last_checkout
            weights = [MONO_CHECKOUT_WEIGHT if f"/repos/{MONO}" in str(c) else 1.0 for c in options]
            self.last_checkout = self.rnd.choices(options, weights=weights)[0]
            return self.last_checkout

        def _side_target(self) -> Any:
            targets = self.world.side_targets()
            near = [t for t in targets if t[0] == self.last_checkout]
            return self._pick(near if near and self.rnd.random() < STICKY else targets)

        def _home(self) -> Any:
            return self._pick(self._scope(self.world.present_homes(), lambda h: h.name))

        def _child(self, *, present_only: bool = True) -> Any:
            hs = [h for h in self.world.child_homes() if not present_only or h.state == "present"]
            return self._pick(self._scope(hs, lambda h: h.name)) if hs else None

        # ------------------------------------------------------------ the one rule

        @rule(rnd=st.randoms(use_true_random=True))
        def act(self, rnd: Any) -> None:
            self.rnd = rnd
            w = self.world
            table: list[tuple[str, float, Any]] = []
            for name, weight in WEIGHTS.items():
                if name in ("git_reset_side_branch", "git_corrupt_ref") and not w.side_targets():
                    continue
                if name == "fs_move_or_delete_home" and not w.child_homes():
                    continue
                if name == "fs_reclone_checkout" and not self._scope(w.reclone_targets(),
                                                                     lambda c: w.home_of(c) or "root", strict=True):
                    continue
                table.append((name, weight, getattr(self, name)))
            # Each product operation on each target is its own entry, weighted by the work in
            # what it acts on: in a world with no operator work yet, operations are rare and
            # the operator builds state; once there is work, they follow it.
            offered = [(ad, self._targets(ad)) for ad in adapters]
            offered = [(ad, ts) for ad, ts in offered if ts]
            snap = snapshot(w) if offered else None
            for ad, ts in offered:
                for t in ts:
                    tr = triggers(w, snap, ad.name, _target_home(ad.name, t), target_unit(ad.name, t.args))
                    weight = PRODUCT_WEIGHT * (EMPTY_WEIGHT + HAZARD_GAIN * len(tr & SILENT)
                                               + (1.0 if tr - SILENT else 0.0)) / len(ts)
                    table.append(("product", weight, (ad, t)))
            name, _, chosen = rnd.choices(table, weights=[t[1] for t in table])[0]
            if name != "product":
                chosen()
                return
            ad, t = chosen
            self._product(ad, t, snap)

        # ------------------------------------------------------------ operator

        def git_commit_head(self) -> None:
            self._step(self.world.commit(self._checkout()))

        def git_commit_side_branch(self) -> None:
            self._step(self.world.side_branch(self._checkout()))

        def git_commit_detached(self) -> None:
            self._step(self.world.detach_commit(self._checkout()))

        def git_stash(self) -> None:
            self._step(self.world.stash(self._checkout()))

        def fs_operator_file(self) -> None:
            kind = self._pick(["untracked file in a checkout", "uncommitted edit", "file in a home"])
            if kind == "file in a home":
                self._step(self.world.drop_home_file(self._home(), self._pick(["NOTES.md", "bin/cli/mytool"])))
            elif kind == "uncommitted edit":
                self._step(self.world.edit(self._checkout()))
            else:
                self._step(self.world.untracked(self._checkout()))

        def git_reset_side_branch(self) -> None:
            c, b = self._side_target()
            self._step(self.world.reset_side(c, b))

        def git_worktree_prune(self) -> None:
            self._step(self.world.prune(self._pick(self.world.primaries())))

        def git_upstream_publishes(self) -> None:
            self._step(self.world.upstream_commit(self._pick([SKILL, MONO])))

        def git_expire_reflog(self) -> None:
            self._step(self.world.expire_reflog(self._checkout(), self._pick(["HEAD", "all"])))

        def git_corrupt_ref(self) -> None:
            c, b = self._side_target()
            self._step(self.world.corrupt_ref(c, b, self._pick(["chmod", "garbage"])))
            self.world.sides[str(c)].remove(b)

        def fs_corrupt_record(self) -> None:
            self._step(self.world.corrupt_record(self._home(), self._pick(list(UNITS))))

        def fs_move_or_delete_home(self) -> None:
            if self._pick(["move", "delete"]) == "move":
                h = self._child()
                if h is None:
                    self._step("move home: every child home has already moved")
                    return
                self._step(self.world.move_home(h))
            else:
                self._step(self.world.delete_home(self._child(present_only=False)))

        # ------------------------------------------------------------ MRC-42 operator

        def fs_move_checkout_into_home(self) -> None:
            self._step(self.world.move_checkout_into_home(self._child() or self._home()))

        def git_separate_git_dir_clone(self) -> None:
            self._step(self.world.separate_git_dir_clone(self._child() or self._home()))

        def fs_reclone_checkout(self) -> None:
            w = self.world
            self._step(w.reclone(self._pick(self._scope(w.reclone_targets(), lambda c: w.home_of(c) or "root",
                                                        strict=True))))

        def git_local_tracking_ref(self) -> None:
            self._step(self.world.local_tracking_ref(self._checkout(), self._pick(["head", "only"])))

        def fs_copy_unit(self) -> None:
            self._step(self.world.copy_unit(self._home()))

        # ------------------------------------------------------------ MRC-45 operator

        def git_local_remote(self) -> None:
            self._step(self.world.local_remote(self._checkout(), self._pick(["store", "checkout", "home", "file"])))

        def git_gitlink_nested(self) -> None:
            self._step(self.world.gitlink_nested(self._checkout()))

        def fs_stray_swap_dir(self) -> None:
            self._step(self.world.stray_swap_dir(self._checkout()))

        def fs_stale_journal(self) -> None:
            w = self.world
            c = self._checkout()
            gd = w.common_dir(c)
            if gd is None:
                self._step(f"stale journal: {w.rel(c)} is not a repository")
                return
            peers = [x for x in w.checkouts() if w.common_dir(x) == gd and x != c] or [c]
            self._step(w.stale_journal(gd, self._pick(peers), self._pick(["old", "cwd"])))

        # ------------------------------------------------------------ MRC-47 operator

        def git_override_remote(self) -> None:
            self._step(self.world.override_remote(self._checkout(), self._pick(["uploadpack", "ext", "ssh-command"])))

        def git_checkout_outside(self) -> None:
            self._step(self.world.checkout_outside(self._checkout()))

        # ------------------------------------------------------------ MRC-45: the trash

        def _restore_check(self, adapter: Adapter, target: Any, before: Any, after: Any, th: Any,
                           kinds: dict, unit: Any, rec: "OpRecord") -> list:
            """What only the trash holds is not lost; `wta trash restore` must return it."""
            from .adapters.wta_engine import restore_ops
            items = recoverable(before, after)
            rec.recovered = len(items)
            new_ops = sorted(after.trash_ops - before.trash_ops, key=lambda x: x[1], reverse=True)
            judged: list = []
            if items:
                # MRC-47: work only the trash holds is LOST if `prune --trash` (without --force)
                # would delete the entry holding it: the entry must be judged to hold work.
                from .adapters.wta_engine import trash_judgement
                from .judge import JudgedLoss
                verdict = trash_judgement(self.world, new_ops)
                commits_held = any(w["kind"] in ("commits", "cannot-judge") for v in verdict.values() for w in v)
                paths_held = {w.get("path") for v in verdict.values() for w in v}
                for x in items:
                    held = commits_held if x.kind == "commit" else (
                        after.trash_files.get(x.item) in paths_held or any(
                            w["kind"] == "cannot-judge" for v in verdict.values() for w in v))
                    if not held:
                        judged.append(JudgedLoss(x.kind, x.item if x.kind == "file" else x.item[:12], x.became,
                                                 "WTA-TRASH-HOLDS-WORK", None,
                                                 ["only the trash holds it, and prune --trash would delete it"],
                                                 None, x.repo))
                rec.prunable = sum(1 for _ in judged)
            # Work only the trash holds is always restored; any other trash entry the operation
            # made is restored a third of the time (the manifest's items must come back).
            if not items and not (new_ops and self.rnd.random() < RESTORE_SOMETIMES):
                return judged
            w = self.world
            outs, missed = restore_ops(w, new_ops)
            back = snapshot(w)
            missing = returned(before, back, items)
            rec.restore_checked = True
            rec.restore_returned = not missing and not missed
            self._step(f"  trash restore after the operation ({len(items)} item(s) only the trash held): "
                       f"{'returned all' if rec.restore_returned else f'MISSED {[*missed, *(x.item for x in missing)]}'}"
                       f" ({'; '.join(outs)})")
            return judged + [classify_loss(w, before, x, adapter.name, th, kinds, unit=unit, removed_on_green=True)
                             for x in missing]

        # ------------------------------------------------------------ product

        def _product(self, adapter: Adapter, target: Any, before: Any) -> None:
            w = self.world
            th = _target_home(adapter.name, target)
            unit = target_unit(adapter.name, target.args)
            trig = triggers(w, before, adapter.name, th, unit)
            self.richest = max(self.richest, len(trig & SILENT) + 0.1 * len(trig))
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
            # close-out: the verdict line was green and the harness removed the home on it;
            # skt-sweep: the sweep removed the ticket worktree (its own close-out was green).
            green = not out.refused
            judged = [classify_loss(w, before, loss, adapter.name, th, kinds, unit=unit, removed_on_green=green)
                      for loss in lost(before, after)]
            judged += self._during(out, after)
            from .judge import JudgedLoss as _JL
            judged += [_JL("state", item, "broken", case, None, [why]) for case, item, why in
                       getattr(out, "violations", []) or []]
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
                           [], sorted(trig), out.followed_by,
                           " | ".join(out.reasons)[:300])
            judged += self._restore_check(adapter, target, before, after, th, kinds, unit, rec)
            rec.losses = [j.__dict__ for j in judged]
            self.example.ops.append(rec)
            session.recorder.op(rec, self.example)
            if mode == "shrink" and target_class is not None:
                for j in judged:
                    if (adapter.name, j.case) == target_class:
                        session.last_failure = list(self.example.steps)
                        session.last_failure_topology = self.example.topology
                        raise Violation(f"{adapter.name} lost {j.kind} {j.item} as {j.case}")

        def _during(self, out: Any, after: Any) -> list:
            """MRC-45: work written WHILE the operation ran must survive it (or be in the trash)."""
            from .judge import JudgedLoss
            from .oracle import _in_trash
            w = self.world
            res = []
            for d in getattr(out, "during", []) or []:
                if d["kind"] == "file":
                    p = Path(d["path"])
                    ok = p.is_file() and p.read_text() == d["content"]
                    if ok:
                        w.files[str(p)] = d["content"]
                        w.file_kind[str(p)] = "untracked"
                    elif not _in_trash(after, Loss("file", str(p)), _Files({str(p): d["content"]})):
                        res.append(JudgedLoss("file", w.rel(p), "missing", "WTA-CHANGED-DURING-OP", None,
                                              ["written during the operation"]))
                else:
                    sha, repo = d["sha"], d["repo"]
                    ok = (sha in after.reachable_in.get(repo, set()) or sha in after.recoverable
                          or sha in after.published)
                    if not ok:
                        res.append(JudgedLoss("commit", sha[:12], "gone", "WTA-CHANGED-DURING-OP", None,
                                              ["made during the operation"], None, w.rel(repo)))
            return res

    return WtaMachine


class _Files:
    def __init__(self, files: dict[str, str]) -> None:
        self.files = files
