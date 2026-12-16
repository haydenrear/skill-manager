"""MRC-49: the announce-then-delete property run (announce.py). Slow: runs only with WTA_PBT set.

    WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s

WTA_PBT_SEEDS (default 1..20), WTA_PBT_EXAMPLES (default 40), WTA_PBT_STEPS (default 12),
WTA_PBT_OUT (default: the ticket's evidence directory). A short smoke run (one seed, two
examples) always runs, so the harness itself cannot rot.

MRC-56 sensitivity (the harness must see what the model's _regression_nestedsilent and
_regression_norewalk see): with the listing and the act's re-walk switched off it must find
violations.

    WTA_PBT=sensitivity WTA_PBT_SEEDS=1,2,3,4,5 WTA_PBT_EXAMPLES=8 \
        uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s -k sensitivity

MRC-58 sensitivity (the step-2h rule): with "commits only here" and the git-state digest switched
off (no only_here sets, a constant git status and diff), the harness must find violations.

    WTA_PBT=sensitivity-only-here WTA_PBT_SEEDS=1,2,3,4,5 WTA_PBT_EXAMPLES=8 [WTA_PBT_OFF=only-here|state] \
        uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s -k only_here
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from ..gitworld import scratch_env  # noqa: F401 - autouse: HOME, XDG and git config in tmp
from wta import plan

from .announce import run_properties

DEFAULT_OUT = Path(__file__).resolve().parents[3] / "results" / "epic-monorepo-cache" / "tickets" / "MRC-58" / "property-run"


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


@pytest.mark.skipif(os.environ.get("WTA_PBT") != "sensitivity", reason="slow: set WTA_PBT=sensitivity")
def test_announce_sensitivity_listing_and_rewalk_off(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    """Listing off (model ListNested = NO) and re-walk off (ActRewalks = NO): the oracle must find
    nested entries deleted unnamed."""
    monkeypatch.setattr(plan, "list_inside", lambda p: setattr(p, "inside", {}))
    monkeypatch.setattr(plan._Act, "rewalk", lambda self, p: None)
    seeds = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", "1,2,3,4,5").split(",") if s.strip()]
    r = run_properties(tmp_path, seeds, int(os.environ.get("WTA_PBT_EXAMPLES", "8")),
                       int(os.environ.get("WTA_PBT_STEPS", "12")),
                       Path(os.environ["WTA_PBT_OUT"]) if os.environ.get("WTA_PBT_OUT") else None)
    print("VIOLATING EXAMPLES", len(r["violations"]))
    for v in r["violations"][:10]:
        print(v["seed"], v["example"], v["violations"][:2])
    assert r["violations"], "with the listing and the re-walk off the harness found nothing"


@pytest.mark.skipif(os.environ.get("WTA_PBT") != "sensitivity-only-here", reason="slow: set WTA_PBT=sensitivity-only-here")
def test_announce_sensitivity_only_here_and_git_state_off(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    """MRC-58: "commits only here" off (every item and target names none) and the git-state digest
    off (status and diff read as one constant): the oracle must find a commit only here lost
    unnamed, or work git reported deleted after the announcement."""
    def no_state(work, gitdir):
        return ({"branch": None, "tip": None, "upstream": None, "unpushed": None, "changes": 0, "untracked": 0,
                 "status": "off", "diff": "off"}, "off")

    off = os.environ.get("WTA_PBT_OFF", "both")  # only-here | state | both
    if off in ("only-here", "both"):
        monkeypatch.setattr(plan, "only_here_repo", lambda repo: ([], []))
        monkeypatch.setattr(plan, "only_here_worktree", lambda *a: ([], []))
    if off in ("state", "both"):
        monkeypatch.setattr(plan, "_git_state", no_state)
        monkeypatch.setattr(plan, "_work_sig", lambda *a: "off")
    seeds = [int(s) for s in os.environ.get("WTA_PBT_SEEDS", "1,2,3,4,5").split(",") if s.strip()]
    r = run_properties(tmp_path, seeds, int(os.environ.get("WTA_PBT_EXAMPLES", "8")),
                       int(os.environ.get("WTA_PBT_STEPS", "12")),
                       Path(os.environ["WTA_PBT_OUT"]) if os.environ.get("WTA_PBT_OUT") else None)
    print("VIOLATING EXAMPLES", len(r["violations"]))
    for v in r["violations"][:10]:
        print(v["seed"], v["example"], v["violations"][:2])
    assert r["violations"], "with commits only here and the git-state digest off the harness found nothing"
