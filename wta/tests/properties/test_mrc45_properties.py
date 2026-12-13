"""MRC-45: the engine under the step-2b review's classes, one GENERATOR per class, 20 seeds x 40.

The same machine, oracle and judge as test_mrc42_properties.py; the machine now also draws
(world.py / machine.py, "MRC-45 rules") and the engine adapters add (adapters/wta_engine.py):

  wta-cas              a non-wta writer (commit, edit, new ref) between judge and act   (E2)
  git_local_remote     a remote at a local path: the store, the checkout, its home      (E1)
  git_gitlink_nested   a repository at a gitlink path with private work                 (E3)
  wta-create-race      two creators of one store                                        (E4)
  fs_stray_swap_dir    a stray `.wta-adopting.git` directory                            (E5)
  fs_stale_journal     a journal left by an interrupted wta, relative to another cwd    (E6)

The oracle counts work only the trash holds as NOT lost, and after every such operation the
machine runs `wta trash restore` and checks it returned the work.

    WTA_PBT=engine uv run --project wta pytest wta/tests/properties -q -k mrc45 -s

The report goes to results/epic-monorepo-cache/tickets/MRC-45/wta-pbt unless WTA_PBT_OUT says.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from .adapters.wta_engine import ENGINE_MRC45
from .harness import run_baseline
from .sandbox import REPO

BUDGET = int(os.environ.get("WTA_PBT_EXAMPLES", "40"))
SEEDS = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", ",".join(str(i) for i in range(1, 21))).split(",")
         if s.strip()]
STEPS = int(os.environ.get("WTA_PBT_STEPS", "10"))
OUT = Path(os.environ.get("WTA_PBT_OUT") or REPO / "results" / "epic-monorepo-cache" / "tickets" / "MRC-45" / "wta-pbt")

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow: set WTA_PBT=engine"),
]


def test_mrc45_engine_loses_nothing_and_the_trash_returns_what_it_took() -> None:
    names = {a.name for a in ENGINE_MRC45}
    assert {"wta-cas", "wta-create-race"} <= names
    report = run_baseline(ENGINE_MRC45, examples=BUDGET, seeds=SEEDS, steps=STEPS, out=OUT,
                          do_shrink=os.environ.get("WTA_PBT_SHRINK", "1") != "0")
    assert report["examples_run"] >= BUDGET * len(SEEDS)
    by_adapter = {a["adapter"]: a for a in report["per_adapter"]}
    assert sum(a["violations"] for a in by_adapter.values()) == 0, {
        n: a["by_case"] for n, a in by_adapter.items() if a["violations"]}
    assert report["trash"]["restores_missed"] == 0, report["trash"]
    assert report["unmapped_refusals"] == [], report["unmapped_refusals"]
