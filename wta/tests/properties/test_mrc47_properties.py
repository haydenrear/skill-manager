"""MRC-47: the engine under the step-2c review's classes, one GENERATOR per class, 20 seeds x 40.

The same machine, oracle and judge as test_mrc45_properties.py; the machine now also draws
(world.py / machine.py, "MRC-47") and the engine adapters add (adapters/wta_engine.py):

  wta-failstep        a step that would fail: the parent of what is deleted read-only, the trash
                      root behind a symlink onto another device (stat simulated), or a rename into
                      the trash failing after the first step -- then a re-run or an abandon  (E2, E2b, E5)
  git_override_remote a remote whose uploadpack / ext:: URL / core.sshCommand answers as the
                      repository itself                                                     (E4)
  wta-print-race      a commit between the verb's read and its fingerprint                   (E3)
  git_checkout_outside a worktree outside every home on a home's namespace branch           (E1)
  wta-restore-later   `wta trash restore` of an entry after later operations                 (E6)

The oracle (machine._restore_check) now counts work only the trash holds as LOST when
`prune --trash` without --force would delete the entry holding it (`wta trash list` says the
entry holds nothing unique): the trash is a judge, not a timer.

    WTA_PBT=engine uv run --project wta pytest wta/tests/properties -q -k mrc47 -s

The report goes to results/epic-monorepo-cache/tickets/MRC-47/wta-pbt unless WTA_PBT_OUT says.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from .adapters.wta_engine import ENGINE_MRC47
from .harness import run_baseline
from .sandbox import REPO

BUDGET = int(os.environ.get("WTA_PBT_EXAMPLES", "40"))
SEEDS = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", ",".join(str(i) for i in range(1, 21))).split(",")
         if s.strip()]
STEPS = int(os.environ.get("WTA_PBT_STEPS", "10"))
OUT = Path(os.environ.get("WTA_PBT_OUT") or REPO / "results" / "epic-monorepo-cache" / "tickets" / "MRC-47" / "wta-pbt")

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow: set WTA_PBT=engine"),
]


def test_mrc47_engine_loses_nothing_and_the_trash_keeps_what_only_it_holds() -> None:
    names = {a.name for a in ENGINE_MRC47}
    assert {"wta-failstep", "wta-print-race", "wta-restore-later"} <= names
    report = run_baseline(ENGINE_MRC47, examples=BUDGET, seeds=SEEDS, steps=STEPS, out=OUT,
                          do_shrink=os.environ.get("WTA_PBT_SHRINK", "1") != "0")
    assert report["examples_run"] >= BUDGET * len(SEEDS)
    by_adapter = {a["adapter"]: a for a in report["per_adapter"]}
    assert sum(a["violations"] for a in by_adapter.values()) == 0, {
        n: a["by_case"] for n, a in by_adapter.items() if a["violations"]}
    assert report["trash"]["restores_missed"] == 0, report["trash"]
    assert report["trash"].get("items_prune_would_delete", 0) == 0, report["trash"]
    assert report["unmapped_refusals"] == [], report["unmapped_refusals"]
