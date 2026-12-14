"""MRC-50 (R2D-C4): a client case's remedy names neither the other client's override
variable NOR the other client's command.

The step-2d review found the Java SKM-WTA-TIMEOUT remedy telling a skill-manager user to
run ``skt wta <verb> ...`` -- skt may not be installed, and its passthrough had no
deadline (R2D-C3). gen_catalog's lint rejected only the other client's VARIABLE.

Kept in its own file (not test_catalog.py) so it does not collide with MRC-49's edits there.
"""

from __future__ import annotations

import sys
from pathlib import Path

import pytest
import yaml

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "wta" / "tools"))

import gen_catalog  # noqa: E402


def _load_with(tmp_path: Path, case_id: str, client: str, text: str):
    raw = yaml.safe_load(gen_catalog.CATALOG.read_text(encoding="utf-8"))
    for c in raw["client"]["cases"]:
        if c["id"] == case_id:
            c["remedy"][client] = text
    p = tmp_path / "cases.yaml"
    p.write_text(yaml.safe_dump(raw, sort_keys=False), encoding="utf-8")
    return gen_catalog.load(p)


def test_the_shipped_java_remedies_name_no_skt_command():
    cat = gen_catalog.load()
    for c in cat.client_cases:
        assert "skt " not in c.remedy("java") and "`skt" not in c.remedy("java"), (c.id, c.remedy("java"))


@pytest.mark.parametrize("text", [
    "Re-run; if it times out again run `skt wta close-out ...` yourself.",
    "Run skt status to see what is at risk.",
])
def test_a_java_remedy_naming_skt_is_refused(tmp_path, text):
    with pytest.raises(gen_catalog.CatalogError) as e:
        _load_with(tmp_path, "SKM-WTA-TIMEOUT", "java", text)
    assert "skt" in str(e.value) and "java" in str(e.value)


def test_an_skt_remedy_naming_skill_manager_wta_is_refused(tmp_path):
    with pytest.raises(gen_catalog.CatalogError) as e:
        _load_with(tmp_path, "SKM-WTA-TIMEOUT", "skt", "Run `skill-manager wta close-out ...` yourself.")
    assert "skill-manager wta" in str(e.value)


def test_an_skt_remedy_may_still_name_skill_manager_home_shims(tmp_path):
    """skt sits on a skill-manager home: re-pinning its CLI is skt's remedy too, not the other client's command."""
    cat = _load_with(tmp_path, "SKM-WTA-DISAGREES", "skt",
                     "Re-pin the home's CLI (`skill-manager home shims --home <home>`), then re-run.")
    assert any(c.id == "SKM-WTA-DISAGREES" for c in cat.client_cases)
