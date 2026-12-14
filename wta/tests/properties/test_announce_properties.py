"""MRC-49: the announce-then-delete property run (announce.py). Slow: runs only with WTA_PBT set.

    WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s

WTA_PBT_SEEDS (default 1..20), WTA_PBT_EXAMPLES (default 40), WTA_PBT_STEPS (default 12),
WTA_PBT_OUT (default: the ticket's evidence directory). A short smoke run (one seed, two
examples) always runs, so the harness itself cannot rot.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from ..gitworld import scratch_env  # noqa: F401 - autouse: HOME, XDG and git config in tmp
from .announce import run_properties

DEFAULT_OUT = Path(__file__).resolve().parents[3] / "results" / "epic-monorepo-cache" / "tickets" / "MRC-49" / "property-run"


def test_announce_smoke(tmp_path: Path) -> None:
    r = run_properties(tmp_path, [7], 2, 8, None)
    assert r["violations"] == [], r["violations"]
    assert r["examples"] == 2


@pytest.mark.skipif(os.environ.get("WTA_PBT") != "announce", reason="slow: set WTA_PBT=announce")
def test_announce_properties(tmp_path: Path) -> None:
    seeds = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", ",".join(map(str, range(1, 21)))).split(",") if s.strip()]
    r = run_properties(tmp_path, seeds, int(os.environ.get("WTA_PBT_EXAMPLES", "40")),
                       int(os.environ.get("WTA_PBT_STEPS", "12")), Path(os.environ.get("WTA_PBT_OUT") or DEFAULT_OUT))
    assert r["violations"] == [], [v["violations"] for v in r["violations"]][:5]
