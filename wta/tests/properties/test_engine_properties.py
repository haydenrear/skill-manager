"""MRC-30: the engine measured by the MRC-28 harness -- NoSilentLoss at an example budget.

The same machine, oracle and judge as the today baseline, with the engine adapters
(adapters/wta_engine.py) in place of today's commands. Slow (it builds the skill-manager CLI
for the fixtures), so it runs only with WTA_PBT set, and on its own:

    WTA_PBT=engine uv run --project wta pytest wta/tests/properties/test_engine_properties.py -q -s

Knobs as in README.md; the defaults here are this ticket's modest budget (5 seeds x 20
examples). The report goes to results/epic-monorepo-cache/tickets/MRC-30/wta-pbt unless
WTA_PBT_OUT says otherwise. It asserts what the engine promises: no violation, and every
refusal a catalog case.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from .adapters.wta_engine import ENGINE
from .harness import run_baseline
from .sandbox import REPO

BUDGET = int(os.environ.get("WTA_PBT_EXAMPLES", "20"))
SEEDS = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", "1,2,3,4,5").split(",") if s.strip()]
STEPS = int(os.environ.get("WTA_PBT_STEPS", "10"))
OUT = Path(os.environ.get("WTA_PBT_OUT") or REPO / "results" / "epic-monorepo-cache" / "tickets" / "MRC-30" / "wta-pbt")

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow: set WTA_PBT=engine"),
]


def test_engine_loses_nothing() -> None:
    report = run_baseline(ENGINE, examples=BUDGET, seeds=SEEDS, steps=STEPS, out=OUT,
                          do_shrink=os.environ.get("WTA_PBT_SHRINK", "1") != "0")
    assert report["examples_run"] >= BUDGET * len(SEEDS)
    by_adapter = {a["adapter"]: a for a in report["per_adapter"]}
    assert sum(a["violations"] for a in by_adapter.values()) == 0, {
        n: a["by_case"] for n, a in by_adapter.items() if a["violations"]}
    assert report["unmapped_refusals"] == [], report["unmapped_refusals"]
