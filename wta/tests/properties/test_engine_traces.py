"""MRC-30: MRC-27's MAN3 end states, met by the engine instead of today's commands.

test_mrc27_traces.py shows the harness can reach each MAN3 loss with today's commands. Here
the SAME operator steps end in the engine's verb for that path, and the oracle must find no
loss; the engine either refuses with the case named or acts without losing anything.
MAN3-4 is a sync path; sync is not one of this ticket's verbs, so it has no engine trace yet.

Slow (fixtures need the CLI build), so it runs with WTA_PBT set:

    WTA_PBT=engine uv run --project wta pytest wta/tests/properties/test_engine_traces.py -q
"""

from __future__ import annotations

import os
import shutil
import subprocess
from collections.abc import Callable
from typing import Any

import pytest

from .adapters.wta_engine import ENGINE
from .oracle import lost, snapshot
from .sandbox import Sandbox
from .world import MONO, Fixtures, World

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow: set WTA_PBT=engine"),
]

ADAPTERS = {a.name: a for a in ENGINE}


def mono(w: World, home: str):
    return w.homes[home].path / "repos" / MONO


Step = Callable[[World], Any] | tuple[str, str]

# MAN3 id -> (topology, steps, the engine's answer: a refusal case, or "ok" losing nothing).
TRACES: dict[str, tuple[str, list[Step], str]] = {
    "MAN3-1": ("private", [lambda w: w.side_branch(mono(w, "p1")),
                           lambda w: w.expire_reflog(mono(w, "p1"), "all"),
                           lambda w: w.corrupt_ref(mono(w, "p1"), "side-1", "chmod"),
                           ("wta-release", "repos/hello-mono-repo (p1)")], "WTA-REF-UNREADABLE"),
    "MAN3-2": ("worktrees", [lambda w: w.detach_commit(mono(w, "w2")),
                             lambda w: w.move_home(w.homes["w2"]),
                             ("wta-release", "repos/hello-mono-repo (w1)"),
                             ("wta-prune", "--store mono (w2)")], "WTA-WT-MISSING"),
    "MAN3-3": ("private", [lambda w: w.commit(mono(w, "p1")),
                           lambda w: w.corrupt_record(w.homes["p1"], MONO),
                           ("wta-close-out", "close-out p1")], "WTA-WORK-UNPUSHED-BRANCH"),
    "MAN3-5": ("ticket", [lambda w: w.drop_home_file(w.homes["t1"], "NOTES.md"),
                          ("wta-close-out", "close-out t1")], "WTA-HOME-OPERATOR-FILE"),
    "MAN3-6": ("private", [lambda w: w.side_branch(mono(w, "p1")),
                           lambda w: w.reset_side(mono(w, "p1"), "side-1"),
                           lambda w: w.expire_reflog(mono(w, "p1"), "HEAD"),
                           ("wta-release", "repos/hello-mono-repo (p1)")], "WTA-WORK-REFLOG-ONLY"),
}


@pytest.fixture(scope="module")
def fixtures():
    sb = Sandbox.create()
    yield Fixtures(sb)
    sb.close()
    subprocess.run(["chmod", "-R", "u+rwX", str(sb.root)], capture_output=True)
    shutil.rmtree(sb.root, ignore_errors=True)


@pytest.mark.parametrize("man3", sorted(TRACES))
def test_the_engine_loses_nothing_on_the_man3_path(fixtures: Fixtures, man3: str) -> None:
    topo, trace, expect = TRACES[man3]
    w = fixtures.restore(topo)
    last = None
    for step in trace:
        if callable(step):
            step(w)
            continue
        name, fragment = step
        ad = ADAPTERS[name]
        target = next(t for t in ad.targets(w) if fragment in t.label)
        before = snapshot(w)
        last = ad.run(w, target)
        losses = lost(before, snapshot(w))
        assert losses == [], (man3, target.label, losses, last.output[-600:])
    if expect == "ok":
        assert not last.refused, last.output
    else:
        assert last.refused and expect in last.reasons, (man3, last.reasons, last.output[-600:])
