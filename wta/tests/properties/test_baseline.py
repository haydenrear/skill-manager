"""MRC-28's baseline: today's commands, measured by the property harness.

Slow (minutes to hours) and so NOT part of the default `uv run --project wta pytest wta/tests -q`:
it runs only with WTA_PBT set.

    WTA_PBT=baseline uv run --project wta pytest wta/tests/properties -q -s -m baseline

The budget and seeds default to the ones the committed baseline was measured with; see
wta/tests/properties/README.md for the knobs. The test writes the report; it asserts the
harness ran its budget and the guard held, NOT that today's commands lose nothing (they do:
that is the measurement).
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from ..adapters.today import TODAY
from .harness import DEFAULT_OUT, run_baseline

BUDGET = int(os.environ.get("WTA_PBT_EXAMPLES", "40"))
SEEDS = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", ",".join(str(i) for i in range(1, 21))).split(",") if s.strip()]
STEPS = int(os.environ.get("WTA_PBT_STEPS", "10"))

pytestmark = [
    pytest.mark.baseline,
    pytest.mark.skipif(not os.environ.get("WTA_PBT"), reason="slow baseline: set WTA_PBT=baseline"),
]


def test_today_baseline() -> None:
    out = Path(os.environ.get("WTA_PBT_OUT") or DEFAULT_OUT)
    report = run_baseline(TODAY, examples=BUDGET, seeds=SEEDS, steps=STEPS, out=out,
                          do_shrink=os.environ.get("WTA_PBT_SHRINK", "1") != "0")
    assert report["examples_run"] >= BUDGET * len(SEEDS)
    assert all(row["ops"] > 0 for row in report["per_adapter"]), report["per_adapter"]
