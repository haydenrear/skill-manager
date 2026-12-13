"""MRC-31: the engine WITH adopt, measured by the MRC-28/41 harness -- NoSilentLoss at a budget.

The same machine, oracle and judge as test_engine_properties.py; the engine adapters now
include ``wta-adopt`` (adapters/wta_engine.py), so a clone adopted in one step is removed,
released or closed out by the engine in a later one, and the oracle follows every commit the
clone held into the store (stores live under the world, at ``w/wta-stores``).

    WTA_PBT=engine uv run --project wta pytest wta/tests/properties -q -k adopt -s

Defaults: 5 seeds x 40 examples, 10 rules. The report goes to
results/epic-monorepo-cache/tickets/MRC-31/wta-pbt unless WTA_PBT_OUT says otherwise.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from .adapters.wta_engine import ENGINE
from .harness import run_baseline
from .sandbox import REPO

BUDGET = int(os.environ.get("WTA_PBT_EXAMPLES", "40"))
SEEDS = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", "1,2,3,4,5").split(",") if s.strip()]
STEPS = int(os.environ.get("WTA_PBT_STEPS", "10"))
OUT = Path(os.environ.get("WTA_PBT_OUT") or REPO / "results" / "epic-monorepo-cache" / "tickets" / "MRC-31" / "wta-pbt")

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow: set WTA_PBT=engine"),
]


def test_adopt_loses_nothing() -> None:
    assert any(a.name == "wta-adopt" for a in ENGINE)
    report = run_baseline(ENGINE, examples=BUDGET, seeds=SEEDS, steps=STEPS, out=OUT,
                          do_shrink=os.environ.get("WTA_PBT_SHRINK", "1") != "0")
    assert report["examples_run"] >= BUDGET * len(SEEDS)
    by_adapter = {a["adapter"]: a for a in report["per_adapter"]}
    assert by_adapter["wta-adopt"]["ops"] > 0
    assert sum(a["violations"] for a in by_adapter.values()) == 0, {
        n: a["by_case"] for n, a in by_adapter.items() if a["violations"]}
    assert report["unmapped_refusals"] == [], report["unmapped_refusals"]
