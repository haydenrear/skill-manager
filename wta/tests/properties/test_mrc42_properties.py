"""MRC-42: the engine, with the step-2 review's reproductions as rules, at 20 seeds x 40.

The same machine, oracle and judge as test_engine_properties.py and test_adopt_properties.py;
the machine now also draws (world.py / machine.py, "MRC-42 rules"):

  fs_move_checkout_into_home   a worktree made outside every home, moved into one (E1)
  git_separate_git_dir_clone   a clone in a home whose git dir lives outside it (E1)
  fs_reclone_checkout          a linked worktree deleted and re-cloned at its path (E3; adopted
                               into the store that holds the old registration by wta-adopt)
  git_local_tracking_ref       `git update-ref refs/remotes/origin/wip-N` on an unpushed commit (E4)
  fs_copy_unit                 a unit's files copied at a published commit with no .git, adopted
                               with --source/--commit by wta-adopt
and the adapter ``wta-race``: release / close-out while another wta process (an adopt into the
same store) wins the store lock between the verb's read and its act (E2).

    WTA_PBT=engine uv run --project wta pytest wta/tests/properties -q -k mrc42 -s

Defaults: 20 seeds x 40 examples, 10 rules. The report goes to
results/epic-monorepo-cache/tickets/MRC-42/wta-pbt unless WTA_PBT_OUT says otherwise.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from .adapters.wta_engine import ENGINE
from .harness import run_baseline
from .sandbox import REPO

BUDGET = int(os.environ.get("WTA_PBT_EXAMPLES", "40"))
SEEDS = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", ",".join(str(i) for i in range(1, 21))).split(",")
         if s.strip()]
STEPS = int(os.environ.get("WTA_PBT_STEPS", "10"))
OUT = Path(os.environ.get("WTA_PBT_OUT") or REPO / "results" / "epic-monorepo-cache" / "tickets" / "MRC-42" / "wta-pbt")

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow: set WTA_PBT=engine"),
]


def test_mrc42_engine_loses_nothing_under_the_review_rules() -> None:
    assert any(a.name == "wta-race" for a in ENGINE)
    report = run_baseline(ENGINE, examples=BUDGET, seeds=SEEDS, steps=STEPS, out=OUT,
                          do_shrink=os.environ.get("WTA_PBT_SHRINK", "1") != "0")
    assert report["examples_run"] >= BUDGET * len(SEEDS)
    by_adapter = {a["adapter"]: a for a in report["per_adapter"]}
    assert sum(a["violations"] for a in by_adapter.values()) == 0, {
        n: a["by_case"] for n, a in by_adapter.items() if a["violations"]}
    assert report["unmapped_refusals"] == [], report["unmapped_refusals"]
